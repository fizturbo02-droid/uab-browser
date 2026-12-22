package com.example.viewmodel

import android.content.ComponentCallbacks2
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.di.DelegatingLiveWebViewRegistry
import com.uab.automation.AutomationExecutionCoordinator
import com.uab.browser.BrowserDialogCoordinator
import com.uab.browser.BrowserDownloadCoordinator
import com.uab.browser.BrowserEngine
import com.uab.browser.BrowserFileUploadCoordinator
import com.uab.browser.BrowserPermissionCoordinator
import com.uab.browser.BrowserTabState
import com.uab.browser.DefaultBrowserEngine
import com.uab.browser.MemoryPressureLevel
import com.uab.browser.PendingCloseTabConfirmation
import com.uab.browser.RecentlyClosedTab
import com.uab.browser.SafeTabThumbnailStore
import com.uab.browser.SessionRestorePrompt
import com.uab.browser.TabFilterMode
import com.uab.browser.TabFilterQuery
import com.uab.browser.TabGroup
import com.uab.browser.TabGroupPalette
import com.uab.browser.TabSensitivityClassifier
import com.uab.browser.TabThumbnailEntry
import com.uab.browser.UabWebViewManager
import com.uab.browser.WebViewCallbacks
import com.uab.core.AppResult
import com.uab.core.UrlNormalizer
import com.uab.core.UserAgentMode
import com.uab.diagnostics.DiagnosticSeverity
import com.uab.diagnostics.InMemoryDiagnosticsLogger
import com.uab.inspector.DomInspectionCoordinator
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileManager
import com.uab.profiles.ProfileStoreAdapter
import com.uab.profiles.ProfileSwitchGuard
import com.uab.profiles.SwitchPrecheckResult
import com.uab.recorder.RecordingSessionManager
import com.uab.storage.entities.BookmarkEntity
import com.uab.storage.entities.BrowserHistoryEntity
import com.uab.storage.entities.BrowserTabEntity
import com.uab.storage.repository.AppSettings
import com.uab.storage.repository.SettingsRepository
import com.uab.visual.VisualInspectionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PendingProfileSwitch(
  val targetProfile: BrowserProfile,
  val precheck: SwitchPrecheckResult,
)

data class BrowserUiState(
  val tabs: List<BrowserTabState> = emptyList(),
  val filteredTabs: List<BrowserTabState> = emptyList(),
  val activeTab: BrowserTabState? = null,
  val bookmarks: List<BookmarkEntity> = emptyList(),
  val browsingHistory: List<BrowserHistoryEntity> = emptyList(),
  val isCurrentUrlBookmarked: Boolean = false,
  val settings: AppSettings = AppSettings(),
  val isTabSwitcherVisible: Boolean = false,
  val isProfileSelectorVisible: Boolean = false,
  val isHistorySheetVisible: Boolean = false,
  val isBookmarksSheetVisible: Boolean = false,
  val isBookmarksBarVisible: Boolean = true,
  val bookmarksSearchQuery: String = "",
  val historySearchQuery: String = "",
  val selectedHistoryProfileId: String? = null,
  val profiles: List<BrowserProfile> = emptyList(),
  val activeProfile: BrowserProfile? = null,
  val tabCountsByProfile: Map<String, Int> = emptyMap(),
  val tabsByProfile: Map<String, List<BrowserTabEntity>> = emptyMap(),
  val compatibilityStatus: ProfileCompatibilityStatus = ProfileCompatibilityStatus(false, ""),
  val pendingProfileSwitch: PendingProfileSwitch? = null,
  val profileSwitchError: String? = null,
  val hasActiveDomHighlight: Boolean = false,
  val tabGroups: List<TabGroup> = emptyList(),
  val recentlyClosedTabs: List<RecentlyClosedTab> = emptyList(),
  val tabFilterQuery: TabFilterQuery = TabFilterQuery(),
  val tabThumbnails: Map<String, TabThumbnailEntry> = emptyMap(),
  val sessionRestorePrompt: SessionRestorePrompt? = null,
  val tabStatusBanner: String? = null,
  val pendingCloseTabConfirmation: PendingCloseTabConfirmation? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserViewModel(
  private val browserEngine: BrowserEngine,
  private val settingsRepository: SettingsRepository,
  private val profileManager: ProfileManager,
  private val profileStoreAdapter: ProfileStoreAdapter,
  private val switchGuard: ProfileSwitchGuard,
  private val liveWebViewRegistry: DelegatingLiveWebViewRegistry,
  private val inspectorCoordinator: DomInspectionCoordinator,
  private val recordingSessionManager: RecordingSessionManager? = null,
  private val automationCoordinator: AutomationExecutionCoordinator? = null,
  private val visualInspectionCoordinator: VisualInspectionCoordinator? = null,
  private val fileUploadCoordinator: BrowserFileUploadCoordinator? = null,
  private val downloadCoordinator: BrowserDownloadCoordinator? = null,
  private val permissionCoordinator: BrowserPermissionCoordinator? = null,
  private val dialogCoordinator: BrowserDialogCoordinator? = null,
  private val diagnosticsLogger: InMemoryDiagnosticsLogger? = null,
) : ViewModel() {

  private val _tabSwitcherVisible = MutableStateFlow(false)
  private val _profileSelectorVisible = MutableStateFlow(false)
  private val _historySheetVisible = MutableStateFlow(false)
  private val _bookmarksSheetVisible = MutableStateFlow(false)
  private val _bookmarksBarVisible = MutableStateFlow(true)
  private val _bookmarksSearchQuery = MutableStateFlow("")
  private val _historySearchQuery = MutableStateFlow("")
  private val _selectedHistoryProfileId = MutableStateFlow<String?>(null)
  private val _pendingProfileSwitch = MutableStateFlow<PendingProfileSwitch?>(null)
  private val _profileSwitchError = MutableStateFlow<String?>(null)
  private val _tabFilterQuery = MutableStateFlow(TabFilterQuery())
  private val _tabThumbnails = MutableStateFlow<Map<String, TabThumbnailEntry>>(emptyMap())
  private val _pendingCloseTabConfirmation = MutableStateFlow<PendingCloseTabConfirmation?>(null)
  private val thumbnailStore = SafeTabThumbnailStore()

  private val _addressInput = MutableStateFlow("")
  val addressInput: StateFlow<String> = _addressInput.asStateFlow()

  private val _isAddressFocused = MutableStateFlow(false)
  val isAddressFocused: StateFlow<Boolean> = _isAddressFocused.asStateFlow()

  val webViewManager: UabWebViewManager = UabWebViewManager(
    callbacks = object : WebViewCallbacks {
      override fun onPageStarted(tabId: String, url: String) {
        val current = browserEngine.tabs.value.firstOrNull { it.id == tabId }
        if (current != null) {
          val updated = current.copy(url = url, isSuspended = false)
          val sensitive = TabSensitivityClassifier.evaluateSensitivityReason(
            tab = updated,
            isPageFormDirty = switchGuard.hasUnsavedFormChanges(),
          )
          if (sensitive != null) {
            thumbnailStore.markSensitive(current.profileId, tabId, sensitive)
          } else {
            thumbnailStore.invalidateTab(current.profileId, tabId)
          }
          _tabThumbnails.value = thumbnailStore.snapshotForProfile(current.profileId)
        }
        browserEngine.onPageStarted(tabId, url)
      }

      override fun onProgressChanged(tabId: String, progress: Int) {
        browserEngine.onProgressChanged(tabId, progress)
      }

      override fun onPageFinished(
        tabId: String,
        url: String,
        title: String?,
        canGoBack: Boolean,
        canGoForward: Boolean,
      ) {
        browserEngine.onPageFinished(tabId, url, title, canGoBack, canGoForward)
      }

      override fun onNavigationStateUpdated(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {
        browserEngine.onNavigationStateUpdated(tabId, canGoBack, canGoForward)
      }

      override fun onTitleChanged(tabId: String, title: String) {
        browserEngine.onTitleChanged(tabId, title)
      }

      override fun onReceivedError(
        tabId: String,
        errorCode: Int,
        description: String,
        failingUrl: String,
      ) {
        val current = browserEngine.tabs.value.firstOrNull { it.id == tabId }
        if (current != null) {
          thumbnailStore.invalidateTab(current.profileId, tabId)
          _tabThumbnails.value = thumbnailStore.snapshotForProfile(current.profileId)
        }
        browserEngine.onReceivedError(tabId, errorCode, description, failingUrl)
      }

      override fun onProfileAssigned(tabId: String, profileId: String, verifiedProfileKey: String?) {
        browserEngine.onProfileAssigned(tabId, profileId, verifiedProfileKey)
      }
    },
    profileStoreAdapter = profileStoreAdapter,
    onUserInteraction = { profileId, tabId ->
      inspectorCoordinator.onUserInteractionHint(profileId, tabId)
      recordingSessionManager?.onUserInteractionHint(profileId, tabId)
    },
    onTabDestroyed = { profileId, tabId ->
      thumbnailStore.invalidateTab(profileId, tabId)
      if (profileId == browserEngine.activeProfileId.value) {
        _tabThumbnails.value = thumbnailStore.snapshotForProfile(profileId)
      }
      inspectorCoordinator.onTabDestroyed(profileId, tabId)
      recordingSessionManager?.onTabDestroyed(profileId, tabId)
      automationCoordinator?.onTabDestroyed(profileId, tabId)
      visualInspectionCoordinator?.onPageNavigatedOrTabChanged("Browser tab closed.")
    },
    onVisualSnapshotInvalidated = { _, _, reason ->
      visualInspectionCoordinator?.onPageNavigatedOrTabChanged(reason)
    },
    fileUploadCoordinator = fileUploadCoordinator,
    downloadCoordinator = downloadCoordinator,
    permissionCoordinator = permissionCoordinator,
    dialogCoordinator = dialogCoordinator,
    diagnosticsLogger = diagnosticsLogger,
  )

  private data class SheetAndSwitchState(
    val tabSwitcherVisible: Boolean,
    val profileSelectorVisible: Boolean,
    val pendingSwitch: PendingProfileSwitch?,
    val switchError: String?,
  )

  private val sheetStateFlow = combine(
    _tabSwitcherVisible,
    _profileSelectorVisible,
    _pendingProfileSwitch,
    _profileSwitchError,
  ) { tabSheet, profileSheet, pending, error ->
    SheetAndSwitchState(tabSheet, profileSheet, pending, error)
  }

  private data class ProfileSliceState(
    val profiles: List<BrowserProfile>,
    val activeProfile: BrowserProfile?,
    val tabCounts: Map<String, Int>,
    val compatibility: ProfileCompatibilityStatus,
  )

  private val profileSliceFlow = combine(
    profileManager.profiles,
    profileManager.activeProfile,
    profileManager.tabCountsByProfile,
    profileManager.compatibilityStatus,
  ) { profiles, active, counts, compat ->
    ProfileSliceState(profiles, active, counts, compat)
  }

  private data class TabSessionExtrasState(
    val tabGroups: List<TabGroup>,
    val recentlyClosed: List<RecentlyClosedTab>,
    val filterQuery: TabFilterQuery,
    val thumbnails: Map<String, TabThumbnailEntry>,
    val sessionPrompt: SessionRestorePrompt?,
    val statusBanner: String?,
    val pendingCloseTab: PendingCloseTabConfirmation?,
  )

  private val tabSessionBaseFlow = combine(
    browserEngine.tabGroups,
    browserEngine.recentlyClosedTabs,
    _tabFilterQuery,
    _tabThumbnails,
    browserEngine.sessionRestorePrompt,
  ) { groups, closed, query, thumbs, prompt ->
    TabSessionExtrasState(
      tabGroups = groups,
      recentlyClosed = closed,
      filterQuery = query,
      thumbnails = thumbs,
      sessionPrompt = prompt,
      statusBanner = null,
      pendingCloseTab = null,
    )
  }

  private val tabSessionExtrasFlow = combine(
    tabSessionBaseFlow,
    browserEngine.statusBannerMessage,
    _pendingCloseTabConfirmation,
  ) { base, banner, pendingClose ->
    base.copy(statusBanner = banner, pendingCloseTab = pendingClose)
  }

  private data class HistorySliceState(
    val entries: List<BrowserHistoryEntity>,
    val sheetVisible: Boolean,
    val searchQuery: String,
    val selectedProfileId: String?,
  )

  private val historySliceFlow = combine(
    browserEngine.history,
    _historySheetVisible,
    _historySearchQuery,
    _selectedHistoryProfileId,
  ) { entries, sheetVisible, searchQuery, selectedProfileId ->
    HistorySliceState(
      entries = entries,
      sheetVisible = sheetVisible,
      searchQuery = searchQuery,
      selectedProfileId = selectedProfileId,
    )
  }

  val selectedProfileHistory: StateFlow<List<BrowserHistoryEntity>> =
    combine(_selectedHistoryProfileId, browserEngine.activeProfileId) { selected, active ->
      selected?.takeIf { it.isNotBlank() } ?: active
    }.flatMapLatest { profileId ->
      browserEngine.observeHistoryForProfile(profileId)
    }.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000L),
      initialValue = emptyList(),
    )

  private val activeProfileSettingsFlow: Flow<AppSettings> =
    browserEngine.activeProfileId.flatMapLatest { profileId ->
      settingsRepository.observeSettingsForProfile(profileId)
    }

  private data class BookmarksAndCrossProfileTabsState(
    val bookmarks: List<BookmarkEntity>,
    val sheetVisible: Boolean,
    val barVisible: Boolean,
    val searchQuery: String,
    val tabsByProfile: Map<String, List<BrowserTabEntity>>,
  )

  private val bookmarksAndTabsSliceFlow = combine(
    browserEngine.bookmarks,
    _bookmarksSheetVisible,
    _bookmarksBarVisible,
    _bookmarksSearchQuery,
    browserEngine.tabsByProfile,
  ) { bookmarks, sheetVisible, barVisible, searchQuery, tabsByProfile ->
    BookmarksAndCrossProfileTabsState(
      bookmarks = bookmarks,
      sheetVisible = sheetVisible,
      barVisible = barVisible,
      searchQuery = searchQuery,
      tabsByProfile = tabsByProfile,
    )
  }

  val uiState: StateFlow<BrowserUiState> =
    combine(
      browserEngine.tabs,
      browserEngine.activeTab,
      bookmarksAndTabsSliceFlow,
      activeProfileSettingsFlow,
      sheetStateFlow,
      profileSliceFlow,
      inspectorCoordinator.sessionState,
      tabSessionExtrasFlow,
      historySliceFlow,
    ) { flows ->
      @Suppress("UNCHECKED_CAST")
      val rawTabs = flows[0] as List<BrowserTabState>
      val activeTab = flows[1] as BrowserTabState?
      val bookmarksSlice = flows[2] as BookmarksAndCrossProfileTabsState
      val bookmarks = bookmarksSlice.bookmarks
      val settings = flows[3] as AppSettings
      val sheets = flows[4] as SheetAndSwitchState
      val profileSlice = flows[5] as ProfileSliceState
      val inspectorSession = flows[6] as com.uab.inspector.InspectorSessionState
      val extras = flows[7] as TabSessionExtrasState
      val historySlice = flows[8] as HistorySliceState

      val enrichedTabs = rawTabs.map { tab ->
        val protection = browserEngine.evaluateTabProtection(tab.id)
        if (protection == tab.protectionStatus) tab else tab.copy(protectionStatus = protection)
      }
      val enrichedActive = enrichedTabs.firstOrNull { it.id == activeTab?.id } ?: activeTab
      val filteredTabs = DefaultBrowserEngine.filterTabs(enrichedTabs, extras.filterQuery)

      val isBookmarked = enrichedActive != null &&
        !enrichedActive.isHomePage &&
        bookmarks.any { it.url.equals(enrichedActive.url, ignoreCase = true) }
      val hasHighlight = inspectorSession.highlightedElementId != null || inspectorSession.highlightedSelector != null
      val effectiveHistoryProfileId = historySlice.selectedProfileId
        ?.takeIf { id -> profileSlice.profiles.any { it.id == id } }
        ?: profileSlice.activeProfile?.id
      BrowserUiState(
        tabs = enrichedTabs,
        filteredTabs = filteredTabs,
        activeTab = enrichedActive,
        bookmarks = bookmarks,
        browsingHistory = historySlice.entries,
        isCurrentUrlBookmarked = isBookmarked,
        settings = settings,
        isTabSwitcherVisible = sheets.tabSwitcherVisible,
        isProfileSelectorVisible = sheets.profileSelectorVisible,
        isHistorySheetVisible = historySlice.sheetVisible,
        isBookmarksSheetVisible = bookmarksSlice.sheetVisible,
        isBookmarksBarVisible = bookmarksSlice.barVisible,
        bookmarksSearchQuery = bookmarksSlice.searchQuery,
        historySearchQuery = historySlice.searchQuery,
        selectedHistoryProfileId = effectiveHistoryProfileId,
        profiles = profileSlice.profiles,
        activeProfile = profileSlice.activeProfile,
        tabCountsByProfile = profileSlice.tabCounts,
        tabsByProfile = bookmarksSlice.tabsByProfile,
        compatibilityStatus = profileSlice.compatibility,
        pendingProfileSwitch = sheets.pendingSwitch,
        profileSwitchError = sheets.switchError,
        hasActiveDomHighlight = hasHighlight,
        tabGroups = extras.tabGroups,
        recentlyClosedTabs = extras.recentlyClosed,
        tabFilterQuery = extras.filterQuery,
        tabThumbnails = extras.thumbnails,
        sessionRestorePrompt = extras.sessionPrompt,
        tabStatusBanner = extras.statusBanner,
        pendingCloseTabConfirmation = extras.pendingCloseTab,
      )
    }.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000L),
      initialValue = BrowserUiState(),
    )

  init {
    liveWebViewRegistry.attach(webViewManager)
    inspectorCoordinator.attachPortProvider(webViewManager)
    recordingSessionManager?.attachPortProvider(webViewManager)
    automationCoordinator?.attachPortProvider(webViewManager)
    visualInspectionCoordinator?.attachScreenshotPortProvider(webViewManager)
    viewModelScope.launch {
      browserEngine.initialize()
    }
    var lastActiveTabId: String? = null
    viewModelScope.launch {
      browserEngine.activeTab.collect { tab ->
        if (lastActiveTabId != null && tab?.id != lastActiveTabId) {
          visualInspectionCoordinator?.onPageNavigatedOrTabChanged("Active browser tab changed.")
        }
        lastActiveTabId = tab?.id
        if (!_isAddressFocused.value && tab != null) {
          _addressInput.value = if (tab.isHomePage) "" else tab.url
        }
      }
    }
    var previousObservedProfileId: String? = null
    viewModelScope.launch {
      browserEngine.activeProfileId.collect { profileId ->
        val prev = previousObservedProfileId
        if (prev != null && prev != profileId) {
          thumbnailStore.clearProfile(prev)
          _isAddressFocused.value = false
        }
        previousObservedProfileId = profileId
        _tabThumbnails.value = thumbnailStore.snapshotForProfile(profileId)
        _tabFilterQuery.value = TabFilterQuery()
      }
    }
    viewModelScope.launch {
      browserEngine.commands.collect { command ->
        val effectiveSettings = settingsRepository.getSettingsForProfile(browserEngine.activeProfileId.value)
        webViewManager.executeCommand(command, effectiveSettings)
      }
    }
    viewModelScope.launch {
      activeProfileSettingsFlow.collect { settings ->
        val modes = browserEngine.tabs.value.associate { it.id to it.userAgentMode }
        webViewManager.updateSettingsForAllTabs(settings, modes)
      }
    }
  }

  fun onAddressInputChanged(value: String) {
    _addressInput.value = value
  }

  fun onAddressFocusChanged(focused: Boolean) {
    _isAddressFocused.value = focused
    if (focused) {
      val tab = uiState.value.activeTab ?: return
      if (_addressInput.value.isEmpty() && !tab.isHomePage) {
        _addressInput.value = tab.url
      }
    }
  }

  fun submitAddress() {
    val query = _addressInput.value.trim()
    _isAddressFocused.value = false
    if (query.isEmpty()) return
    viewModelScope.launch {
      browserEngine.navigateTo(query)
    }
  }

  fun openUrl(url: String) {
    _isAddressFocused.value = false
    viewModelScope.launch {
      browserEngine.navigateTo(url)
    }
  }

  fun goBack() {
    viewModelScope.launch { browserEngine.goBack() }
  }

  fun goForward() {
    viewModelScope.launch { browserEngine.goForward() }
  }

  fun reloadOrStop() {
    val active = uiState.value.activeTab ?: return
    viewModelScope.launch {
      if (active.isLoading) browserEngine.stopLoading() else browserEngine.reload()
    }
  }

  fun goHome() {
    _isAddressFocused.value = false
    _addressInput.value = ""
    viewModelScope.launch { browserEngine.goHome() }
  }

  fun toggleUserAgentMode() {
    viewModelScope.launch { browserEngine.toggleUserAgentMode() }
  }

  fun setUserAgentMode(mode: UserAgentMode) {
    viewModelScope.launch { browserEngine.setUserAgentMode(mode) }
  }

  fun toggleBookmark() {
    viewModelScope.launch { browserEngine.toggleBookmarkForActiveTab() }
  }

  fun showBookmarksSheet() {
    _bookmarksSearchQuery.value = ""
    _bookmarksSheetVisible.value = true
  }

  fun hideBookmarksSheet() {
    _bookmarksSheetVisible.value = false
    _bookmarksSearchQuery.value = ""
  }

  fun updateBookmarksSearchQuery(query: String) {
    _bookmarksSearchQuery.value = query
  }

  fun setBookmarksBarVisible(visible: Boolean) {
    _bookmarksBarVisible.value = visible
  }

  fun addBookmark(title: String, url: String) {
    viewModelScope.launch {
      browserEngine.addBookmark(title = title, rawUrl = url)
    }
  }

  fun updateBookmark(bookmarkId: String, title: String, url: String) {
    viewModelScope.launch {
      browserEngine.updateBookmark(bookmarkId = bookmarkId, title = title, rawUrl = url)
    }
  }

  fun deleteBookmark(bookmarkId: String) {
    viewModelScope.launch {
      browserEngine.deleteBookmark(bookmarkId)
    }
  }

  fun openBookmark(
    url: String,
    inNewTab: Boolean = false,
    bookmarkId: String? = null,
    title: String = "",
    bookmarkNumber: Int = 1,
  ) {
    _bookmarksSheetVisible.value = false
    _bookmarksSearchQuery.value = ""
    _isAddressFocused.value = false
    viewModelScope.launch {
      browserEngine.openBookmark(
        bookmarkId = bookmarkId,
        title = title,
        bookmarkNumber = bookmarkNumber,
        rawUrl = url,
        inNewTab = inNewTab,
      )
    }
  }

  fun showHistorySheet() {
    _historySearchQuery.value = ""
    _historySheetVisible.value = true
  }

  fun hideHistorySheet() {
    _historySheetVisible.value = false
    _historySearchQuery.value = ""
  }

  fun updateHistorySearchQuery(query: String) {
    _historySearchQuery.value = query
  }

  fun selectHistoryProfile(profileId: String) {
    _selectedHistoryProfileId.value = profileId
  }

  fun openHistoryUrl(
    url: String,
    inNewTab: Boolean = false,
    targetProfileId: String? = null,
  ) {
    _historySheetVisible.value = false
    _historySearchQuery.value = ""
    _isAddressFocused.value = false
    viewModelScope.launch {
      val currentProfileId = browserEngine.activeProfileId.value
      if (!targetProfileId.isNullOrBlank() && targetProfileId != currentProfileId) {
        val isLoading = uiState.value.activeTab?.isLoading == true
        val precheck = switchGuard.evaluateSwitchPrecheck(isActiveTabLoading = isLoading)
        if (precheck.blockedByAutomation) {
          _profileSwitchError.value = precheck.reason
          return@launch
        }
        when (val switchResult = browserEngine.switchToProfile(targetProfileId)) {
          is AppResult.Success -> {
            thumbnailStore.clearProfile(currentProfileId)
          }
          is AppResult.Failure -> {
            _profileSwitchError.value = switchResult.error.message
            return@launch
          }
        }
      }
      if (inNewTab) {
        browserEngine.openNewTab(initialUrl = url, activate = true)
      } else {
        browserEngine.navigateTo(url)
      }
    }
  }

  fun deleteHistoryEntry(entryId: Long, profileId: String? = null) {
    viewModelScope.launch {
      browserEngine.deleteHistoryEntry(entryId = entryId, profileId = profileId)
    }
  }

  fun clearHistory(profileId: String? = null) {
    viewModelScope.launch {
      browserEngine.clearHistory(profileId = profileId)
    }
  }

  fun showTabSwitcher() {
    viewModelScope.launch {
      captureSafeThumbnailForActiveTab()
      _tabSwitcherVisible.value = true
    }
  }

  fun hideTabSwitcher() {
    _tabSwitcherVisible.value = false
  }

  fun onTabSearchQueryChanged(query: String) {
    _tabFilterQuery.value = _tabFilterQuery.value.copy(searchQuery = query)
  }

  fun onTabFilterModeChanged(mode: TabFilterMode) {
    _tabFilterQuery.value = _tabFilterQuery.value.copy(filterMode = mode)
  }

  fun onTabGroupFilterSelected(groupId: String?) {
    _tabFilterQuery.value = _tabFilterQuery.value.copy(selectedGroupId = groupId)
  }

  private suspend fun captureSafeThumbnailForActiveTab() {
    val active = browserEngine.activeTab.value ?: return
    inspectorCoordinator.refreshActiveFormDirtyState()
    val entry = webViewManager.captureSafeTabThumbnail(
      tab = active,
      isPageFormDirty = switchGuard.hasUnsavedFormChanges(),
    )
    when (entry.status) {
      com.uab.browser.TabThumbnailStatus.AVAILABLE -> {
        entry.bitmap?.let { thumbnailStore.putAvailable(active.profileId, active.id, it) }
      }
      com.uab.browser.TabThumbnailStatus.SENSITIVE_REDACTED -> {
        thumbnailStore.markSensitive(
          profileId = active.profileId,
          tabId = active.id,
          reason = entry.redactionReason ?: "Thumbnail hidden for privacy.",
        )
      }
      com.uab.browser.TabThumbnailStatus.NONE -> {
        thumbnailStore.invalidateTab(active.profileId, active.id)
      }
    }
    _tabThumbnails.value = thumbnailStore.snapshotForProfile(active.profileId)
  }

  fun showProfileSelector() {
    _profileSwitchError.value = null
    _profileSelectorVisible.value = true
  }

  fun hideProfileSelector() {
    _profileSelectorVisible.value = false
  }

  fun requestProfileSwitch(targetProfile: BrowserProfile) {
    _profileSelectorVisible.value = false
    _profileSwitchError.value = null
    if (targetProfile.id == uiState.value.activeProfile?.id) return

    viewModelScope.launch {
      inspectorCoordinator.refreshActiveFormDirtyState()
      val isLoading = uiState.value.activeTab?.isLoading == true
      val precheck = switchGuard.evaluateSwitchPrecheck(isActiveTabLoading = isLoading)
      if (precheck.blockedByAutomation) {
        _profileSwitchError.value = precheck.reason
        return@launch
      }
      if (precheck.requiresUserConfirmation) {
        _pendingProfileSwitch.value = PendingProfileSwitch(targetProfile, precheck)
        return@launch
      }
      performProfileSwitch(targetProfile.id)
    }
  }

  fun clearActiveDomHighlight() {
    viewModelScope.launch {
      inspectorCoordinator.clearHighlights()
    }
  }

  fun confirmPendingProfileSwitch() {
    val pending = _pendingProfileSwitch.value ?: return
    _pendingProfileSwitch.value = null
    performProfileSwitch(pending.targetProfile.id)
  }

  fun cancelPendingProfileSwitch() {
    _pendingProfileSwitch.value = null
  }

  fun dismissProfileSwitchError() {
    _profileSwitchError.value = null
  }

  private fun performProfileSwitch(profileId: String) {
    val oldProfileId = browserEngine.activeProfileId.value
    viewModelScope.launch {
      when (val result = browserEngine.switchToProfile(profileId)) {
        is AppResult.Success -> {
          thumbnailStore.clearProfile(oldProfileId)
          _isAddressFocused.value = false
        }
        is AppResult.Failure -> {
          _profileSwitchError.value = result.error.message
        }
      }
    }
  }

  fun openNewTab(initialUrl: String = UrlNormalizer.INTERNAL_HOME_URL) {
    _tabSwitcherVisible.value = false
    viewModelScope.launch {
      browserEngine.openNewTab(initialUrl = initialUrl, activate = true)
    }
  }

  fun selectTab(tabId: String) {
    _tabSwitcherVisible.value = false
    viewModelScope.launch {
      captureSafeThumbnailForActiveTab()
      webViewManager.markTabActivated(tabId)
      browserEngine.selectTab(tabId)
    }
  }

  fun switchToProfileAndSelectTab(profileId: String, tabId: String) {
    _tabSwitcherVisible.value = false
    val currentProfileId = browserEngine.activeProfileId.value
    if (profileId == currentProfileId) {
      selectTab(tabId)
      return
    }
    viewModelScope.launch {
      captureSafeThumbnailForActiveTab()
      when (val result = browserEngine.switchToProfile(profileId)) {
        is AppResult.Success -> {
          thumbnailStore.clearProfile(currentProfileId)
          _isAddressFocused.value = false
          if (browserEngine.tabs.value.any { it.id == tabId }) {
            webViewManager.markTabActivated(tabId)
            browserEngine.selectTab(tabId)
          }
        }
        is AppResult.Failure -> {
          _profileSwitchError.value = result.error.message
        }
      }
    }
  }

  fun openNewTabInProfile(profileId: String, initialUrl: String = UrlNormalizer.INTERNAL_HOME_URL) {
    _tabSwitcherVisible.value = false
    val currentProfileId = browserEngine.activeProfileId.value
    if (profileId == currentProfileId) {
      openNewTab(initialUrl)
      return
    }
    viewModelScope.launch {
      captureSafeThumbnailForActiveTab()
      when (val result = browserEngine.switchToProfile(profileId)) {
        is AppResult.Success -> {
          thumbnailStore.clearProfile(currentProfileId)
          _isAddressFocused.value = false
          browserEngine.openNewTab(initialUrl = initialUrl, activate = true)
        }
        is AppResult.Failure -> {
          _profileSwitchError.value = result.error.message
        }
      }
    }
  }

  fun duplicateTab(tabId: String) {
    _tabSwitcherVisible.value = false
    viewModelScope.launch {
      browserEngine.duplicateTab(tabId)
    }
  }

  fun pinTab(tabId: String, pinned: Boolean) {
    viewModelScope.launch {
      browserEngine.pinTab(tabId, pinned)
    }
  }

  fun moveTabUp(tabId: String) {
    val current = uiState.value.tabs
    val idx = current.indexOfFirst { it.id == tabId }
    if (idx > 0) {
      viewModelScope.launch {
        browserEngine.reorderTab(tabId, idx - 1)
      }
    }
  }

  fun moveTabDown(tabId: String) {
    val current = uiState.value.tabs
    val idx = current.indexOfFirst { it.id == tabId }
    if (idx >= 0 && idx < current.lastIndex) {
      viewModelScope.launch {
        browserEngine.reorderTab(tabId, idx + 1)
      }
    }
  }

  fun createTabGroup(
    name: String,
    colorArgb: Long = TabGroupPalette.DEFAULT_COLOR_ARGB,
    initialTabIds: List<String> = emptyList(),
  ) {
    viewModelScope.launch {
      browserEngine.createTabGroup(name = name, colorArgb = colorArgb, initialTabIds = initialTabIds)
    }
  }

  fun updateTabGroup(groupId: String, name: String, colorArgb: Long) {
    viewModelScope.launch {
      browserEngine.updateTabGroup(groupId, name, colorArgb)
    }
  }

  fun deleteTabGroup(groupId: String, closeGroupedTabs: Boolean = false) {
    viewModelScope.launch {
      if (_tabFilterQuery.value.selectedGroupId == groupId) {
        _tabFilterQuery.value = _tabFilterQuery.value.copy(selectedGroupId = null)
      }
      browserEngine.deleteTabGroup(groupId, closeGroupedTabs)
    }
  }

  fun toggleTabGroupCollapsed(groupId: String) {
    viewModelScope.launch {
      browserEngine.toggleTabGroupCollapsed(groupId)
    }
  }

  fun assignTabToGroup(tabId: String, groupId: String?) {
    viewModelScope.launch {
      browserEngine.assignTabToGroup(tabId, groupId)
    }
  }

  fun restoreRecentlyClosedTab(closedId: String) {
    _tabSwitcherVisible.value = false
    viewModelScope.launch {
      browserEngine.restoreRecentlyClosedTab(closedId)
    }
  }

  fun clearRecentlyClosedTabs() {
    viewModelScope.launch {
      browserEngine.clearRecentlyClosedTabs()
    }
  }

  fun suspendTab(tabId: String) {
    viewModelScope.launch {
      val suspended = browserEngine.suspendTab(tabId)
      if (suspended) {
        val profileId = browserEngine.activeProfileId.value
        thumbnailStore.invalidateTab(profileId, tabId)
        _tabThumbnails.value = thumbnailStore.snapshotForProfile(profileId)
      }
    }
  }

  fun resolveSessionRestorePrompt(restorePreviousSession: Boolean) {
    viewModelScope.launch {
      browserEngine.resolveSessionRestorePrompt(restorePreviousSession)
    }
  }

  fun dismissTabStatusBanner() {
    browserEngine.dismissStatusBanner()
  }

  fun closeTab(tabId: String) {
    val tab = uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
    viewModelScope.launch {
      inspectorCoordinator.refreshActiveFormDirtyState()
      val protection = browserEngine.evaluateTabProtection(tabId)
      if (protection.requiresCloseConfirmation) {
        _pendingCloseTabConfirmation.value = PendingCloseTabConfirmation(tab = tab, protection = protection)
      } else {
        browserEngine.closeTab(tabId)
      }
    }
  }

  fun confirmPendingCloseTab() {
    val pending = _pendingCloseTabConfirmation.value ?: return
    _pendingCloseTabConfirmation.value = null
    viewModelScope.launch {
      browserEngine.closeTab(pending.tab.id)
    }
  }

  fun cancelPendingCloseTab() {
    _pendingCloseTabConfirmation.value = null
  }

  fun onAppPaused() {
    viewModelScope.launch {
      browserEngine.persistCleanPauseCheckpoint()
    }
  }

  @Suppress("DEPRECATION")
  fun onTrimMemory(levelInt: Int) {
    val pressureLevel = when {
      levelInt >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
        levelInt == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> MemoryPressureLevel.CRITICAL
      levelInt >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
        levelInt == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> MemoryPressureLevel.LOW
      levelInt >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> MemoryPressureLevel.MODERATE
      else -> return
    }
    val tabs = uiState.value.tabs
    val activeId = uiState.value.activeTab?.id
    val protectedIds = tabs
      .filter { browserEngine.evaluateTabProtection(it.id).isProtected }
      .map { it.id }
      .toSet()
    thumbnailStore.trimForMemoryPressure(pressureLevel, activeId, protectedIds)
    _tabThumbnails.value = thumbnailStore.snapshotForProfile(browserEngine.activeProfileId.value)
    viewModelScope.launch {
      browserEngine.enforceMemoryBudget(pressureLevel)
    }
  }

  fun retryCurrentError() {
    val active = uiState.value.activeTab ?: return
    val target = active.error?.failingUrl?.takeIf { it.isNotBlank() } ?: active.url
    openUrl(target)
  }

  fun allowHttpAndRetryCurrentError() {
    val active = uiState.value.activeTab ?: return
    val target = active.error?.failingUrl?.takeIf { it.isNotBlank() } ?: active.url
    val httpUrl = UrlNormalizer.downgradeToHttp(target)
    _isAddressFocused.value = false
    viewModelScope.launch {
      settingsRepository.setHttpsOnlyForProfile(active.profileId, false)
      diagnosticsLogger?.recordBrowserEvent(
        severity = DiagnosticSeverity.WARNING,
        action = "HTTPS_ONLY_DISABLED_FOR_RETRY",
        url = httpUrl,
        status = "RETRY_HTTP",
        details = "User disabled HTTPS-Only Upgrade from error screen to retry over HTTP.",
        profileId = active.profileId,
      )
      browserEngine.navigateTo(httpUrl)
    }
  }

  override fun onCleared() {
    visualInspectionCoordinator?.attachScreenshotPortProvider(null)
    automationCoordinator?.detachPortProvider(webViewManager)
    recordingSessionManager?.detachPortProvider(webViewManager)
    inspectorCoordinator.detachPortProvider(webViewManager)
    liveWebViewRegistry.detach(webViewManager)
    webViewManager.destroyAll()
    super.onCleared()
  }

  class Factory(
    private val browserEngine: BrowserEngine,
    private val settingsRepository: SettingsRepository,
    private val profileManager: ProfileManager,
    private val profileStoreAdapter: ProfileStoreAdapter,
    private val switchGuard: ProfileSwitchGuard,
    private val liveWebViewRegistry: DelegatingLiveWebViewRegistry,
    private val inspectorCoordinator: DomInspectionCoordinator,
    private val recordingSessionManager: RecordingSessionManager? = null,
    private val automationCoordinator: AutomationExecutionCoordinator? = null,
    private val visualInspectionCoordinator: VisualInspectionCoordinator? = null,
    private val fileUploadCoordinator: BrowserFileUploadCoordinator? = null,
    private val downloadCoordinator: BrowserDownloadCoordinator? = null,
    private val permissionCoordinator: BrowserPermissionCoordinator? = null,
    private val dialogCoordinator: BrowserDialogCoordinator? = null,
    private val diagnosticsLogger: InMemoryDiagnosticsLogger? = null,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return BrowserViewModel(
        browserEngine = browserEngine,
        settingsRepository = settingsRepository,
        profileManager = profileManager,
        profileStoreAdapter = profileStoreAdapter,
        switchGuard = switchGuard,
        liveWebViewRegistry = liveWebViewRegistry,
        inspectorCoordinator = inspectorCoordinator,
        recordingSessionManager = recordingSessionManager,
        automationCoordinator = automationCoordinator,
        visualInspectionCoordinator = visualInspectionCoordinator,
        fileUploadCoordinator = fileUploadCoordinator,
        downloadCoordinator = downloadCoordinator,
        permissionCoordinator = permissionCoordinator,
        dialogCoordinator = dialogCoordinator,
        diagnosticsLogger = diagnosticsLogger,
      ) as T
    }
  }
}
