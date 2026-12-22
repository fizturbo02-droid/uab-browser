package com.uab.browser

import com.uab.automation.AutomationLifecycleListener
import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.core.UabError
import com.uab.core.UrlNormalizer
import com.uab.core.UserAgentMode
import com.uab.diagnostics.DiagnosticSeverity
import com.uab.diagnostics.InMemoryDiagnosticsLogger
import com.uab.inspector.DomInspectionCoordinator
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileKeySanitizer
import com.uab.profiles.ProfileManager
import com.uab.profiles.ProfileSwitchGuard
import com.uab.recorder.BrowserNavigationActionType
import com.uab.recorder.RecordingSessionManager
import com.uab.recorder.TabSwitchTargetMode
import com.uab.storage.entities.BookmarkEntity
import com.uab.storage.entities.BrowserHistoryEntity
import com.uab.storage.entities.BrowserSessionStateEntity
import com.uab.storage.entities.BrowserTabEntity
import com.uab.storage.repository.BrowserPersistenceRepository
import com.uab.storage.repository.RoomBrowserPersistenceRepository
import com.uab.storage.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

interface BrowserEngine {
  val tabs: StateFlow<List<BrowserTabState>>
  val activeTabId: StateFlow<String?>
  val activeTab: StateFlow<BrowserTabState?>
  val activeProfileId: StateFlow<String>
  val commands: SharedFlow<BrowserCommand>
  val tabsByProfile: Flow<Map<String, List<BrowserTabEntity>>> get() = emptyFlow()
  val bookmarks: Flow<List<BookmarkEntity>>
  val history: Flow<List<BrowserHistoryEntity>>
  val tabGroups: Flow<List<TabGroup>>
  val recentlyClosedTabs: Flow<List<RecentlyClosedTab>>
  val sessionRestorePrompt: StateFlow<SessionRestorePrompt?>
  val statusBannerMessage: StateFlow<String?>

  suspend fun initialize()
  suspend fun switchToProfile(profileId: String): AppResult<BrowserProfile>
  suspend fun openNewTab(initialUrl: String = UrlNormalizer.INTERNAL_HOME_URL, activate: Boolean = true): BrowserTabState
  suspend fun closeTab(tabId: String)
  suspend fun selectTab(tabId: String)
  suspend fun navigateTo(rawInput: String)
  suspend fun goBack()
  suspend fun goForward()
  suspend fun reload()
  suspend fun stopLoading()
  suspend fun goHome()
  suspend fun toggleUserAgentMode()
  suspend fun setUserAgentMode(mode: UserAgentMode) {}
  suspend fun applyDefaultUserAgentForProfile(profileId: String, mode: UserAgentMode) {}
  suspend fun openBookmark(
    bookmarkId: String? = null,
    title: String = "",
    bookmarkNumber: Int = 1,
    rawUrl: String,
    inNewTab: Boolean = false,
  ) {}
  suspend fun toggleBookmarkForActiveTab(): Boolean
  suspend fun addBookmark(title: String, rawUrl: String): BookmarkEntity? = null
  suspend fun updateBookmark(bookmarkId: String, title: String, rawUrl: String): Boolean = false
  suspend fun deleteBookmark(bookmarkId: String) {}
  fun observeHistoryForProfile(profileId: String): Flow<List<BrowserHistoryEntity>> = history
  suspend fun deleteHistoryEntry(entryId: Long, profileId: String? = null) {}
  suspend fun clearHistory(profileId: String? = null) {}

  suspend fun duplicateTab(tabId: String): BrowserTabState? = null
  suspend fun pinTab(tabId: String, pinned: Boolean) {}
  suspend fun reorderTab(tabId: String, targetIndex: Int) {}
  suspend fun createTabGroup(
    name: String,
    colorArgb: Long = TabGroupPalette.DEFAULT_COLOR_ARGB,
    initialTabIds: List<String> = emptyList(),
  ): TabGroup? = null
  suspend fun updateTabGroup(groupId: String, name: String, colorArgb: Long) {}
  suspend fun deleteTabGroup(groupId: String, closeGroupedTabs: Boolean = false) {}
  suspend fun toggleTabGroupCollapsed(groupId: String) {}
  suspend fun assignTabToGroup(tabId: String, groupId: String?) {}
  suspend fun restoreRecentlyClosedTab(closedId: String): BrowserTabState? = null
  suspend fun clearRecentlyClosedTabs() {}
  suspend fun suspendTab(tabId: String): Boolean = false
  suspend fun enforceMemoryBudget(level: MemoryPressureLevel = MemoryPressureLevel.MODERATE) {}
  suspend fun resolveSessionRestorePrompt(restorePreviousSession: Boolean) {}
  suspend fun persistCleanPauseCheckpoint() {}
  fun evaluateTabProtection(tabId: String): TabProtectionStatus = TabProtectionStatus()
  fun dismissStatusBanner() {}

  fun onPageStarted(tabId: String, url: String)
  fun onProgressChanged(tabId: String, progress: Int)
  fun onPageFinished(tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean)
  fun onNavigationStateUpdated(tabId: String, canGoBack: Boolean, canGoForward: Boolean)
  fun onTitleChanged(tabId: String, title: String)
  fun onReceivedError(tabId: String, errorCode: Int, description: String, failingUrl: String)
  fun onProfileAssigned(tabId: String, profileId: String, verifiedProfileKey: String?)
}

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultBrowserEngine(
  private val persistence: BrowserPersistenceRepository,
  private val settingsRepository: SettingsRepository,
  private val profileManager: ProfileManager,
  private val switchGuard: ProfileSwitchGuard,
  private val dispatchers: DispatcherProvider,
  private val inspectorCoordinator: DomInspectionCoordinator? = null,
  private val recordingSessionManager: RecordingSessionManager? = null,
  private val automationLifecycleListener: AutomationLifecycleListener? = null,
  private val fileUploadCoordinator: BrowserFileUploadCoordinator? = null,
  private val downloadCoordinator: BrowserDownloadCoordinator? = null,
  private val permissionCoordinator: BrowserPermissionCoordinator? = null,
  private val dialogCoordinator: BrowserDialogCoordinator? = null,
  private val visualSelectionActiveProvider: () -> Boolean = { false },
  private val diagnosticsLogger: InMemoryDiagnosticsLogger? = null,
  private val clock: () -> Long = { System.currentTimeMillis() },
) : BrowserEngine {
  private val scope = CoroutineScope(SupervisorJob() + dispatchers.main)
  private val switchMutex = Mutex()
  private val historyMutex = Mutex()

  private val protectionEvaluator = TabProtectionEvaluator(
    switchGuard = switchGuard,
    recordingSessionManager = recordingSessionManager,
    fileUploadCoordinator = fileUploadCoordinator,
    downloadCoordinator = downloadCoordinator,
    permissionCoordinator = permissionCoordinator,
    dialogCoordinator = dialogCoordinator,
    visualSelectionActiveProvider = visualSelectionActiveProvider,
  )

  private val _tabs = MutableStateFlow<List<BrowserTabState>>(emptyList())
  override val tabs: StateFlow<List<BrowserTabState>> = _tabs.asStateFlow()

  private val _activeTabId = MutableStateFlow<String?>(null)
  override val activeTabId: StateFlow<String?> = _activeTabId.asStateFlow()

  private val _activeTab = MutableStateFlow<BrowserTabState?>(null)
  override val activeTab: StateFlow<BrowserTabState?> = _activeTab.asStateFlow()

  private val _activeProfileId = MutableStateFlow(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID)
  override val activeProfileId: StateFlow<String> = _activeProfileId.asStateFlow()

  private var currentProfileKey: String = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY

  private val _commands = MutableSharedFlow<BrowserCommand>(extraBufferCapacity = 32)
  override val commands: SharedFlow<BrowserCommand> = _commands.asSharedFlow()

  private val _sessionRestorePrompt = MutableStateFlow<SessionRestorePrompt?>(null)
  override val sessionRestorePrompt: StateFlow<SessionRestorePrompt?> = _sessionRestorePrompt.asStateFlow()

  private val _statusBannerMessage = MutableStateFlow<String?>(null)
  override val statusBannerMessage: StateFlow<String?> = _statusBannerMessage.asStateFlow()

  private var pendingRestoreTabs: List<BrowserTabEntity> = emptyList()
  private var initialized = false

  override val tabsByProfile: Flow<Map<String, List<BrowserTabEntity>>> =
    persistence.observeAllTabs().map { allTabs ->
      allTabs.groupBy { it.profileId }
    }

  override val bookmarks: Flow<List<BookmarkEntity>> =
    persistence.observeAllBookmarks()

  override val history: Flow<List<BrowserHistoryEntity>> =
    _activeProfileId.flatMapLatest { profileId ->
      persistence.observeHistory(profileId)
    }

  override fun observeHistoryForProfile(profileId: String): Flow<List<BrowserHistoryEntity>> =
    persistence.observeHistory(profileId)

  override suspend fun deleteHistoryEntry(entryId: Long, profileId: String?) {
    val targetProfileId = profileId?.takeIf { it.isNotBlank() } ?: _activeProfileId.value
    withContext(dispatchers.io) {
      historyMutex.withLock {
        persistence.deleteHistoryEntry(targetProfileId, entryId)
      }
    }
  }

  override suspend fun clearHistory(profileId: String?) {
    val targetProfileId = profileId?.takeIf { it.isNotBlank() } ?: _activeProfileId.value
    withContext(dispatchers.io) {
      historyMutex.withLock {
        persistence.clearHistory(targetProfileId)
      }
    }
  }

  override val tabGroups: Flow<List<TabGroup>> =
    _activeProfileId.flatMapLatest { profileId ->
      persistence.observeTabGroups(profileId).map { entities ->
        entities.map(TabGroup::fromEntity)
      }
    }

  override val recentlyClosedTabs: Flow<List<RecentlyClosedTab>> =
    _activeProfileId.flatMapLatest { profileId ->
      persistence.observeRecentlyClosedTabs(profileId, TabSessionSanitizer.MAX_RECENTLY_CLOSED_TABS)
        .map { entities -> entities.map(RecentlyClosedTab::fromEntity) }
    }

  override suspend fun initialize() {
    switchMutex.withLock {
      if (initialized) return
      initialized = true
      profileManager.initialize()
      val activeProfile = profileManager.getActiveProfile()
      val profileId = activeProfile?.id ?: persistence.ensureDefaultProfile().id
      val profileKey = activeProfile?.profileKey ?: ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY
      val profileName = activeProfile?.profileName ?: "Default"
      _activeProfileId.value = profileId
      currentProfileKey = profileKey
      restoreTabsForProfile(
        profileId = profileId,
        profileKey = profileKey,
        profileName = profileName,
        isInitialLaunch = true,
      )
    }
  }

  /**
   * Controlled 10-step profile switching lifecycle:
   * 1. Verify target profile & switch guard BEFORE tearing down outgoing WebViews.
   * 2. Pause current profile WebViews.
   * 3. Persist current profile tab URLs and session metadata.
   * 4. Detach and destroy old profile WebViews safely.
   * 5. Activate & verify target profile in ProfileManager / ProfileStore.
   * 6. Restore target profile's tabs (and active tab).
   * 7. Publish updated profile & tab state so Compose mounts isolated WebViews.
   */
  override suspend fun switchToProfile(profileId: String): AppResult<BrowserProfile> =
    switchMutex.withLock {
      val oldProfileId = _activeProfileId.value
      if (oldProfileId == profileId) {
        val current = profileManager.getActiveProfile()
          ?: return@withLock AppResult.Failure(UabError.Validation("Active profile not found."))
        return@withLock AppResult.Success(current)
      }

      val targetProfile = profileManager.getProfile(profileId)
        ?: return@withLock AppResult.Failure(UabError.Validation("Target profile does not exist."))
      val compat = profileManager.checkCompatibility()
      if (!compat.multiProfileSupported && !targetProfile.isDefault) {
        return@withLock AppResult.Failure(
          UabError.UnsupportedCapability(
            message = "Cannot activate isolated profile without WebView MULTI_PROFILE support.",
            capability = "MULTI_PROFILE",
          )
        )
      }
      if (switchGuard.isAutomationRunning()) {
        val paused = switchGuard.requestSafeSwitchPause()
        if (!paused) {
          return@withLock AppResult.Failure(
            UabError.Execution(switchGuard.activeOperationReason() ?: "Active automation prevents profile switch.")
          )
        }
      }

      _commands.emit(BrowserCommand.PauseProfileWebViews(oldProfileId))
      switchGuard.clearActiveBrowserAction()
      switchGuard.setPageFormDirty(false)
      fileUploadCoordinator?.onProfileChangedOrClosed(oldProfileId)
      permissionCoordinator?.onProfileChangedOrClosed(oldProfileId)
      dialogCoordinator?.onProfileChangedOrClosed(oldProfileId)
      downloadCoordinator?.cancelPendingDownloadsForProfile(oldProfileId)

      // Persist clean session state if no restore prompt was unresolved on old profile
      if (_sessionRestorePrompt.value?.profileId != oldProfileId) {
        persistTabsSnapshot()
        persistSessionCheckpoint(hasPendingRestorePrompt = false, lastCleanShutdown = true)
      }

      _commands.emit(BrowserCommand.DestroyProfileWebViews(oldProfileId))

      val activationResult = profileManager.activateProfile(profileId)
      if (activationResult is AppResult.Failure) {
        return@withLock activationResult
      }
      val newProfile = (activationResult as AppResult.Success).value
      profileManager.restoreProfileSession(newProfile.id)

      _sessionRestorePrompt.value = null
      pendingRestoreTabs = emptyList()
      _activeProfileId.value = newProfile.id
      currentProfileKey = newProfile.profileKey
      restoreTabsForProfile(
        profileId = newProfile.id,
        profileKey = newProfile.profileKey,
        profileName = newProfile.profileName,
        isInitialLaunch = false,
      )
      inspectorCoordinator?.onProfileSwitched(oldProfileId, newProfile.id, _activeTabId.value)
      recordingSessionManager?.onProfileSwitched(
        oldProfileId = oldProfileId,
        newProfileId = newProfile.id,
        newTabId = _activeTabId.value,
        newProfileNumber = newProfile.profileNumber,
        newProfileName = newProfile.profileName,
        newTabUrl = _activeTab.value?.url,
        recordSwitchStep = true,
      )
      automationLifecycleListener?.onProfileSwitched(oldProfileId, newProfile.id, _activeTabId.value)
      diagnosticsLogger?.recordBrowserEvent(
        severity = DiagnosticSeverity.INFO,
        action = "PROFILE_SWITCHED",
        status = "ACTIVE",
        details = "Switched profile to '${newProfile.profileName}'.",
        profileId = newProfile.id,
      )

      AppResult.Success(newProfile)
    }

  override suspend fun openNewTab(initialUrl: String, activate: Boolean): BrowserTabState =
    openNewTabInternal(initialUrl = initialUrl, activate = activate, recordStep = true)

  private suspend fun openNewTabInternal(
    initialUrl: String,
    activate: Boolean,
    recordStep: Boolean,
  ): BrowserTabState {
    val settings = settingsRepository.getSettingsForProfile(_activeProfileId.value)
    val normalized =
      if (initialUrl == UrlNormalizer.INTERNAL_HOME_URL) {
        UrlNormalizer.INTERNAL_HOME_URL
      } else {
        UrlNormalizer.normalizeInput(initialUrl, settings.searchEngine, settings.httpsOnly)
      }

    val current = _tabs.value
    if (current.size >= settings.maxTabsPerProfile) {
      val evicted = tryEvictOldestDispensableTabForLimit(current, settings.maxTabsPerProfile)
      if (!evicted) {
        _statusBannerMessage.value =
          "Tab limit (${settings.maxTabsPerProfile}) reached for this profile and all tabs are pinned or active."
        return activeTab.value ?: current.first()
      }
    }

    val now = clock()
    val tab = createTabState(
      profileId = _activeProfileId.value,
      profileKey = currentProfileKey,
      url = normalized,
      title = if (normalized == UrlNormalizer.INTERNAL_HOME_URL) "Start Page" else UrlNormalizer.extractHost(normalized),
      userAgentMode = settings.defaultUserAgentMode,
      now = now,
    )
    _tabs.update { list -> TabSessionSanitizer.orderTabsRespectingPins(list + tab) }
    if (activate) {
      _activeTabId.value = tab.id
    }
    syncActiveTab()
    persistTabsSnapshot()
    if (recordStep && activate) {
      val tabNumber = _tabs.value.indexOfFirst { it.id == tab.id }.let { if (it >= 0) it + 1 else _tabs.value.size }
      recordingSessionManager?.recordTabSwitch(
        profileId = _activeProfileId.value,
        newTabId = tab.id,
        targetTabNumber = tabNumber,
        mode = TabSwitchTargetMode.NEW_TAB,
        pageUrl = normalized,
        recordStep = true,
      )
    }
    if (settings.autoSuspendBackgroundTabs) {
      enforceLiveWebViewCapInternal(settings.maxLiveWebViewsPerProfile)
    }
    if (normalized != UrlNormalizer.INTERNAL_HOME_URL && (activate || !tab.isSuspended)) {
      _commands.emit(BrowserCommand.LoadUrl(tab.id, normalized))
    }
    return tab
  }

  override suspend fun duplicateTab(tabId: String): BrowserTabState? {
    val source = _tabs.value.firstOrNull { it.id == tabId } ?: return null
    val settings = settingsRepository.getSettingsForProfile(source.profileId)
    if (_tabs.value.size >= settings.maxTabsPerProfile) {
      val evicted = tryEvictOldestDispensableTabForLimit(_tabs.value, settings.maxTabsPerProfile)
      if (!evicted) {
        _statusBannerMessage.value =
          "Cannot duplicate tab: tab limit (${settings.maxTabsPerProfile}) reached."
        return null
      }
    }

    val now = clock()
    val duplicatedUrl = TabSessionSanitizer.validateRestorableUrl(source.url)
    val copy = BrowserTabState(
      id = UUID.randomUUID().toString(),
      profileId = source.profileId,
      profileKey = source.profileKey,
      title = source.title.ifBlank { UrlNormalizer.extractHost(duplicatedUrl) },
      url = duplicatedUrl,
      canGoBack = false,
      canGoForward = false,
      userAgentMode = source.userAgentMode,
      updatedAtMillis = now,
      groupId = source.groupId,
      isPinned = source.isPinned,
      isSuspended = false,
      lastActivatedAtMillis = now,
    )

    _tabs.update { current ->
      val idx = current.indexOfFirst { it.id == tabId }
      val inserted = if (idx >= 0) {
        current.toMutableList().apply { add(idx + 1, copy) }
      } else {
        current + copy
      }
      TabSessionSanitizer.orderTabsRespectingPins(inserted)
    }
    _activeTabId.value = copy.id
    syncActiveTab()
    persistTabsSnapshot()
    val copyTabNumber = _tabs.value.indexOfFirst { it.id == copy.id }.let { if (it >= 0) it + 1 else _tabs.value.size }
    recordingSessionManager?.recordTabSwitch(
      profileId = source.profileId,
      newTabId = copy.id,
      targetTabNumber = copyTabNumber,
      mode = TabSwitchTargetMode.NEW_TAB,
      pageUrl = copy.url,
      recordStep = true,
    )
    if (settings.autoSuspendBackgroundTabs) {
      enforceLiveWebViewCapInternal(settings.maxLiveWebViewsPerProfile)
    }
    if (!copy.isHomePage) {
      _commands.emit(BrowserCommand.LoadUrl(copy.id, copy.url))
    }
    return copy
  }

  override suspend fun closeTab(tabId: String) {
    val current = _tabs.value
    val indexToRemove = current.indexOfFirst { it.id == tabId }
    if (indexToRemove == -1) return
    val closingTab = current[indexToRemove]
    val wasActive = _activeTabId.value == tabId

    // Record into profile-scoped recently closed tabs (non-home tabs only, sanitized URL, no tokens)
    if (!closingTab.isHomePage || closingTab.isPinned || closingTab.groupId != null) {
      val groups = persistence.getTabGroups(closingTab.profileId)
      val group = groups.firstOrNull { it.id == closingTab.groupId }?.let(TabGroup::fromEntity)
      persistence.saveRecentlyClosedTab(
        TabSessionSanitizer.toRecentlyClosedEntity(
          tab = closingTab,
          group = group,
          closedAtMillis = clock(),
        ),
        maxEntries = TabSessionSanitizer.MAX_RECENTLY_CLOSED_TABS,
      )
    }

    fileUploadCoordinator?.onTabDestroyed(closingTab.profileId, tabId)
    permissionCoordinator?.onTabDestroyed(closingTab.profileId, tabId)
    dialogCoordinator?.onTabDestroyed(closingTab.profileId, tabId)
    downloadCoordinator?.cancelPendingDownloadsForTab(closingTab.profileId, tabId)
    _commands.emit(BrowserCommand.DestroyTab(tabId))
    inspectorCoordinator?.onTabDestroyed(closingTab.profileId, tabId)
    automationLifecycleListener?.onTabDestroyed(closingTab.profileId, tabId)
    persistence.deleteTab(tabId)

    val remaining = current.filterNot { it.id == tabId }
    var switchedToTab: BrowserTabState? = null
    if (remaining.isEmpty()) {
      val settings = settingsRepository.getSettingsForProfile(_activeProfileId.value)
      val replacement = createTabState(
        profileId = _activeProfileId.value,
        profileKey = currentProfileKey,
        url = UrlNormalizer.INTERNAL_HOME_URL,
        title = "Start Page",
        userAgentMode = settings.defaultUserAgentMode,
        now = clock(),
      )
      _tabs.value = listOf(replacement)
      _activeTabId.value = replacement.id
    } else {
      _tabs.value = remaining
      if (wasActive) {
        val nextIndex = (indexToRemove - 1).coerceAtLeast(0)
        val nextActive = remaining[nextIndex]
        _activeTabId.value = nextActive.id
        markTabUnsuspendedInternal(nextActive.id)
        switchedToTab = _tabs.value.firstOrNull { it.id == nextActive.id } ?: nextActive
      }
    }
    syncActiveTab()
    recordingSessionManager?.onTabDestroyed(closingTab.profileId, tabId)
    if (wasActive && switchedToTab != null) {
      val nextNumber = _tabs.value.indexOfFirst { it.id == switchedToTab.id }.let { if (it >= 0) it + 1 else 1 }
      recordingSessionManager?.recordTabSwitch(
        profileId = _activeProfileId.value,
        newTabId = switchedToTab.id,
        targetTabNumber = nextNumber,
        mode = TabSwitchTargetMode.SPECIFIC_NUMBER,
        pageUrl = switchedToTab.url,
        recordStep = true,
      )
    }
    persistTabsSnapshot()
  }

  override suspend fun selectTab(tabId: String) {
    val target = _tabs.value.firstOrNull { it.id == tabId } ?: return
    val wasActive = _activeTabId.value == tabId
    val settings = settingsRepository.getSettingsForProfile(_activeProfileId.value)
    val now = clock()
    _tabs.update { current ->
      current.map { tab ->
        if (tab.id == tabId) {
          tab.copy(
            isSuspended = false,
            lastActivatedAtMillis = now,
          )
        } else {
          tab
        }
      }
    }
    _activeTabId.value = tabId
    syncActiveTab()
    if (!wasActive) {
      val tabNumber = _tabs.value.indexOfFirst { it.id == tabId }.let { if (it >= 0) it + 1 else 1 }
      recordingSessionManager?.recordTabSwitch(
        profileId = _activeProfileId.value,
        newTabId = tabId,
        targetTabNumber = tabNumber,
        mode = TabSwitchTargetMode.SPECIFIC_NUMBER,
        pageUrl = target.url,
        recordStep = true,
      )
    }
    persistence.setActiveTab(_activeProfileId.value, tabId)
    persistTabsSnapshot()
    if (settings.autoSuspendBackgroundTabs) {
      enforceLiveWebViewCapInternal(settings.maxLiveWebViewsPerProfile)
    }
    if (target.isSuspended && !target.isHomePage) {
      _statusBannerMessage.value = "Restored sleeping tab: ${target.title.ifBlank { UrlNormalizer.extractHost(target.url) }}"
    }
  }

  override suspend fun pinTab(tabId: String, pinned: Boolean) {
    _tabs.update { current ->
      val updated = current.map { tab ->
        if (tab.id == tabId) tab.copy(isPinned = pinned, updatedAtMillis = clock()) else tab
      }
      TabSessionSanitizer.orderTabsRespectingPins(updated)
    }
    syncActiveTab()
    persistTabsSnapshot()
  }

  override suspend fun reorderTab(tabId: String, targetIndex: Int) {
    _tabs.update { current ->
      val fromIndex = current.indexOfFirst { it.id == tabId }
      if (fromIndex < 0) return@update current
      val moving = current[fromIndex]
      val mutable = current.toMutableList()
      mutable.removeAt(fromIndex)
      val boundedTarget = targetIndex.coerceIn(0, mutable.size)
      mutable.add(boundedTarget, moving)
      TabSessionSanitizer.orderTabsRespectingPins(mutable)
    }
    syncActiveTab()
    persistTabsSnapshot()
  }

  override suspend fun createTabGroup(
    name: String,
    colorArgb: Long,
    initialTabIds: List<String>,
  ): TabGroup? {
    val cleanName = name.trim().take(48)
    if (cleanName.isBlank()) return null
    val profileId = _activeProfileId.value
    val existing = persistence.getTabGroups(profileId)
    val now = clock()
    val group = TabGroup(
      id = "grp_${UUID.randomUUID()}",
      profileId = profileId,
      name = cleanName,
      colorArgb = colorArgb,
      isCollapsed = false,
      orderIndex = existing.size,
      createdAtMillis = now,
      updatedAtMillis = now,
    )
    persistence.saveTabGroup(group.toEntity())
    if (initialTabIds.isNotEmpty()) {
      val idSet = initialTabIds.toSet()
      _tabs.update { current ->
        current.map { tab ->
          if (tab.profileId == profileId && tab.id in idSet) {
            tab.copy(groupId = group.id, updatedAtMillis = now)
          } else {
            tab
          }
        }
      }
      syncActiveTab()
      persistTabsSnapshot()
    }
    return group
  }

  override suspend fun updateTabGroup(groupId: String, name: String, colorArgb: Long) {
    val cleanName = name.trim().take(48)
    if (cleanName.isBlank()) return
    val profileId = _activeProfileId.value
    val existing = persistence.getTabGroups(profileId).firstOrNull { it.id == groupId } ?: return
    persistence.saveTabGroup(
      existing.copy(
        name = cleanName,
        colorArgb = colorArgb,
        updatedAtMillis = clock(),
      )
    )
  }

  override suspend fun deleteTabGroup(groupId: String, closeGroupedTabs: Boolean) {
    val profileId = _activeProfileId.value
    if (closeGroupedTabs) {
      val groupedIds = _tabs.value
        .filter { it.profileId == profileId && it.groupId == groupId }
        .map { it.id }
      groupedIds.forEach { tabId ->
        if (!protectionEvaluator.evaluate(
            tab = _tabs.value.firstOrNull { it.id == tabId } ?: return@forEach,
            activeTabId = _activeTabId.value,
          ).isProtected
        ) {
          closeTab(tabId)
        }
      }
    } else {
      _tabs.update { current ->
        current.map { tab ->
          if (tab.profileId == profileId && tab.groupId == groupId) {
            tab.copy(groupId = null, updatedAtMillis = clock())
          } else {
            tab
          }
        }
      }
      syncActiveTab()
      persistTabsSnapshot()
    }
    persistence.deleteTabGroup(profileId, groupId)
  }

  override suspend fun toggleTabGroupCollapsed(groupId: String) {
    val profileId = _activeProfileId.value
    val existing = persistence.getTabGroups(profileId).firstOrNull { it.id == groupId } ?: return
    persistence.saveTabGroup(
      existing.copy(
        isCollapsed = !existing.isCollapsed,
        updatedAtMillis = clock(),
      )
    )
  }

  override suspend fun assignTabToGroup(tabId: String, groupId: String?) {
    val profileId = _activeProfileId.value
    if (groupId != null) {
      val groupExists = persistence.getTabGroups(profileId).any { it.id == groupId }
      if (!groupExists) return
    }
    _tabs.update { current ->
      current.map { tab ->
        if (tab.id == tabId && tab.profileId == profileId) {
          tab.copy(groupId = groupId, updatedAtMillis = clock())
        } else {
          tab
        }
      }
    }
    syncActiveTab()
    persistTabsSnapshot()
  }

  override suspend fun restoreRecentlyClosedTab(closedId: String): BrowserTabState? {
    val profileId = _activeProfileId.value
    val entity = persistence.getRecentlyClosedTab(profileId, closedId) ?: return null
    val entry = RecentlyClosedTab.fromEntity(entity)
    if (entry.profileId != profileId) return null

    val settings = settingsRepository.getSettingsForProfile(profileId)
    if (_tabs.value.size >= settings.maxTabsPerProfile) {
      val evicted = tryEvictOldestDispensableTabForLimit(_tabs.value, settings.maxTabsPerProfile)
      if (!evicted) {
        _statusBannerMessage.value =
          "Cannot restore closed tab: tab limit (${settings.maxTabsPerProfile}) reached."
        return null
      }
    }

    // Re-link to existing group in same profile if still present; otherwise preserve group only if valid in same profile.
    val validGroupId = entry.groupId?.takeIf { gid ->
      persistence.getTabGroups(profileId).any { it.id == gid }
    }
    val safeUrl = TabSessionSanitizer.validateRestorableUrl(entry.sanitizedUrl)
    val now = clock()
    val restoredTab = BrowserTabState(
      id = UUID.randomUUID().toString(),
      profileId = profileId,
      profileKey = currentProfileKey,
      title = entry.title.ifBlank { UrlNormalizer.extractHost(safeUrl) },
      url = safeUrl,
      userAgentMode = entry.userAgentMode,
      updatedAtMillis = now,
      groupId = validGroupId,
      isPinned = entry.wasPinned,
      isSuspended = false,
      lastActivatedAtMillis = now,
    )

    persistence.deleteRecentlyClosedTab(profileId, closedId)
    _tabs.update { current -> TabSessionSanitizer.orderTabsRespectingPins(current + restoredTab) }
    _activeTabId.value = restoredTab.id
    syncActiveTab()
    persistTabsSnapshot()
    if (settings.autoSuspendBackgroundTabs) {
      enforceLiveWebViewCapInternal(settings.maxLiveWebViewsPerProfile)
    }
    if (!restoredTab.isHomePage) {
      _commands.emit(BrowserCommand.LoadUrl(restoredTab.id, restoredTab.url))
    }
    return restoredTab
  }

  override suspend fun clearRecentlyClosedTabs() {
    persistence.clearRecentlyClosedTabs(_activeProfileId.value)
  }

  override suspend fun suspendTab(tabId: String): Boolean {
    val tab = _tabs.value.firstOrNull { it.id == tabId } ?: return false
    if (tab.id == _activeTabId.value) return false
    val protection = protectionEvaluator.evaluate(tab, _activeTabId.value)
    if (protection.isProtected) {
      _statusBannerMessage.value = protection.primaryReason ?: "Cannot suspend tab while active task is running."
      return false
    }
    _commands.emit(BrowserCommand.SuspendTab(tab.profileId, tab.id))
    _tabs.update { current ->
      current.map {
        if (it.id == tabId) it.copy(isSuspended = true, isLoading = false, progress = 0) else it
      }
    }
    syncActiveTab()
    persistTabsSnapshot()
    return true
  }

  override suspend fun enforceMemoryBudget(level: MemoryPressureLevel) {
    val settings = settingsRepository.getSettingsForProfile(_activeProfileId.value)
    val currentTabs = _tabs.value
    val activeId = _activeTabId.value
    val protectedIds = currentTabs
      .filter { tab -> protectionEvaluator.evaluate(tab, activeId).isProtected }
      .map { it.id }
      .toSet()

    _commands.emit(
      BrowserCommand.TrimMemory(
        level = level,
        protectedTabIds = protectedIds,
        activeTabId = activeId,
        maxLiveWebViews = settings.maxLiveWebViewsPerProfile,
      )
    )

    val targetCap = when (level) {
      MemoryPressureLevel.CRITICAL -> 1
      MemoryPressureLevel.LOW -> settings.maxLiveWebViewsPerProfile.coerceIn(1, 2)
      MemoryPressureLevel.MODERATE -> settings.maxLiveWebViewsPerProfile.coerceAtLeast(1)
    }

    val liveNonSuspended = currentTabs.filter { !it.isSuspended && !it.isHomePage }
    if (liveNonSuspended.size <= targetCap && level != MemoryPressureLevel.CRITICAL) {
      return
    }

    val candidates = liveNonSuspended
      .filter { it.id != activeId && it.id !in protectedIds && (!it.isPinned || level == MemoryPressureLevel.CRITICAL) }
      .sortedBy { it.lastActivatedAtMillis }

    val toSuspendIds = mutableSetOf<String>()
    var liveCount = liveNonSuspended.size
    for (candidate in candidates) {
      if (level == MemoryPressureLevel.CRITICAL || liveCount > targetCap) {
        toSuspendIds += candidate.id
        liveCount--
      } else {
        break
      }
    }
    if (toSuspendIds.isNotEmpty()) {
      _tabs.update { list ->
        list.map { tab ->
          if (tab.id in toSuspendIds) {
            tab.copy(isSuspended = true, isLoading = false, progress = 0)
          } else {
            tab
          }
        }
      }
      syncActiveTab()
      persistTabsSnapshot()
    }
  }

  override suspend fun resolveSessionRestorePrompt(restorePreviousSession: Boolean) {
    val prompt = _sessionRestorePrompt.value ?: return
    val profileId = _activeProfileId.value
    if (prompt.profileId != profileId) {
      _sessionRestorePrompt.value = null
      return
    }
    val stagedTabs = pendingRestoreTabs
    pendingRestoreTabs = emptyList()
    _sessionRestorePrompt.value = null

    if (restorePreviousSession && stagedTabs.isNotEmpty()) {
      val settings = settingsRepository.getSettingsForProfile(profileId)
      val activeId = stagedTabs.firstOrNull { it.isActive }?.id ?: stagedTabs.first().id
      val restored = stagedTabs.map { entity ->
        val safeUrl = TabSessionSanitizer.validateRestorableUrl(entity.url)
        BrowserTabState(
          id = entity.id,
          profileId = entity.profileId,
          profileKey = currentProfileKey,
          title = entity.title,
          url = safeUrl,
          canGoBack = entity.canGoBack,
          canGoForward = entity.canGoForward,
          userAgentMode = UserAgentMode.entries.firstOrNull { it.name == entity.userAgentMode }
            ?: settings.defaultUserAgentMode,
          updatedAtMillis = entity.updatedAtMillis,
          groupId = entity.groupId,
          isPinned = entity.isPinned,
          // Keep background tabs safely suspended until switched into; only active tab loads WebView immediately.
          isSuspended = entity.id != activeId && safeUrl != UrlNormalizer.INTERNAL_HOME_URL,
          lastActivatedAtMillis = entity.lastActivatedAtMillis.takeIf { it > 0L } ?: entity.updatedAtMillis,
        )
      }
      _tabs.value = TabSessionSanitizer.orderTabsRespectingPins(restored)
      _activeTabId.value = activeId
      syncActiveTab()
      persistTabsSnapshot()
      persistSessionCheckpoint(hasPendingRestorePrompt = false, lastCleanShutdown = false)
      _statusBannerMessage.value = "Restored ${restored.size} tabs for ${prompt.profileName}."
    } else {
      // Archive old non-home tabs safely into Recently Closed (sanitized) before starting fresh.
      val existingGroups = persistence.getTabGroups(profileId).associateBy { it.id }
      val now = clock()
      stagedTabs
        .filter { it.url != UrlNormalizer.INTERNAL_HOME_URL }
        .forEachIndexed { idx, entity ->
          val grp = entity.groupId?.let { existingGroups[it] }?.let(TabGroup::fromEntity)
          val asTab = BrowserTabState(
            id = entity.id,
            profileId = profileId,
            profileKey = currentProfileKey,
            title = entity.title,
            url = entity.url,
            userAgentMode = UserAgentMode.entries.firstOrNull { it.name == entity.userAgentMode }
              ?: UserAgentMode.MOBILE,
            groupId = entity.groupId,
            isPinned = entity.isPinned,
          )
          persistence.saveRecentlyClosedTab(
            TabSessionSanitizer.toRecentlyClosedEntity(asTab, grp, now + idx),
            maxEntries = TabSessionSanitizer.MAX_RECENTLY_CLOSED_TABS,
          )
        }
      persistTabsSnapshot()
      persistSessionCheckpoint(hasPendingRestorePrompt = false, lastCleanShutdown = false)
    }
  }

  override suspend fun persistCleanPauseCheckpoint() {
    val profileId = _activeProfileId.value
    if (_sessionRestorePrompt.value?.profileId == profileId) return
    persistTabsSnapshot()
    val tabs = _tabs.value.filter { it.profileId == profileId }
    val hasRestorableSession = tabs.size > 1 || tabs.any { !it.isHomePage }
    persistSessionCheckpoint(
      hasPendingRestorePrompt = hasRestorableSession,
      lastCleanShutdown = true,
    )
  }

  override fun evaluateTabProtection(tabId: String): TabProtectionStatus {
    val tab = _tabs.value.firstOrNull { it.id == tabId } ?: return TabProtectionStatus()
    return protectionEvaluator.evaluate(tab, _activeTabId.value)
  }

  override fun dismissStatusBanner() {
    _statusBannerMessage.value = null
  }

  override suspend fun openBookmark(
    bookmarkId: String?,
    title: String,
    bookmarkNumber: Int,
    rawUrl: String,
    inNewTab: Boolean,
  ) {
    val targetTab = if (inNewTab) {
      openNewTabInternal(initialUrl = rawUrl, activate = true, recordStep = false)
    } else {
      navigateToInternal(rawInput = rawUrl, recordStep = false)
    }
    recordingSessionManager?.recordBookmarkOpened(
      bookmarkId = bookmarkId,
      bookmarkTitle = title,
      bookmarkNumber = bookmarkNumber,
      bookmarkUrl = targetTab.url,
      inNewTab = inNewTab,
      targetProfileId = _activeProfileId.value,
      targetTabId = targetTab.id,
    )
  }

  override suspend fun navigateTo(rawInput: String) {
    navigateToInternal(rawInput = rawInput, recordStep = true)
  }

  private suspend fun navigateToInternal(
    rawInput: String,
    recordStep: Boolean,
  ): BrowserTabState {
    val tab = activeTab.value ?: openNewTabInternal(
      initialUrl = UrlNormalizer.INTERNAL_HOME_URL,
      activate = true,
      recordStep = false,
    )
    val settings = settingsRepository.getSettingsForProfile(_activeProfileId.value)
    val targetUrl = UrlNormalizer.normalizeInput(rawInput, settings.searchEngine, settings.httpsOnly)
    if (targetUrl == UrlNormalizer.INTERNAL_HOME_URL) {
      goHomeInternal(recordStep = recordStep)
      return activeTab.value ?: tab
    }
    updateTab(tab.id) {
      it.copy(
        url = targetUrl,
        title = UrlNormalizer.extractHost(targetUrl),
        isLoading = true,
        progress = 10,
        isSuspended = false,
        updatedAtMillis = clock(),
        lastActivatedAtMillis = clock(),
        error = null,
      )
    }
    diagnosticsLogger?.recordBrowserEvent(
      severity = DiagnosticSeverity.INFO,
      action = "NAVIGATION_REQUESTED",
      url = targetUrl,
      status = if (settings.httpsOnly) "HTTPS_ONLY" else "STANDARD",
      profileId = _activeProfileId.value,
    )
    persistTabsSnapshot()
    if (recordStep) {
      recordingSessionManager?.recordUrlNavigation(
        profileId = _activeProfileId.value,
        tabId = tab.id,
        url = targetUrl,
      )
    }
    _commands.emit(BrowserCommand.LoadUrl(tab.id, targetUrl))
    return _tabs.value.firstOrNull { it.id == tab.id } ?: tab.copy(url = targetUrl)
  }

  override suspend fun goBack() {
    val tab = activeTab.value ?: return
    if (tab.canGoBack) {
      updateTab(tab.id) { it.copy(error = null) }
      recordingSessionManager?.recordBrowserAction(
        actionType = BrowserNavigationActionType.BACK,
        pageUrl = tab.url,
      )
      _commands.emit(BrowserCommand.GoBack(tab.id))
    }
  }

  override suspend fun goForward() {
    val tab = activeTab.value ?: return
    if (tab.canGoForward) {
      updateTab(tab.id) { it.copy(error = null) }
      recordingSessionManager?.recordBrowserAction(
        actionType = BrowserNavigationActionType.FORWARD,
        pageUrl = tab.url,
      )
      _commands.emit(BrowserCommand.GoForward(tab.id))
    }
  }

  override suspend fun reload() {
    val tab = activeTab.value ?: return
    if (tab.isHomePage) return
    updateTab(tab.id) { it.copy(error = null, isLoading = true, progress = 10, isSuspended = false) }
    recordingSessionManager?.recordBrowserAction(
      actionType = BrowserNavigationActionType.RELOAD,
      pageUrl = tab.url,
    )
    _commands.emit(BrowserCommand.Reload(tab.id))
  }

  override suspend fun stopLoading() {
    val tab = activeTab.value ?: return
    switchGuard.clearActiveBrowserAction()
    updateTab(tab.id) { it.copy(isLoading = false, progress = 0) }
    _commands.emit(BrowserCommand.StopLoading(tab.id))
  }

  override suspend fun goHome() {
    goHomeInternal(recordStep = true)
  }

  private suspend fun goHomeInternal(recordStep: Boolean) {
    val tab = activeTab.value ?: return
    val previousUrl = tab.url
    switchGuard.clearActiveBrowserAction()
    switchGuard.setPageFormDirty(false)
    inspectorCoordinator?.onPageStarted(_activeProfileId.value, tab.id, UrlNormalizer.INTERNAL_HOME_URL)
    recordingSessionManager?.onPageStarted(_activeProfileId.value, tab.id, UrlNormalizer.INTERNAL_HOME_URL)
    automationLifecycleListener?.onPageStarted(_activeProfileId.value, tab.id, UrlNormalizer.INTERNAL_HOME_URL)
    fileUploadCoordinator?.onNavigationChanged(_activeProfileId.value, tab.id, -1L)
    permissionCoordinator?.onNavigationChanged(_activeProfileId.value, tab.id, -1L)
    dialogCoordinator?.onNavigationChanged(_activeProfileId.value, tab.id, -1L)
    downloadCoordinator?.cancelPendingDownloadsForTab(_activeProfileId.value, tab.id)
    _commands.emit(BrowserCommand.StopLoading(tab.id))
    updateTab(tab.id) {
      it.copy(
        url = UrlNormalizer.INTERNAL_HOME_URL,
        title = "Start Page",
        isLoading = false,
        progress = 0,
        isSuspended = false,
        updatedAtMillis = clock(),
        error = null,
      )
    }
    if (recordStep) {
      recordingSessionManager?.recordBrowserAction(
        actionType = BrowserNavigationActionType.HOME,
        pageUrl = previousUrl,
      )
    }
    persistTabsSnapshot()
  }

  override suspend fun toggleUserAgentMode() {
    val tab = activeTab.value ?: return
    val newMode = if (tab.userAgentMode == UserAgentMode.MOBILE) UserAgentMode.DESKTOP else UserAgentMode.MOBILE
    setUserAgentMode(newMode)
  }

  override suspend fun setUserAgentMode(mode: UserAgentMode) {
    val tab = activeTab.value ?: return
    if (tab.userAgentMode == mode && tab.error == null) return
    val shouldReload = !tab.isHomePage
    updateTab(tab.id) {
      it.copy(
        userAgentMode = mode,
        error = null,
        isLoading = shouldReload,
        progress = if (shouldReload) 15 else 0,
        updatedAtMillis = clock(),
      )
    }
    recordingSessionManager?.recordBrowserAction(
      actionType = BrowserNavigationActionType.SET_USER_AGENT,
      pageUrl = tab.url,
      userAgentMode = mode.name,
    )
    _commands.emit(BrowserCommand.ApplyUserAgent(tab.id, mode, reloadPage = shouldReload))
    settingsRepository.setDefaultUserAgentModeForProfile(tab.profileId, mode)
    persistTabsSnapshot()
  }

  override suspend fun applyDefaultUserAgentForProfile(profileId: String, mode: UserAgentMode) {
    if (profileId == _activeProfileId.value) {
      val currentActiveId = _activeTabId.value
      _tabs.update { list ->
        list.map { tab ->
          if (tab.profileId == profileId) {
            tab.copy(
              userAgentMode = mode,
              error = if (tab.id == currentActiveId) null else tab.error,
              updatedAtMillis = clock(),
            )
          } else {
            tab
          }
        }
      }
      syncActiveTab()
      persistTabsSnapshot()
      val active = _activeTab.value
      if (active != null && active.profileId == profileId) {
        _commands.emit(BrowserCommand.ApplyUserAgent(active.id, mode, reloadPage = !active.isHomePage))
      }
    } else {
      val savedTabs = persistence.getTabs(profileId)
      if (savedTabs.isNotEmpty()) {
        val now = clock()
        persistence.saveTabs(
          savedTabs.map { entity ->
            entity.copy(userAgentMode = mode.name, updatedAtMillis = now)
          }
        )
      }
    }
  }

  override suspend fun toggleBookmarkForActiveTab(): Boolean {
    val tab = activeTab.value ?: return false
    if (tab.isHomePage) return false
    val existing = persistence.observeAllBookmarks().first()
    val match = existing.firstOrNull { it.url.equals(tab.url, ignoreCase = true) }
    return if (match != null) {
      persistence.deleteBookmark(match.id)
      false
    } else {
      persistence.saveBookmark(
        BookmarkEntity(
          id = UUID.randomUUID().toString(),
          profileId = UNIVERSAL_BOOKMARK_PROFILE_ID,
          title = tab.title.ifBlank { UrlNormalizer.extractHost(tab.url) },
          url = tab.url,
          createdAtMillis = clock(),
        )
      )
      true
    }
  }

  override suspend fun addBookmark(title: String, rawUrl: String): BookmarkEntity? {
    val trimmedUrl = rawUrl.trim()
    if (trimmedUrl.isBlank()) return null
    val settings = settingsRepository.getSettingsForProfile(_activeProfileId.value)
    val normalizedUrl = UrlNormalizer.normalizeInput(
      rawInput = trimmedUrl,
      searchEngine = settings.searchEngine,
      httpsOnly = settings.httpsOnly,
    )
    if (normalizedUrl.isBlank() || normalizedUrl == UrlNormalizer.INTERNAL_HOME_URL) return null
    val resolvedTitle = title.trim().ifBlank { UrlNormalizer.extractHost(normalizedUrl).ifBlank { normalizedUrl } }
    val existing = persistence.observeAllBookmarks().first()
    val match = existing.firstOrNull { it.url.equals(normalizedUrl, ignoreCase = true) }
    val entity = BookmarkEntity(
      id = match?.id ?: UUID.randomUUID().toString(),
      profileId = UNIVERSAL_BOOKMARK_PROFILE_ID,
      title = resolvedTitle,
      url = normalizedUrl,
      createdAtMillis = match?.createdAtMillis ?: clock(),
    )
    persistence.saveBookmark(entity)
    return entity
  }

  override suspend fun updateBookmark(bookmarkId: String, title: String, rawUrl: String): Boolean {
    val trimmedUrl = rawUrl.trim()
    if (bookmarkId.isBlank() || trimmedUrl.isBlank()) return false
    val settings = settingsRepository.getSettingsForProfile(_activeProfileId.value)
    val normalizedUrl = UrlNormalizer.normalizeInput(
      rawInput = trimmedUrl,
      searchEngine = settings.searchEngine,
      httpsOnly = settings.httpsOnly,
    )
    if (normalizedUrl.isBlank() || normalizedUrl == UrlNormalizer.INTERNAL_HOME_URL) return false
    val existing = persistence.observeAllBookmarks().first().firstOrNull { it.id == bookmarkId } ?: return false
    val resolvedTitle = title.trim().ifBlank { UrlNormalizer.extractHost(normalizedUrl).ifBlank { normalizedUrl } }
    persistence.saveBookmark(
      existing.copy(
        profileId = UNIVERSAL_BOOKMARK_PROFILE_ID,
        title = resolvedTitle,
        url = normalizedUrl,
      )
    )
    return true
  }

  override suspend fun deleteBookmark(bookmarkId: String) {
    if (bookmarkId.isBlank()) return
    persistence.deleteBookmark(bookmarkId)
  }

  override fun onPageStarted(tabId: String, url: String) {
    switchGuard.registerActiveBrowserAction("Loading ${UrlNormalizer.extractHost(url)}")
    val owningProfileId = _tabs.value.firstOrNull { it.id == tabId }?.profileId ?: _activeProfileId.value
    inspectorCoordinator?.onPageStarted(owningProfileId, tabId, url)
    recordingSessionManager?.onPageStarted(owningProfileId, tabId, url)
    automationLifecycleListener?.onPageStarted(owningProfileId, tabId, url)
    updateTab(tabId) { tab ->
      if (tab.isHomePage && url == "about:blank") {
        tab
      } else {
        tab.copy(
          url = url,
          isLoading = true,
          progress = tab.progress.coerceAtLeast(10),
          isSuspended = false,
          updatedAtMillis = clock(),
          error = null,
        )
      }
    }
  }

  override fun onProgressChanged(tabId: String, progress: Int) {
    if (progress >= 100) {
      switchGuard.clearActiveBrowserAction()
    }
    updateTab(tabId) { tab ->
      if (tab.isHomePage) tab
      else tab.copy(
        progress = progress.coerceIn(0, 100),
        isLoading = progress in 1..99,
      )
    }
  }

  override fun onPageFinished(
    tabId: String,
    url: String,
    title: String?,
    canGoBack: Boolean,
    canGoForward: Boolean,
  ) {
    switchGuard.clearActiveBrowserAction()
    if (url == "about:blank") return
    var resolvedTitle = title?.takeIf { it.isNotBlank() }
    var owningProfileId = _activeProfileId.value
    updateTab(tabId) { tab ->
      owningProfileId = tab.profileId
      val finalTitle = resolvedTitle ?: tab.title.ifBlank { UrlNormalizer.extractHost(url) }
      resolvedTitle = finalTitle
      tab.copy(
        url = url,
        title = finalTitle,
        isLoading = false,
        progress = 100,
        canGoBack = canGoBack,
        canGoForward = canGoForward,
        isSuspended = false,
        updatedAtMillis = clock(),
      )
    }
    inspectorCoordinator?.onPageFinished(owningProfileId, tabId, url)
    recordingSessionManager?.onPageFinished(owningProfileId, tabId, url)
    automationLifecycleListener?.onPageFinished(owningProfileId, tabId, url)
    scope.launch(dispatchers.io) {
      persistTabsSnapshot()
      recordVisitedWebsite(
        profileId = owningProfileId,
        rawUrl = url,
        rawTitle = resolvedTitle,
      )
    }
  }

  private fun sanitizeHistoryUrl(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
      return null
    }
    if (trimmed.equals(UrlNormalizer.INTERNAL_HOME_URL, ignoreCase = true)) {
      return null
    }
    val sanitized = BrowserFileSecurityPolicy.sanitizeUrlForStorage(trimmed)
    return sanitized.takeIf {
      it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
    } ?: trimmed.take(BrowserFileSecurityPolicy.MAX_URL_STORAGE_LENGTH)
  }

  private suspend fun recordVisitedWebsite(
    profileId: String,
    rawUrl: String,
    rawTitle: String?,
  ) {
    val sanitizedUrl = sanitizeHistoryUrl(rawUrl) ?: return
    val fallbackHost = UrlNormalizer.extractHost(sanitizedUrl).ifBlank { sanitizedUrl }
    val cleanTitle = rawTitle?.trim()?.takeIf { it.isNotBlank() } ?: fallbackHost
    val now = clock()
    historyMutex.withLock {
      val latest = persistence.getLatestHistoryEntry(profileId)
      val isRecentDuplicate = latest != null &&
        latest.url == sanitizedUrl &&
        kotlin.math.abs(now - latest.visitedAtMillis) <= HISTORY_DEDUP_WINDOW_MS
      if (isRecentDuplicate && latest != null && latest.id > 0L) {
        val preferredTitle = if (cleanTitle != fallbackHost || latest.title.isBlank()) cleanTitle else latest.title
        persistence.updateHistoryEntry(
          profileId = profileId,
          entryId = latest.id,
          title = preferredTitle,
          visitedAtMillis = now,
        )
      } else {
        persistence.recordHistory(
          BrowserHistoryEntity(
            profileId = profileId,
            title = cleanTitle,
            url = sanitizedUrl,
            visitedAtMillis = now,
          )
        )
      }
    }
  }

  override fun onNavigationStateUpdated(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {
    updateTab(tabId) { tab ->
      tab.copy(canGoBack = canGoBack, canGoForward = canGoForward)
    }
  }

  override fun onTitleChanged(tabId: String, title: String) {
    val cleanTitle = title.trim()
    if (cleanTitle.isBlank()) return
    var targetProfileId: String? = null
    var targetUrl: String? = null
    updateTab(tabId) { tab ->
      if (tab.isHomePage) {
        tab
      } else {
        targetProfileId = tab.profileId
        targetUrl = tab.url
        tab.copy(title = cleanTitle)
      }
    }
    val profileId = targetProfileId ?: return
    val sanitizedUrl = targetUrl?.let(::sanitizeHistoryUrl) ?: return
    scope.launch(dispatchers.io) {
      historyMutex.withLock {
        val latest = persistence.getLatestHistoryEntry(profileId)
        val now = clock()
        if (latest != null &&
          latest.id > 0L &&
          latest.url == sanitizedUrl &&
          kotlin.math.abs(now - latest.visitedAtMillis) <= HISTORY_TITLE_REFRESH_WINDOW_MS &&
          latest.title != cleanTitle
        ) {
          persistence.updateHistoryEntry(
            profileId = profileId,
            entryId = latest.id,
            title = cleanTitle,
            visitedAtMillis = latest.visitedAtMillis,
          )
        }
      }
    }
  }

  override fun onReceivedError(
    tabId: String,
    errorCode: Int,
    description: String,
    failingUrl: String,
  ) {
    switchGuard.clearActiveBrowserAction()
    updateTab(tabId) { tab ->
      tab.copy(
        isLoading = false,
        progress = 0,
        error = BrowserErrorInfo(
          errorCode = errorCode,
          description = description.ifBlank { "Unable to load page" },
          failingUrl = failingUrl.ifBlank { tab.url },
        ),
      )
    }
  }

  override fun onProfileAssigned(tabId: String, profileId: String, verifiedProfileKey: String?) {
    // Hook preserved for WebView profile verification diagnostics.
  }

  private suspend fun restoreTabsForProfile(
    profileId: String,
    profileKey: String,
    profileName: String,
    isInitialLaunch: Boolean,
  ) {
    val settings = settingsRepository.getSettingsForProfile(profileId)
    val savedTabs = persistence.getTabs(profileId)
    val sessionState = persistence.getSessionState(profileId)

    val hasRestorableWebTabs = savedTabs.size > 1 || savedTabs.any { it.url != UrlNormalizer.INTERNAL_HOME_URL }
    if (isInitialLaunch &&
      settings.askBeforeRestoringSession &&
      sessionState != null &&
      sessionState.hasPendingRestorePrompt &&
      hasRestorableWebTabs
    ) {
      pendingRestoreTabs = savedTabs
      _sessionRestorePrompt.value = SessionRestorePrompt(
        profileId = profileId,
        profileName = profileName,
        tabCount = savedTabs.size,
        lastSavedAtMillis = sessionState.savedAtMillis,
        previewTitles = savedTabs.take(3).map { it.title.ifBlank { UrlNormalizer.extractHost(it.url) } },
      )
      val freshStartTab = createTabState(
        profileId = profileId,
        profileKey = profileKey,
        url = UrlNormalizer.INTERNAL_HOME_URL,
        title = "Start Page",
        userAgentMode = settings.defaultUserAgentMode,
        now = clock(),
      )
      _tabs.value = listOf(freshStartTab)
      _activeTabId.value = freshStartTab.id
      syncActiveTab()
      return
    }

    pendingRestoreTabs = emptyList()
    _sessionRestorePrompt.value = null

    if (savedTabs.isEmpty()) {
      val initialTab = createTabState(
        profileId = profileId,
        profileKey = profileKey,
        url = UrlNormalizer.INTERNAL_HOME_URL,
        title = "Start Page",
        userAgentMode = settings.defaultUserAgentMode,
        now = clock(),
      )
      _tabs.value = listOf(initialTab)
      _activeTabId.value = initialTab.id
      syncActiveTab()
      persistTabsSnapshot()
    } else {
      val activeId = savedTabs.firstOrNull { it.isActive }?.id ?: savedTabs.first().id
      val mapped = savedTabs.map { entity ->
        val safeUrl = TabSessionSanitizer.validateRestorableUrl(entity.url)
        BrowserTabState(
          id = entity.id,
          profileId = entity.profileId,
          profileKey = profileKey,
          title = entity.title,
          url = safeUrl,
          canGoBack = entity.canGoBack,
          canGoForward = entity.canGoForward,
          userAgentMode = UserAgentMode.entries.firstOrNull { it.name == entity.userAgentMode }
            ?: settings.defaultUserAgentMode,
          updatedAtMillis = entity.updatedAtMillis,
          groupId = entity.groupId,
          isPinned = entity.isPinned,
          isSuspended = entity.isSuspended || (settings.autoSuspendBackgroundTabs && entity.id != activeId && safeUrl != UrlNormalizer.INTERNAL_HOME_URL),
          lastActivatedAtMillis = entity.lastActivatedAtMillis.takeIf { it > 0L } ?: entity.updatedAtMillis,
        )
      }
      _tabs.value = TabSessionSanitizer.orderTabsRespectingPins(mapped)
      _activeTabId.value = activeId
      syncActiveTab()
    }
  }

  private suspend fun tryEvictOldestDispensableTabForLimit(
    current: List<BrowserTabState>,
    maxTabs: Int,
  ): Boolean {
    if (current.size < maxTabs) return true
    val activeId = _activeTabId.value
    val candidate = current
      .filter { tab ->
        tab.id != activeId &&
          !tab.isPinned &&
          !protectionEvaluator.evaluate(tab, activeId).isProtected
      }
      .minByOrNull { it.lastActivatedAtMillis }
      ?: return false

    closeTab(candidate.id)
    _statusBannerMessage.value =
      "Closed oldest inactive tab to stay within the $maxTabs-tab profile limit."
    return true
  }

  private suspend fun enforceLiveWebViewCapInternal(maxLiveWebViews: Int) {
    val currentTabs = _tabs.value
    val activeId = _activeTabId.value
    val liveCandidates = currentTabs.filter { !it.isSuspended && !it.isHomePage }
    if (liveCandidates.size <= maxLiveWebViews) return

    val protectedIds = currentTabs
      .filter { protectionEvaluator.evaluate(it, activeId).isProtected }
      .map { it.id }
      .toSet()

    val evictCandidates = liveCandidates
      .filter { it.id != activeId && !it.isPinned && it.id !in protectedIds }
      .sortedBy { it.lastActivatedAtMillis }

    val toSuspend = mutableListOf<BrowserTabState>()
    var liveCount = liveCandidates.size
    for (candidate in evictCandidates) {
      if (liveCount <= maxLiveWebViews) break
      toSuspend += candidate
      liveCount--
    }
    if (toSuspend.isEmpty()) return

    val suspendIds = toSuspend.map { it.id }.toSet()
    toSuspend.forEach { tab ->
      _commands.emit(BrowserCommand.SuspendTab(tab.profileId, tab.id))
    }
    _tabs.update { list ->
      list.map { tab ->
        if (tab.id in suspendIds) {
          tab.copy(isSuspended = true, isLoading = false, progress = 0)
        } else {
          tab
        }
      }
    }
    syncActiveTab()
    persistTabsSnapshot()
  }

  private fun markTabUnsuspendedInternal(tabId: String) {
    val now = clock()
    _tabs.update { list ->
      list.map { if (it.id == tabId) it.copy(isSuspended = false, lastActivatedAtMillis = now) else it }
    }
  }

  private fun createTabState(
    profileId: String,
    profileKey: String,
    url: String,
    title: String,
    userAgentMode: UserAgentMode,
    now: Long = clock(),
  ): BrowserTabState =
    BrowserTabState(
      id = UUID.randomUUID().toString(),
      profileId = profileId,
      profileKey = profileKey,
      title = title,
      url = url,
      userAgentMode = userAgentMode,
      updatedAtMillis = now,
      lastActivatedAtMillis = now,
    )

  private fun updateTab(tabId: String, transform: (BrowserTabState) -> BrowserTabState) {
    _tabs.update { current ->
      current.map { if (it.id == tabId) transform(it) else it }
    }
    syncActiveTab()
  }

  private fun syncActiveTab() {
    val list = _tabs.value
    val id = _activeTabId.value
    val active = list.firstOrNull { it.id == id } ?: list.firstOrNull()
    _activeTab.value = active
    inspectorCoordinator?.onActiveTargetChanged(
      profileId = _activeProfileId.value,
      tabId = active?.id,
      url = active?.url,
    )
    recordingSessionManager?.onActiveTargetChanged(
      profileId = _activeProfileId.value,
      tabId = active?.id,
      url = active?.url,
    )
    automationLifecycleListener?.onActiveTargetChanged(
      profileId = _activeProfileId.value,
      tabId = active?.id,
      url = active?.url,
    )
  }

  private suspend fun persistTabsSnapshot() {
    val profileId = _activeProfileId.value
    val activeId = _activeTabId.value
    val now = clock()
    val profileTabs = _tabs.value.filter { it.profileId == profileId }
    if (profileTabs.isEmpty()) return
    val entities = profileTabs.mapIndexed { index, tab ->
      BrowserTabEntity(
        id = tab.id,
        profileId = profileId,
        title = tab.title,
        url = TabSessionSanitizer.validateRestorableUrl(tab.url),
        isActive = tab.id == activeId,
        orderIndex = index,
        userAgentMode = tab.userAgentMode.name,
        updatedAtMillis = tab.updatedAtMillis.takeIf { it > 0L } ?: now,
        canGoBack = tab.canGoBack,
        canGoForward = tab.canGoForward,
        groupId = tab.groupId,
        isPinned = tab.isPinned,
        isSuspended = tab.isSuspended,
        lastActivatedAtMillis = tab.lastActivatedAtMillis.takeIf { it > 0L } ?: now,
      )
    }
    persistence.replaceTabsForProfile(profileId, entities)
  }

  private suspend fun persistSessionCheckpoint(
    hasPendingRestorePrompt: Boolean,
    lastCleanShutdown: Boolean,
  ) {
    val profileId = _activeProfileId.value
    val profileTabs = _tabs.value.filter { it.profileId == profileId }
    persistence.saveSessionState(
      BrowserSessionStateEntity(
        profileId = profileId,
        lastActiveTabId = _activeTabId.value,
        hasPendingRestorePrompt = hasPendingRestorePrompt,
        savedTabCount = profileTabs.size,
        lastCleanShutdown = lastCleanShutdown,
        savedAtMillis = clock(),
      )
    )
  }

  companion object {
    const val UNIVERSAL_BOOKMARK_PROFILE_ID: String = "universal"
    internal const val HISTORY_DEDUP_WINDOW_MS: Long = 30_000L
    internal const val HISTORY_TITLE_REFRESH_WINDOW_MS: Long = 60_000L

    fun filterTabs(
      tabs: List<BrowserTabState>,
      query: TabFilterQuery,
    ): List<BrowserTabState> {
      val search = query.searchQuery.trim().lowercase(Locale.ROOT)
      return tabs.filter { tab ->
        val matchesMode = when (query.filterMode) {
          TabFilterMode.ALL -> true
          TabFilterMode.PINNED -> tab.isPinned
          TabFilterMode.GROUPED -> tab.groupId != null
          TabFilterMode.SLEEPING -> tab.isSuspended
        }
        val matchesGroup = query.selectedGroupId == null || tab.groupId == query.selectedGroupId
        val matchesSearch = search.isBlank() ||
          tab.title.lowercase(Locale.ROOT).contains(search) ||
          tab.url.lowercase(Locale.ROOT).contains(search)
        matchesMode && matchesGroup && matchesSearch
      }
    }
  }
}
