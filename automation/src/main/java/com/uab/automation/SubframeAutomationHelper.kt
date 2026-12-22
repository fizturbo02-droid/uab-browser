package com.uab.automation

import com.uab.core.AppResult
import com.uab.core.UabError
import com.uab.inspector.CrossOriginFrameIds
import com.uab.recorder.RecordedTargetMetadata
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONObject

/**
 * Routes automation target inspection, smart dynamic scanning, and action playback into
 * cross-origin subframes (e.g. embedded Google Flow Tools served from *.scf.usercontent.goog)
 * via [AutomationWebViewPort.subframeBridge] without using eval() or main-frame DOM piercing.
 */
internal object SubframeAutomationHelper {

  fun resolveCrossOriginFrameId(
    frameId: String?,
    framePath: List<String>,
    stableAttributes: Map<String, String> = emptyMap(),
  ): String? {
    if (CrossOriginFrameIds.isCrossOriginFrameId(frameId)) return frameId
    framePath.firstOrNull { CrossOriginFrameIds.isCrossOriginFrameId(it) }?.let { return it }
    val origin = stableAttributes["uab_frame_origin"]?.takeIf { it.isNotBlank() }
    return origin?.let { CrossOriginFrameIds.buildFrameId(it) }
  }

  fun resolveCrossOriginFrameId(target: RecordedTargetMetadata): String? =
    resolveCrossOriginFrameId(target.frameId, target.framePath, target.stableAttributes)

  fun resolveCrossOriginFrameId(match: ResolvedTargetMatch): String? =
    resolveCrossOriginFrameId(match.frameId, match.framePath)

  fun isCrossOriginTarget(target: RecordedTargetMetadata): Boolean =
    resolveCrossOriginFrameId(target) != null

  fun isCrossOriginMatch(match: ResolvedTargetMatch): Boolean =
    resolveCrossOriginFrameId(match) != null

  suspend fun inspectTargetInSubframe(
    port: AutomationWebViewPort,
    target: RecordedTargetMetadata,
    selectorType: String,
    selectorValue: String,
    shadowPath: List<String>,
    candidateIndex: Int?,
    scrollIntoView: Boolean,
    timeoutMillis: Long,
  ): AppResult<JSONObject> {
    val bridge = port.subframeBridge
      ?: return AppResult.Failure(UabError.Execution("Cross-origin embedded tool bridge is unavailable."))
    val frameId = resolveCrossOriginFrameId(target)
    val urlHint = target.stableAttributes["uab_frame_url"]
    val cmdJson = buildJsonObject {
      put("cmd", "inspect_target")
      put("selectorType", selectorType)
      put("selectorValue", selectorValue)
      put("shadowPath", buildJsonArray { shadowPath.forEach { add(it) } })
      if (candidateIndex != null) put("candidateIndex", candidateIndex)
      put("scrollIntoView", scrollIntoView)
    }.toString()

    val reply = bridge.dispatchCommand(
      commandJson = cmdJson,
      targetFrameId = frameId,
      targetUrlHint = urlHint,
      timeoutMillis = timeoutMillis.coerceIn(1_000L, 8_000L),
    )
    if (!reply.ok || reply.payloadJson.isNullOrBlank()) {
      return AppResult.Failure(
        UabError.Execution(reply.error ?: "Embedded tool subframe did not respond to target inspection.")
      )
    }
    val json = runCatching { JSONObject(reply.payloadJson) }.getOrNull()
      ?: return AppResult.Failure(UabError.Execution("Malformed target inspection JSON from embedded tool."))
    return AppResult.Success(json)
  }

  suspend fun smartScanInSubframe(
    port: AutomationWebViewPort,
    target: RecordedTargetMetadata,
    preferredTag: String,
    preferredCategory: String,
    shadowPath: List<String>,
    timeoutMillis: Long,
  ): AppResult<Pair<String, JSONObject>> {
    val bridge = port.subframeBridge
      ?: return AppResult.Failure(UabError.Execution("Cross-origin embedded tool bridge is unavailable."))
    val frameId = resolveCrossOriginFrameId(target)
    val urlHint = target.stableAttributes["uab_frame_url"]
    val cmdJson = buildJsonObject {
      put("cmd", "smart_scan")
      put("preferredTag", preferredTag)
      put("preferredCategory", preferredCategory)
      put("shadowPath", buildJsonArray { shadowPath.forEach { add(it) } })
    }.toString()

    val reply = bridge.dispatchCommand(
      commandJson = cmdJson,
      targetFrameId = frameId,
      targetUrlHint = urlHint,
      timeoutMillis = timeoutMillis.coerceIn(1_000L, 8_000L),
    )
    if (!reply.ok || reply.payloadJson.isNullOrBlank()) {
      return AppResult.Failure(
        UabError.Execution(reply.error ?: "Embedded tool subframe did not respond to smart element scan.")
      )
    }
    val json = runCatching { JSONObject(reply.payloadJson) }.getOrNull()
      ?: return AppResult.Failure(UabError.Execution("Malformed smart scan JSON from embedded tool."))
    val resolvedFrameId = reply.frameId.ifBlank { frameId ?: "xframe:sandbox" }
    return AppResult.Success(resolvedFrameId to json)
  }

  suspend fun executeActionInSubframe(
    port: AutomationWebViewPort,
    actionType: String,
    frameId: String?,
    urlHint: String? = null,
    selectorType: String? = null,
    selectorValue: String? = null,
    shadowPath: List<String> = emptyList(),
    candidateIndex: Int = 0,
    textValue: String? = null,
    optionValue: String? = null,
    optionLabel: String? = null,
    desiredChecked: Boolean? = null,
    keyName: String? = null,
    keyCode: String? = null,
    modifiers: List<String> = emptyList(),
    repeatCount: Int = 1,
    deltaX: Float? = null,
    deltaY: Float? = null,
    targetX: Float? = null,
    targetY: Float? = null,
    timeoutMillis: Long = 5_000L,
  ): AppResult<JSONObject> {
    val bridge = port.subframeBridge
      ?: return AppResult.Failure(UabError.Execution("Cross-origin embedded tool bridge is unavailable."))
    val cmdJson = buildJsonObject {
      put("cmd", "execute_action")
      put("actionType", actionType)
      if (!selectorType.isNullOrBlank()) put("selectorType", selectorType)
      if (!selectorValue.isNullOrBlank()) put("selectorValue", selectorValue)
      put("shadowPath", buildJsonArray { shadowPath.forEach { add(it) } })
      put("candidateIndex", candidateIndex)
      if (textValue != null) put("textValue", textValue)
      if (optionValue != null) put("optionValue", optionValue)
      if (optionLabel != null) put("optionLabel", optionLabel)
      if (desiredChecked != null) put("desiredChecked", desiredChecked)
      if (!keyName.isNullOrBlank()) put("keyName", keyName)
      if (!keyCode.isNullOrBlank()) put("keyCode", keyCode)
      if (modifiers.isNotEmpty()) put("modifiers", buildJsonArray { modifiers.forEach { add(it) } })
      put("repeatCount", repeatCount)
      if (deltaX != null) put("deltaX", deltaX.toDouble())
      if (deltaY != null) put("deltaY", deltaY.toDouble())
      if (targetX != null) put("targetX", targetX.toDouble())
      if (targetY != null) put("targetY", targetY.toDouble())
    }.toString()

    val reply = bridge.dispatchCommand(
      commandJson = cmdJson,
      targetFrameId = frameId,
      targetUrlHint = urlHint,
      timeoutMillis = timeoutMillis.coerceIn(1_000L, 10_000L),
    )
    if (!reply.ok || reply.payloadJson.isNullOrBlank()) {
      return AppResult.Failure(
        UabError.Execution(reply.error ?: "Embedded tool subframe did not respond to $actionType.")
      )
    }
    val json = runCatching { JSONObject(reply.payloadJson) }.getOrNull()
      ?: return AppResult.Failure(UabError.Execution("Malformed action response JSON from embedded tool."))
    return AppResult.Success(json)
  }
}
