package com.uab.extraction

import com.uab.recorder.SerializedSelector
import kotlinx.serialization.Serializable

@Serializable
enum class ExtractionDataType(val displayName: String) {
  STRING("String"),
  NUMBER("Number"),
  BOOLEAN("Boolean"),
  DATE("Date"),
  DATETIME("Date & Time"),
  URL("URL"),
  OBJECT("Object"),
  ARRAY("Array"),
}

@Serializable
enum class ExtractionMethod(val displayName: String, val requiresAttributeOrKey: Boolean = false) {
  TEXT_CONTENT("Text Content"),
  INNER_TEXT("Inner Text"),
  ATTRIBUTE("Attribute", requiresAttributeOrKey = true),
  PROPERTY("DOM Property", requiresAttributeOrKey = true),
  LINK_HREF("Link URL (href)"),
  IMAGE_SRC("Image URL (src)"),
  INPUT_VALUE("Input Value"),
  HTML_METADATA("Page Metadata", requiresAttributeOrKey = true),
}

/**
 * Explicit allowlist for HTML_METADATA extraction.
 * Arbitrary HTML, script content, innerHTML/outerHTML, cookies, and storage are strictly prohibited.
 */
@Serializable
enum class ApprovedHtmlMetadataKey(val key: String, val displayName: String) {
  TITLE("title", "Document Title"),
  PAGE_URL("page_url", "Current Page URL"),
  CANONICAL_URL("canonical_url", "Canonical URL"),
  META_DESCRIPTION("meta_description", "Meta Description"),
  META_KEYWORDS("meta_keywords", "Meta Keywords"),
  OG_TITLE("og:title", "Open Graph Title"),
  OG_DESCRIPTION("og:description", "Open Graph Description"),
  OG_IMAGE("og:image", "Open Graph Image"),
  OG_URL("og:url", "Open Graph URL"),
  LANG("lang", "Document Language"),
  CHARSET("charset", "Character Set");

  companion object {
    fun fromKey(raw: String?): ApprovedHtmlMetadataKey? {
      if (raw.isNullOrBlank()) return null
      val normalized = raw.trim().lowercase()
      return entries.firstOrNull {
        it.key.equals(normalized, ignoreCase = true) || it.name.equals(normalized, ignoreCase = true)
      }
    }
  }
}

@Serializable
enum class ExtractionFailurePolicy(val displayName: String) {
  FAIL_EXECUTION("Fail Execution"),
  CONTINUE_WITH_PARTIAL_RESULT("Continue with Partial Result"),
}

@Serializable
enum class ExtractionRunStatus(val displayName: String) {
  COMPLETED("Completed"),
  PARTIALLY_COMPLETED("Partial"),
  FAILED("Failed"),
  CANCELLED("Cancelled"),
}

@Serializable
enum class ExtractionErrorCode(val displayName: String) {
  DEFINITION_INVALID("Invalid Definition"),
  URL_OR_DOMAIN_MISMATCH("URL/Domain Mismatch"),
  SELECTOR_MISSING("Missing Selector"),
  SELECTOR_AMBIGUOUS("Ambiguous Selector"),
  ELEMENT_NOT_FOUND("Element Not Found"),
  ELEMENT_HIDDEN("Hidden Element"),
  SENSITIVE_DATA_BLOCKED("Sensitive Data Blocked"),
  CAPTCHA_OR_ANTIBOT_DETECTED("CAPTCHA / Anti-Bot Detected"),
  TYPE_CONVERSION_FAILED("Type Conversion Failed"),
  VALIDATION_FAILED("Validation Failed"),
  REQUIRED_FIELD_MISSING("Required Field Missing"),
  DISALLOWED_ATTRIBUTE_OR_PROPERTY("Disallowed Attribute/Property"),
  DISALLOWED_HTML_METADATA_KEY("Disallowed Metadata Key"),
  BRIDGE_ERROR("WebView Bridge Error"),
  TIMEOUT("Extraction Timeout"),
  CANCELLED("Extraction Cancelled"),
  NAVIGATION_CHANGED("Page Navigated"),
  WEBVIEW_DESTROYED("WebView Destroyed"),
  PROFILE_MISMATCH("Profile Mismatch"),
  RECORD_LIMIT_REACHED("Record Limit Reached"),
}

@Serializable
data class TextNormalizationRules(
  val trim: Boolean = true,
  val collapseWhitespace: Boolean = true,
  val lowercase: Boolean = false,
  val uppercase: Boolean = false,
  val stripCurrencySymbols: Boolean = false,
  val regexReplacePattern: String? = null,
  val regexReplacement: String = "",
  val maxLength: Int = 2_000,
)

@Serializable
data class FieldValidationRules(
  val minLength: Int? = null,
  val maxLength: Int? = null,
  val minNumber: Double? = null,
  val maxNumber: Double? = null,
  val regexPattern: String? = null,
  val allowedValues: List<String> = emptyList(),
  val requireAbsoluteUrl: Boolean = false,
)

/**
 * Informational pagination metadata discovered on the current page.
 * UAB never clicks pagination links or triggers automatic page navigation during extraction.
 */
@Serializable
data class PaginationMetadata(
  val hasNextPageIndicator: Boolean = false,
  val nextPageLabel: String? = null,
  val currentPageIndicator: String? = null,
  val totalItemsIndicator: String? = null,
)

@Serializable
data class CollectionExtractionConfig(
  val itemContainerSelector: SerializedSelector,
  val alternativeContainerSelectors: List<SerializedSelector> = emptyList(),
  val maxRecords: Int = DEFAULT_MAX_RECORDS,
  val skipEmptyRecords: Boolean = true,
  val detectPaginationMetadata: Boolean = false,
  val paginationNextSelector: String? = null,
) {
  companion object {
    const val DEFAULT_MAX_RECORDS = 100
    const val MIN_MAX_RECORDS = 1
    const val ABSOLUTE_MAX_RECORDS = 500
  }
}

@Serializable
data class ExtractionFieldDefinition(
  val id: String,
  val fieldName: String,
  val label: String = "",
  val dataType: ExtractionDataType = ExtractionDataType.STRING,
  val extractionMethod: ExtractionMethod = ExtractionMethod.TEXT_CONTENT,
  val attributeOrPropertyName: String? = null,
  val targetSelector: SerializedSelector? = null,
  val alternativeSelectors: List<SerializedSelector> = emptyList(),
  val isRequired: Boolean = false,
  val defaultValueJson: String? = null,
  val normalizationRules: TextNormalizationRules = TextNormalizationRules(),
  val validationRules: FieldValidationRules = FieldValidationRules(),
  val orderIndex: Int = 0,
) {
  fun displayLabel(): String = label.ifBlank { fieldName }
}

@Serializable
data class ExtractionDefinition(
  val id: String,
  val name: String,
  val description: String = "",
  val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
  val profileId: String? = null,
  val targetUrlPattern: String = "",
  val targetDomain: String = "",
  val fields: List<ExtractionFieldDefinition> = emptyList(),
  val isCollection: Boolean = false,
  val collectionConfig: CollectionExtractionConfig? = null,
  val failurePolicy: ExtractionFailurePolicy = ExtractionFailurePolicy.FAIL_EXECUTION,
  val outputVariableName: String = "",
  val createdAtMillis: Long = System.currentTimeMillis(),
  val updatedAtMillis: Long = System.currentTimeMillis(),
) {
  companion object {
    const val CURRENT_SCHEMA_VERSION = 1
  }
}

@Serializable
data class ExtractionFieldError(
  val fieldName: String,
  val recordIndex: Int? = null,
  val code: ExtractionErrorCode,
  val message: String,
  val selectorUsed: String? = null,
  val matchCount: Int = 0,
)

@Serializable
data class ExtractionWarning(
  val code: ExtractionErrorCode,
  val message: String,
  val fieldName: String? = null,
  val recordIndex: Int? = null,
)

@Serializable
data class ExtractionRunResult(
  val id: String,
  val executionId: String? = null,
  val definitionId: String,
  val definitionName: String,
  val profileId: String,
  val tabId: String,
  val sourcePageUrl: String,
  val status: ExtractionRunStatus,
  val isCollection: Boolean = false,
  val recordCount: Int = 0,
  val isPartialResult: Boolean = false,
  val durationMillis: Long = 0L,
  val structuredDataJson: String = "{}",
  val recordsJson: List<String> = emptyList(),
  val fieldErrors: List<ExtractionFieldError> = emptyList(),
  val warnings: List<ExtractionWarning> = emptyList(),
  val paginationMetadata: PaginationMetadata? = null,
  val createdAtMillis: Long = System.currentTimeMillis(),
)

data class ExtractionExecutionConfig(
  val timeoutMillis: Long = 10_000L,
  val includeHiddenElements: Boolean = false,
  val maxRecordsCap: Int = CollectionExtractionConfig.ABSOLUTE_MAX_RECORDS,
  val enforceDomainConstraints: Boolean = true,
)

data class FieldPreviewResult(
  val fieldName: String,
  val matched: Boolean,
  val matchCount: Int = 0,
  val isAmbiguous: Boolean = false,
  val isVisible: Boolean = true,
  val isSensitiveBlocked: Boolean = false,
  val rawValue: String? = null,
  val normalizedValue: String? = null,
  val typedValueJson: String? = null,
  val selectorUsed: String? = null,
  val errorCode: ExtractionErrorCode? = null,
  val errorMessage: String? = null,
  val warningMessage: String? = null,
)

data class ExtractionValidationIssue(
  val fieldName: String? = null,
  val code: ExtractionErrorCode,
  val message: String,
)

data class ExtractionValidationReport(
  val isValid: Boolean,
  val issues: List<ExtractionValidationIssue> = emptyList(),
)
