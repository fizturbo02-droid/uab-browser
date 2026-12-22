package com.example.viewmodel

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.uab.browser.BrowserDialogCoordinator
import com.uab.browser.BrowserDownloadCoordinator
import com.uab.browser.BrowserDownloadItem
import com.uab.browser.BrowserFileUploadCoordinator
import com.uab.browser.BrowserPermissionCoordinator
import com.uab.browser.DownloadUiState
import com.uab.browser.FileUploadUiState
import com.uab.browser.PendingJsDialog
import com.uab.browser.SitePermissionRecord
import com.uab.browser.UploadFileDescriptor
import com.uab.browser.WebsitePermissionType
import com.uab.browser.WebsitePermissionUiState
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileManager
import com.uab.recorder.DownloadConfirmDecision
import com.uab.recorder.JsDialogActionDecision
import com.uab.recorder.PermissionActionDecision
import com.uab.recorder.RecordingSessionManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class BrowserFileUiState(
  val activeProfile: BrowserProfile? = null,
  val uploadState: FileUploadUiState = FileUploadUiState(),
  val downloadState: DownloadUiState = DownloadUiState(),
  val downloadHistory: List<BrowserDownloadItem> = emptyList(),
  val permissionState: WebsitePermissionUiState = WebsitePermissionUiState(),
  val sitePermissions: List<SitePermissionRecord> = emptyList(),
  val pendingJsDialog: PendingJsDialog? = null,
) {
  val activeDownloadCount: Int
    get() = downloadState.activeDownloads.size
}

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserFileViewModel(
  private val profileManager: ProfileManager,
  private val fileUploadCoordinator: BrowserFileUploadCoordinator,
  private val downloadCoordinator: BrowserDownloadCoordinator,
  private val permissionCoordinator: BrowserPermissionCoordinator,
  private val dialogCoordinator: BrowserDialogCoordinator,
  private val recordingSessionManager: RecordingSessionManager? = null,
) : ViewModel() {

  private val profileDownloadsFlow = profileManager.activeProfile.flatMapLatest { profile ->
    if (profile == null) flowOf(emptyList()) else downloadCoordinator.observeDownloadsForProfile(profile.id)
  }

  private val profilePermissionsFlow = profileManager.activeProfile.flatMapLatest { profile ->
    if (profile == null) flowOf(emptyList()) else permissionCoordinator.observeSitePermissionsForProfile(profile.id)
  }

  val uiState: StateFlow<BrowserFileUiState> = combine(
    profileManager.activeProfile,
    fileUploadCoordinator.uiState,
    downloadCoordinator.uiState,
    profileDownloadsFlow,
    permissionCoordinator.uiState,
    profilePermissionsFlow,
    dialogCoordinator.pendingDialog,
  ) { flows ->
    @Suppress("UNCHECKED_CAST")
    BrowserFileUiState(
      activeProfile = flows[0] as BrowserProfile?,
      uploadState = flows[1] as FileUploadUiState,
      downloadState = flows[2] as DownloadUiState,
      downloadHistory = flows[3] as List<BrowserDownloadItem>,
      permissionState = flows[4] as WebsitePermissionUiState,
      sitePermissions = flows[5] as List<SitePermissionRecord>,
      pendingJsDialog = flows[6] as PendingJsDialog?,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5_000L),
    initialValue = BrowserFileUiState(),
  )

  fun deliverSelectedUploadUris(
    context: Context,
    requestId: String,
    uris: List<Uri>,
    currentTabId: String?,
    currentNavigationGeneration: Long?,
  ) {
    val descriptors = uris.map { uri -> inspectSafDocument(context, uri) }
    deliverSelectedUploadDescriptors(
      requestId = requestId,
      descriptors = descriptors,
      currentTabId = currentTabId,
      currentNavigationGeneration = currentNavigationGeneration,
    )
  }

  fun deliverSelectedUploadDescriptors(
    requestId: String,
    descriptors: List<UploadFileDescriptor>,
    currentTabId: String?,
    currentNavigationGeneration: Long?,
  ) {
    val activeProfileId = profileManager.activeProfile.value?.id
    fileUploadCoordinator.onFilesSelected(
      requestId = requestId,
      selectedFiles = descriptors,
      currentProfileId = activeProfileId,
      currentTabId = currentTabId,
      currentNavigationGeneration = currentNavigationGeneration,
    )
  }

  fun cancelPendingUpload(
    requestId: String? = null,
    reason: String = "File selection cancelled by user.",
  ) {
    fileUploadCoordinator.cancelUpload(requestId = requestId, reason = reason)
  }

  fun dismissUploadStatus() {
    fileUploadCoordinator.dismissStatus()
  }

  fun declinePendingDownload(
    requestId: String,
    pageUrl: String? = null,
  ) {
    val pending = downloadCoordinator.currentPendingRequest()?.takeIf { it.requestId == requestId }
    viewModelScope.launch {
      downloadCoordinator.declinePendingDownload(requestId)
    }
    if (pending != null) {
      recordingSessionManager?.recordDownloadConfirm(
        decision = DownloadConfirmDecision.DECLINE,
        filename = pending.resolvedFilename.ifBlank { pending.suggestedFilename },
        mimeType = pending.mimeType,
        origin = pending.origin,
        dangerAcknowledged = false,
        treeUri = null,
        pageUrl = pageUrl ?: pending.sanitizedUrl,
      )
    }
  }

  fun startApprovedDownload(
    requestId: String,
    destinationUri: Uri,
    dangerousRiskConfirmed: Boolean,
    persistedTreeUri: String? = null,
    pageUrl: String? = null,
  ) {
    val pending = downloadCoordinator.currentPendingRequest()?.takeIf { it.requestId == requestId }
    downloadCoordinator.startApprovedDownload(
      requestId = requestId,
      destinationUri = destinationUri,
      dangerousRiskConfirmed = dangerousRiskConfirmed,
    )
    if (pending != null) {
      recordingSessionManager?.recordDownloadConfirm(
        decision = DownloadConfirmDecision.APPROVE,
        filename = pending.resolvedFilename.ifBlank { pending.suggestedFilename },
        mimeType = pending.mimeType,
        origin = pending.origin,
        dangerAcknowledged = dangerousRiskConfirmed,
        treeUri = persistedTreeUri,
        pageUrl = pageUrl ?: pending.sanitizedUrl,
      )
    }
  }

  fun cancelActiveDownload(downloadId: String) {
    downloadCoordinator.cancelActiveDownload(downloadId)
  }

  fun deleteDownload(downloadId: String) {
    viewModelScope.launch {
      downloadCoordinator.deleteDownload(downloadId)
    }
  }

  fun clearFinishedDownloads() {
    val profileId = profileManager.activeProfile.value?.id ?: return
    viewModelScope.launch {
      downloadCoordinator.clearFinishedDownloads(profileId)
    }
  }

  fun dismissDownloadBanners() {
    downloadCoordinator.dismissBanners()
  }

  fun approvePendingPermission(
    requestId: String,
    androidPermissionsGranted: Boolean,
    currentNavigationGeneration: Long?,
    pageUrl: String? = null,
  ) {
    val pending = permissionCoordinator.currentPendingRequest()?.takeIf { it.requestId == requestId }
    permissionCoordinator.approvePendingRequest(
      requestId = requestId,
      androidPermissionsGranted = androidPermissionsGranted,
      currentNavigationGeneration = currentNavigationGeneration,
    )
    if (pending != null && androidPermissionsGranted) {
      recordingSessionManager?.recordPermissionResponse(
        decision = PermissionActionDecision.ALLOW,
        permissionTypes = pending.permissions.map { it.name },
        origin = pending.origin,
        pageUrl = pageUrl ?: pending.origin,
      )
    } else if (pending != null && !androidPermissionsGranted) {
      recordingSessionManager?.recordPermissionResponse(
        decision = PermissionActionDecision.DENY,
        permissionTypes = pending.permissions.map { it.name },
        origin = pending.origin,
        pageUrl = pageUrl ?: pending.origin,
      )
    }
  }

  fun denyPendingPermission(
    requestId: String,
    pageUrl: String? = null,
  ) {
    val pending = permissionCoordinator.currentPendingRequest()?.takeIf { it.requestId == requestId }
    permissionCoordinator.denyPendingRequest(requestId)
    if (pending != null) {
      recordingSessionManager?.recordPermissionResponse(
        decision = PermissionActionDecision.DENY,
        permissionTypes = pending.permissions.map { it.name },
        origin = pending.origin,
        pageUrl = pageUrl ?: pending.origin,
      )
    }
  }

  fun revokePermission(origin: String, type: WebsitePermissionType) {
    val profileId = profileManager.activeProfile.value?.id ?: return
    viewModelScope.launch {
      permissionCoordinator.revokePermission(profileId, origin, type)
    }
  }

  fun revokeAllPermissionsForOrigin(origin: String) {
    val profileId = profileManager.activeProfile.value?.id ?: return
    viewModelScope.launch {
      permissionCoordinator.revokeAllPermissionsForOrigin(profileId, origin)
    }
  }

  fun dismissPermissionStatus() {
    permissionCoordinator.dismissStatus()
  }

  fun confirmJsDialog(
    dialogId: String,
    promptValue: String? = null,
    pageUrl: String? = null,
  ) {
    val pending = dialogCoordinator.currentPendingDialog()?.takeIf { it.dialogId == dialogId }
    dialogCoordinator.confirmDialog(dialogId, promptValue)
    if (pending != null) {
      recordingSessionManager?.recordDialogResponse(
        dialogType = pending.type.name,
        decision = JsDialogActionDecision.CONFIRM,
        promptText = promptValue,
        message = pending.message,
        pageUrl = pageUrl ?: pending.origin,
      )
    }
  }

  fun cancelJsDialog(
    dialogId: String,
    pageUrl: String? = null,
  ) {
    val pending = dialogCoordinator.currentPendingDialog()?.takeIf { it.dialogId == dialogId }
    dialogCoordinator.cancelDialog(dialogId)
    if (pending != null) {
      recordingSessionManager?.recordDialogResponse(
        dialogType = pending.type.name,
        decision = JsDialogActionDecision.CANCEL,
        promptText = null,
        message = pending.message,
        pageUrl = pageUrl ?: pending.origin,
      )
    }
  }

  private fun inspectSafDocument(context: Context, uri: Uri): UploadFileDescriptor {
    val resolver = context.contentResolver
    var displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "selected_file"
    var sizeBytes = 0L
    val mimeType = runCatching { resolver.getType(uri) }.getOrNull()

    runCatching {
      resolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
        null,
        null,
        null,
      )?.use { cursor ->
        if (cursor.moveToFirst()) {
          val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
            displayName = cursor.getString(nameIdx)
          }
          val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
          if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
            sizeBytes = cursor.getLong(sizeIdx)
          }
        }
      }
    }

    return UploadFileDescriptor(
      uri = uri,
      displayName = displayName,
      mimeType = mimeType,
      sizeBytes = sizeBytes,
    )
  }

  class Factory(
    private val profileManager: ProfileManager,
    private val fileUploadCoordinator: BrowserFileUploadCoordinator,
    private val downloadCoordinator: BrowserDownloadCoordinator,
    private val permissionCoordinator: BrowserPermissionCoordinator,
    private val dialogCoordinator: BrowserDialogCoordinator,
    private val recordingSessionManager: RecordingSessionManager? = null,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = BrowserFileViewModel(
      profileManager = profileManager,
      fileUploadCoordinator = fileUploadCoordinator,
      downloadCoordinator = downloadCoordinator,
      permissionCoordinator = permissionCoordinator,
      dialogCoordinator = dialogCoordinator,
      recordingSessionManager = recordingSessionManager,
    ) as T
  }
}
