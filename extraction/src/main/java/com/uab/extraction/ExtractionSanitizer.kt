package com.uab.extraction

import com.uab.diagnostics.SensitiveDataRedactor
import com.uab.recorder.RecorderSensitiveDataGuard
import com.uab.recorder.SensitiveFieldCategory

/**
 * Enforces sensitive-data exclusion across all extraction definitions, DOM extraction results,
 * live previews, variables, persisted records, and exported files.
 *
 * Strictly prohibits extracting or storing:
 * - Passwords, passcodes, passphrases
 * - Payment card numbers, CVV/CVC/security codes
 * - Bank account/routing/IBAN/PIN credentials
 * - Authentication codes / OTPs / 2FA codes
 * - Access tokens, refresh tokens, session tokens, JWTs, API keys
 * - Private keys, seed phrases, recovery phrases
 * - Browser cookies, document.cookie, sessionStorage, and localStorage secrets
 * - Raw unrestricted HTML (innerHTML / outerHTML)
 */
object ExtractionSanitizer {

  private val blockedDomAttributesAndProperties = setOf(
    "innerhtml",
    "outerhtml",
    "cookie",
    "cookies",
    "document.cookie",
    "localstorage",
    "sessionstorage",
    "authorization",
    "x-auth-token",
    "x-csrf-token",
    "x-xsrf-token",
    "csrf-token",
    "password",
    "passwd",
    "pwd",
    "secret",
    "token",
    "access_token",
    "refresh_token",
    "session_token",
    "sessionid",
    "api_key",
    "apikey",
    "private_key",
    "client_secret",
    "cvv",
    "cvc",
    "csc",
    "card_number",
    "cardnumber",
    "iban",
    "routing_number",
    "account_number",
    "otp",
    "totp",
    "pin",
    "recovery_phrase",
    "seed_phrase",
    "mnemonic",
  )

  private val blockedStorageOrCookiePattern = Regex(
    """(?i)(document\.cookie|window\.localStorage|window\.sessionStorage|\blocalStorage\b|\bsessionStorage\b|set-cookie\s*:|\bsessionid\s*=|\bjsessionid\s*=|\bphpsessid\s*=|\bcsrf[_-]?token\s*=)""",
  )

  private val sensitiveFieldNamePattern = Regex(
    """(?i)(password|passwd|pwd|passcode|passphrase|credit[-_]?card|card[-_]?number|cardnumber|cc[-_]?number|\bcvv2?\b|\bcvc2?\b|\bcsc\b|security[-_]?code|bank[-_]?(pin|account|routing|pass)|routing[-_]?number|account[-_]?number|\biban\b|\botp\b|\btotp\b|two[-_]?factor|\bmfa\b|auth[-_]?code|verification[-_]?code|(?:access|refresh|session|auth|api|oauth|csrf|xsrf|bearer|id)[-_]?token|session[-_]?id|api[-_]?key|apikey|client[-_]?secret|private[-_]?key|recovery[-_]?phrase|seed[-_]?phrase|mnemonic|\bcookie\b|\btoken\b|\bsecret\b|session[-_]?storage|local[-_]?storage)""",
  )

  data class SensitiveCheckResult(
    val isSensitive: Boolean,
    val category: SensitiveFieldCategory? = null,
    val reason: String? = null,
  )

  fun isBlockedAttributeOrProperty(name: String?): Boolean {
    if (name.isNullOrBlank()) return false
    val normalized = name.trim().lowercase()
    if (normalized in blockedDomAttributesAndProperties) return true
    if (sensitiveFieldNamePattern.containsMatchIn(normalized)) return true
    if (blockedStorageOrCookiePattern.containsMatchIn(normalized)) return true
    return false
  }

  fun checkFieldDefinitionSafety(field: ExtractionFieldDefinition): SensitiveCheckResult {
    val combinedMeta = listOfNotNull(
      field.fieldName,
      field.label,
      field.targetSelector?.value,
      field.attributeOrPropertyName,
    ).joinToString(" ")

    if (field.extractionMethod == ExtractionMethod.ATTRIBUTE || field.extractionMethod == ExtractionMethod.PROPERTY) {
      if (isBlockedAttributeOrProperty(field.attributeOrPropertyName)) {
        return SensitiveCheckResult(
          isSensitive = true,
          category = SensitiveFieldCategory.ACCESS_OR_SESSION_TOKEN,
          reason = "Attribute or property '${field.attributeOrPropertyName}' is blocked by sensitive-data policy.",
        )
      }
    }

    if (blockedStorageOrCookiePattern.containsMatchIn(combinedMeta)) {
      return SensitiveCheckResult(
        isSensitive = true,
        category = SensitiveFieldCategory.ACCESS_OR_SESSION_TOKEN,
        reason = "Extracting cookies or browser storage secrets is strictly prohibited.",
      )
    }

    val fieldCat = RecorderSensitiveDataGuard.classifySensitiveField(
      tagName = "",
      elementCategory = "",
      elementId = field.fieldName,
      nameAttribute = field.label,
      accessibleName = null,
      attributes = emptyMap(),
      selectorHint = field.targetSelector?.value,
    )
    if (fieldCat != null) {
      return SensitiveCheckResult(
        isSensitive = true,
        category = fieldCat,
        reason = "Field '${field.fieldName}' targets a prohibited sensitive category (${fieldCat.displayName}).",
      )
    }
    return SensitiveCheckResult(isSensitive = false)
  }

  fun checkDomElementSafety(
    tagName: String,
    inputType: String?,
    elementId: String?,
    nameAttribute: String?,
    ariaLabel: String?,
    autocomplete: String?,
    selectorUsed: String?,
    domFlaggedSensitive: Boolean,
  ): SensitiveCheckResult {
    if (domFlaggedSensitive) {
      return SensitiveCheckResult(
        isSensitive = true,
        category = SensitiveFieldCategory.GENERIC_SENSITIVE,
        reason = "Target DOM element was flagged as sensitive.",
      )
    }
    val attrs = buildMap {
      if (!inputType.isNullOrBlank()) put("type", inputType)
      if (!autocomplete.isNullOrBlank()) put("autocomplete", autocomplete)
      if (!ariaLabel.isNullOrBlank()) put("aria-label", ariaLabel)
    }
    val category = RecorderSensitiveDataGuard.classifySensitiveField(
      tagName = tagName,
      elementCategory = if (tagName.equals("input", true) && inputType.equals("password", true)) {
        "PASSWORD_INPUT"
      } else {
        ""
      },
      elementId = elementId,
      nameAttribute = nameAttribute,
      accessibleName = ariaLabel,
      attributes = attrs,
      selectorHint = selectorUsed,
    )
    if (category != null) {
      return SensitiveCheckResult(
        isSensitive = true,
        category = category,
        reason = "Target DOM element matches sensitive category: ${category.displayName}.",
      )
    }
    return SensitiveCheckResult(isSensitive = false)
  }

  fun checkValueSafety(value: String?, variableOrFieldName: String? = null): SensitiveCheckResult {
    if (!variableOrFieldName.isNullOrBlank() && sensitiveFieldNamePattern.containsMatchIn(variableOrFieldName)) {
      return SensitiveCheckResult(
        isSensitive = true,
        category = SensitiveFieldCategory.GENERIC_SENSITIVE,
        reason = "Name '$variableOrFieldName' is blocked by sensitive-data policy.",
      )
    }
    if (value.isNullOrBlank()) return SensitiveCheckResult(isSensitive = false)

    if (blockedStorageOrCookiePattern.containsMatchIn(value)) {
      return SensitiveCheckResult(
        isSensitive = true,
        category = SensitiveFieldCategory.ACCESS_OR_SESSION_TOKEN,
        reason = "Value appears to contain cookie or session/local storage credentials.",
      )
    }
    val valueCat = RecorderSensitiveDataGuard.classifySensitiveValue(value)
    if (valueCat != null) {
      return SensitiveCheckResult(
        isSensitive = true,
        category = valueCat,
        reason = "Value matches prohibited sensitive pattern: ${valueCat.displayName}.",
      )
    }
    val redacted = SensitiveDataRedactor.redact(value)
    if (redacted != value) {
      return SensitiveCheckResult(
        isSensitive = true,
        category = SensitiveFieldCategory.ACCESS_OR_SESSION_TOKEN,
        reason = "Value contains redacted credential/token material.",
      )
    }
    return SensitiveCheckResult(isSensitive = false)
  }

  fun sanitizeDiagnosticMessage(message: String): String =
    SensitiveDataRedactor.redact(RecorderSensitiveDataGuard.sanitizeText(message, 280))

  fun sanitizeUrl(rawUrl: String): String =
    RecorderSensitiveDataGuard.sanitizeUrl(rawUrl)
}
