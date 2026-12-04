package com.dreamsofts.neodm.fulguris.documentstart

import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog
import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * The document-start script engine (spec 025 Batch D, §3 — 1DM's
 * `LightningDocumentStartJavaScript`, re-implemented clean-room).
 *
 * 1DM installs seven override scripts at document start through
 * AndroidX `DOCUMENT_START_SCRIPT`; the scripts are combined by a
 * 7-bit mask into one of 128 cached combinations. This object is
 * the same engine in NeoDM's own code: the same mask, the same
 * cache shape, and NeoDM's own JavaScript, written from the
 * FEATURE_MAP description of what each script does — never pasted
 * from 1DM.
 *
 * The scripts (bit → script):
 * - 1 AJAX — XHR/fetch interception, small-JSON URL scan, DDOS
 *   exemption, blocked-XHR neutering (§3.1).
 * - 2 POPUP — `window.open` wrapper + `prepareWindowOpen` token
 *   (§3.4, §8 row 1).
 * - 4 WEBSOCKET — `WebSocket` Proxy, allow check, exact
 *   DOMException (§3.8).
 * - 8 VIEWPORT — viewport meta rewrite, top window only (§3.7).
 * - 16 TEXT_SELECTION — force-enable text selection / copy-paste
 *   (§3.6).
 * - 32 RESOURCE_TYPE_HINTS — MutationObserver + batched URL
 *   reports (§3.5).
 * - 64 DDOS_CHECK — Cloudflare challenge evidence, top window
 *   only (§3.3).
 *
 * The blob registry (`window.__ndm_blobs`, §3.2) is infrastructure,
 * not one of the seven bits: it is part of EVERY combined script,
 * including mask 0. The same holds for the WebRTC leak guard
 * (§15/§16.3): it is part of every combined script and decides
 * per site at run time from the bridge. The long-press capture
 * script (§19) is a separate install with its own nonce.
 *
 * The bridge the scripts talk to is `window._ndmBridge` (the
 * [JsBridge], added by the tab with that name). The scripts read
 * their per-site modes from it at install time, so a combined
 * script stays generation-independent: the per-site variation
 * happens inside each script's runtime mode checks, and the
 * install is static — `installStaticDocumentStartScripts`.
 *
 * Constants that must match 1DM exactly (FEATURE_MAP §3):
 * [FETCH_BODY_MAX_BYTES] 2,097,152 (2 MiB); hint batches of 32;
 * 4096 tracked hint elements; 307,200-byte DDOS navigation
 * heuristic; blob caps 5 entries / 50 MiB.
 */
object DocumentStartScripts {

    /** Bit 1 — the AJAX/fetch override (§3.1). */
    const val BIT_AJAX = 1

    /** Bit 2 — the popup override (§3.4). */
    const val BIT_POPUP = 2

    /** Bit 4 — the WebSocket override (§3.8). */
    const val BIT_WEBSOCKET = 4

    /** Bit 8 — the viewport override (§3.7). */
    const val BIT_VIEWPORT = 8

    /** Bit 16 — the text-selection override (§3.6). */
    const val BIT_TEXT_SELECTION = 16

    /** Bit 32 — the resource-type-hints reporter (§3.5). */
    const val BIT_RESOURCE_TYPE_HINTS = 32

    /** Bit 64 — the DDOS (Cloudflare challenge) check (§3.3). */
    const val BIT_DDOS_CHECK = 64

    /** All seven bits on. */
    const val MASK_ALL = 127

    /**
     * The fetch/XHR body cap (§3.1): text responses are decoded
     * and reported only up to 2,097,152 bytes (2 MiB); larger
     * bodies are reported as metadata only. The same bound caps
     * the bridge's small-JSON scan.
     */
    const val FETCH_BODY_MAX_BYTES = 2_097_152

    /** The resource-type-hints batch size (§3.5): 32 URLs per report. */
    const val RESOURCE_HINT_BATCH_SIZE = 32

    /** The resource-type-hints element cap (§3.5): 4096 tracked elements. */
    const val RESOURCE_HINT_MAX_ELEMENTS = 4096

    /**
     * The DDOS navigation heuristic (§3.3): a navigation whose
     * decoded body is over 307,200 bytes is NOT a challenge page.
     */
    const val DDOS_NAVIGATION_MAX_BYTES = 307_200

    /** The blob registry entry cap (§3.2): 5 entries. */
    const val BLOB_REGISTRY_MAX_ENTRIES = 5

    /** The blob registry size cap (§3.2): 50 MiB total. */
    const val BLOB_REGISTRY_MAX_BYTES = 50L * 1024 * 1024

    /**
     * The forbidden request-header list (§3.1 — a behaviour spec,
     * verbatim): the AJAX override never records these headers.
     * `access-control-request-*`, `proxy-*` and `sec-*` are
     * prefixes, the rest are exact names (lowercased).
     */
    val FORBIDDEN_HEADERS: Set<String> = setOf(
        "accept-charset",
        "accept-encoding",
        "access-control-request-headers",
        "access-control-request-method",
        "connection",
        "content-length",
        "cookie",
        "cookie2",
        "date",
        "dnt",
        "expect",
        "host",
        "keep-alive",
        "origin",
        "referer",
        "set-cookie",
        "te",
        "trailer",
        "transfer-encoding",
        "upgrade",
        "via",
    )

    /** The forbidden-header prefixes (§3.1). */
    val FORBIDDEN_HEADER_PREFIXES: List<String> = listOf(
        "access-control-request-",
        "proxy-",
        "sec-",
    )

    /**
     * True when a request header name must not be recorded (§3.1):
     * an exact forbidden name, or a forbidden prefix.
     */
    fun isForbiddenHeader(name: String): Boolean {
        val lower = name.lowercase()
        if (lower in FORBIDDEN_HEADERS) return true
        return FORBIDDEN_HEADER_PREFIXES.any { lower.startsWith(it) }
    }

    /**
     * The blob registry (§3.2): `window.__ndm_blobs`, a
     * `Map url → {blob, metadata, removed, owners:Set}` with a cap
     * of 5 entries / 50 MiB total, LRU touch (delete + re-set),
     * ownerless eviction when over either cap. API: `put(url, blob
     * [, fileInfo])`, `get(url)`, `getMetadata(url)`,
     * `remove(url)` (marks removed), `retain(url, owner)`,
     * `release(url, owner, remove)`. Fragments (`#…`) are stripped
     * from keys. Wraps `URL.createObjectURL` (registers) and
     * `URL.revokeObjectURL` (marks removed). Installed as part of
     * every combined script.
     */
    val BLOB_REGISTRY_SCRIPT: String = """
(function(){
  if (window.__ndm_blobs) return;
  var MAX_ENTRIES = 5;
  var MAX_BYTES = 52428800;
  var store = new Map();
  var totalBytes = 0;
  function stripFragment(url){ var i = url.indexOf('#'); return i === -1 ? url : url.substring(0, i); }
  function captureMetadata(blob, fileInfo){
    var size = 0, type = '';
    try { size = blob.size || 0; } catch (e) {}
    try { type = blob.type || ''; } catch (e) {}
    var fileName = '', extension = '';
    if (fileInfo && fileInfo.fileName) { fileName = fileInfo.fileName; }
    else if (blob && typeof blob.name === 'string') { fileName = blob.name; }
    if (fileName) { var dot = fileName.lastIndexOf('.'); if (dot !== -1) extension = fileName.substring(dot + 1).toLowerCase(); }
    return { fileName: fileName, extension: extension, mimeType: type, size: size, isFile: !!(blob && typeof blob.name === 'string') };
  }
  function evictOwnerless(){
    var entries = Array.from(store.entries());
    for (var i = 0; i < entries.length; i++) {
      if (store.size <= MAX_ENTRIES && totalBytes <= MAX_BYTES) break;
      var key = entries[i][0], entry = entries[i][1];
      if (entry.owners.size === 0) { store.delete(key); totalBytes -= entry.metadata.size; }
    }
  }
  function touch(key, entry){ store.delete(key); store.set(key, entry); }
  var registry = {
    put: function(url, blob, fileInfo){
      var key = stripFragment(String(url));
      var existing = store.get(key);
      if (existing) totalBytes -= existing.metadata.size;
      var metadata = captureMetadata(blob, fileInfo);
      var entry = { blob: blob, metadata: metadata, removed: false, owners: new Set() };
      // Audit D4 (2026-12-03): a re-put is an LRU touch — the old
      // entry must be deleted first, or `Map.set` on an existing
      // key keeps its ORIGINAL insertion order and the entry is
      // evicted as if it were never touched.
      store.delete(key);
      store.set(key, entry);
      totalBytes += metadata.size;
      evictOwnerless();
      return key;
    },
    get: function(url){ var e = store.get(stripFragment(String(url))); return e && !e.removed ? e.blob : null; },
    getMetadata: function(url){ var e = store.get(stripFragment(String(url))); return e ? e.metadata : null; },
    remove: function(url){ var e = store.get(stripFragment(String(url))); if (e) e.removed = true; },
    retain: function(url, owner){ var key = stripFragment(String(url)); var e = store.get(key); if (e) { touch(key, e); e.owners.add(owner); } },
    release: function(url, owner, remove){
      var key = stripFragment(String(url));
      var e = store.get(key);
      if (!e) return;
      e.owners.delete(owner);
      if (remove) e.removed = true;
      if (e.removed && e.owners.size === 0) { store.delete(key); totalBytes -= e.metadata.size; }
    }
  };
  window.__ndm_blobs = registry;
  var origCreate = URL.createObjectURL.bind(URL);
  URL.createObjectURL = function(blob){
    var url = origCreate(blob);
    try { registry.put(url, blob); } catch (e) {}
    return url;
  };
  var origRevoke = URL.revokeObjectURL.bind(URL);
  URL.revokeObjectURL = function(url){
    try { registry.remove(String(url)); } catch (e) {}
    return origRevoke(url);
  };
})();
""".trimIndent()

    /**
     * The AJAX/fetch override (§3.1, bit 1). Guard
     * `window.__ndm_ajax_installed`, requires `XMLHttpRequest`.
     * Mode from `getAjaxOverrideMode(topDocUrl)`: bit 1 =
     * capture/log, bit 4 = relay. Neither bit means no install;
     * bit 4 alone installs the script with capture off (the relay
     * still runs — the relay, not the capture, decides). The
     * override patches `XMLHttpRequest.prototype` (`open`/`send`/
     * `abort`/`setRequestHeader`/`overrideMimeType` — audit
     * A6/A13, 2026-12-03: the prototype patch, not a factory
     * constructor, so no call path can bypass it and `instanceof`
     * / the static constants stay the platform's); request headers
     * are tracked except the forbidden list; `logXHR` marks every
     * request with its ORIGINAL URL (audit D1: a blocked XHR's
     * neutered blob URL is never logged or reported); `load`/
     * `loadend` listeners are attached once per instance with a
     * per-send epoch (audit D2: a re-sent XHR reports exactly
     * once); `fetch` reads the method and headers from a `Request`
     * object as well as from `init` (audit A12) and never throws
     * synchronously (audit D3: a sync throw becomes a rejected
     * promise); text bodies are capped at 2,097,152 UTF-8 BYTES
     * (audit A12, not UTF-16 chars). A blocked XHR has its
     * `open()` rewritten to a cached blob `about:blank` URL — the
     * request is neutered, not merely blocked. DDOS-check URLs
     * bypass the allow check.
     * `checkIDMDDOSEarly` (top window only) reads
     * `window._cf_chl_opt` → `checkDDOSPage`. fetch is wrapped in
     * a Promise: responses are observed via wrapped
     * `text()`/`json()`/`arrayBuffer()`/`clone()`; metadata is
     * reported immediately (setTimeout 0) if the body is never
     * read; a read body is reported once (`bodySent` flag). Text
     * responses (content-type text wildcard, `json`, `xml`,
     * `javascript`, `mpegurl`) are decoded up to 2,097,152 bytes
     * and reported; otherwise only metadata. A disallowed fetch is
     * rejected with `TypeError("Failed to fetch")`.
     *
     * The relay transport (gap fix 2026-12-03, F-RELAY — 1DM's
     * `window.__idmWebResourceRelay`, NeoDM-named
     * `window.__ndmWebResourceRelay`): when bit 4 is set the
     * script creates the relay object, and relay-eligible requests
     * (async network requests the native relay claims via
     * `bridge.relayShouldRelay`) go through it — `detachXHR` /
     * `restoreXHR` / `sendXHR` / `abortXHR` / `fetch`, with the
     * XHR state saved and restored across `open()` re-entry by
     * `takeNdmXhrRequestState` / `restoreNdmXhrRequestState`
     * (the eight fields: headers, originalUrl — the URL logged
     * at send, 1DM's `__idmAjaxLogUrl` — relayMethod,
     * relayRequestUrl, relayAsync, relayUser, relayPassword,
     * relayEligible). A relayed request skips the allow check
     * (the relay decides) and is never neutered.
     * NeoDM divergences from 1DM, forced by the architecture
     * (the WebView bridge cannot hold a JS object reference, so
     * native code cannot drive a page XHR's state machine): the
     * platform send/fetch still runs after `sendXHR`/`fetch`
     * registers the job — it is the trigger the pipeline's step
     * 18 answers with the relayed response, and no traffic
     * leaves the device for it. `logXHR` still runs for relayed
     * requests (the platform request exists and must be marked
     * XHR-consumed). The platform `abort` always runs (1DM's
     * native side drives the aborted XHR; NeoDM's platform
     * transport is the state machine). `fetch` with
     * `mode: 'no-cors'` is never relayed (an opaque response
     * must stay opaque). This is NOT K4's VPN relay: nothing
     * here routes through a VPN or touches DNS.
     */
    val AJAX_SCRIPT: String = """
(function(){
  if (window.__ndm_ajax_installed) return;
  if (typeof XMLHttpRequest === 'undefined') return;
  var bridge = window._ndmBridge;
  if (!bridge) return;
  var mode = 0;
  try { mode = bridge.getAjaxOverrideMode(bridge.getTopDocumentUrl(location.href, window === window.top)); } catch (e) { mode = 0; }
  if ((mode & 1) === 0 && (mode & 4) === 0) return;
  window.__ndm_ajax_installed = true;
  var MAX_BODY = 2097152;
  var FORBIDDEN = ['accept-charset','accept-encoding','access-control-request-headers','access-control-request-method','connection','content-length','cookie','cookie2','date','dnt','expect','host','keep-alive','origin','referer','set-cookie','te','trailer','transfer-encoding','upgrade','via'];
  var FORBIDDEN_PREFIXES = ['access-control-request-','proxy-','sec-'];
  function isForbiddenHeader(name){
    var n = String(name).toLowerCase();
    if (FORBIDDEN.indexOf(n) !== -1) return true;
    for (var i = 0; i < FORBIDDEN_PREFIXES.length; i++) { if (n.indexOf(FORBIDDEN_PREFIXES[i]) === 0) return true; }
    return false;
  }
  function pageUrl(){ try { return bridge.getTopDocumentUrl(location.href, window === window.top); } catch (e) { return location.href; } }
  function isDdosUrl(url){ try { return bridge.isDDOSCheckQueryParam(pageUrl(), String(url)); } catch (e) { return false; } }
  function isAllowed(url, method){
    if (isDdosUrl(url)) return true;
    try { return bridge.isAjaxConnectionAllowed(pageUrl(), String(url), String(method)); } catch (e) { return true; }
  }
  // Relay helpers (F-RELAY, 2026-12-03 — 1DM's
  // getIDMRequestMethod / getIDMAbsoluteUrl / isIDMNetworkUrl /
  // isIDMRelayRequest, NeoDM-named). The method is normalised
  // the way 1DM normalises it (known verbs upper-cased, anything
  // else kept verbatim) so the relay job's method matches the
  // platform request's method exactly — the pipeline keys the
  // job by (method, URL), and a lowercase 'get' would never
  // match the platform's 'GET'.
  var KNOWN_METHODS = ['DELETE','GET','HEAD','OPTIONS','POST','PUT'];
  function normalizeMethod(m){
    var t = String(m || 'GET');
    var u = t.toUpperCase();
    return KNOWN_METHODS.indexOf(u) !== -1 ? u : t;
  }
  function absoluteUrl(u){
    try { return new URL(u, document.baseURI).href; } catch (e) { return null; }
  }
  // Whether a URL (resolved, or the raw page string when
  // resolution failed — a document without a base URI) is a
  // network URL. The raw fallback matters: the allow check must
  // not depend on resolution succeeding, or a URL the resolver
  // choked on would silently skip the allow check.
  function isNetworkUrl(u){
    return typeof u === 'string' && /^https?:/i.test(u);
  }
  function isSameOrigin(abs){
    try { return new URL(abs).origin === location.origin; } catch (e) { return false; }
  }
  function isRelayRequest(url){
    if (!relay) return false;
    try { return !!relay.shouldRelay(url); } catch (e) { return false; }
  }
  var neuteredBlobUrl = null;
  function neuterUrl(){
    if (!neuteredBlobUrl) { neuteredBlobUrl = URL.createObjectURL(new Blob([''], { type: 'text/plain' })); }
    return neuteredBlobUrl;
  }
  function headersJson(headers){
    try { return JSON.stringify(headers || {}); } catch (e) { return '{}'; }
  }
  function report(method, requestUrl, responseURL, body, contentType, contentDisposition, contentLength, contentRange, headers, source){
    try {
      bridge.handleM3u8Url(String(method), String(requestUrl), String(responseURL || ''), body == null ? null : String(body), contentType || '', contentDisposition || '', contentLength || '', contentRange || '', pageUrl(), headersJson(headers), String(source));
    } catch (e) {}
  }
  function bodyText(xhr){
    try {
      if (xhr.responseType === '' || xhr.responseType === 'text') return xhr.responseText || '';
      if (xhr.responseType === 'json') { try { return JSON.stringify(xhr.response); } catch (e) { return ''; } }
    } catch (e) {}
    return '';
  }
  function trunc(text){
    // Audit A12 (2026-12-03): the 2 MiB cap is BYTES, not UTF-16
    // code units — a 2 MB cap measured in `String.length` lets a
    // multi-byte body through at up to 4x the intended size. Encode
    // to UTF-8, slice the bytes, decode back (the decoder replaces
    // a split multi-byte sequence at the cut with U+FFFD instead of
    // corrupting the tail). Falls back to the old char slice when
    // TextEncoder/TextDecoder are unavailable.
    if (!text) return '';
    if (typeof TextEncoder !== 'undefined' && typeof TextDecoder !== 'undefined') {
      try {
        var bytes = new TextEncoder().encode(text);
        if (bytes.length <= MAX_BODY) return text;
        return new TextDecoder().decode(bytes.subarray(0, MAX_BODY));
      } catch (e) {}
    }
    return text.length > MAX_BODY ? text.substring(0, MAX_BODY) : text;
  }
  function isTextContentType(ct){
    var c = String(ct || '').toLowerCase();
    return c.indexOf('text/') === 0 || c.indexOf('json') !== -1 || c.indexOf('xml') !== -1 || c.indexOf('javascript') !== -1 || c.indexOf('mpegurl') !== -1;
  }
  // Audit A13 (2026-12-03): the override patches
  // `XMLHttpRequest.prototype` — NOT a factory constructor that
  // replaces `window.XMLHttpRequest`. The old factory returned a
  // real XHR with instance-patched methods, so any page code that
  // called `XMLHttpRequest.prototype.open.call(xhr, …)` (or cached
  // the prototype methods before install) bypassed the wrapper
  // entirely, and `instanceof XMLHttpRequest` / the static
  // constants (DONE, OPENED, …) were the factory's, not the
  // platform's. Patching the prototype keeps the platform
  // constructor, its statics, and `instanceof` intact, and no
  // call path can dodge the wrapper. Per-instance state lives in
  // an expando (`__ndm_xhr_state`) — a WeakMap would be
  // equivalent, but the expando also works on XHR instances the
  // page created before install.
  var OrigXHR = window.XMLHttpRequest;
  var proto = OrigXHR.prototype;
  var origOpen = proto.open, origSend = proto.send, origAbort = proto.abort;
  var origSetHeader = proto.setRequestHeader, origOverrideMime = proto.overrideMimeType;
  function stateFor(xhr){
    var s = xhr.__ndm_xhr_state;
    if (!s) {
      // F-RELAY (2026-12-03): the relay fields ride the same
      // expando — relayMethod/relayRequestUrl/relayAsync/
      // relayUser/relayPassword/relayEligible are the relay half
      // of the state saved/restored across open() re-entry (the
      // other half is headers + originalUrl, the URL logged at
      // send). Defaults describe "no relay": not eligible, no URL.
      s = { method: 'GET', url: '', originalUrl: '', headers: {}, overriddenMime: '', epoch: 0, reportedEpoch: -1, listenersAttached: false, relayMethod: 'GET', relayRequestUrl: '', relayAsync: true, relayUser: '', relayPassword: '', relayEligible: false };
      try { xhr.__ndm_xhr_state = s; } catch (e) {}
    }
    return s;
  }
  // The relay transport (F-RELAY, 2026-12-03 — 1DM's
  // `window.__idmWebResourceRelay`, NeoDM-named
  // `window.__ndmWebResourceRelay`). Created only when mode bit
  // 4 is set: with bit 4 clear the object does not exist and no
  // relay path can ever be taken. The object is plain JS — the
  // WebView bridge cannot pass a JS XHR object to native code,
  // so the relay's native side is reached through the string
  // bridge methods (`relayShouldRelay` / `relayRegister` /
  // `relayAbort`) and the job is served by the pipeline's step
  // 18, not by driving the XHR from native code.
  var relay = null;
  if ((mode & 4) !== 0) {
    relay = createRelay();
    window.__ndmWebResourceRelay = relay;
  }
  function createRelay(){
    var nextHandleId = 0;
    function shouldRelay(url){
      try { return bridge.relayShouldRelay(String(url)); } catch (e) { return false; }
    }
    // Detach this XHR's relay transport and hand back a handle
    // for it (1DM's `detachXHR`): the handle carries the request
    // the XHR had open (URL + method) and its readyState at
    // detach time. The native side holds no XHR reference — the
    // job lives in the native relay keyed by (method, URL) — so
    // the handle is the JS-side record of what to cancel.
    function detachXHR(xhr){
      var s = stateFor(xhr);
      var handle = { id: 'ndm-relay-' + (++nextHandleId), url: s.relayRequestUrl || '', method: s.relayMethod || '' };
      try { handle.readyState = xhr.readyState; } catch (e) { handle.readyState = 0; }
      return handle;
    }
    // Re-attach a detached handle (1DM's `restoreXHR`): nothing
    // native to re-attach in NeoDM — the job is keyed by
    // (method, URL), not by handle, so it survives take/restore
    // untouched. The JS state restore is done by
    // restoreNdmXhrRequestState; this method exists so the
    // transport's shape matches 1DM's.
    function restoreXHR(xhr, handle){
    }
    // Abort a detached handle's job (1DM's `abortDetachedXHR`):
    // cancels the previous request's relay job when its XHR is
    // re-opened, so a stale job cannot answer a later unrelated
    // request to the same URL. A handle with no URL (a fresh
    // XHR's first open) has nothing to cancel.
    function abortDetachedXHR(handle){
      try { if (handle && handle.url) bridge.relayAbort(handle.url, handle.method); } catch (e) {}
    }
    // Send this XHR through the relay (1DM's `sendXHR`): register
    // the job with the native relay and return true when it took
    // it. Only string bodies can cross the bridge — a FormData /
    // Blob / ArrayBuffer / stream body returns false and the
    // request proceeds as a normal platform send. Cookies travel
    // for a same-origin request or when the page set
    // withCredentials (the XHR rule); cross-origin without
    // credentials sends none. The caller still runs the platform
    // send — it is the trigger the pipeline answers (see the
    // header comment) — so unlike 1DM this does NOT return-early
    // the send; it only reports whether the job was registered.
    function sendXHR(xhr, body){
      var s = stateFor(xhr);
      if (typeof body !== 'undefined' && body !== null && typeof body !== 'string') return false;
      var sendCookies = true;
      try { sendCookies = isSameOrigin(s.relayRequestUrl || '') || !!xhr.withCredentials; } catch (e) {}
      try {
        return bridge.relayRegister(s.relayRequestUrl || '', s.relayMethod || 'GET', headersJson(s.headers), (typeof body === 'string') ? body : '', sendCookies, 'follow');
      } catch (e) { return false; }
    }
    // Abort this XHR's relay job (1DM's `abortXHR`): cancel the
    // pending/in-flight job, if any. Returns true when the XHR
    // had relay state (the relay handled the abort); the caller
    // still runs the platform abort — the platform transport is
    // this XHR's state machine in NeoDM, so skipping it would
    // leave the XHR hanging instead of firing abort/loadend.
    function abortXHR(xhr){
      var s = stateFor(xhr);
      if (!s.relayRequestUrl) return false;
      try { bridge.relayAbort(s.relayRequestUrl, s.relayMethod || 'GET'); } catch (e) {}
      return true;
    }
    // Relay a fetch (1DM's `relay.fetch`): register the job and
    // return null so the caller runs the platform fetch — the
    // pipeline answers it with the relayed response. Null is also
    // 1DM's "relay declined" value, so a decline (a non-string
    // body, `no-cors`, a bridge throw) is indistinguishable from
    // a registration to the caller: either way the platform
    // fetch proceeds, with or without a job waiting at step 18.
    function fetchRelay(url, method, headers, body, sendCookies, redirectMode){
      if (typeof body !== 'undefined' && body !== null && typeof body !== 'string') return null;
      try {
        bridge.relayRegister(String(url), String(method || 'GET'), headersJson(headers), (typeof body === 'string') ? body : '', !!sendCookies, String(redirectMode || 'follow'));
      } catch (e) {}
      return null;
    }
    return {
      shouldRelay: shouldRelay,
      detachXHR: detachXHR,
      restoreXHR: restoreXHR,
      abortDetachedXHR: abortDetachedXHR,
      sendXHR: sendXHR,
      abortXHR: abortXHR,
      fetch: fetchRelay
    };
  }
  // The eight relay/capture state fields saved and restored
  // across open() re-entry (1DM's takeIDMXHRRequestState /
  // restoreIDMXHRRequestState field list, NeoDM-named):
  // headers (1DM __idmRequestHeaders), originalUrl (the URL
  // logged at send — 1DM __idmAjaxLogUrl), relayMethod,
  // relayRequestUrl, relayAsync, relayUser, relayPassword,
  // relayEligible.
  var RELAY_STATE_FIELDS = ['headers','originalUrl','relayMethod','relayRequestUrl','relayAsync','relayUser','relayPassword','relayEligible'];
  // Save this XHR's relay/capture state before open() mutates
  // it: detach the previous request's relay transport (its
  // handle comes back on the saved state) and lift the eight
  // fields off the state object. The per-instance load/loadend
  // listeners are NOT removed — they are epoch-gated (D2), so a
  // re-opened XHR reports exactly once per send without the
  // remove/re-add 1DM needs for its per-open listeners.
  function takeNdmXhrRequestState(xhr){
    var s = stateFor(xhr);
    var saved = { fields: {}, relay: null };
    try { if (relay) saved.relay = relay.detachXHR(xhr); } catch (e) {}
    for (var i = 0; i < RELAY_STATE_FIELDS.length; i++) {
      var f = RELAY_STATE_FIELDS[i];
      if (Object.prototype.hasOwnProperty.call(s, f)) { saved.fields[f] = s[f]; delete s[f]; }
    }
    return saved;
  }
  // Restore a saved state (open() threw): the eight fields go
  // back, and a detached handle is re-attached (a no-op on the
  // native side — see restoreXHR — the job was never moved).
  function restoreNdmXhrRequestState(xhr, saved){
    var s = stateFor(xhr);
    for (var f in saved.fields) {
      if (Object.prototype.hasOwnProperty.call(saved.fields, f)) s[f] = saved.fields[f];
    }
    if (saved.relay) { try { if (relay) relay.restoreXHR(xhr, saved.relay); } catch (e) {} }
  }
  proto.open = function(m, u, async, user, password){
    if (arguments.length < 2) return origOpen.apply(this, arguments);
    var s = stateFor(this);
    var method = normalizeMethod(m);
    var rawUrl = String(u || '');
    var isAsync = arguments.length < 3 || !!async;
    var userName = (user === undefined || user === null) ? '' : String(user);
    var userPassword = (password === undefined || password === null) ? '' : String(password);
    // F-RELAY (2026-12-03): the relay decision needs the
    // ABSOLUTE url (a relative url can never be relay-eligible,
    // and the allow check takes the same resolved url 1DM
    // passes). The raw url is what gets logged and reported
    // (audit D1: the ORIGINAL url, never the neutered blob url).
    var absUrl = absoluteUrl(rawUrl);
    var abs = absUrl === null ? rawUrl : absUrl;
    var isNetwork = isNetworkUrl(abs);
    var isDdos = isNetwork && isDdosUrl(abs);
    // Relay-eligible: an async network request the native relay
    // claims (bit 4 + relay object + shouldRelay). A relayed
    // request skips the allow check — the relay decides — and is
    // never neutered. The allow check itself only runs when the
    // capture bit is on: in relay-only mode (bit 4 without bit
    // 1) there is no capture and no allow check (1DM's D rule).
    var relayEligible = isNetwork && !isDdos && isAsync && isRelayRequest(abs);
    var allowed = true;
    if ((mode & 1) !== 0 && isNetwork && !relayEligible) { allowed = isAllowed(abs, method); }
    var blocked = isNetwork && !isDdos && !allowed;
    var openArgs = Array.prototype.slice.call(arguments);
    openArgs[0] = method;
    openArgs[1] = blocked ? neuterUrl() : rawUrl;
    if (arguments.length > 3 && user !== undefined && user !== null) openArgs[3] = userName;
    if (arguments.length > 4 && password !== undefined && password !== null) openArgs[4] = userPassword;
    // Save the previous request's state (and detach its relay
    // transport) BEFORE mutating — if the platform open throws,
    // the saved state is restored and the previous request
    // survives instead of being left half-opened.
    var saved = takeNdmXhrRequestState(this);
    s.method = method;
    // Audit D1 (2026-12-03): the ORIGINAL URL is what gets logged
    // and reported — the old code overwrote `url` with the neutered
    // blob URL, so a blocked XHR was reported to the sniffer as a
    // `blob:` URL (and `logXHR` marked the blob URL consumed, which
    // the pipeline then never matched). Only the URL handed to the
    // platform `open` is neutered.
    s.originalUrl = rawUrl;
    s.url = blocked ? neuterUrl() : rawUrl;
    s.headers = {};
    s.relayMethod = method;
    s.relayRequestUrl = abs;
    s.relayAsync = isAsync;
    s.relayUser = userName;
    s.relayPassword = userPassword;
    s.relayEligible = relayEligible;
    s.epoch++;
    var result;
    try {
      result = origOpen.apply(this, openArgs);
    } catch (e) {
      // The platform open threw: abort the half-opened request's
      // relay handle (if it detached one) and restore the
      // previous request's state, then rethrow — the page sees
      // the same throw the platform would have thrown.
      var failed = takeNdmXhrRequestState(this);
      if (failed.relay) { try { if (relay) relay.abortDetachedXHR(failed.relay); } catch (e2) {} }
      restoreNdmXhrRequestState(this, saved);
      throw e;
    }
    // The re-open succeeded: the previous request's relay job is
    // cancelled (its platform request is dead — a re-open aborts
    // any in-flight send — so the stale job must not answer a
    // later unrelated request to the same URL). No synthetic
    // readystatechange is dispatched: unlike 1DM, NeoDM never
    // detaches the platform transport, so no state-machine
    // transition was swallowed that needs compensating.
    if (saved.relay && saved.relay.url) { try { if (relay) relay.abortDetachedXHR(saved.relay); } catch (e) {} }
    return result;
  };
  proto.setRequestHeader = function(name, value){
    var s = stateFor(this);
    if (!isForbiddenHeader(name)) { s.headers[String(name)] = String(value); }
    return origSetHeader.call(this, name, value);
  };
  // Audit A6 (2026-12-03): `overrideMimeType` is wrapped — the
  // old script left it unpatched, so a page could force the
  // response MIME without the override being recorded. The
  // override is stored on the instance and used as the
  // content-type fallback in the report below (the platform
  // `getResponseHeader('content-type')` is empty when the MIME
  // was overridden client-side).
  proto.overrideMimeType = function(mime){
    var s = stateFor(this);
    s.overriddenMime = String(mime || '');
    if (origOverrideMime) return origOverrideMime.call(this, mime);
  };
  proto.send = function(body){
    var s = stateFor(this);
    try { bridge.logXHR(pageUrl(), s.originalUrl, s.method); } catch (e) {}
    s.epoch++;
    var self = this;
    // Audit D2 (2026-12-03): the `load`/`loadend` listeners are
    // attached ONCE per instance, not once per `send()` — the old
    // code added a fresh pair on every re-send, so a re-sent XHR
    // reported its response twice (once per listener pair). The
    // per-send epoch makes the single pair report exactly once
    // per send: `reportedEpoch` records the epoch already
    // reported, and a new send bumps the epoch.
    function onDone(){
      if (s.reportedEpoch === s.epoch) return;
      s.reportedEpoch = s.epoch;
      var status = 0;
      try { status = self.status; } catch (e) {}
      if (status === 0) return;
      var ct = '', cd = '', cl = '', cr = '';
      try { ct = self.getResponseHeader('content-type') || ''; } catch (e) {}
      try { cd = self.getResponseHeader('content-disposition') || ''; } catch (e) {}
      try { cl = self.getResponseHeader('content-length') || ''; } catch (e) {}
      try { cr = self.getResponseHeader('content-range') || ''; } catch (e) {}
      if (!ct) ct = s.overriddenMime;
      var respUrl = '';
      try { respUrl = self.responseURL || s.originalUrl; } catch (e) { respUrl = s.originalUrl; }
      report(s.method, s.originalUrl, respUrl, trunc(bodyText(self)), ct, cd, cl, cr, s.headers, 'XMLHttpRequest');
    }
    if (!s.listenersAttached) {
      s.listenersAttached = true;
      this.addEventListener('load', onDone);
      this.addEventListener('loadend', onDone);
    }
    // F-RELAY (2026-12-03): register the job with the native
    // relay when this request is relay-eligible. A `false` return
    // means the relay declined (a non-string body, no relay
    // bound, a full queue) — the request proceeds as a normal
    // platform send and is no longer relay-eligible. The platform
    // send still runs after a successful registration: it is the
    // trigger the pipeline's step 18 answers with the relayed
    // response (see the header comment). If the platform send
    // throws, the just-registered job is cancelled again — a job
    // whose request never issued must not linger.
    var relayRegistered = false;
    if (s.relayEligible && relay) {
      relayRegistered = relay.sendXHR(this, body);
      if (!relayRegistered) s.relayEligible = false;
    }
    try {
      return origSend.call(this, body);
    } catch (e) {
      if (relayRegistered) { try { relay.abortXHR(this); } catch (e2) {} }
      throw e;
    }
  };
  proto.abort = function(){
    // F-RELAY (2026-12-03): cancel the relay job (best effort),
    // then ALWAYS run the platform abort — unlike 1DM, whose
    // native side drives the aborted XHR's state machine, the
    // platform transport is this XHR's state machine in NeoDM,
    // so skipping the platform abort would leave the XHR hanging
    // instead of firing abort/loadend.
    if (relay) { try { relay.abortXHR(this); } catch (e) {} }
    return origAbort.call(this);
  };
  function collectHeaders(h, out){
    if (!h) return;
    try {
      if (typeof h.forEach === 'function') {
        h.forEach(function(v, k){ if (!isForbiddenHeader(k)) out[String(k)] = String(v); });
      } else if (Array.isArray(h)) {
        h.forEach(function(pair){
          if (pair && pair.length >= 2 && !isForbiddenHeader(pair[0])) out[String(pair[0])] = String(pair[1]);
        });
      } else if (typeof h === 'object') {
        for (var k in h) {
          if (Object.prototype.hasOwnProperty.call(h, k) && !isForbiddenHeader(k)) out[String(k)] = String(h[k]);
        }
      }
    } catch (e) {}
  }
  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function(input, init){
      // Audit D3 (2026-12-03): a synchronous throw inside the
      // wrapper (a bad URL, a throwing `Request` accessor, a
      // throwing platform `fetch`) must become a REJECTED promise,
      // never a synchronous throw — the old wrapper let it escape,
      // so `fetch(...)` threw instead of rejecting and page code
      // awaiting it never saw the failure.
      try {
        return fetchImpl(input, init);
      } catch (e) {
        return Promise.reject(e instanceof Error ? e : new TypeError('Failed to fetch'));
      }
    };
    function fetchImpl(input, init){
      // Audit A12 (2026-12-03): the old wrapper read only
      // `init.method` and reported EMPTY headers. A `Request`
      // object carries its own method and headers, and
      // `init.headers` (Headers / array / record) is the page's
      // request headers — both are collected (forbidden names
      // excluded, same list as XHR) and reported with the
      // response, so the Connect probe sends what the page sent.
      var url = '', method = '', headers = {};
      if (typeof input === 'string') { url = input; }
      else if (input) {
        url = input.url || '';
        if (input.method) method = String(input.method);
        collectHeaders(input.headers, headers);
      }
      if (init) {
        if (init.method) method = String(init.method);
        collectHeaders(init.headers, headers);
      }
      if (!method) method = 'GET';
      url = String(url);
      // F-RELAY (2026-12-03): the relay decision needs the
      // absolute url, as for XHR. A relayed fetch skips the allow
      // check (the relay decides); the allow check itself only
      // runs when the capture bit is on (relay-only mode has no
      // allow check — 1DM's fetch gate). DDOS-check urls bypass
      // the allow check inside isAllowed, as before.
      var absFetchUrl = absoluteUrl(url);
      var absFetch = absFetchUrl === null ? url : absFetchUrl;
      var fetchRelayEligible = isNetworkUrl(absFetch) && isRelayRequest(absFetch);
      if ((mode & 1) !== 0 && !fetchRelayEligible && !isAllowed(url, method)) {
        return Promise.reject(new TypeError('Failed to fetch'));
      }
      try { bridge.logXHR(pageUrl(), url, method); } catch (e) {}
      // F-RELAY (2026-12-03): register the fetch with the relay.
      // `no-cors` is never relayed — serving the real body
      // through the intercept would turn an opaque response
      // transparent. The body must be a string (a FormData /
      // Blob / stream body declines inside relay.fetch). The
      // platform fetch still runs as the trigger the pipeline
      // answers (see the header comment).
      if (fetchRelayEligible && relay) {
        var fetchBody = undefined;
        if (init && typeof init.body !== 'undefined') fetchBody = init.body;
        else if (typeof input !== 'string' && input && typeof input.body !== 'undefined') fetchBody = input.body;
        var fetchMode = (init && init.mode) || (typeof input !== 'string' && input && input.mode) || '';
        var fetchCredentials = (init && init.credentials) || (typeof input !== 'string' && input && input.credentials) || '';
        var fetchRedirect = (init && init.redirect) || (typeof input !== 'string' && input && input.redirect) || 'follow';
        var fetchSendCookies = fetchCredentials !== 'omit' && (fetchCredentials === 'include' || isSameOrigin(absFetch));
        if (fetchMode !== 'no-cors') {
          relay.fetch(absFetch, method, headers, fetchBody, fetchSendCookies, fetchRedirect);
        }
      }
      return origFetch.apply(window, arguments).then(function(resp){
        var bodySent = false;
        function reportResponse(r, body){
          if (bodySent) return; bodySent = true;
          var ct = r.headers.get('content-type') || '';
          var cd = r.headers.get('content-disposition') || '';
          var cl = r.headers.get('content-length') || '';
          var cr = r.headers.get('content-range') || '';
          report(method, url, r.url || url, body, ct, cd, cl, cr, headers, 'fetch');
        }
        function wrapResponse(r){
          var origText = r.text, origJson = r.json, origBuf = r.arrayBuffer, origClone = r.clone;
          r.text = function(){
            return origText.call(r).then(function(t){
              var ct = r.headers.get('content-type') || '';
              reportResponse(r, isTextContentType(ct) ? trunc(t) : '');
              return t;
            });
          };
          r.json = function(){
            return origJson.call(r).then(function(j){
              var t = '';
              try { t = JSON.stringify(j); } catch (e) {}
              reportResponse(r, trunc(t));
              return j;
            });
          };
          r.arrayBuffer = function(){
            return origBuf.call(r).then(function(b){ reportResponse(r, ''); return b; });
          };
          r.clone = function(){ return wrapResponse(origClone.call(r)); };
          return r;
        }
        var wrapped = wrapResponse(resp);
        setTimeout(function(){ if (!bodySent) reportResponse(wrapped, ''); }, 0);
        return wrapped;
      });
    }
  }
  if (window === window.top) {
    try {
      if (window._cf_chl_opt && typeof window._cf_chl_opt === 'object') {
        var html = '';
        try { html = document.documentElement.outerHTML || ''; } catch (e) {}
        bridge.checkDDOSPage(location.href, document.title || '', true, html);
      }
    } catch (e) {}
  }
})();
""".trimIndent()

    /**
     * The popup override (§3.4, bit 2; §8 row 1). Mode from
     * `getPopupOverrideMode(topDocUrl)`; ≤ 0 → no install. Wraps
     * `window.open` AND `frame`/`iframe` contentWindows:
     * `prepareWindowOpen(pageUrl, url, features, isTop)` → token,
     * call the original `open`, then in a finally
     * `clearWindowOpen(token)`. The token correlates the JS call
     * with the native `onCreateWindow` (Batch C's one-shot
     * `DISABLE_NEW_WINDOW` veto). Each window is wrapped once
     * (`__ndm_popup_wrapped`); a MutationObserver re-wraps frames
     * added later.
     */
    val POPUP_SCRIPT: String = """
(function(){
  if (window.__ndm_popup_installed) return;
  var bridge = window._ndmBridge;
  if (!bridge) return;
  var mode = 0;
  try { mode = bridge.getPopupOverrideMode(bridge.getTopDocumentUrl(location.href, window === window.top)); } catch (e) { mode = 0; }
  if (mode <= 0) return;
  window.__ndm_popup_installed = true;
  function pageUrl(){ try { return bridge.getTopDocumentUrl(location.href, window === window.top); } catch (e) { return location.href; } }
  function wrapOpen(win){
    if (!win || !win.open || win.__ndm_popup_wrapped) return;
    win.__ndm_popup_wrapped = true;
    var wOrigOpen = win.open;
    win.open = function(url, target, features){
      var token = '';
      try { token = bridge.prepareWindowOpen(pageUrl(), String(url || ''), String(features || ''), win === window.top); } catch (e) {}
      try {
        return wOrigOpen.call(win, url, target, features);
      } finally {
        try { bridge.clearWindowOpen(token); } catch (e) {}
      }
    };
  }
  wrapOpen(window);
  function wrapFrames(){
    var frames = document.querySelectorAll('frame, iframe');
    for (var i = 0; i < frames.length; i++) {
      try { wrapOpen(frames[i].contentWindow); } catch (e) {}
    }
  }
  wrapFrames();
  if (typeof MutationObserver !== 'undefined') {
    var obs = new MutationObserver(function(){ wrapFrames(); });
    obs.observe(document.documentElement || document, { childList: true, subtree: true });
  }
})();
""".trimIndent()

    /**
     * The WebSocket override (§3.8, bit 4). Requires `Proxy` +
     * `Reflect.construct`; `isWebSocketOverrideEnabled(topDocUrl)`
     * must be true or nothing is installed. Wraps
     * `window.WebSocket` with a `Proxy` on `construct`: converts
     * `http:`→`ws:` / `https:`→`wss:`; validates the URL (no
     * fragment, valid subprotocols); `isWebSocketConnectionAllowed
     * (topDocUrl, pageUrl, wsUrl)` false → validate the args,
     * then throw `DOMException("The WebSocket connection was
     * blocked.", "SecurityError")` — the exact exception 1DM
     * throws.
     */
    val WEBSOCKET_SCRIPT: String = """
(function(){
  if (window.__ndm_websocket_installed) return;
  if (typeof Proxy === 'undefined' || typeof Reflect === 'undefined' || typeof Reflect.construct === 'undefined') return;
  var bridge = window._ndmBridge;
  if (!bridge) return;
  var enabled = false;
  try { enabled = bridge.isWebSocketOverrideEnabled(bridge.getTopDocumentUrl(location.href, window === window.top)); } catch (e) { enabled = false; }
  if (!enabled) return;
  var OrigWS = window.WebSocket;
  if (!OrigWS) return;
  window.__ndm_websocket_installed = true;
  function pageUrl(){ try { return bridge.getTopDocumentUrl(location.href, window === window.top); } catch (e) { return location.href; } }
  function toWsUrl(url){
    var u = String(url);
    if (u.indexOf('http://') === 0) return 'ws:' + u.substring(5);
    if (u.indexOf('https://') === 0) return 'wss:' + u.substring(6);
    return u;
  }
  function validateSubprotocols(protocols){
    if (protocols === undefined || protocols === null) return;
    var list = (typeof protocols === 'string') ? [protocols] : protocols;
    for (var i = 0; i < list.length; i++) {
      if (/[^!#$%&'*+\-.^_`|~0-9a-zA-Z]/.test(String(list[i]))) { throw new SyntaxError('The subprotocol is invalid.'); }
    }
  }
  window.WebSocket = new Proxy(OrigWS, {
    construct: function(target, args){
      var url = toWsUrl(args[0]);
      if (url.indexOf('#') !== -1) { throw new SyntaxError('The URL contains a fragment.'); }
      validateSubprotocols(args[1]);
      var allowed = true;
      try { allowed = bridge.isWebSocketConnectionAllowed(pageUrl(), location.href, url); } catch (e) { allowed = true; }
      if (!allowed) {
        throw new DOMException('The WebSocket connection was blocked.', 'SecurityError');
      }
      return Reflect.construct(target, [url].concat(Array.prototype.slice.call(args, 1)));
    }
  });
})();
""".trimIndent()

    /**
     * The viewport override (§3.7, bit 8). Top window only; mode
     * from `getViewportMode(url)`: 1 →
     * `minimum-scale=0.1, initial-scale=0.1, maximum-scale=10,
     * user-scalable=yes`; 2 → `width=device-width,
     * minimum-scale=0.1, maximum-scale=10, user-scalable=yes`.
     * Removes existing viewport metas, injects its own
     * `#inject_ndm_viewport` meta, and a MutationObserver repairs
     * it if the page re-adds one. (The marker id is ours —
     * `inject_ndm_viewport` — the 1DM marker is the same shape
     * with a different prefix.)
     */
    val VIEWPORT_SCRIPT: String = """
(function(){
  if (window !== window.top) return;
  if (window.__ndm_viewport_installed) return;
  var bridge = window._ndmBridge;
  if (!bridge) return;
  var mode = 0;
  try { mode = bridge.getViewportMode(location.href); } catch (e) { mode = 0; }
  if (mode !== 1 && mode !== 2) return;
  window.__ndm_viewport_installed = true;
  var content = (mode === 1)
    ? 'minimum-scale=0.1, initial-scale=0.1, maximum-scale=10, user-scalable=yes'
    : 'width=device-width, minimum-scale=0.1, maximum-scale=10, user-scalable=yes';
  function applyViewport(){
    var metas = document.querySelectorAll('meta[name="viewport"]');
    for (var i = 0; i < metas.length; i++) { if (metas[i].parentNode) metas[i].parentNode.removeChild(metas[i]); }
    var meta = document.createElement('meta');
    meta.setAttribute('name', 'viewport');
    meta.setAttribute('content', content);
    meta.setAttribute('id', 'inject_ndm_viewport');
    var head = document.head || document.getElementsByTagName('head')[0];
    if (head) head.appendChild(meta);
    else document.documentElement.appendChild(meta);
  }
  applyViewport();
  if (typeof MutationObserver !== 'undefined') {
    var obs = new MutationObserver(function(){
      var ours = document.getElementById('inject_ndm_viewport');
      var metas = document.querySelectorAll('meta[name="viewport"]');
      if (!ours || metas.length !== 1 || metas[0] !== ours) applyViewport();
    });
    obs.observe(document.documentElement || document, { childList: true, subtree: true });
  }
})();
""".trimIndent()

    /**
     * The text-selection override (§3.6, bit 16). Mode from
     * `getTextSelectionMode(topDocUrl)`: 1 or 2; mode 2 also allows
     * copy/paste (capture-phase `stopImmediatePropagation` on
     * `copy`/`paste`, which silences the page's own blockers
     * without cancelling the browser's default copy/paste).
     * Injects `* {user-select: auto !important;
     * -webkit-user-select: auto !important;}` + hidden marker
     * input `#inject_ndm_text_selection`; a MutationObserver
     * retries until `<head>` exists. (The marker id is ours —
     * `inject_ndm_text_selection`.)
     */
    val TEXT_SELECTION_SCRIPT: String = """
(function(){
  if (window.__ndm_text_selection_installed) return;
  var bridge = window._ndmBridge;
  if (!bridge) return;
  var mode = 0;
  try { mode = bridge.getTextSelectionMode(bridge.getTopDocumentUrl(location.href, window === window.top)); } catch (e) { mode = 0; }
  if (mode !== 1 && mode !== 2) return;
  window.__ndm_text_selection_installed = true;
  function injectStyle(){
    var head = document.head || document.getElementsByTagName('head')[0];
    if (!head) return false;
    if (document.getElementById('inject_ndm_text_selection')) return true;
    var style = document.createElement('style');
    style.textContent = '* {user-select: auto !important; -webkit-user-select: auto !important;}';
    head.appendChild(style);
    var marker = document.createElement('input');
    marker.setAttribute('type', 'hidden');
    marker.setAttribute('id', 'inject_ndm_text_selection');
    head.appendChild(marker);
    return true;
  }
  if (!injectStyle()) {
    var obs = new MutationObserver(function(){
      if (injectStyle()) obs.disconnect();
    });
    obs.observe(document.documentElement || document, { childList: true, subtree: true });
  }
  if (mode === 2) {
    document.addEventListener('copy', function(e){ e.stopImmediatePropagation(); }, true);
    document.addEventListener('paste', function(e){ e.stopImmediatePropagation(); }, true);
  }
})();
""".trimIndent()

    /**
     * The resource-type-hints reporter (§3.5, bit 32). Requires the
     * bridge; `isResourceTypeHintsEnabled(topDocUrl)` must be true
     * and the document generation (from `getDocumentGeneration()`)
     * ≥ 0 — until Batch K2 wires the user-script generation the
     * method returns -1 and the script installs but stays dormant.
     * A MutationObserver (childList, subtree, attributes
     * `src`/`href`/`rel`) + an initial query for
     * `script[src], link[rel~="stylesheet"][href]`; reports URLs
     * in batches of 32 via `reportResourceUrls(topDocUrl,
     * generation, urls, isCss)`. Only http(s), ≤ 4096 chars,
     * fragment stripped; reports script/link elements whose URL
     * does NOT end in the expected extension (`.js`/`.mjs` for
     * scripts, `.css` for stylesheets). Capped at 4096 tracked
     * elements. The URL batch crosses the bridge as a JSON string
     * (a JS array cannot cross `@JavascriptInterface`).
     */
    val RESOURCE_TYPE_HINTS_SCRIPT: String = """
(function(){
  if (window.__ndm_hints_installed) return;
  var bridge = window._ndmBridge;
  if (!bridge) return;
  var topDocUrl = '';
  try { topDocUrl = bridge.getTopDocumentUrl(location.href, window === window.top); } catch (e) { topDocUrl = location.href; }
  var enabled = false;
  try { enabled = bridge.isResourceTypeHintsEnabled(topDocUrl); } catch (e) { enabled = false; }
  if (!enabled) return;
  var generation = -1;
  try { generation = bridge.getDocumentGeneration(); } catch (e) { generation = -1; }
  if (generation < 0) return;
  window.__ndm_hints_installed = true;
  var MAX_ELEMENTS = 4096;
  var BATCH = 32;
  var tracked = new Set();
  var pendingScripts = [], pendingCss = [];
  function cleanUrl(url){
    if (!url) return '';
    var u = String(url);
    if (u.indexOf('http://') !== 0 && u.indexOf('https://') !== 0) return '';
    if (u.length > 4096) return '';
    var hash = u.indexOf('#');
    if (hash !== -1) u = u.substring(0, hash);
    return u;
  }
  function reportBatch(){
    if (pendingScripts.length > 0) {
      var batch = pendingScripts.splice(0, BATCH);
      try { bridge.reportResourceUrls(topDocUrl, generation, JSON.stringify(batch), false); } catch (e) {}
    }
    if (pendingCss.length > 0) {
      var batch = pendingCss.splice(0, BATCH);
      try { bridge.reportResourceUrls(topDocUrl, generation, JSON.stringify(batch), true); } catch (e) {}
    }
  }
  function noteScript(el){
    if (tracked.size >= MAX_ELEMENTS) return;
    var url = cleanUrl(el.src || el.getAttribute('src'));
    if (!url) return;
    if (tracked.has(url)) return;
    if (/\.m?js($|\?)/i.test(url)) return;
    tracked.add(url);
    pendingScripts.push(url);
    if (pendingScripts.length >= BATCH) reportBatch();
  }
  function noteCss(el){
    if (tracked.size >= MAX_ELEMENTS) return;
    var url = cleanUrl(el.href || el.getAttribute('href'));
    if (!url) return;
    if (tracked.has(url)) return;
    if (/\.css($|\?)/i.test(url)) return;
    tracked.add(url);
    pendingCss.push(url);
    if (pendingCss.length >= BATCH) reportBatch();
  }
  function scan(root){
    var scripts = (root || document).querySelectorAll('script[src]');
    for (var i = 0; i < scripts.length; i++) noteScript(scripts[i]);
    var links = (root || document).querySelectorAll('link[rel~="stylesheet"][href]');
    for (var j = 0; j < links.length; j++) noteCss(links[j]);
    reportBatch();
  }
  scan(document);
  if (typeof MutationObserver !== 'undefined') {
    var obs = new MutationObserver(function(mutations){
      for (var i = 0; i < mutations.length; i++) {
        var m = mutations[i];
        if (m.type === 'childList') {
          for (var j = 0; j < m.addedNodes.length; j++) {
            var n = m.addedNodes[j];
            if (n.nodeType !== 1) continue;
            if (n.tagName === 'SCRIPT') noteScript(n);
            else if (n.tagName === 'LINK') noteCss(n);
            else if (n.querySelectorAll) scan(n);
          }
        } else if (m.type === 'attributes') {
          var t = m.target;
          if (t.tagName === 'SCRIPT') noteScript(t);
          else if (t.tagName === 'LINK') noteCss(t);
        }
      }
      reportBatch();
    });
    obs.observe(document.documentElement || document, { childList: true, subtree: true, attributes: true, attributeFilter: ['src', 'href', 'rel'] });
  }
})();
""".trimIndent()

    /**
     * The DDOS (Cloudflare challenge) check (§3.3, bit 64). Top
     * window only. Challenge evidence = `window._cf_chl_opt` is
     * an object; `#challenge-error-text` exists; `#challenge-form`
     * is a form whose action contains `/cdn-cgi/l/chk_`; a
     * `form[action*="/cdn-cgi/l/chk_"]`, an
     * `input[name="jschl_vc"]`, a `script[src*="/orchestrate/"]`,
     * or a `noscript` containing `challenge-error-text`. A
     * navigation whose decoded body is over 307,200 bytes is NOT
     * a challenge (the check is skipped, the bridge is not
     * called). Calls `checkDDOSPage(url, title, hasEvidence,
     * outerHTML)` on `DOMContentLoaded` or immediately.
     */
    val DDOS_CHECK_SCRIPT: String = """
(function(){
  if (window !== window.top) return;
  if (window.__ndm_ddos_installed) return;
  var bridge = window._ndmBridge;
  if (!bridge) return;
  window.__ndm_ddos_installed = true;
  function hasEvidence(){
    if (window._cf_chl_opt && typeof window._cf_chl_opt === 'object') return true;
    if (document.querySelector('#challenge-error-text')) return true;
    var form = document.querySelector('#challenge-form');
    if (form && form.tagName === 'FORM') {
      var action = form.getAttribute('action') || '';
      if (action.indexOf('/cdn-cgi/l/chk_') !== -1) return true;
    }
    if (document.querySelector('form[action*="/cdn-cgi/l/chk_"]')) return true;
    if (document.querySelector('input[name="jschl_vc"]')) return true;
    if (document.querySelector('script[src*="/orchestrate/"]')) return true;
    var noscripts = document.querySelectorAll('noscript');
    for (var i = 0; i < noscripts.length; i++) {
      if ((noscripts[i].textContent || '').indexOf('challenge-error-text') !== -1) return true;
    }
    return false;
  }
  function check(){
    var bodySize = 0;
    try {
      var nav = performance.getEntriesByType('navigation')[0];
      if (nav && typeof nav.decodedBodySize === 'number') bodySize = nav.decodedBodySize;
    } catch (e) {}
    if (bodySize > 307200) return;
    var evidence = hasEvidence();
    var html = '';
    try { html = document.documentElement.outerHTML || ''; } catch (e) {}
    try { bridge.checkDDOSPage(location.href, document.title || '', evidence, html); } catch (e) {}
  }
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', check);
  } else {
    check();
  }
})();
""".trimIndent()

    /**
     * The WebRTC leak guard (§15 + §16.3; gap audit A3/L-5,
     * 2026-12-03). 1DM's guard lives in its page-side player
     * script (`idm_video_player.js`): when
     * `JSInterface.isWebRtcLeakProtectionEnabled` is true,
     * `RTCPeerConnection` is blocked. NeoDM's guard is its own
     * script with the same job and the same gate — the per-site
     * `blockWebRTCLeak` flag AND WebRTC enabled globally (the
     * bridge's `isWebRtcLeakProtectionEnabled`, which consults
     * `shouldApplyWebRtcLeakGuard`). It is part of EVERY combined
     * script (like the blob registry), so no mask can drop it, and
     * it returns immediately when the gate is off — a page on a
     * site without the flag sees no change at all. When the gate
     * is on, `RTCPeerConnection` (and the `webkit`/`moz` prefixed
     * aliases) become a constructor that throws
     * `DOMException("…", "SecurityError")` — the page cannot open
     * a peer connection, so no ICE candidates (and no local IPs)
     * can leak. The player side (Batch I) owns the overlay player;
     * this guard is the leak block itself and does not depend on
     * it. The per-site flag is toggled in the site-info sheet
     * ("Block WebRTC leaks"); the global half is the host's
     * `webRtcEnabled` pref (hardcoded true today — the bridge's
     * provider defaults to true and the tab wires the real pref
     * when it lands).
     */
    val WEBRTC_GUARD_SCRIPT: String = """
(function(){
  if (window.__ndm_webrtc_guard_installed) return;
  var bridge = window._ndmBridge;
  if (!bridge) return;
  var enabled = false;
  try { enabled = bridge.isWebRtcLeakProtectionEnabled(bridge.getTopDocumentUrl(location.href, window === window.top)); } catch (e) { enabled = false; }
  if (!enabled) return;
  window.__ndm_webrtc_guard_installed = true;
  function BlockedRTCPeerConnection(){
    throw new DOMException('RTCPeerConnection is blocked for this site.', 'SecurityError');
  }
  function block(name){
    try {
      Object.defineProperty(window, name, { value: BlockedRTCPeerConnection, configurable: true, writable: true });
    } catch (e) {
      try { window[name] = BlockedRTCPeerConnection; } catch (e2) {}
    }
  }
  block('RTCPeerConnection');
  block('webkitRTCPeerConnection');
  block('mozRTCPeerConnection');
})();
""".trimIndent()

    /**
     * The long-press capture script (§19 — the
     * `element_long_press.js` equivalent, our own JS). Listens for
     * `contextmenu` (the long-press event) and reports the target
     * element's (href, src, text) through
     * `onLongPressElement(href, src, text)`; the tab stores it
     * with a timestamp and `longClickPage` prefers the JS-reported
     * info when fresh, falling back to the `HitTestResult`. The
     * [nonce] is a per-install guard: the script runs once per
     * document (`window.__NDM_LONG_PRESS_NONCE__` set → return).
     * The nonce value is generated by the installer (a UUID); the
     * marker name is ours (`__NDM_LONG_PRESS_NONCE__`).
     */
    fun longPressScript(nonce: String): String = """
(function(){
  if (window.__NDM_LONG_PRESS_NONCE__) return;
  var bridge = window._ndmBridge;
  if (!bridge) return;
  window.__NDM_LONG_PRESS_NONCE__ = '$nonce';
  document.addEventListener('contextmenu', function(e){
    var t = e.target;
    var href = '', src = '', text = '';
    var el = t;
    while (el && el !== document.documentElement) {
      if (!href && el.tagName === 'A') href = el.getAttribute('href') || '';
      if (!src && (el.tagName === 'IMG' || el.tagName === 'VIDEO' || el.tagName === 'SOURCE')) src = el.getAttribute('src') || el.getAttribute('currentSrc') || '';
      if (el.tagName === 'A' || el.tagName === 'IMG') break;
      el = el.parentElement;
    }
    if (t) text = (t.textContent || '').substring(0, 200);
    try { bridge.onLongPressElement(href, src, text); } catch (err) {}
  }, true);
})();
""".trimIndent()

    /**
     * The 128-entry combined-script cache (1DM's
     * `AtomicReferenceArray` cache): one entry per 7-bit mask.
     * The blob registry AND the WebRTC leak guard are part of
     * every entry.
     */
    private val combinedCache = AtomicReferenceArray<String?>(128)

    /**
     * The combined script for a 7-bit [mask]: the blob registry
     * plus the WebRTC leak guard plus exactly the enabled scripts,
     * in bit order (AJAX, POPUP, WEBSOCKET, VIEWPORT,
     * TEXT_SELECTION, RESOURCE_TYPE_HINTS, DDOS_CHECK). Results
     * are cached — the same mask always returns the same string
     * instance.
     */
    fun getCombined(mask: Int): String {
        val m = mask and MASK_ALL
        combinedCache.get(m)?.let { return it }
        val parts = ArrayList<String>(9)
        parts.add(BLOB_REGISTRY_SCRIPT)
        parts.add(WEBRTC_GUARD_SCRIPT)
        if (m and BIT_AJAX != 0) parts.add(AJAX_SCRIPT)
        if (m and BIT_POPUP != 0) parts.add(POPUP_SCRIPT)
        if (m and BIT_WEBSOCKET != 0) parts.add(WEBSOCKET_SCRIPT)
        if (m and BIT_VIEWPORT != 0) parts.add(VIEWPORT_SCRIPT)
        if (m and BIT_TEXT_SELECTION != 0) parts.add(TEXT_SELECTION_SCRIPT)
        if (m and BIT_RESOURCE_TYPE_HINTS != 0) parts.add(RESOURCE_TYPE_HINTS_SCRIPT)
        if (m and BIT_DDOS_CHECK != 0) parts.add(DDOS_CHECK_SCRIPT)
        val combined = parts.joinToString("\n")
        combinedCache.compareAndSet(m, null, combined)
        return combinedCache.get(m) ?: combined
    }

    /**
     * The mask for one page load: every bit on by default — the
     * per-site variation happens inside each script's runtime mode
     * check, not at install time. A script whose mode provider
     * returns "off" installs but returns immediately, so the
     * install is static and the cache stays valid. (The one
     * exception is the WebSocket override, whose mode provider
     * defaults to off — the script installs and returns, same as
     * the others.)
     */
    fun computeMask(
        ajax: Boolean = true,
        popup: Boolean = true,
        webSocket: Boolean = true,
        viewport: Boolean = true,
        textSelection: Boolean = true,
        resourceTypeHints: Boolean = true,
        ddosCheck: Boolean = true,
    ): Int {
        var mask = 0
        if (ajax) mask = mask or BIT_AJAX
        if (popup) mask = mask or BIT_POPUP
        if (webSocket) mask = mask or BIT_WEBSOCKET
        if (viewport) mask = mask or BIT_VIEWPORT
        if (textSelection) mask = mask or BIT_TEXT_SELECTION
        if (resourceTypeHints) mask = mask or BIT_RESOURCE_TYPE_HINTS
        if (ddosCheck) mask = mask or BIT_DDOS_CHECK
        return mask
    }

    /**
     * True when the device's System WebView supports document-start
     * scripts (AndroidX `DOCUMENT_START_SCRIPT`). When false the
     * scripts are NOT installed and the features that depend on
     * them degrade to intercept-only; the caller logs that in
     * Debug logs.
     */
    fun isDocumentStartScriptSupported(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

    /**
     * Install the combined script for [mask] on [webView]
     * (1DM's `installStaticDocumentStartScripts`). Returns the
     * [ScriptHandler] to keep (call `remove()` on it when the
     * WebView is re-created, e.g. after a renderer crash), or null
     * when the feature is unsupported on this device. The script
     * runs at document start for every navigation (`"*"` origin
     * rule); the per-site modes are read from the bridge at run
     * time.
     */
    fun installStaticDocumentStartScripts(webView: WebView, mask: Int = MASK_ALL): ScriptHandler? {
        if (!isDocumentStartScriptSupported()) return null
        // Bug A-1 (phone verdict #3, 2026-12-04): 1DM wraps BOTH
        // document-start installs in try/catch (LightningView.java);
        // ours called addDocumentStartJavaScript bare. A throw
        // degrades to "unsupported" (null) — the caller logs it and
        // the dependent features fall back to intercept-only —
        // never a crash.
        return runCatching {
            WebViewCompat.addDocumentStartJavaScript(webView, getCombined(mask), setOf("*"))
        }.onFailure {
            FulgurisLog.e(it, "installStaticDocumentStartScripts failed")
        }.getOrNull()
    }

    /**
     * Install the long-press capture script on [webView] with a
     * fresh [nonce]. Returns the [ScriptHandler] to keep (call
     * `remove()` on it when the WebView is re-created), or null
     * when the feature is unsupported.
     */
    fun installLongPressCaptureScript(webView: WebView, nonce: String): ScriptHandler? {
        if (!isDocumentStartScriptSupported()) return null
        // Bug A-1: same guard as installStaticDocumentStartScripts
        // (1DM wraps this install too).
        return runCatching {
            WebViewCompat.addDocumentStartJavaScript(webView, longPressScript(nonce), setOf("*"))
        }.onFailure {
            FulgurisLog.e(it, "installLongPressCaptureScript failed")
        }.getOrNull()
    }
}
