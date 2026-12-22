package com.uab.browser

import android.Manifest
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import com.uab.storage.entities.BrowserDownloadEntity
import com.uab.storage.entities.SitePermissionRecordEntity
import java.util.concurrent.atomic.AtomicBoolean

internal fun runOnMainThread(action: () -> Unit) {
  val mainLooper = Looper.getMainLooper()
  if (mainLooper == null || Looper.myLooper() == mainLooper) {
    action()
  } else {
    Handler(mainLooper).post(action)
  }
}

// ---------------------------------------------------------------------------
// File Upload Models
// ---------------------------------------------------------------------------

data class UploadFileDescriptor(
  val uri: Uri,
  val displayName: String,
  val mimeType: String?,
  val sizeBytes: Long,
)

data class UploadValidationResult(
  val isValid: Boolean,
  val acceptedFiles: List<UploadFileDescriptor> = emptyList(),
  val errorMessage: String? = null,
)

interface SingleUseFileUploadCallback {
  val isCompleted: Boolean
  fun complete(uris: Array<Uri>?)
}

class WebViewFileUploadCallback(
  private val valueCallback: ValueCallback<Array<Uri>>,
  private val dispatchOnMainThread: Boolean = true,
) : SingleUseFileUploadCallback {
  private val completed = AtomicBoolean(false)

  override val isCompleted: Boolean
    get() = completed.get()

  override fun complete(uris: Array<Uri>?) {
    if (!completed.compareAndSet(false, true)) return
    if (dispatchOnMainThread) {
      runOnMainThread {
        runCatching { valueCallback.onReceiveValue(uris) }
      }
    } else {
      runCatching { valueCallback.onReceiveValue(uris) }
    }
  }
}

data class PendingFileUploadRequest(
  val requestId: String,
  val profileId: String,
  val tabId: String,
  val webViewInstanceId: String,
  val navigationGeneration: Long,
  val origin: String,
  val allowMultiple: Boolean,
  val rawAcceptTypes: List<String>,
  val pickerMimeTypes: List<String>,
  val title: String?,
  val createdAtMillis: Long,
)

enum class FileUploadStatus {
  IDLE,
  AWAITING_USER_PICKER,
  COMPLETED,
  CANCELLED,
  REJECTED,
}

data class FileUploadUiState(
  val pendingRequest: PendingFileUploadRequest? = null,
  val status: FileUploadStatus = FileUploadStatus.IDLE,
  val statusMessage: String? = null,
  val lastSelectedFileNames: List<String> = emptyList(),
  val updatedAtMillis: Long = 0L,
)

// ---------------------------------------------------------------------------
// Download Manager Models
// ---------------------------------------------------------------------------

enum class DownloadStatus {
  AWAITING_APPROVAL,
  AWAITING_DESTINATION,
  DOWNLOADING,
  COMPLETED,
  FAILED,
  CANCELLED,
  BLOCKED,
}

data class DangerousFileClassification(
  val isDangerous: Boolean,
  val isHardBlocked: Boolean,
  val reason: String? = null,
)

data class PendingDownloadRequest(
  val requestId: String,
  val profileId: String,
  val tabId: String,
  val origin: String,
  val rawDownloadUrl: String,
  val sanitizedUrl: String,
  val userAgent: String?,
  val suggestedFilename: String,
  val resolvedFilename: String,
  val mimeType: String,
  val contentLength: Long,
  val isDangerous: Boolean,
  val dangerReason: String?,
  val createdAtMillis: Long,
)

data class BrowserDownloadItem(
  val id: String,
  val profileId: String,
  val tabId: String,
  val origin: String,
  val sanitizedUrl: String,
  val suggestedFilename: String,
  val resolvedFilename: String,
  val mimeType: String,
  val totalBytes: Long,
  val downloadedBytes: Long,
  val status: DownloadStatus,
  val destinationUri: String?,
  val isDangerousType: Boolean,
  val errorMessage: String?,
  val createdAtMillis: Long,
  val updatedAtMillis: Long,
  val completedAtMillis: Long?,
) {
  val progressFraction: Float?
    get() = if (totalBytes > 0L) {
      (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
    } else {
      null
    }

  val isActive: Boolean
    get() = status == DownloadStatus.DOWNLOADING ||
      status == DownloadStatus.AWAITING_DESTINATION ||
      status == DownloadStatus.AWAITING_APPROVAL

  fun toEntity(): BrowserDownloadEntity = BrowserDownloadEntity(
    id = id,
    profileId = profileId,
    tabId = tabId,
    origin = origin,
    sanitizedUrl = sanitizedUrl,
    suggestedFilename = suggestedFilename,
    resolvedFilename = resolvedFilename,
    mimeType = mimeType,
    totalBytes = totalBytes,
    downloadedBytes = downloadedBytes,
    status = status.name,
    destinationUri = destinationUri,
    isDangerousType = isDangerousType,
    errorMessage = errorMessage,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
    completedAtMillis = completedAtMillis,
  )

  companion object {
    fun fromEntity(entity: BrowserDownloadEntity): BrowserDownloadItem = BrowserDownloadItem(
      id = entity.id,
      profileId = entity.profileId,
      tabId = entity.tabId,
      origin = entity.origin,
      sanitizedUrl = entity.sanitizedUrl,
      suggestedFilename = entity.suggestedFilename,
      resolvedFilename = entity.resolvedFilename,
      mimeType = entity.mimeType,
      totalBytes = entity.totalBytes,
      downloadedBytes = entity.downloadedBytes,
      status = runCatching { DownloadStatus.valueOf(entity.status) }.getOrDefault(DownloadStatus.FAILED),
      destinationUri = entity.destinationUri,
      isDangerousType = entity.isDangerousType,
      errorMessage = entity.errorMessage,
      createdAtMillis = entity.createdAtMillis,
      updatedAtMillis = entity.updatedAtMillis,
      completedAtMillis = entity.completedAtMillis,
    )
  }
}

data class DownloadUiState(
  val pendingRequest: PendingDownloadRequest? = null,
  val activeDownloads: Map<String, BrowserDownloadItem> = emptyMap(),
  val statusBannerMessage: String? = null,
  val errorBannerMessage: String? = null,
)

// ---------------------------------------------------------------------------
// Website Permission Models
// ---------------------------------------------------------------------------

enum class WebsitePermissionType(
  val displayName: String,
  val androidPermissions: List<String>,
) {
  CAMERA("Camera", listOf(Manifest.permission.CAMERA)),
  MICROPHONE("Microphone", listOf(Manifest.permission.RECORD_AUDIO)),
  GEOLOCATION(
    "Location",
    listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
  ),
}

enum class WebsitePermissionDecision {
  GRANTED_ONCE,
  DENIED,
  REVOKED,
}

interface SingleUsePermissionResponder {
  val isCompleted: Boolean
  val rawRequestIdentity: Any?
  fun grant()
  fun deny()
}

class WebViewMediaPermissionResponder(
  private val request: PermissionRequest,
  private val resourcesToGrant: Array<String>,
  private val dispatchOnMainThread: Boolean = true,
) : SingleUsePermissionResponder {
  private val completed = AtomicBoolean(false)

  override val isCompleted: Boolean
    get() = completed.get()

  override val rawRequestIdentity: Any
    get() = request

  override fun grant() {
    if (!completed.compareAndSet(false, true)) return
    if (dispatchOnMainThread) {
      runOnMainThread { runCatching { request.grant(resourcesToGrant) } }
    } else {
      runCatching { request.grant(resourcesToGrant) }
    }
  }

  override fun deny() {
    if (!completed.compareAndSet(false, true)) return
    if (dispatchOnMainThread) {
      runOnMainThread { runCatching { request.deny() } }
    } else {
      runCatching { request.deny() }
    }
  }
}

class WebViewGeolocationPermissionResponder(
  private val origin: String,
  private val callback: GeolocationPermissions.Callback,
  private val dispatchOnMainThread: Boolean = true,
) : SingleUsePermissionResponder {
  private val completed = AtomicBoolean(false)

  override val isCompleted: Boolean
    get() = completed.get()

  override val rawRequestIdentity: Any
    get() = callback

  override fun grant() {
    if (!completed.compareAndSet(false, true)) return
    // retain = false guarantees WebView never silently auto-grants future geolocation prompts.
    if (dispatchOnMainThread) {
      runOnMainThread { runCatching { callback.invoke(origin, true, false) } }
    } else {
      runCatching { callback.invoke(origin, true, false) }
    }
  }

  override fun deny() {
    if (!completed.compareAndSet(false, true)) return
    if (dispatchOnMainThread) {
      runOnMainThread { runCatching { callback.invoke(origin, false, false) } }
    } else {
      runCatching { callback.invoke(origin, false, false) }
    }
  }
}

data class PendingWebsitePermissionRequest(
  val requestId: String,
  val profileId: String,
  val tabId: String,
  val webViewInstanceId: String,
  val navigationGeneration: Long,
  val origin: String,
  val permissions: Set<WebsitePermissionType>,
  val createdAtMillis: Long,
) {
  val requiredAndroidPermissions: List<String>
    get() = permissions.flatMap { it.androidPermissions }.distinct()
}

data class SitePermissionRecord(
  val id: String,
  val profileId: String,
  val origin: String,
  val permissionType: WebsitePermissionType,
  val decision: WebsitePermissionDecision,
  val updatedAtMillis: Long,
  val revokedAtMillis: Long?,
) {
  fun toEntity(): SitePermissionRecordEntity = SitePermissionRecordEntity(
    id = id,
    profileId = profileId,
    origin = origin,
    permissionType = permissionType.name,
    decision = decision.name,
    updatedAtMillis = updatedAtMillis,
    revokedAtMillis = revokedAtMillis,
  )

  companion object {
    fun buildId(profileId: String, origin: String, type: WebsitePermissionType): String =
      "$profileId|$origin|${type.name}"

    fun fromEntity(entity: SitePermissionRecordEntity): SitePermissionRecord = SitePermissionRecord(
      id = entity.id,
      profileId = entity.profileId,
      origin = entity.origin,
      permissionType = runCatching { WebsitePermissionType.valueOf(entity.permissionType) }
        .getOrDefault(WebsitePermissionType.CAMERA),
      decision = runCatching { WebsitePermissionDecision.valueOf(entity.decision) }
        .getOrDefault(WebsitePermissionDecision.DENIED),
      updatedAtMillis = entity.updatedAtMillis,
      revokedAtMillis = entity.revokedAtMillis,
    )
  }
}

data class WebsitePermissionUiState(
  val pendingRequest: PendingWebsitePermissionRequest? = null,
  val statusMessage: String? = null,
)

// ---------------------------------------------------------------------------
// Native JavaScript Dialog Models
// ---------------------------------------------------------------------------

enum class JsDialogType {
  ALERT,
  CONFIRM,
  PROMPT,
}

interface SingleUseJsDialogResponder {
  val isCompleted: Boolean
  fun confirm(promptValue: String? = null)
  fun cancel()
}

class WebViewJsResultResponder(
  private val result: JsResult,
  private val dispatchOnMainThread: Boolean = true,
) : SingleUseJsDialogResponder {
  private val completed = AtomicBoolean(false)

  override val isCompleted: Boolean
    get() = completed.get()

  override fun confirm(promptValue: String?) {
    if (!completed.compareAndSet(false, true)) return
    if (dispatchOnMainThread) {
      runOnMainThread { runCatching { result.confirm() } }
    } else {
      runCatching { result.confirm() }
    }
  }

  override fun cancel() {
    if (!completed.compareAndSet(false, true)) return
    if (dispatchOnMainThread) {
      runOnMainThread { runCatching { result.cancel() } }
    } else {
      runCatching { result.cancel() }
    }
  }
}

class WebViewJsPromptResultResponder(
  private val result: JsPromptResult,
  private val dispatchOnMainThread: Boolean = true,
) : SingleUseJsDialogResponder {
  private val completed = AtomicBoolean(false)

  override val isCompleted: Boolean
    get() = completed.get()

  override fun confirm(promptValue: String?) {
    if (!completed.compareAndSet(false, true)) return
    if (dispatchOnMainThread) {
      runOnMainThread { runCatching { result.confirm(promptValue.orEmpty()) } }
    } else {
      runCatching { result.confirm(promptValue.orEmpty()) }
    }
  }

  override fun cancel() {
    if (!completed.compareAndSet(false, true)) return
    if (dispatchOnMainThread) {
      runOnMainThread { runCatching { result.cancel() } }
    } else {
      runCatching { result.cancel() }
    }
  }
}

data class PendingJsDialog(
  val dialogId: String,
  val profileId: String,
  val tabId: String,
  val webViewInstanceId: String,
  val navigationGeneration: Long,
  val type: JsDialogType,
  val origin: String,
  val message: String,
  val defaultPromptValue: String = "",
  val createdAtMillis: Long,
)
