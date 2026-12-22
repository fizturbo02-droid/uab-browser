package com.example

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.di.UabAppContainer
import com.uab.browser.BrowserDownloadCoordinator
import com.uab.browser.BrowserFileSecurityPolicy
import com.uab.browser.DefaultBrowserEngine
import com.uab.browser.DownloadDestinationWriter
import com.uab.browser.DownloadStreamResponse
import com.uab.browser.DownloadTransport
import com.uab.browser.HttpUrlConnectionDownloadTransport
import com.uab.browser.MemoryPressureLevel
import com.uab.browser.UabWebViewManager
import com.uab.browser.WebViewCallbacks
import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.core.SearchEngine
import com.uab.core.ThemeMode
import com.uab.core.UserAgentMode
import com.uab.core.WebKitCapabilityReport
import com.uab.inspector.DomElementParser
import com.uab.profiles.DefaultProfileManager
import com.uab.profiles.DefaultProfileSwitchGuard
import com.uab.profiles.ProfileCompatibilityChecker
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileKeySanitizer
import com.uab.profiles.ProfileStoreAdapter
import com.uab.scripting.ScriptErrorCategory
import com.uab.scripting.ScriptRuntimeOutcome
import com.uab.scripting.ScriptValue
import com.uab.scripting.UabScriptInterpreter
import com.uab.storage.UabDatabase
import com.uab.storage.repository.AppSettings
import com.uab.storage.repository.RoomBrowserFilePersistenceRepository
import com.uab.storage.repository.RoomBrowserPersistenceRepository
import com.uab.storage.repository.RoomProfilePersistenceRepository
import com.uab.storage.repository.SettingsRepository
import com.uab.visual.CapturedWebViewScreenshot
import com.uab.visual.NormalizedRect
import com.uab.visual.OcrBoundingBox
import com.uab.visual.OcrInspectionSnapshot
import com.uab.visual.OcrRecognitionResult
import com.uab.visual.OcrTextLine
import com.uab.visual.ScreenshotCaptureMetadata
import com.uab.visual.ViewportMetadata
import com.uab.visual.VisualCoordinateMapper
import com.uab.visual.VisualSelectorDefinition
import com.uab.visual.VisualTargetResolutionOutcome
import com.uab.visual.VisualTargetResolver
import com.uab.visual.VisualTextMatchMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

/**
 * Milestone 15 JVM / Robolectric security PoCs and baseline performance benchmarks.
 *
 * All timings printed here are JVM / Robolectric host baselines — NOT physical hardware or GPU
 * ML Kit measurements, which remain pending on-device instrumentation runs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone15PerformanceAndSecurityTest {

  @Test
  fun `PoC cross-origin download redirect strips Cookie header while preserving same-origin header`() = runBlocking {
    val originCookies = CopyOnWriteArrayList<String>()
    val redirectedCookies = CopyOnWriteArrayList<String>()

    val secondOrigin = startTestServer { _, headers ->
      redirectedCookies += headers["cookie"].orEmpty()
      HttpReply("200 OK", "text/plain", "FINAL_DATA".toByteArray())
    }
    val firstOrigin = startTestServer { path, headers ->
      originCookies += headers["cookie"].orEmpty()
      if (path.startsWith("/hop1")) {
        HttpReply(
          status = "302 Found",
          contentType = "text/plain",
          body = ByteArray(0),
          headers = mapOf("Location" to "http://127.0.0.1:${secondOrigin.port}/hop2/file.txt"),
        )
      } else {
        HttpReply("200 OK", "text/plain", "DIRECT".toByteArray())
      }
    }

    try {
      val transport = HttpUrlConnectionDownloadTransport()
      val response = transport.openStream(
        url = "http://127.0.0.1:${firstOrigin.port}/hop1",
        userAgent = "UAB-Audit/1.0",
        httpsOnly = false,
        cookieHeader = "session=ultra_sensitive_cookie",
      )
      val payload = response.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
      response.closeConnection()

      assertEquals("FINAL_DATA", payload)
      assertEquals(listOf("session=ultra_sensitive_cookie"), originCookies)
      assertEquals(listOf(""), redirectedCookies)
    } finally {
      firstOrigin.close()
      secondOrigin.close()
    }
  }

  @Test
  fun `PoC insecure subframe under httpsOnly does not overwrite main WebView URL and destroyed tab suppresses callbacks`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val pageFinishedCalls = AtomicInteger(0)
    val callbacks = object : WebViewCallbacks {
      override fun onPageStarted(tabId: String, url: String) = Unit
      override fun onProgressChanged(tabId: String, progress: Int) = Unit
      override fun onPageFinished(tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) {
        pageFinishedCalls.incrementAndGet()
      }
      override fun onNavigationStateUpdated(tabId: String, canGoBack: Boolean, canGoForward: Boolean) = Unit
      override fun onTitleChanged(tabId: String, title: String) = Unit
      override fun onReceivedError(tabId: String, errorCode: Int, description: String, failingUrl: String) = Unit
      override fun onProfileAssigned(tabId: String, profileId: String, verifiedProfileKey: String?) = Unit
    }

    val manager = UabWebViewManager(
      callbacks = callbacks,
      profileStoreAdapter = FakeProfileStoreAdapter(),
    )
    val webView = manager.getOrCreateWebView(
      context = context,
      tabId = "tab_sec_1",
      profileId = "default",
      profileKey = ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY,
      settings = AppSettings(httpsOnly = true, javaScriptEnabled = true),
      userAgentMode = UserAgentMode.MOBILE,
      targetUrl = "https://safe.example.com/main",
    )

    val shadowWebView = Shadows.shadowOf(webView)
    val client = shadowWebView.webViewClient
    val urlHistoryBefore = shadowWebView.lastLoadedUrl

    // Subframe HTTP request must be blocked without calling view.loadUrl() on main frame
    val subframeHttpRequest = object : WebResourceRequest {
      override fun getUrl(): Uri = Uri.parse("http://tracker.insecure.example/frame.html")
      override fun isForMainFrame(): Boolean = false
      override fun isRedirect(): Boolean = false
      override fun hasGesture(): Boolean = false
      override fun getMethod(): String = "GET"
      override fun getRequestHeaders(): MutableMap<String, String> = mutableMapOf()
    }
    assertTrue(client.shouldOverrideUrlLoading(webView, subframeHttpRequest))
    assertEquals(urlHistoryBefore, shadowWebView.lastLoadedUrl)

    // After destroyTab(), stale client callbacks must be ignored
    manager.destroyTab("tab_sec_1")
    client.onPageFinished(webView, "https://safe.example.com/stale")
    assertEquals(0, pageFinishedCalls.get())
    manager.destroyAll()
  }

  @Test
  fun `PoC script sandbox enforces infinite loop guard and download URL redaction strips secrets`() = runBlocking {
    val loopRes = UabScriptInterpreter.execute(
      sourceCode = """
        let acc = 0
        for each idx in slice(range_placeholder, 0, 10) {
          acc = acc + 1
        }
        return acc
      """.trimIndent(),
    )
    assertTrue(loopRes is ScriptRuntimeOutcome.Failed)

    val sandboxLimitRes = UabScriptInterpreter.execute(
      sourceCode = """
        let total = 0
        for each n in items {
          total = total + n
        }
        return total
      """.trimIndent(),
      inputSnapshot = mapOf(
        "items" to ScriptValue.ArrayVal((1..50).map { ScriptValue.NumberVal(it.toBigDecimal()) }),
      ),
      maxIterationsPerLoop = 10,
    )
    assertTrue(sandboxLimitRes is ScriptRuntimeOutcome.Failed)
    assertEquals(
      ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
      (sandboxLimitRes as ScriptRuntimeOutcome.Failed).issue.category,
    )

    val sanitized = BrowserFileSecurityPolicy.sanitizeUrlForStorage(
      "https://api.example.com/export.csv?page=2&token=secret_abc_123&api_key=AIzaSySecretKey",
    )
    assertFalse(sanitized.contains("secret_abc_123"))
    assertFalse(sanitized.contains("AIzaSySecretKey"))
    assertTrue(sanitized.contains("token=[REDACTED]"))
    assertTrue(sanitized.contains("page=2"))
  }

  @Test
  fun `Milestone 15 JVM and Robolectric performance benchmarks`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val runtime = Runtime.getRuntime()
    val heapBeforeKb = (runtime.totalMemory() - runtime.freeMemory()) / 1024L

    // 1. App container + in-memory Room DB initialization timing
    val db = Room.inMemoryDatabaseBuilder(context, UabDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    val appInitNs = measureNanoTime {
      UabAppContainer(context)
      RoomProfilePersistenceRepository(db).ensureDefaultProfile("SUPPORTED")
    }

    // 2. 20-tab creation, persistence checkpoint & CRITICAL memory pressure eviction timing
    val dispatchers = UnconfinedTestDispatcherProvider()
    val settingsRepo = BenchmarkSettingsRepo(AppSettings(httpsOnly = false, maxTabsPerProfile = 25, maxLiveWebViewsPerProfile = 4))
    val profileManager = DefaultProfileManager(
      persistence = RoomProfilePersistenceRepository(db),
      profileStoreAdapter = FakeProfileStoreAdapter(),
      compatibilityChecker = FakeCompatChecker(),
      switchGuard = DefaultProfileSwitchGuard(),
      dispatchers = dispatchers,
    )
    val engine = DefaultBrowserEngine(
      persistence = RoomBrowserPersistenceRepository(db),
      settingsRepository = settingsRepo,
      profileManager = profileManager,
      switchGuard = DefaultProfileSwitchGuard(),
      dispatchers = dispatchers,
    )
    engine.initialize()
    val tabLifecycleNs = measureNanoTime {
      repeat(19) { idx ->
        engine.openNewTab("https://bench.example.com/page/$idx", activate = idx == 18)
      }
      engine.enforceMemoryBudget(MemoryPressureLevel.CRITICAL)
      engine.persistCleanPauseCheckpoint()
    }
    assertEquals(20, engine.tabs.value.size)

    // 3. Dense 200-element DOM payload parsing timing
    val elementsJson = (1..200).joinToString(",") { idx ->
      """
      {
        "nodeId":"n_$idx",
        "tagName":"button",
        "elementId":"btn_$idx",
        "category":"BUTTON",
        "accessibleName":"Action $idx",
        "textPreview":"Button $idx",
        "isInteractive":true,
        "isVisible":true,
        "bounds":{"left":10,"top":${idx * 40},"width":180,"height":36},
        "selectors":[{"type":"ID","value":"#btn_$idx","confidence":0.95,"isVerifiedUnique":true,"matchCount":1}]
      }
      """.trimIndent()
    }
    val rawInspection = """
      {
        "requestId":"bench_req_1",
        "sessionId":"bench_sess_1",
        "mode":"FULL_PAGE",
        "pageState":{
          "url":"https://bench.example.com/",
          "title":"Benchmark",
          "readyState":"complete",
          "documentWidth":1080,
          "documentHeight":8400,
          "viewportWidth":1080,
          "viewportHeight":1920,
          "scrollX":0,
          "scrollY":0,
          "devicePixelRatio":3.0
        },
        "elements":[$elementsJson],
        "frames":[],
        "warnings":[]
      }
    """.trimIndent()
    var parsedElementCount = 0
    val domParseNs = measureNanoTime {
      val parsed = DomElementParser.parseInspectionResult(
        rawEvalOutput = rawInspection,
        expectedRequestId = "bench_req_1",
        profileId = "default",
        tabId = "bench_tab",
      )
      parsedElementCount = (parsed as AppResult.Success).value.elements.size
    }
    assertEquals(200, parsedElementCount)

    // 4. Visual OCR resolution + coordinate projection across 100 OCR lines
    val viewport = ViewportMetadata(1080, 1920, 0, 120, 3f, 3f, "https://bench.example.com/", 1L, "wv_1", 10_000L)
    val metadata = ScreenshotCaptureMetadata(1080, 1920, 1f, 1f, "a".repeat(64), viewport)
    val ocrLines = (1..100).map { idx ->
      val top = (idx * 18).coerceAtMost(1880)
      val box = OcrBoundingBox(40, top, 340, top + 16)
      OcrTextLine(
        id = "l_$idx",
        blockId = "b_${idx / 5}",
        text = if (idx == 77) "Proceed to Summary" else "Catalog Entry $idx",
        boundingBox = box,
        normalizedBounds = VisualCoordinateMapper.ocrToNormalized(box, 1080, 1920),
        confidence = 0.94f,
      )
    }
    val snapshot = OcrInspectionSnapshot(
      snapshotId = "snap_bench",
      screenshot = CapturedWebViewScreenshot(bitmap = null, metadata = metadata),
      recognition = OcrRecognitionResult(
        fullText = ocrLines.joinToString("\n") { it.text },
        blocks = emptyList(),
        lines = ocrLines,
        processingTimeMillis = 12L,
        engineName = "bench",
      ),
      createdAtMillis = 10_000L,
    )
    val selector = VisualSelectorDefinition(
      id = "vs_bench",
      name = "Summary CTA",
      profileId = "default",
      expectedText = "Proceed to Summary",
      matchMode = VisualTextMatchMode.EXACT,
      boundingBox = OcrBoundingBox(40, 77 * 18, 340, 77 * 18 + 16),
      normalizedRegion = NormalizedRect(0.03f, 0.71f, 0.32f, 0.73f),
      viewportMetadata = viewport,
    )
    val resolver = VisualTargetResolver()
    var resolvedPointOk = false
    val visualResolveNs = measureNanoTime {
      val outcome = resolver.resolve(selector, snapshot, liveViewport = viewport, nowMillis = 10_500L)
      resolvedPointOk = outcome is VisualTargetResolutionOutcome.Resolved
    }
    assertTrue(resolvedPointOk)

    // 5. UAB Script parse + static validation + 250-item loop benchmark
    val scriptSource = """
      let sum = 0
      for each v in rows {
        sum = sum + toNumber(v)
      }
      return round(sum / count(rows), 2)
    """.trimIndent()
    val scriptInput = mapOf(
      "rows" to ScriptValue.ArrayVal((1..250).map { ScriptValue.NumberVal(it.toBigDecimal()) }),
    )
    var scriptOutcome: ScriptRuntimeOutcome? = null
    val scriptNs = measureNanoTime {
      scriptOutcome = UabScriptInterpreter.execute(scriptSource, scriptInput)
    }
    assertTrue(scriptOutcome is ScriptRuntimeOutcome.Succeeded)

    // 6. 256 KB stream transfer + Room download persistence benchmark
    val payloadBytes = ByteArray(256 * 1024) { (it % 127).toByte() }
    val outBuffer = ByteArrayOutputStream(payloadBytes.size)
    val dlScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val dlCoord = BrowserDownloadCoordinator(
      persistence = RoomBrowserFilePersistenceRepository(db),
      transport = object : DownloadTransport {
        override suspend fun openStream(url: String, userAgent: String?, httpsOnly: Boolean, cookieHeader: String?) =
          DownloadStreamResponse(ByteArrayInputStream(payloadBytes), payloadBytes.size.toLong(), "application/octet-stream", {})
      },
      destinationWriter = object : DownloadDestinationWriter {
        override suspend fun openOutputStream(destinationUri: Uri) = outBuffer
      },
      dispatchers = dispatchers,
      httpsOnlyProvider = { false },
      scope = dlScope,
    )
    val dlNs = measureNanoTime {
      val req = dlCoord.onDownloadRequested("default", "t1", "https://bench.example.com/archive.zip", null, null, "application/zip", payloadBytes.size.toLong())!!
      val job = dlCoord.startApprovedDownload(req.requestId, Uri.parse("content://bench.documents/archive.zip"))!!
      job.join()
    }
    assertEquals(payloadBytes.size, outBuffer.size())

    val heapAfterKb = (runtime.totalMemory() - runtime.freeMemory()) / 1024L
    db.close()

    println(
      buildString {
        appendLine("MILESTONE15_JVM_BENCHMARKS:")
        appendLine("  container_room_init_ms=${"%.2f".format(appInitNs / 1_000_000.0)}")
        appendLine("  tabs_20_open_trim_checkpoint_ms=${"%.2f".format(tabLifecycleNs / 1_000_000.0)}")
        appendLine("  dom_parse_200_elements_ms=${"%.2f".format(domParseNs / 1_000_000.0)}")
        appendLine("  visual_resolve_100_lines_ms=${"%.2f".format(visualResolveNs / 1_000_000.0)}")
        appendLine("  uab_script_250_loop_ms=${"%.2f".format(scriptNs / 1_000_000.0)}")
        appendLine("  download_256kb_stream_ms=${"%.2f".format(dlNs / 1_000_000.0)}")
        appendLine("  jvm_heap_delta_kb=${heapAfterKb - heapBeforeKb}")
      },
    )
  }

  // -------------------- Helpers --------------------

  private data class HttpReply(
    val status: String,
    val contentType: String,
    val body: ByteArray,
    val headers: Map<String, String> = emptyMap(),
  )

  private class ServerHandle(val port: Int, val close: () -> Unit)

  private fun startTestServer(handler: (String, Map<String, String>) -> HttpReply): ServerHandle {
    val socket = ServerSocket(0)
    val running = AtomicBoolean(true)
    val thread = Thread {
      while (running.get()) {
        try {
          socket.accept().use { client ->
            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
            val reqLine = reader.readLine().orEmpty()
            val path = reqLine.split(" ").getOrNull(1) ?: "/"
            val headers = linkedMapOf<String, String>()
            while (true) {
              val line = reader.readLine() ?: break
              if (line.isEmpty()) break
              val idx = line.indexOf(':')
              if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
            val reply = handler(path, headers)
            val head = buildString {
              append("HTTP/1.1 ${reply.status}\r\n")
              append("Content-Type: ${reply.contentType}\r\n")
              append("Content-Length: ${reply.body.size}\r\n")
              reply.headers.forEach { (k, v) -> append("$k: $v\r\n") }
              append("Connection: close\r\n\r\n")
            }
            client.getOutputStream().write(head.toByteArray(StandardCharsets.US_ASCII))
            if (reply.body.isNotEmpty()) client.getOutputStream().write(reply.body)
            client.getOutputStream().flush()
          }
        } catch (_: Throwable) {
          if (!running.get()) break
        }
      }
    }.apply { start() }
    return ServerHandle(socket.localPort) {
      running.set(false)
      runCatching { socket.close() }
      runCatching { thread.join(1000L) }
    }
  }

  private class UnconfinedTestDispatcherProvider : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Unconfined
    override val io: CoroutineDispatcher = Dispatchers.Unconfined
    override val default: CoroutineDispatcher = Dispatchers.Unconfined
  }

  private class BenchmarkSettingsRepo(initial: AppSettings) : SettingsRepository {
    private val state = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = state
    override suspend fun setSearchEngine(engine: SearchEngine) {}
    override suspend fun setDefaultUserAgentMode(mode: UserAgentMode) {}
    override suspend fun setJavaScriptEnabled(enabled: Boolean) {}
    override suspend fun setHttpsOnly(enabled: Boolean) { state.value = state.value.copy(httpsOnly = enabled) }
    override suspend fun setThemeMode(mode: ThemeMode) {}
    override suspend fun setDynamicColorEnabled(enabled: Boolean) {}
  }

  private class FakeCompatChecker : ProfileCompatibilityChecker {
    override fun checkCompatibility() = ProfileCompatibilityStatus(true, "Supported")
    override fun inspectWebKitCapabilities(context: Context) = WebKitCapabilityReport("webview", "131", true, true, true)
  }

  private class FakeProfileStoreAdapter : ProfileStoreAdapter {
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
