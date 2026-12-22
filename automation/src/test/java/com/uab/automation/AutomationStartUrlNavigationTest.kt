package com.uab.automation

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.core.UrlNormalizer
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
import com.uab.workflow.CompiledWorkflowPlan
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutomationStartUrlNavigationTest {

  private val testDispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Default
    override val io: CoroutineDispatcher = Dispatchers.Default
    override val default: CoroutineDispatcher = Dispatchers.Default
  }

  private val fastConfig = AutomationExecutionConfig(
    timeoutPolicy = AutomationTimeoutPolicy(
      elementResolutionMillis = 2_500L,
      elementWaitMillis = 2_500L,
      standardActionMillis = 2_500L,
      pageNavigationMillis = 2_500L,
      pollIntervalMillis = 25L,
    ),
    retryPolicy = AutomationRetryPolicy(
      maxRetries = 1,
      initialDelayMillis = 20L,
      backoffMultiplier = 1.5,
      maxDelayMillis = 60L,
    ),
    smartRecognition = SmartRecognitionConfig(
      dynamicRenderRetries = 2,
      dynamicRenderRetryDelayMillis = 20L,
    ),
  )

  @Test
  fun `safety guard permits starting from home page when valid startUrl and tabNavigator exist`() = runBlocking {
    val guard = AutomationSafetyGuard(FakeProfileManager())
    val draft = sampleDraft(startUrl = "https://app.example.com/dashboard?tab=tasks")

    val report = guard.validateRecordingForExecution(
      draft = draft,
      recordingId = draft.id,
      activeProfileId = "p1",
      activeTabId = "t1",
      port = null,
      config = fastConfig,
      canOpenStartUrlInBrowser = true,
    )

    assertTrue("Expected isValid=true, issues=${report.issues}", report.isValid)
    assertTrue(report.issues.any { it.code == "START_URL_AUTO_NAVIGATION" && !it.isBlocking })
    assertFalse(report.issues.any { it.isBlocking })
  }

  @Test
  fun `recording execution navigates to full startUrl via port loadUrl before Step 1`() = runBlocking {
    val targetStartUrl = "https://portal.example.com/forms/intake?src=auto"
    val loadedUrls = mutableListOf<String>()
    var step1CurrentUrlAtInspect = ""

    lateinit var coordinator: AutomationExecutionCoordinator
    val port = NavigableFakePort(
      currentUrl = "https://other.example.org/landing",
      onLoadUrl = { url ->
        loadedUrls += url
        this.currentUrl = url
        this.navigationGeneration += 1L
        this.isLoading = false
        coordinator.onPageFinished("p1", "t1", url)
        true
      },
      scriptHandler = { script ->
        if (script.contains("candidates:")) {
          step1CurrentUrlAtInspect = currentUrl
          okInspectJson()
        } else {
          """{"ok": true, "message": "Action verified."}"""
        }
      },
    )

    coordinator = buildCoordinator(
      draft = sampleDraft(startUrl = targetStartUrl),
      portProvider = { _, _ -> port },
    )
    coordinator.onActiveTargetChanged("p1", "t1", port.currentUrl)

    val startRes = coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig)
    assertTrue("Expected startRecordingExecution Success, got $startRes", startRes is AppResult.Success)

    val finalState = withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals("Failure: ${finalState.lastFailure}", AutomationExecutionStatus.COMPLETED, finalState.status)
    assertEquals(listOf(targetStartUrl), loadedUrls)
    assertEquals(targetStartUrl, step1CurrentUrlAtInspect)
  }

  @Test
  fun `recording execution from uab home navigates via tabNavigator and mounts WebView before Step 1`() = runBlocking {
    val targetStartUrl = "https://shop.example.com/cart/checkout"
    val navigatedUrls = mutableListOf<String>()
    var mountedPort: NavigableFakePort? = null

    lateinit var coordinator: AutomationExecutionCoordinator
    coordinator = buildCoordinator(
      draft = sampleDraft(startUrl = targetStartUrl),
      portProvider = { _, _ -> mountedPort },
      tabNavigator = { profileId, tabId, url ->
        navigatedUrls += url
        val newPort = NavigableFakePort(
          profileId = profileId,
          tabId = tabId,
          currentUrl = url,
          scriptHandler = { script ->
            if (script.contains("candidates:")) okInspectJson() else """{"ok": true, "message": "Action verified."}"""
          },
        )
        mountedPort = newPort
        coordinator.onActiveTargetChanged(profileId, tabId, url)
        coordinator.onPageFinished(profileId, tabId, url)
        true
      },
    )
    coordinator.onActiveTargetChanged("p1", "t1", UrlNormalizer.INTERNAL_HOME_URL)

    val startRes = coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig)
    assertTrue("Expected startRecordingExecution Success from home page, got $startRes", startRes is AppResult.Success)

    val finalState = withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals("Failure: ${finalState.lastFailure}", AutomationExecutionStatus.COMPLETED, finalState.status)
    assertEquals(listOf(targetStartUrl), navigatedUrls)
  }

  @Test
  fun `compiled workflow auto-navigates to plan startUrl before executing first action`() = runBlocking {
    val workflowStartUrl = "https://crm.example.com/leads/new"
    val loadedUrls = mutableListOf<String>()

    lateinit var coordinator: AutomationExecutionCoordinator
    val port = NavigableFakePort(
      currentUrl = "https://different.example.com/",
      onLoadUrl = { url ->
        loadedUrls += url
        this.currentUrl = url
        this.navigationGeneration += 1L
        coordinator.onPageFinished("p1", "t1", url)
        true
      },
      scriptHandler = { script ->
        if (script.contains("candidates:")) okInspectJson() else """{"ok": true, "message": "Action verified."}"""
      },
    )

    coordinator = buildCoordinator(
      draft = sampleDraft(startUrl = workflowStartUrl),
      portProvider = { _, _ -> port },
    )
    coordinator.onActiveTargetChanged("p1", "t1", port.currentUrl)

    val plan = CompiledWorkflowPlan(
      workflowId = "wf_nav_1",
      workflowName = "Lead Intake Workflow",
      profileId = "p1",
      sourceRevision = 1,
      startUrl = workflowStartUrl,
      compilationFingerprint = "fp_nav_1",
      compiledActions = listOf(sampleClickAction()),
      sourceNodeIdToActionIndices = mapOf("act_1" to listOf(0)),
      warnings = emptyList(),
      compiledAtMillis = 1700000000L,
    )

    val res = coordinator.startCompiledPlanExecution(plan, "p1", "t1", fastConfig)
    assertTrue("Expected compiled workflow start Success, got $res", res is AppResult.Success)

    val finalState = withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals("Failure: ${finalState.lastFailure}", AutomationExecutionStatus.COMPLETED, finalState.status)
    assertEquals(listOf(workflowStartUrl), loadedUrls)
  }

  @Test
  fun `smart dynamic object finder retries SPA render and propagates shadowPath to click script`() = runBlocking {
    val startUrl = "https://spa.example.com/app"
    var smartScanCalls = 0
    var capturedClickScript = ""

    val port = NavigableFakePort(
      currentUrl = startUrl,
      supportsNativeTap = false,
      scriptHandler = { script ->
        when {
          script.contains("smartCandidates") -> {
            smartScanCalls++
            if (smartScanCalls == 1) {
              """{"smartRecognition": true, "frameAvailable": true, "smartCandidates": []}"""
            } else {
              """
              {
                "smartRecognition": true,
                "frameAvailable": true,
                "smartCandidates": [
                  {
                    "smartIndex": 2,
                    "smartSelector": "[data-uab-smart-idx=\"2\"]",
                    "tagName": "button",
                    "category": "BUTTON",
                    "accessibleName": "Continue",
                    "visibleText": "Continue",
                    "shadowPath": ["my-app-shell"],
                    "visible": true,
                    "enabled": true,
                    "obscured": false,
                    "sensitive": false,
                    "normX": 0.5,
                    "normY": 0.5,
                    "bounds": {"x": 80, "y": 140, "width": 120, "height": 44}
                  }
                ]
              }
              """.trimIndent()
            }
          }
          script.contains("candidates:") -> {
            """{"frameAvailable": true, "syntaxValid": true, "matchCount": 0, "challenge": ""}"""
          }
          else -> {
            capturedClickScript = script
            """{"ok": true, "message": "Clicked."}"""
          }
        }
      },
    )

    val domInspector = NoOpDomInspector(matchPrimarySelector = false)
    val executor = AutomationActionExecutor(
      domInspector = domInspector,
      elementReidentifier = ElementReidentifier(domInspector),
      jsBridge = JavaScriptInspectionBridge(testDispatchers),
      safetyGuard = AutomationSafetyGuard(FakeProfileManager()),
    )

    val context = AutomationContext(
      executionId = "exec_smart_1",
      recordingId = "rec_1",
      recordingName = "Dynamic SPA Flow",
      profileId = "p1",
      tabId = "t1",
      webViewInstanceId = port.webViewInstanceId,
      currentPageUrl = startUrl,
    )

    val outcome = executor.executeAction(
      action = sampleClickAction(),
      context = context,
      port = port,
      config = fastConfig,
      onDiagnostic = { _, _, _ -> },
    )

    assertTrue("Expected ActionStepOutcome.Succeeded, got $outcome", outcome is ActionStepOutcome.Succeeded)
    assertEquals(2, smartScanCalls)
    assertTrue("Expected shadowPath host 'my-app-shell' propagated to click script, got: $capturedClickScript", capturedClickScript.contains("my-app-shell"))
  }

  private suspend fun buildCoordinator(
    draft: RecordingDraft,
    portProvider: (String, String) -> AutomationWebViewPort?,
    tabNavigator: (suspend (String, String, String) -> Boolean)? = null,
  ): AutomationExecutionCoordinator {
    val recordingRepo = RecordedActionRepository(InMemoryRecordingPersistence())
    assertTrue(recordingRepo.saveRecordingDraft(draft) is AppResult.Success)
    val execRepo = InMemoryExecutionRepo()
    val switchGuard = DefaultProfileSwitchGuard()
    val domInspector = NoOpDomInspector()
    val safetyGuard = AutomationSafetyGuard(FakeProfileManager())
    val executor = AutomationActionExecutor(
      domInspector = domInspector,
      elementReidentifier = ElementReidentifier(domInspector),
      jsBridge = JavaScriptInspectionBridge(testDispatchers),
      safetyGuard = safetyGuard,
    )
    val dispatcher = AutomationActionDispatcher(executor = executor, safetyGuard = safetyGuard)
    val coordinator = AutomationExecutionCoordinator(
      recordingRepository = recordingRepo,
      executionRepository = execRepo,
      safetyGuard = safetyGuard,
      dispatcher = dispatcher,
      domInspector = domInspector,
      switchGuard = switchGuard,
      dispatchers = testDispatchers,
      tabNavigator = tabNavigator,
    )
    coordinator.attachPortProvider(object : AutomationPortProvider {
      override fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort? =
        portProvider(profileId, tabId)
    })
    return coordinator
  }

  private fun sampleDraft(startUrl: String): RecordingDraft = RecordingDraft(
    id = "rec_1",
    name = "Start URL Recording",
    description = "",
    profileId = "p1",
    sourceTabId = "t1",
    startUrl = startUrl,
    startTimestampMillis = 1700000000L,
    endTimestampMillis = 1700001000L,
    status = RecordingSessionStatus.COMPLETED,
    actionCount = 1,
    createdAtMillis = 1700000000L,
    updatedAtMillis = 1700001000L,
    actions = listOf(sampleClickAction(pageUrl = startUrl)),
  )

  private fun sampleClickAction(pageUrl: String = "https://portal.example.com/forms/intake"): RecordedActionRecord =
    RecordedActionRecord(
      id = "act_1",
      recordingId = "rec_1",
      sequenceNumber = 1,
      actionType = RecordedActionType.CLICK,
      description = "Click Continue",
      payload = RecordedActionPayload(pageUrl = pageUrl),
      target = RecordedTargetMetadata(
        tagName = "button",
        elementCategory = "BUTTON",
        accessibleName = "Continue",
        sanitizedText = "Continue",
        primarySelector = SerializedSelector(SelectorType.ID.name, "#continue-btn", 0.95f),
      ),
      timestampMillis = 1700000100L,
    )

  private fun okInspectJson(): String = """
    {
      "frameAvailable": true,
      "syntaxValid": true,
      "matchCount": 1,
      "challenge": "",
      "resolved": {
        "index": 0,
        "tagName": "button",
        "category": "BUTTON",
        "accessibleName": "Continue",
        "visible": true,
        "enabled": true,
        "obscured": false,
        "sensitive": false,
        "normX": 0.5,
        "normY": 0.5,
        "bounds": {"x": 100, "y": 200, "width": 120, "height": 44}
      },
      "candidates": []
    }
  """.trimIndent()

  private class NavigableFakePort(
    override val profileId: String = "p1",
    override val tabId: String = "t1",
    override val webViewInstanceId: String = "wv_nav_1",
    override var currentUrl: String = "https://example.com",
    override var navigationGeneration: Long = 1L,
    override var isDestroyed: Boolean = false,
    override var isJavaScriptEnabled: Boolean = true,
    override var isLoading: Boolean = false,
    override val supportsNativeTap: Boolean = true,
    override val supportsNavigation: Boolean = true,
    var onLoadUrl: (NavigableFakePort.(String) -> Boolean)? = null,
    var scriptHandler: (NavigableFakePort.(String) -> String?) = { "{}" },
  ) : AutomationWebViewPort {
    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      onResult(scriptHandler(script))
    }

    override fun dispatchNativeTap(normalizedX: Float, normalizedY: Float, onResult: (Boolean) -> Unit) {
      onResult(true)
    }

    override fun loadUrl(url: String): Boolean {
      return onLoadUrl?.invoke(this, url) ?: run {
        currentUrl = url
        navigationGeneration += 1L
        true
      }
    }
  }

  private class FakeProfileManager : ProfileManager {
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
    override suspend fun createProfile(
      profileName: String,
      description: String,
      avatarColor: Long,
      avatarIcon: ProfileAvatarIcon,
    ): AppResult<BrowserProfile> = error("unused")
    override suspend fun updateProfile(
      profileId: String,
      profileName: String,
      description: String,
      avatarColor: Long,
      avatarIcon: ProfileAvatarIcon,
    ): AppResult<BrowserProfile> = error("unused")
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
    override fun observeSessionsForProfile(profileId: String): Flow<List<RecordingSessionEntity>> =
      sessions.map { list -> list.filter { it.profileId == profileId } }
    override fun observeSession(recordingId: String): Flow<RecordingSessionEntity?> =
      sessions.map { list -> list.firstOrNull { it.id == recordingId } }
    override fun observeActions(recordingId: String): Flow<List<RecordedActionEntity>> =
      actions.map { map -> map[recordingId].orEmpty().sortedBy { it.sequenceNumber } }
    override suspend fun getSession(recordingId: String): RecordingSessionEntity? =
      sessions.value.firstOrNull { it.id == recordingId }
    override suspend fun getActions(recordingId: String): List<RecordedActionEntity> =
      actions.value[recordingId].orEmpty().sortedBy { it.sequenceNumber }
    override suspend fun saveSessionWithActions(session: RecordingSessionEntity, actions: List<RecordedActionEntity>) {
      sessions.value = sessions.value.filterNot { it.id == session.id } + session
      this.actions.value = this.actions.value + (session.id to actions)
    }
    override suspend fun replaceActions(recordingId: String, actions: List<RecordedActionEntity>, updatedAtMillis: Long) {
      this.actions.value = this.actions.value + (recordingId to actions)
      sessions.value = sessions.value.map {
        if (it.id == recordingId) it.copy(actionCount = actions.size, updatedAtMillis = updatedAtMillis) else it
      }
    }
    override suspend fun updateSessionMetadata(recordingId: String, name: String, description: String, updatedAtMillis: Long) {
      sessions.value = sessions.value.map {
        if (it.id == recordingId) it.copy(name = name, description = description, updatedAtMillis = updatedAtMillis) else it
      }
    }
    override suspend fun updateSessionStartUrl(recordingId: String, startUrl: String, updatedAtMillis: Long) {
      sessions.value = sessions.value.map {
        if (it.id == recordingId) it.copy(startUrl = startUrl, updatedAtMillis = updatedAtMillis) else it
      }
    }
    override suspend fun deleteSession(recordingId: String) {
      sessions.value = sessions.value.filterNot { it.id == recordingId }
      actions.value = actions.value - recordingId
    }
    override suspend fun deleteSessionsForProfile(profileId: String) {
      val ids = sessions.value.filter { it.profileId == profileId }.map { it.id }.toSet()
      sessions.value = sessions.value.filterNot { it.id in ids }
      actions.value = actions.value - ids
    }
  }

  private class InMemoryExecutionRepo : AutomationExecutionRepository {
    val sessions = linkedMapOf<String, AutomationResult>()
    val actionResultsByExec = linkedMapOf<String, MutableList<AutomationActionResult>>()
    val diagnosticsByExec = linkedMapOf<String, MutableList<AutomationDiagnosticEntry>>()

    override fun observeAllExecutions(limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(sessions.values.toList())
    override fun observeExecutionsForRecording(recordingId: String, limit: Int): Flow<List<AutomationResult>> =
      MutableStateFlow(sessions.values.filter { it.recordingId == recordingId })
    override fun observeExecutionsForProfile(profileId: String, limit: Int): Flow<List<AutomationResult>> =
      MutableStateFlow(sessions.values.filter { it.profileId == profileId })
    override fun observeActionResults(executionId: String): Flow<List<AutomationActionResult>> =
      MutableStateFlow(actionResultsByExec[executionId].orEmpty())
    override fun observeDiagnostics(executionId: String, limit: Int): Flow<List<AutomationDiagnosticEntry>> =
      MutableStateFlow(diagnosticsByExec[executionId].orEmpty())
    override suspend fun getExecutionWithResults(executionId: String): AutomationResult? = sessions[executionId]
    override suspend fun getDiagnostics(executionId: String, limit: Int): List<AutomationDiagnosticEntry> =
      diagnosticsByExec[executionId].orEmpty()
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

  private class NoOpDomInspector(
    private val matchPrimarySelector: Boolean = true,
  ) : DomInspector {
    override val inspectedTree: Flow<List<InspectedElement>> = MutableStateFlow(emptyList())
    override val sessionState: StateFlow<InspectorSessionState> = MutableStateFlow(InspectorSessionState())
    override val formDirtyState: StateFlow<FormDirtyState> = MutableStateFlow(FormDirtyState())
    override suspend fun inspectCurrentPage(filter: DomInspectionFilter): AppResult<List<InspectedElement>> = AppResult.Success(emptyList())
    override suspend fun inspectPage(mode: InspectionMode, filter: DomInspectionFilter, limits: InspectionLimits, forceRefresh: Boolean): AppResult<DomInspectionResult> = error("unused")
    override suspend fun inspectSingleElement(query: SingleElementQuery, limits: InspectionLimits): AppResult<InspectedElement> = error("unused")
    override suspend fun inspectElementAtNormalizedPoint(normalizedX: Float, normalizedY: Float, limits: InspectionLimits): AppResult<ElementSelectionResolution> = error("unused")
    override suspend fun inspectRelativeElement(nodeId: String, direction: RelativeNodeDirection, childIndex: Int, limits: InspectionLimits): AppResult<ElementSelectionResolution> = error("unused")
    override suspend fun probeSelectors(selectors: List<ElementSelector>, frameId: String?, framePath: List<String>, timeoutMillis: Long): AppResult<List<SelectorProbeEntry>> {
      if (!matchPrimarySelector) return AppResult.Success(emptyList())
      return AppResult.Success(
        selectors.map { sel ->
          SelectorProbeEntry(
            selector = sel,
            matchCount = 1,
            isSyntaxValid = true,
            frameAvailable = true,
          )
        }
      )
    }
    override suspend fun highlightElement(selector: ElementSelector): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun highlightInspectedElement(element: InspectedElement): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun clearHighlights() = Unit
  }
}
