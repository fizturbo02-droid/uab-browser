package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.uab.browser.BrowserEngine
import com.uab.browser.BrowserTabState
import com.uab.core.AppResult
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileManager
import com.uab.visual.NormalizedRect
import com.uab.visual.OcrBoundingBox
import com.uab.visual.OcrInspectionSnapshot
import com.uab.visual.ViewportMetadata
import com.uab.visual.VisualInspectionCoordinator
import com.uab.visual.VisualOverlayGranularity
import com.uab.visual.VisualSelectedRegion
import com.uab.visual.VisualSelectorDefinition
import com.uab.visual.VisualSelectorRepository
import com.uab.visual.VisualStalenessGuard
import com.uab.visual.VisualTargetResolutionOutcome
import com.uab.visual.VisualTextMatchMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VisualSelectorEditorDraft(
  val editingId: String = "",
  val name: String = "",
  val expectedText: String = "",
  val matchMode: VisualTextMatchMode = VisualTextMatchMode.CONTAINS_IGNORE_CASE,
  val minConfidence: Float = VisualSelectorDefinition.DEFAULT_MIN_CONFIDENCE,
  val anchorText: String = "",
  val preferDomFirst: Boolean = true,
  val fallbackDomSelector: String = "",
  val targetDomain: String = "",
  val pageUrlPattern: String = "",
  val boundingBox: OcrBoundingBox = OcrBoundingBox(0, 0, 0, 0),
  val normalizedRegion: NormalizedRect = NormalizedRect(0f, 0f, 0f, 0f),
  val viewportMetadata: ViewportMetadata = ViewportMetadata(0, 0),
  val screenshotContentHash: String = "",
)

data class VisualInspectorUiState(
  val activeProfile: BrowserProfile? = null,
  val activeTab: BrowserTabState? = null,
  val isCapturing: Boolean = false,
  val snapshot: OcrInspectionSnapshot? = null,
  val overlayGranularity: VisualOverlayGranularity = VisualOverlayGranularity.LINES,
  val selectedRegion: VisualSelectedRegion? = null,
  val editorDraft: VisualSelectorEditorDraft? = null,
  val lastTestOutcome: VisualTargetResolutionOutcome? = null,
  val savedSelectors: List<VisualSelectorDefinition> = emptyList(),
  val statusMessage: String? = null,
  val errorMessage: String? = null,
)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VisualInspectorViewModel(
  private val coordinator: VisualInspectionCoordinator,
  private val selectorRepository: VisualSelectorRepository,
  private val browserEngine: BrowserEngine,
  private val profileManager: ProfileManager,
) : ViewModel() {

  private data class EditorLocalState(
    val draft: VisualSelectorEditorDraft? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
  )

  private val editorLocal = MutableStateFlow(EditorLocalState())

  private val savedSelectorsFlow = selectorRepository.observeAllSelectors()

  val uiState: StateFlow<VisualInspectorUiState> =
    combine(
      profileManager.activeProfile,
      browserEngine.activeTab,
      coordinator.state,
      savedSelectorsFlow,
      editorLocal,
    ) { profile, tab, coordState, saved, local ->
      VisualInspectorUiState(
        activeProfile = profile,
        activeTab = tab,
        isCapturing = coordState.isCapturing,
        snapshot = coordState.snapshot,
        overlayGranularity = coordState.overlayGranularity,
        selectedRegion = coordState.selectedRegion,
        editorDraft = local.draft,
        lastTestOutcome = coordState.lastTestOutcome,
        savedSelectors = saved,
        statusMessage = local.statusMessage ?: coordState.statusMessage,
        errorMessage = local.errorMessage ?: coordState.errorMessage,
      )
    }.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000L),
      initialValue = VisualInspectorUiState(),
    )

  fun captureAndAnalyze() {
    val profileId = uiState.value.activeProfile?.id
    val tabId = uiState.value.activeTab?.id
    if (profileId.isNullOrBlank() || tabId.isNullOrBlank()) {
      editorLocal.update {
        it.copy(errorMessage = "Open a webpage in the Browser tab before running OCR capture.")
      }
      return
    }
    editorLocal.update { it.copy(errorMessage = null, statusMessage = null) }
    coordinator.captureAndAnalyze(profileId = profileId, tabId = tabId)
  }

  fun clearSnapshot() {
    coordinator.clearSnapshot()
    editorLocal.update { it.copy(draft = null, statusMessage = "Cleared OCR snapshot.", errorMessage = null) }
  }

  fun setOverlayGranularity(granularity: VisualOverlayGranularity) {
    coordinator.setOverlayGranularity(granularity)
  }

  fun onTapScreenshot(normalizedX: Float, normalizedY: Float) {
    val hit = coordinator.selectRegionAtNormalizedPoint(normalizedX, normalizedY)
    if (hit != null) {
      openEditorFromSelection(hit)
    }
  }

  fun selectLine(lineId: String) {
    val hit = coordinator.selectLineById(lineId)
    if (hit != null) {
      openEditorFromSelection(hit)
    }
  }

  fun selectBlock(blockId: String) {
    val hit = coordinator.selectBlockById(blockId)
    if (hit != null) {
      openEditorFromSelection(hit)
    }
  }

  private fun openEditorFromSelection(region: VisualSelectedRegion) {
    val profileId = uiState.value.activeProfile?.id ?: return
    val draftModel = coordinator.buildDraftSelectorFromSelection(profileId, region) ?: return
    editorLocal.update {
      it.copy(
        draft = VisualSelectorEditorDraft(
          editingId = "",
          name = draftModel.name,
          expectedText = draftModel.expectedText,
          matchMode = draftModel.matchMode,
          minConfidence = draftModel.minConfidence,
          anchorText = draftModel.anchorText.orEmpty(),
          preferDomFirst = draftModel.preferDomFirst,
          fallbackDomSelector = draftModel.fallbackDomSelector.orEmpty(),
          targetDomain = draftModel.targetDomain,
          pageUrlPattern = draftModel.pageUrlPattern,
          boundingBox = draftModel.boundingBox,
          normalizedRegion = draftModel.normalizedRegion,
          viewportMetadata = draftModel.viewportMetadata,
          screenshotContentHash = draftModel.screenshotContentHash,
        ),
        errorMessage = null,
      )
    }
  }

  fun editSavedSelector(selector: VisualSelectorDefinition) {
    editorLocal.update {
      it.copy(
        draft = VisualSelectorEditorDraft(
          editingId = selector.id,
          name = selector.name,
          expectedText = selector.expectedText,
          matchMode = selector.matchMode,
          minConfidence = selector.minConfidence,
          anchorText = selector.anchorText.orEmpty(),
          preferDomFirst = selector.preferDomFirst,
          fallbackDomSelector = selector.fallbackDomSelector.orEmpty(),
          targetDomain = selector.targetDomain,
          pageUrlPattern = selector.pageUrlPattern,
          boundingBox = selector.boundingBox,
          normalizedRegion = selector.normalizedRegion,
          viewportMetadata = selector.viewportMetadata,
          screenshotContentHash = selector.screenshotContentHash,
        ),
        errorMessage = null,
        statusMessage = "Editing visual selector '${selector.name}'.",
      )
    }
  }

  fun updateDraft(transform: (VisualSelectorEditorDraft) -> VisualSelectorEditorDraft) {
    editorLocal.update { state ->
      val current = state.draft ?: return@update state
      state.copy(draft = transform(current), errorMessage = null)
    }
  }

  fun closeEditor() {
    editorLocal.update { it.copy(draft = null) }
  }

  fun testCurrentDraft() {
    val draft = editorLocal.value.draft ?: return
    val profileId = uiState.value.activeProfile?.id ?: return
    val tabId = uiState.value.activeTab?.id ?: ""
    val definition = draftToDefinition(draft, profileId)
    val outcome = coordinator.testSelectorAgainstCurrentSnapshot(definition, profileId, tabId)
    editorLocal.update {
      it.copy(
        statusMessage = summarizeOutcome(outcome),
        errorMessage = null,
      )
    }
  }

  fun testSavedSelector(selector: VisualSelectorDefinition) {
    val profileId = uiState.value.activeProfile?.id ?: selector.profileId
    val tabId = uiState.value.activeTab?.id ?: ""
    val outcome = coordinator.testSelectorAgainstCurrentSnapshot(selector, profileId, tabId)
    editorLocal.update {
      it.copy(
        statusMessage = "[${selector.name}] ${summarizeOutcome(outcome)}",
        errorMessage = null,
      )
    }
  }

  fun saveCurrentDraft() {
    val draft = editorLocal.value.draft ?: return
    val profileId = uiState.value.activeProfile?.id
    if (profileId.isNullOrBlank()) {
      editorLocal.update { it.copy(errorMessage = "No active profile to save visual selector.") }
      return
    }
    val definition = draftToDefinition(draft, profileId)
    viewModelScope.launch {
      when (val res = selectorRepository.saveSelector(definition)) {
        is AppResult.Success -> {
          editorLocal.update {
            it.copy(
              draft = draft.copy(editingId = res.value.id),
              statusMessage = "Saved visual selector '${res.value.name}' (${(res.value.minConfidence * 100).toInt()}% min confidence).",
              errorMessage = null,
            )
          }
        }
        is AppResult.Failure -> {
          editorLocal.update {
            it.copy(errorMessage = res.error.message, statusMessage = null)
          }
        }
      }
    }
  }

  fun deleteSavedSelector(selectorId: String) {
    viewModelScope.launch {
      when (val res = selectorRepository.deleteSelector(selectorId)) {
        is AppResult.Success -> {
          editorLocal.update { state ->
            val clearDraft = if (state.draft?.editingId == selectorId) null else state.draft
            state.copy(
              draft = clearDraft,
              statusMessage = "Deleted visual selector.",
              errorMessage = null,
            )
          }
        }
        is AppResult.Failure -> {
          editorLocal.update { it.copy(errorMessage = res.error.message) }
        }
      }
    }
  }

  fun dismissBanner() {
    editorLocal.update { it.copy(statusMessage = null, errorMessage = null) }
  }

  private fun draftToDefinition(
    draft: VisualSelectorEditorDraft,
    profileId: String,
  ): VisualSelectorDefinition {
    val effectiveDomain = draft.targetDomain.trim().ifBlank {
      VisualStalenessGuard.extractHost(draft.pageUrlPattern)
    }
    return VisualSelectorDefinition(
      id = draft.editingId,
      name = draft.name.trim(),
      profileId = profileId,
      targetDomain = effectiveDomain,
      pageUrlPattern = draft.pageUrlPattern.trim(),
      expectedText = draft.expectedText.trim(),
      matchMode = draft.matchMode,
      minConfidence = draft.minConfidence.coerceIn(
        VisualSelectorDefinition.MIN_ALLOWED_CONFIDENCE,
        VisualSelectorDefinition.MAX_ALLOWED_CONFIDENCE,
      ),
      boundingBox = draft.boundingBox,
      normalizedRegion = draft.normalizedRegion,
      viewportMetadata = draft.viewportMetadata,
      anchorText = draft.anchorText.trim().takeIf { it.isNotBlank() },
      preferDomFirst = draft.preferDomFirst,
      fallbackDomSelector = draft.fallbackDomSelector.trim().takeIf { it.isNotBlank() },
      screenshotContentHash = draft.screenshotContentHash,
    )
  }

  private fun summarizeOutcome(outcome: VisualTargetResolutionOutcome): String = when (outcome) {
    is VisualTargetResolutionOutcome.Resolved -> "PASS: ${outcome.diagnosticSummary}"
    is VisualTargetResolutionOutcome.LowConfidence -> "LOW CONFIDENCE (confirmation required): ${outcome.reason}"
    is VisualTargetResolutionOutcome.Ambiguous -> "AMBIGUOUS (${outcome.candidates.size} matches): ${outcome.reason}"
    is VisualTargetResolutionOutcome.StaleScreenshot -> "STALE SNAPSHOT: ${outcome.reason}"
    is VisualTargetResolutionOutcome.PageChangedUnexpectedly -> "DOMAIN MISMATCH: ${outcome.reason}"
    is VisualTargetResolutionOutcome.SensitiveOrBlockedTarget -> "BLOCKED: ${outcome.reason}"
    is VisualTargetResolutionOutcome.NotFound -> "NOT FOUND: ${outcome.reason}"
  }

  class Factory(
    private val coordinator: VisualInspectionCoordinator,
    private val selectorRepository: VisualSelectorRepository,
    private val browserEngine: BrowserEngine,
    private val profileManager: ProfileManager,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return VisualInspectorViewModel(
        coordinator = coordinator,
        selectorRepository = selectorRepository,
        browserEngine = browserEngine,
        profileManager = profileManager,
      ) as T
    }
  }
}
