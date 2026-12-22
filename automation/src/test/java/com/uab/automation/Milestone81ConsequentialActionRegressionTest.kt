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
import com.uab.extraction.ExtractionRepository
import com.uab.extraction.VariableDataType
import com.uab.extraction.VariableManager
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
import com.uab.recorder.RecordedActionRecord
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Milestone 8.1 Section 7 — Consequential Action & Confirmation Regression Audit Tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone81ConsequentialActionRegressionTest {

  private lateinit var recordingRepo: RecordedActionRepository
  private lateinit var extractionRepo: ExtractionRepository
  private lateinit var variableManager: VariableManager
  private lateinit var execRepo: InMemoryExecutionRepo
  private lateinit var workflowRepo: WorkflowRepository
  private lateinit var workflowDiagnostics: WorkflowDiagnostics
  private lateinit var coordinator: AutomationExecutionCoordinator
  private lateinit var adapter: WorkflowExecutionAdapter
  private lateinit var port: ConsequentialFakePort
  private lateinit var executor: AutomationActionExecutor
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
    val conditionEngine = ConditionEngine(variableManager = variableManager)

    port = ConsequentialFakePort()
    executor = AutomationActionExecutor(
      domInspector = domInspector,
      elementReidentifier = reidentifier,
      jsBridge = jsBridge,
      safetyGuard = safetyGuard,
      dataExtractionEngine = null,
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
    attachedPortProvider = object : AutomationPortProvider {
      override fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort? =
        if (profileId == port.profileId && tabId == port.tabId) port else null
    }
    coordinator.attachPortProvider(attachedPortProvider)
    coordinator.onActiveTargetChanged("p1", "tab1", "https://shop.example.com/checkout")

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
  fun `classifies consequential CLICK FORM_SUBMIT purchase delete payment account mutation and unknown consequential actions`() {
    val guard = AutomationSafetyGuard(profileManager)

    // 1. FORM_SUBMIT
    val formSubmit = actionRecord("a_submit", RecordedActionType.FORM_SUBMIT, "Submit Form", "#form")
    val submitAssess = guard.assessConsequentialAction(formSubmit)
    assertTrue(submitAssess.requiresConfirmation)

    // 2. Purchase / checkout CLICK
    val buyNow = actionRecord("a_buy", RecordedActionType.CLICK, "Place Order", "#place-order")
    val buyAssess = guard.assessConsequentialAction(
      action = buyNow,
      semanticMetadata = TargetSemanticMetadata(tagName = "button", accessibleName = "Place Order", visibleText = "Place Order"),
    )
    assertTrue(buyAssess.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.PURCHASE_OR_CHECKOUT, buyAssess.category)

    // 3. Delete / destructive CLICK
    val deleteAcct = actionRecord("a_del", RecordedActionType.CLICK, "Delete Permanently", "#del-btn")
    val delAssess = guard.assessConsequentialAction(
      action = deleteAcct,
      semanticMetadata = TargetSemanticMetadata(tagName = "button", accessibleName = "Delete Permanently", visibleText = "Delete Permanently"),
    )
    assertTrue(delAssess.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.DELETE_OR_REMOVE, delAssess.category)

    // 4. Payment / transfer CLICK
    val wireTransfer = actionRecord("a_pay", RecordedActionType.CLICK, "Authorize Payment", "#pay-btn")
    val payAssess = guard.assessConsequentialAction(
      action = wireTransfer,
      semanticMetadata = TargetSemanticMetadata(tagName = "button", accessibleName = "Authorize Payment", visibleText = "Authorize Payment"),
    )
    assertTrue(payAssess.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.PAYMENT_OR_TRANSFER, payAssess.category)

    // 5. Account / subscription / permission mutation CLICK
    val cancelSub = actionRecord("a_acct", RecordedActionType.CLICK, "Cancel Subscription", "#cancel-sub")
    val acctAssess = guard.assessConsequentialAction(
      action = cancelSub,
      semanticMetadata = TargetSemanticMetadata(tagName = "button", accessibleName = "Cancel Subscription", visibleText = "Cancel Subscription"),
    )
    assertTrue(acctAssess.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.ACCOUNT_OR_SUBSCRIPTION_CHANGE, acctAssess.category)

    // 6. Unknown consequential action (ambiguous commit verb inside high-risk confirm context)
    val unknownCommit = actionRecord(
      id = "a_unk",
      type = RecordedActionType.CLICK,
      label = "Confirm",
      selector = "#confirm-action",
      pageUrl = "https://shop.example.com/confirm",
    )
    val unkAssess = guard.assessConsequentialAction(
      action = unknownCommit,
      semanticMetadata = TargetSemanticMetadata(
        tagName = "button",
        accessibleName = "Confirm",
        visibleText = "Confirm",
        isSubmitControl = true,
        hasAssociatedForm = true,
        formMethod = "POST",
      ),
    )
    assertTrue(unkAssess.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.UNKNOWN_CONSEQUENTIAL, unkAssess.category)
  }

  @Test
  fun `confirmation grant is single-use bound to executionId actionId targetFingerprint pageUrl navigationGeneration and webViewInstanceId`() = runBlocking {
    val context = AutomationContext(
      executionId = "exec_grant_1",
      recordingId = "wf:grant",
      recordingName = "Grant Binding Test",
      profileId = "p1",
      tabId = "tab1",
      webViewInstanceId = "wv_m81_conseq",
      currentPageUrl = "https://shop.example.com/checkout",
      startedAtMillis = 1000L,
    )
    val buyAction = actionRecord("a_place_order", RecordedActionType.CLICK, "Place Order", "#place-order")

    // Without confirmationGrant, step pauses and returns NeedsConsequentialConfirmation
    val unconfirmed = executor.executeAction(
      action = buyAction,
      context = context,
      port = port,
      config = fastConfig,
      selectedCandidateIndex = null,
      confirmationGrant = null,
      actionResultsSnapshot = emptyList(),
      onDiagnostic = { _, _, _ -> },
    )
    assertTrue("Expected NeedsConsequentialConfirmation but got $unconfirmed", unconfirmed is ActionStepOutcome.NeedsConsequentialConfirmation)
    val needed = unconfirmed as ActionStepOutcome.NeedsConsequentialConfirmation

    val validGrant = ConfirmationGrant(
      confirmationId = "conf_1",
      executionId = context.executionId,
      actionId = buyAction.id,
      sequenceNumber = buyAction.sequenceNumber,
      targetFingerprint = needed.targetFingerprint,
      pageUrl = needed.pageUrl,
      navigationGeneration = needed.navigationGeneration,
      webViewInstanceId = needed.webViewInstanceId,
      category = needed.assessment.category,
    )

    // Mismatched executionId, actionId, targetFingerprint, pageUrl, navigationGeneration, or webViewInstanceId must NOT authorize dispatch!
    val wrongExec = executor.executeAction(buyAction, context, port, fastConfig, null, validGrant.copy(executionId = "exec_other"), emptyList()) { _, _, _ -> }
    assertTrue("Mismatched executionId must re-prompt instead of executing", wrongExec is ActionStepOutcome.NeedsConsequentialConfirmation)

    val wrongAction = executor.executeAction(buyAction, context, port, fastConfig, null, validGrant.copy(actionId = "a_other"), emptyList()) { _, _, _ -> }
    assertTrue("Mismatched actionId must re-prompt instead of executing", wrongAction is ActionStepOutcome.NeedsConsequentialConfirmation)

    val wrongFingerprint = executor.executeAction(buyAction, context, port, fastConfig, null, validGrant.copy(targetFingerprint = "mutated_target_fp"), emptyList()) { _, _, _ -> }
    assertTrue("Target mutation must invalidate confirmation grant", wrongFingerprint is ActionStepOutcome.NeedsConsequentialConfirmation)

    val wrongUrl = executor.executeAction(buyAction, context, port, fastConfig, null, validGrant.copy(pageUrl = "https://shop.example.com/other"), emptyList()) { _, _, _ -> }
    assertTrue("Page URL change must invalidate confirmation grant", wrongUrl is ActionStepOutcome.NeedsConsequentialConfirmation)

    val wrongNavGen = executor.executeAction(buyAction, context, port, fastConfig, null, validGrant.copy(navigationGeneration = 99L), emptyList()) { _, _, _ -> }
    assertTrue("Navigation generation change must invalidate confirmation grant", wrongNavGen is ActionStepOutcome.NeedsConsequentialConfirmation)

    val wrongWebView = executor.executeAction(buyAction, context, port, fastConfig, null, validGrant.copy(webViewInstanceId = "wv_replaced"), emptyList()) { _, _, _ -> }
    assertTrue("WebView instance replacement must invalidate confirmation grant", wrongWebView is ActionStepOutcome.NeedsConsequentialConfirmation)

    // Matching validGrant succeeds
    val confirmed = executor.executeAction(buyAction, context, port, fastConfig, null, validGrant, emptyList()) { _, _, _ -> }
    assertTrue("Exact matching grant must succeed: $confirmed", confirmed is ActionStepOutcome.Succeeded)
  }

  @Test
  fun `conditional branches cannot bypass confirmation and declining confirmation fails safely without synthetic fallback`() = runBlocking {
    // Build a workflow with a CONDITION node whose TRUE branch performs TWO consequential actions ("Place Order" and "Authorize Payment")
    val created = (workflowRepo.createWorkflow(name = "Conditional Consequential", profileId = "p1") as AppResult.Success).value
    val sId = created.startNodeId!!
    val eId = created.endNodeIds.first()
    val nodes = listOf(
      created.graph.nodes.first { it.id == sId },
      WorkflowNode(
        id = "n_var",
        nodeType = WorkflowNodeType.VARIABLE,
        displayName = "Set Price",
        position = WorkflowNodePosition(100f, 100f),
        config = WorkflowNodeConfig.VariableConfig(
          operation = WorkflowVariableOperationType.SET,
          variableName = "price",
          dataType = VariableDataType.NUMBER,
          valueExpression = "25",
        ),
      ),
      WorkflowNode(
        id = "n_cond",
        nodeType = WorkflowNodeType.CONDITION,
        displayName = "Check Price",
        position = WorkflowNodePosition(100f, 170f),
        config = WorkflowNodeConfig.ConditionConfig(
          conditionDefinition = ConditionDefinition(
            root = ConditionNode.Group(
              id = "g1",
              operator = LogicalOperator.AND,
              children = listOf(
                ConditionNode.Comparison(
                  id = "c1",
                  left = ConditionOperand(ConditionOperandType.VARIABLE_REFERENCE, variablePath = "price", expectedValueType = ConditionValueType.NUMBER),
                  operator = ConditionOperator.LESS_THAN,
                  right = ConditionOperand(ConditionOperandType.LITERAL_NUMBER, literalValue = "50", expectedValueType = ConditionValueType.NUMBER),
                )
              ),
            ),
            errorPolicy = ConditionErrorPolicy.FAIL_EXECUTION,
          ),
        ),
      ),
      WorkflowNode(
        id = "n_buy_1",
        nodeType = WorkflowNodeType.ACTION,
        displayName = "Place Order",
        position = WorkflowNodePosition(40f, 250f),
        config = WorkflowNodeConfig.ActionConfig(
          actionType = RecordedActionType.CLICK,
          description = "Place Order",
          payload = RecordedActionPayload(pageUrl = "https://shop.example.com/checkout"),
          target = RecordedTargetMetadata(
            tagName = "button",
            elementCategory = "BUTTON",
            accessibleName = "Place Order",
            primarySelector = SerializedSelector("CSS", "#place-order"),
          ),
        ),
      ),
      WorkflowNode(
        id = "n_buy_2",
        nodeType = WorkflowNodeType.ACTION,
        displayName = "Authorize Payment",
        position = WorkflowNodePosition(40f, 330f),
        config = WorkflowNodeConfig.ActionConfig(
          actionType = RecordedActionType.CLICK,
          description = "Authorize Payment",
          payload = RecordedActionPayload(pageUrl = "https://shop.example.com/checkout"),
          target = RecordedTargetMetadata(
            tagName = "button",
            elementCategory = "BUTTON",
            accessibleName = "Authorize Payment",
            primarySelector = SerializedSelector("CSS", "#authorize-payment"),
          ),
        ),
      ),
      created.graph.nodes.first { it.id == eId },
    )
    val conns = listOf(
      WorkflowConnection("c1", sId, WorkflowPorts.PORT_OUT, "n_var", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c2", "n_var", WorkflowPorts.PORT_OUT, "n_cond", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c3", "n_cond", WorkflowPorts.PORT_TRUE, "n_buy_1", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_TRUE),
      WorkflowConnection("c4", "n_buy_1", WorkflowPorts.PORT_OUT, "n_buy_2", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c5", "n_buy_2", WorkflowPorts.PORT_OUT, eId, WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c6", "n_cond", WorkflowPorts.PORT_FALSE, eId, WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_FALSE),
    )
    val savedWf = (workflowRepo.saveWorkflowDraft(created.copy(graph = WorkflowGraph(nodes, conns)), snapshotSummary = "Consequential workflow") as AppResult.Success).value

    val startRes = adapter.prepareAndStartWorkflow(
      workflowId = savedWf.id,
      activeProfileId = "p1",
      activeTabId = "tab1",
      config = fastConfig,
    )
    assertTrue("Expected startRes success: $startRes", startRes is AppResult.Success)

    // 1. First consequential action inside TRUE branch MUST pause at WAITING_FOR_USER_CONFIRMATION
    val paused1 = withTimeout(5_000L) {
      coordinator.executionState.first { it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION }
    }
    assertNotNull(paused1.pendingConfirmation)
    assertEquals(0, port.clickDispatches)

    // Approve first consequential action -> single-use grant dispatches step 1, then step 2 ALSO pauses for confirmation!
    coordinator.approvePendingConfirmation()
    val paused2 = withTimeout(5_000L) {
      coordinator.executionState.first {
        it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION &&
          (it.pendingConfirmation as? UserConfirmationPrompt.ConsequentialActionConfirmation)?.targetLabel?.contains("Authorize Payment") == true
      }
    }
    assertNotNull(paused2.pendingConfirmation)
    assertEquals("First consequential action was dispatched after confirmation, second must NOT reuse first grant", 1, port.clickDispatches)

    // Decline second consequential action -> execution stops cleanly WITHOUT dispatching a synthetic click!
    coordinator.declinePendingConfirmation("User declined payment")
    val terminal = withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertTrue(terminal.status.isTerminal())
    assertEquals("Declined consequential action must never fall back to synthetic click", 1, port.clickDispatches)
  }

  @Test
  fun `sensitive input protection blocks password credit card and token fields even with generic config flags`() = runBlocking {
    val context = AutomationContext(
      executionId = "exec_sens_1",
      recordingId = "wf:sens",
      recordingName = "Sensitive Input Test",
      profileId = "p1",
      tabId = "tab1",
      webViewInstanceId = "wv_m81_conseq",
      currentPageUrl = "https://shop.example.com/checkout",
      startedAtMillis = 1000L,
    )
    val passwordInput = RecordedActionRecord(
      id = "a_pwd",
      recordingId = "wf:sens",
      sequenceNumber = 1,
      actionType = RecordedActionType.INPUT,
      description = "Type Password",
      payload = RecordedActionPayload(
        inputText = "hunter2",
        pageUrl = "https://shop.example.com/checkout",
      ),
      target = RecordedTargetMetadata(
        tagName = "input",
        elementCategory = "INPUT",
        nameAttribute = "user_password",
        accessibleName = "Password",
        isSensitiveField = true,
        primarySelector = SerializedSelector("CSS", "#password"),
      ),
      timestampMillis = 1000L,
    )

    val outcome = executor.executeAction(
      action = passwordInput,
      context = context,
      port = port,
      config = fastConfig,
      selectedCandidateIndex = null,
      confirmationGrant = null,
      actionResultsSnapshot = emptyList(),
      onDiagnostic = { _, _, _ -> },
    )
    assertTrue(outcome is ActionStepOutcome.Failed)
    assertEquals(AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED, (outcome as ActionStepOutcome.Failed).failure.category)
  }

  private fun actionRecord(
    id: String,
    type: RecordedActionType,
    label: String,
    selector: String,
    pageUrl: String = "https://shop.example.com/checkout",
  ) = RecordedActionRecord(
    id = id,
    recordingId = "wf:conseq",
    sequenceNumber = 1,
    actionType = type,
    description = label,
    payload = RecordedActionPayload(pageUrl = pageUrl),
    target = RecordedTargetMetadata(
      tagName = "button",
      elementCategory = "BUTTON",
      accessibleName = label,
      primarySelector = SerializedSelector("CSS", selector),
    ),
    timestampMillis = 1000L,
  )

  private class ConsequentialFakePort : AutomationWebViewPort {
    override val profileId: String = "p1"
    override val tabId: String = "tab1"
    override var currentUrl: String = "https://shop.example.com/checkout"
    override var navigationGeneration: Long = 1L
    override var isDestroyed: Boolean = false
    override val isJavaScriptEnabled: Boolean = true
    override val webViewInstanceId: String = "wv_m81_conseq"
    override val isLoading: Boolean = false
    override var supportsNativeTap: Boolean = false
    var clickDispatches: Int = 0

    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      val response = when {
        script.contains("targetFingerprint: computeTargetFingerprint") -> {
          val isPay = script.contains("#authorize-payment")
          val isPwd = script.contains("#password")
          when {
            isPwd -> """{"frameAvailable":true,"syntaxValid":true,"matchCount":1,"resolved":{"index":0,"tagName":"input","inputType":"password","category":"INPUT","accessibleName":"Password","visibleText":"","pageUrl":"$currentUrl","targetFingerprint":"main|input|pwd","visible":true,"enabled":true,"obscured":false,"sensitive":true,"sensitiveCategory":"PASSWORD","bounds":{"x":10,"y":20,"width":140,"height":48},"normX":0.5,"normY":0.5},"candidates":[]}"""
            else -> {
              val label = if (isPay) "Authorize Payment" else "Place Order"
              val fp = if (isPay) "main|button|pay" else "main|button|order"
              """{"frameAvailable":true,"syntaxValid":true,"matchCount":1,"resolved":{"index":0,"tagName":"button","inputType":"submit","category":"BUTTON","accessibleName":"$label","visibleText":"$label","pageUrl":"$currentUrl","targetFingerprint":"$fp","visible":true,"enabled":true,"obscured":false,"sensitive":false,"bounds":{"x":10,"y":20,"width":140,"height":48},"normX":0.5,"normY":0.5},"candidates":[]}"""
            }
          }
        }
        else -> {
          clickDispatches++
          """{"ok":true,"verified":true,"mechanism":"SYNTHETIC_DOM_EVENT","eventIsTrusted":false,"message":"Clicked"}"""
        }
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
    override fun observeAllExecutions(limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(sessions.values.toList())
    override fun observeExecutionsForRecording(recordingId: String, limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(emptyList())
    override fun observeExecutionsForProfile(profileId: String, limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(emptyList())
    override fun observeActionResults(executionId: String): Flow<List<AutomationActionResult>> = MutableStateFlow(emptyList())
    override fun observeDiagnostics(executionId: String, limit: Int): Flow<List<AutomationDiagnosticEntry>> = MutableStateFlow(emptyList())
    override suspend fun getExecutionWithResults(executionId: String): AutomationResult? = sessions[executionId]
    override suspend fun getDiagnostics(executionId: String, limit: Int): List<AutomationDiagnosticEntry> = emptyList()
    override suspend fun saveExecutionSnapshot(result: AutomationResult) {
      sessions[result.executionId] = result
    }
    override suspend fun saveActionResult(result: AutomationActionResult) = Unit
    override suspend fun recordDiagnostic(entry: AutomationDiagnosticEntry) = Unit
    override suspend fun deleteExecution(executionId: String) = Unit
  }

  private class InMemoryExtractionPersistence : ExtractionPersistenceRepository {
    private val vars = MutableStateFlow<List<ExtractionVariableEntity>>(emptyList())
    override fun observeAllDefinitions(): Flow<List<ExtractionDefinitionEntity>> = MutableStateFlow(emptyList())
    override fun observeDefinitionsForProfile(profileId: String): Flow<List<ExtractionDefinitionEntity>> = MutableStateFlow(emptyList())
    override suspend fun getDefinition(definitionId: String): ExtractionDefinitionEntity? = null
    override fun observeFields(definitionId: String): Flow<List<ExtractionFieldEntity>> = MutableStateFlow(emptyList())
    override suspend fun getFields(definitionId: String): List<ExtractionFieldEntity> = emptyList()
    override suspend fun saveDefinitionWithFields(definition: ExtractionDefinitionEntity, fields: List<ExtractionFieldEntity>) = Unit
    override suspend fun deleteDefinition(definitionId: String) = Unit
    override fun observeAllRuns(limit: Int): Flow<List<ExtractionRunEntity>> = MutableStateFlow(emptyList())
    override fun observeRunsForDefinition(definitionId: String, limit: Int): Flow<List<ExtractionRunEntity>> = MutableStateFlow(emptyList())
    override fun observeRunsForExecution(executionId: String): Flow<List<ExtractionRunEntity>> = MutableStateFlow(emptyList())
    override fun observeRunsForProfile(profileId: String, limit: Int): Flow<List<ExtractionRunEntity>> = MutableStateFlow(emptyList())
    override suspend fun getRun(runId: String): ExtractionRunEntity? = null
    override suspend fun getRecordsForRun(runId: String): List<ExtractionRecordEntity> = emptyList()
    override fun observeRecordsForRun(runId: String): Flow<List<ExtractionRecordEntity>> = MutableStateFlow(emptyList())
    override suspend fun saveRunWithRecords(run: ExtractionRunEntity, records: List<ExtractionRecordEntity>) = Unit
    override suspend fun deleteRun(runId: String) = Unit
    override fun observeAllUserDefinedVariables(): Flow<List<ExtractionVariableEntity>> = vars
    override fun observeUserDefinedVariables(profileId: String?): Flow<List<ExtractionVariableEntity>> = vars
    override fun observeExecutionVariables(executionId: String): Flow<List<ExtractionVariableEntity>> = vars.map { it.filter { v -> v.executionId == executionId } }
    override suspend fun getExecutionVariables(executionId: String): List<ExtractionVariableEntity> = vars.value.filter { it.executionId == executionId }
    override suspend fun getUserDefinedVariables(profileId: String?): List<ExtractionVariableEntity> = emptyList()
    override suspend fun getUserDefinedVariableByName(name: String, profileId: String?): ExtractionVariableEntity? = null
    override suspend fun getExecutionVariableByName(executionId: String, name: String): ExtractionVariableEntity? =
      vars.value.firstOrNull { it.executionId == executionId && it.name == name }
    override suspend fun upsertVariable(variable: ExtractionVariableEntity) {
      vars.value = vars.value.filterNot { it.id == variable.id } + variable
    }
    override suspend fun deleteVariable(variableId: String) = Unit
    override suspend fun deleteVariablesForExecution(executionId: String) {
      vars.value = vars.value.filterNot { it.executionId == executionId }
    }
  }

  private class InMemoryWorkflowPersistence : WorkflowPersistenceRepository {
    private val defs = MutableStateFlow<List<WorkflowGraphDefinitionEntity>>(emptyList())
    private val nodes = linkedMapOf<String, List<WorkflowGraphNodeEntity>>()
    private val conns = linkedMapOf<String, List<WorkflowGraphConnectionEntity>>()
    override fun observeAllWorkflows(): Flow<List<WorkflowGraphDefinitionEntity>> = defs
    override fun observeWorkflowsForProfile(profileId: String): Flow<List<WorkflowGraphDefinitionEntity>> = defs
    override fun observeWorkflow(workflowId: String): Flow<WorkflowGraphDefinitionEntity?> = defs.map { it.firstOrNull { d -> d.id == workflowId } }
    override suspend fun getAllWorkflows(): List<WorkflowGraphDefinitionEntity> = defs.value
    override suspend fun getWorkflowsForProfile(profileId: String): List<WorkflowGraphDefinitionEntity> = defs.value
    override suspend fun getWorkflowAggregate(workflowId: String): WorkflowGraphAggregate? {
      val def = defs.value.firstOrNull { it.id == workflowId } ?: return null
      return WorkflowGraphAggregate(def, nodes[workflowId].orEmpty(), conns[workflowId].orEmpty())
    }
    override suspend fun getRevisions(workflowId: String, limit: Int): List<WorkflowGraphRevisionEntity> = emptyList()
    override suspend fun saveWorkflowGraph(
      definition: WorkflowGraphDefinitionEntity,
      nodes: List<WorkflowGraphNodeEntity>,
      connections: List<WorkflowGraphConnectionEntity>,
      revisionEntry: WorkflowGraphRevisionEntity?,
    ) {
      defs.value = defs.value.filterNot { it.id == definition.id } + definition
      this.nodes[definition.id] = nodes
      this.conns[definition.id] = connections
    }
    override suspend fun updateCompilationState(workflowId: String, revision: Int, compiledFingerprint: String, updatedAtMillis: Long) = Unit
    override suspend fun deleteWorkflow(workflowId: String) = Unit
    override suspend fun deleteWorkflowsForProfile(profileId: String) = Unit
  }
}
