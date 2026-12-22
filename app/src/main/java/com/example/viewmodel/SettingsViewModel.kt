package com.example.viewmodel

import android.content.ContentResolver
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.di.UabAppContainer
import com.uab.core.ModuleBoundaryStatus
import com.uab.core.SearchEngine
import com.uab.core.ThemeMode
import com.uab.core.UserAgentMode
import com.uab.core.WebKitCapabilityReport
import com.uab.diagnostics.DiagnosticEvent
import com.uab.diagnostics.DiagnosticsEnvironmentSnapshot
import com.uab.diagnostics.DiagnosticsExportScope
import com.uab.diagnostics.DiagnosticsReportExporter
import com.uab.diagnostics.FailedAutomationRunSummary
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.storage.repository.AppSettings
import com.uab.storage.repository.SettingsRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModel(
  private val settingsRepository: SettingsRepository,
  private val appContainer: UabAppContainer,
) : ViewModel() {

  val profiles: StateFlow<List<BrowserProfile>> =
    appContainer.profileManager.profiles.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000L),
      initialValue = emptyList(),
    )

  val activeProfileId: StateFlow<String> = appContainer.browserEngine.activeProfileId

  private val _selectedProfileId = MutableStateFlow(appContainer.browserEngine.activeProfileId.value)
  val selectedProfileId: StateFlow<String> = _selectedProfileId.asStateFlow()

  val settings: StateFlow<AppSettings> =
    _selectedProfileId.flatMapLatest { profileId ->
      settingsRepository.observeSettingsForProfile(profileId)
    }.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000L),
      initialValue = AppSettings(),
    )

  val profileSettingsSummaries: StateFlow<Map<String, AppSettings>> =
    profiles.flatMapLatest { list ->
      if (list.isEmpty()) {
        flowOf(emptyMap())
      } else {
        combine(
          list.map { profile ->
            settingsRepository.observeSettingsForProfile(profile.id).map { profile.id to it }
          }
        ) { entries -> entries.toMap() }
      }
    }.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000L),
      initialValue = emptyMap(),
    )

  init {
    viewModelScope.launch {
      appContainer.browserEngine.activeProfileId.collect { activeId ->
        _selectedProfileId.value = activeId
      }
    }
    viewModelScope.launch {
      appContainer.profileManager.profiles.collect { list ->
        val currentSelected = _selectedProfileId.value
        if (list.isNotEmpty() && list.none { it.id == currentSelected }) {
          _selectedProfileId.value = appContainer.browserEngine.activeProfileId.value
        }
      }
    }
  }

  fun selectSettingsProfile(profileId: String) {
    if (profileId.isNotBlank()) {
      _selectedProfileId.value = profileId
    }
  }

  val webKitCapabilities: WebKitCapabilityReport by lazy {
    appContainer.getWebKitCapabilityReport()
  }

  val profileCompatibility: ProfileCompatibilityStatus by lazy {
    appContainer.getProfileCompatibilityStatus()
  }

  val moduleBoundaries: List<ModuleBoundaryStatus>
    get() = appContainer.moduleBoundaries

  val diagnosticEvents: StateFlow<List<DiagnosticEvent>> = appContainer.diagnosticsLogger.events

  val failedAutomationRuns: StateFlow<List<FailedAutomationRunSummary>> =
    appContainer.automationExecutionRepository
      .observeAllExecutions(limit = 30)
      .map { runs ->
        runs
          .filter { it.finalStatus == "FAILED" || it.failedActionCount > 0 }
          .map { run ->
            FailedAutomationRunSummary(
              executionId = run.executionId,
              recordingName = run.recordingName,
              profileId = run.profileId,
              finalStatus = run.finalStatus,
              failedActionCount = run.failedActionCount,
              totalActionCount = run.totalActionCount,
              startedAtMillis = run.startedAtMillis,
              failureSummary = run.failureSummary,
            )
          }
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList(),
      )

  private val _exportFeedbackMessage = MutableStateFlow<String?>(null)
  val exportFeedbackMessage: StateFlow<String?> = _exportFeedbackMessage.asStateFlow()

  private val _exportErrorMessage = MutableStateFlow<String?>(null)
  val exportErrorMessage: StateFlow<String?> = _exportErrorMessage.asStateFlow()

  val androidApiLevel: Int = Build.VERSION.SDK_INT
  val androidRelease: String = Build.VERSION.RELEASE ?: "Unknown"

  fun clearDiagnosticEvents() {
    appContainer.diagnosticsLogger.clearNow()
    _exportFeedbackMessage.value = null
    _exportErrorMessage.value = null
  }

  fun dismissExportStatus() {
    _exportFeedbackMessage.value = null
    _exportErrorMessage.value = null
  }

  fun buildDiagnosticsEnvironment(): DiagnosticsEnvironmentSnapshot {
    val currentSettings = settings.value
    return DiagnosticsEnvironmentSnapshot(
      appName = "UAB Browser",
      appPackageId = BuildConfig.APPLICATION_ID,
      appVersionName = BuildConfig.VERSION_NAME,
      appVersionCode = BuildConfig.VERSION_CODE,
      androidRelease = androidRelease,
      androidApiLevel = androidApiLevel,
      deviceManufacturer = Build.MANUFACTURER ?: "Unknown",
      deviceModel = Build.MODEL ?: "Unknown",
      webViewPackageName = webKitCapabilities.webViewPackageName,
      webViewVersionName = webKitCapabilities.webViewVersionName,
      multiProfileSupported = webKitCapabilities.multiProfileSupported,
      multiProfileNotes = profileCompatibility.fallbackStrategyDescription,
      httpsOnlyEnabled = currentSettings.httpsOnly,
      javaScriptEnabled = currentSettings.javaScriptEnabled,
      defaultUserAgentMode = currentSettings.defaultUserAgentMode.name,
      searchEngine = currentSettings.searchEngine.name,
      autoSuspendBackgroundTabs = currentSettings.autoSuspendBackgroundTabs,
      maxTabsPerProfile = currentSettings.maxTabsPerProfile,
      maxLiveWebViewsPerProfile = currentSettings.maxLiveWebViewsPerProfile,
    )
  }

  fun buildDiagnosticsJsonExport(scope: DiagnosticsExportScope): String =
    DiagnosticsReportExporter.exportJson(
      events = diagnosticEvents.value,
      environment = buildDiagnosticsEnvironment(),
      scope = scope,
      failedAutomationRuns = failedAutomationRuns.value,
    )

  fun buildDiagnosticsTextExport(scope: DiagnosticsExportScope): String =
    DiagnosticsReportExporter.exportPlainText(
      events = diagnosticEvents.value,
      environment = buildDiagnosticsEnvironment(),
      scope = scope,
      failedAutomationRuns = failedAutomationRuns.value,
    )

  fun suggestedDiagnosticsFileName(scope: DiagnosticsExportScope, extension: String): String =
    DiagnosticsReportExporter.suggestedFileName(scope = scope, extension = extension)

  fun writeDiagnosticsExportToUri(
    contentResolver: ContentResolver,
    uri: Uri,
    content: String,
    formatLabel: String,
  ) {
    dismissExportStatus()
    viewModelScope.launch {
      val result = withContext(appContainer.dispatchers.io) {
        runCatching {
          contentResolver.openOutputStream(uri)?.use { stream ->
            stream.write(content.toByteArray(Charsets.UTF_8))
            stream.flush()
          } ?: error("Unable to open destination file.")
        }
      }
      if (result.isSuccess) {
        _exportFeedbackMessage.value = "Exported redacted $formatLabel diagnostics report."
      } else {
        _exportErrorMessage.value = result.exceptionOrNull()?.message ?: "Failed to export diagnostics file."
      }
    }
  }

  fun notifyDiagnosticsCopied(scope: DiagnosticsExportScope) {
    _exportErrorMessage.value = null
    val label = if (scope == DiagnosticsExportScope.FAILED_ONLY) "failed-events" else "full"
    _exportFeedbackMessage.value = "Copied redacted $label troubleshooting report to clipboard."
  }

  fun setSearchEngine(engine: SearchEngine) {
    val profileId = _selectedProfileId.value
    viewModelScope.launch { settingsRepository.setSearchEngineForProfile(profileId, engine) }
  }

  fun setDefaultUserAgentMode(mode: UserAgentMode) {
    val profileId = _selectedProfileId.value
    viewModelScope.launch {
      settingsRepository.setDefaultUserAgentModeForProfile(profileId, mode)
      appContainer.browserEngine.applyDefaultUserAgentForProfile(profileId, mode)
    }
  }

  fun setJavaScriptEnabled(enabled: Boolean) {
    val profileId = _selectedProfileId.value
    viewModelScope.launch { settingsRepository.setJavaScriptEnabledForProfile(profileId, enabled) }
  }

  fun setHttpsOnly(enabled: Boolean) {
    val profileId = _selectedProfileId.value
    viewModelScope.launch { settingsRepository.setHttpsOnlyForProfile(profileId, enabled) }
  }

  fun setThemeMode(mode: ThemeMode) {
    viewModelScope.launch { settingsRepository.setThemeMode(mode) }
  }

  fun setDynamicColorEnabled(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setDynamicColorEnabled(enabled) }
  }

  fun setMaxTabsPerProfile(limit: Int) {
    val profileId = _selectedProfileId.value
    viewModelScope.launch { settingsRepository.setMaxTabsPerProfile(profileId, limit) }
  }

  fun setMaxLiveWebViewsPerProfile(limit: Int) {
    val profileId = _selectedProfileId.value
    viewModelScope.launch { settingsRepository.setMaxLiveWebViewsPerProfile(profileId, limit) }
  }

  fun setAutoSuspendBackgroundTabs(enabled: Boolean) {
    val profileId = _selectedProfileId.value
    viewModelScope.launch { settingsRepository.setAutoSuspendBackgroundTabs(profileId, enabled) }
  }

  fun setAskBeforeRestoringSession(enabled: Boolean) {
    val profileId = _selectedProfileId.value
    viewModelScope.launch { settingsRepository.setAskBeforeRestoringSession(profileId, enabled) }
  }

  fun setSmartElementRecognition(enabled: Boolean) {
    val profileId = _selectedProfileId.value
    viewModelScope.launch { settingsRepository.setSmartElementRecognitionForProfile(profileId, enabled) }
  }

  class Factory(
    private val settingsRepository: SettingsRepository,
    private val appContainer: UabAppContainer,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return SettingsViewModel(settingsRepository, appContainer) as T
    }
  }
}
