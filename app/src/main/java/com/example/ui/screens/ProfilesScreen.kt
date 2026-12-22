package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.components.ProfileAvatarBadge
import com.example.ui.components.toImageVector
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.ProfilesViewModel
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileAvatarIcon
import com.uab.profiles.ProfileAvatarPalette
import com.uab.profiles.ProfileCompatibilityState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ProfilesScreen(
  viewModel: ProfilesViewModel,
  onOpenProfileHistory: ((String) -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val isSupported = uiState.compatibilityStatus.multiProfileSupported

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .testTag("profiles_screen"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    item {
      Row(
        modifier = Modifier
          .widthIn(max = 720.dp)
          .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = stringResource(R.string.profiles_title),
          style = MaterialTheme.typography.headlineMedium,
          color = MaterialTheme.colorScheme.onBackground,
        )
        Button(
          onClick = viewModel::openCreateDialog,
          enabled = isSupported,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("create_profile_button"),
        ) {
          Icon(imageVector = Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text(stringResource(R.string.profiles_new_button))
        }
      }
    }

    item {
      CompatibilityStatusBanner(
        supported = isSupported,
        description = uiState.compatibilityStatus.fallbackStrategyDescription,
        modifier = Modifier
          .widthIn(max = 720.dp)
          .fillMaxWidth(),
      )
    }

    if (!uiState.errorMessage.isNullOrBlank()) {
      item {
        FeedbackBannerCard(
          message = uiState.errorMessage!!,
          isError = true,
          onDismiss = viewModel::clearMessages,
          testTag = "profiles_error_banner",
        )
      }
    } else if (!uiState.statusMessage.isNullOrBlank()) {
      item {
        FeedbackBannerCard(
          message = uiState.statusMessage!!,
          isError = false,
          onDismiss = viewModel::clearMessages,
          testTag = "profiles_status_banner",
        )
      }
    }

    items(uiState.profiles, key = { it.id }) { profile ->
      val tabCount = uiState.tabCountsByProfile[profile.id] ?: 0
      val canActivate = !profile.isActive && (isSupported || profile.isDefault)
      ProfileCard(
        profile = profile,
        tabCount = tabCount,
        canActivate = canActivate,
        onActivate = { viewModel.requestActivateProfile(profile) },
        onOpenHistory = onOpenProfileHistory?.let { callback -> { callback(profile.id) } },
        onEdit = { viewModel.openEditDialog(profile) },
        onDelete = { viewModel.openDeleteConfirmation(profile) },
        modifier = Modifier
          .widthIn(max = 720.dp)
          .fillMaxWidth(),
      )
    }
  }

  if (uiState.isCreateDialogOpen) {
    ProfileEditorDialog(
      title = stringResource(R.string.profiles_create_title),
      confirmLabel = stringResource(R.string.profiles_create),
      initialName = "",
      initialDescription = "",
      initialColor = ProfileAvatarPalette.colors.first(),
      initialIcon = ProfileAvatarIcon.PERSON,
      errorMessage = uiState.errorMessage,
      onDismiss = viewModel::closeCreateDialog,
      onConfirm = { name, desc, color, icon ->
        viewModel.createProfile(name, desc, color, icon)
      },
      testTag = "create_profile_dialog",
    )
  }

  uiState.editingProfile?.let { profile ->
    ProfileEditorDialog(
      title = stringResource(R.string.profiles_edit_title),
      confirmLabel = stringResource(R.string.profiles_save),
      initialName = profile.profileName,
      initialDescription = profile.description,
      initialColor = profile.avatarColor,
      initialIcon = profile.avatarIcon,
      errorMessage = uiState.errorMessage,
      onDismiss = viewModel::closeEditDialog,
      onConfirm = { name, desc, color, icon ->
        viewModel.updateProfile(profile.id, name, desc, color, icon)
      },
      testTag = "edit_profile_dialog",
    )
  }

  uiState.deletingProfile?.let { profile ->
    AlertDialog(
      onDismissRequest = viewModel::closeDeleteConfirmation,
      title = { Text(stringResource(R.string.profiles_delete_title)) },
      text = {
        Text(stringResource(R.string.profiles_delete_warning, profile.profileName))
      },
      confirmButton = {
        Button(
          onClick = viewModel::confirmDeleteProfile,
          colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
          ),
          modifier = Modifier.testTag("confirm_delete_profile_button"),
        ) {
          Text(stringResource(R.string.profiles_delete_confirm))
        }
      },
      dismissButton = {
        TextButton(onClick = viewModel::closeDeleteConfirmation) {
          Text(stringResource(R.string.profiles_cancel))
        }
      },
      modifier = Modifier.testTag("confirm_delete_profile_dialog"),
    )
  }

  uiState.pendingSwitchTarget?.let { target ->
    AlertDialog(
      onDismissRequest = viewModel::cancelPendingSwitch,
      title = { Text(stringResource(R.string.profiles_switch_confirm_title)) },
      text = {
        Text(
          "${uiState.pendingSwitchReason.orEmpty()}\n\nSwitch active session to \"${target.profileName}\"?"
        )
      },
      confirmButton = {
        Button(
          onClick = viewModel::confirmPendingSwitch,
          modifier = Modifier.testTag("confirm_profile_switch_button"),
        ) {
          Text(stringResource(R.string.profiles_switch_confirm_action))
        }
      },
      dismissButton = {
        TextButton(onClick = viewModel::cancelPendingSwitch) {
          Text(stringResource(R.string.profiles_cancel))
        }
      },
      modifier = Modifier.testTag("profile_switch_confirm_dialog"),
    )
  }
}

@Composable
private fun CompatibilityStatusBanner(
  supported: Boolean,
  description: String,
  modifier: Modifier = Modifier,
) {
  Card(
    colors = CardDefaults.cardColors(
      containerColor = if (supported) {
        MaterialTheme.colorScheme.secondaryContainer
      } else {
        MaterialTheme.colorScheme.errorContainer
      }
    ),
    modifier = modifier.testTag("profiles_compatibility_banner"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Icon(
        imageVector = if (supported) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
        contentDescription = null,
        tint = if (supported) {
          MaterialTheme.colorScheme.onSecondaryContainer
        } else {
          MaterialTheme.colorScheme.onErrorContainer
        },
      )
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = stringResource(
            if (supported) {
              R.string.profiles_compat_supported_title
            } else {
              R.string.profiles_compat_unsupported_title
            }
          ),
          style = MaterialTheme.typography.titleSmall,
          color = if (supported) {
            MaterialTheme.colorScheme.onSecondaryContainer
          } else {
            MaterialTheme.colorScheme.onErrorContainer
          },
        )
        Text(
          text = description,
          style = MaterialTheme.typography.bodySmall,
          color = if (supported) {
            MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
          } else {
            MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.9f)
          },
        )
      }
    }
  }
}

@Composable
private fun FeedbackBannerCard(
  message: String,
  isError: Boolean,
  onDismiss: () -> Unit,
  testTag: String,
) {
  Card(
    colors = CardDefaults.cardColors(
      containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
      } else {
        MaterialTheme.colorScheme.primaryContainer
      }
    ),
    modifier = Modifier
      .widthIn(max = 720.dp)
      .fillMaxWidth()
      .testTag(testTag),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = if (isError) {
          MaterialTheme.colorScheme.onErrorContainer
        } else {
          MaterialTheme.colorScheme.onPrimaryContainer
        },
        modifier = Modifier.weight(1f),
      )
      TextButton(onClick = onDismiss) {
        Text("OK")
      }
    }
  }
}

@Composable
private fun ProfileCard(
  profile: BrowserProfile,
  tabCount: Int,
  canActivate: Boolean,
  onActivate: () -> Unit,
  onOpenHistory: (() -> Unit)? = null,
  onEdit: () -> Unit,
  onDelete: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val lastUsedFormatted = remember(profile.lastUsedAt) {
    SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(profile.lastUsedAt))
  }

  Card(
    colors = CardDefaults.cardColors(
      containerColor = if (profile.isActive) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
      } else {
        MaterialTheme.colorScheme.surface
      }
    ),
    border = BorderStroke(
      width = if (profile.isActive) 1.5.dp else 1.dp,
      color = if (profile.isActive) {
        MaterialTheme.colorScheme.primary
      } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)
      },
    ),
    modifier = modifier.testTag("profile_card_${profile.id}"),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        ProfileAvatarBadge(
          colorHex = profile.avatarColor,
          icon = profile.avatarIcon,
          size = 46.dp,
        )

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Surface(
              shape = RoundedCornerShape(6.dp),
              color = MaterialTheme.colorScheme.secondaryContainer,
              modifier = Modifier.testTag("profile_number_badge_${profile.profileNumber}"),
            ) {
              Text(
                text = stringResource(R.string.profile_number_badge_fmt, profile.profileNumber),
                style = MaterialTheme.typography.labelSmall.copy(
                  fontFamily = JetBrainsMonoFontFamily,
                  fontWeight = FontWeight.Bold,
                ),
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
              )
            }
            Text(
              text = profile.profileName,
              style = MaterialTheme.typography.titleMedium,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f, fill = false),
            )
            if (profile.isActive) {
              Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.primary,
              ) {
                Text(
                  text = stringResource(R.string.profiles_active_badge),
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onPrimary,
                  modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
              }
            }
            if (profile.isDefault) {
              Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
              ) {
                Text(
                  text = stringResource(R.string.profiles_default_badge),
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
              }
            }
          }

          if (profile.description.isNotBlank()) {
            Text(
              text = profile.description,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }

          Text(
            text = "Key: ${profile.profileKey}",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
          Text(
            text = "$tabCount ${if (tabCount == 1) "tab" else "tabs"}",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          )
        }

        Surface(
          shape = RoundedCornerShape(8.dp),
          color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
          Text(
            text = "${profile.sessionStatus.name} • $lastUsedFormatted",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          )
        }

        if (profile.compatibilityStatus == ProfileCompatibilityState.SINGLE_PROFILE_FALLBACK) {
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.errorContainer,
          ) {
            Text(
              text = "Fallback",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
          }
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
      ) {

        if (onOpenHistory != null) {
          IconButton(
            onClick = onOpenHistory,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("history_profile_${profile.id}"),
          ) {
            Icon(
              imageVector = Icons.Rounded.History,
              contentDescription = stringResource(R.string.profiles_history_cd),
            )
          }
        }

        IconButton(
          onClick = onEdit,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("edit_profile_${profile.id}"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Edit,
            contentDescription = stringResource(R.string.profiles_edit_cd),
          )
        }

        if (!profile.isDefault) {
          IconButton(
            onClick = onDelete,
            enabled = !profile.isActive,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("delete_profile_${profile.id}"),
          ) {
            Icon(
              imageVector = Icons.Rounded.DeleteOutline,
              contentDescription = stringResource(R.string.profiles_delete_cd),
              tint = if (!profile.isActive) {
                MaterialTheme.colorScheme.error
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
              },
            )
          }
        } else {
          Icon(
            imageVector = Icons.Rounded.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.padding(horizontal = 12.dp).size(18.dp),
          )
        }

        Spacer(modifier = Modifier.width(8.dp))

        if (!profile.isActive) {
          FilledTonalButton(
            onClick = onActivate,
            enabled = canActivate,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("activate_profile_${profile.id}"),
          ) {
            Text(stringResource(R.string.profiles_activate))
          }
        } else {
          OutlinedButton(
            onClick = {},
            enabled = false,
            modifier = Modifier.minimumInteractiveComponentSize(),
          ) {
            Icon(imageVector = Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.profiles_active_badge))
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileEditorDialog(
  title: String,
  confirmLabel: String,
  initialName: String,
  initialDescription: String,
  initialColor: Long,
  initialIcon: ProfileAvatarIcon,
  errorMessage: String?,
  onDismiss: () -> Unit,
  onConfirm: (String, String, Long, ProfileAvatarIcon) -> Unit,
  testTag: String,
) {
  var name by remember(initialName) { mutableStateOf(initialName) }
  var description by remember(initialDescription) { mutableStateOf(initialDescription) }
  var selectedColor by remember(initialColor) { mutableLongStateOf(initialColor) }
  var selectedIcon by remember(initialIcon) { mutableStateOf(initialIcon) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
          value = name,
          onValueChange = { name = it },
          label = { Text(stringResource(R.string.profiles_name_label)) },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("profile_name_input"),
        )

        OutlinedTextField(
          value = description,
          onValueChange = { description = it },
          label = { Text(stringResource(R.string.profiles_desc_label)) },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("profile_description_input"),
        )

        Text(
          text = stringResource(R.string.profiles_avatar_color_label),
          style = MaterialTheme.typography.labelLarge,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          ProfileAvatarPalette.colors.forEach { colorHex ->
            val selected = colorHex == selectedColor
            Box(
              modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(Color(colorHex))
                .border(
                  width = if (selected) 3.dp else 1.dp,
                  color = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                  shape = CircleShape,
                )
                .clickable { selectedColor = colorHex },
              contentAlignment = Alignment.Center,
            ) {
              if (selected) {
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

        Text(
          text = stringResource(R.string.profiles_avatar_icon_label),
          style = MaterialTheme.typography.labelLarge,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          ProfileAvatarIcon.entries.forEach { icon ->
            val selected = icon == selectedIcon
            Surface(
              onClick = { selectedIcon = icon },
              shape = CircleShape,
              color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
              border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
              modifier = Modifier.size(42.dp),
            ) {
              Box(contentAlignment = Alignment.Center) {
                Icon(
                  imageVector = icon.toImageVector(),
                  contentDescription = icon.displayName,
                  tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.size(20.dp),
                )
              }
            }
          }
        }

        if (!errorMessage.isNullOrBlank()) {
          Text(
            text = errorMessage,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onConfirm(name, description, selectedColor, selectedIcon) },
        enabled = name.isNotBlank(),
        modifier = Modifier.testTag("profile_dialog_confirm_button"),
      ) {
        Text(confirmLabel)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(R.string.profiles_cancel))
      }
    },
    modifier = Modifier.testTag(testTag),
  )
}
