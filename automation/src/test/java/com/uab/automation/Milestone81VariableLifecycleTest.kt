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
import com.uab.core.UrlNormalizer
import com.uab.extraction.DataExtractionEngine
import com.uab.extraction.ExtractionRepository
import com.uab.extraction.VariableDataType
import com.uab.extraction.VariableManager
import com.uab.extraction.VariableResult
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Milestone 8.1 Section 5 & Section 6 — Variable Lifecycle, Execution-Scoped Cleanup, and Stale Plan Protection Tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone81VariableLifecycleTest {

  private lateinit var extPersistence: InMemoryExtractionPersistence
  private lateinit var recordingRepo: RecordedActionRepository
  private lateinit var extractionRepo: ExtractionRepository
  private lateinit var variableManager: VariableManager
  private lateinit var execRepo: InMemoryExecutionRepo
  private lateinit var workflowRepo: WorkflowRepository
  private lateinit var workflowDiagnostics: WorkflowDiagnostics
  private lateinit var coordinator: AutomationExecutionCoordinator
  private lateinit var adapter: WorkflowExecutionAdapter
  private lateinit var port: ControllablePort
  private lateinit var attachedPortProvider: AutomationPortProvider

  private val profileManager = FakeProfileManager()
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
      pollIntervalMillis = 25L,
    ),
    retryPolicy = AutomationRetryPolicy(
      maxRetries = 0,
      initialDelayMillis = 10L,
      backoffMultiplier = 1.5,
      maxDelayMillis = 40L,
    ),
  )

  @Before
  fun setUp() {
    val recPersistence = InMemoryRecordingPersistence()
    extPersistence = InMemoryExtractionPersistence()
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
    port = ControllablePort()
    attachedPortProvider = object : AutomationPortProvider {
      override fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort? =
        if (profileId == port.profileId && tabId == port.tabId) port else null
    }
    coordinator.attachPortProvider(attachedPortProvider)
    coordinator.onActiveTargetChanged("p1", "tab1", "https://shop.example.com/p")

    adapter = WorkflowExecutionAdapter(
      workflowRepository = workflowRepo,
      executionCoordinator = coordinator,
      referenceLookup = refLookup,
      diagnostics = workflowDiagnostics,
    )
  }

  @After
  fun tearDown() {
    coordinator.detachPortProvider(attachedPortProvider)
  }

  @Test
  fun `execution-scoped variables clean up on completion failure cancellation WebView destroy and navigation while preserving USER_DEFINED and extraction runs`() = runBlocking {
    // Seed a persistent USER_DEFINED variable and an extractionRun history record
    variableManager.createVariable(
      name = "user_threshold",
      valueJson = "100",
      dataType = VariableDataType.NUMBER,
      scope = VariableScope.USER_DEFINED,
      profileId = "p1",
    )

    // 1. Normal completion cleans up EXECUTION & EXTRACTION_RESULT variables while preserving USER_DEFINED & ExtractionRun history
    val wfComplete = createWorkflowWithVars("wf_complete", clickSelector = "#ok-btn")
    val start1 = adapter.prepareAndStartWorkflow(
      workflowId = wfComplete.id,
      activeProfileId = "p1",
      activeTabId = "tab1",
      config = fastConfig,
    )
    assertTrue("Expected start1 success: $start1", start1 is AppResult.Success)
    val execId1 = (start1 as AppResult.Success).value
    // Seed an ExtractionRunEntity associated with execId1 to verify run history is preserved when execution variables are cleared
    extPersistence.saveRunWithRecords(
      run = ExtractionRunEntity(
        id = "run_for_$execId1",
        executionId = execId1,
        definitionId = "def_1",
        definitionName = "Sample Extraction",
        profileId = "p1",
        tabId = "tab1",
        sourcePageUrl = "https://shop.example.com/p",
        status = "COMPLETED",
        recordCount = 1,
        createdAtMillis = 1000L,
      ),
      records = emptyList(),
    )

    val final1 = waitForTerminal(execId1)
    assertEquals(AutomationExecutionStatus.COMPLETED, final1.status)
    assertEquals(0, extPersistence.getExecutionVariables(execId1).size)
    // Extraction run history is preserved
    val savedRuns = extPersistence.observeAllRuns(20).first()
    assertTrue("Persisted extraction run history must remain intact after variable cleanup", savedRuns.any { it.executionId == execId1 })
    // Idempotent cleanup: calling clearExecutionVariables again succeeds without side effects
    variableManager.clearExecutionVariables(execId1)
    variableManager.clearExecutionVariables(execId1)
    assertEquals("100", (variableManager.readVariable("user_threshold", null, "p1") as VariableResult.Success).value.valueJson)

    // 2. Execution failure (e.g., failing variable step) cleans up execution variables created earlier in the run
    coordinator.resetIdleIfTerminal()
    val wfFail = createFailingVariableWorkflow("wf_fail")
    val start2 = adapter.prepareAndStartWorkflow(
      workflowId = wfFail.id,
      activeProfileId = "p1",
      activeTabId = "tab1",
      config = fastConfig,
    )
    assertTrue(start2 is AppResult.Success)
    val execId2 = (start2 as AppResult.Success).value
    val final2 = waitForTerminal(execId2)
    assertEquals(AutomationExecutionStatus.FAILED, final2.status)
    assertEquals(0, extPersistence.getExecutionVariables(execId2).size)

    // 3. Pause and Resume preserves execution-scoped variables while paused, and cleans them up only after terminal completion
    coordinator.resetIdleIfTerminal()
    val wfPause = createPauseableWorkflow("wf_pause")
    port.delayEvaluationMs = 250L
    val start3 = adapter.prepareAndStartWorkflow(
      workflowId = wfPause.id,
      activeProfileId = "p1",
      activeTabId = "tab1",
      config = fastConfig,
    )
    assertTrue(start3 is AppResult.Success)
    val execId3 = (start3 as AppResult.Success).value
    withTimeout(3_000L) {
      coordinator.executionState.first {
        it.executionId == execId3 &&
          (it.status == AutomationExecutionStatus.RUNNING || it.status == AutomationExecutionStatus.WAITING)
      }
    }

    val pauseRes = coordinator.pause()
    assertTrue("Expected pause() to succeed: $pauseRes", pauseRes is AppResult.Success)
    withTimeout(3_000L) {
      coordinator.executionState.first { it.executionId == execId3 && it.status == AutomationExecutionStatus.PAUSED }
    }
    // While paused, execution-scoped variable created in step 1 MUST still be alive!
    assertTrue(
      "Execution-scoped variable must remain alive while execution is PAUSED",
      variableManager.variableExists("active_run_var", executionId = execId3, profileId = "p1"),
    )
    port.delayEvaluationMs = 0L
    val resumeRes = coordinator.resume()
    assertTrue("Expected resume() to succeed: $resumeRes", resumeRes is AppResult.Success)
    val final3 = waitForTerminal(execId3)
    assertEquals(AutomationExecutionStatus.COMPLETED, final3.status)
    assertEquals(0, extPersistence.getExecutionVariables(execId3).size)

    // 4. User cancellation cleans up execution variables
    coordinator.resetIdleIfTerminal()
    port.delayEvaluationMs = 350L
    val start4 = adapter.prepareAndStartWorkflow(
      workflowId = wfPause.id,
      activeProfileId = "p1",
      activeTabId = "tab1",
      config = fastConfig,
    )
    assertTrue(start4 is AppResult.Success)
    val execId4 = (start4 as AppResult.Success).value
    withTimeout(3_000L) {
      coordinator.executionState.first {
        it.executionId == execId4 &&
          (it.status == AutomationExecutionStatus.RUNNING || it.status == AutomationExecutionStatus.WAITING)
      }
    }
    coordinator.cancel("User cancelled during Milestone 8.1 lifecycle test")
    val final4 = waitForTerminal(execId4)
    assertEquals(AutomationExecutionStatus.CANCELLED, final4.status)
    assertEquals(0, extPersistence.getExecutionVariables(execId4).size)

    // 5. WebView / tab destruction during active execution fails safely and cleans up execution variables
    coordinator.resetIdleIfTerminal()
    port.delayEvaluationMs = 350L
    val start5 = adapter.prepareAndStartWorkflow(
      workflowId = wfPause.id,
      activeProfileId = "p1",
      activeTabId = "tab1",
      config = fastConfig,
    )
    assertTrue(start5 is AppResult.Success)
    val execId5 = (start5 as AppResult.Success).value
    withTimeout(3_000L) {
      coordinator.executionState.first {
        it.executionId == execId5 &&
          (it.status == AutomationExecutionStatus.RUNNING || it.status == AutomationExecutionStatus.WAITING)
      }
    }
    coordinator.onTabDestroyed("p1", "tab1")
    val final5 = waitForTerminal(execId5)
    assertEquals(AutomationExecutionStatus.FAILED, final5.status)
    assertEquals(0, extPersistence.getExecutionVariables(execId5).size)

    // 6. Unexpected top-level navigation to Start Page during active execution fails safely and cleans up execution variables
    coordinator.resetIdleIfTerminal()
    coordinator.onActiveTargetChanged("p1", "tab1", "https://shop.example.com/p")
    port.delayEvaluationMs = 350L
    val start6 = adapter.prepareAndStartWorkflow(
      workflowId = wfPause.id,
      activeProfileId = "p1",
      activeTabId = "tab1",
      config = fastConfig,
    )
    assertTrue(start6 is AppResult.Success)
    val execId6 = (start6 as AppResult.Success).value
    withTimeout(3_000L) {
      coordinator.executionState.first {
        it.executionId == execId6 &&
          (it.status == AutomationExecutionStatus.RUNNING || it.status == AutomationExecutionStatus.WAITING)
      }
    }
    coordinator.onPageStarted("p1", "tab1", UrlNormalizer.INTERNAL_HOME_URL)
    val final6 = waitForTerminal(execId6)
    assertEquals(AutomationExecutionStatus.FAILED, final6.status)
    assertEquals(0, extPersistence.getExecutionVariables(execId6).size)
    port.delayEvaluationMs = 0L
  }

  @Test
  fun `conditional branch skipping does not execute skipped VARIABLE nodes and stale workflow revision is rejected before execution`() = runBlocking {
    // 1. Conditional branch skipping: TRUE branch sets branch_label = "TRUE_TAKEN", FALSE branch sets branch_label = "FALSE_TAKEN"
    val wfBranch = createBranchVariableWorkflow("wf_branch_vars")
    val start = adapter.prepareAndStartWorkflow(
      workflowId = wfBranch.id,
      activeProfileId = "p1",
      activeTabId = "tab1",
      config = fastConfig,
    )
    assertTrue(start is AppResult.Success)
    val execId = (start as AppResult.Success).value
    val finalState = waitForTerminal(execId)
    assertEquals(AutomationExecutionStatus.COMPLETED, finalState.status)
    val skippedVarSteps = finalState.actionResults.filter {
      it.actionType == RecordedActionType.SET_VARIABLE.name && it.status == ActionExecutionStatus.SKIPPED
    }
    assertEquals("The FALSE branch SET_VARIABLE step must be marked SKIPPED and never executed", 1, skippedVarSteps.size)

    // 2. Stale workflow revision / fingerprint mismatch is rejected before execution
    coordinator.resetIdleIfTerminal()
    val prepared = (adapter.prepareWorkflowExecution(
      workflowId = wfBranch.id,
      activeProfileId = "p1",
      activeTabId = "tab1",
      config = fastConfig,
    ) as AppResult.Success).value
    val compiledRev = prepared.workflow.revision

    // Mutate and save the workflow so persisted revision increments
    val latest = workflowRepo.getWorkflow(wfBranch.id)!!
    val modified = latest.copy(description = "Modified after prepare")
    val savedRes = workflowRepo.saveWorkflowDraft(modified, snapshotSummary = "Bump revision")
    assertTrue(savedRes is AppResult.Success)
    assertEquals(compiledRev + 1, (savedRes as AppResult.Success).value.revision)

    // Attempting to execute the stale prepared plan must be rejected with Validation error!
    val staleExecResult = adapter.startPreparedWorkflow(
      preparation = prepared,
      activeProfileId = "p1",
      activeTabId = "tab1",
      config = fastConfig,
    )
    assertTrue("Stale prepared workflow plan must be rejected", staleExecResult is AppResult.Failure)

    // 3. Cross-execution and cross-profile variable isolation
    variableManager.setExecutionVariable(
      executionId = "exec_A",
      profileId = "p1",
      name = "temp_isolated",
      valueJson = "\"val_A\"",
      scope = VariableScope.EXECUTION,
    )
    variableManager.setExecutionVariable(
      executionId = "exec_B",
      profileId = "p2",
      name = "temp_isolated",
      valueJson = "\"val_B\"",
      scope = VariableScope.EXECUTION,
    )

    val readA = (variableManager.readVariable("temp_isolated", "exec_A", "p1") as VariableResult.Success).value
    val readB = (variableManager.readVariable("temp_isolated", "exec_B", "p2") as VariableResult.Success).value
    assertEquals("\"val_A\"", readA.valueJson)
    assertEquals("\"val_B\"", readB.valueJson)
    // Reading exec_A variable from profile p2 must not leak
    assertTrue(variableManager.readVariable("temp_isolated", "exec_A", "p2") is VariableResult.Failure)

    variableManager.clearExecutionVariables("exec_A")
    assertTrue(variableManager.readVariable("temp_isolated", "exec_A", "p1") is VariableResult.Failure)
    // exec_B variable remains untouched until exec_B cleans up
    assertTrue(variableManager.readVariable("temp_isolated", "exec_B", "p2") is VariableResult.Success)
    variableManager.clearExecutionVariables("exec_B")
  }

  private suspend fun createWorkflowWithVars(id: String, clickSelector: String) = run {
    val created = (workflowRepo.createWorkflow(name = "Var & Action $id", profileId = "p1") as AppResult.Success).value
    val sId = created.startNodeId!!
    val eId = created.endNodeIds.first()
    val nodes = listOf(
      created.graph.nodes.first { it.id == sId },
      WorkflowNode(
        id = "n_var_$id",
        nodeType = WorkflowNodeType.VARIABLE,
        displayName = "Set Temp",
        position = WorkflowNodePosition(100f, 120f),
        config = WorkflowNodeConfig.VariableConfig(
          operation = WorkflowVariableOperationType.SET,
          variableName = "temp_counter",
          dataType = VariableDataType.NUMBER,
          valueExpression = "10",
        ),
      ),
      WorkflowNode(
        id = "n_click_$id",
        nodeType = WorkflowNodeType.ACTION,
        displayName = "Click OK",
        position = WorkflowNodePosition(100f, 220f),
        config = WorkflowNodeConfig.ActionConfig(
          actionType = RecordedActionType.CLICK,
          description = "Click OK",
          payload = RecordedActionPayload(pageUrl = "https://shop.example.com/p"),
          target = RecordedTargetMetadata(
            tagName = "button",
            elementCategory = "BUTTON",
            accessibleName = "OK",
            primarySelector = SerializedSelector("CSS", clickSelector),
          ),
        ),
      ),
      created.graph.nodes.first { it.id == eId },
    )
    val conns = listOf(
      WorkflowConnection("c1_$id", sId, WorkflowPorts.PORT_OUT, "n_var_$id", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c2_$id", "n_var_$id", WorkflowPorts.PORT_OUT, "n_click_$id", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c3_$id", "n_click_$id", WorkflowPorts.PORT_OUT, eId, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
    )
    (workflowRepo.saveWorkflowDraft(created.copy(graph = WorkflowGraph(nodes, conns)), snapshotSummary = "Setup $id") as AppResult.Success).value
  }

  private suspend fun createFailingVariableWorkflow(id: String) = run {
    val created = (workflowRepo.createWorkflow(name = "Fail Var $id", profileId = "p1") as AppResult.Success).value
    val sId = created.startNodeId!!
    val eId = created.endNodeIds.first()
    val nodes = listOf(
      created.graph.nodes.first { it.id == sId },
      WorkflowNode(
        id = "n_var1_$id",
        nodeType = WorkflowNodeType.VARIABLE,
        displayName = "Set Valid Temp",
        position = WorkflowNodePosition(100f, 120f),
        config = WorkflowNodeConfig.VariableConfig(
          operation = WorkflowVariableOperationType.SET,
          variableName = "temp_before_fail",
          dataType = VariableDataType.STRING,
          valueExpression = "created_before_failure",
        ),
      ),
      WorkflowNode(
        id = "n_var2_$id",
        nodeType = WorkflowNodeType.VARIABLE,
        displayName = "Copy Missing Var",
        position = WorkflowNodePosition(100f, 200f),
        config = WorkflowNodeConfig.VariableConfig(
          operation = WorkflowVariableOperationType.COPY,
          variableName = "will_fail",
          sourceVariablePath = "nonexistent_var.price",
        ),
      ),
      created.graph.nodes.first { it.id == eId },
    )
    val conns = listOf(
      WorkflowConnection("c1_$id", sId, WorkflowPorts.PORT_OUT, "n_var1_$id", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c2_$id", "n_var1_$id", WorkflowPorts.PORT_OUT, "n_var2_$id", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c3_$id", "n_var2_$id", WorkflowPorts.PORT_OUT, eId, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
    )
    (workflowRepo.saveWorkflowDraft(created.copy(graph = WorkflowGraph(nodes, conns)), snapshotSummary = "Setup fail $id") as AppResult.Success).value
  }

  private suspend fun createPauseableWorkflow(id: String) = run {
    val created = (workflowRepo.createWorkflow(name = "Pauseable $id", profileId = "p1") as AppResult.Success).value
    val sId = created.startNodeId!!
    val eId = created.endNodeIds.first()
    val nodes = listOf(
      created.graph.nodes.first { it.id == sId },
      WorkflowNode(
        id = "n_var_$id",
        nodeType = WorkflowNodeType.VARIABLE,
        displayName = "Set Run Var",
        position = WorkflowNodePosition(100f, 120f),
        config = WorkflowNodeConfig.VariableConfig(
          operation = WorkflowVariableOperationType.SET,
          variableName = "active_run_var",
          dataType = VariableDataType.NUMBER,
          valueExpression = "7",
        ),
      ),
      WorkflowNode(
        id = "n_click1_$id",
        nodeType = WorkflowNodeType.ACTION,
        displayName = "Step 1",
        position = WorkflowNodePosition(100f, 200f),
        config = WorkflowNodeConfig.ActionConfig(
          actionType = RecordedActionType.CLICK,
          description = "Step 1",
          payload = RecordedActionPayload(pageUrl = "https://shop.example.com/p"),
          target = RecordedTargetMetadata(
            tagName = "button",
            elementCategory = "BUTTON",
            accessibleName = "Step 1",
            primarySelector = SerializedSelector("CSS", "#step-1"),
          ),
        ),
      ),
      WorkflowNode(
        id = "n_click2_$id",
        nodeType = WorkflowNodeType.ACTION,
        displayName = "Step 2",
        position = WorkflowNodePosition(100f, 280f),
        config = WorkflowNodeConfig.ActionConfig(
          actionType = RecordedActionType.CLICK,
          description = "Step 2",
          payload = RecordedActionPayload(pageUrl = "https://shop.example.com/p"),
          target = RecordedTargetMetadata(
            tagName = "button",
            elementCategory = "BUTTON",
            accessibleName = "Step 2",
            primarySelector = SerializedSelector("CSS", "#step-2"),
          ),
        ),
      ),
      created.graph.nodes.first { it.id == eId },
    )
    val conns = listOf(
      WorkflowConnection("c1_$id", sId, WorkflowPorts.PORT_OUT, "n_var_$id", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c2_$id", "n_var_$id", WorkflowPorts.PORT_OUT, "n_click1_$id", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c3_$id", "n_click1_$id", WorkflowPorts.PORT_OUT, "n_click2_$id", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c4_$id", "n_click2_$id", WorkflowPorts.PORT_OUT, eId, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
    )
    (workflowRepo.saveWorkflowDraft(created.copy(graph = WorkflowGraph(nodes, conns)), snapshotSummary = "Setup pause $id") as AppResult.Success).value
  }

  private suspend fun createBranchVariableWorkflow(id: String) = run {
    val created = (workflowRepo.createWorkflow(name = "Branch Var $id", profileId = "p1") as AppResult.Success).value
    val sId = created.startNodeId!!
    val eId = created.endNodeIds.first()
    val nodes = listOf(
      created.graph.nodes.first { it.id == sId },
      WorkflowNode(
        id = "n_init",
        nodeType = WorkflowNodeType.VARIABLE,
        displayName = "Init Flag",
        position = WorkflowNodePosition(100f, 100f),
        config = WorkflowNodeConfig.VariableConfig(
          operation = WorkflowVariableOperationType.SET,
          variableName = "score",
          dataType = VariableDataType.NUMBER,
          valueExpression = "10",
        ),
      ),
      WorkflowNode(
        id = "n_cond",
        nodeType = WorkflowNodeType.CONDITION,
        displayName = "Check Score",
        position = WorkflowNodePosition(100f, 170f),
        config = WorkflowNodeConfig.ConditionConfig(
          conditionDefinition = ConditionDefinition(
            root = ConditionNode.Group(
              id = "g_score",
              operator = LogicalOperator.AND,
              children = listOf(
                ConditionNode.Comparison(
                  id = "c_score",
                  left = ConditionOperand(
                    operandType = ConditionOperandType.VARIABLE_REFERENCE,
                    variablePath = "score",
                    expectedValueType = ConditionValueType.NUMBER,
                  ),
                  operator = ConditionOperator.LESS_THAN,
                  right = ConditionOperand(
                    operandType = ConditionOperandType.LITERAL_NUMBER,
                    literalValue = "50",
                    expectedValueType = ConditionValueType.NUMBER,
                  ),
                )
              ),
            ),
            errorPolicy = ConditionErrorPolicy.FAIL_EXECUTION,
          ),
        ),
      ),
      WorkflowNode(
        id = "n_var_true",
        nodeType = WorkflowNodeType.VARIABLE,
        displayName = "Set True Branch",
        position = WorkflowNodePosition(40f, 250f),
        config = WorkflowNodeConfig.VariableConfig(
          operation = WorkflowVariableOperationType.SET,
          variableName = "branch_label",
          dataType = VariableDataType.STRING,
          valueExpression = "TRUE_TAKEN",
        ),
      ),
      WorkflowNode(
        id = "n_var_false",
        nodeType = WorkflowNodeType.VARIABLE,
        displayName = "Set False Branch",
        position = WorkflowNodePosition(200f, 250f),
        config = WorkflowNodeConfig.VariableConfig(
          operation = WorkflowVariableOperationType.SET,
          variableName = "branch_label",
          dataType = VariableDataType.STRING,
          valueExpression = "FALSE_TAKEN",
        ),
      ),
      created.graph.nodes.first { it.id == eId },
    )
    val conns = listOf(
      WorkflowConnection("c1", sId, WorkflowPorts.PORT_OUT, "n_init", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c2", "n_init", WorkflowPorts.PORT_OUT, "n_cond", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c3", "n_cond", WorkflowPorts.PORT_TRUE, "n_var_true", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_TRUE),
      WorkflowConnection("c4", "n_cond", WorkflowPorts.PORT_FALSE, "n_var_false", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_FALSE),
      WorkflowConnection("c5", "n_var_true", WorkflowPorts.PORT_OUT, eId, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c6", "n_var_false", WorkflowPorts.PORT_OUT, eId, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
    )
    (workflowRepo.saveWorkflowDraft(created.copy(graph = WorkflowGraph(nodes, conns)), snapshotSummary = "Setup branch $id") as AppResult.Success).value
  }

  private suspend fun waitForTerminal(executionId: String): AutomationExecutionState = withTimeout(5_000L) {
    coordinator.executionState.first { it.executionId == executionId && it.status.isTerminal() }
  }

  private class ControllablePort : AutomationWebViewPort {
    override val profileId: String = "p1"
    override val tabId: String = "tab1"
    override var currentUrl: String = "https://shop.example.com/p"
    override var navigationGeneration: Long = 1L
    override var isDestroyed: Boolean = false
    override val isJavaScriptEnabled: Boolean = true
    override val webViewInstanceId: String = "wv_m81"
    override val isLoading: Boolean = false
    override var supportsNativeTap: Boolean = false
    @Volatile var delayEvaluationMs: Long = 0L

    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      if (delayEvaluationMs > 0L) {
        Thread.sleep(delayEvaluationMs)
      }
      val response = when {
        script.contains("targetFingerprint: computeTargetFingerprint") ->
          """{"frameAvailable":true,"syntaxValid":true,"matchCount":1,"resolved":{"index":0,"tagName":"button","inputType":"button","category":"BUTTON","accessibleName":"OK","visibleText":"OK","pageUrl":"https://shop.example.com/p","targetFingerprint":"main|button|ok","visible":true,"enabled":true,"obscured":false,"sensitive":false,"bounds":{"x":10,"y":20,"width":120,"height":44},"normX":0.5,"normY":0.5},"candidates":[]}"""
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
    override fun observeSessionsForProfile(profileId: String): Flow<List<RecordingSessionEntity>> = sessions
    override fun observeSession(recordingId: String): Flow<RecordingSessionEntity?> = sessions.map { it.firstOrNull { s -> s.id == recordingId } }
    override fun observeActions(recordingId: String): Flow<List<RecordedActionEntity>> = actions.map { it[recordingId].orEmpty() }
    override suspend fun getSession(recordingId: String): RecordingSessionEntity? = sessions.value.firstOrNull { it.id == recordingId }
    override suspend fun getActions(recordingId: String): List<RecordedActionEntity> = actions.value[recordingId].orEmpty()
    override suspend fun saveSessionWithActions(session: RecordingSessionEntity, actions: List<RecordedActionEntity>) {
      sessions.value = sessions.value.filterNot { it.id == session.id } + session
      this.actions.value = this.actions.value + (session.id to actions)
    }
    override suspend fun replaceActions(recordingId: String, actions: List<RecordedActionEntity>, updatedAtMillis: Long) = Unit
    override suspend fun updateSessionMetadata(recordingId: String, name: String, description: String, updatedAtMillis: Long) = Unit
    override suspend fun deleteSession(recordingId: String) = Unit
    override suspend fun deleteSessionsForProfile(profileId: String) = Unit
  }

  private class InMemoryExecutionRepo : AutomationExecutionRepository {
    val sessions = linkedMapOf<String, AutomationResult>()
    val actionResultsByExec = linkedMapOf<String, MutableList<AutomationActionResult>>()
    override fun observeAllExecutions(limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(sessions.values.toList())
    override fun observeExecutionsForRecording(recordingId: String, limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(emptyList())
    override fun observeExecutionsForProfile(profileId: String, limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(emptyList())
    override fun observeActionResults(executionId: String): Flow<List<AutomationActionResult>> = MutableStateFlow(actionResultsByExec[executionId].orEmpty())
    override fun observeDiagnostics(executionId: String, limit: Int): Flow<List<AutomationDiagnosticEntry>> = MutableStateFlow(emptyList())
    override suspend fun getExecutionWithResults(executionId: String): AutomationResult? = sessions[executionId]
    override suspend fun getDiagnostics(executionId: String, limit: Int): List<AutomationDiagnosticEntry> = emptyList()
    override suspend fun saveExecutionSnapshot(result: AutomationResult) {
      sessions[result.executionId] = result
      actionResultsByExec[result.executionId] = result.actionResults.toMutableList()
    }
    override suspend fun saveActionResult(result: AutomationActionResult) {
      val list = actionResultsByExec.getOrPut(result.executionId) { mutableListOf() }
      list.removeAll { it.id == result.id }
      list.add(result)
    }
    override suspend fun recordDiagnostic(entry: AutomationDiagnosticEntry) = Unit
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
    override fun observeWorkflowsForProfile(profileId: String): Flow<List<WorkflowGraphDefinitionEntity>> = defs
    override fun observeWorkflow(workflowId: String): Flow<WorkflowGraphDefinitionEntity?> = defs.map { it.firstOrNull { d -> d.id == workflowId } }
    override suspend fun getAllWorkflows(): List<WorkflowGraphDefinitionEntity> = defs.value
    override suspend fun getWorkflowsForProfile(profileId: String): List<WorkflowGraphDefinitionEntity> = defs.value
    override suspend fun getWorkflowAggregate(workflowId: String): WorkflowGraphAggregate? {
      val def = defs.value.firstOrNull { it.id == workflowId } ?: return null
      return WorkflowGraphAggregate(def, nodes[workflowId].orEmpty(), conns[workflowId].orEmpty())
    }
    override suspend fun getRevisions(workflowId: String, limit: Int): List<WorkflowGraphRevisionEntity> = revs[workflowId].orEmpty()
    override suspend fun saveWorkflowGraph(
      definition: WorkflowGraphDefinitionEntity,
      nodes: List<WorkflowGraphNodeEntity>,
      connections: List<WorkflowGraphConnectionEntity>,
      revisionEntry: WorkflowGraphRevisionEntity?,
    ) {
      defs.value = defs.value.filterNot { it.id == definition.id } + definition
      this.nodes[definition.id] = nodes
      this.conns[definition.id] = connections
      if (revisionEntry != null) revs.getOrPut(definition.id) { mutableListOf() }.add(revisionEntry)
    }
    override suspend fun updateCompilationState(workflowId: String, revision: Int, compiledFingerprint: String, updatedAtMillis: Long) {
      defs.value = defs.value.map {
        if (it.id == workflowId) it.copy(lastCompiledFingerprint = compiledFingerprint, lastCompiledRevision = revision, updatedAtMillis = updatedAtMillis) else it
      }
    }
    override suspend fun deleteWorkflow(workflowId: String) = Unit
    override suspend fun deleteWorkflowsForProfile(profileId: String) = Unit
  }
}
