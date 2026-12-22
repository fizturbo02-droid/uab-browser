package com.uab.conditions

import kotlinx.serialization.Serializable

@Serializable
enum class LiveElementSelectorType(val displayName: String) {
  AUTO("Auto (CSS / Text)"),
  CSS("CSS Selector"),
  ID("Element ID"),
  XPATH("XPath"),
  TEXT("Visible Text"),
  ARIA_LABEL("ARIA Label"),
}

@Serializable
enum class ImageLocationDetectionMode(val displayName: String) {
  ANY_IMAGE_OR_VISUAL("Image / Visual Present"),
  TEXT_IN_REGION("Text / OCR at Location"),
  REFERENCE_IMAGE("Match Reference Image"),
}

data class LiveElementProbeResult(
  val exists: Boolean,
  val visible: Boolean = exists,
  val enabled: Boolean = true,
  val matchCount: Int = if (exists) 1 else 0,
  val text: String? = null,
  val frameSource: String = "main",
)

data class LiveVisualProbeResult(
  val detected: Boolean,
  val confidence: Float = if (detected) 1f else 0f,
  val matchedText: String? = null,
  val detail: String = "",
)

data class LivePageSnapshot(
  val url: String = "",
  val title: String = "",
  val visibleText: String = "",
)

/**
 * Runtime probe interface supplying real device connectivity, live webpage DOM/subframe element
 * checks, page state, and on-screen visual/image-at-location detection to [ConditionEvaluator].
 *
 * Kept decoupled from Android/WebView APIs inside `:conditions` so condition evaluation stays
 * fast, deterministic, and unit-testable while production injects real Android/WebView/ML Kit probes.
 */
interface LiveConditionProbe {
  suspend fun isInternetConnected(): Boolean

  suspend fun getNetworkType(): String

  suspend fun checkElement(
    selector: String,
    selectorType: LiveElementSelectorType,
    requireVisible: Boolean,
  ): LiveElementProbeResult

  suspend fun checkImageAtLocation(
    regionX: Float,
    regionY: Float,
    regionWidth: Float,
    regionHeight: Float,
    mode: ImageLocationDetectionMode,
    expectedText: String?,
    referenceImageUri: String?,
    minConfidence: Float,
  ): LiveVisualProbeResult

  suspend fun getPageSnapshot(): LivePageSnapshot

  suspend fun getActiveProfileNumber(): Int = 1

  suspend fun getActiveProfileName(): String = "Default"
}
