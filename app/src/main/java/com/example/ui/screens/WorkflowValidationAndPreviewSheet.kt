package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.uab.automation.WorkflowExecutionPreparationReport
import com.uab.recorder.RecordedActionType
import com.uab.workflow.CompiledWorkflowPlan
import com.uab.workflow.WorkflowCompilationError
import com.uab.workflow.WorkflowDiagnosticEntry
import com.uab.workflow.WorkflowRevisionSummary
import com.uab.workflow.WorkflowValidationResult
import com.uab.workflow.WorkflowValidationSeverity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun WorkflowValidationAndPreviewSheetContent(
  validationResult: WorkflowValidationResult,
  compiledPlan: CompiledWorkflowPlan?,
  compilationErrors: List<WorkflowCompilationError>,
  revisions: List<WorkflowRevisionSummary>,
  diagnostics: List<WorkflowDiagnosticEntry>,
  initialTabIndex: Int = 0,
  onFocusNode: (String) -> Unit,
  onClose: () -> Unit,
) {
  var selectedTab by remember(initialTabIndex) { mutableIntStateOf(initialTabIndex) }

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(max = 580.dp)
      .padding(horizontal = 16.dp, vertical = 10.dp)
      .testTag("workflow_validation_preview_sheet"),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = "Validation & Compiled Plan",
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
      )
      IconButton(onClick = onClose, modifier = Modifier.testTag("workflow_preview_close_button")) {
        Icon(Icons.Rounded.Close, contentDescription = "Close validation & preview sheet")
      }
    }

    TabRow(selectedTabIndex = selectedTab) {
      Tab(
        selected = selectedTab == 0,
        onClick = { selectedTab = 0 },
        text = { Text("Validation (${validationResult.issues.size})") },
        modifier = Modifier.testTag("workflow_tab_validation"),
      )
      Tab(
        selected = selectedTab == 1,
        onClick = { selectedTab = 1 },
        text = { Text("Compiled (${compiledPlan?.compiledActions?.size ?: 0})") },
        modifier = Modifier.testTag("workflow_tab_compiled"),
      )
      Tab(
        selected = selectedTab == 2,
        onClick = { selectedTab = 2 },
        text = { Text("History (${revisions.size})") },
        modifier = Modifier.testTag("workflow_tab_revisions"),
      )
    }

    LazyColumn(
      modifier = Modifier
        .fillMaxWidth()
        .heightIn(max = 430.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      when (selectedTab) {
        0 -> {
          if (validationResult.issues.isEmpty() && compilationErrors.isEmpty()) {
            item {
              Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("workflow_validation_clean_card"),
              ) {
                Row(
                  modifier = Modifier.padding(14.dp),
                  horizontalArrangement = Arrangement.spacedBy(10.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = Color(0xFF1E8E5A))
                  Column {
                    Text("Workflow Graph Valid", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                      "Deterministic DAG structure, references, conditions, and security checks passed.",
                      style = MaterialTheme.typography.bodySmall,
                    )
                  }
                }
              }
            }
          } else {
            items(validationResult.issues) { issue ->
              val isErr = issue.severity == WorkflowValidationSeverity.ERROR
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (isErr) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, if (isErr) MaterialTheme.colorScheme.error else Color(0xFFD9822B)),
                modifier = Modifier
                  .fillMaxWidth()
                  .clickable(enabled = issue.nodeId != null) {
                    issue.nodeId?.let { nodeId ->
                      onFocusNode(nodeId)
                      onClose()
                    }
                  }
                  .testTag("workflow_issue_${issue.code}"),
              ) {
                Row(
                  modifier = Modifier.padding(12.dp),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(
                    imageVector = if (isErr) Icons.Rounded.ErrorOutline else Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = if (isErr) MaterialTheme.colorScheme.error else Color(0xFFD9822B),
                  )
                  Column(modifier = Modifier.weight(1f)) {
                    Text(issue.code, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    Text(issue.message, style = MaterialTheme.typography.bodySmall)
                    if (issue.nodeId != null) {
                      Text("Tap to focus node", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                  }
                }
              }
            }
            items(compilationErrors) { err ->
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth(),
              ) {
                Column(modifier = Modifier.padding(12.dp)) {
                  Text(err.code, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                  Text(err.message, style = MaterialTheme.typography.bodySmall)
                }
              }
            }
          }
        }

        1 -> {
          if (compiledPlan == null) {
            item {
              Text(
                "Fix all validation errors to inspect the deterministic compiled sequential action plan.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
              )
            }
          } else {
            item {
              Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                  Text(
                    "Read-only Deterministic Execution Plan • ${compiledPlan.compiledActions.size} steps",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                  )
                  Text(
                    "SHA-256: ${compiledPlan.compilationFingerprint.take(18)}...",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                  )
                }
              }
            }
            var indent = 0
            items(compiledPlan.compiledActions, key = { it.id }) { act ->
              if (act.actionType == RecordedActionType.ELSE || act.actionType == RecordedActionType.END_IF) {
                indent = (indent - 1).coerceAtLeast(0)
              }
              val stepIndent = indent
              if (act.actionType == RecordedActionType.IF || act.actionType == RecordedActionType.ELSE) {
                indent++
              }
              Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(start = (stepIndent * 14).dp)
                  .testTag("compiled_step_${act.sequenceNumber}"),
              ) {
                Row(
                  modifier = Modifier.padding(10.dp),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    "#${act.sequenceNumber}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                  )
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      act.actionType.displayName,
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                      act.description,
                      style = MaterialTheme.typography.bodySmall,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                }
              }
            }
          }
        }

        2 -> {
          if (revisions.isEmpty() && diagnostics.isEmpty()) {
            item {
              Text("No revisions or diagnostic events recorded yet.", style = MaterialTheme.typography.bodySmall)
            }
          } else {
            items(revisions, key = { it.id }) { rev ->
              val ts = SimpleDateFormat("MMM d HH:mm:ss", Locale.getDefault()).format(Date(rev.createdAtMillis))
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                  Text("rev ${rev.revisionNumber} — ${rev.snapshotSummary}", style = MaterialTheme.typography.bodySmall)
                  Text(ts, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
              }
              HorizontalDivider()
            }
            items(diagnostics.take(20), key = { it.id }) { evt ->
              Text(
                "[${evt.eventType.name}] ${evt.message}",
                style = MaterialTheme.typography.labelSmall,
                color = if (evt.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
fun WorkflowPreRunDialog(
  preparation: WorkflowExecutionPreparationReport,
  activeTabId: String?,
  onConfirmStart: () -> Unit,
  onDismiss: () -> Unit,
) {
  val plan = preparation.plan
  val execReport = preparation.executionValidationReport
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(
        if (preparation.isReadyToRun) "Run Compiled Workflow?" else "Workflow Pre-Run Blocked",
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          "Workflow: ${preparation.workflow.name} (rev ${preparation.workflow.revision})",
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.SemiBold,
        )
        Text(
          "Profile: ${preparation.workflow.profileId} • Tab: ${activeTabId ?: "None"}",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (plan != null) {
          Text(
            "Compiled Steps: ${plan.compiledActions.size} • Fingerprint: ${plan.compilationFingerprint.take(12)}...",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFontFamily,
          )
        }
        if (preparation.startActionIndex > 0) {
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.testTag("workflow_prerun_from_step_banner"),
          ) {
            Column(
              modifier = Modifier.padding(10.dp),
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Text(
                text = stringResource(R.string.workflow_prerun_from_step_title, preparation.startActionIndex + 1),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
              )
              Text(
                text = stringResource(
                  R.string.workflow_prerun_from_step_desc,
                  preparation.startNodeName ?: "Step #${preparation.startActionIndex + 1}",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
              )
            }
          }
        }
        if (execReport != null && execReport.consequentialStepNumbers.isNotEmpty()) {
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
          ) {
            Text(
              "Consequential steps detected (#${execReport.consequentialStepNumbers.joinToString(", #")}). Explicit one-time confirmation will be required before executing each consequential step.",
              style = MaterialTheme.typography.bodySmall,
              modifier = Modifier.padding(8.dp),
            )
          }
        }
        if (!preparation.isReadyToRun) {
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.errorContainer,
          ) {
            Text(
              text = preparation.blockingMessage ?: "Workflow failed validation.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.padding(8.dp),
            )
          }
        }
      }
    },
    confirmButton = {
      if (preparation.isReadyToRun) {
        Button(
          onClick = onConfirmStart,
          modifier = Modifier.testTag("workflow_prerun_confirm_button"),
        ) {
          Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(4.dp))
          Text(
            if (preparation.startActionIndex > 0) {
              stringResource(R.string.workflow_prerun_start_from_step_button, preparation.startActionIndex + 1)
            } else {
              "Start Execution"
            }
          )
        }
      }
    },
    dismissButton = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.testTag("workflow_prerun_cancel_button"),
      ) {
        Text("Close")
      }
    },
  )
}
