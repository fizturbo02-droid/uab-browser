package com.uab.automation

import com.uab.core.AppResult
import com.uab.core.UabError
import com.uab.inspector.ElementSelector
import com.uab.inspector.InspectionWebViewPort
import com.uab.visual.CapturedWebViewScreenshot
import com.uab.visual.ViewportMetadata
import com.uab.visual.WebViewScreenshotCapturer
import com.uab.workflow.WorkflowDefinition
import kotlinx.coroutines.flow.StateFlow

sealed interface AutomationAction {
  data class Navigate(val url: String) : AutomationAction
  data class Click(val selector: ElementSelector) : AutomationAction
  data class TypeText(val selector: ElementSelector, val text: String, val maskInLogs: Boolean = false) : AutomationAction
  data class Clear(val selector: ElementSelector) : AutomationAction
  data class SelectOption(val selector: ElementSelector, val value: String) : AutomationAction
  data class SetChecked(val selector: ElementSelector, val checked: Boolean) : AutomationAction
  data class Scroll(val deltaX: Int, val deltaY: Int) : AutomationAction
  data class Wait(val durationMillis: Long) : AutomationAction
  data class ExtractText(val selector: ElementSelector, val variableName: String) : AutomationAction
  data class ExtractAttribute(val selector: ElementSelector, val attributeName: String, val variableName: String) : AutomationAction
  data class SetVariable(val name: String, val value: String) : AutomationAction
  data class CaptureScreenshot(val label: String) : AutomationAction
  data class ExecuteScript(val script: String) : AutomationAction
}

/**
 * Structured outcome of an Android MotionEvent tap attempt against a bound WebView.
 * Note: Android MotionEvent dispatch does NOT by itself guarantee DOM Event.isTrusted == true
 * or browser-trusted transient user activation; post-action DOM verification is required.
 */
data class NativeTapDispatchResult(
  val dispatched: Boolean,
  val downAccepted: Boolean = false,
  val upAccepted: Boolean = false,
  val mechanism: InteractionMechanism = InteractionMechanism.NATIVE_WEBVIEW_MOTION_EVENT,
  val userActivationStatus: UserActivationVerificationStatus = UserActivationVerificationStatus.UNVERIFIED,
  val failureReason: String? = null,
)

/**
 * Controlled execution port bound strictly to a single Android WebView instance,
 * browser profile, and tab. Exposes NO unrestricted @JavascriptInterface bridge.
 */
interface AutomationWebViewPort : InspectionWebViewPort {
  val webViewInstanceId: String
  val isLoading: Boolean
  val supportsNativeTap: Boolean
    get() = false

  /**
   * Dispatches a controlled native touch gesture (ACTION_DOWN + ACTION_UP) inside the
   * bound WebView viewport at normalized coordinates in [0f, 1f] when supported.
   */
  fun dispatchNativeTap(
    normalizedX: Float,
    normalizedY: Float,
    onResult: (Boolean) -> Unit,
  ) {
    onResult(false)
  }

  /**
   * Dispatches a controlled native touch gesture and returns structured Android delivery diagnostics.
   * Does not claim DOM click execution or browser-trusted user activation without DOM verification.
   */
  fun dispatchNativeTapDetailed(
    normalizedX: Float,
    normalizedY: Float,
    onResult: (NativeTapDispatchResult) -> Unit,
  ) {
    dispatchNativeTap(normalizedX, normalizedY) { ok ->
      onResult(
        NativeTapDispatchResult(
          dispatched = ok,
          downAccepted = ok,
          upAccepted = ok,
          mechanism = InteractionMechanism.NATIVE_WEBVIEW_MOTION_EVENT,
          userActivationStatus = UserActivationVerificationStatus.UNVERIFIED,
          failureReason = if (ok) null else "Native tap dispatch returned false or is unsupported.",
        )
      )
    }
  }

  /**
   * Captures the currently visible in-app WebView viewport for on-device OCR inspection and
   * visual target resolution. Never captures external apps or system overlays.
   */
  suspend fun captureVisibleScreenshot(
    maxDimensionPx: Int = WebViewScreenshotCapturer.MAX_CAPTURE_DIMENSION_PX,
  ): AppResult<CapturedWebViewScreenshot> = AppResult.Failure(
    UabError.UnsupportedCapability(
      message = "Visible WebView screenshot capture is not supported by this execution port.",
      capability = "WEBVIEW_SCREENSHOT_CAPTURE",
    ),
  )

  /**
   * Returns current live viewport metadata (dimensions, scroll offsets, URL, navigation generation)
   * used to reject stale OCR results after navigation, scrolling, or layout changes.
   */
  fun getLiveViewportMetadata(): ViewportMetadata? = null

  /**
   * True when this execution port can programmatically navigate its bound WebView to a full
   * http:// or https:// starting website address before executing Step #1.
   */
  val supportsNavigation: Boolean get() = false

  /**
   * Dispatches a controlled navigation to a validated http:// or https:// URL on the bound WebView.
   * Returns true if navigation was accepted and queued.
   */
  fun loadUrl(url: String): Boolean = false
}

interface AutomationPortProvider {
  fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort?
}

interface AutomationLifecycleListener {
  fun onActiveTargetChanged(profileId: String, tabId: String?, url: String?)
  fun onPageStarted(profileId: String, tabId: String, url: String)
  fun onPageFinished(profileId: String, tabId: String, url: String)
  fun onTabDestroyed(profileId: String, tabId: String)
  fun onProfileSwitched(oldProfileId: String, newProfileId: String, newTabId: String?)
}

data class AutomationExecutionConfig(
  val timeoutPolicy: AutomationTimeoutPolicy = AutomationTimeoutPolicy(),
  val retryPolicy: AutomationRetryPolicy = AutomationRetryPolicy(),
  val alternativeSelectorConfidencePolicy: AlternativeSelectorConfidencePolicy = AlternativeSelectorConfidencePolicy(),
  val smartRecognition: SmartRecognitionConfig = SmartRecognitionConfig(),
  val preferNativeTapForClicks: Boolean = true,
  val stopOnUnexpectedNavigation: Boolean = true,
) {
  /** Mandatory safety invariant: automated entry into sensitive fields cannot be disabled via opt-in flags. */
  val blockSensitiveInputs: Boolean get() = true

  /** Mandatory safety invariant: consequential actions always require explicit per-action confirmation. */
  val requireConfirmationForConsequentialActions: Boolean get() = true

  val stepTimeoutMillis: Long get() = timeoutPolicy.standardActionMillis
  val maxRetriesPerStep: Int get() = retryPolicy.maxRetries
  val requireConfirmationForDestructiveActions: Boolean get() = true
}

interface AutomationEngine {
  val executionState: StateFlow<AutomationExecutionState>

  suspend fun validateRecording(
    recordingId: String,
    profileId: String,
    tabId: String?,
  ): RecordingExecutionValidationReport

  suspend fun startRecordingExecution(
    recordingId: String,
    profileId: String,
    tabId: String,
    config: AutomationExecutionConfig = AutomationExecutionConfig(),
  ): AppResult<String>

  suspend fun start(
    workflow: WorkflowDefinition,
    config: AutomationExecutionConfig = AutomationExecutionConfig(),
  ): AppResult<Unit>

  suspend fun pause(): AppResult<Unit>
  suspend fun resume(): AppResult<Unit>
  suspend fun cancel(reason: String = "Cancelled by user."): AppResult<Unit>
  suspend fun stop() {
    cancel("Stopped by user.")
  }

  suspend fun approvePendingConfirmation(): AppResult<Unit>
  suspend fun declinePendingConfirmation(reason: String = "Declined by user."): AppResult<Unit>
  suspend fun selectAmbiguousCandidate(candidateIndex: Int): AppResult<Unit>
  suspend fun selectAmbiguousCandidate(candidateIndex: Int, saveUpdatedTarget: Boolean): AppResult<Unit> =
    selectAmbiguousCandidate(candidateIndex)
  suspend fun retryTargetResolution(): AppResult<Unit> =
    AppResult.Failure(UabError.Validation("Target re-scan is not supported by this execution engine."))
}
