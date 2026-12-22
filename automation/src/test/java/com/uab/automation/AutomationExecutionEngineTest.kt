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
import com.uab.profiles.ProfileSwitchGuard
import com.uab.recorder.ElementReidentificationOutcome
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutomationExecutionEngineTest {

  private val testDispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Default
    override val io: CoroutineDispatcher = Dispatchers.Default
    override val default: CoroutineDispatcher = Dispatchers.Default
  }

  private val fastConfig = AutomationExecutionConfig(
    timeoutPolicy = AutomationTimeoutPolicy(
      elementResolutionMillis = 2_000L,
      elementWaitMillis = 2_000L,
      standardActionMillis = 2_000L,
      pageNavigationMillis = 2_000L,
      pollIntervalMillis = 30L,
    ),
    retryPolicy = AutomationRetryPolicy(
      maxRetries = 2,
      initialDelayMillis = 20L,
      backoffMultiplier = 1.5,
      maxDelayMillis = 100L,
    ),
  )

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

    override suspend fun saveSessionWithActions(
      session: RecordingSessionEntity,
      actions: List<RecordedActionEntity>,
    ) {
      sessions.value = sessions.value.filterNot { it.id == session.id } + session
      this.actions.value = this.actions.value + (session.id to actions)
    }

    override suspend fun replaceActions(
      recordingId: String,
      actions: List<RecordedActionEntity>,
      updatedAtMillis: Long,
    ) {
      this.actions.value = this.actions.value + (recordingId to actions)
      sessions.value = sessions.value.map {
        if (it.id == recordingId) it.copy(actionCount = actions.size, updatedAtMillis = updatedAtMillis) else it
      }
    }

    override suspend fun updateSessionMetadata(
      recordingId: String,
      name: String,
      description: String,
      updatedAtMillis: Long,
    ) {
      sessions.value = sessions.value.map {
        if (it.id == recordingId) it.copy(name = name, description = description, updatedAtMillis = updatedAtMillis) else it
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

  private class FakeDomInspector(
    private val probeHandler: suspend (List<ElementSelector>) -> AppResult<List<SelectorProbeEntry>>,
  ) : DomInspector {
    override val inspectedTree: Flow<List<InspectedElement>> = MutableStateFlow(emptyList())
    override val sessionState: StateFlow<InspectorSessionState> = MutableStateFlow(InspectorSessionState())
    override val formDirtyState: StateFlow<FormDirtyState> = MutableStateFlow(FormDirtyState())
    var clearHighlightCalls = 0
    override suspend fun inspectCurrentPage(filter: DomInspectionFilter): AppResult<List<InspectedElement>> = AppResult.Success(emptyList())
    override suspend fun inspectPage(
      mode: InspectionMode,
      filter: DomInspectionFilter,
      limits: InspectionLimits,
      forceRefresh: Boolean,
    ): AppResult<DomInspectionResult> = error("unused")

    override suspend fun inspectSingleElement(
      query: SingleElementQuery,
      limits: InspectionLimits,
    ): AppResult<InspectedElement> = error("unused")

    override suspend fun inspectElementAtNormalizedPoint(
      normalizedX: Float,
      normalizedY: Float,
      limits: InspectionLimits,
    ): AppResult<ElementSelectionResolution> = error("unused")

    override suspend fun inspectRelativeElement(
      nodeId: String,
      direction: RelativeNodeDirection,
      childIndex: Int,
      limits: InspectionLimits,
    ): AppResult<ElementSelectionResolution> = error("unused")

    override suspend fun probeSelectors(
      selectors: List<ElementSelector>,
      frameId: String?,
      framePath: List<String>,
      timeoutMillis: Long,
    ): AppResult<List<SelectorProbeEntry>> = probeHandler(selectors)

    override suspend fun highlightElement(selector: ElementSelector): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun highlightInspectedElement(element: InspectedElement): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun clearHighlights() {
      clearHighlightCalls++
    }
  }

  private class FakeAutomationPort(
    override val profileId: String = "p1",
    override val tabId: String = "t1",
    override val webViewInstanceId: String = "wv_100",
    override var currentUrl: String = "https://shop.example.com/checkout",
    override var navigationGeneration: Long = 1L,
    override var isDestroyed: Boolean = false,
    override var isJavaScriptEnabled: Boolean = true,
    override var isLoading: Boolean = false,
    override var supportsNativeTap: Boolean = true,
    var scriptHandler: (String) -> String? = { "{}" },
  ) : AutomationWebViewPort {
    val nativeTaps = mutableListOf<Pair<Float, Float>>()

    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      onResult(scriptHandler(script))
    }

    override fun dispatchNativeTap(normalizedX: Float, normalizedY: Float, onResult: (Boolean) -> Unit) {
      nativeTaps.add(normalizedX to normalizedY)
      onResult(true)
    }
  }

  private fun draftOf(
    id: String = "rec_1",
    name: String,
    actions: List<RecordedActionRecord>,
  ): RecordingDraft = RecordingDraft(
    id = id,
    name = name,
    description = "",
    profileId = "p1",
    sourceTabId = "t1",
    startUrl = "https://shop.example.com/checkout",
    startTimestampMillis = 1700000000L,
    endTimestampMillis = 1700001000L,
    status = RecordingSessionStatus.COMPLETED,
    actionCount = actions.size,
    createdAtMillis = 1700000000L,
    updatedAtMillis = 1700001000L,
    actions = actions,
  )

  private fun okInspectJson(
    tagName: String = "button",
    category: String = "BUTTON",
    accessibleName: String = "Continue",
    matchCount: Int = 1,
    visible: Boolean = true,
    enabled: Boolean = true,
    obscured: Boolean = false,
    sensitive: Boolean = false,
    challenge: String = "",
    candidatesJson: String = "[]",
  ): String = """
    {
      "frameAvailable": true,
      "syntaxValid": true,
      "matchCount": $matchCount,
      "challenge": "$challenge",
      "resolved": {
        "index": 0,
        "tagName": "$tagName",
        "category": "$category",
        "accessibleName": "$accessibleName",
        "visible": $visible,
        "enabled": $enabled,
        "obscured": $obscured,
        "sensitive": $sensitive,
        "normX": 0.5,
        "normY": 0.5,
        "bounds": {"x": 100, "y": 200, "width": 120, "height": 44}
      },
      "candidates": $candidatesJson
    }
  """.trimIndent()

  private fun actionRecord(
    id: String,
    seq: Int,
    type: RecordedActionType,
    selector: String,
    description: String,
    payload: RecordedActionPayload = RecordedActionPayload(pageUrl = "https://shop.example.com/checkout"),
    alternatives: List<SerializedSelector> = emptyList(),
    tagName: String = "button",
    category: String = "BUTTON",
    nameAttr: String? = null,
    selectorType: SelectorType = SelectorType.ID,
  ): RecordedActionRecord = RecordedActionRecord(
    id = id,
    recordingId = "rec_1",
    sequenceNumber = seq,
    actionType = type,
    description = description,
    payload = payload,
    target = RecordedTargetMetadata(
      tagName = tagName,
      elementCategory = category,
      accessibleName = description,
      nameAttribute = nameAttr,
      primarySelector = SerializedSelector(selectorType.name, selector, 0.95f),
      alternativeSelectors = alternatives,
    ),
    timestampMillis = 1700000000L + seq * 100L,
  )

  private suspend fun awaitTerminal(coordinator: AutomationExecutionCoordinator): AutomationExecutionState {
    return withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
  }

  private suspend fun buildCoordinator(
    draft: RecordingDraft,
    port: FakeAutomationPort,
    probeHandler: suspend (List<ElementSelector>) -> AppResult<List<SelectorProbeEntry>>,
    scriptResponder: (String) -> String = { script ->
      when {
        script.contains("resolveDocForFrame") && script.contains("candidates:") -> okInspectJson()
        else -> """{"ok":true,"message":"Action verified."}"""
      }
    },
    execRepo: InMemoryExecutionRepo = InMemoryExecutionRepo(),
    switchGuard: ProfileSwitchGuard = DefaultProfileSwitchGuard(),
    beforeScript: ((String) -> Unit)? = null,
  ): Triple<AutomationExecutionCoordinator, InMemoryExecutionRepo, ProfileSwitchGuard> {
    val recordingRepo = RecordedActionRepository(InMemoryRecordingPersistence())
    assertTrue(recordingRepo.saveRecordingDraft(draft) is AppResult.Success)
    val domInspector = FakeDomInspector(probeHandler)
    val safetyGuard = AutomationSafetyGuard(FakeProfileManager())
    port.scriptHandler = { script ->
      beforeScript?.invoke(script)
      scriptResponder(script)
    }
    val bridge = JavaScriptInspectionBridge(testDispatchers)
    val executor = AutomationActionExecutor(
      domInspector = domInspector,
      elementReidentifier = ElementReidentifier(domInspector),
      jsBridge = bridge,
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
    )
    coordinator.attachPortProvider(object : AutomationPortProvider {
      override fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort? =
        if (port.profileId == profileId && port.tabId == tabId) port else null
    })
    coordinator.onActiveTargetChanged(port.profileId, port.tabId, port.currentUrl)
    return Triple(coordinator, execRepo, switchGuard)
  }

  @Test
  fun `executes multi-action recording sequentially across all supported action types and persists results`() = runBlocking {
    var waitPollCount = 0
    val draft = draftOf(
      name = "Full Supported Flow",
      actions = listOf(
        actionRecord("a1", 1, RecordedActionType.CLICK, "#start-btn", "Click Start"),
        actionRecord(
          "a2", 2, RecordedActionType.TEXT_CHANGE, "#email", "Enter Email",
          payload = RecordedActionPayload(pageUrl = "https://shop.example.com/checkout", inputText = "alex@example.com"),
          tagName = "input", category = "TEXT_INPUT",
        ),
        actionRecord(
          "a3", 3, RecordedActionType.SELECT_OPTION, "#country", "Choose Canada",
          payload = RecordedActionPayload(pageUrl = "https://shop.example.com/checkout", selectedOptionValue = "CA", selectedOptionLabel = "Canada"),
          tagName = "select", category = "SELECT_DROPDOWN",
        ),
        actionRecord(
          "a4", 4, RecordedActionType.CHECKBOX_CHANGE, "#agree", "Check Terms",
          payload = RecordedActionPayload(pageUrl = "https://shop.example.com/checkout", checkedState = true),
          tagName = "input", category = "CHECKBOX",
        ),
        actionRecord(
          "a5", 5, RecordedActionType.RADIO_CHANGE, "#ship-fast", "Select Express",
          tagName = "input", category = "RADIO_BUTTON", nameAttr = "shipping",
        ),
        actionRecord(
          "a6", 6, RecordedActionType.SCROLL, "#summary", "Scroll Summary",
          payload = RecordedActionPayload(pageUrl = "https://shop.example.com/checkout", scrollDeltaY = 400f),
        ),
        actionRecord(
          "a7", 7, RecordedActionType.WAIT_FOR_ELEMENT, "#ready-badge", "Wait For Ready Badge",
          payload = RecordedActionPayload(pageUrl = "https://shop.example.com/checkout", waitTimeoutMillis = 1_500L),
        ),
      ),
    )

    val port = FakeAutomationPort()
    var guardBlockedMidRun = false
    val switchGuard = DefaultProfileSwitchGuard()

    val (coordinator, execRepo, _) = buildCoordinator(
      draft = draft,
      port = port,
      switchGuard = switchGuard,
      probeHandler = { selectors ->
        val first = selectors.first()
        if (first.value == "#ready-badge") {
          waitPollCount++
          if (waitPollCount < 2) {
            return@buildCoordinator AppResult.Success(
              selectors.map { SelectorProbeEntry(selector = it, matchCount = 0, isSyntaxValid = true, frameAvailable = true) }
            )
          }
        }
        AppResult.Success(
          selectors.mapIndexed { idx, sel ->
            SelectorProbeEntry(selector = sel, matchCount = if (idx == 0) 1 else 0, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
      scriptResponder = { script ->
        if (switchGuard.isAutomationRunning()) {
          guardBlockedMidRun = true
        }
        when {
          script.contains("candidates:") -> okInspectJson()
          script.contains("desiredChecked") -> """{"ok":true,"alreadyMatched":true,"message":"Checkbox already matched desired state (true)."}"""
          else -> """{"ok":true,"message":"Verified action step."}"""
        }
      },
    )

    val startRes = coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig)
    assertTrue(startRes is AppResult.Success)
    val execId = (startRes as AppResult.Success).value

    val terminal = awaitTerminal(coordinator)
    assertEquals(AutomationExecutionStatus.COMPLETED, terminal.status)
    assertEquals(7, terminal.successfulActionCount)
    assertEquals(0, terminal.failedActionCount)
    assertEquals(1, port.nativeTaps.size)
    assertTrue("WAIT_FOR_ELEMENT should poll asynchronously until element appears", waitPollCount >= 2)
    assertTrue("ProfileSwitchGuard must track active automation during execution", guardBlockedMidRun)
    assertFalse("ProfileSwitchGuard must clear after completion", switchGuard.isAutomationRunning())

    val persisted = execRepo.getExecutionWithResults(execId)
    assertNotNull(persisted)
    assertEquals("COMPLETED", persisted!!.finalStatus)
    assertEquals(7, persisted.actionResults.size)
    val diags = execRepo.getDiagnostics(execId)
    assertTrue(diags.any { it.eventType == AutomationDiagnosticEventType.EXECUTION_STARTED })
    assertTrue(diags.any { it.eventType == AutomationDiagnosticEventType.WAITING_STARTED })
    assertTrue(diags.any { it.eventType == AutomationDiagnosticEventType.WAITING_COMPLETED })
    assertTrue(diags.any { it.eventType == AutomationDiagnosticEventType.EXECUTION_COMPLETED })
  }

  @Test
  fun `alternative selector fallback succeeds and records SELECTOR_FALLBACK_USED diagnostic`() = runBlocking {
    val alt = SerializedSelector(SelectorType.CSS.name, "button[data-testid='continue']", 0.85f)
    val draft = draftOf(
      name = "Fallback Flow",
      actions = listOf(actionRecord("a1", 1, RecordedActionType.CLICK, "#dynamic-old-id", "Click Continue", alternatives = listOf(alt))),
    )
    val port = FakeAutomationPort()
    val (coordinator, execRepo, _) = buildCoordinator(
      draft = draft,
      port = port,
      probeHandler = { selectors ->
        AppResult.Success(
          selectors.map { sel ->
            val count = if (sel.value == "button[data-testid='continue']") 1 else 0
            SelectorProbeEntry(selector = sel, matchCount = count, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
    )

    val execId = (coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig) as AppResult.Success).value
    val terminal = awaitTerminal(coordinator)
    assertEquals(AutomationExecutionStatus.COMPLETED, terminal.status)
    val res = execRepo.getExecutionWithResults(execId)!!.actionResults.single()
    assertEquals("button[data-testid='continue']", res.resolvedSelector)
    assertEquals(ElementReidentificationOutcome.ALTERNATIVE_MATCH.name, res.reidentificationOutcome)
    assertTrue(execRepo.getDiagnostics(execId).any { it.eventType == AutomationDiagnosticEventType.SELECTOR_FALLBACK_USED })
  }

  @Test
  fun `ambiguous MULTIPLE_MATCHES pauses for user candidate selection instead of blindly clicking first match`() = runBlocking {
    val draft = draftOf(
      name = "Ambiguous Click",
      actions = listOf(
        actionRecord("a1", 1, RecordedActionType.CLICK, ".item-btn", "Click Item", selectorType = SelectorType.CSS)
      ),
    )
    val port = FakeAutomationPort(supportsNativeTap = false)
    val candidatesJson = """
      [
        {"index":0,"tagName":"button","category":"BUTTON","accessibleName":"Item A","textPreview":"Item A","visible":true,"enabled":true},
        {"index":1,"tagName":"button","category":"BUTTON","accessibleName":"Item B","textPreview":"Item B","visible":true,"enabled":true}
      ]
    """.trimIndent()
    var clickedCandidateIndex: Int? = null

    val (coordinator, execRepo, _) = buildCoordinator(
      draft = draft,
      port = port,
      probeHandler = { selectors ->
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 2, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
      scriptResponder = { script ->
        when {
          script.contains("candidates:") -> {
            val resolvedIndex = if (script.contains("var targetIdx = 1;")) 1 else 0
            okInspectJson(matchCount = 2, candidatesJson = candidatesJson)
              .replace("\"index\": 0,", "\"index\": $resolvedIndex,")
          }
          script.contains("q.matches[1]") -> {
            clickedCandidateIndex = 1
            """{"ok":true,"message":"Clicked candidate #2."}"""
          }
          else -> """{"ok":true,"message":"Clicked candidate."}"""
        }
      },
    )

    val execId = (coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig) as AppResult.Success).value

    val waitingState = withTimeout(3_000L) {
      coordinator.executionState.first { it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION }
    }
    assertTrue(waitingState.pendingConfirmation is UserConfirmationPrompt.AmbiguousTargetSelection)
    val prompt = waitingState.pendingConfirmation as UserConfirmationPrompt.AmbiguousTargetSelection
    assertEquals(2, prompt.candidates.size)

    assertTrue(coordinator.selectAmbiguousCandidate(1) is AppResult.Success)
    val terminal = awaitTerminal(coordinator)
    assertEquals(AutomationExecutionStatus.COMPLETED, terminal.status)
    assertEquals(1, clickedCandidateIndex)
    assertTrue(execRepo.getDiagnostics(execId).any { it.eventType == AutomationDiagnosticEventType.USER_CONFIRMATION_APPROVED })
  }

  @Test
  fun `consequential FORM_SUBMIT requires explicit user confirmation and declining stops safely`() = runBlocking {
    val draft = draftOf(
      name = "Submit Order",
      actions = listOf(
        actionRecord(
          "a1", 1, RecordedActionType.FORM_SUBMIT, "#order-form", "Submit Checkout Form",
          payload = RecordedActionPayload(pageUrl = "https://shop.example.com/cart", formAction = "https://shop.example.com/pay"),
          tagName = "form", category = "FORM",
        )
      ),
    )
    val port = FakeAutomationPort()
    val (coordinator, execRepo, _) = buildCoordinator(
      draft = draft,
      port = port,
      probeHandler = { selectors ->
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 1, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
      scriptResponder = { script ->
        when {
          script.contains("candidates:") -> okInspectJson(tagName = "form", category = "FORM", accessibleName = "Checkout Form")
          script.contains("hasSensitiveFields") -> """{"ok":true,"method":"POST","actionUrl":"https://shop.example.com/pay","hasSensitiveFields":true}"""
          else -> """{"ok":true,"message":"Submitted form."}"""
        }
      },
    )

    val execId = (coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig) as AppResult.Success).value
    val waiting = withTimeout(3_000L) {
      coordinator.executionState.first { it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION }
    }
    assertTrue(waiting.pendingConfirmation is UserConfirmationPrompt.ConsequentialActionConfirmation)

    assertTrue(coordinator.declinePendingConfirmation("User cancelled payment submission.") is AppResult.Success)
    val terminal = awaitTerminal(coordinator)
    assertEquals(AutomationExecutionStatus.FAILED, terminal.status)
    assertEquals(AutomationFailureCategory.USER_DECLINED_CONFIRMATION, terminal.lastFailure?.category)
    assertTrue(execRepo.getDiagnostics(execId).any { it.eventType == AutomationDiagnosticEventType.USER_CONFIRMATION_DECLINED })
  }

  @Test
  fun `missing element exhausts retries fails explicitly and never silently advances to step 2`() = runBlocking {
    var attempts = 0
    val draft = draftOf(
      name = "Missing Target Flow",
      actions = listOf(
        actionRecord("a1", 1, RecordedActionType.CLICK, "#missing-btn", "Click Missing"),
        actionRecord("a2", 2, RecordedActionType.CLICK, "#step-2-btn", "Click Step 2"),
      ),
    )
    val port = FakeAutomationPort()
    val (coordinator, execRepo, _) = buildCoordinator(
      draft = draft,
      port = port,
      probeHandler = { selectors ->
        if (selectors.any { it.value == "#missing-btn" }) attempts++
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 0, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
    )

    val execId = (coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig) as AppResult.Success).value
    val terminal = awaitTerminal(coordinator)

    assertEquals(AutomationExecutionStatus.FAILED, terminal.status)
    assertEquals(3, attempts)
    assertEquals(0, terminal.successfulActionCount)
    assertEquals(1, terminal.failedActionCount)
    assertEquals(1, terminal.cancelledActionCount)
    val persisted = execRepo.getExecutionWithResults(execId)!!
    assertEquals(ActionExecutionStatus.FAILED, persisted.actionResults[0].status)
    assertEquals(2, persisted.actionResults[0].retryCount)
    assertEquals(ActionExecutionStatus.CANCELLED, persisted.actionResults[1].status)
    assertEquals(2, execRepo.getDiagnostics(execId).count { it.eventType == AutomationDiagnosticEventType.RETRY_STARTED })
  }

  @Test
  fun `pause and resume operate cleanly at safe step boundaries and reject concurrent runs`() = runBlocking {
    val draft = draftOf(
      name = "Pause Resume Flow",
      actions = listOf(
        actionRecord("a1", 1, RecordedActionType.CLICK, "#step-1", "Step 1"),
        actionRecord("a2", 2, RecordedActionType.CLICK, "#step-2", "Step 2"),
      ),
    )
    val port = FakeAutomationPort()
    lateinit var coordRef: AutomationExecutionCoordinator
    var pausedRequestedDuringStep1 = false

    val (coordinator, execRepo, _) = buildCoordinator(
      draft = draft,
      port = port,
      probeHandler = { selectors ->
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 1, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
      beforeScript = { script ->
        if (!pausedRequestedDuringStep1 && script.contains("#step-1")) {
          pausedRequestedDuringStep1 = true
          runBlocking { coordRef.pause() }
        }
      },
    )
    coordRef = coordinator

    val execId = (coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig) as AppResult.Success).value

    val pausedState = withTimeout(3_000L) {
      coordinator.executionState.first { it.status == AutomationExecutionStatus.PAUSED }
    }
    assertEquals(1, pausedState.successfulActionCount)
    assertEquals(1, pausedState.currentActionIndex)

    val concurrentStart = coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig)
    assertTrue(concurrentStart is AppResult.Failure)

    assertTrue(coordinator.resume() is AppResult.Success)
    val terminal = awaitTerminal(coordinator)
    assertEquals(AutomationExecutionStatus.COMPLETED, terminal.status)
    assertEquals(2, terminal.successfulActionCount)
    val diags = execRepo.getDiagnostics(execId)
    assertTrue(diags.any { it.eventType == AutomationDiagnosticEventType.EXECUTION_PAUSED })
    assertTrue(diags.any { it.eventType == AutomationDiagnosticEventType.EXECUTION_RESUMED })
  }

  @Test
  fun `cancellation during waiting stops promptly clears locks and persists CANCELLED snapshot`() = runBlocking {
    val draft = draftOf(
      name = "Cancel While Waiting",
      actions = listOf(
        actionRecord(
          "a1", 1, RecordedActionType.WAIT_FOR_ELEMENT, "#never-appears", "Wait Forever",
          payload = RecordedActionPayload(pageUrl = "https://shop.example.com/checkout", waitTimeoutMillis = 10_000L),
        )
      ),
    )
    val port = FakeAutomationPort()
    val (coordinator, execRepo, switchGuard) = buildCoordinator(
      draft = draft,
      port = port,
      probeHandler = { selectors ->
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 0, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
    )

    val execId = (coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig) as AppResult.Success).value
    withTimeout(3_000L) {
      coordinator.executionState.first { it.status == AutomationExecutionStatus.WAITING }
    }

    assertTrue(coordinator.cancel("User tapped cancel.") is AppResult.Success)
    val terminal = awaitTerminal(coordinator)
    assertEquals(AutomationExecutionStatus.CANCELLED, terminal.status)
    assertFalse(switchGuard.evaluateSwitchPrecheck(false).blockedByAutomation)
    assertEquals("CANCELLED", execRepo.getExecutionWithResults(execId)?.finalStatus)
  }

  @Test
  fun `lifecycle hazards WebView destruction unexpected Start Page navigation and CAPTCHA stop execution safely`() = runBlocking {
    val waitDraft = draftOf(
      name = "Wait Flow",
      actions = listOf(
        actionRecord(
          "a1", 1, RecordedActionType.WAIT_FOR_ELEMENT, "#pending", "Wait",
          payload = RecordedActionPayload(pageUrl = "https://shop.example.com/checkout", waitTimeoutMillis = 10_000L),
        )
      ),
    )
    val port1 = FakeAutomationPort()
    val (coord1, _, guard1) = buildCoordinator(
      draft = waitDraft,
      port = port1,
      probeHandler = { selectors ->
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 0, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
    )
    assertTrue(coord1.startRecordingExecution("rec_1", "p1", "t1", fastConfig) is AppResult.Success)
    withTimeout(3_000L) { coord1.executionState.first { it.status == AutomationExecutionStatus.WAITING } }
    port1.isDestroyed = true
    coord1.onTabDestroyed("p1", "t1")
    val destroyedState = awaitTerminal(coord1)
    assertEquals(AutomationExecutionStatus.FAILED, destroyedState.status)
    assertEquals(AutomationFailureCategory.WEBVIEW_DESTROYED, destroyedState.lastFailure?.category)
    assertFalse(guard1.evaluateSwitchPrecheck(false).blockedByAutomation)

    val port2 = FakeAutomationPort()
    val (coord2, _, _) = buildCoordinator(
      draft = waitDraft,
      port = port2,
      probeHandler = { selectors ->
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 0, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
    )
    assertTrue(coord2.startRecordingExecution("rec_1", "p1", "t1", fastConfig) is AppResult.Success)
    withTimeout(3_000L) { coord2.executionState.first { it.status == AutomationExecutionStatus.WAITING } }
    coord2.onPageStarted("p1", "t1", UrlNormalizer.INTERNAL_HOME_URL)
    val navFailed = awaitTerminal(coord2)
    assertEquals(AutomationExecutionStatus.FAILED, navFailed.status)
    assertEquals(AutomationFailureCategory.NAVIGATION_UNEXPECTED, navFailed.lastFailure?.category)

    val clickDraft = draftOf(
      name = "Challenge Flow",
      actions = listOf(actionRecord("a1", 1, RecordedActionType.CLICK, "#verify-btn", "Click Verify")),
    )
    val port3 = FakeAutomationPort()
    val (coord3, _, _) = buildCoordinator(
      draft = clickDraft,
      port = port3,
      probeHandler = { selectors ->
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 1, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
      scriptResponder = {
        okInspectJson(challenge = "CAPTCHA or human verification challenge detected on page")
      },
    )
    assertTrue(coord3.startRecordingExecution("rec_1", "p1", "t1", fastConfig) is AppResult.Success)
    val challengeFailed = awaitTerminal(coord3)
    assertEquals(AutomationExecutionStatus.FAILED, challengeFailed.status)
    assertEquals(AutomationFailureCategory.SECURITY_RESTRICTION, challengeFailed.lastFailure?.category)
  }

  @Test
  fun `JSON null challenge and nullable metadata fields from WebView do not falsely abort execution`() = runBlocking {
    val clickDraft = draftOf(
      name = "Real WebView Null JSON Flow",
      actions = listOf(actionRecord("a1", 1, RecordedActionType.CLICK, "#search-btn", "Click Search")),
    )
    val port = FakeAutomationPort()
    val (coordinator, _, _) = buildCoordinator(
      draft = clickDraft,
      port = port,
      probeHandler = { selectors ->
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 1, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
      scriptResponder = { script ->
        when {
          script.contains("candidates:") -> """
            {
              "frameAvailable": true,
              "syntaxValid": true,
              "matchCount": 1,
              "challenge": null,
              "resolved": {
                "index": 0,
                "tagName": "button",
                "category": "BUTTON",
                "accessibleName": "Search",
                "elementId": null,
                "nameAttr": null,
                "buttonValue": null,
                "destinationUrl": null,
                "sensitiveCategory": null,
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
          else -> """{"ok": true, "message": "Click verified."}"""
        }
      },
    )
    assertTrue(coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig) is AppResult.Success)
    val terminal = awaitTerminal(coordinator)
    assertEquals(AutomationExecutionStatus.COMPLETED, terminal.status)
    assertEquals(1, terminal.successfulActionCount)
    assertEquals(0, terminal.failedActionCount)
  }

  @Test
  fun `synthetic click triggering page navigation during evaluateJavascript succeeds instead of failing with StaleNavigation`() = runBlocking {
    val clickDraft = draftOf(
      name = "Navigate On Click Flow",
      actions = listOf(actionRecord("a1", 1, RecordedActionType.CLICK, "#search-link", "Click Search Result")),
    )
    val port = FakeAutomationPort(supportsNativeTap = false)
    val (coordinator, _, _) = buildCoordinator(
      draft = clickDraft,
      port = port,
      probeHandler = { selectors ->
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 1, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
      scriptResponder = { script ->
        when {
          script.contains("candidates:") -> okInspectJson()
          else -> {
            // Simulate Chromium firing onPageStarted right as el.click() triggers navigation
            port.navigationGeneration += 1L
            port.currentUrl = "https://www.google.com/search?q=makanan"
            """{"ok": true, "message": "Synthetic DOM click succeeded."}"""
          }
        }
      },
    )
    assertTrue(coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig) is AppResult.Success)
    val terminal = awaitTerminal(coordinator)
    assertEquals(AutomationExecutionStatus.COMPLETED, terminal.status)
    assertEquals(1, terminal.successfulActionCount)
    assertEquals(0, terminal.failedActionCount)
  }

  @Test
  fun `read-only target inspection recovers cleanly from transient navigation settlement`() = runBlocking {
    val clickDraft = draftOf(
      name = "Settle After Navigation Flow",
      actions = listOf(actionRecord("a1", 1, RecordedActionType.CLICK, "#next-btn", "Click Next")),
    )
    val port = FakeAutomationPort(supportsNativeTap = false)
    var inspectAttempts = 0
    val (coordinator, _, _) = buildCoordinator(
      draft = clickDraft,
      port = port,
      probeHandler = { selectors ->
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 1, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
      scriptResponder = { script ->
        when {
          script.contains("candidates:") -> {
            inspectAttempts++
            if (inspectAttempts == 1) {
              // Simulate previous step's redirect landing mid-inspection
              port.navigationGeneration += 1L
              port.currentUrl = "https://www.google.com/search?q=makanan"
            }
            okInspectJson()
          }
          else -> """{"ok": true, "message": "Click verified."}"""
        }
      },
    )
    assertTrue(coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig) is AppResult.Success)
    val terminal = awaitTerminal(coordinator)
    assertEquals(AutomationExecutionStatus.COMPLETED, terminal.status)
    assertEquals(2, inspectAttempts)
    assertEquals(1, terminal.successfulActionCount)
  }

  @Test
  fun `smart dynamic recognition resolves element and completes click when recorded dynamic selector breaks`() = runBlocking {
    val dynamicClickAction = RecordedActionRecord(
      id = "a_dyn_1",
      recordingId = "rec_1",
      sequenceNumber = 1,
      actionType = RecordedActionType.CLICK,
      description = "Click Continue",
      payload = RecordedActionPayload(pageUrl = "https://app.example.com/step1"),
      target = RecordedTargetMetadata(
        tagName = "button",
        elementCategory = "BUTTON",
        accessibleName = "Continue to Shipping",
        sanitizedText = "Continue to Shipping",
        elementId = "radix-:r1a:",
        stableAttributes = mapOf(
          "aria-label" to "Continue to Shipping",
          "uab_landmark" to "main",
          "uab_vp_x" to "0.50",
          "uab_vp_y" to "0.70",
        ),
        primarySelector = SerializedSelector(SelectorType.ID.name, "#radix-\\:r1a\\:", 0.44f),
      ),
      timestampMillis = 1_000L,
    )
    val draft = draftOf(name = "Dynamic SPA Flow", actions = listOf(dynamicClickAction))
    val port = FakeAutomationPort(supportsNativeTap = false)
    var clickedSmartSelector = false

    val (coordinator, _, _) = buildCoordinator(
      draft = draft,
      port = port,
      probeHandler = { selectors ->
        // Stored selector no longer matches because the SPA regenerated the dynamic ID
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 0, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
      scriptResponder = { script ->
        when {
          script.contains("smartCandidates") -> """
            {
              "smartRecognition": true,
              "frameAvailable": true,
              "challenge": null,
              "smartCandidates": [
                {
                  "smartIndex": 0,
                  "smartSelector": "[data-uab-smart-idx=\"0\"]",
                  "tagName": "button",
                  "category": "BUTTON",
                  "accessibleName": "Back",
                  "visibleText": "Back",
                  "ariaLabel": "Back",
                  "landmark": "main",
                  "visible": true,
                  "enabled": true,
                  "obscured": false,
                  "sensitive": false,
                  "normX": 0.2,
                  "normY": 0.7,
                  "bounds": {"x": 20, "y": 500, "width": 90, "height": 44}
                },
                {
                  "smartIndex": 1,
                  "smartSelector": "[data-uab-smart-idx=\"1\"]",
                  "tagName": "button",
                  "category": "BUTTON",
                  "accessibleName": "Continue to Shipping",
                  "visibleText": "Continue to Shipping",
                  "ariaLabel": "Continue to Shipping",
                  "elementId": "radix-:r8z:",
                  "landmark": "main",
                  "visible": true,
                  "enabled": true,
                  "obscured": false,
                  "sensitive": false,
                  "normX": 0.5,
                  "normY": 0.7,
                  "bounds": {"x": 140, "y": 500, "width": 160, "height": 44}
                }
              ]
            }
          """.trimIndent()
          script.contains("data-uab-smart-idx") -> {
            clickedSmartSelector = true
            """{"ok": true, "verified": true, "message": "Click verified on smart target."}"""
          }
          else -> """{"ok": false, "errorCategory": "ELEMENT_NOT_FOUND", "message": "Unexpected script"}"""
        }
      },
    )

    assertTrue(coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig) is AppResult.Success)
    val terminal = awaitTerminal(coordinator)
    assertEquals(AutomationExecutionStatus.COMPLETED, terminal.status)
    assertEquals(1, terminal.successfulActionCount)
    assertTrue("Expected click script to target data-uab-smart-idx marker", clickedSmartSelector)
  }

  @Test
  fun `smart dynamic recognition still enforces sensitive field protection on matched live input`() = runBlocking {
    val dynamicInputAction = RecordedActionRecord(
      id = "a_dyn_sens",
      recordingId = "rec_1",
      sequenceNumber = 1,
      actionType = RecordedActionType.TEXT_CHANGE,
      description = "Type into dynamic field",
      payload = RecordedActionPayload(pageUrl = "https://app.example.com/auth", inputText = "hello"),
      target = RecordedTargetMetadata(
        tagName = "input",
        elementCategory = "TEXT_INPUT",
        accessibleName = "Account Field",
        stableAttributes = mapOf("placeholder" to "Account Field"),
        primarySelector = SerializedSelector(SelectorType.ID.name, "#dyn-9991", 0.44f),
      ),
      timestampMillis = 1_000L,
    )
    val draft = draftOf(name = "Sensitive Smart Flow", actions = listOf(dynamicInputAction))
    val port = FakeAutomationPort(supportsNativeTap = false)

    val (coordinator, _, _) = buildCoordinator(
      draft = draft,
      port = port,
      probeHandler = { selectors ->
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 0, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
      scriptResponder = { script ->
        if (script.contains("smartCandidates")) {
          """
            {
              "smartRecognition": true,
              "frameAvailable": true,
              "challenge": null,
              "smartCandidates": [
                {
                  "smartIndex": 0,
                  "smartSelector": "[data-uab-smart-idx=\"0\"]",
                  "tagName": "input",
                  "category": "TEXT_INPUT",
                  "accessibleName": "Account Field",
                  "placeholder": "Account Field",
                  "inputType": "password",
                  "visible": true,
                  "enabled": true,
                  "obscured": false,
                  "sensitive": true,
                  "sensitiveCategory": "PASSWORD",
                  "normX": 0.5,
                  "normY": 0.4,
                  "bounds": {"x": 40, "y": 200, "width": 240, "height": 44}
                }
              ]
            }
          """.trimIndent()
        } else {
          """{"ok": true}"""
        }
      },
    )

    assertTrue(coordinator.startRecordingExecution("rec_1", "p1", "t1", fastConfig) is AppResult.Success)
    val terminal = awaitTerminal(coordinator)
    assertEquals(AutomationExecutionStatus.FAILED, terminal.status)
    assertEquals(AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED, terminal.lastFailure?.category)
  }

  @Test
  fun `click action waits automatically when button is temporarily disabled before becoming enabled`() = runBlocking {
    val openButtonAction = actionRecord(
      id = "a_open_wait",
      seq = 1,
      type = RecordedActionType.CLICK,
      selector = """//button[normalize-space(.)="Open"]""",
      description = "Open tool",
      selectorType = SelectorType.XPATH,
    )
    val draft = draftOf(name = "Flow Tool Open", actions = listOf(openButtonAction))
    val port = FakeAutomationPort(supportsNativeTap = false)
    var inspectCalls = 0
    var clickScriptExecuted = false

    val (coordinator, _, _) = buildCoordinator(
      draft = draft,
      port = port,
      probeHandler = { selectors ->
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 1, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
      scriptResponder = { script ->
        when {
          script.contains("resolveDocForFrame") && script.contains("candidates:") -> {
            inspectCalls++
            okInspectJson(
              accessibleName = "Open",
              visible = true,
              enabled = inspectCalls >= 4,
              obscured = false,
            )
          }
          else -> {
            clickScriptExecuted = true
            """{"ok": true, "message": "Click verified on enabled Open button."}"""
          }
        }
      },
    )

    val waitConfig = fastConfig.copy(
      timeoutPolicy = fastConfig.timeoutPolicy.copy(
        autoWaitForElementMillis = 2_000L,
        pollIntervalMillis = 30L,
      ),
      retryPolicy = AutomationRetryPolicy(maxRetries = 0),
    )

    assertTrue(coordinator.startRecordingExecution("rec_1", "p1", "t1", waitConfig) is AppResult.Success)
    val terminal = awaitTerminal(coordinator)
    assertEquals("Unexpected failure: ${terminal.lastFailure}", AutomationExecutionStatus.COMPLETED, terminal.status)
    assertEquals(1, terminal.successfulActionCount)
    assertTrue("Expected multiple inspect polls waiting for enable, got $inspectCalls", inspectCalls >= 4)
    assertTrue("Expected click script execution after button became enabled", clickScriptExecuted)
  }

  @Test
  fun `click action retries and fails cleanly when target remains permanently disabled`() = runBlocking {
    val disabledBtnAction = actionRecord(
      id = "a_perm_disabled",
      seq = 1,
      type = RecordedActionType.CLICK,
      selector = """//button[normalize-space(.)="Open"]""",
      description = "Open disabled tool",
      selectorType = SelectorType.XPATH,
    )
    val draft = draftOf(name = "Disabled Button Fail", actions = listOf(disabledBtnAction))
    val port = FakeAutomationPort(supportsNativeTap = false)

    val (coordinator, _, _) = buildCoordinator(
      draft = draft,
      port = port,
      probeHandler = { selectors ->
        AppResult.Success(
          selectors.map { sel ->
            SelectorProbeEntry(selector = sel, matchCount = 1, isSyntaxValid = true, frameAvailable = true)
          }
        )
      },
      scriptResponder = { script ->
        if (script.contains("resolveDocForFrame") && script.contains("candidates:")) {
          okInspectJson(accessibleName = "Open", visible = true, enabled = false, obscured = false)
        } else {
          """{"ok": true}"""
        }
      },
    )

    val configWithRetry = fastConfig.copy(
      timeoutPolicy = fastConfig.timeoutPolicy.copy(
        autoWaitForElementMillis = 120L,
        pollIntervalMillis = 30L,
      ),
      retryPolicy = AutomationRetryPolicy(
        maxRetries = 1,
        initialDelayMillis = 20L,
        backoffMultiplier = 1.5,
        maxDelayMillis = 50L,
      ),
    )

    assertTrue(coordinator.startRecordingExecution("rec_1", "p1", "t1", configWithRetry) is AppResult.Success)
    val terminal = awaitTerminal(coordinator)
    assertEquals(AutomationExecutionStatus.FAILED, terminal.status)
    assertEquals(AutomationFailureCategory.ELEMENT_NOT_INTERACTABLE, terminal.lastFailure?.category)
    assertEquals(1, terminal.failedActionCount)
    assertTrue(
      "Expected bounded retry on temporarily/slowly disabled click target",
      terminal.actionResults.first().retryCount >= 1,
    )
  }
}
