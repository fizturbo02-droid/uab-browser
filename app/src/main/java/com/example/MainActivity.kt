package com.example

import android.content.ComponentCallbacks2
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.UabAppShell
import com.example.ui.theme.UabTheme
import com.example.viewmodel.AutomationViewModel
import com.example.viewmodel.BrowserFileViewModel
import com.example.viewmodel.BrowserViewModel
import com.example.viewmodel.ExtractionViewModel
import com.example.viewmodel.InspectorViewModel
import com.example.viewmodel.MediaVaultViewModel
import com.example.viewmodel.ProfilesViewModel
import com.example.viewmodel.RecorderViewModel
import com.example.viewmodel.ScriptViewModel
import com.example.viewmodel.SettingsViewModel
import com.example.viewmodel.VisualInspectorViewModel
import com.example.viewmodel.WorkflowViewModel
import com.uab.core.ThemeMode

class MainActivity : ComponentActivity() {
  private val appContainer by lazy { (application as UabApplication).appContainer }

  private val browserViewModel: BrowserViewModel by viewModels {
    BrowserViewModel.Factory(
      browserEngine = appContainer.browserEngine,
      settingsRepository = appContainer.settingsRepository,
      profileManager = appContainer.profileManager,
      profileStoreAdapter = appContainer.profileStoreAdapter,
      switchGuard = appContainer.profileSwitchGuard,
      liveWebViewRegistry = appContainer.liveWebViewRegistry,
      inspectorCoordinator = appContainer.domInspectionCoordinator,
      recordingSessionManager = appContainer.recordingSessionManager,
      automationCoordinator = appContainer.automationExecutionCoordinator,
      visualInspectionCoordinator = appContainer.visualInspectionCoordinator,
      fileUploadCoordinator = appContainer.browserFileUploadCoordinator,
      downloadCoordinator = appContainer.browserDownloadCoordinator,
      permissionCoordinator = appContainer.browserPermissionCoordinator,
      dialogCoordinator = appContainer.browserDialogCoordinator,
      diagnosticsLogger = appContainer.diagnosticsLogger,
    )
  }

  private val browserFileViewModel: BrowserFileViewModel by viewModels {
    BrowserFileViewModel.Factory(
      profileManager = appContainer.profileManager,
      fileUploadCoordinator = appContainer.browserFileUploadCoordinator,
      downloadCoordinator = appContainer.browserDownloadCoordinator,
      permissionCoordinator = appContainer.browserPermissionCoordinator,
      dialogCoordinator = appContainer.browserDialogCoordinator,
      recordingSessionManager = appContainer.recordingSessionManager,
    )
  }

  private val mediaVaultViewModel: MediaVaultViewModel by viewModels {
    MediaVaultViewModel.Factory(
      coordinator = appContainer.mediaVaultCoordinator,
      profileManager = appContainer.profileManager,
    )
  }

  private val recorderViewModel: RecorderViewModel by viewModels {
    RecorderViewModel.Factory(
      sessionManager = appContainer.recordingSessionManager,
      repository = appContainer.recordedActionRepository,
      reidentifier = appContainer.elementReidentifier,
      browserEngine = appContainer.browserEngine,
      profileManager = appContainer.profileManager,
      variableManager = appContainer.variableManager,
    )
  }

  private val automationViewModel: AutomationViewModel by viewModels {
    AutomationViewModel.Factory(
      coordinator = appContainer.automationExecutionCoordinator,
      executionRepository = appContainer.automationExecutionRepository,
      browserEngine = appContainer.browserEngine,
      settingsRepository = appContainer.settingsRepository,
    )
  }

  private val inspectorViewModel: InspectorViewModel by viewModels {
    InspectorViewModel.Factory(
      inspectorCoordinator = appContainer.domInspectionCoordinator,
      browserEngine = appContainer.browserEngine,
      profileManager = appContainer.profileManager,
    )
  }

  private val visualInspectorViewModel: VisualInspectorViewModel by viewModels {
    VisualInspectorViewModel.Factory(
      coordinator = appContainer.visualInspectionCoordinator,
      selectorRepository = appContainer.visualSelectorRepository,
      browserEngine = appContainer.browserEngine,
      profileManager = appContainer.profileManager,
    )
  }

  private val profilesViewModel: ProfilesViewModel by viewModels {
    ProfilesViewModel.Factory(
      profileManager = appContainer.profileManager,
      browserEngine = appContainer.browserEngine,
      switchGuard = appContainer.profileSwitchGuard,
      inspectorCoordinator = appContainer.domInspectionCoordinator,
      downloadCoordinator = appContainer.browserDownloadCoordinator,
      permissionCoordinator = appContainer.browserPermissionCoordinator,
      checkpointManager = appContainer.executionCheckpointManager,
    )
  }

  private val settingsViewModel: SettingsViewModel by viewModels {
    SettingsViewModel.Factory(
      settingsRepository = appContainer.settingsRepository,
      appContainer = appContainer,
    )
  }

  private val extractionViewModel: ExtractionViewModel by viewModels {
    ExtractionViewModel.Factory(
      extractionCoordinator = appContainer.extractionCoordinator,
      extractionRepository = appContainer.extractionRepository,
      variableManager = appContainer.variableManager,
      automationCoordinator = appContainer.automationExecutionCoordinator,
      browserEngine = appContainer.browserEngine,
      profileManager = appContainer.profileManager,
    )
  }

  private val workflowViewModel: WorkflowViewModel by viewModels {
    WorkflowViewModel.Factory(
      workflowRepository = appContainer.workflowRepository,
      workflowExecutionAdapter = appContainer.workflowExecutionAdapter,
      recordingRepository = appContainer.recordedActionRepository,
      extractionRepository = appContainer.extractionRepository,
      variableManager = appContainer.variableManager,
      automationCoordinator = appContainer.automationExecutionCoordinator,
      browserEngine = appContainer.browserEngine,
      profileManager = appContainer.profileManager,
      referenceLookup = appContainer.workflowReferenceLookup,
      scriptRepository = appContainer.scriptRepository,
      settingsRepository = appContainer.settingsRepository,
    )
  }

  private val scriptViewModel: ScriptViewModel by viewModels {
    ScriptViewModel.Factory(
      scriptRepository = appContainer.scriptRepository,
      browserEngine = appContainer.browserEngine,
      profileManager = appContainer.profileManager,
    )
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
      val darkTheme = when (settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
      }
      UabTheme(
        darkTheme = darkTheme,
        dynamicColor = settings.dynamicColorEnabled,
      ) {
        UabAppShell(
          browserViewModel = browserViewModel,
          recorderViewModel = recorderViewModel,
          automationViewModel = automationViewModel,
          extractionViewModel = extractionViewModel,
          workflowViewModel = workflowViewModel,
          scriptViewModel = scriptViewModel,
          inspectorViewModel = inspectorViewModel,
          visualInspectorViewModel = visualInspectorViewModel,
          profilesViewModel = profilesViewModel,
          settingsViewModel = settingsViewModel,
          browserFileViewModel = browserFileViewModel,
          mediaVaultViewModel = mediaVaultViewModel,
        )
      }
    }
  }

  override fun onResume() {
    super.onResume()
    browserViewModel.webViewManager.onResume()
  }

  override fun onPause() {
    browserViewModel.onAppPaused()
    browserViewModel.webViewManager.onPause()
    super.onPause()
  }

  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    browserViewModel.onTrimMemory(level)
  }
}
