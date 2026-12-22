package com.uab.inspector

import com.uab.core.AppResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface DomInspector {
  val inspectedTree: Flow<List<InspectedElement>>
  val sessionState: StateFlow<InspectorSessionState>
  val formDirtyState: StateFlow<FormDirtyState>

  suspend fun inspectCurrentPage(filter: DomInspectionFilter = DomInspectionFilter()): AppResult<List<InspectedElement>>

  suspend fun inspectPage(
    mode: InspectionMode = InspectionMode.FULL_PAGE,
    filter: DomInspectionFilter = DomInspectionFilter(),
    limits: InspectionLimits = InspectionLimits(),
    forceRefresh: Boolean = false,
  ): AppResult<DomInspectionResult>

  suspend fun inspectSingleElement(
    query: SingleElementQuery,
    limits: InspectionLimits = InspectionLimits(),
  ): AppResult<InspectedElement>

  suspend fun inspectElementAtNormalizedPoint(
    normalizedX: Float,
    normalizedY: Float,
    limits: InspectionLimits = InspectionLimits(),
  ): AppResult<ElementSelectionResolution>

  suspend fun inspectRelativeElement(
    nodeId: String,
    direction: RelativeNodeDirection,
    childIndex: Int = 0,
    limits: InspectionLimits = InspectionLimits(),
  ): AppResult<ElementSelectionResolution>

  suspend fun probeSelectors(
    selectors: List<ElementSelector>,
    frameId: String? = null,
    framePath: List<String> = listOf("main"),
    timeoutMillis: Long = 4_000L,
  ): AppResult<List<SelectorProbeEntry>>

  suspend fun highlightElement(selector: ElementSelector): AppResult<Unit>
  suspend fun highlightInspectedElement(element: InspectedElement): AppResult<Unit>
  suspend fun clearHighlights()
}
