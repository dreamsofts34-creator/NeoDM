# Phone crash — root cause proof

**Build:** NeoDM `1.0.0-beta.6` (build `1000008`), commit `b4bbf3dd` (deep-crash-diagnostics build)
**Device:** Xiaomi M2010J19CG (Poco M3), Android 12 (API 31), arm64-v8a
**WebView:** `157.0.8103.50`
**Log source:** owner-sent Debug-logs export, `phone-crash-log-20261205-1007.txt` (exported 2026-12-05 10:07:58 PKT)
**Status:** ROOT CAUSE FOUND — first real stack trace ever captured for the phone crash

---

## 1. Timeline

All times 2026-12-05, PKT, from the export. Network: cellular (wifi=false) throughout.

### Launch 1 — first crash

| Time | Event |
|---|---|
| 10:07:18.614 | `NeoDM session started` |
| 10:07:20.237–20.381 | Tab 1 created — all 7 `tab-create` stages logged in order (`start` → `client-built` → `profile-bound` → `settings-applied` → `doc-start-installed` → `sw-bridge-installed` → `created`), `url=home` |
| 10:07:20.380 | `tab-created … mem-avail-mb=1021 mem-total-mb=3713 webview=157.0.8103.50` |
| 10:07:33.341 | `load-started tab=1 url=www.google.com` |
| 10:07:33.542 | `view-registered tab=1 url=www.google.com` |
| 10:07:35.520 | `page-started tab=1 url=www.google.com` |
| **10:07:36.728** | **FIRST CRASH** — `E/crash: CRASH thread=main java.lang.IllegalStateException: Wrong data accessor type detected. String expected, but got ArrayBuffer` |

### Launch 2 — crash loop (same tab restored, same crash)

| Time | Event |
|---|---|
| 10:07:40.209 | `W/memory: onTrimMemory level=5 (TRIM_MEMORY_RUNNING_MODERATE)` — the only memory warning in the whole export |
| 10:07:40.231 | `NeoDM session started` (restart) |
| 10:07:40.793–40.890 | Tab 1 created — all 7 stages again, this time `url=www.google.com` (the crashed tab is restored) |
| 10:07:40.890 | `tab-created … mem-avail-mb=1084 mem-total-mb=3713` |
| 10:07:42.109 | `page-started tab=1 url=www.google.com` |
| **10:07:42.604** | **SECOND CRASH** — identical exception, identical stack |

### Launch 3 — lands on home

| Time | Event |
|---|---|
| 10:07:45.445 | `NeoDM session started` (restart) |
| 10:07:45.924–46.026 | Tab 1 created — all 7 stages, `url=home` (the crash-loop guard dropped the google.com tab) |
| 10:07:46.026 | `tab-created … mem-avail-mb=1035 mem-total-mb=3713`; export header confirms `Last stage: 2026-12-05 10:07:46.026 stage=created tab=1 url=home` |
| after 10:07:46 | No further crash in the export — the app stays up on home |

Two crashes, ~6 seconds apart, byte-identical stacks. The crash always lands ~1.1–2.2 s after `page-started` on google.com, never during tab creation.

---

## 2. Root cause

### The exception

```
E/crash: CRASH thread=main java.lang.IllegalStateException:
  Wrong data accessor type detected. String expected, but got ArrayBuffer
```

### The full stack (identical in both crashes)

```
java.lang.IllegalStateException: Wrong data accessor type detected. String expected, but got ArrayBuffer
	at xe0.a(r8-map-id-50bf64d1bf54862af5db40d4374c78f6c4a45df66dfc814c16aaa9565517ac20:53)
	at fw5.onPostMessage(r8-map-id-50bf64d1bf54862af5db40d4374c78f6c4a45df66dfc814c16aaa9565517ac20:143)
	at java.lang.reflect.Method.invoke(Native Method)
	at oz.invoke(r8-map-id-50bf64d1bf54862af5db40d4374c78f6c4a45df66dfc814c16aaa9565517ac20:34)
	at java.lang.reflect.Proxy.invoke(Proxy.java:1009)
	at $Proxy10.onPostMessage(Unknown Source)
	at WV.m03.run(chromium-SystemWebViewGoogle6432.aab-stable-810305003:94)
	at android.os.Handler.handleCallback(Handler.java:938)
	at android.os.Handler.dispatchMessage(Handler.java:99)
	at android.os.Looper.loopOnce(Looper.java:211)
	at android.os.Looper.loop(Looper.java:300)
	at android.app.ActivityThread.main(ActivityThread.java:8322)
	at java.lang.reflect.Method.invoke(Native Method)
	at com.android.internal.os.RuntimeInit$MethodAndArgsCaller.run(RuntimeInit.java:556)
	at com.android.internal.os.ZygoteInit.main(ZygoteInit.java:1038)
```

### The mechanism

The crashing call site is the service-worker download bridge's `WebMessageListener`, installed once per tab WebView in `ServiceWorkerDownloadBridge.install()` (`fulguris-core/.../sw/ServiceWorkerDownloadBridge.kt:282`, listener lambda at `:311`):

```kotlin
val listener = WebMessageListener { _, message, sourceOrigin, isMainFrame, _ ->
    onPostMessage(message.data, message.arrayBuffer, sourceOrigin.toString(), isMainFrame)
}
```

`WebMessageCompat` is a **typed** message: a message carries either a `String` (`getData()`) or an `ArrayBuffer` (`getArrayBuffer()`), never both. Reading the wrong accessor throws exactly this `IllegalStateException` — `getData()` on an `ArrayBuffer` message, or `getArrayBuffer()` on a `String` message. Kotlin evaluates the lambda's arguments left to right, so `message.data` is read **before** `message.arrayBuffer`. When a page posts an `ArrayBuffer` message, `message.data` throws immediately — `onPostMessage()` (line 589) is never reached.

The throw then travels up through WebView's own dispatch path, all on the **main thread**:

1. `WV.m03.run` — Chromium's WebView message dispatch posts the callback on the main looper.
2. `$Proxy10.onPostMessage` — the listener is reached through a dynamic `Proxy` (`Proxy.invoke` → `oz.invoke` → `Method.invoke`, i.e. reflection).
3. `fw5.onPostMessage` → `xe0.a` — our listener body, where `message.data` throws.

There is no try/catch anywhere on this path — not in the listener lambda, not in the proxy dispatch, not in the Chromium dispatch. An uncaught exception on the main thread kills the process. That is the whole crash.

### The payload type is legitimate — the read order is the bug

The bridge already **has** a binary path and expects `ArrayBuffer` messages. `onPostMessage()` (`:589`) routes them correctly:

```kotlin
fun onPostMessage(data: String?, arrayBuffer: ByteArray?, sourceOrigin: String?, isMainFrame: Boolean) {
    if (!isMainFrame) return
    ...
    if (arrayBuffer != null) {
        receiveBinary(arrayBuffer)   // -> parseBinaryChunk -> chunk stream
    } else if (data != null) {
        receiveText(data)
    }
}
```

`receiveBinary()` / `parseBinaryChunk()` (`:630`/`:652`) parse the 4-byte big-endian header + JSON header + ≤ 32 KiB payload, and `SwChunk.Binary` is a first-class chunk type. The page-side script streams download bodies as binary `ArrayBuffer`s whenever the WebView supports them (`WEB_MESSAGE_ARRAY_BUFFER`). An `ArrayBuffer` message is therefore **valid input the bridge was designed to accept** — it dies only because the listener reads `message.data` first, before ever asking which type the message is.

### Identification of the obfuscated frames (honest note)

`fw5` and `xe0` are R8-obfuscated names. The de-obfuscation mapping (`mapping.txt`) lives in the VPS release build directory and was **not** consulted for this proof. Identification rests on two facts that do not need the mapping:

1. The exception message (`Wrong data accessor type detected. String expected, but got ArrayBuffer`) is the exact text `WebMessageCompat.getData()` throws on an `ArrayBuffer` message — no other accessor in the app produces it.
2. `onPostMessage` is the **only** `WebMessageListener` callback in the tree: a single `addWebMessageListener` registration (`ServiceWorkerDownloadBridge.kt:311`) and a single `fun onPostMessage` (`:589`). No other code path can produce a `…onPostMessage` frame.

The mapping should still be checked when the fix batch lands, to confirm `fw5`/`xe0` resolve to the bridge listener and `WebMessageCompat.getData()` respectively.

### Why Google search triggers it

Google's page posts an `ArrayBuffer` message through the bridge listener during load (the listener is registered with origin set `*`, so it receives messages from any page). Any page that does the same dies identically — which is why the owner saw a crash on *every* tab, not only Google.

---

## 3. Ruled out

### A-1 — `createWebView()` failure: RULED OUT

The verdict-3 diagnosis ranked an unguarded throw inside `createWebView()` (settings applier, profile headers, document-start install) as the top code suspect. The log kills it: **all 7 tab-create stages logged fine on all three launches**, including `sw-bridge-installed` (the last install step, `:310-312` listener registration) and the `stage=created` close. Tab creation completes cleanly every time; the crash comes 13–16 s later, after `page-started`, in message dispatch — a path `createWebView` never touches. The A-1 guards added in the 2026-12-04 fix batch were prudent, but they were not guarding the real crash.

### A-2 — renderer death / native crash: RULED OUT

- No `onRenderProcessGone` line anywhere in the export. The deep-diagnostics batch added exactly that line (`render-process-gone … didCrash=true`) for this case; it never fired.
- The stack is a Kotlin/Java exception (`IllegalStateException`) on the main thread with a full Java frame list — not a `Fatal signal`, not a SIGSEGV in `libwebviewchromium.so`, not a renderer death. A-2's killing logcat (any `FATAL EXCEPTION` with a Kotlin/Java stack) is precisely what arrived.

### Low-memory kill (LMK): RULED OUT

- Memory at tab creation: **1021 MB free (launch 1), 1084 MB (launch 2), 1035 MB (launch 3)** of 3713 MB total — roughly 1 GB of headroom every time.
- The only memory line in the export is a single `W/memory: onTrimMemory level=5 (TRIM_MEMORY_RUNNING_MODERATE)` at 10:07:40.209 — a moderate advisory trim, not a kill level (`RUNNING_LOW` / `RUNNING_CRITICAL` / `onLowMemory` never appear), and the log does not stop there: the session restarts and logs normally for 6 more seconds.
- An LMK kill leaves no stack trace at all. This export has two complete ones.

### What the diagnostics PROVED

This is the **first real stack trace ever captured** for the phone crash. The deep-diagnostics batch (commit `b4bbf3dd`, pushed 2026-12-05 08:14 PKT) worked exactly as designed: the `CrashHandler` + NeoLog replay put both `E/crash` entries with full stacks into the export, the 7 tab-create stages proved creation completes, and the memory snapshot + trim logging proved memory was not the cause. Before this build, the owner had only "it crashes on every tab" — now the crash has a name, a file, and a line.

---

## 4. Crash loop

The loop is mechanical:

1. **Crash 1** (10:07:36) kills the app while the google.com tab is open. The tab is persisted as the current tab.
2. **Restart** (10:07:40) restores that same tab (`tab-create … url=www.google.com` at 10:07:40.793) and the page loads again.
3. Google posts the same `ArrayBuffer` message on load → the same `message.data` read throws → **crash 2** (10:07:42), ~2 s after restart.
4. **Restart 2** (10:07:45): the crash-loop guard (tab-crash lifecycle) has now seen the tab crash twice, drops it, and opens a fresh tab on `home` — no page posts an `ArrayBuffer` message, so the app stays up.

That is also why the owner experienced "crash on every tab": it was never tab-specific. **Any** tab whose page posts an `ArrayBuffer` message through the bridge listener dies the same way, on load, every time. Google search just happens to do it on every load. Tabs that never post such a message (e.g. the home tab) never crash — which is also why the emulator suites, which never loaded a page that posts `ArrayBuffer` messages through this listener, saw zero crashes.

---

## 5. Fix

### 5.1 Research — what 1DM does (Lane A)

1DM's listener (`decompiled/classes-dex/sources/acr/browser/lightning/view/ServiceWorkerDownloadBridge.java`, `lambda$install$0`, ~line 327) **never calls an accessor blind**: it reads the message's type field first (`uz7.f12030`: 0 = String, 1 = ArrayBuffer) and only then calls the matching accessor — `receive(…)` for type 0, `receive(bArr, …)` for type 1 (and only when `binaryMessages` is on). Its message wrapper is the same shape as AndroidX `WebMessageCompat`: the data accessor calls a type check and throws `IllegalStateException("Wrong data accessor type detected. …")` on mismatch. The fix below mirrors that dispatch in our own code — no 1DM code copied.

### 5.2 WebMessage semantics — the puzzle, resolved (Lane A, proven)

From `androidx.webkit:webkit:1.18.0` (this project's own Gradle cache), via `javap` + a runnable Java test against the exact jar:

- `getData()` → `checkType(TYPE_STRING)` — **throws** unless the type is STRING.
- `getArrayBuffer()` → `checkType(TYPE_ARRAY_BUFFER)` — **throws** unless the type is ARRAY_BUFFER.
- `getType()` returns `mType` (0 = STRING, 1 = ARRAY_BUFFER) and **never throws** — it is the only safe first read.

So the pre-fix lambda was broken for **both** payload types, not just ArrayBuffer: a String message reads `message.data` fine, then throws at `message.arrayBuffer` (`"ArrayBuffer expected, but got String"`). The phone log shows only the ArrayBuffer variant because that was the first message Google's page posted; a `hello` would have crashed it the same way a moment later. (Lane B's regression test independently reaches the same conclusion — its String test also fails pre-fix.) The fix shape follows from this: dispatch on `message.type` before touching either accessor — exactly what 1DM does.

### 5.3 Who posts the ArrayBuffer (Lane A, from `ServiceWorkerDownloadJs.kt`)

- **Our own script, legitimately:** `postBinary(out.buffer)` in `sendChunkBinary` — but only after a `prepare` + `pull`, i.e. only during an active SW download. No prepare happened on the google.com load, so our script is ruled out for the 10:07 crash.
- **Anyone else in the page:** the listener name is a per-install random UUID (`__ndmWorker_<uuid>`), so no page code can target it by name — but the object is injected as a property of `window`, so it is enumerable/discoverable by any script running in the page (Google's own, ads, third-party). Any such script can post any payload type. The sender of the 10:07 ArrayBuffer is **unidentified** (it arrived ~1.2 s after `page-started` on google.com, before any download was prepared); the fix holds regardless of sender, which is the point of the backstop.

### 5.4 The fix (all line numbers post-fix)

**`fulguris-core/.../sw/ServiceWorkerDownloadBridge.kt` (1132 → 1242 lines):**

- **:334–356 — type-safe listener + never-throw backstop.** `when (message.type)`: `TYPE_STRING` → `onPostMessage(message.data, null, …)`; `TYPE_ARRAY_BUFFER` → `onPostMessage(null, message.arrayBuffer, …)`; unknown type → logged + dropped. The whole body is wrapped in `catch (t: Throwable)` → `logBridgeEvent("decision=ignored-after-error …")`, never rethrows. Bytecode-verified on the fresh compile: `getType()` is invoked first, `getData()` only on the string branch, `getArrayBuffer()` only on the binary branch.
- **:118 — `SwBridgeDeps.onBridgeEvent: (String) -> Unit = {}`** (new seam, default no-op; `DirectContext`'s hidden-WebView bridge inherits it via `bridgeDeps`).
- **:630–643 — `logBridgeEvent(detail)`** writes to FulgurisLog (logcat) **and** the `onBridgeEvent` seam (runCatching-guarded); `originHostOf()` returns host-only, never a full URL.
- **:652–678 — `onPostMessage` guards now log binary drops:** `ignored-subframe`, `ignored-origin-mismatch` (binary only; String messages stay silent, as today).
- **:715–754 — `receiveBinary` logs every outcome:** `ignored-malformed`, `ignored-bad-document`, `ignored-document-mismatch`, `ignored-no-prepared-download`, `chunk-offered` (id truncated to 36 chars for the log only; the lookup still uses the full id — zero behaviour change for valid traffic).
- **Sweep fixes in the same file:** `:789` `receiveHello` — `onDocumentChanged?.invoke(doc)` (unguarded host callback, JS-reachable via `hello`) now runCatching-guarded; `:602` `command()` Runnable — `catch (e: Exception)` widened to `catch (t: Throwable)` so an `Error` from `evaluateJavascript` closes the prepared download instead of escaping onto the main thread.
- **Sweep — checked, no change needed:** `receiveText` (JSON parse already runCatching; `opt*` never throws); `parseBinaryChunk` (bounds checked before `String(…)`; JSON runCatching); `receiveReady` → `Prepared.onReady` already runCatchings the callback; `Prepared.close/receiveChunk/writeTo` (designed throwers on the engine thread, not JS callbacks; `close()`'s `runCatching` covers release/`onClosed`); `interceptProbe`/`originOf`/`bareOriginOf` (not page-JS-reachable; `Uri.parse` already guarded); `install()` (all three platform calls already runCatching). Behaviour for valid messages is identical: String JSON flows as today, binary chunks flow as today.

**Sibling bridges — REPORT ONLY (Lane A; not fixed, out of scope):**

- **BlobDownloadBridge, `WebViewEx.kt:142`** — no WebMessage-style accessor throw, but a throw path: unguarded `onBlobDownload` callback + host calls posted to the main `Handler` (`onData` :145–149, `onTooLarge` :160–172, `onProgress` :198–204, `onConfirmDownload` :219–233) — a throwing consumer/host would kill the main thread; needs try/catch around the posted callbacks.
- **NestedScrollBridge, `WebViewEx.kt:134`** — SAFE: single Boolean assignment, no throw path.
- **`_ndmPickerBridge` / `HideElementPickerBridge`, `HideElementPicker.kt:169–186`** — SAFE: both methods try/catch `Exception` ("Never throw into the page").
- **`_ndmBridge` / `JsBridge`, `JsBridge.kt`** — SAFE for Exception-class throws: every `@JavascriptInterface` method is wrapped in try/catch `Exception` ("Never throw into the page"). Caveat, same as elsewhere in the codebase: `Error`-class throws (e.g. `StackOverflowError`) are not caught.

### 5.5 Advanced logs → NeoLog (owner order 10:13 PKT — "advanced logs in the APK")

The bridge reports every non-String message (payload type + decision) to the host, which logs it in NeoLog — the phone Debug-logs export shows what the bridge did instead of a crash. Wiring (coordinator, following the `onTabCreateStage` / `onNavigationStalled` seam pattern):

- **`fulguris-core/.../FulgurisHost.kt` — new default no-op** `fun onSwBridgeMessage(tab: WebPageTab, detail: String) = Unit` (next to `onNavigationStalled`).
- **`fulguris-core/.../view/WebPageTab.kt` `installServiceWorkerBridge()`** — `ServiceWorkerDownloadBridge(SwBridgeDeps(onBridgeEvent = { detail -> runCatching { host.onSwBridgeMessage(this, detail) } }))` (+ `SwBridgeDeps` import).
- **`app/.../neo/FulgurisBrowserHost.kt` — override next to `onTabCreateStage`** — `NeoLog.i(LogTags.BROWSER, "sw-bridge tab=${tab.id} $detail")`.

**Exact new log lines** (NeoLog once wired; FulgurisLog/logcat regardless: tag `Fulguris`, level `W`, message `SW bridge: <detail>`):

| Situation | `<detail>` (exact format) | Example |
|---|---|---|
| Stray ArrayBuffer, not our chunk format | `type=arraybuffer size=<n> decision=ignored-malformed` | `type=arraybuffer size=41 decision=ignored-malformed` ← what the 10:07 google.com ArrayBuffer would have produced |
| Binary, bad/missing document | `type=arraybuffer size=<n> decision=ignored-bad-document id=<id36>` | `type=arraybuffer size=128 decision=ignored-bad-document id=` |
| Binary, stale/other document | `type=arraybuffer size=<n> decision=ignored-document-mismatch id=<id36>` | `type=arraybuffer size=128 decision=ignored-document-mismatch id=abc…` |
| Binary, no prepared download | `type=arraybuffer size=<n> decision=ignored-no-prepared-download id=<id36>` | `type=arraybuffer size=128 decision=ignored-no-prepared-download id=abc…` |
| Legit chunk offered | `type=arraybuffer size=<n> decision=chunk-offered id=<id36> seq=<n> end=<bool> bytes=<n>` | `type=arraybuffer size=33284 decision=chunk-offered id=abc… seq=0 end=false bytes=32768` |
| Binary from subframe | `type=arraybuffer size=<n> decision=ignored-subframe origin=<host>` | `type=arraybuffer size=128 decision=ignored-subframe origin=www.google.com` |
| Binary, origin mismatch | `type=arraybuffer size=<n> decision=ignored-origin-mismatch origin=<host>` | `type=arraybuffer size=128 decision=ignored-origin-mismatch origin=evil.example` |
| Unknown payload type | `type=unknown(<n>) decision=ignored-unknown-type mainFrame=<bool> origin=<host>` | `type=unknown(2) decision=ignored-unknown-type mainFrame=true origin=www.google.com` |
| Backstop catch (any throw) | `decision=ignored-after-error error=<SimpleName>: <msg, max 120 chars>` | `decision=ignored-after-error error=IllegalStateException: Wrong data accessor type detected. String expected, but got ArrayBuffer` |

Volume: one line per non-String message, including each legit chunk during an SW download (~1 line per 32 KiB streamed). No payload content and no full URL is ever logged.

### 5.6 Regression tests (Lane B)

**New file `fulguris-core/src/test/.../sw/ServiceWorkerBridgePostMessageTest.kt` (272 lines, 4 tests, Robolectric style matching the existing sw/ tests; kotlinc compile exit 0):**

| # | Test | Line |
|---|---|---|
| 1 | `arrayBuffer message does not crash and the bridge stays alive` (THE regression test) | 131 |
| 2 | `string hello and scope flow through the captured listener` | 157 |
| 3 | `malformed binary messages are ignored without throwing` | 185 |
| 4 | `messages from a subframe or a foreign origin are ignored through the listener` | 216 |

Infra reused: `SwBridgeTestDeps.kt` (`TestPlatform`, `ManualScheduler`, `installedBridge()`); the listener is captured via the `addWebMessageListener` deps seam. Real-`WebMessage` path verified possible, not assumed: Lane B decompiled androidx.webkit 1.18.0 — `WebMessageCompat` is pure Java, `WebMessageCompat(byte[])` sets `mType=1`, `getData()` throws the exact phone exception — so `new WebMessageCompat(...)` objects delivered through the captured listener reproduce the exact crash path under Robolectric. Pre-fix-fails / post-fix-passes: test 1 fails pre-fix (the lambda evaluates `message.data` first → the exact phone exception); test 2 ALSO fails pre-fix for the mirror-image reason (String reads `message.data` fine, then `message.arrayBuffer` throws) — a bare try/catch around the old two-accessor read would NOT pass them (messages would be swallowed, the `hello`/`scope`/chunk assertions would fail), so both tests only pass with a genuine type-safe read. **Note:** no NeoLog assertion was added — there is no logging seam in the test tree to observe (the `onBridgeEvent` seam is a production deps hook; a log assertion via a fake deps would be a small follow-up).

### 5.7 Verification status

- Lane A: kotlinc compile of the bridge file PASS (exit 0, zero warnings/errors; bytecode check confirms the type-first dispatch).
- Lane B: kotlinc compile of the new test file (+ `ServiceWorkerProbeTest.kt` control) PASS (exit 0).
- **Parent gate pending (Gradle, not run by this batch):** `:fulguris-core` scoped tests (new `ServiceWorkerBridgePostMessageTest` + existing sw/ tests) + `:app` scoped (host override) + assembleDebug, then push + CI. **No E2E** — owner order 10:13 PKT stopped emulator E2E entirely; he tests all fixes himself on his phone.

---

## 6. What this changes for the owner

The crash is fixed at the bridge — no more death when a page posts an `ArrayBuffer` message — but the fix only reaches his phone after it is verified: CI must go green on the fix batch, then a new release build is produced and handed over. The deep-diagnostics logging that caught this crash stays in the app, so if anything like it ever happens again, the next export will carry the stack trace instead of silence.

---

## Sources

- `phone-crash-log-20261205-1007.txt` — owner-sent Debug-logs export (2026-12-05 10:07:58 PKT).
- `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/sw/ServiceWorkerDownloadBridge.kt` — `install()` `:282`, listener lambda `:311`, `onPostMessage()` `:589`, `receiveBinary()` `:630`, `parseBinaryChunk()` `:652`.
- `proof-phone-crash-deep-diag.md` — the diagnostics batch this log proves (diagnosis key + owner steps).
- `proof-phone-verdict-3-diagnosis.md` — §Bug A (hypotheses A-1 / A-2 / A-3) ruled on in §3 above.

## Parent verification (2026-12-05 10:29–10:33 PKT)

- `:fulguris-core` scoped **96/0** (incl. new `ServiceWorkerBridgePostMessageTest` **4/0**).
- `:app` scoped **187/0** (logging tests + host/handoff/NeoState suites).
- `assembleDebug` green.
- Push HELD until the CI-fix-38 batch reports — both batches go in ONE push + ONE CI (owner wants minutes saved), then ONE release build with advanced logs for his own testing. No E2E (owner stopped it 10:13 PKT).
