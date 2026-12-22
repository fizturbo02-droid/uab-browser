package com.uab.profiles

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

enum class SwitchGuardState {
  IDLE,
  BROWSER_ACTION_ACTIVE,
  AUTOMATION_RUNNING,
  PAUSING,
}

data class SwitchPrecheckResult(
  val allowedImmediately: Boolean,
  val requiresUserConfirmation: Boolean,
  val blockedByAutomation: Boolean,
  val reason: String? = null,
)

/**
 * Safety boundary preventing profile switching from corrupting active browser operations
 * or future Milestone 5+ Automation Engine runs.
 */
interface ProfileSwitchGuard {
  val guardState: StateFlow<SwitchGuardState>

  fun isActionRunning(): Boolean
  fun isAutomationRunning(): Boolean
  fun isRecordingActive(): Boolean
  fun activeOperationReason(): String?
  fun hasUnsavedFormChanges(): Boolean
  fun setPageFormDirty(dirty: Boolean)

  fun registerActiveBrowserAction(reason: String)
  fun clearActiveBrowserAction()

  fun registerActiveAutomationAction(reason: String, onPauseRequested: (() -> Unit)? = null)
  fun clearActiveAutomationAction()

  fun registerActiveRecording(reason: String)
  fun clearActiveRecording()

  fun evaluateSwitchPrecheck(isActiveTabLoading: Boolean): SwitchPrecheckResult
  suspend fun requestSafeSwitchPause(timeoutMillis: Long = 2_000L): Boolean
}

class DefaultProfileSwitchGuard : ProfileSwitchGuard {
  private val _guardState = MutableStateFlow(SwitchGuardState.IDLE)
  override val guardState: StateFlow<SwitchGuardState> = _guardState.asStateFlow()

  @Volatile
  private var browserActionReason: String? = null

  @Volatile
  private var automationReason: String? = null

  @Volatile
  private var automationPauseCallback: (() -> Unit)? = null

  @Volatile
  private var recordingReason: String? = null

  @Volatile
  private var formDirty: Boolean = false

  override fun isActionRunning(): Boolean =
    browserActionReason != null || automationReason != null

  override fun isAutomationRunning(): Boolean = automationReason != null

  override fun isRecordingActive(): Boolean = recordingReason != null

  override fun activeOperationReason(): String? =
    automationReason ?: recordingReason ?: browserActionReason

  override fun hasUnsavedFormChanges(): Boolean = formDirty

  override fun setPageFormDirty(dirty: Boolean) {
    formDirty = dirty
  }

  override fun registerActiveBrowserAction(reason: String) {
    browserActionReason = reason
    syncState()
  }

  override fun clearActiveBrowserAction() {
    browserActionReason = null
    syncState()
  }

  override fun registerActiveAutomationAction(reason: String, onPauseRequested: (() -> Unit)?) {
    automationReason = reason
    automationPauseCallback = onPauseRequested
    syncState()
  }

  override fun clearActiveAutomationAction() {
    automationReason = null
    automationPauseCallback = null
    syncState()
  }

  override fun registerActiveRecording(reason: String) {
    recordingReason = reason
    syncState()
  }

  override fun clearActiveRecording() {
    recordingReason = null
    syncState()
  }

  override fun evaluateSwitchPrecheck(isActiveTabLoading: Boolean): SwitchPrecheckResult {
    // Universal automations and continuous multi-profile recordings switch profiles freely.
    if (automationReason != null || recordingReason != null) {
      return SwitchPrecheckResult(
        allowedImmediately = true,
        requiresUserConfirmation = false,
        blockedByAutomation = false,
      )
    }
    val actionReason = browserActionReason
    if (actionReason != null || isActiveTabLoading || formDirty) {
      val reason = when {
        actionReason != null -> actionReason
        formDirty -> "Active page may contain unsaved form changes."
        else -> "A web page is currently loading."
      }
      return SwitchPrecheckResult(
        allowedImmediately = false,
        requiresUserConfirmation = true,
        blockedByAutomation = false,
        reason = reason,
      )
    }
    return SwitchPrecheckResult(
      allowedImmediately = true,
      requiresUserConfirmation = false,
      blockedByAutomation = false,
    )
  }

  override suspend fun requestSafeSwitchPause(timeoutMillis: Long): Boolean {
    if (automationReason == null && browserActionReason == null) {
      return true
    }
    if (automationReason != null) {
      val callback = automationPauseCallback ?: return false
      _guardState.value = SwitchGuardState.PAUSING
      callback.invoke()
      val cleared = withTimeoutOrNull(timeoutMillis) {
        while (automationReason != null) {
          delay(50L)
        }
        true
      } ?: false
      syncState()
      return cleared
    }
    return true
  }

  private fun syncState() {
    _guardState.value = when {
      automationReason != null -> SwitchGuardState.AUTOMATION_RUNNING
      browserActionReason != null -> SwitchGuardState.BROWSER_ACTION_ACTIVE
      else -> SwitchGuardState.IDLE
    }
  }
}
