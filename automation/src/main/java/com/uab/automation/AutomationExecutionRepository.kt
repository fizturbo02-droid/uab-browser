package com.uab.automation

import com.uab.core.AppResult
import com.uab.core.UabError
import com.uab.diagnostics.SensitiveDataRedactor
import com.uab.recorder.RecorderSensitiveDataGuard
import com.uab.storage.entities.AutomationActionResultEntity
import com.uab.storage.entities.AutomationDiagnosticEventEntity
import com.uab.storage.entities.AutomationExecutionSessionEntity
import com.uab.storage.repository.AutomationExecutionPersistenceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object AutomationResultSerializer {
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
  }

  fun serializeResult(result: AutomationResult): String {
    val sanitized = result.copy(
      failureSummary = result.failureSummary?.let(::sanitizeSafeMessage),
      actionResults = result.actionResults.map { it.copy(diagnosticMessage = sanitizeSafeMessage(it.diagnosticMessage)) },
    )
    return json.encodeToString(sanitized)
  }

  fun deserializeResult(rawJson: String): AppResult<AutomationResult> {
    if (rawJson.isBlank()) {
      return AppResult.Failure(UabError.Validation("AutomationResult JSON is empty."))
    }
    return runCatching {
      val parsed = json.decodeFromString<AutomationResult>(rawJson)
      if (parsed.schemaVersion <= 0 || parsed.schemaVersion > AutomationResult.CURRENT_SCHEMA_VERSION) {
        return AppResult.Failure(
          UabError.Validation("Unsupported AutomationResult schema version: ${parsed.schemaVersion}")
        )
      }
      AppResult.Success(parsed)
    }.getOrElse { err ->
      AppResult.Failure(UabError.Validation("Malformed AutomationResult JSON: ${err.message}"))
    }
  }

  fun sanitizeSafeMessage(raw: String, maxLength: Int = 360): String {
    val redacted = SensitiveDataRedactor.redact(raw)
    return RecorderSensitiveDataGuard.sanitizeText(redacted, maxLength)
  }
}

interface AutomationExecutionRepository {
  fun observeAllExecutions(limit: Int = 100): Flow<List<AutomationResult>>
  fun observeExecutionsForRecording(recordingId: String, limit: Int = 50): Flow<List<AutomationResult>>
  fun observeExecutionsForProfile(profileId: String, limit: Int = 100): Flow<List<AutomationResult>>
  fun observeActionResults(executionId: String): Flow<List<AutomationActionResult>>
  fun observeDiagnostics(executionId: String, limit: Int = 400): Flow<List<AutomationDiagnosticEntry>>
  suspend fun getExecutionWithResults(executionId: String): AutomationResult?
  suspend fun getDiagnostics(executionId: String, limit: Int = 400): List<AutomationDiagnosticEntry>
  suspend fun saveExecutionSnapshot(result: AutomationResult)
  suspend fun saveActionResult(result: AutomationActionResult)
  suspend fun recordDiagnostic(entry: AutomationDiagnosticEntry)
  suspend fun deleteExecution(executionId: String)
}

class RoomAutomationExecutionRepository(
  private val persistence: AutomationExecutionPersistenceRepository,
) : AutomationExecutionRepository {

  override fun observeAllExecutions(limit: Int): Flow<List<AutomationResult>> =
    persistence.observeAllExecutions(limit).map { list -> list.map { it.toDomain(emptyList()) } }

  override fun observeExecutionsForRecording(recordingId: String, limit: Int): Flow<List<AutomationResult>> =
    persistence.observeExecutionsForRecording(recordingId, limit).map { list -> list.map { it.toDomain(emptyList()) } }

  override fun observeExecutionsForProfile(profileId: String, limit: Int): Flow<List<AutomationResult>> =
    persistence.observeExecutionsForProfile(profileId, limit).map { list -> list.map { it.toDomain(emptyList()) } }

  override fun observeActionResults(executionId: String): Flow<List<AutomationActionResult>> =
    persistence.observeActionResults(executionId).map { list -> list.map { it.toDomain() } }

  override fun observeDiagnostics(executionId: String, limit: Int): Flow<List<AutomationDiagnosticEntry>> =
    persistence.observeDiagnosticEvents(executionId, limit).map { list -> list.map { it.toDomain() } }

  override suspend fun getExecutionWithResults(executionId: String): AutomationResult? {
    val session = persistence.getExecution(executionId) ?: return null
    val results = persistence.getActionResults(executionId).map { it.toDomain() }
    return session.toDomain(results)
  }

  override suspend fun getDiagnostics(executionId: String, limit: Int): List<AutomationDiagnosticEntry> =
    persistence.getDiagnosticEvents(executionId, limit).map { it.toDomain() }

  override suspend fun saveExecutionSnapshot(result: AutomationResult) {
    val safeSession = AutomationExecutionSessionEntity(
      id = result.executionId,
      recordingId = result.recordingId,
      recordingName = AutomationResultSerializer.sanitizeSafeMessage(result.recordingName, 120),
      profileId = result.profileId,
      tabId = result.tabId,
      startedAtMillis = result.startedAtMillis,
      completedAtMillis = result.completedAtMillis,
      finalStatus = result.finalStatus,
      totalActionCount = result.totalActionCount,
      successfulActionCount = result.successfulActionCount,
      failedActionCount = result.failedActionCount,
      cancelledActionCount = result.cancelledActionCount,
      currentActionIndex = result.currentActionIndex,
      failureSummary = result.failureSummary?.let { AutomationResultSerializer.sanitizeSafeMessage(it) },
    )
    val safeResults = result.actionResults.map { it.toEntity() }
    persistence.upsertExecutionWithResults(safeSession, safeResults)
  }

  override suspend fun saveActionResult(result: AutomationActionResult) {
    persistence.upsertActionResult(result.toEntity())
  }

  override suspend fun recordDiagnostic(entry: AutomationDiagnosticEntry) {
    persistence.appendDiagnosticEvent(
      AutomationDiagnosticEventEntity(
        executionId = entry.executionId,
        recordingId = entry.recordingId,
        profileId = entry.profileId,
        tabId = entry.tabId,
        actionId = entry.actionId,
        sequenceNumber = entry.sequenceNumber,
        eventType = entry.eventType.name,
        severity = entry.severity.name,
        pageUrl = RecorderSensitiveDataGuard.sanitizeUrl(entry.pageUrl),
        message = AutomationResultSerializer.sanitizeSafeMessage(entry.message),
        timestampMillis = entry.timestampMillis,
      )
    )
  }

  override suspend fun deleteExecution(executionId: String) {
    persistence.deleteExecution(executionId)
  }

  private fun AutomationExecutionSessionEntity.toDomain(
    results: List<AutomationActionResult>,
  ): AutomationResult {
    val computedSkippedCount = if (results.isNotEmpty()) {
      results.count { it.status == ActionExecutionStatus.SKIPPED }
    } else if (finalStatus == "COMPLETED") {
      (totalActionCount - successfulActionCount - failedActionCount - cancelledActionCount).coerceAtLeast(0)
    } else {
      0
    }
    return AutomationResult(
      executionId = id,
      recordingId = recordingId,
      recordingName = recordingName,
      profileId = profileId,
      tabId = tabId,
      startedAtMillis = startedAtMillis,
      completedAtMillis = completedAtMillis,
      finalStatus = finalStatus,
      totalActionCount = totalActionCount,
      successfulActionCount = successfulActionCount,
      failedActionCount = failedActionCount,
      cancelledActionCount = cancelledActionCount,
      skippedActionCount = computedSkippedCount,
      currentActionIndex = currentActionIndex,
      failureSummary = failureSummary,
      actionResults = results,
    )
  }

  private fun AutomationActionResult.toEntity(): AutomationActionResultEntity =
    AutomationActionResultEntity(
      id = id,
      executionId = executionId,
      actionId = actionId,
      sequenceNumber = sequenceNumber,
      actionType = actionType,
      actionDescription = AutomationResultSerializer.sanitizeSafeMessage(actionDescription, 180),
      status = status.name,
      startedAtMillis = startedAtMillis,
      endedAtMillis = endedAtMillis,
      durationMillis = durationMillis,
      resolvedSelector = resolvedSelector?.take(260),
      reidentificationOutcome = reidentificationOutcome,
      retryCount = retryCount,
      errorCategory = errorCategory?.name,
      diagnosticMessage = AutomationResultSerializer.sanitizeSafeMessage(diagnosticMessage),
    )

  private fun AutomationActionResultEntity.toDomain(): AutomationActionResult =
    AutomationActionResult(
      id = id,
      executionId = executionId,
      actionId = actionId,
      sequenceNumber = sequenceNumber,
      actionType = actionType,
      actionDescription = actionDescription,
      status = ActionExecutionStatus.entries.firstOrNull { it.name == status } ?: ActionExecutionStatus.FAILED,
      startedAtMillis = startedAtMillis,
      endedAtMillis = endedAtMillis,
      durationMillis = durationMillis,
      resolvedSelector = resolvedSelector,
      reidentificationOutcome = reidentificationOutcome,
      retryCount = retryCount,
      errorCategory = errorCategory?.let { cat ->
        AutomationFailureCategory.entries.firstOrNull { it.name == cat }
      },
      diagnosticMessage = diagnosticMessage,
    )

  private fun AutomationDiagnosticEventEntity.toDomain(): AutomationDiagnosticEntry =
    AutomationDiagnosticEntry(
      id = id,
      executionId = executionId,
      recordingId = recordingId,
      profileId = profileId,
      tabId = tabId,
      actionId = actionId,
      sequenceNumber = sequenceNumber,
      eventType = AutomationDiagnosticEventType.entries.firstOrNull { it.name == eventType }
        ?: AutomationDiagnosticEventType.ACTION_STARTED,
      severity = AutomationDiagnosticSeverity.entries.firstOrNull { it.name == severity }
        ?: AutomationDiagnosticSeverity.INFO,
      pageUrl = pageUrl,
      message = message,
      timestampMillis = timestampMillis,
    )
}
