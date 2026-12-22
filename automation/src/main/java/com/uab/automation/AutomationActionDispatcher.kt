package com.uab.automation

import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

sealed interface DispatchStepResult {
  data class Completed(
    val actionResult: AutomationActionResult,
    val succeeded: Boolean,
    val failure: AutomationFailure? = null,
    val extractedRecordCount: Int = 0,
    val extractionOutputVariable: String? = null,
    val extractionWarnings: List<String> = emptyList(),
    val conditionResult: Boolean? = null,
    val conditionSummary: String? = null,
    val conditionSkippedBlockByPolicy: Boolean = false,
  ) : DispatchStepResult

  data class NeedsUserPrompt(
    val prompt: UserConfirmationPrompt,
    val retryCountSoFar: Int,
  ) : DispatchStepResult

  /**
   * Returned when a safe, non-consequential action failed and its configured recovery policy is SKIP.
   */
  data class SkippedByRecovery(
    val actionResult: AutomationActionResult,
    val failure: AutomationFailure,
    val recoveryReason: String,
  ) : DispatchStepResult

  /**
   * Returned when an action failed and its configured recovery policy is PAUSE_FOR_USER.
   */
  data class PauseForUserRecovery(
    val failure: AutomationFailure,
    val retryCountSoFar: Int,
    val recoveryReason: String,
  ) : DispatchStepResult
}

/**
 * Dispatches a single recorded action with:
 * - Pre-attempt ownership validation.
 * - Timeout enforcement from AutomationTimeoutPolicy / AdvancedWaitConfig.
 * - Bounded exponential-backoff retries governed by AutomationRecoveryEngine (safe repeatable actions only).
 * - Fresh target re-resolution before retry and navigation/stale-target detection.
 * - Configurable STOP / SKIP (safe-only) / PAUSE_FOR_USER recovery policies.
 * - Cancellation awareness and zero silent swallowing of failures.
 */
class AutomationActionDispatcher(
  private val executor: AutomationActionExecutor,
  private val safetyGuard: AutomationSafetyGuard,
  private val recoveryEngine: AutomationRecoveryEngine = AutomationRecoveryEngine(safetyGuard),
) {
  suspend fun dispatch(
    action: RecordedActionRecord,
    context: AutomationContext,
    portProvider: () -> AutomationWebViewPort?,
    activeProfileProvider: () -> String,
    activeTabProvider: () -> String?,
    config: AutomationExecutionConfig,
    selectedCandidateIndex: Int? = null,
    confirmationGrant: ConfirmationGrant? = null,
    startingRetryCount: Int = 0,
    actionResultsSnapshot: List<AutomationActionResult> = emptyList(),
    securityReviewGrant: ConfirmationGrant? = null,
    onStateWaiting: suspend (Boolean) -> Unit,
    onAutoWaitStatus: suspend (Boolean, String?) -> Unit = { waiting, _ -> onStateWaiting(waiting) },
    onRetryAttempt: suspend (attempt: Int, maxRetries: Int) -> Unit = { _, _ -> },
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): DispatchStepResult {
    val startedAt = System.currentTimeMillis()
    val resultId = "${context.executionId}_${action.sequenceNumber}_${action.id}"
    var retryCount = startingRetryCount
    var effectiveCandidateIndex = selectedCandidateIndex
    val isConsequential = action.actionType == RecordedActionType.FORM_SUBMIT ||
      confirmationGrant != null ||
      safetyGuard.assessConsequentialAction(action).requiresConfirmation

    val stepRecoveryConfig = recoveryEngine.resolveEffectiveRecoveryConfig(action, config)
    val parsedWaitConfig = if (action.actionType == RecordedActionType.WAIT_FOR_ELEMENT) {
      WaitAndRecoveryCodec.decodeWaitConfig(action.payload.waitConditionConfigJson)?.normalized()
    } else null

    val overallTimeout = when (action.actionType) {
      RecordedActionType.WAIT_FOR_ELEMENT -> {
        val waitMs = parsedWaitConfig?.timeoutMillis ?: action.payload.waitTimeoutMillis ?: config.timeoutPolicy.elementWaitMillis
        (waitMs + 2_000L).coerceIn(500L, 125_000L)
      }
      RecordedActionType.WAIT_DELAY -> {
        val delayMs = (action.payload.delayMillis ?: 1_000L).coerceIn(100L, 60_000L)
        (delayMs + 2_000L).coerceIn(1_000L, 65_000L)
      }
      RecordedActionType.EXTRACT_DATA ->
        (config.timeoutPolicy.elementResolutionMillis + 15_000L)
          .coerceIn(5_000L, 90_000L)
      else -> (
        config.timeoutPolicy.standardActionMillis +
          config.timeoutPolicy.elementResolutionMillis +
          config.timeoutPolicy.autoWaitForElementMillis
        ).coerceIn(1_000L, 90_000L)
    }

    val initialPort = portProvider()
    val stepStartNavGen = initialPort?.navigationGeneration ?: 0L

    while (true) {
      val port = portProvider()
      val ownershipFailure = safetyGuard.validateOwnership(
        context = context,
        port = port,
        currentActiveProfileId = activeProfileProvider(),
        currentActiveTabId = activeTabProvider(),
      )
      if (ownershipFailure != null) {
        val tagged = ownershipFailure.copy(
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
        return DispatchStepResult.Completed(
          actionResult = buildFailureResult(resultId, context.executionId, action, startedAt, retryCount, tagged),
          succeeded = false,
          failure = tagged,
        )
      }

      val isWaitStep = action.actionType == RecordedActionType.WAIT_FOR_ELEMENT ||
        action.actionType == RecordedActionType.WAIT_DELAY
      if (isWaitStep) {
        onStateWaiting(true)
      }

      val outcome = try {
        withTimeoutOrNull(overallTimeout) {
          executor.executeAction(
            action = action,
            context = context,
            port = port!!,
            config = config,
            selectedCandidateIndex = effectiveCandidateIndex,
            confirmationGrant = confirmationGrant,
            securityReviewGrant = securityReviewGrant,
            actionResultsSnapshot = actionResultsSnapshot,
            allowUserSuggestions = stepRecoveryConfig.failurePolicy != RecoveryFailurePolicy.SKIP,
            onAutoWaitStateChanged = onAutoWaitStatus,
            onDiagnostic = onDiagnostic,
          )
        } ?: ActionStepOutcome.Failed(
          failure = AutomationFailure(
            category = AutomationFailureCategory.TIMEOUT,
            message = "Step #${action.sequenceNumber} (${action.actionType.displayName}) timed out after ${overallTimeout}ms.",
            isRetryable = !isWaitStep && !isConsequential,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          ),
          outcomeUncertain = isConsequential,
          isConsequentialAction = isConsequential,
        )
      } catch (cancel: CancellationException) {
        throw cancel
      } finally {
        if (isWaitStep) {
          onStateWaiting(false)
        }
      }

      when (outcome) {
        is ActionStepOutcome.Succeeded -> {
          val endedAt = System.currentTimeMillis()
          val actionResult = AutomationActionResult(
            id = resultId,
            executionId = context.executionId,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
            actionType = action.actionType.name,
            actionDescription = action.description,
            status = ActionExecutionStatus.SUCCEEDED,
            startedAtMillis = startedAt,
            endedAtMillis = endedAt,
            durationMillis = (endedAt - startedAt).coerceAtLeast(0L),
            resolvedSelector = outcome.resolvedSelector,
            reidentificationOutcome = outcome.reidentificationOutcome?.name,
            retryCount = retryCount,
            errorCategory = null,
            diagnosticMessage = AutomationResultSerializer.sanitizeSafeMessage(outcome.message),
            extractedRecordCount = outcome.extractedRecordCount,
          )
          onDiagnostic(
            AutomationDiagnosticEventType.ACTION_SUCCEEDED,
            AutomationDiagnosticSeverity.INFO,
            "Step #${action.sequenceNumber} (${action.actionType.displayName}) succeeded: ${outcome.message}",
          )
          return DispatchStepResult.Completed(
            actionResult = actionResult,
            succeeded = true,
            extractedRecordCount = outcome.extractedRecordCount,
            extractionOutputVariable = outcome.extractionOutputVariable,
            extractionWarnings = outcome.extractionWarnings,
            conditionResult = outcome.conditionResult,
            conditionSummary = outcome.conditionSummary,
            conditionSkippedBlockByPolicy = outcome.conditionSkippedBlockByPolicy,
          )
        }

        is ActionStepOutcome.NeedsAmbiguousSelection -> {
          val targetLabel = outcome.originalTargetLabel.ifBlank { action.target.preferredDisplayLabel() }
          val hasUpdatableCandidate = outcome.candidates.any { it.updatedTarget != null }
          val title = if (outcome.isElementNotFoundRecovery) {
            "Element Not Found — Smart Select"
          } else {
            "Select Target Element"
          }
          val explanation = if (outcome.isElementNotFoundRecovery) {
            "Could not find \"$targetLabel\" after waiting automatically. Pick the matching live element below to continue, or approve updating the saved step so future runs find it right away."
          } else {
            "Selector \"${outcome.selectorUsed}\" matched ${outcome.candidates.size} elements on the current page. Choose the exact target element to continue safely."
          }
          val prompt = UserConfirmationPrompt.AmbiguousTargetSelection(
            executionId = context.executionId,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
            actionType = action.actionType,
            title = title,
            explanation = explanation,
            selectorUsed = outcome.selectorUsed,
            candidates = outcome.candidates,
            isElementNotFoundRecovery = outcome.isElementNotFoundRecovery,
            originalTargetLabel = targetLabel,
            canUpdateSavedStep = hasUpdatableCandidate,
          )
          return DispatchStepResult.NeedsUserPrompt(prompt = prompt, retryCountSoFar = retryCount)
        }

        is ActionStepOutcome.NeedsConsequentialConfirmation -> {
          val prompt = UserConfirmationPrompt.ConsequentialActionConfirmation(
            executionId = context.executionId,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
            actionType = action.actionType,
            title = outcome.assessment.title.ifBlank { "Confirm Action" },
            explanation = outcome.assessment.explanation,
            targetLabel = outcome.targetLabel,
            formTargetHost = outcome.assessment.formTargetHost,
            riskReasons = outcome.assessment.riskReasons,
            category = outcome.assessment.category,
            targetFingerprint = outcome.targetFingerprint,
            pageUrl = outcome.pageUrl,
            navigationGeneration = outcome.navigationGeneration,
            destinationUrl = outcome.assessment.destinationUrl,
          )
          return DispatchStepResult.NeedsUserPrompt(prompt = prompt, retryCountSoFar = retryCount)
        }

        is ActionStepOutcome.NeedsSecurityReview -> {
          val prompt = UserConfirmationPrompt.SecurityReviewConfirmation(
            executionId = context.executionId,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
            actionType = action.actionType,
            title = "Security Review Required",
            explanation = outcome.assessment.sanitizedReason,
            assessment = outcome.assessment,
            targetLabel = outcome.targetLabel,
            targetFingerprint = outcome.targetFingerprint,
            pageUrl = outcome.pageUrl,
            navigationGeneration = outcome.navigationGeneration,
          )
          return DispatchStepResult.NeedsUserPrompt(prompt = prompt, retryCountSoFar = retryCount)
        }

        is ActionStepOutcome.Failed -> {
          val failure = outcome.failure.copy(
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
          val effectiveConsequential = isConsequential || outcome.isConsequentialAction
          val livePort = portProvider()

          val retryDecision = recoveryEngine.evaluateRetry(
            action = action,
            failure = failure,
            attemptCountSoFar = retryCount,
            isConsequential = effectiveConsequential,
            outcomeUncertain = outcome.outcomeUncertain,
            hasActiveConfirmationGrant = confirmationGrant != null,
            stepConfig = stepRecoveryConfig,
            context = context,
            port = livePort,
            stepStartNavGen = stepStartNavGen,
            activeProfileId = activeProfileProvider(),
            activeTabId = activeTabProvider(),
          )

          when (retryDecision) {
            is RetryDecision.Retry -> {
              retryCount = retryDecision.nextAttemptNumber
              if (retryDecision.forceReResolveTarget) {
                // Force fresh target re-resolution before retrying to avoid stale candidate indices
                effectiveCandidateIndex = null
              }
              onRetryAttempt(retryDecision.nextAttemptNumber, retryDecision.maxRetries)
              onDiagnostic(
                AutomationDiagnosticEventType.RETRY_STARTED,
                AutomationDiagnosticSeverity.WARNING,
                "Retry ${retryDecision.nextAttemptNumber}/${retryDecision.maxRetries} for step #${action.sequenceNumber} in ${retryDecision.backoffDelayMillis}ms (${failure.category.name}: ${AutomationResultSerializer.sanitizeSafeMessage(failure.message)})",
              )
              if (retryDecision.backoffDelayMillis > 0L) {
                delay(retryDecision.backoffDelayMillis)
              }
              continue
            }

            is RetryDecision.DoNotRetry -> {
              if (retryDecision.blockedBySafetyPolicy) {
                onDiagnostic(
                  AutomationDiagnosticEventType.RECOVERY_DECISION_APPLIED,
                  AutomationDiagnosticSeverity.WARNING,
                  AutomationResultSerializer.sanitizeSafeMessage(retryDecision.reason),
                )
              }
            }
          }

          // Retries exhausted or disallowed -> evaluate configured failure recovery policy (STOP / SKIP / PAUSE_FOR_USER)
          val recoveryDecision = recoveryEngine.evaluateFailurePolicy(
            action = action,
            failure = failure,
            isConsequential = effectiveConsequential,
            stepConfig = stepRecoveryConfig,
          )

          when (recoveryDecision) {
            is RecoveryDecision.Skip -> {
              val safeReason = AutomationResultSerializer.sanitizeSafeMessage(recoveryDecision.reason)
              onDiagnostic(
                AutomationDiagnosticEventType.RECOVERY_DECISION_APPLIED,
                AutomationDiagnosticSeverity.WARNING,
                safeReason,
              )
              val endedAt = System.currentTimeMillis()
              val skippedResult = AutomationActionResult(
                id = resultId,
                executionId = context.executionId,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
                actionType = action.actionType.name,
                actionDescription = action.description,
                status = ActionExecutionStatus.SKIPPED,
                startedAtMillis = startedAt,
                endedAtMillis = endedAt,
                durationMillis = (endedAt - startedAt).coerceAtLeast(0L),
                resolvedSelector = failure.resolvedSelector,
                reidentificationOutcome = failure.reidentificationOutcome,
                retryCount = retryCount,
                errorCategory = failure.category,
                diagnosticMessage = safeReason,
              )
              return DispatchStepResult.SkippedByRecovery(
                actionResult = skippedResult,
                failure = failure,
                recoveryReason = safeReason,
              )
            }

            is RecoveryDecision.PauseForUser -> {
              val safeReason = AutomationResultSerializer.sanitizeSafeMessage(recoveryDecision.reason)
              onDiagnostic(
                AutomationDiagnosticEventType.RECOVERY_DECISION_APPLIED,
                AutomationDiagnosticSeverity.WARNING,
                safeReason,
              )
              return DispatchStepResult.PauseForUserRecovery(
                failure = failure,
                retryCountSoFar = retryCount,
                recoveryReason = safeReason,
              )
            }

            is RecoveryDecision.Stop -> {
              if (recoveryDecision.downgradedFromPolicy != null) {
                onDiagnostic(
                  AutomationDiagnosticEventType.RECOVERY_DECISION_APPLIED,
                  AutomationDiagnosticSeverity.WARNING,
                  AutomationResultSerializer.sanitizeSafeMessage(recoveryDecision.reason),
                )
              }
              onDiagnostic(
                AutomationDiagnosticEventType.ACTION_FAILED,
                AutomationDiagnosticSeverity.ERROR,
                "Step #${action.sequenceNumber} (${action.actionType.displayName}) failed [${failure.category.name}]: ${AutomationResultSerializer.sanitizeSafeMessage(failure.message)}",
              )
              return DispatchStepResult.Completed(
                actionResult = buildFailureResult(resultId, context.executionId, action, startedAt, retryCount, failure),
                succeeded = false,
                failure = failure,
              )
            }
          }
        }
      }
    }
  }

  suspend fun evaluateInlineCondition(
    action: RecordedActionRecord,
    context: AutomationContext,
    port: AutomationWebViewPort,
    actionResultsSnapshot: List<AutomationActionResult>,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome = executor.evaluateInlineCondition(
    action = action,
    context = context,
    port = port,
    actionResultsSnapshot = actionResultsSnapshot,
    onDiagnostic = onDiagnostic,
  )

  private fun buildFailureResult(
    resultId: String,
    executionId: String,
    action: RecordedActionRecord,
    startedAt: Long,
    retryCount: Int,
    failure: AutomationFailure,
  ): AutomationActionResult {
    val endedAt = System.currentTimeMillis()
    return AutomationActionResult(
      id = resultId,
      executionId = executionId,
      actionId = action.id,
      sequenceNumber = action.sequenceNumber,
      actionType = action.actionType.name,
      actionDescription = action.description,
      status = ActionExecutionStatus.FAILED,
      startedAtMillis = startedAt,
      endedAtMillis = endedAt,
      durationMillis = (endedAt - startedAt).coerceAtLeast(0L),
      resolvedSelector = failure.resolvedSelector,
      reidentificationOutcome = failure.reidentificationOutcome,
      retryCount = retryCount,
      errorCategory = failure.category,
      diagnosticMessage = AutomationResultSerializer.sanitizeSafeMessage(failure.message),
    )
  }
}
