package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.viewmodel.AutomationViewModel
import com.example.viewmodel.BrowserViewModel
import com.example.viewmodel.SettingsViewModel
import java.text.DateFormat
import java.util.Date

enum class HistoryScreenTab {
  AUTOMATION_RUNS,
  WEBSITE_HISTORY,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExecutionHistoryScreen(
  viewModel: AutomationViewModel,
  onNavigateToRecordings: () -> Unit,
  settingsViewModel: SettingsViewModel? = null,
  browserViewModel: BrowserViewModel? = null,
  onNavigateToBrowser: () -> Unit = {},
  initialTab: HistoryScreenTab = HistoryScreenTab.AUTOMATION_RUNS,
  initialTabRequestId: Int = 0,
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val browserUiState = browserViewModel?.uiState?.collectAsStateWithLifecycle()?.value
  val selectedProfileHistory = browserViewModel?.selectedProfileHistory?.collectAsStateWithLifecycle()?.value.orEmpty()
  val dateFmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
  var activeTab by remember { mutableStateOf(initialTab) }
  var websiteSearchQuery by remember { mutableStateOf("") }

  LaunchedEffect(initialTabRequestId) {
    if (initialTabRequestId > 0) {
      activeTab = initialTab
    }
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
      .testTag("execution_history_screen"),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    if (browserViewModel != null) {
      SingleChoiceSegmentedButtonRow(
        modifier = Modifier
          .widthIn(max = 760.dp)
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 10.dp)
          .testTag("history_mode_switcher"),
      ) {
        SegmentedButton(
          selected = activeTab == HistoryScreenTab.AUTOMATION_RUNS,
          onClick = { activeTab = HistoryScreenTab.AUTOMATION_RUNS },
          shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
          icon = {
            Icon(
              imageVector = Icons.Rounded.History,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
          },
          modifier = Modifier.testTag("history_tab_automation_runs"),
        ) {
          Text(
            text = stringResource(R.string.history_tab_automation_runs),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        SegmentedButton(
          selected = activeTab == HistoryScreenTab.WEBSITE_HISTORY,
          onClick = { activeTab = HistoryScreenTab.WEBSITE_HISTORY },
          shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
          icon = {
            Icon(
              imageVector = Icons.Rounded.Language,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
          },
          modifier = Modifier.testTag("history_tab_website_history"),
        ) {
          Text(
            text = stringResource(R.string.history_tab_website_history),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }

    if (browserViewModel != null && browserUiState != null && activeTab == HistoryScreenTab.WEBSITE_HISTORY) {
      ProfileWebsiteHistoryPane(
        profiles = browserUiState.profiles,
        activeProfileId = browserUiState.activeProfile?.id,
        selectedProfileId = browserUiState.selectedHistoryProfileId,
        entries = selectedProfileHistory,
        searchQuery = websiteSearchQuery,
        onSelectProfile = browserViewModel::selectHistoryProfile,
        onSearchQueryChanged = { websiteSearchQuery = it },
        onOpenEntry = { url, inNewTab, profileId ->
          browserViewModel.openHistoryUrl(
            url = url,
            inNewTab = inNewTab,
            targetProfileId = profileId,
          )
          onNavigateToBrowser()
        },
        onDeleteEntry = { entryId, profileId ->
          browserViewModel.deleteHistoryEntry(entryId = entryId, profileId = profileId)
        },
        onClearHistory = { profileId ->
          browserViewModel.clearHistory(profileId = profileId)
        },
        onOpenBrowser = onNavigateToBrowser,
        modifier = Modifier.weight(1f),
      )
    } else {
      LazyColumn(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .testTag("execution_history_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
      item {
        Column(
          modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(
            text = stringResource(R.string.exec_history_title),
            style = MaterialTheme.typography.headlineSmall,
          )
          Text(
            text = stringResource(R.string.exec_history_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      if (settingsViewModel != null) {
        item {
          DiagnosticsExportHostCard(
            settingsViewModel = settingsViewModel,
            compact = true,
          )
        }
      }

      if (uiState.executionState.status != com.uab.automation.AutomationExecutionStatus.IDLE) {
        item {
          ExecutionProgressCard(
            state = uiState.executionState,
            onPause = viewModel::pauseExecution,
            onResume = viewModel::resumeExecution,
            onCancel = viewModel::cancelExecution,
            onInspectHistory = viewModel::openHistoryDetail,
            onDismissTerminal = viewModel::dismissTerminalStatus,
            modifier = Modifier.widthIn(max = 760.dp),
          )
        }
      }

      if (uiState.executionHistory.isEmpty()) {
        item {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
            modifier = Modifier
              .widthIn(max = 760.dp)
              .fillMaxWidth()
              .testTag("execution_history_empty"),
          ) {
            Column(
              modifier = Modifier.padding(24.dp),
              verticalArrangement = Arrangement.spacedBy(12.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                Icon(
                  imageVector = Icons.Rounded.History,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier
                    .padding(12.dp)
                    .size(26.dp),
                )
              }
              Text(
                text = stringResource(R.string.exec_history_empty_title),
                style = MaterialTheme.typography.titleMedium,
              )
              Text(
                text = stringResource(R.string.exec_history_empty_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Button(
                onClick = onNavigateToRecordings,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("execution_history_open_recordings"),
              ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.exec_history_open_recordings))
              }
            }
          }
        }
      } else {
        items(uiState.executionHistory, key = { it.executionId }) { session ->
          val isFailed = session.finalStatus == "FAILED"
          Card(
            onClick = { viewModel.openHistoryDetail(session.executionId) },
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(
              1.dp,
              if (isFailed) MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
              else MaterialTheme.colorScheme.outline.copy(alpha = 0.22f),
            ),
            modifier = Modifier
              .widthIn(max = 760.dp)
              .fillMaxWidth()
              .testTag("execution_history_card_${session.executionId}"),
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Text(
                    text = session.recordingName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                  )
                  Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = when (session.finalStatus) {
                      "COMPLETED" -> MaterialTheme.colorScheme.primaryContainer
                      "FAILED" -> MaterialTheme.colorScheme.errorContainer
                      else -> MaterialTheme.colorScheme.surfaceVariant
                    },
                  ) {
                    Text(
                      text = session.finalStatus,
                      style = MaterialTheme.typography.labelSmall,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                  }
                }
                val skippedSuffix = if (session.skippedActionCount > 0) " • ${session.skippedActionCount} skipped" else ""
                Text(
                  text = "${session.successfulActionCount}/${session.totalActionCount} succeeded$skippedSuffix • ${session.failedActionCount} failed • ${dateFmt.format(Date(session.startedAtMillis))}",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val failureSummary = session.failureSummary
                if (!failureSummary.isNullOrBlank()) {
                  Text(
                    text = failureSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
              }
              IconButton(
                onClick = { viewModel.deleteHistoryEntry(session.executionId) },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("execution_history_delete_${session.executionId}"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Delete,
                  contentDescription = stringResource(R.string.exec_delete_history_cd),
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }
      }
      }
    }
  }

  uiState.selectedHistoryExecution?.let { selected ->
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = viewModel::closeHistoryDetail,
      sheetState = sheetState,
      modifier = Modifier.testTag("execution_history_detail_sheet"),
    ) {
      ExecutionHistoryDetailSheetContent(
        execution = selected,
        actionResults = uiState.selectedHistoryActionResults,
        diagnostics = uiState.selectedHistoryDiagnostics,
        onClose = viewModel::closeHistoryDetail,
      )
    }
  }
}
