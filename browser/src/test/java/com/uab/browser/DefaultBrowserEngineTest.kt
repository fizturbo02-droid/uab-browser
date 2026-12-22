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
import com.uab.profiles.BrowserProfile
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
import kotlinx.coroutines.flow.first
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultBrowserEngineTest {
  private val testDispatcher = StandardTestDispatcher()

  private val dispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = testDispatcher
    override val io: CoroutineDispatcher = testDispatcher
    override val default: CoroutineDispatcher = testDispatcher
  }

  private lateinit var fakePersistence: FakeBrowserPersistenceRepository
  private lateinit var fakeProfilePersistence: FakeProfilePersistenceRepository
  private lateinit var fakeSettings: FakeSettingsRepository
  private lateinit var switchGuard: DefaultProfileSwitchGuard
  private lateinit var profileManager: DefaultProfileManager
  private lateinit var engine: DefaultBrowserEngine

  @Before
  fun setup() {
    Dispatchers.setMain(testDispatcher)
    fakePersistence = FakeBrowserPersistenceRepository()
    fakeProfilePersistence = FakeProfilePersistenceRepository()
    fakeSettings = FakeSettingsRepository()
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
      settingsRepository = fakeSettings,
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
  fun `initialize creates initial start tab when storage is empty`() = runTest(testDispatcher) {
    engine.initialize()
    advanceUntilIdle()

    assertEquals(1, engine.tabs.value.size)
    val active = engine.activeTab.value
    assertNotNull(active)
    assertEquals(UrlNormalizer.INTERNAL_HOME_URL, active?.url)
    assertTrue(active?.isHomePage == true)
  }

  @Test
  fun `openNewTab, selectTab, and closeTab manage multiple tabs safely`() = runTest(testDispatcher) {
    engine.initialize()
    val firstTab = engine.activeTab.value!!
    val secondTab = engine.openNewTab("https://example.com")

    assertEquals(2, engine.tabs.value.size)
    assertEquals(secondTab.id, engine.activeTabId.value)

    engine.selectTab(firstTab.id)
    assertEquals(firstTab.id, engine.activeTabId.value)

    engine.closeTab(firstTab.id)
    assertEquals(1, engine.tabs.value.size)
    assertEquals(secondTab.id, engine.activeTabId.value)

    engine.closeTab(secondTab.id)
    assertEquals(1, engine.tabs.value.size)
    assertEquals(UrlNormalizer.INTERNAL_HOME_URL, engine.activeTab.value?.url)
  }

  @Test
  fun `navigateTo emits LoadUrl command and updates loading and error states`() = runTest(testDispatcher) {
    engine.initialize()
    val emitted = mutableListOf<BrowserCommand>()
    val job = launch { engine.commands.collect { emitted.add(it) } }
    advanceUntilIdle()

    engine.navigateTo("example.com")
    advanceUntilIdle()

    val tab = engine.activeTab.value!!
    assertEquals("https://example.com", tab.url)
    assertTrue(tab.isLoading)
    assertTrue(emitted.any { it is BrowserCommand.LoadUrl && it.url == "https://example.com" })

    engine.onProgressChanged(tab.id, 60)
    assertEquals(60, engine.activeTab.value?.progress)

    engine.onPageFinished(tab.id, "https://example.com", "Example Domain", canGoBack = true, canGoForward = false)
    advanceUntilIdle()

    val finished = engine.activeTab.value!!
    assertFalse(finished.isLoading)
    assertEquals("Example Domain", finished.title)
    assertTrue(finished.canGoBack)
    assertFalse(finished.canGoForward)
    assertEquals(1, fakePersistence.history.size)

    engine.onReceivedError(tab.id, -2, "ERR_NAME_NOT_RESOLVED", "https://bad.invalid")
    assertNotNull(engine.activeTab.value?.error)
    assertEquals(-2, engine.activeTab.value?.error?.errorCode)

    engine.goHome()
    assertNull(engine.activeTab.value?.error)
    assertTrue(engine.activeTab.value?.isHomePage == true)
    job.cancel()
  }

  @Test
  fun `toggleUserAgentMode and toggleBookmark update tab and persistence`() = runTest(testDispatcher) {
    engine.initialize()
    engine.navigateTo("https://example.com")
    val tab = engine.activeTab.value!!

    assertEquals(UserAgentMode.MOBILE, tab.userAgentMode)
    engine.toggleUserAgentMode()
    assertEquals(UserAgentMode.DESKTOP, engine.activeTab.value?.userAgentMode)

    val added = engine.toggleBookmarkForActiveTab()
    assertTrue(added)
    assertEquals(1, engine.bookmarks.first().size)

    val removed = engine.toggleBookmarkForActiveTab()
    assertFalse(removed)
    assertEquals(0, engine.bookmarks.first().size)
  }

  @Test
  fun `switchToProfile isolates tabs and bookmarks per profile and destroys old WebViews`() = runTest(testDispatcher) {
    engine.initialize()
    val emitted = mutableListOf<BrowserCommand>()
    val job = launch { engine.commands.collect { emitted.add(it) } }
    advanceUntilIdle()

    val defaultProfileId = engine.activeProfileId.value
    engine.navigateTo("https://example.com")
    engine.toggleBookmarkForActiveTab()
    advanceUntilIdle()

    val workProfile = (profileManager.createProfile("Work", avatarIcon = ProfileAvatarIcon.WORK) as AppResult.Success).value
    val switchToWork = engine.switchToProfile(workProfile.id)
    advanceUntilIdle()

    assertTrue(switchToWork is AppResult.Success)
    assertEquals(workProfile.id, engine.activeProfileId.value)
    assertTrue(emitted.any { it is BrowserCommand.PauseProfileWebViews && it.profileId == defaultProfileId })
    assertTrue(emitted.any { it is BrowserCommand.DestroyProfileWebViews && it.profileId == defaultProfileId })

    // Work profile starts with its own clean tab & empty bookmarks
    assertEquals(workProfile.id, engine.activeTab.value?.profileId)
    assertEquals(UrlNormalizer.INTERNAL_HOME_URL, engine.activeTab.value?.url)
    assertEquals(0, engine.bookmarks.first().size)

    // Open a different URL in Work profile
    engine.navigateTo("https://developer.mozilla.org")
    advanceUntilIdle()

    // Switch back to Default and verify original session restored
    val switchBack = engine.switchToProfile(defaultProfileId)
    advanceUntilIdle()
    assertTrue(switchBack is AppResult.Success)
    assertEquals(defaultProfileId, engine.activeProfileId.value)
    assertEquals("https://example.com", engine.activeTab.value?.url)
    assertEquals(1, engine.bookmarks.first().size)

    job.cancel()
  }

  @Test
  fun `switchToProfile to unknown profile fails before destroying current WebViews`() = runTest(testDispatcher) {
    engine.initialize()
    val emitted = mutableListOf<BrowserCommand>()
    val job = launch { engine.commands.collect { emitted.add(it) } }
    advanceUntilIdle()

    val originalProfileId = engine.activeProfileId.value
    val result = engine.switchToProfile("missing_profile")
    advanceUntilIdle()

    assertTrue(result is AppResult.Failure)
    assertEquals(originalProfileId, engine.activeProfileId.value)
    assertFalse(emitted.any { it is BrowserCommand.PauseProfileWebViews })
    assertFalse(emitted.any { it is BrowserCommand.DestroyProfileWebViews })
    job.cancel()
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

  private class FakeProfilePersistenceRepository : ProfilePersistenceRepository {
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
    override suspend fun getDefaultProfile(): BrowserProfileEntity? =
      profiles.values.firstOrNull { it.isDefault }
    override suspend fun getActiveProfile(): BrowserProfileEntity? =
      profiles.values.firstOrNull { it.isActive }
    override suspend fun saveProfile(profile: BrowserProfileEntity) {
      profiles[profile.id] = profile
      flow.value = profiles.values.toList()
    }
    override suspend fun activateProfile(profileId: String, lastUsedAt: Long, activeStatus: String, idleStatus: String) {
      profiles.keys.toList().forEach { id ->
        val p = profiles[id]!!
        profiles[id] = p.copy(isActive = id == profileId, lastUsedAt = lastUsedAt, sessionStatus = if (id == profileId) activeStatus else idleStatus)
      }
      flow.value = profiles.values.toList()
    }
    override suspend fun updateAllCompatibilityStatuses(compatibilityStatus: String) = Unit
    override suspend fun deleteProfileAndAssociatedData(profileId: String): Boolean = profiles.remove(profileId) != null
  }

  private class FakeSettingsRepository : SettingsRepository {
    private val state = MutableStateFlow(AppSettings())
    override val settings: Flow<AppSettings> = state
    override suspend fun setSearchEngine(engine: SearchEngine) {}
    override suspend fun setDefaultUserAgentMode(mode: UserAgentMode) {}
    override suspend fun setJavaScriptEnabled(enabled: Boolean) {}
    override suspend fun setHttpsOnly(enabled: Boolean) {}
    override suspend fun setThemeMode(mode: ThemeMode) {}
    override suspend fun setDynamicColorEnabled(enabled: Boolean) {}
  }

  private class FakeBrowserPersistenceRepository : BrowserPersistenceRepository {
    private val tabs = MutableStateFlow<List<BrowserTabEntity>>(emptyList())
    private val bookmarks = MutableStateFlow<List<BookmarkEntity>>(emptyList())
    val history = mutableListOf<BrowserHistoryEntity>()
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
      history.add(entry)
      historyFlow.value = history.toList()
    }

    override suspend fun clearHistory(profileId: String) {
      history.removeAll { it.profileId == profileId }
      historyFlow.value = history.toList()
    }
  }
}
