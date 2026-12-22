package com.uab.workflow

import com.uab.core.AppResult
import com.uab.core.UabError
import com.uab.core.UrlNormalizer
import com.uab.recorder.RecorderSensitiveDataGuard
import com.uab.storage.entities.WorkflowGraphConnectionEntity
import com.uab.storage.entities.WorkflowGraphDefinitionEntity
import com.uab.storage.entities.WorkflowGraphNodeEntity
import com.uab.storage.entities.WorkflowGraphRevisionEntity
import com.uab.storage.repository.WorkflowPersistenceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Domain repository & manager for Milestone 8 visual workflows.
 * Implements Room-backed persistence, revision tracking, duplication with remapped IDs,
 * strict import/export validation, and diagnostics without modifying referenced recordings/extractions.
 */
class WorkflowRepository(
  private val persistence: WorkflowPersistenceRepository,
  private val diagnostics: WorkflowDiagnostics = WorkflowDiagnostics(),
  private val referenceLookup: WorkflowReferenceLookup? = null,
) : WorkflowManager {

  private val idListJson = Json { isLenient = false }

  override val workflows: Flow<List<WorkflowDefinition>> =
    persistence.observeAllWorkflows().map { entities ->
      entities.mapNotNull { entity ->
        getWorkflow(entity.id)
      }
    }

  fun observeWorkflowMetadataForProfile(profileId: String): Flow<List<WorkflowMetadata>> =
    persistence.observeWorkflowsForProfile(profileId).map { list ->
      list.map { it.toMetadata() }
    }

  fun observeAllWorkflowMetadata(): Flow<List<WorkflowMetadata>> =
    persistence.observeAllWorkflows().map { list ->
      list.map { it.toMetadata() }
    }

  fun observeDiagnosticEvents() = diagnostics.events

  suspend fun createWorkflow(
    name: String,
    description: String = "",
    profileId: String,
    startUrl: String = "",
  ): AppResult<WorkflowDefinition> {
    val safeName = name.trim()
    if (safeName.isBlank() || safeName.length > WorkflowLimits.MAX_NAME_LENGTH) {
      return AppResult.Failure(
        UabError.Validation("Workflow name must be 1..${WorkflowLimits.MAX_NAME_LENGTH} characters.")
      )
    }
    if (profileId.isBlank()) {
      return AppResult.Failure(UabError.Validation("Workflow must be associated with a profile."))
    }
    if (WorkflowSerializer.containsProhibitedSecrets(safeName) ||
      WorkflowSerializer.containsProhibitedSecrets(description) ||
      WorkflowSerializer.containsProhibitedSecrets(startUrl)
    ) {
      return AppResult.Failure(
        UabError.Validation("Workflow metadata cannot contain passwords, tokens, or credentials.")
      )
    }
    val normalizedStartUrl = if (startUrl.isBlank()) {
      ""
    } else {
      UrlNormalizer.normalizeStartUrl(startUrl)
        ?: return AppResult.Failure(
          UabError.Validation("Start website address must be a valid full http:// or https:// URL.")
        )
    }

    val starter = WorkflowGraphValidator.createStarterWorkflow(
      name = safeName,
      description = RecorderSensitiveDataGuard.sanitizeText(description, WorkflowLimits.MAX_DESCRIPTION_LENGTH),
      profileId = profileId,
      startUrl = RecorderSensitiveDataGuard.sanitizeUrl(normalizedStartUrl),
    )
    val compiled = WorkflowCompiler.compile(starter, referenceLookup)
    val fingerprint = (compiled as? WorkflowCompilationResult.Success)?.plan?.compilationFingerprint
    val finalDef = starter.copy(
      lastCompiledFingerprint = fingerprint,
      lastCompiledRevision = if (fingerprint != null) starter.revision else null,
    )

    val persistRes = persistDefinition(finalDef, recordRevision = true, snapshotSummary = "Created starter workflow")
    if (persistRes is AppResult.Failure) return persistRes

    diagnostics.record(
      eventType = WorkflowDiagnosticEventType.WORKFLOW_CREATED,
      workflowId = finalDef.id,
      profileId = finalDef.profileId,
      revision = finalDef.revision,
      message = "Created workflow '${finalDef.name}' (${finalDef.graph.nodes.size} nodes).",
    )
    return AppResult.Success(finalDef)
  }

  suspend fun getWorkflow(workflowId: String): WorkflowDefinition? {
    val agg = persistence.getWorkflowAggregate(workflowId) ?: return null
    val nodes = mutableListOf<WorkflowNode>()
    for (n in agg.nodes) {
      val nodeType = WorkflowNodeType.entries.firstOrNull { it.name == n.nodeType } ?: return null
      val cfgRes = WorkflowSerializer.deserializeNodeConfig(nodeType, n.configJson)
      if (cfgRes is AppResult.Failure) return null
      val cfg = (cfgRes as AppResult.Success).value
      nodes.add(
        WorkflowNode(
          id = n.id,
          nodeType = nodeType,
          displayName = n.displayName,
          position = WorkflowNodePosition(n.posX, n.posY),
          configSchemaVersion = n.configSchemaVersion,
          config = cfg,
          linkedRecordingId = n.linkedRecordingId,
          linkedActionId = n.linkedActionId,
          linkedExtractionDefinitionId = n.linkedExtractionDefinitionId,
          linkedScriptId = n.linkedScriptId,
          enabled = n.enabled,
          notes = n.notes,
          orderHint = n.orderHint,
        )
      )
    }
    val connections = agg.connections.mapNotNull { c ->
      val type = WorkflowConnectionType.entries.firstOrNull { it.name == c.connectionType }
        ?: return@mapNotNull null
      WorkflowConnection(
        id = c.id,
        sourceNodeId = c.sourceNodeId,
        sourcePortId = c.sourcePortId,
        destinationNodeId = c.destinationNodeId,
        destinationPortId = c.destinationPortId,
        connectionType = type,
      )
    }
    val endIds = runCatching {
      idListJson.decodeFromString<List<String>>(agg.definition.endNodeIdsJson)
    }.getOrDefault(nodes.filter { it.nodeType == WorkflowNodeType.END }.map { it.id })

    return WorkflowDefinition(
      id = agg.definition.id,
      name = agg.definition.name,
      description = agg.definition.description,
      profileId = agg.definition.profileId,
      schemaVersion = agg.definition.schemaVersion,
      revision = agg.definition.revision,
      createdAtMillis = agg.definition.createdAtMillis,
      updatedAtMillis = agg.definition.updatedAtMillis,
      graph = WorkflowGraph(nodes = nodes, connections = connections),
      startNodeId = agg.definition.startNodeId ?: nodes.firstOrNull { it.nodeType == WorkflowNodeType.START }?.id,
      endNodeIds = endIds,
      lastCompiledFingerprint = agg.definition.lastCompiledFingerprint,
      lastCompiledRevision = agg.definition.lastCompiledRevision,
    )
  }

  override suspend fun saveWorkflow(workflow: WorkflowDefinition): AppResult<Unit> {
    return when (val saved = saveWorkflowDraft(workflow, recordRevision = true)) {
      is AppResult.Failure -> saved
      is AppResult.Success -> AppResult.Success(Unit)
    }
  }

  suspend fun saveWorkflowDraft(
    workflow: WorkflowDefinition,
    recordRevision: Boolean = true,
    snapshotSummary: String = "Updated workflow graph",
  ): AppResult<WorkflowDefinition> {
    val safeName = workflow.name.trim()
    if (safeName.isBlank() || safeName.length > WorkflowLimits.MAX_NAME_LENGTH) {
      return AppResult.Failure(
        UabError.Validation("Workflow name must be 1..${WorkflowLimits.MAX_NAME_LENGTH} characters.")
      )
    }
    if (workflow.profileId.isBlank()) {
      return AppResult.Failure(UabError.Validation("Workflow must specify a profileId."))
    }
    if (WorkflowSerializer.containsProhibitedSecrets(safeName) ||
      WorkflowSerializer.containsProhibitedSecrets(workflow.description)
    ) {
      return AppResult.Failure(
        UabError.Validation("Workflow metadata cannot contain passwords, tokens, cookies, or credentials.")
      )
    }
    if (workflow.graph.nodes.size > WorkflowLimits.MAX_NODES ||
      workflow.graph.connections.size > WorkflowLimits.MAX_CONNECTIONS
    ) {
      return AppResult.Failure(
        UabError.Validation("Workflow exceeds node (${WorkflowLimits.MAX_NODES}) or connection (${WorkflowLimits.MAX_CONNECTIONS}) limits.")
      )
    }

    val existing = persistence.getWorkflowAggregate(workflow.id)?.definition
    val nextRevision = if (existing != null) maxOf(existing.revision + 1, workflow.revision) else workflow.revision.coerceAtLeast(1)
    val now = System.currentTimeMillis()
    val startId = workflow.graph.nodes.firstOrNull { it.nodeType == WorkflowNodeType.START }?.id
    val endIds = workflow.graph.nodes.filter { it.nodeType == WorkflowNodeType.END }.map { it.id }

    val candidate = workflow.copy(
      name = safeName,
      description = RecorderSensitiveDataGuard.sanitizeText(workflow.description, WorkflowLimits.MAX_DESCRIPTION_LENGTH),
      revision = nextRevision,
      createdAtMillis = existing?.createdAtMillis ?: workflow.createdAtMillis,
      updatedAtMillis = now,
      startNodeId = startId,
      endNodeIds = endIds,
    )

    val compiled = WorkflowCompiler.compile(candidate, referenceLookup)
    val compiledPlan = (compiled as? WorkflowCompilationResult.Success)?.plan
    val finalDef = candidate.copy(
      lastCompiledFingerprint = compiledPlan?.compilationFingerprint,
      lastCompiledRevision = compiledPlan?.sourceRevision,
    )

    val persistRes = persistDefinition(
      workflow = finalDef,
      recordRevision = recordRevision,
      snapshotSummary = snapshotSummary,
    )
    if (persistRes is AppResult.Failure) return persistRes

    diagnostics.record(
      eventType = WorkflowDiagnosticEventType.WORKFLOW_UPDATED,
      workflowId = finalDef.id,
      profileId = finalDef.profileId,
      revision = finalDef.revision,
      message = "Saved '${finalDef.name}' rev ${finalDef.revision} (${finalDef.graph.nodes.size} nodes, ${finalDef.graph.connections.size} connections).",
    )
    return AppResult.Success(finalDef)
  }

  suspend fun renameWorkflow(
    workflowId: String,
    newName: String,
    newDescription: String? = null,
  ): AppResult<WorkflowDefinition> {
    val current = getWorkflow(workflowId)
      ?: return AppResult.Failure(UabError.Validation("Workflow ($workflowId) was not found."))
    val updated = current.copy(
      name = newName.trim(),
      description = newDescription ?: current.description,
    )
    return saveWorkflowDraft(updated, recordRevision = true, snapshotSummary = "Renamed workflow")
  }

  suspend fun duplicateWorkflow(
    workflowId: String,
    newName: String? = null,
  ): AppResult<WorkflowDefinition> {
    val source = getWorkflow(workflowId)
      ?: return AppResult.Failure(UabError.Validation("Workflow ($workflowId) was not found."))

    val copyName = (newName?.trim()?.takeIf { it.isNotBlank() } ?: "${source.name} (Copy)")
      .take(WorkflowLimits.MAX_NAME_LENGTH)
    val now = System.currentTimeMillis()
    val newWorkflowId = UUID.randomUUID().toString()
    val nodeIdMap = source.graph.nodes.associate { it.id to UUID.randomUUID().toString() }

    val clonedNodes = source.graph.nodes.map { node ->
      node.copy(
        id = nodeIdMap.getValue(node.id),
      )
    }
    val clonedConns = source.graph.connections.mapNotNull { conn ->
      val newSrc = nodeIdMap[conn.sourceNodeId] ?: return@mapNotNull null
      val newDst = nodeIdMap[conn.destinationNodeId] ?: return@mapNotNull null
      conn.copy(
        id = UUID.randomUUID().toString(),
        sourceNodeId = newSrc,
        destinationNodeId = newDst,
      )
    }
    val duplicate = source.copy(
      id = newWorkflowId,
      name = copyName,
      revision = 1,
      createdAtMillis = now,
      updatedAtMillis = now,
      graph = WorkflowGraph(nodes = clonedNodes, connections = clonedConns),
      startNodeId = source.startNodeId?.let { nodeIdMap[it] },
      endNodeIds = source.endNodeIds.mapNotNull { nodeIdMap[it] },
      lastCompiledFingerprint = null,
      lastCompiledRevision = null,
    )

    val saved = saveWorkflowDraft(duplicate, recordRevision = true, snapshotSummary = "Duplicated from ${source.name}")
    if (saved is AppResult.Success) {
      diagnostics.record(
        eventType = WorkflowDiagnosticEventType.WORKFLOW_DUPLICATED,
        workflowId = saved.value.id,
        profileId = saved.value.profileId,
        revision = saved.value.revision,
        message = "Duplicated '${source.name}' as '${saved.value.name}'.",
      )
    }
    return saved
  }

  /**
   * Appends newly recorded browser actions as chained ACTION nodes directly into an existing
   * workflow right before its END node (rewiring existing END predecessors cleanly).
   */
  suspend fun appendRecordedActionsToWorkflow(
    workflowId: String,
    actions: List<com.uab.recorder.RecordedActionRecord>,
  ): AppResult<WorkflowDefinition> {
    val target = getWorkflow(workflowId)
      ?: return AppResult.Failure(UabError.Validation("Workflow ($workflowId) was not found."))
    if (actions.isEmpty()) {
      return AppResult.Success(target)
    }
    val existingNodes = target.graph.nodes
    val existingConns = target.graph.connections
    if (existingNodes.size + actions.size > WorkflowLimits.MAX_NODES) {
      return AppResult.Failure(UabError.Validation("Cannot append ${actions.size} steps: exceeds max node limit (${WorkflowLimits.MAX_NODES})."))
    }
    if (existingConns.size + actions.size + 4 > WorkflowLimits.MAX_CONNECTIONS) {
      return AppResult.Failure(UabError.Validation("Cannot append steps: exceeds max connection limit (${WorkflowLimits.MAX_CONNECTIONS})."))
    }

    val nonEndNodes = existingNodes.filter { it.nodeType != WorkflowNodeType.END }
    val endNode = existingNodes.firstOrNull { it.nodeType == WorkflowNodeType.END }
    val startNode = existingNodes.firstOrNull { it.nodeType == WorkflowNodeType.START }
    val insertX = (nonEndNodes.maxOfOrNull { it.position.x } ?: 120f) + 280f
    val baseY = endNode?.position?.y ?: startNode?.position?.y ?: 180f
    val maxOrderHint = existingNodes.maxOfOrNull { it.orderHint } ?: existingNodes.size

    val newNodes = actions.mapIndexed { idx, action ->
      WorkflowNode(
        id = UUID.randomUUID().toString(),
        nodeType = WorkflowNodeType.ACTION,
        displayName = action.description.ifBlank { action.actionType.displayName }.take(WorkflowLimits.MAX_NAME_LENGTH),
        position = WorkflowNodePosition(x = insertX + (idx * 280f), y = baseY),
        config = WorkflowNodeConfig.ActionConfig(
          actionType = action.actionType,
          description = action.description,
          target = action.target,
          payload = action.payload,
        ),
        enabled = true,
        orderHint = maxOrderHint + idx + 1,
      )
    }

    val firstNewId = newNodes.first().id
    val lastNewId = newNodes.last().id
    val newEndX = insertX + (newNodes.size * 280f)

    val updatedExistingNodes = existingNodes.map { node ->
      if (node.nodeType == WorkflowNodeType.END && node.position.x < newEndX) {
        node.copy(position = node.position.copy(x = newEndX))
      } else {
        node
      }
    }

    val mutableConns = mutableListOf<WorkflowConnection>()
    var wiredIntoEntry = false
    for (conn in existingConns) {
      if (endNode != null && conn.destinationNodeId == endNode.id) {
        mutableConns += conn.copy(destinationNodeId = firstNewId)
        wiredIntoEntry = true
      } else {
        mutableConns += conn
      }
    }

    if (!wiredIntoEntry && startNode != null) {
      val startHasOutgoing = mutableConns.any { it.sourceNodeId == startNode.id }
      if (!startHasOutgoing) {
        mutableConns += WorkflowConnection(
          id = UUID.randomUUID().toString(),
          sourceNodeId = startNode.id,
          sourcePortId = WorkflowPorts.PORT_OUT,
          destinationNodeId = firstNewId,
          destinationPortId = WorkflowPorts.PORT_IN,
          connectionType = WorkflowConnectionType.SEQUENCE,
        )
      }
    }

    for (i in 0 until newNodes.lastIndex) {
      mutableConns += WorkflowConnection(
        id = UUID.randomUUID().toString(),
        sourceNodeId = newNodes[i].id,
        sourcePortId = WorkflowPorts.PORT_OUT,
        destinationNodeId = newNodes[i + 1].id,
        destinationPortId = WorkflowPorts.PORT_IN,
        connectionType = WorkflowConnectionType.SEQUENCE,
      )
    }

    if (endNode != null) {
      mutableConns += WorkflowConnection(
        id = UUID.randomUUID().toString(),
        sourceNodeId = lastNewId,
        sourcePortId = WorkflowPorts.PORT_OUT,
        destinationNodeId = endNode.id,
        destinationPortId = WorkflowPorts.PORT_IN,
        connectionType = WorkflowConnectionType.SEQUENCE,
      )
    }

    val updatedWorkflow = target.copy(
      graph = WorkflowGraph(
        nodes = updatedExistingNodes + newNodes,
        connections = mutableConns,
      ),
    )

    return saveWorkflowDraft(
      workflow = updatedWorkflow,
      recordRevision = true,
      snapshotSummary = "Recorded +${newNodes.size} step(s)",
    )
  }

  /**
   * Deep-copies all operational nodes and internal connections from [sourceWorkflowId]
   * and splices them cleanly into [targetWorkflowId] right before its END node.
   */
  suspend fun copyWorkflowIntoTarget(
    sourceWorkflowId: String,
    targetWorkflowId: String,
  ): AppResult<WorkflowDefinition> {
    val source = getWorkflow(sourceWorkflowId)
      ?: return AppResult.Failure(UabError.Validation("Source workflow was not found."))
    val target = getWorkflow(targetWorkflowId)
      ?: return AppResult.Failure(UabError.Validation("Target workflow was not found."))

    val sourceCopyableNodes = source.graph.nodes.filter {
      it.nodeType != WorkflowNodeType.START && it.nodeType != WorkflowNodeType.END
    }
    if (sourceCopyableNodes.isEmpty()) {
      return AppResult.Failure(UabError.Validation("\"${source.name}\" has no steps to copy."))
    }

    val copyableIds = sourceCopyableNodes.map { it.id }.toSet()
    val sourceInternalConns = source.graph.connections.filter {
      it.sourceNodeId in copyableIds && it.destinationNodeId in copyableIds
    }

    if (target.graph.nodes.size + sourceCopyableNodes.size > WorkflowLimits.MAX_NODES) {
      return AppResult.Failure(
        UabError.Validation("Cannot copy workflow: total nodes would exceed limit (${WorkflowLimits.MAX_NODES}).")
      )
    }
    if (target.graph.connections.size + sourceInternalConns.size + 8 > WorkflowLimits.MAX_CONNECTIONS) {
      return AppResult.Failure(
        UabError.Validation("Cannot copy workflow: total connections would exceed limit (${WorkflowLimits.MAX_CONNECTIONS}).")
      )
    }

    val nodeIdMap = sourceCopyableNodes.associate { it.id to UUID.randomUUID().toString() }
    val minSrcX = sourceCopyableNodes.minOf { it.position.x }
    val minSrcY = sourceCopyableNodes.minOf { it.position.y }

    val targetNonEndNodes = target.graph.nodes.filter { it.nodeType != WorkflowNodeType.END }
    val targetEndNode = target.graph.nodes.firstOrNull { it.nodeType == WorkflowNodeType.END }
    val targetStartNode = target.graph.nodes.firstOrNull { it.nodeType == WorkflowNodeType.START }
    val insertX = (targetNonEndNodes.maxOfOrNull { it.position.x } ?: 120f) + 280f
    val baseY = targetEndNode?.position?.y ?: targetStartNode?.position?.y ?: 180f
    val maxOrderHint = target.graph.nodes.maxOfOrNull { it.orderHint } ?: target.graph.nodes.size

    val clonedNodes = sourceCopyableNodes.mapIndexed { idx, node ->
      node.copy(
        id = nodeIdMap.getValue(node.id),
        position = WorkflowNodePosition(
          x = (node.position.x - minSrcX) + insertX,
          y = (node.position.y - minSrcY) + baseY,
        ),
        orderHint = maxOrderHint + idx + 1,
      )
    }

    val clonedInternalConns = sourceInternalConns.map { conn ->
      conn.copy(
        id = UUID.randomUUID().toString(),
        sourceNodeId = nodeIdMap.getValue(conn.sourceNodeId),
        destinationNodeId = nodeIdMap.getValue(conn.destinationNodeId),
      )
    }

    // Identify entry node(s) of source workflow
    val sourceStartIds = source.graph.nodes.filter { it.nodeType == WorkflowNodeType.START }.map { it.id }.toSet()
    val sourceEndIds = source.graph.nodes.filter { it.nodeType == WorkflowNodeType.END }.map { it.id }.toSet()

    val startTargets = source.graph.connections
      .filter { it.sourceNodeId in sourceStartIds && it.destinationNodeId in copyableIds }
      .map { nodeIdMap.getValue(it.destinationNodeId) }
      .distinct()
    val incomingInternalIds = clonedInternalConns.map { it.destinationNodeId }.toSet()
    val fallbackEntryId = clonedNodes.firstOrNull { it.nodeType != WorkflowNodeType.NOTE && it.id !in incomingInternalIds }?.id
      ?: clonedNodes.first().id
    val primaryEntryId = startTargets.firstOrNull() ?: fallbackEntryId

    // Identify exit edges leading into source END (or leaf nodes with no outgoing internal edge)
    val explicitExitEdges = source.graph.connections
      .filter { it.sourceNodeId in copyableIds && it.destinationNodeId in sourceEndIds }
      .map { Triple(nodeIdMap.getValue(it.sourceNodeId), it.sourcePortId, it.connectionType) }
      .distinct()

    val outgoingInternalIds = clonedInternalConns.map { it.sourceNodeId }.toSet()
    val fallbackExitEdges = if (explicitExitEdges.isEmpty()) {
      clonedNodes
        .filter { it.nodeType != WorkflowNodeType.NOTE && it.id !in outgoingInternalIds }
        .map { node ->
          val portId = if (node.nodeType == WorkflowNodeType.CONDITION) WorkflowPorts.PORT_TRUE else WorkflowPorts.PORT_OUT
          val connType = if (node.nodeType == WorkflowNodeType.CONDITION) {
            WorkflowConnectionType.CONDITION_TRUE
          } else {
            WorkflowConnectionType.SEQUENCE
          }
          Triple(node.id, portId, connType)
        }
    } else {
      emptyList()
    }
    val exitEdges = if (explicitExitEdges.isNotEmpty()) explicitExitEdges else fallbackExitEdges

    val copiedMaxX = clonedNodes.maxOfOrNull { it.position.x } ?: insertX
    val newEndX = copiedMaxX + 280f

    val updatedTargetNodes = target.graph.nodes.map { node ->
      if (node.nodeType == WorkflowNodeType.END && node.position.x < newEndX) {
        node.copy(position = node.position.copy(x = newEndX))
      } else {
        node
      }
    }

    val mutableConns = mutableListOf<WorkflowConnection>()
    var wiredIntoCopiedEntry = false
    for (conn in target.graph.connections) {
      if (targetEndNode != null && conn.destinationNodeId == targetEndNode.id) {
        mutableConns += conn.copy(destinationNodeId = primaryEntryId)
        wiredIntoCopiedEntry = true
      } else {
        mutableConns += conn
      }
    }

    if (!wiredIntoCopiedEntry && targetStartNode != null) {
      val startHasOutgoing = mutableConns.any { it.sourceNodeId == targetStartNode.id }
      if (!startHasOutgoing) {
        mutableConns += WorkflowConnection(
          id = UUID.randomUUID().toString(),
          sourceNodeId = targetStartNode.id,
          sourcePortId = WorkflowPorts.PORT_OUT,
          destinationNodeId = primaryEntryId,
          destinationPortId = WorkflowPorts.PORT_IN,
          connectionType = WorkflowConnectionType.SEQUENCE,
        )
      }
    }

    mutableConns += clonedInternalConns

    if (targetEndNode != null) {
      for ((exitNodeId, exitPortId, exitConnType) in exitEdges) {
        mutableConns += WorkflowConnection(
          id = UUID.randomUUID().toString(),
          sourceNodeId = exitNodeId,
          sourcePortId = exitPortId,
          destinationNodeId = targetEndNode.id,
          destinationPortId = WorkflowPorts.PORT_IN,
          connectionType = exitConnType,
        )
      }
    }

    val updatedTarget = target.copy(
      graph = WorkflowGraph(
        nodes = updatedTargetNodes + clonedNodes,
        connections = mutableConns,
      ),
    )

    val saved = saveWorkflowDraft(
      workflow = updatedTarget,
      recordRevision = true,
      snapshotSummary = "Copied ${clonedNodes.size} step(s) from ${source.name}",
    )
    if (saved is AppResult.Success) {
      diagnostics.record(
        eventType = WorkflowDiagnosticEventType.WORKFLOW_UPDATED,
        workflowId = saved.value.id,
        profileId = saved.value.profileId,
        revision = saved.value.revision,
        message = "Copied ${clonedNodes.size} step(s) from '${source.name}' into '${saved.value.name}'.",
      )
    }
    return saved
  }

  override suspend fun deleteWorkflow(workflowId: String): AppResult<Unit> {
    val existing = persistence.getWorkflowAggregate(workflowId)?.definition
      ?: return AppResult.Failure(UabError.Validation("Workflow ($workflowId) was not found."))
    persistence.deleteWorkflow(workflowId)
    diagnostics.record(
      eventType = WorkflowDiagnosticEventType.WORKFLOW_DELETED,
      workflowId = workflowId,
      profileId = existing.profileId,
      revision = existing.revision,
      message = "Deleted workflow '${existing.name}'. Recordings, extractions, variables, and execution history were preserved.",
    )
    return AppResult.Success(Unit)
  }

  suspend fun validateWorkflow(workflow: WorkflowDefinition): WorkflowValidationResult {
    val result = WorkflowGraphValidator.validate(workflow, referenceLookup)
    diagnostics.record(
      eventType = if (result.isValid) {
        WorkflowDiagnosticEventType.WORKFLOW_VALIDATED
      } else {
        WorkflowDiagnosticEventType.WORKFLOW_VALIDATION_FAILED
      },
      workflowId = workflow.id,
      profileId = workflow.profileId,
      revision = workflow.revision,
      message = if (result.isValid) {
        "Validation succeeded (${result.warnings.size} warning(s))."
      } else {
        "Validation failed with ${result.errors.size} error(s): ${result.errors.firstOrNull()?.message.orEmpty()}"
      },
      isError = !result.isValid,
    )
    return result
  }

  suspend fun compileWorkflow(
    workflow: WorkflowDefinition,
    persistCompilationState: Boolean = true,
  ): WorkflowCompilationResult {
    val result = WorkflowCompiler.compile(workflow, referenceLookup)
    when (result) {
      is WorkflowCompilationResult.Success -> {
        if (persistCompilationState) {
          persistence.updateCompilationState(
            workflowId = workflow.id,
            revision = workflow.revision,
            compiledFingerprint = result.plan.compilationFingerprint,
            updatedAtMillis = System.currentTimeMillis(),
          )
        }
        diagnostics.record(
          eventType = WorkflowDiagnosticEventType.WORKFLOW_COMPILED,
          workflowId = workflow.id,
          profileId = workflow.profileId,
          revision = workflow.revision,
          message = "Compiled '${workflow.name}' rev ${workflow.revision} -> ${result.plan.compiledActions.size} steps.",
        )
      }
      is WorkflowCompilationResult.Failure -> {
        diagnostics.record(
          eventType = WorkflowDiagnosticEventType.WORKFLOW_COMPILATION_FAILED,
          workflowId = workflow.id,
          profileId = workflow.profileId,
          revision = workflow.revision,
          message = "Compilation failed for '${workflow.name}': ${result.errors.firstOrNull()?.message.orEmpty()}",
          isError = true,
        )
      }
    }
    return result
  }

  override suspend fun exportJson(workflowId: String): AppResult<String> {
    val workflow = getWorkflow(workflowId)
      ?: return AppResult.Failure(UabError.Validation("Workflow ($workflowId) was not found."))
    val result = WorkflowSerializer.exportWorkflowJson(workflow)
    if (result is AppResult.Success) {
      diagnostics.record(
        eventType = WorkflowDiagnosticEventType.WORKFLOW_EXPORTED,
        workflowId = workflow.id,
        profileId = workflow.profileId,
        revision = workflow.revision,
        message = "Exported workflow '${workflow.name}' JSON (${result.value.length} chars).",
      )
    }
    return result
  }

  override suspend fun importJson(json: String): AppResult<WorkflowDefinition> =
    importWorkflowJson(json, targetProfileId = null)

  suspend fun importWorkflowJson(
    json: String,
    targetProfileId: String? = null,
  ): AppResult<WorkflowDefinition> {
    val parsed = WorkflowSerializer.importWorkflowJson(json, overrideProfileId = targetProfileId)
    if (parsed is AppResult.Failure) {
      diagnostics.record(
        eventType = WorkflowDiagnosticEventType.WORKFLOW_IMPORT_REJECTED,
        profileId = targetProfileId,
        message = "Workflow import rejected: ${parsed.error.message}",
        isError = true,
      )
      return parsed
    }
    var imported = (parsed as AppResult.Success).value
    // Assign a fresh workflow ID if an existing workflow shares the imported ID so existing user work is never silently overwritten
    if (persistence.getWorkflowAggregate(imported.id) != null) {
      val oldIdToNewNodeId = imported.graph.nodes.associate { it.id to UUID.randomUUID().toString() }
      imported = imported.copy(
        id = UUID.randomUUID().toString(),
        revision = 1,
        graph = WorkflowGraph(
          nodes = imported.graph.nodes.map { it.copy(id = oldIdToNewNodeId.getValue(it.id)) },
          connections = imported.graph.connections.mapNotNull { conn ->
            val src = oldIdToNewNodeId[conn.sourceNodeId] ?: return@mapNotNull null
            val dst = oldIdToNewNodeId[conn.destinationNodeId] ?: return@mapNotNull null
            conn.copy(id = UUID.randomUUID().toString(), sourceNodeId = src, destinationNodeId = dst)
          },
        ),
      )
      imported = imported.copy(
        startNodeId = imported.graph.nodes.firstOrNull { it.nodeType == WorkflowNodeType.START }?.id,
        endNodeIds = imported.graph.nodes.filter { it.nodeType == WorkflowNodeType.END }.map { it.id },
      )
    }

    val saved = saveWorkflowDraft(imported, recordRevision = true, snapshotSummary = "Imported workflow JSON")
    if (saved is AppResult.Failure) {
      diagnostics.record(
        eventType = WorkflowDiagnosticEventType.WORKFLOW_IMPORT_REJECTED,
        profileId = targetProfileId,
        message = "Workflow import rejected during save: ${saved.error.message}",
        isError = true,
      )
      return saved
    }
    val def = (saved as AppResult.Success).value
    diagnostics.record(
      eventType = WorkflowDiagnosticEventType.WORKFLOW_IMPORTED,
      workflowId = def.id,
      profileId = def.profileId,
      revision = def.revision,
      message = "Imported workflow '${def.name}' (${def.graph.nodes.size} nodes).",
    )
    return AppResult.Success(def)
  }

  suspend fun getRevisions(workflowId: String): List<WorkflowRevisionSummary> =
    persistence.getRevisions(workflowId).map { entity ->
      WorkflowRevisionSummary(
        id = entity.id,
        workflowId = entity.workflowId,
        revisionNumber = entity.revisionNumber,
        compiledFingerprint = entity.compiledFingerprint,
        snapshotSummary = entity.snapshotSummary,
        createdAtMillis = entity.createdAtMillis,
      )
    }

  private suspend fun persistDefinition(
    workflow: WorkflowDefinition,
    recordRevision: Boolean,
    snapshotSummary: String,
  ): AppResult<Unit> {
    val defEntity = WorkflowGraphDefinitionEntity(
      id = workflow.id,
      name = workflow.name,
      description = workflow.description,
      profileId = workflow.profileId,
      schemaVersion = workflow.schemaVersion,
      revision = workflow.revision,
      createdAtMillis = workflow.createdAtMillis,
      updatedAtMillis = workflow.updatedAtMillis,
      startNodeId = workflow.startNodeId,
      endNodeIdsJson = idListJson.encodeToString(workflow.endNodeIds),
      lastCompiledFingerprint = workflow.lastCompiledFingerprint,
      lastCompiledRevision = workflow.lastCompiledRevision,
    )

    val nodeEntities = workflow.graph.nodes.mapIndexed { idx, node ->
      if (WorkflowSerializer.containsProhibitedSecrets(node.notes) ||
        WorkflowSerializer.containsProhibitedSecrets(node.displayName)
      ) {
        return AppResult.Failure(
          UabError.Validation("Node '${node.displayName}' contains prohibited sensitive data.")
        )
      }
      WorkflowGraphNodeEntity(
        id = node.id,
        workflowId = workflow.id,
        nodeType = node.nodeType.name,
        displayName = RecorderSensitiveDataGuard.sanitizeText(node.displayName, WorkflowLimits.MAX_NAME_LENGTH)
          .ifBlank { node.nodeType.displayName },
        posX = node.position.x,
        posY = node.position.y,
        configSchemaVersion = node.configSchemaVersion,
        configJson = WorkflowSerializer.serializeNodeConfig(node.config),
        linkedRecordingId = node.linkedRecordingId,
        linkedActionId = node.linkedActionId,
        linkedExtractionDefinitionId = node.linkedExtractionDefinitionId,
        linkedScriptId = node.linkedScriptId,
        enabled = node.enabled,
        notes = RecorderSensitiveDataGuard.sanitizeText(node.notes, WorkflowLimits.MAX_NOTE_LENGTH),
        orderHint = if (node.orderHint != 0) node.orderHint else idx,
      )
    }

    val connEntities = workflow.graph.connections.map { conn ->
      WorkflowGraphConnectionEntity(
        id = conn.id,
        workflowId = workflow.id,
        sourceNodeId = conn.sourceNodeId,
        sourcePortId = conn.sourcePortId,
        destinationNodeId = conn.destinationNodeId,
        destinationPortId = conn.destinationPortId,
        connectionType = conn.connectionType.name,
      )
    }

    val revisionEntity = if (recordRevision) {
      WorkflowGraphRevisionEntity(
        id = "${workflow.id}_rev_${workflow.revision}",
        workflowId = workflow.id,
        revisionNumber = workflow.revision,
        compiledFingerprint = workflow.lastCompiledFingerprint,
        snapshotSummary = RecorderSensitiveDataGuard.sanitizeText(snapshotSummary, 160),
        createdAtMillis = workflow.updatedAtMillis,
      )
    } else null

    persistence.saveWorkflowGraph(
      definition = defEntity,
      nodes = nodeEntities,
      connections = connEntities,
      revisionEntry = revisionEntity,
    )
    return AppResult.Success(Unit)
  }

  private fun WorkflowGraphDefinitionEntity.toMetadata(): WorkflowMetadata = WorkflowMetadata(
    id = id,
    name = name,
    description = description,
    profileId = profileId,
    revision = revision,
    schemaVersion = schemaVersion,
    nodeCount = 0,
    connectionCount = 0,
    isValid = lastCompiledFingerprint != null && lastCompiledRevision == revision,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
  )
}
