package com.uab.extraction

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtractionExporterTest {

  private fun sampleCollectionRun(): ExtractionRunResult = ExtractionRunResult(
    id = "run_export_1",
    executionId = "exec_1",
    definitionId = "def_1",
    definitionName = "Catalog Export",
    profileId = "p1",
    tabId = "tab1",
    sourcePageUrl = "https://shop.example.com/search?q=desk&token=supersecret",
    status = ExtractionRunStatus.PARTIALLY_COMPLETED,
    isCollection = true,
    recordCount = 2,
    isPartialResult = true,
    durationMillis = 120L,
    structuredDataJson = """
      [
        {"title":"Standing Desk, Pro","price":599,"notes":"Includes \"cable tray\"\nFast ship","meta":{"color":"oak"}},
        {"title":"Monitor Arm","price":89.5,"notes":null,"meta":{"color":"black"}}
      ]
    """.trimIndent(),
    recordsJson = listOf(
      """{"title":"Standing Desk, Pro","price":599,"notes":"Includes \"cable tray\"\nFast ship","meta":{"color":"oak"}}""",
      """{"title":"Monitor Arm","price":89.5,"notes":null,"meta":{"color":"black"}}""",
    ),
    warnings = listOf(
      ExtractionWarning(code = ExtractionErrorCode.RECORD_LIMIT_REACHED, message = "Reached 2 record cap"),
    ),
    createdAtMillis = 1700000000L,
  )

  @Test
  fun `JSON exporter emits valid UTF-8 envelope and strips sensitive query token from source URL`() {
    val run = sampleCollectionRun()
    val jsonOut = ExtractionJsonExporter.exportToPrettyJson(run, includeMetadataEnvelope = true)
    val root = Json.parseToJsonElement(jsonOut).jsonObject

    assertEquals("run_export_1", root["runId"]!!.jsonPrimitive.content)
    assertEquals("Catalog Export", root["definitionName"]!!.jsonPrimitive.content)
    assertEquals(2, root["recordCount"]!!.jsonPrimitive.content.toInt())
    assertFalse("Sensitive query parameter must be redacted", root["sourcePageUrl"]!!.jsonPrimitive.content.contains("supersecret"))
    assertEquals(2, root["data"]!!.jsonArray.size)
  }

  @Test
  fun `CSV exporter follows RFC 4180 quoting CRLF stable column order and nested JSON cell formatting`() {
    val run = sampleCollectionRun()
    val csv = ExtractionCsvExporter.exportToCsv(
      run = run,
      orderedFieldNames = listOf("title", "price", "notes", "meta"),
    )

    assertTrue(csv.endsWith("\r\n"))
    val lines = csv.split("\r\n").filter { it.isNotEmpty() }
    // Header must respect orderedFieldNames strictly
    assertEquals("title,price,notes,meta", lines[0])
    // Row 1 has embedded comma, escaped double quotes, embedded newline, and quoted nested JSON object
    assertTrue(csv.contains("\"Standing Desk, Pro\",599,\"Includes \"\"cable tray\"\"\nFast ship\",\"{\"\"color\"\":\"\"oak\"\"}\""))
    // Row 2 represents null cleanly as empty cell
    assertTrue(lines.last().startsWith("Monitor Arm,89.5,,"))
  }
}
