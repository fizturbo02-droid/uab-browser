package com.uab.workflow

import com.uab.conditions.ConditionOperandResolver
import com.uab.conditions.ConditionTypeResolver
import com.uab.conditions.ConditionValidator
import com.uab.conditions.TypeResolutionResult
import com.uab.core.UrlNormalizer
import com.uab.extraction.ExtractionSchemaValidator
import com.uab.extraction.ExtractionSanitizer
import com.uab.extraction.VariableDataType
import com.uab.extraction.VariableResolver
import com.uab.extraction.VariableResult
import com.uab.inspector.SelectorType
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecorderSensitiveDataGuard
import com.uab.recorder.RecordingValidator
import java.math.BigDecimal
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Pure, deterministic validator for Milestone 8 visual workflow graphs.
 * Enforces all structural, port, DAG/acyclicity, structured forward branching,
 * security/sensitive-data, schema/versioning, node configuration, and resource limits.
 */
object WorkflowGraphValidator {

  val MAX_SAFE_NUMERIC_MAGNITUDE: BigDecimal = BigDecimal("999999999999")
  const val MAX_SAFE_NUMERIC_SCALE: Int = 12
  private val strictJson = Json { isLenient = false }

  suspend fun validate(
    workflow: WorkflowDefinition,
    referenceLookup: WorkflowReferenceLookup? = null,
    maxNodes: Int = WorkflowLimits.MAX_NODES,
    maxConnections: Int = WorkflowLimits.MAX_CONNECTIONS,
    maxNestingDepth: Int = WorkflowLimits.MAX_NESTING_DEPTH,
  ): WorkflowValidationResult {
    currentCoroutineContext().ensureActive()
    val issues = mutableListOf<WorkflowValidationIssue>()

    // 1. Metadata & schema validation
    if (workflow.id.isBlank()) {
      issues.add(WorkflowValidationIssue("INVALID_WORKFLOW_ID", "Workflow ID cannot be blank."))
    }
    val trimmedName = workflow.name.trim()
    if (trimmedName.isBlank()) {
      issues.add(WorkflowValidationIssue("INVALID_WORKFLOW_NAME", "Workflow name cannot be blank."))
    } else if (trimmedName.length > WorkflowLimits.MAX_NAME_LENGTH) {
      issues.add(
        WorkflowValidationIssue(
          "WORKFLOW_NAME_TOO_LONG",
          "Workflow name must be ${WorkflowLimits.MAX_NAME_LENGTH} characters or fewer.",
        )
      )
    }
    if (WorkflowSerializer.containsProhibitedSecrets(workflow.name) ||
      WorkflowSerializer.containsProhibitedSecrets(workflow.description)
    ) {
      issues.add(
        WorkflowValidationIssue(
          "SENSITIVE_DATA_BLOCKED",
          "Workflow metadata cannot contain passwords, tokens, cookies, or credentials.",
        )
      )
    }
    if (workflow.profileId.isBlank()) {
      issues.add(WorkflowValidationIssue("MISSING_PROFILE_ID", "Workflow must belong to a browser profile."))
    }
    if (workflow.schemaVersion <= 0 || workflow.schemaVersion > WorkflowVersion.CURRENT_SCHEMA_VERSION) {
      issues.add(
        WorkflowValidationIssue(
          "UNSUPPORTED_SCHEMA_VERSION",
          "Unsupported workflow schema version: ${workflow.schemaVersion}.",
        )
      )
    }

    val nodes = workflow.graph.nodes
    val connections = workflow.graph.connections

    if (nodes.size > maxNodes) {
      issues.add(
        WorkflowValidationIssue(
          "NODE_LIMIT_EXCEEDED",
          "Workflow has ${nodes.size} nodes, exceeding maximum limit of $maxNodes.",
        )
      )
    }
    if (connections.size > maxConnections) {
      issues.add(
        WorkflowValidationIssue(
          "CONNECTION_LIMIT_EXCEEDED",
          "Workflow has ${connections.size} connections, exceeding maximum limit of $maxConnections.",
        )
      )
    }

    // 2. Duplicate IDs
    val nodesById = linkedMapOf<String, WorkflowNode>()
    for (node in nodes) {
      if (node.id.isBlank()) {
        issues.add(WorkflowValidationIssue("INVALID_NODE_ID", "Workflow contains a node with blank ID."))
        continue
      }
      if (nodesById.put(node.id, node) != null) {
        issues.add(
          WorkflowValidationIssue(
            "DUPLICATE_NODE_ID",
            "Duplicate node ID '${node.id}' found in workflow graph.",
            nodeId = node.id,
          )
        )
      }
    }

    val seenConnIds = mutableSetOf<String>()
    val seenEdgeKeys = mutableSetOf<String>()
    val outgoingByNode = linkedMapOf<String, MutableList<WorkflowConnection>>()
    val incomingByNode = linkedMapOf<String, MutableList<WorkflowConnection>>()
    nodesById.keys.forEach { id ->
      outgoingByNode[id] = mutableListOf()
      incomingByNode[id] = mutableListOf()
    }

    // 3. Connection existence, self-loop, duplicates, NOTE restrictions, port compatibility
    for (conn in connections) {
      if (conn.id.isBlank()) {
        issues.add(WorkflowValidationIssue("INVALID_CONNECTION_ID", "Connection ID cannot be blank."))
        continue
      }
      if (!seenConnIds.add(conn.id)) {
        issues.add(
          WorkflowValidationIssue(
            "DUPLICATE_CONNECTION_ID",
            "Duplicate connection ID '${conn.id}'.",
            connectionId = conn.id,
          )
        )
      }
      if (conn.sourceNodeId == conn.destinationNodeId) {
        issues.add(
          WorkflowValidationIssue(
            "SELF_LOOP_NOT_ALLOWED",
            "Self-loop connections from a node to itself are not allowed.",
            nodeId = conn.sourceNodeId,
            connectionId = conn.id,
          )
        )
      }
      val srcNode = nodesById[conn.sourceNodeId]
      val dstNode = nodesById[conn.destinationNodeId]
      if (srcNode == null || dstNode == null) {
        issues.add(
          WorkflowValidationIssue(
            "INVALID_CONNECTION_REFERENCE",
            "Connection references a missing source or destination node.",
            nodeId = srcNode?.id ?: dstNode?.id,
            connectionId = conn.id,
          )
        )
        continue
      }

      val edgeKey = "${conn.sourceNodeId}:${conn.sourcePortId}->${conn.destinationNodeId}:${conn.destinationPortId}"
      if (!seenEdgeKeys.add(edgeKey)) {
        issues.add(
          WorkflowValidationIssue(
            "DUPLICATE_CONNECTION",
            "Duplicate connection between '${srcNode.displayName}' and '${dstNode.displayName}'.",
            nodeId = srcNode.id,
            connectionId = conn.id,
          )
        )
      }

      if (srcNode.nodeType == WorkflowNodeType.NOTE || dstNode.nodeType == WorkflowNodeType.NOTE) {
        issues.add(
          WorkflowValidationIssue(
            "NOTE_CANNOT_BE_CONNECTED",
            "NOTE nodes are documentation-only and cannot have incoming or outgoing connections.",
            nodeId = if (srcNode.nodeType == WorkflowNodeType.NOTE) srcNode.id else dstNode.id,
            connectionId = conn.id,
          )
        )
      } else {
        if (srcNode.nodeType == WorkflowNodeType.END) {
          issues.add(
            WorkflowValidationIssue(
              "END_OUTGOING_NOT_ALLOWED",
              "END node '${srcNode.displayName}' cannot have outgoing connections.",
              nodeId = srcNode.id,
              connectionId = conn.id,
            )
          )
        }
        if (dstNode.nodeType == WorkflowNodeType.START) {
          issues.add(
            WorkflowValidationIssue(
              "CONNECTION_TO_START_NOT_ALLOWED",
              "START node cannot have incoming connections.",
              nodeId = dstNode.id,
              connectionId = conn.id,
            )
          )
        }
        if (conn.destinationPortId != WorkflowPorts.PORT_IN) {
          issues.add(
            WorkflowValidationIssue(
              "INVALID_PORT_CONNECTION",
              "Connection must target input port '${WorkflowPorts.PORT_IN}'.",
              nodeId = dstNode.id,
              connectionId = conn.id,
            )
          )
        }
        if (srcNode.nodeType == WorkflowNodeType.CONDITION) {
          val portValid = (conn.sourcePortId == WorkflowPorts.PORT_TRUE &&
            conn.connectionType == WorkflowConnectionType.CONDITION_TRUE) ||
            (conn.sourcePortId == WorkflowPorts.PORT_FALSE &&
              conn.connectionType == WorkflowConnectionType.CONDITION_FALSE)
          if (!portValid) {
            issues.add(
              WorkflowValidationIssue(
                "INVALID_PORT_CONNECTION",
                "CONDITION node '${srcNode.displayName}' must connect using TRUE ('${WorkflowPorts.PORT_TRUE}') or FALSE ('${WorkflowPorts.PORT_FALSE}') ports.",
                nodeId = srcNode.id,
                connectionId = conn.id,
              )
            )
          }
        } else if (srcNode.nodeType != WorkflowNodeType.END) {
          if (conn.sourcePortId != WorkflowPorts.PORT_OUT ||
            conn.connectionType != WorkflowConnectionType.SEQUENCE
          ) {
            issues.add(
              WorkflowValidationIssue(
                "INVALID_PORT_CONNECTION",
                "Node '${srcNode.displayName}' (${srcNode.nodeType.displayName}) only supports SEQUENCE connections from '${WorkflowPorts.PORT_OUT}'.",
                nodeId = srcNode.id,
                connectionId = conn.id,
              )
            )
          }
        }
      }

      outgoingByNode[srcNode.id]?.add(conn)
      incomingByNode[dstNode.id]?.add(conn)
    }

    // 4. START and END multiplicity + disabled node rules
    val startNodes = nodesById.values.filter { it.nodeType == WorkflowNodeType.START }
    val endNodes = nodesById.values.filter { it.nodeType == WorkflowNodeType.END }
    if (startNodes.isEmpty()) {
      issues.add(WorkflowValidationIssue("MISSING_START_NODE", "Workflow must contain exactly one START node."))
    } else if (startNodes.size > 1) {
      startNodes.drop(1).forEach { extra ->
        issues.add(
          WorkflowValidationIssue(
            "MULTIPLE_START_NODES",
            "Workflow must have only one START node.",
            nodeId = extra.id,
          )
        )
      }
    }
    if (endNodes.isEmpty()) {
      issues.add(WorkflowValidationIssue("MISSING_END_NODE", "Workflow must contain at least one END node."))
    }

    // 5. Per-node config, schema, security, disabled, and degree checks
    for (node in nodesById.values) {
      validateNodeSchemaAndConfig(node, referenceLookup, issues)

      val out = outgoingByNode[node.id].orEmpty()
      val inc = incomingByNode[node.id].orEmpty()

      when (node.nodeType) {
        WorkflowNodeType.START -> {
          if (!node.enabled) {
            issues.add(
              WorkflowValidationIssue(
                "DISABLED_REQUIRED_CONTROL_NODE",
                "START node cannot be disabled.",
                nodeId = node.id,
              )
            )
          }
          if (out.isEmpty()) {
            issues.add(
              WorkflowValidationIssue(
                "START_MISSING_OUTGOING",
                "START node must have one outgoing connection.",
                nodeId = node.id,
              )
            )
          } else if (out.size > 1) {
            issues.add(
              WorkflowValidationIssue(
                "PARALLEL_FANOUT_UNSUPPORTED",
                "START node supports only 1 outgoing sequential connection (parallel branches are unsupported).",
                nodeId = node.id,
              )
            )
          }
        }

        WorkflowNodeType.END -> {
          if (!node.enabled) {
            issues.add(
              WorkflowValidationIssue(
                "DISABLED_REQUIRED_CONTROL_NODE",
                "END node '${node.displayName}' cannot be disabled.",
                nodeId = node.id,
              )
            )
          }
          if (inc.isEmpty()) {
            issues.add(
              WorkflowValidationIssue(
                "DISCONNECTED_NODE",
                "END node '${node.displayName}' has no incoming connections.",
                nodeId = node.id,
              )
            )
          }
        }

        WorkflowNodeType.CONDITION -> {
          if (!node.enabled) {
            issues.add(
              WorkflowValidationIssue(
                "DISABLED_REQUIRED_CONTROL_NODE",
                "CONDITION node '${node.displayName}' cannot be disabled; delete or rewire branches instead.",
                nodeId = node.id,
              )
            )
          }
          if (inc.isEmpty()) {
            issues.add(
              WorkflowValidationIssue(
                "DISCONNECTED_NODE",
                "CONDITION node '${node.displayName}' has no incoming connection.",
                nodeId = node.id,
              )
            )
          }
          val trueConns = out.filter { it.connectionType == WorkflowConnectionType.CONDITION_TRUE }
          val falseConns = out.filter { it.connectionType == WorkflowConnectionType.CONDITION_FALSE }
          if (trueConns.isEmpty()) {
            issues.add(
              WorkflowValidationIssue(
                "CONDITION_MISSING_TRUE_BRANCH",
                "CONDITION node '${node.displayName}' must have a TRUE outgoing branch.",
                nodeId = node.id,
              )
            )
          } else if (trueConns.size > 1) {
            issues.add(
              WorkflowValidationIssue(
                "CONDITION_DUPLICATE_BRANCH",
                "CONDITION node '${node.displayName}' has multiple TRUE branches (fan-out is unsupported).",
                nodeId = node.id,
              )
            )
          }
          if (falseConns.isEmpty()) {
            issues.add(
              WorkflowValidationIssue(
                "CONDITION_MISSING_FALSE_BRANCH",
                "CONDITION node '${node.displayName}' must have a FALSE outgoing branch.",
                nodeId = node.id,
              )
            )
          } else if (falseConns.size > 1) {
            issues.add(
              WorkflowValidationIssue(
                "CONDITION_DUPLICATE_BRANCH",
                "CONDITION node '${node.displayName}' has multiple FALSE branches (fan-out is unsupported).",
                nodeId = node.id,
              )
            )
          }
        }

        WorkflowNodeType.ACTION,
        WorkflowNodeType.EXTRACTION,
        WorkflowNodeType.VARIABLE,
        WorkflowNodeType.SCRIPT,
        -> {
          if (!node.enabled) {
            issues.add(
              WorkflowValidationIssue(
                code = "DISABLED_NODE_SKIPPED",
                message = "${node.nodeType.displayName} node '${node.displayName}' is disabled and will be skipped during compilation.",
                severity = WorkflowValidationSeverity.WARNING,
                nodeId = node.id,
              )
            )
          }
          if (inc.isEmpty()) {
            issues.add(
              WorkflowValidationIssue(
                "DISCONNECTED_NODE",
                "${node.nodeType.displayName} node '${node.displayName}' has no incoming connection.",
                nodeId = node.id,
              )
            )
          }
          if (out.isEmpty()) {
            issues.add(
              WorkflowValidationIssue(
                "DEAD_END_PATH",
                "${node.nodeType.displayName} node '${node.displayName}' has no outgoing connection and does not terminate at an END node.",
                nodeId = node.id,
              )
            )
          } else if (out.size > 1) {
            issues.add(
              WorkflowValidationIssue(
                "PARALLEL_FANOUT_UNSUPPORTED",
                "${node.nodeType.displayName} node '${node.displayName}' cannot split into multiple outgoing branches.",
                nodeId = node.id,
              )
            )
          }
        }

        WorkflowNodeType.NOTE -> Unit
      }
    }

    // 6. Cycle detection across all executable (non-NOTE) nodes
    val execNodes = nodesById.values.filter { it.nodeType != WorkflowNodeType.NOTE }.map { it.id }
    val color = mutableMapOf<String, Int>() // 0=unvisited, 1=visiting, 2=visited
    var hasCycle = false

    fun dfsCycle(u: String) {
      color[u] = 1
      for (edge in outgoingByNode[u].orEmpty()) {
        val v = edge.destinationNodeId
        if (nodesById[v]?.nodeType == WorkflowNodeType.NOTE) continue
        val vColor = color[v] ?: 0
        if (vColor == 1) {
          hasCycle = true
          issues.add(
            WorkflowValidationIssue(
              "CYCLE_DETECTED",
              "Cycle detected involving node '${nodesById[v]?.displayName ?: v}'; loops are not supported.",
              nodeId = v,
              connectionId = edge.id,
            )
          )
        } else if (vColor == 0) {
          dfsCycle(v)
        }
      }
      color[u] = 2
    }

    for (id in execNodes) {
      if ((color[id] ?: 0) == 0) {
        dfsCycle(id)
      }
    }

    // 7. Reachability from START + structured region topology validation
    val singleStart = startNodes.singleOrNull()
    if (!hasCycle && singleStart != null) {
      val reachableFromStart = linkedSetOf<String>()
      val queue = ArrayDeque<String>()
      reachableFromStart.add(singleStart.id)
      queue.addLast(singleStart.id)
      while (queue.isNotEmpty()) {
        val curr = queue.removeFirst()
        for (edge in outgoingByNode[curr].orEmpty()) {
          val next = edge.destinationNodeId
          if (nodesById[next]?.nodeType != WorkflowNodeType.NOTE && reachableFromStart.add(next)) {
            queue.addLast(next)
          }
        }
      }

      for (node in nodesById.values) {
        if (node.nodeType != WorkflowNodeType.NOTE && node.id !in reachableFromStart) {
          issues.add(
            WorkflowValidationIssue(
              "UNREACHABLE_NODE",
              "${node.nodeType.displayName} node '${node.displayName}' is not reachable from START.",
              nodeId = node.id,
            )
          )
        }
      }

      // If no structural/port/cycle/disconnected errors so far, validate structured forward DAG regions & depth
      if (issues.none { it.severity == WorkflowValidationSeverity.ERROR }) {
        validateStructuredDagRegions(
          startNodeId = singleStart.id,
          nodesById = nodesById,
          outgoingByNode = outgoingByNode,
          maxNestingDepth = maxNestingDepth,
          issues = issues,
        )
      }
    }

    return WorkflowValidationResult(issues = issues)
  }

  private suspend fun validateNodeSchemaAndConfig(
    node: WorkflowNode,
    referenceLookup: WorkflowReferenceLookup?,
    issues: MutableList<WorkflowValidationIssue>,
  ) {
    if (node.configSchemaVersion <= 0 || node.configSchemaVersion > WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION) {
      issues.add(
        WorkflowValidationIssue(
          "UNSUPPORTED_NODE_CONFIG_SCHEMA",
          "Node '${node.displayName}' uses unsupported config schema version ${node.configSchemaVersion}.",
          nodeId = node.id,
        )
      )
    }
    if (WorkflowSerializer.containsProhibitedSecrets(node.displayName) ||
      WorkflowSerializer.containsProhibitedSecrets(node.notes)
    ) {
      issues.add(
        WorkflowValidationIssue(
          "SENSITIVE_DATA_BLOCKED",
          "Node '${node.displayName}' metadata contains prohibited credentials or tokens.",
          nodeId = node.id,
        )
      )
    }

    when (val cfg = node.config) {
      is WorkflowNodeConfig.StartConfig -> {
        if (node.nodeType != WorkflowNodeType.START) {
          issues.add(WorkflowValidationIssue("CONFIG_TYPE_MISMATCH", "Mismatched config on node '${node.displayName}'.", nodeId = node.id))
        }
        val rawUrl = cfg.startUrl.trim()
        if (rawUrl.isNotEmpty()) {
          if (WorkflowSerializer.containsProhibitedSecrets(rawUrl)) {
            issues.add(
              WorkflowValidationIssue(
                code = "SENSITIVE_DATA_BLOCKED",
                message = "Start node '${node.displayName}' URL contains prohibited credentials or tokens.",
                nodeId = node.id,
              )
            )
          } else if (!UrlNormalizer.isValidHttpOrHttpsUrl(rawUrl)) {
            issues.add(
              WorkflowValidationIssue(
                code = "INVALID_START_URL",
                message = "Start node '${node.displayName}' website address must be a valid full http:// or https:// URL.",
                nodeId = node.id,
              )
            )
          }
        }
      }

      is WorkflowNodeConfig.EndConfig -> {
        if (node.nodeType != WorkflowNodeType.END) {
          issues.add(WorkflowValidationIssue("CONFIG_TYPE_MISMATCH", "Mismatched config on node '${node.displayName}'.", nodeId = node.id))
        }
      }

      is WorkflowNodeConfig.ActionConfig -> {
        if (node.nodeType != WorkflowNodeType.ACTION) {
          issues.add(WorkflowValidationIssue("CONFIG_TYPE_MISMATCH", "Mismatched config on node '${node.displayName}'.", nodeId = node.id))
          return
        }
        if (cfg.actionType.isConditionalControlFlow() ||
          cfg.actionType == RecordedActionType.SET_VARIABLE ||
          cfg.actionType == RecordedActionType.EXECUTE_SCRIPT
        ) {
          issues.add(
            WorkflowValidationIssue(
              "UNSUPPORTED_ACTION_TYPE_IN_NODE",
              "ACTION node '${node.displayName}' cannot wrap ${cfg.actionType.displayName}; use a dedicated node type.",
              nodeId = node.id,
            )
          )
          return
        }
        val synthetic = RecordedActionRecord(
          id = node.id,
          recordingId = cfg.sourceRecordingId ?: "workflow_validation",
          sequenceNumber = 1,
          actionType = cfg.actionType,
          description = cfg.description.ifBlank { node.displayName },
          payload = cfg.payload,
          target = cfg.target,
          timestampMillis = 0L,
        )
        val baseCheck = RecordingValidator.validateAction(synthetic)
        if (baseCheck is com.uab.core.AppResult.Failure) {
          issues.add(
            WorkflowValidationIssue(
              "INVALID_ACTION_CONFIG",
              "Action node '${node.displayName}': ${baseCheck.error.message}",
              nodeId = node.id,
            )
          )
        }
        val requiresSelector = cfg.actionType != RecordedActionType.SCROLL &&
          cfg.actionType != RecordedActionType.EXTRACT_DATA &&
          cfg.actionType != RecordedActionType.VISUAL_CLICK &&
          cfg.actionType != RecordedActionType.KEY_PRESS &&
          cfg.actionType != RecordedActionType.SWITCH_PROFILE &&
          cfg.actionType != RecordedActionType.SWITCH_TAB &&
          cfg.actionType != RecordedActionType.OPEN_BOOKMARK &&
          !cfg.actionType.isFlowControlOrUtility() &&
          !(cfg.actionType == RecordedActionType.WAIT_FOR_ELEMENT && !cfg.payload.waitRequiresDomSelector())
        val execSelectors = cfg.target.allCandidateSelectors().filter {
          it.type != SelectorType.SEMANTIC && it.type != SelectorType.ACCESSIBLE_NAME
        }
        if (requiresSelector && execSelectors.isEmpty()) {
          issues.add(
            WorkflowValidationIssue(
              "MISSING_ACTION_SELECTOR",
              "Action node '${node.displayName}' (${cfg.actionType.displayName}) requires an executable target selector.",
              nodeId = node.id,
            )
          )
        }
        if (cfg.actionType == RecordedActionType.INPUT || cfg.actionType == RecordedActionType.TEXT_CHANGE) {
          val sensitiveCat = RecorderSensitiveDataGuard.classifySensitiveField(
            tagName = cfg.target.tagName,
            elementCategory = cfg.target.elementCategory,
            elementId = cfg.target.elementId,
            nameAttribute = cfg.target.nameAttribute,
            accessibleName = cfg.target.accessibleName,
            attributes = cfg.target.stableAttributes,
            selectorHint = cfg.target.primarySelector?.value,
          )
          val text = cfg.payload.inputText
          if (sensitiveCat != null || cfg.target.isSensitiveField || cfg.payload.isValueRedacted ||
            WorkflowSerializer.containsProhibitedSecrets(text)
          ) {
            issues.add(
              WorkflowValidationIssue(
                "SENSITIVE_INPUT_BLOCKED",
                "Action node '${node.displayName}' cannot store or replay sensitive input payloads.",
                nodeId = node.id,
              )
            )
          } else if (text.isNullOrEmpty()) {
            issues.add(
              WorkflowValidationIssue(
                "MISSING_INPUT_TEXT",
                "Action node '${node.displayName}' requires non-empty input text.",
                nodeId = node.id,
              )
            )
          } else if (VariableResolver.containsTemplateReference(text)) {
            if (VariableResolver.hasMalformedTemplateSyntax(text)) {
              issues.add(
                WorkflowValidationIssue(
                  "INVALID_VARIABLE_TEMPLATE",
                  "Action node '${node.displayName}' contains malformed variable template syntax.",
                  nodeId = node.id,
                )
              )
            }
            VariableResolver.extractTemplatePaths(text).forEach { path ->
              if (VariableResolver.parsePath(path) is VariableResult.Failure) {
                issues.add(
                  WorkflowValidationIssue(
                    "INVALID_VARIABLE_TEMPLATE",
                    "Action node '${node.displayName}' references invalid template path '{{$path}}'.",
                    nodeId = node.id,
                  )
                )
              }
              ConditionOperandResolver.checkPathSafety(path)?.let { err ->
                issues.add(WorkflowValidationIssue(err.errorCode.name, err.message, nodeId = node.id))
              }
            }
          }
        }
        if (cfg.actionType == RecordedActionType.SELECT_OPTION &&
          cfg.payload.selectedOptionValue.isNullOrBlank() &&
          cfg.payload.selectedOptionLabel.isNullOrBlank()
        ) {
          issues.add(
            WorkflowValidationIssue(
              "MISSING_SELECT_OPTION",
              "Select Option node '${node.displayName}' requires a selected option value or label.",
              nodeId = node.id,
            )
          )
        }
        if (cfg.actionType == RecordedActionType.CHECKBOX_CHANGE && cfg.payload.checkedState == null) {
          issues.add(
            WorkflowValidationIssue(
              "MISSING_CHECKBOX_STATE",
              "Checkbox node '${node.displayName}' requires a desired checked state.",
              nodeId = node.id,
            )
          )
        }
        if (cfg.actionType == RecordedActionType.SCROLL &&
          execSelectors.isEmpty() &&
          cfg.payload.scrollDeltaX == null &&
          cfg.payload.scrollDeltaY == null &&
          cfg.payload.scrollTargetX == null &&
          cfg.payload.scrollTargetY == null
        ) {
          issues.add(
            WorkflowValidationIssue(
              "MISSING_SCROLL_PARAMS",
              "Scroll node '${node.displayName}' requires a target selector, delta, or scroll target coordinates.",
              nodeId = node.id,
            )
          )
        }
        if (cfg.actionType == RecordedActionType.KEY_PRESS && cfg.payload.keyName.isNullOrBlank()) {
          issues.add(
            WorkflowValidationIssue(
              "MISSING_KEY_PRESS_KEY",
              "Key Press node '${node.displayName}' requires a key name (e.g., Enter, Backspace, Delete, Tab, Escape).",
              nodeId = node.id,
            )
          )
        }
        val recId = node.linkedRecordingId ?: cfg.sourceRecordingId
        val actId = node.linkedActionId ?: cfg.sourceActionId
        if (referenceLookup != null && !recId.isNullOrBlank()) {
          if (!referenceLookup.recordingExists(recId)) {
            issues.add(
              WorkflowValidationIssue(
                "MISSING_REFERENCED_RECORDING",
                "Action node '${node.displayName}' references recording '$recId' which no longer exists.",
                severity = WorkflowValidationSeverity.WARNING,
                nodeId = node.id,
              )
            )
          } else if (!actId.isNullOrBlank() && !referenceLookup.actionExists(recId, actId)) {
            issues.add(
              WorkflowValidationIssue(
                "MISSING_REFERENCED_ACTION",
                "Action node '${node.displayName}' references missing action '$actId' in recording '$recId'.",
                severity = WorkflowValidationSeverity.WARNING,
                nodeId = node.id,
              )
            )
          }
        }
      }

      is WorkflowNodeConfig.ConditionConfig -> {
        if (node.nodeType != WorkflowNodeType.CONDITION) {
          issues.add(WorkflowValidationIssue("CONFIG_TYPE_MISMATCH", "Mismatched config on node '${node.displayName}'.", nodeId = node.id))
          return
        }
        val condCheck = ConditionValidator.validate(cfg.conditionDefinition)
        condCheck.issues.forEach { cIssue ->
          issues.add(
            WorkflowValidationIssue(
              code = "CONDITION_${cIssue.errorCode.name}",
              message = "Condition '${node.displayName}': ${cIssue.message}",
              nodeId = node.id,
            )
          )
        }
      }

      is WorkflowNodeConfig.ExtractionConfig -> {
        if (node.nodeType != WorkflowNodeType.EXTRACTION) {
          issues.add(WorkflowValidationIssue("CONFIG_TYPE_MISMATCH", "Mismatched config on node '${node.displayName}'.", nodeId = node.id))
          return
        }
        val defId = (node.linkedExtractionDefinitionId ?: cfg.extractionDefinitionId).trim()
        if (defId.isEmpty()) {
          issues.add(
            WorkflowValidationIssue(
              "MISSING_EXTRACTION_DEFINITION",
              "Extraction node '${node.displayName}' must select a saved Extraction Definition.",
              nodeId = node.id,
            )
          )
        } else if (referenceLookup != null && !referenceLookup.extractionExists(defId)) {
          issues.add(
            WorkflowValidationIssue(
              "EXTRACTION_DEFINITION_NOT_FOUND",
              "Extraction node '${node.displayName}' references missing extraction definition '$defId'.",
              nodeId = node.id,
            )
          )
        }
        val outVar = cfg.outputVariableName.trim()
        if (outVar.isNotEmpty()) {
          if (!ExtractionSchemaValidator.VALID_IDENTIFIER_REGEX.matches(outVar)) {
            issues.add(
              WorkflowValidationIssue(
                "INVALID_VARIABLE_NAME",
                "Extraction node '${node.displayName}' output variable '$outVar' is not a valid identifier.",
                nodeId = node.id,
              )
            )
          } else if (ExtractionSanitizer.checkValueSafety(null, outVar).isSensitive) {
            issues.add(
              WorkflowValidationIssue(
                "SENSITIVE_VARIABLE_NAME_BLOCKED",
                "Extraction node '${node.displayName}' output variable '$outVar' is blocked by sensitive-data policy.",
                nodeId = node.id,
              )
            )
          }
        }
      }

      is WorkflowNodeConfig.VariableConfig -> {
        if (node.nodeType != WorkflowNodeType.VARIABLE) {
          issues.add(WorkflowValidationIssue("CONFIG_TYPE_MISMATCH", "Mismatched config on node '${node.displayName}'.", nodeId = node.id))
          return
        }
        val varName = cfg.variableName.trim()
        if (varName.isEmpty() || !ExtractionSchemaValidator.VALID_IDENTIFIER_REGEX.matches(varName)) {
          issues.add(
            WorkflowValidationIssue(
              "INVALID_VARIABLE_NAME",
              "Variable node '${node.displayName}' requires a valid variable identifier (letters, digits, underscore).",
              nodeId = node.id,
            )
          )
        } else if (ExtractionSanitizer.checkValueSafety(null, varName).isSensitive) {
          issues.add(
            WorkflowValidationIssue(
              "SENSITIVE_VARIABLE_NAME_BLOCKED",
              "Variable name '$varName' is prohibited by sensitive-data policy.",
              nodeId = node.id,
            )
          )
        }
        if (WorkflowSerializer.containsProhibitedSecrets(cfg.valueExpression) ||
          WorkflowSerializer.containsProhibitedSecrets(cfg.sourceVariablePath) ||
          ExtractionSanitizer.checkValueSafety(cfg.valueExpression, varName).isSensitive
        ) {
          issues.add(
            WorkflowValidationIssue(
              "SENSITIVE_DATA_BLOCKED",
              "Variable node '${node.displayName}' cannot assign sensitive tokens, passwords, cookies, or browser storage values.",
              nodeId = node.id,
            )
          )
        }
        when (cfg.operation) {
          WorkflowVariableOperationType.SET -> {
            if (cfg.dataType == VariableDataType.NUMBER &&
              !VariableResolver.containsTemplateReference(cfg.valueExpression)
            ) {
              if (!isValidBoundedBigDecimal(cfg.valueExpression.trim())) {
                issues.add(
                  WorkflowValidationIssue(
                    "INVALID_VARIABLE_NUMBER",
                    "Variable node '${node.displayName}' value '${cfg.valueExpression}' is not a valid bounded number.",
                    nodeId = node.id,
                  )
                )
              }
            }
            if (cfg.dataType == VariableDataType.BOOLEAN &&
              !VariableResolver.containsTemplateReference(cfg.valueExpression) &&
              ConditionTypeResolver.parseBooleanLiteral(cfg.valueExpression.trim()) is TypeResolutionResult.Failure
            ) {
              issues.add(
                WorkflowValidationIssue(
                  "INVALID_VARIABLE_BOOLEAN",
                  "Variable node '${node.displayName}' value '${cfg.valueExpression}' must be 'true' or 'false'.",
                  nodeId = node.id,
                )
              )
            }
            if ((cfg.dataType == VariableDataType.OBJECT || cfg.dataType == VariableDataType.ARRAY) &&
              !VariableResolver.containsTemplateReference(cfg.valueExpression)
            ) {
              val parsed = runCatching { strictJson.parseToJsonElement(cfg.valueExpression.trim()) }.getOrNull()
              val shapeOk = (cfg.dataType == VariableDataType.OBJECT && parsed is JsonObject) ||
                (cfg.dataType == VariableDataType.ARRAY && parsed is JsonArray)
              if (!shapeOk || parsed == null) {
                issues.add(
                  WorkflowValidationIssue(
                    "INVALID_VARIABLE_JSON",
                    "Variable node '${node.displayName}' requires a valid JSON ${cfg.dataType.displayName} value.",
                    nodeId = node.id,
                  )
                )
              } else {
                inspectJsonElementSensitive(parsed, varName)?.let { reason ->
                  issues.add(
                    WorkflowValidationIssue(
                      "SENSITIVE_DATA_BLOCKED",
                      "Variable node '${node.displayName}' contains sensitive data: $reason",
                      nodeId = node.id,
                    )
                  )
                }
              }
            }
            if (VariableResolver.containsTemplateReference(cfg.valueExpression)) {
              if (VariableResolver.hasMalformedTemplateSyntax(cfg.valueExpression)) {
                issues.add(
                  WorkflowValidationIssue(
                    "INVALID_VARIABLE_PATH",
                    "Variable node '${node.displayName}' contains malformed template syntax.",
                    nodeId = node.id,
                  )
                )
              }
              VariableResolver.extractTemplatePaths(cfg.valueExpression).forEach { path ->
                if (VariableResolver.parsePath(path) is VariableResult.Failure) {
                  issues.add(
                    WorkflowValidationIssue(
                      "INVALID_VARIABLE_PATH",
                      "Variable node '${node.displayName}' contains invalid template path '{{$path}}'.",
                      nodeId = node.id,
                    )
                  )
                }
                ConditionOperandResolver.checkPathSafety(path)?.let { err ->
                  issues.add(WorkflowValidationIssue(err.errorCode.name, err.message, nodeId = node.id))
                }
              }
            }
          }

          WorkflowVariableOperationType.INCREMENT -> {
            if (!isValidBoundedBigDecimal(cfg.incrementBy.trim())) {
              issues.add(
                WorkflowValidationIssue(
                  "INVALID_VARIABLE_NUMBER",
                  "Increment amount '${cfg.incrementBy}' in '${node.displayName}' must be a valid finite bounded number.",
                  nodeId = node.id,
                )
              )
            }
          }

          WorkflowVariableOperationType.COPY -> {
            val src = cfg.sourceVariablePath.trim()
            if (src.isEmpty() || VariableResolver.parsePath(src) is VariableResult.Failure) {
              issues.add(
                WorkflowValidationIssue(
                  "INVALID_VARIABLE_PATH",
                  "Variable node '${node.displayName}' COPY operation requires a valid source variable path.",
                  nodeId = node.id,
                )
              )
            } else {
              ConditionOperandResolver.checkPathSafety(src)?.let { err ->
                issues.add(WorkflowValidationIssue(err.errorCode.name, err.message, nodeId = node.id))
              }
            }
          }
        }
      }

      is WorkflowNodeConfig.ScriptConfig -> {
        if (node.nodeType != WorkflowNodeType.SCRIPT) {
          issues.add(WorkflowValidationIssue("CONFIG_TYPE_MISMATCH", "Mismatched config on node '${node.displayName}'.", nodeId = node.id))
          return
        }
        val scriptId = (node.linkedScriptId ?: cfg.scriptId).trim()
        if (scriptId.isEmpty()) {
          issues.add(
            WorkflowValidationIssue(
              "MISSING_SCRIPT_REFERENCE",
              "Script node '${node.displayName}' must reference a saved UAB Script.",
              nodeId = node.id,
            )
          )
        } else if (WorkflowSerializer.hasUnsupportedExternalReference(scriptId) ||
          WorkflowSerializer.containsProhibitedSecrets(scriptId)
        ) {
          issues.add(
            WorkflowValidationIssue(
              "INVALID_SCRIPT_REFERENCE",
              "Script node '${node.displayName}' contains an invalid or external script reference.",
              nodeId = node.id,
            )
          )
        } else if (referenceLookup != null) {
          if (!referenceLookup.scriptExists(scriptId)) {
            issues.add(
              WorkflowValidationIssue(
                "SCRIPT_NOT_FOUND",
                "Script node '${node.displayName}' references missing script '$scriptId'.",
                nodeId = node.id,
              )
            )
          } else {
            val latest = referenceLookup.getScriptRevisionAndFingerprint(scriptId)
            if (latest != null) {
              val (latestRev, latestFp) = latest
              val revMismatch = latestRev != cfg.boundRevision
              val fpMismatch = cfg.boundFingerprint.isNotBlank() && latestFp != cfg.boundFingerprint
              if (revMismatch || fpMismatch) {
                issues.add(
                  WorkflowValidationIssue(
                    "SCRIPT_REVISION_OUTDATED",
                    "Script node '${node.displayName}' is bound to script revision ${cfg.boundRevision}, but saved script '$scriptId' is now at revision $latestRev. Rebind and recompile workflow.",
                    nodeId = node.id,
                  )
                )
              }
            }
          }
        }

        if (cfg.boundRevision < 1) {
          issues.add(
            WorkflowValidationIssue(
              "INVALID_SCRIPT_REVISION",
              "Script node '${node.displayName}' must bind to a positive script revision (>= 1).",
              nodeId = node.id,
            )
          )
        }

        for (inVar in cfg.inputVariables) {
          val trimmedVar = inVar.trim()
          if (trimmedVar.isEmpty() || !ExtractionSchemaValidator.VALID_IDENTIFIER_REGEX.matches(trimmedVar)) {
            issues.add(
              WorkflowValidationIssue(
                "INVALID_VARIABLE_NAME",
                "Script node '${node.displayName}' input variable '$inVar' is not a valid identifier.",
                nodeId = node.id,
              )
            )
          } else if (ExtractionSanitizer.checkValueSafety(null, trimmedVar).isSensitive) {
            issues.add(
              WorkflowValidationIssue(
                "SENSITIVE_VARIABLE_NAME_BLOCKED",
                "Script node '${node.displayName}' input variable '$trimmedVar' is blocked by sensitive-data policy.",
                nodeId = node.id,
              )
            )
          }
        }

        for (mapping in cfg.outputMappings) {
          val outKey = mapping.scriptOutputKey.trim()
          val targetVar = mapping.targetVariableName.trim()
          if (outKey.isEmpty() || !ExtractionSchemaValidator.VALID_IDENTIFIER_REGEX.matches(outKey)) {
            issues.add(
              WorkflowValidationIssue(
                "INVALID_SCRIPT_OUTPUT_KEY",
                "Script node '${node.displayName}' output key '$outKey' is not a valid identifier.",
                nodeId = node.id,
              )
            )
          } else if (ExtractionSanitizer.checkValueSafety(null, outKey).isSensitive) {
            issues.add(
              WorkflowValidationIssue(
                "SENSITIVE_VARIABLE_NAME_BLOCKED",
                "Script node '${node.displayName}' output key '$outKey' is blocked by sensitive-data policy.",
                nodeId = node.id,
              )
            )
          }
          if (targetVar.isEmpty() || !ExtractionSchemaValidator.VALID_IDENTIFIER_REGEX.matches(targetVar)) {
            issues.add(
              WorkflowValidationIssue(
                "INVALID_VARIABLE_NAME",
                "Script node '${node.displayName}' target variable '$targetVar' is not a valid identifier.",
                nodeId = node.id,
              )
            )
          } else if (ExtractionSanitizer.checkValueSafety(null, targetVar).isSensitive) {
            issues.add(
              WorkflowValidationIssue(
                "SENSITIVE_VARIABLE_NAME_BLOCKED",
                "Script node '${node.displayName}' target variable '$targetVar' is blocked by sensitive-data policy.",
                nodeId = node.id,
              )
            )
          }
        }
      }

      is WorkflowNodeConfig.NoteConfig -> {
        if (node.nodeType != WorkflowNodeType.NOTE) {
          issues.add(WorkflowValidationIssue("CONFIG_TYPE_MISMATCH", "Mismatched config on node '${node.displayName}'.", nodeId = node.id))
        } else if (cfg.text.length > WorkflowLimits.MAX_NOTE_LENGTH) {
          issues.add(
            WorkflowValidationIssue(
              "NOTE_TOO_LONG",
              "Note '${node.displayName}' exceeds ${WorkflowLimits.MAX_NOTE_LENGTH} characters.",
              nodeId = node.id,
            )
          )
        } else if (WorkflowSerializer.containsProhibitedSecrets(cfg.text)) {
          issues.add(
            WorkflowValidationIssue(
              "SENSITIVE_DATA_BLOCKED",
              "Note '${node.displayName}' cannot store sensitive credentials or tokens.",
              nodeId = node.id,
            )
          )
        }
      }
    }

    if (node.config.supportsRunCondition()) {
      node.config.effectiveRunCondition()?.let { stepCond ->
        val condJson = com.uab.conditions.ConditionExpressionParser.serializeDefinition(stepCond)
        if (WorkflowSerializer.containsProhibitedSecrets(condJson)) {
          issues.add(
            WorkflowValidationIssue(
              code = "SENSITIVE_DATA_BLOCKED",
              message = "Step condition on '${node.displayName}' contains prohibited credentials or tokens.",
              nodeId = node.id,
            )
          )
        } else {
          val condCheck = ConditionValidator.validate(stepCond)
          condCheck.issues.forEach { cIssue ->
            issues.add(
              WorkflowValidationIssue(
                code = "STEP_CONDITION_${cIssue.errorCode.name}",
                message = "Step condition on '${node.displayName}': ${cIssue.message}",
                nodeId = node.id,
              )
            )
          }
        }
      }
    }
  }

  fun isValidBoundedBigDecimal(raw: String): Boolean {
    if (raw.isEmpty() || raw.length > 48) return false
    if (ConditionTypeResolver.parseNumber(raw) is TypeResolutionResult.Failure) return false
    val bd = runCatching { BigDecimal(raw) }.getOrNull() ?: return false
    if (bd.abs() > MAX_SAFE_NUMERIC_MAGNITUDE) return false
    if (bd.stripTrailingZeros().scale() > MAX_SAFE_NUMERIC_SCALE) return false
    return true
  }

  fun inspectJsonElementSensitive(element: JsonElement, keyHint: String?): String? = when (element) {
    is JsonNull -> null
    is JsonPrimitive -> {
      val content = element.content
      val check = ExtractionSanitizer.checkValueSafety(value = content, variableOrFieldName = keyHint)
      when {
        check.isSensitive -> check.reason ?: "Sensitive value rejected."
        WorkflowSerializer.containsProhibitedSecrets(content) -> "Sensitive value rejected."
        else -> null
      }
    }
    is JsonObject -> {
      for ((k, v) in element.entries) {
        val keyCheck = ExtractionSanitizer.checkValueSafety(value = null, variableOrFieldName = k)
        if (keyCheck.isSensitive || WorkflowSerializer.containsProhibitedSecrets(k)) {
          return keyCheck.reason ?: "Sensitive object key '$k' rejected."
        }
        inspectJsonElementSensitive(v, k)?.let { return it }
      }
      null
    }
    is JsonArray -> {
      for (item in element) {
        inspectJsonElementSensitive(item, keyHint)?.let { return it }
      }
      null
    }
  }

  /**
   * Verifies that the DAG decomposes cleanly into structured forward IF / ELSE / END_IF regions
   * with bounded nesting depth and no cross-branch jumps or invalid convergence.
   */
  private suspend fun validateStructuredDagRegions(
    startNodeId: String,
    nodesById: Map<String, WorkflowNode>,
    outgoingByNode: Map<String, List<WorkflowConnection>>,
    maxNestingDepth: Int,
    issues: MutableList<WorkflowValidationIssue>,
  ) {
    currentCoroutineContext().ensureActive()
    val analysis = computeDagReachabilityAndTopo(startNodeId, nodesById, outgoingByNode)
    val visitedConnections = mutableSetOf<String>()
    val visitedRegionNodes = mutableSetOf<String>()

    suspend fun verifyRegion(
      entryNodeId: String,
      stopNodeId: String?,
      depth: Int,
    ): Boolean {
      var cursor: String? = entryNodeId
      while (cursor != null && cursor != stopNodeId) {
        currentCoroutineContext().ensureActive()
        val node = nodesById[cursor] ?: return false
        if (node.nodeType == WorkflowNodeType.END) {
          if (stopNodeId != null) {
            issues.add(
              WorkflowValidationIssue(
                "INVALID_BRANCH_CONVERGENCE",
                "Branch terminated at END '${node.displayName}' while another branch path converges downstream; keep branches disjoint or converge before END.",
                nodeId = node.id,
              )
            )
            return false
          }
          return true
        }
        if (!visitedRegionNodes.add(cursor)) {
          issues.add(
            WorkflowValidationIssue(
              "INVALID_BRANCH_CONVERGENCE",
              "Ambiguous branch convergence detected at node '${node.displayName}'.",
              nodeId = cursor,
            )
          )
          return false
        }
        val out = outgoingByNode[cursor].orEmpty()
        when (node.nodeType) {
          WorkflowNodeType.END -> return true

          WorkflowNodeType.CONDITION -> {
            val nextDepth = depth + 1
            if (nextDepth > maxNestingDepth) {
              issues.add(
                WorkflowValidationIssue(
                  "NESTING_DEPTH_EXCEEDED",
                  "Condition '${node.displayName}' exceeds maximum conditional nesting depth ($maxNestingDepth).",
                  nodeId = node.id,
                )
              )
              return false
            }
            val trueEdge = out.firstOrNull { it.connectionType == WorkflowConnectionType.CONDITION_TRUE } ?: return false
            val falseEdge = out.firstOrNull { it.connectionType == WorkflowConnectionType.CONDITION_FALSE } ?: return false
            visitedConnections.add(trueEdge.id)
            visitedConnections.add(falseEdge.id)

            val t0 = trueEdge.destinationNodeId
            val f0 = falseEdge.destinationNodeId
            val reachTNonEnd = analysis.reach[t0].orEmpty().filterTo(linkedSetOf()) {
              nodesById[it]?.nodeType != WorkflowNodeType.END
            }
            val reachFNonEnd = analysis.reach[f0].orEmpty().filterTo(linkedSetOf()) {
              nodesById[it]?.nodeType != WorkflowNodeType.END
            }
            val commonNonEnd = reachTNonEnd.intersect(reachFNonEnd)
            val mergeNodeId = commonNonEnd.minByOrNull { analysis.topoIndex[it] ?: Int.MAX_VALUE }

            if (stopNodeId != null) {
              if (mergeNodeId == null || stopNodeId !in analysis.reach[mergeNodeId].orEmpty()) {
                issues.add(
                  WorkflowValidationIssue(
                    "INVALID_BRANCH_CONVERGENCE",
                    "Nested conditional branches of '${node.displayName}' do not reconverge before enclosing merge node '${nodesById[stopNodeId]?.displayName ?: stopNodeId}'.",
                    nodeId = node.id,
                  )
                )
                return false
              }
            }

            if (mergeNodeId != null) {
              // Ensure mergeNodeId post-dominates commonNonEnd and neither branch jumps into commonNonEnd bypassing mergeNodeId
              val mergeReachNonEnd = analysis.reach[mergeNodeId].orEmpty().filterTo(linkedSetOf()) {
                nodesById[it]?.nodeType != WorkflowNodeType.END
              }
              if (!mergeReachNonEnd.containsAll(commonNonEnd)) {
                issues.add(
                  WorkflowValidationIssue(
                    "AMBIGUOUS_EXECUTION_ORDER",
                    "Branches of '${node.displayName}' converge with ambiguous downstream ordering.",
                    nodeId = node.id,
                  )
                )
                return false
              }
              for (v in reachTNonEnd - commonNonEnd) {
                for (e in outgoingByNode[v].orEmpty()) {
                  if (e.destinationNodeId in commonNonEnd && e.destinationNodeId != mergeNodeId) {
                    issues.add(
                      WorkflowValidationIssue(
                        "UNSUPPORTED_CROSS_BRANCH_CONNECTION",
                        "Unsupported cross-branch jump from '${nodesById[v]?.displayName ?: v}' bypassing merge node.",
                        nodeId = v,
                        connectionId = e.id,
                      )
                    )
                    return false
                  }
                }
              }
              for (v in reachFNonEnd - commonNonEnd) {
                for (e in outgoingByNode[v].orEmpty()) {
                  if (e.destinationNodeId in commonNonEnd && e.destinationNodeId != mergeNodeId) {
                    issues.add(
                      WorkflowValidationIssue(
                        "UNSUPPORTED_CROSS_BRANCH_CONNECTION",
                        "Unsupported cross-branch jump from '${nodesById[v]?.displayName ?: v}' bypassing merge node.",
                        nodeId = v,
                        connectionId = e.id,
                      )
                    )
                    return false
                  }
                }
              }
            }

            if (!verifyRegion(t0, mergeNodeId, nextDepth)) return false
            if (!verifyRegion(f0, mergeNodeId, nextDepth)) return false

            cursor = mergeNodeId
            if (cursor == stopNodeId) {
              return true
            }
          }

          else -> {
            val edge = out.firstOrNull() ?: return false
            visitedConnections.add(edge.id)
            cursor = edge.destinationNodeId
          }
        }
      }
      if (cursor != stopNodeId) {
        issues.add(
          WorkflowValidationIssue(
            "INVALID_BRANCH_CONVERGENCE",
            "Branch starting at '${nodesById[entryNodeId]?.displayName ?: entryNodeId}' did not reach expected merge node '${nodesById[stopNodeId]?.displayName ?: stopNodeId}'.",
            nodeId = entryNodeId,
          )
        )
        return false
      }
      return true
    }

    val startEdge = outgoingByNode[startNodeId]?.firstOrNull() ?: return
    visitedConnections.add(startEdge.id)
    val ok = verifyRegion(startEdge.destinationNodeId, stopNodeId = null, depth = 0)
    if (ok && issues.none { it.severity == WorkflowValidationSeverity.ERROR }) {
      val expectedReachableConns = analysis.reachableNodes.flatMap { id -> outgoingByNode[id].orEmpty() }.map { it.id }.toSet()
      val missed = expectedReachableConns - visitedConnections
      if (missed.isNotEmpty()) {
        val firstMissed = missed.first()
        issues.add(
          WorkflowValidationIssue(
            "UNSUPPORTED_CROSS_BRANCH_CONNECTION",
            "Workflow graph contains an unstructured or cross-branch connection.",
            connectionId = firstMissed,
          )
        )
      }
    }
  }

  internal data class DagAnalysis(
    val reachableNodes: Set<String>,
    val topoOrder: List<String>,
    val topoIndex: Map<String, Int>,
    val reach: Map<String, Set<String>>,
  )

  internal fun computeDagReachabilityAndTopo(
    startNodeId: String,
    nodesById: Map<String, WorkflowNode>,
    outgoingByNode: Map<String, List<WorkflowConnection>>,
  ): DagAnalysis {
    val reachable = linkedSetOf<String>()
    val q = ArrayDeque<String>()
    reachable.add(startNodeId)
    q.addLast(startNodeId)
    while (q.isNotEmpty()) {
      val u = q.removeFirst()
      for (edge in outgoingByNode[u].orEmpty()) {
        val v = edge.destinationNodeId
        if (nodesById[v]?.nodeType != WorkflowNodeType.NOTE && reachable.add(v)) {
          q.addLast(v)
        }
      }
    }

    val inDeg = reachable.associateWith { 0 }.toMutableMap()
    for (u in reachable) {
      for (edge in outgoingByNode[u].orEmpty()) {
        val v = edge.destinationNodeId
        if (v in inDeg) {
          inDeg[v] = (inDeg[v] ?: 0) + 1
        }
      }
    }

    val kahnQ = ArrayDeque<String>()
    reachable.filter { (inDeg[it] ?: 0) == 0 }.forEach { kahnQ.addLast(it) }
    val topo = mutableListOf<String>()
    while (kahnQ.isNotEmpty()) {
      val u = kahnQ.removeFirst()
      topo.add(u)
      for (edge in outgoingByNode[u].orEmpty()) {
        val v = edge.destinationNodeId
        if (v in inDeg) {
          val nextDeg = (inDeg[v] ?: 1) - 1
          inDeg[v] = nextDeg
          if (nextDeg == 0) kahnQ.addLast(v)
        }
      }
    }
    val topoIdx = topo.withIndex().associate { (i, id) -> id to i }

    val reach = mutableMapOf<String, Set<String>>()
    for (u in topo.asReversed()) {
      val set = linkedSetOf(u)
      for (edge in outgoingByNode[u].orEmpty()) {
        val v = edge.destinationNodeId
        if (v in reachable) {
          reach[v]?.let { set.addAll(it) }
        }
      }
      reach[u] = set
    }

    return DagAnalysis(
      reachableNodes = reachable,
      topoOrder = topo,
      topoIndex = topoIdx,
      reach = reach,
    )
  }

  /**
   * Creates a minimal valid starter workflow graph (START -> END) for newly created workflows.
   */
  fun createStarterWorkflow(
    id: String = UUID.randomUUID().toString(),
    name: String,
    description: String = "",
    profileId: String = "default_profile",
    startUrl: String = "",
    nowMillis: Long = System.currentTimeMillis(),
  ): WorkflowDefinition {
    val startId = "start_${UUID.randomUUID().toString().take(8)}"
    val endId = "end_${UUID.randomUUID().toString().take(8)}"
    val connId = "conn_${UUID.randomUUID().toString().take(8)}"
    val normalizedStartUrl = UrlNormalizer.normalizeStartUrl(startUrl).orEmpty()
    val startNode = WorkflowNode(
      id = startId,
      nodeType = WorkflowNodeType.START,
      displayName = "Start",
      position = WorkflowNodePosition(120f, 80f),
      config = WorkflowNodeConfig.StartConfig(startUrl = normalizedStartUrl),
      orderHint = 0,
    )
    val endNode = WorkflowNode(
      id = endId,
      nodeType = WorkflowNodeType.END,
      displayName = "End",
      position = WorkflowNodePosition(120f, 320f),
      config = WorkflowNodeConfig.EndConfig(),
      orderHint = 1,
    )
    val connection = WorkflowConnection(
      id = connId,
      sourceNodeId = startId,
      sourcePortId = WorkflowPorts.PORT_OUT,
      destinationNodeId = endId,
      destinationPortId = WorkflowPorts.PORT_IN,
      connectionType = WorkflowConnectionType.SEQUENCE,
    )
    return WorkflowDefinition(
      id = id,
      name = name.trim(),
      description = description.trim(),
      profileId = profileId,
      schemaVersion = WorkflowVersion.CURRENT_SCHEMA_VERSION,
      revision = 1,
      createdAtMillis = nowMillis,
      updatedAtMillis = nowMillis,
      graph = WorkflowGraph(
        nodes = listOf(startNode, endNode),
        connections = listOf(connection),
      ),
      startNodeId = startId,
      endNodeIds = listOf(endId),
    )
  }
}
