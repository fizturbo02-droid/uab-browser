package com.uab.profiles

import android.content.Context
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.uab.core.AppResult
import com.uab.core.UserAgentMode
import com.uab.core.WebKitCapabilityReport
import kotlinx.coroutines.flow.StateFlow

enum class ProfileSessionStatus {
  IDLE,
  ACTIVE,
  RESTORING,
  PAUSED,
  ERROR,
}

enum class ProfileCompatibilityState {
  ISOLATED_SUPPORTED,
  SINGLE_PROFILE_FALLBACK,
  UNKNOWN,
}

enum class ProfileAvatarIcon(val displayName: String) {
  PERSON("Person"),
  WORK("Work"),
  SHIELD("Privacy"),
  BOLT("Automation"),
  LAB("Testing"),
  GLOBE("Global"),
}

object ProfileAvatarPalette {
  val colors: List<Long> = listOf(
    0xFF00B4D8L, // Cyan
    0xFF0057B8L, // Cobalt
    0xFF0D9488L, // Teal
    0xFF7C3AEDL, // Violet
    0xFFD97706L, // Amber
    0xFFDB2777L, // Rose
  )
}

data class BrowserProfile(
  val id: String,
  val profileName: String,
  val profileKey: String,
  val description: String = "",
  val avatarColor: Long = ProfileAvatarPalette.colors.first(),
  val avatarIcon: ProfileAvatarIcon = ProfileAvatarIcon.PERSON,
  val userAgentMode: UserAgentMode = UserAgentMode.MOBILE,
  val isDefault: Boolean = false,
  val isActive: Boolean = false,
  val createdAt: Long = System.currentTimeMillis(),
  val updatedAt: Long = System.currentTimeMillis(),
  val lastUsedAt: Long = System.currentTimeMillis(),
  val sessionStatus: ProfileSessionStatus = ProfileSessionStatus.IDLE,
  val compatibilityStatus: ProfileCompatibilityState = ProfileCompatibilityState.UNKNOWN,
  val profileNumber: Int = 1,
) {
  val numberedDisplayName: String
    get() = "#$profileNumber $profileName"
}

data class ProfileCompatibilityStatus(
  val multiProfileSupported: Boolean,
  val fallbackStrategyDescription: String,
)

interface ProfileCompatibilityChecker {
  fun checkCompatibility(): ProfileCompatibilityStatus
  fun inspectWebKitCapabilities(context: Context): WebKitCapabilityReport
}

class AndroidXWebKitProfileCompatibilityChecker : ProfileCompatibilityChecker {
  override fun checkCompatibility(): ProfileCompatibilityStatus {
    val supported = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    val strategy =
      if (supported) {
        "AndroidX WebKit ProfileStore multi-profile isolation is supported on this WebView provider."
      } else {
        "WebView MULTI_PROFILE is unavailable on this device. Isolated profiles are disabled; single-profile mode remains active."
      }
    return ProfileCompatibilityStatus(
      multiProfileSupported = supported,
      fallbackStrategyDescription = strategy,
    )
  }

  override fun inspectWebKitCapabilities(context: Context): WebKitCapabilityReport {
    val pkg = WebViewCompat.getCurrentWebViewPackage(context)
    return WebKitCapabilityReport(
      webViewPackageName = pkg?.packageName ?: "Unknown",
      webViewVersionName = pkg?.versionName ?: "Unavailable",
      multiProfileSupported = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE),
      renderProcessClientSupported =
        WebViewFeature.isFeatureSupported(WebViewFeature.WEB_VIEW_RENDERER_CLIENT_BASIC_USAGE),
      forceDarkSupported = WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING),
    )
  }
}

interface LiveWebViewRegistry {
  fun hasLiveWebViewsForProfile(profileId: String): Boolean
  fun releaseProfileReferences(profileId: String)
}

interface ProfileManager {
  val profiles: StateFlow<List<BrowserProfile>>
  val activeProfile: StateFlow<BrowserProfile?>
  val compatibilityStatus: StateFlow<ProfileCompatibilityStatus>
  val tabCountsByProfile: StateFlow<Map<String, Int>>

  suspend fun initialize()
  suspend fun createProfile(
    profileName: String,
    description: String = "",
    avatarColor: Long = ProfileAvatarPalette.colors.first(),
    avatarIcon: ProfileAvatarIcon = ProfileAvatarIcon.PERSON,
  ): AppResult<BrowserProfile>

  suspend fun getProfile(profileId: String): BrowserProfile?
  suspend fun getProfileByNumber(profileNumber: Int): BrowserProfile? =
    getAllProfiles().firstOrNull { it.profileNumber == profileNumber }
  suspend fun getAllProfiles(): List<BrowserProfile>

  suspend fun updateProfile(
    profileId: String,
    profileName: String,
    description: String,
    avatarColor: Long,
    avatarIcon: ProfileAvatarIcon,
  ): AppResult<BrowserProfile>

  suspend fun deleteProfile(profileId: String): AppResult<Unit>
  suspend fun activateProfile(profileId: String): AppResult<BrowserProfile>
  suspend fun getActiveProfile(): BrowserProfile?
  fun checkCompatibility(): ProfileCompatibilityStatus
  suspend fun restoreProfileSession(profileId: String): AppResult<BrowserProfile>
  suspend fun getProfileSessionStatus(profileId: String): ProfileSessionStatus
}
