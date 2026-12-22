package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.uab.automation.AutomationActionResult
import com.uab.automation.AutomationDiagnosticEntry
import com.uab.automation.AutomationExecutionConfig
import com.uab.automation.AutomationExecutionCoordinator
import com.uab.automation.AutomationExecutionRepository
import com.uab.automation.AutomationExecutionState
import com.uab.automation.AutomationResult
import com.uab.automation.RecordingExecutionValidationReport
import com.uab.browser.BrowserEngine
import com.uab.core.AppResult
import com.uab.storage.repository.SettingsRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AutomationUiState(
  val executionState: AutomationExecutionState = AutomationExecutionState(),
  val activeProfileId: String = "",
  val activeTabId: String? = null,
  val activePageUrl: String = "",
  val isValidatingPreRun: Boolean = false,
  val preRunValidationReport: RecordingExecutionValidationReport? = null,
  val executionHistory: List<AutomationResult> = emptyList(),
  val selectedHistoryExecution: AutomationResult? = null,
  val selectedHistoryActionResults: List<AutomationActionResult> = emptyList(),
  val selectedHistoryDiagnostics: List<AutomationDiagnosticEntry> = emptyList(),
  val inspectedLiveActionResult: AutomationActionResult? = null,
  val uiFeedbackMessage: String? = null,
  val uiErrorMessage: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class AutomationViewModel(
  private val coordinator: AutomationExecutionCoordinator,
  private val executionRepository: AutomationExecutionRepository,
  private val browserEngine: BrowserEngine,
  private val settingsRepository: SettingsRepository? = null,
) : ViewModel() {

  private val _isValidatingPreRun = MutableStateFlow(false)
  private val _preRunValidationReport = MutableStateFlow<RecordingExecutionValidationReport?>(null)
  private val _selectedHistoryId = MutableStateFlow<String?>(null)
  private val _inspectedLiveActionResult = MutableStateFlow<AutomationActionResult?>(null)
  private val _feedbackMessage = MutableStateFlow<String?>(null)
  private val _errorMessage = MutableStateFlow<String?>(null)

  private val allHistoryFlow = executionRepository.observeAllExecutions(limit = 100)

  private val selectedHistoryResultsFlow = _selectedHistoryId.flatMapLatest { id ->
    if (id.isNullOrBlank()) flowOf(emptyList()) else executionRepository.observeActionResults(id)
  }

  private val selectedHistoryDiagnosticsFlow = _selectedHistoryId.flatMapLatest { id ->
    if (id.isNullOrBlank()) flowOf(emptyList()) else executionRepository.observeDiagnostics(id, limit = 400)
  }

  private data class PreRunAndFeedbackSlice(
    val isValidating: Boolean,
    val report: RecordingExecutionValidationReport?,
    val inspectedLive: AutomationActionResult?,
    val feedback: String?,
    val error: String?,
  )

  private val preRunSliceFlow = combine(
    _isValidatingPreRun,
    _preRunValidationReport,
    _inspectedLiveActionResult,
    _feedbackMessage,
    _errorMessage,
  ) { validating, report, liveResult, fb, err ->
    PreRunAndFeedbackSlice(validating, report, liveResult, fb, err)
  }

  private data class HistorySlice(
    val allHistory: List<AutomationResult>,
    val selectedId: String?,
    val selectedResults: List<AutomationActionResult>,
    val selectedDiagnostics: List<AutomationDiagnosticEntry>,
  )

  private val historySliceFlow = combine(
    allHistoryFlow,
    _selectedHistoryId,
    selectedHistoryResultsFlow,
    selectedHistoryDiagnosticsFlow,
  ) { all, id, results, diags ->
    HistorySlice(all, id, results, diags)
  }

  val uiState: StateFlow<AutomationUiState> = combine(
    coordinator.executionState,
    browserEngine.activeProfileId,
    browserEngine.activeTab,
    preRunSliceFlow,
    historySliceFlow,
  ) { execState, profileId, activeTab, preRun, history ->
    val selectedExec = history.selectedId?.let { id ->
      history.allHistory.firstOrNull { it.executionId == id }
    }
    AutomationUiState(
      executionState = execState,
      activeProfileId = profileId,
      activeTabId = activeTab?.id,
      activePageUrl = activeTab?.url.orEmpty(),
      isValidatingPreRun = preRun.isValidating,
      preRunValidationReport = preRun.report,
      executionHistory = history.allHistory,
      selectedHistoryExecution = selectedExec,
      selectedHistoryActionResults = history.selectedResults,
      selectedHistoryDiagnostics = history.selectedDiagnostics,
      inspectedLiveActionResult = preRun.inspectedLive,
      uiFeedbackMessage = preRun.feedback,
      uiErrorMessage = preRun.error,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5_000L),
    initialValue = AutomationUiState(),
  )

  fun prepareExecutionForRecording(recordingId: String) {
    clearMessages()
    _isValidatingPreRun.value = true
    viewModelScope.launch {
      val profileId = browserEngine.activeProfileId.value
      val tabId = browserEngine.activeTab.value?.id
      val report = coordinator.validateRecording(
        recordingId = recordingId,
        profileId = profileId,
        tabId = tabId,
      )
      _preRunValidationReport.value = report
      _isValidatingPreRun.value = false
    }
  }

  fun dismissPreRunDialog() {
    _preRunValidationReport.value = null
  }

  fun confirmAndStartExecution(
    config: AutomationExecutionConfig = AutomationExecutionConfig(),
    onStartedNavigateToBrowser: (() -> Unit)? = null,
  ) {
    val report = _preRunValidationReport.value ?: return
    if (!report.isValid) {
      _errorMessage.value = report.blockingIssues.firstOrNull()?.message ?: "Recording failed validation."
      return
    }
    val tabId = report.tabId ?: browserEngine.activeTab.value?.id
    if (tabId.isNullOrBlank()) {
      _errorMessage.value = "No active browser tab available."
      return
    }
    _preRunValidationReport.value = null
    clearMessages()
    viewModelScope.launch {
      val smartEnabled = settingsRepository?.getSettingsForProfile(report.profileId)?.smartElementRecognition
        ?: config.smartRecognition.enabled
      val effectiveConfig = config.copy(
        smartRecognition = config.smartRecognition.copy(enabled = smartEnabled),
      )
      when (
        val res = coordinator.startRecordingExecution(
          recordingId = report.recordingId,
          profileId = report.profileId,
          tabId = tabId,
          config = effectiveConfig,
        )
      ) {
        is AppResult.Success -> {
          _feedbackMessage.value = "Started execution for \"${report.recordingName}\"."
          onStartedNavigateToBrowser?.invoke()
        }
        is AppResult.Failure -> {
          _errorMessage.value = res.error.message
        }
      }
    }
  }

  fun pauseExecution() {
    clearMessages()
    viewModelScope.launch {
      when (val res = coordinator.pause()) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> Unit
      }
    }
  }

  fun resumeExecution() {
    clearMessages()
    viewModelScope.launch {
      when (val res = coordinator.resume()) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> Unit
      }
    }
  }

  fun cancelExecution() {
    clearMessages()
    viewModelScope.launch {
      coordinator.cancel("Cancelled by user.")
    }
  }

  fun approvePendingConfirmation() {
    clearMessages()
    viewModelScope.launch {
      when (val res = coordinator.approvePendingConfirmation()) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> Unit
      }
    }
  }

  fun declinePendingConfirmation() {
    clearMessages()
    viewModelScope.launch {
      when (val res = coordinator.declinePendingConfirmation("Declined by user.")) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> Unit
      }
    }
  }

  fun selectAmbiguousCandidate(candidateIndex: Int, saveUpdatedTarget: Boolean = false) {
    clearMessages()
    viewModelScope.launch {
      when (val res = coordinator.selectAmbiguousCandidate(candidateIndex, saveUpdatedTarget)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          if (saveUpdatedTarget) {
            _feedbackMessage.value = "Saved step updated with approved element."
          }
        }
      }
    }
  }

  fun retryTargetResolution() {
    clearMessages()
    viewModelScope.launch {
      when (val res = coordinator.retryTargetResolution()) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> Unit
      }
    }
  }

  fun openHistoryDetail(executionId: String) {
    _selectedHistoryId.value = executionId
  }

  fun closeHistoryDetail() {
    _selectedHistoryId.value = null
  }

  fun deleteHistoryEntry(executionId: String) {
    viewModelScope.launch {
      executionRepository.deleteExecution(executionId)
      if (_selectedHistoryId.value == executionId) {
        _selectedHistoryId.value = null
      }
      _feedbackMessage.value = "Execution history deleted."
    }
  }

  fun inspectLiveActionResult(result: AutomationActionResult) {
    _inspectedLiveActionResult.value = result
  }

  fun closeLiveActionResult() {
    _inspectedLiveActionResult.value = null
  }

  fun dismissTerminalStatus() {
    coordinator.resetIdleIfTerminal()
    clearMessages()
  }

  fun dismissMessages() {
    clearMessages()
  }

  private fun clearMessages() {
    _feedbackMessage.value = null
    _errorMessage.value = null
  }

  class Factory(
    private val coordinator: AutomationExecutionCoordinator,
    private val executionRepository: AutomationExecutionRepository,
    private val browserEngine: BrowserEngine,
    private val settingsRepository: SettingsRepository? = null,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return AutomationViewModel(
        coordinator = coordinator,
        executionRepository = executionRepository,
        browserEngine = browserEngine,
        settingsRepository = settingsRepository,
      ) as T
    }
  }
}
