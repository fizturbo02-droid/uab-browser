package com.uab.browser

import android.content.Context
import android.net.Uri
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.test.core.app.ApplicationProvider
import com.uab.core.UserAgentMode
import com.uab.profiles.ProfileKeySanitizer
import com.uab.profiles.ProfileStoreAdapter
import com.uab.storage.repository.AppSettings
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone12FileUploadAndDialogTest {

  private class RecordingUploadCallback : SingleUseFileUploadCallback {
    private val calls = AtomicInteger(0)
    var lastValue: Array<Uri>? = null
    val callCount: Int get() = calls.get()
    override val isCompleted: Boolean get() = calls.get() > 0

    override fun complete(uris: Array<Uri>?) {
      if (calls.compareAndSet(0, 1)) {
        lastValue = uris
      } else {
        calls.incrementAndGet()
      }
    }
  }

  private class RecordingJsDialogResponder : SingleUseJsDialogResponder {
    private val calls = AtomicInteger(0)
    var confirmed: Boolean = false
    var cancelled: Boolean = false
    var promptResult: String? = null
    val callCount: Int get() = calls.get()
    override val isCompleted: Boolean get() = calls.get() > 0

    override fun confirm(promptValue: String?) {
      calls.incrementAndGet()
      confirmed = true
      promptResult = promptValue
    }

    override fun cancel() {
      calls.incrementAndGet()
      cancelled = true
    }
  }

  @Test
  fun `single and multiple file upload selection validates SAF scheme MIME count and size`() {
    var activeProfile = "profile_a"
    val coordinator = BrowserFileUploadCoordinator(activeProfileIdProvider = { activeProfile })

    // 1. Single PDF upload succeeds
    val singleCb = RecordingUploadCallback()
    assertTrue(
      coordinator.onShowFileChooser(
        profileId = "profile_a",
        tabId = "tab_1",
        webViewInstanceId = "wv_1",
        navigationGeneration = 3L,
        pageUrl = "https://portal.example.com/upload",
        allowMultiple = false,
        acceptTypes = arrayOf("application/pdf"),
        title = "Upload Invoice",
        callback = singleCb,
      )
    )
    val req1 = coordinator.uiState.value.pendingRequest!!
    assertEquals("https://portal.example.com", req1.origin)
    assertFalse(req1.allowMultiple)

    val pdfUri = Uri.parse("content://com.android.providers.downloads.documents/document/42")
    val singleRes = coordinator.onFilesSelected(
      requestId = req1.requestId,
      selectedFiles = listOf(UploadFileDescriptor(pdfUri, "invoice.pdf", "application/pdf", 2048L)),
      currentProfileId = "profile_a",
      currentTabId = "tab_1",
      currentNavigationGeneration = 3L,
    )
    assertTrue(singleRes.isValid)
    assertEquals(1, singleCb.callCount)
    assertArrayEquals(arrayOf(pdfUri), singleCb.lastValue)
    assertEquals(FileUploadStatus.COMPLETED, coordinator.uiState.value.status)

    // 2. Multiple files rejected when allowMultiple = false
    val rejectMultiCb = RecordingUploadCallback()
    coordinator.onShowFileChooser(
      profileId = "profile_a",
      tabId = "tab_1",
      webViewInstanceId = "wv_1",
      navigationGeneration = 3L,
      pageUrl = "https://portal.example.com/upload",
      allowMultiple = false,
      acceptTypes = arrayOf("image/*"),
      title = null,
      callback = rejectMultiCb,
    )
    val req2 = coordinator.uiState.value.pendingRequest!!
    val img1 = Uri.parse("content://media/picker/1")
    val img2 = Uri.parse("content://media/picker/2")
    val multiRejected = coordinator.onFilesSelected(
      requestId = req2.requestId,
      selectedFiles = listOf(
        UploadFileDescriptor(img1, "a.png", "image/png", 100L),
        UploadFileDescriptor(img2, "b.png", "image/png", 100L),
      ),
    )
    assertFalse(multiRejected.isValid)
    assertEquals(1, rejectMultiCb.callCount)
    assertNull(rejectMultiCb.lastValue)
    assertEquals(FileUploadStatus.REJECTED, coordinator.uiState.value.status)

    // 3. Multiple images accepted when allowMultiple = true
    val multiCb = RecordingUploadCallback()
    coordinator.onShowFileChooser(
      profileId = "profile_a",
      tabId = "tab_1",
      webViewInstanceId = "wv_1",
      navigationGeneration = 4L,
      pageUrl = "https://gallery.example.com/add",
      allowMultiple = true,
      acceptTypes = arrayOf("image/*"),
      title = null,
      callback = multiCb,
    )
    val req3 = coordinator.uiState.value.pendingRequest!!
    val multiOk = coordinator.onFilesSelected(
      requestId = req3.requestId,
      selectedFiles = listOf(
        UploadFileDescriptor(img1, "a.png", "image/png", 512L),
        UploadFileDescriptor(img2, "b.jpg", "image/jpeg", 768L),
      ),
    )
    assertTrue(multiOk.isValid)
    assertArrayEquals(arrayOf(img1, img2), multiCb.lastValue)

    // 4. Raw file:// URI and mismatched MIME are rejected
    val badSchemeValidation = BrowserFileSecurityPolicy.validateUploadSelection(
      files = listOf(UploadFileDescriptor(Uri.parse("file:///etc/passwd"), "passwd", "text/plain", 128L)),
      allowMultiple = false,
      rawAcceptTypes = listOf("*/*"),
    )
    assertFalse(badSchemeValidation.isValid)
    assertTrue(badSchemeValidation.errorMessage!!.contains("content://"))

    val badMimeValidation = BrowserFileSecurityPolicy.validateUploadSelection(
      files = listOf(UploadFileDescriptor(pdfUri, "script.sh", "application/x-sh", 128L)),
      allowMultiple = false,
      rawAcceptTypes = listOf("image/*"),
    )
    assertFalse(badMimeValidation.isValid)

    val oversizedValidation = BrowserFileSecurityPolicy.validateUploadSelection(
      files = listOf(
        UploadFileDescriptor(
          pdfUri,
          "huge.pdf",
          "application/pdf",
          BrowserFileSecurityPolicy.MAX_UPLOAD_SINGLE_FILE_BYTES + 1L,
        )
      ),
      allowMultiple = false,
      rawAcceptTypes = listOf("application/pdf"),
    )
    assertFalse(oversizedValidation.isValid)
  }

  @Test
  fun `upload cancellation navigation tab destruction and inactive profile safely complete ValueCallback once with null`() {
    var activeProfile = "profile_a"
    val coordinator = BrowserFileUploadCoordinator(activeProfileIdProvider = { activeProfile })

    // 1. Inactive profile chooser is immediately blocked and completed with null
    val inactiveCb = RecordingUploadCallback()
    val accepted = coordinator.onShowFileChooser(
      profileId = "profile_b",
      tabId = "tab_b",
      webViewInstanceId = "wv_b",
      navigationGeneration = 1L,
      pageUrl = "https://other.example.com",
      allowMultiple = false,
      acceptTypes = null,
      title = null,
      callback = inactiveCb,
    )
    assertFalse(accepted)
    assertEquals(1, inactiveCb.callCount)
    assertNull(inactiveCb.lastValue)

    // 2. Navigation invalidates pending upload chooser
    val navCb = RecordingUploadCallback()
    coordinator.onShowFileChooser(
      profileId = "profile_a",
      tabId = "tab_1",
      webViewInstanceId = "wv_1",
      navigationGeneration = 2L,
      pageUrl = "https://site.example.com/form",
      allowMultiple = false,
      acceptTypes = arrayOf("*/*"),
      title = null,
      callback = navCb,
    )
    coordinator.onNavigationChanged("profile_a", "tab_1", newGeneration = 3L)
    assertEquals(1, navCb.callCount)
    assertNull(navCb.lastValue)
    assertNull(coordinator.uiState.value.pendingRequest)
    assertEquals(FileUploadStatus.CANCELLED, coordinator.uiState.value.status)

    // 3. Tab destruction cancels pending chooser cleanly
    val destroyCb = RecordingUploadCallback()
    coordinator.onShowFileChooser(
      profileId = "profile_a",
      tabId = "tab_1",
      webViewInstanceId = "wv_1",
      navigationGeneration = 3L,
      pageUrl = "https://site.example.com/form2",
      allowMultiple = false,
      acceptTypes = arrayOf("*/*"),
      title = null,
      callback = destroyCb,
    )
    coordinator.onTabDestroyed("profile_a", "tab_1")
    assertEquals(1, destroyCb.callCount)
    assertNull(destroyCb.lastValue)
    assertNull(coordinator.uiState.value.pendingRequest)

    // 4. User cancel completes callback once and ignores subsequent cancel calls
    val userCancelCb = RecordingUploadCallback()
    coordinator.onShowFileChooser(
      profileId = "profile_a",
      tabId = "tab_2",
      webViewInstanceId = "wv_2",
      navigationGeneration = 1L,
      pageUrl = "https://site.example.com/form3",
      allowMultiple = false,
      acceptTypes = arrayOf("*/*"),
      title = null,
      callback = userCancelCb,
    )
    val reqId = coordinator.uiState.value.pendingRequest!!.requestId
    coordinator.cancelUpload(reqId)
    coordinator.cancelUpload(reqId)
    assertEquals(1, userCancelCb.callCount)
    assertNull(userCancelCb.lastValue)
  }

  @Test
  fun `native JS alert confirm and prompt dialogs complete at most once and cancel on navigation or destruction`() {
    val dialogCoordinator = BrowserDialogCoordinator(activeProfileIdProvider = { "profile_a" })

    // 1. JS Prompt delivers edited value once
    val promptResponder = RecordingJsDialogResponder()
    dialogCoordinator.onJsDialogRequested(
      profileId = "profile_a",
      tabId = "tab_1",
      webViewInstanceId = "wv_1",
      navigationGeneration = 1L,
      type = JsDialogType.PROMPT,
      pageUrl = "https://app.example.com/settings?token=secret123",
      message = "Enter nickname:\u202E",
      defaultPromptValue = "Alex",
      responder = promptResponder,
    )
    val pendingPrompt = dialogCoordinator.pendingDialog.value!!
    assertEquals("https://app.example.com", pendingPrompt.origin)
    assertEquals("Enter nickname:", pendingPrompt.message)
    assertEquals("Alex", pendingPrompt.defaultPromptValue)

    dialogCoordinator.confirmDialog(pendingPrompt.dialogId, "Jordan")
    dialogCoordinator.cancelDialog(pendingPrompt.dialogId) // ignored after first completion
    assertEquals(1, promptResponder.callCount)
    assertTrue(promptResponder.confirmed)
    assertFalse(promptResponder.cancelled)
    assertEquals("Jordan", promptResponder.promptResult)
    assertNull(dialogCoordinator.pendingDialog.value)

    // 2. JS Confirm cancelled automatically on page navigation
    val confirmResponder = RecordingJsDialogResponder()
    dialogCoordinator.onJsDialogRequested(
      profileId = "profile_a",
      tabId = "tab_1",
      webViewInstanceId = "wv_1",
      navigationGeneration = 2L,
      type = JsDialogType.CONFIRM,
      pageUrl = "https://app.example.com/delete",
      message = "Delete item?",
      responder = confirmResponder,
    )
    dialogCoordinator.onNavigationChanged("profile_a", "tab_1", newGeneration = 3L)
    assertEquals(1, confirmResponder.callCount)
    assertTrue(confirmResponder.cancelled)
    assertNull(dialogCoordinator.pendingDialog.value)

    // 3. JS Alert cancelled automatically on tab destruction
    val alertResponder = RecordingJsDialogResponder()
    dialogCoordinator.onJsDialogRequested(
      profileId = "profile_a",
      tabId = "tab_1",
      webViewInstanceId = "wv_1",
      navigationGeneration = 3L,
      type = JsDialogType.ALERT,
      pageUrl = "https://app.example.com/notice",
      message = "Done!",
      responder = alertResponder,
    )
    dialogCoordinator.onTabDestroyed("profile_a", "tab_1")
    assertEquals(1, alertResponder.callCount)
    assertTrue(alertResponder.cancelled)
    assertNull(dialogCoordinator.pendingDialog.value)
  }

  @Test
  fun `UabWebViewManager enforces allowFileAccess false and cleans up pending chooser when tab is destroyed`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val uploadCoordinator = BrowserFileUploadCoordinator(activeProfileIdProvider = { "default_profile" })
    val dialogCoordinator = BrowserDialogCoordinator(activeProfileIdProvider = { "default_profile" })

    val fakeAdapter = object : ProfileStoreAdapter {
      override fun isMultiProfileSupported(): Boolean = false
      override fun assignProfileToWebView(webView: android.webkit.WebView, profileKey: String): Boolean = true
      override fun getAssignedProfileName(webView: android.webkit.WebView): String = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY
      override fun getOrCreateProfile(profileKey: String): Boolean = true
      override fun deleteProfile(profileKey: String): Boolean = true
      override fun hasProfile(profileKey: String): Boolean = profileKey == ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY
      override fun getAllProfileNames(): List<String> = listOf(ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY)
    }

    val manager = UabWebViewManager(
      callbacks = object : WebViewCallbacks {
        override fun onPageStarted(tabId: String, url: String) = Unit
        override fun onProgressChanged(tabId: String, progress: Int) = Unit
        override fun onPageFinished(tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) = Unit
        override fun onNavigationStateUpdated(tabId: String, canGoBack: Boolean, canGoForward: Boolean) = Unit
        override fun onTitleChanged(tabId: String, title: String) = Unit
        override fun onReceivedError(tabId: String, errorCode: Int, description: String, failingUrl: String) = Unit
        override fun onProfileAssigned(tabId: String, profileId: String, verifiedProfileKey: String?) = Unit
      },
      profileStoreAdapter = fakeAdapter,
      fileUploadCoordinator = uploadCoordinator,
      dialogCoordinator = dialogCoordinator,
    )

    val webView = manager.getOrCreateWebView(
      context = context,
      tabId = "tab_m12",
      profileId = "default_profile",
      profileKey = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY,
      settings = AppSettings(),
      userAgentMode = UserAgentMode.MOBILE,
      targetUrl = "https://files.example.com/upload",
    )

    // Verify arbitrary filesystem access stays disabled
    assertFalse(webView.settings.allowFileAccess)
    assertFalse(webView.settings.allowContentAccess)

    val shadowWebView = Shadows.shadowOf(webView)
    val chromeClient = shadowWebView.webChromeClient
    assertNotNull(chromeClient)

    var receivedValue: Array<Uri>? = arrayOf(Uri.parse("content://sentinel"))
    var receiveCalls = 0
    val callback = ValueCallback<Array<Uri>> { uris ->
      receiveCalls++
      receivedValue = uris
    }
    val handled = chromeClient.onShowFileChooser(
      webView,
      callback,
      object : WebChromeClient.FileChooserParams() {
        override fun getMode(): Int = MODE_OPEN
        override fun getAcceptTypes(): Array<String> = arrayOf("application/pdf")
        override fun isCaptureEnabled(): Boolean = false
        override fun getTitle(): CharSequence = "Choose PDF"
        override fun getFilenameHint(): String? = null
        override fun createIntent(): android.content.Intent = android.content.Intent()
      },
    )
    assertTrue(handled)
    assertNotNull(uploadCoordinator.uiState.value.pendingRequest)

    // Destroying the tab must immediately complete the pending ValueCallback with null
    manager.destroyTab("tab_m12")
    assertEquals(1, receiveCalls)
    assertNull(receivedValue)
    assertNull(uploadCoordinator.uiState.value.pendingRequest)
  }
}
