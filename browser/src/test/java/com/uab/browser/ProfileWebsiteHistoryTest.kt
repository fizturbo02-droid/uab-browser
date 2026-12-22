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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProfileWebsiteHistoryTest {
  private val testDispatcher = StandardTestDispatcher()
  private var fakeNow = 1_700_000_000_000L

  private val dispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = testDispatcher
    override val io: CoroutineDispatcher = testDispatcher
    override val default: CoroutineDispatcher = testDispatcher
  }

  private lateinit var fakePersistence: InMemoryHistoryBrowserPersistence
  private lateinit var fakeProfilePersistence: InMemoryProfilePersistence
  private lateinit var fakeSettings: FakeSettingsRepository
  private lateinit var switchGuard: DefaultProfileSwitchGuard
  private lateinit var profileManager: DefaultProfileManager
  private lateinit var engine: DefaultBrowserEngine

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    fakeNow = 1_700_000_000_000L
    fakePersistence = InMemoryHistoryBrowserPersistence()
    fakeProfilePersistence = InMemoryProfilePersistence()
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
      clock = { fakeNow },
    )
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `website history is isolated per profile and supports delete and clear without affecting other profiles`() = runTest(testDispatcher) {
    engine.initialize()
    advanceUntilIdle()

    val defaultTabId = engine.activeTabId.value!!
    engine.onPageFinished(
      tabId = defaultTabId,
      url = "https://news.example.com/headlines",
      title = "Example News",
      canGoBack = false,
      canGoForward = false,
    )
    advanceUntilIdle()
    fakeNow += 60_000L
    engine.onPageFinished(
      tabId = defaultTabId,
      url = "https://docs.example.com/guide",
      title = "Docs Guide",
      canGoBack = true,
      canGoForward = false,
    )
    advanceUntilIdle()

    val workProfile = (profileManager.createProfile(
      profileName = "Work",
      description = "Work session",
      avatarColor = 0xFF4CAF50L,
      avatarIcon = ProfileAvatarIcon.WORK,
    ) as AppResult.Success).value
    advanceUntilIdle()

    assertTrue(engine.switchToProfile(workProfile.id) is AppResult.Success)
    advanceUntilIdle()

    // Active history switches cleanly to Work (empty initially)
    assertTrue(engine.history.first().isEmpty())

    val workTabId = engine.activeTabId.value!!
    fakeNow += 60_000L
    engine.onPageFinished(
      tabId = workTabId,
      url = "https://portal.work.example.org/dashboard",
      title = "Work Portal",
      canGoBack = false,
      canGoForward = false,
    )
    advanceUntilIdle()

    val workHistory = engine.observeHistoryForProfile(workProfile.id).first()
    val defaultHistory = engine.observeHistoryForProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID).first()

    assertEquals(1, workHistory.size)
    assertEquals("https://portal.work.example.org/dashboard", workHistory.first().url)
    assertEquals(2, defaultHistory.size)
    assertEquals(
      listOf("https://docs.example.com/guide", "https://news.example.com/headlines"),
      defaultHistory.map { it.url },
    )

    // Delete a single entry from Default profile without touching Work
    val docsEntry = defaultHistory.first { it.url == "https://docs.example.com/guide" }
    engine.deleteHistoryEntry(docsEntry.id, profileId = RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID)
    advanceUntilIdle()

    val remainingDefault = engine.observeHistoryForProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID).first()
    assertEquals(1, remainingDefault.size)
    assertEquals("https://news.example.com/headlines", remainingDefault.first().url)
    assertEquals(1, engine.observeHistoryForProfile(workProfile.id).first().size)

    // Clear Work profile history without touching Default profile history
    engine.clearHistory(workProfile.id)
    advanceUntilIdle()

    assertTrue(engine.observeHistoryForProfile(workProfile.id).first().isEmpty())
    assertEquals(1, engine.observeHistoryForProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID).first().size)
  }

  @Test
  fun `recording redacts sensitive query tokens, skips internal pages, deduplicates rapid reloads, and updates SPA titles`() = runTest(testDispatcher) {
    engine.initialize()
    advanceUntilIdle()

    val tabId = engine.activeTabId.value!!
    // Internal / non-http pages must not be recorded
    engine.onPageFinished(tabId, "about:blank", "Blank", false, false)
    engine.onPageFinished(tabId, UrlNormalizer.INTERNAL_HOME_URL, "Home", false, false)
    advanceUntilIdle()
    assertTrue(engine.history.first().isEmpty())

    // Sensitive tokens in query string must be redacted
    engine.onPageFinished(
      tabId = tabId,
      url = "https://app.example.com/callback?token=secret123&tab=home&api_key=xyz999",
      title = "app.example.com",
      canGoBack = false,
      canGoForward = false,
    )
    advanceUntilIdle()

    val afterFirst = engine.history.first()
    assertEquals(1, afterFirst.size)
    val savedUrl = afterFirst.first().url
    assertFalse(savedUrl.contains("secret123"))
    assertFalse(savedUrl.contains("xyz999"))
    assertTrue(savedUrl.contains("token=[REDACTED]"))
    assertTrue(savedUrl.contains("api_key=[REDACTED]"))
    assertTrue(savedUrl.contains("tab=home"))

    // Rapid duplicate finish within 30s updates existing entry instead of creating duplicates
    fakeNow += 5_000L
    engine.onPageFinished(
      tabId = tabId,
      url = "https://app.example.com/callback?token=secret123&tab=home&api_key=xyz999",
      title = "Dashboard",
      canGoBack = false,
      canGoForward = false,
    )
    advanceUntilIdle()

    val afterDedup = engine.history.first()
    assertEquals(1, afterDedup.size)
    assertEquals("Dashboard", afterDedup.first().title)

    // Subsequent onTitleChanged refreshes the latest entry's title cleanly
    fakeNow += 2_000L
    engine.onTitleChanged(tabId, "Dashboard — Overview")
    advanceUntilIdle()

    val afterTitleUpdate = engine.history.first()
    assertEquals(1, afterTitleUpdate.size)
    assertEquals("Dashboard — Overview", afterTitleUpdate.first().title)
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

  private class FakeSettingsRepository : SettingsRepository {
    private val state = MutableStateFlow(AppSettings())
    override val settings: Flow<AppSettings> = state
    override suspend fun setSearchEngine(engine: SearchEngine) = Unit
    override suspend fun setDefaultUserAgentMode(mode: UserAgentMode) = Unit
    override suspend fun setJavaScriptEnabled(enabled: Boolean) = Unit
    override suspend fun setHttpsOnly(enabled: Boolean) = Unit
    override suspend fun setThemeMode(mode: ThemeMode) = Unit
    override suspend fun setDynamicColorEnabled(enabled: Boolean) = Unit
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
        val p = profiles[id] ?: return@forEach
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

  private class InMemoryHistoryBrowserPersistence : BrowserPersistenceRepository {
    private val tabs = MutableStateFlow<List<BrowserTabEntity>>(emptyList())
    private val bookmarks = MutableStateFlow<List<BookmarkEntity>>(emptyList())
    private val historyFlow = MutableStateFlow<List<BrowserHistoryEntity>>(emptyList())
    private var nextHistoryId = 1L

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
      historyFlow.map { list ->
        list.filter { it.profileId == profileId }.sortedByDescending { it.visitedAtMillis }
      }

    override suspend fun getLatestHistoryEntry(profileId: String): BrowserHistoryEntity? =
      historyFlow.value
        .filter { it.profileId == profileId }
        .maxByOrNull { it.visitedAtMillis }

    override suspend fun recordHistory(entry: BrowserHistoryEntity) {
      val assigned = if (entry.id == 0L) entry.copy(id = nextHistoryId++) else entry
      historyFlow.value = historyFlow.value + assigned
    }

    override suspend fun updateHistoryEntry(
      profileId: String,
      entryId: Long,
      title: String,
      visitedAtMillis: Long,
    ) {
      historyFlow.value = historyFlow.value.map { item ->
        if (item.profileId == profileId && item.id == entryId) {
          item.copy(title = title, visitedAtMillis = visitedAtMillis)
        } else {
          item
        }
      }
    }

    override suspend fun deleteHistoryEntry(profileId: String, entryId: Long) {
      historyFlow.value = historyFlow.value.filterNot { it.profileId == profileId && it.id == entryId }
    }

    override suspend fun clearHistory(profileId: String) {
      historyFlow.value = historyFlow.value.filterNot { it.profileId == profileId }
    }
  }
}
