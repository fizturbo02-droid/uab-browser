package com.uab.conditions

import com.uab.core.AppResult
import com.uab.core.UabError
import com.uab.extraction.ExtractionSanitizer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Versioned strict JSON parser and readable summary formatter for ConditionDefinition ASTs.
 */
object ConditionExpressionParser {
  private val json = Json {
    ignoreUnknownKeys = false
    encodeDefaults = true
    isLenient = false
    classDiscriminator = "kind"
  }

  fun serializeDefinition(definition: ConditionDefinition): String {
    val summary = formatSummary(definition.root)
    val sanitizedSummary = ExtractionSanitizer.sanitizeDiagnosticMessage(summary).take(220)
    return json.encodeToString(
      definition.copy(
        schemaVersion = ConditionDefinition.CURRENT_SCHEMA_VERSION,
        summary = sanitizedSummary,
      )
    )
  }

  fun deserializeDefinition(rawJson: String): AppResult<ConditionDefinition> {
    if (rawJson.isBlank()) {
      return AppResult.Failure(UabError.Validation("Condition expression JSON cannot be empty."))
    }
    return runCatching {
      val parsed = json.decodeFromString<ConditionDefinition>(rawJson)
      if (parsed.schemaVersion <= 0 || parsed.schemaVersion > ConditionDefinition.CURRENT_SCHEMA_VERSION) {
        return AppResult.Failure(
          UabError.Validation("Unsupported condition schema version: ${parsed.schemaVersion}")
        )
      }
      AppResult.Success(parsed)
    }.getOrElse { err ->
      AppResult.Failure(UabError.Validation("Malformed condition expression JSON: ${err.message}"))
    }
  }

  fun formatSummary(node: ConditionNode): String = when (node) {
    is ConditionNode.Comparison -> {
      formatComparisonSummary(node)
    }
    is ConditionNode.Group -> {
      if (node.children.isEmpty()) {
        "(empty)"
      } else if (node.operator == LogicalOperator.NOT) {
        "NOT (${formatSummary(node.children.first())})"
      } else if (node.children.size == 1) {
        formatSummary(node.children.first())
      } else {
        node.children.joinToString(" ${node.operator.name} ", prefix = "(", postfix = ")") {
          formatSummary(it)
        }
      }
    }
  }

  private fun formatComparisonSummary(node: ConditionNode.Comparison): String {
    val left = node.left
    if (left.operandType == ConditionOperandType.INTERNET_CONNECTION) {
      when (node.operator) {
        ConditionOperator.IS_TRUE -> return "Internet is connected"
        ConditionOperator.IS_FALSE -> return "Internet is offline"
        else -> Unit
      }
    }
    if (left.operandType == ConditionOperandType.ELEMENT_EXISTS) {
      val sel = left.elementSelector?.trim().orEmpty().ifBlank { "?" }.take(40)
      val visTag = if (left.requireElementVisible) "visible " else ""
      when (node.operator) {
        ConditionOperator.IS_TRUE -> return "Element ($visTag'$sel') is found"
        ConditionOperator.IS_FALSE -> return "Element ($visTag'$sel') is not found"
        else -> Unit
      }
    }
    if (left.operandType == ConditionOperandType.IMAGE_AT_LOCATION) {
      val desc = formatOperand(left)
      when (node.operator) {
        ConditionOperator.IS_TRUE -> return "$desc is detected"
        ConditionOperator.IS_FALSE -> return "$desc is not detected"
        else -> Unit
      }
    }
    val leftText = formatOperand(left)
    val rightText = if (node.operator.requiresRightOperand) {
      " " + formatOperand(node.right)
    } else {
      ""
    }
    return "$leftText ${node.operator.symbol}$rightText"
  }

  private fun formatOperand(operand: ConditionOperand?): String {
    if (operand == null) return "?"
    return when (operand.operandType) {
      ConditionOperandType.VARIABLE_REFERENCE,
      ConditionOperandType.OBJECT_PATH,
      -> operand.variablePath?.trim().orEmpty().ifBlank { "?" }
      ConditionOperandType.ARRAY_LENGTH ->
        "len(${operand.variablePath?.trim().orEmpty().ifBlank { "?" }})"
      ConditionOperandType.LITERAL_STRING -> "\"${operand.literalValue.orEmpty().take(40)}\""
      ConditionOperandType.LITERAL_NUMBER -> operand.literalValue.orEmpty()
      ConditionOperandType.LITERAL_BOOLEAN -> operand.literalValue.orEmpty()
      ConditionOperandType.LITERAL_NULL -> "null"
      ConditionOperandType.ACTION_RESULT -> {
        val step = if (operand.actionResultMode == ActionResultSelectorMode.LATEST_COMPLETED) {
          "lastStep"
        } else {
          "step#${operand.actionSequenceNumber ?: "?"}"
        }
        "$step.${operand.actionResultField?.name?.lowercase() ?: "status"}"
      }
      ConditionOperandType.INTERNET_CONNECTION -> "Internet"
      ConditionOperandType.NETWORK_TYPE -> "Network Type"
      ConditionOperandType.ELEMENT_EXISTS ->
        "Element '${operand.elementSelector?.trim().orEmpty().ifBlank { "?" }.take(40)}'"
      ConditionOperandType.ELEMENT_TEXT ->
        "Text of '${operand.elementSelector?.trim().orEmpty().ifBlank { "?" }.take(40)}'"
      ConditionOperandType.IMAGE_AT_LOCATION -> {
        val xPct = ((operand.regionX ?: 0f) * 100f).toInt().coerceIn(0, 100)
        val yPct = ((operand.regionY ?: 0f) * 100f).toInt().coerceIn(0, 100)
        val wPct = ((operand.regionWidth ?: 1f) * 100f).toInt().coerceIn(1, 100)
        val hPct = ((operand.regionHeight ?: 1f) * 100f).toInt().coerceIn(1, 100)
        val regionStr = "($xPct%, $yPct%, ${wPct}%×${hPct}%)"
        when (operand.imageDetectionMode) {
          ImageLocationDetectionMode.TEXT_IN_REGION -> {
            val txt = operand.expectedVisualText?.trim().orEmpty().take(28)
            "OCR \"$txt\" at $regionStr"
          }
          ImageLocationDetectionMode.REFERENCE_IMAGE -> "Reference image at $regionStr"
          ImageLocationDetectionMode.ANY_IMAGE_OR_VISUAL -> {
            val hint = operand.expectedVisualText?.trim()?.takeIf { it.isNotEmpty() }?.take(24)
            if (hint != null) "Image \"$hint\" at $regionStr" else "Image at $regionStr"
          }
        }
      }
      ConditionOperandType.PAGE_URL -> "Page URL"
      ConditionOperandType.PAGE_TITLE -> "Page Title"
      ConditionOperandType.PAGE_TEXT -> "Page Text"
      ConditionOperandType.ACTIVE_PROFILE_NUMBER -> "Active Profile #"
      ConditionOperandType.ACTIVE_PROFILE_NAME -> "Active Profile Name"
    }
  }
}
