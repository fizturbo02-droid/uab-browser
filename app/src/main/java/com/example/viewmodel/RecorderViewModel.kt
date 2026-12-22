package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.uab.browser.BrowserEngine
import com.uab.browser.BrowserTabState
import com.uab.conditions.ConditionDefinition
import com.uab.conditions.ConditionExpressionParser
import com.uab.conditions.ConditionValidator
import com.uab.conditions.ConditionValueType
import com.uab.core.AppResult
import com.uab.extraction.VariableDataType
import com.uab.extraction.VariableManager
import com.uab.inspector.SelectorType
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileManager
import com.uab.core.UrlNormalizer
import com.uab.recorder.ActiveRecordingSnapshot
import com.uab.recorder.ElementReidentificationResult
import com.uab.recorder.ElementReidentifier
import com.uab.recorder.ProfileSwitchTargetMode
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionRepository
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecordingDraft
import com.uab.recorder.RecordingSessionManager
import com.uab.recorder.SerializedSelector
import com.uab.recorder.TabSwitchTargetMode
import com.uab.recorder.VisualSelectionState
import com.uab.storage.entities.BookmarkEntity
import com.uab.workflow.WorkflowSerializer
import com.uab.workflow.WorkflowVariableOperation
import com.uab.workflow.WorkflowVariableOperationType
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AvailableConditionVariableHint(
  val name: String,
  val valueType: ConditionValueType? = null,
  val scopeLabel: String = "Variable",
)

enum class SlideDirection(val displayName: String) {
  TO_ELEMENT("Scroll To Element"),
  DOWN("Slide Down"),
  UP("Slide Up"),
  RIGHT("Slide Right"),
  LEFT("Slide Left"),
}

data class CopiedElementItem(
  val id: String,
  val target: RecordedTargetMetadata,
  val pageUrl: String,
  val displayLabel: String,
  val categoryLabel: String,
  val selectorPreview: String,
  val copiedAtMillis: Long,
)

data class FlexibleStepSpec(
  val actionType: RecordedActionType,
  val target: RecordedTargetMetadata? = null,
  val manualSelector: String = "",
  val manualSelectorType: SelectorType = SelectorType.CSS,
  val inputText: String = "",
  val slideDirection: SlideDirection = SlideDirection.TO_ELEMENT,
  val scrollDistancePx: Float = 520f,
  val waitTimeoutMillis: Long = 5_000L,
  val selectOptionLabel: String = "",
  val checkboxChecked: Boolean = true,
  val keyName: String = "Enter",
  val keyModifiers: List<String> = emptyList(),
  val keyRepeatCount: Int = 1,
  val labelName: String = "",
  val targetLabelName: String = "",
  val loopCount: Int = 3,
  val loopIndexVariable: String = "",
  val jobRecordingId: String = "",
  val jobName: String = "",
  val jobRepeatCount: Int = 1,
  val delayMillis: Long = 1_000L,
  val navigateUrl: String = "",
  val variableName: String = "",
  val variableValue: String = "",
  val commentText: String = "",
  val profileSwitchMode: ProfileSwitchTargetMode = ProfileSwitchTargetMode.NEXT_PROFILE,
  val targetProfileId: String = "",
  val targetProfileName: String = "",
  val targetProfileNumber: Int? = null,
  val targetProfileNumberExpression: String = "",
  val switchProfileWrapAround: Boolean = true,
  val switchConditionDefinition: ConditionDefinition? = null,
  val switchPostNavigateUrl: String = "",
  val tabSwitchMode: TabSwitchTargetMode = TabSwitchTargetMode.SPECIFIC_NUMBER,
  val targetTabNumber: Int? = null,
  val targetTabNumberExpression: String = "",
  val switchTabWrapAround: Boolean = true,
  val targetBookmarkId: String = "",
  val targetBookmarkTitle: String = "",
  val targetBookmarkNumber: Int? = null,
  val targetBookmarkNumberExpression: String = "",
  val openBookmarkInNewTab: Boolean = false,
  val downloadDecision: com.uab.recorder.DownloadConfirmDecision = com.uab.recorder.DownloadConfirmDecision.APPROVE,
  val downloadFilenamePattern: String = "",
  val downloadAcknowledgeDanger: Boolean = false,
  val dialogType: String = "CONFIRM",
  val dialogDecision: com.uab.recorder.JsDialogActionDecision = com.uab.recorder.JsDialogActionDecision.CONFIRM,
  val dialogPromptText: String = "",
  val dialogMessageContains: String = "",
  val permissionDecision: com.uab.recorder.PermissionActionDecision = com.uab.recorder.PermissionActionDecision.ALLOW,
  val permissionTypes: List<String> = emptyList(),
  val uploadVaultId: String = "",
  val uploadVaultName: String = "",
  val uploadSelectionMode: com.uab.recorder.VaultUploadSelectionMode = com.uab.recorder.VaultUploadSelectionMode.LATEST,
  val uploadFilePattern: String = "",
  val uploadMaxFiles: Int = 1,
  val browserActionType: com.uab.recorder.BrowserNavigationActionType = com.uab.recorder.BrowserNavigationActionType.BACK,
  val userAgentMode: String = "DESKTOP",
  val customDescription: String = "",
  val smartObjectHint: String = "",
  val insertAtIndex: Int? = null,
)

data class RecorderUiState(
  val activeProfileId: String = "",
  val activeProfileName: String = "Default",
  val activeProfileNumber: Int = 1,
  val availableProfiles: List<BrowserProfile> = emptyList(),
  val activeProfileTabs: List<BrowserTabState> = emptyList(),
  val universalBookmarks: List<BookmarkEntity> = emptyList(),
  val activePageUrl: String = "",
  val isOnWebPage: Boolean = false,
  val recordingSnapshot: ActiveRecordingSnapshot = ActiveRecordingSnapshot(),
  val visualSelection: VisualSelectionState = VisualSelectionState(),
  val lastConfirmedTarget: RecordedTargetMetadata? = null,
  val copiedElement: CopiedElementItem? = null,
  val copiedElementsHistory: List<CopiedElementItem> = emptyList(),
  val pickForWorkspaceReturnPending: Boolean = false,
  val showAllProfiles: Boolean = true,
  val savedRecordings: List<RecordingDraft> = emptyList(),
  val openDraft: RecordingDraft? = null,
  val inspectedAction: RecordedActionRecord? = null,
  val availableConditionVariables: List<AvailableConditionVariableHint> = emptyList(),
  val validationResults: Map<String, ElementReidentificationResult> = emptyMap(),
  val validatingActionId: String? = null,
  val feedbackMessage: String? = null,
  val errorMessage: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class RecorderViewModel(
  private val sessionManager: RecordingSessionManager,
  private val repository: RecordedActionRepository,
  private val reidentifier: ElementReidentifier,
  private val browserEngine: BrowserEngine,
  private val profileManager: ProfileManager,
  private val variableManager: VariableManager? = null,
) : ViewModel() {

  private val _showAllProfiles = MutableStateFlow(true)
  private val _openRecordingId = MutableStateFlow<String?>(null)
  private val _inspectedActionId = MutableStateFlow<String?>(null)
  private val _lastConfirmedTarget = MutableStateFlow<RecordedTargetMetadata?>(null)
  private val _copiedElement = MutableStateFlow<CopiedElementItem?>(null)
  private val _copiedElementsHistory = MutableStateFlow<List<CopiedElementItem>>(emptyList())
  private val _pickForWorkspaceReturnPending = MutableStateFlow(false)
  private val _validationResults = MutableStateFlow<Map<String, ElementReidentificationResult>>(emptyMap())
  private val _validatingActionId = MutableStateFlow<String?>(null)
  private val _feedbackMessage = MutableStateFlow<String?>(null)
  private val _errorMessage = MutableStateFlow<String?>(null)

  private val savedRecordingsFlow = combine(
    browserEngine.activeProfileId,
    _showAllProfiles,
  ) { profileId, showAll ->
    profileId to showAll
  }.flatMapLatest { (profileId, showAll) ->
    if (showAll || profileId.isBlank()) {
      repository.observeAllRecordings()
    } else {
      repository.observeRecordingsForProfile(profileId)
    }
  }

  private val openDraftFlow = _openRecordingId.flatMapLatest { id ->
    if (id.isNullOrBlank()) flowOf(null) else repository.observeRecordingDraft(id)
  }

  private data class EditorSlice(
    val showAllProfiles: Boolean,
    val savedRecordings: List<RecordingDraft>,
    val openDraft: RecordingDraft?,
    val inspectedActionId: String?,
    val lastConfirmedTarget: RecordedTargetMetadata?,
  )

  private val editorSliceFlow = combine(
    _showAllProfiles,
    savedRecordingsFlow,
    openDraftFlow,
    _inspectedActionId,
    _lastConfirmedTarget,
  ) { showAll, saved, open, inspectedId, confirmed ->
    EditorSlice(showAll, saved, open, inspectedId, confirmed)
  }

  private data class ValidationAndFeedbackSlice(
    val validations: Map<String, ElementReidentificationResult>,
    val validatingId: String?,
    val feedback: String?,
    val error: String?,
  )

  private val userDefinedVariablesFlow =
    variableManager?.observeAllUserDefinedVariables() ?: flowOf(emptyList())

  private val feedbackSliceFlow = combine(
    _validationResults,
    _validatingActionId,
    _feedbackMessage,
    _errorMessage,
  ) { validations, validatingId, feedback, error ->
    ValidationAndFeedbackSlice(validations, validatingId, feedback, error)
  }

  private data class ClipboardSlice(
    val copiedElement: CopiedElementItem?,
    val copiedHistory: List<CopiedElementItem>,
    val pickReturnPending: Boolean,
  )

  private val clipboardSliceFlow = combine(
    _copiedElement,
    _copiedElementsHistory,
    _pickForWorkspaceReturnPending,
  ) { copied, history, pickReturn ->
    ClipboardSlice(copied, history, pickReturn)
  }

  private val browserResourcesFlow = combine(
    browserEngine.tabs,
    browserEngine.bookmarks,
  ) { tabs, bookmarks ->
    tabs to bookmarks
  }

  val uiState: StateFlow<RecorderUiState> = combine(
    browserEngine.activeTab,
    profileManager.activeProfile,
    sessionManager.recordingSnapshot,
    sessionManager.visualSelection,
    editorSliceFlow,
    feedbackSliceFlow,
    userDefinedVariablesFlow,
    clipboardSliceFlow,
    profileManager.profiles,
    browserResourcesFlow,
  ) { flows ->
    val activeTab = flows[0] as BrowserTabState?
    val activeProfile = flows[1] as BrowserProfile?
    val recordingSnap = flows[2] as ActiveRecordingSnapshot
    val visualSel = flows[3] as VisualSelectionState
    val editor = flows[4] as EditorSlice
    val fb = flows[5] as ValidationAndFeedbackSlice
    @Suppress("UNCHECKED_CAST")
    val userVariables = flows[6] as List<com.uab.extraction.UabVariable>
    val clip = flows[7] as ClipboardSlice
    @Suppress("UNCHECKED_CAST")
    val allProfiles = (flows[8] as List<BrowserProfile>).sortedBy { it.profileNumber }
    @Suppress("UNCHECKED_CAST")
    val browserRes = flows[9] as Pair<List<BrowserTabState>, List<BookmarkEntity>>

    val inspectedAction = editor.openDraft?.actions?.firstOrNull { it.id == editor.inspectedActionId }
    val availableVars = buildAvailableConditionVariables(editor.openDraft, userVariables)

    RecorderUiState(
      activeProfileId = activeProfile?.id ?: browserEngine.activeProfileId.value,
      activeProfileName = activeProfile?.profileName ?: "Default",
      activeProfileNumber = activeProfile?.profileNumber ?: 1,
      availableProfiles = allProfiles,
      activeProfileTabs = browserRes.first,
      universalBookmarks = browserRes.second,
      activePageUrl = activeTab?.url.orEmpty(),
      isOnWebPage = activeTab != null && !activeTab.isHomePage && activeTab.error == null,
      recordingSnapshot = recordingSnap,
      visualSelection = visualSel,
      lastConfirmedTarget = editor.lastConfirmedTarget,
      copiedElement = clip.copiedElement,
      copiedElementsHistory = clip.copiedHistory,
      pickForWorkspaceReturnPending = clip.pickReturnPending,
      showAllProfiles = editor.showAllProfiles,
      savedRecordings = editor.savedRecordings,
      openDraft = editor.openDraft,
      inspectedAction = inspectedAction,
      availableConditionVariables = availableVars,
      validationResults = fb.validations,
      validatingActionId = fb.validatingId,
      feedbackMessage = fb.feedback ?: recordingSnap.statusMessage,
      errorMessage = fb.error ?: recordingSnap.errorMessage ?: visualSel.errorMessage,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5_000L),
    initialValue = RecorderUiState(),
  )

  // -------------------- Visual Selection Actions --------------------

  fun toggleVisualSelectionMode() {
    clearMessages()
    viewModelScope.launch {
      if (uiState.value.visualSelection.isActive) {
        sessionManager.exitVisualSelectionMode(clearHighlight = true)
      } else {
        when (val res = sessionManager.enterVisualSelectionMode()) {
          is AppResult.Failure -> _errorMessage.value = res.error.message
          is AppResult.Success -> Unit
        }
      }
    }
  }

  fun exitVisualSelectionMode() {
    clearMessages()
    viewModelScope.launch {
      sessionManager.exitVisualSelectionMode(clearHighlight = true)
    }
  }

  fun onWebViewTappedInSelectionMode(normalizedX: Float, normalizedY: Float) {
    clearMessages()
    viewModelScope.launch {
      when (val res = sessionManager.selectElementAtNormalizedPoint(normalizedX, normalizedY)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> Unit
      }
    }
  }

  fun selectParentElement() {
    viewModelScope.launch {
      when (val res = sessionManager.selectParentElement()) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> Unit
      }
    }
  }

  fun selectChildElement(childIndex: Int) {
    viewModelScope.launch {
      when (val res = sessionManager.selectChildElement(childIndex)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> Unit
      }
    }
  }

  fun toggleSelectionHighlight() {
    viewModelScope.launch {
      sessionManager.toggleSelectionHighlight()
    }
  }

  fun confirmVisualSelection(addWaitToOpenDraft: Boolean = false) {
    clearMessages()
    viewModelScope.launch {
      val pageUrl = uiState.value.visualSelection.pageUrl.ifBlank { uiState.value.activePageUrl }
      when (val res = sessionManager.confirmVisualSelection()) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          val target = res.value
          _lastConfirmedTarget.value = target
          val draftId = _openRecordingId.value ?: uiState.value.recordingSnapshot.lastCompletedRecordingId
          if (addWaitToOpenDraft && !draftId.isNullOrBlank()) {
            when (val waitRes = repository.addManualWaitForElement(draftId, target, pageUrl)) {
              is AppResult.Success -> _feedbackMessage.value = "Added Wait For Element (${target.preferredDisplayLabel()}) to draft."
              is AppResult.Failure -> _errorMessage.value = waitRes.error.message
            }
          } else {
            _feedbackMessage.value = "Selected ${target.preferredDisplayLabel()} — normal webpage browsing resumed."
          }
        }
      }
    }
  }

  fun cancelVisualSelection() {
    clearMessages()
    _pickForWorkspaceReturnPending.value = false
    viewModelScope.launch {
      sessionManager.cancelVisualSelection()
    }
  }

  // -------------------- Element Clipboard & Workspace Connection --------------------

  fun startPickElementFromWorkspace() {
    clearMessages()
    _pickForWorkspaceReturnPending.value = true
    viewModelScope.launch {
      if (uiState.value.isOnWebPage && !uiState.value.visualSelection.isActive) {
        when (val res = sessionManager.enterVisualSelectionMode()) {
          is AppResult.Failure -> _errorMessage.value = res.error.message
          is AppResult.Success -> _feedbackMessage.value = "Tap any webpage element to copy or add to your automation."
        }
      } else if (!uiState.value.isOnWebPage) {
        _feedbackMessage.value = "Open a webpage, then tap Select Element to pick a target for your automation."
      }
    }
  }

  fun clearPickForWorkspaceFlag() {
    _pickForWorkspaceReturnPending.value = false
  }

  fun copyVisualSelectionToClipboard(exitSelectionAfterCopy: Boolean = false): CopiedElementItem? {
    val element = uiState.value.visualSelection.selectedElement ?: return null
    val pageUrl = uiState.value.visualSelection.pageUrl.ifBlank { uiState.value.activePageUrl }
    val target = RecordedTargetMetadata.fromInspectedElement(element)
    val item = pushCopiedTarget(target, pageUrl)
    _feedbackMessage.value = "Copied \"${item.displayLabel}\" to Element Clipboard. Ready to paste into any step."
    if (exitSelectionAfterCopy) {
      viewModelScope.launch {
        sessionManager.exitVisualSelectionMode(clearHighlight = true)
      }
    }
    return item
  }

  fun copyTargetToClipboard(target: RecordedTargetMetadata, pageUrl: String = "") {
    if (target.allCandidateSelectors().isEmpty()) {
      _errorMessage.value = "This step has no DOM element selector to copy."
      return
    }
    val item = pushCopiedTarget(target, pageUrl.ifBlank { uiState.value.activePageUrl })
    _feedbackMessage.value = "Copied \"${item.displayLabel}\" to Element Clipboard."
  }

  fun selectCopiedElement(itemId: String) {
    val found = _copiedElementsHistory.value.firstOrNull { it.id == itemId } ?: return
    _copiedElement.value = found
    _lastConfirmedTarget.value = found.target
  }

  fun clearCopiedElement() {
    _copiedElement.value = null
  }

  private fun pushCopiedTarget(target: RecordedTargetMetadata, pageUrl: String): CopiedElementItem {
    val selectorPreview = target.primarySelector?.value
      ?: target.alternativeSelectors.firstOrNull()?.value
      ?: target.tagName.takeIf { it.isNotBlank() }?.let { "<$it>" }
      ?: "(selector)"
    val item = CopiedElementItem(
      id = UUID.randomUUID().toString(),
      target = target,
      pageUrl = pageUrl,
      displayLabel = target.preferredDisplayLabel(),
      categoryLabel = target.elementCategory.lowercase().replaceFirstChar { it.uppercase() },
      selectorPreview = selectorPreview,
      copiedAtMillis = System.currentTimeMillis(),
    )
    _copiedElement.value = item
    _lastConfirmedTarget.value = target
    val existing = _copiedElementsHistory.value.filterNot {
      it.selectorPreview == item.selectorPreview && it.displayLabel == item.displayLabel
    }
    _copiedElementsHistory.value = (listOf(item) + existing).take(10)
    return item
  }

  fun createNewFlowDraft(name: String, description: String = "", startUrl: String? = null) {
    clearMessages()
    val profileId = uiState.value.activeProfileId.ifBlank { browserEngine.activeProfileId.value }
    val rawStartUrl = startUrl?.trim()?.takeIf { it.isNotBlank() }
      ?: uiState.value.activePageUrl.takeIf { it != UrlNormalizer.INTERNAL_HOME_URL }.orEmpty()
    val normalizedStartUrl = if (rawStartUrl.isBlank()) {
      ""
    } else {
      UrlNormalizer.normalizeStartUrl(rawStartUrl) ?: run {
        _errorMessage.value = "Enter a valid full website address starting with https:// or http://."
        return
      }
    }
    val effectiveName = name.trim().ifBlank {
      val host = UrlNormalizer.extractHost(normalizedStartUrl).takeIf { it.isNotBlank() && it != "Start Page" }
      if (host != null) "$host Automation" else "New Automation Flow"
    }
    viewModelScope.launch {
      when (
        val res = repository.createEmptyDraft(
          profileId = profileId,
          name = effectiveName,
          startUrl = normalizedStartUrl,
          description = description,
          sourceTabId = browserEngine.activeTabId.value,
        )
      ) {
        is AppResult.Success -> {
          _openRecordingId.value = res.value.id
          _feedbackMessage.value = "Created flow \"${res.value.name}\"."
        }
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun updateRecordingStartUrl(recordingId: String, rawStartUrl: String) {
    clearMessages()
    viewModelScope.launch {
      when (val res = repository.updateStartUrl(recordingId, rawStartUrl)) {
        is AppResult.Success -> {
          _feedbackMessage.value = if (res.value.isBlank()) {
            "Cleared start website address."
          } else {
            "Start website saved: ${res.value}"
          }
        }
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun addActionFromVisualSelection(
    actionType: RecordedActionType,
    inputText: String = "",
    slideDirection: SlideDirection = SlideDirection.TO_ELEMENT,
    scrollDistancePx: Float = 520f,
    waitTimeoutMillis: Long = 5_000L,
    selectOptionLabel: String = "",
    checkboxChecked: Boolean = true,
    keyName: String = "Enter",
    keyModifiers: List<String> = emptyList(),
    keyRepeatCount: Int = 1,
    customDescription: String = "",
    onCompleted: (() -> Unit)? = null,
  ) {
    clearMessages()
    val element = uiState.value.visualSelection.selectedElement
    if (element == null) {
      _errorMessage.value = "No element selected."
      return
    }
    val pageUrl = uiState.value.visualSelection.pageUrl.ifBlank { uiState.value.activePageUrl }
    val target = RecordedTargetMetadata.fromInspectedElement(element)
    pushCopiedTarget(target, pageUrl)
    viewModelScope.launch {
      sessionManager.exitVisualSelectionMode(clearHighlight = true)
      _pickForWorkspaceReturnPending.value = false
      val targetDraftId = _openRecordingId.value ?: uiState.value.recordingSnapshot.lastCompletedRecordingId
      addFlexibleActionInternal(
        recordingId = targetDraftId,
        actionType = actionType,
        target = target,
        pageUrl = pageUrl,
        inputText = inputText,
        slideDirection = slideDirection,
        scrollDistancePx = scrollDistancePx,
        waitTimeoutMillis = waitTimeoutMillis,
        selectOptionLabel = selectOptionLabel,
        checkboxChecked = checkboxChecked,
        keyName = keyName,
        keyModifiers = keyModifiers,
        keyRepeatCount = keyRepeatCount,
        customDescription = customDescription,
        autoCreateDraftIfMissing = true,
        onCompleted = onCompleted,
      )
    }
  }

  fun addFlexibleStep(
    recordingId: String?,
    spec: FlexibleStepSpec,
    autoCreateDraftIfMissing: Boolean = true,
    onCompleted: (() -> Unit)? = null,
  ) {
    clearMessages()
    val pageUrl = uiState.value.openDraft?.startUrl?.ifBlank { uiState.value.activePageUrl }
      ?: uiState.value.activePageUrl
    val trimmedSelector = spec.manualSelector.trim()
    val trimmedHint = spec.smartObjectHint.trim()
    val semanticLabel = trimmedHint.ifBlank { spec.customDescription.trim() }
    val baseTarget = when {
      spec.actionType.isFlowControlOrUtility() -> RecordedTargetMetadata(
        tagName = spec.actionType.name.lowercase(),
        accessibleName = spec.actionType.displayName,
      )
      spec.target != null && (trimmedSelector.isBlank() || trimmedSelector == spec.target.primarySelector?.value) -> spec.target
      trimmedSelector.isNotBlank() -> RecordedTargetMetadata(
        primarySelector = SerializedSelector(
          type = spec.manualSelectorType.name,
          value = trimmedSelector,
          confidence = 0.85f,
          frameId = "main",
        ),
        accessibleName = semanticLabel.takeIf { it.isNotBlank() },
        sanitizedText = semanticLabel,
      )
      spec.target != null -> spec.target
      spec.actionType == RecordedActionType.SCROLL -> RecordedTargetMetadata(tagName = "window", accessibleName = "Page")
      spec.actionType == RecordedActionType.KEY_PRESS -> RecordedTargetMetadata(tagName = "document", accessibleName = "Active Element")
      else -> _copiedElement.value?.target ?: _lastConfirmedTarget.value ?: RecordedTargetMetadata()
    }
    val resolvedTarget = if (!spec.actionType.isFlowControlOrUtility() && trimmedHint.isNotBlank()) {
      baseTarget.copy(
        accessibleName = trimmedHint,
        sanitizedText = baseTarget.sanitizedText.ifBlank { trimmedHint },
      )
    } else {
      baseTarget
    }

    viewModelScope.launch {
      var resolvedDraftId = recordingId?.takeIf { it.isNotBlank() }
      if (resolvedDraftId == null && autoCreateDraftIfMissing) {
        val profileId = uiState.value.activeProfileId.ifBlank { browserEngine.activeProfileId.value }
        val host = UrlNormalizer.extractHost(pageUrl).takeIf { it.isNotBlank() && it != "Start Page" }
        val autoName = if (host != null) "$host Flow" else "New Automation Flow"
        when (
          val created = repository.createEmptyDraft(
            profileId = profileId,
            name = autoName,
            startUrl = pageUrl,
            sourceTabId = browserEngine.activeTabId.value,
          )
        ) {
          is AppResult.Success -> {
            resolvedDraftId = created.value.id
            _openRecordingId.value = created.value.id
          }
          is AppResult.Failure -> {
            _errorMessage.value = created.error.message
            return@launch
          }
        }
      }
      if (resolvedDraftId == null) {
        _errorMessage.value = "Create or open an automation flow first."
        return@launch
      }

      if (spec.actionType == RecordedActionType.LOOP_START) {
        when (
          val res = repository.addLoopBlock(
            recordingId = resolvedDraftId,
            loopCount = spec.loopCount,
            loopIndexVariable = spec.loopIndexVariable.trim().takeIf { it.isNotBlank() },
            pageUrl = pageUrl,
            customDescription = spec.customDescription.trim().takeIf { it.isNotBlank() },
            insertAtIndex = spec.insertAtIndex,
          )
        ) {
          is AppResult.Success -> {
            _openRecordingId.value = resolvedDraftId
            _feedbackMessage.value = "Added loop block at #${res.value.first.sequenceNumber}–#${res.value.second.sequenceNumber}."
            onCompleted?.invoke()
          }
          is AppResult.Failure -> _errorMessage.value = res.error.message
        }
        return@launch
      }

      val safeDistance = spec.scrollDistancePx.coerceIn(120f, 3000f)
      val payload = when (spec.actionType) {
        RecordedActionType.INPUT, RecordedActionType.TEXT_CHANGE -> RecordedActionPayload(
          pageUrl = pageUrl,
          inputText = if (resolvedTarget.isSensitiveField) null else spec.inputText,
          isValueRedacted = resolvedTarget.isSensitiveField,
        )
        RecordedActionType.SCROLL -> when (spec.slideDirection) {
          SlideDirection.TO_ELEMENT -> RecordedActionPayload(
            pageUrl = pageUrl,
            scrollDirection = "TO_ELEMENT",
          )
          SlideDirection.DOWN -> RecordedActionPayload(
            pageUrl = pageUrl,
            scrollDirection = "DOWN",
            scrollDeltaX = 0f,
            scrollDeltaY = safeDistance,
          )
          SlideDirection.UP -> RecordedActionPayload(
            pageUrl = pageUrl,
            scrollDirection = "UP",
            scrollDeltaX = 0f,
            scrollDeltaY = -safeDistance,
          )
          SlideDirection.RIGHT -> RecordedActionPayload(
            pageUrl = pageUrl,
            scrollDirection = "RIGHT",
            scrollDeltaX = safeDistance,
            scrollDeltaY = 0f,
          )
          SlideDirection.LEFT -> RecordedActionPayload(
            pageUrl = pageUrl,
            scrollDirection = "LEFT",
            scrollDeltaX = -safeDistance,
            scrollDeltaY = 0f,
          )
        }
        RecordedActionType.WAIT_FOR_ELEMENT -> RecordedActionPayload(
          pageUrl = pageUrl,
          waitTimeoutMillis = spec.waitTimeoutMillis.coerceIn(500L, 60_000L),
        )
        RecordedActionType.SELECT_OPTION -> {
          val trimmedOpt = spec.selectOptionLabel.trim()
          RecordedActionPayload(
            pageUrl = pageUrl,
            selectedOptionValue = trimmedOpt.takeIf { it.isNotBlank() },
            selectedOptionLabel = trimmedOpt.takeIf { it.isNotBlank() },
          )
        }
        RecordedActionType.CHECKBOX_CHANGE -> RecordedActionPayload(
          pageUrl = pageUrl,
          checkedState = spec.checkboxChecked,
        )
        RecordedActionType.KEY_PRESS -> {
          val chosenKey = spec.keyName.ifEmpty { "Enter" }
          RecordedActionPayload(
            pageUrl = pageUrl,
            keyName = chosenKey,
            keyCode = chosenKey,
            keyModifiers = spec.keyModifiers,
            keyRepeatCount = spec.keyRepeatCount.coerceIn(1, 50),
          )
        }
        RecordedActionType.LABEL -> RecordedActionPayload(
          pageUrl = pageUrl,
          labelName = spec.labelName.trim(),
        )
        RecordedActionType.GOTO_LABEL -> RecordedActionPayload(
          pageUrl = pageUrl,
          targetLabelName = spec.targetLabelName.trim(),
        )
        RecordedActionType.DO_JOB -> RecordedActionPayload(
          pageUrl = pageUrl,
          jobRecordingId = spec.jobRecordingId.trim(),
          jobName = spec.jobName.trim().ifBlank { spec.jobRecordingId.trim() },
          jobRepeatCount = spec.jobRepeatCount.coerceAtLeast(1),
        )
        RecordedActionType.WAIT_DELAY -> RecordedActionPayload(
          pageUrl = pageUrl,
          delayMillis = spec.delayMillis.coerceIn(100L, 60_000L),
        )
        RecordedActionType.NAVIGATE_URL -> {
          val raw = spec.navigateUrl.trim()
          val normalized = if (raw.contains("{{") && raw.contains("}}")) raw else (UrlNormalizer.normalizeStartUrl(raw) ?: raw)
          RecordedActionPayload(
            pageUrl = pageUrl,
            navigateUrl = normalized,
          )
        }
        RecordedActionType.SET_VARIABLE -> {
          val cleanName = spec.variableName.trim()
          if (cleanName.isBlank()) {
            _errorMessage.value = "Variable name cannot be empty."
            return@launch
          }
          val op = WorkflowVariableOperation(
            operation = WorkflowVariableOperationType.SET,
            variableName = cleanName,
            valueExpression = spec.variableValue,
          )
          RecordedActionPayload(
            pageUrl = pageUrl,
            variableOperationJson = WorkflowSerializer.serializeVariableOperation(op),
          )
        }
        RecordedActionType.COMMENT -> RecordedActionPayload(
          pageUrl = pageUrl,
          commentText = spec.commentText.trim(),
        )
        RecordedActionType.SWITCH_PROFILE -> {
          val condDef = spec.switchConditionDefinition
          if (condDef != null) {
            val validation = ConditionValidator.validate(condDef)
            if (!validation.isValid) {
              _errorMessage.value = validation.issues.firstOrNull()?.message ?: "Invalid Switch Profile condition."
              return@launch
            }
          }
          val rawPostUrl = spec.switchPostNavigateUrl.trim()
          val normalizedPostUrl = when {
            rawPostUrl.isBlank() -> null
            rawPostUrl.contains("{{") && rawPostUrl.contains("}}") -> rawPostUrl
            else -> UrlNormalizer.normalizeStartUrl(rawPostUrl) ?: rawPostUrl
          }
          val condSummary = condDef?.let { ConditionExpressionParser.formatSummary(it.root) }
          val condJson = condDef?.let { ConditionExpressionParser.serializeDefinition(it.copy(summary = condSummary.orEmpty())) }
          RecordedActionPayload(
            pageUrl = pageUrl,
            targetProfileMode = spec.profileSwitchMode.name,
            targetProfileId = spec.targetProfileId.trim().takeIf { it.isNotBlank() },
            targetProfileName = spec.targetProfileName.trim().takeIf { it.isNotBlank() },
            targetProfileNumber = spec.targetProfileNumber,
            targetProfileNumberExpression = spec.targetProfileNumberExpression.trim().takeIf { it.isNotBlank() },
            switchProfileWrapAround = spec.switchProfileWrapAround,
            navigateUrl = normalizedPostUrl,
            conditionExpressionJson = condJson,
            conditionSummary = condSummary,
            conditionErrorPolicy = condDef?.errorPolicy?.name,
          )
        }
        RecordedActionType.SWITCH_TAB -> {
          val condDef = spec.switchConditionDefinition
          if (condDef != null) {
            val validation = ConditionValidator.validate(condDef)
            if (!validation.isValid) {
              _errorMessage.value = validation.issues.firstOrNull()?.message ?: "Invalid Switch Tab condition."
              return@launch
            }
          }
          val rawPostUrl = spec.switchPostNavigateUrl.trim()
          val normalizedPostUrl = when {
            rawPostUrl.isBlank() -> null
            rawPostUrl.contains("{{") && rawPostUrl.contains("}}") -> rawPostUrl
            else -> UrlNormalizer.normalizeStartUrl(rawPostUrl) ?: rawPostUrl
          }
          val condSummary = condDef?.let { ConditionExpressionParser.formatSummary(it.root) }
          val condJson = condDef?.let { ConditionExpressionParser.serializeDefinition(it.copy(summary = condSummary.orEmpty())) }
          RecordedActionPayload(
            pageUrl = pageUrl,
            targetTabMode = spec.tabSwitchMode.name,
            targetTabNumber = spec.targetTabNumber,
            targetTabNumberExpression = spec.targetTabNumberExpression.trim().takeIf { it.isNotBlank() },
            switchTabWrapAround = spec.switchTabWrapAround,
            navigateUrl = normalizedPostUrl,
            conditionExpressionJson = condJson,
            conditionSummary = condSummary,
            conditionErrorPolicy = condDef?.errorPolicy?.name,
          )
        }
        RecordedActionType.OPEN_BOOKMARK -> {
          val condDef = spec.switchConditionDefinition
          if (condDef != null) {
            val validation = ConditionValidator.validate(condDef)
            if (!validation.isValid) {
              _errorMessage.value = validation.issues.firstOrNull()?.message ?: "Invalid Open Bookmark condition."
              return@launch
            }
          }
          val condSummary = condDef?.let { ConditionExpressionParser.formatSummary(it.root) }
          val condJson = condDef?.let { ConditionExpressionParser.serializeDefinition(it.copy(summary = condSummary.orEmpty())) }
          RecordedActionPayload(
            pageUrl = pageUrl,
            targetBookmarkId = spec.targetBookmarkId.trim().takeIf { it.isNotBlank() },
            targetBookmarkTitle = spec.targetBookmarkTitle.trim().takeIf { it.isNotBlank() },
            targetBookmarkNumber = spec.targetBookmarkNumber,
            targetBookmarkNumberExpression = spec.targetBookmarkNumberExpression.trim().takeIf { it.isNotBlank() },
            openBookmarkInNewTab = spec.openBookmarkInNewTab,
            conditionExpressionJson = condJson,
            conditionSummary = condSummary,
            conditionErrorPolicy = condDef?.errorPolicy?.name,
          )
        }
        RecordedActionType.DOWNLOAD_CONFIRM -> RecordedActionPayload(
          pageUrl = pageUrl,
          downloadDecision = spec.downloadDecision.name,
          downloadFilenamePattern = spec.downloadFilenamePattern.trim().takeIf { it.isNotBlank() },
          downloadAcknowledgeDanger = spec.downloadAcknowledgeDanger,
        )
        RecordedActionType.DIALOG_RESPONSE -> RecordedActionPayload(
          pageUrl = pageUrl,
          dialogType = spec.dialogType.trim().ifBlank { "CONFIRM" },
          dialogDecision = spec.dialogDecision.name,
          dialogPromptText = spec.dialogPromptText.takeIf { it.isNotBlank() },
          dialogMessageContains = spec.dialogMessageContains.trim().takeIf { it.isNotBlank() },
        )
        RecordedActionType.PERMISSION_RESPONSE -> RecordedActionPayload(
          pageUrl = pageUrl,
          permissionDecision = spec.permissionDecision.name,
          permissionTypes = spec.permissionTypes.map { it.trim() }.filter { it.isNotBlank() },
        )
        RecordedActionType.UPLOAD_FROM_VAULT -> RecordedActionPayload(
          pageUrl = pageUrl,
          uploadVaultId = spec.uploadVaultId.trim().takeIf { it.isNotBlank() },
          uploadVaultName = spec.uploadVaultName.trim().takeIf { it.isNotBlank() },
          uploadSelectionMode = spec.uploadSelectionMode.name,
          uploadFilePattern = spec.uploadFilePattern.trim().takeIf { it.isNotBlank() },
          uploadMaxFiles = spec.uploadMaxFiles.coerceIn(1, 20),
        )
        RecordedActionType.BROWSER_ACTION -> RecordedActionPayload(
          pageUrl = pageUrl,
          browserActionType = spec.browserActionType.name,
          userAgentMode = if (spec.browserActionType == com.uab.recorder.BrowserNavigationActionType.SET_USER_AGENT) {
            spec.userAgentMode.trim().ifBlank { "DESKTOP" }
          } else null,
        )
        else -> RecordedActionPayload(pageUrl = pageUrl)
      }

      val resolvedDescription = spec.customDescription.trim().takeIf { it.isNotBlank() }
        ?: if (spec.actionType == RecordedActionType.SET_VARIABLE) {
          "Set {{${spec.variableName.trim()}}} = ${spec.variableValue.take(40)}"
        } else null

      when (
        val res = repository.addFlexibleAction(
          recordingId = resolvedDraftId,
          actionType = spec.actionType,
          target = resolvedTarget,
          payload = payload,
          description = resolvedDescription,
          insertAtIndex = spec.insertAtIndex,
        )
      ) {
        is AppResult.Success -> {
          _openRecordingId.value = resolvedDraftId
          _feedbackMessage.value = "Added step #${res.value.sequenceNumber}: ${res.value.description}"
          onCompleted?.invoke()
        }
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun addFlexibleActionToDraft(
    recordingId: String?,
    actionType: RecordedActionType,
    target: RecordedTargetMetadata? = null,
    manualSelector: String = "",
    manualSelectorType: SelectorType = SelectorType.CSS,
    inputText: String = "",
    slideDirection: SlideDirection = SlideDirection.TO_ELEMENT,
    scrollDistancePx: Float = 520f,
    waitTimeoutMillis: Long = 5_000L,
    selectOptionLabel: String = "",
    checkboxChecked: Boolean = true,
    keyName: String = "Enter",
    keyModifiers: List<String> = emptyList(),
    keyRepeatCount: Int = 1,
    customDescription: String = "",
    smartObjectHint: String = "",
    insertAtIndex: Int? = null,
    autoCreateDraftIfMissing: Boolean = true,
    onCompleted: (() -> Unit)? = null,
  ) {
    addFlexibleStep(
      recordingId = recordingId,
      spec = FlexibleStepSpec(
        actionType = actionType,
        target = target,
        manualSelector = manualSelector,
        manualSelectorType = manualSelectorType,
        inputText = inputText,
        slideDirection = slideDirection,
        scrollDistancePx = scrollDistancePx,
        waitTimeoutMillis = waitTimeoutMillis,
        selectOptionLabel = selectOptionLabel,
        checkboxChecked = checkboxChecked,
        keyName = keyName,
        keyModifiers = keyModifiers,
        keyRepeatCount = keyRepeatCount,
        customDescription = customDescription,
        smartObjectHint = smartObjectHint,
        insertAtIndex = insertAtIndex,
      ),
      autoCreateDraftIfMissing = autoCreateDraftIfMissing,
      onCompleted = onCompleted,
    )
  }

  private suspend fun addFlexibleActionInternal(
    recordingId: String?,
    actionType: RecordedActionType,
    target: RecordedTargetMetadata,
    pageUrl: String,
    inputText: String,
    slideDirection: SlideDirection,
    scrollDistancePx: Float,
    waitTimeoutMillis: Long,
    selectOptionLabel: String,
    checkboxChecked: Boolean,
    keyName: String,
    keyModifiers: List<String>,
    keyRepeatCount: Int,
    customDescription: String,
    autoCreateDraftIfMissing: Boolean,
    onCompleted: (() -> Unit)?,
  ) {
    var resolvedDraftId = recordingId?.takeIf { it.isNotBlank() }
    if (resolvedDraftId == null && autoCreateDraftIfMissing) {
      val profileId = uiState.value.activeProfileId.ifBlank { browserEngine.activeProfileId.value }
      val host = UrlNormalizer.extractHost(pageUrl).takeIf { it.isNotBlank() && it != "Start Page" }
      val autoName = if (host != null) "$host Flow" else "New Automation Flow"
      when (
        val created = repository.createEmptyDraft(
          profileId = profileId,
          name = autoName,
          startUrl = pageUrl,
          sourceTabId = browserEngine.activeTabId.value,
        )
      ) {
        is AppResult.Success -> {
          resolvedDraftId = created.value.id
          _openRecordingId.value = created.value.id
        }
        is AppResult.Failure -> {
          _errorMessage.value = created.error.message
          return
        }
      }
    }
    if (resolvedDraftId == null) {
      _errorMessage.value = "Create or open an automation flow first."
      return
    }

    val safeDistance = scrollDistancePx.coerceIn(120f, 3000f)
    val payload = when (actionType) {
      RecordedActionType.INPUT, RecordedActionType.TEXT_CHANGE -> RecordedActionPayload(
        pageUrl = pageUrl,
        inputText = if (target.isSensitiveField) null else inputText,
        isValueRedacted = target.isSensitiveField,
      )
      RecordedActionType.SCROLL -> when (slideDirection) {
        SlideDirection.TO_ELEMENT -> RecordedActionPayload(
          pageUrl = pageUrl,
          scrollDirection = "TO_ELEMENT",
        )
        SlideDirection.DOWN -> RecordedActionPayload(
          pageUrl = pageUrl,
          scrollDirection = "DOWN",
          scrollDeltaX = 0f,
          scrollDeltaY = safeDistance,
        )
        SlideDirection.UP -> RecordedActionPayload(
          pageUrl = pageUrl,
          scrollDirection = "UP",
          scrollDeltaX = 0f,
          scrollDeltaY = -safeDistance,
        )
        SlideDirection.RIGHT -> RecordedActionPayload(
          pageUrl = pageUrl,
          scrollDirection = "RIGHT",
          scrollDeltaX = safeDistance,
          scrollDeltaY = 0f,
        )
        SlideDirection.LEFT -> RecordedActionPayload(
          pageUrl = pageUrl,
          scrollDirection = "LEFT",
          scrollDeltaX = -safeDistance,
          scrollDeltaY = 0f,
        )
      }
      RecordedActionType.WAIT_FOR_ELEMENT -> RecordedActionPayload(
        pageUrl = pageUrl,
        waitTimeoutMillis = waitTimeoutMillis.coerceIn(500L, 60_000L),
      )
      RecordedActionType.SELECT_OPTION -> {
        val trimmedOpt = selectOptionLabel.trim()
        RecordedActionPayload(
          pageUrl = pageUrl,
          selectedOptionValue = trimmedOpt.takeIf { it.isNotBlank() },
          selectedOptionLabel = trimmedOpt.takeIf { it.isNotBlank() },
        )
      }
      RecordedActionType.CHECKBOX_CHANGE -> RecordedActionPayload(
        pageUrl = pageUrl,
        checkedState = checkboxChecked,
      )
      RecordedActionType.KEY_PRESS -> {
        val chosenKey = keyName.ifEmpty { "Enter" }
        RecordedActionPayload(
          pageUrl = pageUrl,
          keyName = chosenKey,
          keyCode = chosenKey,
          keyModifiers = keyModifiers,
          keyRepeatCount = keyRepeatCount.coerceIn(1, 50),
        )
      }
      else -> RecordedActionPayload(pageUrl = pageUrl)
    }

    when (
      val res = repository.addFlexibleAction(
        recordingId = resolvedDraftId,
        actionType = actionType,
        target = target,
        payload = payload,
        description = customDescription.trim().takeIf { it.isNotBlank() },
      )
    ) {
      is AppResult.Success -> {
        _openRecordingId.value = resolvedDraftId
        _feedbackMessage.value = "Added step #${res.value.sequenceNumber}: ${res.value.description}"
        onCompleted?.invoke()
      }
      is AppResult.Failure -> _errorMessage.value = res.error.message
    }
  }

  fun duplicateAction(recordingId: String, actionId: String) {
    clearMessages()
    viewModelScope.launch {
      when (val res = repository.duplicateAction(recordingId, actionId)) {
        is AppResult.Success -> _feedbackMessage.value = "Duplicated step as #${res.value.sequenceNumber}."
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun deleteLoopBlock(
    recordingId: String,
    actionId: String,
    deleteEntireBlock: Boolean,
  ) {
    clearMessages()
    if (_inspectedActionId.value == actionId) {
      _inspectedActionId.value = null
    }
    viewModelScope.launch {
      when (val res = repository.deleteAction(recordingId, actionId, deleteEntireBlockWhenIfSelected = deleteEntireBlock)) {
        is AppResult.Success -> _feedbackMessage.value = if (deleteEntireBlock) {
          "Deleted entire repeat loop block."
        } else {
          "Removed loop markers (kept inner steps)."
        }
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  // -------------------- Recording Session Controls --------------------

  fun startRecording() {
    clearMessages()
    viewModelScope.launch {
      when (val res = sessionManager.startRecordingSession()) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> Unit
      }
    }
  }

  fun continueRecordingDraft(
    recordingId: String,
    onNavigateToBrowser: () -> Unit,
  ) {
    clearMessages()
    viewModelScope.launch {
      val draft = repository.getRecordingDraft(recordingId)
      if (draft == null) {
        _errorMessage.value = "Automation flow was not found."
        return@launch
      }
      if (sessionManager.recordingSnapshot.value.status.isActiveCapture()) {
        _errorMessage.value = "Stop or cancel the active recording session before starting another."
        return@launch
      }
      if (uiState.value.isOnWebPage) {
        when (
          val res = sessionManager.startRecordingSession(
            appendToRecordingId = draft.id,
            appendTargetName = draft.name,
          )
        ) {
          is AppResult.Success -> {
            _feedbackMessage.value = "Continue recording into \"${draft.name}\"..."
            onNavigateToBrowser()
          }
          is AppResult.Failure -> {
            sessionManager.armAppendTargetForRecording(draft.id, draft.name)
            onNavigateToBrowser()
          }
        }
      } else {
        sessionManager.armAppendTargetForRecording(draft.id, draft.name)
        val validStart = draft.startUrl.trim().takeIf { UrlNormalizer.isValidHttpOrHttpsUrl(it) }
        onNavigateToBrowser()
        if (validStart != null) {
          browserEngine.navigateTo(validStart)
          autoStartArmedRecordingWhenPageReady()
        }
      }
    }
  }

  fun continueRecordingWorkflow(
    workflowId: String,
    workflowName: String,
    startUrl: String = "",
    onNavigateToBrowser: () -> Unit,
  ) {
    clearMessages()
    viewModelScope.launch {
      if (sessionManager.recordingSnapshot.value.status.isActiveCapture()) {
        _errorMessage.value = "Stop or cancel the active recording session before starting another."
        return@launch
      }
      val displayName = workflowName.trim().ifBlank { "Workflow" }
      if (uiState.value.isOnWebPage) {
        when (
          val res = sessionManager.startRecordingSession(
            appendToWorkflowId = workflowId,
            appendTargetName = displayName,
          )
        ) {
          is AppResult.Success -> {
            _feedbackMessage.value = "Continue recording into workflow \"$displayName\"..."
            onNavigateToBrowser()
          }
          is AppResult.Failure -> {
            sessionManager.armAppendTargetForWorkflow(workflowId, displayName)
            onNavigateToBrowser()
          }
        }
      } else {
        sessionManager.armAppendTargetForWorkflow(workflowId, displayName)
        val validStart = startUrl.trim().takeIf { UrlNormalizer.isValidHttpOrHttpsUrl(it) }
        onNavigateToBrowser()
        if (validStart != null) {
          browserEngine.navigateTo(validStart)
          autoStartArmedRecordingWhenPageReady()
        }
      }
    }
  }

  private suspend fun autoStartArmedRecordingWhenPageReady() {
    repeat(12) {
      kotlinx.coroutines.delay(350L)
      val snap = sessionManager.recordingSnapshot.value
      if (!snap.hasPendingAppendTarget || snap.status.isActiveCapture()) return
      val tab = browserEngine.activeTab.value
      if (tab != null && !tab.isHomePage && tab.error == null && !tab.isLoading) {
        val started = sessionManager.startRecordingSession()
        if (started is AppResult.Success) {
          return
        }
      }
    }
  }

  fun clearPendingAppendTarget() {
    sessionManager.clearPendingAppendTarget()
  }

  fun pauseRecording() {
    clearMessages()
    viewModelScope.launch {
      when (val res = sessionManager.pauseRecording()) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> Unit
      }
    }
  }

  fun resumeRecording() {
    clearMessages()
    viewModelScope.launch {
      when (val res = sessionManager.resumeRecording()) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> Unit
      }
    }
  }

  fun stopAndSaveRecording() {
    clearMessages()
    viewModelScope.launch {
      val wasAppendingWorkflow = !sessionManager.recordingSnapshot.value.appendToWorkflowId.isNullOrBlank()
      val wasAppendingRecording = !sessionManager.recordingSnapshot.value.appendToRecordingId.isNullOrBlank()
      when (val res = sessionManager.stopAndSaveRecording()) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          if (wasAppendingWorkflow) {
            _feedbackMessage.value = sessionManager.recordingSnapshot.value.statusMessage
              ?: "Added +${res.value.actionCount} step(s) to workflow \"${res.value.name}\"."
          } else {
            if (res.value.id.isNotBlank()) {
              _openRecordingId.value = res.value.id
            }
            _feedbackMessage.value = if (wasAppendingRecording) {
              sessionManager.recordingSnapshot.value.statusMessage
                ?: "Updated \"${res.value.name}\" (${res.value.actionCount} steps)."
            } else {
              "Saved draft \"${res.value.name}\" (${res.value.actionCount} steps)."
            }
          }
        }
      }
    }
  }

  fun cancelRecording() {
    clearMessages()
    viewModelScope.launch {
      sessionManager.cancelRecording()
    }
  }

  // -------------------- Drafts & Editor Actions --------------------

  fun setShowAllProfiles(showAll: Boolean) {
    _showAllProfiles.value = showAll
  }

  fun openRecording(recordingId: String) {
    clearMessages()
    _validationResults.value = emptyMap()
    _inspectedActionId.value = null
    _openRecordingId.value = recordingId
  }

  fun closeRecordingEditor() {
    _inspectedActionId.value = null
    _openRecordingId.value = null
  }

  fun renameRecording(recordingId: String, newName: String, newDescription: String) {
    clearMessages()
    viewModelScope.launch {
      when (val res = repository.renameRecording(recordingId, newName, newDescription)) {
        is AppResult.Success -> _feedbackMessage.value = "Renamed automation to \"${newName.trim()}\"."
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun duplicateRecording(
    recordingId: String,
    newName: String? = null,
    openAfterDuplicate: Boolean = false,
  ) {
    clearMessages()
    viewModelScope.launch {
      when (val res = repository.duplicateRecording(recordingId, newName)) {
        is AppResult.Success -> {
          if (openAfterDuplicate) {
            _openRecordingId.value = res.value.id
          }
          _feedbackMessage.value = "Copied automation as \"${res.value.name}\" (${res.value.actionCount} steps)."
        }
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun copyRecordingIntoAnother(
    sourceRecordingId: String,
    targetRecordingId: String,
  ) {
    clearMessages()
    viewModelScope.launch {
      when (val res = repository.copyRecordingIntoTarget(sourceRecordingId, targetRecordingId)) {
        is AppResult.Success -> {
          _feedbackMessage.value = "Copied all steps into \"${res.value.name}\" (${res.value.actionCount} steps total)."
        }
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun editActionDescription(recordingId: String, actionId: String, newDescription: String) {
    clearMessages()
    viewModelScope.launch {
      when (val res = repository.updateActionDescription(recordingId, actionId, newDescription)) {
        is AppResult.Success -> _feedbackMessage.value = "Updated step description."
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun moveAction(recordingId: String, actionId: String, moveUp: Boolean) {
    clearMessages()
    viewModelScope.launch {
      when (val res = repository.reorderAction(recordingId, actionId, moveUp)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> Unit
      }
    }
  }

  fun deleteAction(recordingId: String, actionId: String) {
    clearMessages()
    if (_inspectedActionId.value == actionId) {
      _inspectedActionId.value = null
    }
    viewModelScope.launch {
      when (val res = repository.deleteAction(recordingId, actionId)) {
        is AppResult.Success -> _feedbackMessage.value = "Deleted recorded step."
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun addManualWaitForElement(
    recordingId: String,
    selectorValue: String,
    selectorType: SelectorType,
    timeoutMillis: Long,
    customLabel: String,
  ) {
    clearMessages()
    viewModelScope.launch {
      val trimmedSelector = selectorValue.trim()
      val target = if (trimmedSelector.isNotBlank()) {
        RecordedTargetMetadata(
          primarySelector = SerializedSelector(
            type = selectorType.name,
            value = trimmedSelector,
            confidence = 0.85f,
            frameId = "main",
          ),
          accessibleName = customLabel.trim().takeIf { it.isNotBlank() },
          sanitizedText = customLabel.trim(),
        )
      } else {
        _lastConfirmedTarget.value ?: RecordedTargetMetadata()
      }
      val url = uiState.value.openDraft?.startUrl?.ifBlank { uiState.value.activePageUrl }
        ?: uiState.value.activePageUrl
      when (
        val res = repository.addManualWaitForElement(
          recordingId = recordingId,
          target = target,
          pageUrl = url,
          timeoutMillis = timeoutMillis,
          description = customLabel.trim().takeIf { it.isNotBlank() }?.let { "Wait for $it" },
        )
      ) {
        is AppResult.Success -> _feedbackMessage.value = "Added Wait For Element step #${res.value.sequenceNumber}."
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun addExtractDataStep(
    recordingId: String,
    extractionDefinitionId: String,
    definitionName: String,
    outputVariable: String?,
    failurePolicyName: String?,
  ) {
    clearMessages()
    viewModelScope.launch {
      val url = uiState.value.openDraft?.startUrl?.ifBlank { uiState.value.activePageUrl }
        ?: uiState.value.activePageUrl
      when (
        val res = repository.addExtractDataAction(
          recordingId = recordingId,
          extractionDefinitionId = extractionDefinitionId,
          extractionDefinitionName = definitionName,
          outputVariableName = outputVariable,
          failurePolicy = failurePolicyName?.takeIf { it.isNotBlank() } ?: "FAIL_EXECUTION",
          pageUrl = url,
          description = "Extract data: $definitionName" +
            (outputVariable?.takeIf { it.isNotBlank() }?.let { " -> {{$it}}" } ?: ""),
        )
      ) {
        is AppResult.Success -> _feedbackMessage.value = "Added Extract Data step #${res.value.sequenceNumber}."
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun addVisualClickStep(
    recordingId: String,
    selector: com.uab.visual.VisualSelectorDefinition,
  ) {
    clearMessages()
    viewModelScope.launch {
      val url = uiState.value.openDraft?.startUrl?.ifBlank { uiState.value.activePageUrl }
        ?: uiState.value.activePageUrl
      val payload = com.uab.visual.VisualActionPayload(
        selectorId = selector.id,
        selector = selector,
      )
      val payloadJson = kotlinx.serialization.json.Json { encodeDefaults = true }
        .encodeToString(com.uab.visual.VisualActionPayload.serializer(), payload)
      when (
        val res = repository.addVisualClickAction(
          recordingId = recordingId,
          visualSelectorName = selector.name,
          visualSelectorJson = payloadJson,
          fallbackDomSelector = selector.fallbackDomSelector,
          pageUrl = url,
          description = "Visual click \"${selector.name}\" (${selector.expectedText})",
        )
      ) {
        is AppResult.Success -> _feedbackMessage.value = "Added Visual OCR step #${res.value.sequenceNumber}."
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  // -------------------- Conditional Logic Actions (Milestone 7) --------------------

  fun insertConditionalBlock(
    recordingId: String,
    definition: ConditionDefinition,
    customDescription: String? = null,
    insertAtIndex: Int? = null,
  ) {
    clearMessages()
    val validation = ConditionValidator.validate(definition)
    if (!validation.isValid) {
      _errorMessage.value = validation.issues.firstOrNull()?.message ?: "Invalid condition."
      return
    }
    val json = ConditionExpressionParser.serializeDefinition(definition)
    val summary = ConditionExpressionParser.formatSummary(definition.root)
    val url = uiState.value.openDraft?.startUrl?.ifBlank { uiState.value.activePageUrl }
      ?: uiState.value.activePageUrl
    viewModelScope.launch {
      when (
        val res = repository.addConditionalBlock(
          recordingId = recordingId,
          conditionExpressionJson = json,
          conditionSummary = summary,
          conditionErrorPolicy = definition.errorPolicy.name,
          pageUrl = url,
          description = customDescription,
          insertAtIndex = insertAtIndex,
        )
      ) {
        is AppResult.Success -> _feedbackMessage.value = "Added IF block (#${res.value.first.sequenceNumber}..#${res.value.second.sequenceNumber})."
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun insertElseIfBranch(
    recordingId: String,
    blockId: String,
    definition: ConditionDefinition,
    customDescription: String? = null,
  ) {
    clearMessages()
    val validation = ConditionValidator.validate(definition)
    if (!validation.isValid) {
      _errorMessage.value = validation.issues.firstOrNull()?.message ?: "Invalid ELSE IF condition."
      return
    }
    val json = ConditionExpressionParser.serializeDefinition(definition)
    val summary = ConditionExpressionParser.formatSummary(definition.root)
    val url = uiState.value.openDraft?.startUrl?.ifBlank { uiState.value.activePageUrl }
      ?: uiState.value.activePageUrl
    viewModelScope.launch {
      when (
        val res = repository.addElseIfBranch(
          recordingId = recordingId,
          blockId = blockId,
          conditionExpressionJson = json,
          conditionSummary = summary,
          conditionErrorPolicy = definition.errorPolicy.name,
          pageUrl = url,
          description = customDescription,
        )
      ) {
        is AppResult.Success -> _feedbackMessage.value = "Added ELSE IF branch at step #${res.value.sequenceNumber}."
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun insertElseBranch(recordingId: String, blockId: String) {
    clearMessages()
    val url = uiState.value.openDraft?.startUrl?.ifBlank { uiState.value.activePageUrl }
      ?: uiState.value.activePageUrl
    viewModelScope.launch {
      when (val res = repository.addElseBranch(recordingId, blockId, url)) {
        is AppResult.Success -> _feedbackMessage.value = "Added ELSE fallback branch at step #${res.value.sequenceNumber}."
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun updateConditionStep(
    recordingId: String,
    actionId: String,
    definition: ConditionDefinition,
    customDescription: String? = null,
  ) {
    clearMessages()
    val validation = ConditionValidator.validate(definition)
    if (!validation.isValid) {
      _errorMessage.value = validation.issues.firstOrNull()?.message ?: "Invalid condition."
      return
    }
    val json = ConditionExpressionParser.serializeDefinition(definition)
    val summary = ConditionExpressionParser.formatSummary(definition.root)
    viewModelScope.launch {
      when (
        val res = repository.updateConditionAction(
          recordingId = recordingId,
          actionId = actionId,
          conditionExpressionJson = json,
          conditionSummary = summary,
          conditionErrorPolicy = definition.errorPolicy.name,
          description = customDescription,
        )
      ) {
        is AppResult.Success -> _feedbackMessage.value = "Updated condition expression."
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun deleteConditionalBlock(
    recordingId: String,
    actionId: String,
    deleteEntireBlock: Boolean,
  ) {
    clearMessages()
    if (_inspectedActionId.value == actionId) {
      _inspectedActionId.value = null
    }
    viewModelScope.launch {
      when (val res = repository.deleteAction(recordingId, actionId, deleteEntireBlockWhenIfSelected = deleteEntireBlock)) {
        is AppResult.Success -> _feedbackMessage.value = if (deleteEntireBlock) {
          "Deleted entire conditional block."
        } else {
          "Unwrapped conditional markers."
        }
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  private fun buildAvailableConditionVariables(
    openDraft: RecordingDraft?,
    userVariables: List<com.uab.extraction.UabVariable>,
  ): List<AvailableConditionVariableHint> {
    val map = linkedMapOf<String, AvailableConditionVariableHint>()
    openDraft?.actions
      ?.filter { it.actionType == RecordedActionType.EXTRACT_DATA }
      ?.forEach { step ->
        val varName = step.payload.extractionOutputVariable?.trim().orEmpty()
        if (varName.isNotBlank()) {
          map[varName] = AvailableConditionVariableHint(
            name = varName,
            valueType = null,
            scopeLabel = "Extracted (#${step.sequenceNumber})",
          )
        }
      }
    userVariables.forEach { variable ->
      val mappedType = when (variable.dataType) {
        VariableDataType.NUMBER -> ConditionValueType.NUMBER
        VariableDataType.STRING -> ConditionValueType.STRING
        VariableDataType.BOOLEAN -> ConditionValueType.BOOLEAN
        VariableDataType.OBJECT -> ConditionValueType.OBJECT
        VariableDataType.ARRAY -> ConditionValueType.ARRAY
        VariableDataType.NULL -> ConditionValueType.NULL
      }
      map[variable.name] = AvailableConditionVariableHint(
        name = variable.name,
        valueType = mappedType,
        scopeLabel = variable.scope.displayName,
      )
    }
    return map.values.toList()
  }

  fun saveOpenDraftSnapshot() {
    val draft = uiState.value.openDraft ?: return
    clearMessages()
    viewModelScope.launch {
      when (val res = repository.saveRecordingDraft(draft)) {
        is AppResult.Success -> _feedbackMessage.value = "Saved draft \"${res.value.name}\" (${res.value.actionCount} steps)."
        is AppResult.Failure -> _errorMessage.value = res.error.message
      }
    }
  }

  fun deleteRecording(recordingId: String) {
    clearMessages()
    viewModelScope.launch {
      repository.deleteRecording(recordingId)
      if (_openRecordingId.value == recordingId) {
        _openRecordingId.value = null
      }
      _feedbackMessage.value = "Recording deleted."
    }
  }

  fun inspectActionDetails(actionId: String) {
    _inspectedActionId.value = actionId
  }

  fun closeActionDetails() {
    _inspectedActionId.value = null
  }

  fun validateActionReidentification(action: RecordedActionRecord) {
    clearMessages()
    _validatingActionId.value = action.id
    viewModelScope.launch {
      when (val res = reidentifier.validateTarget(action.target)) {
        is AppResult.Success -> {
          _validationResults.value = _validationResults.value + (action.id to res.value)
        }
        is AppResult.Failure -> {
          _errorMessage.value = res.error.message
        }
      }
      _validatingActionId.value = null
    }
  }

  fun dismissMessages() {
    clearMessages()
    sessionManager.dismissStatusOrError()
  }

  private fun clearMessages() {
    _feedbackMessage.value = null
    _errorMessage.value = null
  }

  class Factory(
    private val sessionManager: RecordingSessionManager,
    private val repository: RecordedActionRepository,
    private val reidentifier: ElementReidentifier,
    private val browserEngine: BrowserEngine,
    private val profileManager: ProfileManager,
    private val variableManager: VariableManager? = null,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return RecorderViewModel(
        sessionManager = sessionManager,
        repository = repository,
        reidentifier = reidentifier,
        browserEngine = browserEngine,
        profileManager = profileManager,
        variableManager = variableManager,
      ) as T
    }
  }
}
