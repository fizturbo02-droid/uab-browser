package com.uab.automation

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.inspector.ElementBounds
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.inspector.SelectorType
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileAvatarIcon
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileManager
import com.uab.profiles.ProfileSessionStatus
import com.uab.recorder.ElementReidentificationOutcome
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.SerializedSelector
import com.uab.visual.CapturedWebViewScreenshot
import com.uab.visual.OcrBoundingBox
import com.uab.visual.OcrRecognitionResult
import com.uab.visual.OcrResultParser
import com.uab.visual.OcrTextRecognizer
import com.uab.visual.RawOcrBlock
import com.uab.visual.RawOcrLine
import com.uab.visual.ScreenshotCaptureMetadata
import com.uab.visual.ViewportMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone11WaitAndSynchronizationTest {

  private val testDispatchers = object : DispatcherProvider {
    override val io: CoroutineDispatcher = Dispatchers.Default
    override val default: CoroutineDispatcher = Dispatchers.Default
    override val main: CoroutineDispatcher = Dispatchers.Default
  }

  private val fastExecConfig = AutomationExecutionConfig(
    timeoutPolicy = AutomationTimeoutPolicy(
      elementResolutionMillis = 1_500L,
      elementWaitMillis = 1_500L,
      standardActionMillis = 1_500L,
      pageNavigationMillis = 1_500L,
      pollIntervalMillis = 25L,
    ),
  )

  private fun baseContext() = AutomationContext(
    executionId = "exec-wait-1",
    recordingId = "rec-wait-1",
    recordingName = "Wait Test",
    profileId = "profile_1",
    tabId = "tab_1",
    webViewInstanceId = "wv_1",
    currentPageUrl = "https://shop.example.com/cart",
    currentActionIndex = 0,
    startedAtMillis = 1_000L,
    status = AutomationExecutionStatus.RUNNING,
  )

  private fun waitAction(
    config: AdvancedWaitConfig,
    selector: String? = "#target-el",
    seq: Int = 1,
  ): RecordedActionRecord = RecordedActionRecord(
    id = "act-wait-$seq",
    recordingId = "rec-wait-1",
    sequenceNumber = seq,
    timestampMillis = 1_000L,
    actionType = RecordedActionType.WAIT_FOR_ELEMENT,
    description = "Wait ${config.conditionType.displayName}",
    target = RecordedTargetMetadata(
      tagName = if (selector != null) "div" else "",
      primarySelector = selector?.let { SerializedSelector(SelectorType.CSS.name, it) },
      accessibleName = selector ?: config.conditionType.displayName,
    ),
    payload = RecordedActionPayload(
      waitTimeoutMillis = config.timeoutMillis,
      waitConditionConfigJson = WaitAndRecoveryCodec.encodeWaitConfig(config),
    ),
  )

  private fun resolvedMatch(visible: Boolean, enabled: Boolean = true, selector: String = "#target-el") =
    ResolvedTargetMatch(
      outcome = ElementReidentificationOutcome.EXACT_MATCH,
      matchedSelectorValue = selector,
      matchedSelectorType = SelectorType.CSS.name,
      usedFallbackSelector = false,
      matchCount = 1,
      tagName = "div",
      elementCategory = "CONTAINER",
      accessibleName = "Target",
      frameId = "main",
      framePath = listOf("main"),
      inShadowDom = false,
      isVisible = visible,
      isEnabled = enabled,
      isObscured = false,
      isSensitiveField = false,
      bounds = ElementBounds(10f, 10f, 100f, 40f),
      normalizedCenterX = 0.5f,
      normalizedCenterY = 0.5f,
    )

  @Test
  fun `ELEMENT_VISIBLE ELEMENT_HIDDEN ELEMENT_EXISTS and ELEMENT_REMOVED react to dynamic DOM transitions`() = runBlocking {
    val bridge = JavaScriptInspectionBridge(testDispatchers)
    val guard = AutomationSafetyGuard(StubProfileManager())
    val engine = WaitConditionEngine(bridge, guard)
    val port = FakeWaitPort()
    val ctx = baseContext()
    val events = mutableListOf<AutomationDiagnosticEventType>()

    // 1. ELEMENT_VISIBLE: starts missing -> exists hidden -> becomes visible
    var poll = 0
    val visOutcome = engine.awaitCondition(
      action = waitAction(AdvancedWaitConfig(conditionType = AdvancedWaitConditionType.ELEMENT_VISIBLE, timeoutMillis = 1_000L, pollIntervalMillis = 25L)),
      context = ctx,
      port = port,
      config = fastExecConfig,
      domProbe = {
        poll++
        when {
          poll == 1 -> WaitDomProbeResult.NotFound
          poll == 2 -> WaitDomProbeResult.Found(resolvedMatch(visible = false))
          else -> WaitDomProbeResult.Found(resolvedMatch(visible = true))
        }
      },
      onDiagnostic = { type, _, _ -> events += type },
    )
    assertTrue("ELEMENT_VISIBLE should succeed once visible", visOutcome is ActionStepOutcome.Succeeded)
    assertEquals(3, poll)
    assertTrue(AutomationDiagnosticEventType.WAIT_CONDITION_SATISFIED in events)

    // 2. ELEMENT_HIDDEN: starts visible -> becomes hidden
    poll = 0
    val hiddenOutcome = engine.awaitCondition(
      action = waitAction(AdvancedWaitConfig(conditionType = AdvancedWaitConditionType.ELEMENT_HIDDEN, timeoutMillis = 1_000L, pollIntervalMillis = 25L)),
      context = ctx,
      port = port,
      config = fastExecConfig,
      domProbe = {
        poll++
        if (poll < 3) WaitDomProbeResult.Found(resolvedMatch(visible = true))
        else WaitDomProbeResult.Found(resolvedMatch(visible = false))
      },
      onDiagnostic = { _, _, _ -> },
    )
    assertTrue("ELEMENT_HIDDEN should succeed once element hides", hiddenOutcome is ActionStepOutcome.Succeeded)
    assertEquals(3, poll)

    // 3. ELEMENT_EXISTS: passes even when hidden as long as element exists in DOM
    poll = 0
    val existsOutcome = engine.awaitCondition(
      action = waitAction(AdvancedWaitConfig(conditionType = AdvancedWaitConditionType.ELEMENT_EXISTS, timeoutMillis = 1_000L, pollIntervalMillis = 25L)),
      context = ctx,
      port = port,
      config = fastExecConfig,
      domProbe = {
        poll++
        if (poll == 1) WaitDomProbeResult.NotFound else WaitDomProbeResult.Found(resolvedMatch(visible = false))
      },
      onDiagnostic = { _, _, _ -> },
    )
    assertTrue("ELEMENT_EXISTS should succeed as soon as element exists", existsOutcome is ActionStepOutcome.Succeeded)

    // 4. ELEMENT_REMOVED: starts present -> removed from DOM
    poll = 0
    val removedOutcome = engine.awaitCondition(
      action = waitAction(AdvancedWaitConfig(conditionType = AdvancedWaitConditionType.ELEMENT_REMOVED, timeoutMillis = 1_000L, pollIntervalMillis = 25L)),
      context = ctx,
      port = port,
      config = fastExecConfig,
      domProbe = {
        poll++
        if (poll < 3) WaitDomProbeResult.Found(resolvedMatch(visible = true)) else WaitDomProbeResult.NotFound
      },
      onDiagnostic = { _, _, _ -> },
    )
    assertTrue("ELEMENT_REMOVED should succeed when element disappears", removedOutcome is ActionStepOutcome.Succeeded)
    assertEquals(3, poll)
  }

  @Test
  fun `TEXT_PRESENT TEXT_CHANGED URL_CHANGED PAGE_LOADED and DOM_STABLE satisfy properly on dynamic updates`() = runBlocking {
    val bridge = JavaScriptInspectionBridge(testDispatchers)
    val guard = AutomationSafetyGuard(StubProfileManager())
    val engine = WaitConditionEngine(bridge, guard)
    val port = FakeWaitPort()
    val ctx = baseContext()

    // 1. TEXT_PRESENT
    var textPolls = 0
    port.scriptResponder = {
      textPolls++
      if (textPolls < 3) """{"ok":true,"found":true,"text":"Loading items..."}"""
      else """{"ok":true,"found":true,"text":"Order Ready for Pickup"}"""
    }
    val textPresent = engine.awaitCondition(
      action = waitAction(
        AdvancedWaitConfig(
          conditionType = AdvancedWaitConditionType.TEXT_PRESENT,
          expectedText = "order ready",
          caseSensitive = false,
          timeoutMillis = 1_500L,
          pollIntervalMillis = 25L,
        ),
        selector = null,
      ),
      context = ctx,
      port = port,
      config = fastExecConfig,
      domProbe = { WaitDomProbeResult.NotFound },
      onDiagnostic = { _, _, _ -> },
    )
    assertTrue("TEXT_PRESENT should succeed once text appears", textPresent is ActionStepOutcome.Succeeded)

    // 2. TEXT_CHANGED (baseline "Pending" -> mutates to "Confirmed")
    var changePolls = 0
    port.scriptResponder = {
      changePolls++
      if (changePolls <= 2) """{"ok":true,"found":true,"text":"Pending"}"""
      else """{"ok":true,"found":true,"text":"Confirmed"}"""
    }
    val textChanged = engine.awaitCondition(
      action = waitAction(
        AdvancedWaitConfig(
          conditionType = AdvancedWaitConditionType.TEXT_CHANGED,
          expectedText = "Confirmed",
          timeoutMillis = 1_500L,
          pollIntervalMillis = 25L,
        ),
        selector = "#status-badge",
      ),
      context = ctx,
      port = port,
      config = fastExecConfig,
      domProbe = { WaitDomProbeResult.NotFound },
      onDiagnostic = { _, _, _ -> },
    )
    assertTrue("TEXT_CHANGED should succeed after baseline text changes", textChanged is ActionStepOutcome.Succeeded)

    // 3. URL_CHANGED
    port.currentUrl = "https://shop.example.com/cart"
    port.navigationGeneration = 1L
    val navTrigger = launch {
      delay(60L)
      port.currentUrl = "https://shop.example.com/checkout/summary"
      port.navigationGeneration = 2L
    }
    val urlChanged = engine.awaitCondition(
      action = waitAction(
        AdvancedWaitConfig(
          conditionType = AdvancedWaitConditionType.URL_CHANGED,
          expectedUrlContains = "/checkout/summary",
          timeoutMillis = 1_500L,
          pollIntervalMillis = 25L,
        ),
        selector = null,
      ),
      context = ctx,
      port = port,
      config = fastExecConfig,
      domProbe = { WaitDomProbeResult.NotFound },
      onDiagnostic = { _, _, _ -> },
    )
    navTrigger.join()
    assertTrue("URL_CHANGED should succeed once URL updates", urlChanged is ActionStepOutcome.Succeeded)

    // 4. PAGE_LOADED (explicit isLoading=false AND document.readyState == complete)
    var loadPolls = 0
    port.isLoading = true
    port.scriptResponder = {
      loadPolls++
      if (loadPolls < 2) """{"ok":true,"readyState":"interactive","hasBody":true,"childCount":5,"url":"https://shop.example.com/checkout/summary"}"""
      else """{"ok":true,"readyState":"complete","hasBody":true,"childCount":12,"url":"https://shop.example.com/checkout/summary"}"""
    }
    val loadFinish = launch {
      delay(50L)
      port.isLoading = false
    }
    val pageLoaded = engine.awaitCondition(
      action = waitAction(
        AdvancedWaitConfig(
          conditionType = AdvancedWaitConditionType.PAGE_LOADED,
          timeoutMillis = 1_500L,
          pollIntervalMillis = 25L,
        ),
        selector = null,
      ),
      context = ctx,
      port = port,
      config = fastExecConfig,
      domProbe = { WaitDomProbeResult.NotFound },
      onDiagnostic = { _, _, _ -> },
    )
    loadFinish.join()
    assertTrue("PAGE_LOADED should succeed only after isLoading=false and readyState=complete", pageLoaded is ActionStepOutcome.Succeeded)

    // 5. DOM_STABLE (mutates on probes 1 & 2, then stabilizes across stabilityWindowMillis)
    var domPolls = 0
    port.isLoading = false
    port.scriptResponder = {
      domPolls++
      val sig = when (domPolls) {
        1 -> "complete|10|200|111"
        2 -> "complete|12|240|222"
        else -> "complete|15|310|333"
      }
      """{"ok":true,"ready":true,"readyState":"complete","elementCount":15,"textLength":310,"signature":"$sig"}"""
    }
    val domStable = engine.awaitCondition(
      action = waitAction(
        AdvancedWaitConfig(
          conditionType = AdvancedWaitConditionType.DOM_STABLE,
          stabilityWindowMillis = 120L,
          timeoutMillis = 2_000L,
          pollIntervalMillis = 25L,
        ),
        selector = null,
      ),
      context = ctx,
      port = port,
      config = fastExecConfig,
      domProbe = { WaitDomProbeResult.NotFound },
      onDiagnostic = { _, _, _ -> },
    )
    assertTrue("DOM_STABLE should succeed once DOM signature remains stable", domStable is ActionStepOutcome.Succeeded)
    assertTrue("DOM_STABLE must probe at least 4 times (2 mutations + >=2 stable)", domPolls >= 4)
  }

  @Test
  fun `VISUAL_TARGET_READY polls on-device OCR and succeeds when target appears with required confidence`() = runBlocking {
    val bridge = JavaScriptInspectionBridge(testDispatchers)
    val guard = AutomationSafetyGuard(StubProfileManager())
    var ocrCall = 0
    val fakeOcr = object : OcrTextRecognizer {
      override suspend fun recognize(screenshot: CapturedWebViewScreenshot): AppResult<OcrRecognitionResult> {
        ocrCall++
        val lines = if (ocrCall < 3) {
          listOf(RawOcrLine("Loading Canvas...", OcrBoundingBox(50, 50, 300, 100), 0.90f))
        } else {
          listOf(RawOcrLine("Continue Order", OcrBoundingBox(100, 200, 420, 260), 0.94f))
        }
        return AppResult.Success(
          OcrResultParser.parse(
            rawBlocks = listOf(RawOcrBlock(lines.first().text, lines.first().boundingBox, lines)),
            bitmapWidthPx = screenshot.metadata.bitmapWidthPx,
            bitmapHeightPx = screenshot.metadata.bitmapHeightPx,
            processingTimeMillis = 5L,
            engineName = "FakeOCR",
          )
        )
      }
    }
    val visualAdapter = VisualAutomationAdapter(ocrRecognizer = fakeOcr, safetyGuard = guard)
    val engine = WaitConditionEngine(bridge, guard, visualAutomationAdapter = visualAdapter)
    val port = FakeWaitPort()

    val outcome = engine.awaitCondition(
      action = waitAction(
        AdvancedWaitConfig(
          conditionType = AdvancedWaitConditionType.VISUAL_TARGET_READY,
          expectedText = "Continue Order",
          visualMinConfidence = 0.85f,
          timeoutMillis = 2_000L,
          pollIntervalMillis = 25L,
        ),
        selector = null,
      ),
      context = baseContext(),
      port = port,
      config = fastExecConfig,
      domProbe = { WaitDomProbeResult.NotFound },
      onDiagnostic = { _, _, _ -> },
    )
    assertTrue("VISUAL_TARGET_READY should succeed once OCR detects target", outcome is ActionStepOutcome.Succeeded)
    assertEquals(3, ocrCall)
  }

  @Test
  fun `timeout emits clear message and diagnostic, cancellation aborts promptly, and destroyed WebView or CAPTCHA fails immediately`() = runBlocking {
    val bridge = JavaScriptInspectionBridge(testDispatchers)
    val guard = AutomationSafetyGuard(StubProfileManager())
    val engine = WaitConditionEngine(bridge, guard)
    val port = FakeWaitPort()
    val ctx = baseContext()
    val events = mutableListOf<AutomationDiagnosticEventType>()

    // 1. Timeout handling
    val timedOut = engine.awaitCondition(
      action = waitAction(
        AdvancedWaitConfig(
          conditionType = AdvancedWaitConditionType.ELEMENT_VISIBLE,
          timeoutMillis = 260L,
          pollIntervalMillis = 30L,
        ),
      ),
      context = ctx,
      port = port,
      config = fastExecConfig,
      domProbe = { WaitDomProbeResult.NotFound },
      onDiagnostic = { t, _, _ -> events += t },
    )
    assertTrue(timedOut is ActionStepOutcome.Failed)
    val fail = (timedOut as ActionStepOutcome.Failed).failure
    assertEquals(AutomationFailureCategory.TIMEOUT, fail.category)
    assertTrue(fail.message.contains("Timed out after 260ms"))
    assertTrue(AutomationDiagnosticEventType.WAIT_CONDITION_TIMED_OUT in events)

    // 2. WebView destroyed mid-wait
    port.isDestroyed = true
    val destroyed = engine.awaitCondition(
      action = waitAction(AdvancedWaitConfig(conditionType = AdvancedWaitConditionType.PAGE_LOADED, timeoutMillis = 1_000L, pollIntervalMillis = 25L), selector = null),
      context = ctx,
      port = port,
      config = fastExecConfig,
      domProbe = { WaitDomProbeResult.NotFound },
      onDiagnostic = { _, _, _ -> },
    )
    assertTrue(destroyed is ActionStepOutcome.Failed)
    assertEquals(AutomationFailureCategory.WEBVIEW_DESTROYED, (destroyed as ActionStepOutcome.Failed).failure.category)

    // 3. CAPTCHA wait target blocked
    port.isDestroyed = false
    val captcha = engine.awaitCondition(
      action = waitAction(
        AdvancedWaitConfig(
          conditionType = AdvancedWaitConditionType.TEXT_PRESENT,
          expectedText = "I am not a robot reCAPTCHA",
          timeoutMillis = 1_000L,
          pollIntervalMillis = 25L,
        ),
        selector = null,
      ),
      context = ctx,
      port = port,
      config = fastExecConfig,
      domProbe = { WaitDomProbeResult.NotFound },
      onDiagnostic = { _, _, _ -> },
    )
    assertTrue(captcha is ActionStepOutcome.Failed)
    assertEquals(AutomationFailureCategory.SECURITY_RESTRICTION, (captcha as ActionStepOutcome.Failed).failure.category)

    // 4. Coroutine cancellation stops polling cleanly
    var cancelled = false
    val waitJob = launch {
      try {
        engine.awaitCondition(
          action = waitAction(AdvancedWaitConfig(conditionType = AdvancedWaitConditionType.ELEMENT_VISIBLE, timeoutMillis = 5_000L, pollIntervalMillis = 25L)),
          context = ctx,
          port = port,
          config = fastExecConfig,
          domProbe = { WaitDomProbeResult.NotFound },
          onDiagnostic = { _, _, _ -> },
        )
      } catch (_: CancellationException) {
        cancelled = true
      }
    }
    delay(60L)
    waitJob.cancel()
    waitJob.join()
    assertTrue("Wait loop must propagate CancellationException cleanly", cancelled)
  }

  private class FakeWaitPort(
    override val profileId: String = "profile_1",
    override val tabId: String = "tab_1",
    override val webViewInstanceId: String = "wv_1",
  ) : AutomationWebViewPort {
    override var currentUrl: String = "https://shop.example.com/cart"
    override var navigationGeneration: Long = 1L
    override var isDestroyed: Boolean = false
    override val isJavaScriptEnabled: Boolean = true
    override var isLoading: Boolean = false
    var scriptResponder: (String) -> String? = { """{"ok":true}""" }

    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      onResult(scriptResponder(script))
    }

    override fun getLiveViewportMetadata(): ViewportMetadata = ViewportMetadata(
      widthPx = 1080,
      heightPx = 1920,
      scrollX = 0,
      scrollY = 0,
      density = 2.0f,
      scale = 1.0f,
      pageUrl = currentUrl,
      navigationGeneration = navigationGeneration,
      webViewInstanceId = webViewInstanceId,
      capturedAtMillis = System.currentTimeMillis(),
    )

    override suspend fun captureVisibleScreenshot(maxDimensionPx: Int): AppResult<CapturedWebViewScreenshot> {
      val vp = getLiveViewportMetadata()
      return AppResult.Success(
        CapturedWebViewScreenshot(
          bitmap = null,
          metadata = ScreenshotCaptureMetadata(
            bitmapWidthPx = vp.widthPx,
            bitmapHeightPx = vp.heightPx,
            captureScaleX = 1f,
            captureScaleY = 1f,
            contentHash = "cap_1",
            viewport = vp,
          ),
        )
      )
    }
  }

  private class StubProfileManager : ProfileManager {
    private val defaultProfile = BrowserProfile(
      id = "profile_1",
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
    override val tabCountsByProfile: StateFlow<Map<String, Int>> = MutableStateFlow(mapOf("profile_1" to 1))
    override suspend fun initialize() = Unit
    override suspend fun getAllProfiles(): List<BrowserProfile> = listOf(defaultProfile)
    override suspend fun getProfile(profileId: String): BrowserProfile? = if (profileId == "profile_1") defaultProfile else null
    override suspend fun getActiveProfile(): BrowserProfile? = defaultProfile
    override suspend fun createProfile(profileName: String, description: String, avatarColor: Long, avatarIcon: ProfileAvatarIcon): AppResult<BrowserProfile> = AppResult.Success(defaultProfile)
    override suspend fun updateProfile(profileId: String, profileName: String, description: String, avatarColor: Long, avatarIcon: ProfileAvatarIcon): AppResult<BrowserProfile> = AppResult.Success(defaultProfile)
    override suspend fun deleteProfile(profileId: String): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun activateProfile(profileId: String): AppResult<BrowserProfile> = AppResult.Success(defaultProfile)
    override fun checkCompatibility(): ProfileCompatibilityStatus = compat
    override suspend fun restoreProfileSession(profileId: String): AppResult<BrowserProfile> = AppResult.Success(defaultProfile)
    override suspend fun getProfileSessionStatus(profileId: String): ProfileSessionStatus = ProfileSessionStatus.ACTIVE
  }
}
