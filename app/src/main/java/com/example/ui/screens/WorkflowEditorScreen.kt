package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Notes
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Preview
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.viewmodel.RecorderUiState
import com.example.viewmodel.RecorderViewModel
import com.example.viewmodel.WorkflowViewModel
import com.uab.workflow.WorkflowConnectionType
import com.uab.workflow.WorkflowNodeConfig
import com.uab.workflow.WorkflowNodeType
import com.uab.workflow.WorkflowPorts
import com.uab.workflow.effectiveRunCondition
import com.uab.workflow.supportsRunCondition

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkflowEditorScreen(
  workflowId: String,
  viewModel: WorkflowViewModel,
  recorderViewModel: RecorderViewModel? = null,
  onNavigateBack: () -> Unit,
  onNavigateToBrowser: () -> Unit,
  onContinueRecordingWorkflow: (workflowId: String, name: String, startUrl: String) -> Unit = { _, _, _ -> },
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val recorderState = recorderViewModel?.uiState?.collectAsStateWithLifecycle()?.value ?: RecorderUiState()
  var editingNodeId by remember { mutableStateOf<String?>(null) }
  var conditionEditingNodeId by remember { mutableStateOf<String?>(null) }
  var isStepsView by remember { mutableStateOf(false) }
  var previewSheetTab by remember { mutableIntStateOf(-1) }
  var showRenameDialog by remember { mutableStateOf(false) }
  var showCopyDialog by remember { mutableStateOf(false) }

  LaunchedEffect(workflowId) {
    if (uiState.activeWorkflow?.id != workflowId) {
      viewModel.openWorkflow(workflowId)
    }
  }

  LaunchedEffect(
    recorderState.recordingSnapshot.lastAppendedWorkflowId,
    recorderState.recordingSnapshot.lastAppendedWorkflowStepCount,
  ) {
    if (recorderState.recordingSnapshot.lastAppendedWorkflowId == workflowId) {
      viewModel.refreshActiveWorkflowIfMatches(workflowId)
    }
  }

  BackHandler {
    onNavigateBack()
  }

  val workflow = uiState.activeWorkflow
  val selectedNode = workflow?.graph?.nodes?.firstOrNull { it.id == uiState.selectedNodeId }
  val selectedConnection = workflow?.graph?.connections?.firstOrNull { it.id == uiState.selectedConnectionId }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
      .testTag("workflow_editor_screen"),
  ) {
    TopAppBar(
      title = {
        Column {
          Text(
            text = workflow?.name ?: "Loading Workflow...",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          if (workflow != null) {
            Text(
              text = "rev ${workflow.revision} • ${stringResource(if (uiState.hasUnsavedChanges) R.string.workflow_editor_save_unsaved_label else R.string.workflow_editor_saved_label)}",
              style = MaterialTheme.typography.labelSmall,
              color = if (uiState.hasUnsavedChanges) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
              fontWeight = if (uiState.hasUnsavedChanges) FontWeight.SemiBold else FontWeight.Normal,
            )
          }
        }
      },
      navigationIcon = {
        IconButton(
          onClick = onNavigateBack,
          modifier = Modifier.testTag("workflow_editor_back_button"),
        ) {
          Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to workflows")
        }
      },
      actions = {
        IconButton(
          onClick = { viewModel.saveActiveWorkflow() },
          enabled = workflow != null,
          modifier = Modifier.testTag("workflow_editor_save_button"),
        ) {
          Icon(
            Icons.Rounded.Save,
            contentDescription = stringResource(R.string.workflow_editor_save),
            tint = if (uiState.hasUnsavedChanges) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        IconButton(
          onClick = {
            viewModel.validateNow()
            previewSheetTab = 1
          },
          enabled = workflow != null,
          modifier = Modifier.testTag("workflow_editor_preview_button"),
        ) {
          Icon(Icons.Rounded.Preview, contentDescription = stringResource(R.string.workflow_editor_preview))
        }
        Button(
          onClick = viewModel::prepareRunActiveWorkflow,
          enabled = uiState.isValidCompiledPlanReady && !uiState.executionState.status.isActive(),
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
          modifier = Modifier
            .padding(end = 8.dp)
            .testTag("workflow_editor_run_button"),
        ) {
          Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(4.dp))
          Text(stringResource(R.string.workflow_editor_run))
        }
      },
    )

    // Validation status bar & Canvas/Steps mode toggle
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .background(MaterialTheme.colorScheme.surfaceContainerLow)
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = 12.dp, vertical = 6.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      FilterChip(
        selected = !isStepsView,
        onClick = { isStepsView = false },
        label = { Text(stringResource(R.string.workflow_view_canvas), style = MaterialTheme.typography.labelSmall) },
        modifier = Modifier.testTag("workflow_mode_canvas_chip"),
      )
      FilterChip(
        selected = isStepsView,
        onClick = { isStepsView = true },
        label = { Text(stringResource(R.string.workflow_view_steps), style = MaterialTheme.typography.labelSmall) },
        modifier = Modifier.testTag("workflow_mode_steps_chip"),
      )

      FilterChip(
        selected = uiState.hasUnsavedChanges,
        onClick = { viewModel.saveActiveWorkflow() },
        enabled = workflow != null,
        leadingIcon = {
          Icon(
            imageVector = if (uiState.hasUnsavedChanges) Icons.Rounded.Save else Icons.Rounded.CheckCircle,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
          )
        },
        label = {
          Text(
            text = stringResource(
              if (uiState.hasUnsavedChanges) R.string.workflow_editor_save_button_label
              else R.string.workflow_editor_saved_label
            ),
            style = MaterialTheme.typography.labelSmall,
          )
        },
        modifier = Modifier.testTag("workflow_status_save_chip"),
      )

      FilterChip(
        selected = uiState.validationResult.isValid,
        onClick = {
          viewModel.validateNow()
          previewSheetTab = 0
        },
        leadingIcon = {
          Icon(
            imageVector = if (uiState.validationResult.isValid) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = if (uiState.validationResult.isValid) Color(0xFF1E8E5A) else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(16.dp),
          )
        },
        label = {
          Text(
            if (uiState.validationResult.isValid) {
              "Valid • ${uiState.compiledPlan?.compiledActions?.size ?: 0} steps"
            } else {
              "${uiState.validationResult.errors.size} error(s)"
            },
            style = MaterialTheme.typography.labelSmall,
          )
        },
        modifier = Modifier.testTag("workflow_validation_status_chip"),
      )

      AssistChip(
        onClick = { previewSheetTab = 2 },
        label = { Text("Revs (${uiState.revisions.size})") },
        modifier = Modifier.testTag("workflow_revisions_chip"),
      )

      if (workflow != null) {
        val workflowStartUrl = remember(workflow) {
          workflow.graph.nodes
            .firstOrNull { it.nodeType == WorkflowNodeType.START }
            ?.let { it.config as? WorkflowNodeConfig.StartConfig }
            ?.startUrl
            .orEmpty()
        }
        AssistChip(
          onClick = {
            if (uiState.hasUnsavedChanges) {
              viewModel.saveActiveWorkflow()
            }
            onContinueRecordingWorkflow(workflow.id, workflow.name, workflowStartUrl)
          },
          leadingIcon = {
            Icon(
              imageVector = Icons.Rounded.FiberManualRecord,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.error,
              modifier = Modifier.size(14.dp),
            )
          },
          label = { Text(stringResource(R.string.action_continue_recording), style = MaterialTheme.typography.labelSmall) },
          modifier = Modifier.testTag("workflow_editor_continue_record_chip"),
        )
        AssistChip(
          onClick = { showRenameDialog = true },
          leadingIcon = {
            Icon(
              imageVector = Icons.Rounded.Edit,
              contentDescription = null,
              modifier = Modifier.size(16.dp),
            )
          },
          label = { Text(stringResource(R.string.action_rename_workflow), style = MaterialTheme.typography.labelSmall) },
          modifier = Modifier.testTag("workflow_editor_rename_chip"),
        )
        AssistChip(
          onClick = {
            if (uiState.hasUnsavedChanges) {
              viewModel.saveActiveWorkflow()
            }
            showCopyDialog = true
          },
          leadingIcon = {
            Icon(
              imageVector = Icons.Rounded.ContentCopy,
              contentDescription = null,
              modifier = Modifier.size(16.dp),
            )
          },
          label = { Text(stringResource(R.string.action_copy_workflow), style = MaterialTheme.typography.labelSmall) },
          modifier = Modifier.testTag("workflow_editor_copy_chip"),
        )
      }
    }

    val resumableChk = uiState.resumableCheckpoint
    AnimatedVisibility(visible = resumableChk != null && !uiState.executionState.status.isActive()) {
      if (resumableChk != null) {
        Surface(
          color = MaterialTheme.colorScheme.secondaryContainer,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("workflow_checkpoint_banner"),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "In-Session Checkpoint Ready",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
              )
              Text(
                text = "Resume at step #${resumableChk.nextActionIndex + 1}/${resumableChk.totalActions} (rev ${resumableChk.workflowRevision})",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
              )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
              TextButton(
                onClick = viewModel::discardActiveCheckpoint,
                modifier = Modifier.testTag("workflow_discard_checkpoint_button"),
              ) {
                Text(stringResource(R.string.m11_checkpoint_discard_button))
              }
              Button(
                onClick = {
                  viewModel.resumeActiveWorkflowFromCheckpoint(
                    onStartedNavigateToBrowser = onNavigateToBrowser,
                  )
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.testTag("workflow_resume_checkpoint_button"),
              ) {
                Text(stringResource(R.string.m11_checkpoint_resume_button))
              }
            }
          }
        }
      }
    }

    AnimatedVisibility(visible = uiState.pendingConnection != null) {
      val pending = uiState.pendingConnection
      Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("workflow_connect_mode_banner"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "Connect mode (${pending?.connectionType?.displayName.orEmpty()}): Tap a destination node on canvas.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
          )
          TextButton(
            onClick = viewModel::cancelPortConnection,
            modifier = Modifier.testTag("workflow_cancel_connect_button"),
          ) {
            Text("Cancel")
          }
        }
      }
    }

    AnimatedVisibility(visible = !uiState.errorMessage.isNullOrBlank()) {
      Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("workflow_editor_error_banner"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = uiState.errorMessage.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.weight(1f),
          )
          TextButton(onClick = viewModel::dismissMessages) { Text("Dismiss") }
        }
      }
    }

    AnimatedVisibility(visible = !uiState.feedbackMessage.isNullOrBlank() && uiState.errorMessage.isNullOrBlank()) {
      Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("workflow_editor_feedback_banner"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = uiState.feedbackMessage.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
          )
          TextButton(onClick = viewModel::dismissMessages) { Text("OK") }
        }
      }
    }

    // Center Visual Canvas or Step-by-Step Editor
    Box(modifier = Modifier.weight(1f)) {
      if (workflow != null) {
        if (isStepsView) {
          WorkflowStepsListView(
            workflow = workflow,
            selectedNodeId = uiState.selectedNodeId,
            validationResult = uiState.validationResult,
            canRunFromNode = uiState.isValidCompiledPlanReady && !uiState.executionState.status.isActive(),
            onSelectNode = viewModel::selectNode,
            onEditNode = { id -> editingNodeId = id },
            onEditCondition = { id -> conditionEditingNodeId = id },
            onRunFromNode = viewModel::prepareRunFromNode,
            onToggleEnabled = viewModel::toggleNodeEnabled,
            onDuplicateNode = viewModel::duplicateNode,
            onDeleteNode = viewModel::deleteNode,
          )
        } else {
          WorkflowCanvasView(
            workflow = workflow,
            dragOffsets = uiState.dragOffsets,
            selectedNodeId = uiState.selectedNodeId,
            selectedConnectionId = uiState.selectedConnectionId,
            pendingConnection = uiState.pendingConnection,
            viewport = uiState.canvasViewport,
            validationResult = uiState.validationResult,
            onSelectNode = viewModel::selectNode,
            onOpenNodeConfig = { id -> editingNodeId = id },
            onSelectConnection = viewModel::selectConnection,
            onStartPortConnection = viewModel::startPortConnection,
            onNodeDragDelta = viewModel::onNodeDragDelta,
            onCommitNodeDrag = viewModel::commitNodeDrag,
            onUpdateViewport = viewModel::updateCanvasViewport,
            onZoomIn = viewModel::zoomIn,
            onZoomOut = viewModel::zoomOut,
            onResetZoom = viewModel::resetZoom,
            onFitToScreen = viewModel::fitCanvasToNodes,
            onCenterSelected = viewModel::focusNode,
          )
        }
      }
    }

    // Selected Node / Edge Quick Action Bar
    if (!isStepsView && (selectedNode != null || selectedConnection != null)) {
      Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("workflow_selection_toolbar"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          if (selectedNode != null) {
            Text(
              text = selectedNode.displayName,
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.SemiBold,
            )
            OutlinedButton(
              onClick = { editingNodeId = selectedNode.id },
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
              modifier = Modifier.testTag("workflow_configure_node_button"),
            ) {
              Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
              Spacer(Modifier.width(4.dp))
              Text("Configure")
            }
            if (
              selectedNode.enabled &&
              selectedNode.nodeType != WorkflowNodeType.START &&
              selectedNode.nodeType != WorkflowNodeType.NOTE &&
              selectedNode.nodeType != WorkflowNodeType.END
            ) {
              FilledTonalButton(
                onClick = { viewModel.prepareRunFromNode(selectedNode.id) },
                enabled = uiState.isValidCompiledPlanReady && !uiState.executionState.status.isActive(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.testTag("workflow_canvas_run_from_node_button"),
              ) {
                Icon(
                  Icons.Rounded.PlayArrow,
                  contentDescription = stringResource(R.string.workflow_step_run_from_here_cd),
                  modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.workflow_step_run_from_here))
              }
            }
            if (selectedNode.nodeType == WorkflowNodeType.CONDITION || selectedNode.config.supportsRunCondition()) {
              OutlinedButton(
                onClick = { conditionEditingNodeId = selectedNode.id },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.testTag("workflow_edit_node_condition_button"),
              ) {
                Icon(Icons.Rounded.AccountTree, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.workflow_step_condition_short))
              }
            }
            if (selectedNode.nodeType == WorkflowNodeType.CONDITION) {
              AssistChip(
                onClick = {
                  viewModel.startPortConnection(selectedNode.id, WorkflowPorts.PORT_TRUE, WorkflowConnectionType.CONDITION_TRUE)
                },
                label = { Text("Link TRUE") },
                modifier = Modifier.testTag("workflow_link_true_button"),
              )
              AssistChip(
                onClick = {
                  viewModel.startPortConnection(selectedNode.id, WorkflowPorts.PORT_FALSE, WorkflowConnectionType.CONDITION_FALSE)
                },
                label = { Text("Link FALSE") },
                modifier = Modifier.testTag("workflow_link_false_button"),
              )
            } else if (selectedNode.nodeType.canHaveOutgoing()) {
              AssistChip(
                onClick = {
                  viewModel.startPortConnection(selectedNode.id, WorkflowPorts.PORT_OUT, WorkflowConnectionType.SEQUENCE)
                },
                label = { Text("Link Next") },
                modifier = Modifier.testTag("workflow_link_out_button"),
              )
            }
            if (selectedNode.nodeType.supportsDisable()) {
              AssistChip(
                onClick = { viewModel.toggleNodeEnabled(selectedNode.id) },
                label = { Text(if (selectedNode.enabled) "Disable" else "Enable") },
                modifier = Modifier.testTag("workflow_toggle_node_enabled_button"),
              )
            }
            if (selectedNode.nodeType != WorkflowNodeType.START) {
              AssistChip(
                onClick = { viewModel.duplicateNode(selectedNode.id) },
                label = { Text("Duplicate") },
                leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp)) },
                modifier = Modifier.testTag("workflow_duplicate_node_button"),
              )
              AssistChip(
                onClick = { viewModel.deleteNode(selectedNode.id) },
                label = { Text("Delete") },
                leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(14.dp)) },
                modifier = Modifier.testTag("workflow_delete_node_button"),
              )
            }
          } else if (selectedConnection != null) {
            Text(
              text = "Edge: ${selectedConnection.connectionType.displayName}",
              style = MaterialTheme.typography.labelLarge,
            )
            OutlinedButton(
              onClick = { viewModel.deleteConnection(selectedConnection.id) },
              modifier = Modifier.testTag("workflow_delete_edge_button"),
            ) {
              Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(14.dp))
              Spacer(Modifier.width(4.dp))
              Text("Delete Connection")
            }
          }
        }
      }
    }

    HorizontalDivider()

    // Bottom Node Insertion Palette
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .background(MaterialTheme.colorScheme.surface)
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = 10.dp, vertical = 8.dp)
        .testTag("workflow_node_palette"),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      AssistChip(
        onClick = { viewModel.addNode(WorkflowNodeType.ACTION) },
        leadingIcon = { Icon(Icons.Rounded.TouchApp, contentDescription = null, modifier = Modifier.size(16.dp)) },
        label = { Text("+ Action") },
        modifier = Modifier.testTag("workflow_add_action_button"),
      )
      AssistChip(
        onClick = { viewModel.addNode(WorkflowNodeType.CONDITION) },
        leadingIcon = { Icon(Icons.Rounded.AccountTree, contentDescription = null, modifier = Modifier.size(16.dp)) },
        label = { Text("+ Condition") },
        modifier = Modifier.testTag("workflow_add_condition_button"),
      )
      AssistChip(
        onClick = { viewModel.addNode(WorkflowNodeType.EXTRACTION) },
        leadingIcon = { Icon(Icons.Rounded.TableChart, contentDescription = null, modifier = Modifier.size(16.dp)) },
        label = { Text("+ Extract") },
        modifier = Modifier.testTag("workflow_add_extraction_button"),
      )
      AssistChip(
        onClick = { viewModel.addNode(WorkflowNodeType.VARIABLE) },
        leadingIcon = { Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(16.dp)) },
        label = { Text("+ Variable") },
        modifier = Modifier.testTag("workflow_add_variable_button"),
      )
      AssistChip(
        onClick = { viewModel.addNode(WorkflowNodeType.SCRIPT) },
        leadingIcon = { Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(16.dp)) },
        label = { Text("+ Script") },
        modifier = Modifier.testTag("workflow_add_script_button"),
      )
      AssistChip(
        onClick = { viewModel.addNode(WorkflowNodeType.END) },
        leadingIcon = { Icon(Icons.Rounded.Flag, contentDescription = null, modifier = Modifier.size(16.dp)) },
        label = { Text("+ End") },
        modifier = Modifier.testTag("workflow_add_end_button"),
      )
      AssistChip(
        onClick = { viewModel.addNode(WorkflowNodeType.NOTE) },
        leadingIcon = { Icon(Icons.Rounded.Notes, contentDescription = null, modifier = Modifier.size(16.dp)) },
        label = { Text("+ Note") },
        modifier = Modifier.testTag("workflow_add_note_button"),
      )
    }
  }

  val nodeToEdit = workflow?.graph?.nodes?.firstOrNull { it.id == editingNodeId }
  if (nodeToEdit != null) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = { editingNodeId = null },
      sheetState = sheetState,
    ) {
      WorkflowNodeConfigSheetContent(
        node = nodeToEdit,
        availableRecordings = uiState.availableRecordings,
        availableExtractions = uiState.availableExtractions,
        availableVariables = uiState.availableConditionVariables,
        availableScripts = uiState.availableScripts,
        availableProfiles = uiState.availableProfiles,
        availableTabs = uiState.activeProfileTabs,
        availableBookmarks = uiState.universalBookmarks,
        activePageUrl = uiState.activePageUrl,
        onSave = { name, notes, enabled, cfg, recId, actId, extId, scriptId, newType ->
          viewModel.updateNode(
            nodeId = nodeToEdit.id,
            displayName = name,
            notes = notes,
            enabled = enabled,
            config = cfg,
            linkedRecordingId = recId,
            linkedActionId = actId,
            linkedExtractionDefinitionId = extId,
            linkedScriptId = scriptId,
            newNodeType = newType,
          )
        },
        onClose = { editingNodeId = null },
        canRunFromHere = uiState.isValidCompiledPlanReady && !uiState.executionState.status.isActive(),
        onRunFromHere = { viewModel.prepareRunFromNode(nodeToEdit.id) },
      )
    }
  }

  val conditionNodeToEdit = workflow?.graph?.nodes?.firstOrNull { it.id == conditionEditingNodeId }
  if (conditionNodeToEdit != null) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val existingCond = conditionNodeToEdit.config.effectiveRunCondition()
    val isOptionalStepCondition = conditionNodeToEdit.nodeType != WorkflowNodeType.CONDITION
    ModalBottomSheet(
      onDismissRequest = { conditionEditingNodeId = null },
      sheetState = sheetState,
    ) {
      Column(modifier = Modifier.fillMaxWidth()) {
        if (isOptionalStepCondition && existingCond != null) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.End,
          ) {
            TextButton(
              onClick = {
                viewModel.updateNodeCondition(conditionNodeToEdit.id, null)
                conditionEditingNodeId = null
              },
              modifier = Modifier.testTag("workflow_quick_clear_condition_button"),
            ) {
              Text(stringResource(R.string.workflow_step_condition_clear))
            }
          }
        }
        ConditionBuilderSheetContent(
          mode = if (existingCond == null) ConditionBuilderMode.CREATE_IF else ConditionBuilderMode.EDIT_CONDITION,
          initialDefinition = existingCond,
          initialDescription = conditionNodeToEdit.displayName,
          availableVariables = uiState.availableConditionVariables,
          onSave = { updatedDef, _ ->
            viewModel.updateNodeCondition(conditionNodeToEdit.id, updatedDef)
            conditionEditingNodeId = null
          },
          onClose = { conditionEditingNodeId = null },
        )
      }
    }
  }

  if (previewSheetTab >= 0) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = { previewSheetTab = -1 },
      sheetState = sheetState,
    ) {
      WorkflowValidationAndPreviewSheetContent(
        validationResult = uiState.validationResult,
        compiledPlan = uiState.compiledPlan,
        compilationErrors = uiState.compilationErrors,
        revisions = uiState.revisions,
        diagnostics = uiState.diagnostics,
        initialTabIndex = previewSheetTab,
        onFocusNode = { nodeId -> viewModel.focusNode(nodeId) },
        onClose = { previewSheetTab = -1 },
      )
    }
  }

  if (showRenameDialog && workflow != null) {
    RenameWorkflowDialog(
      initialName = workflow.name,
      initialDescription = workflow.description,
      onConfirm = { newName, newDesc ->
        showRenameDialog = false
        viewModel.renameWorkflow(workflow.id, newName, newDesc)
      },
      onDismiss = { showRenameDialog = false },
    )
  }

  if (showCopyDialog && workflow != null) {
    CopyWorkflowDialog(
      sourceId = workflow.id,
      sourceName = workflow.name,
      allWorkflows = uiState.workflows,
      onDuplicateAsNew = { newName ->
        showCopyDialog = false
        viewModel.duplicateWorkflow(workflow.id, newName)
      },
      onCopyIntoTarget = { targetWorkflowId ->
        showCopyDialog = false
        viewModel.copyWorkflowIntoAnother(workflow.id, targetWorkflowId)
      },
      onDismiss = { showCopyDialog = false },
    )
  }

  uiState.preRunPreparation?.let { prep ->
    WorkflowPreRunDialog(
      preparation = prep,
      activeTabId = uiState.activeTabId,
      onConfirmStart = {
        viewModel.confirmAndStartPreparedWorkflow(
          onStartedNavigateToBrowser = onNavigateToBrowser,
        )
      },
      onDismiss = viewModel::dismissPreRunPreparation,
    )
  }
}
