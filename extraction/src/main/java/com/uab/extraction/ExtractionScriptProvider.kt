package com.uab.extraction

import com.uab.inspector.DomScriptProvider
import com.uab.recorder.SerializedSelector
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Generates deterministic, controlled JavaScript extraction IIFEs executed on the active WebView
 * via JavaScriptInspectionBridge. Never uses eval(), never interpolates variables into JS source,
 * never clicks pagination/Load More, and never reads sensitive input values, cookies, or storage.
 */
object ExtractionScriptProvider {
  private val json = Json { encodeDefaults = true }

  @Serializable
  private data class JsSelectorSpec(
    val type: String,
    val value: String,
    val shadowPath: List<String> = emptyList(),
  )

  @Serializable
  private data class JsFieldSpec(
    val fieldName: String,
    val method: String,
    val attrOrKey: String = "",
    val selectors: List<JsSelectorSpec> = emptyList(),
  )

  @Serializable
  private data class JsSingleSpec(
    val includeHidden: Boolean,
    val fields: List<JsFieldSpec>,
  )

  @Serializable
  private data class JsCollectionSpec(
    val includeHidden: Boolean,
    val maxRecords: Int,
    val skipEmptyRecords: Boolean,
    val detectPaginationMetadata: Boolean,
    val paginationNextSelector: String = "",
    val containerSelectors: List<JsSelectorSpec>,
    val fields: List<JsFieldSpec>,
  )

  private fun SerializedSelector.toJsSpec(): JsSelectorSpec = JsSelectorSpec(
    type = type,
    value = value,
    shadowPath = shadowPath,
  )

  private fun ExtractionFieldDefinition.toJsSpec(): JsFieldSpec = JsFieldSpec(
    fieldName = fieldName,
    method = extractionMethod.name,
    attrOrKey = attributeOrPropertyName.orEmpty(),
    selectors = (listOfNotNull(targetSelector) + alternativeSelectors)
      .filter { it.value.isNotBlank() }
      .map { it.toJsSpec() },
  )

  fun buildSingleObjectExtractionScript(
    definition: ExtractionDefinition,
    includeHidden: Boolean,
  ): String {
    val payload = json.encodeToString(
      JsSingleSpec(
        includeHidden = includeHidden,
        fields = definition.fields.sortedBy { it.orderIndex }.map { it.toJsSpec() },
      )
    )
    return buildScriptEnvelope(mode = "SINGLE", specJson = payload)
  }

  fun buildCollectionExtractionScript(
    definition: ExtractionDefinition,
    includeHidden: Boolean,
    maxRecordsCap: Int,
  ): String {
    val cfg = definition.collectionConfig
      ?: error("CollectionExtractionConfig is required for collection extraction.")
    val boundedMax = cfg.maxRecords.coerceIn(
      CollectionExtractionConfig.MIN_MAX_RECORDS,
      maxRecordsCap.coerceIn(
        CollectionExtractionConfig.MIN_MAX_RECORDS,
        CollectionExtractionConfig.ABSOLUTE_MAX_RECORDS,
      ),
    )
    val payload = json.encodeToString(
      JsCollectionSpec(
        includeHidden = includeHidden,
        maxRecords = boundedMax,
        skipEmptyRecords = cfg.skipEmptyRecords,
        detectPaginationMetadata = cfg.detectPaginationMetadata,
        paginationNextSelector = cfg.paginationNextSelector.orEmpty(),
        containerSelectors = (listOf(cfg.itemContainerSelector) + cfg.alternativeContainerSelectors)
          .filter { it.value.isNotBlank() }
          .map { it.toJsSpec() },
        fields = definition.fields.sortedBy { it.orderIndex }.map { it.toJsSpec() },
      )
    )
    return buildScriptEnvelope(mode = "COLLECTION", specJson = payload)
  }

  fun buildFieldPreviewScript(
    field: ExtractionFieldDefinition,
    includeHidden: Boolean,
  ): String {
    val payload = json.encodeToString(
      JsSingleSpec(
        includeHidden = includeHidden,
        fields = listOf(field.toJsSpec()),
      )
    )
    return buildScriptEnvelope(mode = "SINGLE", specJson = payload)
  }

  private fun buildScriptEnvelope(mode: String, specJson: String): String {
    val modeJs = DomScriptProvider.quoteJsString(mode)
    val specLiteral = DomScriptProvider.quoteJsString(specJson)

    return """
(function() {
  try {
    var MODE = $modeJs;
    var SPEC = JSON.parse($specLiteral);

    var SENSITIVE_RE = /(password|passwd|pwd|passcode|secret|token|jwt|bearer|cookie|sessionid|session_token|csrf|xsrf|cvv|cvc|csc|cc-number|cc-csc|card_number|cardnumber|creditcard|iban|routing_number|account_number|otp|totp|2fa|mfa|pin\b|apikey|api_key|private_key|recovery_phrase|seed_phrase|mnemonic)/i;
    var BLOCKED_ATTR_PROP = {
      innerhtml: 1, outerhtml: 1, cookie: 1, cookies: 1,
      localstorage: 1, sessionstorage: 1, authorization: 1
    };
    var SAFE_PROPERTIES = {
      textContent: 1, innerText: 1, value: 1, href: 1, src: 1, alt: 1, title: 1,
      id: 1, tagName: 1, className: 1, name: 1, type: 1, checked: 1, selected: 1,
      disabled: 1, readOnly: 1, placeholder: 1, lang: 1, dir: 1, naturalWidth: 1, naturalHeight: 1
    };

    function detectCaptchaOrAntiBot() {
      var title = (document.title || '').toLowerCase();
      var bodyText = ((document.body && document.body.innerText) ? document.body.innerText : '').slice(0, 1500).toLowerCase();
      if (
        document.querySelector('iframe[src*="recaptcha"], iframe[src*="hcaptcha"], iframe[src*="challenges.cloudflare.com"], .g-recaptcha, .h-captcha, #cf-challenge-running, [data-sitekey]')
      ) {
        return 'CAPTCHA or anti-bot challenge detected on page. UAB will not bypass security challenges.';
      }
      if (
        (title.indexOf('just a moment') >= 0 || title.indexOf('attention required') >= 0 || title.indexOf('verify you are human') >= 0) &&
        (bodyText.indexOf('cloudflare') >= 0 || bodyText.indexOf('captcha') >= 0 || bodyText.indexOf('human') >= 0)
      ) {
        return 'Anti-bot verification interstitial detected. UAB refuses automated bypass.';
      }
      return null;
    }

    function isVisible(el) {
      if (!el || el.nodeType !== 1) return false;
      var tag = (el.tagName || '').toUpperCase();
      if (tag === 'INPUT' && ((el.getAttribute('type') || '').toLowerCase() === 'hidden')) return false;
      try {
        var st = window.getComputedStyle(el);
        if (st) {
          if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse') return false;
          if (parseFloat(st.opacity) === 0) return false;
        }
      } catch (e) {}
      try {
        var rect = el.getBoundingClientRect();
        if (rect && rect.width <= 0 && rect.height <= 0) {
          if (typeof el.getClientRects === 'function' && el.getClientRects().length === 0) return false;
        }
      } catch (e) {}
      return true;
    }

    function isSensitiveElement(el) {
      if (!el || el.nodeType !== 1) return false;
      var tag = (el.tagName || '').toLowerCase();
      var typeAttr = (el.getAttribute('type') || el.type || '').toLowerCase();
      if (tag === 'input' && typeAttr === 'password') return true;
      var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
      if (ac.indexOf('password') >= 0 || ac.indexOf('cc-') >= 0 || ac.indexOf('one-time-code') >= 0) return true;
      var idVal = el.id || '';
      var nameVal = el.getAttribute('name') || '';
      var aria = el.getAttribute('aria-label') || '';
      var ph = el.getAttribute('placeholder') || '';
      var combined = idVal + ' ' + nameVal + ' ' + aria + ' ' + ph;
      if (SENSITIVE_RE.test(combined)) return true;
      return false;
    }

    function queryAllForSpec(root, selSpec) {
      if (!root || !selSpec || !selSpec.value) return { ok: true, elements: [] };
      var sType = selSpec.type || 'CSS';
      var sVal = selSpec.value;
      var targetRoot = root;
      try {
        if (selSpec.shadowPath && selSpec.shadowPath.length > 0 && sType !== 'XPATH') {
          for (var i = 0; i < selSpec.shadowPath.length; i++) {
            var host = targetRoot.querySelector(selSpec.shadowPath[i]);
            if (!host || !host.shadowRoot) return { ok: true, elements: [] };
            targetRoot = host.shadowRoot;
          }
          if (sType === 'SHADOW_PIERCING') {
            var parts = sVal.split(' >>> ');
            sVal = parts[parts.length - 1];
          }
        }
        if (sType === 'XPATH') {
          var doc = targetRoot.nodeType === 9 ? targetRoot : (targetRoot.ownerDocument || document);
          var snap = doc.evaluate(sVal, targetRoot, null, XPathResult.ORDERED_NODE_SNAPSHOT_TYPE, null);
          var arr = [];
          for (var xi = 0; xi < snap.snapshotLength; xi++) {
            var n = snap.snapshotItem(xi);
            if (n && n.nodeType === 1) arr.push(n);
          }
          return { ok: true, elements: arr };
        }
        if (sType === 'SEMANTIC' || sType === 'ACCESSIBLE_NAME') {
          return { ok: false, error: 'Unsupported selector type for deterministic extraction: ' + sType };
        }
        var list = targetRoot.querySelectorAll(sVal);
        var out = [];
        for (var li = 0; li < list.length; li++) out.push(list[li]);
        return { ok: true, elements: out };
      } catch (e) {
        return { ok: false, error: 'Invalid selector "' + sVal + '": ' + String(e && e.message || e) };
      }
    }

    function readHtmlMetadata(key) {
      var k = String(key || '').trim().toLowerCase();
      if (k === 'title') return document.title || '';
      if (k === 'page_url') return location.href || '';
      if (k === 'canonical_url') {
        var link = document.querySelector('link[rel="canonical"]');
        return link ? (link.getAttribute('href') || '') : '';
      }
      if (k === 'meta_description') {
        var md = document.querySelector('meta[name="description"]');
        return md ? (md.getAttribute('content') || '') : '';
      }
      if (k === 'meta_keywords') {
        var mk = document.querySelector('meta[name="keywords"]');
        return mk ? (mk.getAttribute('content') || '') : '';
      }
      if (k === 'og:title' || k === 'og_title') {
        var ot = document.querySelector('meta[property="og:title"]');
        return ot ? (ot.getAttribute('content') || '') : '';
      }
      if (k === 'og:description' || k === 'og_description') {
        var od = document.querySelector('meta[property="og:description"]');
        return od ? (od.getAttribute('content') || '') : '';
      }
      if (k === 'og:image' || k === 'og_image') {
        var oi = document.querySelector('meta[property="og:image"]');
        return oi ? (oi.getAttribute('content') || '') : '';
      }
      if (k === 'og:url' || k === 'og_url') {
        var ou = document.querySelector('meta[property="og:url"]');
        return ou ? (ou.getAttribute('content') || '') : '';
      }
      if (k === 'lang') {
        return (document.documentElement && document.documentElement.getAttribute('lang')) || '';
      }
      if (k === 'charset') {
        return document.characterSet || '';
      }
      return null;
    }

    function readElementValue(el, fieldSpec) {
      var method = fieldSpec.method;
      var attrOrKey = fieldSpec.attrOrKey || '';
      var lowerAttr = attrOrKey.trim().toLowerCase();
      if (method === 'TEXT_CONTENT') {
        return { ok: true, value: el.textContent != null ? String(el.textContent) : '' };
      }
      if (method === 'INNER_TEXT') {
        return { ok: true, value: (el.innerText != null ? String(el.innerText) : (el.textContent != null ? String(el.textContent) : '')) };
      }
      if (method === 'LINK_HREF') {
        var href = el.getAttribute('href');
        if (href == null && el.href) href = String(el.href);
        if (href == null && el.querySelector) {
          var innerA = el.querySelector('a[href]');
          if (innerA) href = innerA.getAttribute('href') || innerA.href;
        }
        return { ok: true, value: href != null ? String(href) : null };
      }
      if (method === 'IMAGE_SRC') {
        var src = el.getAttribute('src') || el.getAttribute('data-src');
        if (src == null && el.src) src = String(el.src);
        if (src == null && el.querySelector) {
          var innerImg = el.querySelector('img[src], img[data-src]');
          if (innerImg) src = innerImg.getAttribute('src') || innerImg.getAttribute('data-src') || innerImg.src;
        }
        return { ok: true, value: src != null ? String(src) : null };
      }
      if (method === 'INPUT_VALUE') {
        var tag = (el.tagName || '').toLowerCase();
        var type = (el.getAttribute('type') || el.type || '').toLowerCase();
        if (tag === 'input' && (type === 'checkbox' || type === 'radio')) {
          return { ok: true, value: el.checked ? 'true' : 'false' };
        }
        return { ok: true, value: ('value' in el && el.value != null) ? String(el.value) : null };
      }
      if (method === 'ATTRIBUTE') {
        if (!lowerAttr || BLOCKED_ATTR_PROP[lowerAttr] || SENSITIVE_RE.test(lowerAttr)) {
          return { ok: false, blocked: true, error: 'Attribute "' + attrOrKey + '" is blocked by safety policy.' };
        }
        var av = el.getAttribute(attrOrKey);
        return { ok: true, value: av != null ? String(av) : null };
      }
      if (method === 'PROPERTY') {
        if (!attrOrKey || BLOCKED_ATTR_PROP[lowerAttr] || SENSITIVE_RE.test(lowerAttr) || !SAFE_PROPERTIES[attrOrKey]) {
          return { ok: false, blocked: true, error: 'DOM property "' + attrOrKey + '" is not in the safe property allowlist.' };
        }
        var pv = el[attrOrKey];
        return { ok: true, value: pv != null ? String(pv) : null };
      }
      return { ok: false, error: 'Unsupported extraction method: ' + method };
    }

    function extractFieldFromRoot(root, fieldSpec, allowRootFallback, includeHidden) {
      if (fieldSpec.method === 'HTML_METADATA') {
        var metaVal = readHtmlMetadata(fieldSpec.attrOrKey);
        if (metaVal === null) {
          return {
            fieldName: fieldSpec.fieldName,
            matched: false,
            matchCount: 0,
            ambiguous: false,
            visible: true,
            sensitiveBlocked: false,
            errorCode: 'DISALLOWED_HTML_METADATA_KEY',
            error: 'Metadata key "' + fieldSpec.attrOrKey + '" is not allowed.'
          };
        }
        return {
          fieldName: fieldSpec.fieldName,
          matched: true,
          matchCount: 1,
          ambiguous: false,
          visible: true,
          sensitiveBlocked: false,
          selectorUsed: 'metadata:' + fieldSpec.attrOrKey,
          rawValue: metaVal
        };
      }

      var targetEl = null;
      var usedSelector = null;
      var finalMatchCount = 0;

      if ((!fieldSpec.selectors || fieldSpec.selectors.length === 0) && allowRootFallback && root && root.nodeType === 1) {
        targetEl = root;
        usedSelector = ':scope';
        finalMatchCount = 1;
      } else {
        var selectors = fieldSpec.selectors || [];
        var syntaxErr = null;
        for (var i = 0; i < selectors.length; i++) {
          var q = queryAllForSpec(root, selectors[i]);
          if (!q.ok) {
            syntaxErr = q.error;
            continue;
          }
          var matches = q.elements;
          if (!includeHidden && matches.length > 1) {
            var visMatches = [];
            for (var vm = 0; vm < matches.length; vm++) {
              if (isVisible(matches[vm])) visMatches.push(matches[vm]);
            }
            if (visMatches.length > 0) matches = visMatches;
          }
          if (matches.length === 1) {
            targetEl = matches[0];
            usedSelector = selectors[i].value;
            finalMatchCount = 1;
            break;
          }
          if (matches.length > 1) {
            return {
              fieldName: fieldSpec.fieldName,
              matched: false,
              matchCount: matches.length,
              ambiguous: true,
              visible: true,
              sensitiveBlocked: false,
              selectorUsed: selectors[i].value,
              errorCode: 'SELECTOR_AMBIGUOUS',
              error: 'Selector "' + selectors[i].value + '" matched ' + matches.length + ' elements; refusing silent substitution.'
            };
          }
        }
        if (!targetEl) {
          return {
            fieldName: fieldSpec.fieldName,
            matched: false,
            matchCount: 0,
            ambiguous: false,
            visible: false,
            sensitiveBlocked: false,
            selectorUsed: selectors.length > 0 ? selectors[0].value : null,
            errorCode: 'ELEMENT_NOT_FOUND',
            error: syntaxErr || 'No DOM element matched selector.'
          };
        }
      }

      var vis = isVisible(targetEl);
      if (!includeHidden && !vis) {
        return {
          fieldName: fieldSpec.fieldName,
          matched: false,
          matchCount: finalMatchCount,
          ambiguous: false,
          visible: false,
          sensitiveBlocked: false,
          selectorUsed: usedSelector,
          errorCode: 'ELEMENT_HIDDEN',
          error: 'Matched element is hidden.'
        };
      }

      var tagName = (targetEl.tagName || '').toLowerCase();
      var inputType = (targetEl.getAttribute('type') || '').toLowerCase();
      var elId = targetEl.id || '';
      var elName = targetEl.getAttribute('name') || '';
      var ariaLabel = targetEl.getAttribute('aria-label') || '';
      var autocomplete = targetEl.getAttribute('autocomplete') || '';

      if (isSensitiveElement(targetEl)) {
        return {
          fieldName: fieldSpec.fieldName,
          matched: true,
          matchCount: finalMatchCount,
          ambiguous: false,
          visible: vis,
          sensitiveBlocked: true,
          tagName: tagName,
          inputType: inputType,
          elementId: elId,
          nameAttribute: elName,
          ariaLabel: ariaLabel,
          autocomplete: autocomplete,
          selectorUsed: usedSelector,
          errorCode: 'SENSITIVE_DATA_BLOCKED',
          error: 'Refused to extract from sensitive DOM field.'
        };
      }

      var read = readElementValue(targetEl, fieldSpec);
      if (!read.ok) {
        return {
          fieldName: fieldSpec.fieldName,
          matched: true,
          matchCount: finalMatchCount,
          ambiguous: false,
          visible: vis,
          sensitiveBlocked: !!read.blocked,
          tagName: tagName,
          inputType: inputType,
          elementId: elId,
          nameAttribute: elName,
          ariaLabel: ariaLabel,
          autocomplete: autocomplete,
          selectorUsed: usedSelector,
          errorCode: read.blocked ? 'DISALLOWED_ATTRIBUTE_OR_PROPERTY' : 'BRIDGE_ERROR',
          error: read.error
        };
      }

      return {
        fieldName: fieldSpec.fieldName,
        matched: true,
        matchCount: finalMatchCount,
        ambiguous: false,
        visible: vis,
        sensitiveBlocked: false,
        tagName: tagName,
        inputType: inputType,
        elementId: elId,
        nameAttribute: elName,
        ariaLabel: ariaLabel,
        autocomplete: autocomplete,
        selectorUsed: usedSelector,
        rawValue: read.value
      };
    }

    var captchaMsg = detectCaptchaOrAntiBot();
    if (captchaMsg) {
      return JSON.stringify({
        ok: false,
        captchaDetected: true,
        error: captchaMsg,
        pageUrl: location.href || ''
      });
    }

    if (MODE === 'SINGLE') {
      var results = [];
      for (var fi = 0; fi < SPEC.fields.length; fi++) {
        results.push(extractFieldFromRoot(document, SPEC.fields[fi], false, !!SPEC.includeHidden));
      }
      return JSON.stringify({
        ok: true,
        mode: 'SINGLE',
        pageUrl: location.href || '',
        fields: results
      });
    }

    // COLLECTION mode: current page only, bounded by maxRecords, never clicks pagination
    var containers = [];
    var usedContainerSelector = null;
    var containerErr = null;
    for (var ci = 0; ci < SPEC.containerSelectors.length; ci++) {
      var cq = queryAllForSpec(document, SPEC.containerSelectors[ci]);
      if (!cq.ok) {
        containerErr = cq.error;
        continue;
      }
      var list = cq.elements;
      if (!SPEC.includeHidden) {
        var visibleContainers = [];
        for (var vc = 0; vc < list.length; vc++) {
          if (isVisible(list[vc])) visibleContainers.push(list[vc]);
        }
        list = visibleContainers;
      }
      if (list.length > 0) {
        containers = list;
        usedContainerSelector = SPEC.containerSelectors[ci].value;
        break;
      }
    }

    var totalDiscovered = containers.length;
    var maxRecs = Math.max(1, Math.min(500, SPEC.maxRecords || 100));
    var limitReached = totalDiscovered > maxRecs;
    var effectiveCount = Math.min(totalDiscovered, maxRecs);
    var records = [];

    for (var ri = 0; ri < effectiveCount; ri++) {
      var itemRoot = containers[ri];
      var itemFields = [];
      for (var rfi = 0; rfi < SPEC.fields.length; rfi++) {
        itemFields.push(extractFieldFromRoot(itemRoot, SPEC.fields[rfi], true, !!SPEC.includeHidden));
      }
      records.push({
        recordIndex: ri,
        fields: itemFields
      });
    }

    var pagination = null;
    if (SPEC.detectPaginationMetadata) {
      var nextEl = null;
      if (SPEC.paginationNextSelector) {
        try { nextEl = document.querySelector(SPEC.paginationNextSelector); } catch (e) {}
      }
      if (!nextEl) {
        nextEl = document.querySelector('a[rel="next"], button[aria-label*="next" i], a[aria-label*="next" i], .pagination .next');
      }
      pagination = {
        hasNextPageIndicator: !!(nextEl && isVisible(nextEl)),
        nextPageLabel: nextEl ? String(nextEl.innerText || nextEl.textContent || nextEl.getAttribute('aria-label') || '').trim().slice(0, 60) : null
      };
    }

    return JSON.stringify({
      ok: true,
      mode: 'COLLECTION',
      pageUrl: location.href || '',
      containerSelectorUsed: usedContainerSelector,
      containerError: containerErr,
      totalContainersFound: totalDiscovered,
      limitReached: limitReached,
      maxRecords: maxRecs,
      pagination: pagination,
      records: records
    });
  } catch (err) {
    return JSON.stringify({
      ok: false,
      error: String(err && err.message || err),
      pageUrl: (typeof location !== 'undefined' && location.href) ? location.href : ''
    });
  }
})();
""".trimIndent()
  }
}
