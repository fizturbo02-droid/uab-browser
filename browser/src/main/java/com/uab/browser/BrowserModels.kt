package com.uab.browser

import android.graphics.Bitmap
import com.uab.core.UrlNormalizer
import com.uab.core.UserAgentMode
import com.uab.profiles.ProfileKeySanitizer
import com.uab.storage.entities.RecentlyClosedTabEntity
import com.uab.storage.entities.TabGroupEntity

data class BrowserErrorInfo(
  val errorCode: Int,
  val description: String,
  val failingUrl: String,
)

data class TabProtectionStatus(
  val isProtected: Boolean = false,
  val reasons: List<String> = emptyList(),
  val requiresCloseConfirmation: Boolean = false,
) {
  val primaryReason: String?
    get() = reasons.firstOrNull()
}

data class BrowserTabState(
  val id: String,
  val profileId: String,
  val profileKey: String = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY,
  val title: String,
  val url: String,
  val isLoading: Boolean = false,
  val progress: Int = 0,
  val canGoBack: Boolean = false,
  val canGoForward: Boolean = false,
  val userAgentMode: UserAgentMode = UserAgentMode.MOBILE,
  val updatedAtMillis: Long = System.currentTimeMillis(),
  val error: BrowserErrorInfo? = null,
  val groupId: String? = null,
  val isPinned: Boolean = false,
  val isSuspended: Boolean = false,
  val lastActivatedAtMillis: Long = updatedAtMillis,
  val protectionStatus: TabProtectionStatus = TabProtectionStatus(),
) {
  val isHomePage: Boolean
    get() = url == UrlNormalizer.INTERNAL_HOME_URL
}

data class TabGroup(
  val id: String,
  val profileId: String,
  val name: String,
  val colorArgb: Long = TabGroupPalette.DEFAULT_COLOR_ARGB,
  val isCollapsed: Boolean = false,
  val orderIndex: Int = 0,
  val createdAtMillis: Long = 0L,
  val updatedAtMillis: Long = 0L,
) {
  fun toEntity(): TabGroupEntity = TabGroupEntity(
    id = id,
    profileId = profileId,
    name = name,
    colorArgb = colorArgb,
    isCollapsed = isCollapsed,
    orderIndex = orderIndex,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
  )

  companion object {
    fun fromEntity(entity: TabGroupEntity): TabGroup = TabGroup(
      id = entity.id,
      profileId = entity.profileId,
      name = entity.name,
      colorArgb = entity.colorArgb,
      isCollapsed = entity.isCollapsed,
      orderIndex = entity.orderIndex,
      createdAtMillis = entity.createdAtMillis,
      updatedAtMillis = entity.updatedAtMillis,
    )
  }
}

object TabGroupPalette {
  const val DEFAULT_COLOR_ARGB: Long = 0xFF2563EBL

  val colors: List<Long> = listOf(
    0xFF2563EBL, // Cobalt Blue
    0xFF0D9488L, // Teal
    0xFF7C3AEDL, // Violet
    0xFFD97706L, // Amber
    0xFFDC2626L, // Crimson
    0xFF16A34AL, // Emerald
  )
}

data class RecentlyClosedTab(
  val id: String,
  val profileId: String,
  val originalTabId: String,
  val title: String,
  val sanitizedUrl: String,
  val userAgentMode: UserAgentMode = UserAgentMode.MOBILE,
  val groupId: String? = null,
  val groupName: String? = null,
  val groupColorArgb: Long? = null,
  val wasPinned: Boolean = false,
  val closedAtMillis: Long = 0L,
) {
  fun toEntity(): RecentlyClosedTabEntity = RecentlyClosedTabEntity(
    id = id,
    profileId = profileId,
    originalTabId = originalTabId,
    title = title,
    sanitizedUrl = sanitizedUrl,
    userAgentMode = userAgentMode.name,
    groupId = groupId,
    groupName = groupName,
    groupColorArgb = groupColorArgb,
    wasPinned = wasPinned,
    closedAtMillis = closedAtMillis,
  )

  companion object {
    fun fromEntity(entity: RecentlyClosedTabEntity): RecentlyClosedTab = RecentlyClosedTab(
      id = entity.id,
      profileId = entity.profileId,
      originalTabId = entity.originalTabId,
      title = entity.title,
      sanitizedUrl = entity.sanitizedUrl,
      userAgentMode = UserAgentMode.entries.firstOrNull { it.name == entity.userAgentMode }
        ?: UserAgentMode.MOBILE,
      groupId = entity.groupId,
      groupName = entity.groupName,
      groupColorArgb = entity.groupColorArgb,
      wasPinned = entity.wasPinned,
      closedAtMillis = entity.closedAtMillis,
    )
  }
}

data class SessionRestorePrompt(
  val profileId: String,
  val profileName: String,
  val tabCount: Int,
  val lastSavedAtMillis: Long,
  val previewTitles: List<String> = emptyList(),
)

enum class TabFilterMode(val displayName: String) {
  ALL("All"),
  PINNED("Pinned"),
  GROUPED("Grouped"),
  SLEEPING("Sleeping"),
}

data class TabFilterQuery(
  val searchQuery: String = "",
  val filterMode: TabFilterMode = TabFilterMode.ALL,
  val selectedGroupId: String? = null,
)

enum class TabThumbnailStatus {
  NONE,
  AVAILABLE,
  SENSITIVE_REDACTED,
}

data class TabThumbnailEntry(
  val tabId: String,
  val profileId: String,
  val status: TabThumbnailStatus = TabThumbnailStatus.NONE,
  val bitmap: Bitmap? = null,
  val capturedAtMillis: Long = 0L,
  val redactionReason: String? = null,
)

enum class MemoryPressureLevel {
  MODERATE,
  LOW,
  CRITICAL,
}

data class PendingCloseTabConfirmation(
  val tab: BrowserTabState,
  val protection: TabProtectionStatus,
)

sealed interface BrowserCommand {
  data class LoadUrl(val tabId: String, val url: String) : BrowserCommand
  data class GoBack(val tabId: String) : BrowserCommand
  data class GoForward(val tabId: String) : BrowserCommand
  data class Reload(val tabId: String) : BrowserCommand
  data class StopLoading(val tabId: String) : BrowserCommand
  data class ApplyUserAgent(val tabId: String, val mode: UserAgentMode, val reloadPage: Boolean) : BrowserCommand
  data class DestroyTab(val tabId: String) : BrowserCommand
  data class SuspendTab(val profileId: String, val tabId: String) : BrowserCommand
  data class PauseProfileWebViews(val profileId: String) : BrowserCommand
  data class DestroyProfileWebViews(val profileId: String) : BrowserCommand
  data class TrimMemory(
    val level: MemoryPressureLevel,
    val protectedTabIds: Set<String>,
    val activeTabId: String?,
    val maxLiveWebViews: Int,
  ) : BrowserCommand
}

data class QuickLaunchSite(
  val title: String,
  val url: String,
  val subtitle: String,
)

object DefaultQuickLaunchSites {
  val items: List<QuickLaunchSite> = listOf(
    QuickLaunchSite(
      title = "Google",
      url = "https://www.google.com/",
      subtitle = "Search the web",
    ),
    QuickLaunchSite(
      title = "Google Flow",
      url = "https://flow.google.com/",
      subtitle = "Google Flow workspace",
    ),
    QuickLaunchSite(
      title = "AI Studio Apps",
      url = "https://aistudio.google.com/apps",
      subtitle = "Apps dashboard",
    ),
  )
}
