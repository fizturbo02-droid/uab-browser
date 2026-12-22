package com.uab.automation

import com.uab.conditions.ConditionDefinition
import com.uab.conditions.ConditionEngine
import com.uab.conditions.ConditionErrorPolicy
import com.uab.conditions.ConditionNode
import com.uab.conditions.ConditionOperand
import com.uab.conditions.ConditionOperandType
import com.uab.conditions.ConditionOperator
import com.uab.conditions.ConditionValueType
import com.uab.conditions.LogicalOperator
import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.extraction.DataExtractionEngine
import com.uab.extraction.ExtractionRepository
import com.uab.extraction.VariableDataType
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
import com.uab.inspector.SingleElementQuery
import com.uab.profiles.BrowserProfile
import com.uab.profiles.DefaultProfileSwitchGuard
import com.uab.profiles.ProfileAvatarIcon
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileManager
import com.uab.profiles.ProfileSessionStatus
import com.uab.recorder.ElementReidentifier
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRepository
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.SerializedSelector
import com.uab.storage.entities.ExtractionDefinitionEntity
import com.uab.storage.entities.ExtractionFieldEntity
import com.uab.storage.entities.ExtractionRecordEntity
import com.uab.storage.entities.ExtractionRunEntity
import com.uab.storage.entities.ExtractionVariableEntity
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.entities.WorkflowGraphConnectionEntity
import com.uab.storage.entities.WorkflowGraphDefinitionEntity
import com.uab.storage.entities.WorkflowGraphNodeEntity
import com.uab.storage.entities.WorkflowGraphRevisionEntity
import com.uab.storage.repository.ExtractionPersistenceRepository
import com.uab.storage.repository.RecordingPersistenceRepository
import com.uab.storage.repository.WorkflowGraphAggregate
import com.uab.storage.repository.WorkflowPersistenceRepository
import com.uab.workflow.WorkflowConnection
import com.uab.workflow.WorkflowConnectionType
import com.uab.workflow.WorkflowDiagnosticEventType
import com.uab.workflow.WorkflowDiagnostics
import com.uab.workflow.WorkflowGraph
import com.uab.workflow.WorkflowNode
import com.uab.workflow.WorkflowNodeConfig
import com.uab.workflow.WorkflowNodePosition
import com.uab.workflow.WorkflowNodeType
import com.uab.workflow.WorkflowPorts
import com.uab.workflow.WorkflowRepository
import com.uab.workflow.WorkflowVariableOperationType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone8WorkflowExecutionTest {

  private lateinit var recordingRepo: RecordedActionRepository
  private lateinit var extractionRepo: ExtractionRepository
  private lateinit var variableManager: VariableManager
  private lateinit var execRepo: InMemoryExecutionRepo
  private lateinit var workflowRepo: WorkflowRepository
  private lateinit var workflowDiagnostics: WorkflowDiagnostics
  private lateinit var coordinator: AutomationExecutionCoordinator
  private lateinit var adapter: WorkflowExecutionAdapter
  private lateinit var port: FakePort

  private val profileManager = FakeProfileManager()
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
      initialDelayMillis = 10L,
      backoffMultiplier = 1.5,
      maxDelayMillis = 40L,
    ),
  )

  @Before
  fun setUp() {
    val recPersistence = InMemoryRecordingPersistence()
    val extPersistence = InMemoryExtractionPersistence()
    val wfPersistence = InMemoryWorkflowPersistence()

    recordingRepo = RecordedActionRepository(recPersistence)
    extractionRepo = ExtractionRepository(extPersistence)
    variableManager = VariableManager(extPersistence)
    execRepo = InMemoryExecutionRepo()
    workflowDiagnostics = WorkflowDiagnostics()
    val refLookup = RepositoryWorkflowReferenceLookup(recordingRepo, extractionRepo)
    workflowRepo = WorkflowRepository(
      persistence = wfPersistence,
      diagnostics = workflowDiagnostics,
      referenceLookup = refLookup,
    )

    val domInspector = FakeDomInspector()
    val reidentifier = ElementReidentifier(domInspector)
    val jsBridge = JavaScriptInspectionBridge(testDispatchers)
    val safetyGuard = AutomationSafetyGuard(profileManager)
    val switchGuard = DefaultProfileSwitchGuard()
    val extractionEngine = DataExtractionEngine(jsBridge)
    val conditionEngine = ConditionEngine(variableManager = variableManager)
    val executor = AutomationActionExecutor(
      domInspector = domInspector,
      elementReidentifier = reidentifier,
      jsBridge = jsBridge,
      safetyGuard = safetyGuard,
      dataExtractionEngine = extractionEngine,
      extractionRepository = extractionRepo,
      variableManager = variableManager,
      conditionEngine = conditionEngine,
    )
    val dispatcher = AutomationActionDispatcher(executor, safetyGuard)
    coordinator = AutomationExecutionCoordinator(
      recordingRepository = recordingRepo,
      executionRepository = execRepo,
      safetyGuard = safetyGuard,
      dispatcher = dispatcher,
      domInspector = domInspector,
      switchGuard = switchGuard,
      dispatchers = testDispatchers,
      variableManager = variableManager,
    )
    port = FakePort()
    attachedPortProvider = object : AutomationPortProvider {
      override fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort? =
        if (profileId == port.profileId && tabId == port.tabId) port else null
    }
    coordinator.attachPortProvider(attachedPortProvider)
    coordinator.onActiveTargetChanged("p1", "tab1", "https://shop.example.com/product")

    adapter = WorkflowExecutionAdapter(
      workflowRepository = workflowRepo,
      executionCoordinator = coordinator,
      referenceLookup = refLookup,
      diagnostics = workflowDiagnostics,
    )
  }

  private lateinit var attachedPortProvider: AutomationPortProvider

  @After
  fun tearDown() {
    coordinator.detachPortProvider(attachedPortProvider)
  }

  @Test
  fun `compiled workflow with SET INCREMENT COPY variables and IF ELSE branches executes through single AutomationExecutionCoordinator`() = runBlocking {
    val created = (workflowRepo.createWorkflow("Deal Branch Flow", "Test M8 execution", "p1") as AppResult.Success).value
    val startNode = created.graph.nodes.first { it.nodeType == WorkflowNodeType.START }
    val endNode = created.graph.nodes.first { it.nodeType == WorkflowNodeType.END }

    val setBasePrice = WorkflowNode(
      id = "n_var_set",
      nodeType = WorkflowNodeType.VARIABLE,
      displayName = "Set Base Price",
      position = WorkflowNodePosition(120f, 120f),
      config = WorkflowNodeConfig.VariableConfig(
        operation = WorkflowVariableOperationType.SET,
        variableName = "base_price",
        dataType = VariableDataType.NUMBER,
        valueExpression = "40",
      ),
    )
    val incBasePrice = WorkflowNode(
      id = "n_var_inc",
      nodeType = WorkflowNodeType.VARIABLE,
      displayName = "Add Shipping",
      position = WorkflowNodePosition(120f, 180f),
      config = WorkflowNodeConfig.VariableConfig(
        operation = WorkflowVariableOperationType.INCREMENT,
        variableName = "base_price",
        dataType = VariableDataType.NUMBER,
        incrementBy = "5",
      ),
    )
    val copyTotalPrice = WorkflowNode(
      id = "n_var_copy",
      nodeType = WorkflowNodeType.VARIABLE,
      displayName = "Copy Total Price",
      position = WorkflowNodePosition(120f, 240f),
      config = WorkflowNodeConfig.VariableConfig(
        operation = WorkflowVariableOperationType.COPY,
        variableName = "final_price",
        dataType = VariableDataType.NUMBER,
        sourceVariablePath = "base_price",
      ),
    )
    val condNode = WorkflowNode(
      id = "n_cond",
      nodeType = WorkflowNodeType.CONDITION,
      displayName = "If final_price < 100",
      position = WorkflowNodePosition(120f, 300f),
      config = WorkflowNodeConfig.ConditionConfig(
        conditionDefinition = ConditionDefinition(
          root = ConditionNode.Group(
            id = "grp_1",
            operator = LogicalOperator.AND,
            children = listOf(
              ConditionNode.Comparison(
                id = "cmp_1",
                left = ConditionOperand(
                  operandType = ConditionOperandType.VARIABLE_REFERENCE,
                  variablePath = "final_price",
                  expectedValueType = ConditionValueType.NUMBER,
                ),
                operator = ConditionOperator.LESS_THAN,
                right = ConditionOperand(
                  operandType = ConditionOperandType.LITERAL_NUMBER,
                  literalValue = "100",
                  expectedValueType = ConditionValueType.NUMBER,
                ),
              )
            ),
          ),
          errorPolicy = ConditionErrorPolicy.FAIL_EXECUTION,
          summary = "final_price < 100",
        ),
        label = "If final_price < 100",
      ),
    )
    val trueClick = WorkflowNode(
      id = "n_true_click",
      nodeType = WorkflowNodeType.ACTION,
      displayName = "Click Deal Button",
      position = WorkflowNodePosition(40f, 380f),
      config = WorkflowNodeConfig.ActionConfig(
        actionType = RecordedActionType.CLICK,
        description = "Click Deal Button",
        payload = RecordedActionPayload(pageUrl = "https://shop.example.com/product"),
        target = RecordedTargetMetadata(
          tagName = "button",
          elementCategory = "BUTTON",
          accessibleName = "Claim Deal",
          primarySelector = SerializedSelector("CSS", "#claim-deal"),
        ),
      ),
    )
    val falseClick = WorkflowNode(
      id = "n_false_click",
      nodeType = WorkflowNodeType.ACTION,
      displayName = "Click Regular Button",
      position = WorkflowNodePosition(220f, 380f),
      config = WorkflowNodeConfig.ActionConfig(
        actionType = RecordedActionType.CLICK,
        description = "Click Regular Button",
        payload = RecordedActionPayload(pageUrl = "https://shop.example.com/product"),
        target = RecordedTargetMetadata(
          tagName = "button",
          elementCategory = "BUTTON",
          accessibleName = "Regular Price",
          primarySelector = SerializedSelector("CSS", "#regular-price"),
        ),
      ),
    )

    val fullDef = created.copy(
      graph = WorkflowGraph(
        nodes = listOf(startNode, setBasePrice, incBasePrice, copyTotalPrice, condNode, trueClick, falseClick, endNode),
        connections = listOf(
          WorkflowConnection("c1", startNode.id, WorkflowPorts.PORT_OUT, "n_var_set", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
          WorkflowConnection("c2", "n_var_set", WorkflowPorts.PORT_OUT, "n_var_inc", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
          WorkflowConnection("c3", "n_var_inc", WorkflowPorts.PORT_OUT, "n_var_copy", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
          WorkflowConnection("c4", "n_var_copy", WorkflowPorts.PORT_OUT, "n_cond", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
          WorkflowConnection("c5", "n_cond", WorkflowPorts.PORT_TRUE, "n_true_click", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_TRUE),
          WorkflowConnection("c6", "n_cond", WorkflowPorts.PORT_FALSE, "n_false_click", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_FALSE),
          WorkflowConnection("c7", "n_true_click", WorkflowPorts.PORT_OUT, endNode.id, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
          WorkflowConnection("c8", "n_false_click", WorkflowPorts.PORT_OUT, endNode.id, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
        ),
      )
    )
    val saved = (workflowRepo.saveWorkflowDraft(fullDef, snapshotSummary = "Built branching workflow") as AppResult.Success).value
    assertTrue(saved.lastCompiledFingerprint != null)

    val prepRes = adapter.prepareWorkflowExecution(
      workflowId = saved.id,
      expectedRevision = saved.revision,
      activeProfileId = "p1",
      activeTabId = "tab1",
      config = fastConfig,
    )
    assertTrue("Expected preparation success: $prepRes", prepRes is AppResult.Success)
    val prepared = (prepRes as AppResult.Success).value
    assertTrue("Expected ready to run: ${prepared.blockingMessage}", prepared.isReadyToRun)
    assertEquals(8, prepared.plan!!.compiledActions.size)

    val startRes = adapter.startPreparedWorkflow(
      preparation = prepared,
      activeProfileId = "p1",
      activeTabId = "tab1",
      config = fastConfig,
    )
    assertTrue("Expected start success: $startRes", startRes is AppResult.Success)
    val executionId = (startRes as AppResult.Success).value

    val finalState = withTimeout(5_000L) {
      coordinator.executionState.first { it.executionId == executionId && it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.COMPLETED, finalState.status)
    assertEquals(2, finalState.skippedActionCount)

    val persisted = execRepo.getExecutionWithResults(executionId)
    assertNotNull(persisted)
    val byDesc = persisted!!.actionResults.associateBy { it.actionDescription }
    assertEquals(ActionExecutionStatus.SUCCEEDED, byDesc["Click Deal Button"]?.status)
    assertEquals(ActionExecutionStatus.SKIPPED, byDesc["Click Regular Button"]?.status)

    // Verify execution-scoped variables were cleaned up upon terminal completion
    assertTrue(!variableManager.variableExists("base_price", executionId = executionId, profileId = "p1"))
    assertTrue(!variableManager.variableExists("final_price", executionId = executionId, profileId = "p1"))
  }

  @Test
  fun `execution adapter rejects outdated revision and logs WORKFLOW_EXECUTION_REJECTED_OUTDATED_REVISION`() = runBlocking {
    val created = (workflowRepo.createWorkflow("Revision Guard Workflow", "Test revision mismatch", "p1") as AppResult.Success).value
    val startNode = created.graph.nodes.first { it.nodeType == WorkflowNodeType.START }
    val endNode = created.graph.nodes.first { it.nodeType == WorkflowNodeType.END }
    val clickNode = WorkflowNode(
      id = "n_click_1",
      nodeType = WorkflowNodeType.ACTION,
      displayName = "Click Action",
      position = WorkflowNodePosition(120f, 180f),
      config = WorkflowNodeConfig.ActionConfig(
        actionType = RecordedActionType.CLICK,
        description = "Click Action",
        payload = RecordedActionPayload(pageUrl = "https://shop.example.com/product"),
        target = RecordedTargetMetadata(
          tagName = "button",
          elementCategory = "BUTTON",
          accessibleName = "Action",
          primarySelector = SerializedSelector("CSS", "#btn"),
        ),
      ),
    )
    val withStep = created.copy(
      graph = WorkflowGraph(
        nodes = listOf(startNode, clickNode, endNode),
        connections = listOf(
          WorkflowConnection("c1", startNode.id, WorkflowPorts.PORT_OUT, "n_click_1", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
          WorkflowConnection("c2", "n_click_1", WorkflowPorts.PORT_OUT, endNode.id, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
        ),
      )
    )
    val savedRev2 = (workflowRepo.saveWorkflowDraft(withStep, snapshotSummary = "Added click") as AppResult.Success).value
    assertEquals(2, savedRev2.revision)

    val prepRes = adapter.prepareWorkflowExecution(
      workflowId = savedRev2.id,
      expectedRevision = savedRev2.revision,
      activeProfileId = "p1",
      activeTabId = "tab1",
      config = fastConfig,
    )
    assertTrue(prepRes is AppResult.Success)
    val preparedAtRev2 = (prepRes as AppResult.Success).value

    // User modifies and saves workflow (bumping revision from 2 to 3) before starting prepared execution
    val bumped = (workflowRepo.renameWorkflow(savedRev2.id, "Revision Guard Workflow v3", "Updated") as AppResult.Success).value
    assertEquals(3, bumped.revision)

    val startRes = adapter.startPreparedWorkflow(
      preparation = preparedAtRev2,
      activeProfileId = "p1",
      activeTabId = "tab1",
      config = fastConfig,
    )
    assertTrue("Expected outdated revision rejection", startRes is AppResult.Failure)

    val events = workflowDiagnostics.events.value.filter { it.workflowId == savedRev2.id }
    assertTrue(events.any { it.eventType == WorkflowDiagnosticEventType.WORKFLOW_EXECUTION_REJECTED_OUTDATED_REVISION })
  }

  private class FakePort : AutomationWebViewPort {
    override val profileId: String = "p1"
    override val tabId: String = "tab1"
    override var currentUrl: String = "https://shop.example.com/product"
    override var navigationGeneration: Long = 1L
    override var isDestroyed: Boolean = false
    override val isJavaScriptEnabled: Boolean = true
    override val webViewInstanceId: String = "wv_m8"
    override val isLoading: Boolean = false
    override var supportsNativeTap: Boolean = false
    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      val response = when {
        script.contains("targetFingerprint: computeTargetFingerprint") ->
          """{"frameAvailable":true,"syntaxValid":true,"matchCount":1,"resolved":{"index":0,"tagName":"button","inputType":"button","category":"BUTTON","accessibleName":"Claim Deal","visibleText":"Claim Deal","pageUrl":"https://shop.example.com/product","targetFingerprint":"main|button|act","visible":true,"enabled":true,"obscured":false,"sensitive":false,"bounds":{"x":10,"y":20,"width":140,"height":48},"normX":0.5,"normY":0.5},"candidates":[]}"""
        else ->
          """{"ok":true,"verified":true,"mechanism":"SYNTHETIC_DOM_EVENT","eventIsTrusted":false,"message":"Clicked"}"""
      }
      onResult(response)
    }
    override fun dispatchNativeTap(normalizedX: Float, normalizedY: Float, onResult: (Boolean) -> Unit) = onResult(true)
  }

  private class FakeDomInspector : DomInspector {
    override val inspectedTree: Flow<List<InspectedElement>> = MutableStateFlow(emptyList())
    override val sessionState: StateFlow<InspectorSessionState> = MutableStateFlow(InspectorSessionState())
    override val formDirtyState: StateFlow<FormDirtyState> = MutableStateFlow(FormDirtyState())
    override suspend fun inspectCurrentPage(filter: DomInspectionFilter): AppResult<List<InspectedElement>> = AppResult.Success(emptyList())
    override suspend fun inspectPage(mode: InspectionMode, filter: DomInspectionFilter, limits: InspectionLimits, forceRefresh: Boolean): AppResult<DomInspectionResult> = error("unused")
    override suspend fun inspectSingleElement(query: SingleElementQuery, limits: InspectionLimits): AppResult<InspectedElement> = error("unused")
    override suspend fun inspectElementAtNormalizedPoint(normalizedX: Float, normalizedY: Float, limits: InspectionLimits): AppResult<ElementSelectionResolution> = error("unused")
    override suspend fun inspectRelativeElement(nodeId: String, direction: RelativeNodeDirection, childIndex: Int, limits: InspectionLimits): AppResult<ElementSelectionResolution> = error("unused")
    override suspend fun probeSelectors(selectors: List<ElementSelector>, frameId: String?, framePath: List<String>, timeoutMillis: Long): AppResult<List<SelectorProbeEntry>> =
      AppResult.Success(selectors.map { SelectorProbeEntry(selector = it, matchCount = 1, isSyntaxValid = true, frameAvailable = true) })
    override suspend fun highlightElement(selector: ElementSelector): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun highlightInspectedElement(element: InspectedElement): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun clearHighlights() = Unit
  }

  private class FakeProfileManager : ProfileManager {
    private val defaultProfile = BrowserProfile(id = "p1", profileName = "Default", profileKey = "Default", avatarIcon = ProfileAvatarIcon.GLOBE, isDefault = true, isActive = true)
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
      sessions[result.executionId]?.let { existing ->
        sessions[result.executionId] = existing.copy(actionResults = list.toList())
      }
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

  private class InMemoryExtractionPersistence : ExtractionPersistenceRepository {
    private val defs = MutableStateFlow<List<ExtractionDefinitionEntity>>(emptyList())
    private val fields = MutableStateFlow<Map<String, List<ExtractionFieldEntity>>>(emptyMap())
    private val runs = MutableStateFlow<List<ExtractionRunEntity>>(emptyList())
    private val records = MutableStateFlow<Map<String, List<ExtractionRecordEntity>>>(emptyMap())
    private val vars = MutableStateFlow<List<ExtractionVariableEntity>>(emptyList())
    override fun observeAllDefinitions(): Flow<List<ExtractionDefinitionEntity>> = defs
    override fun observeDefinitionsForProfile(profileId: String): Flow<List<ExtractionDefinitionEntity>> = defs
    override suspend fun getDefinition(definitionId: String): ExtractionDefinitionEntity? = defs.value.firstOrNull { it.id == definitionId }
    override fun observeFields(definitionId: String): Flow<List<ExtractionFieldEntity>> = fields.map { it[definitionId].orEmpty() }
    override suspend fun getFields(definitionId: String): List<ExtractionFieldEntity> = fields.value[definitionId].orEmpty()
    override suspend fun saveDefinitionWithFields(definition: ExtractionDefinitionEntity, fields: List<ExtractionFieldEntity>) {
      defs.value = defs.value.filterNot { it.id == definition.id } + definition
      this.fields.value = this.fields.value + (definition.id to fields)
    }
    override suspend fun deleteDefinition(definitionId: String) = Unit
    override fun observeAllRuns(limit: Int): Flow<List<ExtractionRunEntity>> = runs
    override fun observeRunsForDefinition(definitionId: String, limit: Int): Flow<List<ExtractionRunEntity>> = runs
    override fun observeRunsForExecution(executionId: String): Flow<List<ExtractionRunEntity>> = runs
    override fun observeRunsForProfile(profileId: String, limit: Int): Flow<List<ExtractionRunEntity>> = runs
    override suspend fun getRun(runId: String): ExtractionRunEntity? = runs.value.firstOrNull { it.id == runId }
    override suspend fun getRecordsForRun(runId: String): List<ExtractionRecordEntity> = records.value[runId].orEmpty()
    override fun observeRecordsForRun(runId: String): Flow<List<ExtractionRecordEntity>> = records.map { it[runId].orEmpty() }
    override suspend fun saveRunWithRecords(run: ExtractionRunEntity, records: List<ExtractionRecordEntity>) {
      runs.value = runs.value.filterNot { it.id == run.id } + run
      this.records.value = this.records.value + (run.id to records)
    }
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

  private class InMemoryWorkflowPersistence : WorkflowPersistenceRepository {
    private val defs = MutableStateFlow<List<WorkflowGraphDefinitionEntity>>(emptyList())
    private val nodes = linkedMapOf<String, List<WorkflowGraphNodeEntity>>()
    private val conns = linkedMapOf<String, List<WorkflowGraphConnectionEntity>>()
    private val revs = linkedMapOf<String, MutableList<WorkflowGraphRevisionEntity>>()

    override fun observeAllWorkflows(): Flow<List<WorkflowGraphDefinitionEntity>> = defs
    override fun observeWorkflowsForProfile(profileId: String): Flow<List<WorkflowGraphDefinitionEntity>> =
      defs.map { list -> list.filter { it.profileId == profileId } }
    override fun observeWorkflow(workflowId: String): Flow<WorkflowGraphDefinitionEntity?> =
      defs.map { list -> list.firstOrNull { it.id == workflowId } }
    override suspend fun getAllWorkflows(): List<WorkflowGraphDefinitionEntity> = defs.value
    override suspend fun getWorkflowsForProfile(profileId: String): List<WorkflowGraphDefinitionEntity> =
      defs.value.filter { it.profileId == profileId }
    override suspend fun getWorkflowAggregate(workflowId: String): WorkflowGraphAggregate? {
      val def = defs.value.firstOrNull { it.id == workflowId } ?: return null
      return WorkflowGraphAggregate(
        definition = def,
        nodes = nodes[workflowId].orEmpty(),
        connections = conns[workflowId].orEmpty(),
      )
    }
    override suspend fun getRevisions(workflowId: String, limit: Int): List<WorkflowGraphRevisionEntity> =
      revs[workflowId].orEmpty().sortedByDescending { it.revisionNumber }.take(limit)

    override suspend fun saveWorkflowGraph(
      definition: WorkflowGraphDefinitionEntity,
      nodes: List<WorkflowGraphNodeEntity>,
      connections: List<WorkflowGraphConnectionEntity>,
      revisionEntry: WorkflowGraphRevisionEntity?,
    ) {
      defs.value = defs.value.filterNot { it.id == definition.id } + definition
      this.nodes[definition.id] = nodes
      this.conns[definition.id] = connections
      if (revisionEntry != null) {
        revs.getOrPut(definition.id) { mutableListOf() }.add(revisionEntry)
      }
    }

    override suspend fun updateCompilationState(
      workflowId: String,
      revision: Int,
      compiledFingerprint: String,
      updatedAtMillis: Long,
    ) {
      defs.value = defs.value.map {
        if (it.id == workflowId) {
          it.copy(
            lastCompiledFingerprint = compiledFingerprint,
            lastCompiledRevision = revision,
            updatedAtMillis = updatedAtMillis,
          )
        } else {
          it
        }
      }
    }

    override suspend fun deleteWorkflow(workflowId: String) {
      defs.value = defs.value.filterNot { it.id == workflowId }
      nodes.remove(workflowId)
      conns.remove(workflowId)
      revs.remove(workflowId)
    }

    override suspend fun deleteWorkflowsForProfile(profileId: String) {
      val ids = defs.value.filter { it.profileId == profileId }.map { it.id }
      ids.forEach { deleteWorkflow(it) }
    }
  }
}
