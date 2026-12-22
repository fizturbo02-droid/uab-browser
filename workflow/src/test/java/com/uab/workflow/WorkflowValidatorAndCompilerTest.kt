package com.uab.workflow

import com.uab.conditions.ConditionDefinition
import com.uab.conditions.ConditionErrorPolicy
import com.uab.conditions.ConditionExecutionPlanner
import com.uab.conditions.ConditionNode
import com.uab.conditions.ConditionOperand
import com.uab.conditions.ConditionOperandType
import com.uab.conditions.ConditionOperator
import com.uab.conditions.ConditionValueType
import com.uab.conditions.LogicalOperator
import com.uab.core.AppResult
import com.uab.extraction.VariableDataType
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecordingValidator
import com.uab.recorder.SerializedSelector
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkflowValidatorAndCompilerTest {

  private val fakeLookup = object : WorkflowReferenceLookup {
    override suspend fun recordingExists(recordingId: String): Boolean = recordingId == "rec_valid"
    override suspend fun actionExists(recordingId: String, actionId: String): Boolean =
      recordingId == "rec_valid" && actionId == "act_valid"
    override suspend fun extractionExists(extractionDefinitionId: String): Boolean =
      extractionDefinitionId == "ext_valid"
  }

  @Test
  fun `starter workflow validates and compiles to empty action list with deterministic fingerprint`() = runBlocking {
    val starter = WorkflowGraphValidator.createStarterWorkflow(
      id = "wf_starter",
      name = "Starter Workflow",
      profileId = "default_profile",
    )

    val validation = WorkflowGraphValidator.validate(starter, fakeLookup)
    assertTrue("Expected starter workflow to be valid: ${validation.issues}", validation.isValid)
    assertTrue(validation.errors.isEmpty())

    val compiled1 = WorkflowCompiler.compile(starter, fakeLookup)
    val compiled2 = WorkflowCompiler.compile(starter, fakeLookup)
    assertTrue(compiled1 is WorkflowCompilationResult.Success)
    assertTrue(compiled2 is WorkflowCompilationResult.Success)
    val plan1 = (compiled1 as WorkflowCompilationResult.Success).plan
    val plan2 = (compiled2 as WorkflowCompilationResult.Success).plan

    assertEquals(0, plan1.compiledActions.size)
    assertEquals(plan1.compilationFingerprint, plan2.compilationFingerprint)
    assertEquals(64, plan1.compilationFingerprint.length)
  }

  @Test
  fun `validator rejects missing START multiple START and missing END nodes`() = runBlocking {
    val endNode = endNode("end_1")

    val missingStart = baseWorkflow(
      nodes = listOf(endNode),
      connections = emptyList(),
    )
    val resMissingStart = WorkflowGraphValidator.validate(missingStart)
    assertFalse(resMissingStart.isValid)
    assertTrue(resMissingStart.errors.any { it.code == "MISSING_START_NODE" })

    val start1 = startNode("start_1")
    val start2 = startNode("start_2")
    val multiStart = baseWorkflow(
      nodes = listOf(start1, start2, endNode),
      connections = listOf(
        seqConn("c1", "start_1", "end_1"),
        seqConn("c2", "start_2", "end_1"),
      ),
    )
    val resMultiStart = WorkflowGraphValidator.validate(multiStart)
    assertFalse(resMultiStart.isValid)
    assertTrue(resMultiStart.errors.any { it.code == "MULTIPLE_START_NODES" })

    val click = actionNode("act_1", "Click Submit", "#submit")
    val missingEnd = baseWorkflow(
      nodes = listOf(start1, click),
      connections = listOf(seqConn("c1", "start_1", "act_1")),
    )
    val resMissingEnd = WorkflowGraphValidator.validate(missingEnd)
    assertFalse(resMissingEnd.isValid)
    assertTrue(resMissingEnd.errors.any { it.code == "MISSING_END_NODE" })
    assertTrue(resMissingEnd.errors.any { it.code == "DEAD_END_PATH" })
  }

  @Test
  fun `validator rejects disconnected nodes unreachable nodes dead ends and parallel fan-out`() = runBlocking {
    val start = startNode("start_1")
    val end = endNode("end_1")
    val orphan = actionNode("orphan_1", "Orphan Click", "#orphan")

    val withOrphan = baseWorkflow(
      nodes = listOf(start, end, orphan),
      connections = listOf(seqConn("c1", "start_1", "end_1")),
    )
    val resOrphan = WorkflowGraphValidator.validate(withOrphan)
    assertFalse(resOrphan.isValid)
    assertTrue(resOrphan.errors.any { it.code == "DISCONNECTED_NODE" && it.nodeId == "orphan_1" })
    assertTrue(resOrphan.errors.any { it.code == "UNREACHABLE_NODE" && it.nodeId == "orphan_1" })
    assertTrue(resOrphan.errors.any { it.code == "DEAD_END_PATH" && it.nodeId == "orphan_1" })

    val branchA = actionNode("act_a", "Branch A", "#a")
    val branchB = actionNode("act_b", "Branch B", "#b")
    val fanOut = baseWorkflow(
      nodes = listOf(start, branchA, branchB, end),
      connections = listOf(
        seqConn("c1", "start_1", "act_a"),
        seqConn("c2", "start_1", "act_b"),
        seqConn("c3", "act_a", "end_1"),
        seqConn("c4", "act_b", "end_1"),
      ),
    )
    val resFanOut = WorkflowGraphValidator.validate(fanOut)
    assertFalse(resFanOut.isValid)
    assertTrue(resFanOut.errors.any { it.code == "PARALLEL_FANOUT_UNSUPPORTED" })
  }

  @Test
  fun `validator rejects CONDITION missing TRUE or FALSE branch`() = runBlocking {
    val start = startNode("start_1")
    val cond = conditionNode("cond_1", "Check Price", "price", 100.0)
    val end = endNode("end_1")

    val missingFalse = baseWorkflow(
      nodes = listOf(start, cond, end),
      connections = listOf(
        seqConn("c1", "start_1", "cond_1"),
        WorkflowConnection("c_true", "cond_1", WorkflowPorts.PORT_TRUE, "end_1", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_TRUE),
      ),
    )
    val resMissingFalse = WorkflowGraphValidator.validate(missingFalse)
    assertFalse(resMissingFalse.isValid)
    assertTrue(resMissingFalse.errors.any { it.code == "CONDITION_MISSING_FALSE_BRANCH" })
  }

  @Test
  fun `validator rejects self loops and cycles`() = runBlocking {
    val start = startNode("start_1")
    val actA = actionNode("act_a", "Step A", "#a")
    val actB = actionNode("act_b", "Step B", "#b")
    val end = endNode("end_1")

    val selfLoop = baseWorkflow(
      nodes = listOf(start, actA, end),
      connections = listOf(
        seqConn("c1", "start_1", "act_a"),
        seqConn("c_self", "act_a", "act_a"),
      ),
    )
    val resSelfLoop = WorkflowGraphValidator.validate(selfLoop)
    assertFalse(resSelfLoop.isValid)
    assertTrue(resSelfLoop.errors.any { it.code == "SELF_LOOP_NOT_ALLOWED" })

    val cond = conditionNode("cond_1", "Loop Check", "count", 5.0)
    val cycleGraph = baseWorkflow(
      nodes = listOf(start, actA, cond, actB, end),
      connections = listOf(
        seqConn("c1", "start_1", "act_a"),
        seqConn("c2", "act_a", "cond_1"),
        WorkflowConnection("c_t", "cond_1", WorkflowPorts.PORT_TRUE, "act_b", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_TRUE),
        WorkflowConnection("c_f", "cond_1", WorkflowPorts.PORT_FALSE, "end_1", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_FALSE),
        seqConn("c_back", "act_b", "act_a"),
      ),
    )
    val resCycle = WorkflowGraphValidator.validate(cycleGraph)
    assertFalse(resCycle.isValid)
    assertTrue(resCycle.errors.any { it.code == "CYCLE_DETECTED" })
  }

  @Test
  fun `validator rejects cross-branch jump that bypasses merge node`() = runBlocking {
    val start = startNode("start_1")
    val cond1 = conditionNode("cond_1", "Outer If", "price", 100.0)
    val cond2 = conditionNode("cond_2", "Inner If", "stock", 1.0)
    val trueStep = actionNode("act_t", "True Step", "#t")
    val falseStep = actionNode("act_f", "False Step", "#f")
    val mergeStep = actionNode("act_merge", "Shared Merge", "#merge")
    val postMergeStep = actionNode("act_post", "Post Merge", "#post")
    val end = endNode("end_1")

    val crossBranch = baseWorkflow(
      nodes = listOf(start, cond1, cond2, trueStep, falseStep, mergeStep, postMergeStep, end),
      connections = listOf(
        seqConn("c1", "start_1", "cond_1"),
        WorkflowConnection("c2", "cond_1", WorkflowPorts.PORT_TRUE, "cond_2", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_TRUE),
        WorkflowConnection("c3", "cond_1", WorkflowPorts.PORT_FALSE, "act_f", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_FALSE),
        WorkflowConnection("c4", "cond_2", WorkflowPorts.PORT_TRUE, "act_t", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_TRUE),
        WorkflowConnection("c5", "cond_2", WorkflowPorts.PORT_FALSE, "act_post", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_FALSE),
        seqConn("c6", "act_t", "act_merge"),
        seqConn("c7", "act_f", "act_merge"),
        seqConn("c8", "act_merge", "act_post"),
        seqConn("c9", "act_post", "end_1"),
      ),
    )

    val res = WorkflowGraphValidator.validate(crossBranch)
    assertFalse(res.isValid)
    assertTrue(
      "Expected cross-branch or convergence error, got: ${res.errors.map { it.code }}",
      res.errors.any {
        it.code == "UNSUPPORTED_CROSS_BRANCH_CONNECTION" ||
          it.code == "INVALID_BRANCH_CONVERGENCE" ||
          it.code == "AMBIGUOUS_EXECUTION_ORDER"
      },
    )
  }

  @Test
  fun `valid IF ELSE convergence compiles into deterministic sequential plan compatible with RecordingValidator and ConditionExecutionPlanner`() = runBlocking {
    val start = startNode("start_1")
    val varSet = variableNode("var_1", "Init Coupon", "coupon", "SAVE20")
    val extract = extractionNode("ext_1", "Extract Price", "ext_valid", "price")
    val cond = conditionNode("cond_1", "If Price < 100", "price", 100.0)
    val trueClick = actionNode("act_deal", "Apply Deal", "#apply-deal")
    val falseClick = actionNode("act_reg", "Regular Checkout", "#regular-checkout")
    val mergeClick = actionNode("act_continue", "Continue to Review", "#continue")
    val note = WorkflowNode(
      id = "note_1",
      nodeType = WorkflowNodeType.NOTE,
      displayName = "Author Note",
      position = WorkflowNodePosition(400f, 80f),
      config = WorkflowNodeConfig.NoteConfig(text = "Unconnected canvas annotation"),
    )
    val end = endNode("end_1")

    val workflow = baseWorkflow(
      nodes = listOf(start, varSet, extract, cond, trueClick, falseClick, mergeClick, note, end),
      connections = listOf(
        seqConn("c1", "start_1", "var_1"),
        seqConn("c2", "var_1", "ext_1"),
        seqConn("c3", "ext_1", "cond_1"),
        WorkflowConnection("c4", "cond_1", WorkflowPorts.PORT_TRUE, "act_deal", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_TRUE),
        WorkflowConnection("c5", "cond_1", WorkflowPorts.PORT_FALSE, "act_reg", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_FALSE),
        seqConn("c6", "act_deal", "act_continue"),
        seqConn("c7", "act_reg", "act_continue"),
        seqConn("c8", "act_continue", "end_1"),
      ),
    )

    val validation = WorkflowGraphValidator.validate(workflow, fakeLookup)
    assertTrue("Expected valid workflow, got: ${validation.issues}", validation.isValid)

    val compiled = WorkflowCompiler.compile(workflow, fakeLookup)
    assertTrue("Expected compilation success: $compiled", compiled is WorkflowCompilationResult.Success)
    val plan = (compiled as WorkflowCompilationResult.Success).plan

    assertEquals(
      listOf(
        RecordedActionType.SET_VARIABLE,
        RecordedActionType.EXTRACT_DATA,
        RecordedActionType.IF,
        RecordedActionType.CLICK,
        RecordedActionType.ELSE,
        RecordedActionType.CLICK,
        RecordedActionType.END_IF,
        RecordedActionType.CLICK,
      ),
      plan.compiledActions.map { it.actionType },
    )
    assertEquals((1..8).toList(), plan.compiledActions.map { it.sequenceNumber })

    assertEquals(listOf(2, 4, 6), plan.sourceNodeIdToActionIndices["cond_1"])
    assertFalse("NOTE node must be omitted from compiled plan", plan.sourceNodeIdToActionIndices.containsKey("note_1"))

    plan.compiledActions.forEach { action ->
      assertTrue(RecordingValidator.validateAction(action) is AppResult.Success)
    }
    assertTrue(ConditionExecutionPlanner.validateAndPlan(plan.compiledActions) is com.uab.conditions.ConditionalPlanResult.Valid)

    // Changing action selector changes the SHA-256 compilationFingerprint
    val modifiedClick = trueClick.copy(
      config = (trueClick.config as WorkflowNodeConfig.ActionConfig).copy(
        target = RecordedTargetMetadata(
          tagName = "button",
          elementCategory = "BUTTON",
          primarySelector = SerializedSelector("CSS", "#apply-vip-deal"),
        )
      )
    )
    val modifiedWorkflow = workflow.copy(
      graph = workflow.graph.copy(
        nodes = workflow.graph.nodes.map { if (it.id == "act_deal") modifiedClick else it }
      )
    )
    val modifiedPlan = (WorkflowCompiler.compile(modifiedWorkflow, fakeLookup) as WorkflowCompilationResult.Success).plan
    assertNotEquals(plan.compilationFingerprint, modifiedPlan.compilationFingerprint)
  }

  @Test
  fun `validator enforces NOTE isolation disabled node rules nesting depth and node limits`() = runBlocking {
    val start = startNode("start_1")
    val note = WorkflowNode(
      id = "note_1",
      nodeType = WorkflowNodeType.NOTE,
      displayName = "Note",
      position = WorkflowNodePosition(250f, 40f),
      config = WorkflowNodeConfig.NoteConfig(text = "Hello"),
    )
    val end = endNode("end_1")

    val connectedNote = baseWorkflow(
      nodes = listOf(start, note, end),
      connections = listOf(
        seqConn("c1", "start_1", "note_1"),
        seqConn("c2", "note_1", "end_1"),
      ),
    )
    val resNote = WorkflowGraphValidator.validate(connectedNote)
    assertFalse(resNote.isValid)
    assertTrue(resNote.errors.any { it.code == "NOTE_CANNOT_BE_CONNECTED" })

    // Disabled START is rejected; disabled ACTION is warning and omitted from compiled plan
    val disabledStart = baseWorkflow(
      nodes = listOf(start.copy(enabled = false), end),
      connections = listOf(seqConn("c1", "start_1", "end_1")),
    )
    assertTrue(WorkflowGraphValidator.validate(disabledStart).errors.any { it.code == "DISABLED_REQUIRED_CONTROL_NODE" })

    val disabledAction = actionNode("act_disabled", "Skipped Step", "#skip").copy(enabled = false)
    val withDisabledAction = baseWorkflow(
      nodes = listOf(start, disabledAction, end),
      connections = listOf(
        seqConn("c1", "start_1", "act_disabled"),
        seqConn("c2", "act_disabled", "end_1"),
      ),
    )
    val valDisabled = WorkflowGraphValidator.validate(withDisabledAction)
    assertTrue(valDisabled.isValid)
    assertTrue(valDisabled.warnings.any { it.code == "DISABLED_NODE_SKIPPED" })
    val compiledDisabled = (WorkflowCompiler.compile(withDisabledAction) as WorkflowCompilationResult.Success).plan
    assertEquals(0, compiledDisabled.compiledActions.size)

    // Nesting depth > maxNestingDepth rejected
    val cond1 = conditionNode("c_1", "Depth 1", "v1", 1.0)
    val cond2 = conditionNode("c_2", "Depth 2", "v2", 2.0)
    val nested = baseWorkflow(
      nodes = listOf(start, cond1, cond2, end),
      connections = listOf(
        seqConn("e1", "start_1", "c_1"),
        WorkflowConnection("e2", "c_1", WorkflowPorts.PORT_TRUE, "c_2", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_TRUE),
        WorkflowConnection("e3", "c_1", WorkflowPorts.PORT_FALSE, "end_1", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_FALSE),
        WorkflowConnection("e4", "c_2", WorkflowPorts.PORT_TRUE, "end_1", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_TRUE),
        WorkflowConnection("e5", "c_2", WorkflowPorts.PORT_FALSE, "end_1", WorkflowPorts.PORT_IN, WorkflowConnectionType.CONDITION_FALSE),
      ),
    )
    val resDepthExceeded = WorkflowGraphValidator.validate(nested, maxNestingDepth = 1)
    assertFalse(resDepthExceeded.isValid)
    assertTrue(resDepthExceeded.errors.any { it.code == "NESTING_DEPTH_EXCEEDED" })
  }

  @Test
  fun `validator rejects sensitive input actions sensitive variable names and cookie or storage paths`() = runBlocking {
    val start = startNode("start_1")
    val end = endNode("end_1")

    val passwordInputNode = WorkflowNode(
      id = "act_pw",
      nodeType = WorkflowNodeType.ACTION,
      displayName = "Type Password",
      position = WorkflowNodePosition(100f, 180f),
      config = WorkflowNodeConfig.ActionConfig(
        actionType = RecordedActionType.INPUT,
        description = "Type Password",
        payload = RecordedActionPayload(
          pageUrl = "https://example.com/login",
          inputText = "superSecret123",
        ),
        target = RecordedTargetMetadata(
          tagName = "input",
          elementCategory = "PASSWORD_INPUT",
          nameAttribute = "password",
          isSensitiveField = true,
          primarySelector = SerializedSelector("CSS", "input[name='password']"),
        ),
      ),
    )
    val pwWorkflow = baseWorkflow(
      nodes = listOf(start, passwordInputNode, end),
      connections = listOf(seqConn("c1", "start_1", "act_pw"), seqConn("c2", "act_pw", "end_1")),
    )
    val resPw = WorkflowGraphValidator.validate(pwWorkflow)
    assertFalse(resPw.isValid)
    assertTrue(resPw.errors.any { it.code == "SENSITIVE_INPUT_BLOCKED" })

    val cookieVarNode = WorkflowNode(
      id = "var_cookie",
      nodeType = WorkflowNodeType.VARIABLE,
      displayName = "Read Cookie",
      position = WorkflowNodePosition(100f, 180f),
      config = WorkflowNodeConfig.VariableConfig(
        operation = WorkflowVariableOperationType.SET,
        variableName = "auth_token",
        dataType = VariableDataType.STRING,
        valueExpression = "document.cookie",
      ),
    )
    val cookieWorkflow = baseWorkflow(
      nodes = listOf(start, cookieVarNode, end),
      connections = listOf(seqConn("c1", "start_1", "var_cookie"), seqConn("c2", "var_cookie", "end_1")),
    )
    val resCookie = WorkflowGraphValidator.validate(cookieWorkflow)
    assertFalse(resCookie.isValid)
    assertTrue(
      resCookie.errors.any {
        it.code == "SENSITIVE_VARIABLE_NAME_BLOCKED" || it.code == "SENSITIVE_DATA_BLOCKED"
      }
    )
  }

  private fun baseWorkflow(
    nodes: List<WorkflowNode>,
    connections: List<WorkflowConnection>,
  ): WorkflowDefinition = WorkflowDefinition(
    id = "wf_test",
    name = "Test Workflow",
    description = "Unit test workflow",
    profileId = "default_profile",
    schemaVersion = WorkflowVersion.CURRENT_SCHEMA_VERSION,
    revision = 1,
    createdAtMillis = 1000L,
    updatedAtMillis = 1000L,
    graph = WorkflowGraph(nodes = nodes, connections = connections),
    startNodeId = nodes.firstOrNull { it.nodeType == WorkflowNodeType.START }?.id,
    endNodeIds = nodes.filter { it.nodeType == WorkflowNodeType.END }.map { it.id },
  )

  private fun startNode(id: String) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.START,
    displayName = "Start",
    position = WorkflowNodePosition(100f, 40f),
    config = WorkflowNodeConfig.StartConfig(),
  )

  private fun endNode(id: String) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.END,
    displayName = "End",
    position = WorkflowNodePosition(100f, 400f),
    config = WorkflowNodeConfig.EndConfig(),
  )

  private fun seqConn(id: String, from: String, to: String) = WorkflowConnection(
    id = id,
    sourceNodeId = from,
    sourcePortId = WorkflowPorts.PORT_OUT,
    destinationNodeId = to,
    destinationPortId = WorkflowPorts.PORT_IN,
    connectionType = WorkflowConnectionType.SEQUENCE,
  )

  private fun actionNode(id: String, name: String, cssSelector: String) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.ACTION,
    displayName = name,
    position = WorkflowNodePosition(120f, 180f),
    config = WorkflowNodeConfig.ActionConfig(
      actionType = RecordedActionType.CLICK,
      description = name,
      payload = RecordedActionPayload(pageUrl = "https://shop.example.com"),
      target = RecordedTargetMetadata(
        tagName = "button",
        elementCategory = "BUTTON",
        accessibleName = name,
        primarySelector = SerializedSelector("CSS", cssSelector),
      ),
    ),
  )

  private fun variableNode(id: String, name: String, varName: String, value: String) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.VARIABLE,
    displayName = name,
    position = WorkflowNodePosition(120f, 140f),
    config = WorkflowNodeConfig.VariableConfig(
      operation = WorkflowVariableOperationType.SET,
      variableName = varName,
      dataType = VariableDataType.STRING,
      valueExpression = value,
    ),
  )

  private fun extractionNode(id: String, name: String, defId: String, outVar: String) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.EXTRACTION,
    displayName = name,
    position = WorkflowNodePosition(120f, 200f),
    config = WorkflowNodeConfig.ExtractionConfig(
      extractionDefinitionId = defId,
      outputVariableName = outVar,
    ),
    linkedExtractionDefinitionId = defId,
  )

  private fun conditionNode(id: String, name: String, variablePath: String, threshold: Double) = WorkflowNode(
    id = id,
    nodeType = WorkflowNodeType.CONDITION,
    displayName = name,
    position = WorkflowNodePosition(120f, 260f),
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
                variablePath = variablePath,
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
        summary = "$variablePath < $threshold",
      ),
      label = name,
    ),
  )
}
