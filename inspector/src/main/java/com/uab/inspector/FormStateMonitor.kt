package com.uab.inspector

import com.uab.core.AppResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Monitors real webpage form dirty state per (profileId, tabId) session via
 * JavaScriptInspectionBridge without ever reading or storing password values.
 *
 * Bridges active dirty-form state into ProfileSwitchGuard through [onActiveFormDirtyChanged].
 */
class FormStateMonitor(
  private val bridge: JavaScriptInspectionBridge,
  private val onActiveFormDirtyChanged: ((Boolean) -> Unit)? = null,
) {
  private val statesBySession = ConcurrentHashMap<InspectionSessionKey, FormDirtyState>()

  @Volatile
  private var activeKey: InspectionSessionKey? = null

  private val _activeFormDirtyState = MutableStateFlow(FormDirtyState())
  val activeFormDirtyState: StateFlow<FormDirtyState> = _activeFormDirtyState.asStateFlow()

  fun setActiveSession(key: InspectionSessionKey?) {
    activeKey = key
    val state = key?.let { statesBySession[it] } ?: FormDirtyState(
      profileId = key?.profileId.orEmpty(),
      tabId = key?.tabId.orEmpty(),
    )
    publishActive(state)
  }

  fun getDirtyState(profileId: String, tabId: String): FormDirtyState =
    statesBySession[InspectionSessionKey(profileId, tabId)]
      ?: FormDirtyState(profileId = profileId, tabId = tabId)

  suspend fun installMonitor(port: InspectionWebViewPort): Boolean {
    if (port.isDestroyed || !port.isJavaScriptEnabled) return false
    val result = bridge.evaluateScript(
      port = port,
      script = DomScriptProvider.buildInstallFormMonitorScript(),
      expectedProfileId = port.profileId,
      expectedTabId = port.tabId,
      timeoutMillis = 3_000L,
    )
    return result is AppResult.Success
  }

  suspend fun refreshDirtyState(port: InspectionWebViewPort): FormDirtyState {
    val key = InspectionSessionKey(port.profileId, port.tabId)
    if (port.isDestroyed || !port.isJavaScriptEnabled) {
      val clean = FormDirtyState(profileId = port.profileId, tabId = port.tabId, url = port.currentUrl, isDirty = false)
      updateSessionState(key, clean)
      return clean
    }

    val evalResult = bridge.evaluateScript(
      port = port,
      script = DomScriptProvider.buildReadFormDirtyStateScript(),
      expectedProfileId = port.profileId,
      expectedTabId = port.tabId,
      timeoutMillis = 2_500L,
    )

    if (evalResult is AppResult.Success) {
      val parsed = DomElementParser.parseFormDirtyState(
        rawEvalOutput = evalResult.value,
        profileId = port.profileId,
        tabId = port.tabId,
        url = port.currentUrl,
      )
      if (parsed != null) {
        updateSessionState(key, parsed)
        return parsed
      }
    }
    return getDirtyState(port.profileId, port.tabId)
  }

  fun resetForNavigation(profileId: String, tabId: String, newUrl: String = "") {
    val key = InspectionSessionKey(profileId, tabId)
    val clean = FormDirtyState(
      profileId = profileId,
      tabId = tabId,
      url = newUrl,
      isDirty = false,
      dirtyControlCount = 0,
      activeFormsCount = 0,
    )
    updateSessionState(key, clean)
  }

  fun clearTab(profileId: String, tabId: String) {
    val key = InspectionSessionKey(profileId, tabId)
    statesBySession.remove(key)
    if (activeKey == key) {
      publishActive(FormDirtyState(profileId = profileId, tabId = tabId, isDirty = false))
    }
  }

  fun clearProfile(profileId: String) {
    val keysToRemove = statesBySession.keys.filter { it.profileId == profileId }
    keysToRemove.forEach { statesBySession.remove(it) }
    if (activeKey?.profileId == profileId) {
      publishActive(FormDirtyState(isDirty = false))
    }
  }

  private fun updateSessionState(key: InspectionSessionKey, state: FormDirtyState) {
    statesBySession[key] = state
    if (activeKey == key) {
      publishActive(state)
    }
  }

  private fun publishActive(state: FormDirtyState) {
    _activeFormDirtyState.value = state
    onActiveFormDirtyChanged?.invoke(state.isDirty)
  }
}
