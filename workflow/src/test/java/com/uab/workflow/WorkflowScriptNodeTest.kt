package com.uab.workflow

import com.uab.recorder.RecordedActionType
import com.uab.scripting.ScriptFailurePolicy
import com.uab.scripting.ScriptOutputMapping
import com.uab.scripting.ScriptOutputScope
import com.uab.scripting.ScriptSerializer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkflowScriptNodeTest {

  private fun buildScriptWorkflow(
    scriptId: String = "scr_price",
    boundRevision: Int = 1,
    boundFingerprint: String = "fp_rev_1",
    inputVariables: List<String> = listOf("price"),
    outputMappings: List<ScriptOutputMapping> = listOf(
      ScriptOutputMapping("discounted", "discounted_price", ScriptOutputScope.EXECUTION)
    ),
  ): WorkflowDefinition {
    val start = WorkflowNode(
      id = "n_start",
      nodeType = WorkflowNodeType.START,
      displayName = "Start",
      config = WorkflowNodeConfig.StartConfig(),
    )
    val scriptNode = WorkflowNode(
      id = "n_script",
      nodeType = WorkflowNodeType.SCRIPT,
      displayName = "Apply Discount",
      config = WorkflowNodeConfig.ScriptConfig(
        scriptId = scriptId,
        scriptName = "Apply Discount",
        boundRevision = boundRevision,
        boundFingerprint = boundFingerprint,
        inputVariables = inputVariables,
        outputMappings = outputMappings,
        failurePolicy = ScriptFailurePolicy.FAIL_EXECUTION,
      ),
      linkedScriptId = scriptId,
    )
    val end = WorkflowNode(
      id = "n_end",
      nodeType = WorkflowNodeType.END,
      displayName = "End",
      config = WorkflowNodeConfig.EndConfig(),
    )
    return WorkflowDefinition(
      id = "wf_script_1",
      name = "Price Script Flow",
      profileId = "default_profile",
      graph = WorkflowGraph(
        nodes = listOf(start, scriptNode, end),
        connections = listOf(
          WorkflowConnection(
            id = "c1",
            sourceNodeId = "n_start",
            sourcePortId = WorkflowPorts.PORT_OUT,
            destinationNodeId = "n_script",
            destinationPortId = WorkflowPorts.PORT_IN,
            connectionType = WorkflowConnectionType.SEQUENCE,
          ),
          WorkflowConnection(
            id = "c2",
            sourceNodeId = "n_script",
            sourcePortId = WorkflowPorts.PORT_OUT,
            destinationNodeId = "n_end",
            destinationPortId = WorkflowPorts.PORT_IN,
            connectionType = WorkflowConnectionType.SEQUENCE,
          ),
        ),
      ),
    )
  }

  @Test
  fun `workflow containing valid bound SCRIPT node compiles cleanly into EXECUTE_SCRIPT action`() = runBlocking {
    val lookup = object : WorkflowReferenceLookup {
      override suspend fun scriptExists(scriptId: String): Boolean = scriptId == "scr_price"
      override suspend fun getScriptRevisionAndFingerprint(scriptId: String): Pair<Int, String>? =
        if (scriptId == "scr_price") 1 to "fp_rev_1" else null
    }
    val wf = buildScriptWorkflow(boundRevision = 1, boundFingerprint = "fp_rev_1")

    val validation = WorkflowGraphValidator.validate(wf, lookup)
    assertTrue("Expected valid workflow: ${validation.issues}", validation.isValid)

    val compiled = WorkflowCompiler.compile(wf, lookup)
    assertTrue("Expected compilation success: $compiled", compiled is WorkflowCompilationResult.Success)
    val plan = (compiled as WorkflowCompilationResult.Success).plan
    assertEquals(1, plan.compiledActions.size)

    val action = plan.compiledActions.single()
    assertEquals(RecordedActionType.EXECUTE_SCRIPT, action.actionType)
    val payloadRes = ScriptSerializer().deserializeActionPayload(action.payload.scriptExecutionPayloadJson)
    assertTrue(payloadRes is com.uab.core.AppResult.Success)
    val payload = (payloadRes as com.uab.core.AppResult.Success).value
    assertEquals("scr_price", payload.scriptId)
    assertEquals(1, payload.expectedRevision)
    assertEquals("fp_rev_1", payload.expectedFingerprint)
    assertEquals(listOf("price"), payload.inputVariables)
    assertEquals(1, payload.outputMappings.size)
    assertEquals("discounted_price", payload.outputMappings.single().targetVariableName)
  }

  @Test
  fun `validator and compiler block compilation with SCRIPT_REVISION_OUTDATED when referenced script changes`() = runBlocking {
    val updatedLookup = object : WorkflowReferenceLookup {
      override suspend fun scriptExists(scriptId: String): Boolean = scriptId == "scr_price"
      override suspend fun getScriptRevisionAndFingerprint(scriptId: String): Pair<Int, String>? =
        if (scriptId == "scr_price") 2 to "fp_rev_2" else null
    }
    val staleWorkflow = buildScriptWorkflow(boundRevision = 1, boundFingerprint = "fp_rev_1")

    val validation = WorkflowGraphValidator.validate(staleWorkflow, updatedLookup)
    assertFalse(validation.isValid)
    assertTrue(
      "Expected SCRIPT_REVISION_OUTDATED, got ${validation.errors}",
      validation.errors.any { it.code == "SCRIPT_REVISION_OUTDATED" && it.nodeId == "n_script" },
    )

    val compiled = WorkflowCompiler.compile(staleWorkflow, updatedLookup)
    assertTrue(compiled is WorkflowCompilationResult.Failure)

    // Rebinding to rev 2 + fp_rev_2 allows clean compilation again
    val reboundWorkflow = buildScriptWorkflow(boundRevision = 2, boundFingerprint = "fp_rev_2")
    val recompiled = WorkflowCompiler.compile(reboundWorkflow, updatedLookup)
    assertTrue("Expected rebound compilation success, got $recompiled", recompiled is WorkflowCompilationResult.Success)
  }

  @Test
  fun `validator rejects missing script reference or prohibited sensitive script input variable`() = runBlocking {
    val missingLookup = object : WorkflowReferenceLookup {
      override suspend fun scriptExists(scriptId: String): Boolean = false
      override suspend fun getScriptRevisionAndFingerprint(scriptId: String): Pair<Int, String>? = null
    }
    val missingWf = buildScriptWorkflow()
    val resMissing = WorkflowGraphValidator.validate(missingWf, missingLookup)
    assertFalse(resMissing.isValid)
    assertTrue(resMissing.errors.any { it.code == "SCRIPT_NOT_FOUND" })

    val okLookup = object : WorkflowReferenceLookup {
      override suspend fun scriptExists(scriptId: String): Boolean = true
      override suspend fun getScriptRevisionAndFingerprint(scriptId: String): Pair<Int, String>? = 1 to "fp_rev_1"
    }
    val sensitiveWf = buildScriptWorkflow(inputVariables = listOf("password"))
    val resSens = WorkflowGraphValidator.validate(sensitiveWf, okLookup)
    assertFalse(resSens.isValid)
    assertTrue(resSens.errors.any { it.code == "SENSITIVE_VARIABLE_NAME_BLOCKED" })
  }
}
