package com.uab.browser

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.uab.inspector.CrossOriginFrameIds
import com.uab.inspector.SubframeBridgePort
import com.uab.inspector.SubframeCommandResult
import com.uab.inspector.SubframeEndpointInfo
import com.uab.inspector.SubframeRecordedEventEnvelope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Per-tab AndroidX WebKit bridge managing cross-origin subframe communication via
 * `WebViewCompat.addWebMessageListener` + `WebViewCompat.addDocumentStartJavaScript`.
 *
 * Strictly scoped to one `(profileId, tabId)` WebView instance and torn down on `close()`.
 */
class WebViewSubframeBridge(
  val profileId: String,
  val tabId: String,
  private val onSubframeEventReceived: (() -> Unit)? = null,
) : SubframeBridgePort {

  internal interface ReplyChannel {
    fun postMessage(payload: String): Boolean
  }

  private class AndroidReplyChannel(
    private val proxy: JavaScriptReplyProxy,
    private val uiHandler: Handler,
  ) : ReplyChannel {
    override fun postMessage(payload: String): Boolean {
      return try {
        if (Looper.myLooper() == Looper.getMainLooper()) {
          proxy.postMessage(payload)
          true
        } else {
          uiHandler.post { runCatching { proxy.postMessage(payload) } }
        }
      } catch (_: Throwable) {
        false
      }
    }
  }

  private data class RegisteredSubframe(
    val info: SubframeEndpointInfo,
    val channel: ReplyChannel,
  )

  private data class RecordingSyncState(
    val sessionId: String?,
    val active: Boolean,
    val paused: Boolean,
  )

  private val destroyed = AtomicBoolean(false)
  private val subframes = ConcurrentHashMap<String, RegisteredSubframe>()
  private val pendingReplies = ConcurrentHashMap<String, CompletableDeferred<SubframeCommandResult>>()
  private val recordedQueue = ConcurrentLinkedQueue<SubframeRecordedEventEnvelope>()
  private val recordingState = AtomicReference(RecordingSyncState(null, active = false, paused = false))

  private var attachedWebView: WebView? = null
  private var scriptHandler: ScriptHandler? = null

  fun attachToWebView(webView: WebView) {
    if (destroyed.get()) return
    attachedWebView = webView
    val uiHandler = webView.handler ?: Handler(Looper.getMainLooper())

    runCatching {
      if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
        WebViewCompat.addWebMessageListener(
          webView,
          SubframeAgentScriptProvider.BRIDGE_JS_OBJECT_NAME,
          setOf("*"),
        ) { _, message: WebMessageCompat, sourceOrigin: Uri, isMainFrame: Boolean, replyProxy: JavaScriptReplyProxy ->
          if (destroyed.get() || isMainFrame) return@addWebMessageListener
          val data = message.data ?: return@addWebMessageListener
          handleIncomingMessage(
            rawJson = data,
            sourceOrigin = sourceOrigin.toString(),
            channel = AndroidReplyChannel(replyProxy, uiHandler),
          )
        }
      }
    }

    runCatching {
      if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
        scriptHandler = WebViewCompat.addDocumentStartJavaScript(
          webView,
          SubframeAgentScriptProvider.buildDocumentStartAgentScript(),
          setOf("*"),
        )
      }
    }
  }

  /**
   * Called on top-level navigation start to drop stale subframe registrations from the previous page.
   */
  fun onMainFrameNavigationStarted() {
    subframes.clear()
    failAllPending("Top-level page navigated before subframe replied.")
  }

  /**
   * Releases WebKit listeners, script handlers, and pending coroutines when the tab is destroyed.
   */
  fun close() {
    if (!destroyed.compareAndSet(false, true)) return
    subframes.clear()
    recordedQueue.clear()
    failAllPending("WebView tab was destroyed.")
    runCatching { scriptHandler?.remove() }
    scriptHandler = null
    val wv = attachedWebView
    attachedWebView = null
    if (wv != null) {
      runCatching {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
          WebViewCompat.removeWebMessageListener(wv, SubframeAgentScriptProvider.BRIDGE_JS_OBJECT_NAME)
        }
      }
    }
  }

  internal fun handleIncomingMessage(
    rawJson: String,
    sourceOrigin: String,
    channel: ReplyChannel,
  ) {
    if (destroyed.get()) return
    val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return
    val type = obj.optString("type", "")
    val frameToken = obj.optString("frameToken", "").trim()
    if (frameToken.isBlank()) return

    val reportedOrigin = obj.optString("origin", "").takeIf { it.isNotBlank() && it != "null" }
      ?: sourceOrigin.takeIf { it.isNotBlank() && it != "null" }
      ?: "sandbox"
    val normalizedOrigin = CrossOriginFrameIds.normalizeOrigin(reportedOrigin).ifBlank { "sandbox" }
    val frameId = obj.optString("frameId", "").takeIf { CrossOriginFrameIds.isCrossOriginFrameId(it) }
      ?: CrossOriginFrameIds.buildFrameId(normalizedOrigin)
    val frameUrl = obj.optString("url", "")

    when (type) {
      "hello" -> {
        val info = SubframeEndpointInfo(
          frameToken = frameToken,
          frameId = frameId,
          origin = normalizedOrigin,
          url = frameUrl,
          title = obj.optString("title", ""),
          width = obj.optInt("width", 0),
          height = obj.optInt("height", 0),
          lastSeenMillis = System.currentTimeMillis(),
        )
        subframes[frameToken] = RegisteredSubframe(info = info, channel = channel)
        val rec = recordingState.get()
        if (rec.active && !rec.sessionId.isNullOrBlank()) {
          channel.postMessage(buildRecordControlJson(rec.sessionId, active = true, paused = rec.paused))
        }
      }

      "bye" -> {
        subframes.remove(frameToken)
      }

      "recorded_event" -> {
        // Refresh registration if hello raced with early interaction.
        if (!subframes.containsKey(frameToken)) {
          subframes[frameToken] = RegisteredSubframe(
            info = SubframeEndpointInfo(
              frameToken = frameToken,
              frameId = frameId,
              origin = normalizedOrigin,
              url = frameUrl,
              lastSeenMillis = System.currentTimeMillis(),
            ),
            channel = channel,
          )
        }
        val sessionId = obj.optString("sessionId", "").trim()
        val eventObj = obj.optJSONObject("event") ?: return
        if (sessionId.isBlank()) return
        val activeRec = recordingState.get()
        if (!activeRec.active || activeRec.paused || activeRec.sessionId != sessionId) return

        while (recordedQueue.size >= MAX_QUEUED_EVENTS) {
          recordedQueue.poll()
        }
        recordedQueue.add(
          SubframeRecordedEventEnvelope(
            sessionId = sessionId,
            frameToken = frameToken,
            frameId = frameId,
            origin = normalizedOrigin,
            url = frameUrl,
            eventJson = eventObj.toString(),
          )
        )
        onSubframeEventReceived?.invoke()
      }

      "reply" -> {
        val reqId = obj.optString("reqId", "")
        if (reqId.isBlank()) return
        val deferred = pendingReplies.remove(reqId) ?: return
        val payloadObj = obj.opt("payload")
        val payloadStr = when (payloadObj) {
          is JSONObject -> payloadObj.toString()
          is String -> payloadObj
          else -> null
        }
        deferred.complete(
          SubframeCommandResult(
            ok = obj.optBoolean("ok", false),
            frameToken = frameToken,
            frameId = frameId,
            origin = normalizedOrigin,
            url = frameUrl,
            payloadJson = payloadStr,
            error = obj.optString("error", "").takeIf { it.isNotBlank() && it != "null" },
          )
        )
      }
    }
  }

  override fun listSubframes(): List<SubframeEndpointInfo> {
    if (destroyed.get()) return emptyList()
    return subframes.values
      .map { it.info }
      .sortedByDescending { it.lastSeenMillis }
  }

  override fun syncRecordingState(sessionId: String?, active: Boolean, paused: Boolean) {
    if (destroyed.get()) return
    recordingState.set(RecordingSyncState(sessionId = sessionId, active = active, paused = paused))
    if (!active) {
      recordedQueue.clear()
    }
    val payload = buildRecordControlJson(sessionId, active, paused)
    subframes.values.forEach { entry ->
      entry.channel.postMessage(payload)
    }
  }

  override fun drainRecordedEvents(sessionId: String): List<SubframeRecordedEventEnvelope> {
    if (destroyed.get() || sessionId.isBlank()) return emptyList()
    val drained = mutableListOf<SubframeRecordedEventEnvelope>()
    val keep = mutableListOf<SubframeRecordedEventEnvelope>()
    while (true) {
      val item = recordedQueue.poll() ?: break
      if (item.sessionId == sessionId) {
        drained.add(item)
      } else {
        keep.add(item)
      }
    }
    keep.forEach { recordedQueue.add(it) }
    return drained
  }

  override suspend fun dispatchCommand(
    commandJson: String,
    targetFrameId: String?,
    targetUrlHint: String?,
    targetFrameToken: String?,
    timeoutMillis: Long,
  ): SubframeCommandResult {
    if (destroyed.get()) {
      return SubframeCommandResult(ok = false, error = "WebView tab has been destroyed.")
    }
    val orderedTargets = rankMatchingSubframes(targetFrameToken, targetFrameId, targetUrlHint)
    if (orderedTargets.isEmpty()) {
      return SubframeCommandResult(ok = false, error = "No active cross-origin subframe available.")
    }

    val perTargetTimeout = (timeoutMillis.coerceIn(400L, 12_000L) / orderedTargets.size.coerceAtMost(3))
      .coerceAtLeast(600L)
    var lastError: String? = null
    for (target in orderedTargets) {
      val res = sendAndAwait(target, commandJson, perTargetTimeout)
      if (res.ok && res.payloadJson != null) {
        return res
      }
      lastError = res.error ?: lastError
    }
    return SubframeCommandResult(
      ok = false,
      error = lastError ?: "Embedded subframe did not respond.",
    )
  }

  override suspend fun dispatchCommandToAll(
    commandJson: String,
    timeoutMillis: Long,
  ): List<SubframeCommandResult> {
    if (destroyed.get()) return emptyList()
    val targets = subframes.values.sortedByDescending { it.info.lastSeenMillis }.take(8)
    if (targets.isEmpty()) return emptyList()
    val perTargetTimeout = (timeoutMillis.coerceIn(400L, 8_000L)).coerceAtLeast(600L)
    return targets.map { target -> sendAndAwait(target, commandJson, perTargetTimeout) }
  }

  override fun broadcastCommand(commandJson: String) {
    if (destroyed.get()) return
    subframes.values.forEach { target ->
      target.channel.postMessage(commandJson)
    }
  }

  private suspend fun sendAndAwait(
    target: RegisteredSubframe,
    commandJson: String,
    timeoutMillis: Long,
  ): SubframeCommandResult {
    val reqId = "req_${UUID.randomUUID().toString().replace("-", "").take(12)}"
    val obj = runCatching { JSONObject(commandJson) }.getOrNull()
      ?: return SubframeCommandResult(ok = false, error = "Invalid subframe command JSON.")
    obj.put("reqId", reqId)
    val deferred = CompletableDeferred<SubframeCommandResult>()
    pendingReplies[reqId] = deferred

    val posted = target.channel.postMessage(obj.toString())
    if (!posted) {
      pendingReplies.remove(reqId)
      return SubframeCommandResult(ok = false, frameToken = target.info.frameToken, error = "Failed to send message to subframe.")
    }

    val result = withTimeoutOrNull(timeoutMillis) { deferred.await() }
    pendingReplies.remove(reqId)
    return result ?: SubframeCommandResult(
      ok = false,
      frameToken = target.info.frameToken,
      frameId = target.info.frameId,
      origin = target.info.origin,
      url = target.info.url,
      error = "Timed out waiting for embedded subframe response (${timeoutMillis}ms).",
    )
  }

  private fun rankMatchingSubframes(
    targetFrameToken: String?,
    targetFrameId: String?,
    targetUrlHint: String?,
  ): List<RegisteredSubframe> {
    val all = subframes.values.toList()
    if (all.isEmpty()) return emptyList()

    if (!targetFrameToken.isNullOrBlank()) {
      subframes[targetFrameToken]?.let { return listOf(it) }
    }

    val desiredOrigin = CrossOriginFrameIds.extractOrigin(targetFrameId)
      ?: CrossOriginFrameIds.normalizeOrigin(targetUrlHint).takeIf { it.isNotBlank() }
    val normalizedHint = targetUrlHint?.trim()?.lowercase().orEmpty()

    return all.sortedByDescending { reg ->
      var score = 0
      if (!targetFrameId.isNullOrBlank() && reg.info.frameId == targetFrameId) score += 100
      if (!desiredOrigin.isNullOrBlank() && reg.info.origin == desiredOrigin) score += 80
      if (normalizedHint.isNotBlank() && reg.info.url.lowercase() == normalizedHint) score += 90
      if (normalizedHint.isNotBlank() && reg.info.url.lowercase().startsWith(normalizedHint.substringBefore('?'))) score += 50
      if (reg.info.width > 0 && reg.info.height > 0) score += 15
      // Prefer larger visible tool iframes over tiny tracking pixels when ambiguous.
      if (reg.info.width >= 150 && reg.info.height >= 100) score += 20
      score
    }
  }

  private fun failAllPending(reason: String) {
    val keys = pendingReplies.keys.toList()
    keys.forEach { k ->
      pendingReplies.remove(k)?.complete(SubframeCommandResult(ok = false, error = reason))
    }
  }

  private fun buildRecordControlJson(sessionId: String?, active: Boolean, paused: Boolean): String =
    JSONObject()
      .put("cmd", "record_control")
      .put("active", active)
      .put("paused", paused)
      .put("sessionId", sessionId.orEmpty())
      .toString()

  companion object {
    private const val MAX_QUEUED_EVENTS = 250
  }
}
