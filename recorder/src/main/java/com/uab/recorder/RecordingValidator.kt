package com.uab.recorder

import com.uab.core.AppResult
import com.uab.core.UabError

/**
 * Validates recording drafts and actions prior to persistence or editing mutations.
 * Guarantees non-empty titles, valid schema versions, sequential ordering, and zero raw sensitive values.
 */
object RecordingValidator {
  const val MAX_RECORDING_NAME_LENGTH = 80
  const val MAX_DESCRIPTION_LENGTH = 240

  fun validateRecordingName(rawName: String): AppResult<String> {
    val trimmed = rawName.trim()
    if (trimmed.isBlank()) {
      return AppResult.Failure(UabError.Validation("Recording name cannot be empty."))
    }
    if (trimmed.length > MAX_RECORDING_NAME_LENGTH) {
      return AppResult.Failure(
        UabError.Validation("Recording name must be $MAX_RECORDING_NAME_LENGTH characters or fewer.")
      )
    }
    return AppResult.Success(trimmed)
  }

  fun validateAction(action: RecordedActionRecord): AppResult<RecordedActionRecord> {
    if (action.id.isBlank()) {
      return AppResult.Failure(UabError.Validation("Recorded action ID cannot be empty."))
    }
    if (action.recordingId.isBlank()) {
      return AppResult.Failure(UabError.Validation("Recorded action must belong to a recording session."))
    }
    if (action.sequenceNumber < 1) {
      return AppResult.Failure(UabError.Validation("Recorded action sequenceNumber must be >= 1."))
    }
    if (action.actionType == RecordedActionType.WAIT_FOR_ELEMENT) {
      val hasSelector = action.target.allCandidateSelectors().isNotEmpty()
      if (action.payload.waitRequiresDomSelector() && !hasSelector) {
        return AppResult.Failure(
          UabError.Validation("WAIT_FOR_ELEMENT requires at least one valid target selector for element wait conditions.")
        )
      }
      val timeout = action.payload.waitTimeoutMillis ?: 5_000L
      if (timeout !in 250L..120_000L) {
        return AppResult.Failure(
          UabError.Validation("Wait timeout must be between 250 ms and 120,000 ms.")
        )
      }
    }
    action.payload.waitConditionConfigJson?.let { rawWait ->
      if (RecorderSensitiveDataGuard.containsSensitiveToken(rawWait)) {
        return AppResult.Failure(
          UabError.Validation("Sensitive credentials or tokens are not permitted inside wait condition configuration.")
        )
      }
    }
    action.payload.recoveryPolicyConfigJson?.let { rawRecovery ->
      if (RecorderSensitiveDataGuard.containsSensitiveToken(rawRecovery)) {
        return AppResult.Failure(
          UabError.Validation("Sensitive credentials or tokens are not permitted inside recovery configuration.")
        )
      }
    }
    if (action.actionType == RecordedActionType.EXTRACT_DATA) {
      if (action.payload.extractionDefinitionId.isNullOrBlank()) {
        return AppResult.Failure(
          UabError.Validation("EXTRACT_DATA requires a valid extractionDefinitionId.")
        )
      }
    }
    if (action.actionType.isConditionalControlFlow()) {
      if (action.payload.conditionBlockId.isNullOrBlank()) {
        return AppResult.Failure(
          UabError.Validation("${action.actionType.displayName} requires a valid conditionBlockId.")
        )
      }
      if (action.actionType == RecordedActionType.IF || action.actionType == RecordedActionType.ELSE_IF) {
        val rawExpr = action.payload.conditionExpressionJson
        if (rawExpr.isNullOrBlank()) {
          return AppResult.Failure(
            UabError.Validation("${action.actionType.displayName} requires a condition expression.")
          )
        }
        if (RecorderSensitiveDataGuard.containsSensitiveToken(rawExpr)) {
          return AppResult.Failure(
            UabError.Validation("Sensitive credentials or tokens are not permitted inside condition expressions.")
          )
        }
      }
    }
    if (action.actionType == RecordedActionType.SET_VARIABLE) {
      val opJson = action.payload.variableOperationJson
      if (opJson.isNullOrBlank()) {
        return AppResult.Failure(
          UabError.Validation("SET_VARIABLE action requires variableOperationJson.")
        )
      }
      if (RecorderSensitiveDataGuard.containsSensitiveToken(opJson) ||
        opJson.contains("document.cookie", ignoreCase = true) ||
        opJson.contains("localStorage", ignoreCase = true) ||
        opJson.contains("sessionStorage", ignoreCase = true)
      ) {
        return AppResult.Failure(
          UabError.Validation("Sensitive credentials, cookies, or browser storage keys are prohibited in SET_VARIABLE.")
        )
      }
    }
    if (action.actionType == RecordedActionType.EXECUTE_SCRIPT) {
      val scriptPayloadJson = action.payload.scriptExecutionPayloadJson
      if (scriptPayloadJson.isNullOrBlank()) {
        return AppResult.Failure(
          UabError.Validation("EXECUTE_SCRIPT action requires scriptExecutionPayloadJson.")
        )
      }
      if (!scriptPayloadJson.contains("\"scriptId\"") ||
        RecorderSensitiveDataGuard.containsSensitiveToken(scriptPayloadJson)
      ) {
        return AppResult.Failure(
          UabError.Validation("EXECUTE_SCRIPT action payload is malformed or contains prohibited sensitive tokens.")
        )
      }
    }
    if (action.actionType == RecordedActionType.VISUAL_CLICK) {
      val visualJson = action.payload.visualSelectorJson
      if (visualJson.isNullOrBlank()) {
        return AppResult.Failure(
          UabError.Validation("VISUAL_CLICK action requires visualSelectorJson.")
        )
      }
      if (!visualJson.contains("\"expectedText\"") ||
        RecorderSensitiveDataGuard.containsSensitiveToken(visualJson)
      ) {
        return AppResult.Failure(
          UabError.Validation("VISUAL_CLICK payload is malformed or contains prohibited sensitive tokens.")
        )
      }
    }
    if (action.actionType == RecordedActionType.KEY_PRESS) {
      val safeKey = RecorderSensitiveDataGuard.sanitizeKeyName(
        rawKey = action.payload.keyName,
        isSensitiveField = action.target.isSensitiveField,
      )
      if (safeKey == null) {
        return AppResult.Failure(
          UabError.Validation("KEY_PRESS action requires a valid key name (e.g., Enter, Backspace, Delete, Tab, Escape).")
        )
      }
      if (action.payload.keyRepeatCount !in 1..50) {
        return AppResult.Failure(
          UabError.Validation("KEY_PRESS repeat count must be between 1 and 50.")
        )
      }
    }
    if (action.actionType == RecordedActionType.LABEL) {
      val label = action.payload.labelName?.trim().orEmpty()
      if (label.isEmpty() || label.length > 64) {
        return AppResult.Failure(
          UabError.Validation("Label step requires a label name (1–64 characters).")
        )
      }
      if (RecorderSensitiveDataGuard.containsSensitiveToken(label)) {
        return AppResult.Failure(
          UabError.Validation("Sensitive credentials or tokens are not permitted in label names.")
        )
      }
    }
    if (action.actionType == RecordedActionType.GOTO_LABEL) {
      val targetLabel = action.payload.targetLabelName?.trim().orEmpty()
      if (targetLabel.isEmpty() || targetLabel.length > 64) {
        return AppResult.Failure(
          UabError.Validation("Go to Label step requires a target label name (1–64 characters).")
        )
      }
      if (RecorderSensitiveDataGuard.containsSensitiveToken(targetLabel)) {
        return AppResult.Failure(
          UabError.Validation("Sensitive credentials or tokens are not permitted in label references.")
        )
      }
    }
    if (action.actionType == RecordedActionType.LOOP_START) {
      if (action.payload.loopBlockId.isNullOrBlank()) {
        return AppResult.Failure(
          UabError.Validation("Loop Start requires a valid loopBlockId.")
        )
      }
      val count = action.payload.loopCount ?: 0
      if (count !in 1..RecordingBlockIntegrityValidator.MAX_LOOP_COUNT) {
        return AppResult.Failure(
          UabError.Validation("Loop repeat count must be between 1 and ${RecordingBlockIntegrityValidator.MAX_LOOP_COUNT}.")
        )
      }
      val indexVar = action.payload.loopIndexVariable?.trim().orEmpty()
      if (indexVar.isNotEmpty()) {
        if (!indexVar.matches(Regex("^[A-Za-z_][A-Za-z0-9_]{0,31}$")) ||
          RecorderSensitiveDataGuard.containsSensitiveToken(indexVar)
        ) {
          return AppResult.Failure(
            UabError.Validation("Loop index variable name must start with a letter or underscore (letters, digits, underscores only).")
          )
        }
      }
    }
    if (action.actionType == RecordedActionType.LOOP_END) {
      if (action.payload.loopBlockId.isNullOrBlank()) {
        return AppResult.Failure(
          UabError.Validation("Loop End requires a valid loopBlockId.")
        )
      }
    }
    if (action.actionType == RecordedActionType.DO_JOB) {
      val jobId = action.payload.jobRecordingId?.trim().orEmpty()
      if (jobId.isEmpty()) {
        return AppResult.Failure(
          UabError.Validation("Do Job step requires a selected automation flow/job.")
        )
      }
      if (jobId == action.recordingId) {
        return AppResult.Failure(
          UabError.Validation("A flow cannot call itself directly in a Do Job step.")
        )
      }
      val repeat = action.payload.jobRepeatCount ?: 1
      if (repeat !in 1..20) {
        return AppResult.Failure(
          UabError.Validation("Do Job repeat count must be between 1 and 20.")
        )
      }
    }
    if (action.actionType == RecordedActionType.WAIT_DELAY) {
      val delayMs = action.payload.delayMillis ?: 0L
      if (delayMs !in 100L..60_000L) {
        return AppResult.Failure(
          UabError.Validation("Wait Delay duration must be between 100 ms and 60,000 ms (60s).")
        )
      }
    }
    if (action.actionType == RecordedActionType.NAVIGATE_URL) {
      val rawUrl = action.payload.navigateUrl?.trim().orEmpty()
      if (rawUrl.isEmpty() || rawUrl.length > 2048) {
        return AppResult.Failure(
          UabError.Validation("Open URL step requires a valid http:// or https:// website address.")
        )
      }
      val lower = rawUrl.lowercase()
      if (lower.startsWith("javascript:") || lower.startsWith("file:") || lower.startsWith("data:")) {
        return AppResult.Failure(
          UabError.Validation("Unsupported URL scheme in Open URL step. Use http:// or https://.")
        )
      }
      val containsTemplate = rawUrl.contains("{{") && rawUrl.contains("}}")
      if (!containsTemplate && com.uab.core.UrlNormalizer.normalizeStartUrl(rawUrl) == null) {
        return AppResult.Failure(
          UabError.Validation("Open URL step requires a valid website address (e.g. https://example.com).")
        )
      }
      if (RecorderSensitiveDataGuard.containsSensitiveToken(rawUrl)) {
        return AppResult.Failure(
          UabError.Validation("Sensitive credentials or tokens are not permitted in Open URL steps.")
        )
      }
    }
    if (action.actionType == RecordedActionType.SWITCH_PROFILE) {
      val mode = action.payload.resolvedProfileSwitchMode()
      val expr = action.payload.targetProfileNumberExpression?.trim().orEmpty()
      if (expr.isNotEmpty() && RecorderSensitiveDataGuard.containsSensitiveToken(expr)) {
        return AppResult.Failure(
          UabError.Validation("Sensitive credentials or tokens are not permitted in Switch Profile expressions.")
        )
      }
      if (mode == ProfileSwitchTargetMode.SPECIFIC_NUMBER) {
        val targetNum = action.payload.targetProfileNumber
        val targetId = action.payload.targetProfileId?.trim().orEmpty()
        if ((targetNum == null || targetNum < 1) && targetId.isEmpty() && expr.isEmpty()) {
          return AppResult.Failure(
            UabError.Validation("Switch Profile step requires a target profile number (>= 1), selected profile, or variable expression.")
          )
        }
      }
      action.payload.conditionExpressionJson?.takeIf { it.isNotBlank() }?.let { rawCond ->
        if (RecorderSensitiveDataGuard.containsSensitiveToken(rawCond)) {
          return AppResult.Failure(
            UabError.Validation("Sensitive credentials or tokens are not permitted inside Switch Profile conditions.")
          )
        }
      }
      action.payload.navigateUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { rawUrl ->
        val lower = rawUrl.lowercase()
        if (lower.startsWith("javascript:") || lower.startsWith("file:") || lower.startsWith("data:")) {
          return AppResult.Failure(
            UabError.Validation("Unsupported URL scheme in Switch Profile post-switch URL. Use http:// or https://.")
          )
        }
        val containsTemplate = rawUrl.contains("{{") && rawUrl.contains("}}")
        if (!containsTemplate && com.uab.core.UrlNormalizer.normalizeStartUrl(rawUrl) == null) {
          return AppResult.Failure(
            UabError.Validation("Switch Profile optional URL must be a valid http:// or https:// address.")
          )
        }
        if (RecorderSensitiveDataGuard.containsSensitiveToken(rawUrl)) {
          return AppResult.Failure(
            UabError.Validation("Sensitive credentials or tokens are not permitted in Switch Profile URLs.")
          )
        }
      }
    }
    if (action.actionType == RecordedActionType.SWITCH_TAB) {
      val mode = action.payload.resolvedTabSwitchMode()
      val expr = action.payload.targetTabNumberExpression?.trim().orEmpty()
      if (expr.isNotEmpty() && RecorderSensitiveDataGuard.containsSensitiveToken(expr)) {
        return AppResult.Failure(
          UabError.Validation("Sensitive credentials or tokens are not permitted in Switch Tab expressions.")
        )
      }
      if (mode == TabSwitchTargetMode.SPECIFIC_NUMBER) {
        val targetNum = action.payload.targetTabNumber
        if ((targetNum == null || targetNum < 1) && expr.isEmpty()) {
          return AppResult.Failure(
            UabError.Validation("Switch Tab step requires a target tab number (>= 1) or variable expression.")
          )
        }
      }
      action.payload.navigateUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { rawUrl ->
        val lower = rawUrl.lowercase()
        if (lower.startsWith("javascript:") || lower.startsWith("file:") || lower.startsWith("data:")) {
          return AppResult.Failure(
            UabError.Validation("Unsupported URL scheme in Switch Tab optional URL. Use http:// or https://.")
          )
        }
        val containsTemplate = rawUrl.contains("{{") && rawUrl.contains("}}")
        if (!containsTemplate && com.uab.core.UrlNormalizer.normalizeStartUrl(rawUrl) == null) {
          return AppResult.Failure(
            UabError.Validation("Switch Tab optional URL must be a valid http:// or https:// address.")
          )
        }
        if (RecorderSensitiveDataGuard.containsSensitiveToken(rawUrl)) {
          return AppResult.Failure(
            UabError.Validation("Sensitive credentials or tokens are not permitted in Switch Tab URLs.")
          )
        }
      }
    }
    if (action.actionType == RecordedActionType.OPEN_BOOKMARK) {
      val expr = action.payload.targetBookmarkNumberExpression?.trim().orEmpty()
      val targetNum = action.payload.targetBookmarkNumber
      val targetId = action.payload.targetBookmarkId?.trim().orEmpty()
      if (expr.isNotEmpty() && RecorderSensitiveDataGuard.containsSensitiveToken(expr)) {
        return AppResult.Failure(
          UabError.Validation("Sensitive credentials or tokens are not permitted in Open Bookmark expressions.")
        )
      }
      if ((targetNum == null || targetNum < 1) && targetId.isEmpty() && expr.isEmpty()) {
        return AppResult.Failure(
          UabError.Validation("Open Bookmark step requires a universal bookmark number (>= 1), selected bookmark, or variable expression.")
        )
      }
    }
    if (action.actionType == RecordedActionType.DOWNLOAD_CONFIRM) {
      val dec = action.payload.downloadDecision?.trim().orEmpty()
      if (dec.isEmpty() || DownloadConfirmDecision.entries.none { it.name == dec }) {
        return AppResult.Failure(
          UabError.Validation("Download Confirm step requires a valid decision (APPROVE or DECLINE).")
        )
      }
      val treeUri = action.payload.downloadTreeUri?.trim().orEmpty()
      if (treeUri.isNotEmpty() && !treeUri.startsWith("content://")) {
        return AppResult.Failure(
          UabError.Validation("Saved download folder URI must be a valid Android SAF content:// URI.")
        )
      }
      val filename = action.payload.downloadFilenamePattern?.trim().orEmpty()
      if (filename.isNotEmpty() && RecorderSensitiveDataGuard.containsSensitiveToken(filename)) {
        return AppResult.Failure(
          UabError.Validation("Sensitive tokens are not permitted in download filename patterns.")
        )
      }
    }
    if (action.actionType == RecordedActionType.DIALOG_RESPONSE) {
      val dec = action.payload.dialogDecision?.trim().orEmpty()
      if (dec.isEmpty() || JsDialogActionDecision.entries.none { it.name == dec }) {
        return AppResult.Failure(
          UabError.Validation("Dialog Response step requires a valid decision (CONFIRM or CANCEL).")
        )
      }
      val promptText = action.payload.dialogPromptText.orEmpty()
      if (promptText.isNotEmpty() && RecorderSensitiveDataGuard.containsSensitiveToken(promptText)) {
        return AppResult.Failure(
          UabError.Validation("Sensitive credentials or tokens are not permitted in prompt dialog text.")
        )
      }
    }
    if (action.actionType == RecordedActionType.PERMISSION_RESPONSE) {
      val dec = action.payload.permissionDecision?.trim().orEmpty()
      if (dec.isEmpty() || PermissionActionDecision.entries.none { it.name == dec }) {
        return AppResult.Failure(
          UabError.Validation("Site Permission step requires a valid decision (ALLOW or DENY).")
        )
      }
    }
    if (action.actionType == RecordedActionType.UPLOAD_FROM_VAULT) {
      val rawMode = action.payload.uploadSelectionMode?.trim().orEmpty()
      if (rawMode.isNotEmpty() && VaultUploadSelectionMode.entries.none { it.name == rawMode }) {
        return AppResult.Failure(
          UabError.Validation("Upload From Vault step has an invalid selection mode.")
        )
      }
      val pattern = action.payload.uploadFilePattern?.trim().orEmpty()
      if (pattern.isNotEmpty() && RecorderSensitiveDataGuard.containsSensitiveToken(pattern)) {
        return AppResult.Failure(
          UabError.Validation("Sensitive tokens are not permitted in upload filename patterns.")
        )
      }
      val maxFiles = action.payload.uploadMaxFiles
      if (maxFiles != null && maxFiles !in 1..20) {
        return AppResult.Failure(
          UabError.Validation("Upload From Vault max files must be between 1 and 20.")
        )
      }
    }
    if (action.actionType == RecordedActionType.BROWSER_ACTION) {
      val act = action.payload.browserActionType?.trim().orEmpty()
      if (act.isEmpty() || BrowserNavigationActionType.entries.none { it.name == act }) {
        return AppResult.Failure(
          UabError.Validation("Browser Action step requires a valid action (Back, Forward, Reload, Home, or View Mode).")
        )
      }
      if (act == BrowserNavigationActionType.SET_USER_AGENT.name) {
        val mode = action.payload.userAgentMode?.trim().orEmpty()
        if (mode !in setOf("MOBILE", "DESKTOP")) {
          return AppResult.Failure(
            UabError.Validation("Set View Mode action requires MOBILE or DESKTOP.")
          )
        }
      }
    }
    if (action.actionType == RecordedActionType.COMMENT) {
      val note = action.payload.commentText.orEmpty()
      if (note.length > 500) {
        return AppResult.Failure(
          UabError.Validation("Note text must be 500 characters or fewer.")
        )
      }
      if (RecorderSensitiveDataGuard.containsSensitiveToken(note)) {
        return AppResult.Failure(
          UabError.Validation("Sensitive credentials or tokens are not permitted in Note steps.")
        )
      }
    }

    // Re-sanitize defensively so sensitive values can never bypass validation into Room storage.
    val originalInput = action.payload.inputText
    val safeTarget = RecorderSensitiveDataGuard.sanitizeTarget(action.target)
    val safePayload = RecorderSensitiveDataGuard.sanitizePayload(action.payload, safeTarget)
    if (safeTarget.isSensitiveField && !safePayload.inputText.isNullOrEmpty()) {
      return AppResult.Failure(
        UabError.Validation("Sensitive field input values cannot be persisted in recordings.")
      )
    }
    val valueWasRedactedAsSensitive = !originalInput.isNullOrBlank() &&
      RecorderSensitiveDataGuard.containsSensitiveToken(originalInput)
    val safeDescription = if (safeTarget.isSensitiveField || valueWasRedactedAsSensitive || safePayload.isValueRedacted) {
      val baseDesc = RecorderSensitiveDataGuard.sanitizeText(action.description, MAX_DESCRIPTION_LENGTH)
      if (!originalInput.isNullOrBlank() && baseDesc.contains(originalInput)) {
        "Enter sensitive value into ${safeTarget.preferredDisplayLabel()} (redacted)"
      } else {
        baseDesc.ifBlank { action.actionType.displayName }
      }
    } else {
      RecorderSensitiveDataGuard.sanitizeText(action.description, MAX_DESCRIPTION_LENGTH)
        .ifBlank { action.actionType.displayName }
    }
    return AppResult.Success(
      action.copy(
        description = safeDescription,
        payload = safePayload,
        target = safeTarget,
      )
    )
  }

  fun validateDraft(draft: RecordingDraft): AppResult<RecordingDraft> {
    val nameResult = validateRecordingName(draft.name)
    if (nameResult is AppResult.Failure) return nameResult
    if (draft.profileId.isBlank()) {
      return AppResult.Failure(UabError.Validation("Recording draft must be bound to a profileId."))
    }
    val validatedActions = mutableListOf<RecordedActionRecord>()
    draft.actions.forEachIndexed { idx, action ->
      val res = validateAction(action.copy(recordingId = draft.id, sequenceNumber = idx + 1))
      if (res is AppResult.Failure) return res
      validatedActions.add((res as AppResult.Success).value)
    }
    val blockValidation = RecordingBlockIntegrityValidator.validate(validatedActions)
    if (blockValidation is AppResult.Failure) return blockValidation
    return AppResult.Success(
      draft.copy(
        name = (nameResult as AppResult.Success).value,
        description = RecorderSensitiveDataGuard.sanitizeText(draft.description, MAX_DESCRIPTION_LENGTH),
        actionCount = validatedActions.size,
        actions = validatedActions,
      )
    )
  }
}
