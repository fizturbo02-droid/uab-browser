package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.SettingsViewModel
import com.uab.diagnostics.DiagnosticEvent
import com.uab.diagnostics.DiagnosticSeverity
import com.uab.diagnostics.DiagnosticsExportScope
import com.uab.diagnostics.DiagnosticsReportExporter
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsExportHostCard(
  settingsViewModel: SettingsViewModel,
  compact: Boolean = false,
  modifier: Modifier = Modifier,
) {
  val diagnosticEvents by settingsViewModel.diagnosticEvents.collectAsStateWithLifecycle()
  val failedAutomationRuns by settingsViewModel.failedAutomationRuns.collectAsStateWithLifecycle()
  val exportFeedbackMessage by settingsViewModel.exportFeedbackMessage.collectAsStateWithLifecycle()
  val exportErrorMessage by settingsViewModel.exportErrorMessage.collectAsStateWithLifecycle()
  val context = LocalContext.current

  var pendingExportContent by remember { mutableStateOf<String?>(null) }
  var pendingExportFormatLabel by remember { mutableStateOf("JSON") }

  val jsonExportLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("application/json"),
  ) { uri ->
    val content = pendingExportContent
    val label = pendingExportFormatLabel
    pendingExportContent = null
    if (uri != null && content != null) {
      settingsViewModel.writeDiagnosticsExportToUri(context.contentResolver, uri, content, label)
    }
  }

  val textExportLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("text/plain"),
  ) { uri ->
    val content = pendingExportContent
    val label = pendingExportFormatLabel
    pendingExportContent = null
    if (uri != null && content != null) {
      settingsViewModel.writeDiagnosticsExportToUri(context.contentResolver, uri, content, label)
    }
  }

  EventDiagnosticsCardContent(
    events = diagnosticEvents,
    failedAutomationRunCount = failedAutomationRuns.size,
    exportFeedbackMessage = exportFeedbackMessage,
    exportErrorMessage = exportErrorMessage,
    compact = compact,
    onDismissExportStatus = settingsViewModel::dismissExportStatus,
    onExportJson = { scope ->
      pendingExportContent = settingsViewModel.buildDiagnosticsJsonExport(scope)
      pendingExportFormatLabel = "JSON"
      jsonExportLauncher.launch(settingsViewModel.suggestedDiagnosticsFileName(scope, "json"))
    },
    onExportText = { scope ->
      pendingExportContent = settingsViewModel.buildDiagnosticsTextExport(scope)
      pendingExportFormatLabel = "TXT"
      textExportLauncher.launch(settingsViewModel.suggestedDiagnosticsFileName(scope, "txt"))
    },
    onCopyReport = { scope ->
      val report = settingsViewModel.buildDiagnosticsTextExport(scope)
      val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
      cm?.setPrimaryClip(ClipData.newPlainText("UAB Diagnostics Report", report))
      settingsViewModel.notifyDiagnosticsCopied(scope)
    },
    onClear = settingsViewModel::clearDiagnosticEvents,
    modifier = modifier,
  )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EventDiagnosticsCardContent(
  events: List<DiagnosticEvent>,
  failedAutomationRunCount: Int,
  exportFeedbackMessage: String?,
  exportErrorMessage: String?,
  compact: Boolean,
  onDismissExportStatus: () -> Unit,
  onExportJson: (DiagnosticsExportScope) -> Unit,
  onExportText: (DiagnosticsExportScope) -> Unit,
  onCopyReport: (DiagnosticsExportScope) -> Unit,
  onClear: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var selectedSeverity by remember { mutableStateOf<DiagnosticSeverity?>(null) }
  var exportScope by remember { mutableStateOf(DiagnosticsExportScope.FAILED_ONLY) }
  val timeFmt = remember { DateFormat.getTimeInstance(DateFormat.MEDIUM) }
  val errorCount = events.count { it.severity == DiagnosticSeverity.ERROR }
  val warningCount = events.count { it.severity == DiagnosticSeverity.WARNING }
  val infoCount = events.count { it.severity == DiagnosticSeverity.INFO }
  val failedOrBlockedCount = remember(events) {
    events.count(DiagnosticsReportExporter::isFailureOrBlockedEvent)
  }
  val filtered = remember(events, selectedSeverity) {
    if (selectedSeverity == null) events else events.filter { it.severity == selectedSeverity }
  }

  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
    modifier = modifier
      .widthIn(max = 760.dp)
      .fillMaxWidth()
      .testTag("event_diagnostics_card"),
  ) {
    Column(
      modifier = Modifier.padding(if (compact) 12.dp else 16.dp),
      verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = stringResource(R.string.settings_section_event_diagnostics),
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.primary,
          modifier = Modifier.weight(1f),
        )
        TextButton(
          onClick = onClear,
          enabled = events.isNotEmpty(),
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("settings_diagnostics_clear_button"),
        ) {
          Text(stringResource(R.string.settings_diagnostics_clear))
        }
      }

      Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier.padding(if (compact) 8.dp else 10.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            val failedLabelCount = failedOrBlockedCount + failedAutomationRunCount
            FilterChip(
              selected = exportScope == DiagnosticsExportScope.FAILED_ONLY,
              onClick = { exportScope = DiagnosticsExportScope.FAILED_ONLY },
              label = {
                Text("${stringResource(R.string.settings_diagnostics_export_scope_failed)} ($failedLabelCount)")
              },
              modifier = Modifier.testTag("diagnostics_export_scope_failed"),
            )
            FilterChip(
              selected = exportScope == DiagnosticsExportScope.ALL_EVENTS,
              onClick = { exportScope = DiagnosticsExportScope.ALL_EVENTS },
              label = {
                Text("${stringResource(R.string.settings_diagnostics_export_scope_all)} (${events.size})")
              },
              modifier = Modifier.testTag("diagnostics_export_scope_all"),
            )
          }
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Button(
              onClick = { onExportJson(exportScope) },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("diagnostics_export_json_button"),
            ) {
              Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text(stringResource(R.string.settings_diagnostics_export_json))
            }
            OutlinedButton(
              onClick = { onExportText(exportScope) },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("diagnostics_export_txt_button"),
            ) {
              Icon(Icons.Rounded.Description, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text(stringResource(R.string.settings_diagnostics_export_txt))
            }
            OutlinedButton(
              onClick = { onCopyReport(exportScope) },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("diagnostics_copy_report_button"),
            ) {
              Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text(stringResource(R.string.settings_diagnostics_copy_report))
            }
          }
          if (!compact) {
            Text(
              text = stringResource(R.string.settings_diagnostics_privacy_note),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }

      if (!exportFeedbackMessage.isNullOrBlank()) {
        Surface(
          shape = MaterialTheme.shapes.small,
          color = MaterialTheme.colorScheme.secondaryContainer,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("diagnostics_export_feedback_banner"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = exportFeedbackMessage,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSecondaryContainer,
              modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismissExportStatus) {
              Text(stringResource(R.string.action_dismiss))
            }
          }
        }
      }

      if (!exportErrorMessage.isNullOrBlank()) {
        Surface(
          shape = MaterialTheme.shapes.small,
          color = MaterialTheme.colorScheme.errorContainer,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("diagnostics_export_error_banner"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = exportErrorMessage,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismissExportStatus) {
              Text(stringResource(R.string.action_dismiss))
            }
          }
        }
      }

      if (!compact) {
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        FilterChip(
          selected = selectedSeverity == null,
          onClick = { selectedSeverity = null },
          label = { Text("${stringResource(R.string.settings_diagnostics_filter_all)} (${events.size})") },
          modifier = Modifier.testTag("diagnostics_filter_all"),
        )
        FilterChip(
          selected = selectedSeverity == DiagnosticSeverity.ERROR,
          onClick = { selectedSeverity = DiagnosticSeverity.ERROR },
          label = { Text("${stringResource(R.string.settings_diagnostics_filter_errors)} ($errorCount)") },
          modifier = Modifier.testTag("diagnostics_filter_errors"),
        )
        FilterChip(
          selected = selectedSeverity == DiagnosticSeverity.WARNING,
          onClick = { selectedSeverity = DiagnosticSeverity.WARNING },
          label = { Text("${stringResource(R.string.settings_diagnostics_filter_warnings)} ($warningCount)") },
          modifier = Modifier.testTag("diagnostics_filter_warnings"),
        )
        FilterChip(
          selected = selectedSeverity == DiagnosticSeverity.INFO,
          onClick = { selectedSeverity = DiagnosticSeverity.INFO },
          label = { Text("${stringResource(R.string.settings_diagnostics_filter_info)} ($infoCount)") },
          modifier = Modifier.testTag("diagnostics_filter_info"),
        )
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))

      if (filtered.isEmpty()) {
        Text(
          text = stringResource(R.string.settings_diagnostics_empty),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.testTag("settings_diagnostics_empty"),
        )
      } else {
        Column(
          verticalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_diagnostics_list"),
        ) {
          filtered.take(25).forEach { event ->
            val (badgeBg, badgeFg) = when (event.severity) {
              DiagnosticSeverity.ERROR -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
              DiagnosticSeverity.WARNING -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
              DiagnosticSeverity.INFO -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
            }
            Surface(
              shape = MaterialTheme.shapes.small,
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              border = BorderStroke(
                1.dp,
                if (event.severity == DiagnosticSeverity.ERROR) {
                  MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
                } else {
                  MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)
                },
              ),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                  ) {
                    Surface(shape = MaterialTheme.shapes.extraSmall, color = badgeBg) {
                      Text(
                        text = event.severity.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeFg,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                      )
                    }
                    Text(
                      text = event.actionName,
                      style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                      color = MaterialTheme.colorScheme.onSurface,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                  Text(
                    text = timeFmt.format(Date(event.timestampMillis)),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
                if (event.currentUrl.isNotBlank()) {
                  Text(
                    text = event.currentUrl,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
                val detailText = listOfNotNull(
                  event.status.takeIf { it.isNotBlank() },
                  event.errorDetails?.takeIf { it.isNotBlank() },
                ).joinToString(" • ")
                if (detailText.isNotBlank()) {
                  Text(
                    text = detailText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (event.severity == DiagnosticSeverity.ERROR) {
                      MaterialTheme.colorScheme.error
                    } else {
                      MaterialTheme.colorScheme.onSurfaceVariant
                    },
                  )
                }
                val hint = DiagnosticsReportExporter.troubleshootingHintFor(event)
                if (!hint.isNullOrBlank()) {
                  Text(
                    text = hint,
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
  }
}
