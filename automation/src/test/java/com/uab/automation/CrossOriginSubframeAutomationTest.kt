package com.uab.automation

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.inspector.DomInspectionCoordinator
import com.uab.inspector.FormStateMonitor
import com.uab.inspector.InspectionPortProvider
import com.uab.inspector.InspectionWebViewPort
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.inspector.SelectorType
import com.uab.inspector.SubframeBridgePort
import com.uab.inspector.SubframeCommandResult
import com.uab.inspector.SubframeEndpointInfo
import com.uab.inspector.SubframeRecordedEventEnvelope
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
import com.uab.recorder.SerializedSelector
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class CrossOriginSubframeAutomationTest {

  private val dispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Default
    override val io: CoroutineDispatcher = Dispatchers.Default
    override val default: CoroutineDispatcher = Dispatchers.Default
  }

  private fun profileManager(): ProfileManager = object : ProfileManager {
    private val defaultProfile = BrowserProfile(
      id = "p1",
      profileName = "Default",
      profileKey = "default_profile",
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

  @Test
  fun executeAction_replaysRecordedFlowToolButtonClickAndTextInputViaSubframeBridge() = runBlocking {
    val flowOrigin = "https://flowtool123.scf.usercontent.goog"
    val flowFrameId = "xframe:$flowOrigin"
    val dispatchedSubframeCommands = mutableListOf<String>()

    val fakeSubframeBridge = object : SubframeBridgePort {
      override fun listSubframes(): List<SubframeEndpointInfo> = listOf(
        SubframeEndpointInfo(
          frameToken = "xf_ft1",
          frameId = flowFrameId,
          origin = flowOrigin,
          url = "$flowOrigin/tool",
          width = 360,
          height = 640,
          lastSeenMillis = 100L,
        )
      )

      override fun syncRecordingState(sessionId: String?, active: Boolean, paused: Boolean) = Unit
      override fun drainRecordedEvents(sessionId: String): List<SubframeRecordedEventEnvelope> = emptyList()
      override suspend fun dispatchCommandToAll(commandJson: String, timeoutMillis: Long): List<SubframeCommandResult> = emptyList()
      override fun broadcastCommand(commandJson: String) = Unit

      override suspend fun dispatchCommand(
        commandJson: String,
        targetFrameId: String?,
        targetUrlHint: String?,
        targetFrameToken: String?,
        timeoutMillis: Long,
      ): SubframeCommandResult {
        dispatchedSubframeCommands.add(commandJson)
        val payload = when {
          commandJson.contains("\"probe_selectors\"") ->
            """{"results":[{"index":0,"matchCount":1,"isSyntaxValid":true,"frameAvailable":true}]}"""
          commandJson.contains("\"inspect_target\"") -> {
            val isInput = commandJson.contains("prompt-box")
            """
            {
              "frameAvailable": true,
              "syntaxValid": true,
              "matchCount": 1,
              "candidates": [],
              "resolved": {
                "index": 0,
                "tagName": "${if (isInput) "textarea" else "button"}",
                "category": "${if (isInput) "TEXTAREA" else "BUTTON"}",
                "accessibleName": "${if (isInput) "Prompt" else "Generate"}",
                "visibleText": "${if (isInput) "" else "Generate"}",
                "visible": true,
                "enabled": true,
                "obscured": false,
                "sensitive": false,
                "bounds": { "x": 20, "y": 40, "width": 120, "height": 44 },
                "normX": 0.4,
                "normY": 0.3
              }
            }
            """.trimIndent()
          }
          commandJson.contains("\"execute_action\"") ->
            """{"ok":true,"eventIsTrusted":false,"message":"Executed inside embedded Flow Tool."}"""
          else -> """{"ok":false}"""
        }
        return SubframeCommandResult(
          ok = true,
          frameToken = "xf_ft1",
          frameId = flowFrameId,
          origin = flowOrigin,
          url = "$flowOrigin/tool",
          payloadJson = payload,
        )
      }
    }

    val fakePort = object : AutomationWebViewPort {
      override val tabId = "t1"
      override val profileId = "p1"
      override val currentUrl = "https://flow.google.com/project/p1/tool/t1"
      override val navigationGeneration = 1L
      override val isDestroyed = false
      override val isJavaScriptEnabled = true
      override val isLoading = false
      override val webViewInstanceId = "wv1"
      override val subframeBridge: SubframeBridgePort = fakeSubframeBridge
      override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
        error("Main-frame evaluateJavascript should not be called for xframe: target actions!")
      }
    }

    val jsBridge = JavaScriptInspectionBridge(dispatchers)
    val coordinator = DomInspectionCoordinator(
      bridge = jsBridge,
      formStateMonitor = FormStateMonitor(jsBridge),
      dispatchers = dispatchers,
    )
    coordinator.attachPortProvider(object : InspectionPortProvider {
      override fun getPort(profileId: String, tabId: String): InspectionWebViewPort = fakePort
    })
    coordinator.onActiveTargetChanged("p1", "t1", fakePort.currentUrl)

    val executor = AutomationActionExecutor(
      domInspector = coordinator,
      elementReidentifier = ElementReidentifier(coordinator),
      jsBridge = jsBridge,
      safetyGuard = AutomationSafetyGuard(profileManager()),
    )

    val context = AutomationContext(
      executionId = "exec_flow",
      recordingId = "rec_flow",
      recordingName = "Flow Tool Run",
      profileId = "p1",
      tabId = "t1",
      webViewInstanceId = "wv1",
      currentPageUrl = fakePort.currentUrl,
    )

    val typeAction = RecordedActionRecord(
      id = "a_type",
      recordingId = "rec_flow",
      sequenceNumber = 1,
      actionType = RecordedActionType.TEXT_CHANGE,
      description = "Type Prompt",
      payload = RecordedActionPayload(pageUrl = fakePort.currentUrl, inputText = "Build a daily report"),
      target = RecordedTargetMetadata(
        primarySelector = SerializedSelector(
          type = SelectorType.CSS.name,
          value = "textarea[data-testid=\"prompt-box\"]",
          isVerifiedUnique = true,
          frameId = flowFrameId,
        ),
        tagName = "textarea",
        elementCategory = "TEXTAREA",
        accessibleName = "Prompt",
        frameId = flowFrameId,
        framePath = listOf("main", flowFrameId),
        stableAttributes = mapOf("uab_frame_origin" to flowOrigin, "uab_frame_url" to "$flowOrigin/tool"),
      ),
      timestampMillis = 10L,
    )

    val clickAction = RecordedActionRecord(
      id = "a_click",
      recordingId = "rec_flow",
      sequenceNumber = 2,
      actionType = RecordedActionType.CLICK,
      description = "Click Generate",
      payload = RecordedActionPayload(pageUrl = fakePort.currentUrl),
      target = RecordedTargetMetadata(
        primarySelector = SerializedSelector(
          type = SelectorType.CSS.name,
          value = "button[data-testid=\"gen-btn\"]",
          isVerifiedUnique = true,
          frameId = flowFrameId,
        ),
        tagName = "button",
        elementCategory = "BUTTON",
        accessibleName = "Generate",
        frameId = flowFrameId,
        framePath = listOf("main", flowFrameId),
        stableAttributes = mapOf("uab_frame_origin" to flowOrigin, "uab_frame_url" to "$flowOrigin/tool"),
      ),
      timestampMillis = 20L,
    )

    val typeOutcome = executor.executeAction(typeAction, context, fakePort, AutomationExecutionConfig()) { _, _, _ -> }
    assertTrue("Expected TYPE_TEXT success, got $typeOutcome", typeOutcome is ActionStepOutcome.Succeeded)

    val clickOutcome = executor.executeAction(clickAction, context, fakePort, AutomationExecutionConfig()) { _, _, _ -> }
    assertTrue("Expected CLICK success, got $clickOutcome", clickOutcome is ActionStepOutcome.Succeeded)

    assertTrue(dispatchedSubframeCommands.any { it.contains("\"TYPE_TEXT\"") && it.contains("Build a daily report") })
    assertTrue(dispatchedSubframeCommands.any { it.contains("\"CLICK\"") && it.contains("gen-btn") })
    assertEquals(6, dispatchedSubframeCommands.size) // 2x (probe_selectors + inspect_target + execute_action)
  }
}
