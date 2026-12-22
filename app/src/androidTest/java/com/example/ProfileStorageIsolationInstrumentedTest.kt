package com.example

import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * On-device / emulator integration test verifying real Chromium ProfileStore isolation of
 * cookies and localStorage across Profile A and Profile B against a local loopback HTTP server.
 */
@RunWith(AndroidJUnit4::class)
class ProfileStorageIsolationInstrumentedTest {

  private lateinit var serverSocket: ServerSocket
  private lateinit var serverThread: Thread
  @Volatile private var running = true
  private var port = 0

  private val profileAKey = "uab_test_isolation_a_${System.currentTimeMillis()}"
  private val profileBKey = "uab_test_isolation_b_${System.currentTimeMillis()}"

  @Before
  fun startLocalServer() {
    serverSocket = ServerSocket(0)
    port = serverSocket.localPort
    serverThread = Thread {
      val html = """
        <!doctype html>
        <html>
          <head><title>UAB Isolation Probe</title></head>
          <body><h1>Isolation Probe</h1></body>
        </html>
      """.trimIndent().toByteArray(StandardCharsets.UTF_8)

      while (running) {
        try {
          val socket = serverSocket.accept()
          socket.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            while (true) {
              val line = reader.readLine() ?: break
              if (line.isEmpty()) break
            }
            val headers =
              "HTTP/1.1 200 OK\r\n" +
                "Content-Type: text/html; charset=utf-8\r\n" +
                "Content-Length: ${html.size}\r\n" +
                "Connection: close\r\n\r\n"
            s.getOutputStream().write(headers.toByteArray(StandardCharsets.US_ASCII))
            s.getOutputStream().write(html)
            s.getOutputStream().flush()
          }
        } catch (_: Exception) {
          if (!running) break
        }
      }
    }.apply { start() }
  }

  @After
  fun tearDown() {
    running = false
    runCatching { serverSocket.close() }
    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
      runOnMainSync {
        val store = ProfileStore.getInstance()
        runCatching { store.deleteProfile(profileAKey) }
        runCatching { store.deleteProfile(profileBKey) }
      }
    }
  }

  @Test
  fun profileA_and_profileB_have_isolated_cookies_and_localStorage() {
    assumeTrue(
      "WebView MULTI_PROFILE not supported on this provider",
      WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE),
    )

    val testUrl = "http://127.0.0.1:$port/"

    // 1 & 2. Profile A: open local origin, write localStorage + cookie, reload, verify retention
    runWebViewInProfile(profileAKey, testUrl) { wv, latchRef ->
      evalJs(
        wv,
        "localStorage.setItem('uab_token', 'alpha_123'); document.cookie = 'uab_session=alpha_cookie; path=/';",
      )
      reloadAndWait(wv, latchRef)
      val lsA = evalJs(wv, "localStorage.getItem('uab_token')")
      val cookieA = evalJs(wv, "document.cookie")
      assertEquals("\"alpha_123\"", lsA)
      assertTrue("Expected alpha_cookie in Profile A cookie, got $cookieA", cookieA.contains("uab_session=alpha_cookie"))
    }

    // 3, 4 & 5. Profile B: open same origin, confirm A's values are unreadable, write distinct values & reload
    runWebViewInProfile(profileBKey, testUrl) { wv, latchRef ->
      val lsInitial = evalJs(wv, "localStorage.getItem('uab_token')")
      val cookieInitial = evalJs(wv, "document.cookie")
      assertEquals("Profile A localStorage leaked into Profile B: $lsInitial", "null", lsInitial)
      assertFalse("Profile A cookie leaked into Profile B: $cookieInitial", cookieInitial.contains("alpha_cookie"))

      evalJs(
        wv,
        "localStorage.setItem('uab_token', 'beta_999'); document.cookie = 'uab_session=beta_cookie; path=/';",
      )
      reloadAndWait(wv, latchRef)
      val lsB = evalJs(wv, "localStorage.getItem('uab_token')")
      val cookieB = evalJs(wv, "document.cookie")
      assertEquals("\"beta_999\"", lsB)
      assertTrue("Expected beta_cookie in Profile B cookie, got $cookieB", cookieB.contains("uab_session=beta_cookie"))
    }

    // 6. Switching back to Profile A restores Profile A's original values without Profile B leakage
    runWebViewInProfile(profileAKey, testUrl) { wv, _ ->
      val lsA = evalJs(wv, "localStorage.getItem('uab_token')")
      val cookieA = evalJs(wv, "document.cookie")
      assertEquals("\"alpha_123\"", lsA)
      assertTrue(cookieA.contains("uab_session=alpha_cookie"))
      assertFalse(cookieA.contains("beta_cookie"))
    }

    // 7. Profile B retains its own values independently after switching back from Profile A
    runWebViewInProfile(profileBKey, testUrl) { wv, _ ->
      val lsB = evalJs(wv, "localStorage.getItem('uab_token')")
      val cookieB = evalJs(wv, "document.cookie")
      assertEquals("\"beta_999\"", lsB)
      assertTrue(cookieB.contains("uab_session=beta_cookie"))
      assertFalse(cookieB.contains("alpha_cookie"))
    }
  }

  private fun runWebViewInProfile(
    profileKey: String,
    url: String,
    block: (WebView, AtomicReference<CountDownLatch>) -> Unit,
  ) {
    lateinit var webView: WebView
    val loadLatchRef = AtomicReference(CountDownLatch(1))
    val loadErrorRef = AtomicReference<String?>(null)
    runOnMainSync {
      val context = ApplicationProvider.getApplicationContext<android.content.Context>()
      val store = ProfileStore.getInstance()
      store.getOrCreateProfile(profileKey)
      webView = WebView(context).apply {
        WebViewCompat.setProfile(this, profileKey)
        assertEquals(profileKey, WebViewCompat.getProfile(this).name)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        webViewClient = object : WebViewClient() {
          override fun onPageFinished(view: WebView?, loadedUrl: String?) {
            loadLatchRef.get().countDown()
          }

          override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?,
          ) {
            if (request?.isForMainFrame == true) {
              loadErrorRef.compareAndSet(null, "${error?.errorCode}: ${error?.description}")
            }
          }
        }
        loadUrl(url)
      }
    }
    assertTrue("Timed out loading $url", loadLatchRef.get().await(10, TimeUnit.SECONDS))
    assertNull("Local HTTP server load error: ${loadErrorRef.get()}", loadErrorRef.get())
    val title = evalJs(webView, "document.title")
    assertEquals("\"UAB Isolation Probe\"", title)
    try {
      block(webView, loadLatchRef)
    } finally {
      runOnMainSync { webView.destroy() }
    }
  }

  private fun reloadAndWait(webView: WebView, latchRef: AtomicReference<CountDownLatch>) {
    val reloadLatch = CountDownLatch(1)
    latchRef.set(reloadLatch)
    runOnMainSync { webView.reload() }
    assertTrue("Timed out reloading", reloadLatch.await(10, TimeUnit.SECONDS))
  }

  private fun evalJs(webView: WebView, script: String): String {
    var result = ""
    val latch = CountDownLatch(1)
    runOnMainSync {
      webView.evaluateJavascript(script) { value ->
        result = value ?: ""
        latch.countDown()
      }
    }
    assertTrue("Timed out evaluating JS", latch.await(5, TimeUnit.SECONDS))
    return result
  }

  private fun runOnMainSync(action: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) {
      action()
      return
    }
    val latch = CountDownLatch(1)
    Handler(Looper.getMainLooper()).post {
      try {
        action()
      } finally {
        latch.countDown()
      }
    }
    assertTrue("Main-thread execution timed out", latch.await(10, TimeUnit.SECONDS))
  }
}
