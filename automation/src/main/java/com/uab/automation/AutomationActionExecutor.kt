package com.uab.automation

import com.uab.conditions.ActionResultSnapshot
import com.uab.conditions.ConditionEngine
import com.uab.conditions.ConditionErrorCode
import com.uab.conditions.ConditionErrorPolicy
import com.uab.conditions.ConditionEvaluationOutcome
import com.uab.conditions.LiveConditionProbe
import com.uab.visual.OcrTextRecognizer
import com.uab.core.AppResult
import com.uab.core.UrlNormalizer
import com.uab.extraction.DataExtractionEngine
import com.uab.extraction.ExtractionErrorCode
import com.uab.extraction.ExtractionExecutionConfig
import com.uab.extraction.ExtractionFailurePolicy
import com.uab.extraction.ExtractionRepository
import com.uab.extraction.ExtractionRunStatus
import com.uab.extraction.ExtractionSanitizer
import com.uab.extraction.VariableDataType
import com.uab.extraction.VariableErrorCode
import com.uab.extraction.VariableManager
import com.uab.extraction.VariableResolver
import com.uab.extraction.VariableResult
import com.uab.extraction.VariableScope
import com.uab.inspector.DomInspector
import com.uab.inspector.ElementBounds
import com.uab.inspector.ElementCategory
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.inspector.SelectorType
import com.uab.recorder.ElementReidentificationOutcome
import com.uab.recorder.ElementReidentifier
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecorderSensitiveDataGuard
import com.uab.conditions.ConditionOperandResolver
import com.uab.recorder.SensitiveFieldCategory
import com.uab.workflow.WorkflowGraphValidator
import com.uab.workflow.WorkflowSerializer
import com.uab.workflow.WorkflowVariableOperationType
import java.math.BigDecimal
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject

sealed interface ActionStepOutcome {
  data class Succeeded(
    val resolvedSelector: String?,
    val reidentificationOutcome: ElementReidentificationOutcome?,
    val usedFallbackSelector: Boolean = false,
    val message: String,
    val extractedRecordCount: Int = 0,
    val extractionOutputVariable: String? = null,
    val extractionWarnings: List<String> = emptyList(),
    val conditionResult: Boolean? = null,
    val conditionSummary: String? = null,
    val conditionSkippedBlockByPolicy: Boolean = false,
  ) : ActionStepOutcome

  data class Failed(
    val failure: AutomationFailure,
    val outcomeUncertain: Boolean = false,
    val isConsequentialAction: Boolean = false,
  ) : ActionStepOutcome

  data class NeedsAmbiguousSelection(
    val selectorUsed: String,
    val candidates: List<AmbiguousElementCandidate>,
    val isElementNotFoundRecovery: Boolean = false,
    val originalTargetLabel: String = "",
  ) : ActionStepOutcome

  data class NeedsConsequentialConfirmation(
    val assessment: ConsequentialAssessment,
    val targetLabel: String,
    val targetFingerprint: String,
    val pageUrl: String,
    val navigationGeneration: Long,
    val webViewInstanceId: String,
  ) : ActionStepOutcome

  data class NeedsSecurityReview(
    val assessment: SecurityChallengeAssessment,
    val targetLabel: String,
    val targetFingerprint: String,
    val pageUrl: String,
    val navigationGeneration: Long,
    val webViewInstanceId: String,
  ) : ActionStepOutcome
}

enum class WaitConditionMode {
  EXISTS,
  VISIBLE,
  ENABLED,
}

/**
 * Resolves recorded targets via ElementReidentifier + DomInspector + controlled viewport/state probes,
 * then executes individual Milestone 5 actions safely with verification.
 */
class AutomationActionExecutor(
  private val domInspector: DomInspector,
  private val elementReidentifier: ElementReidentifier,
  private val jsBridge: JavaScriptInspectionBridge,
  private val safetyGuard: AutomationSafetyGuard,
  private val dataExtractionEngine: DataExtractionEngine? = null,
  private val extractionRepository: ExtractionRepository? = null,
  private val variableManager: VariableManager? = null,
  private val conditionEngine: ConditionEngine? = null,
  private val scriptExecutionAdapter: ScriptExecutionAdapter? = null,
  private val visualAutomationAdapter: VisualAutomationAdapter? = null,
  private val connectivityStatusProvider: ConnectivityStatusProvider? = null,
  private val ocrTextRecognizer: OcrTextRecognizer? = null,
  private val referenceBitmapLoader: ReferenceBitmapLoader? = null,
  private val activeProfileInfoProvider: (suspend (String) -> Pair<Int, String>)? = null,
  private val liveConditionProbeFactory: ((AutomationWebViewPort, AutomationContext) -> LiveConditionProbe)? = null,
  private val waitConditionEngine: WaitConditionEngine = WaitConditionEngine(
    jsBridge = jsBridge,
    safetyGuard = safetyGuard,
    visualAutomationAdapter = visualAutomationAdapter,
  ),
) {
  private val interactiveDomActions = setOf(
    RecordedActionType.CLICK,
    RecordedActionType.INPUT,
    RecordedActionType.TEXT_CHANGE,
    RecordedActionType.SELECT_OPTION,
    RecordedActionType.CHECKBOX_CHANGE,
    RecordedActionType.RADIO_CHANGE,
    RecordedActionType.FORM_SUBMIT,
    RecordedActionType.KEY_PRESS,
  )

  suspend fun executeAction(
    action: RecordedActionRecord,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    selectedCandidateIndex: Int? = null,
    confirmationGrant: ConfirmationGrant? = null,
    actionResultsSnapshot: List<AutomationActionResult> = emptyList(),
    securityReviewGrant: ConfirmationGrant? = null,
    allowUserSuggestions: Boolean = true,
    onAutoWaitStateChanged: suspend (Boolean, String?) -> Unit = { _, _ -> },
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome {
    if (action.actionType == RecordedActionType.WAIT_FOR_ELEMENT) {
      return executeWaitForElement(action, context, port, config, onDiagnostic)
    }

    if (action.actionType == RecordedActionType.SCROLL) {
      return executeScroll(action, context, port, config, onDiagnostic)
    }

    if (action.actionType == RecordedActionType.KEY_PRESS) {
      val hasExecutableSelector = action.target.allCandidateSelectors().any {
        it.type != SelectorType.SEMANTIC && it.type != SelectorType.ACCESSIBLE_NAME
      } && action.target.tagName.lowercase() !in setOf("body", "html", "document")
      if (!hasExecutableSelector) {
        return executePageLevelKeyPress(action, context, port, config, onDiagnostic)
      }
    }

    if (action.actionType == RecordedActionType.EXTRACT_DATA) {
      return executeExtractData(action, context, port, config, onDiagnostic)
    }

    if (action.actionType == RecordedActionType.SET_VARIABLE) {
      return executeVariableOperation(action, context, onDiagnostic)
    }

    if (action.actionType == RecordedActionType.EXECUTE_SCRIPT) {
      val adapter = scriptExecutionAdapter ?: return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.UNSUPPORTED_ACTION,
          message = "ScriptExecutionAdapter is unavailable for EXECUTE_SCRIPT step #${action.sequenceNumber}.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
      return adapter.executeScriptStep(action, context, onDiagnostic)
    }

    if (action.actionType == RecordedActionType.VISUAL_CLICK) {
      val adapter = visualAutomationAdapter ?: return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.UNSUPPORTED_ACTION,
          message = "VisualAutomationAdapter is unavailable for VISUAL_CLICK step #${action.sequenceNumber}.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
      return adapter.executeVisualClick(
        action = action,
        context = context,
        port = port,
        config = config,
        selectedCandidateIndex = selectedCandidateIndex,
        confirmationGrant = confirmationGrant,
        domFirstAttempt = { domClickAction ->
          executeAction(
            action = domClickAction,
            context = context,
            port = port,
            config = config,
            selectedCandidateIndex = selectedCandidateIndex,
            confirmationGrant = confirmationGrant,
            securityReviewGrant = securityReviewGrant,
            actionResultsSnapshot = actionResultsSnapshot,
            onDiagnostic = onDiagnostic,
          )
        },
        onDiagnostic = onDiagnostic,
      )
    }

    if (action.actionType == RecordedActionType.IF || action.actionType == RecordedActionType.ELSE_IF) {
      return executeConditionEvaluation(action, context, port, actionResultsSnapshot, onDiagnostic)
    }

    if (action.actionType == RecordedActionType.ELSE || action.actionType == RecordedActionType.END_IF) {
      return ActionStepOutcome.Succeeded(
        resolvedSelector = null,
        reidentificationOutcome = null,
        message = if (action.actionType == RecordedActionType.ELSE) {
          "Entered ELSE branch."
        } else {
          "Reached END IF boundary."
        },
      )
    }

    if (action.actionType == RecordedActionType.LABEL) {
      val name = action.payload.labelName?.trim().orEmpty().ifBlank { "label" }
      return ActionStepOutcome.Succeeded(
        resolvedSelector = null,
        reidentificationOutcome = null,
        message = "Reached label '$name'.",
      )
    }

    if (action.actionType == RecordedActionType.GOTO_LABEL) {
      val target = action.payload.targetLabelName?.trim().orEmpty()
      return ActionStepOutcome.Succeeded(
        resolvedSelector = null,
        reidentificationOutcome = null,
        message = "Jumping to label '$target'.",
      )
    }

    if (action.actionType == RecordedActionType.LOOP_START) {
      val count = (action.payload.loopCount ?: 1).coerceIn(1, 100)
      return ActionStepOutcome.Succeeded(
        resolvedSelector = null,
        reidentificationOutcome = null,
        message = "Entered repeat loop (${count}×).",
      )
    }

    if (action.actionType == RecordedActionType.LOOP_END) {
      return ActionStepOutcome.Succeeded(
        resolvedSelector = null,
        reidentificationOutcome = null,
        message = "Reached loop end boundary.",
      )
    }

    if (action.actionType == RecordedActionType.COMMENT) {
      val note = action.payload.commentText?.trim().orEmpty().ifBlank { action.description }
      return ActionStepOutcome.Succeeded(
        resolvedSelector = null,
        reidentificationOutcome = null,
        message = "Note: ${note.take(120)}",
      )
    }

    if (action.actionType == RecordedActionType.WAIT_DELAY) {
      val delayMs = (action.payload.delayMillis ?: 1_000L).coerceIn(100L, 60_000L)
      val formatted = action.payload.formattedDelay()
      onAutoWaitStateChanged(true, "Waiting $formatted...")
      onDiagnostic(
        AutomationDiagnosticEventType.WAITING_STARTED,
        AutomationDiagnosticSeverity.INFO,
        "Waiting fixed delay of ${delayMs}ms at step #${action.sequenceNumber}.",
      )
      try {
        var remaining = delayMs
        while (remaining > 0L) {
          val slice = minOf(remaining, 100L)
          delay(slice)
          remaining -= slice
        }
      } finally {
        onAutoWaitStateChanged(false, null)
        onDiagnostic(
          AutomationDiagnosticEventType.WAITING_COMPLETED,
          AutomationDiagnosticSeverity.INFO,
          "Completed fixed delay of ${delayMs}ms at step #${action.sequenceNumber}.",
        )
      }
      return ActionStepOutcome.Succeeded(
        resolvedSelector = null,
        reidentificationOutcome = null,
        message = "Waited $formatted.",
      )
    }

    if (
      action.actionType == RecordedActionType.DO_JOB ||
      action.actionType == RecordedActionType.NAVIGATE_URL ||
      action.actionType == RecordedActionType.SWITCH_PROFILE ||
      action.actionType == RecordedActionType.SWITCH_TAB ||
      action.actionType == RecordedActionType.OPEN_BOOKMARK ||
      action.actionType == RecordedActionType.DOWNLOAD_CONFIRM ||
      action.actionType == RecordedActionType.DIALOG_RESPONSE ||
      action.actionType == RecordedActionType.PERMISSION_RESPONSE ||
      action.actionType == RecordedActionType.UPLOAD_FROM_VAULT ||
      action.actionType == RecordedActionType.BROWSER_ACTION
    ) {
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.UNSUPPORTED_ACTION,
          message = "${action.actionType.displayName} must be coordinated by AutomationExecutionCoordinator.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    // 1. Resolve and verify target element
    val resolvedOrFailure = resolveTarget(
      action = action,
      context = context,
      port = port,
      config = config,
      selectedCandidateIndex = selectedCandidateIndex,
      allowAutoWait = true,
      allowUserSuggestions = allowUserSuggestions,
      onAutoWaitStateChanged = onAutoWaitStateChanged,
      onDiagnostic = onDiagnostic,
    )
    if (resolvedOrFailure !is TargetResolutionStep.Resolved) {
      return when (resolvedOrFailure) {
        is TargetResolutionStep.Ambiguous -> ActionStepOutcome.NeedsAmbiguousSelection(
          selectorUsed = resolvedOrFailure.selectorUsed,
          candidates = resolvedOrFailure.candidates,
          isElementNotFoundRecovery = resolvedOrFailure.isElementNotFoundRecovery,
          originalTargetLabel = resolvedOrFailure.originalTargetLabel,
        )
        is TargetResolutionStep.Failed -> ActionStepOutcome.Failed(resolvedOrFailure.failure)
        is TargetResolutionStep.Resolved -> error("unreachable")
      }
    }

    val match = waitForElementInteractableIfNeeded(
      action = action,
      initialMatch = resolvedOrFailure.match,
      context = context,
      port = port,
      config = config,
      onAutoWaitStateChanged = onAutoWaitStateChanged,
      onDiagnostic = onDiagnostic,
    )
    val securityAssessment = when {
      match.securityAssessment.disposition != SecurityChallengeDisposition.NONE -> match.securityAssessment
      match.challengeDetected != null -> SecurityChallengeAssessment(
        disposition = SecurityChallengeDisposition.CONFIRMED_BLOCK,
        category = SecurityChallengeCategory.CAPTCHA_WIDGET,
        triggeringRule = "LEGACY_PAGE_CHALLENGE_SIGNAL",
        confidence = DetectionConfidence.HIGH,
        sanitizedReason = SecurityChallengeClassifier.sanitizeReason(match.challengeDetected),
      )
      else -> match.securityAssessment
    }

    when (securityAssessment.disposition) {
      SecurityChallengeDisposition.CONFIRMED_BLOCK -> {
        onDiagnostic(
          AutomationDiagnosticEventType.SECURITY_CHALLENGE_DETECTED,
          AutomationDiagnosticSeverity.ERROR,
          "Step #${action.sequenceNumber} blocked: ${securityAssessment.toStructuredDiagnosticSummary()}",
        )
        return ActionStepOutcome.Failed(
          AutomationFailure(
            category = AutomationFailureCategory.SECURITY_RESTRICTION,
            message = "Execution stopped: ${securityAssessment.sanitizedReason} [${securityAssessment.category.name} | rule=${securityAssessment.triggeringRule} | confidence=${securityAssessment.confidence.name}]. UAB does not bypass CAPTCHA, MFA, or anti-bot protections.",
            isRetryable = false,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
            resolvedSelector = match.matchedSelectorValue,
            reidentificationOutcome = match.outcome.name,
            securityAssessment = securityAssessment,
          )
        )
      }
      SecurityChallengeDisposition.AMBIGUOUS_REVIEW -> {
        val sanitizedPageUrl = RecorderSensitiveDataGuard.sanitizeUrl(port.currentUrl)
        val fingerprint = match.targetFingerprint.ifBlank {
          buildFallbackFingerprint(match, match.semanticMetadata)
        }
        val reviewGrantValid = securityReviewGrant != null &&
          securityReviewGrant.isSecurityReviewGrant &&
          securityReviewGrant.matches(
            executionId = context.executionId,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
            targetFingerprint = fingerprint,
            pageUrl = sanitizedPageUrl,
            navigationGeneration = port.navigationGeneration,
            webViewInstanceId = port.webViewInstanceId,
          )
        if (!reviewGrantValid) {
          val resolvedLabel = match.accessibleName.ifBlank { action.target.preferredDisplayLabel() }
          onDiagnostic(
            AutomationDiagnosticEventType.SECURITY_REVIEW_REQUESTED,
            AutomationDiagnosticSeverity.WARNING,
            "Step #${action.sequenceNumber} paused for manual security review: ${securityAssessment.toStructuredDiagnosticSummary()}",
          )
          return ActionStepOutcome.NeedsSecurityReview(
            assessment = securityAssessment,
            targetLabel = resolvedLabel,
            targetFingerprint = fingerprint,
            pageUrl = sanitizedPageUrl,
            navigationGeneration = port.navigationGeneration,
            webViewInstanceId = port.webViewInstanceId,
          )
        }
      }
      SecurityChallengeDisposition.NONE -> {
        if (securityAssessment.category == SecurityChallengeCategory.PASSIVE_TELEMETRY_IGNORED) {
          onDiagnostic(
            AutomationDiagnosticEventType.SECURITY_PASSIVE_TELEMETRY_IGNORED,
            AutomationDiagnosticSeverity.INFO,
            "Step #${action.sequenceNumber}: ${securityAssessment.toStructuredDiagnosticSummary()}",
          )
        }
      }
    }

    // 2. Mandatory consequential action classification and single-use confirmation enforcement
    // Applies to BOTH FORM_SUBMIT and CLICK with no silent approval and no opt-out flag.
    var isConsequentialAction = false
    val isEnterKeyPress = action.actionType == RecordedActionType.KEY_PRESS &&
      action.payload.keyName.equals("Enter", ignoreCase = true)
    if (action.actionType == RecordedActionType.FORM_SUBMIT ||
      action.actionType == RecordedActionType.CLICK ||
      isEnterKeyPress
    ) {
      val formInfo = if (action.actionType == RecordedActionType.FORM_SUBMIT) {
        inspectFormBeforeSubmit(match, context, port, config.timeoutPolicy.elementResolutionMillis)
      } else {
        null
      }
      val sanitizedPageUrl = RecorderSensitiveDataGuard.sanitizeUrl(port.currentUrl)
      val enrichedSemantic = match.semanticMetadata.copy(
        hasAssociatedForm = match.semanticMetadata.hasAssociatedForm || formInfo != null || action.actionType == RecordedActionType.FORM_SUBMIT,
        formMethod = formInfo?.method ?: match.semanticMetadata.formMethod ?: action.payload.formMethod,
        formActionUrl = formInfo?.actionUrl ?: match.semanticMetadata.formActionUrl ?: action.payload.formAction,
        formHasSensitiveFields = (formInfo?.hasSensitiveFields == true) || match.semanticMetadata.formHasSensitiveFields || match.isSensitiveField,
        currentPageUrl = sanitizedPageUrl,
      )
      val resolvedLabel = match.accessibleName.ifBlank { action.target.preferredDisplayLabel() }
      val assessment = safetyGuard.assessConsequentialAction(
        action = action,
        formActionHost = enrichedSemantic.formActionUrl,
        hasSensitiveFormFields = enrichedSemantic.formHasSensitiveFields,
        resolvedLabel = resolvedLabel,
        semanticMetadata = enrichedSemantic,
      )
      if (assessment.requiresConfirmation) {
        isConsequentialAction = true
        val fingerprint = match.targetFingerprint.ifBlank {
          buildFallbackFingerprint(match, enrichedSemantic)
        }
        val grantValid = confirmationGrant != null &&
          !confirmationGrant.isSecurityReviewGrant &&
          confirmationGrant.matches(
            executionId = context.executionId,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
            targetFingerprint = fingerprint,
            pageUrl = sanitizedPageUrl,
            navigationGeneration = port.navigationGeneration,
            webViewInstanceId = port.webViewInstanceId,
          )
        if (!grantValid) {
          val reasonNote = if (confirmationGrant != null) {
            "Previous confirmation grant invalidated because page state or target changed; re-requesting approval."
          } else {
            "Detected ${assessment.category.name} on \"${resolvedLabel}\"; pausing for explicit user confirmation."
          }
          onDiagnostic(
            AutomationDiagnosticEventType.CONSEQUENTIAL_ACTION_DETECTED,
            AutomationDiagnosticSeverity.WARNING,
            "Step #${action.sequenceNumber} [${assessment.category.name}]: $reasonNote",
          )
          return ActionStepOutcome.NeedsConsequentialConfirmation(
            assessment = assessment,
            targetLabel = resolvedLabel,
            targetFingerprint = fingerprint,
            pageUrl = sanitizedPageUrl,
            navigationGeneration = port.navigationGeneration,
            webViewInstanceId = port.webViewInstanceId,
          )
        }
      }
    }

    return when (action.actionType) {
      RecordedActionType.CLICK -> executeClick(action, match, context, port, config, isConsequentialAction, onDiagnostic)
      RecordedActionType.INPUT, RecordedActionType.TEXT_CHANGE -> executeTextEntry(action, match, context, port, config, onDiagnostic)
      RecordedActionType.SELECT_OPTION -> executeSelectOption(action, match, context, port, config, onDiagnostic)
      RecordedActionType.CHECKBOX_CHANGE -> executeCheckbox(action, match, context, port, config)
      RecordedActionType.RADIO_CHANGE -> executeRadio(action, match, context, port, config)
      RecordedActionType.FORM_SUBMIT -> executeFormSubmit(action, match, context, port, config)
      RecordedActionType.KEY_PRESS -> executeKeyPress(action, match, context, port, config, isConsequentialAction)
      RecordedActionType.SCROLL,
      RecordedActionType.WAIT_FOR_ELEMENT,
      RecordedActionType.EXTRACT_DATA,
      RecordedActionType.SET_VARIABLE,
      RecordedActionType.EXECUTE_SCRIPT,
      RecordedActionType.VISUAL_CLICK,
      RecordedActionType.IF,
      RecordedActionType.ELSE_IF,
      RecordedActionType.ELSE,
      RecordedActionType.END_IF,
      RecordedActionType.LABEL,
      RecordedActionType.GOTO_LABEL,
      RecordedActionType.LOOP_START,
      RecordedActionType.LOOP_END,
      RecordedActionType.DO_JOB,
      RecordedActionType.WAIT_DELAY,
      RecordedActionType.NAVIGATE_URL,
      RecordedActionType.COMMENT,
      RecordedActionType.SWITCH_PROFILE,
      RecordedActionType.SWITCH_TAB,
      RecordedActionType.OPEN_BOOKMARK,
      RecordedActionType.DOWNLOAD_CONFIRM,
      RecordedActionType.DIALOG_RESPONSE,
      RecordedActionType.PERMISSION_RESPONSE,
      RecordedActionType.UPLOAD_FROM_VAULT,
      RecordedActionType.BROWSER_ACTION,
      -> error("handled above")
    }
  }

  private sealed interface TargetResolutionStep {
    data class Resolved(val match: ResolvedTargetMatch) : TargetResolutionStep
    data class Ambiguous(
      val selectorUsed: String,
      val candidates: List<AmbiguousElementCandidate>,
      val isElementNotFoundRecovery: Boolean = false,
      val originalTargetLabel: String = "",
    ) : TargetResolutionStep
    data class Failed(val failure: AutomationFailure) : TargetResolutionStep
  }

  private suspend fun resolveTarget(
    action: RecordedActionRecord,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    selectedCandidateIndex: Int?,
    allowAutoWait: Boolean = true,
    allowUserSuggestions: Boolean = true,
    onAutoWaitStateChanged: suspend (Boolean, String?) -> Unit = { _, _ -> },
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): TargetResolutionStep {
    val target = action.target

    // If the page is actively loading/navigating when the step begins, wait reasonably before probing DOM
    if (allowAutoWait && selectedCandidateIndex == null && port.isLoading && config.timeoutPolicy.autoWaitForElementMillis > 0L) {
      val loadBudgetMs = minOf(config.timeoutPolicy.autoWaitForElementMillis, config.timeoutPolicy.pageNavigationMillis)
      val loadDeadline = System.currentTimeMillis() + loadBudgetMs
      val pollStep = config.timeoutPolicy.pollIntervalMillis.coerceIn(50L, 250L)
      onAutoWaitStateChanged(true, "Waiting for page to finish loading...")
      onDiagnostic(
        AutomationDiagnosticEventType.WAITING_STARTED,
        AutomationDiagnosticSeverity.INFO,
        "Page is still loading before step #${action.sequenceNumber}; automatically waiting up to ${loadBudgetMs}ms.",
      )
      try {
        while (
          port.isLoading &&
          !port.isDestroyed &&
          port.profileId == context.profileId &&
          port.tabId == context.tabId &&
          System.currentTimeMillis() < loadDeadline
        ) {
          delay(pollStep)
        }
        if (!port.isLoading && !port.isDestroyed) {
          delay(minOf(100L, pollStep))
        }
      } finally {
        onAutoWaitStateChanged(false, null)
        onDiagnostic(
          AutomationDiagnosticEventType.WAITING_COMPLETED,
          AutomationDiagnosticSeverity.INFO,
          "Finished pre-step page load wait for step #${action.sequenceNumber}.",
        )
      }
    }

    val reidRes = elementReidentifier.validateTarget(target)
    if (reidRes is AppResult.Failure) {
      return TargetResolutionStep.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.EVALUATION_FAILED,
          message = AutomationResultSerializer.sanitizeSafeMessage(reidRes.error.message),
          isRetryable = true,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    val reid = (reidRes as AppResult.Success).value
    val matchedSelector = reid.matchedSelector

    when (reid.outcome) {
      ElementReidentificationOutcome.SELECTOR_INVALID -> {
        return TargetResolutionStep.Failed(
          AutomationFailure(
            category = AutomationFailureCategory.SELECTOR_INVALID,
            message = reid.message,
            isRetryable = false,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
            reidentificationOutcome = reid.outcome.name,
          )
        )
      }
      ElementReidentificationOutcome.FRAME_UNAVAILABLE -> {
        // Cross-origin embedded tools (e.g. Google Flow Tools) mount asynchronously inside iframes
        // after the host page loads. Wait reasonably for the subframe bridge to register before failing.
        if (
          allowAutoWait &&
          selectedCandidateIndex == null &&
          SubframeAutomationHelper.isCrossOriginTarget(target) &&
          port.subframeBridge != null &&
          config.timeoutPolicy.autoWaitForElementMillis > 0L
        ) {
          val waitBudgetMs = minOf(config.timeoutPolicy.autoWaitForElementMillis, 8_000L)
          val deadline = System.currentTimeMillis() + waitBudgetMs
          val pollStep = config.timeoutPolicy.pollIntervalMillis.coerceIn(80L, 250L)
          onAutoWaitStateChanged(true, "Waiting for embedded tool to load...")
          onDiagnostic(
            AutomationDiagnosticEventType.WAITING_STARTED,
            AutomationDiagnosticSeverity.INFO,
            "Embedded tool frame (${target.frameId}) not ready yet; waiting up to ${waitBudgetMs}ms.",
          )
          try {
            while (
              !port.isDestroyed &&
              port.profileId == context.profileId &&
              port.tabId == context.tabId &&
              System.currentTimeMillis() < deadline
            ) {
              if (port.subframeBridge?.hasSubframes() == true) {
                val retryStep = resolveTarget(
                  action = action,
                  context = context,
                  port = port,
                  config = config,
                  selectedCandidateIndex = null,
                  allowAutoWait = false,
                  allowUserSuggestions = allowUserSuggestions,
                  onAutoWaitStateChanged = { _, _ -> },
                  onDiagnostic = onDiagnostic,
                )
                if (retryStep !is TargetResolutionStep.Failed ||
                  retryStep.failure.category != AutomationFailureCategory.FRAME_UNAVAILABLE
                ) {
                  return retryStep
                }
              }
              delay(pollStep)
            }
          } finally {
            onAutoWaitStateChanged(false, null)
            onDiagnostic(
              AutomationDiagnosticEventType.WAITING_COMPLETED,
              AutomationDiagnosticSeverity.INFO,
              "Finished waiting for embedded tool frame (${target.frameId}).",
            )
          }
        }
        return TargetResolutionStep.Failed(
          AutomationFailure(
            category = AutomationFailureCategory.FRAME_UNAVAILABLE,
            message = reid.message,
            isRetryable = SubframeAutomationHelper.isCrossOriginTarget(target),
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
            reidentificationOutcome = reid.outcome.name,
          )
        )
      }
      ElementReidentificationOutcome.ELEMENT_NOT_FOUND -> {
        if (config.smartRecognition.enabled && config.alternativeSelectorConfidencePolicy.allowAlternativeSelectors) {
          val smartStep = attemptSmartRecognition(
            action = action,
            context = context,
            port = port,
            config = config,
            selectedCandidateIndex = selectedCandidateIndex,
            allowAutoWait = allowAutoWait,
            allowUserSuggestions = allowUserSuggestions,
            onAutoWaitStateChanged = onAutoWaitStateChanged,
            onDiagnostic = onDiagnostic,
          )
          if (smartStep != null) return smartStep
        }
        return TargetResolutionStep.Failed(
          AutomationFailure(
            category = AutomationFailureCategory.ELEMENT_NOT_FOUND,
            message = reid.message,
            isRetryable = true,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
            reidentificationOutcome = reid.outcome.name,
          )
        )
      }
      ElementReidentificationOutcome.ALTERNATIVE_MATCH -> {
        val policy = config.alternativeSelectorConfidencePolicy
        val selConfidence = matchedSelector?.confidence ?: 0f
        if (!policy.allowAlternativeSelectors || selConfidence < policy.minimumConfidenceScore) {
          return TargetResolutionStep.Failed(
            AutomationFailure(
              category = AutomationFailureCategory.ELEMENT_NOT_FOUND,
              message = "Alternative selector confidence ($selConfidence) is below configured threshold (${policy.minimumConfidenceScore}).",
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
              resolvedSelector = matchedSelector?.value,
              reidentificationOutcome = reid.outcome.name,
            )
          )
        }
        onDiagnostic(
          AutomationDiagnosticEventType.SELECTOR_FALLBACK_USED,
          AutomationDiagnosticSeverity.WARNING,
          "Primary selector unavailable; fell back to ${matchedSelector?.type?.name} selector (${matchedSelector?.value}).",
        )
      }
      ElementReidentificationOutcome.EXACT_MATCH,
      ElementReidentificationOutcome.MULTIPLE_MATCHES,
      -> Unit
    }

    val selectorToInspect = matchedSelector ?: target.primarySelector?.toElementSelector()
      ?: return TargetResolutionStep.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.SELECTOR_INVALID,
          message = "No selector available for target resolution.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )

    val json: JSONObject = if (SubframeAutomationHelper.isCrossOriginTarget(target)) {
      val subInspect = SubframeAutomationHelper.inspectTargetInSubframe(
        port = port,
        target = target,
        selectorType = selectorToInspect.type.name,
        selectorValue = selectorToInspect.value,
        shadowPath = selectorToInspect.shadowPath.ifEmpty { target.shadowHostSelectors },
        candidateIndex = selectedCandidateIndex,
        scrollIntoView = selectedCandidateIndex != null || reid.outcome != ElementReidentificationOutcome.MULTIPLE_MATCHES,
        timeoutMillis = config.timeoutPolicy.elementResolutionMillis,
      )
      when (subInspect) {
        is AppResult.Success -> subInspect.value
        is AppResult.Failure -> {
          return TargetResolutionStep.Failed(
            AutomationFailure(
              category = AutomationFailureCategory.FRAME_UNAVAILABLE,
              message = AutomationResultSerializer.sanitizeSafeMessage(subInspect.error.message),
              isRetryable = true,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
              resolvedSelector = selectorToInspect.value,
              reidentificationOutcome = reid.outcome.name,
            )
          )
        }
      }
    } else {
      val inspectScript = AutomationScriptProvider.buildTargetInspectScript(
        selectorType = selectorToInspect.type.name,
        selectorValue = selectorToInspect.value,
        framePath = target.framePath,
        shadowPath = selectorToInspect.shadowPath.ifEmpty { target.shadowHostSelectors },
        candidateIndex = selectedCandidateIndex,
        scrollIntoView = selectedCandidateIndex != null || reid.outcome != ElementReidentificationOutcome.MULTIPLE_MATCHES,
      )

      var eval = jsBridge.evaluateScript(
        port = port,
        script = inspectScript,
        expectedProfileId = context.profileId,
        expectedTabId = context.tabId,
        timeoutMillis = config.timeoutPolicy.elementResolutionMillis,
      )
      if (
        eval is AppResult.Failure &&
        eval.error.message.contains("navigated", ignoreCase = true) &&
        !port.isDestroyed &&
        port.profileId == context.profileId &&
        port.tabId == context.tabId &&
        port.currentUrl != UrlNormalizer.INTERNAL_HOME_URL
      ) {
        val settleDeadline = System.currentTimeMillis() + minOf(config.timeoutPolicy.pageNavigationMillis, 3_000L)
        while (port.isLoading && !port.isDestroyed && System.currentTimeMillis() < settleDeadline) {
          delay(100L)
        }
        if (!port.isDestroyed && port.profileId == context.profileId && port.tabId == context.tabId && port.currentUrl != UrlNormalizer.INTERNAL_HOME_URL) {
          delay(80L)
          eval = jsBridge.evaluateScript(
            port = port,
            script = inspectScript,
            expectedProfileId = context.profileId,
            expectedTabId = context.tabId,
            timeoutMillis = config.timeoutPolicy.elementResolutionMillis,
          )
        }
      }
      if (eval is AppResult.Failure) {
        return TargetResolutionStep.Failed(
          AutomationFailure(
            category = AutomationFailureCategory.EVALUATION_FAILED,
            message = AutomationResultSerializer.sanitizeSafeMessage(eval.error.message),
            isRetryable = true,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
            resolvedSelector = selectorToInspect.value,
            reidentificationOutcome = reid.outcome.name,
          )
        )
      }

      parseBridgeJson((eval as AppResult.Success).value)
        ?: return TargetResolutionStep.Failed(
          AutomationFailure(
            category = AutomationFailureCategory.EVALUATION_FAILED,
            message = "Target inspection returned unreadable payload.",
            isRetryable = true,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
            resolvedSelector = selectorToInspect.value,
          )
        )
    }

    if (!json.optBoolean("frameAvailable", true)) {
      return TargetResolutionStep.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.FRAME_UNAVAILABLE,
          message = json.optString("error", "Recorded iframe is unavailable."),
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = selectorToInspect.value,
          reidentificationOutcome = ElementReidentificationOutcome.FRAME_UNAVAILABLE.name,
        )
      )
    }
    if (!json.optBoolean("syntaxValid", true)) {
      return TargetResolutionStep.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.SELECTOR_INVALID,
          message = json.optString("error", "Selector syntax invalid."),
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = selectorToInspect.value,
          reidentificationOutcome = ElementReidentificationOutcome.SELECTOR_INVALID.name,
        )
      )
    }

    val matchCount = json.optInt("matchCount", reid.matchCount)
    val candidates = parseCandidates(json, selectorToInspect.value)

    if (matchCount == 0) {
      if (config.smartRecognition.enabled && config.alternativeSelectorConfidencePolicy.allowAlternativeSelectors) {
        val smartStep = attemptSmartRecognition(
          action = action,
          context = context,
          port = port,
          config = config,
          selectedCandidateIndex = selectedCandidateIndex,
          allowAutoWait = allowAutoWait,
          allowUserSuggestions = allowUserSuggestions,
          onAutoWaitStateChanged = onAutoWaitStateChanged,
          onDiagnostic = onDiagnostic,
        )
        if (smartStep != null) return smartStep
      }
      return TargetResolutionStep.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.ELEMENT_NOT_FOUND,
          message = "Target element not found on current page.",
          isRetryable = true,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = selectorToInspect.value,
          reidentificationOutcome = ElementReidentificationOutcome.ELEMENT_NOT_FOUND.name,
        )
      )
    }

    if ((reid.outcome == ElementReidentificationOutcome.MULTIPLE_MATCHES || matchCount > 1) && selectedCandidateIndex == null) {
      if (config.smartRecognition.enabled && config.alternativeSelectorConfidencePolicy.allowAlternativeSelectors) {
        val smartStep = attemptSmartRecognition(
          action = action,
          context = context,
          port = port,
          config = config,
          selectedCandidateIndex = null,
          allowAutoWait = false,
          allowUserSuggestions = false,
          onAutoWaitStateChanged = { _, _ -> },
          onDiagnostic = onDiagnostic,
        )
        if (smartStep is TargetResolutionStep.Resolved) {
          return smartStep
        }
      }
      if (config.smartRecognition.autoPickBestMatch && candidates.isNotEmpty()) {
        val autoBest = candidates
          .sortedWith(
            compareByDescending<AmbiguousElementCandidate> { isCategoryCompatible(target.elementCategory, it.elementCategory) }
              .thenByDescending { it.isVisible && it.isEnabled }
              .thenByDescending { it.confidencePercent }
          )
          .first()
        onDiagnostic(
          AutomationDiagnosticEventType.SELECTOR_FALLBACK_USED,
          AutomationDiagnosticSeverity.INFO,
          "Auto-selected best matching candidate #${autoBest.index} ('${autoBest.textPreview}') from ${candidates.size} matches for '${target.preferredDisplayLabel()}'.",
        )
        return resolveTarget(
          action = action,
          context = context,
          port = port,
          config = config,
          selectedCandidateIndex = autoBest.index,
          allowAutoWait = false,
          allowUserSuggestions = false,
          onAutoWaitStateChanged = onAutoWaitStateChanged,
          onDiagnostic = onDiagnostic,
        )
      }
      return TargetResolutionStep.Ambiguous(
        selectorUsed = selectorToInspect.value,
        candidates = candidates,
        isElementNotFoundRecovery = false,
        originalTargetLabel = target.preferredDisplayLabel(),
      )
    }

    val resolvedObj = json.optJSONObject("resolved")
      ?: return TargetResolutionStep.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.ELEMENT_NOT_FOUND,
          message = "Selected candidate index was not found in current DOM.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = selectorToInspect.value,
        )
      )

    val resolvedCategory = resolvedObj.optString("category", ElementCategory.OTHER.name)
    if (
      reid.outcome == ElementReidentificationOutcome.ALTERNATIVE_MATCH &&
      config.alternativeSelectorConfidencePolicy.requireCategoryCompatibility &&
      !isCategoryCompatible(target.elementCategory, resolvedCategory)
    ) {
      return TargetResolutionStep.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.VERIFICATION_FAILED,
          message = "Fallback selector matched incompatible element category ($resolvedCategory instead of ${target.elementCategory}).",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = selectorToInspect.value,
          reidentificationOutcome = reid.outcome.name,
        )
      )
    }

    val boundsObj = resolvedObj.optJSONObject("bounds")
    val bounds = boundsObj?.let {
      ElementBounds(
        left = it.optDouble("x", 0.0).toFloat(),
        top = it.optDouble("y", 0.0).toFloat(),
        width = it.optDouble("width", 0.0).toFloat(),
        height = it.optDouble("height", 0.0).toFloat(),
      )
    }
    val accessibleName = resolvedObj.optNonNullString("accessibleName", "")
    val visibleTextForSecurity = resolvedObj.optNonNullString("visibleText", "")
    val challengeSignals = SecurityChallengeClassifier.parseSignals(json.optJSONObject("challengeSignals"))
    val securityAssessment = SecurityChallengeClassifier.assessPageAndTarget(
      signals = challengeSignals,
      legacyChallengeString = json.optNullableString("challenge"),
      targetAccessibleName = accessibleName,
      targetVisibleText = visibleTextForSecurity,
    )
    val pageChallenge = if (securityAssessment.disposition == SecurityChallengeDisposition.CONFIRMED_BLOCK) {
      securityAssessment.sanitizedReason
    } else null
    val sensitiveCatStr = resolvedObj.optNullableString("sensitiveCategory")
    val sensitiveCategory = sensitiveCatStr?.let { name ->
      SensitiveFieldCategory.entries.firstOrNull { it.name == name }
    }
    val dataAttrsMap = buildMap<String, String> {
      val obj = resolvedObj.optJSONObject("dataAttributes")
      if (obj != null) {
        val keys = obj.keys()
        while (keys.hasNext()) {
          val k = keys.next()
          put(k, obj.optNonNullString(k, ""))
        }
      }
    }
    val formCtxObj = resolvedObj.optJSONObject("formContext")
    val tagName = resolvedObj.optNonNullString("tagName", target.tagName)
    val semanticMeta = TargetSemanticMetadata(
      tagName = tagName,
      inputType = resolvedObj.optNonNullString("inputType", ""),
      ariaRole = resolvedObj.optNonNullString("ariaRole", ""),
      ariaLabel = resolvedObj.optNonNullString("ariaLabel", ""),
      accessibleName = accessibleName,
      visibleText = resolvedObj.optNonNullString("visibleText", ""),
      elementId = resolvedObj.optNullableString("elementId"),
      nameAttribute = resolvedObj.optNullableString("nameAttr"),
      buttonValue = resolvedObj.optNullableString("buttonValue"),
      destinationUrl = resolvedObj.optNullableString("destinationUrl"),
      dataAttributes = dataAttrsMap,
      isSubmitControl = resolvedObj.optBoolean("isSubmitControl", false),
      hasAssociatedForm = formCtxObj?.optBoolean("hasForm", false) ?: false,
      formMethod = formCtxObj?.optNullableString("method"),
      formActionUrl = formCtxObj?.optNullableString("actionUrl"),
      formHasSensitiveFields = formCtxObj?.optBoolean("hasSensitiveFields", false) ?: false,
      formFieldCount = formCtxObj?.optInt("fieldCount", 0) ?: 0,
      formLabel = formCtxObj?.optNullableString("label"),
      containerContext = resolvedObj.optNonNullString("containerContext", ""),
      currentPageUrl = RecorderSensitiveDataGuard.sanitizeUrl(
        resolvedObj.optNonNullString("pageUrl", "").ifBlank { port.currentUrl }
      ),
    )
    val fingerprint = resolvedObj.optNullableString("targetFingerprint")
      ?: listOf(
        target.framePath.joinToString("/"),
        tagName.lowercase(),
        semanticMeta.inputType.lowercase(),
        semanticMeta.ariaRole.lowercase(),
        semanticMeta.elementId.orEmpty(),
        semanticMeta.nameAttribute.orEmpty(),
        semanticMeta.destinationUrl.orEmpty().substringBefore('?').substringBefore('#'),
        semanticMeta.formActionUrl.orEmpty().substringBefore('?').substringBefore('#'),
        accessibleName.take(60),
      ).joinToString("|")

    val resolvedMatch = ResolvedTargetMatch(
      outcome = reid.outcome,
      matchedSelectorValue = selectorToInspect.value,
      matchedSelectorType = selectorToInspect.type.name,
      usedFallbackSelector = reid.outcome == ElementReidentificationOutcome.ALTERNATIVE_MATCH,
      matchCount = matchCount,
      tagName = tagName,
      elementCategory = resolvedCategory,
      accessibleName = accessibleName,
      frameId = target.frameId,
      framePath = target.framePath,
      inShadowDom = target.isInShadowDom,
      isVisible = resolvedObj.optBoolean("visible", false),
      isEnabled = resolvedObj.optBoolean("enabled", false),
      isObscured = resolvedObj.optBoolean("obscured", false),
      isSensitiveField = resolvedObj.optBoolean("sensitive", target.isSensitiveField) || sensitiveCategory != null,
      bounds = bounds,
      normalizedCenterX = if (resolvedObj.has("normX") && !resolvedObj.isNull("normX")) {
        resolvedObj.optDouble("normX").toFloat()
      } else null,
      normalizedCenterY = if (resolvedObj.has("normY") && !resolvedObj.isNull("normY")) {
        resolvedObj.optDouble("normY").toFloat()
      } else null,
      candidateIndex = resolvedObj.optInt("index", selectedCandidateIndex ?: 0),
      ambiguousCandidates = candidates,
      challengeDetected = pageChallenge,
      securityAssessment = securityAssessment,
      sensitiveCategory = sensitiveCategory,
      semanticMetadata = semanticMeta,
      targetFingerprint = fingerprint,
      shadowPath = selectorToInspect.shadowPath.ifEmpty { target.shadowHostSelectors },
    )

    onDiagnostic(
      AutomationDiagnosticEventType.TARGET_RESOLVED,
      AutomationDiagnosticSeverity.INFO,
      "Resolved ${resolvedMatch.tagName} (${resolvedMatch.outcome.displayName}) via ${resolvedMatch.matchedSelectorType}: ${resolvedMatch.matchedSelectorValue}",
    )
    return TargetResolutionStep.Resolved(resolvedMatch)
  }

  private suspend fun attemptSmartRecognition(
    action: RecordedActionRecord,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    selectedCandidateIndex: Int?,
    allowAutoWait: Boolean = true,
    allowUserSuggestions: Boolean = true,
    onAutoWaitStateChanged: suspend (Boolean, String?) -> Unit = { _, _ -> },
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): TargetResolutionStep? {
    val target = action.target
    val shadowPath = target.primarySelector?.shadowPath?.ifEmpty { target.shadowHostSelectors }
      ?: target.shadowHostSelectors
    val scanScript = AutomationScriptProvider.buildSmartElementScanScript(
      framePath = target.framePath,
      shadowPath = shadowPath,
      preferredTag = target.tagName,
      preferredCategory = target.elementCategory,
    )

    val startClockMs = System.currentTimeMillis()
    val autoWaitBudgetMs = if (allowAutoWait && selectedCandidateIndex == null) {
      minOf(
        config.timeoutPolicy.autoWaitForElementMillis,
        (config.timeoutPolicy.elementResolutionMillis * 4L) / 5L,
      ).coerceAtLeast(0L)
    } else {
      0L
    }
    val basePollDelayMs = minOf(
      config.smartRecognition.dynamicRenderRetryDelayMillis.coerceIn(50L, 1_000L),
      config.timeoutPolicy.pollIntervalMillis.coerceIn(50L, 600L),
    )

    var lastCandidateCount = 0
    var lastCandidates: List<SmartDomCandidate> = emptyList()
    var lastPageChallengeFromScan: String? = null
    var lastPageChallengeSignalsFromScan = SecurityChallengeClassifier.parseSignals(null)
    var lastNotFoundReason: String? = null
    var enteredAutoWait = false
    var attempt = 0

    try {
      while (true) {
        attempt++
        if (attempt > 1) {
          val elapsed = System.currentTimeMillis() - startClockMs
          if (elapsed >= autoWaitBudgetMs) break
          if (port.isDestroyed || port.profileId != context.profileId || port.tabId != context.tabId) break
          if (!enteredAutoWait) {
            enteredAutoWait = true
            val label = target.preferredDisplayLabel().take(48)
            onAutoWaitStateChanged(true, "Waiting for '$label' to appear...")
            onDiagnostic(
              AutomationDiagnosticEventType.WAITING_STARTED,
              AutomationDiagnosticSeverity.INFO,
              "Element '$label' not ready yet; automatically waiting up to ${autoWaitBudgetMs}ms for dynamic page content.",
            )
          }
          val progressiveDelay = (basePollDelayMs + ((attempt - 2) * 75L)).coerceAtMost(500L)
          val remainingMs = (autoWaitBudgetMs - elapsed).coerceAtLeast(0L)
          val sleepMs = minOf(progressiveDelay, remainingMs)
          if (sleepMs > 0L) {
            delay(sleepMs)
          }

          // Re-check original primary / alternative selectors after waiting — if the delayed
          // element mounted cleanly, resolve it directly without needing smart fallback!
          if (!port.isDestroyed && !port.isLoading) {
            val retryReid = elementReidentifier.validateTarget(target)
            if (retryReid is AppResult.Success &&
              (retryReid.value.outcome == ElementReidentificationOutcome.EXACT_MATCH ||
                retryReid.value.outcome == ElementReidentificationOutcome.ALTERNATIVE_MATCH)
            ) {
              val directStep = resolveTarget(
                action = action,
                context = context,
                port = port,
                config = config,
                selectedCandidateIndex = null,
                allowAutoWait = false,
                allowUserSuggestions = false,
                onAutoWaitStateChanged = { _, _ -> },
                onDiagnostic = onDiagnostic,
              )
              if (directStep is TargetResolutionStep.Resolved) {
                onDiagnostic(
                  AutomationDiagnosticEventType.TARGET_RESOLVED,
                  AutomationDiagnosticSeverity.INFO,
                  "Element '${target.preferredDisplayLabel()}' appeared after ${System.currentTimeMillis() - startClockMs}ms automatic wait.",
                )
                return directStep
              }
            }
          }
        }

        val json: JSONObject = if (SubframeAutomationHelper.isCrossOriginTarget(target)) {
          val subScan = SubframeAutomationHelper.smartScanInSubframe(
            port = port,
            target = target,
            preferredTag = target.tagName,
            preferredCategory = target.elementCategory,
            shadowPath = shadowPath,
            timeoutMillis = config.timeoutPolicy.elementResolutionMillis,
          )
          when (subScan) {
            is AppResult.Success -> subScan.value.second
            is AppResult.Failure -> {
              lastNotFoundReason = subScan.error.message
              if (selectedCandidateIndex != null || autoWaitBudgetMs <= 0L) break
              continue
            }
          }
        } else {
          var eval = jsBridge.evaluateScript(
            port = port,
            script = scanScript,
            expectedProfileId = context.profileId,
            expectedTabId = context.tabId,
            timeoutMillis = config.timeoutPolicy.elementResolutionMillis,
          )
          if (
            eval is AppResult.Failure &&
            eval.error.message.contains("navigated", ignoreCase = true) &&
            !port.isDestroyed &&
            port.profileId == context.profileId &&
            port.tabId == context.tabId &&
            port.currentUrl != UrlNormalizer.INTERNAL_HOME_URL
          ) {
            val settleDeadline = System.currentTimeMillis() + minOf(config.timeoutPolicy.pageNavigationMillis, 3_000L)
            while (port.isLoading && !port.isDestroyed && System.currentTimeMillis() < settleDeadline) {
              delay(100L)
            }
            if (!port.isDestroyed && port.profileId == context.profileId && port.tabId == context.tabId && port.currentUrl != UrlNormalizer.INTERNAL_HOME_URL) {
              delay(80L)
              eval = jsBridge.evaluateScript(
                port = port,
                script = scanScript,
                expectedProfileId = context.profileId,
                expectedTabId = context.tabId,
                timeoutMillis = config.timeoutPolicy.elementResolutionMillis,
              )
            }
          }
          if (eval is AppResult.Failure) return null
          parseBridgeJson((eval as AppResult.Success).value) ?: return null
        }
        if (!json.optBoolean("smartRecognition", false)) return null
        if (!json.optBoolean("frameAvailable", true)) return null

        val candidates = SmartElementScorer.parseSmartScanPayload(json, port.currentUrl)
        lastCandidateCount = candidates.size
        if (candidates.isNotEmpty()) {
          lastCandidates = candidates
        }
        if (candidates.isEmpty()) {
          lastNotFoundReason = "No live interactive DOM objects found yet (attempt $attempt)."
          if (selectedCandidateIndex != null || autoWaitBudgetMs <= 0L) break
          continue
        }

        val pageChallengeFromScan = json.optNullableString("challenge")
        val pageChallengeSignalsFromScan = SecurityChallengeClassifier.parseSignals(json.optJSONObject("challengeSignals"))
        lastPageChallengeFromScan = pageChallengeFromScan
        lastPageChallengeSignalsFromScan = pageChallengeSignalsFromScan

        if (selectedCandidateIndex != null) {
          val chosen = candidates.firstOrNull { it.smartIndex == selectedCandidateIndex }
            ?: candidates.getOrNull(selectedCandidateIndex)
            ?: return null
          return buildResolvedSmartMatch(
            action = action,
            context = context,
            port = port,
            config = config,
            winner = chosen,
            confidenceScore = 1.0f,
            signals = listOf("user-selected"),
            pageChallengeFromScan = pageChallengeFromScan,
            pageChallengeSignalsFromScan = pageChallengeSignalsFromScan,
            shadowPath = chosen.shadowPath.ifEmpty { shadowPath },
            onDiagnostic = onDiagnostic,
          )
        }

        when (val decision = SmartElementScorer.scoreCandidates(target, candidates, config.smartRecognition)) {
          is SmartRecognitionDecision.Matched -> {
            val winner = decision.scored.candidate
            if (
              config.alternativeSelectorConfidencePolicy.requireCategoryCompatibility &&
              !isCategoryCompatible(target.elementCategory, winner.elementCategory)
            ) {
              return null
            }
            return buildResolvedSmartMatch(
              action = action,
              context = context,
              port = port,
              config = config,
              winner = winner,
              confidenceScore = decision.scored.score,
              signals = decision.scored.matchedSignals,
              pageChallengeFromScan = pageChallengeFromScan,
              pageChallengeSignalsFromScan = pageChallengeSignalsFromScan,
              shadowPath = winner.shadowPath.ifEmpty { shadowPath },
              onDiagnostic = onDiagnostic,
            )
          }
          is SmartRecognitionDecision.Ambiguous -> {
            if (config.smartRecognition.autoPickBestMatch && decision.candidates.isNotEmpty()) {
              val best = decision.candidates
                .sortedWith(
                  compareByDescending<ScoredSmartCandidate> {
                    SmartElementScorer.isSmartCategoryCompatible(target.elementCategory, it.candidate.elementCategory)
                  }
                    .thenByDescending { it.candidate.visible && it.candidate.enabled && !it.candidate.obscured }
                    .thenByDescending { it.candidate.visible && it.candidate.enabled }
                    .thenByDescending { it.score }
                )
                .first()
              val winner = best.candidate
              if (
                !config.alternativeSelectorConfidencePolicy.requireCategoryCompatibility ||
                isCategoryCompatible(target.elementCategory, winner.elementCategory)
              ) {
                onDiagnostic(
                  AutomationDiagnosticEventType.SELECTOR_FALLBACK_USED,
                  AutomationDiagnosticSeverity.INFO,
                  "Auto-picked best matching element '${winner.accessibleName.ifBlank { winner.visibleText.ifBlank { winner.tagName } }}' (${(best.score * 100).toInt()}%) from ${decision.candidates.size} close matches.",
                )
                return buildResolvedSmartMatch(
                  action = action,
                  context = context,
                  port = port,
                  config = config,
                  winner = winner,
                  confidenceScore = best.score,
                  signals = best.matchedSignals + "auto-picked-best",
                  pageChallengeFromScan = pageChallengeFromScan,
                  pageChallengeSignalsFromScan = pageChallengeSignalsFromScan,
                  shadowPath = winner.shadowPath.ifEmpty { shadowPath },
                  onDiagnostic = onDiagnostic,
                )
              }
            }
            val ambiguous = decision.candidates.map { scored ->
              toAmbiguousElementCandidate(scored, target)
            }
            return TargetResolutionStep.Ambiguous(
              selectorUsed = "smart-recognition",
              candidates = ambiguous,
              isElementNotFoundRecovery = true,
              originalTargetLabel = target.preferredDisplayLabel(),
            )
          }
          is SmartRecognitionDecision.NotFound -> {
            lastNotFoundReason = decision.reason
            if (autoWaitBudgetMs <= 0L) break
            // Continue auto-wait loop in case the expected dynamic SPA element mounts asynchronously
          }
        }
      }
    } finally {
      if (enteredAutoWait) {
        onAutoWaitStateChanged(false, null)
        onDiagnostic(
          AutomationDiagnosticEventType.WAITING_COMPLETED,
          AutomationDiagnosticSeverity.INFO,
          "Finished automatic element wait after ${System.currentTimeMillis() - startClockMs}ms ($attempt scan attempts).",
        )
      }
    }

    // After reasonable automatic waiting, automatically pick the best matching live element by
    // characteristics when autoPickBestMatch is enabled; otherwise offer manual selection if configured.
    if (selectedCandidateIndex == null && lastCandidates.isNotEmpty()) {
      if (config.smartRecognition.autoPickBestMatch) {
        val autoBest = SmartElementScorer.pickBestMatchCandidate(target, lastCandidates, config.smartRecognition)
        if (
          autoBest != null && (
            !config.alternativeSelectorConfidencePolicy.requireCategoryCompatibility ||
              isCategoryCompatible(target.elementCategory, autoBest.candidate.elementCategory)
            )
        ) {
          val winner = autoBest.candidate
          onDiagnostic(
            AutomationDiagnosticEventType.SELECTOR_FALLBACK_USED,
            AutomationDiagnosticSeverity.INFO,
            "Target '${target.preferredDisplayLabel()}' was not found directly; auto-picked best match '${winner.accessibleName.ifBlank { winner.visibleText.ifBlank { winner.tagName } }}' (${(autoBest.score * 100).toInt()}%) by element characteristics.",
          )
          return buildResolvedSmartMatch(
            action = action,
            context = context,
            port = port,
            config = config,
            winner = winner,
            confidenceScore = autoBest.score,
            signals = autoBest.matchedSignals + "auto-picked-best",
            pageChallengeFromScan = lastPageChallengeFromScan,
            pageChallengeSignalsFromScan = lastPageChallengeSignalsFromScan,
            shadowPath = winner.shadowPath,
            onDiagnostic = onDiagnostic,
          )
        }
      }
      if (allowUserSuggestions && config.smartRecognition.promptUserWhenNotFound) {
        val suggestions = SmartElementScorer.rankUserSuggestions(target, lastCandidates, config.smartRecognition)
        if (suggestions.isNotEmpty()) {
          onDiagnostic(
            AutomationDiagnosticEventType.SELECTOR_FALLBACK_USED,
            AutomationDiagnosticSeverity.WARNING,
            "Target '${target.preferredDisplayLabel()}' was not found after waiting; offering ${suggestions.size} smart-ranked live elements for user selection/update.",
          )
          return TargetResolutionStep.Ambiguous(
            selectorUsed = target.primarySelector?.value ?: "smart-recognition",
            candidates = suggestions.map { toAmbiguousElementCandidate(it, target) },
            isElementNotFoundRecovery = true,
            originalTargetLabel = target.preferredDisplayLabel(),
          )
        }
      }
    }

    if (lastNotFoundReason != null) {
      onDiagnostic(
        AutomationDiagnosticEventType.SELECTOR_FALLBACK_USED,
        AutomationDiagnosticSeverity.WARNING,
        "Smart dynamic recognition scanned $lastCandidateCount live elements: $lastNotFoundReason",
      )
    }
    return null
  }

  private fun toAmbiguousElementCandidate(
    scored: ScoredSmartCandidate,
    previousTarget: RecordedTargetMetadata,
  ): AmbiguousElementCandidate {
    val c = scored.candidate
    val pct = (scored.score * 100).toInt().coerceIn(0, 100)
    val durablePair = c.resolveDurableSelectorPair()
    val updatedMeta = c.toUpdatedRecordedTarget(previousTarget)
    return AmbiguousElementCandidate(
      index = c.smartIndex,
      tagName = c.tagName,
      elementCategory = c.elementCategory,
      accessibleName = c.accessibleName.ifBlank { c.visibleText.ifBlank { c.nearbyLabel } },
      textPreview = buildString {
        val base = c.visibleText.ifBlank { c.accessibleName.ifBlank { c.nearbyLabel } }.take(64)
        append(base.ifBlank { "<${c.tagName}>" })
      },
      selector = c.smartSelector,
      elementId = c.elementId,
      isVisible = c.visible,
      isEnabled = c.enabled,
      bounds = c.bounds,
      confidencePercent = pct,
      durableSelector = durablePair?.first,
      durableSelectorType = durablePair?.second ?: SelectorType.CSS.name,
      shadowPath = c.shadowPath,
      matchedSignals = scored.matchedSignals,
      updatedTarget = updatedMeta,
    )
  }

  private suspend fun buildResolvedSmartMatch(
    action: RecordedActionRecord,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    winner: SmartDomCandidate,
    confidenceScore: Float,
    signals: List<String>,
    pageChallengeFromScan: String?,
    pageChallengeSignalsFromScan: PageChallengeSignals?,
    shadowPath: List<String>,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): TargetResolutionStep.Resolved {
    val target = action.target
    var effectiveVisible = winner.visible
    var effectiveEnabled = winner.enabled
    var effectiveObscured = winner.obscured
    var effectiveBounds = winner.bounds
    var effectiveNormX = winner.normX
    var effectiveNormY = winner.normY

    val needsScrollRefresh = !effectiveVisible || effectiveBounds == null || effectiveBounds.top < 0f || effectiveNormX == null || effectiveNormY == null
    if (needsScrollRefresh) {
      val refreshObj = if (SubframeAutomationHelper.isCrossOriginTarget(target)) {
        val subRefresh = SubframeAutomationHelper.inspectTargetInSubframe(
          port = port,
          target = target,
          selectorType = SelectorType.CSS.name,
          selectorValue = winner.smartSelector,
          shadowPath = shadowPath,
          candidateIndex = 0,
          scrollIntoView = true,
          timeoutMillis = config.timeoutPolicy.elementResolutionMillis,
        )
        (subRefresh as? AppResult.Success)?.value?.optJSONObject("resolved")
      } else {
        val scrollInspect = AutomationScriptProvider.buildTargetInspectScript(
          selectorType = SelectorType.CSS.name,
          selectorValue = winner.smartSelector,
          framePath = target.framePath,
          shadowPath = shadowPath,
          candidateIndex = 0,
          scrollIntoView = true,
        )
        val refreshEval = jsBridge.evaluateScript(
          port = port,
          script = scrollInspect,
          expectedProfileId = context.profileId,
          expectedTabId = context.tabId,
          timeoutMillis = config.timeoutPolicy.elementResolutionMillis,
        )
        (refreshEval as? AppResult.Success)?.value?.let(::parseBridgeJson)?.optJSONObject("resolved")
      }
      if (refreshObj != null) {
        effectiveVisible = refreshObj.optBoolean("visible", effectiveVisible)
        effectiveEnabled = refreshObj.optBoolean("enabled", effectiveEnabled)
        effectiveObscured = refreshObj.optBoolean("obscured", effectiveObscured)
        refreshObj.optJSONObject("bounds")?.let { b ->
          effectiveBounds = ElementBounds(
            left = b.optDouble("x", 0.0).toFloat(),
            top = b.optDouble("y", 0.0).toFloat(),
            width = b.optDouble("width", 0.0).toFloat(),
            height = b.optDouble("height", 0.0).toFloat(),
          )
        }
        if (refreshObj.has("normX") && !refreshObj.isNull("normX")) {
          effectiveNormX = refreshObj.optDouble("normX").toFloat()
        }
        if (refreshObj.has("normY") && !refreshObj.isNull("normY")) {
          effectiveNormY = refreshObj.optDouble("normY").toFloat()
        }
      }
    }

    val accessibleName = winner.accessibleName.ifBlank { winner.ariaLabel.ifBlank { winner.visibleText } }
    val securityAssessment = SecurityChallengeClassifier.assessPageAndTarget(
      signals = pageChallengeSignalsFromScan,
      legacyChallengeString = pageChallengeFromScan,
      targetAccessibleName = accessibleName,
      targetVisibleText = winner.visibleText,
    )
    val pageChallenge = if (securityAssessment.disposition == SecurityChallengeDisposition.CONFIRMED_BLOCK) {
      securityAssessment.sanitizedReason
    } else null
    val semanticMeta = TargetSemanticMetadata(
      tagName = winner.tagName,
      inputType = winner.inputType,
      ariaRole = winner.ariaRole,
      ariaLabel = winner.ariaLabel,
      accessibleName = accessibleName,
      visibleText = winner.visibleText,
      elementId = winner.elementId,
      nameAttribute = winner.nameAttr,
      buttonValue = winner.buttonValue,
      destinationUrl = winner.destinationUrl,
      dataAttributes = winner.dataAttributes,
      isSubmitControl = winner.isSubmitControl,
      hasAssociatedForm = winner.hasAssociatedForm,
      formMethod = winner.formMethod,
      formActionUrl = winner.formActionUrl,
      formHasSensitiveFields = winner.formHasSensitiveFields,
      formFieldCount = winner.formFieldCount,
      formLabel = winner.formLabel,
      containerContext = winner.containerContext,
      currentPageUrl = winner.pageUrl.ifBlank { RecorderSensitiveDataGuard.sanitizeUrl(port.currentUrl) },
    )
    val fingerprint = winner.targetFingerprint.ifBlank {
      listOf(
        target.framePath.joinToString("/"),
        winner.tagName.lowercase(),
        semanticMeta.inputType.lowercase(),
        semanticMeta.ariaRole.lowercase(),
        semanticMeta.elementId.orEmpty(),
        semanticMeta.nameAttribute.orEmpty(),
        semanticMeta.destinationUrl.orEmpty().substringBefore('?').substringBefore('#'),
        semanticMeta.formActionUrl.orEmpty().substringBefore('?').substringBefore('#'),
        accessibleName.take(60),
      ).joinToString("|")
    }

    val effectiveShadowPath = winner.shadowPath.ifEmpty { shadowPath }
    val resolvedMatch = ResolvedTargetMatch(
      outcome = ElementReidentificationOutcome.ALTERNATIVE_MATCH,
      matchedSelectorValue = winner.smartSelector,
      matchedSelectorType = SelectorType.CSS.name,
      usedFallbackSelector = true,
      matchCount = 1,
      tagName = winner.tagName,
      elementCategory = winner.elementCategory,
      accessibleName = accessibleName,
      frameId = target.frameId,
      framePath = target.framePath,
      inShadowDom = target.isInShadowDom || effectiveShadowPath.isNotEmpty(),
      isVisible = effectiveVisible,
      isEnabled = effectiveEnabled,
      isObscured = effectiveObscured,
      isSensitiveField = winner.sensitive || winner.sensitiveCategory != null,
      bounds = effectiveBounds,
      normalizedCenterX = effectiveNormX,
      normalizedCenterY = effectiveNormY,
      candidateIndex = 0,
      ambiguousCandidates = emptyList(),
      challengeDetected = pageChallenge,
      securityAssessment = securityAssessment,
      sensitiveCategory = winner.sensitiveCategory,
      semanticMetadata = semanticMeta,
      targetFingerprint = fingerprint,
      shadowPath = effectiveShadowPath,
    )

    val signalSummary = signals.take(5).joinToString(", ").ifBlank { "multi-signal" }
    onDiagnostic(
      AutomationDiagnosticEventType.SELECTOR_FALLBACK_USED,
      AutomationDiagnosticSeverity.INFO,
      "Smart dynamic recognition matched <${winner.tagName}> (${(confidenceScore * 100).toInt()}% confidence; signals: $signalSummary).",
    )
    onDiagnostic(
      AutomationDiagnosticEventType.TARGET_RESOLVED,
      AutomationDiagnosticSeverity.INFO,
      "Resolved ${resolvedMatch.tagName} (Smart Recognition ${(confidenceScore * 100).toInt()}%) via ${resolvedMatch.matchedSelectorValue}",
    )
    return TargetResolutionStep.Resolved(resolvedMatch)
  }

  private suspend fun waitForElementInteractableIfNeeded(
    action: RecordedActionRecord,
    initialMatch: ResolvedTargetMatch,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    onAutoWaitStateChanged: suspend (Boolean, String?) -> Unit,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ResolvedTargetMatch {
    if (action.actionType !in interactiveDomActions) return initialMatch
    if (initialMatch.isVisible && initialMatch.isEnabled && !initialMatch.isObscured) return initialMatch
    if (config.timeoutPolicy.autoWaitForElementMillis <= 0L) return initialMatch
    if (
      initialMatch.securityAssessment.disposition == SecurityChallengeDisposition.CONFIRMED_BLOCK ||
      initialMatch.challengeDetected != null
    ) {
      return initialMatch
    }

    val budgetMs = config.timeoutPolicy.autoWaitForElementMillis.coerceIn(100L, 12_000L)
    val pollStep = config.timeoutPolicy.pollIntervalMillis.coerceIn(25L, 400L)
    val startMs = System.currentTimeMillis()
    val deadlineMs = startMs + budgetMs
    val label = initialMatch.accessibleName.ifBlank { action.target.preferredDisplayLabel() }.take(48)
    val waitingStateText = when {
      !initialMatch.isEnabled -> "enabled"
      !initialMatch.isVisible -> "visible"
      else -> "unobstructed"
    }
    var current = initialMatch
    var attempts = 0

    onAutoWaitStateChanged(true, "Waiting for '$label' to become $waitingStateText...")
    onDiagnostic(
      AutomationDiagnosticEventType.WAITING_STARTED,
      AutomationDiagnosticSeverity.INFO,
      "Target '$label' is present (${if (!initialMatch.isEnabled) "disabled" else if (!initialMatch.isVisible) "hidden" else "obscured"}); automatically waiting up to ${budgetMs}ms for it to become interactable.",
    )

    try {
      while (System.currentTimeMillis() < deadlineMs) {
        if (port.isDestroyed || port.profileId != context.profileId || port.tabId != context.tabId) {
          break
        }
        val remaining = (deadlineMs - System.currentTimeMillis()).coerceAtLeast(0L)
        if (remaining <= 0L) break
        delay(minOf(pollStep, remaining))
        attempts++

        val json: JSONObject? = if (
          SubframeAutomationHelper.isCrossOriginMatch(current) ||
          SubframeAutomationHelper.isCrossOriginTarget(action.target)
        ) {
          val subInspect = SubframeAutomationHelper.inspectTargetInSubframe(
            port = port,
            target = action.target,
            selectorType = current.matchedSelectorType,
            selectorValue = current.matchedSelectorValue,
            shadowPath = current.shadowPath.ifEmpty { action.target.shadowHostSelectors },
            candidateIndex = current.candidateIndex,
            scrollIntoView = !current.isVisible || current.bounds == null || current.bounds.top < 0f,
            timeoutMillis = config.timeoutPolicy.elementResolutionMillis,
          )
          (subInspect as? AppResult.Success)?.value
        } else {
          val script = AutomationScriptProvider.buildTargetInspectScript(
            selectorType = current.matchedSelectorType,
            selectorValue = current.matchedSelectorValue,
            framePath = current.framePath,
            shadowPath = current.shadowPath.ifEmpty { action.target.shadowHostSelectors },
            candidateIndex = current.candidateIndex,
            scrollIntoView = !current.isVisible || current.bounds == null || current.bounds.top < 0f,
          )
          val eval = jsBridge.evaluateScript(
            port = port,
            script = script,
            expectedProfileId = context.profileId,
            expectedTabId = context.tabId,
            timeoutMillis = config.timeoutPolicy.elementResolutionMillis,
          )
          (eval as? AppResult.Success)?.value?.let(::parseBridgeJson)
        }

        if (json == null || !json.optBoolean("frameAvailable", true) || !json.optBoolean("syntaxValid", true)) {
          continue
        }
        if (json.optInt("matchCount", 1) == 0) {
          // Transient SPA re-render may briefly unmount and re-mount the button; keep polling within budget.
          continue
        }
        val resolvedObj = json.optJSONObject("resolved") ?: continue
        val refreshedBounds = resolvedObj.optJSONObject("bounds")?.let { b ->
          ElementBounds(
            left = b.optDouble("x", 0.0).toFloat(),
            top = b.optDouble("y", 0.0).toFloat(),
            width = b.optDouble("width", 0.0).toFloat(),
            height = b.optDouble("height", 0.0).toFloat(),
          )
        } ?: current.bounds
        val refreshedNormX = if (resolvedObj.has("normX") && !resolvedObj.isNull("normX")) {
          resolvedObj.optDouble("normX").toFloat()
        } else current.normalizedCenterX
        val refreshedNormY = if (resolvedObj.has("normY") && !resolvedObj.isNull("normY")) {
          resolvedObj.optDouble("normY").toFloat()
        } else current.normalizedCenterY

        current = current.copy(
          isVisible = resolvedObj.optBoolean("visible", current.isVisible),
          isEnabled = resolvedObj.optBoolean("enabled", current.isEnabled),
          isObscured = resolvedObj.optBoolean("obscured", current.isObscured),
          bounds = refreshedBounds,
          normalizedCenterX = refreshedNormX,
          normalizedCenterY = refreshedNormY,
        )

        if (current.isVisible && current.isEnabled && !current.isObscured) {
          onDiagnostic(
            AutomationDiagnosticEventType.TARGET_RESOLVED,
            AutomationDiagnosticSeverity.INFO,
            "Target '$label' became interactable after ${System.currentTimeMillis() - startMs}ms wait ($attempts poll attempts).",
          )
          break
        }
      }
    } finally {
      onAutoWaitStateChanged(false, null)
      onDiagnostic(
        AutomationDiagnosticEventType.WAITING_COMPLETED,
        AutomationDiagnosticSeverity.INFO,
        "Finished interactability wait for '$label' after ${System.currentTimeMillis() - startMs}ms (visible=${current.isVisible}, enabled=${current.isEnabled}, obscured=${current.isObscured}).",
      )
    }

    return current
  }

  private suspend fun executeClick(
    action: RecordedActionRecord,
    match: ResolvedTargetMatch,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    isConsequential: Boolean,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome {
    if (!match.isVisible) {
      return ActionStepOutcome.Failed(
        failure = AutomationFailure(
          category = AutomationFailureCategory.ELEMENT_NOT_INTERACTABLE,
          message = "Click target (${match.matchedSelectorValue}) is not visible in the viewport.",
          isRetryable = true,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = match.matchedSelectorValue,
          reidentificationOutcome = match.outcome.name,
        ),
        isConsequentialAction = isConsequential,
      )
    }
    if (!match.isEnabled) {
      return ActionStepOutcome.Failed(
        failure = AutomationFailure(
          category = AutomationFailureCategory.ELEMENT_NOT_INTERACTABLE,
          message = "Click target (${match.matchedSelectorValue}) is disabled.",
          isRetryable = true,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = match.matchedSelectorValue,
          reidentificationOutcome = match.outcome.name,
        ),
        isConsequentialAction = isConsequential,
      )
    }
    if (match.isObscured) {
      return ActionStepOutcome.Failed(
        failure = AutomationFailure(
          category = AutomationFailureCategory.ELEMENT_NOT_INTERACTABLE,
          message = "Click target (${match.matchedSelectorValue}) is obscured by another element.",
          isRetryable = true,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = match.matchedSelectorValue,
          reidentificationOutcome = match.outcome.name,
        ),
        isConsequentialAction = isConsequential,
      )
    }

    // Prefer controlled native WebView MotionEvent tap for main-frame unobstructed elements when supported.
    // Never assume dispatchTouchEvent() guarantees Event.isTrusted == true or user activation; always probe/verify.
    val normX = match.normalizedCenterX
    val normY = match.normalizedCenterY
    if (
      config.preferNativeTapForClicks &&
      port.supportsNativeTap &&
      match.frameId == "main" &&
      normX != null && normY != null &&
      normX in 0f..1f && normY in 0f..1f
    ) {
      val probeId = UUID.randomUUID().toString()
      val beforeNavGen = port.navigationGeneration
      val beforeUrl = port.currentUrl
      val installProbeScript = AutomationScriptProvider.buildInstallClickProbeScript(
        probeId = probeId,
        selectorType = match.matchedSelectorType,
        selectorValue = match.matchedSelectorValue,
        framePath = match.framePath,
        shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
        candidateIndex = match.candidateIndex ?: 0,
      )
      val installEval = jsBridge.evaluateScript(
        port = port,
        script = installProbeScript,
        expectedProfileId = context.profileId,
        expectedTabId = context.tabId,
        timeoutMillis = config.timeoutPolicy.elementResolutionMillis,
      )
      val probeInstalled = (installEval as? AppResult.Success)?.value
        ?.let(::parseBridgeJson)
        ?.optBoolean("probeInstalled", false) == true

      val tapResult = withTimeoutOrNull(config.timeoutPolicy.standardActionMillis) {
        suspendCancellableCoroutine { cont ->
          port.dispatchNativeTapDetailed(normX, normY) { res ->
            if (cont.isActive) cont.resume(res)
          }
        }
      } ?: NativeTapDispatchResult(
        dispatched = false,
        failureReason = "Timed out waiting for native WebView MotionEvent dispatch.",
      )

      if (tapResult.dispatched) {
        var activationStatus = tapResult.userActivationStatus
        var verificationPassed = true
        var verificationDetail = "Native MotionEvent dispatched (down=${tapResult.downAccepted}, up=${tapResult.upAccepted})"

        val navigated = port.navigationGeneration != beforeNavGen || port.currentUrl != beforeUrl
        if (probeInstalled && !navigated && !port.isDestroyed) {
          delay(50L)
          val navigatedAfterDelay = port.navigationGeneration != beforeNavGen || port.currentUrl != beforeUrl
          if (!navigatedAfterDelay && !port.isDestroyed) {
            val readEval = jsBridge.evaluateScript(
              port = port,
              script = AutomationScriptProvider.buildReadClickProbeScript(probeId),
              expectedProfileId = context.profileId,
              expectedTabId = context.tabId,
              timeoutMillis = config.timeoutPolicy.elementResolutionMillis,
            )
            val probeJson = (readEval as? AppResult.Success)?.value?.let(::parseBridgeJson)
            if (probeJson != null && probeJson.optBoolean("probeInstalled", false)) {
              val reached = probeJson.optBoolean("reachedTarget", false)
              val urlChanged = probeJson.optBoolean("urlChanged", false)
              val stateChanged = probeJson.optBoolean("stateChanged", false)
              val clickTrusted = if (probeJson.has("clickIsTrusted") && !probeJson.isNull("clickIsTrusted")) {
                probeJson.optBoolean("clickIsTrusted")
              } else null
              activationStatus = when (clickTrusted) {
                true -> UserActivationVerificationStatus.VERIFIED_TRUSTED_CLICK
                false -> UserActivationVerificationStatus.UNTRUSTED_SYNTHETIC_EVENT
                null -> UserActivationVerificationStatus.UNVERIFIED
              }
              verificationPassed = reached || urlChanged || stateChanged
              verificationDetail = "Native MotionEvent probe: reachedTarget=$reached, urlChanged=$urlChanged, stateChanged=$stateChanged, userActivation=${activationStatus.name}"
            }
          } else {
            verificationDetail = "Native MotionEvent triggered page navigation; userActivation=${UserActivationVerificationStatus.UNVERIFIED.name}"
          }
        }

        onDiagnostic(
          AutomationDiagnosticEventType.INTERACTION_METHOD_RECORDED,
          AutomationDiagnosticSeverity.INFO,
          "Step #${action.sequenceNumber} mechanism=${InteractionMechanism.NATIVE_WEBVIEW_MOTION_EVENT.name}, userActivation=${activationStatus.name}. $verificationDetail",
        )

        if (verificationPassed) {
          return ActionStepOutcome.Succeeded(
            resolvedSelector = match.matchedSelectorValue,
            reidentificationOutcome = match.outcome,
            usedFallbackSelector = match.usedFallbackSelector,
            message = "Executed ${InteractionMechanism.NATIVE_WEBVIEW_MOTION_EVENT.name} tap on ${match.accessibleName.ifBlank { match.tagName }} (userActivation=${activationStatus.name}).",
          )
        }

        onDiagnostic(
          AutomationDiagnosticEventType.INTERACTION_VERIFICATION_FAILED,
          AutomationDiagnosticSeverity.WARNING,
          "Step #${action.sequenceNumber} native WebView MotionEvent tap failed post-action DOM verification ($verificationDetail).",
        )
        if (isConsequential) {
          return ActionStepOutcome.Failed(
            failure = AutomationFailure(
              category = AutomationFailureCategory.VERIFICATION_FAILED,
              message = "Consequential native tap could not be verified on target (${match.matchedSelectorValue}); refusing silent fallback or retry.",
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
              resolvedSelector = match.matchedSelectorValue,
              reidentificationOutcome = match.outcome.name,
            ),
            outcomeUncertain = true,
            isConsequentialAction = true,
          )
        }
      } else {
        onDiagnostic(
          AutomationDiagnosticEventType.INTERACTION_VERIFICATION_FAILED,
          AutomationDiagnosticSeverity.WARNING,
          "Step #${action.sequenceNumber} native WebView MotionEvent dispatch was not accepted (${tapResult.failureReason ?: "unknown"}); attempting controlled synthetic DOM fallback.",
        )
        if (port.isDestroyed) {
          return ActionStepOutcome.Failed(
            failure = AutomationFailure(
              category = AutomationFailureCategory.WEBVIEW_DESTROYED,
              message = "Bound WebView was destroyed before tap dispatch.",
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
              resolvedSelector = match.matchedSelectorValue,
              reidentificationOutcome = match.outcome.name,
            ),
            outcomeUncertain = isConsequential,
            isConsequentialAction = isConsequential,
          )
        }
      }
    }

    if (SubframeAutomationHelper.isCrossOriginMatch(match)) {
      val subRes = SubframeAutomationHelper.executeActionInSubframe(
        port = port,
        actionType = "CLICK",
        frameId = SubframeAutomationHelper.resolveCrossOriginFrameId(match),
        urlHint = action.target.stableAttributes["uab_frame_url"],
        selectorType = match.matchedSelectorType,
        selectorValue = match.matchedSelectorValue,
        shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
        candidateIndex = match.candidateIndex ?: 0,
        timeoutMillis = config.timeoutPolicy.standardActionMillis,
      )
      return mapSubframeActionResult(
        action = action,
        match = match,
        context = context,
        subRes = subRes,
        outcomeUncertainOnFailure = isConsequential,
        isConsequentialAction = isConsequential,
        onDiagnostic = onDiagnostic,
      )
    }

    val beforeNavGen = port.navigationGeneration
    val beforeUrl = port.currentUrl
    val script = AutomationScriptProvider.buildControlledClickScript(
      selectorType = match.matchedSelectorType,
      selectorValue = match.matchedSelectorValue,
      framePath = match.framePath,
      shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
      candidateIndex = match.candidateIndex ?: 0,
    )
    val eval = jsBridge.evaluateScript(
      port = port,
      script = script,
      expectedProfileId = context.profileId,
      expectedTabId = context.tabId,
      timeoutMillis = config.timeoutPolicy.standardActionMillis,
      allowNavigation = true,
    )
    if (eval is AppResult.Failure) {
      onDiagnostic(
        AutomationDiagnosticEventType.INTERACTION_VERIFICATION_FAILED,
        AutomationDiagnosticSeverity.ERROR,
        "Step #${action.sequenceNumber} synthetic DOM click evaluation failed.",
      )
      return ActionStepOutcome.Failed(
        failure = AutomationFailure(
          category = AutomationFailureCategory.EVALUATION_FAILED,
          message = AutomationResultSerializer.sanitizeSafeMessage(eval.error.message),
          isRetryable = !isConsequential,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = match.matchedSelectorValue,
          reidentificationOutcome = match.outcome.name,
        ),
        outcomeUncertain = isConsequential,
        isConsequentialAction = isConsequential,
      )
    }

    val json = parseBridgeJson((eval as AppResult.Success).value)
    if (json == null) {
      val navigated = !port.isDestroyed &&
        port.currentUrl != UrlNormalizer.INTERNAL_HOME_URL &&
        (port.navigationGeneration != beforeNavGen || port.currentUrl != beforeUrl)
      if (navigated) {
        onDiagnostic(
          AutomationDiagnosticEventType.INTERACTION_METHOD_RECORDED,
          AutomationDiagnosticSeverity.INFO,
          "Step #${action.sequenceNumber} mechanism=${InteractionMechanism.SYNTHETIC_DOM_EVENT.name}, triggered page navigation.",
        )
        return ActionStepOutcome.Succeeded(
          resolvedSelector = match.matchedSelectorValue,
          reidentificationOutcome = match.outcome,
          usedFallbackSelector = match.usedFallbackSelector,
          message = "Click triggered page navigation.",
        )
      }
      onDiagnostic(
        AutomationDiagnosticEventType.INTERACTION_VERIFICATION_FAILED,
        AutomationDiagnosticSeverity.ERROR,
        "Step #${action.sequenceNumber} synthetic DOM click returned an unreadable payload.",
      )
      return ActionStepOutcome.Failed(
        failure = AutomationFailure(
          category = AutomationFailureCategory.EVALUATION_FAILED,
          message = "Click evaluation returned an unreadable payload.",
          isRetryable = !isConsequential,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = match.matchedSelectorValue,
          reidentificationOutcome = match.outcome.name,
        ),
        outcomeUncertain = isConsequential,
        isConsequentialAction = isConsequential,
      )
    }

    val syntheticActivation = if (json.has("eventIsTrusted") && !json.isNull("eventIsTrusted")) {
      if (json.optBoolean("eventIsTrusted")) UserActivationVerificationStatus.VERIFIED_TRUSTED_CLICK
      else UserActivationVerificationStatus.UNTRUSTED_SYNTHETIC_EVENT
    } else {
      UserActivationVerificationStatus.UNVERIFIED
    }
    onDiagnostic(
      AutomationDiagnosticEventType.INTERACTION_METHOD_RECORDED,
      AutomationDiagnosticSeverity.INFO,
      "Step #${action.sequenceNumber} mechanism=${InteractionMechanism.SYNTHETIC_DOM_EVENT.name}, userActivation=${syntheticActivation.name}.",
    )

    if (json.optBoolean("ok", false)) {
      return ActionStepOutcome.Succeeded(
        resolvedSelector = match.matchedSelectorValue,
        reidentificationOutcome = match.outcome,
        usedFallbackSelector = match.usedFallbackSelector,
        message = AutomationResultSerializer.sanitizeSafeMessage(
          json.optString("message", "Synthetic DOM click succeeded (userActivation=${syntheticActivation.name}).")
        ),
      )
    }

    val categoryName = json.optString("errorCategory", AutomationFailureCategory.ACTION_EXECUTION_FAILED.name)
    val category = AutomationFailureCategory.entries.firstOrNull { it.name == categoryName }
      ?: AutomationFailureCategory.ACTION_EXECUTION_FAILED
    onDiagnostic(
      AutomationDiagnosticEventType.INTERACTION_VERIFICATION_FAILED,
      AutomationDiagnosticSeverity.ERROR,
      "Step #${action.sequenceNumber} synthetic DOM click failed verification [${category.name}].",
    )
    return ActionStepOutcome.Failed(
      failure = AutomationFailure(
        category = category,
        message = AutomationResultSerializer.sanitizeSafeMessage(
          json.optString("message", "Click action failed verification.")
        ),
        isRetryable = category.isRetryableByDefault() && !isConsequential,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        resolvedSelector = match.matchedSelectorValue,
        reidentificationOutcome = match.outcome.name,
      ),
      outcomeUncertain = isConsequential,
      isConsequentialAction = isConsequential,
    )
  }

  private suspend fun executeTextEntry(
    action: RecordedActionRecord,
    match: ResolvedTargetMatch,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome {
    // Mandatory sensitive field protection: live DOM classification takes precedence over ordinary selectors
    // and cannot be disabled by any configuration opt-in flag.
    val sensitiveCategory = safetyGuard.classifySensitiveAction(action, match)
    if (sensitiveCategory != null) {
      onDiagnostic(
        AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
        AutomationDiagnosticSeverity.WARNING,
        "SENSITIVE_FIELD_BLOCKED | executionId=${context.executionId} | step=${action.sequenceNumber} | category=${sensitiveCategory.name}",
      )
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
          message = "Blocked automated text entry into protected sensitive field (${sensitiveCategory.displayName}).",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = match.matchedSelectorValue,
          reidentificationOutcome = match.outcome.name,
        )
      )
    }
    val rawText = action.payload.inputText
    if (rawText == null || action.payload.isValueRedacted) {
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = "Cannot type into field because recorded payload is missing or redacted.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = match.matchedSelectorValue,
          reidentificationOutcome = match.outcome.name,
        )
      )
    }
    val text = when (
      val textResolution = resolveTemplateIfNeeded(
        rawValue = rawText,
        action = action,
        match = match,
        context = context,
        onDiagnostic = onDiagnostic,
      )
    ) {
      is TemplateResolutionResult.Failed -> return textResolution.outcome
      is TemplateResolutionResult.Resolved -> textResolution.value
    }

    if (SubframeAutomationHelper.isCrossOriginMatch(match)) {
      val subRes = SubframeAutomationHelper.executeActionInSubframe(
        port = port,
        actionType = "TYPE_TEXT",
        frameId = SubframeAutomationHelper.resolveCrossOriginFrameId(match),
        urlHint = action.target.stableAttributes["uab_frame_url"],
        selectorType = match.matchedSelectorType,
        selectorValue = match.matchedSelectorValue,
        shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
        candidateIndex = match.candidateIndex ?: 0,
        textValue = text,
        timeoutMillis = config.timeoutPolicy.standardActionMillis,
      )
      return mapSubframeActionResult(
        action = action,
        match = match,
        context = context,
        subRes = subRes,
        onDiagnostic = onDiagnostic,
      )
    }

    val script = AutomationScriptProvider.buildControlledTextEntryScript(
      selectorType = match.matchedSelectorType,
      selectorValue = match.matchedSelectorValue,
      framePath = match.framePath,
      shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
      candidateIndex = match.candidateIndex ?: 0,
      textValue = text,
    )
    return evaluateAndMapActionResult(
      action = action,
      match = match,
      context = context,
      port = port,
      script = script,
      timeoutMillis = config.timeoutPolicy.standardActionMillis,
      onDiagnostic = onDiagnostic,
    )
  }

  private suspend fun executeSelectOption(
    action: RecordedActionRecord,
    match: ResolvedTargetMatch,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome {
    val sensitiveCategory = safetyGuard.classifySensitiveAction(action, match)
    if (sensitiveCategory != null) {
      onDiagnostic(
        AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
        AutomationDiagnosticSeverity.WARNING,
        "SENSITIVE_FIELD_BLOCKED | executionId=${context.executionId} | step=${action.sequenceNumber} | category=${sensitiveCategory.name}",
      )
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
          message = "Blocked automated selection on protected sensitive field (${sensitiveCategory.displayName}).",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = match.matchedSelectorValue,
          reidentificationOutcome = match.outcome.name,
        )
      )
    }

    val resolvedOptionValue = action.payload.selectedOptionValue?.let { raw ->
      when (val res = resolveTemplateIfNeeded(raw, action, match, context, onDiagnostic)) {
        is TemplateResolutionResult.Failed -> return res.outcome
        is TemplateResolutionResult.Resolved -> res.value
      }
    }
    val resolvedOptionLabel = action.payload.selectedOptionLabel?.let { raw ->
      when (val res = resolveTemplateIfNeeded(raw, action, match, context, onDiagnostic)) {
        is TemplateResolutionResult.Failed -> return res.outcome
        is TemplateResolutionResult.Resolved -> res.value
      }
    }

    if (SubframeAutomationHelper.isCrossOriginMatch(match)) {
      val subRes = SubframeAutomationHelper.executeActionInSubframe(
        port = port,
        actionType = "SELECT_OPTION",
        frameId = SubframeAutomationHelper.resolveCrossOriginFrameId(match),
        urlHint = action.target.stableAttributes["uab_frame_url"],
        selectorType = match.matchedSelectorType,
        selectorValue = match.matchedSelectorValue,
        shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
        candidateIndex = match.candidateIndex ?: 0,
        optionValue = resolvedOptionValue,
        optionLabel = resolvedOptionLabel,
        timeoutMillis = config.timeoutPolicy.standardActionMillis,
      )
      return mapSubframeActionResult(
        action = action,
        match = match,
        context = context,
        subRes = subRes,
        onDiagnostic = onDiagnostic,
      )
    }

    val script = AutomationScriptProvider.buildControlledSelectOptionScript(
      selectorType = match.matchedSelectorType,
      selectorValue = match.matchedSelectorValue,
      framePath = match.framePath,
      shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
      candidateIndex = match.candidateIndex ?: 0,
      optionValue = resolvedOptionValue,
      optionLabel = resolvedOptionLabel,
    )
    return evaluateAndMapActionResult(
      action = action,
      match = match,
      context = context,
      port = port,
      script = script,
      timeoutMillis = config.timeoutPolicy.standardActionMillis,
      onDiagnostic = onDiagnostic,
    )
  }

  private suspend fun executeCheckbox(
    action: RecordedActionRecord,
    match: ResolvedTargetMatch,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
  ): ActionStepOutcome {
    val desired = action.payload.checkedState ?: return ActionStepOutcome.Failed(
      AutomationFailure(
        category = AutomationFailureCategory.VALIDATION_ERROR,
        message = "Checkbox action is missing desired checked state.",
        isRetryable = false,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
      )
    )
    if (SubframeAutomationHelper.isCrossOriginMatch(match)) {
      val subRes = SubframeAutomationHelper.executeActionInSubframe(
        port = port,
        actionType = "CHECKBOX",
        frameId = SubframeAutomationHelper.resolveCrossOriginFrameId(match),
        urlHint = action.target.stableAttributes["uab_frame_url"],
        selectorType = match.matchedSelectorType,
        selectorValue = match.matchedSelectorValue,
        shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
        candidateIndex = match.candidateIndex ?: 0,
        desiredChecked = desired,
        timeoutMillis = config.timeoutPolicy.standardActionMillis,
      )
      return mapSubframeActionResult(action, match, context, subRes)
    }
    val script = AutomationScriptProvider.buildControlledCheckboxScript(
      selectorType = match.matchedSelectorType,
      selectorValue = match.matchedSelectorValue,
      framePath = match.framePath,
      shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
      candidateIndex = match.candidateIndex ?: 0,
      desiredChecked = desired,
    )
    return evaluateAndMapActionResult(
      action = action,
      match = match,
      context = context,
      port = port,
      script = script,
      timeoutMillis = config.timeoutPolicy.standardActionMillis,
    )
  }

  private suspend fun executeRadio(
    action: RecordedActionRecord,
    match: ResolvedTargetMatch,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
  ): ActionStepOutcome {
    if (SubframeAutomationHelper.isCrossOriginMatch(match)) {
      val subRes = SubframeAutomationHelper.executeActionInSubframe(
        port = port,
        actionType = "RADIO",
        frameId = SubframeAutomationHelper.resolveCrossOriginFrameId(match),
        urlHint = action.target.stableAttributes["uab_frame_url"],
        selectorType = match.matchedSelectorType,
        selectorValue = match.matchedSelectorValue,
        shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
        candidateIndex = match.candidateIndex ?: 0,
        timeoutMillis = config.timeoutPolicy.standardActionMillis,
      )
      return mapSubframeActionResult(action, match, context, subRes)
    }
    val script = AutomationScriptProvider.buildControlledRadioScript(
      selectorType = match.matchedSelectorType,
      selectorValue = match.matchedSelectorValue,
      framePath = match.framePath,
      shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
      candidateIndex = match.candidateIndex ?: 0,
      expectedGroupName = action.target.nameAttribute,
    )
    return evaluateAndMapActionResult(
      action = action,
      match = match,
      context = context,
      port = port,
      script = script,
      timeoutMillis = config.timeoutPolicy.standardActionMillis,
    )
  }

  private suspend fun executeScroll(
    action: RecordedActionRecord,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome {
    val primary = action.target.primarySelector
    if (SubframeAutomationHelper.isCrossOriginTarget(action.target)) {
      val subRes = SubframeAutomationHelper.executeActionInSubframe(
        port = port,
        actionType = "SCROLL",
        frameId = SubframeAutomationHelper.resolveCrossOriginFrameId(action.target),
        urlHint = action.target.stableAttributes["uab_frame_url"],
        deltaX = action.payload.scrollDeltaX,
        deltaY = action.payload.scrollDeltaY,
        targetX = action.payload.scrollTargetX,
        targetY = action.payload.scrollTargetY,
        timeoutMillis = config.timeoutPolicy.standardActionMillis,
      )
      return when (subRes) {
        is AppResult.Success -> {
          val msg = subRes.value.optString("message", "Scroll applied inside embedded tool.")
          onDiagnostic(AutomationDiagnosticEventType.TARGET_RESOLVED, AutomationDiagnosticSeverity.INFO, msg)
          ActionStepOutcome.Succeeded(resolvedSelector = primary?.value, reidentificationOutcome = null, message = msg)
        }
        is AppResult.Failure -> ActionStepOutcome.Failed(
          AutomationFailure(
            category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
            message = AutomationResultSerializer.sanitizeSafeMessage(subRes.error.message),
            isRetryable = true,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }
    }
    val script = AutomationScriptProvider.buildControlledScrollScript(
      selectorType = primary?.type,
      selectorValue = primary?.value,
      framePath = action.target.framePath,
      shadowPath = action.target.shadowHostSelectors,
      deltaX = action.payload.scrollDeltaX,
      deltaY = action.payload.scrollDeltaY,
      targetX = action.payload.scrollTargetX,
      targetY = action.payload.scrollTargetY,
    )
    val eval = jsBridge.evaluateScript(
      port = port,
      script = script,
      expectedProfileId = context.profileId,
      expectedTabId = context.tabId,
      timeoutMillis = config.timeoutPolicy.standardActionMillis,
    )
    if (eval is AppResult.Failure) {
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.EVALUATION_FAILED,
          message = AutomationResultSerializer.sanitizeSafeMessage(eval.error.message),
          isRetryable = true,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }
    val json = parseBridgeJson((eval as AppResult.Success).value)
    if (json == null || !json.optBoolean("ok", false)) {
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
          message = json?.optString("message") ?: "Scroll execution failed.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }
    onDiagnostic(
      AutomationDiagnosticEventType.TARGET_RESOLVED,
      AutomationDiagnosticSeverity.INFO,
      json.optString("message", "Scroll applied."),
    )
    return ActionStepOutcome.Succeeded(
      resolvedSelector = primary?.value,
      reidentificationOutcome = null,
      message = json.optString("message", "Scroll applied and verified."),
    )
  }

  private suspend fun executeFormSubmit(
    action: RecordedActionRecord,
    match: ResolvedTargetMatch,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
  ): ActionStepOutcome {
    if (SubframeAutomationHelper.isCrossOriginMatch(match)) {
      val subRes = SubframeAutomationHelper.executeActionInSubframe(
        port = port,
        actionType = "FORM_SUBMIT",
        frameId = SubframeAutomationHelper.resolveCrossOriginFrameId(match),
        urlHint = action.target.stableAttributes["uab_frame_url"],
        selectorType = match.matchedSelectorType,
        selectorValue = match.matchedSelectorValue,
        shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
        candidateIndex = match.candidateIndex ?: 0,
        timeoutMillis = config.timeoutPolicy.standardActionMillis,
      )
      return mapSubframeActionResult(
        action = action,
        match = match,
        context = context,
        subRes = subRes,
        outcomeUncertainOnFailure = true,
        isConsequentialAction = true,
      )
    }
    val script = AutomationScriptProvider.buildControlledFormSubmitScript(
      selectorType = match.matchedSelectorType,
      selectorValue = match.matchedSelectorValue,
      framePath = match.framePath,
      shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
      candidateIndex = match.candidateIndex ?: 0,
    )
    return evaluateAndMapActionResult(
      action = action,
      match = match,
      context = context,
      port = port,
      script = script,
      timeoutMillis = config.timeoutPolicy.standardActionMillis,
      outcomeUncertainOnFailure = true,
      isConsequentialAction = true,
      allowNavigationDuringAction = true,
    )
  }

  private suspend fun executeKeyPress(
    action: RecordedActionRecord,
    match: ResolvedTargetMatch,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    isConsequentialAction: Boolean,
  ): ActionStepOutcome {
    val safeKey = RecorderSensitiveDataGuard.sanitizeKeyName(
      rawKey = action.payload.keyName,
      isSensitiveField = match.isSensitiveField || action.target.isSensitiveField,
    ) ?: return ActionStepOutcome.Failed(
      AutomationFailure(
        category = AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
        message = "Refused to execute key press on step #${action.sequenceNumber}: missing or disallowed key name.",
        isRetryable = false,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        resolvedSelector = match.matchedSelectorValue,
        reidentificationOutcome = match.outcome.name,
      )
    )
    val safeCode = RecorderSensitiveDataGuard.sanitizeKeyCode(action.payload.keyCode) ?: safeKey
    val safeModifiers = RecorderSensitiveDataGuard.sanitizeKeyModifiers(action.payload.keyModifiers)
    val isEnter = safeKey.equals("Enter", ignoreCase = true)
    if (SubframeAutomationHelper.isCrossOriginMatch(match)) {
      val subRes = SubframeAutomationHelper.executeActionInSubframe(
        port = port,
        actionType = "KEY_PRESS",
        frameId = SubframeAutomationHelper.resolveCrossOriginFrameId(match),
        urlHint = action.target.stableAttributes["uab_frame_url"],
        selectorType = match.matchedSelectorType,
        selectorValue = match.matchedSelectorValue,
        shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
        candidateIndex = match.candidateIndex ?: 0,
        keyName = safeKey,
        keyCode = safeCode,
        modifiers = safeModifiers,
        repeatCount = action.payload.keyRepeatCount,
        timeoutMillis = config.timeoutPolicy.standardActionMillis,
      )
      return mapSubframeActionResult(
        action = action,
        match = match,
        context = context,
        subRes = subRes,
        outcomeUncertainOnFailure = isConsequentialAction || isEnter,
        isConsequentialAction = isConsequentialAction,
      )
    }
    val script = AutomationScriptProvider.buildControlledKeyPressScript(
      selectorType = match.matchedSelectorType,
      selectorValue = match.matchedSelectorValue,
      framePath = match.framePath,
      shadowPath = match.shadowPath.ifEmpty { action.target.shadowHostSelectors },
      candidateIndex = match.candidateIndex ?: 0,
      keyName = safeKey,
      keyCode = safeCode,
      modifiers = safeModifiers,
      repeatCount = action.payload.keyRepeatCount,
    )
    return evaluateAndMapActionResult(
      action = action,
      match = match,
      context = context,
      port = port,
      script = script,
      timeoutMillis = config.timeoutPolicy.standardActionMillis,
      outcomeUncertainOnFailure = isConsequentialAction || isEnter,
      isConsequentialAction = isConsequentialAction,
      allowNavigationDuringAction = isEnter,
    )
  }

  private suspend fun executePageLevelKeyPress(
    action: RecordedActionRecord,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome {
    val safeKey = RecorderSensitiveDataGuard.sanitizeKeyName(
      rawKey = action.payload.keyName,
      isSensitiveField = action.target.isSensitiveField,
    ) ?: return ActionStepOutcome.Failed(
      AutomationFailure(
        category = AutomationFailureCategory.VALIDATION_ERROR,
        message = "Step #${action.sequenceNumber} (Key Press) has no valid key name.",
        isRetryable = false,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
      )
    )
    val safeCode = RecorderSensitiveDataGuard.sanitizeKeyCode(action.payload.keyCode) ?: safeKey
    val safeModifiers = RecorderSensitiveDataGuard.sanitizeKeyModifiers(action.payload.keyModifiers)
    if (SubframeAutomationHelper.isCrossOriginTarget(action.target)) {
      val subRes = SubframeAutomationHelper.executeActionInSubframe(
        port = port,
        actionType = "KEY_PRESS",
        frameId = SubframeAutomationHelper.resolveCrossOriginFrameId(action.target),
        urlHint = action.target.stableAttributes["uab_frame_url"],
        keyName = safeKey,
        keyCode = safeCode,
        modifiers = safeModifiers,
        repeatCount = action.payload.keyRepeatCount,
        timeoutMillis = config.timeoutPolicy.standardActionMillis,
      )
      return when (subRes) {
        is AppResult.Success -> {
          val ok = subRes.value.optBoolean("ok", false)
          val msg = subRes.value.optString("message", "Dispatched key ${action.payload.formattedKeyChord()}.")
          if (ok) {
            onDiagnostic(AutomationDiagnosticEventType.TARGET_RESOLVED, AutomationDiagnosticSeverity.INFO, msg)
            ActionStepOutcome.Succeeded(resolvedSelector = null, reidentificationOutcome = null, message = msg)
          } else {
            ActionStepOutcome.Failed(
              AutomationFailure(
                category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
                message = msg,
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
        }
        is AppResult.Failure -> ActionStepOutcome.Failed(
          AutomationFailure(
            category = AutomationFailureCategory.EVALUATION_FAILED,
            message = AutomationResultSerializer.sanitizeSafeMessage(subRes.error.message),
            isRetryable = true,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }
    }
    val script = AutomationScriptProvider.buildControlledKeyPressScript(
      selectorType = null,
      selectorValue = null,
      framePath = action.target.framePath,
      shadowPath = action.target.shadowHostSelectors,
      candidateIndex = 0,
      keyName = safeKey,
      keyCode = safeCode,
      modifiers = safeModifiers,
      repeatCount = action.payload.keyRepeatCount,
    )
    val navGenBefore = port.navigationGeneration
    val eval = jsBridge.evaluateScript(
      port = port,
      script = script,
      expectedProfileId = context.profileId,
      expectedTabId = context.tabId,
      timeoutMillis = config.timeoutPolicy.standardActionMillis,
    )
    if (eval is AppResult.Failure) {
      if (safeKey.equals("Enter", ignoreCase = true) && port.navigationGeneration != navGenBefore) {
        return ActionStepOutcome.Succeeded(
          resolvedSelector = null,
          reidentificationOutcome = null,
          message = "Dispatched Enter key and triggered page navigation.",
        )
      }
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.EVALUATION_FAILED,
          message = AutomationResultSerializer.sanitizeSafeMessage(eval.error.message),
          isRetryable = true,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }
    val json = parseBridgeJson((eval as AppResult.Success).value)
    if (json == null || !json.optBoolean("ok", false)) {
      val errCat = when (json?.optString("errorCategory")) {
        "SENSITIVE_FIELD_BLOCKED" -> AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED
        "FRAME_UNAVAILABLE" -> AutomationFailureCategory.FRAME_UNAVAILABLE
        else -> AutomationFailureCategory.ACTION_EXECUTION_FAILED
      }
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = errCat,
          message = json?.optString("message")?.ifBlank { null } ?: "Page-level key press failed.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }
    val msg = json.optString("message", "Dispatched key ${action.payload.formattedKeyChord()}.")
    onDiagnostic(
      AutomationDiagnosticEventType.TARGET_RESOLVED,
      AutomationDiagnosticSeverity.INFO,
      msg,
    )
    return ActionStepOutcome.Succeeded(
      resolvedSelector = null,
      reidentificationOutcome = null,
      message = msg,
    )
  }

  private suspend fun executeWaitForElement(
    action: RecordedActionRecord,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome {
    return waitConditionEngine.awaitCondition(
      action = action,
      context = context,
      port = port,
      config = config,
      domProbe = { probeAction ->
        when (
          val step = resolveTarget(
            action = probeAction,
            context = context,
            port = port,
            config = config,
            selectedCandidateIndex = null,
            allowAutoWait = false,
            allowUserSuggestions = false,
            onDiagnostic = { _, _, _ -> },
          )
        ) {
          is TargetResolutionStep.Resolved -> WaitDomProbeResult.Found(step.match)
          is TargetResolutionStep.Ambiguous -> WaitDomProbeResult.Ambiguous(step.selectorUsed, step.candidates)
          is TargetResolutionStep.Failed -> {
            if (step.failure.category == AutomationFailureCategory.ELEMENT_NOT_FOUND) {
              WaitDomProbeResult.NotFound
            } else if (!step.failure.isRetryable) {
              WaitDomProbeResult.FatalFailure(step.failure)
            } else {
              WaitDomProbeResult.TransientError(step.failure.message)
            }
          }
        }
      },
      onDiagnostic = onDiagnostic,
    )
  }

  private data class FormInspectSummary(
    val method: String,
    val actionUrl: String?,
    val hasSensitiveFields: Boolean,
  )

  private suspend fun inspectFormBeforeSubmit(
    match: ResolvedTargetMatch,
    context: AutomationContext,
    port: AutomationWebViewPort,
    timeoutMillis: Long,
  ): FormInspectSummary? {
    val script = AutomationScriptProvider.buildFormInspectScript(
      selectorType = match.matchedSelectorType,
      selectorValue = match.matchedSelectorValue,
      framePath = match.framePath,
      shadowPath = emptyList(),
      candidateIndex = match.candidateIndex ?: 0,
    )
    val eval = jsBridge.evaluateScript(port, script, context.profileId, context.tabId, timeoutMillis)
    if (eval !is AppResult.Success) return null
    val json = parseBridgeJson(eval.value) ?: return null
    if (!json.optBoolean("ok", false)) return null
    return FormInspectSummary(
      method = json.optNonNullString("method", "POST"),
      actionUrl = json.optNullableString("actionUrl"),
      hasSensitiveFields = json.optBoolean("hasSensitiveFields", false),
    )
  }

  private suspend fun evaluateAndMapActionResult(
    action: RecordedActionRecord,
    match: ResolvedTargetMatch,
    context: AutomationContext,
    port: AutomationWebViewPort,
    script: String,
    timeoutMillis: Long,
    outcomeUncertainOnFailure: Boolean = false,
    isConsequentialAction: Boolean = false,
    allowNavigationDuringAction: Boolean = false,
    onDiagnostic: (suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit)? = null,
  ): ActionStepOutcome {
    val beforeNavGen = port.navigationGeneration
    val beforeUrl = port.currentUrl
    val eval = jsBridge.evaluateScript(
      port = port,
      script = script,
      expectedProfileId = context.profileId,
      expectedTabId = context.tabId,
      timeoutMillis = timeoutMillis,
      allowNavigation = allowNavigationDuringAction,
    )
    if (eval is AppResult.Failure) {
      return ActionStepOutcome.Failed(
        failure = AutomationFailure(
          category = AutomationFailureCategory.EVALUATION_FAILED,
          message = AutomationResultSerializer.sanitizeSafeMessage(eval.error.message),
          isRetryable = !outcomeUncertainOnFailure,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = match.matchedSelectorValue,
          reidentificationOutcome = match.outcome.name,
        ),
        outcomeUncertain = outcomeUncertainOnFailure,
        isConsequentialAction = isConsequentialAction,
      )
    }

    val json = parseBridgeJson((eval as AppResult.Success).value)
    if (json == null) {
      val navigated = allowNavigationDuringAction &&
        !port.isDestroyed &&
        port.currentUrl != UrlNormalizer.INTERNAL_HOME_URL &&
        (port.navigationGeneration != beforeNavGen || port.currentUrl != beforeUrl)
      if (navigated) {
        return ActionStepOutcome.Succeeded(
          resolvedSelector = match.matchedSelectorValue,
          reidentificationOutcome = match.outcome,
          usedFallbackSelector = match.usedFallbackSelector,
          message = "${action.actionType.displayName} triggered page navigation.",
        )
      }
      return ActionStepOutcome.Failed(
        failure = AutomationFailure(
          category = AutomationFailureCategory.EVALUATION_FAILED,
          message = "Action evaluation returned an unreadable payload.",
          isRetryable = !outcomeUncertainOnFailure,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = match.matchedSelectorValue,
          reidentificationOutcome = match.outcome.name,
        ),
        outcomeUncertain = outcomeUncertainOnFailure,
        isConsequentialAction = isConsequentialAction,
      )
    }

    return mapActionJsonToOutcome(
      action = action,
      match = match,
      context = context,
      json = json,
      outcomeUncertainOnFailure = outcomeUncertainOnFailure,
      isConsequentialAction = isConsequentialAction,
      onDiagnostic = onDiagnostic,
    )
  }

  private suspend fun mapSubframeActionResult(
    action: RecordedActionRecord,
    match: ResolvedTargetMatch,
    context: AutomationContext,
    subRes: AppResult<JSONObject>,
    outcomeUncertainOnFailure: Boolean = false,
    isConsequentialAction: Boolean = false,
    onDiagnostic: (suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit)? = null,
  ): ActionStepOutcome {
    if (subRes is AppResult.Failure) {
      return ActionStepOutcome.Failed(
        failure = AutomationFailure(
          category = AutomationFailureCategory.EVALUATION_FAILED,
          message = AutomationResultSerializer.sanitizeSafeMessage(subRes.error.message),
          isRetryable = !outcomeUncertainOnFailure,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = match.matchedSelectorValue,
          reidentificationOutcome = match.outcome.name,
        ),
        outcomeUncertain = outcomeUncertainOnFailure,
        isConsequentialAction = isConsequentialAction,
      )
    }
    return mapActionJsonToOutcome(
      action = action,
      match = match,
      context = context,
      json = (subRes as AppResult.Success).value,
      outcomeUncertainOnFailure = outcomeUncertainOnFailure,
      isConsequentialAction = isConsequentialAction,
      onDiagnostic = onDiagnostic,
    )
  }

  private suspend fun mapActionJsonToOutcome(
    action: RecordedActionRecord,
    match: ResolvedTargetMatch,
    context: AutomationContext,
    json: JSONObject,
    outcomeUncertainOnFailure: Boolean = false,
    isConsequentialAction: Boolean = false,
    onDiagnostic: (suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit)? = null,
  ): ActionStepOutcome {
    if (json.optBoolean("ok", false)) {
      return ActionStepOutcome.Succeeded(
        resolvedSelector = match.matchedSelectorValue,
        reidentificationOutcome = match.outcome,
        usedFallbackSelector = match.usedFallbackSelector,
        message = AutomationResultSerializer.sanitizeSafeMessage(
          json.optString("message", "${action.actionType.displayName} succeeded.")
        ),
      )
    }

    val categoryName = json.optString("errorCategory", AutomationFailureCategory.ACTION_EXECUTION_FAILED.name)
    val category = AutomationFailureCategory.entries.firstOrNull { it.name == categoryName }
      ?: AutomationFailureCategory.ACTION_EXECUTION_FAILED
    if (category == AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED) {
      val sensCat = json.optString("sensitiveCategory", SensitiveFieldCategory.GENERIC_SENSITIVE.name)
      onDiagnostic?.invoke(
        AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
        AutomationDiagnosticSeverity.WARNING,
        "SENSITIVE_FIELD_BLOCKED | executionId=${context.executionId} | step=${action.sequenceNumber} | category=$sensCat",
      )
    }
    return ActionStepOutcome.Failed(
      failure = AutomationFailure(
        category = category,
        message = AutomationResultSerializer.sanitizeSafeMessage(
          json.optString("message", "${action.actionType.displayName} failed.")
        ),
        isRetryable = category.isRetryableByDefault() && !outcomeUncertainOnFailure,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        resolvedSelector = match.matchedSelectorValue,
        reidentificationOutcome = match.outcome.name,
      ),
      outcomeUncertain = outcomeUncertainOnFailure,
      isConsequentialAction = isConsequentialAction,
    )
  }

  private fun buildFallbackFingerprint(
    match: ResolvedTargetMatch,
    semantic: TargetSemanticMetadata,
  ): String = listOf(
    match.framePath.joinToString("/"),
    match.tagName.lowercase(),
    semantic.inputType.lowercase(),
    semantic.ariaRole.lowercase(),
    semantic.elementId.orEmpty(),
    semantic.nameAttribute.orEmpty(),
    semantic.destinationUrl.orEmpty().substringBefore('?').substringBefore('#'),
    semantic.formActionUrl.orEmpty().substringBefore('?').substringBefore('#'),
    match.accessibleName.take(60),
  ).joinToString("|")

  private fun parseBridgeJson(raw: String?): JSONObject? {
    if (raw.isNullOrBlank() || raw == "null") return null
    val unwrapped = runCatching {
      val trimmed = raw.trim()
      if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
        JSONObject("{\"v\":$trimmed}").getString("v")
      } else {
        trimmed
      }
    }.getOrNull() ?: return null
    return runCatching { JSONObject(unwrapped) }.getOrNull()
  }

  private fun parseCandidates(json: JSONObject, selectorValue: String): List<AmbiguousElementCandidate> {
    val arr = json.optJSONArray("candidates") ?: return emptyList()
    return buildList {
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val b = obj.optJSONObject("bounds")
        add(
          AmbiguousElementCandidate(
            index = obj.optInt("index", i),
            tagName = obj.optString("tagName", "element"),
            elementCategory = obj.optString("category", "OTHER"),
            accessibleName = obj.optString("accessibleName", ""),
            textPreview = obj.optString("textPreview", ""),
            selector = selectorValue,
            elementId = obj.optString("elementId", "").takeIf { it.isNotBlank() && it != "null" },
            isVisible = obj.optBoolean("visible", true),
            isEnabled = obj.optBoolean("enabled", true),
            bounds = b?.let {
              ElementBounds(
                left = it.optDouble("x", 0.0).toFloat(),
                top = it.optDouble("y", 0.0).toFloat(),
                width = it.optDouble("width", 0.0).toFloat(),
                height = it.optDouble("height", 0.0).toFloat(),
              )
            },
          )
        )
      }
    }
  }

  private fun parseWaitCondition(notes: String?): WaitConditionMode {
    val upper = notes.orEmpty().uppercase()
    return when {
      upper.contains("ENABLED") -> WaitConditionMode.ENABLED
      upper.contains("EXISTS") -> WaitConditionMode.EXISTS
      else -> WaitConditionMode.VISIBLE
    }
  }

  private fun isCategoryCompatible(expected: String, actual: String): Boolean {
    if (expected.isBlank() || expected == ElementCategory.OTHER.name || actual == ElementCategory.OTHER.name) return true
    if (actual == expected) return true
    val textLike = setOf(
      ElementCategory.TEXT_INPUT.name,
      ElementCategory.SEARCH_INPUT.name,
      ElementCategory.EMAIL_INPUT.name,
      ElementCategory.NUMBER_INPUT.name,
      ElementCategory.TEXTAREA.name,
    )
    if (expected in textLike && actual in textLike) return true
    val clickable = setOf(
      ElementCategory.BUTTON.name,
      ElementCategory.LINK.name,
      ElementCategory.ARIA_INTERACTIVE.name,
      ElementCategory.IMAGE.name,
      ElementCategory.OTHER.name,
    )
    if (expected in clickable && actual in clickable) return true
    return false
  }

  private sealed interface TemplateResolutionResult {
    data class Resolved(val value: String) : TemplateResolutionResult
    data class Failed(val outcome: ActionStepOutcome.Failed) : TemplateResolutionResult
  }

  private suspend fun resolveTemplateIfNeeded(
    rawValue: String,
    action: RecordedActionRecord,
    match: ResolvedTargetMatch,
    context: AutomationContext,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): TemplateResolutionResult {
    if (!VariableResolver.containsTemplateReference(rawValue)) {
      return TemplateResolutionResult.Resolved(rawValue)
    }
    val vm = variableManager ?: return TemplateResolutionResult.Failed(
      ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.VARIABLE_NOT_FOUND,
          message = "Variable Manager is unavailable to resolve template references in step #${action.sequenceNumber}.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          resolvedSelector = match.matchedSelectorValue,
          reidentificationOutcome = match.outcome.name,
        )
      )
    )

    return when (val interpolated = vm.interpolateTemplate(rawValue, executionId = context.executionId, profileId = context.profileId)) {
      is VariableResult.Failure -> {
        val category = when (interpolated.code) {
          VariableErrorCode.VARIABLE_NOT_FOUND -> AutomationFailureCategory.VARIABLE_NOT_FOUND
          VariableErrorCode.VARIABLE_TYPE_MISMATCH,
          VariableErrorCode.INVALID_PATH,
          VariableErrorCode.INDEX_OUT_OF_BOUNDS,
          VariableErrorCode.INVALID_JSON_VALUE,
          -> AutomationFailureCategory.VARIABLE_TYPE_MISMATCH
          VariableErrorCode.SENSITIVE_VALUE_REJECTED -> AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED
          else -> AutomationFailureCategory.VALIDATION_ERROR
        }
        onDiagnostic(
          AutomationDiagnosticEventType.ACTION_FAILED,
          AutomationDiagnosticSeverity.ERROR,
          "[VARIABLE_INTERPOLATION_FAILED] Step #${action.sequenceNumber} [${interpolated.code.name}]: ${interpolated.message}",
        )
        TemplateResolutionResult.Failed(
          ActionStepOutcome.Failed(
            AutomationFailure(
              category = category,
              message = interpolated.message,
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
              resolvedSelector = match.matchedSelectorValue,
              reidentificationOutcome = match.outcome.name,
            )
          )
        )
      }
      is VariableResult.Success -> {
        val safety = ExtractionSanitizer.checkValueSafety(interpolated.value)
        if (safety.isSensitive) {
          onDiagnostic(
            AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
            AutomationDiagnosticSeverity.WARNING,
            "SENSITIVE_FIELD_BLOCKED | executionId=${context.executionId} | step=${action.sequenceNumber} | resolved variable value blocked",
          )
          return TemplateResolutionResult.Failed(
            ActionStepOutcome.Failed(
              AutomationFailure(
                category = AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
                message = safety.reason ?: "Resolved variable value violates sensitive-data policy.",
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
                resolvedSelector = match.matchedSelectorValue,
                reidentificationOutcome = match.outcome.name,
              )
            )
          )
        }
        onDiagnostic(
          AutomationDiagnosticEventType.TARGET_RESOLVED,
          AutomationDiagnosticSeverity.INFO,
          "[VARIABLE_INTERPOLATED] Resolved template variable(s) for step #${action.sequenceNumber} (outputLength=${interpolated.value.length}).",
        )
        TemplateResolutionResult.Resolved(interpolated.value)
      }
    }
  }

  private suspend fun executeExtractData(
    action: RecordedActionRecord,
    context: AutomationContext,
    port: AutomationWebViewPort,
    config: AutomationExecutionConfig,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome {
    val engine = dataExtractionEngine
    val repo = extractionRepository
    if (engine == null || repo == null) {
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.UNSUPPORTED_ACTION,
          message = "Data Extraction Engine is not configured for this execution.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    val definitionId = action.payload.extractionDefinitionId?.trim()
    if (definitionId.isNullOrBlank()) {
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = "EXTRACT_DATA step #${action.sequenceNumber} is missing an extraction definition ID.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    val definition = repo.getDefinition(definitionId)
      ?: return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.EXTRACTION_FAILED,
          message = "Extraction definition ($definitionId) was not found.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )

    if (!definition.profileId.isNullOrBlank() && definition.profileId != context.profileId) {
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.OWNERSHIP_MISMATCH,
          message = "Extraction definition '${definition.name}' belongs to a different profile (${definition.profileId}).",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    val effectivePolicy = action.payload.extractionFailurePolicy
      ?.let { policyName -> ExtractionFailurePolicy.entries.firstOrNull { it.name == policyName } }
      ?: definition.failurePolicy

    onDiagnostic(
      AutomationDiagnosticEventType.TARGET_RESOLVED,
      AutomationDiagnosticSeverity.INFO,
      "[EXTRACTION_STARTED] Extracting '${definition.name}' (collection=${definition.isCollection}, fields=${definition.fields.size}, policy=${effectivePolicy.name}).",
    )

    val beforeNavGen = port.navigationGeneration
    val beforeUrl = RecorderSensitiveDataGuard.sanitizeUrl(port.currentUrl)
    val extractionTimeout = (config.timeoutPolicy.elementResolutionMillis + 15_000L).coerceIn(5_000L, 60_000L)

    val runResult = engine.executeExtraction(
      definition = definition,
      port = port,
      profileId = context.profileId,
      tabId = context.tabId,
      executionId = context.executionId,
      config = ExtractionExecutionConfig(timeoutMillis = extractionTimeout),
    )

    if (port.isDestroyed) {
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.WEBVIEW_DESTROYED,
          message = "Bound WebView was destroyed during data extraction.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    if (port.profileId != context.profileId || port.tabId != context.tabId) {
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.OWNERSHIP_MISMATCH,
          message = "Active profile or tab changed during data extraction.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    val afterUrl = RecorderSensitiveDataGuard.sanitizeUrl(port.currentUrl)
    if (port.currentUrl == UrlNormalizer.INTERNAL_HOME_URL || port.currentUrl.isBlank()) {
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.NAVIGATION_UNEXPECTED,
          message = "Browser navigated to Start Page during data extraction.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }
    if (port.navigationGeneration != beforeNavGen || afterUrl != beforeUrl) {
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.NAVIGATION_UNEXPECTED,
          message = "Page navigated during extraction; refusing stale or incomplete extraction results.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    repo.saveRunResult(runResult)

    val securityError = runResult.fieldErrors.firstOrNull {
      it.code == ExtractionErrorCode.CAPTCHA_OR_ANTIBOT_DETECTED
    }
    if (securityError != null) {
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.SECURITY_RESTRICTION,
          message = securityError.message,
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    val sensitiveError = runResult.fieldErrors.firstOrNull {
      it.code == ExtractionErrorCode.SENSITIVE_DATA_BLOCKED ||
        it.code == ExtractionErrorCode.DISALLOWED_ATTRIBUTE_OR_PROPERTY ||
        it.code == ExtractionErrorCode.DISALLOWED_HTML_METADATA_KEY
    }
    if (sensitiveError != null) {
      onDiagnostic(
        AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
        AutomationDiagnosticSeverity.WARNING,
        "SENSITIVE_FIELD_BLOCKED | executionId=${context.executionId} | step=${action.sequenceNumber} | extraction=${sensitiveError.fieldName}",
      )
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
          message = sensitiveError.message,
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    val requiredFieldNames = definition.fields.filter { it.isRequired }.map { it.fieldName }.toSet()
    val requiredFieldFailed = runResult.fieldErrors.any { it.fieldName in requiredFieldNames }

    if (runResult.status == ExtractionRunStatus.CANCELLED) {
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.USER_CANCELLED,
          message = "Extraction '${definition.name}' was cancelled.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    if (runResult.status == ExtractionRunStatus.FAILED || requiredFieldFailed) {
      val firstTimeout = runResult.fieldErrors.firstOrNull { it.code == ExtractionErrorCode.TIMEOUT }
      val summary = runResult.fieldErrors.firstOrNull()?.message
        ?: runResult.warnings.firstOrNull()?.message
        ?: "Data extraction '${definition.name}' failed."
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = if (firstTimeout != null) AutomationFailureCategory.TIMEOUT else AutomationFailureCategory.EXTRACTION_FAILED,
          message = summary,
          isRetryable = firstTimeout != null,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    if (runResult.status == ExtractionRunStatus.PARTIALLY_COMPLETED &&
      effectivePolicy == ExtractionFailurePolicy.FAIL_EXECUTION
    ) {
      val summary = runResult.fieldErrors.joinToString("; ") { "${it.fieldName}: ${it.message}" }
        .ifBlank { runResult.warnings.joinToString("; ") { it.message } }
        .ifBlank { "Partial extraction treated as failure by FAIL_EXECUTION policy." }
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.EXTRACTION_FAILED,
          message = summary,
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    val outputVariable = action.payload.extractionOutputVariable?.trim()?.takeIf { it.isNotBlank() }
      ?: definition.outputVariableName.trim().takeIf { it.isNotBlank() }

    if (outputVariable != null && variableManager != null) {
      when (
        val stored = variableManager.setExecutionVariable(
          executionId = context.executionId,
          profileId = context.profileId,
          name = outputVariable,
          valueJson = runResult.structuredDataJson,
          scope = VariableScope.EXTRACTION_RESULT,
          source = "extraction:${definition.id}",
          description = "Extracted ${runResult.recordCount} record(s) from ${definition.name}",
        )
      ) {
        is VariableResult.Failure -> {
          val category = if (stored.code == VariableErrorCode.SENSITIVE_VALUE_REJECTED) {
            onDiagnostic(
              AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
              AutomationDiagnosticSeverity.WARNING,
              "SENSITIVE_FIELD_BLOCKED | executionId=${context.executionId} | step=${action.sequenceNumber} | var=$outputVariable",
            )
            AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED
          } else {
            AutomationFailureCategory.EXTRACTION_FAILED
          }
          return ActionStepOutcome.Failed(
            AutomationFailure(
              category = category,
              message = stored.message,
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
        is VariableResult.Success -> {
          onDiagnostic(
            AutomationDiagnosticEventType.VALIDATION_COMPLETED,
            AutomationDiagnosticSeverity.INFO,
            "[VARIABLE_SET] Stored '${outputVariable}' (${stored.value.dataType.name}) in execution scope (${context.executionId}).",
          )
        }
      }
    }

    val warningMessages = runResult.warnings.map { it.message }
    if (runResult.status == ExtractionRunStatus.PARTIALLY_COMPLETED) {
      onDiagnostic(
        AutomationDiagnosticEventType.VALIDATION_COMPLETED,
        AutomationDiagnosticSeverity.WARNING,
        "[EXTRACTION_PARTIAL] '${definition.name}' completed with ${runResult.recordCount} record(s) and ${runResult.fieldErrors.size} optional field error(s).",
      )
    }

    val summaryMsg = buildString {
      append("Extracted ${runResult.recordCount} record(s) for '${definition.name}'")
      if (runResult.isPartialResult) append(" (partial)")
      if (outputVariable != null) append(" -> {{$outputVariable}}")
    }
    return ActionStepOutcome.Succeeded(
      resolvedSelector = definition.collectionConfig?.itemContainerSelector?.value ?: definition.fields.firstOrNull()?.targetSelector?.value,
      reidentificationOutcome = null,
      message = summaryMsg,
      extractedRecordCount = runResult.recordCount,
      extractionOutputVariable = outputVariable,
      extractionWarnings = warningMessages,
    )
  }

  suspend fun evaluateInlineCondition(
    action: RecordedActionRecord,
    context: AutomationContext,
    port: AutomationWebViewPort,
    actionResultsSnapshot: List<AutomationActionResult>,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome = executeConditionEvaluation(
    action = action,
    context = context,
    port = port,
    actionResultsSnapshot = actionResultsSnapshot,
    onDiagnostic = onDiagnostic,
  )

  private suspend fun executeConditionEvaluation(
    action: RecordedActionRecord,
    context: AutomationContext,
    port: AutomationWebViewPort,
    actionResultsSnapshot: List<AutomationActionResult>,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome {
    val exprJson = action.payload.conditionExpressionJson.orEmpty()
    val effectiveEngine = conditionEngine ?: ConditionEngine(variableManager = variableManager)

    val summaryPreview = action.payload.conditionSummary?.takeIf { it.isNotBlank() } ?: action.description
    onDiagnostic(
      AutomationDiagnosticEventType.CONDITION_EVALUATION_STARTED,
      AutomationDiagnosticSeverity.INFO,
      "Evaluating ${action.actionType.name} at step #${action.sequenceNumber}: $summaryPreview",
    )

    val priorSnapshots = actionResultsSnapshot
      .filter {
        it.sequenceNumber < action.sequenceNumber &&
          (it.status == ActionExecutionStatus.SUCCEEDED || it.status == ActionExecutionStatus.FAILED)
      }
      .map { res ->
        ActionResultSnapshot(
          sequenceNumber = res.sequenceNumber,
          actionType = res.actionType,
          status = res.status.name,
          errorCategory = res.errorCategory?.name,
          extractedRecordCount = res.extractedRecordCount,
          reidentificationOutcome = res.reidentificationOutcome,
        )
      }
    val snapshotsBySeq = priorSnapshots.associateBy { it.sequenceNumber }
    val latestCompleted = priorSnapshots.lastOrNull()

    val liveProbe = liveConditionProbeFactory?.invoke(port, context)
      ?: RuntimeLiveConditionProbe(
        port = port,
        jsBridge = jsBridge,
        expectedProfileId = context.profileId,
        expectedTabId = context.tabId,
        connectivityProvider = connectivityStatusProvider,
        ocrTextRecognizer = ocrTextRecognizer,
        referenceBitmapLoader = referenceBitmapLoader,
        activeProfileInfoProvider = activeProfileInfoProvider,
      )

    val (parsedDef, outcome) = effectiveEngine.evaluateJson(
      conditionJson = exprJson,
      executionId = context.executionId,
      profileId = context.profileId,
      actionResultsBySequence = snapshotsBySeq,
      latestActionResult = latestCompleted,
      liveProbe = liveProbe,
    )

    return when (outcome) {
      is ConditionEvaluationOutcome.Succeeded -> {
        onDiagnostic(
          AutomationDiagnosticEventType.CONDITION_EVALUATION_COMPLETED,
          AutomationDiagnosticSeverity.INFO,
          "Step #${action.sequenceNumber} condition=${outcome.conditionResultLabel} (${outcome.evaluationDurationMillis}ms): ${outcome.summary}",
        )
        ActionStepOutcome.Succeeded(
          resolvedSelector = null,
          reidentificationOutcome = null,
          message = "Condition ${outcome.conditionResultLabel}: ${outcome.summary}",
          conditionResult = outcome.result,
          conditionSummary = outcome.summary,
        )
      }

      is ConditionEvaluationOutcome.Failed -> {
        onDiagnostic(
          AutomationDiagnosticEventType.CONDITION_EVALUATION_FAILED,
          AutomationDiagnosticSeverity.ERROR,
          "Step #${action.sequenceNumber} condition evaluation failed [${outcome.errorCode.name}]: ${outcome.message}",
        )
        val failureCategory = when (outcome.errorCode) {
          ConditionErrorCode.SENSITIVE_DATA_BLOCKED -> AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED
          ConditionErrorCode.VARIABLE_NOT_FOUND,
          ConditionErrorCode.INDEX_OUT_OF_BOUNDS,
          -> AutomationFailureCategory.VARIABLE_NOT_FOUND
          ConditionErrorCode.TYPE_MISMATCH,
          ConditionErrorCode.MALFORMED_NUMBER,
          ConditionErrorCode.MALFORMED_DATE_TIME,
          -> AutomationFailureCategory.VARIABLE_TYPE_MISMATCH
          else -> AutomationFailureCategory.CONDITION_EVALUATION_FAILED
        }
        val configuredPolicy = parsedDef?.errorPolicy
          ?: ConditionErrorPolicy.entries.firstOrNull { it.name == action.payload.conditionErrorPolicy }
          ?: ConditionErrorPolicy.FAIL_EXECUTION

        if (configuredPolicy == ConditionErrorPolicy.SKIP_CONDITIONAL_BLOCK &&
          outcome.errorCode != ConditionErrorCode.SENSITIVE_DATA_BLOCKED
        ) {
          onDiagnostic(
            AutomationDiagnosticEventType.CONDITIONAL_BRANCH_SKIPPED,
            AutomationDiagnosticSeverity.WARNING,
            "Step #${action.sequenceNumber} failed [${outcome.errorCode.name}]; skipping conditional block per SKIP_CONDITIONAL_BLOCK policy.",
          )
          return ActionStepOutcome.Succeeded(
            resolvedSelector = null,
            reidentificationOutcome = null,
            message = "Skipped conditional block due to error [${outcome.errorCode.name}]: ${outcome.message}",
            conditionResult = false,
            conditionSummary = outcome.message,
            conditionSkippedBlockByPolicy = true,
          )
        }

        ActionStepOutcome.Failed(
          AutomationFailure(
            category = failureCategory,
            message = outcome.message,
            isRetryable = false,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }
    }
  }

  private suspend fun executeVariableOperation(
    action: RecordedActionRecord,
    context: AutomationContext,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome {
    val vm = variableManager ?: return ActionStepOutcome.Failed(
      AutomationFailure(
        category = AutomationFailureCategory.UNSUPPORTED_ACTION,
        message = "Variable Manager is unavailable for SET_VARIABLE step #${action.sequenceNumber}.",
        isRetryable = false,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
      )
    )

    val rawOp = action.payload.variableOperationJson.orEmpty()
    val parsed = WorkflowSerializer.deserializeVariableOperation(rawOp)
    if (parsed is AppResult.Failure) {
      val isSensitive = parsed.error.message.contains("sensitive", ignoreCase = true)
      if (isSensitive) {
        onDiagnostic(
          AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
          AutomationDiagnosticSeverity.WARNING,
          "SENSITIVE_FIELD_BLOCKED | executionId=${context.executionId} | step=${action.sequenceNumber}",
        )
      }
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = if (isSensitive) AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED else AutomationFailureCategory.VALIDATION_ERROR,
          message = "Invalid SET_VARIABLE payload in step #${action.sequenceNumber}: ${parsed.error.message}",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }
    val op = (parsed as AppResult.Success).value
    val nameSafety = ExtractionSanitizer.checkValueSafety(null, op.variableName)
    if (nameSafety.isSensitive) {
      onDiagnostic(
        AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
        AutomationDiagnosticSeverity.WARNING,
        "SENSITIVE_FIELD_BLOCKED | executionId=${context.executionId} | step=${action.sequenceNumber} | var=${op.variableName}",
      )
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
          message = nameSafety.reason ?: "Variable name '${op.variableName}' is blocked by sensitive-data policy.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    val strictJson = Json { isLenient = false }
    val normalizedJson: String = when (op.operation) {
      WorkflowVariableOperationType.SET -> {
        val interpolated = if (VariableResolver.containsTemplateReference(op.valueExpression)) {
          when (val interp = vm.interpolateTemplate(op.valueExpression, context.executionId, context.profileId)) {
            is VariableResult.Failure -> {
              val category = when (interp.code) {
                VariableErrorCode.VARIABLE_NOT_FOUND, VariableErrorCode.INDEX_OUT_OF_BOUNDS -> AutomationFailureCategory.VARIABLE_NOT_FOUND
                VariableErrorCode.SENSITIVE_VALUE_REJECTED -> AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED
                else -> AutomationFailureCategory.VARIABLE_TYPE_MISMATCH
              }
              return ActionStepOutcome.Failed(
                AutomationFailure(
                  category = category,
                  message = interp.message,
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            is VariableResult.Success -> interp.value
          }
        } else {
          op.valueExpression
        }

        val valueSafety = ExtractionSanitizer.checkValueSafety(interpolated, op.variableName)
        if (valueSafety.isSensitive || WorkflowSerializer.containsProhibitedSecrets(interpolated)) {
          onDiagnostic(
            AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
            AutomationDiagnosticSeverity.WARNING,
            "SENSITIVE_FIELD_BLOCKED | executionId=${context.executionId} | step=${action.sequenceNumber} | var=${op.variableName}",
          )
          return ActionStepOutcome.Failed(
            AutomationFailure(
              category = AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
              message = valueSafety.reason ?: "Variable value rejected by sensitive-data policy.",
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }

        when (op.dataType) {
          VariableDataType.NUMBER -> {
            val trimmedNum = interpolated.trim()
            if (!WorkflowGraphValidator.isValidBoundedBigDecimal(trimmedNum)) {
              return ActionStepOutcome.Failed(
                AutomationFailure(
                  category = AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
                  message = "Variable '${op.variableName}' expected a valid bounded number but got '$interpolated'.",
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            BigDecimal(trimmedNum).stripTrailingZeros().toPlainString()
          }
          VariableDataType.BOOLEAN -> {
            val trimmed = interpolated.trim().lowercase()
            when (trimmed) {
              "true", "false" -> trimmed
              else -> return ActionStepOutcome.Failed(
                AutomationFailure(
                  category = AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
                  message = "Variable '${op.variableName}' expected boolean (true/false) but got '$interpolated'.",
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
          }
          VariableDataType.NULL -> {
            val trimmed = interpolated.trim()
            if (trimmed.isNotEmpty() && !trimmed.equals("null", ignoreCase = true)) {
              return ActionStepOutcome.Failed(
                AutomationFailure(
                  category = AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
                  message = "Variable '${op.variableName}' expected null but got '$interpolated'.",
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            "null"
          }
          VariableDataType.OBJECT, VariableDataType.ARRAY -> {
            val parsedElem = runCatching { strictJson.parseToJsonElement(interpolated.trim()) }.getOrNull()
              ?: return ActionStepOutcome.Failed(
                AutomationFailure(
                  category = AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
                  message = "Variable '${op.variableName}' expected valid JSON ${op.dataType.displayName}.",
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            val shapeMatches = (op.dataType == VariableDataType.OBJECT && parsedElem is JsonObject) ||
              (op.dataType == VariableDataType.ARRAY && parsedElem is JsonArray)
            if (!shapeMatches) {
              return ActionStepOutcome.Failed(
                AutomationFailure(
                  category = AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
                  message = "Variable '${op.variableName}' expected ${op.dataType.displayName} JSON structure.",
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            WorkflowGraphValidator.inspectJsonElementSensitive(parsedElem, op.variableName)?.let { sensitiveReason ->
              onDiagnostic(
                AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
                AutomationDiagnosticSeverity.WARNING,
                "SENSITIVE_FIELD_BLOCKED | executionId=${context.executionId} | step=${action.sequenceNumber} | var=${op.variableName}",
              )
              return ActionStepOutcome.Failed(
                AutomationFailure(
                  category = AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
                  message = sensitiveReason,
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            strictJson.encodeToString(JsonElement.serializer(), parsedElem)
          }
          VariableDataType.STRING -> {
            strictJson.encodeToString(JsonElement.serializer(), JsonPrimitive(interpolated))
          }
        }
      }

      WorkflowVariableOperationType.INCREMENT -> {
        val rawDelta = op.incrementBy.trim()
        if (!WorkflowGraphValidator.isValidBoundedBigDecimal(rawDelta)) {
          return ActionStepOutcome.Failed(
            AutomationFailure(
              category = AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
              message = "Invalid or out-of-bounds numeric increment '${op.incrementBy}' for variable '${op.variableName}'.",
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
        val delta = BigDecimal(rawDelta)
        val currentBd = when (val existing = vm.readVariable(op.variableName, context.executionId, context.profileId)) {
          is VariableResult.Success -> {
            if (existing.value.dataType != VariableDataType.NUMBER) {
              return ActionStepOutcome.Failed(
                AutomationFailure(
                  category = AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
                  message = "Cannot increment variable '${op.variableName}' of type ${existing.value.dataType.displayName}; expected Number.",
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            val el = runCatching { strictJson.parseToJsonElement(existing.value.valueJson) }.getOrNull()
            val rawNum = (el as? JsonPrimitive)?.takeIf { !it.isString }?.content?.trim()
            if (rawNum == null || !WorkflowGraphValidator.isValidBoundedBigDecimal(rawNum)) {
              return ActionStepOutcome.Failed(
                AutomationFailure(
                  category = AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
                  message = "Cannot increment non-numeric variable '${op.variableName}'.",
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            BigDecimal(rawNum)
          }
          is VariableResult.Failure -> {
            val cat = if (existing.code == VariableErrorCode.VARIABLE_NOT_FOUND) {
              AutomationFailureCategory.VARIABLE_NOT_FOUND
            } else {
              AutomationFailureCategory.VARIABLE_TYPE_MISMATCH
            }
            return ActionStepOutcome.Failed(
              AutomationFailure(
                category = cat,
                message = existing.message,
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
        }
        val nextBd = currentBd.add(delta)
        if (nextBd.abs() > WorkflowGraphValidator.MAX_SAFE_NUMERIC_MAGNITUDE ||
          nextBd.stripTrailingZeros().scale() > WorkflowGraphValidator.MAX_SAFE_NUMERIC_SCALE
        ) {
          return ActionStepOutcome.Failed(
            AutomationFailure(
              category = AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
              message = "Numeric overflow incrementing variable '${op.variableName}' beyond safe numeric limit.",
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
        nextBd.stripTrailingZeros().toPlainString()
      }

      WorkflowVariableOperationType.COPY -> {
        ConditionOperandResolver.checkPathSafety(op.sourceVariablePath)?.let { pathErr ->
          return ActionStepOutcome.Failed(
            AutomationFailure(
              category = AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
              message = pathErr.message,
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
        when (val resolved = vm.resolvePath(op.sourceVariablePath, context.executionId, context.profileId)) {
          is VariableResult.Failure -> {
            val cat = when (resolved.code) {
              VariableErrorCode.SENSITIVE_VALUE_REJECTED -> AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED
              VariableErrorCode.VARIABLE_TYPE_MISMATCH, VariableErrorCode.INVALID_JSON_VALUE -> AutomationFailureCategory.VARIABLE_TYPE_MISMATCH
              else -> AutomationFailureCategory.VARIABLE_NOT_FOUND
            }
            return ActionStepOutcome.Failed(
              AutomationFailure(
                category = cat,
                message = resolved.message,
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
          is VariableResult.Success -> {
            WorkflowGraphValidator.inspectJsonElementSensitive(resolved.value, op.variableName)?.let { sensitiveReason ->
              return ActionStepOutcome.Failed(
                AutomationFailure(
                  category = AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
                  message = sensitiveReason,
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            val serialized = strictJson.encodeToString(JsonElement.serializer(), resolved.value)
            val valSafety = ExtractionSanitizer.checkValueSafety(serialized, op.variableName)
            if (valSafety.isSensitive || WorkflowSerializer.containsProhibitedSecrets(serialized)) {
              return ActionStepOutcome.Failed(
                AutomationFailure(
                  category = AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
                  message = valSafety.reason ?: "Copied variable value rejected by sensitive-data policy.",
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            if (resolved.value is JsonNull) "null" else serialized
          }
        }
      }
    }

    return when (
      val saved = vm.setExecutionVariable(
        executionId = context.executionId,
        profileId = context.profileId,
        name = op.variableName,
        valueJson = normalizedJson,
        scope = VariableScope.EXECUTION,
        source = "workflow_variable:${action.id}",
        description = action.description.take(180),
      )
    ) {
      is VariableResult.Failure -> {
        val cat = if (saved.code == VariableErrorCode.SENSITIVE_VALUE_REJECTED) {
          AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED
        } else {
          AutomationFailureCategory.VALIDATION_ERROR
        }
        ActionStepOutcome.Failed(
          AutomationFailure(
            category = cat,
            message = saved.message,
            isRetryable = false,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }
      is VariableResult.Success -> {
        onDiagnostic(
          AutomationDiagnosticEventType.VALIDATION_COMPLETED,
          AutomationDiagnosticSeverity.INFO,
          "[VARIABLE_SET] Updated '${saved.value.name}' (${saved.value.dataType.name}) via ${op.operation.name} in execution ${context.executionId}.",
        )
        ActionStepOutcome.Succeeded(
          resolvedSelector = null,
          reidentificationOutcome = null,
          message = "Set variable '${saved.value.name}' (${saved.value.dataType.name}).",
        )
      }
    }
  }

  private fun JSONObject.optNullableString(key: String): String? =
    if (isNull(key)) null else optString(key, "").takeIf { it.isNotBlank() && it != "null" }

  private fun JSONObject.optNonNullString(key: String, fallback: String = ""): String =
    if (isNull(key)) fallback else optString(key, fallback).takeIf { it != "null" } ?: fallback
}
