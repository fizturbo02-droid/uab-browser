package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.uab.inspector.ElementSelector
import com.uab.inspector.InspectedElement
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InspectorDetailPanel(
  element: InspectedElement,
  isHighlighted: Boolean,
  onHighlightElement: (InspectedElement) -> Unit,
  onHighlightSelector: (ElementSelector) -> Unit,
  onClearHighlight: () -> Unit,
  onReinspectElement: () -> Unit,
  onViewInBrowser: () -> Unit,
  onClose: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  val clipboardManager = LocalClipboardManager.current

  Column(
    modifier = modifier
      .verticalScroll(rememberScrollState())
      .padding(16.dp)
      .testTag("inspector_detail_panel"),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
          ) {
            Text(
              text = "<${element.tagName}>",
              style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.SemiBold,
              ),
              color = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            )
          }
          Text(
            text = element.category.displayName,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
          )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = element.preferredDisplayName(),
          style = MaterialTheme.typography.titleMedium,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = "${element.nodeId} • ${stringResource(R.string.inspector_session_id_note)}",
          style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      if (onClose != null) {
        IconButton(
          onClick = onClose,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("inspector_close_detail_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.inspector_close_detail_cd),
          )
        }
      }
    }

    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      StatePill(
        label = if (element.isVisible) "Visible" else "Hidden",
        highlighted = element.isVisible,
      )
      StatePill(
        label = if (element.isEnabled) "Enabled" else "Disabled",
        highlighted = element.isEnabled,
      )
      if (element.isInteractive) {
        StatePill(label = "Interactive", highlighted = true)
      }
      if (element.isReadOnly) {
        StatePill(label = "Read-Only", highlighted = false)
      }
      if (element.isRequired) {
        StatePill(label = "Required", highlighted = true)
      }
      element.isChecked?.let { checked ->
        StatePill(label = if (checked) "Checked" else "Unchecked", highlighted = checked)
      }
      element.isSelected?.let { selected ->
        StatePill(label = if (selected) "Selected" else "Unselected", highlighted = selected)
      }
      if (element.isInShadowDom) {
        StatePill(label = "Shadow DOM (depth ${element.shadowDomPath?.depth ?: 1})", highlighted = true)
      }
      if (element.frameId != "main") {
        StatePill(label = "Frame: ${element.frameId}", highlighted = true)
      }
    }

    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Button(
        onClick = { onHighlightElement(element) },
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("inspector_highlight_button"),
      ) {
        Icon(imageVector = Icons.Rounded.Highlight, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(stringResource(R.string.inspector_highlight_preview))
      }

      if (isHighlighted) {
        FilledTonalButton(
          onClick = onViewInBrowser,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("inspector_view_in_browser_button"),
        ) {
          Icon(imageVector = Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text(stringResource(R.string.inspector_view_in_browser))
        }
        OutlinedButton(
          onClick = onClearHighlight,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("inspector_clear_highlight_button"),
        ) {
          Text(stringResource(R.string.inspector_clear_highlight))
        }
      }

      OutlinedButton(
        onClick = onReinspectElement,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("inspector_reinspect_element_button"),
      ) {
        Icon(imageVector = Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(stringResource(R.string.inspector_reinspect_element))
      }
    }

    if (element.isSensitiveField || element.isValueRedacted) {
      Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("inspector_sensitive_banner"),
      ) {
        Row(
          modifier = Modifier.padding(10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.size(18.dp),
          )
          Text(
            text = stringResource(R.string.inspector_sensitive_notice),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
          )
        }
      }
    }

    DetailSectionCard(title = "Semantics & Content") {
      KeyValueRow("Tag / Type", "${element.tagName} (${element.elementType.ifBlank { element.tagName }})")
      element.elementId?.let { KeyValueRow("ID", "#$it", monospace = true) }
      element.nameAttribute?.let { KeyValueRow("Name", it, monospace = true) }
      element.accessibleName?.takeIf { it.isNotBlank() }?.let { KeyValueRow("Accessible Name", it) }
      element.ariaRole?.takeIf { it.isNotBlank() }?.let { KeyValueRow("ARIA Role", it, monospace = true) }
      element.ariaLabel?.takeIf { it.isNotBlank() }?.let { KeyValueRow("ARIA Label", it) }
      element.placeholder?.takeIf { it.isNotBlank() }?.let { KeyValueRow("Placeholder", it) }
      element.titleAttribute?.takeIf { it.isNotBlank() }?.let { KeyValueRow("Title", it) }
      if (element.textContent.isNotBlank()) {
        KeyValueRow("Text", element.textContent)
      }
      if (!element.isSensitiveField && !element.currentValue.isNullOrBlank()) {
        KeyValueRow("Value", element.currentValue.orEmpty(), monospace = true)
      }
      element.href?.takeIf { it.isNotBlank() }?.let { KeyValueRow("Href", it, monospace = true) }
      element.src?.takeIf { it.isNotBlank() }?.let { KeyValueRow("Src", it, monospace = true) }
      element.altText?.takeIf { it.isNotBlank() }?.let { KeyValueRow("Alt", it) }
    }

    DetailSectionCard(title = "Ranked Selectors (${element.selectors.size})") {
      if (element.selectors.isEmpty()) {
        Text(
          text = element.cssSelector.ifBlank { "No selector candidates available." },
          style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          element.selectors.forEachIndexed { idx, selector ->
            SelectorCandidateItem(
              index = idx,
              selector = selector,
              onCopy = { clipboardManager.setText(AnnotatedString(selector.value)) },
              onHighlight = { onHighlightSelector(selector) },
            )
            if (idx < element.selectors.lastIndex) {
              HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))
            }
          }
        }
      }
    }

    element.bounds?.let { bounds ->
      DetailSectionCard(title = "Bounding Box (${bounds.coordinateSpace.name})") {
        Text(
          text = stringResource(R.string.inspector_bounds_note),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(4.dp))
        KeyValueRow(
          "Position (x, y)",
          "${bounds.x.roundToInt()}px, ${bounds.y.roundToInt()}px",
          monospace = true,
        )
        KeyValueRow(
          "Size (w × h)",
          "${bounds.width.roundToInt()}px × ${bounds.height.roundToInt()}px",
          monospace = true,
        )
        KeyValueRow(
          "Edges (T / L / R / B)",
          "${bounds.top.roundToInt()} / ${bounds.left.roundToInt()} / ${bounds.right.roundToInt()} / ${bounds.bottom.roundToInt()}",
          monospace = true,
        )
      }
    }

    DetailSectionCard(title = "Frame & Shadow DOM Context") {
      KeyValueRow("Frame ID", element.frameId, monospace = true)
      KeyValueRow("Frame Path", element.framePath.joinToString(" -> "), monospace = true)
      val shadow = element.shadowDomPath
      if (shadow != null) {
        Spacer(modifier = Modifier.height(4.dp))
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.Layers,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(16.dp),
          )
          Text(
            text = "Open Shadow Host Chain (depth ${shadow.depth})",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
          )
        }
        shadow.steps.forEachIndexed { idx, step ->
          KeyValueRow(
            "Host ${idx + 1} (${step.shadowMode})",
            "<${step.hostTagName}> ${step.hostSelector}",
            monospace = true,
          )
        }
        Text(
          text = shadow.closedRootsNote,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      } else {
        KeyValueRow("Shadow DOM", "Light DOM (not inside an open shadow root)")
      }
    }

    if (element.attributes.isNotEmpty()) {
      DetailSectionCard(title = "Attributes (${element.attributes.size})") {
        element.attributes.entries.forEach { (key, value) ->
          KeyValueRow(key, value, monospace = true)
        }
      }
    }
  }
}

@Composable
private fun SelectorCandidateItem(
  index: Int,
  selector: ElementSelector,
  onCopy: () -> Unit,
  onHighlight: () -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
        Surface(
          shape = RoundedCornerShape(6.dp),
          color = MaterialTheme.colorScheme.secondaryContainer,
        ) {
          Text(
            text = selector.type.name,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
          )
        }
        if (selector.isVerifiedUnique) {
          Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = "Verified unique selector",
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(16.dp),
          )
          Text(
            text = "Unique",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
          )
        } else if (selector.matchCount > 1) {
          Text(
            text = "${selector.matchCount} matches",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Text(
          text = "${(selector.confidence * 100).roundToInt()}%",
          style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(
          onClick = onCopy,
          modifier = Modifier
            .size(36.dp)
            .testTag("inspector_copy_selector_$index"),
        ) {
          Icon(
            imageVector = Icons.Rounded.ContentCopy,
            contentDescription = stringResource(R.string.inspector_copy_selector_cd),
            modifier = Modifier.size(16.dp),
          )
        }
        IconButton(
          onClick = onHighlight,
          modifier = Modifier
            .size(36.dp)
            .testTag("inspector_highlight_selector_$index"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Highlight,
            contentDescription = stringResource(R.string.inspector_highlight_preview),
            modifier = Modifier.size(16.dp),
          )
        }
      }
    }

    Text(
      text = selector.value,
      style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
      color = MaterialTheme.colorScheme.onSurface,
    )
  }
}

@Composable
private fun DetailSectionCard(
  title: String,
  content: @Composable () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
      )
      content()
    }
  }
}

@Composable
private fun KeyValueRow(
  label: String,
  value: String,
  monospace: Boolean = false,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.Top,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.weight(0.36f),
    )
    Text(
      text = value,
      style = if (monospace) {
        MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
      } else {
        MaterialTheme.typography.bodySmall
      },
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.weight(0.64f),
    )
  }
}

@Composable
private fun StatePill(
  label: String,
  highlighted: Boolean,
) {
  Surface(
    shape = RoundedCornerShape(8.dp),
    color = if (highlighted) {
      MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f)
    } else {
      MaterialTheme.colorScheme.surfaceVariant
    },
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = if (highlighted) {
        MaterialTheme.colorScheme.onPrimaryContainer
      } else {
        MaterialTheme.colorScheme.onSurfaceVariant
      },
      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
    )
  }
}
