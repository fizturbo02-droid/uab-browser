package com.uab.recorder

import com.uab.core.AppResult
import com.uab.inspector.ElementSelector
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

enum class InteractionType {
  CLICK,
  DOUBLE_CLICK,
  TEXT_ENTRY,
  SELECT,
  CHECKBOX_CHANGE,
  SCROLL,
  NAVIGATION,
  FORM_SUBMIT,
}

enum class RecorderState {
  IDLE,
  RECORDING,
  PAUSED,
}

data class RecordedInteraction(
  val id: String,
  val type: InteractionType,
  val url: String,
  val selector: ElementSelector? = null,
  val inputValue: String? = null,
  val isMaskedValue: Boolean = false,
  val timestampMillis: Long = System.currentTimeMillis(),
)

interface InteractionRecorder {
  val state: StateFlow<RecorderState>
  val recordedEvents: Flow<List<RecordedInteraction>>
  suspend fun startRecording(): AppResult<Unit>
  suspend fun pauseRecording(): AppResult<Unit>
  suspend fun stopRecording(): AppResult<List<RecordedInteraction>>
  suspend fun clear()
}
