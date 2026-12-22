package com.uab.visual

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Resolves a [VisualSelectorDefinition] against an [OcrInspectionSnapshot].
 * Handles text matching, confidence thresholds, scroll/viewport projection, anchor proximity,
 * ambiguity detection, domain/page verification, stale screenshot rejection, and CAPTCHA blocking.
 */
class VisualTargetResolver(
  private val stalenessGuard: VisualStalenessGuard = VisualStalenessGuard(),
) {

  fun resolve(
    selector: VisualSelectorDefinition,
    snapshot: OcrInspectionSnapshot,
    liveViewport: ViewportMetadata? = null,
    nowMillis: Long = System.currentTimeMillis(),
    maxSnapshotAgeMillis: Long = VisualStalenessGuard.DEFAULT_AUTOMATION_MAX_AGE_MILLIS,
    rejectOnScrollOrResize: Boolean = false,
  ): VisualTargetResolutionOutcome {
    // 1. Block CAPTCHA / anti-bot targets immediately
    VisualSafetyClassifier.detectCaptchaBlockReason(
      selector.expectedText,
      selector.name,
      selector.anchorText,
    )?.let { reason ->
      return VisualTargetResolutionOutcome.SensitiveOrBlockedTarget(
        reason = reason,
        category = "CAPTCHA_PROHIBITED",
      )
    }

    // 2. Validate snapshot staleness against live WebView state
    if (snapshot.isStale) {
      return VisualTargetResolutionOutcome.StaleScreenshot(
        snapshot.staleReason ?: "OCR snapshot is marked stale.",
      )
    }
    if (liveViewport != null) {
      when (
        val freshness = stalenessGuard.validateSnapshot(
          snapshot = snapshot,
          liveViewport = liveViewport,
          nowMillis = nowMillis,
          maxAgeMillis = maxSnapshotAgeMillis,
          rejectOnScrollOrResize = rejectOnScrollOrResize,
        )
      ) {
        is VisualStalenessCheckResult.Stale -> {
          return VisualTargetResolutionOutcome.StaleScreenshot(freshness.reason)
        }
        VisualStalenessCheckResult.Fresh -> Unit
      }
    }

    // 3. Verify expected page domain if configured
    val currentUrl = liveViewport?.pageUrl?.ifBlank { snapshot.viewport.pageUrl } ?: snapshot.viewport.pageUrl
    if (selector.targetDomain.isNotBlank() && currentUrl.isNotBlank()) {
      val actualHost = VisualStalenessGuard.extractHost(currentUrl)
      val expectedDomain = selector.targetDomain.trim().lowercase().removePrefix("www.")
      val normalizedActual = actualHost.removePrefix("www.")
      if (normalizedActual.isNotBlank() &&
        normalizedActual != expectedDomain &&
        !normalizedActual.endsWith(".$expectedDomain")
      ) {
        return VisualTargetResolutionOutcome.PageChangedUnexpectedly(
          expectedDomain = selector.targetDomain,
          actualUrl = currentUrl,
          reason = "Expected domain '${selector.targetDomain}', but active page is '$actualHost'.",
        )
      }
    }

    val expectedText = selector.expectedText.trim()
    if (expectedText.isBlank()) {
      return VisualTargetResolutionOutcome.NotFound("Visual selector expectedText is empty.")
    }

    // 4. Project saved selector region into the current viewport (scroll + resize + density aware)
    val projected = VisualCoordinateMapper.projectSelectorToCurrentViewport(
      selector = selector,
      currentMetadata = snapshot.metadata,
    )

    // Locate optional anchor region to disambiguate duplicate labels
    val anchorRect = selector.anchorText?.trim()?.takeIf { it.isNotBlank() }?.let { anchor ->
      snapshot.recognition.lines
        .firstOrNull { it.text.contains(anchor, ignoreCase = true) }
        ?.normalizedBounds
    }

    // 5. Evaluate line candidates first; also evaluate blocks when expectedText spans multiple lines
    // or when lines did not yield a text match.
    val rawCandidates = mutableListOf<VisualMatchCandidate>()
    for (line in snapshot.recognition.lines) {
      val textScore = computeTextMatchScore(
        expected = expectedText,
        actual = line.text,
        mode = selector.matchMode,
      )
      if (textScore <= 0f) continue

      // Refuse to target CAPTCHA text discovered dynamically in OCR output
      if (VisualSafetyClassifier.detectCaptchaBlockReason(line.text) != null) {
        return VisualTargetResolutionOutcome.SensitiveOrBlockedTarget(
          reason = "Matched OCR region belongs to a CAPTCHA or human-verification prompt.",
          category = "CAPTCHA_PROHIBITED",
        )
      }

      rawCandidates += buildCandidate(
        regionId = line.id,
        isBlock = false,
        text = line.text,
        ocrConfidence = line.confidence,
        ocrBox = line.boundingBox,
        normalizedBounds = line.normalizedBounds,
        textMatchScore = textScore,
        projected = projected,
        anchorRect = anchorRect,
        selector = selector,
        metadata = snapshot.metadata,
      )
    }

    val shouldCheckBlocks = expectedText.contains('\n') || rawCandidates.isEmpty()
    if (shouldCheckBlocks) {
      for (block in snapshot.recognition.blocks) {
        val textScore = computeTextMatchScore(
          expected = expectedText,
          actual = block.text,
          mode = selector.matchMode,
        )
        if (textScore <= 0f) continue
        if (VisualSafetyClassifier.detectCaptchaBlockReason(block.text) != null) {
          return VisualTargetResolutionOutcome.SensitiveOrBlockedTarget(
            reason = "Matched OCR block belongs to a CAPTCHA or human-verification prompt.",
            category = "CAPTCHA_PROHIBITED",
          )
        }
        rawCandidates += buildCandidate(
          regionId = block.id,
          isBlock = true,
          text = block.text,
          ocrConfidence = block.confidence,
          ocrBox = block.boundingBox,
          normalizedBounds = block.normalizedBounds,
          textMatchScore = textScore,
          projected = projected,
          anchorRect = anchorRect,
          selector = selector,
          metadata = snapshot.metadata,
        )
      }
    }

    if (rawCandidates.isEmpty()) {
      return VisualTargetResolutionOutcome.NotFound(
        "No visible OCR text matched '${VisualSafetyClassifier.sanitizeForDiagnosticLog(expectedText)}' (${selector.matchMode.displayName}).",
      )
    }

    val sorted = rawCandidates.sortedWith(
      compareByDescending<VisualMatchCandidate> { it.combinedScore }
        .thenByDescending { it.textMatchScore }
        .thenByDescending { it.ocrConfidence },
    )
    val best = sorted.first()
    val effectiveMinConfidence = selector.minConfidence.coerceIn(
      VisualSelectorDefinition.MIN_ALLOWED_CONFIDENCE,
      VisualSelectorDefinition.MAX_ALLOWED_CONFIDENCE,
    )

    // 6. Enforce confidence threshold (both OCR recognition confidence and combined score)
    if (best.ocrConfidence < effectiveMinConfidence || best.combinedScore < effectiveMinConfidence * 0.85f) {
      return VisualTargetResolutionOutcome.LowConfidence(
        bestCandidate = best,
        minRequiredConfidence = effectiveMinConfidence,
        reason = "OCR confidence ${(best.ocrConfidence * 100).toInt()}% (score ${(best.combinedScore * 100).toInt()}%) is below required ${(effectiveMinConfidence * 100).toInt()}%.",
      )
    }

    // 7. Ambiguity check: two spatially distinct matches with close scores
    if (sorted.size >= 2) {
      val runnerUp = sorted[1]
      val iou = best.normalizedBounds.intersectionOverUnion(runnerUp.normalizedBounds)
      val scoreGap = best.combinedScore - runnerUp.combinedScore
      val runnerUpQualifies = runnerUp.ocrConfidence >= effectiveMinConfidence * 0.85f
      if (iou < 0.35f && runnerUpQualifies && scoreGap < AMBIGUITY_SCORE_MARGIN) {
        return VisualTargetResolutionOutcome.Ambiguous(
          candidates = sorted.take(5),
          reason = "Multiple visual targets matched '${VisualSafetyClassifier.sanitizeForDiagnosticLog(expectedText)}' with similar scores (${(best.combinedScore * 100).toInt()}% vs ${(runnerUp.combinedScore * 100).toInt()}%). User selection required.",
        )
      }
    }

    val summary = buildString {
      append("Matched '${VisualSafetyClassifier.sanitizeForDiagnosticLog(best.matchedText)}'")
      append(" at (${best.tapPoint.screenX.toInt()}, ${best.tapPoint.screenY.toInt()}) px")
      append(" [ocr=${(best.ocrConfidence * 100).toInt()}%, score=${(best.combinedScore * 100).toInt()}%]")
      if (best.wasScrollAdjusted) append(" [scroll-adjusted]")
      if (best.wasViewportScaled) append(" [viewport-scaled]")
    }

    return VisualTargetResolutionOutcome.Resolved(
      candidate = best,
      allCandidates = sorted.take(5),
      diagnosticSummary = summary,
    )
  }

  private fun buildCandidate(
    regionId: String,
    isBlock: Boolean,
    text: String,
    ocrConfidence: Float,
    ocrBox: OcrBoundingBox,
    normalizedBounds: NormalizedRect,
    textMatchScore: Float,
    projected: ProjectedRegion,
    anchorRect: NormalizedRect?,
    selector: VisualSelectorDefinition,
    metadata: ScreenshotCaptureMetadata,
  ): VisualMatchCandidate {
    val hasSavedRegion = selector.normalizedRegion.isValid()
    val distance = if (hasSavedRegion) {
      VisualCoordinateMapper.normalizedCenterDistance(
        projected.expectedNormalizedRect,
        normalizedBounds,
      )
    } else {
      0f
    }
    val iou = if (hasSavedRegion) {
      projected.expectedNormalizedRect.intersectionOverUnion(normalizedBounds)
    } else {
      0f
    }

    val spatialScore = if (!hasSavedRegion) {
      0.70f
    } else {
      val proximity = (1f - (distance / 0.85f)).coerceIn(0f, 1f)
      ((iou * 0.45f) + (proximity * 0.55f)).coerceIn(0f, 1f)
    }

    val anchorProximity = if (anchorRect != null) {
      val distToAnchor = VisualCoordinateMapper.normalizedCenterDistance(anchorRect, normalizedBounds)
      (1f - (distToAnchor / 0.50f)).coerceIn(0f, 1f)
    } else {
      0f
    }
    val anchorBonus = anchorProximity * 0.16f

    val combined = if (anchorRect != null) {
      (
        (textMatchScore * 0.42f) +
          (ocrConfidence.coerceIn(0f, 1f) * 0.26f) +
          (spatialScore * 0.16f) +
          anchorBonus
        ).coerceIn(0f, 1f)
    } else {
      (
        (textMatchScore * 0.48f) +
          (ocrConfidence.coerceIn(0f, 1f) * 0.30f) +
          (spatialScore * 0.22f)
        ).coerceIn(0f, 1f)
    }

    val webViewBox = VisualCoordinateMapper.ocrToWebViewPx(ocrBox, metadata)
    val tapPoint = VisualCoordinateMapper.computeTapPoint(ocrBox, metadata)

    return VisualMatchCandidate(
      regionId = regionId,
      isBlock = isBlock,
      matchedText = text,
      ocrConfidence = ocrConfidence.coerceIn(0f, 1f),
      textMatchScore = textMatchScore,
      spatialScore = spatialScore,
      anchorBonus = anchorBonus,
      combinedScore = combined,
      ocrBoundingBox = ocrBox,
      normalizedBounds = normalizedBounds,
      webViewBoundingBox = webViewBox,
      tapPoint = tapPoint,
      positionDriftFraction = distance,
      wasScrollAdjusted = projected.wasScrollAdjusted,
      wasViewportScaled = projected.wasViewportScaled,
    )
  }

  fun computeTextMatchScore(
    expected: String,
    actual: String,
    mode: VisualTextMatchMode,
  ): Float {
    val normExpected = normalizeWhitespace(expected)
    val normActual = normalizeWhitespace(actual)
    if (normExpected.isEmpty() || normActual.isEmpty()) return 0f

    return when (mode) {
      VisualTextMatchMode.EXACT -> if (normActual == normExpected) 1.0f else 0f
      VisualTextMatchMode.EXACT_IGNORE_CASE -> if (normActual.equals(normExpected, ignoreCase = true)) 1.0f else 0f
      VisualTextMatchMode.CONTAINS -> {
        if (!normActual.contains(normExpected)) {
          0f
        } else {
          val ratio = normExpected.length.toFloat() / max(normActual.length, normExpected.length).toFloat()
          (0.75f + 0.25f * ratio).coerceIn(0f, 1f)
        }
      }
      VisualTextMatchMode.CONTAINS_IGNORE_CASE -> {
        if (!normActual.contains(normExpected, ignoreCase = true)) {
          0f
        } else {
          val ratio = normExpected.length.toFloat() / max(normActual.length, normExpected.length).toFloat()
          (0.74f + 0.26f * ratio).coerceIn(0f, 1f)
        }
      }
      VisualTextMatchMode.STARTS_WITH_IGNORE_CASE -> {
        if (!normActual.startsWith(normExpected, ignoreCase = true)) {
          0f
        } else {
          val ratio = normExpected.length.toFloat() / max(normActual.length, normExpected.length).toFloat()
          (0.80f + 0.20f * ratio).coerceIn(0f, 1f)
        }
      }
      VisualTextMatchMode.FUZZY_TOKEN -> computeFuzzyScore(normExpected, normActual)
    }
  }

  private fun computeFuzzyScore(expected: String, actual: String): Float {
    val expLower = expected.lowercase()
    val actLower = actual.lowercase()
    if (expLower == actLower) return 1.0f
    if (actLower.contains(expLower)) return 0.90f

    val expTokens = tokenize(expLower)
    val actTokens = tokenize(actLower)
    if (expTokens.isEmpty() || actTokens.isEmpty()) return 0f

    val overlap = expTokens.count { token ->
      actTokens.any { candidate ->
        candidate == token || normalizedLevenshteinSimilarity(token, candidate) >= 0.80f
      }
    }
    val tokenScore = overlap.toFloat() / expTokens.size.toFloat()
    val charSim = normalizedLevenshteinSimilarity(expLower, actLower)
    val blended = (tokenScore * 0.65f) + (charSim * 0.35f)
    return if (blended >= 0.62f) blended.coerceIn(0f, 1f) else 0f
  }

  private fun tokenize(text: String): List<String> =
    text.split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }

  private fun normalizedLevenshteinSimilarity(a: String, b: String): Float {
    val maxLen = max(a.length, b.length)
    if (maxLen == 0) return 1f
    if (abs(a.length - b.length) > maxLen / 2 + 2) return 0f
    val dp = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
      var prev = dp[0]
      dp[0] = i
      for (j in 1..b.length) {
        val temp = dp[j]
        val cost = if (a[i - 1] == b[j - 1]) 0 else 1
        dp[j] = min(min(dp[j] + 1, dp[j - 1] + 1), prev + cost)
        prev = temp
      }
    }
    val dist = dp[b.length]
    return (1f - (dist.toFloat() / maxLen.toFloat())).coerceIn(0f, 1f)
  }

  private fun normalizeWhitespace(input: String): String =
    input.replace(Regex("\\s+"), " ").trim()

  companion object {
    const val AMBIGUITY_SCORE_MARGIN = 0.08f
  }
}
