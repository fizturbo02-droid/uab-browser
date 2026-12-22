package com.uab.workflow

import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.SerializedSelector
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkflowStartUrlCompilationTest {

  @Test
  fun `validates and compiles StartConfig full startUrl into CompiledWorkflowPlan`() = runBlocking {
    val startUrl = "https://portal.example.com/orders/new?region=us"
    val workflow = workflowWith(
      startUrl = startUrl,
      actionPageUrl = "",
    )

    val validation = WorkflowGraphValidator.validate(workflow)
    assertTrue("Expected valid workflow, got: ${validation.issues}", validation.isValid)

    val compiled = WorkflowCompiler.compile(workflow)
    assertTrue("Expected compilation success, got: $compiled", compiled is WorkflowCompilationResult.Success)
    val plan = (compiled as WorkflowCompilationResult.Success).plan
    assertEquals(startUrl, plan.startUrl)
  }

  @Test
  fun `validator rejects dangerous non-http schemes in StartConfig startUrl`() = runBlocking {
    val jsUrlWorkflow = workflowWith(startUrl = "javascript:alert(1)", actionPageUrl = "")
    val jsRes = WorkflowGraphValidator.validate(jsUrlWorkflow)
    assertFalse(jsRes.isValid)
    assertTrue(jsRes.errors.any { it.code == "INVALID_START_URL" })

    val fileUrlWorkflow = workflowWith(startUrl = "file:///etc/passwd", actionPageUrl = "")
    val fileRes = WorkflowGraphValidator.validate(fileUrlWorkflow)
    assertFalse(fileRes.isValid)
    assertTrue(fileRes.errors.any { it.code == "INVALID_START_URL" })
  }

  @Test
  fun `compiler falls back to first action pageUrl when StartConfig startUrl is blank`() = runBlocking {
    val fallbackUrl = "https://shop.example.com/catalog/item-42"
    val workflow = workflowWith(
      startUrl = "",
      actionPageUrl = fallbackUrl,
    )

    val compiled = WorkflowCompiler.compile(workflow)
    assertTrue(compiled is WorkflowCompilationResult.Success)
    val plan = (compiled as WorkflowCompilationResult.Success).plan
    assertEquals(fallbackUrl, plan.startUrl)
  }

  @Test
  fun `compilation fingerprint changes when StartConfig startUrl changes`() = runBlocking {
    val wfA = workflowWith(startUrl = "https://example.com/step-a", actionPageUrl = "")
    val wfB = workflowWith(startUrl = "https://example.com/step-b", actionPageUrl = "")

    val planA = (WorkflowCompiler.compile(wfA) as WorkflowCompilationResult.Success).plan
    val planB = (WorkflowCompiler.compile(wfB) as WorkflowCompilationResult.Success).plan
    assertNotEquals(planA.compilationFingerprint, planB.compilationFingerprint)
  }

  private fun workflowWith(
    startUrl: String,
    actionPageUrl: String,
  ): WorkflowDefinition {
    val start = WorkflowNode(
      id = "start_1",
      nodeType = WorkflowNodeType.START,
      displayName = "Start",
      position = WorkflowNodePosition(40f, 80f),
      config = WorkflowNodeConfig.StartConfig(startUrl = startUrl),
    )
    val action = WorkflowNode(
      id = "act_1",
      nodeType = WorkflowNodeType.ACTION,
      displayName = "Click Continue",
      position = WorkflowNodePosition(260f, 80f),
      config = WorkflowNodeConfig.ActionConfig(
        actionType = RecordedActionType.CLICK,
        description = "Click Continue",
        target = RecordedTargetMetadata(
          tagName = "button",
          accessibleName = "Continue",
          primarySelector = SerializedSelector("CSS", "#continue-btn", 0.9f),
        ),
        payload = RecordedActionPayload(pageUrl = actionPageUrl),
      ),
    )
    val end = WorkflowNode(
      id = "end_1",
      nodeType = WorkflowNodeType.END,
      displayName = "End",
      position = WorkflowNodePosition(480f, 80f),
      config = WorkflowNodeConfig.EndConfig(),
    )
    return WorkflowDefinition(
      id = "wf_start_url_test",
      name = "Start URL Test",
      profileId = "default_profile",
      graph = WorkflowGraph(
        nodes = listOf(start, action, end),
        connections = listOf(
          WorkflowConnection("c1", "start_1", WorkflowPorts.PORT_OUT, "act_1", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
          WorkflowConnection("c2", "act_1", WorkflowPorts.PORT_OUT, "end_1", WorkflowPorts.PORT_IN, WorkflowConnectionType.SEQUENCE),
        ),
      ),
    )
  }
}
