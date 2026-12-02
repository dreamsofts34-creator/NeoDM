package com.dreamsofts.neodm.fulguris.sw

/**
 * The page-side service-worker download script (spec 025 Batch E, §4).
 *
 * NeoDM's own JavaScript, written from the FEATURE_MAP §4 logic — no
 * 1DM script text is copied (clean-room, per spec 025). The script
 * runs as a document-start script on the top window only and talks
 * to the native [ServiceWorkerDownloadBridge] through two objects:
 *
 * - the *message* object (a `WebMessageListener` injected by the
 *   bridge, named `__ndmWorker_<uuid>`): the page posts JSON
 *   messages — and binary `ArrayBuffer` chunks — to it;
 * - the *command* object (a JS function named
 *   `__ndmWorkerCmd_<uuid>`, non-writable/non-configurable): the
 *   bridge calls it with `{operation, id, document, sequence[, url,
 *   header, binary]}` to drive `prepare` / `scope` / `pull` /
 *   `release`.
 *
 * The two names are injected at install time by replacing the
 * [MESSAGE_PLACEHOLDER] / [COMMAND_PLACEHOLDER] tokens in
 * [SCRIPT] (see [withNames]). The placeholders themselves use our
 * own `__NDM_…` namespace (Batch D's marker-rename pattern — the
 * 1DM tokens were `__IDM_…`).
 *
 * Protocol (1DM's shape, our words):
 * - `hello {controlled}` on `controllerchange` + `pageshow`;
 *   `pagehide` releases every active download and sends `gone`.
 * - `prepare`: the fetch is a *probe* — it only succeeds when the
 *   page's service worker serves the URL itself (status 200, not
 *   redirected, final URL == requested URL, body present). The
 *   fetch carries the probe header (`{PROBE_HEADER: id}`) so the
 *   native side can answer 418 when the worker does NOT serve it
 *   (the request then falls through to the app's interceptor,
 *   which 418s it) — a 418 means "the worker cannot serve this",
 *   and the page reports `fallback`. A worker that *does* serve it
 *   answers from its own cache/storage before the app ever sees
 *   the request, so the fetch returns 200 and the page reports
 *   `ready` with the response metadata.
 * - `scope`: reads the context page's
 *   `meta[name="ndm-worker-context"]` — its content must equal the
 *   command's `id`, else the scope is `""` — and reports the
 *   service worker's active scope.
 * - `pull`: sends the next ≤ 32 KiB slice of the response body
 *   (base64 text, or a binary `ArrayBuffer` when the bridge asked
 *   for binary: 4-byte big-endian header length + JSON header +
 *   raw bytes). When the reader is done it sends one final chunk
 *   with `end: true` and empty data, then releases the entry.
 */
object ServiceWorkerDownloadJs {

    /** Token in [SCRIPT] replaced by the WebMessageListener name at install. */
    const val MESSAGE_PLACEHOLDER: String = "__NDM_MESSAGE_OBJECT__"

    /** Token in [SCRIPT] replaced by the command function name at install. */
    const val COMMAND_PLACEHOLDER: String = "__NDM_COMMAND_OBJECT__"

    /** The context-page marker meta (our namespace; 1DM's was `idm-worker-context`). */
    const val META_NAME: String = "ndm-worker-context"

    /** The script, with the two placeholders above. Install via [withNames]. */
    val SCRIPT: String = """
(function () {
  'use strict';
  if (window !== window.top) return;
  if (typeof fetch !== 'function' || typeof ReadableStream === 'undefined') return;
  var MESSAGE = '__NDM_MESSAGE_OBJECT__';
  var COMMAND = '__NDM_COMMAND_OBJECT__';
  var CHUNK = 32768;
  var MAX_ACTIVE = 4;

  function newDocumentId() {
    var out = [];
    var i;
    if (window.crypto && window.crypto.getRandomValues) {
      var a = new Uint32Array(4);
      window.crypto.getRandomValues(a);
      for (i = 0; i < 4; i++) out.push(String(a[i]));
    } else {
      for (i = 0; i < 4; i++) out.push(String(Math.floor(Math.random() * 4294967296)));
    }
    return out.join('-');
  }

  var documentId = newDocumentId();
  var active = {};

  function messageObject() {
    var obj = window[MESSAGE];
    if (obj && typeof obj.postMessage === 'function') return obj;
    return null;
  }
  function post(msg) {
    var obj = messageObject();
    if (obj) { try { obj.postMessage(JSON.stringify(msg)); } catch (e) {} }
  }
  function postBinary(buffer) {
    var obj = messageObject();
    if (obj) { try { obj.postMessage(buffer); } catch (e) {} }
  }
  function isControlled() {
    return !!(navigator.serviceWorker && navigator.serviceWorker.controller);
  }
  function hello() {
    post({kind: 'hello', document: documentId, origin: location.origin, controlled: isControlled()});
  }
  function fallback(id) {
    post({kind: 'fallback', id: id, document: documentId});
  }
  function releaseEntry(id) {
    var e = active[id];
    if (!e) return;
    delete active[id];
    try { if (e.abort) e.abort.abort(); } catch (err) {}
    try { if (e.reader) e.reader.cancel(); } catch (err) {}
  }
  function releaseAll() {
    Object.keys(active).forEach(releaseEntry);
  }

  function doPrepare(e) {
    if (!e || typeof e.url !== 'string') return;
    if (Object.keys(active).length >= MAX_ACTIVE || active[e.id]) { fallback(e.id); return; }
    var u;
    try { u = new URL(e.url); } catch (err) { fallback(e.id); return; }
    if (u.origin !== location.origin) { fallback(e.id); return; }
    if (u.href !== e.url) { fallback(e.id); return; }
    if (!navigator.serviceWorker || typeof navigator.serviceWorker.getRegistration !== 'function') {
      fallback(e.id); return;
    }
    var abort = ('AbortController' in window) ? new AbortController() : null;
    navigator.serviceWorker.getRegistration().then(function (reg) {
      if (!reg || !reg.active || reg.active !== navigator.serviceWorker.controller) {
        post({kind: 'context', id: e.id, document: documentId});
        return;
      }
      var headers = {};
      headers[e.header] = e.id;
      var opts = {method: 'GET', headers: headers, credentials: 'include', mode: 'same-origin', cache: 'no-store', redirect: 'error'};
      if (abort) opts.signal = abort.signal;
      fetch(e.url, opts).then(function (resp) {
        if (!navigator.serviceWorker.controller || navigator.serviceWorker.controller !== reg.active) { fallback(e.id); return; }
        if (!resp || resp.status !== 200 || resp.redirected || resp.url !== e.url || !resp.body) { fallback(e.id); return; }
        var len = -1;
        var rawLen = resp.headers.get('Content-Length');
        if (rawLen !== null && /^[0-9]+$/.test(rawLen)) { len = parseInt(rawLen, 10); }
        active[e.id] = {reader: resp.body.getReader(), busy: false, sequence: 0, pending: null, offset: 0, binary: !!e.binary, abort: abort};
        post({kind: 'ready', id: e.id, document: documentId, url: e.url, status: resp.status, redirected: resp.redirected, mime: resp.headers.get('Content-Type'), disposition: resp.headers.get('Content-Disposition'), length: len});
      }).catch(function () { fallback(e.id); });
    }).catch(function () { fallback(e.id); });
  }

  function doScope(e) {
    var meta = document.querySelector('meta[name="ndm-worker-context"]');
    if (!meta || meta.getAttribute('content') !== e.id) {
      post({kind: 'scope', id: e.id, document: documentId, scope: ''});
      return;
    }
    if (!navigator.serviceWorker || typeof navigator.serviceWorker.getRegistration !== 'function') {
      post({kind: 'scope', id: e.id, document: documentId, scope: ''});
      return;
    }
    navigator.serviceWorker.getRegistration().then(function (reg) {
      var scope = (reg && reg.scope) ? reg.scope : '';
      post({kind: 'scope', id: e.id, document: documentId, scope: scope});
    }).catch(function () {
      post({kind: 'scope', id: e.id, document: documentId, scope: ''});
    });
  }

  function bytesToBase64(bytes) {
    var bin = '';
    var i;
    for (i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
    return btoa(bin);
  }
  function sendChunkText(id, sequence, end, base64) {
    post({kind: 'chunk', id: id, document: documentId, sequence: sequence, end: end, data: base64});
  }
  function sendChunkBinary(id, sequence, end, bytes) {
    var header = JSON.stringify({kind: 'chunk', id: id, document: documentId, sequence: sequence, end: end});
    var headerBytes = new TextEncoder().encode(header);
    var out = new Uint8Array(4 + headerBytes.length + bytes.length);
    var view = new DataView(out.buffer);
    view.setUint32(0, headerBytes.length, false);
    out.set(headerBytes, 4);
    out.set(bytes, 4 + headerBytes.length);
    postBinary(out.buffer);
  }
  function sendNextSlice(entry, id) {
    var remaining = entry.pending.length - entry.offset;
    var n = Math.min(CHUNK, remaining);
    var slice = entry.pending.subarray(entry.offset, entry.offset + n);
    entry.offset += n;
    var seq = entry.sequence++;
    if (entry.binary) sendChunkBinary(id, seq, false, slice);
    else sendChunkText(id, seq, false, bytesToBase64(slice));
    entry.busy = false;
  }
  function pump(entry, id) {
    if (entry.pending && entry.offset < entry.pending.length) {
      sendNextSlice(entry, id);
      return;
    }
    entry.pending = null;
    entry.offset = 0;
    entry.reader.read().then(function (result) {
      if (result.done) {
        var seq = entry.sequence++;
        // The end chunk carries no payload, so it is always a text
        // message — a binary message must have a non-empty payload
        // (its header length is < total - 4).
        sendChunkText(id, seq, true, '');
        entry.busy = false;
        releaseEntry(id);
        return;
      }
      entry.pending = result.value;
      entry.offset = 0;
      sendNextSlice(entry, id);
    }).catch(function () {
      entry.busy = false;
      post({kind: 'error', id: id, document: documentId});
    });
  }
  function doPull(e) {
    var entry = active[e.id];
    if (!entry || !entry.reader || entry.busy) return;
    if (typeof e.sequence !== 'number' || e.sequence !== entry.sequence) return;
    entry.busy = true;
    pump(entry, e.id);
  }
  function doRelease(e) {
    releaseEntry(e.id);
  }

  function command(e) {
    if (!e || e.document !== documentId) return;
    switch (e.operation) {
      case 'prepare': doPrepare(e); break;
      case 'scope': doScope(e); break;
      case 'pull': doPull(e); break;
      case 'release': doRelease(e); break;
      default: break;
    }
  }
  Object.defineProperty(window, COMMAND, {value: command, writable: false, configurable: false});

  if (navigator.serviceWorker && navigator.serviceWorker.addEventListener) {
    navigator.serviceWorker.addEventListener('controllerchange', hello);
  }
  window.addEventListener('pageshow', hello);
  window.addEventListener('pagehide', function () {
    releaseAll();
    post({kind: 'gone', document: documentId});
  });
  hello();
})();
""".trimIndent()

    /**
     * The install-time script: [SCRIPT] with the two placeholder
     * tokens replaced by the quoted object names. The names are
     * inserted bare (they are used as `window[NAME]` / a property
     * key), so they must already be valid JS identifiers — the
     * bridge only ever passes its own `__ndmWorker_…` names.
     */
    fun withNames(messageObject: String, commandObject: String): String =
        SCRIPT
            .replace(MESSAGE_PLACEHOLDER, messageObject)
            .replace(COMMAND_PLACEHOLDER, commandObject)
}
