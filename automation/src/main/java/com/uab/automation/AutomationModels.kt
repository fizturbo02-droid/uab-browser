package com.uab.automation

import com.uab.core.AppResult
import com.uab.core.UabError
import com.uab.inspector.ElementBounds
import com.uab.recorder.ElementReidentificationOutcome
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.SensitiveFieldCategory
import kotlinx.serialization.Serializable
import java.util.UUID

enum class AutomationExecutionStatus {
  IDLE,
  VALIDATING,
  INITIALIZING,
  RUNNING,
  WAITING,
  PAUSING,
  PAUSED,
  RESUMING,
  CANCELLING,
  CANCELLED,
  COMPLETED,
  FAILED,
  WAITING_FOR_USER_CONFIRMATION;

  fun isActive(): Boolean = when (this) {
    VALIDATING,
    INITIALIZING,
    RUNNING,
    WAITING,
    PAUSING,
    PAUSED,
    RESUMING,
    CANCELLING,
    WAITING_FOR_USER_CONFIRMATION,
    -> true
    IDLE, COMPLETED, FAILED, CANCELLED -> false
  }

  fun isTerminal(): Boolean = when (this) {
    COMPLETED, FAILED, CANCELLED -> true
    else -> false
  }
}

/**
 * Explicit legal transition matrix for Milestone 5 controlled execution state machine.
 */
object AutomationStateMachine {
  private val legalTransitions: Map<AutomationExecutionStatus, Set<AutomationExecutionStatus>> = mapOf(
    AutomationExecutionStatus.IDLE to setOf(
      AutomationExecutionStatus.VALIDATING,
      AutomationExecutionStatus.IDLE,
    ),
    AutomationExecutionStatus.VALIDATING to setOf(
      AutomationExecutionStatus.INITIALIZING,
      AutomationExecutionStatus.FAILED,
      AutomationExecutionStatus.CANCELLED,
      AutomationExecutionStatus.IDLE,
    ),
    AutomationExecutionStatus.INITIALIZING to setOf(
      AutomationExecutionStatus.RUNNING,
      AutomationExecutionStatus.PAUSING,
      AutomationExecutionStatus.FAILED,
      AutomationExecutionStatus.CANCELLING,
      AutomationExecutionStatus.CANCELLED,
    ),
    AutomationExecutionStatus.RUNNING to setOf(
      AutomationExecutionStatus.RUNNING,
      AutomationExecutionStatus.WAITING,
      AutomationExecutionStatus.PAUSING,
      AutomationExecutionStatus.CANCELLING,
      AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION,
      AutomationExecutionStatus.COMPLETED,
      AutomationExecutionStatus.FAILED,
    ),
    AutomationExecutionStatus.WAITING to setOf(
      AutomationExecutionStatus.RUNNING,
      AutomationExecutionStatus.PAUSING,
      AutomationExecutionStatus.CANCELLING,
      AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION,
      AutomationExecutionStatus.FAILED,
    ),
    AutomationExecutionStatus.PAUSING to setOf(
      AutomationExecutionStatus.PAUSED,
      AutomationExecutionStatus.CANCELLING,
      AutomationExecutionStatus.COMPLETED,
      AutomationExecutionStatus.FAILED,
    ),
    AutomationExecutionStatus.PAUSED to setOf(
      AutomationExecutionStatus.RESUMING,
      AutomationExecutionStatus.CANCELLING,
      AutomationExecutionStatus.CANCELLED,
      AutomationExecutionStatus.FAILED,
    ),
    AutomationExecutionStatus.RESUMING to setOf(
      AutomationExecutionStatus.RUNNING,
      AutomationExecutionStatus.WAITING,
      AutomationExecutionStatus.PAUSED,
      AutomationExecutionStatus.CANCELLING,
      AutomationExecutionStatus.FAILED,
    ),
    AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION to setOf(
      AutomationExecutionStatus.RUNNING,
      AutomationExecutionStatus.WAITING,
      AutomationExecutionStatus.PAUSING,
      AutomationExecutionStatus.CANCELLING,
      AutomationExecutionStatus.CANCELLED,
      AutomationExecutionStatus.FAILED,
    ),
    AutomationExecutionStatus.CANCELLING to setOf(
      AutomationExecutionStatus.CANCELLED,
      AutomationExecutionStatus.FAILED,
    ),
    AutomationExecutionStatus.COMPLETED to setOf(
      AutomationExecutionStatus.IDLE,
      AutomationExecutionStatus.VALIDATING,
    ),
    AutomationExecutionStatus.FAILED to setOf(
      AutomationExecutionStatus.IDLE,
      AutomationExecutionStatus.VALIDATING,
    ),
    AutomationExecutionStatus.CANCELLED to setOf(
      AutomationExecutionStatus.IDLE,
      AutomationExecutionStatus.VALIDATING,
    ),
  )

  fun canTransition(from: AutomationExecutionStatus, to: AutomationExecutionStatus): Boolean =
    legalTransitions[from]?.contains(to) == true

  fun validateTransition(from: AutomationExecutionStatus, to: AutomationExecutionStatus): AppResult<Unit> {
    return if (canTransition(from, to)) {
      AppResult.Success(Unit)
    } else {
      AppResult.Failure(
        UabError.Validation("Illegal automation state transition from ${from.name} to ${to.name}.")
      )
    }
  }
}

data class AutomationContext(
  val executionId: String,
  val recordingId: String,
  val recordingName: String,
  val profileId: String,
  val tabId: String,
  val webViewInstanceId: String,
  val currentPageUrl: String,
  val currentActionIndex: Int = 0,
  val startedAtMillis: Long = System.currentTimeMillis(),
  val status: AutomationExecutionStatus = AutomationExecutionStatus.INITIALIZING,
)

@Serializable
enum class AutomationFailureCategory {
  VALIDATION_ERROR,
  ELEMENT_NOT_FOUND,
  SELECTOR_INVALID,
  AMBIGUOUS_TARGET,
  FRAME_UNAVAILABLE,
  ELEMENT_NOT_INTERACTABLE,
  TIMEOUT,
  NAVIGATION_UNEXPECTED,
  WEBVIEW_DESTROYED,
  OWNERSHIP_MISMATCH,
  SECURITY_RESTRICTION,
  SENSITIVE_FIELD_BLOCKED,
  UNSUPPORTED_ACTION,
  USER_CANCELLED,
  USER_DECLINED_CONFIRMATION,
  ACTION_EXECUTION_FAILED,
  VERIFICATION_FAILED,
  EVALUATION_FAILED,
  EXTRACTION_FAILED,
  VARIABLE_NOT_FOUND,
  VARIABLE_TYPE_MISMATCH,
  CONDITION_EVALUATION_FAILED,
  SCRIPT_EXECUTION_FAILED,
  SCRIPT_REVISION_MISMATCH,
  VISUAL_TARGET_STALE,
  VISUAL_OCR_FAILED;

  fun isRetryableByDefault(): Boolean = when (this) {
    ELEMENT_NOT_FOUND,
    ELEMENT_NOT_INTERACTABLE,
    TIMEOUT,
    EVALUATION_FAILED,
    -> true
    VALIDATION_ERROR,
    SELECTOR_INVALID,
    AMBIGUOUS_TARGET,
    FRAME_UNAVAILABLE,
    NAVIGATION_UNEXPECTED,
    WEBVIEW_DESTROYED,
    OWNERSHIP_MISMATCH,
    SECURITY_RESTRICTION,
    SENSITIVE_FIELD_BLOCKED,
    UNSUPPORTED_ACTION,
    USER_CANCELLED,
    USER_DECLINED_CONFIRMATION,
    ACTION_EXECUTION_FAILED,
    VERIFICATION_FAILED,
    EXTRACTION_FAILED,
    VARIABLE_NOT_FOUND,
    VARIABLE_TYPE_MISMATCH,
    CONDITION_EVALUATION_FAILED,
    SCRIPT_EXECUTION_FAILED,
    SCRIPT_REVISION_MISMATCH,
    VISUAL_TARGET_STALE,
    VISUAL_OCR_FAILED,
    -> false
  }
}

@Serializable
data class AutomationFailure(
  val category: AutomationFailureCategory,
  val message: String,
  val isRetryable: Boolean = category.isRetryableByDefault(),
  val actionId: String? = null,
  val sequenceNumber: Int? = null,
  val resolvedSelector: String? = null,
  val reidentificationOutcome: String? = null,
  val securityAssessment: SecurityChallengeAssessment? = null,
)

@Serializable
enum class ActionExecutionStatus {
  PENDING,
  RUNNING,
  WAITING,
  SUCCEEDED,
  FAILED,
  CANCELLED,
  SKIPPED,
}

@Serializable
data class AutomationActionResult(
  val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
  val id: String,
  val executionId: String,
  val actionId: String,
  val sequenceNumber: Int,
  val actionType: String,
  val actionDescription: String,
  val status: ActionExecutionStatus,
  val startedAtMillis: Long,
  val endedAtMillis: Long? = null,
  val durationMillis: Long = 0L,
  val resolvedSelector: String? = null,
  val reidentificationOutcome: String? = null,
  val retryCount: Int = 0,
  val errorCategory: AutomationFailureCategory? = null,
  val diagnosticMessage: String = "",
  val extractedRecordCount: Int = 0,
) {
  companion object {
    const val CURRENT_SCHEMA_VERSION = 1
  }
}

@Serializable
data class AutomationResult(
  val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
  val executionId: String,
  val recordingId: String,
  val recordingName: String,
  val profileId: String,
  val tabId: String,
  val startedAtMillis: Long,
  val completedAtMillis: Long? = null,
  val finalStatus: String,
  val totalActionCount: Int,
  val successfulActionCount: Int,
  val failedActionCount: Int,
  val cancelledActionCount: Int,
  val skippedActionCount: Int = 0,
  val currentActionIndex: Int = 0,
  val failureSummary: String? = null,
  val actionResults: List<AutomationActionResult> = emptyList(),
) {
  companion object {
    const val CURRENT_SCHEMA_VERSION = 1
  }
}

/**
 * Conservative classification of potentially consequential web interactions (Milestone 5.1).
 * Any non-ORDINARY_INTERACTION requires explicit, single-use user confirmation before execution.
 */
@Serializable
enum class ConsequentialActionCategory(val displayName: String) {
  PURCHASE_OR_CHECKOUT("Purchase / Checkout"),
  PAYMENT_OR_TRANSFER("Payment / Transfer"),
  SEND_OR_SUBMIT_MESSAGE("Send / Submit Message"),
  PUBLISH_OR_POST("Publish / Post"),
  DELETE_OR_REMOVE("Delete / Remove"),
  ACCOUNT_OR_SUBSCRIPTION_CHANGE("Account / Subscription Change"),
  UNKNOWN_CONSEQUENTIAL("Potentially Consequential Action"),
  ORDINARY_INTERACTION("Ordinary Interaction");

  fun requiresConfirmation(): Boolean = this != ORDINARY_INTERACTION
}

/**
 * Explicitly distinguishes interaction mechanisms executed against Android WebView.
 */
@Serializable
enum class InteractionMechanism {
  NATIVE_WEBVIEW_MOTION_EVENT,
  SYNTHETIC_DOM_EVENT,
}

/**
 * Browser-trusted user activation verification outcome.
 * Reported as UNVERIFIED whenever Event.isTrusted / navigator.userActivation cannot be established.
 */
@Serializable
enum class UserActivationVerificationStatus {
  VERIFIED_TRUSTED_CLICK,
  UNTRUSTED_SYNTHETIC_EVENT,
  UNVERIFIED,
}

/**
 * Structured DOM metadata extracted during target inspection to drive conservative
 * multi-signal consequential action classification and target identity fingerprinting.
 */
data class TargetSemanticMetadata(
  val tagName: String = "",
  val inputType: String = "",
  val ariaRole: String = "",
  val ariaLabel: String = "",
  val accessibleName: String = "",
  val visibleText: String = "",
  val elementId: String? = null,
  val nameAttribute: String? = null,
  val buttonValue: String? = null,
  val destinationUrl: String? = null,
  val dataAttributes: Map<String, String> = emptyMap(),
  val isSubmitControl: Boolean = false,
  val hasAssociatedForm: Boolean = false,
  val formMethod: String? = null,
  val formActionUrl: String? = null,
  val formHasSensitiveFields: Boolean = false,
  val formFieldCount: Int = 0,
  val formLabel: String? = null,
  val containerContext: String = "",
  val currentPageUrl: String = "",
)

/**
 * Single-use confirmation grant bound strictly to one execution ID, action sequence,
 * target identity fingerprint, WebView instance identity, and page state.
 * Never reusable across subsequent actions, navigations, sessions, recordings, or profiles.
 */
data class ConfirmationGrant(
  val confirmationId: String,
  val executionId: String,
  val actionId: String,
  val sequenceNumber: Int,
  val targetFingerprint: String,
  val pageUrl: String,
  val navigationGeneration: Long,
  val webViewInstanceId: String,
  val category: ConsequentialActionCategory,
  val isSecurityReviewGrant: Boolean = false,
) {
  fun matches(
    executionId: String,
    actionId: String,
    sequenceNumber: Int,
    targetFingerprint: String,
    pageUrl: String,
    navigationGeneration: Long,
    webViewInstanceId: String,
  ): Boolean =
    this.executionId == executionId &&
      this.actionId == actionId &&
      this.sequenceNumber == sequenceNumber &&
      this.targetFingerprint == targetFingerprint &&
      this.pageUrl == pageUrl &&
      this.navigationGeneration == navigationGeneration &&
      this.webViewInstanceId == webViewInstanceId
}

/**
 * Structured automation execution diagnostic event types (24 total entries in Milestone 5.1:
 * 17 baseline Milestone 5 entries + 7 Milestone 5.1 safety & interaction verification entries).
 */
enum class AutomationDiagnosticEventType {
  EXECUTION_STARTED,
  VALIDATION_COMPLETED,
  ACTION_STARTED,
  TARGET_RESOLVED,
  SELECTOR_FALLBACK_USED,
  ACTION_SUCCEEDED,
  ACTION_FAILED,
  RETRY_STARTED,
  WAITING_STARTED,
  WAITING_COMPLETED,
  USER_CONFIRMATION_REQUESTED,
  USER_CONFIRMATION_APPROVED,
  USER_CONFIRMATION_DECLINED,
  EXECUTION_PAUSED,
  EXECUTION_RESUMED,
  EXECUTION_CANCELLED,
  EXECUTION_COMPLETED,
  CONSEQUENTIAL_ACTION_DETECTED,
  CONSEQUENTIAL_CONFIRMATION_REQUIRED,
  CONSEQUENTIAL_ACTION_APPROVED,
  CONSEQUENTIAL_ACTION_DECLINED,
  SENSITIVE_FIELD_BLOCKED,
  INTERACTION_METHOD_RECORDED,
  INTERACTION_VERIFICATION_FAILED,
  CONDITION_EVALUATION_STARTED,
  CONDITION_EVALUATION_COMPLETED,
  CONDITION_EVALUATION_FAILED,
  CONDITIONAL_BRANCH_SELECTED,
  CONDITIONAL_BRANCH_SKIPPED,
  CONDITIONAL_BLOCK_ENTERED,
  CONDITIONAL_BLOCK_COMPLETED,
  SCRIPT_EXECUTION_STARTED,
  SCRIPT_EXECUTION_COMPLETED,
  SCRIPT_EXECUTION_FAILED,
  VISUAL_OCR_CAPTURE_STARTED,
  VISUAL_OCR_TARGET_RESOLVED,
  VISUAL_OCR_CONFIRMATION_REQUIRED,
  VISUAL_OCR_FAILED,
  WAIT_CONDITION_STARTED,
  WAIT_CONDITION_SATISFIED,
  WAIT_CONDITION_TIMED_OUT,
  RECOVERY_DECISION_APPLIED,
  CHECKPOINT_RECORDED,
  CHECKPOINT_RESTORED,
  SECURITY_CHALLENGE_DETECTED,
  SECURITY_REVIEW_REQUESTED,
  SECURITY_REVIEW_APPROVED,
  SECURITY_REVIEW_DECLINED,
  SECURITY_PASSIVE_TELEMETRY_IGNORED,
}

enum class AutomationDiagnosticSeverity {
  INFO,
  WARNING,
  ERROR,
}

data class AutomationDiagnosticEntry(
  val id: Long = 0L,
  val executionId: String,
  val recordingId: String,
  val profileId: String,
  val tabId: String,
  val actionId: String? = null,
  val sequenceNumber: Int? = null,
  val eventType: AutomationDiagnosticEventType,
  val severity: AutomationDiagnosticSeverity = AutomationDiagnosticSeverity.INFO,
  val pageUrl: String = "",
  val message: String,
  val timestampMillis: Long = System.currentTimeMillis(),
)

data class AutomationValidationIssue(
  val code: String,
  val message: String,
  val actionId: String? = null,
  val sequenceNumber: Int? = null,
  val isBlocking: Boolean = true,
)

data class RecordingExecutionValidationReport(
  val recordingId: String,
  val recordingName: String = "",
  val profileId: String = "",
  val tabId: String? = null,
  val actionCount: Int = 0,
  val issues: List<AutomationValidationIssue> = emptyList(),
  val consequentialStepNumbers: List<Int> = emptyList(),
  val validatedAtMillis: Long = System.currentTimeMillis(),
) {
  val isValid: Boolean
    get() = issues.none { it.isBlocking }

  val warnings: List<AutomationValidationIssue>
    get() = issues.filter { !it.isBlocking }

  val blockingIssues: List<AutomationValidationIssue>
    get() = issues.filter { it.isBlocking }
}

data class AmbiguousElementCandidate(
  val index: Int,
  val tagName: String,
  val elementCategory: String,
  val accessibleName: String,
  val textPreview: String,
  val selector: String,
  val elementId: String? = null,
  val isVisible: Boolean = true,
  val isEnabled: Boolean = true,
  val bounds: ElementBounds? = null,
  val confidencePercent: Int? = null,
  val durableSelector: String? = null,
  val durableSelectorType: String = "CSS",
  val shadowPath: List<String> = emptyList(),
  val matchedSignals: List<String> = emptyList(),
  val updatedTarget: RecordedTargetMetadata? = null,
)

sealed interface UserConfirmationPrompt {
  val executionId: String
  val actionId: String
  val sequenceNumber: Int
  val actionType: RecordedActionType
  val title: String
  val explanation: String

  data class ConsequentialActionConfirmation(
    override val executionId: String,
    override val actionId: String,
    override val sequenceNumber: Int,
    override val actionType: RecordedActionType,
    override val title: String,
    override val explanation: String,
    val targetLabel: String,
    val formTargetHost: String? = null,
    val riskReasons: List<String> = emptyList(),
    val confirmationId: String = UUID.randomUUID().toString(),
    val category: ConsequentialActionCategory = ConsequentialActionCategory.UNKNOWN_CONSEQUENTIAL,
    val targetFingerprint: String = "",
    val pageUrl: String = "",
    val navigationGeneration: Long = 0L,
    val destinationUrl: String? = null,
  ) : UserConfirmationPrompt

  data class AmbiguousTargetSelection(
    override val executionId: String,
    override val actionId: String,
    override val sequenceNumber: Int,
    override val actionType: RecordedActionType,
    override val title: String,
    override val explanation: String,
    val selectorUsed: String,
    val candidates: List<AmbiguousElementCandidate>,
    val isElementNotFoundRecovery: Boolean = false,
    val originalTargetLabel: String = "",
    val canUpdateSavedStep: Boolean = false,
  ) : UserConfirmationPrompt

  /**
   * Conservative manual review prompt surfaced when an ambiguous security signal is detected
   * (never surfaced for confirmed CAPTCHA/MFA challenges, which always hard-block).
   */
  data class SecurityReviewConfirmation(
    override val executionId: String,
    override val actionId: String,
    override val sequenceNumber: Int,
    override val actionType: RecordedActionType,
    override val title: String,
    override val explanation: String,
    val assessment: SecurityChallengeAssessment,
    val targetLabel: String,
    val confirmationId: String = UUID.randomUUID().toString(),
    val targetFingerprint: String = "",
    val pageUrl: String = "",
    val navigationGeneration: Long = 0L,
  ) : UserConfirmationPrompt
}

data class AutomationExecutionState(
  val executionId: String? = null,
  val recordingId: String? = null,
  val recordingName: String = "",
  val profileId: String? = null,
  val tabId: String? = null,
  val currentPageUrl: String = "",
  val status: AutomationExecutionStatus = AutomationExecutionStatus.IDLE,
  val currentActionIndex: Int = 0,
  val totalActions: Int = 0,
  val successfulActionCount: Int = 0,
  val failedActionCount: Int = 0,
  val cancelledActionCount: Int = 0,
  val skippedActionCount: Int = 0,
  val currentActionId: String? = null,
  val currentActionType: RecordedActionType? = null,
  val currentTargetDescription: String = "",
  val statusMessage: String? = null,
  val lastFailure: AutomationFailure? = null,
  val pendingConfirmation: UserConfirmationPrompt? = null,
  val actionResults: List<AutomationActionResult> = emptyList(),
  val recentDiagnostics: List<AutomationDiagnosticEntry> = emptyList(),
  val startedAtMillis: Long? = null,
  val completedAtMillis: Long? = null,
  val isExtractingData: Boolean = false,
  val lastExtractionSummary: String? = null,
  val lastExtractedRecordCount: Int = 0,
  val executionVariableCount: Int = 0,
  val lastExtractionWarnings: List<String> = emptyList(),
  val activeConditionSummary: String? = null,
  val lastConditionResult: Boolean? = null,
  val lastBranchDecision: String? = null,
  val activeNestingDepth: Int = 0,
  val lastConditionError: String? = null,
  val activeWaitConditionLabel: String? = null,
  val activeRetryAttempt: Int = 0,
  val maxRetryAttempts: Int = 0,
  val lastRecoveryDecision: String? = null,
  val lastCheckpointId: String? = null,
  val completedCheckpointStepCount: Int = 0,
) {
  val workflowId: String? get() = recordingId
  val currentStepIndex: Int get() = currentActionIndex
  val totalSteps: Int get() = totalActions
  val errorMessage: String? get() = lastFailure?.message

  val progressFraction: Float
    get() = if (totalActions <= 0) 0f else {
      ((successfulActionCount + failedActionCount + cancelledActionCount + skippedActionCount).toFloat() / totalActions.toFloat())
        .coerceIn(0f, 1f)
    }
}

data class ResolvedTargetMatch(
  val outcome: ElementReidentificationOutcome,
  val matchedSelectorValue: String,
  val matchedSelectorType: String,
  val usedFallbackSelector: Boolean,
  val matchCount: Int,
  val tagName: String,
  val elementCategory: String,
  val accessibleName: String,
  val frameId: String,
  val framePath: List<String>,
  val inShadowDom: Boolean,
  val isVisible: Boolean,
  val isEnabled: Boolean,
  val isObscured: Boolean,
  val isSensitiveField: Boolean,
  val bounds: ElementBounds?,
  val normalizedCenterX: Float?,
  val normalizedCenterY: Float?,
  val candidateIndex: Int? = null,
  val ambiguousCandidates: List<AmbiguousElementCandidate> = emptyList(),
  val challengeDetected: String? = null,
  val securityAssessment: SecurityChallengeAssessment = SecurityChallengeAssessment.NONE,
  val sensitiveCategory: SensitiveFieldCategory? = null,
  val semanticMetadata: TargetSemanticMetadata = TargetSemanticMetadata(),
  val targetFingerprint: String = "",
  val shadowPath: List<String> = emptyList(),
)
