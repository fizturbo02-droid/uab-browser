package com.uab.inspector

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Narrow, lifecycle-aware bridge boundary around an active Android WebView.
 * Avoids exposing any @JavascriptInterface native bridge to untrusted page scripts.
 */
interface InspectionWebViewPort {
  val tabId: String
  val profileId: String
  val currentUrl: String
  val navigationGeneration: Long
  val isDestroyed: Boolean
  val isJavaScriptEnabled: Boolean

  /**
   * Optional bridge for inspecting, recording, and executing actions inside cross-origin
   * subframes (e.g., embedded Flow Tools) via AndroidX WebKit WebMessageListener.
   */
  val subframeBridge: SubframeBridgePort?
    get() = null

  fun evaluateJavascript(script: String, onResult: (String?) -> Unit)
}

/**
 * Resolves the live InspectionWebViewPort for a given (profileId, tabId) or active tab.
 */
interface InspectionPortProvider {
  fun getPort(profileId: String, tabId: String): InspectionWebViewPort?
}

/**
 * Android WebView implementation of InspectionWebViewPort.
 * Safe to query metadata properties (currentUrl, isJavaScriptEnabled, isDestroyed,
 * navigationGeneration) from background automation/inspection coroutines without triggering
 * Android WebView main-thread affinity violations.
 */
class AndroidWebViewInspectionPort(
  private val webView: WebView,
  override val tabId: String,
  override val profileId: String,
  private val urlProvider: () -> String,
  private val generationProvider: () -> Long,
  private val destroyedProvider: () -> Boolean,
  private val javaScriptEnabledProvider: (() -> Boolean)? = null,
  override val subframeBridge: SubframeBridgePort? = null,
) : InspectionWebViewPort {

  private fun isOnMainThread(): Boolean {
    val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull() ?: return true
    return Looper.myLooper() == mainLooper
  }

  override val currentUrl: String
    get() {
      if (isDestroyed) return ""
      if (isOnMainThread()) {
        val live = runCatching { webView.url }.getOrNull().orEmpty()
        if (live.isNotBlank()) return live
      }
      return urlProvider()
    }

  override val navigationGeneration: Long
    get() = generationProvider()

  override val isDestroyed: Boolean
    get() = destroyedProvider()

  override val isJavaScriptEnabled: Boolean
    get() {
      if (isDestroyed) return false
      if (isOnMainThread()) {
        val live = runCatching { webView.settings.javaScriptEnabled }.getOrNull()
        if (live != null) return live
      }
      return javaScriptEnabledProvider?.invoke() ?: false
    }

  override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
    if (isDestroyed) {
      onResult(null)
      return
    }
    val invokeOnMain = Runnable {
      if (isDestroyed) {
        onResult(null)
        return@Runnable
      }
      try {
        webView.evaluateJavascript(script) { value ->
          onResult(value)
        }
      } catch (_: Throwable) {
        onResult(null)
      }
    }
    if (isOnMainThread()) {
      invokeOnMain.run()
    } else {
      val handler = webView.handler ?: Handler(Looper.getMainLooper())
      if (!handler.post(invokeOnMain)) {
        onResult(null)
      }
    }
  }
}

/**
 * Executes inspection scripts asynchronously on the Android WebView UI thread via
 * evaluateJavascript with strict timeout, cancellation, navigation-generation, profile,
 * tab, and destruction validation.
 */
class JavaScriptInspectionBridge(
  private val dispatchers: DispatcherProvider,
) {

  suspend fun evaluateScript(
    port: InspectionWebViewPort,
    script: String,
    expectedProfileId: String,
    expectedTabId: String,
    timeoutMillis: Long = 8_000L,
    allowNavigation: Boolean = false,
  ): AppResult<String?> = withContext(dispatchers.main) {
    if (port.isDestroyed) {
      return@withContext AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.WebViewDestroyed)
      )
    }
    if (port.profileId != expectedProfileId) {
      return@withContext AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.ProfileSwitched)
      )
    }
    if (port.tabId != expectedTabId) {
      return@withContext AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.StaleNavigation)
      )
    }
    if (!port.isJavaScriptEnabled) {
      return@withContext AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.JavaScriptDisabled, retryable = false)
      )
    }

    val startGeneration = port.navigationGeneration
    val safeTimeout = timeoutMillis.coerceIn(500L, 30_000L)

    try {
      var timedOut = true
      var rawOutput: String? = null
      val completed = withTimeoutOrNull(safeTimeout) {
        suspendCancellableCoroutine { cont ->
          port.evaluateJavascript(script) { result ->
            if (cont.isActive) {
              rawOutput = result
              cont.resume(Unit)
            }
          }
        }
        timedOut = false
        true
      }

      if (completed == null || timedOut) {
        return@withContext AppResult.Failure(
          InspectionErrorHandler.toUabError(InspectionFailureReason.Timeout(safeTimeout))
        )
      }

      if (port.isDestroyed) {
        return@withContext AppResult.Failure(
          InspectionErrorHandler.toUabError(InspectionFailureReason.WebViewDestroyed)
        )
      }
      if (port.profileId != expectedProfileId) {
        return@withContext AppResult.Failure(
          InspectionErrorHandler.toUabError(InspectionFailureReason.ProfileSwitched)
        )
      }
      if (port.tabId != expectedTabId || (!allowNavigation && port.navigationGeneration != startGeneration)) {
        return@withContext AppResult.Failure(
          InspectionErrorHandler.toUabError(InspectionFailureReason.StaleNavigation)
        )
      }

      AppResult.Success(rawOutput)
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (t: Throwable) {
      AppResult.Failure(InspectionErrorHandler.fromThrowable(t))
    }
  }
}
