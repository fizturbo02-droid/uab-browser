package com.uab.workflow

import com.uab.conditions.ConditionDefinition
import com.uab.conditions.ConditionErrorPolicy
import com.uab.conditions.ConditionExecutionPlanner
import com.uab.conditions.ConditionNode
import com.uab.conditions.ConditionOperand
import com.uab.conditions.ConditionOperandType
import com.uab.conditions.ConditionOperator
import com.uab.conditions.ConditionValueType
import com.uab.conditions.ConditionalPlanResult
import com.uab.conditions.LogicalOperator
import com.uab.extraction.VariableDataType
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.SerializedSelector
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Milestone 8.1 Section 3 — Graph Validator & Compiler Consistency Invariant Tests.
 */
class Milestone81GraphCompilerConsistencyTest {

  private val lookup = object : WorkflowReferenceLookup {
    override suspend fun recordingExists(recordingId: String): Boolean = true
    override suspend fun actionExists(recordingId: String, actionId: String): Boolean = true
    override suspend fun extractionExists(extractionDefinitionId: String): Boolean =
      extractionDefinitionId == "ext_def_1"
  }

  @Test
  fun `every accepted workflow compiles cleanly and maps every enabled executable node exactly once`() = runBlocking {
    val wf = WorkflowDefinition(
      id = "wf_consistency_1",
      name = "Consistency Audit Workflow",
      profileId = "default_profile",
      graph = WorkflowGraph(
        nodes = listOf(
          startNode("n_start"),
          varNode("n_var_1", "Init Total", "total", "10", enabled = true),
          extNode("n_ext_1", "Extract Product", "ext_def_1", "product", enabled = true),
          actionNode("n_act_disabled", "Disabled Click", "#disabled", enabled = false),
          condNode("n_cond_1", "Check Total", "total", 20.0),
          actionNode("n_act_true", "True Click", "#true-btn", enabled = true),
          actionNode("n_act_false", "False Click", "#false-btn", enabled = true),
          actionNode("n_act_merge", "Merge Click", "#merge-btn", enabled = true),
          noteNode("n_note_1", "Audit note"),
          endNode("n_end"),
        ),
        connections = listOf(
          seqConn("c1", "n_start", "n_var_1"),
          seqConn("c2", "n_var_1", "n_ext_1"),
          seqConn("c3", "n_ext_1", "n_act_disabled"),
          seqConn("c4", "n_act_disabled", "n_cond_1"),
          trueConn("c5", "n_cond_1", "n_act_true"),
          falseConn("c6", "n_cond_1", "n_act_false"),
          seqConn("c7", "n_act_true", "n_act_merge"),
          seqConn("c8", "n_act_false", "n_act_merge"),
          seqConn("c9", "n_act_merge", "n_end"),
        ),
      ),
      startNodeId = "n_start",
      endNodeIds = listOf("n_end"),
    )

    val validation = WorkflowGraphValidator.validate(wf, lookup)
    assertTrue("Workflow must be valid: ${validation.issues}", validation.isValid)

    val compilation = WorkflowCompiler.compile(wf, lookup)
    assertTrue("Accepted workflow must compile: $compilation", compilation is WorkflowCompilationResult.Success)
    val plan = (compilation as WorkflowCompilationResult.Success).plan

    // 1. Every enabled executable node appears in sourceNodeIdToActionIndices and maps to valid compiledActions indices
    val enabledExecNodes = wf.graph.nodes.filter {
      it.enabled && it.nodeType in setOf(
        WorkflowNodeType.ACTION,
        WorkflowNodeType.EXTRACTION,
        WorkflowNodeType.VARIABLE,
        WorkflowNodeType.CONDITION,
      )
    }
    for (node in enabledExecNodes) {
      val indices = plan.sourceNodeIdToActionIndices[node.id]
      assertTrue("Enabled node ${node.id} must be mapped in sourceNodeIdToActionIndices", !indices.isNullOrEmpty())
      indices!!.forEach { idx ->
        assertTrue("Index $idx must be in bounds", idx in plan.compiledActions.indices)
      }
      if (node.nodeType == WorkflowNodeType.CONDITION) {
        assertEquals(3, indices.size) // IF, ELSE, END_IF
      } else {
        assertEquals("Node ${node.id} must be compiled once", 1, indices.size)
      }
    }

    // 2. Disabled nodes and NOTE/START/END nodes are omitted from compiledActions
    assertFalse("Disabled node must not be emitted", plan.sourceNodeIdToActionIndices.containsKey("n_act_disabled"))
    assertFalse("NOTE node must not be emitted", plan.sourceNodeIdToActionIndices.containsKey("n_note_1"))
    assertFalse("START node must not be emitted", plan.sourceNodeIdToActionIndices.containsKey("n_start"))
    assertFalse("END node must not be emitted", plan.sourceNodeIdToActionIndices.containsKey("n_end"))

    // 3. No action index is duplicated across different source nodes
    val allMappedIndices = plan.sourceNodeIdToActionIndices.values.flatten()
    assertEquals(plan.compiledActions.size, allMappedIndices.size)
    assertEquals(plan.compiledActions.indices.toSet(), allMappedIndices.toSet())

    // 4. Compiled plan is valid according to ConditionExecutionPlanner
    assertTrue(ConditionExecutionPlanner.validateAndPlan(plan.compiledActions) is ConditionalPlanResult.Valid)
  }

  @Test
  fun `nested condition that escapes an enclosing merge node to an early END is rejected consistently by validator and compiler`() = runBlocking {
    // Outer condition cond_outer reconverges at act_outer_merge (via cond_inner FALSE and act_outer_false).
    // Inner condition cond_inner TRUE escapes directly to end_early instead of reaching act_outer_merge.
    // Because sequential IF/ELSE/END_IF execution always runs act_outer_merge after cond_outer END_IF,
    // validator and compiler must reject this topology rather than silently changing branching semantics.
    val wf = WorkflowDefinition(
      id = "wf_escape_merge",
      name = "Escape Outer Merge",
      profileId = "default_profile",
      graph = WorkflowGraph(
        nodes = listOf(
          startNode("start"),
          condNode("cond_outer", "Outer", "a", 10.0),
          condNode("cond_inner", "Inner", "b", 5.0),
          actionNode("act_early", "Early Exit Action", "#early", enabled = true),
          actionNode("act_inner_cont", "Inner Continue", "#cont", enabled = true),
          actionNode("act_outer_false", "Outer False", "#ofalse", enabled = true),
          actionNode("act_outer_merge", "Outer Merge", "#merge", enabled = true),
          endNode("end_early"),
          endNode("end_main"),
        ),
        connections = listOf(
          seqConn("c1", "start", "cond_outer"),
          trueConn("c2", "cond_outer", "cond_inner"),
          falseConn("c3", "cond_outer", "act_outer_false"),
          trueConn("c4", "cond_inner", "act_early"),
          seqConn("c5", "act_early", "end_early"),
          falseConn("c6", "cond_inner", "act_inner_cont"),
          seqConn("c7", "act_inner_cont", "act_outer_merge"),
          seqConn("c8", "act_outer_false", "act_outer_merge"),
          seqConn("c9", "act_outer_merge", "end_main"),
        ),
      ),
      startNodeId = "start",
      endNodeIds = listOf("end_early", "end_main"),
    )

    val validation = WorkflowGraphValidator.validate(wf, lookup)
    assertFalse("Escaping an enclosing merge node to an early END must be rejected", validation.isValid)
    assertTrue(validation.errors.any { it.code == "INVALID_BRANCH_CONVERGENCE" })

    val compiled = WorkflowCompiler.compile(wf, lookup)
    assertTrue(compiled is WorkflowCompilationResult.Failure)
  }

  private fun startNode(id: String) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.START,
    displayName = "Start",
    position = WorkflowNodePosition(80f, 40f),
    config = WorkflowNodeConfig.StartConfig(),
  )

  private fun endNode(id: String) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.END,
    displayName = "End",
    position = WorkflowNodePosition(80f, 500f),
    config = WorkflowNodeConfig.EndConfig(),
  )

  private fun noteNode(id: String, text: String) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.NOTE,
    displayName = "Note",
    position = WorkflowNodePosition(300f, 80f),
    config = WorkflowNodeConfig.NoteConfig(text = text),
  )

  private fun actionNode(id: String, name: String, selector: String, enabled: Boolean) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.ACTION,
    displayName = name,
    position = WorkflowNodePosition(80f, 180f),
    enabled = enabled,
    config = WorkflowNodeConfig.ActionConfig(
      actionType = RecordedActionType.CLICK,
      description = name,
      payload = RecordedActionPayload(pageUrl = "https://shop.example.com"),
      target = RecordedTargetMetadata(
        tagName = "button",
        elementCategory = "BUTTON",
        accessibleName = name,
        primarySelector = SerializedSelector("CSS", selector),
      ),
    ),
  )

  private fun varNode(id: String, name: String, varName: String, value: String, enabled: Boolean) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.VARIABLE,
    displayName = name,
    position = WorkflowNodePosition(80f, 120f),
    enabled = enabled,
    config = WorkflowNodeConfig.VariableConfig(
      operation = WorkflowVariableOperationType.SET,
      variableName = varName,
      dataType = VariableDataType.NUMBER,
      valueExpression = value,
    ),
  )

  private fun extNode(id: String, name: String, defId: String, outVar: String, enabled: Boolean) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.EXTRACTION,
    displayName = name,
    position = WorkflowNodePosition(80f, 150f),
    enabled = enabled,
    linkedExtractionDefinitionId = defId,
    config = WorkflowNodeConfig.ExtractionConfig(
      extractionDefinitionId = defId,
      outputVariableName = outVar,
    ),
  )

  private fun condNode(id: String, name: String, varPath: String, threshold: Double) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.CONDITION,
    displayName = name,
    position = WorkflowNodePosition(80f, 220f),
    config = WorkflowNodeConfig.ConditionConfig(
      conditionDefinition = ConditionDefinition(
        root = ConditionNode.Group(
          id = "grp_$id",
          operator = LogicalOperator.AND,
          children = listOf(
            ConditionNode.Comparison(
              id = "cmp_$id",
              left = ConditionOperand(
                operandType = ConditionOperandType.VARIABLE_REFERENCE,
                variablePath = varPath,
                expectedValueType = ConditionValueType.NUMBER,
              ),
              operator = ConditionOperator.LESS_THAN,
              right = ConditionOperand(
                operandType = ConditionOperandType.LITERAL_NUMBER,
                literalValue = threshold.toString(),
                expectedValueType = ConditionValueType.NUMBER,
              ),
            )
          ),
        ),
        errorPolicy = ConditionErrorPolicy.FAIL_EXECUTION,
        summary = "$varPath < $threshold",
      ),
      label = name,
    ),
  )

  private fun seqConn(id: String, from: String, to: String) = WorkflowConnection(
    id = id,
    sourceNodeId = from,
    sourcePortId = WorkflowPorts.PORT_OUT,
    destinationNodeId = to,
    destinationPortId = WorkflowPorts.PORT_IN,
    connectionType = WorkflowConnectionType.SEQUENCE,
  )

  private fun trueConn(id: String, from: String, to: String) = WorkflowConnection(
    id = id,
    sourceNodeId = from,
    sourcePortId = WorkflowPorts.PORT_TRUE,
    destinationNodeId = to,
    destinationPortId = WorkflowPorts.PORT_IN,
    connectionType = WorkflowConnectionType.CONDITION_TRUE,
  )

  private fun falseConn(id: String, from: String, to: String) = WorkflowConnection(
    id = id,
    sourceNodeId = from,
    sourcePortId = WorkflowPorts.PORT_FALSE,
    destinationNodeId = to,
    destinationPortId = WorkflowPorts.PORT_IN,
    connectionType = WorkflowConnectionType.CONDITION_FALSE,
  )
}
