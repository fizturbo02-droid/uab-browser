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
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.SerializedSelector
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Milestone 8.1 Section 9 — Workflow Resource Limits and Cancellation Audit Tests.
 */
class Milestone81WorkflowResourceLimitTest {

  @Test
  fun `enforces max nodes 128 max connections 256 max compiled actions 512 and max import JSON 512 KB`() = runBlocking {
    assertEquals(128, WorkflowLimits.MAX_NODES)
    assertEquals(256, WorkflowLimits.MAX_CONNECTIONS)
    assertEquals(512, WorkflowLimits.MAX_COMPILED_ACTIONS)
    assertEquals(16, WorkflowLimits.MAX_NESTING_DEPTH)
    assertEquals(512 * 1024, WorkflowLimits.MAX_JSON_IMPORT_BYTES)

    // 1. Max nodes (128 allowed, 129 rejected)
    val start = startNode("start")
    val end = endNode("end")
    val actionNodes126 = (1..126).map { i -> actionNode("a_$i", "Click $i", "#btn-$i") }
    val nodes128 = listOf(start) + actionNodes126 + listOf(end)
    val conns127 = buildList {
      add(seqConn("c_start", "start", "a_1"))
      for (i in 1 until 126) {
        add(seqConn("c_$i", "a_$i", "a_${i + 1}"))
      }
      add(seqConn("c_end", "a_126", "end"))
    }
    val wf128 = WorkflowDefinition(
      id = "wf_128",
      name = "128 Nodes",
      profileId = "default_profile",
      graph = WorkflowGraph(nodes = nodes128, connections = conns127),
      startNodeId = "start",
      endNodeIds = listOf("end"),
    )
    val val128 = WorkflowGraphValidator.validate(wf128)
    assertTrue("128 nodes should be valid: ${val128.issues}", val128.isValid)

    val nodes129 = nodes128 + WorkflowNode(
      id = "note_extra",
      nodeType = WorkflowNodeType.NOTE,
      displayName = "Extra Note",
      position = WorkflowNodePosition(0f, 0f),
      config = WorkflowNodeConfig.NoteConfig(text = "129th node"),
    )
    val val129 = WorkflowGraphValidator.validate(wf128.copy(graph = wf128.graph.copy(nodes = nodes129)))
    assertFalse(val129.isValid)
    assertTrue(val129.errors.any { it.code == "NODE_LIMIT_EXCEEDED" })

    // 2. Max connections (> 256 rejected)
    val manyConns = (1..257).map { i ->
      seqConn("conn_$i", "start", "end")
    }
    val valConns = WorkflowGraphValidator.validate(
      WorkflowDefinition(
        id = "wf_many_conns",
        name = "Many Conns",
        profileId = "default_profile",
        graph = WorkflowGraph(nodes = listOf(start, end), connections = manyConns),
      )
    )
    assertFalse(valConns.isValid)
    assertTrue(valConns.errors.any { it.code == "CONNECTION_LIMIT_EXCEEDED" })

    // 3. Max import JSON bytes (512 KB)
    val starterJson = (WorkflowSerializer.exportWorkflowJson(
      WorkflowGraphValidator.createStarterWorkflow(id = "wf_size", name = "Size Test")
    ) as AppResult.Success).value
    val oversizedJson = starterJson.replace(
      "\"description\":\"\"",
      "\"description\":\"${"X".repeat(WorkflowLimits.MAX_JSON_IMPORT_BYTES + 100)}\"",
    )
    assertTrue(WorkflowSerializer.importWorkflowJson(oversizedJson) is AppResult.Failure)
  }

  @Test
  fun `enforces max conditional nesting depth of 16 and bounded compilation time`() = runBlocking {
    val startMs = System.currentTimeMillis()
    val wfDepth16 = buildNestedConditionChain(depth = 16)
    val val16 = WorkflowGraphValidator.validate(wfDepth16)
    assertTrue("Depth 16 must pass validation: ${val16.issues}", val16.isValid)
    val comp16 = WorkflowCompiler.compile(wfDepth16)
    assertTrue("Depth 16 must compile: $comp16", comp16 is WorkflowCompilationResult.Success)
    val elapsedMs = System.currentTimeMillis() - startMs
    assertTrue("Validation and compilation at max nesting depth must complete in bounded time (< 2000ms), took ${elapsedMs}ms", elapsedMs < 2_000L)

    val wfDepth17 = buildNestedConditionChain(depth = 17)
    val val17 = WorkflowGraphValidator.validate(wfDepth17)
    assertFalse("Depth 17 must be rejected", val17.isValid)
    assertTrue(val17.errors.any { it.code == "NESTING_DEPTH_EXCEEDED" })
    assertTrue(WorkflowCompiler.compile(wfDepth17) is WorkflowCompilationResult.Failure)
  }

  @Test
  fun `validation and compilation are cancellation-aware when coroutine scope is cancelled`() = runBlocking {
    val wf = buildNestedConditionChain(depth = 16)
    var caughtValidatorCancel = false
    val job1 = launch {
      cancel(CancellationException("Cancel before validate"))
      try {
        WorkflowGraphValidator.validate(wf)
      } catch (_: CancellationException) {
        caughtValidatorCancel = true
        throw CancellationException("Propagated")
      }
    }
    job1.join()
    assertTrue("WorkflowGraphValidator.validate must respect cancelled coroutine context", caughtValidatorCancel)

    var caughtCompilerCancel = false
    val job2 = launch {
      cancel(CancellationException("Cancel before compile"))
      try {
        WorkflowCompiler.compile(wf)
      } catch (_: CancellationException) {
        caughtCompilerCancel = true
        throw CancellationException("Propagated")
      }
    }
    job2.join()
    assertTrue("WorkflowCompiler.compile must respect cancelled coroutine context", caughtCompilerCancel)
  }

  private fun buildNestedConditionChain(depth: Int): WorkflowDefinition {
    val nodes = mutableListOf<WorkflowNode>()
    val conns = mutableListOf<WorkflowConnection>()
    nodes.add(startNode("start"))
    nodes.add(endNode("end"))

    for (i in 1..depth) {
      nodes.add(condNode("cond_$i", "Cond $i", "v", i.toDouble()))
    }
    nodes.add(actionNode("leaf_action", "Leaf Action", "#leaf"))

    conns.add(seqConn("c_start", "start", "cond_1"))
    for (i in 1 until depth) {
      conns.add(trueConn("ct_$i", "cond_$i", "cond_${i + 1}"))
      conns.add(falseConn("cf_$i", "cond_$i", "end"))
    }
    conns.add(trueConn("ct_$depth", "cond_$depth", "leaf_action"))
    conns.add(falseConn("cf_$depth", "cond_$depth", "end"))
    conns.add(seqConn("c_leaf_end", "leaf_action", "end"))

    return WorkflowDefinition(
      id = "wf_nested_$depth",
      name = "Nested $depth",
      profileId = "default_profile",
      graph = WorkflowGraph(nodes = nodes, connections = conns),
      startNodeId = "start",
      endNodeIds = listOf("end"),
    )
  }

  private fun startNode(id: String) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.START,
    displayName = "Start",
    position = WorkflowNodePosition(0f, 0f),
    config = WorkflowNodeConfig.StartConfig(),
  )

  private fun endNode(id: String) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.END,
    displayName = "End",
    position = WorkflowNodePosition(0f, 500f),
    config = WorkflowNodeConfig.EndConfig(),
  )

  private fun actionNode(id: String, name: String, selector: String) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.ACTION,
    displayName = name,
    position = WorkflowNodePosition(0f, 100f),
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

  private fun condNode(id: String, name: String, varPath: String, threshold: Double) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.CONDITION,
    displayName = name,
    position = WorkflowNodePosition(0f, 150f),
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
