package com.example.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.uab.browser.MediaVaultCoordinator
import com.uab.browser.MediaVaultRules
import com.uab.browser.UploadFileDescriptor
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileManager
import com.uab.storage.entities.MediaVaultEntity
import com.uab.storage.entities.MediaVaultItemEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class MediaVaultUiState(
  val vaults: List<MediaVaultEntity> = emptyList(),
  val appItemsByVaultId: Map<String, List<MediaVaultItemEntity>> = emptyMap(),
  val safItemsByVaultId: Map<String, List<MediaVaultItemEntity>> = emptyMap(),
  val safErrorsByVaultId: Map<String, String> = emptyMap(),
  val profiles: List<BrowserProfile> = emptyList(),
  val activeProfileId: String? = null,
  val isImporting: Boolean = false,
  val statusMessage: String? = null,
  val errorMessage: String? = null,
) {
  fun itemsForVault(vaultId: String): List<MediaVaultItemEntity> =
    appItemsByVaultId[vaultId] ?: safItemsByVaultId[vaultId] ?: emptyList()

  fun visibleVaultsForActiveProfile(): List<MediaVaultEntity> =
    MediaVaultRules.vaultsVisibleToProfile(activeProfileId, vaults)

  fun preferredVaultForOrigin(origin: String?): MediaVaultEntity? =
    MediaVaultRules.resolvePreferredVault(origin, activeProfileId, vaults)
}

class MediaVaultViewModel(
  private val coordinator: MediaVaultCoordinator,
  private val profileManager: ProfileManager,
) : ViewModel() {

  private val isImporting = MutableStateFlow(false)
  private val statusMessage = MutableStateFlow<String?>(null)
  private val errorMessage = MutableStateFlow<String?>(null)

  private val transientFlow = combine(
    isImporting,
    statusMessage,
    errorMessage,
  ) { importing, status, error ->
    Triple(importing, status, error)
  }

  private val dataFlow = combine(
    coordinator.observeAllVaults(),
    coordinator.observeAllAppVaultItems(),
    coordinator.safItemsByVaultId,
    coordinator.safErrorsByVaultId,
  ) { vaults, appItems, safItems, safErrors ->
    VaultDataSnapshot(
      vaults = vaults,
      appItemsByVaultId = appItems.groupBy { it.vaultId },
      safItemsByVaultId = safItems,
      safErrorsByVaultId = safErrors,
    )
  }

  val uiState: StateFlow<MediaVaultUiState> = combine(
    dataFlow,
    profileManager.profiles,
    profileManager.activeProfile,
    transientFlow,
  ) { snapshot, profiles, activeProfile, (importing, status, error) ->
    MediaVaultUiState(
      vaults = snapshot.vaults,
      appItemsByVaultId = snapshot.appItemsByVaultId,
      safItemsByVaultId = snapshot.safItemsByVaultId,
      safErrorsByVaultId = snapshot.safErrorsByVaultId,
      profiles = profiles,
      activeProfileId = activeProfile?.id,
      isImporting = importing,
      statusMessage = status,
      errorMessage = error,
    )
  }.stateIn(
    scope = viewModelScope,
    // Keep upstream DB/SAF state eagerly collected so picker callbacks and dialogs always see fresh data.
    started = SharingStarted.Eagerly,
    initialValue = MediaVaultUiState(),
  )

  fun clearMessages() {
    statusMessage.value = null
    errorMessage.value = null
  }

  fun reportError(message: String) {
    errorMessage.value = message
    statusMessage.value = null
  }

  fun createAppVault(
    name: String,
    profileId: String?,
    defaultDomainPattern: String,
    isDefault: Boolean,
    onCreated: (MediaVaultEntity) -> Unit = {},
  ) {
    viewModelScope.launch {
      clearMessages()
      val res = coordinator.createAppVault(
        name = name,
        profileId = profileId,
        defaultDomainPattern = defaultDomainPattern,
        isDefault = isDefault,
      )
      res.onSuccess { created ->
        statusMessage.value = "Created vault '${created.name}'."
        onCreated(created)
      }.onFailure { err ->
        errorMessage.value = err.message ?: "Failed to create vault."
      }
    }
  }

  fun linkSafTreeVault(
    name: String,
    treeUri: Uri,
    profileId: String?,
    defaultDomainPattern: String,
    isDefault: Boolean,
    onCreated: (MediaVaultEntity) -> Unit = {},
  ) {
    viewModelScope.launch {
      clearMessages()
      val res = coordinator.linkSafTreeVault(
        name = name,
        treeUri = treeUri,
        profileId = profileId,
        defaultDomainPattern = defaultDomainPattern,
        isDefault = isDefault,
      )
      res.onSuccess { created ->
        statusMessage.value = "Linked folder '${created.name}'."
        onCreated(created)
      }.onFailure { err ->
        errorMessage.value = err.message ?: "Failed to link folder."
      }
    }
  }

  fun updateVault(
    vaultId: String,
    name: String,
    profileId: String?,
    defaultDomainPattern: String,
    isDefault: Boolean,
  ) {
    viewModelScope.launch {
      clearMessages()
      coordinator.updateVault(
        vaultId = vaultId,
        name = name,
        profileId = profileId,
        defaultDomainPattern = defaultDomainPattern,
        isDefault = isDefault,
      ).onSuccess {
        statusMessage.value = "Saved changes to vault '${MediaVaultRules.sanitizeVaultName(name)}'."
      }.onFailure { err ->
        errorMessage.value = err.message ?: "Failed to update vault."
      }
    }
  }

  fun setDefaultVault(vaultId: String) {
    viewModelScope.launch {
      clearMessages()
      coordinator.setDefaultVault(vaultId)
        .onSuccess {
          statusMessage.value = "Updated default upload vault."
        }.onFailure { err ->
          errorMessage.value = err.message ?: "Failed to update default vault."
        }
    }
  }

  fun deleteVault(vaultId: String) {
    viewModelScope.launch {
      clearMessages()
      coordinator.deleteVault(vaultId)
        .onSuccess {
          statusMessage.value = "Deleted upload vault."
        }.onFailure { err ->
          errorMessage.value = err.message ?: "Failed to delete vault."
        }
    }
  }

  fun refreshSafVault(vault: MediaVaultEntity) {
    if (!MediaVaultRules.isSafTreeVault(vault)) return
    viewModelScope.launch {
      coordinator.refreshSafVaultListing(vault)
        .onFailure { err ->
          errorMessage.value = err.message ?: "Unable to refresh linked folder."
        }
    }
  }

  fun importFilesIntoVault(
    vaultId: String,
    uris: List<Uri>,
    onComplete: () -> Unit = {},
  ) {
    if (uris.isEmpty()) {
      errorMessage.value = "No files were selected to add."
      return
    }
    statusMessage.value = "Adding ${uris.size} file(s) to vault…"
    errorMessage.value = null
    isImporting.value = true
    viewModelScope.launch {
      try {
        val res = coordinator.importFilesIntoVault(vaultId, uris)
        res.onSuccess { outcome ->
          if (outcome.importedCount > 0) {
            val base = "Added ${outcome.importedCount} file(s) (${MediaVaultRules.formatFileSize(outcome.totalBytesCopied)})."
            if (outcome.skippedReasons.isNotEmpty()) {
              statusMessage.value = "$base Skipped ${outcome.skippedReasons.size}."
              errorMessage.value = outcome.skippedReasons.take(3).joinToString(" • ")
            } else {
              statusMessage.value = base
              errorMessage.value = null
            }
          } else {
            statusMessage.value = null
            errorMessage.value = outcome.skippedReasons.firstOrNull()
              ?: "No files could be imported into this vault."
          }
          // Ensure linked SAF folder listing stays immediately fresh.
          val vault = coordinator.getVaultById(vaultId)
          if (vault != null && MediaVaultRules.isSafTreeVault(vault)) {
            coordinator.refreshSafVaultListing(vault)
          }
        }.onFailure { err ->
          statusMessage.value = null
          errorMessage.value = err.message ?: "Import failed unexpectedly."
        }
      } finally {
        isImporting.value = false
        onComplete()
      }
    }
  }

  fun deleteVaultItem(
    vault: MediaVaultEntity,
    item: MediaVaultItemEntity,
  ) {
    viewModelScope.launch {
      clearMessages()
      coordinator.deleteVaultItem(vault, item)
        .onSuccess {
          statusMessage.value = "Removed '${item.displayName}'."
          if (MediaVaultRules.isSafTreeVault(vault)) {
            coordinator.refreshSafVaultListing(vault)
          }
        }.onFailure { err ->
          errorMessage.value = err.message ?: "Failed to remove file."
        }
    }
  }

  fun resolveUploadDescriptors(
    vault: MediaVaultEntity,
    items: List<MediaVaultItemEntity>,
  ): List<UploadFileDescriptor> = coordinator.resolveUploadDescriptors(vault, items)

  private data class VaultDataSnapshot(
    val vaults: List<MediaVaultEntity>,
    val appItemsByVaultId: Map<String, List<MediaVaultItemEntity>>,
    val safItemsByVaultId: Map<String, List<MediaVaultItemEntity>>,
    val safErrorsByVaultId: Map<String, String>,
  )

  class Factory(
    private val coordinator: MediaVaultCoordinator,
    private val profileManager: ProfileManager,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return MediaVaultViewModel(
        coordinator = coordinator,
        profileManager = profileManager,
      ) as T
    }
  }
}
