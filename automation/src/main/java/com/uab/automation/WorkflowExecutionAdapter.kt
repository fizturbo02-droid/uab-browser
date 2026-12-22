package com.uab.automation

import com.uab.core.AppResult
import com.uab.core.UabError
import com.uab.extraction.ExtractionRepository
import com.uab.recorder.RecordedActionRepository
import com.uab.recorder.RecordedActionType
import com.uab.scripting.ScriptRepository
import com.uab.scripting.ScriptSerializer
import com.uab.workflow.CompiledWorkflowPlan
import com.uab.workflow.WorkflowCompilationError
import com.uab.workflow.WorkflowCompilationResult
import com.uab.workflow.WorkflowCompiler
import com.uab.workflow.WorkflowDefinition
import com.uab.workflow.WorkflowDiagnosticEventType
import com.uab.workflow.WorkflowDiagnostics
import com.uab.workflow.WorkflowExecutionReference
import com.uab.workflow.WorkflowReferenceLookup
import com.uab.workflow.WorkflowRepository
import com.uab.workflow.WorkflowValidationResult

data class WorkflowExecutionPreparationReport(
  val workflow: WorkflowDefinition,
  val plan: CompiledWorkflowPlan?,
  val validationResult: WorkflowValidationResult,
  val executionValidationReport: RecordingExecutionValidationReport?,
  val compilationErrors: List<WorkflowCompilationError> = emptyList(),
  val reference: WorkflowExecutionReference? = null,
  val isReadyToRun: Boolean = false,
  val blockingMessage: String? = null,
  val startActionIndex: Int = 0,
  val startNodeName: String? = null,
)

/**
 * Room-backed reference verifier for saved recordings, actions, extraction definitions,
 * and UAB scripts (including script revision and source fingerprint binding) referenced by visual workflow nodes.
 */
class RepositoryWorkflowReferenceLookup(
  private val recordingRepository: RecordedActionRepository,
  private val extractionRepository: ExtractionRepository,
  private val scriptRepository: ScriptRepository? = null,
) : WorkflowReferenceLookup {
  override suspend fun recordingExists(recordingId: String): Boolean =
    recordingRepository.getRecordingDraft(recordingId) != null

  override suspend fun actionExists(recordingId: String, actionId: String): Boolean {
    val draft = recordingRepository.getRecordingDraft(recordingId) ?: return false
    return draft.actions.any { it.id == actionId }
  }

  override suspend fun extractionExists(extractionDefinitionId: String): Boolean =
    extractionRepository.getDefinition(extractionDefinitionId) != null

  override suspend fun scriptExists(scriptId: String): Boolean =
    scriptRepository?.getScriptById(scriptId) != null

  override suspend fun getScriptRevisionAndFingerprint(scriptId: String): Pair<Int, String>? =
    scriptRepository?.getScriptById(scriptId)?.let { it.revision to it.sourceFingerprint }
}

/**
 * Translates saved visual workflows through WorkflowCompiler into CompiledWorkflowPlan and hands off
 * validated execution exclusively to AutomationExecutionCoordinator (single execution engine).
 */
class WorkflowExecutionAdapter(
  private val workflowRepository: WorkflowRepository,
  private val executionCoordinator: AutomationExecutionCoordinator,
  private val referenceLookup: WorkflowReferenceLookup? = null,
  private val diagnostics: WorkflowDiagnostics = WorkflowDiagnostics(),
) {
  suspend fun prepareWorkflowExecution(
    workflowId: String,
    expectedRevision: Int? = null,
    activeProfileId: String,
    activeTabId: String?,
    config: AutomationExecutionConfig = AutomationExecutionConfig(),
    startFromNodeId: String? = null,
  ): AppResult<WorkflowExecutionPreparationReport> {
    val workflow = workflowRepository.getWorkflow(workflowId)
      ?: return AppResult.Failure(UabError.Validation("Workflow ($workflowId) was not found."))

    if (expectedRevision != null && workflow.revision != expectedRevision) {
      val msg = "Workflow '${workflow.name}' revision mismatch (expected rev $expectedRevision, found rev ${workflow.revision})."
      diagnostics.record(
        eventType = WorkflowDiagnosticEventType.WORKFLOW_EXECUTION_REJECTED_OUTDATED_REVISION,
        workflowId = workflow.id,
        profileId = workflow.profileId,
        revision = workflow.revision,
        message = msg,
        isError = true,
      )
      return AppResult.Failure(UabError.Validation(msg))
    }

    // Workflows are universal across all profiles and can run in any active profile.

    return when (val compiled = WorkflowCompiler.compile(workflow, referenceLookup)) {
      is WorkflowCompilationResult.Failure -> {
        val summary = compiled.errors.firstOrNull()?.message ?: "Workflow validation failed."
        AppResult.Success(
          WorkflowExecutionPreparationReport(
            workflow = workflow,
            plan = null,
            validationResult = compiled.validationResult,
            executionValidationReport = null,
            compilationErrors = compiled.errors,
            reference = null,
            isReadyToRun = false,
            blockingMessage = summary,
          )
        )
      }
      is WorkflowCompilationResult.Success -> {
        val plan = compiled.plan
        val execReport = executionCoordinator.validateCompiledWorkflowPlan(
          plan = plan,
          profileId = activeProfileId,
          tabId = activeTabId,
          config = config,
        )
        val resolvedStartActionIndex: Int
        val resolvedStartNodeName: String?
        val startNodeError: String?
        if (startFromNodeId != null) {
          val nodeIndices = plan.sourceNodeIdToActionIndices[startFromNodeId].orEmpty()
          val firstIndex = nodeIndices.minOrNull()
          val node = workflow.graph.nodes.firstOrNull { it.id == startFromNodeId }
          if (firstIndex == null) {
            resolvedStartActionIndex = 0
            resolvedStartNodeName = node?.displayName
            startNodeError = "Selected step '${node?.displayName ?: startFromNodeId}' is not an executable step in this workflow."
          } else {
            resolvedStartActionIndex = firstIndex.coerceIn(0, (plan.compiledActions.size - 1).coerceAtLeast(0))
            resolvedStartNodeName = node?.displayName
            startNodeError = null
          }
        } else {
          resolvedStartActionIndex = 0
          resolvedStartNodeName = null
          startNodeError = null
        }
        val blockingMsg = startNodeError ?: execReport.blockingIssues.firstOrNull()?.message
        val isReady = startNodeError == null && execReport.isValid
        val reference = WorkflowExecutionReference(
          workflowId = workflow.id,
          workflowName = workflow.name,
          profileId = activeProfileId,
          revision = workflow.revision,
          compilationFingerprint = plan.compilationFingerprint,
          compiledActionCount = plan.compiledActions.size,
          compiledAtMillis = plan.compiledAtMillis,
        )
        if (isReady) {
          val startNote = if (resolvedStartActionIndex > 0) " starting from step #${resolvedStartActionIndex + 1}" else ""
          diagnostics.record(
            eventType = WorkflowDiagnosticEventType.WORKFLOW_EXECUTION_PREPARED,
            workflowId = workflow.id,
            profileId = activeProfileId,
            revision = workflow.revision,
            message = "Prepared '${workflow.name}' rev ${workflow.revision} (${plan.compiledActions.size} steps, ${execReport.consequentialStepNumbers.size} consequential)$startNote.",
          )
        }
        AppResult.Success(
          WorkflowExecutionPreparationReport(
            workflow = workflow,
            plan = plan,
            validationResult = WorkflowValidationResult(plan.warnings),
            executionValidationReport = execReport,
            reference = reference,
            isReadyToRun = isReady,
            blockingMessage = blockingMsg,
            startActionIndex = resolvedStartActionIndex,
            startNodeName = resolvedStartNodeName,
          )
        )
      }
    }
  }

  suspend fun startPreparedWorkflow(
    preparation: WorkflowExecutionPreparationReport,
    activeProfileId: String,
    activeTabId: String,
    config: AutomationExecutionConfig = AutomationExecutionConfig(),
  ): AppResult<String> {
    val plan = preparation.plan
      ?: return AppResult.Failure(
        UabError.Validation(preparation.blockingMessage ?: "Workflow is not compiled.")
      )
    if (!preparation.isReadyToRun) {
      return AppResult.Failure(
        UabError.Validation(preparation.blockingMessage ?: "Workflow pre-flight execution validation failed.")
      )
    }

    val latest = workflowRepository.getWorkflow(preparation.workflow.id)
      ?: return AppResult.Failure(UabError.Validation("Workflow '${preparation.workflow.name}' no longer exists."))
    if (latest.revision != plan.sourceRevision) {
      val msg = "Refused stale workflow run (compiled rev ${plan.sourceRevision}, saved rev ${latest.revision})."
      diagnostics.record(
        eventType = WorkflowDiagnosticEventType.WORKFLOW_EXECUTION_REJECTED_OUTDATED_REVISION,
        workflowId = latest.id,
        profileId = latest.profileId,
        revision = latest.revision,
        message = msg,
        isError = true,
      )
      return AppResult.Failure(UabError.Validation(msg))
    }

    val scriptFingerprints = linkedMapOf<String, String>()
    if (referenceLookup != null) {
      val scriptSerializer = ScriptSerializer()
      for (action in plan.compiledActions) {
        if (action.actionType == RecordedActionType.EXECUTE_SCRIPT) {
          val parsed = scriptSerializer.deserializeActionPayload(action.payload.scriptExecutionPayloadJson)
          if (parsed is AppResult.Failure) {
            return AppResult.Failure(parsed.error)
          }
          val payload = (parsed as AppResult.Success).value
          if (!referenceLookup.scriptExists(payload.scriptId)) {
            val msg = "Refused workflow run: referenced script '${payload.scriptName.ifBlank { payload.scriptId }}' no longer exists."
            diagnostics.record(
              eventType = WorkflowDiagnosticEventType.WORKFLOW_EXECUTION_REJECTED_OUTDATED_REVISION,
              workflowId = latest.id,
              profileId = latest.profileId,
              revision = latest.revision,
              message = msg,
              isError = true,
            )
            return AppResult.Failure(UabError.Validation(msg))
          }
          val revAndFp = referenceLookup.getScriptRevisionAndFingerprint(payload.scriptId)
          if (revAndFp != null) {
            val (currentRev, currentFp) = revAndFp
            val revChanged = currentRev != payload.expectedRevision
            val fpChanged = payload.expectedFingerprint.isNotBlank() && currentFp != payload.expectedFingerprint
            if (revChanged || fpChanged) {
              val msg = "Refused workflow run: script '${payload.scriptName.ifBlank { payload.scriptId }}' was modified (compiled rev ${payload.expectedRevision}, current rev $currentRev). Rebind and recompile workflow."
              diagnostics.record(
                eventType = WorkflowDiagnosticEventType.WORKFLOW_EXECUTION_REJECTED_OUTDATED_REVISION,
                workflowId = latest.id,
                profileId = latest.profileId,
                revision = latest.revision,
                message = msg,
                isError = true,
              )
              return AppResult.Failure(UabError.Validation(msg))
            }
            scriptFingerprints[payload.scriptId] = currentFp
          }
        }
      }
    }

    val startResult = executionCoordinator.startCompiledPlanExecution(
      plan = plan,
      profileId = activeProfileId,
      tabId = activeTabId,
      config = config,
      scriptFingerprints = scriptFingerprints,
      startActionIndex = preparation.startActionIndex,
    )
    when (startResult) {
      is AppResult.Success -> {
        val fromSuffix = if (preparation.startActionIndex > 0) " from step #${preparation.startActionIndex + 1}" else ""
        diagnostics.record(
          eventType = WorkflowDiagnosticEventType.WORKFLOW_EXECUTION_STARTED,
          workflowId = latest.id,
          profileId = activeProfileId,
          revision = plan.sourceRevision,
          message = "Started execution ${startResult.value} for '${latest.name}' rev ${plan.sourceRevision} (${plan.compiledActions.size} actions)$fromSuffix.",
        )
      }
      is AppResult.Failure -> {
        diagnostics.record(
          eventType = WorkflowDiagnosticEventType.WORKFLOW_COMPILATION_FAILED,
          workflowId = latest.id,
          profileId = activeProfileId,
          revision = plan.sourceRevision,
          message = "Workflow execution launch rejected: ${startResult.error.message}",
          isError = true,
        )
      }
    }
    return startResult
  }

  suspend fun prepareAndStartWorkflow(
    workflowId: String,
    expectedRevision: Int? = null,
    activeProfileId: String,
    activeTabId: String,
    config: AutomationExecutionConfig = AutomationExecutionConfig(),
  ): AppResult<String> {
    val prepRes = prepareWorkflowExecution(
      workflowId = workflowId,
      expectedRevision = expectedRevision,
      activeProfileId = activeProfileId,
      activeTabId = activeTabId,
      config = config,
    )
    if (prepRes is AppResult.Failure) return prepRes
    val prep = (prepRes as AppResult.Success).value
    return startPreparedWorkflow(prep, activeProfileId, activeTabId, config)
  }

  fun getLatestCheckpoint(
    workflowId: String,
    profileId: String,
    tabId: String? = null,
  ): ExecutionCheckpoint? = executionCoordinator.checkpointManager.getLatestCheckpointForWorkflow(
    workflowId = workflowId,
    profileId = profileId,
    tabId = tabId,
  )

  fun observeCheckpointsForProfile(profileId: String) =
    executionCoordinator.checkpointManager.observeCheckpointsForProfile(profileId)

  suspend fun resumeWorkflowFromCheckpoint(
    checkpointId: String,
    workflowId: String,
    activeProfileId: String,
    activeTabId: String,
    config: AutomationExecutionConfig = AutomationExecutionConfig(),
  ): AppResult<String> {
    val prepRes = prepareWorkflowExecution(
      workflowId = workflowId,
      expectedRevision = null,
      activeProfileId = activeProfileId,
      activeTabId = activeTabId,
      config = config,
    )
    if (prepRes is AppResult.Failure) return prepRes
    val prep = (prepRes as AppResult.Success).value
    val plan = prep.plan
      ?: return AppResult.Failure(UabError.Validation(prep.blockingMessage ?: "Workflow could not be compiled for checkpoint recovery."))

    val liveScriptFingerprints = linkedMapOf<String, String>()
    if (referenceLookup != null) {
      val scriptSerializer = ScriptSerializer()
      for (action in plan.compiledActions) {
        if (action.actionType == RecordedActionType.EXECUTE_SCRIPT) {
          val parsed = scriptSerializer.deserializeActionPayload(action.payload.scriptExecutionPayloadJson)
          if (parsed is AppResult.Success) {
            val sid = parsed.value.scriptId
            referenceLookup.getScriptRevisionAndFingerprint(sid)?.let { (_, fp) ->
              liveScriptFingerprints[sid] = fp
            }
          }
        }
      }
    }

    return executionCoordinator.resumeFromCheckpoint(
      checkpointId = checkpointId,
      plan = plan,
      currentScriptFingerprints = liveScriptFingerprints,
      profileId = activeProfileId,
      tabId = activeTabId,
      config = config,
    )
  }

  suspend fun recordWorkflowExecutionOutcome(
    workflowId: String,
    profileId: String,
    revision: Int,
    state: AutomationExecutionState,
  ) {
    if (!state.status.isTerminal()) return
    diagnostics.record(
      eventType = WorkflowDiagnosticEventType.WORKFLOW_EXECUTION_COMPLETED,
      workflowId = workflowId,
      profileId = profileId,
      revision = revision,
      message = "Workflow execution ${state.executionId.orEmpty()} finished with status ${state.status.name} (${state.successfulActionCount}/${state.totalActions} succeeded).",
      isError = state.status == AutomationExecutionStatus.FAILED,
    )
  }
}
