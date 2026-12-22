package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.AvailableConditionVariableHint
import com.uab.conditions.ActionResultField
import com.uab.conditions.ActionResultSelectorMode
import com.uab.conditions.ConditionDefinition
import com.uab.conditions.ConditionErrorPolicy
import com.uab.conditions.ConditionEvaluationLimits
import com.uab.conditions.ConditionExpressionParser
import com.uab.conditions.ConditionNode
import com.uab.conditions.ConditionOperand
import com.uab.conditions.ConditionOperandType
import com.uab.conditions.ConditionOperator
import com.uab.conditions.ConditionValidator
import com.uab.conditions.ConditionValueType
import com.uab.conditions.ImageLocationDetectionMode
import com.uab.conditions.LiveElementSelectorType
import com.uab.conditions.LogicalOperator
import java.util.UUID

enum class ConditionBuilderMode {
  CREATE_IF,
  CREATE_ELSE_IF,
  EDIT_CONDITION,
}

@Composable
fun ConditionBuilderSheetContent(
  mode: ConditionBuilderMode,
  initialDefinition: ConditionDefinition?,
  initialDescription: String = "",
  availableVariables: List<AvailableConditionVariableHint>,
  onSave: (ConditionDefinition, String?) -> Unit,
  onClose: () -> Unit,
) {
  val limits = remember { ConditionEvaluationLimits() }
  val startingDef = remember(initialDefinition, availableVariables) {
    initialDefinition ?: defaultConditionDefinition(availableVariables.firstOrNull()?.name)
  }

  var rootGroup by remember(startingDef) { mutableStateOf(startingDef.root) }
  var errorPolicy by remember(startingDef) { mutableStateOf(startingDef.errorPolicy) }
  var customDescription by remember(initialDescription) { mutableStateOf(initialDescription) }

  val currentDefinition = remember(rootGroup, errorPolicy) {
    ConditionDefinition(
      schemaVersion = ConditionDefinition.CURRENT_SCHEMA_VERSION,
      root = rootGroup,
      errorPolicy = errorPolicy,
      summary = ConditionExpressionParser.formatSummary(rootGroup),
    )
  }
  val validationResult = remember(currentDefinition) {
    ConditionValidator.validate(currentDefinition, limits)
  }
  val summaryText = remember(rootGroup) {
    ConditionExpressionParser.formatSummary(rootGroup)
  }

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(max = 640.dp)
      .testTag("condition_builder_sheet"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.weight(1f),
      ) {
        Icon(
          imageVector = Icons.Rounded.AccountTree,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
        )
        Text(
          text = when (mode) {
            ConditionBuilderMode.CREATE_IF -> stringResource(R.string.condition_builder_create_title)
            ConditionBuilderMode.CREATE_ELSE_IF -> "Add ELSE IF Condition"
            ConditionBuilderMode.EDIT_CONDITION -> stringResource(R.string.condition_builder_edit_title)
          },
          style = MaterialTheme.typography.titleLarge,
        )
      }
      IconButton(
        onClick = onClose,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("condition_builder_close_button"),
      ) {
        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.exec_close))
      }
    }

    LazyColumn(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f, fill = false),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        Surface(
          shape = MaterialTheme.shapes.small,
          color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("condition_builder_preview_card"),
        ) {
          Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Text(
              text = stringResource(R.string.condition_builder_preview_label),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.primary,
            )
            Text(
              text = summaryText,
              style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Medium,
              ),
              color = MaterialTheme.colorScheme.onSurface,
              modifier = Modifier.testTag("condition_builder_preview_text"),
            )
          }
        }
      }

      if (!validationResult.isValid) {
        item {
          Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("condition_builder_validation_error"),
          ) {
            Row(
              modifier = Modifier.padding(10.dp),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = validationResult.issues.firstOrNull()?.message.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
              )
            }
          }
        }
      }

      item {
        ConditionGroupEditorCard(
          group = rootGroup,
          depth = 1,
          maxDepth = limits.maxNestingDepth,
          maxChildren = limits.maxConditionsPerGroup,
          availableVariables = availableVariables,
          canRemove = false,
          onUpdateGroup = { updated -> rootGroup = updated },
          onRemoveGroup = {},
        )
      }

      item {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = stringResource(R.string.condition_builder_error_policy),
            style = MaterialTheme.typography.labelMedium,
          )
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            ConditionErrorPolicy.entries.forEach { policy ->
              FilterChip(
                selected = errorPolicy == policy,
                onClick = { errorPolicy = policy },
                label = { Text(policy.displayName) },
                modifier = Modifier.testTag("condition_error_policy_${policy.name}"),
              )
            }
          }
        }
      }

      item {
        OutlinedTextField(
          value = customDescription,
          onValueChange = { customDescription = it },
          label = { Text("Step Description (optional)") },
          placeholder = { Text("IF $summaryText") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("condition_builder_description_input"),
        )
      }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 10.dp),
      horizontalArrangement = Arrangement.End,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      TextButton(
        onClick = onClose,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("condition_builder_cancel_button"),
      ) {
        Text(stringResource(R.string.recorder_cancel))
      }
      Spacer(modifier = Modifier.width(8.dp))
      Button(
        onClick = {
          onSave(
            currentDefinition,
            customDescription.trim().takeIf { it.isNotBlank() },
          )
        },
        enabled = validationResult.isValid,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("condition_builder_save_button"),
      ) {
        Text(stringResource(R.string.condition_builder_save))
      }
    }
  }
}

@Composable
private fun ConditionGroupEditorCard(
  group: ConditionNode.Group,
  depth: Int,
  maxDepth: Int,
  maxChildren: Int,
  availableVariables: List<AvailableConditionVariableHint>,
  canRemove: Boolean,
  onUpdateGroup: (ConditionNode.Group) -> Unit,
  onRemoveGroup: () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(
      containerColor = if (depth % 2 == 1) {
        MaterialTheme.colorScheme.surfaceContainerLow
      } else {
        MaterialTheme.colorScheme.surfaceContainer
      },
    ),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("condition_group_depth_$depth"),
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = if (depth == 1) stringResource(R.string.condition_builder_logic_group) else "Nested Group (Depth $depth/$maxDepth)",
          style = MaterialTheme.typography.titleSmall,
        )
        if (canRemove) {
          IconButton(
            onClick = onRemoveGroup,
            modifier = Modifier.minimumInteractiveComponentSize(),
          ) {
            Icon(
              imageVector = Icons.Rounded.Delete,
              contentDescription = "Remove sub-group",
              tint = MaterialTheme.colorScheme.error,
            )
          }
        }
      }

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        LogicalOperator.entries.forEach { op ->
          FilterChip(
            selected = group.operator == op,
            onClick = {
              val adjustedChildren = if (op == LogicalOperator.NOT && group.children.size > 1) {
                listOf(group.children.first())
              } else {
                group.children
              }
              onUpdateGroup(group.copy(operator = op, children = adjustedChildren))
            },
            label = { Text(op.name) },
            modifier = Modifier.testTag("condition_group_op_${op.name}_d$depth"),
          )
        }
      }

      group.children.forEachIndexed { childIndex, childNode ->
        when (childNode) {
          is ConditionNode.Comparison -> {
            ConditionComparisonCard(
              comparison = childNode,
              indexLabel = "#${childIndex + 1}",
              availableVariables = availableVariables,
              canRemove = group.children.size > 1,
              onUpdate = { updatedChild ->
                val updatedChildren = group.children.toMutableList()
                updatedChildren[childIndex] = updatedChild
                onUpdateGroup(group.copy(children = updatedChildren))
              },
              onRemove = {
                val updatedChildren = group.children.toMutableList()
                updatedChildren.removeAt(childIndex)
                onUpdateGroup(group.copy(children = updatedChildren))
              },
            )
          }
          is ConditionNode.Group -> {
            ConditionGroupEditorCard(
              group = childNode,
              depth = depth + 1,
              maxDepth = maxDepth,
              maxChildren = maxChildren,
              availableVariables = availableVariables,
              canRemove = group.children.size > 1,
              onUpdateGroup = { updatedSub ->
                val updatedChildren = group.children.toMutableList()
                updatedChildren[childIndex] = updatedSub
                onUpdateGroup(group.copy(children = updatedChildren))
              },
              onRemoveGroup = {
                val updatedChildren = group.children.toMutableList()
                updatedChildren.removeAt(childIndex)
                onUpdateGroup(group.copy(children = updatedChildren))
              },
            )
          }
        }
      }

      val canAddMore = group.children.size < maxChildren &&
        (group.operator != LogicalOperator.NOT || group.children.isEmpty())
      if (canAddMore) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          AssistChip(
            onClick = {
              val newComp = defaultComparison(availableVariables.firstOrNull()?.name)
              onUpdateGroup(group.copy(children = group.children + newComp))
            },
            label = { Text(stringResource(R.string.condition_builder_add_comparison)) },
            leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("condition_add_comparison_d$depth"),
          )
          if (depth < maxDepth) {
            AssistChip(
              onClick = {
                val subGroup = ConditionNode.Group(
                  id = UUID.randomUUID().toString(),
                  operator = LogicalOperator.AND,
                  children = listOf(defaultComparison(availableVariables.firstOrNull()?.name)),
                )
                onUpdateGroup(group.copy(children = group.children + subGroup))
              },
              label = { Text(stringResource(R.string.condition_builder_add_subgroup)) },
              leadingIcon = { Icon(Icons.Rounded.AccountTree, contentDescription = null, modifier = Modifier.size(16.dp)) },
              modifier = Modifier.testTag("condition_add_subgroup_d$depth"),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ConditionComparisonCard(
  comparison: ConditionNode.Comparison,
  indexLabel: String,
  availableVariables: List<AvailableConditionVariableHint>,
  canRemove: Boolean,
  onUpdate: (ConditionNode.Comparison) -> Unit,
  onRemove: () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("condition_comparison_card_${comparison.id}"),
  ) {
    Column(
      modifier = Modifier.padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = "Comparison $indexLabel",
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.primary,
        )
        if (canRemove) {
          IconButton(
            onClick = onRemove,
            modifier = Modifier.minimumInteractiveComponentSize(),
          ) {
            Icon(
              imageVector = Icons.Rounded.Delete,
              contentDescription = "Remove comparison",
              tint = MaterialTheme.colorScheme.error,
              modifier = Modifier.size(18.dp),
            )
          }
        }
      }

      // Condition Type Selector (Live Runtime Conditions + Variables + Action Results)
      Text(
        text = stringResource(R.string.condition_type_label),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        val leftModes = listOf(
          ConditionOperandType.INTERNET_CONNECTION to stringResource(R.string.condition_type_internet),
          ConditionOperandType.ELEMENT_EXISTS to stringResource(R.string.condition_type_element_found),
          ConditionOperandType.IMAGE_AT_LOCATION to stringResource(R.string.condition_type_image_location),
          ConditionOperandType.ELEMENT_TEXT to stringResource(R.string.condition_type_element_text),
          ConditionOperandType.PAGE_URL to stringResource(R.string.condition_type_page_url),
          ConditionOperandType.PAGE_TEXT to stringResource(R.string.condition_type_page_text),
          ConditionOperandType.PAGE_TITLE to stringResource(R.string.condition_type_page_title),
          ConditionOperandType.ACTIVE_PROFILE_NUMBER to stringResource(R.string.condition_type_active_profile_number),
          ConditionOperandType.ACTIVE_PROFILE_NAME to stringResource(R.string.condition_type_active_profile_name),
          ConditionOperandType.NETWORK_TYPE to stringResource(R.string.condition_type_network),
          ConditionOperandType.VARIABLE_REFERENCE to "Variable / Path",
          ConditionOperandType.ARRAY_LENGTH to "Array Length",
          ConditionOperandType.ACTION_RESULT to "Action Result",
        )
        leftModes.forEach { (type, label) ->
          FilterChip(
            selected = comparison.left.operandType == type ||
              (type == ConditionOperandType.VARIABLE_REFERENCE &&
                comparison.left.operandType == ConditionOperandType.OBJECT_PATH),
            onClick = {
              val (updatedLeft, preferredOp, preferredRight) = buildDefaultForConditionType(
                type = type,
                existingLeft = comparison.left,
                availableVariables = availableVariables,
              )
              onUpdate(comparison.copy(left = updatedLeft, operator = preferredOp, right = preferredRight))
            },
            label = { Text(label) },
            modifier = Modifier.testTag("condition_type_chip_${type.name}"),
          )
        }
      }

      when (comparison.left.operandType) {
        ConditionOperandType.INTERNET_CONNECTION -> {
          InternetConditionInfoCard(isNetworkType = false)
        }
        ConditionOperandType.NETWORK_TYPE -> {
          InternetConditionInfoCard(isNetworkType = true)
        }
        ConditionOperandType.PAGE_URL,
        ConditionOperandType.PAGE_TITLE,
        ConditionOperandType.PAGE_TEXT,
        ConditionOperandType.ACTIVE_PROFILE_NUMBER,
        ConditionOperandType.ACTIVE_PROFILE_NAME,
        -> {
          LivePageStateInfoCard(operandType = comparison.left.operandType)
        }
        ConditionOperandType.ELEMENT_EXISTS,
        ConditionOperandType.ELEMENT_TEXT,
        -> {
          LiveElementOperandControls(
            operand = comparison.left,
            onChange = { updatedLeft -> onUpdate(comparison.copy(left = updatedLeft)) },
          )
        }
        ConditionOperandType.IMAGE_AT_LOCATION -> {
          ImageAtLocationOperandControls(
            operand = comparison.left,
            onChange = { updatedLeft -> onUpdate(comparison.copy(left = updatedLeft)) },
          )
        }
        ConditionOperandType.ACTION_RESULT -> {
          ActionResultOperandControls(
            operand = comparison.left,
            onChange = { updatedLeft ->
              val allowedOps = ConditionOperator.operatorsForType(updatedLeft.staticValueType())
              val safeOp = if (comparison.operator in allowedOps) comparison.operator else allowedOps.first()
              val updatedRight = adjustRightForOperator(safeOp, comparison.right, updatedLeft.staticValueType())
              onUpdate(comparison.copy(left = updatedLeft, operator = safeOp, right = updatedRight))
            },
          )
        }
        else -> {
          OutlinedTextField(
            value = comparison.left.variablePath.orEmpty(),
            onValueChange = { path ->
              val matchedHint = availableVariables.firstOrNull { it.name == path.trim() }
              val updatedLeft = comparison.left.copy(
                variablePath = path,
                expectedValueType = if (comparison.left.operandType == ConditionOperandType.ARRAY_LENGTH) {
                  ConditionValueType.NUMBER
                } else {
                  matchedHint?.valueType
                },
              )
              onUpdate(comparison.copy(left = updatedLeft))
            },
            label = { Text("Variable or Path (e.g. status, user.name, items[0])") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("condition_left_path_input"),
          )
          if (availableVariables.isNotEmpty()) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              availableVariables.forEach { hint ->
                AssistChip(
                  onClick = {
                    val expectedType = if (comparison.left.operandType == ConditionOperandType.ARRAY_LENGTH) {
                      ConditionValueType.NUMBER
                    } else {
                      hint.valueType
                    }
                    val updatedLeft = comparison.left.copy(
                      variablePath = hint.name,
                      expectedValueType = expectedType,
                    )
                    val allowedOps = ConditionOperator.operatorsForType(updatedLeft.staticValueType())
                    val safeOp = if (comparison.operator in allowedOps) comparison.operator else allowedOps.first()
                    val updatedRight = adjustRightForOperator(safeOp, comparison.right, updatedLeft.staticValueType())
                    onUpdate(comparison.copy(left = updatedLeft, operator = safeOp, right = updatedRight))
                  },
                  label = {
                    val typeText = hint.valueType?.displayName ?: hint.scopeLabel
                    Text("${hint.name} ($typeText)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                  },
                )
              }
            }
          }
        }
      }

      // Operator Picker
      Text("Operator", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      val compatibleOps = remember(comparison.left) {
        when (comparison.left.operandType) {
          ConditionOperandType.INTERNET_CONNECTION,
          ConditionOperandType.ELEMENT_EXISTS,
          ConditionOperandType.IMAGE_AT_LOCATION,
          -> listOf(ConditionOperator.IS_TRUE, ConditionOperator.IS_FALSE)
          else -> ConditionOperator.operatorsForType(comparison.left.staticValueType())
        }
      }
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        compatibleOps.forEach { op ->
          val chipText = friendlyOperatorLabel(comparison.left.operandType, op)
          FilterChip(
            selected = comparison.operator == op,
            onClick = {
              val adjustedRight = adjustRightForOperator(op, comparison.right, comparison.left.staticValueType())
              onUpdate(comparison.copy(operator = op, right = adjustedRight))
            },
            label = { Text(chipText) },
            modifier = Modifier.testTag("condition_op_${op.name}"),
          )
        }
      }

      // Right Operand (if required)
      if (comparison.operator.requiresRightOperand) {
        val right = comparison.right ?: defaultRightOperand(
          comparison.operator.expectedRightType(comparison.left.staticValueType())
        )
        Text("Compare Against", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          val isRightVariable = right.operandType == ConditionOperandType.VARIABLE_REFERENCE ||
            right.operandType == ConditionOperandType.OBJECT_PATH
          FilterChip(
            selected = !isRightVariable,
            onClick = {
              val expected = comparison.operator.expectedRightType(comparison.left.staticValueType())
              onUpdate(comparison.copy(right = defaultRightOperand(expected)))
            },
            label = { Text("Typed Literal") },
          )
          FilterChip(
            selected = isRightVariable,
            onClick = {
              onUpdate(
                comparison.copy(
                  right = ConditionOperand(
                    operandType = ConditionOperandType.VARIABLE_REFERENCE,
                    variablePath = availableVariables.firstOrNull()?.name.orEmpty(),
                  )
                )
              )
            },
            label = { Text("Variable / Path") },
          )
        }

        if (right.operandType == ConditionOperandType.VARIABLE_REFERENCE ||
          right.operandType == ConditionOperandType.OBJECT_PATH
        ) {
          OutlinedTextField(
            value = right.variablePath.orEmpty(),
            onValueChange = { path ->
              val hint = availableVariables.firstOrNull { it.name == path.trim() }
              onUpdate(
                comparison.copy(
                  right = right.copy(variablePath = path, expectedValueType = hint?.valueType)
                )
              )
            },
            label = { Text("Target Variable Path") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("condition_right_path_input"),
          )
        } else {
          LiteralRightOperandControls(
            operand = right,
            onChange = { updatedRight -> onUpdate(comparison.copy(right = updatedRight)) },
          )
          if (comparison.left.operandType == ConditionOperandType.NETWORK_TYPE) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              listOf("WIFI", "CELLULAR", "ETHERNET", "VPN", "OFFLINE").forEach { net ->
                AssistChip(
                  onClick = {
                    onUpdate(
                      comparison.copy(
                        right = ConditionOperand(
                          operandType = ConditionOperandType.LITERAL_STRING,
                          literalValue = net,
                          expectedValueType = ConditionValueType.STRING,
                        )
                      )
                    )
                  },
                  label = { Text(net) },
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ActionResultOperandControls(
  operand: ConditionOperand,
  onChange: (ConditionOperand) -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      ActionResultSelectorMode.entries.forEach { mode ->
        FilterChip(
          selected = operand.actionResultMode == mode,
          onClick = {
            onChange(
              operand.copy(
                actionResultMode = mode,
                actionSequenceNumber = if (mode == ActionResultSelectorMode.BY_SEQUENCE_NUMBER) {
                  operand.actionSequenceNumber ?: 1
                } else null,
              )
            )
          },
          label = { Text(mode.displayName) },
        )
      }
    }
    if (operand.actionResultMode == ActionResultSelectorMode.BY_SEQUENCE_NUMBER) {
      OutlinedTextField(
        value = operand.actionSequenceNumber?.toString().orEmpty(),
        onValueChange = { txt ->
          val num = txt.filter(Char::isDigit).toIntOrNull()
          onChange(operand.copy(actionSequenceNumber = num))
        },
        label = { Text("Step Number (e.g. 2)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
      )
    }
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      ActionResultField.entries.forEach { field ->
        FilterChip(
          selected = operand.actionResultField == field,
          onClick = { onChange(operand.copy(actionResultField = field)) },
          label = { Text(field.displayName) },
        )
      }
    }
  }
}

@Composable
private fun LiteralRightOperandControls(
  operand: ConditionOperand,
  onChange: (ConditionOperand) -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    val selectedTag = when (operand.operandType) {
      ConditionOperandType.LITERAL_NUMBER -> "NUMBER"
      ConditionOperandType.LITERAL_BOOLEAN -> "BOOLEAN"
      ConditionOperandType.LITERAL_NULL -> "NULL"
      ConditionOperandType.LITERAL_STRING -> when (operand.expectedValueType) {
        ConditionValueType.DATE -> "DATE"
        ConditionValueType.DATETIME -> "DATETIME"
        else -> "STRING"
      }
      else -> "STRING"
    }

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      val types = listOf(
        "STRING" to "Text",
        "NUMBER" to "Number",
        "BOOLEAN" to "Boolean",
        "DATE" to "Date",
        "DATETIME" to "DateTime",
        "NULL" to "Null",
      )
      types.forEach { (key, label) ->
        FilterChip(
          selected = selectedTag == key,
          onClick = {
            val next = when (key) {
              "NUMBER" -> ConditionOperand(ConditionOperandType.LITERAL_NUMBER, literalValue = "0", expectedValueType = ConditionValueType.NUMBER)
              "BOOLEAN" -> ConditionOperand(ConditionOperandType.LITERAL_BOOLEAN, literalValue = "true", expectedValueType = ConditionValueType.BOOLEAN)
              "NULL" -> ConditionOperand(ConditionOperandType.LITERAL_NULL, expectedValueType = ConditionValueType.NULL)
              "DATE" -> ConditionOperand(ConditionOperandType.LITERAL_STRING, literalValue = "2026-01-01", expectedValueType = ConditionValueType.DATE)
              "DATETIME" -> ConditionOperand(ConditionOperandType.LITERAL_STRING, literalValue = "2026-01-01T12:00:00Z", expectedValueType = ConditionValueType.DATETIME)
              else -> ConditionOperand(ConditionOperandType.LITERAL_STRING, literalValue = "", expectedValueType = ConditionValueType.STRING)
            }
            onChange(next)
          },
          label = { Text(label) },
        )
      }
    }

    when (selectedTag) {
      "BOOLEAN" -> {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          listOf("true", "false").forEach { boolVal ->
            FilterChip(
              selected = operand.literalValue == boolVal,
              onClick = { onChange(operand.copy(literalValue = boolVal)) },
              label = { Text(boolVal) },
            )
          }
        }
      }
      "NULL" -> {
        Surface(
          shape = RoundedCornerShape(6.dp),
          color = MaterialTheme.colorScheme.surfaceContainer,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = "Literal NULL value",
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            modifier = Modifier.padding(10.dp),
          )
        }
      }
      else -> {
        val hintLabel = when (selectedTag) {
          "NUMBER" -> "Numeric Value (e.g. 100 or 19.99)"
          "DATE" -> "ISO Date (YYYY-MM-DD)"
          "DATETIME" -> "ISO DateTime (YYYY-MM-DDTHH:MM:SSZ)"
          else -> "Text Value"
        }
        OutlinedTextField(
          value = operand.literalValue.orEmpty(),
          onValueChange = { onChange(operand.copy(literalValue = it)) },
          label = { Text(hintLabel) },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("condition_right_literal_input"),
        )
      }
    }
  }
}

private fun defaultConditionDefinition(firstVariableName: String?): ConditionDefinition =
  ConditionDefinition(
    schemaVersion = ConditionDefinition.CURRENT_SCHEMA_VERSION,
    root = ConditionNode.Group(
      id = UUID.randomUUID().toString(),
      operator = LogicalOperator.AND,
      children = listOf(defaultComparison(firstVariableName)),
    ),
    errorPolicy = ConditionErrorPolicy.FAIL_EXECUTION,
  )

private fun defaultComparison(firstVariableName: String?): ConditionNode.Comparison {
  val cleanVar = firstVariableName?.takeIf { it.isNotBlank() }
  if (cleanVar != null) {
    return ConditionNode.Comparison(
      id = UUID.randomUUID().toString(),
      left = ConditionOperand(
        operandType = ConditionOperandType.VARIABLE_REFERENCE,
        variablePath = cleanVar,
      ),
      operator = ConditionOperator.LESS_THAN,
      right = ConditionOperand(
        operandType = ConditionOperandType.LITERAL_NUMBER,
        literalValue = "100",
        expectedValueType = ConditionValueType.NUMBER,
      ),
    )
  }
  return ConditionNode.Comparison(
    id = UUID.randomUUID().toString(),
    left = ConditionOperand(
      operandType = ConditionOperandType.INTERNET_CONNECTION,
      expectedValueType = ConditionValueType.BOOLEAN,
    ),
    operator = ConditionOperator.IS_TRUE,
    right = null,
  )
}

private fun friendlyOperatorLabel(
  operandType: ConditionOperandType,
  op: ConditionOperator,
): String = when (operandType) {
  ConditionOperandType.INTERNET_CONNECTION -> when (op) {
    ConditionOperator.IS_TRUE -> "Is Connected"
    ConditionOperator.IS_FALSE -> "Is Offline"
    else -> "${op.displayName} (${op.symbol})"
  }
  ConditionOperandType.ELEMENT_EXISTS -> when (op) {
    ConditionOperator.IS_TRUE -> "Is Found"
    ConditionOperator.IS_FALSE -> "Not Found"
    else -> "${op.displayName} (${op.symbol})"
  }
  ConditionOperandType.IMAGE_AT_LOCATION -> when (op) {
    ConditionOperator.IS_TRUE -> "Is Detected"
    ConditionOperator.IS_FALSE -> "Not Detected"
    else -> "${op.displayName} (${op.symbol})"
  }
  else -> "${op.displayName} (${op.symbol})"
}

private fun buildDefaultForConditionType(
  type: ConditionOperandType,
  existingLeft: ConditionOperand,
  availableVariables: List<AvailableConditionVariableHint>,
): Triple<ConditionOperand, ConditionOperator, ConditionOperand?> = when (type) {
  ConditionOperandType.INTERNET_CONNECTION -> Triple(
    ConditionOperand(
      operandType = ConditionOperandType.INTERNET_CONNECTION,
      expectedValueType = ConditionValueType.BOOLEAN,
    ),
    ConditionOperator.IS_TRUE,
    null,
  )
  ConditionOperandType.NETWORK_TYPE -> Triple(
    ConditionOperand(
      operandType = ConditionOperandType.NETWORK_TYPE,
      expectedValueType = ConditionValueType.STRING,
    ),
    ConditionOperator.EQUALS_IGNORE_CASE,
    ConditionOperand(
      operandType = ConditionOperandType.LITERAL_STRING,
      literalValue = "WIFI",
      expectedValueType = ConditionValueType.STRING,
    ),
  )
  ConditionOperandType.ELEMENT_EXISTS -> Triple(
    ConditionOperand(
      operandType = ConditionOperandType.ELEMENT_EXISTS,
      elementSelector = existingLeft.elementSelector.orEmpty(),
      elementSelectorType = existingLeft.elementSelectorType,
      requireElementVisible = existingLeft.requireElementVisible,
      expectedValueType = ConditionValueType.BOOLEAN,
    ),
    ConditionOperator.IS_TRUE,
    null,
  )
  ConditionOperandType.ELEMENT_TEXT -> Triple(
    ConditionOperand(
      operandType = ConditionOperandType.ELEMENT_TEXT,
      elementSelector = existingLeft.elementSelector.orEmpty(),
      elementSelectorType = existingLeft.elementSelectorType,
      requireElementVisible = existingLeft.requireElementVisible,
      expectedValueType = ConditionValueType.STRING,
    ),
    ConditionOperator.CONTAINS,
    ConditionOperand(
      operandType = ConditionOperandType.LITERAL_STRING,
      literalValue = "",
      expectedValueType = ConditionValueType.STRING,
    ),
  )
  ConditionOperandType.IMAGE_AT_LOCATION -> Triple(
    ConditionOperand(
      operandType = ConditionOperandType.IMAGE_AT_LOCATION,
      regionX = existingLeft.regionX ?: 0.20f,
      regionY = existingLeft.regionY ?: 0.25f,
      regionWidth = existingLeft.regionWidth ?: 0.60f,
      regionHeight = existingLeft.regionHeight ?: 0.50f,
      imageDetectionMode = existingLeft.imageDetectionMode,
      expectedVisualText = existingLeft.expectedVisualText,
      referenceImageUri = existingLeft.referenceImageUri,
      minMatchConfidence = existingLeft.minMatchConfidence,
      expectedValueType = ConditionValueType.BOOLEAN,
    ),
    ConditionOperator.IS_TRUE,
    null,
  )
  ConditionOperandType.PAGE_URL -> Triple(
    ConditionOperand(
      operandType = ConditionOperandType.PAGE_URL,
      expectedValueType = ConditionValueType.STRING,
    ),
    ConditionOperator.CONTAINS,
    ConditionOperand(
      operandType = ConditionOperandType.LITERAL_STRING,
      literalValue = "",
      expectedValueType = ConditionValueType.STRING,
    ),
  )
  ConditionOperandType.PAGE_TITLE -> Triple(
    ConditionOperand(
      operandType = ConditionOperandType.PAGE_TITLE,
      expectedValueType = ConditionValueType.STRING,
    ),
    ConditionOperator.CONTAINS,
    ConditionOperand(
      operandType = ConditionOperandType.LITERAL_STRING,
      literalValue = "",
      expectedValueType = ConditionValueType.STRING,
    ),
  )
  ConditionOperandType.PAGE_TEXT -> Triple(
    ConditionOperand(
      operandType = ConditionOperandType.PAGE_TEXT,
      expectedValueType = ConditionValueType.STRING,
    ),
    ConditionOperator.CONTAINS,
    ConditionOperand(
      operandType = ConditionOperandType.LITERAL_STRING,
      literalValue = "",
      expectedValueType = ConditionValueType.STRING,
    ),
  )
  ConditionOperandType.ACTIVE_PROFILE_NUMBER -> Triple(
    ConditionOperand(
      operandType = ConditionOperandType.ACTIVE_PROFILE_NUMBER,
      expectedValueType = ConditionValueType.NUMBER,
    ),
    ConditionOperator.EQUALS,
    ConditionOperand(
      operandType = ConditionOperandType.LITERAL_NUMBER,
      literalValue = "1",
      expectedValueType = ConditionValueType.NUMBER,
    ),
  )
  ConditionOperandType.ACTIVE_PROFILE_NAME -> Triple(
    ConditionOperand(
      operandType = ConditionOperandType.ACTIVE_PROFILE_NAME,
      expectedValueType = ConditionValueType.STRING,
    ),
    ConditionOperator.EQUALS_IGNORE_CASE,
    ConditionOperand(
      operandType = ConditionOperandType.LITERAL_STRING,
      literalValue = "Default",
      expectedValueType = ConditionValueType.STRING,
    ),
  )
  ConditionOperandType.ACTION_RESULT -> Triple(
    ConditionOperand(
      operandType = ConditionOperandType.ACTION_RESULT,
      actionResultMode = ActionResultSelectorMode.LATEST_COMPLETED,
      actionResultField = ActionResultField.STATUS,
    ),
    ConditionOperator.EQUALS,
    ConditionOperand(
      operandType = ConditionOperandType.LITERAL_STRING,
      literalValue = "SUCCEEDED",
      expectedValueType = ConditionValueType.STRING,
    ),
  )
  ConditionOperandType.ARRAY_LENGTH -> Triple(
    ConditionOperand(
      operandType = ConditionOperandType.ARRAY_LENGTH,
      variablePath = existingLeft.variablePath ?: availableVariables.firstOrNull()?.name.orEmpty(),
      expectedValueType = ConditionValueType.NUMBER,
    ),
    ConditionOperator.GREATER_THAN,
    ConditionOperand(
      operandType = ConditionOperandType.LITERAL_NUMBER,
      literalValue = "0",
      expectedValueType = ConditionValueType.NUMBER,
    ),
  )
  else -> {
    val firstVar = availableVariables.firstOrNull()
    val operand = ConditionOperand(
      operandType = ConditionOperandType.VARIABLE_REFERENCE,
      variablePath = existingLeft.variablePath?.takeIf { it.isNotBlank() } ?: firstVar?.name.orEmpty(),
      expectedValueType = firstVar?.valueType,
    )
    val allowedOps = ConditionOperator.operatorsForType(operand.staticValueType())
    val op = allowedOps.first()
    Triple(operand, op, adjustRightForOperator(op, null, operand.staticValueType()))
  }
}

private fun adjustRightForOperator(
  operator: ConditionOperator,
  existingRight: ConditionOperand?,
  leftStaticType: ConditionValueType?,
): ConditionOperand? {
  if (!operator.requiresRightOperand) return null
  val expected = operator.expectedRightType(leftStaticType)
  if (existingRight == null) return defaultRightOperand(expected)
  if (expected == null || existingRight.operandType == ConditionOperandType.VARIABLE_REFERENCE ||
    existingRight.operandType == ConditionOperandType.OBJECT_PATH
  ) {
    return existingRight
  }
  return if (existingRight.staticValueType() == expected) existingRight else defaultRightOperand(expected)
}

private fun defaultRightOperand(expectedType: ConditionValueType?): ConditionOperand = when (expectedType) {
  ConditionValueType.NUMBER -> ConditionOperand(
    operandType = ConditionOperandType.LITERAL_NUMBER,
    literalValue = "0",
    expectedValueType = ConditionValueType.NUMBER,
  )
  ConditionValueType.BOOLEAN -> ConditionOperand(
    operandType = ConditionOperandType.LITERAL_BOOLEAN,
    literalValue = "true",
    expectedValueType = ConditionValueType.BOOLEAN,
  )
  ConditionValueType.DATE -> ConditionOperand(
    operandType = ConditionOperandType.LITERAL_STRING,
    literalValue = "2026-01-01",
    expectedValueType = ConditionValueType.DATE,
  )
  ConditionValueType.DATETIME -> ConditionOperand(
    operandType = ConditionOperandType.LITERAL_STRING,
    literalValue = "2026-01-01T00:00:00Z",
    expectedValueType = ConditionValueType.DATETIME,
  )
  ConditionValueType.NULL -> ConditionOperand(
    operandType = ConditionOperandType.LITERAL_NULL,
    expectedValueType = ConditionValueType.NULL,
  )
  else -> ConditionOperand(
    operandType = ConditionOperandType.LITERAL_STRING,
    literalValue = "",
    expectedValueType = ConditionValueType.STRING,
  )
}
