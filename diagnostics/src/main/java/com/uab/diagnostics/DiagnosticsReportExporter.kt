package com.uab.diagnostics

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class DiagnosticsExportScope {
  FAILED_ONLY,
  ALL_EVENTS,
}

data class DiagnosticsEnvironmentSnapshot(
  val appName: String = "UAB Browser",
  val appPackageId: String = "",
  val appVersionName: String = "",
  val appVersionCode: Int = 0,
  val androidRelease: String = "",
  val androidApiLevel: Int = 0,
  val deviceManufacturer: String = "",
  val deviceModel: String = "",
  val webViewPackageName: String = "",
  val webViewVersionName: String = "",
  val multiProfileSupported: Boolean = false,
  val multiProfileNotes: String = "",
  val httpsOnlyEnabled: Boolean = true,
  val javaScriptEnabled: Boolean = true,
  val defaultUserAgentMode: String = "",
  val searchEngine: String = "",
  val autoSuspendBackgroundTabs: Boolean = true,
  val maxTabsPerProfile: Int = 0,
  val maxLiveWebViewsPerProfile: Int = 0,
)

data class FailedAutomationRunSummary(
  val executionId: String,
  val recordingName: String,
  val profileId: String,
  val finalStatus: String,
  val failedActionCount: Int,
  val totalActionCount: Int,
  val startedAtMillis: Long,
  val failureSummary: String? = null,
)

/**
 * Privacy-safe exporter for UAB diagnostic logs and troubleshooting reports.
 *
 * All URLs, status fields, messages, and automation summaries are re-redacted via
 * [InMemoryDiagnosticsLogger.sanitizeUrl] and [SensitiveDataRedactor.redact] before serialization.
 */
object DiagnosticsReportExporter {
  const val SCHEMA_VERSION = "UAB_DIAGNOSTICS_EXPORT_V1"
  private const val MAX_CONTEXT_EVENTS = 15

  fun isFailureOrBlockedEvent(event: DiagnosticEvent): Boolean {
    if (event.severity == DiagnosticSeverity.ERROR) return true
    if (event.severity == DiagnosticSeverity.WARNING) {
      val actionUpper = event.actionName.uppercase(Locale.US)
      val statusUpper = event.status.uppercase(Locale.US)
      if (actionUpper.contains("ERROR") ||
        actionUpper.contains("FAIL") ||
        actionUpper.contains("BLOCKED") ||
        actionUpper.contains("REJECTED") ||
        actionUpper.contains("CRASH")
      ) {
        return true
      }
      if (statusUpper.contains("FAIL") ||
        statusUpper.contains("ERROR") ||
        statusUpper.contains("BLOCKED") ||
        statusUpper.startsWith("HTTP_4") ||
        statusUpper.startsWith("HTTP_5")
      ) {
        return true
      }
    }
    return false
  }

  fun selectEventsForScope(
    events: List<DiagnosticEvent>,
    scope: DiagnosticsExportScope,
  ): List<DiagnosticEvent> = when (scope) {
    DiagnosticsExportScope.FAILED_ONLY -> events.filter(::isFailureOrBlockedEvent)
    DiagnosticsExportScope.ALL_EVENTS -> events
  }

  fun suggestedFileName(
    scope: DiagnosticsExportScope,
    extension: String,
    nowMillis: Long = System.currentTimeMillis(),
  ): String {
    val stamp = formatFileTimestamp(nowMillis)
    val prefix = if (scope == DiagnosticsExportScope.FAILED_ONLY) {
      "uab-failed-diagnostics"
    } else {
      "uab-all-diagnostics"
    }
    val cleanExt = extension.trim().trimStart('.').ifBlank { "json" }
    return "$prefix-$stamp.$cleanExt"
  }

  fun troubleshootingHintFor(event: DiagnosticEvent): String? {
    val action = event.actionName.uppercase(Locale.US)
    val status = event.status.uppercase(Locale.US)
    val details = event.errorDetails.orEmpty().uppercase(Locale.US)
    return when {
      action.contains("SSL") || status.contains("SSL") || details.contains("SSL") || details.contains("CERTIFICATE") ->
        "TLS/SSL certificate validation failed. Verify the server certificate chain, hostname, and device clock, or test over HTTP only on trusted local networks."
      details.contains("ERR_CLEARTEXT_NOT_PERMITTED") || action.contains("HTTPS_ONLY") ->
        "HTTP request was blocked or upgraded by HTTPS-Only policy. If targeting an HTTP-only server, disable HTTPS-Only Upgrade in Settings or tap Allow HTTP & Retry."
      status == "ERROR_-2" || details.contains("ERR_NAME_NOT_RESOLVED") || details.contains("HOST") ->
        "DNS lookup failed. Verify the domain spelling, local network/VPN DNS resolution, and internet connectivity."
      status == "ERROR_-6" || details.contains("ERR_CONNECTION_REFUSED") || details.contains("CONNECT") ->
        "Connection refused or unreachable. Confirm the target server/port is listening and reachable from this Android device."
      status == "ERROR_-8" || details.contains("TIMEOUT") ->
        "Request timed out. Check network latency, firewall rules, or server responsiveness."
      action.contains("RENDER_CRASH") ->
        "WebView renderer process crashed or was killed by Android under memory pressure. Reload the tab or lower Max active WebViews in Settings."
      status.startsWith("HTTP_4") ->
        "HTTP 4xx client error returned by the server. Verify URL path, authentication state, and request permissions."
      status.startsWith("HTTP_5") ->
        "HTTP 5xx server error returned by the remote host. Inspect server logs for backend failures."
      action.contains("UNSUPPORTED_SCHEME") ->
        "Navigation to a non-HTTP(S) scheme was blocked by browser security policy."
      else -> null
    }
  }

  fun exportJson(
    events: List<DiagnosticEvent>,
    environment: DiagnosticsEnvironmentSnapshot,
    scope: DiagnosticsExportScope = DiagnosticsExportScope.FAILED_ONLY,
    failedAutomationRuns: List<FailedAutomationRunSummary> = emptyList(),
    exportedAtMillis: Long = System.currentTimeMillis(),
  ): String {
    val failedEvents = events.filter(::isFailureOrBlockedEvent)
    val exportedEvents = selectEventsForScope(events, scope)
    val contextEvents = if (scope == DiagnosticsExportScope.FAILED_ONLY) {
      events.take(MAX_CONTEXT_EVENTS)
    } else {
      emptyList()
    }
    val errorCount = events.count { it.severity == DiagnosticSeverity.ERROR }
    val warningCount = events.count { it.severity == DiagnosticSeverity.WARNING }
    val infoCount = events.count { it.severity == DiagnosticSeverity.INFO }

    val sb = StringBuilder(2048)
    sb.appendLine("{")
    sb.appendLine("  \"schemaVersion\": ${q(SCHEMA_VERSION)},")
    sb.appendLine("  \"exportedAtUtc\": ${q(formatIsoUtc(exportedAtMillis))},")
    sb.appendLine("  \"exportedAtMillis\": $exportedAtMillis,")
    sb.appendLine("  \"exportScope\": ${q(scope.name)},")
    sb.appendLine("  \"privacyRedacted\": true,")
    sb.appendLine("  \"summary\": {")
    sb.appendLine("    \"totalBufferedEvents\": ${events.size},")
    sb.appendLine("    \"exportedEventCount\": ${exportedEvents.size},")
    sb.appendLine("    \"failedOrBlockedEventCount\": ${failedEvents.size},")
    sb.appendLine("    \"errorCount\": $errorCount,")
    sb.appendLine("    \"warningCount\": $warningCount,")
    sb.appendLine("    \"infoCount\": $infoCount,")
    sb.appendLine("    \"failedAutomationRunCount\": ${failedAutomationRuns.size}")
    sb.appendLine("  },")
    sb.appendLine("  \"environment\": {")
    sb.appendLine("    \"appName\": ${q(redactText(environment.appName))},")
    sb.appendLine("    \"appPackageId\": ${q(redactText(environment.appPackageId))},")
    sb.appendLine("    \"appVersionName\": ${q(redactText(environment.appVersionName))},")
    sb.appendLine("    \"appVersionCode\": ${environment.appVersionCode},")
    sb.appendLine("    \"androidRelease\": ${q(redactText(environment.androidRelease))},")
    sb.appendLine("    \"androidApiLevel\": ${environment.androidApiLevel},")
    sb.appendLine("    \"deviceManufacturer\": ${q(redactText(environment.deviceManufacturer))},")
    sb.appendLine("    \"deviceModel\": ${q(redactText(environment.deviceModel))},")
    sb.appendLine("    \"webViewPackageName\": ${q(redactText(environment.webViewPackageName))},")
    sb.appendLine("    \"webViewVersionName\": ${q(redactText(environment.webViewVersionName))},")
    sb.appendLine("    \"multiProfileSupported\": ${environment.multiProfileSupported},")
    sb.appendLine("    \"multiProfileNotes\": ${q(redactText(environment.multiProfileNotes))},")
    sb.appendLine("    \"browserSettings\": {")
    sb.appendLine("      \"httpsOnlyEnabled\": ${environment.httpsOnlyEnabled},")
    sb.appendLine("      \"javaScriptEnabled\": ${environment.javaScriptEnabled},")
    sb.appendLine("      \"defaultUserAgentMode\": ${q(redactText(environment.defaultUserAgentMode))},")
    sb.appendLine("      \"searchEngine\": ${q(redactText(environment.searchEngine))},")
    sb.appendLine("      \"autoSuspendBackgroundTabs\": ${environment.autoSuspendBackgroundTabs},")
    sb.appendLine("      \"maxTabsPerProfile\": ${environment.maxTabsPerProfile},")
    sb.appendLine("      \"maxLiveWebViewsPerProfile\": ${environment.maxLiveWebViewsPerProfile}")
    sb.appendLine("    }")
    sb.appendLine("  },")

    sb.append("  \"events\": ")
    appendEventArrayJson(sb, exportedEvents, includeHints = true)
    sb.appendLine(",")

    sb.append("  \"recentContextTimeline\": ")
    appendEventArrayJson(sb, contextEvents, includeHints = false)
    sb.appendLine(",")

    sb.append("  \"failedAutomationRuns\": ")
    appendFailedRunsJson(sb, failedAutomationRuns)
    sb.appendLine()
    sb.append("}")
    return sb.toString()
  }

  fun exportPlainText(
    events: List<DiagnosticEvent>,
    environment: DiagnosticsEnvironmentSnapshot,
    scope: DiagnosticsExportScope = DiagnosticsExportScope.FAILED_ONLY,
    failedAutomationRuns: List<FailedAutomationRunSummary> = emptyList(),
    exportedAtMillis: Long = System.currentTimeMillis(),
  ): String {
    val failedEvents = events.filter(::isFailureOrBlockedEvent)
    val exportedEvents = selectEventsForScope(events, scope)
    val contextEvents = if (scope == DiagnosticsExportScope.FAILED_ONLY) {
      events.take(MAX_CONTEXT_EVENTS)
    } else {
      emptyList()
    }

    val sb = StringBuilder(2048)
    sb.appendLine("=== UAB DIAGNOSTICS TROUBLESHOOTING REPORT ===")
    sb.appendLine("Schema: $SCHEMA_VERSION")
    sb.appendLine("Exported (UTC): ${formatIsoUtc(exportedAtMillis)}")
    sb.appendLine("Scope: ${scope.name} (Privacy Redacted: YES)")
    sb.appendLine()
    sb.appendLine("--- ENVIRONMENT & BROWSER CONFIGURATION ---")
    sb.appendLine("App: ${redactText(environment.appName)} ${redactText(environment.appVersionName)} (${environment.appVersionCode}) [${redactText(environment.appPackageId)}]")
    sb.appendLine("Device: ${redactText(environment.deviceManufacturer)} ${redactText(environment.deviceModel)} • Android ${redactText(environment.androidRelease)} (API ${environment.androidApiLevel})")
    sb.appendLine("WebView: ${redactText(environment.webViewPackageName)} ${redactText(environment.webViewVersionName)}")
    sb.appendLine("Multi-Profile API: ${if (environment.multiProfileSupported) "Supported" else "Unavailable"} (${redactText(environment.multiProfileNotes)})")
    sb.appendLine("Settings: httpsOnly=${environment.httpsOnlyEnabled}, javaScript=${environment.javaScriptEnabled}, ua=${redactText(environment.defaultUserAgentMode)}, search=${redactText(environment.searchEngine)}, autoSuspend=${environment.autoSuspendBackgroundTabs}, maxTabs=${environment.maxTabsPerProfile}, maxLiveWebViews=${environment.maxLiveWebViewsPerProfile}")
    sb.appendLine("Counts: total=${events.size}, failedOrBlocked=${failedEvents.size}, errors=${events.count { it.severity == DiagnosticSeverity.ERROR }}, warnings=${events.count { it.severity == DiagnosticSeverity.WARNING }}, info=${events.count { it.severity == DiagnosticSeverity.INFO }}, failedAutomationRuns=${failedAutomationRuns.size}")
    sb.appendLine()

    val sectionHeading = if (scope == DiagnosticsExportScope.FAILED_ONLY) {
      "--- FAILED & BLOCKED EVENTS (${exportedEvents.size}) ---"
    } else {
      "--- DIAGNOSTIC EVENTS (${exportedEvents.size}) ---"
    }
    sb.appendLine(sectionHeading)
    if (exportedEvents.isEmpty()) {
      sb.appendLine("(No matching events recorded in current session)")
    } else {
      exportedEvents.forEachIndexed { index, event ->
        val safeUrl = InMemoryDiagnosticsLogger.sanitizeUrl(event.currentUrl)
        val safeStatus = redactText(event.status)
        val safeDetails = event.errorDetails?.let(::redactText).orEmpty()
        sb.appendLine("[#${index + 1}] ${formatIsoUtc(event.timestampMillis)} | ${event.severity.name} | ${redactText(event.actionName)} | status=$safeStatus")
        if (safeUrl.isNotBlank()) {
          sb.appendLine("     URL: $safeUrl")
        }
        if (safeDetails.isNotBlank()) {
          sb.appendLine("     Details: $safeDetails")
        }
        val meta = buildList {
          event.profileId?.takeIf { it.isNotBlank() }?.let { add("profile=${redactText(it)}") }
          event.workflowId?.takeIf { it.isNotBlank() }?.let { add("workflow=${redactText(it)}") }
          if (event.durationMillis > 0L) add("durationMs=${event.durationMillis}")
          if (event.retryAttempts > 0) add("retries=${event.retryAttempts}")
        }
        if (meta.isNotEmpty()) {
          sb.appendLine("     Context: ${meta.joinToString(", ")}")
        }
        val hint = troubleshootingHintFor(event)
        if (!hint.isNullOrBlank()) {
          sb.appendLine("     Hint: $hint")
        }
      }
    }

    if (contextEvents.isNotEmpty()) {
      sb.appendLine()
      sb.appendLine("--- RECENT TIMELINE CONTEXT (LATEST ${contextEvents.size}) ---")
      contextEvents.forEach { event ->
        val safeUrl = InMemoryDiagnosticsLogger.sanitizeUrl(event.currentUrl)
        val urlSuffix = if (safeUrl.isNotBlank()) " | $safeUrl" else ""
        sb.appendLine("${formatIsoUtc(event.timestampMillis)} | ${event.severity.name} | ${redactText(event.actionName)} | ${redactText(event.status)}$urlSuffix")
      }
    }

    if (failedAutomationRuns.isNotEmpty()) {
      sb.appendLine()
      sb.appendLine("--- RECENT FAILED AUTOMATION RUNS (${failedAutomationRuns.size}) ---")
      failedAutomationRuns.forEachIndexed { idx, run ->
        sb.appendLine("[#${idx + 1}] ${formatIsoUtc(run.startedAtMillis)} | ${redactText(run.recordingName)} | status=${redactText(run.finalStatus)} | failed=${run.failedActionCount}/${run.totalActionCount} | profile=${redactText(run.profileId)}")
        val summary = run.failureSummary?.let(::redactText).orEmpty()
        if (summary.isNotBlank()) {
          sb.appendLine("     Summary: $summary")
        }
      }
    }

    return sb.toString().trimEnd()
  }

  private fun appendEventArrayJson(
    sb: StringBuilder,
    events: List<DiagnosticEvent>,
    includeHints: Boolean,
  ) {
    if (events.isEmpty()) {
      sb.append("[]")
      return
    }
    sb.appendLine("[")
    events.forEachIndexed { idx, event ->
      val safeUrl = InMemoryDiagnosticsLogger.sanitizeUrl(event.currentUrl)
      val safeAction = redactText(event.actionName)
      val safeStatus = redactText(event.status)
      val safeDetails = event.errorDetails?.let(::redactText)
      val hint = if (includeHints) troubleshootingHintFor(event) else null
      sb.appendLine("    {")
      sb.appendLine("      \"id\": ${event.id},")
      sb.appendLine("      \"timestampUtc\": ${q(formatIsoUtc(event.timestampMillis))},")
      sb.appendLine("      \"timestampMillis\": ${event.timestampMillis},")
      sb.appendLine("      \"severity\": ${q(event.severity.name)},")
      sb.appendLine("      \"actionName\": ${q(safeAction)},")
      sb.appendLine("      \"status\": ${q(safeStatus)},")
      sb.appendLine("      \"currentUrl\": ${q(safeUrl)},")
      sb.appendLine("      \"errorDetails\": ${qNullable(safeDetails)},")
      sb.appendLine("      \"profileId\": ${qNullable(event.profileId?.let(::redactText))},")
      sb.appendLine("      \"workflowId\": ${qNullable(event.workflowId?.let(::redactText))},")
      sb.appendLine("      \"durationMillis\": ${event.durationMillis},")
      sb.appendLine("      \"retryAttempts\": ${event.retryAttempts},")
      sb.appendLine("      \"troubleshootingHint\": ${qNullable(hint)}")
      sb.append("    }")
      if (idx < events.lastIndex) sb.appendLine(",") else sb.appendLine()
    }
    sb.append("  ]")
  }

  private fun appendFailedRunsJson(
    sb: StringBuilder,
    runs: List<FailedAutomationRunSummary>,
  ) {
    if (runs.isEmpty()) {
      sb.append("[]")
      return
    }
    sb.appendLine("[")
    runs.forEachIndexed { idx, run ->
      sb.appendLine("    {")
      sb.appendLine("      \"executionId\": ${q(redactText(run.executionId))},")
      sb.appendLine("      \"recordingName\": ${q(redactText(run.recordingName))},")
      sb.appendLine("      \"profileId\": ${q(redactText(run.profileId))},")
      sb.appendLine("      \"finalStatus\": ${q(redactText(run.finalStatus))},")
      sb.appendLine("      \"failedActionCount\": ${run.failedActionCount},")
      sb.appendLine("      \"totalActionCount\": ${run.totalActionCount},")
      sb.appendLine("      \"startedAtUtc\": ${q(formatIsoUtc(run.startedAtMillis))},")
      sb.appendLine("      \"startedAtMillis\": ${run.startedAtMillis},")
      sb.appendLine("      \"failureSummary\": ${qNullable(run.failureSummary?.let(::redactText))}")
      sb.append("    }")
      if (idx < runs.lastIndex) sb.appendLine(",") else sb.appendLine()
    }
    sb.append("  ]")
  }

  private fun redactText(raw: String): String =
    SensitiveDataRedactor.redact(raw)

  private fun formatIsoUtc(epochMillis: Long): String {
    val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
    sdf.timeZone = TimeZone.getTimeZone("UTC")
    return sdf.format(Date(epochMillis))
  }

  private fun formatFileTimestamp(epochMillis: Long): String {
    val sdf = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
    sdf.timeZone = TimeZone.getTimeZone("UTC")
    return sdf.format(Date(epochMillis))
  }

  private fun qNullable(value: String?): String = if (value == null) "null" else q(value)

  private fun q(value: String): String {
    val out = StringBuilder(value.length + 2)
    out.append('"')
    for (ch in value) {
      when (ch) {
        '"' -> out.append("\\\"")
        '\\' -> out.append("\\\\")
        '\b' -> out.append("\\b")
        '\u000C' -> out.append("\\f")
        '\n' -> out.append("\\n")
        '\r' -> out.append("\\r")
        '\t' -> out.append("\\t")
        else -> {
          if (ch.code < 0x20) {
            out.append(String.format(Locale.US, "\\u%04x", ch.code))
          } else {
            out.append(ch)
          }
        }
      }
    }
    out.append('"')
    return out.toString()
  }
}
