package com.uab.browser

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import com.uab.core.DefaultDispatcherProvider
import com.uab.core.DispatcherProvider
import com.uab.storage.repository.BrowserFilePersistenceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

data class DownloadStreamResponse(
  val inputStream: InputStream,
  val contentLength: Long,
  val resolvedMimeType: String?,
  val closeConnection: () -> Unit,
)

interface DownloadTransport {
  suspend fun openStream(
    url: String,
    userAgent: String?,
    httpsOnly: Boolean,
    cookieHeader: String?,
  ): DownloadStreamResponse
}

interface DownloadDestinationWriter {
  suspend fun openOutputStream(destinationUri: Uri): OutputStream
}

class HttpUrlConnectionDownloadTransport(
  private val connectTimeoutMs: Int = 15_000,
  private val readTimeoutMs: Int = 30_000,
  private val maxRedirects: Int = 5,
) : DownloadTransport {
  override suspend fun openStream(
    url: String,
    userAgent: String?,
    httpsOnly: Boolean,
    cookieHeader: String?,
  ): DownloadStreamResponse {
    val initialUri = runCatching { java.net.URI(url.trim()) }.getOrNull()
    var currentUrl = url
    var redirects = 0
    while (true) {
      val urlError = BrowserFileSecurityPolicy.validateDownloadUrl(currentUrl, httpsOnly)
      if (urlError != null) throw IOException(urlError)

      val currentUri = runCatching { java.net.URI(currentUrl.trim()) }.getOrNull()
      val sendCookiesForHop = !cookieHeader.isNullOrBlank() && isSameOrigin(initialUri, currentUri)

      val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = connectTimeoutMs
        readTimeout = readTimeoutMs
        requestMethod = "GET"
        if (!userAgent.isNullOrBlank()) {
          setRequestProperty("User-Agent", userAgent)
        }
        if (sendCookiesForHop) {
          setRequestProperty("Cookie", cookieHeader)
        }
      }
      val statusCode = connection.responseCode
      if (statusCode in 300..399) {
        val location = connection.getHeaderField("Location")
        connection.disconnect()
        if (location.isNullOrBlank() || redirects >= maxRedirects) {
          throw IOException("Download redirect could not be followed safely (HTTP $statusCode).")
        }
        currentUrl = URL(URL(currentUrl), location).toString()
        redirects++
        continue
      }
      if (statusCode !in 200..299) {
        connection.disconnect()
        throw IOException("Server returned HTTP $statusCode while starting download.")
      }
      val contentLength = connection.contentLengthLong
      val resolvedMime = connection.contentType?.substringBefore(';')?.trim()
      return DownloadStreamResponse(
        inputStream = connection.inputStream,
        contentLength = contentLength,
        resolvedMimeType = resolvedMime,
        closeConnection = { runCatching { connection.disconnect() } },
      )
    }
  }

  private fun isSameOrigin(a: java.net.URI?, b: java.net.URI?): Boolean {
    if (a == null || b == null) return false
    val schemeA = a.scheme?.lowercase() ?: return false
    val schemeB = b.scheme?.lowercase() ?: return false
    val hostA = a.host?.lowercase() ?: return false
    val hostB = b.host?.lowercase() ?: return false
    val portA = effectivePort(schemeA, a.port)
    val portB = effectivePort(schemeB, b.port)
    return schemeA == schemeB && hostA == hostB && portA == portB
  }

  private fun effectivePort(scheme: String, port: Int): Int = when {
    port > 0 -> port
    scheme == "https" -> 443
    scheme == "http" -> 80
    else -> -1
  }
}

class ContentResolverDownloadDestinationWriter(
  private val appContext: Context,
) : DownloadDestinationWriter {
  override suspend fun openOutputStream(destinationUri: Uri): OutputStream {
    if (destinationUri.scheme?.lowercase() != "content") {
      throw IOException("Downloads may only be saved to a user-selected Storage Access Framework (content://) destination.")
    }
    return appContext.contentResolver.openOutputStream(destinationUri, "w")
      ?: throw IOException("Could not open selected SAF destination for writing.")
  }
}

/**
 * Foreground, user-approved, SAF-backed native Download Manager coordinator (Milestone 12).
 *
 * Security & policy guarantees:
 * - Never silently downloads files: every download requires explicit user approval and SAF destination selection.
 * - Hard-blocks dynamic-code / Android package types (.apk, .aab, .dex, .jar, .so).
 * - Requires explicit dangerous-file confirmation for high-risk executables/scripts.
 * - Enforces maximum download size caps both from declared Content-Length and while streaming.
 * - Persists profile-isolated history with sanitized URLs (secrets/tokens stripped).
 * - Runs only in foreground coroutine scope (no unapproved background execution services).
 */
class BrowserDownloadCoordinator(
  private val persistence: BrowserFilePersistenceRepository,
  private val transport: DownloadTransport,
  private val destinationWriter: DownloadDestinationWriter,
  private val dispatchers: DispatcherProvider = DefaultDispatcherProvider(),
  private val httpsOnlyProvider: () -> Boolean = { true },
  private val cookieHeaderProvider: suspend (profileId: String, url: String) -> String? = { _, _ -> null },
  private val maxDownloadSizeBytes: Long = BrowserFileSecurityPolicy.MAX_DOWNLOAD_SIZE_BYTES,
  private val clock: () -> Long = { System.currentTimeMillis() },
  scope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatchers.io),
) {
  private val downloadScope: CoroutineScope = scope
  private val activeJobs = ConcurrentHashMap<String, Job>()
  private val pendingRequestsById = ConcurrentHashMap<String, PendingDownloadRequest>()
  private val pendingInMemoryPayloads = ConcurrentHashMap<String, ByteArray>()

  private val _uiState = MutableStateFlow(DownloadUiState())
  val uiState: StateFlow<DownloadUiState> = _uiState.asStateFlow()

  fun observeDownloadsForProfile(profileId: String): Flow<List<BrowserDownloadItem>> =
    persistence.observeDownloadsForProfile(profileId).map { list ->
      list.map(BrowserDownloadItem::fromEntity)
    }

  suspend fun onInMemoryDownloadRequested(
    profileId: String,
    tabId: String,
    sourceUrl: String,
    payloadBytes: ByteArray,
    contentDisposition: String?,
    mimeType: String?,
  ): PendingDownloadRequest? {
    val httpsOnly = httpsOnlyProvider()
    val now = clock()
    val origin = BrowserFileSecurityPolicy.extractOrigin(sourceUrl)
    val sanitizedUrl = BrowserFileSecurityPolicy.sanitizeUrlForStorage(sourceUrl)
    val cleanMime = BrowserFileSecurityPolicy.normalizeMimeType(mimeType)
    val suggested = BrowserFileSecurityPolicy.detectFilename(sourceUrl, contentDisposition, cleanMime)
    val existingNames = persistence.getDownloadsForProfile(profileId).map { it.resolvedFilename }
    val resolvedName = BrowserFileSecurityPolicy.resolveDuplicateFilename(suggested, existingNames)
    val byteLength = payloadBytes.size.toLong()

    val isAllowedBlob = com.uab.core.UrlNormalizer.isSafeBlobNavigationUrl(
      rawUrl = sourceUrl,
      isForMainFrame = false,
      httpsOnly = httpsOnly,
    )
    if (!isAllowedBlob) {
      persistBlockedDownload(
        profileId = profileId,
        tabId = tabId,
        origin = origin,
        sanitizedUrl = sanitizedUrl,
        suggested = suggested,
        resolved = resolvedName,
        mimeType = cleanMime,
        contentLength = byteLength,
        isDangerous = false,
        reason = "Unsupported or unsafe blob download origin.",
        now = now,
      )
      return null
    }

    if (byteLength > maxDownloadSizeBytes) {
      val maxMb = maxDownloadSizeBytes / (1024L * 1024L)
      persistBlockedDownload(
        profileId = profileId,
        tabId = tabId,
        origin = origin,
        sanitizedUrl = sanitizedUrl,
        suggested = suggested,
        resolved = resolvedName,
        mimeType = cleanMime,
        contentLength = byteLength,
        isDangerous = false,
        reason = "File size exceeds the $maxMb MB download limit.",
        now = now,
      )
      return null
    }

    val classification = BrowserFileSecurityPolicy.classifyDangerousDownload(resolvedName, cleanMime)
    if (classification.isHardBlocked) {
      persistBlockedDownload(
        profileId = profileId,
        tabId = tabId,
        origin = origin,
        sanitizedUrl = sanitizedUrl,
        suggested = suggested,
        resolved = resolvedName,
        mimeType = cleanMime,
        contentLength = byteLength,
        isDangerous = true,
        reason = classification.reason ?: "Blocked dangerous file type.",
        now = now,
      )
      return null
    }

    val request = PendingDownloadRequest(
      requestId = "dl_${UUID.randomUUID()}",
      profileId = profileId,
      tabId = tabId,
      origin = origin,
      rawDownloadUrl = sourceUrl,
      sanitizedUrl = sanitizedUrl,
      userAgent = null,
      suggestedFilename = suggested,
      resolvedFilename = resolvedName,
      mimeType = cleanMime,
      contentLength = byteLength,
      isDangerous = classification.isDangerous,
      dangerReason = classification.reason,
      createdAtMillis = now,
    )
    pendingInMemoryPayloads[request.requestId] = payloadBytes
    pendingRequestsById[request.requestId] = request
    _uiState.update {
      it.copy(
        pendingRequest = request,
        errorBannerMessage = null,
        statusBannerMessage = null,
      )
    }
    return request
  }

  fun onInMemoryDownloadRequestedAsync(
    profileId: String,
    tabId: String,
    sourceUrl: String,
    payloadBytes: ByteArray,
    contentDisposition: String?,
    mimeType: String?,
  ) {
    downloadScope.launch {
      onInMemoryDownloadRequested(
        profileId = profileId,
        tabId = tabId,
        sourceUrl = sourceUrl,
        payloadBytes = payloadBytes,
        contentDisposition = contentDisposition,
        mimeType = mimeType,
      )
    }
  }

  suspend fun onDownloadRequested(
    profileId: String,
    tabId: String,
    url: String,
    userAgent: String?,
    contentDisposition: String?,
    mimeType: String?,
    contentLength: Long,
  ): PendingDownloadRequest? {
    val httpsOnly = httpsOnlyProvider()
    val now = clock()
    val origin = BrowserFileSecurityPolicy.extractOrigin(url)
    val sanitizedUrl = BrowserFileSecurityPolicy.sanitizeUrlForStorage(url)
    val cleanMime = BrowserFileSecurityPolicy.normalizeMimeType(mimeType)
    val suggested = BrowserFileSecurityPolicy.detectFilename(url, contentDisposition, cleanMime)
    val existingNames = persistence.getDownloadsForProfile(profileId).map { it.resolvedFilename }
    val resolvedName = BrowserFileSecurityPolicy.resolveDuplicateFilename(suggested, existingNames)

    val urlError = BrowserFileSecurityPolicy.validateDownloadUrl(url, httpsOnly)
    if (urlError != null) {
      persistBlockedDownload(
        profileId = profileId,
        tabId = tabId,
        origin = origin,
        sanitizedUrl = sanitizedUrl,
        suggested = suggested,
        resolved = resolvedName,
        mimeType = cleanMime,
        contentLength = contentLength,
        isDangerous = false,
        reason = urlError,
        now = now,
      )
      return null
    }

    if (contentLength > maxDownloadSizeBytes) {
      val maxMb = maxDownloadSizeBytes / (1024L * 1024L)
      persistBlockedDownload(
        profileId = profileId,
        tabId = tabId,
        origin = origin,
        sanitizedUrl = sanitizedUrl,
        suggested = suggested,
        resolved = resolvedName,
        mimeType = cleanMime,
        contentLength = contentLength,
        isDangerous = false,
        reason = "File size exceeds the $maxMb MB download limit.",
        now = now,
      )
      return null
    }

    val classification = BrowserFileSecurityPolicy.classifyDangerousDownload(resolvedName, cleanMime)
    if (classification.isHardBlocked) {
      persistBlockedDownload(
        profileId = profileId,
        tabId = tabId,
        origin = origin,
        sanitizedUrl = sanitizedUrl,
        suggested = suggested,
        resolved = resolvedName,
        mimeType = cleanMime,
        contentLength = contentLength,
        isDangerous = true,
        reason = classification.reason ?: "Blocked dangerous file type.",
        now = now,
      )
      return null
    }

    val request = PendingDownloadRequest(
      requestId = "dl_${UUID.randomUUID()}",
      profileId = profileId,
      tabId = tabId,
      origin = origin,
      rawDownloadUrl = url,
      sanitizedUrl = sanitizedUrl,
      userAgent = userAgent,
      suggestedFilename = suggested,
      resolvedFilename = resolvedName,
      mimeType = cleanMime,
      contentLength = contentLength.coerceAtLeast(-1L),
      isDangerous = classification.isDangerous,
      dangerReason = classification.reason,
      createdAtMillis = now,
    )
    pendingRequestsById[request.requestId] = request
    _uiState.update {
      it.copy(
        pendingRequest = request,
        errorBannerMessage = null,
        statusBannerMessage = null,
      )
    }
    return request
  }

  fun onDownloadRequestedAsync(
    profileId: String,
    tabId: String,
    url: String,
    userAgent: String?,
    contentDisposition: String?,
    mimeType: String?,
    contentLength: Long,
  ) {
    downloadScope.launch {
      onDownloadRequested(
        profileId = profileId,
        tabId = tabId,
        url = url,
        userAgent = userAgent,
        contentDisposition = contentDisposition,
        mimeType = mimeType,
        contentLength = contentLength,
      )
    }
  }

  suspend fun declinePendingDownload(
    requestId: String,
    reason: String = "Download cancelled by user.",
  ) {
    val req = pendingRequestsById.remove(requestId) ?: return
    pendingInMemoryPayloads.remove(requestId)
    clearPendingIfMatches(requestId)
    val now = clock()
    val item = BrowserDownloadItem(
      id = req.requestId,
      profileId = req.profileId,
      tabId = req.tabId,
      origin = req.origin,
      sanitizedUrl = req.sanitizedUrl,
      suggestedFilename = req.suggestedFilename,
      resolvedFilename = req.resolvedFilename,
      mimeType = req.mimeType,
      totalBytes = req.contentLength.coerceAtLeast(0L),
      downloadedBytes = 0L,
      status = DownloadStatus.CANCELLED,
      destinationUri = null,
      isDangerousType = req.isDangerous,
      errorMessage = reason,
      createdAtMillis = req.createdAtMillis,
      updatedAtMillis = now,
      completedAtMillis = now,
    )
    persistence.upsertDownload(item.toEntity())
    _uiState.update { it.copy(statusBannerMessage = reason) }
  }

  fun startApprovedDownload(
    requestId: String,
    destinationUri: Uri,
    dangerousRiskConfirmed: Boolean = false,
  ): Job? {
    val req = pendingRequestsById.remove(requestId) ?: return null
    clearPendingIfMatches(requestId)

    if (req.isDangerous && !dangerousRiskConfirmed) {
      pendingInMemoryPayloads.remove(req.requestId)
      downloadScope.launch {
        persistBlockedDownload(
          profileId = req.profileId,
          tabId = req.tabId,
          origin = req.origin,
          sanitizedUrl = req.sanitizedUrl,
          suggested = req.suggestedFilename,
          resolved = req.resolvedFilename,
          mimeType = req.mimeType,
          contentLength = req.contentLength,
          isDangerous = true,
          reason = "Dangerous file download declined without explicit risk confirmation.",
          now = clock(),
          idOverride = req.requestId,
        )
      }
      return null
    }

    if (destinationUri.scheme?.lowercase() != "content") {
      pendingInMemoryPayloads.remove(req.requestId)
      downloadScope.launch {
        persistFailedDownload(
          req = req,
          destinationUri = null,
          downloadedBytes = 0L,
          totalBytes = req.contentLength.coerceAtLeast(0L),
          errorMessage = "Invalid destination URI. Downloads require a user-selected SAF content:// destination.",
        )
      }
      return null
    }

    val job = downloadScope.launch {
      executeForegroundDownload(req, destinationUri)
    }
    activeJobs[req.requestId] = job
    job.invokeOnCompletion {
      activeJobs.remove(req.requestId)
    }
    return job
  }

  fun cancelActiveDownload(downloadId: String) {
    val job = activeJobs.remove(downloadId)
    if (job != null) {
      job.cancel(CancellationException("Download cancelled by user."))
    } else {
      downloadScope.launch {
        val existing = persistence.getDownloadById(downloadId) ?: return@launch
        val item = BrowserDownloadItem.fromEntity(existing)
        if (item.isActive) {
          val now = clock()
          val updated = item.copy(
            status = DownloadStatus.CANCELLED,
            errorMessage = "Download cancelled by user.",
            updatedAtMillis = now,
            completedAtMillis = now,
          )
          persistence.upsertDownload(updated.toEntity())
          removeActiveItem(downloadId)
        }
      }
    }
  }

  fun cancelPendingDownloadsForProfile(profileId: String) {
    val matchingIds = pendingRequestsById.values
      .filter { it.profileId == profileId }
      .map { it.requestId }
    matchingIds.forEach { reqId ->
      pendingRequestsById.remove(reqId)
      pendingInMemoryPayloads.remove(reqId)
      clearPendingIfMatches(reqId)
    }
    val pending = _uiState.value.pendingRequest
    if (pending != null && pending.profileId == profileId) {
      pendingRequestsById.remove(pending.requestId)
      pendingInMemoryPayloads.remove(pending.requestId)
      clearPendingIfMatches(pending.requestId)
    }
  }

  fun cancelPendingDownloadsForTab(profileId: String, tabId: String) {
    val matchingIds = pendingRequestsById.values
      .filter { it.profileId == profileId && it.tabId == tabId }
      .map { it.requestId }
    matchingIds.forEach { reqId ->
      pendingRequestsById.remove(reqId)
      pendingInMemoryPayloads.remove(reqId)
      clearPendingIfMatches(reqId)
    }
    val pending = _uiState.value.pendingRequest
    if (pending != null && pending.profileId == profileId && pending.tabId == tabId) {
      pendingRequestsById.remove(pending.requestId)
      pendingInMemoryPayloads.remove(pending.requestId)
      clearPendingIfMatches(pending.requestId)
    }
  }

  fun cancelDownloadsForProfile(profileId: String) {
    val toCancel = _uiState.value.activeDownloads.values
      .filter { it.profileId == profileId }
      .map { it.id }
    toCancel.forEach(::cancelActiveDownload)
    cancelPendingDownloadsForProfile(profileId)
  }

  suspend fun deleteDownload(downloadId: String) {
    cancelActiveDownload(downloadId)
    persistence.deleteDownload(downloadId)
  }

  suspend fun clearFinishedDownloads(profileId: String) {
    persistence.clearFinishedDownloadsForProfile(profileId)
  }

  suspend fun deleteDownloadsForProfile(profileId: String) {
    cancelDownloadsForProfile(profileId)
    persistence.deleteDownloadsForProfile(profileId)
  }

  fun dismissBanners() {
    _uiState.update { it.copy(statusBannerMessage = null, errorBannerMessage = null) }
  }

  private suspend fun executeForegroundDownload(
    req: PendingDownloadRequest,
    destinationUri: Uri,
  ) {
    var currentItem = BrowserDownloadItem(
      id = req.requestId,
      profileId = req.profileId,
      tabId = req.tabId,
      origin = req.origin,
      sanitizedUrl = req.sanitizedUrl,
      suggestedFilename = req.suggestedFilename,
      resolvedFilename = req.resolvedFilename,
      mimeType = req.mimeType,
      totalBytes = req.contentLength.coerceAtLeast(0L),
      downloadedBytes = 0L,
      status = DownloadStatus.DOWNLOADING,
      destinationUri = destinationUri.toString(),
      isDangerousType = req.isDangerous,
      errorMessage = null,
      createdAtMillis = req.createdAtMillis,
      updatedAtMillis = clock(),
      completedAtMillis = null,
    )
    updateActiveItem(currentItem)
    persistence.upsertDownload(currentItem.toEntity())

    val inMemoryBytes = pendingInMemoryPayloads.remove(req.requestId)
    var streamResponse: DownloadStreamResponse? = null
    try {
      streamResponse = if (inMemoryBytes != null) {
        DownloadStreamResponse(
          inputStream = inMemoryBytes.inputStream(),
          contentLength = inMemoryBytes.size.toLong(),
          resolvedMimeType = req.mimeType,
          closeConnection = {},
        )
      } else {
        val cookieHeader = cookieHeaderProvider(req.profileId, req.rawDownloadUrl)
        withContext(dispatchers.io) {
          transport.openStream(
            url = req.rawDownloadUrl,
            userAgent = req.userAgent,
            httpsOnly = httpsOnlyProvider(),
            cookieHeader = cookieHeader,
          )
        }
      }

      val resolvedMime = streamResponse.resolvedMimeType
        ?.takeIf { it.isNotBlank() }
        ?.let(BrowserFileSecurityPolicy::normalizeMimeType)
        ?: req.mimeType

      // Re-validate actual server-reported MIME type to block spoofed dangerous payloads.
      val postHeaderClassification = BrowserFileSecurityPolicy.classifyDangerousDownload(
        filename = req.resolvedFilename,
        mimeType = resolvedMime,
      )
      if (postHeaderClassification.isHardBlocked) {
        throw IOException(postHeaderClassification.reason ?: "Blocked dangerous MIME type '$resolvedMime'.")
      }

      val totalBytes = if (streamResponse.contentLength > 0L) {
        streamResponse.contentLength
      } else {
        req.contentLength.coerceAtLeast(0L)
      }
      if (totalBytes > maxDownloadSizeBytes) {
        val maxMb = maxDownloadSizeBytes / (1024L * 1024L)
        throw IOException("Download exceeds the $maxMb MB size limit.")
      }

      currentItem = currentItem.copy(
        mimeType = resolvedMime,
        totalBytes = totalBytes,
        updatedAtMillis = clock(),
      )
      updateActiveItem(currentItem)
      persistence.upsertDownload(currentItem.toEntity())

      var totalWritten = 0L
      var lastPersistAt = clock()
      val buffer = ByteArray(16 * 1024)

      streamResponse.inputStream.use { input ->
        destinationWriter.openOutputStream(destinationUri).use { output ->
          while (true) {
            coroutineContext.ensureActive()
            val bytesRead = input.read(buffer)
            if (bytesRead == -1) break
            totalWritten += bytesRead
            if (totalWritten > maxDownloadSizeBytes) {
              val maxMb = maxDownloadSizeBytes / (1024L * 1024L)
              throw IOException("Download aborted: transferred size exceeded $maxMb MB limit.")
            }
            output.write(buffer, 0, bytesRead)

            val now = clock()
            if (now - lastPersistAt >= 150L || (totalBytes > 0L && totalWritten >= totalBytes)) {
              currentItem = currentItem.copy(
                downloadedBytes = totalWritten,
                totalBytes = if (totalBytes > 0L) totalBytes else totalWritten,
                updatedAtMillis = now,
              )
              updateActiveItem(currentItem)
              persistence.upsertDownload(currentItem.toEntity())
              lastPersistAt = now
            }
          }
          output.flush()
        }
      }

      val completedAt = clock()
      val finished = currentItem.copy(
        downloadedBytes = totalWritten,
        totalBytes = if (totalBytes > 0L) totalBytes else totalWritten,
        status = DownloadStatus.COMPLETED,
        updatedAtMillis = completedAt,
        completedAtMillis = completedAt,
        errorMessage = null,
      )
      persistence.upsertDownload(finished.toEntity())
      removeActiveItem(req.requestId)
      _uiState.update {
        it.copy(
          statusBannerMessage = "Downloaded ${finished.resolvedFilename}.",
          errorBannerMessage = null,
        )
      }
    } catch (ce: CancellationException) {
      val cancelledAt = clock()
      val cancelled = currentItem.copy(
        status = DownloadStatus.CANCELLED,
        errorMessage = ce.message ?: "Download cancelled by user.",
        updatedAtMillis = cancelledAt,
        completedAtMillis = cancelledAt,
      )
      runCatching { persistence.upsertDownload(cancelled.toEntity()) }
      removeActiveItem(req.requestId)
      _uiState.update {
        it.copy(statusBannerMessage = "Cancelled download: ${cancelled.resolvedFilename}.")
      }
      throw ce
    } catch (t: Throwable) {
      val errorMsg = t.message?.takeIf { it.isNotBlank() } ?: "Download failed due to a network or storage error."
      persistFailedDownload(
        req = req,
        destinationUri = destinationUri.toString(),
        downloadedBytes = currentItem.downloadedBytes,
        totalBytes = currentItem.totalBytes,
        errorMessage = errorMsg,
      )
    } finally {
      runCatching { streamResponse?.closeConnection?.invoke() }
    }
  }

  private suspend fun persistBlockedDownload(
    profileId: String,
    tabId: String,
    origin: String,
    sanitizedUrl: String,
    suggested: String,
    resolved: String,
    mimeType: String,
    contentLength: Long,
    isDangerous: Boolean,
    reason: String,
    now: Long,
    idOverride: String? = null,
  ) {
    val item = BrowserDownloadItem(
      id = idOverride ?: "dl_${UUID.randomUUID()}",
      profileId = profileId,
      tabId = tabId,
      origin = origin,
      sanitizedUrl = sanitizedUrl,
      suggestedFilename = suggested,
      resolvedFilename = resolved,
      mimeType = mimeType,
      totalBytes = contentLength.coerceAtLeast(0L),
      downloadedBytes = 0L,
      status = DownloadStatus.BLOCKED,
      destinationUri = null,
      isDangerousType = isDangerous,
      errorMessage = reason,
      createdAtMillis = now,
      updatedAtMillis = now,
      completedAtMillis = now,
    )
    persistence.upsertDownload(item.toEntity())
    _uiState.update { it.copy(errorBannerMessage = reason) }
  }

  private suspend fun persistFailedDownload(
    req: PendingDownloadRequest,
    destinationUri: String?,
    downloadedBytes: Long,
    totalBytes: Long,
    errorMessage: String,
  ) {
    val now = clock()
    val failed = BrowserDownloadItem(
      id = req.requestId,
      profileId = req.profileId,
      tabId = req.tabId,
      origin = req.origin,
      sanitizedUrl = req.sanitizedUrl,
      suggestedFilename = req.suggestedFilename,
      resolvedFilename = req.resolvedFilename,
      mimeType = req.mimeType,
      totalBytes = totalBytes,
      downloadedBytes = downloadedBytes,
      status = DownloadStatus.FAILED,
      destinationUri = destinationUri,
      isDangerousType = req.isDangerous,
      errorMessage = errorMessage,
      createdAtMillis = req.createdAtMillis,
      updatedAtMillis = now,
      completedAtMillis = now,
    )
    persistence.upsertDownload(failed.toEntity())
    removeActiveItem(req.requestId)
    _uiState.update { it.copy(errorBannerMessage = "${req.resolvedFilename}: $errorMessage") }
  }

  private fun updateActiveItem(item: BrowserDownloadItem) {
    _uiState.update { state ->
      state.copy(activeDownloads = state.activeDownloads + (item.id to item))
    }
  }

  private fun removeActiveItem(downloadId: String) {
    _uiState.update { state ->
      state.copy(activeDownloads = state.activeDownloads - downloadId)
    }
  }

  fun currentPendingRequest(): PendingDownloadRequest? =
    _uiState.value.pendingRequest ?: pendingRequestsById.values.firstOrNull()

  fun hasActiveOrPendingForTab(profileId: String, tabId: String): Boolean {
    val hasPending = pendingRequestsById.values.any { it.profileId == profileId && it.tabId == tabId }
    if (hasPending) return true
    return _uiState.value.activeDownloads.values.any {
      it.profileId == profileId &&
        it.tabId == tabId &&
        (it.status == DownloadStatus.AWAITING_APPROVAL ||
          it.status == DownloadStatus.AWAITING_DESTINATION ||
          it.status == DownloadStatus.DOWNLOADING)
    }
  }

  private fun clearPendingIfMatches(requestId: String) {
    _uiState.update { state ->
      if (state.pendingRequest?.requestId == requestId) {
        state.copy(pendingRequest = null)
      } else {
        state
      }
    }
  }

  companion object {
    fun readDefaultCookieHeader(url: String): String? =
      runCatching { CookieManager.getInstance()?.getCookie(url) }.getOrNull()
  }
}
