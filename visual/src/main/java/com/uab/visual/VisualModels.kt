package com.uab.visual

import android.graphics.Bitmap
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min

@Serializable
data class ViewportMetadata(
  val widthPx: Int,
  val heightPx: Int,
  val scrollX: Int = 0,
  val scrollY: Int = 0,
  val density: Float = 1f,
  val scale: Float = 1f,
  val pageUrl: String = "",
  val navigationGeneration: Long = 0L,
  val webViewInstanceId: String = "",
  val capturedAtMillis: Long = 0L,
) {
  fun isValid(): Boolean = widthPx > 0 && heightPx > 0 && density > 0f && scale > 0f
}

@Serializable
data class OcrBoundingBox(
  val left: Int,
  val top: Int,
  val right: Int,
  val bottom: Int,
) {
  val width: Int get() = max(0, right - left)
  val height: Int get() = max(0, bottom - top)
  val centerX: Float get() = left + (width / 2f)
  val centerY: Float get() = top + (height / 2f)
  val area: Long get() = width.toLong() * height.toLong()

  fun isValid(): Boolean = right > left && bottom > top

  fun contains(x: Float, y: Float): Boolean =
    x >= left.toFloat() && x <= right.toFloat() && y >= top.toFloat() && y <= bottom.toFloat()

  fun intersectionOverUnion(other: OcrBoundingBox): Float {
    val interLeft = max(left, other.left)
    val interTop = max(top, other.top)
    val interRight = min(right, other.right)
    val interBottom = min(bottom, other.bottom)
    val interW = max(0, interRight - interLeft)
    val interH = max(0, interBottom - interTop)
    val interArea = interW.toLong() * interH.toLong()
    val unionArea = area + other.area - interArea
    return if (unionArea <= 0L) 0f else (interArea.toFloat() / unionArea.toFloat()).coerceIn(0f, 1f)
  }
}

@Serializable
data class NormalizedRect(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
) {
  val width: Float get() = max(0f, right - left)
  val height: Float get() = max(0f, bottom - top)
  val centerX: Float get() = left + (width / 2f)
  val centerY: Float get() = top + (height / 2f)
  val area: Float get() = width * height

  fun isValid(): Boolean = right > left && bottom > top

  fun contains(nx: Float, ny: Float): Boolean =
    nx in left..right && ny in top..bottom

  fun intersectionOverUnion(other: NormalizedRect): Float {
    val interLeft = max(left, other.left)
    val interTop = max(top, other.top)
    val interRight = min(right, other.right)
    val interBottom = min(bottom, other.bottom)
    val interW = max(0f, interRight - interLeft)
    val interH = max(0f, interBottom - interTop)
    val interArea = interW * interH
    val unionArea = area + other.area - interArea
    return if (unionArea <= 0f) 0f else (interArea / unionArea).coerceIn(0f, 1f)
  }

  fun clamped(): NormalizedRect {
    val l = left.coerceIn(0f, 1f)
    val t = top.coerceIn(0f, 1f)
    val r = right.coerceIn(l, 1f)
    val b = bottom.coerceIn(t, 1f)
    return NormalizedRect(l, t, r, b)
  }
}

@Serializable
data class OcrTextElement(
  val id: String,
  val text: String,
  val boundingBox: OcrBoundingBox,
  val confidence: Float? = null,
)

@Serializable
data class OcrTextLine(
  val id: String,
  val blockId: String,
  val text: String,
  val boundingBox: OcrBoundingBox,
  val normalizedBounds: NormalizedRect,
  val confidence: Float,
  val elements: List<OcrTextElement> = emptyList(),
)

@Serializable
data class OcrTextBlock(
  val id: String,
  val text: String,
  val boundingBox: OcrBoundingBox,
  val normalizedBounds: NormalizedRect,
  val confidence: Float,
  val lines: List<OcrTextLine> = emptyList(),
)

@Serializable
data class ScreenshotCaptureMetadata(
  val bitmapWidthPx: Int,
  val bitmapHeightPx: Int,
  val captureScaleX: Float = 1f,
  val captureScaleY: Float = 1f,
  val contentHash: String = "",
  val viewport: ViewportMetadata,
)

data class CapturedWebViewScreenshot(
  val bitmap: Bitmap?,
  val metadata: ScreenshotCaptureMetadata,
) {
  fun hasValidDimensions(): Boolean =
    metadata.bitmapWidthPx > 0 && metadata.bitmapHeightPx > 0 && metadata.viewport.isValid()
}

data class OcrRecognitionResult(
  val fullText: String,
  val blocks: List<OcrTextBlock>,
  val lines: List<OcrTextLine>,
  val processingTimeMillis: Long,
  val engineName: String,
  val warnings: List<String> = emptyList(),
) {
  val detectedLineCount: Int get() = lines.size
  val detectedBlockCount: Int get() = blocks.size
}

data class OcrInspectionSnapshot(
  val snapshotId: String,
  val screenshot: CapturedWebViewScreenshot,
  val recognition: OcrRecognitionResult,
  val createdAtMillis: Long,
  val isStale: Boolean = false,
  val staleReason: String? = null,
) {
  val metadata: ScreenshotCaptureMetadata get() = screenshot.metadata
  val viewport: ViewportMetadata get() = screenshot.metadata.viewport
}

@Serializable
enum class VisualTextMatchMode(val displayName: String) {
  EXACT("Exact"),
  EXACT_IGNORE_CASE("Exact (ignore case)"),
  CONTAINS("Contains"),
  CONTAINS_IGNORE_CASE("Contains (ignore case)"),
  STARTS_WITH_IGNORE_CASE("Starts with"),
  FUZZY_TOKEN("Fuzzy tokens");

  companion object {
    fun fromNameOrDefault(raw: String): VisualTextMatchMode =
      entries.firstOrNull { it.name == raw } ?: CONTAINS_IGNORE_CASE
  }
}

@Serializable
data class VisualSelectorDefinition(
  val id: String,
  val name: String,
  val description: String = "",
  val profileId: String,
  val targetDomain: String = "",
  val pageUrlPattern: String = "",
  val expectedText: String,
  val matchMode: VisualTextMatchMode = VisualTextMatchMode.CONTAINS_IGNORE_CASE,
  val minConfidence: Float = DEFAULT_MIN_CONFIDENCE,
  val boundingBox: OcrBoundingBox,
  val normalizedRegion: NormalizedRect,
  val viewportMetadata: ViewportMetadata,
  val anchorText: String? = null,
  val preferDomFirst: Boolean = true,
  val fallbackDomSelector: String? = null,
  val screenshotContentHash: String = "",
  val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
  val createdAtMillis: Long = 0L,
  val updatedAtMillis: Long = 0L,
) {
  companion object {
    const val CURRENT_SCHEMA_VERSION = 1
    const val DEFAULT_MIN_CONFIDENCE = 0.72f
    const val MIN_ALLOWED_CONFIDENCE = 0.30f
    const val MAX_ALLOWED_CONFIDENCE = 0.99f
  }
}

@Serializable
data class VisualActionPayload(
  val selectorId: String? = null,
  val selector: VisualSelectorDefinition,
  val refreshScreenshotBeforeTap: Boolean = true,
  val maxPositionDriftFraction: Float = 0.35f,
  val requireConfirmationBelowConfidence: Float = 0.80f,
)

@Serializable
data class VisualScreenPoint(
  val screenX: Float,
  val screenY: Float,
  val documentX: Float,
  val documentY: Float,
  val normalizedX: Float,
  val normalizedY: Float,
  val cssX: Float,
  val cssY: Float,
)

data class VisualMatchCandidate(
  val regionId: String,
  val isBlock: Boolean,
  val matchedText: String,
  val ocrConfidence: Float,
  val textMatchScore: Float,
  val spatialScore: Float,
  val anchorBonus: Float,
  val combinedScore: Float,
  val ocrBoundingBox: OcrBoundingBox,
  val normalizedBounds: NormalizedRect,
  val webViewBoundingBox: OcrBoundingBox,
  val tapPoint: VisualScreenPoint,
  val positionDriftFraction: Float,
  val wasScrollAdjusted: Boolean,
  val wasViewportScaled: Boolean,
)

sealed interface VisualTargetResolutionOutcome {
  data class Resolved(
    val candidate: VisualMatchCandidate,
    val allCandidates: List<VisualMatchCandidate>,
    val diagnosticSummary: String,
  ) : VisualTargetResolutionOutcome

  data class LowConfidence(
    val bestCandidate: VisualMatchCandidate,
    val minRequiredConfidence: Float,
    val reason: String,
  ) : VisualTargetResolutionOutcome

  data class Ambiguous(
    val candidates: List<VisualMatchCandidate>,
    val reason: String,
  ) : VisualTargetResolutionOutcome

  data class StaleScreenshot(
    val reason: String,
  ) : VisualTargetResolutionOutcome

  data class PageChangedUnexpectedly(
    val expectedDomain: String,
    val actualUrl: String,
    val reason: String,
  ) : VisualTargetResolutionOutcome

  data class SensitiveOrBlockedTarget(
    val reason: String,
    val category: String,
  ) : VisualTargetResolutionOutcome

  data class NotFound(
    val reason: String,
  ) : VisualTargetResolutionOutcome
}

sealed interface VisualStalenessCheckResult {
  data object Fresh : VisualStalenessCheckResult
  data class Stale(val reason: String) : VisualStalenessCheckResult
}
