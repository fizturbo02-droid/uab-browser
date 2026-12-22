package com.uab.scripting

import com.uab.extraction.ExtractionSanitizer
import com.uab.extraction.ExtractionSchemaValidator
import com.uab.recorder.RecorderSensitiveDataGuard
import java.math.BigDecimal

/**
 * Enforces strict host isolation, prohibited construct blocking, and sensitive-data rejection
 * across UAB Script source code, identifiers, literals, inputs, outputs, and diagnostics.
 */
object UabScriptSecurityGuard {

  private val unicodeEscapeRegex = Regex("""\\u([0-9a-fA-F]{4})""")
  private val percentEscapeRegex = Regex("""%([0-9a-fA-F]{2})""")
  private val htmlNumericEntityRegex = Regex("""&#(x?[0-9a-fA-F]+);""")
  private val externalSchemeRegex = Regex(
    """\b(https?|file|content|ftp|javascript|data|ws|wss|intent|android-app)://""",
    RegexOption.IGNORE_CASE,
  )

  /**
   * Identifiers and keywords that attempt to reference host runtime, browser DOM/WebView,
   * storage, network, filesystem, reflection, or arbitrary code execution.
   */
  val PROHIBITED_HOST_IDENTIFIERS: Set<String> = setOf(
    "window",
    "document",
    "navigator",
    "location",
    "history",
    "localstorage",
    "sessionstorage",
    "indexeddb",
    "cookie",
    "cookies",
    "webview",
    "evaluatejavascript",
    "javascriptinterface",
    "addjavascriptinterface",
    "android",
    "context",
    "activity",
    "application",
    "intent",
    "bundle",
    "contentresolver",
    "packagemanager",
    "sharedpreferences",
    "sqlitedatabase",
    "room",
    "database",
    "file",
    "files",
    "path",
    "paths",
    "fileinputstream",
    "fileoutputstream",
    "randomaccessfile",
    "socket",
    "serversocket",
    "datagramsocket",
    "url",
    "uri",
    "httpurlconnection",
    "httpsurlconnection",
    "okhttp",
    "retrofit",
    "ktor",
    "fetch",
    "xmlhttprequest",
    "websocket",
    "eval",
    "function",
    "func",
    "fun",
    "def",
    "lambda",
    "class",
    "interface",
    "object",
    "import",
    "package",
    "require",
    "module",
    "export",
    "system",
    "runtime",
    "process",
    "processbuilder",
    "exec",
    "shell",
    "sh",
    "bash",
    "thread",
    "coroutine",
    "reflection",
    "classloader",
    "forname",
    "getdeclaredmethod",
    "getdeclaredfield",
    "setaccessible",
    "invoke",
    "__proto__",
    "prototype",
    "constructor",
    "globalthis",
    "global",
    "self",
    "this",
    "super",
    "regex",
    "regexp",
    "pattern",
    "while",
    "do",
    "goto",
    "try",
    "catch",
    "throw",
  )

  fun isValidIdentifier(name: String): Boolean {
    if (name.isBlank() || name.length > UabScriptLimits.MAX_NAME_LENGTH) return false
    return ExtractionSchemaValidator.VALID_IDENTIFIER_REGEX.matches(name)
  }

  fun isProhibitedHostIdentifier(identifier: String): Boolean {
    val normalized = identifier.trim().lowercase()
    return normalized in PROHIBITED_HOST_IDENTIFIERS
  }

  fun checkIdentifierSafety(
    name: String,
    line: Int = 1,
    column: Int = 1,
  ): ScriptDiagnosticIssue? {
    val trimmed = name.trim()
    if (!isValidIdentifier(trimmed)) {
      return ScriptDiagnosticIssue(
        category = ScriptErrorCategory.STATIC_VALIDATION_ERROR,
        code = "INVALID_IDENTIFIER",
        message = "Identifier '$trimmed' is not valid (must start with a letter or underscore and contain only letters, digits, or underscores).",
        line = line,
        column = column,
      )
    }
    if (isProhibitedHostIdentifier(trimmed)) {
      return ScriptDiagnosticIssue(
        category = ScriptErrorCategory.PROHIBITED_CONSTRUCT,
        code = "PROHIBITED_HOST_IDENTIFIER",
        message = "Identifier '$trimmed' is prohibited by the UAB Script sandbox policy.",
        line = line,
        column = column,
      )
    }
    val sensitiveCheck = ExtractionSanitizer.checkValueSafety(value = null, variableOrFieldName = trimmed)
    if (sensitiveCheck.isSensitive || containsSensitivePattern(trimmed)) {
      return ScriptDiagnosticIssue(
        category = ScriptErrorCategory.SENSITIVE_DATA_BLOCKED,
        code = "SENSITIVE_IDENTIFIER_BLOCKED",
        message = sensitiveCheck.reason ?: "Identifier '$trimmed' is blocked by sensitive-data policy.",
        line = line,
        column = column,
      )
    }
    return null
  }

  fun checkLiteralOrTextSafety(
    text: String?,
    keyHint: String? = null,
    line: Int = 1,
    column: Int = 1,
  ): ScriptDiagnosticIssue? {
    if (text == null) return null
    if (text.length > UabScriptLimits.MAX_STRING_LENGTH) {
      return ScriptDiagnosticIssue(
        category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
        code = "STRING_LENGTH_LIMIT_EXCEEDED",
        message = "String literal length (${text.length}) exceeds maximum limit (${UabScriptLimits.MAX_STRING_LENGTH}).",
        line = line,
        column = column,
      )
    }
    val decoded = decodeEscapedText(text)
    for (candidate in listOf(text, decoded)) {
      val check = ExtractionSanitizer.checkValueSafety(value = candidate, variableOrFieldName = keyHint)
      if (check.isSensitive || containsSensitivePattern(candidate)) {
        return ScriptDiagnosticIssue(
          category = ScriptErrorCategory.SENSITIVE_DATA_BLOCKED,
          code = "SENSITIVE_DATA_BLOCKED",
          message = check.reason ?: "Sensitive credentials, tokens, cookies, or payment card numbers are prohibited in scripts.",
          line = line,
          column = column,
        )
      }
      if (containsProhibitedHostAccessText(candidate)) {
        return ScriptDiagnosticIssue(
          category = ScriptErrorCategory.PROHIBITED_CONSTRUCT,
          code = "PROHIBITED_HOST_REFERENCE",
          message = "Direct references to browser DOM, cookies, storage, filesystem, or network are prohibited.",
          line = line,
          column = column,
        )
      }
    }
    return null
  }

  fun checkScriptValueSafety(
    value: ScriptValue,
    keyHint: String? = null,
    depth: Int = 0,
    line: Int = 1,
    column: Int = 1,
  ): ScriptDiagnosticIssue? {
    if (depth > UabScriptLimits.MAX_COLLECTION_DEPTH) {
      return ScriptDiagnosticIssue(
        category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
        code = "COLLECTION_DEPTH_EXCEEDED",
        message = "Value nesting depth exceeds maximum limit (${UabScriptLimits.MAX_COLLECTION_DEPTH}).",
        line = line,
        column = column,
      )
    }
    if (!keyHint.isNullOrBlank()) {
      val keyCheck = ExtractionSanitizer.checkValueSafety(value = null, variableOrFieldName = keyHint)
      if (keyCheck.isSensitive || containsSensitivePattern(keyHint)) {
        return ScriptDiagnosticIssue(
          category = ScriptErrorCategory.SENSITIVE_DATA_BLOCKED,
          code = "SENSITIVE_KEY_BLOCKED",
          message = keyCheck.reason ?: "Key or variable '$keyHint' is blocked by sensitive-data policy.",
          line = line,
          column = column,
        )
      }
    }

    return when (value) {
      is ScriptValue.NullVal,
      is ScriptValue.BooleanVal,
      -> null

      is ScriptValue.NumberVal -> {
        val bd = value.value
        if (bd.abs() > UabScriptLimits.MAX_SAFE_NUMERIC_MAGNITUDE ||
          bd.stripTrailingZeros().scale() > UabScriptLimits.MAX_SAFE_NUMERIC_SCALE
        ) {
          ScriptDiagnosticIssue(
            category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
            code = "NUMERIC_PRECISION_OR_MAGNITUDE_EXCEEDED",
            message = "Numeric value '${bd.toPlainString()}' exceeds safe numeric bounds (max magnitude ${UabScriptLimits.MAX_SAFE_NUMERIC_MAGNITUDE}, max scale ${UabScriptLimits.MAX_SAFE_NUMERIC_SCALE}).",
            line = line,
            column = column,
          )
        } else {
          null
        }
      }

      is ScriptValue.StringVal -> {
        checkLiteralOrTextSafety(value.value, keyHint = keyHint, line = line, column = column)
      }

      is ScriptValue.ArrayVal -> {
        if (value.elements.size > UabScriptLimits.MAX_ARRAY_ELEMENTS) {
          return ScriptDiagnosticIssue(
            category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
            code = "ARRAY_LIMIT_EXCEEDED",
            message = "Array element count (${value.elements.size}) exceeds maximum limit (${UabScriptLimits.MAX_ARRAY_ELEMENTS}).",
            line = line,
            column = column,
          )
        }
        for (item in value.elements) {
          checkScriptValueSafety(item, keyHint, depth + 1, line, column)?.let { return it }
        }
        null
      }

      is ScriptValue.ObjectVal -> {
        if (value.properties.size > UabScriptLimits.MAX_OBJECT_KEYS) {
          return ScriptDiagnosticIssue(
            category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
            code = "OBJECT_KEY_LIMIT_EXCEEDED",
            message = "Object property count (${value.properties.size}) exceeds maximum limit (${UabScriptLimits.MAX_OBJECT_KEYS}).",
            line = line,
            column = column,
          )
        }
        for ((k, v) in value.properties) {
          if (k.isBlank() || k.length > UabScriptLimits.MAX_NAME_LENGTH) {
            return ScriptDiagnosticIssue(
              category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
              code = "INVALID_OBJECT_KEY",
              message = "Object key '$k' must be 1..${UabScriptLimits.MAX_NAME_LENGTH} characters.",
              line = line,
              column = column,
            )
          }
          if (isProhibitedHostIdentifier(k)) {
            return ScriptDiagnosticIssue(
              category = ScriptErrorCategory.PROHIBITED_CONSTRUCT,
              code = "PROHIBITED_OBJECT_KEY",
              message = "Object key '$k' is prohibited by sandbox policy.",
              line = line,
              column = column,
            )
          }
          checkScriptValueSafety(v, keyHint = k, depth = depth + 1, line = line, column = column)?.let { return it }
        }
        null
      }
    }
  }

  fun validateBoundedBigDecimal(
    bd: BigDecimal,
    line: Int = 1,
    column: Int = 1,
  ): ScriptDiagnosticIssue? {
    val stripped = bd.stripTrailingZeros()
    if (bd.abs() > UabScriptLimits.MAX_SAFE_NUMERIC_MAGNITUDE) {
      return ScriptDiagnosticIssue(
        category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
        code = "NUMERIC_OVERFLOW",
        message = "Numeric value exceeds maximum safe magnitude (${UabScriptLimits.MAX_SAFE_NUMERIC_MAGNITUDE}).",
        line = line,
        column = column,
      )
    }
    if (stripped.scale() > UabScriptLimits.MAX_SAFE_NUMERIC_SCALE) {
      return ScriptDiagnosticIssue(
        category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
        code = "NUMERIC_SCALE_EXCEEDED",
        message = "Numeric precision scale (${stripped.scale()}) exceeds maximum safe scale (${UabScriptLimits.MAX_SAFE_NUMERIC_SCALE}).",
        line = line,
        column = column,
      )
    }
    return null
  }

  fun containsSensitivePattern(text: String?): Boolean {
    if (text.isNullOrBlank()) return false
    val decoded = decodeEscapedText(text)
    for (candidate in listOf(text, decoded)) {
      if (RecorderSensitiveDataGuard.containsSensitiveToken(candidate)) return true
      val check = ExtractionSanitizer.checkValueSafety(value = candidate, variableOrFieldName = null)
      if (check.isSensitive) return true
    }
    return false
  }

  fun containsProhibitedHostAccessText(text: String?): Boolean {
    if (text.isNullOrBlank()) return false
    val decoded = decodeEscapedText(text)
    for (candidate in listOf(text, decoded)) {
      val lower = candidate.lowercase()
      if (lower.contains("document.cookie") ||
        lower.contains("window.localstorage") ||
        lower.contains("window.sessionstorage") ||
        lower.contains("localstorage.") ||
        lower.contains("sessionstorage.") ||
        lower.contains("indexeddb.") ||
        lower.contains("evaluatejavascript") ||
        lower.contains("javascript:") ||
        lower.contains("file://") ||
        lower.contains("content://")
      ) {
        return true
      }
    }
    return false
  }

  fun hasExternalUriOrPathTraversal(text: String?): Boolean {
    if (text.isNullOrBlank()) return false
    val decoded = decodeEscapedText(text).trim()
    return externalSchemeRegex.containsMatchIn(decoded) ||
      decoded.contains("..") ||
      decoded.startsWith("/") ||
      decoded.contains("\\")
  }

  fun decodeEscapedText(raw: String): String {
    var current = raw
    repeat(2) {
      val afterUnicode = unicodeEscapeRegex.replace(current) { match ->
        match.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: match.value
      }
      val afterPercent = percentEscapeRegex.replace(afterUnicode) { match ->
        match.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: match.value
      }
      val afterHtml = htmlNumericEntityRegex.replace(afterPercent) { match ->
        val token = match.groupValues[1]
        val code = if (token.startsWith("x", ignoreCase = true)) {
          token.drop(1).toIntOrNull(16)
        } else {
          token.toIntOrNull(10)
        }
        code?.toChar()?.toString() ?: match.value
      }
      if (afterHtml == current) return current
      current = afterHtml
    }
    return current
  }

  fun containsSensitiveToken(text: String?): String? {
    if (text.isNullOrBlank()) return null
    val decoded = decodeEscapedText(text)
    for (candidate in listOf(text, decoded)) {
      if (RecorderSensitiveDataGuard.containsSensitiveToken(candidate)) {
        return "Sensitive credential or token pattern detected."
      }
      val check = ExtractionSanitizer.checkValueSafety(value = candidate, variableOrFieldName = null)
      if (check.isSensitive) {
        return check.reason ?: "Sensitive data detected."
      }
    }
    return null
  }

  fun validateIdentifierName(
    name: String,
    role: String = "identifier",
    line: Int = 1,
    column: Int = 1,
  ): ScriptDiagnosticIssue? {
    val issue = checkIdentifierSafety(name, line, column) ?: return null
    return issue.copy(message = "Invalid $role '$name': ${issue.message}")
  }

  fun validateRuntimeValue(
    value: ScriptValue,
    keyHint: String? = null,
    line: Int = 1,
    column: Int = 1,
  ): ScriptDiagnosticIssue? =
    checkScriptValueSafety(value = value, keyHint = keyHint, depth = 0, line = line, column = column)

  fun sanitizeDiagnosticMessage(rawMessage: String): String =
    RecorderSensitiveDataGuard.sanitizeText(rawMessage, maxLength = 320)
}
