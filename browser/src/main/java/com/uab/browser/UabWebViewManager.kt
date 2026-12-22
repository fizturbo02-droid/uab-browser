package com.uab.browser

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.net.Uri
import android.net.http.SslError
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.uab.automation.AutomationPortProvider
import com.uab.automation.AutomationWebViewPort
import com.uab.automation.InteractionMechanism
import com.uab.automation.NativeTapDispatchResult
import com.uab.automation.UserActivationVerificationStatus
import com.uab.core.AppResult
import com.uab.core.UabError
import com.uab.core.UrlNormalizer
import com.uab.core.UserAgentMode
import com.uab.diagnostics.DiagnosticSeverity
import com.uab.diagnostics.InMemoryDiagnosticsLogger
import com.uab.inspector.AndroidWebViewInspectionPort
import com.uab.inspector.InspectionPortProvider
import com.uab.inspector.InspectionWebViewPort
import com.uab.profiles.AndroidXWebKitProfileStoreAdapter
import com.uab.profiles.LiveWebViewRegistry
import com.uab.profiles.ProfileStoreAdapter
import com.uab.storage.repository.AppSettings
import android.util.Base64
import com.uab.visual.CapturedWebViewScreenshot
import com.uab.visual.ViewportMetadata
import com.uab.visual.WebViewScreenshotCapturer
import com.uab.visual.WebViewScreenshotPort
import com.uab.visual.WebViewScreenshotPortProvider
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

interface WebViewCallbacks {
  fun onPageStarted(tabId: String, url: String)
  fun onProgressChanged(tabId: String, progress: Int)
  fun onPageFinished(tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean)
  fun onNavigationStateUpdated(tabId: String, canGoBack: Boolean, canGoForward: Boolean)
  fun onTitleChanged(tabId: String, title: String)
  fun onReceivedError(tabId: String, errorCode: Int, description: String, failingUrl: String)
  fun onProfileAssigned(tabId: String, profileId: String, verifiedProfileKey: String?)
}

/**
 * Controlled Android WebView execution port for Milestone 5 / 5.1.
 * Binds strictly to one WebView instance identity, profile, and tab.
 *
 * Interaction mechanism guarantees & boundaries (Milestone 5.1 audit):
 * 1. Android MotionEvent dispatch (`dispatchNativeTapDetailed`):
 *    - Constructs paired ACTION_DOWN + ACTION_UP `MotionEvent`s with `InputDevice.SOURCE_TOUCHSCREEN`
 *      and monotonic non-future timestamps on the bound WebView's UI thread and delivers them through
 *      `webView.dispatchTouchEvent(...)`.
 *    - Guarantees truthful reporting of Android View acceptance (`downAccepted && upAccepted`),
 *      destroyed-WebView rejection, viewport bounds clamping, and guaranteed `MotionEvent.recycle()`.
 *    - Does NOT guarantee that the tap hit the expected DOM element (layout shift/occlusion can occur),
 *      nor that Chromium marks the resulting DOM click as `Event.isTrusted == true`, nor that
 *      transient browser user activation (`navigator.userActivation`) is granted.
 * 2. JavaScript-generated mouse/click events (`AutomationScriptProvider.buildControlledClickScript`):
 *    - Dispatched through `evaluateJavascript` (`dispatchEvent(new MouseEvent(...))` + `el.click()`).
 *    - Always produces synthetic DOM events (`Event.isTrusted == false`).
 * 3. Browser-trusted user activation:
 *    - Never assumed by `dispatchNativeTapDetailed`. Reported as `UserActivationVerificationStatus.UNVERIFIED`
 *      until post-action DOM probing observes actual DOM event delivery and `Event.isTrusted`.
 */
class AndroidWebViewAutomationPort(
  private val webView: WebView,
  private val delegate: InspectionWebViewPort,
  override val webViewInstanceId: String,
  private val loadingProvider: () -> Boolean,
) : AutomationWebViewPort, InspectionWebViewPort by delegate {

  companion object {
    private const val SYNTHETIC_TAP_DURATION_MS = 30L
  }

  override val isLoading: Boolean
    get() = loadingProvider()

  override val supportsNativeTap: Boolean
    get() = !isDestroyed && webView.width > 0 && webView.height > 0

  override fun dispatchNativeTap(
    normalizedX: Float,
    normalizedY: Float,
    onResult: (Boolean) -> Unit,
  ) {
    dispatchNativeTapDetailed(normalizedX, normalizedY) { result ->
      onResult(result.dispatched)
    }
  }

  override fun dispatchNativeTapDetailed(
    normalizedX: Float,
    normalizedY: Float,
    onResult: (NativeTapDispatchResult) -> Unit,
  ) {
    if (isDestroyed) {
      onResult(
        NativeTapDispatchResult(
          dispatched = false,
          failureReason = "Bound WebView is already destroyed.",
        )
      )
      return
    }
    if (webView.width <= 0 || webView.height <= 0) {
      onResult(
        NativeTapDispatchResult(
          dispatched = false,
          failureReason = "WebView viewport has zero dimensions (${webView.width}x${webView.height}).",
        )
      )
      return
    }
    val uiHandler = webView.handler ?: Handler(Looper.getMainLooper())
    val posted = uiHandler.post {
      if (isDestroyed || webView.width <= 0 || webView.height <= 0) {
        onResult(
          NativeTapDispatchResult(
            dispatched = false,
            failureReason = if (isDestroyed) "WebView was destroyed before tap execution." else "WebView dimensions became invalid.",
          )
        )
        return@post
      }
      val x = (normalizedX.coerceIn(0f, 1f) * webView.width).coerceIn(1f, (webView.width - 1).coerceAtLeast(1).toFloat())
      val y = (normalizedY.coerceIn(0f, 1f) * webView.height).coerceIn(1f, (webView.height - 1).coerceAtLeast(1).toFloat())
      val upTime = SystemClock.uptimeMillis()
      val downTime = (upTime - SYNTHETIC_TAP_DURATION_MS).coerceAtLeast(0L)
      var downEvent: MotionEvent? = null
      var upEvent: MotionEvent? = null
      var downAccepted = false
      var upAccepted = false
      var errorReason: String? = null
      try {
        downEvent = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0).apply {
          source = InputDevice.SOURCE_TOUCHSCREEN
        }
        upEvent = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0).apply {
          source = InputDevice.SOURCE_TOUCHSCREEN
        }
        downAccepted = webView.dispatchTouchEvent(downEvent)
        upAccepted = webView.dispatchTouchEvent(upEvent)
        if (!downAccepted || !upAccepted) {
          errorReason = "WebView.dispatchTouchEvent rejected touch gesture (downAccepted=$downAccepted, upAccepted=$upAccepted)."
        }
      } catch (t: Throwable) {
        errorReason = "Exception during WebView MotionEvent dispatch: ${t.message ?: t::class.java.simpleName}"
      } finally {
        downEvent?.recycle()
        upEvent?.recycle()
      }
      onResult(
        NativeTapDispatchResult(
          dispatched = downAccepted && upAccepted,
          downAccepted = downAccepted,
          upAccepted = upAccepted,
          mechanism = InteractionMechanism.NATIVE_WEBVIEW_MOTION_EVENT,
          userActivationStatus = UserActivationVerificationStatus.UNVERIFIED,
          failureReason = errorReason,
        )
      )
    }
    if (!posted) {
      onResult(
        NativeTapDispatchResult(
          dispatched = false,
          failureReason = "Failed to post MotionEvent dispatch onto WebView UI queue.",
        )
      )
    }
  }

  override fun getLiveViewportMetadata(): ViewportMetadata {
    val onMainThread = runCatching { Looper.myLooper() == Looper.getMainLooper() }.getOrDefault(false)
    val density = webView.resources?.displayMetrics?.density?.takeIf { it > 0f } ?: 1f
    @Suppress("DEPRECATION")
    val webScale = if (onMainThread) {
      runCatching { webView.scale }.getOrDefault(density).takeIf { it > 0f } ?: density
    } else {
      density
    }
    val resolvedUrl = currentUrl.ifBlank {
      if (onMainThread) runCatching { webView.url }.getOrNull().orEmpty() else ""
    }
    return ViewportMetadata(
      widthPx = webView.width,
      heightPx = webView.height,
      scrollX = webView.scrollX,
      scrollY = webView.scrollY,
      density = density,
      scale = webScale,
      pageUrl = resolvedUrl,
      navigationGeneration = navigationGeneration,
      webViewInstanceId = webViewInstanceId,
      capturedAtMillis = System.currentTimeMillis(),
    )
  }

  override suspend fun captureVisibleScreenshot(
    maxDimensionPx: Int,
  ): AppResult<CapturedWebViewScreenshot> {
    if (isDestroyed) {
      return AppResult.Failure(
        UabError.Execution("Cannot capture screenshot: bound WebView has been destroyed."),
      )
    }
    return WebViewScreenshotCapturer.captureVisibleWebView(
      webView = webView,
      webViewInstanceId = webViewInstanceId,
      navigationGeneration = navigationGeneration,
      pageUrlOverride = currentUrl,
      maxDimensionPx = maxDimensionPx,
    )
  }

  override val supportsNavigation: Boolean
    get() = !isDestroyed

  override fun loadUrl(url: String): Boolean {
    if (isDestroyed || !UrlNormalizer.isValidHttpOrHttpsUrl(url)) return false
    val uiHandler = webView.handler ?: Handler(Looper.getMainLooper())
    return uiHandler.post {
      if (!isDestroyed) {
        webView.loadUrl(url)
      }
    }
  }
}

class AndroidWebViewScreenshotPort(
  private val automationPort: AutomationWebViewPort,
) : WebViewScreenshotPort {
  override val profileId: String get() = automationPort.profileId
  override val tabId: String get() = automationPort.tabId
  override val webViewInstanceId: String get() = automationPort.webViewInstanceId

  override fun getLiveViewportMetadata(): ViewportMetadata =
    automationPort.getLiveViewportMetadata() ?: ViewportMetadata(
      widthPx = 0,
      heightPx = 0,
      pageUrl = automationPort.currentUrl,
      navigationGeneration = automationPort.navigationGeneration,
      webViewInstanceId = automationPort.webViewInstanceId,
      capturedAtMillis = System.currentTimeMillis(),
    )

  override suspend fun captureVisibleScreenshot(
    maxDimensionPx: Int,
  ): AppResult<CapturedWebViewScreenshot> = automationPort.captureVisibleScreenshot(maxDimensionPx)
}

data class ManagedWebViewEntry(
  val webView: WebView,
  val tabId: String,
  val profileId: String,
  val profileKey: String,
  val defaultUserAgent: String,
  val webViewInstanceId: String,
  val navigationGeneration: AtomicLong = AtomicLong(0L),
  val destroyed: AtomicBoolean = AtomicBoolean(false),
  val loading: AtomicBoolean = AtomicBoolean(false),
  val javaScriptEnabled: AtomicBoolean = AtomicBoolean(true),
  val userAgentMode: AtomicReference<UserAgentMode> = AtomicReference(UserAgentMode.MOBILE),
  val lastUrl: AtomicReference<String> = AtomicReference(""),
  val pendingMainFrameUrl: AtomicReference<String?> = AtomicReference(null),
  val lastActivatedAtMillis: AtomicLong = AtomicLong(System.currentTimeMillis()),
  val inspectionPort: InspectionWebViewPort,
  val executionPort: AutomationWebViewPort,
  val screenshotPort: WebViewScreenshotPort,
  val subframeBridge: WebViewSubframeBridge,
)

class UabWebViewManager(
  private val callbacks: WebViewCallbacks,
  private val profileStoreAdapter: ProfileStoreAdapter = AndroidXWebKitProfileStoreAdapter(),
  private val onUserInteraction: ((profileId: String, tabId: String) -> Unit)? = null,
  private val onTabDestroyed: ((profileId: String, tabId: String) -> Unit)? = null,
  private val onVisualSnapshotInvalidated: ((profileId: String, tabId: String, reason: String) -> Unit)? = null,
  private val fileUploadCoordinator: BrowserFileUploadCoordinator? = null,
  private val downloadCoordinator: BrowserDownloadCoordinator? = null,
  private val permissionCoordinator: BrowserPermissionCoordinator? = null,
  private val dialogCoordinator: BrowserDialogCoordinator? = null,
  private val diagnosticsLogger: InMemoryDiagnosticsLogger? = null,
) : LiveWebViewRegistry, InspectionPortProvider, AutomationPortProvider, WebViewScreenshotPortProvider {

  companion object {
    private val CHROME_VERSION_REGEX = Regex("""Chrome/(\d+)\.""")
    private const val FALLBACK_CHROME_MAJOR = "135"
    private const val MAX_BLOB_DOWNLOAD_BYTES = 10L * 1024L * 1024L

    internal fun isAllowedBlobNavigation(
      rawUrl: String?,
      isForMainFrame: Boolean,
      httpsOnly: Boolean,
    ): Boolean = UrlNormalizer.isSafeBlobNavigationUrl(
      rawUrl = rawUrl,
      isForMainFrame = isForMainFrame,
      httpsOnly = httpsOnly,
    )

    internal fun extractChromeMajorVersion(defaultUa: String): String =
      CHROME_VERSION_REGEX.find(defaultUa)?.groupValues?.getOrNull(1) ?: FALLBACK_CHROME_MAJOR

    internal fun buildDesktopUserAgent(defaultUa: String): String {
      val major = extractChromeMajorVersion(defaultUa)
      return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
    }

    internal val NO_CACHE_RELOAD_HEADERS: Map<String, String> = mapOf(
      "Cache-Control" to "no-cache",
      "Pragma" to "no-cache",
    )

    private val DESKTOP_FORCE_QUERY_PARAMS = setOf("app", "persist_app", "desktop", "nomobile")

    /**
     * Rewrites common mobile subdomains (m.*, mobile.*, *.m.wikipedia.org) to their desktop host
     * when switching a live tab into Desktop View so servers don't stay locked on the mobile site.
     */
    internal fun rewriteUrlForDesktopMode(rawUrl: String): String? {
      if (rawUrl.isBlank() || rawUrl == UrlNormalizer.INTERNAL_HOME_URL) return null
      val parsed = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return null
      val scheme = parsed.scheme?.lowercase() ?: return null
      if (scheme != "http" && scheme != "https") return null
      val host = parsed.host?.lowercase() ?: return null
      val newHost = when {
        host.contains(".m.") -> host.replaceFirst(".m.", ".")
        host.startsWith("m.") && host.count { it == '.' } >= 2 -> "www.${host.removePrefix("m.")}"
        host.startsWith("mobile.") && host.count { it == '.' } >= 2 -> "www.${host.removePrefix("mobile.")}"
        else -> return null
      }
      val authority = if (parsed.port > 0) "$newHost:${parsed.port}" else newHost
      return parsed.buildUpon().encodedAuthority(authority).build().toString()
    }

    /**
     * Strips desktop-forcing query parameters (e.g. app=desktop, persist_app=1) when switching
     * back to Mobile View so servers return their mobile layout immediately.
     */
    internal fun rewriteUrlForMobileMode(rawUrl: String): String? {
      if (rawUrl.isBlank() || rawUrl == UrlNormalizer.INTERNAL_HOME_URL) return null
      val parsed = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return null
      val scheme = parsed.scheme?.lowercase() ?: return null
      if (scheme != "http" && scheme != "https") return null
      val queryNames = runCatching { parsed.queryParameterNames }.getOrNull().orEmpty()
      if (queryNames.isEmpty()) return null

      var removedAny = false
      val builder = parsed.buildUpon().clearQuery()
      for (name in queryNames) {
        val values = parsed.getQueryParameters(name)
        val lower = name.lowercase()
        val isDesktopForceParam = lower in DESKTOP_FORCE_QUERY_PARAMS && values.any {
          it.equals("desktop", ignoreCase = true) || it == "1" || it.equals("true", ignoreCase = true)
        }
        val isDesktopViewParam = lower == "view" && values.any { it.equals("desktop", ignoreCase = true) }
        if (isDesktopForceParam || isDesktopViewParam) {
          removedAny = true
        } else {
          values.forEach { value -> builder.appendQueryParameter(name, value) }
        }
      }
      return if (removedAny) builder.build().toString() else null
    }

    /**
     * Resolves the URL to load when switching a live tab between Desktop and Mobile View.
     * Returns null for non-web / internal URLs so callers can fall back to reload().
     */
    internal fun resolveUrlForModeSwitch(rawUrl: String, targetMode: UserAgentMode): String? {
      if (rawUrl.isBlank() || rawUrl == UrlNormalizer.INTERNAL_HOME_URL) return null
      val parsed = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return null
      val scheme = parsed.scheme?.lowercase() ?: return null
      if (scheme != "http" && scheme != "https") return null
      return when (targetMode) {
        UserAgentMode.DESKTOP -> rewriteUrlForDesktopMode(rawUrl) ?: rawUrl
        UserAgentMode.MOBILE -> rewriteUrlForMobileMode(rawUrl) ?: rawUrl
      }
    }

    /**
     * Determines whether an SslError callback belongs to the active main-frame document
     * rather than a third-party iframe, ad tracker, or subresource request.
     *
     * Note: callers MUST always invoke handler.cancel() regardless of this result.
     */
    internal fun isMainFrameSslError(
      failingUrl: String?,
      currentWebViewUrl: String?,
      lastMainFrameUrl: String?,
      pendingMainFrameUrl: String?,
    ): Boolean {
      val target = failingUrl?.trim().orEmpty()
      if (target.isEmpty()) {
        return !pendingMainFrameUrl.isNullOrBlank()
      }
      if (!pendingMainFrameUrl.isNullOrBlank()) {
        if (urlsReferToSameDocument(target, pendingMainFrameUrl, allowWwwAlias = true)) {
          return true
        }
        return false
      }
      val activeMainUrl = currentWebViewUrl?.trim().orEmpty().ifBlank { lastMainFrameUrl?.trim().orEmpty() }
      if (activeMainUrl.isEmpty() || activeMainUrl == UrlNormalizer.INTERNAL_HOME_URL) {
        return true
      }
      return urlsReferToSameDocument(target, activeMainUrl, allowWwwAlias = false)
    }

    private fun urlsReferToSameDocument(
      first: String,
      second: String,
      allowWwwAlias: Boolean,
    ): Boolean {
      if (first.equals(second, ignoreCase = true)) return true
      val a = runCatching { Uri.parse(first) }.getOrNull() ?: return false
      val b = runCatching { Uri.parse(second) }.getOrNull() ?: return false
      val hostA = a.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
      val hostB = b.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
      val hostMatches = hostA == hostB ||
        (allowWwwAlias && hostA.removePrefix("www.") == hostB.removePrefix("www."))
      if (!hostMatches) return false
      val pathA = a.path.orEmpty().trimEnd('/').ifEmpty { "/" }
      val pathB = b.path.orEmpty().trimEnd('/').ifEmpty { "/" }
      return pathA.equals(pathB, ignoreCase = true)
    }

    internal const val DESKTOP_VIEWPORT_SCRIPT = """
      (function() {
        try {
          var vw = 1280;
          var screenW = Math.min((window.screen && window.screen.width) || 360, window.outerWidth || 360);
          var scale = screenW > 0 ? Math.max(0.25, Math.min(1.0, screenW / vw)) : 0.3;
          var content = 'width=' + vw + ', initial-scale=' + scale.toFixed(3) + ', minimum-scale=0.2, maximum-scale=5.0, user-scalable=yes';
          var meta = document.querySelector('meta[name="viewport"]');
          if (!meta) {
            meta = document.createElement('meta');
            meta.name = 'viewport';
            var head = document.head || document.documentElement;
            if (head) head.appendChild(meta);
          }
          if (meta) {
            if (!meta.hasAttribute('data-uab-orig-viewport')) {
              meta.setAttribute('data-uab-orig-viewport', meta.getAttribute('content') || '');
            }
            meta.setAttribute('data-uab-mode', 'desktop');
            meta.setAttribute('content', content);
          }
          window.dispatchEvent(new Event('resize'));
        } catch (e) {}
      })();
    """

    internal const val MOBILE_VIEWPORT_SCRIPT = """
      (function() {
        try {
          var meta = document.querySelector('meta[name="viewport"]');
          var defaultMobile = 'width=device-width, initial-scale=1.0, maximum-scale=5.0, user-scalable=yes';
          if (!meta) {
            meta = document.createElement('meta');
            meta.name = 'viewport';
            var head = document.head || document.documentElement;
            if (head) head.appendChild(meta);
          }
          if (meta) {
            var orig = meta.getAttribute('data-uab-orig-viewport');
            meta.setAttribute('content', (orig && orig.trim().length > 0) ? orig : defaultMobile);
            meta.removeAttribute('data-uab-mode');
            meta.removeAttribute('data-uab-orig-viewport');
          }
          if (window.scrollX) {
            window.scrollTo(0, window.scrollY || 0);
          }
          window.dispatchEvent(new Event('resize'));
        } catch (e) {}
      })();
    """
  }

  private val managedWebViews = mutableMapOf<String, ManagedWebViewEntry>()

  @Volatile
  private var currentSettings: AppSettings = AppSettings()

  fun getOrCreateWebView(
    context: Context,
    tabId: String,
    profileId: String,
    profileKey: String,
    settings: AppSettings,
    userAgentMode: UserAgentMode,
    targetUrl: String,
  ): WebView {
    val existing = managedWebViews[tabId]
    if (existing != null) {
      check(existing.profileId == profileId && existing.profileKey == profileKey) {
        "WebView isolation violation: attempted to reuse WebView of profile ${existing.profileId} for $profileId."
      }
      val existingCtx = existing.webView.context
      if (existingCtx is MutableContextWrapper && context !is Application && existingCtx.baseContext !== context) {
        existingCtx.baseContext = context
      }
      existing.lastActivatedAtMillis.set(System.currentTimeMillis())
      applySettings(existing, settings, userAgentMode)
      return existing.webView
    }

    val webView = WebView(context).apply {
      layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
      )
    }

    // Assign and verify profile BEFORE attachment to view hierarchy or any page load.
    val isDefaultProfile = profileKey == com.uab.profiles.ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY
    val multiProfileSupported = profileStoreAdapter.isMultiProfileSupported()
    if (!isDefaultProfile && !multiProfileSupported) {
      webView.destroy()
      throw IllegalStateException(
        "WebView isolation violation: cannot create non-default WebView ($profileKey) without MULTI_PROFILE support."
      )
    }

    var verifiedKey: String? = null
    if (multiProfileSupported) {
      val assigned = profileStoreAdapter.assignProfileToWebView(webView, profileKey)
      verifiedKey = profileStoreAdapter.getAssignedProfileName(webView)
      if (!isDefaultProfile && (!assigned || verifiedKey != profileKey)) {
        webView.destroy()
        throw IllegalStateException(
          "WebView isolation violation: failed to bind and verify profile '$profileKey' (assigned=$assigned, verified=$verifiedKey)."
        )
      }
    }
    callbacks.onProfileAssigned(tabId, profileId, verifiedKey)

    val defaultUa = webView.settings.userAgentString
    val webViewInstanceId = "${tabId}_${UUID.randomUUID()}"
    val navGeneration = AtomicLong(0L)
    val destroyedFlag = AtomicBoolean(false)
    val loadingFlag = AtomicBoolean(false)
    val jsEnabledFlag = AtomicBoolean(settings.javaScriptEnabled)
    val lastUrlRef = AtomicReference(targetUrl)
    val subframeBridge = WebViewSubframeBridge(
      profileId = profileId,
      tabId = tabId,
      onSubframeEventReceived = { onUserInteraction?.invoke(profileId, tabId) },
    )
    val inspectionPort = AndroidWebViewInspectionPort(
      webView = webView,
      tabId = tabId,
      profileId = profileId,
      urlProvider = { lastUrlRef.get().orEmpty() },
      generationProvider = { navGeneration.get() },
      destroyedProvider = { destroyedFlag.get() },
      javaScriptEnabledProvider = { jsEnabledFlag.get() },
      subframeBridge = subframeBridge,
    )
    val executionPort = AndroidWebViewAutomationPort(
      webView = webView,
      delegate = inspectionPort,
      webViewInstanceId = webViewInstanceId,
      loadingProvider = { loadingFlag.get() },
    )

    val entry = ManagedWebViewEntry(
      webView = webView,
      tabId = tabId,
      profileId = profileId,
      profileKey = profileKey,
      defaultUserAgent = defaultUa,
      webViewInstanceId = webViewInstanceId,
      navigationGeneration = navGeneration,
      destroyed = destroyedFlag,
      loading = loadingFlag,
      javaScriptEnabled = jsEnabledFlag,
      lastUrl = lastUrlRef,
      inspectionPort = inspectionPort,
      executionPort = executionPort,
      screenshotPort = AndroidWebViewScreenshotPort(executionPort),
      subframeBridge = subframeBridge,
    )
    managedWebViews[tabId] = entry

    configureWebView(entry, settings, userAgentMode)

    if (targetUrl != UrlNormalizer.INTERNAL_HOME_URL && targetUrl.isNotBlank()) {
      navGeneration.incrementAndGet()
      val effectiveUrl = if (userAgentMode == UserAgentMode.DESKTOP) {
        rewriteUrlForDesktopMode(targetUrl) ?: targetUrl
      } else {
        targetUrl
      }
      entry.lastUrl.set(effectiveUrl)
      entry.pendingMainFrameUrl.set(effectiveUrl)
      webView.loadUrl(effectiveUrl)
    }
    return webView
  }

  override fun getPort(profileId: String, tabId: String): InspectionWebViewPort? {
    val entry = managedWebViews[tabId] ?: return null
    if (entry.profileId != profileId || entry.destroyed.get()) return null
    return entry.inspectionPort
  }

  override fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort? {
    val entry = managedWebViews[tabId] ?: return null
    if (entry.profileId != profileId || entry.destroyed.get()) return null
    return entry.executionPort
  }

  override fun resolveScreenshotPort(profileId: String, tabId: String): WebViewScreenshotPort? {
    val entry = managedWebViews[tabId] ?: return null
    if (entry.profileId != profileId || entry.destroyed.get()) return null
    return entry.screenshotPort
  }

  fun verifyAssignedProfile(tabId: String, expectedProfileKey: String): Boolean {
    val entry = managedWebViews[tabId] ?: return false
    if (!profileStoreAdapter.isMultiProfileSupported()) return false
    return profileStoreAdapter.getAssignedProfileName(entry.webView) == expectedProfileKey
  }

  fun getActiveManagedTabIds(): Set<String> = managedWebViews.keys.toSet()

  fun isWebViewLive(tabId: String): Boolean {
    val entry = managedWebViews[tabId] ?: return false
    return !entry.destroyed.get()
  }

  fun getLiveWebViewCountForProfile(profileId: String): Int =
    managedWebViews.values.count { it.profileId == profileId && !it.destroyed.get() }

  fun markTabActivated(tabId: String) {
    managedWebViews[tabId]?.lastActivatedAtMillis?.set(System.currentTimeMillis())
  }

  fun getNavigationGeneration(profileId: String, tabId: String): Long? {
    val entry = managedWebViews[tabId] ?: return null
    if (entry.profileId != profileId || entry.destroyed.get()) return null
    return entry.navigationGeneration.get()
  }

  override fun hasLiveWebViewsForProfile(profileId: String): Boolean =
    managedWebViews.values.any { it.profileId == profileId }

  override fun releaseProfileReferences(profileId: String) {
    destroyWebViewsForProfile(profileId)
  }

  fun pauseWebViewsForProfile(profileId: String) {
    val profileKeys = linkedSetOf<String>()
    managedWebViews.values
      .filter { it.profileId == profileId }
      .forEach { entry ->
        profileKeys += entry.profileKey
        entry.webView.stopLoading()
        entry.webView.onPause()
      }
    profileKeys.forEach(profileStoreAdapter::flushCookies)
  }

  fun destroyWebViewsForProfile(profileId: String) {
    val tabIds = managedWebViews.values
      .filter { it.profileId == profileId }
      .map { it.tabId }
    tabIds.forEach(::destroyTab)
  }

  /**
   * Safely tears down a single tab's WebView to reclaim memory while keeping tab metadata intact.
   * Refuses if the tab is protected (active automation, recording, or active file/dialog callbacks).
   */
  fun suspendTab(
    profileId: String,
    tabId: String,
    isProtected: Boolean = false,
  ): Boolean {
    if (isProtected) return false
    val entry = managedWebViews[tabId] ?: return true
    if (entry.profileId != profileId) return false
    destroyTab(tabId)
    return true
  }

  /**
   * Evicts least-recently-used non-active, non-protected WebViews under memory pressure or when
   * exceeding `maxLiveWebViews`. Never touches protected tabs or active automation/file callbacks.
   */
  fun trimMemory(
    level: MemoryPressureLevel,
    activeTabId: String?,
    protectedTabIds: Set<String>,
    maxLiveWebViews: Int = 4,
  ): Set<String> {
    val targetLiveCap = when (level) {
      MemoryPressureLevel.CRITICAL -> 1
      MemoryPressureLevel.LOW -> maxLiveWebViews.coerceIn(1, 2)
      MemoryPressureLevel.MODERATE -> maxLiveWebViews.coerceAtLeast(1)
    }

    val liveEntries = managedWebViews.values
      .filter { !it.destroyed.get() }
      .sortedBy { it.lastActivatedAtMillis.get() }

    val evicted = linkedSetOf<String>()
    var remainingLiveCount = liveEntries.size

    for (entry in liveEntries) {
      if (entry.tabId == activeTabId || entry.tabId in protectedTabIds) continue
      val shouldEvict = when (level) {
        MemoryPressureLevel.CRITICAL -> true
        MemoryPressureLevel.LOW, MemoryPressureLevel.MODERATE -> remainingLiveCount > targetLiveCap
      }
      if (!shouldEvict) break
      destroyTab(entry.tabId)
      evicted += entry.tabId
      remainingLiveCount--
    }

    if (level == MemoryPressureLevel.CRITICAL) {
      managedWebViews.values
        .filter { !it.destroyed.get() && it.tabId !in protectedTabIds }
        .forEach { it.webView.freeMemory() }
    }
    return evicted
  }

  suspend fun captureSafeTabThumbnail(
    tab: BrowserTabState,
    isPageFormDirty: Boolean = false,
    maxDimensionPx: Int = 320,
  ): TabThumbnailEntry {
    if (tab.isHomePage || tab.isSuspended || tab.error != null) {
      return TabThumbnailEntry(
        tabId = tab.id,
        profileId = tab.profileId,
        status = TabThumbnailStatus.NONE,
      )
    }
    val sensitiveReason = TabSensitivityClassifier.evaluateSensitivityReason(
      tab = tab,
      isPageFormDirty = isPageFormDirty,
    )
    if (sensitiveReason != null) {
      return TabThumbnailEntry(
        tabId = tab.id,
        profileId = tab.profileId,
        status = TabThumbnailStatus.SENSITIVE_REDACTED,
        bitmap = null,
        redactionReason = sensitiveReason,
      )
    }

    val entry = managedWebViews[tab.id]
    if (entry == null || entry.profileId != tab.profileId || entry.destroyed.get()) {
      return TabThumbnailEntry(
        tabId = tab.id,
        profileId = tab.profileId,
        status = TabThumbnailStatus.NONE,
      )
    }

    return when (val capture = entry.executionPort.captureVisibleScreenshot(maxDimensionPx)) {
      is AppResult.Success -> TabThumbnailEntry(
        tabId = tab.id,
        profileId = tab.profileId,
        status = TabThumbnailStatus.AVAILABLE,
        bitmap = capture.value.bitmap,
        capturedAtMillis = System.currentTimeMillis(),
      )
      is AppResult.Failure -> TabThumbnailEntry(
        tabId = tab.id,
        profileId = tab.profileId,
        status = TabThumbnailStatus.NONE,
      )
    }
  }

  fun executeCommand(command: BrowserCommand, settings: AppSettings) {
    when (command) {
      is BrowserCommand.PauseProfileWebViews -> {
        pauseWebViewsForProfile(command.profileId)
        return
      }
      is BrowserCommand.DestroyProfileWebViews -> {
        destroyWebViewsForProfile(command.profileId)
        return
      }
      is BrowserCommand.DestroyTab -> {
        destroyTab(command.tabId)
        return
      }
      is BrowserCommand.SuspendTab -> {
        suspendTab(command.profileId, command.tabId, isProtected = false)
        return
      }
      is BrowserCommand.TrimMemory -> {
        trimMemory(
          level = command.level,
          activeTabId = command.activeTabId,
          protectedTabIds = command.protectedTabIds,
          maxLiveWebViews = command.maxLiveWebViews,
        )
        return
      }
      is BrowserCommand.LoadUrl -> {
        val entry = managedWebViews[command.tabId] ?: return
        entry.lastActivatedAtMillis.set(System.currentTimeMillis())
        entry.navigationGeneration.incrementAndGet()
        entry.lastUrl.set(command.url)
        entry.pendingMainFrameUrl.set(command.url)
        entry.webView.loadUrl(command.url)
      }
      is BrowserCommand.GoBack -> {
        val entry = managedWebViews[command.tabId] ?: return
        if (entry.webView.canGoBack()) {
          entry.navigationGeneration.incrementAndGet()
          entry.webView.goBack()
        }
      }
      is BrowserCommand.GoForward -> {
        val entry = managedWebViews[command.tabId] ?: return
        if (entry.webView.canGoForward()) {
          entry.navigationGeneration.incrementAndGet()
          entry.webView.goForward()
        }
      }
      is BrowserCommand.Reload -> {
        val entry = managedWebViews[command.tabId] ?: return
        entry.navigationGeneration.incrementAndGet()
        entry.webView.reload()
      }
      is BrowserCommand.StopLoading -> {
        managedWebViews[command.tabId]?.webView?.stopLoading()
      }
      is BrowserCommand.ApplyUserAgent -> {
        val entry = managedWebViews[command.tabId] ?: return
        applySettings(entry, settings, command.mode, forceScaleReset = true)
        if (entry.javaScriptEnabled.get()) {
          val viewportScript = when (command.mode) {
            UserAgentMode.DESKTOP -> DESKTOP_VIEWPORT_SCRIPT
            UserAgentMode.MOBILE -> MOBILE_VIEWPORT_SCRIPT
          }
          entry.webView.evaluateJavascript(viewportScript, null)
        }
        if (command.reloadPage) {
          entry.webView.stopLoading()
          entry.navigationGeneration.incrementAndGet()
          val currentUrl = entry.webView.url.orEmpty().ifBlank { entry.lastUrl.get().orEmpty() }
          val resolvedUrl = resolveUrlForModeSwitch(currentUrl, command.mode)
          if (resolvedUrl != null) {
            entry.lastUrl.set(resolvedUrl)
            entry.pendingMainFrameUrl.set(resolvedUrl)
            entry.webView.loadUrl(resolvedUrl, NO_CACHE_RELOAD_HEADERS)
          } else {
            entry.pendingMainFrameUrl.set(currentUrl.ifBlank { null })
            entry.webView.reload()
          }
        }
      }
    }
  }

  fun updateSettingsForAllTabs(settings: AppSettings, tabModes: Map<String, UserAgentMode>) {
    managedWebViews.forEach { (tabId, entry) ->
      applySettings(
        entry = entry,
        appSettings = settings,
        userAgentMode = tabModes[tabId] ?: UserAgentMode.MOBILE,
      )
    }
  }

  fun onResume() {
    managedWebViews.values.forEach { it.webView.onResume() }
  }

  fun onPause() {
    val profileKeys = linkedSetOf<String>()
    managedWebViews.values.forEach { entry ->
      profileKeys += entry.profileKey
      entry.webView.onPause()
    }
    profileKeys.forEach(profileStoreAdapter::flushCookies)
  }

  fun destroyTab(tabId: String) {
    val entry = managedWebViews.remove(tabId) ?: return
    entry.destroyed.set(true)
    entry.navigationGeneration.incrementAndGet()
    entry.subframeBridge.close()
    fileUploadCoordinator?.onTabDestroyed(entry.profileId, entry.tabId)
    permissionCoordinator?.onTabDestroyed(entry.profileId, entry.tabId)
    dialogCoordinator?.onTabDestroyed(entry.profileId, entry.tabId)
    onTabDestroyed?.invoke(entry.profileId, entry.tabId)
    onVisualSnapshotInvalidated?.invoke(entry.profileId, entry.tabId, "Browser tab closed or destroyed.")
    profileStoreAdapter.flushCookies(entry.profileKey)
    val webView = entry.webView
    (webView.parent as? ViewGroup)?.removeView(webView)
    webView.setOnTouchListener(null)
    webView.setOnKeyListener(null)
    webView.setDownloadListener(null)
    webView.stopLoading()
    webView.onPause()
    webView.webChromeClient = null
    webView.webViewClient = WebViewClient()
    webView.destroy()
  }

  fun destroyAll() {
    val ids = managedWebViews.keys.toList()
    ids.forEach(::destroyTab)
  }

  @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
  private fun configureWebView(
    entry: ManagedWebViewEntry,
    appSettings: AppSettings,
    userAgentMode: UserAgentMode,
  ) {
    val webView = entry.webView
    val tabId = entry.tabId
    val profileId = entry.profileId

    applySettings(entry, appSettings, userAgentMode)
    entry.subframeBridge.attachToWebView(webView)

    webView.setOnTouchListener { _, event ->
      if (event.action == MotionEvent.ACTION_UP) {
        onUserInteraction?.invoke(profileId, tabId)
      }
      false
    }
    webView.setOnKeyListener { _, _, event ->
      if (event.action == KeyEvent.ACTION_UP) {
        onUserInteraction?.invoke(profileId, tabId)
      }
      false
    }

    webView.webViewClient = object : WebViewClient() {
      override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (entry.destroyed.get()) return true
        val rawUrl = request.url.toString()
        val scheme = request.url.scheme?.lowercase()
        if (scheme == "http" && currentSettings.httpsOnly) {
          if (request.isForMainFrame) {
            val upgraded = UrlNormalizer.upgradeToHttpsIfNeeded(rawUrl, httpsOnly = true)
            entry.pendingMainFrameUrl.set(upgraded)
            diagnosticsLogger?.recordBrowserEvent(
              severity = DiagnosticSeverity.WARNING,
              action = "HTTPS_ONLY_UPGRADE",
              url = rawUrl,
              status = "UPGRADED_TO_HTTPS",
              details = "Upgraded main-frame HTTP navigation to HTTPS while HTTPS-Only Mode is enabled.",
              profileId = profileId,
            )
            view.loadUrl(upgraded)
          } else {
            diagnosticsLogger?.recordBrowserEvent(
              severity = DiagnosticSeverity.WARNING,
              action = "HTTPS_ONLY_SUBFRAME_BLOCKED",
              url = rawUrl,
              status = "BLOCKED",
              details = "Blocked insecure HTTP subframe navigation while HTTPS-Only Mode is enabled.",
              profileId = profileId,
            )
          }
          return true
        }
        if (scheme == "blob") {
          if (isAllowedBlobNavigation(rawUrl, isForMainFrame = request.isForMainFrame, httpsOnly = currentSettings.httpsOnly)) {
            if (request.isForMainFrame) {
              entry.pendingMainFrameUrl.set(rawUrl)
            }
            return false
          }
          val innerLower = rawUrl.trim().substringAfter("blob:", "").lowercase()
          val blockedByHttpsOnly = innerLower.startsWith("http://") && currentSettings.httpsOnly
          diagnosticsLogger?.recordBrowserEvent(
            severity = DiagnosticSeverity.WARNING,
            action = if (blockedByHttpsOnly) "HTTPS_ONLY_BLOB_BLOCKED" else "UNSUPPORTED_SCHEME_BLOCKED",
            url = rawUrl,
            status = "BLOCKED",
            details = if (blockedByHttpsOnly) {
              "Blocked insecure HTTP-origin blob navigation while HTTPS-Only Mode is enabled."
            } else {
              "Blocked navigation to unsafe or malformed blob URL."
            },
            profileId = profileId,
          )
          return true
        }
        val blockedScheme = scheme != "http" && scheme != "https"
        if (blockedScheme) {
          diagnosticsLogger?.recordBrowserEvent(
            severity = DiagnosticSeverity.WARNING,
            action = "UNSUPPORTED_SCHEME_BLOCKED",
            url = rawUrl,
            status = "BLOCKED",
            details = "Blocked navigation to non-web scheme '${scheme ?: "unknown"}'.",
            profileId = profileId,
          )
        } else if (request.isForMainFrame) {
          entry.pendingMainFrameUrl.set(rawUrl)
        }
        return blockedScheme
      }

      override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        if (entry.destroyed.get()) return
        val safeUrl = url ?: return
        entry.loading.set(true)
        val newGeneration = entry.navigationGeneration.incrementAndGet()
        entry.lastUrl.set(safeUrl)
        entry.pendingMainFrameUrl.set(safeUrl)
        entry.subframeBridge.onMainFrameNavigationStarted()
        fileUploadCoordinator?.onNavigationChanged(profileId, tabId, newGeneration)
        permissionCoordinator?.onNavigationChanged(profileId, tabId, newGeneration)
        dialogCoordinator?.onNavigationChanged(profileId, tabId, newGeneration)
        onVisualSnapshotInvalidated?.invoke(profileId, tabId, "Page navigation started.")
        diagnosticsLogger?.recordBrowserEvent(
          severity = DiagnosticSeverity.INFO,
          action = "PAGE_LOAD_STARTED",
          url = safeUrl,
          status = "LOADING",
          profileId = profileId,
        )
        callbacks.onPageStarted(tabId, safeUrl)
        callbacks.onNavigationStateUpdated(tabId, view.canGoBack(), view.canGoForward())
      }

      override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        if (entry.destroyed.get()) return
        callbacks.onNavigationStateUpdated(tabId, view.canGoBack(), view.canGoForward())
      }

      override fun onPageCommitVisible(view: WebView, url: String?) {
        if (entry.destroyed.get()) return
        if (entry.userAgentMode.get() == UserAgentMode.DESKTOP && entry.javaScriptEnabled.get()) {
          view.evaluateJavascript(DESKTOP_VIEWPORT_SCRIPT, null)
        }
      }

      override fun onPageFinished(view: WebView, url: String?) {
        if (entry.destroyed.get()) return
        val safeUrl = url ?: return
        entry.loading.set(false)
        entry.lastUrl.set(safeUrl)
        entry.pendingMainFrameUrl.set(null)
        if (entry.userAgentMode.get() == UserAgentMode.DESKTOP && entry.javaScriptEnabled.get()) {
          view.evaluateJavascript(DESKTOP_VIEWPORT_SCRIPT, null)
        }
        diagnosticsLogger?.recordBrowserEvent(
          severity = DiagnosticSeverity.INFO,
          action = "PAGE_LOAD_FINISHED",
          url = safeUrl,
          status = "LOADED",
          profileId = profileId,
        )
        profileStoreAdapter.flushCookies(entry.profileKey)
        callbacks.onPageFinished(
          tabId = tabId,
          url = safeUrl,
          title = view.title,
          canGoBack = view.canGoBack(),
          canGoForward = view.canGoForward(),
        )
      }

      override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError,
      ) {
        if (entry.destroyed.get()) return
        if (!request.isForMainFrame) return
        entry.loading.set(false)
        entry.pendingMainFrameUrl.set(null)
        val rawDesc = error.description?.toString().orEmpty()
        val failingUrl = request.url?.toString().orEmpty()
        val description = rawDesc.ifBlank { "WebView load failed (code ${error.errorCode})" }
        diagnosticsLogger?.recordBrowserEvent(
          severity = DiagnosticSeverity.ERROR,
          action = "WEBVIEW_LOAD_ERROR",
          url = failingUrl,
          status = "ERROR_${error.errorCode}",
          details = description,
          profileId = profileId,
        )
        callbacks.onReceivedError(
          tabId = tabId,
          errorCode = error.errorCode,
          description = description,
          failingUrl = failingUrl,
        )
      }

      override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        errorResponse: WebResourceResponse,
      ) {
        if (entry.destroyed.get()) return
        if (!request.isForMainFrame) return
        val statusCode = errorResponse.statusCode
        if (statusCode >= 400) {
          val reason = errorResponse.reasonPhrase.orEmpty()
          diagnosticsLogger?.recordBrowserEvent(
            severity = if (statusCode >= 500) DiagnosticSeverity.ERROR else DiagnosticSeverity.WARNING,
            action = "WEBVIEW_HTTP_ERROR",
            url = request.url?.toString().orEmpty(),
            status = "HTTP_$statusCode",
            details = "Server returned HTTP $statusCode ${reason.trim()}".trim(),
            profileId = profileId,
          )
        }
      }

      override fun onReceivedSslError(
        view: WebView,
        handler: SslErrorHandler,
        error: SslError,
      ) {
        // Never silently bypass TLS certificate errors; always cancel the insecure connection.
        handler.cancel()
        if (entry.destroyed.get()) return
        val primaryError = error.primaryError
        val sslReason = when (primaryError) {
          SslError.SSL_EXPIRED -> "Certificate expired"
          SslError.SSL_IDMISMATCH -> "Hostname mismatch"
          SslError.SSL_NOTYETVALID -> "Certificate not yet valid"
          SslError.SSL_UNTRUSTED -> "Untrusted or self-signed certificate authority"
          SslError.SSL_DATE_INVALID -> "Certificate date invalid"
          else -> "Invalid SSL/TLS certificate"
        }
        val rawErrorUrl = error.url.orEmpty()
        val isMainFrame = isMainFrameSslError(
          failingUrl = rawErrorUrl,
          currentWebViewUrl = view.url,
          lastMainFrameUrl = entry.lastUrl.get(),
          pendingMainFrameUrl = entry.pendingMainFrameUrl.get(),
        )
        val failingUrl = rawErrorUrl.ifBlank { entry.pendingMainFrameUrl.get().orEmpty().ifBlank { entry.lastUrl.get().orEmpty() } }
        if (!isMainFrame) {
          // Subresource / third-party iframe TLS failure: connection is already canceled above;
          // log as a warning and keep the loaded main webpage intact.
          diagnosticsLogger?.recordBrowserEvent(
            severity = DiagnosticSeverity.WARNING,
            action = "WEBVIEW_SUBRESOURCE_SSL_BLOCKED",
            url = failingUrl,
            status = "SSL_SUBRESOURCE_BLOCKED_$primaryError",
            details = "Blocked insecure subresource or third-party iframe ($sslReason) without interrupting the active page.",
            profileId = profileId,
          )
          return
        }
        entry.loading.set(false)
        entry.pendingMainFrameUrl.set(null)
        val message = "SSL/TLS error: $sslReason. Connection was blocked for security."
        diagnosticsLogger?.recordBrowserEvent(
          severity = DiagnosticSeverity.ERROR,
          action = "WEBVIEW_SSL_ERROR",
          url = failingUrl,
          status = "SSL_ERROR_$primaryError",
          details = message,
          profileId = profileId,
        )
        callbacks.onReceivedError(
          tabId = tabId,
          errorCode = WebViewClient.ERROR_FAILED_SSL_HANDSHAKE,
          description = message,
          failingUrl = failingUrl,
        )
      }

      override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        if (entry.destroyed.get()) return true
        val failingUrl = view.url.orEmpty().ifBlank { entry.lastUrl.get().orEmpty() }
        diagnosticsLogger?.recordBrowserEvent(
          severity = DiagnosticSeverity.ERROR,
          action = "WEBVIEW_RENDER_CRASH",
          url = failingUrl,
          status = "RENDER_PROCESS_GONE",
          details = "Web rendering process terminated unexpectedly.",
          profileId = profileId,
        )
        callbacks.onReceivedError(
          tabId = tabId,
          errorCode = -1,
          description = "Web rendering process terminated unexpectedly. Tap Retry to reload.",
          failingUrl = failingUrl,
        )
        destroyTab(tabId)
        return true
      }
    }

    webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
      if (entry.destroyed.get()) return@setDownloadListener
      val rawUrl = url.orEmpty()
      val coordinator = downloadCoordinator ?: return@setDownloadListener
      if (
        rawUrl.startsWith("blob:", ignoreCase = true) &&
        entry.javaScriptEnabled.get() &&
        isAllowedBlobNavigation(rawUrl, isForMainFrame = false, httpsOnly = currentSettings.httpsOnly)
      ) {
        resolveAndForwardBlobDownload(
          entry = entry,
          coordinator = coordinator,
          blobUrl = rawUrl,
          userAgent = userAgent,
          contentDisposition = contentDisposition,
          mimeType = mimetype,
          contentLength = contentLength,
        )
        return@setDownloadListener
      }
      coordinator.onDownloadRequestedAsync(
        profileId = profileId,
        tabId = tabId,
        url = rawUrl,
        userAgent = userAgent,
        contentDisposition = contentDisposition,
        mimeType = mimetype,
        contentLength = contentLength,
      )
    }

    webView.webChromeClient = object : WebChromeClient() {
      override fun onProgressChanged(view: WebView?, newProgress: Int) {
        if (entry.destroyed.get()) return
        callbacks.onProgressChanged(tabId, newProgress)
      }

      override fun onReceivedTitle(view: WebView?, title: String?) {
        if (entry.destroyed.get()) return
        if (!title.isNullOrBlank()) {
          callbacks.onTitleChanged(tabId, title)
        }
      }

      override fun onShowFileChooser(
        webView: WebView?,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: FileChooserParams?,
      ): Boolean {
        if (filePathCallback == null) return false
        val coordinator = fileUploadCoordinator ?: return false
        val singleUse = WebViewFileUploadCallback(filePathCallback)
        if (entry.destroyed.get()) {
          singleUse.complete(null)
          return true
        }
        val allowMultiple = fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
        coordinator.onShowFileChooser(
          profileId = profileId,
          tabId = tabId,
          webViewInstanceId = entry.webViewInstanceId,
          navigationGeneration = entry.navigationGeneration.get(),
          pageUrl = entry.lastUrl.get().ifBlank { webView?.url.orEmpty() },
          allowMultiple = allowMultiple,
          acceptTypes = fileChooserParams?.acceptTypes,
          title = fileChooserParams?.title?.toString(),
          callback = singleUse,
        )
        return true
      }

      override fun onPermissionRequest(request: PermissionRequest?) {
        if (request == null) return
        val coordinator = permissionCoordinator
        if (entry.destroyed.get() || coordinator == null) {
          runCatching { request.deny() }
          return
        }
        val resources = request.resources ?: emptyArray()
        val grantable = BrowserPermissionCoordinator.filterGrantableResources(resources)
        if (grantable.isEmpty()) {
          runCatching { request.deny() }
          return
        }
        val responder = WebViewMediaPermissionResponder(
          request = request,
          resourcesToGrant = grantable,
        )
        coordinator.onMediaPermissionRequested(
          profileId = profileId,
          tabId = tabId,
          webViewInstanceId = entry.webViewInstanceId,
          navigationGeneration = entry.navigationGeneration.get(),
          originUrl = request.origin?.toString().orEmpty().ifBlank { entry.lastUrl.get() },
          resources = grantable,
          responder = responder,
        )
      }

      override fun onPermissionRequestCanceled(request: PermissionRequest?) {
        permissionCoordinator?.onPermissionRequestCanceled(request)
      }

      override fun onGeolocationPermissionsShowPrompt(
        origin: String?,
        callback: GeolocationPermissions.Callback?,
      ) {
        if (callback == null) return
        val safeOrigin = origin.orEmpty()
        val coordinator = permissionCoordinator
        if (entry.destroyed.get() || coordinator == null) {
          runCatching { callback.invoke(safeOrigin, false, false) }
          return
        }
        val responder = WebViewGeolocationPermissionResponder(
          origin = safeOrigin,
          callback = callback,
        )
        coordinator.onGeolocationPermissionRequested(
          profileId = profileId,
          tabId = tabId,
          webViewInstanceId = entry.webViewInstanceId,
          navigationGeneration = entry.navigationGeneration.get(),
          originUrl = safeOrigin.ifBlank { entry.lastUrl.get() },
          responder = responder,
        )
      }

      override fun onGeolocationPermissionsHidePrompt() {
        permissionCoordinator?.onGeolocationPromptHidden(profileId, tabId)
      }

      override fun onJsAlert(
        view: WebView?,
        url: String?,
        message: String?,
        result: JsResult?,
      ): Boolean {
        if (result == null) return false
        val coordinator = dialogCoordinator ?: return false
        val responder = WebViewJsResultResponder(result)
        if (entry.destroyed.get()) {
          responder.cancel()
          return true
        }
        return coordinator.onJsDialogRequested(
          profileId = profileId,
          tabId = tabId,
          webViewInstanceId = entry.webViewInstanceId,
          navigationGeneration = entry.navigationGeneration.get(),
          type = JsDialogType.ALERT,
          pageUrl = url ?: entry.lastUrl.get(),
          message = message,
          responder = responder,
        )
      }

      override fun onJsConfirm(
        view: WebView?,
        url: String?,
        message: String?,
        result: JsResult?,
      ): Boolean {
        if (result == null) return false
        val coordinator = dialogCoordinator ?: return false
        val responder = WebViewJsResultResponder(result)
        if (entry.destroyed.get()) {
          responder.cancel()
          return true
        }
        return coordinator.onJsDialogRequested(
          profileId = profileId,
          tabId = tabId,
          webViewInstanceId = entry.webViewInstanceId,
          navigationGeneration = entry.navigationGeneration.get(),
          type = JsDialogType.CONFIRM,
          pageUrl = url ?: entry.lastUrl.get(),
          message = message,
          responder = responder,
        )
      }

      override fun onJsPrompt(
        view: WebView?,
        url: String?,
        message: String?,
        defaultValue: String?,
        result: JsPromptResult?,
      ): Boolean {
        if (result == null) return false
        val coordinator = dialogCoordinator ?: return false
        val responder = WebViewJsPromptResultResponder(result)
        if (entry.destroyed.get()) {
          responder.cancel()
          return true
        }
        return coordinator.onJsDialogRequested(
          profileId = profileId,
          tabId = tabId,
          webViewInstanceId = entry.webViewInstanceId,
          navigationGeneration = entry.navigationGeneration.get(),
          type = JsDialogType.PROMPT,
          pageUrl = url ?: entry.lastUrl.get(),
          message = message,
          defaultPromptValue = defaultValue,
          responder = responder,
        )
      }
    }
  }

  private fun resolveAndForwardBlobDownload(
    entry: ManagedWebViewEntry,
    coordinator: BrowserDownloadCoordinator,
    blobUrl: String,
    userAgent: String?,
    contentDisposition: String?,
    mimeType: String?,
    contentLength: Long,
  ) {
    val webView = entry.webView
    val uiHandler = webView.handler ?: Handler(Looper.getMainLooper())
    val nonce = UUID.randomUUID().toString()
    val quotedUrl = JSONObject.quote(blobUrl)
    val quotedNonce = JSONObject.quote(nonce)
    val navGenAtStart = entry.navigationGeneration.get()

    val startScript = """
      (function(u, k, maxBytes) {
        try {
          if (!window.__uabBlobDl) window.__uabBlobDl = {};
          window.__uabBlobDl[k] = { status: 'pending' };
          fetch(u).then(function(resp) {
            return resp.blob();
          }).then(function(blob) {
            if (!window.__uabBlobDl) return;
            if (blob.size > maxBytes) {
              window.__uabBlobDl[k] = { status: 'error', reason: 'Blob exceeds max download size' };
              return;
            }
            var reader = new FileReader();
            reader.onloadend = function() {
              if (!window.__uabBlobDl) return;
              window.__uabBlobDl[k] = {
                status: 'ready',
                mime: blob.type || '',
                dataUrl: typeof reader.result === 'string' ? reader.result : ''
              };
            };
            reader.onerror = function() {
              if (!window.__uabBlobDl) return;
              window.__uabBlobDl[k] = { status: 'error', reason: 'FileReader failed' };
            };
            reader.readAsDataURL(blob);
          }).catch(function(err) {
            if (!window.__uabBlobDl) return;
            window.__uabBlobDl[k] = { status: 'error', reason: String(err && err.message ? err.message : err) };
          });
        } catch (e) {
          if (window.__uabBlobDl) {
            window.__uabBlobDl[k] = { status: 'error', reason: String(e && e.message ? e.message : e) };
          }
        }
      })($quotedUrl, $quotedNonce, $MAX_BLOB_DOWNLOAD_BYTES);
    """.trimIndent()

    val pollScript = """
      (function(k) {
        try {
          var store = window.__uabBlobDl;
          if (!store || !store[k]) return JSON.stringify({ status: 'missing' });
          var item = store[k];
          if (item.status === 'pending') return JSON.stringify({ status: 'pending' });
          delete store[k];
          return JSON.stringify(item);
        } catch (e) {
          return JSON.stringify({ status: 'error', reason: String(e) });
        }
      })($quotedNonce);
    """.trimIndent()

    val cleanupScript = "try { if (window.__uabBlobDl) delete window.__uabBlobDl[$quotedNonce]; } catch (e) {}"

    fun fallbackBlockedDownload() {
      coordinator.onDownloadRequestedAsync(
        profileId = entry.profileId,
        tabId = entry.tabId,
        url = blobUrl,
        userAgent = userAgent,
        contentDisposition = contentDisposition,
        mimeType = mimeType,
        contentLength = contentLength,
      )
    }

    fun pollAttempt(attempt: Int) {
      if (entry.destroyed.get() || entry.navigationGeneration.get() != navGenAtStart) {
        runCatching { webView.evaluateJavascript(cleanupScript, null) }
        return
      }
      if (attempt >= 25) {
        runCatching { webView.evaluateJavascript(cleanupScript, null) }
        fallbackBlockedDownload()
        return
      }
      uiHandler.postDelayed({
        if (entry.destroyed.get() || entry.navigationGeneration.get() != navGenAtStart) {
          runCatching { webView.evaluateJavascript(cleanupScript, null) }
          return@postDelayed
        }
        webView.evaluateJavascript(pollScript) { rawJson ->
          val unquoted = runCatching {
            val trimmed = rawJson?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed == "null") {
              null
            } else if (trimmed.startsWith("\"")) {
              org.json.JSONTokener(trimmed).nextValue() as? String
            } else {
              trimmed
            }
          }.getOrNull()
          val obj = unquoted?.let { runCatching { JSONObject(it) }.getOrNull() }
          when (obj?.optString("status")) {
            "pending" -> pollAttempt(attempt + 1)
            "ready" -> {
              val dataUrl = obj.optString("dataUrl")
              val jsMime = obj.optString("mime").takeIf { it.isNotBlank() } ?: mimeType
              val base64Marker = ";base64,"
              val markerIdx = dataUrl.indexOf(base64Marker)
              val decodedBytes = if (markerIdx >= 0) {
                val base64Payload = dataUrl.substring(markerIdx + base64Marker.length)
                runCatching { Base64.decode(base64Payload, Base64.DEFAULT) }.getOrNull()
              } else {
                null
              }
              if (decodedBytes != null && decodedBytes.size.toLong() <= MAX_BLOB_DOWNLOAD_BYTES) {
                coordinator.onInMemoryDownloadRequestedAsync(
                  profileId = entry.profileId,
                  tabId = entry.tabId,
                  sourceUrl = blobUrl,
                  payloadBytes = decodedBytes,
                  contentDisposition = contentDisposition,
                  mimeType = jsMime,
                )
              } else {
                fallbackBlockedDownload()
              }
            }
            else -> fallbackBlockedDownload()
          }
        }
      }, 120L)
    }

    uiHandler.post {
      if (entry.destroyed.get() || entry.navigationGeneration.get() != navGenAtStart) return@post
      webView.evaluateJavascript(startScript) {
        pollAttempt(0)
      }
    }
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun applySettings(
    entry: ManagedWebViewEntry,
    appSettings: AppSettings,
    userAgentMode: UserAgentMode,
    forceScaleReset: Boolean = false,
  ) {
    currentSettings = appSettings
    entry.javaScriptEnabled.set(appSettings.javaScriptEnabled)
    val previousMode = entry.userAgentMode.getAndSet(userAgentMode)
    val webView = entry.webView
    val defaultUa = entry.defaultUserAgent
    val chromeMajor = extractChromeMajorVersion(defaultUa)
    webView.settings.apply {
      javaScriptEnabled = appSettings.javaScriptEnabled
      domStorageEnabled = true
      databaseEnabled = true
      useWideViewPort = true
      loadWithOverviewMode = (userAgentMode == UserAgentMode.DESKTOP)
      setSupportZoom(true)
      builtInZoomControls = true
      displayZoomControls = false
      allowFileAccess = false
      allowContentAccess = false
      mixedContentMode =
        if (appSettings.httpsOnly) {
          WebSettings.MIXED_CONTENT_NEVER_ALLOW
        } else {
          WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        safeBrowsingEnabled = true
      }
      userAgentString =
        when (userAgentMode) {
          UserAgentMode.MOBILE -> defaultUa
          UserAgentMode.DESKTOP -> buildDesktopUserAgent(defaultUa)
        }
      runCatching {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
          val metadata = when (userAgentMode) {
            UserAgentMode.DESKTOP -> UserAgentMetadata.Builder()
              .setMobile(false)
              .setPlatform("Windows")
              .setPlatformVersion("15.0.0")
              .setArchitecture("x86")
              .setBitness(64)
              .setModel("")
              .setFullVersion("$chromeMajor.0.0.0")
              .build()
            UserAgentMode.MOBILE -> UserAgentMetadata.Builder()
              .setMobile(true)
              .setPlatform("Android")
              .setFullVersion("$chromeMajor.0.0.0")
              .build()
          }
          WebSettingsCompat.setUserAgentMetadata(this, metadata)
        }
      }
    }
    if (forceScaleReset || previousMode != userAgentMode) {
      webView.setInitialScale(0)
    }
  }
}
