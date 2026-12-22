package com.uab.inspector

/**
 * Generates read-only JavaScript probes for element hierarchy lookup (parent/children navigation
 * during visual selection) and live selector re-identification validation.
 *
 * Strictly observational: NEVER clicks, types, submits, or dispatches synthetic user actions.
 */
object DomSelectionAndProbeScripts {

  fun buildNodeHierarchyScript(
    sessionId: String,
    nodeId: String,
    maxChildren: Int = 8,
  ): String {
    val sessJs = DomScriptProvider.quoteJsString(sessionId)
    val nodeJs = DomScriptProvider.quoteJsString(nodeId)
    val safeMaxChildren = maxChildren.coerceIn(1, 20)

    return """
(function() {
  try {
    var SESSION_ID = $sessJs;
    var NODE_ID = $nodeJs;
    var MAX_CHILDREN = $safeMaxChildren;
    var reg = (window.__uabInspectRegistry && window.__uabInspectRegistry[SESSION_ID]) ? window.__uabInspectRegistry[SESSION_ID] : null;
    if (!reg || !reg[NODE_ID]) {
      return JSON.stringify({ found: false, parent: null, children: [] });
    }
    var el = reg[NODE_ID];

    function clip(s, len) {
      if (!s) return '';
      var t = String(s).replace(/\s+/g, ' ').trim();
      return t.length > len ? t.substring(0, len) + '...' : t;
    }

    function summarize(node, childIdx) {
      if (!node || node.nodeType !== 1) return null;
      var tag = (node.tagName || 'div').toLowerCase();
      var label = node.getAttribute('aria-label') || clip(node.innerText || node.textContent || '', 48) || (node.id ? ('#' + node.id) : ('<' + tag + '>'));
      var key = null;
      var keys = Object.keys(reg);
      for (var i = 0; i < keys.length; i++) {
        if (reg[keys[i]] === node) {
          key = keys[i];
          break;
        }
      }
      if (!key) {
        key = 'uab_rel_' + Math.random().toString(36).slice(2, 10);
        reg[key] = node;
      }
      return {
        nodeId: key,
        tagName: tag,
        elementId: node.id || null,
        displayName: clip(label, 52),
        childIndex: childIdx
      };
    }

    var parentEl = el.parentElement;
    if (!parentEl && el.getRootNode) {
      var root = el.getRootNode();
      if (root && root.host && root.host.nodeType === 1) {
        parentEl = root.host;
      }
    }
    var parentSummary = (parentEl && parentEl.tagName && parentEl.tagName.toLowerCase() !== 'html')
      ? summarize(parentEl, 0)
      : null;

    var childSummaries = [];
    var kids = el.children || [];
    for (var c = 0; c < kids.length && childSummaries.length < MAX_CHILDREN; c++) {
      var kid = kids[c];
      if (!kid || kid.nodeType !== 1) continue;
      var tagUp = (kid.tagName || '').toUpperCase();
      if (tagUp === 'SCRIPT' || tagUp === 'STYLE' || tagUp === 'NOSCRIPT') continue;
      var s = summarize(kid, c);
      if (s) childSummaries.push(s);
    }

    return JSON.stringify({
      found: true,
      parent: parentSummary,
      children: childSummaries
    });
  } catch (err) {
    return JSON.stringify({ found: false, parent: null, children: [], error: String(err && err.message || err) });
  }
})();
""".trimIndent()
  }

  /**
   * Probes a list of candidate selectors against the live document (including open Shadow DOM
   * roots and accessible same-origin iframes) without modifying the DOM or triggering actions.
   */
  fun buildSelectorProbeScript(
    selectors: List<ElementSelector>,
    frameId: String? = null,
    framePath: List<String> = listOf("main"),
  ): String {
    val serializedSelectors = selectors.joinToString(prefix = "[", separator = ",", postfix = "]") { sel ->
      val shadowJson = sel.shadowPath.joinToString(prefix = "[", separator = ",", postfix = "]") {
        DomScriptProvider.quoteJsString(it)
      }
      """{"type":${DomScriptProvider.quoteJsString(sel.type.name)},"value":${DomScriptProvider.quoteJsString(sel.value)},"shadowPath":$shadowJson,"frameId":${DomScriptProvider.quoteJsString(sel.frameId ?: frameId ?: "main")}}"""
    }
    val framePathJson = framePath.joinToString(prefix = "[", separator = ",", postfix = "]") {
      DomScriptProvider.quoteJsString(it)
    }

    return """
(function() {
  try {
    var CANDIDATES = $serializedSelectors;
    var TARGET_FRAME_PATH = $framePathJson;

    function resolveFrameDocument(frameId) {
      if (!frameId || frameId === 'main') {
        return { available: true, doc: document, reason: null };
      }
      var iframes = document.querySelectorAll('iframe');
      var matchIdx = -1;
      var m = /iframe_(\d+)$/.exec(frameId);
      if (m) {
        matchIdx = parseInt(m[1], 10) - 1;
      }
      if (matchIdx >= 0 && matchIdx < iframes.length) {
        try {
          var childDoc = iframes[matchIdx].contentDocument || (iframes[matchIdx].contentWindow && iframes[matchIdx].contentWindow.document);
          if (childDoc && childDoc.documentElement) {
            return { available: true, doc: childDoc, reason: null };
          }
        } catch (e) {
          return { available: false, doc: null, reason: 'Cross-origin or inaccessible iframe.' };
        }
      }
      return { available: false, doc: null, reason: 'Recorded iframe (' + frameId + ') is unavailable on current page.' };
    }

    function resolveShadowRoot(baseDoc, shadowPath) {
      var cur = baseDoc;
      if (!shadowPath || shadowPath.length === 0) return { ok: true, root: cur };
      for (var i = 0; i < shadowPath.length; i++) {
        var host = null;
        try {
          host = cur.querySelector(shadowPath[i]);
        } catch (e) {
          return { ok: false, invalid: true, error: String(e && e.message || e) };
        }
        if (!host || !host.shadowRoot) {
          return { ok: false, invalid: false, error: 'Shadow host not found or shadow root is closed.' };
        }
        cur = host.shadowRoot;
      }
      return { ok: true, root: cur };
    }

    var results = [];
    for (var i = 0; i < CANDIDATES.length; i++) {
      var c = CANDIDATES[i];
      var fRes = resolveFrameDocument(c.frameId);
      if (!fRes.available || !fRes.doc) {
        results.push({ index: i, matchCount: 0, isSyntaxValid: true, frameAvailable: false, error: fRes.reason });
        continue;
      }
      var doc = fRes.doc;
      if (c.type === 'SEMANTIC' || c.type === 'ACCESSIBLE_NAME') {
        results.push({ index: i, matchCount: -1, isSyntaxValid: true, frameAvailable: true, error: null });
        continue;
      }
      if (c.type === 'XPATH') {
        try {
          var snap = doc.evaluate(c.value, doc, null, XPathResult.ORDERED_NODE_SNAPSHOT_TYPE, null);
          results.push({ index: i, matchCount: snap ? snap.snapshotLength : 0, isSyntaxValid: true, frameAvailable: true, error: null });
        } catch (e) {
          results.push({ index: i, matchCount: 0, isSyntaxValid: false, frameAvailable: true, error: String(e && e.message || e) });
        }
        continue;
      }
      var sRes = resolveShadowRoot(doc, c.shadowPath);
      if (!sRes.ok) {
        results.push({
          index: i,
          matchCount: 0,
          isSyntaxValid: !sRes.invalid,
          frameAvailable: true,
          error: sRes.error || null
        });
        continue;
      }
      var localSel = c.type === 'SHADOW_PIERCING' ? String(c.value).split(' >>> ').pop() : c.value;
      try {
        var nodes = sRes.root.querySelectorAll(localSel);
        results.push({ index: i, matchCount: nodes ? nodes.length : 0, isSyntaxValid: true, frameAvailable: true, error: null });
      } catch (e) {
        results.push({ index: i, matchCount: 0, isSyntaxValid: false, frameAvailable: true, error: String(e && e.message || e) });
      }
    }

    return JSON.stringify({
      url: location.href || '',
      title: document.title || '',
      framePathChecked: TARGET_FRAME_PATH,
      results: results
    });
  } catch (err) {
    return JSON.stringify({ error: String(err && err.message || err), results: [] });
  }
})();
""".trimIndent()
  }
}
