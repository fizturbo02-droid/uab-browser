package com.uab.browser

import android.content.Context
import android.webkit.WebView
import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.core.SearchEngine
import com.uab.core.ThemeMode
import com.uab.core.UrlNormalizer
import com.uab.core.UserAgentMode
import com.uab.core.WebKitCapabilityReport
import com.uab.profiles.DefaultProfileManager
import com.uab.profiles.DefaultProfileSwitchGuard
import com.uab.profiles.ProfileAvatarIcon
import com.uab.profiles.ProfileCompatibilityChecker
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileStoreAdapter
import com.uab.storage.entities.BookmarkEntity
import com.uab.storage.entities.BrowserHistoryEntity
import com.uab.storage.entities.BrowserProfileEntity
import com.uab.storage.entities.BrowserTabEntity
import com.uab.storage.repository.AppSettings
import com.uab.storage.repository.BrowserPersistenceRepository
import com.uab.storage.repository.ProfilePersistenceRepository
import com.uab.storage.repository.RoomBrowserPersistenceRepository
import com.uab.storage.repository.SettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DesktopViewAndProfileSettingsTest {
  private val testDispatcher = StandardTestDispatcher()

  private val dispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = testDispatcher
    override val io: CoroutineDispatcher = testDispatcher
    override val default: CoroutineDispatcher = testDispatcher
  }

  private lateinit var fakePersistence: InMemoryBrowserPersistence
  private lateinit var fakeProfilePersistence: InMemoryProfilePersistence
  private lateinit var perProfileSettings: InMemoryPerProfileSettingsRepository
  private lateinit var switchGuard: DefaultProfileSwitchGuard
  private lateinit var profileManager: DefaultProfileManager
  private lateinit var engine: DefaultBrowserEngine

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    fakePersistence = InMemoryBrowserPersistence()
    fakeProfilePersistence = InMemoryProfilePersistence()
    perProfileSettings = InMemoryPerProfileSettingsRepository()
    switchGuard = DefaultProfileSwitchGuard()
    profileManager = DefaultProfileManager(
      persistence = fakeProfilePersistence,
      profileStoreAdapter = FakeProfileStoreAdapter(),
      compatibilityChecker = FakeCompatChecker(),
      switchGuard = switchGuard,
      dispatchers = dispatchers,
    )
    engine = DefaultBrowserEngine(
      persistence = fakePersistence,
      settingsRepository = perProfileSettings,
      profileManager = profileManager,
      switchGuard = switchGuard,
      dispatchers = dispatchers,
    )
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `buildDesktopUserAgent mirrors host Chromium version on Windows x64 and falls back cleanly`() {
    val mobileUa =
      "Mozilla/5.0 (Linux; Android 16; CPH2449) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.8127.92 Mobile Safari/537.36"
    assertEquals("158", UabWebViewManager.extractChromeMajorVersion(mobileUa))
    val desktopUa = UabWebViewManager.buildDesktopUserAgent(mobileUa)
    assertTrue(desktopUa.contains("Windows NT 10.0; Win64; x64"))
    assertTrue(desktopUa.contains("Chrome/158.0.0.0"))
    assertFalse(desktopUa.contains("Mobile"))
    assertFalse(desktopUa.contains("Android"))

    val fallbackUa = UabWebViewManager.buildDesktopUserAgent("CustomAgent/1.0")
    assertTrue(fallbackUa.contains("Chrome/135.0.0.0"))
  }

  @Test
  fun `rewriteUrlForDesktopMode rewrites mobile subdomains while leaving desktop and internal URLs untouched`() {
    assertEquals(
      "https://www.youtube.com/watch?v=abc123",
      UabWebViewManager.rewriteUrlForDesktopMode("https://m.youtube.com/watch?v=abc123"),
    )
    assertEquals(
      "https://www.example.com/news?tab=top",
      UabWebViewManager.rewriteUrlForDesktopMode("https://mobile.example.com/news?tab=top"),
    )
    assertEquals(
      "https://en.wikipedia.org/wiki/Kotlin",
      UabWebViewManager.rewriteUrlForDesktopMode("https://en.m.wikipedia.org/wiki/Kotlin"),
    )
    assertNull(UabWebViewManager.rewriteUrlForDesktopMode("https://www.google.com/search?q=test"))
    assertNull(UabWebViewManager.rewriteUrlForDesktopMode(UrlNormalizer.INTERNAL_HOME_URL))
    assertNull(UabWebViewManager.rewriteUrlForDesktopMode(""))
  }

  @Test
  fun `per-profile settings stay isolated across profiles and applyDefaultUserAgentForProfile updates open and stored tabs`() =
    runTest(testDispatcher) {
      engine.initialize()
      val commands = mutableListOf<BrowserCommand>()
      val job = launch { engine.commands.collect { commands.add(it) } }
      advanceUntilIdle()

      val defaultProfileId = engine.activeProfileId.value
      val workProfile =
        (profileManager.createProfile("Work", avatarIcon = ProfileAvatarIcon.WORK) as AppResult.Success).value

      // Configure Default profile for Desktop + Google, leaving Work profile at defaults (Mobile + DuckDuckGo)
      perProfileSettings.setDefaultUserAgentModeForProfile(defaultProfileId, UserAgentMode.DESKTOP)
      perProfileSettings.setSearchEngineForProfile(defaultProfileId, SearchEngine.GOOGLE)
      engine.applyDefaultUserAgentForProfile(defaultProfileId, UserAgentMode.DESKTOP)
      advanceUntilIdle()

      // Active Default profile tab immediately switched to Desktop and emitted ApplyUserAgent
      assertEquals(UserAgentMode.DESKTOP, engine.activeTab.value?.userAgentMode)
      assertTrue(commands.any { it is BrowserCommand.ApplyUserAgent && it.mode == UserAgentMode.DESKTOP })

      // New tabs opened in Default profile inherit Default's Desktop setting
      val defaultTab2 = engine.openNewTab("https://example.com")
      assertEquals(UserAgentMode.DESKTOP, defaultTab2.userAgentMode)

      // Switching to Work profile starts with Work's independent Mobile setting
      val switchResult = engine.switchToProfile(workProfile.id)
      advanceUntilIdle()
      assertTrue(switchResult is AppResult.Success)
      assertEquals(UserAgentMode.MOBILE, engine.activeTab.value?.userAgentMode)

      // Searching in Work profile uses Work's DuckDuckGo setting, not Default's Google setting
      engine.navigateTo("android compose")
      advanceUntilIdle()
      assertTrue(engine.activeTab.value?.url?.startsWith("https://duckduckgo.com/") == true)

      // Updating background Default profile back to Mobile persists onto Default's stored tabs without disturbing Work
      perProfileSettings.setDefaultUserAgentModeForProfile(defaultProfileId, UserAgentMode.MOBILE)
      engine.applyDefaultUserAgentForProfile(defaultProfileId, UserAgentMode.MOBILE)
      advanceUntilIdle()
      assertEquals(UserAgentMode.MOBILE, engine.activeTab.value?.userAgentMode)
      val persistedDefaultTabs = fakePersistence.getTabs(defaultProfileId)
      assertTrue(persistedDefaultTabs.isNotEmpty())
      assertTrue(persistedDefaultTabs.all { it.userAgentMode == UserAgentMode.MOBILE.name })

      // Toggling UA from toolbar persists ONLY for the active Work profile
      engine.toggleUserAgentMode()
      advanceUntilIdle()
      assertEquals(UserAgentMode.DESKTOP, engine.activeTab.value?.userAgentMode)
      assertEquals(UserAgentMode.DESKTOP, perProfileSettings.getSettingsForProfile(workProfile.id).defaultUserAgentMode)
      assertEquals(UserAgentMode.MOBILE, perProfileSettings.getSettingsForProfile(defaultProfileId).defaultUserAgentMode)

      job.cancel()
    }

  @Test
  fun `rewriteUrlForMobileMode and resolveUrlForModeSwitch handle instant Desktop and Mobile transitions`() {
    assertEquals(
      "https://www.youtube.com/watch?v=abc123",
      UabWebViewManager.rewriteUrlForMobileMode("https://www.youtube.com/watch?v=abc123&app=desktop&persist_app=1"),
    )
    assertEquals(
      "https://example.com/article?page=2",
      UabWebViewManager.rewriteUrlForMobileMode("https://example.com/article?page=2&view=desktop"),
    )
    assertNull(UabWebViewManager.rewriteUrlForMobileMode("https://example.com/article?page=2"))
    assertNull(UabWebViewManager.rewriteUrlForMobileMode(UrlNormalizer.INTERNAL_HOME_URL))

    assertEquals(
      "https://www.youtube.com/watch?v=xyz",
      UabWebViewManager.resolveUrlForModeSwitch("https://m.youtube.com/watch?v=xyz", UserAgentMode.DESKTOP),
    )
    assertEquals(
      "https://example.com/news",
      UabWebViewManager.resolveUrlForModeSwitch("https://example.com/news?desktop=1", UserAgentMode.MOBILE),
    )
    assertEquals(
      "https://example.com/news",
      UabWebViewManager.resolveUrlForModeSwitch("https://example.com/news", UserAgentMode.MOBILE),
    )
    assertNull(UabWebViewManager.resolveUrlForModeSwitch(UrlNormalizer.INTERNAL_HOME_URL, UserAgentMode.DESKTOP))

    assertTrue(UabWebViewManager.DESKTOP_VIEWPORT_SCRIPT.contains("width="))
    assertTrue(UabWebViewManager.DESKTOP_VIEWPORT_SCRIPT.contains("dispatchEvent(new Event('resize'))"))
    assertTrue(UabWebViewManager.MOBILE_VIEWPORT_SCRIPT.contains("width=device-width"))
    assertTrue(UabWebViewManager.MOBILE_VIEWPORT_SCRIPT.contains("dispatchEvent(new Event('resize'))"))
  }

  @Test
  fun `setUserAgentMode switches active web page instantly in both directions and is idempotent`() =
    runTest(testDispatcher) {
      engine.initialize()
      val commands = mutableListOf<BrowserCommand>()
      val job = launch { engine.commands.collect { commands.add(it) } }
      advanceUntilIdle()

      engine.navigateTo("https://m.example.com/dashboard")
      advanceUntilIdle()
      commands.clear()

      // Selecting already-active MOBILE mode is a no-op (no unnecessary reload)
      engine.setUserAgentMode(UserAgentMode.MOBILE)
      advanceUntilIdle()
      assertTrue(commands.isEmpty())

      // Switching MOBILE -> DESKTOP emits ApplyUserAgent with reloadPage = true immediately
      engine.setUserAgentMode(UserAgentMode.DESKTOP)
      advanceUntilIdle()
      assertEquals(UserAgentMode.DESKTOP, engine.activeTab.value?.userAgentMode)
      assertTrue(engine.activeTab.value?.isLoading == true)
      val toDesktopCmd = commands.filterIsInstance<BrowserCommand.ApplyUserAgent>().lastOrNull()
      assertEquals(UserAgentMode.DESKTOP, toDesktopCmd?.mode)
      assertEquals(true, toDesktopCmd?.reloadPage)

      // Switching DESKTOP -> MOBILE emits ApplyUserAgent with reloadPage = true immediately
      commands.clear()
      engine.setUserAgentMode(UserAgentMode.MOBILE)
      advanceUntilIdle()
      assertEquals(UserAgentMode.MOBILE, engine.activeTab.value?.userAgentMode)
      assertTrue(engine.activeTab.value?.isLoading == true)
      val toMobileCmd = commands.filterIsInstance<BrowserCommand.ApplyUserAgent>().lastOrNull()
      assertEquals(UserAgentMode.MOBILE, toMobileCmd?.mode)
      assertEquals(true, toMobileCmd?.reloadPage)
      assertEquals(
        UserAgentMode.MOBILE,
        perProfileSettings.getSettingsForProfile(engine.activeProfileId.value).defaultUserAgentMode,
      )

      job.cancel()
    }

  @Test
  fun `isMainFrameSslError distinguishes third-party ad iframes from main-frame TLS failures`() {
    // Third-party ad iframe failing SSL on loaded Yahoo page must NOT hijack the main page
    assertFalse(
      UabWebViewManager.isMainFrameSslError(
        failingUrl = "https://pbs-cs.openwebmp.com/pbs-iframe?gdpr=0",
        currentWebViewUrl = "https://malaysia.yahoo.com/?p=us",
        lastMainFrameUrl = "https://malaysia.yahoo.com/?p=us",
        pendingMainFrameUrl = null,
      )
    )
    // Third-party tracker failing SSL while Yahoo is still loading must NOT hijack the main page
    assertFalse(
      UabWebViewManager.isMainFrameSslError(
        failingUrl = "https://cs.openwebmp.com/cs?fwrd=1&aid=40017",
        currentWebViewUrl = "https://malaysia.yahoo.com/?p=us",
        lastMainFrameUrl = "https://malaysia.yahoo.com/?p=us",
        pendingMainFrameUrl = "https://malaysia.yahoo.com/?p=us",
      )
    )
    // Same-origin subresource path on loaded page is not the main document
    assertFalse(
      UabWebViewManager.isMainFrameSslError(
        failingUrl = "https://malaysia.yahoo.com/ads/tracker.js",
        currentWebViewUrl = "https://malaysia.yahoo.com/?p=us",
        lastMainFrameUrl = "https://malaysia.yahoo.com/?p=us",
        pendingMainFrameUrl = null,
      )
    )
    // Direct main-frame TLS failure MUST still surface the full-page SSL error
    assertTrue(
      UabWebViewManager.isMainFrameSslError(
        failingUrl = "https://expired.badssl.com/",
        currentWebViewUrl = null,
        lastMainFrameUrl = "https://expired.badssl.com",
        pendingMainFrameUrl = "https://expired.badssl.com",
      )
    )
    // Clicked main-frame link failing TLS while previous page is still visible MUST surface error
    assertTrue(
      UabWebViewManager.isMainFrameSslError(
        failingUrl = "https://wrong.host.badssl.com/",
        currentWebViewUrl = "https://malaysia.yahoo.com/?p=us",
        lastMainFrameUrl = "https://malaysia.yahoo.com/?p=us",
        pendingMainFrameUrl = "https://wrong.host.badssl.com/",
      )
    )
  }

  private class InMemoryPerProfileSettingsRepository : SettingsRepository {
    private val perProfile = MutableStateFlow<Map<String, AppSettings>>(emptyMap())

    override val settings: Flow<AppSettings> = observeSettingsForProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID)

    override fun observeSettingsForProfile(profileId: String): Flow<AppSettings> =
      perProfile.map { it[profileId] ?: AppSettings() }

    override suspend fun getSettingsForProfile(profileId: String): AppSettings =
      perProfile.value[profileId] ?: AppSettings()

    private fun update(profileId: String, transform: (AppSettings) -> AppSettings) {
      val current = perProfile.value[profileId] ?: AppSettings()
      perProfile.value = perProfile.value + (profileId to transform(current))
    }

    override suspend fun setSearchEngine(engine: SearchEngine) =
      setSearchEngineForProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, engine)

    override suspend fun setSearchEngineForProfile(profileId: String, engine: SearchEngine) =
      update(profileId) { it.copy(searchEngine = engine) }

    override suspend fun setDefaultUserAgentMode(mode: UserAgentMode) =
      setDefaultUserAgentModeForProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, mode)

    override suspend fun setDefaultUserAgentModeForProfile(profileId: String, mode: UserAgentMode) =
      update(profileId) { it.copy(defaultUserAgentMode = mode) }

    override suspend fun setJavaScriptEnabled(enabled: Boolean) =
      setJavaScriptEnabledForProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, enabled)

    override suspend fun setJavaScriptEnabledForProfile(profileId: String, enabled: Boolean) =
      update(profileId) { it.copy(javaScriptEnabled = enabled) }

    override suspend fun setHttpsOnly(enabled: Boolean) =
      setHttpsOnlyForProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, enabled)

    override suspend fun setHttpsOnlyForProfile(profileId: String, enabled: Boolean) =
      update(profileId) { it.copy(httpsOnly = enabled) }

    override suspend fun setThemeMode(mode: ThemeMode) {}
    override suspend fun setDynamicColorEnabled(enabled: Boolean) {}
  }

  private class FakeCompatChecker : ProfileCompatibilityChecker {
    override fun checkCompatibility(): ProfileCompatibilityStatus =
      ProfileCompatibilityStatus(true, "Supported")

    override fun inspectWebKitCapabilities(context: Context): WebKitCapabilityReport =
      WebKitCapabilityReport("webview", "158", true, true, true)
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
    override suspend fun deleteProfileAndAssociatedData(profileId: String): Boolean = profiles.remove(profileId) != null
  }

  private class InMemoryBrowserPersistence : BrowserPersistenceRepository {
    private val tabs = MutableStateFlow<List<BrowserTabEntity>>(emptyList())
    private val bookmarks = MutableStateFlow<List<BookmarkEntity>>(emptyList())
    private val historyFlow = MutableStateFlow<List<BrowserHistoryEntity>>(emptyList())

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
      val incomingIds = tabs.map { it.id }.toSet()
      this.tabs.value = this.tabs.value.filterNot { it.id in incomingIds } + tabs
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
      historyFlow.map { list -> list.filter { it.profileId == profileId } }

    override suspend fun recordHistory(entry: BrowserHistoryEntity) {
      historyFlow.value = historyFlow.value + entry
    }

    override suspend fun clearHistory(profileId: String) {
      historyFlow.value = historyFlow.value.filterNot { it.profileId == profileId }
    }
  }
}
