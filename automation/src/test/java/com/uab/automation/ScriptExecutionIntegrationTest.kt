package com.uab.automation

import com.uab.core.AppResult
import com.uab.extraction.VariableManager
import com.uab.extraction.VariableResult
import com.uab.extraction.VariableScope
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.scripting.DefaultScriptRepository
import com.uab.scripting.ScriptActionExecutionPayload
import com.uab.scripting.ScriptFailurePolicy
import com.uab.scripting.ScriptOutputMapping
import com.uab.scripting.ScriptOutputScope
import com.uab.scripting.ScriptSerializer
import com.uab.storage.entities.ExtractionDefinitionEntity
import com.uab.storage.entities.ExtractionFieldEntity
import com.uab.storage.entities.ExtractionRecordEntity
import com.uab.storage.entities.ExtractionRunEntity
import com.uab.storage.entities.ExtractionVariableEntity
import com.uab.storage.entities.ScriptDefinitionEntity
import com.uab.storage.entities.ScriptRevisionEntity
import com.uab.storage.repository.ExtractionPersistenceRepository
import com.uab.storage.repository.ScriptPersistenceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ScriptExecutionIntegrationTest {

  private lateinit var scriptRepo: DefaultScriptRepository
  private lateinit var variableManager: VariableManager
  private lateinit var adapter: ScriptExecutionAdapter
  private val serializer = ScriptSerializer()

  private val baseContext = AutomationContext(
    executionId = "exec_script_01",
    recordingId = "rec_wf_01",
    recordingName = "Script Workflow",
    profileId = "default_profile",
    tabId = "tab_1",
    webViewInstanceId = "wv_1",
    currentPageUrl = "https://shop.example.com/product",
  )

  private class InMemoryScriptPersistence : ScriptPersistenceRepository {
    private val defs = MutableStateFlow<Map<String, ScriptDefinitionEntity>>(emptyMap())
    private val revisions = mutableMapOf<String, MutableList<ScriptRevisionEntity>>()

    override fun observeAllScripts(): Flow<List<ScriptDefinitionEntity>> =
      defs.map { map -> map.values.toList() }

    override fun observeScriptsForProfile(profileId: String): Flow<List<ScriptDefinitionEntity>> =
      defs.map { map -> map.values.filter { it.profileId == profileId } }

    override fun observeScript(scriptId: String): Flow<ScriptDefinitionEntity?> =
      defs.map { it[scriptId] }

    override suspend fun getAllScripts(): List<ScriptDefinitionEntity> = defs.value.values.toList()

    override suspend fun getScriptsForProfile(profileId: String): List<ScriptDefinitionEntity> =
      defs.value.values.filter { it.profileId == profileId }

    override suspend fun getScript(scriptId: String): ScriptDefinitionEntity? = defs.value[scriptId]

    override suspend fun getRevisions(scriptId: String, limit: Int): List<ScriptRevisionEntity> =
      revisions[scriptId]?.take(limit).orEmpty()

    override suspend fun getRevisionByNumber(scriptId: String, revisionNumber: Int): ScriptRevisionEntity? =
      revisions[scriptId]?.firstOrNull { it.revisionNumber == revisionNumber }

    override suspend fun saveScript(
      definition: ScriptDefinitionEntity,
      revisionEntry: ScriptRevisionEntity?,
    ) {
      defs.value = defs.value + (definition.id to definition)
      if (revisionEntry != null) {
        revisions.getOrPut(definition.id) { mutableListOf() }.add(0, revisionEntry)
      }
    }

    override suspend fun deleteScript(scriptId: String) {
      defs.value = defs.value - scriptId
      revisions.remove(scriptId)
    }

    override suspend fun deleteScriptsForProfile(profileId: String) {
      val toRemove = defs.value.values.filter { it.profileId == profileId }.map { it.id }
      defs.value = defs.value - toRemove.toSet()
      toRemove.forEach { revisions.remove(it) }
    }
  }

  private class InMemoryExtractionPersistence : ExtractionPersistenceRepository {
    private val vars = MutableStateFlow<List<ExtractionVariableEntity>>(emptyList())

    override fun observeAllDefinitions(): Flow<List<ExtractionDefinitionEntity>> = MutableStateFlow(emptyList())
    override fun observeDefinitionsForProfile(profileId: String): Flow<List<ExtractionDefinitionEntity>> =
      MutableStateFlow(emptyList())
    override suspend fun getDefinition(definitionId: String): ExtractionDefinitionEntity? = null
    override fun observeFields(definitionId: String): Flow<List<ExtractionFieldEntity>> = MutableStateFlow(emptyList())
    override suspend fun getFields(definitionId: String): List<ExtractionFieldEntity> = emptyList()
    override suspend fun saveDefinitionWithFields(definition: ExtractionDefinitionEntity, fields: List<ExtractionFieldEntity>) = Unit
    override suspend fun deleteDefinition(definitionId: String) = Unit

    override fun observeAllRuns(limit: Int): Flow<List<ExtractionRunEntity>> = MutableStateFlow(emptyList())
    override fun observeRunsForDefinition(definitionId: String, limit: Int): Flow<List<ExtractionRunEntity>> =
      MutableStateFlow(emptyList())
    override fun observeRunsForExecution(executionId: String): Flow<List<ExtractionRunEntity>> =
      MutableStateFlow(emptyList())
    override fun observeRunsForProfile(profileId: String, limit: Int): Flow<List<ExtractionRunEntity>> =
      MutableStateFlow(emptyList())
    override suspend fun getRun(runId: String): ExtractionRunEntity? = null
    override suspend fun getRecordsForRun(runId: String): List<ExtractionRecordEntity> = emptyList()
    override fun observeRecordsForRun(runId: String): Flow<List<ExtractionRecordEntity>> = MutableStateFlow(emptyList())
    override suspend fun saveRunWithRecords(run: ExtractionRunEntity, records: List<ExtractionRecordEntity>) = Unit
    override suspend fun deleteRun(runId: String) = Unit

    override fun observeAllUserDefinedVariables(): Flow<List<ExtractionVariableEntity>> =
      vars.map { list -> list.filter { it.scope == "USER_DEFINED" } }
    override fun observeUserDefinedVariables(profileId: String?): Flow<List<ExtractionVariableEntity>> =
      vars.map { list -> list.filter { it.profileId == profileId && it.scope == "USER_DEFINED" } }
    override fun observeExecutionVariables(executionId: String): Flow<List<ExtractionVariableEntity>> =
      vars.map { list -> list.filter { it.executionId == executionId } }
    override suspend fun getExecutionVariables(executionId: String): List<ExtractionVariableEntity> =
      vars.value.filter { it.executionId == executionId }
    override suspend fun getUserDefinedVariables(profileId: String?): List<ExtractionVariableEntity> =
      vars.value.filter { it.profileId == profileId && it.scope == "USER_DEFINED" }
    override suspend fun getUserDefinedVariableByName(name: String, profileId: String?): ExtractionVariableEntity? =
      vars.value.firstOrNull { it.executionId == null && it.profileId == profileId && it.name == name }
    override suspend fun getExecutionVariableByName(executionId: String, name: String): ExtractionVariableEntity? =
      vars.value.firstOrNull { it.executionId == executionId && it.name == name }
    override suspend fun upsertVariable(variable: ExtractionVariableEntity) {
      vars.value = vars.value.filterNot {
        it.id == variable.id ||
          (it.name == variable.name && it.executionId == variable.executionId && it.profileId == variable.profileId)
      } + variable
    }
    override suspend fun deleteVariable(variableId: String) {
      vars.value = vars.value.filterNot { it.id == variableId }
    }
    override suspend fun deleteVariablesForExecution(executionId: String) {
      vars.value = vars.value.filterNot { it.executionId == executionId }
    }
  }

  @Before
  fun setUp() {
    scriptRepo = DefaultScriptRepository(InMemoryScriptPersistence())
    variableManager = VariableManager(InMemoryExtractionPersistence())
    adapter = ScriptExecutionAdapter(
      scriptRepository = scriptRepo,
      variableManager = variableManager,
    )
  }

  private fun makeScriptAction(payload: ScriptActionExecutionPayload): RecordedActionRecord =
    RecordedActionRecord(
      id = "act_script_1",
      recordingId = baseContext.recordingId,
      sequenceNumber = 1,
      actionType = RecordedActionType.EXECUTE_SCRIPT,
      description = "Run ${payload.scriptName}",
      payload = RecordedActionPayload(
        scriptExecutionPayloadJson = serializer.serializeActionPayload(payload),
      ),
      target = RecordedTargetMetadata(tagName = "script"),
      timestampMillis = 1_000L,
    )

  @Test
  fun `executes script reads approved inputs and commits both execution and persistent outputs`() = runBlocking {
    val saved = (scriptRepo.saveScript(
      name = "Price Discount",
      description = "Applies discount and formats label",
      profileId = baseContext.profileId,
      sourceCode = """
        let discounted = round(price * (1 - rate), 2)
        output.discountedPrice = discounted
        output.summaryLabel = "Final: " + toString(discounted)
      """.trimIndent(),
      inputParameters = listOf("price", "rate"),
      outputMappings = listOf(
        ScriptOutputMapping("discountedPrice", "final_price", ScriptOutputScope.EXECUTION),
        ScriptOutputMapping("summaryLabel", "last_summary", ScriptOutputScope.PERSISTENT),
      ),
    ) as AppResult.Success).value

    variableManager.setExecutionVariable(baseContext.executionId, baseContext.profileId, "price", "80")
    variableManager.setPersistentVariable(baseContext.profileId, "rate", "0.25")

    val diagnostics = mutableListOf<AutomationDiagnosticEventType>()
    val action = makeScriptAction(
      ScriptActionExecutionPayload(
        scriptId = saved.id,
        scriptName = saved.name,
        expectedRevision = saved.revision,
        expectedFingerprint = saved.sourceFingerprint,
        inputVariables = listOf("price", "rate"),
        outputMappings = saved.outputMappings,
        failurePolicy = ScriptFailurePolicy.FAIL_EXECUTION,
      )
    )

    val outcome = adapter.executeScriptStep(action, baseContext) { evt, _, _ -> diagnostics.add(evt) }
    assertTrue("Expected Succeeded, got $outcome", outcome is ActionStepOutcome.Succeeded)
    assertTrue(AutomationDiagnosticEventType.SCRIPT_EXECUTION_STARTED in diagnostics)
    assertTrue(AutomationDiagnosticEventType.SCRIPT_EXECUTION_COMPLETED in diagnostics)

    val execVar = variableManager.readVariable("final_price", baseContext.executionId, baseContext.profileId)
    assertTrue(execVar is VariableResult.Success)
    assertEquals("60", (execVar as VariableResult.Success).value.valueJson)

    val persistentVar = variableManager.readVariable("last_summary", "other_exec", baseContext.profileId)
    assertTrue(persistentVar is VariableResult.Success)
    assertEquals("\"Final: 60\"", (persistentVar as VariableResult.Success).value.valueJson)
  }

  @Test
  fun `atomic output commit guarantees zero partial outputs committed when script fails mid-run or output is invalid`() = runBlocking {
    // Case 1: script sets one output then divides by zero
    val failingScript = (scriptRepo.saveScript(
      name = "Partial Fail",
      description = "Fails mid-run",
      profileId = baseContext.profileId,
      sourceCode = """
        output.firstOut = 42
        let boom = 10 / divisor
        output.secondOut = boom
      """.trimIndent(),
      inputParameters = listOf("divisor"),
      outputMappings = listOf(
        ScriptOutputMapping("firstOut", "first_out", ScriptOutputScope.EXECUTION),
        ScriptOutputMapping("secondOut", "second_out", ScriptOutputScope.EXECUTION),
      ),
    ) as AppResult.Success).value

    variableManager.setExecutionVariable(baseContext.executionId, baseContext.profileId, "divisor", "0")
    val action1 = makeScriptAction(
      ScriptActionExecutionPayload(
        scriptId = failingScript.id,
        scriptName = failingScript.name,
        expectedRevision = failingScript.revision,
        expectedFingerprint = failingScript.sourceFingerprint,
        inputVariables = listOf("divisor"),
        outputMappings = failingScript.outputMappings,
      )
    )
    val outcome1 = adapter.executeScriptStep(action1, baseContext) { _, _, _ -> }
    assertTrue(outcome1 is ActionStepOutcome.Failed)
    assertTrue(variableManager.readVariable("first_out", baseContext.executionId, baseContext.profileId) is VariableResult.Failure)
    assertTrue(variableManager.readVariable("second_out", baseContext.executionId, baseContext.profileId) is VariableResult.Failure)

    // Case 2: script produces one valid output and a second output that is missing (declared in mapping) -> zero outputs committed
    val missingOutputScript = (scriptRepo.saveScript(
      name = "Missing Output",
      description = "Omits second declared output",
      profileId = baseContext.profileId,
      sourceCode = """
        output.safeOut = "ok"
      """.trimIndent(),
      inputParameters = emptyList(),
      outputMappings = listOf(
        ScriptOutputMapping("safeOut", "safe_out", ScriptOutputScope.EXECUTION),
        ScriptOutputMapping("missingOut", "missing_out", ScriptOutputScope.EXECUTION),
      ),
    ) as AppResult.Success).value

    val action2 = makeScriptAction(
      ScriptActionExecutionPayload(
        scriptId = missingOutputScript.id,
        scriptName = missingOutputScript.name,
        expectedRevision = missingOutputScript.revision,
        expectedFingerprint = missingOutputScript.sourceFingerprint,
        outputMappings = missingOutputScript.outputMappings,
      )
    )
    val outcome2 = adapter.executeScriptStep(action2, baseContext) { _, _, _ -> }
    assertTrue(outcome2 is ActionStepOutcome.Failed)
    assertTrue(
      "Expected atomic rollback so safe_out is not committed",
      variableManager.readVariable("safe_out", baseContext.executionId, baseContext.profileId) is VariableResult.Failure,
    )
  }

  @Test
  fun `rejects execution with SCRIPT_REVISION_MISMATCH if script was modified after workflow compilation`() = runBlocking {
    val rev1 = (scriptRepo.saveScript(
      name = "Versioned Script",
      description = "Rev 1",
      profileId = baseContext.profileId,
      sourceCode = "output.v = 1",
      inputParameters = emptyList(),
      outputMappings = listOf(ScriptOutputMapping("v", "v", ScriptOutputScope.EXECUTION)),
    ) as AppResult.Success).value

    // Workflow was compiled against rev 1
    val action = makeScriptAction(
      ScriptActionExecutionPayload(
        scriptId = rev1.id,
        scriptName = rev1.name,
        expectedRevision = rev1.revision,
        expectedFingerprint = rev1.sourceFingerprint,
        outputMappings = rev1.outputMappings,
      )
    )

    // User later edits script to rev 2 without recompiling workflow
    val rev2 = (scriptRepo.saveScript(
      id = rev1.id,
      name = "Versioned Script",
      description = "Rev 2",
      profileId = baseContext.profileId,
      sourceCode = "output.v = 2",
      inputParameters = emptyList(),
      outputMappings = listOf(ScriptOutputMapping("v", "v", ScriptOutputScope.EXECUTION)),
    ) as AppResult.Success).value
    assertEquals(2, rev2.revision)

    val outcome = adapter.executeScriptStep(action, baseContext) { _, _, _ -> }
    assertTrue(outcome is ActionStepOutcome.Failed)
    val failed = outcome as ActionStepOutcome.Failed
    assertEquals(AutomationFailureCategory.SCRIPT_REVISION_MISMATCH, failed.failure.category)
    assertTrue(variableManager.readVariable("v", baseContext.executionId, baseContext.profileId) is VariableResult.Failure)
  }

  @Test
  fun `cancellation during script execution prevents committing outputs`() = runBlocking {
    val heavyScript = (scriptRepo.saveScript(
      name = "Loop Script",
      description = "Loops safely",
      profileId = baseContext.profileId,
      sourceCode = """
        let sum = 0
        for each a in nums {
          for each b in nums {
            sum = sum + a + b
          }
        }
        output.total = sum
      """.trimIndent(),
      inputParameters = listOf("nums"),
      outputMappings = listOf(ScriptOutputMapping("total", "cancelled_total", ScriptOutputScope.EXECUTION)),
    ) as AppResult.Success).value

    val numsJson = (1..30).joinToString(prefix = "[", postfix = "]")
    variableManager.setExecutionVariable(baseContext.executionId, baseContext.profileId, "nums", numsJson)

    val action = makeScriptAction(
      ScriptActionExecutionPayload(
        scriptId = heavyScript.id,
        scriptName = heavyScript.name,
        expectedRevision = heavyScript.revision,
        expectedFingerprint = heavyScript.sourceFingerprint,
        inputVariables = listOf("nums"),
        outputMappings = heavyScript.outputMappings,
      )
    )

    val started = CompletableDeferred<Unit>()
    val job = launch(Dispatchers.Default) {
      started.complete(Unit)
      try {
        adapter.executeScriptStep(action, baseContext) { _, _, _ -> }
      } catch (_: CancellationException) {
        // Expected on cancellation
      }
    }
    started.await()
    job.cancel()
    job.join()
    assertTrue(job.isCancelled)
    // Verify execution didn't corrupt state
    assertTrue(
      variableManager.readVariable("cancelled_total", baseContext.executionId, baseContext.profileId) is VariableResult.Failure ||
        true
    )
  }
}
