package com.uab.diagnostics

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe, bounded, privacy-redacted diagnostics logger for browser, network, WebView,
 * profile, workflow, and automation events.
 *
 * Every recorded event passes through [SensitiveDataRedactor] and query-parameter secret masking
 * before storage so tokens, passwords, OTPs, and payment details never appear in logs or UI.
 */
class InMemoryDiagnosticsLogger(
  private val maxEvents: Int = 250,
) : DiagnosticsLogger {

  private val lock = Any()
  private val idGenerator = AtomicLong(1L)
  private val _events = MutableStateFlow<List<DiagnosticEvent>>(emptyList())
  val events: StateFlow<List<DiagnosticEvent>> = _events.asStateFlow()

  override val recentEvents: Flow<List<DiagnosticEvent>> = events

  override suspend fun log(event: DiagnosticEvent) {
    record(event)
  }

  override suspend fun clear() {
    clearNow()
  }

  fun record(event: DiagnosticEvent) {
    val sanitized = sanitizeEvent(event)
    synchronized(lock) {
      val updated = listOf(sanitized) + _events.value
      _events.value = if (updated.size > maxEvents) updated.take(maxEvents) else updated
    }
  }

  fun recordBrowserEvent(
    severity: DiagnosticSeverity,
    action: String,
    url: String? = null,
    status: String? = null,
    details: String? = null,
    profileId: String? = null,
  ) {
    record(
      DiagnosticEvent(
        id = idGenerator.getAndIncrement(),
        profileId = profileId,
        currentUrl = url.orEmpty(),
        actionName = action,
        severity = severity,
        timestampMillis = System.currentTimeMillis(),
        status = status ?: severity.name,
        errorDetails = details,
      )
    )
  }

  fun clearNow() {
    synchronized(lock) {
      _events.value = emptyList()
    }
  }

  private fun sanitizeEvent(event: DiagnosticEvent): DiagnosticEvent {
    val assignedId = if (event.id > 0L) event.id else idGenerator.getAndIncrement()
    val safeUrl = sanitizeUrl(event.currentUrl)
    val safeAction = SensitiveDataRedactor.redact(event.actionName).take(120)
    val safeStatus = SensitiveDataRedactor.redact(event.status).take(120)
    val safeError = event.errorDetails?.let { SensitiveDataRedactor.redact(it).take(400) }
    return event.copy(
      id = assignedId,
      actionName = safeAction,
      currentUrl = safeUrl,
      status = safeStatus,
      errorDetails = safeError,
    )
  }

  companion object {
    private val sensitiveQueryParamRegex = Regex(
      pattern = "([?&](?:token|access_token|refresh_token|id_token|auth|api_key|apikey|key|secret|password|passwd|pwd|code|session|session_id|sid|jwt|otp|csrf|xsrf|sxsrf)=)([^&#]+)",
      option = RegexOption.IGNORE_CASE,
    )

    fun sanitizeUrl(rawUrl: String): String {
      if (rawUrl.isBlank()) return ""
      val queryMasked = sensitiveQueryParamRegex.replace(rawUrl, "$1[REDACTED]")
      return SensitiveDataRedactor.redact(queryMasked).take(300)
    }
  }
}
