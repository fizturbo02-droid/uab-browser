package com.uab.automation

import com.uab.core.AppResult
import com.uab.inspector.ElementBounds
import com.uab.inspector.SelectorType
import com.uab.recorder.ElementReidentificationOutcome
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecorderSensitiveDataGuard
import com.uab.recorder.SerializedSelector
import com.uab.visual.NormalizedRect
import com.uab.visual.OcrBoundingBox
import com.uab.visual.OcrInspectionSnapshot
import com.uab.visual.OcrTextRecognizer
import com.uab.visual.ViewportMetadata
import com.uab.visual.VisualActionPayload
import com.uab.visual.VisualCoordinateMapper
import com.uab.visual.VisualMatchCandidate
import com.uab.visual.VisualSafetyClassifier
import com.uab.visual.VisualSelectorDefinition
import com.uab.visual.VisualStalenessCheckResult
import com.uab.visual.VisualStalenessGuard
import com.uab.visual.VisualTargetResolutionOutcome
import com.uab.visual.VisualTargetResolver
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Executes Milestone 10 visual OCR click steps inside the existing [AutomationActionExecutor]
 * pipeline (single execution engine, zero duplicate coordinators).
 *
 * Safety invariants:
 * - DOM selectors remain preferred whenever `preferDomFirst` is true and a DOM selector exists.
 * - Captures ONLY the visible in-app WebView viewport via [AutomationWebViewPort.captureVisibleScreenshot].
 * - Rejects CAPTCHA / anti-bot targets and stale screenshots after navigation or layout shifts.
 * - Pauses for explicit single-use confirmation on low confidence, ambiguous matches, unexpected
 *   page changes, large position drift, or consequential actions.
 * - Always refreshes the screenshot and re-verifies target presence/position before dispatching
 *   a consequential tap (or a tap approved after confirmation).
 */
class VisualAutomationAdapter(
  private val ocrRecognizer: OcrTextRecognizer,
  private val safetyGuard: AutomationSafetyGuard,
  private val targetResolver: VisualTargetResolver = VisualTargetResolver(),
  private val stalenessGuard: VisualStalenessGuard = VisualStalenessGuard(),
  private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {
  private val json = Json { ignoreUnknownKeys = true }

  suspend fun executeVisualClick(
    action: RecordedActionRecord,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    selectedCandidateIndex: Int? = null,
    confirmationGrant: ConfirmationGrant? = null,
    domFirstAttempt: (suspend (RecordedActionRecord) -> ActionStepOutcome)? = null,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome {
    val rawJson = action.payload.visualSelectorJson
    if (rawJson.isNullOrBlank()) {
      return failedOutcome(
        category = AutomationFailureCategory.VALIDATION_ERROR,
        message = "VISUAL_CLICK step #${action.sequenceNumber} is missing visualSelectorJson.",
        action = action,
      )
    }

    val payload = runCatching { json.decodeFromString<VisualActionPayload>(rawJson) }.getOrNull()
      ?: return failedOutcome(
        category = AutomationFailureCategory.VALIDATION_ERROR,
        message = "VISUAL_CLICK step #${action.sequenceNumber} has unreadable visual selector payload.",
        action = action,
      )

    val selector = payload.selector

    // 1. Block CAPTCHA / anti-bot bypass attempts before touching WebView
    VisualSafetyClassifier.detectCaptchaBlockReason(
      selector.expectedText,
      selector.name,
      selector.anchorText,
    )?.let { reason ->
      onDiagnostic(
        AutomationDiagnosticEventType.VISUAL_OCR_FAILED,
        AutomationDiagnosticSeverity.ERROR,
        "Step #${action.sequenceNumber} blocked by anti-CAPTCHA safety rule: $reason",
      )
      return failedOutcome(
        category = AutomationFailureCategory.SECURITY_RESTRICTION,
        message = reason,
        action = action,
      )
    }

    // 2. DOM-first preference: try configured DOM selector before falling back to OCR
    val domSelectorValue = selector.fallbackDomSelector?.trim()?.takeIf { it.isNotBlank() }
      ?: action.target.primarySelector?.value?.trim()?.takeIf { it.isNotBlank() }
    if (selector.preferDomFirst && !domSelectorValue.isNullOrBlank() && domFirstAttempt != null) {
      val domAction = action.copy(
        actionType = RecordedActionType.CLICK,
        target = action.target.copy(
          primarySelector = action.target.primarySelector
            ?: SerializedSelector(type = SelectorType.CSS.name, value = domSelectorValue, confidence = 0.90f),
        ),
      )
      val domOutcome = domFirstAttempt(domAction)
      when (domOutcome) {
        is ActionStepOutcome.Succeeded,
        is ActionStepOutcome.NeedsConsequentialConfirmation,
        is ActionStepOutcome.NeedsAmbiguousSelection,
        is ActionStepOutcome.NeedsSecurityReview,
        -> return domOutcome
        is ActionStepOutcome.Failed -> {
          // Only fall back to OCR when DOM lookup couldn't reliably resolve/interact with the element.
          val shouldFallbackToOcr = domOutcome.failure.category in setOf(
            AutomationFailureCategory.ELEMENT_NOT_FOUND,
            AutomationFailureCategory.SELECTOR_INVALID,
            AutomationFailureCategory.ELEMENT_NOT_INTERACTABLE,
            AutomationFailureCategory.EVALUATION_FAILED,
          )
          if (!shouldFallbackToOcr) {
            return domOutcome
          }
          onDiagnostic(
            AutomationDiagnosticEventType.SELECTOR_FALLBACK_USED,
            AutomationDiagnosticSeverity.WARNING,
            "Step #${action.sequenceNumber}: DOM selector '$domSelectorValue' unavailable (${domOutcome.failure.category.name}); falling back to OCR visual target '${VisualSafetyClassifier.sanitizeForDiagnosticLog(selector.expectedText)}'.",
          )
        }
      }
    }

    // 3. Capture visible WebView screenshot and run on-device OCR
    onDiagnostic(
      AutomationDiagnosticEventType.VISUAL_OCR_CAPTURE_STARTED,
      AutomationDiagnosticSeverity.INFO,
      "Step #${action.sequenceNumber}: capturing visible WebView viewport for OCR target '${VisualSafetyClassifier.sanitizeForDiagnosticLog(selector.expectedText)}'.",
    )

    val initialSnapshot = captureAndRecognize(action, port, onDiagnostic)
      ?: return failedOutcome(
        category = AutomationFailureCategory.VISUAL_OCR_FAILED,
        message = "Failed to capture visible WebView screenshot or run OCR for step #${action.sequenceNumber}.",
        action = action,
      )

    if (initialSnapshot is SnapshotCaptureStep.Failure) {
      return initialSnapshot.outcome
    }
    val snapshot = (initialSnapshot as SnapshotCaptureStep.Success).snapshot

    val liveViewport = port.getLiveViewportMetadata() ?: snapshot.viewport
    val sanitizedPageUrl = RecorderSensitiveDataGuard.sanitizeUrl(port.currentUrl.ifBlank { liveViewport.pageUrl })

    // 4. Resolve visual target against OCR snapshot
    val resolution = targetResolver.resolve(
      selector = selector,
      snapshot = snapshot,
      liveViewport = liveViewport,
      nowMillis = nowMillis(),
    )

    val selectedCandidate: VisualMatchCandidate
    var extraConfirmationReasons = mutableListOf<String>()

    when (resolution) {
      is VisualTargetResolutionOutcome.SensitiveOrBlockedTarget -> {
        onDiagnostic(
          AutomationDiagnosticEventType.VISUAL_OCR_FAILED,
          AutomationDiagnosticSeverity.ERROR,
          "Step #${action.sequenceNumber}: ${resolution.reason}",
        )
        return failedOutcome(
          category = AutomationFailureCategory.SECURITY_RESTRICTION,
          message = resolution.reason,
          action = action,
        )
      }

      is VisualTargetResolutionOutcome.StaleScreenshot -> {
        onDiagnostic(
          AutomationDiagnosticEventType.VISUAL_OCR_FAILED,
          AutomationDiagnosticSeverity.WARNING,
          "Step #${action.sequenceNumber}: rejected stale OCR screenshot (${resolution.reason}).",
        )
        return failedOutcome(
          category = AutomationFailureCategory.VISUAL_TARGET_STALE,
          message = "OCR screenshot became stale before target resolution: ${resolution.reason}",
          action = action,
        )
      }

      is VisualTargetResolutionOutcome.NotFound -> {
        onDiagnostic(
          AutomationDiagnosticEventType.VISUAL_OCR_FAILED,
          AutomationDiagnosticSeverity.WARNING,
          "Step #${action.sequenceNumber}: ${resolution.reason}",
        )
        return failedOutcome(
          category = AutomationFailureCategory.ELEMENT_NOT_FOUND,
          message = resolution.reason,
          action = action,
        )
      }

      is VisualTargetResolutionOutcome.PageChangedUnexpectedly -> {
        val pageChangeFingerprint = "visual:page_change:${selector.id}:${sanitizedPageUrl}"
        val grantMatches = confirmationGrant != null && confirmationGrant.matches(
          executionId = context.executionId,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          targetFingerprint = pageChangeFingerprint,
          pageUrl = sanitizedPageUrl,
          navigationGeneration = port.navigationGeneration,
          webViewInstanceId = port.webViewInstanceId,
        )
        if (!grantMatches) {
          onDiagnostic(
            AutomationDiagnosticEventType.VISUAL_OCR_CONFIRMATION_REQUIRED,
            AutomationDiagnosticSeverity.WARNING,
            "Step #${action.sequenceNumber}: unexpected page/domain change (${resolution.reason}); pausing for user confirmation.",
          )
          return ActionStepOutcome.NeedsConsequentialConfirmation(
            assessment = ConsequentialAssessment(
              requiresConfirmation = true,
              category = ConsequentialActionCategory.UNKNOWN_CONSEQUENTIAL,
              title = "Confirm Visual Action After Page Change",
              explanation = "Step #${action.sequenceNumber} expected domain \"${resolution.expectedDomain}\", but the active page is \"${sanitizedPageUrl}\". Confirm before continuing visual automation.",
              riskReasons = listOf(
                resolution.reason,
                "Visual target: ${VisualSafetyClassifier.sanitizeForDiagnosticLog(selector.expectedText)}",
              ),
              formTargetHost = sanitizedPageUrl,
              destinationUrl = sanitizedPageUrl,
            ),
            targetLabel = selector.name.ifBlank { selector.expectedText },
            targetFingerprint = pageChangeFingerprint,
            pageUrl = sanitizedPageUrl,
            navigationGeneration = port.navigationGeneration,
            webViewInstanceId = port.webViewInstanceId,
          )
        }
        // User explicitly confirmed continuing on the changed page; re-resolve ignoring domain mismatch
        val relaxedOutcome = targetResolver.resolve(
          selector = selector.copy(targetDomain = ""),
          snapshot = snapshot,
          liveViewport = liveViewport,
          nowMillis = nowMillis(),
        )
        when (relaxedOutcome) {
          is VisualTargetResolutionOutcome.Resolved -> {
            selectedCandidate = relaxedOutcome.candidate
            extraConfirmationReasons += "Page domain differed from saved selector (${resolution.expectedDomain})."
          }
          else -> {
            return failedOutcome(
              category = AutomationFailureCategory.NAVIGATION_UNEXPECTED,
              message = "After page change confirmation, visual target could not be cleanly resolved.",
              action = action,
            )
          }
        }
      }

      is VisualTargetResolutionOutcome.Ambiguous -> {
        val candidates = resolution.candidates
        if (selectedCandidateIndex == null || selectedCandidateIndex !in candidates.indices) {
          onDiagnostic(
            AutomationDiagnosticEventType.VISUAL_OCR_CONFIRMATION_REQUIRED,
            AutomationDiagnosticSeverity.WARNING,
            "Step #${action.sequenceNumber}: ${resolution.reason}",
          )
          return ActionStepOutcome.NeedsAmbiguousSelection(
            selectorUsed = "visual:${VisualSafetyClassifier.sanitizeForDiagnosticLog(selector.expectedText)}",
            candidates = candidates.mapIndexed { idx, candidate ->
              AmbiguousElementCandidate(
                index = idx,
                tagName = if (candidate.isBlock) "ocr-block" else "ocr-line",
                elementCategory = "VISUAL_OCR",
                accessibleName = "${VisualSafetyClassifier.sanitizeForDiagnosticLog(candidate.matchedText)} (${(candidate.ocrConfidence * 100).toInt()}%)",
                textPreview = "OCR ${(candidate.ocrConfidence * 100).toInt()}% • score ${(candidate.combinedScore * 100).toInt()}% • (${candidate.tapPoint.screenX.toInt()}, ${candidate.tapPoint.screenY.toInt()})px",
                selector = "visual:${candidate.regionId}",
                bounds = ElementBounds(
                  left = candidate.webViewBoundingBox.left.toFloat(),
                  top = candidate.webViewBoundingBox.top.toFloat(),
                  width = candidate.webViewBoundingBox.width.toFloat(),
                  height = candidate.webViewBoundingBox.height.toFloat(),
                ),
              )
            },
          )
        }
        selectedCandidate = candidates[selectedCandidateIndex]
      }

      is VisualTargetResolutionOutcome.LowConfidence -> {
        selectedCandidate = resolution.bestCandidate
        extraConfirmationReasons += resolution.reason
      }

      is VisualTargetResolutionOutcome.Resolved -> {
        selectedCandidate = resolution.candidate
      }
    }

    // 5. Evaluate consequential action classification + low confidence / high drift confirmation guard
    val semanticMeta = TargetSemanticMetadata(
      tagName = "button",
      ariaRole = "button",
      accessibleName = selectedCandidate.matchedText,
      visibleText = selectedCandidate.matchedText,
      currentPageUrl = sanitizedPageUrl,
    )
    val consequentialAssessment = safetyGuard.assessConsequentialAction(
      action = action,
      formActionHost = null,
      hasSensitiveFormFields = false,
      resolvedLabel = selectedCandidate.matchedText,
      semanticMetadata = semanticMeta,
    )

    if (selectedCandidate.ocrConfidence < payload.requireConfirmationBelowConfidence) {
      extraConfirmationReasons += "OCR confidence ${(selectedCandidate.ocrConfidence * 100).toInt()}% is below auto-tap threshold ${(payload.requireConfirmationBelowConfidence * 100).toInt()}%."
    }
    if (selector.normalizedRegion.isValid() && selectedCandidate.positionDriftFraction > payload.maxPositionDriftFraction) {
      extraConfirmationReasons += "Target moved ${(selectedCandidate.positionDriftFraction * 100).toInt()}% from its saved viewport position."
    }

    val isConsequential = consequentialAssessment.requiresConfirmation
    val requiresUserConfirmation = isConsequential || extraConfirmationReasons.isNotEmpty()
    val fingerprint = buildVisualFingerprint(selector, selectedCandidate)

    if (requiresUserConfirmation) {
      val grantValid = confirmationGrant != null && confirmationGrant.matches(
        executionId = context.executionId,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        targetFingerprint = fingerprint,
        pageUrl = sanitizedPageUrl,
        navigationGeneration = port.navigationGeneration,
        webViewInstanceId = port.webViewInstanceId,
      )
      if (!grantValid) {
        val mergedReasons = (consequentialAssessment.riskReasons + extraConfirmationReasons).distinct()
        val finalAssessment = if (isConsequential) {
          consequentialAssessment.copy(riskReasons = mergedReasons)
        } else {
          ConsequentialAssessment(
            requiresConfirmation = true,
            category = ConsequentialActionCategory.UNKNOWN_CONSEQUENTIAL,
            title = "Confirm Visual OCR Tap",
            explanation = "Step #${action.sequenceNumber} matched \"${VisualSafetyClassifier.sanitizeForDiagnosticLog(selectedCandidate.matchedText)}\" via OCR (${(selectedCandidate.ocrConfidence * 100).toInt()}% confidence). Confirm before tapping (${selectedCandidate.tapPoint.screenX.toInt()}, ${selectedCandidate.tapPoint.screenY.toInt()}) px.",
            riskReasons = mergedReasons,
            formTargetHost = sanitizedPageUrl,
            destinationUrl = sanitizedPageUrl,
          )
        }
        onDiagnostic(
          AutomationDiagnosticEventType.VISUAL_OCR_CONFIRMATION_REQUIRED,
          AutomationDiagnosticSeverity.WARNING,
          "Step #${action.sequenceNumber}: pausing for visual confirmation (${mergedReasons.joinToString("; ")}).",
        )
        return ActionStepOutcome.NeedsConsequentialConfirmation(
          assessment = finalAssessment,
          targetLabel = VisualSafetyClassifier.sanitizeForDiagnosticLog(selectedCandidate.matchedText),
          targetFingerprint = fingerprint,
          pageUrl = sanitizedPageUrl,
          navigationGeneration = port.navigationGeneration,
          webViewInstanceId = port.webViewInstanceId,
        )
      }
    }

    // 6. Mandatory fresh screenshot refresh before consequential taps (or after confirmation pause)
    val finalCandidate = if (isConsequential || (requiresUserConfirmation && payload.refreshScreenshotBeforeTap)) {
      val refreshed = refreshAndVerifyCandidateBeforeTap(
        action = action,
        selector = selector,
        confirmedCandidate = selectedCandidate,
        expectedNavGen = port.navigationGeneration,
        expectedUrl = port.currentUrl,
        port = port,
        onDiagnostic = onDiagnostic,
      )
      when (refreshed) {
        is RefreshVerificationStep.Verified -> refreshed.candidate
        is RefreshVerificationStep.Aborted -> return refreshed.outcome
      }
    } else {
      // Non-consequential tap still checks that page hasn't navigated or been destroyed since OCR
      val currentLive = port.getLiveViewportMetadata()
      if (currentLive != null) {
        when (
          val freshness = stalenessGuard.validateSnapshot(
            snapshot = snapshot,
            liveViewport = currentLive,
            nowMillis = nowMillis(),
            rejectOnScrollOrResize = true,
          )
        ) {
          is VisualStalenessCheckResult.Stale -> {
            return failedOutcome(
              category = AutomationFailureCategory.VISUAL_TARGET_STALE,
              message = "Aborted visual tap because viewport changed after OCR: ${freshness.reason}",
              action = action,
            )
          }
          VisualStalenessCheckResult.Fresh -> Unit
        }
      }
      selectedCandidate
    }

    // 7. Dispatch controlled native touch tap inside bound in-app WebView
    if (!port.supportsNativeTap) {
      return failedOutcome(
        category = AutomationFailureCategory.UNSUPPORTED_ACTION,
        message = "Bound WebView port does not support native coordinate tap dispatch.",
        action = action,
      )
    }

    val tap = finalCandidate.tapPoint
    val tapResult = withTimeoutOrNull(config.timeoutPolicy.standardActionMillis) {
      suspendCancellableCoroutine { cont ->
        port.dispatchNativeTapDetailed(tap.normalizedX, tap.normalizedY) { res ->
          if (cont.isActive) cont.resume(res)
        }
      }
    } ?: NativeTapDispatchResult(
      dispatched = false,
      failureReason = "Timed out dispatching visual coordinate tap.",
    )

    onDiagnostic(
      AutomationDiagnosticEventType.INTERACTION_METHOD_RECORDED,
      AutomationDiagnosticSeverity.INFO,
      "Step #${action.sequenceNumber} visual tap mechanism=${tapResult.mechanism.name} at (${tap.screenX.toInt()}, ${tap.screenY.toInt()})px [norm=(${"%.3f".format(tap.normalizedX)}, ${"%.3f".format(tap.normalizedY)})], dispatched=${tapResult.dispatched}.",
    )

    if (!tapResult.dispatched) {
      onDiagnostic(
        AutomationDiagnosticEventType.VISUAL_OCR_FAILED,
        AutomationDiagnosticSeverity.ERROR,
        "Step #${action.sequenceNumber}: visual tap dispatch failed (${tapResult.failureReason ?: "rejected"}).",
      )
      return ActionStepOutcome.Failed(
        failure = AutomationFailure(
          category = if (port.isDestroyed) AutomationFailureCategory.WEBVIEW_DESTROYED else AutomationFailureCategory.ACTION_EXECUTION_FAILED,
          message = tapResult.failureReason ?: "Visual coordinate tap was not accepted by WebView.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = "visual:${selector.id}",
        ),
        outcomeUncertain = isConsequential,
        isConsequentialAction = isConsequential,
      )
    }

    val safeMatched = VisualSafetyClassifier.sanitizeForDiagnosticLog(finalCandidate.matchedText)
    onDiagnostic(
      AutomationDiagnosticEventType.VISUAL_OCR_TARGET_RESOLVED,
      AutomationDiagnosticSeverity.INFO,
      "Step #${action.sequenceNumber}: tapped OCR target '$safeMatched' (${(finalCandidate.ocrConfidence * 100).toInt()}%) at (${tap.screenX.toInt()}, ${tap.screenY.toInt()})px.",
    )

    return ActionStepOutcome.Succeeded(
      resolvedSelector = "visual:${selector.name.ifBlank { safeMatched }}",
      reidentificationOutcome = ElementReidentificationOutcome.EXACT_MATCH,
      usedFallbackSelector = !domSelectorValue.isNullOrBlank(),
      message = "Visual OCR tap dispatched on \"$safeMatched\" (${(finalCandidate.ocrConfidence * 100).toInt()}% confidence) at (${tap.screenX.toInt()}, ${tap.screenY.toInt()})px.",
    )
  }

  private sealed interface SnapshotCaptureStep {
    data class Success(val snapshot: OcrInspectionSnapshot) : SnapshotCaptureStep
    data class Failure(val outcome: ActionStepOutcome.Failed) : SnapshotCaptureStep
  }

  private suspend fun captureAndRecognize(
    action: RecordedActionRecord,
    port: AutomationWebViewPort,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): SnapshotCaptureStep {
    if (port.isDestroyed) {
      return SnapshotCaptureStep.Failure(
        failedOutcome(
          category = AutomationFailureCategory.WEBVIEW_DESTROYED,
          message = "Bound WebView was destroyed before screenshot capture.",
          action = action,
        ),
      )
    }
    val screenshotRes = port.captureVisibleScreenshot()
    if (screenshotRes is AppResult.Failure) {
      onDiagnostic(
        AutomationDiagnosticEventType.VISUAL_OCR_FAILED,
        AutomationDiagnosticSeverity.ERROR,
        "Step #${action.sequenceNumber}: screenshot capture failed (${screenshotRes.error.message}).",
      )
      return SnapshotCaptureStep.Failure(
        failedOutcome(
          category = AutomationFailureCategory.VISUAL_OCR_FAILED,
          message = screenshotRes.error.message,
          action = action,
        ),
      )
    }
    val screenshot = (screenshotRes as AppResult.Success).value
    val ocrRes = ocrRecognizer.recognize(screenshot)
    if (ocrRes is AppResult.Failure) {
      onDiagnostic(
        AutomationDiagnosticEventType.VISUAL_OCR_FAILED,
        AutomationDiagnosticSeverity.ERROR,
        "Step #${action.sequenceNumber}: OCR recognition failed (${ocrRes.error.message}).",
      )
      return SnapshotCaptureStep.Failure(
        failedOutcome(
          category = AutomationFailureCategory.VISUAL_OCR_FAILED,
          message = ocrRes.error.message,
          action = action,
        ),
      )
    }
    val recognition = (ocrRes as AppResult.Success).value

    val postLive = port.getLiveViewportMetadata()
    if (postLive != null) {
      when (
        val freshness = stalenessGuard.validateCaptureMetadata(
          captured = screenshot.metadata,
          liveViewport = postLive,
          nowMillis = nowMillis(),
        )
      ) {
        is VisualStalenessCheckResult.Stale -> {
          return SnapshotCaptureStep.Failure(
            failedOutcome(
              category = AutomationFailureCategory.VISUAL_TARGET_STALE,
              message = "Discarded stale OCR snapshot: ${freshness.reason}",
              action = action,
            ),
          )
        }
        VisualStalenessCheckResult.Fresh -> Unit
      }
    }

    return SnapshotCaptureStep.Success(
      OcrInspectionSnapshot(
        snapshotId = "auto_ocr_${UUID.randomUUID().toString().take(8)}",
        screenshot = screenshot,
        recognition = recognition,
        createdAtMillis = nowMillis(),
      ),
    )
  }

  private sealed interface RefreshVerificationStep {
    data class Verified(val candidate: VisualMatchCandidate) : RefreshVerificationStep
    data class Aborted(val outcome: ActionStepOutcome.Failed) : RefreshVerificationStep
  }

  private suspend fun refreshAndVerifyCandidateBeforeTap(
    action: RecordedActionRecord,
    selector: VisualSelectorDefinition,
    confirmedCandidate: VisualMatchCandidate,
    expectedNavGen: Long,
    expectedUrl: String,
    port: AutomationWebViewPort,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): RefreshVerificationStep {
    onDiagnostic(
      AutomationDiagnosticEventType.VISUAL_OCR_CAPTURE_STARTED,
      AutomationDiagnosticSeverity.INFO,
      "Step #${action.sequenceNumber}: refreshing screenshot & re-verifying visual target before consequential tap.",
    )
    if (port.navigationGeneration != expectedNavGen || port.currentUrl != expectedUrl) {
      return RefreshVerificationStep.Aborted(
        failedOutcome(
          category = AutomationFailureCategory.VISUAL_TARGET_STALE,
          message = "Page navigated before refreshed screenshot verification; aborted consequential tap.",
          action = action,
          isConsequential = true,
        ),
      )
    }
    val freshStep = captureAndRecognize(action, port, onDiagnostic)
    if (freshStep is SnapshotCaptureStep.Failure) {
      return RefreshVerificationStep.Aborted(freshStep.outcome.copy(isConsequentialAction = true))
    }
    val freshSnapshot = (freshStep as SnapshotCaptureStep.Success).snapshot
    val freshLive = port.getLiveViewportMetadata() ?: freshSnapshot.viewport
    // Re-resolve targeting the confirmed box region with strict freshness & no-scroll tolerance
    val verifySelector = selector.copy(
      expectedText = confirmedCandidate.matchedText,
      normalizedRegion = confirmedCandidate.normalizedBounds,
      viewportMetadata = freshSnapshot.viewport,
      targetDomain = "",
      minConfidence = minOf(selector.minConfidence, confirmedCandidate.ocrConfidence),
    )
    val recheck = targetResolver.resolve(
      selector = verifySelector,
      snapshot = freshSnapshot,
      liveViewport = freshLive,
      nowMillis = nowMillis(),
      rejectOnScrollOrResize = true,
    )
    val verifiedCandidate = when (recheck) {
      is VisualTargetResolutionOutcome.Resolved -> recheck.candidate
      is VisualTargetResolutionOutcome.LowConfidence -> recheck.bestCandidate
      else -> {
        return RefreshVerificationStep.Aborted(
          failedOutcome(
            category = AutomationFailureCategory.VISUAL_TARGET_STALE,
            message = "Visual target was no longer cleanly verified after screenshot refresh before consequential tap ($recheck).",
            action = action,
            isConsequential = true,
          ),
        )
      }
    }

    val drift = VisualCoordinateMapper.normalizedCenterDistance(
      confirmedCandidate.normalizedBounds,
      verifiedCandidate.normalizedBounds,
    )
    if (drift > MAX_PRE_TAP_REFRESH_DRIFT) {
      return RefreshVerificationStep.Aborted(
        failedOutcome(
          category = AutomationFailureCategory.VISUAL_TARGET_STALE,
          message = "Visual target shifted ${(drift * 100).toInt()}% during pre-tap screenshot refresh; aborted consequential tap.",
          action = action,
          isConsequential = true,
        ),
      )
    }
    return RefreshVerificationStep.Verified(verifiedCandidate)
  }

  private fun buildVisualFingerprint(
    selector: VisualSelectorDefinition,
    candidate: VisualMatchCandidate,
  ): String = listOf(
    "visual",
    selector.id,
    candidate.matchedText.trim().lowercase().take(48),
    "${(candidate.normalizedBounds.centerX * 100).toInt()}",
    "${(candidate.normalizedBounds.centerY * 100).toInt()}",
  ).joinToString("|")

  private fun failedOutcome(
    category: AutomationFailureCategory,
    message: String,
    action: RecordedActionRecord,
    isConsequential: Boolean = false,
  ): ActionStepOutcome.Failed = ActionStepOutcome.Failed(
    failure = AutomationFailure(
      category = category,
      message = AutomationResultSerializer.sanitizeSafeMessage(message),
      isRetryable = category.isRetryableByDefault() && !isConsequential,
      actionId = action.id,
      sequenceNumber = action.sequenceNumber,
    ),
    isConsequentialAction = isConsequential,
  )

  /**
   * Non-mutating OCR readiness probe used by Milestone 11 VISUAL_TARGET_READY wait condition.
   * Captures visible WebView viewport, enforces anti-CAPTCHA and staleness guards, and verifies
   * the expected visual target is present with sufficient confidence.
   */
  suspend fun probeVisualTargetReady(
    action: RecordedActionRecord,
    expectedText: String,
    minConfidence: Float,
    port: AutomationWebViewPort,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): VisualReadinessProbeResult {
    val parsedPayload = action.payload.visualSelectorJson
      ?.takeIf { it.isNotBlank() }
      ?.let { raw -> runCatching { json.decodeFromString<VisualActionPayload>(raw) }.getOrNull() }

    val effectiveText = expectedText.trim().ifBlank { parsedPayload?.selector?.expectedText.orEmpty().trim() }
    if (effectiveText.isBlank()) {
      return VisualReadinessProbeResult.FatalFailure(
        AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = "VISUAL_TARGET_READY requires expected text or a saved visual selector.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    VisualSafetyClassifier.detectCaptchaBlockReason(
      effectiveText,
      parsedPayload?.selector?.name,
      parsedPayload?.selector?.anchorText,
    )?.let { reason ->
      return VisualReadinessProbeResult.FatalFailure(
        AutomationFailure(
          category = AutomationFailureCategory.SECURITY_RESTRICTION,
          message = reason,
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    val capture = captureAndRecognize(action, port, onDiagnostic)
    if (capture is SnapshotCaptureStep.Failure) {
      val cat = capture.outcome.failure.category
      return if (cat == AutomationFailureCategory.WEBVIEW_DESTROYED ||
        cat == AutomationFailureCategory.SECURITY_RESTRICTION
      ) {
        VisualReadinessProbeResult.FatalFailure(capture.outcome.failure)
      } else {
        VisualReadinessProbeResult.NotReady(capture.outcome.failure.message)
      }
    }

    val snapshot = (capture as SnapshotCaptureStep.Success).snapshot
    val liveViewport = port.getLiveViewportMetadata() ?: snapshot.viewport
    val selector = parsedPayload?.selector?.copy(
      expectedText = effectiveText,
      minConfidence = minConfidence.coerceIn(0.30f, 0.99f),
    ) ?: VisualSelectorDefinition(
      id = "wait_visual_${action.id}",
      name = effectiveText.take(40),
      profileId = port.profileId,
      expectedText = effectiveText,
      minConfidence = minConfidence.coerceIn(0.30f, 0.99f),
      boundingBox = OcrBoundingBox(
        left = 0,
        top = 0,
        right = snapshot.viewport.widthPx.coerceAtLeast(1),
        bottom = snapshot.viewport.heightPx.coerceAtLeast(1),
      ),
      normalizedRegion = NormalizedRect(0f, 0f, 1f, 1f),
      viewportMetadata = snapshot.viewport,
    )

    return when (
      val res = targetResolver.resolve(
        selector = selector,
        snapshot = snapshot,
        liveViewport = liveViewport,
        nowMillis = nowMillis(),
      )
    ) {
      is VisualTargetResolutionOutcome.SensitiveOrBlockedTarget -> {
        VisualReadinessProbeResult.FatalFailure(
          AutomationFailure(
            category = AutomationFailureCategory.SECURITY_RESTRICTION,
            message = res.reason,
            isRetryable = false,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }
      is VisualTargetResolutionOutcome.Resolved -> {
        val candidate = res.candidate
        if (candidate.ocrConfidence >= minConfidence) {
          VisualReadinessProbeResult.Ready(
            matchedText = VisualSafetyClassifier.sanitizeForDiagnosticLog(candidate.matchedText),
            confidence = candidate.ocrConfidence,
            resolvedSelector = "visual:${selector.name.ifBlank { effectiveText }}",
          )
        } else {
          VisualReadinessProbeResult.NotReady(
            "OCR target matched with ${(candidate.ocrConfidence * 100).toInt()}% confidence (below ${(minConfidence * 100).toInt()}%)."
          )
        }
      }
      is VisualTargetResolutionOutcome.Ambiguous -> {
        val top = res.candidates.firstOrNull()
        if (top != null && top.ocrConfidence >= minConfidence) {
          VisualReadinessProbeResult.Ready(
            matchedText = VisualSafetyClassifier.sanitizeForDiagnosticLog(top.matchedText),
            confidence = top.ocrConfidence,
            resolvedSelector = "visual:${selector.name.ifBlank { effectiveText }}",
          )
        } else {
          VisualReadinessProbeResult.NotReady(res.reason)
        }
      }
      is VisualTargetResolutionOutcome.LowConfidence -> {
        VisualReadinessProbeResult.NotReady(res.reason)
      }
      is VisualTargetResolutionOutcome.StaleScreenshot -> {
        VisualReadinessProbeResult.NotReady("Stale OCR screenshot discarded: ${res.reason}")
      }
      is VisualTargetResolutionOutcome.PageChangedUnexpectedly -> {
        VisualReadinessProbeResult.NotReady(res.reason)
      }
      is VisualTargetResolutionOutcome.NotFound -> {
        VisualReadinessProbeResult.NotReady(res.reason)
      }
    }
  }

  companion object {
    const val MAX_PRE_TAP_REFRESH_DRIFT = 0.12f
  }
}

sealed interface VisualReadinessProbeResult {
  data class Ready(
    val matchedText: String,
    val confidence: Float,
    val resolvedSelector: String,
  ) : VisualReadinessProbeResult

  data class NotReady(val detail: String) : VisualReadinessProbeResult
  data class FatalFailure(val failure: AutomationFailure) : VisualReadinessProbeResult
}
