package com.uab.automation

import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType

/**
 * Decision returned by [AutomationRecoveryEngine.evaluateRetry] after an action step attempt fails.
 */
sealed interface RetryDecision {
  data class Retry(
    val nextAttemptNumber: Int,
    val maxRetries: Int,
    val backoffDelayMillis: Long,
    val forceReResolveTarget: Boolean,
    val reason: String,
  ) : RetryDecision

  data class DoNotRetry(
    val reason: String,
    val blockedBySafetyPolicy: Boolean = false,
  ) : RetryDecision
}

/**
 * Post-failure recovery policy decision when retries are exhausted or disallowed.
 */
sealed interface RecoveryDecision {
  data class Stop(
    val reason: String,
    val downgradedFromPolicy: RecoveryFailurePolicy? = null,
  ) : RecoveryDecision

  data class Skip(
    val reason: String,
  ) : RecoveryDecision

  data class PauseForUser(
    val reason: String,
  ) : RecoveryDecision
}

/**
 * Milestone 11 Recovery Engine.
 *
 * Enforces:
 * - Bounded retries with exponential backoff.
 * - Retries ONLY actions classified as safe and repeatable.
 * - NEVER automatically retries uncertain consequential actions or FORM_SUBMIT.
 * - Detects navigation changes, stale selectors, WebView destruction, and profile/tab ownership changes
 *   before retrying.
 * - Forces fresh target re-resolution before retry.
 * - Configurable STOP, SKIP (safe-only), and PAUSE_FOR_USER failure policies.
 */
class AutomationRecoveryEngine(
  private val safetyGuard: AutomationSafetyGuard,
) {
  /**
   * Resolves the effective retry & recovery policy for a step, honoring per-step JSON overrides
   * (including wait failure policy for WAIT_FOR_ELEMENT) while keeping safe bounds.
   */
  fun resolveEffectiveRecoveryConfig(
    action: RecordedActionRecord,
    defaultConfig: AutomationExecutionConfig,
  ): StepRecoveryConfig {
    val stepOverride = WaitAndRecoveryCodec.decodeRecoveryConfig(action.payload.recoveryPolicyConfigJson)?.normalized()
    val waitOverride = if (action.actionType == RecordedActionType.WAIT_FOR_ELEMENT) {
      WaitAndRecoveryCodec.decodeWaitConfig(action.payload.waitConditionConfigJson)?.normalized()
    } else null

    val base = stepOverride ?: StepRecoveryConfig(
      maxRetries = defaultConfig.retryPolicy.maxRetries,
      initialBackoffMillis = defaultConfig.retryPolicy.initialDelayMillis,
      backoffMultiplier = defaultConfig.retryPolicy.backoffMultiplier,
      maxBackoffMillis = defaultConfig.retryPolicy.maxDelayMillis,
      failurePolicy = waitOverride?.failurePolicy ?: RecoveryFailurePolicy.STOP,
      reResolveBeforeRetry = true,
    )

    // If wait config specifies a non-STOP failurePolicy and stepOverride wasn't explicitly provided, apply wait policy.
    val mergedPolicy = when {
      stepOverride != null -> stepOverride.failurePolicy
      waitOverride != null -> waitOverride.failurePolicy
      else -> base.failurePolicy
    }
    return base.copy(failurePolicy = mergedPolicy).normalized()
  }

  /**
   * Classifies whether an action is safe & repeatable enough to be eligible for automatic retry.
   */
  fun isActionSafeAndRepeatable(
    action: RecordedActionRecord,
    isConsequential: Boolean,
    outcomeUncertain: Boolean,
    hasActiveConfirmationGrant: Boolean,
  ): Boolean {
    if (action.actionType == RecordedActionType.FORM_SUBMIT) return false
    if (isConsequential) return false
    if (outcomeUncertain) return false
    if (hasActiveConfirmationGrant) return false
    if (action.actionType == RecordedActionType.WAIT_FOR_ELEMENT) return false // Wait step already loops until timeout
    if (action.actionType.isFlowControlOrUtility()) return false
    return true
  }

  fun evaluateRetry(
    action: RecordedActionRecord,
    failure: AutomationFailure,
    attemptCountSoFar: Int,
    isConsequential: Boolean,
    outcomeUncertain: Boolean,
    hasActiveConfirmationGrant: Boolean,
    stepConfig: StepRecoveryConfig,
    context: AutomationContext,
    port: AutomationWebViewPort?,
    stepStartNavGen: Long,
    activeProfileId: String,
    activeTabId: String?,
  ): RetryDecision {
    // 1. Detect profile, tab, or WebView ownership change / destruction first
    val ownershipErr = safetyGuard.validateOwnership(
      context = context,
      port = port,
      currentActiveProfileId = activeProfileId,
      currentActiveTabId = activeTabId,
    )
    if (ownershipErr != null) {
      return RetryDecision.DoNotRetry(
        reason = "Retry aborted: ${ownershipErr.message}",
        blockedBySafetyPolicy = true,
      )
    }

    // 2. Detect unexpected navigation change since step started
    if (port != null && port.navigationGeneration != stepStartNavGen) {
      return RetryDecision.DoNotRetry(
        reason = "Retry aborted because page navigated during step #${action.sequenceNumber} (navGen $stepStartNavGen -> ${port.navigationGeneration}).",
        blockedBySafetyPolicy = true,
      )
    }

    // 3. Strictly refuse retrying consequential or uncertain actions
    if (isConsequential || outcomeUncertain || action.actionType == RecordedActionType.FORM_SUBMIT || hasActiveConfirmationGrant) {
      return RetryDecision.DoNotRetry(
        reason = "Automatic retry blocked for consequential or uncertain action step #${action.sequenceNumber} (${action.actionType.displayName}).",
        blockedBySafetyPolicy = true,
      )
    }

    if (!isActionSafeAndRepeatable(action, isConsequential, outcomeUncertain, hasActiveConfirmationGrant)) {
      return RetryDecision.DoNotRetry(
        reason = "Action type ${action.actionType.displayName} is not classified as safe & repeatable for automatic retry.",
      )
    }

    // 4. Strictly refuse non-retryable categories (security, sensitive fields, validation, ambiguity, etc.)
    if (failure.category in NEVER_RETRYABLE_CATEGORIES || !failure.isRetryable || !failure.category.isRetryableByDefault()) {
      return RetryDecision.DoNotRetry(
        reason = "Failure category ${failure.category.name} is non-retryable.",
        blockedBySafetyPolicy = failure.category in SAFETY_CRITICAL_CATEGORIES,
      )
    }

    // 5. Enforce bounded retry budget
    val retryPolicy = stepConfig.toRetryPolicy()
    if (!retryPolicy.shouldRetry(
        failure = failure,
        attemptNumber = attemptCountSoFar,
        isConsequentialAction = false,
        outcomeUncertain = false,
      )
    ) {
      return RetryDecision.DoNotRetry(
        reason = "Retry limit reached ($attemptCountSoFar/${retryPolicy.maxRetries}) for step #${action.sequenceNumber}.",
      )
    }

    val delayMs = retryPolicy.delayForRetryAttempt(attemptCountSoFar)
    val nextAttempt = attemptCountSoFar + 1
    return RetryDecision.Retry(
      nextAttemptNumber = nextAttempt,
      maxRetries = retryPolicy.maxRetries,
      backoffDelayMillis = delayMs,
      forceReResolveTarget = stepConfig.reResolveBeforeRetry,
      reason = "Safe repeatable retry $nextAttempt/${retryPolicy.maxRetries} after ${delayMs}ms backoff (${failure.category.name}; re-resolve=${stepConfig.reResolveBeforeRetry}).",
    )
  }

  /**
   * Resolves the post-failure recovery policy (STOP, SKIP, or PAUSE_FOR_USER).
   * Always downgrades unsafe SKIP/PAUSE requests on security, ownership, destroyed WebView,
   * user-cancelled, or consequential failures to STOP.
   */
  fun evaluateFailurePolicy(
    action: RecordedActionRecord,
    failure: AutomationFailure,
    isConsequential: Boolean,
    stepConfig: StepRecoveryConfig,
  ): RecoveryDecision {
    val configured = stepConfig.failurePolicy
    if (configured == RecoveryFailurePolicy.STOP) {
      return RecoveryDecision.Stop(
        reason = "Failure policy STOP applied for step #${action.sequenceNumber}: ${failure.message}",
      )
    }

    // Hard safety blocks that can NEVER be skipped or paused around
    if (failure.category in HARD_STOP_CATEGORIES) {
      return RecoveryDecision.Stop(
        reason = "Downgraded ${configured.name} to STOP due to fatal safety/lifecycle failure (${failure.category.name}).",
        downgradedFromPolicy = configured,
      )
    }

    return when (configured) {
      RecoveryFailurePolicy.SKIP -> {
        if (isConsequential || action.actionType == RecordedActionType.FORM_SUBMIT || action.actionType.isConditionalControlFlow()) {
          RecoveryDecision.Stop(
            reason = "Downgraded SKIP to STOP because step #${action.sequenceNumber} (${action.actionType.displayName}) is consequential or structural.",
            downgradedFromPolicy = RecoveryFailurePolicy.SKIP,
          )
        } else {
          RecoveryDecision.Skip(
            reason = "Skipped safe non-consequential step #${action.sequenceNumber} by SKIP failure policy after ${failure.category.name}: ${AutomationResultSerializer.sanitizeSafeMessage(failure.message)}",
          )
        }
      }

      RecoveryFailurePolicy.PAUSE_FOR_USER -> {
        RecoveryDecision.PauseForUser(
          reason = "Paused at step #${action.sequenceNumber} for user recovery (${failure.category.name}): ${AutomationResultSerializer.sanitizeSafeMessage(failure.message)}",
        )
      }

      RecoveryFailurePolicy.STOP -> RecoveryDecision.Stop(
        reason = "Failure policy STOP applied for step #${action.sequenceNumber}.",
      )
    }
  }

  companion object {
    private val SAFETY_CRITICAL_CATEGORIES = setOf(
      AutomationFailureCategory.SECURITY_RESTRICTION,
      AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
      AutomationFailureCategory.OWNERSHIP_MISMATCH,
      AutomationFailureCategory.WEBVIEW_DESTROYED,
      AutomationFailureCategory.NAVIGATION_UNEXPECTED,
      AutomationFailureCategory.SCRIPT_REVISION_MISMATCH,
    )

    private val NEVER_RETRYABLE_CATEGORIES = SAFETY_CRITICAL_CATEGORIES + setOf(
      AutomationFailureCategory.VALIDATION_ERROR,
      AutomationFailureCategory.SELECTOR_INVALID,
      AutomationFailureCategory.AMBIGUOUS_TARGET,
      AutomationFailureCategory.USER_CANCELLED,
      AutomationFailureCategory.USER_DECLINED_CONFIRMATION,
      AutomationFailureCategory.UNSUPPORTED_ACTION,
      AutomationFailureCategory.CONDITION_EVALUATION_FAILED,
      AutomationFailureCategory.SCRIPT_EXECUTION_FAILED,
    )

    private val HARD_STOP_CATEGORIES = setOf(
      AutomationFailureCategory.SECURITY_RESTRICTION,
      AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
      AutomationFailureCategory.OWNERSHIP_MISMATCH,
      AutomationFailureCategory.WEBVIEW_DESTROYED,
      AutomationFailureCategory.USER_CANCELLED,
      AutomationFailureCategory.USER_DECLINED_CONFIRMATION,
      AutomationFailureCategory.SCRIPT_REVISION_MISMATCH,
      AutomationFailureCategory.VALIDATION_ERROR,
    )
  }
}
