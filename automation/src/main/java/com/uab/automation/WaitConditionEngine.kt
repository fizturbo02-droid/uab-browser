package com.uab.automation

import com.uab.core.AppResult
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.inspector.SelectorType
import com.uab.recorder.ElementReidentificationOutcome
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecorderSensitiveDataGuard
import com.uab.visual.VisualSafetyClassifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

/**
 * Callback interface supplied by [AutomationActionExecutor] so [WaitConditionEngine] can reuse the
 * single DOM target resolution pipeline without duplicating re-identification logic.
 */
sealed interface WaitDomProbeResult {
  data class Found(val match: ResolvedTargetMatch) : WaitDomProbeResult
  data object NotFound : WaitDomProbeResult
  data class Ambiguous(
    val selectorUsed: String,
    val candidates: List<AmbiguousElementCandidate>,
  ) : WaitDomProbeResult

  data class FatalFailure(val failure: AutomationFailure) : WaitDomProbeResult
  data class TransientError(val message: String) : WaitDomProbeResult
}

/**
 * Milestone 11 Advanced Wait & Synchronization Engine.
 *
 * Supports all 10 configurable wait conditions:
 * - ELEMENT_VISIBLE
 * - ELEMENT_HIDDEN
 * - ELEMENT_EXISTS
 * - ELEMENT_REMOVED
 * - TEXT_PRESENT
 * - TEXT_CHANGED
 * - URL_CHANGED
 * - PAGE_LOADED (explicit document.readyState + body verification; never treats network-idle as proof)
 * - DOM_STABLE (structural DOM signature stability over stabilityWindowMillis)
 * - VISUAL_TARGET_READY (on-device ML Kit OCR + staleness & anti-CAPTCHA validation)
 *
 * Preserves backward compatibility with legacy WAIT_FOR_ELEMENT steps whose waitConditionConfigJson is null.
 */
class WaitConditionEngine(
  private val jsBridge: JavaScriptInspectionBridge,
  private val safetyGuard: AutomationSafetyGuard,
  private val visualAutomationAdapter: VisualAutomationAdapter? = null,
  private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {
  suspend fun awaitCondition(
    action: RecordedActionRecord,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    domProbe: suspend (RecordedActionRecord) -> WaitDomProbeResult,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome {
    val parsedConfig = WaitAndRecoveryCodec.decodeWaitConfig(action.payload.waitConditionConfigJson)
      ?: buildLegacyWaitConfig(action, config)
    val waitCfg = parsedConfig.normalized()

    // Validate wait config & block CAPTCHA/sensitive-token wait targets before polling
    val effectiveWaitForValidation = if (
      waitCfg.conditionType == AdvancedWaitConditionType.VISUAL_TARGET_READY &&
      waitCfg.expectedText.isBlank() &&
      !action.payload.visualSelectorJson.isNullOrBlank()
    ) {
      waitCfg.copy(expectedText = "visual_selector")
    } else waitCfg

    effectiveWaitForValidation.validate()?.let { err ->
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = err,
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    VisualSafetyClassifier.detectCaptchaBlockReason(
      waitCfg.expectedText,
      waitCfg.expectedUrlContains,
      action.target.preferredDisplayLabel(),
    )?.let { reason ->
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.SECURITY_RESTRICTION,
          message = reason,
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    val conditionSummary = buildConditionSummary(action, waitCfg)
    onDiagnostic(
      AutomationDiagnosticEventType.WAITING_STARTED,
      AutomationDiagnosticSeverity.INFO,
      "Waiting up to ${waitCfg.timeoutMillis}ms (poll ${waitCfg.pollIntervalMillis}ms): $conditionSummary",
    )
    onDiagnostic(
      AutomationDiagnosticEventType.WAIT_CONDITION_STARTED,
      AutomationDiagnosticSeverity.INFO,
      "Step #${action.sequenceNumber} wait condition ${waitCfg.conditionType.name} started (timeout=${waitCfg.timeoutMillis}ms, poll=${waitCfg.pollIntervalMillis}ms, onFailure=${waitCfg.failurePolicy.name}).",
    )

    val startMillis = nowMillis()
    val baselineUrl = port.currentUrl
    val baselineNavGen = port.navigationGeneration
    val initialText = if (waitCfg.conditionType == AdvancedWaitConditionType.TEXT_CHANGED) {
      probeText(action, context, port, config).let { res ->
        if (res is TextProbeResult.FatalFailure) return ActionStepOutcome.Failed(res.failure)
        (res as? TextProbeResult.Success)?.text
      }
    } else null

    var stableSignature: String? = null
    var stableSinceMillis: Long? = null
    var stableSampleCount = 0
    var lastObservedDetail = "condition not yet satisfied"
    var lastResolvedSelector: String? = null
    var lastOutcome: ElementReidentificationOutcome? = null

    val outcome = try {
      withTimeoutOrNull(waitCfg.timeoutMillis) {
        while (true) {
          coroutineContext.ensureActive()

          // Check WebView destruction & profile/tab isolation on every poll iteration
          if (port.isDestroyed) {
            return@withTimeoutOrNull ActionStepOutcome.Failed(
              AutomationFailure(
                category = AutomationFailureCategory.WEBVIEW_DESTROYED,
                message = "WebView destroyed while waiting for ${waitCfg.conditionType.displayName}.",
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
          if (port.profileId != context.profileId || port.tabId != context.tabId || port.webViewInstanceId != context.webViewInstanceId) {
            return@withTimeoutOrNull ActionStepOutcome.Failed(
              AutomationFailure(
                category = AutomationFailureCategory.OWNERSHIP_MISMATCH,
                message = "Profile, tab, or WebView instance changed while waiting for ${waitCfg.conditionType.displayName}.",
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }

          val eval = when (waitCfg.conditionType) {
            AdvancedWaitConditionType.ELEMENT_VISIBLE,
            AdvancedWaitConditionType.ELEMENT_HIDDEN,
            AdvancedWaitConditionType.ELEMENT_EXISTS,
            AdvancedWaitConditionType.ELEMENT_REMOVED,
            -> evaluateElementCondition(
              action = action,
              waitCfg = waitCfg,
              domProbe = domProbe,
              onLastObserved = { sel, reid, detail ->
                if (sel != null) lastResolvedSelector = sel
                if (reid != null) lastOutcome = reid
                lastObservedDetail = detail
              },
            )

            AdvancedWaitConditionType.TEXT_PRESENT -> evaluateTextPresent(
              action = action,
              waitCfg = waitCfg,
              context = context,
              port = port,
              config = config,
              onDetail = { lastObservedDetail = it },
            )

            AdvancedWaitConditionType.TEXT_CHANGED -> evaluateTextChanged(
              action = action,
              waitCfg = waitCfg,
              baselineText = initialText,
              context = context,
              port = port,
              config = config,
              onDetail = { lastObservedDetail = it },
            )

            AdvancedWaitConditionType.URL_CHANGED -> evaluateUrlChanged(
              waitCfg = waitCfg,
              baselineUrl = baselineUrl,
              baselineNavGen = baselineNavGen,
              port = port,
              onDetail = { lastObservedDetail = it },
            )

            AdvancedWaitConditionType.PAGE_LOADED -> evaluatePageLoaded(
              context = context,
              port = port,
              config = config,
              onDetail = { lastObservedDetail = it },
            )

            AdvancedWaitConditionType.DOM_STABLE -> evaluateDomStable(
              action = action,
              waitCfg = waitCfg,
              context = context,
              port = port,
              config = config,
              previousSignature = stableSignature,
              previousStableSince = stableSinceMillis,
              previousSampleCount = stableSampleCount,
              onStabilityState = { sig, since, samples, detail ->
                stableSignature = sig
                stableSinceMillis = since
                stableSampleCount = samples
                lastObservedDetail = detail
              },
            )

            AdvancedWaitConditionType.VISUAL_TARGET_READY -> evaluateVisualTargetReady(
              action = action,
              waitCfg = waitCfg,
              port = port,
              onDiagnostic = onDiagnostic,
              onDetail = { sel, detail ->
                if (sel != null) lastResolvedSelector = sel
                lastObservedDetail = detail
              },
            )
          }

          when (eval) {
            is PollStepResult.Satisfied -> {
              val elapsed = (nowMillis() - startMillis).coerceAtLeast(0L)
              val safeDetail = AutomationResultSerializer.sanitizeSafeMessage(eval.message)
              onDiagnostic(
                AutomationDiagnosticEventType.WAITING_COMPLETED,
                AutomationDiagnosticSeverity.INFO,
                "Wait condition (${waitCfg.conditionType.name}) satisfied in ${elapsed}ms: $safeDetail",
              )
              onDiagnostic(
                AutomationDiagnosticEventType.WAIT_CONDITION_SATISFIED,
                AutomationDiagnosticSeverity.INFO,
                "Step #${action.sequenceNumber} ${waitCfg.conditionType.name} satisfied in ${elapsed}ms.",
              )
              return@withTimeoutOrNull ActionStepOutcome.Succeeded(
                resolvedSelector = eval.resolvedSelector ?: lastResolvedSelector,
                reidentificationOutcome = eval.reidentificationOutcome ?: lastOutcome,
                usedFallbackSelector = eval.usedFallbackSelector,
                message = "$safeDetail (${elapsed}ms)",
              )
            }
            is PollStepResult.Ambiguous -> {
              return@withTimeoutOrNull ActionStepOutcome.NeedsAmbiguousSelection(
                selectorUsed = eval.selectorUsed,
                candidates = eval.candidates,
              )
            }
            is PollStepResult.Fatal -> {
              return@withTimeoutOrNull ActionStepOutcome.Failed(eval.failure)
            }
            is PollStepResult.Continue -> {
              delay(waitCfg.pollIntervalMillis)
            }
          }
        }
        @Suppress("UNREACHABLE_CODE")
        null
      }
    } catch (cancel: CancellationException) {
      throw cancel
    }

    if (outcome != null) return outcome

    val elapsed = (nowMillis() - startMillis).coerceAtLeast(0L)
    val safeDetail = AutomationResultSerializer.sanitizeSafeMessage(lastObservedDetail)
    val timeoutMsg = "Timed out after ${waitCfg.timeoutMillis}ms waiting for ${waitCfg.conditionType.displayName} ($conditionSummary). Last state: $safeDetail."
    onDiagnostic(
      AutomationDiagnosticEventType.WAIT_CONDITION_TIMED_OUT,
      AutomationDiagnosticSeverity.ERROR,
      "Step #${action.sequenceNumber} ${waitCfg.conditionType.name} timed out after ${elapsed}ms: $safeDetail",
    )
    return ActionStepOutcome.Failed(
      AutomationFailure(
        category = AutomationFailureCategory.TIMEOUT,
        message = timeoutMsg,
        isRetryable = false, // Wait step already exhausted its full configured timeout
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        resolvedSelector = lastResolvedSelector,
        reidentificationOutcome = lastOutcome?.name
          ?: if (waitCfg.conditionType.requiresDomSelector) ElementReidentificationOutcome.ELEMENT_NOT_FOUND.name else null,
      )
    )
  }

  private sealed interface PollStepResult {
    data class Satisfied(
      val message: String,
      val resolvedSelector: String? = null,
      val reidentificationOutcome: ElementReidentificationOutcome? = null,
      val usedFallbackSelector: Boolean = false,
    ) : PollStepResult

    data class Ambiguous(
      val selectorUsed: String,
      val candidates: List<AmbiguousElementCandidate>,
    ) : PollStepResult

    data class Fatal(val failure: AutomationFailure) : PollStepResult
    data object Continue : PollStepResult
  }

  private suspend fun evaluateElementCondition(
    action: RecordedActionRecord,
    waitCfg: AdvancedWaitConfig,
    domProbe: suspend (RecordedActionRecord) -> WaitDomProbeResult,
    onLastObserved: (String?, ElementReidentificationOutcome?, String) -> Unit,
  ): PollStepResult {
    val legacyEnabledRequired = action.payload.waitConditionConfigJson.isNullOrBlank() &&
      action.payload.notes?.uppercase()?.let { it.contains("WAIT_CONDITION=ENABLED") || it.contains("WAIT_ENABLED") } == true

    return when (val probe = domProbe(action)) {
      is WaitDomProbeResult.Found -> {
        val m = probe.match
        onLastObserved(
          m.matchedSelectorValue,
          m.outcome,
          "element found (visible=${m.isVisible}, enabled=${m.isEnabled})",
        )
        when (waitCfg.conditionType) {
          AdvancedWaitConditionType.ELEMENT_EXISTS -> PollStepResult.Satisfied(
            message = "Element ${m.matchedSelectorValue} exists in DOM.",
            resolvedSelector = m.matchedSelectorValue,
            reidentificationOutcome = m.outcome,
            usedFallbackSelector = m.usedFallbackSelector,
          )
          AdvancedWaitConditionType.ELEMENT_VISIBLE -> {
            val satisfied = if (legacyEnabledRequired) m.isVisible && m.isEnabled else m.isVisible
            if (satisfied) {
              PollStepResult.Satisfied(
                message = "Element ${m.matchedSelectorValue} is ${if (legacyEnabledRequired) "visible and enabled" else "visible"}.",
                resolvedSelector = m.matchedSelectorValue,
                reidentificationOutcome = m.outcome,
                usedFallbackSelector = m.usedFallbackSelector,
              )
            } else {
              PollStepResult.Continue
            }
          }
          AdvancedWaitConditionType.ELEMENT_HIDDEN -> {
            if (!m.isVisible) {
              PollStepResult.Satisfied(
                message = "Element ${m.matchedSelectorValue} became hidden.",
                resolvedSelector = m.matchedSelectorValue,
                reidentificationOutcome = m.outcome,
                usedFallbackSelector = m.usedFallbackSelector,
              )
            } else {
              PollStepResult.Continue
            }
          }
          AdvancedWaitConditionType.ELEMENT_REMOVED -> PollStepResult.Continue
          else -> PollStepResult.Continue
        }
      }

      WaitDomProbeResult.NotFound -> {
        onLastObserved(null, ElementReidentificationOutcome.ELEMENT_NOT_FOUND, "element not present in DOM")
        when (waitCfg.conditionType) {
          AdvancedWaitConditionType.ELEMENT_REMOVED -> PollStepResult.Satisfied(
            message = "Element ${action.target.preferredDisplayLabel()} removed from DOM.",
            resolvedSelector = action.target.primarySelector?.value,
            reidentificationOutcome = ElementReidentificationOutcome.ELEMENT_NOT_FOUND,
          )
          AdvancedWaitConditionType.ELEMENT_HIDDEN -> PollStepResult.Satisfied(
            message = "Element ${action.target.preferredDisplayLabel()} is no longer visible (absent from DOM).",
            resolvedSelector = action.target.primarySelector?.value,
            reidentificationOutcome = ElementReidentificationOutcome.ELEMENT_NOT_FOUND,
          )
          else -> PollStepResult.Continue
        }
      }

      is WaitDomProbeResult.Ambiguous -> {
        // For removal/hidden checks, multiple matches means the target still exists; keep waiting.
        if (waitCfg.conditionType == AdvancedWaitConditionType.ELEMENT_REMOVED ||
          waitCfg.conditionType == AdvancedWaitConditionType.ELEMENT_HIDDEN
        ) {
          onLastObserved(probe.selectorUsed, ElementReidentificationOutcome.MULTIPLE_MATCHES, "${probe.candidates.size} matching elements still present")
          PollStepResult.Continue
        } else {
          PollStepResult.Ambiguous(probe.selectorUsed, probe.candidates)
        }
      }

      is WaitDomProbeResult.FatalFailure -> PollStepResult.Fatal(probe.failure)

      is WaitDomProbeResult.TransientError -> {
        onLastObserved(null, null, probe.message)
        PollStepResult.Continue
      }
    }
  }

  private sealed interface TextProbeResult {
    data class Success(val found: Boolean, val text: String) : TextProbeResult
    data class Transient(val detail: String) : TextProbeResult
    data class FatalFailure(val failure: AutomationFailure) : TextProbeResult
  }

  private suspend fun probeText(
    action: RecordedActionRecord,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
  ): TextProbeResult {
    val primary = action.target.allCandidateSelectors().firstOrNull {
      it.type != SelectorType.SEMANTIC && it.type != SelectorType.ACCESSIBLE_NAME
    }
    val script = AutomationScriptProvider.buildWaitTextProbeScript(
      selectorType = primary?.type?.name,
      selectorValue = primary?.value,
      framePath = action.target.framePath,
      shadowPath = primary?.shadowPath ?: action.target.shadowHostSelectors,
    )
    val eval = jsBridge.evaluateScript(
      port = port,
      script = script,
      expectedProfileId = context.profileId,
      expectedTabId = context.tabId,
      timeoutMillis = minOf(config.timeoutPolicy.elementResolutionMillis, 3_000L).coerceAtLeast(500L),
    )
    if (eval is AppResult.Failure) {
      return TextProbeResult.Transient(AutomationResultSerializer.sanitizeSafeMessage(eval.error.message))
    }
    val json = parseBridgeJson((eval as AppResult.Success).value)
      ?: return TextProbeResult.Transient("text probe returned unreadable response")
    if (!json.optBoolean("ok", false)) {
      val catName = if (json.isNull("errorCategory")) AutomationFailureCategory.EVALUATION_FAILED.name
      else json.optString("errorCategory", AutomationFailureCategory.EVALUATION_FAILED.name)
      val cat = AutomationFailureCategory.entries.firstOrNull { it.name == catName }
        ?: AutomationFailureCategory.EVALUATION_FAILED
      val rawMsg = if (json.isNull("message")) "Text inspection failed." else json.optString("message", "Text inspection failed.")
      val msg = AutomationResultSerializer.sanitizeSafeMessage(rawMsg)
      if (cat == AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED ||
        cat == AutomationFailureCategory.SELECTOR_INVALID ||
        cat == AutomationFailureCategory.SECURITY_RESTRICTION
      ) {
        return TextProbeResult.FatalFailure(
          AutomationFailure(
            category = cat,
            message = msg,
            isRetryable = false,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }
      return TextProbeResult.Transient(msg)
    }
    return TextProbeResult.Success(
      found = json.optBoolean("found", false),
      text = if (json.isNull("text")) "" else json.optString("text", ""),
    )
  }

  private suspend fun evaluateTextPresent(
    action: RecordedActionRecord,
    waitCfg: AdvancedWaitConfig,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    onDetail: (String) -> Unit,
  ): PollStepResult {
    return when (val res = probeText(action, context, port, config)) {
      is TextProbeResult.FatalFailure -> PollStepResult.Fatal(res.failure)
      is TextProbeResult.Transient -> {
        onDetail(res.detail)
        PollStepResult.Continue
      }
      is TextProbeResult.Success -> {
        val needle = waitCfg.expectedText
        val matched = res.found && res.text.contains(needle, ignoreCase = !waitCfg.caseSensitive)
        if (matched) {
          PollStepResult.Satisfied(
            message = "Expected text '${VisualSafetyClassifier.sanitizeForDiagnosticLog(needle)}' is present.",
            resolvedSelector = action.target.primarySelector?.value ?: "document.body",
          )
        } else {
          onDetail(if (res.found) "expected text not found yet (length=${res.text.length})" else "target container not found yet")
          PollStepResult.Continue
        }
      }
    }
  }

  private suspend fun evaluateTextChanged(
    action: RecordedActionRecord,
    waitCfg: AdvancedWaitConfig,
    baselineText: String?,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    onDetail: (String) -> Unit,
  ): PollStepResult {
    return when (val res = probeText(action, context, port, config)) {
      is TextProbeResult.FatalFailure -> PollStepResult.Fatal(res.failure)
      is TextProbeResult.Transient -> {
        onDetail(res.detail)
        PollStepResult.Continue
      }
      is TextProbeResult.Success -> {
        val currentNormalized = res.text.trim()
        val baselineNormalized = baselineText?.trim() ?: ""
        val changed = res.found && currentNormalized != baselineNormalized
        val expectedFilterMatches = waitCfg.expectedText.isBlank() ||
          currentNormalized.contains(waitCfg.expectedText, ignoreCase = !waitCfg.caseSensitive)
        if (changed && expectedFilterMatches) {
          PollStepResult.Satisfied(
            message = "Target text changed${if (waitCfg.expectedText.isNotBlank()) " and matched '${VisualSafetyClassifier.sanitizeForDiagnosticLog(waitCfg.expectedText)}'" else ""}.",
            resolvedSelector = action.target.primarySelector?.value ?: "document.body",
          )
        } else {
          onDetail(if (!changed) "text unchanged from baseline" else "text changed but does not match expected filter yet")
          PollStepResult.Continue
        }
      }
    }
  }

  private fun evaluateUrlChanged(
    waitCfg: AdvancedWaitConfig,
    baselineUrl: String,
    baselineNavGen: Long,
    port: AutomationWebViewPort,
    onDetail: (String) -> Unit,
  ): PollStepResult {
    val currentUrl = port.currentUrl
    val urlChanged = currentUrl.isNotBlank() &&
      (currentUrl != baselineUrl || port.navigationGeneration != baselineNavGen)
    val filterMatches = waitCfg.expectedUrlContains.isBlank() ||
      currentUrl.contains(waitCfg.expectedUrlContains, ignoreCase = !waitCfg.caseSensitive)

    return if (urlChanged && filterMatches) {
      val safeUrl = RecorderSensitiveDataGuard.sanitizeUrl(currentUrl)
      PollStepResult.Satisfied(
        message = "URL changed to $safeUrl.",
        resolvedSelector = "window.location.href",
      )
    } else {
      val safeCurrent = RecorderSensitiveDataGuard.sanitizeUrl(currentUrl)
      onDetail(
        if (!urlChanged) "URL still $safeCurrent (navGen=${port.navigationGeneration})"
        else "URL changed to $safeCurrent but does not contain '${waitCfg.expectedUrlContains}'",
      )
      PollStepResult.Continue
    }
  }

  private suspend fun evaluatePageLoaded(
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    onDetail: (String) -> Unit,
  ): PollStepResult {
    if (port.isLoading) {
      onDetail("WebView reports active page load (isLoading=true)")
      return PollStepResult.Continue
    }
    val eval = jsBridge.evaluateScript(
      port = port,
      script = AutomationScriptProvider.buildPageLoadedProbeScript(),
      expectedProfileId = context.profileId,
      expectedTabId = context.tabId,
      timeoutMillis = minOf(config.timeoutPolicy.elementResolutionMillis, 3_000L).coerceAtLeast(500L),
    )
    if (eval is AppResult.Failure) {
      onDetail("page load probe transient failure: ${AutomationResultSerializer.sanitizeSafeMessage(eval.error.message)}")
      return PollStepResult.Continue
    }
    val json = parseBridgeJson((eval as AppResult.Success).value)
    if (json == null || !json.optBoolean("ok", false)) {
      onDetail("page load probe returned unreadable payload")
      return PollStepResult.Continue
    }
    val readyState = if (json.isNull("readyState")) "" else json.optString("readyState", "")
    val hasBody = json.optBoolean("hasBody", false)
    if (readyState == "complete" && hasBody) {
      val jsonUrl = if (json.isNull("url")) "" else json.optString("url", "")
      val safeUrl = RecorderSensitiveDataGuard.sanitizeUrl(port.currentUrl.ifBlank { jsonUrl })
      return PollStepResult.Satisfied(
        message = "Page loaded (readyState=complete, body ready) at $safeUrl.",
        resolvedSelector = "document.readyState",
      )
    }
    onDetail("readyState='$readyState', hasBody=$hasBody")
    return PollStepResult.Continue
  }

  private suspend fun evaluateDomStable(
    action: RecordedActionRecord,
    waitCfg: AdvancedWaitConfig,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    previousSignature: String?,
    previousStableSince: Long?,
    previousSampleCount: Int,
    onStabilityState: (String?, Long?, Int, String) -> Unit,
  ): PollStepResult {
    if (port.isLoading) {
      onStabilityState(null, null, 0, "WebView still loading; resetting DOM stability window")
      return PollStepResult.Continue
    }
    val primary = action.target.allCandidateSelectors().firstOrNull {
      it.type != SelectorType.SEMANTIC && it.type != SelectorType.ACCESSIBLE_NAME
    }
    val script = AutomationScriptProvider.buildDomStabilityProbeScript(
      selectorType = primary?.type?.name,
      selectorValue = primary?.value,
      framePath = action.target.framePath,
      shadowPath = primary?.shadowPath ?: action.target.shadowHostSelectors,
    )
    val eval = jsBridge.evaluateScript(
      port = port,
      script = script,
      expectedProfileId = context.profileId,
      expectedTabId = context.tabId,
      timeoutMillis = minOf(config.timeoutPolicy.elementResolutionMillis, 3_000L).coerceAtLeast(500L),
    )
    if (eval is AppResult.Failure) {
      onStabilityState(null, null, 0, "DOM stability probe error: ${AutomationResultSerializer.sanitizeSafeMessage(eval.error.message)}")
      return PollStepResult.Continue
    }
    val json = parseBridgeJson((eval as AppResult.Success).value)
    if (json == null || !json.optBoolean("ok", false)) {
      val catName = json?.optString("errorCategory")
      if (catName == AutomationFailureCategory.SELECTOR_INVALID.name) {
        return PollStepResult.Fatal(
          AutomationFailure(
            category = AutomationFailureCategory.SELECTOR_INVALID,
            message = json.optString("message", "Invalid DOM stability selector."),
            isRetryable = false,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }
      onStabilityState(null, null, 0, "DOM stability probe unreadable")
      return PollStepResult.Continue
    }

    val ready = json.optBoolean("ready", false)
    val signature = json.optString("signature", "")
    if (!ready || signature.isBlank() || signature == "MISSING" || signature == "NO_ROOT") {
      onStabilityState(null, null, 0, "DOM not ready yet (signature=$signature)")
      return PollStepResult.Continue
    }

    val now = nowMillis()
    if (signature == previousSignature && previousStableSince != null) {
      val newCount = previousSampleCount + 1
      val stableDuration = (now - previousStableSince).coerceAtLeast(0L)
      onStabilityState(
        signature,
        previousStableSince,
        newCount,
        "DOM stable for ${stableDuration}ms/${waitCfg.stabilityWindowMillis}ms ($newCount samples)",
      )
      if (newCount >= 2 && stableDuration >= waitCfg.stabilityWindowMillis) {
        return PollStepResult.Satisfied(
          message = "DOM remained stable for ${stableDuration}ms across $newCount consecutive probes.",
          resolvedSelector = primary?.value ?: "document.body",
        )
      }
    } else {
      onStabilityState(
        signature,
        now,
        1,
        "DOM mutated; restarted ${waitCfg.stabilityWindowMillis}ms stability window",
      )
    }
    return PollStepResult.Continue
  }

  private suspend fun evaluateVisualTargetReady(
    action: RecordedActionRecord,
    waitCfg: AdvancedWaitConfig,
    port: AutomationWebViewPort,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
    onDetail: (String?, String) -> Unit,
  ): PollStepResult {
    val adapter = visualAutomationAdapter
      ?: return PollStepResult.Fatal(
        AutomationFailure(
          category = AutomationFailureCategory.UNSUPPORTED_ACTION,
          message = "VISUAL_TARGET_READY requires VisualAutomationAdapter / on-device OCR.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )

    return when (
      val res = adapter.probeVisualTargetReady(
        action = action,
        expectedText = waitCfg.expectedText,
        minConfidence = waitCfg.visualMinConfidence,
        port = port,
        onDiagnostic = onDiagnostic,
      )
    ) {
      is VisualReadinessProbeResult.Ready -> {
        onDetail(res.resolvedSelector, "OCR matched '${res.matchedText}' (${(res.confidence * 100).toInt()}%)")
        PollStepResult.Satisfied(
          message = "Visual OCR target '${res.matchedText}' ready (${(res.confidence * 100).toInt()}% confidence).",
          resolvedSelector = res.resolvedSelector,
          reidentificationOutcome = ElementReidentificationOutcome.EXACT_MATCH,
        )
      }
      is VisualReadinessProbeResult.NotReady -> {
        onDetail(null, res.detail)
        PollStepResult.Continue
      }
      is VisualReadinessProbeResult.FatalFailure -> PollStepResult.Fatal(res.failure)
    }
  }

  private fun buildLegacyWaitConfig(
    action: RecordedActionRecord,
    config: AutomationExecutionConfig,
  ): AdvancedWaitConfig {
    val notes = action.payload.notes?.uppercase().orEmpty()
    val type = when {
      notes.contains("WAIT_CONDITION=EXISTS") || notes.contains("WAIT_EXISTS") -> AdvancedWaitConditionType.ELEMENT_EXISTS
      else -> AdvancedWaitConditionType.ELEMENT_VISIBLE
    }
    return AdvancedWaitConfig(
      conditionType = type,
      timeoutMillis = (action.payload.waitTimeoutMillis ?: config.timeoutPolicy.elementWaitMillis)
        .coerceIn(AdvancedWaitConfig.MIN_TIMEOUT_MILLIS, AdvancedWaitConfig.MAX_TIMEOUT_MILLIS),
      pollIntervalMillis = config.timeoutPolicy.pollIntervalMillis
        .coerceIn(AdvancedWaitConfig.MIN_POLL_INTERVAL_MILLIS, AdvancedWaitConfig.MAX_POLL_INTERVAL_MILLIS),
      failurePolicy = RecoveryFailurePolicy.STOP,
    )
  }

  private fun buildConditionSummary(action: RecordedActionRecord, cfg: AdvancedWaitConfig): String =
    when (cfg.conditionType) {
      AdvancedWaitConditionType.ELEMENT_VISIBLE,
      AdvancedWaitConditionType.ELEMENT_HIDDEN,
      AdvancedWaitConditionType.ELEMENT_EXISTS,
      AdvancedWaitConditionType.ELEMENT_REMOVED,
      -> "${cfg.conditionType.displayName} (${action.target.preferredDisplayLabel()})"
      AdvancedWaitConditionType.TEXT_PRESENT ->
        "Text Present '${VisualSafetyClassifier.sanitizeForDiagnosticLog(cfg.expectedText)}'"
      AdvancedWaitConditionType.TEXT_CHANGED ->
        if (cfg.expectedText.isNotBlank()) "Text Changed to '${VisualSafetyClassifier.sanitizeForDiagnosticLog(cfg.expectedText)}'"
        else "Text Changed (${action.target.preferredDisplayLabel()})"
      AdvancedWaitConditionType.URL_CHANGED ->
        if (cfg.expectedUrlContains.isNotBlank()) "URL Changed containing '${cfg.expectedUrlContains}'"
        else "URL Changed"
      AdvancedWaitConditionType.PAGE_LOADED -> "Page Loaded (document.readyState == complete)"
      AdvancedWaitConditionType.DOM_STABLE -> "DOM Stable for ${cfg.stabilityWindowMillis}ms"
      AdvancedWaitConditionType.VISUAL_TARGET_READY ->
        "Visual OCR Target '${VisualSafetyClassifier.sanitizeForDiagnosticLog(cfg.expectedText)}' (>= ${(cfg.visualMinConfidence * 100).toInt()}%)"
    }

  private fun parseBridgeJson(rawResult: String?): JSONObject? {
    if (rawResult.isNullOrBlank() || rawResult == "null") return null
    val trimmed = rawResult.trim()
    return runCatching {
      val unwrapped = if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
        JSONObject("{\"v\":$trimmed}").getString("v")
      } else {
        trimmed
      }
      JSONObject(unwrapped)
    }.getOrNull()
  }
}
