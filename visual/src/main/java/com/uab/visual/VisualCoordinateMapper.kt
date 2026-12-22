package com.uab.visual

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure coordinate mapper converting between OCR bitmap pixels, normalized viewport fractions,
 * WebView screen pixels, document pixels (accounting for scrollX/scrollY), and CSS pixels
 * (accounting for device density and WebView page scale).
 */
object VisualCoordinateMapper {

  fun ocrToNormalized(
    ocrBox: OcrBoundingBox,
    bitmapWidthPx: Int,
    bitmapHeightPx: Int,
  ): NormalizedRect {
    if (bitmapWidthPx <= 0 || bitmapHeightPx <= 0) {
      return NormalizedRect(0f, 0f, 0f, 0f)
    }
    return NormalizedRect(
      left = (ocrBox.left.toFloat() / bitmapWidthPx.toFloat()).coerceIn(0f, 1f),
      top = (ocrBox.top.toFloat() / bitmapHeightPx.toFloat()).coerceIn(0f, 1f),
      right = (ocrBox.right.toFloat() / bitmapWidthPx.toFloat()).coerceIn(0f, 1f),
      bottom = (ocrBox.bottom.toFloat() / bitmapHeightPx.toFloat()).coerceIn(0f, 1f),
    ).clamped()
  }

  fun ocrToWebViewPx(
    ocrBox: OcrBoundingBox,
    metadata: ScreenshotCaptureMetadata,
  ): OcrBoundingBox {
    val scaleX = if (metadata.bitmapWidthPx > 0) {
      metadata.viewport.widthPx.toFloat() / metadata.bitmapWidthPx.toFloat()
    } else {
      1f
    }
    val scaleY = if (metadata.bitmapHeightPx > 0) {
      metadata.viewport.heightPx.toFloat() / metadata.bitmapHeightPx.toFloat()
    } else {
      1f
    }

    val left = (ocrBox.left * scaleX).roundToInt().coerceIn(0, max(0, metadata.viewport.widthPx))
    val top = (ocrBox.top * scaleY).roundToInt().coerceIn(0, max(0, metadata.viewport.heightPx))
    val right = (ocrBox.right * scaleX).roundToInt().coerceIn(left, max(left, metadata.viewport.widthPx))
    val bottom = (ocrBox.bottom * scaleY).roundToInt().coerceIn(top, max(top, metadata.viewport.heightPx))
    return OcrBoundingBox(left = left, top = top, right = right, bottom = bottom)
  }

  fun webViewPxToDocumentPx(
    screenX: Float,
    screenY: Float,
    viewport: ViewportMetadata,
  ): Pair<Float, Float> {
    return (screenX + viewport.scrollX.toFloat()) to (screenY + viewport.scrollY.toFloat())
  }

  fun webViewPxToCssPx(
    screenX: Float,
    screenY: Float,
    viewport: ViewportMetadata,
  ): Pair<Float, Float> {
    val effectiveScale = max(0.25f, viewport.scale * viewport.density)
    return (screenX / effectiveScale) to (screenY / effectiveScale)
  }

  fun computeTapPoint(
    ocrBox: OcrBoundingBox,
    metadata: ScreenshotCaptureMetadata,
  ): VisualScreenPoint {
    val viewport = metadata.viewport
    val webViewBox = ocrToWebViewPx(ocrBox, metadata)
    val maxX = max(1f, (viewport.widthPx - 1).toFloat())
    val maxY = max(1f, (viewport.heightPx - 1).toFloat())
    val screenX = webViewBox.centerX.coerceIn(1f, maxX)
    val screenY = webViewBox.centerY.coerceIn(1f, maxY)
    val (docX, docY) = webViewPxToDocumentPx(screenX, screenY, viewport)
    val (cssX, cssY) = webViewPxToCssPx(screenX, screenY, viewport)
    val normX = if (viewport.widthPx > 0) (screenX / viewport.widthPx.toFloat()).coerceIn(0f, 1f) else 0f
    val normY = if (viewport.heightPx > 0) (screenY / viewport.heightPx.toFloat()).coerceIn(0f, 1f) else 0f
    return VisualScreenPoint(
      screenX = screenX,
      screenY = screenY,
      documentX = docX,
      documentY = docY,
      normalizedX = normX,
      normalizedY = normY,
      cssX = cssX,
      cssY = cssY,
    )
  }

  /**
   * Projects a saved selector's region into the current viewport's normalized space,
   * accounting for scroll changes (scrollX/scrollY), viewport dimension changes, and density/scale shifts.
   */
  fun projectSelectorToCurrentViewport(
    selector: VisualSelectorDefinition,
    currentMetadata: ScreenshotCaptureMetadata,
  ): ProjectedRegion {
    val savedVp = selector.viewportMetadata
    val currentVp = currentMetadata.viewport
    if (!savedVp.isValid() || !currentVp.isValid()) {
      return ProjectedRegion(
        expectedNormalizedRect = selector.normalizedRegion.clamped(),
        wasScrollAdjusted = false,
        wasViewportScaled = false,
      )
    }

    val savedDensityScale = max(0.25f, savedVp.density * savedVp.scale)
    val currentDensityScale = max(0.25f, currentVp.density * currentVp.scale)
    val densityRatio = currentDensityScale / savedDensityScale

    // Convert saved normalized viewport coordinates to saved document pixels
    val savedScreenLeft = selector.normalizedRegion.left * savedVp.widthPx
    val savedScreenTop = selector.normalizedRegion.top * savedVp.heightPx
    val savedScreenRight = selector.normalizedRegion.right * savedVp.widthPx
    val savedScreenBottom = selector.normalizedRegion.bottom * savedVp.heightPx

    val scrollDeltaX = currentVp.scrollX - savedVp.scrollX
    val scrollDeltaY = currentVp.scrollY - savedVp.scrollY
    val wasScrollAdjusted = abs(scrollDeltaX) >= 4 || abs(scrollDeltaY) >= 4
    val wasViewportScaled =
      abs(currentVp.widthPx - savedVp.widthPx) >= 8 ||
        abs(currentVp.heightPx - savedVp.heightPx) >= 8 ||
        abs(densityRatio - 1f) >= 0.05f

    // Adjust for scroll delta in physical pixels and scale delta for viewport/density changes
    val widthRatio = currentVp.widthPx.toFloat() / savedVp.widthPx.toFloat()
    val heightRatio = currentVp.heightPx.toFloat() / savedVp.heightPx.toFloat()

    val projectedLeftPx = (savedScreenLeft * widthRatio) - (scrollDeltaX * densityRatio)
    val projectedTopPx = (savedScreenTop * heightRatio) - (scrollDeltaY * densityRatio)
    val projectedRightPx = (savedScreenRight * widthRatio) - (scrollDeltaX * densityRatio)
    val projectedBottomPx = (savedScreenBottom * heightRatio) - (scrollDeltaY * densityRatio)

    val normLeft = projectedLeftPx / currentVp.widthPx.toFloat()
    val normTop = projectedTopPx / currentVp.heightPx.toFloat()
    val normRight = projectedRightPx / currentVp.widthPx.toFloat()
    val normBottom = projectedBottomPx / currentVp.heightPx.toFloat()

    // Keep unclamped awareness if scrolled completely offscreen, while providing clamped rect for scoring
    val isInViewport = normRight > 0f && normLeft < 1f && normBottom > 0f && normTop < 1f
    return ProjectedRegion(
      expectedNormalizedRect = NormalizedRect(normLeft, normTop, normRight, normBottom).clamped(),
      isInViewport = isInViewport,
      wasScrollAdjusted = wasScrollAdjusted,
      wasViewportScaled = wasViewportScaled,
    )
  }

  /**
   * Computes normalized center-to-center distance in [0..sqrt(2)], clamped to [0..1] for scoring.
   */
  fun normalizedCenterDistance(a: NormalizedRect, b: NormalizedRect): Float {
    val dx = a.centerX - b.centerX
    val dy = a.centerY - b.centerY
    return hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceIn(0f, 1.4142f)
  }

  /**
   * Hit-tests a normalized tap point [0..1] on the screenshot preview against OCR lines and blocks.
   * Prefers tightest enclosing line first, then nearest line within tolerance, then enclosing block.
   */
  fun hitTestRegions(
    normalizedX: Float,
    normalizedY: Float,
    lines: List<OcrTextLine>,
    blocks: List<OcrTextBlock>,
    hitTolerance: Float = 0.03f,
  ): VisualHitTestResult? {
    val nx = normalizedX.coerceIn(0f, 1f)
    val ny = normalizedY.coerceIn(0f, 1f)

    // 1. Direct containment in a line (smallest area wins for overlapping regions)
    val directLine = lines
      .filter { it.normalizedBounds.contains(nx, ny) }
      .minByOrNull { it.normalizedBounds.area }
    if (directLine != null) {
      return VisualHitTestResult.LineHit(directLine)
    }

    // 2. Expanded tolerance hit on lines (helps touch selection of small labels)
    val nearLine = lines
      .mapNotNull { line ->
        val b = line.normalizedBounds
        val expanded = NormalizedRect(
          left = (b.left - hitTolerance).coerceAtLeast(0f),
          top = (b.top - hitTolerance).coerceAtLeast(0f),
          right = (b.right + hitTolerance).coerceAtMost(1f),
          bottom = (b.bottom + hitTolerance).coerceAtMost(1f),
        )
        if (!expanded.contains(nx, ny)) return@mapNotNull null
        val dist = hypot((nx - b.centerX).toDouble(), (ny - b.centerY).toDouble()).toFloat()
        line to dist
      }
      .minByOrNull { it.second }
      ?.first
    if (nearLine != null) {
      return VisualHitTestResult.LineHit(nearLine)
    }

    // 3. Direct containment in a block
    val directBlock = blocks
      .filter { it.normalizedBounds.contains(nx, ny) }
      .minByOrNull { it.normalizedBounds.area }
    if (directBlock != null) {
      return VisualHitTestResult.BlockHit(directBlock)
    }

    return null
  }
}

data class ProjectedRegion(
  val expectedNormalizedRect: NormalizedRect,
  val isInViewport: Boolean = true,
  val wasScrollAdjusted: Boolean = false,
  val wasViewportScaled: Boolean = false,
)

sealed interface VisualHitTestResult {
  data class LineHit(val line: OcrTextLine) : VisualHitTestResult
  data class BlockHit(val block: OcrTextBlock) : VisualHitTestResult
}
