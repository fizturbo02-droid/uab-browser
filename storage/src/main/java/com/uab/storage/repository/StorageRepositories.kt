package com.uab.storage.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.withTransaction
import com.uab.core.SearchEngine
import com.uab.core.ThemeMode
import com.uab.core.UserAgentMode
import com.uab.storage.UabDatabase
import com.uab.storage.entities.AutomationActionResultEntity
import com.uab.storage.entities.AutomationDiagnosticEventEntity
import com.uab.storage.entities.AutomationExecutionSessionEntity
import com.uab.storage.entities.BookmarkEntity
import com.uab.storage.entities.BrowserHistoryEntity
import com.uab.storage.entities.BrowserProfileEntity
import com.uab.storage.entities.BrowserSessionStateEntity
import com.uab.storage.entities.BrowserTabEntity
import com.uab.storage.entities.RecentlyClosedTabEntity
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.entities.TabGroupEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.uabSettingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "uab_settings")

data class AppSettings(
  val searchEngine: SearchEngine = SearchEngine.DUCKDUCKGO,
  val defaultUserAgentMode: UserAgentMode = UserAgentMode.MOBILE,
  val javaScriptEnabled: Boolean = true,
  val httpsOnly: Boolean = true,
  val themeMode: ThemeMode = ThemeMode.SYSTEM,
  val dynamicColorEnabled: Boolean = false,
  val maxTabsPerProfile: Int = 25,
  val maxLiveWebViewsPerProfile: Int = 4,
  val autoSuspendBackgroundTabs: Boolean = true,
  val askBeforeRestoringSession: Boolean = true,
  val smartElementRecognition: Boolean = true,
)

interface SettingsRepository {
  val settings: Flow<AppSettings>
  suspend fun setSearchEngine(engine: SearchEngine)
  suspend fun setDefaultUserAgentMode(mode: UserAgentMode)
  suspend fun setJavaScriptEnabled(enabled: Boolean)
  suspend fun setHttpsOnly(enabled: Boolean)
  suspend fun setThemeMode(mode: ThemeMode)
  suspend fun setDynamicColorEnabled(enabled: Boolean)
  suspend fun setMaxTabsPerProfile(limit: Int) {}
  suspend fun setMaxLiveWebViewsPerProfile(limit: Int) {}
  suspend fun setAutoSuspendBackgroundTabs(enabled: Boolean) {}
  suspend fun setAskBeforeRestoringSession(enabled: Boolean) {}
  suspend fun setSmartElementRecognition(enabled: Boolean) {}

  fun observeSettingsForProfile(profileId: String): Flow<AppSettings> = settings
  suspend fun getSettingsForProfile(profileId: String): AppSettings = observeSettingsForProfile(profileId).first()
  suspend fun setSearchEngineForProfile(profileId: String, engine: SearchEngine) = setSearchEngine(engine)
  suspend fun setDefaultUserAgentModeForProfile(profileId: String, mode: UserAgentMode) = setDefaultUserAgentMode(mode)
  suspend fun setJavaScriptEnabledForProfile(profileId: String, enabled: Boolean) = setJavaScriptEnabled(enabled)
  suspend fun setHttpsOnlyForProfile(profileId: String, enabled: Boolean) = setHttpsOnly(enabled)
  suspend fun setMaxTabsPerProfile(profileId: String, limit: Int) = setMaxTabsPerProfile(limit)
  suspend fun setMaxLiveWebViewsPerProfile(profileId: String, limit: Int) = setMaxLiveWebViewsPerProfile(limit)
  suspend fun setAutoSuspendBackgroundTabs(profileId: String, enabled: Boolean) = setAutoSuspendBackgroundTabs(enabled)
  suspend fun setAskBeforeRestoringSession(profileId: String, enabled: Boolean) = setAskBeforeRestoringSession(enabled)
  suspend fun setSmartElementRecognitionForProfile(profileId: String, enabled: Boolean) = setSmartElementRecognition(enabled)
  suspend fun deleteSettingsForProfile(profileId: String) {}
}

class DataStoreSettingsRepository(private val context: Context) : SettingsRepository {
  private object Keys {
    val SEARCH_ENGINE = stringPreferencesKey("search_engine")
    val DEFAULT_UA_MODE = stringPreferencesKey("default_ua_mode")
    val JS_ENABLED = booleanPreferencesKey("js_enabled")
    val HTTPS_ONLY = booleanPreferencesKey("https_only")
    val THEME_MODE = stringPreferencesKey("theme_mode")
    val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
    val MAX_TABS_PER_PROFILE = intPreferencesKey("max_tabs_per_profile")
    val MAX_LIVE_WEBVIEWS_PER_PROFILE = intPreferencesKey("max_live_webviews_per_profile")
    val AUTO_SUSPEND_BACKGROUND_TABS = booleanPreferencesKey("auto_suspend_background_tabs")
    val ASK_BEFORE_RESTORING_SESSION = booleanPreferencesKey("ask_before_restoring_session")
    val SMART_ELEMENT_RECOGNITION = booleanPreferencesKey("smart_element_recognition")
  }

  private fun sanitizeProfileKey(profileId: String): String =
    profileId
      .trim()
      .lowercase()
      .replace(Regex("[^a-z0-9_-]"), "_")
      .ifBlank { RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID }

  private fun searchEngineKey(profileKey: String) = stringPreferencesKey("profile_${profileKey}_search_engine")
  private fun defaultUaKey(profileKey: String) = stringPreferencesKey("profile_${profileKey}_default_ua_mode")
  private fun jsEnabledKey(profileKey: String) = booleanPreferencesKey("profile_${profileKey}_js_enabled")
  private fun httpsOnlyKey(profileKey: String) = booleanPreferencesKey("profile_${profileKey}_https_only")
  private fun maxTabsKey(profileKey: String) = intPreferencesKey("profile_${profileKey}_max_tabs_per_profile")
  private fun maxLiveWebViewsKey(profileKey: String) = intPreferencesKey("profile_${profileKey}_max_live_webviews")
  private fun autoSuspendKey(profileKey: String) = booleanPreferencesKey("profile_${profileKey}_auto_suspend")
  private fun askRestoreKey(profileKey: String) = booleanPreferencesKey("profile_${profileKey}_ask_restore")
  private fun smartRecognitionKey(profileKey: String) = booleanPreferencesKey("profile_${profileKey}_smart_recognition")

  private fun decodeSettings(prefs: Preferences, profileId: String?): AppSettings {
    val sanitized = profileId?.let(::sanitizeProfileKey)
    val allowLegacyFallback = sanitized == null || sanitized == RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID

    val searchEngineRaw = sanitized?.let { prefs[searchEngineKey(it)] }
      ?: if (allowLegacyFallback) prefs[Keys.SEARCH_ENGINE] else null
    val defaultUaRaw = sanitized?.let { prefs[defaultUaKey(it)] }
      ?: if (allowLegacyFallback) prefs[Keys.DEFAULT_UA_MODE] else null
    val jsEnabled = sanitized?.let { prefs[jsEnabledKey(it)] }
      ?: if (allowLegacyFallback) prefs[Keys.JS_ENABLED] else null
    val httpsOnly = sanitized?.let { prefs[httpsOnlyKey(it)] }
      ?: if (allowLegacyFallback) prefs[Keys.HTTPS_ONLY] else null
    val maxTabs = sanitized?.let { prefs[maxTabsKey(it)] }
      ?: if (allowLegacyFallback) prefs[Keys.MAX_TABS_PER_PROFILE] else null
    val maxLiveWebViews = sanitized?.let { prefs[maxLiveWebViewsKey(it)] }
      ?: if (allowLegacyFallback) prefs[Keys.MAX_LIVE_WEBVIEWS_PER_PROFILE] else null
    val autoSuspend = sanitized?.let { prefs[autoSuspendKey(it)] }
      ?: if (allowLegacyFallback) prefs[Keys.AUTO_SUSPEND_BACKGROUND_TABS] else null
    val askRestore = sanitized?.let { prefs[askRestoreKey(it)] }
      ?: if (allowLegacyFallback) prefs[Keys.ASK_BEFORE_RESTORING_SESSION] else null
    val smartRecognition = sanitized?.let { prefs[smartRecognitionKey(it)] }
      ?: if (allowLegacyFallback) prefs[Keys.SMART_ELEMENT_RECOGNITION] else null

    return AppSettings(
      searchEngine = searchEngineRaw?.let { name ->
        SearchEngine.entries.firstOrNull { it.name == name }
      } ?: SearchEngine.DUCKDUCKGO,
      defaultUserAgentMode = defaultUaRaw?.let { name ->
        UserAgentMode.entries.firstOrNull { it.name == name }
      } ?: UserAgentMode.MOBILE,
      javaScriptEnabled = jsEnabled ?: true,
      httpsOnly = httpsOnly ?: true,
      themeMode = prefs[Keys.THEME_MODE]?.let { name ->
        ThemeMode.entries.firstOrNull { it.name == name }
      } ?: ThemeMode.SYSTEM,
      dynamicColorEnabled = prefs[Keys.DYNAMIC_COLOR] ?: false,
      maxTabsPerProfile = (maxTabs ?: 25).coerceIn(5, 50),
      maxLiveWebViewsPerProfile = (maxLiveWebViews ?: 4).coerceIn(2, 10),
      autoSuspendBackgroundTabs = autoSuspend ?: true,
      askBeforeRestoringSession = askRestore ?: true,
      smartElementRecognition = smartRecognition ?: true,
    )
  }

  override val settings: Flow<AppSettings> =
    context.uabSettingsDataStore.data.map { prefs ->
      decodeSettings(prefs, RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID)
    }

  override fun observeSettingsForProfile(profileId: String): Flow<AppSettings> =
    context.uabSettingsDataStore.data.map { prefs ->
      decodeSettings(prefs, profileId)
    }

  override suspend fun getSettingsForProfile(profileId: String): AppSettings =
    observeSettingsForProfile(profileId).first()

  override suspend fun setSearchEngine(engine: SearchEngine) {
    setSearchEngineForProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, engine)
  }

  override suspend fun setSearchEngineForProfile(profileId: String, engine: SearchEngine) {
    val key = sanitizeProfileKey(profileId)
    context.uabSettingsDataStore.edit {
      it[searchEngineKey(key)] = engine.name
      if (key == RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID) {
        it[Keys.SEARCH_ENGINE] = engine.name
      }
    }
  }

  override suspend fun setDefaultUserAgentMode(mode: UserAgentMode) {
    setDefaultUserAgentModeForProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, mode)
  }

  override suspend fun setDefaultUserAgentModeForProfile(profileId: String, mode: UserAgentMode) {
    val key = sanitizeProfileKey(profileId)
    context.uabSettingsDataStore.edit {
      it[defaultUaKey(key)] = mode.name
      if (key == RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID) {
        it[Keys.DEFAULT_UA_MODE] = mode.name
      }
    }
  }

  override suspend fun setJavaScriptEnabled(enabled: Boolean) {
    setJavaScriptEnabledForProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, enabled)
  }

  override suspend fun setJavaScriptEnabledForProfile(profileId: String, enabled: Boolean) {
    val key = sanitizeProfileKey(profileId)
    context.uabSettingsDataStore.edit {
      it[jsEnabledKey(key)] = enabled
      if (key == RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID) {
        it[Keys.JS_ENABLED] = enabled
      }
    }
  }

  override suspend fun setHttpsOnly(enabled: Boolean) {
    setHttpsOnlyForProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, enabled)
  }

  override suspend fun setHttpsOnlyForProfile(profileId: String, enabled: Boolean) {
    val key = sanitizeProfileKey(profileId)
    context.uabSettingsDataStore.edit {
      it[httpsOnlyKey(key)] = enabled
      if (key == RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID) {
        it[Keys.HTTPS_ONLY] = enabled
      }
    }
  }

  override suspend fun setThemeMode(mode: ThemeMode) {
    context.uabSettingsDataStore.edit { it[Keys.THEME_MODE] = mode.name }
  }

  override suspend fun setDynamicColorEnabled(enabled: Boolean) {
    context.uabSettingsDataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
  }

  override suspend fun setMaxTabsPerProfile(limit: Int) {
    setMaxTabsPerProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, limit)
  }

  override suspend fun setMaxTabsPerProfile(profileId: String, limit: Int) {
    val key = sanitizeProfileKey(profileId)
    val clamped = limit.coerceIn(5, 50)
    context.uabSettingsDataStore.edit {
      it[maxTabsKey(key)] = clamped
      if (key == RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID) {
        it[Keys.MAX_TABS_PER_PROFILE] = clamped
      }
    }
  }

  override suspend fun setMaxLiveWebViewsPerProfile(limit: Int) {
    setMaxLiveWebViewsPerProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, limit)
  }

  override suspend fun setMaxLiveWebViewsPerProfile(profileId: String, limit: Int) {
    val key = sanitizeProfileKey(profileId)
    val clamped = limit.coerceIn(2, 10)
    context.uabSettingsDataStore.edit {
      it[maxLiveWebViewsKey(key)] = clamped
      if (key == RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID) {
        it[Keys.MAX_LIVE_WEBVIEWS_PER_PROFILE] = clamped
      }
    }
  }

  override suspend fun setAutoSuspendBackgroundTabs(enabled: Boolean) {
    setAutoSuspendBackgroundTabs(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, enabled)
  }

  override suspend fun setAutoSuspendBackgroundTabs(profileId: String, enabled: Boolean) {
    val key = sanitizeProfileKey(profileId)
    context.uabSettingsDataStore.edit {
      it[autoSuspendKey(key)] = enabled
      if (key == RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID) {
        it[Keys.AUTO_SUSPEND_BACKGROUND_TABS] = enabled
      }
    }
  }

  override suspend fun setAskBeforeRestoringSession(enabled: Boolean) {
    setAskBeforeRestoringSession(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, enabled)
  }

  override suspend fun setAskBeforeRestoringSession(profileId: String, enabled: Boolean) {
    val key = sanitizeProfileKey(profileId)
    context.uabSettingsDataStore.edit {
      it[askRestoreKey(key)] = enabled
      if (key == RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID) {
        it[Keys.ASK_BEFORE_RESTORING_SESSION] = enabled
      }
    }
  }

  override suspend fun setSmartElementRecognition(enabled: Boolean) {
    setSmartElementRecognitionForProfile(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, enabled)
  }

  override suspend fun setSmartElementRecognitionForProfile(profileId: String, enabled: Boolean) {
    val key = sanitizeProfileKey(profileId)
    context.uabSettingsDataStore.edit {
      it[smartRecognitionKey(key)] = enabled
      if (key == RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID) {
        it[Keys.SMART_ELEMENT_RECOGNITION] = enabled
      }
    }
  }

  override suspend fun deleteSettingsForProfile(profileId: String) {
    val key = sanitizeProfileKey(profileId)
    if (key == RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID) return
    context.uabSettingsDataStore.edit {
      it.remove(searchEngineKey(key))
      it.remove(defaultUaKey(key))
      it.remove(jsEnabledKey(key))
      it.remove(httpsOnlyKey(key))
      it.remove(maxTabsKey(key))
      it.remove(maxLiveWebViewsKey(key))
      it.remove(autoSuspendKey(key))
      it.remove(askRestoreKey(key))
      it.remove(smartRecognitionKey(key))
    }
  }
}

interface ProfilePersistenceRepository {
  fun observeProfiles(): Flow<List<BrowserProfileEntity>>
  fun observeTabCountsByProfile(): Flow<Map<String, Int>>
  suspend fun ensureDefaultProfile(compatibilityStatus: String): BrowserProfileEntity
  suspend fun getAllProfiles(): List<BrowserProfileEntity>
  suspend fun getProfileById(profileId: String): BrowserProfileEntity?
  suspend fun getProfileByNumber(profileNumber: Int): BrowserProfileEntity? =
    getAllProfiles().firstOrNull { it.profileNumber == profileNumber }
  suspend fun getMaxProfileNumber(): Int =
    getAllProfiles().maxOfOrNull { it.profileNumber } ?: 0
  suspend fun getProfileByName(profileName: String): BrowserProfileEntity?
  suspend fun getProfileByKey(profileKey: String): BrowserProfileEntity?
  suspend fun getDefaultProfile(): BrowserProfileEntity?
  suspend fun getActiveProfile(): BrowserProfileEntity?
  suspend fun saveProfile(profile: BrowserProfileEntity)
  suspend fun activateProfile(profileId: String, lastUsedAt: Long, activeStatus: String, idleStatus: String)
  suspend fun updateAllCompatibilityStatuses(compatibilityStatus: String)
  suspend fun deleteProfileAndAssociatedData(profileId: String): Boolean
}

class RoomProfilePersistenceRepository(
  private val database: UabDatabase,
) : ProfilePersistenceRepository {
  override fun observeProfiles(): Flow<List<BrowserProfileEntity>> =
    database.browserProfileDao().observeProfiles()

  override fun observeTabCountsByProfile(): Flow<Map<String, Int>> =
    database.browserTabDao().observeTabCountsByProfile().map { list ->
      list.associate { it.profileId to it.tabCount }
    }

  override suspend fun ensureDefaultProfile(compatibilityStatus: String): BrowserProfileEntity {
    val profileDao = database.browserProfileDao()
    val existingDefault = profileDao.getDefaultProfile()
      ?: profileDao.getProfileById(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID)
    if (existingDefault != null) {
      val active = profileDao.getActiveProfile()
      if (active != null) return active
      profileDao.activateProfileState(
        activeProfileId = existingDefault.id,
        lastUsedAt = System.currentTimeMillis(),
        activeStatus = "ACTIVE",
        idleStatus = "IDLE",
      )
      return profileDao.getProfileById(existingDefault.id) ?: existingDefault
    }

    val now = System.currentTimeMillis()
    val defaultProfile = BrowserProfileEntity(
      id = RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID,
      profileName = "Default",
      profileKey = "Default",
      description = "Primary browser session",
      avatarColor = 0xFF00B4D8L,
      avatarIcon = "PERSON",
      userAgentMode = UserAgentMode.MOBILE.name,
      isDefault = true,
      isActive = true,
      createdAt = now,
      updatedAt = now,
      lastUsedAt = now,
      sessionStatus = "ACTIVE",
      compatibilityStatus = compatibilityStatus,
      profileNumber = 1,
    )
    profileDao.upsertProfile(defaultProfile)
    return defaultProfile
  }

  override suspend fun getAllProfiles(): List<BrowserProfileEntity> =
    database.browserProfileDao().getAllProfiles()

  override suspend fun getProfileById(profileId: String): BrowserProfileEntity? =
    database.browserProfileDao().getProfileById(profileId)

  override suspend fun getProfileByNumber(profileNumber: Int): BrowserProfileEntity? =
    database.browserProfileDao().getProfileByNumber(profileNumber)

  override suspend fun getMaxProfileNumber(): Int =
    database.browserProfileDao().getMaxProfileNumber() ?: 0

  override suspend fun getProfileByName(profileName: String): BrowserProfileEntity? =
    database.browserProfileDao().getProfileByName(profileName)

  override suspend fun getProfileByKey(profileKey: String): BrowserProfileEntity? =
    database.browserProfileDao().getProfileByKey(profileKey)

  override suspend fun getDefaultProfile(): BrowserProfileEntity? =
    database.browserProfileDao().getDefaultProfile()

  override suspend fun getActiveProfile(): BrowserProfileEntity? =
    database.browserProfileDao().getActiveProfile()

  override suspend fun saveProfile(profile: BrowserProfileEntity) =
    database.browserProfileDao().upsertProfile(profile)

  override suspend fun activateProfile(
    profileId: String,
    lastUsedAt: Long,
    activeStatus: String,
    idleStatus: String,
  ) {
    database.withTransaction {
      database.browserProfileDao().activateProfileState(
        activeProfileId = profileId,
        lastUsedAt = lastUsedAt,
        activeStatus = activeStatus,
        idleStatus = idleStatus,
      )
    }
  }

  override suspend fun updateAllCompatibilityStatuses(compatibilityStatus: String) {
    database.browserProfileDao().updateAllCompatibilityStatuses(compatibilityStatus)
  }

  override suspend fun deleteProfileAndAssociatedData(profileId: String): Boolean {
    return database.withTransaction {
      database.browserTabDao().deleteTabsForProfile(profileId)
      database.tabSessionDao().deleteTabGroupsForProfile(profileId)
      database.tabSessionDao().clearRecentlyClosedTabsForProfile(profileId)
      database.tabSessionDao().deleteSessionStateForProfile(profileId)
      // Universal app-wide bookmarks and automations (recordings, workflows, scripts,
      // extraction definitions, visual selectors, and execution history) are preserved across all profiles.
      database.browserHistoryDao().clearProfileHistory(profileId)
      database.browserFileDao().deleteDownloadsForProfile(profileId)
      database.browserFileDao().deleteSitePermissionsForProfile(profileId)
      // Universal app-wide automations (recordings, workflows, scripts, extraction definitions,
      // visual selectors, and execution history) are preserved across all profiles.
      database.extractionDao().deleteVariablesForProfile(profileId)
      database.browserProfileDao().deleteNonDefaultProfile(profileId) > 0
    }
  }
}

interface BrowserPersistenceRepository {
  suspend fun ensureDefaultProfile(): BrowserProfileEntity
  fun observeAllTabs(): Flow<List<BrowserTabEntity>> = emptyFlow()
  fun observeTabs(profileId: String): Flow<List<BrowserTabEntity>>
  suspend fun getTabs(profileId: String): List<BrowserTabEntity>
  suspend fun saveTab(tab: BrowserTabEntity)
  suspend fun saveTabs(tabs: List<BrowserTabEntity>)
  suspend fun replaceTabsForProfile(profileId: String, tabs: List<BrowserTabEntity>) {
    saveTabs(tabs)
  }
  suspend fun deleteTab(tabId: String)
  suspend fun setActiveTab(profileId: String, activeTabId: String)
  fun observeAllBookmarks(): Flow<List<BookmarkEntity>> = observeBookmarks(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID)
  fun observeBookmarks(profileId: String): Flow<List<BookmarkEntity>>
  suspend fun saveBookmark(bookmark: BookmarkEntity)
  suspend fun deleteBookmark(bookmarkId: String)
  fun observeHistory(profileId: String): Flow<List<BrowserHistoryEntity>>
  suspend fun getLatestHistoryEntry(profileId: String): BrowserHistoryEntity? = null
  suspend fun recordHistory(entry: BrowserHistoryEntity)
  suspend fun updateHistoryEntry(profileId: String, entryId: Long, title: String, visitedAtMillis: Long) {}
  suspend fun deleteHistoryEntry(profileId: String, entryId: Long) {}
  suspend fun clearHistory(profileId: String)
  fun observeTabGroups(profileId: String): Flow<List<TabGroupEntity>> = emptyFlow()
  suspend fun getTabGroups(profileId: String): List<TabGroupEntity> = emptyList()
  suspend fun saveTabGroup(group: TabGroupEntity) {}
  suspend fun deleteTabGroup(profileId: String, groupId: String) {}
  fun observeRecentlyClosedTabs(profileId: String, limit: Int = 25): Flow<List<RecentlyClosedTabEntity>> = emptyFlow()
  suspend fun getRecentlyClosedTabs(profileId: String, limit: Int = 25): List<RecentlyClosedTabEntity> = emptyList()
  suspend fun getRecentlyClosedTab(profileId: String, closedId: String): RecentlyClosedTabEntity? = null
  suspend fun saveRecentlyClosedTab(entry: RecentlyClosedTabEntity, maxEntries: Int = 25) {}
  suspend fun deleteRecentlyClosedTab(profileId: String, closedId: String) {}
  suspend fun clearRecentlyClosedTabs(profileId: String) {}
  suspend fun getSessionState(profileId: String): BrowserSessionStateEntity? = null
  suspend fun saveSessionState(state: BrowserSessionStateEntity) {}
}

class RoomBrowserPersistenceRepository(
  private val database: UabDatabase,
) : BrowserPersistenceRepository {
  companion object {
    const val DEFAULT_PROFILE_ID = "default_profile"
  }

  override suspend fun ensureDefaultProfile(): BrowserProfileEntity {
    val profileDao = database.browserProfileDao()
    val active = profileDao.getActiveProfile()
    if (active != null) return active
    val existingDefault = profileDao.getDefaultProfile()
      ?: profileDao.getProfileById(DEFAULT_PROFILE_ID)
    if (existingDefault != null) {
      profileDao.activateProfileState(
        activeProfileId = existingDefault.id,
        lastUsedAt = System.currentTimeMillis(),
        activeStatus = "ACTIVE",
        idleStatus = "IDLE",
      )
      return profileDao.getProfileById(existingDefault.id) ?: existingDefault
    }
    val now = System.currentTimeMillis()
    val defaultProfile =
      BrowserProfileEntity(
        id = DEFAULT_PROFILE_ID,
        profileName = "Default",
        profileKey = "Default",
        description = "Primary browser session",
        avatarColor = 0xFF00B4D8L,
        avatarIcon = "PERSON",
        userAgentMode = UserAgentMode.MOBILE.name,
        isDefault = true,
        isActive = true,
        createdAt = now,
        updatedAt = now,
        lastUsedAt = now,
        sessionStatus = "ACTIVE",
        compatibilityStatus = "UNKNOWN",
        profileNumber = 1,
      )
    database.browserProfileDao().upsertProfile(defaultProfile)
    return defaultProfile
  }

  override fun observeAllTabs(): Flow<List<BrowserTabEntity>> =
    database.browserTabDao().observeAllTabs()

  override fun observeTabs(profileId: String): Flow<List<BrowserTabEntity>> =
    database.browserTabDao().observeTabsForProfile(profileId)

  override suspend fun getTabs(profileId: String): List<BrowserTabEntity> =
    database.browserTabDao().getTabsForProfile(profileId)

  override suspend fun saveTab(tab: BrowserTabEntity) =
    database.browserTabDao().upsertTab(tab)

  override suspend fun saveTabs(tabs: List<BrowserTabEntity>) =
    database.browserTabDao().upsertTabs(tabs)

  override suspend fun replaceTabsForProfile(profileId: String, tabs: List<BrowserTabEntity>) {
    database.withTransaction {
      database.browserTabDao().deleteTabsForProfile(profileId)
      if (tabs.isNotEmpty()) {
        database.browserTabDao().upsertTabs(tabs)
      }
    }
  }

  override suspend fun deleteTab(tabId: String) =
    database.browserTabDao().deleteTabById(tabId)

  override suspend fun setActiveTab(profileId: String, activeTabId: String) =
    database.browserTabDao().setActiveTab(profileId, activeTabId)

  override fun observeAllBookmarks(): Flow<List<BookmarkEntity>> =
    database.bookmarkDao().observeAllBookmarks()

  override fun observeBookmarks(profileId: String): Flow<List<BookmarkEntity>> =
    database.bookmarkDao().observeBookmarks(profileId)

  override suspend fun saveBookmark(bookmark: BookmarkEntity) =
    database.bookmarkDao().upsertBookmark(bookmark)

  override suspend fun deleteBookmark(bookmarkId: String) =
    database.bookmarkDao().deleteBookmark(bookmarkId)

  override fun observeHistory(profileId: String): Flow<List<BrowserHistoryEntity>> =
    database.browserHistoryDao().observeHistory(profileId)

  override suspend fun getLatestHistoryEntry(profileId: String): BrowserHistoryEntity? =
    database.browserHistoryDao().getLatestEntry(profileId)

  override suspend fun recordHistory(entry: BrowserHistoryEntity) =
    database.browserHistoryDao().insertEntry(entry)

  override suspend fun updateHistoryEntry(
    profileId: String,
    entryId: Long,
    title: String,
    visitedAtMillis: Long,
  ) = database.browserHistoryDao().updateEntry(profileId, entryId, title, visitedAtMillis)

  override suspend fun deleteHistoryEntry(profileId: String, entryId: Long) =
    database.browserHistoryDao().deleteEntry(profileId, entryId)

  override suspend fun clearHistory(profileId: String) =
    database.browserHistoryDao().clearProfileHistory(profileId)

  override fun observeTabGroups(profileId: String): Flow<List<TabGroupEntity>> =
    database.tabSessionDao().observeTabGroupsForProfile(profileId)

  override suspend fun getTabGroups(profileId: String): List<TabGroupEntity> =
    database.tabSessionDao().getTabGroupsForProfile(profileId)

  override suspend fun saveTabGroup(group: TabGroupEntity) =
    database.tabSessionDao().upsertTabGroup(group)

  override suspend fun deleteTabGroup(profileId: String, groupId: String) {
    database.withTransaction {
      database.browserTabDao().clearGroupAssignment(profileId, groupId)
      database.tabSessionDao().deleteTabGroup(profileId, groupId)
    }
  }

  override fun observeRecentlyClosedTabs(profileId: String, limit: Int): Flow<List<RecentlyClosedTabEntity>> =
    database.tabSessionDao().observeRecentlyClosedTabsForProfile(profileId, limit)

  override suspend fun getRecentlyClosedTabs(profileId: String, limit: Int): List<RecentlyClosedTabEntity> =
    database.tabSessionDao().getRecentlyClosedTabsForProfile(profileId, limit)

  override suspend fun getRecentlyClosedTab(profileId: String, closedId: String): RecentlyClosedTabEntity? =
    database.tabSessionDao().getRecentlyClosedTab(profileId, closedId)

  override suspend fun saveRecentlyClosedTab(entry: RecentlyClosedTabEntity, maxEntries: Int) {
    database.withTransaction {
      val dao = database.tabSessionDao()
      dao.upsertRecentlyClosedTab(entry)
      dao.trimRecentlyClosedTabs(entry.profileId, maxEntries = maxEntries.coerceIn(1, 100))
    }
  }

  override suspend fun deleteRecentlyClosedTab(profileId: String, closedId: String) =
    database.tabSessionDao().deleteRecentlyClosedTab(profileId, closedId)

  override suspend fun clearRecentlyClosedTabs(profileId: String) =
    database.tabSessionDao().clearRecentlyClosedTabsForProfile(profileId)

  override suspend fun getSessionState(profileId: String): BrowserSessionStateEntity? =
    database.tabSessionDao().getSessionState(profileId)

  override suspend fun saveSessionState(state: BrowserSessionStateEntity) =
    database.tabSessionDao().upsertSessionState(state)
}

interface RecordingPersistenceRepository {
  fun observeAllSessions(): Flow<List<RecordingSessionEntity>>
  fun observeSessionsForProfile(profileId: String): Flow<List<RecordingSessionEntity>>
  fun observeSession(recordingId: String): Flow<RecordingSessionEntity?>
  fun observeActions(recordingId: String): Flow<List<RecordedActionEntity>>
  suspend fun getSession(recordingId: String): RecordingSessionEntity?
  suspend fun getActions(recordingId: String): List<RecordedActionEntity>
  suspend fun saveSessionWithActions(session: RecordingSessionEntity, actions: List<RecordedActionEntity>)
  suspend fun replaceActions(recordingId: String, actions: List<RecordedActionEntity>, updatedAtMillis: Long)
  suspend fun updateSessionMetadata(recordingId: String, name: String, description: String, updatedAtMillis: Long)
  suspend fun updateSessionStartUrl(recordingId: String, startUrl: String, updatedAtMillis: Long) {
    val existing = getSession(recordingId) ?: return
    val actions = getActions(recordingId)
    saveSessionWithActions(existing.copy(startUrl = startUrl, updatedAtMillis = updatedAtMillis), actions)
  }
  suspend fun deleteSession(recordingId: String)
  suspend fun deleteSessionsForProfile(profileId: String)
}

class RoomRecordingPersistenceRepository(
  private val database: UabDatabase,
) : RecordingPersistenceRepository {
  override fun observeAllSessions(): Flow<List<RecordingSessionEntity>> =
    database.recordingDao().observeAllSessions()

  override fun observeSessionsForProfile(profileId: String): Flow<List<RecordingSessionEntity>> =
    database.recordingDao().observeSessionsForProfile(profileId)

  override fun observeSession(recordingId: String): Flow<RecordingSessionEntity?> =
    database.recordingDao().observeSessionById(recordingId)

  override fun observeActions(recordingId: String): Flow<List<RecordedActionEntity>> =
    database.recordingDao().observeActionsForRecording(recordingId)

  override suspend fun getSession(recordingId: String): RecordingSessionEntity? =
    database.recordingDao().getSessionById(recordingId)

  override suspend fun getActions(recordingId: String): List<RecordedActionEntity> =
    database.recordingDao().getActionsForRecording(recordingId)

  override suspend fun saveSessionWithActions(
    session: RecordingSessionEntity,
    actions: List<RecordedActionEntity>,
  ) {
    val reindexed = actions.mapIndexed { index, entity ->
      entity.copy(recordingId = session.id, sequenceNumber = index + 1)
    }
    database.withTransaction {
      val dao = database.recordingDao()
      dao.upsertSession(session.copy(actionCount = reindexed.size))
      dao.deleteActionsForRecording(session.id)
      if (reindexed.isNotEmpty()) {
        dao.upsertActions(reindexed)
      }
    }
  }

  override suspend fun replaceActions(
    recordingId: String,
    actions: List<RecordedActionEntity>,
    updatedAtMillis: Long,
  ) {
    val reindexed = actions.mapIndexed { index, entity ->
      entity.copy(recordingId = recordingId, sequenceNumber = index + 1)
    }
    database.withTransaction {
      val dao = database.recordingDao()
      dao.deleteActionsForRecording(recordingId)
      if (reindexed.isNotEmpty()) {
        dao.upsertActions(reindexed)
      }
      dao.updateSessionActionCount(
        recordingId = recordingId,
        actionCount = reindexed.size,
        updatedAtMillis = updatedAtMillis,
      )
    }
  }

  override suspend fun updateSessionMetadata(
    recordingId: String,
    name: String,
    description: String,
    updatedAtMillis: Long,
  ) {
    database.recordingDao().updateSessionMetadata(
      recordingId = recordingId,
      name = name,
      description = description,
      updatedAtMillis = updatedAtMillis,
    )
  }

  override suspend fun updateSessionStartUrl(
    recordingId: String,
    startUrl: String,
    updatedAtMillis: Long,
  ) {
    database.recordingDao().updateSessionStartUrl(
      recordingId = recordingId,
      startUrl = startUrl,
      updatedAtMillis = updatedAtMillis,
    )
  }

  override suspend fun deleteSession(recordingId: String) {
    database.recordingDao().deleteSessionById(recordingId)
  }

  override suspend fun deleteSessionsForProfile(profileId: String) {
    database.recordingDao().deleteSessionsForProfile(profileId)
  }
}

interface AutomationExecutionPersistenceRepository {
  fun observeAllExecutions(limit: Int = 100): Flow<List<AutomationExecutionSessionEntity>>
  fun observeExecutionsForRecording(recordingId: String, limit: Int = 50): Flow<List<AutomationExecutionSessionEntity>>
  fun observeExecutionsForProfile(profileId: String, limit: Int = 100): Flow<List<AutomationExecutionSessionEntity>>
  fun observeExecution(executionId: String): Flow<AutomationExecutionSessionEntity?>
  fun observeActionResults(executionId: String): Flow<List<AutomationActionResultEntity>>
  fun observeDiagnosticEvents(executionId: String, limit: Int = 500): Flow<List<AutomationDiagnosticEventEntity>>
  suspend fun getExecution(executionId: String): AutomationExecutionSessionEntity?
  suspend fun getActionResults(executionId: String): List<AutomationActionResultEntity>
  suspend fun getDiagnosticEvents(executionId: String, limit: Int = 500): List<AutomationDiagnosticEventEntity>
  suspend fun upsertExecutionWithResults(
    session: AutomationExecutionSessionEntity,
    results: List<AutomationActionResultEntity>,
  )
  suspend fun upsertExecution(session: AutomationExecutionSessionEntity)
  suspend fun upsertActionResult(result: AutomationActionResultEntity)
  suspend fun appendDiagnosticEvent(event: AutomationDiagnosticEventEntity)
  suspend fun deleteExecution(executionId: String)
  suspend fun deleteExecutionsForProfile(profileId: String)
}

class RoomAutomationExecutionPersistenceRepository(
  private val database: UabDatabase,
) : AutomationExecutionPersistenceRepository {
  override fun observeAllExecutions(limit: Int): Flow<List<AutomationExecutionSessionEntity>> =
    database.automationExecutionDao().observeAllExecutions(limit)

  override fun observeExecutionsForRecording(recordingId: String, limit: Int): Flow<List<AutomationExecutionSessionEntity>> =
    database.automationExecutionDao().observeExecutionsForRecording(recordingId, limit)

  override fun observeExecutionsForProfile(profileId: String, limit: Int): Flow<List<AutomationExecutionSessionEntity>> =
    database.automationExecutionDao().observeExecutionsForProfile(profileId, limit)

  override fun observeExecution(executionId: String): Flow<AutomationExecutionSessionEntity?> =
    database.automationExecutionDao().observeExecutionById(executionId)

  override fun observeActionResults(executionId: String): Flow<List<AutomationActionResultEntity>> =
    database.automationExecutionDao().observeActionResults(executionId)

  override fun observeDiagnosticEvents(executionId: String, limit: Int): Flow<List<AutomationDiagnosticEventEntity>> =
    database.automationExecutionDao().observeDiagnosticEvents(executionId, limit)

  override suspend fun getExecution(executionId: String): AutomationExecutionSessionEntity? =
    database.automationExecutionDao().getExecutionById(executionId)

  override suspend fun getActionResults(executionId: String): List<AutomationActionResultEntity> =
    database.automationExecutionDao().getActionResults(executionId)

  override suspend fun getDiagnosticEvents(executionId: String, limit: Int): List<AutomationDiagnosticEventEntity> =
    database.automationExecutionDao().getDiagnosticEvents(executionId, limit)

  override suspend fun upsertExecutionWithResults(
    session: AutomationExecutionSessionEntity,
    results: List<AutomationActionResultEntity>,
  ) {
    database.withTransaction {
      val dao = database.automationExecutionDao()
      dao.upsertExecution(session)
      if (results.isNotEmpty()) {
        dao.upsertActionResults(results)
      }
      dao.trimOldSessions(maxSessions = 100)
    }
  }

  override suspend fun upsertExecution(session: AutomationExecutionSessionEntity) {
    database.withTransaction {
      val dao = database.automationExecutionDao()
      dao.upsertExecution(session)
      dao.trimOldSessions(maxSessions = 100)
    }
  }

  override suspend fun upsertActionResult(result: AutomationActionResultEntity) {
    database.automationExecutionDao().upsertActionResult(result)
  }

  override suspend fun appendDiagnosticEvent(event: AutomationDiagnosticEventEntity) {
    database.withTransaction {
      val dao = database.automationExecutionDao()
      dao.insertDiagnosticEvent(event)
      dao.trimDiagnosticEvents(event.executionId, maxEntries = 400)
    }
  }

  override suspend fun deleteExecution(executionId: String) {
    database.automationExecutionDao().deleteExecutionById(executionId)
  }

  override suspend fun deleteExecutionsForProfile(profileId: String) {
    database.automationExecutionDao().deleteExecutionsForProfile(profileId)
  }
}

