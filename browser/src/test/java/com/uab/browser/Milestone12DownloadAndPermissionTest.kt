package com.uab.browser

import android.net.Uri
import android.webkit.PermissionRequest
import com.uab.core.DefaultDispatcherProvider
import com.uab.storage.entities.BrowserDownloadEntity
import com.uab.storage.entities.SitePermissionRecordEntity
import com.uab.storage.repository.BrowserFilePersistenceRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone12DownloadAndPermissionTest {

  private class InMemoryBrowserFilePersistenceRepository : BrowserFilePersistenceRepository {
    private val downloads = ConcurrentHashMap<String, BrowserDownloadEntity>()
    private val downloadsFlow = MutableStateFlow<List<BrowserDownloadEntity>>(emptyList())
    private val permissions = ConcurrentHashMap<String, SitePermissionRecordEntity>()
    private val permissionsFlow = MutableStateFlow<List<SitePermissionRecordEntity>>(emptyList())

    override fun observeDownloadsForProfile(profileId: String): Flow<List<BrowserDownloadEntity>> =
      downloadsFlow.map { list -> list.filter { it.profileId == profileId }.sortedByDescending { it.createdAtMillis } }

    override suspend fun getDownloadsForProfile(profileId: String): List<BrowserDownloadEntity> =
      downloads.values.filter { it.profileId == profileId }.sortedByDescending { it.createdAtMillis }

    override suspend fun getDownloadById(id: String): BrowserDownloadEntity? = downloads[id]

    override suspend fun upsertDownload(entity: BrowserDownloadEntity) {
      downloads[entity.id] = entity
      downloadsFlow.value = downloads.values.toList()
    }

    override suspend fun deleteDownload(id: String) {
      downloads.remove(id)
      downloadsFlow.value = downloads.values.toList()
    }

    override suspend fun clearFinishedDownloadsForProfile(profileId: String) {
      val finished = setOf("COMPLETED", "FAILED", "CANCELLED", "BLOCKED")
      downloads.values.filter { it.profileId == profileId && it.status in finished }.forEach { downloads.remove(it.id) }
      downloadsFlow.value = downloads.values.toList()
    }

    override suspend fun deleteDownloadsForProfile(profileId: String) {
      downloads.values.filter { it.profileId == profileId }.forEach { downloads.remove(it.id) }
      downloadsFlow.value = downloads.values.toList()
    }

    override fun observeSitePermissionsForProfile(profileId: String): Flow<List<SitePermissionRecordEntity>> =
      permissionsFlow.map { list -> list.filter { it.profileId == profileId }.sortedByDescending { it.updatedAtMillis } }

    override suspend fun getSitePermissionsForProfile(profileId: String): List<SitePermissionRecordEntity> =
      permissions.values.filter { it.profileId == profileId }.sortedByDescending { it.updatedAtMillis }

    override suspend fun getSitePermission(profileId: String, origin: String, permissionType: String): SitePermissionRecordEntity? =
      permissions.values.firstOrNull { it.profileId == profileId && it.origin == origin && it.permissionType == permissionType }

    override suspend fun upsertSitePermission(entity: SitePermissionRecordEntity) {
      permissions[entity.id] = entity
      permissionsFlow.value = permissions.values.toList()
    }

    override suspend fun revokeSitePermission(profileId: String, origin: String, permissionType: String, timestampMillis: Long) {
      val existing = getSitePermission(profileId, origin, permissionType) ?: return
      upsertSitePermission(existing.copy(decision = "REVOKED", updatedAtMillis = timestampMillis, revokedAtMillis = timestampMillis))
    }

    override suspend fun revokeAllPermissionsForOrigin(profileId: String, origin: String, timestampMillis: Long) {
      permissions.values.filter { it.profileId == profileId && it.origin == origin }.forEach { rec ->
        upsertSitePermission(rec.copy(decision = "REVOKED", updatedAtMillis = timestampMillis, revokedAtMillis = timestampMillis))
      }
    }

    override suspend fun deleteSitePermissionsForProfile(profileId: String) {
      permissions.values.filter { it.profileId == profileId }.forEach { permissions.remove(it.id) }
      permissionsFlow.value = permissions.values.toList()
    }
  }

  private lateinit var repo: InMemoryBrowserFilePersistenceRepository

  @Before
  fun setUp() {
    repo = InMemoryBrowserFilePersistenceRepository()
  }

  private class RecordingPermissionResponder(
    override val rawRequestIdentity: Any = Any(),
  ) : SingleUsePermissionResponder {
    private val calls = AtomicInteger(0)
    var granted = false
    var denied = false
    val callCount: Int get() = calls.get()
    override val isCompleted: Boolean get() = calls.get() > 0

    override fun grant() {
      calls.incrementAndGet()
      granted = true
    }

    override fun deny() {
      calls.incrementAndGet()
      denied = true
    }
  }

  @Test
  fun `filename detection sanitization duplicate resolution and sensitive URL redaction work securely`() {
    // Content-Disposition RFC 5987 & standard
    assertEquals(
      "quarterly report.pdf",
      BrowserFileSecurityPolicy.detectFilename(
        url = "https://docs.example.com/dl?id=1",
        contentDisposition = "attachment; filename*=UTF-8''quarterly%20report.pdf",
        mimeType = "application/pdf",
      ),
    )
    assertEquals(
      "invoice_2026.csv",
      BrowserFileSecurityPolicy.detectFilename(
        url = "https://docs.example.com/dl?id=2",
        contentDisposition = "attachment; filename=\"invoice_2026.csv\"",
        mimeType = "text/csv",
      ),
    )

    // Traversal, BiDi overrides, control chars, reserved symbols stripped
    val sanitized = BrowserFileSecurityPolicy.sanitizeFilename("../../\u202Esecret:file*name?.pdf", "application/pdf")
    assertFalse(sanitized.contains(".."))
    assertFalse(sanitized.contains("/"))
    assertFalse(sanitized.contains(":"))
    assertFalse(sanitized.contains("\u202E"))
    assertTrue(sanitized.endsWith(".pdf"))

    // Duplicate filename resolution
    val existing = listOf("report.pdf", "report (1).pdf")
    assertEquals("report (2).pdf", BrowserFileSecurityPolicy.resolveDuplicateFilename("report.pdf", existing))

    // Sensitive query parameters and userinfo stripped from stored URL
    val cleanedUrl = BrowserFileSecurityPolicy.sanitizeUrlForStorage(
      "https://user:pass@files.example.com/dl/file.pdf?token=abc123&page=2&api_key=xyz#frag"
    )
    assertFalse(cleanedUrl.contains("user:pass"))
    assertFalse(cleanedUrl.contains("abc123"))
    assertFalse(cleanedUrl.contains("xyz"))
    assertFalse(cleanedUrl.contains("#frag"))
    assertTrue(cleanedUrl.contains("token=[REDACTED]"))
    assertTrue(cleanedUrl.contains("page=2"))
  }

  @Test
  fun `download coordinator hard-blocks apk dex jar so and requires explicit confirmation for dangerous scripts`() = runBlocking {
    val written = ByteArrayOutputStream()
    val coordinator = BrowserDownloadCoordinator(
      persistence = repo,
      transport = object : DownloadTransport {
        override suspend fun openStream(url: String, userAgent: String?, httpsOnly: Boolean, cookieHeader: String?): DownloadStreamResponse {
          val bytes = "echo hello".toByteArray()
          return DownloadStreamResponse(
            inputStream = ByteArrayInputStream(bytes),
            contentLength = bytes.size.toLong(),
            resolvedMimeType = "text/plain",
            closeConnection = {},
          )
        }
      },
      destinationWriter = object : DownloadDestinationWriter {
        override suspend fun openOutputStream(destinationUri: Uri): OutputStream = written
      },
      scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    )

    // 1. APK is hard-blocked and persisted as BLOCKED
    val apkReq = coordinator.onDownloadRequested(
      profileId = "profile_1",
      tabId = "tab_1",
      url = "https://untrusted.example.com/app.apk?token=secret999",
      userAgent = null,
      contentDisposition = null,
      mimeType = "application/vnd.android.package-archive",
      contentLength = 1024L,
    )
    assertNull(apkReq)
    val history = repo.getDownloadsForProfile("profile_1")
    assertEquals(1, history.size)
    assertEquals("BLOCKED", history.first().status)
    assertFalse(history.first().sanitizedUrl.contains("secret999"))

    // 2. Shell script (.sh) is flagged dangerous and cannot start without dangerousRiskConfirmed = true
    val shReq = coordinator.onDownloadRequested(
      profileId = "profile_1",
      tabId = "tab_1",
      url = "https://scripts.example.com/setup.sh",
      userAgent = null,
      contentDisposition = null,
      mimeType = "application/x-sh",
      contentLength = 10L,
    )
    assertNotNull(shReq)
    assertTrue(shReq!!.isDangerous)

    val safUri = Uri.parse("content://com.android.externalstorage.documents/document/setup.sh")
    val unconfirmedJob = coordinator.startApprovedDownload(
      requestId = shReq.requestId,
      destinationUri = safUri,
      dangerousRiskConfirmed = false,
    )
    assertNull(unconfirmedJob)
    assertEquals("BLOCKED", repo.getDownloadById(shReq.requestId)?.status)

    // 3. Re-requesting and explicitly confirming dangerous risk downloads cleanly
    val shReq2 = coordinator.onDownloadRequested(
      profileId = "profile_1",
      tabId = "tab_1",
      url = "https://scripts.example.com/setup.sh",
      userAgent = null,
      contentDisposition = null,
      mimeType = "application/x-sh",
      contentLength = 10L,
    )!!
    assertEquals("setup (1).sh", shReq2.resolvedFilename)
    val confirmedJob = coordinator.startApprovedDownload(
      requestId = shReq2.requestId,
      destinationUri = safUri,
      dangerousRiskConfirmed = true,
    )
    assertNotNull(confirmedJob)
    confirmedJob!!.join()

    val saved = repo.getDownloadById(shReq2.requestId)
    assertEquals("COMPLETED", saved?.status)
    assertEquals("echo hello", written.toString(Charsets.UTF_8.name()))
  }

  @Test
  fun `download lifecycle handles progress completion failure cancellation size cap and profile isolation`() = runBlocking {
    val payload = ByteArray(32 * 1024) { (it % 251).toByte() }
    val written = ByteArrayOutputStream()
    val slowStreamStarted = java.util.concurrent.CountDownLatch(1)

    val transport = object : DownloadTransport {
      override suspend fun openStream(url: String, userAgent: String?, httpsOnly: Boolean, cookieHeader: String?): DownloadStreamResponse {
        return when {
          url.contains("fail.pdf") -> throw IOException("Simulated HTTP 500 error")
          url.contains("slow.bin") -> {
            slowStreamStarted.countDown()
            val blockingInput = object : InputStream() {
              private var sent = 0
              override fun read(): Int {
                Thread.sleep(25)
                return if (sent++ < 4096) 1 else -1
              }
              override fun read(b: ByteArray, off: Int, len: Int): Int {
                Thread.sleep(25)
                if (sent >= 64 * 1024) return -1
                val chunk = minOf(len, 512)
                sent += chunk
                return chunk
              }
            }
            DownloadStreamResponse(blockingInput, 64 * 1024L, "application/octet-stream") {}
          }
          else -> DownloadStreamResponse(
            inputStream = ByteArrayInputStream(payload),
            contentLength = payload.size.toLong(),
            resolvedMimeType = "application/pdf",
            closeConnection = {},
          )
        }
      }
    }

    val coordinator = BrowserDownloadCoordinator(
      persistence = repo,
      transport = transport,
      destinationWriter = object : DownloadDestinationWriter {
        override suspend fun openOutputStream(destinationUri: Uri): OutputStream = written
      },
      dispatchers = DefaultDispatcherProvider(),
      maxDownloadSizeBytes = 100 * 1024L,
    )

    // 1. Oversized declared file is immediately blocked
    val oversized = coordinator.onDownloadRequested(
      profileId = "profile_a",
      tabId = "tab_1",
      url = "https://cdn.example.com/huge.pdf",
      userAgent = null,
      contentDisposition = null,
      mimeType = "application/pdf",
      contentLength = 200 * 1024L,
    )
    assertNull(oversized)

    // 2. Normal PDF completes cleanly and writes exact bytes to SAF destination
    val okReq = coordinator.onDownloadRequested(
      profileId = "profile_a",
      tabId = "tab_1",
      url = "https://cdn.example.com/manual.pdf",
      userAgent = null,
      contentDisposition = null,
      mimeType = "application/pdf",
      contentLength = payload.size.toLong(),
    )!!
    val safUri = Uri.parse("content://com.android.externalstorage.documents/document/manual.pdf")
    val okJob = coordinator.startApprovedDownload(okReq.requestId, safUri)!!
    okJob.join()
    val completed = repo.getDownloadById(okReq.requestId)!!
    assertEquals("COMPLETED", completed.status)
    assertEquals(payload.size.toLong(), completed.downloadedBytes)
    assertEquals(payload.size, written.size())

    // 3. Transport failure persists FAILED status with clear error message
    val failReq = coordinator.onDownloadRequested(
      profileId = "profile_a",
      tabId = "tab_1",
      url = "https://cdn.example.com/fail.pdf",
      userAgent = null,
      contentDisposition = null,
      mimeType = "application/pdf",
      contentLength = 100L,
    )!!
    val failJob = coordinator.startApprovedDownload(failReq.requestId, safUri)!!
    failJob.join()
    val failed = repo.getDownloadById(failReq.requestId)!!
    assertEquals("FAILED", failed.status)
    assertTrue(failed.errorMessage!!.contains("500"))

    // 4. Mid-stream user cancellation persists CANCELLED cleanly
    val cancelReq = coordinator.onDownloadRequested(
      profileId = "profile_b",
      tabId = "tab_2",
      url = "https://cdn.example.com/slow.bin",
      userAgent = null,
      contentDisposition = null,
      mimeType = "application/octet-stream",
      contentLength = 64 * 1024L,
    )!!
    val cancelJob = coordinator.startApprovedDownload(
      cancelReq.requestId,
      Uri.parse("content://com.android.externalstorage.documents/document/slow.bin"),
      dangerousRiskConfirmed = true,
    )!!
    slowStreamStarted.await()
    delay(40)
    coordinator.cancelActiveDownload(cancelReq.requestId)
    cancelJob.join()
    val cancelled = repo.getDownloadById(cancelReq.requestId)!!
    assertEquals("CANCELLED", cancelled.status)

    // 5. Profile isolation: profile_a and profile_b histories are strictly separated
    val aDownloads = repo.getDownloadsForProfile("profile_a")
    val bDownloads = repo.getDownloadsForProfile("profile_b")
    assertTrue(aDownloads.all { it.profileId == "profile_a" })
    assertEquals(1, bDownloads.size)
    assertEquals("profile_b", bDownloads.first().profileId)
  }

  @Test
  fun `website permissions require explicit approval respect Android runtime grants support revocation and never auto-grant`() = runBlocking {
    val revokedGeoOrigins = mutableListOf<String>()
    val coordinator = BrowserPermissionCoordinator(
      persistence = repo,
      activeProfileIdProvider = { "profile_a" },
      onGeolocationOriginRevoked = { origin -> revokedGeoOrigins += origin },
      scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    )

    // 1. Camera + Microphone request is NEVER auto-granted; waits for explicit user approval
    val mediaResponder = RecordingPermissionResponder()
    assertTrue(
      coordinator.onMediaPermissionRequested(
        profileId = "profile_a",
        tabId = "tab_1",
        webViewInstanceId = "wv_1",
        navigationGeneration = 1L,
        originUrl = "https://meet.example.com/room/42",
        resources = arrayOf(
          PermissionRequest.RESOURCE_VIDEO_CAPTURE,
          PermissionRequest.RESOURCE_AUDIO_CAPTURE,
        ),
        responder = mediaResponder,
      )
    )
    assertFalse(mediaResponder.isCompleted)
    val pendingMedia = coordinator.uiState.value.pendingRequest!!
    assertEquals("https://meet.example.com", pendingMedia.origin)
    assertEquals(
      setOf(WebsitePermissionType.CAMERA, WebsitePermissionType.MICROPHONE),
      pendingMedia.permissions,
    )

    // Approve with Android permissions granted -> calls grant() exactly once and records in Room
    assertTrue(
      coordinator.approvePendingRequest(
        requestId = pendingMedia.requestId,
        androidPermissionsGranted = true,
        currentNavigationGeneration = 1L,
      )
    )
    assertEquals(1, mediaResponder.callCount)
    assertTrue(mediaResponder.granted)
    assertEquals(2, repo.getSitePermissionsForProfile("profile_a").size)

    // 2. Second request from SAME origin still prompts explicitly (NEVER auto-granted!)
    val secondMediaResponder = RecordingPermissionResponder()
    assertTrue(
      coordinator.onMediaPermissionRequested(
        profileId = "profile_a",
        tabId = "tab_1",
        webViewInstanceId = "wv_1",
        navigationGeneration = 1L,
        originUrl = "https://meet.example.com/room/42",
        resources = arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE),
        responder = secondMediaResponder,
      )
    )
    assertFalse(secondMediaResponder.isCompleted)
    assertNotNull(coordinator.uiState.value.pendingRequest)

    // If Android OS runtime permission is denied, WebView request MUST be denied
    val secondReq = coordinator.uiState.value.pendingRequest!!
    assertFalse(
      coordinator.approvePendingRequest(
        requestId = secondReq.requestId,
        androidPermissionsGranted = false,
        currentNavigationGeneration = 1L,
      )
    )
    assertEquals(1, secondMediaResponder.callCount)
    assertTrue(secondMediaResponder.denied)
    assertFalse(secondMediaResponder.granted)

    // 3. Geolocation request approval + revocation
    val geoResponder = RecordingPermissionResponder()
    assertTrue(
      coordinator.onGeolocationPermissionRequested(
        profileId = "profile_a",
        tabId = "tab_1",
        webViewInstanceId = "wv_1",
        navigationGeneration = 2L,
        originUrl = "https://maps.example.com/locate",
        responder = geoResponder,
      )
    )
    val geoReq = coordinator.uiState.value.pendingRequest!!
    coordinator.approvePendingRequest(geoReq.requestId, androidPermissionsGranted = true, currentNavigationGeneration = 2L)
    assertTrue(geoResponder.granted)

    coordinator.revokePermission("profile_a", "https://maps.example.com", WebsitePermissionType.GEOLOCATION)
    val revokedRecord = repo.getSitePermission("profile_a", "https://maps.example.com", "GEOLOCATION")
    assertEquals("REVOKED", revokedRecord?.decision)
    assertEquals(listOf("https://maps.example.com"), revokedGeoOrigins)

    // 4. Request cancellation via onPermissionRequestCanceled and navigation
    val cancelToken = Any()
    val canceledResponder = RecordingPermissionResponder(rawRequestIdentity = cancelToken)
    coordinator.onMediaPermissionRequested(
      profileId = "profile_a",
      tabId = "tab_1",
      webViewInstanceId = "wv_1",
      navigationGeneration = 3L,
      originUrl = "https://call.example.com",
      resources = arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE),
      responder = canceledResponder,
    )
    coordinator.onPermissionRequestCanceled(cancelToken)
    assertEquals(1, canceledResponder.callCount)
    assertTrue(canceledResponder.denied)
    assertNull(coordinator.uiState.value.pendingRequest)

    // 5. Profile isolation: profile_b sees zero records from profile_a
    assertTrue(repo.getSitePermissionsForProfile("profile_b").isEmpty())
  }
}
