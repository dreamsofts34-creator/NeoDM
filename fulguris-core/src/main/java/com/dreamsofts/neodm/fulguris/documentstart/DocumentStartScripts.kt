package com.dreamsofts.neodm.fulguris.documentstart

import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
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
 * including mask 0. The long-press capture script (§19) is a
 * separate install with its own nonce.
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
     * capture/log, bit 4 = relay (the relay is Batch K4 — until
     * then bit 4 alone falls back to capture-only, and neither bit
     * means no install). XHR wraps `open`/`send`/`abort`/
     * `setRequestHeader`/`overrideMimeType`; request headers are
     * tracked except the forbidden list; `logXHR` marks every
     * request; `load`/`loadend` → readyState 4 + status ≠ 0 →
     * `handleM3u8Url(…, "XMLHttpRequest")`. A blocked XHR has its
     * `open()` rewritten to a cached blob `about:blank` URL — the
     * request is neutered, not merely blocked. DDOS-check URLs
     * bypass the allow check. `checkIDMDDOSEarly` (top window
     * only) reads `window._cf_chl_opt` → `checkDDOSPage`. fetch is
     * wrapped in a Promise: responses are observed via wrapped
     * `text()`/`json()`/`arrayBuffer()`/`clone()`; metadata is
     * reported immediately (setTimeout 0) if the body is never
     * read; a read body is reported once (`bodySent` flag). Text
     * responses (content-type text wildcard, `json`, `xml`,
     * `javascript`, `mpegurl`) are decoded up to 2,097,152 bytes
     * and reported; otherwise only metadata. A disallowed fetch is
     * rejected with `TypeError("Failed to fetch")`.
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
  function trunc(text){ return (text && text.length > MAX_BODY) ? text.substring(0, MAX_BODY) : (text || ''); }
  function isTextContentType(ct){
    var c = String(ct || '').toLowerCase();
    return c.indexOf('text/') === 0 || c.indexOf('json') !== -1 || c.indexOf('xml') !== -1 || c.indexOf('javascript') !== -1 || c.indexOf('mpegurl') !== -1;
  }
  var OrigXHR = window.XMLHttpRequest;
  function PatchedXHR(){
    var xhr = new OrigXHR();
    var method = 'GET', url = '', headers = {}, asyncFlag = true;
    var origOpen = xhr.open, origSend = xhr.send, origSetHeader = xhr.setRequestHeader, origAbort = xhr.abort;
    xhr.open = function(m, u, async, user, password){
      method = String(m || 'GET'); url = String(u || '');
      asyncFlag = (async !== false);
      if (!isAllowed(url, method)) { url = neuterUrl(); }
      return origOpen.call(xhr, method, url, asyncFlag, user, password);
    };
    xhr.setRequestHeader = function(name, value){
      if (!isForbiddenHeader(name)) { headers[String(name)] = String(value); }
      return origSetHeader.call(xhr, name, value);
    };
    xhr.send = function(body){
      try { bridge.logXHR(pageUrl(), url, method); } catch (e) {}
      var self = xhr;
      var reported = false;
      function onDone(){
        if (reported) return;
        reported = true;
        var status = 0;
        try { status = self.status; } catch (e) {}
        if (status === 0) return;
        var ct = '', cd = '', cl = '', cr = '';
        try { ct = self.getResponseHeader('content-type') || ''; } catch (e) {}
        try { cd = self.getResponseHeader('content-disposition') || ''; } catch (e) {}
        try { cl = self.getResponseHeader('content-length') || ''; } catch (e) {}
        try { cr = self.getResponseHeader('content-range') || ''; } catch (e) {}
        var respUrl = '';
        try { respUrl = self.responseURL || url; } catch (e) { respUrl = url; }
        report(method, url, respUrl, trunc(bodyText(self)), ct, cd, cl, cr, headers, 'XMLHttpRequest');
      }
      xhr.addEventListener('load', onDone);
      xhr.addEventListener('loadend', onDone);
      return origSend.call(xhr, body);
    };
    xhr.abort = function(){ return origAbort.call(xhr); };
    return xhr;
  }
  PatchedXHR.DONE = OrigXHR.DONE; PatchedXHR.HEADERS_RECEIVED = OrigXHR.HEADERS_RECEIVED; PatchedXHR.LOADING = OrigXHR.LOADING; PatchedXHR.OPENED = OrigXHR.OPENED; PatchedXHR.UNSENT = OrigXHR.UNSENT;
  window.XMLHttpRequest = PatchedXHR;
  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function(input, init){
      var url = (typeof input === 'string') ? input : (input && input.url) || '';
      var method = (init && init.method) || 'GET';
      url = String(url); method = String(method);
      if (!isAllowed(url, method)) {
        return Promise.reject(new TypeError('Failed to fetch'));
      }
      try { bridge.logXHR(pageUrl(), url, method); } catch (e) {}
      return origFetch.apply(window, arguments).then(function(resp){
        var bodySent = false;
        function reportResponse(r, body){
          if (bodySent) return; bodySent = true;
          var ct = r.headers.get('content-type') || '';
          var cd = r.headers.get('content-disposition') || '';
          var cl = r.headers.get('content-length') || '';
          var cr = r.headers.get('content-range') || '';
          report(method, url, r.url || url, body, ct, cd, cl, cr, {}, 'fetch');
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
    };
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
     * The blob registry is part of every entry.
     */
    private val combinedCache = AtomicReferenceArray<String?>(128)

    /**
     * The combined script for a 7-bit [mask]: the blob registry
     * plus exactly the enabled scripts, in bit order (AJAX,
     * POPUP, WEBSOCKET, VIEWPORT, TEXT_SELECTION,
     * RESOURCE_TYPE_HINTS, DDOS_CHECK). Results are cached — the
     * same mask always returns the same string instance.
     */
    fun getCombined(mask: Int): String {
        val m = mask and MASK_ALL
        combinedCache.get(m)?.let { return it }
        val parts = ArrayList<String>(8)
        parts.add(BLOB_REGISTRY_SCRIPT)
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
        return WebViewCompat.addDocumentStartJavaScript(webView, getCombined(mask), setOf("*"))
    }

    /**
     * Install the long-press capture script on [webView] with a
     * fresh [nonce]. Returns the [ScriptHandler] to keep (call
     * `remove()` on it when the WebView is re-created), or null
     * when the feature is unsupported.
     */
    fun installLongPressCaptureScript(webView: WebView, nonce: String): ScriptHandler? {
        if (!isDocumentStartScriptSupported()) return null
        return WebViewCompat.addDocumentStartJavaScript(webView, longPressScript(nonce), setOf("*"))
    }
}
