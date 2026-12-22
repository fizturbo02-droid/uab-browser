package com.uab.diagnostics

import kotlinx.coroutines.flow.Flow

enum class DiagnosticSeverity {
  INFO,
  WARNING,
  ERROR,
}

data class DiagnosticEvent(
  val id: Long = 0L,
  val workflowId: String? = null,
  val profileId: String? = null,
  val currentUrl: String = "",
  val actionName: String,
  val severity: DiagnosticSeverity = DiagnosticSeverity.INFO,
  val timestampMillis: Long = System.currentTimeMillis(),
  val durationMillis: Long = 0L,
  val status: String,
  val errorDetails: String? = null,
  val retryAttempts: Int = 0,
)

object SensitiveDataRedactor {
  private val sensitiveKeyValueRegex = Regex(
    """(?i)(password|passwd|pwd|passcode|pin|secret|token|access_token|refresh_token|session_token|sessionid|cookie|authorization|api_key|apikey|client_secret|cvv|cvc|csc|card_number|cardnumber|cc_number|iban|routing_number|account_number|swift|bic|otp|totp|mfa_code|verification_code|auth_code|private_key|recovery_phrase|seed_phrase|mnemonic)\s*[:=]\s*([^\s&,;]+)""",
  )

  private val bearerOrBasicRegex = Regex(
    """(?i)\b(bearer|basic)\s+[A-Za-z0-9._~+/=-]{8,}""",
  )

  private val jwtRegex = Regex(
    """\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b""",
  )

  private val paymentCardRegex = Regex(
    """\b(?:\d[ -]?){13,19}\b""",
  )

  private val pemPrivateKeyRegex = Regex(
    """-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?(?:-----END [A-Z0-9 ]*PRIVATE KEY-----|$)""",
    RegexOption.IGNORE_CASE,
  )

  fun redact(input: String): String {
    if (input.isBlank()) return input
    var out = pemPrivateKeyRegex.replace(input, "[REDACTED_PRIVATE_KEY]")
    out = bearerOrBasicRegex.replace(out) { match -> "${match.groupValues[1]} [REDACTED]" }
    out = jwtRegex.replace(out, "[REDACTED_TOKEN]")
    out = sensitiveKeyValueRegex.replace(out) { match -> "${match.groupValues[1]}=[REDACTED]" }
    out = paymentCardRegex.replace(out, "[REDACTED_CARD]")
    return out
  }
}

interface DiagnosticsLogger {
  val recentEvents: Flow<List<DiagnosticEvent>>
  suspend fun log(event: DiagnosticEvent)
  suspend fun clear()
}
