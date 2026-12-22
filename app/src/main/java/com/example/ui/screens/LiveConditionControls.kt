package com.example.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ImageSearch
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.uab.conditions.ConditionOperand
import com.uab.conditions.ConditionOperandType
import com.uab.conditions.ImageLocationDetectionMode
import com.uab.conditions.LiveElementSelectorType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

@Composable
internal fun InternetConditionInfoCard(isNetworkType: Boolean) {
  Surface(
    shape = RoundedCornerShape(10.dp),
    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.25f)),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("condition_live_internet_card"),
  ) {
    Row(
      modifier = Modifier.padding(10.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = Icons.Rounded.Wifi,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.secondary,
        modifier = Modifier.size(20.dp),
      )
      Text(
        text = if (isNetworkType) {
          "Checks active device network transport live at runtime (WIFI, CELLULAR, ETHERNET, VPN, or OFFLINE)."
        } else {
          "Checks real device internet connectivity via Android ConnectivityManager when this step runs."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
      )
    }
  }
}

@Composable
internal fun LivePageStateInfoCard(operandType: ConditionOperandType) {
  val description = when (operandType) {
    ConditionOperandType.PAGE_URL -> "Evaluates against the live browser tab URL at runtime."
    ConditionOperandType.PAGE_TITLE -> "Evaluates against the live webpage document title at runtime."
    ConditionOperandType.PAGE_TEXT -> "Evaluates against the visible text rendered on the active webpage."
    ConditionOperandType.ACTIVE_PROFILE_NUMBER -> stringResource(R.string.condition_live_profile_number_desc)
    ConditionOperandType.ACTIVE_PROFILE_NAME -> stringResource(R.string.condition_live_profile_name_desc)
    else -> "Evaluates against live webpage state."
  }
  Surface(
    shape = RoundedCornerShape(10.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    modifier = Modifier
      .fillMaxWidth()
      .testTag("condition_live_page_card"),
  ) {
    Row(
      modifier = Modifier.padding(10.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = Icons.Rounded.Language,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(20.dp),
      )
      Text(
        text = description,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
internal fun LiveElementOperandControls(
  operand: ConditionOperand,
  onChange: (ConditionOperand) -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    OutlinedTextField(
      value = operand.elementSelector.orEmpty(),
      onValueChange = { sel -> onChange(operand.copy(elementSelector = sel)) },
      label = {
        Text(
          when (operand.elementSelectorType) {
            LiveElementSelectorType.CSS -> "CSS Selector (e.g. #submit, .btn-primary)"
            LiveElementSelectorType.ID -> "Element ID (e.g. checkout-btn)"
            LiveElementSelectorType.XPATH -> "XPath (e.g. //button[contains(., 'Continue')])"
            LiveElementSelectorType.TEXT -> "Visible Element Text (e.g. Sign In, Add to Cart)"
            LiveElementSelectorType.ARIA_LABEL -> "ARIA Label / Accessibility Label"
            LiveElementSelectorType.AUTO -> "Element Selector or Visible Text (e.g. #submit, Submit)"
          }
        )
      },
      singleLine = true,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("condition_element_selector_input"),
    )

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      LiveElementSelectorType.entries.forEach { selType ->
        FilterChip(
          selected = operand.elementSelectorType == selType,
          onClick = { onChange(operand.copy(elementSelectorType = selType)) },
          label = { Text(selType.displayName) },
          modifier = Modifier.testTag("condition_element_sel_type_${selType.name}"),
        )
      }
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = "Require element to be visible",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
          text = "Checks main page, Shadow DOM, and embedded Flow Tools",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      Switch(
        checked = operand.requireElementVisible,
        onCheckedChange = { checked -> onChange(operand.copy(requireElementVisible = checked)) },
        modifier = Modifier.testTag("condition_element_visible_switch"),
      )
    }
  }
}

@Composable
internal fun ImageAtLocationOperandControls(
  operand: ConditionOperand,
  onChange: (ConditionOperand) -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val photoPickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.PickVisualMedia(),
  ) { uri: Uri? ->
    if (uri != null) {
      scope.launch {
        val persistedPath = copyPickedImageToAppStorage(context, uri)
        if (persistedPath != null) {
          onChange(operand.copy(referenceImageUri = persistedPath))
        }
      }
    }
  }

  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(
      text = "Detection Mode",
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      ImageLocationDetectionMode.entries.forEach { mode ->
        FilterChip(
          selected = operand.imageDetectionMode == mode,
          onClick = { onChange(operand.copy(imageDetectionMode = mode)) },
          label = { Text(mode.displayName) },
          modifier = Modifier.testTag("condition_image_mode_${mode.name}"),
        )
      }
    }

    when (operand.imageDetectionMode) {
      ImageLocationDetectionMode.TEXT_IN_REGION -> {
        OutlinedTextField(
          value = operand.expectedVisualText.orEmpty(),
          onValueChange = { txt -> onChange(operand.copy(expectedVisualText = txt)) },
          label = { Text("Expected Text at Location (OCR)") },
          placeholder = { Text("e.g. Success, Completed, Download") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("condition_image_expected_text_input"),
        )
      }
      ImageLocationDetectionMode.ANY_IMAGE_OR_VISUAL -> {
        OutlinedTextField(
          value = operand.expectedVisualText.orEmpty(),
          onValueChange = { txt -> onChange(operand.copy(expectedVisualText = txt)) },
          label = { Text("Optional Image Alt / Label Filter") },
          placeholder = { Text("Leave blank to detect any rendered image or graphic") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("condition_image_label_filter_input"),
        )
      }
      ImageLocationDetectionMode.REFERENCE_IMAGE -> {
        val hasRef = !operand.referenceImageUri.isNullOrBlank()
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          OutlinedButton(
            onClick = {
              photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
              )
            },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("condition_pick_reference_image_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.ImageSearch,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = if (hasRef) {
                stringResource(R.string.condition_replace_reference_image)
              } else {
                stringResource(R.string.condition_pick_reference_image)
              }
            )
          }
          if (hasRef) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Reference image ready",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = "Image saved",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
              )
            }
          }
        }
      }
    }

    // Location Presets
    Text(
      text = "Target Screen Location (% of browser viewport)",
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      val presets = listOf(
        Triple("Center", Pair(0.20f, 0.25f), Pair(0.60f, 0.50f)),
        Triple("Top Area", Pair(0.0f, 0.0f), Pair(1.0f, 0.30f)),
        Triple("Bottom Area", Pair(0.0f, 0.70f), Pair(1.0f, 0.30f)),
        Triple("Full View", Pair(0.0f, 0.0f), Pair(1.0f, 1.0f)),
      )
      presets.forEach { (label, pos, size) ->
        AssistChip(
          onClick = {
            onChange(
              operand.copy(
                regionX = pos.first,
                regionY = pos.second,
                regionWidth = size.first,
                regionHeight = size.second,
              )
            )
          },
          label = { Text(label) },
        )
      }
    }

    val xPct = ((operand.regionX ?: 0.20f) * 100f).roundToInt()
    val yPct = ((operand.regionY ?: 0.25f) * 100f).roundToInt()
    val wPct = ((operand.regionWidth ?: 0.60f) * 100f).roundToInt()
    val hPct = ((operand.regionHeight ?: 0.50f) * 100f).roundToInt()
    val confPct = (operand.minMatchConfidence * 100f).roundToInt()

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      PercentInputField(
        label = "X %",
        value = xPct,
        range = 0..99,
        onPercentChange = { p -> onChange(operand.copy(regionX = p / 100f)) },
        modifier = Modifier
          .weight(1f)
          .testTag("condition_region_x_input"),
      )
      PercentInputField(
        label = "Y %",
        value = yPct,
        range = 0..99,
        onPercentChange = { p -> onChange(operand.copy(regionY = p / 100f)) },
        modifier = Modifier
          .weight(1f)
          .testTag("condition_region_y_input"),
      )
      PercentInputField(
        label = "W %",
        value = wPct,
        range = 1..100,
        onPercentChange = { p -> onChange(operand.copy(regionWidth = p / 100f)) },
        modifier = Modifier
          .weight(1f)
          .testTag("condition_region_w_input"),
      )
      PercentInputField(
        label = "H %",
        value = hPct,
        range = 1..100,
        onPercentChange = { p -> onChange(operand.copy(regionHeight = p / 100f)) },
        modifier = Modifier
          .weight(1f)
          .testTag("condition_region_h_input"),
      )
    }

    PercentInputField(
      label = "Minimum Match Confidence (%)",
      value = confPct,
      range = 10..100,
      onPercentChange = { p -> onChange(operand.copy(minMatchConfidence = p / 100f)) },
      modifier = Modifier
        .fillMaxWidth()
        .testTag("condition_image_confidence_input"),
    )
  }
}

@Composable
private fun PercentInputField(
  label: String,
  value: Int,
  range: IntRange,
  onPercentChange: (Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  OutlinedTextField(
    value = value.toString(),
    onValueChange = { raw ->
      val digits = raw.filter(Char::isDigit)
      val parsed = digits.toIntOrNull()
      if (parsed != null) {
        onPercentChange(parsed.coerceIn(range.first, range.last))
      } else if (digits.isEmpty()) {
        onPercentChange(range.first)
      }
    },
    label = { Text(label) },
    singleLine = true,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    modifier = modifier,
  )
}

private suspend fun copyPickedImageToAppStorage(context: Context, uri: Uri): String? =
  withContext(Dispatchers.IO) {
    runCatching {
      val dir = File(context.filesDir, "condition_refs").apply { mkdirs() }
      val dest = File(dir, "ref_${UUID.randomUUID()}.img")
      context.contentResolver.openInputStream(uri)?.use { input ->
        dest.outputStream().use { output ->
          input.copyTo(output)
        }
      } ?: return@runCatching null
      dest.absolutePath
    }.getOrNull()
  }
