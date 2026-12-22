package com.uab.profiles

import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.WebView
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

interface ProfileStoreAdapter {
  fun isMultiProfileSupported(): Boolean
  fun getOrCreateProfile(profileKey: String): Boolean
  fun hasProfile(profileKey: String): Boolean
  fun getAllProfileNames(): List<String>
  fun deleteProfile(profileKey: String): Boolean
  fun assignProfileToWebView(webView: WebView, profileKey: String): Boolean
  fun getAssignedProfileName(webView: WebView): String?

  /**
   * Reads cookies for [url] strictly from the WebKit Profile matching [profileKey].
   * Must be invoked on the Android main thread.
   */
  fun getCookieHeader(profileKey: String, url: String): String? =
    runCatching { CookieManager.getInstance()?.getCookie(url) }.getOrNull()

  /**
   * Clears stored geolocation authorization for [origin] strictly inside the WebKit Profile matching [profileKey].
   * Must be invoked on the Android main thread.
   */
  fun clearGeolocationForOrigin(profileKey: String, origin: String): Boolean {
    return runCatching {
      GeolocationPermissions.getInstance()?.clear(origin)
      true
    }.getOrDefault(false)
  }

  /**
   * Flushes in-memory cookies for [profileKey] to disk.
   * Must be invoked on the Android main thread.
   */
  fun flushCookies(profileKey: String) {
    runCatching { CookieManager.getInstance()?.flush() }
  }
}

/**
 * Dedicated adapter isolating all AndroidX WebKit ProfileStore and WebViewCompat profile calls.
 * All WebView/ProfileStore invocations must run on the Android main thread after verifying
 * [WebViewFeature.MULTI_PROFILE] support.
 */
class AndroidXWebKitProfileStoreAdapter : ProfileStoreAdapter {
  private val cachedProfiles = mutableMapOf<String, Profile>()

  override fun isMultiProfileSupported(): Boolean =
    runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)

  override fun getOrCreateProfile(profileKey: String): Boolean {
    if (!isMultiProfileSupported() || profileKey.isBlank()) return false
    return runCatching {
      val profile = ProfileStore.getInstance().getOrCreateProfile(profileKey)
      cachedProfiles[profileKey] = profile
      true
    }.getOrDefault(false)
  }

  override fun hasProfile(profileKey: String): Boolean {
    if (!isMultiProfileSupported() || profileKey.isBlank()) return false
    return runCatching {
      ProfileStore.getInstance().getProfile(profileKey) != null
    }.getOrDefault(false)
  }

  override fun getAllProfileNames(): List<String> {
    if (!isMultiProfileSupported()) return emptyList()
    return runCatching {
      ProfileStore.getInstance().allProfileNames
    }.getOrDefault(emptyList())
  }

  override fun deleteProfile(profileKey: String): Boolean {
    if (!isMultiProfileSupported() || profileKey.isBlank()) return false
    if (profileKey == Profile.DEFAULT_PROFILE_NAME) return false
    return runCatching {
      cachedProfiles.remove(profileKey)
      val store = ProfileStore.getInstance()
      if (store.getProfile(profileKey) == null) {
        true
      } else {
        store.deleteProfile(profileKey)
      }
    }.getOrDefault(false)
  }

  override fun assignProfileToWebView(webView: WebView, profileKey: String): Boolean {
    if (!isMultiProfileSupported() || profileKey.isBlank()) return false
    return runCatching {
      // Ensure Profile exists in ProfileStore, then bind to WebView before attachment/navigation.
      val profile = ProfileStore.getInstance().getOrCreateProfile(profileKey)
      cachedProfiles[profileKey] = profile
      WebViewCompat.setProfile(webView, profileKey)
      true
    }.getOrDefault(false)
  }

  override fun getAssignedProfileName(webView: WebView): String? {
    if (!isMultiProfileSupported()) return null
    return runCatching {
      WebViewCompat.getProfile(webView).name
    }.getOrNull()
  }

  override fun getCookieHeader(profileKey: String, url: String): String? {
    val isDefault = profileKey.isBlank() || profileKey == Profile.DEFAULT_PROFILE_NAME
    if (!isMultiProfileSupported()) {
      return if (isDefault) {
        runCatching { CookieManager.getInstance()?.getCookie(url) }.getOrNull()
      } else {
        null
      }
    }
    return runCatching {
      val profile = cachedProfiles[profileKey]
        ?: ProfileStore.getInstance().getProfile(profileKey)?.also { cachedProfiles[profileKey] = it }
      if (profile != null) {
        profile.cookieManager.getCookie(url)
      } else if (isDefault) {
        CookieManager.getInstance()?.getCookie(url)
      } else {
        null
      }
    }.getOrNull()
  }

  override fun clearGeolocationForOrigin(profileKey: String, origin: String): Boolean {
    val isDefault = profileKey.isBlank() || profileKey == Profile.DEFAULT_PROFILE_NAME
    if (!isMultiProfileSupported()) {
      return if (isDefault) {
        runCatching {
          GeolocationPermissions.getInstance()?.clear(origin)
          true
        }.getOrDefault(false)
      } else {
        false
      }
    }
    return runCatching {
      val profile = cachedProfiles[profileKey]
        ?: ProfileStore.getInstance().getProfile(profileKey)?.also { cachedProfiles[profileKey] = it }
      if (profile != null) {
        profile.geolocationPermissions.clear(origin)
        true
      } else if (isDefault) {
        GeolocationPermissions.getInstance()?.clear(origin)
        true
      } else {
        false
      }
    }.getOrDefault(false)
  }

  override fun flushCookies(profileKey: String) {
    val isDefault = profileKey.isBlank() || profileKey == Profile.DEFAULT_PROFILE_NAME
    if (!isMultiProfileSupported()) {
      if (isDefault) {
        runCatching { CookieManager.getInstance()?.flush() }
      }
      return
    }
    runCatching {
      val profile = cachedProfiles[profileKey]
        ?: ProfileStore.getInstance().getProfile(profileKey)?.also { cachedProfiles[profileKey] = it }
      if (profile != null) {
        profile.cookieManager.flush()
      } else if (isDefault) {
        CookieManager.getInstance()?.flush()
      }
    }
  }
}
