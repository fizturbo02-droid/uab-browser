package com.uab.visual

import java.net.URI
import kotlin.math.abs

/**
 * Validates that an OCR inspection snapshot or captured screenshot is still fresh relative to the
 * active WebView state. Rejects stale results after navigation, WebView recreation, tab switching,
 * hash mismatch, or expiration.
 */
class VisualStalenessGuard(
  private val defaultMaxAgeMillis: Long = DEFAULT_AUTOMATION_MAX_AGE_MILLIS,
) {

  fun validateSnapshot(
    snapshot: OcrInspectionSnapshot,
    liveViewport: ViewportMetadata,
    nowMillis: Long = System.currentTimeMillis(),
    maxAgeMillis: Long = defaultMaxAgeMillis,
    expectedContentHash: String? = null,
    rejectOnScrollOrResize: Boolean = false,
  ): VisualStalenessCheckResult {
    if (snapshot.isStale) {
      return VisualStalenessCheckResult.Stale(
        snapshot.staleReason ?: "OCR snapshot was already invalidated.",
      )
    }

    return validateCaptureMetadata(
      captured = snapshot.metadata,
      liveViewport = liveViewport,
      nowMillis = nowMillis,
      maxAgeMillis = maxAgeMillis,
      expectedContentHash = expectedContentHash,
      rejectOnScrollOrResize = rejectOnScrollOrResize,
    )
  }

  fun validateCaptureMetadata(
    captured: ScreenshotCaptureMetadata,
    liveViewport: ViewportMetadata,
    nowMillis: Long = System.currentTimeMillis(),
    maxAgeMillis: Long = defaultMaxAgeMillis,
    expectedContentHash: String? = null,
    rejectOnScrollOrResize: Boolean = false,
  ): VisualStalenessCheckResult {
    val capVp = captured.viewport
    if (!capVp.isValid()) {
      return VisualStalenessCheckResult.Stale("Captured viewport metadata is invalid.")
    }
    if (!liveViewport.isValid()) {
      return VisualStalenessCheckResult.Stale("Live WebView viewport is unavailable or collapsed.")
    }

    // 1. WebView instance / tab identity mismatch
    if (capVp.webViewInstanceId.isNotBlank() &&
      liveViewport.webViewInstanceId.isNotBlank() &&
      capVp.webViewInstanceId != liveViewport.webViewInstanceId
    ) {
      return VisualStalenessCheckResult.Stale(
        "Active WebView instance changed after screenshot capture.",
      )
    }

    // 2. Navigation generation change
    if (liveViewport.navigationGeneration != capVp.navigationGeneration) {
      return VisualStalenessCheckResult.Stale(
        "Page navigation occurred after screenshot capture (generation ${capVp.navigationGeneration} -> ${liveViewport.navigationGeneration}).",
      )
    }

    // 3. Normalized URL change
    val capturedUrl = normalizeComparisonUrl(capVp.pageUrl)
    val liveUrl = normalizeComparisonUrl(liveViewport.pageUrl)
    if (capturedUrl.isNotBlank() && liveUrl.isNotBlank() && capturedUrl != liveUrl) {
      return VisualStalenessCheckResult.Stale(
        "Page URL changed since screenshot capture.",
      )
    }

    // 4. Screenshot content hash mismatch (if caller requires identical frame)
    if (!expectedContentHash.isNullOrBlank() &&
      captured.contentHash.isNotBlank() &&
      captured.contentHash != expectedContentHash
    ) {
      return VisualStalenessCheckResult.Stale(
        "Screenshot content hash changed since verification.",
      )
    }

    // 5. Snapshot age check
    val ageMillis = nowMillis - capVp.capturedAtMillis
    if (capVp.capturedAtMillis > 0L && ageMillis > maxAgeMillis) {
      return VisualStalenessCheckResult.Stale(
        "OCR screenshot expired (${ageMillis}ms > ${maxAgeMillis}ms limit).",
      )
    }

    // 6. Optional strict scroll / viewport geometry drift check (used right before consequential taps)
    if (rejectOnScrollOrResize) {
      val scrollDeltaX = abs(liveViewport.scrollX - capVp.scrollX)
      val scrollDeltaY = abs(liveViewport.scrollY - capVp.scrollY)
      if (scrollDeltaX > MAX_STRICT_SCROLL_DELTA_PX || scrollDeltaY > MAX_STRICT_SCROLL_DELTA_PX) {
        return VisualStalenessCheckResult.Stale(
          "Viewport scrolled after OCR capture (dx=$scrollDeltaX, dy=$scrollDeltaY).",
        )
      }
      val widthDelta = abs(liveViewport.widthPx - capVp.widthPx)
      val heightDelta = abs(liveViewport.heightPx - capVp.heightPx)
      if (widthDelta > MAX_STRICT_VIEWPORT_DELTA_PX || heightDelta > MAX_STRICT_VIEWPORT_DELTA_PX) {
        return VisualStalenessCheckResult.Stale(
          "Viewport dimensions changed after OCR capture (${capVp.widthPx}x${capVp.heightPx} -> ${liveViewport.widthPx}x${liveViewport.heightPx}).",
        )
      }
    }

    return VisualStalenessCheckResult.Fresh
  }

  companion object {
    const val DEFAULT_AUTOMATION_MAX_AGE_MILLIS = 15_000L
    const val DEFAULT_INSPECTOR_MAX_AGE_MILLIS = 120_000L
    const val MAX_STRICT_SCROLL_DELTA_PX = 16
    const val MAX_STRICT_VIEWPORT_DELTA_PX = 24

    fun normalizeComparisonUrl(rawUrl: String): String {
      val trimmed = rawUrl.trim()
      if (trimmed.isBlank()) return ""
      return runCatching {
        val uri = URI(trimmed)
        val scheme = (uri.scheme ?: "").lowercase()
        val host = (uri.host ?: "").lowercase()
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val path = (uri.rawPath ?: "").trimEnd('/')
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        if (host.isNotBlank()) "$scheme://$host$port$path$query" else trimmed
      }.getOrElse { trimmed }
    }

    fun extractHost(rawUrl: String): String {
      val trimmed = rawUrl.trim()
      if (trimmed.isBlank()) return ""
      return runCatching { URI(trimmed).host?.lowercase().orEmpty() }.getOrDefault("")
    }
  }
}
