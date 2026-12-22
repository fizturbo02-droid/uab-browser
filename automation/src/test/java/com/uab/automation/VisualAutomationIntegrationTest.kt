package com.uab.automation

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.inspector.DomInspectionFilter
import com.uab.inspector.DomInspectionResult
import com.uab.inspector.DomInspector
import com.uab.inspector.ElementSelectionResolution
import com.uab.inspector.ElementSelector
import com.uab.inspector.FormDirtyState
import com.uab.inspector.InspectedElement
import com.uab.inspector.InspectionLimits
import com.uab.inspector.InspectionMode
import com.uab.inspector.InspectorSessionState
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.inspector.RelativeNodeDirection
import com.uab.inspector.SelectorProbeEntry
import com.uab.inspector.SelectorType
import com.uab.inspector.SingleElementQuery
import com.uab.profiles.BrowserProfile
import com.uab.profiles.DefaultProfileSwitchGuard
import com.uab.profiles.ProfileAvatarIcon
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileManager
import com.uab.profiles.ProfileSessionStatus
import com.uab.recorder.ElementReidentifier
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionRepository
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecordingDraft
import com.uab.recorder.RecordingSessionStatus
import com.uab.recorder.SerializedSelector
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.repository.RecordingPersistenceRepository
import com.uab.visual.CapturedWebViewScreenshot
import com.uab.visual.NormalizedRect
import com.uab.visual.OcrBoundingBox
import com.uab.visual.OcrRecognitionResult
import com.uab.visual.OcrResultParser
import com.uab.visual.OcrTextRecognizer
import com.uab.visual.RawOcrBlock
import com.uab.visual.RawOcrLine
import com.uab.visual.ScreenshotCaptureMetadata
import com.uab.visual.ViewportMetadata
import com.uab.visual.VisualActionPayload
import com.uab.visual.VisualSelectorDefinition
import com.uab.visual.VisualTextMatchMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VisualAutomationIntegrationTest {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

  private val testDispatchers = object : DispatcherProvider {
    override val io: CoroutineDispatcher = Dispatchers.Default
    override val default: CoroutineDispatcher = Dispatchers.Default
    override val main: CoroutineDispatcher = Dispatchers.Default
  }

  private val fastConfig = AutomationExecutionConfig(
    timeoutPolicy = AutomationTimeoutPolicy(
      elementResolutionMillis = 2_000L,
      elementWaitMillis = 2_000L,
      standardActionMillis = 2_000L,
      pageNavigationMillis = 2_000L,
      pollIntervalMillis = 25L,
    ),
    retryPolicy = AutomationRetryPolicy(
      maxRetries = 1,
      initialDelayMillis = 10L,
      backoffMultiplier = 1.5,
      maxDelayMillis = 20L,
    ),
  )

  @Test
  fun `DOM-first preference uses reliable DOM selector without invoking OCR and falls back to OCR when DOM is missing`() = runBlocking {
    val harness = createHarness()
    var domFound = true
    harness.domInspector.probeMatchCount = 1
    harness.port.scriptResponder = { script ->
      when {
        script.contains("targetFingerprint: computeTargetFingerprint") -> if (domFound) {
          inspectJson("Next Step", "main|button|||next-step-btn||||Next Step")
        } else {
          """{"frameAvailable":true,"syntaxValid":true,"matchCount":0,"resolved":null,"candidates":[]}"""
        }
        script.contains("__uabClickProbe") && script.contains("addEventListener") ->
          """{"ok":true,"probeInstalled":true,"probeId":"p1"}"""
        script.contains("__uabClickProbe") ->
          """{"ok":true,"probeInstalled":true,"reachedTarget":true,"urlChanged":false,"stateChanged":true,"clickIsTrusted":true}"""
        script.contains("CONTROLLED_DOM_CLICK") ->
          """{"ok":true,"verified":true,"mechanism":"SYNTHETIC_DOM_EVENT","eventIsTrusted":false,"reachedTarget":true,"message":"DOM click dispatched"}"""
        else -> """{"ok":true}"""
      }
    }
    harness.ocr.nextLines = {
      listOf(RawOcrLine("Next Step", OcrBoundingBox(200, 500, 440, 560), confidence = 0.95f))
    }

    val selector = VisualSelectorDefinition(
      id = "vsel_next",
      name = "Next Step",
      profileId = "p1",
      targetDomain = "shop.example.com",
      expectedText = "Next Step",
      matchMode = VisualTextMatchMode.EXACT_IGNORE_CASE,
      minConfidence = 0.72f,
      boundingBox = OcrBoundingBox(200, 500, 440, 560),
      normalizedRegion = NormalizedRect(0.20f, 0.50f, 0.44f, 0.56f),
      viewportMetadata = harness.port.liveViewport,
      preferDomFirst = true,
      fallbackDomSelector = "#next-step-btn",
    )

    // Run 1: DOM selector works -> OCR must NOT be invoked
    val rec1 = buildDraft("rec_dom_first", listOf(visualAction(1, selector)))
    harness.recordingRepo.saveRecordingDraft(rec1)
    val start1 = harness.coordinator.startRecordingExecution("rec_dom_first", "p1", "tab1", fastConfig)
    assertTrue(start1 is AppResult.Success)
    val term1 = withTimeout(3_000L) { harness.coordinator.executionState.first { it.status.isTerminal() } }
    assertEquals(AutomationExecutionStatus.COMPLETED, term1.status)
    assertEquals("OCR must not run when DOM selector succeeds", 0, harness.ocr.callCount)
    assertEquals(1, harness.port.dispatchedTaps.size) // native tap dispatched by DOM click at norm (0.5, 0.4)
    assertEquals(0.50f, harness.port.dispatchedTaps.first().first, 0.01f)

    // Run 2: DOM selector missing -> falls back to OCR and taps mapped normalized center (0.32, 0.53)
    harness.port.dispatchedTaps.clear()
    domFound = false
    harness.domInspector.probeMatchCount = 0
    val start2 = harness.coordinator.startRecordingExecution("rec_dom_first", "p1", "tab1", fastConfig)
    assertTrue(start2 is AppResult.Success)
    val term2 = withTimeout(3_000L) { harness.coordinator.executionState.first { it.status.isTerminal() } }
    assertEquals(AutomationExecutionStatus.COMPLETED, term2.status)
    assertEquals(1, harness.ocr.callCount)
    assertEquals(1, harness.port.dispatchedTaps.size)
    assertEquals(0.32f, harness.port.dispatchedTaps.first().first, 0.01f)
    assertEquals(0.53f, harness.port.dispatchedTaps.first().second, 0.01f)
  }

  @Test
  fun `low confidence OCR match pauses for confirmation and completes safely after user approval with screenshot refresh`() = runBlocking {
    val harness = createHarness()
    harness.ocr.nextLines = {
      listOf(RawOcrLine("Open Catalog", OcrBoundingBox(300, 400, 600, 480), confidence = 0.61f))
    }

    val selector = VisualSelectorDefinition(
      id = "vsel_low_conf",
      name = "Open Catalog",
      profileId = "p1",
      targetDomain = "shop.example.com",
      expectedText = "Open Catalog",
      matchMode = VisualTextMatchMode.CONTAINS_IGNORE_CASE,
      minConfidence = 0.78f,
      boundingBox = OcrBoundingBox(300, 400, 600, 480),
      normalizedRegion = NormalizedRect(0.30f, 0.40f, 0.60f, 0.48f),
      viewportMetadata = harness.port.liveViewport,
      preferDomFirst = false,
    )
    harness.recordingRepo.saveRecordingDraft(buildDraft("rec_low_conf", listOf(visualAction(1, selector))))

    val started = harness.coordinator.startRecordingExecution("rec_low_conf", "p1", "tab1", fastConfig)
    assertTrue(started is AppResult.Success)

    val paused = withTimeout(3_000L) {
      harness.coordinator.executionState.first { it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION }
    }
    assertTrue(paused.pendingConfirmation is UserConfirmationPrompt.ConsequentialActionConfirmation)
    assertEquals("No tap should dispatch before user confirms low-confidence match", 0, harness.port.dispatchedTaps.size)

    assertTrue(harness.coordinator.approvePendingConfirmation() is AppResult.Success)
    val terminal = withTimeout(3_000L) { harness.coordinator.executionState.first { it.status.isTerminal() } }
    assertEquals(AutomationExecutionStatus.COMPLETED, terminal.status)
    assertEquals(1, harness.port.dispatchedTaps.size)
    assertTrue("Expected refreshed screenshot before tap", harness.port.captureCount >= 2)
  }

  @Test
  fun `ambiguous visual matches pause for user selection and tap the chosen candidate coordinates`() = runBlocking {
    val harness = createHarness()
    harness.ocr.nextLines = {
      listOf(
        RawOcrLine("Open", OcrBoundingBox(100, 200, 260, 260), confidence = 0.94f),
        RawOcrLine("Open", OcrBoundingBox(100, 700, 260, 760), confidence = 0.94f),
      )
    }

    val selector = VisualSelectorDefinition(
      id = "vsel_ambig",
      name = "Open Item",
      profileId = "p1",
      targetDomain = "shop.example.com",
      expectedText = "Open",
      matchMode = VisualTextMatchMode.EXACT_IGNORE_CASE,
      minConfidence = 0.72f,
      boundingBox = OcrBoundingBox(0, 0, 0, 0),
      normalizedRegion = NormalizedRect(0f, 0f, 0f, 0f),
      viewportMetadata = harness.port.liveViewport,
      preferDomFirst = false,
    )
    harness.recordingRepo.saveRecordingDraft(buildDraft("rec_ambig", listOf(visualAction(1, selector))))

    val started = harness.coordinator.startRecordingExecution("rec_ambig", "p1", "tab1", fastConfig)
    assertTrue(started is AppResult.Success)

    val paused = withTimeout(3_000L) {
      harness.coordinator.executionState.first { it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION }
    }
    val ambigPrompt = paused.pendingConfirmation as? UserConfirmationPrompt.AmbiguousTargetSelection
    assertNotNull("Expected AmbiguousTargetSelection prompt", ambigPrompt)
    assertEquals(2, ambigPrompt!!.candidates.size)

    // User selects candidate #1 (the second "Open" at y=700..760 -> normalizedY = 0.73)
    assertTrue(harness.coordinator.selectAmbiguousCandidate(1) is AppResult.Success)
    val terminal = withTimeout(3_000L) { harness.coordinator.executionState.first { it.status.isTerminal() } }
    assertEquals(AutomationExecutionStatus.COMPLETED, terminal.status)
    assertEquals(1, harness.port.dispatchedTaps.size)
    assertEquals(0.73f, harness.port.dispatchedTaps.first().second, 0.02f)
  }

  @Test
  fun `consequential visual click requires confirmation and aborts with zero taps if target shifts during pre-tap refresh`() = runBlocking {
    val harness = createHarness()
    var ocrCall = 0
    harness.ocr.nextLines = {
      ocrCall++
      if (ocrCall <= 2) {
        // Initial detection + first check after approval
        listOf(RawOcrLine("Buy Now", OcrBoundingBox(200, 400, 460, 480), confidence = 0.96f))
      } else {
        // During mandatory pre-tap screenshot refresh, layout shifted dramatically downward (y=820..900)
        listOf(RawOcrLine("Buy Now", OcrBoundingBox(200, 820, 460, 900), confidence = 0.96f))
      }
    }

    val selector = VisualSelectorDefinition(
      id = "vsel_buy",
      name = "Buy Now",
      profileId = "p1",
      targetDomain = "shop.example.com",
      expectedText = "Buy Now",
      matchMode = VisualTextMatchMode.EXACT_IGNORE_CASE,
      minConfidence = 0.72f,
      boundingBox = OcrBoundingBox(200, 400, 460, 480),
      normalizedRegion = NormalizedRect(0.20f, 0.40f, 0.46f, 0.48f),
      viewportMetadata = harness.port.liveViewport,
      preferDomFirst = false,
    )
    harness.recordingRepo.saveRecordingDraft(buildDraft("rec_buy", listOf(visualAction(1, selector))))

    val started = harness.coordinator.startRecordingExecution("rec_buy", "p1", "tab1", fastConfig)
    assertTrue(started is AppResult.Success)

    val paused = withTimeout(3_000L) {
      harness.coordinator.executionState.first { it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION }
    }
    val confirmPrompt = paused.pendingConfirmation as? UserConfirmationPrompt.ConsequentialActionConfirmation
    assertNotNull(confirmPrompt)
    assertEquals(ConsequentialActionCategory.PURCHASE_OR_CHECKOUT, confirmPrompt!!.category)

    assertTrue(harness.coordinator.approvePendingConfirmation() is AppResult.Success)
    val terminal = withTimeout(3_000L) { harness.coordinator.executionState.first { it.status.isTerminal() } }
    assertEquals(AutomationExecutionStatus.FAILED, terminal.status)
    assertEquals(AutomationFailureCategory.VISUAL_TARGET_STALE, terminal.lastFailure?.category)
    assertEquals("Shifted consequential target must NEVER be tapped", 0, harness.port.dispatchedTaps.size)
  }

  @Test
  fun `unexpected page domain change pauses for confirmation and CAPTCHA visual steps are blocked by safety guard`() = runBlocking {
    val harness = createHarness()
    harness.port.currentUrl = "https://other-site.example.org/promo"
    harness.port.liveViewport = harness.port.liveViewport.copy(pageUrl = harness.port.currentUrl)
    harness.ocr.nextLines = {
      listOf(RawOcrLine("Continue", OcrBoundingBox(200, 400, 460, 460), confidence = 0.95f))
    }

    val domainSelector = VisualSelectorDefinition(
      id = "vsel_domain",
      name = "Continue",
      profileId = "p1",
      targetDomain = "shop.example.com",
      expectedText = "Continue",
      boundingBox = OcrBoundingBox(200, 400, 460, 460),
      normalizedRegion = NormalizedRect(0.20f, 0.40f, 0.46f, 0.46f),
      viewportMetadata = harness.port.liveViewport.copy(pageUrl = "https://shop.example.com/cart"),
      preferDomFirst = false,
    )
    harness.recordingRepo.saveRecordingDraft(buildDraft("rec_domain", listOf(visualAction(1, domainSelector))))
    harness.coordinator.onActiveTargetChanged("p1", "tab1", harness.port.currentUrl)

    val started = harness.coordinator.startRecordingExecution("rec_domain", "p1", "tab1", fastConfig)
    assertTrue(started is AppResult.Success)
    val paused = withTimeout(3_000L) {
      harness.coordinator.executionState.first { it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION }
    }
    val confirmPrompt = paused.pendingConfirmation as? UserConfirmationPrompt.ConsequentialActionConfirmation
    assertNotNull(confirmPrompt)
    assertTrue(confirmPrompt!!.title.contains("Page Change", ignoreCase = true))
    harness.coordinator.declinePendingConfirmation()
    val declined = withTimeout(3_000L) { harness.coordinator.executionState.first { it.status.isTerminal() } }
    assertEquals(AutomationExecutionStatus.FAILED, declined.status)
    assertEquals(AutomationFailureCategory.USER_DECLINED_CONFIRMATION, declined.lastFailure?.category)
    assertEquals(0, harness.port.dispatchedTaps.size)

    // CAPTCHA visual selector must be rejected at pre-execution safety validation
    val captchaSelector = domainSelector.copy(id = "vsel_captcha", expectedText = "I'm not a robot")
    val captchaDraft = buildDraft("rec_captcha", listOf(visualAction(1, captchaSelector)))
    val validation = harness.safetyGuard.validateRecordingForExecution(
      draft = captchaDraft,
      recordingId = "rec_captcha",
      activeProfileId = "p1",
      activeTabId = "tab1",
      port = harness.port,
      config = fastConfig,
    )
    assertFalse("Safety guard must reject CAPTCHA visual step", validation.isValid)
    assertTrue(validation.issues.any { it.message.contains("CAPTCHA", ignoreCase = true) })
  }

  // ---- Test Harness ----

  private data class Harness(
    val recordingRepo: RecordedActionRepository,
    val execRepo: InMemoryExecutionRepo,
    val port: FakeVisualPort,
    val ocr: MockOcrRecognizer,
    val domInspector: FakeDomInspector,
    val safetyGuard: AutomationSafetyGuard,
    val coordinator: AutomationExecutionCoordinator,
  )

  private fun createHarness(): Harness {
    val recRepo = RecordedActionRepository(InMemoryRecordingPersistence())
    val execRepo = InMemoryExecutionRepo()
    val switchGuard = DefaultProfileSwitchGuard()
    val profileManager = FakeProfileManager()
    val port = FakeVisualPort()
    val ocr = MockOcrRecognizer()
    val jsBridge = JavaScriptInspectionBridge(testDispatchers)
    val domInspector = FakeDomInspector()
    val elementReidentifier = ElementReidentifier(domInspector)
    val safetyGuard = AutomationSafetyGuard(profileManager)
    val visualAdapter = VisualAutomationAdapter(
      ocrRecognizer = ocr,
      safetyGuard = safetyGuard,
      nowMillis = { 10_500L },
    )
    val executor = AutomationActionExecutor(
      domInspector = domInspector,
      elementReidentifier = elementReidentifier,
      jsBridge = jsBridge,
      safetyGuard = safetyGuard,
      visualAutomationAdapter = visualAdapter,
    )
    val dispatcher = AutomationActionDispatcher(executor, safetyGuard)
    val coordinator = AutomationExecutionCoordinator(
      recordingRepository = recRepo,
      executionRepository = execRepo,
      safetyGuard = safetyGuard,
      dispatcher = dispatcher,
      domInspector = domInspector,
      switchGuard = switchGuard,
      dispatchers = testDispatchers,
    )
    coordinator.attachPortProvider(object : AutomationPortProvider {
      override fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort? =
        if (profileId == port.profileId && tabId == port.tabId) port else null
    })
    coordinator.onActiveTargetChanged("p1", "tab1", port.currentUrl)
    return Harness(recRepo, execRepo, port, ocr, domInspector, safetyGuard, coordinator)
  }

  private fun visualAction(seq: Int, selector: VisualSelectorDefinition): RecordedActionRecord {
    val payloadJson = json.encodeToString(VisualActionPayload(selectorId = selector.id, selector = selector))
    return RecordedActionRecord(
      id = "act_$seq",
      recordingId = "rec",
      sequenceNumber = seq,
      actionType = RecordedActionType.VISUAL_CLICK,
      description = "Visual click ${selector.name}",
      payload = RecordedActionPayload(
        pageUrl = "https://shop.example.com/page",
        visualSelectorJson = payloadJson,
      ),
      target = RecordedTargetMetadata(
        tagName = "visual",
        elementCategory = "VISUAL_OCR",
        accessibleName = selector.name,
        sanitizedText = selector.expectedText,
        primarySelector = selector.fallbackDomSelector?.let { SerializedSelector(SelectorType.CSS.name, it, 0.90f) },
      ),
      timestampMillis = 1000L + seq,
    )
  }

  private fun buildDraft(id: String, actions: List<RecordedActionRecord>): RecordingDraft =
    RecordingDraft(
      id = id,
      name = "Draft $id",
      profileId = "p1",
      sourceTabId = "tab1",
      startUrl = "https://shop.example.com/page",
      startTimestampMillis = 1000L,
      endTimestampMillis = 2000L,
      status = RecordingSessionStatus.COMPLETED,
      actionCount = actions.size,
      createdAtMillis = 1000L,
      updatedAtMillis = 2000L,
      actions = actions.map { it.copy(recordingId = id) },
    )

  private fun inspectJson(label: String, fingerprint: String): String = """
    {
      "frameAvailable": true, "syntaxValid": true, "matchCount": 1,
      "resolved": {
        "index": 0, "tagName": "button", "inputType": "button", "category": "BUTTON",
        "accessibleName": "$label", "visibleText": "$label",
        "pageUrl": "https://shop.example.com/page", "targetFingerprint": "$fingerprint",
        "visible": true, "enabled": true, "obscured": false, "sensitive": false,
        "bounds": {"x": 20, "y": 40, "width": 160, "height": 48}, "normX": 0.5, "normY": 0.4
      },
      "candidates": []
    }
  """.trimIndent()

  private class MockOcrRecognizer : OcrTextRecognizer {
    var callCount: Int = 0
    var nextLines: () -> List<RawOcrLine> = { emptyList() }

    override suspend fun recognize(screenshot: CapturedWebViewScreenshot): AppResult<OcrRecognitionResult> {
      callCount++
      val lines = nextLines()
      val blocks = lines.map { line -> RawOcrBlock(line.text, line.boundingBox, listOf(line)) }
      return AppResult.Success(
        OcrResultParser.parse(
          rawBlocks = blocks,
          bitmapWidthPx = screenshot.metadata.bitmapWidthPx,
          bitmapHeightPx = screenshot.metadata.bitmapHeightPx,
          processingTimeMillis = 10L,
          engineName = "MockOCR",
        ),
      )
    }
  }

  private class FakeVisualPort : AutomationWebViewPort {
    override val profileId: String = "p1"
    override val tabId: String = "tab1"
    override var currentUrl: String = "https://shop.example.com/page"
    override var navigationGeneration: Long = 1L
    override var isDestroyed: Boolean = false
    override val isJavaScriptEnabled: Boolean = true
    override val webViewInstanceId: String = "wv_1"
    override val isLoading: Boolean = false
    override var supportsNativeTap: Boolean = true

    var captureCount: Int = 0
    val dispatchedTaps = mutableListOf<Pair<Float, Float>>()
    var scriptResponder: (String) -> String? = { """{"ok":true}""" }
    var liveViewport: ViewportMetadata = ViewportMetadata(
      widthPx = 1000,
      heightPx = 1000,
      scrollX = 0,
      scrollY = 0,
      density = 2.0f,
      scale = 1.0f,
      pageUrl = "https://shop.example.com/page",
      navigationGeneration = 1L,
      webViewInstanceId = "wv_1",
      capturedAtMillis = 10_000L,
    )

    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      onResult(scriptResponder(script))
    }

    override fun dispatchNativeTap(normalizedX: Float, normalizedY: Float, onResult: (Boolean) -> Unit) {
      dispatchedTaps += normalizedX to normalizedY
      onResult(true)
    }

    override fun getLiveViewportMetadata(): ViewportMetadata = liveViewport.copy(
      pageUrl = currentUrl,
      navigationGeneration = navigationGeneration,
      webViewInstanceId = webViewInstanceId,
    )

    override suspend fun captureVisibleScreenshot(maxDimensionPx: Int): AppResult<CapturedWebViewScreenshot> {
      captureCount++
      val vp = getLiveViewportMetadata()
      return AppResult.Success(
        CapturedWebViewScreenshot(
          bitmap = null,
          metadata = ScreenshotCaptureMetadata(
            bitmapWidthPx = vp.widthPx,
            bitmapHeightPx = vp.heightPx,
            captureScaleX = 1f,
            captureScaleY = 1f,
            contentHash = "hash_$captureCount",
            viewport = vp,
          ),
        ),
      )
    }
  }

  private class FakeDomInspector : DomInspector {
    var probeMatchCount: Int = 1
    override val inspectedTree: Flow<List<InspectedElement>> = MutableStateFlow(emptyList())
    override val sessionState: StateFlow<InspectorSessionState> = MutableStateFlow(InspectorSessionState())
    override val formDirtyState: StateFlow<FormDirtyState> = MutableStateFlow(FormDirtyState())
    override suspend fun inspectCurrentPage(filter: DomInspectionFilter): AppResult<List<InspectedElement>> = AppResult.Success(emptyList())
    override suspend fun inspectPage(mode: InspectionMode, filter: DomInspectionFilter, limits: InspectionLimits, forceRefresh: Boolean): AppResult<DomInspectionResult> = error("unused")
    override suspend fun inspectSingleElement(query: SingleElementQuery, limits: InspectionLimits): AppResult<InspectedElement> = error("unused")
    override suspend fun inspectElementAtNormalizedPoint(normalizedX: Float, normalizedY: Float, limits: InspectionLimits): AppResult<ElementSelectionResolution> = error("unused")
    override suspend fun inspectRelativeElement(nodeId: String, direction: RelativeNodeDirection, childIndex: Int, limits: InspectionLimits): AppResult<ElementSelectionResolution> = error("unused")
    override suspend fun probeSelectors(selectors: List<ElementSelector>, frameId: String?, framePath: List<String>, timeoutMillis: Long): AppResult<List<SelectorProbeEntry>> =
      AppResult.Success(selectors.map { SelectorProbeEntry(it, matchCount = probeMatchCount, isSyntaxValid = true, frameAvailable = true) })
    override suspend fun highlightElement(selector: ElementSelector): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun highlightInspectedElement(element: InspectedElement): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun clearHighlights() = Unit
  }

  private class FakeProfileManager : ProfileManager {
    private val defaultProfile = BrowserProfile(
      id = "p1",
      profileName = "Default",
      profileKey = "Default",
      avatarIcon = ProfileAvatarIcon.GLOBE,
      isDefault = true,
      isActive = true,
    )
    private val compat = ProfileCompatibilityStatus(true, "Supported")
    override val profiles: StateFlow<List<BrowserProfile>> = MutableStateFlow(listOf(defaultProfile))
    override val activeProfile: StateFlow<BrowserProfile?> = MutableStateFlow(defaultProfile)
    override val compatibilityStatus: StateFlow<ProfileCompatibilityStatus> = MutableStateFlow(compat)
    override val tabCountsByProfile: StateFlow<Map<String, Int>> = MutableStateFlow(mapOf("p1" to 1))
    override suspend fun initialize() = Unit
    override suspend fun getAllProfiles(): List<BrowserProfile> = listOf(defaultProfile)
    override suspend fun getProfile(profileId: String): BrowserProfile? = if (profileId == "p1") defaultProfile else null
    override suspend fun getActiveProfile(): BrowserProfile? = defaultProfile
    override suspend fun createProfile(profileName: String, description: String, avatarColor: Long, avatarIcon: ProfileAvatarIcon): AppResult<BrowserProfile> = error("unused")
    override suspend fun updateProfile(profileId: String, profileName: String, description: String, avatarColor: Long, avatarIcon: ProfileAvatarIcon): AppResult<BrowserProfile> = error("unused")
    override suspend fun deleteProfile(profileId: String): AppResult<Unit> = error("unused")
    override suspend fun activateProfile(profileId: String): AppResult<BrowserProfile> = error("unused")
    override fun checkCompatibility(): ProfileCompatibilityStatus = compat
    override suspend fun restoreProfileSession(profileId: String): AppResult<BrowserProfile> = error("unused")
    override suspend fun getProfileSessionStatus(profileId: String): ProfileSessionStatus = ProfileSessionStatus.ACTIVE
  }

  private class InMemoryRecordingPersistence : RecordingPersistenceRepository {
    private val sessions = MutableStateFlow<List<RecordingSessionEntity>>(emptyList())
    private val actions = MutableStateFlow<Map<String, List<RecordedActionEntity>>>(emptyMap())
    override fun observeAllSessions(): Flow<List<RecordingSessionEntity>> = sessions
    override fun observeSessionsForProfile(profileId: String): Flow<List<RecordingSessionEntity>> = sessions.map { it.filter { s -> s.profileId == profileId } }
    override fun observeSession(recordingId: String): Flow<RecordingSessionEntity?> = sessions.map { it.firstOrNull { s -> s.id == recordingId } }
    override fun observeActions(recordingId: String): Flow<List<RecordedActionEntity>> = actions.map { it[recordingId].orEmpty().sortedBy { a -> a.sequenceNumber } }
    override suspend fun getSession(recordingId: String): RecordingSessionEntity? = sessions.value.firstOrNull { it.id == recordingId }
    override suspend fun getActions(recordingId: String): List<RecordedActionEntity> = actions.value[recordingId].orEmpty().sortedBy { it.sequenceNumber }
    override suspend fun saveSessionWithActions(session: RecordingSessionEntity, actions: List<RecordedActionEntity>) {
      sessions.value = sessions.value.filterNot { it.id == session.id } + session
      this.actions.value = this.actions.value + (session.id to actions)
    }
    override suspend fun replaceActions(recordingId: String, actions: List<RecordedActionEntity>, updatedAtMillis: Long) {
      this.actions.value = this.actions.value + (recordingId to actions)
    }
    override suspend fun updateSessionMetadata(recordingId: String, name: String, description: String, updatedAtMillis: Long) = Unit
    override suspend fun deleteSession(recordingId: String) {
      sessions.value = sessions.value.filterNot { it.id == recordingId }
      actions.value = actions.value - recordingId
    }
    override suspend fun deleteSessionsForProfile(profileId: String) = Unit
  }

  private class InMemoryExecutionRepo : AutomationExecutionRepository {
    val sessions = linkedMapOf<String, AutomationResult>()
    val actionResultsByExec = linkedMapOf<String, MutableList<AutomationActionResult>>()
    val diagnosticsByExec = linkedMapOf<String, MutableList<AutomationDiagnosticEntry>>()
    override fun observeAllExecutions(limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(sessions.values.toList())
    override fun observeExecutionsForRecording(recordingId: String, limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(emptyList())
    override fun observeExecutionsForProfile(profileId: String, limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(emptyList())
    override fun observeActionResults(executionId: String): Flow<List<AutomationActionResult>> = MutableStateFlow(actionResultsByExec[executionId].orEmpty())
    override fun observeDiagnostics(executionId: String, limit: Int): Flow<List<AutomationDiagnosticEntry>> = MutableStateFlow(diagnosticsByExec[executionId].orEmpty())
    override suspend fun getExecutionWithResults(executionId: String): AutomationResult? = sessions[executionId]
    override suspend fun getDiagnostics(executionId: String, limit: Int): List<AutomationDiagnosticEntry> = diagnosticsByExec[executionId].orEmpty()
    override suspend fun saveExecutionSnapshot(result: AutomationResult) {
      sessions[result.executionId] = result
      actionResultsByExec[result.executionId] = result.actionResults.toMutableList()
    }
    override suspend fun saveActionResult(result: AutomationActionResult) {
      val list = actionResultsByExec.getOrPut(result.executionId) { mutableListOf() }
      list.removeAll { it.id == result.id }
      list.add(result)
    }
    override suspend fun recordDiagnostic(entry: AutomationDiagnosticEntry) {
      diagnosticsByExec.getOrPut(entry.executionId) { mutableListOf() }.add(entry)
    }
    override suspend fun deleteExecution(executionId: String) {
      sessions.remove(executionId)
      actionResultsByExec.remove(executionId)
      diagnosticsByExec.remove(executionId)
    }
  }
}
