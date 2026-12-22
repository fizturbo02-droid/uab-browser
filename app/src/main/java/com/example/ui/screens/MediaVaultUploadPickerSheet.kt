package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.viewmodel.MediaVaultUiState
import com.uab.browser.MediaVaultRules
import com.uab.browser.PendingFileUploadRequest
import com.uab.storage.entities.MediaVaultEntity
import com.uab.storage.entities.MediaVaultItemEntity
import com.uab.storage.entities.VaultSourceType

/**
 * Intercepts WebView `<input type="file">` requests with curated Upload Vaults.
 *
 * IMPORTANT: Quick-import `StartActivityForResult` launchers and `rememberSaveable` pending vault
 * IDs MUST be registered in the parent host (`BrowserNativeDialogsHost`), NOT inside this sheet,
 * so the picker result is never dropped if the sheet recomposes or closes during picking.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaVaultUploadPickerSheet(
  pendingRequest: PendingFileUploadRequest,
  vaultUiState: MediaVaultUiState,
  onSelectVaultFiles: (MediaVaultEntity, List<MediaVaultItemEntity>) -> Unit,
  onQuickAddPhotos: (vaultId: String) -> Unit,
  onQuickAddFiles: (vaultId: String) -> Unit,
  onRefreshSafVault: (MediaVaultEntity) -> Unit,
  onUsePhoneFiles: () -> Unit,
  onOpenManageVaults: () -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val visibleVaults = remember(vaultUiState.vaults, vaultUiState.activeProfileId) {
    vaultUiState.visibleVaultsForActiveProfile()
  }
  val preferredVault = remember(visibleVaults, pendingRequest.origin, vaultUiState.activeProfileId) {
    MediaVaultRules.resolvePreferredVault(
      origin = pendingRequest.origin,
      profileId = vaultUiState.activeProfileId,
      vaults = visibleVaults,
    )
  }

  var activeVaultId by remember(pendingRequest.requestId) {
    mutableStateOf(preferredVault?.id)
  }
  LaunchedEffect(visibleVaults) {
    if (activeVaultId == null || visibleVaults.none { it.id == activeVaultId }) {
      activeVaultId = preferredVault?.id ?: visibleVaults.firstOrNull()?.id
    }
  }

  val selectedVault = visibleVaults.firstOrNull { it.id == activeVaultId }
  LaunchedEffect(selectedVault?.id) {
    if (selectedVault != null && MediaVaultRules.isSafTreeVault(selectedVault)) {
      onRefreshSafVault(selectedVault)
    }
  }

  var filterByAcceptType by remember(pendingRequest.requestId) { mutableStateOf(true) }
  val selectedItemIds = remember(pendingRequest.requestId, selectedVault?.id) { mutableStateListOf<String>() }
  val maxSelectCount = if (pendingRequest.allowMultiple) MediaVaultRules.MAX_AUTOMATION_UPLOAD_FILES else 1
  val normalizedAccepts = remember(pendingRequest.rawAcceptTypes) {
    MediaVaultRules.normalizeRawAcceptList(pendingRequest.rawAcceptTypes)
  }
  val hasAcceptFilter = normalizedAccepts.isNotEmpty() && normalizedAccepts.none { it == "*/*" || it == "*" }

  val allItems = selectedVault?.let { vaultUiState.itemsForVault(it.id) }.orEmpty()
  val displayItems = remember(allItems, filterByAcceptType, normalizedAccepts) {
    if (!filterByAcceptType || !hasAcceptFilter) {
      allItems
    } else {
      allItems.filter { MediaVaultRules.matchesAcceptRestrictions(it.displayName, it.mimeType, normalizedAccepts) }
    }
  }

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    modifier = Modifier.testTag("vault_upload_picker_sheet"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp)
        .padding(bottom = 24.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.vault_picker_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
          )
          Text(
            text = buildString {
              append(pendingRequest.origin)
              if (pendingRequest.allowMultiple) append(" • Multi-select (up to $maxSelectCount)")
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        TextButton(
          onClick = onOpenManageVaults,
          modifier = Modifier.testTag("vault_picker_manage_button"),
        ) {
          Text(stringResource(R.string.vault_picker_manage))
        }
      }

      if (vaultUiState.isImporting) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
      }
      if (!vaultUiState.errorMessage.isNullOrBlank()) {
        Surface(
          color = MaterialTheme.colorScheme.errorContainer,
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = vaultUiState.errorMessage.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(8.dp),
          )
        }
      } else if (!vaultUiState.statusMessage.isNullOrBlank()) {
        Surface(
          color = MaterialTheme.colorScheme.secondaryContainer,
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = vaultUiState.statusMessage.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(8.dp),
          )
        }
      }

      if (visibleVaults.isEmpty()) {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = stringResource(R.string.vault_picker_no_vaults_title),
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
            )
            Text(
              text = stringResource(R.string.vault_picker_no_vaults_desc),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Button(
                onClick = onOpenManageVaults,
                modifier = Modifier.minimumInteractiveComponentSize(),
              ) {
                Text(stringResource(R.string.vaults_new_vault))
              }
              OutlinedButton(
                onClick = onUsePhoneFiles,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("vault_picker_phone_files_empty_button"),
              ) {
                Icon(Icons.Rounded.Smartphone, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.vault_picker_phone_files))
              }
            }
          }
        }
      } else {
        // Vault selector chips
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          visibleVaults.forEach { vault ->
            val isSelected = vault.id == selectedVault?.id
            val isAutoMatched = vault.id == preferredVault?.id
            FilterChip(
              selected = isSelected,
              onClick = { activeVaultId = vault.id },
              leadingIcon = {
                Icon(
                  imageVector = when {
                    isAutoMatched -> Icons.Rounded.Star
                    vault.sourceType == VaultSourceType.SAF_TREE -> Icons.Rounded.FolderOpen
                    else -> Icons.Rounded.Folder
                  },
                  contentDescription = null,
                  modifier = Modifier.size(16.dp),
                )
              },
              label = {
                Text(
                  text = if (isAutoMatched) "${vault.name} • Auto" else vault.name,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              },
              modifier = Modifier.testTag("vault_picker_vault_chip_${vault.id}"),
            )
          }
        }

        // Quick actions row: Add Photos, Add Files, Type filter toggle
        if (selectedVault != null) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            FilterChip(
              selected = false,
              onClick = { onQuickAddPhotos(selectedVault.id) },
              leadingIcon = { Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp)) },
              label = { Text(stringResource(R.string.vaults_add_photos)) },
              modifier = Modifier.testTag("vault_picker_quick_photos_button"),
            )
            FilterChip(
              selected = false,
              onClick = { onQuickAddFiles(selectedVault.id) },
              leadingIcon = { Icon(Icons.Rounded.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp)) },
              label = { Text(stringResource(R.string.vaults_add_files)) },
              modifier = Modifier.testTag("vault_picker_quick_files_button"),
            )
            if (hasAcceptFilter) {
              FilterChip(
                selected = filterByAcceptType,
                onClick = { filterByAcceptType = !filterByAcceptType },
                label = { Text(stringResource(R.string.vault_picker_filter_compatible)) },
                modifier = Modifier.testTag("vault_picker_type_filter_chip"),
              )
            }
          }
        }

        // Vault files list
        if (displayItems.isEmpty()) {
          Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text = if (allItems.isEmpty()) {
                stringResource(R.string.vault_picker_empty_vault)
              } else {
                stringResource(R.string.vault_picker_no_matching_files)
              },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(14.dp),
            )
          }
        } else {
          LazyColumn(
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(max = 280.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            items(displayItems, key = { it.id }) { item ->
              val isSelected = item.id in selectedItemIds
              val icon = when {
                item.mimeType.startsWith("image/") -> Icons.Rounded.Image
                item.mimeType.startsWith("video/") -> Icons.Rounded.VideoFile
                else -> Icons.Rounded.Description
              }
              Card(
                onClick = {
                  if (!pendingRequest.allowMultiple) {
                    if (selectedVault != null) {
                      onSelectVaultFiles(selectedVault, listOf(item))
                    }
                  } else {
                    if (isSelected) {
                      selectedItemIds.remove(item.id)
                    } else if (selectedItemIds.size < maxSelectCount) {
                      selectedItemIds.add(item.id)
                    }
                  }
                },
                colors = CardDefaults.cardColors(
                  containerColor = if (isSelected) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                  } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                  },
                ),
                border = BorderStroke(
                  width = if (isSelected) 1.5.dp else 1.dp,
                  color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                ),
                modifier = Modifier
                  .fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .testTag("vault_picker_item_${item.id}"),
              ) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                  Icon(
                    imageVector = if (isSelected) Icons.Rounded.CheckCircle else icon,
                    contentDescription = null,
                    tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = item.displayName,
                      style = MaterialTheme.typography.bodyMedium,
                      fontWeight = FontWeight.Medium,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                      text = "${item.mimeType} • ${MediaVaultRules.formatFileSize(item.sizeBytes)}",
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

      // Bottom action bar: Phone Files fallback + Upload Selected (multi-select)
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        OutlinedButton(
          onClick = onUsePhoneFiles,
          modifier = Modifier
            .weight(1f)
            .minimumInteractiveComponentSize()
            .testTag("vault_picker_phone_files_button"),
        ) {
          Icon(Icons.Rounded.Smartphone, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(6.dp))
          Text(stringResource(R.string.vault_picker_phone_files), maxLines = 1)
        }
        if (pendingRequest.allowMultiple && selectedVault != null) {
          Button(
            onClick = {
              val chosen = displayItems.filter { it.id in selectedItemIds }
              if (chosen.isNotEmpty()) {
                onSelectVaultFiles(selectedVault, chosen)
              }
            },
            enabled = selectedItemIds.isNotEmpty(),
            modifier = Modifier
              .weight(1f)
              .minimumInteractiveComponentSize()
              .testTag("vault_picker_upload_selected_button"),
          ) {
            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
              text = stringResource(R.string.vault_picker_upload_count_fmt, selectedItemIds.size),
              maxLines = 1,
            )
          }
        }
      }
    }
  }
}
