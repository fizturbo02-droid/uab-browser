package com.uab.browser

/**
 * Provides a self-contained, 100% CSP-safe document-start JavaScript agent injected via
 * AndroidX WebKit `WebViewCompat.addDocumentStartJavaScript` into all frames.
 *
 * Design invariants:
 * - Exits immediately in the main frame (`window === window.top`) and in regular same-origin
 *   iframes where `window.top.document` is already directly accessible, so main-frame recording
 *   and inspection never double-fire.
 * - Activates inside cross-origin and sandboxed opaque-origin subframes (such as Google Flow Tools
 *   hosted on `*.scf.usercontent.goog` inside `flow.google.com`).
 * - Never calls `eval()` or `new Function()` — strictly structured JSON messages over
 *   `window.__uabFrameBridge` (`WebViewCompat.addWebMessageListener`).
 * - Mirrors UAB's sensitive-field redaction guarantees inside the subframe before posting messages.
 */
object SubframeAgentScriptProvider {
  const val BRIDGE_JS_OBJECT_NAME: String = "__uabFrameBridge"

  fun buildDocumentStartAgentScript(): String = """
    (function() {
      'use strict';
      if (window === window.top) return;
      var isCrossOrigin = false;
      try {
        void window.top.document.location.href;
      } catch (e) {
        isCrossOrigin = true;
      }
      if (!isCrossOrigin) return;
      if (window.__uabSubframeAgentInstalled) return;
      if (typeof window.__uabFrameBridge === 'undefined' || !window.__uabFrameBridge || typeof window.__uabFrameBridge.postMessage !== 'function') {
        return;
      }
      window.__uabSubframeAgentInstalled = true;

      var bridge = window.__uabFrameBridge;
      var FRAME_TOKEN = 'xf_' + Math.random().toString(36).slice(2, 10) + '_' + Date.now().toString(36);
      var nodeMap = Object.create(null);
      var nodeSeq = 0;
      var eventSeq = 0;

      var recState = {
        active: false,
        paused: false,
        sessionId: '',
        listenersAttached: false,
        lastClickTs: 0,
        lastClickKey: '',
        pendingPointer: null,
        pendingPointerTimer: null,
        lastScrollTs: 0,
        lastScrollX: 0,
        lastScrollY: 0,
        lastKeyTs: 0,
        lastKeySig: ''
      };

      function safeStr(v, maxLen) {
        if (v === null || v === undefined) return '';
        var s = String(v).replace(/\s+/g, ' ').trim();
        return maxLen && s.length > maxLen ? s.slice(0, maxLen) : s;
      }

      function computeOrigin() {
        try {
          var o = window.location && window.location.origin;
          if (o && o !== 'null' && o !== 'about:blank') return o.toLowerCase().replace(/\/+$/, '');
        } catch (e) {}
        try {
          var href = window.location && window.location.href;
          if (href && /^https?:\/\//i.test(href)) {
            var u = new URL(href);
            if (u.origin && u.origin !== 'null') return u.origin.toLowerCase().replace(/\/+$/, '');
          }
        } catch (e) {}
        return 'sandbox';
      }

      function computeFrameId() {
        var o = computeOrigin();
        return 'xframe:' + (o || 'sandbox');
      }

      function safePageUrl() {
        try { return String(window.location.href || '').slice(0, 600); } catch (e) { return ''; }
      }

      function safePageTitle() {
        try { return safeStr(document.title || '', 140); } catch (e) { return ''; }
      }

      function postToNative(obj) {
        try {
          bridge.postMessage(JSON.stringify(obj));
        } catch (e) {}
      }

      function sendHello() {
        var w = 0, h = 0;
        try { w = Math.round(window.innerWidth || 0); h = Math.round(window.innerHeight || 0); } catch (e) {}
        postToNative({
          type: 'hello',
          frameToken: FRAME_TOKEN,
          frameId: computeFrameId(),
          origin: computeOrigin(),
          url: safePageUrl(),
          title: safePageTitle(),
          width: w,
          height: h
        });
      }

      function sendReply(reqId, ok, payload, error) {
        postToNative({
          type: 'reply',
          reqId: reqId || '',
          frameToken: FRAME_TOKEN,
          frameId: computeFrameId(),
          origin: computeOrigin(),
          url: safePageUrl(),
          ok: !!ok,
          payload: payload || null,
          error: error ? String(error) : null
        });
      }

      var SENSITIVE_RE = /(password|passwd|pwd|passcode|otp|one[-_]?time|totp|2fa|mfa|pin|cvv|cvc|csc|card[-_]?num|cc[-_]?num|credit[-_]?card|ssn|social[-_]?sec|tax[-_]?id|bank[-_]?account|routing[-_]?num|iban|secret|api[-_]?key|private[-_]?key|auth[-_]?token|bearer)/i;
      var STABLE_ATTRS = ['data-testid', 'data-test-id', 'data-cy', 'data-qa', 'data-automation-id', 'data-action', 'jsaction', 'role', 'type', 'aria-label', 'name', 'placeholder', 'title'];
      var INTERACTIVE_ROLES = {
        button: 1, link: 1, menuitem: 1, menuitemcheckbox: 1, menuitemradio: 1,
        tab: 1, 'switch': 1, checkbox: 1, radio: 1, option: 1, combobox: 1,
        textbox: 1, searchbox: 1, slider: 1, spinbutton: 1, treeitem: 1
      };
      var CUSTOM_INTERACTIVE_TAG_RE = /(button|btn|fab|chip|toggle|switch|tab|input|select|field|checkbox|radio|link|menu-item|action)/i;

      function cssEscapeSafe(val) {
        if (typeof CSS !== 'undefined' && typeof CSS.escape === 'function') {
          return CSS.escape(val);
        }
        return String(val).replace(/([^\w-])/g, '\\$1');
      }

      function isSensitiveElement(el) {
        if (!el || el.nodeType !== 1) return false;
        var tag = (el.tagName || '').toLowerCase();
        var type = (el.getAttribute && (el.getAttribute('type') || '')).toLowerCase();
        if (tag === 'input' && type === 'password') return true;
        var ac = (el.getAttribute && (el.getAttribute('autocomplete') || '')).toLowerCase();
        if (ac.indexOf('password') >= 0 || ac.indexOf('cc-') >= 0 || ac === 'one-time-code') return true;
        var check = [
          el.id || '',
          (el.getAttribute && el.getAttribute('name')) || '',
          (el.getAttribute && el.getAttribute('aria-label')) || '',
          (el.getAttribute && el.getAttribute('placeholder')) || '',
          (el.getAttribute && el.getAttribute('data-testid')) || ''
        ].join(' ');
        return SENSITIVE_RE.test(check);
      }

      function sensitiveCategoryOf(el) {
        if (!isSensitiveElement(el)) return null;
        var type = (el.getAttribute && (el.getAttribute('type') || '')).toLowerCase();
        var ac = (el.getAttribute && (el.getAttribute('autocomplete') || '')).toLowerCase();
        var bag = [
          type, ac, el.id || '',
          (el.getAttribute && el.getAttribute('name')) || '',
          (el.getAttribute && el.getAttribute('aria-label')) || '',
          (el.getAttribute && el.getAttribute('placeholder')) || ''
        ].join(' ').toLowerCase();
        if (type === 'password' || bag.indexOf('password') >= 0 || bag.indexOf('passwd') >= 0) return 'PASSWORD';
        if (bag.indexOf('otp') >= 0 || bag.indexOf('one-time') >= 0 || bag.indexOf('2fa') >= 0 || bag.indexOf('mfa') >= 0 || bag.indexOf('totp') >= 0) return 'OTP_OR_MFA';
        if (bag.indexOf('cvv') >= 0 || bag.indexOf('cvc') >= 0 || bag.indexOf('cc-') >= 0 || bag.indexOf('card') >= 0) return 'PAYMENT_CARD';
        if (bag.indexOf('ssn') >= 0 || bag.indexOf('bank') >= 0 || bag.indexOf('iban') >= 0) return 'FINANCIAL_OR_GOV_ID';
        return 'SECRET_OR_TOKEN';
      }

      function getParentAcrossShadow(el) {
        if (!el) return null;
        if (el.parentElement) return el.parentElement;
        try {
          var root = el.getRootNode && el.getRootNode();
          if (root && root.host) return root.host;
        } catch (e) {}
        return null;
      }

      function isRawVisibleElement(el) {
        if (!el || el.nodeType !== 1 || !el.isConnected) return false;
        try {
          var style = window.getComputedStyle(el);
          if (!style || style.display === 'none' || style.visibility === 'hidden' || parseFloat(style.opacity || '1') <= 0.01) {
            return false;
          }
          var rect = el.getBoundingClientRect();
          return rect.width > 0.5 && rect.height > 0.5;
        } catch (e) {
          return false;
        }
      }

      function isVisuallyHiddenInput(el) {
        if (!el || el.nodeType !== 1) return false;
        if ((el.tagName || '').toLowerCase() !== 'input') return false;
        var inputType = ((el.getAttribute && el.getAttribute('type')) || el.type || '').toLowerCase();
        if (inputType === 'hidden') return false;
        if (!isRawVisibleElement(el)) return true;
        try {
          var rect = el.getBoundingClientRect();
          var style = window.getComputedStyle(el);
          if (rect.width <= 2 && rect.height <= 2) return true;
          var clip = (style.clip || '').replace(/\s+/g, '');
          if (clip === 'rect(0px,0px,0px,0px)' || clip === 'rect(0,0,0,0)') return true;
        } catch (e) {}
        return false;
      }

      function findVisibleLabelProxy(el) {
        if (!isVisuallyHiddenInput(el)) return null;
        try {
          var candidates = [];
          if (el.labels && el.labels.length) {
            for (var i = 0; i < el.labels.length; i++) {
              if (candidates.indexOf(el.labels[i]) < 0) candidates.push(el.labels[i]);
            }
          }
          var closestLabel = el.closest ? el.closest('label') : null;
          if (closestLabel && candidates.indexOf(closestLabel) < 0) {
            candidates.push(closestLabel);
          }
          if (el.id) {
            var escId = el.id.replace(/\\/g, '\\\\').replace(/"/g, '\\"');
            var root = (el.getRootNode && el.getRootNode()) || document;
            var explicit = (root && root.querySelector ? root.querySelector('label[for="' + escId + '"]') : null) ||
              document.querySelector('label[for="' + escId + '"]');
            if (explicit && candidates.indexOf(explicit) < 0) candidates.push(explicit);
          }
          for (var j = 0; j < candidates.length; j++) {
            var lbl = candidates[j];
            if (!lbl || lbl === el) continue;
            if (isRawVisibleElement(lbl)) return lbl;
            // Handle display:contents or inline <label> wrapping visible block children.
            var lblStyle = null;
            try { lblStyle = window.getComputedStyle(lbl); } catch (e) {}
            if (lblStyle && lblStyle.display !== 'none' && lblStyle.visibility !== 'hidden') {
              var kids = lbl.querySelectorAll ? lbl.querySelectorAll('*') : [];
              for (var k = 0; k < kids.length && k < 24; k++) {
                var kid = kids[k];
                if (kid && kid !== el && isRawVisibleElement(kid)) {
                  return kid;
                }
              }
            }
          }
        } catch (e) {}
        return null;
      }

      function isVisibleElement(el) {
        return isRawVisibleElement(el);
      }

      function isInteractablyVisibleElement(el) {
        return isRawVisibleElement(el) || !!findVisibleLabelProxy(el);
      }

      function isEnabledElement(el) {
        if (!el || el.nodeType !== 1) return false;
        if (el.disabled === true) return false;
        var ariaDisabled = el.getAttribute && el.getAttribute('aria-disabled');
        if (ariaDisabled === 'true') return false;
        return true;
      }

      function computeAccessibleName(el) {
        if (!el || el.nodeType !== 1) return '';
        var aria = safeStr(el.getAttribute && el.getAttribute('aria-label'), 140);
        if (aria) return aria;
        var labelledBy = el.getAttribute && el.getAttribute('aria-labelledby');
        if (labelledBy) {
          var root = el.getRootNode ? el.getRootNode() : document;
          var parts = labelledBy.trim().split(/\s+/);
          var names = [];
          for (var i = 0; i < parts.length; i++) {
            var ref = (root && root.getElementById ? root.getElementById(parts[i]) : null) || document.getElementById(parts[i]);
            if (ref) {
              var t = safeStr(ref.innerText || ref.textContent, 80);
              if (t) names.push(t);
            }
          }
          if (names.length) return safeStr(names.join(' '), 140);
        }
        var tag = (el.tagName || '').toLowerCase();
        if (tag === 'input' || tag === 'textarea' || tag === 'select') {
          if (el.labels && el.labels.length > 0) {
            var lbl = safeStr(el.labels[0].innerText || el.labels[0].textContent, 120);
            if (lbl) return lbl;
          }
          var ph = safeStr(el.getAttribute && el.getAttribute('placeholder'), 120);
          if (ph) return ph;
          var type = (el.getAttribute && (el.getAttribute('type') || '')).toLowerCase();
          if (tag === 'input' && (type === 'submit' || type === 'button' || type === 'reset')) {
            var v = safeStr(el.value, 100);
            if (v) return v;
          }
        }
        var title = safeStr(el.getAttribute && el.getAttribute('title'), 120);
        var alt = safeStr(el.getAttribute && el.getAttribute('alt'), 120);
        if (alt) return alt;
        var txt = safeStr(el.innerText || el.textContent, 140);
        if (txt) return txt;
        if (title) return title;
        return '';
      }

      function computeCategory(el) {
        if (!el || el.nodeType !== 1) return 'OTHER';
        var tag = (el.tagName || '').toLowerCase();
        var role = ((el.getAttribute && el.getAttribute('role')) || '').toLowerCase();
        var type = ((el.getAttribute && el.getAttribute('type')) || '').toLowerCase();
        if (tag === 'button' || role === 'button' || role === 'tab' || role === 'menuitem' || (tag === 'input' && (type === 'button' || type === 'submit' || type === 'reset'))) return 'BUTTON';
        if (tag === 'a' || role === 'link') return 'LINK';
        if (tag === 'select' || role === 'combobox' || role === 'listbox') return 'SELECT';
        if (tag === 'textarea') return 'TEXTAREA';
        if (tag === 'input') {
          if (type === 'checkbox') return 'CHECKBOX';
          if (type === 'radio') return 'RADIO';
          return 'INPUT';
        }
        if (role === 'checkbox' || role === 'switch') return 'CHECKBOX';
        if (role === 'radio') return 'RADIO';
        if (role === 'textbox' || role === 'searchbox' || el.isContentEditable) return 'INPUT';
        if (tag === 'form') return 'FORM';
        if (tag === 'img' || tag === 'svg') return 'IMAGE';
        if (tag === 'iframe') return 'IFRAME';
        if (tag.indexOf('-') > 0 && CUSTOM_INTERACTIVE_TAG_RE.test(tag)) {
          if (tag.indexOf('input') >= 0 || tag.indexOf('field') >= 0) return 'INPUT';
          if (tag.indexOf('select') >= 0) return 'SELECT';
          if (tag.indexOf('check') >= 0 || tag.indexOf('switch') >= 0 || tag.indexOf('toggle') >= 0) return 'CHECKBOX';
          return 'BUTTON';
        }
        if (isClickableElement(el)) return 'BUTTON';
        return 'OTHER';
      }

      function isClickableElement(el) {
        if (!el || el.nodeType !== 1) return false;
        var tag = (el.tagName || '').toLowerCase();
        if (tag === 'html' || tag === 'body') return false;
        if (tag === 'button' || tag === 'a' || tag === 'input' || tag === 'select' || tag === 'textarea' || tag === 'label' || tag === 'summary' || tag === 'option') return true;
        var role = ((el.getAttribute && el.getAttribute('role')) || '').toLowerCase();
        if (INTERACTIVE_ROLES[role]) return true;
        if (el.isContentEditable) return true;
        if (tag.indexOf('-') > 0 && CUSTOM_INTERACTIVE_TAG_RE.test(tag)) return true;
        if (el.hasAttribute && (el.hasAttribute('onclick') || el.hasAttribute('jsaction') || el.hasAttribute('data-action'))) return true;
        var tabIdx = el.getAttribute && el.getAttribute('tabindex');
        if (tabIdx !== null && tabIdx !== '' && parseInt(tabIdx, 10) >= 0) return true;
        try {
          var st = window.getComputedStyle(el);
          if (st && st.cursor === 'pointer') {
            var r = el.getBoundingClientRect();
            var vpArea = Math.max(1, (window.innerWidth || 1) * (window.innerHeight || 1));
            if (r.width > 4 && r.height > 4 && (r.width * r.height) < vpArea * 0.72) {
              return true;
            }
          }
        } catch (e) {}
        return false;
      }

      function promoteInteractive(el) {
        if (!el || el.nodeType !== 1) return el;
        var cur = el;
        var bestCursorEl = null;
        for (var depth = 0; depth < 10 && cur; depth++) {
          var tag = (cur.tagName || '').toLowerCase();
          if (tag === 'body' || tag === 'html') break;
          var role = ((cur.getAttribute && cur.getAttribute('role')) || '').toLowerCase();
          if (tag === 'input') {
            var inType = ((cur.getAttribute && cur.getAttribute('type')) || cur.type || '').toLowerCase();
            if (inType !== 'checkbox' && inType !== 'radio' && inType !== 'hidden') {
              var proxyLbl = findVisibleLabelProxy(cur);
              if (proxyLbl) return proxyLbl;
            }
            return cur;
          }
          if (
            tag === 'button' || tag === 'a' || tag === 'select' ||
            tag === 'textarea' || tag === 'summary' || tag === 'option' ||
            INTERACTIVE_ROLES[role] ||
            cur.isContentEditable ||
            (tag.indexOf('-') > 0 && CUSTOM_INTERACTIVE_TAG_RE.test(tag))
          ) {
            return cur;
          }
          if (tag === 'label') {
            var ctrl = cur.control || null;
            if (ctrl) {
              var cType = ((ctrl.getAttribute && ctrl.getAttribute('type')) || ctrl.type || '').toLowerCase();
              if (cType === 'checkbox' || cType === 'radio') return ctrl;
              if (cType === 'file' || isVisuallyHiddenInput(ctrl)) {
                return isRawVisibleElement(cur) ? cur : (findVisibleLabelProxy(ctrl) || cur);
              }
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
                var r = cur.getBoundingClientRect();
                var vpArea = Math.max(1, (window.innerWidth || 1) * (window.innerHeight || 1));
                if (r.width > 4 && r.height > 4 && (r.width * r.height) < vpArea * 0.72) {
                  bestCursorEl = cur;
                }
              }
            } catch (e) {}
          }
          cur = getParentAcrossShadow(cur);
        }
        return bestCursorEl || el;
      }

      function getShadowContext(el) {
        var hostSelectors = [];
        var shadowSteps = [];
        var root = el && el.getRootNode ? el.getRootNode() : document;
        var curRoot = root;
        var guard = 0;
        while (curRoot && curRoot.host && guard < 8) {
          guard++;
          var host = curRoot.host;
          var hSel = buildLocalCssSelector(host, host.getRootNode ? host.getRootNode() : document);
          hostSelectors.unshift(hSel);
          shadowSteps.unshift({
            hostSelector: hSel,
            hostTagName: (host.tagName || 'custom-element').toLowerCase(),
            hostElementId: host.id || null,
            shadowMode: 'open'
          });
          curRoot = host.getRootNode ? host.getRootNode() : document;
        }
        return {
          root: root || document,
          hostSelectors: hostSelectors,
          shadowSteps: shadowSteps
        };
      }

      function countMatchesInRoot(root, css) {
        try {
          return (root || document).querySelectorAll(css).length;
        } catch (e) {
          return -1;
        }
      }

      function isDynamicId(id) {
        if (!id) return true;
        if (id.length > 48) return true;
        if (/^[0-9]/.test(id)) return true;
        if (/^:r[0-9a-z]+:$/i.test(id)) return true;
        if (/[0-9a-f]{8}-[0-9a-f]{4}-/i.test(id)) return true;
        return false;
      }

      function buildLocalCssSelector(el, root) {
        var r = root || document;
        var tag = (el.tagName || 'div').toLowerCase();
        if (el.id && !isDynamicId(el.id)) {
          var idSel = '#' + cssEscapeSafe(el.id);
          if (countMatchesInRoot(r, idSel) === 1) return idSel;
        }
        var testAttrs = ['data-testid', 'data-test-id', 'data-cy', 'data-qa', 'data-automation-id', 'data-action'];
        for (var i = 0; i < testAttrs.length; i++) {
          var attr = testAttrs[i];
          var val = el.getAttribute && el.getAttribute(attr);
          if (val && val.length <= 80) {
            var s = tag + '[' + attr + '="' + val.replace(/\\/g, '\\\\').replace(/"/g, '\\"') + '"]';
            if (countMatchesInRoot(r, s) === 1) return s;
          }
        }
        var aria = el.getAttribute && el.getAttribute('aria-label');
        if (aria && aria.length <= 80) {
          var aSel = tag + '[aria-label="' + aria.replace(/\\/g, '\\\\').replace(/"/g, '\\"') + '"]';
          if (countMatchesInRoot(r, aSel) === 1) return aSel;
        }
        var nameAttr = el.getAttribute && el.getAttribute('name');
        if (nameAttr && nameAttr.length <= 80) {
          var nSel = tag + '[name="' + nameAttr.replace(/\\/g, '\\\\').replace(/"/g, '\\"') + '"]';
          if (countMatchesInRoot(r, nSel) === 1) return nSel;
        }
        var parts = [];
        var cur = el;
        var depth = 0;
        while (cur && cur.nodeType === 1 && depth < 6) {
          var cTag = (cur.tagName || 'div').toLowerCase();
          if (cur.id && !isDynamicId(cur.id)) {
            parts.unshift('#' + cssEscapeSafe(cur.id));
            var candidate = parts.join(' > ');
            if (countMatchesInRoot(r, candidate) === 1) return candidate;
            break;
          }
          var seg = cTag;
          var parent = cur.parentElement;
          if (parent) {
            var siblings = parent.children;
            var sameTagCount = 0;
            var nth = 0;
            for (var j = 0; j < siblings.length; j++) {
              if ((siblings[j].tagName || '').toLowerCase() === cTag) {
                sameTagCount++;
                if (siblings[j] === cur) nth = sameTagCount;
              }
            }
            if (sameTagCount > 1 && nth > 0) {
              seg += ':nth-of-type(' + nth + ')';
            }
          }
          parts.unshift(seg);
          var full = parts.join(' > ');
          if (countMatchesInRoot(r, full) === 1) return full;
          cur = parent;
          depth++;
        }
        return parts.join(' > ') || tag;
      }

      function buildXPath(el) {
        if (!el || el.nodeType !== 1) return '';
        if (el.id && !isDynamicId(el.id)) {
          return '//*[@id="' + el.id.replace(/"/g, '') + '"]';
        }
        var parts = [];
        var cur = el;
        var depth = 0;
        while (cur && cur.nodeType === 1 && depth < 8) {
          var tag = (cur.tagName || 'div').toLowerCase();
          var idx = 1;
          var sib = cur.previousElementSibling;
          while (sib) {
            if ((sib.tagName || '').toLowerCase() === tag) idx++;
            sib = sib.previousElementSibling;
          }
          parts.unshift(tag + '[' + idx + ']');
          cur = cur.parentElement;
          depth++;
        }
        return '/' + parts.join('/');
      }

      function buildSelectors(el, shadowCtx) {
        var root = shadowCtx.root || document;
        var shadowPath = shadowCtx.hostSelectors || [];
        var frameId = computeFrameId();
        var tag = (el.tagName || 'div').toLowerCase();
        var out = [];
        var seen = Object.create(null);

        function addSel(type, value, matchCount) {
          if (!value) return;
          var k = type + '|' + value;
          if (seen[k]) return;
          seen[k] = 1;
          out.push({
            type: type,
            value: value,
            isVerifiedUnique: matchCount === 1,
            matchCount: matchCount,
            shadowPath: shadowPath,
            frameId: frameId
          });
        }

        if (el.id && !isDynamicId(el.id)) {
          var idCss = '#' + cssEscapeSafe(el.id);
          addSel('ID', idCss, countMatchesInRoot(root, idCss));
        }

        var testAttrs = ['data-testid', 'data-test-id', 'data-cy', 'data-qa', 'data-automation-id', 'data-action'];
        for (var i = 0; i < testAttrs.length; i++) {
          var attr = testAttrs[i];
          var val = el.getAttribute && el.getAttribute(attr);
          if (val && val.length <= 80) {
            var dSel = tag + '[' + attr + '="' + val.replace(/\\/g, '\\\\').replace(/"/g, '\\"') + '"]';
            addSel('DATA_ATTRIBUTE', dSel, countMatchesInRoot(root, dSel));
          }
        }

        var nameAttr = el.getAttribute && el.getAttribute('name');
        if (nameAttr && nameAttr.length <= 80) {
          var nSel = tag + '[name="' + nameAttr.replace(/\\/g, '\\\\').replace(/"/g, '\\"') + '"]';
          addSel('NAME', nSel, countMatchesInRoot(root, nSel));
        }

        var aria = safeStr(el.getAttribute && el.getAttribute('aria-label'), 90);
        if (aria) {
          var aSel = tag + '[aria-label="' + aria.replace(/\\/g, '\\\\').replace(/"/g, '\\"') + '"]';
          addSel('ARIA', aSel, countMatchesInRoot(root, aSel));
        }

        var css = buildLocalCssSelector(el, root);
        addSel(shadowPath.length ? 'SHADOW_CSS' : 'CSS', css, countMatchesInRoot(root, css));

        var accName = computeAccessibleName(el);
        if (accName && accName.length <= 80) {
          addSel('TEXT', accName, -1);
          addSel('ACCESSIBLE_NAME', accName, -1);
        }

        if (!shadowPath.length) {
          var xp = buildXPath(el);
          if (xp) addSel('XPATH', xp, -1);
        }

        return out;
      }

      function collectStableAttrs(el) {
        var attrs = {};
        if (el && el.getAttribute) {
          for (var i = 0; i < STABLE_ATTRS.length; i++) {
            var k = STABLE_ATTRS[i];
            var v = el.getAttribute(k);
            if (v !== null && v !== '') {
              attrs[k] = safeStr(v, 140);
            }
          }
        }
        attrs['uab_frame_origin'] = computeOrigin();
        attrs['uab_frame_url'] = safePageUrl().slice(0, 200);
        return attrs;
      }

      function buildBounds(el, offsetX, offsetY) {
        var ox = typeof offsetX === 'number' && isFinite(offsetX) ? offsetX : 0;
        var oy = typeof offsetY === 'number' && isFinite(offsetY) ? offsetY : 0;
        try {
          var r = el.getBoundingClientRect();
          return {
            x: Math.round((r.left + ox) * 10) / 10,
            y: Math.round((r.top + oy) * 10) / 10,
            width: Math.round(r.width * 10) / 10,
            height: Math.round(r.height * 10) / 10,
            coordinateSpace: 'CSS_VIEWPORT'
          };
        } catch (e) {
          return { x: ox, y: oy, width: 0, height: 0, coordinateSpace: 'CSS_VIEWPORT' };
        }
      }

      function buildRecorderTarget(el) {
        var shadowCtx = getShadowContext(el);
        var frameId = computeFrameId();
        var sensitive = isSensitiveElement(el);
        var tag = (el.tagName || 'div').toLowerCase();
        var accName = computeAccessibleName(el);
        var visibleText = sensitive ? '' : safeStr(el.innerText || el.textContent, 120);
        return {
          selectors: buildSelectors(el, shadowCtx),
          tagName: tag,
          elementCategory: computeCategory(el),
          accessibleName: accName,
          sanitizedText: visibleText,
          elementId: el.id || null,
          nameAttribute: (el.getAttribute && el.getAttribute('name')) || null,
          stableAttributes: collectStableAttrs(el),
          frameId: frameId,
          framePath: ['main', frameId],
          shadowHostSelectors: shadowCtx.hostSelectors,
          isInShadowDom: shadowCtx.hostSelectors.length > 0,
          isSensitiveField: sensitive,
          bounds: buildBounds(el, 0, 0)
        };
      }

      function registerNode(el) {
        var id = FRAME_TOKEN + '_n' + (++nodeSeq);
        nodeMap[id] = el;
        return id;
      }

      function buildInspectedElementPayload(el, sessionId, offsetX, offsetY) {
        var shadowCtx = getShadowContext(el);
        var frameId = computeFrameId();
        var sensitive = isSensitiveElement(el);
        var tag = (el.tagName || 'div').toLowerCase();
        var type = (el.getAttribute && el.getAttribute('type')) || tag;
        var selectors = buildSelectors(el, shadowCtx);
        var css = buildLocalCssSelector(el, shadowCtx.root);
        var xp = shadowCtx.hostSelectors.length ? '' : buildXPath(el);
        var rawText = sensitive ? '' : safeStr(el.innerText || el.textContent, 160);
        var currentVal = null;
        if (!sensitive) {
          if (tag === 'input' || tag === 'textarea' || tag === 'select') {
            currentVal = safeStr(el.value, 160);
          } else if (el.isContentEditable) {
            currentVal = safeStr(el.innerText || el.textContent, 160);
          }
        }
        var attrs = collectStableAttrs(el);
        var clsStr = typeof el.className === 'string' ? safeStr(el.className, 160) : '';
        var clsArr = clsStr ? clsStr.split(/\s+/).filter(Boolean).slice(0, 12) : [];
        var cat = computeCategory(el);
        var nodeId = registerNode(el);
        return {
          nodeId: nodeId,
          sessionId: sessionId || '',
          tagName: tag,
          elementType: type,
          category: cat,
          isInteractive: isClickableElement(el) || cat !== 'OTHER',
          textContent: rawText,
          innerText: rawText,
          elementId: el.id || null,
          className: clsStr || null,
          classNames: clsArr,
          nameAttribute: (el.getAttribute && el.getAttribute('name')) || null,
          placeholder: (el.getAttribute && el.getAttribute('placeholder')) || null,
          titleAttribute: (el.getAttribute && el.getAttribute('title')) || null,
          ariaRole: (el.getAttribute && el.getAttribute('role')) || null,
          ariaLabel: (el.getAttribute && el.getAttribute('aria-label')) || null,
          accessibleName: computeAccessibleName(el) || null,
          currentValue: currentVal,
          href: (el.getAttribute && el.getAttribute('href')) || null,
          src: (el.getAttribute && el.getAttribute('src')) || null,
          altText: (el.getAttribute && el.getAttribute('alt')) || null,
          attributes: attrs,
          isDisabled: !isEnabledElement(el),
          isReadOnly: !!el.readOnly,
          isChecked: typeof el.checked === 'boolean' ? el.checked : null,
          isSelected: typeof el.selected === 'boolean' ? el.selected : null,
          isRequired: !!el.required,
          isVisible: isVisibleElement(el),
          isEnabled: isEnabledElement(el),
          isSensitiveField: sensitive,
          isValueRedacted: sensitive,
          cssSelector: css,
          xPath: xp,
          selectors: selectors,
          bounds: buildBounds(el, offsetX, offsetY),
          frameId: frameId,
          framePath: ['main', frameId],
          shadowSteps: shadowCtx.shadowSteps
        };
      }

      function buildHierarchySummary(el, childIndex) {
        if (!el || el.nodeType !== 1) return null;
        var tag = (el.tagName || 'div').toLowerCase();
        var acc = computeAccessibleName(el);
        var display = acc ? ('<' + tag + '> ' + acc.slice(0, 48)) : (el.id ? ('<' + tag + '#' + el.id + '>') : ('<' + tag + '>'));
        return {
          nodeId: registerNode(el),
          tagName: tag,
          elementId: el.id || null,
          displayName: display,
          childIndex: childIndex || 0
        };
      }

      function buildHierarchyFor(el) {
        var parentEl = getParentAcrossShadow(el);
        var parentSummary = parentEl && (parentEl.tagName || '').toLowerCase() !== 'html' ? buildHierarchySummary(parentEl, 0) : null;
        var children = [];
        var list = (el && el.shadowRoot && el.shadowRoot.children && el.shadowRoot.children.length)
          ? el.shadowRoot.children
          : (el && el.children ? el.children : []);
        var max = Math.min(list.length, 16);
        for (var i = 0; i < max; i++) {
          var s = buildHierarchySummary(list[i], i);
          if (s) children.push(s);
        }
        return { parent: parentSummary, children: children };
      }

      // -------------------- Recording Engine --------------------

      function isUabOverlayElement(el) {
        var cur = el;
        var d = 0;
        while (cur && cur.nodeType === 1 && d < 6) {
          var id = cur.id || '';
          if (id.indexOf('__uab_') === 0) return true;
          if (cur.hasAttribute && cur.hasAttribute('data-uab-overlay')) return true;
          cur = getParentAcrossShadow(cur);
          d++;
        }
        return false;
      }

      function targetKeyOf(el) {
        if (!el || el.nodeType !== 1) return 'document';
        var frameId = computeFrameId();
        var tag = (el.tagName || 'div').toLowerCase();
        var id = el.id || '';
        var name = (el.getAttribute && el.getAttribute('name')) || '';
        var aria = (el.getAttribute && el.getAttribute('aria-label')) || '';
        var txt = isSensitiveElement(el) ? '' : safeStr(el.innerText || el.textContent, 36);
        return frameId + '|' + tag + '|' + id + '|' + name + '|' + aria + '|' + txt;
      }

      function emitRecordedEvent(rawType, el, extra) {
        if (!recState.active || recState.paused || !recState.sessionId) return;
        if (el && isUabOverlayElement(el)) return;
        var now = Date.now();
        var targetObj = el && el.nodeType === 1 ? buildRecorderTarget(el) : {
          selectors: [],
          tagName: 'document',
          elementCategory: 'OTHER',
          accessibleName: safePageTitle(),
          sanitizedText: '',
          elementId: null,
          nameAttribute: null,
          stableAttributes: { uab_frame_origin: computeOrigin(), uab_frame_url: safePageUrl().slice(0, 200) },
          frameId: computeFrameId(),
          framePath: ['main', computeFrameId()],
          shadowHostSelectors: [],
          isInShadowDom: false,
          isSensitiveField: false,
          bounds: null
        };
        var ev = {
          eventId: FRAME_TOKEN + '_e' + (++eventSeq),
          rawEventType: rawType,
          timestampMillis: now,
          pageUrl: safePageUrl(),
          pageTitle: safePageTitle(),
          targetKey: targetKeyOf(el),
          target: targetObj,
          isSensitiveField: !!targetObj.isSensitiveField,
          isFromUabOverlay: false
        };
        if (extra) {
          for (var k in extra) {
            if (Object.prototype.hasOwnProperty.call(extra, k)) {
              ev[k] = extra[k];
            }
          }
        }
        postToNative({
          type: 'recorded_event',
          sessionId: recState.sessionId,
          frameToken: FRAME_TOKEN,
          frameId: computeFrameId(),
          origin: computeOrigin(),
          url: safePageUrl(),
          event: ev
        });
      }

      function extractEventTarget(ev) {
        try {
          if (typeof ev.composedPath === 'function') {
            var path = ev.composedPath();
            if (path && path.length) {
              for (var i = 0; i < path.length; i++) {
                if (path[i] && path[i].nodeType === 1) return path[i];
              }
            }
          }
        } catch (e) {}
        var t = ev.target;
        if (t && t.nodeType === 3) return t.parentElement;
        return t && t.nodeType === 1 ? t : null;
      }

      function recordClickForElement(el) {
        if (!el || el.nodeType !== 1 || isUabOverlayElement(el)) return;
        var promoted = promoteInteractive(el);
        var tag = (promoted.tagName || '').toLowerCase();
        var type = ((promoted.getAttribute && promoted.getAttribute('type')) || '').toLowerCase();
        if (tag === 'input' && (type === 'checkbox' || type === 'radio')) {
          return;
        }
        var key = targetKeyOf(promoted);
        var now = Date.now();
        if (now - recState.lastClickTs < 180 && recState.lastClickKey === key) {
          return;
        }
        recState.lastClickTs = now;
        recState.lastClickKey = key;
        emitRecordedEvent('click', promoted, null);
      }

      function onPointerDown(ev) {
        if (!recState.active || recState.paused) return;
        var raw = extractEventTarget(ev);
        if (!raw || isUabOverlayElement(raw)) return;
        var promoted = promoteInteractive(raw);
        if (recState.pendingPointerTimer) {
          clearTimeout(recState.pendingPointerTimer);
          recState.pendingPointerTimer = null;
        }
        var snapshotTarget = buildRecorderTarget(promoted);
        recState.pendingPointer = {
          x: ev.clientX || 0,
          y: ev.clientY || 0,
          ts: Date.now(),
          key: targetKeyOf(promoted),
          el: promoted,
          snapshotTarget: snapshotTarget
        };
      }

      function onPointerUp(ev) {
        if (!recState.active || recState.paused || !recState.pendingPointer) return;
        var p = recState.pendingPointer;
        recState.pendingPointer = null;
        var dx = Math.abs((ev.clientX || 0) - p.x);
        var dy = Math.abs((ev.clientY || 0) - p.y);
        if (dx > 18 || dy > 18 || (Date.now() - p.ts) > 1200) return;
        var tag = (p.snapshotTarget.tagName || '').toLowerCase();
        var type = (p.snapshotTarget.stableAttributes && p.snapshotTarget.stableAttributes.type || '').toLowerCase();
        if (tag === 'input' && (type === 'checkbox' || type === 'radio')) return;
        if (recState.pendingPointerTimer) clearTimeout(recState.pendingPointerTimer);
        recState.pendingPointerTimer = setTimeout(function() {
          recState.pendingPointerTimer = null;
          if (!recState.active || recState.paused) return;
          if (Date.now() - recState.lastClickTs < 240 && recState.lastClickKey === p.key) return;
          recState.lastClickTs = Date.now();
          recState.lastClickKey = p.key;
          if (p.el && p.el.isConnected) {
            emitRecordedEvent('click', p.el, null);
          } else {
            postToNative({
              type: 'recorded_event',
              sessionId: recState.sessionId,
              frameToken: FRAME_TOKEN,
              frameId: computeFrameId(),
              origin: computeOrigin(),
              url: safePageUrl(),
              event: {
                eventId: FRAME_TOKEN + '_e' + (++eventSeq),
                rawEventType: 'click',
                timestampMillis: Date.now(),
                pageUrl: safePageUrl(),
                pageTitle: safePageTitle(),
                targetKey: p.key,
                target: p.snapshotTarget,
                isSensitiveField: !!p.snapshotTarget.isSensitiveField,
                isFromUabOverlay: false
              }
            });
          }
        }, 140);
      }

      function onClick(ev) {
        if (!recState.active || recState.paused) return;
        if (recState.pendingPointerTimer) {
          clearTimeout(recState.pendingPointerTimer);
          recState.pendingPointerTimer = null;
        }
        var raw = extractEventTarget(ev);
        if (!raw) return;
        recordClickForElement(raw);
      }

      function onInput(ev) {
        if (!recState.active || recState.paused) return;
        var el = extractEventTarget(ev);
        if (!el || isUabOverlayElement(el)) return;
        var tag = (el.tagName || '').toLowerCase();
        var type = ((el.getAttribute && el.getAttribute('type')) || '').toLowerCase();
        if (tag === 'input' && (type === 'checkbox' || type === 'radio' || type === 'submit' || type === 'button')) return;
        var sensitive = isSensitiveElement(el);
        var val = '';
        if (!sensitive) {
          if (tag === 'input' || tag === 'textarea') val = String(el.value || '');
          else if (el.isContentEditable) val = String(el.innerText || el.textContent || '');
          else return;
        }
        emitRecordedEvent('input', el, {
          inputValue: sensitive ? null : val.slice(0, 1200),
          isSensitiveField: sensitive,
          isFinalizedInput: false
        });
      }

      function onChange(ev) {
        if (!recState.active || recState.paused) return;
        var el = extractEventTarget(ev);
        if (!el || isUabOverlayElement(el)) return;
        var tag = (el.tagName || '').toLowerCase();
        var type = ((el.getAttribute && el.getAttribute('type')) || '').toLowerCase();
        var sensitive = isSensitiveElement(el);
        if (tag === 'select') {
          var opt = el.options && el.selectedIndex >= 0 ? el.options[el.selectedIndex] : null;
          emitRecordedEvent('select_option', el, {
            selectedOptionValue: sensitive ? null : (opt ? String(opt.value || '') : String(el.value || '')),
            selectedOptionLabel: sensitive ? null : (opt ? safeStr(opt.text, 120) : null),
            isSensitiveField: sensitive
          });
          return;
        }
        if (tag === 'input' && type === 'checkbox') {
          emitRecordedEvent('checkbox_change', el, { checkedState: !!el.checked });
          return;
        }
        if (tag === 'input' && type === 'radio') {
          emitRecordedEvent('radio_change', el, { checkedState: !!el.checked });
          return;
        }
        if (tag === 'input' || tag === 'textarea' || el.isContentEditable) {
          var val = sensitive ? null : String(el.value !== undefined ? el.value : (el.innerText || el.textContent || '')).slice(0, 1200);
          emitRecordedEvent('text_change', el, {
            inputValue: val,
            isSensitiveField: sensitive,
            isFinalizedInput: true
          });
        }
      }

      function onSubmit(ev) {
        if (!recState.active || recState.paused) return;
        var el = extractEventTarget(ev);
        if (!el || isUabOverlayElement(el)) return;
        emitRecordedEvent('form_submit', el, {
          formAction: (el.getAttribute && el.getAttribute('action')) || null,
          formMethod: ((el.getAttribute && el.getAttribute('method')) || 'GET').toUpperCase()
        });
      }

      var RECORDABLE_KEYS = {
        Enter: 1, Tab: 1, Escape: 1, Backspace: 1, Delete: 1,
        ArrowUp: 1, ArrowDown: 1, ArrowLeft: 1, ArrowRight: 1,
        Home: 1, End: 1, PageUp: 1, PageDown: 1, Insert: 1,
        F1: 1, F2: 1, F3: 1, F4: 1, F5: 1, F6: 1, F7: 1, F8: 1, F9: 1, F10: 1, F11: 1, F12: 1
      };

      function onBeforeInput(ev) {
        if (!recState.active || recState.paused || !ev) return;
        var it = ev.inputType || '';
        var mappedKey = null;
        if (it === 'deleteContentBackward' || it === 'deleteWordBackward' || it === 'deleteSoftLineBackward' || it === 'deleteHardLineBackward') {
          mappedKey = 'Backspace';
        } else if (it === 'deleteContentForward' || it === 'deleteWordForward' || it === 'deleteSoftLineForward' || it === 'deleteHardLineForward') {
          mappedKey = 'Delete';
        } else if (it === 'insertLineBreak' || it === 'insertParagraph') {
          mappedKey = 'Enter';
        }
        if (!mappedKey) return;
        var el = extractEventTarget(ev) || document.activeElement;
        if (el && isUabOverlayElement(el)) return;
        var sig = mappedKey + '||' + targetKeyOf(el);
        var now = Date.now();
        if (now - recState.lastKeyTs < 90 && recState.lastKeySig === sig) return;
        recState.lastKeyTs = now;
        recState.lastKeySig = sig;
        emitRecordedEvent('key_press', el, {
          keyName: mappedKey,
          keyCode: mappedKey,
          keyModifiers: [],
          keyRepeatCount: 1
        });
      }

      function onKeyDown(ev) {
        if (!recState.active || recState.paused) return;
        var key = ev.key || '';
        if (!key || key === 'Shift' || key === 'Control' || key === 'Alt' || key === 'Meta' || key === 'Unidentified') return;
        var el = extractEventTarget(ev) || document.activeElement;
        if (el && isUabOverlayElement(el)) return;
        var tag = el ? (el.tagName || '').toLowerCase() : '';
        var isEditable = (tag === 'input' || tag === 'textarea' || (el && el.isContentEditable));
        var mods = [];
        if (ev.ctrlKey) mods.push('Ctrl');
        if (ev.altKey) mods.push('Alt');
        if (ev.shiftKey) mods.push('Shift');
        if (ev.metaKey) mods.push('Meta');
        var hasComboMod = ev.ctrlKey || ev.altKey || ev.metaKey;
        var shouldRecord = !!RECORDABLE_KEYS[key] || hasComboMod || (key === ' ' && !isEditable);
        if (!shouldRecord) return;
        var normalizedKey = key === ' ' ? 'Space' : key;
        var sig = normalizedKey + '|' + mods.join('+') + '|' + targetKeyOf(el);
        var now = Date.now();
        if (now - recState.lastKeyTs < 90 && recState.lastKeySig === sig) return;
        recState.lastKeyTs = now;
        recState.lastKeySig = sig;
        emitRecordedEvent('key_press', el, {
          keyName: normalizedKey,
          keyCode: ev.code || normalizedKey,
          keyModifiers: mods,
          keyRepeatCount: 1
        });
      }

      function onScroll() {
        if (!recState.active || recState.paused) return;
        var now = Date.now();
        if (now - recState.lastScrollTs < 450) return;
        var sx = Math.round(window.scrollX || 0);
        var sy = Math.round(window.scrollY || 0);
        var dx = sx - recState.lastScrollX;
        var dy = sy - recState.lastScrollY;
        if (Math.abs(dx) < 25 && Math.abs(dy) < 25) return;
        recState.lastScrollTs = now;
        recState.lastScrollX = sx;
        recState.lastScrollY = sy;
        emitRecordedEvent('scroll', null, {
          scrollX: sx,
          scrollY: sy,
          scrollDeltaX: dx,
          scrollDeltaY: dy
        });
      }

      function onFocusOut(ev) {
        if (!recState.active || recState.paused) return;
        var el = extractEventTarget(ev);
        if (!el || isUabOverlayElement(el) || !el.isContentEditable) return;
        var sensitive = isSensitiveElement(el);
        var val = sensitive ? null : String(el.innerText || el.textContent || '').slice(0, 1200);
        emitRecordedEvent('blur', el, {
          inputValue: val,
          isSensitiveField: sensitive,
          isFinalizedInput: true
        });
      }

      function onCompositionEnd(ev) {
        if (!recState.active || recState.paused) return;
        var el = extractEventTarget(ev);
        if (!el || isUabOverlayElement(el)) return;
        var tag = (el.tagName || '').toLowerCase();
        if (tag !== 'input' && tag !== 'textarea' && !el.isContentEditable) return;
        var sensitive = isSensitiveElement(el);
        var val = sensitive ? null : String(el.value !== undefined ? el.value : (el.innerText || el.textContent || '')).slice(0, 1200);
        emitRecordedEvent('input', el, {
          inputValue: val,
          isSensitiveField: sensitive,
          isFinalizedInput: false
        });
      }

      function ensureRecordingListeners() {
        if (recState.listenersAttached) return;
        recState.listenersAttached = true;
        window.addEventListener('pointerdown', onPointerDown, true);
        window.addEventListener('pointerup', onPointerUp, true);
        window.addEventListener('click', onClick, true);
        window.addEventListener('beforeinput', onBeforeInput, true);
        window.addEventListener('compositionend', onCompositionEnd, true);
        window.addEventListener('input', onInput, true);
        window.addEventListener('change', onChange, true);
        window.addEventListener('focusout', onFocusOut, true);
        window.addEventListener('submit', onSubmit, true);
        window.addEventListener('keydown', onKeyDown, true);
        window.addEventListener('scroll', onScroll, true);
      }

      // -------------------- Selector Resolution & Highlighting --------------------

      function resolveRootForShadowPath(shadowPath) {
        var root = document;
        if (!shadowPath || !shadowPath.length) return root;
        for (var i = 0; i < shadowPath.length; i++) {
          var host = null;
          try { host = root.querySelector(shadowPath[i]); } catch (e) { host = null; }
          if (!host || !host.shadowRoot) return null;
          root = host.shadowRoot;
        }
        return root;
      }

      function collectAllRoots() {
        var roots = [document];
        var queue = [document];
        var guard = 0;
        while (queue.length && guard < 250) {
          var r = queue.shift();
          var all = null;
          try { all = r.querySelectorAll('*'); } catch (e) { continue; }
          for (var i = 0; i < all.length && guard < 250; i++) {
            guard++;
            if (all[i].shadowRoot) {
              roots.push(all[i].shadowRoot);
              queue.push(all[i].shadowRoot);
            }
          }
        }
        return roots;
      }

      function queryBySelector(selectorType, selectorValue, shadowPath) {
        if (!selectorValue) return { syntaxValid: false, elements: [], error: 'Empty selector.' };
        var type = (selectorType || 'CSS').toUpperCase();
        var roots = [];
        if (shadowPath && shadowPath.length) {
          var r = resolveRootForShadowPath(shadowPath);
          if (!r) return { syntaxValid: true, elements: [], error: 'Shadow host not found.' };
          roots.push(r);
        } else {
          roots = collectAllRoots();
        }
        var found = [];
        var seen = [];
        function pushUnique(el) {
          if (!el || el.nodeType !== 1 || isUabOverlayElement(el)) return;
          if (seen.indexOf(el) >= 0) return;
          seen.push(el);
          found.push(el);
        }

        if (type === 'XPATH') {
          try {
            var snap = document.evaluate(selectorValue, document, null, XPathResult.ORDERED_NODE_SNAPSHOT_TYPE, null);
            for (var x = 0; x < snap.snapshotLength; x++) pushUnique(snap.snapshotItem(x));
            return { syntaxValid: true, elements: found, error: null };
          } catch (e) {
            return { syntaxValid: false, elements: [], error: String(e && e.message ? e.message : e) };
          }
        }

        if (type === 'TEXT' || type === 'ACCESSIBLE_NAME' || type === 'SEMANTIC') {
          var needle = safeStr(selectorValue, 120).toLowerCase();
          for (var ri = 0; ri < roots.length; ri++) {
            var nodes = null;
            try { nodes = roots[ri].querySelectorAll('*'); } catch (e) { continue; }
            for (var ni = 0; ni < nodes.length; ni++) {
              var n = nodes[ni];
              if (!isVisibleElement(n) || !isClickableElement(n)) continue;
              var acc = computeAccessibleName(n).toLowerCase();
              var txt = safeStr(n.innerText || n.textContent, 120).toLowerCase();
              if (acc === needle || txt === needle) pushUnique(n);
            }
          }
          return { syntaxValid: true, elements: found, error: null };
        }

        var css = selectorValue;
        if (type === 'ID' && css.charAt(0) !== '#') css = '#' + cssEscapeSafe(css);
        try {
          for (var ci = 0; ci < roots.length; ci++) {
            var list = roots[ci].querySelectorAll(css);
            for (var li = 0; li < list.length; li++) pushUnique(list[li]);
            if (found.length && !(shadowPath && shadowPath.length)) break;
          }
          return { syntaxValid: true, elements: found, error: null };
        } catch (e) {
          return { syntaxValid: false, elements: [], error: String(e && e.message ? e.message : e) };
        }
      }

      function clearHighlightBox() {
        try {
          var old = document.getElementById('__uab_subframe_highlight_box');
          if (old && old.parentNode) old.parentNode.removeChild(old);
        } catch (e) {}
      }

      function showHighlightBox(el) {
        clearHighlightBox();
        if (!el || !el.isConnected) return false;
        try {
          if (typeof el.scrollIntoView === 'function') {
            el.scrollIntoView({ block: 'nearest', inline: 'nearest' });
          }
          var rect = el.getBoundingClientRect();
          if (rect.width <= 0 || rect.height <= 0) return false;
          var box = document.createElement('div');
          box.id = '__uab_subframe_highlight_box';
          box.setAttribute('data-uab-overlay', 'true');
          box.style.position = 'fixed';
          box.style.left = Math.max(0, rect.left - 2) + 'px';
          box.style.top = Math.max(0, rect.top - 2) + 'px';
          box.style.width = (rect.width + 4) + 'px';
          box.style.height = (rect.height + 4) + 'px';
          box.style.border = '2.5px solid #38BDF8';
          box.style.backgroundColor = 'rgba(56, 189, 248, 0.16)';
          box.style.borderRadius = '6px';
          box.style.pointerEvents = 'none';
          box.style.zIndex = '2147483647';
          box.style.boxSizing = 'border-box';
          (document.body || document.documentElement).appendChild(box);
          return true;
        } catch (e) {
          return false;
        }
      }

      function deepElementFromPoint(x, y) {
        var el = null;
        try { el = document.elementFromPoint(x, y); } catch (e) { el = null; }
        var guard = 0;
        while (el && el.shadowRoot && typeof el.shadowRoot.elementFromPoint === 'function' && guard < 8) {
          guard++;
          var inner = null;
          try { inner = el.shadowRoot.elementFromPoint(x, y); } catch (e) { inner = null; }
          if (!inner || inner === el) break;
          el = inner;
        }
        return el;
      }

      // -------------------- Command Handlers --------------------

      function buildPageStatePayload(sessionId) {
        return {
          url: safePageUrl(),
          title: safePageTitle(),
          readyState: document.readyState || 'complete',
          documentWidth: Math.round((document.documentElement && document.documentElement.scrollWidth) || window.innerWidth || 0),
          documentHeight: Math.round((document.documentElement && document.documentElement.scrollHeight) || window.innerHeight || 0),
          viewportWidth: Math.round(window.innerWidth || 0),
          viewportHeight: Math.round(window.innerHeight || 0),
          scrollX: Math.round(window.scrollX || 0),
          scrollY: Math.round(window.scrollY || 0),
          devicePixelRatio: window.devicePixelRatio || 1,
          contentFingerprint: FRAME_TOKEN
        };
      }

      function handleInspectPoint(msg) {
        var x = typeof msg.x === 'number' ? msg.x : 0;
        var y = typeof msg.y === 'number' ? msg.y : 0;
        var ox = typeof msg.offsetX === 'number' ? msg.offsetX : 0;
        var oy = typeof msg.offsetY === 'number' ? msg.offsetY : 0;
        var hit = deepElementFromPoint(x, y);
        if (!hit || isUabOverlayElement(hit)) {
          sendReply(msg.reqId, false, null, 'No element at point inside embedded tool.');
          return;
        }
        var target = promoteInteractive(hit);
        var elemPayload = buildInspectedElementPayload(target, msg.sessionId, ox, oy);
        var hierarchy = buildHierarchyFor(target);
        var frameId = computeFrameId();
        sendReply(msg.reqId, true, {
          requestId: msg.requestId || msg.reqId,
          sessionId: msg.sessionId || '',
          mode: 'SINGLE_ELEMENT',
          pageState: buildPageStatePayload(msg.sessionId),
          elements: [elemPayload],
          frames: [{
            frameId: frameId,
            parentFrameId: 'main',
            frameUrl: safePageUrl(),
            isSameOrigin: false,
            isAccessible: true,
            elementCount: 1
          }],
          parent: hierarchy.parent,
          children: hierarchy.children,
          warnings: []
        }, null);
      }

      function handleInspectRelative(msg) {
        var base = nodeMap[msg.nodeId];
        if (!base || !base.isConnected) {
          sendReply(msg.reqId, false, null, 'Referenced embedded tool element is no longer in DOM.');
          return;
        }
        var next = null;
        if (msg.direction === 'PARENT') {
          next = getParentAcrossShadow(base);
        } else {
          var list = (base.shadowRoot && base.shadowRoot.children && base.shadowRoot.children.length)
            ? base.shadowRoot.children
            : (base.children || []);
          var idx = typeof msg.childIndex === 'number' ? msg.childIndex : 0;
          next = list[idx] || null;
        }
        if (!next || next.nodeType !== 1) {
          sendReply(msg.reqId, false, null, 'No relative element available.');
          return;
        }
        var ox = typeof msg.offsetX === 'number' ? msg.offsetX : 0;
        var oy = typeof msg.offsetY === 'number' ? msg.offsetY : 0;
        var elemPayload = buildInspectedElementPayload(next, msg.sessionId, ox, oy);
        var hierarchy = buildHierarchyFor(next);
        var frameId = computeFrameId();
        sendReply(msg.reqId, true, {
          requestId: msg.requestId || msg.reqId,
          sessionId: msg.sessionId || '',
          mode: 'SINGLE_ELEMENT',
          pageState: buildPageStatePayload(msg.sessionId),
          elements: [elemPayload],
          frames: [{
            frameId: frameId,
            parentFrameId: 'main',
            frameUrl: safePageUrl(),
            isSameOrigin: false,
            isAccessible: true,
            elementCount: 1
          }],
          parent: hierarchy.parent,
          children: hierarchy.children,
          warnings: []
        }, null);
      }

      function handleInspectDom(msg) {
        var maxEl = typeof msg.maxElements === 'number' ? Math.min(msg.maxElements, 180) : 100;
        var includeHidden = !!msg.includeHidden;
        var interactiveOnly = msg.mode === 'INTERACTIVE_ONLY';
        var roots = collectAllRoots();
        var elements = [];
        for (var ri = 0; ri < roots.length && elements.length < maxEl; ri++) {
          var all = null;
          try { all = roots[ri].querySelectorAll('*'); } catch (e) { continue; }
          for (var i = 0; i < all.length && elements.length < maxEl; i++) {
            var el = all[i];
            if (!el || el.nodeType !== 1 || isUabOverlayElement(el)) continue;
            var tag = (el.tagName || '').toLowerCase();
            if (tag === 'script' || tag === 'style' || tag === 'meta' || tag === 'link' || tag === 'head' || tag === 'noscript') continue;
            if (!includeHidden && !isVisibleElement(el)) continue;
            if (interactiveOnly && !isClickableElement(el)) continue;
            if (!interactiveOnly && !isClickableElement(el) && !safeStr(el.innerText || el.textContent, 40) && !el.id) continue;
            elements.push(buildInspectedElementPayload(el, msg.sessionId, 0, 0));
          }
        }
        var frameId = computeFrameId();
        sendReply(msg.reqId, true, {
          requestId: msg.requestId || msg.reqId,
          sessionId: msg.sessionId || '',
          mode: msg.mode || 'INTERACTIVE_ONLY',
          pageState: buildPageStatePayload(msg.sessionId),
          elements: elements,
          frames: [{
            frameId: frameId,
            parentFrameId: 'main',
            frameUrl: safePageUrl(),
            isSameOrigin: false,
            isAccessible: true,
            elementCount: elements.length
          }],
          warnings: []
        }, null);
      }

      function handleHighlight(msg) {
        var el = null;
        if (msg.nodeId && nodeMap[msg.nodeId] && nodeMap[msg.nodeId].isConnected) {
          el = nodeMap[msg.nodeId];
        } else if (msg.selectorValue) {
          var q = queryBySelector(msg.selectorType, msg.selectorValue, msg.shadowPath);
          el = q.elements[0] || null;
        }
        var ok = el ? showHighlightBox(el) : false;
        sendReply(msg.reqId, true, {
          highlighted: ok,
          reason: ok ? null : 'Target element not found inside embedded tool.'
        }, null);
      }

      function handleProbeSelectors(msg) {
        var list = Array.isArray(msg.selectors) ? msg.selectors : [];
        var results = [];
        for (var i = 0; i < list.length; i++) {
          var s = list[i];
          var q = queryBySelector(s.type, s.value, s.shadowPath);
          results.push({
            index: i,
            matchCount: q.elements.length,
            isSyntaxValid: q.syntaxValid,
            frameAvailable: true,
            error: q.error
          });
        }
        sendReply(msg.reqId, true, { results: results }, null);
      }

      function buildResolvedDetails(el, idx) {
        var proxyEl = findVisibleLabelProxy(el);
        var effectiveEl = proxyEl || el;
        var rect = effectiveEl.getBoundingClientRect();
        var vpW = Math.max(1, window.innerWidth || 1);
        var vpH = Math.max(1, window.innerHeight || 1);
        var tag = (el.tagName || 'div').toLowerCase();
        var sensitiveCat = sensitiveCategoryOf(el);
        var sensitive = !!sensitiveCat;
        var accName = computeAccessibleName(el) || (proxyEl ? computeAccessibleName(proxyEl) : '');
        var visText = sensitive ? '' : safeStr((proxyEl && (proxyEl.innerText || proxyEl.textContent)) || el.innerText || el.textContent, 140);
        var form = el.form || (el.closest ? el.closest('form') : null);
        return {
          index: idx,
          tagName: tag,
          category: computeCategory(el),
          accessibleName: accName,
          visibleText: visText,
          ariaRole: (el.getAttribute && el.getAttribute('role')) || '',
          ariaLabel: (el.getAttribute && el.getAttribute('aria-label')) || '',
          inputType: (el.getAttribute && el.getAttribute('type')) || '',
          elementId: el.id || null,
          nameAttr: (el.getAttribute && el.getAttribute('name')) || null,
          buttonValue: tag === 'button' || tag === 'input' ? (sensitive ? null : safeStr(el.value, 80)) : null,
          destinationUrl: (el.getAttribute && el.getAttribute('href')) || null,
          dataAttributes: collectStableAttrs(el),
          isSubmitControl: (tag === 'button' && ((el.getAttribute('type') || 'submit').toLowerCase() === 'submit')) || (tag === 'input' && (el.getAttribute('type') || '').toLowerCase() === 'submit'),
          formContext: form ? {
            hasForm: true,
            method: ((form.getAttribute && form.getAttribute('method')) || 'GET').toUpperCase(),
            actionUrl: (form.getAttribute && form.getAttribute('action')) || null,
            hasSensitiveFields: !!form.querySelector('input[type="password"]'),
            fieldCount: form.elements ? form.elements.length : 0,
            label: (form.getAttribute && form.getAttribute('aria-label')) || null
          } : { hasForm: false },
          containerContext: '',
          pageUrl: safePageUrl(),
          visible: isInteractablyVisibleElement(el),
          enabled: isEnabledElement(el) && (!proxyEl || isEnabledElement(proxyEl)),
          obscured: false,
          viaLabelProxy: !!proxyEl,
          sensitive: sensitive,
          sensitiveCategory: sensitiveCat,
          bounds: { x: rect.left, y: rect.top, width: rect.width, height: rect.height },
          normX: Math.max(0, Math.min(1, (rect.left + rect.width / 2) / vpW)),
          normY: Math.max(0, Math.min(1, (rect.top + rect.height / 2) / vpH))
        };
      }

      function handleInspectTarget(msg) {
        var q = queryBySelector(msg.selectorType, msg.selectorValue, msg.shadowPath);
        if (!q.syntaxValid) {
          sendReply(msg.reqId, true, {
            frameAvailable: true,
            syntaxValid: false,
            matchCount: 0,
            error: q.error || 'Invalid selector'
          }, null);
          return;
        }
        var candidates = [];
        for (var i = 0; i < Math.min(q.elements.length, 10); i++) {
          var c = q.elements[i];
          var cProxy = findVisibleLabelProxy(c);
          var cEff = cProxy || c;
          var cr = cEff.getBoundingClientRect();
          candidates.push({
            index: i,
            tagName: (c.tagName || 'div').toLowerCase(),
            category: computeCategory(c),
            accessibleName: computeAccessibleName(c) || (cProxy ? computeAccessibleName(cProxy) : ''),
            textPreview: isSensitiveElement(c) ? '' : safeStr((cProxy && (cProxy.innerText || cProxy.textContent)) || c.innerText || c.textContent, 80),
            elementId: c.id || null,
            visible: isInteractablyVisibleElement(c),
            enabled: isEnabledElement(c) && (!cProxy || isEnabledElement(cProxy)),
            bounds: { x: cr.left, y: cr.top, width: cr.width, height: cr.height }
          });
        }
        var chosenIdx = typeof msg.candidateIndex === 'number' ? msg.candidateIndex : 0;
        var chosen = q.elements[chosenIdx] || null;
        var chosenScrollTarget = chosen ? (findVisibleLabelProxy(chosen) || chosen) : null;
        if (chosenScrollTarget && msg.scrollIntoView && typeof chosenScrollTarget.scrollIntoView === 'function') {
          try { chosenScrollTarget.scrollIntoView({ block: 'center', inline: 'center' }); } catch (e) {}
        }
        sendReply(msg.reqId, true, {
          frameAvailable: true,
          syntaxValid: true,
          matchCount: q.elements.length,
          candidates: candidates,
          resolved: chosen ? buildResolvedDetails(chosen, chosenIdx) : null
        }, null);
      }

      function handleSmartScan(msg) {
        var roots = collectAllRoots();
        var candidates = [];
        var idx = 0;
        for (var ri = 0; ri < roots.length && candidates.length < 140; ri++) {
          var all = null;
          try { all = roots[ri].querySelectorAll('*'); } catch (e) { continue; }
          for (var i = 0; i < all.length && candidates.length < 140; i++) {
            var el = all[i];
            if (!el || el.nodeType !== 1 || isUabOverlayElement(el)) continue;
            if (!isClickableElement(el)) continue;
            if (!isVisibleElement(el)) continue;
            var smartIdx = idx++;
            try { el.setAttribute('data-uab-smart-idx', String(smartIdx)); } catch (e) {}
            var shadowCtx = getShadowContext(el);
            var det = buildResolvedDetails(el, smartIdx);
            var durableCss = buildLocalCssSelector(el, shadowCtx.root);
            candidates.push({
              smartIndex: smartIdx,
              smartSelector: '[data-uab-smart-idx="' + smartIdx + '"]',
              tagName: det.tagName,
              category: det.category,
              accessibleName: det.accessibleName,
              visibleText: det.visibleText,
              ariaLabel: det.ariaLabel,
              placeholder: (el.getAttribute && el.getAttribute('placeholder')) || '',
              title: (el.getAttribute && el.getAttribute('title')) || '',
              nameAttr: det.nameAttr,
              ariaRole: det.ariaRole,
              inputType: det.inputType,
              autocomplete: (el.getAttribute && el.getAttribute('autocomplete')) || '',
              testId: (el.getAttribute && (el.getAttribute('data-testid') || el.getAttribute('data-test-id'))) || null,
              dataAction: (el.getAttribute && (el.getAttribute('data-action') || el.getAttribute('jsaction'))) || null,
              hrefPath: det.destinationUrl || '',
              landmark: '',
              heading: '',
              elementId: det.elementId,
              buttonValue: det.buttonValue,
              destinationUrl: det.destinationUrl,
              isSubmitControl: det.isSubmitControl,
              formContext: det.formContext,
              containerContext: '',
              pageUrl: det.pageUrl,
              targetFingerprint: '',
              dataAttributes: det.dataAttributes,
              bounds: det.bounds,
              normX: det.normX,
              normY: det.normY,
              visible: det.visible,
              enabled: det.enabled,
              obscured: det.obscured,
              sensitive: det.sensitive,
              sensitiveCategory: det.sensitiveCategory,
              nearbyLabel: '',
              shadowPath: shadowCtx.hostSelectors,
              durableSelector: durableCss,
              durableSelectorType: shadowCtx.hostSelectors.length ? 'SHADOW_CSS' : 'CSS'
            });
          }
        }
        sendReply(msg.reqId, true, {
          smartRecognition: true,
          frameAvailable: true,
          frameId: computeFrameId(),
          smartCandidates: candidates
        }, null);
      }

      function setNativeInputValue(el, value) {
        var tag = (el.tagName || '').toLowerCase();
        var proto = tag === 'textarea'
          ? (window.HTMLTextAreaElement && window.HTMLTextAreaElement.prototype)
          : (window.HTMLInputElement && window.HTMLInputElement.prototype);
        var desc = proto ? Object.getOwnPropertyDescriptor(proto, 'value') : null;
        if (desc && typeof desc.set === 'function') {
          desc.set.call(el, value);
        } else {
          el.value = value;
        }
      }

      function handleExecuteAction(msg) {
        var actionType = (msg.actionType || '').toUpperCase();
        if (actionType === 'SCROLL') {
          var sx = typeof msg.targetX === 'number' ? msg.targetX : ((window.scrollX || 0) + (msg.deltaX || 0));
          var sy = typeof msg.targetY === 'number' ? msg.targetY : ((window.scrollY || 0) + (msg.deltaY || 0));
          window.scrollTo(sx, sy);
          sendReply(msg.reqId, true, { ok: true, message: 'Scrolled embedded tool to (' + Math.round(sx) + ', ' + Math.round(sy) + ').' }, null);
          return;
        }

        var el = null;
        if (msg.selectorValue) {
          var q = queryBySelector(msg.selectorType, msg.selectorValue, msg.shadowPath);
          var idx = typeof msg.candidateIndex === 'number' ? msg.candidateIndex : 0;
          el = q.elements[idx] || q.elements[0] || null;
        } else if (actionType === 'KEY_PRESS') {
          el = document.activeElement || document.body;
        }

        if (!el) {
          sendReply(msg.reqId, true, {
            ok: false,
            errorCategory: 'ELEMENT_NOT_FOUND',
            message: 'Target element not found inside embedded tool.'
          }, null);
          return;
        }

        var proxyEl = findVisibleLabelProxy(el);
        var interactEl = proxyEl || el;
        if (typeof interactEl.scrollIntoView === 'function') {
          try { interactEl.scrollIntoView({ block: 'center', inline: 'center' }); } catch (e) {}
        }

        if (actionType === 'CLICK') {
          if (!isEnabledElement(el) || (proxyEl && !isEnabledElement(proxyEl))) {
            sendReply(msg.reqId, true, { ok: false, errorCategory: 'ELEMENT_NOT_INTERACTABLE', message: 'Element is disabled.' }, null);
            return;
          }
          var clickTarget = (proxyEl && ((proxyEl.tagName || '').toLowerCase() !== 'label' || !proxyEl.control || proxyEl.control === el))
            ? proxyEl
            : el;
          try { if (typeof clickTarget.focus === 'function') clickTarget.focus(); } catch (e) {}
          var rect = interactEl.getBoundingClientRect();
          var cx = rect.left + rect.width / 2;
          var cy = rect.top + rect.height / 2;
          var init = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0, buttons: 1 };
          try { if (typeof PointerEvent === 'function') clickTarget.dispatchEvent(new PointerEvent('pointerdown', init)); } catch (e) {}
          try { clickTarget.dispatchEvent(new MouseEvent('mousedown', init)); } catch (e) {}
          try { if (typeof PointerEvent === 'function') clickTarget.dispatchEvent(new PointerEvent('pointerup', init)); } catch (e) {}
          try { clickTarget.dispatchEvent(new MouseEvent('mouseup', init)); } catch (e) {}
          if (typeof clickTarget.click === 'function') {
            clickTarget.click();
          } else {
            clickTarget.dispatchEvent(new MouseEvent('click', init));
          }
          sendReply(msg.reqId, true, {
            ok: true,
            eventIsTrusted: false,
            message: 'Clicked ' + (computeAccessibleName(el) || computeAccessibleName(clickTarget) || el.tagName.toLowerCase()) + ' inside embedded tool.'
          }, null);
          return;
        }

        if (actionType === 'TYPE_TEXT' || actionType === 'CLEAR') {
          if (isSensitiveElement(el)) {
            sendReply(msg.reqId, true, { ok: false, errorCategory: 'SENSITIVE_FIELD_BLOCKED', message: 'Blocked entry into sensitive field.' }, null);
            return;
          }
          var textVal = actionType === 'CLEAR' ? '' : String(msg.textValue || '');
          try { if (typeof el.focus === 'function') el.focus(); } catch (e) {}
          if (el.isContentEditable) {
            el.textContent = textVal;
            el.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
            el.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
          } else {
            setNativeInputValue(el, textVal);
            el.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
            el.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
          }
          sendReply(msg.reqId, true, { ok: true, message: 'Updated input inside embedded tool.' }, null);
          return;
        }

        if (actionType === 'SELECT_OPTION') {
          var opts = el.options || [];
          var matched = false;
          for (var oi = 0; oi < opts.length; oi++) {
            if ((msg.optionValue && opts[oi].value === msg.optionValue) || (msg.optionLabel && safeStr(opts[oi].text, 120) === msg.optionLabel)) {
              el.selectedIndex = oi;
              matched = true;
              break;
            }
          }
          if (!matched) {
            sendReply(msg.reqId, true, { ok: false, errorCategory: 'ACTION_EXECUTION_FAILED', message: 'Requested option not found.' }, null);
            return;
          }
          el.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
          el.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
          sendReply(msg.reqId, true, { ok: true, message: 'Selected option inside embedded tool.' }, null);
          return;
        }

        if (actionType === 'CHECKBOX' || actionType === 'RADIO') {
          var desired = actionType === 'RADIO' ? true : !!msg.desiredChecked;
          if (!!el.checked !== desired) {
            if (typeof el.click === 'function') el.click();
            if (!!el.checked !== desired) {
              el.checked = desired;
              el.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
              el.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
            }
          }
          sendReply(msg.reqId, true, { ok: true, message: 'Updated toggle state inside embedded tool.' }, null);
          return;
        }

        if (actionType === 'FORM_SUBMIT') {
          var form = (el.tagName || '').toLowerCase() === 'form' ? el : (el.form || (el.closest ? el.closest('form') : null));
          if (!form) {
            sendReply(msg.reqId, true, { ok: false, errorCategory: 'ACTION_EXECUTION_FAILED', message: 'No form associated with target.' }, null);
            return;
          }
          if (typeof form.requestSubmit === 'function') form.requestSubmit();
          else form.submit();
          sendReply(msg.reqId, true, { ok: true, message: 'Submitted form inside embedded tool.' }, null);
          return;
        }

        if (actionType === 'KEY_PRESS') {
          var key = msg.keyName || 'Enter';
          var code = msg.keyCode || key;
          var mods = Array.isArray(msg.modifiers) ? msg.modifiers : [];
          var rep = Math.max(1, Math.min(20, msg.repeatCount || 1));
          try { if (typeof el.focus === 'function') el.focus(); } catch (e) {}
          var keyInit = {
            key: key === 'Space' ? ' ' : key,
            code: code,
            bubbles: true,
            cancelable: true,
            composed: true,
            ctrlKey: mods.indexOf('Ctrl') >= 0,
            altKey: mods.indexOf('Alt') >= 0,
            shiftKey: mods.indexOf('Shift') >= 0,
            metaKey: mods.indexOf('Meta') >= 0
          };
          for (var r = 0; r < rep; r++) {
            el.dispatchEvent(new KeyboardEvent('keydown', keyInit));
            if (key === 'Backspace' && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA') && !isSensitiveElement(el)) {
              var cur = String(el.value || '');
              if (cur.length > 0) {
                setNativeInputValue(el, cur.slice(0, -1));
                el.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
              }
            } else if (key === 'Enter' && el.form && typeof el.form.requestSubmit === 'function') {
              try { el.form.requestSubmit(); } catch (e) {}
            } else if (key === 'Enter' && isClickableElement(el) && el.tagName !== 'INPUT' && el.tagName !== 'TEXTAREA') {
              try { if (typeof el.click === 'function') el.click(); } catch (e) {}
            }
            el.dispatchEvent(new KeyboardEvent('keyup', keyInit));
          }
          sendReply(msg.reqId, true, { ok: true, message: 'Dispatched key ' + key + ' inside embedded tool.' }, null);
          return;
        }

        sendReply(msg.reqId, true, { ok: false, errorCategory: 'VALIDATION_ERROR', message: 'Unsupported subframe action: ' + actionType }, null);
      }

      // -------------------- Incoming Native Commands --------------------

      bridge.onmessage = function(ev) {
        var msg = null;
        try {
          msg = typeof ev.data === 'string' ? JSON.parse(ev.data) : ev.data;
        } catch (e) {
          return;
        }
        if (!msg || typeof msg.cmd !== 'string') return;
        try {
          switch (msg.cmd) {
            case 'ping':
              sendHello();
              break;
            case 'record_control':
              recState.active = !!msg.active;
              recState.paused = !!msg.paused;
              recState.sessionId = msg.sessionId || '';
              if (recState.active) {
                ensureRecordingListeners();
              }
              break;
            case 'inspect_point':
              handleInspectPoint(msg);
              break;
            case 'inspect_relative':
              handleInspectRelative(msg);
              break;
            case 'inspect_dom':
              handleInspectDom(msg);
              break;
            case 'highlight':
              handleHighlight(msg);
              break;
            case 'clear_highlight':
              clearHighlightBox();
              break;
            case 'probe_selectors':
              handleProbeSelectors(msg);
              break;
            case 'inspect_target':
              handleInspectTarget(msg);
              break;
            case 'smart_scan':
              handleSmartScan(msg);
              break;
            case 'execute_action':
              handleExecuteAction(msg);
              break;
            default:
              if (msg.reqId) sendReply(msg.reqId, false, null, 'Unknown command: ' + msg.cmd);
              break;
          }
        } catch (err) {
          if (msg.reqId) sendReply(msg.reqId, false, null, String(err && err.message ? err.message : err));
        }
      };

      sendHello();
      window.addEventListener('DOMContentLoaded', sendHello, true);
      window.addEventListener('load', sendHello, true);
      window.addEventListener('pageshow', sendHello, true);
      window.addEventListener('pagehide', function() {
        postToNative({ type: 'bye', frameToken: FRAME_TOKEN });
      }, true);
    })();
  """.trimIndent()
}
