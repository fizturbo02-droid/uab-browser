package com.uab.browser

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Coordinates native WebView file upload requests (`WebChromeClient.onShowFileChooser`).
 *
 * Guarantees:
 * - Strict profile, tab, WebView instance, and navigation generation ownership validation.
 * - Single-completion delivery on every `ValueCallback<Array<Uri>>` (never leaks or double-completes).
 * - Automatic cleanup (delivers `null`) on cancellation, navigation, tab destruction, or profile switch/deletion.
 * - Only validated SAF `content://` URIs matching MIME/count/size rules are returned to WebView.
 */
class BrowserFileUploadCoordinator(
  private val activeProfileIdProvider: () -> String? = { null },
  private val clock: () -> Long = { System.currentTimeMillis() },
) {
  private data class ActiveUploadSession(
    val request: PendingFileUploadRequest,
    val callback: SingleUseFileUploadCallback,
  )

  private val lock = Any()
  private var activeSession: ActiveUploadSession? = null

  private val _uiState = MutableStateFlow(FileUploadUiState())
  val uiState: StateFlow<FileUploadUiState> = _uiState.asStateFlow()

  fun onShowFileChooser(
    profileId: String,
    tabId: String,
    webViewInstanceId: String,
    navigationGeneration: Long,
    pageUrl: String,
    allowMultiple: Boolean,
    acceptTypes: Array<String>?,
    title: String?,
    callback: SingleUseFileUploadCallback,
  ): Boolean {
    val activeProfileId = activeProfileIdProvider()
    if (activeProfileId != null && activeProfileId != profileId) {
      callback.complete(null)
      _uiState.update {
        it.copy(
          status = FileUploadStatus.REJECTED,
          statusMessage = "Blocked file chooser from inactive browser profile.",
          updatedAtMillis = clock(),
        )
      }
      return false
    }

    val rawAccepts = acceptTypes?.mapNotNull { it.trim().takeIf(String::isNotBlank) }.orEmpty()
    val pickerMimeTypes = BrowserFileSecurityPolicy.normalizeAcceptMimeTypes(acceptTypes)
    val origin = BrowserFileSecurityPolicy.extractOrigin(pageUrl)
    val request = PendingFileUploadRequest(
      requestId = "upload_${UUID.randomUUID()}",
      profileId = profileId,
      tabId = tabId,
      webViewInstanceId = webViewInstanceId,
      navigationGeneration = navigationGeneration,
      origin = origin,
      allowMultiple = allowMultiple,
      rawAcceptTypes = rawAccepts,
      pickerMimeTypes = pickerMimeTypes,
      title = title?.takeIf { it.isNotBlank() }?.let(BrowserFileSecurityPolicy::sanitizeDialogText),
      createdAtMillis = clock(),
    )

    val superseded = synchronized(lock) {
      val prev = activeSession
      activeSession = ActiveUploadSession(request = request, callback = callback)
      prev
    }
    // Always complete any previous uncompleted callback with null before presenting the new request.
    superseded?.callback?.complete(null)

    _uiState.value = FileUploadUiState(
      pendingRequest = request,
      status = FileUploadStatus.AWAITING_USER_PICKER,
      statusMessage = "Waiting for file selection for $origin",
      updatedAtMillis = clock(),
    )
    return true
  }

  fun onFilesSelected(
    requestId: String,
    selectedFiles: List<UploadFileDescriptor>,
    currentProfileId: String? = null,
    currentTabId: String? = null,
    currentNavigationGeneration: Long? = null,
  ): UploadValidationResult {
    val session = synchronized(lock) {
      val current = activeSession
      if (current == null || current.request.requestId != requestId) {
        return UploadValidationResult(
          isValid = false,
          errorMessage = "File upload request is no longer active.",
        )
      }
      activeSession = null
      current
    }

    val req = session.request
    val activeProfile = currentProfileId ?: activeProfileIdProvider()
    if (activeProfile != null && activeProfile != req.profileId) {
      session.callback.complete(null)
      val msg = "Upload cancelled because the active browser profile changed."
      _uiState.value = FileUploadUiState(
        pendingRequest = null,
        status = FileUploadStatus.CANCELLED,
        statusMessage = msg,
        updatedAtMillis = clock(),
      )
      return UploadValidationResult(isValid = false, errorMessage = msg)
    }

    if (currentTabId != null && currentTabId != req.tabId) {
      session.callback.complete(null)
      val msg = "Upload cancelled because the active browser tab changed."
      _uiState.value = FileUploadUiState(
        pendingRequest = null,
        status = FileUploadStatus.CANCELLED,
        statusMessage = msg,
        updatedAtMillis = clock(),
      )
      return UploadValidationResult(isValid = false, errorMessage = msg)
    }

    if (currentNavigationGeneration != null && currentNavigationGeneration != req.navigationGeneration) {
      session.callback.complete(null)
      val msg = "Upload cancelled because the page navigated before selection finished."
      _uiState.value = FileUploadUiState(
        pendingRequest = null,
        status = FileUploadStatus.CANCELLED,
        statusMessage = msg,
        updatedAtMillis = clock(),
      )
      return UploadValidationResult(isValid = false, errorMessage = msg)
    }

    if (selectedFiles.isEmpty()) {
      session.callback.complete(null)
      val msg = "File selection cancelled."
      _uiState.value = FileUploadUiState(
        pendingRequest = null,
        status = FileUploadStatus.CANCELLED,
        statusMessage = msg,
        updatedAtMillis = clock(),
      )
      return UploadValidationResult(isValid = false, errorMessage = msg)
    }

    val validation = BrowserFileSecurityPolicy.validateUploadSelection(
      files = selectedFiles,
      allowMultiple = req.allowMultiple,
      rawAcceptTypes = req.rawAcceptTypes,
    )
    if (!validation.isValid) {
      session.callback.complete(null)
      _uiState.value = FileUploadUiState(
        pendingRequest = null,
        status = FileUploadStatus.REJECTED,
        statusMessage = validation.errorMessage ?: "Selected file failed validation.",
        updatedAtMillis = clock(),
      )
      return validation
    }

    val uris: Array<Uri> = validation.acceptedFiles.map { it.uri }.toTypedArray()
    val names = validation.acceptedFiles.map { BrowserFileSecurityPolicy.sanitizeFilename(it.displayName, it.mimeType) }
    session.callback.complete(uris)

    _uiState.value = FileUploadUiState(
      pendingRequest = null,
      status = FileUploadStatus.COMPLETED,
      statusMessage = if (names.size == 1) {
        "Attached ${names.first()} for upload."
      } else {
        "Attached ${names.size} files for upload."
      },
      lastSelectedFileNames = names,
      updatedAtMillis = clock(),
    )
    return validation
  }

  fun cancelUpload(
    requestId: String? = null,
    reason: String = "File upload cancelled.",
  ) {
    val cancelled = synchronized(lock) {
      val current = activeSession ?: return
      if (requestId != null && current.request.requestId != requestId) return
      activeSession = null
      current
    }
    cancelled.callback.complete(null)
    _uiState.value = FileUploadUiState(
      pendingRequest = null,
      status = FileUploadStatus.CANCELLED,
      statusMessage = reason,
      updatedAtMillis = clock(),
    )
  }

  fun onNavigationChanged(profileId: String, tabId: String, newGeneration: Long) {
    val cancelled = synchronized(lock) {
      val current = activeSession ?: return
      if (current.request.profileId == profileId &&
        current.request.tabId == tabId &&
        current.request.navigationGeneration != newGeneration
      ) {
        activeSession = null
        current
      } else {
        null
      }
    }
    if (cancelled != null) {
      cancelled.callback.complete(null)
      _uiState.value = FileUploadUiState(
        pendingRequest = null,
        status = FileUploadStatus.CANCELLED,
        statusMessage = "File chooser cancelled due to page navigation.",
        updatedAtMillis = clock(),
      )
    }
  }

  fun onTabDestroyed(profileId: String, tabId: String) {
    val cancelled = synchronized(lock) {
      val current = activeSession ?: return
      if (current.request.profileId == profileId && current.request.tabId == tabId) {
        activeSession = null
        current
      } else {
        null
      }
    }
    if (cancelled != null) {
      cancelled.callback.complete(null)
      _uiState.value = FileUploadUiState(
        pendingRequest = null,
        status = FileUploadStatus.CANCELLED,
        statusMessage = "File chooser cancelled because the browser tab was closed.",
        updatedAtMillis = clock(),
      )
    }
  }

  fun onProfileChangedOrClosed(profileId: String) {
    val cancelled = synchronized(lock) {
      val current = activeSession ?: return
      if (current.request.profileId == profileId) {
        activeSession = null
        current
      } else {
        null
      }
    }
    if (cancelled != null) {
      cancelled.callback.complete(null)
      _uiState.value = FileUploadUiState(
        pendingRequest = null,
        status = FileUploadStatus.CANCELLED,
        statusMessage = "File chooser cancelled because the browser profile changed.",
        updatedAtMillis = clock(),
      )
    }
  }

  fun hasPendingForTab(profileId: String, tabId: String): Boolean = synchronized(lock) {
    val current = activeSession ?: return false
    current.request.profileId == profileId && current.request.tabId == tabId
  }

  fun dismissStatus() {
    _uiState.update { state ->
      if (state.pendingRequest == null) {
        state.copy(status = FileUploadStatus.IDLE, statusMessage = null)
      } else {
        state
      }
    }
  }
}
