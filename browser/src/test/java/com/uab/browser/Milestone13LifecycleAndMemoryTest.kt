package com.uab.browser

import android.content.Context
import android.graphics.Bitmap
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.uab.core.UserAgentMode
import com.uab.profiles.DefaultProfileSwitchGuard
import com.uab.profiles.ProfileStoreAdapter
import com.uab.storage.repository.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone13LifecycleAndMemoryTest {

  @Test
  fun `suspendTab destroys WebView and recreates strictly into original profileKey on resume`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val assigned = mutableMapOf<WebView, String>()
    val destroyed = mutableListOf<Pair<String, String>>()
    val manager = UabWebViewManager(
      callbacks = noopCallbacks(),
      profileStoreAdapter = fakeAdapter(assigned),
      onTabDestroyed = { profileId, tabId -> destroyed += profileId to tabId },
    )

    val wvOriginal = manager.getOrCreateWebView(
      context = context,
      tabId = "tab_work_1",
      profileId = "work_profile",
      profileKey = "uab_p_work",
      settings = AppSettings(),
      userAgentMode = UserAgentMode.DESKTOP,
      targetUrl = "https://developer.mozilla.org",
    )
    assertTrue(manager.isWebViewLive("tab_work_1"))
    assertEquals(1, manager.getLiveWebViewCountForProfile("work_profile"))

    // Suspending tears down the live WebView cleanly
    assertTrue(manager.suspendTab(profileId = "work_profile", tabId = "tab_work_1", isProtected = false))
    assertFalse(manager.isWebViewLive("tab_work_1"))
    assertEquals(0, manager.getLiveWebViewCountForProfile("work_profile"))
    assertEquals(listOf("work_profile" to "tab_work_1"), destroyed)

    // Recreate cleanly into its original profileKey
    val recreated = manager.getOrCreateWebView(
      context = context,
      tabId = "tab_work_1",
      profileId = "work_profile",
      profileKey = "uab_p_work",
      settings = AppSettings(),
      userAgentMode = UserAgentMode.DESKTOP,
      targetUrl = "https://developer.mozilla.org",
    )
    assertNotSame(wvOriginal, recreated)
    assertEquals("uab_p_work", assigned[recreated])

    // Cross-profile access to live tab_work_1 must fail fast
    var crossProfileThrew = false
    try {
      manager.getOrCreateWebView(
        context = context,
        tabId = "tab_work_1",
        profileId = "default_profile",
        profileKey = "Default",
        settings = AppSettings(),
        userAgentMode = UserAgentMode.MOBILE,
        targetUrl = "https://example.com",
      )
    } catch (_: IllegalStateException) {
      crossProfileThrew = true
    }
    assertTrue(crossProfileThrew)
    manager.destroyAll()
  }

  @Test
  fun `trimMemory suspends oldest unprotected background WebViews while never touching protected or active tabs`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val assigned = mutableMapOf<WebView, String>()
    val manager = UabWebViewManager(
      callbacks = noopCallbacks(),
      profileStoreAdapter = fakeAdapter(assigned),
    )

    val tabs = listOf("t1", "t2", "t3", "t4")
    tabs.forEach { tabId ->
      manager.getOrCreateWebView(
        context = context,
        tabId = tabId,
        profileId = "default_profile",
        profileKey = "Default",
        settings = AppSettings(),
        userAgentMode = UserAgentMode.MOBILE,
        targetUrl = "https://example.com/$tabId",
      )
    }
    assertEquals(4, manager.getLiveWebViewCountForProfile("default_profile"))

    // Protect t1 (even though it's oldest), mark t4 active -> trim to max 2 must only evict t2/t3
    val suspended = manager.trimMemory(
      level = MemoryPressureLevel.CRITICAL,
      activeTabId = "t4",
      protectedTabIds = setOf("t1"),
      maxLiveWebViews = 2,
    )
    assertTrue(manager.isWebViewLive("t1"))
    assertTrue(manager.isWebViewLive("t4"))
    assertFalse("t1" in suspended)
    assertFalse("t4" in suspended)
    assertTrue(suspended.containsAll(listOf("t2", "t3")))

    // Direct suspend refusal when tab is protected
    assertFalse(manager.suspendTab("default_profile", "t1", isProtected = true))
    assertTrue(manager.isWebViewLive("t1"))
    manager.destroyAll()
  }

  @Test
  fun `TabProtectionEvaluator enforces close confirmation for automation dirty form visual selection uploads and dialogs`() {
    val switchGuard = DefaultProfileSwitchGuard()
    val uploadCoord = BrowserFileUploadCoordinator(activeProfileIdProvider = { "default_profile" })
    val dialogCoord = BrowserDialogCoordinator(activeProfileIdProvider = { "default_profile" })
    var visualActive = false

    val evaluator = TabProtectionEvaluator(
      switchGuard = switchGuard,
      fileUploadCoordinator = uploadCoord,
      dialogCoordinator = dialogCoord,
      visualSelectionActiveProvider = { visualActive },
    )

    val activeTab = BrowserTabState(
      id = "t_active",
      profileId = "default_profile",
      title = "Form",
      url = "https://example.com/form",
    )
    assertFalse(evaluator.evaluate(activeTab, activeTabId = "t_active").isProtected)

    switchGuard.setPageFormDirty(true)
    val dirtyStatus = evaluator.evaluate(activeTab, activeTabId = "t_active")
    assertTrue(dirtyStatus.isProtected)
    assertTrue(dirtyStatus.requiresCloseConfirmation)

    switchGuard.setPageFormDirty(false)
    visualActive = true
    assertTrue(evaluator.evaluate(activeTab, activeTabId = "t_active").isProtected)
    visualActive = false

    switchGuard.registerActiveAutomationAction("Executing Workflow")
    assertTrue(evaluator.evaluate(activeTab, activeTabId = "t_active").isProtected)
    switchGuard.clearActiveAutomationAction()

    uploadCoord.onShowFileChooser(
      profileId = "default_profile",
      tabId = "t_upload",
      webViewInstanceId = "wv_up",
      navigationGeneration = 1L,
      pageUrl = "https://example.com/upload",
      allowMultiple = false,
      acceptTypes = arrayOf("application/pdf"),
      title = "Upload",
      callback = object : SingleUseFileUploadCallback {
        override val isCompleted: Boolean = false
        override fun complete(uris: Array<android.net.Uri>?) {}
      },
    )
    assertTrue(evaluator.evaluate(activeTab.copy(id = "t_upload"), activeTabId = "t_active").isProtected)

    // Milestone 12 JavaScript dialog protects tab even in background
    dialogCoord.onJsDialogRequested(
      profileId = "default_profile",
      tabId = "t_bg",
      webViewInstanceId = "wv_bg",
      navigationGeneration = 1L,
      type = JsDialogType.ALERT,
      pageUrl = "https://example.com",
      message = "Confirm action",
      responder = object : SingleUseJsDialogResponder {
        override val isCompleted: Boolean = false
        override fun confirm(promptValue: String?) {}
        override fun cancel() {}
      },
    )
    val bgTab = activeTab.copy(id = "t_bg")
    assertTrue(evaluator.evaluate(bgTab, activeTabId = "t_active").isProtected)
  }

  @Test
  fun `SafeTabThumbnailStore bounds capacity redacts sensitive tabs and trims under pressure`() {
    var time = 100L
    val store = SafeTabThumbnailStore(maxEntries = 3, clock = { time += 10L; time })
    val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)

    store.putAvailable("p1", "t1", bmp)
    store.putAvailable("p1", "t2", bmp)
    store.putAvailable("p1", "t3", bmp)
    store.putAvailable("p1", "t4", bmp) // Evicts oldest (t1)

    assertNull(store.get("p1", "t1"))
    assertNotNull(store.get("p1", "t4"))

    store.markSensitive("p1", "t2", "Login page")
    assertEquals(TabThumbnailStatus.SENSITIVE_REDACTED, store.get("p1", "t2")?.status)
    assertNull(store.get("p1", "t2")?.bitmap)

    store.trimForMemoryPressure(MemoryPressureLevel.CRITICAL, activeTabId = "t4", protectedTabIds = emptySet())
    assertNotNull(store.get("p1", "t4"))
    assertNull(store.get("p1", "t3"))

    store.clearProfile("p1")
    assertTrue(store.snapshotForProfile("p1").isEmpty())
  }

  private fun fakeAdapter(assigned: MutableMap<WebView, String>): ProfileStoreAdapter =
    object : ProfileStoreAdapter {
      override fun isMultiProfileSupported(): Boolean = true
      override fun getOrCreateProfile(profileKey: String): Boolean = true
      override fun hasProfile(profileKey: String): Boolean = true
      override fun getAllProfileNames(): List<String> = assigned.values.toList()
      override fun deleteProfile(profileKey: String): Boolean = true
      override fun assignProfileToWebView(webView: WebView, profileKey: String): Boolean {
        assigned[webView] = profileKey
        return true
      }
      override fun getAssignedProfileName(webView: WebView): String? = assigned[webView]
    }

  private fun noopCallbacks(): WebViewCallbacks = object : WebViewCallbacks {
    override fun onPageStarted(tabId: String, url: String) {}
    override fun onProgressChanged(tabId: String, progress: Int) {}
    override fun onPageFinished(tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) {}
    override fun onNavigationStateUpdated(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {}
    override fun onTitleChanged(tabId: String, title: String) {}
    override fun onReceivedError(tabId: String, errorCode: Int, description: String, failingUrl: String) {}
    override fun onProfileAssigned(tabId: String, profileId: String, verifiedProfileKey: String?) {}
  }
}
