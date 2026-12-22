package com.uab.browser

import android.content.Context
import android.net.http.SslCertificate
import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import com.uab.core.UserAgentMode
import com.uab.diagnostics.DiagnosticSeverity
import com.uab.diagnostics.InMemoryDiagnosticsLogger
import com.uab.profiles.ProfileKeySanitizer
import com.uab.profiles.ProfileStoreAdapter
import com.uab.storage.repository.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UabWebViewManagerIsolationTest {

  @Test
  fun `assigns profile before loading and prevents cross-profile WebView reuse`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val assignedKeys = mutableMapOf<WebView, String>()
    val adapter = createFakeAdapter(supported = true, assignedKeys = assignedKeys)
    val verifiedCallbacks = mutableListOf<Triple<String, String, String?>>()
    val manager = UabWebViewManager(createCallbacks(verifiedCallbacks), adapter)

    val webViewA = manager.getOrCreateWebView(
      context = context,
      tabId = "tab_a",
      profileId = "profile_a",
      profileKey = "uab_p_alpha",
      settings = AppSettings(),
      userAgentMode = UserAgentMode.MOBILE,
      targetUrl = "https://example.com",
    )

    assertEquals("uab_p_alpha", assignedKeys[webViewA])
    assertTrue(manager.verifyAssignedProfile("tab_a", "uab_p_alpha"))
    assertTrue(manager.hasLiveWebViewsForProfile("profile_a"))
    assertEquals("uab_p_alpha", verifiedCallbacks.first().third)

    // Attempting to reuse tab_a for profile_b must throw isolation violation
    var threw = false
    try {
      manager.getOrCreateWebView(
        context = context,
        tabId = "tab_a",
        profileId = "profile_b",
        profileKey = "uab_p_beta",
        settings = AppSettings(),
        userAgentMode = UserAgentMode.MOBILE,
        targetUrl = "https://example.com",
      )
    } catch (_: IllegalStateException) {
      threw = true
    }
    assertTrue("Expected cross-profile WebView reuse to fail fast", threw)

    val webViewB = manager.getOrCreateWebView(
      context = context,
      tabId = "tab_b",
      profileId = "profile_b",
      profileKey = "uab_p_beta",
      settings = AppSettings(),
      userAgentMode = UserAgentMode.MOBILE,
      targetUrl = "https://example.com",
    )
    assertNotSame(webViewA, webViewB)
    assertEquals("uab_p_beta", assignedKeys[webViewB])

    manager.destroyWebViewsForProfile("profile_a")
    assertFalse(manager.hasLiveWebViewsForProfile("profile_a"))
    assertTrue(manager.hasLiveWebViewsForProfile("profile_b"))

    manager.destroyAll()
    assertFalse(manager.hasLiveWebViewsForProfile("profile_b"))
  }

  @Test
  fun `rejects non-default WebView when MULTI_PROFILE unsupported or assignment verification fails`() {
    val context = ApplicationProvider.getApplicationContext<Context>()

    // Case 1: MULTI_PROFILE unsupported rejects non-default profile creation
    val unsupportedManager = UabWebViewManager(
      createCallbacks(mutableListOf()),
      createFakeAdapter(supported = false, assignedKeys = mutableMapOf()),
    )
    var unsupportedThrew = false
    try {
      unsupportedManager.getOrCreateWebView(
        context = context,
        tabId = "tab_isolated",
        profileId = "profile_work",
        profileKey = "uab_p_work",
        settings = AppSettings(),
        userAgentMode = UserAgentMode.MOBILE,
        targetUrl = "https://example.com",
      )
    } catch (_: IllegalStateException) {
      unsupportedThrew = true
    }
    assertTrue("Non-default profile must fail fast when MULTI_PROFILE is unsupported", unsupportedThrew)
    assertFalse(unsupportedManager.hasLiveWebViewsForProfile("profile_work"))

    // Default profile still works safely on unsupported providers
    unsupportedManager.getOrCreateWebView(
      context = context,
      tabId = "tab_def",
      profileId = "default_profile",
      profileKey = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY,
      settings = AppSettings(),
      userAgentMode = UserAgentMode.MOBILE,
      targetUrl = "https://example.com",
    )
    assertTrue(unsupportedManager.hasLiveWebViewsForProfile("default_profile"))
    unsupportedManager.destroyAll()

    // Case 2: Assignment verification mismatch rejects non-default WebView before tracking/loading
    val mismatchedAdapter = object : ProfileStoreAdapter {
      override fun isMultiProfileSupported(): Boolean = true
      override fun getOrCreateProfile(profileKey: String): Boolean = true
      override fun hasProfile(profileKey: String): Boolean = true
      override fun getAllProfileNames(): List<String> = emptyList()
      override fun deleteProfile(profileKey: String): Boolean = true
      override fun assignProfileToWebView(webView: WebView, profileKey: String): Boolean = true
      override fun getAssignedProfileName(webView: WebView): String = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY
    }
    val mismatchManager = UabWebViewManager(createCallbacks(mutableListOf()), mismatchedAdapter)
    var mismatchThrew = false
    try {
      mismatchManager.getOrCreateWebView(
        context = context,
        tabId = "tab_mismatch",
        profileId = "profile_work",
        profileKey = "uab_p_work",
        settings = AppSettings(),
        userAgentMode = UserAgentMode.MOBILE,
        targetUrl = "https://example.com",
      )
    } catch (_: IllegalStateException) {
      mismatchThrew = true
    }
    assertTrue("Mismatched assigned profile name must fail fast", mismatchThrew)
    assertFalse(mismatchManager.hasLiveWebViewsForProfile("profile_work"))
  }

  @Test
  fun `ssl error cancels connection reports error callback and logs redacted diagnostic event`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val logger = InMemoryDiagnosticsLogger()
    val reportedErrors = mutableListOf<Triple<Int, String, String>>()
    val callbacks = object : WebViewCallbacks {
      override fun onPageStarted(tabId: String, url: String) {}
      override fun onProgressChanged(tabId: String, progress: Int) {}
      override fun onPageFinished(tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) {}
      override fun onNavigationStateUpdated(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {}
      override fun onTitleChanged(tabId: String, title: String) {}
      override fun onReceivedError(tabId: String, errorCode: Int, description: String, failingUrl: String) {
        reportedErrors.add(Triple(errorCode, description, failingUrl))
      }
      override fun onProfileAssigned(tabId: String, profileId: String, verifiedProfileKey: String?) {}
    }
    val manager = UabWebViewManager(
      callbacks = callbacks,
      profileStoreAdapter = createFakeAdapter(supported = true, assignedKeys = mutableMapOf()),
      diagnosticsLogger = logger,
    )
    val webView = manager.getOrCreateWebView(
      context = context,
      tabId = "tab_ssl",
      profileId = "default_profile",
      profileKey = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY,
      settings = AppSettings(),
      userAgentMode = UserAgentMode.MOBILE,
      targetUrl = "https://selfsigned.local/page?token=secret123",
    )

    val handler = org.robolectric.shadow.api.Shadow.newInstanceOf(SslErrorHandler::class.java)
    val sslError = SslError(
      SslError.SSL_UNTRUSTED,
      SslCertificate("selfsigned.local", "selfsigned.local", "20260101", "20270101"),
      "https://selfsigned.local/page?token=secret123",
    )
    webView.webViewClient.onReceivedSslError(webView, handler, sslError)

    assertEquals(1, reportedErrors.size)
    assertEquals(WebViewClient.ERROR_FAILED_SSL_HANDSHAKE, reportedErrors.first().first)
    assertTrue(reportedErrors.first().second.contains("SSL/TLS error"))

    val event = logger.events.value.firstOrNull { it.actionName == "WEBVIEW_SSL_ERROR" }
    assertTrue("Expected WEBVIEW_SSL_ERROR event in diagnostics logger", event != null)
    assertEquals(DiagnosticSeverity.ERROR, event?.severity)
    assertFalse("Sensitive token must be redacted from diagnostic URL", event?.currentUrl.orEmpty().contains("secret123"))
    assertTrue(event?.currentUrl.orEmpty().contains("token=[REDACTED]"))

    manager.destroyAll()
  }

  private fun createFakeAdapter(
    supported: Boolean,
    assignedKeys: MutableMap<WebView, String>,
  ): ProfileStoreAdapter = object : ProfileStoreAdapter {
    override fun isMultiProfileSupported(): Boolean = supported
    override fun getOrCreateProfile(profileKey: String): Boolean = supported
    override fun hasProfile(profileKey: String): Boolean = supported
    override fun getAllProfileNames(): List<String> = assignedKeys.values.toList()
    override fun deleteProfile(profileKey: String): Boolean = supported
    override fun assignProfileToWebView(webView: WebView, profileKey: String): Boolean {
      if (!supported) return false
      assignedKeys[webView] = profileKey
      return true
    }
    override fun getAssignedProfileName(webView: WebView): String? = assignedKeys[webView]
  }

  private fun createCallbacks(
    verifiedCallbacks: MutableList<Triple<String, String, String?>>,
  ): WebViewCallbacks = object : WebViewCallbacks {
    override fun onPageStarted(tabId: String, url: String) {}
    override fun onProgressChanged(tabId: String, progress: Int) {}
    override fun onPageFinished(tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) {}
    override fun onNavigationStateUpdated(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {}
    override fun onTitleChanged(tabId: String, title: String) {}
    override fun onReceivedError(tabId: String, errorCode: Int, description: String, failingUrl: String) {}
    override fun onProfileAssigned(tabId: String, profileId: String, verifiedProfileKey: String?) {
      verifiedCallbacks.add(Triple(tabId, profileId, verifiedProfileKey))
    }
  }
}
