package com.uab.browser

import android.content.Context
import android.webkit.WebView
import com.uab.automation.AutomationLifecycleListener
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
import com.uab.storage.entities.BrowserHistoryEntity
import com.uab.storage.entities.BrowserProfileEntity
import com.uab.storage.entities.BrowserTabEntity
import com.uab.storage.repository.AppSettings
import com.uab.storage.repository.BrowserPersistenceRepository
import com.uab.storage.repository.ProfilePersistenceRepository
import com.uab.storage.repository.SettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BrowserAutomationIntegrationTest {

  private val testDispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Unconfined
    override val io: CoroutineDispatcher = Dispatchers.Unconfined
    override val default: CoroutineDispatcher = Dispatchers.Unconfined
  }

  private class InMemoryProfilePersistence : ProfilePersistenceRepository {
    val profilesFlow = MutableStateFlow<List<BrowserProfileEntity>>(emptyList())
    val tabsFlow = MutableStateFlow<List<BrowserTabEntity>>(emptyList())

    override fun observeProfiles(): Flow<List<BrowserProfileEntity>> = profilesFlow

    override fun observeTabCountsByProfile(): Flow<Map<String, Int>> =
      tabsFlow.map { list -> list.groupingBy { it.profileId }.eachCount() }

    override suspend fun ensureDefaultProfile(compatibilityStatus: String): BrowserProfileEntity {
      getDefaultProfile()?.let { return it }
      val now = System.currentTimeMillis()
      val def = BrowserProfileEntity(
        id = "default_profile",
        profileName = "Default",
        profileKey = "Default",
        description = "Default profile",
        isDefault = true,
        isActive = true,
        createdAt = now,
        updatedAt = now,
        lastUsedAt = now,
        sessionStatus = "ACTIVE",
        compatibilityStatus = compatibilityStatus,
      )
      saveProfile(def)
      return def
    }

    override suspend fun getAllProfiles(): List<BrowserProfileEntity> = profilesFlow.value
    override suspend fun getProfileById(profileId: String): BrowserProfileEntity? =
      profilesFlow.value.firstOrNull { it.id == profileId }

    override suspend fun getProfileByName(profileName: String): BrowserProfileEntity? =
      profilesFlow.value.firstOrNull { it.profileName.equals(profileName, ignoreCase = true) }

    override suspend fun getProfileByKey(profileKey: String): BrowserProfileEntity? =
      profilesFlow.value.firstOrNull { it.profileKey == profileKey }

    override suspend fun getDefaultProfile(): BrowserProfileEntity? =
      profilesFlow.value.firstOrNull { it.isDefault }

    override suspend fun getActiveProfile(): BrowserProfileEntity? =
      profilesFlow.value.firstOrNull { it.isActive }

    override suspend fun saveProfile(profile: BrowserProfileEntity) {
      val list = profilesFlow.value.filterNot { it.id == profile.id } + profile
      profilesFlow.value = list
    }

    override suspend fun activateProfile(
      profileId: String,
      lastUsedAt: Long,
      activeStatus: String,
      idleStatus: String,
    ) {
      profilesFlow.value = profilesFlow.value.map { p ->
        if (p.id == profileId) {
          p.copy(isActive = true, lastUsedAt = lastUsedAt, sessionStatus = activeStatus)
        } else {
          p.copy(isActive = false, sessionStatus = idleStatus)
        }
      }
    }

    override suspend fun updateAllCompatibilityStatuses(compatibilityStatus: String) {
      profilesFlow.value = profilesFlow.value.map { it.copy(compatibilityStatus = compatibilityStatus) }
    }

    override suspend fun deleteProfileAndAssociatedData(profileId: String): Boolean {
      val target = profilesFlow.value.firstOrNull { it.id == profileId } ?: return false
      if (target.isDefault) return false
      profilesFlow.value = profilesFlow.value.filterNot { it.id == profileId }
      tabsFlow.value = tabsFlow.value.filterNot { it.profileId == profileId }
      return true
    }
  }

  private class InMemoryBrowserPersistence(
    private val profileStore: InMemoryProfilePersistence,
  ) : BrowserPersistenceRepository {
    private val bookmarksFlow = MutableStateFlow<List<BookmarkEntity>>(emptyList())
    private val historyFlow = MutableStateFlow<List<BrowserHistoryEntity>>(emptyList())

    override suspend fun ensureDefaultProfile(): BrowserProfileEntity {
      profileStore.getActiveProfile()?.let { return it }
      val now = System.currentTimeMillis()
      val def = BrowserProfileEntity(
        id = "default_profile",
        profileName = "Default",
        profileKey = "Default",
        description = "Default profile",
        isDefault = true,
        isActive = true,
        createdAt = now,
        updatedAt = now,
        lastUsedAt = now,
        sessionStatus = "ACTIVE",
        compatibilityStatus = "SUPPORTED",
      )
      profileStore.saveProfile(def)
      return def
    }

    override fun observeTabs(profileId: String): Flow<List<BrowserTabEntity>> =
      profileStore.tabsFlow.map { list -> list.filter { it.profileId == profileId }.sortedBy { it.orderIndex } }

    override suspend fun getTabs(profileId: String): List<BrowserTabEntity> =
      profileStore.tabsFlow.value.filter { it.profileId == profileId }.sortedBy { it.orderIndex }

    override suspend fun saveTab(tab: BrowserTabEntity) {
      profileStore.tabsFlow.value = profileStore.tabsFlow.value.filterNot { it.id == tab.id } + tab
    }

    override suspend fun saveTabs(tabs: List<BrowserTabEntity>) {
      val incomingIds = tabs.map { it.id }.toSet()
      profileStore.tabsFlow.value = profileStore.tabsFlow.value.filterNot { it.id in incomingIds } + tabs
    }

    override suspend fun deleteTab(tabId: String) {
      profileStore.tabsFlow.value = profileStore.tabsFlow.value.filterNot { it.id == tabId }
    }

    override suspend fun setActiveTab(profileId: String, activeTabId: String) {
      profileStore.tabsFlow.value = profileStore.tabsFlow.value.map { tab ->
        if (tab.profileId == profileId) tab.copy(isActive = tab.id == activeTabId) else tab
      }
    }

    override fun observeBookmarks(profileId: String): Flow<List<BookmarkEntity>> =
      bookmarksFlow.map { list -> list.filter { it.profileId == profileId } }

    override suspend fun saveBookmark(bookmark: BookmarkEntity) {
      bookmarksFlow.value = bookmarksFlow.value.filterNot { it.id == bookmark.id } + bookmark
    }

    override suspend fun deleteBookmark(bookmarkId: String) {
      bookmarksFlow.value = bookmarksFlow.value.filterNot { it.id == bookmarkId }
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

  private class FakeProfileStoreAdapter : ProfileStoreAdapter {
    private val known = mutableSetOf("Default")
    override fun isMultiProfileSupported(): Boolean = true
    override fun getOrCreateProfile(profileKey: String): Boolean = known.add(profileKey) || true
    override fun hasProfile(profileKey: String): Boolean = profileKey in known
    override fun getAllProfileNames(): List<String> = known.toList()
    override fun deleteProfile(profileKey: String): Boolean = known.remove(profileKey)
    override fun assignProfileToWebView(webView: WebView, profileKey: String): Boolean = true
    override fun getAssignedProfileName(webView: WebView): String = "Default"
  }

  private class FakeCompatibilityChecker : ProfileCompatibilityChecker {
    override fun checkCompatibility(): ProfileCompatibilityStatus =
      ProfileCompatibilityStatus(multiProfileSupported = true, fallbackStrategyDescription = "Supported")

    override fun inspectWebKitCapabilities(context: Context): WebKitCapabilityReport =
      WebKitCapabilityReport(
        webViewPackageName = "test.webview",
        webViewVersionName = "130.0",
        multiProfileSupported = true,
        renderProcessClientSupported = true,
        forceDarkSupported = true,
      )
  }

  private class FakeSettingsRepo : SettingsRepository {
    private val _settings = MutableStateFlow(AppSettings())
    override val settings: Flow<AppSettings> = _settings
    override suspend fun setSearchEngine(engine: SearchEngine) = Unit
    override suspend fun setDefaultUserAgentMode(mode: UserAgentMode) = Unit
    override suspend fun setJavaScriptEnabled(enabled: Boolean) = Unit
    override suspend fun setHttpsOnly(enabled: Boolean) = Unit
    override suspend fun setThemeMode(mode: ThemeMode) = Unit
    override suspend fun setDynamicColorEnabled(enabled: Boolean) = Unit
  }

  @Test
  fun `browser engine strictly blocks profile switch while automation guard is active and notifies tab destruction`() = runBlocking {
    val profilePersistence = InMemoryProfilePersistence()
    val browserPersistence = InMemoryBrowserPersistence(profilePersistence)
    val switchGuard = DefaultProfileSwitchGuard()
    val profileManager = DefaultProfileManager(
      persistence = profilePersistence,
      profileStoreAdapter = FakeProfileStoreAdapter(),
      compatibilityChecker = FakeCompatibilityChecker(),
      switchGuard = switchGuard,
      dispatchers = testDispatchers,
    )

    val destroyedTabs = mutableListOf<Pair<String, String>>()
    val lifecycleListener = object : AutomationLifecycleListener {
      override fun onActiveTargetChanged(profileId: String, tabId: String?, url: String?) = Unit
      override fun onPageStarted(profileId: String, tabId: String, url: String) = Unit
      override fun onPageFinished(profileId: String, tabId: String, url: String) = Unit
      override fun onTabDestroyed(profileId: String, tabId: String) {
        destroyedTabs.add(profileId to tabId)
      }
      override fun onProfileSwitched(oldProfileId: String, newProfileId: String, newTabId: String?) = Unit
    }

    val engine = DefaultBrowserEngine(
      persistence = browserPersistence,
      settingsRepository = FakeSettingsRepo(),
      profileManager = profileManager,
      switchGuard = switchGuard,
      dispatchers = testDispatchers,
      automationLifecycleListener = lifecycleListener,
    )
    engine.initialize()

    val defaultProfileId = engine.activeProfileId.value
    val secondProfile = (profileManager.createProfile("Work Profile") as AppResult.Success).value

    switchGuard.registerActiveAutomationAction(
      reason = "Executing automation draft on active tab.",
      onPauseRequested = null,
    )

    val blockedSwitch = engine.switchToProfile(secondProfile.id)
    assertTrue(blockedSwitch is AppResult.Failure)
    assertEquals(defaultProfileId, engine.activeProfileId.value)

    val tabToClose = engine.openNewTab("https://example.com", activate = true)
    engine.closeTab(tabToClose.id)
    assertTrue(destroyedTabs.contains(defaultProfileId to tabToClose.id))

    switchGuard.clearActiveAutomationAction()
    val allowedSwitch = engine.switchToProfile(secondProfile.id)
    assertTrue(allowedSwitch is AppResult.Success)
    assertEquals(secondProfile.id, engine.activeProfileId.value)
  }

  @Test
  fun `AndroidWebViewAutomationPort dispatches SOURCE_TOUCHSCREEN MotionEvents truthfully and rejects destroyed or unmeasured WebView`() {
    val context = org.robolectric.RuntimeEnvironment.getApplication()
    val recordedEvents = mutableListOf<Pair<Int, Int>>()
    var acceptTouch = true
    val webView = object : WebView(context) {
      override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean {
        if (ev != null) {
          recordedEvents.add(ev.action to ev.source)
        }
        return acceptTouch
      }
    }
    var destroyedFlag = false
    val delegate = object : com.uab.inspector.InspectionWebViewPort {
      override val profileId: String = "p1"
      override val tabId: String = "tab1"
      override val currentUrl: String = "https://example.com"
      override val navigationGeneration: Long = 1L
      override val isDestroyed: Boolean get() = destroyedFlag
      override val isJavaScriptEnabled: Boolean = true
      override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) = onResult("null")
    }

    val port = AndroidWebViewAutomationPort(
      webView = webView,
      delegate = delegate,
      webViewInstanceId = "wv_test_1",
      loadingProvider = { false },
    )

    // 0. Unmeasured (0x0) WebView must reject tap cleanly without dispatching
    var zeroRes: com.uab.automation.NativeTapDispatchResult? = null
    port.dispatchNativeTapDetailed(0.5f, 0.5f) { zeroRes = it }
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    assertEquals(false, zeroRes?.dispatched)
    assertTrue(recordedEvents.isEmpty())

    // Assign explicit bounds (Robolectric ShadowWebView ignores measure/layout width without right/bottom)
    webView.left = 0
    webView.top = 0
    webView.right = 1080
    webView.bottom = 1920

    // 1. Accepted tap records ACTION_DOWN + ACTION_UP with SOURCE_TOUCHSCREEN and reports UNVERIFIED user activation
    var result1: com.uab.automation.NativeTapDispatchResult? = null
    port.dispatchNativeTapDetailed(0.5f, 0.5f) { result1 = it }
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

    assertTrue("Expected dispatched=true but got $result1 (w=${webView.width}, h=${webView.height})", result1?.dispatched == true)
    assertTrue(result1?.downAccepted == true)
    assertTrue(result1?.upAccepted == true)
    assertEquals(com.uab.automation.InteractionMechanism.NATIVE_WEBVIEW_MOTION_EVENT, result1?.mechanism)
    assertEquals(com.uab.automation.UserActivationVerificationStatus.UNVERIFIED, result1?.userActivationStatus)
    assertEquals(2, recordedEvents.size)
    assertEquals(android.view.MotionEvent.ACTION_DOWN to android.view.InputDevice.SOURCE_TOUCHSCREEN, recordedEvents[0])
    assertEquals(android.view.MotionEvent.ACTION_UP to android.view.InputDevice.SOURCE_TOUCHSCREEN, recordedEvents[1])

    // 2. Rejected dispatchTouchEvent must truthfully report dispatched = false
    acceptTouch = false
    var result2: com.uab.automation.NativeTapDispatchResult? = null
    port.dispatchNativeTapDetailed(0.5f, 0.5f) { result2 = it }
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    assertEquals(false, result2?.dispatched)
    assertEquals(false, result2?.downAccepted)
    assertEquals(false, result2?.upAccepted)

    // 3. Destroyed WebView must reject tap without dispatching
    acceptTouch = true
    destroyedFlag = true
    recordedEvents.clear()
    var result3: com.uab.automation.NativeTapDispatchResult? = null
    port.dispatchNativeTapDetailed(0.5f, 0.5f) { result3 = it }
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    assertEquals(false, result3?.dispatched)
    assertTrue(recordedEvents.isEmpty())
  }
}
