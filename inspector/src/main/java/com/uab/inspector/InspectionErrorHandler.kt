package com.uab.inspector

import com.uab.core.UabError

sealed class InspectionFailureReason(val defaultMessage: String) {
  data object NoActiveWebView : InspectionFailureReason(
    "No active web page is attached for inspection. Open a webpage in the Browser tab first."
  )
  data object InternalHomePage : InspectionFailureReason(
    "Start Page is an internal native screen. Navigate to a website to inspect its DOM."
  )
  data object JavaScriptDisabled : InspectionFailureReason(
    "JavaScript is disabled in Browser Settings. Enable JavaScript to run DOM inspection."
  )
  data class Timeout(val timeoutMillis: Long) : InspectionFailureReason(
    "DOM inspection timed out after ${timeoutMillis}ms on a complex or busy page."
  )
  data object StaleNavigation : InspectionFailureReason(
    "Inspection was invalidated because the page navigated before results completed."
  )
  data object ProfileSwitched : InspectionFailureReason(
    "Inspection was invalidated because the active browser profile changed."
  )
  data object WebViewDestroyed : InspectionFailureReason(
    "Inspection cancelled because the target WebView tab was closed or destroyed."
  )
  data class MalformedPayload(val detail: String) : InspectionFailureReason(
    "Failed to parse DOM inspection payload: $detail"
  )
  data class ScriptError(val detail: String) : InspectionFailureReason(
    "Webpage inspection error: $detail"
  )
}

object InspectionErrorHandler {
  fun toUabError(reason: InspectionFailureReason, retryable: Boolean = true): UabError =
    when (reason) {
      is InspectionFailureReason.NoActiveWebView,
      is InspectionFailureReason.InternalHomePage,
      -> UabError.Validation(reason.defaultMessage)

      is InspectionFailureReason.JavaScriptDisabled,
      -> UabError.UnsupportedCapability(reason.defaultMessage, capability = "JAVASCRIPT")

      is InspectionFailureReason.Timeout,
      is InspectionFailureReason.StaleNavigation,
      is InspectionFailureReason.ProfileSwitched,
      is InspectionFailureReason.WebViewDestroyed,
      is InspectionFailureReason.MalformedPayload,
      is InspectionFailureReason.ScriptError,
      -> UabError.Execution(reason.defaultMessage, retryable = retryable)
    }

  fun fromThrowable(throwable: Throwable): UabError {
    val sanitized = sanitizeErrorText(throwable.message ?: throwable.javaClass.simpleName)
    return UabError.Execution("DOM inspection failed: $sanitized", retryable = true)
  }

  /**
   * Strips overly long or potentially sensitive tokens from error details before surfacing to UI.
   */
  fun sanitizeErrorText(raw: String): String {
    val clipped = raw.replace(Regex("[\r\n]+"), " ").trim().take(200)
    return if (clipped.isBlank()) "Unknown inspection error" else clipped
  }
}
