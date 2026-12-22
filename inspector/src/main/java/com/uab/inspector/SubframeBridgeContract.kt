package com.uab.inspector

/**
 * Shared contract between :browser (AndroidX WebKit WebMessageListener + DocumentStartJavaScript),
 * :inspector (DOM inspection / Visual Selection / Highlighting / Selector Probing),
 * :recorder (Cross-origin iframe interaction capture), and :automation (Playback inside embedded tools).
 *
 * Cross-origin iframes (such as embedded Google Flow Tools served from *.scf.usercontent.goog)
 * cannot be accessed from main-frame evaluateJavascript() due to browser Same-Origin Policy.
 * Instead, each subframe communicates directly with Kotlin over a structured JSON WebMessage channel
 * without using @JavascriptInterface or eval()/new Function().
 */
object CrossOriginFrameIds {
  const val PREFIX: String = "xframe:"
  const val NODE_ID_PREFIX: String = "xf_"

  fun isCrossOriginFrameId(frameId: String?): Boolean =
    !frameId.isNullOrBlank() && frameId.startsWith(PREFIX)

  fun isCrossOriginNodeId(nodeId: String?): Boolean =
    !nodeId.isNullOrBlank() && nodeId.startsWith(NODE_ID_PREFIX)

  fun extractFrameTokenFromNodeId(nodeId: String?): String? {
    if (!isCrossOriginNodeId(nodeId)) return null
    val raw = nodeId ?: return null
    val marker = raw.indexOf("_n")
    return if (marker > NODE_ID_PREFIX.length) raw.substring(0, marker) else null
  }

  fun buildFrameId(origin: String?): String {
    val normalized = normalizeOrigin(origin)
    return if (normalized.isNotBlank()) "$PREFIX$normalized" else "${PREFIX}sandbox"
  }

  fun extractOrigin(frameId: String?): String? {
    if (!isCrossOriginFrameId(frameId)) return null
    val raw = frameId!!.removePrefix(PREFIX).substringBefore('#').trim()
    return raw.takeIf { it.isNotBlank() && it != "sandbox" }
  }

  fun normalizeOrigin(raw: String?): String {
    val trimmed = raw?.trim()?.lowercase()?.trimEnd('/').orEmpty()
    if (trimmed.isBlank() || trimmed == "null" || trimmed == "about:blank") return ""
    return try {
      val uri = java.net.URI(trimmed)
      val scheme = uri.scheme?.lowercase().orEmpty()
      val host = uri.host?.lowercase().orEmpty()
      if (scheme.isBlank() || host.isBlank()) {
        trimmed
      } else {
        val port = uri.port
        val defaultPort = (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
        if (port > 0 && !defaultPort) "$scheme://$host:$port" else "$scheme://$host"
      }
    } catch (_: Throwable) {
      trimmed
    }
  }
}

/**
 * Snapshot metadata for an active cross-origin subframe registered via WebMessageListener.
 */
data class SubframeEndpointInfo(
  val frameToken: String,
  val frameId: String,
  val origin: String,
  val url: String,
  val title: String = "",
  val width: Int = 0,
  val height: Int = 0,
  val lastSeenMillis: Long = 0L,
)

/**
 * Structured response from a subframe command dispatched over the WebMessage channel.
 */
data class SubframeCommandResult(
  val ok: Boolean,
  val frameToken: String = "",
  val frameId: String = "",
  val origin: String = "",
  val url: String = "",
  val payloadJson: String? = null,
  val error: String? = null,
)

/**
 * Queued recorded interaction emitted directly by a cross-origin subframe agent.
 */
data class SubframeRecordedEventEnvelope(
  val sessionId: String,
  val frameToken: String,
  val frameId: String,
  val origin: String,
  val url: String,
  val eventJson: String,
  val receivedAtMillis: Long = System.currentTimeMillis(),
)

/**
 * Lifecycle-scoped bridge for communicating with cross-origin subframes bound to one WebView tab.
 */
interface SubframeBridgePort {
  fun listSubframes(): List<SubframeEndpointInfo>

  fun hasSubframes(): Boolean = listSubframes().isNotEmpty()

  /**
   * Synchronizes recording capture state with all currently registered subframes and stores it
   * so newly mounted or reloaded subframes automatically receive the active recording state.
   */
  fun syncRecordingState(sessionId: String?, active: Boolean, paused: Boolean)

  /**
   * Drains all buffered recorded interaction envelopes emitted by cross-origin subframes
   * for the specified recording [sessionId].
   */
  fun drainRecordedEvents(sessionId: String): List<SubframeRecordedEventEnvelope>

  /**
   * Dispatches a structured JSON command to the best matching subframe (by token, frameId,
   * or URL/origin hint) and suspends until a correlated reply arrives or [timeoutMillis] elapses.
   */
  suspend fun dispatchCommand(
    commandJson: String,
    targetFrameId: String? = null,
    targetUrlHint: String? = null,
    targetFrameToken: String? = null,
    timeoutMillis: Long = 4_000L,
  ): SubframeCommandResult

  /**
   * Dispatches a structured JSON command to every active registered subframe and collects replies.
   */
  suspend fun dispatchCommandToAll(
    commandJson: String,
    timeoutMillis: Long = 3_500L,
  ): List<SubframeCommandResult>

  /**
   * Fire-and-forget broadcast (e.g., clearing highlights across all subframes).
   */
  fun broadcastCommand(commandJson: String)
}
