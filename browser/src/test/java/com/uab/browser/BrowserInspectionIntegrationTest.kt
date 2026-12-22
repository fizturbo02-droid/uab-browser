package com.uab.browser

import android.content.Context
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.core.SearchEngine
import com.uab.core.ThemeMode
import com.uab.core.UserAgentMode
import com.uab.core.WebKitCapabilityReport
import com.uab.inspector.DomInspectionCoordinator
import com.uab.inspector.DomScriptProvider
import com.uab.inspector.FormStateMonitor
import com.uab.inspector.InspectionPortProvider
import com.uab.inspector.InspectionWebViewPort
import com.uab.inspector.JavaScriptInspectionBridge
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BrowserInspectionIntegrationTest {
  private val testDispatcher = StandardTestDispatcher()

  private val dispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = testDispatcher
    override val io: CoroutineDispatcher = testDispatcher
    override val default: CoroutineDispatcher = testDispatcher
  }

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `UabWebViewManager exposes profile-isolated InspectionWebViewPort and increments generation on navigation and destruction`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val assignedKeys = mutableMapOf<WebView, String>()
    val destroyedEvents = mutableListOf<Pair<String, String>>()
    val manager = UabWebViewManager(
      callbacks = noopCallbacks(),
      profileStoreAdapter = createAdapter(assignedKeys),
      onTabDestroyed = { p, t -> destroyedEvents.add(p to t) },
    )

    manager.getOrCreateWebView(
      context = context,
      tabId = "tab-1",
      profileId = "profile-a",
      profileKey = "uab_p_a",
      settings = AppSettings(javaScriptEnabled = true),
      userAgentMode = UserAgentMode.MOBILE,
      targetUrl = "https://example.com",
    )

    val port = manager.getPort("profile-a", "tab-1")
    assertNotNull(port)
    assertEquals("tab-1", port!!.tabId)
    assertEquals("profile-a", port.profileId)
    assertFalse(port.isDestroyed)
    assertTrue(port.isJavaScriptEnabled)
    assertNull("Wrong profileId must never obtain WebView inspection port", manager.getPort("profile-b", "tab-1"))

    val genBefore = port.navigationGeneration
    manager.executeCommand(BrowserCommand.LoadUrl("tab-1", "https://example.org"), AppSettings())
    assertTrue(port.navigationGeneration > genBefore)

    manager.destroyTab("tab-1")
    assertTrue(port.isDestroyed)
    assertNull(manager.getPort("profile-a", "tab-1"))
    assertEquals(listOf("profile-a" to "tab-1"), destroyedEvents)
  }

  @Test
  fun `port metadata is thread-safe and reflects JavaScript setting from background automation threads`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val assignedKeys = mutableMapOf<WebView, String>()
    val manager = UabWebViewManager(
      callbacks = noopCallbacks(),
      profileStoreAdapter = createAdapter(assignedKeys),
    )

    manager.getOrCreateWebView(
      context = context,
      tabId = "tab-bg",
      profileId = "profile-a",
      profileKey = "uab_p_a",
      settings = AppSettings(javaScriptEnabled = true),
      userAgentMode = UserAgentMode.MOBILE,
      targetUrl = "https://www.google.com/search?q=test",
    )

    val port = manager.getExecutionPort("profile-a", "tab-bg")!!
    val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
    try {
      val bgEnabled = executor.submit(java.util.concurrent.Callable { port.isJavaScriptEnabled }).get()
      val bgUrl = executor.submit(java.util.concurrent.Callable { port.currentUrl }).get()
      val bgViewport = executor.submit(java.util.concurrent.Callable { port.getLiveViewportMetadata() }).get()

      assertTrue("isJavaScriptEnabled must remain true when queried from background automation thread", bgEnabled)
      assertEquals("https://www.google.com/search?q=test", bgUrl)
      assertNotNull(bgViewport)
      assertEquals("https://www.google.com/search?q=test", bgViewport!!.pageUrl)

      manager.updateSettingsForAllTabs(
        settings = AppSettings(javaScriptEnabled = false),
        tabModes = mapOf("tab-bg" to UserAgentMode.MOBILE),
      )
      val bgDisabled = executor.submit(java.util.concurrent.Callable { port.isJavaScriptEnabled }).get()
      assertFalse("isJavaScriptEnabled must reflect disabling JavaScript from background thread", bgDisabled)
    } finally {
      executor.shutdownNow()
      manager.destroyTab("tab-bg")
    }
  }

  @Test
  fun `dirty form state integrates with ProfileSwitchGuard and clears safely across navigation and profile switch`() =
    runTest(testDispatcher) {
      val switchGuard = DefaultProfileSwitchGuard()
      val bridge = JavaScriptInspectionBridge(dispatchers)
      val formMonitor = FormStateMonitor(bridge) { isDirty -> switchGuard.setPageFormDirty(isDirty) }
      val coordinator = DomInspectionCoordinator(bridge, formMonitor, dispatchers)

      var pageDirty = false
      val ports = mutableMapOf<Pair<String, String>, InspectionWebViewPort>()
      coordinator.attachPortProvider(object : InspectionPortProvider {
        override fun getPort(profileId: String, tabId: String): InspectionWebViewPort? = ports[profileId to tabId]
      })

      val profilePersistence = InMemoryProfilePersistence()
      val browserPersistence = InMemoryBrowserPersistence()
      val profileManager = DefaultProfileManager(
        persistence = profilePersistence,
        profileStoreAdapter = createAdapter(mutableMapOf()),
        compatibilityChecker = object : ProfileCompatibilityChecker {
          override fun checkCompatibility() = ProfileCompatibilityStatus(true, "Supported")
          override fun inspectWebKitCapabilities(context: Context) = WebKitCapabilityReport("wv", "131", true, true, true)
        },
        switchGuard = switchGuard,
        dispatchers = dispatchers,
      )
      val engine = DefaultBrowserEngine(
        persistence = browserPersistence,
        settingsRepository = InMemorySettingsRepo(),
        profileManager = profileManager,
        switchGuard = switchGuard,
        dispatchers = dispatchers,
        inspectorCoordinator = coordinator,
      )

      engine.initialize()
      advanceUntilIdle()

      engine.navigateTo("https://forms.example.com")
      advanceUntilIdle()
      val tab = engine.activeTab.value!!
      val defaultProfileId = engine.activeProfileId.value

      ports[defaultProfileId to tab.id] = object : InspectionWebViewPort {
        override val tabId: String = tab.id
        override val profileId: String = defaultProfileId
        override val currentUrl: String = "https://forms.example.com"
        override val navigationGeneration: Long = 1L
        override val isDestroyed: Boolean = false
        override val isJavaScriptEnabled: Boolean = true
        override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
          if (script.contains("installed")) {
            onResult(DomScriptProvider.quoteJsString("""{"installed":true,"alreadyActive":false}"""))
          } else {
            onResult(DomScriptProvider.quoteJsString("""{"dirty":$pageDirty,"dirtyControlCount":${if (pageDirty) 1 else 0},"formsCount":1}"""))
          }
        }
      }

      // Page finishes loading -> form monitor installed -> clean
      engine.onPageFinished(tab.id, "https://forms.example.com", "Form Page", false, false)
      advanceUntilIdle()
      assertFalse(switchGuard.evaluateSwitchPrecheck(isActiveTabLoading = false).requiresUserConfirmation)

      // Form becomes dirty -> ProfileSwitchGuard requires user confirmation
      pageDirty = true
      coordinator.refreshActiveFormDirtyState()
      val dirtyPrecheck = switchGuard.evaluateSwitchPrecheck(isActiveTabLoading = false)
      assertTrue(dirtyPrecheck.requiresUserConfirmation)
      assertTrue(dirtyPrecheck.reason.orEmpty().contains("Unsaved form", ignoreCase = true))

      // Switching profile clears dirty state for old profile
      val workProfile = (profileManager.createProfile("Work", avatarIcon = ProfileAvatarIcon.WORK) as AppResult.Success).value
      val switched = engine.switchToProfile(workProfile.id)
      advanceUntilIdle()
      assertTrue(switched is AppResult.Success)
      assertFalse(coordinator.formDirtyState.value.isDirty)
      assertFalse(switchGuard.evaluateSwitchPrecheck(isActiveTabLoading = false).requiresUserConfirmation)
    }

  private fun createAdapter(assignedKeys: MutableMap<WebView, String>): ProfileStoreAdapter =
    object : ProfileStoreAdapter {
      private val created = mutableSetOf("Default")
      override fun isMultiProfileSupported(): Boolean = true
      override fun getOrCreateProfile(profileKey: String): Boolean = created.add(profileKey).let { true }
      override fun hasProfile(profileKey: String): Boolean = profileKey in created
      override fun getAllProfileNames(): List<String> = created.toList()
      override fun deleteProfile(profileKey: String): Boolean = created.remove(profileKey)
      override fun assignProfileToWebView(webView: WebView, profileKey: String): Boolean {
        assignedKeys[webView] = profileKey
        return true
      }
      override fun getAssignedProfileName(webView: WebView): String? = assignedKeys[webView]
    }

  private fun noopCallbacks() = object : WebViewCallbacks {
    override fun onPageStarted(tabId: String, url: String) {}
    override fun onProgressChanged(tabId: String, progress: Int) {}
    override fun onPageFinished(tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) {}
    override fun onNavigationStateUpdated(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {}
    override fun onTitleChanged(tabId: String, title: String) {}
    override fun onReceivedError(tabId: String, errorCode: Int, description: String, failingUrl: String) {}
    override fun onProfileAssigned(tabId: String, profileId: String, verifiedProfileKey: String?) {}
  }

  private class InMemorySettingsRepo : SettingsRepository {
    private val state = MutableStateFlow(AppSettings())
    override val settings: Flow<AppSettings> = state
    override suspend fun setSearchEngine(engine: SearchEngine) {}
    override suspend fun setDefaultUserAgentMode(mode: UserAgentMode) {}
    override suspend fun setJavaScriptEnabled(enabled: Boolean) {}
    override suspend fun setHttpsOnly(enabled: Boolean) {}
    override suspend fun setThemeMode(mode: ThemeMode) {}
    override suspend fun setDynamicColorEnabled(enabled: Boolean) {}
  }

  private class InMemoryProfilePersistence : ProfilePersistenceRepository {
    private val map = linkedMapOf<String, BrowserProfileEntity>()
    private val flow = MutableStateFlow<List<BrowserProfileEntity>>(emptyList())
    override fun observeProfiles(): Flow<List<BrowserProfileEntity>> = flow
    override fun observeTabCountsByProfile(): Flow<Map<String, Int>> = flow.map { emptyMap() }
    override suspend fun ensureDefaultProfile(compatibilityStatus: String): BrowserProfileEntity {
      return map.getOrPut(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID) {
        BrowserProfileEntity(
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
      }.also { flow.value = map.values.toList() }
    }
    override suspend fun getAllProfiles(): List<BrowserProfileEntity> = map.values.toList()
    override suspend fun getProfileById(profileId: String): BrowserProfileEntity? = map[profileId]
    override suspend fun getProfileByName(profileName: String): BrowserProfileEntity? =
      map.values.firstOrNull { it.profileName.equals(profileName, ignoreCase = true) }
    override suspend fun getProfileByKey(profileKey: String): BrowserProfileEntity? =
      map.values.firstOrNull { it.profileKey == profileKey }
    override suspend fun getDefaultProfile(): BrowserProfileEntity? = map.values.firstOrNull { it.isDefault }
    override suspend fun getActiveProfile(): BrowserProfileEntity? = map.values.firstOrNull { it.isActive }
    override suspend fun saveProfile(profile: BrowserProfileEntity) {
      map[profile.id] = profile
      flow.value = map.values.toList()
    }
    override suspend fun activateProfile(profileId: String, lastUsedAt: Long, activeStatus: String, idleStatus: String) {
      map.keys.toList().forEach { id ->
        val p = map[id]!!
        map[id] = p.copy(isActive = id == profileId, lastUsedAt = lastUsedAt, sessionStatus = if (id == profileId) activeStatus else idleStatus)
      }
      flow.value = map.values.toList()
    }
    override suspend fun updateAllCompatibilityStatuses(compatibilityStatus: String) {}
    override suspend fun deleteProfileAndAssociatedData(profileId: String): Boolean = map.remove(profileId) != null
  }

  private class InMemoryBrowserPersistence : BrowserPersistenceRepository {
    private val tabs = MutableStateFlow<List<BrowserTabEntity>>(emptyList())
    private val bookmarks = MutableStateFlow<List<BookmarkEntity>>(emptyList())
    private val history = MutableStateFlow<List<BrowserHistoryEntity>>(emptyList())
    override suspend fun ensureDefaultProfile() = BrowserProfileEntity(
      id = RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID,
      profileName = "Default",
      profileKey = "Default",
      isDefault = true,
      isActive = true,
      createdAt = 1L,
      updatedAt = 1L,
      lastUsedAt = 1L,
    )
    override fun observeTabs(profileId: String): Flow<List<BrowserTabEntity>> = tabs.map { list -> list.filter { it.profileId == profileId } }
    override suspend fun getTabs(profileId: String): List<BrowserTabEntity> = tabs.value.filter { it.profileId == profileId }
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
      tabs.value = tabs.value.map { if (it.profileId == profileId) it.copy(isActive = it.id == activeTabId) else it }
    }
    override fun observeBookmarks(profileId: String): Flow<List<BookmarkEntity>> = bookmarks.map { list -> list.filter { it.profileId == profileId } }
    override suspend fun saveBookmark(bookmark: BookmarkEntity) {
      bookmarks.value = bookmarks.value + bookmark
    }
    override suspend fun deleteBookmark(bookmarkId: String) {
      bookmarks.value = bookmarks.value.filterNot { it.id == bookmarkId }
    }
    override fun observeHistory(profileId: String): Flow<List<BrowserHistoryEntity>> = history.map { list -> list.filter { it.profileId == profileId } }
    override suspend fun recordHistory(entry: BrowserHistoryEntity) {
      history.value = history.value + entry
    }
    override suspend fun clearHistory(profileId: String) {
      history.value = history.value.filterNot { it.profileId == profileId }
    }
  }
}
