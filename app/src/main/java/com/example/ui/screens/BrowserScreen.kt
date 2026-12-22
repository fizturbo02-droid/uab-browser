package com.example.ui.screens

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.components.ProfileAvatarBadge
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.AutomationUiState
import com.example.viewmodel.AutomationViewModel
import com.example.viewmodel.BrowserFileUiState
import com.example.viewmodel.BrowserFileViewModel
import com.example.viewmodel.BrowserUiState
import com.example.viewmodel.BrowserViewModel
import com.example.viewmodel.ExtractionViewModel
import com.example.viewmodel.MediaVaultViewModel
import com.example.viewmodel.RecorderUiState
import com.example.viewmodel.RecorderViewModel
import com.uab.automation.AutomationExecutionStatus
import com.uab.browser.BrowserErrorInfo
import com.uab.browser.BrowserTabState
import com.uab.browser.DefaultQuickLaunchSites
import com.uab.core.UrlNormalizer
import com.uab.core.UserAgentMode
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileAvatarIcon
import com.uab.profiles.ProfileAvatarPalette
import com.uab.recorder.RecordedTargetMetadata
import com.uab.storage.entities.BookmarkEntity
import com.uab.storage.entities.BrowserHistoryEntity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
  viewModel: BrowserViewModel,
  recorderViewModel: RecorderViewModel? = null,
  automationViewModel: AutomationViewModel? = null,
  extractionViewModel: ExtractionViewModel? = null,
  browserFileViewModel: BrowserFileViewModel? = null,
  mediaVaultViewModel: MediaVaultViewModel? = null,
  onNavigateToProfiles: () -> Unit = {},
  onNavigateToRecordings: () -> Unit = {},
  onNavigateToHistory: () -> Unit = {},
  onNavigateToExtraction: () -> Unit = {},
  onNavigateToDownloads: () -> Unit = {},
  onNavigateToMediaVaults: () -> Unit = {},
  onNavigateToSettings: () -> Unit = {},
  onOpenWorkflowEditor: ((String) -> Unit)? = null,
  isFullScreen: Boolean = false,
  onToggleFullScreen: () -> Unit = {},
  onExitFullScreen: () -> Unit = {},
  onCopyErrorReport: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val recorderState = recorderViewModel?.uiState?.collectAsStateWithLifecycle()?.value ?: RecorderUiState()
  val automationState = automationViewModel?.uiState?.collectAsStateWithLifecycle()?.value ?: AutomationUiState()
  val fileUiState = browserFileViewModel?.uiState?.collectAsStateWithLifecycle()?.value ?: BrowserFileUiState()
  val addressInput by viewModel.addressInput.collectAsStateWithLifecycle()
  val isAddressFocused by viewModel.isAddressFocused.collectAsStateWithLifecycle()
  val focusManager = LocalFocusManager.current
  val activeTab = uiState.activeTab
  var isSitePermissionsSheetVisible by remember { mutableStateOf(false) }
  var uploadPickerLaunchTrigger by remember { mutableIntStateOf(0) }

  BackHandler(enabled = recorderState.visualSelection.isActive) {
    recorderViewModel?.exitVisualSelectionMode()
  }
  BackHandler(enabled = !recorderState.visualSelection.isActive && uiState.isTabSwitcherVisible) {
    viewModel.hideTabSwitcher()
  }
  BackHandler(enabled = !recorderState.visualSelection.isActive && uiState.isProfileSelectorVisible) {
    viewModel.hideProfileSelector()
  }
  BackHandler(enabled = !recorderState.visualSelection.isActive && uiState.isHistorySheetVisible) {
    viewModel.hideHistorySheet()
  }
  BackHandler(enabled = !recorderState.visualSelection.isActive && uiState.isBookmarksSheetVisible) {
    viewModel.hideBookmarksSheet()
  }
  BackHandler(
    enabled = isFullScreen &&
      !recorderState.visualSelection.isActive &&
      !uiState.isTabSwitcherVisible &&
      !uiState.isProfileSelectorVisible &&
      !uiState.isHistorySheetVisible &&
      !uiState.isBookmarksSheetVisible,
  ) {
    onExitFullScreen()
  }
  BackHandler(
    enabled = !isFullScreen &&
      !recorderState.visualSelection.isActive &&
      !uiState.isTabSwitcherVisible &&
      !uiState.isProfileSelectorVisible &&
      !uiState.isHistorySheetVisible &&
      !uiState.isBookmarksSheetVisible &&
      activeTab?.canGoBack == true,
  ) {
    viewModel.goBack()
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background),
  ) {
    if (!isFullScreen) {
      BrowserOmniboxBar(
        activeTab = activeTab,
        addressInput = addressInput,
        isFocused = isAddressFocused,
        onAddressChanged = viewModel::onAddressInputChanged,
        onFocusChanged = viewModel::onAddressFocusChanged,
        onSubmit = {
          viewModel.submitAddress()
          focusManager.clearFocus()
        },
        onClear = { viewModel.onAddressInputChanged("") },
        onReloadOrStop = viewModel::reloadOrStop,
        onToggleFullScreen = onToggleFullScreen,
      )
    }

    AnimatedVisibility(
      visible = activeTab?.isLoading == true,
      enter = fadeIn(),
      exit = fadeOut(),
    ) {
      val progress = ((activeTab?.progress ?: 0).coerceIn(0, 100)) / 100f
      LinearProgressIndicator(
        progress = { progress },
        modifier = Modifier
          .fillMaxWidth()
          .height(3.dp)
          .testTag("browser_loading_indicator"),
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.surfaceVariant,
      )
    }

    if (!isFullScreen) {
      BrowserActionStrip(
        activeTab = activeTab,
        activeProfile = uiState.activeProfile,
        tabCount = uiState.tabs.size,
        isBookmarked = uiState.isCurrentUrlBookmarked,
        bookmarkCount = uiState.bookmarks.size,
        activeDownloadCount = fileUiState.activeDownloadCount,
        showFileControls = browserFileViewModel != null,
        onBack = viewModel::goBack,
        onForward = viewModel::goForward,
        onHome = viewModel::goHome,
        onToggleBookmark = viewModel::toggleBookmark,
        onOpenBookmarks = viewModel::showBookmarksSheet,
        onOpenHistory = viewModel::showHistorySheet,
        onSelectUaMode = viewModel::setUserAgentMode,
        onOpenDownloads = onNavigateToDownloads,
        onOpenSitePermissions = { isSitePermissionsSheetVisible = true },
        onOpenProfileSelector = viewModel::showProfileSelector,
        onOpenTabs = viewModel::showTabSwitcher,
      )

      BrowserProfileTabStrip(
        activeProfile = uiState.activeProfile,
        tabs = uiState.tabs,
        activeTabId = activeTab?.id,
        onSelectTab = viewModel::selectTab,
        onCloseTab = viewModel::closeTab,
        onNewTab = { viewModel.openNewTab() },
        onOpenProfileSelector = viewModel::showProfileSelector,
      )

      UniversalBookmarksBar(
        bookmarks = uiState.bookmarks,
        isVisible = uiState.isBookmarksBarVisible,
        onOpenBookmark = { bookmark, number ->
          viewModel.openBookmark(
            url = bookmark.url,
            inNewTab = false,
            bookmarkId = bookmark.id,
            title = bookmark.title,
            bookmarkNumber = number,
          )
        },
        onOpenBookmarksSheet = viewModel::showBookmarksSheet,
        onHideBar = { viewModel.setBookmarksBarVisible(false) },
      )

      if (browserFileViewModel != null) {
        BrowserNativeFileStatusBanners(
          fileUiState = fileUiState,
          onLaunchPendingUploadPicker = { uploadPickerLaunchTrigger++ },
          onCancelPendingUpload = { reqId -> browserFileViewModel.cancelPendingUpload(reqId) },
          onDismissUploadStatus = browserFileViewModel::dismissUploadStatus,
          onOpenDownloads = onNavigateToDownloads,
          onDismissDownloadBanners = browserFileViewModel::dismissDownloadBanners,
          onDismissPermissionStatus = browserFileViewModel::dismissPermissionStatus,
        )
      }
    }

    if (recorderViewModel != null) {
      if (!isFullScreen) {
        BrowserRecorderControlStrip(
          isOnWebPage = activeTab != null && !activeTab.isHomePage && activeTab.error == null,
          recordingSnapshot = recorderState.recordingSnapshot,
          visualSelection = recorderState.visualSelection,
          onToggleVisualSelection = recorderViewModel::toggleVisualSelectionMode,
          onStartRecording = recorderViewModel::startRecording,
          onPauseRecording = recorderViewModel::pauseRecording,
          onResumeRecording = recorderViewModel::resumeRecording,
          onStopRecording = recorderViewModel::stopAndSaveRecording,
          onCancelRecording = recorderViewModel::cancelRecording,
          onOpenSavedDraft = { draftId ->
            recorderViewModel.openRecording(draftId)
            onNavigateToRecordings()
          },
          onOpenExtraction = onNavigateToExtraction,
          copiedElementLabel = recorderState.copiedElement?.displayLabel,
          onOpenWorkspace = onNavigateToRecordings,
          onClearPendingAppendTarget = recorderViewModel::clearPendingAppendTarget,
          onOpenAppendedWorkflow = onOpenWorkflowEditor,
          onToggleFullScreen = onToggleFullScreen,
        )
      }

      AnimatedVisibility(visible = recorderState.visualSelection.isActive) {
        VisualSelectionModeBanner(
          isResolving = recorderState.visualSelection.isResolving,
          onExitSelection = recorderViewModel::exitVisualSelectionMode,
          pickingForWorkspace = recorderState.pickForWorkspaceReturnPending,
        )
      }

      AnimatedVisibility(visible = !isFullScreen && !recorderState.feedbackMessage.isNullOrBlank() && recorderState.errorMessage.isNullOrBlank()) {
        Surface(
          color = MaterialTheme.colorScheme.secondaryContainer,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("browser_recorder_feedback_banner"),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = recorderState.feedbackMessage.orEmpty(),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSecondaryContainer,
              modifier = Modifier.weight(1f),
            )
            TextButton(
              onClick = {
                recorderViewModel.dismissMessages()
                onNavigateToRecordings()
              },
              modifier = Modifier.testTag("browser_feedback_open_workspace_button"),
            ) {
              Text(stringResource(R.string.workspace_open_button))
            }
            TextButton(onClick = recorderViewModel::dismissMessages) {
              Text(stringResource(R.string.action_dismiss))
            }
          }
        }
      }

      AnimatedVisibility(visible = !recorderState.errorMessage.isNullOrBlank()) {
        Surface(
          color = MaterialTheme.colorScheme.errorContainer,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("browser_recorder_error_banner"),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = recorderState.errorMessage.orEmpty(),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.weight(1f),
            )
            TextButton(onClick = recorderViewModel::dismissMessages) {
              Text("Dismiss")
            }
          }
        }
      }
    }

    if (automationViewModel != null) {
      AnimatedVisibility(visible = automationState.executionState.status != AutomationExecutionStatus.IDLE) {
        ExecutionProgressCard(
          state = automationState.executionState,
          onPause = automationViewModel::pauseExecution,
          onResume = automationViewModel::resumeExecution,
          onCancel = automationViewModel::cancelExecution,
          onInspectHistory = { execId ->
            automationViewModel.openHistoryDetail(execId)
            onNavigateToHistory()
          },
          onDismissTerminal = automationViewModel::dismissTerminalStatus,
          modifier = Modifier
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag("browser_execution_banner"),
        )
      }
    }

    AnimatedVisibility(visible = !uiState.profileSwitchError.isNullOrBlank()) {
      Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("browser_profile_switch_error"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = uiState.profileSwitchError.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.weight(1f),
          )
          TextButton(onClick = viewModel::dismissProfileSwitchError) {
            Text("Dismiss")
          }
        }
      }
    }

    AnimatedVisibility(visible = uiState.hasActiveDomHighlight && activeTab != null && !activeTab.isHomePage && !recorderState.visualSelection.isActive) {
      Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("browser_active_highlight_banner"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = stringResource(R.string.browser_highlight_banner),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.weight(1f),
          )
          TextButton(
            onClick = viewModel::clearActiveDomHighlight,
            modifier = Modifier.testTag("browser_clear_highlight_button"),
          ) {
            Text(stringResource(R.string.browser_highlight_clear))
          }
        }
      }
    }

    AnimatedVisibility(visible = uiState.sessionRestorePrompt != null) {
      uiState.sessionRestorePrompt?.let { prompt ->
        SessionRestoreBanner(
          tabCount = prompt.tabCount,
          profileName = prompt.profileName,
          onRestore = { viewModel.resolveSessionRestorePrompt(restorePreviousSession = true) },
          onStartFresh = { viewModel.resolveSessionRestorePrompt(restorePreviousSession = false) },
        )
      }
    }

    AnimatedVisibility(visible = !uiState.tabStatusBanner.isNullOrBlank()) {
      Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("browser_tab_status_banner"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = uiState.tabStatusBanner.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.weight(1f),
          )
          TextButton(
            onClick = viewModel::dismissTabStatusBanner,
            modifier = Modifier.testTag("browser_dismiss_tab_status_button"),
          ) {
            Text(stringResource(R.string.action_dismiss))
          }
        }
      }
    }

    if (!isFullScreen) {
      HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))
    }

    Box(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth(),
    ) {
      when {
        activeTab == null -> Unit
        activeTab.error != null -> {
          BrowserErrorView(
            error = activeTab.error!!,
            httpsOnlyEnabled = uiState.settings.httpsOnly,
            onRetry = viewModel::retryCurrentError,
            onAllowHttpAndRetry = viewModel::allowHttpAndRetryCurrentError,
            onViewDiagnostics = onNavigateToSettings,
            onCopyErrorReport = onCopyErrorReport,
            onGoHome = viewModel::goHome,
          )
        }
        activeTab.isHomePage -> {
          BrowserHomeView(
            activeProfile = uiState.activeProfile,
            bookmarks = uiState.bookmarks,
            browsingHistory = uiState.browsingHistory,
            onOpenBookmark = { bookmark, number ->
              viewModel.openBookmark(
                url = bookmark.url,
                inNewTab = false,
                bookmarkId = bookmark.id,
                title = bookmark.title,
                bookmarkNumber = number,
              )
            },
            onOpenUrl = viewModel::openUrl,
            onOpenBookmarksSheet = viewModel::showBookmarksSheet,
            onOpenHistorySheet = viewModel::showHistorySheet,
          )
        }
        else -> {
          key(activeTab.profileId, activeTab.id) {
            AndroidView(
              factory = { context ->
                val webView = viewModel.webViewManager.getOrCreateWebView(
                  context = context,
                  tabId = activeTab.id,
                  profileId = activeTab.profileId,
                  profileKey = activeTab.profileKey,
                  settings = uiState.settings,
                  userAgentMode = activeTab.userAgentMode,
                  targetUrl = activeTab.url,
                )
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView
              },
              update = {},
              modifier = Modifier
                .fillMaxSize()
                .testTag("browser_webview"),
            )
          }

          if (recorderViewModel != null && recorderState.visualSelection.isActive) {
            VisualSelectionTouchOverlay(
              onPointTapped = recorderViewModel::onWebViewTappedInSelectionMode,
              modifier = Modifier.matchParentSize(),
            )
          }
        }
      }

      if (isFullScreen && recorderViewModel != null) {
        FullScreenRecordingOverlay(
          isOnWebPage = activeTab != null && !activeTab.isHomePage && activeTab.error == null,
          recordingSnapshot = recorderState.recordingSnapshot,
          visualSelection = recorderState.visualSelection,
          onToggleVisualSelection = recorderViewModel::toggleVisualSelectionMode,
          onStartRecording = recorderViewModel::startRecording,
          onPauseRecording = recorderViewModel::pauseRecording,
          onResumeRecording = recorderViewModel::resumeRecording,
          onStopRecording = recorderViewModel::stopAndSaveRecording,
          onCancelRecording = recorderViewModel::cancelRecording,
          onClearPendingAppendTarget = recorderViewModel::clearPendingAppendTarget,
          onOpenSavedDraft = { draftId ->
            onExitFullScreen()
            recorderViewModel.openRecording(draftId)
            onNavigateToRecordings()
          },
          onOpenAppendedWorkflow = onOpenWorkflowEditor?.let { openWf ->
            { wfId ->
              onExitFullScreen()
              openWf(wfId)
            }
          },
          onExitFullScreen = onExitFullScreen,
          modifier = Modifier.matchParentSize(),
        )
      }
    }
  }

  if (recorderViewModel != null && recorderState.visualSelection.selectedElement != null) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = recorderViewModel::cancelVisualSelection,
      sheetState = sheetState,
      modifier = Modifier.testTag("visual_selection_sheet"),
    ) {
      VisualSelectionInfoSheetContent(
        selectionState = recorderState.visualSelection,
        hasOpenDraft = recorderState.openDraft != null || !recorderState.recordingSnapshot.lastCompletedRecordingId.isNullOrBlank(),
        openDraftName = recorderState.openDraft?.name,
        pickingForWorkspace = recorderState.pickForWorkspaceReturnPending,
        onSelectParent = recorderViewModel::selectParentElement,
        onSelectChild = recorderViewModel::selectChildElement,
        onToggleHighlight = recorderViewModel::toggleSelectionHighlight,
        onCopyElement = { returnToWorkspace ->
          recorderViewModel.copyVisualSelectionToClipboard(exitSelectionAfterCopy = returnToWorkspace)
          if (returnToWorkspace) {
            recorderViewModel.clearPickForWorkspaceFlag()
            onNavigateToRecordings()
          }
        },
        onAddActionStep = { actionType, inputText, slideDir, distancePx, waitMs, optionLabel, checked, keyName, keyRepeatCount, openWorkspaceAfter ->
          recorderViewModel.addActionFromVisualSelection(
            actionType = actionType,
            inputText = inputText,
            slideDirection = slideDir,
            scrollDistancePx = distancePx,
            waitTimeoutMillis = waitMs,
            selectOptionLabel = optionLabel,
            checkboxChecked = checked,
            keyName = keyName,
            keyRepeatCount = keyRepeatCount,
            onCompleted = if (openWorkspaceAfter) {
              { onNavigateToRecordings() }
            } else {
              null
            },
          )
        },
        onConfirmSelection = { recorderViewModel.confirmVisualSelection(addWaitToOpenDraft = false) },
        onConfirmAndAddWait = { recorderViewModel.confirmVisualSelection(addWaitToOpenDraft = true) },
        onExtractField = if (extractionViewModel != null) {
          {
            val element = recorderState.visualSelection.selectedElement
            if (element != null) {
              val targetMeta = RecordedTargetMetadata.fromInspectedElement(element)
              val pageUrl = recorderState.visualSelection.pageUrl.ifBlank { activeTab?.url.orEmpty() }
              recorderViewModel.cancelVisualSelection()
              extractionViewModel.prepareFromVisualSelection(targetMeta, pageUrl)
              onNavigateToExtraction()
            }
          }
        } else {
          null
        },
        onCancel = recorderViewModel::cancelVisualSelection,
      )
    }
  }

  if (uiState.isTabSwitcherVisible) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = viewModel::hideTabSwitcher,
      sheetState = sheetState,
      modifier = Modifier.testTag("tab_switcher_sheet"),
    ) {
      TabOverviewSheetContent(
        uiState = uiState,
        onNewTab = { viewModel.openNewTab() },
        onSelectTab = viewModel::selectTab,
        onCloseTab = viewModel::closeTab,
        onDuplicateTab = viewModel::duplicateTab,
        onPinTab = viewModel::pinTab,
        onMoveTabUp = viewModel::moveTabUp,
        onMoveTabDown = viewModel::moveTabDown,
        onSuspendTab = viewModel::suspendTab,
        onSearchQueryChanged = viewModel::onTabSearchQueryChanged,
        onFilterModeChanged = viewModel::onTabFilterModeChanged,
        onGroupFilterSelected = viewModel::onTabGroupFilterSelected,
        onCreateGroup = viewModel::createTabGroup,
        onUpdateGroup = viewModel::updateTabGroup,
        onDeleteGroup = viewModel::deleteTabGroup,
        onToggleGroupCollapsed = viewModel::toggleTabGroupCollapsed,
        onAssignTabToGroup = viewModel::assignTabToGroup,
        onRestoreClosedTab = viewModel::restoreRecentlyClosedTab,
        onClearRecentlyClosed = viewModel::clearRecentlyClosedTabs,
        onSelectTabInProfile = viewModel::switchToProfileAndSelectTab,
        onNewTabInProfile = { profileId -> viewModel.openNewTabInProfile(profileId) },
      )
    }
  }

  if (uiState.isProfileSelectorVisible) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = viewModel::hideProfileSelector,
      sheetState = sheetState,
      modifier = Modifier.testTag("profile_selector_sheet"),
    ) {
      ProfileQuickSwitchSheetContent(
        uiState = uiState,
        onSelectProfile = viewModel::requestProfileSwitch,
        onManageProfiles = {
          viewModel.hideProfileSelector()
          onNavigateToProfiles()
        },
      )
    }
  }

  if (uiState.isBookmarksSheetVisible) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = viewModel::hideBookmarksSheet,
      sheetState = sheetState,
      modifier = Modifier.testTag("universal_bookmarks_sheet"),
    ) {
      UniversalBookmarksSheetContent(
        bookmarks = uiState.bookmarks,
        searchQuery = uiState.bookmarksSearchQuery,
        isBookmarksBarVisible = uiState.isBookmarksBarVisible,
        activeTab = activeTab,
        isCurrentUrlBookmarked = uiState.isCurrentUrlBookmarked,
        onSearchQueryChanged = viewModel::updateBookmarksSearchQuery,
        onToggleBookmarksBar = viewModel::setBookmarksBarVisible,
        onOpenBookmark = { bookmark, number, inNewTab ->
          viewModel.openBookmark(
            url = bookmark.url,
            inNewTab = inNewTab,
            bookmarkId = bookmark.id,
            title = bookmark.title,
            bookmarkNumber = number,
          )
        },
        onBookmarkCurrentPage = viewModel::toggleBookmark,
        onAddBookmark = viewModel::addBookmark,
        onUpdateBookmark = viewModel::updateBookmark,
        onDeleteBookmark = viewModel::deleteBookmark,
      )
    }
  }

  if (uiState.isHistorySheetVisible) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = viewModel::hideHistorySheet,
      sheetState = sheetState,
      modifier = Modifier.testTag("website_history_sheet"),
    ) {
      WebsiteHistorySheetContent(
        activeProfile = uiState.activeProfile,
        entries = uiState.browsingHistory,
        searchQuery = uiState.historySearchQuery,
        onSearchQueryChanged = viewModel::updateHistorySearchQuery,
        onOpenUrl = { url, inNewTab ->
          viewModel.openHistoryUrl(url = url, inNewTab = inNewTab)
        },
        onDeleteEntry = { entryId -> viewModel.deleteHistoryEntry(entryId) },
        onClearHistory = { viewModel.clearHistory() },
      )
    }
  }

  uiState.pendingProfileSwitch?.let { pending ->
    AlertDialog(
      onDismissRequest = viewModel::cancelPendingProfileSwitch,
      title = { Text(stringResource(R.string.profiles_switch_confirm_title)) },
      text = {
        Text(
          "${pending.precheck.reason.orEmpty()}\n\nSwitch to \"${pending.targetProfile.profileName}\"?"
        )
      },
      confirmButton = {
        Button(
          onClick = viewModel::confirmPendingProfileSwitch,
          modifier = Modifier.testTag("browser_confirm_profile_switch_button"),
        ) {
          Text(stringResource(R.string.profiles_switch_confirm_action))
        }
      },
      dismissButton = {
        TextButton(onClick = viewModel::cancelPendingProfileSwitch) {
          Text(stringResource(R.string.profiles_cancel))
        }
      },
      modifier = Modifier.testTag("profile_switch_confirm_dialog"),
    )
  }

  uiState.pendingCloseTabConfirmation?.let { pending ->
    ProtectedTabCloseDialog(
      tabTitle = pending.tab.title.ifBlank { UrlNormalizer.extractHost(pending.tab.url) },
      reasons = pending.protection.reasons,
      onConfirmClose = viewModel::confirmPendingCloseTab,
      onKeepTab = viewModel::cancelPendingCloseTab,
    )
  }

  if (browserFileViewModel != null) {
    val isAutomationRunning = automationState.executionState.status == AutomationExecutionStatus.RUNNING ||
      automationState.executionState.status == AutomationExecutionStatus.VALIDATING ||
      automationState.executionState.status == AutomationExecutionStatus.INITIALIZING
    BrowserNativeDialogsHost(
      fileViewModel = browserFileViewModel,
      fileUiState = fileUiState,
      activeTabId = activeTab?.id,
      activePageUrl = activeTab?.url.orEmpty(),
      navigationGenerationProvider = { profileId, tabId ->
        viewModel.webViewManager.getNavigationGeneration(profileId, tabId)
      },
      isSitePermissionsSheetVisible = isSitePermissionsSheetVisible,
      onDismissSitePermissionsSheet = { isSitePermissionsSheetVisible = false },
      onOpenDownloadsScreen = onNavigateToDownloads,
      launchPickerTrigger = uploadPickerLaunchTrigger,
      mediaVaultViewModel = mediaVaultViewModel,
      isAutomationRunning = isAutomationRunning,
      onOpenMediaVaults = onNavigateToMediaVaults,
    )
  }
}

@Composable
private fun BrowserOmniboxBar(
  activeTab: BrowserTabState?,
  addressInput: String,
  isFocused: Boolean,
  onAddressChanged: (String) -> Unit,
  onFocusChanged: (Boolean) -> Unit,
  onSubmit: () -> Unit,
  onClear: () -> Unit,
  onReloadOrStop: () -> Unit,
  onToggleFullScreen: () -> Unit = {},
) {
  Surface(
    color = MaterialTheme.colorScheme.surface,
    tonalElevation = 2.dp,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
          width = 1.dp,
          color = if (isFocused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
        ),
        modifier = Modifier
          .weight(1f)
          .height(48.dp),
      ) {
        Row(
          modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          val url = activeTab?.url ?: UrlNormalizer.INTERNAL_HOME_URL
          val (securityIcon, securityCd, securityTint) = when {
            activeTab == null || activeTab.isHomePage -> Triple(
              Icons.Rounded.Search,
              stringResource(R.string.browser_security_home_cd),
              MaterialTheme.colorScheme.primary,
            )
            UrlNormalizer.isSecureUrl(url) -> Triple(
              Icons.Rounded.Lock,
              stringResource(R.string.browser_security_https_cd),
              MaterialTheme.colorScheme.secondary,
            )
            else -> Triple(
              Icons.Rounded.LockOpen,
              stringResource(R.string.browser_security_http_cd),
              MaterialTheme.colorScheme.error,
            )
          }

          Icon(
            imageVector = securityIcon,
            contentDescription = securityCd,
            tint = securityTint,
            modifier = Modifier.size(18.dp),
          )

          Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
          ) {
            if (addressInput.isEmpty()) {
              Text(
                text = stringResource(R.string.browser_url_placeholder),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
            BasicTextField(
              value = addressInput,
              onValueChange = onAddressChanged,
              singleLine = true,
              textStyle = TextStyle(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface,
              ),
              cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
              keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Go,
              ),
              keyboardActions = KeyboardActions(
                onGo = { onSubmit() },
              ),
              modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { onFocusChanged(it.isFocused) }
                .testTag("address_bar_input"),
            )
          }

          if (isFocused && addressInput.isNotEmpty()) {
            IconButton(
              onClick = onClear,
              modifier = Modifier
                .size(36.dp)
                .testTag("address_clear_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.browser_clear_url_cd),
                modifier = Modifier.size(18.dp),
              )
            }
          }

          val showGoButton = addressInput.isNotBlank() &&
            (isFocused || activeTab == null || activeTab.isHomePage || addressInput.trim() != activeTab.url)
          if (showGoButton) {
            IconButton(
              onClick = onSubmit,
              modifier = Modifier
                .size(36.dp)
                .testTag("address_go_button"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = stringResource(R.string.browser_go_url_cd),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }
      }

      IconButton(
        onClick = onReloadOrStop,
        enabled = activeTab != null && !activeTab.isHomePage,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("browser_reload_button"),
      ) {
        val isLoading = activeTab?.isLoading == true
        Icon(
          imageVector = if (isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh,
          contentDescription = stringResource(
            if (isLoading) R.string.browser_stop_cd else R.string.browser_reload_cd
          ),
        )
      }

      IconButton(
        onClick = onToggleFullScreen,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("browser_omnibox_fullscreen_button"),
      ) {
        Icon(
          imageVector = Icons.Rounded.Fullscreen,
          contentDescription = stringResource(R.string.browser_fullscreen_enter_cd),
        )
      }
    }
  }
}

@Composable
private fun BrowserActionStrip(
  activeTab: BrowserTabState?,
  activeProfile: BrowserProfile?,
  tabCount: Int,
  isBookmarked: Boolean,
  bookmarkCount: Int = 0,
  activeDownloadCount: Int = 0,
  showFileControls: Boolean = false,
  onBack: () -> Unit,
  onForward: () -> Unit,
  onHome: () -> Unit,
  onToggleBookmark: () -> Unit,
  onOpenBookmarks: () -> Unit = {},
  onOpenHistory: () -> Unit = {},
  onSelectUaMode: (UserAgentMode) -> Unit,
  onOpenDownloads: () -> Unit = {},
  onOpenSitePermissions: () -> Unit = {},
  onOpenProfileSelector: () -> Unit,
  onOpenTabs: () -> Unit,
) {
  Surface(
    color = MaterialTheme.colorScheme.surface,
    modifier = Modifier.fillMaxWidth(),
  ) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
      val showBothModeLabels = maxWidth >= 520.dp
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Row(
          modifier = Modifier
            .weight(1f)
            .horizontalScroll(rememberScrollState()),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(
            onClick = onBack,
            enabled = activeTab?.canGoBack == true,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = stringResource(R.string.browser_back_cd),
            )
          }

          IconButton(
            onClick = onForward,
            enabled = activeTab?.canGoForward == true,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_forward_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
              contentDescription = stringResource(R.string.browser_forward_cd),
            )
          }

          IconButton(
            onClick = onHome,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_home_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Home,
              contentDescription = stringResource(R.string.browser_home_cd),
            )
          }

          IconButton(
            onClick = onToggleBookmark,
            enabled = activeTab != null && !activeTab.isHomePage,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_bookmark_button"),
          ) {
            Icon(
              imageVector = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
              contentDescription = stringResource(
                if (isBookmarked) R.string.browser_bookmark_remove_cd else R.string.browser_bookmark_add_cd
              ),
              tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }

          IconButton(
            onClick = onOpenBookmarks,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_bookmarks_sheet_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Bookmarks,
              contentDescription = stringResource(R.string.browser_bookmarks_open_cd),
              tint = if (bookmarkCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }

          IconButton(
            onClick = onOpenHistory,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_history_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.History,
              contentDescription = stringResource(R.string.browser_history_cd),
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }

          if (showFileControls) {
            IconButton(
              onClick = onOpenDownloads,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("browser_downloads_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.Download,
                contentDescription = stringResource(R.string.browser_downloads_cd),
                tint = if (activeDownloadCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }

            IconButton(
              onClick = onOpenSitePermissions,
              enabled = activeTab != null && !activeTab.isHomePage,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("browser_site_permissions_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.Security,
                contentDescription = stringResource(R.string.browser_site_permissions_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }

        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          BrowserViewModeToggle(
            currentMode = activeTab?.userAgentMode ?: UserAgentMode.MOBILE,
            showBothLabels = showBothModeLabels,
            onSelectMode = onSelectUaMode,
          )

          Surface(
            onClick = onOpenProfileSelector,
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_profile_selector"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 7.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              ProfileAvatarBadge(
                colorHex = activeProfile?.avatarColor ?: ProfileAvatarPalette.colors.first(),
                icon = activeProfile?.avatarIcon ?: ProfileAvatarIcon.PERSON,
                size = 18.dp,
              )
              Text(
                text = "#${activeProfile?.profileNumber ?: 1} ${activeProfile?.profileName ?: "Default"}",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 78.dp),
              )
              Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = stringResource(R.string.browser_profile_cd),
                modifier = Modifier.size(16.dp),
              )
            }
          }

          Surface(
            onClick = onOpenTabs,
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_tabs_button"),
          ) {
            Box(
              modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
              contentAlignment = Alignment.Center,
            ) {
              Text(
                text = tabCount.coerceAtLeast(1).toString(),
                style = MaterialTheme.typography.labelLarge.copy(
                  fontFamily = JetBrainsMonoFontFamily,
                  fontWeight = FontWeight.Bold,
                ),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun BrowserViewModeToggle(
  currentMode: UserAgentMode,
  showBothLabels: Boolean,
  onSelectMode: (UserAgentMode) -> Unit,
  modifier: Modifier = Modifier,
) {
  val isDesktop = currentMode == UserAgentMode.DESKTOP
  val mobileCd = stringResource(R.string.browser_ua_switch_mobile_cd)
  val desktopCd = stringResource(R.string.browser_ua_switch_desktop_cd)

  Box(
    modifier = modifier
      .heightIn(min = 48.dp)
      .testTag("browser_ua_toggle"),
    contentAlignment = Alignment.Center,
  ) {
    Surface(
      shape = RoundedCornerShape(12.dp),
      color = MaterialTheme.colorScheme.surfaceContainerHigh,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.30f)),
      modifier = Modifier.animateContentSize(),
    ) {
      Row(
        modifier = Modifier.padding(2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        ViewModeSegmentButton(
          selected = !isDesktop,
          icon = Icons.Rounded.PhoneAndroid,
          label = stringResource(R.string.browser_ua_mobile),
          showLabel = !isDesktop || showBothLabels,
          contentDescriptionText = mobileCd,
          onClick = { onSelectMode(UserAgentMode.MOBILE) },
          modifier = Modifier.testTag("browser_view_mode_mobile"),
        )
        ViewModeSegmentButton(
          selected = isDesktop,
          icon = Icons.Rounded.Computer,
          label = stringResource(R.string.browser_ua_desktop),
          showLabel = isDesktop || showBothLabels,
          contentDescriptionText = desktopCd,
          onClick = { onSelectMode(UserAgentMode.DESKTOP) },
          modifier = Modifier.testTag("browser_view_mode_desktop"),
        )
      }
    }
  }
}

@Composable
private fun ViewModeSegmentButton(
  selected: Boolean,
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  label: String,
  showLabel: Boolean,
  contentDescriptionText: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val containerColor = if (selected) {
    MaterialTheme.colorScheme.primary
  } else {
    MaterialTheme.colorScheme.surfaceContainerHigh
  }
  val contentColor = if (selected) {
    MaterialTheme.colorScheme.onPrimary
  } else {
    MaterialTheme.colorScheme.onSurfaceVariant
  }

  Row(
    modifier = modifier
      .clip(RoundedCornerShape(9.dp))
      .background(containerColor)
      .clickable(role = Role.Tab, onClick = onClick)
      .semantics {
        this.selected = selected
        this.contentDescription = contentDescriptionText
      }
      .heightIn(min = 34.dp)
      .padding(
        horizontal = if (showLabel) 8.dp else 9.dp,
        vertical = 6.dp,
      ),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = contentColor,
      modifier = Modifier.size(16.dp),
    )
    if (showLabel) {
      Text(
        text = label,
        color = contentColor,
        style = MaterialTheme.typography.labelSmall.copy(
          fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        ),
        maxLines = 1,
      )
    }
  }
}

@Composable
private fun ProfileQuickSwitchSheetContent(
  uiState: BrowserUiState,
  onSelectProfile: (BrowserProfile) -> Unit,
  onManageProfiles: () -> Unit,
) {
  val isSupported = uiState.compatibilityStatus.multiProfileSupported
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp)
      .padding(bottom = 24.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = stringResource(R.string.profiles_selector_title),
        style = MaterialTheme.typography.titleLarge,
      )
      TextButton(
        onClick = onManageProfiles,
        modifier = Modifier.testTag("manage_profiles_sheet_button"),
      ) {
        Text(stringResource(R.string.profiles_manage_link))
      }
    }

    if (!isSupported) {
      Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier.padding(10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.WarningAmber,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onErrorContainer,
          )
          Text(
            text = uiState.compatibilityStatus.fallbackStrategyDescription,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
          )
        }
      }
    }

    LazyColumn(
      verticalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.fillMaxWidth(),
    ) {
      items(uiState.profiles, key = { it.id }) { profile ->
        val isActive = profile.id == uiState.activeProfile?.id
        val count = uiState.tabCountsByProfile[profile.id] ?: 0
        val enabled = isSupported || profile.isDefault
        Card(
          onClick = { if (enabled) onSelectProfile(profile) },
          enabled = enabled,
          colors = CardDefaults.cardColors(
            containerColor = if (isActive) {
              MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
            } else {
              MaterialTheme.colorScheme.surfaceContainer
            }
          ),
          border = if (isActive) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("quick_switch_profile_${profile.id}"),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            ProfileAvatarBadge(
              colorHex = profile.avatarColor,
              icon = profile.avatarIcon,
              size = 38.dp,
            )
            Column(modifier = Modifier.weight(1f)) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Surface(
                  shape = RoundedCornerShape(6.dp),
                  color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                  Text(
                    text = stringResource(R.string.profile_number_badge_fmt, profile.profileNumber),
                    style = MaterialTheme.typography.labelSmall.copy(
                      fontFamily = JetBrainsMonoFontFamily,
                      fontWeight = FontWeight.Bold,
                    ),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                  )
                }
                Text(
                  text = profile.profileName,
                  style = MaterialTheme.typography.titleSmall,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              Text(
                text = "$count ${if (count == 1) "tab" else "tabs"} • ${profile.sessionStatus.name}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            if (isActive) {
              Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = stringResource(R.string.profiles_active_badge),
                tint = MaterialTheme.colorScheme.primary,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun BrowserHomeView(
  activeProfile: BrowserProfile?,
  bookmarks: List<BookmarkEntity>,
  browsingHistory: List<BrowserHistoryEntity>,
  onOpenBookmark: (BookmarkEntity, Int) -> Unit,
  onOpenUrl: (String) -> Unit,
  onOpenBookmarksSheet: () -> Unit,
  onOpenHistorySheet: () -> Unit,
) {
  LazyColumn(
    modifier = Modifier
      .fillMaxSize()
      .testTag("browser_home_view"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    item {
      Box(
        modifier = Modifier
          .widthIn(max = 720.dp)
          .fillMaxWidth()
          .clip(MaterialTheme.shapes.large)
          .background(
            Brush.linearGradient(
              colors = listOf(
                MaterialTheme.colorScheme.primaryContainer,
                MaterialTheme.colorScheme.secondaryContainer,
              )
            )
          ),
      ) {
        val gridColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
        Canvas(modifier = Modifier.matchParentSize()) {
          val step = 28.dp.toPx()
          var x = 0f
          while (x < size.width) {
            drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
            x += step
          }
          var y = 0f
          while (y < size.height) {
            drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            y += step
          }
        }

        Column(
          modifier = Modifier.padding(20.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Surface(
              shape = CircleShape,
              color = MaterialTheme.colorScheme.primary,
            ) {
              Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                  .padding(8.dp)
                  .size(20.dp),
              )
            }
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
            ) {
              Text(
                text = "Profile #${activeProfile?.profileNumber ?: 1}: ${activeProfile?.profileName ?: "Default"}",
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
              )
            }
          }

          Text(
            text = stringResource(R.string.home_headline),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
          )

          Text(
            text = stringResource(R.string.home_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
          )
        }
      }
    }

    item {
      Column(
        modifier = Modifier
          .widthIn(max = 720.dp)
          .fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = stringResource(R.string.home_bookmarks),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
          )
          TextButton(
            onClick = onOpenBookmarksSheet,
            modifier = Modifier.testTag("home_manage_bookmarks_button"),
          ) {
            Text(stringResource(R.string.home_bookmarks_manage))
          }
        }
        if (bookmarks.isEmpty()) {
          Card(
            onClick = onOpenBookmarksSheet,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("home_bookmarks_empty_card"),
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Bookmarks,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = stringResource(R.string.home_bookmarks_empty_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
              )
            }
          }
        } else {
          LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            itemsIndexed(bookmarks, key = { _, bm -> bm.id }) { idx, bookmark ->
              val bookmarkNumber = idx + 1
              Card(
                onClick = { onOpenBookmark(bookmark, bookmarkNumber) },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier
                  .widthIn(min = 140.dp, max = 220.dp)
                  .testTag("bookmark_card_${bookmark.id}"),
              ) {
                Column(
                  modifier = Modifier.padding(12.dp),
                  verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                  ) {
                    Surface(
                      shape = RoundedCornerShape(5.dp),
                      color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                      Text(
                        text = "#$bookmarkNumber",
                        style = MaterialTheme.typography.labelSmall.copy(
                          fontFamily = JetBrainsMonoFontFamily,
                          fontWeight = FontWeight.Bold,
                        ),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                      )
                    }
                    Text(
                      text = bookmark.title,
                      style = MaterialTheme.typography.titleSmall,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                  Text(
                    text = UrlNormalizer.extractHost(bookmark.url),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
              }
            }
          }
        }
      }
    }

    if (browsingHistory.isNotEmpty()) {
      item {
        RecentHistoryHomeSection(
          history = browsingHistory,
          onOpenUrl = onOpenUrl,
          onViewAllHistory = onOpenHistorySheet,
          modifier = Modifier
            .widthIn(max = 720.dp)
            .fillMaxWidth(),
        )
      }
    }

    item {
      Column(
        modifier = Modifier
          .widthIn(max = 720.dp)
          .fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = stringResource(R.string.home_quick_launch),
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onBackground,
        )

        DefaultQuickLaunchSites.items.forEach { site ->
          Card(
            onClick = { onOpenUrl(site.url) },
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("quick_launch_${site.title.lowercase().replace(' ', '_')}"),
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
              Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
              ) {
                Icon(
                  imageVector = Icons.Rounded.Public,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.onPrimaryContainer,
                  modifier = Modifier
                    .padding(10.dp)
                    .size(20.dp),
                )
              }
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = site.title,
                  style = MaterialTheme.typography.titleSmall,
                  color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                  text = site.subtitle,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Text(
                text = UrlNormalizer.extractHost(site.url),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                color = MaterialTheme.colorScheme.primary,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun BrowserErrorView(
  error: BrowserErrorInfo,
  httpsOnlyEnabled: Boolean,
  onRetry: () -> Unit,
  onAllowHttpAndRetry: () -> Unit,
  onViewDiagnostics: () -> Unit,
  onCopyErrorReport: (() -> Unit)? = null,
  onGoHome: () -> Unit,
) {
  var reportCopied by remember(error.failingUrl, error.errorCode) { mutableStateOf(false) }
  Box(
    modifier = Modifier
      .fillMaxSize()
      .padding(24.dp)
      .testTag("browser_error_view"),
    contentAlignment = Alignment.Center,
  ) {
    Card(
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.3f)),
      modifier = Modifier
        .widthIn(max = 520.dp)
        .fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.errorContainer,
          ) {
            Icon(
              imageVector = Icons.Rounded.ErrorOutline,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.error,
              modifier = Modifier
                .padding(10.dp)
                .size(24.dp),
            )
          }
          Text(
            text = stringResource(R.string.error_page_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }

        Text(
          text = error.description,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Surface(
          shape = RoundedCornerShape(10.dp),
          color = MaterialTheme.colorScheme.surfaceContainer,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Text(
              text = "${stringResource(R.string.error_page_code_label)}: ${error.errorCode}",
              style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
              color = MaterialTheme.colorScheme.error,
            )
            Text(
              text = error.failingUrl,
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        if (httpsOnlyEnabled && error.failingUrl.startsWith("https://", ignoreCase = true)) {
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = stringResource(R.string.error_page_https_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
              )
              OutlinedButton(
                onClick = onAllowHttpAndRetry,
                modifier = Modifier
                  .fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .testTag("error_allow_http_button"),
              ) {
                Text(stringResource(R.string.error_page_allow_http_retry))
              }
            }
          }
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          OutlinedButton(
            onClick = onGoHome,
            modifier = Modifier
              .weight(1f)
              .minimumInteractiveComponentSize()
              .testTag("error_home_button"),
          ) {
            Text(stringResource(R.string.error_page_home))
          }
          Button(
            onClick = onRetry,
            modifier = Modifier
              .weight(1f)
              .minimumInteractiveComponentSize()
              .testTag("error_retry_button"),
          ) {
            Text(stringResource(R.string.error_page_retry))
          }
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          if (onCopyErrorReport != null) {
            TextButton(
              onClick = {
                onCopyErrorReport()
                reportCopied = true
              },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("error_copy_report_button"),
            ) {
              Text(
                stringResource(
                  if (reportCopied) R.string.error_page_copied_report else R.string.error_page_copy_report
                )
              )
            }
          }
          TextButton(
            onClick = onViewDiagnostics,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("error_view_diagnostics_button"),
          ) {
            Text(stringResource(R.string.error_page_view_diagnostics))
          }
        }
      }
    }
  }
}
