package com.uab.workflow

import com.uab.conditions.ConditionDefinition
import com.uab.conditions.ConditionErrorPolicy
import com.uab.conditions.ConditionNode
import com.uab.conditions.ConditionOperand
import com.uab.conditions.ConditionOperandType
import com.uab.conditions.ConditionOperator
import com.uab.conditions.ConditionValueType
import com.uab.conditions.LogicalOperator
import com.uab.core.AppResult
import com.uab.extraction.ExtractionFailurePolicy
import com.uab.extraction.VariableDataType
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.SerializedSelector
import com.uab.storage.entities.WorkflowGraphConnectionEntity
import com.uab.storage.entities.WorkflowGraphDefinitionEntity
import com.uab.storage.entities.WorkflowGraphNodeEntity
import com.uab.storage.entities.WorkflowGraphRevisionEntity
import com.uab.storage.repository.WorkflowGraphAggregate
import com.uab.storage.repository.WorkflowPersistenceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Milestone 8.1 Section 6 — Workflow Revision, Compilation Fingerprint, and Stale Plan Protection Tests.
 */
class Milestone81WorkflowRevisionTest {

  private val lookup = object : WorkflowReferenceLookup {
    override suspend fun recordingExists(recordingId: String): Boolean = true
    override suspend fun actionExists(recordingId: String, actionId: String): Boolean = true
    override suspend fun extractionExists(extractionDefinitionId: String): Boolean = true
  }

  @Test
  fun `saving an edited workflow increments revision and records revision history`() = runBlocking {
    val persistence = InMemoryWorkflowPersistence()
    val diagnostics = WorkflowDiagnostics()
    val repo = WorkflowRepository(persistence, diagnostics, lookup)

    val created = (repo.createWorkflow(name = "Revision Audit", profileId = "p1") as AppResult.Success).value
    assertEquals(1, created.revision)

    val edit1 = created.copy(description = "First edit")
    val saved1 = (repo.saveWorkflowDraft(edit1, snapshotSummary = "Updated description") as AppResult.Success).value
    assertEquals(2, saved1.revision)

    val edit2 = saved1.copy(name = "Revision Audit v3")
    val saved2 = (repo.saveWorkflowDraft(edit2, snapshotSummary = "Renamed workflow") as AppResult.Success).value
    assertEquals(3, saved2.revision)

    val revisions = persistence.getRevisions(created.id, 10)
    assertEquals(listOf(3, 2, 1), revisions.map { it.revisionNumber })
  }

  @Test
  fun `compilation fingerprint changes when any execution-relevant field changes and ignores canvas position or NOTE changes`() = runBlocking {
    val base = buildRichWorkflow()
    val basePlan = (WorkflowCompiler.compile(base, lookup) as WorkflowCompilationResult.Success).plan

    // 6.7: Moving nodes on canvas or editing NOTE text does NOT change compilation fingerprint
    val movedOnCanvas = base.copy(
      graph = base.graph.copy(
        nodes = base.graph.nodes.map { node ->
          when (node.nodeType) {
            WorkflowNodeType.NOTE -> node.copy(
              position = WorkflowNodePosition(999f, 888f),
              config = WorkflowNodeConfig.NoteConfig(text = "Updated visual canvas note only"),
            )
            else -> node.copy(position = WorkflowNodePosition(node.position.x + 250f, node.position.y + 175f))
          }
        }
      )
    )
    val movedPlan = (WorkflowCompiler.compile(movedOnCanvas, lookup) as WorkflowCompilationResult.Success).plan
    assertEquals(
      "Moving nodes on the canvas or updating a NOTE must not alter compilationFingerprint",
      basePlan.compilationFingerprint,
      movedPlan.compilationFingerprint,
    )

    // 6.2: Fingerprint changes when revision, profileId, or workflowId changes
    val diffRevision = (WorkflowCompiler.compile(base.copy(revision = base.revision + 1), lookup) as WorkflowCompilationResult.Success).plan
    assertNotEquals(basePlan.compilationFingerprint, diffRevision.compilationFingerprint)

    val diffProfile = (WorkflowCompiler.compile(base.copy(profileId = "profile_other"), lookup) as WorkflowCompilationResult.Success).plan
    assertNotEquals(basePlan.compilationFingerprint, diffProfile.compilationFingerprint)

    // 6.2: Fingerprint changes when action selector or fallback selector changes
    val diffSelector = mutateNode(base, "n_action") { node ->
      val cfg = node.config as WorkflowNodeConfig.ActionConfig
      node.copy(
        config = cfg.copy(
          target = cfg.target.copy(primarySelector = SerializedSelector("CSS", "#buy-now-v2"))
        )
      )
    }
    val diffSelectorPlan = (WorkflowCompiler.compile(diffSelector, lookup) as WorkflowCompilationResult.Success).plan
    assertNotEquals(basePlan.compilationFingerprint, diffSelectorPlan.compilationFingerprint)

    // 6.2: Fingerprint changes when condition expression or error policy changes
    val diffCondition = mutateNode(base, "n_cond") { node ->
      val cfg = node.config as WorkflowNodeConfig.ConditionConfig
      node.copy(
        config = cfg.copy(
          conditionDefinition = cfg.conditionDefinition.copy(
            errorPolicy = ConditionErrorPolicy.SKIP_CONDITIONAL_BLOCK
          )
        )
      )
    }
    val diffCondPlan = (WorkflowCompiler.compile(diffCondition, lookup) as WorkflowCompilationResult.Success).plan
    assertNotEquals(basePlan.compilationFingerprint, diffCondPlan.compilationFingerprint)

    // 6.2: Fingerprint changes when extraction definition or failure policy changes
    val diffExtraction = mutateNode(base, "n_ext") { node ->
      val cfg = node.config as WorkflowNodeConfig.ExtractionConfig
      node.copy(
        config = cfg.copy(
          failurePolicy = ExtractionFailurePolicy.CONTINUE_WITH_PARTIAL_RESULT
        )
      )
    }
    val diffExtPlan = (WorkflowCompiler.compile(diffExtraction, lookup) as WorkflowCompilationResult.Success).plan
    assertNotEquals(basePlan.compilationFingerprint, diffExtPlan.compilationFingerprint)

    // 6.2: Fingerprint changes when variable operation payload changes
    val diffVariable = mutateNode(base, "n_var") { node ->
      val cfg = node.config as WorkflowNodeConfig.VariableConfig
      node.copy(
        config = cfg.copy(valueExpression = "99.95")
      )
    }
    val diffVarPlan = (WorkflowCompiler.compile(diffVariable, lookup) as WorkflowCompilationResult.Success).plan
    assertNotEquals(basePlan.compilationFingerprint, diffVarPlan.compilationFingerprint)

    // 6.2: Fingerprint changes when enabled flag on an executable node changes
    val diffEnabled = mutateNode(base, "n_action") { node ->
      node.copy(enabled = false)
    }
    val diffEnabledPlan = (WorkflowCompiler.compile(diffEnabled, lookup) as WorkflowCompilationResult.Success).plan
    assertNotEquals(basePlan.compilationFingerprint, diffEnabledPlan.compilationFingerprint)
  }

  private fun mutateNode(
    workflow: WorkflowDefinition,
    nodeId: String,
    transform: (WorkflowNode) -> WorkflowNode,
  ): WorkflowDefinition = workflow.copy(
    graph = workflow.graph.copy(
      nodes = workflow.graph.nodes.map { if (it.id == nodeId) transform(it) else it }
    )
  )

  private fun buildRichWorkflow(): WorkflowDefinition {
    val start = WorkflowNode(
      id = "n_start",
      nodeType = WorkflowNodeType.START,
      displayName = "Start",
      position = WorkflowNodePosition(100f, 50f),
      config = WorkflowNodeConfig.StartConfig(),
    )
    val varNode = WorkflowNode(
      id = "n_var",
      nodeType = WorkflowNodeType.VARIABLE,
      displayName = "Set Limit",
      position = WorkflowNodePosition(100f, 120f),
      config = WorkflowNodeConfig.VariableConfig(
        operation = WorkflowVariableOperationType.SET,
        variableName = "max_price",
        dataType = VariableDataType.NUMBER,
        valueExpression = "50",
      ),
    )
    val extNode = WorkflowNode(
      id = "n_ext",
      nodeType = WorkflowNodeType.EXTRACTION,
      displayName = "Extract Price",
      position = WorkflowNodePosition(100f, 190f),
      linkedExtractionDefinitionId = "ext_price",
      config = WorkflowNodeConfig.ExtractionConfig(
        extractionDefinitionId = "ext_price",
        outputVariableName = "price",
        failurePolicy = ExtractionFailurePolicy.FAIL_EXECUTION,
      ),
    )
    val condNode = WorkflowNode(
      id = "n_cond",
      nodeType = WorkflowNodeType.CONDITION,
      displayName = "Price Check",
      position = WorkflowNodePosition(100f, 260f),
      config = WorkflowNodeConfig.ConditionConfig(
        conditionDefinition = ConditionDefinition(
          root = ConditionNode.Group(
            id = "g1",
            operator = LogicalOperator.AND,
            children = listOf(
              ConditionNode.Comparison(
                id = "c1",
                left = ConditionOperand(
                  operandType = ConditionOperandType.VARIABLE_REFERENCE,
                  variablePath = "price",
                  expectedValueType = ConditionValueType.NUMBER,
                ),
                operator = ConditionOperator.LESS_THAN_OR_EQUAL,
                right = ConditionOperand(
                  operandType = ConditionOperandType.VARIABLE_REFERENCE,
                  variablePath = "max_price",
                  expectedValueType = ConditionValueType.NUMBER,
                ),
              )
            ),
          ),
          errorPolicy = ConditionErrorPolicy.FAIL_EXECUTION,
        ),
      ),
    )
    val actionNode = WorkflowNode(
      id = "n_action",
      nodeType = WorkflowNodeType.ACTION,
      displayName = "Buy Now",
      position = WorkflowNodePosition(40f, 340f),
      config = WorkflowNodeConfig.ActionConfig(
        actionType = RecordedActionType.CLICK,
        description = "Buy Now",
        payload = RecordedActionPayload(pageUrl = "https://shop.example.com"),
        target = RecordedTargetMetadata(
          tagName = "button",
          elementCategory = "BUTTON",
          accessibleName = "Buy Now",
          primarySelector = SerializedSelector("CSS", "#buy-now"),
        ),
      ),
    )
    val noteNode = WorkflowNode(
      id = "n_note",
      nodeType = WorkflowNodeType.NOTE,
      displayName = "Author Note",
      position = WorkflowNodePosition(320f, 120f),
      config = WorkflowNodeConfig.NoteConfig(text = "Initial note"),
    )
    val end = WorkflowNode(
      id = "n_end",
      nodeType = WorkflowNodeType.END,
      displayName = "End",
      position = WorkflowNodePosition(100f, 440f),
      config = WorkflowNodeConfig.EndConfig(),
    )
    val conns = listOf(
      WorkflowConnection("c1", "n_start", WorkflowPorts.PORT_OUT, "n_var", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c2", "n_var", WorkflowPorts.PORT_OUT, "n_ext", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c3", "n_ext", WorkflowPorts.PORT_OUT, "n_cond", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
      WorkflowConnection("c4", "n_cond", WorkflowPorts.PORT_TRUE, "n_action", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_TRUE),
      WorkflowConnection("c5", "n_cond", WorkflowPorts.PORT_FALSE, "n_end", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_FALSE),
      WorkflowConnection("c6", "n_action", WorkflowPorts.PORT_OUT, "n_end", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
    )
    return WorkflowDefinition(
      id = "wf_rich",
      name = "Rich Fingerprint Workflow",
      profileId = "p1",
      revision = 1,
      graph = WorkflowGraph(nodes = listOf(start, varNode, extNode, condNode, actionNode, noteNode, end), connections = conns),
      startNodeId = "n_start",
      endNodeIds = listOf("n_end"),
    )
  }

  private class InMemoryWorkflowPersistence : WorkflowPersistenceRepository {
    private val defs = MutableStateFlow<List<WorkflowGraphDefinitionEntity>>(emptyList())
    private val nodes = linkedMapOf<String, List<WorkflowGraphNodeEntity>>()
    private val conns = linkedMapOf<String, List<WorkflowGraphConnectionEntity>>()
    private val revs = linkedMapOf<String, MutableList<WorkflowGraphRevisionEntity>>()

    override fun observeAllWorkflows(): Flow<List<WorkflowGraphDefinitionEntity>> = defs
    override fun observeWorkflowsForProfile(profileId: String): Flow<List<WorkflowGraphDefinitionEntity>> =
      defs.map { list -> list.filter { it.profileId == profileId } }
    override fun observeWorkflow(workflowId: String): Flow<WorkflowGraphDefinitionEntity?> =
      defs.map { list -> list.firstOrNull { it.id == workflowId } }
    override suspend fun getAllWorkflows(): List<WorkflowGraphDefinitionEntity> = defs.value
    override suspend fun getWorkflowsForProfile(profileId: String): List<WorkflowGraphDefinitionEntity> =
      defs.value.filter { it.profileId == profileId }
    override suspend fun getWorkflowAggregate(workflowId: String): WorkflowGraphAggregate? {
      val def = defs.value.firstOrNull { it.id == workflowId } ?: return null
      return WorkflowGraphAggregate(def, nodes[workflowId].orEmpty(), conns[workflowId].orEmpty())
    }
    override suspend fun getRevisions(workflowId: String, limit: Int): List<WorkflowGraphRevisionEntity> =
      revs[workflowId].orEmpty().sortedByDescending { it.revisionNumber }.take(limit)
    override suspend fun saveWorkflowGraph(
      definition: WorkflowGraphDefinitionEntity,
      nodes: List<WorkflowGraphNodeEntity>,
      connections: List<WorkflowGraphConnectionEntity>,
      revisionEntry: WorkflowGraphRevisionEntity?,
    ) {
      defs.value = defs.value.filterNot { it.id == definition.id } + definition
      this.nodes[definition.id] = nodes
      this.conns[definition.id] = connections
      if (revisionEntry != null) revs.getOrPut(definition.id) { mutableListOf() }.add(revisionEntry)
    }
    override suspend fun updateCompilationState(
      workflowId: String,
      revision: Int,
      compiledFingerprint: String,
      updatedAtMillis: Long,
    ) {
      defs.value = defs.value.map {
        if (it.id == workflowId) {
          it.copy(lastCompiledFingerprint = compiledFingerprint, lastCompiledRevision = revision, updatedAtMillis = updatedAtMillis)
        } else it
      }
    }
    override suspend fun deleteWorkflow(workflowId: String) {
      defs.value = defs.value.filterNot { it.id == workflowId }
      nodes.remove(workflowId)
      conns.remove(workflowId)
      revs.remove(workflowId)
    }
    override suspend fun deleteWorkflowsForProfile(profileId: String) = Unit
  }
}
