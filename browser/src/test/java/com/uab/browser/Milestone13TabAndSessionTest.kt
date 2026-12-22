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
import com.uab.profiles.ProfileCompatibilityChecker
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileStoreAdapter
import com.uab.storage.entities.BookmarkEntity
import com.uab.storage.entities.BrowserHistoryEntity
import com.uab.storage.entities.BrowserProfileEntity
import com.uab.storage.entities.BrowserSessionStateEntity
import com.uab.storage.entities.BrowserTabEntity
import com.uab.storage.entities.RecentlyClosedTabEntity
import com.uab.storage.entities.TabGroupEntity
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
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Milestone13TabAndSessionTest {
  private val testDispatcher = StandardTestDispatcher()

  private val dispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = testDispatcher
    override val io: CoroutineDispatcher = testDispatcher
    override val default: CoroutineDispatcher = testDispatcher
  }

  private lateinit var persistence: FakeRichBrowserPersistence
  private lateinit var profilePersistence: FakeProfilePersistence
  private lateinit var settingsRepo: FakeMutableSettingsRepository
  private lateinit var switchGuard: DefaultProfileSwitchGuard
  private lateinit var profileManager: DefaultProfileManager
  private var nowMillis = 1_000_000L

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    persistence = FakeRichBrowserPersistence()
    profilePersistence = FakeProfilePersistence()
    settingsRepo = FakeMutableSettingsRepository()
    switchGuard = DefaultProfileSwitchGuard()
    profileManager = DefaultProfileManager(
      persistence = profilePersistence,
      profileStoreAdapter = FakeStoreAdapter(),
      compatibilityChecker = FakeCompat(),
      switchGuard = switchGuard,
      dispatchers = dispatchers,
    )
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun buildEngine(): DefaultBrowserEngine = DefaultBrowserEngine(
    persistence = persistence,
    settingsRepository = settingsRepo,
    profileManager = profileManager,
    switchGuard = switchGuard,
    dispatchers = dispatchers,
    clock = { nowMillis += 100L; nowMillis },
  )

  @Test
  fun `duplicate, pin, reorder, search, and filter tabs stay ordered and profile scoped`() = runTest(testDispatcher) {
    val engine = buildEngine()
    engine.initialize()
    advanceUntilIdle()

    val tab1 = engine.activeTab.value!!
    engine.navigateTo("https://example.com/alpha")
    engine.onPageFinished(tab1.id, "https://example.com/alpha", "Alpha Docs", false, false)

    val tab2 = engine.openNewTab("https://developer.mozilla.org/beta")
    engine.onPageFinished(tab2.id, "https://developer.mozilla.org/beta", "MDN Beta", false, false)

    val dup = engine.duplicateTab(tab1.id)
    assertNotNull(dup)
    assertEquals(tab1.profileId, dup!!.profileId)
    assertEquals(tab1.profileKey, dup.profileKey)
    assertEquals("https://example.com/alpha", dup.url)
    assertFalse(dup.isPinned)
    assertNotEquals(tab1.id, dup.id)

    // Pin tab2 -> moves ahead of unpinned tabs
    engine.pinTab(tab2.id, pinned = true)
    assertTrue(engine.tabs.value.first().isPinned)
    assertEquals(tab2.id, engine.tabs.value.first().id)

    // Reorder unpinned dup to index 1
    engine.reorderTab(dup.id, 1)
    assertEquals(listOf(tab2.id, dup.id, tab1.id), engine.tabs.value.map { it.id })

    // Filter search & pinned mode
    val pinnedFiltered = DefaultBrowserEngine.filterTabs(
      engine.tabs.value,
      TabFilterQuery(filterMode = TabFilterMode.PINNED),
    )
    assertEquals(listOf(tab2.id), pinnedFiltered.map { it.id })

    val searchFiltered = DefaultBrowserEngine.filterTabs(
      engine.tabs.value,
      TabFilterQuery(searchQuery = "mozilla"),
    )
    assertEquals(listOf(tab2.id), searchFiltered.map { it.id })
  }

  @Test
  fun `tab groups create update collapse assign ungroup and delete cleanly per profile`() = runTest(testDispatcher) {
    val engine = buildEngine()
    engine.initialize()
    advanceUntilIdle()

    val t1 = engine.activeTab.value!!
    val t2 = engine.openNewTab("https://example.com/2")
    val group = engine.createTabGroup(
      name = "Shopping",
      colorArgb = TabGroupPalette.colors[1],
      initialTabIds = listOf(t1.id, t2.id),
    )
    assertNotNull(group)
    assertEquals(1, engine.tabGroups.first().size)
    assertEquals(group!!.id, engine.tabs.value.first { it.id == t1.id }.groupId)
    assertEquals(group.id, engine.tabs.value.first { it.id == t2.id }.groupId)

    engine.updateTabGroup(group.id, "Checkout", TabGroupPalette.colors[3])
    val updated = engine.tabGroups.first().single()
    assertEquals("Checkout", updated.name)
    assertEquals(TabGroupPalette.colors[3], updated.colorArgb)

    engine.toggleTabGroupCollapsed(group.id)
    assertTrue(engine.tabGroups.first().single().isCollapsed)

    // Switch to another profile -> groups must be isolated
    val work = (profileManager.createProfile("Work") as AppResult.Success).value
    engine.switchToProfile(work.id)
    advanceUntilIdle()
    assertTrue(engine.tabGroups.first().isEmpty())

    // Switch back -> group still exists, ungroup preserves tabs
    engine.switchToProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID)
    advanceUntilIdle()
    engine.deleteTabGroup(group.id, closeGroupedTabs = false)
    assertTrue(engine.tabGroups.first().isEmpty())
    assertTrue(engine.tabs.value.all { it.groupId == null })
  }

  @Test
  fun `closing tab records sanitized URL into recently closed history and restores into owning profile`() = runTest(testDispatcher) {
    val engine = buildEngine()
    engine.initialize()
    advanceUntilIdle()

    val secretTab = engine.openNewTab("https://portal.example.com/auth/callback?token=secret123&tab=overview#frag")
    engine.onPageFinished(
      secretTab.id,
      "https://portal.example.com/auth/callback?token=secret123&tab=overview#frag",
      "Portal Overview",
      false,
      false,
    )
    engine.closeTab(secretTab.id)
    advanceUntilIdle()

    val closedList = engine.recentlyClosedTabs.first()
    assertEquals(1, closedList.size)
    val entry = closedList.single()
    assertFalse("Auth token must not leak into recently closed history", entry.sanitizedUrl.contains("secret123"))
    assertEquals(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, entry.profileId)

    // Cross-profile safety: another profile must NOT see or restore default_profile's closed tabs
    val work = (profileManager.createProfile("Work") as AppResult.Success).value
    engine.switchToProfile(work.id)
    advanceUntilIdle()
    assertNull(engine.restoreRecentlyClosedTab(entry.id))

    // Switching back allows safe restoration into default_profile
    engine.switchToProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID)
    advanceUntilIdle()
    val restored = engine.restoreRecentlyClosedTab(entry.id)
    assertNotNull(restored)
    assertEquals(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, restored!!.profileId)
    assertTrue(engine.recentlyClosedTabs.first().isEmpty())
  }

  @Test
  fun `maxTabsPerProfile limit evicts oldest unpinned tab and blocks opening when all tabs are pinned`() = runTest(testDispatcher) {
    settingsRepo.update(AppSettings(maxTabsPerProfile = 10))
    val engine = buildEngine()
    engine.initialize()
    advanceUntilIdle()

    val firstTab = engine.activeTab.value!!
    engine.navigateTo("https://example.com/0")
    // Fill up to limit (10)
    for (i in 1..9) {
      engine.openNewTab("https://example.com/$i")
    }
    assertEquals(10, engine.tabs.value.size)

    // Opening an 11th tab evicts oldest non-pinned, non-active tab and records it in recently closed
    val eleventh = engine.openNewTab("https://example.com/10")
    assertEquals(10, engine.tabs.value.size)
    assertFalse(engine.tabs.value.any { it.id == firstTab.id })
    assertTrue(engine.tabs.value.any { it.id == eleventh.id })
    assertFalse(engine.recentlyClosedTabs.first().isEmpty())

    // Pin all 10 tabs -> attempting 11th returns active/existing tab with status banner without breaking limit
    engine.tabs.value.forEach { tab -> engine.pinTab(tab.id, true) }
    val blocked = engine.openNewTab("https://example.com/11")
    assertEquals(10, engine.tabs.value.size)
    assertNotNull(engine.statusBannerMessage.value)
    assertTrue(blocked.id in engine.tabs.value.map { it.id })
  }

  @Test
  fun `cold launch session restore prompt lets user restore tabs or start fresh cleanly`() = runTest(testDispatcher) {
    profilePersistence.ensureDefaultProfile("ISOLATED_SUPPORTED")
    persistence.saveTabs(
      listOf(
        BrowserTabEntity(
          id = "saved_1",
          profileId = RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID,
          title = "Saved Docs",
          url = "https://developer.mozilla.org",
          isActive = true,
          orderIndex = 0,
          userAgentMode = UserAgentMode.MOBILE.name,
          updatedAtMillis = 5000L,
        ),
        BrowserTabEntity(
          id = "saved_2",
          profileId = RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID,
          title = "Example",
          url = "https://example.com",
          isActive = false,
          orderIndex = 1,
          userAgentMode = UserAgentMode.MOBILE.name,
          updatedAtMillis = 6000L,
        ),
      )
    )
    persistence.saveSessionState(
      BrowserSessionStateEntity(
        profileId = RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID,
        lastActiveTabId = "saved_1",
        hasPendingRestorePrompt = true,
        savedTabCount = 2,
        lastCleanShutdown = true,
        savedAtMillis = 6000L,
      )
    )

    // Case A: Prompt shown -> user chooses Restore Tabs
    val engineRestore = buildEngine()
    engineRestore.initialize()
    advanceUntilIdle()

    val prompt = engineRestore.sessionRestorePrompt.value
    assertNotNull(prompt)
    assertEquals(2, prompt!!.tabCount)
    engineRestore.resolveSessionRestorePrompt(restorePreviousSession = true)
    advanceUntilIdle()
    assertNull(engineRestore.sessionRestorePrompt.value)
    assertEquals(2, engineRestore.tabs.value.size)

    // Case B: Re-seed prompt and user chooses Start Fresh -> old tabs archived to recently closed
    persistence.saveSessionState(
      BrowserSessionStateEntity(
        profileId = RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID,
        lastActiveTabId = "saved_1",
        hasPendingRestorePrompt = true,
        savedTabCount = 2,
        lastCleanShutdown = true,
        savedAtMillis = 7000L,
      )
    )
    val engineFresh = buildEngine()
    engineFresh.initialize()
    advanceUntilIdle()
    assertNotNull(engineFresh.sessionRestorePrompt.value)

    engineFresh.resolveSessionRestorePrompt(restorePreviousSession = false)
    advanceUntilIdle()
    assertNull(engineFresh.sessionRestorePrompt.value)
    assertEquals(1, engineFresh.tabs.value.size)
    assertEquals(UrlNormalizer.INTERNAL_HOME_URL, engineFresh.activeTab.value?.url)
    assertEquals(2, engineFresh.recentlyClosedTabs.first().size)
  }

  @Test
  fun `sensitivity classifier redacts thumbnails for auth payment non-http and dirty form pages`() {
    val loginTab = BrowserTabState(
      id = "t1",
      profileId = "default_profile",
      title = "Sign in",
      url = "https://accounts.example.com/login",
    )
    assertNotNull(TabSensitivityClassifier.evaluateSensitivityReason(loginTab, isPageFormDirty = false))

    val checkoutTab = loginTab.copy(title = "Cart", url = "https://shop.example.com/checkout")
    assertNotNull(TabSensitivityClassifier.evaluateSensitivityReason(checkoutTab, isPageFormDirty = false))

    val fileTab = loginTab.copy(title = "Local", url = "file:///data/user/0/secret.txt")
    assertNotNull(TabSensitivityClassifier.evaluateSensitivityReason(fileTab, isPageFormDirty = false))

    val safeTab = loginTab.copy(title = "Reference", url = "https://developer.mozilla.org/en-US/docs/Web")
    assertNull(TabSensitivityClassifier.evaluateSensitivityReason(safeTab, isPageFormDirty = false))
    assertNotNull(TabSensitivityClassifier.evaluateSensitivityReason(safeTab, isPageFormDirty = true))
  }

  private class FakeCompat : ProfileCompatibilityChecker {
    override fun checkCompatibility(): ProfileCompatibilityStatus = ProfileCompatibilityStatus(true, "Supported")
    override fun inspectWebKitCapabilities(context: Context): WebKitCapabilityReport =
      WebKitCapabilityReport("webview", "131", true, true, true)
  }

  private class FakeStoreAdapter : ProfileStoreAdapter {
    private val names = mutableSetOf("Default")
    override fun isMultiProfileSupported(): Boolean = true
    override fun getOrCreateProfile(profileKey: String): Boolean = names.add(profileKey).let { true }
    override fun hasProfile(profileKey: String): Boolean = profileKey in names
    override fun getAllProfileNames(): List<String> = names.toList()
    override fun deleteProfile(profileKey: String): Boolean = names.remove(profileKey)
    override fun assignProfileToWebView(webView: WebView, profileKey: String): Boolean = true
    override fun getAssignedProfileName(webView: WebView): String? = null
  }

  private class FakeProfilePersistence : ProfilePersistenceRepository {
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
        profiles[id] = p.copy(isActive = id == profileId, lastUsedAt = lastUsedAt)
      }
      flow.value = profiles.values.toList()
    }
    override suspend fun updateAllCompatibilityStatuses(compatibilityStatus: String) = Unit
    override suspend fun deleteProfileAndAssociatedData(profileId: String): Boolean = profiles.remove(profileId) != null
  }

  private class FakeMutableSettingsRepository : SettingsRepository {
    private val state = MutableStateFlow(AppSettings())
    override val settings: Flow<AppSettings> = state
    fun update(newValue: AppSettings) { state.value = newValue }
    override suspend fun setSearchEngine(engine: SearchEngine) {}
    override suspend fun setDefaultUserAgentMode(mode: UserAgentMode) {}
    override suspend fun setJavaScriptEnabled(enabled: Boolean) {}
    override suspend fun setHttpsOnly(enabled: Boolean) {}
    override suspend fun setThemeMode(mode: ThemeMode) {}
    override suspend fun setDynamicColorEnabled(enabled: Boolean) {}
    override suspend fun setMaxTabsPerProfile(limit: Int) { state.value = state.value.copy(maxTabsPerProfile = limit) }
    override suspend fun setMaxLiveWebViewsPerProfile(limit: Int) { state.value = state.value.copy(maxLiveWebViewsPerProfile = limit) }
    override suspend fun setAutoSuspendBackgroundTabs(enabled: Boolean) { state.value = state.value.copy(autoSuspendBackgroundTabs = enabled) }
    override suspend fun setAskBeforeRestoringSession(enabled: Boolean) { state.value = state.value.copy(askBeforeRestoringSession = enabled) }
  }

  private class FakeRichBrowserPersistence : BrowserPersistenceRepository {
    private val tabs = MutableStateFlow<List<BrowserTabEntity>>(emptyList())
    private val groups = MutableStateFlow<List<TabGroupEntity>>(emptyList())
    private val closed = MutableStateFlow<List<RecentlyClosedTabEntity>>(emptyList())
    private val bookmarks = MutableStateFlow<List<BookmarkEntity>>(emptyList())
    private val history = MutableStateFlow<List<BrowserHistoryEntity>>(emptyList())
    private val sessions = linkedMapOf<String, BrowserSessionStateEntity>()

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
      tabs.map { list -> list.filter { it.profileId == profileId }.sortedBy { it.orderIndex } }
    override suspend fun getTabs(profileId: String): List<BrowserTabEntity> =
      tabs.value.filter { it.profileId == profileId }.sortedBy { it.orderIndex }
    override suspend fun saveTab(tab: BrowserTabEntity) {
      tabs.value = tabs.value.filterNot { it.id == tab.id } + tab
    }
    override suspend fun saveTabs(tabs: List<BrowserTabEntity>) {
      val ids = tabs.map { it.id }.toSet()
      this.tabs.value = this.tabs.value.filterNot { it.id in ids } + tabs
    }
    override suspend fun replaceTabsForProfile(profileId: String, tabs: List<BrowserTabEntity>) {
      this.tabs.value = this.tabs.value.filterNot { it.profileId == profileId } + tabs
    }
    override suspend fun deleteTab(tabId: String) {
      tabs.value = tabs.value.filterNot { it.id == tabId }
    }
    override suspend fun setActiveTab(profileId: String, activeTabId: String) {
      tabs.value = tabs.value.map { if (it.profileId == profileId) it.copy(isActive = it.id == activeTabId) else it }
    }
    override fun observeBookmarks(profileId: String): Flow<List<BookmarkEntity>> =
      bookmarks.map { it.filter { b -> b.profileId == profileId } }
    override suspend fun saveBookmark(bookmark: BookmarkEntity) { bookmarks.value = bookmarks.value + bookmark }
    override suspend fun deleteBookmark(bookmarkId: String) { bookmarks.value = bookmarks.value.filterNot { it.id == bookmarkId } }
    override fun observeHistory(profileId: String): Flow<List<BrowserHistoryEntity>> =
      history.map { it.filter { h -> h.profileId == profileId } }
    override suspend fun recordHistory(entry: BrowserHistoryEntity) { history.value = history.value + entry }
    override suspend fun clearHistory(profileId: String) { history.value = history.value.filterNot { it.profileId == profileId } }

    override fun observeTabGroups(profileId: String): Flow<List<TabGroupEntity>> =
      groups.map { list -> list.filter { it.profileId == profileId }.sortedBy { it.orderIndex } }
    override suspend fun getTabGroups(profileId: String): List<TabGroupEntity> =
      groups.value.filter { it.profileId == profileId }.sortedBy { it.orderIndex }
    override suspend fun saveTabGroup(group: TabGroupEntity) {
      groups.value = groups.value.filterNot { it.id == group.id } + group
    }
    override suspend fun deleteTabGroup(profileId: String, groupId: String) {
      tabs.value = tabs.value.map { if (it.profileId == profileId && it.groupId == groupId) it.copy(groupId = null) else it }
      groups.value = groups.value.filterNot { it.profileId == profileId && it.id == groupId }
    }

    override fun observeRecentlyClosedTabs(profileId: String, limit: Int): Flow<List<RecentlyClosedTabEntity>> =
      closed.map { list -> list.filter { it.profileId == profileId }.sortedByDescending { it.closedAtMillis }.take(limit) }
    override suspend fun getRecentlyClosedTabs(profileId: String, limit: Int): List<RecentlyClosedTabEntity> =
      closed.value.filter { it.profileId == profileId }.sortedByDescending { it.closedAtMillis }.take(limit)
    override suspend fun getRecentlyClosedTab(profileId: String, closedId: String): RecentlyClosedTabEntity? =
      closed.value.firstOrNull { it.profileId == profileId && it.id == closedId }
    override suspend fun saveRecentlyClosedTab(entry: RecentlyClosedTabEntity, maxEntries: Int) {
      val others = closed.value.filterNot { it.profileId == entry.profileId }
      val forProfile = (closed.value.filter { it.profileId == entry.profileId && it.id != entry.id } + entry)
        .sortedByDescending { it.closedAtMillis }
        .take(maxEntries)
      closed.value = others + forProfile
    }
    override suspend fun deleteRecentlyClosedTab(profileId: String, closedId: String) {
      closed.value = closed.value.filterNot { it.profileId == profileId && it.id == closedId }
    }
    override suspend fun clearRecentlyClosedTabs(profileId: String) {
      closed.value = closed.value.filterNot { it.profileId == profileId }
    }
    override suspend fun getSessionState(profileId: String): BrowserSessionStateEntity? = sessions[profileId]
    override suspend fun saveSessionState(state: BrowserSessionStateEntity) { sessions[state.profileId] = state }
  }
}
