package com.uab.recorder

import com.uab.inspector.DomScriptProvider

/**
 * Provides safe, idempotent page-side JavaScript interaction capture scripts evaluated strictly
 * via WebView.evaluateJavascript (no @JavascriptInterface native bridge is ever exposed).
 *
 * Events are sanitized inside the page (sensitive values stripped before buffering), queued in a
 * bounded session-scoped array, and drained cleanly by InteractionCaptureBridge.
 * Listeners NEVER call preventDefault() or stopPropagation() during recording, preserving normal
 * website functionality.
 */
object RecorderScriptProvider {

  fun buildInstallCaptureScript(
    sessionId: String,
    maxBufferSize: Int = 200,
    maxTextLength: Int = 180,
  ): String {
    val sessJs = DomScriptProvider.quoteJsString(sessionId)
    val safeMaxBuf = maxBufferSize.coerceIn(20, 500)
    val safeMaxText = maxTextLength.coerceIn(40, 400)

    return """
(function() {
  try {
    var SESSION_ID = $sessJs;
    var MAX_BUF = $safeMaxBuf;
    var MAX_TEXT = $safeMaxText;

    if (window.__uabRecorder && typeof window.__uabRecorder.uninstall === 'function') {
      if (window.__uabRecorder.sessionId === SESSION_ID) {
        window.__uabRecorder.paused = false;
        return JSON.stringify({ installed: true, alreadyActive: true, sessionId: SESSION_ID });
      }
      window.__uabRecorder.uninstall();
    }

    var SENSITIVE_RE = /(password|passwd|pwd|passcode|passphrase|pin|secret|token|jwt|bearer|auth|cookie|sessionid|csrf|cvv|cvc|csc|cc-number|cc-csc|cc-exp|cardnumber|card-number|card_number|creditcard|credit-card|debit|iban|swift|bic|routing|sortcode|sort-code|account-number|account_number|bankaccount|bank-account|bank_account|otp|one-time|onetime|totp|mfa|2fa|verification[-_ ]?code|auth[-_ ]?code|security[-_ ]?code|ssn|apikey|api_key|api-key|private[-_ ]?key|secret[-_ ]?key|seed[-_ ]?phrase|recovery[-_ ]?phrase|mnemonic|backup[-_ ]?phrase)/i;
    var SENSITIVE_VAL_RE = /(-----BEGIN\s+[A-Z0-9 ]*PRIVATE KEY-----|eyJ[A-Za-z0-9_-]{8,}\.eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}|Bearer\s+[A-Za-z0-9._~+/-]{12,}|(sk|pk|rk)_(live|test)_[A-Za-z0-9]{12,}|gh[pousr]_[A-Za-z0-9]{20,}|AIza[0-9A-Za-z_-]{30,}|xox[baprs]-[A-Za-z0-9-]{16,})/;
    var DYN_CLASS_RE = /^(css-[a-z0-9]+|sc-[a-zA-Z0-9]+|jss\d+|emotion-[a-z0-9]+|chakra-[a-z0-9-]+|svelte-[a-z0-9]+|ng-tns-c\d+-\d+|_ngcontent-[a-z0-9-]+|_nghost-[a-z0-9-]+|r-[a-z0-9]{5,}|x[a-z0-9]{6,}|_[a-zA-Z0-9]{5,}|[a-z]{1,3}_[a-f0-9]{4,}|makeStyles-[a-zA-Z0-9-]+)$/;
    var DYN_ID_RE = /^(:r[0-9a-z]+:|react-select-\d+.*|react-aria\d+.*|headlessui-[a-z-]+-\d+.*|radix-:?[a-z0-9]+:?|ember\d+|mui-[0-9]+|comp-[a-z0-9]{6,}|[a-z_-]*\d{4,}[a-z0-9_-]*|[a-f0-9]{8}-[a-f0-9]{4}-.*|[a-f0-9]{12,})$/i;
    function isDynamicId(id) {
      if (!id) return true;
      var s = String(id).trim();
      return !s || s.length > 48 || DYN_ID_RE.test(s);
    }
    function isDynamicClass(c) {
      if (!c || c.length > 40 || DYN_CLASS_RE.test(c)) return true;
      var dblIdx = c.indexOf('__');
      if (dblIdx > 0 && dblIdx + 2 < c.length) {
        var suffix = c.slice(dblIdx + 2);
        if (suffix.length >= 4 && (/\d/.test(suffix) || (/[A-Z]/.test(suffix) && /[a-z]/.test(suffix)))) return true;
      }
      if (c.indexOf('-') < 0 && c.indexOf('_') < 0 && c.length >= 5 && c.length <= 14) {
        if (/[A-Z]/.test(c) && /[a-z]/.test(c) && /\d/.test(c)) return true;
      }
      return false;
    }
    function stableHrefPath(el) {
      try {
        var raw = el.getAttribute('href');
        if (!raw || raw.indexOf('javascript:') === 0 || raw === '#') return '';
        var u = new URL(raw, location.href);
        if (u.protocol !== 'http:' && u.protocol !== 'https:') return '';
        return (u.pathname || '/').slice(0, 120);
      } catch (e) { return ''; }
    }
    function findLandmark(el) {
      var cur = el ? el.parentElement : null;
      var guard = 0;
      while (cur && cur.nodeType === 1 && guard < 12) {
        var t = (cur.tagName || '').toLowerCase();
        var r = (cur.getAttribute('role') || '').toLowerCase();
        if (r === 'search' || r === 'navigation' || r === 'main' || r === 'dialog' || r === 'banner' || r === 'complementary' || r === 'contentinfo' || r === 'form') return r;
        if (t === 'header' || t === 'nav' || t === 'main' || t === 'form' || t === 'footer' || t === 'aside' || t === 'dialog') return t;
        cur = cur.parentElement;
        guard++;
      }
      return '';
    }
    function findNearestHeading(el) {
      var cur = el ? el.parentElement : null;
      var guard = 0;
      while (cur && cur.nodeType === 1 && guard < 6) {
        var h = cur.querySelector ? cur.querySelector('h1, h2, h3, h4, [role="heading"]') : null;
        if (h && h !== el) {
          var txt = clip(h.innerText || h.textContent || '', 60);
          if (txt && !isSensitiveValue(txt)) return txt;
        }
        cur = cur.parentElement;
        guard++;
      }
      return '';
    }
    var CUSTOM_BTN_TAG_RE = /(button|btn|fab|chip|toggle|switch|tab|input|select|field|checkbox|radio|link|menu-item|action)/i;
    function getParentAcrossShadow(el) {
      if (!el) return null;
      if (el.parentElement) return el.parentElement;
      try {
        var r = el.getRootNode && el.getRootNode();
        if (r && r.host) return r.host;
      } catch (e) {}
      return null;
    }
    function promoteInteractiveAncestor(el) {
      if (!el || el.nodeType !== 1) return el;
      var cur = el;
      var bestCursorEl = null;
      var depth = 0;
      while (cur && cur.nodeType === 1 && depth < 10) {
        var t = (cur.tagName || '').toLowerCase();
        if (t === 'body' || t === 'html') break;
        var r = (cur.getAttribute && cur.getAttribute('role') || '').toLowerCase();
        if (t === 'input') {
          var inType = (cur.getAttribute && cur.getAttribute('type') || '').toLowerCase();
          if (inType !== 'checkbox' && inType !== 'radio' && inType !== 'hidden') {
            var inRect = cur.getBoundingClientRect ? cur.getBoundingClientRect() : null;
            var inStyle = null;
            try { inStyle = window.getComputedStyle(cur); } catch (e) {}
            var inClip = inStyle ? (inStyle.clip || '').replace(/\s+/g, '') : '';
            var inHidden = !inRect || inRect.width <= 2 || inRect.height <= 2 ||
              (inStyle && (inStyle.display === 'none' || inStyle.visibility === 'hidden' || parseFloat(inStyle.opacity || '1') <= 0.01)) ||
              inClip === 'rect(0px,0px,0px,0px)' || inClip === 'rect(0,0,0,0)';
            if (inHidden) {
              var lbl = (cur.labels && cur.labels.length > 0 ? cur.labels[0] : null) ||
                (cur.closest ? cur.closest('label') : null);
              if (lbl) {
                var lblRect = lbl.getBoundingClientRect ? lbl.getBoundingClientRect() : null;
                var lblStyle = null;
                try { lblStyle = window.getComputedStyle(lbl); } catch (e) {}
                var lblVisible = lblRect && lblRect.width > 0 && lblRect.height > 0 &&
                  (!lblStyle || (lblStyle.display !== 'none' && lblStyle.visibility !== 'hidden' && parseFloat(lblStyle.opacity || '1') > 0.01));
                if (lblVisible) return lbl;
              }
            }
          }
          return cur;
        }
        if (
          t === 'button' || t === 'a' || t === 'textarea' || t === 'select' || t === 'summary' ||
          r === 'button' || r === 'link' || r === 'tab' || r === 'menuitem' || r === 'menuitemcheckbox' || r === 'menuitemradio' ||
          r === 'option' || r === 'combobox' || r === 'checkbox' || r === 'radio' || r === 'switch' ||
          r === 'treeitem' || r === 'gridcell' ||
          cur.isContentEditable ||
          (t.indexOf('-') > 0 && CUSTOM_BTN_TAG_RE.test(t))
        ) {
          return cur;
        }
        if (t === 'label') {
          var ctrl = cur.control || null;
          if (ctrl) {
            var cType = (ctrl.getAttribute && ctrl.getAttribute('type') || '').toLowerCase();
            if (cType === 'checkbox' || cType === 'radio') return ctrl;
            var cRect = ctrl.getBoundingClientRect ? ctrl.getBoundingClientRect() : null;
            var cStyle = null;
            try { cStyle = window.getComputedStyle(ctrl); } catch (e) {}
            var cClip = cStyle ? (cStyle.clip || '').replace(/\s+/g, '') : '';
            var cHidden = !cRect || cRect.width <= 2 || cRect.height <= 2 ||
              (cStyle && (cStyle.display === 'none' || cStyle.visibility === 'hidden' || parseFloat(cStyle.opacity || '1') <= 0.01)) ||
              cClip === 'rect(0px,0px,0px,0px)' || cClip === 'rect(0,0,0,0)';
            if (cHidden || cType === 'file') return cur;
            return ctrl;
          }
          return cur;
        }
        if (cur.hasAttribute && (cur.hasAttribute('onclick') || cur.hasAttribute('jsaction') || cur.hasAttribute('data-action'))) {
          return cur;
        }
        var tabIdx = cur.getAttribute && cur.getAttribute('tabindex');
        if (tabIdx !== null && tabIdx !== '' && parseInt(tabIdx, 10) >= 0) {
          return cur;
        }
        if (!bestCursorEl) {
          try {
            var st = window.getComputedStyle(cur);
            if (st && st.cursor === 'pointer') {
              var rect = cur.getBoundingClientRect();
              var vpArea = Math.max(1, (window.innerWidth || 1) * (window.innerHeight || 1));
              if (rect.width > 4 && rect.height > 4 && (rect.width * rect.height) < vpArea * 0.72) {
                bestCursorEl = cur;
              }
            }
          } catch (e) {}
        }
        cur = getParentAcrossShadow(cur);
        depth++;
      }
      return bestCursorEl || el;
    }
    var buffer = [];
    var seq = 0;
    var attachedDocs = [];
    var lastScrollX = window.scrollX || window.pageXOffset || 0;
    var lastScrollY = window.scrollY || window.pageYOffset || 0;
    var lastScrollTs = 0;

    function clip(s, len) {
      if (s === null || s === undefined) return '';
      var t = String(s).replace(/\s+/g, ' ').trim();
      return t.length > len ? t.substring(0, len) + '...' : t;
    }

    function cssEsc(v) {
      if (typeof CSS !== 'undefined' && typeof CSS.escape === 'function') return CSS.escape(v);
      return String(v).replace(/([^a-zA-Z0-9_-])/g, '\\$1');
    }

    function attrEsc(v) {
      return String(v).replace(/\\/g, '\\\\').replace(/"/g, '\\"');
    }

    function labelTextFor(el, doc) {
      try {
        var d = doc || (el && el.ownerDocument) || document;
        var out = [];
        if (el.labels && el.labels.length) {
          for (var i = 0; i < el.labels.length; i++) {
            out.push(el.labels[i].innerText || el.labels[i].textContent || '');
          }
        }
        var lb = el.getAttribute('aria-labelledby');
        if (lb) {
          var ids = lb.split(/\s+/);
          for (var j = 0; j < ids.length; j++) {
            var n = d.getElementById(ids[j]);
            if (n) out.push(n.innerText || n.textContent || '');
          }
        }
        if (el.id) {
          var explicit = d.querySelector('label[for="' + attrEsc(el.id) + '"]');
          if (explicit) out.push(explicit.innerText || explicit.textContent || '');
        }
        return clip(out.join(' '), 140);
      } catch (e) {
        return '';
      }
    }

    function isSensitive(el, doc) {
      if (!el || el.nodeType !== 1) return false;
      var tag = (el.tagName || '').toLowerCase();
      var type = (el.getAttribute('type') || el.type || '').toLowerCase();
      if (tag === 'input' && type === 'password') return true;
      var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
      if (
        ac.indexOf('password') >= 0 ||
        ac.indexOf('cc-number') >= 0 ||
        ac.indexOf('cc-csc') >= 0 ||
        ac.indexOf('cc-exp') >= 0 ||
        ac.indexOf('one-time-code') >= 0 ||
        ac.indexOf('webauthn') >= 0
      ) return true;
      var dataMeta = '';
      if (el.attributes) {
        for (var i = 0; i < el.attributes.length; i++) {
          var an = (el.attributes[i].name || '').toLowerCase();
          if (an.indexOf('data-') === 0) {
            dataMeta += ' ' + an + ' ' + (el.attributes[i].value || '');
          }
        }
      }
      var combined = (el.id || '') + ' ' + (el.getAttribute('name') || '') + ' ' +
        (el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('placeholder') || '') + ' ' +
        labelTextFor(el, doc) + ' ' + dataMeta;
      return SENSITIVE_RE.test(combined);
    }

    function isSensitiveValue(rawVal) {
      if (rawVal === null || rawVal === undefined) return false;
      var s = String(rawVal).trim();
      if (!s) return false;
      if (SENSITIVE_VAL_RE.test(s)) return true;
      var digits = s.replace(/[\s-]/g, '');
      if (/^\d{13,19}$/.test(digits)) {
        var sum = 0, dbl = false;
        for (var i = digits.length - 1; i >= 0; i--) {
          var d = digits.charCodeAt(i) - 48;
          if (dbl) { d *= 2; if (d > 9) d -= 9; }
          sum += d;
          dbl = !dbl;
        }
        if (sum % 10 === 0) return true;
      }
      var words = s.split(/\s+/);
      if ((words.length === 12 || words.length === 15 || words.length === 18 || words.length === 24)) {
        var allLowerAlpha = true;
        for (var w = 0; w < words.length; w++) {
          if (!/^[a-z]{3,10}$/.test(words[w])) { allLowerAlpha = false; break; }
        }
        if (allLowerAlpha) return true;
      }
      return false;
    }

    function isUabOverlayNode(el) {
      var cur = el;
      var guard = 0;
      while (cur && cur.nodeType === 1 && guard < 12) {
        if (cur.getAttribute && cur.getAttribute('data-uab-overlay') === 'true') return true;
        cur = cur.parentElement;
        guard++;
      }
      return false;
    }

    function computeCategory(el) {
      var tag = (el.tagName || '').toLowerCase();
      var role = (el.getAttribute('role') || '').toLowerCase();
      var type = (el.getAttribute('type') || '').toLowerCase();
      if (tag === 'button' || role === 'button' || (tag === 'input' && (type === 'button' || type === 'submit' || type === 'reset'))) return 'BUTTON';
      if ((tag === 'a' && el.hasAttribute('href')) || role === 'link') return 'LINK';
      if (tag === 'input') {
        if (type === 'password') return 'PASSWORD_INPUT';
        if (type === 'email') return 'EMAIL_INPUT';
        if (type === 'number' || type === 'range') return 'NUMBER_INPUT';
        if (type === 'search') return 'SEARCH_INPUT';
        if (type === 'checkbox') return 'CHECKBOX';
        if (type === 'radio') return 'RADIO_BUTTON';
        return 'TEXT_INPUT';
      }
      if (tag === 'textarea') return 'TEXTAREA';
      if (tag === 'select') return 'SELECT_DROPDOWN';
      if (tag === 'form') return 'FORM';
      if (tag === 'img') return 'IMAGE';
      if (role) return 'ARIA_INTERACTIVE';
      return 'OTHER';
    }

    function computeAccessibleName(el, doc) {
      var aria = el.getAttribute('aria-label');
      if (aria && aria.trim()) return aria.trim();
      if (el.id && doc) {
        try {
          var lbl = doc.querySelector('label[for="' + attrEsc(el.id) + '"]');
          if (lbl && lbl.textContent && lbl.textContent.trim()) return lbl.textContent.trim();
        } catch (e) {}
      }
      var ph = el.getAttribute('placeholder');
      if (ph && ph.trim()) return ph.trim();
      var ttl = el.getAttribute('title');
      if (ttl && ttl.trim()) return ttl.trim();
      return clip(el.innerText || el.textContent || '', 80);
    }

    function queryCount(root, sel) {
      try { return root.querySelectorAll(sel).length; } catch (e) { return -1; }
    }

    function buildStructuralCss(el, root) {
      var segs = [];
      var cur = el;
      var depth = 0;
      while (cur && cur.nodeType === 1 && depth < 5) {
        var tag = cur.tagName.toLowerCase();
        if (cur.id && !isDynamicId(cur.id)) {
          var idSel = '#' + cssEsc(cur.id);
          if (queryCount(root, idSel) === 1) { segs.unshift(idSel); break; }
        }
        var dt = cur.getAttribute('data-testid') || cur.getAttribute('data-qa') || cur.getAttribute('data-cy');
        if (dt) {
          var dtAttr = cur.getAttribute('data-testid') ? 'data-testid' : (cur.getAttribute('data-qa') ? 'data-qa' : 'data-cy');
          var dtSel = tag + '[' + dtAttr + '="' + attrEsc(dt) + '"]';
          if (queryCount(root, dtSel) === 1) { segs.unshift(dtSel); break; }
        }
        var p = cur.parentElement;
        if (!p) { segs.unshift(tag); break; }
        var sibs = p.children;
        var same = 0, pos = 0;
        for (var i = 0; i < sibs.length; i++) {
          if (sibs[i].tagName === cur.tagName) {
            same++;
            if (sibs[i] === cur) pos = same;
          }
        }
        segs.unshift(same > 1 ? (tag + ':nth-of-type(' + pos + ')') : tag);
        if (tag === 'body') break;
        cur = p;
        depth++;
      }
      return segs.join(' > ');
    }

    function resolveShadowAndRoot(el) {
      var hosts = [];
      var cur = el;
      var root = cur.getRootNode ? cur.getRootNode() : document;
      var topRoot = root;
      while (root && root.host && root.host.nodeType === 1) {
        var parentRoot = root.host.getRootNode ? root.host.getRootNode() : document;
        hosts.unshift(buildStructuralCss(root.host, parentRoot));
        root = parentRoot;
      }
      return { localRoot: topRoot || document, shadowPath: hosts };
    }

    function buildSelectors(el, doc, localRoot, frameId, shadowPath) {
      var tag = (el.tagName || 'div').toLowerCase();
      var list = [];
      if (el.id) {
        var idSel = '#' + cssEsc(el.id);
        var c1 = queryCount(localRoot, idSel);
        list.push({ type: 'ID', value: idSel, isVerifiedUnique: c1 === 1, matchCount: c1, shadowPath: shadowPath, frameId: frameId });
      }
      var stable = ['data-testid', 'data-qa', 'data-cy', 'aria-label', 'placeholder', 'title', 'data-action'];
      for (var i = 0; i < stable.length; i++) {
        var val = el.getAttribute(stable[i]);
        if (val && val.trim() && val.length <= 80 && !isSensitiveValue(val)) {
          var aSel = tag + '[' + stable[i] + '="' + attrEsc(val.trim()) + '"]';
          var ca = queryCount(localRoot, aSel);
          list.push({ type: 'ATTRIBUTE', value: aSel, isVerifiedUnique: ca === 1, matchCount: ca, shadowPath: shadowPath, frameId: frameId });
        }
      }
      var hrefPath = stableHrefPath(el);
      if (tag === 'a' && hrefPath && hrefPath.length > 1 && hrefPath.length <= 80) {
        var hSel = 'a[href^="' + attrEsc(hrefPath) + '"]';
        var ch = queryCount(localRoot, hSel);
        if (ch > 0) {
          list.push({ type: 'ATTRIBUTE', value: hSel, isVerifiedUnique: ch === 1, matchCount: ch, shadowPath: shadowPath, frameId: frameId });
        }
      }
      var nameAttr = el.getAttribute('name');
      if (nameAttr && nameAttr.trim()) {
        var nSel = tag + '[name="' + attrEsc(nameAttr.trim()) + '"]';
        var cn = queryCount(localRoot, nSel);
        list.push({ type: 'NAME', value: nSel, isVerifiedUnique: cn === 1, matchCount: cn, shadowPath: shadowPath, frameId: frameId });
      }
      var rawCls = typeof el.className === 'string' ? el.className.trim() : '';
      if (rawCls) {
        var stableCls = rawCls.split(/\s+/).filter(function(c) { return c && !isDynamicClass(c); }).slice(0, 3);
        if (stableCls.length > 0) {
          var cSel = tag + '.' + stableCls.map(cssEsc).join('.');
          var cc = queryCount(localRoot, cSel);
          list.push({ type: 'CLASS_LIST', value: cSel, isVerifiedUnique: cc === 1, matchCount: cc, shadowPath: shadowPath, frameId: frameId });
        }
      }
      var visText = clip(el.innerText || el.textContent || '', 60);
      if (visText && visText.length >= 2 && visText.indexOf('"') < 0 && visText.indexOf("'") < 0 && !isSensitiveValue(visText) && (tag === 'button' || tag === 'a' || el.getAttribute('role') === 'button' || el.getAttribute('role') === 'link' || el.getAttribute('role') === 'tab')) {
        try {
          var xp = '//' + tag + '[normalize-space(.)="' + visText + '"]';
          var xSnap = doc.evaluate(xp, localRoot, null, XPathResult.ORDERED_NODE_SNAPSHOT_TYPE, null);
          if (xSnap && xSnap.snapshotLength > 0) {
            list.push({ type: 'XPATH', value: xp, isVerifiedUnique: xSnap.snapshotLength === 1, matchCount: xSnap.snapshotLength, shadowPath: shadowPath, frameId: frameId });
          }
        } catch (e) {}
      }
      var structCss = buildStructuralCss(el, localRoot);
      if (structCss) {
        var cs = queryCount(localRoot, structCss);
        list.push({ type: 'CSS_STRUCTURAL', value: structCss, isVerifiedUnique: cs === 1, matchCount: cs, shadowPath: shadowPath, frameId: frameId });
      }
      if (shadowPath.length > 0 && list.length > 0) {
        list.push({
          type: 'SHADOW_PIERCING',
          value: shadowPath.join(' >>> ') + ' >>> ' + list[0].value,
          isVerifiedUnique: list[0].isVerifiedUnique,
          matchCount: list[0].matchCount,
          shadowPath: shadowPath,
          frameId: frameId
        });
      }
      return list;
    }

    function buildTargetMeta(el, doc, frameId, framePath) {
      if (!el || el.nodeType !== 1) {
        return {
          tagName: 'document',
          elementCategory: 'OTHER',
          sanitizedText: '',
          frameId: frameId,
          framePath: framePath,
          shadowHostSelectors: [],
          isInShadowDom: false,
          isSensitiveField: false,
          selectors: [],
          stableAttributes: {},
          bounds: null
        };
      }
      var sensitive = isSensitive(el, doc);
      var sr = resolveShadowAndRoot(el);
      var selectors = buildSelectors(el, doc, sr.localRoot, frameId, sr.shadowPath);
      var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
      var attrs = {};
      var keep = ['data-testid', 'data-qa', 'data-cy', 'role', 'type', 'autocomplete', 'aria-label', 'placeholder', 'title', 'href', 'data-action'];
      for (var k = 0; k < keep.length; k++) {
        var av = el.getAttribute(keep[k]);
        if (av && !SENSITIVE_RE.test(keep[k]) && !isSensitiveValue(av)) attrs[keep[k]] = clip(av, 100);
      }
      var lm = findLandmark(el);
      if (lm) attrs['uab_landmark'] = lm;
      var hd = findNearestHeading(el);
      if (hd) attrs['uab_heading'] = hd;
      var hp = stableHrefPath(el);
      if (hp) attrs['uab_href_path'] = hp;
      if (rect && window.innerWidth > 0 && window.innerHeight > 0) {
        attrs['uab_vp_x'] = String(Math.round(((rect.left + rect.width / 2) / window.innerWidth) * 1000) / 1000);
        attrs['uab_vp_y'] = String(Math.round(((rect.top + rect.height / 2) / window.innerHeight) * 1000) / 1000);
      }
      return {
        tagName: (el.tagName || 'div').toLowerCase(),
        elementCategory: computeCategory(el),
        accessibleName: clip(computeAccessibleName(el, doc), MAX_TEXT),
        sanitizedText: sensitive ? '' : clip(el.innerText || el.textContent || '', MAX_TEXT),
        elementId: el.id || null,
        nameAttribute: el.getAttribute('name') || null,
        stableAttributes: attrs,
        frameId: frameId,
        framePath: framePath,
        shadowHostSelectors: sr.shadowPath,
        isInShadowDom: sr.shadowPath.length > 0,
        isSensitiveField: sensitive,
        selectors: selectors,
        bounds: rect ? {
          x: Math.round(rect.left * 100) / 100,
          y: Math.round(rect.top * 100) / 100,
          width: Math.round(rect.width * 100) / 100,
          height: Math.round(rect.height * 100) / 100,
          coordinateSpace: 'CSS_VIEWPORT'
        } : null
      };
    }

    function pushEvent(evtObj) {
      if (!window.__uabRecorder || window.__uabRecorder.paused) return;
      seq++;
      evtObj.eventId = SESSION_ID + '_' + seq;
      evtObj.timestampMillis = Date.now();
      evtObj.pageUrl = location.href || '';
      evtObj.pageTitle = document.title || '';
      if (buffer.length >= MAX_BUF) {
        buffer.shift();
      }
      buffer.push(evtObj);
    }

    function resolveEventTarget(evt) {
      if (evt && typeof evt.composedPath === 'function') {
        var path = evt.composedPath();
        for (var i = 0; i < path.length; i++) {
          if (path[i] && path[i].nodeType === 1) return path[i];
        }
      }
      return (evt && evt.target && evt.target.nodeType === 1) ? evt.target : null;
    }

    function attachToDocument(doc, win, frameId, framePath) {
      var lastClickSig = '';
      var lastClickTs = 0;
      var pendingPtr = null;
      var pendingPtrTimer = null;

      function emitClickMeta(meta) {
        var tKey = frameId + '|' + (meta.selectors[0] ? meta.selectors[0].value : meta.tagName);
        var now = Date.now();
        if (now - lastClickTs < 180 && lastClickSig === tKey) return;
        lastClickTs = now;
        lastClickSig = tKey;
        pushEvent({
          rawEventType: 'click',
          targetKey: tKey,
          target: meta,
          isSensitiveField: meta.isSensitiveField
        });
      }

      function onPointerDown(evt) {
        if (!evt || !evt.isTrusted) return;
        var raw = resolveEventTarget(evt);
        if (!raw || isUabOverlayNode(raw)) return;
        var el = promoteInteractiveAncestor(raw);
        if (!el || isUabOverlayNode(el)) return;
        var tag = (el.tagName || '').toLowerCase();
        var type = (el.getAttribute && el.getAttribute('type') || '').toLowerCase();
        if (tag === 'input' && (type === 'checkbox' || type === 'radio')) return;
        if (pendingPtrTimer) { clearTimeout(pendingPtrTimer); pendingPtrTimer = null; }
        pendingPtr = {
          x: evt.clientX || 0,
          y: evt.clientY || 0,
          ts: Date.now(),
          el: el,
          meta: buildTargetMeta(el, doc, frameId, framePath)
        };
      }

      function onPointerUp(evt) {
        if (!evt || !evt.isTrusted || !pendingPtr) return;
        var p = pendingPtr;
        pendingPtr = null;
        if (Math.abs((evt.clientX || 0) - p.x) > 18 || Math.abs((evt.clientY || 0) - p.y) > 18 || (Date.now() - p.ts) > 1200) return;
        if (pendingPtrTimer) clearTimeout(pendingPtrTimer);
        pendingPtrTimer = setTimeout(function() {
          pendingPtrTimer = null;
          if (!window.__uabRecorder || window.__uabRecorder.paused) return;
          var meta = (p.el && p.el.isConnected) ? buildTargetMeta(p.el, doc, frameId, framePath) : p.meta;
          emitClickMeta(meta);
        }, 140);
      }

      function onClick(evt) {
        if (!evt || !evt.isTrusted) return;
        if (pendingPtrTimer) { clearTimeout(pendingPtrTimer); pendingPtrTimer = null; }
        var el = promoteInteractiveAncestor(resolveEventTarget(evt));
        if (!el || isUabOverlayNode(el)) return;
        var tag = (el.tagName || '').toLowerCase();
        var type = (el.getAttribute('type') || '').toLowerCase();
        // Let change event represent checkbox/radio state transitions cleanly without duplicate click noise.
        if (tag === 'input' && (type === 'checkbox' || type === 'radio')) return;
        var meta = buildTargetMeta(el, doc, frameId, framePath);
        emitClickMeta(meta);
      }

      var lastKeyPush = { key: '', targetKey: '', ts: 0 };

      function isEditableInputEl(el) {
        if (!el) return false;
        if (el.isContentEditable) return true;
        var tag = (el.tagName || '').toLowerCase();
        if (tag === 'textarea') return true;
        if (tag === 'input') {
          var t = (el.getAttribute('type') || 'text').toLowerCase();
          return ['button', 'submit', 'reset', 'checkbox', 'radio', 'file', 'image', 'range', 'color', 'hidden'].indexOf(t) === -1;
        }
        return false;
      }

      function isModifierOnlyKey(k) {
        return k === 'Shift' || k === 'Control' || k === 'Alt' || k === 'Meta' ||
          k === 'AltGraph' || k === 'CapsLock' || k === 'NumLock' || k === 'ScrollLock' || k === 'Dead' || k === 'Process';
      }

      function normalizeKeyName(key, code, keyCodeNum) {
        if (key === 'Del') return 'Delete';
        if (key === 'Esc') return 'Escape';
        if (key === 'Spacebar') return ' ';
        if (key === 'Return') return 'Enter';
        if (key && key !== 'Unidentified' && key !== 'Process') return key;
        if (code) {
          if (code === 'Enter' || code === 'NumpadEnter') return 'Enter';
          if (code === 'Backspace') return 'Backspace';
          if (code === 'Delete') return 'Delete';
          if (code === 'Tab') return 'Tab';
          if (code === 'Escape') return 'Escape';
          if (code === 'Space') return ' ';
          if (code.indexOf('Arrow') === 0 || code === 'Home' || code === 'End' || code === 'PageUp' || code === 'PageDown' || code === 'Insert') return code;
          if (/^F([1-9]|1[0-2])$/.test(code)) return code;
        }
        var map = {
          8: 'Backspace', 9: 'Tab', 13: 'Enter', 27: 'Escape', 32: ' ',
          33: 'PageUp', 34: 'PageDown', 35: 'End', 36: 'Home',
          37: 'ArrowLeft', 38: 'ArrowUp', 39: 'ArrowRight', 40: 'ArrowDown',
          45: 'Insert', 46: 'Delete'
        };
        if (keyCodeNum && map[keyCodeNum]) return map[keyCodeNum];
        if (keyCodeNum >= 112 && keyCodeNum <= 123) return 'F' + (keyCodeNum - 111);
        return '';
      }

      function isControlOrKeypadKey(k, code) {
        if (!k) return false;
        if (
          k === 'Enter' || k === 'Backspace' || k === 'Delete' || k === 'Tab' || k === 'Escape' ||
          k === 'ArrowUp' || k === 'ArrowDown' || k === 'ArrowLeft' || k === 'ArrowRight' ||
          k === 'Home' || k === 'End' || k === 'PageUp' || k === 'PageDown' || k === 'Insert' ||
          k === 'Clear' || k === 'ContextMenu' || k === 'Go' || k === 'Search' || k === 'Next' || k === 'Done' || k === 'Send'
        ) return true;
        if (/^F([1-9]|1[0-2])$/.test(k)) return true;
        if (code && code.indexOf('Numpad') === 0) return true;
        return false;
      }

      function isSafeSensitiveControlKey(k) {
        return k === 'Enter' || k === 'Backspace' || k === 'Delete' || k === 'Tab' || k === 'Escape' ||
          k === 'ArrowUp' || k === 'ArrowDown' || k === 'ArrowLeft' || k === 'ArrowRight' ||
          k === 'Home' || k === 'End' || k === 'PageUp' || k === 'PageDown';
      }

      function pushKeyPressEvent(el, normKey, code, modifiers) {
        var isPageLevel = !el || el === doc.body || el === doc.documentElement;
        var meta = buildTargetMeta(isPageLevel ? null : el, doc, frameId, framePath);
        if (meta.isSensitiveField && !isSafeSensitiveControlKey(normKey)) return;
        var tKey = frameId + '|' + (meta.selectors[0] ? meta.selectors[0].value : (meta.tagName || 'document'));
        var now = Date.now();
        if (lastKeyPush.key === normKey && lastKeyPush.targetKey === tKey && (now - lastKeyPush.ts) < 90) {
          return;
        }
        lastKeyPush = { key: normKey, targetKey: tKey, ts: now };
        pushEvent({
          rawEventType: 'key_press',
          targetKey: tKey,
          target: meta,
          keyName: normKey,
          keyCode: code || normKey,
          keyModifiers: modifiers || [],
          keyRepeatCount: 1,
          isSensitiveField: meta.isSensitiveField
        });
      }

      function onKeyDown(evt) {
        if (!evt || !evt.isTrusted) return;
        var el = resolveEventTarget(evt) || doc.activeElement || doc.body;
        if (el && isUabOverlayNode(el)) return;
        var code = evt.code || '';
        var normKey = normalizeKeyName(evt.key || '', code, evt.keyCode || evt.which || 0);
        if (!normKey || isModifierOnlyKey(normKey)) return;

        var editable = isEditableInputEl(el);
        var hasCmdMod = !!(evt.ctrlKey || evt.altKey || evt.metaKey);
        var isSpecial = isControlOrKeypadKey(normKey, code);
        var isNumpadChar = code && code.indexOf('Numpad') === 0 && code !== 'NumpadEnter';

        // Inside editable text inputs, normal typed characters are captured via input/text_change;
        // record all keypad/control/navigation/editing keys (Enter, Backspace, Delete, Tab, Esc, Arrows, F-keys) and shortcuts.
        // Outside editable inputs, capture all non-modifier key presses including Space, digits, and keypad keys.
        if (editable && ((!isSpecial && !hasCmdMod) || (isNumpadChar && !hasCmdMod))) {
          return;
        }

        var mods = [];
        if (evt.ctrlKey) mods.push('Ctrl');
        if (evt.altKey) mods.push('Alt');
        if (evt.metaKey) mods.push('Meta');
        if (evt.shiftKey && (isSpecial || hasCmdMod || !editable)) mods.push('Shift');

        pushKeyPressEvent(el, normKey, code || normKey, mods);
      }

      function onBeforeInput(evt) {
        if (!evt || !evt.isTrusted) return;
        var it = evt.inputType || '';
        var mappedKey = null;
        if (it === 'deleteContentBackward' || it === 'deleteWordBackward' || it === 'deleteSoftLineBackward' || it === 'deleteHardLineBackward') {
          mappedKey = 'Backspace';
        } else if (it === 'deleteContentForward' || it === 'deleteWordForward' || it === 'deleteSoftLineForward' || it === 'deleteHardLineForward') {
          mappedKey = 'Delete';
        } else if (it === 'insertLineBreak' || it === 'insertParagraph') {
          mappedKey = 'Enter';
        }
        if (!mappedKey) return;
        var el = resolveEventTarget(evt) || doc.activeElement || doc.body;
        if (el && isUabOverlayNode(el)) return;
        pushKeyPressEvent(el, mappedKey, mappedKey, []);
      }

      function onInput(evt) {
        var el = resolveEventTarget(evt);
        if (!el || isUabOverlayNode(el)) return;
        var it = (evt && evt.inputType) ? String(evt.inputType) : '';
        if (
          it === 'deleteContentBackward' || it === 'deleteWordBackward' || it === 'deleteSoftLineBackward' || it === 'deleteHardLineBackward' ||
          it === 'deleteContentForward' || it === 'deleteWordForward' || it === 'deleteSoftLineForward' || it === 'deleteHardLineForward' ||
          it === 'insertLineBreak' || it === 'insertParagraph'
        ) {
          // Backspace / Delete / Enter key press is already captured as an explicit key_press step.
          return;
        }
        var tag = (el.tagName || '').toLowerCase();
        var type = (el.getAttribute('type') || '').toLowerCase();
        if (tag === 'input' && (type === 'checkbox' || type === 'radio')) return;
        if (tag === 'select') return;
        var meta = buildTargetMeta(el, doc, frameId, framePath);
        var rawVal = el.value !== undefined ? el.value : (el.textContent || '');
        var valSensitive = meta.isSensitiveField || isSensitiveValue(rawVal);
        var val = valSensitive ? null : clip(rawVal, MAX_TEXT);
        pushEvent({
          rawEventType: 'input',
          targetKey: frameId + '|' + (meta.selectors[0] ? meta.selectors[0].value : meta.tagName),
          target: meta,
          inputValue: val,
          isSensitiveField: valSensitive,
          isFinalizedInput: false
        });
      }

      function onChange(evt) {
        var el = resolveEventTarget(evt);
        if (!el || isUabOverlayNode(el)) return;
        var tag = (el.tagName || '').toLowerCase();
        var type = (el.getAttribute('type') || '').toLowerCase();
        var meta = buildTargetMeta(el, doc, frameId, framePath);
        if (tag === 'select') {
          var opt = (el.options && el.selectedIndex >= 0) ? el.options[el.selectedIndex] : null;
          pushEvent({
            rawEventType: 'select_option',
            targetKey: frameId + '|' + (meta.selectors[0] ? meta.selectors[0].value : 'select'),
            target: meta,
            selectedOptionValue: opt ? clip(opt.value, MAX_TEXT) : null,
            selectedOptionLabel: opt ? clip(opt.text || opt.label || opt.value, MAX_TEXT) : null,
            isSensitiveField: meta.isSensitiveField
          });
        } else if (tag === 'input' && type === 'checkbox') {
          pushEvent({
            rawEventType: 'checkbox_change',
            targetKey: frameId + '|' + (meta.selectors[0] ? meta.selectors[0].value : 'checkbox'),
            target: meta,
            checkedState: !!el.checked,
            isSensitiveField: false
          });
        } else if (tag === 'input' && type === 'radio') {
          pushEvent({
            rawEventType: 'radio_change',
            targetKey: frameId + '|' + (meta.selectors[0] ? meta.selectors[0].value : 'radio'),
            target: meta,
            checkedState: !!el.checked,
            isSensitiveField: false
          });
        } else if (tag === 'input' || tag === 'textarea' || el.isContentEditable) {
          var rawFinal = el.value !== undefined ? el.value : (el.innerText || el.textContent || '');
          var finalSensitive = meta.isSensitiveField || isSensitiveValue(rawFinal);
          var val = finalSensitive ? null : clip(rawFinal, MAX_TEXT);
          pushEvent({
            rawEventType: 'text_change',
            targetKey: frameId + '|' + (meta.selectors[0] ? meta.selectors[0].value : meta.tagName),
            target: meta,
            inputValue: val,
            isSensitiveField: finalSensitive,
            isFinalizedInput: true
          });
        }
      }

      function onFocusOut(evt) {
        var el = resolveEventTarget(evt);
        if (!el || isUabOverlayNode(el)) return;
        if (!el.isContentEditable) return;
        var meta = buildTargetMeta(el, doc, frameId, framePath);
        var rawFinal = el.innerText || el.textContent || '';
        var finalSensitive = meta.isSensitiveField || isSensitiveValue(rawFinal);
        var val = finalSensitive ? null : clip(rawFinal, MAX_TEXT);
        pushEvent({
          rawEventType: 'blur',
          targetKey: frameId + '|' + (meta.selectors[0] ? meta.selectors[0].value : meta.tagName),
          target: meta,
          inputValue: val,
          isSensitiveField: finalSensitive,
          isFinalizedInput: true
        });
      }

      function onCompositionEnd(evt) {
        var el = resolveEventTarget(evt);
        if (!el || isUabOverlayNode(el) || !isEditableInputEl(el)) return;
        var meta = buildTargetMeta(el, doc, frameId, framePath);
        var rawVal = el.value !== undefined ? el.value : (el.innerText || el.textContent || '');
        var valSensitive = meta.isSensitiveField || isSensitiveValue(rawVal);
        var val = valSensitive ? null : clip(rawVal, MAX_TEXT);
        pushEvent({
          rawEventType: 'input',
          targetKey: frameId + '|' + (meta.selectors[0] ? meta.selectors[0].value : meta.tagName),
          target: meta,
          inputValue: val,
          isSensitiveField: valSensitive,
          isFinalizedInput: false
        });
      }

      function onDblClick(evt) {
        if (!evt || !evt.isTrusted) return;
        var el = promoteInteractiveAncestor(resolveEventTarget(evt));
        if (!el || isUabOverlayNode(el)) return;
        var tag = (el.tagName || '').toLowerCase();
        var type = (el.getAttribute('type') || '').toLowerCase();
        if (tag === 'input' && (type === 'checkbox' || type === 'radio')) return;
        var meta = buildTargetMeta(el, doc, frameId, framePath);
        var tKey = frameId + '|' + (meta.selectors[0] ? meta.selectors[0].value : meta.tagName);
        pushEvent({
          rawEventType: 'click',
          targetKey: tKey,
          target: meta,
          isSensitiveField: meta.isSensitiveField
        });
      }

      function onSubmit(evt) {
        var el = resolveEventTarget(evt);
        if (!el || isUabOverlayNode(el)) return;
        var meta = buildTargetMeta(el, doc, frameId, framePath);
        pushEvent({
          rawEventType: 'form_submit',
          targetKey: frameId + '|' + (meta.selectors[0] ? meta.selectors[0].value : 'form'),
          target: meta,
          formAction: el.getAttribute ? (el.getAttribute('action') || location.href) : location.href,
          formMethod: el.getAttribute ? ((el.getAttribute('method') || 'GET').toUpperCase()) : 'GET',
          isSensitiveField: false
        });
      }

      function onScroll() {
        var now = Date.now();
        if (now - lastScrollTs < 250) return;
        var sx = win.scrollX || win.pageXOffset || 0;
        var sy = win.scrollY || win.pageYOffset || 0;
        var dx = sx - lastScrollX;
        var dy = sy - lastScrollY;
        if (Math.abs(dx) < 20 && Math.abs(dy) < 20) return;
        lastScrollX = sx;
        lastScrollY = sy;
        lastScrollTs = now;
        pushEvent({
          rawEventType: 'scroll',
          targetKey: frameId + '|window',
          target: buildTargetMeta(null, doc, frameId, framePath),
          scrollX: Math.round(sx * 100) / 100,
          scrollY: Math.round(sy * 100) / 100,
          scrollDeltaX: Math.round(dx * 100) / 100,
          scrollDeltaY: Math.round(dy * 100) / 100
        });
      }

      win.addEventListener('pointerdown', onPointerDown, true);
      win.addEventListener('pointerup', onPointerUp, true);
      win.addEventListener('click', onClick, true);
      win.addEventListener('dblclick', onDblClick, true);
      win.addEventListener('keydown', onKeyDown, true);
      win.addEventListener('beforeinput', onBeforeInput, true);
      win.addEventListener('compositionend', onCompositionEnd, true);
      win.addEventListener('input', onInput, true);
      win.addEventListener('change', onChange, true);
      win.addEventListener('focusout', onFocusOut, true);
      win.addEventListener('submit', onSubmit, true);
      win.addEventListener('scroll', onScroll, { passive: true, capture: true });

      attachedDocs.push({
        doc: doc,
        win: win,
        onPointerDown: onPointerDown,
        onPointerUp: onPointerUp,
        onClick: onClick,
        onDblClick: onDblClick,
        onKeyDown: onKeyDown,
        onBeforeInput: onBeforeInput,
        onCompositionEnd: onCompositionEnd,
        onInput: onInput,
        onChange: onChange,
        onFocusOut: onFocusOut,
        onSubmit: onSubmit,
        onScroll: onScroll
      });
    }

    function discoverSameOriginIframes() {
      var iframes = document.querySelectorAll('iframe');
      for (var fi = 0; fi < iframes.length; fi++) {
        try {
          var childDoc = iframes[fi].contentDocument || (iframes[fi].contentWindow && iframes[fi].contentWindow.document);
          var childWin = iframes[fi].contentWindow;
          if (!childDoc || !childWin || !childDoc.documentElement) continue;
          var already = false;
          for (var ai = 0; ai < attachedDocs.length; ai++) {
            if (attachedDocs[ai].doc === childDoc) { already = true; break; }
          }
          if (!already) {
            var fid = 'main/iframe_' + (fi + 1);
            attachToDocument(childDoc, childWin, fid, ['main', fid]);
          }
        } catch (e) {}
      }
    }

    attachToDocument(document, window, 'main', ['main']);
    discoverSameOriginIframes();

    window.__uabRecorder = {
      sessionId: SESSION_ID,
      paused: false,
      drain: function(expectedSessionId) {
        if (expectedSessionId !== SESSION_ID) return [];
        discoverSameOriginIframes();
        var out = buffer.slice();
        buffer.length = 0;
        return out;
      },
      uninstall: function() {
        for (var i = 0; i < attachedDocs.length; i++) {
          var h = attachedDocs[i];
          try {
            h.win.removeEventListener('pointerdown', h.onPointerDown, true);
            h.win.removeEventListener('pointerup', h.onPointerUp, true);
            h.win.removeEventListener('click', h.onClick, true);
            h.win.removeEventListener('dblclick', h.onDblClick, true);
            h.win.removeEventListener('keydown', h.onKeyDown, true);
            h.win.removeEventListener('beforeinput', h.onBeforeInput, true);
            h.win.removeEventListener('compositionend', h.onCompositionEnd, true);
            h.win.removeEventListener('input', h.onInput, true);
            h.win.removeEventListener('change', h.onChange, true);
            h.win.removeEventListener('focusout', h.onFocusOut, true);
            h.win.removeEventListener('submit', h.onSubmit, true);
            h.win.removeEventListener('scroll', h.onScroll, true);
          } catch (e) {}
        }
        attachedDocs.length = 0;
        buffer.length = 0;
        delete window.__uabRecorder;
      }
    };

    return JSON.stringify({ installed: true, alreadyActive: false, sessionId: SESSION_ID });
  } catch (err) {
    return JSON.stringify({ installed: false, error: String(err && err.message || err) });
  }
})();
""".trimIndent()
  }

  fun buildDrainEventsScript(sessionId: String): String {
    val sessJs = DomScriptProvider.quoteJsString(sessionId)
    return """
(function() {
  try {
    var SESSION_ID = $sessJs;
    if (!window.__uabRecorder || window.__uabRecorder.sessionId !== SESSION_ID) {
      return JSON.stringify({ active: false, events: [] });
    }
    var drained = window.__uabRecorder.drain(SESSION_ID) || [];
    return JSON.stringify({ active: true, paused: !!window.__uabRecorder.paused, events: drained });
  } catch (err) {
    return JSON.stringify({ active: false, events: [], error: String(err && err.message || err) });
  }
})();
""".trimIndent()
  }

  fun buildSetPausedScript(sessionId: String, paused: Boolean): String {
    val sessJs = DomScriptProvider.quoteJsString(sessionId)
    return """
(function() {
  try {
    if (window.__uabRecorder && window.__uabRecorder.sessionId === $sessJs) {
      window.__uabRecorder.paused = $paused;
      return JSON.stringify({ ok: true, paused: $paused });
    }
    return JSON.stringify({ ok: false });
  } catch (err) {
    return JSON.stringify({ ok: false, error: String(err && err.message || err) });
  }
})();
""".trimIndent()
  }

  fun buildUninstallCaptureScript(): String = """
(function() {
  try {
    if (window.__uabRecorder && typeof window.__uabRecorder.uninstall === 'function') {
      window.__uabRecorder.uninstall();
      return JSON.stringify({ uninstalled: true });
    }
    return JSON.stringify({ uninstalled: false });
  } catch (err) {
    return JSON.stringify({ uninstalled: false, error: String(err && err.message || err) });
  }
})();
""".trimIndent()
}
