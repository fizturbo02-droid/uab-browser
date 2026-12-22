package com.uab.browser

import android.content.Context
import android.webkit.WebView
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
import com.uab.recorder.InteractionCaptureBridge
import com.uab.recorder.RecordedActionRepository
import com.uab.recorder.RecordingSessionManager
import com.uab.recorder.RecordingSessionStatus
import com.uab.storage.entities.BookmarkEntity
import com.uab.storage.entities.BrowserHistoryEntity
import com.uab.storage.entities.BrowserProfileEntity
import com.uab.storage.entities.BrowserTabEntity
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.repository.AppSettings
import com.uab.storage.repository.BrowserPersistenceRepository
import com.uab.storage.repository.ProfilePersistenceRepository
import com.uab.storage.repository.RecordingPersistenceRepository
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BrowserRecorderIntegrationTest {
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
  fun `active recording integrates with ProfileSwitchGuard finalizes cleanly on profile switch and never leaks across profiles`() =
    runTest(testDispatcher) {
      val switchGuard = DefaultProfileSwitchGuard()
      val jsBridge = JavaScriptInspectionBridge(dispatchers)
      val formMonitor = FormStateMonitor(jsBridge)
      val inspector = DomInspectionCoordinator(jsBridge, formMonitor, dispatchers)
      val recordingPersistence = InMemoryRecordingPersistence()
      val recorderRepo = RecordedActionRepository(recordingPersistence)
      val recorderManager = RecordingSessionManager(
        domInspector = inspector,
        captureBridge = InteractionCaptureBridge(jsBridge),
        repository = recorderRepo,
        switchGuard = switchGuard,
        dispatchers = dispatchers,
        pollIntervalMillis = 0L,
      )

      val ports = mutableMapOf<Pair<String, String>, InspectionWebViewPort>()
      val portProvider = object : InspectionPortProvider {
        override fun getPort(profileId: String, tabId: String): InspectionWebViewPort? = ports[profileId to tabId]
      }
      inspector.attachPortProvider(portProvider)
      recorderManager.attachPortProvider(portProvider)

      val profileManager = DefaultProfileManager(
        persistence = InMemoryProfilePersistence(),
        profileStoreAdapter = createAdapter(),
        compatibilityChecker = object : ProfileCompatibilityChecker {
          override fun checkCompatibility() = ProfileCompatibilityStatus(true, "Supported")
          override fun inspectWebKitCapabilities(context: Context) = WebKitCapabilityReport("wv", "131", true, true, true)
        },
        switchGuard = switchGuard,
        dispatchers = dispatchers,
      )
      val engine = DefaultBrowserEngine(
        persistence = InMemoryBrowserPersistence(),
        settingsRepository = InMemorySettingsRepo(),
        profileManager = profileManager,
        switchGuard = switchGuard,
        dispatchers = dispatchers,
        inspectorCoordinator = inspector,
        recordingSessionManager = recorderManager,
      )

      engine.initialize()
      advanceUntilIdle()
      engine.navigateTo("https://portal.example.com")
      advanceUntilIdle()

      val defaultProfileId = engine.activeProfileId.value
      val activeTab = engine.activeTab.value!!

      ports[defaultProfileId to activeTab.id] = object : InspectionWebViewPort {
        override val tabId = activeTab.id
        override val profileId = defaultProfileId
        override val currentUrl = "https://portal.example.com"
        override val navigationGeneration = 1L
        override val isDestroyed = false
        override val isJavaScriptEnabled = true
        override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
          when {
            script.contains("attachToDocument") -> onResult(DomScriptProvider.quoteJsString("""{"installed":true}"""))
            script.contains("window.__uabRecorder.drain") -> onResult(DomScriptProvider.quoteJsString("""{"active":true,"paused":false,"events":[]}"""))
            script.contains("uninstall") -> onResult(DomScriptProvider.quoteJsString("""{"uninstalled":true}"""))
            else -> onResult(DomScriptProvider.quoteJsString("""{"ok":true}"""))
          }
        }
      }

      // Start recording on Default profile
      assertTrue(recorderManager.startRecordingSession("Portal Session") is AppResult.Success)
      assertEquals(RecordingSessionStatus.RECORDING, recorderManager.recordingSnapshot.value.status)

      // ProfileSwitchGuard reports active recording
      val precheck = switchGuard.evaluateSwitchPrecheck(isActiveTabLoading = false)
      assertTrue(precheck.blockedByAutomation)
      assertTrue(precheck.reason.orEmpty().contains("recording", ignoreCase = true))

      // Switching profile triggers safe pause/finalization and clears recording state on new profile
      val workProfile = (profileManager.createProfile("Work", avatarIcon = ProfileAvatarIcon.WORK) as AppResult.Success).value
      val switched = engine.switchToProfile(workProfile.id)
      advanceUntilIdle()
      assertTrue(switched is AppResult.Success)
      assertFalse(recorderManager.recordingSnapshot.value.status.isActiveCapture())
      assertFalse(switchGuard.isAutomationRunning())
      assertEquals(workProfile.id, recorderManager.recordingSnapshot.value.profileId)
    }

  private fun createAdapter(): ProfileStoreAdapter = object : ProfileStoreAdapter {
    private val created = mutableSetOf("Default")
    override fun isMultiProfileSupported(): Boolean = true
    override fun getOrCreateProfile(profileKey: String): Boolean = created.add(profileKey).let { true }
    override fun hasProfile(profileKey: String): Boolean = profileKey in created
    override fun getAllProfileNames(): List<String> = created.toList()
    override fun deleteProfile(profileKey: String): Boolean = created.remove(profileKey)
    override fun assignProfileToWebView(webView: WebView, profileKey: String): Boolean = true
    override fun getAssignedProfileName(webView: WebView): String? = null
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
    override suspend fun ensureDefaultProfile(compatibilityStatus: String): BrowserProfileEntity =
      map.getOrPut(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID) {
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
    override suspend fun saveTab(tab: BrowserTabEntity) { tabs.value = tabs.value.filterNot { it.id == tab.id } + tab }
    override suspend fun saveTabs(tabs: List<BrowserTabEntity>) {
      val ids = tabs.map { it.id }.toSet()
      this.tabs.value = this.tabs.value.filterNot { it.id in ids } + tabs
    }
    override suspend fun deleteTab(tabId: String) { tabs.value = tabs.value.filterNot { it.id == tabId } }
    override suspend fun setActiveTab(profileId: String, activeTabId: String) {
      tabs.value = tabs.value.map { if (it.profileId == profileId) it.copy(isActive = it.id == activeTabId) else it }
    }
    override fun observeBookmarks(profileId: String): Flow<List<BookmarkEntity>> = bookmarks.map { list -> list.filter { it.profileId == profileId } }
    override suspend fun saveBookmark(bookmark: BookmarkEntity) { bookmarks.value = bookmarks.value + bookmark }
    override suspend fun deleteBookmark(bookmarkId: String) { bookmarks.value = bookmarks.value.filterNot { it.id == bookmarkId } }
    override fun observeHistory(profileId: String): Flow<List<BrowserHistoryEntity>> = history.map { list -> list.filter { it.profileId == profileId } }
    override suspend fun recordHistory(entry: BrowserHistoryEntity) { history.value = history.value + entry }
    override suspend fun clearHistory(profileId: String) { history.value = history.value.filterNot { it.profileId == profileId } }
  }

  private class InMemoryRecordingPersistence : RecordingPersistenceRepository {
    private val sessions = MutableStateFlow<Map<String, RecordingSessionEntity>>(emptyMap())
    private val actions = MutableStateFlow<Map<String, List<RecordedActionEntity>>>(emptyMap())
    override fun observeAllSessions(): Flow<List<RecordingSessionEntity>> = sessions.map { it.values.toList() }
    override fun observeSessionsForProfile(profileId: String): Flow<List<RecordingSessionEntity>> =
      sessions.map { it.values.filter { s -> s.profileId == profileId } }
    override fun observeSession(recordingId: String): Flow<RecordingSessionEntity?> = sessions.map { it[recordingId] }
    override fun observeActions(recordingId: String): Flow<List<RecordedActionEntity>> = actions.map { it[recordingId].orEmpty() }
    override suspend fun getSession(recordingId: String): RecordingSessionEntity? = sessions.value[recordingId]
    override suspend fun getActions(recordingId: String): List<RecordedActionEntity> = actions.value[recordingId].orEmpty()
    override suspend fun saveSessionWithActions(session: RecordingSessionEntity, actions: List<RecordedActionEntity>) {
      sessions.value = sessions.value + (session.id to session)
      this.actions.value = this.actions.value + (session.id to actions)
    }
    override suspend fun replaceActions(recordingId: String, actions: List<RecordedActionEntity>, updatedAtMillis: Long) {
      this.actions.value = this.actions.value + (recordingId to actions)
    }
    override suspend fun updateSessionMetadata(recordingId: String, name: String, description: String, updatedAtMillis: Long) {}
    override suspend fun deleteSession(recordingId: String) {
      sessions.value = sessions.value - recordingId
      actions.value = actions.value - recordingId
    }
    override suspend fun deleteSessionsForProfile(profileId: String) {}
  }
}
