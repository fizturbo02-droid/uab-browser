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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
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
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.ExtractionScreenTab
import com.example.viewmodel.ExtractionUiState
import com.example.viewmodel.ExtractionViewModel
import com.uab.core.UrlNormalizer
import com.uab.extraction.ExtractionDefinition
import com.uab.extraction.ExtractionRunResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtractionScreen(
  viewModel: ExtractionViewModel,
  onNavigateBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current

  var pendingExportContent by remember { mutableStateOf<String?>(null) }

  val jsonExportLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("application/json"),
  ) { uri ->
    val content = pendingExportContent
    pendingExportContent = null
    if (uri != null && content != null) {
      viewModel.writeExportToUri(context.contentResolver, uri, content)
    }
  }

  val csvExportLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("text/csv"),
  ) { uri ->
    val content = pendingExportContent
    pendingExportContent = null
    if (uri != null && content != null) {
      viewModel.writeExportToUri(context.contentResolver, uri, content)
    }
  }

  fun launchJsonExport(run: ExtractionRunResult) {
    pendingExportContent = viewModel.buildJsonExport(run)
    jsonExportLauncher.launch(viewModel.suggestedFileName(run, "json"))
  }

  fun launchCsvExport(run: ExtractionRunResult) {
    pendingExportContent = viewModel.buildCsvExport(run)
    csvExportLauncher.launch(viewModel.suggestedFileName(run, "csv"))
  }

  BackHandler {
    when {
      uiState.editingDefinition != null -> viewModel.closeDefinitionEditor()
      uiState.inspectedRun != null -> viewModel.closeRunDetail()
      else -> onNavigateBack()
    }
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
      .testTag("extraction_screen"),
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
            onClick = onNavigateBack,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("extraction_back_button"),
          ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
          }
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.extraction_title),
              style = MaterialTheme.typography.titleLarge,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              text = if (uiState.isOnWebPage) {
                "Active tab (${uiState.activeProfileName}): ${UrlNormalizer.extractHost(uiState.activePageUrl)}"
              } else {
                "Profile: ${uiState.activeProfileName} • Open webpage in Browser to run live"
              },
              style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
              color = MaterialTheme.colorScheme.primary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
          if (uiState.selectedTab == ExtractionScreenTab.DEFINITIONS) {
            Button(
              onClick = viewModel::openNewDefinitionDialog,
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("extraction_new_definition_button"),
            ) {
              Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text(stringResource(R.string.extraction_new_definition))
            }
          }
        }

        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          ExtractionScreenTab.entries.forEach { tab ->
            val countSuffix = when (tab) {
              ExtractionScreenTab.DEFINITIONS -> " (${uiState.definitions.size})"
              ExtractionScreenTab.HISTORY -> " (${uiState.recentRuns.size})"
              ExtractionScreenTab.VARIABLES -> " (${uiState.userVariables.size})"
            }
            FilterChip(
              selected = uiState.selectedTab == tab,
              onClick = { viewModel.setSelectedTab(tab) },
              label = { Text("${tab.label}$countSuffix") },
              modifier = Modifier.testTag("extraction_tab_${tab.name.lowercase()}"),
            )
          }
        }
      }
    }

    AnimatedVisibility(visible = uiState.sessionState.isRunning) {
      Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("extraction_running_banner"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
          Text(
            text = uiState.sessionState.statusMessage ?: "Running extraction…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.weight(1f),
          )
          TextButton(
            onClick = viewModel::cancelExtraction,
            modifier = Modifier.testTag("extraction_cancel_run_button"),
          ) {
            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(stringResource(R.string.extraction_cancel_run))
          }
        }
      }
    }

    AnimatedVisibility(visible = !uiState.errorMessage.isNullOrBlank()) {
      Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("extraction_error_banner"),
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
          TextButton(onClick = viewModel::dismissMessages) { Text("Dismiss") }
        }
      }
    }

    AnimatedVisibility(visible = !uiState.feedbackMessage.isNullOrBlank() && uiState.errorMessage.isNullOrBlank()) {
      Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("extraction_feedback_banner"),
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
          TextButton(onClick = viewModel::dismissMessages) { Text("OK") }
        }
      }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))

    when (uiState.selectedTab) {
      ExtractionScreenTab.DEFINITIONS -> ExtractionDefinitionsTab(
        uiState = uiState,
        onSearchChanged = viewModel::setSearchQuery,
        onToggleShowAllProfiles = viewModel::setShowAllProfiles,
        onRunDefinition = viewModel::runExtraction,
        onEditDefinition = viewModel::openEditDefinitionDialog,
        onDeleteDefinition = viewModel::deleteDefinition,
        onCreateDefinition = viewModel::openNewDefinitionDialog,
      )
      ExtractionScreenTab.HISTORY -> ExtractionRunsTab(
        runs = uiState.recentRuns,
        onInspectRun = viewModel::openRunDetail,
        onExportJson = ::launchJsonExport,
        onExportCsv = ::launchCsvExport,
        onDeleteRun = viewModel::deleteRun,
      )
      ExtractionScreenTab.VARIABLES -> VariableManagerSection(
        uiState = uiState,
        onSaveUserVariable = viewModel::saveUserVariable,
        onDeleteVariable = viewModel::deleteVariable,
      )
    }
  }

  uiState.editingDefinition?.let { editing ->
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = viewModel::closeDefinitionEditor,
      sheetState = sheetState,
      modifier = Modifier.testTag("extraction_editor_modal"),
    ) {
      ExtractionDefinitionEditorSheetContent(
        initial = editing,
        livePreview = uiState.liveFieldPreview,
        isOnWebPage = uiState.isOnWebPage,
        onPreviewField = viewModel::previewField,
        onSave = viewModel::saveDefinition,
        onCancel = viewModel::closeDefinitionEditor,
      )
    }
  }

  uiState.inspectedRun?.let { run ->
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = viewModel::closeRunDetail,
      sheetState = sheetState,
      modifier = Modifier.testTag("extraction_run_detail_modal"),
    ) {
      ExtractionRunDetailSheetContent(
        run = run,
        onExportJson = { launchJsonExport(run) },
        onExportCsv = { launchCsvExport(run) },
        onClose = viewModel::closeRunDetail,
      )
    }
  }
}

@Composable
private fun ExtractionDefinitionsTab(
  uiState: ExtractionUiState,
  onSearchChanged: (String) -> Unit,
  onToggleShowAllProfiles: (Boolean) -> Unit,
  onRunDefinition: (ExtractionDefinition) -> Unit,
  onEditDefinition: (ExtractionDefinition) -> Unit,
  onDeleteDefinition: (String) -> Unit,
  onCreateDefinition: () -> Unit,
) {
  var pendingDelete by remember { mutableStateOf<ExtractionDefinition?>(null) }

  LazyColumn(
    modifier = Modifier
      .fillMaxSize()
      .testTag("extraction_definitions_list"),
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
        OutlinedTextField(
          value = uiState.searchQuery,
          onValueChange = onSearchChanged,
          leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
          trailingIcon = {
            if (uiState.searchQuery.isNotEmpty()) {
              IconButton(onClick = { onSearchChanged("") }) {
                Icon(Icons.Rounded.Close, contentDescription = "Clear search")
              }
            }
          },
          placeholder = { Text("Search schemas, domains, variables, fields…") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("extraction_search_input"),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          FilterChip(
            selected = !uiState.showAllProfiles,
            onClick = { onToggleShowAllProfiles(false) },
            label = { Text("Profile: ${uiState.activeProfileName}") },
          )
          FilterChip(
            selected = uiState.showAllProfiles,
            onClick = { onToggleShowAllProfiles(true) },
            label = { Text(stringResource(R.string.recordings_filter_all)) },
          )
        }

        Surface(
          shape = MaterialTheme.shapes.small,
          color = MaterialTheme.colorScheme.surfaceContainer,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(Icons.Rounded.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Text(
              text = stringResource(R.string.extraction_sensitive_notice),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    }

    if (uiState.definitions.isEmpty()) {
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
          modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth()
            .testTag("extraction_empty_definitions"),
        ) {
          Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            Icon(Icons.Rounded.TableChart, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
            Text(stringResource(R.string.extraction_empty_definitions), style = MaterialTheme.typography.titleMedium)
            Text(
              text = stringResource(R.string.extraction_empty_definitions_desc),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
              onClick = onCreateDefinition,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("extraction_empty_new_button"),
            ) {
              Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text(stringResource(R.string.extraction_new_definition))
            }
          }
        }
      }
    } else {
      items(uiState.definitions, key = { it.id }) { def ->
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)),
          modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth()
            .testTag("extraction_def_card_${def.id}"),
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
                  text = def.name,
                  style = MaterialTheme.typography.titleSmall,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                Text(
                  text = (if (def.isCollection) "Collection (max ${def.collectionConfig?.maxRecords ?: 100})" else "Single Object") +
                    " • ${def.fields.size} field(s)" +
                    (def.targetDomain.takeIf { it.isNotBlank() }?.let { " • $it" } ?: ""),
                  style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              if (def.outputVariableName.isNotBlank()) {
                Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                  Text(
                    text = "{{${def.outputVariableName}}}",
                    style = MaterialTheme.typography.labelSmall.copy(
                      fontFamily = JetBrainsMonoFontFamily,
                      fontWeight = FontWeight.Bold,
                    ),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                  )
                }
              }
            }

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Button(
                onClick = { onRunDefinition(def) },
                enabled = uiState.isOnWebPage && !uiState.sessionState.isRunning,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("run_extraction_${def.id}"),
              ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.extraction_run_now))
              }
              OutlinedButton(
                onClick = { onEditDefinition(def) },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("edit_extraction_${def.id}"),
              ) {
                Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Edit")
              }
              Spacer(modifier = Modifier.weight(1f))
              IconButton(
                onClick = { pendingDelete = def },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("delete_extraction_${def.id}"),
              ) {
                Icon(Icons.Rounded.Delete, contentDescription = "Delete definition", tint = MaterialTheme.colorScheme.error)
              }
            }
          }
        }
      }
    }
  }

  pendingDelete?.let { target ->
    AlertDialog(
      onDismissRequest = { pendingDelete = null },
      title = { Text("Delete Extraction Definition?") },
      text = { Text("Delete \"${target.name}\" and its field definitions permanently?") },
      confirmButton = {
        Button(
          onClick = {
            onDeleteDefinition(target.id)
            pendingDelete = null
          },
        ) { Text("Delete") }
      },
      dismissButton = {
        TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
      },
    )
  }
}

@Composable
private fun ExtractionRunsTab(
  runs: List<ExtractionRunResult>,
  onInspectRun: (String) -> Unit,
  onExportJson: (ExtractionRunResult) -> Unit,
  onExportCsv: (ExtractionRunResult) -> Unit,
  onDeleteRun: (String) -> Unit,
) {
  if (runs.isEmpty()) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(24.dp)
        .testTag("extraction_runs_empty"),
      verticalArrangement = Arrangement.Center,
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Text(stringResource(R.string.extraction_empty_runs), style = MaterialTheme.typography.titleMedium)
      Spacer(modifier = Modifier.height(6.dp))
      Text(
        text = stringResource(R.string.extraction_empty_runs_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    return
  }

  val fmt = remember { SimpleDateFormat("MMM d, HH:mm:ss", Locale.US) }
  LazyColumn(
    modifier = Modifier
      .fillMaxSize()
      .testTag("extraction_runs_list"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    items(runs, key = { it.id }) { run ->
      Card(
        onClick = { onInspectRun(run.id) },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)),
        modifier = Modifier
          .widthIn(max = 760.dp)
          .fillMaxWidth()
          .testTag("extraction_run_card_${run.id}"),
      ) {
        Column(
          modifier = Modifier.padding(12.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = run.definitionName,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              Text(
                text = "${run.recordCount} record(s) • ${UrlNormalizer.extractHost(run.sourcePageUrl)} • ${fmt.format(Date(run.createdAtMillis))}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            ExtractionRunStatusBadge(status = run.status)
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            OutlinedButton(
              onClick = { onExportJson(run) },
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
              modifier = Modifier.minimumInteractiveComponentSize(),
            ) {
              Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(15.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text("JSON", style = MaterialTheme.typography.labelSmall)
            }
            OutlinedButton(
              onClick = { onExportCsv(run) },
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
              modifier = Modifier.minimumInteractiveComponentSize(),
            ) {
              Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(15.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text("CSV", style = MaterialTheme.typography.labelSmall)
            }
            Spacer(modifier = Modifier.weight(1f))
            IconButton(
              onClick = { onDeleteRun(run.id) },
              modifier = Modifier.minimumInteractiveComponentSize(),
            ) {
              Icon(Icons.Rounded.Delete, contentDescription = "Delete run", tint = MaterialTheme.colorScheme.error)
            }
          }
        }
      }
    }
  }
}
