package com.uab.automation

import com.uab.conditions.ConditionEngine
import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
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
import com.uab.profiles.ProfileAvatarIcon
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileManager
import com.uab.profiles.ProfileSessionStatus
import com.uab.recorder.ElementReidentifier
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.storage.entities.ExtractionDefinitionEntity
import com.uab.storage.entities.ExtractionFieldEntity
import com.uab.storage.entities.ExtractionRecordEntity
import com.uab.storage.entities.ExtractionRunEntity
import com.uab.storage.entities.ExtractionVariableEntity
import com.uab.storage.repository.ExtractionPersistenceRepository
import com.uab.workflow.WorkflowSerializer
import com.uab.workflow.WorkflowVariableOperation
import com.uab.workflow.WorkflowVariableOperationType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Milestone 8.1 Section 4 — Workflow Variable Operation Audit Tests (SET, INCREMENT, COPY, scope isolation, and sensitive data rejection).
 */
class Milestone81WorkflowVariableSafetyTest {

  private lateinit var extPersistence: InMemoryExtractionPersistence
  private lateinit var variableManager: VariableManager
  private lateinit var executor: AutomationActionExecutor
  private val port = NoOpWebViewPort()
  private val context = AutomationContext(
    executionId = "exec_m81_var",
    recordingId = "wf:m81_var",
    recordingName = "Var Safety Audit",
    profileId = "p1",
    tabId = "tab1",
    webViewInstanceId = "wv_1",
    currentPageUrl = "https://shop.example.com",
    startedAtMillis = 1000L,
  )

  private val testDispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Default
    override val io: CoroutineDispatcher = Dispatchers.Default
    override val default: CoroutineDispatcher = Dispatchers.Default
  }

  @Before
  fun setUp() {
    extPersistence = InMemoryExtractionPersistence()
    variableManager = VariableManager(extPersistence)
    val domInspector = FakeDomInspector()
    executor = AutomationActionExecutor(
      domInspector = domInspector,
      elementReidentifier = ElementReidentifier(domInspector),
      jsBridge = JavaScriptInspectionBridge(testDispatchers),
      safetyGuard = AutomationSafetyGuard(FakeProfileManager()),
      dataExtractionEngine = null,
      extractionRepository = null,
      variableManager = variableManager,
      conditionEngine = ConditionEngine(variableManager = variableManager),
    )
  }

  @Test
  fun `SET supports STRING NUMBER BOOLEAN OBJECT ARRAY NULL template references and rejects invalid or sensitive values`() = runBlocking {
    // 1. Valid literal types: STRING, NUMBER, BOOLEAN, OBJECT, ARRAY, NULL
    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "str_v",
          dataType = VariableDataType.STRING,
          valueExpression = "Hello World",
        )
      )
    )
    assertEquals("\"Hello World\"", readExecVar("str_v").valueJson)
    assertEquals(VariableDataType.STRING, readExecVar("str_v").dataType)

    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "num_v",
          dataType = VariableDataType.NUMBER,
          valueExpression = "42.50",
        )
      )
    )
    assertEquals("42.5", readExecVar("num_v").valueJson)
    assertEquals(VariableDataType.NUMBER, readExecVar("num_v").dataType)

    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "bool_v",
          dataType = VariableDataType.BOOLEAN,
          valueExpression = "true",
        )
      )
    )
    assertEquals("true", readExecVar("bool_v").valueJson)
    assertEquals(VariableDataType.BOOLEAN, readExecVar("bool_v").dataType)

    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "obj_v",
          dataType = VariableDataType.OBJECT,
          valueExpression = """{"sku":"A-100","qty":3}""",
        )
      )
    )
    assertEquals(VariableDataType.OBJECT, readExecVar("obj_v").dataType)

    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "arr_v",
          dataType = VariableDataType.ARRAY,
          valueExpression = """["alpha","beta"]""",
        )
      )
    )
    assertEquals(VariableDataType.ARRAY, readExecVar("arr_v").dataType)

    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "null_v",
          dataType = VariableDataType.NULL,
          valueExpression = "null",
        )
      )
    )
    assertEquals(VariableDataType.NULL, readExecVar("null_v").dataType)

    // 2. Valid template reference in SET
    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "summary_v",
          dataType = VariableDataType.STRING,
          valueExpression = "SKU={{obj_v.sku}} x {{obj_v.qty}} ({{arr_v[0]}})",
        )
      )
    )
    assertEquals("\"SKU=A-100 x 3 (alpha)\"", readExecVar("summary_v").valueJson)

    // 3. Invalid number, non-finite number, overflow number, invalid boolean, invalid JSON, shape mismatch
    assertFailedWith(
      AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "bad_num",
          dataType = VariableDataType.NUMBER,
          valueExpression = "not_a_number",
        )
      ),
    )
    assertFailedWith(
      AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "nan_num",
          dataType = VariableDataType.NUMBER,
          valueExpression = "NaN",
        )
      ),
    )
    assertFailedWith(
      AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "huge_num",
          dataType = VariableDataType.NUMBER,
          valueExpression = "9999999999999999999999",
        )
      ),
    )
    assertFailedWith(
      AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "bad_bool",
          dataType = VariableDataType.BOOLEAN,
          valueExpression = "yes",
        )
      ),
    )
    assertFailedWith(
      AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "bad_obj",
          dataType = VariableDataType.OBJECT,
          valueExpression = "[1,2,3]",
        )
      ),
    )
    assertFailedWith(
      AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "bad_arr",
          dataType = VariableDataType.ARRAY,
          valueExpression = """{"a":1}""",
        )
      ),
    )

    // 4. Sensitive variable name, sensitive literal value, and sensitive nested object key
    assertFailedWith(
      AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "user_password",
          dataType = VariableDataType.STRING,
          valueExpression = "abc",
        )
      ),
    )
    assertFailedWith(
      AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "safe_header",
          dataType = VariableDataType.STRING,
          valueExpression = "Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.secret",
        )
      ),
    )
    assertFailedWith(
      AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "safe_obj",
          dataType = VariableDataType.OBJECT,
          valueExpression = """{"user":{"api_key":"12345"}}""",
        )
      ),
    )

    // 5. Missing template reference & malformed/code-eval template reference
    assertFailedWith(
      AutomationFailureCategory.VARIABLE_NOT_FOUND,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "missing_ref",
          dataType = VariableDataType.STRING,
          valueExpression = "Val={{does_not_exist}}",
        )
      ),
    )
    assertFailedWith(
      AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "eval_ref",
          dataType = VariableDataType.STRING,
          valueExpression = "{{eval('1+1')}}",
        )
      ),
    )
  }

  @Test
  fun `INCREMENT handles positive negative and zero increments and rejects missing source non-numeric type mismatch and overflow`() = runBlocking {
    // 1. Missing source variable -> VARIABLE_NOT_FOUND
    assertFailedWith(
      AutomationFailureCategory.VARIABLE_NOT_FOUND,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.INCREMENT,
          variableName = "uninitialized_counter",
          dataType = VariableDataType.NUMBER,
          incrementBy = "1",
        )
      ),
    )

    // 2. Initialize counter = 10, then positive (+5.25), negative (-2.25), and zero (0) increments
    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "counter",
          dataType = VariableDataType.NUMBER,
          valueExpression = "10",
        )
      )
    )
    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.INCREMENT,
          variableName = "counter",
          dataType = VariableDataType.NUMBER,
          incrementBy = "5.25",
        )
      )
    )
    assertEquals("15.25", readExecVar("counter").valueJson)

    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.INCREMENT,
          variableName = "counter",
          dataType = VariableDataType.NUMBER,
          incrementBy = "-2.25",
        )
      )
    )
    assertEquals("13", readExecVar("counter").valueJson)

    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.INCREMENT,
          variableName = "counter",
          dataType = VariableDataType.NUMBER,
          incrementBy = "0",
        )
      )
    )
    assertEquals("13", readExecVar("counter").valueJson)

    // 3. Non-numeric source variable (even a STRING containing digits) -> VARIABLE_TYPE_MISMATCH
    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "str_digits",
          dataType = VariableDataType.STRING,
          valueExpression = "100",
        )
      )
    )
    assertFailedWith(
      AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.INCREMENT,
          variableName = "str_digits",
          dataType = VariableDataType.NUMBER,
          incrementBy = "1",
        )
      ),
    )

    // 4. Invalid increment string -> VARIABLE_TYPE_MISMATCH
    assertFailedWith(
      AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.INCREMENT,
          variableName = "counter",
          dataType = VariableDataType.NUMBER,
          incrementBy = "abc",
        )
      ),
    )

    // 5. BigDecimal overflow beyond MAX_SAFE_NUMERIC_MAGNITUDE (999_999_999_999) -> VARIABLE_TYPE_MISMATCH
    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "near_limit",
          dataType = VariableDataType.NUMBER,
          valueExpression = "900000000000",
        )
      )
    )
    assertFailedWith(
      AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.INCREMENT,
          variableName = "near_limit",
          dataType = VariableDataType.NUMBER,
          incrementBy = "200000000000",
        )
      ),
    )
  }

  @Test
  fun `COPY supports root nested object array element and null paths and blocks missing or sensitive sources`() = runBlocking {
    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "catalog",
          dataType = VariableDataType.OBJECT,
          valueExpression = """{"featured":{"title":"Pixel Stand","price":79},"tags":["fast","qi"],"note":null}""",
        )
      )
    )

    // 1. Valid root variable copy
    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.COPY,
          variableName = "catalog_copy",
          sourceVariablePath = "catalog",
        )
      )
    )
    assertEquals(VariableDataType.OBJECT, readExecVar("catalog_copy").dataType)

    // 2. Nested object path copy
    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.COPY,
          variableName = "feat_price",
          sourceVariablePath = "catalog.featured.price",
        )
      )
    )
    assertEquals("79", readExecVar("feat_price").valueJson)
    assertEquals(VariableDataType.NUMBER, readExecVar("feat_price").dataType)

    // 3. Array element path copy
    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.COPY,
          variableName = "first_tag",
          sourceVariablePath = "catalog.tags[0]",
        )
      )
    )
    assertEquals("\"fast\"", readExecVar("first_tag").valueJson)
    assertEquals(VariableDataType.STRING, readExecVar("first_tag").dataType)

    // 4. Null source value copy
    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.COPY,
          variableName = "copied_null",
          sourceVariablePath = "catalog.note",
        )
      )
    )
    assertEquals("null", readExecVar("copied_null").valueJson)
    assertEquals(VariableDataType.NULL, readExecVar("copied_null").dataType)

    // 5. Missing source path -> VARIABLE_NOT_FOUND
    assertFailedWith(
      AutomationFailureCategory.VARIABLE_NOT_FOUND,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.COPY,
          variableName = "missing_dest",
          sourceVariablePath = "catalog.featured.nonexistent",
        )
      ),
    )

    // 6. Sensitive source variable path -> SENSITIVE_FIELD_BLOCKED
    assertFailedWith(
      AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.COPY,
          variableName = "stolen_token",
          sourceVariablePath = "session.access_token",
        )
      ),
    )
  }

  @Test
  fun `workflow variable operations stay confined to EXECUTION scope and never overwrite profile or global USER_DEFINED variables`() = runBlocking {
    // Seed a profile-scoped USER_DEFINED variable and a global USER_DEFINED variable
    val createProfileVar = variableManager.createVariable(
      name = "discount_rate",
      valueJson = "10",
      dataType = VariableDataType.NUMBER,
      scope = VariableScope.USER_DEFINED,
      profileId = "p1",
    )
    assertTrue(createProfileVar is VariableResult.Success)

    val createGlobalVar = variableManager.createVariable(
      name = "site_region",
      valueJson = "\"US\"",
      dataType = VariableDataType.STRING,
      scope = VariableScope.USER_DEFINED,
      profileId = null,
    )
    assertTrue(createGlobalVar is VariableResult.Success)

    // Workflow execution sets and increments "discount_rate" and sets "site_region"
    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.INCREMENT,
          variableName = "discount_rate",
          dataType = VariableDataType.NUMBER,
          incrementBy = "15",
        )
      )
    )
    assertSucceeded(
      runVarOp(
        WorkflowVariableOperation(
          operation = WorkflowVariableOperationType.SET,
          variableName = "site_region",
          dataType = VariableDataType.STRING,
          valueExpression = "EU",
        )
      )
    )

    // Inside the active execution, the execution-scoped overrides are visible:
    val execDiscount = readExecVar("discount_rate")
    assertEquals(VariableScope.EXECUTION, execDiscount.scope)
    assertEquals("25", execDiscount.valueJson)

    val execRegion = readExecVar("site_region")
    assertEquals(VariableScope.EXECUTION, execRegion.scope)
    assertEquals("\"EU\"", execRegion.valueJson)

    // Clear execution-scoped variables (simulating execution end) and verify USER_DEFINED variables are untouched!
    variableManager.clearExecutionVariables(context.executionId)

    val persistedProfileVar = (variableManager.readVariable("discount_rate", executionId = null, profileId = "p1") as VariableResult.Success).value
    assertEquals(VariableScope.USER_DEFINED, persistedProfileVar.scope)
    assertEquals("10", persistedProfileVar.valueJson)

    val persistedGlobalVar = (variableManager.readVariable("site_region", executionId = null, profileId = null) as VariableResult.Success).value
    assertEquals(VariableScope.USER_DEFINED, persistedGlobalVar.scope)
    assertEquals("\"US\"", persistedGlobalVar.valueJson)
  }

  private suspend fun runVarOp(op: WorkflowVariableOperation): ActionStepOutcome {
    val action = RecordedActionRecord(
      id = "act_${op.variableName}",
      recordingId = context.recordingId,
      sequenceNumber = 1,
      actionType = RecordedActionType.SET_VARIABLE,
      description = "Var op ${op.operation}",
      payload = RecordedActionPayload(
        variableOperationJson = WorkflowSerializer.serializeVariableOperation(op)
      ),
      target = RecordedTargetMetadata(),
      timestampMillis = 1000L,
    )
    return executor.executeAction(
      action = action,
      context = context,
      port = port,
      config = AutomationExecutionConfig(),
      selectedCandidateIndex = null,
      confirmationGrant = null,
      actionResultsSnapshot = emptyList(),
      onDiagnostic = { _, _, _ -> },
    )
  }

  private suspend fun readExecVar(name: String) =
    (variableManager.readVariable(name, context.executionId, context.profileId) as VariableResult.Success).value

  private fun assertSucceeded(outcome: ActionStepOutcome) {
    assertTrue("Expected ActionStepOutcome.Succeeded but got $outcome", outcome is ActionStepOutcome.Succeeded)
  }

  private fun assertFailedWith(expectedCategory: AutomationFailureCategory, outcome: ActionStepOutcome) {
    assertTrue("Expected ActionStepOutcome.Failed but got $outcome", outcome is ActionStepOutcome.Failed)
    val failed = outcome as ActionStepOutcome.Failed
    assertEquals(expectedCategory, failed.failure.category)
  }

  private class NoOpWebViewPort : AutomationWebViewPort {
    override val profileId: String = "p1"
    override val tabId: String = "tab1"
    override val currentUrl: String = "https://shop.example.com"
    override val navigationGeneration: Long = 1L
    override val isDestroyed: Boolean = false
    override val isJavaScriptEnabled: Boolean = true
    override val webViewInstanceId: String = "wv_1"
    override val isLoading: Boolean = false
    override val supportsNativeTap: Boolean = false
    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) = onResult("null")
    override fun dispatchNativeTap(normalizedX: Float, normalizedY: Float, onResult: (Boolean) -> Unit) = onResult(false)
  }

  private class FakeDomInspector : DomInspector {
    override val inspectedTree: Flow<List<InspectedElement>> = MutableStateFlow(emptyList())
    override val sessionState: StateFlow<InspectorSessionState> = MutableStateFlow(InspectorSessionState())
    override val formDirtyState: StateFlow<FormDirtyState> = MutableStateFlow(FormDirtyState())
    override suspend fun inspectCurrentPage(filter: DomInspectionFilter): AppResult<List<InspectedElement>> = error("unused")
    override suspend fun inspectPage(mode: InspectionMode, filter: DomInspectionFilter, limits: InspectionLimits, forceRefresh: Boolean): AppResult<DomInspectionResult> = error("unused")
    override suspend fun inspectSingleElement(query: SingleElementQuery, limits: InspectionLimits): AppResult<InspectedElement> = error("unused")
    override suspend fun inspectElementAtNormalizedPoint(normalizedX: Float, normalizedY: Float, limits: InspectionLimits): AppResult<ElementSelectionResolution> = error("unused")
    override suspend fun inspectRelativeElement(nodeId: String, direction: RelativeNodeDirection, childIndex: Int, limits: InspectionLimits): AppResult<ElementSelectionResolution> = error("unused")
    override suspend fun probeSelectors(selectors: List<ElementSelector>, frameId: String?, framePath: List<String>, timeoutMillis: Long): AppResult<List<SelectorProbeEntry>> = error("unused")
    override suspend fun highlightElement(selector: ElementSelector): AppResult<Unit> = error("unused")
    override suspend fun highlightInspectedElement(element: InspectedElement): AppResult<Unit> = error("unused")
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
    override fun observeExecutionVariables(executionId: String): Flow<List<ExtractionVariableEntity>> =
      vars.map { list -> list.filter { it.executionId == executionId } }
    override suspend fun getExecutionVariables(executionId: String): List<ExtractionVariableEntity> =
      vars.value.filter { it.executionId == executionId }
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
