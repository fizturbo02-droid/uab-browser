package com.uab.extraction

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Exports structured extraction results to UTF-8 JSON and RFC 4180-compliant CSV.
 * Designed for use with Android Storage Access Framework (ACTION_CREATE_DOCUMENT)
 * with zero broad storage permissions.
 */
object ExtractionJsonExporter {
  private val prettyJson = Json {
    prettyPrint = true
    encodeDefaults = true
    isLenient = false
  }
  private val compactJson = Json { isLenient = false }

  fun exportToPrettyJson(
    run: ExtractionRunResult,
    includeMetadataEnvelope: Boolean = true,
  ): String {
    val parsedData = runCatching {
      compactJson.parseToJsonElement(run.structuredDataJson)
    }.getOrElse {
      if (run.isCollection) JsonArray(emptyList()) else JsonObject(emptyMap())
    }

    if (!includeMetadataEnvelope) {
      return prettyJson.encodeToString(JsonElement.serializer(), parsedData)
    }

    val envelope = buildJsonObject {
      put("runId", run.id)
      put("definitionId", run.definitionId)
      put("definitionName", run.definitionName)
      put("status", run.status.name)
      put("sourcePageUrl", ExtractionSanitizer.sanitizeUrl(run.sourcePageUrl))
      put("recordCount", run.recordCount)
      put("isPartialResult", run.isPartialResult)
      put("createdAtMillis", run.createdAtMillis)
      put("data", parsedData)
      if (run.warnings.isNotEmpty()) {
        put(
          "warnings",
          buildJsonArray {
            run.warnings.forEach { w ->
              add(
                buildJsonObject {
                  put("code", w.code.name)
                  put("message", w.message)
                  w.fieldName?.let { put("fieldName", it) }
                }
              )
            }
          },
        )
      }
      if (run.fieldErrors.isNotEmpty()) {
        put(
          "errors",
          buildJsonArray {
            run.fieldErrors.forEach { e ->
              add(
                buildJsonObject {
                  put("fieldName", e.fieldName)
                  put("code", e.code.name)
                  put("message", e.message)
                  e.recordIndex?.let { put("recordIndex", it) }
                }
              )
            }
          },
        )
      }
    }
    return prettyJson.encodeToString(JsonElement.serializer(), envelope)
  }

  fun suggestedFileName(run: ExtractionRunResult, extension: String): String {
    val safeName = run.definitionName.lowercase()
      .replace(Regex("[^a-z0-9]+"), "_")
      .trim('_')
      .take(40)
      .ifBlank { "uab_extraction" }
    return "${safeName}_${run.createdAtMillis}.$extension"
  }
}

/**
 * RFC 4180 UTF-8 CSV exporter:
 * - Deterministic, stable column ordering (definition field order first, then any additional keys alphabetically)
 * - Proper double-quote escaping for commas, quotes, CR, and LF
 * - Clean empty representation for null/missing values
 * - Compact JSON serialization for nested objects and arrays
 * - CRLF line endings per RFC 4180
 */
object ExtractionCsvExporter {
  private val json = Json { isLenient = false }

  fun exportToCsv(
    run: ExtractionRunResult,
    orderedFieldNames: List<String> = emptyList(),
  ): String {
    val rows = extractRowObjects(run)
    val columns = resolveStableColumns(rows, orderedFieldNames)
    if (columns.isEmpty()) return ""

    return buildString {
      append(columns.joinToString(",") { escapeCsvCell(it) })
      append("\r\n")
      rows.forEach { row ->
        val cells = columns.map { col ->
          formatCellValue(row[col])
        }
        append(cells.joinToString(",") { escapeCsvCell(it) })
        append("\r\n")
      }
    }
  }

  private fun extractRowObjects(run: ExtractionRunResult): List<JsonObject> {
    if (run.recordsJson.isNotEmpty()) {
      return run.recordsJson.mapNotNull { recStr ->
        runCatching { json.parseToJsonElement(recStr) as? JsonObject }.getOrNull()
      }
    }
    val parsed = runCatching { json.parseToJsonElement(run.structuredDataJson) }.getOrNull() ?: return emptyList()
    return when (parsed) {
      is JsonObject -> listOf(parsed)
      is JsonArray -> parsed.mapNotNull { it as? JsonObject }
      else -> emptyList()
    }
  }

  private fun resolveStableColumns(
    rows: List<JsonObject>,
    orderedFieldNames: List<String>,
  ): List<String> {
    val columns = linkedSetOf<String>()
    orderedFieldNames.filter { it.isNotBlank() }.forEach(columns::add)
    val extraKeys = linkedSetOf<String>()
    rows.forEach { row ->
      row.keys.forEach { key ->
        if (key !in columns) extraKeys.add(key)
      }
    }
    columns.addAll(extraKeys.sorted())
    return columns.toList()
  }

  private fun formatCellValue(element: JsonElement?): String = when (element) {
    null, is JsonNull -> ""
    is JsonPrimitive -> element.content
    is JsonObject, is JsonArray -> json.encodeToString(JsonElement.serializer(), element)
  }

  fun escapeCsvCell(value: String): String {
    val needsQuoting = value.contains(',') ||
      value.contains('"') ||
      value.contains('\n') ||
      value.contains('\r')
    if (!needsQuoting) return value
    val escaped = value.replace("\"", "\"\"")
    return "\"$escaped\""
  }
}
