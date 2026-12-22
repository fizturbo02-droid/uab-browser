package com.uab.browser

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.uab.core.UrlNormalizer
import com.uab.core.UserAgentMode
import com.uab.diagnostics.InMemoryDiagnosticsLogger
import com.uab.profiles.ProfileKeySanitizer
import com.uab.profiles.ProfileStoreAdapter
import com.uab.storage.entities.BrowserDownloadEntity
import com.uab.storage.entities.SitePermissionRecordEntity
import com.uab.storage.repository.AppSettings
import com.uab.storage.repository.BrowserFilePersistenceRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BlobUrlNavigationAndDownloadTest {

  @Test
  fun `shouldOverrideUrlLoading allows safe web-origin blob URLs without blocking or logging warnings`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val logger = InMemoryDiagnosticsLogger()
    val manager = UabWebViewManager(
      callbacks = noopCallbacks(),
      profileStoreAdapter = fakeProfileStoreAdapter(),
      diagnosticsLogger = logger,
    )

    val webView = manager.getOrCreateWebView(
      context = context,
      tabId = "tab_blob_1",
      profileId = "default_profile",
      profileKey = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY,
      settings = AppSettings(httpsOnly = false, javaScriptEnabled = true),
      userAgentMode = UserAgentMode.DESKTOP,
      targetUrl = "https://flow.google.com/project/9ebfb9f2/tool/3ad5e98f",
    )
    val client = Shadows.shadowOf(webView).webViewClient

    val sandboxedSubframeBlob = requestFor(
      url = "blob:https://1cau5czsnk666yqg40c3wklv8a4ub887hfqilffv8jsmvb041k-h1039199418.scf.usercontent.goog/eac4655c-c01c-4386-9c71-43d148232857",
      isMainFrame = false,
    )
    val mainFrameHttpsBlob = requestFor(
      url = "blob:https://flow.google.com/eac4655c-c01c-4386-9c71-43d148232857",
      isMainFrame = true,
    )
    val opaqueSubframeBlob = requestFor(
      url = "blob:null/4a6c278f-1111-4444-8888-123456789abc",
      isMainFrame = false,
    )
    val httpSubframeBlob = requestFor(
      url = "blob:http://localhost:8080/preview-uuid",
      isMainFrame = false,
    )

    assertFalse("Safe HTTPS subframe blob must be permitted", client.shouldOverrideUrlLoading(webView, sandboxedSubframeBlob))
    assertFalse("Safe HTTPS main-frame blob must be permitted", client.shouldOverrideUrlLoading(webView, mainFrameHttpsBlob))
    assertFalse("Opaque sandboxed iframe blob:null/... must be permitted in subframes", client.shouldOverrideUrlLoading(webView, opaqueSubframeBlob))
    assertFalse("HTTP blob must be permitted when httpsOnly=false", client.shouldOverrideUrlLoading(webView, httpSubframeBlob))

    val blockedEvents = logger.events.value.filter {
      it.actionName == "UNSUPPORTED_SCHEME_BLOCKED" || it.actionName == "HTTPS_ONLY_BLOB_BLOCKED"
    }
    assertTrue("Expected zero blocked scheme events for valid blobs, got: $blockedEvents", blockedEvents.isEmpty())
    manager.destroyAll()
  }

  @Test
  fun `shouldOverrideUrlLoading blocks unsafe blob schemes, main-frame blob null, and http blobs under httpsOnly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val logger = InMemoryDiagnosticsLogger()
    val manager = UabWebViewManager(
      callbacks = noopCallbacks(),
      profileStoreAdapter = fakeProfileStoreAdapter(),
      diagnosticsLogger = logger,
    )

    val webView = manager.getOrCreateWebView(
      context = context,
      tabId = "tab_blob_sec",
      profileId = "default_profile",
      profileKey = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY,
      settings = AppSettings(httpsOnly = true, javaScriptEnabled = true),
      userAgentMode = UserAgentMode.MOBILE,
      targetUrl = "https://flow.google.com",
    )
    val client = Shadows.shadowOf(webView).webViewClient

    val dangerousUrls = listOf(
      requestFor("blob:file:///data/data/secret.txt", isMainFrame = false),
      requestFor("blob:javascript:alert(1)", isMainFrame = false),
      requestFor("blob:content://com.example.provider/secret", isMainFrame = false),
      requestFor("blob:data:text/html,<script>alert(1)</script>", isMainFrame = false),
      requestFor("blob:blob:https://example.com/123", isMainFrame = false),
      requestFor("blob:null/4a6c278f-main", isMainFrame = true),
      requestFor("blob:http://insecure.example.com/uuid", isMainFrame = false),
      requestFor("javascript:alert(1)", isMainFrame = true),
      requestFor("intent://scan/#Intent;scheme=app;end", isMainFrame = true),
    )

    dangerousUrls.forEach { req ->
      assertTrue("Expected ${req.url} (main=${req.isForMainFrame}) to be blocked", client.shouldOverrideUrlLoading(webView, req))
    }

    assertTrue(logger.events.value.any { it.actionName == "HTTPS_ONLY_BLOB_BLOCKED" })
    assertTrue(logger.events.value.any { it.actionName == "UNSUPPORTED_SCHEME_BLOCKED" })
    manager.destroyAll()
  }

  @Test
  fun `UrlNormalizer and BrowserFileSecurityPolicy handle blob https URLs cleanly`() {
    val blobUrl = "blob:https://1cau5.scf.usercontent.goog/eac4655c-c01c-4386-9c71-43d148232857?token=secret999"
    assertEquals("1cau5.scf.usercontent.goog", UrlNormalizer.extractHost(blobUrl))
    assertTrue(UrlNormalizer.isSecureUrl(blobUrl))
    assertFalse(UrlNormalizer.isSecureUrl("blob:http://example.com/uuid"))

    assertEquals("https://1cau5.scf.usercontent.goog", BrowserFileSecurityPolicy.extractOrigin(blobUrl))
    val sanitized = BrowserFileSecurityPolicy.sanitizeUrlForStorage(blobUrl)
    assertTrue(sanitized.startsWith("blob:https://1cau5.scf.usercontent.goog/eac4655c"))
    assertFalse(sanitized.contains("secret999"))
    assertEquals("blob://[blocked]", BrowserFileSecurityPolicy.sanitizeUrlForStorage("blob:file:///etc/passwd"))
  }

  @Test
  fun `BrowserDownloadCoordinator handles in-memory blob payloads through security policy and SAF writer`() = runBlocking {
    val repo = InMemoryDownloadRepo()
    val written = ByteArrayOutputStream()
    val coordinator = BrowserDownloadCoordinator(
      persistence = repo,
      transport = object : DownloadTransport {
        override suspend fun openStream(url: String, userAgent: String?, httpsOnly: Boolean, cookieHeader: String?): DownloadStreamResponse =
          error("Should not hit HTTP transport for resolved in-memory blob payload")
      },
      destinationWriter = object : DownloadDestinationWriter {
        override suspend fun openOutputStream(destinationUri: Uri): OutputStream = written
      },
      httpsOnlyProvider = { true },
      scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    )

    val jsonBytes = """{"workflow":"flow-export","ok":true}""".toByteArray()
    val req = coordinator.onInMemoryDownloadRequested(
      profileId = "default_profile",
      tabId = "tab_1",
      sourceUrl = "blob:https://flow.google.com/eac4655c-c01c-4386-9c71-43d148232857",
      payloadBytes = jsonBytes,
      contentDisposition = "attachment; filename=\"flow-export.json\"",
      mimeType = "application/json",
    )
    assertNotNull(req)
    assertEquals("https://flow.google.com", req!!.origin)
    assertEquals("flow-export.json", req.resolvedFilename)
    assertFalse(req.isDangerous)

    val job = coordinator.startApprovedDownload(
      requestId = req.requestId,
      destinationUri = Uri.parse("content://com.android.externalstorage.documents/document/flow-export.json"),
    )
    assertNotNull(job)
    job!!.join()

    val saved = repo.getDownloadById(req.requestId)
    assertEquals(DownloadStatus.COMPLETED.name, saved?.status)
    assertEquals("""{"workflow":"flow-export","ok":true}""", written.toString(Charsets.UTF_8.name()))

    // Unsafe blob origin or hard-blocked APK extension from blob is still blocked
    val unsafeApk = coordinator.onInMemoryDownloadRequested(
      profileId = "default_profile",
      tabId = "tab_1",
      sourceUrl = "blob:https://flow.google.com/malicious-apk",
      payloadBytes = byteArrayOf(1, 2, 3),
      contentDisposition = "attachment; filename=\"payload.apk\"",
      mimeType = "application/vnd.android.package-archive",
    )
    assertNull(unsafeApk)
  }

  private fun requestFor(url: String, isMainFrame: Boolean): WebResourceRequest = object : WebResourceRequest {
    override fun getUrl(): Uri = Uri.parse(url)
    override fun isForMainFrame(): Boolean = isMainFrame
    override fun isRedirect(): Boolean = false
    override fun hasGesture(): Boolean = false
    override fun getMethod(): String = "GET"
    override fun getRequestHeaders(): MutableMap<String, String> = mutableMapOf()
  }

  private fun noopCallbacks(): WebViewCallbacks = object : WebViewCallbacks {
    override fun onPageStarted(tabId: String, url: String) = Unit
    override fun onProgressChanged(tabId: String, progress: Int) = Unit
    override fun onPageFinished(tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) = Unit
    override fun onNavigationStateUpdated(tabId: String, canGoBack: Boolean, canGoForward: Boolean) = Unit
    override fun onTitleChanged(tabId: String, title: String) = Unit
    override fun onReceivedError(tabId: String, errorCode: Int, description: String, failingUrl: String) = Unit
    override fun onProfileAssigned(tabId: String, profileId: String, verifiedProfileKey: String?) = Unit
  }

  private fun fakeProfileStoreAdapter(): ProfileStoreAdapter = object : ProfileStoreAdapter {
    override fun isMultiProfileSupported(): Boolean = true
    override fun getOrCreateProfile(profileKey: String): Boolean = true
    override fun hasProfile(profileKey: String): Boolean = true
    override fun getAllProfileNames(): List<String> = listOf(ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY)
    override fun deleteProfile(profileKey: String): Boolean = true
    override fun assignProfileToWebView(webView: WebView, profileKey: String): Boolean = true
    override fun getAssignedProfileName(webView: WebView): String = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY
  }

  private class InMemoryDownloadRepo : BrowserFilePersistenceRepository {
    private val downloads = ConcurrentHashMap<String, BrowserDownloadEntity>()
    private val downloadsFlow = MutableStateFlow<List<BrowserDownloadEntity>>(emptyList())
    private val permissionsFlow = MutableStateFlow<List<SitePermissionRecordEntity>>(emptyList())

    override fun observeDownloadsForProfile(profileId: String): Flow<List<BrowserDownloadEntity>> =
      downloadsFlow.map { list -> list.filter { it.profileId == profileId } }
    override suspend fun getDownloadsForProfile(profileId: String): List<BrowserDownloadEntity> =
      downloads.values.filter { it.profileId == profileId }
    override suspend fun getDownloadById(id: String): BrowserDownloadEntity? = downloads[id]
    override suspend fun upsertDownload(entity: BrowserDownloadEntity) {
      downloads[entity.id] = entity
      downloadsFlow.value = downloads.values.toList()
    }
    override suspend fun deleteDownload(id: String) {
      downloads.remove(id)
      downloadsFlow.value = downloads.values.toList()
    }
    override suspend fun clearFinishedDownloadsForProfile(profileId: String) = Unit
    override suspend fun deleteDownloadsForProfile(profileId: String) = Unit
    override fun observeSitePermissionsForProfile(profileId: String): Flow<List<SitePermissionRecordEntity>> = permissionsFlow
    override suspend fun getSitePermissionsForProfile(profileId: String): List<SitePermissionRecordEntity> = emptyList()
    override suspend fun getSitePermission(profileId: String, origin: String, permissionType: String): SitePermissionRecordEntity? = null
    override suspend fun upsertSitePermission(entity: SitePermissionRecordEntity) = Unit
    override suspend fun revokeSitePermission(profileId: String, origin: String, permissionType: String, timestampMillis: Long) = Unit
    override suspend fun revokeAllPermissionsForOrigin(profileId: String, origin: String, timestampMillis: Long) = Unit
    override suspend fun deleteSitePermissionsForProfile(profileId: String) = Unit
  }
}
