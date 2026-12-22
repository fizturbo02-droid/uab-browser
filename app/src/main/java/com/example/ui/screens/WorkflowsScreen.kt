package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.viewmodel.WorkflowViewModel
import com.uab.workflow.WorkflowMetadata
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkflowsScreen(
  viewModel: WorkflowViewModel,
  onOpenEditor: (String) -> Unit,
  onNavigateBack: () -> Unit,
  onNavigateToBrowser: () -> Unit,
  onNavigateToScripts: () -> Unit = {},
  onContinueRecordingWorkflow: (workflowId: String, name: String) -> Unit = { _, _ -> },
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current

  var showCreateDialog by remember { mutableStateOf(false) }
  var pendingRename by remember { mutableStateOf<WorkflowMetadata?>(null) }
  var pendingCopy by remember { mutableStateOf<WorkflowMetadata?>(null) }
  var pendingDelete by remember { mutableStateOf<WorkflowMetadata?>(null) }
  var pendingExportWorkflowId by remember { mutableStateOf<String?>(null) }
  var showPasteImportDialog by remember { mutableStateOf(false) }

  val exportLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("application/json"),
  ) { uri ->
    val wfId = pendingExportWorkflowId
    pendingExportWorkflowId = null
    if (uri != null && wfId != null) {
      viewModel.exportWorkflowToUri(context.contentResolver, uri, wfId)
    }
  }

  val importLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument(),
  ) { uri ->
    if (uri != null) {
      viewModel.importWorkflowFromUri(context.contentResolver, uri, openAfterImport = false)
    }
  }

  BackHandler { onNavigateBack() }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
      .testTag("workflows_screen"),
  ) {
    TopAppBar(
      title = {
        Text(
          text = stringResource(R.string.workflows_title),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      },
      navigationIcon = {
        IconButton(
          onClick = onNavigateBack,
          modifier = Modifier.testTag("workflows_back_button"),
        ) {
          Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
        }
      },
      actions = {
        TextButton(
          onClick = onNavigateToScripts,
          modifier = Modifier.testTag("workflows_open_scripts_button"),
        ) {
          Text(stringResource(R.string.scripts_open_button))
        }
        IconButton(
          onClick = { showPasteImportDialog = true },
          modifier = Modifier.testTag("workflows_paste_import_button"),
        ) {
          Icon(Icons.Rounded.FileUpload, contentDescription = "Paste or import workflow JSON")
        }
        Button(
          onClick = { showCreateDialog = true },
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
          modifier = Modifier
            .padding(end = 8.dp)
            .testTag("workflows_create_button"),
        ) {
          Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(4.dp))
          Text(stringResource(R.string.workflows_new_button))
        }
      },
    )

    AnimatedVisibility(visible = !uiState.errorMessage.isNullOrBlank()) {
      Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("workflows_error_banner"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = uiState.errorMessage.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.weight(1f),
          )
          TextButton(onClick = viewModel::dismissMessages) {
            Text("Dismiss")
          }
        }
      }
    }

    AnimatedVisibility(visible = !uiState.feedbackMessage.isNullOrBlank() && uiState.errorMessage.isNullOrBlank()) {
      Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("workflows_feedback_banner"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = uiState.feedbackMessage.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.weight(1f),
          )
          TextButton(onClick = viewModel::dismissMessages) {
            Text("OK")
          }
        }
      }
    }

    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .testTag("workflows_list"),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      item {
        Column(
          modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            text = stringResource(R.string.workflows_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          OutlinedTextField(
            value = uiState.searchQuery,
            onValueChange = viewModel::setSearchQuery,
            label = { Text("Filter workflows") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("workflows_search_input"),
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
              onClick = { viewModel.setShowAllProfiles(false) },
              label = { Text("Active: ${uiState.activeProfileName}") },
              modifier = Modifier.testTag("workflows_filter_active"),
            )
            FilterChip(
              selected = uiState.showAllProfiles,
              onClick = { viewModel.setShowAllProfiles(true) },
              label = { Text(stringResource(R.string.recordings_filter_all)) },
              modifier = Modifier.testTag("workflows_filter_all"),
            )
            AssistChip(
              onClick = { importLauncher.launch(arrayOf("application/json", "text/plain")) },
              label = { Text(stringResource(R.string.workflows_import_json)) },
              leadingIcon = { Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp)) },
              modifier = Modifier.testTag("workflows_import_file_button"),
            )
          }
        }
      }

      if (uiState.workflows.isEmpty()) {
        item {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
              .widthIn(max = 760.dp)
              .fillMaxWidth()
              .testTag("workflows_empty_state"),
          ) {
            Column(
              modifier = Modifier.padding(24.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Icon(
                imageVector = Icons.Rounded.AccountTree,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp),
              )
              Text(
                text = stringResource(R.string.workflows_empty_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
              )
              Text(
                text = stringResource(R.string.workflows_empty_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Button(
                onClick = { showCreateDialog = true },
                modifier = Modifier.testTag("workflows_empty_create_button"),
              ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.workflows_new_button))
              }
            }
          }
        }
      } else {
        items(uiState.workflows, key = { it.id }) { workflow ->
          WorkflowListCard(
            metadata = workflow,
            isExecutionBusy = uiState.executionState.status.isActive(),
            onEdit = {
              viewModel.openWorkflow(workflow.id) {
                onOpenEditor(workflow.id)
              }
            },
            onRun = { viewModel.prepareRunWorkflowById(workflow.id, workflow.revision) },
            onContinueRecording = { onContinueRecordingWorkflow(workflow.id, workflow.name) },
            onRename = { pendingRename = workflow },
            onCopyWorkflow = { pendingCopy = workflow },
            onExport = {
              pendingExportWorkflowId = workflow.id
              val safeFileName = workflow.name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "workflow" }
              exportLauncher.launch("${safeFileName}_rev${workflow.revision}.uabflow.json")
            },
            onDelete = { pendingDelete = workflow },
          )
        }
      }
    }
  }

  if (showCreateDialog) {
    CreateWorkflowDialog(
      suggestedStartUrl = uiState.activePageUrl,
      onCreate = { name, desc, startUrl ->
        showCreateDialog = false
        viewModel.createWorkflow(name, desc, startUrl) { created ->
          onOpenEditor(created.id)
        }
      },
      onDismiss = { showCreateDialog = false },
    )
  }

  pendingRename?.let { target ->
    RenameWorkflowDialog(
      initialName = target.name,
      initialDescription = target.description,
      onConfirm = { name, desc ->
        pendingRename = null
        viewModel.renameWorkflow(target.id, name, desc)
      },
      onDismiss = { pendingRename = null },
    )
  }

  pendingCopy?.let { source ->
    CopyWorkflowDialog(
      sourceId = source.id,
      sourceName = source.name,
      allWorkflows = uiState.workflows,
      onDuplicateAsNew = { newName ->
        pendingCopy = null
        viewModel.duplicateWorkflow(source.id, newName)
      },
      onCopyIntoTarget = { targetWorkflowId ->
        pendingCopy = null
        viewModel.copyWorkflowIntoAnother(source.id, targetWorkflowId)
      },
      onDismiss = { pendingCopy = null },
    )
  }

  pendingDelete?.let { target ->
    AlertDialog(
      onDismissRequest = { pendingDelete = null },
      title = { Text(stringResource(R.string.workflow_delete_title)) },
      text = { Text(stringResource(R.string.workflow_delete_warning, target.name)) },
      confirmButton = {
        Button(
          onClick = {
            pendingDelete = null
            viewModel.deleteWorkflow(target.id)
          },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
          modifier = Modifier.testTag("workflow_confirm_delete_button"),
        ) {
          Text("Delete")
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingDelete = null }) {
          Text("Cancel")
        }
      },
    )
  }

  if (showPasteImportDialog) {
    PasteWorkflowJsonDialog(
      onImport = { raw ->
        showPasteImportDialog = false
        viewModel.importWorkflowJson(raw, openAfterImport = false)
      },
      onDismiss = { showPasteImportDialog = false },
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

@Composable
internal fun WorkflowListCard(
  metadata: WorkflowMetadata,
  isExecutionBusy: Boolean,
  onEdit: () -> Unit,
  onRun: () -> Unit,
  onContinueRecording: () -> Unit,
  onRename: () -> Unit,
  onCopyWorkflow: () -> Unit,
  onExport: () -> Unit,
  onDelete: () -> Unit,
) {
  val dateStr = remember(metadata.updatedAtMillis) {
    SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(metadata.updatedAtMillis))
  }
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier
      .widthIn(max = 760.dp)
      .fillMaxWidth()
      .testTag("workflow_card_${metadata.id}"),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = metadata.name,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          if (metadata.description.isNotBlank()) {
            Text(
              text = metadata.description,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = if (metadata.isValid) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Icon(
              imageVector = if (metadata.isValid) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
              contentDescription = null,
              tint = if (metadata.isValid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
              modifier = Modifier.size(14.dp),
            )
            Text(
              text = "rev ${metadata.revision}",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Medium,
            )
          }
        }
      }

      Text(
        text = "Profile: ${metadata.profileId} • Updated $dateStr",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Button(
          onClick = onEdit,
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
          modifier = Modifier.testTag("workflow_edit_button_${metadata.id}"),
        ) {
          Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(4.dp))
          Text("Edit")
        }
        OutlinedButton(
          onClick = onRun,
          enabled = !isExecutionBusy,
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
          modifier = Modifier.testTag("workflow_run_button_${metadata.id}"),
        ) {
          Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(4.dp))
          Text("Run")
        }
        OutlinedButton(
          onClick = onContinueRecording,
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("workflow_continue_record_button_${metadata.id}"),
        ) {
          Icon(
            imageVector = Icons.Rounded.FiberManualRecord,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(14.dp),
          )
          Spacer(Modifier.width(4.dp))
          Text(stringResource(R.string.action_continue_recording))
        }
        IconButton(
          onClick = onRename,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("workflow_rename_button_${metadata.id}"),
        ) {
          Icon(Icons.Rounded.Edit, contentDescription = "Rename workflow")
        }
        IconButton(
          onClick = onCopyWorkflow,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("workflow_duplicate_button_${metadata.id}"),
        ) {
          Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.action_copy_workflow_cd))
        }
        IconButton(
          onClick = onExport,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("workflow_export_button_${metadata.id}"),
        ) {
          Icon(Icons.Rounded.FileDownload, contentDescription = "Export workflow JSON")
        }
        IconButton(
          onClick = onDelete,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("workflow_delete_button_${metadata.id}"),
        ) {
          Icon(Icons.Rounded.Delete, contentDescription = "Delete workflow", tint = MaterialTheme.colorScheme.error)
        }
      }
    }
  }
}

@Composable
internal fun CreateWorkflowDialog(
  suggestedStartUrl: String = "",
  onCreate: (String, String, String) -> Unit,
  onDismiss: () -> Unit,
) {
  var name by remember { mutableStateOf("") }
  var startUrl by remember(suggestedStartUrl) { mutableStateOf(suggestedStartUrl) }
  var description by remember { mutableStateOf("") }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Create Visual Workflow") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = name,
          onValueChange = { name = it },
          label = { Text("Workflow Name") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("workflow_create_name_input"),
        )
        OutlinedTextField(
          value = startUrl,
          onValueChange = { startUrl = it },
          label = { Text(stringResource(R.string.start_url_field_label)) },
          placeholder = { Text(stringResource(R.string.start_url_field_placeholder)) },
          supportingText = { Text(stringResource(R.string.workflow_start_url_desc)) },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("workflow_create_start_url_input"),
        )
        OutlinedTextField(
          value = description,
          onValueChange = { description = it },
          label = { Text("Description (optional)") },
          maxLines = 3,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("workflow_create_desc_input"),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = { onCreate(name, description, startUrl) },
        enabled = name.trim().isNotEmpty(),
        modifier = Modifier.testTag("workflow_create_confirm_button"),
      ) {
        Text("Create")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}

@Composable
internal fun RenameWorkflowDialog(
  initialName: String,
  initialDescription: String,
  onConfirm: (String, String) -> Unit,
  onDismiss: () -> Unit,
) {
  var name by remember(initialName) { mutableStateOf(initialName) }
  var description by remember(initialDescription) { mutableStateOf(initialDescription) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Rename Workflow") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = name,
          onValueChange = { name = it },
          label = { Text("Name") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("rename_workflow_name_input"),
        )
        OutlinedTextField(
          value = description,
          onValueChange = { description = it },
          label = { Text("Description") },
          maxLines = 3,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = { onConfirm(name, description) },
        enabled = name.trim().isNotEmpty(),
        modifier = Modifier.testTag("rename_workflow_confirm_button"),
      ) {
        Text("Save")
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

@Composable
internal fun CopyWorkflowDialog(
  sourceId: String,
  sourceName: String,
  allWorkflows: List<WorkflowMetadata>,
  onDuplicateAsNew: (String) -> Unit,
  onCopyIntoTarget: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  var copyIntoExisting by remember { mutableStateOf(false) }
  var newCopyName by remember(sourceName) { mutableStateOf("$sourceName (Copy)") }
  val candidateTargets = remember(allWorkflows, sourceId) {
    allWorkflows.filter { it.id != sourceId } + allWorkflows.filter { it.id == sourceId }
  }
  var selectedTargetId by remember(candidateTargets) {
    mutableStateOf(candidateTargets.firstOrNull { it.id != sourceId }?.id ?: candidateTargets.firstOrNull()?.id)
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.action_copy_workflow)) },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = "Source: \"$sourceName\"",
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
              .testTag("copy_workflow_mode_duplicate"),
          )
          FilterChip(
            selected = copyIntoExisting,
            onClick = { copyIntoExisting = true },
            label = { Text(stringResource(R.string.copy_dialog_mode_into_existing)) },
            modifier = Modifier
              .weight(1f)
              .testTag("copy_workflow_mode_merge"),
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
              .testTag("copy_workflow_new_name_input"),
          )
        } else {
          Text(
            text = stringResource(R.string.copy_dialog_pick_target_workflow),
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
                    .testTag("copy_workflow_target_${target.id}"),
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
                        text = if (target.id == sourceId) "${target.name} (append to self)" else target.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                      Text(
                        text = "rev ${target.revision}",
                        style = MaterialTheme.typography.labelSmall,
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
        enabled = if (!copyIntoExisting) newCopyName.trim().isNotEmpty() else !selectedTargetId.isNullOrBlank(),
        modifier = Modifier.testTag("copy_workflow_confirm_button"),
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

@Composable
private fun PasteWorkflowJsonDialog(
  onImport: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  var jsonText by remember { mutableStateOf("") }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Import Workflow JSON") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = "Paste exported UAB_WORKFLOW_V1 JSON below (max 512 KB).",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
          value = jsonText,
          onValueChange = { jsonText = it },
          label = { Text("Workflow JSON") },
          minLines = 5,
          maxLines = 10,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("workflow_paste_json_input"),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = { onImport(jsonText) },
        enabled = jsonText.isNotBlank(),
        modifier = Modifier.testTag("workflow_paste_json_confirm"),
      ) {
        Text("Import")
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}
