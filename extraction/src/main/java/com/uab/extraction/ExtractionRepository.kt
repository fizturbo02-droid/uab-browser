package com.uab.extraction

import com.uab.core.AppResult
import com.uab.core.UabError
import com.uab.recorder.SerializedSelector
import com.uab.storage.entities.ExtractionDefinitionEntity
import com.uab.storage.entities.ExtractionFieldEntity
import com.uab.storage.entities.ExtractionRecordEntity
import com.uab.storage.entities.ExtractionRunEntity
import com.uab.storage.repository.ExtractionPersistenceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Domain repository mapping between Milestone 6 extraction models and Room entities.
 */
class ExtractionRepository(
  private val persistence: ExtractionPersistenceRepository,
) {
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = false
  }

  fun observeDefinitions(profileId: String? = null): Flow<List<ExtractionDefinition>> {
    val flow = if (profileId.isNullOrBlank()) {
      persistence.observeAllDefinitions()
    } else {
      persistence.observeDefinitionsForProfile(profileId)
    }
    return flow.map { defs ->
      defs.map { entity ->
        val fields = persistence.getFields(entity.id)
        entity.toDomain(fields)
      }
    }
  }

  fun observeRecentRuns(profileId: String? = null, limit: Int = 100): Flow<List<ExtractionRunResult>> {
    val flow = if (profileId.isNullOrBlank()) {
      persistence.observeAllRuns(limit)
    } else {
      persistence.observeRunsForProfile(profileId, limit)
    }
    return flow.map { runs -> runs.map { it.toDomain(emptyList()) } }
  }

  fun observeRunsForExecution(executionId: String): Flow<List<ExtractionRunResult>> =
    persistence.observeRunsForExecution(executionId).map { runs ->
      runs.map { entity ->
        val records = persistence.getRecordsForRun(entity.id)
        entity.toDomain(records)
      }
    }

  suspend fun getDefinition(definitionId: String): ExtractionDefinition? {
    val entity = persistence.getDefinition(definitionId) ?: return null
    val fields = persistence.getFields(definitionId)
    return entity.toDomain(fields)
  }

  suspend fun saveDefinition(definition: ExtractionDefinition): AppResult<ExtractionDefinition> {
    val report = ExtractionSchemaValidator.validate(definition)
    if (!report.isValid) {
      return AppResult.Failure(
        UabError.Validation(report.issues.joinToString("; ") { it.message })
      )
    }
    val now = System.currentTimeMillis()
    val normalized = definition.copy(
      id = definition.id.ifBlank { UUID.randomUUID().toString() },
      name = definition.name.trim(),
      description = ExtractionSanitizer.sanitizeDiagnosticMessage(definition.description),
      targetDomain = definition.targetDomain.trim().lowercase(),
      targetUrlPattern = definition.targetUrlPattern.trim(),
      outputVariableName = definition.outputVariableName.trim(),
      updatedAtMillis = now,
      fields = definition.fields.mapIndexed { idx, f ->
        f.copy(
          id = f.id.ifBlank { UUID.randomUUID().toString() },
          fieldName = f.fieldName.trim(),
          label = f.label.trim(),
          orderIndex = idx,
        )
      },
    )

    val defEntity = ExtractionDefinitionEntity(
      id = normalized.id,
      name = normalized.name,
      description = normalized.description,
      schemaVersion = normalized.schemaVersion,
      profileId = normalized.profileId?.takeIf { it.isNotBlank() },
      targetUrlPattern = normalized.targetUrlPattern,
      targetDomain = normalized.targetDomain,
      isCollection = normalized.isCollection,
      collectionConfigJson = normalized.collectionConfig?.let { json.encodeToString(it) },
      failurePolicy = normalized.failurePolicy.name,
      outputVariableName = normalized.outputVariableName,
      createdAtMillis = normalized.createdAtMillis,
      updatedAtMillis = normalized.updatedAtMillis,
    )
    val fieldEntities = normalized.fields.mapIndexed { idx, field ->
      ExtractionFieldEntity(
        id = field.id,
        definitionId = normalized.id,
        orderIndex = idx,
        fieldName = field.fieldName,
        label = field.label,
        dataType = field.dataType.name,
        extractionMethod = field.extractionMethod.name,
        attributeOrPropertyName = field.attributeOrPropertyName?.takeIf { it.isNotBlank() },
        targetSelectorJson = field.targetSelector?.let { json.encodeToString(it) } ?: "{}",
        alternativeSelectorsJson = json.encodeToString(field.alternativeSelectors),
        isRequired = field.isRequired,
        defaultValueJson = field.defaultValueJson?.takeIf { it.isNotBlank() },
        normalizationRulesJson = json.encodeToString(field.normalizationRules),
        validationRulesJson = json.encodeToString(field.validationRules),
      )
    }
    persistence.saveDefinitionWithFields(defEntity, fieldEntities)
    return AppResult.Success(normalized)
  }

  suspend fun deleteDefinition(definitionId: String) {
    persistence.deleteDefinition(definitionId)
  }

  suspend fun saveRunResult(result: ExtractionRunResult) {
    val runEntity = ExtractionRunEntity(
      id = result.id,
      executionId = result.executionId,
      definitionId = result.definitionId,
      definitionName = result.definitionName,
      profileId = result.profileId,
      tabId = result.tabId,
      sourcePageUrl = ExtractionSanitizer.sanitizeUrl(result.sourcePageUrl),
      status = result.status.name,
      recordCount = result.recordCount,
      isPartialResult = result.isPartialResult,
      durationMillis = result.durationMillis,
      extractedDataJson = result.structuredDataJson,
      fieldErrorsJson = json.encodeToString(result.fieldErrors),
      warningsJson = json.encodeToString(result.warnings),
      createdAtMillis = result.createdAtMillis,
    )
    val errorRecordIndices = result.fieldErrors.mapNotNull { it.recordIndex }.toSet()
    val recordEntities = result.recordsJson.mapIndexed { idx, recordJson ->
      ExtractionRecordEntity(
        id = "${result.id}_rec_$idx",
        runId = result.id,
        recordIndex = idx,
        recordJson = recordJson,
        hasFieldErrors = idx in errorRecordIndices,
      )
    }
    persistence.saveRunWithRecords(runEntity, recordEntities)
  }

  suspend fun getRunResult(runId: String): ExtractionRunResult? {
    val run = persistence.getRun(runId) ?: return null
    val records = persistence.getRecordsForRun(runId)
    return run.toDomain(records)
  }

  suspend fun deleteRun(runId: String) {
    persistence.deleteRun(runId)
  }

  private fun ExtractionDefinitionEntity.toDomain(
    fieldEntities: List<ExtractionFieldEntity>,
  ): ExtractionDefinition = ExtractionDefinition(
    id = id,
    name = name,
    description = description,
    schemaVersion = schemaVersion,
    profileId = profileId,
    targetUrlPattern = targetUrlPattern,
    targetDomain = targetDomain,
    isCollection = isCollection,
    collectionConfig = collectionConfigJson?.takeIf { it.isNotBlank() }?.let { raw ->
      runCatching { json.decodeFromString<CollectionExtractionConfig>(raw) }.getOrNull()
    },
    failurePolicy = ExtractionFailurePolicy.entries.firstOrNull { it.name == failurePolicy }
      ?: ExtractionFailurePolicy.FAIL_EXECUTION,
    outputVariableName = outputVariableName,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
    fields = fieldEntities.sortedBy { it.orderIndex }.map { it.toDomain() },
  )

  private fun ExtractionFieldEntity.toDomain(): ExtractionFieldDefinition = ExtractionFieldDefinition(
    id = id,
    fieldName = fieldName,
    label = label,
    dataType = ExtractionDataType.entries.firstOrNull { it.name == dataType } ?: ExtractionDataType.STRING,
    extractionMethod = ExtractionMethod.entries.firstOrNull { it.name == extractionMethod }
      ?: ExtractionMethod.TEXT_CONTENT,
    attributeOrPropertyName = attributeOrPropertyName,
    targetSelector = targetSelectorJson.takeIf { it.isNotBlank() && it != "{}" }?.let { raw ->
      runCatching { json.decodeFromString<SerializedSelector>(raw) }.getOrNull()
    },
    alternativeSelectors = runCatching {
      json.decodeFromString<List<SerializedSelector>>(alternativeSelectorsJson)
    }.getOrDefault(emptyList()),
    isRequired = isRequired,
    defaultValueJson = defaultValueJson,
    normalizationRules = runCatching {
      json.decodeFromString<TextNormalizationRules>(normalizationRulesJson)
    }.getOrDefault(TextNormalizationRules()),
    validationRules = runCatching {
      json.decodeFromString<FieldValidationRules>(validationRulesJson)
    }.getOrDefault(FieldValidationRules()),
    orderIndex = orderIndex,
  )

  private fun ExtractionRunEntity.toDomain(
    records: List<ExtractionRecordEntity>,
  ): ExtractionRunResult = ExtractionRunResult(
    id = id,
    executionId = executionId,
    definitionId = definitionId,
    definitionName = definitionName,
    profileId = profileId,
    tabId = tabId,
    sourcePageUrl = sourcePageUrl,
    status = ExtractionRunStatus.entries.firstOrNull { it.name == status } ?: ExtractionRunStatus.FAILED,
    isCollection = extractedDataJson.trimStart().startsWith("["),
    recordCount = recordCount,
    isPartialResult = isPartialResult,
    durationMillis = durationMillis,
    structuredDataJson = extractedDataJson,
    recordsJson = records.sortedBy { it.recordIndex }.map { it.recordJson },
    fieldErrors = runCatching {
      json.decodeFromString<List<ExtractionFieldError>>(fieldErrorsJson)
    }.getOrDefault(emptyList()),
    warnings = runCatching {
      json.decodeFromString<List<ExtractionWarning>>(warningsJson)
    }.getOrDefault(emptyList()),
    createdAtMillis = createdAtMillis,
  )
}
