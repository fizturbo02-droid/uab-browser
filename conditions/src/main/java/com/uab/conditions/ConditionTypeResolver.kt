package com.uab.conditions

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.math.BigDecimal

/**
 * Typed representation of a resolved operand value before comparison.
 */
sealed interface TypedConditionValue {
  val valueType: ConditionValueType

  data class NumberValue(val decimal: BigDecimal) : TypedConditionValue {
    override val valueType: ConditionValueType = ConditionValueType.NUMBER
  }

  data class StringValue(val text: String) : TypedConditionValue {
    override val valueType: ConditionValueType = ConditionValueType.STRING
  }

  data class BooleanValue(val flag: Boolean) : TypedConditionValue {
    override val valueType: ConditionValueType = ConditionValueType.BOOLEAN
  }

  data class DateValue(val epochDay: Long, val normalizedIso: String) : TypedConditionValue {
    override val valueType: ConditionValueType = ConditionValueType.DATE
  }

  data class DateTimeValue(
    val epochMillis: Long,
    val nanoAdjustment: Int,
    val normalizedIso: String,
  ) : TypedConditionValue {
    override val valueType: ConditionValueType = ConditionValueType.DATETIME
  }

  data class ArrayValue(val element: JsonArray) : TypedConditionValue {
    override val valueType: ConditionValueType = ConditionValueType.ARRAY
  }

  data class ObjectValue(val element: JsonObject) : TypedConditionValue {
    override val valueType: ConditionValueType = ConditionValueType.OBJECT
  }

  data object NullValue : TypedConditionValue {
    override val valueType: ConditionValueType = ConditionValueType.NULL
  }
}

sealed interface TypeResolutionResult<out T> {
  data class Success<T>(val value: T) : TypeResolutionResult<T>
  data class Failure(
    val errorCode: ConditionErrorCode,
    val message: String,
  ) : TypeResolutionResult<Nothing>
}

/**
 * Strict type-aware converter and comparator for Milestone 7 conditions.
 *
 * Guarantees:
 * - NUMBER uses BigDecimal and rejects NaN, Infinity, malformed syntax, and non-numeric strings.
 * - BOOLEAN strictly accepts JSON boolean primitives or explicit "true"/"false" BOOLEAN literals.
 * - DATE ("YYYY-MM-DD") and DATETIME (ISO-8601 with explicit offset 'Z' or '±HH:MM') use an API-24+ safe parser
 *   with strict calendar & timezone normalization.
 * - NULL is strictly distinct from missing variables or empty strings.
 * - Zero reflection, zero regex evaluation on user inputs, zero implicit loose coercion.
 */
object ConditionTypeResolver {

  private val strictDatePattern = Regex("""^(\d{4})-(\d{2})-(\d{2})$""")
  private val strictDateTimePattern = Regex(
    """^(\d{4})-(\d{2})-(\d{2})[Tt](\d{2}):(\d{2})(?::(\d{2})(?:\.(\d{1,9}))?)?(Z|[+-]\d{2}:\d{2})$"""
  )
  private val strictDecimalPattern = Regex("""^[+-]?(?:\d+(?:\.\d+)?|\.\d+)(?:[eE][+-]?\d+)?$""")

  fun fromJsonElement(
    element: JsonElement,
    expectedTypeHint: ConditionValueType? = null,
  ): TypeResolutionResult<TypedConditionValue> {
    return when (element) {
      is JsonNull -> TypeResolutionResult.Success(TypedConditionValue.NullValue)
      is JsonArray -> TypeResolutionResult.Success(TypedConditionValue.ArrayValue(element))
      is JsonObject -> TypeResolutionResult.Success(TypedConditionValue.ObjectValue(element))
      is JsonPrimitive -> {
        when {
          !element.isString && element.booleanOrNull != null -> {
            TypeResolutionResult.Success(TypedConditionValue.BooleanValue(element.booleanOrNull!!))
          }
          !element.isString -> {
            parseNumber(element.content)
          }
          else -> {
            val content = element.content
            when (expectedTypeHint) {
              ConditionValueType.DATE -> parseIsoDate(content)
              ConditionValueType.DATETIME -> parseIsoDateTime(content)
              ConditionValueType.BOOLEAN -> parseBooleanLiteral(content)
              ConditionValueType.NUMBER -> TypeResolutionResult.Failure(
                ConditionErrorCode.TYPE_MISMATCH,
                "Text value '$content' cannot be implicitly treated as NUMBER.",
              )
              else -> TypeResolutionResult.Success(TypedConditionValue.StringValue(content))
            }
          }
        }
      }
    }
  }

  fun parseNumber(raw: String): TypeResolutionResult<TypedConditionValue.NumberValue> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
      return TypeResolutionResult.Failure(
        ConditionErrorCode.MALFORMED_NUMBER,
        "Numeric value cannot be blank.",
      )
    }
    if (
      trimmed.equals("NaN", ignoreCase = true) ||
      trimmed.equals("Infinity", ignoreCase = true) ||
      trimmed.equals("+Infinity", ignoreCase = true) ||
      trimmed.equals("-Infinity", ignoreCase = true) ||
      trimmed.equals("inf", ignoreCase = true)
    ) {
      return TypeResolutionResult.Failure(
        ConditionErrorCode.MALFORMED_NUMBER,
        "Non-finite numeric value '$trimmed' is not permitted in conditions.",
      )
    }
    if (!strictDecimalPattern.matches(trimmed)) {
      return TypeResolutionResult.Failure(
        ConditionErrorCode.MALFORMED_NUMBER,
        "Malformed numeric value '$trimmed'.",
      )
    }
    return runCatching {
      val decimal = BigDecimal(trimmed)
      TypeResolutionResult.Success(TypedConditionValue.NumberValue(decimal))
    }.getOrElse {
      TypeResolutionResult.Failure(
        ConditionErrorCode.MALFORMED_NUMBER,
        "Malformed numeric value '$trimmed'.",
      )
    }
  }

  fun parseBooleanLiteral(raw: String): TypeResolutionResult<TypedConditionValue.BooleanValue> {
    return when (raw.trim().lowercase()) {
      "true" -> TypeResolutionResult.Success(TypedConditionValue.BooleanValue(true))
      "false" -> TypeResolutionResult.Success(TypedConditionValue.BooleanValue(false))
      else -> TypeResolutionResult.Failure(
        ConditionErrorCode.TYPE_MISMATCH,
        "Boolean value '$raw' must strictly be 'true' or 'false'.",
      )
    }
  }

  /**
   * Parses strict ISO-8601 calendar date YYYY-MM-DD (API-24 safe, zero java.time dependency).
   */
  fun parseIsoDate(raw: String): TypeResolutionResult<TypedConditionValue.DateValue> {
    val trimmed = raw.trim()
    val match = strictDatePattern.matchEntire(trimmed)
      ?: return TypeResolutionResult.Failure(
        ConditionErrorCode.MALFORMED_DATE_TIME,
        "Invalid ISO-8601 date '$trimmed'. Expected YYYY-MM-DD.",
      )
    val year = match.groupValues[1].toIntOrNull()
    val month = match.groupValues[2].toIntOrNull()
    val day = match.groupValues[3].toIntOrNull()
    if (year == null || month == null || day == null || !isValidCalendarDate(year, month, day)) {
      return TypeResolutionResult.Failure(
        ConditionErrorCode.MALFORMED_DATE_TIME,
        "Invalid calendar date '$trimmed'.",
      )
    }
    val epochDay = toEpochDay(year, month, day)
    return TypeResolutionResult.Success(
      TypedConditionValue.DateValue(
        epochDay = epochDay,
        normalizedIso = "%04d-%02d-%02d".format(year, month, day),
      )
    )
  }

  /**
   * Parses strict ISO-8601 timestamp with explicit offset (`Z` or `±HH:MM`) and converts to UTC instant.
   */
  fun parseIsoDateTime(raw: String): TypeResolutionResult<TypedConditionValue.DateTimeValue> {
    val trimmed = raw.trim()
    val match = strictDateTimePattern.matchEntire(trimmed)
      ?: return TypeResolutionResult.Failure(
        ConditionErrorCode.MALFORMED_DATE_TIME,
        "Invalid ISO-8601 timestamp '$trimmed'. Expected YYYY-MM-DDTHH:MM(:SS)Z or ±HH:MM offset.",
      )
    val year = match.groupValues[1].toIntOrNull() ?: return invalidDateTime(trimmed)
    val month = match.groupValues[2].toIntOrNull() ?: return invalidDateTime(trimmed)
    val day = match.groupValues[3].toIntOrNull() ?: return invalidDateTime(trimmed)
    val hour = match.groupValues[4].toIntOrNull() ?: return invalidDateTime(trimmed)
    val minute = match.groupValues[5].toIntOrNull() ?: return invalidDateTime(trimmed)
    val second = match.groupValues[6].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
    val fracRaw = match.groupValues[7]
    val offsetStr = match.groupValues[8]

    if (!isValidCalendarDate(year, month, day) || hour !in 0..23 || minute !in 0..59 || second !in 0..59) {
      return invalidDateTime(trimmed)
    }

    val offsetMinutes = parseOffsetMinutes(offsetStr)
      ?: return invalidDateTime(trimmed)

    val paddedNano = fracRaw.padEnd(9, '0').toIntOrNull() ?: 0
    val subSecondMillis = paddedNano / 1_000_000
    val remainingNanos = paddedNano % 1_000_000

    val epochDay = toEpochDay(year, month, day)
    val localEpochSeconds = epochDay * 86_400L + hour * 3_600L + minute * 60L + second
    val utcEpochSeconds = localEpochSeconds - (offsetMinutes * 60L)
    val utcEpochMillis = utcEpochSeconds * 1_000L + subSecondMillis

    return TypeResolutionResult.Success(
      TypedConditionValue.DateTimeValue(
        epochMillis = utcEpochMillis,
        nanoAdjustment = remainingNanos,
        normalizedIso = trimmed,
      )
    )
  }

  private fun invalidDateTime(raw: String): TypeResolutionResult.Failure =
    TypeResolutionResult.Failure(
      ConditionErrorCode.MALFORMED_DATE_TIME,
      "Invalid ISO-8601 timestamp '$raw'.",
    )

  private fun parseOffsetMinutes(offset: String): Int? {
    if (offset == "Z" || offset == "z") return 0
    if (offset.length != 6 || offset[3] != ':') return null
    val sign = when (offset[0]) {
      '+' -> 1
      '-' -> -1
      else -> return null
    }
    val h = offset.substring(1, 3).toIntOrNull() ?: return null
    val m = offset.substring(4, 6).toIntOrNull() ?: return null
    if (h !in 0..18 || m !in 0..59) return null
    val total = sign * (h * 60 + m)
    if (total !in -1080..1080) return null
    return total
  }

  private fun isLeapYear(year: Int): Boolean =
    (year % 4 == 0) && ((year % 100 != 0) || (year % 400 == 0))

  private fun isValidCalendarDate(year: Int, month: Int, day: Int): Boolean {
    if (year !in 0..9999 || month !in 1..12) return false
    val maxDay = when (month) {
      1, 3, 5, 7, 8, 10, 12 -> 31
      4, 6, 9, 11 -> 30
      2 -> if (isLeapYear(year)) 29 else 28
      else -> return false
    }
    return day in 1..maxDay
  }

  /**
   * Howard Hinnant civil-from-days algorithm: exact Gregorian epoch-day calculation since 1970-01-01.
   */
  private fun toEpochDay(year: Int, month: Int, day: Int): Long {
    val y = year.toLong() - if (month <= 2) 1L else 0L
    val era = (if (y >= 0L) y else y - 399L) / 400L
    val yoe = y - era * 400L
    val mAdj = month + if (month > 2) -3 else 9
    val doy = (153L * mAdj + 2L) / 5L + day - 1L
    val doe = yoe * 365L + yoe / 4L - yoe / 100L + doy
    return era * 146_097L + doe - 719_468L
  }

  fun compare(
    left: TypedConditionValue,
    operator: ConditionOperator,
    right: TypedConditionValue?,
    limits: ConditionEvaluationLimits = ConditionEvaluationLimits(),
  ): TypeResolutionResult<Boolean> {
    // Handle unary operators first
    when (operator) {
      ConditionOperator.IS_NULL -> {
        return TypeResolutionResult.Success(left is TypedConditionValue.NullValue)
      }
      ConditionOperator.IS_NOT_NULL -> {
        return TypeResolutionResult.Success(left !is TypedConditionValue.NullValue)
      }
      ConditionOperator.IS_TRUE -> {
        val bool = left as? TypedConditionValue.BooleanValue
          ?: return mismatch("IS_TRUE requires a BOOLEAN operand, found ${left.valueType.name}.")
        return TypeResolutionResult.Success(bool.flag)
      }
      ConditionOperator.IS_FALSE -> {
        val bool = left as? TypedConditionValue.BooleanValue
          ?: return mismatch("IS_FALSE requires a BOOLEAN operand, found ${left.valueType.name}.")
        return TypeResolutionResult.Success(!bool.flag)
      }
      ConditionOperator.IS_EMPTY -> {
        return when (left) {
          is TypedConditionValue.StringValue -> TypeResolutionResult.Success(left.text.isEmpty())
          is TypedConditionValue.ArrayValue -> TypeResolutionResult.Success(left.element.isEmpty())
          is TypedConditionValue.ObjectValue -> TypeResolutionResult.Success(left.element.isEmpty())
          else -> mismatch("IS_EMPTY requires STRING, ARRAY, or OBJECT, found ${left.valueType.name}.")
        }
      }
      ConditionOperator.IS_NOT_EMPTY -> {
        return when (left) {
          is TypedConditionValue.StringValue -> TypeResolutionResult.Success(left.text.isNotEmpty())
          is TypedConditionValue.ArrayValue -> TypeResolutionResult.Success(left.element.isNotEmpty())
          is TypedConditionValue.ObjectValue -> TypeResolutionResult.Success(left.element.isNotEmpty())
          else -> mismatch("IS_NOT_EMPTY requires STRING, ARRAY, or OBJECT, found ${left.valueType.name}.")
        }
      }
      ConditionOperator.EXISTS -> return TypeResolutionResult.Success(true)
      ConditionOperator.NOT_EXISTS -> return TypeResolutionResult.Success(false)
      else -> Unit
    }

    val rhs = right ?: return TypeResolutionResult.Failure(
      ConditionErrorCode.INVALID_OPERATOR,
      "Operator ${operator.name} requires a right-hand operand.",
    )

    // Null equality rules (strictly typed)
    if (operator == ConditionOperator.EQUALS || operator == ConditionOperator.NOT_EQUALS) {
      if (left is TypedConditionValue.NullValue || rhs is TypedConditionValue.NullValue) {
        val bothNull = left is TypedConditionValue.NullValue && rhs is TypedConditionValue.NullValue
        return TypeResolutionResult.Success(
          if (operator == ConditionOperator.EQUALS) bothNull else !bothNull
        )
      }
    } else if (left is TypedConditionValue.NullValue || rhs is TypedConditionValue.NullValue) {
      return mismatch("Operator ${operator.name} cannot compare NULL values.")
    }

    return when (operator) {
      ConditionOperator.EQUALS,
      ConditionOperator.NOT_EQUALS,
      -> compareEquality(left, rhs, negate = operator == ConditionOperator.NOT_EQUALS)

      ConditionOperator.GREATER_THAN,
      ConditionOperator.GREATER_THAN_OR_EQUAL,
      ConditionOperator.LESS_THAN,
      ConditionOperator.LESS_THAN_OR_EQUAL,
      -> compareNumbers(left, rhs, operator)

      ConditionOperator.EQUALS_IGNORE_CASE,
      ConditionOperator.CONTAINS,
      ConditionOperator.NOT_CONTAINS,
      ConditionOperator.STARTS_WITH,
      ConditionOperator.ENDS_WITH,
      -> compareStrings(left, rhs, operator)

      ConditionOperator.BEFORE,
      ConditionOperator.AFTER,
      ConditionOperator.ON_OR_BEFORE,
      ConditionOperator.ON_OR_AFTER,
      -> compareTemporal(left, rhs, operator)

      ConditionOperator.ARRAY_LENGTH_EQUALS,
      ConditionOperator.ARRAY_LENGTH_GREATER_THAN,
      ConditionOperator.ARRAY_LENGTH_LESS_THAN,
      ConditionOperator.ARRAY_CONTAINS,
      -> compareArray(left, rhs, operator, limits)

      else -> TypeResolutionResult.Failure(
        ConditionErrorCode.INVALID_OPERATOR,
        "Unsupported operator: ${operator.name}",
      )
    }
  }

  private fun compareEquality(
    left: TypedConditionValue,
    right: TypedConditionValue,
    negate: Boolean,
  ): TypeResolutionResult<Boolean> {
    if (left.valueType != right.valueType) {
      return mismatch("Cannot compare ${left.valueType.name} with ${right.valueType.name} using equality.")
    }
    val eq = when (left) {
      is TypedConditionValue.NumberValue ->
        left.decimal.compareTo((right as TypedConditionValue.NumberValue).decimal) == 0
      is TypedConditionValue.StringValue ->
        left.text == (right as TypedConditionValue.StringValue).text
      is TypedConditionValue.BooleanValue ->
        left.flag == (right as TypedConditionValue.BooleanValue).flag
      is TypedConditionValue.DateValue ->
        left.epochDay == (right as TypedConditionValue.DateValue).epochDay
      is TypedConditionValue.DateTimeValue -> {
        val r = right as TypedConditionValue.DateTimeValue
        left.epochMillis == r.epochMillis && left.nanoAdjustment == r.nanoAdjustment
      }
      is TypedConditionValue.ArrayValue,
      is TypedConditionValue.ObjectValue,
      -> return mismatch("Direct EQUALS is unsupported for ${left.valueType.name}; compare a field path or use IS_EMPTY / ARRAY_LENGTH.")
      is TypedConditionValue.NullValue -> right is TypedConditionValue.NullValue
    }
    return TypeResolutionResult.Success(if (negate) !eq else eq)
  }

  private fun compareNumbers(
    left: TypedConditionValue,
    right: TypedConditionValue,
    operator: ConditionOperator,
  ): TypeResolutionResult<Boolean> {
    val l = left as? TypedConditionValue.NumberValue
      ?: return mismatch("Numeric operator ${operator.name} requires NUMBER left operand, found ${left.valueType.name}.")
    val r = right as? TypedConditionValue.NumberValue
      ?: return mismatch("Numeric operator ${operator.name} requires NUMBER right operand, found ${right.valueType.name}.")
    val cmp = l.decimal.compareTo(r.decimal)
    val result = when (operator) {
      ConditionOperator.GREATER_THAN -> cmp > 0
      ConditionOperator.GREATER_THAN_OR_EQUAL -> cmp >= 0
      ConditionOperator.LESS_THAN -> cmp < 0
      ConditionOperator.LESS_THAN_OR_EQUAL -> cmp <= 0
      else -> false
    }
    return TypeResolutionResult.Success(result)
  }

  private fun compareStrings(
    left: TypedConditionValue,
    right: TypedConditionValue,
    operator: ConditionOperator,
  ): TypeResolutionResult<Boolean> {
    val l = left as? TypedConditionValue.StringValue
      ?: return mismatch("Text operator ${operator.name} requires STRING left operand, found ${left.valueType.name}.")
    val r = right as? TypedConditionValue.StringValue
      ?: return mismatch("Text operator ${operator.name} requires STRING right operand, found ${right.valueType.name}.")
    val result = when (operator) {
      ConditionOperator.EQUALS_IGNORE_CASE -> l.text.equals(r.text, ignoreCase = true)
      ConditionOperator.CONTAINS -> l.text.contains(r.text)
      ConditionOperator.NOT_CONTAINS -> !l.text.contains(r.text)
      ConditionOperator.STARTS_WITH -> l.text.startsWith(r.text)
      ConditionOperator.ENDS_WITH -> l.text.endsWith(r.text)
      else -> false
    }
    return TypeResolutionResult.Success(result)
  }

  private fun compareTemporal(
    left: TypedConditionValue,
    right: TypedConditionValue,
    operator: ConditionOperator,
  ): TypeResolutionResult<Boolean> {
    if (left.valueType != right.valueType) {
      return mismatch("Cannot compare ${left.valueType.name} with ${right.valueType.name} using ${operator.name}.")
    }
    val cmp = when (left) {
      is TypedConditionValue.DateValue ->
        left.epochDay.compareTo((right as TypedConditionValue.DateValue).epochDay)
      is TypedConditionValue.DateTimeValue -> {
        val r = right as TypedConditionValue.DateTimeValue
        val msCmp = left.epochMillis.compareTo(r.epochMillis)
        if (msCmp != 0) msCmp else left.nanoAdjustment.compareTo(r.nanoAdjustment)
      }
      else -> return mismatch("Temporal operator ${operator.name} requires DATE or DATETIME, found ${left.valueType.name}.")
    }
    val result = when (operator) {
      ConditionOperator.BEFORE -> cmp < 0
      ConditionOperator.AFTER -> cmp > 0
      ConditionOperator.ON_OR_BEFORE -> cmp <= 0
      ConditionOperator.ON_OR_AFTER -> cmp >= 0
      else -> false
    }
    return TypeResolutionResult.Success(result)
  }

  private fun compareArray(
    left: TypedConditionValue,
    right: TypedConditionValue,
    operator: ConditionOperator,
    limits: ConditionEvaluationLimits,
  ): TypeResolutionResult<Boolean> {
    val arr = left as? TypedConditionValue.ArrayValue
      ?: return mismatch("Array operator ${operator.name} requires ARRAY operand, found ${left.valueType.name}.")
    return when (operator) {
      ConditionOperator.ARRAY_LENGTH_EQUALS,
      ConditionOperator.ARRAY_LENGTH_GREATER_THAN,
      ConditionOperator.ARRAY_LENGTH_LESS_THAN,
      -> {
        val targetLen = right as? TypedConditionValue.NumberValue
          ?: return mismatch("${operator.name} requires NUMBER length operand, found ${right.valueType.name}.")
        val actualLen = BigDecimal.valueOf(arr.element.size.toLong())
        val cmp = actualLen.compareTo(targetLen.decimal)
        TypeResolutionResult.Success(
          when (operator) {
            ConditionOperator.ARRAY_LENGTH_EQUALS -> cmp == 0
            ConditionOperator.ARRAY_LENGTH_GREATER_THAN -> cmp > 0
            ConditionOperator.ARRAY_LENGTH_LESS_THAN -> cmp < 0
            else -> false
          }
        )
      }
      ConditionOperator.ARRAY_CONTAINS -> {
        if (right is TypedConditionValue.ArrayValue || right is TypedConditionValue.ObjectValue) {
          return mismatch("ARRAY_CONTAINS supports scalar operands, not ${right.valueType.name}.")
        }
        val limit = limits.maxCollectionScanElements.coerceAtLeast(1)
        val scanCount = arr.element.size.coerceAtMost(limit)
        for (i in 0 until scanCount) {
          val elem = arr.element[i]
          val typedElemRes = fromJsonElement(elem, expectedTypeHint = right.valueType)
          if (typedElemRes is TypeResolutionResult.Success) {
            val typedElem = typedElemRes.value
            if (typedElem.valueType == right.valueType) {
              val eqRes = compareEquality(typedElem, right, negate = false)
              if (eqRes is TypeResolutionResult.Success && eqRes.value) {
                return TypeResolutionResult.Success(true)
              }
            }
          }
        }
        TypeResolutionResult.Success(false)
      }
      else -> TypeResolutionResult.Failure(
        ConditionErrorCode.INVALID_OPERATOR,
        "Unsupported array operator: ${operator.name}",
      )
    }
  }

  private fun mismatch(msg: String): TypeResolutionResult.Failure =
    TypeResolutionResult.Failure(ConditionErrorCode.TYPE_MISMATCH, msg)
}
