package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.uab.browser.BrowserTabState
import com.uab.browser.RecentlyClosedTab
import com.uab.browser.TabGroup
import com.uab.browser.TabGroupPalette
import com.uab.browser.TabThumbnailEntry
import com.uab.browser.TabThumbnailStatus
import com.uab.core.UrlNormalizer

@Composable
internal fun TabThumbnailPreview(
  tab: BrowserTabState,
  thumbnail: TabThumbnailEntry?,
  isActive: Boolean,
) {
  val shape = RoundedCornerShape(8.dp)
  val bmp = thumbnail?.bitmap
  when {
    thumbnail?.status == TabThumbnailStatus.AVAILABLE && bmp != null -> {
      Image(
        bitmap = bmp.asImageBitmap(),
        contentDescription = tab.title,
        contentScale = ContentScale.Crop,
        modifier = Modifier
          .size(width = 48.dp, height = 40.dp)
          .clip(shape)
          .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f), shape)
          .testTag("tab_thumbnail_image_${tab.id}"),
      )
    }
    thumbnail?.status == TabThumbnailStatus.SENSITIVE_REDACTED -> {
      Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
          .size(width = 48.dp, height = 40.dp)
          .clip(shape)
          .background(MaterialTheme.colorScheme.secondaryContainer)
          .testTag("tab_thumbnail_redacted_${tab.id}"),
      ) {
        Icon(
          imageVector = Icons.Rounded.Shield,
          contentDescription = stringResource(R.string.tabs_thumbnail_redacted),
          tint = MaterialTheme.colorScheme.onSecondaryContainer,
          modifier = Modifier.size(20.dp),
        )
      }
    }
    else -> {
      Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
          .size(width = 48.dp, height = 40.dp)
          .clip(shape)
          .background(MaterialTheme.colorScheme.surfaceContainerHighest),
      ) {
        Icon(
          imageVector = when {
            tab.isSuspended -> Icons.Rounded.Bedtime
            tab.isHomePage -> Icons.Rounded.Home
            else -> Icons.Rounded.Language
          },
          contentDescription = null,
          tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(20.dp),
        )
      }
    }
  }
}

@Composable
internal fun StatusPill(
  text: String,
  containerColor: Color,
  contentColor: Color,
) {
  Surface(shape = RoundedCornerShape(6.dp), color = containerColor) {
    Text(
      text = text,
      style = MaterialTheme.typography.labelSmall,
      color = contentColor,
      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
    )
  }
}

@Composable
internal fun RecentlyClosedTabsSection(
  entries: List<RecentlyClosedTab>,
  isExpanded: Boolean,
  onToggleExpanded: () -> Unit,
  onRestore: (String) -> Unit,
  onClearAll: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    modifier = Modifier
      .fillMaxWidth()
      .padding(top = 6.dp)
      .testTag("recently_closed_section"),
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier
            .weight(1f)
            .clickable(onClick = onToggleExpanded),
        ) {
          Icon(Icons.Rounded.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
          Text(
            text = "${stringResource(R.string.tabs_recently_closed_title)} (${entries.size})",
            style = MaterialTheme.typography.titleSmall,
          )
          Icon(
            imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = null,
          )
        }
        TextButton(
          onClick = onClearAll,
          modifier = Modifier.testTag("clear_recently_closed_button"),
        ) {
          Text(stringResource(R.string.tabs_clear_recently_closed))
        }
      }

      AnimatedVisibility(visible = isExpanded) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          entries.forEach { entry ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = entry.title.ifBlank { UrlNormalizer.extractHost(entry.sanitizedUrl) },
                  style = MaterialTheme.typography.bodyMedium,
                  fontWeight = FontWeight.Medium,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                Text(
                  text = entry.sanitizedUrl,
                  style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              OutlinedButton(
                onClick = { onRestore(entry.id) },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("restore_closed_tab_${entry.id}"),
              ) {
                Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.tabs_restore_closed_action))
              }
            }
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TabGroupEditorDialog(
  existingGroup: TabGroup?,
  onDismiss: () -> Unit,
  onSave: (String, Long) -> Unit,
) {
  var name by remember(existingGroup) { mutableStateOf(existingGroup?.name.orEmpty()) }
  var selectedColor by remember(existingGroup) {
    mutableLongStateOf(existingGroup?.colorArgb ?: TabGroupPalette.DEFAULT_COLOR_ARGB)
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      shape = AlertDialogDefaults.shape,
      color = AlertDialogDefaults.containerColor,
      tonalElevation = AlertDialogDefaults.TonalElevation,
      modifier = Modifier
        .fillMaxWidth(0.9f)
        .widthIn(min = 280.dp, max = 420.dp)
        .testTag("tab_group_dialog"),
    ) {
      Column(
        modifier = Modifier.padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        Text(
          text = stringResource(
            if (existingGroup == null) R.string.tabs_new_group else R.string.tabs_edit_group,
          ),
          style = MaterialTheme.typography.headlineSmall,
          color = AlertDialogDefaults.titleContentColor,
        )
        OutlinedTextField(
          value = name,
          onValueChange = { name = it },
          singleLine = true,
          label = { Text(stringResource(R.string.tabs_group_name_label)) },
          modifier = Modifier
            .fillMaxWidth()
            .testTag("tab_group_name_input"),
        )
        Text(
          text = stringResource(R.string.tabs_group_color_label),
          style = MaterialTheme.typography.labelLarge,
          color = AlertDialogDefaults.textContentColor,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          TabGroupPalette.colors.forEachIndexed { idx, argb ->
            val isSelected = selectedColor == argb
            Box(
              contentAlignment = Alignment.Center,
              modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(Color(argb))
                .border(
                  width = if (isSelected) 3.dp else 1.dp,
                  color = if (isSelected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                  shape = CircleShape,
                )
                .clickable { selectedColor = argb }
                .testTag("tab_group_color_$idx"),
            ) {
              if (isSelected) {
                Icon(
                  imageVector = Icons.Rounded.Check,
                  contentDescription = null,
                  tint = Color.White,
                  modifier = Modifier.size(18.dp),
                )
              }
            }
          }
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
          TextButton(onClick = onDismiss) {
            Text(stringResource(R.string.profiles_cancel))
          }
          Button(
            onClick = { onSave(name.trim(), selectedColor) },
            enabled = name.trim().isNotEmpty(),
            modifier = Modifier.testTag("tab_group_save_button"),
          ) {
            Text(
              stringResource(
                if (existingGroup == null) R.string.tabs_group_create_action else R.string.tabs_group_save_action,
              ),
            )
          }
        }
      }
    }
  }
}

@Composable
internal fun TabGroupPickerDialog(
  groups: List<TabGroup>,
  currentGroupId: String?,
  onSelectGroup: (String?) -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.tabs_action_assign_group)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (currentGroupId != null) {
          OutlinedButton(
            onClick = { onSelectGroup(null) },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("assign_group_none"),
          ) {
            Text(stringResource(R.string.tabs_action_remove_group))
          }
        }
        groups.forEach { group ->
          OutlinedButton(
            onClick = { onSelectGroup(group.id) },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("assign_group_${group.id}"),
          ) {
            Box(
              modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(Color(group.colorArgb)),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(group.name, modifier = Modifier.weight(1f))
            if (group.id == currentGroupId) {
              Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
            }
          }
        }
        if (groups.isEmpty()) {
          Text(
            text = stringResource(R.string.tabs_empty_filtered),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(R.string.profiles_cancel))
      }
    },
    modifier = Modifier.testTag("tab_group_picker_dialog"),
  )
}

@Composable
fun SessionRestoreBanner(
  tabCount: Int,
  profileName: String,
  onRestore: () -> Unit,
  onStartFresh: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    color = MaterialTheme.colorScheme.primaryContainer,
    modifier = modifier
      .fillMaxWidth()
      .testTag("session_restore_banner"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(Icons.Rounded.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.session_restore_prompt_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
          )
          Text(
            text = "$profileName • $tabCount previous tabs ready to restore (no cookies or passwords stored)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
          )
        }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
          onClick = onRestore,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("restore_session_button"),
        ) {
          Text(stringResource(R.string.session_restore_action))
        }
        OutlinedButton(
          onClick = onStartFresh,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("start_fresh_session_button"),
        ) {
          Text(stringResource(R.string.session_start_fresh_action))
        }
      }
    }
  }
}

@Composable
fun ProtectedTabCloseDialog(
  tabTitle: String,
  reasons: List<String>,
  onConfirmClose: () -> Unit,
  onKeepTab: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onKeepTab,
    title = { Text(stringResource(R.string.tab_close_confirm_title)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          text = "\"$tabTitle\" has active tasks or unsaved work:",
          style = MaterialTheme.typography.bodyMedium,
        )
        reasons.forEach { reason ->
          Text(
            text = "• $reason",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = onConfirmClose,
        colors = ButtonDefaults.buttonColors(
          containerColor = MaterialTheme.colorScheme.error,
          contentColor = MaterialTheme.colorScheme.onError,
        ),
        modifier = Modifier.testTag("confirm_close_protected_tab_button"),
      ) {
        Text(stringResource(R.string.tab_close_confirm_action))
      }
    },
    dismissButton = {
      TextButton(
        onClick = onKeepTab,
        modifier = Modifier.testTag("cancel_close_protected_tab_button"),
      ) {
        Text(stringResource(R.string.tab_close_cancel_action))
      }
    },
    modifier = Modifier.testTag("confirm_close_protected_tab_dialog"),
  )
}
