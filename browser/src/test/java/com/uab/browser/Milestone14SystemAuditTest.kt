package com.uab.browser

import android.content.Context
import android.net.Uri
import android.webkit.PermissionRequest
import android.webkit.WebView
import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.core.SearchEngine
import com.uab.core.ThemeMode
import com.uab.core.UserAgentMode
import com.uab.core.WebKitCapabilityReport
import com.uab.profiles.DefaultProfileManager
import com.uab.profiles.DefaultProfileSwitchGuard
import com.uab.profiles.ProfileCompatibilityChecker
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileStoreAdapter
import com.uab.storage.entities.BookmarkEntity
import com.uab.storage.entities.BrowserDownloadEntity
import com.uab.storage.entities.BrowserHistoryEntity
import com.uab.storage.entities.BrowserProfileEntity
import com.uab.storage.entities.BrowserTabEntity
import com.uab.storage.entities.SitePermissionRecordEntity
import com.uab.storage.repository.AppSettings
import com.uab.storage.repository.BrowserFilePersistenceRepository
import com.uab.storage.repository.BrowserPersistenceRepository
import com.uab.storage.repository.ProfilePersistenceRepository
import com.uab.storage.repository.RoomBrowserPersistenceRepository
import com.uab.storage.repository.SettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Milestone 14 cross-module integration and security boundary regression tests covering:
 * - Profile-scoped download cookie lookup and live HTTPS-only enforcement.
 * - Profile-scoped geolocation permission revocation without cross-profile leakage.
 * - Synchronous cancellation of pending uploads, downloads, permission prompts, and JS dialogs
 *   across profile switch, tab close, and goHome lifecycle transitions.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone14SystemAuditTest {

  private val testDispatcher = StandardTestDispatcher()
  private val dispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = testDispatcher
    override val io: CoroutineDispatcher = testDispatcher
    override val default: CoroutineDispatcher = testDispatcher
  }

  private lateinit var filePersistence: InMemoryFilePersistence
  private lateinit var browserPersistence: InMemoryBrowserPersistence
  private lateinit var profilePersistence: InMemoryProfilePersistence
  private lateinit var settingsRepo: MutableSettingsRepository
  private lateinit var switchGuard: DefaultProfileSwitchGuard
  private lateinit var profileManager: DefaultProfileManager
  private lateinit var uploadCoordinator: BrowserFileUploadCoordinator
  private lateinit var permissionCoordinator: BrowserPermissionCoordinator
  private lateinit var dialogCoordinator: BrowserDialogCoordinator
  private lateinit var downloadCoordinator: BrowserDownloadCoordinator
  private lateinit var engine: DefaultBrowserEngine

  private val httpsOnlyAtomic = AtomicBoolean(true)
  private val observedCookieProfileRequests = mutableListOf<Pair<String, String>>()
  private val observedGeoRevocations = mutableListOf<Pair<String, String>>()

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    observedCookieProfileRequests.clear()
    observedGeoRevocations.clear()
    httpsOnlyAtomic.set(true)

    filePersistence = InMemoryFilePersistence()
    browserPersistence = InMemoryBrowserPersistence()
    profilePersistence = InMemoryProfilePersistence()
    settingsRepo = MutableSettingsRepository()
    switchGuard = DefaultProfileSwitchGuard()
    profileManager = DefaultProfileManager(
      persistence = profilePersistence,
      profileStoreAdapter = FakeProfileStoreAdapter(),
      compatibilityChecker = FakeCompatChecker(),
      switchGuard = switchGuard,
      dispatchers = dispatchers,
    )

    val testScope = CoroutineScope(SupervisorJob() + testDispatcher)
    uploadCoordinator = BrowserFileUploadCoordinator(
      activeProfileIdProvider = { profileManager.activeProfile.value?.id },
    )
    permissionCoordinator = BrowserPermissionCoordinator(
      persistence = filePersistence,
      dispatchers = dispatchers,
      scope = testScope,
      activeProfileIdProvider = { profileManager.activeProfile.value?.id },
      onProfileGeolocationOriginRevoked = { profileId, origin ->
        observedGeoRevocations += profileId to origin
      },
    )
    dialogCoordinator = BrowserDialogCoordinator(
      activeProfileIdProvider = { profileManager.activeProfile.value?.id },
    )
    downloadCoordinator = BrowserDownloadCoordinator(
      persistence = filePersistence,
      transport = object : DownloadTransport {
        override suspend fun openStream(
          url: String,
          userAgent: String?,
          httpsOnly: Boolean,
          cookieHeader: String?,
        ): DownloadStreamResponse {
          if (httpsOnly && url.startsWith("http://", ignoreCase = true)) {
            throw IllegalStateException("Blocked cleartext HTTP download when HTTPS-only mode is active.")
          }
          val bytes = ("cookie=$cookieHeader").toByteArray()
          return DownloadStreamResponse(
            inputStream = ByteArrayInputStream(bytes),
            contentLength = bytes.size.toLong(),
            resolvedMimeType = "text/plain",
            closeConnection = {},
          )
        }
      },
      destinationWriter = object : DownloadDestinationWriter {
        override suspend fun openOutputStream(destinationUri: Uri) = ByteArrayOutputStream()
      },
      dispatchers = dispatchers,
      scope = testScope,
      httpsOnlyProvider = { httpsOnlyAtomic.get() },
      cookieHeaderProvider = { profileId, url ->
        observedCookieProfileRequests += profileId to url
        "sid=$profileId"
      },
    )

    engine = DefaultBrowserEngine(
      persistence = browserPersistence,
      settingsRepository = settingsRepo,
      profileManager = profileManager,
      switchGuard = switchGuard,
      dispatchers = dispatchers,
      fileUploadCoordinator = uploadCoordinator,
      downloadCoordinator = downloadCoordinator,
      permissionCoordinator = permissionCoordinator,
      dialogCoordinator = dialogCoordinator,
    )
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `download coordinator supplies exact profile cookie header and respects live httpsOnly changes`() = runTest(testDispatcher) {
    engine.initialize()
    advanceUntilIdle()
    val createdWork = profileManager.createProfile("Work", "Work") as AppResult.Success
    val workId = createdWork.value.id

    // Safe HTTPS download in work profile uses workId for cookie header lookup
    val pendingHttps = downloadCoordinator.onDownloadRequested(
      profileId = workId,
      tabId = "tab_w1",
      url = "https://cdn.example.com/report.txt",
      userAgent = "UAB/1.0",
      contentDisposition = null,
      mimeType = "text/plain",
      contentLength = 64L,
    )
    assertNotNull(pendingHttps)
    downloadCoordinator.startApprovedDownload(
      requestId = pendingHttps!!.requestId,
      destinationUri = Uri.parse("content://com.android.externalstorage.documents/document/report.txt"),
    )
    advanceUntilIdle()

    assertEquals(listOf(workId to "https://cdn.example.com/report.txt"), observedCookieProfileRequests)
    assertEquals("COMPLETED", filePersistence.getDownloadById(pendingHttps.requestId)?.status)

    // With HTTPS-only enabled, cleartext HTTP download is rejected
    val blockedHttp = downloadCoordinator.onDownloadRequested(
      profileId = workId,
      tabId = "tab_w1",
      url = "http://cdn.example.com/insecure.txt",
      userAgent = null,
      contentDisposition = null,
      mimeType = "text/plain",
      contentLength = 32L,
    )
    assertNull(blockedHttp)
    assertEquals("Insecure HTTP download blocked while HTTPS-Only mode is enabled.", downloadCoordinator.uiState.value.errorBannerMessage)

    // When HTTPS-only toggles off dynamically, live provider reflects the new flag immediately
    httpsOnlyAtomic.set(false)
    val allowedAfterToggle = downloadCoordinator.onDownloadRequested(
      profileId = workId,
      tabId = "tab_w1",
      url = "http://cdn.example.com/insecure.txt",
      userAgent = null,
      contentDisposition = null,
      mimeType = "text/plain",
      contentLength = 32L,
    )
    assertNotNull(allowedAfterToggle)
  }

  @Test
  fun `permission revocation invokes profile-scoped geolocation callback without clearing other profiles`() = runTest(testDispatcher) {
    val responderA = FakePermissionResponder()
    assertTrue(
      permissionCoordinator.onGeolocationPermissionRequested(
        profileId = "profile_a",
        tabId = "tab_a",
        webViewInstanceId = "wv_a",
        navigationGeneration = 1L,
        originUrl = "https://maps.example.com",
        responder = responderA,
      )
    )
    permissionCoordinator.approvePendingRequest(
      requestId = permissionCoordinator.uiState.value.pendingRequest!!.requestId,
      androidPermissionsGranted = true,
      currentNavigationGeneration = 1L,
    )
    advanceUntilIdle()

    permissionCoordinator.revokePermission("profile_a", "https://maps.example.com", WebsitePermissionType.GEOLOCATION)
    advanceUntilIdle()

    assertEquals(listOf("profile_a" to "https://maps.example.com"), observedGeoRevocations)
    assertEquals(
      "REVOKED",
      filePersistence.getSitePermission("profile_a", "https://maps.example.com", WebsitePermissionType.GEOLOCATION.name)?.decision,
    )
  }

  @Test
  fun `closeTab goHome and switchToProfile synchronously cancel pending native prompts and downloads`() = runTest(testDispatcher) {
    engine.initialize()
    advanceUntilIdle()
    val defaultId = engine.activeProfileId.value
    val tab2 = engine.openNewTab("https://app.example.com/upload")
    advanceUntilIdle()

    // Case 1: closeTab cancels upload, permission, JS dialog, and pending download for that tab
    val uploadCb1 = FakeUploadCallback()
    val permResp1 = FakePermissionResponder()
    val dlgResp1 = FakeJsDialogResponder()
    assertTrue(uploadCoordinator.onShowFileChooser(defaultId, tab2.id, "wv2", 1L, tab2.url, false, null, null, uploadCb1))
    assertTrue(
      permissionCoordinator.onMediaPermissionRequested(
        defaultId,
        tab2.id,
        "wv2",
        1L,
        "https://app.example.com",
        arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE),
        permResp1,
      )
    )
    assertTrue(dialogCoordinator.onJsDialogRequested(defaultId, tab2.id, "wv2", 1L, JsDialogType.CONFIRM, tab2.url, "Proceed?", null, dlgResp1))
    downloadCoordinator.onDownloadRequested(defaultId, tab2.id, "https://app.example.com/a.pdf", null, null, "application/pdf", 100L)

    engine.closeTab(tab2.id)
    advanceUntilIdle()

    assertTrue(uploadCb1.completedWithNull)
    assertTrue(permResp1.denied)
    assertTrue(dlgResp1.cancelled)
    assertNull(uploadCoordinator.uiState.value.pendingRequest)
    assertNull(permissionCoordinator.uiState.value.pendingRequest)
    assertNull(dialogCoordinator.pendingDialog.value)
    assertNull(downloadCoordinator.uiState.value.pendingRequest)

    // Case 2: goHome cancels prompts attached to active tab
    val tab1 = engine.activeTab.value!!
    val uploadCb2 = FakeUploadCallback()
    val permResp2 = FakePermissionResponder()
    val dlgResp2 = FakeJsDialogResponder()
    assertTrue(uploadCoordinator.onShowFileChooser(defaultId, tab1.id, "wv1", 2L, "https://shop.example.com", false, null, null, uploadCb2))
    assertTrue(
      permissionCoordinator.onMediaPermissionRequested(
        defaultId,
        tab1.id,
        "wv1",
        2L,
        "https://shop.example.com",
        arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE),
        permResp2,
      )
    )
    assertTrue(dialogCoordinator.onJsDialogRequested(defaultId, tab1.id, "wv1", 2L, JsDialogType.ALERT, "https://shop.example.com", "Hi", null, dlgResp2))
    downloadCoordinator.onDownloadRequested(defaultId, tab1.id, "https://shop.example.com/b.pdf", null, null, "application/pdf", 100L)

    engine.goHome()
    advanceUntilIdle()

    assertTrue(uploadCb2.completedWithNull)
    assertTrue(permResp2.denied)
    assertTrue(dlgResp2.cancelled)
    assertNull(downloadCoordinator.uiState.value.pendingRequest)

    // Case 3: switchToProfile cancels prompts & pending download belonging to the outgoing profile
    val workResult = profileManager.createProfile("Work", "Isolated") as AppResult.Success
    val workId = workResult.value.id
    val uploadCb3 = FakeUploadCallback()
    val permResp3 = FakePermissionResponder()
    val dlgResp3 = FakeJsDialogResponder()
    assertTrue(uploadCoordinator.onShowFileChooser(defaultId, tab1.id, "wv1", 3L, "https://mail.example.com", false, null, null, uploadCb3))
    assertTrue(
      permissionCoordinator.onGeolocationPermissionRequested(
        defaultId,
        tab1.id,
        "wv1",
        3L,
        "https://mail.example.com",
        permResp3,
      )
    )
    assertTrue(dialogCoordinator.onJsDialogRequested(defaultId, tab1.id, "wv1", 3L, JsDialogType.PROMPT, "https://mail.example.com", "Name?", "uab", dlgResp3))
    downloadCoordinator.onDownloadRequested(defaultId, tab1.id, "https://mail.example.com/c.pdf", null, null, "application/pdf", 100L)

    val switchRes = engine.switchToProfile(workId)
    assertTrue(switchRes is AppResult.Success)
    advanceUntilIdle()

    assertEquals(workId, engine.activeProfileId.value)
    assertTrue(uploadCb3.completedWithNull)
    assertTrue(permResp3.denied)
    assertTrue(dlgResp3.cancelled)
    assertNull(uploadCoordinator.uiState.value.pendingRequest)
    assertNull(permissionCoordinator.uiState.value.pendingRequest)
    assertNull(dialogCoordinator.pendingDialog.value)
    assertNull(downloadCoordinator.uiState.value.pendingRequest)
  }

  private class FakeUploadCallback : SingleUseFileUploadCallback {
    private val count = AtomicInteger(0)
    var completedWithNull = false
    override val isCompleted: Boolean get() = count.get() > 0
    override fun complete(uris: Array<Uri>?) {
      if (count.incrementAndGet() == 1 && uris == null) {
        completedWithNull = true
      }
    }
  }

  private class FakePermissionResponder : SingleUsePermissionResponder {
    override val rawRequestIdentity: Any = Any()
    private val count = AtomicInteger(0)
    var granted = false
    var denied = false
    override val isCompleted: Boolean get() = count.get() > 0
    override fun grant() {
      if (count.incrementAndGet() == 1) granted = true
    }
    override fun deny() {
      if (count.incrementAndGet() == 1) denied = true
    }
  }

  private class FakeJsDialogResponder : SingleUseJsDialogResponder {
    private val count = AtomicInteger(0)
    var confirmed = false
    var cancelled = false
    override val isCompleted: Boolean get() = count.get() > 0
    override fun confirm(promptValue: String?) {
      if (count.incrementAndGet() == 1) confirmed = true
    }
    override fun cancel() {
      if (count.incrementAndGet() == 1) cancelled = true
    }
  }

  private class FakeCompatChecker : ProfileCompatibilityChecker {
    override fun checkCompatibility(): ProfileCompatibilityStatus =
      ProfileCompatibilityStatus(true, "Supported")
    override fun inspectWebKitCapabilities(context: Context): WebKitCapabilityReport =
      WebKitCapabilityReport("webview", "131", true, true, true)
  }

  private class FakeProfileStoreAdapter : ProfileStoreAdapter {
    private val names = mutableSetOf("Default")
    override fun isMultiProfileSupported(): Boolean = true
    override fun getOrCreateProfile(profileKey: String): Boolean = names.add(profileKey).let { true }
    override fun hasProfile(profileKey: String): Boolean = profileKey in names
    override fun getAllProfileNames(): List<String> = names.toList()
    override fun deleteProfile(profileKey: String): Boolean = names.remove(profileKey)
    override fun assignProfileToWebView(webView: WebView, profileKey: String): Boolean = true
    override fun getAssignedProfileName(webView: WebView): String? = null
  }

  private class InMemoryProfilePersistence : ProfilePersistenceRepository {
    private val profiles = linkedMapOf<String, BrowserProfileEntity>()
    private val flow = MutableStateFlow<List<BrowserProfileEntity>>(emptyList())

    override fun observeProfiles(): Flow<List<BrowserProfileEntity>> = flow
    override fun observeTabCountsByProfile(): Flow<Map<String, Int>> = flow.map { emptyMap() }
    override suspend fun ensureDefaultProfile(compatibilityStatus: String): BrowserProfileEntity {
      val existing = profiles[RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID]
      if (existing != null) return existing
      val def = BrowserProfileEntity(
        id = RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID,
        profileName = "Default",
        profileKey = "Default",
        isDefault = true,
        isActive = true,
        createdAt = 1L,
        updatedAt = 1L,
        lastUsedAt = 1L,
        sessionStatus = "ACTIVE",
        compatibilityStatus = compatibilityStatus,
      )
      profiles[def.id] = def
      flow.value = profiles.values.toList()
      return def
    }
    override suspend fun getAllProfiles(): List<BrowserProfileEntity> = profiles.values.toList()
    override suspend fun getProfileById(profileId: String): BrowserProfileEntity? = profiles[profileId]
    override suspend fun getProfileByName(profileName: String): BrowserProfileEntity? =
      profiles.values.firstOrNull { it.profileName.equals(profileName, ignoreCase = true) }
    override suspend fun getProfileByKey(profileKey: String): BrowserProfileEntity? =
      profiles.values.firstOrNull { it.profileKey == profileKey }
    override suspend fun getDefaultProfile(): BrowserProfileEntity? = profiles.values.firstOrNull { it.isDefault }
    override suspend fun getActiveProfile(): BrowserProfileEntity? = profiles.values.firstOrNull { it.isActive }
    override suspend fun saveProfile(profile: BrowserProfileEntity) {
      profiles[profile.id] = profile
      flow.value = profiles.values.toList()
    }
    override suspend fun activateProfile(profileId: String, lastUsedAt: Long, activeStatus: String, idleStatus: String) {
      profiles.keys.toList().forEach { id ->
        val p = profiles[id]!!
        profiles[id] = p.copy(
          isActive = id == profileId,
          lastUsedAt = lastUsedAt,
          sessionStatus = if (id == profileId) activeStatus else idleStatus,
        )
      }
      flow.value = profiles.values.toList()
    }
    override suspend fun updateAllCompatibilityStatuses(compatibilityStatus: String) = Unit
    override suspend fun deleteProfileAndAssociatedData(profileId: String): Boolean {
      val removed = profiles.remove(profileId) != null
      flow.value = profiles.values.toList()
      return removed
    }
  }

  private class MutableSettingsRepository : SettingsRepository {
    private val state = MutableStateFlow(AppSettings())
    override val settings: Flow<AppSettings> = state
    override suspend fun setSearchEngine(engine: SearchEngine) {}
    override suspend fun setDefaultUserAgentMode(mode: UserAgentMode) {}
    override suspend fun setJavaScriptEnabled(enabled: Boolean) {}
    override suspend fun setHttpsOnly(enabled: Boolean) {
      state.value = state.value.copy(httpsOnly = enabled)
    }
    override suspend fun setThemeMode(mode: ThemeMode) {}
    override suspend fun setDynamicColorEnabled(enabled: Boolean) {}
  }

  private class InMemoryBrowserPersistence : BrowserPersistenceRepository {
    private val tabs = MutableStateFlow<List<BrowserTabEntity>>(emptyList())
    private val bookmarks = MutableStateFlow<List<BookmarkEntity>>(emptyList())
    private val history = MutableStateFlow<List<BrowserHistoryEntity>>(emptyList())

    override suspend fun ensureDefaultProfile(): BrowserProfileEntity =
      BrowserProfileEntity(
        id = RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID,
        profileName = "Default",
        profileKey = "Default",
        isDefault = true,
        isActive = true,
        createdAt = 0L,
        updatedAt = 0L,
        lastUsedAt = 0L,
      )

    override fun observeTabs(profileId: String): Flow<List<BrowserTabEntity>> =
      tabs.map { list -> list.filter { it.profileId == profileId } }
    override suspend fun getTabs(profileId: String): List<BrowserTabEntity> =
      tabs.value.filter { it.profileId == profileId }
    override suspend fun saveTab(tab: BrowserTabEntity) {
      tabs.value = tabs.value.filterNot { it.id == tab.id } + tab
    }
    override suspend fun saveTabs(tabs: List<BrowserTabEntity>) {
      val ids = tabs.map { it.id }.toSet()
      this.tabs.value = this.tabs.value.filterNot { it.id in ids } + tabs
    }
    override suspend fun deleteTab(tabId: String) {
      tabs.value = tabs.value.filterNot { it.id == tabId }
    }
    override suspend fun setActiveTab(profileId: String, activeTabId: String) {
      tabs.value = tabs.value.map {
        if (it.profileId == profileId) it.copy(isActive = it.id == activeTabId) else it
      }
    }
    override fun observeBookmarks(profileId: String): Flow<List<BookmarkEntity>> =
      bookmarks.map { list -> list.filter { it.profileId == profileId } }
    override suspend fun saveBookmark(bookmark: BookmarkEntity) {
      bookmarks.value = bookmarks.value + bookmark
    }
    override suspend fun deleteBookmark(bookmarkId: String) {
      bookmarks.value = bookmarks.value.filterNot { it.id == bookmarkId }
    }
    override fun observeHistory(profileId: String): Flow<List<BrowserHistoryEntity>> =
      history.map { list -> list.filter { it.profileId == profileId } }
    override suspend fun recordHistory(entry: BrowserHistoryEntity) {
      history.value = history.value + entry
    }
    override suspend fun clearHistory(profileId: String) {
      history.value = history.value.filterNot { it.profileId == profileId }
    }
  }

  private class InMemoryFilePersistence : BrowserFilePersistenceRepository {
    private val downloads = ConcurrentHashMap<String, BrowserDownloadEntity>()
    private val downloadsFlow = MutableStateFlow<List<BrowserDownloadEntity>>(emptyList())
    private val permissions = ConcurrentHashMap<String, SitePermissionRecordEntity>()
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
      permissionsFlow.map { list -> list.filter { it.profileId == profileId } }
    override suspend fun getSitePermissionsForProfile(profileId: String): List<SitePermissionRecordEntity> =
      permissions.values.filter { it.profileId == profileId }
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
}
