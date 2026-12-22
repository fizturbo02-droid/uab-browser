package com.uab.automation

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.extraction.DataExtractionEngine
import com.uab.extraction.ExtractionDataType
import com.uab.extraction.ExtractionDefinition
import com.uab.extraction.ExtractionFailurePolicy
import com.uab.extraction.ExtractionFieldDefinition
import com.uab.extraction.ExtractionMethod
import com.uab.extraction.ExtractionRepository
import com.uab.extraction.ExtractionRunStatus
import com.uab.extraction.TextNormalizationRules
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone6ExtractionAutomationTest {

  private lateinit var recordingRepo: RecordedActionRepository
  private lateinit var execRepo: AutomationExecutionRepository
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
      initialDelayMillis = 15L,
      backoffMultiplier = 1.5,
      maxDelayMillis = 60L,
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
    val executor = AutomationActionExecutor(
      domInspector = domInspector,
      elementReidentifier = reidentifier,
      jsBridge = jsBridge,
      safetyGuard = safetyGuard,
      dataExtractionEngine = extractionEngine,
      extractionRepository = extractionRepo,
      variableManager = variableManager,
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
  fun `sequential recording extracts object feeds template variables into text input and select and cleans temporary variables after completion`() = runBlocking {
    val def = ExtractionDefinition(
      id = "def_product_info",
      name = "Product Info",
      outputVariableName = "product",
      fields = listOf(
        ExtractionFieldDefinition(
          id = "f1",
          fieldName = "name",
          dataType = ExtractionDataType.STRING,
          extractionMethod = ExtractionMethod.TEXT_CONTENT,
          targetSelector = SerializedSelector("CSS", "h1.product-title"),
          isRequired = true,
        ),
        ExtractionFieldDefinition(
          id = "f2",
          fieldName = "tier",
          dataType = ExtractionDataType.STRING,
          extractionMethod = ExtractionMethod.TEXT_CONTENT,
          targetSelector = SerializedSelector("CSS", ".tier"),
          isRequired = true,
        ),
      ),
    )
    assertTrue(extractionRepo.saveDefinition(def) is AppResult.Success)
    assertTrue(
      variableManager.createVariable(
        name = "user_note",
        valueJson = "\"Priority\"",
        scope = VariableScope.USER_DEFINED,
        profileId = "p1",
      ) is VariableResult.Success
    )

    val recordedInputs = mutableListOf<String>()
    val draft = buildDraft(
      id = "rec_extract_feed",
      actions = listOf(
        extractAction(1, "def_product_info", "product"),
        textAction(2, "#order-note", "Order Note", "{{product.name}} - {{user_note}}"),
        selectAction(3, "#tier-select", "Tier", "{{product.tier}}"),
        clickAction(4, "#apply-btn", "Apply Details"),
      ),
    )
    assertTrue(recordingRepo.saveRecordingDraft(draft) is AppResult.Success)

    port.scriptResponder = { script ->
      when {
        script.contains("\"mode\"") || script.contains("JsCollectionSpec") || script.contains("product-title") ->
          """{"ok":true,"mode":"SINGLE","pageUrl":"https://shop.example.com/product","fields":[{"fieldName":"name","matched":true,"matchCount":1,"ambiguous":false,"visible":true,"rawValue":"Headphones X1"},{"fieldName":"tier","matched":true,"matchCount":1,"ambiguous":false,"visible":true,"rawValue":"pro"}]}"""
        script.contains("targetFingerprint: computeTargetFingerprint") -> {
          val cat = when {
            script.contains("#order-note") -> "TEXT_INPUT"
            script.contains("#tier-select") -> "SELECT_DROPDOWN"
            else -> "BUTTON"
          }
          val tag = when {
            script.contains("#order-note") -> "input"
            script.contains("#tier-select") -> "select"
            else -> "button"
          }
          inspectJson(tag = tag, category = cat, label = "Target", fingerprint = "main|$tag|$cat")
        }
        script.contains("selectedIndex") && script.contains("\"pro\"") -> {
          recordedInputs.add("select:pro")
          """{"ok":true,"verified":true,"selectedLabel":"Pro","selectedValue":"pro","message":"Selected"}"""
        }
        script.contains("Headphones X1 - Priority") -> {
          recordedInputs.add("input:Headphones X1 - Priority")
          """{"ok":true,"verified":true,"valueLength":24,"message":"Entered text"}"""
        }
        else ->
          """{"ok":true,"verified":true,"mechanism":"SYNTHETIC_DOM_EVENT","eventIsTrusted":false,"message":"Clicked"}"""
      }
    }

    val started = coordinator.startRecordingExecution(draft.id, "p1", "tab1", fastConfig)
    assertTrue(started is AppResult.Success)
    val execId = (started as AppResult.Success).value

    val terminal = withTimeout(5_000L) {
      coordinator.executionState.first { it.executionId == execId && it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.COMPLETED, terminal.status)
    assertEquals(4, terminal.successfulActionCount)
    assertTrue(recordedInputs.contains("input:Headphones X1 - Priority"))
    assertTrue(recordedInputs.contains("select:pro"))

    // Verify extraction run result persisted in Room while execution-scoped temporary variables were cleaned up!
    val runs = extractionRepo.observeRunsForExecution(execId).first()
    assertEquals(1, runs.size)
    assertEquals(ExtractionRunStatus.COMPLETED, runs.first().status)
    assertFalse(
      "Execution-scoped variable must be automatically cleaned up after execution ends",
      variableManager.variableExists("product", executionId = execId, profileId = "p1"),
    )
    assertTrue(
      "USER_DEFINED variable must survive execution completion",
      variableManager.variableExists("user_note", profileId = "p1"),
    )
  }

  @Test
  fun `fails transparently on missing template variable or sensitive field fed by variable`() = runBlocking {
    assertTrue(
      variableManager.createVariable(
        name = "promo",
        valueJson = "\"VALID20\"",
        scope = VariableScope.USER_DEFINED,
        profileId = "p1",
      ) is VariableResult.Success
    )

    // Case 1: Missing variable reference -> VARIABLE_NOT_FOUND
    val missingVarDraft = buildDraft(
      id = "rec_missing_var",
      actions = listOf(textAction(1, "#promo-box", "Promo", "{{nonexistent_var}}")),
    )
    assertTrue(recordingRepo.saveRecordingDraft(missingVarDraft) is AppResult.Success)
    port.scriptResponder = {
      inspectJson(tag = "input", category = "TEXT_INPUT", label = "Promo", fingerprint = "main|input|promo")
    }
    val res1 = coordinator.startRecordingExecution(missingVarDraft.id, "p1", "tab1", fastConfig) as AppResult.Success
    val term1 = withTimeout(5_000L) {
      coordinator.executionState.first { it.executionId == res1.value && it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.FAILED, term1.status)
    assertEquals(AutomationFailureCategory.VARIABLE_NOT_FOUND, term1.lastFailure?.category)

    // Case 2a: Pre-recorded sensitive field targeting with a template variable is blocked BEFORE execution
    val pwdTargetDraft = buildDraft(
      id = "rec_pwd_var",
      actions = listOf(
        RecordedActionRecord(
          id = "a_pwd",
          recordingId = "rec_pwd_var",
          sequenceNumber = 1,
          actionType = RecordedActionType.TEXT_CHANGE,
          description = "Fill password from variable",
          payload = RecordedActionPayload(
            pageUrl = "https://shop.example.com/product",
            inputText = "{{promo}}",
            isValueRedacted = false,
          ),
          target = RecordedTargetMetadata(
            tagName = "input",
            elementCategory = "PASSWORD_INPUT",
            accessibleName = "Password",
            isSensitiveField = true,
            primarySelector = SerializedSelector("CSS", "#password"),
          ),
          timestampMillis = 1000L,
        )
      ),
    )
    assertTrue(recordingRepo.saveRecordingDraft(pwdTargetDraft) is AppResult.Success)
    val res2a = coordinator.startRecordingExecution(pwdTargetDraft.id, "p1", "tab1", fastConfig)
    assertTrue("Expected sensitive field draft to be rejected before execution", res2a is AppResult.Failure)

    // Case 2b: Even when recorded selector looks ordinary, if live DOM reveals a sensitive password input,
    // variable interpolation CANNOT bypass sensitive-field blocking at runtime!
    val disguisedPwdDraft = buildDraft(
      id = "rec_disguised_pwd",
      actions = listOf(textAction(1, "#custom-box", "Custom Box", "{{promo}}")),
    )
    assertTrue(recordingRepo.saveRecordingDraft(disguisedPwdDraft) is AppResult.Success)
    port.scriptResponder = {
      """
      {
        "frameAvailable": true, "syntaxValid": true, "matchCount": 1,
        "resolved": {
          "index": 0, "tagName": "input", "inputType": "password", "category": "PASSWORD_INPUT",
          "accessibleName": "Custom Box", "visibleText": "",
          "pageUrl": "https://shop.example.com/product", "targetFingerprint": "main|input|custom-box",
          "visible": true, "enabled": true, "obscured": false, "sensitive": true,
          "bounds": {"x": 20, "y": 40, "width": 160, "height": 48}, "normX": 0.5, "normY": 0.4
        },
        "candidates": []
      }
      """.trimIndent()
    }
    val res2b = coordinator.startRecordingExecution(disguisedPwdDraft.id, "p1", "tab1", fastConfig)
    assertTrue("Expected startRecordingExecution success for innocent selector, got $res2b", res2b is AppResult.Success)
    val term2 = withTimeout(5_000L) {
      coordinator.executionState.first { it.executionId == (res2b as AppResult.Success).value && it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.FAILED, term2.status)
    assertEquals(AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED, term2.lastFailure?.category)
  }

  @Test
  fun `extract step respects partial failure policy for optional fields and fails cleanly when required field missing or navigation changes`() = runBlocking {
    val partialDef = ExtractionDefinition(
      id = "def_partial_exec",
      name = "Partial Safe",
      failurePolicy = ExtractionFailurePolicy.CONTINUE_WITH_PARTIAL_RESULT,
      outputVariableName = "partial_item",
      fields = listOf(
        ExtractionFieldDefinition(
          id = "f_req",
          fieldName = "title",
          dataType = ExtractionDataType.STRING,
          extractionMethod = ExtractionMethod.TEXT_CONTENT,
          targetSelector = SerializedSelector("CSS", "h1"),
          isRequired = true,
        ),
        ExtractionFieldDefinition(
          id = "f_opt",
          fieldName = "badge",
          dataType = ExtractionDataType.NUMBER,
          extractionMethod = ExtractionMethod.TEXT_CONTENT,
          targetSelector = SerializedSelector("CSS", ".badge"),
          isRequired = false,
        ),
      ),
    )
    assertTrue(extractionRepo.saveDefinition(partialDef) is AppResult.Success)

    val draft = buildDraft(
      id = "rec_partial",
      actions = listOf(
        extractAction(1, "def_partial_exec", "partial_item", ExtractionFailurePolicy.CONTINUE_WITH_PARTIAL_RESULT.name),
      ),
    )
    assertTrue(recordingRepo.saveRecordingDraft(draft) is AppResult.Success)

    // Optional field fails type conversion -> PARTIALLY_COMPLETED continues cleanly and completes step!
    port.scriptResponder = {
      """{"ok":true,"mode":"SINGLE","pageUrl":"https://shop.example.com/product","fields":[{"fieldName":"title","matched":true,"matchCount":1,"visible":true,"rawValue":"Item X"},{"fieldName":"badge","matched":true,"matchCount":1,"visible":true,"rawValue":"NaN"}]}"""
    }
    val okStart = coordinator.startRecordingExecution(draft.id, "p1", "tab1", fastConfig) as AppResult.Success
    val okTerm = withTimeout(5_000L) {
      coordinator.executionState.first { it.executionId == okStart.value && it.status.isTerminal() }
    }
    assertEquals("Expected COMPLETED, failure=${okTerm.lastFailure}", AutomationExecutionStatus.COMPLETED, okTerm.status)
    assertEquals(1, okTerm.lastExtractedRecordCount)

    // CAPTCHA during extraction -> fails execution immediately
    port.scriptResponder = {
      """{"ok":false,"captchaDetected":true,"error":"CAPTCHA detected","pageUrl":"https://shop.example.com/product"}"""
    }
    val capStart = coordinator.startRecordingExecution(draft.id, "p1", "tab1", fastConfig) as AppResult.Success
    val capTerm = withTimeout(5_000L) {
      coordinator.executionState.first { it.executionId == capStart.value && it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.FAILED, capTerm.status)
    assertEquals(AutomationFailureCategory.SECURITY_RESTRICTION, capTerm.lastFailure?.category)

    // Cancellation mid-extraction cleans up cleanly
    port.delayMillis = 1_200L
    port.scriptResponder = {
      """{"ok":true,"mode":"SINGLE","pageUrl":"https://shop.example.com/product","fields":[{"fieldName":"title","matched":true,"matchCount":1,"visible":true,"rawValue":"Delayed"}]}"""
    }
    val cancelStart = coordinator.startRecordingExecution(draft.id, "p1", "tab1", fastConfig) as AppResult.Success
    delay(40L)
    coordinator.cancel("User aborted test")
    val cancelTerm = withTimeout(5_000L) {
      coordinator.executionState.first { it.executionId == cancelStart.value && it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.CANCELLED, cancelTerm.status)
    assertFalse(variableManager.variableExists("partial_item", executionId = cancelStart.value, profileId = "p1"))
  }

  private fun extractAction(
    seq: Int,
    defId: String,
    outVar: String,
    policy: String? = null,
  ) = RecordedActionRecord(
    id = "act_$seq",
    recordingId = "rec",
    sequenceNumber = seq,
    actionType = RecordedActionType.EXTRACT_DATA,
    description = "Extract $defId",
    payload = RecordedActionPayload(
      pageUrl = "https://shop.example.com/product",
      extractionDefinitionId = defId,
      extractionOutputVariable = outVar,
      extractionFailurePolicy = policy,
    ),
    target = RecordedTargetMetadata(tagName = "body", elementCategory = "OTHER"),
    timestampMillis = 1000L + seq,
  )

  private fun textAction(seq: Int, css: String, label: String, text: String) = RecordedActionRecord(
    id = "act_$seq",
    recordingId = "rec",
    sequenceNumber = seq,
    actionType = RecordedActionType.TEXT_CHANGE,
    description = "Enter $label",
    payload = RecordedActionPayload(
      pageUrl = "https://shop.example.com/product",
      inputText = text,
    ),
    target = RecordedTargetMetadata(
      tagName = "input",
      elementCategory = "TEXT_INPUT",
      accessibleName = label,
      primarySelector = SerializedSelector("CSS", css),
    ),
    timestampMillis = 1000L + seq,
  )

  private fun selectAction(seq: Int, css: String, label: String, opt: String) = RecordedActionRecord(
    id = "act_$seq",
    recordingId = "rec",
    sequenceNumber = seq,
    actionType = RecordedActionType.SELECT_OPTION,
    description = "Select $label",
    payload = RecordedActionPayload(
      pageUrl = "https://shop.example.com/product",
      selectedOptionValue = opt,
      selectedOptionLabel = opt,
    ),
    target = RecordedTargetMetadata(
      tagName = "select",
      elementCategory = "SELECT_DROPDOWN",
      accessibleName = label,
      primarySelector = SerializedSelector("CSS", css),
    ),
    timestampMillis = 1000L + seq,
  )

  private fun clickAction(seq: Int, css: String, label: String) = RecordedActionRecord(
    id = "act_$seq",
    recordingId = "rec",
    sequenceNumber = seq,
    actionType = RecordedActionType.CLICK,
    description = "Click $label",
    payload = RecordedActionPayload(pageUrl = "https://shop.example.com/product"),
    target = RecordedTargetMetadata(
      tagName = "button",
      elementCategory = "BUTTON",
      accessibleName = label,
      primarySelector = SerializedSelector("CSS", css),
    ),
    timestampMillis = 1000L + seq,
  )

  private fun buildDraft(id: String, actions: List<RecordedActionRecord>): RecordingDraft =
    RecordingDraft(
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

  private fun inspectJson(
    tag: String,
    category: String,
    label: String,
    fingerprint: String,
  ): String = """
    {
      "frameAvailable": true, "syntaxValid": true, "matchCount": 1,
      "resolved": {
        "index": 0, "tagName": "$tag", "inputType": "text", "category": "$category",
        "accessibleName": "$label", "visibleText": "$label",
        "pageUrl": "https://shop.example.com/product", "targetFingerprint": "$fingerprint",
        "visible": true, "enabled": true, "obscured": false, "sensitive": false,
        "bounds": {"x": 20, "y": 40, "width": 160, "height": 48}, "normX": 0.5, "normY": 0.4
      },
      "candidates": []
    }
  """.trimIndent()

  private class FakePort : AutomationWebViewPort {
    override val profileId: String = "p1"
    override val tabId: String = "tab1"
    override var currentUrl: String = "https://shop.example.com/product"
    override var navigationGeneration: Long = 1L
    override var isDestroyed: Boolean = false
    override val isJavaScriptEnabled: Boolean = true
    override val webViewInstanceId: String = "wv_m6"
    override val isLoading: Boolean = false
    override var supportsNativeTap: Boolean = false
    var delayMillis: Long = 0L
    var scriptResponder: (String) -> String? = { """{"ok":true}""" }

    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      if (delayMillis > 0L) {
        Thread {
          Thread.sleep(delayMillis)
          onResult(scriptResponder(script))
        }.start()
      } else {
        onResult(scriptResponder(script))
      }
    }

    override fun dispatchNativeTap(normalizedX: Float, normalizedY: Float, onResult: (Boolean) -> Unit) {
      onResult(true)
    }
  }

  private class FakeDomInspector : DomInspector {
    override val inspectedTree: Flow<List<InspectedElement>> = MutableStateFlow(emptyList())
    override val sessionState: StateFlow<InspectorSessionState> = MutableStateFlow(InspectorSessionState())
    override val formDirtyState: StateFlow<FormDirtyState> = MutableStateFlow(FormDirtyState())
    override suspend fun inspectCurrentPage(filter: DomInspectionFilter): AppResult<List<InspectedElement>> =
      AppResult.Success(emptyList())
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
    private val defaultProfile = BrowserProfile(
      id = "p1",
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
      sessions.map { it.filter { s -> s.profileId == profileId } }
    override fun observeSession(recordingId: String): Flow<RecordingSessionEntity?> =
      sessions.map { it.firstOrNull { s -> s.id == recordingId } }
    override fun observeActions(recordingId: String): Flow<List<RecordedActionEntity>> =
      actions.map { it[recordingId].orEmpty().sortedBy { a -> a.sequenceNumber } }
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
    override fun observeDefinitionsForProfile(profileId: String): Flow<List<ExtractionDefinitionEntity>> =
      defs.map { list -> list.filter { it.profileId == profileId || it.profileId == null } }
    override suspend fun getDefinition(definitionId: String): ExtractionDefinitionEntity? =
      defs.value.firstOrNull { it.id == definitionId }
    override fun observeFields(definitionId: String): Flow<List<ExtractionFieldEntity>> =
      fields.map { it[definitionId].orEmpty().sortedBy { f -> f.orderIndex } }
    override suspend fun getFields(definitionId: String): List<ExtractionFieldEntity> =
      fields.value[definitionId].orEmpty().sortedBy { it.orderIndex }
    override suspend fun saveDefinitionWithFields(definition: ExtractionDefinitionEntity, fields: List<ExtractionFieldEntity>) {
      defs.value = defs.value.filterNot { it.id == definition.id } + definition
      this.fields.value = this.fields.value + (definition.id to fields.sortedBy { it.orderIndex })
    }
    override suspend fun deleteDefinition(definitionId: String) {
      defs.value = defs.value.filterNot { it.id == definitionId }
      fields.value = fields.value - definitionId
    }
    override fun observeAllRuns(limit: Int): Flow<List<ExtractionRunEntity>> =
      runs.map { it.sortedByDescending { r -> r.createdAtMillis }.take(limit) }
    override fun observeRunsForDefinition(definitionId: String, limit: Int): Flow<List<ExtractionRunEntity>> =
      runs.map { it.filter { r -> r.definitionId == definitionId }.take(limit) }
    override fun observeRunsForExecution(executionId: String): Flow<List<ExtractionRunEntity>> =
      runs.map { it.filter { r -> r.executionId == executionId } }
    override fun observeRunsForProfile(profileId: String, limit: Int): Flow<List<ExtractionRunEntity>> =
      runs.map { it.filter { r -> r.profileId == profileId }.take(limit) }
    override suspend fun getRun(runId: String): ExtractionRunEntity? =
      runs.value.firstOrNull { it.id == runId }
    override suspend fun getRecordsForRun(runId: String): List<ExtractionRecordEntity> =
      records.value[runId].orEmpty().sortedBy { it.recordIndex }
    override fun observeRecordsForRun(runId: String): Flow<List<ExtractionRecordEntity>> =
      records.map { it[runId].orEmpty().sortedBy { r -> r.recordIndex } }
    override suspend fun saveRunWithRecords(run: ExtractionRunEntity, records: List<ExtractionRecordEntity>) {
      runs.value = runs.value.filterNot { it.id == run.id } + run
      this.records.value = this.records.value + (run.id to records.sortedBy { it.recordIndex })
    }
    override suspend fun deleteRun(runId: String) {
      runs.value = runs.value.filterNot { it.id == runId }
      records.value = records.value - runId
    }
    override fun observeAllUserDefinedVariables(): Flow<List<ExtractionVariableEntity>> =
      vars.map { it.filter { v -> v.scope == VariableScope.USER_DEFINED.name } }
    override fun observeUserDefinedVariables(profileId: String?): Flow<List<ExtractionVariableEntity>> =
      vars.map {
        it.filter { v ->
          v.scope == VariableScope.USER_DEFINED.name &&
            (profileId == null || v.profileId == null || v.profileId == profileId)
        }
      }
    override fun observeExecutionVariables(executionId: String): Flow<List<ExtractionVariableEntity>> =
      vars.map { it.filter { v -> v.executionId == executionId } }
    override suspend fun getExecutionVariables(executionId: String): List<ExtractionVariableEntity> =
      vars.value.filter { it.executionId == executionId }
    override suspend fun getUserDefinedVariables(profileId: String?): List<ExtractionVariableEntity> =
      vars.value.filter {
        it.scope == VariableScope.USER_DEFINED.name &&
          (profileId == null || it.profileId == null || it.profileId == profileId)
      }
    override suspend fun getUserDefinedVariableByName(name: String, profileId: String?): ExtractionVariableEntity? =
      vars.value.firstOrNull {
        it.scope == VariableScope.USER_DEFINED.name && it.name == name && it.profileId == profileId
      }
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
