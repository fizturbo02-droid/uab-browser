package com.uab.workflow

import com.uab.diagnostics.DiagnosticEvent
import com.uab.diagnostics.DiagnosticSeverity
import com.uab.diagnostics.DiagnosticsLogger
import com.uab.diagnostics.SensitiveDataRedactor
import com.uab.extraction.ExtractionSanitizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class WorkflowDiagnosticEventType {
  WORKFLOW_CREATED,
  WORKFLOW_UPDATED,
  WORKFLOW_DELETED,
  WORKFLOW_DUPLICATED,
  WORKFLOW_IMPORTED,
  WORKFLOW_IMPORT_REJECTED,
  WORKFLOW_EXPORTED,
  WORKFLOW_VALIDATED,
  WORKFLOW_VALIDATION_FAILED,
  WORKFLOW_COMPILED,
  WORKFLOW_COMPILATION_FAILED,
  WORKFLOW_EXECUTION_PREPARED,
  WORKFLOW_EXECUTION_REJECTED_OUTDATED_REVISION,
  WORKFLOW_EXECUTION_STARTED,
  WORKFLOW_EXECUTION_COMPLETED,
}

data class WorkflowDiagnosticEntry(
  val id: Long,
  val eventType: WorkflowDiagnosticEventType,
  val workflowId: String? = null,
  val profileId: String? = null,
  val revision: Int? = null,
  val message: String,
  val isError: Boolean = false,
  val timestampMillis: Long = System.currentTimeMillis(),
)

/**
 * Bounded, redacted diagnostic logger for Milestone 8 workflow lifecycle, validation,
 * compilation, import/export, and execution handoff events.
 */
class WorkflowDiagnostics(
  private val diagnosticsLogger: DiagnosticsLogger? = null,
  private val maxEntries: Int = 200,
) {
  private val _events = MutableStateFlow<List<WorkflowDiagnosticEntry>>(emptyList())
  val events: StateFlow<List<WorkflowDiagnosticEntry>> = _events.asStateFlow()

  private var nextId = 1L

  suspend fun record(
    eventType: WorkflowDiagnosticEventType,
    workflowId: String? = null,
    profileId: String? = null,
    revision: Int? = null,
    message: String,
    isError: Boolean = false,
  ) {
    val safeMessage = SensitiveDataRedactor.redact(
      ExtractionSanitizer.sanitizeDiagnosticMessage(message)
    ).take(280)
    val entry = WorkflowDiagnosticEntry(
      id = nextId++,
      eventType = eventType,
      workflowId = workflowId,
      profileId = profileId,
      revision = revision,
      message = safeMessage,
      isError = isError,
    )
    synchronized(this) {
      val updated = (_events.value + entry).takeLast(maxEntries)
      _events.value = updated
    }
    diagnosticsLogger?.log(
      DiagnosticEvent(
        workflowId = workflowId,
        profileId = profileId,
        actionName = eventType.name,
        severity = if (isError) DiagnosticSeverity.ERROR else DiagnosticSeverity.INFO,
        status = eventType.name,
        errorDetails = if (isError) safeMessage else null,
      )
    )
  }

  fun clear() {
    synchronized(this) {
      _events.value = emptyList()
    }
  }
}
