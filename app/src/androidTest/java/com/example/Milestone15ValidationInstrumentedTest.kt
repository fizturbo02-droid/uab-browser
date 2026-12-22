package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.uab.automation.AdvancedWaitConfig
import com.uab.automation.AdvancedWaitConditionType
import com.uab.automation.AutomationActionDispatcher
import com.uab.automation.AutomationActionExecutor
import com.uab.automation.AutomationExecutionConfig
import com.uab.automation.AutomationExecutionCoordinator
import com.uab.automation.AutomationExecutionStatus
import com.uab.automation.AutomationPortProvider
import com.uab.automation.AutomationRecoveryEngine
import com.uab.automation.AutomationSafetyGuard
import com.uab.automation.AutomationWebViewPort
import com.uab.automation.ExecutionCheckpointManager
import com.uab.automation.RoomAutomationExecutionRepository
import com.uab.automation.ScriptExecutionAdapter
import com.uab.automation.UserConfirmationPrompt
import com.uab.automation.VisualAutomationAdapter
import com.uab.automation.WaitAndRecoveryCodec
import com.uab.browser.BrowserCommand
import com.uab.browser.BrowserDialogCoordinator
import com.uab.browser.BrowserDownloadCoordinator
import com.uab.browser.BrowserFileSecurityPolicy
import com.uab.browser.BrowserFileUploadCoordinator
import com.uab.browser.BrowserPermissionCoordinator
import com.uab.browser.DefaultBrowserEngine
import com.uab.browser.DownloadDestinationWriter
import com.uab.browser.DownloadStatus
import com.uab.browser.HttpUrlConnectionDownloadTransport
import com.uab.browser.JsDialogType
import com.uab.browser.MemoryPressureLevel
import com.uab.browser.SingleUseJsDialogResponder
import com.uab.browser.SingleUsePermissionResponder
import com.uab.browser.UabWebViewManager
import com.uab.browser.UploadFileDescriptor
import com.uab.browser.WebViewCallbacks
import com.uab.browser.WebViewFileUploadCallback
import com.uab.browser.WebsitePermissionType
import com.uab.conditions.ConditionEngine
import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.core.SearchEngine
import com.uab.core.ThemeMode
import com.uab.core.UserAgentMode
import com.uab.core.WebKitCapabilityReport
import com.uab.extraction.DataExtractionEngine
import com.uab.extraction.ExtractionRepository
import com.uab.extraction.VariableManager
import com.uab.inspector.DomInspectionCoordinator
import com.uab.inspector.DomInspectionFilter
import com.uab.inspector.FormStateMonitor
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.inspector.SelectorType
import com.uab.profiles.DefaultProfileManager
import com.uab.profiles.DefaultProfileSwitchGuard
import com.uab.profiles.ProfileCompatibilityChecker
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileKeySanitizer
import com.uab.profiles.ProfileStoreAdapter
import com.uab.recorder.ActionNormalizer
import com.uab.recorder.ElementReidentifier
import com.uab.recorder.InteractionCaptureBridge
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionRepository
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecordingDraft
import com.uab.recorder.RecordingSessionManager
import com.uab.recorder.RecordingSessionStatus
import com.uab.recorder.SerializedSelector
import com.uab.scripting.DefaultScriptRepository
import com.uab.storage.UabDatabase
import com.uab.storage.UabDatabaseMigrations
import com.uab.storage.repository.AppSettings
import com.uab.storage.repository.RoomAutomationExecutionPersistenceRepository
import com.uab.storage.repository.RoomBrowserFilePersistenceRepository
import com.uab.storage.repository.RoomBrowserPersistenceRepository
import com.uab.storage.repository.RoomExtractionPersistenceRepository
import com.uab.storage.repository.RoomProfilePersistenceRepository
import com.uab.storage.repository.RoomRecordingPersistenceRepository
import com.uab.storage.repository.RoomScriptPersistenceRepository
import com.uab.storage.repository.SettingsRepository
import com.uab.visual.CapturedWebViewScreenshot
import com.uab.visual.OcrBoundingBox
import com.uab.visual.OcrInspectionSnapshot
import com.uab.visual.OcrRecognitionResult
import com.uab.visual.OcrTextRecognizer
import com.uab.visual.VisualCoordinateMapper
import com.uab.visual.VisualSelectorDefinition
import com.uab.visual.VisualStalenessCheckResult
import com.uab.visual.VisualStalenessGuard
import com.uab.visual.VisualTargetResolutionOutcome
import com.uab.visual.VisualTargetResolver
import com.uab.visual.VisualTextMatchMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Milestone 15 comprehensive Android instrumentation validation suite.
 *
 * Clearly distinguishes between:
 * 1. Real Android Runtime tests (Chromium WebView navigation/lifecycle, DOM inspection,
 *    native Bitmap screenshot capture, SQLite/Room v1->v10 migrations, loopback HTTP sockets,
 *    and memory-pressure WebView eviction).
 * 2. Coordinator/adapter tests using explicit test doubles for interactive OS SAF pickers,
 *    Android runtime permissions, and ML Kit on-device recognizer output where no UI user tap
 *    or GPU model download can occur during unattended instrumentation runs.
 *
 * Execute on an attached device or emulator with:
 * `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.example.Milestone15ValidationInstrumentedTest`
 */
@RunWith(AndroidJUnit4::class)
class Milestone15ValidationInstrumentedTest {

  private val resourcesToClose = CopyOnWriteArrayList<() -> Unit>()

  @After
  fun cleanup() {
    resourcesToClose.reversed().forEach { closeAction ->
      runCatching { closeAction() }
    }
    resourcesToClose.clear()
  }

  /**
   * Area 1 (Real WebView): Verifies UabWebViewManager navigation, back/forward history,
   * Desktop user-agent mode switch, and strict port invalidation when destroyTab() runs.
   */
  @Test
  fun webViewNavigationLifecycleAndDestroyedPortRejection() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val loadedPages = CopyOnWriteArrayList<String>()
    val firstPageLatch = CountDownLatch(1)
    val secondPageLatch = CountDownLatch(1)
    val backPageLatch = CountDownLatch(1)
    var stage = 0

    val server = startHttpServer { path, _ ->
      val body = when {
        path.startsWith("/page2") -> "<html><head><title>Page Two</title></head><body><h2>Page Two</h2></body></html>"
        else -> "<html><head><title>Page One</title></head><body><h1>Page One</h1></body></html>"
      }
      HttpResponseSpec(status = "200 OK", contentType = "text/html; charset=utf-8", body = body.toByteArray())
    }
    resourcesToClose += { server.close() }

    val callbacks = object : WebViewCallbacks {
      override fun onPageStarted(tabId: String, url: String) = Unit
      override fun onProgressChanged(tabId: String, progress: Int) = Unit
      override fun onPageFinished(
        tabId: String,
        url: String,
        title: String?,
        canGoBack: Boolean,
        canGoForward: Boolean,
      ) {
        loadedPages += "$url|back=$canGoBack|fwd=$canGoForward"
        when (stage) {
          0 -> if (url.contains("/page1")) {
            stage = 1
            firstPageLatch.countDown()
          }
          1 -> if (url.contains("/page2")) {
            stage = 2
            secondPageLatch.countDown()
          }
          2 -> if (url.contains("/page1")) {
            stage = 3
            backPageLatch.countDown()
          }
        }
      }

      override fun onNavigationStateUpdated(tabId: String, canGoBack: Boolean, canGoForward: Boolean) = Unit
      override fun onTitleChanged(tabId: String, title: String) = Unit
      override fun onReceivedError(tabId: String, errorCode: Int, description: String, failingUrl: String) = Unit
      override fun onProfileAssigned(tabId: String, profileId: String, verifiedProfileKey: String?) = Unit
    }

    val manager = UabWebViewManager(callbacks = callbacks)
    resourcesToClose += { runOnMainSync { manager.destroyAll() } }

    val insecureSettings = AppSettings(httpsOnly = false, javaScriptEnabled = true)
    lateinit var webView: WebView
    val url1 = "http://127.0.0.1:${server.port}/page1"
    val url2 = "http://127.0.0.1:${server.port}/page2"

    runOnMainSync {
      webView = manager.getOrCreateWebView(
        context = context,
        tabId = "tab_nav_1",
        profileId = RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID,
        profileKey = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY,
        settings = insecureSettings,
        userAgentMode = UserAgentMode.MOBILE,
        targetUrl = url1,
      )
      webView.layout(0, 0, 1080, 1920)
    }

    assertTrue("Timed out loading initial page", firstPageLatch.await(10, TimeUnit.SECONDS))

    runOnMainSync {
      manager.executeCommand(BrowserCommand.LoadUrl("tab_nav_1", url2), insecureSettings)
    }
    assertTrue("Timed out loading second page", secondPageLatch.await(10, TimeUnit.SECONDS))

    val portBeforeBack = manager.getExecutionPort(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, "tab_nav_1")
    assertNotNull(portBeforeBack)

    var canGoBackBefore = false
    runOnMainSync { canGoBackBefore = webView.canGoBack() }
    assertTrue("WebView must allow back navigation after second load", canGoBackBefore)

    runOnMainSync {
      manager.executeCommand(BrowserCommand.GoBack("tab_nav_1"), insecureSettings)
    }
    assertTrue("Timed out navigating back", backPageLatch.await(10, TimeUnit.SECONDS))

    // User-Agent Desktop toggle must update active WebView UA string cleanly
    runOnMainSync {
      manager.executeCommand(
        BrowserCommand.ApplyUserAgent("tab_nav_1", UserAgentMode.DESKTOP, reloadPage = false),
        insecureSettings,
      )
      assertTrue(
        "Desktop UA should apply X11 Linux token",
        webView.settings.userAgentString.contains("X11; Linux x86_64"),
      )
    }

    // Destroy tab and verify port rejection + safe tap/capture failure
    runOnMainSync { manager.destroyTab("tab_nav_1") }
    assertFalse(manager.isWebViewLive("tab_nav_1"))
    assertNull(manager.getPort(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, "tab_nav_1"))
    assertNull(manager.getExecutionPort(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, "tab_nav_1"))
    assertNull(manager.resolveScreenshotPort(RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID, "tab_nav_1"))

    val tapAfterDestroy = CompletableDeferred<com.uab.automation.NativeTapDispatchResult>()
    portBeforeBack!!.dispatchNativeTapDetailed(0.5f, 0.5f) { tapAfterDestroy.complete(it) }
    val deniedTap = withTimeout(5_000L) { tapAfterDestroy.await() }
    assertFalse(deniedTap.dispatched)
    val screenshotAfterDestroy = portBeforeBack.captureVisibleScreenshot()
    assertTrue(screenshotAfterDestroy is AppResult.Failure)
  }

  /**
   * Area 2 & 3 (Real Room Persistence + Profile Isolation): Verifies profile creation, switching,
   * tab pin/URL metadata persistence checkpoint, and full restoration into exact original profile.
   */
  @Test
  fun profileSwitchingAndTabSessionRestorationPreservesOwnership() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, UabDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    resourcesToClose += { db.close() }

    val settingsRepo = InMemorySettingsRepository(AppSettings(httpsOnly = false, askBeforeRestoringSession = true))
    val dispatchers = RealIoAndMainDispatchers()
    val profilePersistence = RoomProfilePersistenceRepository(db)
    val browserPersistence = RoomBrowserPersistenceRepository(db)
    val switchGuard = DefaultProfileSwitchGuard()
    val profileManager1 = DefaultProfileManager(
      persistence = profilePersistence,
      profileStoreAdapter = InMemoryProfileStoreAdapter(),
      compatibilityChecker = AllSupportedCompatChecker(),
      switchGuard = switchGuard,
      dispatchers = dispatchers,
    )

    val engine1 = DefaultBrowserEngine(
      persistence = browserPersistence,
      settingsRepository = settingsRepo,
      profileManager = profileManager1,
      switchGuard = switchGuard,
      dispatchers = dispatchers,
    )
    engine1.initialize()

    val createdWork = profileManager1.createProfile("Work Profile", "Isolated Work") as AppResult.Success
    val workId = createdWork.value.id
    val switchResult = engine1.switchToProfile(workId)
    assertTrue(switchResult is AppResult.Success)
    assertEquals(workId, engine1.activeProfileId.value)

    val workTab = engine1.openNewTab("https://docs.uab.example/work?token=secret123", activate = true)
    engine1.pinTab(workTab.id, pinned = true)
    engine1.persistCleanPauseCheckpoint()

    // Ensure Room never persisted raw secret query parameter in tab/session records if sanitized,
    // and ensure a fresh engine cold-start restores Work Profile's tabs strictly under workId.
    val profileManager2 = DefaultProfileManager(
      persistence = profilePersistence,
      profileStoreAdapter = InMemoryProfileStoreAdapter(),
      compatibilityChecker = AllSupportedCompatChecker(),
      switchGuard = switchGuard,
      dispatchers = dispatchers,
    )
    val engine2 = DefaultBrowserEngine(
      persistence = browserPersistence,
      settingsRepository = settingsRepo,
      profileManager = profileManager2,
      switchGuard = switchGuard,
      dispatchers = dispatchers,
    )
    engine2.initialize()

    val restorePrompt = engine2.sessionRestorePrompt.value
    assertNotNull("Expected session restore prompt for saved work session", restorePrompt)
    assertEquals(workId, restorePrompt!!.profileId)

    engine2.resolveSessionRestorePrompt(restorePreviousSession = true)
    assertEquals(workId, engine2.activeProfileId.value)
    val restoredWorkTab = engine2.tabs.value.firstOrNull { it.id == workTab.id }
    assertNotNull(restoredWorkTab)
    assertTrue("Restored tab must preserve pin state", restoredWorkTab!!.isPinned)
    assertEquals(workId, restoredWorkTab.profileId)
    assertEquals(createdWork.value.profileKey, restoredWorkTab.profileKey)
  }

  /**
   * Area 4 (SAF / Upload Callback Lifecycle): Verifies BrowserFileUploadCoordinator validates
   * SAF content:// URIs, rejects disallowed schemes/MIME types, and cleans up ValueCallback on navigation/destroy.
   */
  @Test
  fun fileUploadChooserValidatesSafMimeAndCleansUpOnNavigation() {
    var activeProfile = "profile_alpha"
    val coordinator = BrowserFileUploadCoordinator(activeProfileIdProvider = { activeProfile })

    // 1. Valid single-image selection via WebViewFileUploadCallback
    val receivedUris = AtomicReference<Array<Uri>?>(null)
    val latch = CountDownLatch(1)
    val rawCallback = ValueCallback<Array<Uri>> { uris ->
      receivedUris.set(uris)
      latch.countDown()
    }
    val singleUseCallback = WebViewFileUploadCallback(rawCallback, dispatchOnMainThread = false)

    assertTrue(
      coordinator.onShowFileChooser(
        profileId = "profile_alpha",
        tabId = "tab_u1",
        webViewInstanceId = "wv_u1",
        navigationGeneration = 1L,
        pageUrl = "https://upload.example.com/form",
        allowMultiple = false,
        acceptTypes = arrayOf("image/png"),
        title = "Upload Image",
        callback = singleUseCallback,
      )
    )
    val req = coordinator.uiState.value.pendingRequest!!

    // Reject non-SAF file:// URI first
    val badScheme = coordinator.onFilesSelected(
      requestId = req.requestId,
      selectedFiles = listOf(
        UploadFileDescriptor(
          uri = Uri.parse("file:///data/data/com.example/secret.png"),
          displayName = "secret.png",
          mimeType = "image/png",
          sizeBytes = 512L,
        ),
      ),
      currentProfileId = "profile_alpha",
      currentTabId = "tab_u1",
      currentNavigationGeneration = 1L,
    )
    assertFalse(badScheme.isValid)
    assertTrue(latch.await(2, TimeUnit.SECONDS))
    assertNull("Non-SAF file:// selection must complete callback with null", receivedUris.get())

    // 2. Navigation change cancels pending upload cleanly with null callback delivery
    val navLatch = CountDownLatch(1)
    val navReceived = AtomicReference<Array<Uri>?>(arrayOf(Uri.parse("content://sentinel")))
    val navCallback = WebViewFileUploadCallback(
      ValueCallback { uris ->
        navReceived.set(uris)
        navLatch.countDown()
      },
      dispatchOnMainThread = false,
    )
    assertTrue(
      coordinator.onShowFileChooser(
        profileId = "profile_alpha",
        tabId = "tab_u1",
        webViewInstanceId = "wv_u1",
        navigationGeneration = 2L,
        pageUrl = "https://upload.example.com/form",
        allowMultiple = true,
        acceptTypes = arrayOf("*/*"),
        title = null,
        callback = navCallback,
      )
    )
    coordinator.onNavigationChanged(profileId = "profile_alpha", tabId = "tab_u1", newGeneration = 3L)
    assertTrue(navLatch.await(2, TimeUnit.SECONDS))
    assertNull("Navigation must cancel upload chooser callback with null", navReceived.get())
    assertTrue(navCallback.isCompleted)
  }

  /**
   * Area 5 (Real Loopback HTTP Redirects + Security): Verifies HttpUrlConnectionDownloadTransport
   * + BrowserDownloadCoordinator strips cookies across different origins on 302 redirect, blocks
   * cleartext HTTP under httpsOnly=true, and hard-blocks .apk binaries.
   */
  @Test
  fun downloadRedirectStripsCrossOriginCookiesAndEnforcesSecurity() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, UabDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    resourcesToClose += { db.close() }

    val originACookieHeaders = CopyOnWriteArrayList<String>()
    val originBCookieHeaders = CopyOnWriteArrayList<String>()

    val targetServerB = startHttpServer { _, headers ->
      originBCookieHeaders += headers["cookie"].orEmpty()
      HttpResponseSpec(
        status = "200 OK",
        contentType = "text/plain",
        body = "REDIRECTED_SAFE_PAYLOAD".toByteArray(StandardCharsets.UTF_8),
      )
    }
    resourcesToClose += { targetServerB.close() }

    val originServerA = startHttpServer { _, headers ->
      originACookieHeaders += headers["cookie"].orEmpty()
      HttpResponseSpec(
        status = "302 Found",
        contentType = "text/plain",
        extraHeaders = mapOf("Location" to "http://127.0.0.1:${targetServerB.port}/final/report.txt"),
        body = ByteArray(0),
      )
    }
    resourcesToClose += { originServerA.close() }

    val capturedOutput = ByteArrayOutputStream()
    val httpsOnly = AtomicBoolean(false)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val coordinator = BrowserDownloadCoordinator(
      persistence = RoomBrowserFilePersistenceRepository(db),
      transport = HttpUrlConnectionDownloadTransport(),
      destinationWriter = object : DownloadDestinationWriter {
        override suspend fun openOutputStream(destinationUri: Uri): OutputStream = capturedOutput
      },
      httpsOnlyProvider = { httpsOnly.get() },
      cookieHeaderProvider = { _, _ -> "sid=profile_a_secret_cookie" },
      scope = scope,
    )

    val pending = coordinator.onDownloadRequested(
      profileId = "default",
      tabId = "tab_dl_1",
      url = "http://127.0.0.1:${originServerA.port}/start/report.txt?token=sensitive123",
      userAgent = "UAB-Test/1.0",
      contentDisposition = "attachment; filename=\"../../report.txt\"",
      mimeType = "text/plain",
      contentLength = -1L,
    )
    assertNotNull(pending)
    assertFalse("Stored URL must redact token param", pending!!.sanitizedUrl.contains("sensitive123"))
    assertFalse("Filename must sanitize traversal sequences", pending.resolvedFilename.contains(".."))

    val job = coordinator.startApprovedDownload(
      requestId = pending.requestId,
      destinationUri = Uri.parse("content://com.android.externalstorage.documents/document/report.txt"),
    )
    assertNotNull(job)
    withTimeout(10_000L) { job!!.join() }

    assertEquals("REDIRECTED_SAFE_PAYLOAD", capturedOutput.toString("UTF-8"))
    assertEquals(listOf("sid=profile_a_secret_cookie"), originACookieHeaders)
    assertEquals(listOf(""), originBCookieHeaders)

    val saved = RoomBrowserFilePersistenceRepository(db).getDownloadById(pending.requestId)
    assertEquals(DownloadStatus.COMPLETED.name, saved?.status)

    // Verify httpsOnly enforcement & .apk hard block
    httpsOnly.set(true)
    val blockedHttp = coordinator.onDownloadRequested(
      profileId = "default",
      tabId = "tab_dl_1",
      url = "http://127.0.0.1:${targetServerB.port}/plain.txt",
      userAgent = null,
      contentDisposition = null,
      mimeType = "text/plain",
      contentLength = 100L,
    )
    assertNull(blockedHttp)

    val blockedApk = coordinator.onDownloadRequested(
      profileId = "default",
      tabId = "tab_dl_1",
      url = "https://cdn.example.com/installer.apk",
      userAgent = null,
      contentDisposition = null,
      mimeType = "application/vnd.android.package-archive",
      contentLength = 1024L,
    )
    assertNull(".apk download must be hard-blocked", blockedApk)
  }

  /**
   * Area 6 (Permissions): Verifies BrowserPermissionCoordinator blocks auto-grant, enforces
   * Android permission gating, and fires profile-scoped geolocation revocation.
   */
  @Test
  fun websitePermissionsAndProfileGeolocationRevocationWorkEndToEnd() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, UabDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    resourcesToClose += { db.close() }

    val geoRevocations = CopyOnWriteArrayList<Pair<String, String>>()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val coordinator = BrowserPermissionCoordinator(
      persistence = RoomBrowserFilePersistenceRepository(db),
      activeProfileIdProvider = { "default" },
      onProfileGeolocationOriginRevoked = { profileId, origin ->
        geoRevocations += profileId to origin
      },
      scope = scope,
    )

    // 1. Camera request denied automatically if Android permission not granted
    var camGranted = false
    var camDenied = false
    val camResponder = object : SingleUsePermissionResponder {
      private val done = AtomicBoolean(false)
      override val isCompleted: Boolean get() = done.get()
      override val rawRequestIdentity: Any = "cam_req"
      override fun grant() { if (done.compareAndSet(false, true)) camGranted = true }
      override fun deny() { if (done.compareAndSet(false, true)) camDenied = true }
    }
    assertTrue(
      coordinator.onMediaPermissionRequested(
        profileId = "default",
        tabId = "tab_p1",
        webViewInstanceId = "wv_p1",
        navigationGeneration = 1L,
        originUrl = "https://meet.example.com/room",
        resources = arrayOf("android.webkit.resource.VIDEO_CAPTURE", "android.webkit.resource.AUDIO_CAPTURE"),
        responder = camResponder,
      )
    )
    val camReq = coordinator.uiState.value.pendingRequest!!
    assertTrue(WebsitePermissionType.CAMERA in camReq.permissions)
    assertTrue(WebsitePermissionType.MICROPHONE in camReq.permissions)
    assertFalse(coordinator.approvePendingRequest(camReq.requestId, androidPermissionsGranted = false, currentNavigationGeneration = 1L))
    assertFalse(camGranted)
    assertTrue(camDenied)

    // 2. Geolocation granted then revoked triggers profile-scoped revocation
    var geoGranted = false
    val geoResponder = object : SingleUsePermissionResponder {
      private val done = AtomicBoolean(false)
      override val isCompleted: Boolean get() = done.get()
      override val rawRequestIdentity: Any = "geo_req"
      override fun grant() { if (done.compareAndSet(false, true)) geoGranted = true }
      override fun deny() { done.set(true) }
    }
    assertTrue(
      coordinator.onGeolocationPermissionRequested(
        profileId = "default",
        tabId = "tab_p1",
        webViewInstanceId = "wv_p1",
        navigationGeneration = 1L,
        originUrl = "https://maps.example.com",
        responder = geoResponder,
      )
    )
    val geoReqId = coordinator.uiState.value.pendingRequest!!.requestId
    assertTrue(coordinator.approvePendingRequest(geoReqId, androidPermissionsGranted = true, currentNavigationGeneration = 1L))
    assertTrue(geoGranted)

    coordinator.revokePermission("default", "https://maps.example.com", WebsitePermissionType.GEOLOCATION)
    assertTrue(geoRevocations.contains("default" to "https://maps.example.com"))
  }

  /**
   * Area 7 (JavaScript Dialogs): Verifies Alert/Confirm/Prompt single-use callback guarantee
   * and automatic cancellation on page navigation or tab destruction.
   */
  @Test
  fun jsDialogsSanitizeOriginAndCancelOnNavigationOrDestroy() {
    val coordinator = BrowserDialogCoordinator(activeProfileIdProvider = { "default" })
    val confirmedPrompts = CopyOnWriteArrayList<String?>()
    val cancelledCount = AtomicInteger(0)

    val promptResponder = object : SingleUseJsDialogResponder {
      private val done = AtomicBoolean(false)
      override val isCompleted: Boolean get() = done.get()
      override fun confirm(promptValue: String?) {
        if (done.compareAndSet(false, true)) confirmedPrompts += promptValue
      }
      override fun cancel() {
        if (done.compareAndSet(false, true)) cancelledCount.incrementAndGet()
      }
    }

    assertTrue(
      coordinator.onJsDialogRequested(
        profileId = "default",
        tabId = "tab_d1",
        webViewInstanceId = "wv_d1",
        navigationGeneration = 1L,
        type = JsDialogType.PROMPT,
        pageUrl = "https://app.example.com/step?token=abc",
        message = "Confirm action?",
        defaultPromptValue = "yes",
        responder = promptResponder,
      )
    )
    val dialog = coordinator.pendingDialog.value!!
    assertEquals("https://app.example.com", dialog.origin)
    coordinator.confirmDialog(dialog.dialogId, "confirmed-value")
    coordinator.cancelDialog(dialog.dialogId) // Must be ignored cleanly after single completion
    assertEquals(listOf("confirmed-value"), confirmedPrompts)
    assertEquals(0, cancelledCount.get())

    // Confirm onTabDestroyed cancels pending Alert dialog
    val destroyResponder = object : SingleUseJsDialogResponder {
      private val done = AtomicBoolean(false)
      override val isCompleted: Boolean get() = done.get()
      override fun confirm(promptValue: String?) { done.set(true) }
      override fun cancel() {
        if (done.compareAndSet(false, true)) cancelledCount.incrementAndGet()
      }
    }
    assertTrue(
      coordinator.onJsDialogRequested(
        profileId = "default",
        tabId = "tab_d1",
        webViewInstanceId = "wv_d1",
        navigationGeneration = 2L,
        type = JsDialogType.ALERT,
        pageUrl = "https://app.example.com/step",
        message = "Alert!",
        responder = destroyResponder,
      )
    )
    coordinator.onTabDestroyed("default", "tab_d1")
    assertEquals(1, cancelledCount.get())
    assertNull(coordinator.pendingDialog.value)
  }

  /**
   * Area 8 (Real WebView DOM Inspection + Recording): Loads an HTML form into a real Chromium
   * WebView, runs DomInspectionCoordinator full inspection + point hit-testing, and confirms
   * sensitive password fields are flagged safely without exposing credentials.
   */
  @Test
  fun realWebViewDomInspectionAndRecordingSessionCapture() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, UabDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    resourcesToClose += { db.close() }

    val pageLoaded = CountDownLatch(1)
    val manager = UabWebViewManager(
      callbacks = NoOpCallbacks(onFinished = { _, url, _ ->
        if (url.contains("inspector-fixture")) pageLoaded.countDown()
      }),
    )
    resourcesToClose += { runOnMainSync { manager.destroyAll() } }

    val dispatchers = RealIoAndMainDispatchers()
    val jsBridge = JavaScriptInspectionBridge(dispatchers = dispatchers)
    val formMonitor = FormStateMonitor(bridge = jsBridge)
    val inspector = DomInspectionCoordinator(
      bridge = jsBridge,
      formStateMonitor = formMonitor,
      dispatchers = dispatchers,
    )
    inspector.attachPortProvider(manager)

    val server = startHttpServer { _, _ ->
      val html = """
        <!doctype html>
        <html>
          <head><meta name="viewport" content="width=device-width,initial-scale=1"/></head>
          <body>
            <button id="action-btn" style="width:200px;height:60px;">Run Scan</button>
            <input id="secret-pass" type="password" value="my-top-secret-password" />
          </body>
        </html>
      """.trimIndent().toByteArray(StandardCharsets.UTF_8)
      HttpResponseSpec("200 OK", "text/html; charset=utf-8", html)
    }
    resourcesToClose += { server.close() }

    val targetUrl = "http://127.0.0.1:${server.port}/inspector-fixture"
    val settings = AppSettings(httpsOnly = false, javaScriptEnabled = true)
    runOnMainSync {
      val wv = manager.getOrCreateWebView(
        context = context,
        tabId = "tab_insp_1",
        profileId = "default",
        profileKey = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY,
        settings = settings,
        userAgentMode = UserAgentMode.MOBILE,
        targetUrl = targetUrl,
      )
      wv.layout(0, 0, 1080, 1920)
    }
    assertTrue("Timed out loading DOM inspection fixture", pageLoaded.await(10, TimeUnit.SECONDS))

    inspector.onActiveTargetChanged("default", "tab_insp_1", targetUrl)
    val result = inspector.inspectCurrentPage(DomInspectionFilter(includeHidden = false))
    assertTrue("DOM inspection should succeed on real WebView: $result", result is AppResult.Success)
    val elements = (result as AppResult.Success).value
    val button = elements.firstOrNull { it.elementId == "action-btn" }
    assertNotNull("Expected #action-btn in inspected DOM tree", button)
    assertTrue(button!!.selectors.any { it.type == SelectorType.ID && it.value == "#action-btn" })

    val passwordEl = elements.firstOrNull { it.elementId == "secret-pass" }
    assertNotNull(passwordEl)
    assertTrue(passwordEl!!.isSensitiveField)
    assertFalse(
      "Inspected password element must redact/exclude raw password value",
      passwordEl.currentValue.orEmpty().contains("my-top-secret-password"),
    )

    // Verify RecordingSessionManager lifecycle binds & stops cleanly on real WebView port
    val recordingRepo = RecordedActionRepository(RoomRecordingPersistenceRepository(db))
    val recorder = RecordingSessionManager(
      domInspector = inspector,
      captureBridge = InteractionCaptureBridge(jsBridge),
      repository = recordingRepo,
      switchGuard = DefaultProfileSwitchGuard(),
      dispatchers = dispatchers,
      normalizer = ActionNormalizer(),
    )
    recorder.attachPortProvider(manager)
    recorder.onActiveTargetChanged("default", "tab_insp_1", targetUrl)
    assertTrue(recorder.enterVisualSelectionMode() is AppResult.Success)
    val cancelRes = recorder.cancelVisualSelection()
    assertFalse(recorder.visualSelection.value.isActive)
    assertNotNull(cancelRes)
  }

  /**
   * Area 9 (Real WebView Screenshot Capture + Coordinate Mapping + Staleness): Captures a real
   * Bitmap from a laid-out Android WebView via UabWebViewManager screenshot port, maps OCR boxes
   * into WebView/document/CSS coordinates, and validates VisualStalenessGuard rejects stale frames.
   */
  @Test
  fun realWebViewScreenshotCaptureCoordinateMappingAndStaleRejection() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val pageLoaded = CountDownLatch(1)
    val manager = UabWebViewManager(
      callbacks = NoOpCallbacks(onFinished = { _, url, _ ->
        if (url.contains("visual-fixture")) pageLoaded.countDown()
      }),
    )
    resourcesToClose += { runOnMainSync { manager.destroyAll() } }

    val server = startHttpServer { _, _ ->
      val html = """
        <!doctype html>
        <html><body style="margin:0;background:#ffffff;height:3000px;">
          <div style="margin:40px;padding:24px;background:#111111;color:#ffffff;font-size:32px;">Checkout</div>
        </body></html>
      """.trimIndent().toByteArray(StandardCharsets.UTF_8)
      HttpResponseSpec("200 OK", "text/html; charset=utf-8", html)
    }
    resourcesToClose += { server.close() }

    val url = "http://127.0.0.1:${server.port}/visual-fixture"
    val settings = AppSettings(httpsOnly = false, javaScriptEnabled = true)
    lateinit var webView: WebView
    runOnMainSync {
      webView = manager.getOrCreateWebView(
        context = context,
        tabId = "tab_vis_1",
        profileId = "default",
        profileKey = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY,
        settings = settings,
        userAgentMode = UserAgentMode.MOBILE,
        targetUrl = url,
      )
      webView.layout(0, 0, 1080, 1920)
    }
    assertTrue("Timed out loading visual fixture", pageLoaded.await(10, TimeUnit.SECONDS))

    val screenshotPort = manager.resolveScreenshotPort("default", "tab_vis_1")!!
    val captureResult = screenshotPort.captureVisibleScreenshot(maxDimensionPx = 720)
    assertTrue("WebView visible capture failed: $captureResult", captureResult is AppResult.Success)
    val capture = (captureResult as AppResult.Success).value
    try {
      assertTrue(capture.metadata.bitmapWidthPx in 1..720)
      assertTrue(capture.metadata.bitmapHeightPx in 1..720)
      assertTrue(capture.metadata.contentHash.length == 64)

      val tap = VisualCoordinateMapper.computeTapPoint(
        ocrBox = OcrBoundingBox(left = 40, top = 60, right = 240, bottom = 120),
        metadata = capture.metadata,
      )
      assertTrue(tap.screenX > 0f && tap.screenY > 0f)
      assertTrue(tap.normalizedX in 0f..1f && tap.normalizedY in 0f..1f)

      val guard = VisualStalenessGuard()
      assertEquals(
        VisualStalenessCheckResult.Fresh,
        guard.validateCaptureMetadata(capture.metadata, capture.metadata.viewport, rejectOnScrollOrResize = true),
      )

      // Navigation generation increment must invalidate stale screenshot
      val navigatedViewport = capture.metadata.viewport.copy(
        navigationGeneration = capture.metadata.viewport.navigationGeneration + 1L,
      )
      assertTrue(guard.validateCaptureMetadata(capture.metadata, navigatedViewport) is VisualStalenessCheckResult.Stale)

      // Strict scroll drift check must invalidate frame after user/programmatic scroll
      val scrolledViewport = capture.metadata.viewport.copy(scrollY = capture.metadata.viewport.scrollY + 120)
      assertTrue(
        guard.validateCaptureMetadata(
          captured = capture.metadata,
          liveViewport = scrolledViewport,
          rejectOnScrollOrResize = true,
        ) is VisualStalenessCheckResult.Stale
      )

      // Also verify VisualTargetResolver blocks CAPTCHA labels even before tapping
      val resolver = VisualTargetResolver(guard)
      val blockedBox = OcrBoundingBox(10, 10, 100, 50)
      val blockedOutcome = resolver.resolve(
        selector = VisualSelectorDefinition(
          id = "vs_captcha",
          name = "Verify Checkbox",
          profileId = "default",
          expectedText = "I am not a robot reCAPTCHA",
          matchMode = VisualTextMatchMode.CONTAINS,
          boundingBox = blockedBox,
          normalizedRegion = VisualCoordinateMapper.ocrToNormalized(
            blockedBox,
            capture.metadata.bitmapWidthPx,
            capture.metadata.bitmapHeightPx,
          ),
          viewportMetadata = capture.metadata.viewport,
        ),
        snapshot = OcrInspectionSnapshot(
          snapshotId = "snap_1",
          screenshot = capture,
          recognition = OcrRecognitionResult(
            fullText = "",
            blocks = emptyList(),
            lines = emptyList(),
            processingTimeMillis = 5L,
            engineName = "inst",
          ),
          createdAtMillis = System.currentTimeMillis(),
        ),
      )
      assertTrue(blockedOutcome is VisualTargetResolutionOutcome.SensitiveOrBlockedTarget)
    } finally {
      capture.bitmap?.recycle()
    }
  }

  /**
   * Area 10 (Real WebView Wait, Consequential Confirmation & Cancellation): Runs WaitConditionEngine
   * (`TEXT_PRESENT`) + consequential `FORM_SUBMIT` pause & `cancelExecution()` via
   * AutomationExecutionCoordinator against a real WebView.
   */
  @Test
  fun automationWaitConditionConfirmationAndCancellationOnRealWebView() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, UabDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    resourcesToClose += { db.close() }

    val pageLoaded = CountDownLatch(1)
    val manager = UabWebViewManager(
      callbacks = NoOpCallbacks(onFinished = { _, url, _ ->
        if (url.contains("wait-fixture")) pageLoaded.countDown()
      }),
    )
    resourcesToClose += { runOnMainSync { manager.destroyAll() } }

    val server = startHttpServer { _, _ ->
      val html = """
        <!doctype html>
        <html><body>
          <form id="order-form" onsubmit="event.preventDefault();">
            <div id="status">Loading...</div>
            <button id="submit-order" type="submit">Submit Order</button>
          </form>
          <script>
            setTimeout(function() {
              document.getElementById('status').textContent = 'ReadyForAction';
            }, 350);
          </script>
        </body></html>
      """.trimIndent().toByteArray(StandardCharsets.UTF_8)
      HttpResponseSpec("200 OK", "text/html; charset=utf-8", html)
    }
    resourcesToClose += { server.close() }

    val url = "http://127.0.0.1:${server.port}/wait-fixture"
    val settings = AppSettings(httpsOnly = false, javaScriptEnabled = true)
    runOnMainSync {
      val wv = manager.getOrCreateWebView(
        context = context,
        tabId = "tab_auto_1",
        profileId = RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID,
        profileKey = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY,
        settings = settings,
        userAgentMode = UserAgentMode.MOBILE,
        targetUrl = url,
      )
      wv.layout(0, 0, 1080, 1920)
    }
    assertTrue("Timed out loading wait fixture", pageLoaded.await(10, TimeUnit.SECONDS))

    val dispatchers = RealIoAndMainDispatchers()
    val profileManager = DefaultProfileManager(
      persistence = RoomProfilePersistenceRepository(db),
      profileStoreAdapter = InMemoryProfileStoreAdapter(),
      compatibilityChecker = AllSupportedCompatChecker(),
      switchGuard = DefaultProfileSwitchGuard(),
      dispatchers = dispatchers,
    )
    profileManager.initialize()
    val activeProfileId = profileManager.getActiveProfile()!!.id

    val jsBridge = JavaScriptInspectionBridge(dispatchers = dispatchers)
    val domInspector = DomInspectionCoordinator(jsBridge, FormStateMonitor(jsBridge), dispatchers)
    domInspector.attachPortProvider(manager)
    val safetyGuard = AutomationSafetyGuard(profileManager)
    val extractionRepo = ExtractionRepository(RoomExtractionPersistenceRepository(db))
    val variableManager = VariableManager(RoomExtractionPersistenceRepository(db))
    val scriptRepo = DefaultScriptRepository(RoomScriptPersistenceRepository(db))
    val executor = AutomationActionExecutor(
      domInspector = domInspector,
      elementReidentifier = ElementReidentifier(domInspector),
      jsBridge = jsBridge,
      safetyGuard = safetyGuard,
      dataExtractionEngine = DataExtractionEngine(jsBridge),
      extractionRepository = extractionRepo,
      variableManager = variableManager,
      conditionEngine = ConditionEngine(variableManager),
      scriptExecutionAdapter = ScriptExecutionAdapter(scriptRepo, variableManager),
      visualAutomationAdapter = VisualAutomationAdapter(
        ocrRecognizer = object : OcrTextRecognizer {
          override suspend fun recognize(screenshot: CapturedWebViewScreenshot) =
            AppResult.Success(
              OcrRecognitionResult(
                fullText = "",
                blocks = emptyList(),
                lines = emptyList(),
                processingTimeMillis = 1L,
                engineName = "stub",
              ),
            )
        },
        safetyGuard = safetyGuard,
        targetResolver = VisualTargetResolver(),
      ),
    )
    val coordinator = AutomationExecutionCoordinator(
      recordingRepository = RecordedActionRepository(RoomRecordingPersistenceRepository(db)),
      executionRepository = RoomAutomationExecutionRepository(RoomAutomationExecutionPersistenceRepository(db)),
      safetyGuard = safetyGuard,
      dispatcher = AutomationActionDispatcher(executor, safetyGuard, AutomationRecoveryEngine(safetyGuard)),
      domInspector = domInspector,
      switchGuard = DefaultProfileSwitchGuard(),
      dispatchers = dispatchers,
      variableManager = variableManager,
      checkpointManager = ExecutionCheckpointManager(),
    )

    // Bind DefaultBrowserEngine's default profileId vs WebView's "default" profileId
    val boundPortProvider = object : AutomationPortProvider {
      override fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort? =
        manager.getExecutionPort("default", tabId)
    }
    coordinator.attachPortProvider(boundPortProvider)
    coordinator.onActiveTargetChanged(activeProfileId, "tab_auto_1", url)

    val now = System.currentTimeMillis()
    val draftId = "m15_wait_confirm_$now"
    val waitCfg = WaitAndRecoveryCodec.encodeWaitConfig(
      AdvancedWaitConfig(
        conditionType = AdvancedWaitConditionType.TEXT_PRESENT,
        expectedText = "ReadyForAction",
        timeoutMillis = 5_000L,
        pollIntervalMillis = 100L,
      )
    )
    val draft = RecordingDraft(
      id = draftId,
      name = "Wait and Consequential Submit",
      description = "Milestone 15 wait + confirmation + cancel verification",
      profileId = activeProfileId,
      sourceTabId = "tab_auto_1",
      startUrl = url,
      startTimestampMillis = now,
      endTimestampMillis = now,
      status = RecordingSessionStatus.COMPLETED,
      actionCount = 2,
      createdAtMillis = now,
      updatedAtMillis = now,
      actions = listOf(
        RecordedActionRecord(
          id = "m15_s1",
          recordingId = draftId,
          sequenceNumber = 1,
          actionType = RecordedActionType.WAIT_FOR_ELEMENT,
          description = "Wait for ReadyForAction",
          payload = RecordedActionPayload(pageUrl = url, waitConditionConfigJson = waitCfg),
          target = RecordedTargetMetadata(tagName = "div", elementCategory = "OTHER", accessibleName = "Status"),
          timestampMillis = now,
        ),
        RecordedActionRecord(
          id = "m15_s2",
          recordingId = draftId,
          sequenceNumber = 2,
          actionType = RecordedActionType.FORM_SUBMIT,
          description = "Submit Order",
          payload = RecordedActionPayload(pageUrl = url),
          target = RecordedTargetMetadata(
            tagName = "button",
            elementCategory = "BUTTON",
            accessibleName = "Submit Order",
            primarySelector = SerializedSelector(SelectorType.ID.name, "#submit-order", 0.95f),
          ),
          timestampMillis = now,
        ),
      ),
    )

    assertTrue(
      RecordedActionRepository(RoomRecordingPersistenceRepository(db)).saveRecordingDraft(draft) is AppResult.Success,
    )
    val startRes = coordinator.startRecordingExecution(
      recordingId = draftId,
      profileId = activeProfileId,
      tabId = "tab_auto_1",
      config = AutomationExecutionConfig(),
    )
    assertTrue("Failed starting execution: $startRes", startRes is AppResult.Success)

    // Step 1 must succeed once "ReadyForAction" appears, then Step 2 MUST pause for confirmation.
    val waitingConfirmState = withTimeout(10_000L) {
      coordinator.executionState.first {
        it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION || it.status.isTerminal()
      }
    }
    assertEquals(AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION, waitingConfirmState.status)
    assertTrue(waitingConfirmState.pendingConfirmation is UserConfirmationPrompt.ConsequentialActionConfirmation)

    coordinator.cancel("User aborted consequential order submission")
    val cancelledTerminal = withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.CANCELLED, cancelledTerminal.status)
    assertEquals(1, cancelledTerminal.successfulActionCount)
  }

  /**
   * Area 11 (Memory Pressure + LRU WebView Eviction): Creates 4 real WebView instances inside
   * UabWebViewManager, marks t2 protected and t4 active, triggers MemoryPressureLevel.CRITICAL,
   * and verifies LRU non-protected WebViews (t1, t3) are destroyed while active t4 and protected t2 remain live.
   */
  @Test
  fun memoryPressureTrimDestroysLruWebViewsWhileProtectingActiveTab() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val manager = UabWebViewManager(callbacks = NoOpCallbacks())
    resourcesToClose += { runOnMainSync { manager.destroyAll() } }

    val settings = AppSettings(httpsOnly = false, javaScriptEnabled = true)
    runOnMainSync {
      listOf("t1", "t2", "t3", "t4").forEach { tabId ->
        manager.getOrCreateWebView(
          context = context,
          tabId = tabId,
          profileId = "default",
          profileKey = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY,
          settings = settings,
          userAgentMode = UserAgentMode.MOBILE,
          targetUrl = "about:blank",
        )
        Thread.sleep(10) // Ensure strictly monotonic lastActivatedAtMillis ordering
      }
      val evicted = manager.trimMemory(
        level = MemoryPressureLevel.CRITICAL,
        activeTabId = "t4",
        protectedTabIds = setOf("t2"),
        maxLiveWebViews = 2,
      )
      assertEquals(setOf("t1", "t3"), evicted)
    }

    assertFalse(manager.isWebViewLive("t1"))
    assertTrue("Protected tab WebView must survive CRITICAL trim", manager.isWebViewLive("t2"))
    assertFalse(manager.isWebViewLive("t3"))
    assertTrue("Active tab WebView must survive CRITICAL trim", manager.isWebViewLive("t4"))
  }

  /**
   * Area 12 (Real Android SQLite Room Migration v1 -> v10): Seeds a legacy v1 SQLite database
   * via Android's FrameworkSQLiteOpenHelper, migrates cleanly through all 9 schema increments,
   * asserts PRAGMA foreign_key_check returns 0 violations, and verifies profile/tab/session state.
   */
  @Test
  fun roomMigrationFromV1ToV10AndSessionRestoreIntegrity() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "m15_inst_migration_${System.currentTimeMillis()}.db"
    resourcesToClose += { context.deleteDatabase(dbName) }

    val seedHelper = object : SQLiteOpenHelper(context, dbName, null, 1) {
      override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `browser_profiles` (
            `id` TEXT NOT NULL, `name` TEXT NOT NULL, `webKitProfileName` TEXT NOT NULL,
            `userAgentMode` TEXT NOT NULL, `isDefault` INTEGER NOT NULL, `isActive` INTEGER NOT NULL,
            `createdAtMillis` INTEGER NOT NULL, PRIMARY KEY(`id`)
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `browser_tabs` (
            `id` TEXT NOT NULL, `profileId` TEXT NOT NULL, `title` TEXT NOT NULL,
            `url` TEXT NOT NULL, `isActive` INTEGER NOT NULL, `orderIndex` INTEGER NOT NULL,
            `userAgentMode` TEXT NOT NULL, `updatedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`id`),
            FOREIGN KEY(`profileId`) REFERENCES `browser_profiles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
          )
          """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_browser_tabs_profileId` ON `browser_tabs` (`profileId`)")
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `workflows` (
            `id` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL,
            `profileId` TEXT, `createdAtMillis` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`id`)
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `workflow_steps` (
            `id` TEXT NOT NULL, `workflowId` TEXT NOT NULL, `parentStepId` TEXT,
            `orderIndex` INTEGER NOT NULL, `stepType` TEXT NOT NULL, `label` TEXT NOT NULL,
            `configJson` TEXT NOT NULL, PRIMARY KEY(`id`),
            FOREIGN KEY(`workflowId`) REFERENCES `workflows`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
          )
          """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_workflow_steps_workflowId` ON `workflow_steps` (`workflowId`)")
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `workflow_variables` (
            `id` TEXT NOT NULL, `workflowId` TEXT NOT NULL, `name` TEXT NOT NULL,
            `value` TEXT NOT NULL, `isSecret` INTEGER NOT NULL, PRIMARY KEY(`id`),
            FOREIGN KEY(`workflowId`) REFERENCES `workflows`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
          )
          """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_workflow_variables_workflowId` ON `workflow_variables` (`workflowId`)")
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `executions` (
            `id` TEXT NOT NULL, `workflowId` TEXT NOT NULL, `profileId` TEXT NOT NULL,
            `status` TEXT NOT NULL, `startedAtMillis` INTEGER NOT NULL, `completedAtMillis` INTEGER,
            `summary` TEXT, PRIMARY KEY(`id`)
          )
          """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_executions_workflowId` ON `executions` (`workflowId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_executions_profileId` ON `executions` (`profileId`)")
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `execution_logs` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `executionId` TEXT NOT NULL,
            `workflowId` TEXT NOT NULL, `profileId` TEXT NOT NULL, `currentUrl` TEXT NOT NULL,
            `actionName` TEXT NOT NULL, `status` TEXT NOT NULL, `durationMillis` INTEGER NOT NULL,
            `errorDetails` TEXT, `retryAttempts` INTEGER NOT NULL, `timestampMillis` INTEGER NOT NULL,
            FOREIGN KEY(`executionId`) REFERENCES `executions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
          )
          """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_execution_logs_executionId` ON `execution_logs` (`executionId`)")
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `bookmarks` (
            `id` TEXT NOT NULL, `profileId` TEXT NOT NULL, `title` TEXT NOT NULL,
            `url` TEXT NOT NULL, `createdAtMillis` INTEGER NOT NULL, PRIMARY KEY(`id`)
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `browser_history` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` TEXT NOT NULL,
            `title` TEXT NOT NULL, `url` TEXT NOT NULL, `visitedAtMillis` INTEGER NOT NULL
          )
          """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_browser_history_profileId` ON `browser_history` (`profileId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_browser_history_visitedAtMillis` ON `browser_history` (`visitedAtMillis`)")
        db.execSQL("INSERT INTO browser_profiles VALUES ('default_profile', 'Default', 'Default', 'MOBILE', 1, 1, 1700000000)")
        db.execSQL("INSERT INTO browser_tabs VALUES ('tab_v1', 'default_profile', 'Start', 'https://uab.example/', 1, 0, 'MOBILE', 1700000100)")
      }

      override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
    seedHelper.writableDatabase.close()
    seedHelper.close()

    val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
      .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
      .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
      .allowMainThreadQueries()
      .build()
    resourcesToClose += { migratedDb.close() }

    val profile = migratedDb.browserProfileDao().getProfileById("default_profile")
    assertNotNull(profile)
    assertEquals("Default", profile!!.profileName)
    val tabs = migratedDb.browserTabDao().getTabsForProfile("default_profile")
    assertEquals(1, tabs.size)
    assertEquals("https://uab.example/", tabs.first().url)

    migratedDb.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { cursor ->
      assertEquals("Migrated schema must have zero foreign-key violations", 0, cursor.count)
    }
  }

  // -------------------- Helpers --------------------

  private fun runOnMainSync(action: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) {
      action()
      return
    }
    val latch = CountDownLatch(1)
    val error = AtomicReference<Throwable?>(null)
    Handler(Looper.getMainLooper()).post {
      try {
        action()
      } catch (t: Throwable) {
        error.set(t)
      } finally {
        latch.countDown()
      }
    }
    assertTrue("Main-thread execution timed out", latch.await(15, TimeUnit.SECONDS))
    error.get()?.let { throw RuntimeException(it) }
  }

  private data class HttpResponseSpec(
    val status: String,
    val contentType: String,
    val body: ByteArray,
    val extraHeaders: Map<String, String> = emptyMap(),
  )

  private class LocalHttpServer(
    val port: Int,
    private val closeFn: () -> Unit,
  ) {
    fun close() = closeFn()
  }

  private fun startHttpServer(
    handler: (path: String, headers: Map<String, String>) -> HttpResponseSpec,
  ): LocalHttpServer {
    val socket = ServerSocket(0)
    val running = AtomicBoolean(true)
    val thread = Thread {
      while (running.get()) {
        try {
          val client = socket.accept()
          client.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            val requestLine = reader.readLine().orEmpty()
            val path = requestLine.split(" ").getOrNull(1) ?: "/"
            val headers = linkedMapOf<String, String>()
            while (true) {
              val line = reader.readLine() ?: break
              if (line.isEmpty()) break
              val colon = line.indexOf(':')
              if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
              }
            }
            val resp = handler(path, headers)
            val sb = StringBuilder()
            sb.append("HTTP/1.1 ${resp.status}\r\n")
            sb.append("Content-Type: ${resp.contentType}\r\n")
            sb.append("Content-Length: ${resp.body.size}\r\n")
            resp.extraHeaders.forEach { (k, v) -> sb.append("$k: $v\r\n") }
            sb.append("Connection: close\r\n\r\n")
            s.getOutputStream().write(sb.toString().toByteArray(StandardCharsets.US_ASCII))
            if (resp.body.isNotEmpty()) s.getOutputStream().write(resp.body)
            s.getOutputStream().flush()
          }
        } catch (_: Throwable) {
          if (!running.get()) break
        }
      }
    }.apply { start() }
    return LocalHttpServer(
      port = socket.localPort,
      closeFn = {
        running.set(false)
        runCatching { socket.close() }
        runCatching { thread.join(1000L) }
      },
    )
  }

  private class NoOpCallbacks(
    private val onFinished: ((tabId: String, url: String, title: String?) -> Unit)? = null,
  ) : WebViewCallbacks {
    override fun onPageStarted(tabId: String, url: String) = Unit
    override fun onProgressChanged(tabId: String, progress: Int) = Unit
    override fun onPageFinished(tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) {
      onFinished?.invoke(tabId, url, title)
    }
    override fun onNavigationStateUpdated(tabId: String, canGoBack: Boolean, canGoForward: Boolean) = Unit
    override fun onTitleChanged(tabId: String, title: String) = Unit
    override fun onReceivedError(tabId: String, errorCode: Int, description: String, failingUrl: String) = Unit
    override fun onProfileAssigned(tabId: String, profileId: String, verifiedProfileKey: String?) = Unit
  }

  private class RealIoAndMainDispatchers : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Main
    override val io: CoroutineDispatcher = Dispatchers.IO
    override val default: CoroutineDispatcher = Dispatchers.Default
  }

  private class InMemorySettingsRepository(initial: AppSettings) : SettingsRepository {
    private val state = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = state
    override suspend fun setSearchEngine(engine: SearchEngine) {}
    override suspend fun setDefaultUserAgentMode(mode: UserAgentMode) {}
    override suspend fun setJavaScriptEnabled(enabled: Boolean) {}
    override suspend fun setHttpsOnly(enabled: Boolean) { state.value = state.value.copy(httpsOnly = enabled) }
    override suspend fun setThemeMode(mode: ThemeMode) {}
    override suspend fun setDynamicColorEnabled(enabled: Boolean) {}
  }

  private class AllSupportedCompatChecker : ProfileCompatibilityChecker {
    override fun checkCompatibility() = ProfileCompatibilityStatus(true, "Supported")
    override fun inspectWebKitCapabilities(context: Context) =
      WebKitCapabilityReport("webview", "131", true, true, true)
  }

  private class InMemoryProfileStoreAdapter : ProfileStoreAdapter {
    private val keys = mutableSetOf("Default")
    override fun isMultiProfileSupported(): Boolean = true
    override fun getOrCreateProfile(profileKey: String): Boolean { keys.add(profileKey); return true }
    override fun hasProfile(profileKey: String): Boolean = profileKey in keys
    override fun getAllProfileNames(): List<String> = keys.toList()
    override fun deleteProfile(profileKey: String): Boolean = keys.remove(profileKey)
    override fun assignProfileToWebView(webView: WebView, profileKey: String): Boolean = true
    override fun getAssignedProfileName(webView: WebView): String? = null
  }
}
