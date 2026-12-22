package com.uab.recorder

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.core.UabError
import com.uab.core.UrlNormalizer
import com.uab.inspector.DomInspector
import com.uab.inspector.InspectedElement
import com.uab.inspector.InspectionPortProvider
import com.uab.inspector.InspectionWebViewPort
import com.uab.inspector.RelativeNodeDirection
import com.uab.profiles.ProfileSwitchGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Coordinates the full Milestone 4 Visual Element Selector and Interaction Recording lifecycle:
 * - Recording session state machine: IDLE, INITIALIZING, RECORDING, PAUSED, STOPPING, COMPLETED, CANCELLED, ERROR.
 * - Strict ownership: a recording session is bound to a single (profileId, tabId) pair and never leaks across profiles.
 * - Integrates with ProfileSwitchGuard so profile switches safely pause/stop active recordings before teardown.
 * - Handles page navigation recovery, tab closure, WebView destruction, and temporary DOM highlight cleanup.
 * - Coordinates Visual Element Selection mode (tap-to-select via normalized viewport coordinates, parent/child stepping,
 *   selector inspection, highlight preview, confirm/cancel) without triggering underlying website actions.
 */
class RecordingSessionManager(
  private val domInspector: DomInspector,
  private val captureBridge: InteractionCaptureBridge,
  private val repository: RecordedActionRepository,
  private val switchGuard: ProfileSwitchGuard,
  private val dispatchers: DispatcherProvider,
  private val normalizer: ActionNormalizer = ActionNormalizer(),
  private val pollIntervalMillis: Long = 450L,
  private val onWorkflowRecordingCompleted: (suspend (workflowId: String, actions: List<RecordedActionRecord>) -> AppResult<Int>)? = null,
) : InteractionRecorder {

  private val scope = CoroutineScope(SupervisorJob() + dispatchers.default)
  private val sessionMutex = Mutex()

  @Volatile
  private var portProvider: InspectionPortProvider? = null

  @Volatile
  private var activeProfileId: String = ""

  @Volatile
  private var activeTabId: String? = null

  @Volatile
  private var activeTabUrl: String = UrlNormalizer.INTERNAL_HOME_URL

  private var pollJob: Job? = null
  private var boundProfileId: String? = null
  private var boundTabId: String? = null

  private val _recordingSnapshot = MutableStateFlow(ActiveRecordingSnapshot())
  val recordingSnapshot: StateFlow<ActiveRecordingSnapshot> = _recordingSnapshot.asStateFlow()

  private val _visualSelection = MutableStateFlow(VisualSelectionState())
  val visualSelection: StateFlow<VisualSelectionState> = _visualSelection.asStateFlow()

  private val _legacyState = MutableStateFlow(RecorderState.IDLE)
  override val state: StateFlow<RecorderState> = _legacyState.asStateFlow()

  override val recordedEvents: Flow<List<RecordedInteraction>> =
    _recordingSnapshot.map { snap -> snap.capturedActions.map { it.toLegacyInteraction() } }

  fun attachPortProvider(provider: InspectionPortProvider) {
    portProvider = provider
  }

  fun detachPortProvider(provider: InspectionPortProvider) {
    if (portProvider === provider) {
      portProvider = null
    }
  }

  @Volatile
  private var isProgrammaticReplayActive: Boolean = false

  fun setProgrammaticReplayActive(active: Boolean) {
    isProgrammaticReplayActive = active
  }

  // -------------------- Browser Lifecycle Hooks --------------------

  fun onActiveTargetChanged(profileId: String, tabId: String?, url: String?) {
    val previousTabId = activeTabId
    activeProfileId = profileId
    activeTabId = tabId
    activeTabUrl = url ?: UrlNormalizer.INTERNAL_HOME_URL

    if (_visualSelection.value.isActive && (previousTabId != tabId || activeTabUrl == UrlNormalizer.INTERNAL_HOME_URL)) {
      scope.launch { exitVisualSelectionMode(clearHighlight = true) }
    }
  }

  fun onPageStarted(profileId: String, tabId: String, url: String) {
    if (activeProfileId == profileId && activeTabId == tabId) {
      activeTabUrl = url
    }
    if (_visualSelection.value.isActive && boundOrActiveMatches(profileId, tabId)) {
      _visualSelection.value = _visualSelection.value.copy(
        selectedElement = null,
        parentSummary = null,
        childSummaries = emptyList(),
        isHighlighted = false,
        pageUrl = url,
        errorMessage = null,
      )
    }
    val snap = _recordingSnapshot.value
    if (snap.status == RecordingSessionStatus.RECORDING && boundProfileId == profileId && boundTabId == tabId) {
      // Drain any pre-navigation buffered events before the page context is replaced.
      scope.launch { drainBoundPortOnce() }
    }
  }

  fun onPageFinished(profileId: String, tabId: String, url: String) {
    if (activeProfileId == profileId && activeTabId == tabId) {
      activeTabUrl = url
    }
    val snap = _recordingSnapshot.value
    if (
      (snap.status == RecordingSessionStatus.RECORDING || snap.status == RecordingSessionStatus.PAUSED) &&
      boundProfileId == profileId &&
      boundTabId == tabId &&
      url.isNotBlank() &&
      url != UrlNormalizer.INTERNAL_HOME_URL &&
      url != "about:blank"
    ) {
      scope.launch {
        reinstallCaptureAfterNavigation(profileId, tabId, snap.sessionId.orEmpty(), snap.status == RecordingSessionStatus.PAUSED)
      }
    }
  }

  fun onUserInteractionHint(profileId: String, tabId: String) {
    val snap = _recordingSnapshot.value
    if (snap.status == RecordingSessionStatus.RECORDING && boundProfileId == profileId && boundTabId == tabId) {
      scope.launch {
        delay(120L)
        drainBoundPortOnce()
      }
    }
  }

  fun onTabDestroyed(profileId: String, tabId: String) {
    if (_visualSelection.value.isActive && activeProfileId == profileId && activeTabId == tabId) {
      _visualSelection.value = VisualSelectionState()
    }
    val snap = _recordingSnapshot.value
    if (snap.status.isActiveCapture() && boundProfileId == profileId && boundTabId == tabId) {
      // If active target already moved to another tab, rebind; only finalize if no tab remains.
      val nextProfile = activeProfileId
      val nextTab = activeTabId
      if (nextProfile.isNotBlank() && !nextTab.isNullOrBlank() && (nextProfile != profileId || nextTab != tabId)) {
        scope.launch {
          sessionMutex.withLock {
            if (_recordingSnapshot.value.status.isActiveCapture()) {
              rebindCapturePortLocked(nextProfile, nextTab, _recordingSnapshot.value.sessionId.orEmpty(), _recordingSnapshot.value.status == RecordingSessionStatus.PAUSED)
            }
          }
        }
      } else {
        scope.launch {
          finalizeOnLifecycleInterruption(
            reason = "Recording finalized because no browser tab remained open.",
            saveDraft = snap.capturedActions.isNotEmpty(),
          )
        }
      }
    }
  }

  fun onProfileSwitched(
    oldProfileId: String,
    newProfileId: String,
    newTabId: String?,
    newProfileNumber: Int? = null,
    newProfileName: String? = null,
    newTabUrl: String? = null,
    recordSwitchStep: Boolean = true,
  ) {
    activeProfileId = newProfileId
    activeTabId = newTabId
    if (!newTabUrl.isNullOrBlank()) {
      activeTabUrl = newTabUrl
    }
    if (_visualSelection.value.isActive) {
      _visualSelection.value = VisualSelectionState()
    }
    val snap = _recordingSnapshot.value
    if (snap.status.isActiveCapture()) {
      scope.launch {
        sessionMutex.withLock {
          val liveSnap = _recordingSnapshot.value
          val sessionId = liveSnap.sessionId ?: return@withLock
          if (!liveSnap.status.isActiveCapture()) return@withLock

          val drainedActions = if (liveSnap.status == RecordingSessionStatus.RECORDING) {
            drainBoundPortLocked()
          } else {
            liveSnap.capturedActions
          }

          val prevPort = resolveBoundPort()
          if (prevPort != null && !prevPort.isDestroyed && (prevPort.profileId != newProfileId || prevPort.tabId != newTabId)) {
            runCatching { captureBridge.uninstallCapture(prevPort, prevPort.profileId, prevPort.tabId) }
          }

          val updatedActions = if (
            recordSwitchStep &&
            liveSnap.status == RecordingSessionStatus.RECORDING &&
            !isProgrammaticReplayActive &&
            oldProfileId != newProfileId
          ) {
            val label = when {
              newProfileNumber != null && !newProfileName.isNullOrBlank() -> "Switch to Profile #$newProfileNumber ($newProfileName)"
              newProfileNumber != null -> "Switch to Profile #$newProfileNumber"
              !newProfileName.isNullOrBlank() -> "Switch to Profile $newProfileName"
              else -> "Switch Profile"
            }
            normalizer.appendNativeAction(
              recordingId = sessionId,
              actionType = RecordedActionType.SWITCH_PROFILE,
              description = label,
              payload = RecordedActionPayload(
                pageUrl = newTabUrl ?: prevPort?.currentUrl.orEmpty(),
                targetProfileMode = ProfileSwitchTargetMode.SPECIFIC_NUMBER.name,
                targetProfileId = newProfileId,
                targetProfileName = newProfileName,
                targetProfileNumber = newProfileNumber,
              ),
              target = RecordedTargetMetadata(
                tagName = "profile",
                accessibleName = newProfileName ?: "Profile ${newProfileNumber ?: ""}".trim(),
              ),
              dedupKey = "profile|$newProfileId",
              dedupWindowMillis = 250L,
            )
          } else {
            drainedActions
          }

          boundProfileId = newProfileId
          boundTabId = newTabId
          val statusLabel = newProfileName?.let { "Profile #${newProfileNumber ?: "?"} ($it)" }
            ?: "Profile ${newProfileNumber ?: newProfileId}"
          updateSnapshot(
            _recordingSnapshot.value.copy(
              profileId = newProfileId,
              tabId = newTabId,
              capturedActions = updatedActions,
              statusMessage = "Recording → $statusLabel",
            )
          )

          if (!newTabId.isNullOrBlank()) {
            rebindCapturePortLocked(
              profileId = newProfileId,
              tabId = newTabId,
              sessionId = sessionId,
              startPaused = _recordingSnapshot.value.status == RecordingSessionStatus.PAUSED,
            )
          }
        }
      }
    } else {
      updateSnapshot(
        ActiveRecordingSnapshot(
          status = RecordingSessionStatus.IDLE,
          profileId = newProfileId,
          tabId = newTabId,
          lastCompletedRecordingId = snap.lastCompletedRecordingId,
          lastAppendedWorkflowId = snap.lastAppendedWorkflowId,
          lastAppendedWorkflowStepCount = snap.lastAppendedWorkflowStepCount,
          pendingAppendRecordingId = snap.pendingAppendRecordingId,
          pendingAppendWorkflowId = snap.pendingAppendWorkflowId,
          pendingAppendTargetName = snap.pendingAppendTargetName,
          statusMessage = snap.statusMessage,
        )
      )
    }
  }

  // -------------------- Versatile Native Capture APIs --------------------

  fun recordTabSwitch(
    profileId: String,
    newTabId: String,
    targetTabNumber: Int,
    mode: TabSwitchTargetMode = TabSwitchTargetMode.SPECIFIC_NUMBER,
    pageUrl: String = "",
    recordStep: Boolean = true,
  ) {
    activeProfileId = profileId
    activeTabId = newTabId
    if (pageUrl.isNotBlank()) activeTabUrl = pageUrl
    val snap = _recordingSnapshot.value
    if (!snap.status.isActiveCapture() || isProgrammaticReplayActive) return

    scope.launch {
      sessionMutex.withLock {
        val liveSnap = _recordingSnapshot.value
        val sessionId = liveSnap.sessionId ?: return@withLock
        if (!liveSnap.status.isActiveCapture()) return@withLock

        val currentActions = if (liveSnap.status == RecordingSessionStatus.RECORDING) {
          drainBoundPortLocked()
        } else {
          liveSnap.capturedActions
        }

        val prevPort = resolveBoundPort()
        if (prevPort != null && !prevPort.isDestroyed && (prevPort.profileId != profileId || prevPort.tabId != newTabId)) {
          runCatching { captureBridge.uninstallCapture(prevPort, prevPort.profileId, prevPort.tabId) }
        }

        val updatedActions = if (recordStep && liveSnap.status == RecordingSessionStatus.RECORDING) {
          val safePageUrl = pageUrl.ifBlank { UrlNormalizer.INTERNAL_HOME_URL }
          val desc = if (mode == TabSwitchTargetMode.NEW_TAB) {
            "Open New Tab (#$targetTabNumber)"
          } else {
            "Switch to Tab #$targetTabNumber"
          }
          val navUrl = if (mode == TabSwitchTargetMode.NEW_TAB &&
            safePageUrl != UrlNormalizer.INTERNAL_HOME_URL &&
            (safePageUrl.startsWith("http://") || safePageUrl.startsWith("https://"))
          ) safePageUrl else null
          normalizer.appendNativeAction(
            recordingId = sessionId,
            actionType = RecordedActionType.SWITCH_TAB,
            description = desc,
            payload = RecordedActionPayload(
              pageUrl = safePageUrl,
              targetTabMode = mode.name,
              targetTabNumber = targetTabNumber,
              navigateUrl = navUrl,
            ),
            target = RecordedTargetMetadata(tagName = "tab", accessibleName = "Tab #$targetTabNumber"),
            dedupKey = "tab|$profileId|$newTabId|${mode.name}",
            dedupWindowMillis = 250L,
          )
        } else {
          currentActions
        }

        boundProfileId = profileId
        boundTabId = newTabId
        updateSnapshot(
          _recordingSnapshot.value.copy(
            profileId = profileId,
            tabId = newTabId,
            capturedActions = updatedActions,
            statusMessage = "Recording → Tab #$targetTabNumber",
          )
        )
        rebindCapturePortLocked(
          profileId = profileId,
          tabId = newTabId,
          sessionId = sessionId,
          startPaused = _recordingSnapshot.value.status == RecordingSessionStatus.PAUSED,
        )
      }
    }
  }

  fun recordBookmarkOpened(
    bookmarkId: String?,
    bookmarkTitle: String,
    bookmarkNumber: Int,
    bookmarkUrl: String,
    inNewTab: Boolean,
    targetProfileId: String,
    targetTabId: String,
  ) {
    activeProfileId = targetProfileId
    activeTabId = targetTabId
    activeTabUrl = bookmarkUrl
    if (_recordingSnapshot.value.status != RecordingSessionStatus.RECORDING || isProgrammaticReplayActive) return

    scope.launch {
      sessionMutex.withLock {
        val liveSnap = _recordingSnapshot.value
        val sessionId = liveSnap.sessionId ?: return@withLock
        if (liveSnap.status != RecordingSessionStatus.RECORDING) return@withLock

        drainBoundPortLocked()
        val prevPort = resolveBoundPort()
        if (prevPort != null && !prevPort.isDestroyed && (prevPort.profileId != targetProfileId || prevPort.tabId != targetTabId)) {
          runCatching { captureBridge.uninstallCapture(prevPort, prevPort.profileId, prevPort.tabId) }
        }

        val cleanTitle = bookmarkTitle.trim().ifBlank { bookmarkUrl }
        val desc = buildString {
          append("Open Bookmark #$bookmarkNumber ($cleanTitle)")
          if (inNewTab) append(" in New Tab")
        }
        val updated = normalizer.appendNativeAction(
          recordingId = sessionId,
          actionType = RecordedActionType.OPEN_BOOKMARK,
          description = desc,
          payload = RecordedActionPayload(
            pageUrl = bookmarkUrl,
            targetBookmarkId = bookmarkId?.takeIf { it.isNotBlank() },
            targetBookmarkTitle = cleanTitle,
            targetBookmarkNumber = bookmarkNumber,
            openBookmarkInNewTab = inNewTab,
          ),
          target = RecordedTargetMetadata(tagName = "bookmark", accessibleName = "#$bookmarkNumber $cleanTitle"),
          dedupKey = "bm|$targetProfileId|$bookmarkNumber|$inNewTab",
          dedupWindowMillis = 300L,
        )

        boundProfileId = targetProfileId
        boundTabId = targetTabId
        updateSnapshot(
          _recordingSnapshot.value.copy(
            profileId = targetProfileId,
            tabId = targetTabId,
            capturedActions = updated,
            statusMessage = desc,
          )
        )
      }
    }
  }

  fun recordUrlNavigation(profileId: String, tabId: String, url: String) {
    val cleanUrl = url.trim()
    if (cleanUrl.isBlank() || cleanUrl == UrlNormalizer.INTERNAL_HOME_URL || cleanUrl == "about:blank") return
    if (_recordingSnapshot.value.status != RecordingSessionStatus.RECORDING || isProgrammaticReplayActive) return

    scope.launch {
      sessionMutex.withLock {
        val liveSnap = _recordingSnapshot.value
        val sessionId = liveSnap.sessionId ?: return@withLock
        if (liveSnap.status != RecordingSessionStatus.RECORDING) return@withLock

        drainBoundPortLocked()
        val prevPort = resolveBoundPort()
        if (prevPort != null && !prevPort.isDestroyed && (prevPort.profileId != profileId || prevPort.tabId != tabId)) {
          runCatching { captureBridge.uninstallCapture(prevPort, prevPort.profileId, prevPort.tabId) }
        }
        boundProfileId = profileId
        boundTabId = tabId

        val updated = normalizer.appendNativeAction(
          recordingId = sessionId,
          actionType = RecordedActionType.NAVIGATE_URL,
          description = "Open URL: $cleanUrl",
          payload = RecordedActionPayload(
            pageUrl = cleanUrl,
            navigateUrl = cleanUrl,
          ),
          target = RecordedTargetMetadata(tagName = "addressbar", accessibleName = cleanUrl),
          dedupKey = "nav|$profileId|$tabId|$cleanUrl",
          dedupWindowMillis = 400L,
        )
        updateSnapshot(
          _recordingSnapshot.value.copy(
            profileId = profileId,
            tabId = tabId,
            capturedActions = updated,
          )
        )
      }
    }
  }

  fun recordBrowserAction(
    actionType: BrowserNavigationActionType,
    pageUrl: String = activeTabUrl,
    userAgentMode: String? = null,
  ) {
    if (_recordingSnapshot.value.status != RecordingSessionStatus.RECORDING || isProgrammaticReplayActive) return
    scope.launch {
      sessionMutex.withLock {
        val liveSnap = _recordingSnapshot.value
        val sessionId = liveSnap.sessionId ?: return@withLock
        if (liveSnap.status != RecordingSessionStatus.RECORDING) return@withLock
        drainBoundPortLocked()

        val desc = when (actionType) {
          BrowserNavigationActionType.BACK -> "Browser Back"
          BrowserNavigationActionType.FORWARD -> "Browser Forward"
          BrowserNavigationActionType.RELOAD -> "Reload Page"
          BrowserNavigationActionType.HOME -> "Open Start Page"
          BrowserNavigationActionType.SET_USER_AGENT -> {
            val modeLabel = if (userAgentMode?.uppercase() == "MOBILE") "Mobile" else "Desktop"
            "Switch to $modeLabel View"
          }
        }
        val updated = normalizer.appendNativeAction(
          recordingId = sessionId,
          actionType = RecordedActionType.BROWSER_ACTION,
          description = desc,
          payload = RecordedActionPayload(
            pageUrl = pageUrl,
            browserActionType = actionType.name,
            userAgentMode = userAgentMode?.uppercase(),
          ),
          target = RecordedTargetMetadata(tagName = "browser_chrome", accessibleName = actionType.displayName),
          dedupKey = "chrome|${actionType.name}|${userAgentMode.orEmpty()}",
          dedupWindowMillis = 220L,
        )
        updateSnapshot(_recordingSnapshot.value.copy(capturedActions = updated))
      }
    }
  }

  fun recordDownloadConfirm(
    decision: DownloadConfirmDecision,
    filename: String,
    mimeType: String? = null,
    origin: String? = null,
    dangerAcknowledged: Boolean = false,
    treeUri: String? = null,
    pageUrl: String = activeTabUrl,
  ) {
    if (_recordingSnapshot.value.status != RecordingSessionStatus.RECORDING || isProgrammaticReplayActive) return
    scope.launch {
      sessionMutex.withLock {
        val liveSnap = _recordingSnapshot.value
        val sessionId = liveSnap.sessionId ?: return@withLock
        if (liveSnap.status != RecordingSessionStatus.RECORDING) return@withLock
        drainBoundPortLocked()

        val cleanName = filename.trim().take(120)
        val decLabel = if (decision == DownloadConfirmDecision.APPROVE) "Yes / Save" else "No / Cancel"
        val desc = if (cleanName.isNotEmpty()) "Download ($decLabel): $cleanName" else "Download: $decLabel"
        val updated = normalizer.appendNativeAction(
          recordingId = sessionId,
          actionType = RecordedActionType.DOWNLOAD_CONFIRM,
          description = desc,
          payload = RecordedActionPayload(
            pageUrl = pageUrl,
            downloadDecision = decision.name,
            downloadFilenamePattern = cleanName.takeIf { it.isNotEmpty() },
            downloadMimeType = mimeType?.takeIf { it.isNotBlank() },
            downloadOrigin = origin?.takeIf { it.isNotBlank() },
            downloadAcknowledgeDanger = dangerAcknowledged,
            downloadTreeUri = treeUri?.takeIf { it.startsWith("content://") },
          ),
          target = RecordedTargetMetadata(tagName = "download_dialog", accessibleName = cleanName.ifBlank { "Download" }),
          dedupKey = "dl|${decision.name}|$cleanName",
          dedupWindowMillis = 350L,
        )
        updateSnapshot(_recordingSnapshot.value.copy(capturedActions = updated, statusMessage = desc))
      }
    }
  }

  fun recordDialogResponse(
    dialogType: String,
    decision: JsDialogActionDecision,
    promptText: String? = null,
    message: String? = null,
    pageUrl: String = activeTabUrl,
  ) {
    if (_recordingSnapshot.value.status != RecordingSessionStatus.RECORDING || isProgrammaticReplayActive) return
    scope.launch {
      sessionMutex.withLock {
        val liveSnap = _recordingSnapshot.value
        val sessionId = liveSnap.sessionId ?: return@withLock
        if (liveSnap.status != RecordingSessionStatus.RECORDING) return@withLock
        drainBoundPortLocked()

        val cleanType = dialogType.uppercase().ifBlank { "CONFIRM" }
        val decLabel = if (decision == JsDialogActionDecision.CONFIRM) "OK/Yes" else "Cancel/No"
        val desc = "$cleanType → $decLabel"
        val updated = normalizer.appendNativeAction(
          recordingId = sessionId,
          actionType = RecordedActionType.DIALOG_RESPONSE,
          description = desc,
          payload = RecordedActionPayload(
            pageUrl = pageUrl,
            dialogType = cleanType,
            dialogDecision = decision.name,
            dialogPromptText = promptText,
            dialogMessageContains = message?.take(120),
          ),
          target = RecordedTargetMetadata(tagName = "js_dialog", accessibleName = cleanType),
          dedupKey = "dlg|$cleanType|${decision.name}|${message?.take(40).orEmpty()}",
          dedupWindowMillis = 300L,
        )
        updateSnapshot(_recordingSnapshot.value.copy(capturedActions = updated, statusMessage = desc))
      }
    }
  }

  fun recordPermissionResponse(
    decision: PermissionActionDecision,
    permissionTypes: List<String>,
    origin: String? = null,
    pageUrl: String = activeTabUrl,
  ) {
    if (_recordingSnapshot.value.status != RecordingSessionStatus.RECORDING || isProgrammaticReplayActive) return
    scope.launch {
      sessionMutex.withLock {
        val liveSnap = _recordingSnapshot.value
        val sessionId = liveSnap.sessionId ?: return@withLock
        if (liveSnap.status != RecordingSessionStatus.RECORDING) return@withLock
        drainBoundPortLocked()

        val permsLabel = if (permissionTypes.isNotEmpty()) permissionTypes.joinToString(", ") else "Site Permission"
        val decLabel = if (decision == PermissionActionDecision.ALLOW) "Allow" else "Deny"
        val desc = "Permission ($decLabel): $permsLabel"
        val updated = normalizer.appendNativeAction(
          recordingId = sessionId,
          actionType = RecordedActionType.PERMISSION_RESPONSE,
          description = desc,
          payload = RecordedActionPayload(
            pageUrl = pageUrl,
            permissionDecision = decision.name,
            permissionTypes = permissionTypes,
            permissionOrigin = origin?.takeIf { it.isNotBlank() },
          ),
          target = RecordedTargetMetadata(tagName = "permission_dialog", accessibleName = permsLabel),
          dedupKey = "perm|${decision.name}|$permsLabel",
          dedupWindowMillis = 350L,
        )
        updateSnapshot(_recordingSnapshot.value.copy(capturedActions = updated, statusMessage = desc))
      }
    }
  }

  // -------------------- Visual Element Selection --------------------

  suspend fun enterVisualSelectionMode(): AppResult<Unit> = sessionMutex.withLock {
    val portRes = resolveActiveWebPort()
    if (portRes is AppResult.Failure) {
      _visualSelection.value = VisualSelectionState(isActive = false, errorMessage = portRes.error.message)
      return@withLock portRes
    }
    val port = (portRes as AppResult.Success).value
    _visualSelection.value = VisualSelectionState(
      isActive = true,
      isResolving = false,
      pageUrl = port.currentUrl,
      errorMessage = null,
    )
    AppResult.Success(Unit)
  }

  suspend fun exitVisualSelectionMode(clearHighlight: Boolean = true) {
    if (clearHighlight) {
      runCatching { domInspector.clearHighlights() }
    }
    _visualSelection.value = VisualSelectionState(isActive = false)
  }

  suspend fun selectElementAtNormalizedPoint(
    normalizedX: Float,
    normalizedY: Float,
  ): AppResult<InspectedElement> {
    if (!_visualSelection.value.isActive) {
      return AppResult.Failure(UabError.Validation("Visual selection mode is not active."))
    }
    _visualSelection.value = _visualSelection.value.copy(isResolving = true, errorMessage = null)
    val result = domInspector.inspectElementAtNormalizedPoint(normalizedX, normalizedY)
    return when (result) {
      is AppResult.Failure -> {
        _visualSelection.value = _visualSelection.value.copy(
          isResolving = false,
          errorMessage = result.error.message,
        )
        result
      }
      is AppResult.Success -> {
        val resolution = result.value
        val highlightOk = domInspector.highlightInspectedElement(resolution.element) is AppResult.Success
        _visualSelection.value = _visualSelection.value.copy(
          isResolving = false,
          selectedElement = resolution.element,
          parentSummary = resolution.parent,
          childSummaries = resolution.children,
          pageUrl = resolution.pageUrl,
          pageTitle = resolution.pageTitle,
          tappedCssX = resolution.tappedCssX,
          tappedCssY = resolution.tappedCssY,
          isHighlighted = highlightOk,
          errorMessage = null,
        )
        AppResult.Success(resolution.element)
      }
    }
  }

  suspend fun selectParentElement(): AppResult<InspectedElement> {
    val current = _visualSelection.value.selectedElement
      ?: return AppResult.Failure(UabError.Validation("No element is currently selected."))
    return selectRelative(current.nodeId, RelativeNodeDirection.PARENT, 0)
  }

  suspend fun selectChildElement(childIndex: Int): AppResult<InspectedElement> {
    val current = _visualSelection.value.selectedElement
      ?: return AppResult.Failure(UabError.Validation("No element is currently selected."))
    return selectRelative(current.nodeId, RelativeNodeDirection.CHILD, childIndex)
  }

  private suspend fun selectRelative(
    nodeId: String,
    direction: RelativeNodeDirection,
    childIndex: Int,
  ): AppResult<InspectedElement> {
    _visualSelection.value = _visualSelection.value.copy(isResolving = true, errorMessage = null)
    val result = domInspector.inspectRelativeElement(nodeId, direction, childIndex)
    return when (result) {
      is AppResult.Failure -> {
        _visualSelection.value = _visualSelection.value.copy(
          isResolving = false,
          errorMessage = result.error.message,
        )
        result
      }
      is AppResult.Success -> {
        val res = result.value
        val highlightOk = domInspector.highlightInspectedElement(res.element) is AppResult.Success
        _visualSelection.value = _visualSelection.value.copy(
          isResolving = false,
          selectedElement = res.element,
          parentSummary = res.parent,
          childSummaries = res.children,
          pageUrl = res.pageUrl.ifBlank { _visualSelection.value.pageUrl },
          pageTitle = res.pageTitle.ifBlank { _visualSelection.value.pageTitle },
          isHighlighted = highlightOk,
          errorMessage = null,
        )
        AppResult.Success(res.element)
      }
    }
  }

  suspend fun toggleSelectionHighlight() {
    val state = _visualSelection.value
    val el = state.selectedElement ?: return
    if (state.isHighlighted) {
      domInspector.clearHighlights()
      _visualSelection.value = state.copy(isHighlighted = false)
    } else {
      val ok = domInspector.highlightInspectedElement(el) is AppResult.Success
      _visualSelection.value = state.copy(isHighlighted = ok)
    }
  }

  /**
   * Confirms the currently visually selected element and exits visual selection mode cleanly
   * so normal webpage interaction resumes. Returns the structured target metadata for immediate use
   * (e.g. adding a manual WAIT_FOR_ELEMENT step or inspecting in DOM Inspector).
   */
  suspend fun confirmVisualSelection(): AppResult<RecordedTargetMetadata> {
    val selected = _visualSelection.value.selectedElement
      ?: return AppResult.Failure(UabError.Validation("Tap a webpage element first before confirming."))
    val metadata = RecordedTargetMetadata.fromInspectedElement(selected)
    exitVisualSelectionMode(clearHighlight = true)
    return AppResult.Success(metadata)
  }

  suspend fun cancelVisualSelection() {
    exitVisualSelectionMode(clearHighlight = true)
  }

  // -------------------- Interaction Recording Session --------------------

  fun armAppendTargetForRecording(recordingId: String, recordingName: String) {
    val snap = _recordingSnapshot.value
    if (snap.status.isActiveCapture()) return
    updateSnapshot(
      snap.copy(
        pendingAppendRecordingId = recordingId,
        pendingAppendWorkflowId = null,
        pendingAppendTargetName = recordingName,
        statusMessage = "Continue recording armed for \"$recordingName\" — open a webpage and tap Record.",
        errorMessage = null,
      )
    )
  }

  fun armAppendTargetForWorkflow(workflowId: String, workflowName: String) {
    val snap = _recordingSnapshot.value
    if (snap.status.isActiveCapture()) return
    updateSnapshot(
      snap.copy(
        pendingAppendRecordingId = null,
        pendingAppendWorkflowId = workflowId,
        pendingAppendTargetName = workflowName,
        statusMessage = "Continue recording armed for workflow \"$workflowName\" — open a webpage and tap Record.",
        errorMessage = null,
      )
    )
  }

  fun clearPendingAppendTarget() {
    val snap = _recordingSnapshot.value
    if (!snap.hasPendingAppendTarget) return
    updateSnapshot(
      snap.copy(
        pendingAppendRecordingId = null,
        pendingAppendWorkflowId = null,
        pendingAppendTargetName = null,
        statusMessage = null,
      )
    )
  }

  override suspend fun startRecording(): AppResult<Unit> = startRecordingSession(customName = null).let { res ->
    when (res) {
      is AppResult.Success -> AppResult.Success(Unit)
      is AppResult.Failure -> res
    }
  }

  suspend fun startRecordingSession(
    customName: String? = null,
    appendToRecordingId: String? = null,
    appendToWorkflowId: String? = null,
    appendTargetName: String? = null,
  ): AppResult<String> = sessionMutex.withLock {
    val current = _recordingSnapshot.value
    if (current.status == RecordingSessionStatus.RECORDING || current.status == RecordingSessionStatus.INITIALIZING) {
      return@withLock AppResult.Failure(UabError.Validation("A recording session is already in progress."))
    }

    val effectiveAppendRecordingId = appendToRecordingId?.takeIf { it.isNotBlank() }
      ?: current.pendingAppendRecordingId?.takeIf { it.isNotBlank() }
    val effectiveAppendWorkflowId = if (effectiveAppendRecordingId != null) {
      null
    } else {
      appendToWorkflowId?.takeIf { it.isNotBlank() }
        ?: current.pendingAppendWorkflowId?.takeIf { it.isNotBlank() }
    }
    val effectiveAppendTargetName = appendTargetName?.trim()?.takeIf { it.isNotBlank() }
      ?: current.pendingAppendTargetName?.trim()?.takeIf { it.isNotBlank() }

    // Exit visual selection mode cleanly before recording live website interactions.
    if (_visualSelection.value.isActive) {
      runCatching { domInspector.clearHighlights() }
      _visualSelection.value = VisualSelectionState(isActive = false)
    }

    val profileId = activeProfileId
    val tabId = activeTabId
    if (profileId.isBlank() || tabId.isNullOrBlank()) {
      val err = UabError.Validation("No active browser tab available.")
      updateSnapshot(
        ActiveRecordingSnapshot(
          status = RecordingSessionStatus.ERROR,
          profileId = profileId,
          tabId = tabId,
          pendingAppendRecordingId = effectiveAppendRecordingId,
          pendingAppendWorkflowId = effectiveAppendWorkflowId,
          pendingAppendTargetName = effectiveAppendTargetName,
          errorMessage = err.message,
        )
      )
      return@withLock AppResult.Failure(err)
    }

    val startUrlSnapshot = activeTabUrl.ifBlank { UrlNormalizer.INTERNAL_HOME_URL }
    val isWebPage = startUrlSnapshot != UrlNormalizer.INTERNAL_HOME_URL && startUrlSnapshot != "about:blank"
    val port = if (isWebPage) {
      val portRes = resolveActiveWebPort()
      if (portRes is AppResult.Failure) {
        updateSnapshot(
          ActiveRecordingSnapshot(
            status = RecordingSessionStatus.ERROR,
            profileId = profileId,
            tabId = tabId,
            pendingAppendRecordingId = effectiveAppendRecordingId,
            pendingAppendWorkflowId = effectiveAppendWorkflowId,
            pendingAppendTargetName = effectiveAppendTargetName,
            errorMessage = portRes.error.message,
          )
        )
        return@withLock portRes
      }
      (portRes as AppResult.Success).value
    } else {
      portProvider?.getPort(profileId, tabId)?.takeIf { !it.isDestroyed }
    }

    val sessionId = "rec_${UUID.randomUUID().toString().take(12)}"
    val now = System.currentTimeMillis()
    val defaultName = customName?.trim()?.takeIf { it.isNotBlank() }
      ?: effectiveAppendTargetName
      ?: buildDefaultRecordingName(port?.currentUrl ?: startUrlSnapshot, now)

    boundProfileId = profileId
    boundTabId = tabId
    normalizer.reset()

    updateSnapshot(
      ActiveRecordingSnapshot(
        sessionId = sessionId,
        recordingName = defaultName,
        status = RecordingSessionStatus.INITIALIZING,
        profileId = profileId,
        tabId = tabId,
        startUrl = RecorderSensitiveDataGuard.sanitizeUrl(port?.currentUrl ?: startUrlSnapshot),
        startedAtMillis = now,
        capturedActions = emptyList(),
        appendToRecordingId = effectiveAppendRecordingId,
        appendToWorkflowId = effectiveAppendWorkflowId,
        appendTargetName = effectiveAppendTargetName,
        statusMessage = if (port != null && isWebPage) {
          "Installing page capture listeners..."
        } else {
          "Recording ready — open a bookmark, URL, tab, or profile."
        },
      )
    )

    if (port != null && isWebPage) {
      val installRes = captureBridge.installCapture(
        port = port,
        profileId = profileId,
        tabId = tabId,
        sessionId = sessionId,
      )
      if (installRes is AppResult.Failure) {
        boundProfileId = null
        boundTabId = null
        updateSnapshot(
          ActiveRecordingSnapshot(
            status = RecordingSessionStatus.ERROR,
            profileId = profileId,
            tabId = tabId,
            pendingAppendRecordingId = effectiveAppendRecordingId,
            pendingAppendWorkflowId = effectiveAppendWorkflowId,
            pendingAppendTargetName = effectiveAppendTargetName,
            errorMessage = installRes.error.message,
          )
        )
        return@withLock installRes
      }
    }

    switchGuard.registerActiveRecording(
      reason = "Interaction recording \"$defaultName\" is active.",
    )

    val hostLabel = if (isWebPage) UrlNormalizer.extractHost(port?.currentUrl ?: startUrlSnapshot) else "Start Page"
    val activeMessage = when {
      effectiveAppendWorkflowId != null ->
        "Appending steps into workflow \"${effectiveAppendTargetName ?: defaultName}\""
      effectiveAppendRecordingId != null ->
        "Appending steps into \"${effectiveAppendTargetName ?: defaultName}\""
      else ->
        "Recording interactions on $hostLabel"
    }

    updateSnapshot(
      _recordingSnapshot.value.copy(
        status = RecordingSessionStatus.RECORDING,
        statusMessage = activeMessage,
        errorMessage = null,
      )
    )
    startPollingLoop()
    AppResult.Success(sessionId)
  }

  override suspend fun pauseRecording(): AppResult<Unit> = sessionMutex.withLock {
    val snap = _recordingSnapshot.value
    if (snap.status != RecordingSessionStatus.RECORDING) {
      return@withLock AppResult.Failure(UabError.Validation("No active recording to pause."))
    }
    stopPollingLoop()
    drainBoundPortLocked()
    val port = resolveBoundPort()
    if (port != null && !port.isDestroyed && snap.sessionId != null) {
      captureBridge.setPaused(port, port.profileId, port.tabId, snap.sessionId, paused = true)
    }
    val flushed = normalizer.flushPending()
    updateSnapshot(
      snap.copy(
        status = RecordingSessionStatus.PAUSED,
        capturedActions = flushed,
        statusMessage = "Recording paused (${flushed.size} steps captured)",
      )
    )
    AppResult.Success(Unit)
  }

  suspend fun resumeRecording(): AppResult<Unit> = sessionMutex.withLock {
    val snap = _recordingSnapshot.value
    if (snap.status != RecordingSessionStatus.PAUSED || snap.sessionId == null) {
      return@withLock AppResult.Failure(UabError.Validation("Recording is not paused."))
    }
    val port = resolveBoundPort()
      ?: return@withLock AppResult.Failure(
        UabError.Execution("Cannot resume recording: source tab WebView is no longer available.")
      )
    if (port.isDestroyed) {
      return@withLock AppResult.Failure(UabError.Execution("Cannot resume recording: source WebView was destroyed."))
    }
    val res = captureBridge.setPaused(port, port.profileId, port.tabId, snap.sessionId, paused = false)
    if (res is AppResult.Failure) {
      // Re-install capture in case page navigated while paused.
      captureBridge.installCapture(port, port.profileId, port.tabId, snap.sessionId)
    }
    updateSnapshot(
      snap.copy(
        status = RecordingSessionStatus.RECORDING,
        statusMessage = "Recording resumed",
        errorMessage = null,
      )
    )
    startPollingLoop()
    AppResult.Success(Unit)
  }

  override suspend fun stopRecording(): AppResult<List<RecordedInteraction>> =
    when (val res = stopAndSaveRecording()) {
      is AppResult.Success -> AppResult.Success(res.value.actions.map { it.toLegacyInteraction() })
      is AppResult.Failure -> res
    }

  suspend fun stopAndSaveRecording(customName: String? = null): AppResult<RecordingDraft> = sessionMutex.withLock {
    val snap = _recordingSnapshot.value
    if (!snap.status.isActiveCapture() || snap.sessionId == null) {
      return@withLock AppResult.Failure(UabError.Validation("No active recording session to stop."))
    }

    updateSnapshot(snap.copy(status = RecordingSessionStatus.STOPPING, statusMessage = "Finalizing recording..."))
    stopPollingLoop()
    drainBoundPortLocked()

    val port = resolveBoundPort()
    if (port != null && !port.isDestroyed) {
      captureBridge.uninstallCapture(port, port.profileId, port.tabId)
    }
    switchGuard.clearActiveRecording()

    val finalActions = normalizer.flushPending()
    val now = System.currentTimeMillis()
    val finalName = customName?.trim()?.takeIf { it.isNotBlank() } ?: snap.recordingName.ifBlank {
      buildDefaultRecordingName(snap.startUrl, snap.startedAtMillis)
    }

    boundProfileId = null
    boundTabId = null
    normalizer.reset()

    // Mode 1: Continue recording into an existing visual workflow
    val targetWorkflowId = snap.appendToWorkflowId?.takeIf { it.isNotBlank() }
    if (targetWorkflowId != null) {
      val wfName = snap.appendTargetName?.takeIf { it.isNotBlank() } ?: finalName
      if (finalActions.isEmpty()) {
        val emptyDraft = RecordingDraft(
          id = "",
          name = wfName,
          profileId = snap.profileId,
          sourceTabId = snap.tabId.orEmpty(),
          startUrl = snap.startUrl,
          startTimestampMillis = snap.startedAtMillis,
          endTimestampMillis = now,
          status = RecordingSessionStatus.COMPLETED,
          actionCount = 0,
          createdAtMillis = snap.startedAtMillis,
          updatedAtMillis = now,
          actions = emptyList(),
        )
        updateSnapshot(
          ActiveRecordingSnapshot(
            status = RecordingSessionStatus.COMPLETED,
            profileId = activeProfileId,
            tabId = activeTabId,
            lastAppendedWorkflowId = targetWorkflowId,
            lastAppendedWorkflowStepCount = 0,
            statusMessage = "No new steps captured — workflow \"$wfName\" unchanged.",
          )
        )
        return@withLock AppResult.Success(emptyDraft)
      }

      val callback = onWorkflowRecordingCompleted
      if (callback == null) {
        val err = UabError.Execution("Workflow recording append handler is unavailable.")
        updateSnapshot(
          ActiveRecordingSnapshot(
            status = RecordingSessionStatus.ERROR,
            profileId = activeProfileId,
            tabId = activeTabId,
            errorMessage = err.message,
          )
        )
        return@withLock AppResult.Failure(err)
      }

      return@withLock when (val wfRes = callback.invoke(targetWorkflowId, finalActions)) {
        is AppResult.Success -> {
          val addedCount = wfRes.value
          updateSnapshot(
            ActiveRecordingSnapshot(
              status = RecordingSessionStatus.COMPLETED,
              profileId = activeProfileId,
              tabId = activeTabId,
              capturedActions = finalActions,
              lastAppendedWorkflowId = targetWorkflowId,
              lastAppendedWorkflowStepCount = addedCount,
              statusMessage = "Added +$addedCount recorded step(s) to workflow \"$wfName\"",
            )
          )
          AppResult.Success(
            RecordingDraft(
              id = "",
              name = wfName,
              profileId = snap.profileId,
              sourceTabId = snap.tabId.orEmpty(),
              startUrl = snap.startUrl,
              startTimestampMillis = snap.startedAtMillis,
              endTimestampMillis = now,
              status = RecordingSessionStatus.COMPLETED,
              actionCount = addedCount,
              createdAtMillis = snap.startedAtMillis,
              updatedAtMillis = now,
              actions = finalActions,
            )
          )
        }
        is AppResult.Failure -> {
          updateSnapshot(
            ActiveRecordingSnapshot(
              status = RecordingSessionStatus.ERROR,
              profileId = activeProfileId,
              tabId = activeTabId,
              errorMessage = wfRes.error.message,
            )
          )
          wfRes
        }
      }
    }

    // Mode 2: Continue recording into an existing automation flow draft
    val targetRecordingId = snap.appendToRecordingId?.takeIf { it.isNotBlank() }
    if (targetRecordingId != null) {
      val appendedResult = repository.appendActionsToRecording(targetRecordingId, finalActions)
      return@withLock when (appendedResult) {
        is AppResult.Success -> {
          val updatedDraft = appendedResult.value
          val msg = if (finalActions.isEmpty()) {
            "No new steps captured — kept \"${updatedDraft.name}\" (${updatedDraft.actionCount} steps)"
          } else {
            "Appended +${finalActions.size} step(s) to \"${updatedDraft.name}\" (${updatedDraft.actionCount} total)"
          }
          updateSnapshot(
            ActiveRecordingSnapshot(
              status = RecordingSessionStatus.COMPLETED,
              profileId = activeProfileId,
              tabId = activeTabId,
              capturedActions = updatedDraft.actions,
              lastCompletedRecordingId = updatedDraft.id,
              statusMessage = msg,
            )
          )
          appendedResult
        }
        is AppResult.Failure -> {
          updateSnapshot(
            ActiveRecordingSnapshot(
              status = RecordingSessionStatus.ERROR,
              profileId = activeProfileId,
              tabId = activeTabId,
              errorMessage = appendedResult.error.message,
            )
          )
          appendedResult
        }
      }
    }

    // Mode 3: Save as a brand-new recording draft
    val draft = RecordingDraft(
      id = snap.sessionId,
      name = finalName,
      description = "Recorded on ${UrlNormalizer.extractHost(snap.startUrl)}",
      profileId = snap.profileId,
      sourceTabId = snap.tabId.orEmpty(),
      startUrl = snap.startUrl,
      startTimestampMillis = snap.startedAtMillis,
      endTimestampMillis = now,
      status = RecordingSessionStatus.COMPLETED,
      actionCount = finalActions.size,
      createdAtMillis = snap.startedAtMillis,
      updatedAtMillis = now,
      actions = finalActions,
    )

    val savedResult = repository.saveRecordingDraft(draft)

    when (savedResult) {
      is AppResult.Success -> {
        updateSnapshot(
          ActiveRecordingSnapshot(
            status = RecordingSessionStatus.COMPLETED,
            profileId = activeProfileId,
            tabId = activeTabId,
            capturedActions = savedResult.value.actions,
            lastCompletedRecordingId = savedResult.value.id,
            statusMessage = "Saved \"${savedResult.value.name}\" (${savedResult.value.actionCount} steps)",
          )
        )
        savedResult
      }
      is AppResult.Failure -> {
        updateSnapshot(
          ActiveRecordingSnapshot(
            status = RecordingSessionStatus.ERROR,
            profileId = activeProfileId,
            tabId = activeTabId,
            errorMessage = savedResult.error.message,
          )
        )
        savedResult
      }
    }
  }

  suspend fun cancelRecording(): AppResult<Unit> = sessionMutex.withLock {
    val snap = _recordingSnapshot.value
    if (!snap.status.isActiveCapture()) {
      updateSnapshot(ActiveRecordingSnapshot(profileId = activeProfileId, tabId = activeTabId))
      return@withLock AppResult.Success(Unit)
    }
    stopPollingLoop()
    val port = resolveBoundPort()
    if (port != null && !port.isDestroyed) {
      captureBridge.uninstallCapture(port, port.profileId, port.tabId)
    }
    switchGuard.clearActiveRecording()
    boundProfileId = null
    boundTabId = null
    normalizer.reset()
    updateSnapshot(
      ActiveRecordingSnapshot(
        status = RecordingSessionStatus.CANCELLED,
        profileId = activeProfileId,
        tabId = activeTabId,
        statusMessage = "Recording cancelled",
      )
    )
    AppResult.Success(Unit)
  }

  /**
   * Manually polls captured events from the bound WebView. Useful on interaction hints and in tests.
   */
  suspend fun drainBoundPortOnce(): List<RecordedActionRecord> = sessionMutex.withLock {
    drainBoundPortLocked()
  }

  override suspend fun clear() {
    cancelRecording()
    updateSnapshot(ActiveRecordingSnapshot(profileId = activeProfileId, tabId = activeTabId))
  }

  fun dismissStatusOrError() {
    val snap = _recordingSnapshot.value
    if (!snap.status.isActiveCapture()) {
      updateSnapshot(
        snap.copy(
          status = RecordingSessionStatus.IDLE,
          statusMessage = null,
          errorMessage = null,
        )
      )
    }
  }

  // -------------------- Internal Helpers --------------------

  private suspend fun drainBoundPortLocked(): List<RecordedActionRecord> {
    val snap = _recordingSnapshot.value
    val sessionId = snap.sessionId ?: return emptyList()
    if (snap.status != RecordingSessionStatus.RECORDING && snap.status != RecordingSessionStatus.STOPPING) {
      return snap.capturedActions
    }
    val port = resolveBoundPort() ?: return snap.capturedActions
    if (port.isDestroyed || !port.isJavaScriptEnabled) return snap.capturedActions

    val drainResult = captureBridge.drainCapturedEvents(
      port = port,
      profileId = port.profileId,
      tabId = port.tabId,
      sessionId = sessionId,
    )
    if (drainResult is AppResult.Success) {
      val batch = drainResult.value
      if (batch.events.isNotEmpty()) {
        val updatedActions = normalizer.processEvents(sessionId, batch.events)
        updateSnapshot(
          _recordingSnapshot.value.copy(
            capturedActions = updatedActions,
          )
        )
        return updatedActions
      }
    }
    return _recordingSnapshot.value.capturedActions
  }

  private suspend fun reinstallCaptureAfterNavigation(
    profileId: String,
    tabId: String,
    sessionId: String,
    startPaused: Boolean,
  ) = sessionMutex.withLock {
    val snap = _recordingSnapshot.value
    if (snap.sessionId != sessionId || boundProfileId != profileId || boundTabId != tabId) return@withLock
    if (!snap.status.isActiveCapture()) return@withLock
    val port = portProvider?.getPort(profileId, tabId) ?: return@withLock
    if (port.isDestroyed || !port.isJavaScriptEnabled) return@withLock

    val installed = captureBridge.installCapture(port, profileId, tabId, sessionId)
    if (installed is AppResult.Success && startPaused) {
      captureBridge.setPaused(port, profileId, tabId, sessionId, paused = true)
    }
  }

  private suspend fun rebindCapturePortLocked(
    profileId: String,
    tabId: String,
    sessionId: String,
    startPaused: Boolean,
  ) {
    val port = portProvider?.getPort(profileId, tabId) ?: return
    if (port.isDestroyed || !port.isJavaScriptEnabled) return
    val portUrl = port.currentUrl
    if (portUrl.isBlank() || portUrl == UrlNormalizer.INTERNAL_HOME_URL || portUrl == "about:blank") return
    val installed = captureBridge.installCapture(port, profileId, tabId, sessionId)
    if (installed is AppResult.Success && startPaused) {
      captureBridge.setPaused(port, profileId, tabId, sessionId, paused = true)
    }
  }

  private suspend fun finalizeOnLifecycleInterruption(
    reason: String,
    saveDraft: Boolean,
  ) = sessionMutex.withLock {
    val snap = _recordingSnapshot.value
    if (!snap.status.isActiveCapture()) return@withLock
    stopPollingLoop()
    val port = resolveBoundPort()
    if (port != null && !port.isDestroyed) {
      runCatching { captureBridge.uninstallCapture(port, port.profileId, port.tabId) }
    }
    switchGuard.clearActiveRecording()
    val finalActions = normalizer.flushPending()
    var savedId: String? = null
    var savedWorkflowId: String? = null
    var savedWorkflowCount = 0
    if (saveDraft && snap.sessionId != null && finalActions.isNotEmpty()) {
      val targetWorkflowId = snap.appendToWorkflowId?.takeIf { it.isNotBlank() }
      val targetRecordingId = snap.appendToRecordingId?.takeIf { it.isNotBlank() }
      if (targetWorkflowId != null && onWorkflowRecordingCompleted != null) {
        val wfRes = onWorkflowRecordingCompleted.invoke(targetWorkflowId, finalActions)
        if (wfRes is AppResult.Success) {
          savedWorkflowId = targetWorkflowId
          savedWorkflowCount = wfRes.value
        }
      } else if (targetRecordingId != null) {
        val appended = repository.appendActionsToRecording(targetRecordingId, finalActions)
        if (appended is AppResult.Success) {
          savedId = appended.value.id
        }
      } else {
        val now = System.currentTimeMillis()
        val draft = RecordingDraft(
          id = snap.sessionId,
          name = snap.recordingName.ifBlank { buildDefaultRecordingName(snap.startUrl, snap.startedAtMillis) },
          description = reason,
          profileId = snap.profileId,
          sourceTabId = snap.tabId.orEmpty(),
          startUrl = snap.startUrl,
          startTimestampMillis = snap.startedAtMillis,
          endTimestampMillis = now,
          status = RecordingSessionStatus.COMPLETED,
          actionCount = finalActions.size,
          createdAtMillis = snap.startedAtMillis,
          updatedAtMillis = now,
          actions = finalActions,
        )
        val saved = repository.saveRecordingDraft(draft)
        if (saved is AppResult.Success) {
          savedId = saved.value.id
        }
      }
    }
    boundProfileId = null
    boundTabId = null
    normalizer.reset()
    updateSnapshot(
      ActiveRecordingSnapshot(
        status = if (savedId != null || savedWorkflowId != null) {
          RecordingSessionStatus.COMPLETED
        } else {
          RecordingSessionStatus.CANCELLED
        },
        profileId = activeProfileId,
        tabId = activeTabId,
        capturedActions = finalActions,
        lastCompletedRecordingId = savedId,
        lastAppendedWorkflowId = savedWorkflowId,
        lastAppendedWorkflowStepCount = savedWorkflowCount,
        statusMessage = reason,
      )
    )
  }

  private fun startPollingLoop() {
    pollJob?.cancel()
    if (pollIntervalMillis <= 0L) {
      pollJob = null
      return
    }
    pollJob = scope.launch {
      while (isActive) {
        delay(pollIntervalMillis)
        if (_recordingSnapshot.value.status != RecordingSessionStatus.RECORDING) break
        drainBoundPortOnce()
      }
    }
  }

  private fun stopPollingLoop() {
    pollJob?.cancel()
    pollJob = null
  }

  private fun resolveActiveWebPort(): AppResult<InspectionWebViewPort> {
    val profileId = activeProfileId
    val tabId = activeTabId
    if (profileId.isBlank() || tabId.isNullOrBlank()) {
      return AppResult.Failure(UabError.Validation("No active browser tab available."))
    }
    if (activeTabUrl == UrlNormalizer.INTERNAL_HOME_URL || activeTabUrl.isBlank()) {
      return AppResult.Failure(UabError.Validation("Open a website first — UAB Start Page cannot be recorded or visually selected."))
    }
    val port = portProvider?.getPort(profileId, tabId)
      ?: return AppResult.Failure(UabError.Validation("Active webpage WebView is not ready yet."))
    if (port.isDestroyed) {
      return AppResult.Failure(UabError.Execution("Active WebView has been destroyed."))
    }
    if (!port.isJavaScriptEnabled) {
      return AppResult.Failure(UabError.Validation("Enable JavaScript in Settings to use Visual Element Selection and Recording."))
    }
    return AppResult.Success(port)
  }

  private fun resolveBoundPort(): InspectionWebViewPort? {
    val pId = boundProfileId ?: return null
    val tId = boundTabId ?: return null
    return portProvider?.getPort(pId, tId)
  }

  private fun boundOrActiveMatches(profileId: String, tabId: String): Boolean =
    (activeProfileId == profileId && activeTabId == tabId) ||
      (boundProfileId == profileId && boundTabId == tabId)

  private fun updateSnapshot(snapshot: ActiveRecordingSnapshot) {
    _recordingSnapshot.value = snapshot
    _legacyState.value = snapshot.status.toLegacyState()
  }

  private fun buildDefaultRecordingName(url: String, timestampMillis: Long): String {
    val host = UrlNormalizer.extractHost(url).ifBlank { "Webpage" }
    val stamp = SimpleDateFormat("HH:mm", Locale.US).format(Date(timestampMillis))
    return "$host ($stamp)".take(RecordingValidator.MAX_RECORDING_NAME_LENGTH)
  }
}
