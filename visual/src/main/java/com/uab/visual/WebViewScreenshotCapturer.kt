package com.uab.visual

import android.graphics.Bitmap
import android.graphics.Canvas
import android.webkit.WebView
import com.uab.core.AppResult
import com.uab.core.UabError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Bound in-app WebView capture port. Strictly scoped to the visible viewport of an active in-app
 * UAB WebView — never uses MediaProjection, AccessibilityService, or system-wide screen capture.
 */
interface WebViewScreenshotPort {
  val profileId: String
  val tabId: String
  val webViewInstanceId: String

  fun getLiveViewportMetadata(): ViewportMetadata
  suspend fun captureVisibleScreenshot(
    maxDimensionPx: Int = WebViewScreenshotCapturer.MAX_CAPTURE_DIMENSION_PX,
  ): AppResult<CapturedWebViewScreenshot>
}

interface WebViewScreenshotPortProvider {
  fun resolveScreenshotPort(profileId: String, tabId: String): WebViewScreenshotPort?
}

/**
 * Captures the currently visible viewport of an in-app Android WebView onto an in-memory Bitmap.
 */
object WebViewScreenshotCapturer {
  const val MAX_CAPTURE_DIMENSION_PX = 1440

  suspend fun captureVisibleWebView(
    webView: WebView,
    webViewInstanceId: String,
    navigationGeneration: Long,
    pageUrlOverride: String? = null,
    maxDimensionPx: Int = MAX_CAPTURE_DIMENSION_PX,
    nowMillis: () -> Long = { System.currentTimeMillis() },
  ): AppResult<CapturedWebViewScreenshot> = withContext(Dispatchers.Main.immediate) {
    val width = webView.width
    val height = webView.height
    if (width <= 0 || height <= 0) {
      return@withContext AppResult.Failure(
        UabError.Execution(
          "WebView is not currently visible or laid out (size=${width}x${height}). Open the Browser tab before capturing.",
        ),
      )
    }

    val safeMax = max(256, maxDimensionPx)
    val longestEdge = max(width, height)
    val downscale = if (longestEdge > safeMax) safeMax.toFloat() / longestEdge.toFloat() else 1f
    val bitmapWidth = max(1, (width * downscale).roundToInt())
    val bitmapHeight = max(1, (height * downscale).roundToInt())
    val scaleX = bitmapWidth.toFloat() / width.toFloat()
    val scaleY = bitmapHeight.toFloat() / height.toFloat()

    val scrollX = webView.scrollX
    val scrollY = webView.scrollY
    val density = webView.resources?.displayMetrics?.density?.takeIf { it > 0f } ?: 1f
    @Suppress("DEPRECATION")
    val webScale = runCatching { webView.scale }.getOrDefault(density).takeIf { it > 0f } ?: density
    val effectiveUrl = pageUrlOverride?.takeIf { it.isNotBlank() } ?: webView.url.orEmpty()
    val capturedAt = nowMillis()

    return@withContext try {
      val bitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
      val canvas = Canvas(bitmap)
      canvas.scale(scaleX, scaleY)
      canvas.translate(-scrollX.toFloat(), -scrollY.toFloat())
      webView.draw(canvas)

      val contentHash = computeSampledBitmapHash(bitmap)
      val viewport = ViewportMetadata(
        widthPx = width,
        heightPx = height,
        scrollX = scrollX,
        scrollY = scrollY,
        density = density,
        scale = webScale,
        pageUrl = effectiveUrl,
        navigationGeneration = navigationGeneration,
        webViewInstanceId = webViewInstanceId,
        capturedAtMillis = capturedAt,
      )
      AppResult.Success(
        CapturedWebViewScreenshot(
          bitmap = bitmap,
          metadata = ScreenshotCaptureMetadata(
            bitmapWidthPx = bitmapWidth,
            bitmapHeightPx = bitmapHeight,
            captureScaleX = scaleX,
            captureScaleY = scaleY,
            contentHash = contentHash,
            viewport = viewport,
          ),
        ),
      )
    } catch (oom: OutOfMemoryError) {
      AppResult.Failure(
        UabError.Execution("Insufficient memory to capture WebView viewport screenshot."),
      )
    } catch (t: Throwable) {
      AppResult.Failure(
        UabError.Execution("Failed to capture WebView screenshot: ${t.message ?: t::class.simpleName}"),
      )
    }
  }

  /**
   * Computes a fast deterministic SHA-256 fingerprint over a 16x16 pixel grid plus dimensions so
   * stale/changed frames can be detected without serializing full raw bitmaps.
   */
  fun computeSampledBitmapHash(bitmap: Bitmap): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val width = bitmap.width
    val height = bitmap.height
    digest.update("${width}x${height}:".toByteArray(Charsets.UTF_8))
    if (width > 0 && height > 0 && !bitmap.isRecycled) {
      val cols = minOf(16, width)
      val rows = minOf(16, height)
      val buffer = ByteArray(cols * rows * 4)
      var offset = 0
      for (r in 0 until rows) {
        val y = ((r + 0.5f) * height / rows).toInt().coerceIn(0, height - 1)
        for (c in 0 until cols) {
          val x = ((c + 0.5f) * width / cols).toInt().coerceIn(0, width - 1)
          val px = bitmap.getPixel(x, y)
          buffer[offset++] = (px ushr 24).toByte()
          buffer[offset++] = (px ushr 16).toByte()
          buffer[offset++] = (px ushr 8).toByte()
          buffer[offset++] = px.toByte()
        }
      }
      digest.update(buffer)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }
}
