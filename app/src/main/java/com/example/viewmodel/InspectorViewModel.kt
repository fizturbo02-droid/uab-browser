package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.uab.browser.BrowserEngine
import com.uab.browser.BrowserTabState
import com.uab.core.AppResult
import com.uab.inspector.DomInspectionCoordinator
import com.uab.inspector.DomInspectionFilter
import com.uab.inspector.DomInspectionResult
import com.uab.inspector.ElementCategory
import com.uab.inspector.ElementSelector
import com.uab.inspector.FormDirtyState
import com.uab.inspector.InspectedElement
import com.uab.inspector.InspectionExecutionStatus
import com.uab.inspector.InspectionLimits
import com.uab.inspector.InspectionMode
import com.uab.inspector.SingleElementQuery
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class InspectorUiState(
  val activeProfile: BrowserProfile? = null,
  val activeTab: BrowserTabState? = null,
  val status: InspectionExecutionStatus = InspectionExecutionStatus.IDLE,
  val lastResult: DomInspectionResult? = null,
  val filteredElements: List<InspectedElement> = emptyList(),
  val selectedElement: InspectedElement? = null,
  val highlightedElementId: String? = null,
  val highlightedSelector: ElementSelector? = null,
  val formDirtyState: FormDirtyState = FormDirtyState(),
  val searchQuery: String = "",
  val selectedCategory: ElementCategory? = null,
  val includeHidden: Boolean = false,
  val includeIframes: Boolean = true,
  val includeShadowDom: Boolean = true,
  val singleQueryInput: String = "",
  val singleQueryIsXPath: Boolean = false,
  val errorMessage: String? = null,
  val statusMessage: String? = null,
) {
  val hasActiveHighlight: Boolean
    get() = highlightedElementId != null || highlightedSelector != null
}

class InspectorViewModel(
  private val inspectorCoordinator: DomInspectionCoordinator,
  private val browserEngine: BrowserEngine,
  private val profileManager: ProfileManager,
) : ViewModel() {

  private data class LocalControlsState(
    val searchQuery: String = "",
    val selectedCategory: ElementCategory? = null,
    val includeHidden: Boolean = false,
    val includeIframes: Boolean = true,
    val includeShadowDom: Boolean = true,
    val selectedElement: InspectedElement? = null,
    val singleQueryInput: String = "",
    val singleQueryIsXPath: Boolean = false,
    val statusMessage: String? = null,
  )

  private val controls = MutableStateFlow(LocalControlsState())

  val uiState: StateFlow<InspectorUiState> =
    combine(
      profileManager.activeProfile,
      browserEngine.activeTab,
      inspectorCoordinator.sessionState,
      inspectorCoordinator.formDirtyState,
      controls,
    ) { activeProfile, activeTab, session, dirtyState, local ->
      val result = session.lastResult
      val filtered = filterElements(
        elements = result?.elements.orEmpty(),
        query = local.searchQuery,
        category = local.selectedCategory,
        includeHidden = local.includeHidden,
      )
      val currentSelection = local.selectedElement?.let { sel ->
        result?.elements?.firstOrNull { it.nodeId == sel.nodeId } ?: sel
      }
      InspectorUiState(
        activeProfile = activeProfile,
        activeTab = activeTab,
        status = session.status,
        lastResult = result,
        filteredElements = filtered,
        selectedElement = currentSelection,
        highlightedElementId = session.highlightedElementId,
        highlightedSelector = session.highlightedSelector,
        formDirtyState = dirtyState,
        searchQuery = local.searchQuery,
        selectedCategory = local.selectedCategory,
        includeHidden = local.includeHidden,
        includeIframes = local.includeIframes,
        includeShadowDom = local.includeShadowDom,
        singleQueryInput = local.singleQueryInput,
        singleQueryIsXPath = local.singleQueryIsXPath,
        errorMessage = session.errorMessage,
        statusMessage = local.statusMessage,
      )
    }.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000L),
      initialValue = InspectorUiState(),
    )

  fun inspectFullPage(forceRefresh: Boolean = false) {
    runPageInspection(mode = InspectionMode.FULL_PAGE, forceRefresh = forceRefresh)
  }

  fun inspectInteractiveOnly(forceRefresh: Boolean = false) {
    runPageInspection(mode = InspectionMode.INTERACTIVE_ONLY, forceRefresh = forceRefresh)
  }

  private fun runPageInspection(mode: InspectionMode, forceRefresh: Boolean) {
    val cfg = controls.value
    controls.value = cfg.copy(statusMessage = null)
    viewModelScope.launch {
      val filter = DomInspectionFilter(
        includeHidden = cfg.includeHidden,
        includeIframes = cfg.includeIframes,
        includeShadowDom = cfg.includeShadowDom,
      )
      when (
        val res = inspectorCoordinator.inspectPage(
          mode = mode,
          filter = filter,
          limits = InspectionLimits(),
          forceRefresh = forceRefresh,
        )
      ) {
        is AppResult.Success -> {
          val r = res.value
          val cacheNote = if (r.fromCache) " (cached snapshot)" else ""
          controls.value = controls.value.copy(
            selectedElement = null,
            statusMessage = "Inspected ${r.elements.size} elements$cacheNote.",
          )
        }
        is AppResult.Failure -> {
          controls.value = controls.value.copy(statusMessage = null)
        }
      }
    }
  }

  fun inspectSingleElementByInput() {
    val raw = controls.value.singleQueryInput.trim()
    if (raw.isBlank()) {
      controls.value = controls.value.copy(statusMessage = "Enter a CSS selector or XPath expression to inspect.")
      return
    }
    val query = if (controls.value.singleQueryIsXPath) {
      SingleElementQuery.ByXPath(raw)
    } else {
      SingleElementQuery.ByCss(raw)
    }
    viewModelScope.launch {
      when (val res = inspectorCoordinator.inspectSingleElement(query)) {
        is AppResult.Success -> {
          controls.value = controls.value.copy(
            selectedElement = res.value,
            statusMessage = "Found <${res.value.tagName}> (${res.value.category.displayName}).",
          )
        }
        is AppResult.Failure -> {
          controls.value = controls.value.copy(statusMessage = res.error.message)
        }
      }
    }
  }

  fun reinspectSelectedElement() {
    val selected = controls.value.selectedElement ?: return
    val query = SingleElementQuery.ByNodeId(selected.nodeId)
    viewModelScope.launch {
      when (val res = inspectorCoordinator.inspectSingleElement(query)) {
        is AppResult.Success -> {
          controls.value = controls.value.copy(
            selectedElement = res.value,
            statusMessage = "Refreshed element <${res.value.tagName}>.",
          )
        }
        is AppResult.Failure -> {
          controls.value = controls.value.copy(statusMessage = res.error.message)
        }
      }
    }
  }

  fun selectElement(element: InspectedElement?) {
    controls.value = controls.value.copy(selectedElement = element)
  }

  fun highlightElement(element: InspectedElement) {
    viewModelScope.launch {
      when (val res = inspectorCoordinator.highlightInspectedElement(element)) {
        is AppResult.Success -> {
          controls.value = controls.value.copy(
            statusMessage = "Highlighted <${element.tagName}> in Browser preview.",
          )
        }
        is AppResult.Failure -> {
          controls.value = controls.value.copy(statusMessage = res.error.message)
        }
      }
    }
  }

  fun highlightSelector(selector: ElementSelector) {
    viewModelScope.launch {
      when (val res = inspectorCoordinator.highlightElement(selector)) {
        is AppResult.Success -> {
          controls.value = controls.value.copy(
            statusMessage = "Highlighted ${selector.type.name} selector in Browser preview.",
          )
        }
        is AppResult.Failure -> {
          controls.value = controls.value.copy(statusMessage = res.error.message)
        }
      }
    }
  }

  fun clearHighlights() {
    viewModelScope.launch {
      inspectorCoordinator.clearHighlights()
      controls.value = controls.value.copy(statusMessage = "Cleared DOM highlight preview.")
    }
  }

  fun refreshFormDirtyState() {
    viewModelScope.launch {
      inspectorCoordinator.refreshActiveFormDirtyState()
    }
  }

  fun onSearchQueryChanged(query: String) {
    controls.value = controls.value.copy(searchQuery = query)
  }

  fun onCategorySelected(category: ElementCategory?) {
    controls.value = controls.value.copy(selectedCategory = category)
  }

  fun toggleIncludeHidden() {
    controls.value = controls.value.copy(includeHidden = !controls.value.includeHidden)
  }

  fun toggleIncludeIframes() {
    controls.value = controls.value.copy(includeIframes = !controls.value.includeIframes)
  }

  fun toggleIncludeShadowDom() {
    controls.value = controls.value.copy(includeShadowDom = !controls.value.includeShadowDom)
  }

  fun onSingleQueryInputChanged(value: String) {
    controls.value = controls.value.copy(singleQueryInput = value)
  }

  fun onSingleQueryModeChanged(isXPath: Boolean) {
    controls.value = controls.value.copy(singleQueryIsXPath = isXPath)
  }

  fun dismissStatusMessage() {
    controls.value = controls.value.copy(statusMessage = null)
  }

  private fun filterElements(
    elements: List<InspectedElement>,
    query: String,
    category: ElementCategory?,
    includeHidden: Boolean,
  ): List<InspectedElement> {
    val q = query.trim().lowercase()
    return elements.filter { el ->
      val visibleOk = includeHidden || el.isVisible
      val catOk = category == null || el.category == category
      val queryOk = q.isBlank() ||
        el.tagName.lowercase().contains(q) ||
        el.textContent.lowercase().contains(q) ||
        (el.accessibleName?.lowercase()?.contains(q) == true) ||
        (el.elementId?.lowercase()?.contains(q) == true) ||
        (el.nameAttribute?.lowercase()?.contains(q) == true) ||
        el.cssSelector.lowercase().contains(q) ||
        el.category.displayName.lowercase().contains(q)
      visibleOk && catOk && queryOk
    }
  }

  class Factory(
    private val inspectorCoordinator: DomInspectionCoordinator,
    private val browserEngine: BrowserEngine,
    private val profileManager: ProfileManager,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return InspectorViewModel(
        inspectorCoordinator = inspectorCoordinator,
        browserEngine = browserEngine,
        profileManager = profileManager,
      ) as T
    }
  }
}
