# Spec 025 — 1DM logic parity: OUR UI + 1DM logic (planning spec)

Date: 2026-12-02. Planning lane (step 2 of the owner's order). Decompilation DONE
(FEATURE_MAP.md 722 lines, DECOMPILE.md 402 lines, REPORT.md §9 verdict).
Implementation has NOT started — this spec + `1dm-parity.md` + `plan.md` are
the plan the implementation lanes build from.

## Goal

**OUR UI + 1DM logic.** NeoDM keeps its own Chrome-like Compose UI
(`BrowserScreen`, `OmniboxBar`, `TabSwitcherScreen`, NTP, Downloads,
Settings). The backend logic becomes 1DM's — every feature from the
decompiled 1DM 20.0, re-implemented line-by-line in NeoDM's own code, nothing
missed (owner bar, 2026-12-02 13:33 PKT: "ek lafz b miss ni krna").

Owner architecture decision (2026-12-02 13:46 PKT): "Ui hamara hi hoga lekin
pichla logic poora 1dm ka hoga ok. Browser to 1dm b flugris hi use krta hai."
Owner order (2026-12-02 13:30 PKT): (1) FULL decompilation + convert every
1DM feature into a code blueprint, (2) planning, (3) apply in NeoDM.
This spec is step 2.

## Lineage correction (recorded — do not re-litigate)

**1DM is the original Lightning browser codebase (`acr.browser.lightning`),
NOT Fulguris.** Evidence (FEATURE_MAP §0, DECOMPILE.md headline): 335
`acr.browser.lightning` classes; `BrowserActivity` (abstract) with
`MainActivity`/`IncognitoActivity` extending it; `LightningView`;
`EWebView extends ThemedWebView`; **zero** occurrences of "fulguris"/"slion"
in all decompiled Java and in `res/values/strings.xml`; no
`WebBrowserActivity`, no `TabsDrawerView`, no `MenuPopupWindow`.

The owner's instinct ("hum wohi use kr rhe hain") is right in family and
wrong in name: Lightning is the common ancestor. Fulguris forked Lightning
and restructured it (new `fulguris` package, `WebBrowserActivity`, removed
`LightningView`/`BrowserActivity`). 1DM kept the Lightning line directly.

**Consequence:** 1DM's logic does NOT map class-for-class onto NeoDM's
`:fulguris-core` (which is Fulguris 2.1.3-shaped). It maps at the
**logic/behaviour level**: the concepts are the same family (tab view +
WebView clients + TabsManager + presenter/UIController + per-site settings),
but the class names, package structure, and activity layer differ. Every
blueprint in FEATURE_MAP therefore maps to NeoDM's **equivalent owner**, not
to a 1:1 file. Where NeoDM already has the equivalent (e.g.
`FulgurisBrowserHost`, `NeoState`, `MediaSniffer`), the blueprint says
"extend this"; where it doesn't exist (e.g. document-start script engine,
SW bridge, filter engine), it says "new class in this module".

## Clean-room rule (non-negotiable)

- **No 1DM code, strings, assets, or resources are pasted into NeoDM.**
  Every blueprint is a re-implementation spec in our own words. The
  decompiled output stays under `~/workspace/research_notes/1dm/` for
  analysis only.
- **No 1DM branding, no 1DM strings, no 1DM assets.** The NTP G-logo
  (spec 021 C-01) still needs the official Google asset from the owner —
  do not draw one.
- **No Firebase / remote config.** 1DM references
  `https://idmf-20146.firebaseio.com`; NeoDM has no equivalent and must not
  add one. List updates come from the public list URLs (§7), not from a
  vendor backend.
- **No "world's first most intelligent" copy** (standing rule — NIA is
  ambition, not user-facing copy).
- **No mock/fake data in the real product** (standing rule — the Grabber,
  the player, and the download list show only real captured/downloaded
  data).
- **Do not resurrect 1DM's own download stack or Fulguris's download
  stack.** NeoDM's engine stays (`:core-engine`); 1DM's logic is layered
  onto it (§26), not swapped in. The Ketch engine-swap question is a
  separate owner decision — not this spec.

## Scope

**In scope (all of it, in the batch order in `plan.md`):**

- §1 WebView engine settings (settings applier, 20-step preferences, UA
  switching, crash-recovery entry point).
- §2 Request pipeline (18 steps, single choke point, resource list,
  referer/header cache).
- §3 Document-start script overrides (7 scripts + JsBridge + blob
  registry).
- §4 Service-worker downloads (bridge + page-side JS + DirectContext).
- §5 Media detection (three-input sniffer: intercept records + AJAX/fetch
  capture + Connect/Extract probes).
- §6 Grabber + PageResourceList.
- §7 Ad-blocker (3-engine model, filter compiler, 20-list seed, loadurl
  rules, cosmetics, AdGuard scriptlets from PUBLIC resources, blocked
  notice).
- §8 Popup blocking (JS layer + native veto + per-site pref + notice).
- §9 Download hand-off (listener, DownloadInfo builder, skip-editor,
  editor extensions, system-downloader option, no-silent-gate rule).
- §10 Expired-link refresh.
- §11 Resume after kill / boot + scheduler + service command protocol.
- §12 Tabs (placement next to parent, restore model, closed-tab restore).
- §13 Renderer crash extensions (retry tracking, crash-loop URL deletion).
- §14 SSL errors (cancel-first, per-tab SslState, per-site ignore).
- §15 Permissions (3-state model, transient map, JS dialogs, file
  chooser, WebRTC guard) — **including spec 022 deferred P-2/P-3**
  (permission store-key normalisation + pending-request queue), which §15
  requires. This is flagged to the owner in the Beta.6 handover.
- §16 Overlay video player (Media3, OUR Compose overlay, PiP/background,
  subtitles, EQ).
- §17 Password manager + autofill.
- §18 Userscripts.
- §19 Translator + reader mode + long-press + hide-element + text viewer +
  URL-to-app mapping (+ find-in-page verify).
- §20 VPN / custom DNS — custom DNS first; full VPN-based blocking only
  on the user's explicit opt-in (system VPN permission + in-app
  explanation).
- §21 Per-site settings model (90 fields, bit stores, subdomain
  inheritance) — minimal model in Batch A, full model in Batch J.
- §22 Settings inventory (map 1DM's 9 fragments onto OUR Settings).
- §23 Torrent — **PLAN ONLY, do not build** (owner deferred torrent until
  after Alpha).
- §24 Services, notifications, tiles, backup (+ logcat attachment,
  version check, manifest flags).
- §25 Start page — **nothing from 1DM's start page** except reverse-image
  search wiring + voice-result delivery. OUR NTP stays.

**Deliberate divergence from 1DM (recorded, not a bug):**

- NeoDM **keeps the warn-before-data dialog** (spec 023 B-01 fix).
  1DM has no such gate — but the dialog is a mobile-data cost guard the
  owner wanted, not a bug. The no-silent-gate rule means the dialog must
  always appear whenever a capture is pending (never silently park).
  The gate stays; the silence goes.

**Out of scope (do NOT build):**

- Spec 024 Fulguris default-UI port — **CANCELLED** by the owner's
  13:46 PKT decision. No `WebBrowserActivity`, no `TabsDrawerView`, no
  `MenuPopupWindow`, no Fulguris XML layouts. OUR UI stays. (The spec 024
  survey, port decisions, and 31 drawables remain on disk as reference;
  the drawables may be reused for OUR browser menu/toolbar or removed if
  unused — the implementation lane decides.)
- Ketch/Fetch engine swap (separate owner decision; deep research done
  2026-12-02, Ketch #1 — deferred, not dropped).
- Torrent build (§23 — plan only).
- VPN-based blocking until the user explicitly opts in (§20).
- Spec 022 deferred rows D2, D4, D5, L1, L3, O1 (still need the owner's
  eyes before building — standing rule). P-2/P-3 are the exception above.
- C-01 "G" logo (still blocked on the official asset).

## Verification rules (standing rules, non-negotiable)

- **Scoped tests only — no full `:app` suite** (OOM rule). Small batches
  (≤5 classes). Every wiring change gets a regression test. JUnit XMLs
  parsed with a real parser (ElementTree), never regex; verify XML
  freshness by mtime.
- **Delta testing only:** test only what changed/new.
- **Code must be written correctly the first time.** Fix ALL errors in
  one batch — no revert-and-reapply, no push-and-watch-fail cycles.
- **Device proof is the owner's phone verdict** — nothing is VERIFIED
  until he confirms it on his phone.
- **No SSH/VPS/push by lanes** (parent handles push + build). No
  `pkill -f` with a pattern in your own command line.
- **Beta staging:** Beta.6 = batches A–H (the stability core). Beta.7 =
  batches I–L (player, per-site full, P2 features). Torrent (M) after
  Alpha, on the owner's go-ahead. See `plan.md`.

## Build environment constraints (recorded — implementation lanes read this)

From the spec 024 lane (verified in `~/.gradle/caches`): the Gradle cache
holds NO `databinding-runtime`/`-adapters`, NO RxJava 2/3, NO
`androidx.recyclerview`, NO `com.google.android.material:material` (Views),
NO `androidx.preference`, NO `androidx.constraintlayout`, NO Timber, NO
jsoup; the sandbox proxy cannot fetch new artifacts (TLS MITM cert
failure). AppCompat IS cached (1.6.1/1.7.0). Media3 ExoPlayer 1.11.1 IS
in the version catalog and already a `:feature-downloads` dependency.

Consequences: (a) no DataBinding, no RxJava, no RecyclerView in new code
— coroutines/Flow + Compose + LinearLayout/ScrollView only; (b) any NEW
Maven artifact (FFmpeg, libtorrent4j, AdGuard resources as a library)
cannot be fetched on this VM — it must be fetched via the VPS/CI build
or vendored, and its licence verified first (see open questions in
`plan.md`); (c) AdGuard scriptlet resources are fetched as public files,
not as a Maven artifact.

## Sources

- `~/workspace/research_notes/1dm/FEATURE_MAP.md` (722 lines, 28 sections
  §0–§28) — the blueprint. Every batch in `plan.md` cites its FEATURE_MAP
  section.
- `~/workspace/research_notes/1dm/DECOMPILE.md` (402 lines) — Section 7
  checklist answers with traceable evidence.
- `~/workspace/research_notes/1dm/REPORT.md` (§9 verdict) — public-source
  claims + corrections + still-unconfirmed list.
- `~/workspace/project-neo/specs/024-fulguris-default-ui/` — inventory.md
  (survey), proof.md (HOLD state), spec.md (CANCELLED UI port + recorded
  port decisions, superseded by this spec for the UI, kept as reference
  for the engine seam).

## Owner decision — strip our previous features, base first (2026-12-02 14:21–14:22 PKT)

"1dm k saare k saare features neodm ma lga do completely. Aur hamaare jo
pehle features the wo sb khatam krdo qk wo baad ma phir naye architecture
k baad planing krke lgayen ge. Dual connection, Ai mcp, Nia wgera wgera.
Ye khatam krdo qk pehle base stable kren ge. Phir ye add kren ge. 1dm ki
trha pehle browser aur engine kaam kre stable phir ye features lgayen ge
future ma."

- **ALL 1DM features go in completely** — the 489-row parity checklist
  (1dm-parity.md) is the scope. No 1DM feature is dropped.
- **REMOVE from the tree (strip, Lane 2 does it first, before G2/H):**
  - Dual connection (NeoNet panel UI + config + engine hooks; the Phase B
    real engine was never built).
  - AI MCP / Muse-connect (`:mcp` module + Settings AI-access + relay
    pairing + all wiring).
  - NIA (Settings toggle + NiaAdaptive + adaptive logic + NIA tests;
    engine falls back to safe fixed defaults, the current NIA-OFF path).
- **Record:** everything removed goes into `removed-features.md` (what,
  where it lived, what the future re-addition needs) — the record the
  future planning uses.
- **Do NOT remove:** browser UI, download engine core (segmented,
  pause/resume, queue, speed limits), Grabber/media sheet,
  LinkRefreshFlow, Debug logs, onboarding, or any 1DM feature.
- **Future:** these features come back AFTER the base (browser + engine)
  is stable, planned on the new architecture. They are deferred, not
  cancelled.
