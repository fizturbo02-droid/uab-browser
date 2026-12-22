package com.uab.visual

import com.uab.core.AppResult
import com.uab.storage.entities.VisualSelectorEntity
import com.uab.storage.repository.VisualSelectorPersistenceRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VisualOcrEngineAndResolverTest {

  @Test
  fun `OcrResultParser sorts blocks and lines deterministically and estimates conservative fallback confidence`() {
    val rawBlocks = listOf(
      RawOcrBlock(
        text = "Bottom Button",
        boundingBox = OcrBoundingBox(100, 600, 400, 680),
        lines = listOf(
          RawOcrLine(
            text = "Bottom Button",
            boundingBox = OcrBoundingBox(100, 600, 400, 680),
            confidence = null, // No ML Kit probability -> fallback conservative estimate
          ),
        ),
      ),
      RawOcrBlock(
        text = "Header Title\nSubtitle",
        boundingBox = OcrBoundingBox(50, 40, 500, 180),
        lines = listOf(
          RawOcrLine(
            text = "Subtitle",
            boundingBox = OcrBoundingBox(50, 120, 300, 170),
            confidence = 0.88f,
          ),
          RawOcrLine(
            text = "Header Title",
            boundingBox = OcrBoundingBox(50, 40, 480, 100),
            confidence = 0.96f,
          ),
        ),
      ),
    )

    val parsed = OcrResultParser.parse(
      rawBlocks = rawBlocks,
      bitmapWidthPx = 1000,
      bitmapHeightPx = 1000,
      processingTimeMillis = 24L,
      engineName = "MockOCR",
    )

    assertEquals(2, parsed.detectedBlockCount)
    assertEquals(3, parsed.detectedLineCount)
    assertEquals("Header Title", parsed.lines[0].text)
    assertEquals("Subtitle", parsed.lines[1].text)
    assertEquals("Bottom Button", parsed.lines[2].text)
    assertEquals(0.96f, parsed.lines[0].confidence, 0.001f)
    // Conservative fallback confidence must stay within [0.35, 0.78]
    assertTrue(parsed.lines[2].confidence in 0.35f..0.78f)
    assertEquals(0.05f, parsed.lines[0].normalizedBounds.left, 0.001f)
    assertEquals(0.48f, parsed.lines[0].normalizedBounds.right, 0.001f)
  }

  @Test
  fun `coordinate mapper accurately converts downscaled OCR pixels to WebView screen document and CSS coordinates`() {
    // Viewport is 1080x2160 at density 3.0, scale 1.0, scrolled down 400px; bitmap was downscaled 0.5x to 540x1080
    val metadata = ScreenshotCaptureMetadata(
      bitmapWidthPx = 540,
      bitmapHeightPx = 1080,
      captureScaleX = 0.5f,
      captureScaleY = 0.5f,
      contentHash = "h1",
      viewport = ViewportMetadata(
        widthPx = 1080,
        heightPx = 2160,
        scrollX = 20,
        scrollY = 400,
        density = 3.0f,
        scale = 1.0f,
        pageUrl = "https://shop.example.com/item",
        navigationGeneration = 1L,
        webViewInstanceId = "wv_1",
        capturedAtMillis = 10_000L,
      ),
    )
    // OCR box in 540x1080 bitmap: [100..200, 300..350] -> WebView px [200..400, 600..700]
    val ocrBox = OcrBoundingBox(left = 100, top = 300, right = 200, bottom = 350)
    val webViewBox = VisualCoordinateMapper.ocrToWebViewPx(ocrBox, metadata)
    assertEquals(OcrBoundingBox(200, 600, 400, 700), webViewBox)

    val tapPoint = VisualCoordinateMapper.computeTapPoint(ocrBox, metadata)
    assertEquals(300f, tapPoint.screenX, 0.5f)
    assertEquals(650f, tapPoint.screenY, 0.5f)
    assertEquals(320f, tapPoint.documentX, 0.5f)
    assertEquals(1050f, tapPoint.documentY, 0.5f)
    assertEquals(100f, tapPoint.cssX, 0.5f) // 300 / 3.0
    assertEquals(650f / 3f, tapPoint.cssY, 0.5f)
    assertEquals(300f / 1080f, tapPoint.normalizedX, 0.002f)
    assertEquals(650f / 2160f, tapPoint.normalizedY, 0.002f)
  }

  @Test
  fun `resolver projects selector across scroll offset and viewport resize and marks scroll and scale adjustment`() {
    val savedVp = ViewportMetadata(
      widthPx = 1000,
      heightPx = 2000,
      scrollX = 0,
      scrollY = 0,
      density = 2.0f,
      scale = 1.0f,
      pageUrl = "https://shop.example.com/products",
      navigationGeneration = 1L,
      webViewInstanceId = "wv_1",
      capturedAtMillis = 10_000L,
    )
    // Saved button originally at y=[1000..1100] (normalized 0.50..0.55)
    val selector = VisualSelectorDefinition(
      id = "vsel_next",
      name = "Next Page",
      profileId = "p1",
      targetDomain = "shop.example.com",
      expectedText = "Next Page",
      matchMode = VisualTextMatchMode.EXACT_IGNORE_CASE,
      minConfidence = 0.75f,
      boundingBox = OcrBoundingBox(200, 1000, 450, 1100),
      normalizedRegion = NormalizedRect(0.20f, 0.50f, 0.45f, 0.55f),
      viewportMetadata = savedVp,
    )

    // Current viewport scrolled down by 400px and slightly resized to 1080x2000 -> element now near y=600..700 (0.30..0.35)
    val liveVp = savedVp.copy(
      widthPx = 1080,
      heightPx = 2000,
      scrollY = 400,
      capturedAtMillis = 12_000L,
    )
    val snapshot = buildSnapshot(
      viewport = liveVp,
      lines = listOf(
        RawOcrLine("Next Page", OcrBoundingBox(216, 600, 486, 700), confidence = 0.94f),
      ),
    )

    val resolver = VisualTargetResolver()
    val outcome = resolver.resolve(selector, snapshot, liveViewport = liveVp, nowMillis = 12_500L)
    assertTrue("Expected Resolved but got $outcome", outcome is VisualTargetResolutionOutcome.Resolved)
    val resolved = outcome as VisualTargetResolutionOutcome.Resolved
    assertTrue(resolved.candidate.wasScrollAdjusted)
    assertTrue(resolved.candidate.wasViewportScaled)
    assertTrue(resolved.candidate.positionDriftFraction < 0.08f)
    assertEquals(351f, resolved.candidate.tapPoint.screenX, 2f)
    assertEquals(650f, resolved.candidate.tapPoint.screenY, 2f)
  }

  @Test
  fun `resolver enforces confidence threshold and returns LowConfidence when OCR confidence is too low`() {
    val vp = defaultViewport()
    val selector = VisualSelectorDefinition(
      id = "vsel_low",
      name = "Open Details",
      profileId = "p1",
      targetDomain = "shop.example.com",
      expectedText = "Open Details",
      matchMode = VisualTextMatchMode.CONTAINS_IGNORE_CASE,
      minConfidence = 0.80f,
      boundingBox = OcrBoundingBox(100, 200, 350, 260),
      normalizedRegion = NormalizedRect(0.10f, 0.20f, 0.35f, 0.26f),
      viewportMetadata = vp,
    )
    val snapshot = buildSnapshot(
      viewport = vp,
      lines = listOf(
        RawOcrLine("Open Details", OcrBoundingBox(100, 200, 350, 260), confidence = 0.58f),
      ),
    )

    val outcome = VisualTargetResolver().resolve(selector, snapshot, liveViewport = vp, nowMillis = 10_500L)
    assertTrue(outcome is VisualTargetResolutionOutcome.LowConfidence)
    val low = outcome as VisualTargetResolutionOutcome.LowConfidence
    assertEquals(0.58f, low.bestCandidate.ocrConfidence, 0.001f)
    assertEquals(0.80f, low.minRequiredConfidence, 0.001f)
  }

  @Test
  fun `resolver flags duplicate buttons as Ambiguous and resolves cleanly when anchorText disambiguates`() {
    val vp = defaultViewport()
    val snapshot = buildSnapshot(
      viewport = vp,
      lines = listOf(
        RawOcrLine("Basic Plan", OcrBoundingBox(80, 140, 320, 190), confidence = 0.95f),
        RawOcrLine("Select", OcrBoundingBox(100, 200, 260, 260), confidence = 0.95f),
        RawOcrLine("Pro Plan", OcrBoundingBox(80, 640, 320, 690), confidence = 0.95f),
        RawOcrLine("Select", OcrBoundingBox(100, 700, 260, 760), confidence = 0.95f),
      ),
    )

    // Without saved region or anchor -> two identical "Select" targets are Ambiguous
    val ambiguousSelector = VisualSelectorDefinition(
      id = "vsel_ambig",
      name = "Select Plan",
      profileId = "p1",
      targetDomain = "shop.example.com",
      expectedText = "Select",
      matchMode = VisualTextMatchMode.EXACT_IGNORE_CASE,
      minConfidence = 0.72f,
      boundingBox = OcrBoundingBox(0, 0, 0, 0),
      normalizedRegion = NormalizedRect(0f, 0f, 0f, 0f),
      viewportMetadata = vp,
    )
    val resolver = VisualTargetResolver()
    val ambigOutcome = resolver.resolve(ambiguousSelector, snapshot, liveViewport = vp, nowMillis = 10_500L)
    assertTrue("Expected Ambiguous but got $ambigOutcome", ambigOutcome is VisualTargetResolutionOutcome.Ambiguous)
    assertEquals(2, (ambigOutcome as VisualTargetResolutionOutcome.Ambiguous).candidates.size)

    // With anchorText = "Pro Plan" -> disambiguates cleanly to the second "Select" button (y=700..760)
    val anchoredSelector = ambiguousSelector.copy(anchorText = "Pro Plan")
    val resolvedOutcome = resolver.resolve(anchoredSelector, snapshot, liveViewport = vp, nowMillis = 10_500L)
    assertTrue("Expected Resolved with anchor but got $resolvedOutcome", resolvedOutcome is VisualTargetResolutionOutcome.Resolved)
    val candidate = (resolvedOutcome as VisualTargetResolutionOutcome.Resolved).candidate
    assertEquals(730f, candidate.tapPoint.screenY, 2f)
    assertTrue(candidate.anchorBonus > 0.05f)
  }

  @Test
  fun `resolver supports fuzzy token matching for minor OCR character recognition errors`() {
    val vp = defaultViewport()
    val snapshot = buildSnapshot(
      viewport = vp,
      lines = listOf(
        RawOcrLine("DownIoad lnvoice", OcrBoundingBox(150, 300, 500, 360), confidence = 0.91f),
      ),
    )
    val selector = VisualSelectorDefinition(
      id = "vsel_fuzzy",
      name = "Download Invoice",
      profileId = "p1",
      targetDomain = "shop.example.com",
      expectedText = "Download Invoice",
      matchMode = VisualTextMatchMode.FUZZY_TOKEN,
      minConfidence = 0.72f,
      boundingBox = OcrBoundingBox(150, 300, 500, 360),
      normalizedRegion = NormalizedRect(0.15f, 0.30f, 0.50f, 0.36f),
      viewportMetadata = vp,
    )

    val outcome = VisualTargetResolver().resolve(selector, snapshot, liveViewport = vp, nowMillis = 10_500L)
    assertTrue("Expected fuzzy match Resolved but got $outcome", outcome is VisualTargetResolutionOutcome.Resolved)
  }

  @Test
  fun `staleness guard rejects screenshots after navigation URL change WebView swap age expiry hash change or strict scroll`() {
    val guard = VisualStalenessGuard(defaultMaxAgeMillis = 10_000L)
    val vp = defaultViewport()
    val snap = buildSnapshot(
      viewport = vp,
      lines = listOf(RawOcrLine("Continue", OcrBoundingBox(100, 200, 300, 260), confidence = 0.95f)),
      contentHash = "hash_frame_1",
    )

    // Fresh
    assertTrue(guard.validateSnapshot(snap, vp, nowMillis = 15_000L) is VisualStalenessCheckResult.Fresh)

    // Navigation generation increment -> Stale
    assertTrue(
      guard.validateSnapshot(snap, vp.copy(navigationGeneration = 2L), nowMillis = 11_000L)
        is VisualStalenessCheckResult.Stale,
    )

    // URL change -> Stale
    assertTrue(
      guard.validateSnapshot(snap, vp.copy(pageUrl = "https://shop.example.com/other"), nowMillis = 11_000L)
        is VisualStalenessCheckResult.Stale,
    )

    // WebView instance changed (tab switch/recreate) -> Stale
    assertTrue(
      guard.validateSnapshot(snap, vp.copy(webViewInstanceId = "wv_2"), nowMillis = 11_000L)
        is VisualStalenessCheckResult.Stale,
    )

    // Age expired -> Stale
    assertTrue(
      guard.validateSnapshot(snap, vp, nowMillis = 25_000L)
        is VisualStalenessCheckResult.Stale,
    )

    // Content hash mismatch -> Stale
    assertTrue(
      guard.validateSnapshot(snap, vp, nowMillis = 11_000L, expectedContentHash = "hash_frame_2")
        is VisualStalenessCheckResult.Stale,
    )

    // Strict scroll check -> Stale when scrolled > 16px
    assertTrue(
      guard.validateSnapshot(snap, vp.copy(scrollY = 48), nowMillis = 11_000L, rejectOnScrollOrResize = true)
        is VisualStalenessCheckResult.Stale,
    )
  }

  @Test
  fun `safety classifier blocks CAPTCHA targets redacts sensitive logs and repository refuses persisting secrets or CAPTCHAs`() = runTest {
    assertNotNull(VisualSafetyClassifier.detectCaptchaBlockReason("I'm not a robot"))
    assertNotNull(VisualSafetyClassifier.detectCaptchaBlockReason("Verify you are human"))
    assertEquals("[REDACTED_VISUAL_TEXT]", VisualSafetyClassifier.sanitizeForDiagnosticLog("Enter Password 1234"))
    assertEquals("[REDACTED_VISUAL_TEXT]", VisualSafetyClassifier.sanitizeForDiagnosticLog("Card 4532015112830366"))
    assertEquals("Continue to Summary", VisualSafetyClassifier.sanitizeForDiagnosticLog("Continue to Summary"))

    // Resolver blocks CAPTCHA OCR region even if selector text wasn't explicitly "captcha"
    val vp = defaultViewport()
    val captchaSnap = buildSnapshot(
      viewport = vp,
      lines = listOf(RawOcrLine("Verify you are human", OcrBoundingBox(100, 200, 480, 260), confidence = 0.97f)),
    )
    val probeSelector = VisualSelectorDefinition(
      id = "vsel_verify",
      name = "Verify Button",
      profileId = "p1",
      targetDomain = "shop.example.com",
      expectedText = "Verify",
      matchMode = VisualTextMatchMode.CONTAINS_IGNORE_CASE,
      boundingBox = OcrBoundingBox(100, 200, 480, 260),
      normalizedRegion = NormalizedRect(0.10f, 0.20f, 0.48f, 0.26f),
      viewportMetadata = vp,
    )
    val outcome = VisualTargetResolver().resolve(probeSelector, captchaSnap, liveViewport = vp, nowMillis = 10_500L)
    assertTrue(outcome is VisualTargetResolutionOutcome.SensitiveOrBlockedTarget)

    // Repository rejects saving CAPTCHA or sensitive selectors, accepts clean ones
    val repo = VisualSelectorRepository(InMemoryVisualPersistence())
    val captchaSave = repo.saveSelector(probeSelector.copy(expectedText = "I'm not a robot"))
    assertTrue(captchaSave is AppResult.Failure)

    val secretSave = repo.saveSelector(probeSelector.copy(expectedText = "Enter CVV code"))
    assertTrue(secretSave is AppResult.Failure)

    val validSave = repo.saveSelector(probeSelector.copy(id = "", name = "Open Cart", expectedText = "Open Cart"))
    assertTrue(validSave is AppResult.Success)
    val saved = (validSave as AppResult.Success).value
    assertEquals(saved.expectedText, repo.getSelector(saved.id)?.expectedText)
  }

  @Test
  fun `VisualInspectionCoordinator supports tap hit-testing and invalidates snapshot on navigation or tab change`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val vp = defaultViewport()
    val mockRecognizer = object : OcrTextRecognizer {
      override suspend fun recognize(screenshot: CapturedWebViewScreenshot): AppResult<OcrRecognitionResult> {
        return AppResult.Success(
          OcrResultParser.parse(
            rawBlocks = listOf(
              RawOcrBlock(
                text = "Add to Wishlist",
                boundingBox = OcrBoundingBox(200, 400, 600, 480),
                lines = listOf(RawOcrLine("Add to Wishlist", OcrBoundingBox(200, 400, 600, 480), confidence = 0.93f)),
              ),
            ),
            bitmapWidthPx = 1000,
            bitmapHeightPx = 1000,
            processingTimeMillis = 15L,
            engineName = "MockOCR",
          ),
        )
      }
    }
    val fakePort = object : WebViewScreenshotPort {
      override val profileId: String = "p1"
      override val tabId: String = "tab1"
      override val webViewInstanceId: String = "wv_1"
      override suspend fun captureVisibleScreenshot(maxDimensionPx: Int): AppResult<CapturedWebViewScreenshot> = AppResult.Success(
        CapturedWebViewScreenshot(
          bitmap = null,
          metadata = ScreenshotCaptureMetadata(1000, 1000, 1f, 1f, "hash_1", vp),
        ),
      )
      override fun getLiveViewportMetadata(): ViewportMetadata = vp
    }

    val coordinator = VisualInspectionCoordinator(
      ocrRecognizer = mockRecognizer,
      nowMillis = { 10_500L },
      scope = CoroutineScope(dispatcher),
    )
    coordinator.attachScreenshotPortProvider(object : WebViewScreenshotPortProvider {
      override fun resolveScreenshotPort(profileId: String, tabId: String): WebViewScreenshotPort = fakePort
    })

    coordinator.captureAndAnalyze("p1", "tab1")
    advanceUntilIdle()

    assertNotNull(coordinator.state.value.snapshot)
    assertFalse(coordinator.state.value.snapshot!!.isStale)

    // Hit-test inside normalized [0.2..0.6, 0.4..0.48]
    val hit = coordinator.selectRegionAtNormalizedPoint(0.40f, 0.44f)
    assertNotNull(hit)
    assertEquals("Add to Wishlist", hit!!.text)

    // Navigate away -> snapshot marked stale and further tap selections rejected
    coordinator.onPageNavigatedOrTabChanged("Page navigation started")
    assertTrue(coordinator.state.value.snapshot!!.isStale)
    assertNull(coordinator.selectRegionAtNormalizedPoint(0.40f, 0.44f))
  }

  @Test
  fun `VisualInspectionCoordinator cancels in-flight OCR analysis when page navigates`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val gate = CompletableDeferred<Unit>()
    val vp = defaultViewport()
    val slowRecognizer = object : OcrTextRecognizer {
      override suspend fun recognize(screenshot: CapturedWebViewScreenshot): AppResult<OcrRecognitionResult> {
        gate.await()
        return AppResult.Success(OcrRecognitionResult("", emptyList(), emptyList(), 10L, "MockOCR"))
      }
    }
    val fakePort = object : WebViewScreenshotPort {
      override val profileId: String = "p1"
      override val tabId: String = "tab1"
      override val webViewInstanceId: String = "wv_1"
      override suspend fun captureVisibleScreenshot(maxDimensionPx: Int): AppResult<CapturedWebViewScreenshot> = AppResult.Success(
        CapturedWebViewScreenshot(null, ScreenshotCaptureMetadata(1000, 1000, 1f, 1f, "h", vp)),
      )
      override fun getLiveViewportMetadata(): ViewportMetadata = vp
    }

    val coordinator = VisualInspectionCoordinator(
      ocrRecognizer = slowRecognizer,
      nowMillis = { 10_500L },
      scope = CoroutineScope(dispatcher),
    )
    coordinator.attachScreenshotPortProvider(object : WebViewScreenshotPortProvider {
      override fun resolveScreenshotPort(profileId: String, tabId: String): WebViewScreenshotPort = fakePort
    })

    coordinator.captureAndAnalyze("p1", "tab1")
    testScheduler.runCurrent()
    assertTrue(coordinator.state.value.isCapturing)

    coordinator.onPageNavigatedOrTabChanged("Tab switched")
    advanceUntilIdle()
    assertFalse(coordinator.state.value.isCapturing)
    assertNull(coordinator.state.value.snapshot)
  }

  // ---- Helpers ----

  private fun defaultViewport(): ViewportMetadata = ViewportMetadata(
    widthPx = 1000,
    heightPx = 1000,
    scrollX = 0,
    scrollY = 0,
    density = 2.0f,
    scale = 1.0f,
    pageUrl = "https://shop.example.com/cart",
    navigationGeneration = 1L,
    webViewInstanceId = "wv_1",
    capturedAtMillis = 10_000L,
  )

  private fun buildSnapshot(
    viewport: ViewportMetadata,
    lines: List<RawOcrLine>,
    contentHash: String = "hash_test",
  ): OcrInspectionSnapshot {
    val rawBlocks = lines.map { line ->
      RawOcrBlock(text = line.text, boundingBox = line.boundingBox, lines = listOf(line))
    }
    val recognition = OcrResultParser.parse(
      rawBlocks = rawBlocks,
      bitmapWidthPx = viewport.widthPx,
      bitmapHeightPx = viewport.heightPx,
      processingTimeMillis = 12L,
      engineName = "MockOCR",
    )
    return OcrInspectionSnapshot(
      snapshotId = "snap_1",
      screenshot = CapturedWebViewScreenshot(
        bitmap = null,
        metadata = ScreenshotCaptureMetadata(
          bitmapWidthPx = viewport.widthPx,
          bitmapHeightPx = viewport.heightPx,
          captureScaleX = 1f,
          captureScaleY = 1f,
          contentHash = contentHash,
          viewport = viewport,
        ),
      ),
      recognition = recognition,
      createdAtMillis = viewport.capturedAtMillis,
    )
  }

  private class InMemoryVisualPersistence : VisualSelectorPersistenceRepository {
    private val store = MutableStateFlow<List<VisualSelectorEntity>>(emptyList())
    override fun observeAllSelectors(): Flow<List<VisualSelectorEntity>> = store
    override fun observeSelectorsForProfile(profileId: String): Flow<List<VisualSelectorEntity>> =
      store.map { list -> list.filter { it.profileId == profileId } }
    override fun observeSelector(selectorId: String): Flow<VisualSelectorEntity?> =
      store.map { list -> list.firstOrNull { it.id == selectorId } }
    override suspend fun getAllSelectors(): List<VisualSelectorEntity> = store.value
    override suspend fun getSelector(selectorId: String): VisualSelectorEntity? =
      store.value.firstOrNull { it.id == selectorId }
    override suspend fun getSelectorsForProfile(profileId: String): List<VisualSelectorEntity> =
      store.value.filter { it.profileId == profileId }
    override suspend fun saveSelector(entity: VisualSelectorEntity) {
      store.value = store.value.filterNot { it.id == entity.id } + entity
    }
    override suspend fun deleteSelector(selectorId: String) {
      store.value = store.value.filterNot { it.id == selectorId }
    }
    override suspend fun deleteSelectorsForProfile(profileId: String) {
      store.value = store.value.filterNot { it.profileId == profileId }
    }
  }
}
