package com.uab.browser

import android.graphics.Bitmap
import com.uab.core.UrlNormalizer
import com.uab.core.UserAgentMode
import com.uab.profiles.ProfileSwitchGuard
import com.uab.recorder.RecordingSessionManager
import com.uab.storage.entities.RecentlyClosedTabEntity
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Classifies whether a tab contains sensitive page content that must NEVER be captured into
 * in-memory preview thumbnails or session restore previews.
 */
object TabSensitivityClassifier {
  private val SENSITIVE_PATH_OR_QUERY_KEYWORDS = listOf(
    "login", "signin", "sign-in", "log-in", "auth", "oauth", "sso", "saml",
    "password", "passwd", "reset-password", "forgot-password", "credentials",
    "checkout", "payment", "pay", "billing", "card", "creditcard", "cvv", "cvc",
    "bank", "banking", "wallet", "vault", "seed", "recovery",
    "2fa", "mfa", "otp", "totp", "verify-code", "token", "secret", "apikey",
    "account/security", "private",
  )

  fun evaluateSensitivityReason(
    tab: BrowserTabState,
    isPageFormDirty: Boolean = false,
  ): String? {
    if (tab.isHomePage || tab.isSuspended || tab.error != null) return null
    if (isPageFormDirty) {
      return "Thumbnail hidden while page has active or sensitive form edits."
    }
    val rawUrl = tab.url.trim()
    if (rawUrl.isBlank()) return null

    val scheme = rawUrl.substringBefore(':', "").lowercase(Locale.ROOT)
    if (scheme != "http" && scheme != "https") {
      return "Thumbnail hidden for non-HTTP(S) scheme."
    }

    val lowerUrl = rawUrl.lowercase(Locale.ROOT)
    val lowerTitle = tab.title.lowercase(Locale.ROOT)
    val matchedKeyword = SENSITIVE_PATH_OR_QUERY_KEYWORDS.firstOrNull { keyword ->
      lowerUrl.contains(keyword) ||
        (keyword in listOf("login", "sign-in", "password", "checkout", "payment", "banking", "2fa") &&
          lowerTitle.contains(keyword))
    }
    if (matchedKeyword != null) {
      return "Thumbnail redacted on sensitive page ($matchedKeyword)."
    }

    val uri = runCatching { URI(rawUrl) }.getOrNull()
    if (uri != null && !uri.rawUserInfo.isNullOrBlank()) {
      return "Thumbnail hidden because URL contains user credentials."
    }
    return null
  }
}

/**
 * Bounded in-memory LRU thumbnail cache strictly scoped by `(profileId, tabId)`.
 * Thumbnails are never written to disk and are automatically cleared on tab closure,
 * suspension, profile switch, sensitive navigation, or memory pressure.
 */
class SafeTabThumbnailStore(
  private val maxEntries: Int = 16,
  private val clock: () -> Long = { System.currentTimeMillis() },
) {
  private val entries = ConcurrentHashMap<String, TabThumbnailEntry>()

  private fun key(profileId: String, tabId: String): String = "$profileId::$tabId"

  fun get(profileId: String, tabId: String): TabThumbnailEntry? =
    entries[key(profileId, tabId)]?.takeIf { it.profileId == profileId && it.tabId == tabId }

  fun snapshotForProfile(profileId: String): Map<String, TabThumbnailEntry> =
    entries.values
      .filter { it.profileId == profileId }
      .associateBy { it.tabId }

  fun putAvailable(profileId: String, tabId: String, bitmap: Bitmap) {
    val entry = TabThumbnailEntry(
      tabId = tabId,
      profileId = profileId,
      status = TabThumbnailStatus.AVAILABLE,
      bitmap = bitmap,
      capturedAtMillis = clock(),
    )
    entries[key(profileId, tabId)] = entry
    trimToMaxCapacity(keepTabId = tabId)
  }

  fun markSensitive(profileId: String, tabId: String, reason: String) {
    entries[key(profileId, tabId)] = TabThumbnailEntry(
      tabId = tabId,
      profileId = profileId,
      status = TabThumbnailStatus.SENSITIVE_REDACTED,
      bitmap = null,
      capturedAtMillis = clock(),
      redactionReason = reason,
    )
  }

  fun invalidateTab(profileId: String, tabId: String) {
    entries.remove(key(profileId, tabId))
  }

  fun clearProfile(profileId: String) {
    val keysToRemove = entries.entries
      .filter { it.value.profileId == profileId }
      .map { it.key }
    keysToRemove.forEach { entries.remove(it) }
  }

  fun trimForMemoryPressure(level: MemoryPressureLevel, activeTabId: String?, protectedTabIds: Set<String>) {
    when (level) {
      MemoryPressureLevel.CRITICAL -> {
        val keep = buildSet {
          if (activeTabId != null) add(activeTabId)
          addAll(protectedTabIds)
        }
        entries.entries.removeIf { it.value.tabId !in keep }
      }
      MemoryPressureLevel.LOW -> trimToMaxCapacity(keepTabId = activeTabId, targetCap = 6)
      MemoryPressureLevel.MODERATE -> trimToMaxCapacity(keepTabId = activeTabId, targetCap = maxEntries)
    }
  }

  private fun trimToMaxCapacity(keepTabId: String?, targetCap: Int = maxEntries) {
    val safeCap = targetCap.coerceAtLeast(1)
    while (entries.size > safeCap) {
      val candidate = entries.entries
        .filter { it.value.tabId != keepTabId }
        .minByOrNull { it.value.capturedAtMillis }
        ?: break
      entries.remove(candidate.key)
    }
  }
}

/**
 * Evaluates active automation, recording, visual selection, form edits, and Milestone 12 file/dialog
 * callbacks so active tabs are never silently suspended or destroyed by background limits.
 */
class TabProtectionEvaluator(
  private val switchGuard: ProfileSwitchGuard,
  private val recordingSessionManager: RecordingSessionManager? = null,
  private val fileUploadCoordinator: BrowserFileUploadCoordinator? = null,
  private val downloadCoordinator: BrowserDownloadCoordinator? = null,
  private val permissionCoordinator: BrowserPermissionCoordinator? = null,
  private val dialogCoordinator: BrowserDialogCoordinator? = null,
  private val visualSelectionActiveProvider: () -> Boolean = { false },
) {
  fun evaluate(
    tab: BrowserTabState,
    activeTabId: String?,
  ): TabProtectionStatus {
    val reasons = mutableListOf<String>()
    val isActiveTab = tab.id == activeTabId

    if (isActiveTab && switchGuard.isAutomationRunning()) {
      reasons += switchGuard.activeOperationReason() ?: "Active automation is running on this tab."
    }

    val recSnap = recordingSessionManager?.recordingSnapshot?.value
    if (recSnap != null &&
      recSnap.status.isActiveCapture() &&
      recSnap.profileId == tab.profileId &&
      recSnap.tabId == tab.id
    ) {
      reasons += "Active interaction recording session (${recSnap.recordingName.ifBlank { recSnap.status.displayName }})."
    }

    if (isActiveTab && visualSelectionActiveProvider()) {
      reasons += "Visual element selection is active on this tab."
    }

    if (fileUploadCoordinator?.hasPendingForTab(tab.profileId, tab.id) == true) {
      reasons += "Pending file upload chooser is waiting on this tab."
    }

    if (downloadCoordinator?.hasActiveOrPendingForTab(tab.profileId, tab.id) == true) {
      reasons += "Active or pending download belongs to this tab."
    }

    if (permissionCoordinator?.hasPendingForTab(tab.profileId, tab.id) == true) {
      reasons += "Pending website permission prompt is active on this tab."
    }

    if (dialogCoordinator?.hasPendingForTab(tab.profileId, tab.id) == true) {
      reasons += "Pending JavaScript dialog is waiting on this tab."
    }

    if (isActiveTab && switchGuard.hasUnsavedFormChanges()) {
      reasons += "Tab may contain unsaved form edits."
    }

    val distinct = reasons.distinct()
    return TabProtectionStatus(
      isProtected = distinct.isNotEmpty(),
      reasons = distinct,
      requiresCloseConfirmation = distinct.isNotEmpty(),
    )
  }
}

/**
 * Sanitizes URLs and ordering for session persistence & recently closed tab history.
 * Never retains query auth tokens, credentials, cookies, or non-HTTP(S) schemes.
 */
object TabSessionSanitizer {
  const val MAX_RECENTLY_CLOSED_TABS = 25

  fun sanitizeUrlForHistory(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isBlank() || trimmed == UrlNormalizer.INTERNAL_HOME_URL) {
      return UrlNormalizer.INTERNAL_HOME_URL
    }
    return BrowserFileSecurityPolicy.sanitizeUrlForStorage(trimmed)
      .ifBlank { UrlNormalizer.INTERNAL_HOME_URL }
  }

  fun validateRestorableUrl(sanitizedOrRawUrl: String): String {
    val trimmed = sanitizedOrRawUrl.trim()
    if (trimmed.isBlank() || trimmed == UrlNormalizer.INTERNAL_HOME_URL) {
      return UrlNormalizer.INTERNAL_HOME_URL
    }
    val lower = trimmed.lowercase(Locale.ROOT)
    return if (lower.startsWith("https://") || lower.startsWith("http://")) {
      trimmed
    } else {
      UrlNormalizer.INTERNAL_HOME_URL
    }
  }

  fun toRecentlyClosedEntity(
    tab: BrowserTabState,
    group: TabGroup?,
    closedAtMillis: Long,
  ): RecentlyClosedTabEntity = RecentlyClosedTabEntity(
    id = "closed_${UUID.randomUUID()}",
    profileId = tab.profileId,
    originalTabId = tab.id,
    title = tab.title.ifBlank { UrlNormalizer.extractHost(tab.url) },
    sanitizedUrl = sanitizeUrlForHistory(tab.url),
    userAgentMode = tab.userAgentMode.name,
    groupId = group?.id ?: tab.groupId,
    groupName = group?.name,
    groupColorArgb = group?.colorArgb,
    wasPinned = tab.isPinned,
    closedAtMillis = closedAtMillis,
  )

  fun orderTabsRespectingPins(tabs: List<BrowserTabState>): List<BrowserTabState> {
    if (tabs.size <= 1) return tabs
    val pinned = tabs.filter { it.isPinned }
    val unpinned = tabs.filterNot { it.isPinned }
    return pinned + unpinned
  }
}
