package com.uab.visual

import com.uab.core.AppResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

enum class VisualOverlayGranularity(val displayName: String) {
  LINES("Lines"),
  BLOCKS("Blocks"),
}

data class VisualSelectedRegion(
  val regionId: String,
  val isBlock: Boolean,
  val text: String,
  val confidence: Float,
  val ocrBoundingBox: OcrBoundingBox,
  val normalizedBounds: NormalizedRect,
  val webViewBoundingBox: OcrBoundingBox,
  val tapPoint: VisualScreenPoint,
)

data class VisualInspectionUiState(
  val isCapturing: Boolean = false,
  val snapshot: OcrInspectionSnapshot? = null,
  val overlayGranularity: VisualOverlayGranularity = VisualOverlayGranularity.LINES,
  val selectedRegion: VisualSelectedRegion? = null,
  val lastTestOutcome: VisualTargetResolutionOutcome? = null,
  val statusMessage: String? = null,
  val errorMessage: String? = null,
)

/**
 * Coordinates interactive OCR inspection sessions: captures the visible WebView viewport,
 * runs on-device OCR, handles tap hit-testing on the screenshot preview, validates saved/draft
 * selectors live, and cancels/invalidates snapshots on navigation or lifecycle transitions.
 */
class VisualInspectionCoordinator(
  private val ocrRecognizer: OcrTextRecognizer,
  private val targetResolver: VisualTargetResolver = VisualTargetResolver(),
  private val stalenessGuard: VisualStalenessGuard = VisualStalenessGuard(
    defaultMaxAgeMillis = VisualStalenessGuard.DEFAULT_INSPECTOR_MAX_AGE_MILLIS,
  ),
  private val nowMillis: () -> Long = { System.currentTimeMillis() },
  private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
  @Volatile
  private var screenshotPortProvider: WebViewScreenshotPortProvider? = null

  @Volatile
  private var activeCaptureJob: Job? = null

  private val _state = MutableStateFlow(VisualInspectionUiState())
  val state: StateFlow<VisualInspectionUiState> = _state.asStateFlow()

  fun attachScreenshotPortProvider(provider: WebViewScreenshotPortProvider?) {
    screenshotPortProvider = provider
    if (provider == null) {
      cancelAndInvalidate("Browser WebView detached.")
    }
  }

  fun setOverlayGranularity(granularity: VisualOverlayGranularity) {
    _state.update { it.copy(overlayGranularity = granularity) }
  }

  fun captureAndAnalyze(
    profileId: String,
    tabId: String,
    onCompleted: ((AppResult<OcrInspectionSnapshot>) -> Unit)? = null,
  ) {
    activeCaptureJob?.cancel()
    val provider = screenshotPortProvider
    if (provider == null) {
      val msg = "Browser WebView is not attached. Open a webpage in the Browser tab first."
      _state.update { it.copy(isCapturing = false, errorMessage = msg) }
      onCompleted?.invoke(AppResult.Failure(com.uab.core.UabError.Execution(msg)))
      return
    }
    val port = provider.resolveScreenshotPort(profileId, tabId)
    if (port == null) {
      val msg = "No active WebView found for the selected tab. Open a webpage first."
      _state.update { it.copy(isCapturing = false, errorMessage = msg) }
      onCompleted?.invoke(AppResult.Failure(com.uab.core.UabError.Execution(msg)))
      return
    }

    _state.update {
      it.copy(
        isCapturing = true,
        errorMessage = null,
        statusMessage = "Capturing visible WebView viewport & running on-device OCR…",
      )
    }

    activeCaptureJob = scope.launch {
      try {
        val result = captureAndAnalyzeSuspend(port)
        when (result) {
          is AppResult.Success -> {
            val snap = result.value
            val lineCount = snap.recognition.detectedLineCount
            val blockCount = snap.recognition.detectedBlockCount
            _state.update {
              it.copy(
                isCapturing = false,
                snapshot = snap,
                selectedRegion = null,
                lastTestOutcome = null,
                errorMessage = null,
                statusMessage = "Detected $lineCount lines ($blockCount blocks) in ${snap.recognition.processingTimeMillis}ms.",
              )
            }
          }
          is AppResult.Failure -> {
            _state.update {
              it.copy(
                isCapturing = false,
                errorMessage = result.error.message,
                statusMessage = null,
              )
            }
          }
        }
        onCompleted?.invoke(result)
      } catch (ce: CancellationException) {
        _state.update {
          it.copy(
            isCapturing = false,
            statusMessage = "OCR inspection cancelled.",
          )
        }
        throw ce
      }
    }
  }

  suspend fun captureAndAnalyzeSuspend(
    port: WebViewScreenshotPort,
  ): AppResult<OcrInspectionSnapshot> {
    val screenshotResult = port.captureVisibleScreenshot()
    val screenshot = when (screenshotResult) {
      is AppResult.Success -> screenshotResult.value
      is AppResult.Failure -> return screenshotResult
    }
    val ocrResult = ocrRecognizer.recognize(screenshot)
    val recognition = when (ocrResult) {
      is AppResult.Success -> ocrResult.value
      is AppResult.Failure -> return ocrResult
    }

    // Verify page didn't navigate while ML Kit was running
    val postOcrViewport = port.getLiveViewportMetadata()
    when (
      val freshness = stalenessGuard.validateCaptureMetadata(
        captured = screenshot.metadata,
        liveViewport = postOcrViewport,
        nowMillis = nowMillis(),
      )
    ) {
      is VisualStalenessCheckResult.Stale -> {
        return AppResult.Failure(
          com.uab.core.UabError.Execution("Discarded stale OCR result: ${freshness.reason}"),
        )
      }
      VisualStalenessCheckResult.Fresh -> Unit
    }

    val snapshot = OcrInspectionSnapshot(
      snapshotId = "ocr_${UUID.randomUUID().toString().take(10)}",
      screenshot = screenshot,
      recognition = recognition,
      createdAtMillis = nowMillis(),
    )
    return AppResult.Success(snapshot)
  }

  fun selectRegionAtNormalizedPoint(normalizedX: Float, normalizedY: Float): VisualSelectedRegion? {
    val snap = _state.value.snapshot ?: return null
    if (snap.isStale) {
      _state.update {
        it.copy(errorMessage = "Snapshot is stale (${snap.staleReason ?: "page changed"}). Recapture before selecting.")
      }
      return null
    }
    val hit = VisualCoordinateMapper.hitTestRegions(
      normalizedX = normalizedX,
      normalizedY = normalizedY,
      lines = snap.recognition.lines,
      blocks = snap.recognition.blocks,
    ) ?: return null

    val selected = when (hit) {
      is VisualHitTestResult.LineHit -> toSelectedRegion(hit.line, snap.metadata)
      is VisualHitTestResult.BlockHit -> toSelectedRegion(hit.block, snap.metadata)
    }
    _state.update {
      it.copy(
        selectedRegion = selected,
        errorMessage = null,
        statusMessage = "Selected '${VisualSafetyClassifier.sanitizeForDiagnosticLog(selected.text)}' (${(selected.confidence * 100).toInt()}% confidence).",
      )
    }
    return selected
  }

  fun selectLineById(lineId: String): VisualSelectedRegion? {
    val snap = _state.value.snapshot ?: return null
    val line = snap.recognition.lines.firstOrNull { it.id == lineId } ?: return null
    val selected = toSelectedRegion(line, snap.metadata)
    _state.update { it.copy(selectedRegion = selected, errorMessage = null) }
    return selected
  }

  fun selectBlockById(blockId: String): VisualSelectedRegion? {
    val snap = _state.value.snapshot ?: return null
    val block = snap.recognition.blocks.firstOrNull { it.id == blockId } ?: return null
    val selected = toSelectedRegion(block, snap.metadata)
    _state.update { it.copy(selectedRegion = selected, errorMessage = null) }
    return selected
  }

  fun testSelectorAgainstCurrentSnapshot(
    selector: VisualSelectorDefinition,
    profileId: String,
    tabId: String,
  ): VisualTargetResolutionOutcome {
    val snap = _state.value.snapshot
      ?: return VisualTargetResolutionOutcome.NotFound("Capture a screenshot first to test this visual selector.")
    val liveVp = screenshotPortProvider?.resolveScreenshotPort(profileId, tabId)?.getLiveViewportMetadata()
    val outcome = targetResolver.resolve(
      selector = selector,
      snapshot = snap,
      liveViewport = liveVp,
      nowMillis = nowMillis(),
      maxSnapshotAgeMillis = VisualStalenessGuard.DEFAULT_INSPECTOR_MAX_AGE_MILLIS,
    )
    _state.update { it.copy(lastTestOutcome = outcome) }
    return outcome
  }

  fun buildDraftSelectorFromSelection(
    profileId: String,
    selection: VisualSelectedRegion? = _state.value.selectedRegion,
  ): VisualSelectorDefinition? {
    val snap = _state.value.snapshot ?: return null
    val region = selection ?: return null
    val domain = VisualStalenessGuard.extractHost(snap.viewport.pageUrl)
    val suggestedName = region.text.trim().replace(Regex("\\s+"), " ").take(32).ifBlank { "Visual Target" }
    return VisualSelectorDefinition(
      id = "",
      name = "Visual: $suggestedName",
      description = "OCR visual selector captured on ${domain.ifBlank { "active page" }}",
      profileId = profileId,
      targetDomain = domain,
      pageUrlPattern = snap.viewport.pageUrl,
      expectedText = region.text.trim(),
      matchMode = VisualTextMatchMode.CONTAINS_IGNORE_CASE,
      minConfidence = VisualSelectorDefinition.DEFAULT_MIN_CONFIDENCE,
      boundingBox = region.ocrBoundingBox,
      normalizedRegion = region.normalizedBounds,
      viewportMetadata = snap.viewport,
      anchorText = null,
      preferDomFirst = true,
      fallbackDomSelector = null,
      screenshotContentHash = snap.metadata.contentHash,
      createdAtMillis = nowMillis(),
      updatedAtMillis = nowMillis(),
    )
  }

  /**
   * Called whenever navigation starts/finishes, tab changes, or WebView lifecycle resets.
   * Cancels any in-flight OCR job and marks any held snapshot stale so stale coordinates can never be used.
   */
  fun onPageNavigatedOrTabChanged(reason: String) {
    activeCaptureJob?.cancel()
    activeCaptureJob = null
    _state.update { current ->
      val updatedSnapshot = current.snapshot?.copy(
        isStale = true,
        staleReason = reason,
      )
      current.copy(
        isCapturing = false,
        snapshot = updatedSnapshot,
        lastTestOutcome = null,
        statusMessage = if (updatedSnapshot != null) "Snapshot invalidated: $reason" else current.statusMessage,
      )
    }
  }

  fun cancelAndInvalidate(reason: String) {
    onPageNavigatedOrTabChanged(reason)
  }

  fun clearSnapshot() {
    activeCaptureJob?.cancel()
    activeCaptureJob = null
    _state.update { VisualInspectionUiState(overlayGranularity = it.overlayGranularity) }
  }

  private fun toSelectedRegion(
    line: OcrTextLine,
    metadata: ScreenshotCaptureMetadata,
  ): VisualSelectedRegion = VisualSelectedRegion(
    regionId = line.id,
    isBlock = false,
    text = line.text,
    confidence = line.confidence,
    ocrBoundingBox = line.boundingBox,
    normalizedBounds = line.normalizedBounds,
    webViewBoundingBox = VisualCoordinateMapper.ocrToWebViewPx(line.boundingBox, metadata),
    tapPoint = VisualCoordinateMapper.computeTapPoint(line.boundingBox, metadata),
  )

  private fun toSelectedRegion(
    block: OcrTextBlock,
    metadata: ScreenshotCaptureMetadata,
  ): VisualSelectedRegion = VisualSelectedRegion(
    regionId = block.id,
    isBlock = true,
    text = block.text,
    confidence = block.confidence,
    ocrBoundingBox = block.boundingBox,
    normalizedBounds = block.normalizedBounds,
    webViewBoundingBox = VisualCoordinateMapper.ocrToWebViewPx(block.boundingBox, metadata),
    tapPoint = VisualCoordinateMapper.computeTapPoint(block.boundingBox, metadata),
  )
}
