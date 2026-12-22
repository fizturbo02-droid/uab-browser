package com.uab.automation

import com.uab.inspector.DomScriptProvider

/**
 * Generates strictly scoped, parameterized JavaScript snippets executed via evaluateJavascript
 * for Milestone 5 controlled automation actions.
 *
 * Security invariants:
 * - Zero @JavascriptInterface usage.
 * - Never logs or echoes sensitive/password/payment field values back to Kotlin.
 * - Never attempts CAPTCHA, MFA, or browser security bypasses.
 */
object AutomationScriptProvider {

  private fun jsStringArray(values: List<String>): String =
    values.joinToString(prefix = "[", separator = ",", postfix = "]") { DomScriptProvider.quoteJsString(it) }

  private fun commonTargetResolverJs(): String =
    """
    function resolveDocForFrame(framePath) {
      var doc = document;
      if (!framePath || framePath.length <= 1) return { ok: true, doc: doc };
      for (var i = 1; i < framePath.length; i++) {
        var step = framePath[i];
        var m = /^iframe_(\d+)$/.exec(step || '');
        if (!m) return { ok: false, error: 'Unsupported frame path token: ' + step };
        var idx = parseInt(m[1], 10);
        var frames = doc.querySelectorAll('iframe');
        if (idx < 0 || idx >= frames.length) {
          return { ok: false, error: 'Recorded iframe index ' + idx + ' not found.' };
        }
        try {
          var childDoc = frames[idx].contentDocument;
          if (!childDoc) return { ok: false, error: 'Cross-origin or unloaded iframe at index ' + idx };
          doc = childDoc;
        } catch (e) {
          return { ok: false, error: 'Cross-origin iframe access restricted.' };
        }
      }
      return { ok: true, doc: doc };
    }

    function queryMatches(doc, type, value, shadowPath) {
      var root = doc;
      if (shadowPath && shadowPath.length > 0) {
        for (var s = 0; s < shadowPath.length; s++) {
          var host = root.querySelector(shadowPath[s]);
          if (!host || !host.shadowRoot) {
            return { ok: true, syntaxValid: true, matches: [] };
          }
          root = host.shadowRoot;
        }
      }
      try {
        if (type === 'XPATH') {
          if (root !== doc) return { ok: true, syntaxValid: true, matches: [] };
          var snap = doc.evaluate(value, doc, null, XPathResult.ORDERED_NODE_SNAPSHOT_TYPE, null);
          var list = [];
          for (var i = 0; i < snap.snapshotLength; i++) {
            var node = snap.snapshotItem(i);
            if (node && node.nodeType === 1) list.push(node);
          }
          return { ok: true, syntaxValid: true, matches: list };
        }
        var nodes = root.querySelectorAll(value);
        return { ok: true, syntaxValid: true, matches: Array.prototype.slice.call(nodes) };
      } catch (e) {
        return { ok: false, syntaxValid: false, error: String(e && e.message ? e.message : e), matches: [] };
      }
    }

    function isRawElementVisible(el) {
      if (!el || el.nodeType !== 1) return false;
      var rect = el.getBoundingClientRect();
      var style = window.getComputedStyle(el);
      if (!rect || rect.width <= 0 || rect.height <= 0) return false;
      if (style.visibility === 'hidden' || style.display === 'none') return false;
      if (parseFloat(style.opacity || '1') <= 0.01) return false;
      return true;
    }

    function isVisuallyHiddenInput(el) {
      if (!el || el.nodeType !== 1) return false;
      if ((el.tagName || '').toLowerCase() !== 'input') return false;
      var inputType = (el.getAttribute('type') || el.type || '').toLowerCase();
      if (inputType === 'hidden') return false;
      if (!isRawElementVisible(el)) return true;
      var rect = el.getBoundingClientRect();
      var style = window.getComputedStyle(el);
      if (rect.width <= 2 && rect.height <= 2) return true;
      var clip = (style.clip || '').replace(/\s+/g, '');
      if (clip === 'rect(0px,0px,0px,0px)' || clip === 'rect(0,0,0,0)') return true;
      return false;
    }

    function findVisibleLabelProxy(el, doc) {
      try {
        if (!isVisuallyHiddenInput(el)) return null;
        var d = doc || el.ownerDocument || document;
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
          var explicit = d.querySelector('label[for="' + escId + '"]');
          if (explicit && candidates.indexOf(explicit) < 0) {
            candidates.push(explicit);
          }
        }
        for (var j = 0; j < candidates.length; j++) {
          var lbl = candidates[j];
          if (!lbl || lbl === el) continue;
          if (isRawElementVisible(lbl)) {
            return lbl;
          }
          var lblStyle = null;
          try { lblStyle = window.getComputedStyle(lbl); } catch (e) {}
          if (lblStyle && lblStyle.display !== 'none' && lblStyle.visibility !== 'hidden') {
            var kids = lbl.querySelectorAll ? lbl.querySelectorAll('*') : [];
            for (var k = 0; k < kids.length && k < 24; k++) {
              var kid = kids[k];
              if (kid && kid !== el && isRawElementVisible(kid)) {
                return kid;
              }
            }
          }
        }
      } catch (e) {}
      return null;
    }

    function computeVisibilityAndObstruction(el, doc, allowLabelProxy) {
      var proxyEl = allowLabelProxy ? findVisibleLabelProxy(el, doc) : null;
      var effectiveEl = proxyEl || el;
      var rect = effectiveEl.getBoundingClientRect();
      var visible = isRawElementVisible(effectiveEl);
      var disabled = !!(
        el.disabled ||
        el.getAttribute('aria-disabled') === 'true' ||
        (proxyEl && proxyEl.getAttribute && proxyEl.getAttribute('aria-disabled') === 'true')
      );
      var obscured = false;
      var normX = null;
      var normY = null;
      if (visible && window.innerWidth > 0 && window.innerHeight > 0) {
        var cx = rect.left + rect.width / 2;
        var cy = rect.top + rect.height / 2;
        normX = Math.max(0, Math.min(1, cx / window.innerWidth));
        normY = Math.max(0, Math.min(1, cy / window.innerHeight));
        if (cx >= 0 && cy >= 0 && cx <= window.innerWidth && cy <= window.innerHeight) {
          var topEl = document.elementFromPoint(cx, cy);
          var hitsTarget = topEl && (
            topEl === el ||
            el.contains(topEl) ||
            topEl.contains(el) ||
            (proxyEl && (topEl === proxyEl || proxyEl.contains(topEl) || topEl.contains(proxyEl)))
          );
          if (topEl && !hitsTarget) {
            obscured = true;
          }
        }
      }
      return {
        visible: visible,
        enabled: !disabled,
        obscured: obscured,
        viaLabelProxy: !!proxyEl,
        bounds: { x: rect.left, y: rect.top, width: rect.width, height: rect.height },
        normX: normX,
        normY: normY
      };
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
          var escId = el.id.replace(/\\/g, '\\\\').replace(/"/g, '\\"');
          var explicit = d.querySelector('label[for="' + escId + '"]');
          if (explicit) out.push(explicit.innerText || explicit.textContent || '');
        }
        return out.join(' ').replace(/\s+/g, ' ').trim().slice(0, 140);
      } catch (e) {
        return '';
      }
    }

    function classifySensitiveElement(el, doc) {
      if (!el || el.nodeType !== 1) return null;
      var tag = (el.tagName || '').toLowerCase();
      var type = (el.getAttribute('type') || el.type || '').toLowerCase();
      var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
      if (tag === 'input' && type === 'password') return 'PASSWORD';
      if (ac.indexOf('password') >= 0) return 'PASSWORD';
      if (ac.indexOf('one-time-code') >= 0 || ac.indexOf('webauthn') >= 0) return 'OTP_OR_AUTH_CODE';
      if (ac.indexOf('cc-csc') >= 0) return 'PAYMENT_SECURITY_CODE';
      if (ac.indexOf('cc-') >= 0) return 'PAYMENT_CARD';
      var dataHints = '';
      if (el.attributes) {
        for (var i = 0; i < el.attributes.length; i++) {
          var an = (el.attributes[i].name || '').toLowerCase();
          if (an.indexOf('data-') === 0) {
            dataHints += ' ' + an + ' ' + (el.attributes[i].value || '');
          }
        }
      }
      var hint = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' +
        (el.getAttribute('placeholder') || '') + ' ' + labelTextFor(el, doc) + ' ' + dataHints).toLowerCase();
      if (/(\botp\b|\btotp\b|one[-_ ]?time|2fa|two[-_ ]?factor|\bmfa\b|auth(entication|enticator)?[-_ ]?code|verification[-_ ]?code|sms[-_ ]?code)/.test(hint)) return 'OTP_OR_AUTH_CODE';
      if (/(\bcvv2?\b|\bcvc2?\b|\bcsc\b|security[-_ ]?code|card[-_ ]?verification)/.test(hint)) return 'PAYMENT_SECURITY_CODE';
      if (/(card[-_ ]?number|cardnumber|credit[-_ ]?card|debit[-_ ]?card|cc[-_ ]?number|cc[-_ ]?exp)/.test(hint)) return 'PAYMENT_CARD';
      if (/(private[-_ ]?key|secret[-_ ]?phrase|recovery[-_ ]?(phrase|code|key|seed)|seed[-_ ]?phrase|backup[-_ ]?(phrase|code)|mnemonic|wallet[-_ ]?(seed|key))/.test(hint)) return 'PRIVATE_KEY_OR_RECOVERY_PHRASE';
      if (/(iban|swift|bic|routing[-_ ]?number|account[-_ ]?number|sort[-_ ]?code|bank[-_ ]?(account|login|pin|pass)|atm[-_ ]?pin|\bpin\b)/.test(hint)) return 'BANK_CREDENTIAL';
      if (/(access[-_ ]?token|session[-_ ]?token|refresh[-_ ]?token|auth[-_ ]?token|api[-_ ]?key|apikey|bearer|jwt|secret[-_ ]?key|client[-_ ]?secret|sessionid|csrf|\btoken\b|\bsecret\b)/.test(hint)) return 'ACCESS_OR_SESSION_TOKEN';
      if (/(password|passwd|pwd|passcode|passphrase)/.test(hint)) return 'PASSWORD';
      if (/(\bssn\b|social[-_ ]?security)/.test(hint)) return 'GENERIC_SENSITIVE';
      return null;
    }

    function isElementSensitive(el, doc) {
      return classifySensitiveElement(el, doc) !== null;
    }

    function inferCategory(el) {
      var tag = (el.tagName || '').toLowerCase();
      var type = (el.getAttribute('type') || '').toLowerCase();
      var role = (el.getAttribute('role') || '').toLowerCase();
      if (tag === 'button' || role === 'button' || (tag === 'input' && (type === 'button' || type === 'submit' || type === 'reset'))) return 'BUTTON';
      if (tag === 'a') return 'LINK';
      if (tag === 'select') return 'SELECT_DROPDOWN';
      if (tag === 'textarea') return 'TEXTAREA';
      if (tag === 'form') return 'FORM';
      if (tag === 'input') {
        if (type === 'password') return 'PASSWORD_INPUT';
        if (type === 'checkbox') return 'CHECKBOX';
        if (type === 'radio') return 'RADIO';
        return 'TEXT_INPUT';
      }
      if (el.isContentEditable) return 'TEXT_INPUT';
      return 'OTHER';
    }

    function accessibleNameOf(el, doc) {
      var aria = (el.getAttribute('aria-label') || '').trim();
      if (aria) return aria.slice(0, 120);
      var lbl = labelTextFor(el, doc);
      if (lbl) return lbl.slice(0, 120);
      var title = (el.getAttribute('title') || '').trim();
      if (title) return title.slice(0, 120);
      var tag = (el.tagName || '').toLowerCase();
      var type = (el.getAttribute('type') || '').toLowerCase();
      var isBtnInput = tag === 'input' && (type === 'button' || type === 'submit' || type === 'reset');
      var txt = isBtnInput
        ? (el.value || '')
        : ((tag === 'input' || tag === 'textarea') ? (el.getAttribute('placeholder') || '') : (el.innerText || el.textContent || ''));
      return String(txt).trim().replace(/\s+/g, ' ').slice(0, 120);
    }

    function extractSafeDataAttributes(el) {
      var out = {};
      if (!el || !el.attributes) return out;
      var count = 0;
      for (var i = 0; i < el.attributes.length && count < 10; i++) {
        var an = (el.attributes[i].name || '').toLowerCase();
        if (an.indexOf('data-') === 0) {
          if (/(token|secret|password|auth|session|cookie|key|card|cvv)/.test(an)) {
            out[an] = '[REDACTED]';
          } else {
            out[an] = String(el.attributes[i].value || '').trim().slice(0, 80);
          }
          count++;
        }
      }
      return out;
    }

    function extractContainerContext(el) {
      try {
        var parts = [];
        var cur = el ? el.parentElement : null;
        var depth = 0;
        while (cur && depth < 6 && parts.length < 3) {
          var tag = (cur.tagName || '').toLowerCase();
          var role = (cur.getAttribute('role') || '').toLowerCase();
          if (tag === 'dialog' || role === 'dialog' || role === 'alertdialog' || tag === 'form' || tag === 'fieldset' || tag === 'section' || tag === 'article') {
            var lbl = (cur.getAttribute('aria-label') || '').trim();
            if (lbl) parts.push(lbl);
            var h = cur.querySelector('h1, h2, h3, h4, legend, [role="heading"]');
            if (h) {
              var ht = (h.innerText || h.textContent || '').trim().replace(/\s+/g, ' ');
              if (ht) parts.push(ht.slice(0, 80));
            }
          }
          cur = cur.parentElement;
          depth++;
        }
        return parts.join(' | ').slice(0, 200);
      } catch (e) {
        return '';
      }
    }

    function extractFormContext(el, doc) {
      try {
        var tag = (el.tagName || '').toLowerCase();
        var form = tag === 'form' ? el : (el.form || (el.closest ? el.closest('form') : null));
        if (!form) {
          return { hasForm: false, method: null, actionUrl: null, hasSensitiveFields: false, fieldCount: 0, label: null };
        }
        var inputs = form.querySelectorAll('input, textarea, select');
        var hasSensitive = false;
        for (var i = 0; i < inputs.length; i++) {
          if (isElementSensitive(inputs[i], doc)) { hasSensitive = true; break; }
        }
        return {
          hasForm: true,
          method: (form.getAttribute('method') || 'GET').toUpperCase(),
          actionUrl: form.action || location.href || '',
          hasSensitiveFields: hasSensitive,
          fieldCount: inputs.length,
          label: (form.getAttribute('aria-label') || form.getAttribute('name') || form.id || '').trim().slice(0, 80) || null
        };
      } catch (e) {
        return { hasForm: false, method: null, actionUrl: null, hasSensitiveFields: false, fieldCount: 0, label: null };
      }
    }

    function computeTargetFingerprint(el, doc, framePath) {
      var tag = (el.tagName || '').toLowerCase();
      var type = (el.getAttribute('type') || '').toLowerCase();
      var role = (el.getAttribute('role') || '').toLowerCase();
      var id = el.id || '';
      var name = el.getAttribute('name') || '';
      var href = (tag === 'a' && el.href) ? String(el.href).split('?')[0].split('#')[0] : '';
      var form = tag === 'form' ? el : (el.form || (el.closest ? el.closest('form') : null));
      var formAct = form && form.action ? String(form.action).split('?')[0].split('#')[0] : '';
      var acc = accessibleNameOf(el, doc).slice(0, 60);
      var fp = (framePath || ['main']).join('/');
      return [fp, tag, type, role, id, name, href, formAct, acc].join('|');
    }

    function isChallengeElVisible(el, doc) {
      if (!el || el.nodeType !== 1) return false;
      try {
        var vw = window.innerWidth || (doc.documentElement && doc.documentElement.clientWidth) || 1024;
        var vh = window.innerHeight || (doc.documentElement && doc.documentElement.clientHeight) || 768;
        var rect = el.getBoundingClientRect();
        if (!rect || rect.width < 20 || rect.height < 20) return false;
        if (rect.bottom <= 0 || rect.right <= 0 || rect.left >= vw || rect.top >= vh) return false;
        var cur = el;
        var depth = 0;
        while (cur && cur.nodeType === 1 && depth < 24) {
          if (cur.hasAttribute && cur.hasAttribute('hidden')) return false;
          if ((cur.getAttribute && cur.getAttribute('aria-hidden') || '').toLowerCase() === 'true') return false;
          var st = window.getComputedStyle(cur);
          if (st) {
            if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse') return false;
            var op = parseFloat(st.opacity);
            if (!isNaN(op) && op <= 0.05) return false;
            if ((st.overflow === 'hidden' || st.overflowX === 'hidden' || st.overflowY === 'hidden') && cur !== el) {
              var pr = cur.getBoundingClientRect();
              if (pr && (pr.width <= 2 || pr.height <= 2)) return false;
            }
          }
          if (cur === doc.body || cur === doc.documentElement) break;
          cur = cur.parentElement;
          depth++;
        }
        return true;
      } catch (e) {
        return false;
      }
    }

    function isInsidePassiveBadge(el) {
      try {
        var cur = el;
        var depth = 0;
        while (cur && cur.nodeType === 1 && depth < 12) {
          var cls = (typeof cur.className === 'string' ? cur.className : '').toLowerCase();
          var id = (cur.id || '').toLowerCase();
          if (cls.indexOf('grecaptcha-badge') >= 0 || cls.indexOf('recaptcha-badge') >= 0 || id.indexOf('grecaptcha-badge') >= 0) {
            return true;
          }
          if ((cur.getAttribute && cur.getAttribute('data-size') || '').toLowerCase() === 'invisible') {
            return true;
          }
          cur = cur.parentElement;
          depth++;
        }
      } catch (e) {}
      return false;
    }

    function classifyChallengeIframe(ifr) {
      try {
        var rawSrc = ifr.getAttribute('src') || ifr.src || '';
        if (!rawSrc) return null;
        var parsed = new URL(rawSrc, location.href);
        var host = (parsed.hostname || '').toLowerCase();
        var path = (parsed.pathname || '').toLowerCase();
        var search = (parsed.search || '').toLowerCase();
        var isGoogleRecaptchaHost = host === 'google.com' || host.endsWith('.google.com') || host === 'recaptcha.net' || host.endsWith('.recaptcha.net') || host === 'gstatic.com' || host.endsWith('.gstatic.com');
        if (isGoogleRecaptchaHost && path.indexOf('/recaptcha/') >= 0) {
          if (path.indexOf('bframe') >= 0) {
            return { provider: 'recaptcha_bframe', isInvisibleParam: false };
          }
          if (path.indexOf('anchor') >= 0) {
            var invis = /[?&]size=invisible\b/.test(search) || /[?&]badge=(bottomright|bottomleft)\b/.test(search);
            return { provider: 'recaptcha_anchor', isInvisibleParam: invis };
          }
        }
        if (host === 'hcaptcha.com' || host.endsWith('.hcaptcha.com')) {
          if (path.indexOf('captcha') >= 0 || path.indexOf('challenge') >= 0 || path.indexOf('checkbox') >= 0) {
            return { provider: 'hcaptcha', isInvisibleParam: /[?&]size=invisible\b/.test(search) };
          }
        }
        if (host === 'challenges.cloudflare.com') {
          return { provider: 'turnstile', isInvisibleParam: false };
        }
        if (host === 'arkoselabs.com' || host.endsWith('.arkoselabs.com') || host === 'funcaptcha.com' || host.endsWith('.funcaptcha.com')) {
          return { provider: 'arkose', isInvisibleParam: false };
        }
        if (host === 'geetest.com' || host.endsWith('.geetest.com')) {
          return { provider: 'geetest', isInvisibleParam: false };
        }
      } catch (e) {}
      return null;
    }

    function collectChallengeSignals(doc) {
      var signals = {
        urlHost: '',
        urlPath: '',
        bodyTextLength: 0,
        hasInterstitialTitle: false,
        hasInterstitialKeywords: false,
        visibleActiveIframes: [],
        passiveBadgesCount: 0,
        visibleChallengeContainers: [],
        visibleMfaGate: false,
        ambiguousDialogs: []
      };
      try {
        signals.urlHost = (location.hostname || '').toLowerCase();
        signals.urlPath = (location.pathname || '').toLowerCase();
        var title = (doc.title || '').trim().toLowerCase().slice(0, 120);
        var bodyText = (doc.body && doc.body.innerText) ? doc.body.innerText.trim() : '';
        signals.bodyTextLength = bodyText.length;
        var bodySample = bodyText.slice(0, 1500).toLowerCase();
        signals.hasInterstitialTitle =
          /^(just a moment|attention required|verify you are human|checking your browser|one more step|robot check|sorry\.\.\.|unusual traffic)/.test(title) ||
          title.indexOf('just a moment...') >= 0 ||
          title.indexOf('attention required! | cloudflare') >= 0;
        signals.hasInterstitialKeywords =
          bodySample.indexOf('cloudflare') >= 0 ||
          bodySample.indexOf('ray id') >= 0 ||
          bodySample.indexOf('verify you are human') >= 0 ||
          bodySample.indexOf('unusual traffic from your computer') >= 0 ||
          bodySample.indexOf('checking if the site connection is secure') >= 0 ||
          bodySample.indexOf('enable javascript and cookies to continue') >= 0 ||
          bodySample.indexOf('performing security verification') >= 0;

        var iframes = doc.querySelectorAll('iframe');
        for (var i = 0; i < iframes.length; i++) {
          var ifr = iframes[i];
          var cls = classifyChallengeIframe(ifr);
          if (!cls) continue;
          var inBadge = isInsidePassiveBadge(ifr);
          var vis = isChallengeElVisible(ifr, doc);
          if (!vis || inBadge || cls.isInvisibleParam) {
            signals.passiveBadgesCount++;
            continue;
          }
          var r = ifr.getBoundingClientRect();
          signals.visibleActiveIframes.push({
            provider: cls.provider,
            width: Math.round(r.width),
            height: Math.round(r.height),
            inBadge: false,
            isInvisibleParam: false
          });
        }

        var containerSel = '.g-recaptcha, .h-captcha, .cf-turnstile, #cf-challenge-running, #challenge-running, #challenge-form, #challenge-stage';
        var containers = doc.querySelectorAll(containerSel);
        for (var c = 0; c < containers.length; c++) {
          var cel = containers[c];
          var cid = (cel.id || '').toLowerCase();
          var ccls = (typeof cel.className === 'string' ? cel.className : '').toLowerCase();
          var kind = cid === 'cf-challenge-running' ? 'cf-challenge-running'
            : cid === 'challenge-running' ? 'challenge-running'
            : (cid === 'challenge-form' || cid === 'challenge-stage') ? 'challenge-form'
            : ccls.indexOf('g-recaptcha') >= 0 ? 'g-recaptcha'
            : ccls.indexOf('h-captcha') >= 0 ? 'h-captcha'
            : 'cf-turnstile';
          var cInBadge = isInsidePassiveBadge(cel);
          var cInvis = (cel.getAttribute('data-size') || '').toLowerCase() === 'invisible';
          var cVis = isChallengeElVisible(cel, doc);
          if (!cVis || cInBadge || cInvis) {
            signals.passiveBadgesCount++;
            continue;
          }
          var cr = cel.getBoundingClientRect();
          var innerIfrs = cel.querySelectorAll('iframe');
          var hasVisIfr = false;
          for (var ii = 0; ii < innerIfrs.length; ii++) {
            if (isChallengeElVisible(innerIfrs[ii], doc)) { hasVisIfr = true; break; }
          }
          signals.visibleChallengeContainers.push({
            kind: kind,
            hasVisibleIframe: hasVisIfr,
            isInvisibleAttr: false,
            inBadge: false,
            width: Math.round(cr.width),
            height: Math.round(cr.height)
          });
        }

        var otpInputs = doc.querySelectorAll('input[autocomplete="one-time-code"]');
        for (var oi = 0; oi < otpInputs.length; oi++) {
          if (isChallengeElVisible(otpInputs[oi], doc)) {
            signals.visibleMfaGate = true;
            break;
          }
        }

        var dialogs = doc.querySelectorAll('dialog[open], [role="dialog"], [role="alertdialog"]');
        for (var di = 0; di < dialogs.length; di++) {
          var dlg = dialogs[di];
          if (!isChallengeElVisible(dlg, doc)) continue;
          var headingEl = dlg.querySelector('h1, h2, h3, [role="heading"]');
          var hText = headingEl ? (headingEl.innerText || headingEl.textContent || '').trim().toLowerCase() : '';
          if (
            hText &&
            /(verify you are human|security verification|human verification|complete verification|bot check)/.test(hText) &&
            !/security checkup|privacy|settings/.test(hText)
          ) {
            signals.ambiguousDialogs.push('VISIBLE_VERIFICATION_DIALOG');
            break;
          }
        }
      } catch (e) {}
      return signals;
    }
    """.trimIndent()

  fun buildTargetInspectScript(
    selectorType: String,
    selectorValue: String,
    framePath: List<String>,
    shadowPath: List<String>,
    candidateIndex: Int? = null,
    scrollIntoView: Boolean = false,
  ): String {
    val typeJs = DomScriptProvider.quoteJsString(selectorType)
    val valueJs = DomScriptProvider.quoteJsString(selectorValue)
    val frameJs = jsStringArray(framePath)
    val shadowJs = jsStringArray(shadowPath)
    val idxJs = candidateIndex?.toString() ?: "null"
    val scrollJs = if (scrollIntoView) "true" else "false"

    return """
      (function() {
        try {
          ${commonTargetResolverJs()}
          var frameRes = resolveDocForFrame($frameJs);
          if (!frameRes.ok) {
            return JSON.stringify({ frameAvailable: false, syntaxValid: true, matchCount: 0, error: frameRes.error });
          }
          var doc = frameRes.doc;
          var challengeSignals = collectChallengeSignals(doc);
          var q = queryMatches(doc, $typeJs, $valueJs, $shadowJs);
          if (!q.syntaxValid) {
            return JSON.stringify({ frameAvailable: true, syntaxValid: false, matchCount: 0, error: q.error });
          }
          var matches = q.matches;
          var targetIdx = $idxJs;
          if (matches.length === 0) {
            return JSON.stringify({ frameAvailable: true, syntaxValid: true, matchCount: 0, challenge: null, challengeSignals: challengeSignals });
          }
          var candidates = [];
          var limit = Math.min(matches.length, 8);
          for (var i = 0; i < limit; i++) {
            var mEl = matches[i];
            var st = computeVisibilityAndObstruction(mEl, doc, true);
            candidates.push({
              index: i,
              tagName: (mEl.tagName || '').toLowerCase(),
              category: inferCategory(mEl),
              accessibleName: accessibleNameOf(mEl, doc),
              textPreview: ((mEl.innerText || mEl.textContent || '').trim().replace(/\s+/g, ' ')).slice(0, 80),
              elementId: mEl.id || null,
              visible: st.visible,
              enabled: st.enabled,
              obscured: st.obscured,
              sensitive: isElementSensitive(mEl, doc),
              sensitiveCategory: classifySensitiveElement(mEl, doc),
              bounds: st.bounds,
              normX: st.normX,
              normY: st.normY
            });
          }
          var resolvedIdx = (targetIdx !== null && targetIdx >= 0 && targetIdx < matches.length)
            ? targetIdx
            : (matches.length === 1 ? 0 : -1);
          var resolved = null;
          if (resolvedIdx >= 0) {
            var el = matches[resolvedIdx];
            var scrollTarget = findVisibleLabelProxy(el, doc) || el;
            if ($scrollJs && scrollTarget.scrollIntoView) {
              scrollTarget.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
            }
            var state = computeVisibilityAndObstruction(el, doc, true);
            var rTag = (el.tagName || '').toLowerCase();
            var rType = (el.getAttribute('type') || '').toLowerCase();
            var rSensCat = classifySensitiveElement(el, doc);
            var rForm = extractFormContext(el, doc);
            var isBtn = rTag === 'button' || (rTag === 'input' && (rType === 'button' || rType === 'submit' || rType === 'reset'));
            var isSubmit = (rTag === 'input' && rType === 'submit') || (rTag === 'button' && (!rType || rType === 'submit') && rForm.hasForm);
            resolved = {
              index: resolvedIdx,
              tagName: rTag,
              inputType: rType,
              ariaRole: (el.getAttribute('role') || '').toLowerCase(),
              ariaLabel: (el.getAttribute('aria-label') || '').trim().slice(0, 120),
              category: inferCategory(el),
              accessibleName: accessibleNameOf(el, doc),
              visibleText: (rTag === 'input' || rTag === 'textarea') ? '' : ((el.innerText || el.textContent || '').trim().replace(/\s+/g, ' ')).slice(0, 140),
              buttonValue: (isBtn && !rSensCat) ? String(el.value || '').trim().slice(0, 80) : null,
              destinationUrl: (rTag === 'a' && el.href) ? String(el.href) : (el.getAttribute('formaction') || null),
              elementId: el.id || null,
              nameAttr: el.getAttribute('name') || null,
              dataAttributes: extractSafeDataAttributes(el),
              isSubmitControl: isSubmit,
              formContext: rForm,
              containerContext: extractContainerContext(el),
              pageUrl: location.href || '',
              targetFingerprint: computeTargetFingerprint(el, doc, $frameJs),
              visible: state.visible,
              enabled: state.enabled,
              obscured: state.obscured,
              sensitive: rSensCat !== null,
              sensitiveCategory: rSensCat,
              bounds: state.bounds,
              normX: state.normX,
              normY: state.normY
            };
          }
          return JSON.stringify({
            frameAvailable: true,
            syntaxValid: true,
            matchCount: matches.length,
            challenge: null,
            challengeSignals: challengeSignals,
            resolved: resolved,
            candidates: candidates
          });
        } catch (err) {
          return JSON.stringify({ frameAvailable: true, syntaxValid: true, matchCount: 0, error: String(err && err.message ? err.message : err) });
        }
      })();
    """.trimIndent()
  }

  fun buildControlledClickScript(
    selectorType: String,
    selectorValue: String,
    framePath: List<String>,
    shadowPath: List<String>,
    candidateIndex: Int,
  ): String {
    val typeJs = DomScriptProvider.quoteJsString(selectorType)
    val valueJs = DomScriptProvider.quoteJsString(selectorValue)
    val frameJs = jsStringArray(framePath)
    val shadowJs = jsStringArray(shadowPath)

    return """
      (function() {
        try {
          ${commonTargetResolverJs()}
          var frameRes = resolveDocForFrame($frameJs);
          if (!frameRes.ok) return JSON.stringify({ ok: false, errorCategory: 'FRAME_UNAVAILABLE', message: frameRes.error });
          var q = queryMatches(frameRes.doc, $typeJs, $valueJs, $shadowJs);
          if (!q.syntaxValid) return JSON.stringify({ ok: false, errorCategory: 'SELECTOR_INVALID', message: q.error });
          if ($candidateIndex < 0 || $candidateIndex >= q.matches.length) {
            return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_FOUND', message: 'Target element disappeared before click.' });
          }
          var el = q.matches[$candidateIndex];
          var proxyEl = findVisibleLabelProxy(el, frameRes.doc);
          var interactEl = (proxyEl && (!proxyEl.control || proxyEl.control === el)) ? proxyEl : el;
          var scrollTarget = proxyEl || el;
          if (scrollTarget.scrollIntoView) scrollTarget.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
          var st = computeVisibilityAndObstruction(el, frameRes.doc, true);
          if (!st.visible) return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_INTERACTABLE', message: 'Target element is not visible.' });
          if (!st.enabled) return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_INTERACTABLE', message: 'Target element is disabled.' });
          var beforeUrl = location.href;
          var beforeChecked = typeof el.checked === 'boolean' ? el.checked : null;
          var beforeExpanded = el.getAttribute ? el.getAttribute('aria-expanded') : null;
          var observedClick = false;
          var observedTrusted = null;
          var onClickObs = function(ev) {
            if (ev && (
              ev.target === el ||
              (el.contains && el.contains(ev.target)) ||
              (proxyEl && (ev.target === proxyEl || (proxyEl.contains && proxyEl.contains(ev.target))))
            )) {
              observedClick = true;
              if (typeof ev.isTrusted === 'boolean') observedTrusted = ev.isTrusted;
            }
          };
          frameRes.doc.addEventListener('click', onClickObs, true);
          try {
            if (interactEl.focus) interactEl.focus();
            interactEl.dispatchEvent(new MouseEvent('mouseover', { bubbles: true, cancelable: true }));
            interactEl.dispatchEvent(new MouseEvent('mousedown', { bubbles: true, cancelable: true }));
            interactEl.dispatchEvent(new MouseEvent('mouseup', { bubbles: true, cancelable: true }));
            interactEl.click();
          } finally {
            frameRes.doc.removeEventListener('click', onClickObs, true);
          }
          var afterChecked = typeof el.checked === 'boolean' ? el.checked : null;
          var afterExpanded = el.getAttribute ? el.getAttribute('aria-expanded') : null;
          var focused = frameRes.doc.activeElement === el;
          var urlChanged = location.href !== beforeUrl;
          var stateChanged = (beforeChecked !== afterChecked) || (beforeExpanded !== afterExpanded);
          var verified = observedClick || urlChanged || stateChanged || focused;
          var userAct = (typeof navigator !== 'undefined' && navigator.userActivation) ? !!navigator.userActivation.isActive : null;
          return JSON.stringify({
            ok: verified,
            verified: verified,
            errorCategory: verified ? null : 'VERIFICATION_FAILED',
            mechanism: 'SYNTHETIC_DOM_EVENT',
            method: 'CONTROLLED_DOM_CLICK',
            reachedTarget: observedClick,
            eventIsTrusted: observedTrusted,
            userActivationActive: userAct,
            focused: focused,
            urlChanged: urlChanged,
            checkedChanged: beforeChecked !== afterChecked,
            message: verified
              ? 'Synthetic DOM click dispatched (isTrusted=' + String(observedTrusted) + ') and verified.'
              : 'Synthetic DOM click did not reach target or produce an observable effect.'
          });
        } catch (err) {
          return JSON.stringify({ ok: false, errorCategory: 'ACTION_EXECUTION_FAILED', message: String(err && err.message ? err.message : err) });
        }
      })();
    """.trimIndent()
  }

  /**
   * Installs a short-lived DOM observer before dispatching an Android MotionEvent tap so we can
   * verify whether the touch reached the target element, whether a click handler fired, and what
   * Event.isTrusted / navigator.userActivation reported without assuming MotionEvent == trusted activation.
   */
  fun buildInstallClickProbeScript(
    probeId: String,
    selectorType: String,
    selectorValue: String,
    framePath: List<String>,
    shadowPath: List<String>,
    candidateIndex: Int,
  ): String {
    val probeJs = DomScriptProvider.quoteJsString(probeId)
    val typeJs = DomScriptProvider.quoteJsString(selectorType)
    val valueJs = DomScriptProvider.quoteJsString(selectorValue)
    val frameJs = jsStringArray(framePath)
    val shadowJs = jsStringArray(shadowPath)

    return """
      (function() {
        try {
          ${commonTargetResolverJs()}
          if (window.__uabClickProbe && typeof window.__uabClickProbe.cleanup === 'function') {
            window.__uabClickProbe.cleanup();
          }
          var frameRes = resolveDocForFrame($frameJs);
          if (!frameRes.ok) return JSON.stringify({ ok: false, probeInstalled: false });
          var doc = frameRes.doc;
          var q = queryMatches(doc, $typeJs, $valueJs, $shadowJs);
          if (!q.syntaxValid || $candidateIndex < 0 || $candidateIndex >= q.matches.length) {
            return JSON.stringify({ ok: false, probeInstalled: false });
          }
          var el = q.matches[$candidateIndex];
          var proxyEl = findVisibleLabelProxy(el, doc);
          var state = {
            probeId: $probeJs,
            reachedTarget: false,
            clickEventCount: 0,
            pointerEventCount: 0,
            clickIsTrusted: null,
            pointerIsTrusted: null,
            userActivationActive: null,
            beforeUrl: location.href || '',
            beforeChecked: typeof el.checked === 'boolean' ? el.checked : null,
            beforeExpanded: el.getAttribute ? el.getAttribute('aria-expanded') : null,
            targetEl: el
          };
          var matchesEl = function(t) {
            if (!t) return false;
            return t === el ||
              (el.contains && el.contains(t)) ||
              (t.contains && t.contains(el)) ||
              (proxyEl && (t === proxyEl || (proxyEl.contains && proxyEl.contains(t)) || (t.contains && t.contains(proxyEl))));
          };
          var onClick = function(ev) {
            if (matchesEl(ev && ev.target)) {
              state.reachedTarget = true;
              state.clickEventCount++;
              if (typeof ev.isTrusted === 'boolean') {
                state.clickIsTrusted = (state.clickIsTrusted === true) || ev.isTrusted;
              }
              if (typeof navigator !== 'undefined' && navigator.userActivation) {
                state.userActivationActive = !!navigator.userActivation.isActive;
              }
            }
          };
          var onPointer = function(ev) {
            if (matchesEl(ev && ev.target)) {
              state.reachedTarget = true;
              state.pointerEventCount++;
              if (typeof ev.isTrusted === 'boolean') {
                state.pointerIsTrusted = (state.pointerIsTrusted === true) || ev.isTrusted;
              }
            }
          };
          doc.addEventListener('click', onClick, true);
          doc.addEventListener('pointerdown', onPointer, true);
          doc.addEventListener('mousedown', onPointer, true);
          doc.addEventListener('touchstart', onPointer, true);
          window.__uabClickProbe = {
            state: state,
            cleanup: function() {
              try {
                doc.removeEventListener('click', onClick, true);
                doc.removeEventListener('pointerdown', onPointer, true);
                doc.removeEventListener('mousedown', onPointer, true);
                doc.removeEventListener('touchstart', onPointer, true);
              } catch (e) {}
              window.__uabClickProbe = null;
            }
          };
          return JSON.stringify({ ok: true, probeInstalled: true, probeId: $probeJs });
        } catch (err) {
          return JSON.stringify({ ok: false, probeInstalled: false });
        }
      })();
    """.trimIndent()
  }

  fun buildReadClickProbeScript(probeId: String): String {
    val probeJs = DomScriptProvider.quoteJsString(probeId)
    return """
      (function() {
        try {
          var p = window.__uabClickProbe;
          if (!p || !p.state || p.state.probeId !== $probeJs) {
            return JSON.stringify({ ok: true, probeInstalled: false });
          }
          var s = p.state;
          var el = s.targetEl;
          var afterChecked = el && typeof el.checked === 'boolean' ? el.checked : null;
          var afterExpanded = el && el.getAttribute ? el.getAttribute('aria-expanded') : null;
          var focused = !!(el && document.activeElement === el);
          var urlChanged = (location.href || '') !== s.beforeUrl;
          var stateChanged = (s.beforeChecked !== afterChecked) || (s.beforeExpanded !== afterExpanded);
          var userAct = s.userActivationActive !== null
            ? s.userActivationActive
            : ((typeof navigator !== 'undefined' && navigator.userActivation) ? !!navigator.userActivation.isActive : null);
          p.cleanup();
          return JSON.stringify({
            ok: true,
            probeInstalled: true,
            reachedTarget: !!s.reachedTarget,
            clickEventCount: s.clickEventCount,
            pointerEventCount: s.pointerEventCount,
            clickIsTrusted: s.clickIsTrusted,
            pointerIsTrusted: s.pointerIsTrusted,
            userActivationActive: userAct,
            urlChanged: urlChanged,
            stateChanged: stateChanged,
            focused: focused
          });
        } catch (err) {
          return JSON.stringify({ ok: false, probeInstalled: false });
        }
      })();
    """.trimIndent()
  }

  fun buildControlledTextEntryScript(
    selectorType: String,
    selectorValue: String,
    framePath: List<String>,
    shadowPath: List<String>,
    candidateIndex: Int,
    textValue: String,
  ): String {
    val typeJs = DomScriptProvider.quoteJsString(selectorType)
    val valueJs = DomScriptProvider.quoteJsString(selectorValue)
    val frameJs = jsStringArray(framePath)
    val shadowJs = jsStringArray(shadowPath)
    val textJs = DomScriptProvider.quoteJsString(textValue)

    return """
      (function() {
        try {
          ${commonTargetResolverJs()}
          var frameRes = resolveDocForFrame($frameJs);
          if (!frameRes.ok) return JSON.stringify({ ok: false, errorCategory: 'FRAME_UNAVAILABLE', message: frameRes.error });
          var q = queryMatches(frameRes.doc, $typeJs, $valueJs, $shadowJs);
          if (!q.syntaxValid) return JSON.stringify({ ok: false, errorCategory: 'SELECTOR_INVALID', message: q.error });
          if ($candidateIndex < 0 || $candidateIndex >= q.matches.length) {
            return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_FOUND', message: 'Text field disappeared before entry.' });
          }
          var el = q.matches[$candidateIndex];
          var tag = (el.tagName || '').toLowerCase();
          var editable = (tag === 'input' || tag === 'textarea' || el.isContentEditable) && !el.readOnly;
          if (!editable) return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_INTERACTABLE', message: 'Target element is not an editable text field.' });
          var sensitiveCat = classifySensitiveElement(el, frameRes.doc);
          if (sensitiveCat !== null) {
            return JSON.stringify({ ok: false, errorCategory: 'SENSITIVE_FIELD_BLOCKED', sensitiveCategory: sensitiveCat, message: 'Refused to enter text into a protected sensitive field (' + sensitiveCat + ').' });
          }
          if (el.scrollIntoView) el.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
          var st = computeVisibilityAndObstruction(el);
          if (!st.visible || !st.enabled) {
            return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_INTERACTABLE', message: 'Target text field is hidden or disabled.' });
          }
          if (el.focus) el.focus();
          var targetVal = $textJs;
          if (el.isContentEditable) {
            el.textContent = targetVal;
          } else {
            var proto = tag === 'textarea' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
            var desc = Object.getOwnPropertyDescriptor(proto, 'value');
            if (desc && desc.set) {
              desc.set.call(el, targetVal);
            } else {
              el.value = targetVal;
            }
          }
          el.dispatchEvent(new Event('input', { bubbles: true, cancelable: true }));
          el.dispatchEvent(new Event('change', { bubbles: true, cancelable: true }));
          var actual = el.isContentEditable ? (el.textContent || '') : (el.value || '');
          var verified = actual === targetVal;
          return JSON.stringify({
            ok: verified,
            verified: verified,
            errorCategory: verified ? null : 'VERIFICATION_FAILED',
            resultingLength: actual.length,
            message: verified ? ('Entered text (' + actual.length + ' chars) and verified field state.') : 'Field value did not match expected input after entry.'
          });
        } catch (err) {
          return JSON.stringify({ ok: false, errorCategory: 'ACTION_EXECUTION_FAILED', message: String(err && err.message ? err.message : err) });
        }
      })();
    """.trimIndent()
  }

  fun buildControlledSelectOptionScript(
    selectorType: String,
    selectorValue: String,
    framePath: List<String>,
    shadowPath: List<String>,
    candidateIndex: Int,
    optionValue: String?,
    optionLabel: String?,
  ): String {
    val typeJs = DomScriptProvider.quoteJsString(selectorType)
    val valueJs = DomScriptProvider.quoteJsString(selectorValue)
    val frameJs = jsStringArray(framePath)
    val shadowJs = jsStringArray(shadowPath)
    val optValJs = optionValue?.let(DomScriptProvider::quoteJsString) ?: "null"
    val optLabelJs = optionLabel?.let(DomScriptProvider::quoteJsString) ?: "null"

    return """
      (function() {
        try {
          ${commonTargetResolverJs()}
          var frameRes = resolveDocForFrame($frameJs);
          if (!frameRes.ok) return JSON.stringify({ ok: false, errorCategory: 'FRAME_UNAVAILABLE', message: frameRes.error });
          var q = queryMatches(frameRes.doc, $typeJs, $valueJs, $shadowJs);
          if (!q.syntaxValid) return JSON.stringify({ ok: false, errorCategory: 'SELECTOR_INVALID', message: q.error });
          if ($candidateIndex < 0 || $candidateIndex >= q.matches.length) {
            return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_FOUND', message: 'Select element not found.' });
          }
          var el = q.matches[$candidateIndex];
          if ((el.tagName || '').toLowerCase() !== 'select') {
            return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_INTERACTABLE', message: 'Target element is not a <select> dropdown.' });
          }
          if (el.disabled) return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_INTERACTABLE', message: 'Select element is disabled.' });
          var desiredVal = $optValJs;
          var desiredLabel = $optLabelJs;
          var matched = [];
          for (var i = 0; i < el.options.length; i++) {
            var opt = el.options[i];
            if (opt.disabled) continue;
            if (desiredVal !== null && opt.value === desiredVal) {
              matched.push(i);
            }
          }
          if (matched.length === 0 && desiredLabel !== null) {
            var normLabel = desiredLabel.trim().toLowerCase();
            for (var j = 0; j < el.options.length; j++) {
              var opt2 = el.options[j];
              if (opt2.disabled) continue;
              if ((opt2.text || '').trim().toLowerCase() === normLabel) {
                matched.push(j);
              }
            }
          }
          if (matched.length === 0) {
            return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_FOUND', message: 'Recorded option was not found in <select> options.' });
          }
          if (matched.length > 1) {
            return JSON.stringify({ ok: false, errorCategory: 'AMBIGUOUS_TARGET', message: 'Multiple matching <option> entries found; refusing ambiguous selection.' });
          }
          var idx = matched[0];
          el.selectedIndex = idx;
          el.value = el.options[idx].value;
          el.dispatchEvent(new Event('input', { bubbles: true }));
          el.dispatchEvent(new Event('change', { bubbles: true }));
          var verified = el.selectedIndex === idx;
          return JSON.stringify({
            ok: verified,
            verified: verified,
            errorCategory: verified ? null : 'VERIFICATION_FAILED',
            selectedLabel: (el.options[idx].text || '').trim().slice(0, 80),
            message: verified ? ('Selected option \"' + (el.options[idx].text || '').trim().slice(0, 60) + '\" and verified.') : 'Option selection could not be verified.'
          });
        } catch (err) {
          return JSON.stringify({ ok: false, errorCategory: 'ACTION_EXECUTION_FAILED', message: String(err && err.message ? err.message : err) });
        }
      })();
    """.trimIndent()
  }

  fun buildControlledCheckboxScript(
    selectorType: String,
    selectorValue: String,
    framePath: List<String>,
    shadowPath: List<String>,
    candidateIndex: Int,
    desiredChecked: Boolean,
  ): String {
    val typeJs = DomScriptProvider.quoteJsString(selectorType)
    val valueJs = DomScriptProvider.quoteJsString(selectorValue)
    val frameJs = jsStringArray(framePath)
    val shadowJs = jsStringArray(shadowPath)
    val desiredJs = if (desiredChecked) "true" else "false"

    return """
      (function() {
        try {
          ${commonTargetResolverJs()}
          var frameRes = resolveDocForFrame($frameJs);
          if (!frameRes.ok) return JSON.stringify({ ok: false, errorCategory: 'FRAME_UNAVAILABLE', message: frameRes.error });
          var q = queryMatches(frameRes.doc, $typeJs, $valueJs, $shadowJs);
          if (!q.syntaxValid) return JSON.stringify({ ok: false, errorCategory: 'SELECTOR_INVALID', message: q.error });
          if ($candidateIndex < 0 || $candidateIndex >= q.matches.length) {
            return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_FOUND', message: 'Checkbox not found.' });
          }
          var el = q.matches[$candidateIndex];
          var isCheckbox = ((el.tagName || '').toLowerCase() === 'input' && (el.type || '').toLowerCase() === 'checkbox') ||
            (el.getAttribute('role') || '').toLowerCase() === 'checkbox';
          if (!isCheckbox) return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_INTERACTABLE', message: 'Target is not a checkbox.' });
          if (el.disabled) return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_INTERACTABLE', message: 'Checkbox is disabled.' });
          var current = typeof el.checked === 'boolean' ? el.checked : (el.getAttribute('aria-checked') === 'true');
          if (current === $desiredJs) {
            return JSON.stringify({ ok: true, verified: true, alreadyMatched: true, message: 'Checkbox already in desired state (' + current + '); no toggle needed.' });
          }
          if (el.scrollIntoView) el.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
          el.click();
          var after = typeof el.checked === 'boolean' ? el.checked : (el.getAttribute('aria-checked') === 'true');
          if (after !== $desiredJs && typeof el.checked === 'boolean') {
            el.checked = $desiredJs;
            el.dispatchEvent(new Event('input', { bubbles: true }));
            el.dispatchEvent(new Event('change', { bubbles: true }));
            after = el.checked;
          }
          var verified = after === $desiredJs;
          return JSON.stringify({
            ok: verified,
            verified: verified,
            errorCategory: verified ? null : 'VERIFICATION_FAILED',
            message: verified ? ('Checkbox updated to ' + after + ' and verified.') : 'Checkbox state failed verification.'
          });
        } catch (err) {
          return JSON.stringify({ ok: false, errorCategory: 'ACTION_EXECUTION_FAILED', message: String(err && err.message ? err.message : err) });
        }
      })();
    """.trimIndent()
  }

  fun buildControlledRadioScript(
    selectorType: String,
    selectorValue: String,
    framePath: List<String>,
    shadowPath: List<String>,
    candidateIndex: Int,
    expectedGroupName: String?,
  ): String {
    val typeJs = DomScriptProvider.quoteJsString(selectorType)
    val valueJs = DomScriptProvider.quoteJsString(selectorValue)
    val frameJs = jsStringArray(framePath)
    val shadowJs = jsStringArray(shadowPath)
    val groupJs = expectedGroupName?.let(DomScriptProvider::quoteJsString) ?: "null"

    return """
      (function() {
        try {
          ${commonTargetResolverJs()}
          var frameRes = resolveDocForFrame($frameJs);
          if (!frameRes.ok) return JSON.stringify({ ok: false, errorCategory: 'FRAME_UNAVAILABLE', message: frameRes.error });
          var q = queryMatches(frameRes.doc, $typeJs, $valueJs, $shadowJs);
          if (!q.syntaxValid) return JSON.stringify({ ok: false, errorCategory: 'SELECTOR_INVALID', message: q.error });
          if ($candidateIndex < 0 || $candidateIndex >= q.matches.length) {
            return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_FOUND', message: 'Radio input not found.' });
          }
          var el = q.matches[$candidateIndex];
          if ((el.tagName || '').toLowerCase() !== 'input' || (el.type || '').toLowerCase() !== 'radio') {
            return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_INTERACTABLE', message: 'Target is not a radio input.' });
          }
          if (el.disabled) return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_INTERACTABLE', message: 'Radio option is disabled.' });
          var expectedGroup = $groupJs;
          if (expectedGroup && el.name && el.name !== expectedGroup) {
            return JSON.stringify({ ok: false, errorCategory: 'VERIFICATION_FAILED', message: 'Radio group mismatch (expected ' + expectedGroup + ', found ' + el.name + ').' });
          }
          if (el.checked) {
            return JSON.stringify({ ok: true, verified: true, alreadyMatched: true, message: 'Radio option already selected; no change needed.' });
          }
          if (el.scrollIntoView) el.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
          el.click();
          if (!el.checked) {
            el.checked = true;
            el.dispatchEvent(new Event('input', { bubbles: true }));
            el.dispatchEvent(new Event('change', { bubbles: true }));
          }
          return JSON.stringify({
            ok: !!el.checked,
            verified: !!el.checked,
            errorCategory: el.checked ? null : 'VERIFICATION_FAILED',
            message: el.checked ? 'Radio option selected and verified.' : 'Radio option failed selection verification.'
          });
        } catch (err) {
          return JSON.stringify({ ok: false, errorCategory: 'ACTION_EXECUTION_FAILED', message: String(err && err.message ? err.message : err) });
        }
      })();
    """.trimIndent()
  }

  fun buildControlledScrollScript(
    selectorType: String?,
    selectorValue: String?,
    framePath: List<String>,
    shadowPath: List<String>,
    deltaX: Float?,
    deltaY: Float?,
    targetX: Float?,
    targetY: Float?,
  ): String {
    val typeJs = selectorType?.let(DomScriptProvider::quoteJsString) ?: "null"
    val valueJs = selectorValue?.let(DomScriptProvider::quoteJsString) ?: "null"
    val frameJs = jsStringArray(framePath)
    val shadowJs = jsStringArray(shadowPath)
    val dxJs = deltaX?.toString() ?: "null"
    val dyJs = deltaY?.toString() ?: "null"
    val txJs = targetX?.toString() ?: "null"
    val tyJs = targetY?.toString() ?: "null"

    return """
      (function() {
        try {
          ${commonTargetResolverJs()}
          var beforeX = window.scrollX || 0;
          var beforeY = window.scrollY || 0;
          var mode = 'POSITION';
          if ($typeJs !== null && $valueJs !== null) {
            var frameRes = resolveDocForFrame($frameJs);
            if (frameRes.ok) {
              var q = queryMatches(frameRes.doc, $typeJs, $valueJs, $shadowJs);
              if (q.syntaxValid && q.matches.length === 1 && q.matches[0].scrollIntoView) {
                q.matches[0].scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
                mode = 'TARGET';
              }
            }
          }
          if (mode !== 'TARGET') {
            if ($txJs !== null || $tyJs !== null) {
              window.scrollTo({ left: $txJs !== null ? $txJs : beforeX, top: $tyJs !== null ? $tyJs : beforeY, behavior: 'instant' });
              mode = 'POSITION';
            } else {
              window.scrollBy({ left: $dxJs || 0, top: $dyJs || 0, behavior: 'instant' });
              mode = 'DELTA';
            }
          }
          var afterX = window.scrollX || 0;
          var afterY = window.scrollY || 0;
          return JSON.stringify({
            ok: true,
            verified: true,
            mode: mode,
            beforeX: beforeX,
            beforeY: beforeY,
            afterX: afterX,
            afterY: afterY,
            message: 'Applied scroll (' + mode + ') to (' + Math.round(afterX) + ', ' + Math.round(afterY) + ').'
          });
        } catch (err) {
          return JSON.stringify({ ok: false, errorCategory: 'ACTION_EXECUTION_FAILED', message: String(err && err.message ? err.message : err) });
        }
      })();
    """.trimIndent()
  }

  fun buildControlledKeyPressScript(
    selectorType: String?,
    selectorValue: String?,
    framePath: List<String>,
    shadowPath: List<String>,
    candidateIndex: Int,
    keyName: String,
    keyCode: String,
    modifiers: List<String>,
    repeatCount: Int = 1,
  ): String {
    val typeJs = selectorType?.let(DomScriptProvider::quoteJsString) ?: "null"
    val valueJs = selectorValue?.let(DomScriptProvider::quoteJsString) ?: "null"
    val frameJs = jsStringArray(framePath)
    val shadowJs = jsStringArray(shadowPath)
    val keyJs = DomScriptProvider.quoteJsString(keyName)
    val codeJs = DomScriptProvider.quoteJsString(keyCode)
    val modsJs = jsStringArray(modifiers)
    val safeRepeat = repeatCount.coerceIn(1, 50)

    return """
      (function() {
        try {
          ${commonTargetResolverJs()}
          var frameRes = resolveDocForFrame($frameJs);
          if (!frameRes.ok) return JSON.stringify({ ok: false, errorCategory: 'FRAME_UNAVAILABLE', message: frameRes.error });
          var doc = frameRes.doc;
          var el = null;
          var targetMode = 'ACTIVE_ELEMENT';
          if ($typeJs !== null && $valueJs !== null) {
            var q = queryMatches(doc, $typeJs, $valueJs, $shadowJs);
            if (!q.syntaxValid) return JSON.stringify({ ok: false, errorCategory: 'SELECTOR_INVALID', message: q.error });
            if ($candidateIndex < 0 || $candidateIndex >= q.matches.length) {
              return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_FOUND', message: 'Key press target element was not found.' });
            }
            el = q.matches[$candidateIndex];
            targetMode = 'TARGET_ELEMENT';
            if (el.scrollIntoView) el.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
            var st = computeVisibilityAndObstruction(el);
            if (!st.visible || !st.enabled) {
              return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_INTERACTABLE', message: 'Target element for key press is hidden or disabled.' });
            }
          } else {
            el = doc.activeElement || doc.body || doc.documentElement;
          }
          if (!el) {
            return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_FOUND', message: 'No active document element available for key press.' });
          }

          var keyName = $keyJs;
          var keyCodeStr = $codeJs;
          var mods = $modsJs || [];
          var ctrlKey = mods.indexOf('Ctrl') !== -1;
          var altKey = mods.indexOf('Alt') !== -1;
          var shiftKey = mods.indexOf('Shift') !== -1;
          var metaKey = mods.indexOf('Meta') !== -1;

          var safeControlKeys = ['Enter', 'Backspace', 'Delete', 'Tab', 'Escape', 'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight', 'Home', 'End', 'PageUp', 'PageDown'];
          var sensitiveCat = classifySensitiveElement(el, doc);
          if (sensitiveCat !== null && safeControlKeys.indexOf(keyName) === -1) {
            return JSON.stringify({ ok: false, errorCategory: 'SENSITIVE_FIELD_BLOCKED', sensitiveCategory: sensitiveCat, message: 'Refused to send character key to protected sensitive field (' + sensitiveCat + ').' });
          }

          if (el.focus && targetMode === 'TARGET_ELEMENT') {
            try { el.focus(); } catch (e) {}
          }

          function resolveLegacyKeyCode(k) {
            var m = {
              Backspace: 8, Tab: 9, Enter: 13, Escape: 27, ' ': 32,
              PageUp: 33, PageDown: 34, End: 35, Home: 36,
              ArrowLeft: 37, ArrowUp: 38, ArrowRight: 39, ArrowDown: 40,
              Insert: 45, Delete: 46
            };
            if (m[k]) return m[k];
            if (/^F([1-9]|1[0-2])$/.test(k)) return 111 + parseInt(k.slice(1), 10);
            if (k && k.length === 1) return k.toUpperCase().charCodeAt(0);
            return 0;
          }

          function setNativeValue(inputEl, nextVal) {
            var tag = (inputEl.tagName || '').toLowerCase();
            var proto = tag === 'textarea' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
            var desc = Object.getOwnPropertyDescriptor(proto, 'value');
            if (desc && desc.set) {
              desc.set.call(inputEl, nextVal);
            } else {
              inputEl.value = nextVal;
            }
          }

          function isTextEditable(node) {
            if (!node || node.readOnly || node.disabled) return false;
            if (node.isContentEditable) return true;
            var tag = (node.tagName || '').toLowerCase();
            if (tag === 'textarea') return true;
            if (tag === 'input') {
              var t = (node.type || 'text').toLowerCase();
              return ['button', 'submit', 'reset', 'checkbox', 'radio', 'file', 'image', 'range', 'color', 'hidden'].indexOf(t) === -1;
            }
            return false;
          }

          function applyEditableDeletion(node, isForward) {
            if (node.isContentEditable) {
              var txt = node.textContent || '';
              if (txt.length > 0) {
                node.textContent = isForward ? txt.slice(1) : txt.slice(0, -1);
                node.dispatchEvent(new Event('input', { bubbles: true, cancelable: true }));
              }
              return;
            }
            var val = node.value || '';
            var start = typeof node.selectionStart === 'number' ? node.selectionStart : val.length;
            var end = typeof node.selectionEnd === 'number' ? node.selectionEnd : val.length;
            var nextVal = val;
            var nextCaret = start;
            if (end > start) {
              nextVal = val.slice(0, start) + val.slice(end);
              nextCaret = start;
            } else if (!isForward && start > 0) {
              nextVal = val.slice(0, start - 1) + val.slice(end);
              nextCaret = start - 1;
            } else if (isForward && start < val.length) {
              nextVal = val.slice(0, start) + val.slice(start + 1);
              nextCaret = start;
            }
            if (nextVal !== val) {
              setNativeValue(node, nextVal);
              try {
                if (typeof node.setSelectionRange === 'function') {
                  node.setSelectionRange(nextCaret, nextCaret);
                }
              } catch (e) {}
              node.dispatchEvent(new Event('input', { bubbles: true, cancelable: true }));
            }
          }

          function moveFocusByTab(currentEl, backwards) {
            var all = Array.prototype.slice.call(
              doc.querySelectorAll('a[href], button:not([disabled]), input:not([disabled]):not([type="hidden"]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])')
            ).filter(function(n) {
              var r = n.getBoundingClientRect ? n.getBoundingClientRect() : null;
              return r && r.width > 0 && r.height > 0;
            });
            if (all.length === 0) return;
            var idx = all.indexOf(currentEl);
            var nextIdx = idx === -1 ? 0 : (backwards ? (idx - 1 + all.length) % all.length : (idx + 1) % all.length);
            if (all[nextIdx] && all[nextIdx].focus) {
              all[nextIdx].focus();
            }
          }

          var legacyCode = resolveLegacyKeyCode(keyName);
          var count = $safeRepeat;
          for (var i = 0; i < count; i++) {
            var activeEl = (targetMode === 'TARGET_ELEMENT' && i === 0) ? el : (doc.activeElement || el);
            var evInit = {
              key: keyName,
              code: keyCodeStr || keyName,
              keyCode: legacyCode,
              which: legacyCode,
              ctrlKey: ctrlKey,
              altKey: altKey,
              shiftKey: shiftKey,
              metaKey: metaKey,
              bubbles: true,
              cancelable: true,
              composed: true
            };
            var downEvt = new KeyboardEvent('keydown', evInit);
            var downNotPrevented = activeEl.dispatchEvent(downEvt);

            if (downNotPrevented) {
              if (keyName === 'Enter' || keyName.length === 1) {
                activeEl.dispatchEvent(new KeyboardEvent('keypress', evInit));
              }
              var tag = (activeEl.tagName || '').toLowerCase();
              var role = (activeEl.getAttribute && activeEl.getAttribute('role') || '').toLowerCase();
              var inputType = (activeEl.type || '').toLowerCase();

              if ((ctrlKey || metaKey) && keyName.toLowerCase() === 'a' && isTextEditable(activeEl)) {
                if (typeof activeEl.select === 'function') {
                  activeEl.select();
                }
              } else if (keyName === 'Backspace' && isTextEditable(activeEl)) {
                applyEditableDeletion(activeEl, false);
              } else if (keyName === 'Delete' && isTextEditable(activeEl)) {
                applyEditableDeletion(activeEl, true);
              } else if (keyName === 'Tab') {
                moveFocusByTab(activeEl, shiftKey);
              } else if (keyName === 'Enter') {
                if (tag === 'textarea' && !ctrlKey && !metaKey && !activeEl.readOnly) {
                  var tv = activeEl.value || '';
                  var ts = typeof activeEl.selectionStart === 'number' ? activeEl.selectionStart : tv.length;
                  var te = typeof activeEl.selectionEnd === 'number' ? activeEl.selectionEnd : tv.length;
                  setNativeValue(activeEl, tv.slice(0, ts) + '\n' + tv.slice(te));
                  activeEl.dispatchEvent(new Event('input', { bubbles: true, cancelable: true }));
                } else if (tag === 'button' || tag === 'a' || role === 'button' || (tag === 'input' && (inputType === 'submit' || inputType === 'button'))) {
                  if (typeof activeEl.click === 'function') activeEl.click();
                } else if (tag === 'input') {
                  var enclosingForm = activeEl.form || (activeEl.closest ? activeEl.closest('form') : null);
                  if (enclosingForm) {
                    if (typeof enclosingForm.requestSubmit === 'function') {
                      enclosingForm.requestSubmit();
                    } else {
                      var subEvent = new Event('submit', { bubbles: true, cancelable: true });
                      if (enclosingForm.dispatchEvent(subEvent) && typeof enclosingForm.submit === 'function') {
                        enclosingForm.submit();
                      }
                    }
                  }
                }
              } else if (keyName === ' ' && (tag === 'button' || role === 'button' || role === 'checkbox' || (tag === 'input' && (inputType === 'checkbox' || inputType === 'radio' || inputType === 'submit' || inputType === 'button')))) {
                if (typeof activeEl.click === 'function') activeEl.click();
              }
            }
            activeEl.dispatchEvent(new KeyboardEvent('keyup', evInit));
          }

          var displayChord = (mods.length > 0 ? mods.join('+') + '+' : '') + (keyName === ' ' ? 'Space' : keyName);
          var repeatSuffix = count > 1 ? (' x' + count) : '';
          return JSON.stringify({
            ok: true,
            verified: true,
            targetMode: targetMode,
            message: 'Dispatched key ' + displayChord + repeatSuffix + ' (' + targetMode.toLowerCase().replace('_', ' ') + ').'
          });
        } catch (err) {
          return JSON.stringify({ ok: false, errorCategory: 'ACTION_EXECUTION_FAILED', message: String(err && err.message ? err.message : err) });
        }
      })();
    """.trimIndent()
  }

  fun buildFormInspectScript(
    selectorType: String,
    selectorValue: String,
    framePath: List<String>,
    shadowPath: List<String>,
    candidateIndex: Int,
  ): String {
    val typeJs = DomScriptProvider.quoteJsString(selectorType)
    val valueJs = DomScriptProvider.quoteJsString(selectorValue)
    val frameJs = jsStringArray(framePath)
    val shadowJs = jsStringArray(shadowPath)

    return """
      (function() {
        try {
          ${commonTargetResolverJs()}
          var frameRes = resolveDocForFrame($frameJs);
          if (!frameRes.ok) return JSON.stringify({ ok: false, errorCategory: 'FRAME_UNAVAILABLE', message: frameRes.error });
          var q = queryMatches(frameRes.doc, $typeJs, $valueJs, $shadowJs);
          if (!q.syntaxValid) return JSON.stringify({ ok: false, errorCategory: 'SELECTOR_INVALID', message: q.error });
          if ($candidateIndex < 0 || $candidateIndex >= q.matches.length) {
            return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_FOUND', message: 'Form element not found.' });
          }
          var el = q.matches[$candidateIndex];
          var form = (el.tagName || '').toLowerCase() === 'form' ? el : el.closest('form');
          if (!form) return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_INTERACTABLE', message: 'Target is not associated with a <form>.' });
          var inputs = form.querySelectorAll('input, textarea, select');
          var hasSensitive = false;
          for (var i = 0; i < inputs.length; i++) {
            if (isElementSensitive(inputs[i])) { hasSensitive = true; break; }
          }
          return JSON.stringify({
            ok: true,
            method: (form.getAttribute('method') || 'GET').toUpperCase(),
            actionUrl: form.action || location.href,
            hasSensitiveFields: hasSensitive,
            fieldCount: inputs.length,
            label: accessibleNameOf(form) || accessibleNameOf(el)
          });
        } catch (err) {
          return JSON.stringify({ ok: false, errorCategory: 'EVALUATION_FAILED', message: String(err && err.message ? err.message : err) });
        }
      })();
    """.trimIndent()
  }

  fun buildControlledFormSubmitScript(
    selectorType: String,
    selectorValue: String,
    framePath: List<String>,
    shadowPath: List<String>,
    candidateIndex: Int,
  ): String {
    val typeJs = DomScriptProvider.quoteJsString(selectorType)
    val valueJs = DomScriptProvider.quoteJsString(selectorValue)
    val frameJs = jsStringArray(framePath)
    val shadowJs = jsStringArray(shadowPath)

    return """
      (function() {
        try {
          ${commonTargetResolverJs()}
          var frameRes = resolveDocForFrame($frameJs);
          if (!frameRes.ok) return JSON.stringify({ ok: false, errorCategory: 'FRAME_UNAVAILABLE', message: frameRes.error });
          var q = queryMatches(frameRes.doc, $typeJs, $valueJs, $shadowJs);
          if (!q.syntaxValid) return JSON.stringify({ ok: false, errorCategory: 'SELECTOR_INVALID', message: q.error });
          if ($candidateIndex < 0 || $candidateIndex >= q.matches.length) {
            return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_FOUND', message: 'Form element disappeared before submit.' });
          }
          var el = q.matches[$candidateIndex];
          var form = (el.tagName || '').toLowerCase() === 'form' ? el : el.closest('form');
          if (!form) return JSON.stringify({ ok: false, errorCategory: 'ELEMENT_NOT_INTERACTABLE', message: 'Target has no enclosing <form>.' });
          if (typeof form.requestSubmit === 'function') {
            form.requestSubmit();
          } else {
            var ev = new Event('submit', { bubbles: true, cancelable: true });
            if (form.dispatchEvent(ev)) {
              form.submit();
            }
          }
          return JSON.stringify({ ok: true, verified: true, message: 'Form submission triggered after user confirmation.' });
        } catch (err) {
          return JSON.stringify({ ok: false, errorCategory: 'ACTION_EXECUTION_FAILED', message: String(err && err.message ? err.message : err) });
        }
      })();
    """.trimIndent()
  }

  /**
   * Reads visible text from a scoped element (if selectorType/selectorValue provided) or document.body.
   * Never reads values from password or sensitive input fields.
   */
  fun buildWaitTextProbeScript(
    selectorType: String?,
    selectorValue: String?,
    framePath: List<String>,
    shadowPath: List<String>,
  ): String {
    val hasSelector = !selectorType.isNullOrBlank() && !selectorValue.isNullOrBlank()
    val typeJs = DomScriptProvider.quoteJsString(selectorType.orEmpty())
    val valueJs = DomScriptProvider.quoteJsString(selectorValue.orEmpty())
    val frameJs = jsStringArray(framePath)
    val shadowJs = jsStringArray(shadowPath)

    return """
      (function() {
        try {
          ${commonTargetResolverJs()}
          var frameRes = resolveDocForFrame($frameJs);
          if (!frameRes.ok) return JSON.stringify({ ok: false, errorCategory: 'FRAME_UNAVAILABLE', message: frameRes.error });
          var doc = frameRes.doc;
          var targetEl = null;
          if (${if (hasSelector) "true" else "false"}) {
            var q = queryMatches(doc, $typeJs, $valueJs, $shadowJs);
            if (!q.syntaxValid) return JSON.stringify({ ok: false, errorCategory: 'SELECTOR_INVALID', message: q.error });
            if (q.matches.length === 0) {
              return JSON.stringify({ ok: true, found: false, text: '', matchCount: 0 });
            }
            targetEl = q.matches[0];
          } else {
            targetEl = doc.body || doc.documentElement;
          }
          if (!targetEl) return JSON.stringify({ ok: true, found: false, text: '', matchCount: 0 });
          var tag = (targetEl.tagName || '').toLowerCase();
          var inputType = (targetEl.type || '').toLowerCase();
          var autoAttr = (targetEl.getAttribute && (targetEl.getAttribute('autocomplete') || '') || '').toLowerCase();
          if (tag === 'input' && (inputType === 'password' || autoAttr.indexOf('password') >= 0 || autoAttr.indexOf('cc-') >= 0 || autoAttr.indexOf('one-time-code') >= 0)) {
            return JSON.stringify({ ok: false, errorCategory: 'SENSITIVE_FIELD_BLOCKED', message: 'Cannot inspect text of a protected sensitive input field.' });
          }
          var txt = (typeof targetEl.innerText === 'string' && targetEl.innerText.length > 0)
            ? targetEl.innerText
            : (targetEl.textContent || '');
          if (txt.length > 65536) txt = txt.substring(0, 65536);
          return JSON.stringify({ ok: true, found: true, text: txt, matchCount: 1 });
        } catch (err) {
          return JSON.stringify({ ok: false, errorCategory: 'EVALUATION_FAILED', message: String(err && err.message ? err.message : err) });
        }
      })();
    """.trimIndent()
  }

  /**
   * Probes document readiness directly without relying on network-idle heuristics.
   */
  fun buildPageLoadedProbeScript(): String =
    """
      (function() {
        try {
          var rs = String(document.readyState || '');
          var hasBody = !!document.body;
          var childCount = document.body ? document.body.children.length : 0;
          return JSON.stringify({
            ok: true,
            readyState: rs,
            hasBody: hasBody,
            childCount: childCount,
            url: String(window.location ? window.location.href : '')
          });
        } catch (err) {
          return JSON.stringify({ ok: false, errorCategory: 'EVALUATION_FAILED', message: String(err && err.message ? err.message : err) });
        }
      })();
    """.trimIndent()

  /**
   * Computes a lightweight structural DOM signature (node counts, text length, readyState)
   * to verify DOM stability over a configurable window without reading sensitive input values.
   */
  fun buildDomStabilityProbeScript(
    selectorType: String?,
    selectorValue: String?,
    framePath: List<String>,
    shadowPath: List<String>,
  ): String {
    val hasSelector = !selectorType.isNullOrBlank() && !selectorValue.isNullOrBlank()
    val typeJs = DomScriptProvider.quoteJsString(selectorType.orEmpty())
    val valueJs = DomScriptProvider.quoteJsString(selectorValue.orEmpty())
    val frameJs = jsStringArray(framePath)
    val shadowJs = jsStringArray(shadowPath)

    return """
      (function() {
        try {
          ${commonTargetResolverJs()}
          var frameRes = resolveDocForFrame($frameJs);
          if (!frameRes.ok) return JSON.stringify({ ok: false, errorCategory: 'FRAME_UNAVAILABLE', message: frameRes.error });
          var doc = frameRes.doc;
          var rootEl = doc.body || doc.documentElement;
          if (${if (hasSelector) "true" else "false"}) {
            var q = queryMatches(doc, $typeJs, $valueJs, $shadowJs);
            if (!q.syntaxValid) return JSON.stringify({ ok: false, errorCategory: 'SELECTOR_INVALID', message: q.error });
            if (q.matches.length === 0) {
              return JSON.stringify({ ok: true, ready: false, signature: 'MISSING' });
            }
            rootEl = q.matches[0];
          }
          if (!rootEl) {
            return JSON.stringify({ ok: true, ready: false, signature: 'NO_ROOT' });
          }
          var rs = String(doc.readyState || '');
          var elCount = rootEl.querySelectorAll ? rootEl.querySelectorAll('*').length : 0;
          var txt = (typeof rootEl.innerText === 'string') ? rootEl.innerText : (rootEl.textContent || '');
          var head = txt.slice(0, 64);
          var tail = txt.length > 64 ? txt.slice(-64) : '';
          var hash = 0;
          var sample = head + '|' + tail;
          for (var i = 0; i < sample.length; i++) {
            hash = ((hash << 5) - hash + sample.charCodeAt(i)) | 0;
          }
          var sig = rs + '|' + elCount + '|' + txt.length + '|' + hash;
          return JSON.stringify({
            ok: true,
            ready: rs === 'complete' || rs === 'interactive',
            readyState: rs,
            elementCount: elCount,
            textLength: txt.length,
            signature: sig
          });
        } catch (err) {
          return JSON.stringify({ ok: false, errorCategory: 'EVALUATION_FAILED', message: String(err && err.message ? err.message : err) });
        }
      })();
    """.trimIndent()
  }

  /**
   * Scans live interactive and semantically relevant DOM elements to power on-device
   * multi-signal Smart Dynamic Element Recognition when recorded CSS/XPath selectors
   * break or become ambiguous on dynamic websites.
   *
   * Security invariants:
   * - Never reads raw text values from inputs/textareas.
   * - Runs full sensitive-field classification and challenge detection on every candidate.
   * - Stamps ephemeral `data-uab-smart-idx` markers so downstream actions can target the winner reliably.
   */
  fun buildSmartElementScanScript(
    framePath: List<String>,
    shadowPath: List<String>,
    preferredTag: String = "",
    preferredCategory: String = "",
    maxCandidates: Int = 160,
  ): String {
    val frameJs = jsStringArray(framePath)
    val shadowJs = jsStringArray(shadowPath)
    val safeTag = preferredTag.trim().lowercase().takeIf { Regex("^[a-z][a-z0-9-]{0,24}$").matches(it) }.orEmpty()
    val tagJs = DomScriptProvider.quoteJsString(safeTag)
    val catJs = DomScriptProvider.quoteJsString(preferredCategory.trim().uppercase())
    val limit = maxCandidates.coerceIn(20, 300)

    return """
      (function() {
        try {
          ${commonTargetResolverJs()}
          var frameRes = resolveDocForFrame($frameJs);
          if (!frameRes.ok) {
            return JSON.stringify({ smartRecognition: true, frameAvailable: false, error: frameRes.error, smartCandidates: [] });
          }
          var doc = frameRes.doc;
          var root = doc;
          var sPath = $shadowJs;
          if (sPath && sPath.length > 0) {
            for (var s = 0; s < sPath.length; s++) {
              var host = root.querySelector(sPath[s]);
              if (!host || !host.shadowRoot) {
                return JSON.stringify({ smartRecognition: true, frameAvailable: true, challenge: null, challengeSignals: collectChallengeSignals(doc), smartCandidates: [] });
              }
              root = host.shadowRoot;
            }
          }
          var challengeSignals = collectChallengeSignals(doc);
          function clearSmartMarkers(scanRoot, depth) {
            if (!scanRoot || depth > 4) return;
            try {
              var prev = scanRoot.querySelectorAll('[data-uab-smart-idx]');
              for (var p = 0; p < prev.length; p++) {
                prev[p].removeAttribute('data-uab-smart-idx');
              }
              var hosts = scanRoot.querySelectorAll('*');
              for (var h = 0; h < hosts.length && h < 450; h++) {
                if (hosts[h].shadowRoot) {
                  clearSmartMarkers(hosts[h].shadowRoot, depth + 1);
                }
              }
            } catch (e) {}
          }
          clearSmartMarkers(root, 0);

          function buildHostSelector(hostEl) {
            try {
              var tag = (hostEl.tagName || 'div').toLowerCase();
              if (hostEl.id && /^[a-zA-Z_][a-zA-Z0-9_-]{0,60}$/.test(hostEl.id)) {
                return '#' + hostEl.id;
              }
              var tid = (hostEl.getAttribute('data-testid') || hostEl.getAttribute('data-qa') || '').trim();
              if (tid && tid.indexOf('"') < 0) {
                return tag + '[data-testid="' + tid + '"]';
              }
              var parent = hostEl.parentElement;
              if (parent) {
                var sameTag = [];
                for (var c = 0; c < parent.children.length; c++) {
                  if (parent.children[c].tagName === hostEl.tagName) sameTag.push(parent.children[c]);
                }
                if (sameTag.length === 1) return tag;
                var idx = sameTag.indexOf(hostEl) + 1;
                if (idx > 0) return tag + ':nth-of-type(' + idx + ')';
              }
              return tag;
            } catch (e) {
              return (hostEl && hostEl.tagName ? hostEl.tagName.toLowerCase() : '*');
            }
          }

          function extractNearbyLabel(el, ownerRoot) {
            try {
              var labelledBy = (el.getAttribute('aria-labelledby') || '').trim();
              if (labelledBy) {
                var ids = labelledBy.split(/\s+/);
                var parts = [];
                for (var i = 0; i < ids.length; i++) {
                  var ref = (ownerRoot && ownerRoot.getElementById ? ownerRoot.getElementById(ids[i]) : null) || doc.getElementById(ids[i]);
                  if (ref) {
                    var rt = (ref.innerText || ref.textContent || '').trim().replace(/\s+/g, ' ');
                    if (rt) parts.push(rt);
                  }
                }
                if (parts.length > 0) return parts.join(' ').slice(0, 120);
              }
              if (el.labels && el.labels.length > 0) {
                var lblText = (el.labels[0].innerText || el.labels[0].textContent || '').trim().replace(/\s+/g, ' ');
                if (lblText) return lblText.slice(0, 120);
              }
              var wrappingLabel = el.closest ? el.closest('label') : null;
              if (wrappingLabel) {
                var wt = (wrappingLabel.innerText || wrappingLabel.textContent || '').trim().replace(/\s+/g, ' ');
                if (wt) return wt.slice(0, 120);
              }
              if (el.id) {
                var safeId = el.id.replace(/["\\]/g, '\\$&');
                var forLabel = (ownerRoot && ownerRoot.querySelector ? ownerRoot.querySelector('label[for="' + safeId + '"]') : null) || doc.querySelector('label[for="' + safeId + '"]');
                if (forLabel) {
                  var ft = (forLabel.innerText || forLabel.textContent || '').trim().replace(/\s+/g, ' ');
                  if (ft) return ft.slice(0, 120);
                }
              }
              var prev = el.previousElementSibling;
              if (prev) {
                var pt = (prev.innerText || prev.textContent || '').trim().replace(/\s+/g, ' ');
                if (pt && pt.length <= 80) return pt;
              }
              var parent = el.parentElement;
              if (parent && parent.previousElementSibling) {
                var pTag = (parent.previousElementSibling.tagName || '').toLowerCase();
                if (pTag === 'label' || pTag === 'span' || pTag === 'div' || pTag === 'dt' || pTag === 'th') {
                  var ppt = (parent.previousElementSibling.innerText || parent.previousElementSibling.textContent || '').trim().replace(/\s+/g, ' ');
                  if (ppt && ppt.length <= 80) return ppt;
                }
              }
            } catch (e) {}
            return '';
          }

          function extractLandmark(el) {
            try {
              var cur = el ? el.parentElement : null;
              var d = 0;
              while (cur && d < 8) {
                var t = (cur.tagName || '').toLowerCase();
                var r = (cur.getAttribute('role') || '').toLowerCase();
                if (t === 'header' || r === 'banner') return 'header';
                if (t === 'nav' || r === 'navigation') return 'nav';
                if (t === 'main' || r === 'main') return 'main';
                if (t === 'footer' || r === 'contentinfo') return 'footer';
                if (t === 'aside' || r === 'complementary') return 'aside';
                if (t === 'dialog' || r === 'dialog' || r === 'alertdialog') return 'dialog';
                if (r === 'search') return 'search';
                if (t === 'form') return 'form';
                if (t === 'article') return 'article';
                if (t === 'section') return 'section';
                cur = cur.parentElement;
                d++;
              }
            } catch (e) {}
            return '';
          }

          function extractNearestHeading(el) {
            try {
              var cur = el ? el.parentElement : null;
              var d = 0;
              while (cur && d < 6) {
                var h = cur.querySelector('h1, h2, h3, h4, legend, [role="heading"]');
                if (h && !el.contains(h)) {
                  var txt = (h.innerText || h.textContent || '').trim().replace(/\s+/g, ' ');
                  if (txt) return txt.slice(0, 80);
                }
                cur = cur.parentElement;
                d++;
              }
            } catch (e) {}
            return '';
          }

          function extractCleanHrefPath(el) {
            try {
              var raw = (el.getAttribute('href') || '').trim();
              if (!raw || raw === '#' || raw.toLowerCase().indexOf('javascript:') === 0) return '';
              var url = new URL(raw, location.href);
              return (url.pathname || '/').slice(0, 140);
            } catch (e) {
              return '';
            }
          }

          function isUabInternal(el) {
            if (!el || el.nodeType !== 1) return true;
            var id = (el.id || '').toLowerCase();
            if (id.indexOf('uab-') === 0) return true;
            if (el.closest && (el.closest('#uab-inspector-overlay') || el.closest('[data-uab-internal]'))) return true;
            var tag = (el.tagName || '').toLowerCase();
            if (tag === 'script' || tag === 'style' || tag === 'noscript' || tag === 'meta' || tag === 'link' || tag === 'head' || tag === 'html' || tag === 'body') return true;
            if (tag === 'input' && (el.getAttribute('type') || '').toLowerCase() === 'hidden') return true;
            return false;
          }

          var baseSelector = 'button, a[href], input, textarea, select, summary, label, img[alt], [role="button"], [role="link"], [role="tab"], [role="menuitem"], [role="option"], [role="listitem"], [role="treeitem"], [role="gridcell"], [role="slider"], [role="spinbutton"], [role="combobox"], [role="textbox"], [role="searchbox"], [role="checkbox"], [role="radio"], [role="switch"], [role="img"][aria-label], [aria-label], [aria-labelledby], [onclick], [tabindex], [contenteditable="true"], [data-testid], [data-qa], [data-cy], [data-action]';
          var seen = typeof Set !== 'undefined' ? new Set() : null;
          var collected = [];
          var prefTag = $tagJs;

          function collectFromRoot(scanRoot, currentShadowPath, depth) {
            if (!scanRoot || depth > 4 || collected.length >= ${limit * 3}) return;
            try {
              var nodeList = scanRoot.querySelectorAll(baseSelector);
              for (var i = 0; i < nodeList.length && collected.length < ${limit * 3}; i++) {
                var n = nodeList[i];
                if (isUabInternal(n)) continue;
                if (seen) {
                  if (seen.has(n)) continue;
                  seen.add(n);
                }
                collected.push({ el: n, ownerRoot: scanRoot, shadowPath: currentShadowPath });
              }
              if (prefTag && prefTag !== 'html' && prefTag !== 'body' && prefTag !== 'head') {
                var extra = scanRoot.querySelectorAll(prefTag);
                for (var eIdx = 0; eIdx < extra.length && collected.length < ${limit * 3}; eIdx++) {
                  var en = extra[eIdx];
                  if (isUabInternal(en)) continue;
                  var hasTextOrLabel = !!(
                    (en.getAttribute('aria-label') || '').trim() ||
                    (en.getAttribute('title') || '').trim() ||
                    (en.getAttribute('alt') || '').trim() ||
                    ((en.innerText || '').trim().length > 0 && (en.innerText || '').trim().length <= 140)
                  );
                  if (hasTextOrLabel) {
                    if (seen) {
                      if (seen.has(en)) continue;
                      seen.add(en);
                    }
                    collected.push({ el: en, ownerRoot: scanRoot, shadowPath: currentShadowPath });
                  }
                }
              }
              // Descend into open Shadow DOM components to locate dynamic web component objects
              var allEls = scanRoot.querySelectorAll('*');
              for (var hIdx = 0; hIdx < allEls.length && hIdx < 500 && collected.length < ${limit * 3}; hIdx++) {
                var host = allEls[hIdx];
                if (host && host.shadowRoot) {
                  var nextShadowPath = currentShadowPath.concat([buildHostSelector(host)]);
                  collectFromRoot(host.shadowRoot, nextShadowPath, depth + 1);
                }
              }
            } catch (e) {}
          }
          collectFromRoot(root, sPath || [], 0);

          var visibleList = [];
          var hiddenList = [];
          var prefCat = $catJs;
          for (var c = 0; c < collected.length; c++) {
            var candRec = collected[c];
            var candEl = candRec.el;
            var st = computeVisibilityAndObstruction(candEl);
            var entry = {
              el: candEl,
              ownerRoot: candRec.ownerRoot,
              shadowPath: candRec.shadowPath,
              st: st,
              catMatch: prefCat && inferCategory(candEl) === prefCat
            };
            if (st.visible) visibleList.push(entry);
            else hiddenList.push(entry);
          }
          visibleList.sort(function(a, b) {
            if (a.catMatch !== b.catMatch) return a.catMatch ? -1 : 1;
            return 0;
          });
          function isLikelyDynamicId(rawId) {
            if (!rawId) return true;
            var id = String(rawId).trim();
            if (!id || id.length > 80) return true;
            if (id.toLowerCase().indexOf('uab-') === 0) return true;
            if (/^:r[0-9a-z]+:$/i.test(id)) return true;
            if (/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/i.test(id)) return true;
            if (/^\d+$/.test(id)) return true;
            if (/[0-9a-f]{6,}$/i.test(id) && /\d/.test(id)) return true;
            return false;
          }

          function cssEsc(v) {
            if (typeof CSS !== 'undefined' && typeof CSS.escape === 'function') {
              return CSS.escape(String(v));
            }
            return String(v).replace(/([ !"#$%&'()*+,.\/:;<=>?@[\\\]^`{|}~])/g, '\\$1');
          }

          function attrEsc(v) {
            return String(v).replace(/\\/g, '\\\\').replace(/"/g, '\\"');
          }

          function isUniqueIn(rootNode, sel) {
            try {
              return rootNode && rootNode.querySelectorAll(sel).length === 1;
            } catch (e) {
              return false;
            }
          }

          function buildDurableSelector(el, ownerRoot) {
            var scope = ownerRoot || doc;
            var tag = (el.tagName || 'div').toLowerCase();
            var testAttrs = ['data-testid', 'data-qa', 'data-cy'];
            for (var ta = 0; ta < testAttrs.length; ta++) {
              var tv = (el.getAttribute(testAttrs[ta]) || '').trim();
              if (tv && tv.length <= 80) {
                var tSel = '[' + testAttrs[ta] + '="' + attrEsc(tv) + '"]';
                if (isUniqueIn(scope, tSel)) return { selector: tSel, type: 'CSS' };
              }
            }
            var rawId = (el.id || '').trim();
            if (rawId && !isLikelyDynamicId(rawId)) {
              var idSel = '#' + cssEsc(rawId);
              if (isUniqueIn(scope, idSel)) return { selector: idSel, type: 'ID' };
            }
            var nameVal = (el.getAttribute('name') || '').trim();
            if (nameVal && nameVal.length <= 80) {
              var nameSel = tag + '[name="' + attrEsc(nameVal) + '"]';
              if (isUniqueIn(scope, nameSel)) return { selector: nameSel, type: 'CSS' };
            }
            var ariaVal = (el.getAttribute('aria-label') || '').trim();
            if (ariaVal && ariaVal.length <= 90) {
              var ariaSel = tag + '[aria-label="' + attrEsc(ariaVal) + '"]';
              if (isUniqueIn(scope, ariaSel)) return { selector: ariaSel, type: 'CSS' };
            }
            var phVal = (el.getAttribute('placeholder') || '').trim();
            if (phVal && phVal.length <= 90) {
              var phSel = tag + '[placeholder="' + attrEsc(phVal) + '"]';
              if (isUniqueIn(scope, phSel)) return { selector: phSel, type: 'CSS' };
            }
            var actVal = (el.getAttribute('data-action') || '').trim();
            if (actVal && actVal.length <= 80) {
              var actSel = tag + '[data-action="' + attrEsc(actVal) + '"]';
              if (isUniqueIn(scope, actSel)) return { selector: actSel, type: 'CSS' };
            }
            if (tag === 'a') {
              var hrefRaw = (el.getAttribute('href') || '').trim();
              if (hrefRaw && hrefRaw !== '#' && hrefRaw.length <= 100 && hrefRaw.indexOf('?') === -1 && hrefRaw.toLowerCase().indexOf('javascript:') !== 0) {
                var hrefSel = 'a[href="' + attrEsc(hrefRaw) + '"]';
                if (isUniqueIn(scope, hrefSel)) return { selector: hrefSel, type: 'CSS' };
              }
            }
            // Structural path fallback up to 4 ancestors
            var parts = [];
            var cur = el;
            var depth = 0;
            while (cur && cur.nodeType === 1 && depth < 4) {
              var cTag = (cur.tagName || 'div').toLowerCase();
              if (cTag === 'body' || cTag === 'html') break;
              var cId = (cur.id || '').trim();
              if (cId && !isLikelyDynamicId(cId)) {
                parts.unshift('#' + cssEsc(cId));
                var candidatePath = parts.join(' > ');
                if (isUniqueIn(scope, candidatePath)) return { selector: candidatePath, type: 'CSS' };
                break;
              }
              var nth = 1;
              var sib = cur.previousElementSibling;
              while (sib) {
                if ((sib.tagName || '').toLowerCase() === cTag) nth++;
                sib = sib.previousElementSibling;
              }
              var seg = cTag + ':nth-of-type(' + nth + ')';
              parts.unshift(seg);
              var joined = parts.join(' > ');
              if (isUniqueIn(scope, joined)) return { selector: joined, type: 'CSS' };
              cur = cur.parentElement;
              depth++;
            }
            var fallbackSel = parts.length > 0 ? parts.join(' > ') : tag;
            return { selector: fallbackSel, type: 'CSS' };
          }

          var prioritized = visibleList.concat(hiddenList).slice(0, $limit);
          var smartCandidates = [];
          for (var idx = 0; idx < prioritized.length; idx++) {
            var item = prioritized[idx];
            var el = item.el;
            var state = item.st;
            el.setAttribute('data-uab-smart-idx', String(idx));
            var rTag = (el.tagName || '').toLowerCase();
            var rType = (el.getAttribute('type') || '').toLowerCase();
            var rSensCat = classifySensitiveElement(el, doc);
            var rForm = extractFormContext(el, doc);
            var isBtn = rTag === 'button' || (rTag === 'input' && (rType === 'button' || rType === 'submit' || rType === 'reset'));
            var isSubmit = (rTag === 'input' && rType === 'submit') || (rTag === 'button' && (!rType || rType === 'submit') && rForm.hasForm);
            var testId = (el.getAttribute('data-testid') || el.getAttribute('data-qa') || el.getAttribute('data-cy') || '').trim().slice(0, 80) || null;
            var dataAction = (el.getAttribute('data-action') || '').trim().slice(0, 80) || null;
            var visText = (rTag === 'input' || rTag === 'textarea')
              ? ''
              : ((el.innerText || el.textContent || '').trim().replace(/\s+/g, ' ')).slice(0, 140);
            var nearbyLabel = extractNearbyLabel(el, item.ownerRoot);
            var durable = buildDurableSelector(el, item.ownerRoot);
            smartCandidates.push({
              smartIndex: idx,
              smartSelector: '[data-uab-smart-idx="' + idx + '"]',
              durableSelector: durable.selector,
              durableSelectorType: durable.type,
              shadowPath: item.shadowPath || [],
              tagName: rTag,
              category: inferCategory(el),
              accessibleName: accessibleNameOf(el, doc) || nearbyLabel,
              visibleText: visText,
              nearbyLabel: nearbyLabel,
              ariaLabel: (el.getAttribute('aria-label') || '').trim().slice(0, 120),
              placeholder: (el.getAttribute('placeholder') || '').trim().slice(0, 120),
              title: (el.getAttribute('title') || el.getAttribute('alt') || '').trim().slice(0, 120),
              nameAttr: el.getAttribute('name') || null,
              ariaRole: (el.getAttribute('role') || '').toLowerCase(),
              inputType: rType,
              autocomplete: (el.getAttribute('autocomplete') || '').toLowerCase(),
              testId: testId,
              dataAction: dataAction,
              hrefPath: extractCleanHrefPath(el),
              landmark: extractLandmark(el),
              heading: extractNearestHeading(el),
              elementId: el.id || null,
              buttonValue: (isBtn && !rSensCat) ? String(el.value || '').trim().slice(0, 80) : null,
              destinationUrl: (rTag === 'a' && el.href) ? String(el.href) : (el.getAttribute('formaction') || null),
              isSubmitControl: isSubmit,
              formContext: rForm,
              containerContext: extractContainerContext(el),
              pageUrl: location.href || '',
              targetFingerprint: computeTargetFingerprint(el, doc, $frameJs),
              dataAttributes: extractSafeDataAttributes(el),
              visible: state.visible,
              enabled: state.enabled,
              obscured: state.obscured,
              sensitive: rSensCat !== null,
              sensitiveCategory: rSensCat,
              bounds: state.bounds,
              normX: state.normX,
              normY: state.normY
            });
          }

          return JSON.stringify({
            smartRecognition: true,
            frameAvailable: true,
            challenge: null,
            challengeSignals: challengeSignals,
            smartCandidates: smartCandidates
          });
        } catch (err) {
          return JSON.stringify({ smartRecognition: true, frameAvailable: true, error: String(err && err.message ? err.message : err), smartCandidates: [] });
        }
      })();
    """.trimIndent()
  }
}
