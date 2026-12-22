package com.uab.recorder

import com.uab.inspector.ElementBounds
import com.uab.inspector.ElementCategory
import com.uab.inspector.ElementSelector
import com.uab.inspector.HierarchyNodeSummary
import com.uab.inspector.InspectedElement
import com.uab.inspector.SelectorType
import kotlinx.serialization.Serializable

/**
 * Supported Milestone 4 recorded interaction action types.
 * WAIT_FOR_ELEMENT is ONLY added manually by the user — never auto-inferred arbitrarily.
 */
enum class RecordedActionType(val displayName: String) {
  CLICK("Click"),
  INPUT("Input"),
  TEXT_CHANGE("Text Change"),
  SELECT_OPTION("Select Option"),
  CHECKBOX_CHANGE("Checkbox Change"),
  RADIO_CHANGE("Radio Change"),
  SCROLL("Scroll"),
  FORM_SUBMIT("Form Submit"),
  WAIT_FOR_ELEMENT("Wait For Element"),
  EXTRACT_DATA("Extract Data"),
  IF("If Condition"),
  ELSE_IF("Else If Condition"),
  ELSE("Else Branch"),
  END_IF("End If"),
  SET_VARIABLE("Set Variable"),
  EXECUTE_SCRIPT("Execute Script"),
  VISUAL_CLICK("Visual Click"),
  KEY_PRESS("Key Press"),
  LABEL("Label"),
  GOTO_LABEL("Go to Label"),
  LOOP_START("Loop Start"),
  LOOP_END("Loop End"),
  DO_JOB("Do Job"),
  WAIT_DELAY("Wait Delay"),
  NAVIGATE_URL("Open URL"),
  SWITCH_PROFILE("Switch Profile"),
  SWITCH_TAB("Switch Tab"),
  OPEN_BOOKMARK("Open Bookmark"),
  DOWNLOAD_CONFIRM("Download Confirm"),
  DIALOG_RESPONSE("Dialog Response"),
  PERMISSION_RESPONSE("Site Permission"),
  UPLOAD_FROM_VAULT("Upload From Vault"),
  BROWSER_ACTION("Browser Action"),
  COMMENT("Note");

  fun isConditionalControlFlow(): Boolean =
    this == IF || this == ELSE_IF || this == ELSE || this == END_IF

  fun isLoopControlFlow(): Boolean =
    this == LOOP_START || this == LOOP_END

  fun isBlockControlFlow(): Boolean =
    isConditionalControlFlow() || isLoopControlFlow()

  fun isFlowControlOrUtility(): Boolean =
    isBlockControlFlow() ||
      this == LABEL ||
      this == GOTO_LABEL ||
      this == DO_JOB ||
      this == WAIT_DELAY ||
      this == NAVIGATE_URL ||
      this == SWITCH_PROFILE ||
      this == SWITCH_TAB ||
      this == OPEN_BOOKMARK ||
      this == DOWNLOAD_CONFIRM ||
      this == DIALOG_RESPONSE ||
      this == PERMISSION_RESPONSE ||
      this == UPLOAD_FROM_VAULT ||
      this == BROWSER_ACTION ||
      this == SET_VARIABLE ||
      this == COMMENT

  fun toLegacyInteractionType(): InteractionType = when (this) {
    CLICK, VISUAL_CLICK -> InteractionType.CLICK
    INPUT, TEXT_CHANGE, KEY_PRESS -> InteractionType.TEXT_ENTRY
    SELECT_OPTION -> InteractionType.SELECT
    CHECKBOX_CHANGE, RADIO_CHANGE -> InteractionType.CHECKBOX_CHANGE
    SCROLL -> InteractionType.SCROLL
    FORM_SUBMIT -> InteractionType.FORM_SUBMIT
    WAIT_FOR_ELEMENT,
    EXTRACT_DATA,
    IF,
    ELSE_IF,
    ELSE,
    END_IF,
    SET_VARIABLE,
    EXECUTE_SCRIPT,
    LABEL,
    GOTO_LABEL,
    LOOP_START,
    LOOP_END,
    DO_JOB,
    WAIT_DELAY,
    NAVIGATE_URL,
    SWITCH_PROFILE,
    SWITCH_TAB,
    OPEN_BOOKMARK,
    DOWNLOAD_CONFIRM,
    DIALOG_RESPONSE,
    PERMISSION_RESPONSE,
    UPLOAD_FROM_VAULT,
    BROWSER_ACTION,
    COMMENT,
    -> InteractionType.CLICK
  }
}

@Serializable
enum class ProfileSwitchTargetMode(val displayName: String) {
  SPECIFIC_NUMBER("Profile #N"),
  NEXT_PROFILE("Next (N + 1)"),
  PREVIOUS_PROFILE("Previous (N - 1)"),
}

@Serializable
enum class TabSwitchTargetMode(val displayName: String) {
  SPECIFIC_NUMBER("Tab #N"),
  NEXT_TAB("Next (N + 1)"),
  PREVIOUS_TAB("Previous (N - 1)"),
  NEW_TAB("New Tab"),
}

@Serializable
enum class DownloadConfirmDecision(val displayName: String) {
  APPROVE("Yes / Save"),
  DECLINE("No / Cancel"),
}

@Serializable
enum class JsDialogActionDecision(val displayName: String) {
  CONFIRM("Yes / OK"),
  CANCEL("No / Cancel"),
}

@Serializable
enum class PermissionActionDecision(val displayName: String) {
  ALLOW("Allow"),
  DENY("Deny"),
}

@Serializable
enum class VaultUploadSelectionMode(val displayName: String) {
  LATEST("Latest file"),
  FIRST("Oldest / First"),
  SPECIFIC_FILE("Specific filename"),
  MATCH_PATTERN("Match pattern"),
}

@Serializable
enum class BrowserNavigationActionType(val displayName: String) {
  BACK("Back"),
  FORWARD("Forward"),
  RELOAD("Reload"),
  HOME("Home"),
  SET_USER_AGENT("Desktop / Mobile View"),
}

enum class RecordingSessionStatus(val displayName: String) {
  IDLE("Idle"),
  INITIALIZING("Initializing"),
  RECORDING("Recording"),
  PAUSED("Paused"),
  STOPPING("Stopping"),
  COMPLETED("Completed"),
  CANCELLED("Cancelled"),
  ERROR("Error");

  fun isActiveCapture(): Boolean = this == INITIALIZING || this == RECORDING || this == PAUSED || this == STOPPING

  fun toLegacyState(): RecorderState = when (this) {
    RECORDING, INITIALIZING -> RecorderState.RECORDING
    PAUSED -> RecorderState.PAUSED
    IDLE, STOPPING, COMPLETED, CANCELLED, ERROR -> RecorderState.IDLE
  }
}

@Serializable
data class SerializedSelector(
  val type: String,
  val value: String,
  val confidence: Float = 1.0f,
  val isVerifiedUnique: Boolean = false,
  val matchCount: Int = -1,
  val shadowPath: List<String> = emptyList(),
  val frameId: String? = null,
) {
  fun toElementSelector(): ElementSelector = ElementSelector(
    type = SelectorType.entries.firstOrNull { it.name == type } ?: SelectorType.CSS,
    value = value,
    confidence = confidence,
    isVerifiedUnique = isVerifiedUnique,
    matchCount = matchCount,
    shadowPath = shadowPath,
    frameId = frameId,
  )

  companion object {
    fun fromElementSelector(selector: ElementSelector): SerializedSelector = SerializedSelector(
      type = selector.type.name,
      value = selector.value,
      confidence = selector.confidence,
      isVerifiedUnique = selector.isVerifiedUnique,
      matchCount = selector.matchCount,
      shadowPath = selector.shadowPath,
      frameId = selector.frameId,
    )
  }
}

@Serializable
data class SerializedBounds(
  val x: Float = 0f,
  val y: Float = 0f,
  val width: Float = 0f,
  val height: Float = 0f,
  val coordinateSpace: String = "CSS_VIEWPORT",
) {
  companion object {
    fun fromElementBounds(bounds: ElementBounds?): SerializedBounds? = bounds?.let {
      SerializedBounds(
        x = it.x,
        y = it.y,
        width = it.width,
        height = it.height,
        coordinateSpace = it.coordinateSpace.name,
      )
    }
  }
}

/**
 * Structured element re-identification metadata persisted with each recorded action.
 * Never stores raw sensitive input values, passwords, payment card numbers, cookies, or auth tokens.
 */
@Serializable
data class RecordedTargetMetadata(
  val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
  val primarySelector: SerializedSelector? = null,
  val alternativeSelectors: List<SerializedSelector> = emptyList(),
  val tagName: String = "",
  val elementCategory: String = ElementCategory.OTHER.name,
  val accessibleName: String? = null,
  val sanitizedText: String = "",
  val elementId: String? = null,
  val nameAttribute: String? = null,
  val stableAttributes: Map<String, String> = emptyMap(),
  val frameId: String = "main",
  val framePath: List<String> = listOf("main"),
  val shadowHostSelectors: List<String> = emptyList(),
  val isInShadowDom: Boolean = false,
  val isSensitiveField: Boolean = false,
  val bounds: SerializedBounds? = null,
) {
  fun preferredDisplayLabel(): String =
    accessibleName?.takeIf { it.isNotBlank() }
      ?: sanitizedText.takeIf { it.isNotBlank() }
      ?: elementId?.let { "#$it" }
      ?: nameAttribute?.takeIf { it.isNotBlank() }
      ?: primarySelector?.value?.takeIf { it.isNotBlank() }
      ?: tagName.takeIf { it.isNotBlank() }?.let { "<$it>" }
      ?: "Page"

  fun allCandidateSelectors(): List<ElementSelector> =
    (listOfNotNull(primarySelector) + alternativeSelectors)
      .distinctBy { "${it.type}:${it.value}:${it.frameId}:${it.shadowPath.joinToString("/")}" }
      .map { it.toElementSelector() }

  companion object {
    const val CURRENT_SCHEMA_VERSION = 1

    fun fromInspectedElement(element: InspectedElement): RecordedTargetMetadata {
      val ranked = element.selectors.map(SerializedSelector::fromElementSelector)
      val primary = ranked.firstOrNull {
        it.type != SelectorType.SEMANTIC.name && it.type != SelectorType.ACCESSIBLE_NAME.name
      } ?: ranked.firstOrNull()
        ?: element.cssSelector.takeIf { it.isNotBlank() }?.let {
          SerializedSelector(
            type = SelectorType.CSS.name,
            value = it,
            shadowPath = element.shadowDomPath?.steps?.map { step -> step.hostSelector }.orEmpty(),
            frameId = element.frameId,
          )
        }
      val alternatives = ranked.filter { it != primary }.take(6)
      val safeStableAttrs = element.attributes
        .filterKeys { key ->
          key in setOf("data-testid", "data-qa", "data-cy", "role", "type", "aria-label", "placeholder", "title", "href")
        }
        .filterValues { !RecorderSensitiveDataGuard.containsSensitiveToken(it) }

      return RecordedTargetMetadata(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        primarySelector = primary,
        alternativeSelectors = alternatives,
        tagName = element.tagName,
        elementCategory = element.category.name,
        accessibleName = element.accessibleName?.let(RecorderSensitiveDataGuard::sanitizeText),
        sanitizedText = RecorderSensitiveDataGuard.sanitizeText(element.textContent),
        elementId = element.elementId,
        nameAttribute = element.nameAttribute,
        stableAttributes = safeStableAttrs,
        frameId = element.frameId,
        framePath = element.framePath,
        shadowHostSelectors = element.shadowDomPath?.steps?.map { it.hostSelector }.orEmpty(),
        isInShadowDom = element.isInShadowDom,
        isSensitiveField = element.isSensitiveField,
        bounds = SerializedBounds.fromElementBounds(element.bounds),
      )
    }
  }
}

/**
 * Versioned action payload stored as JSON in `recorded_actions.actionPayloadJson`.
 */
@Serializable
data class RecordedActionPayload(
  val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
  val pageUrl: String = "",
  val pageTitle: String = "",
  val inputText: String? = null,
  val isValueRedacted: Boolean = false,
  val selectedOptionValue: String? = null,
  val selectedOptionLabel: String? = null,
  val checkedState: Boolean? = null,
  val scrollDirection: String? = null,
  val scrollTargetX: Float? = null,
  val scrollTargetY: Float? = null,
  val scrollDeltaX: Float? = null,
  val scrollDeltaY: Float? = null,
  val formAction: String? = null,
  val formMethod: String? = null,
  val waitTimeoutMillis: Long? = null,
  val notes: String? = null,
  val extractionDefinitionId: String? = null,
  val extractionOutputVariable: String? = null,
  val extractionFailurePolicy: String? = null,
  val conditionBlockId: String? = null,
  val conditionExpressionJson: String? = null,
  val conditionErrorPolicy: String? = null,
  val conditionSummary: String? = null,
  val variableOperationJson: String? = null,
  val scriptExecutionPayloadJson: String? = null,
  val visualSelectorJson: String? = null,
  val waitConditionConfigJson: String? = null,
  val recoveryPolicyConfigJson: String? = null,
  val keyName: String? = null,
  val keyCode: String? = null,
  val keyModifiers: List<String> = emptyList(),
  val keyRepeatCount: Int = 1,
  val labelName: String? = null,
  val targetLabelName: String? = null,
  val loopBlockId: String? = null,
  val loopCount: Int? = null,
  val loopIndexVariable: String? = null,
  val jobRecordingId: String? = null,
  val jobName: String? = null,
  val jobRepeatCount: Int? = null,
  val delayMillis: Long? = null,
  val navigateUrl: String? = null,
  val commentText: String? = null,
  val targetProfileMode: String? = null,
  val targetProfileId: String? = null,
  val targetProfileName: String? = null,
  val targetProfileNumber: Int? = null,
  val targetProfileNumberExpression: String? = null,
  val switchProfileWrapAround: Boolean = true,
  val targetTabMode: String? = null,
  val targetTabNumber: Int? = null,
  val targetTabNumberExpression: String? = null,
  val switchTabWrapAround: Boolean = true,
  val targetBookmarkId: String? = null,
  val targetBookmarkTitle: String? = null,
  val targetBookmarkNumber: Int? = null,
  val targetBookmarkNumberExpression: String? = null,
  val openBookmarkInNewTab: Boolean = false,
  val downloadDecision: String? = null,
  val downloadFilenamePattern: String? = null,
  val downloadMimeType: String? = null,
  val downloadOrigin: String? = null,
  val downloadAcknowledgeDanger: Boolean = false,
  val downloadTreeUri: String? = null,
  val downloadWaitTimeoutMillis: Long? = null,
  val dialogType: String? = null,
  val dialogDecision: String? = null,
  val dialogPromptText: String? = null,
  val dialogMessageContains: String? = null,
  val dialogWaitTimeoutMillis: Long? = null,
  val permissionDecision: String? = null,
  val permissionTypes: List<String> = emptyList(),
  val permissionOrigin: String? = null,
  val permissionWaitTimeoutMillis: Long? = null,
  val browserActionType: String? = null,
  val userAgentMode: String? = null,
  val uploadVaultId: String? = null,
  val uploadVaultName: String? = null,
  val uploadSelectionMode: String? = null,
  val uploadFilePattern: String? = null,
  val uploadMaxFiles: Int? = null,
  val uploadWaitTimeoutMillis: Long? = null,
) {
  fun resolvedProfileSwitchMode(): ProfileSwitchTargetMode =
    ProfileSwitchTargetMode.entries.firstOrNull { it.name == targetProfileMode }
      ?: ProfileSwitchTargetMode.SPECIFIC_NUMBER

  fun resolvedTabSwitchMode(): TabSwitchTargetMode =
    TabSwitchTargetMode.entries.firstOrNull { it.name == targetTabMode }
      ?: TabSwitchTargetMode.SPECIFIC_NUMBER

  fun resolvedDownloadDecision(): DownloadConfirmDecision =
    DownloadConfirmDecision.entries.firstOrNull { it.name == downloadDecision }
      ?: DownloadConfirmDecision.APPROVE

  fun resolvedDialogDecision(): JsDialogActionDecision =
    JsDialogActionDecision.entries.firstOrNull { it.name == dialogDecision }
      ?: JsDialogActionDecision.CONFIRM

  fun resolvedPermissionDecision(): PermissionActionDecision =
    PermissionActionDecision.entries.firstOrNull { it.name == permissionDecision }
      ?: PermissionActionDecision.ALLOW

  fun resolvedUploadSelectionMode(): VaultUploadSelectionMode =
    VaultUploadSelectionMode.entries.firstOrNull { it.name == uploadSelectionMode }
      ?: VaultUploadSelectionMode.LATEST

  fun resolvedBrowserActionType(): BrowserNavigationActionType =
    BrowserNavigationActionType.entries.firstOrNull { it.name == browserActionType }
      ?: BrowserNavigationActionType.BACK
  /**
   * Returns a human-readable delay label such as "500 ms", "1.5 s", or "3 s".
   */
  fun formattedDelay(): String {
    val ms = (delayMillis ?: 1_000L).coerceAtLeast(0L)
    return when {
      ms < 1_000L -> "${ms}ms"
      ms % 1_000L == 0L -> "${ms / 1_000L}s"
      else -> String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)
    }
  }

  /**
   * Returns a concise human-readable key chord label such as "Enter", "Backspace ×3", or "Ctrl+A".
   */
  fun formattedKeyChord(): String {
    val rawKey = keyName?.ifEmpty { null } ?: keyCode?.trim()?.ifEmpty { null } ?: return ""
    val displayKey = when (rawKey) {
      " " -> "Space"
      "Escape" -> "Esc"
      "ArrowUp" -> "Arrow Up"
      "ArrowDown" -> "Arrow Down"
      "ArrowLeft" -> "Arrow Left"
      "ArrowRight" -> "Arrow Right"
      else -> rawKey
    }
    val chord = if (keyModifiers.isNotEmpty()) {
      (keyModifiers + displayKey).joinToString("+")
    } else {
      displayKey
    }
    return if (keyRepeatCount > 1) "$chord ×$keyRepeatCount" else chord
  }

  /**
   * Returns true when a WAIT_FOR_ELEMENT action requires a DOM selector (legacy waits or
   * ELEMENT_VISIBLE / ELEMENT_HIDDEN / ELEMENT_EXISTS / ELEMENT_REMOVED). Page-level waits
   * (URL_CHANGED, PAGE_LOADED, DOM_STABLE, TEXT_PRESENT, TEXT_CHANGED, VISUAL_TARGET_READY)
   * can run without a mandatory DOM selector.
   */
  fun waitRequiresDomSelector(): Boolean {
    val raw = waitConditionConfigJson?.trim() ?: return true
    if (raw.isEmpty()) return true
    val selectorOptionalTypes = listOf(
      "\"URL_CHANGED\"",
      "\"PAGE_LOADED\"",
      "\"DOM_STABLE\"",
      "\"TEXT_PRESENT\"",
      "\"TEXT_CHANGED\"",
      "\"VISUAL_TARGET_READY\"",
    )
    return selectorOptionalTypes.none { raw.contains(it) }
  }

  companion object {
    const val CURRENT_SCHEMA_VERSION = 1
  }
}

data class RecordedActionRecord(
  val id: String,
  val recordingId: String,
  val sequenceNumber: Int,
  val actionType: RecordedActionType,
  val description: String,
  val payload: RecordedActionPayload,
  val target: RecordedTargetMetadata,
  val timestampMillis: Long,
) {
  fun toLegacyInteraction(): RecordedInteraction = RecordedInteraction(
    id = id,
    type = actionType.toLegacyInteractionType(),
    url = payload.pageUrl,
    selector = target.primarySelector?.toElementSelector(),
    inputValue = if (payload.isValueRedacted) null else (payload.inputText ?: payload.selectedOptionLabel),
    isMaskedValue = payload.isValueRedacted || target.isSensitiveField,
    timestampMillis = timestampMillis,
  )
}

data class RecordingDraft(
  val id: String,
  val name: String,
  val description: String = "",
  val profileId: String,
  val sourceTabId: String,
  val startUrl: String = "",
  val startTimestampMillis: Long,
  val endTimestampMillis: Long? = null,
  val status: RecordingSessionStatus,
  val actionCount: Int,
  val createdAtMillis: Long,
  val updatedAtMillis: Long,
  val actions: List<RecordedActionRecord> = emptyList(),
)

data class RawCapturedEvent(
  val eventId: String,
  val rawEventType: String,
  val timestampMillis: Long,
  val pageUrl: String,
  val pageTitle: String = "",
  val targetKey: String = "",
  val target: RecordedTargetMetadata = RecordedTargetMetadata(),
  val inputValue: String? = null,
  val isSensitiveField: Boolean = false,
  val selectedOptionValue: String? = null,
  val selectedOptionLabel: String? = null,
  val checkedState: Boolean? = null,
  val scrollX: Float? = null,
  val scrollY: Float? = null,
  val scrollDeltaX: Float? = null,
  val scrollDeltaY: Float? = null,
  val formAction: String? = null,
  val formMethod: String? = null,
  val isFromUabOverlay: Boolean = false,
  val isFinalizedInput: Boolean = false,
  val keyName: String? = null,
  val keyCode: String? = null,
  val keyModifiers: List<String> = emptyList(),
  val keyRepeatCount: Int = 1,
)

data class NormalizationPolicy(
  val duplicateClickWindowMillis: Long = 280L,
  val inputGroupWindowMillis: Long = 2_500L,
  val scrollMergeWindowMillis: Long = 900L,
  val keyRepeatMergeWindowMillis: Long = 500L,
  val minScrollDeltaPx: Float = 24f,
  val maxTextLength: Int = 180,
)

enum class ElementReidentificationOutcome(val displayName: String) {
  EXACT_MATCH("Exact Match"),
  ALTERNATIVE_MATCH("Alternative Match"),
  MULTIPLE_MATCHES("Multiple Matches"),
  ELEMENT_NOT_FOUND("Element Not Found"),
  FRAME_UNAVAILABLE("Frame Unavailable"),
  SELECTOR_INVALID("Selector Invalid"),
}

data class ElementReidentificationResult(
  val outcome: ElementReidentificationOutcome,
  val matchedSelector: ElementSelector? = null,
  val matchCount: Int = 0,
  val checkedSelectorCount: Int = 0,
  val message: String,
  val stabilityNote: String = "Matching the current DOM snapshot does not guarantee permanent selector stability across future website changes.",
  val checkedAtMillis: Long = System.currentTimeMillis(),
)

data class VisualSelectionState(
  val isActive: Boolean = false,
  val isResolving: Boolean = false,
  val selectedElement: InspectedElement? = null,
  val parentSummary: HierarchyNodeSummary? = null,
  val childSummaries: List<HierarchyNodeSummary> = emptyList(),
  val pageUrl: String = "",
  val pageTitle: String = "",
  val tappedCssX: Float? = null,
  val tappedCssY: Float? = null,
  val isHighlighted: Boolean = false,
  val errorMessage: String? = null,
)

data class ActiveRecordingSnapshot(
  val sessionId: String? = null,
  val recordingName: String = "",
  val status: RecordingSessionStatus = RecordingSessionStatus.IDLE,
  val profileId: String = "",
  val tabId: String? = null,
  val startUrl: String = "",
  val startedAtMillis: Long = 0L,
  val capturedActions: List<RecordedActionRecord> = emptyList(),
  val lastCompletedRecordingId: String? = null,
  val lastAppendedWorkflowId: String? = null,
  val lastAppendedWorkflowStepCount: Int = 0,
  val appendToRecordingId: String? = null,
  val appendToWorkflowId: String? = null,
  val appendTargetName: String? = null,
  val pendingAppendRecordingId: String? = null,
  val pendingAppendWorkflowId: String? = null,
  val pendingAppendTargetName: String? = null,
  val statusMessage: String? = null,
  val errorMessage: String? = null,
) {
  val actionCount: Int get() = capturedActions.size
  val isAppending: Boolean get() = !appendToRecordingId.isNullOrBlank() || !appendToWorkflowId.isNullOrBlank()
  val hasPendingAppendTarget: Boolean get() = !pendingAppendRecordingId.isNullOrBlank() || !pendingAppendWorkflowId.isNullOrBlank()
}
