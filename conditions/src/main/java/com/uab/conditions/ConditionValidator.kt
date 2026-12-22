package com.uab.conditions

import com.uab.extraction.ExtractionSanitizer
import com.uab.extraction.VariableResolver
import com.uab.extraction.VariableResult

data class ConditionValidationIssue(
  val errorCode: ConditionErrorCode,
  val message: String,
  val nodeId: String? = null,
)

data class ConditionValidationResult(
  val issues: List<ConditionValidationIssue> = emptyList(),
) {
  val isValid: Boolean get() = issues.isEmpty()
}

/**
 * Validates condition ASTs before saving or execution:
 * - Nesting depth <= maxNestingDepth (16)
 * - Group size <= maxConditionsPerGroup (24), non-empty groups, NOT requires exactly 1 child
 * - Variable path length <= 256 & strict syntax via VariableResolver.parsePath
 * - Sensitive path/value rejection
 * - Literal & operator-operand compatibility checks
 */
object ConditionValidator {

  fun validate(
    definition: ConditionDefinition,
    limits: ConditionEvaluationLimits = ConditionEvaluationLimits(),
  ): ConditionValidationResult {
    val issues = mutableListOf<ConditionValidationIssue>()
    if (definition.schemaVersion <= 0 || definition.schemaVersion > ConditionDefinition.CURRENT_SCHEMA_VERSION) {
      issues.add(
        ConditionValidationIssue(
          errorCode = ConditionErrorCode.INVALID_CONDITION_DEFINITION,
          message = "Unsupported condition schema version ${definition.schemaVersion}.",
        )
      )
    }

    var totalNodes = 0
    fun visit(node: ConditionNode, depth: Int) {
      totalNodes++
      if (totalNodes > limits.maxTotalNodesPerCondition) {
        if (issues.none { it.errorCode == ConditionErrorCode.GROUP_SIZE_LIMIT_EXCEEDED }) {
          issues.add(
            ConditionValidationIssue(
              errorCode = ConditionErrorCode.GROUP_SIZE_LIMIT_EXCEEDED,
              message = "Condition exceeds maximum node budget (${limits.maxTotalNodesPerCondition}).",
              nodeId = node.id,
            )
          )
        }
        return
      }
      if (depth > limits.maxNestingDepth) {
        issues.add(
          ConditionValidationIssue(
            errorCode = ConditionErrorCode.DEPTH_LIMIT_EXCEEDED,
            message = "Condition expression depth $depth exceeds maximum limit (${limits.maxNestingDepth}).",
            nodeId = node.id,
          )
        )
        return
      }

      when (node) {
        is ConditionNode.Group -> {
          if (node.children.isEmpty()) {
            issues.add(
              ConditionValidationIssue(
                errorCode = ConditionErrorCode.INVALID_CONDITION_DEFINITION,
                message = "Condition group cannot be empty.",
                nodeId = node.id,
              )
            )
            return
          }
          if (node.operator == LogicalOperator.NOT && node.children.size != 1) {
            issues.add(
              ConditionValidationIssue(
                errorCode = ConditionErrorCode.INVALID_CONDITION_DEFINITION,
                message = "NOT group must contain exactly 1 child condition.",
                nodeId = node.id,
              )
            )
          }
          if (node.children.size > limits.maxConditionsPerGroup) {
            issues.add(
              ConditionValidationIssue(
                errorCode = ConditionErrorCode.GROUP_SIZE_LIMIT_EXCEEDED,
                message = "Condition group has ${node.children.size} items, exceeding max (${limits.maxConditionsPerGroup}).",
                nodeId = node.id,
              )
            )
            return
          }
          node.children.forEach { child -> visit(child, depth + 1) }
        }

        is ConditionNode.Comparison -> {
          validateComparison(node, limits, issues)
        }
      }
    }

    visit(definition.root, depth = 1)
    return ConditionValidationResult(issues = issues)
  }

  private fun validateComparison(
    node: ConditionNode.Comparison,
    limits: ConditionEvaluationLimits,
    issues: MutableList<ConditionValidationIssue>,
  ) {
    validateOperand(node.left, limits, node.id, isRight = false, issues = issues)

    val leftStaticType = node.left.staticValueType()
    if (leftStaticType != null && leftStaticType !in node.operator.compatibleLeftTypes()) {
      issues.add(
        ConditionValidationIssue(
          errorCode = ConditionErrorCode.TYPE_MISMATCH,
          message = "Operator ${node.operator.displayName} is incompatible with ${leftStaticType.displayName}.",
          nodeId = node.id,
        )
      )
    }

    if (node.operator.requiresRightOperand) {
      val right = node.right
      if (right == null) {
        issues.add(
          ConditionValidationIssue(
            errorCode = ConditionErrorCode.INVALID_OPERATOR,
            message = "Operator ${node.operator.displayName} requires a comparison target value.",
            nodeId = node.id,
          )
        )
        return
      }
      validateOperand(right, limits, node.id, isRight = true, issues = issues)
      val expectedRight = node.operator.expectedRightType(leftStaticType)
      val rightStaticType = right.staticValueType()
      if (expectedRight != null && rightStaticType != null && expectedRight != rightStaticType &&
        !(node.operator in setOf(ConditionOperator.EQUALS, ConditionOperator.NOT_EQUALS) &&
          (leftStaticType == ConditionValueType.NULL || rightStaticType == ConditionValueType.NULL))
      ) {
        issues.add(
          ConditionValidationIssue(
            errorCode = ConditionErrorCode.TYPE_MISMATCH,
            message = "Right operand type (${rightStaticType.displayName}) does not match expected ${expectedRight.displayName}.",
            nodeId = node.id,
          )
        )
      }
    }
  }

  private fun validateOperand(
    operand: ConditionOperand,
    limits: ConditionEvaluationLimits,
    nodeId: String,
    isRight: Boolean,
    issues: MutableList<ConditionValidationIssue>,
  ) {
    when (operand.operandType) {
      ConditionOperandType.VARIABLE_REFERENCE,
      ConditionOperandType.OBJECT_PATH,
      ConditionOperandType.ARRAY_LENGTH,
      -> {
        val rawPath = operand.variablePath?.trim().orEmpty()
        if (rawPath.isEmpty()) {
          issues.add(
            ConditionValidationIssue(
              errorCode = ConditionErrorCode.INVALID_VARIABLE_PATH,
              message = "Variable path cannot be empty.",
              nodeId = nodeId,
            )
          )
          return
        }
        if (rawPath.length > limits.maxVariablePathLength) {
          issues.add(
            ConditionValidationIssue(
              errorCode = ConditionErrorCode.PATH_LENGTH_EXCEEDED,
              message = "Variable path exceeds ${limits.maxVariablePathLength} character limit.",
              nodeId = nodeId,
            )
          )
          return
        }
        val parsed = VariableResolver.parsePath(rawPath)
        if (parsed is VariableResult.Failure) {
          issues.add(
            ConditionValidationIssue(
              errorCode = ConditionErrorCode.INVALID_VARIABLE_PATH,
              message = parsed.message,
              nodeId = nodeId,
            )
          )
          return
        }
        val sensitiveErr = ConditionOperandResolver.checkPathSafety(rawPath)
        if (sensitiveErr != null) {
          issues.add(
            ConditionValidationIssue(
              errorCode = sensitiveErr.errorCode,
              message = sensitiveErr.message,
              nodeId = nodeId,
            )
          )
        }
      }

      ConditionOperandType.LITERAL_NUMBER -> {
        val parsed = ConditionTypeResolver.parseNumber(operand.literalValue.orEmpty())
        if (parsed is TypeResolutionResult.Failure) {
          issues.add(ConditionValidationIssue(parsed.errorCode, parsed.message, nodeId))
        }
      }

      ConditionOperandType.LITERAL_BOOLEAN -> {
        val parsed = ConditionTypeResolver.parseBooleanLiteral(operand.literalValue.orEmpty())
        if (parsed is TypeResolutionResult.Failure) {
          issues.add(ConditionValidationIssue(parsed.errorCode, parsed.message, nodeId))
        }
      }

      ConditionOperandType.LITERAL_STRING -> {
        val raw = operand.literalValue.orEmpty()
        val safety = ExtractionSanitizer.checkValueSafety(raw, variableOrFieldName = null)
        if (safety.isSensitive) {
          issues.add(
            ConditionValidationIssue(
              ConditionErrorCode.SENSITIVE_DATA_BLOCKED,
              safety.reason ?: "Sensitive value blocked in condition literal.",
              nodeId,
            )
          )
        }
        when (operand.expectedValueType) {
          ConditionValueType.DATE -> {
            val d = ConditionTypeResolver.parseIsoDate(raw)
            if (d is TypeResolutionResult.Failure) {
              issues.add(ConditionValidationIssue(d.errorCode, d.message, nodeId))
            }
          }
          ConditionValueType.DATETIME -> {
            val dt = ConditionTypeResolver.parseIsoDateTime(raw)
            if (dt is TypeResolutionResult.Failure) {
              issues.add(ConditionValidationIssue(dt.errorCode, dt.message, nodeId))
            }
          }
          else -> Unit
        }
      }

      ConditionOperandType.LITERAL_NULL -> Unit

      ConditionOperandType.ACTION_RESULT -> {
        if (operand.actionResultField == null) {
          issues.add(
            ConditionValidationIssue(
              ConditionErrorCode.INVALID_CONDITION_DEFINITION,
              "Previous action result field must be selected.",
              nodeId,
            )
          )
        }
        if (operand.actionResultMode == ActionResultSelectorMode.BY_SEQUENCE_NUMBER) {
          val seq = operand.actionSequenceNumber
          if (seq == null || seq < 1) {
            issues.add(
              ConditionValidationIssue(
                ConditionErrorCode.INVALID_CONDITION_DEFINITION,
                "Target step sequence number must be >= 1.",
                nodeId,
              )
            )
          }
        }
        if (isRight && operand.actionResultField == null) {
          issues.add(
            ConditionValidationIssue(
              ConditionErrorCode.INVALID_CONDITION_DEFINITION,
              "Action result field is missing.",
              nodeId,
            )
          )
        }
      }

      ConditionOperandType.INTERNET_CONNECTION,
      ConditionOperandType.NETWORK_TYPE,
      ConditionOperandType.PAGE_URL,
      ConditionOperandType.PAGE_TITLE,
      ConditionOperandType.PAGE_TEXT,
      ConditionOperandType.ACTIVE_PROFILE_NUMBER,
      ConditionOperandType.ACTIVE_PROFILE_NAME,
      -> Unit

      ConditionOperandType.ELEMENT_EXISTS,
      ConditionOperandType.ELEMENT_TEXT,
      -> {
        val sel = operand.elementSelector?.trim().orEmpty()
        if (sel.isEmpty()) {
          issues.add(
            ConditionValidationIssue(
              ConditionErrorCode.INVALID_CONDITION_DEFINITION,
              "Element selector or text cannot be empty.",
              nodeId,
            )
          )
        } else if (sel.length > 512) {
          issues.add(
            ConditionValidationIssue(
              ConditionErrorCode.PATH_LENGTH_EXCEEDED,
              "Element selector exceeds 512 character limit.",
              nodeId,
            )
          )
        }
      }

      ConditionOperandType.IMAGE_AT_LOCATION -> {
        val rx = operand.regionX
        val ry = operand.regionY
        val rw = operand.regionWidth
        val rh = operand.regionHeight
        if (rx != null && (rx < 0f || rx > 1f)) {
          issues.add(
            ConditionValidationIssue(
              ConditionErrorCode.INVALID_CONDITION_DEFINITION,
              "Region X must be between 0% and 100%.",
              nodeId,
            )
          )
        }
        if (ry != null && (ry < 0f || ry > 1f)) {
          issues.add(
            ConditionValidationIssue(
              ConditionErrorCode.INVALID_CONDITION_DEFINITION,
              "Region Y must be between 0% and 100%.",
              nodeId,
            )
          )
        }
        if (rw != null && (rw <= 0f || rw > 1f)) {
          issues.add(
            ConditionValidationIssue(
              ConditionErrorCode.INVALID_CONDITION_DEFINITION,
              "Region width must be between 1% and 100%.",
              nodeId,
            )
          )
        }
        if (rh != null && (rh <= 0f || rh > 1f)) {
          issues.add(
            ConditionValidationIssue(
              ConditionErrorCode.INVALID_CONDITION_DEFINITION,
              "Region height must be between 1% and 100%.",
              nodeId,
            )
          )
        }
        if (operand.imageDetectionMode == ImageLocationDetectionMode.TEXT_IN_REGION &&
          operand.expectedVisualText.isNullOrBlank()
        ) {
          issues.add(
            ConditionValidationIssue(
              ConditionErrorCode.INVALID_CONDITION_DEFINITION,
              "Enter the expected text to detect inside the location region.",
              nodeId,
            )
          )
        }
        if (operand.imageDetectionMode == ImageLocationDetectionMode.REFERENCE_IMAGE &&
          operand.referenceImageUri.isNullOrBlank()
        ) {
          issues.add(
            ConditionValidationIssue(
              ConditionErrorCode.INVALID_CONDITION_DEFINITION,
              "Select a reference image to match at the target location.",
              nodeId,
            )
          )
        }
      }
    }
  }
}
