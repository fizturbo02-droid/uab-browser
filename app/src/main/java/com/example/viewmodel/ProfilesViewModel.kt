package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.uab.automation.ExecutionCheckpointManager
import com.uab.browser.BrowserDownloadCoordinator
import com.uab.browser.BrowserEngine
import com.uab.browser.BrowserPermissionCoordinator
import com.uab.core.AppResult
import com.uab.inspector.DomInspectionCoordinator
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileAvatarIcon
import com.uab.profiles.ProfileAvatarPalette
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileManager
import com.uab.profiles.ProfileSwitchGuard
import com.uab.profiles.SwitchPrecheckResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ProfilesUiState(
  val profiles: List<BrowserProfile> = emptyList(),
  val activeProfile: BrowserProfile? = null,
  val tabCountsByProfile: Map<String, Int> = emptyMap(),
  val compatibilityStatus: ProfileCompatibilityStatus = ProfileCompatibilityStatus(false, ""),
  val isCreateDialogOpen: Boolean = false,
  val editingProfile: BrowserProfile? = null,
  val deletingProfile: BrowserProfile? = null,
  val pendingSwitchTarget: BrowserProfile? = null,
  val pendingSwitchReason: String? = null,
  val errorMessage: String? = null,
  val statusMessage: String? = null,
)

class ProfilesViewModel(
  private val profileManager: ProfileManager,
  private val browserEngine: BrowserEngine,
  private val switchGuard: ProfileSwitchGuard,
  private val inspectorCoordinator: DomInspectionCoordinator? = null,
  private val downloadCoordinator: BrowserDownloadCoordinator? = null,
  private val permissionCoordinator: BrowserPermissionCoordinator? = null,
  private val checkpointManager: ExecutionCheckpointManager? = null,
) : ViewModel() {

  private data class DialogState(
    val isCreateOpen: Boolean = false,
    val editing: BrowserProfile? = null,
    val deleting: BrowserProfile? = null,
    val pendingSwitch: BrowserProfile? = null,
    val pendingReason: String? = null,
    val error: String? = null,
    val status: String? = null,
  )

  private val dialogState = MutableStateFlow(DialogState())

  val uiState: StateFlow<ProfilesUiState> =
    combine(
      profileManager.profiles,
      profileManager.activeProfile,
      profileManager.tabCountsByProfile,
      profileManager.compatibilityStatus,
      dialogState,
    ) { profiles, active, tabCounts, compat, dialogs ->
      ProfilesUiState(
        profiles = profiles,
        activeProfile = active,
        tabCountsByProfile = tabCounts,
        compatibilityStatus = compat,
        isCreateDialogOpen = dialogs.isCreateOpen,
        editingProfile = dialogs.editing,
        deletingProfile = dialogs.deleting,
        pendingSwitchTarget = dialogs.pendingSwitch,
        pendingSwitchReason = dialogs.pendingReason,
        errorMessage = dialogs.error,
        statusMessage = dialogs.status,
      )
    }.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000L),
      initialValue = ProfilesUiState(),
    )

  init {
    viewModelScope.launch {
      profileManager.initialize()
    }
  }

  fun openCreateDialog() {
    dialogState.value = dialogState.value.copy(isCreateOpen = true, error = null, status = null)
  }

  fun closeCreateDialog() {
    dialogState.value = dialogState.value.copy(isCreateOpen = false)
  }

  fun openEditDialog(profile: BrowserProfile) {
    dialogState.value = dialogState.value.copy(editing = profile, error = null, status = null)
  }

  fun closeEditDialog() {
    dialogState.value = dialogState.value.copy(editing = null)
  }

  fun openDeleteConfirmation(profile: BrowserProfile) {
    dialogState.value = dialogState.value.copy(deleting = profile, error = null, status = null)
  }

  fun closeDeleteConfirmation() {
    dialogState.value = dialogState.value.copy(deleting = null)
  }

  fun clearMessages() {
    dialogState.value = dialogState.value.copy(error = null, status = null)
  }

  fun createProfile(
    name: String,
    description: String,
    avatarColor: Long = ProfileAvatarPalette.colors.first(),
    avatarIcon: ProfileAvatarIcon = ProfileAvatarIcon.PERSON,
  ) {
    viewModelScope.launch {
      when (val result = profileManager.createProfile(name, description, avatarColor, avatarIcon)) {
        is AppResult.Success -> {
          dialogState.value = dialogState.value.copy(
            isCreateOpen = false,
            error = null,
            status = "Created isolated profile \"${result.value.profileName}\".",
          )
        }
        is AppResult.Failure -> {
          dialogState.value = dialogState.value.copy(error = result.error.message)
        }
      }
    }
  }

  fun updateProfile(
    profileId: String,
    name: String,
    description: String,
    avatarColor: Long,
    avatarIcon: ProfileAvatarIcon,
  ) {
    viewModelScope.launch {
      when (val result = profileManager.updateProfile(profileId, name, description, avatarColor, avatarIcon)) {
        is AppResult.Success -> {
          dialogState.value = dialogState.value.copy(
            editing = null,
            error = null,
            status = "Updated profile \"${result.value.profileName}\".",
          )
        }
        is AppResult.Failure -> {
          dialogState.value = dialogState.value.copy(error = result.error.message)
        }
      }
    }
  }

  fun confirmDeleteProfile() {
    val target = dialogState.value.deleting ?: return
    viewModelScope.launch {
      when (val result = profileManager.deleteProfile(target.id)) {
        is AppResult.Success -> {
          permissionCoordinator?.onProfileChangedOrClosed(target.id)
          downloadCoordinator?.cancelDownloadsForProfile(target.id)
          checkpointManager?.clearForProfile(target.id)
          dialogState.value = dialogState.value.copy(
            deleting = null,
            error = null,
            status = "Deleted profile \"${target.profileName}\" and cleared its storage.",
          )
        }
        is AppResult.Failure -> {
          dialogState.value = dialogState.value.copy(
            deleting = null,
            error = result.error.message,
          )
        }
      }
    }
  }

  fun requestActivateProfile(target: BrowserProfile) {
    if (target.isActive) return
    viewModelScope.launch {
      inspectorCoordinator?.refreshActiveFormDirtyState()
      val isLoading = browserEngine.activeTab.value?.isLoading == true
      val precheck: SwitchPrecheckResult = switchGuard.evaluateSwitchPrecheck(isLoading)
      if (precheck.blockedByAutomation) {
        dialogState.value = dialogState.value.copy(error = precheck.reason)
        return@launch
      }
      if (precheck.requiresUserConfirmation) {
        dialogState.value = dialogState.value.copy(
          pendingSwitch = target,
          pendingReason = precheck.reason,
        )
        return@launch
      }
      activateProfileInternal(target)
    }
  }

  fun confirmPendingSwitch() {
    val target = dialogState.value.pendingSwitch ?: return
    dialogState.value = dialogState.value.copy(pendingSwitch = null, pendingReason = null)
    activateProfileInternal(target)
  }

  fun cancelPendingSwitch() {
    dialogState.value = dialogState.value.copy(pendingSwitch = null, pendingReason = null)
  }

  private fun activateProfileInternal(target: BrowserProfile) {
    viewModelScope.launch {
      when (val result = browserEngine.switchToProfile(target.id)) {
        is AppResult.Success -> {
          dialogState.value = dialogState.value.copy(
            error = null,
            status = "Switched to profile \"${result.value.profileName}\".",
          )
        }
        is AppResult.Failure -> {
          dialogState.value = dialogState.value.copy(error = result.error.message)
        }
      }
    }
  }

  class Factory(
    private val profileManager: ProfileManager,
    private val browserEngine: BrowserEngine,
    private val switchGuard: ProfileSwitchGuard,
    private val inspectorCoordinator: DomInspectionCoordinator? = null,
    private val downloadCoordinator: BrowserDownloadCoordinator? = null,
    private val permissionCoordinator: BrowserPermissionCoordinator? = null,
    private val checkpointManager: ExecutionCheckpointManager? = null,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return ProfilesViewModel(
        profileManager = profileManager,
        browserEngine = browserEngine,
        switchGuard = switchGuard,
        inspectorCoordinator = inspectorCoordinator,
        downloadCoordinator = downloadCoordinator,
        permissionCoordinator = permissionCoordinator,
        checkpointManager = checkpointManager,
      ) as T
    }
  }
}
