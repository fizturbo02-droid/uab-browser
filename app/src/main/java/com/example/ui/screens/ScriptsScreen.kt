package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import com.example.viewmodel.ScriptViewModel
import com.uab.scripting.ScriptOutputMapping
import com.uab.scripting.ScriptOutputScope
import com.uab.scripting.ScriptRuntimeOutcome

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScriptsScreen(
  viewModel: ScriptViewModel,
  onNavigateBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current

  var showPasteImportDialog by remember { mutableStateOf(false) }
  var pasteJsonInput by remember { mutableStateOf("") }
  var showHistoryDialog by remember { mutableStateOf(false) }
  var showAddInputDialog by remember { mutableStateOf(false) }
  var showAddOutputDialog by remember { mutableStateOf(false) }

  val exportLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("application/json"),
  ) { uri ->
    val scriptId = uiState.selectedScriptId
    if (uri != null && scriptId != null) {
      viewModel.exportScriptToUri(context.contentResolver, uri, scriptId)
    }
  }

  val importLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument(),
  ) { uri ->
    if (uri != null) {
      viewModel.importScriptFromUri(context.contentResolver, uri)
    }
  }

  BackHandler { onNavigateBack() }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
      .testTag("scripts_screen"),
  ) {
    TopAppBar(
      title = {
        Column {
          Text(
            text = stringResource(R.string.scripts_screen_title),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = "Profile: ${uiState.activeProfileName} • Sandboxed UAB Script v1",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      },
      navigationIcon = {
        IconButton(
          onClick = onNavigateBack,
          modifier = Modifier.testTag("scripts_back_button"),
        ) {
          Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
        }
      },
      actions = {
        IconButton(
          onClick = viewModel::startNewDraft,
          modifier = Modifier.testTag("scripts_new_draft_button"),
        ) {
          Icon(Icons.Rounded.Add, contentDescription = "New script draft")
        }
        IconButton(
          onClick = { showPasteImportDialog = true },
          modifier = Modifier.testTag("scripts_import_button"),
        ) {
          Icon(Icons.Rounded.FileUpload, contentDescription = "Import script JSON")
        }
        if (uiState.revisionHistory.isNotEmpty()) {
          IconButton(
            onClick = { showHistoryDialog = true },
            modifier = Modifier.testTag("scripts_history_button"),
          ) {
            Icon(Icons.Rounded.History, contentDescription = "Script revision history")
          }
        }
      },
    )

    AnimatedVisibility(visible = !uiState.errorMessage.isNullOrBlank()) {
      Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("scripts_error_banner"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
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
          .testTag("scripts_feedback_banner"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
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

    Box(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f),
      contentAlignment = Alignment.TopCenter,
    ) {
      LazyColumn(
        modifier = Modifier
          .fillMaxWidth()
          .widthIn(max = 820.dp),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        // Saved Profile Scripts Library
        item {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = "Saved Profile Scripts (${uiState.scripts.size})",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  AssistChip(
                    onClick = { importLauncher.launch(arrayOf("application/json", "text/plain")) },
                    label = { Text("Import File") },
                    leadingIcon = { Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(15.dp)) },
                    modifier = Modifier.testTag("scripts_import_file_chip"),
                  )
                  TextButton(onClick = viewModel::startNewDraft) {
                    Text("+ New Draft")
                  }
                }
              }

              if (uiState.scripts.isEmpty()) {
                Text(
                  text = "No saved scripts yet. Author, test, and save a UAB Script below to attach it to visual workflows.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                  uiState.scripts.forEach { script ->
                    val isSelected = script.id == uiState.selectedScriptId
                    Surface(
                      shape = RoundedCornerShape(8.dp),
                      color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                      modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.selectScript(script.id) }
                        .testTag("saved_script_row_${script.id}"),
                    ) {
                      Row(
                        modifier = Modifier
                          .fillMaxWidth()
                          .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                      ) {
                        Column(modifier = Modifier.weight(1f)) {
                          Text(
                            text = script.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                          )
                          Text(
                            text = "rev ${script.revision} • fp ${script.sourceFingerprint.take(8)} • ${script.inputParameters.size} in / ${script.outputMappings.size} out",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                          )
                        }
                        IconButton(
                          onClick = { viewModel.deleteScript(script.id) },
                          modifier = Modifier.testTag("delete_script_${script.id}"),
                        ) {
                          Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "Delete script",
                            tint = MaterialTheme.colorScheme.error,
                          )
                        }
                      }
                    }
                  }
                }
              }
            }
          }
        }

        // Script Metadata Card
        item {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Code,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                  )
                  Text(
                    text = if (uiState.draft.id == null) {
                      "Unsaved Script Draft"
                    } else {
                      "Editing Script • rev ${uiState.draft.revision}"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                  )
                }

                AssistChip(
                  onClick = viewModel::validateCurrentDraft,
                  label = {
                    Text(
                      if (uiState.isValidSyntax) {
                        "Valid • ${uiState.validationResult.astNodeCount} AST nodes"
                      } else {
                        "${uiState.validationResult.errors.size} Error(s)"
                      }
                    )
                  },
                  leadingIcon = {
                    Icon(
                      imageVector = if (uiState.isValidSyntax) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                      contentDescription = null,
                      tint = if (uiState.isValidSyntax) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                      modifier = Modifier.size(16.dp),
                    )
                  },
                  modifier = Modifier.testTag("script_validation_badge"),
                )
              }

              OutlinedTextField(
                value = uiState.draft.name,
                onValueChange = viewModel::updateDraftName,
                label = { Text("Script Name") },
                singleLine = true,
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("script_name_input"),
              )

              OutlinedTextField(
                value = uiState.draft.description,
                onValueChange = viewModel::updateDraftDescription,
                label = { Text("Description") },
                singleLine = true,
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("script_description_input"),
              )
            }
          }
        }

        // Inputs & Output Mappings Card
        item {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = "Approved Input Variables (${uiState.draft.inputParameters.size})",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.SemiBold,
                )
                TextButton(
                  onClick = { showAddInputDialog = true },
                  modifier = Modifier.testTag("script_add_input_button"),
                ) {
                  Text("+ Add Input")
                }
              }

              if (uiState.draft.inputParameters.isEmpty()) {
                Text(
                  text = "No approved input variables declared.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              } else {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  uiState.draft.inputParameters.forEach { param ->
                    AssistChip(
                      onClick = { viewModel.removeInputParameter(param) },
                      label = { Text("$param (×)") },
                    )
                  }
                }
              }

              HorizontalDivider()

              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = "Output Variable Mappings (${uiState.draft.outputMappings.size})",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.SemiBold,
                )
                TextButton(
                  onClick = { showAddOutputDialog = true },
                  modifier = Modifier.testTag("script_add_output_button"),
                ) {
                  Text("+ Add Output")
                }
              }

              uiState.draft.outputMappings.forEach { mapping ->
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = "setOutput(\"${mapping.scriptOutputKey}\") -> {{${mapping.targetVariableName}}}",
                      style = MaterialTheme.typography.bodySmall,
                      fontFamily = JetBrainsMonoFontFamily,
                      fontWeight = FontWeight.Medium,
                    )
                    Text(
                      text = "Scope: ${mapping.targetScope.name}",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                  IconButton(
                    onClick = {
                      viewModel.removeOutputMapping(mapping.scriptOutputKey, mapping.targetVariableName)
                    },
                  ) {
                    Icon(Icons.Rounded.Delete, contentDescription = "Remove output mapping")
                  }
                }
              }
            }
          }
        }

        // Source Code Editor Card
        item {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Text(
                text = "UAB Script Source (Max 32 KB • Pure Sandboxed AST)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
              )
              Text(
                text = "Limits: 8k tokens • 4k AST nodes • depth 32 • 500/loop & 1,000 total iters • 20k instructions • 250 ms timeout. No DOM/WebView/network/filesystem/eval/regex.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )

              OutlinedTextField(
                value = uiState.draft.sourceCode,
                onValueChange = viewModel::updateDraftSourceCode,
                label = { Text("Source Code") },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                minLines = 9,
                maxLines = 20,
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("script_source_editor"),
              )

              if (uiState.validationResult.errors.isNotEmpty()) {
                Column(
                  modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(8.dp))
                    .padding(10.dp)
                    .testTag("script_validation_errors_panel"),
                  verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                  Text(
                    text = "Syntax & Security Validation Errors (${uiState.validationResult.errors.size})",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                  )
                  uiState.validationResult.errors.forEach { err ->
                    Text(
                      text = "• Line ${err.line}, Col ${err.column} [${err.code}]: ${err.message}",
                      style = MaterialTheme.typography.bodySmall,
                      fontFamily = JetBrainsMonoFontFamily,
                      color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                  }
                }
              }

              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Button(
                  onClick = viewModel::saveCurrentScript,
                  enabled = uiState.isValidSyntax,
                  modifier = Modifier
                    .weight(1f)
                    .testTag("script_save_button"),
                ) {
                  Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(Modifier.width(6.dp))
                  Text("Save Script")
                }
                OutlinedButton(
                  onClick = viewModel::exportSelectedScriptPreview,
                  enabled = uiState.selectedScriptId != null,
                  modifier = Modifier.testTag("script_export_json_button"),
                ) {
                  Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(Modifier.width(4.dp))
                  Text("Export")
                }
              }
            }
          }
        }

        // Isolated Sandbox Test Runner Card
        item {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = "Isolated Sandbox Test Runner",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.SemiBold,
                )
                Button(
                  onClick = viewModel::runIsolatedTest,
                  modifier = Modifier.testTag("script_run_test_button"),
                ) {
                  Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(Modifier.width(4.dp))
                  Text("Run Test")
                }
              }

              OutlinedTextField(
                value = uiState.testInputJson,
                onValueChange = viewModel::updateTestInputJson,
                label = { Text("Sample Input Snapshot (JSON Object)") },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                minLines = 3,
                maxLines = 6,
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("script_test_input_json"),
              )

              uiState.lastTestReport?.let { report ->
                val outcome = report.runtimeOutcome
                val isSuccess = report.validationResult.isValid && outcome is ScriptRuntimeOutcome.Succeeded
                Surface(
                  color = if (isSuccess) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                  shape = RoundedCornerShape(8.dp),
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("script_test_result_panel"),
                ) {
                  Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                  ) {
                    when (outcome) {
                      is ScriptRuntimeOutcome.Succeeded -> {
                        Text(
                          text = "Test Passed • ${outcome.durationMillis} ms • ${outcome.instructionCount} instructions • ${outcome.totalLoopIterations} loop iters",
                          style = MaterialTheme.typography.labelMedium,
                          fontWeight = FontWeight.Bold,
                        )
                        Text(
                          text = "Return Value: ${outcome.returnValue.toDisplayScalar()} (${outcome.returnValue.typeName})",
                          style = MaterialTheme.typography.bodySmall,
                          fontFamily = JetBrainsMonoFontFamily,
                        )
                        if (outcome.outputs.isNotEmpty()) {
                          Text(
                            text = "Structured Outputs:",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                          )
                          outcome.outputs.forEach { (k, v) ->
                            Text(
                              text = "  $k = ${v.toDisplayScalar()} (${v.typeName})",
                              style = MaterialTheme.typography.bodySmall,
                              fontFamily = JetBrainsMonoFontFamily,
                            )
                          }
                        }
                      }
                      is ScriptRuntimeOutcome.Failed -> {
                        Text(
                          text = "Runtime Error • ${outcome.issue.category.name}",
                          style = MaterialTheme.typography.labelMedium,
                          fontWeight = FontWeight.Bold,
                        )
                        Text(
                          text = "Line ${outcome.issue.line}, Col ${outcome.issue.column} [${outcome.issue.code}]: ${outcome.issue.message}",
                          style = MaterialTheme.typography.bodySmall,
                          fontFamily = JetBrainsMonoFontFamily,
                        )
                      }
                      null -> {
                        Text(
                          text = "Static validation failed before execution.",
                          style = MaterialTheme.typography.labelMedium,
                          fontWeight = FontWeight.Bold,
                        )
                      }
                    }
                  }
                }
              }
            }
          }
        }

        item { Spacer(Modifier.height(16.dp)) }
      }
    }
  }

  // Export JSON Preview Dialog
  uiState.exportedJsonPreview?.let { json ->
    AlertDialog(
      onDismissRequest = viewModel::dismissExportPreview,
      title = { Text("Exported Script JSON (UAB_SCRIPT_V1)") },
      text = {
        OutlinedTextField(
          value = json,
          onValueChange = {},
          readOnly = true,
          textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
          maxLines = 12,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("script_export_preview_field"),
        )
      },
      confirmButton = {
        Button(
          onClick = {
            val safeName = uiState.draft.name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "script" }
            exportLauncher.launch("${safeName}_rev${uiState.draft.revision}.uabscript.json")
          },
        ) {
          Text("Save File")
        }
      },
      dismissButton = {
        TextButton(onClick = viewModel::dismissExportPreview) { Text("Close") }
      },
    )
  }

  // Import Paste Dialog
  if (showPasteImportDialog) {
    AlertDialog(
      onDismissRequest = { showPasteImportDialog = false },
      title = { Text("Import UAB Script JSON") },
      text = {
        OutlinedTextField(
          value = pasteJsonInput,
          onValueChange = { pasteJsonInput = it },
          label = { Text("Paste UAB_SCRIPT_V1 JSON (max 128 KB)") },
          textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
          minLines = 6,
          maxLines = 12,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("script_import_paste_input"),
        )
      },
      confirmButton = {
        Button(
          onClick = {
            viewModel.importScriptJson(pasteJsonInput)
            showPasteImportDialog = false
            pasteJsonInput = ""
          },
          enabled = pasteJsonInput.isNotBlank(),
          modifier = Modifier.testTag("script_import_confirm_button"),
        ) {
          Text("Import")
        }
      },
      dismissButton = {
        TextButton(onClick = { showPasteImportDialog = false }) { Text("Cancel") }
      },
    )
  }

  // Revision History Dialog
  if (showHistoryDialog) {
    AlertDialog(
      onDismissRequest = { showHistoryDialog = false },
      title = { Text("Script Revision History") },
      text = {
        LazyColumn(
          verticalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.height(240.dp),
        ) {
          items(uiState.revisionHistory) { rev ->
            Surface(
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(modifier = Modifier.padding(10.dp)) {
                Text(
                  text = "Rev ${rev.revisionNumber} • fp ${rev.sourceFingerprint.take(8)}",
                  style = MaterialTheme.typography.bodySmall,
                  fontWeight = FontWeight.SemiBold,
                )
                Text(
                  text = rev.snapshotSummary,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }
      },
      confirmButton = {
        TextButton(onClick = { showHistoryDialog = false }) { Text("Close") }
      },
    )
  }

  // Add Input Parameter Dialog
  if (showAddInputDialog) {
    var inputName by remember { mutableStateOf("") }
    AlertDialog(
      onDismissRequest = { showAddInputDialog = false },
      title = { Text("Add Input Parameter") },
      text = {
        OutlinedTextField(
          value = inputName,
          onValueChange = { inputName = it },
          label = { Text("Variable identifier (e.g., prices)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
      },
      confirmButton = {
        Button(
          onClick = {
            viewModel.addInputParameter(inputName)
            showAddInputDialog = false
          },
          enabled = inputName.isNotBlank(),
        ) {
          Text("Add")
        }
      },
      dismissButton = {
        TextButton(onClick = { showAddInputDialog = false }) { Text("Cancel") }
      },
    )
  }

  // Add Output Mapping Dialog
  if (showAddOutputDialog) {
    var outKey by remember { mutableStateOf("") }
    var targetVar by remember { mutableStateOf("") }
    var targetScope by remember { mutableStateOf(ScriptOutputScope.EXECUTION) }
    AlertDialog(
      onDismissRequest = { showAddOutputDialog = false },
      title = { Text("Add Output Variable Mapping") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedTextField(
            value = outKey,
            onValueChange = { outKey = it },
            label = { Text("Script output key (setOutput key)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
          )
          OutlinedTextField(
            value = targetVar,
            onValueChange = { targetVar = it },
            label = { Text("Target workflow variable name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
          )
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ScriptOutputScope.entries.forEach { scope ->
              FilterChip(
                selected = targetScope == scope,
                onClick = { targetScope = scope },
                label = { Text(scope.name) },
              )
            }
          }
        }
      },
      confirmButton = {
        Button(
          onClick = {
            viewModel.addOutputMapping(
              ScriptOutputMapping(
                scriptOutputKey = outKey,
                targetVariableName = targetVar,
                targetScope = targetScope,
              )
            )
            showAddOutputDialog = false
          },
          enabled = outKey.isNotBlank() && targetVar.isNotBlank(),
        ) {
          Text("Add")
        }
      },
      dismissButton = {
        TextButton(onClick = { showAddOutputDialog = false }) { Text("Cancel") }
      },
    )
  }
}
