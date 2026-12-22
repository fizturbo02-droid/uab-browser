package com.uab.extraction

import com.uab.core.AppResult
import com.uab.inspector.ElementSelector

enum class ExtractionType {
  TEXT,
  INPUT_VALUE,
  ATTRIBUTE,
  LINKS,
  IMAGES,
  TABLE,
  REPEATED_ELEMENTS,
  PAGE_TITLE,
  PAGE_URL,
}

data class ExtractionRequest(
  val type: ExtractionType,
  val selector: ElementSelector? = null,
  val attributeName: String? = null,
  val outputVariableName: String? = null,
)

data class ExtractionResult(
  val type: ExtractionType,
  val rawValues: List<String>,
  val structuredJson: String,
)

interface ExtractionEngine {
  suspend fun extract(request: ExtractionRequest): AppResult<ExtractionResult>
}
