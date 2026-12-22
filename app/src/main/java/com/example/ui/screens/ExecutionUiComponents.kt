package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.uab.automation.ActionExecutionStatus
import com.uab.automation.AutomationActionResult
import com.uab.automation.AutomationDiagnosticEntry
import com.uab.automation.AutomationDiagnosticEventType
import com.uab.automation.AutomationDiagnosticSeverity
import com.uab.automation.AutomationExecutionState
import com.uab.automation.AutomationExecutionStatus
import com.uab.automation.AutomationResult
import com.uab.automation.RecordingExecutionValidationReport
import com.uab.automation.UserConfirmationPrompt
import java.text.DateFormat
import java.util.Date

@Composable
fun ExecutionProgressCard(
  state: AutomationExecutionState,
  onPause: () -> Unit,
  onResume: () -> Unit,
  onCancel: () -> Unit,
  onInspectHistory: ((String) -> Unit)? = null,
  onDismissTerminal: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  if (state.status == AutomationExecutionStatus.IDLE) return

  val isTerminal = state.status.isTerminal()
  val isPaused = state.status == AutomationExecutionStatus.PAUSED
  val isFailed = state.status == AutomationExecutionStatus.FAILED
  val isCompleted = state.status == AutomationExecutionStatus.COMPLETED

  val containerColor = when {
    isFailed -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
    isCompleted -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    state.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION ->
      MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f)
    else -> MaterialTheme.colorScheme.surfaceContainerHigh
  }

  Card(
    colors = CardDefaults.cardColors(containerColor = containerColor),
    border = BorderStroke(
      width = 1.dp,
      color = if (isFailed) MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
      else MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
    ),
    modifier = modifier
      .fillMaxWidth()
      .testTag("execution_progress_card"),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.weight(1f),
        ) {
          Icon(
            imageVector = when {
              isCompleted -> Icons.Rounded.CheckCircle
              isFailed -> Icons.Rounded.ErrorOutline
              state.status == AutomationExecutionStatus.CANCELLED -> Icons.Rounded.Cancel
              state.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION -> Icons.Rounded.WarningAmber
              else -> Icons.Rounded.PlayArrow
            },
            contentDescription = null,
            tint = if (isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
          )
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = state.recordingName.ifBlank { stringResource(R.string.exec_active_title) },
              style = MaterialTheme.typography.titleSmall,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            if (state.currentTargetDescription.isNotBlank() && !isTerminal) {
              Text(
                text = "Target: ${state.currentTargetDescription}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("execution_current_target"),
              )
            }
          }
        }
        Surface(
          shape = RoundedCornerShape(6.dp),
          color = if (isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
          modifier = Modifier.testTag("execution_status_badge"),
        ) {
          Text(
            text = state.status.name.replace('_', ' '),
            style = MaterialTheme.typography.labelSmall,
            color = if (isFailed) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
          )
        }
      }

      if (state.totalActions > 0) {
        LinearProgressIndicator(
          progress = { state.progressFraction },
          modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .testTag("execution_progress_bar"),
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        val displayStep = (state.currentActionIndex + 1).coerceAtMost(state.totalActions.coerceAtLeast(1))
        Text(
          text = "Step $displayStep/${state.totalActions}",
          style = MaterialTheme.typography.labelMedium,
          modifier = Modifier.testTag("execution_step_counter"),
        )
        Text(
          text = "OK: ${state.successfulActionCount}",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.primary,
          modifier = Modifier.testTag("execution_success_count"),
        )
        Text(
          text = "Failed: ${state.failedActionCount}",
          style = MaterialTheme.typography.labelSmall,
          color = if (state.failedActionCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.testTag("execution_failed_count"),
        )
        if (state.skippedActionCount > 0) {
          Text(
            text = "${stringResource(R.string.exec_skipped_label)}: ${state.skippedActionCount}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("execution_skipped_count"),
          )
        }
        if (state.cancelledActionCount > 0) {
          Text(
            text = "Cancelled: ${state.cancelledActionCount}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      val statusMessage = state.statusMessage
      if (!statusMessage.isNullOrBlank()) {
        Text(
          text = statusMessage,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      // Milestone 11 live wait, retry, recovery & checkpoint badges
      if (!state.activeWaitConditionLabel.isNullOrBlank() ||
        state.activeRetryAttempt > 0 ||
        !state.lastRecoveryDecision.isNullOrBlank() ||
        state.completedCheckpointStepCount > 0
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .testTag("execution_m11_telemetry_row"),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          state.activeWaitConditionLabel?.takeIf { it.isNotBlank() }?.let { waitLabel ->
            Surface(
              shape = RoundedCornerShape(6.dp),
              color = MaterialTheme.colorScheme.tertiaryContainer,
              modifier = Modifier.testTag("execution_wait_condition_badge"),
            ) {
              Text(
                text = "Wait: $waitLabel",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
              )
            }
          }
          if (state.activeRetryAttempt > 0) {
            Surface(
              shape = RoundedCornerShape(6.dp),
              color = MaterialTheme.colorScheme.errorContainer,
              modifier = Modifier.testTag("execution_retry_badge"),
            ) {
              Text(
                text = "Retry ${state.activeRetryAttempt}/${state.maxRetryAttempts}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
              )
            }
          }
          if (state.completedCheckpointStepCount > 0) {
            Surface(
              shape = RoundedCornerShape(6.dp),
              color = MaterialTheme.colorScheme.secondaryContainer,
              modifier = Modifier.testTag("execution_checkpoint_badge"),
            ) {
              Text(
                text = "Checkpoint: ${state.completedCheckpointStepCount} step(s)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
              )
            }
          }
        }
        state.lastRecoveryDecision?.takeIf { it.isNotBlank() }?.let { decision ->
          Text(
            text = "Recovery: $decision",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.tertiary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("execution_recovery_decision_text"),
          )
        }
      }

      if (state.isExtractingData || state.lastExtractedRecordCount > 0 || state.executionVariableCount > 0 || !state.lastExtractionSummary.isNullOrBlank() || state.lastExtractionWarnings.isNotEmpty()) {
        Surface(
          shape = MaterialTheme.shapes.small,
          color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("execution_extraction_summary"),
        ) {
          Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Row(
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              if (state.isExtractingData) {
                Surface(
                  shape = RoundedCornerShape(4.dp),
                  color = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.testTag("execution_extracting_badge"),
                ) {
                  Text(
                    text = "EXTRACTING",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                  )
                }
              }
              Text(
                text = "Extracted: ${state.lastExtractedRecordCount}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.testTag("execution_extracted_count"),
              )
              Text(
                text = "Variables: ${state.executionVariableCount}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.testTag("execution_variable_count"),
              )
            }
            state.lastExtractionSummary?.takeIf { it.isNotBlank() }?.let { summary ->
              Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
              )
            }
            state.lastExtractionWarnings.take(3).forEach { warning ->
              Text(
                text = "• $warning",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary,
              )
            }
          }
        }
      }

      if (!state.activeConditionSummary.isNullOrBlank() || !state.lastBranchDecision.isNullOrBlank() || !state.lastConditionError.isNullOrBlank()) {
        Surface(
          shape = MaterialTheme.shapes.small,
          color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("execution_condition_branch_card"),
        ) {
          Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Row(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = stringResource(R.string.exec_branch_title),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
              )
              if (state.lastConditionResult != null) {
                Surface(
                  shape = RoundedCornerShape(4.dp),
                  color = if (state.lastConditionResult == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                  modifier = Modifier.testTag("execution_condition_result_badge"),
                ) {
                  Text(
                    text = if (state.lastConditionResult == true) "TRUE" else "FALSE",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                  )
                }
              }
              if (state.activeNestingDepth > 0) {
                Text(
                  text = "Depth ${state.activeNestingDepth}",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
              }
            }
            state.activeConditionSummary?.takeIf { it.isNotBlank() }?.let { summary ->
              Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
              )
            }
            state.lastBranchDecision?.takeIf { it.isNotBlank() }?.let { decision ->
              Text(
                text = "Branch: $decision",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.testTag("execution_branch_decision_text"),
              )
            }
            state.lastConditionError?.takeIf { it.isNotBlank() }?.let { condErr ->
              Text(
                text = "Condition note: $condErr",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
              )
            }
          }
        }
      }

      // Explicit failure details (never hidden)
      AnimatedVisibility(visible = state.lastFailure != null) {
        state.lastFailure?.let { failure ->
          Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.errorContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("execution_error_details"),
          ) {
            Column(
              modifier = Modifier.padding(10.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Text(
                text = "Failure (${failure.category.name})",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
              )
              Text(
                text = failure.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
              )
            }
          }
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (!isTerminal) {
          if (isPaused) {
            Button(
              onClick = onResume,
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("execution_resume_button"),
            ) {
              Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text(stringResource(R.string.exec_resume))
            }
          } else {
            OutlinedButton(
              onClick = onPause,
              enabled = state.status == AutomationExecutionStatus.RUNNING ||
                state.status == AutomationExecutionStatus.WAITING,
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("execution_pause_button"),
            ) {
              Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text(stringResource(R.string.exec_pause))
            }
          }
          OutlinedButton(
            onClick = onCancel,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("execution_cancel_button"),
          ) {
            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(stringResource(R.string.exec_cancel))
          }
        } else {
          state.executionId?.let { execId ->
            if (onInspectHistory != null) {
              OutlinedButton(
                onClick = { onInspectHistory(execId) },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("execution_inspect_summary_button"),
              ) {
                Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.exec_view_results))
              }
            }
          }
          if (onDismissTerminal != null) {
            TextButton(
              onClick = onDismissTerminal,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("execution_dismiss_summary_button"),
            ) {
              Text(stringResource(R.string.exec_dismiss))
            }
          }
        }
      }
    }
  }
}

@Composable
fun PreRunValidationDialog(
  report: RecordingExecutionValidationReport,
  onStartExecution: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.testTag("pre_run_validation_dialog"),
    icon = {
      Icon(
        imageVector = if (report.isValid) Icons.Rounded.Security else Icons.Rounded.ErrorOutline,
        contentDescription = null,
        tint = if (report.isValid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
      )
    },
    title = {
      Text(
        text = if (report.isValid) {
          stringResource(R.string.exec_confirm_start_title)
        } else {
          stringResource(R.string.exec_validation_failed_title)
        },
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
          text = "Recording: ${report.recordingName.ifBlank { report.recordingId }} (${report.actionCount} steps)",
          style = MaterialTheme.typography.titleSmall,
        )
        Text(
          text = "Executes sequentially inside the active browser tab and profile only. Profile switching is locked while running.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (report.blockingIssues.isNotEmpty()) {
          Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("pre_run_blocking_issues"),
          ) {
            Column(
              modifier = Modifier.padding(10.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Text(
                text = "Blocking Validation Issues (${report.blockingIssues.size})",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
              )
              report.blockingIssues.take(6).forEach { issue ->
                Text(
                  text = "• ${issue.message}",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onErrorContainer,
                )
              }
            }
          }
        }

        if (report.warnings.isNotEmpty()) {
          Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(10.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Text(
                text = "Runtime Safety Notices (${report.warnings.size})",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
              )
              report.warnings.take(4).forEach { warn ->
                Text(
                  text = "• ${warn.message}",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
              }
            }
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = onStartExecution,
        enabled = report.isValid,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("pre_run_start_button"),
      ) {
        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text(stringResource(R.string.exec_start))
      }
    },
    dismissButton = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("pre_run_cancel_button"),
      ) {
        Text(stringResource(R.string.recorder_cancel))
      }
    },
  )
}

@Composable
fun ExecutionConfirmationHost(
  prompt: UserConfirmationPrompt?,
  onApprove: () -> Unit,
  onDecline: () -> Unit,
  onSelectCandidate: (Int, Boolean) -> Unit,
  onRetryTargetScan: () -> Unit = {},
) {
  when (prompt) {
    null -> Unit
    is UserConfirmationPrompt.ConsequentialActionConfirmation -> {
      AlertDialog(
        onDismissRequest = onDecline,
        modifier = Modifier.testTag("consequential_confirmation_dialog"),
        icon = {
          Icon(
            imageVector = Icons.Rounded.WarningAmber,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
          )
        },
        title = { Text(prompt.title) },
        text = {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
              shape = RoundedCornerShape(6.dp),
              color = MaterialTheme.colorScheme.errorContainer,
              modifier = Modifier.testTag("consequential_category_badge"),
            ) {
              Text(
                text = prompt.category.displayName,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
              )
            }
            Text(text = prompt.explanation, style = MaterialTheme.typography.bodyMedium)
            Text(
              text = "Target: ${prompt.targetLabel} (Step #${prompt.sequenceNumber})",
              style = MaterialTheme.typography.labelMedium,
              modifier = Modifier.testTag("consequential_target_label"),
            )
            val destination = prompt.destinationUrl?.takeIf { it.isNotBlank() } ?: prompt.formTargetHost
            if (!destination.isNullOrBlank()) {
              Text(
                text = "Destination: $destination",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
              )
            }
            if (prompt.pageUrl.isNotBlank()) {
              Text(
                text = "Page: ${prompt.pageUrl}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
            if (prompt.riskReasons.isNotEmpty()) {
              Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Column(
                  modifier = Modifier.padding(10.dp),
                  verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                  prompt.riskReasons.forEach { reason ->
                    Text(
                      text = "• $reason",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                  }
                }
              }
            }
            Text(
              text = stringResource(R.string.exec_confirm_single_use_notice),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        },
        confirmButton = {
          Button(
            onClick = onApprove,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("consequential_confirm_button"),
          ) {
            Text(stringResource(R.string.exec_confirm_proceed))
          }
        },
        dismissButton = {
          TextButton(
            onClick = onDecline,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("consequential_decline_button"),
          ) {
            Text(stringResource(R.string.exec_decline_stop))
          }
        },
      )
    }

    is UserConfirmationPrompt.SecurityReviewConfirmation -> {
      AlertDialog(
        onDismissRequest = onDecline,
        modifier = Modifier.testTag("security_review_confirmation_dialog"),
        icon = {
          Icon(
            imageVector = Icons.Rounded.WarningAmber,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.tertiary,
          )
        },
        title = { Text(prompt.title) },
        text = {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
              shape = RoundedCornerShape(6.dp),
              color = MaterialTheme.colorScheme.tertiaryContainer,
              modifier = Modifier.testTag("security_review_category_badge"),
            ) {
              Text(
                text = prompt.assessment.category.displayName,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
              )
            }
            Text(text = prompt.explanation, style = MaterialTheme.typography.bodyMedium)
            Text(
              text = "Target: ${prompt.targetLabel} (Step #${prompt.sequenceNumber})",
              style = MaterialTheme.typography.labelMedium,
            )
            if (prompt.pageUrl.isNotBlank()) {
              Text(
                text = "Page: ${prompt.pageUrl}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
            Text(
              text = stringResource(R.string.exec_confirm_single_use_notice),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        },
        confirmButton = {
          Button(
            onClick = onApprove,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("security_review_confirm_button"),
          ) {
            Text(stringResource(R.string.exec_confirm_proceed))
          }
        },
        dismissButton = {
          TextButton(
            onClick = onDecline,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("security_review_decline_button"),
          ) {
            Text(stringResource(R.string.exec_decline_stop))
          }
        },
      )
    }

    is UserConfirmationPrompt.AmbiguousTargetSelection -> {
      var selectedCandidateIndex by remember(prompt.executionId, prompt.actionId, prompt.sequenceNumber, prompt.candidates) {
        mutableStateOf(prompt.candidates.firstOrNull()?.index)
      }
      var approveSaveUpdate by remember(prompt.executionId, prompt.actionId, prompt.sequenceNumber) {
        mutableStateOf(false)
      }
      val selectedCandidate = prompt.candidates.firstOrNull { it.index == selectedCandidateIndex }
      val canUpdateSelected = prompt.canUpdateSavedStep && selectedCandidate?.updatedTarget != null

      AlertDialog(
        onDismissRequest = onDecline,
        modifier = Modifier.testTag("ambiguous_target_dialog"),
        icon = {
          Icon(
            imageVector = if (prompt.isElementNotFoundRecovery) Icons.Rounded.WarningAmber else Icons.Rounded.Info,
            contentDescription = null,
            tint = if (prompt.isElementNotFoundRecovery) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
          )
        },
        title = { Text(prompt.title) },
        text = {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (prompt.originalTargetLabel.isNotBlank()) {
              Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
              ) {
                Text(
                  text = stringResource(
                    R.string.smart_select_step_target_fmt,
                    prompt.sequenceNumber,
                    prompt.originalTargetLabel,
                  ),
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.onSurface,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
              }
            }
            Text(text = prompt.explanation, style = MaterialTheme.typography.bodySmall)
            LazyColumn(
              modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 240.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              items(prompt.candidates, key = { it.index }) { candidate ->
                val isSelected = candidate.index == selectedCandidateIndex
                Card(
                  onClick = { selectedCandidateIndex = candidate.index },
                  colors = CardDefaults.cardColors(
                    containerColor = if (isSelected) {
                      MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    } else {
                      MaterialTheme.colorScheme.surfaceContainer
                    },
                  ),
                  border = if (isSelected) {
                    BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                  } else {
                    BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                  },
                  modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("ambiguous_candidate_${candidate.index}"),
                ) {
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                  ) {
                    RadioButton(
                      selected = isSelected,
                      onClick = { selectedCandidateIndex = candidate.index },
                      modifier = Modifier.size(20.dp),
                    )
                    Column(
                      modifier = Modifier.weight(1f),
                      verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                      Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                      ) {
                        val preview = candidate.accessibleName.ifBlank { candidate.textPreview }.ifBlank { "<${candidate.tagName}>" }
                        Text(
                          text = preview,
                          style = MaterialTheme.typography.titleSmall,
                          maxLines = 2,
                          overflow = TextOverflow.Ellipsis,
                          modifier = Modifier.weight(1f),
                        )
                        val confidence = candidate.confidencePercent
                        if (confidence != null) {
                          Spacer(modifier = Modifier.width(6.dp))
                          Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (confidence >= 50) {
                              MaterialTheme.colorScheme.primaryContainer
                            } else {
                              MaterialTheme.colorScheme.secondaryContainer
                            },
                          ) {
                            Text(
                              text = stringResource(R.string.smart_select_match_pct_fmt, confidence),
                              style = MaterialTheme.typography.labelSmall,
                              color = if (confidence >= 50) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                              } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                              },
                              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                          }
                        }
                      }
                      Text(
                        text = "<${candidate.tagName}> • ${candidate.elementCategory}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                      val durable = candidate.durableSelector?.takeIf { it.isNotBlank() }
                      if (durable != null) {
                        Text(
                          text = stringResource(R.string.smart_select_durable_selector_fmt, durable),
                          style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                          color = MaterialTheme.colorScheme.primary,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                        )
                      }
                    }
                  }
                }
              }
            }
            if (canUpdateSelected) {
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                border = BorderStroke(
                  1.dp,
                  if (approveSaveUpdate) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                ),
                onClick = { approveSaveUpdate = !approveSaveUpdate },
                modifier = Modifier
                  .fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .testTag("ambiguous_update_saved_toggle"),
              ) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Checkbox(
                    checked = approveSaveUpdate,
                    onCheckedChange = { approveSaveUpdate = it },
                  )
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = stringResource(R.string.smart_select_update_saved_title),
                      style = MaterialTheme.typography.labelMedium,
                    )
                    Text(
                      text = stringResource(R.string.smart_select_update_saved_desc),
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                }
              }
            }
            if (prompt.isElementNotFoundRecovery) {
              OutlinedButton(
                onClick = onRetryTargetScan,
                modifier = Modifier
                  .fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .testTag("ambiguous_retry_scan_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Refresh,
                  contentDescription = null,
                  modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.smart_select_wait_rescan))
              }
            }
          }
        },
        confirmButton = {
          Button(
            onClick = {
              val idx = selectedCandidateIndex ?: return@Button
              onSelectCandidate(idx, canUpdateSelected && approveSaveUpdate)
            },
            enabled = selectedCandidateIndex != null,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("ambiguous_confirm_button"),
          ) {
            Text(
              if (canUpdateSelected && approveSaveUpdate) {
                stringResource(R.string.smart_select_approve_and_update)
              } else {
                stringResource(R.string.smart_select_use_once)
              }
            )
          }
        },
        dismissButton = {
          TextButton(
            onClick = onDecline,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("ambiguous_cancel_button"),
          ) {
            Text(stringResource(R.string.exec_cancel))
          }
        },
      )
    }
  }
}

@Composable
fun ExecutionHistoryDetailSheetContent(
  execution: AutomationResult,
  actionResults: List<AutomationActionResult>,
  diagnostics: List<AutomationDiagnosticEntry>,
  onClose: () -> Unit,
) {
  val dateFmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
  LazyColumn(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(max = 560.dp)
      .testTag("execution_history_detail_list"),
    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(text = execution.recordingName, style = MaterialTheme.typography.titleMedium)
          Text(
            text = "${execution.finalStatus} • Started ${dateFmt.format(Date(execution.startedAtMillis))}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        TextButton(onClick = onClose) {
          Text(stringResource(R.string.exec_close))
        }
      }
      Spacer(modifier = Modifier.height(6.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Total: ${execution.totalActionCount}", style = MaterialTheme.typography.labelMedium)
        Text("OK: ${execution.successfulActionCount}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        if (execution.skippedActionCount > 0) {
          Text(
            text = "${stringResource(R.string.exec_skipped_label)}: ${execution.skippedActionCount}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("history_detail_skipped_count"),
          )
        }
        Text("Failed: ${execution.failedActionCount}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
        Text("Cancelled: ${execution.cancelledActionCount}", style = MaterialTheme.typography.labelMedium)
      }
      val failureSummary = execution.failureSummary
      if (!failureSummary.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(6.dp))
        Surface(
          shape = MaterialTheme.shapes.small,
          color = MaterialTheme.colorScheme.errorContainer,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = failureSummary,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(10.dp),
          )
        }
      }
      Spacer(modifier = Modifier.height(6.dp))
      HorizontalDivider()
    }

    item {
      Text(
        text = "Action Results (${actionResults.size})",
        style = MaterialTheme.typography.titleSmall,
      )
    }

    items(actionResults, key = { it.id }) { res ->
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("history_action_result_${res.sequenceNumber}"),
      ) {
        Column(
          modifier = Modifier.padding(10.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "#${res.sequenceNumber} ${res.actionType} — ${res.actionDescription}",
              style = MaterialTheme.typography.labelLarge,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
            )
            ActionStatusPill(status = res.status)
          }
          Text(
            text = "Duration: ${res.durationMillis}ms • Retries: ${res.retryCount}" +
              (res.reidentificationOutcome?.let { " • Match: $it" } ?: ""),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          if (!res.resolvedSelector.isNullOrBlank()) {
            Text(
              text = "Selector: ${res.resolvedSelector}",
              style = MaterialTheme.typography.bodySmall,
              fontFamily = FontFamily.Monospace,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }
          val errorCategory = res.errorCategory
          if (errorCategory != null) {
            Text(
              text = "Error Category: ${errorCategory.name}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.error,
            )
          }
          if (res.diagnosticMessage.isNotBlank()) {
            Text(
              text = res.diagnosticMessage,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    }

    item {
      HorizontalDivider()
      Spacer(modifier = Modifier.height(4.dp))
      Text(
        text = "${stringResource(R.string.m11_timeline_title)} (${diagnostics.size})",
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.testTag("execution_timeline_header"),
      )
    }

    item {
      var selectedFilter by remember { mutableStateOf("ALL") }
      val filtered = remember(diagnostics, selectedFilter) {
        when (selectedFilter) {
          "WAITS" -> diagnostics.filter {
            it.eventType in setOf(
              AutomationDiagnosticEventType.WAITING_STARTED,
              AutomationDiagnosticEventType.WAITING_COMPLETED,
              AutomationDiagnosticEventType.WAIT_CONDITION_STARTED,
              AutomationDiagnosticEventType.WAIT_CONDITION_SATISFIED,
              AutomationDiagnosticEventType.WAIT_CONDITION_TIMED_OUT,
            )
          }
          "RECOVERY" -> diagnostics.filter {
            it.eventType in setOf(
              AutomationDiagnosticEventType.RETRY_STARTED,
              AutomationDiagnosticEventType.RECOVERY_DECISION_APPLIED,
              AutomationDiagnosticEventType.CHECKPOINT_RECORDED,
              AutomationDiagnosticEventType.CHECKPOINT_RESTORED,
              AutomationDiagnosticEventType.EXECUTION_PAUSED,
              AutomationDiagnosticEventType.EXECUTION_RESUMED,
            )
          }
          "FAILURES" -> diagnostics.filter {
            it.severity == AutomationDiagnosticSeverity.ERROR ||
              it.eventType in setOf(
                AutomationDiagnosticEventType.ACTION_FAILED,
                AutomationDiagnosticEventType.INTERACTION_VERIFICATION_FAILED,
                AutomationDiagnosticEventType.CONDITION_EVALUATION_FAILED,
                AutomationDiagnosticEventType.SCRIPT_EXECUTION_FAILED,
                AutomationDiagnosticEventType.VISUAL_OCR_FAILED,
                AutomationDiagnosticEventType.WAIT_CONDITION_TIMED_OUT,
              )
          }
          else -> diagnostics
        }
      }

      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          listOf(
            "ALL" to "All (${diagnostics.size})",
            "WAITS" to "Waits",
            "RECOVERY" to "Retries & Recovery",
            "FAILURES" to "Failures",
          ).forEach { (key, label) ->
            FilterChip(
              selected = selectedFilter == key,
              onClick = { selectedFilter = key },
              label = { Text(label) },
              modifier = Modifier.testTag("timeline_filter_${key.lowercase()}"),
            )
          }
        }

        if (filtered.isEmpty()) {
          Text(
            text = "No timeline events match this filter.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        } else {
          filtered.forEach { diag ->
            val offsetMs = (diag.timestampMillis - execution.startedAtMillis).coerceAtLeast(0L)
            val categoryTag = when (diag.eventType) {
              AutomationDiagnosticEventType.WAIT_CONDITION_STARTED,
              AutomationDiagnosticEventType.WAIT_CONDITION_SATISFIED,
              AutomationDiagnosticEventType.WAIT_CONDITION_TIMED_OUT,
              AutomationDiagnosticEventType.WAITING_STARTED,
              AutomationDiagnosticEventType.WAITING_COMPLETED,
              -> "WAIT"
              AutomationDiagnosticEventType.RETRY_STARTED -> "RETRY"
              AutomationDiagnosticEventType.RECOVERY_DECISION_APPLIED -> "RECOVERY"
              AutomationDiagnosticEventType.CHECKPOINT_RECORDED,
              AutomationDiagnosticEventType.CHECKPOINT_RESTORED,
              -> "CHECKPOINT"
              AutomationDiagnosticEventType.ACTION_FAILED,
              AutomationDiagnosticEventType.INTERACTION_VERIFICATION_FAILED,
              AutomationDiagnosticEventType.CONDITION_EVALUATION_FAILED,
              AutomationDiagnosticEventType.SCRIPT_EXECUTION_FAILED,
              AutomationDiagnosticEventType.VISUAL_OCR_FAILED,
              -> "FAILURE"
              else -> "STEP"
            }
            Surface(
              shape = MaterialTheme.shapes.extraSmall,
              color = when (diag.severity) {
                AutomationDiagnosticSeverity.ERROR -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                AutomationDiagnosticSeverity.WARNING -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f)
                AutomationDiagnosticSeverity.INFO -> MaterialTheme.colorScheme.surfaceContainer
              },
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier.padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                  ) {
                    Surface(
                      shape = RoundedCornerShape(4.dp),
                      color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                      Text(
                        text = categoryTag,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                      )
                    }
                    Text(
                      text = "${diag.eventType.name}" + (diag.sequenceNumber?.let { " (#$it)" } ?: ""),
                      style = MaterialTheme.typography.labelSmall,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                  Text(
                    text = "+${offsetMs}ms",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
                Text(
                  text = diag.message,
                  style = MaterialTheme.typography.bodySmall,
                )
              }
            }
          }
        }
      }
    }

    item {
      Spacer(modifier = Modifier.height(16.dp))
    }
  }
}

@Composable
fun ActionStatusPill(status: ActionExecutionStatus) {
  val (bg, fg) = when (status) {
    ActionExecutionStatus.SUCCEEDED -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    ActionExecutionStatus.FAILED -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    ActionExecutionStatus.RUNNING, ActionExecutionStatus.WAITING -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    ActionExecutionStatus.CANCELLED, ActionExecutionStatus.SKIPPED, ActionExecutionStatus.PENDING ->
      MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
  }
  Surface(shape = RoundedCornerShape(6.dp), color = bg) {
    Text(
      text = status.name,
      style = MaterialTheme.typography.labelSmall,
      color = fg,
      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
    )
  }
}
