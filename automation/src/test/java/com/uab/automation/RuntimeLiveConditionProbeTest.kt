package com.uab.automation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.uab.conditions.ImageLocationDetectionMode
import com.uab.conditions.LiveElementSelectorType
import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.inspector.SubframeBridgePort
import com.uab.inspector.SubframeCommandResult
import com.uab.inspector.SubframeEndpointInfo
import com.uab.inspector.SubframeRecordedEventEnvelope
import com.uab.visual.CapturedWebViewScreenshot
import com.uab.visual.ScreenshotCaptureMetadata
import com.uab.visual.ViewportMetadata
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RuntimeLiveConditionProbeTest {

  private val testDispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Unconfined
    override val io: CoroutineDispatcher = Dispatchers.Unconfined
    override val default: CoroutineDispatcher = Dispatchers.Unconfined
  }

  private fun createRichBitmap(width: Int = 64, height: Int = 64): Bitmap {
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(width * height)
    for (y in 0 until height) {
      for (x in 0 until width) {
        val r = ((x * 255) / width).coerceIn(0, 255)
        val g = ((y * 255) / height).coerceIn(0, 255)
        val b = if (((x / 8) + (y / 8)) % 2 == 0) 220 else 30
        pixels[y * width + x] = Color.rgb(r, g, b)
      }
    }
    bmp.setPixels(pixels, 0, width, 0, 0, width, height)
    return bmp
  }

  private fun createBlankBitmap(width: Int = 64, height: Int = 64, color: Int = Color.WHITE): Bitmap {
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(width * height) { color }
    bmp.setPixels(pixels, 0, width, 0, 0, width, height)
    return bmp
  }

  @Test
  fun `bitmap visual content score distinguishes rendered graphic from solid blank region`() {
    val rich = createRichBitmap()
    val blank = createBlankBitmap()
    try {
      val richScore = RuntimeLiveConditionProbe.computeVisualContentScore(rich)
      val blankScore = RuntimeLiveConditionProbe.computeVisualContentScore(blank)
      assertTrue("Expected rich graphic score > 0.55 but was $richScore", richScore > 0.55f)
      assertTrue("Expected blank score < 0.15 but was $blankScore", blankScore < 0.15f)
    } finally {
      rich.recycle()
      blank.recycle()
    }
  }

  @Test
  fun `bitmap similarity matches identical reference image and rejects different image`() {
    val imgA = createRichBitmap()
    val imgSame = createRichBitmap()
    val imgDifferent = createBlankBitmap(color = Color.BLACK)
    try {
      val sameScore = RuntimeLiveConditionProbe.computeBitmapSimilarity(imgA, imgSame)
      val diffScore = RuntimeLiveConditionProbe.computeBitmapSimilarity(imgA, imgDifferent)
      assertTrue("Expected identical similarity > 0.95 but was $sameScore", sameScore > 0.95f)
      assertTrue("Expected dissimilar score < 0.55 but was $diffScore", diffScore < 0.55f)
    } finally {
      imgA.recycle()
      imgSame.recycle()
      imgDifferent.recycle()
    }
  }

  @Test
  fun `probe checks internet connectivity, cross-origin subframe elements, and reference image at location`() = runTest {
    val screenshotBmp = createRichBitmap(100, 100)
    val refBmp = createRichBitmap(100, 100)

    val fakeResult = SubframeCommandResult(
      ok = true,
      frameToken = "xf_1",
      frameId = "xframe:flow-tool",
      origin = "https://tool.scf.usercontent.goog",
      url = "https://tool.scf.usercontent.goog/tool",
      payloadJson = """{"status":"FOUND","visible":true,"enabled":true,"matchCount":1,"text":"Run Tool"}""",
    )
    val fakeSubframeBridge = object : SubframeBridgePort {
      override fun listSubframes(): List<SubframeEndpointInfo> = listOf(
        SubframeEndpointInfo(
          frameToken = "xf_1",
          frameId = "xframe:flow-tool",
          origin = "https://tool.scf.usercontent.goog",
          url = "https://tool.scf.usercontent.goog/tool",
        )
      )
      override fun syncRecordingState(sessionId: String?, active: Boolean, paused: Boolean) {}
      override fun drainRecordedEvents(sessionId: String): List<SubframeRecordedEventEnvelope> = emptyList()
      override suspend fun dispatchCommand(
        commandJson: String,
        targetFrameId: String?,
        targetUrlHint: String?,
        targetFrameToken: String?,
        timeoutMillis: Long,
      ): SubframeCommandResult = fakeResult
      override suspend fun dispatchCommandToAll(
        commandJson: String,
        timeoutMillis: Long,
      ): List<SubframeCommandResult> = listOf(fakeResult)
      override fun broadcastCommand(commandJson: String) {}
    }

    val fakePort = object : AutomationWebViewPort {
      override val tabId: String = "tab1"
      override val profileId: String = "prof1"
      override val currentUrl: String = "https://flow.google.com/project/1/tool/2"
      override val navigationGeneration: Long = 1L
      override val isDestroyed: Boolean = false
      override val isJavaScriptEnabled: Boolean = true
      override val webViewInstanceId: String = "wv1"
      override val isLoading: Boolean = false
      override val subframeBridge: SubframeBridgePort = fakeSubframeBridge

      override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
        // Main frame does not contain the Flow Tool button -> returns NOT_FOUND
        onResult("""{"exists":false,"visible":false,"enabled":false,"matchCount":0,"text":""}""")
      }

      override suspend fun captureVisibleScreenshot(maxDimensionPx: Int): AppResult<CapturedWebViewScreenshot> {
        val copy = screenshotBmp.copy(Bitmap.Config.ARGB_8888, false)
        return AppResult.Success(
          CapturedWebViewScreenshot(
            bitmap = copy,
            metadata = ScreenshotCaptureMetadata(
              bitmapWidthPx = copy.width,
              bitmapHeightPx = copy.height,
              captureScaleX = 1f,
              captureScaleY = 1f,
              contentHash = "hash",
              viewport = ViewportMetadata(
                widthPx = copy.width,
                heightPx = copy.height,
                scrollX = 0,
                scrollY = 0,
                density = 1f,
                scale = 1f,
                pageUrl = currentUrl,
                navigationGeneration = 1L,
                webViewInstanceId = webViewInstanceId,
              ),
            ),
          )
        )
      }
    }

    val connectivity = object : ConnectivityStatusProvider {
      override fun isInternetConnected(): Boolean = true
      override fun getNetworkType(): String = "WIFI"
    }
    val refLoader = object : ReferenceBitmapLoader {
      override suspend fun loadBitmap(uriOrPath: String): Bitmap = refBmp.copy(Bitmap.Config.ARGB_8888, false)
    }

    val probe = RuntimeLiveConditionProbe(
      port = fakePort,
      jsBridge = JavaScriptInspectionBridge(testDispatchers),
      expectedProfileId = "prof1",
      expectedTabId = "tab1",
      connectivityProvider = connectivity,
      referenceBitmapLoader = refLoader,
    )

    try {
      assertTrue(probe.isInternetConnected())
      assertEquals("WIFI", probe.getNetworkType())

      val elem = probe.checkElement("Run Tool", LiveElementSelectorType.TEXT, requireVisible = true)
      assertTrue(elem.exists)
      assertTrue(elem.visible)
      assertEquals("Run Tool", elem.text)
      assertEquals("xframe:flow-tool", elem.frameSource)

      val visualMatch = probe.checkImageAtLocation(
        regionX = 0f,
        regionY = 0f,
        regionWidth = 1f,
        regionHeight = 1f,
        mode = ImageLocationDetectionMode.REFERENCE_IMAGE,
        expectedText = null,
        referenceImageUri = "/tmp/ref.png",
        minConfidence = 0.85f,
      )
      assertTrue("Expected reference image match to succeed", visualMatch.detected)
      assertTrue(visualMatch.confidence >= 0.85f)

      val visualBlankMismatch = probe.checkImageAtLocation(
        regionX = 0f,
        regionY = 0f,
        regionWidth = 1f,
        regionHeight = 1f,
        mode = ImageLocationDetectionMode.ANY_IMAGE_OR_VISUAL,
        expectedText = "nonexistent-alt-filter",
        referenceImageUri = null,
        minConfidence = 0.70f,
      )
      assertFalse(visualBlankMismatch.detected)
    } finally {
      screenshotBmp.recycle()
      refBmp.recycle()
    }
  }
}
