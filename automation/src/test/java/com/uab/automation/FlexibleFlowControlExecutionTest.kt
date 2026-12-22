package com.uab.automation

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.extraction.VariableManager
import com.uab.extraction.VariableScope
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
import com.uab.storage.entities.ExtractionDefinitionEntity
import com.uab.storage.entities.ExtractionFieldEntity
import com.uab.storage.entities.ExtractionRecordEntity
import com.uab.storage.entities.ExtractionRunEntity
import com.uab.storage.entities.ExtractionVariableEntity
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.repository.ExtractionPersistenceRepository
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FlexibleFlowControlExecutionTest {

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
      dynamicRenderRetries = 1,
      dynamicRenderRetryDelayMillis = 20L,
    ),
  )

  @Test
  fun `LOOP_START and LOOP_END repeat body N times and interpolate loop index variable into NAVIGATE_URL`() = runBlocking {
    val loadedUrls = mutableListOf<String>()
    lateinit var coordinator: AutomationExecutionCoordinator
    val port = FakePort(
      currentUrl = "https://example.com/home",
      onLoadUrl = { url ->
        loadedUrls += url
        this.currentUrl = url
        this.navigationGeneration += 1L
        coordinator.onPageFinished("p1", "t1", url)
        true
      },
    )

    val draft = buildDraft(
      id = "rec_loop",
      name = "Paginated Loop",
      startUrl = "https://example.com/home",
      actions = listOf(
        step(1, "rec_loop", RecordedActionType.LOOP_START, RecordedActionPayload(loopBlockId = "lp_1", loopCount = 3, loopIndexVariable = "page_num")),
        step(2, "rec_loop", RecordedActionType.NAVIGATE_URL, RecordedActionPayload(navigateUrl = "https://example.com/items?page={{page_num}}")),
        step(3, "rec_loop", RecordedActionType.WAIT_DELAY, RecordedActionPayload(delayMillis = 100L)),
        step(4, "rec_loop", RecordedActionType.COMMENT, RecordedActionPayload(commentText = "Processed page")),
        step(5, "rec_loop", RecordedActionType.LOOP_END, RecordedActionPayload(loopBlockId = "lp_1")),
      ),
    )

    coordinator = buildCoordinator(drafts = listOf(draft), port = port)
    coordinator.onActiveTargetChanged("p1", "t1", port.currentUrl)

    val startRes = coordinator.startRecordingExecution("rec_loop", "p1", "t1", fastConfig)
    assertTrue("Expected start Success, got $startRes", startRes is AppResult.Success)

    val finalState = withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals("Failure: ${finalState.lastFailure}", AutomationExecutionStatus.COMPLETED, finalState.status)
    assertEquals(
      listOf(
        "https://example.com/items?page=1",
        "https://example.com/items?page=2",
        "https://example.com/items?page=3",
      ),
      loadedUrls,
    )
  }

  @Test
  fun `LABEL and GOTO_LABEL skip forward over intermediate actions cleanly`() = runBlocking {
    val loadedUrls = mutableListOf<String>()
    lateinit var coordinator: AutomationExecutionCoordinator
    val port = FakePort(
      currentUrl = "https://example.com/home",
      onLoadUrl = { url ->
        loadedUrls += url
        this.currentUrl = url
        this.navigationGeneration += 1L
        coordinator.onPageFinished("p1", "t1", url)
        true
      },
    )

    val draft = buildDraft(
      id = "rec_jump",
      name = "Forward Jump",
      startUrl = "https://example.com/home",
      actions = listOf(
        step(1, "rec_jump", RecordedActionType.GOTO_LABEL, RecordedActionPayload(targetLabelName = "finish")),
        step(2, "rec_jump", RecordedActionType.NAVIGATE_URL, RecordedActionPayload(navigateUrl = "https://example.com/should-be-skipped")),
        step(3, "rec_jump", RecordedActionType.LABEL, RecordedActionPayload(labelName = "finish")),
        step(4, "rec_jump", RecordedActionType.NAVIGATE_URL, RecordedActionPayload(navigateUrl = "https://example.com/arrived")),
      ),
    )

    coordinator = buildCoordinator(drafts = listOf(draft), port = port)
    coordinator.onActiveTargetChanged("p1", "t1", port.currentUrl)

    assertTrue(coordinator.startRecordingExecution("rec_jump", "p1", "t1", fastConfig) is AppResult.Success)
    val finalState = withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals("Failure: ${finalState.lastFailure}", AutomationExecutionStatus.COMPLETED, finalState.status)
    assertEquals(listOf("https://example.com/arrived"), loadedUrls)
  }

  @Test
  fun `infinite GOTO_LABEL cycle stops safely at step transition budget limit`() = runBlocking {
    val port = FakePort(currentUrl = "https://example.com/home")
    val draft = buildDraft(
      id = "rec_inf",
      name = "Infinite Jump Guard",
      startUrl = "https://example.com/home",
      actions = listOf(
        step(1, "rec_inf", RecordedActionType.LABEL, RecordedActionPayload(labelName = "top")),
        step(2, "rec_inf", RecordedActionType.COMMENT, RecordedActionPayload(commentText = "Tick")),
        step(3, "rec_inf", RecordedActionType.GOTO_LABEL, RecordedActionPayload(targetLabelName = "top")),
      ),
    )

    val coordinator = buildCoordinator(drafts = listOf(draft), port = port)
    coordinator.onActiveTargetChanged("p1", "t1", port.currentUrl)

    assertTrue(coordinator.startRecordingExecution("rec_inf", "p1", "t1", fastConfig) is AppResult.Success)
    val finalState = withTimeout(8_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.FAILED, finalState.status)
    assertTrue(
      "Expected step transition limit message, got: ${finalState.lastFailure?.message}",
      finalState.lastFailure?.message?.contains("500 step transitions", ignoreCase = true) == true,
    )
  }

  @Test
  fun `DO_JOB executes child recording in same profile with repeat count`() = runBlocking {
    val loadedUrls = mutableListOf<String>()
    lateinit var coordinator: AutomationExecutionCoordinator
    val port = FakePort(
      currentUrl = "https://example.com/home",
      onLoadUrl = { url ->
        loadedUrls += url
        this.currentUrl = url
        this.navigationGeneration += 1L
        coordinator.onPageFinished("p1", "t1", url)
        true
      },
    )

    val childJob = buildDraft(
      id = "rec_child",
      name = "Child Helper",
      startUrl = "https://example.com/home",
      actions = listOf(
        step(1, "rec_child", RecordedActionType.NAVIGATE_URL, RecordedActionPayload(navigateUrl = "https://example.com/sub-step")),
      ),
    )
    val parentJob = buildDraft(
      id = "rec_parent",
      name = "Parent Orchestrator",
      startUrl = "https://example.com/home",
      actions = listOf(
        step(1, "rec_parent", RecordedActionType.DO_JOB, RecordedActionPayload(jobRecordingId = "rec_child", jobName = "Child Helper", jobRepeatCount = 2)),
        step(2, "rec_parent", RecordedActionType.NAVIGATE_URL, RecordedActionPayload(navigateUrl = "https://example.com/done")),
      ),
    )

    coordinator = buildCoordinator(drafts = listOf(childJob, parentJob), port = port)
    coordinator.onActiveTargetChanged("p1", "t1", port.currentUrl)

    assertTrue(coordinator.startRecordingExecution("rec_parent", "p1", "t1", fastConfig) is AppResult.Success)
    val finalState = withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals("Failure: ${finalState.lastFailure}", AutomationExecutionStatus.COMPLETED, finalState.status)
    // Iteration 1 starts on child's startUrl (/home) -> navigates to /sub-step.
    // Iteration 2 auto-navigates back to child's startUrl (/home) -> navigates to /sub-step.
    // Parent resumes -> navigates to /done.
    assertEquals(
      listOf(
        "https://example.com/sub-step",
        "https://example.com/home",
        "https://example.com/sub-step",
        "https://example.com/done",
      ),
      loadedUrls,
    )
  }

  @Test
  fun `DO_JOB blocks cyclic A-to-B-to-A calls and cross-profile sub-jobs`() = runBlocking {
    val port = FakePort(currentUrl = "https://example.com/home")

    val jobA = buildDraft(
      id = "rec_a",
      name = "Job A",
      startUrl = "https://example.com/home",
      actions = listOf(
        step(1, "rec_a", RecordedActionType.DO_JOB, RecordedActionPayload(jobRecordingId = "rec_b", jobName = "Job B", jobRepeatCount = 1)),
      ),
    )
    val jobB = buildDraft(
      id = "rec_b",
      name = "Job B",
      startUrl = "https://example.com/home",
      actions = listOf(
        step(1, "rec_b", RecordedActionType.DO_JOB, RecordedActionPayload(jobRecordingId = "rec_a", jobName = "Job A", jobRepeatCount = 1)),
      ),
    )
    val foreignJob = buildDraft(
      id = "rec_other_profile",
      name = "Foreign Job",
      profileId = "p2",
      startUrl = "https://example.com/home",
      actions = listOf(
        step(1, "rec_other_profile", RecordedActionType.COMMENT, RecordedActionPayload(commentText = "Private")),
      ),
    )
    val crossCaller = buildDraft(
      id = "rec_cross",
      name = "Cross Caller",
      profileId = "p1",
      startUrl = "https://example.com/home",
      actions = listOf(
        step(1, "rec_cross", RecordedActionType.DO_JOB, RecordedActionPayload(jobRecordingId = "rec_other_profile", jobName = "Foreign Job", jobRepeatCount = 1)),
      ),
    )

    val coordinator = buildCoordinator(drafts = listOf(jobA, jobB, foreignJob, crossCaller), port = port)
    coordinator.onActiveTargetChanged("p1", "t1", port.currentUrl)

    // 1. Cyclic A -> B -> A must fail cleanly
    assertTrue(coordinator.startRecordingExecution("rec_a", "p1", "t1", fastConfig) is AppResult.Success)
    val cycleState = withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.FAILED, cycleState.status)
    assertTrue(
      "Expected cyclic error, got: ${cycleState.lastFailure?.message}",
      cycleState.lastFailure?.message?.contains("Cyclic", ignoreCase = true) == true,
    )

    // 2. Cross-profile DO_JOB must fail cleanly
    assertTrue(coordinator.startRecordingExecution("rec_cross", "p1", "t1", fastConfig) is AppResult.Success)
    val crossState = withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.FAILED, crossState.status)
    assertTrue(
      "Expected profile isolation error, got: ${crossState.lastFailure?.message}",
      crossState.lastFailure?.message?.contains("another profile", ignoreCase = true) == true,
    )
  }

  private suspend fun buildCoordinator(
    drafts: List<RecordingDraft>,
    port: FakePort,
  ): AutomationExecutionCoordinator {
    val recordingRepo = RecordedActionRepository(InMemoryRecordingPersistence())
    drafts.forEach { draft ->
      val res = recordingRepo.saveRecordingDraft(draft)
      assertTrue("Failed to save draft ${draft.id}: $res", res is AppResult.Success)
    }
    val execRepo = InMemoryExecutionRepo()
    val variableManager = VariableManager(InMemoryExtractionPersistence())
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
      switchGuard = DefaultProfileSwitchGuard(),
      dispatchers = testDispatchers,
      variableManager = variableManager,
    )
    coordinator.attachPortProvider(object : AutomationPortProvider {
      override fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort = port
    })
    return coordinator
  }

  private fun buildDraft(
    id: String,
    name: String,
    startUrl: String,
    actions: List<RecordedActionRecord>,
    profileId: String = "p1",
  ): RecordingDraft = RecordingDraft(
    id = id,
    name = name,
    description = "",
    profileId = profileId,
    sourceTabId = "t1",
    startUrl = startUrl,
    startTimestampMillis = 1700000000L,
    endTimestampMillis = 1700001000L,
    status = RecordingSessionStatus.COMPLETED,
    actionCount = actions.size,
    createdAtMillis = 1700000000L,
    updatedAtMillis = 1700001000L,
    actions = actions,
  )

  private fun step(
    seq: Int,
    recordingId: String,
    type: RecordedActionType,
    payload: RecordedActionPayload,
  ): RecordedActionRecord = RecordedActionRecord(
    id = "${recordingId}_act_$seq",
    recordingId = recordingId,
    sequenceNumber = seq,
    actionType = type,
    description = type.name,
    payload = payload,
    target = if (type == RecordedActionType.CLICK) {
      RecordedTargetMetadata(
        tagName = "button",
        primarySelector = SerializedSelector(SelectorType.ID.name, "#btn", 0.95f),
      )
    } else {
      RecordedTargetMetadata()
    },
    timestampMillis = 1700000000L + seq,
  )

  private class FakePort(
    override val profileId: String = "p1",
    override val tabId: String = "t1",
    override val webViewInstanceId: String = "wv_flex_1",
    override var currentUrl: String = "https://example.com/home",
    override var navigationGeneration: Long = 1L,
    override var isDestroyed: Boolean = false,
    override var isJavaScriptEnabled: Boolean = true,
    override var isLoading: Boolean = false,
    override val supportsNativeTap: Boolean = true,
    override val supportsNavigation: Boolean = true,
    var onLoadUrl: (FakePort.(String) -> Boolean)? = null,
  ) : AutomationWebViewPort {
    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      onResult("""{"ok": true, "message": "OK"}""")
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
    override suspend fun updateSessionMetadata(recordingId: String, name: String, description: String, updatedAtMillis: Long) = Unit
    override suspend fun updateSessionStartUrl(recordingId: String, startUrl: String, updatedAtMillis: Long) = Unit
    override suspend fun deleteSession(recordingId: String) = Unit
    override suspend fun deleteSessionsForProfile(profileId: String) = Unit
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
    override suspend fun deleteExecution(executionId: String) = Unit
  }

  private class InMemoryExtractionPersistence : ExtractionPersistenceRepository {
    private val defs = MutableStateFlow<List<ExtractionDefinitionEntity>>(emptyList())
    private val fields = MutableStateFlow<Map<String, List<ExtractionFieldEntity>>>(emptyMap())
    private val runs = MutableStateFlow<List<ExtractionRunEntity>>(emptyList())
    private val records = MutableStateFlow<Map<String, List<ExtractionRecordEntity>>>(emptyMap())
    private val vars = MutableStateFlow<List<ExtractionVariableEntity>>(emptyList())
    override fun observeAllDefinitions(): Flow<List<ExtractionDefinitionEntity>> = defs
    override fun observeDefinitionsForProfile(profileId: String): Flow<List<ExtractionDefinitionEntity>> = defs
    override suspend fun getDefinition(definitionId: String): ExtractionDefinitionEntity? = null
    override fun observeFields(definitionId: String): Flow<List<ExtractionFieldEntity>> = fields.map { it[definitionId].orEmpty() }
    override suspend fun getFields(definitionId: String): List<ExtractionFieldEntity> = emptyList()
    override suspend fun saveDefinitionWithFields(definition: ExtractionDefinitionEntity, fields: List<ExtractionFieldEntity>) = Unit
    override suspend fun deleteDefinition(definitionId: String) = Unit
    override fun observeAllRuns(limit: Int): Flow<List<ExtractionRunEntity>> = runs
    override fun observeRunsForDefinition(definitionId: String, limit: Int): Flow<List<ExtractionRunEntity>> = runs
    override fun observeRunsForExecution(executionId: String): Flow<List<ExtractionRunEntity>> = runs
    override fun observeRunsForProfile(profileId: String, limit: Int): Flow<List<ExtractionRunEntity>> = runs
    override suspend fun getRun(runId: String): ExtractionRunEntity? = null
    override suspend fun getRecordsForRun(runId: String): List<ExtractionRecordEntity> = emptyList()
    override fun observeRecordsForRun(runId: String): Flow<List<ExtractionRecordEntity>> = records.map { it[runId].orEmpty() }
    override suspend fun saveRunWithRecords(run: ExtractionRunEntity, records: List<ExtractionRecordEntity>) = Unit
    override suspend fun deleteRun(runId: String) = Unit
    override fun observeAllUserDefinedVariables(): Flow<List<ExtractionVariableEntity>> = vars
    override fun observeUserDefinedVariables(profileId: String?): Flow<List<ExtractionVariableEntity>> = vars
    override fun observeExecutionVariables(executionId: String): Flow<List<ExtractionVariableEntity>> = vars.map { it.filter { v -> v.executionId == executionId } }
    override suspend fun getExecutionVariables(executionId: String): List<ExtractionVariableEntity> = vars.value.filter { it.executionId == executionId }
    override suspend fun getUserDefinedVariables(profileId: String?): List<ExtractionVariableEntity> =
      vars.value.filter { it.scope == VariableScope.USER_DEFINED.name && (profileId == null || it.profileId == null || it.profileId == profileId) }
    override suspend fun getUserDefinedVariableByName(name: String, profileId: String?): ExtractionVariableEntity? =
      vars.value.firstOrNull { it.scope == VariableScope.USER_DEFINED.name && it.name == name && it.profileId == profileId }
    override suspend fun getExecutionVariableByName(executionId: String, name: String): ExtractionVariableEntity? =
      vars.value.firstOrNull { it.executionId == executionId && it.name == name }
    override suspend fun upsertVariable(variable: ExtractionVariableEntity) {
      vars.value = vars.value.filterNot { it.id == variable.id } + variable
    }
    override suspend fun deleteVariable(variableId: String) {
      vars.value = vars.value.filterNot { it.id == variableId }
    }
    override suspend fun deleteVariablesForExecution(executionId: String) {
      vars.value = vars.value.filterNot { it.executionId == executionId }
    }
  }

  private class NoOpDomInspector : DomInspector {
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
}
