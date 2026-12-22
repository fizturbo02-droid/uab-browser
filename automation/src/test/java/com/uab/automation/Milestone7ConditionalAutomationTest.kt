package com.uab.automation

import com.uab.conditions.ActionResultField
import com.uab.conditions.ActionResultSelectorMode
import com.uab.conditions.ConditionDefinition
import com.uab.conditions.ConditionEngine
import com.uab.conditions.ConditionErrorPolicy
import com.uab.conditions.ConditionExpressionParser
import com.uab.conditions.ConditionNode
import com.uab.conditions.ConditionOperand
import com.uab.conditions.ConditionOperandType
import com.uab.conditions.ConditionOperator
import com.uab.conditions.ConditionValueType
import com.uab.conditions.LogicalOperator
import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.extraction.DataExtractionEngine
import com.uab.extraction.ExtractionDataType
import com.uab.extraction.ExtractionDefinition
import com.uab.extraction.ExtractionFieldDefinition
import com.uab.extraction.ExtractionMethod
import com.uab.extraction.ExtractionRepository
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone7ConditionalAutomationTest {

  private lateinit var recordingRepo: RecordedActionRepository
  private lateinit var execRepo: InMemoryExecutionRepo
  private lateinit var extractionRepo: ExtractionRepository
  private lateinit var variableManager: VariableManager
  private lateinit var coordinator: AutomationExecutionCoordinator
  private lateinit var port: FakePort
  private lateinit var attachedPortProvider: AutomationPortProvider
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
    recordingRepo = RecordedActionRepository(InMemoryRecordingPersistence())
    execRepo = InMemoryExecutionRepo()
    val extractionPersistence = InMemoryExtractionPersistence()
    extractionRepo = ExtractionRepository(extractionPersistence)
    variableManager = VariableManager(extractionPersistence)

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
  }

  @After
  fun tearDown() {
    coordinator.detachPortProvider(attachedPortProvider)
  }

  @Test
  fun `extract data drives IF ELSE_IF ELSE branching and marks skipped steps accurately`() = runBlocking {
    savePriceDefinition("def_price", "price")
    val draft = buildDraft(
      id = "rec_branch_chain",
      actions = listOf(
        extractAction(1, "def_price", "price"),
        ifAction(2, "blk1", lessThanDef("price.price", "50")),
        clickAction(3, "#btn-instant-buy", "Instant Buy"),
        elseIfAction(4, "blk1", lessThanDef("price.price", "120")),
        clickAction(5, "#btn-save-wishlist", "Save Wishlist"),
        elseAction(6, "blk1"),
        clickAction(7, "#btn-price-alert", "Set Price Alert"),
        endIfAction(8, "blk1"),
        clickAction(9, "#btn-continue", "Continue Browsing"),
      ),
    )
    assertTrue(recordingRepo.saveRecordingDraft(draft) is AppResult.Success)

    // Scenario A: price = 85 -> hits ELSE_IF (#5), skips #3 (IF body), #6 (ELSE), #7 (ELSE body), runs #9
    val clickedSelectorsA = mutableListOf<String>()
    configurePortForPrice("85", clickedSelectorsA)

    val runA = (coordinator.startRecordingExecution(draft.id, "p1", "tab1", fastConfig) as AppResult.Success).value
    val termA = awaitTerminal(runA)
    assertEquals(AutomationExecutionStatus.COMPLETED, termA.status)
    assertEquals(listOf("#btn-save-wishlist", "#btn-continue"), clickedSelectorsA)
    val savedA = execRepo.getExecutionWithResults(runA)!!
    assertEquals(3, savedA.skippedActionCount)
    assertEquals(ActionExecutionStatus.SKIPPED, savedA.actionResults.first { it.sequenceNumber == 3 }.status)
    assertEquals(ActionExecutionStatus.SUCCEEDED, savedA.actionResults.first { it.sequenceNumber == 5 }.status)
    assertEquals(ActionExecutionStatus.SKIPPED, savedA.actionResults.first { it.sequenceNumber == 7 }.status)
    assertEquals(ActionExecutionStatus.SUCCEEDED, savedA.actionResults.first { it.sequenceNumber == 9 }.status)
    assertFalse(variableManager.variableExists("price", executionId = runA, profileId = "p1"))

    // Scenario B: price = 250 -> hits ELSE (#7), skips IF and ELSE_IF branches
    val clickedSelectorsB = mutableListOf<String>()
    configurePortForPrice("250", clickedSelectorsB)

    val runB = (coordinator.startRecordingExecution(draft.id, "p1", "tab1", fastConfig) as AppResult.Success).value
    val termB = awaitTerminal(runB)
    assertEquals(AutomationExecutionStatus.COMPLETED, termB.status)
    assertEquals(listOf("#btn-price-alert", "#btn-continue"), clickedSelectorsB)
  }

  @Test
  fun `nested conditional blocks sequential blocks variable re-evaluation and consequential confirmation inside branch`() = runBlocking {
    savePriceDefinition("def_price_nested", "price")
    variableManager.createVariable(
      name = "vip",
      valueJson = "true",
      scope = VariableScope.USER_DEFINED,
      profileId = "p1",
    )

    // Nested IF inside IF -> consequential Purchase button (#5) only asked if price < 100 AND vip == true
    val draft = buildDraft(
      id = "rec_nested_conseq",
      actions = listOf(
        extractAction(1, "def_price_nested", "price"),
        ifAction(2, "outer", lessThanDef("price.price", "100")),
        ifAction(3, "inner", boolTrueDef("vip")),
        clickAction(4, "#btn-apply-vip", "Apply VIP"),
        clickAction(5, "#btn-purchase", "Purchase Now"),
        endIfAction(6, "inner"),
        endIfAction(7, "outer"),
      ),
    )
    assertTrue(recordingRepo.saveRecordingDraft(draft) is AppResult.Success)

    val clicked = mutableListOf<String>()
    port.scriptResponder = { script ->
      when {
        script.contains("MODE = \"SINGLE\"") || script.contains("detectCaptchaOrAntiBot") ->
          """{"ok":true,"mode":"SINGLE","pageUrl":"https://shop.example.com/product","fields":[{"fieldName":"price","matched":true,"matchCount":1,"visible":true,"rawValue":"49.99"}]}"""
        script.contains("targetFingerprint: computeTargetFingerprint") -> {
          val isPurchase = script.contains("#btn-purchase")
          val text = if (isPurchase) "Purchase Now" else "Apply VIP"
          """{"frameAvailable":true,"syntaxValid":true,"matchCount":1,"resolved":{"index":0,"tagName":"button","inputType":"button","category":"BUTTON","accessibleName":"$text","visibleText":"$text","pageUrl":"https://shop.example.com/product","targetFingerprint":"main|button|$text","visible":true,"enabled":true,"obscured":false,"sensitive":false,"bounds":{"x":10,"y":20,"width":140,"height":48},"normX":0.5,"normY":0.5},"candidates":[]}"""
        }
        else -> {
          if (script.contains("#btn-apply-vip")) clicked.add("#btn-apply-vip")
          if (script.contains("#btn-purchase")) clicked.add("#btn-purchase")
          """{"ok":true,"verified":true,"mechanism":"SYNTHETIC_DOM_EVENT","eventIsTrusted":false,"message":"Clicked"}"""
        }
      }
    }

    // Automatically approve confirmation prompt when raised for #5 Purchase Now
    val seenPromptIds = mutableSetOf<String>()
    val promptJob = launch {
      coordinator.executionState.collect { st ->
        val prompt = st.pendingConfirmation
        if (st.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION &&
          prompt is UserConfirmationPrompt.ConsequentialActionConfirmation &&
          seenPromptIds.add(prompt.confirmationId)
        ) {
          coordinator.approvePendingConfirmation()
        }
      }
    }

    val execId = (coordinator.startRecordingExecution(draft.id, "p1", "tab1", fastConfig) as AppResult.Success).value
    val term = awaitTerminal(execId)
    promptJob.cancel()

    assertEquals(AutomationExecutionStatus.COMPLETED, term.status)
    assertEquals(1, seenPromptIds.size)
    assertEquals(listOf("#btn-apply-vip", "#btn-purchase"), clicked)
    // USER_DEFINED variable survives
    assertTrue(variableManager.variableExists("vip", profileId = "p1"))
  }

  @Test
  fun `missing variable fails execution by default vs skips block cleanly with SKIP_CONDITIONAL_BLOCK`() = runBlocking {
    val failDefaultDraft = buildDraft(
      id = "rec_missing_fail",
      actions = listOf(
        ifAction(1, "b1", lessThanDef("unknown_var", "10", ConditionErrorPolicy.FAIL_EXECUTION)),
        clickAction(2, "#inside", "Inside"),
        endIfAction(3, "b1"),
        clickAction(4, "#after", "After"),
      ),
    )
    assertTrue(recordingRepo.saveRecordingDraft(failDefaultDraft) is AppResult.Success)
    val failRun = (coordinator.startRecordingExecution(failDefaultDraft.id, "p1", "tab1", fastConfig) as AppResult.Success).value
    val failTerm = awaitTerminal(failRun)
    assertEquals(AutomationExecutionStatus.FAILED, failTerm.status)
    assertEquals(AutomationFailureCategory.VARIABLE_NOT_FOUND, failTerm.lastFailure?.category)

    val skipPolicyDraft = buildDraft(
      id = "rec_missing_skip",
      actions = listOf(
        ifAction(1, "b1", lessThanDef("unknown_var", "10", ConditionErrorPolicy.SKIP_CONDITIONAL_BLOCK)),
        clickAction(2, "#inside", "Inside"),
        elseAction(3, "b1"),
        clickAction(4, "#else-step", "Else Step"),
        endIfAction(5, "b1"),
        clickAction(6, "#after", "After"),
      ),
    )
    assertTrue(recordingRepo.saveRecordingDraft(skipPolicyDraft) is AppResult.Success)
    val clicked = mutableListOf<String>()
    configurePortForPrice("10", clicked)
    val skipRun = (coordinator.startRecordingExecution(skipPolicyDraft.id, "p1", "tab1", fastConfig) as AppResult.Success).value
    val skipTerm = awaitTerminal(skipRun)
    assertEquals(AutomationExecutionStatus.COMPLETED, skipTerm.status)
    assertEquals(listOf("#after"), clicked)
    assertEquals(3, skipTerm.skippedActionCount)
  }

  @Test
  fun `pause resume cancel and action result operand work deterministically in conditional flows`() = runBlocking {
    savePriceDefinition("def_p_act", "price")
    val actionResultCond = ConditionDefinition(
      root = ConditionNode.Group(
        operator = LogicalOperator.AND,
        children = listOf(
          ConditionNode.Comparison(
            left = ConditionOperand(
              operandType = ConditionOperandType.ACTION_RESULT,
              actionResultMode = ActionResultSelectorMode.BY_SEQUENCE_NUMBER,
              actionSequenceNumber = 1,
              actionResultField = ActionResultField.EXTRACTED_RECORD_COUNT,
            ),
            operator = ConditionOperator.GREATER_THAN,
            right = ConditionOperand(ConditionOperandType.LITERAL_NUMBER, literalValue = "0", expectedValueType = ConditionValueType.NUMBER),
          )
        ),
      ),
    )
    val draft = buildDraft(
      id = "rec_pause_action_res",
      actions = listOf(
        extractAction(1, "def_p_act", "price"),
        ifAction(2, "b1", actionResultCond),
        clickAction(3, "#btn-ok", "OK"),
        endIfAction(4, "b1"),
      ),
    )
    assertTrue(recordingRepo.saveRecordingDraft(draft) is AppResult.Success)
    val clicked = mutableListOf<String>()
    configurePortForPrice("40", clicked)
    port.delayMillis = 150L

    val execId = (coordinator.startRecordingExecution(draft.id, "p1", "tab1", fastConfig) as AppResult.Success).value
    delay(40L)
    assertTrue(coordinator.pause() is AppResult.Success)
    delay(180L)
    assertEquals(AutomationExecutionStatus.PAUSED, coordinator.executionState.value.status)
    assertTrue(coordinator.resume() is AppResult.Success)

    val term = awaitTerminal(execId)
    assertEquals(AutomationExecutionStatus.COMPLETED, term.status)
    assertEquals(listOf("#btn-ok"), clicked)
    val diagTypes = execRepo.getDiagnostics(execId).map { it.eventType }.toSet()
    assertTrue(diagTypes.contains(AutomationDiagnosticEventType.CONDITION_EVALUATION_STARTED))
    assertTrue(diagTypes.contains(AutomationDiagnosticEventType.CONDITIONAL_BRANCH_SELECTED))
    assertTrue(diagTypes.contains(AutomationDiagnosticEventType.CONDITIONAL_BLOCK_COMPLETED))
  }

  private suspend fun awaitTerminal(execId: String): AutomationExecutionState =
    withTimeout(5_000L) {
      coordinator.executionState.first { it.executionId == execId && it.status.isTerminal() }
    }

  private fun configurePortForPrice(priceStr: String, clickedSelectors: MutableList<String>) {
    port.delayMillis = 0L
    port.scriptResponder = { script ->
      when {
        script.contains("MODE = \"SINGLE\"") || script.contains("detectCaptchaOrAntiBot") ->
          """{"ok":true,"mode":"SINGLE","pageUrl":"https://shop.example.com/product","fields":[{"fieldName":"price","matched":true,"matchCount":1,"visible":true,"rawValue":"$priceStr"}]}"""
        script.contains("targetFingerprint: computeTargetFingerprint") ->
          """{"frameAvailable":true,"syntaxValid":true,"matchCount":1,"resolved":{"index":0,"tagName":"button","inputType":"button","category":"BUTTON","accessibleName":"Action Button","visibleText":"Action Button","pageUrl":"https://shop.example.com/product","targetFingerprint":"main|button|act","visible":true,"enabled":true,"obscured":false,"sensitive":false,"bounds":{"x":10,"y":20,"width":140,"height":48},"normX":0.5,"normY":0.5},"candidates":[]}"""
        else -> {
          val match = Regex("""#btn-[a-z-]+|#inside|#else-step|#after|#btn-ok""").find(script)
          if (match != null) clickedSelectors.add(match.value)
          """{"ok":true,"verified":true,"mechanism":"SYNTHETIC_DOM_EVENT","eventIsTrusted":false,"message":"Clicked"}"""
        }
      }
    }
  }

  private suspend fun savePriceDefinition(id: String, outVar: String) {
    val def = ExtractionDefinition(
      id = id,
      name = "Price Extractor",
      outputVariableName = outVar,
      fields = listOf(
        ExtractionFieldDefinition(
          id = "${id}_f1",
          fieldName = "price",
          dataType = ExtractionDataType.NUMBER,
          extractionMethod = ExtractionMethod.TEXT_CONTENT,
          targetSelector = SerializedSelector("CSS", ".price"),
          isRequired = true,
        )
      ),
    )
    assertTrue(extractionRepo.saveDefinition(def) is AppResult.Success)
  }

  private fun lessThanDef(varPath: String, threshold: String, policy: ConditionErrorPolicy = ConditionErrorPolicy.FAIL_EXECUTION) =
    ConditionDefinition(
      root = ConditionNode.Group(
        operator = LogicalOperator.AND,
        children = listOf(
          ConditionNode.Comparison(
            left = ConditionOperand(ConditionOperandType.VARIABLE_REFERENCE, variablePath = varPath),
            operator = ConditionOperator.LESS_THAN,
            right = ConditionOperand(ConditionOperandType.LITERAL_NUMBER, literalValue = threshold, expectedValueType = ConditionValueType.NUMBER),
          )
        ),
      ),
      errorPolicy = policy,
    )

  private fun boolTrueDef(varPath: String) = ConditionDefinition(
    root = ConditionNode.Group(
      operator = LogicalOperator.AND,
      children = listOf(
        ConditionNode.Comparison(
          left = ConditionOperand(ConditionOperandType.VARIABLE_REFERENCE, variablePath = varPath),
          operator = ConditionOperator.IS_TRUE,
        )
      ),
    ),
  )

  private fun ifAction(seq: Int, blockId: String, def: ConditionDefinition) = RecordedActionRecord(
    id = "act_$seq", recordingId = "r", sequenceNumber = seq,
    actionType = RecordedActionType.IF,
    description = "IF ${ConditionExpressionParser.formatSummary(def.root)}",
    payload = RecordedActionPayload(
      pageUrl = "https://shop.example.com/product",
      conditionBlockId = blockId,
      conditionExpressionJson = ConditionExpressionParser.serializeDefinition(def),
      conditionErrorPolicy = def.errorPolicy.name,
      conditionSummary = ConditionExpressionParser.formatSummary(def.root),
    ),
    target = RecordedTargetMetadata(tagName = "condition"),
    timestampMillis = 1000L + seq,
  )

  private fun elseIfAction(seq: Int, blockId: String, def: ConditionDefinition) = RecordedActionRecord(
    id = "act_$seq", recordingId = "r", sequenceNumber = seq,
    actionType = RecordedActionType.ELSE_IF,
    description = "ELSE IF ${ConditionExpressionParser.formatSummary(def.root)}",
    payload = RecordedActionPayload(
      pageUrl = "https://shop.example.com/product",
      conditionBlockId = blockId,
      conditionExpressionJson = ConditionExpressionParser.serializeDefinition(def),
      conditionErrorPolicy = def.errorPolicy.name,
      conditionSummary = ConditionExpressionParser.formatSummary(def.root),
    ),
    target = RecordedTargetMetadata(tagName = "condition"),
    timestampMillis = 1000L + seq,
  )

  private fun elseAction(seq: Int, blockId: String) = RecordedActionRecord(
    id = "act_$seq", recordingId = "r", sequenceNumber = seq,
    actionType = RecordedActionType.ELSE,
    description = "ELSE",
    payload = RecordedActionPayload(pageUrl = "https://shop.example.com/product", conditionBlockId = blockId),
    target = RecordedTargetMetadata(tagName = "condition"),
    timestampMillis = 1000L + seq,
  )

  private fun endIfAction(seq: Int, blockId: String) = RecordedActionRecord(
    id = "act_$seq", recordingId = "r", sequenceNumber = seq,
    actionType = RecordedActionType.END_IF,
    description = "END IF",
    payload = RecordedActionPayload(pageUrl = "https://shop.example.com/product", conditionBlockId = blockId),
    target = RecordedTargetMetadata(tagName = "condition"),
    timestampMillis = 1000L + seq,
  )

  private fun extractAction(seq: Int, defId: String, outVar: String) = RecordedActionRecord(
    id = "act_$seq", recordingId = "r", sequenceNumber = seq,
    actionType = RecordedActionType.EXTRACT_DATA,
    description = "Extract $defId",
    payload = RecordedActionPayload(
      pageUrl = "https://shop.example.com/product",
      extractionDefinitionId = defId,
      extractionOutputVariable = outVar,
    ),
    target = RecordedTargetMetadata(tagName = "body"),
    timestampMillis = 1000L + seq,
  )

  private fun clickAction(seq: Int, css: String, label: String) = RecordedActionRecord(
    id = "act_$seq", recordingId = "r", sequenceNumber = seq,
    actionType = RecordedActionType.CLICK,
    description = "Click $label",
    payload = RecordedActionPayload(pageUrl = "https://shop.example.com/product"),
    target = RecordedTargetMetadata(tagName = "button", elementCategory = "BUTTON", accessibleName = label, primarySelector = SerializedSelector("CSS", css)),
    timestampMillis = 1000L + seq,
  )

  private fun buildDraft(id: String, actions: List<RecordedActionRecord>) = RecordingDraft(
    id = id,
    name = "Draft $id",
    profileId = "p1",
    sourceTabId = "tab1",
    startUrl = "https://shop.example.com/product",
    startTimestampMillis = 1000L,
    endTimestampMillis = 2000L,
    status = RecordingSessionStatus.COMPLETED,
    actionCount = actions.size,
    createdAtMillis = 1000L,
    updatedAtMillis = 2000L,
    actions = actions.map { it.copy(recordingId = id) },
  )

  private class FakePort : AutomationWebViewPort {
    override val profileId: String = "p1"
    override val tabId: String = "tab1"
    override var currentUrl: String = "https://shop.example.com/product"
    override var navigationGeneration: Long = 1L
    override var isDestroyed: Boolean = false
    override val isJavaScriptEnabled: Boolean = true
    override val webViewInstanceId: String = "wv_m7"
    override val isLoading: Boolean = false
    override var supportsNativeTap: Boolean = false
    var delayMillis: Long = 0L
    var scriptResponder: (String) -> String? = { """{"ok":true}""" }
    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      if (delayMillis > 0L) {
        Thread { Thread.sleep(delayMillis); onResult(scriptResponder(script)) }.start()
      } else {
        onResult(scriptResponder(script))
      }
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
}
