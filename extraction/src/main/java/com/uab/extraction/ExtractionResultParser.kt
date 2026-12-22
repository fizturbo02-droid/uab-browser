package com.uab.extraction

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/**
 * Decodes raw JSON payloads returned from WebView.evaluateJavascript, enforces ExtractionSanitizer
 * and ExtractionValidator on every field/record, and produces structured ExtractionRunResult models.
 */
object ExtractionResultParser {
  private val json = Json {
    ignoreUnknownKeys = true
    isLenient = false
    encodeDefaults = true
  }

  @Serializable
  internal data class RawFieldPayload(
    val fieldName: String = "",
    val matched: Boolean = false,
    val matchCount: Int = 0,
    val ambiguous: Boolean = false,
    val visible: Boolean = true,
    val sensitiveBlocked: Boolean = false,
    val tagName: String = "",
    val inputType: String = "",
    val elementId: String = "",
    val nameAttribute: String = "",
    val ariaLabel: String = "",
    val autocomplete: String = "",
    val selectorUsed: String? = null,
    val rawValue: String? = null,
    val errorCode: String? = null,
    val error: String? = null,
  )

  @Serializable
  internal data class RawRecordPayload(
    val recordIndex: Int = 0,
    val fields: List<RawFieldPayload> = emptyList(),
  )

  @Serializable
  internal data class RawPaginationPayload(
    val hasNextPageIndicator: Boolean = false,
    val nextPageLabel: String? = null,
    val currentPageIndicator: String? = null,
    val totalItemsIndicator: String? = null,
  )

  @Serializable
  internal data class RawExtractionResponse(
    val ok: Boolean = false,
    val mode: String = "SINGLE",
    val captchaDetected: Boolean = false,
    val error: String? = null,
    val pageUrl: String = "",
    val fields: List<RawFieldPayload> = emptyList(),
    val containerSelectorUsed: String? = null,
    val containerError: String? = null,
    val totalContainersFound: Int = 0,
    val limitReached: Boolean = false,
    val maxRecords: Int = 100,
    val pagination: RawPaginationPayload? = null,
    val records: List<RawRecordPayload> = emptyList(),
  )

  /**
   * Unwraps Chromium evaluateJavascript's double-encoded JSON string when necessary.
   */
  fun unwrapJavascriptResult(raw: String?): String? {
    if (raw == null) return null
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed == "null" || trimmed == "undefined") return null
    if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
      val decoded = runCatching { json.decodeFromString<String>(trimmed) }.getOrNull()
      if (decoded != null) return decoded
    }
    return trimmed
  }

  fun parseSingleObjectRun(
    rawJsOutput: String?,
    definition: ExtractionDefinition,
    profileId: String,
    tabId: String,
    fallbackPageUrl: String,
    executionId: String?,
    durationMillis: Long,
    runId: String = UUID.randomUUID().toString(),
  ): ExtractionRunResult {
    val decoded = unwrapJavascriptResult(rawJsOutput)
    if (decoded.isNullOrBlank()) {
      return failedRun(
        runId = runId,
        executionId = executionId,
        definition = definition,
        profileId = profileId,
        tabId = tabId,
        pageUrl = fallbackPageUrl,
        durationMillis = durationMillis,
        code = ExtractionErrorCode.BRIDGE_ERROR,
        message = "Extraction script returned empty output.",
      )
    }

    val payload = runCatching { json.decodeFromString<RawExtractionResponse>(decoded) }.getOrElse { err ->
      return failedRun(
        runId = runId,
        executionId = executionId,
        definition = definition,
        profileId = profileId,
        tabId = tabId,
        pageUrl = fallbackPageUrl,
        durationMillis = durationMillis,
        code = ExtractionErrorCode.BRIDGE_ERROR,
        message = "Malformed extraction response JSON: ${err.message}",
      )
    }

    val safePageUrl = ExtractionSanitizer.sanitizeUrl(payload.pageUrl.ifBlank { fallbackPageUrl })

    if (payload.captchaDetected) {
      return failedRun(
        runId = runId,
        executionId = executionId,
        definition = definition,
        profileId = profileId,
        tabId = tabId,
        pageUrl = safePageUrl,
        durationMillis = durationMillis,
        code = ExtractionErrorCode.CAPTCHA_OR_ANTIBOT_DETECTED,
        message = payload.error ?: "CAPTCHA or anti-bot gate detected.",
      )
    }

    if (!payload.ok) {
      return failedRun(
        runId = runId,
        executionId = executionId,
        definition = definition,
        profileId = profileId,
        tabId = tabId,
        pageUrl = safePageUrl,
        durationMillis = durationMillis,
        code = ExtractionErrorCode.BRIDGE_ERROR,
        message = ExtractionSanitizer.sanitizeDiagnosticMessage(payload.error ?: "Extraction script failed."),
      )
    }

    val fieldMap = payload.fields.associateBy { it.fieldName }
    val recordEntries = linkedMapOf<String, JsonElement>()
    val errors = mutableListOf<ExtractionFieldError>()
    val warnings = mutableListOf<ExtractionWarning>()
    var requiredFailed = false
    var nonEmptyCount = 0

    definition.fields.sortedBy { it.orderIndex }.forEach { fieldDef ->
      val rawField = fieldMap[fieldDef.fieldName]
      val processed = processRawField(
        fieldDef = fieldDef,
        rawField = rawField,
        sourcePageUrl = safePageUrl,
        recordIndex = null,
      )
      recordEntries[fieldDef.fieldName] = processed.value
      if (processed.value !is JsonNull) nonEmptyCount++
      processed.error?.let { err ->
        errors.add(err)
        if (fieldDef.isRequired || err.code == ExtractionErrorCode.SENSITIVE_DATA_BLOCKED || err.code == ExtractionErrorCode.SELECTOR_AMBIGUOUS) {
          requiredFailed = true
        }
      }
      processed.warning?.let(warnings::add)
    }

    val recordObject = JsonObject(recordEntries)
    val recordJson = json.encodeToString(JsonElement.serializer(), recordObject)

    val status = when {
      requiredFailed -> ExtractionRunStatus.FAILED
      errors.isNotEmpty() || warnings.isNotEmpty() -> {
        if (nonEmptyCount == 0 && errors.isNotEmpty()) ExtractionRunStatus.FAILED
        else ExtractionRunStatus.PARTIALLY_COMPLETED
      }
      else -> ExtractionRunStatus.COMPLETED
    }

    return ExtractionRunResult(
      id = runId,
      executionId = executionId,
      definitionId = definition.id,
      definitionName = definition.name,
      profileId = profileId,
      tabId = tabId,
      sourcePageUrl = safePageUrl,
      status = status,
      isCollection = false,
      recordCount = if (status == ExtractionRunStatus.FAILED && nonEmptyCount == 0) 0 else 1,
      isPartialResult = status == ExtractionRunStatus.PARTIALLY_COMPLETED || (status == ExtractionRunStatus.FAILED && nonEmptyCount > 0),
      durationMillis = durationMillis,
      structuredDataJson = recordJson,
      recordsJson = if (status == ExtractionRunStatus.FAILED && nonEmptyCount == 0) emptyList() else listOf(recordJson),
      fieldErrors = errors,
      warnings = warnings,
    )
  }

  fun parseCollectionRun(
    rawJsOutput: String?,
    definition: ExtractionDefinition,
    profileId: String,
    tabId: String,
    fallbackPageUrl: String,
    executionId: String?,
    durationMillis: Long,
    runId: String = UUID.randomUUID().toString(),
  ): ExtractionRunResult {
    val decoded = unwrapJavascriptResult(rawJsOutput)
    if (decoded.isNullOrBlank()) {
      return failedRun(
        runId = runId,
        executionId = executionId,
        definition = definition,
        profileId = profileId,
        tabId = tabId,
        pageUrl = fallbackPageUrl,
        durationMillis = durationMillis,
        code = ExtractionErrorCode.BRIDGE_ERROR,
        message = "Collection extraction script returned empty output.",
      )
    }

    val payload = runCatching { json.decodeFromString<RawExtractionResponse>(decoded) }.getOrElse { err ->
      return failedRun(
        runId = runId,
        executionId = executionId,
        definition = definition,
        profileId = profileId,
        tabId = tabId,
        pageUrl = fallbackPageUrl,
        durationMillis = durationMillis,
        code = ExtractionErrorCode.BRIDGE_ERROR,
        message = "Malformed collection extraction response JSON: ${err.message}",
      )
    }

    val safePageUrl = ExtractionSanitizer.sanitizeUrl(payload.pageUrl.ifBlank { fallbackPageUrl })

    if (payload.captchaDetected) {
      return failedRun(
        runId = runId,
        executionId = executionId,
        definition = definition,
        profileId = profileId,
        tabId = tabId,
        pageUrl = safePageUrl,
        durationMillis = durationMillis,
        code = ExtractionErrorCode.CAPTCHA_OR_ANTIBOT_DETECTED,
        message = payload.error ?: "CAPTCHA or anti-bot gate detected.",
      )
    }

    if (!payload.ok) {
      return failedRun(
        runId = runId,
        executionId = executionId,
        definition = definition,
        profileId = profileId,
        tabId = tabId,
        pageUrl = safePageUrl,
        durationMillis = durationMillis,
        code = ExtractionErrorCode.BRIDGE_ERROR,
        message = ExtractionSanitizer.sanitizeDiagnosticMessage(payload.error ?: "Collection extraction script failed."),
      )
    }

    val warnings = mutableListOf<ExtractionWarning>()
    val errors = mutableListOf<ExtractionFieldError>()
    val skipEmpty = definition.collectionConfig?.skipEmptyRecords ?: true

    if (payload.limitReached) {
      warnings.add(
        ExtractionWarning(
          code = ExtractionErrorCode.RECORD_LIMIT_REACHED,
          message = "Discovered ${payload.totalContainersFound} items on current page; capped at configured limit of ${payload.maxRecords} records.",
        )
      )
    }

    if (payload.records.isEmpty()) {
      val containerMsg = payload.containerError ?: "No collection item containers matched on the current page."
      val anyRequired = definition.fields.any { it.isRequired }
      if (anyRequired) {
        errors.add(
          ExtractionFieldError(
            fieldName = definition.fields.firstOrNull { it.isRequired }?.fieldName ?: "_container",
            code = ExtractionErrorCode.ELEMENT_NOT_FOUND,
            message = containerMsg,
            selectorUsed = definition.collectionConfig?.itemContainerSelector?.value,
          )
        )
      } else {
        warnings.add(
          ExtractionWarning(
            code = ExtractionErrorCode.ELEMENT_NOT_FOUND,
            message = containerMsg,
          )
        )
      }
      return ExtractionRunResult(
        id = runId,
        executionId = executionId,
        definitionId = definition.id,
        definitionName = definition.name,
        profileId = profileId,
        tabId = tabId,
        sourcePageUrl = safePageUrl,
        status = if (anyRequired) ExtractionRunStatus.FAILED else ExtractionRunStatus.COMPLETED,
        isCollection = true,
        recordCount = 0,
        isPartialResult = false,
        durationMillis = durationMillis,
        structuredDataJson = "[]",
        recordsJson = emptyList(),
        fieldErrors = errors,
        warnings = warnings,
        paginationMetadata = payload.pagination?.toDomain(),
      )
    }

    val sortedFields = definition.fields.sortedBy { it.orderIndex }
    val recordObjects = mutableListOf<JsonObject>()
    val recordStrings = mutableListOf<String>()
    var anyRequiredFailed = false
    var anySensitiveBlocked = false

    payload.records.forEach { rawRecord ->
      val fieldMap = rawRecord.fields.associateBy { it.fieldName }
      val entries = linkedMapOf<String, JsonElement>()
      var nonNullFields = 0
      val recordErrors = mutableListOf<ExtractionFieldError>()
      val recordWarnings = mutableListOf<ExtractionWarning>()

      sortedFields.forEach { fieldDef ->
        val processed = processRawField(
          fieldDef = fieldDef,
          rawField = fieldMap[fieldDef.fieldName],
          sourcePageUrl = safePageUrl,
          recordIndex = rawRecord.recordIndex,
        )
        entries[fieldDef.fieldName] = processed.value
        if (processed.value !is JsonNull) nonNullFields++
        processed.error?.let { err ->
          recordErrors.add(err)
          if (fieldDef.isRequired) anyRequiredFailed = true
          if (err.code == ExtractionErrorCode.SENSITIVE_DATA_BLOCKED) anySensitiveBlocked = true
        }
        processed.warning?.let(recordWarnings::add)
      }

      if (skipEmpty && nonNullFields == 0 && recordErrors.isEmpty()) {
        // Skip empty non-matching container rows silently
        return@forEach
      }
      errors.addAll(recordErrors)
      warnings.addAll(recordWarnings)
      val obj = JsonObject(entries)
      recordObjects.add(obj)
      recordStrings.add(json.encodeToString(JsonElement.serializer(), obj))
    }

    val arrayJson = json.encodeToString(JsonElement.serializer(), JsonArray(recordObjects))
    val status = when {
      anySensitiveBlocked -> ExtractionRunStatus.FAILED
      anyRequiredFailed && recordObjects.isEmpty() -> ExtractionRunStatus.FAILED
      anyRequiredFailed -> ExtractionRunStatus.FAILED
      errors.isNotEmpty() || warnings.isNotEmpty() -> ExtractionRunStatus.PARTIALLY_COMPLETED
      else -> ExtractionRunStatus.COMPLETED
    }

    return ExtractionRunResult(
      id = runId,
      executionId = executionId,
      definitionId = definition.id,
      definitionName = definition.name,
      profileId = profileId,
      tabId = tabId,
      sourcePageUrl = safePageUrl,
      status = status,
      isCollection = true,
      recordCount = recordObjects.size,
      isPartialResult = status == ExtractionRunStatus.PARTIALLY_COMPLETED || payload.limitReached || (status == ExtractionRunStatus.FAILED && recordObjects.isNotEmpty()),
      durationMillis = durationMillis,
      structuredDataJson = arrayJson,
      recordsJson = recordStrings,
      fieldErrors = errors,
      warnings = warnings,
      paginationMetadata = payload.pagination?.toDomain(),
    )
  }

  fun parseFieldPreview(
    rawJsOutput: String?,
    field: ExtractionFieldDefinition,
    fallbackPageUrl: String,
  ): FieldPreviewResult {
    val decoded = unwrapJavascriptResult(rawJsOutput)
      ?: return FieldPreviewResult(
        fieldName = field.fieldName,
        matched = false,
        errorCode = ExtractionErrorCode.BRIDGE_ERROR,
        errorMessage = "Preview script returned empty output.",
      )

    val payload = runCatching { json.decodeFromString<RawExtractionResponse>(decoded) }.getOrElse { err ->
      return FieldPreviewResult(
        fieldName = field.fieldName,
        matched = false,
        errorCode = ExtractionErrorCode.BRIDGE_ERROR,
        errorMessage = "Malformed preview JSON: ${err.message}",
      )
    }

    if (payload.captchaDetected) {
      return FieldPreviewResult(
        fieldName = field.fieldName,
        matched = false,
        errorCode = ExtractionErrorCode.CAPTCHA_OR_ANTIBOT_DETECTED,
        errorMessage = payload.error ?: "CAPTCHA detected.",
      )
    }

    val rawField = payload.fields.firstOrNull()
      ?: return FieldPreviewResult(
        fieldName = field.fieldName,
        matched = false,
        errorCode = ExtractionErrorCode.ELEMENT_NOT_FOUND,
        errorMessage = payload.error ?: "No element preview returned.",
      )

    val safePageUrl = ExtractionSanitizer.sanitizeUrl(payload.pageUrl.ifBlank { fallbackPageUrl })
    val processed = processRawField(field, rawField, safePageUrl, recordIndex = null)

    return FieldPreviewResult(
      fieldName = field.fieldName,
      matched = rawField.matched && !rawField.ambiguous && processed.error == null,
      matchCount = rawField.matchCount,
      isAmbiguous = rawField.ambiguous,
      isVisible = rawField.visible,
      isSensitiveBlocked = rawField.sensitiveBlocked || processed.error?.code == ExtractionErrorCode.SENSITIVE_DATA_BLOCKED,
      rawValue = if (rawField.sensitiveBlocked || processed.error?.code == ExtractionErrorCode.SENSITIVE_DATA_BLOCKED) null else rawField.rawValue,
      normalizedValue = processed.normalizedText,
      typedValueJson = if (processed.value is JsonNull) null else json.encodeToString(JsonElement.serializer(), processed.value),
      selectorUsed = rawField.selectorUsed,
      errorCode = processed.error?.code,
      errorMessage = processed.error?.message,
      warningMessage = processed.warning?.message,
    )
  }

  private fun processRawField(
    fieldDef: ExtractionFieldDefinition,
    rawField: RawFieldPayload?,
    sourcePageUrl: String,
    recordIndex: Int?,
  ): ExtractionValidator.FieldValidationOutcome {
    if (rawField == null) {
      return ExtractionValidator.handleMissingValue(
        field = fieldDef,
        recordIndex = recordIndex,
        selectorUsed = fieldDef.targetSelector?.value,
        reason = "Field missing in DOM response.",
      )
    }

    if (rawField.ambiguous) {
      return ExtractionValidator.FieldValidationOutcome(
        value = JsonNull,
        error = ExtractionFieldError(
          fieldName = fieldDef.fieldName,
          recordIndex = recordIndex,
          code = ExtractionErrorCode.SELECTOR_AMBIGUOUS,
          message = rawField.error ?: "Selector matched ${rawField.matchCount} elements; refusing silent substitution.",
          selectorUsed = rawField.selectorUsed,
          matchCount = rawField.matchCount,
        ),
      )
    }

    // Double-check live DOM element sensitivity on the Kotlin side as defense-in-depth
    val domSafety = ExtractionSanitizer.checkDomElementSafety(
      tagName = rawField.tagName,
      inputType = rawField.inputType,
      elementId = rawField.elementId,
      nameAttribute = rawField.nameAttribute,
      ariaLabel = rawField.ariaLabel,
      autocomplete = rawField.autocomplete,
      selectorUsed = rawField.selectorUsed,
      domFlaggedSensitive = rawField.sensitiveBlocked,
    )
    if (domSafety.isSensitive) {
      return ExtractionValidator.FieldValidationOutcome(
        value = JsonNull,
        error = ExtractionFieldError(
          fieldName = fieldDef.fieldName,
          recordIndex = recordIndex,
          code = ExtractionErrorCode.SENSITIVE_DATA_BLOCKED,
          message = domSafety.reason ?: "Refused to extract from sensitive DOM field.",
          selectorUsed = rawField.selectorUsed,
          matchCount = rawField.matchCount,
        ),
      )
    }

    if (rawField.errorCode == "DISALLOWED_ATTRIBUTE_OR_PROPERTY" || rawField.errorCode == "DISALLOWED_HTML_METADATA_KEY") {
      val code = ExtractionErrorCode.entries.firstOrNull { it.name == rawField.errorCode }
        ?: ExtractionErrorCode.DISALLOWED_ATTRIBUTE_OR_PROPERTY
      return ExtractionValidator.FieldValidationOutcome(
        value = JsonNull,
        error = ExtractionFieldError(
          fieldName = fieldDef.fieldName,
          recordIndex = recordIndex,
          code = code,
          message = rawField.error ?: "Disallowed attribute, property, or metadata key.",
          selectorUsed = rawField.selectorUsed,
        ),
      )
    }

    if (!rawField.matched) {
      val reason = rawField.error ?: if (!rawField.visible) "Matched element is hidden." else "Element not found."
      return ExtractionValidator.handleMissingValue(
        field = fieldDef,
        recordIndex = recordIndex,
        selectorUsed = rawField.selectorUsed ?: fieldDef.targetSelector?.value,
        reason = reason,
      )
    }

    return ExtractionValidator.processValue(
      field = fieldDef,
      rawValue = rawField.rawValue,
      sourcePageUrl = sourcePageUrl,
      recordIndex = recordIndex,
      selectorUsed = rawField.selectorUsed,
    )
  }

  private fun RawPaginationPayload.toDomain(): PaginationMetadata = PaginationMetadata(
    hasNextPageIndicator = hasNextPageIndicator,
    nextPageLabel = nextPageLabel?.takeIf { it.isNotBlank() },
    currentPageIndicator = currentPageIndicator?.takeIf { it.isNotBlank() },
    totalItemsIndicator = totalItemsIndicator?.takeIf { it.isNotBlank() },
  )

  fun failedRun(
    runId: String = UUID.randomUUID().toString(),
    executionId: String?,
    definition: ExtractionDefinition,
    profileId: String,
    tabId: String,
    pageUrl: String,
    durationMillis: Long,
    code: ExtractionErrorCode,
    message: String,
    status: ExtractionRunStatus = ExtractionRunStatus.FAILED,
  ): ExtractionRunResult = ExtractionRunResult(
    id = runId,
    executionId = executionId,
    definitionId = definition.id,
    definitionName = definition.name,
    profileId = profileId,
    tabId = tabId,
    sourcePageUrl = ExtractionSanitizer.sanitizeUrl(pageUrl),
    status = status,
    isCollection = definition.isCollection,
    recordCount = 0,
    isPartialResult = false,
    durationMillis = durationMillis,
    structuredDataJson = if (definition.isCollection) "[]" else "{}",
    recordsJson = emptyList(),
    fieldErrors = listOf(
      ExtractionFieldError(
        fieldName = "_extraction",
        code = code,
        message = ExtractionSanitizer.sanitizeDiagnosticMessage(message),
      )
    ),
  )
}
