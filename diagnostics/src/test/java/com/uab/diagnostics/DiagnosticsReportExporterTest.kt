package com.uab.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsReportExporterTest {

  private val sampleEnv = DiagnosticsEnvironmentSnapshot(
    appName = "UAB Browser",
    appPackageId = "com.aistudio.uab.tujqag",
    appVersionName = "1.0.1",
    appVersionCode = 2,
    androidRelease = "15",
    androidApiLevel = 35,
    deviceManufacturer = "Google",
    deviceModel = "Pixel",
    webViewPackageName = "com.google.android.webview",
    webViewVersionName = "131.0.0.0",
    multiProfileSupported = true,
    multiProfileNotes = "Supported",
    httpsOnlyEnabled = true,
    javaScriptEnabled = true,
    defaultUserAgentMode = "MOBILE",
    searchEngine = "DUCKDUCKGO",
    autoSuspendBackgroundTabs = true,
    maxTabsPerProfile = 25,
    maxLiveWebViewsPerProfile = 4,
  )

  @Test
  fun `selectEventsForScope FAILED_ONLY includes errors and blocked or http error warnings only`() {
    val events = listOf(
      DiagnosticEvent(id = 1, actionName = "WEBVIEW_SSL_ERROR", severity = DiagnosticSeverity.ERROR, status = "SSL_ERROR_3"),
      DiagnosticEvent(id = 2, actionName = "WEBVIEW_HTTP_ERROR", severity = DiagnosticSeverity.WARNING, status = "HTTP_404"),
      DiagnosticEvent(id = 3, actionName = "HTTPS_ONLY_SUBFRAME_BLOCKED", severity = DiagnosticSeverity.WARNING, status = "BLOCKED"),
      DiagnosticEvent(id = 4, actionName = "HTTPS_ONLY_UPGRADE", severity = DiagnosticSeverity.WARNING, status = "UPGRADED_TO_HTTPS"),
      DiagnosticEvent(id = 5, actionName = "PAGE_LOAD_FINISHED", severity = DiagnosticSeverity.INFO, status = "LOADED"),
    )

    val failedOnly = DiagnosticsReportExporter.selectEventsForScope(events, DiagnosticsExportScope.FAILED_ONLY)
    assertEquals(listOf(1L, 2L, 3L), failedOnly.map { it.id })

    val allEvents = DiagnosticsReportExporter.selectEventsForScope(events, DiagnosticsExportScope.ALL_EVENTS)
    assertEquals(5, allEvents.size)
  }

  @Test
  fun `exportJson redacts secrets includes environment hints and recent context`() {
    val events = listOf(
      DiagnosticEvent(
        id = 10,
        profileId = "default_profile",
        currentUrl = "https://myserver.local/login?token=secretToken999&tab=1",
        actionName = "WEBVIEW_SSL_ERROR",
        severity = DiagnosticSeverity.ERROR,
        timestampMillis = 1_700_000_000_000L,
        status = "SSL_ERROR_3",
        errorDetails = "SSL/TLS error: Untrusted certificate password=mySecretPassword",
      ),
      DiagnosticEvent(
        id = 9,
        profileId = "default_profile",
        currentUrl = "https://myserver.local/login",
        actionName = "NAVIGATION_REQUESTED",
        severity = DiagnosticSeverity.INFO,
        timestampMillis = 1_699_999_999_000L,
        status = "HTTPS_ONLY",
      ),
    )
    val runs = listOf(
      FailedAutomationRunSummary(
        executionId = "exec-1",
        recordingName = "Checkout Flow",
        profileId = "default_profile",
        finalStatus = "FAILED",
        failedActionCount = 1,
        totalActionCount = 4,
        startedAtMillis = 1_699_999_900_000L,
        failureSummary = "Element not found with bearer eyJhbGciOiJIUzI1NiJ9.payload.sig",
      )
    )

    val json = DiagnosticsReportExporter.exportJson(
      events = events,
      environment = sampleEnv,
      scope = DiagnosticsExportScope.FAILED_ONLY,
      failedAutomationRuns = runs,
      exportedAtMillis = 1_700_000_001_000L,
    )

    assertTrue(json.contains("\"schemaVersion\": \"UAB_DIAGNOSTICS_EXPORT_V1\""))
    assertTrue(json.contains("\"exportScope\": \"FAILED_ONLY\""))
    assertTrue(json.contains("\"exportedEventCount\": 1"))
    assertTrue(json.contains("\"failedOrBlockedEventCount\": 1"))
    assertTrue(json.contains("\"httpsOnlyEnabled\": true"))
    assertTrue(json.contains("\"troubleshootingHint\": \"TLS/SSL certificate validation failed"))
    assertTrue(json.contains("\"recentContextTimeline\": ["))
    assertTrue(json.contains("\"failedAutomationRuns\": ["))
    assertFalse("Raw token must never appear in exported JSON", json.contains("secretToken999"))
    assertFalse("Raw password must never appear in exported JSON", json.contains("mySecretPassword"))
    assertFalse("Raw JWT must never appear in exported JSON", json.contains("eyJhbGciOiJIUzI1NiJ9"))
    assertTrue(json.contains("token=[REDACTED]"))
  }

  @Test
  fun `exportPlainText includes human-readable troubleshooting details and redacts secrets`() {
    val events = listOf(
      DiagnosticEvent(
        id = 1,
        currentUrl = "https://192.168.1.10:3000/?api_key=leakMe123",
        actionName = "WEBVIEW_LOAD_ERROR",
        severity = DiagnosticSeverity.ERROR,
        timestampMillis = 1_700_000_000_000L,
        status = "ERROR_-6",
        errorDetails = "net::ERR_CONNECTION_REFUSED",
      )
    )

    val txt = DiagnosticsReportExporter.exportPlainText(
      events = events,
      environment = sampleEnv,
      scope = DiagnosticsExportScope.FAILED_ONLY,
      exportedAtMillis = 1_700_000_001_000L,
    )

    assertTrue(txt.contains("=== UAB DIAGNOSTICS TROUBLESHOOTING REPORT ==="))
    assertTrue(txt.contains("FAILED & BLOCKED EVENTS (1)"))
    assertTrue(txt.contains("WEBVIEW_LOAD_ERROR"))
    assertTrue(txt.contains("Hint: Connection refused or unreachable"))
    assertFalse(txt.contains("leakMe123"))
    assertTrue(txt.contains("api_key=[REDACTED]"))
  }

  @Test
  fun `suggestedFileName uses scope prefix and extension`() {
    val failedJson = DiagnosticsReportExporter.suggestedFileName(DiagnosticsExportScope.FAILED_ONLY, "json", 1_700_000_000_000L)
    val allTxt = DiagnosticsReportExporter.suggestedFileName(DiagnosticsExportScope.ALL_EVENTS, "txt", 1_700_000_000_000L)
    assertTrue(failedJson.startsWith("uab-failed-diagnostics-"))
    assertTrue(failedJson.endsWith(".json"))
    assertTrue(allTxt.startsWith("uab-all-diagnostics-"))
    assertTrue(allTxt.endsWith(".txt"))
    assertNotNull(DiagnosticsReportExporter.troubleshootingHintFor(
      DiagnosticEvent(actionName = "WEBVIEW_RENDER_CRASH", status = "RENDER_PROCESS_GONE")
    ))
  }
}
