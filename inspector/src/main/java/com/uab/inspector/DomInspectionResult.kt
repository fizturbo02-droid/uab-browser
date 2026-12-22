package com.uab.inspector

data class DomInspectionStats(
  val totalScannedNodes: Int,
  val returnedElementCount: Int,
  val interactiveElementCount: Int,
  val formsCount: Int,
  val imagesCount: Int,
  val iframeCount: Int,
  val accessibleIframeCount: Int,
  val crossOriginIframeCount: Int,
  val shadowDomHostCount: Int,
  val isPartial: Boolean,
  val partialReason: String? = null,
)

data class DomInspectionResult(
  val sessionId: String,
  val requestId: String,
  val mode: InspectionMode,
  val pageState: DomPageState,
  val stats: DomInspectionStats,
  val elements: List<InspectedElement>,
  val frames: List<DomFrameInfo>,
  val warnings: List<String>,
  val fromCache: Boolean = false,
)

enum class InspectionExecutionStatus {
  IDLE,
  INSPECTING,
  SUCCESS,
  PARTIAL,
  ERROR,
}

data class InspectorSessionState(
  val sessionKey: InspectionSessionKey? = null,
  val status: InspectionExecutionStatus = InspectionExecutionStatus.IDLE,
  val lastResult: DomInspectionResult? = null,
  val highlightedElementId: String? = null,
  val highlightedSelector: ElementSelector? = null,
  val formDirtyState: FormDirtyState = FormDirtyState(),
  val errorMessage: String? = null,
)
