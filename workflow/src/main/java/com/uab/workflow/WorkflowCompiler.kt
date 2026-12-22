package com.uab.workflow

import com.uab.conditions.ConditionExecutionPlanner
import com.uab.conditions.ConditionExpressionParser
import com.uab.conditions.ConditionalPlanResult
import com.uab.core.AppResult
import com.uab.core.UrlNormalizer
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecordingValidator
import com.uab.scripting.ScriptActionExecutionPayload
import com.uab.scripting.ScriptSerializer
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Pure, side-effect-free compiler that transforms a validated Milestone 8 visual workflow DAG
 * into a deterministic, sequential, AutomationExecutionCoordinator-compatible action plan
 * using Milestone 7 IF / ELSE / END_IF control-flow blocks and Milestone 6 / 8 extraction & variable actions.
 */
object WorkflowCompiler {

  suspend fun compile(
    workflow: WorkflowDefinition,
    referenceLookup: WorkflowReferenceLookup? = null,
    compiledAtMillis: Long = System.currentTimeMillis(),
  ): WorkflowCompilationResult {
    currentCoroutineContext().ensureActive()
    val validation = WorkflowGraphValidator.validate(
      workflow = workflow,
      referenceLookup = referenceLookup,
    )
    if (!validation.isValid) {
      return WorkflowCompilationResult.Failure(
        errors = validation.errors.map {
          WorkflowCompilationError(
            code = it.code,
            message = it.message,
            nodeId = it.nodeId,
            connectionId = it.connectionId,
          )
        },
        validationResult = validation,
      )
    }

    val nodesById = workflow.graph.nodes.associateBy { it.id }
    val outgoingByNode = workflow.graph.nodes.associate { it.id to mutableListOf<WorkflowConnection>() }
    workflow.graph.connections.forEach { conn ->
      outgoingByNode[conn.sourceNodeId]?.add(conn)
    }
    val startNode = workflow.graph.nodes.first { it.nodeType == WorkflowNodeType.START }
    val analysis = WorkflowGraphValidator.computeDagReachabilityAndTopo(
      startNodeId = startNode.id,
      nodesById = nodesById,
      outgoingByNode = outgoingByNode,
    )

    val emitted = mutableListOf<RecordedActionRecord>()
    val sourceNodeIdToActionIndices = linkedMapOf<String, MutableList<Int>>()
    val visitedNonEndNodes = linkedSetOf<String>()
    val syntheticRecordingId = "workflow:${workflow.id}"
    var ordinal = 0

    fun recordIndex(nodeId: String, index: Int) {
      sourceNodeIdToActionIndices.getOrPut(nodeId) { mutableListOf() }.add(index)
    }

    fun emitSynthetic(
      nodeId: String,
      actionType: RecordedActionType,
      description: String,
      payload: RecordedActionPayload,
      target: RecordedTargetMetadata = RecordedTargetMetadata(),
      idSuffix: String = "",
    ): Int {
      val idx = emitted.size
      ordinal++
      emitted.add(
        RecordedActionRecord(
          id = "wf_${workflow.id}_${nodeId}_${ordinal}$idSuffix",
          recordingId = syntheticRecordingId,
          sequenceNumber = idx + 1,
          actionType = actionType,
          description = description,
          payload = payload,
          target = target,
          timestampMillis = compiledAtMillis,
        )
      )
      recordIndex(nodeId, idx)
      return idx
    }

    suspend fun compileRegion(
      entryNodeId: String,
      stopNodeId: String?,
      outErrors: MutableList<WorkflowCompilationError>,
    ) {
      var cursor: String? = entryNodeId
      while (cursor != null && cursor != stopNodeId) {
        currentCoroutineContext().ensureActive()
        val node = nodesById[cursor] ?: run {
          outErrors.add(WorkflowCompilationError("MISSING_NODE", "Missing node '$cursor' during compilation."))
          return
        }
        if (node.nodeType == WorkflowNodeType.END || node.nodeType == WorkflowNodeType.NOTE) {
          return
        }
        if (!visitedNonEndNodes.add(node.id)) {
          outErrors.add(
            WorkflowCompilationError(
              code = "DUPLICATE_NODE_COMPILATION",
              message = "Executable node '${node.displayName}' was visited more than once during compilation.",
              nodeId = node.id,
            )
          )
          return
        }
        val out = outgoingByNode[cursor].orEmpty()
        when (node.nodeType) {
          WorkflowNodeType.END,
          WorkflowNodeType.NOTE,
          -> return

          WorkflowNodeType.ACTION -> {
            if (node.enabled) {
              val cfg = node.config as WorkflowNodeConfig.ActionConfig
              val desc = cfg.description.ifBlank { node.displayName }.ifBlank { cfg.actionType.displayName }
              val payloadWithCond = applyOptionalRunCondition(cfg.payload, cfg.effectiveRunCondition())
              emitSynthetic(
                nodeId = node.id,
                actionType = cfg.actionType,
                description = desc,
                payload = payloadWithCond,
                target = cfg.target,
              )
            }
            cursor = out.firstOrNull()?.destinationNodeId
          }

          WorkflowNodeType.EXTRACTION -> {
            if (node.enabled) {
              val cfg = node.config as WorkflowNodeConfig.ExtractionConfig
              val defId = (node.linkedExtractionDefinitionId ?: cfg.extractionDefinitionId).trim()
              val outVar = cfg.outputVariableName.trim().takeIf { it.isNotBlank() }
              val label = node.displayName.ifBlank { cfg.extractionDefinitionName }.ifBlank { "Extract Data" }
              emitSynthetic(
                nodeId = node.id,
                actionType = RecordedActionType.EXTRACT_DATA,
                description = if (outVar != null) "$label -> {{$outVar}}" else label,
                payload = applyOptionalRunCondition(
                  RecordedActionPayload(
                    extractionDefinitionId = defId,
                    extractionOutputVariable = outVar,
                    extractionFailurePolicy = cfg.failurePolicy?.name,
                    notes = node.notes.takeIf { it.isNotBlank() },
                  ),
                  cfg.runCondition,
                ),
              )
            }
            cursor = out.firstOrNull()?.destinationNodeId
          }

          WorkflowNodeType.VARIABLE -> {
            if (node.enabled) {
              val cfg = node.config as WorkflowNodeConfig.VariableConfig
              val op = cfg.toOperation()
              val opJson = WorkflowSerializer.serializeVariableOperation(op)
              val summary = when (op.operation) {
                WorkflowVariableOperationType.SET ->
                  "Set ${op.variableName} = ${op.valueExpression}"
                WorkflowVariableOperationType.INCREMENT ->
                  "Increment ${op.variableName} by ${op.incrementBy}"
                WorkflowVariableOperationType.COPY ->
                  "Copy ${op.variableName} <- ${op.sourceVariablePath}"
              }
              emitSynthetic(
                nodeId = node.id,
                actionType = RecordedActionType.SET_VARIABLE,
                description = node.displayName.ifBlank { summary },
                payload = applyOptionalRunCondition(
                  RecordedActionPayload(
                    variableOperationJson = opJson,
                    notes = node.notes.takeIf { it.isNotBlank() },
                  ),
                  cfg.runCondition,
                ),
              )
            }
            cursor = out.firstOrNull()?.destinationNodeId
          }

          WorkflowNodeType.SCRIPT -> {
            if (node.enabled) {
              val cfg = node.config as WorkflowNodeConfig.ScriptConfig
              val scriptId = (node.linkedScriptId ?: cfg.scriptId).trim()
              val label = node.displayName.ifBlank { cfg.scriptName }.ifBlank { "Execute Script" }
              val actionPayload = ScriptActionExecutionPayload(
                scriptId = scriptId,
                scriptName = cfg.scriptName.ifBlank { label },
                expectedRevision = cfg.boundRevision,
                expectedFingerprint = cfg.boundFingerprint,
                inputVariables = cfg.inputVariables.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                outputMappings = cfg.outputMappings,
                failurePolicy = cfg.failurePolicy,
              )
              val payloadJson = ScriptSerializer().serializeActionPayload(actionPayload)
              emitSynthetic(
                nodeId = node.id,
                actionType = RecordedActionType.EXECUTE_SCRIPT,
                description = "$label (rev ${cfg.boundRevision})",
                payload = applyOptionalRunCondition(
                  RecordedActionPayload(
                    scriptExecutionPayloadJson = payloadJson,
                    notes = node.notes.takeIf { it.isNotBlank() },
                  ),
                  cfg.runCondition,
                ),
                target = RecordedTargetMetadata(
                  tagName = "script",
                  accessibleName = label,
                ),
              )
            }
            cursor = out.firstOrNull()?.destinationNodeId
          }

          WorkflowNodeType.CONDITION -> {
            val cfg = node.config as WorkflowNodeConfig.ConditionConfig
            val trueEdge = out.first { it.connectionType == WorkflowConnectionType.CONDITION_TRUE }
            val falseEdge = out.first { it.connectionType == WorkflowConnectionType.CONDITION_FALSE }
            val t0 = trueEdge.destinationNodeId
            val f0 = falseEdge.destinationNodeId
            val reachTNonEnd = analysis.reach[t0].orEmpty().filterTo(linkedSetOf()) {
              nodesById[it]?.nodeType != WorkflowNodeType.END
            }
            val reachFNonEnd = analysis.reach[f0].orEmpty().filterTo(linkedSetOf()) {
              nodesById[it]?.nodeType != WorkflowNodeType.END
            }
            val commonNonEnd = reachTNonEnd.intersect(reachFNonEnd)
            val mergeNodeId = commonNonEnd.minByOrNull { analysis.topoIndex[it] ?: Int.MAX_VALUE }

            val blockId = "wf_blk_${node.id}_${emitted.size + 1}"
            val condJson = ConditionExpressionParser.serializeDefinition(cfg.conditionDefinition)
            val condSummary = ConditionExpressionParser.formatSummary(cfg.conditionDefinition.root)

            emitSynthetic(
              nodeId = node.id,
              actionType = RecordedActionType.IF,
              description = "IF $condSummary",
              payload = RecordedActionPayload(
                conditionBlockId = blockId,
                conditionExpressionJson = condJson,
                conditionErrorPolicy = cfg.conditionDefinition.errorPolicy.name,
                conditionSummary = condSummary,
              ),
              idSuffix = "_if",
            )

            compileRegion(t0, mergeNodeId, outErrors)
            if (outErrors.isNotEmpty()) return

            val placeholderElseIdx = emitted.size
            // Emit ELSE unconditionally when false branch contains at least one executable step;
            // we emit ELSE first, compile false region, and drop ELSE if nothing was added inside false branch.
            emitSynthetic(
              nodeId = node.id,
              actionType = RecordedActionType.ELSE,
              description = "ELSE",
              payload = RecordedActionPayload(conditionBlockId = blockId),
              idSuffix = "_else",
            )
            val afterElseHeaderSize = emitted.size
            compileRegion(f0, mergeNodeId, outErrors)
            if (outErrors.isNotEmpty()) return

            if (emitted.size == afterElseHeaderSize) {
              // False branch emitted 0 executable actions (e.g., direct skip to merge/END or all disabled)
              emitted.removeAt(placeholderElseIdx)
              sourceNodeIdToActionIndices[node.id]?.remove(placeholderElseIdx)
            }

            emitSynthetic(
              nodeId = node.id,
              actionType = RecordedActionType.END_IF,
              description = "END IF",
              payload = RecordedActionPayload(conditionBlockId = blockId),
              idSuffix = "_endif",
            )

            cursor = mergeNodeId
            if (cursor == stopNodeId) return
          }

          WorkflowNodeType.START -> {
            cursor = out.firstOrNull()?.destinationNodeId
          }
        }
      }
    }

    val startEdge = outgoingByNode[startNode.id]?.firstOrNull()
    val compilationErrors = mutableListOf<WorkflowCompilationError>()
    if (startEdge != null) {
      compileRegion(startEdge.destinationNodeId, stopNodeId = null, outErrors = compilationErrors)
    }
    if (compilationErrors.isNotEmpty()) {
      return WorkflowCompilationResult.Failure(compilationErrors, validation)
    }

    // Node accounting invariant: every enabled executable node must be represented in sourceNodeIdToActionIndices
    // and compiledActions without silent omission or duplication, and disabled nodes must never be emitted.
    for (node in workflow.graph.nodes) {
      val isExecutableNode = node.nodeType == WorkflowNodeType.ACTION ||
        node.nodeType == WorkflowNodeType.EXTRACTION ||
        node.nodeType == WorkflowNodeType.VARIABLE ||
        node.nodeType == WorkflowNodeType.SCRIPT ||
        node.nodeType == WorkflowNodeType.CONDITION
      if (!isExecutableNode) continue
      val indices = sourceNodeIdToActionIndices[node.id].orEmpty()
      if (!node.enabled) {
        if (indices.isNotEmpty()) {
          return WorkflowCompilationResult.Failure(
            errors = listOf(
              WorkflowCompilationError(
                code = "DISABLED_NODE_EMITTED",
                message = "Disabled node '${node.displayName}' was unexpectedly emitted into the compiled plan.",
                nodeId = node.id,
              )
            ),
            validationResult = validation,
          )
        }
      } else {
        if (node.id !in visitedNonEndNodes || indices.isEmpty() || indices.any { it !in 0 until emitted.size }) {
          return WorkflowCompilationResult.Failure(
            errors = listOf(
              WorkflowCompilationError(
                code = "UNCOMPILED_EXECUTABLE_NODE",
                message = "Enabled executable node '${node.displayName}' could not be lowered into the sequential action plan.",
                nodeId = node.id,
              )
            ),
            validationResult = validation,
          )
        }
        val expectedCountValid = if (node.nodeType == WorkflowNodeType.CONDITION) {
          indices.size == 2 || indices.size == 3
        } else {
          indices.size == 1
        }
        if (!expectedCountValid) {
          return WorkflowCompilationResult.Failure(
            errors = listOf(
              WorkflowCompilationError(
                code = "DUPLICATE_NODE_COMPILATION",
                message = "Enabled executable node '${node.displayName}' produced unexpected action count (${indices.size}).",
                nodeId = node.id,
              )
            ),
            validationResult = validation,
          )
        }
      }
    }

    if (emitted.size > WorkflowLimits.MAX_COMPILED_ACTIONS) {
      return WorkflowCompilationResult.Failure(
        errors = listOf(
          WorkflowCompilationError(
            code = "COMPILED_ACTION_LIMIT_EXCEEDED",
            message = "Compiled plan produces ${emitted.size} actions, exceeding maximum limit (${WorkflowLimits.MAX_COMPILED_ACTIONS}).",
          )
        ),
        validationResult = validation,
      )
    }

    // Re-index deterministic sequenceNumbers 1..N and validate each action through Milestone 4–7 validators
    val finalActions = mutableListOf<RecordedActionRecord>()
    for ((idx, rawAction) in emitted.withIndex()) {
      currentCoroutineContext().ensureActive()
      val reindexed = rawAction.copy(sequenceNumber = idx + 1)
      when (val actionVal = RecordingValidator.validateAction(reindexed)) {
        is AppResult.Failure -> {
          return WorkflowCompilationResult.Failure(
            errors = listOf(
              WorkflowCompilationError(
                code = "COMPILED_ACTION_INVALID",
                message = "Compiled step #${idx + 1} failed validation: ${actionVal.error.message}",
              )
            ),
            validationResult = validation,
          )
        }
        is AppResult.Success -> finalActions.add(actionVal.value)
      }
    }

    // Verify compiled plan with Milestone 7 ConditionExecutionPlanner
    when (val condPlan = ConditionExecutionPlanner.validateAndPlan(finalActions)) {
      is ConditionalPlanResult.Invalid -> {
        return WorkflowCompilationResult.Failure(
          errors = condPlan.issues.map {
            WorkflowCompilationError(code = it.code, message = it.message)
          },
          validationResult = validation,
        )
      }
      is ConditionalPlanResult.Valid -> Unit
    }

    val configuredStartUrl = (startNode.config as? WorkflowNodeConfig.StartConfig)
      ?.startUrl
      ?.trim()
      ?.takeIf { UrlNormalizer.isValidHttpOrHttpsUrl(it) }
    val resolvedStartUrl = configuredStartUrl
      ?: finalActions
        .firstOrNull { UrlNormalizer.isValidHttpOrHttpsUrl(it.payload.pageUrl) }
        ?.payload
        ?.pageUrl
        ?.trim()
        .orEmpty()

    val fingerprint = computeFingerprint(
      workflow = workflow,
      startUrl = resolvedStartUrl,
      actions = finalActions,
      sourceNodeMap = sourceNodeIdToActionIndices,
    )

    return WorkflowCompilationResult.Success(
      CompiledWorkflowPlan(
        workflowId = workflow.id,
        workflowName = workflow.name,
        profileId = workflow.profileId,
        sourceRevision = workflow.revision,
        compiledActions = finalActions,
        sourceNodeIdToActionIndices = sourceNodeIdToActionIndices.mapValues { it.value.toList() },
        warnings = validation.warnings,
        compilationFingerprint = fingerprint,
        compiledAtMillis = compiledAtMillis,
        startUrl = resolvedStartUrl,
      )
    )
  }

  private fun applyOptionalRunCondition(
    payload: RecordedActionPayload,
    runCondition: com.uab.conditions.ConditionDefinition?,
  ): RecordedActionPayload {
    if (runCondition == null) {
      return payload.copy(
        conditionExpressionJson = null,
        conditionSummary = null,
        conditionErrorPolicy = null,
      )
    }
    val summary = ConditionExpressionParser.formatSummary(runCondition.root)
    val json = ConditionExpressionParser.serializeDefinition(runCondition.copy(summary = summary))
    return payload.copy(
      conditionExpressionJson = json,
      conditionSummary = summary,
      conditionErrorPolicy = runCondition.errorPolicy.name,
    )
  }

  private fun computeFingerprint(
    workflow: WorkflowDefinition,
    startUrl: String,
    actions: List<RecordedActionRecord>,
    sourceNodeMap: Map<String, List<Int>>,
  ): String {
    val sb = StringBuilder()
    sb.append("id=").append(workflow.id)
      .append("|profile=").append(workflow.profileId)
      .append("|rev=").append(workflow.revision)
      .append("|schema=").append(workflow.schemaVersion)
      .append("|name=").append(workflow.name)
      .append("|startUrl=").append(startUrl)
      .append("|count=").append(actions.size)
    actions.forEach { a ->
      val t = a.target
      val p = a.payload
      sb.append("|#").append(a.sequenceNumber)
        .append(':').append(a.actionType.name)
        .append(':').append(a.description)
        .append(":ps=").append(t.primarySelector?.type.orEmpty()).append('=').append(t.primarySelector?.value.orEmpty())
        .append(":as=").append(t.alternativeSelectors.joinToString(",") { "${it.type}=${it.value}" })
        .append(":tag=").append(t.tagName).append('/').append(t.elementCategory)
        .append(":id=").append(t.elementId.orEmpty())
        .append(":name=").append(t.nameAttribute.orEmpty())
        .append(":acc=").append(t.accessibleName.orEmpty())
        .append(":frame=").append(t.frameId.orEmpty()).append('/').append(t.framePath.joinToString(">"))
        .append(":shadow=").append(t.shadowHostSelectors.joinToString(">"))
        .append(":attrs=").append(t.stableAttributes.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" })
        .append(":in=").append(p.inputText.orEmpty())
        .append(":optV=").append(p.selectedOptionValue.orEmpty())
        .append(":optL=").append(p.selectedOptionLabel.orEmpty())
        .append(":chk=").append(p.checkedState?.toString().orEmpty())
        .append(":scr=").append(p.scrollDeltaX ?: 0).append(',').append(p.scrollDeltaY ?: 0)
        .append(',').append(p.scrollTargetX ?: 0).append(',').append(p.scrollTargetY ?: 0)
        .append(":wait=").append(p.waitTimeoutMillis ?: 0L)
        .append(":form=").append(p.formMethod.orEmpty()).append('@').append(p.formAction.orEmpty())
        .append(":ext=").append(p.extractionDefinitionId.orEmpty())
        .append("->").append(p.extractionOutputVariable.orEmpty())
        .append('/').append(p.extractionFailurePolicy.orEmpty())
        .append(":cond=").append(p.conditionBlockId.orEmpty())
        .append('/').append(p.conditionErrorPolicy.orEmpty())
        .append('/').append(p.conditionExpressionJson.orEmpty())
        .append(":var=").append(p.variableOperationJson.orEmpty())
        .append(":script=").append(p.scriptExecutionPayloadJson.orEmpty())
    }
    sourceNodeMap.entries.sortedBy { it.key }.forEach { (nodeId, indices) ->
      sb.append("|map:").append(nodeId).append('=').append(indices.joinToString(","))
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(sb.toString().toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
  }
}
