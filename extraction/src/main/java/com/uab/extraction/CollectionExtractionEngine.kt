package com.uab.extraction

import com.uab.core.AppResult
import com.uab.inspector.InspectionWebViewPort
import com.uab.inspector.JavaScriptInspectionBridge
import kotlinx.coroutines.CancellationException

/**
 * Executes repeated collection extraction on the currently loaded page only.
 * Enforces configured maxRecords caps, handles partial failures, and never triggers
 * automatic pagination clicks or page navigation.
 */
class CollectionExtractionEngine(
  private val jsBridge: JavaScriptInspectionBridge,
) {
  suspend fun extractCollection(
    definition: ExtractionDefinition,
    port: InspectionWebViewPort,
    profileId: String,
    tabId: String,
    executionId: String? = null,
    config: ExtractionExecutionConfig = ExtractionExecutionConfig(),
  ): ExtractionRunResult {
    val startMs = System.currentTimeMillis()
    val startUrl = port.currentUrl

    val script = ExtractionScriptProvider.buildCollectionExtractionScript(
      definition = definition,
      includeHidden = config.includeHiddenElements,
      maxRecordsCap = config.maxRecordsCap,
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
          val code = classifyBridgeError(errMsg)
          ExtractionResultParser.failedRun(
            executionId = executionId,
            definition = definition,
            profileId = profileId,
            tabId = tabId,
            pageUrl = startUrl,
            durationMillis = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
            code = code,
            message = errMsg,
          )
        }
        is AppResult.Success -> {
          ExtractionResultParser.parseCollectionRun(
            rawJsOutput = evalResult.value,
            definition = definition,
            profileId = profileId,
            tabId = tabId,
            fallbackPageUrl = startUrl,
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
        pageUrl = startUrl,
        durationMillis = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
        code = ExtractionErrorCode.BRIDGE_ERROR,
        message = t.message ?: "Unexpected error during collection extraction.",
      )
    }
  }

  internal companion object {
    fun classifyBridgeError(message: String): ExtractionErrorCode {
      val lower = message.lowercase()
      return when {
        lower.contains("timeout") || lower.contains("timed out") -> ExtractionErrorCode.TIMEOUT
        lower.contains("destroy") -> ExtractionErrorCode.WEBVIEW_DESTROYED
        lower.contains("profile") -> ExtractionErrorCode.PROFILE_MISMATCH
        lower.contains("navigat") || lower.contains("stale") -> ExtractionErrorCode.NAVIGATION_CHANGED
        else -> ExtractionErrorCode.BRIDGE_ERROR
      }
    }
  }
}
