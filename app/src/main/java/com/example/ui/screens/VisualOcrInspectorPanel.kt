package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.VisualInspectorUiState
import com.example.viewmodel.VisualInspectorViewModel
import com.example.viewmodel.VisualSelectorEditorDraft
import com.uab.visual.OcrInspectionSnapshot
import com.uab.visual.VisualOverlayGranularity
import com.uab.visual.VisualSelectedRegion
import com.uab.visual.VisualSelectorDefinition
import com.uab.visual.VisualTargetResolutionOutcome
import com.uab.visual.VisualTextMatchMode
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VisualOcrInspectorPanel(
  viewModel: VisualInspectorViewModel,
  onNavigateToBrowser: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()

  Column(modifier = modifier.testTag("visual_ocr_inspector_panel")) {
    if (uiState.isCapturing) {
      LinearProgressIndicator(
        modifier = Modifier
          .fillMaxWidth()
          .height(3.dp)
          .testTag("visual_ocr_progress"),
      )
    }

    LazyColumn(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth(),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      // Controls & DOM-first policy notice
      item {
        VisualControlsCard(
          uiState = uiState,
          onCapture = viewModel::captureAndAnalyze,
          onClear = viewModel::clearSnapshot,
          onGranularityChange = viewModel::setOverlayGranularity,
        )
      }

      if (!uiState.errorMessage.isNullOrBlank()) {
        item {
          Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("visual_error_banner"),
          ) {
            Row(
              modifier = Modifier.padding(12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
              )
              Text(
                text = uiState.errorMessage.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
              )
              IconButton(onClick = viewModel::dismissBanner) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = "Dismiss error",
                  tint = MaterialTheme.colorScheme.onErrorContainer,
                )
              }
            }
          }
        }
      }

      if (!uiState.statusMessage.isNullOrBlank()) {
        item {
          Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("visual_status_banner"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = uiState.statusMessage.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
              )
              TextButton(onClick = viewModel::dismissBanner) {
                Text("Dismiss")
              }
            }
          }
        }
      }

      val snapshot = uiState.snapshot
      if (snapshot != null) {
        if (snapshot.isStale) {
          item {
            Surface(
              shape = MaterialTheme.shapes.medium,
              color = MaterialTheme.colorScheme.tertiaryContainer,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("visual_stale_banner"),
            ) {
              Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                Icon(
                  imageVector = Icons.Rounded.WarningAmber,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = stringResource(R.string.visual_stale_banner_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                  )
                  Text(
                    text = snapshot.staleReason ?: "Webpage changed after capture. Recapture before selecting.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                  )
                }
                TextButton(onClick = viewModel::captureAndAnalyze) {
                  Text("Recapture")
                }
              }
            }
          }
        }

        // Interactive Screenshot Preview with bounding-box overlays
        item {
          VisualScreenshotPreviewCard(
            snapshot = snapshot,
            granularity = uiState.overlayGranularity,
            selectedRegion = uiState.selectedRegion,
            onTapNormalized = viewModel::onTapScreenshot,
          )
        }

        // Visual Selector Editor (opens when tapping any region or editing a saved selector)
        val draft = uiState.editorDraft
        if (draft != null) {
          item {
            VisualSelectorEditorCard(
              draft = draft,
              selectedRegion = uiState.selectedRegion,
              lastTestOutcome = uiState.lastTestOutcome,
              onUpdateDraft = viewModel::updateDraft,
              onTestDraft = viewModel::testCurrentDraft,
              onSaveDraft = viewModel::saveCurrentDraft,
              onClose = viewModel::closeEditor,
            )
          }
        }

        // Detected Regions List (Lines or Blocks)
        item {
          Text(
            text = if (uiState.overlayGranularity == VisualOverlayGranularity.LINES) {
              "Detected OCR Lines (${snapshot.recognition.lines.size})"
            } else {
              "Detected OCR Blocks (${snapshot.recognition.blocks.size})"
            },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }

        if (uiState.overlayGranularity == VisualOverlayGranularity.LINES) {
          items(snapshot.recognition.lines, key = { it.id }) { line ->
            val isSelected = uiState.selectedRegion?.regionId == line.id
            DetectedOcrRegionRow(
              text = line.text,
              confidence = line.confidence,
              boxSummary = "box=(${line.boundingBox.left},${line.boundingBox.top}) ${line.boundingBox.width}x${line.boundingBox.height}",
              isSelected = isSelected,
              onClick = { viewModel.selectLine(line.id) },
            )
          }
        } else {
          items(snapshot.recognition.blocks, key = { it.id }) { block ->
            val isSelected = uiState.selectedRegion?.regionId == block.id
            DetectedOcrRegionRow(
              text = block.text,
              confidence = block.confidence,
              boxSummary = "${block.lines.size} lines • ${block.boundingBox.width}x${block.boundingBox.height}",
              isSelected = isSelected,
              onClick = { viewModel.selectBlock(block.id) },
            )
          }
        }
      } else {
        // Editor may still be open if user clicked Edit on a saved selector
        val draft = uiState.editorDraft
        if (draft != null) {
          item {
            VisualSelectorEditorCard(
              draft = draft,
              selectedRegion = uiState.selectedRegion,
              lastTestOutcome = uiState.lastTestOutcome,
              onUpdateDraft = viewModel::updateDraft,
              onTestDraft = viewModel::testCurrentDraft,
              onSaveDraft = viewModel::saveCurrentDraft,
              onClose = viewModel::closeEditor,
            )
          }
        }

        item {
          VisualEmptyStateCard(onNavigateToBrowser = onNavigateToBrowser)
        }
      }

      // Saved Visual Selectors Library
      item {
        HorizontalDivider(
          modifier = Modifier.padding(vertical = 4.dp),
          color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
        )
        Text(
          text = "${stringResource(R.string.visual_saved_selectors_title)} (${uiState.savedSelectors.size})",
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurface,
        )
      }

      if (uiState.savedSelectors.isEmpty()) {
        item {
          Text(
            text = "Tap any detected text box on a captured screenshot to configure and save a visual selector.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      } else {
        items(uiState.savedSelectors, key = { it.id }) { saved ->
          SavedVisualSelectorCard(
            selector = saved,
            canTestLive = uiState.snapshot != null && uiState.snapshot?.isStale == false,
            onTest = { viewModel.testSavedSelector(saved) },
            onEdit = { viewModel.editSavedSelector(saved) },
            onDelete = { viewModel.deleteSavedSelector(saved.id) },
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisualControlsCard(
  uiState: VisualInspectorUiState,
  onCapture: () -> Unit,
  onClear: () -> Unit,
  onGranularityChange: (VisualOverlayGranularity) -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.18f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Button(
          onClick = onCapture,
          enabled = !uiState.isCapturing,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("visual_capture_ocr_button"),
        ) {
          Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text(stringResource(R.string.visual_capture_button))
        }

        if (uiState.snapshot != null) {
          OutlinedButton(
            onClick = onClear,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("visual_clear_snapshot_button"),
          ) {
            Text(stringResource(R.string.visual_clear_button))
          }
        }
      }

      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        FilterChip(
          selected = uiState.overlayGranularity == VisualOverlayGranularity.LINES,
          onClick = { onGranularityChange(VisualOverlayGranularity.LINES) },
          label = { Text(stringResource(R.string.visual_overlay_lines)) },
          modifier = Modifier.testTag("visual_overlay_lines_chip"),
        )
        FilterChip(
          selected = uiState.overlayGranularity == VisualOverlayGranularity.BLOCKS,
          onClick = { onGranularityChange(VisualOverlayGranularity.BLOCKS) },
          label = { Text(stringResource(R.string.visual_overlay_blocks)) },
          modifier = Modifier.testTag("visual_overlay_blocks_chip"),
        )
      }

      Text(
        text = stringResource(R.string.visual_dom_first_notice),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun VisualScreenshotPreviewCard(
  snapshot: OcrInspectionSnapshot,
  granularity: VisualOverlayGranularity,
  selectedRegion: VisualSelectedRegion?,
  onTapNormalized: (Float, Float) -> Unit,
) {
  val bitmap = snapshot.screenshot.bitmap
  val vp = snapshot.viewport
  val aspectRatio = remember(snapshot.metadata.bitmapWidthPx, snapshot.metadata.bitmapHeightPx) {
    val w = snapshot.metadata.bitmapWidthPx.coerceAtLeast(1).toFloat()
    val h = snapshot.metadata.bitmapHeightPx.coerceAtLeast(1).toFloat()
    (w / h).coerceIn(0.45f, 1.8f)
  }

  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("visual_screenshot_preview_card"),
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(
        text = "Tap any highlighted box to select visual target",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
      )

      val highColor = Color(0xFF16A34A)
      val medColor = Color(0xFFD97706)
      val lowColor = Color(0xFFDC2626)
      val selectedColor = MaterialTheme.colorScheme.primary

      Box(
        modifier = Modifier
          .fillMaxWidth()
          .aspectRatio(aspectRatio)
          .clip(RoundedCornerShape(10.dp))
          .background(MaterialTheme.colorScheme.surfaceVariant)
          .pointerInput(snapshot.snapshotId) {
            detectTapGestures { offset ->
              if (size.width > 0 && size.height > 0) {
                val nx = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                val ny = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                onTapNormalized(nx, ny)
              }
            }
          }
          .testTag("visual_screenshot_canvas"),
      ) {
        if (bitmap != null && !bitmap.isRecycled) {
          val imageBitmap = remember(snapshot.snapshotId) { bitmap.asImageBitmap() }
          Image(
            bitmap = imageBitmap,
            contentDescription = "Captured WebView viewport for OCR inspection",
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize(),
          )
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
          val w = size.width
          val h = size.height
          if (granularity == VisualOverlayGranularity.LINES) {
            snapshot.recognition.lines.forEach { line ->
              val b = line.normalizedBounds
              val isSel = selectedRegion?.regionId == line.id
              val strokeColor = when {
                isSel -> selectedColor
                line.confidence >= 0.85f -> highColor
                line.confidence >= 0.65f -> medColor
                else -> lowColor
              }
              val topLeft = Offset(b.left * w, b.top * h)
              val rectSize = Size(b.width * w, b.height * h)
              drawRect(
                color = strokeColor.copy(alpha = if (isSel) 0.28f else 0.12f),
                topLeft = topLeft,
                size = rectSize,
              )
              drawRect(
                color = strokeColor,
                topLeft = topLeft,
                size = rectSize,
                style = Stroke(width = if (isSel) 3.5f else 1.8f),
              )
            }
          } else {
            snapshot.recognition.blocks.forEach { block ->
              val b = block.normalizedBounds
              val isSel = selectedRegion?.regionId == block.id
              val strokeColor = if (isSel) selectedColor else highColor
              val topLeft = Offset(b.left * w, b.top * h)
              val rectSize = Size(b.width * w, b.height * h)
              drawRect(
                color = strokeColor.copy(alpha = if (isSel) 0.25f else 0.10f),
                topLeft = topLeft,
                size = rectSize,
              )
              drawRect(
                color = strokeColor,
                topLeft = topLeft,
                size = rectSize,
                style = Stroke(width = if (isSel) 3.5f else 2f),
              )
            }
          }

          // Crosshair at selected region tap center
          selectedRegion?.let { sel ->
            val cx = sel.tapPoint.normalizedX * w
            val cy = sel.tapPoint.normalizedY * h
            drawLine(selectedColor, Offset(cx - 14f, cy), Offset(cx + 14f, cy), strokeWidth = 3f)
            drawLine(selectedColor, Offset(cx, cy - 14f), Offset(cx, cy + 14f), strokeWidth = 3f)
            drawCircle(selectedColor, radius = 6f, center = Offset(cx, cy), style = Stroke(width = 2.5f))
          }
        }
      }

      Text(
        text = "Viewport ${vp.widthPx}×${vp.heightPx}px • Scroll (${vp.scrollX}, ${vp.scrollY}) • Density ${"%.1f".format(vp.density)}x • OCR ${snapshot.recognition.processingTimeMillis}ms",
        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisualSelectorEditorCard(
  draft: VisualSelectorEditorDraft,
  selectedRegion: VisualSelectedRegion?,
  lastTestOutcome: VisualTargetResolutionOutcome?,
  onUpdateDraft: ((VisualSelectorEditorDraft) -> VisualSelectorEditorDraft) -> Unit,
  onTestDraft: () -> Unit,
  onSaveDraft: () -> Unit,
  onClose: () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("visual_selector_editor_card"),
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
          text = stringResource(R.string.visual_selector_editor_title),
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.primary,
        )
        IconButton(onClick = onClose) {
          Icon(Icons.Rounded.Close, contentDescription = "Close visual selector editor")
        }
      }

      selectedRegion?.let { sel ->
        Text(
          text = "Tap target: screen (${sel.tapPoint.screenX.toInt()}, ${sel.tapPoint.screenY.toInt()})px • doc (${sel.tapPoint.documentX.toInt()}, ${sel.tapPoint.documentY.toInt()})px • OCR ${(sel.confidence * 100).roundToInt()}%",
          style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      OutlinedTextField(
        value = draft.name,
        onValueChange = { v -> onUpdateDraft { it.copy(name = v) } },
        label = { Text("Selector Name") },
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("visual_editor_name_input"),
      )

      OutlinedTextField(
        value = draft.expectedText,
        onValueChange = { v -> onUpdateDraft { it.copy(expectedText = v) } },
        label = { Text("Expected OCR Text") },
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("visual_editor_text_input"),
      )

      Text(
        text = "Text Match Mode",
        style = MaterialTheme.typography.labelMedium,
      )
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        VisualTextMatchMode.entries.forEach { mode ->
          FilterChip(
            selected = draft.matchMode == mode,
            onClick = { onUpdateDraft { it.copy(matchMode = mode) } },
            label = { Text(mode.displayName) },
          )
        }
      }

      Column {
        Text(
          text = "Minimum OCR Confidence: ${(draft.minConfidence * 100).roundToInt()}%",
          style = MaterialTheme.typography.labelMedium,
        )
        Slider(
          value = draft.minConfidence,
          onValueChange = { v -> onUpdateDraft { it.copy(minConfidence = v) } },
          valueRange = 0.50f..0.95f,
          modifier = Modifier.testTag("visual_editor_confidence_slider"),
        )
      }

      OutlinedTextField(
        value = draft.anchorText,
        onValueChange = { v -> onUpdateDraft { it.copy(anchorText = v) } },
        label = { Text("Nearby Anchor Text (optional disambiguator)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
      )

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text("Prefer DOM Selector First", style = MaterialTheme.typography.bodyMedium)
          Text(
            text = "Try fallback CSS selector before running OCR",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Switch(
          checked = draft.preferDomFirst,
          onCheckedChange = { checked -> onUpdateDraft { it.copy(preferDomFirst = checked) } },
        )
      }

      OutlinedTextField(
        value = draft.fallbackDomSelector,
        onValueChange = { v -> onUpdateDraft { it.copy(fallbackDomSelector = v) } },
        label = { Text("Optional DOM CSS Selector (preferred when available)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
      )

      lastTestOutcome?.let { outcome ->
        val isPass = outcome is VisualTargetResolutionOutcome.Resolved
        Surface(
          shape = MaterialTheme.shapes.small,
          color = if (isPass) {
            MaterialTheme.colorScheme.primaryContainer
          } else {
            MaterialTheme.colorScheme.tertiaryContainer
          },
          modifier = Modifier
            .fillMaxWidth()
            .testTag("visual_test_outcome_banner"),
        ) {
          Row(
            modifier = Modifier.padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = if (isPass) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Text(
              text = when (outcome) {
                is VisualTargetResolutionOutcome.Resolved -> outcome.diagnosticSummary
                is VisualTargetResolutionOutcome.LowConfidence -> "Low confidence: ${outcome.reason}"
                is VisualTargetResolutionOutcome.Ambiguous -> "Ambiguous: ${outcome.reason}"
                is VisualTargetResolutionOutcome.StaleScreenshot -> "Stale: ${outcome.reason}"
                is VisualTargetResolutionOutcome.PageChangedUnexpectedly -> "Domain changed: ${outcome.reason}"
                is VisualTargetResolutionOutcome.SensitiveOrBlockedTarget -> "Blocked: ${outcome.reason}"
                is VisualTargetResolutionOutcome.NotFound -> outcome.reason
              },
              style = MaterialTheme.typography.bodySmall,
            )
          }
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OutlinedButton(
          onClick = onTestDraft,
          modifier = Modifier
            .weight(1f)
            .minimumInteractiveComponentSize()
            .testTag("visual_editor_test_button"),
        ) {
          Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text(stringResource(R.string.visual_selector_test_button))
        }
        Button(
          onClick = onSaveDraft,
          modifier = Modifier
            .weight(1f)
            .minimumInteractiveComponentSize()
            .testTag("visual_editor_save_button"),
        ) {
          Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text(stringResource(R.string.visual_selector_save_button))
        }
      }
    }
  }
}

@Composable
private fun DetectedOcrRegionRow(
  text: String,
  confidence: Float,
  boxSummary: String,
  isSelected: Boolean,
  onClick: () -> Unit,
) {
  val pct = (confidence * 100).roundToInt()
  val badgeLabel = when {
    confidence >= 0.85f -> "$pct% High"
    confidence >= 0.65f -> "$pct% Med"
    else -> "$pct% Low"
  }
  val badgeColor = when {
    confidence >= 0.85f -> MaterialTheme.colorScheme.primaryContainer
    confidence >= 0.65f -> MaterialTheme.colorScheme.tertiaryContainer
    else -> MaterialTheme.colorScheme.errorContainer
  }

  Card(
    onClick = onClick,
    colors = CardDefaults.cardColors(
      containerColor = if (isSelected) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
      } else {
        MaterialTheme.colorScheme.surface
      },
    ),
    border = BorderStroke(
      width = if (isSelected) 1.5.dp else 1.dp,
      color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.16f),
    ),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = text,
          style = MaterialTheme.typography.titleSmall,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = boxSummary,
          style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      Surface(
        shape = RoundedCornerShape(6.dp),
        color = badgeColor,
      ) {
        Text(
          text = badgeLabel,
          style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
          modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
      }
    }
  }
}

@Composable
private fun SavedVisualSelectorCard(
  selector: VisualSelectorDefinition,
  canTestLive: Boolean,
  onTest: () -> Unit,
  onEdit: () -> Unit,
  onDelete: () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("saved_visual_selector_${selector.id}"),
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = selector.name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = "\"${selector.expectedText}\" • ${selector.matchMode.displayName} • min ${(selector.minConfidence * 100).roundToInt()}%",
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        IconButton(onClick = onEdit) {
          Icon(Icons.Rounded.Edit, contentDescription = "Edit visual selector")
        }
        IconButton(onClick = onDelete) {
          Icon(Icons.Rounded.Delete, contentDescription = "Delete visual selector")
        }
      }
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = buildString {
            append(selector.targetDomain.ifBlank { "Any domain" })
            if (selector.preferDomFirst && !selector.fallbackDomSelector.isNullOrBlank()) {
              append(" • DOM-first")
            }
          },
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(
          onClick = onTest,
          enabled = canTestLive,
        ) {
          Text("Test Live")
        }
      }
    }
  }
}

@Composable
private fun VisualEmptyStateCard(
  onNavigateToBrowser: () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("visual_ocr_empty_state"),
  ) {
    Column(
      modifier = Modifier.padding(18.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Text(
        text = stringResource(R.string.visual_empty_title),
        style = MaterialTheme.typography.titleMedium,
      )
      Text(
        text = stringResource(R.string.visual_empty_desc),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      OutlinedButton(
        onClick = onNavigateToBrowser,
        modifier = Modifier.minimumInteractiveComponentSize(),
      ) {
        Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text(stringResource(R.string.inspector_open_browser))
      }
    }
  }
}
