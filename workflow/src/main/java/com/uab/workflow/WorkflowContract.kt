package com.uab.workflow

import com.uab.core.AppResult
import kotlinx.coroutines.flow.Flow

enum class WorkflowStepType {
  NAVIGATE,
  CLICK,
  TYPE,
  CLEAR,
  SELECT,
  CHECK,
  UNCHECK,
  SCROLL,
  HOVER,
  WAIT,
  EXTRACT_TEXT,
  EXTRACT_ATTRIBUTE,
  SET_VARIABLE,
  SCREENSHOT,
  EXECUTE_SCRIPT,
  CONDITION,
  SUB_WORKFLOW,
}

data class WorkflowVariable(
  val name: String,
  val value: String,
  val isSecret: Boolean = false,
)

data class WorkflowStep(
  val id: String,
  val orderIndex: Int,
  val type: WorkflowStepType,
  val label: String,
  val configJson: String = "{}",
)

data class WorkflowDefinition(
  val id: String,
  val name: String,
  val description: String = "",
  val profileId: String = "default_profile",
  val schemaVersion: Int = WorkflowVersion.CURRENT_SCHEMA_VERSION,
  val revision: Int = 1,
  val createdAtMillis: Long = System.currentTimeMillis(),
  val updatedAtMillis: Long = System.currentTimeMillis(),
  val graph: WorkflowGraph = WorkflowGraph(),
  val startNodeId: String? = null,
  val endNodeIds: List<String> = emptyList(),
  val lastCompiledFingerprint: String? = null,
  val lastCompiledRevision: Int? = null,
  val steps: List<WorkflowStep> = emptyList(),
  val variables: List<WorkflowVariable> = emptyList(),
)

interface WorkflowManager {
  val workflows: Flow<List<WorkflowDefinition>>
  suspend fun saveWorkflow(workflow: WorkflowDefinition): AppResult<Unit>
  suspend fun deleteWorkflow(workflowId: String): AppResult<Unit>
  suspend fun exportJson(workflowId: String): AppResult<String>
  suspend fun importJson(json: String): AppResult<WorkflowDefinition>
}
