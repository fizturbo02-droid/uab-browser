package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Notes
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.uab.conditions.ConditionExpressionParser
import com.uab.workflow.WorkflowConnectionType
import com.uab.workflow.WorkflowDefinition
import com.uab.workflow.WorkflowNode
import com.uab.workflow.WorkflowNodeType
import com.uab.workflow.WorkflowValidationResult
import com.uab.workflow.WorkflowValidationSeverity
import com.uab.workflow.effectiveRunCondition
import com.uab.workflow.supportsRunCondition

@Composable
fun WorkflowStepsListView(
  workflow: WorkflowDefinition,
  selectedNodeId: String?,
  validationResult: WorkflowValidationResult,
  canRunFromNode: Boolean = true,
  onSelectNode: (String) -> Unit,
  onEditNode: (String) -> Unit,
  onEditCondition: (String) -> Unit,
  onRunFromNode: (String) -> Unit = {},
  onToggleEnabled: (String) -> Unit,
  onDuplicateNode: (String) -> Unit,
  onDeleteNode: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val orderedNodes = remember(workflow.graph.nodes, workflow.graph.connections) {
    orderWorkflowNodesForStepsView(workflow)
  }
  val nodesById = remember(workflow.graph.nodes) {
    workflow.graph.nodes.associateBy { it.id }
  }
  val outgoingByNode = remember(workflow.graph.connections) {
    workflow.graph.connections.groupBy { it.sourceNodeId }
  }
  val issuesByNode = remember(validationResult.issues) {
    validationResult.issues.filter { it.nodeId != null }.groupBy { it.nodeId!! }
  }

  if (orderedNodes.isEmpty()) {
    Box(
      modifier = modifier
        .fillMaxSize()
        .padding(24.dp),
      contentAlignment = Alignment.Center,
    ) {
      Text(
        text = stringResource(R.string.workflow_steps_empty),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    return
  }

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .testTag("workflow_steps_list"),
    contentPadding = PaddingValues(14.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    itemsIndexed(orderedNodes, key = { _, node -> node.id }) { index, node ->
      val isSelected = node.id == selectedNodeId
      val issues = issuesByNode[node.id].orEmpty()
      val hasError = issues.any { it.severity == WorkflowValidationSeverity.ERROR }
      val hasWarning = !hasError && issues.any { it.severity == WorkflowValidationSeverity.WARNING }
      val outgoing = outgoingByNode[node.id].orEmpty()
      val activeCondition = node.config.effectiveRunCondition()
      val canEditCondition = node.nodeType == WorkflowNodeType.CONDITION || node.config.supportsRunCondition()

      val accentColor = when (node.nodeType) {
        WorkflowNodeType.START -> Color(0xFF1E8E5A)
        WorkflowNodeType.END -> Color(0xFF3F51B5)
        WorkflowNodeType.ACTION -> MaterialTheme.colorScheme.primary
        WorkflowNodeType.CONDITION -> Color(0xFFD96526)
        WorkflowNodeType.EXTRACTION -> Color(0xFF00796B)
        WorkflowNodeType.VARIABLE -> Color(0xFF7B1FA2)
        WorkflowNodeType.SCRIPT -> Color(0xFF0277BD)
        WorkflowNodeType.NOTE -> MaterialTheme.colorScheme.secondary
      }
      val icon = when (node.nodeType) {
        WorkflowNodeType.START -> Icons.Rounded.PlayArrow
        WorkflowNodeType.END -> Icons.Rounded.Flag
        WorkflowNodeType.ACTION -> Icons.Rounded.TouchApp
        WorkflowNodeType.CONDITION -> Icons.Rounded.AccountTree
        WorkflowNodeType.EXTRACTION -> Icons.Rounded.TableChart
        WorkflowNodeType.VARIABLE -> Icons.Rounded.Code
        WorkflowNodeType.SCRIPT -> Icons.Rounded.Code
        WorkflowNodeType.NOTE -> Icons.Rounded.Notes
      }
      val borderColor = when {
        hasError -> MaterialTheme.colorScheme.error
        isSelected -> MaterialTheme.colorScheme.primary
        hasWarning -> Color(0xFFD9822B)
        else -> MaterialTheme.colorScheme.outlineVariant
      }

      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
          containerColor = if (isSelected) {
            MaterialTheme.colorScheme.surfaceContainerHigh
          } else {
            MaterialTheme.colorScheme.surface
          }
        ),
        border = BorderStroke(if (isSelected || hasError) 1.5.dp else 1.dp, borderColor),
        modifier = Modifier
          .widthIn(max = 760.dp)
          .fillMaxWidth()
          .alpha(if (node.enabled) 1f else 0.65f)
          .clickable { onSelectNode(node.id) }
          .testTag("workflow_step_card_${node.id}"),
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          // Header: Step index, icon, title, type badge, status icon
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Surface(
              shape = CircleShape,
              color = accentColor.copy(alpha = 0.16f),
              modifier = Modifier.size(30.dp),
            ) {
              Box(contentAlignment = Alignment.Center) {
                Icon(
                  imageVector = icon,
                  contentDescription = node.nodeType.displayName,
                  tint = accentColor,
                  modifier = Modifier.size(16.dp),
                )
              }
            }
            Column(modifier = Modifier.weight(1f)) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Text(
                  text = "#${index + 1}",
                  style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                  shape = RoundedCornerShape(6.dp),
                  color = accentColor.copy(alpha = 0.14f),
                ) {
                  Text(
                    text = node.nodeType.displayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = accentColor,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                  )
                }
                if (!node.enabled) {
                  Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                  ) {
                    Text(
                      text = "Disabled",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                  }
                }
              }
              Text(
                text = node.displayName,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
            if (hasError) {
              Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = "Validation error",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp),
              )
            } else if (hasWarning) {
              Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = "Validation warning",
                tint = Color(0xFFD9822B),
                modifier = Modifier.size(18.dp),
              )
            }
          }

          // Config summary
          Text(
            text = summarizeNodeConfig(node),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
          )

          // Highlighted Condition pill if condition is present
          if (activeCondition != null) {
            val condSummary = ConditionExpressionParser.formatSummary(activeCondition.root)
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = Color(0xFFD96526).copy(alpha = 0.12f),
              border = BorderStroke(1.dp, Color(0xFFD96526).copy(alpha = 0.35f)),
              modifier = Modifier
                .fillMaxWidth()
                .clickable { onEditCondition(node.id) },
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Icon(
                  imageVector = Icons.Rounded.AccountTree,
                  contentDescription = null,
                  tint = Color(0xFFD96526),
                  modifier = Modifier.size(14.dp),
                )
                Text(
                  text = "IF $condSummary",
                  style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                  color = Color(0xFFD96526),
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }
          }

          // Outgoing links summary
          if (outgoing.isNotEmpty()) {
            val linksText = outgoing.joinToString("  •  ") { conn ->
              val dstName = nodesById[conn.destinationNodeId]?.displayName ?: "?"
              when (conn.connectionType) {
                WorkflowConnectionType.CONDITION_TRUE -> "TRUE → $dstName"
                WorkflowConnectionType.CONDITION_FALSE -> "FALSE → $dstName"
                WorkflowConnectionType.SEQUENCE -> "Next → $dstName"
              }
            }
            Text(
              text = linksText,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.primary,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }

          // Validation message inline preview if error
          issues.firstOrNull { it.severity == WorkflowValidationSeverity.ERROR }?.let { err ->
            Text(
              text = err.message,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.error,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }

          // Direct per-step edit controls
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            FilledTonalButton(
              onClick = { onEditNode(node.id) },
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
              modifier = Modifier.testTag("workflow_step_edit_${node.id}"),
            ) {
              Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
              Spacer(Modifier.width(4.dp))
              Text(stringResource(R.string.workflow_step_edit_button))
            }

            if (
              node.enabled &&
              node.nodeType != WorkflowNodeType.START &&
              node.nodeType != WorkflowNodeType.NOTE &&
              node.nodeType != WorkflowNodeType.END
            ) {
              OutlinedButton(
                onClick = { onRunFromNode(node.id) },
                enabled = canRunFromNode,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.testTag("workflow_step_run_from_${node.id}"),
              ) {
                Icon(
                  Icons.Rounded.PlayArrow,
                  contentDescription = stringResource(R.string.workflow_step_run_from_here_cd),
                  modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.workflow_step_run_from_here))
              }
            }

            if (canEditCondition) {
              OutlinedButton(
                onClick = { onEditCondition(node.id) },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.testTag("workflow_step_condition_${node.id}"),
              ) {
                Icon(Icons.Rounded.AccountTree, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                  stringResource(
                    if (activeCondition == null) R.string.workflow_step_condition_add
                    else R.string.workflow_step_condition_edit
                  )
                )
              }
            }

            if (node.nodeType.supportsDisable()) {
              AssistChip(
                onClick = { onToggleEnabled(node.id) },
                label = { Text(if (node.enabled) "Disable" else "Enable") },
                modifier = Modifier.testTag("workflow_step_toggle_${node.id}"),
              )
            }

            if (node.nodeType != WorkflowNodeType.START) {
              AssistChip(
                onClick = { onDuplicateNode(node.id) },
                leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp)) },
                label = { Text("Duplicate") },
                modifier = Modifier.testTag("workflow_step_duplicate_${node.id}"),
              )
              AssistChip(
                onClick = { onDeleteNode(node.id) },
                leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(14.dp)) },
                label = { Text("Delete") },
                modifier = Modifier.testTag("workflow_step_delete_${node.id}"),
              )
            }
          }
        }
      }
    }
  }
}

private fun orderWorkflowNodesForStepsView(workflow: WorkflowDefinition): List<WorkflowNode> {
  val nodes = workflow.graph.nodes
  if (nodes.isEmpty()) return emptyList()
  val byId = nodes.associateBy { it.id }
  val outgoing = workflow.graph.connections.groupBy { it.sourceNodeId }
  val visited = linkedSetOf<String>()
  val ordered = mutableListOf<WorkflowNode>()

  fun bfsFrom(startId: String) {
    val queue = ArrayDeque<String>()
    if (visited.add(startId)) queue.addLast(startId)
    while (queue.isNotEmpty()) {
      val curr = queue.removeFirst()
      byId[curr]?.let { ordered.add(it) }
      val edges = outgoing[curr].orEmpty().sortedBy {
        when (it.connectionType) {
          WorkflowConnectionType.SEQUENCE -> 0
          WorkflowConnectionType.CONDITION_TRUE -> 1
          WorkflowConnectionType.CONDITION_FALSE -> 2
        }
      }
      for (edge in edges) {
        if (edge.destinationNodeId in byId && visited.add(edge.destinationNodeId)) {
          queue.addLast(edge.destinationNodeId)
        }
      }
    }
  }

  nodes.firstOrNull { it.nodeType == WorkflowNodeType.START }?.let { bfsFrom(it.id) }
  // Append any disconnected or note nodes deterministically by orderHint/position
  nodes
    .filterNot { it.id in visited }
    .sortedWith(compareBy<WorkflowNode> { it.nodeType == WorkflowNodeType.NOTE }.thenBy { it.orderHint }.thenBy { it.position.x })
    .forEach { ordered.add(it) }

  return ordered
}
