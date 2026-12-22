package com.example.ui.screens

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.MediaVaultUiState
import com.example.viewmodel.MediaVaultViewModel
import com.uab.browser.MediaVaultRules
import com.uab.profiles.BrowserProfile
import com.uab.storage.entities.MediaVaultEntity
import com.uab.storage.entities.MediaVaultItemEntity
import com.uab.storage.entities.VaultSourceType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaVaultsScreen(
  viewModel: MediaVaultViewModel,
  onNavigateBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()

  var selectedVaultId by rememberSaveable { mutableStateOf<String?>(null) }
  var pendingImportVaultId by rememberSaveable { mutableStateOf<String?>(null) }
  var showCreateDialog by remember { mutableStateOf(false) }
  var showLinkFolderDialog by remember { mutableStateOf(false) }
  var editingVault by remember { mutableStateOf<MediaVaultEntity?>(null) }
  var pendingDeleteVault by remember { mutableStateOf<MediaVaultEntity?>(null) }
  var pendingLinkDraft by remember { mutableStateOf<VaultFormDraft?>(null) }

  BackHandler { onNavigateBack() }

  // Ensure a valid vault is selected whenever the list updates.
  LaunchedEffect(uiState.vaults) {
    val current = selectedVaultId
    if (current == null || uiState.vaults.none { it.id == current }) {
      selectedVaultId = uiState.vaults.firstOrNull()?.id
    }
  }

  val selectedVault = uiState.vaults.firstOrNull { it.id == selectedVaultId }

  // Automatically refresh SAF folder listing when selecting a SAF_TREE vault.
  LaunchedEffect(selectedVault?.id, selectedVault?.treeUri) {
    if (selectedVault != null && MediaVaultRules.isSafTreeVault(selectedVault)) {
      viewModel.refreshSafVault(selectedVault)
    }
  }

  val importPickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.StartActivityForResult(),
  ) { result ->
    val targetVaultId = pendingImportVaultId ?: selectedVaultId
    pendingImportVaultId = null
    if (result.resultCode != Activity.RESULT_OK) {
      return@rememberLauncherForActivityResult
    }
    val uris = VaultPickerHelpers.extractPickedUris(result.data)
    if (uris.isEmpty()) {
      viewModel.reportError(VaultPickerHelpers.buildEmptySelectionDiagnostic(result.resultCode, result.data))
      return@rememberLauncherForActivityResult
    }
    if (targetVaultId.isNullOrBlank()) {
      viewModel.reportError("No vault selected. Create or select a vault first.")
      return@rememberLauncherForActivityResult
    }
    VaultPickerHelpers.takePersistableReadIfGranted(context, result.data, uris)
    viewModel.importFilesIntoVault(vaultId = targetVaultId, uris = uris)
  }

  val linkFolderLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocumentTree(),
  ) { treeUri ->
    val draft = pendingLinkDraft
    pendingLinkDraft = null
    if (treeUri == null || draft == null) return@rememberLauncherForActivityResult
    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    runCatching { context.contentResolver.takePersistableUriPermission(treeUri, flags) }
    viewModel.linkSafTreeVault(
      name = draft.name,
      treeUri = treeUri,
      profileId = draft.profileId,
      defaultDomainPattern = draft.domainPattern,
      isDefault = draft.isDefault,
      onCreated = { created -> selectedVaultId = created.id },
    )
  }

  val launchPhotosForVault: (String) -> Unit = { vaultId ->
    pendingImportVaultId = vaultId
    VaultPickerHelpers.launchPhotoPicker(
      context = context,
      launcher = importPickerLauncher,
      onError = { err ->
        pendingImportVaultId = null
        viewModel.reportError(err)
      },
    )
  }

  val launchFilesForVault: (String) -> Unit = { vaultId ->
    pendingImportVaultId = vaultId
    VaultPickerHelpers.launchFilePicker(
      launcher = importPickerLauncher,
      onError = { err ->
        pendingImportVaultId = null
        viewModel.reportError(err)
      },
    )
  }

  Scaffold(
    modifier = modifier
      .fillMaxSize()
      .testTag("media_vaults_screen"),
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = stringResource(R.string.vaults_title),
              style = MaterialTheme.typography.titleLarge,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              text = stringResource(R.string.vaults_subtitle),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onNavigateBack,
            modifier = Modifier.testTag("vaults_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = stringResource(R.string.vaults_back_cd),
            )
          }
        },
        actions = {
          IconButton(
            onClick = { showLinkFolderDialog = true },
            modifier = Modifier.testTag("vaults_link_folder_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.FolderOpen,
              contentDescription = stringResource(R.string.vaults_link_folder),
            )
          }
          IconButton(
            onClick = { showCreateDialog = true },
            modifier = Modifier.testTag("vaults_create_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.CreateNewFolder,
              contentDescription = stringResource(R.string.vaults_new_vault),
            )
          }
        },
      )
    },
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .background(MaterialTheme.colorScheme.background),
    ) {
      // Pinned status / progress / error banner above scrollable content so feedback is always visible.
      if (uiState.isImporting) {
        LinearProgressIndicator(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("vaults_importing_indicator"),
        )
      }
      AnimatedVisibility(visible = !uiState.errorMessage.isNullOrBlank()) {
        Surface(
          color = MaterialTheme.colorScheme.errorContainer,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("vaults_error_banner"),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = uiState.errorMessage.orEmpty(),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.weight(1f),
            )
            IconButton(
              onClick = viewModel::clearMessages,
              modifier = Modifier.testTag("vaults_dismiss_error_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.action_dismiss),
                tint = MaterialTheme.colorScheme.onErrorContainer,
              )
            }
          }
        }
      }
      AnimatedVisibility(visible = !uiState.statusMessage.isNullOrBlank() && uiState.errorMessage.isNullOrBlank()) {
        Surface(
          color = MaterialTheme.colorScheme.secondaryContainer,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("vaults_status_banner"),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = uiState.statusMessage.orEmpty(),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSecondaryContainer,
              modifier = Modifier.weight(1f),
            )
            IconButton(
              onClick = viewModel::clearMessages,
              modifier = Modifier.testTag("vaults_dismiss_status_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.action_dismiss),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
              )
            }
          }
        }
      }

      if (uiState.vaults.isEmpty()) {
        EmptyVaultsState(
          onCreateVault = { showCreateDialog = true },
          onLinkFolder = { showLinkFolderDialog = true },
          modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        )
      } else {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
          val isWide = maxWidth >= 720.dp
          if (isWide) {
            Row(
              modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
              horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
              VaultListPane(
                vaults = uiState.vaults,
                uiState = uiState,
                selectedVaultId = selectedVault?.id,
                onSelectVault = { selectedVaultId = it },
                onCreateVault = { showCreateDialog = true },
                onLinkFolder = { showLinkFolderDialog = true },
                modifier = Modifier
                  .width(290.dp)
                  .fillMaxSize(),
              )
              if (selectedVault != null) {
                VaultDetailPane(
                  vault = selectedVault,
                  items = uiState.itemsForVault(selectedVault.id),
                  safError = uiState.safErrorsByVaultId[selectedVault.id],
                  profiles = uiState.profiles,
                  isImporting = uiState.isImporting,
                  onAddPhotos = { launchPhotosForVault(selectedVault.id) },
                  onAddFiles = { launchFilesForVault(selectedVault.id) },
                  onRefreshSaf = { viewModel.refreshSafVault(selectedVault) },
                  onEditVault = { editingVault = selectedVault },
                  onSetDefault = { viewModel.setDefaultVault(selectedVault.id) },
                  onDeleteVault = { pendingDeleteVault = selectedVault },
                  onDeleteItem = { item -> viewModel.deleteVaultItem(selectedVault, item) },
                  modifier = Modifier
                    .weight(1f)
                    .fillMaxSize(),
                )
              }
            }
          } else {
            LazyColumn(
              modifier = Modifier.fillMaxSize(),
              contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
              verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              item {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  uiState.vaults.forEach { vault ->
                    val isSelected = vault.id == selectedVault?.id
                    val count = uiState.itemsForVault(vault.id).size
                    FilterChip(
                      selected = isSelected,
                      onClick = { selectedVaultId = vault.id },
                      leadingIcon = {
                        Icon(
                          imageVector = when {
                            vault.isDefault -> Icons.Rounded.Star
                            vault.sourceType == VaultSourceType.SAF_TREE -> Icons.Rounded.FolderOpen
                            vault.profileId == null -> Icons.Rounded.FolderShared
                            else -> Icons.Rounded.Folder
                          },
                          contentDescription = null,
                          modifier = Modifier.size(16.dp),
                        )
                      },
                      label = {
                        Text(
                          text = "${vault.name} ($count)",
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                        )
                      },
                      modifier = Modifier.testTag("vault_chip_${vault.id}"),
                    )
                  }
                }
              }

              if (selectedVault != null) {
                item {
                  VaultHeaderCard(
                    vault = selectedVault,
                    itemCount = uiState.itemsForVault(selectedVault.id).size,
                    profiles = uiState.profiles,
                    isImporting = uiState.isImporting,
                    safError = uiState.safErrorsByVaultId[selectedVault.id],
                    onAddPhotos = { launchPhotosForVault(selectedVault.id) },
                    onAddFiles = { launchFilesForVault(selectedVault.id) },
                    onRefreshSaf = { viewModel.refreshSafVault(selectedVault) },
                    onEditVault = { editingVault = selectedVault },
                    onSetDefault = { viewModel.setDefaultVault(selectedVault.id) },
                    onDeleteVault = { pendingDeleteVault = selectedVault },
                  )
                }

                val items = uiState.itemsForVault(selectedVault.id)
                if (items.isEmpty()) {
                  item {
                    EmptyVaultItemsCard(
                      vault = selectedVault,
                      isImporting = uiState.isImporting,
                      onAddPhotos = { launchPhotosForVault(selectedVault.id) },
                      onAddFiles = { launchFilesForVault(selectedVault.id) },
                    )
                  }
                } else {
                  items(items, key = { it.id }) { item ->
                    VaultItemRowCard(
                      item = item,
                      onDelete = { viewModel.deleteVaultItem(selectedVault, item) },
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

  if (showCreateDialog) {
    VaultFormDialog(
      title = stringResource(R.string.vaults_new_vault),
      confirmLabel = stringResource(R.string.vaults_create_action),
      profiles = uiState.profiles,
      initialDraft = VaultFormDraft(
        name = "",
        profileId = uiState.activeProfileId,
        domainPattern = "",
        isDefault = uiState.vaults.isEmpty(),
      ),
      onDismiss = { showCreateDialog = false },
      onConfirm = { draft ->
        showCreateDialog = false
        viewModel.createAppVault(
          name = draft.name,
          profileId = draft.profileId,
          defaultDomainPattern = draft.domainPattern,
          isDefault = draft.isDefault,
          onCreated = { created -> selectedVaultId = created.id },
        )
      },
    )
  }

  if (showLinkFolderDialog) {
    VaultFormDialog(
      title = stringResource(R.string.vaults_link_folder),
      confirmLabel = stringResource(R.string.vaults_choose_folder_action),
      profiles = uiState.profiles,
      initialDraft = VaultFormDraft(
        name = "",
        profileId = uiState.activeProfileId,
        domainPattern = "",
        isDefault = false,
      ),
      onDismiss = { showLinkFolderDialog = false },
      onConfirm = { draft ->
        showLinkFolderDialog = false
        pendingLinkDraft = draft
        runCatching { linkFolderLauncher.launch(null) }
          .onFailure {
            pendingLinkDraft = null
            viewModel.reportError("Unable to open folder picker on this device.")
          }
      },
    )
  }

  editingVault?.let { vault ->
    VaultFormDialog(
      title = stringResource(R.string.vaults_edit_vault),
      confirmLabel = stringResource(R.string.vaults_save_action),
      profiles = uiState.profiles,
      initialDraft = VaultFormDraft(
        name = vault.name,
        profileId = vault.profileId,
        domainPattern = vault.defaultDomainPattern,
        isDefault = vault.isDefault,
      ),
      onDismiss = { editingVault = null },
      onConfirm = { draft ->
        editingVault = null
        viewModel.updateVault(
          vaultId = vault.id,
          name = draft.name,
          profileId = draft.profileId,
          defaultDomainPattern = draft.domainPattern,
          isDefault = draft.isDefault,
        )
      },
    )
  }

  pendingDeleteVault?.let { vault ->
    AlertDialog(
      onDismissRequest = { pendingDeleteVault = null },
      title = { Text(stringResource(R.string.vaults_delete_title)) },
      text = {
        val detail = if (MediaVaultRules.isAppVault(vault)) {
          stringResource(R.string.vaults_delete_app_warning, vault.name)
        } else {
          stringResource(R.string.vaults_delete_saf_warning, vault.name)
        }
        Text(detail)
      },
      confirmButton = {
        Button(
          onClick = {
            pendingDeleteVault = null
            viewModel.deleteVault(vault.id)
          },
          modifier = Modifier.testTag("vault_confirm_delete_button"),
        ) {
          Text(stringResource(R.string.vaults_delete_action))
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingDeleteVault = null }) {
          Text(stringResource(R.string.profiles_cancel))
        }
      },
    )
  }
}

@Composable
private fun VaultListPane(
  vaults: List<MediaVaultEntity>,
  uiState: MediaVaultUiState,
  selectedVaultId: String?,
  onSelectVault: (String) -> Unit,
  onCreateVault: () -> Unit,
  onLinkFolder: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier,
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(
        onClick = onCreateVault,
        modifier = Modifier
          .weight(1f)
          .minimumInteractiveComponentSize()
          .testTag("vaults_pane_create_button"),
      ) {
        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(stringResource(R.string.vaults_new_short), maxLines = 1)
      }
      OutlinedButton(
        onClick = onLinkFolder,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("vaults_pane_link_button"),
      ) {
        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
      }
    }
    LazyColumn(
      modifier = Modifier.weight(1f),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      items(vaults, key = { it.id }) { vault ->
        val selected = vault.id == selectedVaultId
        val count = uiState.itemsForVault(vault.id).size
        Card(
          onClick = { onSelectVault(vault.id) },
          colors = CardDefaults.cardColors(
            containerColor = if (selected) {
              MaterialTheme.colorScheme.secondaryContainer
            } else {
              MaterialTheme.colorScheme.surfaceContainerLow
            },
          ),
          border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
          ),
          modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag("vault_list_item_${vault.id}"),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Icon(
              imageVector = when {
                vault.sourceType == VaultSourceType.SAF_TREE -> Icons.Rounded.FolderOpen
                vault.profileId == null -> Icons.Rounded.FolderShared
                else -> Icons.Rounded.Folder
              },
              contentDescription = null,
              tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(modifier = Modifier.weight(1f)) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                Text(
                  text = vault.name,
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.SemiBold,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.weight(1f, fill = false),
                )
                if (vault.isDefault) {
                  Icon(
                    imageVector = Icons.Rounded.Star,
                    contentDescription = stringResource(R.string.vaults_default_badge),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp),
                  )
                }
              }
              Text(
                text = buildString {
                  append(if (MediaVaultRules.isAppVault(vault)) "App Vault" else "Linked Folder")
                  append(" • $count file(s)")
                  if (vault.defaultDomainPattern.isNotBlank()) {
                    append(" • ${vault.defaultDomainPattern}")
                  }
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun VaultDetailPane(
  vault: MediaVaultEntity,
  items: List<MediaVaultItemEntity>,
  safError: String?,
  profiles: List<BrowserProfile>,
  isImporting: Boolean,
  onAddPhotos: () -> Unit,
  onAddFiles: () -> Unit,
  onRefreshSaf: () -> Unit,
  onEditVault: () -> Unit,
  onSetDefault: () -> Unit,
  onDeleteVault: () -> Unit,
  onDeleteItem: (MediaVaultItemEntity) -> Unit,
  modifier: Modifier = Modifier,
) {
  LazyColumn(
    modifier = modifier,
    verticalArrangement = Arrangement.spacedBy(10.dp),
    contentPadding = PaddingValues(bottom = 24.dp),
  ) {
    item {
      VaultHeaderCard(
        vault = vault,
        itemCount = items.size,
        profiles = profiles,
        isImporting = isImporting,
        safError = safError,
        onAddPhotos = onAddPhotos,
        onAddFiles = onAddFiles,
        onRefreshSaf = onRefreshSaf,
        onEditVault = onEditVault,
        onSetDefault = onSetDefault,
        onDeleteVault = onDeleteVault,
      )
    }
    if (items.isEmpty()) {
      item {
        EmptyVaultItemsCard(
          vault = vault,
          isImporting = isImporting,
          onAddPhotos = onAddPhotos,
          onAddFiles = onAddFiles,
        )
      }
    } else {
      items(items, key = { it.id }) { item ->
        VaultItemRowCard(
          item = item,
          onDelete = { onDeleteItem(item) },
        )
      }
    }
  }
}

@Composable
private fun VaultHeaderCard(
  vault: MediaVaultEntity,
  itemCount: Int,
  profiles: List<BrowserProfile>,
  isImporting: Boolean,
  safError: String?,
  onAddPhotos: () -> Unit,
  onAddFiles: () -> Unit,
  onRefreshSaf: () -> Unit,
  onEditVault: () -> Unit,
  onSetDefault: () -> Unit,
  onDeleteVault: () -> Unit,
) {
  val scopeLabel = if (vault.profileId == null) {
    stringResource(R.string.vaults_scope_shared)
  } else {
    val p = profiles.firstOrNull { it.id == vault.profileId }
    p?.let { "Profile #${it.profileNumber} (${it.profileName})" } ?: stringResource(R.string.vaults_scope_profile)
  }

  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("vault_header_card"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = MaterialTheme.colorScheme.primaryContainer,
        ) {
          Icon(
            imageVector = if (MediaVaultRules.isAppVault(vault)) Icons.Rounded.Folder else Icons.Rounded.FolderOpen,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier
              .padding(8.dp)
              .size(20.dp),
          )
        }
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = vault.name,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = buildString {
              append(if (MediaVaultRules.isAppVault(vault)) "Private App Vault" else "Linked Folder (SAF)")
              append(" • $scopeLabel")
              append(" • $itemCount file(s)")
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          if (vault.defaultDomainPattern.isNotBlank()) {
            Text(
              text = "Auto-matches: ${vault.defaultDomainPattern}",
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFontFamily,
              color = MaterialTheme.colorScheme.primary,
            )
          }
        }
        IconButton(
          onClick = onSetDefault,
          modifier = Modifier.testTag("vault_toggle_default_button"),
        ) {
          Icon(
            imageVector = if (vault.isDefault) Icons.Rounded.Star else Icons.Rounded.StarBorder,
            contentDescription = stringResource(R.string.vaults_set_default_cd),
            tint = if (vault.isDefault) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        if (MediaVaultRules.isSafTreeVault(vault)) {
          IconButton(
            onClick = onRefreshSaf,
            modifier = Modifier.testTag("vault_refresh_saf_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Refresh,
              contentDescription = stringResource(R.string.vaults_refresh_folder_cd),
            )
          }
        }
        IconButton(
          onClick = onEditVault,
          modifier = Modifier.testTag("vault_edit_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Edit,
            contentDescription = stringResource(R.string.vaults_edit_vault),
          )
        }
        IconButton(
          onClick = onDeleteVault,
          modifier = Modifier.testTag("vault_delete_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Delete,
            contentDescription = stringResource(R.string.vaults_delete_action),
            tint = MaterialTheme.colorScheme.error,
          )
        }
      }

      if (!safError.isNullOrBlank()) {
        Surface(
          color = MaterialTheme.colorScheme.errorContainer,
          shape = RoundedCornerShape(8.dp),
        ) {
          Text(
            text = safError,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(10.dp),
          )
        }
      }

      // Both APP_VAULT and SAF_TREE support Add Photos and Add Files directly.
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Button(
          onClick = onAddPhotos,
          enabled = !isImporting,
          modifier = Modifier
            .weight(1f)
            .minimumInteractiveComponentSize()
            .testTag("vault_add_photos_button"),
        ) {
          Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(stringResource(R.string.vaults_add_photos), maxLines = 1)
        }
        OutlinedButton(
          onClick = onAddFiles,
          enabled = !isImporting,
          modifier = Modifier
            .weight(1f)
            .minimumInteractiveComponentSize()
            .testTag("vault_add_files_button"),
        ) {
          Icon(Icons.Rounded.AttachFile, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(stringResource(R.string.vaults_add_files), maxLines = 1)
        }
      }
    }
  }
}

@Composable
private fun EmptyVaultItemsCard(
  vault: MediaVaultEntity,
  isImporting: Boolean,
  onAddPhotos: () -> Unit,
  onAddFiles: () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("vault_empty_items_card"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.AddPhotoAlternate,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(36.dp),
      )
      Text(
        text = stringResource(R.string.vaults_empty_items_title, vault.name),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
      )
      Text(
        text = stringResource(R.string.vaults_empty_items_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Button(
          onClick = onAddPhotos,
          enabled = !isImporting,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("vault_empty_add_photos_button"),
        ) {
          Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(6.dp))
          Text(stringResource(R.string.vaults_add_photos))
        }
        OutlinedButton(
          onClick = onAddFiles,
          enabled = !isImporting,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("vault_empty_add_files_button"),
        ) {
          Icon(Icons.Rounded.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(6.dp))
          Text(stringResource(R.string.vaults_add_files))
        }
      }
    }
  }
}

@Composable
private fun VaultItemRowCard(
  item: MediaVaultItemEntity,
  onDelete: () -> Unit,
) {
  val icon = when {
    item.mimeType.startsWith("image/") -> Icons.Rounded.Image
    item.mimeType.startsWith("video/") -> Icons.Rounded.VideoFile
    else -> Icons.Rounded.Description
  }
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("vault_item_card_${item.id}"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
      ) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSecondaryContainer,
          modifier = Modifier
            .padding(8.dp)
            .size(18.dp),
        )
      }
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
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      IconButton(
        onClick = onDelete,
        modifier = Modifier.testTag("vault_item_delete_${item.id}"),
      ) {
        Icon(
          imageVector = Icons.Rounded.Delete,
          contentDescription = stringResource(R.string.vaults_remove_file_cd),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun EmptyVaultsState(
  onCreateVault: () -> Unit,
  onLinkFolder: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier = modifier,
    contentAlignment = Alignment.Center,
  ) {
    Card(
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
      modifier = Modifier
        .widthIn(max = 460.dp)
        .fillMaxWidth()
        .testTag("vaults_empty_state"),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.FolderOpen,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(44.dp),
        )
        Text(
          text = stringResource(R.string.vaults_empty_title),
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.SemiBold,
        )
        Text(
          text = stringResource(R.string.vaults_empty_desc),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Button(
          onClick = onCreateVault,
          modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag("vaults_empty_create_button"),
        ) {
          Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text(stringResource(R.string.vaults_new_vault))
        }
        OutlinedButton(
          onClick = onLinkFolder,
          modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag("vaults_empty_link_button"),
        ) {
          Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text(stringResource(R.string.vaults_link_folder))
        }
      }
    }
  }
}

private data class VaultFormDraft(
  val name: String,
  val profileId: String?,
  val domainPattern: String,
  val isDefault: Boolean,
)

@Composable
private fun VaultFormDialog(
  title: String,
  confirmLabel: String,
  profiles: List<BrowserProfile>,
  initialDraft: VaultFormDraft,
  onDismiss: () -> Unit,
  onConfirm: (VaultFormDraft) -> Unit,
) {
  var name by remember(initialDraft) { mutableStateOf(initialDraft.name) }
  var domainPattern by remember(initialDraft) { mutableStateOf(initialDraft.domainPattern) }
  var profileId by remember(initialDraft) { mutableStateOf(initialDraft.profileId) }
  var isDefault by remember(initialDraft) { mutableStateOf(initialDraft.isDefault) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = name,
          onValueChange = { name = it },
          label = { Text(stringResource(R.string.vaults_name_label)) },
          placeholder = { Text(stringResource(R.string.vaults_name_placeholder)) },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("vault_form_name_input"),
        )
        OutlinedTextField(
          value = domainPattern,
          onValueChange = { domainPattern = it },
          label = { Text(stringResource(R.string.vaults_domain_label)) },
          placeholder = { Text(stringResource(R.string.vaults_domain_placeholder)) },
          supportingText = { Text(stringResource(R.string.vaults_domain_helper)) },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("vault_form_domain_input"),
        )
        Text(
          text = stringResource(R.string.vaults_scope_label),
          style = MaterialTheme.typography.labelMedium,
          fontWeight = FontWeight.Medium,
        )
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          FilterChip(
            selected = profileId == null,
            onClick = { profileId = null },
            label = { Text(stringResource(R.string.vaults_scope_shared)) },
            modifier = Modifier.testTag("vault_scope_shared_chip"),
          )
          profiles.forEach { profile ->
            FilterChip(
              selected = profileId == profile.id,
              onClick = { profileId = profile.id },
              label = { Text("#${profile.profileNumber} ${profile.profileName}") },
              modifier = Modifier.testTag("vault_scope_profile_${profile.id}"),
            )
          }
        }
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Checkbox(
            checked = isDefault,
            onCheckedChange = { isDefault = it },
            modifier = Modifier.testTag("vault_form_default_checkbox"),
          )
          Text(
            text = stringResource(R.string.vaults_default_checkbox_label),
            style = MaterialTheme.typography.bodySmall,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          onConfirm(
            VaultFormDraft(
              name = MediaVaultRules.sanitizeVaultName(name),
              profileId = profileId,
              domainPattern = MediaVaultRules.normalizeDomainPattern(domainPattern),
              isDefault = isDefault,
            )
          )
        },
        enabled = name.trim().isNotEmpty(),
        modifier = Modifier.testTag("vault_form_confirm_button"),
      ) {
        Text(confirmLabel)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(R.string.profiles_cancel))
      }
    },
  )
}
