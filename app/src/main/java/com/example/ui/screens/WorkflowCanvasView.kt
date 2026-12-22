package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FitScreen
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Notes
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.viewmodel.PendingConnectionDrag
import com.example.viewmodel.WorkflowCanvasViewport
import com.uab.conditions.ConditionExpressionParser
import com.uab.recorder.ProfileSwitchTargetMode
import com.uab.recorder.RecordedActionType
import com.uab.workflow.WorkflowConnection
import com.uab.workflow.WorkflowConnectionType
import com.uab.workflow.WorkflowDefinition
import com.uab.workflow.WorkflowNode
import com.uab.workflow.WorkflowNodeConfig
import com.uab.workflow.WorkflowNodePosition
import com.uab.workflow.WorkflowNodeType
import com.uab.workflow.WorkflowPorts
import com.uab.workflow.WorkflowValidationIssue
import com.uab.workflow.WorkflowValidationResult
import com.uab.workflow.WorkflowValidationSeverity
import com.uab.workflow.effectiveRunCondition
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val NODE_WIDTH_DP = 210f
private const val NODE_HEIGHT_DP = 108f

@Composable
fun WorkflowCanvasView(
  workflow: WorkflowDefinition,
  dragOffsets: Map<String, WorkflowNodePosition>,
  selectedNodeId: String?,
  selectedConnectionId: String?,
  pendingConnection: PendingConnectionDrag?,
  viewport: WorkflowCanvasViewport,
  validationResult: WorkflowValidationResult,
  onSelectNode: (String?) -> Unit,
  onOpenNodeConfig: (String) -> Unit,
  onSelectConnection: (String?) -> Unit,
  onStartPortConnection: (String, String, WorkflowConnectionType) -> Unit,
  onNodeDragDelta: (String, Float, Float) -> Unit,
  onCommitNodeDrag: (String) -> Unit,
  onUpdateViewport: (Float, Float, Float) -> Unit,
  onZoomIn: () -> Unit,
  onZoomOut: () -> Unit,
  onResetZoom: () -> Unit,
  onFitToScreen: (Float, Float) -> Unit,
  onCenterSelected: (String, Float, Float) -> Unit,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current
  val nodeWidthPx = with(density) { NODE_WIDTH_DP.dp.toPx() }
  val nodeHeightPx = with(density) { NODE_HEIGHT_DP.dp.toPx() }

  val issuesByNode = validationResult.issues.filter { it.nodeId != null }.groupBy { it.nodeId!! }
  val currentViewport by rememberUpdatedState(viewport)

  BoxWithConstraints(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.surfaceContainerLowest)
      .testTag("workflow_canvas"),
  ) {
    val viewportWidthPx = with(density) { maxWidth.toPx() }
    val viewportHeightPx = with(density) { maxHeight.toPx() }

    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)
    val sequenceColor = MaterialTheme.colorScheme.primary
    val trueColor = Color(0xFF1E8E5A)
    val falseColor = Color(0xFFD96526)
    val selectedEdgeColor = MaterialTheme.colorScheme.tertiary

    fun effectivePosition(node: WorkflowNode): WorkflowNodePosition =
      dragOffsets[node.id] ?: node.position

    // Background grid + directed edges + pan/zoom/tap canvas surface
    Canvas(
      modifier = Modifier
        .fillMaxSize()
        .pointerInput(workflow.id) {
          detectTransformGestures { _, pan, zoom, _ ->
            val vp = currentViewport
            onUpdateViewport(vp.scale * zoom, vp.panX + pan.x, vp.panY + pan.y)
          }
        }
        .pointerInput(workflow.graph.connections, dragOffsets, currentViewport) {
          detectTapGestures { tapOffset ->
            val vp = currentViewport
            val canvasX = (tapOffset.x - vp.panX) / vp.scale
            val canvasY = (tapOffset.y - vp.panY) / vp.scale
            val nodeMap = workflow.graph.nodes.associateBy { it.id }
            val hitConn = workflow.graph.connections.firstOrNull { conn ->
              val src = nodeMap[conn.sourceNodeId] ?: return@firstOrNull false
              val dst = nodeMap[conn.destinationNodeId] ?: return@firstOrNull false
              val (p0, p1) = edgeEndpoints(src, conn, dst, ::effectivePosition, nodeWidthPx, nodeHeightPx)
              distancePointToSegment(Offset(canvasX, canvasY), p0, p1) < 28f
            }
            if (hitConn != null) {
              onSelectConnection(hitConn.id)
            } else {
              onSelectNode(null)
              onSelectConnection(null)
            }
          }
        },
    ) {
      val gridStep = 40f * viewport.scale
      if (gridStep >= 10f) {
        val offsetX = ((viewport.panX % gridStep) + gridStep) % gridStep
        val offsetY = ((viewport.panY % gridStep) + gridStep) % gridStep
        var x = offsetX
        while (x < size.width) {
          drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
          x += gridStep
        }
        var y = offsetY
        while (y < size.height) {
          drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
          y += gridStep
        }
      }

      val nodeMap = workflow.graph.nodes.associateBy { it.id }
      workflow.graph.connections.forEach { conn ->
        val src = nodeMap[conn.sourceNodeId] ?: return@forEach
        val dst = nodeMap[conn.destinationNodeId] ?: return@forEach
        val (p0Canvas, p1Canvas) = edgeEndpoints(src, conn, dst, ::effectivePosition, nodeWidthPx, nodeHeightPx)
        val start = Offset(p0Canvas.x * viewport.scale + viewport.panX, p0Canvas.y * viewport.scale + viewport.panY)
        val end = Offset(p1Canvas.x * viewport.scale + viewport.panX, p1Canvas.y * viewport.scale + viewport.panY)

        val isSelected = conn.id == selectedConnectionId
        val color = when {
          isSelected -> selectedEdgeColor
          conn.connectionType == WorkflowConnectionType.CONDITION_TRUE -> trueColor
          conn.connectionType == WorkflowConnectionType.CONDITION_FALSE -> falseColor
          else -> sequenceColor
        }
        val strokeW = (if (isSelected) 4.2f else 2.5f) * viewport.scale.coerceAtLeast(0.75f)
        val dx = ((end.x - start.x).coerceAtLeast(60f * viewport.scale)) * 0.45f
        val c1 = Offset(start.x + dx, start.y)
        val c2 = Offset(end.x - dx, end.y)

        val path = Path().apply {
          moveTo(start.x, start.y)
          cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y)
        }
        drawPath(
          path = path,
          color = color,
          style = Stroke(
            width = strokeW,
            cap = StrokeCap.Round,
            pathEffect = if (isSelected) PathEffect.dashPathEffect(floatArrayOf(12f, 6f), 0f) else null,
          ),
        )

        val angle = atan2((end.y - c2.y).toDouble(), (end.x - c2.x).toDouble())
        val arrowLen = 12f * viewport.scale.coerceAtLeast(0.7f)
        val a1 = Offset(
          x = end.x - arrowLen * cos(angle - Math.PI / 6.0).toFloat(),
          y = end.y - arrowLen * sin(angle - Math.PI / 6.0).toFloat(),
        )
        val a2 = Offset(
          x = end.x - arrowLen * cos(angle + Math.PI / 6.0).toFloat(),
          y = end.y - arrowLen * sin(angle + Math.PI / 6.0).toFloat(),
        )
        drawLine(color, end, a1, strokeWidth = strokeW, cap = StrokeCap.Round)
        drawLine(color, end, a2, strokeWidth = strokeW, cap = StrokeCap.Round)
      }
    }

    // Transformed draggable node layer
    Box(
      modifier = Modifier
        .fillMaxSize()
        .graphicsLayer(
          translationX = viewport.panX,
          translationY = viewport.panY,
          scaleX = viewport.scale,
          scaleY = viewport.scale,
          transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f),
        ),
    ) {
      workflow.graph.nodes.forEach { node ->
        val pos = effectivePosition(node)
        WorkflowNodeCard(
          node = node,
          position = pos,
          isSelected = node.id == selectedNodeId,
          isConnectCandidate = pendingConnection != null &&
            pendingConnection.sourceNodeId != node.id &&
            node.nodeType.canHaveIncoming(),
          pendingConnection = pendingConnection,
          issues = issuesByNode[node.id].orEmpty(),
          onTap = { onSelectNode(node.id) },
          onDoubleTap = { onOpenNodeConfig(node.id) },
          onDragDelta = { dx, dy -> onNodeDragDelta(node.id, dx, dy) },
          onDragEnd = { onCommitNodeDrag(node.id) },
          onPortOutClick = { portId, connType ->
            onStartPortConnection(node.id, portId, connType)
          },
        )
      }
    }

    // Floating viewport zoom / fit controls
    Surface(
      shape = RoundedCornerShape(14.dp),
      color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
      tonalElevation = 4.dp,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
      modifier = Modifier
        .align(Alignment.TopEnd)
        .padding(10.dp)
        .testTag("workflow_canvas_controls"),
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onZoomOut,
          modifier = Modifier.testTag("workflow_canvas_zoom_out"),
        ) {
          Icon(Icons.Rounded.Remove, contentDescription = "Zoom out")
        }
        Text(
          text = "${(viewport.scale * 100).roundToInt()}%",
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.Medium,
        )
        IconButton(
          onClick = onZoomIn,
          modifier = Modifier.testTag("workflow_canvas_zoom_in"),
        ) {
          Icon(Icons.Rounded.Add, contentDescription = "Zoom in")
        }
        IconButton(
          onClick = { onFitToScreen(viewportWidthPx, viewportHeightPx) },
          modifier = Modifier.testTag("workflow_canvas_fit_button"),
        ) {
          Icon(Icons.Rounded.FitScreen, contentDescription = "Fit workflow to screen")
        }
        if (selectedNodeId != null) {
          IconButton(
            onClick = { onCenterSelected(selectedNodeId, viewportWidthPx, viewportHeightPx) },
            modifier = Modifier.testTag("workflow_canvas_center_button"),
          ) {
            Icon(Icons.Rounded.CenterFocusStrong, contentDescription = "Center selected node")
          }
        }
      }
    }
  }
}

@Composable
private fun WorkflowNodeCard(
  node: WorkflowNode,
  position: WorkflowNodePosition,
  isSelected: Boolean,
  isConnectCandidate: Boolean,
  pendingConnection: PendingConnectionDrag?,
  issues: List<WorkflowValidationIssue>,
  onTap: () -> Unit,
  onDoubleTap: () -> Unit,
  onDragDelta: (Float, Float) -> Unit,
  onDragEnd: () -> Unit,
  onPortOutClick: (String, WorkflowConnectionType) -> Unit,
) {
  val hasError = issues.any { it.severity == WorkflowValidationSeverity.ERROR }
  val hasWarning = !hasError && issues.any { it.severity == WorkflowValidationSeverity.WARNING }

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

  val borderColor = when {
    hasError -> MaterialTheme.colorScheme.error
    isConnectCandidate -> Color(0xFF1E8E5A)
    isSelected -> MaterialTheme.colorScheme.primary
    hasWarning -> Color(0xFFD9822B)
    else -> MaterialTheme.colorScheme.outlineVariant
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

  Surface(
    shape = RoundedCornerShape(14.dp),
    color = if (node.nodeType == WorkflowNodeType.NOTE) {
      MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)
    } else {
      MaterialTheme.colorScheme.surface
    },
    tonalElevation = if (isSelected) 6.dp else 2.dp,
    shadowElevation = if (isSelected) 6.dp else 2.dp,
    border = BorderStroke(if (isSelected || hasError || isConnectCandidate) 2.dp else 1.dp, borderColor),
    modifier = Modifier
      .offset { IntOffset(position.x.roundToInt(), position.y.roundToInt()) }
      .size(width = NODE_WIDTH_DP.dp, height = NODE_HEIGHT_DP.dp)
      .alpha(if (node.enabled) 1f else 0.58f)
      .pointerInput(node.id) {
        detectDragGestures(
          onDragEnd = onDragEnd,
          onDragCancel = onDragEnd,
          onDrag = { change, dragAmount ->
            change.consume()
            onDragDelta(dragAmount.x, dragAmount.y)
          },
        )
      }
      .pointerInput(node.id) {
        detectTapGestures(
          onTap = { onTap() },
          onDoubleTap = { onDoubleTap() },
        )
      }
      .testTag("workflow_node_${node.id}"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(10.dp),
      verticalArrangement = Arrangement.SpaceBetween,
    ) {
      // Header bar
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Surface(
          shape = CircleShape,
          color = accentColor.copy(alpha = 0.16f),
          modifier = Modifier.size(22.dp),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = icon,
              contentDescription = node.nodeType.displayName,
              tint = accentColor,
              modifier = Modifier.size(14.dp),
            )
          }
        }
        Text(
          text = node.displayName,
          style = MaterialTheme.typography.labelLarge,
          fontWeight = FontWeight.SemiBold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        if (hasError) {
          Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = "Validation error",
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(16.dp),
          )
        } else if (hasWarning) {
          Icon(
            imageVector = Icons.Rounded.WarningAmber,
            contentDescription = "Validation warning",
            tint = Color(0xFFD9822B),
            modifier = Modifier.size(16.dp),
          )
        }
      }

      // Config summary preview
      Text(
        text = summarizeNodeConfig(node),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )

      // Port strip
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        if (node.nodeType.canHaveIncoming()) {
          Surface(
            shape = RoundedCornerShape(6.dp),
            color = if (isConnectCandidate) Color(0xFF1E8E5A).copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.testTag("workflow_port_in_${node.id}"),
          ) {
            Text(
              text = if (isConnectCandidate) "Drop Here" else "IN",
              style = MaterialTheme.typography.labelSmall,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
          }
        } else {
          Spacer(Modifier.width(1.dp))
        }

        when (node.nodeType) {
          WorkflowNodeType.CONDITION -> {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
              PortOutPill(
                label = "TRUE",
                color = Color(0xFF1E8E5A),
                isPending = pendingConnection?.sourceNodeId == node.id && pendingConnection.sourcePortId == WorkflowPorts.PORT_TRUE,
                onClick = { onPortOutClick(WorkflowPorts.PORT_TRUE, WorkflowConnectionType.CONDITION_TRUE) },
                testTag = "workflow_port_true_${node.id}",
              )
              PortOutPill(
                label = "FALSE",
                color = Color(0xFFD96526),
                isPending = pendingConnection?.sourceNodeId == node.id && pendingConnection.sourcePortId == WorkflowPorts.PORT_FALSE,
                onClick = { onPortOutClick(WorkflowPorts.PORT_FALSE, WorkflowConnectionType.CONDITION_FALSE) },
                testTag = "workflow_port_false_${node.id}",
              )
            }
          }
          WorkflowNodeType.END, WorkflowNodeType.NOTE -> Spacer(Modifier.width(1.dp))
          else -> {
            PortOutPill(
              label = "OUT ->",
              color = MaterialTheme.colorScheme.primary,
              isPending = pendingConnection?.sourceNodeId == node.id && pendingConnection.sourcePortId == WorkflowPorts.PORT_OUT,
              onClick = { onPortOutClick(WorkflowPorts.PORT_OUT, WorkflowConnectionType.SEQUENCE) },
              testTag = "workflow_port_out_${node.id}",
            )
          }
        }
      }
    }
  }
}

@Composable
private fun PortOutPill(
  label: String,
  color: Color,
  isPending: Boolean,
  onClick: () -> Unit,
  testTag: String,
) {
  Surface(
    shape = RoundedCornerShape(6.dp),
    color = if (isPending) color else color.copy(alpha = 0.14f),
    modifier = Modifier
      .clickable(onClick = onClick)
      .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
      .testTag(testTag),
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = if (isPending) Color.White else color,
      fontWeight = FontWeight.SemiBold,
      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
    )
  }
}

internal fun summarizeNodeConfig(node: WorkflowNode): String {
  val condPrefix = if (node.nodeType != WorkflowNodeType.CONDITION) {
    node.config.effectiveRunCondition()?.let { def ->
      val summary = ConditionExpressionParser.formatSummary(def.root).ifBlank { "condition" }
      "[IF $summary] "
    }.orEmpty()
  } else ""
  val disabledPrefix = if (!node.enabled) "[DISABLED] " else ""
  val core = when (val cfg = node.config) {
    is WorkflowNodeConfig.StartConfig -> cfg.startUrl.ifBlank { "Entry point (tap to set Start URL)" }
    is WorkflowNodeConfig.EndConfig -> cfg.summary.ifBlank { "Terminates current flow" }
    is WorkflowNodeConfig.ActionConfig -> when (cfg.actionType) {
      RecordedActionType.NAVIGATE_URL ->
        "Open URL: ${cfg.payload.navigateUrl?.ifBlank { "(unset)" } ?: "(unset)"}"
      RecordedActionType.WAIT_DELAY ->
        "Wait ${cfg.payload.delayMillis ?: 1000L} ms"
      RecordedActionType.SWITCH_PROFILE -> {
        val target = when (cfg.payload.resolvedProfileSwitchMode()) {
          ProfileSwitchTargetMode.NEXT_PROFILE -> "Next (N+1)"
          ProfileSwitchTargetMode.PREVIOUS_PROFILE -> "Prev (N-1)"
          ProfileSwitchTargetMode.SPECIFIC_NUMBER ->
            cfg.payload.targetProfileNumberExpression?.takeIf { it.isNotBlank() }
              ?: cfg.payload.targetProfileNumber?.let { "Profile #$it" }
              ?: cfg.payload.targetProfileName
              ?: "Profile #N"
        }
        "Switch Profile -> $target"
      }
      RecordedActionType.SWITCH_TAB -> {
        val target = when (cfg.payload.resolvedTabSwitchMode()) {
          com.uab.recorder.TabSwitchTargetMode.NEXT_TAB -> "Next (N+1)"
          com.uab.recorder.TabSwitchTargetMode.PREVIOUS_TAB -> "Prev (N-1)"
          com.uab.recorder.TabSwitchTargetMode.NEW_TAB -> "New Tab"
          com.uab.recorder.TabSwitchTargetMode.SPECIFIC_NUMBER ->
            cfg.payload.targetTabNumberExpression?.takeIf { it.isNotBlank() }
              ?: cfg.payload.targetTabNumber?.let { "Tab #$it" }
              ?: "Tab #N"
        }
        "Switch Tab -> $target"
      }
      RecordedActionType.OPEN_BOOKMARK -> {
        val target = cfg.payload.targetBookmarkNumberExpression?.takeIf { it.isNotBlank() }
          ?: cfg.payload.targetBookmarkNumber?.let { n ->
            val title = cfg.payload.targetBookmarkTitle?.takeIf { it.isNotBlank() }
            if (title != null) "#$n $title" else "Bookmark #$n"
          }
          ?: cfg.payload.targetBookmarkTitle?.takeIf { it.isNotBlank() }
          ?: "Bookmark #N"
        if (cfg.payload.openBookmarkInNewTab) "Open Bookmark $target (New Tab)" else "Open Bookmark $target"
      }
      RecordedActionType.DOWNLOAD_CONFIRM -> {
        val decision = cfg.payload.resolvedDownloadDecision().displayName
        val pattern = cfg.payload.downloadFilenamePattern?.takeIf { it.isNotBlank() }
        if (pattern != null) "Download: $decision ($pattern)" else "Download: $decision"
      }
      RecordedActionType.DIALOG_RESPONSE -> {
        val decision = cfg.payload.resolvedDialogDecision().displayName
        val prompt = cfg.payload.dialogPromptText?.takeIf { it.isNotBlank() }
        if (prompt != null) "Dialog: $decision (\"${prompt.take(16)}\")" else "Dialog: $decision"
      }
      RecordedActionType.PERMISSION_RESPONSE -> {
        val decision = cfg.payload.resolvedPermissionDecision().displayName
        val types = cfg.payload.permissionTypes.joinToString(", ").ifBlank { "Site" }
        "Permission: $decision ($types)"
      }
      RecordedActionType.UPLOAD_FROM_VAULT -> {
        val vault = cfg.payload.uploadVaultName?.takeIf { it.isNotBlank() } ?: "Auto Vault"
        val mode = cfg.payload.resolvedUploadSelectionMode().displayName
        val pat = cfg.payload.uploadFilePattern?.takeIf { it.isNotBlank() }
        if (pat != null) "Upload: $vault ($pat)" else "Upload: $vault ($mode)"
      }
      RecordedActionType.BROWSER_ACTION -> {
        val nav = cfg.payload.resolvedBrowserActionType()
        if (nav == com.uab.recorder.BrowserNavigationActionType.SET_USER_AGENT) {
          "View Mode -> ${cfg.payload.userAgentMode ?: "DESKTOP"}"
        } else {
          "Browser ${nav.displayName}"
        }
      }
      else -> {
        val sel = cfg.target.primarySelector?.value.orEmpty()
        "${cfg.actionType.displayName}: ${sel.ifBlank { cfg.description }}"
      }
    }
    is WorkflowNodeConfig.ConditionConfig ->
      ConditionExpressionParser.formatSummary(cfg.conditionDefinition.root).ifBlank { "Configure branch rule" }
    is WorkflowNodeConfig.ExtractionConfig -> {
      val target = cfg.extractionDefinitionName.ifBlank { cfg.extractionDefinitionId.ifBlank { "Pick extraction" } }
      if (cfg.outputVariableName.isNotBlank()) "$target -> {{${cfg.outputVariableName}}}" else target
    }
    is WorkflowNodeConfig.VariableConfig ->
      "${cfg.operation.name} ${cfg.variableName.ifBlank { "?" }}"
    is WorkflowNodeConfig.ScriptConfig -> {
      val label = cfg.scriptName.ifBlank { cfg.scriptId.ifBlank { "Pick script" } }
      "Script: $label (rev ${cfg.boundRevision})"
    }
    is WorkflowNodeConfig.NoteConfig -> cfg.text.ifBlank { "Annotation" }
  }
  return "$disabledPrefix$condPrefix$core"
}

private fun edgeEndpoints(
  src: WorkflowNode,
  conn: WorkflowConnection,
  dst: WorkflowNode,
  positionOf: (WorkflowNode) -> WorkflowNodePosition,
  nodeWidthPx: Float,
  nodeHeightPx: Float,
): Pair<Offset, Offset> {
  val sp = positionOf(src)
  val dp = positionOf(dst)
  val startYRatio = when {
    src.nodeType == WorkflowNodeType.CONDITION && conn.connectionType == WorkflowConnectionType.CONDITION_TRUE -> 0.42f
    src.nodeType == WorkflowNodeType.CONDITION && conn.connectionType == WorkflowConnectionType.CONDITION_FALSE -> 0.78f
    else -> 0.55f
  }
  val start = Offset(sp.x + nodeWidthPx, sp.y + nodeHeightPx * startYRatio)
  val end = Offset(dp.x, dp.y + nodeHeightPx * 0.55f)
  return start to end
}

private fun distancePointToSegment(p: Offset, a: Offset, b: Offset): Float {
  val ab = b - a
  val ap = p - a
  val lenSq = ab.x * ab.x + ab.y * ab.y
  if (lenSq <= 0.0001f) return (p - a).getDistance()
  val t = ((ap.x * ab.x + ap.y * ab.y) / lenSq).coerceIn(0f, 1f)
  val proj = Offset(a.x + ab.x * t, a.y + ab.y * t)
  return (p - proj).getDistance()
}
