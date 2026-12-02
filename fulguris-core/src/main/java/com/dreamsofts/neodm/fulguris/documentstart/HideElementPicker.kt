package com.dreamsofts.neodm.fulguris.documentstart

import android.webkit.JavascriptInterface

/**
 * The on-page hide-element picker (spec 025 Batch D, §19 — the
 * picker Batch C's composer was waiting for).
 *
 * Batch C built the composer (site + CSS selector → a
 * `domain##selector` manual rule via `addManualRule`); this is
 * the picker that lets the user tap an element on the page to
 * hide it. The flow: the user taps "Pick on page" in the
 * ad-blocker settings → the host starts the picker on the
 * current tab → the picker script highlights the element under
 * the finger/mouse → the user taps it → the script computes a
 * unique CSS selector and reports it through
 * [HideElementPickerBridge] → the host shows a confirm dialog
 * ("Hide this element on <site>?") → confirm adds
 * `domain##selector` via `addManualRule`.
 *
 * The picker script is injected into the LIVE page with
 * `evaluateJavascript` (it is a runtime mode the user toggles,
 * not a document-start script). The bridge is
 * `window._ndmPickerBridge`, added by the tab when the picker
 * starts. The bridge stays attached after the picker stops (a
 * `JavascriptInterface` cannot be removed) but its methods are
 * no-ops when the picker is not active, and the picker script
 * removes itself (`__ndm_picker_stop`) on stop.
 *
 * The script is NeoDM's own JavaScript, written from the
 * FEATURE_MAP description of what the picker does.
 */
object HideElementPickerScript {

    /**
     * The picker script. Highlights the element under the
     * pointer (a 2px orange outline — our brand colour), computes
     * a unique CSS selector on tap (id → a class that narrows it
     * among same-tag siblings → `:nth-of-type`, verified unique
     * with `querySelectorAll` at each step), reports it via
     * `onElementPicked(selector)`, then stops itself. The tap is
     * captured (`preventDefault` + `stopPropagation`, capture
     * phase) so tapping a link does not navigate. Escape cancels
     * via `onPickerCancelled()`.
     */
    val PICKER_SCRIPT: String = """
(function(){
  if (window.__ndm_picker_active) return;
  window.__ndm_picker_active = true;
  var bridge = window._ndmPickerBridge;
  if (!bridge) { window.__ndm_picker_active = false; return; }
  var highlighted = null;
  function cssEscape(s){ return String(s).replace(/([!"#$%&'()*+,.\/:;<=>?@\[\\\]^`{|}~])/g, '\\$1'); }
  function uniqueSelector(el){
    if (el.id) {
      var idSel = '#' + cssEscape(el.id);
      try { if (document.querySelectorAll(idSel).length === 1) return idSel; } catch (e) {}
    }
    var parts = [];
    var node = el;
    while (node && node.nodeType === 1) {
      var seg = node.tagName.toLowerCase();
      var classes = (node.className && typeof node.className === 'string') ? node.className.split(/\s+/).filter(function(c){ return c.length > 0; }) : [];
      var narrowed = false;
      for (var i = 0; i < classes.length; i++) {
        var cand = seg + '.' + cssEscape(classes[i]);
        try {
          var parent = node.parentElement || document;
          if (parent.querySelectorAll(':scope > ' + cand).length === 1) { seg = cand; narrowed = true; break; }
        } catch (e) {}
      }
      if (!narrowed) {
        var sibs = node.parentElement ? node.parentElement.children : [];
        var count = 0, index = 0;
        for (var j = 0; j < sibs.length; j++) {
          if (sibs[j].tagName === node.tagName) { count++; if (sibs[j] === node) index = count; }
        }
        if (count > 1) seg += ':nth-of-type(' + index + ')';
      }
      parts.unshift(seg);
      var sel = parts.join(' > ');
      try { if (document.querySelectorAll(sel).length === 1) return sel; } catch (e) {}
      node = node.parentElement;
    }
    return parts.join(' > ');
  }
  function highlight(el){
    if (highlighted === el) return;
    clearHighlight();
    highlighted = el;
    el.style.outline = '2px solid #F2501B';
    el.style.outlineOffset = '1px';
  }
  function clearHighlight(){
    if (!highlighted) return;
    highlighted.style.outline = '';
    highlighted.style.outlineOffset = '';
    highlighted = null;
  }
  function onMove(e){
    var el = e.target;
    if (el && el.nodeType === 1) highlight(el);
  }
  function onTap(e){
    e.preventDefault();
    e.stopPropagation();
    var el = e.target;
    if (!el || el.nodeType !== 1) { stop(); return; }
    var selector = uniqueSelector(el);
    clearHighlight();
    stop();
    try { bridge.onElementPicked(selector); } catch (err) {}
  }
  function onKey(e){
    if (e.key === 'Escape') { stop(); try { bridge.onPickerCancelled(); } catch (err) {} }
  }
  function stop(){
    if (!window.__ndm_picker_active) return;
    window.__ndm_picker_active = false;
    clearHighlight();
    document.removeEventListener('mousemove', onMove, true);
    document.removeEventListener('mouseover', onMove, true);
    document.removeEventListener('click', onTap, true);
    document.removeEventListener('keydown', onKey, true);
    window.__ndm_picker_stop = undefined;
  }
  window.__ndm_picker_stop = stop;
  document.addEventListener('mousemove', onMove, true);
  document.addEventListener('mouseover', onMove, true);
  document.addEventListener('click', onTap, true);
  document.addEventListener('keydown', onKey, true);
})();
""".trimIndent()

    /** Remove the picker from the page (calls its own stop function). */
    const val CLEANUP_SCRIPT: String =
        "if (window.__ndm_picker_stop) { window.__ndm_picker_stop(); }"
}

/**
 * The picker's JS-to-native bridge (`window._ndmPickerBridge`).
 * Separate from [JsBridge]: the picker is a runtime mode with
 * its own lifecycle, and its callbacks are the picker's, not the
 * document-start engine's. Methods are no-ops when the picker
 * is not [active] (the interface cannot be removed from the
 * WebView, so the flag is the guard).
 */
class HideElementPickerBridge(
    /** Called with the picked element's unique CSS selector. */
    private val onPicked: (selector: String) -> Unit = {},
    /** Called when the user cancels (Escape). */
    private val onCancelled: () -> Unit = {},
) {
    /** True while the picker is running on the page. */
    @Volatile
    var active: Boolean = false

    @JavascriptInterface
    fun onElementPicked(selector: String) {
        if (!active) return
        try {
            onPicked(selector)
        } catch (_: Exception) {
            // Never throw into the page.
        }
    }

    @JavascriptInterface
    fun onPickerCancelled() {
        if (!active) return
        try {
            onCancelled()
        } catch (_: Exception) {
            // Never throw into the page.
        }
    }
}
