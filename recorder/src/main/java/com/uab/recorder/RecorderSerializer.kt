package com.uab.recorder

import com.uab.core.AppResult
import com.uab.core.UabError
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class SensitiveFieldCategory(val displayName: String) {
  PASSWORD("Password"),
  PAYMENT_CARD("Payment Card Number"),
  PAYMENT_SECURITY_CODE("Card Security Code (CVV/CVC)"),
  BANK_CREDENTIAL("Bank Credential"),
  OTP_OR_AUTH_CODE("Authentication Code / OTP"),
  ACCESS_OR_SESSION_TOKEN("Access or Session Token"),
  PRIVATE_KEY_OR_RECOVERY_PHRASE("Private Key or Recovery Phrase"),
  GENERIC_SENSITIVE("Sensitive Field"),
}

/**
 * Enforces sensitive-data exclusion before any recorded interaction enters memory logs or Room storage.
 * Blocks and redacts passwords, payment card numbers, CVV/security codes, bank credentials,
 * authentication codes/OTPs, access/session tokens, private keys, and recovery phrases.
 */
object RecorderSensitiveDataGuard {
  private const val MAX_SAFE_TEXT = 180

  private val passwordPattern = Regex(
    """\b(password|passwd|pwd|passcode|passphrase|current[-_\s]?password|new[-_\s]?password|confirm[-_\s]?password)\b""",
    RegexOption.IGNORE_CASE,
  )

  private val paymentCardPattern = Regex(
    """(cc[-_]?number|card[-_\s]?number|cardnumber|credit[-_\s]?card|creditcard|debit[-_\s]?card|pan\b|card[-_\s]?num|card[-_\s]?exp|cc[-_]?exp)""",
    RegexOption.IGNORE_CASE,
  )

  private val cvvPattern = Regex(
    """(\bcvv2?\b|\bcvc2?\b|\bcsc\b|\bcid\b|cc[-_]?csc|security[-_\s]?code|card[-_\s]?verification|card[-_\s]?code)""",
    RegexOption.IGNORE_CASE,
  )

  private val bankCredentialPattern = Regex(
    """(bank[-_\s]?(account|login|pin|pass|code|id|routing)|routing[-_\s]?number|account[-_\s]?number|\biban\b|\bswift\b|\bbic\b|sort[-_\s]?code|\baba[-_\s]?routing|\bpin\b|atm[-_\s]?pin|checking[-_\s]?account|savings[-_\s]?account)""",
    RegexOption.IGNORE_CASE,
  )

  private val otpAuthCodePattern = Regex(
    """(\botp\b|\btotp\b|\bhotp\b|one[-_\s]?time[-_\s]?(code|passcode|password|pin)|2fa|two[-_\s]?factor|\bmfa\b|auth(entication|enticator)?[-_\s]?code|verification[-_\s]?code|sms[-_\s]?code|email[-_\s]?code|pass[-_\s]?code|login[-_\s]?code)""",
    RegexOption.IGNORE_CASE,
  )

  private val tokenPattern = Regex(
    """(access[-_\s]?token|session[-_\s]?token|refresh[-_\s]?token|id[-_\s]?token|auth[-_\s]?token|bearer|jwt|api[-_\s]?key|apikey|client[-_\s]?secret|secret[-_\s]?key|session[-_\s]?id|sessionid|cookie|csrf|xsrf|oauth[-_\s]?token|\btoken\b|\bsecret\b)""",
    RegexOption.IGNORE_CASE,
  )

  private val privateKeyRecoveryPattern = Regex(
    """(private[-_\s]?key|secret[-_\s]?phrase|recovery[-_\s]?(phrase|code|key|seed)|seed[-_\s]?phrase|backup[-_\s]?(phrase|code|key)|mnemonic|wallet[-_\s]?(seed|key|phrase)|ssh[-_\s]?key|pgp[-_\s]?key|master[-_\s]?key)""",
    RegexOption.IGNORE_CASE,
  )

  private val genericSensitivePattern = Regex(
    """(\bssn\b|social[-_\s]?security|tax[-_\s]?id|national[-_\s]?id|passport[-_\s]?number)""",
    RegexOption.IGNORE_CASE,
  )

  private val sensitiveFieldPattern = Regex(
    """(password|passwd|pwd|passcode|passphrase|pin|secret|token|jwt|bearer|auth[-_]?code|cookie|sessionid|session[-_]?token|csrf|xsrf|cvv|cvc|csc|cc[-_]?number|cc[-_]?csc|card[-_]?number|cardnumber|credit[-_]?card|creditcard|iban|routing[-_]?number|account[-_]?number|sort[-_]?code|swift|otp|totp|2fa|mfa|one[-_]?time[-_]?code|verification[-_]?code|ssn|socialsecurity|apikey|api[-_]?key|private[-_]?key|recovery[-_]?phrase|seed[-_]?phrase|mnemonic)""",
    RegexOption.IGNORE_CASE,
  )

  private val sensitiveValuePattern = Regex(
    """((?:bearer|basic)\s+[A-Za-z0-9._~+/=-]{8,}|eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}|(?:\b\d[ -]?){13,19}\b|document\.cookie|set-cookie\s*:|authorization\s*:|-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----|sk_(?:live|test)_[A-Za-z0-9]{16,}|gh[pousr]_[A-Za-z0-9]{20,}|AIza[0-9A-Za-z_-]{30,}|xox[baprs]-[A-Za-z0-9-]{10,})""",
    RegexOption.IGNORE_CASE,
  )

  private val bip39StyleSeedPattern = Regex(
    """^(?:[a-z]{3,12}\s+){11,23}[a-z]{3,12}$""",
  )

  fun classifySensitiveField(
    tagName: String,
    elementCategory: String,
    elementId: String?,
    nameAttribute: String?,
    accessibleName: String?,
    attributes: Map<String, String>,
    selectorHint: String? = null,
  ): SensitiveFieldCategory? {
    val typeAttr = attributes["type"]?.lowercase().orEmpty()
    val autocomplete = attributes["autocomplete"]?.lowercase().orEmpty()
    val rawCombinedNames = buildList {
      elementId?.let(::add)
      nameAttribute?.let(::add)
      accessibleName?.let(::add)
      attributes["aria-label"]?.let(::add)
      attributes["placeholder"]?.let(::add)
      attributes["title"]?.let(::add)
      attributes["data-testid"]?.let(::add)
      attributes["data-qa"]?.let(::add)
      attributes["data-cy"]?.let(::add)
      attributes["data-field"]?.let(::add)
      attributes["data-type"]?.let(::add)
      attributes["label"]?.let(::add)
      selectorHint?.let(::add)
    }.joinToString(" ")
    val combinedNames = "$rawCombinedNames ${rawCombinedNames.replace('_', ' ').replace('-', ' ')}"

    if (
      elementCategory.equals("PASSWORD_INPUT", ignoreCase = true) ||
      (tagName.equals("input", ignoreCase = true) && typeAttr == "password") ||
      autocomplete.contains("password")
    ) {
      return SensitiveFieldCategory.PASSWORD
    }
    if (autocomplete.contains("one-time-code") || otpAuthCodePattern.containsMatchIn(combinedNames)) {
      return SensitiveFieldCategory.OTP_OR_AUTH_CODE
    }
    if (autocomplete.contains("cc-csc") || cvvPattern.containsMatchIn(combinedNames)) {
      return SensitiveFieldCategory.PAYMENT_SECURITY_CODE
    }
    if (autocomplete.contains("cc-") || paymentCardPattern.containsMatchIn(combinedNames)) {
      return SensitiveFieldCategory.PAYMENT_CARD
    }
    if (privateKeyRecoveryPattern.containsMatchIn(combinedNames)) {
      return SensitiveFieldCategory.PRIVATE_KEY_OR_RECOVERY_PHRASE
    }
    if (bankCredentialPattern.containsMatchIn(combinedNames)) {
      return SensitiveFieldCategory.BANK_CREDENTIAL
    }
    if (tokenPattern.containsMatchIn(combinedNames)) {
      return SensitiveFieldCategory.ACCESS_OR_SESSION_TOKEN
    }
    if (passwordPattern.containsMatchIn(combinedNames)) {
      return SensitiveFieldCategory.PASSWORD
    }
    if (genericSensitivePattern.containsMatchIn(combinedNames) || sensitiveFieldPattern.containsMatchIn(combinedNames)) {
      return SensitiveFieldCategory.GENERIC_SENSITIVE
    }
    return null
  }

  fun classifySensitiveValue(value: String?): SensitiveFieldCategory? {
    if (value.isNullOrBlank()) return null
    val trimmed = value.trim()
    if (trimmed.contains("PRIVATE KEY", ignoreCase = true) && trimmed.contains("BEGIN", ignoreCase = true)) {
      return SensitiveFieldCategory.PRIVATE_KEY_OR_RECOVERY_PHRASE
    }
    if (Regex("""\b(?:\d[ -]?){13,19}\b""").containsMatchIn(trimmed)) {
      val digitsOnly = trimmed.filter { it.isDigit() }
      if (digitsOnly.length in 13..19 && passesLuhnOrCardPrefix(digitsOnly)) {
        return SensitiveFieldCategory.PAYMENT_CARD
      }
      if (digitsOnly.length in 13..19) {
        return SensitiveFieldCategory.PAYMENT_CARD
      }
    }
    if (sensitiveValuePattern.containsMatchIn(trimmed)) {
      return SensitiveFieldCategory.ACCESS_OR_SESSION_TOKEN
    }
    // Conservative check for 12/15/18/24-word lowercase recovery/seed phrases
    val words = trimmed.split(Regex("\\s+"))
    if ((words.size == 12 || words.size == 15 || words.size == 18 || words.size == 24) &&
      bip39StyleSeedPattern.matches(trimmed) &&
      words.distinct().size >= 10
    ) {
      return SensitiveFieldCategory.PRIVATE_KEY_OR_RECOVERY_PHRASE
    }
    return null
  }

  private fun passesLuhnOrCardPrefix(digits: String): Boolean {
    var sum = 0
    var alternate = false
    for (i in digits.length - 1 downTo 0) {
      var n = digits[i] - '0'
      if (alternate) {
        n *= 2
        if (n > 9) n -= 9
      }
      sum += n
      alternate = !alternate
    }
    return sum % 10 == 0
  }

  fun isSensitiveFieldMetadata(
    tagName: String,
    elementCategory: String,
    elementId: String?,
    nameAttribute: String?,
    accessibleName: String?,
    attributes: Map<String, String>,
    selectorHint: String? = null,
  ): Boolean = classifySensitiveField(
    tagName = tagName,
    elementCategory = elementCategory,
    elementId = elementId,
    nameAttribute = nameAttribute,
    accessibleName = accessibleName,
    attributes = attributes,
    selectorHint = selectorHint,
  ) != null

  fun containsSensitiveToken(value: String?): Boolean = classifySensitiveValue(value) != null

  fun sanitizeText(value: String?, maxLength: Int = MAX_SAFE_TEXT): String {
    if (value.isNullOrBlank()) return ""
    val normalized = value.replace(Regex("\\s+"), " ").trim()
    if (containsSensitiveToken(normalized)) {
      return "[REDACTED]"
    }
    return if (normalized.length <= maxLength) normalized else normalized.take(maxLength) + "..."
  }

  fun sanitizeInputValue(
    rawValue: String?,
    isSensitiveField: Boolean,
    maxLength: Int = MAX_SAFE_TEXT,
  ): Pair<String?, Boolean> {
    if (isSensitiveField) {
      return null to true
    }
    if (rawValue == null) {
      return null to false
    }
    if (containsSensitiveToken(rawValue)) {
      return null to true
    }
    val clipped = if (rawValue.length <= maxLength) rawValue else rawValue.take(maxLength) + "..."
    return clipped to false
  }

  private val safeSensitiveControlKeys = setOf(
    "Enter", "Backspace", "Delete", "Tab", "Escape",
    "ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight",
    "Home", "End", "PageUp", "PageDown",
  )

  private val allowedKeyModifiers = setOf("Ctrl", "Alt", "Shift", "Meta")

  fun isSafeSensitiveControlKey(keyName: String?): Boolean =
    keyName != null && keyName in safeSensitiveControlKeys

  fun sanitizeKeyName(rawKey: String?, isSensitiveField: Boolean): String? {
    if (rawKey == null || rawKey.isEmpty()) return null
    val normalized = when (rawKey) {
      " " -> " "
      else -> when (rawKey.trim()) {
        "Del" -> "Delete"
        "Esc" -> "Escape"
        "Return" -> "Enter"
        "Space", "Spacebar" -> " "
        else -> rawKey.trim()
      }
    }
    if (normalized.isEmpty() || normalized.length > 32) return null
    if (normalized.any { it == '\u0000' || it == '\n' || it == '\r' }) return null
    if (containsSensitiveToken(normalized)) return null
    if (isSensitiveField && normalized !in safeSensitiveControlKeys) return null
    return normalized
  }

  fun sanitizeKeyCode(rawCode: String?): String? {
    val trimmed = rawCode?.trim()?.takeIf { it.isNotEmpty() && it.length <= 32 } ?: return null
    if (trimmed.any { it == '\u0000' || it == '\n' || it == '\r' }) return null
    if (containsSensitiveToken(trimmed)) return null
    return trimmed
  }

  fun sanitizeKeyModifiers(rawModifiers: List<String>): List<String> =
    rawModifiers.mapNotNull { mod ->
      when (mod.trim().lowercase()) {
        "ctrl", "control" -> "Ctrl"
        "alt", "option" -> "Alt"
        "shift" -> "Shift"
        "meta", "cmd", "command" -> "Meta"
        else -> null
      }
    }.filter { it in allowedKeyModifiers }.distinct()

  fun sanitizePayload(
    payload: RecordedActionPayload,
    target: RecordedTargetMetadata,
    maxLength: Int = MAX_SAFE_TEXT,
  ): RecordedActionPayload {
    val sensitive = target.isSensitiveField || payload.isValueRedacted || isSensitiveFieldMetadata(
      tagName = target.tagName,
      elementCategory = target.elementCategory,
      elementId = target.elementId,
      nameAttribute = target.nameAttribute,
      accessibleName = target.accessibleName,
      attributes = target.stableAttributes,
      selectorHint = target.primarySelector?.value,
    )
    val (safeInput, redacted) = sanitizeInputValue(payload.inputText, sensitive, maxLength)
    val safeOptionValue = payload.selectedOptionValue?.let {
      if (sensitive || containsSensitiveToken(it)) "[REDACTED]" else sanitizeText(it, maxLength)
    }
    val safeOptionLabel = payload.selectedOptionLabel?.let {
      if (sensitive || containsSensitiveToken(it)) "[REDACTED]" else sanitizeText(it, maxLength)
    }
    val safeConditionSummary = payload.conditionSummary?.let { sanitizeText(it, 240) }
    val safeConditionJson = payload.conditionExpressionJson?.let { raw ->
      if (containsSensitiveToken(raw)) null else raw
    }
    val safeScriptPayloadJson = payload.scriptExecutionPayloadJson?.let { raw ->
      if (containsSensitiveToken(raw)) null else raw
    }
    val safeKeyName = sanitizeKeyName(payload.keyName, sensitive)
    val safeKeyCode = if (safeKeyName != null) sanitizeKeyCode(payload.keyCode) ?: safeKeyName else null
    val safeKeyModifiers = if (safeKeyName != null) sanitizeKeyModifiers(payload.keyModifiers) else emptyList()
    val safePromptText = payload.dialogPromptText?.let { raw ->
      if (containsSensitiveToken(raw)) "[REDACTED]" else sanitizeText(raw, maxLength)
    }
    val safeDialogMsg = payload.dialogMessageContains?.let { raw ->
      if (containsSensitiveToken(raw)) null else sanitizeText(raw, 140)
    }
    val safeDownloadPattern = payload.downloadFilenamePattern?.let { raw ->
      if (containsSensitiveToken(raw)) null else sanitizeText(raw, 120)
    }
    val safeTreeUri = payload.downloadTreeUri?.trim()?.takeIf { uri ->
      uri.startsWith("content://") && !containsSensitiveToken(uri)
    }?.take(512)
    return payload.copy(
      schemaVersion = RecordedActionPayload.CURRENT_SCHEMA_VERSION,
      pageUrl = sanitizeUrl(payload.pageUrl),
      pageTitle = sanitizeText(payload.pageTitle, 140),
      inputText = safeInput,
      isValueRedacted = redacted || sensitive,
      selectedOptionValue = safeOptionValue,
      selectedOptionLabel = safeOptionLabel,
      formAction = payload.formAction?.let(::sanitizeUrl),
      notes = payload.notes?.let { sanitizeText(it, 240) },
      conditionExpressionJson = safeConditionJson,
      conditionSummary = safeConditionSummary,
      scriptExecutionPayloadJson = safeScriptPayloadJson,
      keyName = safeKeyName,
      keyCode = safeKeyCode,
      keyModifiers = safeKeyModifiers,
      keyRepeatCount = payload.keyRepeatCount.coerceIn(1, 50),
      downloadFilenamePattern = safeDownloadPattern,
      downloadTreeUri = safeTreeUri,
      dialogPromptText = safePromptText,
      dialogMessageContains = safeDialogMsg,
    )
  }

  fun sanitizeTarget(target: RecordedTargetMetadata): RecordedTargetMetadata {
    val sensitive = target.isSensitiveField || isSensitiveFieldMetadata(
      tagName = target.tagName,
      elementCategory = target.elementCategory,
      elementId = target.elementId,
      nameAttribute = target.nameAttribute,
      accessibleName = target.accessibleName,
      attributes = target.stableAttributes,
      selectorHint = target.primarySelector?.value,
    )
    val cleanAttrs = target.stableAttributes
      .filterKeys { !sensitiveFieldPattern.containsMatchIn(it) && !(sensitive && it.equals("value", ignoreCase = true)) }
      .filterValues { !containsSensitiveToken(it) }
      .mapValues { (_, v) -> sanitizeText(v, 120) }
    return target.copy(
      schemaVersion = RecordedTargetMetadata.CURRENT_SCHEMA_VERSION,
      accessibleName = target.accessibleName?.let { sanitizeText(it, 140) },
      sanitizedText = if (sensitive) "" else sanitizeText(target.sanitizedText, 140),
      stableAttributes = cleanAttrs,
      isSensitiveField = sensitive,
    )
  }

  fun sanitizeUrl(rawUrl: String): String {
    if (rawUrl.isBlank()) return ""
    val queryIdx = rawUrl.indexOf('?')
    if (queryIdx < 0) return rawUrl.take(512)
    val base = rawUrl.substring(0, queryIdx)
    val query = rawUrl.substring(queryIdx + 1)
    val safeParams = query.split('&').map { param ->
      val eqIdx = param.indexOf('=')
      if (eqIdx <= 0) {
        param
      } else {
        val key = param.substring(0, eqIdx)
        val value = param.substring(eqIdx + 1)
        if (sensitiveFieldPattern.containsMatchIn(key) || containsSensitiveToken(value)) {
          "$key=[REDACTED]"
        } else {
          param
        }
      }
    }
    return "$base?${safeParams.joinToString("&")}".take(512)
  }
}

/**
 * Versioned, validated JSON serializer for recorded action payloads and target metadata.
 */
object RecorderSerializer {
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = false
  }

  fun serializePayload(payload: RecordedActionPayload, target: RecordedTargetMetadata): String {
    val sanitized = RecorderSensitiveDataGuard.sanitizePayload(payload, target)
    return json.encodeToString(sanitized)
  }

  fun deserializePayload(rawJson: String): AppResult<RecordedActionPayload> {
    if (rawJson.isBlank()) {
      return AppResult.Failure(UabError.Validation("Recorded action payload JSON is empty."))
    }
    return runCatching {
      val parsed = json.decodeFromString<RecordedActionPayload>(rawJson)
      if (parsed.schemaVersion <= 0 || parsed.schemaVersion > RecordedActionPayload.CURRENT_SCHEMA_VERSION) {
        return AppResult.Failure(
          UabError.Validation("Unsupported recorded action payload schema version: ${parsed.schemaVersion}")
        )
      }
      AppResult.Success(parsed)
    }.getOrElse { err ->
      AppResult.Failure(UabError.Validation("Malformed recorded action payload JSON: ${err.message}"))
    }
  }

  fun serializeTarget(target: RecordedTargetMetadata): String {
    val sanitized = RecorderSensitiveDataGuard.sanitizeTarget(target)
    return json.encodeToString(sanitized)
  }

  fun deserializeTarget(rawJson: String): AppResult<RecordedTargetMetadata> {
    if (rawJson.isBlank()) {
      return AppResult.Failure(UabError.Validation("Recorded target metadata JSON is empty."))
    }
    return runCatching {
      val parsed = json.decodeFromString<RecordedTargetMetadata>(rawJson)
      if (parsed.schemaVersion <= 0 || parsed.schemaVersion > RecordedTargetMetadata.CURRENT_SCHEMA_VERSION) {
        return AppResult.Failure(
          UabError.Validation("Unsupported target metadata schema version: ${parsed.schemaVersion}")
        )
      }
      AppResult.Success(parsed)
    }.getOrElse { err ->
      AppResult.Failure(UabError.Validation("Malformed target metadata JSON: ${err.message}"))
    }
  }
}
