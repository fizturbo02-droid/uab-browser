package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AdsClick
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesomeMotion
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.SlideDirection
import com.uab.inspector.ElementCategory
import com.uab.recorder.ActiveRecordingSnapshot
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordingSessionStatus
import com.uab.recorder.VisualSelectionState
import java.util.Locale

@Composable
fun BrowserRecorderControlStrip(
  isOnWebPage: Boolean,
  recordingSnapshot: ActiveRecordingSnapshot,
  visualSelection: VisualSelectionState,
  onToggleVisualSelection: () -> Unit,
  onStartRecording: () -> Unit,
  onPauseRecording: () -> Unit,
  onResumeRecording: () -> Unit,
  onStopRecording: () -> Unit,
  onCancelRecording: () -> Unit,
  onOpenSavedDraft: (String) -> Unit,
  onOpenExtraction: () -> Unit = {},
  copiedElementLabel: String? = null,
  onOpenWorkspace: (() -> Unit)? = null,
  onClearPendingAppendTarget: () -> Unit = {},
  onOpenAppendedWorkflow: ((String) -> Unit)? = null,
  onToggleFullScreen: (() -> Unit)? = null,
) {
  val status = recordingSnapshot.status
  val appendTargetLabel = recordingSnapshot.appendTargetName?.trim()?.takeIf { it.isNotBlank() }
  val pendingTargetLabel = recordingSnapshot.pendingAppendTargetName?.trim()?.takeIf { it.isNotBlank() }
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    modifier = Modifier
      .fillMaxWidth()
      .testTag("browser_recorder_strip"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = 10.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      FilterChip(
        selected = visualSelection.isActive,
        onClick = onToggleVisualSelection,
        enabled = isOnWebPage && !status.isActiveCapture(),
        label = {
          Text(
            text = stringResource(
              if (visualSelection.isActive) R.string.recorder_selecting_active else R.string.recorder_select_element
            ),
            style = MaterialTheme.typography.labelMedium,
          )
        },
        leadingIcon = {
          Icon(
            imageVector = Icons.Rounded.AdsClick,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
          )
        },
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("browser_select_element_button"),
      )

      when (status) {
        RecordingSessionStatus.IDLE,
        RecordingSessionStatus.COMPLETED,
        RecordingSessionStatus.CANCELLED,
        RecordingSessionStatus.ERROR -> {
          AssistChip(
            onClick = onStartRecording,
            enabled = true,
            label = {
              Text(
                text = if (recordingSnapshot.hasPendingAppendTarget) {
                  stringResource(R.string.action_continue_recording)
                } else {
                  stringResource(R.string.recorder_start)
                },
                style = MaterialTheme.typography.labelMedium,
              )
            },
            leadingIcon = {
              Icon(
                imageVector = Icons.Rounded.FiberManualRecord,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(14.dp),
              )
            },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_record_start_button"),
          )

          if (recordingSnapshot.hasPendingAppendTarget && pendingTargetLabel != null) {
            AssistChip(
              onClick = onClearPendingAppendTarget,
              label = {
                Text(
                  text = stringResource(R.string.recorder_continue_armed_prefix, pendingTargetLabel.take(18)),
                  style = MaterialTheme.typography.labelSmall,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              },
              trailingIcon = {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = "Cancel continue recording",
                  modifier = Modifier.size(14.dp),
                )
              },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("browser_pending_append_chip"),
            )
          }
        }

        RecordingSessionStatus.INITIALIZING,
        RecordingSessionStatus.RECORDING -> {
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier.testTag("browser_recording_status_indicator"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Box(
                modifier = Modifier
                  .size(8.dp)
                  .background(MaterialTheme.colorScheme.error, CircleShape)
              )
              Text(
                text = if (recordingSnapshot.isAppending && appendTargetLabel != null) {
                  "REC +${recordingSnapshot.actionCount} → ${appendTargetLabel.take(14)}"
                } else {
                  "REC • ${recordingSnapshot.actionCount}"
                },
                style = MaterialTheme.typography.labelMedium.copy(
                  fontFamily = JetBrainsMonoFontFamily,
                  fontWeight = FontWeight.Bold,
                ),
                color = MaterialTheme.colorScheme.onErrorContainer,
              )
            }
          }

          AssistChip(
            onClick = onPauseRecording,
            label = { Text(stringResource(R.string.recorder_pause), style = MaterialTheme.typography.labelMedium) },
            leadingIcon = { Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_record_pause_button"),
          )

          AssistChip(
            onClick = onStopRecording,
            label = { Text(stringResource(R.string.recorder_stop), style = MaterialTheme.typography.labelMedium) },
            leadingIcon = { Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_record_stop_button"),
          )

          TextButton(
            onClick = onCancelRecording,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_record_cancel_button"),
          ) {
            Text(stringResource(R.string.recorder_cancel))
          }
        }

        RecordingSessionStatus.PAUSED -> {
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.tertiaryContainer,
            modifier = Modifier.testTag("browser_recording_status_indicator"),
          ) {
            Text(
              text = if (recordingSnapshot.isAppending && appendTargetLabel != null) {
                "PAUSED +${recordingSnapshot.actionCount} → ${appendTargetLabel.take(14)}"
              } else {
                "PAUSED • ${recordingSnapshot.actionCount}"
              },
              style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
              ),
              color = MaterialTheme.colorScheme.onTertiaryContainer,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
          }

          AssistChip(
            onClick = onResumeRecording,
            label = { Text(stringResource(R.string.recorder_resume), style = MaterialTheme.typography.labelMedium) },
            leadingIcon = { Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_record_resume_button"),
          )

          AssistChip(
            onClick = onStopRecording,
            label = { Text(stringResource(R.string.recorder_stop), style = MaterialTheme.typography.labelMedium) },
            leadingIcon = { Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_record_stop_button"),
          )

          TextButton(
            onClick = onCancelRecording,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_record_cancel_button"),
          ) {
            Text(stringResource(R.string.recorder_cancel))
          }
        }

        RecordingSessionStatus.STOPPING -> {
          CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
          Text(
            text = "Saving…",
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.testTag("browser_recording_status_indicator"),
          )
        }
      }

      val lastDraftId = recordingSnapshot.lastCompletedRecordingId
      if (!status.isActiveCapture() && !lastDraftId.isNullOrBlank()) {
        AssistChip(
          onClick = { onOpenSavedDraft(lastDraftId) },
          label = { Text(stringResource(R.string.recorder_edit_draft), style = MaterialTheme.typography.labelMedium) },
          leadingIcon = { Icon(Icons.Rounded.EditNote, contentDescription = null, modifier = Modifier.size(16.dp)) },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("browser_open_saved_recording_button"),
        )
      }

      val lastWorkflowId = recordingSnapshot.lastAppendedWorkflowId
      if (!status.isActiveCapture() && !lastWorkflowId.isNullOrBlank() && onOpenAppendedWorkflow != null) {
        AssistChip(
          onClick = { onOpenAppendedWorkflow(lastWorkflowId) },
          label = { Text(stringResource(R.string.recorder_open_appended_workflow), style = MaterialTheme.typography.labelMedium) },
          leadingIcon = { Icon(Icons.Rounded.EditNote, contentDescription = null, modifier = Modifier.size(16.dp)) },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("browser_open_appended_workflow_button"),
        )
      }

      if (!status.isActiveCapture() && !copiedElementLabel.isNullOrBlank() && onOpenWorkspace != null) {
        AssistChip(
          onClick = onOpenWorkspace,
          label = {
            Text(
              text = "Copied: ${copiedElementLabel.take(18)}",
              style = MaterialTheme.typography.labelMedium,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          },
          leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp)) },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("browser_copied_element_chip"),
        )
      }

      if (onToggleFullScreen != null) {
        AssistChip(
          onClick = onToggleFullScreen,
          label = { Text(stringResource(R.string.browser_fullscreen_enter), style = MaterialTheme.typography.labelMedium) },
          leadingIcon = { Icon(Icons.Rounded.Fullscreen, contentDescription = null, modifier = Modifier.size(16.dp)) },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("browser_record_fullscreen_button"),
        )
      }

      if (!status.isActiveCapture()) {
        AssistChip(
          onClick = onOpenExtraction,
          label = { Text(stringResource(R.string.recorder_extract_chip), style = MaterialTheme.typography.labelMedium) },
          leadingIcon = { Icon(Icons.Rounded.TableChart, contentDescription = null, modifier = Modifier.size(16.dp)) },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("browser_open_extraction_button"),
        )
      }
    }
  }
}

@Composable
fun FullScreenRecordingOverlay(
  isOnWebPage: Boolean,
  recordingSnapshot: ActiveRecordingSnapshot,
  visualSelection: VisualSelectionState,
  onToggleVisualSelection: () -> Unit,
  onStartRecording: () -> Unit,
  onPauseRecording: () -> Unit,
  onResumeRecording: () -> Unit,
  onStopRecording: () -> Unit,
  onCancelRecording: () -> Unit,
  onClearPendingAppendTarget: () -> Unit,
  onOpenSavedDraft: (String) -> Unit,
  onOpenAppendedWorkflow: ((String) -> Unit)? = null,
  onExitFullScreen: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val status = recordingSnapshot.status
  val appendTargetLabel = recordingSnapshot.appendTargetName?.trim()?.takeIf { it.isNotBlank() }
  val pendingTargetLabel = recordingSnapshot.pendingAppendTargetName?.trim()?.takeIf { it.isNotBlank() }
  var isMinimized by remember { mutableStateOf(false) }

  BoxWithConstraints(
    modifier = modifier
      .fillMaxSize()
      .padding(12.dp)
      .testTag("browser_fullscreen_recording_overlay"),
  ) {
    val density = LocalDensity.current
    val maxWidthPx = with(density) { maxWidth.toPx() }
    val maxHeightPx = with(density) { maxHeight.toPx() }
    var hudSize by remember { mutableStateOf(IntSize.Zero) }
    var initializedPosition by remember { mutableStateOf(false) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }

    val clampedX = offsetX.coerceIn(0f, (maxWidthPx - hudSize.width).coerceAtLeast(0f))
    val clampedY = offsetY.coerceIn(0f, (maxHeightPx - hudSize.height).coerceAtLeast(0f))

    val dragModifier = Modifier
      .onSizeChanged { measured ->
        hudSize = measured
        if (!initializedPosition && measured.width > 0 && measured.height > 0) {
          offsetX = ((maxWidthPx - measured.width) / 2f).coerceAtLeast(0f)
          offsetY = (maxHeightPx - measured.height - with(density) { 12.dp.toPx() }).coerceAtLeast(0f)
          initializedPosition = true
        }
      }
      .offset { IntOffset(clampedX.roundToInt(), clampedY.roundToInt()) }
      .pointerInput(maxWidthPx, maxHeightPx, hudSize) {
        detectDragGestures { change, dragAmount ->
          change.consume()
          val maxX = (maxWidthPx - hudSize.width).coerceAtLeast(0f)
          val maxY = (maxHeightPx - hudSize.height).coerceAtLeast(0f)
          offsetX = (offsetX + dragAmount.x).coerceIn(0f, maxX)
          offsetY = (offsetY + dragAmount.y).coerceIn(0f, maxY)
        }
      }

    if (isMinimized) {
      Surface(
        onClick = { isMinimized = false },
        shape = RoundedCornerShape(24.dp),
        color = when (status) {
          RecordingSessionStatus.RECORDING,
          RecordingSessionStatus.INITIALIZING -> MaterialTheme.colorScheme.errorContainer
          RecordingSessionStatus.PAUSED -> MaterialTheme.colorScheme.tertiaryContainer
          else -> MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.95f)
        },
        border = BorderStroke(
          1.dp,
          when (status) {
            RecordingSessionStatus.RECORDING,
            RecordingSessionStatus.INITIALIZING -> MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
            else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
          },
        ),
        shadowElevation = 6.dp,
        modifier = dragModifier
          .minimumInteractiveComponentSize()
          .testTag("fullscreen_hud_minimized_badge"),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          when (status) {
            RecordingSessionStatus.RECORDING,
            RecordingSessionStatus.INITIALIZING -> {
              Box(
                modifier = Modifier
                  .size(10.dp)
                  .background(MaterialTheme.colorScheme.error, CircleShape)
              )
              Text(
                text = if (recordingSnapshot.isAppending) "+${recordingSnapshot.actionCount}" else "REC ${recordingSnapshot.actionCount}",
                style = MaterialTheme.typography.labelMedium.copy(
                  fontFamily = JetBrainsMonoFontFamily,
                  fontWeight = FontWeight.Bold,
                ),
                color = MaterialTheme.colorScheme.onErrorContainer,
              )
            }
            RecordingSessionStatus.PAUSED -> {
              Icon(
                imageVector = Icons.Rounded.Pause,
                contentDescription = stringResource(R.string.browser_fullscreen_expand_cd),
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.size(16.dp),
              )
              Text(
                text = "${recordingSnapshot.actionCount}",
                style = MaterialTheme.typography.labelMedium.copy(
                  fontFamily = JetBrainsMonoFontFamily,
                  fontWeight = FontWeight.Bold,
                ),
                color = MaterialTheme.colorScheme.onTertiaryContainer,
              )
            }
            else -> {
              Icon(
                imageVector = Icons.Rounded.FiberManualRecord,
                contentDescription = stringResource(R.string.browser_fullscreen_expand_cd),
                tint = if (isOnWebPage) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
              )
              Text(
                text = stringResource(R.string.recorder_start),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
              )
            }
          }
        }
      }
    } else {
      Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
        shadowElevation = 8.dp,
        modifier = dragModifier.testTag("fullscreen_hud_expanded_pill"),
      ) {
        Row(
          modifier = Modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.DragIndicator,
            contentDescription = stringResource(R.string.browser_fullscreen_drag_cd),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
              .padding(start = 4.dp)
              .size(18.dp),
          )

          when (status) {
            RecordingSessionStatus.IDLE,
            RecordingSessionStatus.COMPLETED,
            RecordingSessionStatus.CANCELLED,
            RecordingSessionStatus.ERROR -> {
              AssistChip(
                onClick = onStartRecording,
                enabled = true,
                label = {
                  Text(
                    text = if (recordingSnapshot.hasPendingAppendTarget) {
                      stringResource(R.string.action_continue_recording)
                    } else {
                      stringResource(R.string.recorder_start)
                    },
                    style = MaterialTheme.typography.labelMedium,
                  )
                },
                leadingIcon = {
                  Icon(
                    imageVector = Icons.Rounded.FiberManualRecord,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(14.dp),
                  )
                },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("fullscreen_record_start_button"),
              )

              if (recordingSnapshot.hasPendingAppendTarget && pendingTargetLabel != null) {
                AssistChip(
                  onClick = onClearPendingAppendTarget,
                  label = {
                    Text(
                      text = pendingTargetLabel.take(14),
                      style = MaterialTheme.typography.labelSmall,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  },
                  trailingIcon = {
                    Icon(
                      imageVector = Icons.Rounded.Close,
                      contentDescription = "Cancel continue recording",
                      modifier = Modifier.size(14.dp),
                    )
                  },
                  modifier = Modifier.minimumInteractiveComponentSize(),
                )
              }

              IconButton(
                onClick = onToggleVisualSelection,
                enabled = isOnWebPage,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("fullscreen_select_element_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.AdsClick,
                  contentDescription = stringResource(R.string.recorder_select_element),
                  tint = if (visualSelection.isActive) {
                    MaterialTheme.colorScheme.primary
                  } else {
                    MaterialTheme.colorScheme.onSurface
                  },
                )
              }

              val lastDraftId = recordingSnapshot.lastCompletedRecordingId
              val lastWorkflowId = recordingSnapshot.lastAppendedWorkflowId
              if (!lastWorkflowId.isNullOrBlank() && onOpenAppendedWorkflow != null) {
                AssistChip(
                  onClick = { onOpenAppendedWorkflow(lastWorkflowId) },
                  label = {
                    Text(
                      stringResource(R.string.recorder_open_appended_workflow),
                      style = MaterialTheme.typography.labelSmall,
                    )
                  },
                  leadingIcon = { Icon(Icons.Rounded.EditNote, contentDescription = null, modifier = Modifier.size(16.dp)) },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("fullscreen_open_workflow_button"),
                )
              } else if (!lastDraftId.isNullOrBlank()) {
                AssistChip(
                  onClick = { onOpenSavedDraft(lastDraftId) },
                  label = {
                    Text(
                      stringResource(R.string.recorder_edit_draft),
                      style = MaterialTheme.typography.labelSmall,
                    )
                  },
                  leadingIcon = { Icon(Icons.Rounded.EditNote, contentDescription = null, modifier = Modifier.size(16.dp)) },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("fullscreen_open_draft_button"),
                )
              }
            }

            RecordingSessionStatus.INITIALIZING,
            RecordingSessionStatus.RECORDING -> {
              Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.testTag("fullscreen_recording_status_indicator"),
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  Box(
                    modifier = Modifier
                      .size(8.dp)
                      .background(MaterialTheme.colorScheme.error, CircleShape)
                  )
                  Text(
                    text = if (recordingSnapshot.isAppending && appendTargetLabel != null) {
                      "REC +${recordingSnapshot.actionCount} → ${appendTargetLabel.take(12)}"
                    } else {
                      "REC • ${recordingSnapshot.actionCount}"
                    },
                    style = MaterialTheme.typography.labelMedium.copy(
                      fontFamily = JetBrainsMonoFontFamily,
                      fontWeight = FontWeight.Bold,
                    ),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                  )
                }
              }

              IconButton(
                onClick = onPauseRecording,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("fullscreen_record_pause_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Pause,
                  contentDescription = stringResource(R.string.recorder_pause),
                )
              }

              IconButton(
                onClick = onStopRecording,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("fullscreen_record_stop_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Stop,
                  contentDescription = stringResource(R.string.recorder_stop),
                  tint = MaterialTheme.colorScheme.primary,
                )
              }

              IconButton(
                onClick = onCancelRecording,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("fullscreen_record_cancel_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = stringResource(R.string.recorder_cancel),
                  tint = MaterialTheme.colorScheme.error,
                )
              }
            }

            RecordingSessionStatus.PAUSED -> {
              Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer,
                modifier = Modifier.testTag("fullscreen_recording_status_indicator"),
              ) {
                Text(
                  text = if (recordingSnapshot.isAppending && appendTargetLabel != null) {
                    "PAUSED +${recordingSnapshot.actionCount}"
                  } else {
                    "PAUSED • ${recordingSnapshot.actionCount}"
                  },
                  style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                  ),
                  color = MaterialTheme.colorScheme.onTertiaryContainer,
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
              }

              IconButton(
                onClick = onResumeRecording,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("fullscreen_record_resume_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.PlayArrow,
                  contentDescription = stringResource(R.string.recorder_resume),
                )
              }

              IconButton(
                onClick = onStopRecording,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("fullscreen_record_stop_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Stop,
                  contentDescription = stringResource(R.string.recorder_stop),
                  tint = MaterialTheme.colorScheme.primary,
                )
              }

              IconButton(
                onClick = onCancelRecording,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("fullscreen_record_cancel_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = stringResource(R.string.recorder_cancel),
                  tint = MaterialTheme.colorScheme.error,
                )
              }
            }

            RecordingSessionStatus.STOPPING -> {
              Row(
                modifier = Modifier.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                  text = "Saving…",
                  style = MaterialTheme.typography.labelMedium,
                )
              }
            }
          }

          IconButton(
            onClick = { isMinimized = true },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("fullscreen_hud_minimize_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.UnfoldLess,
              contentDescription = stringResource(R.string.browser_fullscreen_minimize_cd),
            )
          }

          IconButton(
            onClick = onExitFullScreen,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("fullscreen_hud_exit_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.FullscreenExit,
              contentDescription = stringResource(R.string.browser_fullscreen_exit_cd),
            )
          }
        }
      }
    }
  }
}

@Composable
fun VisualSelectionModeBanner(
  isResolving: Boolean,
  onExitSelection: () -> Unit,
  pickingForWorkspace: Boolean = false,
) {
  Surface(
    color = MaterialTheme.colorScheme.primaryContainer,
    modifier = Modifier
      .fillMaxWidth()
      .testTag("browser_selection_mode_banner"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.AdsClick,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(18.dp),
      )
      Text(
        text = stringResource(
          if (pickingForWorkspace) R.string.workspace_pick_mode_banner else R.string.recorder_selection_banner
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.weight(1f),
      )
      if (isResolving) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
      }
      TextButton(
        onClick = onExitSelection,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("browser_exit_selection_button"),
      ) {
        Text(stringResource(R.string.recorder_selection_exit))
      }
    }
  }
}

/**
 * Transparent touch-intercepting overlay placed exclusively above the WebView viewport when
 * visual selection mode is active. Intercepts taps in Compose BEFORE they reach the WebView so
 * webpage links, buttons, and forms are NEVER activated while selecting elements.
 */
@Composable
fun VisualSelectionTouchOverlay(
  onPointTapped: (normalizedX: Float, normalizedY: Float) -> Unit,
  modifier: Modifier = Modifier,
) {
  var overlaySize by remember { mutableStateOf(IntSize.Zero) }
  Box(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.05f))
      .onSizeChanged { overlaySize = it }
      .pointerInput(Unit) {
        detectTapGestures { offset ->
          val w = overlaySize.width.coerceAtLeast(1).toFloat()
          val h = overlaySize.height.coerceAtLeast(1).toFloat()
          val normX = (offset.x / w).coerceIn(0f, 1f)
          val normY = (offset.y / h).coerceIn(0f, 1f)
          onPointTapped(normX, normY)
        }
      }
      .testTag("visual_selection_touch_overlay"),
  )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VisualSelectionInfoSheetContent(
  selectionState: VisualSelectionState,
  hasOpenDraft: Boolean,
  openDraftName: String? = null,
  pickingForWorkspace: Boolean = false,
  onSelectParent: () -> Unit,
  onSelectChild: (Int) -> Unit,
  onToggleHighlight: () -> Unit,
  onCopyElement: ((returnToWorkspace: Boolean) -> Unit)? = null,
  onAddActionStep: (
    (
      actionType: RecordedActionType,
      inputText: String,
      slideDirection: SlideDirection,
      scrollDistancePx: Float,
      waitTimeoutMillis: Long,
      selectOptionLabel: String,
      checkboxChecked: Boolean,
      keyName: String,
      keyRepeatCount: Int,
      openWorkspaceAfter: Boolean,
    ) -> Unit
  )? = null,
  onConfirmSelection: () -> Unit,
  onConfirmAndAddWait: () -> Unit,
  onExtractField: (() -> Unit)? = null,
  onCancel: () -> Unit,
) {
  val element = selectionState.selectedElement ?: return
  val context = LocalContext.current

  val defaultAction = remember(element.nodeId, element.category) {
    when (element.category) {
      ElementCategory.TEXT_INPUT,
      ElementCategory.EMAIL_INPUT,
      ElementCategory.NUMBER_INPUT,
      ElementCategory.SEARCH_INPUT,
      ElementCategory.TEXTAREA -> RecordedActionType.INPUT
      ElementCategory.SELECT_DROPDOWN -> RecordedActionType.SELECT_OPTION
      ElementCategory.CHECKBOX -> RecordedActionType.CHECKBOX_CHANGE
      ElementCategory.FORM -> RecordedActionType.FORM_SUBMIT
      else -> RecordedActionType.CLICK
    }
  }
  var selectedAction by remember(element.nodeId) { mutableStateOf(defaultAction) }
  var inputText by remember(element.nodeId) { mutableStateOf("") }
  var slideDirection by remember(element.nodeId) { mutableStateOf(SlideDirection.TO_ELEMENT) }
  var scrollDistancePx by remember(element.nodeId) { mutableFloatStateOf(520f) }
  var waitTimeoutMillis by remember(element.nodeId) { mutableLongStateOf(5_000L) }
  var selectOptionLabel by remember(element.nodeId) { mutableStateOf("") }
  var checkboxChecked by remember(element.nodeId) { mutableStateOf(true) }
  var keyName by remember(element.nodeId) { mutableStateOf("Enter") }
  var keyRepeatCount by remember(element.nodeId) { mutableStateOf(1) }
  var copiedFlash by remember(element.nodeId) { mutableStateOf(false) }

  val primarySelectorValue = element.selectors.firstOrNull()?.value ?: element.cssSelector

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp)
      .padding(bottom = 24.dp)
      .testTag("visual_selection_info_sheet"),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = element.preferredDisplayName(),
          style = MaterialTheme.typography.titleLarge,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = "<${element.tagName}> • ${element.category.displayName} • frame: ${element.frameId}",
          style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
          color = MaterialTheme.colorScheme.primary,
        )
      }
      IconButton(
        onClick = onCancel,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("selection_close_button"),
      ) {
        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.recorder_selection_cancel))
      }
    }

    // One-tap Copy Element & Highlight row
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
      modifier = Modifier.fillMaxWidth(),
    ) {
      if (onCopyElement != null) {
        FilledTonalButton(
          onClick = {
            if (primarySelectorValue.isNotBlank()) {
              val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
              cm?.setPrimaryClip(ClipData.newPlainText("UAB Element Selector", primarySelectorValue))
            }
            copiedFlash = true
            onCopyElement(false)
          },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("selection_copy_element_button"),
        ) {
          Icon(
            imageVector = if (copiedFlash) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = stringResource(
              if (copiedFlash) R.string.workspace_element_copied else R.string.workspace_copy_element
            ),
            maxLines = 1,
          )
        }

        if (pickingForWorkspace) {
          Button(
            onClick = {
              if (primarySelectorValue.isNotBlank()) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("UAB Element Selector", primarySelectorValue))
              }
              onCopyElement(true)
            },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("selection_copy_and_return_button"),
          ) {
            Icon(Icons.Rounded.AutoAwesomeMotion, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.workspace_copy_and_return), maxLines = 1)
          }
        }
      }

      OutlinedButton(
        onClick = onToggleHighlight,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("selection_highlight_toggle"),
      ) {
        Icon(
          imageVector = if (selectionState.isHighlighted) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
          contentDescription = null,
          modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
          stringResource(
            if (selectionState.isHighlighted) R.string.recorder_selection_clear_highlight
            else R.string.recorder_selection_highlight
          ),
          maxLines = 1,
        )
      }

      if (onExtractField != null && !element.isSensitiveField) {
        OutlinedButton(
          onClick = onExtractField,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("selection_extract_field_button"),
        ) {
          Icon(Icons.Rounded.TableChart, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text(stringResource(R.string.recorder_selection_extract_field), maxLines = 1)
        }
      }
    }

    if (element.isSensitiveField) {
      Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier.padding(10.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector = Icons.Rounded.Shield,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onErrorContainer,
          )
          Text(
            text = stringResource(R.string.inspector_sensitive_notice),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
          )
        }
      }
    }

    LazyColumn(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f, fill = false),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      // Interactive "What to do with this element?" Action Builder Card
      if (onAddActionStep != null) {
        item {
          Card(
            colors = CardDefaults.cardColors(
              containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("selection_action_builder_card"),
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = stringResource(R.string.workspace_what_to_do_title),
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.SemiBold,
                  color = MaterialTheme.colorScheme.primary,
                )
                Text(
                  text = if (!openDraftName.isNullOrBlank()) "Flow: ${openDraftName.take(18)}" else "Auto-creates Flow",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }

              val quickActions = listOf(
                RecordedActionType.CLICK to "Click",
                RecordedActionType.INPUT to "Type Text",
                RecordedActionType.KEY_PRESS to stringResource(R.string.workspace_action_press_key),
                RecordedActionType.SCROLL to "Slide / Scroll",
                RecordedActionType.WAIT_FOR_ELEMENT to "Wait",
                RecordedActionType.SELECT_OPTION to "Select",
                RecordedActionType.CHECKBOX_CHANGE to "Checkbox",
                RecordedActionType.FORM_SUBMIT to "Submit",
              )
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                quickActions.forEach { (type, label) ->
                  FilterChip(
                    selected = selectedAction == type,
                    onClick = { selectedAction = type },
                    label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.testTag("selection_action_chip_${type.name.lowercase()}"),
                  )
                }
              }

              when (selectedAction) {
                RecordedActionType.INPUT -> {
                  OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    enabled = !element.isSensitiveField,
                    label = { Text(stringResource(R.string.workspace_input_text_label)) },
                    placeholder = { Text(stringResource(R.string.workspace_input_text_hint)) },
                    singleLine = true,
                    modifier = Modifier
                      .fillMaxWidth()
                      .testTag("selection_action_input_field"),
                  )
                }
                RecordedActionType.SCROLL -> {
                  Text(
                    text = stringResource(R.string.workspace_slide_direction_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                  FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                  ) {
                    SlideDirection.entries.forEach { dir ->
                      FilterChip(
                        selected = slideDirection == dir,
                        onClick = { slideDirection = dir },
                        label = { Text(dir.displayName, style = MaterialTheme.typography.labelSmall) },
                        leadingIcon = if (dir != SlideDirection.TO_ELEMENT) {
                          { Icon(Icons.Rounded.SwapVert, contentDescription = null, modifier = Modifier.size(14.dp)) }
                        } else null,
                        modifier = Modifier.testTag("selection_slide_dir_${dir.name.lowercase()}"),
                      )
                    }
                  }
                  if (slideDirection != SlideDirection.TO_ELEMENT) {
                    FlowRow(
                      horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                      listOf(280f to "Short", 520f to "Medium", 900f to "Long").forEach { (dist, label) ->
                        FilterChip(
                          selected = scrollDistancePx == dist,
                          onClick = { scrollDistancePx = dist },
                          label = { Text("$label (${dist.toInt()}px)", style = MaterialTheme.typography.labelSmall) },
                        )
                      }
                    }
                  }
                }
                RecordedActionType.WAIT_FOR_ELEMENT -> {
                  FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(3_000L to "3s", 5_000L to "5s", 10_000L to "10s", 20_000L to "20s").forEach { (ms, label) ->
                      FilterChip(
                        selected = waitTimeoutMillis == ms,
                        onClick = { waitTimeoutMillis = ms },
                        label = { Text("Timeout $label", style = MaterialTheme.typography.labelSmall) },
                      )
                    }
                  }
                }
                RecordedActionType.SELECT_OPTION -> {
                  OutlinedTextField(
                    value = selectOptionLabel,
                    onValueChange = { selectOptionLabel = it },
                    label = { Text(stringResource(R.string.workspace_select_option_label)) },
                    placeholder = { Text(stringResource(R.string.workspace_select_option_hint)) },
                    singleLine = true,
                    modifier = Modifier
                      .fillMaxWidth()
                      .testTag("selection_action_option_field"),
                  )
                }
                RecordedActionType.CHECKBOX_CHANGE -> {
                  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                      selected = checkboxChecked,
                      onClick = { checkboxChecked = true },
                      label = { Text("Check (ON)") },
                    )
                    FilterChip(
                      selected = !checkboxChecked,
                      onClick = { checkboxChecked = false },
                      label = { Text("Uncheck (OFF)") },
                    )
                  }
                }
                RecordedActionType.KEY_PRESS -> {
                  FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                  ) {
                    listOf(
                      "Enter" to "Enter",
                      "Backspace" to "Backspace",
                      "Delete" to "Del",
                      "Tab" to "Tab",
                      "Escape" to "Esc",
                      " " to "Space",
                      "ArrowDown" to "↓",
                      "ArrowUp" to "↑",
                    ).forEach { (value, label) ->
                      FilterChip(
                        selected = keyName == value,
                        onClick = { keyName = value },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.testTag("selection_key_chip_${label.lowercase()}"),
                      )
                    }
                  }
                  FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1, 2, 3, 5).forEach { count ->
                      FilterChip(
                        selected = keyRepeatCount == count,
                        onClick = { keyRepeatCount = count },
                        label = { Text("${count}×", style = MaterialTheme.typography.labelSmall) },
                      )
                    }
                  }
                }
                else -> Unit
              }

              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Button(
                  onClick = {
                    onAddActionStep(
                      selectedAction,
                      inputText,
                      slideDirection,
                      scrollDistancePx,
                      waitTimeoutMillis,
                      selectOptionLabel,
                      checkboxChecked,
                      keyName,
                      keyRepeatCount,
                      false,
                    )
                  },
                  modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .testTag("selection_add_action_button"),
                ) {
                  Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text(stringResource(R.string.workspace_add_to_flow), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                FilledTonalButton(
                  onClick = {
                    onAddActionStep(
                      selectedAction,
                      inputText,
                      slideDirection,
                      scrollDistancePx,
                      waitTimeoutMillis,
                      selectOptionLabel,
                      checkboxChecked,
                      keyName,
                      keyRepeatCount,
                      true,
                    )
                  },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("selection_add_and_open_workspace_button"),
                ) {
                  Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text(stringResource(R.string.workspace_add_and_open), maxLines = 1)
                }
              }
            }
          }
        }
      }

      // Parent / Child element stepping for ambiguous taps
      if (selectionState.parentSummary != null || selectionState.childSummaries.isNotEmpty()) {
        item {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = "Refine Target Hierarchy",
                style = MaterialTheme.typography.labelLarge,
              )
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                selectionState.parentSummary?.let { parent ->
                  AssistChip(
                    onClick = onSelectParent,
                    label = {
                      Text(
                        text = "Parent: <${parent.tagName}> ${parent.displayName.take(20)}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                    },
                    leadingIcon = {
                      Icon(Icons.Rounded.ArrowUpward, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    modifier = Modifier.testTag("selection_parent_button"),
                  )
                }
                selectionState.childSummaries.take(5).forEachIndexed { idx, child ->
                  AssistChip(
                    onClick = { onSelectChild(child.childIndex) },
                    label = {
                      Text(
                        text = "<${child.tagName}> ${child.displayName.take(18)}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                    },
                    modifier = Modifier.testTag("selection_child_chip_$idx"),
                  )
                }
              }
            }
          }
        }
      }

      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            SelectionMetaLine("Accessible Name", element.accessibleName ?: "—")
            SelectionMetaLine("Visible Text", element.textContent.ifBlank { "—" })
            SelectionMetaLine("ID / Name", "${element.elementId ?: "—"} / ${element.nameAttribute ?: "—"}")
            SelectionMetaLine(
              "Shadow DOM",
              if (element.isInShadowDom) {
                element.shadowDomPath?.steps?.joinToString(" › ") { it.hostSelector } ?: "Open Shadow Root"
              } else {
                "Light DOM"
              },
            )
            element.bounds?.let { b ->
              SelectionMetaLine(
                "CSS Bounds",
                String.format(Locale.US, "x=%.1f, y=%.1f, %.1f×%.1f (%s)", b.x, b.y, b.width, b.height, b.coordinateSpace.name),
              )
            }
            Text(
              text = stringResource(R.string.recorder_selection_bounds_note),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }

      item {
        Text(
          text = "Available Selectors (${element.selectors.size})",
          style = MaterialTheme.typography.titleSmall,
        )
      }

      items(element.selectors.take(8)) { sel ->
        Surface(
          shape = MaterialTheme.shapes.small,
          color = MaterialTheme.colorScheme.surfaceContainer,
          border = BorderStroke(
            width = 1.dp,
            color = if (sel.isVerifiedUnique) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            else MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
          ),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                  text = sel.type.name,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.primary,
                )
                val uniqLabel = when {
                  sel.isVerifiedUnique -> "Unique (1)"
                  sel.matchCount > 1 -> "Matches (${sel.matchCount})"
                  else -> "Unverified"
                }
                Text(
                  text = uniqLabel,
                  style = MaterialTheme.typography.labelSmall,
                  color = if (sel.isVerifiedUnique) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Text(
                text = sel.value,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
              )
            }
            IconButton(
              onClick = {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("UAB Selector", sel.value))
              },
              modifier = Modifier.minimumInteractiveComponentSize(),
            ) {
              Icon(
                imageVector = Icons.Rounded.ContentCopy,
                contentDescription = stringResource(R.string.inspector_copy_selector_cd),
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }
      }
    }

    HorizontalDivider()

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (hasOpenDraft) {
        OutlinedButton(
          onClick = onConfirmAndAddWait,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("selection_add_wait_button"),
        ) {
          Text(stringResource(R.string.recorder_selection_confirm_wait))
        }
      }

      Button(
        onClick = onConfirmSelection,
        modifier = Modifier
          .weight(1f)
          .minimumInteractiveComponentSize()
          .testTag("selection_confirm_button"),
      ) {
        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text(stringResource(R.string.recorder_selection_confirm), maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}

@Composable
private fun SelectionMetaLine(label: String, value: String) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(
      text = "$label:",
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.width(104.dp),
    )
    Text(
      text = value,
      style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f),
    )
  }
}
