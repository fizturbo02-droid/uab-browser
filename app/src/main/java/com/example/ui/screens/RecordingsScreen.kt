package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.AdsClick
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ControlPointDuplicate
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Label
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.AutomationUiState
import com.example.viewmodel.AutomationViewModel
import com.example.viewmodel.CopiedElementItem
import com.example.viewmodel.ExtractionUiState
import com.example.viewmodel.ExtractionViewModel
import com.example.viewmodel.FlexibleStepSpec
import com.example.viewmodel.RecorderUiState
import com.example.viewmodel.RecorderViewModel
import com.example.viewmodel.SlideDirection
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import com.example.viewmodel.VisualInspectorUiState
import com.example.viewmodel.VisualInspectorViewModel
import com.example.viewmodel.WorkflowUiState
import com.example.viewmodel.WorkflowViewModel
import com.uab.automation.ActionExecutionStatus
import com.uab.automation.AutomationActionResult
import com.uab.automation.AutomationExecutionState
import com.uab.automation.AutomationExecutionStatus
import com.uab.automation.AutomationResult
import com.uab.conditions.ConditionDefinition
import com.uab.conditions.ConditionExpressionParser
import com.uab.core.AppResult
import com.uab.core.UrlNormalizer
import com.uab.extraction.ExtractionDefinition
import com.uab.extraction.ExtractionFailurePolicy
import com.uab.inspector.SelectorType
import com.uab.recorder.ElementReidentificationOutcome
import com.uab.recorder.ElementReidentificationResult
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordingBlockIntegrityValidator
import com.uab.recorder.RecordingDraft
import com.uab.visual.VisualSelectorDefinition
import com.uab.workflow.WorkflowMetadata
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingsScreen(
  viewModel: RecorderViewModel,
  onNavigateToBrowser: () -> Unit,
  automationViewModel: AutomationViewModel? = null,
  extractionViewModel: ExtractionViewModel? = null,
  visualInspectorViewModel: VisualInspectorViewModel? = null,
  workflowViewModel: WorkflowViewModel? = null,
  onNavigateToExtraction: () -> Unit = {},
  onNavigateToWorkflows: () -> Unit = {},
  onNavigateToScripts: () -> Unit = {},
  onNavigateToMediaVaults: () -> Unit = {},
  onOpenWorkflowEditor: (String) -> Unit = {},
  onContinueRecordingWorkflow: (workflowId: String, name: String) -> Unit = { _, _ -> },
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val automationState = automationViewModel?.uiState?.collectAsStateWithLifecycle()?.value ?: AutomationUiState()
  val extractionState = extractionViewModel?.uiState?.collectAsStateWithLifecycle()?.value ?: ExtractionUiState()
  val visualState = visualInspectorViewModel?.uiState?.collectAsStateWithLifecycle()?.value ?: VisualInspectorUiState()
  val workflowState = workflowViewModel?.uiState?.collectAsStateWithLifecycle()?.value ?: WorkflowUiState()
  val openDraft = uiState.openDraft

  BackHandler(enabled = openDraft != null) {
    viewModel.closeRecordingEditor()
  }

  val combinedError = uiState.errorMessage ?: automationState.uiErrorMessage ?: workflowState.errorMessage
  val combinedFeedback = uiState.feedbackMessage ?: automationState.uiFeedbackMessage ?: workflowState.feedbackMessage

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
      .testTag("recordings_screen"),
  ) {
    AnimatedVisibility(visible = !combinedError.isNullOrBlank()) {
      Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("recordings_error_banner"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = combinedError.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.weight(1f),
          )
          TextButton(
            onClick = {
              viewModel.dismissMessages()
              automationViewModel?.dismissMessages()
              workflowViewModel?.dismissMessages()
            },
          ) {
            Text("Dismiss")
          }
        }
      }
    }

    AnimatedVisibility(visible = !combinedFeedback.isNullOrBlank() && combinedError.isNullOrBlank()) {
      Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("recordings_feedback_banner"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = combinedFeedback.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.weight(1f),
          )
          TextButton(
            onClick = {
              viewModel.dismissMessages()
              automationViewModel?.dismissMessages()
              workflowViewModel?.dismissMessages()
            },
          ) {
            Text("OK")
          }
        }
      }
    }

    if (openDraft != null) {
      val draftHistory = remember(openDraft.id, automationState.executionHistory) {
        automationState.executionHistory.filter { it.recordingId == openDraft.id }.take(5)
      }
      RecordingEditorView(
        draft = openDraft,
        uiState = uiState,
        executionState = automationState.executionState,
        recentRuns = draftHistory,
        canRunRecording = automationViewModel != null,
        onBack = viewModel::closeRecordingEditor,
        onRename = { name, desc -> viewModel.renameRecording(openDraft.id, name, desc) },
        onContinueRecording = { viewModel.continueRecordingDraft(openDraft.id, onNavigateToBrowser) },
        onDuplicateRecording = { newName -> viewModel.duplicateRecording(openDraft.id, newName) },
        onCopyRecordingIntoTarget = { targetId -> viewModel.copyRecordingIntoAnother(openDraft.id, targetId) },
        onUpdateStartUrl = { url -> viewModel.updateRecordingStartUrl(openDraft.id, url) },
        onSaveDraft = viewModel::saveOpenDraftSnapshot,
        onRunRecording = { automationViewModel?.prepareExecutionForRecording(openDraft.id) },
        onPauseExecution = { automationViewModel?.pauseExecution() },
        onResumeExecution = { automationViewModel?.resumeExecution() },
        onCancelExecution = { automationViewModel?.cancelExecution() },
        onDismissTerminalExecution = { automationViewModel?.dismissTerminalStatus() },
        onInspectExecutionHistory = { execId -> automationViewModel?.openHistoryDetail(execId) },
        onDeleteRecording = { viewModel.deleteRecording(openDraft.id) },
        onEditActionDescription = { actionId, desc ->
          viewModel.editActionDescription(openDraft.id, actionId, desc)
        },
        onMoveAction = { actionId, moveUp -> viewModel.moveAction(openDraft.id, actionId, moveUp) },
        onDeleteAction = { actionId -> viewModel.deleteAction(openDraft.id, actionId) },
        onInspectAction = viewModel::inspectActionDetails,
        onValidateAction = viewModel::validateActionReidentification,
        onAddManualWait = { sel, type, timeout, label ->
          viewModel.addManualWaitForElement(openDraft.id, sel, type, timeout, label)
        },
        extractionDefinitions = extractionState.definitions,
        onAddExtractStep = { defId, defName, outVar, policy ->
          viewModel.addExtractDataStep(openDraft.id, defId, defName, outVar, policy)
        },
        visualSelectors = visualState.savedSelectors,
        onAddVisualStep = { selector ->
          viewModel.addVisualClickStep(openDraft.id, selector)
        },
        onAddConditionBlock = { def, customDesc, insertIdx ->
          viewModel.insertConditionalBlock(openDraft.id, def, customDesc, insertIdx)
        },
        onAddElseIfBranch = { blockId, def, customDesc ->
          viewModel.insertElseIfBranch(openDraft.id, blockId, def, customDesc)
        },
        onAddElseBranch = { blockId ->
          viewModel.insertElseBranch(openDraft.id, blockId)
        },
        onUpdateConditionStep = { actionId, def, customDesc ->
          viewModel.updateConditionStep(openDraft.id, actionId, def, customDesc)
        },
        onDeleteConditionalBlock = { actionId, deleteEntireBlock ->
          viewModel.deleteConditionalBlock(openDraft.id, actionId, deleteEntireBlock)
        },
        onDeleteLoopBlock = { actionId, deleteEntireBlock ->
          viewModel.deleteLoopBlock(openDraft.id, actionId, deleteEntireBlock)
        },
        onNavigateToExtraction = onNavigateToExtraction,
        onNavigateToBrowser = onNavigateToBrowser,
        onPickElementFromBrowser = {
          viewModel.startPickElementFromWorkspace()
          onNavigateToBrowser()
        },
        onSelectCopiedHistoryItem = viewModel::selectCopiedElement,
        onClearCopiedElement = viewModel::clearCopiedElement,
        onCopyActionTarget = { action ->
          viewModel.copyTargetToClipboard(action.target, action.payload.pageUrl)
        },
        onDuplicateAction = { actionId ->
          viewModel.duplicateAction(openDraft.id, actionId)
        },
        onAddFlexibleStep = { spec ->
          viewModel.addFlexibleStep(
            recordingId = openDraft.id,
            spec = spec,
            autoCreateDraftIfMissing = false,
          )
        },
      )
    } else {
      RecordingsListView(
        uiState = uiState,
        workflowState = workflowState,
        workflowViewModel = workflowViewModel,
        executionState = automationState.executionState,
        canRunRecording = automationViewModel != null,
        onToggleShowAllProfiles = viewModel::setShowAllProfiles,
        onOpenRecording = viewModel::openRecording,
        onContinueRecording = { id -> viewModel.continueRecordingDraft(id, onNavigateToBrowser) },
        onRenameRecording = { id, name, desc -> viewModel.renameRecording(id, name, desc) },
        onDuplicateRecording = { id, newName -> viewModel.duplicateRecording(id, newName) },
        onCopyRecordingIntoTarget = { srcId, dstId -> viewModel.copyRecordingIntoAnother(srcId, dstId) },
        onRunRecording = { recordingId -> automationViewModel?.prepareExecutionForRecording(recordingId) },
        onPauseExecution = { automationViewModel?.pauseExecution() },
        onResumeExecution = { automationViewModel?.resumeExecution() },
        onCancelExecution = { automationViewModel?.cancelExecution() },
        onDismissTerminalExecution = { automationViewModel?.dismissTerminalStatus() },
        onInspectExecutionHistory = { execId -> automationViewModel?.openHistoryDetail(execId) },
        onDeleteRecording = viewModel::deleteRecording,
        onNavigateToBrowser = onNavigateToBrowser,
        onNavigateToExtraction = onNavigateToExtraction,
        onNavigateToWorkflows = onNavigateToWorkflows,
        onNavigateToScripts = onNavigateToScripts,
        onNavigateToMediaVaults = onNavigateToMediaVaults,
        onOpenWorkflowEditor = onOpenWorkflowEditor,
        onContinueRecordingWorkflow = onContinueRecordingWorkflow,
        onPickElementFromBrowser = {
          viewModel.startPickElementFromWorkspace()
          onNavigateToBrowser()
        },
        onCreateNewFlow = { name, desc, startUrl ->
          viewModel.createNewFlowDraft(name, desc, startUrl)
        },
        onSelectCopiedHistoryItem = viewModel::selectCopiedElement,
        onClearCopiedElement = viewModel::clearCopiedElement,
        onAddFlexibleStepToNewOrLatest = { spec ->
          viewModel.addFlexibleStep(
            recordingId = null,
            spec = spec,
            autoCreateDraftIfMissing = true,
          )
        },
      )
    }
  }

  uiState.inspectedAction?.let { action ->
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = viewModel::closeActionDetails,
      sheetState = sheetState,
      modifier = Modifier.testTag("action_detail_sheet"),
    ) {
      ActionDetailSheetContent(
        action = action,
        validation = uiState.validationResults[action.id],
        onClose = viewModel::closeActionDetails,
      )
    }
  }

  automationState.preRunValidationReport?.let { report ->
    PreRunValidationDialog(
      report = report,
      onStartExecution = {
        automationViewModel?.confirmAndStartExecution(
          onStartedNavigateToBrowser = onNavigateToBrowser,
        )
      },
      onDismiss = { automationViewModel?.dismissPreRunDialog() },
    )
  }

  automationState.selectedHistoryExecution?.let { selectedExec ->
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = { automationViewModel?.closeHistoryDetail() },
      sheetState = sheetState,
      modifier = Modifier.testTag("recording_execution_history_sheet"),
    ) {
      ExecutionHistoryDetailSheetContent(
        execution = selectedExec,
        actionResults = automationState.selectedHistoryActionResults,
        diagnostics = automationState.selectedHistoryDiagnostics,
        onClose = { automationViewModel?.closeHistoryDetail() },
      )
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordingsListView(
  uiState: RecorderUiState,
  workflowState: WorkflowUiState,
  workflowViewModel: WorkflowViewModel?,
  executionState: AutomationExecutionState,
  canRunRecording: Boolean,
  onToggleShowAllProfiles: (Boolean) -> Unit,
  onOpenRecording: (String) -> Unit,
  onContinueRecording: (String) -> Unit,
  onRenameRecording: (String, String, String) -> Unit,
  onDuplicateRecording: (String, String) -> Unit,
  onCopyRecordingIntoTarget: (String, String) -> Unit,
  onRunRecording: (String) -> Unit,
  onPauseExecution: () -> Unit,
  onResumeExecution: () -> Unit,
  onCancelExecution: () -> Unit,
  onDismissTerminalExecution: () -> Unit,
  onInspectExecutionHistory: (String) -> Unit,
  onDeleteRecording: (String) -> Unit,
  onNavigateToBrowser: () -> Unit,
  onNavigateToExtraction: () -> Unit = {},
  onNavigateToWorkflows: () -> Unit = {},
  onNavigateToScripts: () -> Unit = {},
  onNavigateToMediaVaults: () -> Unit = {},
  onOpenWorkflowEditor: (String) -> Unit = {},
  onContinueRecordingWorkflow: (workflowId: String, name: String) -> Unit = { _, _ -> },
  onPickElementFromBrowser: () -> Unit = onNavigateToBrowser,
  onCreateNewFlow: (String, String, String) -> Unit = { _, _, _ -> },
  onSelectCopiedHistoryItem: (String) -> Unit = {},
  onClearCopiedElement: () -> Unit = {},
  onAddFlexibleStepToNewOrLatest: (FlexibleStepSpec) -> Unit = {},
) {
  var selectedTab by remember { mutableStateOf(AutomationsHubTab.RECORDED) }
  var recordedSearchQuery by remember { mutableStateOf("") }
  var pendingDelete by remember { mutableStateOf<RecordingDraft?>(null) }
  var pendingRename by remember { mutableStateOf<RecordingDraft?>(null) }
  var pendingCopy by remember { mutableStateOf<RecordingDraft?>(null) }
  var showNewFlowDialog by remember { mutableStateOf(false) }
  var listBuilderRequest by remember { mutableStateOf<Pair<CopiedElementItem?, RecordedActionType>?>(null) }
  var showCreateWorkflowDialog by remember { mutableStateOf(false) }
  var pendingRenameWorkflow by remember { mutableStateOf<WorkflowMetadata?>(null) }
  var pendingCopyWorkflow by remember { mutableStateOf<WorkflowMetadata?>(null) }
  var pendingDeleteWorkflow by remember { mutableStateOf<WorkflowMetadata?>(null) }
  val isExecutionBusy = executionState.status.isActive()

  val filteredRecordings = remember(uiState.savedRecordings, recordedSearchQuery) {
    val q = recordedSearchQuery.trim()
    if (q.isEmpty()) uiState.savedRecordings
    else uiState.savedRecordings.filter {
      it.name.contains(q, ignoreCase = true) ||
        it.startUrl.contains(q, ignoreCase = true) ||
        it.description.contains(q, ignoreCase = true)
    }
  }

  LazyColumn(
    modifier = Modifier
      .fillMaxSize()
      .testTag("recordings_list"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    item {
      AutomationsHubHeader(
        selectedTab = selectedTab,
        recordedCount = uiState.savedRecordings.size,
        workflowCount = workflowState.workflows.size,
        hasCopiedElement = uiState.copiedElement != null,
        onSelectTab = { selectedTab = it },
      )
    }

    if (executionState.status != AutomationExecutionStatus.IDLE) {
      item {
        ExecutionProgressCard(
          state = executionState,
          onPause = onPauseExecution,
          onResume = onResumeExecution,
          onCancel = onCancelExecution,
          onInspectHistory = onInspectExecutionHistory,
          onDismissTerminal = onDismissTerminalExecution,
          modifier = Modifier.widthIn(max = 760.dp),
        )
      }
    }

    when (selectedTab) {
      AutomationsHubTab.RECORDED -> {
        item {
          Column(
            modifier = Modifier
              .widthIn(max = 760.dp)
              .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            AutomationsSectionHeaderCard(
              title = stringResource(R.string.recorded_workflows_section_title),
              subtitle = stringResource(R.string.recorded_workflows_section_subtitle),
              count = uiState.savedRecordings.size,
              icon = Icons.Rounded.FiberManualRecord,
              action = {
                Button(
                  onClick = { showNewFlowDialog = true },
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("recorded_workflows_new_flow_button"),
                ) {
                  Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(Modifier.width(4.dp))
                  Text(stringResource(R.string.workspace_new_flow), maxLines = 1)
                }
              },
            )

            OutlinedTextField(
              value = recordedSearchQuery,
              onValueChange = { recordedSearchQuery = it },
              label = { Text(stringResource(R.string.recorded_workflows_search_label)) },
              leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
              trailingIcon = {
                if (recordedSearchQuery.isNotEmpty()) {
                  IconButton(onClick = { recordedSearchQuery = "" }) {
                    Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                  }
                }
              },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("recorded_workflows_search_input"),
            )

            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              FilterChip(
                selected = !uiState.showAllProfiles,
                onClick = { onToggleShowAllProfiles(false) },
                label = { Text("${stringResource(R.string.recordings_filter_active)}: ${uiState.activeProfileName}") },
                modifier = Modifier.testTag("recordings_filter_active_profile"),
              )
              FilterChip(
                selected = uiState.showAllProfiles,
                onClick = { onToggleShowAllProfiles(true) },
                label = { Text(stringResource(R.string.recordings_filter_all)) },
                modifier = Modifier.testTag("recordings_filter_all_profiles"),
              )
            }
          }
        }

        if (uiState.savedRecordings.isEmpty()) {
          item {
            Card(
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
              modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth()
                .testTag("recordings_empty_state"),
            ) {
              Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
              ) {
                Surface(
                  shape = CircleShape,
                  color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                  Icon(
                    imageVector = Icons.Rounded.FiberManualRecord,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                      .padding(12.dp)
                      .size(26.dp),
                  )
                }
                Text(
                  text = stringResource(R.string.recordings_empty_title),
                  style = MaterialTheme.typography.titleMedium,
                )
                Text(
                  text = stringResource(R.string.recordings_empty_desc),
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                  onClick = onNavigateToBrowser,
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("recordings_open_browser_button"),
                ) {
                  Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(stringResource(R.string.recordings_open_browser))
                }
              }
            }
          }
        } else if (filteredRecordings.isEmpty()) {
          item {
            Card(
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
              modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth(),
            ) {
              Text(
                text = stringResource(R.string.recorded_workflows_no_match, recordedSearchQuery.trim()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(20.dp),
              )
            }
          }
        } else {
          itemsIndexed(filteredRecordings, key = { _, item -> item.id }) { _, draft ->
            Card(
              onClick = { onOpenRecording(draft.id) },
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)),
          modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth()
            .testTag("recording_card_${draft.id}"),
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Text(
                    text = draft.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                  )
                  Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                  ) {
                    Text(
                      text = "${draft.actionCount} ${if (draft.actionCount == 1) "step" else "steps"}",
                      style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                      color = MaterialTheme.colorScheme.onPrimaryContainer,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                  }
                }
                Text(
                  text = "${draft.status.displayName} • ${UrlNormalizer.extractHost(draft.startUrl).ifBlank { "Webpage" }} • ${formatShortTimestamp(draft.updatedAtMillis)}",
                  style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }

            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              if (canRunRecording) {
                Button(
                  onClick = { onRunRecording(draft.id) },
                  enabled = draft.actionCount > 0 && !isExecutionBusy,
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("run_recording_button_${draft.id}"),
                ) {
                  Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text("Run")
                }
              }
              OutlinedButton(
                onClick = { onContinueRecording(draft.id) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("continue_record_button_${draft.id}"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.FiberManualRecord,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.error,
                  modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.action_continue_recording))
              }
              IconButton(
                onClick = { pendingRename = draft },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("rename_recording_button_${draft.id}"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Edit,
                  contentDescription = stringResource(R.string.action_rename_automation_cd),
                )
              }
              IconButton(
                onClick = { pendingCopy = draft },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("copy_recording_button_${draft.id}"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.ContentCopy,
                  contentDescription = stringResource(R.string.action_copy_automation_cd),
                )
              }
              IconButton(
                onClick = { pendingDelete = draft },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("delete_recording_button_${draft.id}"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Delete,
                  contentDescription = stringResource(R.string.editor_delete_recording),
                  tint = MaterialTheme.colorScheme.error,
                )
              }
            }
          }
        }
        }
        }
      }

      AutomationsHubTab.WORKFLOWS -> {
        item {
          VisualWorkflowsTabHeaderControls(
            workflowState = workflowState,
            onSearchQueryChange = { workflowViewModel?.setSearchQuery(it) },
            onToggleShowAllProfiles = { workflowViewModel?.setShowAllProfiles(it) },
            onCreateWorkflow = { showCreateWorkflowDialog = true },
            onOpenFullManager = onNavigateToWorkflows,
          )
        }
        if (workflowState.workflows.isEmpty()) {
          item {
            VisualWorkflowsEmptyStateCard(
              onCreateWorkflow = { showCreateWorkflowDialog = true },
              onOpenFullManager = onNavigateToWorkflows,
            )
          }
        } else {
          itemsIndexed(workflowState.workflows, key = { _, wf -> wf.id }) { _, workflow ->
            WorkflowListCard(
              metadata = workflow,
              isExecutionBusy = workflowState.executionState.status.isActive() || isExecutionBusy,
              onEdit = {
                if (workflowViewModel != null) {
                  workflowViewModel.openWorkflow(workflow.id) {
                    onOpenWorkflowEditor(workflow.id)
                  }
                } else {
                  onNavigateToWorkflows()
                }
              },
              onRun = { workflowViewModel?.prepareRunWorkflowById(workflow.id, workflow.revision) },
              onContinueRecording = { onContinueRecordingWorkflow(workflow.id, workflow.name) },
              onRename = { pendingRenameWorkflow = workflow },
              onCopyWorkflow = { pendingCopyWorkflow = workflow },
              onExport = onNavigateToWorkflows,
              onDelete = { pendingDeleteWorkflow = workflow },
            )
          }
        }
      }

      AutomationsHubTab.TOOLS -> {
        item {
          AutomationsSectionHeaderCard(
            title = stringResource(R.string.automations_tools_section_title),
            subtitle = stringResource(R.string.automations_tools_section_subtitle),
            icon = Icons.Rounded.Tune,
          )
        }
        item {
          BrowserConnectedWorkspaceBar(
            activeProfileName = uiState.activeProfileName,
            activePageUrl = uiState.activePageUrl,
            isOnWebPage = uiState.isOnWebPage,
            onPickElementFromBrowser = onPickElementFromBrowser,
            onCreateNewFlow = { showNewFlowDialog = true },
            onOpenBrowser = onNavigateToBrowser,
            modifier = Modifier.widthIn(max = 760.dp),
          )
        }
        item {
          CopiedElementClipboardCard(
            copiedElement = uiState.copiedElement,
            copiedHistory = uiState.copiedElementsHistory,
            onSelectCopiedHistoryItem = onSelectCopiedHistoryItem,
            onClearCopied = onClearCopiedElement,
            onQuickAddClick = { copied ->
              onAddFlexibleStepToNewOrLatest(
                FlexibleStepSpec(
                  actionType = RecordedActionType.CLICK,
                  target = copied.target,
                  manualSelector = copied.selectorPreview,
                  smartObjectHint = copied.displayLabel,
                )
              )
            },
            onQuickAddWait = { copied ->
              onAddFlexibleStepToNewOrLatest(
                FlexibleStepSpec(
                  actionType = RecordedActionType.WAIT_FOR_ELEMENT,
                  target = copied.target,
                  manualSelector = copied.selectorPreview,
                  smartObjectHint = copied.displayLabel,
                )
              )
            },
            onOpenBuilderForCopied = { copied, type ->
              listBuilderRequest = copied to type
            },
            onPickFromBrowser = onPickElementFromBrowser,
            modifier = Modifier.widthIn(max = 760.dp),
          )
        }
        item {
          AutomationToolCardsGroup(
            onNavigateToWorkflows = onNavigateToWorkflows,
            onNavigateToScripts = onNavigateToScripts,
            onNavigateToExtraction = onNavigateToExtraction,
            onNavigateToMediaVaults = onNavigateToMediaVaults,
          )
        }
      }
    }
  }

  pendingRename?.let { target ->
    RenameAutomationDialog(
      initialName = target.name,
      initialDescription = target.description,
      onConfirm = { newName, newDesc ->
        onRenameRecording(target.id, newName, newDesc)
        pendingRename = null
      },
      onDismiss = { pendingRename = null },
    )
  }

  pendingCopy?.let { source ->
    CopyAutomationFlowDialog(
      source = source,
      allRecordings = uiState.savedRecordings,
      onDuplicateAsNew = { newName ->
        onDuplicateRecording(source.id, newName)
        pendingCopy = null
      },
      onCopyIntoTarget = { targetId ->
        onCopyRecordingIntoTarget(source.id, targetId)
        pendingCopy = null
      },
      onDismiss = { pendingCopy = null },
    )
  }

  pendingDelete?.let { target ->
    AlertDialog(
      onDismissRequest = { pendingDelete = null },
      title = { Text("Delete Recording Draft?") },
      text = { Text("Permanently remove \"${target.name}\" and all ${target.actionCount} recorded steps?") },
      confirmButton = {
        Button(
          onClick = {
            onDeleteRecording(target.id)
            pendingDelete = null
          },
          modifier = Modifier.testTag("confirm_delete_recording_button"),
        ) {
          Text("Delete")
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
      },
    )
  }

  if (showNewFlowDialog) {
    val host = UrlNormalizer.extractHost(uiState.activePageUrl)
      .takeIf { uiState.isOnWebPage && it.isNotBlank() && it != "Start Page" }
    val suggested = if (host != null) "$host Automation" else "New Automation Flow"
    NewAutomationFlowDialog(
      suggestedName = suggested,
      suggestedStartUrl = if (uiState.isOnWebPage) uiState.activePageUrl else "",
      onDismiss = { showNewFlowDialog = false },
      onCreate = onCreateNewFlow,
    )
  }

  listBuilderRequest?.let { (copied, initialType) ->
    val profileJobs = remember(uiState.savedRecordings, uiState.activeProfileId) {
      uiState.savedRecordings.filter { it.profileId == uiState.activeProfileId }
    }
    FlexibleStepBuilderDialog(
      initialActionType = initialType,
      initialCopiedElement = copied,
      copiedElement = uiState.copiedElement,
      copiedHistory = uiState.copiedElementsHistory,
      availableJobs = profileJobs,
      availableProfiles = uiState.availableProfiles,
      availableTabs = uiState.activeProfileTabs,
      availableBookmarks = uiState.universalBookmarks,
      availableConditionVariables = uiState.availableConditionVariables,
      onPickFromBrowser = onPickElementFromBrowser,
      onDismiss = { listBuilderRequest = null },
      onConfirmAddStep = onAddFlexibleStepToNewOrLatest,
    )
  }

  if (showCreateWorkflowDialog) {
    CreateWorkflowDialog(
      suggestedStartUrl = workflowState.activePageUrl,
      onCreate = { name, desc, startUrl ->
        showCreateWorkflowDialog = false
        workflowViewModel?.createWorkflow(name, desc, startUrl) { created ->
          onOpenWorkflowEditor(created.id)
        }
      },
      onDismiss = { showCreateWorkflowDialog = false },
    )
  }

  pendingRenameWorkflow?.let { target ->
    RenameWorkflowDialog(
      initialName = target.name,
      initialDescription = target.description,
      onConfirm = { name, desc ->
        pendingRenameWorkflow = null
        workflowViewModel?.renameWorkflow(target.id, name, desc)
      },
      onDismiss = { pendingRenameWorkflow = null },
    )
  }

  pendingCopyWorkflow?.let { source ->
    CopyWorkflowDialog(
      sourceId = source.id,
      sourceName = source.name,
      allWorkflows = workflowState.workflows,
      onDuplicateAsNew = { newName ->
        pendingCopyWorkflow = null
        workflowViewModel?.duplicateWorkflow(source.id, newName)
      },
      onCopyIntoTarget = { targetWorkflowId ->
        pendingCopyWorkflow = null
        workflowViewModel?.copyWorkflowIntoAnother(source.id, targetWorkflowId)
      },
      onDismiss = { pendingCopyWorkflow = null },
    )
  }

  pendingDeleteWorkflow?.let { target ->
    AlertDialog(
      onDismissRequest = { pendingDeleteWorkflow = null },
      title = { Text(stringResource(R.string.workflow_delete_title)) },
      text = { Text(stringResource(R.string.workflow_delete_warning, target.name)) },
      confirmButton = {
        Button(
          onClick = {
            pendingDeleteWorkflow = null
            workflowViewModel?.deleteWorkflow(target.id)
          },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
          modifier = Modifier.testTag("automations_workflow_confirm_delete_button"),
        ) {
          Text("Delete")
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingDeleteWorkflow = null }) { Text("Cancel") }
      },
    )
  }

  workflowState.preRunPreparation?.let { prep ->
    WorkflowPreRunDialog(
      preparation = prep,
      activeTabId = workflowState.activeTabId,
      onConfirmStart = {
        workflowViewModel?.confirmAndStartPreparedWorkflow(
          onStartedNavigateToBrowser = onNavigateToBrowser,
        )
      },
      onDismiss = { workflowViewModel?.dismissPreRunPreparation() },
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecordingEditorView(
  draft: RecordingDraft,
  uiState: RecorderUiState,
  executionState: AutomationExecutionState,
  recentRuns: List<AutomationResult>,
  canRunRecording: Boolean,
  onBack: () -> Unit,
  onRename: (String, String) -> Unit,
  onContinueRecording: () -> Unit = {},
  onDuplicateRecording: (String) -> Unit = {},
  onCopyRecordingIntoTarget: (String) -> Unit = {},
  onUpdateStartUrl: (String) -> Unit = {},
  onSaveDraft: () -> Unit,
  onRunRecording: () -> Unit,
  onPauseExecution: () -> Unit,
  onResumeExecution: () -> Unit,
  onCancelExecution: () -> Unit,
  onDismissTerminalExecution: () -> Unit,
  onInspectExecutionHistory: (String) -> Unit,
  onDeleteRecording: () -> Unit,
  onEditActionDescription: (String, String) -> Unit,
  onMoveAction: (String, Boolean) -> Unit,
  onDeleteAction: (String) -> Unit,
  onInspectAction: (String) -> Unit,
  onValidateAction: (RecordedActionRecord) -> Unit,
  onAddManualWait: (String, SelectorType, Long, String) -> Unit,
  extractionDefinitions: List<ExtractionDefinition> = emptyList(),
  onAddExtractStep: (definitionId: String, definitionName: String, outputVariable: String?, failurePolicyName: String?) -> Unit = { _, _, _, _ -> },
  visualSelectors: List<VisualSelectorDefinition> = emptyList(),
  onAddVisualStep: (VisualSelectorDefinition) -> Unit = {},
  onAddConditionBlock: (ConditionDefinition, String?, Int?) -> Unit = { _, _, _ -> },
  onAddElseIfBranch: (String, ConditionDefinition, String?) -> Unit = { _, _, _ -> },
  onAddElseBranch: (String) -> Unit = {},
  onUpdateConditionStep: (String, ConditionDefinition, String?) -> Unit = { _, _, _ -> },
  onDeleteConditionalBlock: (String, Boolean) -> Unit = { _, _ -> },
  onDeleteLoopBlock: (String, Boolean) -> Unit = { _, _ -> },
  onNavigateToExtraction: () -> Unit = {},
  onNavigateToBrowser: () -> Unit = {},
  onPickElementFromBrowser: () -> Unit = {},
  onSelectCopiedHistoryItem: (String) -> Unit = {},
  onClearCopiedElement: () -> Unit = {},
  onCopyActionTarget: (RecordedActionRecord) -> Unit = {},
  onDuplicateAction: (String) -> Unit = {},
  onAddFlexibleStep: (FlexibleStepSpec) -> Unit = {},
) {
  var showRenameDialog by remember { mutableStateOf(false) }
  var showCopyDialog by remember { mutableStateOf(false) }
  var showAddWaitDialog by remember { mutableStateOf(false) }
  var showAddExtractDialog by remember { mutableStateOf(false) }
  var showAddVisualDialog by remember { mutableStateOf(false) }
  var showDeleteConfirm by remember { mutableStateOf(false) }
  var editingAction by remember { mutableStateOf<RecordedActionRecord?>(null) }
  var pendingDeleteConditionAction by remember { mutableStateOf<RecordedActionRecord?>(null) }
  var pendingDeleteLoopAction by remember { mutableStateOf<RecordedActionRecord?>(null) }
  var conditionBuilderRequest by remember { mutableStateOf<ConditionBuilderRequest?>(null) }
  var stepBuilderRequest by remember { mutableStateOf<StepBuilderRequest?>(null) }

  val availableJobs = remember(uiState.savedRecordings, draft.id, draft.profileId) {
    uiState.savedRecordings.filter { it.id != draft.id && it.profileId == draft.profileId }
  }
  val existingLabels = remember(draft.actions) {
    draft.actions
      .filter { it.actionType == RecordedActionType.LABEL }
      .mapNotNull { it.payload.labelName?.trim()?.takeIf(String::isNotBlank) }
      .distinct()
  }

  val nestingDepths = remember(draft.actions) {
    RecordingBlockIntegrityValidator.nestingDepthsByIndex(draft.actions)
  }
  val blocksWithElse = remember(draft.actions) {
    draft.actions
      .filter { it.actionType == RecordedActionType.ELSE && !it.payload.conditionBlockId.isNullOrBlank() }
      .mapNotNull { it.payload.conditionBlockId }
      .toSet()
  }

  val isExecutionBusy = executionState.status.isActive()
  val isExecutingThisDraft = executionState.recordingId == draft.id &&
    executionState.status != AutomationExecutionStatus.IDLE
  val liveResultsByActionId = remember(executionState.actionResults, isExecutingThisDraft) {
    if (isExecutingThisDraft) {
      executionState.actionResults
        .filter { it.status != ActionExecutionStatus.PENDING }
        .associateBy { it.actionId }
    } else {
      emptyMap()
    }
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .testTag("recording_editor_view"),
  ) {
    Surface(
      color = MaterialTheme.colorScheme.surface,
      tonalElevation = 2.dp,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          IconButton(
            onClick = onBack,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("editor_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = stringResource(R.string.editor_back_cd),
            )
          }
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = draft.name,
              style = MaterialTheme.typography.titleMedium,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.testTag("editor_recording_name"),
            )
            Text(
              text = "${draft.status.displayName} • ${draft.actions.size} steps • ${UrlNormalizer.extractHost(draft.startUrl)}",
              style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
              color = MaterialTheme.colorScheme.primary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
          IconButton(
            onClick = { showRenameDialog = true },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("editor_header_rename_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Edit,
              contentDescription = stringResource(R.string.action_rename_automation_cd),
            )
          }
          IconButton(
            onClick = { showDeleteConfirm = true },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("editor_delete_recording_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Delete,
              contentDescription = stringResource(R.string.editor_delete_recording),
              tint = MaterialTheme.colorScheme.error,
            )
          }
        }

        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          if (canRunRecording) {
            Button(
              onClick = onRunRecording,
              enabled = draft.actions.isNotEmpty() && !isExecutionBusy,
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("editor_run_recording_button"),
            ) {
              Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text(stringResource(R.string.editor_run_recording))
            }
          }
          AssistChip(
            onClick = onContinueRecording,
            label = { Text(stringResource(R.string.action_continue_recording)) },
            leadingIcon = {
              Icon(
                imageVector = Icons.Rounded.FiberManualRecord,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(14.dp),
              )
            },
            modifier = Modifier.testTag("editor_continue_record_button"),
          )
          AssistChip(
            onClick = { showCopyDialog = true },
            label = { Text(stringResource(R.string.action_copy_automation)) },
            leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_copy_automation_button"),
          )
          AssistChip(
            onClick = { stepBuilderRequest = StepBuilderRequest(uiState.copiedElement, RecordedActionType.CLICK) },
            label = { Text(stringResource(R.string.workspace_add_step_action)) },
            leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_add_flexible_step_button"),
          )
          AssistChip(
            onClick = { stepBuilderRequest = StepBuilderRequest(null, RecordedActionType.SWITCH_TAB) },
            label = { Text(stringResource(R.string.workspace_action_switch_tab)) },
            leadingIcon = { Icon(Icons.Rounded.Tab, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_add_switch_tab_button"),
          )
          AssistChip(
            onClick = { stepBuilderRequest = StepBuilderRequest(null, RecordedActionType.OPEN_BOOKMARK) },
            label = { Text(stringResource(R.string.workspace_action_open_bookmark)) },
            leadingIcon = { Icon(Icons.Rounded.Bookmark, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_add_open_bookmark_button"),
          )
          AssistChip(
            onClick = { stepBuilderRequest = StepBuilderRequest(null, RecordedActionType.SWITCH_PROFILE) },
            label = { Text(stringResource(R.string.workspace_action_switch_profile)) },
            leadingIcon = { Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_add_switch_profile_button"),
          )
          AssistChip(
            onClick = { stepBuilderRequest = StepBuilderRequest(null, RecordedActionType.DO_JOB) },
            label = { Text(stringResource(R.string.workspace_action_do_job)) },
            leadingIcon = { Icon(Icons.Rounded.PlaylistPlay, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_add_do_job_button"),
          )
          AssistChip(
            onClick = { stepBuilderRequest = StepBuilderRequest(null, RecordedActionType.LOOP_START) },
            label = { Text(stringResource(R.string.workspace_action_loop)) },
            leadingIcon = { Icon(Icons.Rounded.Repeat, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_add_loop_button"),
          )
          AssistChip(
            onClick = { stepBuilderRequest = StepBuilderRequest(null, RecordedActionType.LABEL) },
            label = { Text(stringResource(R.string.workspace_action_label)) },
            leadingIcon = { Icon(Icons.Rounded.Label, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_add_label_button"),
          )
          AssistChip(
            onClick = { stepBuilderRequest = StepBuilderRequest(null, RecordedActionType.WAIT_DELAY) },
            label = { Text(stringResource(R.string.workspace_action_wait_delay)) },
            leadingIcon = { Icon(Icons.Rounded.Timer, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_add_delay_button"),
          )
          AssistChip(
            onClick = onPickElementFromBrowser,
            label = { Text(stringResource(R.string.workspace_pick_from_browser)) },
            leadingIcon = { Icon(Icons.Rounded.AdsClick, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_pick_element_button"),
          )
          AssistChip(
            onClick = { showRenameDialog = true },
            label = { Text(stringResource(R.string.editor_rename)) },
            leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_rename_button"),
          )
          AssistChip(
            onClick = { showAddWaitDialog = true },
            label = { Text(stringResource(R.string.editor_add_wait)) },
            leadingIcon = { Icon(Icons.Rounded.HourglassTop, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_add_wait_button"),
          )
          AssistChip(
            onClick = { showAddExtractDialog = true },
            label = { Text(stringResource(R.string.editor_add_extract)) },
            leadingIcon = { Icon(Icons.Rounded.TableChart, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_add_extract_button"),
          )
          AssistChip(
            onClick = { showAddVisualDialog = true },
            label = { Text(stringResource(R.string.editor_add_visual_step)) },
            leadingIcon = { Icon(Icons.Rounded.TouchApp, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_add_visual_step_button"),
          )
          AssistChip(
            onClick = {
              conditionBuilderRequest = ConditionBuilderRequest(
                mode = ConditionBuilderMode.CREATE_IF,
                initialDefinition = null,
              )
            },
            label = { Text(stringResource(R.string.editor_add_condition)) },
            leadingIcon = { Icon(Icons.Rounded.AccountTree, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("editor_add_condition_button"),
          )
          OutlinedButton(
            onClick = onSaveDraft,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("editor_save_draft_button"),
          ) {
            Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.editor_save_draft))
          }
        }
      }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))

    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .testTag(if (draft.actions.isEmpty()) "editor_empty_actions" else "editor_actions_list"),
      contentPadding = PaddingValues(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      item {
        BrowserConnectedWorkspaceBar(
          activeProfileName = uiState.activeProfileName,
          activePageUrl = uiState.activePageUrl,
          isOnWebPage = uiState.isOnWebPage,
          onPickElementFromBrowser = onPickElementFromBrowser,
          onCreateNewFlow = null,
          onOpenBrowser = onNavigateToBrowser,
          modifier = Modifier.widthIn(max = 760.dp),
        )
      }

      item {
        StartWebsiteAddressCard(
          startUrl = draft.startUrl,
          activePageUrl = uiState.activePageUrl,
          isOnWebPage = uiState.isOnWebPage,
          onSaveStartUrl = onUpdateStartUrl,
          modifier = Modifier.widthIn(max = 760.dp),
        )
      }

      item {
        CopiedElementClipboardCard(
          copiedElement = uiState.copiedElement,
          copiedHistory = uiState.copiedElementsHistory,
          onSelectCopiedHistoryItem = onSelectCopiedHistoryItem,
          onClearCopied = onClearCopiedElement,
          onQuickAddClick = { copied ->
            onAddFlexibleStep(
              FlexibleStepSpec(
                actionType = RecordedActionType.CLICK,
                target = copied.target,
                manualSelector = copied.selectorPreview,
                smartObjectHint = copied.displayLabel,
              )
            )
          },
          onQuickAddWait = { copied ->
            onAddFlexibleStep(
              FlexibleStepSpec(
                actionType = RecordedActionType.WAIT_FOR_ELEMENT,
                target = copied.target,
                manualSelector = copied.selectorPreview,
                smartObjectHint = copied.displayLabel,
              )
            )
          },
          onOpenBuilderForCopied = { copied, type ->
            stepBuilderRequest = StepBuilderRequest(copied, type)
          },
          onPickFromBrowser = onPickElementFromBrowser,
          modifier = Modifier.widthIn(max = 760.dp),
        )
      }

      if (executionState.status != AutomationExecutionStatus.IDLE &&
        (executionState.recordingId == draft.id || executionState.status.isActive())
      ) {
        item {
          ExecutionProgressCard(
            state = executionState,
            onPause = onPauseExecution,
            onResume = onResumeExecution,
            onCancel = onCancelExecution,
            onInspectHistory = onInspectExecutionHistory,
            onDismissTerminal = onDismissTerminalExecution,
            modifier = Modifier.widthIn(max = 760.dp),
          )
        }
      }

      if (draft.actions.isEmpty()) {
        item {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
            modifier = Modifier
              .widthIn(max = 760.dp)
              .fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(20.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Text(
                text = stringResource(R.string.editor_empty_actions),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                  onClick = onPickElementFromBrowser,
                  modifier = Modifier.testTag("editor_empty_pick_button"),
                ) {
                  Icon(Icons.Rounded.AdsClick, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text(stringResource(R.string.workspace_pick_from_browser))
                }
                OutlinedButton(
                  onClick = { stepBuilderRequest = StepBuilderRequest(uiState.copiedElement, RecordedActionType.CLICK) },
                  modifier = Modifier.testTag("editor_empty_add_step_button"),
                ) {
                  Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text(stringResource(R.string.workspace_add_step_action))
                }
              }
            }
          }
        }
      }

        itemsIndexed(draft.actions, key = { _, action -> action.id }) { index, action ->
          val validation = uiState.validationResults[action.id]
          val isValidating = uiState.validatingActionId == action.id
          val liveActionResult = liveResultsByActionId[action.id]
          val liveActionStatus: ActionExecutionStatus? = when {
            liveActionResult != null -> liveActionResult.status
            isExecutingThisDraft && executionState.currentActionId == action.id && executionState.status.isActive() ->
              if (executionState.status == AutomationExecutionStatus.WAITING) ActionExecutionStatus.WAITING else ActionExecutionStatus.RUNNING
            else -> null
          }
          val depth = nestingDepths.getOrElse(index) { 0 }
          val blockId = action.payload.conditionBlockId
          val canAddBranch = action.actionType == RecordedActionType.IF && !blockId.isNullOrBlank() && !isExecutionBusy
          val canAddElse = canAddBranch && blockId !in blocksWithElse
          val insertAboveTitle = stringResource(R.string.workspace_insert_above_title_fmt, action.sequenceNumber)
          val insertBelowTitle = stringResource(R.string.workspace_insert_below_title_fmt, action.sequenceNumber)

          RecordedActionCard(
            action = action,
            nestingDepth = depth,
            canMoveUp = index > 0 && !isExecutionBusy,
            canMoveDown = index < draft.actions.lastIndex && !isExecutionBusy,
            canModifySteps = !isExecutionBusy,
            validation = validation,
            isValidating = isValidating,
            liveActionStatus = liveActionStatus,
            liveActionResult = liveActionResult,
            canAddElseIf = canAddBranch,
            canAddElse = canAddElse,
            onMoveUp = { onMoveAction(action.id, true) },
            onMoveDown = { onMoveAction(action.id, false) },
            onAddStepAbove = {
              stepBuilderRequest = StepBuilderRequest(
                copiedElement = uiState.copiedElement,
                initialType = RecordedActionType.CLICK,
                insertAtIndex = index,
                titleOverride = insertAboveTitle,
              )
            },
            onAddStepBelow = {
              stepBuilderRequest = StepBuilderRequest(
                copiedElement = uiState.copiedElement,
                initialType = RecordedActionType.CLICK,
                insertAtIndex = index + 1,
                titleOverride = insertBelowTitle,
              )
            },
            onAddConditionAbove = {
              conditionBuilderRequest = ConditionBuilderRequest(
                mode = ConditionBuilderMode.CREATE_IF,
                initialDefinition = null,
                insertAtIndex = index,
              )
            },
            onEdit = { editingAction = action },
            onEditCondition = if (action.actionType == RecordedActionType.IF || action.actionType == RecordedActionType.ELSE_IF) {
              {
                val parsed = action.payload.conditionExpressionJson?.let { raw ->
                  (ConditionExpressionParser.deserializeDefinition(raw) as? AppResult.Success)?.value
                }
                conditionBuilderRequest = ConditionBuilderRequest(
                  mode = ConditionBuilderMode.EDIT_CONDITION,
                  targetActionId = action.id,
                  blockId = blockId,
                  initialDefinition = parsed,
                  initialDescription = action.description,
                )
              }
            } else null,
            onAddElseIf = if (canAddBranch) {
              {
                conditionBuilderRequest = ConditionBuilderRequest(
                  mode = ConditionBuilderMode.CREATE_ELSE_IF,
                  blockId = blockId,
                  initialDefinition = null,
                )
              }
            } else null,
            onAddElse = if (canAddElse && blockId != null) {
              { onAddElseBranch(blockId) }
            } else null,
            onInspect = { onInspectAction(action.id) },
            onValidate = { onValidateAction(action) },
            onCopyTarget = if (!action.actionType.isFlowControlOrUtility() && action.target.allCandidateSelectors().isNotEmpty()) {
              { onCopyActionTarget(action) }
            } else null,
            onDuplicate = if (!action.actionType.isBlockControlFlow() && !isExecutionBusy) {
              { onDuplicateAction(action.id) }
            } else null,
            onDelete = {
              when (action.actionType) {
                RecordedActionType.IF, RecordedActionType.END_IF -> pendingDeleteConditionAction = action
                RecordedActionType.LOOP_START, RecordedActionType.LOOP_END -> pendingDeleteLoopAction = action
                else -> onDeleteAction(action.id)
              }
            },
          )
        }

        if (recentRuns.isNotEmpty()) {
          item {
            Column(
              modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth()
                .padding(top = 6.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Icon(
                  imageVector = Icons.Rounded.History,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(18.dp),
                )
                Text(
                  text = "Recent Executions (${recentRuns.size})",
                  style = MaterialTheme.typography.titleSmall,
                )
              }
              recentRuns.forEach { run ->
                Card(
                  onClick = { onInspectExecutionHistory(run.executionId) },
                  colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("editor_recent_run_${run.executionId}"),
                ) {
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                  ) {
                    Column(modifier = Modifier.weight(1f)) {
                      Text(
                        text = "${run.finalStatus} • ${run.successfulActionCount}/${run.totalActionCount} OK • ${run.failedActionCount} failed",
                        style = MaterialTheme.typography.labelMedium,
                      )
                      Text(
                        text = formatShortTimestamp(run.startedAtMillis),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                    }
                    Text(
                      text = stringResource(R.string.exec_view_results),
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.primary,
                    )
                  }
                }
              }
            }
          }
        }
      }
    }

  stepBuilderRequest?.let { req ->
    FlexibleStepBuilderDialog(
      initialActionType = req.initialType,
      initialCopiedElement = req.copiedElement,
      copiedElement = uiState.copiedElement,
      copiedHistory = uiState.copiedElementsHistory,
      availableJobs = availableJobs,
      availableProfiles = uiState.availableProfiles,
      availableTabs = uiState.activeProfileTabs,
      availableBookmarks = uiState.universalBookmarks,
      availableConditionVariables = uiState.availableConditionVariables,
      existingLabels = existingLabels,
      insertAtIndex = req.insertAtIndex,
      dialogTitleOverride = req.titleOverride,
      onPickFromBrowser = onPickElementFromBrowser,
      onDismiss = { stepBuilderRequest = null },
      onConfirmAddStep = onAddFlexibleStep,
    )
  }

  if (showRenameDialog) {
    RenameAutomationDialog(
      initialName = draft.name,
      initialDescription = draft.description,
      onConfirm = { newName, newDesc ->
        onRename(newName, newDesc)
        showRenameDialog = false
      },
      onDismiss = { showRenameDialog = false },
    )
  }

  if (showCopyDialog) {
    CopyAutomationFlowDialog(
      source = draft,
      allRecordings = uiState.savedRecordings,
      onDuplicateAsNew = { newName ->
        onDuplicateRecording(newName)
        showCopyDialog = false
      },
      onCopyIntoTarget = { targetId ->
        onCopyRecordingIntoTarget(targetId)
        showCopyDialog = false
      },
      onDismiss = { showCopyDialog = false },
    )
  }

  editingAction?.let { targetAction ->
    var stepDesc by remember(targetAction.id) { mutableStateOf(targetAction.description) }
    AlertDialog(
      onDismissRequest = { editingAction = null },
      title = { Text("Edit Step #${targetAction.sequenceNumber}") },
      text = {
        OutlinedTextField(
          value = stepDesc,
          onValueChange = { stepDesc = it },
          label = { Text("Step Description") },
          maxLines = 3,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("edit_action_description_input"),
        )
      },
      confirmButton = {
        Button(
          onClick = {
            onEditActionDescription(targetAction.id, stepDesc)
            editingAction = null
          },
          modifier = Modifier.testTag("edit_action_save_button"),
        ) {
          Text("Save")
        }
      },
      dismissButton = {
        TextButton(onClick = { editingAction = null }) { Text("Cancel") }
      },
    )
  }

  if (showAddWaitDialog) {
    val defaultSelector = uiState.lastConfirmedTarget?.primarySelector?.value.orEmpty()
    val defaultLabel = uiState.lastConfirmedTarget?.preferredDisplayLabel().orEmpty()
    var selectorInput by remember { mutableStateOf(defaultSelector) }
    var labelInput by remember { mutableStateOf(defaultLabel) }
    var timeoutSecInput by remember { mutableStateOf("5") }
    var selectedType by remember { mutableStateOf(SelectorType.CSS) }

    AlertDialog(
      onDismissRequest = { showAddWaitDialog = false },
      title = { Text("Add Manual Wait For Element") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            text = "WAIT_FOR_ELEMENT steps are strictly manual so recordings never insert arbitrary waits.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          OutlinedTextField(
            value = selectorInput,
            onValueChange = { selectorInput = it },
            label = { Text("Target CSS or XPath Selector") },
            placeholder = { Text("#checkout-button") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("wait_selector_input"),
          )
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
              selected = selectedType == SelectorType.CSS,
              onClick = { selectedType = SelectorType.CSS },
              label = { Text("CSS") },
            )
            FilterChip(
              selected = selectedType == SelectorType.XPATH,
              onClick = { selectedType = SelectorType.XPATH },
              label = { Text("XPath") },
            )
          }
          OutlinedTextField(
            value = labelInput,
            onValueChange = { labelInput = it },
            label = { Text("Label (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
          )
          OutlinedTextField(
            value = timeoutSecInput,
            onValueChange = { timeoutSecInput = it.filter(Char::isDigit) },
            label = { Text("Timeout (seconds, 1–60)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
          )
        }
      },
      confirmButton = {
        Button(
          onClick = {
            val sec = (timeoutSecInput.toLongOrNull() ?: 5L).coerceIn(1L, 60L)
            onAddManualWait(selectorInput, selectedType, sec * 1000L, labelInput)
            showAddWaitDialog = false
          },
          modifier = Modifier.testTag("wait_add_confirm_button"),
        ) {
          Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text("Add Step")
        }
      },
      dismissButton = {
        TextButton(onClick = { showAddWaitDialog = false }) { Text("Cancel") }
      },
    )
  }

  if (showAddExtractDialog) {
    var selectedDefId by remember(extractionDefinitions) {
      mutableStateOf(extractionDefinitions.firstOrNull()?.id.orEmpty())
    }
    var outputVarOverride by remember(selectedDefId) {
      mutableStateOf(
        extractionDefinitions.firstOrNull { it.id == selectedDefId }?.outputVariableName.orEmpty()
      )
    }
    var selectedPolicy by remember(selectedDefId) {
      mutableStateOf(
        extractionDefinitions.firstOrNull { it.id == selectedDefId }?.failurePolicy
          ?: ExtractionFailurePolicy.FAIL_EXECUTION
      )
    }

    AlertDialog(
      onDismissRequest = { showAddExtractDialog = false },
      title = { Text("Add Extract Data Step") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          if (extractionDefinitions.isEmpty()) {
            Text(
              text = "No extraction definitions saved yet. Create a definition in the Extraction screen first.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
              onClick = {
                showAddExtractDialog = false
                onNavigateToExtraction()
              },
              modifier = Modifier.testTag("extract_step_open_manager_button"),
            ) {
              Text(stringResource(R.string.recordings_data_variables))
            }
          } else {
            Text("Choose Extraction Definition:", style = MaterialTheme.typography.labelMedium)
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              extractionDefinitions.forEach { def ->
                FilterChip(
                  selected = selectedDefId == def.id,
                  onClick = {
                    selectedDefId = def.id
                    outputVarOverride = def.outputVariableName
                    selectedPolicy = def.failurePolicy
                  },
                  label = { Text(def.name) },
                )
              }
            }
            OutlinedTextField(
              value = outputVarOverride,
              onValueChange = { outputVarOverride = it },
              label = { Text("Output Variable Name (optional)") },
              placeholder = { Text("product_info") },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("extract_step_output_var_input"),
            )
            Text("Failure Policy:", style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              ExtractionFailurePolicy.entries.forEach { policy ->
                FilterChip(
                  selected = selectedPolicy == policy,
                  onClick = { selectedPolicy = policy },
                  label = {
                    Text(
                      if (policy == ExtractionFailurePolicy.FAIL_EXECUTION) "Fail Execution"
                      else "Partial Result"
                    )
                  },
                )
              }
            }
          }
        }
      },
      confirmButton = {
        if (extractionDefinitions.isNotEmpty()) {
          Button(
            onClick = {
              val def = extractionDefinitions.firstOrNull { it.id == selectedDefId }
              if (def != null) {
                onAddExtractStep(
                  def.id,
                  def.name,
                  outputVarOverride.trim().takeIf { it.isNotBlank() },
                  selectedPolicy.name,
                )
              }
              showAddExtractDialog = false
            },
            enabled = selectedDefId.isNotBlank(),
            modifier = Modifier.testTag("extract_step_confirm_button"),
          ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("Add Step")
          }
        }
      },
      dismissButton = {
        TextButton(onClick = { showAddExtractDialog = false }) { Text("Cancel") }
      },
    )
  }

  if (showAddVisualDialog) {
    AlertDialog(
      onDismissRequest = { showAddVisualDialog = false },
      title = { Text(stringResource(R.string.visual_picker_title)) },
      text = {
        if (visualSelectors.isEmpty()) {
          Text(
            text = stringResource(R.string.visual_picker_empty),
            style = MaterialTheme.typography.bodyMedium,
          )
        } else {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            visualSelectors.forEach { selector ->
              Card(
                onClick = {
                  onAddVisualStep(selector)
                  showAddVisualDialog = false
                },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Column(modifier = Modifier.padding(10.dp)) {
                  Text(selector.name, style = MaterialTheme.typography.titleSmall)
                  Text(
                    text = "\"${selector.expectedText}\" • min ${(selector.minConfidence * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
            }
          }
        }
      },
      confirmButton = {},
      dismissButton = {
        TextButton(onClick = { showAddVisualDialog = false }) { Text("Close") }
      },
    )
  }

  if (showDeleteConfirm) {
    AlertDialog(
      onDismissRequest = { showDeleteConfirm = false },
      title = { Text("Delete Recording Draft?") },
      text = { Text("Delete \"${draft.name}\" and all ${draft.actions.size} steps permanently?") },
      confirmButton = {
        Button(
          onClick = {
            onDeleteRecording()
            showDeleteConfirm = false
          },
        ) {
          Text("Delete")
        }
      },
      dismissButton = {
        TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") }
      },
    )
  }

  pendingDeleteConditionAction?.let { condAction ->
    AlertDialog(
      onDismissRequest = { pendingDeleteConditionAction = null },
      modifier = Modifier.testTag("condition_delete_block_dialog"),
      title = { Text(stringResource(R.string.condition_delete_block_title)) },
      text = { Text(stringResource(R.string.condition_delete_block_message)) },
      confirmButton = {
        Button(
          onClick = {
            onDeleteConditionalBlock(condAction.id, true)
            pendingDeleteConditionAction = null
          },
          modifier = Modifier.testTag("condition_delete_entire_button"),
        ) {
          Text(stringResource(R.string.condition_delete_entire_block))
        }
      },
      dismissButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          TextButton(
            onClick = {
              onDeleteConditionalBlock(condAction.id, false)
              pendingDeleteConditionAction = null
            },
            modifier = Modifier.testTag("condition_delete_unwrap_button"),
          ) {
            Text(stringResource(R.string.condition_delete_unwrap))
          }
          TextButton(onClick = { pendingDeleteConditionAction = null }) {
            Text(stringResource(R.string.recorder_cancel))
          }
        }
      },
    )
  }

  pendingDeleteLoopAction?.let { loopAction ->
    AlertDialog(
      onDismissRequest = { pendingDeleteLoopAction = null },
      modifier = Modifier.testTag("loop_delete_block_dialog"),
      title = { Text(stringResource(R.string.loop_delete_block_title)) },
      text = { Text(stringResource(R.string.loop_delete_block_message)) },
      confirmButton = {
        Button(
          onClick = {
            onDeleteLoopBlock(loopAction.id, true)
            pendingDeleteLoopAction = null
          },
          modifier = Modifier.testTag("loop_delete_entire_button"),
        ) {
          Text(stringResource(R.string.loop_delete_entire_block))
        }
      },
      dismissButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          TextButton(
            onClick = {
              onDeleteLoopBlock(loopAction.id, false)
              pendingDeleteLoopAction = null
            },
            modifier = Modifier.testTag("loop_delete_unwrap_button"),
          ) {
            Text(stringResource(R.string.loop_delete_unwrap))
          }
          TextButton(onClick = { pendingDeleteLoopAction = null }) {
            Text(stringResource(R.string.recorder_cancel))
          }
        }
      },
    )
  }

  conditionBuilderRequest?.let { req ->
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = { conditionBuilderRequest = null },
      sheetState = sheetState,
      modifier = Modifier.testTag("condition_builder_modal"),
    ) {
      ConditionBuilderSheetContent(
        mode = req.mode,
        initialDefinition = req.initialDefinition,
        initialDescription = req.initialDescription,
        availableVariables = uiState.availableConditionVariables,
        onSave = { definition, customDesc ->
          when (req.mode) {
            ConditionBuilderMode.CREATE_IF -> onAddConditionBlock(definition, customDesc, req.insertAtIndex)
            ConditionBuilderMode.CREATE_ELSE_IF -> req.blockId?.let { blkId ->
              onAddElseIfBranch(blkId, definition, customDesc)
            }
            ConditionBuilderMode.EDIT_CONDITION -> req.targetActionId?.let { actId ->
              onUpdateConditionStep(actId, definition, customDesc)
            }
          }
          conditionBuilderRequest = null
        },
        onClose = { conditionBuilderRequest = null },
      )
    }
  }
}

private data class StepBuilderRequest(
  val copiedElement: CopiedElementItem?,
  val initialType: RecordedActionType,
  val insertAtIndex: Int? = null,
  val titleOverride: String? = null,
)

private data class ConditionBuilderRequest(
  val mode: ConditionBuilderMode,
  val blockId: String? = null,
  val targetActionId: String? = null,
  val initialDefinition: ConditionDefinition? = null,
  val initialDescription: String = "",
  val insertAtIndex: Int? = null,
)

@Composable
private fun RecordedActionCard(
  action: RecordedActionRecord,
  nestingDepth: Int = 0,
  canMoveUp: Boolean,
  canMoveDown: Boolean,
  canModifySteps: Boolean = true,
  validation: ElementReidentificationResult?,
  isValidating: Boolean,
  liveActionStatus: ActionExecutionStatus? = null,
  liveActionResult: AutomationActionResult? = null,
  canAddElseIf: Boolean = false,
  canAddElse: Boolean = false,
  onMoveUp: () -> Unit,
  onMoveDown: () -> Unit,
  onAddStepAbove: () -> Unit = {},
  onAddStepBelow: () -> Unit = {},
  onAddConditionAbove: () -> Unit = {},
  onEdit: () -> Unit,
  onEditCondition: (() -> Unit)? = null,
  onAddElseIf: (() -> Unit)? = null,
  onAddElse: (() -> Unit)? = null,
  onInspect: () -> Unit,
  onValidate: () -> Unit,
  onCopyTarget: (() -> Unit)? = null,
  onDuplicate: (() -> Unit)? = null,
  onDelete: () -> Unit,
) {
  var showMoreMenu by remember(action.id) { mutableStateOf(false) }

  val isConditional = action.actionType.isConditionalControlFlow()
  val isLoop = action.actionType.isLoopControlFlow()
  val isDoJob = action.actionType == RecordedActionType.DO_JOB
  val isSwitchProfile = action.actionType == RecordedActionType.SWITCH_PROFILE ||
    action.actionType == RecordedActionType.SWITCH_TAB ||
    action.actionType == RecordedActionType.OPEN_BOOKMARK ||
    action.actionType == RecordedActionType.DOWNLOAD_CONFIRM ||
    action.actionType == RecordedActionType.DIALOG_RESPONSE ||
    action.actionType == RecordedActionType.PERMISSION_RESPONSE ||
    action.actionType == RecordedActionType.UPLOAD_FROM_VAULT ||
    action.actionType == RecordedActionType.BROWSER_ACTION
  val isLabelOrGoto = action.actionType == RecordedActionType.LABEL || action.actionType == RecordedActionType.GOTO_LABEL
  val isFlowUtility = action.actionType.isFlowControlOrUtility()
  val isSkipped = liveActionStatus == ActionExecutionStatus.SKIPPED
  val indentStart = (nestingDepth * 14).coerceAtMost(56).dp

  val borderStroke = when {
    liveActionStatus == ActionExecutionStatus.RUNNING || liveActionStatus == ActionExecutionStatus.WAITING ->
      BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
    liveActionStatus == ActionExecutionStatus.FAILED ->
      BorderStroke(1.5.dp, MaterialTheme.colorScheme.error)
    isConditional ->
      BorderStroke(1.5.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f))
    isSwitchProfile ->
      BorderStroke(1.5.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f))
    isLoop || isDoJob ->
      BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
    isLabelOrGoto ->
      BorderStroke(1.25.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f))
    else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
  }
  val cardContainerColor = when {
    isSkipped -> MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.65f)
    isConditional -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.22f)
    isSwitchProfile -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.28f)
    isLoop || isDoJob -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.18f)
    isLabelOrGoto -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.22f)
    else -> MaterialTheme.colorScheme.surface
  }

  val pillBg = when {
    isConditional -> MaterialTheme.colorScheme.tertiary
    isSwitchProfile -> MaterialTheme.colorScheme.secondary
    isLoop || isDoJob -> MaterialTheme.colorScheme.primary
    isLabelOrGoto -> MaterialTheme.colorScheme.secondary
    else -> MaterialTheme.colorScheme.secondaryContainer
  }
  val pillFg = when {
    isConditional -> MaterialTheme.colorScheme.onTertiary
    isSwitchProfile -> MaterialTheme.colorScheme.onSecondary
    isLoop || isDoJob -> MaterialTheme.colorScheme.onPrimary
    isLabelOrGoto -> MaterialTheme.colorScheme.onSecondary
    else -> MaterialTheme.colorScheme.onSecondaryContainer
  }

  Card(
    colors = CardDefaults.cardColors(containerColor = cardContainerColor),
    border = borderStroke,
    modifier = Modifier
      .widthIn(max = 760.dp)
      .fillMaxWidth()
      .padding(start = indentStart)
      .testTag("recorded_action_card_${action.id}"),
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = if (isConditional) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer,
        ) {
          Text(
            text = "#${action.sequenceNumber}",
            style = MaterialTheme.typography.labelMedium.copy(
              fontFamily = JetBrainsMonoFontFamily,
              fontWeight = FontWeight.Bold,
            ),
            color = if (isConditional) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          )
        }
        Surface(
          shape = RoundedCornerShape(6.dp),
          color = pillBg,
        ) {
          Text(
            text = action.actionType.displayName,
            style = MaterialTheme.typography.labelSmall,
            color = pillFg,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
          )
        }
        val extraBadge: String? = when (action.actionType) {
          RecordedActionType.KEY_PRESS -> action.payload.formattedKeyChord().takeIf { it.isNotBlank() }
          RecordedActionType.LOOP_START -> {
            val count = action.payload.loopCount ?: 1
            val idxVar = action.payload.loopIndexVariable?.takeIf { it.isNotBlank() }
            if (idxVar != null) "${count}× • {{$idxVar}}" else "${count}×"
          }
          RecordedActionType.LABEL -> action.payload.labelName?.takeIf { it.isNotBlank() }?.let { "@$it" }
          RecordedActionType.GOTO_LABEL -> action.payload.targetLabelName?.takeIf { it.isNotBlank() }?.let { "→ @$it" }
          RecordedActionType.DO_JOB -> action.payload.jobRepeatCount?.takeIf { it > 1 }?.let { "×$it" }
          RecordedActionType.WAIT_DELAY -> action.payload.formattedDelay()
          RecordedActionType.SWITCH_PROFILE -> {
            val modeBadge = when (action.payload.resolvedProfileSwitchMode()) {
              com.uab.recorder.ProfileSwitchTargetMode.NEXT_PROFILE ->
                if (action.payload.switchProfileWrapAround) "N+1 ↻" else "N+1"
              com.uab.recorder.ProfileSwitchTargetMode.PREVIOUS_PROFILE ->
                if (action.payload.switchProfileWrapAround) "N-1 ↻" else "N-1"
              com.uab.recorder.ProfileSwitchTargetMode.SPECIFIC_NUMBER -> {
                val expr = action.payload.targetProfileNumberExpression?.takeIf { it.isNotBlank() }
                val num = action.payload.targetProfileNumber
                when {
                  expr != null -> "#$expr"
                  num != null -> "#$num"
                  else -> action.payload.targetProfileName ?: "#N"
                }
              }
            }
            if (!action.payload.conditionExpressionJson.isNullOrBlank()) "IF • $modeBadge" else modeBadge
          }
          RecordedActionType.SWITCH_TAB -> {
            val modeBadge = when (action.payload.resolvedTabSwitchMode()) {
              com.uab.recorder.TabSwitchTargetMode.NEXT_TAB ->
                if (action.payload.switchTabWrapAround) "N+1 ↻" else "N+1"
              com.uab.recorder.TabSwitchTargetMode.PREVIOUS_TAB ->
                if (action.payload.switchTabWrapAround) "N-1 ↻" else "N-1"
              com.uab.recorder.TabSwitchTargetMode.NEW_TAB -> "+New"
              com.uab.recorder.TabSwitchTargetMode.SPECIFIC_NUMBER -> {
                val expr = action.payload.targetTabNumberExpression?.takeIf { it.isNotBlank() }
                val num = action.payload.targetTabNumber
                when {
                  expr != null -> "#$expr"
                  num != null -> "#$num"
                  else -> "#N"
                }
              }
            }
            if (!action.payload.conditionExpressionJson.isNullOrBlank()) "IF • $modeBadge" else modeBadge
          }
          RecordedActionType.OPEN_BOOKMARK -> {
            val expr = action.payload.targetBookmarkNumberExpression?.takeIf { it.isNotBlank() }
            val num = action.payload.targetBookmarkNumber
            val bmBadge = when {
              expr != null -> "#$expr"
              num != null -> "#$num"
              else -> action.payload.targetBookmarkTitle?.take(12) ?: "#N"
            }
            val withNewTab = if (action.payload.openBookmarkInNewTab) "$bmBadge • +Tab" else bmBadge
            if (!action.payload.conditionExpressionJson.isNullOrBlank()) "IF • $withNewTab" else withNewTab
          }
          RecordedActionType.DOWNLOAD_CONFIRM ->
            action.payload.resolvedDownloadDecision().displayName
          RecordedActionType.DIALOG_RESPONSE ->
            action.payload.resolvedDialogDecision().displayName
          RecordedActionType.PERMISSION_RESPONSE ->
            action.payload.resolvedPermissionDecision().displayName
          RecordedActionType.UPLOAD_FROM_VAULT ->
            action.payload.uploadVaultName?.takeIf { it.isNotBlank() } ?: "Auto Vault"
          RecordedActionType.BROWSER_ACTION -> {
            val nav = action.payload.resolvedBrowserActionType()
            if (nav == com.uab.recorder.BrowserNavigationActionType.SET_USER_AGENT) {
              action.payload.userAgentMode ?: "DESKTOP"
            } else {
              nav.displayName
            }
          }
          else -> null
        }
        if (extraBadge != null) {
          Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.testTag("recorded_action_badge_${action.id}"),
          ) {
            Text(
              text = extraBadge,
              style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.SemiBold,
              ),
              color = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            )
          }
        }
        if (nestingDepth > 0) {
          Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
          ) {
            Text(
              text = "L$nestingDepth",
              style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
            )
          }
        }
        if (liveActionStatus != null) {
          ActionStatusPill(status = liveActionStatus)
        }
        Spacer(modifier = Modifier.weight(1f))
        Box {
          IconButton(
            onClick = { showMoreMenu = true },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("action_more_menu_${action.id}"),
          ) {
            Icon(
              imageVector = Icons.Rounded.MoreVert,
              contentDescription = stringResource(R.string.step_more_actions_cd),
            )
          }
          DropdownMenu(
            expanded = showMoreMenu,
            onDismissRequest = { showMoreMenu = false },
            modifier = Modifier.testTag("action_dropdown_${action.id}"),
          ) {
            DropdownMenuItem(
              text = { Text(stringResource(R.string.step_add_above_full)) },
              leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
              enabled = canModifySteps,
              onClick = {
                showMoreMenu = false
                onAddStepAbove()
              },
              modifier = Modifier.testTag("action_menu_add_above_${action.id}"),
            )
            DropdownMenuItem(
              text = { Text(stringResource(R.string.step_add_below_full)) },
              leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
              enabled = canModifySteps,
              onClick = {
                showMoreMenu = false
                onAddStepBelow()
              },
              modifier = Modifier.testTag("action_menu_add_below_${action.id}"),
            )
            DropdownMenuItem(
              text = { Text(stringResource(R.string.step_add_condition_above)) },
              leadingIcon = { Icon(Icons.Rounded.AccountTree, contentDescription = null) },
              enabled = canModifySteps,
              onClick = {
                showMoreMenu = false
                onAddConditionAbove()
              },
              modifier = Modifier.testTag("action_menu_add_if_above_${action.id}"),
            )
            HorizontalDivider()
            if (onDuplicate != null) {
              DropdownMenuItem(
                text = { Text(stringResource(R.string.workspace_duplicate_step_cd)) },
                leadingIcon = { Icon(Icons.Rounded.ControlPointDuplicate, contentDescription = null) },
                onClick = {
                  showMoreMenu = false
                  onDuplicate()
                },
                modifier = Modifier.testTag("action_menu_duplicate_${action.id}"),
              )
            }
            DropdownMenuItem(
              text = { Text(stringResource(R.string.editor_move_up_cd)) },
              leadingIcon = { Icon(Icons.Rounded.ArrowUpward, contentDescription = null) },
              enabled = canMoveUp,
              onClick = {
                showMoreMenu = false
                onMoveUp()
              },
            )
            DropdownMenuItem(
              text = { Text(stringResource(R.string.editor_move_down_cd)) },
              leadingIcon = { Icon(Icons.Rounded.ArrowDownward, contentDescription = null) },
              enabled = canMoveDown,
              onClick = {
                showMoreMenu = false
                onMoveDown()
              },
            )
            DropdownMenuItem(
              text = { Text(stringResource(R.string.editor_edit_step_cd)) },
              leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
              onClick = {
                showMoreMenu = false
                onEdit()
              },
            )
            DropdownMenuItem(
              text = { Text(stringResource(R.string.editor_inspect_step_cd)) },
              leadingIcon = { Icon(Icons.Rounded.Info, contentDescription = null) },
              onClick = {
                showMoreMenu = false
                onInspect()
              },
            )
            HorizontalDivider()
            DropdownMenuItem(
              text = {
                Text(
                  text = stringResource(R.string.editor_delete_step_cd),
                  color = MaterialTheme.colorScheme.error,
                )
              },
              leadingIcon = {
                Icon(
                  imageVector = Icons.Rounded.Delete,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.error,
                )
              },
              enabled = canModifySteps,
              onClick = {
                showMoreMenu = false
                onDelete()
              },
              modifier = Modifier.testTag("action_menu_delete_${action.id}"),
            )
          }
        }
      }

      Text(
        text = action.description,
        style = MaterialTheme.typography.titleSmall,
        color = if (isSkipped) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
      )

      when {
        isConditional -> {
          val summary = action.payload.conditionSummary?.takeIf { it.isNotBlank() }
          val policy = action.payload.conditionErrorPolicy?.takeIf { it.isNotBlank() }
          val metaLine = buildString {
            action.payload.conditionBlockId?.let { append("Block $it") }
            if (summary != null && action.actionType != RecordedActionType.ELSE && action.actionType != RecordedActionType.END_IF) {
              if (isNotEmpty()) append(" • ")
              append(summary)
            }
            if (policy != null && (action.actionType == RecordedActionType.IF || action.actionType == RecordedActionType.ELSE_IF)) {
              if (isNotEmpty()) append(" • ")
              append("On error: $policy")
            }
          }
          if (metaLine.isNotBlank()) {
            Text(
              text = metaLine,
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }
          if (onEditCondition != null || canAddElseIf || canAddElse) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              if (onEditCondition != null) {
                AssistChip(
                  onClick = onEditCondition,
                  label = { Text(stringResource(R.string.editor_edit_condition)) },
                  modifier = Modifier.testTag("action_edit_condition_${action.id}"),
                )
              }
              if (canAddElseIf && onAddElseIf != null) {
                AssistChip(
                  onClick = onAddElseIf,
                  label = { Text(stringResource(R.string.editor_add_else_if)) },
                  modifier = Modifier.testTag("action_add_else_if_${action.id}"),
                )
              }
              if (canAddElse && onAddElse != null) {
                AssistChip(
                  onClick = onAddElse,
                  label = { Text(stringResource(R.string.editor_add_else)) },
                  modifier = Modifier.testTag("action_add_else_${action.id}"),
                )
              }
            }
          }
        }
        isLoop -> {
          val metaLine = if (action.actionType == RecordedActionType.LOOP_START) {
            buildString {
              append("Loop ${action.payload.loopBlockId.orEmpty()} • Repeat ${action.payload.loopCount ?: 1}×")
              action.payload.loopIndexVariable?.takeIf { it.isNotBlank() }?.let {
                append(" • Counter: {{$it}}")
              }
            }
          } else {
            "Closes loop ${action.payload.loopBlockId.orEmpty()}"
          }
          Text(
            text = metaLine,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
        action.actionType == RecordedActionType.DO_JOB -> {
          val jobTitle = action.payload.jobName?.takeIf { it.isNotBlank() } ?: action.payload.jobRecordingId.orEmpty()
          val repeat = action.payload.jobRepeatCount ?: 1
          Text(
            text = "Sub-Job: $jobTitle • Run ${repeat}×",
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
        action.actionType == RecordedActionType.LABEL -> {
          Text(
            text = "Anchor: @${action.payload.labelName.orEmpty()} (jump target for Go to Label)",
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
        action.actionType == RecordedActionType.GOTO_LABEL -> {
          Text(
            text = "Jump execution to label @${action.payload.targetLabelName.orEmpty()}",
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
        action.actionType == RecordedActionType.WAIT_DELAY -> {
          Text(
            text = "Fixed pause: ${action.payload.formattedDelay()} (${action.payload.delayMillis ?: 1000L}ms)",
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        action.actionType == RecordedActionType.NAVIGATE_URL -> {
          Text(
            text = "URL: ${action.payload.navigateUrl.orEmpty()}",
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.primary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
        action.actionType == RecordedActionType.SWITCH_PROFILE -> {
          val modeDesc = when (action.payload.resolvedProfileSwitchMode()) {
            com.uab.recorder.ProfileSwitchTargetMode.NEXT_PROFILE ->
              if (action.payload.switchProfileWrapAround) "Next Profile (N + 1, rotate to #1)" else "Next Profile (N + 1)"
            com.uab.recorder.ProfileSwitchTargetMode.PREVIOUS_PROFILE ->
              if (action.payload.switchProfileWrapAround) "Previous Profile (N - 1, rotate)" else "Previous Profile (N - 1)"
            com.uab.recorder.ProfileSwitchTargetMode.SPECIFIC_NUMBER -> {
              val expr = action.payload.targetProfileNumberExpression?.takeIf { it.isNotBlank() }
              val num = action.payload.targetProfileNumber
              val name = action.payload.targetProfileName?.takeIf { it.isNotBlank() }
              when {
                expr != null -> "Target Profile #$expr"
                num != null && name != null -> "Target Profile #$num ($name)"
                num != null -> "Target Profile #$num"
                name != null -> "Target Profile: $name"
                else -> "Target Profile #N"
              }
            }
          }
          val details = buildList {
            add(modeDesc)
            action.payload.conditionSummary?.takeIf { it.isNotBlank() }?.let { add("IF $it") }
            action.payload.navigateUrl?.takeIf { it.isNotBlank() }?.let { add("Then open $it") }
          }.joinToString(" • ")
          Text(
            text = details,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.secondary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
          )
        }
        action.actionType == RecordedActionType.SWITCH_TAB -> {
          val modeDesc = when (action.payload.resolvedTabSwitchMode()) {
            com.uab.recorder.TabSwitchTargetMode.NEXT_TAB ->
              if (action.payload.switchTabWrapAround) "Next Tab (N + 1, rotate to #1)" else "Next Tab (N + 1)"
            com.uab.recorder.TabSwitchTargetMode.PREVIOUS_TAB ->
              if (action.payload.switchTabWrapAround) "Previous Tab (N - 1, rotate)" else "Previous Tab (N - 1)"
            com.uab.recorder.TabSwitchTargetMode.NEW_TAB -> "Open New Tab"
            com.uab.recorder.TabSwitchTargetMode.SPECIFIC_NUMBER -> {
              val expr = action.payload.targetTabNumberExpression?.takeIf { it.isNotBlank() }
              val num = action.payload.targetTabNumber
              when {
                expr != null -> "Target Tab #$expr"
                num != null -> "Target Tab #$num"
                else -> "Target Tab #N"
              }
            }
          }
          val details = buildList {
            add(modeDesc)
            action.payload.conditionSummary?.takeIf { it.isNotBlank() }?.let { add("IF $it") }
            action.payload.navigateUrl?.takeIf { it.isNotBlank() }?.let { add("Then open $it") }
          }.joinToString(" • ")
          Text(
            text = details,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.secondary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
          )
        }
        action.actionType == RecordedActionType.OPEN_BOOKMARK -> {
          val expr = action.payload.targetBookmarkNumberExpression?.takeIf { it.isNotBlank() }
          val num = action.payload.targetBookmarkNumber
          val title = action.payload.targetBookmarkTitle?.takeIf { it.isNotBlank() }
          val targetDesc = when {
            expr != null -> "Universal Bookmark #$expr"
            num != null && title != null -> "Universal Bookmark #$num ($title)"
            num != null -> "Universal Bookmark #$num"
            title != null -> "Universal Bookmark: $title"
            else -> "Universal Bookmark #N"
          }
          val details = buildList {
            add(targetDesc)
            if (action.payload.openBookmarkInNewTab) add("Open in New Tab")
            action.payload.conditionSummary?.takeIf { it.isNotBlank() }?.let { add("IF $it") }
          }.joinToString(" • ")
          Text(
            text = details,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.secondary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
          )
        }
        action.actionType == RecordedActionType.DOWNLOAD_CONFIRM -> {
          val details = buildList {
            add("Decision: ${action.payload.resolvedDownloadDecision().displayName}")
            action.payload.downloadFilenamePattern?.takeIf { it.isNotBlank() }?.let { add("File: $it") }
            if (action.payload.downloadAcknowledgeDanger) add("Danger Ack")
            if (!action.payload.downloadTreeUri.isNullOrBlank()) add("SAF Auto-Folder")
          }.joinToString(" • ")
          Text(
            text = details,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.secondary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
          )
        }
        action.actionType == RecordedActionType.DIALOG_RESPONSE -> {
          val details = buildList {
            add("${action.payload.dialogType ?: "CONFIRM"}: ${action.payload.resolvedDialogDecision().displayName}")
            action.payload.dialogPromptText?.takeIf { it.isNotBlank() }?.let { add("Prompt: \"$it\"") }
            action.payload.dialogMessageContains?.takeIf { it.isNotBlank() }?.let { add("Msg: $it") }
          }.joinToString(" • ")
          Text(
            text = details,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.secondary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
          )
        }
        action.actionType == RecordedActionType.PERMISSION_RESPONSE -> {
          val details = buildList {
            add("Decision: ${action.payload.resolvedPermissionDecision().displayName}")
            if (action.payload.permissionTypes.isNotEmpty()) {
              add(action.payload.permissionTypes.joinToString(", "))
            }
            action.payload.permissionOrigin?.takeIf { it.isNotBlank() }?.let { add(it) }
          }.joinToString(" • ")
          Text(
            text = details,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.secondary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
          )
        }
        action.actionType == RecordedActionType.UPLOAD_FROM_VAULT -> {
          val details = buildList {
            add("Vault: ${action.payload.uploadVaultName?.takeIf { it.isNotBlank() } ?: "Auto / Default"}")
            add("Mode: ${action.payload.resolvedUploadSelectionMode().displayName}")
            action.payload.uploadFilePattern?.takeIf { it.isNotBlank() }?.let { add("Pattern: $it") }
            val max = action.payload.uploadMaxFiles ?: 1
            if (max > 1) add("Max: $max")
          }.joinToString(" • ")
          Text(
            text = details,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.secondary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
          )
        }
        action.actionType == RecordedActionType.BROWSER_ACTION -> {
          val nav = action.payload.resolvedBrowserActionType()
          val details = if (nav == com.uab.recorder.BrowserNavigationActionType.SET_USER_AGENT) {
            "Switch View Mode -> ${action.payload.userAgentMode ?: "DESKTOP"}"
          } else {
            "Browser Navigation: ${nav.displayName}"
          }
          Text(
            text = details,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.secondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
        action.actionType == RecordedActionType.COMMENT -> {
          action.payload.commentText?.takeIf { it.isNotBlank() }?.let { note ->
            Text(
              text = note,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 3,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        action.actionType == RecordedActionType.SET_VARIABLE -> {
          Text(
            text = "Updates execution variable for downstream steps",
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        else -> {
          val selectorPreview = action.target.primarySelector?.value
            ?: action.target.preferredDisplayLabel()
          Text(
            text = "Target: ${action.target.preferredDisplayLabel()} • $selectorPreview",
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      if (liveActionResult != null && liveActionResult.diagnosticMessage.isNotBlank()) {
        Text(
          text = "${liveActionResult.status.name} (${liveActionResult.durationMillis}ms): ${liveActionResult.diagnosticMessage}",
          style = MaterialTheme.typography.bodySmall,
          color = if (liveActionResult.status == ActionExecutionStatus.FAILED) {
            MaterialTheme.colorScheme.error
          } else {
            MaterialTheme.colorScheme.primary
          },
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.testTag("action_exec_result_note_${action.id}"),
        )
      }

      if (action.payload.isValueRedacted || action.target.isSensitiveField) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.Shield,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(16.dp),
          )
          Text(
            text = stringResource(R.string.editor_sensitive_redacted),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
          )
        }
      }

      validation?.let { result ->
        val isPositive = result.outcome == ElementReidentificationOutcome.EXACT_MATCH ||
          result.outcome == ElementReidentificationOutcome.ALTERNATIVE_MATCH
        Surface(
          shape = MaterialTheme.shapes.small,
          color = if (isPositive) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("action_validation_result_${action.id}"),
        ) {
          Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Icon(
                imageVector = if (isPositive) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = if (isPositive) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(16.dp),
              )
              Text(
                text = "${result.outcome.displayName} (matches: ${result.matchCount})",
                style = MaterialTheme.typography.labelMedium,
                color = if (isPositive) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onErrorContainer,
              )
            }
            Text(
              text = result.message,
              style = MaterialTheme.typography.bodySmall,
              color = if (isPositive) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
              text = result.stabilityNote,
              style = MaterialTheme.typography.labelSmall,
              color = if (isPositive) MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.8f),
            )
          }
        }
      }

      // Quick insert & target actions strip
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        AssistChip(
          onClick = onAddStepAbove,
          enabled = canModifySteps,
          leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(14.dp)) },
          label = { Text(stringResource(R.string.step_add_above_short), style = MaterialTheme.typography.labelSmall) },
          modifier = Modifier.testTag("action_add_above_${action.id}"),
        )
        AssistChip(
          onClick = onAddStepBelow,
          enabled = canModifySteps,
          leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(14.dp)) },
          label = { Text(stringResource(R.string.step_add_below_short), style = MaterialTheme.typography.labelSmall) },
          modifier = Modifier.testTag("action_add_below_${action.id}"),
        )
        if (!isFlowUtility && action.target.allCandidateSelectors().isNotEmpty()) {
          OutlinedButton(
            onClick = onValidate,
            enabled = !isValidating,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("action_validate_${action.id}"),
          ) {
            if (isValidating) {
              CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
            } else {
              Icon(Icons.AutoMirrored.Rounded.FactCheck, contentDescription = null, modifier = Modifier.size(15.dp))
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(stringResource(R.string.editor_validate_target), style = MaterialTheme.typography.labelSmall)
          }
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        IconButton(
          onClick = onMoveUp,
          enabled = canMoveUp,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("action_move_up_${action.id}"),
        ) {
          Icon(Icons.Rounded.ArrowUpward, contentDescription = stringResource(R.string.editor_move_up_cd))
        }
        IconButton(
          onClick = onMoveDown,
          enabled = canMoveDown,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("action_move_down_${action.id}"),
        ) {
          Icon(Icons.Rounded.ArrowDownward, contentDescription = stringResource(R.string.editor_move_down_cd))
        }
        IconButton(
          onClick = onEdit,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("action_edit_${action.id}"),
        ) {
          Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.editor_edit_step_cd))
        }
        IconButton(
          onClick = onInspect,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("action_inspect_${action.id}"),
        ) {
          Icon(Icons.Rounded.Info, contentDescription = stringResource(R.string.editor_inspect_step_cd))
        }
        if (onCopyTarget != null) {
          IconButton(
            onClick = onCopyTarget,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("action_copy_target_${action.id}"),
          ) {
            Icon(
              Icons.Rounded.ContentCopy,
              contentDescription = stringResource(R.string.workspace_copy_element),
              modifier = Modifier.size(18.dp),
            )
          }
        }
        if (onDuplicate != null) {
          IconButton(
            onClick = onDuplicate,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("action_duplicate_${action.id}"),
          ) {
            Icon(
              Icons.Rounded.ControlPointDuplicate,
              contentDescription = stringResource(R.string.workspace_duplicate_step_cd),
              modifier = Modifier.size(18.dp),
            )
          }
        }
        Spacer(modifier = Modifier.weight(1f))
        IconButton(
          onClick = onDelete,
          enabled = canModifySteps,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("action_delete_${action.id}"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Delete,
            contentDescription = stringResource(R.string.editor_delete_step_cd),
            tint = MaterialTheme.colorScheme.error,
          )
        }
      }
    }
  }
}

@Composable
private fun ActionDetailSheetContent(
  action: RecordedActionRecord,
  validation: ElementReidentificationResult?,
  onClose: () -> Unit,
) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp)
      .padding(bottom = 24.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text("Step #${action.sequenceNumber} • ${action.actionType.displayName}", style = MaterialTheme.typography.titleLarge)
        Text(
          text = action.description,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      TextButton(onClick = onClose) { Text("Close") }
    }

    Card(
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Text("Page URL: ${action.payload.pageUrl.ifBlank { "—" }}", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        Text("Tag / Category: <${action.target.tagName.ifBlank { "?" }}> • ${action.target.elementCategory}", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        Text("Frame Path: ${action.target.framePath.joinToString(" › ")}", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        if (action.target.isInShadowDom) {
          Text("Shadow Hosts: ${action.target.shadowHostSelectors.joinToString(" >>> ")}", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.inputText?.let {
          Text("Input Value: $it", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        if (action.payload.isValueRedacted) {
          Text("Input Value: [REDACTED — sensitive field]", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        action.payload.selectedOptionLabel?.let {
          Text("Selected Option: $it (${action.payload.selectedOptionValue.orEmpty()})", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.checkedState?.let {
          Text("Checked State: $it", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.scrollDirection?.let {
          Text("Scroll: $it -> (${action.payload.scrollTargetX?.toInt() ?: 0}, ${action.payload.scrollTargetY?.toInt() ?: 0})", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.waitTimeoutMillis?.let {
          Text("Wait Timeout: ${it}ms", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.extractionDefinitionId?.let { defId ->
          Text("Extraction Definition: $defId", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.extractionOutputVariable?.takeIf { it.isNotBlank() }?.let { outVar ->
          Text("Output Variable: {{$outVar}}", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.extractionFailurePolicy?.takeIf { it.isNotBlank() }?.let { policy ->
          Text("Extraction Failure Policy: $policy", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.conditionBlockId?.takeIf { it.isNotBlank() }?.let { blk ->
          Text("Condition Block ID: $blk", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.conditionSummary?.takeIf { it.isNotBlank() }?.let { summary ->
          Text("Condition Expression: $summary", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.conditionErrorPolicy?.takeIf { it.isNotBlank() }?.let { errPol ->
          Text("Condition Error Policy: $errPol", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.labelName?.takeIf { it.isNotBlank() }?.let { lbl ->
          Text("Label Name: @$lbl", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.targetLabelName?.takeIf { it.isNotBlank() }?.let { targetLbl ->
          Text("Target Label: @$targetLbl", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.loopBlockId?.takeIf { it.isNotBlank() }?.let { loopId ->
          Text("Loop Block ID: $loopId", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.loopCount?.let { count ->
          Text("Loop Repeat Count: ${count}×", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.loopIndexVariable?.takeIf { it.isNotBlank() }?.let { idxVar ->
          Text("Loop Index Variable: {{$idxVar}}", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.jobRecordingId?.takeIf { it.isNotBlank() }?.let { jobId ->
          Text("Sub-Job: ${action.payload.jobName.orEmpty().ifBlank { jobId }} ($jobId)", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.jobRepeatCount?.let { repeat ->
          Text("Sub-Job Repeat: ${repeat}×", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.delayMillis?.let { delayMs ->
          Text("Wait Delay: ${action.payload.formattedDelay()} (${delayMs}ms)", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.navigateUrl?.takeIf { it.isNotBlank() }?.let { navUrl ->
          Text("Open URL: $navUrl", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.downloadDecision?.takeIf { it.isNotBlank() }?.let { dec ->
          Text("Download Decision: $dec (${action.payload.downloadFilenamePattern.orEmpty().ifBlank { "any file" }})", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.dialogDecision?.takeIf { it.isNotBlank() }?.let { dec ->
          Text("Dialog Response (${action.payload.dialogType ?: "CONFIRM"}): $dec", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.permissionDecision?.takeIf { it.isNotBlank() }?.let { dec ->
          Text("Site Permission: $dec (${action.payload.permissionTypes.joinToString(", ").ifBlank { "Site" }})", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.browserActionType?.takeIf { it.isNotBlank() }?.let { nav ->
          Text("Browser Action: $nav ${action.payload.userAgentMode?.let { "($it)" }.orEmpty()}", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily))
        }
        action.payload.commentText?.takeIf { it.isNotBlank() }?.let { note ->
          Text("Note: $note", style = MaterialTheme.typography.bodySmall)
        }
      }
    }

    val selectors = action.target.allCandidateSelectors()
    Text("Stored Re-identification Selectors (${selectors.size})", style = MaterialTheme.typography.titleSmall)
    selectors.forEachIndexed { idx, sel ->
      Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = "${if (idx == 0) "[Primary] " else "[Alt $idx] "}${sel.type.name}: ${sel.value}",
          style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
          modifier = Modifier.padding(8.dp),
        )
      }
    }

    validation?.let { res ->
      Text(
        text = "Last Re-identification Check: ${res.outcome.displayName} — ${res.message}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.primary,
      )
    }
  }
}

@Composable
private fun RenameAutomationDialog(
  initialName: String,
  initialDescription: String,
  onConfirm: (String, String) -> Unit,
  onDismiss: () -> Unit,
) {
  var nameInput by remember(initialName) { mutableStateOf(initialName) }
  var descInput by remember(initialDescription) { mutableStateOf(initialDescription) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Rename Automation") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = nameInput,
          onValueChange = { nameInput = it },
          label = { Text("Automation Name") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("rename_recording_input"),
        )
        OutlinedTextField(
          value = descInput,
          onValueChange = { descInput = it },
          label = { Text("Description") },
          maxLines = 3,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = { onConfirm(nameInput.trim(), descInput.trim()) },
        enabled = nameInput.trim().isNotEmpty(),
        modifier = Modifier.testTag("rename_recording_save_button"),
      ) {
        Text("Save")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}

@Composable
private fun CopyAutomationFlowDialog(
  source: RecordingDraft,
  allRecordings: List<RecordingDraft>,
  onDuplicateAsNew: (String) -> Unit,
  onCopyIntoTarget: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  var copyIntoExisting by remember { mutableStateOf(false) }
  var newCopyName by remember(source.name) { mutableStateOf("${source.name} (Copy)") }
  val candidateTargets = remember(allRecordings, source.id) {
    allRecordings.filter { it.id != source.id } + allRecordings.filter { it.id == source.id }
  }
  var selectedTargetId by remember(candidateTargets) {
    mutableStateOf(candidateTargets.firstOrNull { it.id != source.id }?.id ?: candidateTargets.firstOrNull()?.id)
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.action_copy_automation)) },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = "Source: \"${source.name}\" (${source.actionCount} steps)",
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.primary,
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          FilterChip(
            selected = !copyIntoExisting,
            onClick = { copyIntoExisting = false },
            label = { Text(stringResource(R.string.copy_dialog_mode_duplicate)) },
            modifier = Modifier
              .weight(1f)
              .testTag("copy_automation_mode_duplicate"),
          )
          FilterChip(
            selected = copyIntoExisting,
            onClick = { copyIntoExisting = true },
            label = { Text(stringResource(R.string.copy_dialog_mode_into_existing)) },
            modifier = Modifier
              .weight(1f)
              .testTag("copy_automation_mode_merge"),
          )
        }

        if (!copyIntoExisting) {
          OutlinedTextField(
            value = newCopyName,
            onValueChange = { newCopyName = it },
            label = { Text(stringResource(R.string.copy_dialog_new_name_label)) },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("copy_automation_new_name_input"),
          )
        } else {
          Text(
            text = stringResource(R.string.copy_dialog_pick_target_automation),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          if (candidateTargets.isEmpty()) {
            Text(
              text = stringResource(R.string.copy_dialog_no_other_targets),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
            )
          } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              candidateTargets.forEach { target ->
                val isSelected = selectedTargetId == target.id
                Surface(
                  onClick = { selectedTargetId = target.id },
                  shape = RoundedCornerShape(10.dp),
                  color = if (isSelected) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                  } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                  },
                  border = BorderStroke(
                    1.dp,
                    if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                  ),
                  modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("copy_automation_target_${target.id}"),
                ) {
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                  ) {
                    RadioButton(
                      selected = isSelected,
                      onClick = null,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                      Text(
                        text = if (target.id == source.id) "${target.name} (append to self)" else target.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                      Text(
                        text = "${target.actionCount} ${if (target.actionCount == 1) "step" else "steps"}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                    }
                  }
                }
              }
            }
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          if (!copyIntoExisting) {
            onDuplicateAsNew(newCopyName.trim())
          } else {
            selectedTargetId?.let(onCopyIntoTarget)
          }
        },
        enabled = if (!copyIntoExisting) {
          newCopyName.trim().isNotEmpty()
        } else {
          !selectedTargetId.isNullOrBlank() && source.actionCount > 0
        },
        modifier = Modifier.testTag("copy_automation_confirm_button"),
      ) {
        Text(
          stringResource(
            if (!copyIntoExisting) R.string.copy_dialog_confirm_duplicate else R.string.copy_dialog_confirm_merge
          )
        )
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}

private fun formatShortTimestamp(millis: Long): String {
  if (millis <= 0L) return "—"
  return SimpleDateFormat("MMM d, HH:mm:ss", Locale.US).format(Date(millis))
}
