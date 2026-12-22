package com.uab.extraction

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.net.URI

/**
 * Normalizes, coerces, and validates extracted field values across all supported ExtractionDataTypes:
 * STRING, NUMBER, BOOLEAN, DATE, DATETIME, URL, OBJECT, ARRAY.
 */
object ExtractionValidator {
  private val json = Json { isLenient = false }

  private val isoDateRegex = Regex("""^\d{4}-\d{2}-\d{2}$""")
  private val slashDateRegex = Regex("""^(\d{1,2})/(\d{1,2})/(\d{4})$""")
  private val isoDateTimeRegex = Regex("""^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}(?::\d{2}(?:\.\d{1,3})?)?(?:Z|[+-]\d{2}:?\d{2})?$""")
  private val numericExtractRegex = Regex("""[-+]?\d+(?:[.,]\d+)*""")

  data class FieldValidationOutcome(
    val value: JsonElement,
    val normalizedText: String? = null,
    val usedDefault: Boolean = false,
    val error: ExtractionFieldError? = null,
    val warning: ExtractionWarning? = null,
  )

  fun normalizeString(raw: String, rules: TextNormalizationRules): String {
    var out = raw
    if (rules.trim) {
      out = out.trim()
    }
    if (rules.collapseWhitespace) {
      out = out.replace(Regex("\\s+"), " ")
      if (rules.trim) out = out.trim()
    }
    if (rules.stripCurrencySymbols) {
      out = out.replace(Regex("[$€£¥₹₩]"), "").trim()
    }
    if (!rules.regexReplacePattern.isNullOrBlank()) {
      runCatching { Regex(rules.regexReplacePattern) }.getOrNull()?.let { regex ->
        out = regex.replace(out, rules.regexReplacement)
      }
    }
    if (rules.lowercase) {
      out = out.lowercase()
    } else if (rules.uppercase) {
      out = out.uppercase()
    }
    val safeMax = rules.maxLength.coerceIn(1, 20_000)
    if (out.length > safeMax) {
      out = out.take(safeMax)
    }
    return out
  }

  fun processValue(
    field: ExtractionFieldDefinition,
    rawValue: String?,
    sourcePageUrl: String,
    recordIndex: Int? = null,
    selectorUsed: String? = null,
  ): FieldValidationOutcome {
    if (rawValue == null) {
      return handleMissingValue(field, recordIndex, selectorUsed, "No value extracted for field '${field.fieldName}'.")
    }

    val normalized = normalizeString(rawValue, field.normalizationRules)

    // Safety check on extracted value before conversion or storage
    val safety = ExtractionSanitizer.checkValueSafety(normalized, field.fieldName)
    if (safety.isSensitive) {
      return FieldValidationOutcome(
        value = JsonNull,
        error = ExtractionFieldError(
          fieldName = field.fieldName,
          recordIndex = recordIndex,
          code = ExtractionErrorCode.SENSITIVE_DATA_BLOCKED,
          message = safety.reason ?: "Extracted value for '${field.fieldName}' blocked by sensitive-data policy.",
          selectorUsed = selectorUsed,
        ),
      )
    }

    if (normalized.isEmpty()) {
      return handleMissingValue(field, recordIndex, selectorUsed, "Extracted value for '${field.fieldName}' is empty.")
    }

    val converted = convertToTypedJson(
      dataType = field.dataType,
      normalized = normalized,
      sourcePageUrl = sourcePageUrl,
    ) ?: return FieldValidationOutcome(
      value = JsonNull,
      normalizedText = normalized,
      error = ExtractionFieldError(
        fieldName = field.fieldName,
        recordIndex = recordIndex,
        code = ExtractionErrorCode.TYPE_CONVERSION_FAILED,
        message = "Could not convert '${normalized.take(60)}' to ${field.dataType.displayName} for field '${field.fieldName}'.",
        selectorUsed = selectorUsed,
      ),
    )

    val validationErr = validateTypedValue(field, converted, normalized, recordIndex, selectorUsed)
    if (validationErr != null) {
      return FieldValidationOutcome(
        value = JsonNull,
        normalizedText = normalized,
        error = validationErr,
      )
    }

    return FieldValidationOutcome(
      value = converted,
      normalizedText = normalized,
    )
  }

  fun handleMissingValue(
    field: ExtractionFieldDefinition,
    recordIndex: Int?,
    selectorUsed: String?,
    reason: String,
  ): FieldValidationOutcome {
    val defaultElement = parseDefaultValue(field.defaultValueJson)
    if (defaultElement != null) {
      return FieldValidationOutcome(
        value = defaultElement,
        usedDefault = true,
        warning = ExtractionWarning(
          code = ExtractionErrorCode.ELEMENT_NOT_FOUND,
          message = "Used default value for '${field.fieldName}': $reason",
          fieldName = field.fieldName,
          recordIndex = recordIndex,
        ),
      )
    }
    return if (field.isRequired) {
      FieldValidationOutcome(
        value = JsonNull,
        error = ExtractionFieldError(
          fieldName = field.fieldName,
          recordIndex = recordIndex,
          code = ExtractionErrorCode.REQUIRED_FIELD_MISSING,
          message = "Required field '${field.fieldName}' is missing: $reason",
          selectorUsed = selectorUsed,
        ),
      )
    } else {
      FieldValidationOutcome(
        value = JsonNull,
        warning = ExtractionWarning(
          code = ExtractionErrorCode.ELEMENT_NOT_FOUND,
          message = "Optional field '${field.fieldName}' was empty or missing.",
          fieldName = field.fieldName,
          recordIndex = recordIndex,
        ),
      )
    }
  }

  private fun parseDefaultValue(defaultValueJson: String?): JsonElement? {
    if (defaultValueJson.isNullOrBlank()) return null
    return runCatching { json.parseToJsonElement(defaultValueJson.trim()) }.getOrNull()
  }

  fun convertToTypedJson(
    dataType: ExtractionDataType,
    normalized: String,
    sourcePageUrl: String,
  ): JsonElement? = when (dataType) {
    ExtractionDataType.STRING -> JsonPrimitive(normalized)
    ExtractionDataType.NUMBER -> parseNumber(normalized)?.let { num ->
      if (num % 1.0 == 0.0 && num >= Long.MIN_VALUE.toDouble() && num <= Long.MAX_VALUE.toDouble()) {
        JsonPrimitive(num.toLong())
      } else {
        JsonPrimitive(num)
      }
    }
    ExtractionDataType.BOOLEAN -> parseBoolean(normalized)?.let(::JsonPrimitive)
    ExtractionDataType.DATE -> parseDate(normalized)?.let(::JsonPrimitive)
    ExtractionDataType.DATETIME -> parseDateTime(normalized)?.let(::JsonPrimitive)
    ExtractionDataType.URL -> normalizeUrl(normalized, sourcePageUrl)?.let(::JsonPrimitive)
    ExtractionDataType.OBJECT -> runCatching {
      val parsed = json.parseToJsonElement(normalized)
      parsed as? JsonObject
    }.getOrNull()
    ExtractionDataType.ARRAY -> runCatching {
      val parsed = json.parseToJsonElement(normalized)
      parsed as? JsonArray
    }.getOrNull()
  }

  private fun parseNumber(input: String): Double? {
    val cleaned = input.replace(Regex("[$€£¥₹₩%\\s]"), "")
    cleaned.replace(",", "").toDoubleOrNull()?.takeIf { it.isFinite() }?.let { return it }
    val match = numericExtractRegex.find(cleaned)?.value ?: return null
    val normalizedNumeric = when {
      match.contains(',') && match.contains('.') -> {
        if (match.lastIndexOf(',') > match.lastIndexOf('.')) {
          match.replace(".", "").replace(",", ".")
        } else {
          match.replace(",", "")
        }
      }
      match.contains(',') && match.count { it == ',' } == 1 && match.substringAfter(',').length in 1..2 -> {
        match.replace(",", ".")
      }
      else -> match.replace(",", "")
    }
    return normalizedNumeric.toDoubleOrNull()?.takeIf { it.isFinite() }
  }

  private fun parseBoolean(input: String): Boolean? = when (input.trim().lowercase()) {
    "true", "yes", "y", "1", "on", "enabled", "checked", "in stock", "available" -> true
    "false", "no", "n", "0", "off", "disabled", "unchecked", "out of stock", "unavailable" -> false
    else -> null
  }

  private fun parseDate(input: String): String? {
    val trimmed = input.trim()
    if (isoDateRegex.matches(trimmed)) return trimmed
    if (isoDateTimeRegex.matches(trimmed)) return trimmed.substring(0, 10)
    val slash = slashDateRegex.matchEntire(trimmed)
    if (slash != null) {
      val m = slash.groupValues[1].toIntOrNull() ?: return null
      val d = slash.groupValues[2].toIntOrNull() ?: return null
      val y = slash.groupValues[3].toIntOrNull() ?: return null
      if (m in 1..12 && d in 1..31 && y in 1900..2200) {
        return "%04d-%02d-%02d".format(y, m, d)
      }
    }
    return null
  }

  private fun parseDateTime(input: String): String? {
    val trimmed = input.trim()
    if (isoDateTimeRegex.matches(trimmed)) {
      return trimmed.replace(' ', 'T')
    }
    if (isoDateRegex.matches(trimmed)) {
      return "${trimmed}T00:00:00Z"
    }
    return null
  }

  private fun normalizeUrl(input: String, sourcePageUrl: String): String? {
    val trimmed = input.trim()
    if (trimmed.isBlank()) return null
    if (trimmed.startsWith("javascript:", ignoreCase = true) || trimmed.startsWith("data:", ignoreCase = true)) {
      return null
    }
    return runCatching {
      val parsed = URI(trimmed)
      val resolved = if (parsed.isAbsolute) {
        parsed
      } else if (sourcePageUrl.isNotBlank()) {
        URI(sourcePageUrl).resolve(parsed)
      } else {
        parsed
      }
      val scheme = resolved.scheme?.lowercase()
      if (scheme != null && scheme !in setOf("http", "https")) {
        return null
      }
      ExtractionSanitizer.sanitizeUrl(resolved.toString())
    }.getOrNull()
  }

  private fun validateTypedValue(
    field: ExtractionFieldDefinition,
    element: JsonElement,
    normalizedText: String,
    recordIndex: Int?,
    selectorUsed: String?,
  ): ExtractionFieldError? {
    val rules = field.validationRules
    rules.minLength?.let { minLen ->
      if (normalizedText.length < minLen) {
        return ExtractionFieldError(
          fieldName = field.fieldName,
          recordIndex = recordIndex,
          code = ExtractionErrorCode.VALIDATION_FAILED,
          message = "Field '${field.fieldName}' length (${normalizedText.length}) is below minimum ($minLen).",
          selectorUsed = selectorUsed,
        )
      }
    }
    rules.maxLength?.let { maxLen ->
      if (normalizedText.length > maxLen) {
        return ExtractionFieldError(
          fieldName = field.fieldName,
          recordIndex = recordIndex,
          code = ExtractionErrorCode.VALIDATION_FAILED,
          message = "Field '${field.fieldName}' length (${normalizedText.length}) exceeds maximum ($maxLen).",
          selectorUsed = selectorUsed,
        )
      }
    }
    if (field.dataType == ExtractionDataType.NUMBER) {
      val num = (element as? JsonPrimitive)?.doubleOrNull
      if (num != null) {
        rules.minNumber?.let { minNum ->
          if (num < minNum) {
            return ExtractionFieldError(
              fieldName = field.fieldName,
              recordIndex = recordIndex,
              code = ExtractionErrorCode.VALIDATION_FAILED,
              message = "Field '${field.fieldName}' value ($num) is below minimum ($minNum).",
              selectorUsed = selectorUsed,
            )
          }
        }
        rules.maxNumber?.let { maxNum ->
          if (num > maxNum) {
            return ExtractionFieldError(
              fieldName = field.fieldName,
              recordIndex = recordIndex,
              code = ExtractionErrorCode.VALIDATION_FAILED,
              message = "Field '${field.fieldName}' value ($num) exceeds maximum ($maxNum).",
              selectorUsed = selectorUsed,
            )
          }
        }
      }
    }
    if (!rules.regexPattern.isNullOrBlank()) {
      val regex = runCatching { Regex(rules.regexPattern) }.getOrNull()
      if (regex != null && !regex.containsMatchIn(normalizedText)) {
        return ExtractionFieldError(
          fieldName = field.fieldName,
          recordIndex = recordIndex,
          code = ExtractionErrorCode.VALIDATION_FAILED,
          message = "Field '${field.fieldName}' did not match required pattern.",
          selectorUsed = selectorUsed,
        )
      }
    }
    if (rules.allowedValues.isNotEmpty() && rules.allowedValues.none { it.equals(normalizedText, ignoreCase = true) }) {
      return ExtractionFieldError(
        fieldName = field.fieldName,
        recordIndex = recordIndex,
        code = ExtractionErrorCode.VALIDATION_FAILED,
        message = "Field '${field.fieldName}' value is not in allowed values.",
        selectorUsed = selectorUsed,
      )
    }
    if (field.dataType == ExtractionDataType.URL && rules.requireAbsoluteUrl) {
      val str = (element as? JsonPrimitive)?.content.orEmpty()
      if (!str.startsWith("http://", ignoreCase = true) && !str.startsWith("https://", ignoreCase = true)) {
        return ExtractionFieldError(
          fieldName = field.fieldName,
          recordIndex = recordIndex,
          code = ExtractionErrorCode.VALIDATION_FAILED,
          message = "Field '${field.fieldName}' requires an absolute http/https URL.",
          selectorUsed = selectorUsed,
        )
      }
    }
    return null
  }
}
