package com.uab.automation

import com.uab.extraction.ExtractionSanitizer
import com.uab.extraction.UabVariable
import com.uab.extraction.VariableScope
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecorderSensitiveDataGuard
import com.uab.workflow.CompiledWorkflowPlan
import com.uab.workflow.WorkflowSerializer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.util.UUID

/**
 * Snapshot of a non-sensitive execution-scoped variable eligible for in-session checkpoint restore.
 */
data class RestorableExecutionVariable(
  val name: String,
  val valueJson: String,
  val scope: VariableScope,
  val source: String,
  val description: String,
)

/**
 * Metadata binding a compiled workflow execution to its exact workflow revision, compilation
 * fingerprint, and referenced script fingerprints for Milestone 11 checkpoint integrity checks.
 */
data class WorkflowCheckpointContext(
  val workflowId: String,
  val workflowName: String,
  val workflowRevision: Int,
  val compilationFingerprint: String,
  val scriptFingerprints: Map<String, String> = emptyMap(),
)

/**
 * In-session execution checkpoint for long workflows.
 *
 * Strictly bound to a single in-memory browser session ([browserSessionId]), profile ([profileId]),
 * tab ([tabId]), and WebView instance ([webViewInstanceId]).
 * Intentionally NOT persisted across app process death (Milestone 11 scope).
 */
data class ExecutionCheckpoint(
  val checkpointId: String,
  val executionId: String,
  val workflowId: String,
  val workflowName: String,
  val workflowRevision: Int,
  val compilationFingerprint: String,
  val scriptFingerprints: Map<String, String>,
  val profileId: String,
  val tabId: String,
  val browserSessionId: String,
  val webViewInstanceId: String,
  val lastPageUrl: String,
  val nextActionIndex: Int,
  val totalActions: Int,
  val completedActionIds: Set<String>,
  val completedConsequentialActionIds: Set<String>,
  val completedConditionBlocks: Set<String>,
  val completedResults: List<AutomationActionResult>,
  val restorableVariables: List<RestorableExecutionVariable>,
  val createdAtMillis: Long,
) {
  val completedStepCount: Int get() = completedActionIds.size
}

enum class CheckpointRejectionCode {
  CHECKPOINT_NOT_FOUND,
  SESSION_MISMATCH,
  PROFILE_MISMATCH,
  TAB_OR_WEBVIEW_MISMATCH,
  WEBVIEW_DESTROYED,
  WORKFLOW_ID_MISMATCH,
  WORKFLOW_REVISION_MISMATCH,
  COMPILATION_FINGERPRINT_MISMATCH,
  SCRIPT_FINGERPRINT_MISMATCH,
  CONSEQUENTIAL_REPLAY_BLOCKED,
  DUPLICATE_ACTION_REPLAY_BLOCKED,
  INVALID_CHECKPOINT_INDEX,
}

sealed interface CheckpointValidationResult {
  data class Valid(
    val checkpoint: ExecutionCheckpoint,
    val sanitizedVariables: List<RestorableExecutionVariable>,
  ) : CheckpointValidationResult

  data class Rejected(
    val code: CheckpointRejectionCode,
    val reason: String,
  ) : CheckpointValidationResult
}

/**
 * Manages safe, in-session execution checkpoints for long workflows.
 *
 * Security & correctness invariants:
 * - Strictly in-session (never survives process death or cross-session restore).
 * - Rejects checkpoints belonging to a different profile, tab, WebView instance, or browser session.
 * - Rejects checkpoints when workflow revision, compilation fingerprint, or any referenced script
 *   fingerprint has changed.
 * - Stores and restores ONLY non-sensitive execution variables (filters by name, token patterns, and sanitizer).
 * - Tracks completed consequential action IDs and strictly blocks any resume plan that would
 *   re-execute an already-completed consequential (or any already-completed) action.
 */
class ExecutionCheckpointManager(
  val browserSessionId: String = "session_${UUID.randomUUID()}",
  private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {
  private val lock = Any()
  private val checkpointsById = LinkedHashMap<String, ExecutionCheckpoint>()
  private val _checkpoints = MutableStateFlow<List<ExecutionCheckpoint>>(emptyList())

  fun observeCheckpointsForProfile(profileId: String): Flow<List<ExecutionCheckpoint>> =
    _checkpoints.map { list ->
      list.filter { it.profileId == profileId && it.browserSessionId == browserSessionId }
        .sortedByDescending { it.createdAtMillis }
    }

  fun getLatestCheckpointForWorkflow(
    workflowId: String,
    profileId: String,
    tabId: String? = null,
  ): ExecutionCheckpoint? = synchronized(lock) {
    checkpointsById.values
      .filter {
        it.workflowId == workflowId &&
          it.profileId == profileId &&
          it.browserSessionId == browserSessionId &&
          (tabId == null || it.tabId == tabId)
      }
      .maxByOrNull { it.createdAtMillis }
  }

  fun getCheckpoint(checkpointId: String): ExecutionCheckpoint? = synchronized(lock) {
    checkpointsById[checkpointId]
  }

  fun recordCheckpoint(
    context: AutomationContext,
    workflowContext: WorkflowCheckpointContext,
    nextActionIndex: Int,
    totalActions: Int,
    completedActionIds: Set<String>,
    completedConsequentialActionIds: Set<String>,
    completedConditionBlocks: Set<String>,
    actionResults: List<AutomationActionResult>,
    executionVariables: List<UabVariable>,
  ): ExecutionCheckpoint {
    val safeVariables = executionVariables
      .filter { it.scope.isTemporaryExecutionScoped }
      .filter { isVariableSafeForCheckpoint(it.name, it.valueJson) }
      .map { v ->
        RestorableExecutionVariable(
          name = v.name,
          valueJson = v.valueJson,
          scope = v.scope,
          source = v.source,
          description = AutomationResultSerializer.sanitizeSafeMessage(v.description),
        )
      }

    val safeResults = actionResults.map { res ->
      res.copy(
        diagnosticMessage = AutomationResultSerializer.sanitizeSafeMessage(res.diagnosticMessage),
      )
    }

    val checkpoint = ExecutionCheckpoint(
      checkpointId = "chk_${workflowContext.workflowId}_${UUID.randomUUID().toString().take(8)}",
      executionId = context.executionId,
      workflowId = workflowContext.workflowId,
      workflowName = workflowContext.workflowName,
      workflowRevision = workflowContext.workflowRevision,
      compilationFingerprint = workflowContext.compilationFingerprint,
      scriptFingerprints = workflowContext.scriptFingerprints.toMap(),
      profileId = context.profileId,
      tabId = context.tabId,
      browserSessionId = browserSessionId,
      webViewInstanceId = context.webViewInstanceId,
      lastPageUrl = RecorderSensitiveDataGuard.sanitizeUrl(context.currentPageUrl),
      nextActionIndex = nextActionIndex.coerceIn(0, totalActions),
      totalActions = totalActions,
      completedActionIds = completedActionIds.toSet(),
      completedConsequentialActionIds = completedConsequentialActionIds.toSet(),
      completedConditionBlocks = completedConditionBlocks.toSet(),
      completedResults = safeResults,
      restorableVariables = safeVariables,
      createdAtMillis = nowMillis(),
    )

    synchronized(lock) {
      // Keep only the latest checkpoint per (workflowId, profileId, tabId) plus bounded overall map
      val staleKeys = checkpointsById.values
        .filter { it.workflowId == checkpoint.workflowId && it.profileId == checkpoint.profileId && it.tabId == checkpoint.tabId }
        .map { it.checkpointId }
      staleKeys.forEach { checkpointsById.remove(it) }
      checkpointsById[checkpoint.checkpointId] = checkpoint
      while (checkpointsById.size > MAX_IN_SESSION_CHECKPOINTS) {
        val oldestKey = checkpointsById.entries.firstOrNull()?.key ?: break
        checkpointsById.remove(oldestKey)
      }
      _checkpoints.value = checkpointsById.values.toList()
    }
    return checkpoint
  }

  fun validateForRecovery(
    checkpointId: String,
    plan: CompiledWorkflowPlan,
    currentScriptFingerprints: Map<String, String>,
    activeProfileId: String,
    activeTabId: String,
    port: AutomationWebViewPort?,
  ): CheckpointValidationResult {
    val checkpoint = getCheckpoint(checkpointId)
      ?: return CheckpointValidationResult.Rejected(
        code = CheckpointRejectionCode.CHECKPOINT_NOT_FOUND,
        reason = "Checkpoint '$checkpointId' does not exist in this browser session.",
      )

    if (checkpoint.browserSessionId != browserSessionId) {
      return CheckpointValidationResult.Rejected(
        code = CheckpointRejectionCode.SESSION_MISMATCH,
        reason = "Checkpoint belongs to a different browser session and cannot be restored.",
      )
    }
    if (checkpoint.profileId != activeProfileId) {
      return CheckpointValidationResult.Rejected(
        code = CheckpointRejectionCode.PROFILE_MISMATCH,
        reason = "Checkpoint belongs to profile '${checkpoint.profileId}', not active profile '$activeProfileId'.",
      )
    }
    if (port == null || port.isDestroyed) {
      return CheckpointValidationResult.Rejected(
        code = CheckpointRejectionCode.WEBVIEW_DESTROYED,
        reason = "Cannot restore checkpoint because the bound WebView is destroyed or unavailable.",
      )
    }
    if (checkpoint.tabId != activeTabId || checkpoint.webViewInstanceId != port.webViewInstanceId) {
      return CheckpointValidationResult.Rejected(
        code = CheckpointRejectionCode.TAB_OR_WEBVIEW_MISMATCH,
        reason = "Checkpoint belongs to another tab or WebView instance (expected tab=${checkpoint.tabId}, webView=${checkpoint.webViewInstanceId}).",
      )
    }
    if (checkpoint.workflowId != plan.workflowId) {
      return CheckpointValidationResult.Rejected(
        code = CheckpointRejectionCode.WORKFLOW_ID_MISMATCH,
        reason = "Checkpoint workflow '${checkpoint.workflowId}' does not match target workflow '${plan.workflowId}'.",
      )
    }
    if (checkpoint.workflowRevision != plan.sourceRevision) {
      return CheckpointValidationResult.Rejected(
        code = CheckpointRejectionCode.WORKFLOW_REVISION_MISMATCH,
        reason = "Workflow was modified since checkpoint (checkpoint rev ${checkpoint.workflowRevision}, current rev ${plan.sourceRevision}). Re-run from start.",
      )
    }
    if (checkpoint.compilationFingerprint != plan.compilationFingerprint) {
      return CheckpointValidationResult.Rejected(
        code = CheckpointRejectionCode.COMPILATION_FINGERPRINT_MISMATCH,
        reason = "Compiled workflow fingerprint changed since checkpoint; cannot safely resume.",
      )
    }

    // Verify every script referenced at checkpoint time still has an identical fingerprint
    for ((scriptId, expectedFp) in checkpoint.scriptFingerprints) {
      val currentFp = currentScriptFingerprints[scriptId]
      if (currentFp == null || currentFp != expectedFp) {
        return CheckpointValidationResult.Rejected(
          code = CheckpointRejectionCode.SCRIPT_FINGERPRINT_MISMATCH,
          reason = "Referenced script '$scriptId' was modified or removed since checkpoint; cannot safely resume.",
        )
      }
    }

    val actions = plan.compiledActions
    if (checkpoint.nextActionIndex !in 0 until actions.size) {
      return CheckpointValidationResult.Rejected(
        code = CheckpointRejectionCode.INVALID_CHECKPOINT_INDEX,
        reason = "Checkpoint resume index (${checkpoint.nextActionIndex}) is outside workflow bounds (0..${actions.size - 1}).",
      )
    }

    // Strictly verify remaining actions will NEVER replay an already-completed consequential action (or completed action)
    val remainingActions = actions.subList(checkpoint.nextActionIndex, actions.size)
    val replayedConsequential = remainingActions.firstOrNull { it.id in checkpoint.completedConsequentialActionIds }
    if (replayedConsequential != null) {
      return CheckpointValidationResult.Rejected(
        code = CheckpointRejectionCode.CONSEQUENTIAL_REPLAY_BLOCKED,
        reason = "Refused checkpoint recovery because step #${replayedConsequential.sequenceNumber} (${replayedConsequential.actionType.displayName}) is an already-completed consequential action.",
      )
    }
    val replayedAny = remainingActions.firstOrNull { it.id in checkpoint.completedActionIds }
    if (replayedAny != null) {
      return CheckpointValidationResult.Rejected(
        code = CheckpointRejectionCode.DUPLICATE_ACTION_REPLAY_BLOCKED,
        reason = "Refused checkpoint recovery because step #${replayedAny.sequenceNumber} was already completed in this checkpoint.",
      )
    }

    // Re-filter restorable variables on restore (defense-in-depth)
    val safeVars = checkpoint.restorableVariables.filter { isVariableSafeForCheckpoint(it.name, it.valueJson) }
    return CheckpointValidationResult.Valid(
      checkpoint = checkpoint,
      sanitizedVariables = safeVars,
    )
  }

  fun clearCheckpoint(checkpointId: String) {
    synchronized(lock) {
      if (checkpointsById.remove(checkpointId) != null) {
        _checkpoints.value = checkpointsById.values.toList()
      }
    }
  }

  fun clearForWorkflow(workflowId: String, profileId: String) {
    synchronized(lock) {
      val toRemove = checkpointsById.values
        .filter { it.workflowId == workflowId && it.profileId == profileId }
        .map { it.checkpointId }
      if (toRemove.isNotEmpty()) {
        toRemove.forEach { checkpointsById.remove(it) }
        _checkpoints.value = checkpointsById.values.toList()
      }
    }
  }

  fun clearForProfile(profileId: String) {
    synchronized(lock) {
      val toRemove = checkpointsById.values
        .filter { it.profileId == profileId }
        .map { it.checkpointId }
      if (toRemove.isNotEmpty()) {
        toRemove.forEach { checkpointsById.remove(it) }
        _checkpoints.value = checkpointsById.values.toList()
      }
    }
  }

  fun clearAll() {
    synchronized(lock) {
      checkpointsById.clear()
      _checkpoints.value = emptyList()
    }
  }

  companion object {
    private const val MAX_IN_SESSION_CHECKPOINTS = 24

    fun isVariableSafeForCheckpoint(name: String, valueJson: String): Boolean {
      if (name.isBlank()) return false
      if (ExtractionSanitizer.checkValueSafety(null, name).isSensitive) return false
      if (ExtractionSanitizer.checkValueSafety(valueJson, name).isSensitive) return false
      if (RecorderSensitiveDataGuard.containsSensitiveToken(name) ||
        RecorderSensitiveDataGuard.containsSensitiveToken(valueJson)
      ) return false
      if (WorkflowSerializer.containsProhibitedSecrets(valueJson)) return false
      return true
    }

    fun isActionConsequential(action: RecordedActionRecord, safetyGuard: AutomationSafetyGuard): Boolean =
      action.actionType == com.uab.recorder.RecordedActionType.FORM_SUBMIT ||
        safetyGuard.assessConsequentialAction(action).requiresConfirmation
  }
}
