package com.uab.conditions

import com.uab.extraction.ExtractionSanitizer
import com.uab.extraction.UabVariable
import com.uab.extraction.VariableErrorCode
import com.uab.extraction.VariableResolver
import com.uab.extraction.VariableResult
import kotlinx.serialization.json.JsonArray
import java.math.BigDecimal

sealed interface OperandResolutionResult {
  data class Present(val value: TypedConditionValue) : OperandResolutionResult
  data class Missing(
    val errorCode: ConditionErrorCode,
    val message: String,
  ) : OperandResolutionResult
  data class Error(
    val errorCode: ConditionErrorCode,
    val message: String,
  ) : OperandResolutionResult
}

/**
 * Resolves ConditionOperands via existing VariableResolver (zero duplicated path parser),
 * ExtractionSanitizer sensitive-data checks, and approved ActionResultSnapshot fields.
 */
object ConditionOperandResolver {

  private val blockedStorageKeywords = listOf(
    "document.cookie",
    "localstorage",
    "sessionstorage",
    "cookies",
    "cookie",
  )

  suspend fun resolveWithProbe(
    operand: ConditionOperand,
    variablesByName: Map<String, UabVariable>,
    actionResultsBySequence: Map<Int, ActionResultSnapshot>,
    latestActionResult: ActionResultSnapshot?,
    limits: ConditionEvaluationLimits = ConditionEvaluationLimits(),
    overrideExpectedTypeHint: ConditionValueType? = null,
    liveProbe: LiveConditionProbe? = null,
  ): OperandResolutionResult {
    if (!operand.operandType.isLiveRuntimeCondition()) {
      return resolve(
        operand = operand,
        variablesByName = variablesByName,
        actionResultsBySequence = actionResultsBySequence,
        latestActionResult = latestActionResult,
        limits = limits,
        overrideExpectedTypeHint = overrideExpectedTypeHint,
      )
    }

    val probe = liveProbe ?: return OperandResolutionResult.Error(
      ConditionErrorCode.LIVE_PROBE_UNAVAILABLE,
      "Live runtime probe is unavailable to evaluate '${operand.operandType.displayName}'.",
    )

    return when (operand.operandType) {
      ConditionOperandType.INTERNET_CONNECTION -> {
        val online = runCatching { probe.isInternetConnected() }.getOrElse { err ->
          return OperandResolutionResult.Error(
            ConditionErrorCode.LIVE_PROBE_UNAVAILABLE,
            "Failed to check internet connection: ${err.message ?: err::class.simpleName}",
          )
        }
        OperandResolutionResult.Present(TypedConditionValue.BooleanValue(online))
      }

      ConditionOperandType.NETWORK_TYPE -> {
        val networkType = runCatching { probe.getNetworkType() }.getOrElse { err ->
          return OperandResolutionResult.Error(
            ConditionErrorCode.LIVE_PROBE_UNAVAILABLE,
            "Failed to inspect network type: ${err.message ?: err::class.simpleName}",
          )
        }
        OperandResolutionResult.Present(TypedConditionValue.StringValue(networkType))
      }

      ConditionOperandType.ELEMENT_EXISTS -> {
        val selector = operand.elementSelector?.trim().orEmpty()
        if (selector.isEmpty()) {
          return OperandResolutionResult.Error(
            ConditionErrorCode.INVALID_CONDITION_DEFINITION,
            "Element selector cannot be empty.",
          )
        }
        val res = runCatching {
          probe.checkElement(
            selector = selector,
            selectorType = operand.elementSelectorType,
            requireVisible = operand.requireElementVisible,
          )
        }.getOrElse { err ->
          return OperandResolutionResult.Error(
            ConditionErrorCode.LIVE_PROBE_UNAVAILABLE,
            "Element check failed: ${err.message ?: err::class.simpleName}",
          )
        }
        val matched = if (operand.requireElementVisible) res.exists && res.visible else res.exists
        OperandResolutionResult.Present(TypedConditionValue.BooleanValue(matched))
      }

      ConditionOperandType.ELEMENT_TEXT -> {
        val selector = operand.elementSelector?.trim().orEmpty()
        if (selector.isEmpty()) {
          return OperandResolutionResult.Error(
            ConditionErrorCode.INVALID_CONDITION_DEFINITION,
            "Element selector cannot be empty.",
          )
        }
        val res = runCatching {
          probe.checkElement(
            selector = selector,
            selectorType = operand.elementSelectorType,
            requireVisible = operand.requireElementVisible,
          )
        }.getOrElse { err ->
          return OperandResolutionResult.Error(
            ConditionErrorCode.LIVE_PROBE_UNAVAILABLE,
            "Element text check failed: ${err.message ?: err::class.simpleName}",
          )
        }
        val matched = if (operand.requireElementVisible) res.exists && res.visible else res.exists
        if (!matched) {
          return OperandResolutionResult.Missing(
            ConditionErrorCode.ELEMENT_NOT_FOUND,
            "Element '$selector' was not found on the active page.",
          )
        }
        val rawText = res.text.orEmpty()
        val safety = ExtractionSanitizer.checkValueSafety(rawText, variableOrFieldName = null)
        if (safety.isSensitive) {
          return OperandResolutionResult.Error(
            ConditionErrorCode.SENSITIVE_DATA_BLOCKED,
            safety.reason ?: "Sensitive text detected in element '$selector' and blocked from condition evaluation.",
          )
        }
        OperandResolutionResult.Present(TypedConditionValue.StringValue(rawText))
      }

      ConditionOperandType.IMAGE_AT_LOCATION -> {
        val rx = (operand.regionX ?: 0.0f).coerceIn(0f, 1f)
        val ry = (operand.regionY ?: 0.0f).coerceIn(0f, 1f)
        val rw = (operand.regionWidth ?: 1.0f).coerceIn(0.01f, 1f)
        val rh = (operand.regionHeight ?: 1.0f).coerceIn(0.01f, 1f)
        val minConf = operand.minMatchConfidence.coerceIn(0.10f, 1.0f)
        val res = runCatching {
          probe.checkImageAtLocation(
            regionX = rx,
            regionY = ry,
            regionWidth = rw,
            regionHeight = rh,
            mode = operand.imageDetectionMode,
            expectedText = operand.expectedVisualText?.trim()?.takeIf { it.isNotEmpty() },
            referenceImageUri = operand.referenceImageUri?.trim()?.takeIf { it.isNotEmpty() },
            minConfidence = minConf,
          )
        }.getOrElse { err ->
          return OperandResolutionResult.Error(
            ConditionErrorCode.LIVE_PROBE_UNAVAILABLE,
            "Visual location check failed: ${err.message ?: err::class.simpleName}",
          )
        }
        OperandResolutionResult.Present(TypedConditionValue.BooleanValue(res.detected))
      }

      ConditionOperandType.PAGE_URL,
      ConditionOperandType.PAGE_TITLE,
      ConditionOperandType.PAGE_TEXT,
      -> {
        val snapshot = runCatching { probe.getPageSnapshot() }.getOrElse { err ->
          return OperandResolutionResult.Error(
            ConditionErrorCode.LIVE_PROBE_UNAVAILABLE,
            "Live page snapshot failed: ${err.message ?: err::class.simpleName}",
          )
        }
        val value = when (operand.operandType) {
          ConditionOperandType.PAGE_URL -> snapshot.url
          ConditionOperandType.PAGE_TITLE -> snapshot.title
          ConditionOperandType.PAGE_TEXT -> ExtractionSanitizer.sanitizeDiagnosticMessage(snapshot.visibleText)
          else -> ""
        }
        OperandResolutionResult.Present(TypedConditionValue.StringValue(value))
      }

      ConditionOperandType.ACTIVE_PROFILE_NUMBER -> {
        val number = runCatching { probe.getActiveProfileNumber() }.getOrElse { err ->
          return OperandResolutionResult.Error(
            ConditionErrorCode.LIVE_PROBE_UNAVAILABLE,
            "Failed to read active profile number: ${err.message ?: err::class.simpleName}",
          )
        }
        OperandResolutionResult.Present(TypedConditionValue.NumberValue(BigDecimal.valueOf(number.toLong())))
      }

      ConditionOperandType.ACTIVE_PROFILE_NAME -> {
        val name = runCatching { probe.getActiveProfileName() }.getOrElse { err ->
          return OperandResolutionResult.Error(
            ConditionErrorCode.LIVE_PROBE_UNAVAILABLE,
            "Failed to read active profile name: ${err.message ?: err::class.simpleName}",
          )
        }
        OperandResolutionResult.Present(TypedConditionValue.StringValue(name))
      }

      else -> resolve(
        operand = operand,
        variablesByName = variablesByName,
        actionResultsBySequence = actionResultsBySequence,
        latestActionResult = latestActionResult,
        limits = limits,
        overrideExpectedTypeHint = overrideExpectedTypeHint,
      )
    }
  }

  fun resolve(
    operand: ConditionOperand,
    variablesByName: Map<String, UabVariable>,
    actionResultsBySequence: Map<Int, ActionResultSnapshot>,
    latestActionResult: ActionResultSnapshot?,
    limits: ConditionEvaluationLimits = ConditionEvaluationLimits(),
    overrideExpectedTypeHint: ConditionValueType? = null,
  ): OperandResolutionResult {
    val effectiveHint = overrideExpectedTypeHint ?: operand.expectedValueType

    return when (operand.operandType) {
      ConditionOperandType.LITERAL_NULL -> {
        OperandResolutionResult.Present(TypedConditionValue.NullValue)
      }

      ConditionOperandType.LITERAL_NUMBER -> {
        val raw = operand.literalValue.orEmpty()
        when (val parsed = ConditionTypeResolver.parseNumber(raw)) {
          is TypeResolutionResult.Success -> OperandResolutionResult.Present(parsed.value)
          is TypeResolutionResult.Failure -> OperandResolutionResult.Error(parsed.errorCode, parsed.message)
        }
      }

      ConditionOperandType.LITERAL_BOOLEAN -> {
        val raw = operand.literalValue.orEmpty()
        when (val parsed = ConditionTypeResolver.parseBooleanLiteral(raw)) {
          is TypeResolutionResult.Success -> OperandResolutionResult.Present(parsed.value)
          is TypeResolutionResult.Failure -> OperandResolutionResult.Error(parsed.errorCode, parsed.message)
        }
      }

      ConditionOperandType.LITERAL_STRING -> {
        val raw = operand.literalValue ?: ""
        val safety = ExtractionSanitizer.checkValueSafety(raw, variableOrFieldName = null)
        if (safety.isSensitive) {
          return OperandResolutionResult.Error(
            ConditionErrorCode.SENSITIVE_DATA_BLOCKED,
            safety.reason ?: "Sensitive literal values cannot be used in automation conditions.",
          )
        }
        when (effectiveHint) {
          ConditionValueType.DATE -> when (val d = ConditionTypeResolver.parseIsoDate(raw)) {
            is TypeResolutionResult.Success -> OperandResolutionResult.Present(d.value)
            is TypeResolutionResult.Failure -> OperandResolutionResult.Error(d.errorCode, d.message)
          }
          ConditionValueType.DATETIME -> when (val dt = ConditionTypeResolver.parseIsoDateTime(raw)) {
            is TypeResolutionResult.Success -> OperandResolutionResult.Present(dt.value)
            is TypeResolutionResult.Failure -> OperandResolutionResult.Error(dt.errorCode, dt.message)
          }
          else -> OperandResolutionResult.Present(TypedConditionValue.StringValue(raw))
        }
      }

      ConditionOperandType.VARIABLE_REFERENCE,
      ConditionOperandType.OBJECT_PATH,
      ConditionOperandType.ARRAY_LENGTH,
      -> {
        resolveVariablePathOperand(
          operand = operand,
          variablesByName = variablesByName,
          limits = limits,
          effectiveHint = effectiveHint,
        )
      }

      ConditionOperandType.ACTION_RESULT -> {
        resolveActionResultOperand(
          operand = operand,
          actionResultsBySequence = actionResultsBySequence,
          latestActionResult = latestActionResult,
        )
      }

      ConditionOperandType.INTERNET_CONNECTION,
      ConditionOperandType.NETWORK_TYPE,
      ConditionOperandType.ELEMENT_EXISTS,
      ConditionOperandType.ELEMENT_TEXT,
      ConditionOperandType.IMAGE_AT_LOCATION,
      ConditionOperandType.PAGE_URL,
      ConditionOperandType.PAGE_TITLE,
      ConditionOperandType.PAGE_TEXT,
      ConditionOperandType.ACTIVE_PROFILE_NUMBER,
      ConditionOperandType.ACTIVE_PROFILE_NAME,
      -> {
        OperandResolutionResult.Error(
          ConditionErrorCode.LIVE_PROBE_UNAVAILABLE,
          "Live runtime operand '${operand.operandType.displayName}' requires resolveWithProbe().",
        )
      }
    }
  }

  private fun resolveVariablePathOperand(
    operand: ConditionOperand,
    variablesByName: Map<String, UabVariable>,
    limits: ConditionEvaluationLimits,
    effectiveHint: ConditionValueType?,
  ): OperandResolutionResult {
    val rawPath = operand.variablePath?.trim().orEmpty()
    if (rawPath.isEmpty() || rawPath.length > limits.maxVariablePathLength) {
      return OperandResolutionResult.Error(
        ConditionErrorCode.PATH_LENGTH_EXCEEDED,
        "Variable path length must be between 1 and ${limits.maxVariablePathLength} characters.",
      )
    }

    val sensitiveErr = checkPathSafety(rawPath)
    if (sensitiveErr != null) return sensitiveErr

    val resolved = VariableResolver.resolveElement(rawPath, variablesByName)
    if (resolved is VariableResult.Failure) {
      return when (resolved.code) {
        VariableErrorCode.VARIABLE_NOT_FOUND -> OperandResolutionResult.Missing(
          ConditionErrorCode.VARIABLE_NOT_FOUND,
          resolved.message,
        )
        VariableErrorCode.INDEX_OUT_OF_BOUNDS -> OperandResolutionResult.Missing(
          ConditionErrorCode.INDEX_OUT_OF_BOUNDS,
          resolved.message,
        )
        VariableErrorCode.INVALID_PATH -> OperandResolutionResult.Error(
          ConditionErrorCode.INVALID_VARIABLE_PATH,
          resolved.message,
        )
        VariableErrorCode.VARIABLE_TYPE_MISMATCH -> OperandResolutionResult.Error(
          ConditionErrorCode.TYPE_MISMATCH,
          resolved.message,
        )
        VariableErrorCode.INVALID_JSON_VALUE -> OperandResolutionResult.Error(
          ConditionErrorCode.TYPE_MISMATCH,
          resolved.message,
        )
        VariableErrorCode.SENSITIVE_VALUE_REJECTED -> OperandResolutionResult.Error(
          ConditionErrorCode.SENSITIVE_DATA_BLOCKED,
          resolved.message,
        )
        VariableErrorCode.DUPLICATE_VARIABLE,
        VariableErrorCode.SCOPE_VIOLATION,
        VariableErrorCode.INVALID_NAME,
        -> OperandResolutionResult.Error(
          ConditionErrorCode.INVALID_VARIABLE_PATH,
          resolved.message,
        )
      }
    }

    val jsonElem = (resolved as VariableResult.Success).value
    val rootVarName = (VariableResolver.parsePath(rawPath) as? VariableResult.Success)?.value?.rootName
    val rootVar = rootVarName?.let { variablesByName[it] }
    if (rootVar != null) {
      val rootVarSafety = ExtractionSanitizer.checkValueSafety(
        value = rootVar.valueJson,
        variableOrFieldName = rootVar.name,
      )
      if (rootVarSafety.isSensitive) {
        return OperandResolutionResult.Error(
          ConditionErrorCode.SENSITIVE_DATA_BLOCKED,
          rootVarSafety.reason ?: "Sensitive variable '${rootVar.name}' cannot be evaluated in conditions.",
        )
      }
    }

    val valueSafety = ExtractionSanitizer.checkValueSafety(jsonElem.toString(), variableOrFieldName = rootVarName)
    if (valueSafety.isSensitive) {
      return OperandResolutionResult.Error(
        ConditionErrorCode.SENSITIVE_DATA_BLOCKED,
        valueSafety.reason ?: "Variable '$rawPath' contains protected sensitive material.",
      )
    }

    if (operand.operandType == ConditionOperandType.ARRAY_LENGTH) {
      val arr = jsonElem as? JsonArray
        ?: return OperandResolutionResult.Error(
          ConditionErrorCode.TYPE_MISMATCH,
          "ARRAY_LENGTH requires '$rawPath' to be an array.",
        )
      return OperandResolutionResult.Present(
        TypedConditionValue.NumberValue(BigDecimal.valueOf(arr.size.toLong()))
      )
    }

    return when (val typed = ConditionTypeResolver.fromJsonElement(jsonElem, effectiveHint)) {
      is TypeResolutionResult.Success -> OperandResolutionResult.Present(typed.value)
      is TypeResolutionResult.Failure -> OperandResolutionResult.Error(typed.errorCode, typed.message)
    }
  }

  private fun resolveActionResultOperand(
    operand: ConditionOperand,
    actionResultsBySequence: Map<Int, ActionResultSnapshot>,
    latestActionResult: ActionResultSnapshot?,
  ): OperandResolutionResult {
    val field = operand.actionResultField
      ?: return OperandResolutionResult.Error(
        ConditionErrorCode.INVALID_CONDITION_DEFINITION,
        "ACTION_RESULT operand requires an approved ActionResultField.",
      )

    val snapshot = when (operand.actionResultMode) {
      ActionResultSelectorMode.LATEST_COMPLETED -> latestActionResult
      ActionResultSelectorMode.BY_SEQUENCE_NUMBER -> {
        val seq = operand.actionSequenceNumber
          ?: return OperandResolutionResult.Error(
            ConditionErrorCode.INVALID_CONDITION_DEFINITION,
            "BY_SEQUENCE_NUMBER mode requires an action sequence number.",
          )
        actionResultsBySequence[seq]
      }
    } ?: return OperandResolutionResult.Missing(
      ConditionErrorCode.ACTION_RESULT_UNAVAILABLE,
      "Target previous action result is not available for condition evaluation.",
    )

    val value: TypedConditionValue = when (field) {
      ActionResultField.STATUS -> TypedConditionValue.StringValue(snapshot.status)
      ActionResultField.ACTION_TYPE -> TypedConditionValue.StringValue(snapshot.actionType)
      ActionResultField.SEQUENCE_NUMBER ->
        TypedConditionValue.NumberValue(BigDecimal.valueOf(snapshot.sequenceNumber.toLong()))
      ActionResultField.ERROR_CATEGORY ->
        snapshot.errorCategory?.let { TypedConditionValue.StringValue(it) } ?: TypedConditionValue.NullValue
      ActionResultField.EXTRACTED_RECORD_COUNT ->
        TypedConditionValue.NumberValue(BigDecimal.valueOf(snapshot.extractedRecordCount.toLong()))
      ActionResultField.REIDENTIFICATION_OUTCOME ->
        snapshot.reidentificationOutcome?.let { TypedConditionValue.StringValue(it) } ?: TypedConditionValue.NullValue
    }
    return OperandResolutionResult.Present(value)
  }

  fun checkPathSafety(rawPath: String): OperandResolutionResult.Error? {
    val lower = rawPath.lowercase()
    if (blockedStorageKeywords.any { lower.contains(it) }) {
      return OperandResolutionResult.Error(
        ConditionErrorCode.SENSITIVE_DATA_BLOCKED,
        "Browser storage and cookies cannot be referenced in automation conditions.",
      )
    }
    val parsed = VariableResolver.parsePath(rawPath)
    if (parsed is VariableResult.Success) {
      val rootCheck = ExtractionSanitizer.checkValueSafety(null, variableOrFieldName = parsed.value.rootName)
      if (rootCheck.isSensitive) {
        return OperandResolutionResult.Error(
          ConditionErrorCode.SENSITIVE_DATA_BLOCKED,
          rootCheck.reason ?: "Sensitive variable '${parsed.value.rootName}' is blocked.",
        )
      }
      parsed.value.segments.filterIsInstance<VariableResolver.PathSegment.Property>().forEach { prop ->
        val propCheck = ExtractionSanitizer.checkValueSafety(null, variableOrFieldName = prop.key)
        if (propCheck.isSensitive) {
          return OperandResolutionResult.Error(
            ConditionErrorCode.SENSITIVE_DATA_BLOCKED,
            propCheck.reason ?: "Sensitive property '${prop.key}' is blocked.",
          )
        }
      }
    }
    return null
  }
}
