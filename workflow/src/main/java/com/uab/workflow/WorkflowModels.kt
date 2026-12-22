package com.uab.workflow

import com.uab.conditions.ConditionDefinition
import com.uab.core.AppResult
import com.uab.extraction.ExtractionFailurePolicy
import com.uab.extraction.VariableDataType
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.scripting.ScriptFailurePolicy
import com.uab.scripting.ScriptOutputMapping
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

object WorkflowVersion {
  const val CURRENT_SCHEMA_VERSION = 1
  const val CURRENT_CONFIG_SCHEMA_VERSION = 1
}

object WorkflowLimits {
  const val MAX_NODES = 10_000
  const val MAX_CONNECTIONS = 20_000
  const val MAX_NESTING_DEPTH = 64
  const val MAX_COMPILED_ACTIONS = 100_000
  const val MAX_JSON_IMPORT_BYTES = 5 * 1024 * 1024
  const val MAX_NAME_LENGTH = 80
  const val MAX_DESCRIPTION_LENGTH = 240
  const val MAX_NOTE_LENGTH = 500
}

object WorkflowPorts {
  const val PORT_IN = "in"
  const val PORT_OUT = "out"
  const val PORT_TRUE = "true"
  const val PORT_FALSE = "false"
}

@Serializable
enum class WorkflowNodeType(val displayName: String) {
  START("Start"),
  END("End"),
  ACTION("Action"),
  CONDITION("Condition"),
  EXTRACTION("Extraction"),
  VARIABLE("Variable"),
  SCRIPT("Script"),
  NOTE("Note");

  fun canHaveIncoming(): Boolean = this != START && this != NOTE

  fun canHaveOutgoing(): Boolean = this != END && this != NOTE

  fun supportsDisable(): Boolean =
    this == ACTION || this == EXTRACTION || this == VARIABLE || this == SCRIPT
}

@Serializable
enum class WorkflowConnectionType(val displayName: String) {
  SEQUENCE("Sequence"),
  CONDITION_TRUE("True Branch"),
  CONDITION_FALSE("False Branch"),
}

@Serializable
data class WorkflowPort(
  val id: String,
  val label: String,
  val isOutput: Boolean,
  val connectionType: WorkflowConnectionType = WorkflowConnectionType.SEQUENCE,
)

@Serializable
data class WorkflowNodePosition(
  val x: Float,
  val y: Float,
)

@Serializable
enum class WorkflowVariableOperationType(val displayName: String) {
  SET("Set Value"),
  INCREMENT("Increment Number"),
  COPY("Copy Variable"),
}

/**
 * Versioned canonical operation payload serialized inside Compiled Action SET_VARIABLE steps
 * and stored inside WorkflowNodeConfig.Variable.
 */
@Serializable
data class WorkflowVariableOperation(
  val schemaVersion: Int = WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION,
  val operation: WorkflowVariableOperationType = WorkflowVariableOperationType.SET,
  val variableName: String = "",
  val valueExpression: String = "",
  val dataType: VariableDataType = VariableDataType.STRING,
  val incrementBy: String = "1",
  val sourceVariablePath: String = "",
)

@Serializable
sealed interface WorkflowNodeConfig {
  val configSchemaVersion: Int

  @Serializable
  @SerialName("start")
  data class StartConfig(
    override val configSchemaVersion: Int = WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION,
    val startUrl: String = "",
  ) : WorkflowNodeConfig

  @Serializable
  @SerialName("end")
  data class EndConfig(
    override val configSchemaVersion: Int = WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION,
    val summary: String = "",
  ) : WorkflowNodeConfig

  @Serializable
  @SerialName("action")
  data class ActionConfig(
    override val configSchemaVersion: Int = WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION,
    val sourceRecordingId: String? = null,
    val sourceActionId: String? = null,
    val actionType: RecordedActionType = RecordedActionType.CLICK,
    val description: String = "",
    val target: RecordedTargetMetadata = RecordedTargetMetadata(),
    val payload: RecordedActionPayload = RecordedActionPayload(),
    val runCondition: ConditionDefinition? = null,
  ) : WorkflowNodeConfig

  @Serializable
  @SerialName("condition")
  data class ConditionConfig(
    override val configSchemaVersion: Int = WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION,
    val conditionDefinition: ConditionDefinition,
    val label: String = "",
  ) : WorkflowNodeConfig

  @Serializable
  @SerialName("extraction")
  data class ExtractionConfig(
    override val configSchemaVersion: Int = WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION,
    val extractionDefinitionId: String = "",
    val extractionDefinitionName: String = "",
    val outputVariableName: String = "",
    val failurePolicy: ExtractionFailurePolicy? = null,
    val runCondition: ConditionDefinition? = null,
  ) : WorkflowNodeConfig

  @Serializable
  @SerialName("variable")
  data class VariableConfig(
    override val configSchemaVersion: Int = WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION,
    val operation: WorkflowVariableOperationType = WorkflowVariableOperationType.SET,
    val variableName: String = "",
    val valueExpression: String = "",
    val dataType: VariableDataType = VariableDataType.STRING,
    val incrementBy: String = "1",
    val sourceVariablePath: String = "",
    val runCondition: ConditionDefinition? = null,
  ) : WorkflowNodeConfig {
    fun toOperation(): WorkflowVariableOperation = WorkflowVariableOperation(
      schemaVersion = configSchemaVersion,
      operation = operation,
      variableName = variableName.trim(),
      valueExpression = valueExpression,
      dataType = dataType,
      incrementBy = incrementBy.trim().ifEmpty { "1" },
      sourceVariablePath = sourceVariablePath.trim(),
    )
  }

  @Serializable
  @SerialName("script")
  data class ScriptConfig(
    override val configSchemaVersion: Int = WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION,
    val scriptId: String = "",
    val scriptName: String = "",
    val boundRevision: Int = 1,
    val boundFingerprint: String = "",
    val inputVariables: List<String> = emptyList(),
    val outputMappings: List<ScriptOutputMapping> = emptyList(),
    val failurePolicy: ScriptFailurePolicy = ScriptFailurePolicy.FAIL_EXECUTION,
    val runCondition: ConditionDefinition? = null,
  ) : WorkflowNodeConfig

  @Serializable
  @SerialName("note")
  data class NoteConfig(
    override val configSchemaVersion: Int = WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION,
    val text: String = "",
  ) : WorkflowNodeConfig
}

fun WorkflowNodeConfig.effectiveRunCondition(): ConditionDefinition? = when (this) {
  is WorkflowNodeConfig.ActionConfig -> runCondition ?: payload.conditionExpressionJson
    ?.takeIf { it.isNotBlank() }
    ?.let { json ->
      (com.uab.conditions.ConditionExpressionParser.deserializeDefinition(json) as? AppResult.Success)?.value
    }
  is WorkflowNodeConfig.ExtractionConfig -> runCondition
  is WorkflowNodeConfig.VariableConfig -> runCondition
  is WorkflowNodeConfig.ScriptConfig -> runCondition
  is WorkflowNodeConfig.ConditionConfig -> conditionDefinition
  is WorkflowNodeConfig.StartConfig,
  is WorkflowNodeConfig.EndConfig,
  is WorkflowNodeConfig.NoteConfig,
  -> null
}

fun WorkflowNodeConfig.supportsRunCondition(): Boolean =
  this is WorkflowNodeConfig.ActionConfig ||
    this is WorkflowNodeConfig.ExtractionConfig ||
    this is WorkflowNodeConfig.VariableConfig ||
    this is WorkflowNodeConfig.ScriptConfig

@Serializable
data class WorkflowNode(
  val id: String = UUID.randomUUID().toString(),
  val nodeType: WorkflowNodeType,
  val displayName: String,
  val position: WorkflowNodePosition = WorkflowNodePosition(0f, 0f),
  val configSchemaVersion: Int = WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION,
  val config: WorkflowNodeConfig,
  val linkedRecordingId: String? = null,
  val linkedActionId: String? = null,
  val linkedExtractionDefinitionId: String? = null,
  val linkedScriptId: String? = null,
  val enabled: Boolean = true,
  val notes: String = "",
  val orderHint: Int = 0,
)

@Serializable
data class WorkflowConnection(
  val id: String = UUID.randomUUID().toString(),
  val sourceNodeId: String,
  val sourcePortId: String = WorkflowPorts.PORT_OUT,
  val destinationNodeId: String,
  val destinationPortId: String = WorkflowPorts.PORT_IN,
  val connectionType: WorkflowConnectionType = WorkflowConnectionType.SEQUENCE,
)

@Serializable
data class WorkflowGraph(
  val nodes: List<WorkflowNode> = emptyList(),
  val connections: List<WorkflowConnection> = emptyList(),
)

data class WorkflowMetadata(
  val id: String,
  val name: String,
  val description: String,
  val profileId: String,
  val revision: Int,
  val schemaVersion: Int,
  val nodeCount: Int,
  val connectionCount: Int,
  val isValid: Boolean,
  val createdAtMillis: Long,
  val updatedAtMillis: Long,
)

data class WorkflowExecutionReference(
  val workflowId: String,
  val workflowName: String,
  val profileId: String,
  val revision: Int,
  val compilationFingerprint: String,
  val compiledActionCount: Int,
  val compiledAtMillis: Long,
)

@Serializable
enum class WorkflowValidationSeverity {
  ERROR,
  WARNING,
}

@Serializable
data class WorkflowValidationIssue(
  val code: String,
  val message: String,
  val severity: WorkflowValidationSeverity = WorkflowValidationSeverity.ERROR,
  val nodeId: String? = null,
  val connectionId: String? = null,
)

data class WorkflowValidationResult(
  val issues: List<WorkflowValidationIssue> = emptyList(),
) {
  val isValid: Boolean get() = issues.none { it.severity == WorkflowValidationSeverity.ERROR }
  val errors: List<WorkflowValidationIssue> get() = issues.filter { it.severity == WorkflowValidationSeverity.ERROR }
  val warnings: List<WorkflowValidationIssue> get() = issues.filter { it.severity == WorkflowValidationSeverity.WARNING }
}

data class CompiledWorkflowPlan(
  val workflowId: String,
  val workflowName: String,
  val profileId: String,
  val sourceRevision: Int,
  val compiledActions: List<RecordedActionRecord>,
  val sourceNodeIdToActionIndices: Map<String, List<Int>>,
  val warnings: List<WorkflowValidationIssue>,
  val compilationFingerprint: String,
  val compiledAtMillis: Long,
  val startUrl: String = "",
)

data class WorkflowCompilationError(
  val code: String,
  val message: String,
  val nodeId: String? = null,
  val connectionId: String? = null,
)

sealed interface WorkflowCompilationResult {
  data class Success(val plan: CompiledWorkflowPlan) : WorkflowCompilationResult
  data class Failure(
    val errors: List<WorkflowCompilationError>,
    val validationResult: WorkflowValidationResult,
  ) : WorkflowCompilationResult
}

interface WorkflowReferenceLookup {
  suspend fun recordingExists(recordingId: String): Boolean = true
  suspend fun actionExists(recordingId: String, actionId: String): Boolean = true
  suspend fun extractionExists(extractionDefinitionId: String): Boolean = true
  suspend fun scriptExists(scriptId: String): Boolean = true
  suspend fun getScriptRevisionAndFingerprint(scriptId: String): Pair<Int, String>? = null
}

data class WorkflowRevisionSummary(
  val id: String,
  val workflowId: String,
  val revisionNumber: Int,
  val compiledFingerprint: String?,
  val snapshotSummary: String,
  val createdAtMillis: Long,
)

sealed interface WorkflowOperationResult<out T> {
  data class Success<T>(val value: T) : WorkflowOperationResult<T>
  data class Failure(val error: com.uab.core.UabError) : WorkflowOperationResult<Nothing>
}
