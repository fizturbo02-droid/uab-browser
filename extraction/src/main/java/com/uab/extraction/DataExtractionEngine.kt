package com.uab.extraction

import com.uab.core.AppResult
import com.uab.inspector.InspectionWebViewPort
import com.uab.inspector.JavaScriptInspectionBridge
import kotlinx.coroutines.CancellationException

/**
 * Primary Data Extraction Engine for Milestone 6.
 * Coordinates schema validation, URL/domain constraints, sensitive-data exclusion,
 * single-value / multi-field object extraction, repeated collection extraction,
 * and live field preview against the active Android WebView via JavaScriptInspectionBridge.
 */
class DataExtractionEngine(
  private val jsBridge: JavaScriptInspectionBridge,
  private val collectionEngine: CollectionExtractionEngine = CollectionExtractionEngine(jsBridge),
) {

  suspend fun executeExtraction(
    definition: ExtractionDefinition,
    port: InspectionWebViewPort,
    profileId: String,
    tabId: String,
    executionId: String? = null,
    config: ExtractionExecutionConfig = ExtractionExecutionConfig(),
  ): ExtractionRunResult {
    val startMs = System.currentTimeMillis()
    val currentUrl = port.currentUrl

    // 1. Validate definition schema & sensitive-data policy
    val schemaReport = ExtractionSchemaValidator.validate(definition)
    if (!schemaReport.isValid) {
      val firstIssue = schemaReport.issues.first()
      return ExtractionResultParser.failedRun(
        executionId = executionId,
        definition = definition,
        profileId = profileId,
        tabId = tabId,
        pageUrl = currentUrl,
        durationMillis = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
        code = firstIssue.code,
        message = schemaReport.issues.joinToString("; ") { it.message },
      )
    }

    // 2. Validate profile / URL / domain constraints
    val constraintCheck = ExtractionTargetResolver.validatePageConstraints(
      definition = definition,
      currentUrl = currentUrl,
      activeProfileId = profileId,
      enforceDomainConstraints = config.enforceDomainConstraints,
    )
    if (constraintCheck is AppResult.Failure) {
      val code = if (constraintCheck.error.message.contains("profile", ignoreCase = true)) {
        ExtractionErrorCode.PROFILE_MISMATCH
      } else {
        ExtractionErrorCode.URL_OR_DOMAIN_MISMATCH
      }
      return ExtractionResultParser.failedRun(
        executionId = executionId,
        definition = definition,
        profileId = profileId,
        tabId = tabId,
        pageUrl = currentUrl,
        durationMillis = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
        code = code,
        message = constraintCheck.error.message,
      )
    }

    // 3. Delegate repeated collection vs single-object extraction
    if (definition.isCollection) {
      return collectionEngine.extractCollection(
        definition = definition,
        port = port,
        profileId = profileId,
        tabId = tabId,
        executionId = executionId,
        config = config,
      )
    }

    val script = ExtractionScriptProvider.buildSingleObjectExtractionScript(
      definition = definition,
      includeHidden = config.includeHiddenElements,
    )

    return try {
      when (
        val evalResult = jsBridge.evaluateScript(
          port = port,
          script = script,
          expectedProfileId = profileId,
          expectedTabId = tabId,
          timeoutMillis = config.timeoutMillis,
        )
      ) {
        is AppResult.Failure -> {
          val errMsg = evalResult.error.message
          ExtractionResultParser.failedRun(
            executionId = executionId,
            definition = definition,
            profileId = profileId,
            tabId = tabId,
            pageUrl = currentUrl,
            durationMillis = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
            code = CollectionExtractionEngine.classifyBridgeError(errMsg),
            message = errMsg,
          )
        }
        is AppResult.Success -> {
          ExtractionResultParser.parseSingleObjectRun(
            rawJsOutput = evalResult.value,
            definition = definition,
            profileId = profileId,
            tabId = tabId,
            fallbackPageUrl = currentUrl,
            executionId = executionId,
            durationMillis = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
          )
        }
      }
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (t: Throwable) {
      ExtractionResultParser.failedRun(
        executionId = executionId,
        definition = definition,
        profileId = profileId,
        tabId = tabId,
        pageUrl = currentUrl,
        durationMillis = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
        code = ExtractionErrorCode.BRIDGE_ERROR,
        message = t.message ?: "Unexpected error during data extraction.",
      )
    }
  }

  /**
   * Previews a single ExtractionFieldDefinition live against the currently loaded page
   * without mutating page state or persisting a run.
   */
  suspend fun previewField(
    field: ExtractionFieldDefinition,
    port: InspectionWebViewPort,
    profileId: String,
    tabId: String,
    includeHidden: Boolean = false,
    timeoutMillis: Long = 5_000L,
  ): FieldPreviewResult {
    val safety = ExtractionSanitizer.checkFieldDefinitionSafety(field)
    if (safety.isSensitive) {
      return FieldPreviewResult(
        fieldName = field.fieldName,
        matched = false,
        isSensitiveBlocked = true,
        errorCode = ExtractionErrorCode.SENSITIVE_DATA_BLOCKED,
        errorMessage = safety.reason ?: "Field targets sensitive data.",
      )
    }

    if (field.extractionMethod == ExtractionMethod.HTML_METADATA &&
      ApprovedHtmlMetadataKey.fromKey(field.attributeOrPropertyName) == null
    ) {
      return FieldPreviewResult(
        fieldName = field.fieldName,
        matched = false,
        errorCode = ExtractionErrorCode.DISALLOWED_HTML_METADATA_KEY,
        errorMessage = "HTML metadata key '${field.attributeOrPropertyName.orEmpty()}' is not in the allowlist.",
      )
    }

    val script = ExtractionScriptProvider.buildFieldPreviewScript(
      field = field,
      includeHidden = includeHidden,
    )

    return try {
      when (
        val eval = jsBridge.evaluateScript(
          port = port,
          script = script,
          expectedProfileId = profileId,
          expectedTabId = tabId,
          timeoutMillis = timeoutMillis,
        )
      ) {
        is AppResult.Failure -> FieldPreviewResult(
          fieldName = field.fieldName,
          matched = false,
          errorCode = CollectionExtractionEngine.classifyBridgeError(eval.error.message),
          errorMessage = eval.error.message,
        )
        is AppResult.Success -> ExtractionResultParser.parseFieldPreview(
          rawJsOutput = eval.value,
          field = field,
          fallbackPageUrl = port.currentUrl,
        )
      }
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (t: Throwable) {
      FieldPreviewResult(
        fieldName = field.fieldName,
        matched = false,
        errorCode = ExtractionErrorCode.BRIDGE_ERROR,
        errorMessage = t.message ?: "Field preview failed.",
      )
    }
  }
}
