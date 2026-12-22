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
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.SerializedSelector
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Milestone 8.1 Section 2 — Conditional Branch Compilation Audit Tests (Cases A through G).
 */
class Milestone81ConditionalBranchCompilationTest {

  @Test
  fun `Case A - both branches converge to a merge node executes A then C on TRUE and B then C on FALSE`() = runBlocking {
    val wf = buildWorkflow(
      id = "wf_m81_case_a",
      nodes = listOf(
        startNode("start"),
        condNode("cond_1", "Check Stock", "price", 50.0),
        actionNode("act_a", "Action A", "#btn-a"),
        actionNode("act_b", "Action B", "#btn-b"),
        actionNode("act_c", "Action C", "#btn-c"),
        endNode("end"),
      ),
      connections = listOf(
        seqConn("c1", "start", "cond_1"),
        trueConn("c2", "cond_1", "act_a"),
        falseConn("c3", "cond_1", "act_b"),
        seqConn("c4", "act_a", "act_c"),
        seqConn("c5", "act_b", "act_c"),
        seqConn("c6", "act_c", "end"),
      ),
    )

    val compiled = WorkflowCompiler.compile(wf)
    assertTrue("Expected Case A to compile: $compiled", compiled is WorkflowCompilationResult.Success)
    val plan = (compiled as WorkflowCompilationResult.Success).plan

    assertEquals(
      listOf(
        RecordedActionType.IF,
        RecordedActionType.CLICK,
        RecordedActionType.ELSE,
        RecordedActionType.CLICK,
        RecordedActionType.END_IF,
        RecordedActionType.CLICK,
      ),
      plan.compiledActions.map { it.actionType },
    )
    assertEquals(listOf("Action A", "Action B", "Action C"), plan.compiledActions.filter { it.actionType == RecordedActionType.CLICK }.map { it.description })

    val trueTrace = simulateBranchExecution(plan.compiledActions, mapOf("cond_1" to true))
    assertEquals(listOf("Action A", "Action C"), trueTrace.executedClicks)
    assertEquals(listOf("Action B"), trueTrace.skippedClicks)

    val falseTrace = simulateBranchExecution(plan.compiledActions, mapOf("cond_1" to false))
    assertEquals(listOf("Action B", "Action C"), falseTrace.executedClicks)
    assertEquals(listOf("Action A"), falseTrace.skippedClicks)
  }

  @Test
  fun `Case B - both branches terminate independently at distinct END nodes executes only A on TRUE and only B on FALSE`() = runBlocking {
    val wf = buildWorkflow(
      id = "wf_m81_case_b",
      nodes = listOf(
        startNode("start"),
        condNode("cond_1", "Branch To Distinct Ends", "price", 50.0),
        actionNode("act_a", "Action A", "#btn-a"),
        actionNode("act_b", "Action B", "#btn-b"),
        endNode("end_1"),
        endNode("end_2"),
      ),
      connections = listOf(
        seqConn("c1", "start", "cond_1"),
        trueConn("c2", "cond_1", "act_a"),
        falseConn("c3", "cond_1", "act_b"),
        seqConn("c4", "act_a", "end_1"),
        seqConn("c5", "act_b", "end_2"),
      ),
    )

    val compiled = WorkflowCompiler.compile(wf)
    assertTrue("Expected Case B to compile: $compiled", compiled is WorkflowCompilationResult.Success)
    val plan = (compiled as WorkflowCompilationResult.Success).plan

    val trueTrace = simulateBranchExecution(plan.compiledActions, mapOf("cond_1" to true))
    assertEquals(listOf("Action A"), trueTrace.executedClicks)
    assertEquals(listOf("Action B"), trueTrace.skippedClicks)

    val falseTrace = simulateBranchExecution(plan.compiledActions, mapOf("cond_1" to false))
    assertEquals(listOf("Action B"), falseTrace.executedClicks)
    assertEquals(listOf("Action A"), falseTrace.skippedClicks)
  }

  @Test
  fun `Case C - one branch terminates at END while other branch continues through multiple actions to END`() = runBlocking {
    // Variant 1: shared END node
    val wfSharedEnd = buildWorkflow(
      id = "wf_m81_case_c_shared",
      nodes = listOf(
        startNode("start"),
        condNode("cond_1", "Fast Exit Or Multi Step", "price", 50.0),
        actionNode("act_a", "Action A", "#btn-a"),
        actionNode("act_b", "Action B", "#btn-b"),
        actionNode("act_c", "Action C", "#btn-c"),
        endNode("end"),
      ),
      connections = listOf(
        seqConn("c1", "start", "cond_1"),
        trueConn("c2", "cond_1", "act_a"),
        falseConn("c3", "cond_1", "act_b"),
        seqConn("c4", "act_a", "end"),
        seqConn("c5", "act_b", "act_c"),
        seqConn("c6", "act_c", "end"),
      ),
    )

    val compiledShared = WorkflowCompiler.compile(wfSharedEnd)
    assertTrue("Expected Case C (shared END) to compile: $compiledShared", compiledShared is WorkflowCompilationResult.Success)
    val planShared = (compiledShared as WorkflowCompilationResult.Success).plan

    val trueShared = simulateBranchExecution(planShared.compiledActions, mapOf("cond_1" to true))
    assertEquals(listOf("Action A"), trueShared.executedClicks)
    assertEquals(listOf("Action B", "Action C"), trueShared.skippedClicks)

    val falseShared = simulateBranchExecution(planShared.compiledActions, mapOf("cond_1" to false))
    assertEquals(listOf("Action B", "Action C"), falseShared.executedClicks)
    assertEquals(listOf("Action A"), falseShared.skippedClicks)

    // Variant 2: distinct END nodes (END 1 and END 2)
    val wfDistinctEnds = buildWorkflow(
      id = "wf_m81_case_c_distinct",
      nodes = listOf(
        startNode("start"),
        condNode("cond_1", "Fast Exit Or Multi Step", "price", 50.0),
        actionNode("act_a", "Action A", "#btn-a"),
        actionNode("act_b", "Action B", "#btn-b"),
        actionNode("act_c", "Action C", "#btn-c"),
        endNode("end_1"),
        endNode("end_2"),
      ),
      connections = listOf(
        seqConn("c1", "start", "cond_1"),
        trueConn("c2", "cond_1", "act_a"),
        falseConn("c3", "cond_1", "act_b"),
        seqConn("c4", "act_a", "end_1"),
        seqConn("c5", "act_b", "act_c"),
        seqConn("c6", "act_c", "end_2"),
      ),
    )

    val compiledDistinct = WorkflowCompiler.compile(wfDistinctEnds)
    assertTrue("Expected Case C (distinct ENDs) to compile: $compiledDistinct", compiledDistinct is WorkflowCompilationResult.Success)
    val planDistinct = (compiledDistinct as WorkflowCompilationResult.Success).plan

    val trueDistinct = simulateBranchExecution(planDistinct.compiledActions, mapOf("cond_1" to true))
    assertEquals(listOf("Action A"), trueDistinct.executedClicks)
    assertEquals(listOf("Action B", "Action C"), trueDistinct.skippedClicks)

    val falseDistinct = simulateBranchExecution(planDistinct.compiledActions, mapOf("cond_1" to false))
    assertEquals(listOf("Action B", "Action C"), falseDistinct.executedClicks)
    assertEquals(listOf("Action A"), falseDistinct.skippedClicks)
  }

  @Test
  fun `Case D - empty FALSE branch directly to END or merge node omits redundant ELSE and skips A when FALSE`() = runBlocking {
    val wf = buildWorkflow(
      id = "wf_m81_case_d",
      nodes = listOf(
        startNode("start"),
        condNode("cond_1", "Optional Action A", "price", 50.0),
        actionNode("act_a", "Action A", "#btn-a"),
        endNode("end"),
      ),
      connections = listOf(
        seqConn("c1", "start", "cond_1"),
        trueConn("c2", "cond_1", "act_a"),
        falseConn("c3", "cond_1", "end"),
        seqConn("c4", "act_a", "end"),
      ),
    )

    val compiled = WorkflowCompiler.compile(wf)
    assertTrue("Expected Case D to compile: $compiled", compiled is WorkflowCompilationResult.Success)
    val plan = (compiled as WorkflowCompilationResult.Success).plan

    assertEquals(
      listOf(RecordedActionType.IF, RecordedActionType.CLICK, RecordedActionType.END_IF),
      plan.compiledActions.map { it.actionType },
    )

    val trueTrace = simulateBranchExecution(plan.compiledActions, mapOf("cond_1" to true))
    assertEquals(listOf("Action A"), trueTrace.executedClicks)
    assertTrue(trueTrace.skippedClicks.isEmpty())

    val falseTrace = simulateBranchExecution(plan.compiledActions, mapOf("cond_1" to false))
    assertTrue(falseTrace.executedClicks.isEmpty())
    assertEquals(listOf("Action A"), falseTrace.skippedClicks)
  }

  @Test
  fun `Case E - empty TRUE branch directly to END or merge node executes nothing on TRUE and executes B on FALSE`() = runBlocking {
    val wf = buildWorkflow(
      id = "wf_m81_case_e",
      nodes = listOf(
        startNode("start"),
        condNode("cond_1", "Empty True Branch", "price", 50.0),
        actionNode("act_b", "Action B", "#btn-b"),
        endNode("end"),
      ),
      connections = listOf(
        seqConn("c1", "start", "cond_1"),
        trueConn("c2", "cond_1", "end"),
        falseConn("c3", "cond_1", "act_b"),
        seqConn("c4", "act_b", "end"),
      ),
    )

    val compiled = WorkflowCompiler.compile(wf)
    assertTrue("Expected Case E to compile: $compiled", compiled is WorkflowCompilationResult.Success)
    val plan = (compiled as WorkflowCompilationResult.Success).plan

    assertEquals(
      listOf(
        RecordedActionType.IF,
        RecordedActionType.ELSE,
        RecordedActionType.CLICK,
        RecordedActionType.END_IF,
      ),
      plan.compiledActions.map { it.actionType },
    )

    val trueTrace = simulateBranchExecution(plan.compiledActions, mapOf("cond_1" to true))
    assertTrue("TRUE branch should execute no clicks", trueTrace.executedClicks.isEmpty())
    assertEquals(listOf("Action B"), trueTrace.skippedClicks)

    val falseTrace = simulateBranchExecution(plan.compiledActions, mapOf("cond_1" to false))
    assertEquals(listOf("Action B"), falseTrace.executedClicks)
    assertTrue(falseTrace.skippedClicks.isEmpty())
  }

  @Test
  fun `Case F - nested conditions evaluate all 3 branch combinations with exact execution and skipping`() = runBlocking {
    val wf = buildWorkflow(
      id = "wf_m81_case_f",
      nodes = listOf(
        startNode("start"),
        condNode("cond_1", "Condition 1", "price", 50.0),
        condNode("cond_2", "Condition 2", "rating", 4.5),
        actionNode("act_a", "Action A", "#btn-a"),
        actionNode("act_b", "Action B", "#btn-b"),
        actionNode("act_c", "Action C", "#btn-c"),
        endNode("end"),
      ),
      connections = listOf(
        seqConn("c1", "start", "cond_1"),
        trueConn("c2", "cond_1", "cond_2"),
        falseConn("c3", "cond_1", "act_c"),
        trueConn("c4", "cond_2", "act_a"),
        falseConn("c5", "cond_2", "act_b"),
        seqConn("c6", "act_a", "end"),
        seqConn("c7", "act_b", "end"),
        seqConn("c8", "act_c", "end"),
      ),
    )

    val compiled = WorkflowCompiler.compile(wf)
    assertTrue("Expected Case F to compile: $compiled", compiled is WorkflowCompilationResult.Success)
    val plan = (compiled as WorkflowCompilationResult.Success).plan

    val traceTT = simulateBranchExecution(plan.compiledActions, mapOf("cond_1" to true, "cond_2" to true))
    assertEquals(listOf("Action A"), traceTT.executedClicks)
    assertEquals(setOf("Action B", "Action C"), traceTT.skippedClicks.toSet())

    val traceTF = simulateBranchExecution(plan.compiledActions, mapOf("cond_1" to true, "cond_2" to false))
    assertEquals(listOf("Action B"), traceTF.executedClicks)
    assertEquals(setOf("Action A", "Action C"), traceTF.skippedClicks.toSet())

    val traceF = simulateBranchExecution(plan.compiledActions, mapOf("cond_1" to false, "cond_2" to true))
    assertEquals(listOf("Action C"), traceF.executedClicks)
    assertEquals(setOf("Action A", "Action B"), traceF.skippedClicks.toSet())
  }

  @Test
  fun `Case G - all 5 invalid cross-branch connection patterns are rejected by validator and compiler`() = runBlocking {
    // Pattern 1: Direct cross-branch jump from TRUE sub-branch into FALSE branch without reconverging at valid merge node
    val pattern1 = buildWorkflow(
      id = "wf_m81_case_g1",
      nodes = listOf(
        startNode("start"),
        condNode("cond_1", "Outer Cond", "price", 50.0),
        condNode("cond_2", "Inner Cond", "stock", 1.0),
        actionNode("act_a1", "Action A1", "#a1"),
        actionNode("act_b1", "Action B1", "#b1"),
        actionNode("act_b2", "Action B2", "#b2"),
        endNode("end_1"),
        endNode("end_2"),
      ),
      connections = listOf(
        seqConn("c1", "start", "cond_1"),
        trueConn("c2", "cond_1", "cond_2"),
        falseConn("c3", "cond_1", "act_b1"),
        seqConn("c4", "act_b1", "act_b2"),
        seqConn("c5", "act_b2", "end_2"),
        trueConn("c6", "cond_2", "act_a1"),
        seqConn("c7", "act_a1", "end_1"),
        // Cross-branch jump from cond_2 FALSE directly into act_b2 inside cond_1's FALSE branch!
        falseConn("c8", "cond_2", "act_b2"),
      ),
    )
    assertRejected(pattern1, "Pattern G1 (direct cross-branch jump to node inside FALSE branch)")

    // Pattern 2: Connection jumping into the middle of another conditional region
    val pattern2 = buildWorkflow(
      id = "wf_m81_case_g2",
      nodes = listOf(
        startNode("start"),
        condNode("cond_1", "Outer Cond", "price", 50.0),
        actionNode("act_a1", "Action A1", "#a1"),
        condNode("cond_2", "Inner Cond", "stock", 1.0),
        actionNode("act_b1", "Action B1", "#b1"),
        actionNode("act_b2", "Action B2", "#b2"),
        actionNode("act_b3", "Action B3", "#b3"),
        actionNode("act_merge", "Merge", "#merge"),
        endNode("end"),
      ),
      connections = listOf(
        seqConn("c1", "start", "cond_1"),
        trueConn("c2", "cond_1", "act_a1"),
        falseConn("c3", "cond_1", "cond_2"),
        trueConn("c4", "cond_2", "act_b1"),
        seqConn("c5", "act_b1", "act_b2"),
        seqConn("c6", "act_b2", "act_merge"),
        falseConn("c7", "cond_2", "act_b3"),
        seqConn("c8", "act_b3", "act_merge"),
        // Jump from act_a1 (in TRUE branch) directly into act_b2 inside cond_2's TRUE region!
        seqConn("c9", "act_a1", "act_b2"),
        seqConn("c10", "act_merge", "end"),
      ),
    )
    assertRejected(pattern2, "Pattern G2 (jumping into the middle of another conditional region)")

    // Pattern 3: Connection creating a cycle
    val pattern3 = buildWorkflow(
      id = "wf_m81_case_g3",
      nodes = listOf(
        startNode("start"),
        condNode("cond_1", "Loop Cond", "price", 50.0),
        actionNode("act_a", "Action A", "#a"),
        endNode("end"),
      ),
      connections = listOf(
        seqConn("c1", "start", "cond_1"),
        trueConn("c2", "cond_1", "act_a"),
        seqConn("c3", "act_a", "cond_1"), // back-edge cycle
        falseConn("c4", "cond_1", "end"),
      ),
    )
    val val3 = WorkflowGraphValidator.validate(pattern3)
    assertFalse(val3.isValid)
    assertTrue(val3.errors.any { it.code == "CYCLE_DETECTED" })
    assertTrue(WorkflowCompiler.compile(pattern3) is WorkflowCompilationResult.Failure)

    // Pattern 4: Connection producing multiple entries into a branch body without a single valid merge point
    val pattern4 = buildWorkflow(
      id = "wf_m81_case_g4",
      nodes = listOf(
        startNode("start"),
        condNode("cond_1", "Root Cond", "price", 50.0),
        condNode("cond_2", "Left Cond", "stock", 1.0),
        condNode("cond_3", "Right Cond", "rating", 4.0),
        actionNode("act_m1", "Merge Entry 1", "#m1"),
        actionNode("act_m2", "Merge Entry 2", "#m2"),
        endNode("end"),
      ),
      connections = listOf(
        seqConn("c1", "start", "cond_1"),
        trueConn("c2", "cond_1", "cond_2"),
        falseConn("c3", "cond_1", "cond_3"),
        trueConn("c4", "cond_2", "act_m1"),
        falseConn("c5", "cond_2", "act_m2"),
        trueConn("c6", "cond_3", "act_m1"),
        falseConn("c7", "cond_3", "act_m2"),
        seqConn("c8", "act_m1", "act_m2"),
        seqConn("c9", "act_m2", "end"),
      ),
    )
    assertRejected(pattern4, "Pattern G4 (multiple entries into shared region without single merge point)")

    // Pattern 5: Connection leaving a node with ambiguous execution order (parallel fan-out / incomparable merges)
    val pattern5 = buildWorkflow(
      id = "wf_m81_case_g5",
      nodes = listOf(
        startNode("start"),
        actionNode("act_split", "Ambiguous Fanout", "#split"),
        actionNode("act_a", "Action A", "#a"),
        actionNode("act_b", "Action B", "#b"),
        endNode("end"),
      ),
      connections = listOf(
        seqConn("c1", "start", "act_split"),
        seqConn("c2", "act_split", "act_a"),
        seqConn("c3", "act_split", "act_b"),
        seqConn("c4", "act_a", "end"),
        seqConn("c5", "act_b", "end"),
      ),
    )
    val val5 = WorkflowGraphValidator.validate(pattern5)
    assertFalse(val5.isValid)
    assertTrue(val5.errors.any { it.code == "PARALLEL_FANOUT_UNSUPPORTED" })
    assertTrue(WorkflowCompiler.compile(pattern5) is WorkflowCompilationResult.Failure)
  }

  private suspend fun assertRejected(workflow: WorkflowDefinition, label: String) {
    val validation = WorkflowGraphValidator.validate(workflow)
    assertFalse("Expected $label to be rejected by validator, but was valid", validation.isValid)
    val compiled = WorkflowCompiler.compile(workflow)
    assertTrue("Expected $label to fail compilation", compiled is WorkflowCompilationResult.Failure)
  }

  private data class BranchSimulationTrace(
    val executedClicks: List<String>,
    val skippedClicks: List<String>,
  )

  /**
   * Simulates the exact step-index jump table produced by ConditionExecutionPlanner
   * and used by AutomationExecutionCoordinator at runtime.
   */
  private fun simulateBranchExecution(
    actions: List<RecordedActionRecord>,
    conditionDecisionsByNodeId: Map<String, Boolean>,
  ): BranchSimulationTrace {
    val planRes = ConditionExecutionPlanner.validateAndPlan(actions)
    assertTrue("Compiled actions must form a valid ConditionalExecutionPlan: $planRes", planRes is ConditionalPlanResult.Valid)
    val execPlan = (planRes as ConditionalPlanResult.Valid).plan

    val executed = mutableListOf<String>()
    val skippedIndices = mutableSetOf<Int>()
    val completedBlocks = mutableSetOf<String>()

    var index = 0
    while (index < actions.size) {
      val action = actions[index]
      val blockId = action.payload.conditionBlockId ?: execPlan.enclosingBlockIdByIndex[index]

      if ((action.actionType == RecordedActionType.ELSE_IF || action.actionType == RecordedActionType.ELSE) &&
        blockId != null && blockId in completedBlocks
      ) {
        val endIfIdx = execPlan.blocksById[blockId]!!.endIfIndex
        for (i in index until endIfIdx) {
          skippedIndices.add(i)
        }
        index = endIfIdx
        continue
      }

      when (action.actionType) {
        RecordedActionType.IF, RecordedActionType.ELSE_IF -> {
          val matchingNodeEntry = conditionDecisionsByNodeId.entries.first { (nodeId, _) ->
            action.id.contains("_${nodeId}_")
          }
          val decision = matchingNodeEntry.value
          if (decision) {
            if (blockId != null) completedBlocks.add(blockId)
            index += 1
          } else {
            val targetIdx = execPlan.nextBranchIndex(index) ?: (index + 1)
            for (i in (index + 1) until targetIdx) {
              skippedIndices.add(i)
            }
            index = targetIdx
          }
        }
        RecordedActionType.ELSE -> {
          if (blockId != null) completedBlocks.add(blockId)
          index += 1
        }
        RecordedActionType.END_IF -> {
          if (blockId != null) completedBlocks.remove(blockId)
          index += 1
        }
        RecordedActionType.CLICK -> {
          executed.add(action.description)
          index += 1
        }
        else -> {
          index += 1
        }
      }
    }

    val skippedClicks = skippedIndices.sorted()
      .map { actions[it] }
      .filter { it.actionType == RecordedActionType.CLICK }
      .map { it.description }

    return BranchSimulationTrace(executedClicks = executed, skippedClicks = skippedClicks)
  }

  private fun buildWorkflow(
    id: String,
    nodes: List<WorkflowNode>,
    connections: List<WorkflowConnection>,
  ) = WorkflowDefinition(
    id = id,
    name = "Workflow $id",
    profileId = "default_profile",
    graph = WorkflowGraph(nodes = nodes, connections = connections),
    startNodeId = nodes.firstOrNull { it.nodeType == WorkflowNodeType.START }?.id,
    endNodeIds = nodes.filter { it.nodeType == WorkflowNodeType.END }.map { it.id },
  )

  private fun startNode(id: String) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.START,
    displayName = "Start",
    position = WorkflowNodePosition(100f, 60f),
    config = WorkflowNodeConfig.StartConfig(),
  )

  private fun endNode(id: String) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.END,
    displayName = "End $id",
    position = WorkflowNodePosition(100f, 500f),
    config = WorkflowNodeConfig.EndConfig(),
  )

  private fun actionNode(id: String, name: String, selector: String) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.ACTION,
    displayName = name,
    position = WorkflowNodePosition(100f, 200f),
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
    position = WorkflowNodePosition(100f, 140f),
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
