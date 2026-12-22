package com.uab.visual

import com.uab.workflow.WorkflowDefinition
import com.uab.workflow.WorkflowStepType

data class VisualNode(
  val id: String,
  val stepId: String,
  val type: WorkflowStepType,
  val title: String,
  val x: Float,
  val y: Float,
)

data class VisualEdge(
  val fromNodeId: String,
  val toNodeId: String,
  val label: String? = null,
)

data class VisualGraph(
  val workflowId: String,
  val nodes: List<VisualNode>,
  val edges: List<VisualEdge>,
)

interface VisualWorkflowMapper {
  fun toGraph(workflow: WorkflowDefinition): VisualGraph
}
