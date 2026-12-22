package com.uab.extraction

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Safely parses and resolves structured variable paths (e.g. "product", "product.name",
 * "product.price", "products[0].name", "matrix[1][2]") and controlled "{{...}}" templates.
 *
 * Security guarantees:
 * - Zero reflection, zero dynamic evaluation, zero code execution.
 * - Missing variables NEVER resolve silently to empty strings; returns VARIABLE_NOT_FOUND.
 * - Incompatible types (e.g., interpolating an OBJECT/ARRAY into a plain text input) return
 *   VARIABLE_TYPE_MISMATCH rather than corrupting input with raw "[object Object]".
 * - Templates are NEVER interpolated into JavaScript source code.
 */
object VariableResolver {
  private val json = Json { isLenient = false }
  private val templateTokenRegex = Regex("""\{\{\s*([^{}]+?)\s*\}\}""")
  private val identifierSegmentRegex = Regex("""^[a-zA-Z_][a-zA-Z0-9_]{0,63}$""")

  sealed interface PathSegment {
    data class Property(val key: String) : PathSegment
    data class Index(val index: Int) : PathSegment
  }

  data class ParsedPath(
    val rootName: String,
    val segments: List<PathSegment>,
  )

  fun containsTemplateReference(input: String?): Boolean =
    !input.isNullOrBlank() && (templateTokenRegex.containsMatchIn(input) || input.contains("{{"))

  fun hasMalformedTemplateSyntax(input: String?): Boolean {
    if (input.isNullOrBlank() || !input.contains("{{")) return false
    val matches = templateTokenRegex.findAll(input).toList()
    if (matches.isEmpty()) return true
    val stripped = templateTokenRegex.replace(input, "")
    if (stripped.contains("{{") || stripped.contains("}}")) return true
    return matches.any { match ->
      val path = match.groupValues[1].trim()
      path.isEmpty() || parsePath(path) is VariableResult.Failure
    }
  }

  fun extractTemplatePaths(input: String): List<String> =
    templateTokenRegex.findAll(input).map { it.groupValues[1].trim() }.toList()

  /**
   * Parses a variable path using a strict deterministic lexer without reflection or regex backtracking.
   */
  fun parsePath(rawPath: String): VariableResult<ParsedPath> {
    val path = rawPath.trim()
    if (path.isEmpty() || path.length > 256) {
      return VariableResult.Failure(
        code = VariableErrorCode.INVALID_PATH,
        message = "Variable path '$rawPath' is empty or exceeds maximum length.",
        variablePath = rawPath,
      )
    }

    var pos = 0
    val n = path.length

    fun readIdentifier(): String? {
      val start = pos
      if (pos >= n || !(path[pos].isLetter() || path[pos] == '_')) return null
      pos++
      while (pos < n && (path[pos].isLetterOrDigit() || path[pos] == '_')) {
        pos++
      }
      val ident = path.substring(start, pos)
      return if (identifierSegmentRegex.matches(ident)) ident else null
    }

    val root = readIdentifier() ?: return VariableResult.Failure(
      code = VariableErrorCode.INVALID_PATH,
      message = "Invalid variable root identifier in path '$rawPath'.",
      variablePath = rawPath,
    )

    val segments = mutableListOf<PathSegment>()
    while (pos < n) {
      when (path[pos]) {
        '.' -> {
          pos++
          val prop = readIdentifier() ?: return VariableResult.Failure(
            code = VariableErrorCode.INVALID_PATH,
            message = "Expected property identifier after '.' in path '$rawPath'.",
            variablePath = rawPath,
          )
          segments.add(PathSegment.Property(prop))
        }
        '[' -> {
          pos++
          val numStart = pos
          while (pos < n && path[pos].isDigit()) pos++
          if (pos == numStart || pos >= n || path[pos] != ']') {
            return VariableResult.Failure(
              code = VariableErrorCode.INVALID_PATH,
              message = "Invalid array index syntax in path '$rawPath'. Expected non-negative integer like [0].",
              variablePath = rawPath,
            )
          }
          val idx = path.substring(numStart, pos).toIntOrNull() ?: return VariableResult.Failure(
            code = VariableErrorCode.INVALID_PATH,
            message = "Array index out of range in path '$rawPath'.",
            variablePath = rawPath,
          )
          pos++ // skip ']'
          segments.add(PathSegment.Index(idx))
        }
        else -> {
          return VariableResult.Failure(
            code = VariableErrorCode.INVALID_PATH,
            message = "Unexpected character '${path[pos]}' in variable path '$rawPath'.",
            variablePath = rawPath,
          )
        }
      }
    }

    return VariableResult.Success(ParsedPath(rootName = root, segments = segments))
  }

  /**
   * Resolves a parsed path against a map of variable names -> UabVariable.
   */
  fun resolveElement(
    rawPath: String,
    variablesByName: Map<String, UabVariable>,
  ): VariableResult<JsonElement> {
    val parsedRes = parsePath(rawPath)
    if (parsedRes is VariableResult.Failure) return parsedRes
    val parsed = (parsedRes as VariableResult.Success).value

    val rootVar = variablesByName[parsed.rootName]
      ?: return VariableResult.Failure(
        code = VariableErrorCode.VARIABLE_NOT_FOUND,
        message = "Variable '${parsed.rootName}' was not found in the active scope.",
        variablePath = rawPath,
      )

    var current: JsonElement = runCatching { json.parseToJsonElement(rootVar.valueJson) }.getOrElse {
      return VariableResult.Failure(
        code = VariableErrorCode.INVALID_JSON_VALUE,
        message = "Variable '${rootVar.name}' contains invalid structured JSON.",
        variablePath = rawPath,
      )
    }

    for (segment in parsed.segments) {
      when (segment) {
        is PathSegment.Property -> {
          if (current !is JsonObject) {
            return VariableResult.Failure(
              code = VariableErrorCode.VARIABLE_TYPE_MISMATCH,
              message = "Cannot read property '${segment.key}' on non-object value in path '$rawPath'.",
              variablePath = rawPath,
            )
          }
          val next = current[segment.key]
            ?: return VariableResult.Failure(
              code = VariableErrorCode.VARIABLE_NOT_FOUND,
              message = "Property '${segment.key}' does not exist in path '$rawPath'.",
              variablePath = rawPath,
            )
          current = next
        }
        is PathSegment.Index -> {
          if (current !is JsonArray) {
            return VariableResult.Failure(
              code = VariableErrorCode.VARIABLE_TYPE_MISMATCH,
              message = "Cannot index [${segment.index}] on non-array value in path '$rawPath'.",
              variablePath = rawPath,
            )
          }
          if (segment.index !in current.indices) {
            return VariableResult.Failure(
              code = VariableErrorCode.INDEX_OUT_OF_BOUNDS,
              message = "Array index [${segment.index}] is out of bounds (size ${current.size}) in path '$rawPath'.",
              variablePath = rawPath,
            )
          }
          current = current[segment.index]
        }
      }
    }

    return VariableResult.Success(current)
  }

  /**
   * Interpolates "{{path}}" placeholders into a plain scalar string suitable for form text input,
   * select option matching, or URL query parameters.
   *
   * Rejects OBJECT, ARRAY, and NULL values with VARIABLE_TYPE_MISMATCH unless allowNullAsEmpty is false (default).
   */
  fun interpolateScalarTemplate(
    template: String,
    variablesByName: Map<String, UabVariable>,
  ): VariableResult<String> {
    if (!containsTemplateReference(template)) {
      return VariableResult.Success(template)
    }
    if (hasMalformedTemplateSyntax(template)) {
      return VariableResult.Failure(
        code = VariableErrorCode.INVALID_PATH,
        message = "Malformed variable template syntax in '$template'.",
        variablePath = template,
      )
    }

    val builder = StringBuilder(template.length)
    var lastIndex = 0

    for (match in templateTokenRegex.findAll(template)) {
      builder.append(template, lastIndex, match.range.first)
      val rawPath = match.groupValues[1].trim()
      when (val resolved = resolveElement(rawPath, variablesByName)) {
        is VariableResult.Failure -> return resolved
        is VariableResult.Success -> {
          val element = resolved.value
          val scalarText = formatScalarElement(element, rawPath)
          if (scalarText is VariableResult.Failure) return scalarText
          builder.append((scalarText as VariableResult.Success).value)
        }
      }
      lastIndex = match.range.last + 1
    }
    builder.append(template, lastIndex, template.length)
    return VariableResult.Success(builder.toString())
  }

  private fun formatScalarElement(element: JsonElement, rawPath: String): VariableResult<String> = when (element) {
    is JsonNull -> VariableResult.Failure(
      code = VariableErrorCode.VARIABLE_TYPE_MISMATCH,
      message = "Variable '$rawPath' is NULL and cannot be interpolated as text.",
      variablePath = rawPath,
    )
    is JsonObject -> VariableResult.Failure(
      code = VariableErrorCode.VARIABLE_TYPE_MISMATCH,
      message = "Variable '$rawPath' is an OBJECT; specify a scalar field path (e.g. '$rawPath.field').",
      variablePath = rawPath,
    )
    is JsonArray -> VariableResult.Failure(
      code = VariableErrorCode.VARIABLE_TYPE_MISMATCH,
      message = "Variable '$rawPath' is an ARRAY; specify an index path (e.g. '$rawPath[0]').",
      variablePath = rawPath,
    )
    is JsonPrimitive -> {
      if (element.isString) {
        VariableResult.Success(element.content)
      } else {
        VariableResult.Success(element.content)
      }
    }
  }

  fun inferDataType(element: JsonElement): VariableDataType = when (element) {
    is JsonNull -> VariableDataType.NULL
    is JsonObject -> VariableDataType.OBJECT
    is JsonArray -> VariableDataType.ARRAY
    is JsonPrimitive -> when {
      element.isString -> VariableDataType.STRING
      element.booleanOrNull != null -> VariableDataType.BOOLEAN
      element.doubleOrNull != null -> VariableDataType.NUMBER
      else -> VariableDataType.STRING
    }
  }
}
