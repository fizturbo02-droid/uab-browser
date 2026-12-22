package com.uab.recorder

import com.uab.core.AppResult
import com.uab.core.UabError
import com.uab.inspector.DomElementParser
import com.uab.inspector.DomSelectorGenerator
import com.uab.inspector.ElementSelector
import com.uab.inspector.InspectionWebViewPort
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.inspector.SelectorType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

data class CaptureDrainBatch(
  val isCaptureActive: Boolean,
  val isPaused: Boolean,
  val events: List<RawCapturedEvent>,
)

/**
 * Controlled bridge that installs, pauses, resumes, drains, and removes page-side interaction
 * capture listeners strictly via JavaScriptInspectionBridge (WebView.evaluateJavascript).
 *
 * Enforces profileId, tabId, sessionId, navigationGeneration, and !isDestroyed validation on every call.
 */
class InteractionCaptureBridge(
  private val jsBridge: JavaScriptInspectionBridge,
) {
  private val json = Json {
    ignoreUnknownKeys = true
    isLenient = true
  }

  suspend fun installCapture(
    port: InspectionWebViewPort,
    profileId: String,
    tabId: String,
    sessionId: String,
    maxTextLength: Int = 180,
  ): AppResult<Boolean> {
    val script = RecorderScriptProvider.buildInstallCaptureScript(
      sessionId = sessionId,
      maxTextLength = maxTextLength,
    )
    val eval = jsBridge.evaluateScript(
      port = port,
      script = script,
      expectedProfileId = profileId,
      expectedTabId = tabId,
      timeoutMillis = 3_500L,
    )
    if (eval is AppResult.Failure) return eval
    val unwrapped = DomElementParser.decodeEvalResult((eval as AppResult.Success).value)
      ?: return AppResult.Failure(UabError.Execution("Empty response while installing interaction capture."))
    val obj = runCatching { json.parseToJsonElement(unwrapped).jsonObject }.getOrNull()
      ?: return AppResult.Failure(UabError.Execution("Invalid JSON while installing interaction capture."))
    val installed = obj.booleanOrFalse("installed")
    return if (installed) {
      port.subframeBridge?.syncRecordingState(sessionId = sessionId, active = true, paused = false)
      AppResult.Success(true)
    } else {
      AppResult.Failure(UabError.Execution(obj.stringOrNull("error") ?: "Failed to install page interaction listener."))
    }
  }

  suspend fun setPaused(
    port: InspectionWebViewPort,
    profileId: String,
    tabId: String,
    sessionId: String,
    paused: Boolean,
  ): AppResult<Unit> {
    port.subframeBridge?.syncRecordingState(sessionId = sessionId, active = true, paused = paused)
    val eval = jsBridge.evaluateScript(
      port = port,
      script = RecorderScriptProvider.buildSetPausedScript(sessionId, paused),
      expectedProfileId = profileId,
      expectedTabId = tabId,
      timeoutMillis = 2_000L,
    )
    return when (eval) {
      is AppResult.Success -> AppResult.Success(Unit)
      is AppResult.Failure -> eval
    }
  }

  suspend fun uninstallCapture(
    port: InspectionWebViewPort,
    profileId: String,
    tabId: String,
  ): AppResult<Unit> {
    port.subframeBridge?.syncRecordingState(sessionId = null, active = false, paused = false)
    if (port.isDestroyed || !port.isJavaScriptEnabled) return AppResult.Success(Unit)
    val eval = jsBridge.evaluateScript(
      port = port,
      script = RecorderScriptProvider.buildUninstallCaptureScript(),
      expectedProfileId = profileId,
      expectedTabId = tabId,
      timeoutMillis = 2_000L,
    )
    return when (eval) {
      is AppResult.Success -> AppResult.Success(Unit)
      is AppResult.Failure -> eval
    }
  }

  suspend fun drainCapturedEvents(
    port: InspectionWebViewPort,
    profileId: String,
    tabId: String,
    sessionId: String,
  ): AppResult<CaptureDrainBatch> {
    val startGeneration = port.navigationGeneration
    val subframeEvents = drainSubframeEvents(port, sessionId)
    val eval = jsBridge.evaluateScript(
      port = port,
      script = RecorderScriptProvider.buildDrainEventsScript(sessionId),
      expectedProfileId = profileId,
      expectedTabId = tabId,
      timeoutMillis = 2_500L,
    )
    if (eval is AppResult.Failure) {
      return if (subframeEvents.isNotEmpty() && !port.isDestroyed && port.profileId == profileId && port.tabId == tabId) {
        AppResult.Success(CaptureDrainBatch(isCaptureActive = true, isPaused = false, events = subframeEvents))
      } else {
        eval
      }
    }
    if (port.isDestroyed || port.profileId != profileId || port.tabId != tabId || port.navigationGeneration != startGeneration) {
      return AppResult.Success(CaptureDrainBatch(isCaptureActive = false, isPaused = false, events = emptyList()))
    }
    val mainBatchResult = parseDrainPayload((eval as AppResult.Success).value)
    if (subframeEvents.isEmpty()) return mainBatchResult
    return when (mainBatchResult) {
      is AppResult.Success -> {
        val merged = (mainBatchResult.value.events + subframeEvents).sortedBy { it.timestampMillis }
        AppResult.Success(
          mainBatchResult.value.copy(
            isCaptureActive = mainBatchResult.value.isCaptureActive || merged.isNotEmpty(),
            events = merged,
          )
        )
      }
      is AppResult.Failure -> {
        AppResult.Success(CaptureDrainBatch(isCaptureActive = true, isPaused = false, events = subframeEvents))
      }
    }
  }

  private fun drainSubframeEvents(
    port: InspectionWebViewPort,
    sessionId: String,
  ): List<RawCapturedEvent> {
    val envelopes = port.subframeBridge?.drainRecordedEvents(sessionId).orEmpty()
    if (envelopes.isEmpty()) return emptyList()
    return envelopes.mapNotNull { env ->
      val obj = runCatching { json.parseToJsonElement(env.eventJson).jsonObject }.getOrNull() ?: return@mapNotNull null
      val parsed = parseRawEvent(obj) ?: return@mapNotNull null
      val resolvedFrameId = if (parsed.target.frameId.startsWith("xframe:")) parsed.target.frameId else env.frameId
      val resolvedFramePath = if (parsed.target.framePath.contains(resolvedFrameId)) {
        parsed.target.framePath
      } else {
        listOf("main", resolvedFrameId)
      }
      val enrichedStable = parsed.target.stableAttributes.toMutableMap().apply {
        if (env.origin.isNotBlank()) putIfAbsent("uab_frame_origin", env.origin)
        if (env.url.isNotBlank()) putIfAbsent("uab_frame_url", RecorderSensitiveDataGuard.sanitizeUrl(env.url).take(200))
      }
      parsed.copy(
        target = parsed.target.copy(
          frameId = resolvedFrameId,
          framePath = resolvedFramePath,
          stableAttributes = enrichedStable,
        )
      )
    }.sortedBy { it.timestampMillis }
  }

  internal fun parseDrainPayload(rawEvalOutput: String?): AppResult<CaptureDrainBatch> {
    val unwrapped = DomElementParser.decodeEvalResult(rawEvalOutput)
      ?: return AppResult.Success(CaptureDrainBatch(isCaptureActive = false, isPaused = false, events = emptyList()))
    val obj = runCatching { json.parseToJsonElement(unwrapped).jsonObject }.getOrNull()
      ?: return AppResult.Failure(UabError.Execution("Malformed JSON returned from recorder drain."))
    val active = obj.booleanOrFalse("active")
    val paused = obj.booleanOrFalse("paused")
    val arr = obj["events"] as? JsonArray ?: JsonArray(emptyList())
    val events = arr.mapNotNull { el ->
      (el as? JsonObject)?.let(::parseRawEvent)
    }
    return AppResult.Success(
      CaptureDrainBatch(
        isCaptureActive = active,
        isPaused = paused,
        events = events,
      )
    )
  }

  private fun parseRawEvent(obj: JsonObject): RawCapturedEvent? {
    val rawType = obj.stringOrNull("rawEventType")?.takeIf { it.isNotBlank() } ?: return null
    val targetObj = obj["target"] as? JsonObject
    val targetMeta = parseTargetMetadata(targetObj)
    val isSensitive = obj.booleanOrFalse("isSensitiveField") || targetMeta.isSensitiveField

    val rawKeyName = obj.stringOrNull("keyName")?.takeIf { it.isNotEmpty() }
    val safeKeyName = RecorderSensitiveDataGuard.sanitizeKeyName(rawKeyName, isSensitive)
    val safeKeyCode = if (safeKeyName != null) {
      RecorderSensitiveDataGuard.sanitizeKeyCode(obj.stringOrNull("keyCode"))
    } else null
    val safeKeyModifiers = if (safeKeyName != null) {
      val parsedMods = (obj["keyModifiers"] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        .orEmpty()
      RecorderSensitiveDataGuard.sanitizeKeyModifiers(parsedMods)
    } else emptyList()

    return RawCapturedEvent(
      eventId = obj.stringOrNull("eventId").orEmpty(),
      rawEventType = rawType,
      timestampMillis = obj.longOrNull("timestampMillis") ?: System.currentTimeMillis(),
      pageUrl = RecorderSensitiveDataGuard.sanitizeUrl(obj.stringOrNull("pageUrl").orEmpty()),
      pageTitle = RecorderSensitiveDataGuard.sanitizeText(obj.stringOrNull("pageTitle"), 140),
      targetKey = obj.stringOrNull("targetKey").orEmpty(),
      target = targetMeta.copy(isSensitiveField = isSensitive),
      inputValue = if (isSensitive) null else obj.stringOrNull("inputValue"),
      isSensitiveField = isSensitive,
      selectedOptionValue = if (isSensitive) null else obj.stringOrNull("selectedOptionValue"),
      selectedOptionLabel = if (isSensitive) null else obj.stringOrNull("selectedOptionLabel"),
      checkedState = obj.booleanOrNull("checkedState"),
      scrollX = obj.floatOrNull("scrollX"),
      scrollY = obj.floatOrNull("scrollY"),
      scrollDeltaX = obj.floatOrNull("scrollDeltaX"),
      scrollDeltaY = obj.floatOrNull("scrollDeltaY"),
      formAction = obj.stringOrNull("formAction"),
      formMethod = obj.stringOrNull("formMethod"),
      isFromUabOverlay = obj.booleanOrFalse("isFromUabOverlay"),
      isFinalizedInput = obj.booleanOrFalse("isFinalizedInput"),
      keyName = safeKeyName,
      keyCode = safeKeyCode,
      keyModifiers = safeKeyModifiers,
      keyRepeatCount = (obj.intOrNull("keyRepeatCount") ?: 1).coerceIn(1, 50),
    )
  }

  private fun parseTargetMetadata(obj: JsonObject?): RecordedTargetMetadata {
    if (obj == null) return RecordedTargetMetadata()
    val rawSelectors = (obj["selectors"] as? JsonArray)?.mapNotNull { item ->
      val sObj = item as? JsonObject ?: return@mapNotNull null
      val value = sObj.stringOrNull("value")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
      val type = sObj.stringOrNull("type")
        ?.let { name -> SelectorType.entries.firstOrNull { it.name == name } }
        ?: SelectorType.CSS
      val shadowPath = (sObj["shadowPath"] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        .orEmpty()
      val matchCount = sObj.intOrNull("matchCount") ?: -1
      val verifiedUnique = sObj.booleanOrFalse("isVerifiedUnique") && matchCount == 1
      ElementSelector(
        type = type,
        value = value,
        isVerifiedUnique = verifiedUnique,
        matchCount = matchCount,
        shadowPath = shadowPath,
        frameId = sObj.stringOrNull("frameId"),
      )
    }.orEmpty()

    val ranked = DomSelectorGenerator.normalizeAndRank(rawSelectors)
      .map(SerializedSelector::fromElementSelector)
    val primary = ranked.firstOrNull {
      it.type != SelectorType.SEMANTIC.name && it.type != SelectorType.ACCESSIBLE_NAME.name
    } ?: ranked.firstOrNull()
    val alternatives = ranked.filter { it != primary }.take(6)

    val stableAttrs = (obj["stableAttributes"] as? JsonObject)?.entries
      ?.associate { (k, v) -> k to ((v as? JsonPrimitive)?.contentOrNull.orEmpty()) }
      .orEmpty()

    val frameId = obj.stringOrNull("frameId") ?: "main"
    val framePath = (obj["framePath"] as? JsonArray)
      ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
      ?.takeIf { it.isNotEmpty() }
      ?: listOf(frameId)
    val shadowHosts = (obj["shadowHostSelectors"] as? JsonArray)
      ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
      .orEmpty()

    val boundsObj = obj["bounds"] as? JsonObject
    val bounds = boundsObj?.let { b ->
      SerializedBounds(
        x = b.floatOrNull("x") ?: 0f,
        y = b.floatOrNull("y") ?: 0f,
        width = b.floatOrNull("width") ?: 0f,
        height = b.floatOrNull("height") ?: 0f,
        coordinateSpace = b.stringOrNull("coordinateSpace") ?: "CSS_VIEWPORT",
      )
    }

    return RecorderSensitiveDataGuard.sanitizeTarget(
      RecordedTargetMetadata(
        primarySelector = primary,
        alternativeSelectors = alternatives,
        tagName = obj.stringOrNull("tagName").orEmpty(),
        elementCategory = obj.stringOrNull("elementCategory") ?: "OTHER",
        accessibleName = obj.stringOrNull("accessibleName")?.takeIf { it.isNotBlank() },
        sanitizedText = obj.stringOrNull("sanitizedText").orEmpty(),
        elementId = obj.stringOrNull("elementId")?.takeIf { it.isNotBlank() },
        nameAttribute = obj.stringOrNull("nameAttribute")?.takeIf { it.isNotBlank() },
        stableAttributes = stableAttrs,
        frameId = frameId,
        framePath = framePath,
        shadowHostSelectors = shadowHosts,
        isInShadowDom = obj.booleanOrFalse("isInShadowDom") || shadowHosts.isNotEmpty(),
        isSensitiveField = obj.booleanOrFalse("isSensitiveField"),
        bounds = bounds,
      )
    )
  }

  private fun JsonObject.stringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

  private fun JsonObject.booleanOrNull(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.booleanOrNull

  private fun JsonObject.booleanOrFalse(key: String): Boolean =
    booleanOrNull(key) ?: false

  private fun JsonObject.intOrNull(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull

  private fun JsonObject.longOrNull(key: String): Long? =
    (this[key] as? JsonPrimitive)?.longOrNull

  private fun JsonObject.floatOrNull(key: String): Float? =
    (this[key] as? JsonPrimitive)?.floatOrNull
}
