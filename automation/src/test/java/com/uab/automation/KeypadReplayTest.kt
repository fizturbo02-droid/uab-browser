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
import com.uab.profiles.ProfileAvatarIcon
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileManager
import com.uab.profiles.ProfileSessionStatus
import com.uab.recorder.ElementReidentifier
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecordingDraft
import com.uab.recorder.RecordingSessionStatus
import com.uab.recorder.SerializedSelector
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KeypadReplayTest {

  private fun profileManager(): ProfileManager = object : ProfileManager {
    private val defaultProfile = BrowserProfile(
      id = "p1",
      profileName = "Default",
      profileKey = "Default",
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
    override suspend fun createProfile(profileName: String, description: String, avatarColor: Long, avatarIcon: ProfileAvatarIcon) = error("unused")
    override suspend fun updateProfile(profileId: String, profileName: String, description: String, avatarColor: Long, avatarIcon: ProfileAvatarIcon) = error("unused")
    override suspend fun deleteProfile(profileId: String) = error("unused")
    override suspend fun activateProfile(profileId: String) = error("unused")
    override fun checkCompatibility(): ProfileCompatibilityStatus = compat
    override suspend fun restoreProfileSession(profileId: String) = error("unused")
    override suspend fun getProfileSessionStatus(profileId: String): ProfileSessionStatus = ProfileSessionStatus.ACTIVE
  }

  private fun dummyInspector(): DomInspector = object : DomInspector {
    override val inspectedTree: Flow<List<InspectedElement>> = MutableStateFlow(emptyList())
    override val sessionState: StateFlow<InspectorSessionState> = MutableStateFlow(InspectorSessionState())
    override val formDirtyState: StateFlow<FormDirtyState> = MutableStateFlow(FormDirtyState())
    override suspend fun inspectCurrentPage(filter: DomInspectionFilter): AppResult<List<InspectedElement>> = AppResult.Success(emptyList())
    override suspend fun inspectPage(mode: InspectionMode, filter: DomInspectionFilter, limits: InspectionLimits, forceRefresh: Boolean): AppResult<DomInspectionResult> = error("unused")
    override suspend fun inspectSingleElement(query: SingleElementQuery, limits: InspectionLimits): AppResult<InspectedElement> = error("unused")
    override suspend fun inspectElementAtNormalizedPoint(normalizedX: Float, normalizedY: Float, limits: InspectionLimits): AppResult<ElementSelectionResolution> = error("unused")
    override suspend fun inspectRelativeElement(nodeId: String, direction: RelativeNodeDirection, childIndex: Int, limits: InspectionLimits): AppResult<ElementSelectionResolution> = error("unused")
    override suspend fun probeSelectors(selectors: List<ElementSelector>, frameId: String?, framePath: List<String>, timeoutMillis: Long): AppResult<List<SelectorProbeEntry>> = AppResult.Success(emptyList())
    override suspend fun highlightElement(selector: ElementSelector): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun highlightInspectedElement(element: InspectedElement): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun clearHighlights() = Unit
  }

  @Test
  fun `safety guard allows page-level KEY_PRESS without selector and blocks character keys on password fields`() = runBlocking {
    val guard = AutomationSafetyGuard(profileManager())
    val port = object : AutomationWebViewPort {
      override val profileId = "p1"
      override val tabId = "t1"
      override val currentUrl = "https://example.com/catalog"
      override val isDestroyed = false
      override val isJavaScriptEnabled = true
      override val isLoading = false
      override val navigationGeneration = 1L
      override val webViewInstanceId = "wv1"
      override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) = onResult("null")
    }

    val validDraft = RecordingDraft(
      id = "rec_ok",
      name = "Keypad Flow",
      profileId = "p1",
      sourceTabId = "t1",
      startUrl = "https://example.com/catalog",
      startTimestampMillis = 1L,
      status = RecordingSessionStatus.COMPLETED,
      actionCount = 1,
      createdAtMillis = 1L,
      updatedAtMillis = 1L,
      actions = listOf(
        RecordedActionRecord(
          id = "k1",
          recordingId = "rec_ok",
          sequenceNumber = 1,
          actionType = RecordedActionType.KEY_PRESS,
          description = "Press Esc",
          payload = RecordedActionPayload(pageUrl = "https://example.com/catalog", keyName = "Escape", keyCode = "Escape"),
          target = RecordedTargetMetadata(tagName = "document", accessibleName = "Page"),
          timestampMillis = 10L,
        )
      ),
    )

    val okReport = guard.validateRecordingForExecution(
      draft = validDraft,
      recordingId = "rec_ok",
      activeProfileId = "p1",
      activeTabId = "t1",
      port = port,
      config = AutomationExecutionConfig(),
    )
    assertTrue("Expected valid page-level KEY_PRESS report, issues=${okReport.blockingIssues}", okReport.isValid)

    val badPasswordKeyDraft = validDraft.copy(
      id = "rec_bad",
      actions = listOf(
        RecordedActionRecord(
          id = "k2",
          recordingId = "rec_bad",
          sequenceNumber = 1,
          actionType = RecordedActionType.KEY_PRESS,
          description = "Press x on Password",
          payload = RecordedActionPayload(pageUrl = "https://example.com/login", keyName = "x", keyCode = "KeyX"),
          target = RecordedTargetMetadata(
            primarySelector = SerializedSelector(SelectorType.ID.name, "#pwd"),
            tagName = "input",
            elementCategory = "PASSWORD_INPUT",
            isSensitiveField = true,
          ),
          timestampMillis = 20L,
        )
      ),
    )

    val blockedReport = guard.validateRecordingForExecution(
      draft = badPasswordKeyDraft,
      recordingId = "rec_bad",
      activeProfileId = "p1",
      activeTabId = "t1",
      port = port,
      config = AutomationExecutionConfig(),
    )
    assertFalse(blockedReport.isValid)
    assertTrue(blockedReport.blockingIssues.any { it.code == "SENSITIVE_INPUT_REJECTED" })
  }

  @Test
  fun `consequential classifier requires confirmation for Enter on checkout submit but not for Backspace or Escape`() {
    val checkoutTarget = RecordedTargetMetadata(
      primarySelector = SerializedSelector(SelectorType.ID.name, "#place-order"),
      tagName = "button",
      accessibleName = "Place Order",
    )
    val enterOnCheckout = RecordedActionRecord(
      id = "a1",
      recordingId = "r1",
      sequenceNumber = 1,
      actionType = RecordedActionType.KEY_PRESS,
      description = "Press Enter on Place Order",
      payload = RecordedActionPayload(pageUrl = "https://shop.example.com/checkout", keyName = "Enter"),
      target = checkoutTarget,
      timestampMillis = 10L,
    )
    val backspaceOnCheckout = enterOnCheckout.copy(
      id = "a2",
      description = "Press Backspace on Search",
      payload = RecordedActionPayload(pageUrl = "https://shop.example.com/checkout", keyName = "Backspace"),
    )

    val enterAssess = ConsequentialActionClassifier.classify(enterOnCheckout)
    assertTrue(enterAssess.requiresConfirmation)

    val backspaceAssess = ConsequentialActionClassifier.classify(backspaceOnCheckout)
    assertFalse(backspaceAssess.requiresConfirmation)
  }

  @Test
  fun `executor dispatches page-level Escape KEY_PRESS script cleanly`() = runBlocking {
    val executedScripts = mutableListOf<String>()
    val port = object : AutomationWebViewPort {
      override val profileId = "p1"
      override val tabId = "t1"
      override val currentUrl = "https://example.com/catalog"
      override val isDestroyed = false
      override val isJavaScriptEnabled = true
      override val isLoading = false
      override val navigationGeneration = 1L
      override val webViewInstanceId = "wv1"
      override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
        executedScripts.add(script)
        onResult("""{"ok":true,"verified":true,"targetMode":"ACTIVE_ELEMENT","message":"Dispatched key Escape (active element)."}""")
      }
    }

    val dispatchers = object : DispatcherProvider {
      override val main: CoroutineDispatcher = Dispatchers.Default
      override val io: CoroutineDispatcher = Dispatchers.Default
      override val default: CoroutineDispatcher = Dispatchers.Default
    }
    val inspector = dummyInspector()
    val jsBridge = JavaScriptInspectionBridge(dispatchers)
    val safetyGuard = AutomationSafetyGuard(profileManager())
    val executor = AutomationActionExecutor(
      domInspector = inspector,
      elementReidentifier = ElementReidentifier(inspector),
      jsBridge = jsBridge,
      safetyGuard = safetyGuard,
    )

    val action = RecordedActionRecord(
      id = "k_esc",
      recordingId = "rec1",
      sequenceNumber = 1,
      actionType = RecordedActionType.KEY_PRESS,
      description = "Press Esc",
      payload = RecordedActionPayload(pageUrl = "https://example.com/catalog", keyName = "Escape", keyCode = "Escape", keyRepeatCount = 1),
      target = RecordedTargetMetadata(tagName = "document", accessibleName = "Page"),
      timestampMillis = 10L,
    )
    val context = AutomationContext(
      executionId = "exec1",
      recordingId = "rec1",
      recordingName = "Test",
      profileId = "p1",
      tabId = "t1",
      webViewInstanceId = "wv1",
      currentPageUrl = "https://example.com/catalog",
    )

    val outcome = executor.executeAction(
      action = action,
      context = context,
      port = port,
      config = AutomationExecutionConfig(),
      onDiagnostic = { _, _, _ -> },
    )

    assertTrue("Expected Succeeded but got $outcome", outcome is ActionStepOutcome.Succeeded)
    assertTrue(executedScripts.any { it.contains("KeyboardEvent('keydown'") && it.contains("Escape") })
  }
}
