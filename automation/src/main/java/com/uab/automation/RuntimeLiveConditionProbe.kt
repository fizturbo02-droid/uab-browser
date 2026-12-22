package com.uab.automation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import com.uab.conditions.ImageLocationDetectionMode
import com.uab.conditions.LiveConditionProbe
import com.uab.conditions.LiveElementProbeResult
import com.uab.conditions.LiveElementSelectorType
import com.uab.conditions.LivePageSnapshot
import com.uab.conditions.LiveVisualProbeResult
import com.uab.core.AppResult
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.visual.NormalizedRect
import com.uab.visual.OcrTextRecognizer
import com.uab.visual.VisualSafetyClassifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Abstraction for real Android connectivity checks so production uses [ConnectivityManager]
 * while JVM unit tests can supply deterministic online/offline/transport states.
 */
interface ConnectivityStatusProvider {
  fun isInternetConnected(): Boolean
  fun getNetworkType(): String
}

class AndroidConnectivityStatusProvider(
  private val appContext: Context,
) : ConnectivityStatusProvider {

  override fun isInternetConnected(): Boolean {
    val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
      ?: return false
    val active = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(active) ?: return false
    val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    if (!hasInternet) return false
    // Prefer validated internet when available; if device reports NOT_SUSPENDED & INTERNET with
    // active transport (e.g. local VPN/proxy), respect NET_CAPABILITY_VALIDATED strictly so
    // captive-portal / disconnected-router Wi-Fi accurately reports offline.
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
  }

  override fun getNetworkType(): String {
    val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
      ?: return "OFFLINE"
    val active = cm.activeNetwork ?: return "OFFLINE"
    val caps = cm.getNetworkCapabilities(active) ?: return "OFFLINE"
    if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
      !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    ) {
      return "OFFLINE"
    }
    return when {
      caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
      caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
      caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
      caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
      else -> "ONLINE"
    }
  }
}

/**
 * Loads a user-chosen reference image (via zero-permission Photo Picker copy or app-local file)
 * into a safely bounded [Bitmap] for visual comparison.
 */
interface ReferenceBitmapLoader {
  suspend fun loadBitmap(uriOrPath: String): Bitmap?
}

class AndroidReferenceBitmapLoader(
  private val appContext: Context,
) : ReferenceBitmapLoader {

  override suspend fun loadBitmap(uriOrPath: String): Bitmap? = withContext(Dispatchers.IO) {
    val trimmed = uriOrPath.trim()
    if (trimmed.isEmpty()) return@withContext null
    runCatching {
      val localFile = when {
        trimmed.startsWith("file://") -> File(Uri.parse(trimmed).path.orEmpty())
        trimmed.startsWith("/") -> File(trimmed)
        else -> null
      }
      if (localFile != null && localFile.exists() && localFile.isFile) {
        return@runCatching decodeBoundedFile(localFile)
      }
      val uri = Uri.parse(trimmed)
      val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      appContext.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, boundsOpts)
      }
      val sample = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, 512)
      val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
      }
      appContext.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, decodeOpts)
      }
    }.getOrNull()
  }

  private fun decodeBoundedFile(file: File): Bitmap? {
    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
    val sample = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, 512)
    val decodeOpts = BitmapFactory.Options().apply {
      inSampleSize = sample
      inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
  }

  private fun computeInSampleSize(width: Int, height: Int, maxDim: Int): Int {
    if (width <= 0 || height <= 0) return 1
    var sample = 1
    while ((width / sample) > maxDim * 2 || (height / sample) > maxDim * 2) {
      sample *= 2
    }
    return sample
  }
}

/**
 * Real runtime implementation of [LiveConditionProbe] wired directly to Android ConnectivityManager,
 * live WebView DOM + cross-origin Flow Tool subframes, WebView viewport screenshot capture,
 * bitmap similarity analysis, and on-device ML Kit OCR.
 */
class RuntimeLiveConditionProbe(
  private val port: AutomationWebViewPort,
  private val jsBridge: JavaScriptInspectionBridge,
  private val expectedProfileId: String,
  private val expectedTabId: String,
  private val connectivityProvider: ConnectivityStatusProvider? = null,
  private val ocrTextRecognizer: OcrTextRecognizer? = null,
  private val referenceBitmapLoader: ReferenceBitmapLoader? = null,
  private val activeProfileInfoProvider: (suspend (String) -> Pair<Int, String>)? = null,
) : LiveConditionProbe {

  override suspend fun getActiveProfileNumber(): Int =
    activeProfileInfoProvider?.invoke(expectedProfileId)?.first ?: 1

  override suspend fun getActiveProfileName(): String =
    activeProfileInfoProvider?.invoke(expectedProfileId)?.second ?: "Default"

  override suspend fun isInternetConnected(): Boolean {
    val provider = connectivityProvider
      ?: throw IllegalStateException("Connectivity provider is not configured on this runtime.")
    return provider.isInternetConnected()
  }

  override suspend fun getNetworkType(): String {
    val provider = connectivityProvider
      ?: throw IllegalStateException("Connectivity provider is not configured on this runtime.")
    return provider.getNetworkType()
  }

  override suspend fun checkElement(
    selector: String,
    selectorType: LiveElementSelectorType,
    requireVisible: Boolean,
  ): LiveElementProbeResult {
    val trimmed = selector.trim()
    if (trimmed.isEmpty()) {
      return LiveElementProbeResult(exists = false, visible = false, matchCount = 0)
    }

    // 1. Check main document (including open Shadow DOM & same-origin iframes)
    val mainResult = queryMainFrameElement(trimmed, selectorType, requireVisible)
    val mainMatched = if (requireVisible) mainResult.exists && mainResult.visible else mainResult.exists
    if (mainMatched) return mainResult

    // 2. Check cross-origin embedded subframes (e.g., Google Flow Tools) when bridge is present
    val subframeBridge = port.subframeBridge
    if (subframeBridge != null && subframeBridge.hasSubframes()) {
      val mappedType = when (selectorType) {
        LiveElementSelectorType.CSS -> "CSS"
        LiveElementSelectorType.ID -> "ID"
        LiveElementSelectorType.XPATH -> "XPATH"
        LiveElementSelectorType.ARIA_LABEL -> "ARIA_LABEL"
        LiveElementSelectorType.TEXT -> "TEXT"
        LiveElementSelectorType.AUTO -> inferAutoSelectorType(trimmed)
      }
      val subResult = querySubframeElement(trimmed, mappedType, requireVisible)
      if (subResult != null) {
        val subMatched = if (requireVisible) subResult.exists && subResult.visible else subResult.exists
        if (subMatched) return subResult
      }
      // If AUTO tried CSS first and didn't find anything in subframe, also try TEXT in subframe
      if (selectorType == LiveElementSelectorType.AUTO && mappedType != "TEXT") {
        val textSubResult = querySubframeElement(trimmed, "TEXT", requireVisible)
        if (textSubResult != null) {
          val subMatched = if (requireVisible) textSubResult.exists && textSubResult.visible else textSubResult.exists
          if (subMatched) return textSubResult
        }
      }
    }

    return mainResult
  }

  override suspend fun checkImageAtLocation(
    regionX: Float,
    regionY: Float,
    regionWidth: Float,
    regionHeight: Float,
    mode: ImageLocationDetectionMode,
    expectedText: String?,
    referenceImageUri: String?,
    minConfidence: Float,
  ): LiveVisualProbeResult {
    val rx = regionX.coerceIn(0f, 1f)
    val ry = regionY.coerceIn(0f, 1f)
    val rw = regionWidth.coerceIn(0.01f, 1f - rx)
    val rh = regionHeight.coerceIn(0.01f, 1f - ry)
    val region = NormalizedRect(
      left = rx,
      top = ry,
      right = (rx + rw).coerceIn(rx + 0.01f, 1f),
      bottom = (ry + rh).coerceIn(ry + 0.01f, 1f),
    )

    if (!expectedText.isNullOrBlank()) {
      VisualSafetyClassifier.detectCaptchaBlockReason(expectedText)?.let { reason ->
        throw IllegalStateException(reason)
      }
    }

    return when (mode) {
      ImageLocationDetectionMode.TEXT_IN_REGION -> checkTextInRegion(region, expectedText.orEmpty(), minConfidence)
      ImageLocationDetectionMode.REFERENCE_IMAGE -> checkReferenceImageInRegion(region, referenceImageUri.orEmpty(), minConfidence)
      ImageLocationDetectionMode.ANY_IMAGE_OR_VISUAL -> checkAnyImageOrVisualInRegion(region, expectedText, minConfidence)
    }
  }

  override suspend fun getPageSnapshot(): LivePageSnapshot {
    val fallbackUrl = port.currentUrl
    if (port.isDestroyed || !port.isJavaScriptEnabled) {
      return LivePageSnapshot(url = fallbackUrl)
    }
    val script = """
      (function() {
        try {
          var url = String(window.location && window.location.href ? window.location.href : '');
          var title = String(document.title || '');
          var bodyText = '';
          if (document.body) {
            bodyText = String(document.body.innerText || document.body.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 12000);
          }
          return JSON.stringify({ url: url, title: title, visibleText: bodyText });
        } catch (e) {
          return JSON.stringify({ url: '', title: '', visibleText: '' });
        }
      })();
    """.trimIndent()
    val res = jsBridge.evaluateScript(
      port = port,
      script = script,
      expectedProfileId = expectedProfileId,
      expectedTabId = expectedTabId,
      timeoutMillis = 3_000L,
      allowNavigation = true,
    )
    val obj = (res as? AppResult.Success)?.value?.let(::parseJsonObject) ?: return LivePageSnapshot(url = fallbackUrl)
    return LivePageSnapshot(
      url = obj.optString("url", "").ifBlank { fallbackUrl },
      title = obj.optString("title", ""),
      visibleText = obj.optString("visibleText", ""),
    )
  }

  private suspend fun queryMainFrameElement(
    selector: String,
    selectorType: LiveElementSelectorType,
    requireVisible: Boolean,
  ): LiveElementProbeResult {
    if (port.isDestroyed || !port.isJavaScriptEnabled) {
      return LiveElementProbeResult(exists = false, visible = false, matchCount = 0)
    }
    val selectorJson = JsonPrimitive(selector).toString()
    val typeJson = JsonPrimitive(selectorType.name).toString()
    val script = """
      (function() {
        var sel = $selectorJson;
        var mode = $typeJson;
        var requireVis = ${if (requireVisible) "true" else "false"};
        function isVisible(el) {
          if (!el || !el.isConnected) return false;
          try {
            var st = window.getComputedStyle(el);
            if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) <= 0.01) return false;
            var r = el.getBoundingClientRect();
            return r.width > 0 && r.height > 0;
          } catch (e) { return false; }
        }
        function isEnabled(el) {
          if (!el) return false;
          return !el.disabled && el.getAttribute('aria-disabled') !== 'true';
        }
        function readSafeText(el) {
          if (!el) return '';
          var tag = (el.tagName || '').toLowerCase();
          var inputType = (el.getAttribute && (el.getAttribute('type') || '')).toLowerCase();
          if (tag === 'input' && inputType === 'password') return '';
          var raw = (el.innerText || el.value || el.getAttribute('aria-label') || el.getAttribute('alt') || el.textContent || '');
          return String(raw).replace(/\s+/g, ' ').trim().slice(0, 1000);
        }
        function collectRoots(doc, out) {
          if (!doc) return;
          out.push(doc);
          try {
            var all = doc.querySelectorAll('*');
            for (var i = 0; i < all.length && out.length < 40; i++) {
              var n = all[i];
              if (n.shadowRoot) collectRoots(n.shadowRoot, out);
              if ((n.tagName || '').toLowerCase() === 'iframe') {
                try {
                  if (n.contentDocument) collectRoots(n.contentDocument, out);
                } catch (crossErr) {}
              }
            }
          } catch (e) {}
        }
        var roots = [];
        collectRoots(document, roots);

        function matchByCss(q) {
          var found = [];
          for (var r = 0; r < roots.length; r++) {
            try {
              var list = roots[r].querySelectorAll(q);
              for (var i = 0; i < list.length; i++) found.push(list[i]);
            } catch (e) {}
          }
          return found;
        }
        function matchById(idRaw) {
          var clean = idRaw.replace(/^#/, '');
          var found = [];
          for (var r = 0; r < roots.length; r++) {
            try {
              if (roots[r].getElementById) {
                var el = roots[r].getElementById(clean);
                if (el) found.push(el);
              } else {
                var el2 = roots[r].querySelector('#' + CSS.escape(clean));
                if (el2) found.push(el2);
              }
            } catch (e) {}
          }
          return found;
        }
        function matchByXPath(xp) {
          var found = [];
          try {
            var snap = document.evaluate(xp, document, null, XPathResult.ORDERED_NODE_SNAPSHOT_TYPE, null);
            for (var i = 0; i < snap.snapshotLength; i++) {
              var item = snap.snapshotItem(i);
              if (item && item.nodeType === 1) found.push(item);
            }
          } catch (e) {}
          return found;
        }
        function matchByAria(target) {
          var needle = target.toLowerCase();
          var found = [];
          for (var r = 0; r < roots.length; r++) {
            try {
              var list = roots[r].querySelectorAll('[aria-label], [title], [alt]');
              for (var i = 0; i < list.length; i++) {
                var el = list[i];
                var a = (el.getAttribute('aria-label') || el.getAttribute('title') || el.getAttribute('alt') || '').trim().toLowerCase();
                if (a && (a === needle || a.indexOf(needle) !== -1)) found.push(el);
              }
            } catch (e) {}
          }
          return found;
        }
        function matchByText(target) {
          var needle = target.toLowerCase();
          var exact = [];
          var partial = [];
          for (var r = 0; r < roots.length; r++) {
            try {
              var list = roots[r].querySelectorAll('button, a, input, textarea, select, label, span, div, p, h1, h2, h3, h4, h5, h6, li, td, th, [role="button"], [role="link"], [role="tab"]');
              for (var i = 0; i < list.length; i++) {
                var el = list[i];
                var txt = readSafeText(el).toLowerCase();
                if (!txt) continue;
                if (txt === needle) {
                  exact.push(el);
                } else if (txt.indexOf(needle) !== -1 && txt.length <= needle.length + 120) {
                  partial.push(el);
                }
              }
            } catch (e) {}
          }
          return exact.length > 0 ? exact : partial;
        }

        var matches = [];
        if (mode === 'CSS') {
          matches = matchByCss(sel);
        } else if (mode === 'ID') {
          matches = matchById(sel);
        } else if (mode === 'XPATH') {
          matches = matchByXPath(sel);
        } else if (mode === 'ARIA_LABEL') {
          matches = matchByAria(sel);
        } else if (mode === 'TEXT') {
          matches = matchByText(sel);
        } else {
          if (sel.indexOf('//') === 0 || sel.indexOf('(') === 0) {
            matches = matchByXPath(sel);
          }
          if (matches.length === 0) matches = matchByCss(sel);
          if (matches.length === 0 && /^[a-zA-Z_][a-zA-Z0-9_-]*$/.test(sel)) matches = matchById(sel);
          if (matches.length === 0) matches = matchByAria(sel);
          if (matches.length === 0) matches = matchByText(sel);
        }

        if (matches.length === 0) {
          return JSON.stringify({ exists: false, visible: false, enabled: false, matchCount: 0, text: '' });
        }

        var visibleMatches = [];
        for (var j = 0; j < matches.length; j++) {
          if (isVisible(matches[j])) visibleMatches.push(matches[j]);
        }
        var chosen = visibleMatches.length > 0 ? visibleMatches[0] : matches[0];
        var vis = isVisible(chosen);
        return JSON.stringify({
          exists: true,
          visible: vis,
          enabled: isEnabled(chosen),
          matchCount: requireVis ? visibleMatches.length : matches.length,
          text: readSafeText(chosen)
        });
      })();
    """.trimIndent()

    val res = jsBridge.evaluateScript(
      port = port,
      script = script,
      expectedProfileId = expectedProfileId,
      expectedTabId = expectedTabId,
      timeoutMillis = 3_500L,
      allowNavigation = true,
    )
    val obj = (res as? AppResult.Success)?.value?.let(::parseJsonObject)
      ?: return LiveElementProbeResult(exists = false, visible = false, matchCount = 0)

    return LiveElementProbeResult(
      exists = obj.optBoolean("exists", false),
      visible = obj.optBoolean("visible", false),
      enabled = obj.optBoolean("enabled", true),
      matchCount = obj.optInt("matchCount", 0),
      text = obj.optString("text", "").takeIf { it.isNotEmpty() },
      frameSource = "main",
    )
  }

  private suspend fun querySubframeElement(
    selector: String,
    selectorType: String,
    requireVisible: Boolean,
  ): LiveElementProbeResult? {
    val bridge = port.subframeBridge ?: return null
    val cmdJson = buildJsonObject {
      put("cmd", "inspect_target")
      put("selectorType", selectorType)
      put("selectorValue", selector)
      put("scrollIntoView", false)
    }.toString()
    val replies = bridge.dispatchCommandToAll(
      commandJson = cmdJson,
      timeoutMillis = 2_500L,
    )
    for (reply in replies) {
      if (!reply.ok || reply.payloadJson.isNullOrBlank()) continue
      val json = runCatching { JSONObject(reply.payloadJson) }.getOrNull() ?: continue
      val status = json.optString("status", "")
      if (status == "NOT_FOUND" || status == "ERROR") continue
      val visible = json.optBoolean("visible", true)
      val enabled = json.optBoolean("enabled", true)
      val matchCount = json.optInt("matchCount", 1)
      val text = json.optString("text", "")
        .ifBlank { json.optString("ariaLabel", "") }
        .takeIf { it.isNotEmpty() }
      val exists = matchCount > 0 || status == "FOUND" || status == "AMBIGUOUS"
      val matched = if (requireVisible) exists && visible else exists
      if (matched) {
        return LiveElementProbeResult(
          exists = exists,
          visible = visible,
          enabled = enabled,
          matchCount = if (requireVisible && !visible) 0 else matchCount,
          text = text,
          frameSource = reply.frameId.ifBlank { "subframe" },
        )
      }
    }
    return null
  }

  private suspend fun checkTextInRegion(
    region: NormalizedRect,
    expectedText: String,
    minConfidence: Float,
  ): LiveVisualProbeResult {
    val needle = expectedText.trim()
    if (needle.isEmpty()) {
      return LiveVisualProbeResult(detected = false, confidence = 0f, detail = "Expected text is empty.")
    }
    val recognizer = ocrTextRecognizer
      ?: return LiveVisualProbeResult(detected = false, confidence = 0f, detail = "On-device OCR recognizer unavailable.")
    val capture = port.captureVisibleScreenshot()
    val screenshot = (capture as? AppResult.Success)?.value
      ?: return LiveVisualProbeResult(detected = false, confidence = 0f, detail = "Could not capture visible WebView screenshot.")
    try {
      val ocrResult = recognizer.recognize(screenshot)
      val ocr = (ocrResult as? AppResult.Success)?.value
        ?: return LiveVisualProbeResult(detected = false, confidence = 0f, detail = "OCR analysis failed.")
      val intersectingLines = ocr.lines.filter { line ->
        rectsIntersect(line.normalizedBounds, region)
      }
      val matchingLines = intersectingLines.filter { line ->
        line.text.contains(needle, ignoreCase = true)
      }
      val bestLine = matchingLines.maxByOrNull { it.confidence }
      if (bestLine != null && bestLine.confidence >= minConfidence) {
        return LiveVisualProbeResult(
          detected = true,
          confidence = bestLine.confidence,
          matchedText = bestLine.text,
          detail = "Detected OCR text '${bestLine.text}' in region.",
        )
      }
      // Also check combined multi-line text inside the region
      val combinedRegionText = intersectingLines.joinToString(" ") { it.text }.trim()
      if (combinedRegionText.contains(needle, ignoreCase = true)) {
        val avgConf = intersectingLines.map { it.confidence }.average().toFloat().coerceIn(0f, 1f)
        if (avgConf >= minConfidence) {
          return LiveVisualProbeResult(
            detected = true,
            confidence = avgConf,
            matchedText = combinedRegionText.take(120),
            detail = "Detected multi-line OCR text in region.",
          )
        }
      }
      return LiveVisualProbeResult(
        detected = false,
        confidence = bestLine?.confidence ?: 0f,
        matchedText = combinedRegionText.take(80).takeIf { it.isNotEmpty() },
        detail = "Expected text '$needle' not found in target region.",
      )
    } finally {
      runCatching { screenshot.bitmap?.recycle() }
    }
  }

  private suspend fun checkReferenceImageInRegion(
    region: NormalizedRect,
    referenceImageUri: String,
    minConfidence: Float,
  ): LiveVisualProbeResult {
    val loader = referenceBitmapLoader
      ?: return LiveVisualProbeResult(detected = false, confidence = 0f, detail = "Reference image loader unavailable.")
    val refBitmap = loader.loadBitmap(referenceImageUri)
      ?: return LiveVisualProbeResult(detected = false, confidence = 0f, detail = "Could not load selected reference image.")
    val capture = port.captureVisibleScreenshot()
    val screenshot = (capture as? AppResult.Success)?.value
    val screenBitmap = screenshot?.bitmap
    if (screenBitmap == null || screenBitmap.isRecycled) {
      runCatching { refBitmap.recycle() }
      return LiveVisualProbeResult(detected = false, confidence = 0f, detail = "Could not capture visible WebView screenshot.")
    }
    var cropped: Bitmap? = null
    return try {
      cropped = cropNormalizedRegion(screenBitmap, region)
        ?: return LiveVisualProbeResult(detected = false, confidence = 0f, detail = "Invalid screenshot crop region.")
      val similarity = computeBitmapSimilarity(cropped, refBitmap)
      LiveVisualProbeResult(
        detected = similarity >= minConfidence,
        confidence = similarity,
        detail = "Reference image similarity ${(similarity * 100f).roundToInt()}% (threshold ${(minConfidence * 100f).roundToInt()}%).",
      )
    } finally {
      runCatching { cropped?.recycle() }
      runCatching { screenBitmap.recycle() }
      runCatching { refBitmap.recycle() }
    }
  }

  private suspend fun checkAnyImageOrVisualInRegion(
    region: NormalizedRect,
    optionalLabelHint: String?,
    minConfidence: Float,
  ): LiveVisualProbeResult {
    // 1. Check live DOM media/image elements intersecting the normalized viewport region
    val domHit = checkDomMediaAtRegion(region, optionalLabelHint)
    if (domHit != null && domHit.detected) {
      return domHit
    }

    // If user explicitly required an alt/label filter on an image, also check OCR inside region
    if (!optionalLabelHint.isNullOrBlank()) {
      val ocrFallback = checkTextInRegion(region, optionalLabelHint, minConfidence)
      if (ocrFallback.detected) return ocrFallback
      return LiveVisualProbeResult(
        detected = false,
        confidence = ocrFallback.confidence,
        detail = "No image matching '$optionalLabelHint' detected at location.",
      )
    }

    // 2. Analyze actual WebView screenshot pixels in the normalized region (works even for
    // cross-origin iframes, WebGL/canvas drawings, and CSS/image sprites)
    val capture = port.captureVisibleScreenshot()
    val screenshot = (capture as? AppResult.Success)?.value
    val screenBitmap = screenshot?.bitmap
      ?: return LiveVisualProbeResult(detected = false, confidence = 0f, detail = "Screenshot capture unavailable.")
    var cropped: Bitmap? = null
    return try {
      cropped = cropNormalizedRegion(screenBitmap, region)
        ?: return LiveVisualProbeResult(detected = false, confidence = 0f, detail = "Region outside viewport bounds.")
      val visualScore = computeVisualContentScore(cropped)
      LiveVisualProbeResult(
        detected = visualScore >= minConfidence.coerceAtMost(0.55f),
        confidence = visualScore,
        detail = "Region visual richness ${(visualScore * 100f).roundToInt()}%.",
      )
    } finally {
      runCatching { cropped?.recycle() }
      runCatching { screenBitmap.recycle() }
    }
  }

  private suspend fun checkDomMediaAtRegion(
    region: NormalizedRect,
    optionalLabelHint: String?,
  ): LiveVisualProbeResult? {
    if (port.isDestroyed || !port.isJavaScriptEnabled) return null
    val hintJson = JsonPrimitive(optionalLabelHint.orEmpty()).toString()
    val script = """
      (function() {
        var vw = window.innerWidth || document.documentElement.clientWidth || 1;
        var vh = window.innerHeight || document.documentElement.clientHeight || 1;
        var rx1 = ${region.left} * vw, ry1 = ${region.top} * vh;
        var rx2 = ${region.right} * vw, ry2 = ${region.bottom} * vh;
        var hint = $hintJson.trim().toLowerCase();
        var nodes = document.querySelectorAll('img, svg, canvas, video, picture, [role="img"], [style*="background-image"]');
        var bestLabel = '';
        var hits = 0;
        for (var i = 0; i < nodes.length; i++) {
          var el = nodes[i];
          try {
            var st = window.getComputedStyle(el);
            if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) <= 0.01) continue;
            var tag = (el.tagName || '').toLowerCase();
            if (tag === 'img' && (!el.complete || (el.naturalWidth || 0) === 0)) continue;
            var r = el.getBoundingClientRect();
            if (r.width <= 1 || r.height <= 1) continue;
            var intersects = r.right > rx1 && r.left < rx2 && r.bottom > ry1 && r.top < ry2;
            if (!intersects) continue;
            var label = (el.getAttribute('alt') || el.getAttribute('aria-label') || el.getAttribute('title') || el.getAttribute('src') || '').toLowerCase();
            if (hint && label.indexOf(hint) === -1) continue;
            hits++;
            if (!bestLabel) bestLabel = (el.getAttribute('alt') || el.getAttribute('aria-label') || tag);
          } catch (e) {}
        }
        return JSON.stringify({ detected: hits > 0, count: hits, label: bestLabel });
      })();
    """.trimIndent()
    val res = jsBridge.evaluateScript(
      port = port,
      script = script,
      expectedProfileId = expectedProfileId,
      expectedTabId = expectedTabId,
      timeoutMillis = 2_500L,
      allowNavigation = true,
    )
    val obj = (res as? AppResult.Success)?.value?.let(::parseJsonObject) ?: return null
    val detected = obj.optBoolean("detected", false)
    val label = obj.optString("label", "")
    return LiveVisualProbeResult(
      detected = detected,
      confidence = if (detected) 0.95f else 0f,
      matchedText = label.takeIf { it.isNotEmpty() },
      detail = if (detected) "Detected visual media element ($label) in target region." else "",
    )
  }

  private fun inferAutoSelectorType(selector: String): String = when {
    selector.startsWith("//") || selector.startsWith("(") -> "XPATH"
    selector.startsWith("#") || selector.startsWith(".") || selector.contains("[") || selector.contains(">") -> "CSS"
    else -> "CSS"
  }

  private fun rectsIntersect(a: NormalizedRect, b: NormalizedRect): Boolean =
    a.right > b.left && a.left < b.right && a.bottom > b.top && a.top < b.bottom

  private fun parseJsonObject(raw: String?): JSONObject? {
    if (raw.isNullOrBlank() || raw == "null") return null
    val trimmed = raw.trim()
    val unwrapped = if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
      runCatching { JSONTokener(trimmed).nextValue() as? String }.getOrNull() ?: trimmed
    } else {
      trimmed
    }
    return runCatching { JSONObject(unwrapped) }.getOrNull()
  }

  companion object {
    internal fun cropNormalizedRegion(bitmap: Bitmap, region: NormalizedRect): Bitmap? {
      if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
      val left = (region.left * bitmap.width).roundToInt().coerceIn(0, bitmap.width - 1)
      val top = (region.top * bitmap.height).roundToInt().coerceIn(0, bitmap.height - 1)
      val right = (region.right * bitmap.width).roundToInt().coerceIn(left + 1, bitmap.width)
      val bottom = (region.bottom * bitmap.height).roundToInt().coerceIn(top + 1, bitmap.height)
      val w = (right - left).coerceAtLeast(1)
      val h = (bottom - top).coerceAtLeast(1)
      return runCatching { Bitmap.createBitmap(bitmap, left, top, w, h) }.getOrNull()
    }

    /**
     * Computes a calibrated 0..1 visual richness score over a cropped bitmap region by measuring
     * luminance dispersion, multi-hue color diversity, and spatial edge energy so solid/blank
     * background panels score near 0 while rendered images/icons/charts score high.
     */
    internal fun computeVisualContentScore(bitmap: Bitmap): Float {
      if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return 0f
      val grid = 16
      val cols = min(grid, bitmap.width)
      val rows = min(grid, bitmap.height)
      val count = cols * rows
      if (count <= 1) return 0f

      val lum = FloatArray(count)
      val distinctColors = HashSet<Int>()
      var sumLum = 0f
      var idx = 0
      for (r in 0 until rows) {
        val y = ((r + 0.5f) * bitmap.height / rows).toInt().coerceIn(0, bitmap.height - 1)
        for (c in 0 until cols) {
          val x = ((c + 0.5f) * bitmap.width / cols).toInt().coerceIn(0, bitmap.width - 1)
          val px = bitmap.getPixel(x, y)
          val cr = Color.red(px)
          val cg = Color.green(px)
          val cb = Color.blue(px)
          val l = (0.299f * cr + 0.587f * cg + 0.114f * cb) / 255f
          lum[idx++] = l
          sumLum += l
          // Quantize to 4-bit per channel for distinct visual color diversity
          distinctColors.add(((cr ushr 4) shl 8) or ((cg ushr 4) shl 4) or (cb ushr 4))
        }
      }

      val mean = sumLum / count
      var variance = 0f
      for (v in lum) {
        val d = v - mean
        variance += d * d
      }
      val stdDev = sqrt(variance / count)

      var edgeSum = 0f
      var edgeSamples = 0
      for (r in 0 until rows) {
        for (c in 0 until cols) {
          val cur = lum[r * cols + c]
          if (c + 1 < cols) {
            edgeSum += abs(cur - lum[r * cols + (c + 1)])
            edgeSamples++
          }
          if (r + 1 < rows) {
            edgeSum += abs(cur - lum[(r + 1) * cols + c])
            edgeSamples++
          }
        }
      }
      val meanEdge = if (edgeSamples > 0) edgeSum / edgeSamples else 0f
      val colorDiversity = (distinctColors.size.toFloat() / max(4f, count * 0.25f)).coerceIn(0f, 1f)
      val contrastScore = (stdDev / 0.14f).coerceIn(0f, 1f)
      val edgeScore = (meanEdge / 0.08f).coerceIn(0f, 1f)
      return (0.40f * contrastScore + 0.35f * edgeScore + 0.25f * colorDiversity).coerceIn(0f, 1f)
    }

    /**
     * Computes a combined pixel-proximity + normalized grayscale cross-correlation + color histogram
     * intersection score in [0f, 1f] between two bitmaps.
     */
    internal fun computeBitmapSimilarity(candidate: Bitmap, reference: Bitmap): Float {
      val size = 24
      val scaledA = Bitmap.createScaledBitmap(candidate, size, size, true)
      val scaledB = Bitmap.createScaledBitmap(reference, size, size, true)
      try {
        val total = size * size
        val lumA = FloatArray(total)
        val lumB = FloatArray(total)
        val histA = IntArray(64)
        val histB = IntArray(64)
        var sumAbsChannelDiff = 0.0
        var sumA = 0.0
        var sumB = 0.0

        var idx = 0
        for (y in 0 until size) {
          for (x in 0 until size) {
            val pa = scaledA.getPixel(x, y)
            val pb = scaledB.getPixel(x, y)
            val ra = Color.red(pa); val ga = Color.green(pa); val ba = Color.blue(pa)
            val rb = Color.red(pb); val gb = Color.green(pb); val bb = Color.blue(pb)

            sumAbsChannelDiff += (abs(ra - rb) + abs(ga - gb) + abs(ba - bb)) / (3.0 * 255.0)
            val la = (0.299f * ra + 0.587f * ga + 0.114f * ba) / 255f
            val lb = (0.299f * rb + 0.587f * gb + 0.114f * bb) / 255f
            lumA[idx] = la
            lumB[idx] = lb
            sumA += la
            sumB += lb

            val binA = ((ra ushr 6) shl 4) or ((ga ushr 6) shl 2) or (ba ushr 6)
            val binB = ((rb ushr 6) shl 4) or ((gb ushr 6) shl 2) or (bb ushr 6)
            histA[binA]++
            histB[binB]++
            idx++
          }
        }

        val pixelProximity = (1.0 - (sumAbsChannelDiff / total)).coerceIn(0.0, 1.0)
        var histIntersection = 0
        for (i in 0 until 64) {
          histIntersection += min(histA[i], histB[i])
        }
        val histScore = (histIntersection.toDouble() / total).coerceIn(0.0, 1.0)

        val meanA = sumA / total
        val meanB = sumB / total
        var cov = 0.0
        var varA = 0.0
        var varB = 0.0
        for (i in 0 until total) {
          val da = lumA[i] - meanA
          val db = lumB[i] - meanB
          cov += da * db
          varA += da * da
          varB += db * db
        }
        val corrScore = if (varA > 1e-6 && varB > 1e-6) {
          ((cov / sqrt(varA * varB)) + 1.0) * 0.5
        } else {
          // Both flat images: rely on pixel proximity
          pixelProximity
        }

        return (0.45 * pixelProximity + 0.30 * histScore + 0.25 * corrScore).toFloat().coerceIn(0f, 1f)
      } finally {
        if (scaledA !== candidate) runCatching { scaledA.recycle() }
        if (scaledB !== reference) runCatching { scaledB.recycle() }
      }
    }
  }
}
