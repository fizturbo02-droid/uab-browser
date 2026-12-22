package com.uab.scripting

import com.uab.core.AppResult
import com.uab.core.UabError
import com.uab.storage.entities.ScriptDefinitionEntity
import com.uab.storage.entities.ScriptRevisionEntity
import com.uab.storage.repository.ScriptPersistenceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.util.UUID

data class ScriptSandboxTestReport(
  val validationResult: ScriptStaticValidationResult,
  val runtimeOutcome: ScriptRuntimeOutcome?,
  val parsedInputs: Map<String, ScriptValue>,
)

interface ScriptRepository {
  fun observeAllScripts(): Flow<List<ScriptDefinition>>
  fun observeScriptsForProfile(profileId: String): Flow<List<ScriptDefinition>>
  suspend fun listAllScripts(): List<ScriptDefinition>
  suspend fun listScriptsForProfile(profileId: String): List<ScriptDefinition>
  suspend fun getScriptById(scriptId: String): ScriptDefinition?
  suspend fun saveScript(
    id: String? = null,
    name: String,
    description: String,
    profileId: String,
    sourceCode: String,
    inputParameters: List<String>,
    outputMappings: List<ScriptOutputMapping>,
  ): AppResult<ScriptDefinition>
  suspend fun deleteScript(scriptId: String): AppResult<Unit>
  suspend fun getRevisionsForScript(scriptId: String): List<ScriptRevisionSummary>
  fun validateSource(
    sourceCode: String,
    declaredInputParameters: Set<String> = emptySet(),
  ): ScriptStaticValidationResult
  suspend fun runIsolatedTest(
    sourceCode: String,
    inputJson: String,
    declaredInputParameters: Set<String> = emptySet(),
    maxExecutionMillis: Long = UabScriptLimits.MAX_EXECUTION_TIME_MILLIS,
  ): AppResult<ScriptSandboxTestReport>
  fun exportScriptToJson(script: ScriptDefinition): AppResult<String>
  suspend fun importScriptFromJson(
    rawJson: String,
    profileId: String,
  ): AppResult<ScriptDefinition>
}

class DefaultScriptRepository(
  private val persistenceRepository: ScriptPersistenceRepository,
  private val serializer: ScriptSerializer = ScriptSerializer(),
) : ScriptRepository {

  private val json = Json {
    ignoreUnknownKeys = true
    isLenient = false
  }

  override fun observeAllScripts(): Flow<List<ScriptDefinition>> =
    persistenceRepository.observeAllScripts().map { entities ->
      entities.map { it.toDomain() }
    }

  override fun observeScriptsForProfile(profileId: String): Flow<List<ScriptDefinition>> =
    persistenceRepository.observeScriptsForProfile(profileId).map { entities ->
      entities.map { it.toDomain() }
    }

  override suspend fun listAllScripts(): List<ScriptDefinition> =
    persistenceRepository.getAllScripts().map { it.toDomain() }

  override suspend fun listScriptsForProfile(profileId: String): List<ScriptDefinition> =
    persistenceRepository.getScriptsForProfile(profileId).map { it.toDomain() }

  override suspend fun getScriptById(scriptId: String): ScriptDefinition? =
    persistenceRepository.getScript(scriptId)?.toDomain()

  override suspend fun saveScript(
    id: String?,
    name: String,
    description: String,
    profileId: String,
    sourceCode: String,
    inputParameters: List<String>,
    outputMappings: List<ScriptOutputMapping>,
  ): AppResult<ScriptDefinition> {
    val cleanName = name.trim()
    if (cleanName.isEmpty() || cleanName.length > UabScriptLimits.MAX_NAME_LENGTH) {
      return AppResult.Failure(
        UabError.Validation("Script name must be between 1 and ${UabScriptLimits.MAX_NAME_LENGTH} characters.")
      )
    }
    val cleanDescription = description.trim()
    if (cleanDescription.length > UabScriptLimits.MAX_DESCRIPTION_LENGTH) {
      return AppResult.Failure(
        UabError.Validation("Script description cannot exceed ${UabScriptLimits.MAX_DESCRIPTION_LENGTH} characters.")
      )
    }
    if (UabScriptSecurityGuard.containsSensitiveToken(cleanName) != null ||
      UabScriptSecurityGuard.containsSensitiveToken(cleanDescription) != null
    ) {
      return AppResult.Failure(
        UabError.Validation("Script name or description contains prohibited sensitive/credential terms.")
      )
    }

    val cleanInputs = inputParameters.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    for (param in cleanInputs) {
      val err = UabScriptSecurityGuard.validateIdentifierName(param, "input parameter")
      if (err != null) {
        return AppResult.Failure(UabError.Validation(err.message))
      }
    }

    for (mapping in outputMappings) {
      val outErr = UabScriptSecurityGuard.validateIdentifierName(mapping.scriptOutputKey, "script output key")
      if (outErr != null) {
        return AppResult.Failure(UabError.Validation(outErr.message))
      }
      val targetErr = UabScriptSecurityGuard.validateIdentifierName(mapping.targetVariableName, "target variable name")
      if (targetErr != null) {
        return AppResult.Failure(UabError.Validation(targetErr.message))
      }
    }

    val validation = UabScriptValidator.validateSource(
      sourceCode = sourceCode,
      declaredInputs = cleanInputs,
    )
    if (!validation.isValid) {
      val firstErr = validation.errors.first()
      return AppResult.Failure(
        UabError.Validation(
          "Script validation failed (${firstErr.code} at line ${firstErr.line}, column ${firstErr.column}): ${firstErr.message}"
        )
      )
    }

    val now = System.currentTimeMillis()
    val existing = id?.let { persistenceRepository.getScript(it) }
    val newFingerprint = ScriptDefinition.computeSourceFingerprint(
      sourceCode = sourceCode,
      inputParameters = cleanInputs,
      outputMappings = outputMappings,
    )

    val scriptId = existing?.id ?: (id?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString())
    val nextRevision = if (existing == null) {
      1
    } else if (existing.sourceFingerprint != newFingerprint || existing.sourceCode != sourceCode) {
      existing.revision + 1
    } else {
      existing.revision
    }

    val domain = ScriptDefinition(
      id = scriptId,
      name = cleanName,
      description = cleanDescription,
      profileId = profileId,
      sourceCode = sourceCode,
      inputParameters = cleanInputs,
      outputMappings = outputMappings,
      schemaVersion = UabScriptVersion.CURRENT_SCHEMA_VERSION,
      revision = nextRevision,
      isValid = true,
      sourceFingerprint = newFingerprint,
      createdAtMillis = existing?.createdAtMillis ?: now,
      updatedAtMillis = now,
    )

    val recordNewRevision = existing == null || existing.revision != nextRevision
    val revisionEntity = if (recordNewRevision) {
      ScriptRevisionEntity(
        id = "$scriptId:rev:$nextRevision",
        scriptId = scriptId,
        revisionNumber = nextRevision,
        sourceCode = sourceCode,
        sourceFingerprint = newFingerprint,
        snapshotSummary = "Rev $nextRevision (${validation.astNodeCount} AST nodes, ${cleanInputs.size} inputs, ${outputMappings.size} outputs)",
        createdAtMillis = now,
      )
    } else {
      null
    }

    return runCatching {
      persistenceRepository.saveScript(
        definition = domain.toEntity(),
        revisionEntry = revisionEntity,
      )
      domain
    }.fold(
      onSuccess = { AppResult.Success(it) },
      onFailure = { e ->
        AppResult.Failure(UabError.Storage("Failed to save script '${domain.name}': ${e.message}", e))
      },
    )
  }

  override suspend fun deleteScript(scriptId: String): AppResult<Unit> =
    runCatching {
      persistenceRepository.deleteScript(scriptId)
    }.fold(
      onSuccess = { AppResult.Success(Unit) },
      onFailure = { e ->
        AppResult.Failure(UabError.Storage("Failed to delete script: ${e.message}", e))
      },
    )

  override suspend fun getRevisionsForScript(scriptId: String): List<ScriptRevisionSummary> =
    persistenceRepository.getRevisions(scriptId).map { rev ->
      ScriptRevisionSummary(
        id = rev.id,
        scriptId = rev.scriptId,
        revisionNumber = rev.revisionNumber,
        sourceCode = rev.sourceCode,
        sourceFingerprint = rev.sourceFingerprint,
        snapshotSummary = rev.snapshotSummary,
        createdAtMillis = rev.createdAtMillis,
      )
    }

  override fun validateSource(
    sourceCode: String,
    declaredInputParameters: Set<String>,
  ): ScriptStaticValidationResult =
    UabScriptValidator.validateSource(sourceCode, declaredInputParameters)

  override suspend fun runIsolatedTest(
    sourceCode: String,
    inputJson: String,
    declaredInputParameters: Set<String>,
    maxExecutionMillis: Long,
  ): AppResult<ScriptSandboxTestReport> {
    val parsedInputsResult = parseInputSnapshotJson(inputJson)
    if (parsedInputsResult is AppResult.Failure) {
      return parsedInputsResult
    }
    val parsedInputs = (parsedInputsResult as AppResult.Success).value
    val allInputNames = declaredInputParameters + parsedInputs.keys
    val validation = UabScriptValidator.validateSource(
      sourceCode = sourceCode,
      declaredInputs = allInputNames,
    )
    if (!validation.isValid) {
      return AppResult.Success(
        ScriptSandboxTestReport(
          validationResult = validation,
          runtimeOutcome = null,
          parsedInputs = parsedInputs,
        )
      )
    }

    val outcome = UabScriptInterpreter.execute(
      sourceCode = sourceCode,
      inputSnapshot = parsedInputs,
      maxExecutionMillis = maxExecutionMillis.coerceIn(1L, UabScriptLimits.MAX_EXECUTION_TIME_MILLIS),
    )

    return AppResult.Success(
      ScriptSandboxTestReport(
        validationResult = validation,
        runtimeOutcome = outcome,
        parsedInputs = parsedInputs,
      )
    )
  }

  override fun exportScriptToJson(script: ScriptDefinition): AppResult<String> =
    serializer.exportToJson(script)

  override suspend fun importScriptFromJson(
    rawJson: String,
    profileId: String,
  ): AppResult<ScriptDefinition> {
    val importedResult = serializer.importFromJson(
      rawJson = rawJson,
      targetProfileId = profileId,
      assignNewId = true,
    )
    if (importedResult is AppResult.Failure) {
      return importedResult
    }
    val imported = (importedResult as AppResult.Success).value
    return saveScript(
      id = imported.id,
      name = imported.name,
      description = imported.description,
      profileId = profileId,
      sourceCode = imported.sourceCode,
      inputParameters = imported.inputParameters,
      outputMappings = imported.outputMappings,
    )
  }

  fun parseInputSnapshotJson(rawJson: String): AppResult<Map<String, ScriptValue>> {
    val trimmed = rawJson.trim()
    if (trimmed.isEmpty() || trimmed == "{}") {
      return AppResult.Success(emptyMap())
    }
    if (UabScriptSecurityGuard.containsSensitiveToken(trimmed) != null) {
      return AppResult.Failure(
        UabError.Validation("Test input JSON rejected: contains sensitive or credential patterns.")
      )
    }
    val element = runCatching { json.parseToJsonElement(trimmed) }.getOrElse { e ->
      return AppResult.Failure(
        UabError.Validation("Test input must be a valid JSON object: ${e.message}")
      )
    }
    if (element !is JsonObject) {
      return AppResult.Failure(
        UabError.Validation("Test input JSON root must be a JSON object mapping variable names to values.")
      )
    }
    if (element.size > UabScriptLimits.MAX_VARIABLES) {
      return AppResult.Failure(
        UabError.Validation("Test input variable count exceeds limit (${UabScriptLimits.MAX_VARIABLES}).")
      )
    }
    val result = LinkedHashMap<String, ScriptValue>(element.size)
    for ((key, jsonVal) in element.entries) {
      val keyErr = UabScriptSecurityGuard.validateIdentifierName(key, "test input variable")
      if (keyErr != null) {
        return AppResult.Failure(UabError.Validation(keyErr.message))
      }
      val scriptVal = ScriptValue.fromJsonElement(jsonVal).getOrElse { e ->
        return AppResult.Failure(UabError.Validation("Invalid value for input '$key': ${e.message}"))
      }
      val valErr = UabScriptSecurityGuard.validateRuntimeValue(scriptVal)
      if (valErr != null) {
        return AppResult.Failure(UabError.Validation("Input '$key' rejected: ${valErr.message}"))
      }
      result[key] = scriptVal
    }
    return AppResult.Success(result)
  }

  private fun ScriptDefinitionEntity.toDomain(): ScriptDefinition =
    ScriptDefinition(
      id = id,
      name = name,
      description = description,
      profileId = profileId,
      sourceCode = sourceCode,
      inputParameters = serializer.deserializeInputParameters(inputParametersJson),
      outputMappings = serializer.deserializeOutputMappings(outputMappingsJson),
      schemaVersion = schemaVersion,
      revision = revision,
      isValid = isValid,
      sourceFingerprint = sourceFingerprint,
      createdAtMillis = createdAtMillis,
      updatedAtMillis = updatedAtMillis,
    )

  private fun ScriptDefinition.toEntity(): ScriptDefinitionEntity =
    ScriptDefinitionEntity(
      id = id,
      name = name,
      description = description,
      profileId = profileId,
      sourceCode = sourceCode,
      inputParametersJson = serializer.serializeInputParameters(inputParameters),
      outputMappingsJson = serializer.serializeOutputMappings(outputMappings),
      schemaVersion = schemaVersion,
      revision = revision,
      isValid = isValid,
      sourceFingerprint = sourceFingerprint,
      createdAtMillis = createdAtMillis,
      updatedAtMillis = updatedAtMillis,
    )

  companion object {
    val STARTER_PRICE_FILTER_SCRIPT = """
      // Transform extracted product prices and calculate discount eligibility
      let rawPrices = prices
      let threshold = 100
      let qualifying = []
      let runningTotal = 0

      for item in rawPrices {
        let numPrice = toNumber(replace(trim(toString(item)), "$", ""))
        if (numPrice <= threshold) {
          qualifying = append(qualifying, numPrice)
          runningTotal = runningTotal + numPrice
        }
      }

      setOutput("qualifyingPrices", qualifying)
      setOutput("qualifyingCount", count(qualifying))
      setOutput("qualifyingTotal", round(runningTotal, 2))
      setOutput("isEligible", count(qualifying) > 0)
      return runningTotal
    """.trimIndent()

    val STARTER_SAMPLE_INPUT_JSON = """
      {
        "prices": ["$45.50", "$129.99", "$19.25", "$89.00"]
      }
    """.trimIndent()
  }
}
