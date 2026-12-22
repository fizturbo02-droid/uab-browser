package com.uab.extraction

import kotlinx.serialization.json.Json

/**
 * Validates ExtractionDefinition schemas before persistence or execution.
 */
object ExtractionSchemaValidator {
  const val MAX_NAME_LENGTH = 80
  const val MAX_DESCRIPTION_LENGTH = 280
  const val MAX_FIELDS_PER_DEFINITION = 50
  val VALID_IDENTIFIER_REGEX = Regex("^[a-zA-Z_][a-zA-Z0-9_]{0,63}$")

  private val json = Json { isLenient = false }

  fun validate(definition: ExtractionDefinition): ExtractionValidationReport {
    val issues = mutableListOf<ExtractionValidationIssue>()

    if (definition.id.isBlank()) {
      issues.add(
        ExtractionValidationIssue(
          code = ExtractionErrorCode.DEFINITION_INVALID,
          message = "Extraction definition ID cannot be blank.",
        )
      )
    }
    val trimmedName = definition.name.trim()
    if (trimmedName.isBlank()) {
      issues.add(
        ExtractionValidationIssue(
          code = ExtractionErrorCode.DEFINITION_INVALID,
          message = "Extraction definition name cannot be empty.",
        )
      )
    } else if (trimmedName.length > MAX_NAME_LENGTH) {
      issues.add(
        ExtractionValidationIssue(
          code = ExtractionErrorCode.DEFINITION_INVALID,
          message = "Extraction definition name must be $MAX_NAME_LENGTH characters or fewer.",
        )
      )
    }

    if (definition.schemaVersion <= 0 || definition.schemaVersion > ExtractionDefinition.CURRENT_SCHEMA_VERSION) {
      issues.add(
        ExtractionValidationIssue(
          code = ExtractionErrorCode.DEFINITION_INVALID,
          message = "Unsupported extraction schema version: ${definition.schemaVersion}.",
        )
      )
    }

    if (definition.outputVariableName.isNotBlank() && !VALID_IDENTIFIER_REGEX.matches(definition.outputVariableName.trim())) {
      issues.add(
        ExtractionValidationIssue(
          code = ExtractionErrorCode.DEFINITION_INVALID,
          message = "Output variable name '${definition.outputVariableName}' must start with a letter/underscore and contain only letters, digits, and underscores.",
        )
      )
    }

    if (definition.fields.isEmpty()) {
      issues.add(
        ExtractionValidationIssue(
          code = ExtractionErrorCode.DEFINITION_INVALID,
          message = "At least one extraction field is required.",
        )
      )
    } else if (definition.fields.size > MAX_FIELDS_PER_DEFINITION) {
      issues.add(
        ExtractionValidationIssue(
          code = ExtractionErrorCode.DEFINITION_INVALID,
          message = "Extraction definition cannot exceed $MAX_FIELDS_PER_DEFINITION fields.",
        )
      )
    }

    if (definition.isCollection) {
      val cfg = definition.collectionConfig
      if (cfg == null) {
        issues.add(
          ExtractionValidationIssue(
            code = ExtractionErrorCode.DEFINITION_INVALID,
            message = "Collection extraction requires a CollectionExtractionConfig with an item container selector.",
          )
        )
      } else {
        if (cfg.itemContainerSelector.value.isBlank()) {
          issues.add(
            ExtractionValidationIssue(
              code = ExtractionErrorCode.SELECTOR_MISSING,
              message = "Collection item container selector cannot be empty.",
            )
          )
        }
        if (cfg.maxRecords !in CollectionExtractionConfig.MIN_MAX_RECORDS..CollectionExtractionConfig.ABSOLUTE_MAX_RECORDS) {
          issues.add(
            ExtractionValidationIssue(
              code = ExtractionErrorCode.DEFINITION_INVALID,
              message = "Collection maxRecords must be between ${CollectionExtractionConfig.MIN_MAX_RECORDS} and ${CollectionExtractionConfig.ABSOLUTE_MAX_RECORDS}.",
            )
          )
        }
      }
    }

    val seenFieldNames = mutableSetOf<String>()
    definition.fields.forEach { field ->
      validateField(field, definition.isCollection, seenFieldNames, issues)
    }

    return ExtractionValidationReport(
      isValid = issues.isEmpty(),
      issues = issues,
    )
  }

  private fun validateField(
    field: ExtractionFieldDefinition,
    isCollection: Boolean,
    seenFieldNames: MutableSet<String>,
    issues: MutableList<ExtractionValidationIssue>,
  ) {
    val trimmedFieldName = field.fieldName.trim()
    if (trimmedFieldName.isBlank() || !VALID_IDENTIFIER_REGEX.matches(trimmedFieldName)) {
      issues.add(
        ExtractionValidationIssue(
          fieldName = field.fieldName,
          code = ExtractionErrorCode.DEFINITION_INVALID,
          message = "Field name '${field.fieldName}' must be a valid identifier (letters, digits, underscores, starting with letter or underscore).",
        )
      )
    } else if (!seenFieldNames.add(trimmedFieldName)) {
      issues.add(
        ExtractionValidationIssue(
          fieldName = trimmedFieldName,
          code = ExtractionErrorCode.DEFINITION_INVALID,
          message = "Duplicate field name '$trimmedFieldName' in extraction definition.",
        )
      )
    }

    // Safety check on field metadata / attributes / selectors
    val safety = ExtractionSanitizer.checkFieldDefinitionSafety(field)
    if (safety.isSensitive) {
      val code = if (field.extractionMethod == ExtractionMethod.ATTRIBUTE || field.extractionMethod == ExtractionMethod.PROPERTY) {
        ExtractionErrorCode.DISALLOWED_ATTRIBUTE_OR_PROPERTY
      } else {
        ExtractionErrorCode.SENSITIVE_DATA_BLOCKED
      }
      issues.add(
        ExtractionValidationIssue(
          fieldName = trimmedFieldName.ifBlank { field.id },
          code = code,
          message = safety.reason ?: "Field targets sensitive data prohibited by safety policy.",
        )
      )
    }

    // Method-specific checks
    when (field.extractionMethod) {
      ExtractionMethod.HTML_METADATA -> {
        if (ApprovedHtmlMetadataKey.fromKey(field.attributeOrPropertyName) == null) {
          issues.add(
            ExtractionValidationIssue(
              fieldName = trimmedFieldName,
              code = ExtractionErrorCode.DISALLOWED_HTML_METADATA_KEY,
              message = "HTML_METADATA key '${field.attributeOrPropertyName.orEmpty()}' is not in the approved metadata allowlist.",
            )
          )
        }
      }
      ExtractionMethod.ATTRIBUTE, ExtractionMethod.PROPERTY -> {
        val attr = field.attributeOrPropertyName?.trim().orEmpty()
        if (attr.isBlank()) {
          issues.add(
            ExtractionValidationIssue(
              fieldName = trimmedFieldName,
              code = ExtractionErrorCode.DEFINITION_INVALID,
              message = "${field.extractionMethod.displayName} requires an attribute or property name.",
            )
          )
        }
        if (field.targetSelector == null || field.targetSelector.value.isBlank()) {
          if (!isCollection) {
            issues.add(
              ExtractionValidationIssue(
                fieldName = trimmedFieldName,
                code = ExtractionErrorCode.SELECTOR_MISSING,
                message = "Field '$trimmedFieldName' requires a target selector.",
              )
            )
          }
        }
      }
      else -> {
        val hasTarget = field.targetSelector?.value?.isNotBlank() == true ||
          field.alternativeSelectors.any { it.value.isNotBlank() }
        // For collection items, blank selector means "extract directly from item container element itself"
        if (!hasTarget && !isCollection) {
          issues.add(
            ExtractionValidationIssue(
              fieldName = trimmedFieldName,
              code = ExtractionErrorCode.SELECTOR_MISSING,
              message = "Field '$trimmedFieldName' requires a target selector.",
            )
          )
        }
      }
    }

    // Validate regex patterns if provided
    field.normalizationRules.regexReplacePattern?.takeIf { it.isNotBlank() }?.let { pattern ->
      if (runCatching { Regex(pattern) }.isFailure) {
        issues.add(
          ExtractionValidationIssue(
            fieldName = trimmedFieldName,
            code = ExtractionErrorCode.DEFINITION_INVALID,
            message = "Invalid normalization regex pattern for field '$trimmedFieldName'.",
          )
        )
      }
    }
    field.validationRules.regexPattern?.takeIf { it.isNotBlank() }?.let { pattern ->
      if (runCatching { Regex(pattern) }.isFailure) {
        issues.add(
          ExtractionValidationIssue(
            fieldName = trimmedFieldName,
            code = ExtractionErrorCode.DEFINITION_INVALID,
            message = "Invalid validation regex pattern for field '$trimmedFieldName'.",
          )
        )
      }
    }

    // Validate defaultValueJson if present
    field.defaultValueJson?.takeIf { it.isNotBlank() }?.let { rawDefault ->
      if (runCatching { json.parseToJsonElement(rawDefault) }.isFailure) {
        issues.add(
          ExtractionValidationIssue(
            fieldName = trimmedFieldName,
            code = ExtractionErrorCode.DEFINITION_INVALID,
            message = "Default value for field '$trimmedFieldName' is not valid JSON.",
          )
        )
      }
    }
  }
}
