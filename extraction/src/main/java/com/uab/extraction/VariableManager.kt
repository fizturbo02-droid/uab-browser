package com.uab.extraction

import com.uab.storage.entities.ExtractionVariableEntity
import com.uab.storage.repository.ExtractionPersistenceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/**
 * Manages execution-scoped, extraction-result-scoped, and user-defined variables with:
 * - Strict identifier validation and sensitive-data rejection (including inside nested objects/arrays)
 * - Strict isolation between concurrent/sequential executions and profiles
 * - Full CRUD + EXISTS + LIST operations backed by Room persistence
 * - Automatic cleanup of execution-scoped variables when an execution completes or is deleted
 */
class VariableManager(
  private val persistence: ExtractionPersistenceRepository,
) {
  private val json = Json {
    isLenient = false
    encodeDefaults = true
  }

  fun observeUserDefinedVariables(profileId: String?): Flow<List<UabVariable>> =
    persistence.observeUserDefinedVariables(profileId).map { list -> list.map { it.toDomain() } }

  fun observeAllUserDefinedVariables(): Flow<List<UabVariable>> =
    persistence.observeAllUserDefinedVariables().map { list -> list.map { it.toDomain() } }

  fun observeExecutionVariables(executionId: String): Flow<List<UabVariable>> =
    persistence.observeExecutionVariables(executionId).map { list -> list.map { it.toDomain() } }

  suspend fun createVariable(
    name: String,
    valueJson: String,
    dataType: VariableDataType? = null,
    scope: VariableScope,
    executionId: String? = null,
    profileId: String? = null,
    source: String = "user",
    description: String = "",
  ): VariableResult<UabVariable> {
    val validated = validateAndPrepare(
      name = name,
      valueJson = valueJson,
      explicitType = dataType,
      scope = scope,
      executionId = executionId,
    )
    if (validated is VariableResult.Failure) return validated
    val prepared = (validated as VariableResult.Success).value

    val existing = findExisting(prepared.name, scope, executionId, profileId)
    if (existing != null) {
      return VariableResult.Failure(
        code = VariableErrorCode.DUPLICATE_VARIABLE,
        message = "Variable '${prepared.name}' already exists in ${scope.displayName} scope.",
        variablePath = prepared.name,
      )
    }

    val now = System.currentTimeMillis()
    val entity = ExtractionVariableEntity(
      id = UUID.randomUUID().toString(),
      executionId = if (scope.isTemporaryExecutionScoped) executionId else null,
      profileId = profileId?.takeIf { it.isNotBlank() },
      name = prepared.name,
      dataType = prepared.dataType.name,
      valueJson = prepared.normalizedJson,
      scope = scope.name,
      source = source.ifBlank { "user" },
      description = ExtractionSanitizer.sanitizeDiagnosticMessage(description).take(200),
      createdAtMillis = now,
      updatedAtMillis = now,
    )
    persistence.upsertVariable(entity)
    return VariableResult.Success(entity.toDomain())
  }

  /**
   * Creates or overwrites an execution/extraction-scoped variable during automation playback.
   */
  suspend fun setExecutionVariable(
    executionId: String,
    profileId: String,
    name: String,
    valueJson: String,
    scope: VariableScope = VariableScope.EXTRACTION_RESULT,
    source: String = "extraction",
    description: String = "",
  ): VariableResult<UabVariable> {
    if (!scope.isTemporaryExecutionScoped) {
      return VariableResult.Failure(
        code = VariableErrorCode.SCOPE_VIOLATION,
        message = "setExecutionVariable requires EXECUTION or EXTRACTION_RESULT scope.",
        variablePath = name,
      )
    }
    val validated = validateAndPrepare(
      name = name,
      valueJson = valueJson,
      explicitType = null,
      scope = scope,
      executionId = executionId,
    )
    if (validated is VariableResult.Failure) return validated
    val prepared = (validated as VariableResult.Success).value

    val existing = persistence.getExecutionVariableByName(executionId, prepared.name)
    val now = System.currentTimeMillis()
    val entity = ExtractionVariableEntity(
      id = existing?.id ?: UUID.randomUUID().toString(),
      executionId = executionId,
      profileId = profileId,
      name = prepared.name,
      dataType = prepared.dataType.name,
      valueJson = prepared.normalizedJson,
      scope = scope.name,
      source = source,
      description = ExtractionSanitizer.sanitizeDiagnosticMessage(description).take(200),
      createdAtMillis = existing?.createdAtMillis ?: now,
      updatedAtMillis = now,
    )
    persistence.upsertVariable(entity)
    return VariableResult.Success(entity.toDomain())
  }

  fun validateCandidateValue(
    name: String,
    valueJson: String,
    scope: VariableScope,
    executionId: String? = null,
  ): VariableResult<Unit> {
    return when (
      val res = validateAndPrepare(
        name = name,
        valueJson = valueJson,
        explicitType = null,
        scope = scope,
        executionId = executionId,
      )
    ) {
      is VariableResult.Failure -> res
      is VariableResult.Success -> VariableResult.Success(Unit)
    }
  }

  suspend fun setPersistentVariable(
    profileId: String,
    name: String,
    valueJson: String,
    source: String = "script",
    description: String = "",
  ): VariableResult<UabVariable> {
    val validated = validateAndPrepare(
      name = name,
      valueJson = valueJson,
      explicitType = null,
      scope = VariableScope.USER_DEFINED,
      executionId = null,
    )
    if (validated is VariableResult.Failure) return validated
    val prepared = (validated as VariableResult.Success).value

    val cleanProfileId = profileId.takeIf { it.isNotBlank() }
    val existing = persistence.getUserDefinedVariableByName(prepared.name, cleanProfileId)
    val now = System.currentTimeMillis()
    val entity = ExtractionVariableEntity(
      id = existing?.id ?: UUID.randomUUID().toString(),
      executionId = null,
      profileId = cleanProfileId,
      name = prepared.name,
      dataType = prepared.dataType.name,
      valueJson = prepared.normalizedJson,
      scope = VariableScope.USER_DEFINED.name,
      source = source.ifBlank { "script" },
      description = ExtractionSanitizer.sanitizeDiagnosticMessage(description).take(200),
      createdAtMillis = existing?.createdAtMillis ?: now,
      updatedAtMillis = now,
    )
    persistence.upsertVariable(entity)
    return VariableResult.Success(entity.toDomain())
  }

  suspend fun updateVariable(
    variableId: String,
    name: String,
    valueJson: String,
    dataType: VariableDataType? = null,
    scope: VariableScope,
    executionId: String? = null,
    profileId: String? = null,
    description: String = "",
  ): VariableResult<UabVariable> {
    val validated = validateAndPrepare(
      name = name,
      valueJson = valueJson,
      explicitType = dataType,
      scope = scope,
      executionId = executionId,
    )
    if (validated is VariableResult.Failure) return validated
    val prepared = (validated as VariableResult.Success).value

    val existingByName = findExisting(prepared.name, scope, executionId, profileId)
    if (existingByName != null && existingByName.id != variableId) {
      return VariableResult.Failure(
        code = VariableErrorCode.DUPLICATE_VARIABLE,
        message = "Another variable named '${prepared.name}' already exists in ${scope.displayName} scope.",
        variablePath = prepared.name,
      )
    }

    val now = System.currentTimeMillis()
    val entity = ExtractionVariableEntity(
      id = variableId,
      executionId = if (scope.isTemporaryExecutionScoped) executionId else null,
      profileId = profileId?.takeIf { it.isNotBlank() },
      name = prepared.name,
      dataType = prepared.dataType.name,
      valueJson = prepared.normalizedJson,
      scope = scope.name,
      source = existingByName?.source ?: "user",
      description = ExtractionSanitizer.sanitizeDiagnosticMessage(description).take(200),
      createdAtMillis = existingByName?.createdAtMillis ?: now,
      updatedAtMillis = now,
    )
    persistence.upsertVariable(entity)
    return VariableResult.Success(entity.toDomain())
  }

  suspend fun readVariable(
    name: String,
    executionId: String? = null,
    profileId: String? = null,
  ): VariableResult<UabVariable> {
    val trimmed = name.trim()
    if (trimmed.isBlank()) {
      return VariableResult.Failure(
        code = VariableErrorCode.INVALID_NAME,
        message = "Variable name cannot be blank.",
      )
    }
    if (!executionId.isNullOrBlank()) {
      persistence.getExecutionVariableByName(executionId, trimmed)?.let { entity ->
        if (entity.profileId == null || profileId == null || entity.profileId == profileId) {
          return VariableResult.Success(entity.toDomain())
        }
      }
    }
    // Check profile-scoped user-defined variable first, then global user-defined variable
    if (!profileId.isNullOrBlank()) {
      persistence.getUserDefinedVariableByName(trimmed, profileId)?.let {
        return VariableResult.Success(it.toDomain())
      }
    }
    persistence.getUserDefinedVariableByName(trimmed, null)?.let {
      return VariableResult.Success(it.toDomain())
    }
    return VariableResult.Failure(
      code = VariableErrorCode.VARIABLE_NOT_FOUND,
      message = "Variable '$trimmed' was not found.",
      variablePath = trimmed,
    )
  }

  suspend fun variableExists(
    name: String,
    executionId: String? = null,
    profileId: String? = null,
  ): Boolean = readVariable(name, executionId, profileId) is VariableResult.Success

  suspend fun listVariables(
    executionId: String? = null,
    profileId: String? = null,
  ): List<UabVariable> {
    val merged = linkedMapOf<String, UabVariable>()
    // 1. Global + profile-scoped USER_DEFINED variables (profile-specific wins over global)
    val userVars = persistence.getUserDefinedVariables(profileId).map { it.toDomain() }
    userVars.filter { it.profileId == null }.forEach { merged[it.name] = it }
    userVars.filter { it.profileId != null && it.profileId == profileId }.forEach { merged[it.name] = it }

    // 2. Execution-scoped variables strictly for the requested executionId + profileId
    if (!executionId.isNullOrBlank()) {
      persistence.getExecutionVariables(executionId)
        .map { it.toDomain() }
        .filter { it.profileId == null || profileId == null || it.profileId == profileId }
        .forEach { merged[it.name] = it }
    }
    return merged.values.sortedBy { it.name }
  }

  suspend fun resolveVariablesMap(
    executionId: String? = null,
    profileId: String? = null,
  ): Map<String, UabVariable> = listVariables(executionId = executionId, profileId = profileId).associateBy { it.name }

  suspend fun deleteVariable(variableId: String) {
    persistence.deleteVariable(variableId)
  }

  suspend fun clearExecutionVariables(executionId: String) {
    if (executionId.isNotBlank()) {
      persistence.deleteVariablesForExecution(executionId)
    }
  }

  suspend fun resolvePath(
    path: String,
    executionId: String? = null,
    profileId: String? = null,
  ): VariableResult<JsonElement> {
    val vars = listVariables(executionId = executionId, profileId = profileId).associateBy { it.name }
    return VariableResolver.resolveElement(path, vars)
  }

  suspend fun interpolateTemplate(
    template: String,
    executionId: String? = null,
    profileId: String? = null,
  ): VariableResult<String> {
    if (!VariableResolver.containsTemplateReference(template)) {
      return VariableResult.Success(template)
    }
    val vars = listVariables(executionId = executionId, profileId = profileId).associateBy { it.name }
    return VariableResolver.interpolateScalarTemplate(template, vars)
  }

  private suspend fun findExisting(
    name: String,
    scope: VariableScope,
    executionId: String?,
    profileId: String?,
  ): ExtractionVariableEntity? = if (scope.isTemporaryExecutionScoped) {
    if (executionId.isNullOrBlank()) null
    else persistence.getExecutionVariableByName(executionId, name)
  } else {
    persistence.getUserDefinedVariableByName(name, profileId?.takeIf { it.isNotBlank() })
  }

  private data class PreparedVariable(
    val name: String,
    val dataType: VariableDataType,
    val normalizedJson: String,
  )

  private fun validateAndPrepare(
    name: String,
    valueJson: String,
    explicitType: VariableDataType?,
    scope: VariableScope,
    executionId: String?,
  ): VariableResult<PreparedVariable> {
    val trimmedName = name.trim()
    if (!ExtractionSchemaValidator.VALID_IDENTIFIER_REGEX.matches(trimmedName)) {
      return VariableResult.Failure(
        code = VariableErrorCode.INVALID_NAME,
        message = "Variable name '$name' must start with a letter or underscore and contain only letters, digits, and underscores.",
        variablePath = name,
      )
    }
    if (scope.isTemporaryExecutionScoped && executionId.isNullOrBlank()) {
      return VariableResult.Failure(
        code = VariableErrorCode.SCOPE_VIOLATION,
        message = "${scope.displayName} variables must be bound to an executionId.",
        variablePath = trimmedName,
      )
    }

    val nameSafety = ExtractionSanitizer.checkValueSafety(value = null, variableOrFieldName = trimmedName)
    if (nameSafety.isSensitive) {
      return VariableResult.Failure(
        code = VariableErrorCode.SENSITIVE_VALUE_REJECTED,
        message = nameSafety.reason ?: "Variable name '$trimmedName' is blocked by sensitive-data policy.",
        variablePath = trimmedName,
      )
    }

    val parsedElement = parseValueElement(valueJson, explicitType)
      ?: return VariableResult.Failure(
        code = VariableErrorCode.INVALID_JSON_VALUE,
        message = "Value for variable '$trimmedName' is not valid for type ${explicitType?.displayName ?: "JSON"}.",
        variablePath = trimmedName,
      )

    val inferredType = VariableResolver.inferDataType(parsedElement)
    if (explicitType != null && explicitType != inferredType) {
      return VariableResult.Failure(
        code = VariableErrorCode.VARIABLE_TYPE_MISMATCH,
        message = "Variable '$trimmedName' expected ${explicitType.displayName} but received ${inferredType.displayName}.",
        variablePath = trimmedName,
      )
    }

    val recursiveSafety = inspectJsonElementSafety(parsedElement, trimmedName)
    if (recursiveSafety != null) {
      return VariableResult.Failure(
        code = VariableErrorCode.SENSITIVE_VALUE_REJECTED,
        message = recursiveSafety,
        variablePath = trimmedName,
      )
    }

    return VariableResult.Success(
      PreparedVariable(
        name = trimmedName,
        dataType = explicitType ?: inferredType,
        normalizedJson = json.encodeToString(JsonElement.serializer(), parsedElement),
      )
    )
  }

  private fun parseValueElement(raw: String, explicitType: VariableDataType?): JsonElement? {
    val trimmed = raw.trim()
    if (explicitType == VariableDataType.STRING) {
      // Allow both raw plain string and quoted JSON string when STRING is explicitly chosen
      val parsed = runCatching { json.parseToJsonElement(trimmed) }.getOrNull()
      return if (parsed is JsonPrimitive && parsed.isString) parsed else JsonPrimitive(raw)
    }
    if (explicitType == VariableDataType.NULL) {
      return if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) JsonNull else null
    }
    val parsed = runCatching { json.parseToJsonElement(trimmed) }.getOrNull()
    if (parsed != null) return parsed
    return if (explicitType == null) JsonPrimitive(raw) else null
  }

  private fun inspectJsonElementSafety(element: JsonElement, keyHint: String?): String? = when (element) {
    is JsonNull -> null
    is JsonPrimitive -> {
      val check = ExtractionSanitizer.checkValueSafety(
        value = element.content,
        variableOrFieldName = keyHint,
      )
      if (check.isSensitive) check.reason ?: "Sensitive value rejected." else null
    }
    is JsonObject -> {
      for ((k, v) in element.entries) {
        val keyCheck = ExtractionSanitizer.checkValueSafety(value = null, variableOrFieldName = k)
        if (keyCheck.isSensitive) return keyCheck.reason ?: "Sensitive object key '$k' rejected."
        inspectJsonElementSafety(v, k)?.let { return it }
      }
      null
    }
    is JsonArray -> {
      for (item in element) {
        inspectJsonElementSafety(item, keyHint)?.let { return it }
      }
      null
    }
  }

  private fun ExtractionVariableEntity.toDomain(): UabVariable = UabVariable(
    id = id,
    name = name,
    dataType = VariableDataType.entries.firstOrNull { it.name == dataType } ?: VariableDataType.STRING,
    valueJson = valueJson,
    scope = VariableScope.entries.firstOrNull { it.name == scope } ?: VariableScope.USER_DEFINED,
    executionId = executionId,
    profileId = profileId,
    source = source,
    description = description,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
  )
}
