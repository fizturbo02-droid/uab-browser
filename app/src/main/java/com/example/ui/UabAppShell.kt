package com.example.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.uab.diagnostics.DiagnosticsExportScope
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.navigation.TopLevelDestination
import com.example.navigation.UabDestinations
import com.example.navigation.UabRoute
import com.example.ui.screens.BrowserScreen
import com.example.ui.screens.DownloadsScreen
import com.example.ui.screens.ExecutionConfirmationHost
import com.example.ui.screens.ExecutionHistoryScreen
import com.example.ui.screens.ExtractionScreen
import com.example.ui.screens.HistoryScreenTab
import com.example.ui.screens.InspectorScreen
import com.example.ui.screens.MediaVaultsScreen
import com.example.ui.screens.ProfilesScreen
import com.example.ui.screens.RecordingsScreen
import com.example.ui.screens.ScriptsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.WorkflowEditorScreen
import com.example.ui.screens.WorkflowsScreen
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

@Composable
fun UabAppShell(
  browserViewModel: BrowserViewModel,
  recorderViewModel: RecorderViewModel,
  automationViewModel: AutomationViewModel,
  extractionViewModel: ExtractionViewModel,
  workflowViewModel: WorkflowViewModel,
  scriptViewModel: ScriptViewModel,
  inspectorViewModel: InspectorViewModel,
  visualInspectorViewModel: VisualInspectorViewModel? = null,
  profilesViewModel: ProfilesViewModel,
  settingsViewModel: SettingsViewModel,
  browserFileViewModel: BrowserFileViewModel? = null,
  mediaVaultViewModel: MediaVaultViewModel? = null,
  modifier: Modifier = Modifier,
) {
  val navController = rememberNavController()
  val context = LocalContext.current
  val automationUiState by automationViewModel.uiState.collectAsStateWithLifecycle()
  val navBackStackEntry by navController.currentBackStackEntryAsState()
  val currentDestination = navBackStackEntry?.destination
  var historyInitialTab by remember { mutableStateOf(HistoryScreenTab.AUTOMATION_RUNS) }
  var historyTabRequestId by remember { mutableIntStateOf(0) }
  var isBrowserFullScreen by remember { mutableStateOf(false) }

  val isOnBrowserRoute = currentDestination?.hierarchy?.any {
    it.hasRoute(UabRoute.Browser::class)
  } != false
  val isEffectiveFullScreen = isBrowserFullScreen && isOnBrowserRoute

  LaunchedEffect(isOnBrowserRoute) {
    if (!isOnBrowserRoute && isBrowserFullScreen) {
      isBrowserFullScreen = false
    }
  }

  val view = LocalView.current
  DisposableEffect(isEffectiveFullScreen, view) {
    val activity = view.context.findActivity()
    val window = activity?.window
    if (window != null) {
      val controller = WindowCompat.getInsetsController(window, view)
      if (isEffectiveFullScreen) {
        controller.systemBarsBehavior =
          WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
      } else {
        controller.show(WindowInsetsCompat.Type.systemBars())
      }
    }
    onDispose {
      if (isEffectiveFullScreen && window != null) {
        WindowCompat.getInsetsController(window, view)
          .show(WindowInsetsCompat.Type.systemBars())
      }
    }
  }

  val navigateToRoute: (UabRoute) -> Unit = { route ->
    if (route != UabRoute.Browser) {
      isBrowserFullScreen = false
    }
    val isTopLevel = UabDestinations.topLevel.any { it.route == route }
    navController.navigate(route) {
      if (isTopLevel) {
        popUpTo(navController.graph.findStartDestination().id) {
          saveState = true
        }
        restoreState = true
      }
      launchSingleTop = true
    }
  }

  val navigateTo: (TopLevelDestination) -> Unit = { destination ->
    navigateToRoute(destination.route)
  }

  BoxWithConstraints(modifier = modifier.fillMaxSize()) {
    val useNavigationRail = maxWidth >= 600.dp

    Scaffold(
      contentWindowInsets = if (isEffectiveFullScreen) WindowInsets(0, 0, 0, 0) else WindowInsets.safeDrawing,
      bottomBar = {
        if (!useNavigationRail && !isEffectiveFullScreen) {
          NavigationBar(
            windowInsets = WindowInsets.navigationBars,
            containerColor = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            modifier = Modifier.testTag("bottom_navigation_bar"),
          ) {
            UabDestinations.topLevel.forEach { dest ->
              val selected = currentDestination?.hierarchy?.any {
                it.hasRoute(dest.route::class)
              } == true
              val label = stringResource(dest.labelRes)
              NavigationBarItem(
                selected = selected,
                onClick = { navigateTo(dest) },
                icon = {
                  Icon(
                    imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                    contentDescription = label,
                  )
                },
                label = {
                  Text(
                    text = label,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                  )
                },
                modifier = Modifier.testTag(dest.testTag),
              )
            }
          }
        }
      },
    ) { innerPadding ->
      Row(
        modifier = Modifier
          .fillMaxSize()
          .padding(innerPadding),
      ) {
        if (useNavigationRail && !isEffectiveFullScreen) {
          NavigationRail(
            containerColor = MaterialTheme.colorScheme.surface,
            modifier = Modifier.testTag("navigation_rail"),
          ) {
            UabDestinations.topLevel.forEach { dest ->
              val selected = currentDestination?.hierarchy?.any {
                it.hasRoute(dest.route::class)
              } == true
              val label = stringResource(dest.labelRes)
              NavigationRailItem(
                selected = selected,
                onClick = { navigateTo(dest) },
                icon = {
                  Icon(
                    imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                    contentDescription = label,
                  )
                },
                label = { Text(label, maxLines = 1) },
                modifier = Modifier.testTag(dest.testTag),
              )
            }
          }
        }

        NavHost(
          navController = navController,
          startDestination = UabRoute.Browser,
          modifier = Modifier.weight(1f),
        ) {
          composable<UabRoute.Browser> {
            BrowserScreen(
              viewModel = browserViewModel,
              recorderViewModel = recorderViewModel,
              automationViewModel = automationViewModel,
              extractionViewModel = extractionViewModel,
              browserFileViewModel = browserFileViewModel,
              mediaVaultViewModel = mediaVaultViewModel,
              onNavigateToProfiles = { navigateToRoute(UabRoute.Profiles) },
              onNavigateToRecordings = { navigateToRoute(UabRoute.Automations) },
              onNavigateToHistory = { navigateToRoute(UabRoute.History) },
              onNavigateToExtraction = { navigateToRoute(UabRoute.Extraction) },
              onNavigateToDownloads = { navigateToRoute(UabRoute.Downloads) },
              onNavigateToMediaVaults = { navigateToRoute(UabRoute.MediaVaults) },
              onNavigateToSettings = { navigateToRoute(UabRoute.Settings) },
              onOpenWorkflowEditor = { wfId ->
                isBrowserFullScreen = false
                workflowViewModel.openWorkflow(wfId) {
                  navController.navigate(UabRoute.WorkflowEditor(wfId)) {
                    launchSingleTop = true
                  }
                }
              },
              isFullScreen = isEffectiveFullScreen,
              onToggleFullScreen = { isBrowserFullScreen = !isBrowserFullScreen },
              onExitFullScreen = { isBrowserFullScreen = false },
              onCopyErrorReport = {
                val report = settingsViewModel.buildDiagnosticsTextExport(DiagnosticsExportScope.FAILED_ONLY)
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("UAB Diagnostics Report", report))
                settingsViewModel.notifyDiagnosticsCopied(DiagnosticsExportScope.FAILED_ONLY)
              },
            )
          }
          composable<UabRoute.Automations> {
            RecordingsScreen(
              viewModel = recorderViewModel,
              automationViewModel = automationViewModel,
              extractionViewModel = extractionViewModel,
              visualInspectorViewModel = visualInspectorViewModel,
              workflowViewModel = workflowViewModel,
              onNavigateToBrowser = { navigateToRoute(UabRoute.Browser) },
              onNavigateToExtraction = { navigateToRoute(UabRoute.Extraction) },
              onNavigateToWorkflows = { navigateToRoute(UabRoute.Workflows) },
              onNavigateToScripts = { navigateToRoute(UabRoute.Scripts) },
              onNavigateToMediaVaults = { navigateToRoute(UabRoute.MediaVaults) },
              onOpenWorkflowEditor = { wfId ->
                workflowViewModel.openWorkflow(wfId) {
                  navController.navigate(UabRoute.WorkflowEditor(wfId)) {
                    launchSingleTop = true
                  }
                }
              },
              onContinueRecordingWorkflow = { wfId, wfName ->
                workflowViewModel.resolveWorkflowStartUrl(wfId) { startUrl ->
                  recorderViewModel.continueRecordingWorkflow(
                    workflowId = wfId,
                    workflowName = wfName,
                    startUrl = startUrl,
                    onNavigateToBrowser = { navigateToRoute(UabRoute.Browser) },
                  )
                }
              },
            )
          }
          composable<UabRoute.Workflows> {
            WorkflowsScreen(
              viewModel = workflowViewModel,
              onOpenEditor = { wfId ->
                navController.navigate(UabRoute.WorkflowEditor(wfId)) {
                  launchSingleTop = true
                }
              },
              onNavigateBack = {
                if (!navController.popBackStack()) {
                  navigateToRoute(UabRoute.Automations)
                }
              },
              onNavigateToBrowser = { navigateToRoute(UabRoute.Browser) },
              onNavigateToScripts = { navigateToRoute(UabRoute.Scripts) },
              onContinueRecordingWorkflow = { wfId, wfName ->
                workflowViewModel.resolveWorkflowStartUrl(wfId) { startUrl ->
                  recorderViewModel.continueRecordingWorkflow(
                    workflowId = wfId,
                    workflowName = wfName,
                    startUrl = startUrl,
                    onNavigateToBrowser = { navigateToRoute(UabRoute.Browser) },
                  )
                }
              },
            )
          }
          composable<UabRoute.WorkflowEditor> { backStackEntry ->
            val route = backStackEntry.toRoute<UabRoute.WorkflowEditor>()
            WorkflowEditorScreen(
              workflowId = route.workflowId,
              viewModel = workflowViewModel,
              recorderViewModel = recorderViewModel,
              onNavigateBack = {
                workflowViewModel.closeEditor()
                if (!navController.popBackStack()) {
                  navigateToRoute(UabRoute.Workflows)
                }
              },
              onNavigateToBrowser = { navigateToRoute(UabRoute.Browser) },
              onContinueRecordingWorkflow = { wfId, wfName, startUrl ->
                recorderViewModel.continueRecordingWorkflow(
                  workflowId = wfId,
                  workflowName = wfName,
                  startUrl = startUrl,
                  onNavigateToBrowser = { navigateToRoute(UabRoute.Browser) },
                )
              },
            )
          }
          composable<UabRoute.Scripts> {
            ScriptsScreen(
              viewModel = scriptViewModel,
              onNavigateBack = {
                if (!navController.popBackStack()) {
                  navigateToRoute(UabRoute.Automations)
                }
              },
            )
          }
          composable<UabRoute.Extraction> {
            ExtractionScreen(
              viewModel = extractionViewModel,
              onNavigateBack = {
                if (!navController.popBackStack()) {
                  navigateToRoute(UabRoute.Browser)
                }
              },
            )
          }
          composable<UabRoute.Inspector> {
            InspectorScreen(
              viewModel = inspectorViewModel,
              visualViewModel = visualInspectorViewModel,
              onNavigateToBrowser = { navigateToRoute(UabRoute.Browser) },
            )
          }
          composable<UabRoute.Profiles> {
            ProfilesScreen(
              viewModel = profilesViewModel,
              onOpenProfileHistory = { profileId ->
                browserViewModel.selectHistoryProfile(profileId)
                historyInitialTab = HistoryScreenTab.WEBSITE_HISTORY
                historyTabRequestId++
                navigateToRoute(UabRoute.History)
              },
            )
          }
          composable<UabRoute.History> {
            ExecutionHistoryScreen(
              viewModel = automationViewModel,
              onNavigateToRecordings = { navigateToRoute(UabRoute.Automations) },
              settingsViewModel = settingsViewModel,
              browserViewModel = browserViewModel,
              onNavigateToBrowser = { navigateToRoute(UabRoute.Browser) },
              initialTab = historyInitialTab,
              initialTabRequestId = historyTabRequestId,
            )
          }
          composable<UabRoute.Downloads> {
            if (browserFileViewModel != null) {
              DownloadsScreen(
                viewModel = browserFileViewModel,
                onNavigateBack = {
                  if (!navController.popBackStack()) {
                    navigateToRoute(UabRoute.Browser)
                  }
                },
              )
            }
          }
          composable<UabRoute.MediaVaults> {
            if (mediaVaultViewModel != null) {
              MediaVaultsScreen(
                viewModel = mediaVaultViewModel,
                onNavigateBack = {
                  if (!navController.popBackStack()) {
                    navigateToRoute(UabRoute.Automations)
                  }
                },
              )
            }
          }
          composable<UabRoute.Settings> {
            SettingsScreen(viewModel = settingsViewModel)
          }
        }
      }
    }

    ExecutionConfirmationHost(
      prompt = automationUiState.executionState.pendingConfirmation,
      onApprove = automationViewModel::approvePendingConfirmation,
      onDecline = automationViewModel::declinePendingConfirmation,
      onSelectCandidate = { idx, saveUpdatedTarget ->
        automationViewModel.selectAmbiguousCandidate(idx, saveUpdatedTarget)
      },
      onRetryTargetScan = automationViewModel::retryTargetResolution,
    )
  }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.findActivity()
  else -> null
}
