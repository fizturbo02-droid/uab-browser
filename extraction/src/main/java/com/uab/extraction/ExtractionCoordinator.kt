package com.uab.extraction

import com.uab.inspector.InspectionPortProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicReference

data class ExtractionSessionState(
  val isRunning: Boolean = false,
  val activeDefinitionId: String? = null,
  val activeDefinitionName: String? = null,
  val latestResult: ExtractionRunResult? = null,
  val latestPreview: FieldPreviewResult? = null,
  val statusMessage: String? = null,
  val errorMessage: String? = null,
)

/**
 * Coordinates manual on-demand extractions and live field previews against the currently active
 * browser tab, supporting cancellation and persisting completed/partial runs to Room.
 */
class ExtractionCoordinator(
  private val engine: DataExtractionEngine,
  private val repository: ExtractionRepository,
  private val portProvider: InspectionPortProvider,
) {
  private val _sessionState = MutableStateFlow(ExtractionSessionState())
  val sessionState: StateFlow<ExtractionSessionState> = _sessionState.asStateFlow()

  private val activeJobRef = AtomicReference<Job?>(null)

  suspend fun runManualExtraction(
    definition: ExtractionDefinition,
    profileId: String,
    tabId: String,
    config: ExtractionExecutionConfig = ExtractionExecutionConfig(),
  ): ExtractionRunResult = coroutineScope {
    val port = portProvider.getPort(profileId, tabId)
    if (port == null || port.isDestroyed) {
      val failed = ExtractionResultParser.failedRun(
        executionId = null,
        definition = definition,
        profileId = profileId,
        tabId = tabId,
        pageUrl = "",
        durationMillis = 0L,
        code = ExtractionErrorCode.WEBVIEW_DESTROYED,
        message = "No active WebView is attached for the selected profile and tab.",
      )
      _sessionState.update {
        it.copy(
          isRunning = false,
          latestResult = failed,
          errorMessage = failed.fieldErrors.firstOrNull()?.message,
        )
      }
      return@coroutineScope failed
    }

    _sessionState.update {
      it.copy(
        isRunning = true,
        activeDefinitionId = definition.id,
        activeDefinitionName = definition.name,
        statusMessage = "Extracting \"${definition.name}\"...",
        errorMessage = null,
      )
    }

    val currentJob = coroutineContext[Job]
    activeJobRef.set(currentJob)
    try {
      val result = engine.executeExtraction(
        definition = definition,
        port = port,
        profileId = profileId,
        tabId = tabId,
        executionId = null,
        config = config,
      )
      repository.saveRunResult(result)
      _sessionState.update {
        it.copy(
          isRunning = false,
          activeDefinitionId = null,
          activeDefinitionName = null,
          latestResult = result,
          statusMessage = when (result.status) {
            ExtractionRunStatus.COMPLETED -> "Extracted ${result.recordCount} record(s) from ${definition.name}."
            ExtractionRunStatus.PARTIALLY_COMPLETED -> "Partially extracted ${result.recordCount} record(s) with warnings."
            ExtractionRunStatus.FAILED -> "Extraction failed for ${definition.name}."
            ExtractionRunStatus.CANCELLED -> "Extraction cancelled."
          },
          errorMessage = if (result.status == ExtractionRunStatus.FAILED) {
            result.fieldErrors.firstOrNull()?.message ?: "Extraction failed."
          } else {
            null
          },
        )
      }
      result
    } catch (cancel: CancellationException) {
      val cancelled = ExtractionResultParser.failedRun(
        executionId = null,
        definition = definition,
        profileId = profileId,
        tabId = tabId,
        pageUrl = port.currentUrl,
        durationMillis = 0L,
        code = ExtractionErrorCode.CANCELLED,
        message = "Extraction was cancelled by user.",
        status = ExtractionRunStatus.CANCELLED,
      )
      _sessionState.update {
        it.copy(
          isRunning = false,
          activeDefinitionId = null,
          activeDefinitionName = null,
          latestResult = cancelled,
          statusMessage = "Extraction cancelled.",
          errorMessage = null,
        )
      }
      throw cancel
    } finally {
      activeJobRef.compareAndSet(currentJob, null)
    }
  }

  suspend fun previewFieldOnCurrentPage(
    field: ExtractionFieldDefinition,
    profileId: String,
    tabId: String,
    includeHidden: Boolean = false,
  ): FieldPreviewResult {
    val port = portProvider.getPort(profileId, tabId)
      ?: return FieldPreviewResult(
        fieldName = field.fieldName,
        matched = false,
        errorCode = ExtractionErrorCode.WEBVIEW_DESTROYED,
        errorMessage = "No active WebView is attached for preview.",
      )
    val preview = engine.previewField(
      field = field,
      port = port,
      profileId = profileId,
      tabId = tabId,
      includeHidden = includeHidden,
    )
    _sessionState.update { it.copy(latestPreview = preview) }
    return preview
  }

  fun cancelActiveExtraction() {
    activeJobRef.getAndSet(null)?.cancel()
    _sessionState.update {
      it.copy(
        isRunning = false,
        activeDefinitionId = null,
        activeDefinitionName = null,
        statusMessage = "Extraction cancelled.",
      )
    }
  }

  fun clearMessages() {
    _sessionState.update { it.copy(statusMessage = null, errorMessage = null) }
  }
}
