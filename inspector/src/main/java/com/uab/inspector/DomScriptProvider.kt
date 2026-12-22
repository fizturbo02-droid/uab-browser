package com.uab.inspector

object DomScriptProvider {

  fun quoteJsString(value: String): String = buildString(value.length + 2) {
    append('"')
    for (ch in value) {
      when (ch) {
        '\\' -> append("\\\\")
        '"' -> append("\\\"")
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        '\t' -> append("\\t")
        '\b' -> append("\\b")
        '\u000C' -> append("\\f")
        '<' -> append("\\u003C")
        '>' -> append("\\u003E")
        '&' -> append("\\u0026")
        '\u2028' -> append("\\u2028")
        '\u2029' -> append("\\u2029")
        else -> append(ch)
      }
    }
    append('"')
  }

  fun buildInspectionScript(
    requestId: String,
    sessionId: String,
    mode: InspectionMode,
    limits: InspectionLimits,
    includeHidden: Boolean,
    includeIframes: Boolean,
    includeShadowDom: Boolean,
    singleQuery: SingleElementQuery? = null,
  ): String {
    val modeName = quoteJsString(mode.name)
    val reqIdJs = quoteJsString(requestId)
    val sessIdJs = quoteJsString(sessionId)
    val queryTypeJs = when (singleQuery) {
      is SingleElementQuery.ByNodeId -> quoteJsString("NODE_ID")
      is SingleElementQuery.ByCss -> quoteJsString("CSS")
      is SingleElementQuery.ByXPath -> quoteJsString("XPATH")
      is SingleElementQuery.ByViewportPoint -> quoteJsString("POINT")
      is SingleElementQuery.ByRelativeNode -> quoteJsString("RELATIVE")
      null -> quoteJsString("")
    }
    val queryValJs = when (singleQuery) {
      is SingleElementQuery.ByNodeId -> quoteJsString(singleQuery.nodeId)
      is SingleElementQuery.ByCss -> quoteJsString(singleQuery.selector)
      is SingleElementQuery.ByXPath -> quoteJsString(singleQuery.xPath)
      is SingleElementQuery.ByViewportPoint -> quoteJsString("${singleQuery.normalizedX},${singleQuery.normalizedY}")
      is SingleElementQuery.ByRelativeNode -> quoteJsString(singleQuery.nodeId)
      null -> quoteJsString("")
    }
    val queryFrameJs = when (singleQuery) {
      is SingleElementQuery.ByCss -> quoteJsString(singleQuery.frameId ?: "")
      is SingleElementQuery.ByXPath -> quoteJsString(singleQuery.frameId ?: "")
      is SingleElementQuery.ByRelativeNode -> quoteJsString("${singleQuery.direction.name}:${singleQuery.childIndex}")
      else -> quoteJsString("")
    }
    val shadowArrJs = when (singleQuery) {
      is SingleElementQuery.ByCss ->
        singleQuery.shadowPath.joinToString(prefix = "[", separator = ",", postfix = "]") { quoteJsString(it) }
      else -> "[]"
    }

    return """
(function() {
  try {
    var REQUEST_ID = $reqIdJs;
    var SESSION_ID = $sessIdJs;
    var MODE = $modeName;
    var MAX_ELEMENTS = ${limits.maxElements.coerceIn(1, 2500)};
    var MAX_TEXT = ${limits.maxTextLength.coerceIn(20, 1000)};
    var MAX_VALUE = ${limits.maxValueLength.coerceIn(20, 500)};
    var MAX_ATTR = ${limits.maxAttributeLength.coerceIn(20, 500)};
    var MAX_IFRAME_DEPTH = ${limits.maxIframeDepth.coerceIn(0, 6)};
    var MAX_SHADOW_DEPTH = ${limits.maxShadowDepth.coerceIn(0, 8)};
    var INCLUDE_HIDDEN = $includeHidden;
    var INCLUDE_IFRAMES = $includeIframes;
    var INCLUDE_SHADOW = $includeShadowDom;
    var QUERY_TYPE = $queryTypeJs;
    var QUERY_VALUE = $queryValJs;
    var QUERY_FRAME = $queryFrameJs;
    var QUERY_SHADOW = $shadowArrJs;

    if (!window.__uabInspectRegistry) {
      window.__uabInspectRegistry = {};
    }
    var oldKeys = Object.keys(window.__uabInspectRegistry);
    for (var ok = 0; ok < oldKeys.length; ok++) {
      if (oldKeys[ok] !== SESSION_ID) {
        delete window.__uabInspectRegistry[oldKeys[ok]];
      }
    }
    if (!window.__uabInspectRegistry[SESSION_ID]) {
      window.__uabInspectRegistry[SESSION_ID] = {};
    }
    var registry = window.__uabInspectRegistry[SESSION_ID];

    var warnings = [];
    var frames = [];
    var elements = [];
    var nodeCounter = 0;
    var totalScannedNodes = 0;
    var formsCount = 0;
    var imagesCount = 0;
    var interactiveCount = 0;
    var shadowHostCount = 0;
    var accessibleIframeCount = 0;
    var crossOriginIframeCount = 0;
    var limitReached = false;
    var partialReason = null;

    var DYN_CLASS_RE = /^(css-[a-z0-9]+|sc-[a-zA-Z0-9]+|jss\d+|emotion-[a-z0-9]+|_[a-zA-Z0-9]{5,}|[a-z]{1,3}_[a-f0-9]{4,}|makeStyles-[a-zA-Z0-9-]+)$/;
    var SENSITIVE_RE = /(password|passwd|pwd|secret|token|pin|cvv|cvc|ssn|apikey|api_key|auth)/i;
    var SKIP_TAGS = { SCRIPT: 1, STYLE: 1, NOSCRIPT: 1, META: 1, LINK: 1, BR: 1, HR: 1, PATH: 1, SVG: 0 };

    function clip(s, maxLen) {
      if (s === null || s === undefined) return '';
      var str = String(s).replace(/\s+/g, ' ').trim();
      if (str.length > maxLen) return str.substring(0, maxLen) + '...';
      return str;
    }

    function cssEsc(val) {
      if (typeof CSS !== 'undefined' && typeof CSS.escape === 'function') {
        return CSS.escape(val);
      }
      return String(val).replace(/([^a-zA-Z0-9_-])/g, '\\$1');
    }

    function attrEsc(val) {
      return String(val).replace(/\\/g, '\\\\').replace(/"/g, '\\"');
    }

    function isSensitive(el) {
      var tag = (el.tagName || '').toLowerCase();
      var t = (el.getAttribute('type') || el.type || '').toLowerCase();
      if (tag === 'input' && t === 'password') return true;
      var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
      if (ac.indexOf('password') >= 0 || ac.indexOf('cc-number') >= 0 || ac.indexOf('cc-csc') >= 0) return true;
      var n = el.getAttribute('name') || '';
      var i = el.id || '';
      if (tag === 'input' && t === 'hidden' && SENSITIVE_RE.test(n + ' ' + i)) return true;
      if (SENSITIVE_RE.test(n) || SENSITIVE_RE.test(i)) return true;
      return false;
    }

    function isElementVisible(el, win, rect) {
      if (!el || !el.tagName) return false;
      var tag = el.tagName.toUpperCase();
      if (tag === 'INPUT' && (el.type || '').toLowerCase() === 'hidden') return false;
      try {
        var style = win.getComputedStyle(el);
        if (style) {
          if (style.display === 'none' || style.visibility === 'hidden' || style.visibility === 'collapse') return false;
          if (parseFloat(style.opacity) === 0) return false;
        }
      } catch (e) {}
      if (rect && rect.width <= 0 && rect.height <= 0) {
        if (typeof el.getClientRects === 'function' && el.getClientRects().length === 0) return false;
      }
      return true;
    }

    function computeCategory(el, win) {
      var tag = (el.tagName || '').toLowerCase();
      var role = (el.getAttribute('role') || '').toLowerCase();
      var type = (el.getAttribute('type') || '').toLowerCase();
      if (tag === 'button' || role === 'button' || (tag === 'input' && (type === 'button' || type === 'submit' || type === 'reset' || type === 'image'))) {
        return { category: 'BUTTON', interactive: true };
      }
      if (tag === 'a' && el.hasAttribute('href') || role === 'link') {
        return { category: 'LINK', interactive: true };
      }
      if (tag === 'input') {
        if (type === 'password') return { category: 'PASSWORD_INPUT', interactive: true };
        if (type === 'email') return { category: 'EMAIL_INPUT', interactive: true };
        if (type === 'number' || type === 'range') return { category: 'NUMBER_INPUT', interactive: true };
        if (type === 'search') return { category: 'SEARCH_INPUT', interactive: true };
        if (type === 'checkbox') return { category: 'CHECKBOX', interactive: true };
        if (type === 'radio') return { category: 'RADIO_BUTTON', interactive: true };
        if (type === 'hidden') return { category: 'OTHER', interactive: false };
        return { category: 'TEXT_INPUT', interactive: true };
      }
      if (tag === 'textarea') return { category: 'TEXTAREA', interactive: true };
      if (tag === 'select') return { category: 'SELECT_DROPDOWN', interactive: true };
      if (tag === 'form') return { category: 'FORM', interactive: false };
      if (tag === 'img') return { category: 'IMAGE', interactive: false };
      if (tag === 'video') return { category: 'VIDEO', interactive: false };
      if (tag === 'table') return { category: 'TABLE', interactive: false };
      if (tag === 'li') return { category: 'LIST_ITEM', interactive: false };
      if (tag === 'h1' || tag === 'h2' || tag === 'h3' || tag === 'h4' || tag === 'h5' || tag === 'h6') return { category: 'HEADING', interactive: false };
      if (tag === 'nav' || role === 'navigation') return { category: 'NAVIGATION', interactive: false };

      var ariaInteractive = {
        checkbox: 1, radio: 1, switch: 1, tab: 1, menuitem: 1,
        menuitemcheckbox: 1, menuitemradio: 1, option: 1, combobox: 1,
        textbox: 1, searchbox: 1, slider: 1, spinbutton: 1
      };
      if (ariaInteractive[role]) return { category: 'ARIA_INTERACTIVE', interactive: true };

      var hasHandler = el.hasAttribute('onclick') || typeof el.onclick === 'function' ||
        el.getAttribute('contenteditable') === 'true';
      var tabIdxAttr = el.getAttribute('tabindex');
      var hasPositiveTab = tabIdxAttr !== null && parseInt(tabIdxAttr, 10) >= 0;
      if (hasHandler || hasPositiveTab) {
        return { category: 'GENERIC_CLICKABLE', interactive: true };
      }
      if (tag === 'div' || tag === 'section' || tag === 'article' || tag === 'main' || tag === 'aside' || tag === 'header' || tag === 'footer') {
        return { category: 'CONTENT_CONTAINER', interactive: false };
      }
      return { category: 'OTHER', interactive: false };
    }

    function computeAccessibleName(el, doc) {
      var ariaLabel = el.getAttribute('aria-label');
      if (ariaLabel && ariaLabel.trim()) return ariaLabel.trim();
      var labelledBy = el.getAttribute('aria-labelledby');
      if (labelledBy && doc) {
        var ids = labelledBy.trim().split(/\s+/);
        var parts = [];
        for (var k = 0; k < ids.length; k++) {
          var refEl = doc.getElementById(ids[k]);
          if (refEl && refEl.textContent) parts.push(refEl.textContent.trim());
        }
        if (parts.length > 0) return parts.join(' ');
      }
      if (el.id && doc) {
        try {
          var lbl = doc.querySelector('label[for="' + attrEsc(el.id) + '"]');
          if (lbl && lbl.textContent && lbl.textContent.trim()) return lbl.textContent.trim();
        } catch (e) {}
      }
      var tag = (el.tagName || '').toLowerCase();
      if (tag === 'img') {
        var alt = el.getAttribute('alt');
        if (alt && alt.trim()) return alt.trim();
      }
      var ph = el.getAttribute('placeholder');
      if (ph && ph.trim()) return ph.trim();
      var t = el.getAttribute('title');
      if (t && t.trim()) return t.trim();
      var txt = (el.innerText || el.textContent || '').trim();
      return txt || '';
    }

    function queryCount(root, selector) {
      try {
        return root.querySelectorAll(selector).length;
      } catch (e) {
        return -1;
      }
    }

    function buildStructuralCss(el, root) {
      var segs = [];
      var cur = el;
      var depth = 0;
      while (cur && cur.nodeType === 1 && depth < 5) {
        var tag = cur.tagName.toLowerCase();
        if (cur.id) {
          var idSel = '#' + cssEsc(cur.id);
          if (queryCount(root, idSel) === 1) {
            segs.unshift(idSel);
            break;
          }
        }
        var dtid = cur.getAttribute('data-testid');
        if (dtid) {
          var dtSel = tag + '[data-testid="' + attrEsc(dtid) + '"]';
          if (queryCount(root, dtSel) === 1) {
            segs.unshift(dtSel);
            break;
          }
        }
        var parent = cur.parentElement;
        if (!parent) {
          segs.unshift(tag);
          break;
        }
        var siblings = parent.children;
        var sameTagCount = 0;
        var idx = 0;
        for (var i = 0; i < siblings.length; i++) {
          if (siblings[i].tagName === cur.tagName) {
            sameTagCount++;
            if (siblings[i] === cur) idx = sameTagCount;
          }
        }
        segs.unshift(sameTagCount > 1 ? (tag + ':nth-of-type(' + idx + ')') : tag);
        if (tag === 'body') break;
        cur = parent;
        depth++;
      }
      return segs.join(' > ');
    }

    function buildXPath(el, doc, inShadow) {
      var tag = el.tagName.toLowerCase();
      if (el.id) {
        var idXp = '//' + tag + "[@id='" + String(el.id).replace(/'/g, '') + "']";
        if (!inShadow && doc) {
          try {
            var count = doc.evaluate(idXp, doc, null, XPathResult.ORDERED_NODE_SNAPSHOT_TYPE, null).snapshotLength;
            return { value: idXp, count: count };
          } catch (e) {}
        }
        return { value: idXp, count: -1 };
      }
      var nameAttr = el.getAttribute('name');
      if (nameAttr && nameAttr.indexOf("'") < 0) {
        var nXp = '//' + tag + "[@name='" + nameAttr + "']";
        if (!inShadow && doc) {
          try {
            var nCount = doc.evaluate(nXp, doc, null, XPathResult.ORDERED_NODE_SNAPSHOT_TYPE, null).snapshotLength;
            return { value: nXp, count: nCount };
          } catch (e) {}
        }
      }
      var segs = [];
      var cur = el;
      var depth = 0;
      while (cur && cur.nodeType === 1 && depth < 7) {
        var t = cur.tagName.toLowerCase();
        var parent = cur.parentElement;
        if (!parent) {
          segs.unshift(t);
          break;
        }
        var sibs = parent.children;
        var pos = 0;
        var total = 0;
        for (var i = 0; i < sibs.length; i++) {
          if (sibs[i].tagName === cur.tagName) {
            total++;
            if (sibs[i] === cur) pos = total;
          }
        }
        segs.unshift(total > 1 ? (t + '[' + pos + ']') : t);
        if (t === 'html') break;
        cur = parent;
        depth++;
      }
      var path = '/' + segs.join('/');
      if (!inShadow && doc) {
        try {
          var pCount = doc.evaluate(path, doc, null, XPathResult.ORDERED_NODE_SNAPSHOT_TYPE, null).snapshotLength;
          return { value: path, count: pCount };
        } catch (e) {}
      }
      return { value: path, count: -1 };
    }

    function generateSelectors(el, doc, root, frameId, shadowSteps) {
      var tag = el.tagName.toLowerCase();
      var candidates = [];
      var inShadow = shadowSteps.length > 0;
      var shadowPathStrs = [];
      for (var s = 0; s < shadowSteps.length; s++) {
        shadowPathStrs.push(shadowSteps[s].hostSelector);
      }

      if (el.id) {
        var idSel = '#' + cssEsc(el.id);
        var c1 = queryCount(root, idSel);
        candidates.push({ type: 'ID', value: idSel, isVerifiedUnique: c1 === 1, matchCount: c1, shadowPath: shadowPathStrs, frameId: frameId });
      }

      var stableAttrs = ['data-testid', 'data-qa', 'data-cy', 'aria-label', 'title', 'href'];
      for (var a = 0; a < stableAttrs.length; a++) {
        var attrName = stableAttrs[a];
        var attrVal = el.getAttribute(attrName);
        if (attrVal && attrVal.trim() && attrVal.length <= 80) {
          var aSel = tag + '[' + attrName + '="' + attrEsc(attrVal.trim()) + '"]';
          var ca = queryCount(root, aSel);
          candidates.push({ type: 'ATTRIBUTE', value: aSel, isVerifiedUnique: ca === 1, matchCount: ca, shadowPath: shadowPathStrs, frameId: frameId });
        }
      }

      var nameAttr = el.getAttribute('name');
      if (nameAttr && nameAttr.trim()) {
        var nSel = tag + '[name="' + attrEsc(nameAttr.trim()) + '"]';
        var cn = queryCount(root, nSel);
        candidates.push({ type: 'NAME', value: nSel, isVerifiedUnique: cn === 1, matchCount: cn, shadowPath: shadowPathStrs, frameId: frameId });
      }

      var rawClass = typeof el.className === 'string' ? el.className.trim() : '';
      if (rawClass) {
        var classes = rawClass.split(/\s+/);
        var stableClasses = [];
        for (var c = 0; c < classes.length && stableClasses.length < 3; c++) {
          if (classes[c] && !DYN_CLASS_RE.test(classes[c])) {
            stableClasses.push(classes[c]);
          }
        }
        if (stableClasses.length > 0) {
          var cSel = tag + '.' + stableClasses.map(cssEsc).join('.');
          var cc = queryCount(root, cSel);
          candidates.push({ type: 'CLASS_LIST', value: cSel, isVerifiedUnique: cc === 1, matchCount: cc, shadowPath: shadowPathStrs, frameId: frameId });
        }
      }

      var structCss = buildStructuralCss(el, root);
      if (structCss) {
        var cs = queryCount(root, structCss);
        candidates.push({ type: 'CSS_STRUCTURAL', value: structCss, isVerifiedUnique: cs === 1, matchCount: cs, shadowPath: shadowPathStrs, frameId: frameId });
      }

      var xp = buildXPath(el, doc, inShadow);
      if (xp.value) {
        candidates.push({ type: 'XPATH', value: xp.value, isVerifiedUnique: xp.count === 1, matchCount: xp.count, shadowPath: shadowPathStrs, frameId: frameId });
      }

      var role = el.getAttribute('role') || '';
      var accName = computeAccessibleName(el, doc);
      if (role || accName) {
        var semVal = (role ? ('role=' + role + ' ') : '') + (accName ? ('name="' + clip(accName, 60) + '"') : ('tag=' + tag));
        candidates.push({ type: 'SEMANTIC', value: semVal.trim(), isVerifiedUnique: false, matchCount: -1, shadowPath: shadowPathStrs, frameId: frameId });
      }

      if (inShadow) {
        var bestLocal = null;
        for (var b = 0; b < candidates.length; b++) {
          if (candidates[b].type !== 'XPATH' && candidates[b].type !== 'SEMANTIC' && candidates[b].isVerifiedUnique) {
            bestLocal = candidates[b].value;
            break;
          }
        }
        if (bestLocal) {
          candidates.push({
            type: 'SHADOW_PIERCING',
            value: shadowPathStrs.join(' >>> ') + ' >>> ' + bestLocal,
            isVerifiedUnique: true,
            matchCount: 1,
            shadowPath: shadowPathStrs,
            frameId: frameId
          });
        }
      }

      return { candidates: candidates, structCss: structCss, xPath: xp.value };
    }

    function extractElementRecord(el, doc, win, root, frameId, framePath, shadowSteps, offsetX, offsetY) {
      var rect = el.getBoundingClientRect();
      var visible = isElementVisible(el, win, rect);
      if (!INCLUDE_HIDDEN && !visible) return null;

      var catInfo = computeCategory(el, win);
      if (MODE === 'INTERACTIVE_ONLY' && !catInfo.interactive && catInfo.category !== 'FORM') {
        return null;
      }

      var sensitive = isSensitive(el);
      var tag = el.tagName.toLowerCase();
      var elType = (el.getAttribute('type') || '').toLowerCase() || (el.getAttribute('role') || '') || tag;
      var selBundle = generateSelectors(el, doc, root, frameId, shadowSteps);

      nodeCounter++;
      var nodeId = 'uab_' + SESSION_ID.slice(-6) + '_' + nodeCounter;
      registry[nodeId] = el;

      var attrMap = {};
      if (el.attributes) {
        for (var ai = 0; ai < el.attributes.length; ai++) {
          var at = el.attributes[ai];
          var an = (at.name || '').toLowerCase();
          if (an === 'style') continue;
          if (sensitive && (an === 'value' || an === 'data-value')) continue;
          if (SENSITIVE_RE.test(an)) continue;
          attrMap[at.name] = clip(at.value, MAX_ATTR);
        }
      }

      var curVal = null;
      if (!sensitive && ('value' in el) && el.value !== undefined && el.value !== null) {
        curVal = clip(el.value, MAX_VALUE);
      }

      var accName = computeAccessibleName(el, doc);
      var rawCls = typeof el.className === 'string' ? el.className.trim() : '';
      var clsList = rawCls ? rawCls.split(/\s+/) : [];
      var disabled = !!el.disabled || el.getAttribute('aria-disabled') === 'true';
      var readOnly = !!el.readOnly || el.getAttribute('aria-readonly') === 'true';
      var checked = typeof el.checked === 'boolean' ? el.checked : null;
      var selected = typeof el.selected === 'boolean' ? el.selected : null;
      var required = !!el.required || el.getAttribute('aria-required') === 'true';

      var absLeft = Math.round((rect.left + offsetX) * 100) / 100;
      var absTop = Math.round((rect.top + offsetY) * 100) / 100;
      var w = Math.round(rect.width * 100) / 100;
      var h = Math.round(rect.height * 100) / 100;

      if (catInfo.interactive) interactiveCount++;

      return {
        nodeId: nodeId,
        sessionId: SESSION_ID,
        tagName: tag,
        elementType: elType,
        category: catInfo.category,
        isInteractive: catInfo.interactive,
        textContent: clip(el.textContent || '', MAX_TEXT),
        innerText: clip(el.innerText || el.textContent || '', MAX_TEXT),
        accessibleName: clip(accName, MAX_TEXT),
        ariaRole: el.getAttribute('role') || null,
        ariaLabel: el.getAttribute('aria-label') || null,
        placeholder: el.getAttribute('placeholder') || null,
        titleAttribute: el.getAttribute('title') || null,
        elementId: el.id || null,
        className: rawCls || null,
        classNames: clsList,
        nameAttribute: el.getAttribute('name') || null,
        currentValue: curVal,
        href: el.getAttribute('href') || null,
        src: el.getAttribute('src') || null,
        altText: el.getAttribute('alt') || null,
        attributes: attrMap,
        isDisabled: disabled,
        isReadOnly: readOnly,
        isChecked: checked,
        isSelected: selected,
        isRequired: required,
        isVisible: visible,
        isEnabled: !disabled,
        isSensitiveField: sensitive,
        isValueRedacted: sensitive,
        cssSelector: selBundle.structCss,
        xPath: selBundle.xPath,
        selectors: selBundle.candidates,
        bounds: {
          x: absLeft,
          y: absTop,
          left: absLeft,
          top: absTop,
          width: w,
          height: h,
          right: Math.round((absLeft + w) * 100) / 100,
          bottom: Math.round((absTop + h) * 100) / 100,
          coordinateSpace: 'CSS_VIEWPORT'
        },
        frameId: frameId,
        framePath: framePath.slice(),
        shadowSteps: shadowSteps.slice()
      };
    }

    function walkContainer(root, doc, win, frameId, framePath, shadowSteps, offsetX, offsetY, iframeDepth, shadowDepth) {
      if (!root) return;
      var queue = [];
      var initialChildren = root.children || [];
      for (var ic = initialChildren.length - 1; ic >= 0; ic--) {
        queue.push(initialChildren[ic]);
      }

      while (queue.length > 0) {
        var el = queue.pop();
        if (!el || el.nodeType !== 1) continue;
        var tagUpper = (el.tagName || '').toUpperCase();
        if (SKIP_TAGS[tagUpper] === 1) continue;

        totalScannedNodes++;
        if (tagUpper === 'FORM') formsCount++;
        if (tagUpper === 'IMG') imagesCount++;

        if (elements.length >= MAX_ELEMENTS) {
          limitReached = true;
          partialReason = 'Configured element limit (' + MAX_ELEMENTS + ') reached after scanning ' + totalScannedNodes + ' DOM nodes.';
          return;
        }

        var record = extractElementRecord(el, doc, win, root, frameId, framePath, shadowSteps, offsetX, offsetY);
        if (record) {
          elements.push(record);
        }

        if (INCLUDE_SHADOW && el.shadowRoot && shadowDepth < MAX_SHADOW_DEPTH) {
          shadowHostCount++;
          var hostCss = buildStructuralCss(el, root);
          var nextShadow = shadowSteps.concat([{
            hostSelector: hostCss,
            hostTagName: tagUpper.toLowerCase(),
            hostElementId: el.id || null,
            shadowMode: 'open'
          }]);
          walkContainer(el.shadowRoot, doc, win, frameId, framePath, nextShadow, offsetX, offsetY, iframeDepth, shadowDepth + 1);
          if (limitReached) return;
        }

        if (INCLUDE_IFRAMES && tagUpper === 'IFRAME') {
          handleIframe(el, frameId, framePath, offsetX, offsetY, iframeDepth);
          if (limitReached) return;
        }

        var kids = el.children || [];
        for (var k = kids.length - 1; k >= 0; k--) {
          queue.push(kids[k]);
        }
      }
    }

    function handleIframe(iframeEl, parentFrameId, parentFramePath, parentOffsetX, parentOffsetY, iframeDepth) {
      var frameId = parentFrameId + '/iframe_' + (frames.length + 1);
      var fRect = iframeEl.getBoundingClientRect();
      var fBounds = {
        x: Math.round((fRect.left + parentOffsetX) * 100) / 100,
        y: Math.round((fRect.top + parentOffsetY) * 100) / 100,
        left: Math.round((fRect.left + parentOffsetX) * 100) / 100,
        top: Math.round((fRect.top + parentOffsetY) * 100) / 100,
        width: Math.round(fRect.width * 100) / 100,
        height: Math.round(fRect.height * 100) / 100,
        right: Math.round((fRect.left + parentOffsetX + fRect.width) * 100) / 100,
        bottom: Math.round((fRect.top + parentOffsetY + fRect.height) * 100) / 100,
        coordinateSpace: 'CSS_VIEWPORT'
      };
      var fSrc = iframeEl.getAttribute('src') || 'about:blank';
      var fTitle = iframeEl.getAttribute('title') || '';

      if (iframeDepth >= MAX_IFRAME_DEPTH) {
        warnings.push('Skipped iframe "' + clip(fSrc, 80) + '": maximum nesting depth (' + MAX_IFRAME_DEPTH + ') reached.');
        frames.push({
          frameId: frameId,
          parentFrameId: parentFrameId,
          frameUrl: fSrc,
          title: fTitle,
          bounds: fBounds,
          isSameOrigin: true,
          isAccessible: false,
          warning: 'Max iframe nesting depth reached',
          elementCount: 0
        });
        return;
      }

      var childDoc = null;
      var childWin = null;
      var accessErr = null;
      try {
        childDoc = iframeEl.contentDocument || (iframeEl.contentWindow && iframeEl.contentWindow.document) || null;
        childWin = iframeEl.contentWindow || window;
        if (childDoc) {
          // Verify same-origin property read
          var probeHref = childDoc.location ? childDoc.location.href : '';
          if (probeHref) fSrc = probeHref;
          if (childDoc.title) fTitle = childDoc.title;
        }
      } catch (e) {
        accessErr = String(e && e.message || e);
        childDoc = null;
      }

      if (!childDoc || !childDoc.documentElement) {
        crossOriginIframeCount++;
        var msg = 'Cross-origin or restricted iframe "' + clip(fSrc, 80) + '" cannot be inspected due to browser same-origin policy.';
        warnings.push(msg);
        frames.push({
          frameId: frameId,
          parentFrameId: parentFrameId,
          frameUrl: fSrc,
          title: fTitle,
          bounds: fBounds,
          isSameOrigin: false,
          isAccessible: false,
          warning: accessErr || msg,
          elementCount: 0
        });
        return;
      }

      accessibleIframeCount++;
      var beforeCount = elements.length;
      var nextPath = parentFramePath.concat([frameId]);
      var nextOffsetX = parentOffsetX + fRect.left;
      var nextOffsetY = parentOffsetY + fRect.top;

      walkContainer(childDoc.documentElement, childDoc, childWin, frameId, nextPath, [], nextOffsetX, nextOffsetY, iframeDepth + 1, 0);

      frames.push({
        frameId: frameId,
        parentFrameId: parentFrameId,
        frameUrl: fSrc,
        title: fTitle,
        bounds: fBounds,
        isSameOrigin: true,
        isAccessible: true,
        warning: null,
        elementCount: elements.length - beforeCount
      });
    }

    function resolveSingleElement() {
      var target = null;
      var targetDoc = document;
      var targetWin = window;
      var targetRoot = document;
      var frameId = QUERY_FRAME || 'main';
      var framePath = ['main'];
      var shadowSteps = [];
      var offsetX = 0;
      var offsetY = 0;

      if (QUERY_TYPE === 'NODE_ID') {
        target = registry[QUERY_VALUE] || null;
        if (target && target.ownerDocument) {
          targetDoc = target.ownerDocument;
          targetWin = targetDoc.defaultView || window;
          targetRoot = target.getRootNode ? target.getRootNode() : targetDoc;
        }
      } else if (QUERY_TYPE === 'RELATIVE') {
        var baseNode = registry[QUERY_VALUE] || null;
        var relParts = String(QUERY_FRAME || '').split(':');
        var relDir = relParts[0] || 'PARENT';
        var relIdx = parseInt(relParts[1] || '0', 10) || 0;
        if (baseNode) {
          if (relDir === 'PARENT') {
            target = baseNode.parentElement;
            if (!target && baseNode.getRootNode) {
              var rn = baseNode.getRootNode();
              if (rn && rn.host && rn.host.nodeType === 1) target = rn.host;
            }
          } else if (relDir === 'CHILD') {
            var kids = baseNode.children || [];
            if (relIdx >= 0 && relIdx < kids.length) {
              target = kids[relIdx];
            }
          }
          if (target && target.ownerDocument) {
            targetDoc = target.ownerDocument;
            targetWin = targetDoc.defaultView || window;
            targetRoot = target.getRootNode ? target.getRootNode() : targetDoc;
          }
        }
      } else if (QUERY_TYPE === 'POINT') {
        var coords = String(QUERY_VALUE || '0.5,0.5').split(',');
        var normX = Math.max(0, Math.min(1, parseFloat(coords[0]) || 0));
        var normY = Math.max(0, Math.min(1, parseFloat(coords[1]) || 0));
        var cssX = normX * (window.innerWidth || 1);
        var cssY = normY * (window.innerHeight || 1);

        var hitDoc = document;
        var hitWin = window;
        var hitRoot = document;
        var hitX = cssX;
        var hitY = cssY;
        var hit = (typeof hitDoc.elementFromPoint === 'function') ? hitDoc.elementFromPoint(hitX, hitY) : null;
        var depthGuard = 0;

        while (hit && depthGuard < 10) {
          depthGuard++;
          if (hit.shadowRoot && typeof hit.shadowRoot.elementFromPoint === 'function') {
            var innerHit = hit.shadowRoot.elementFromPoint(hitX, hitY);
            if (innerHit && innerHit !== hit) {
              shadowSteps.push({
                hostSelector: buildStructuralCss(hit, hitRoot),
                hostTagName: (hit.tagName || 'custom-element').toLowerCase(),
                hostElementId: hit.id || null,
                shadowMode: 'open'
              });
              hitRoot = hit.shadowRoot;
              hit = innerHit;
              continue;
            }
          }
          var crossOriginIframeHint = null;
          if ((hit.tagName || '').toUpperCase() === 'IFRAME') {
            var iframeRect = hit.getBoundingClientRect();
            var relX = hitX - iframeRect.left;
            var relY = hitY - iframeRect.top;
            try {
              var iDoc = hit.contentDocument || (hit.contentWindow && hit.contentWindow.document);
              if (iDoc && typeof iDoc.elementFromPoint === 'function') {
                var frameHit = iDoc.elementFromPoint(relX, relY);
                if (frameHit) {
                  var allIframes = hitDoc.querySelectorAll('iframe');
                  var iframeOrd = 1;
                  for (var fi = 0; fi < allIframes.length; fi++) {
                    if (allIframes[fi] === hit) { iframeOrd = fi + 1; break; }
                  }
                  frameId = frameId + '/iframe_' + iframeOrd;
                  framePath.push(frameId);
                  offsetX += iframeRect.left;
                  offsetY += iframeRect.top;
                  hitDoc = iDoc;
                  hitWin = hit.contentWindow || hitWin;
                  hitRoot = iDoc;
                  hitX = relX;
                  hitY = relY;
                  hit = frameHit;
                  continue;
                }
              } else {
                crossOriginIframeHint = {
                  src: (hit.getAttribute && hit.getAttribute('src')) || '',
                  relX: relX,
                  relY: relY,
                  offsetX: offsetX + iframeRect.left,
                  offsetY: offsetY + iframeRect.top
                };
              }
            } catch (e) {
              crossOriginIframeHint = {
                src: (hit.getAttribute && hit.getAttribute('src')) || '',
                relX: relX,
                relY: relY,
                offsetX: offsetX + iframeRect.left,
                offsetY: offsetY + iframeRect.top
              };
              warnings.push('Tapped cross-origin iframe cannot be inspected inside due to same-origin policy.');
            }
          }
          break;
        }
        target = hit;
        targetDoc = hitDoc;
        targetWin = hitWin;
        targetRoot = hitRoot;
      } else {
        if (QUERY_SHADOW && QUERY_SHADOW.length > 0 && QUERY_TYPE === 'CSS') {
          var curRoot = document;
          for (var s = 0; s < QUERY_SHADOW.length; s++) {
            var host = curRoot.querySelector(QUERY_SHADOW[s]);
            if (!host || !host.shadowRoot) {
              curRoot = null;
              break;
            }
            shadowSteps.push({
              hostSelector: QUERY_SHADOW[s],
              hostTagName: host.tagName.toLowerCase(),
              hostElementId: host.id || null,
              shadowMode: 'open'
            });
            curRoot = host.shadowRoot;
          }
          if (curRoot) {
            targetRoot = curRoot;
            target = curRoot.querySelector(QUERY_VALUE);
          }
        } else if (QUERY_TYPE === 'CSS') {
          target = document.querySelector(QUERY_VALUE);
        } else if (QUERY_TYPE === 'XPATH') {
          var snap = document.evaluate(QUERY_VALUE, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null);
          target = snap ? snap.singleNodeValue : null;
        }
      }

      if (!target || target.nodeType !== 1) {
        return { found: false, message: 'No matching DOM element found for query.' };
      }

      var prevIncludeHidden = INCLUDE_HIDDEN;
      INCLUDE_HIDDEN = true;
      var rec = extractElementRecord(target, targetDoc, targetWin, targetRoot, frameId, framePath, shadowSteps, offsetX, offsetY);
      if (rec && crossOriginIframeHint) {
        rec.attributes = rec.attributes || {};
        rec.attributes['uab_xframe_src'] = String(crossOriginIframeHint.src || '').slice(0, 400);
        rec.attributes['uab_xframe_rel_x'] = String(Math.round(crossOriginIframeHint.relX * 10) / 10);
        rec.attributes['uab_xframe_rel_y'] = String(Math.round(crossOriginIframeHint.relY * 10) / 10);
        rec.attributes['uab_xframe_offset_x'] = String(Math.round(crossOriginIframeHint.offsetX * 10) / 10);
        rec.attributes['uab_xframe_offset_y'] = String(Math.round(crossOriginIframeHint.offsetY * 10) / 10);
      }
      INCLUDE_HIDDEN = prevIncludeHidden;
      if (rec) elements.push(rec);
      totalScannedNodes = 1;
      return { found: !!rec };
    }

    var mainRoot = document.body || document.documentElement;
    frames.push({
      frameId: 'main',
      parentFrameId: null,
      frameUrl: location.href || '',
      title: document.title || '',
      bounds: {
        x: 0, y: 0, left: 0, top: 0,
        width: window.innerWidth || 0,
        height: window.innerHeight || 0,
        right: window.innerWidth || 0,
        bottom: window.innerHeight || 0,
        coordinateSpace: 'CSS_VIEWPORT'
      },
      isSameOrigin: true,
      isAccessible: true,
      warning: null,
      elementCount: 0
    });

    if (MODE === 'SINGLE_ELEMENT') {
      var res = resolveSingleElement();
      if (!res.found) {
        warnings.push(res.message || 'Element not found');
      }
    } else if (mainRoot) {
      walkContainer(document.documentElement || mainRoot, document, window, 'main', ['main'], [], 0, 0, 0, 0);
      frames[0].elementCount = elements.length;
    }

    if (shadowHostCount > 0) {
      warnings.push('Inspected ' + shadowHostCount + ' open Shadow DOM host(s). Note: closed Shadow DOM roots remain inaccessible by browser standard.');
    }

    var docEl = document.documentElement || {};
    var docBody = document.body || {};
    var docW = Math.max(docEl.scrollWidth || 0, docBody.scrollWidth || 0, window.innerWidth || 0);
    var docH = Math.max(docEl.scrollHeight || 0, docBody.scrollHeight || 0, window.innerHeight || 0);
    var formTotal = document.forms ? document.forms.length : formsCount;
    var imgTotal = document.images ? document.images.length : imagesCount;
    var scrollX = Math.round((window.scrollX || window.pageXOffset || 0) * 100) / 100;
    var scrollY = Math.round((window.scrollY || window.pageYOffset || 0) * 100) / 100;

    return JSON.stringify({
      requestId: REQUEST_ID,
      sessionId: SESSION_ID,
      mode: MODE,
      pageState: {
        url: location.href || '',
        title: document.title || '',
        readyState: document.readyState || 'unknown',
        documentWidth: docW,
        documentHeight: docH,
        viewportWidth: window.innerWidth || 0,
        viewportHeight: window.innerHeight || 0,
        scrollX: scrollX,
        scrollY: scrollY,
        devicePixelRatio: window.devicePixelRatio || 1,
        contentFingerprint: (location.href || '') + '|' + (document.title || '') + '|' + formTotal + '|' + imgTotal + '|' + totalScannedNodes + '|' + Math.round(scrollX) + 'x' + Math.round(scrollY)
      },
      stats: {
        totalScannedNodes: totalScannedNodes,
        returnedElementCount: elements.length,
        interactiveElementCount: interactiveCount,
        formsCount: Math.max(formsCount, formTotal),
        imagesCount: Math.max(imagesCount, imgTotal),
        iframeCount: frames.length - 1,
        accessibleIframeCount: accessibleIframeCount,
        crossOriginIframeCount: crossOriginIframeCount,
        shadowDomHostCount: shadowHostCount,
        isPartial: limitReached,
        partialReason: partialReason
      },
      elements: elements,
      frames: frames,
      warnings: warnings
    });
  } catch (err) {
    return JSON.stringify({ error: String(err && err.message || err) });
  }
})();
""".trimIndent()
  }

  fun buildHighlightScript(
    sessionId: String,
    nodeId: String?,
    selector: ElementSelector?,
  ): String {
    val sessJs = quoteJsString(sessionId)
    val nodeIdJs = quoteJsString(nodeId ?: "")
    val selTypeJs = quoteJsString(selector?.type?.name ?: "")
    val selValJs = quoteJsString(selector?.value ?: "")
    val shadowArrJs = (selector?.shadowPath ?: emptyList())
      .joinToString(prefix = "[", separator = ",", postfix = "]") { quoteJsString(it) }

    return """
(function() {
  try {
    var clearList = window.__uabHighlightedItems || [];
    for (var i = 0; i < clearList.length; i++) {
      var item = clearList[i];
      if (item && item.el && item.el.style) {
        item.el.style.outline = item.outline;
        item.el.style.outlineOffset = item.outlineOffset;
        item.el.style.boxShadow = item.boxShadow;
        item.el.style.backgroundColor = item.backgroundColor;
      }
    }
    window.__uabHighlightedItems = [];

    var target = null;
    var NODE_ID = $nodeIdJs;
    var SESSION_ID = $sessJs;
    var SEL_TYPE = $selTypeJs;
    var SEL_VAL = $selValJs;
    var SHADOW = $shadowArrJs;

    if (NODE_ID && window.__uabInspectRegistry && window.__uabInspectRegistry[SESSION_ID]) {
      target = window.__uabInspectRegistry[SESSION_ID][NODE_ID] || null;
    }
    if (!target && SEL_VAL) {
      if (SHADOW.length > 0 && SEL_TYPE !== 'XPATH') {
        var root = document;
        for (var s = 0; s < SHADOW.length; s++) {
          var host = root.querySelector(SHADOW[s]);
          if (!host || !host.shadowRoot) { root = null; break; }
          root = host.shadowRoot;
        }
        if (root) {
          var localSel = SEL_TYPE === 'SHADOW_PIERCING' ? SEL_VAL.split(' >>> ').pop() : SEL_VAL;
          target = root.querySelector(localSel);
        }
      } else if (SEL_TYPE === 'XPATH') {
        var xres = document.evaluate(SEL_VAL, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null);
        target = xres ? xres.singleNodeValue : null;
      } else if (SEL_TYPE !== 'SEMANTIC' && SEL_TYPE !== 'ACCESSIBLE_NAME') {
        target = document.querySelector(SEL_VAL);
      }
    }

    if (!target || !target.style) {
      return JSON.stringify({ highlighted: false, reason: 'Target element is no longer attached in DOM.' });
    }

    window.__uabHighlightedItems.push({
      el: target,
      outline: target.style.outline || '',
      outlineOffset: target.style.outlineOffset || '',
      boxShadow: target.style.boxShadow || '',
      backgroundColor: target.style.backgroundColor || ''
    });

    target.style.outline = '3px solid #00B4D8';
    target.style.outlineOffset = '2px';
    target.style.boxShadow = '0 0 0 4px rgba(0, 180, 216, 0.22)';
    target.style.backgroundColor = 'rgba(0, 180, 216, 0.10)';
    if (typeof target.scrollIntoView === 'function') {
      try { target.scrollIntoView({ behavior: 'smooth', block: 'nearest', inline: 'nearest' }); } catch (e) {}
    }
    return JSON.stringify({ highlighted: true });
  } catch (err) {
    return JSON.stringify({ highlighted: false, reason: String(err && err.message || err) });
  }
})();
""".trimIndent()
  }

  fun buildClearHighlightScript(): String = """
(function() {
  try {
    var clearList = window.__uabHighlightedItems || [];
    var restored = 0;
    for (var i = 0; i < clearList.length; i++) {
      var item = clearList[i];
      if (item && item.el && item.el.style) {
        item.el.style.outline = item.outline;
        item.el.style.outlineOffset = item.outlineOffset;
        item.el.style.boxShadow = item.boxShadow;
        item.el.style.backgroundColor = item.backgroundColor;
        restored++;
      }
    }
    window.__uabHighlightedItems = [];
    return JSON.stringify({ cleared: true, restoredCount: restored });
  } catch (err) {
    return JSON.stringify({ cleared: false, reason: String(err && err.message || err) });
  }
})();
""".trimIndent()

  /**
   * Installs an idempotent form dirty-state monitor using event delegation and MutationObserver.
   * Tracks only baseline-change booleans per control (never transmits passwords or field values).
   */
  fun buildInstallFormMonitorScript(): String = """
(function() {
  try {
    if (window.__uabFormMonitor) {
      return JSON.stringify({ installed: true, alreadyActive: true });
    }
    var baselines = new WeakMap();

    function getSignature(el) {
      if (!el || el.nodeType !== 1) return '';
      var tag = (el.tagName || '').toLowerCase();
      var type = (el.getAttribute('type') || '').toLowerCase();
      if (tag === 'input' && (type === 'checkbox' || type === 'radio')) {
        return el.checked ? '1' : '0';
      }
      if (tag === 'select') {
        var opts = el.options || [];
        var sel = [];
        for (var i = 0; i < opts.length; i++) {
          if (opts[i].selected) sel.push(i);
        }
        return sel.join(',');
      }
      if (tag === 'input' && type === 'password') {
        // Track only length/hash-free baseline comparison without storing secret text
        return 'pw:' + (el.value ? el.value.length : 0);
      }
      if (tag === 'input' || tag === 'textarea') {
        return String(el.value || '');
      }
      if (el.getAttribute && el.getAttribute('contenteditable') === 'true') {
        return String(el.textContent || '');
      }
      return '';
    }

    function getDefaultSignature(el) {
      var tag = (el.tagName || '').toLowerCase();
      var type = (el.getAttribute('type') || '').toLowerCase();
      if (tag === 'input' && (type === 'checkbox' || type === 'radio')) {
        return el.defaultChecked ? '1' : '0';
      }
      if (tag === 'select') {
        var opts = el.options || [];
        var sel = [];
        for (var i = 0; i < opts.length; i++) {
          if (opts[i].defaultSelected) sel.push(i);
        }
        return sel.join(',');
      }
      if (tag === 'input' && type === 'password') {
        return 'pw:' + (el.defaultValue ? el.defaultValue.length : 0);
      }
      if (tag === 'input' || tag === 'textarea') {
        return String(el.defaultValue || '');
      }
      return getSignature(el);
    }

    function registerControls(root) {
      if (!root || !root.querySelectorAll) return;
      var controls = root.querySelectorAll('input, textarea, select, [contenteditable="true"]');
      for (var i = 0; i < controls.length; i++) {
        var el = controls[i];
        if (!baselines.has(el)) {
          baselines.set(el, getDefaultSignature(el));
        }
        if (el.shadowRoot) registerControls(el.shadowRoot);
      }
    }

    function computeState() {
      var dirtyCount = 0;
      var seenDocs = [document];
      var iframes = document.querySelectorAll('iframe');
      for (var f = 0; f < iframes.length; f++) {
        try {
          if (iframes[f].contentDocument) seenDocs.push(iframes[f].contentDocument);
        } catch (e) {}
      }
      var formsTotal = 0;
      for (var d = 0; d < seenDocs.length; d++) {
        var doc = seenDocs[d];
        if (!doc) continue;
        formsTotal += doc.forms ? doc.forms.length : 0;
        var controls = doc.querySelectorAll('input, textarea, select, [contenteditable="true"]');
        for (var i = 0; i < controls.length; i++) {
          var el = controls[i];
          var tag = (el.tagName || '').toLowerCase();
          var type = (el.getAttribute('type') || '').toLowerCase();
          if (tag === 'input' && (type === 'hidden' || type === 'submit' || type === 'button' || type === 'reset')) {
            continue;
          }
          if (!baselines.has(el)) {
            baselines.set(el, getDefaultSignature(el));
          }
          var base = baselines.get(el);
          var cur = getSignature(el);
          if (cur !== base) {
            dirtyCount++;
          }
        }
      }
      return {
        dirty: dirtyCount > 0,
        dirtyControlCount: dirtyCount,
        formsCount: formsTotal
      };
    }

    function onEvent(evt) {
      var t = evt && evt.target;
      if (!t || t.nodeType !== 1) return;
      var tag = (t.tagName || '').toLowerCase();
      if (tag === 'form' && (evt.type === 'submit' || evt.type === 'reset')) {
        var fControls = t.querySelectorAll('input, textarea, select');
        for (var i = 0; i < fControls.length; i++) {
          baselines.set(fControls[i], evt.type === 'reset' ? getDefaultSignature(fControls[i]) : getSignature(fControls[i]));
        }
      } else if (!baselines.has(t)) {
        baselines.set(t, getDefaultSignature(t));
      }
    }

    registerControls(document);
    document.addEventListener('input', onEvent, true);
    document.addEventListener('change', onEvent, true);
    document.addEventListener('submit', onEvent, true);
    document.addEventListener('reset', onEvent, true);

    if (typeof MutationObserver !== 'undefined' && document.documentElement) {
      var observer = new MutationObserver(function(mutations) {
        for (var m = 0; m < mutations.length; m++) {
          var added = mutations[m].addedNodes || [];
          for (var n = 0; n < added.length; n++) {
            if (added[n] && added[n].nodeType === 1) {
              registerControls(added[n]);
            }
          }
        }
      });
      observer.observe(document.documentElement, { childList: true, subtree: true });
    }

    window.__uabFormMonitor = {
      computeState: computeState
    };
    return JSON.stringify({ installed: true, alreadyActive: false });
  } catch (err) {
    return JSON.stringify({ installed: false, error: String(err && err.message || err) });
  }
})();
""".trimIndent()

  fun buildReadFormDirtyStateScript(): String = """
(function() {
  try {
    if (!window.__uabFormMonitor || typeof window.__uabFormMonitor.computeState !== 'function') {
      return JSON.stringify({ dirty: false, dirtyControlCount: 0, formsCount: document.forms ? document.forms.length : 0 });
    }
    return JSON.stringify(window.__uabFormMonitor.computeState());
  } catch (err) {
    return JSON.stringify({ dirty: false, dirtyControlCount: 0, formsCount: 0, error: String(err && err.message || err) });
  }
})();
""".trimIndent()
}
