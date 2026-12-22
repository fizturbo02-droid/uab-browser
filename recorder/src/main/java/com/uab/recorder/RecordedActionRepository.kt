package com.uab.recorder

import com.uab.core.AppResult
import com.uab.core.UabError
import com.uab.core.UrlNormalizer
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.repository.RecordingPersistenceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.util.UUID

/**
 * Domain repository bridging RecordingDraft / RecordedActionRecord models with Room persistence
 * and versioned validated JSON serialization.
 */
class RecordedActionRepository(
  private val persistence: RecordingPersistenceRepository,
) {
  fun observeAllRecordings(): Flow<List<RecordingDraft>> =
    persistence.observeAllSessions().map { list -> list.map(::sessionEntityToSummaryDraft) }

  fun observeRecordingsForProfile(profileId: String): Flow<List<RecordingDraft>> =
    persistence.observeSessionsForProfile(profileId).map { list -> list.map(::sessionEntityToSummaryDraft) }

  fun observeRecordingDraft(recordingId: String): Flow<RecordingDraft?> =
    combine(
      persistence.observeSession(recordingId),
      persistence.observeActions(recordingId),
    ) { session, actions ->
      session?.let { s ->
        sessionEntityToSummaryDraft(s).copy(
          actions = actions.mapNotNull(::actionEntityToRecord),
        )
      }
    }

  suspend fun getRecordingDraft(recordingId: String): RecordingDraft? {
    val session = persistence.getSession(recordingId) ?: return null
    val actions = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord)
    return sessionEntityToSummaryDraft(session).copy(actions = actions)
  }

  suspend fun saveRecordingDraft(draft: RecordingDraft): AppResult<RecordingDraft> {
    val validated = RecordingValidator.validateDraft(draft)
    if (validated is AppResult.Failure) return validated
    val cleanDraft = (validated as AppResult.Success).value
    val now = System.currentTimeMillis()
    val sessionEntity = RecordingSessionEntity(
      id = cleanDraft.id,
      name = cleanDraft.name,
      description = cleanDraft.description,
      profileId = cleanDraft.profileId,
      sourceTabId = cleanDraft.sourceTabId,
      startUrl = RecorderSensitiveDataGuard.sanitizeUrl(cleanDraft.startUrl),
      startTimestampMillis = cleanDraft.startTimestampMillis,
      endTimestampMillis = cleanDraft.endTimestampMillis,
      status = cleanDraft.status.name,
      actionCount = cleanDraft.actions.size,
      createdAtMillis = cleanDraft.createdAtMillis,
      updatedAtMillis = now,
    )
    val actionEntities = cleanDraft.actions.mapIndexed { idx, record ->
      recordToEntity(record.copy(recordingId = cleanDraft.id, sequenceNumber = idx + 1))
    }
    persistence.saveSessionWithActions(sessionEntity, actionEntities)
    return AppResult.Success(cleanDraft.copy(updatedAtMillis = now, actionCount = actionEntities.size))
  }

  suspend fun renameRecording(
    recordingId: String,
    newName: String,
    newDescription: String? = null,
  ): AppResult<Unit> {
    val nameResult = RecordingValidator.validateRecordingName(newName)
    if (nameResult is AppResult.Failure) return nameResult
    val existing = persistence.getSession(recordingId)
      ?: return AppResult.Failure(UabError.Validation("Recording not found."))
    val safeDesc = RecorderSensitiveDataGuard.sanitizeText(
      newDescription ?: existing.description,
      RecordingValidator.MAX_DESCRIPTION_LENGTH,
    )
    persistence.updateSessionMetadata(
      recordingId = recordingId,
      name = (nameResult as AppResult.Success).value,
      description = safeDesc,
      updatedAtMillis = System.currentTimeMillis(),
    )
    return AppResult.Success(Unit)
  }

  suspend fun updateStartUrl(
    recordingId: String,
    rawStartUrl: String,
  ): AppResult<String> {
    persistence.getSession(recordingId)
      ?: return AppResult.Failure(UabError.Validation("Recording not found."))
    val normalized = UrlNormalizer.normalizeStartUrl(rawStartUrl)
      ?: return AppResult.Failure(
        UabError.Validation("Start website address must be a valid full http:// or https:// URL.")
      )
    val sanitized = RecorderSensitiveDataGuard.sanitizeUrl(normalized)
    persistence.updateSessionStartUrl(
      recordingId = recordingId,
      startUrl = sanitized,
      updatedAtMillis = System.currentTimeMillis(),
    )
    return AppResult.Success(sanitized)
  }

  suspend fun updateActionDescription(
    recordingId: String,
    actionId: String,
    newDescription: String,
  ): AppResult<Unit> {
    val actions = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord)
    val idx = actions.indexOfFirst { it.id == actionId }
    if (idx == -1) return AppResult.Failure(UabError.Validation("Recorded action not found."))
    val safeDesc = RecorderSensitiveDataGuard.sanitizeText(newDescription, RecordingValidator.MAX_DESCRIPTION_LENGTH)
    if (safeDesc.isBlank()) {
      return AppResult.Failure(UabError.Validation("Action description cannot be empty."))
    }
    val updated = actions.toMutableList()
    updated[idx] = updated[idx].copy(description = safeDesc)
    persistence.replaceActions(
      recordingId = recordingId,
      actions = updated.mapIndexed { i, rec -> recordToEntity(rec.copy(sequenceNumber = i + 1)) },
      updatedAtMillis = System.currentTimeMillis(),
    )
    return AppResult.Success(Unit)
  }

  /**
   * Persists a user-approved updated target element (durable selector, accessible metadata,
   * and safe attributes) for a single recorded action without altering step ordering or safety flags.
   */
  suspend fun updateActionTarget(
    recordingId: String,
    actionId: String,
    newTarget: RecordedTargetMetadata,
    newDescription: String? = null,
  ): AppResult<Unit> {
    val actions = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord)
    val idx = actions.indexOfFirst { it.id == actionId }
    if (idx == -1) return AppResult.Failure(UabError.Validation("Recorded action not found."))
    val primary = newTarget.primarySelector
    if (primary == null || primary.value.isBlank() || primary.value.contains("data-uab-smart-idx")) {
      return AppResult.Failure(UabError.Validation("Updated target must include a valid durable selector."))
    }
    val existing = actions[idx]
    val sanitizedTarget = RecorderSensitiveDataGuard.sanitizeTarget(newTarget)
    val safeDesc = newDescription?.trim()?.takeIf { it.isNotBlank() }
      ?.let { RecorderSensitiveDataGuard.sanitizeText(it, RecordingValidator.MAX_DESCRIPTION_LENGTH) }
      ?: existing.description
    val updated = actions.toMutableList()
    updated[idx] = existing.copy(
      description = safeDesc,
      target = sanitizedTarget,
    )
    persistence.replaceActions(
      recordingId = recordingId,
      actions = updated.mapIndexed { i, rec -> recordToEntity(rec.copy(sequenceNumber = i + 1)) },
      updatedAtMillis = System.currentTimeMillis(),
    )
    return AppResult.Success(Unit)
  }

  suspend fun reorderAction(
    recordingId: String,
    actionId: String,
    moveUp: Boolean,
  ): AppResult<Unit> {
    val actions = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord).toMutableList()
    val index = actions.indexOfFirst { it.id == actionId }
    if (index == -1) return AppResult.Failure(UabError.Validation("Recorded action not found."))
    val targetIndex = if (moveUp) index - 1 else index + 1
    if (targetIndex !in actions.indices) return AppResult.Success(Unit)
    val moved = actions.removeAt(index)
    actions.add(targetIndex, moved)
    val renumbered = actions.mapIndexed { i, rec -> rec.copy(sequenceNumber = i + 1) }
    val blockCheck = RecordingBlockIntegrityValidator.validate(renumbered)
    if (blockCheck is AppResult.Failure) {
      return AppResult.Failure(
        UabError.Validation("Cannot move step here because it would break an IF/ELSE or LOOP block: ${blockCheck.error.message}")
      )
    }
    persistence.replaceActions(
      recordingId = recordingId,
      actions = renumbered.map(::recordToEntity),
      updatedAtMillis = System.currentTimeMillis(),
    )
    return AppResult.Success(Unit)
  }

  /**
   * Safely deletes an action without leaving dangling conditional or loop boundaries:
   * - Deleting IF or END_IF unwraps all control-flow markers for that conditionBlockId cleanly
   *   (preserving ordinary recorded steps inside the block unless deleteEntireBlockWhenIfSelected is true).
   * - Deleting LOOP_START or LOOP_END unwraps the loop markers (preserving inner steps) or deletes
   *   the entire loop block when deleteEntireBlockWhenIfSelected is true.
   * - Deleting ELSE_IF or ELSE removes only that branch marker while keeping IF/END_IF intact.
   */
  suspend fun deleteAction(
    recordingId: String,
    actionId: String,
    deleteEntireBlockWhenIfSelected: Boolean = false,
  ): AppResult<Unit> {
    val existing = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord)
    val target = existing.firstOrNull { it.id == actionId }
      ?: return AppResult.Failure(UabError.Validation("Recorded action not found."))

    val remaining = when (target.actionType) {
      RecordedActionType.IF, RecordedActionType.END_IF -> {
        val blockId = target.payload.conditionBlockId
        if (deleteEntireBlockWhenIfSelected && !blockId.isNullOrBlank()) {
          val ifIdx = existing.indexOfFirst { it.actionType == RecordedActionType.IF && it.payload.conditionBlockId == blockId }
          val endIdx = existing.indexOfLast { it.actionType == RecordedActionType.END_IF && it.payload.conditionBlockId == blockId }
          if (ifIdx >= 0 && endIdx >= ifIdx) {
            existing.filterIndexed { idx, _ -> idx < ifIdx || idx > endIdx }
          } else {
            existing.filterNot { it.id == actionId }
          }
        } else if (!blockId.isNullOrBlank()) {
          existing.filterNot { it.actionType.isConditionalControlFlow() && it.payload.conditionBlockId == blockId }
        } else {
          existing.filterNot { it.id == actionId }
        }
      }
      RecordedActionType.LOOP_START, RecordedActionType.LOOP_END -> {
        val loopId = target.payload.loopBlockId
        if (deleteEntireBlockWhenIfSelected && !loopId.isNullOrBlank()) {
          val startIdx = existing.indexOfFirst { it.actionType == RecordedActionType.LOOP_START && it.payload.loopBlockId == loopId }
          val endIdx = existing.indexOfLast { it.actionType == RecordedActionType.LOOP_END && it.payload.loopBlockId == loopId }
          if (startIdx >= 0 && endIdx >= startIdx) {
            existing.filterIndexed { idx, _ -> idx < startIdx || idx > endIdx }
          } else {
            existing.filterNot { it.id == actionId }
          }
        } else if (!loopId.isNullOrBlank()) {
          existing.filterNot { it.actionType.isLoopControlFlow() && it.payload.loopBlockId == loopId }
        } else {
          existing.filterNot { it.id == actionId }
        }
      }
      RecordedActionType.ELSE_IF, RecordedActionType.ELSE -> {
        existing.filterNot { it.id == actionId }
      }
      else -> existing.filterNot { it.id == actionId }
    }

    val renumbered = remaining.mapIndexed { i, rec -> rec.copy(sequenceNumber = i + 1) }
    val blockCheck = RecordingBlockIntegrityValidator.validate(renumbered)
    if (blockCheck is AppResult.Failure) return blockCheck

    persistence.replaceActions(
      recordingId = recordingId,
      actions = renumbered.map(::recordToEntity),
      updatedAtMillis = System.currentTimeMillis(),
    )
    return AppResult.Success(Unit)
  }

  /**
   * Creates and persists a new empty automation flow draft bound to the specified profile.
   */
  suspend fun createEmptyDraft(
    profileId: String,
    name: String,
    startUrl: String = "",
    description: String = "",
    sourceTabId: String? = null,
  ): AppResult<RecordingDraft> {
    val nameResult = RecordingValidator.validateRecordingName(name)
    if (nameResult is AppResult.Failure) return nameResult
    if (profileId.isBlank()) {
      return AppResult.Failure(UabError.Validation("Automation flow must be bound to a browser profile."))
    }
    val normalizedStartUrl = if (startUrl.isBlank()) {
      ""
    } else {
      UrlNormalizer.normalizeStartUrl(startUrl)
        ?: return AppResult.Failure(
          UabError.Validation("Start website address must be a valid full http:// or https:// URL.")
        )
    }
    val now = System.currentTimeMillis()
    val cleanDraft = RecordingDraft(
      id = "flow_${UUID.randomUUID().toString().take(12)}",
      name = (nameResult as AppResult.Success).value,
      description = RecorderSensitiveDataGuard.sanitizeText(description, RecordingValidator.MAX_DESCRIPTION_LENGTH),
      profileId = profileId,
      sourceTabId = sourceTabId.orEmpty(),
      startUrl = RecorderSensitiveDataGuard.sanitizeUrl(normalizedStartUrl),
      startTimestampMillis = now,
      endTimestampMillis = now,
      status = RecordingSessionStatus.COMPLETED,
      actionCount = 0,
      createdAtMillis = now,
      updatedAtMillis = now,
      actions = emptyList(),
    )
    return saveRecordingDraft(cleanDraft)
  }

  /**
   * Inserts any supported user-authored interaction step (Click, Input, Scroll/Slide, Select Option,
   * Checkbox, Form Submit, Wait) into an automation flow with full validation & redaction.
   */
  suspend fun addFlexibleAction(
    recordingId: String,
    actionType: RecordedActionType,
    target: RecordedTargetMetadata,
    payload: RecordedActionPayload,
    description: String? = null,
    insertAtIndex: Int? = null,
  ): AppResult<RecordedActionRecord> {
    val existingSession = persistence.getSession(recordingId)
      ?: return AppResult.Failure(UabError.Validation("Automation flow not found."))
    val requiresSelector = actionType in setOf(
      RecordedActionType.CLICK,
      RecordedActionType.INPUT,
      RecordedActionType.TEXT_CHANGE,
      RecordedActionType.SELECT_OPTION,
      RecordedActionType.CHECKBOX_CHANGE,
      RecordedActionType.RADIO_CHANGE,
      RecordedActionType.FORM_SUBMIT,
    )
    if (requiresSelector && target.allCandidateSelectors().isEmpty()) {
      return AppResult.Failure(
        UabError.Validation("${actionType.displayName} requires a selected or pasted element selector.")
      )
    }
    val current = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord).toMutableList()
    val now = System.currentTimeMillis()
    val defaultDescription = buildDefaultFlexibleDescription(actionType, target, payload)
    val rawRecord = RecordedActionRecord(
      id = UUID.randomUUID().toString(),
      recordingId = existingSession.id,
      sequenceNumber = current.size + 1,
      actionType = actionType,
      description = description?.trim()?.takeIf { it.isNotBlank() } ?: defaultDescription,
      payload = payload.copy(
        pageUrl = payload.pageUrl.ifBlank { existingSession.startUrl },
      ),
      target = target,
      timestampMillis = now,
    )
    val validated = RecordingValidator.validateAction(rawRecord)
    if (validated is AppResult.Failure) return validated
    val cleanRecord = (validated as AppResult.Success).value
    val insertPos = insertAtIndex?.coerceIn(0, current.size) ?: current.size
    current.add(insertPos, cleanRecord)
    val renumbered = current.mapIndexed { i, rec -> rec.copy(sequenceNumber = i + 1) }
    val blockCheck = RecordingBlockIntegrityValidator.validate(renumbered)
    if (blockCheck is AppResult.Failure) return AppResult.Failure(blockCheck.error)
    persistence.replaceActions(
      recordingId = recordingId,
      actions = renumbered.map(::recordToEntity),
      updatedAtMillis = now,
    )
    return AppResult.Success(renumbered[insertPos])
  }

  /**
   * Duplicates a non-conditional step immediately after the original step.
   */
  suspend fun duplicateAction(
    recordingId: String,
    actionId: String,
  ): AppResult<RecordedActionRecord> {
    val current = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord).toMutableList()
    val idx = current.indexOfFirst { it.id == actionId }
    if (idx < 0) return AppResult.Failure(UabError.Validation("Recorded action not found."))
    val source = current[idx]
    if (source.actionType.isBlockControlFlow()) {
      return AppResult.Failure(
        UabError.Validation("Conditional and loop block markers cannot be duplicated individually.")
      )
    }
    val now = System.currentTimeMillis()
    val copy = source.copy(
      id = UUID.randomUUID().toString(),
      timestampMillis = now,
    )
    val insertPos = idx + 1
    current.add(insertPos, copy)
    val renumbered = current.mapIndexed { i, rec -> rec.copy(sequenceNumber = i + 1) }
    val blockCheck = RecordingBlockIntegrityValidator.validate(renumbered)
    if (blockCheck is AppResult.Failure) return AppResult.Failure(blockCheck.error)
    persistence.replaceActions(
      recordingId = recordingId,
      actions = renumbered.map(::recordToEntity),
      updatedAtMillis = now,
    )
    return AppResult.Success(renumbered[insertPos])
  }

  /**
   * Inserts a paired LOOP_START / LOOP_END repeat block at [insertAtIndex] (or at the end if null).
   */
  suspend fun addLoopBlock(
    recordingId: String,
    loopCount: Int,
    loopIndexVariable: String? = null,
    pageUrl: String = "",
    customDescription: String? = null,
    insertAtIndex: Int? = null,
  ): AppResult<Pair<RecordedActionRecord, RecordedActionRecord>> {
    val existingSession = persistence.getSession(recordingId)
      ?: return AppResult.Failure(UabError.Validation("Automation flow not found."))
    val safeCount = loopCount.coerceIn(1, RecordingBlockIntegrityValidator.MAX_LOOP_COUNT)
    val cleanVar = loopIndexVariable?.trim()?.takeIf { it.isNotBlank() }
    val loopId = "loop_${UUID.randomUUID().toString().take(8)}"
    val now = System.currentTimeMillis()
    val effectiveUrl = RecorderSensitiveDataGuard.sanitizeUrl(pageUrl.ifBlank { existingSession.startUrl })
    val startDesc = customDescription?.trim()?.takeIf { it.isNotBlank() }
      ?: buildString {
        append("Repeat ${safeCount}×")
        if (cleanVar != null) append(" (index: {{$cleanVar}})")
      }
    val startAction = RecordedActionRecord(
      id = UUID.randomUUID().toString(),
      recordingId = existingSession.id,
      sequenceNumber = 1,
      actionType = RecordedActionType.LOOP_START,
      description = startDesc,
      payload = RecordedActionPayload(
        pageUrl = effectiveUrl,
        loopBlockId = loopId,
        loopCount = safeCount,
        loopIndexVariable = cleanVar,
      ),
      target = RecordedTargetMetadata(tagName = "loop"),
      timestampMillis = now,
    )
    val endAction = RecordedActionRecord(
      id = UUID.randomUUID().toString(),
      recordingId = existingSession.id,
      sequenceNumber = 2,
      actionType = RecordedActionType.LOOP_END,
      description = "End Repeat Loop",
      payload = RecordedActionPayload(
        pageUrl = effectiveUrl,
        loopBlockId = loopId,
      ),
      target = RecordedTargetMetadata(tagName = "loop"),
      timestampMillis = now + 1,
    )
    val validatedStart = RecordingValidator.validateAction(startAction)
    if (validatedStart is AppResult.Failure) return validatedStart
    val validatedEnd = RecordingValidator.validateAction(endAction)
    if (validatedEnd is AppResult.Failure) return validatedEnd

    val current = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord).toMutableList()
    val insertPos = insertAtIndex?.coerceIn(0, current.size) ?: current.size
    current.add(insertPos, (validatedStart as AppResult.Success).value)
    current.add(insertPos + 1, (validatedEnd as AppResult.Success).value)
    val renumbered = current.mapIndexed { i, rec -> rec.copy(sequenceNumber = i + 1) }
    val blockCheck = RecordingBlockIntegrityValidator.validate(renumbered)
    if (blockCheck is AppResult.Failure) return AppResult.Failure(blockCheck.error)
    persistence.replaceActions(
      recordingId = recordingId,
      actions = renumbered.map(::recordToEntity),
      updatedAtMillis = now,
    )
    return AppResult.Success(renumbered[insertPos] to renumbered[insertPos + 1])
  }

  private fun buildDefaultFlexibleDescription(
    actionType: RecordedActionType,
    target: RecordedTargetMetadata,
    payload: RecordedActionPayload,
  ): String {
    val label = target.preferredDisplayLabel()
    return when (actionType) {
      RecordedActionType.CLICK -> "Click $label"
      RecordedActionType.INPUT, RecordedActionType.TEXT_CHANGE -> {
        val text = payload.inputText?.trim().orEmpty()
        if (target.isSensitiveField || payload.isValueRedacted) {
          "Type into $label (redacted)"
        } else if (text.isNotBlank()) {
          "Type \"${text.take(40)}\" into $label"
        } else {
          "Type into $label"
        }
      }
      RecordedActionType.SCROLL -> {
        val dir = payload.scrollDirection?.uppercase()
        val hasTarget = target.allCandidateSelectors().isNotEmpty()
        when (dir) {
          "DOWN" -> if (hasTarget) "Slide/Scroll down on $label" else "Slide/Scroll page down"
          "UP" -> if (hasTarget) "Slide/Scroll up on $label" else "Slide/Scroll page up"
          "LEFT" -> if (hasTarget) "Slide/Scroll left on $label" else "Slide/Scroll page left"
          "RIGHT" -> if (hasTarget) "Slide/Scroll right on $label" else "Slide/Scroll page right"
          else -> if (hasTarget) "Scroll to $label" else "Scroll page"
        }
      }
      RecordedActionType.WAIT_FOR_ELEMENT -> {
        val secs = ((payload.waitTimeoutMillis ?: 5_000L) / 1000L).coerceAtLeast(1L)
        "Wait for $label (${secs}s)"
      }
      RecordedActionType.SELECT_OPTION -> {
        val opt = payload.selectedOptionLabel ?: payload.selectedOptionValue ?: "option"
        "Select \"$opt\" in $label"
      }
      RecordedActionType.CHECKBOX_CHANGE -> {
        val verb = if (payload.checkedState == false) "Uncheck" else "Check"
        "$verb $label"
      }
      RecordedActionType.RADIO_CHANGE -> "Select radio $label"
      RecordedActionType.FORM_SUBMIT -> "Submit form $label"
      RecordedActionType.KEY_PRESS -> {
        val chord = payload.formattedKeyChord().ifBlank { "Enter" }
        val hasTarget = target.allCandidateSelectors().isNotEmpty()
        if (hasTarget) "Press $chord on $label" else "Press $chord"
      }
      RecordedActionType.LABEL -> "Label: ${payload.labelName?.trim().orEmpty().ifBlank { "checkpoint" }}"
      RecordedActionType.GOTO_LABEL -> "Go to Label: ${payload.targetLabelName?.trim().orEmpty().ifBlank { "checkpoint" }}"
      RecordedActionType.LOOP_START -> {
        val count = payload.loopCount ?: 1
        val varSuffix = payload.loopIndexVariable?.trim()?.takeIf { it.isNotBlank() }?.let { " (index: {{$it}})" }.orEmpty()
        "Repeat ${count}×$varSuffix"
      }
      RecordedActionType.LOOP_END -> "End Repeat Loop"
      RecordedActionType.DO_JOB -> {
        val jobLabel = payload.jobName?.trim()?.takeIf { it.isNotBlank() } ?: payload.jobRecordingId.orEmpty()
        val repeat = payload.jobRepeatCount ?: 1
        val suffix = if (repeat > 1) " (×$repeat)" else ""
        "Do Job: $jobLabel$suffix"
      }
      RecordedActionType.WAIT_DELAY -> "Wait ${payload.formattedDelay()}"
      RecordedActionType.NAVIGATE_URL -> "Open URL: ${payload.navigateUrl?.trim().orEmpty()}"
      RecordedActionType.SWITCH_PROFILE -> {
        val base = when (payload.resolvedProfileSwitchMode()) {
          ProfileSwitchTargetMode.NEXT_PROFILE ->
            if (payload.switchProfileWrapAround) "Switch to Next Profile (N+1, Rotate)" else "Switch to Next Profile (N+1)"
          ProfileSwitchTargetMode.PREVIOUS_PROFILE ->
            if (payload.switchProfileWrapAround) "Switch to Previous Profile (N-1, Rotate)" else "Switch to Previous Profile (N-1)"
          ProfileSwitchTargetMode.SPECIFIC_NUMBER -> {
            val expr = payload.targetProfileNumberExpression?.trim().orEmpty()
            val num = payload.targetProfileNumber
            val name = payload.targetProfileName?.trim().orEmpty()
            when {
              expr.isNotEmpty() -> "Switch to Profile $expr"
              num != null && name.isNotEmpty() -> "Switch to Profile #$num ($name)"
              num != null -> "Switch to Profile #$num"
              name.isNotEmpty() -> "Switch to Profile $name"
              else -> "Switch Profile"
            }
          }
        }
        val condSummary = payload.conditionSummary?.trim()?.takeIf { it.isNotEmpty() }
        if (condSummary != null) "$base if ${condSummary.take(60)}" else base
      }
      RecordedActionType.SWITCH_TAB -> {
        val base = when (payload.resolvedTabSwitchMode()) {
          TabSwitchTargetMode.NEXT_TAB ->
            if (payload.switchTabWrapAround) "Switch to Next Tab (N+1, Rotate)" else "Switch to Next Tab (N+1)"
          TabSwitchTargetMode.PREVIOUS_TAB ->
            if (payload.switchTabWrapAround) "Switch to Previous Tab (N-1, Rotate)" else "Switch to Previous Tab (N-1)"
          TabSwitchTargetMode.NEW_TAB -> {
            val url = payload.navigateUrl?.trim().orEmpty()
            if (url.isNotEmpty()) "Open New Tab ($url)" else "Open New Tab"
          }
          TabSwitchTargetMode.SPECIFIC_NUMBER -> {
            val expr = payload.targetTabNumberExpression?.trim().orEmpty()
            val num = payload.targetTabNumber
            when {
              expr.isNotEmpty() -> "Switch to Tab $expr"
              num != null -> "Switch to Tab #$num"
              else -> "Switch Tab"
            }
          }
        }
        val condSummary = payload.conditionSummary?.trim()?.takeIf { it.isNotEmpty() }
        if (condSummary != null) "$base if ${condSummary.take(60)}" else base
      }
      RecordedActionType.OPEN_BOOKMARK -> {
        val expr = payload.targetBookmarkNumberExpression?.trim().orEmpty()
        val num = payload.targetBookmarkNumber
        val title = payload.targetBookmarkTitle?.trim().orEmpty()
        val targetLabel = when {
          expr.isNotEmpty() -> "Bookmark $expr"
          num != null && title.isNotEmpty() -> "Bookmark #$num ($title)"
          num != null -> "Bookmark #$num"
          title.isNotEmpty() -> "Bookmark $title"
          else -> "Bookmark"
        }
        val suffix = if (payload.openBookmarkInNewTab) " in New Tab" else ""
        val condSummary = payload.conditionSummary?.trim()?.takeIf { it.isNotEmpty() }
        val base = "Open $targetLabel$suffix"
        if (condSummary != null) "$base if ${condSummary.take(60)}" else base
      }
      RecordedActionType.DOWNLOAD_CONFIRM -> {
        val dec = if (payload.resolvedDownloadDecision() == DownloadConfirmDecision.APPROVE) {
          "Yes / Save"
        } else {
          "No / Cancel"
        }
        val fileHint = payload.downloadFilenamePattern?.trim()?.takeIf { it.isNotEmpty() }
        if (fileHint != null) "Download ($dec): $fileHint" else "Download: $dec"
      }
      RecordedActionType.DIALOG_RESPONSE -> {
        val kind = when (payload.dialogType?.uppercase()) {
          "ALERT" -> "Alert"
          "CONFIRM" -> "Confirm"
          "PROMPT" -> "Prompt"
          else -> "Dialog"
        }
        val dec = if (payload.resolvedDialogDecision() == JsDialogActionDecision.CONFIRM) "OK/Yes" else "Cancel/No"
        val promptHint = payload.dialogPromptText?.trim()?.takeIf { it.isNotEmpty() }?.let { " \"${it.take(28)}\"" }.orEmpty()
        "$kind → $dec$promptHint"
      }
      RecordedActionType.PERMISSION_RESPONSE -> {
        val perms = if (payload.permissionTypes.isNotEmpty()) payload.permissionTypes.joinToString(", ") else "Site Permission"
        val dec = if (payload.resolvedPermissionDecision() == PermissionActionDecision.ALLOW) "Allow" else "Deny"
        "Permission ($dec): $perms"
      }
      RecordedActionType.UPLOAD_FROM_VAULT -> {
        val vaultLabel = payload.uploadVaultName?.trim()?.takeIf { it.isNotEmpty() } ?: "Default Vault"
        val mode = payload.resolvedUploadSelectionMode()
        val detail = when (mode) {
          VaultUploadSelectionMode.SPECIFIC_FILE, VaultUploadSelectionMode.MATCH_PATTERN ->
            payload.uploadFilePattern?.trim()?.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: " (${mode.displayName})"
          else -> " (${mode.displayName})"
        }
        "Upload from $vaultLabel$detail"
      }
      RecordedActionType.BROWSER_ACTION -> when (payload.resolvedBrowserActionType()) {
        BrowserNavigationActionType.BACK -> "Browser Back"
        BrowserNavigationActionType.FORWARD -> "Browser Forward"
        BrowserNavigationActionType.RELOAD -> "Reload Page"
        BrowserNavigationActionType.HOME -> "Open Start Page"
        BrowserNavigationActionType.SET_USER_AGENT -> {
          val mode = if (payload.userAgentMode?.uppercase() == "MOBILE") "Mobile" else "Desktop"
          "Switch to $mode View"
        }
      }
      RecordedActionType.SET_VARIABLE -> "Set Variable"
      RecordedActionType.COMMENT -> {
        val text = payload.commentText?.trim().orEmpty()
        if (text.isNotBlank()) "Note: ${text.take(60)}" else "Note"
      }
      else -> "${actionType.displayName} $label"
    }
  }

  /**
   * Manually inserts a WAIT_FOR_ELEMENT step into a recording draft.
   * WAIT_FOR_ELEMENT is strictly user-initiated and never auto-inferred.
   */
  suspend fun addManualWaitForElement(
    recordingId: String,
    target: RecordedTargetMetadata,
    pageUrl: String,
    timeoutMillis: Long = 5_000L,
    description: String? = null,
    insertAtIndex: Int? = null,
  ): AppResult<RecordedActionRecord> {
    val existingSession = persistence.getSession(recordingId)
      ?: return AppResult.Failure(UabError.Validation("Recording not found."))
    val current = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord).toMutableList()
    val now = System.currentTimeMillis()
    val rawRecord = RecordedActionRecord(
      id = UUID.randomUUID().toString(),
      recordingId = existingSession.id,
      sequenceNumber = current.size + 1,
      actionType = RecordedActionType.WAIT_FOR_ELEMENT,
      description = description?.takeIf { it.isNotBlank() }
        ?: "Wait for ${target.preferredDisplayLabel()} (${timeoutMillis / 1000}s)",
      payload = RecordedActionPayload(
        pageUrl = pageUrl,
        waitTimeoutMillis = timeoutMillis,
      ),
      target = target,
      timestampMillis = now,
    )
    val validated = RecordingValidator.validateAction(rawRecord)
    if (validated is AppResult.Failure) return validated
    val cleanRecord = (validated as AppResult.Success).value
    val insertPos = insertAtIndex?.coerceIn(0, current.size) ?: current.size
    current.add(insertPos, cleanRecord)
    persistence.replaceActions(
      recordingId = recordingId,
      actions = current.mapIndexed { i, rec -> recordToEntity(rec.copy(sequenceNumber = i + 1)) },
      updatedAtMillis = now,
    )
    return AppResult.Success(cleanRecord.copy(sequenceNumber = insertPos + 1))
  }

  /**
   * Inserts a Milestone 6 EXTRACT_DATA step referencing a persisted ExtractionDefinition.
   */
  suspend fun addExtractDataAction(
    recordingId: String,
    extractionDefinitionId: String,
    extractionDefinitionName: String,
    outputVariableName: String? = null,
    failurePolicy: String = "FAIL_EXECUTION",
    pageUrl: String = "",
    description: String? = null,
    insertAtIndex: Int? = null,
  ): AppResult<RecordedActionRecord> {
    val existingSession = persistence.getSession(recordingId)
      ?: return AppResult.Failure(UabError.Validation("Recording not found."))
    val current = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord).toMutableList()
    val now = System.currentTimeMillis()
    val varHint = outputVariableName?.takeIf { it.isNotBlank() }?.let { " → {{$it}}" }.orEmpty()
    val rawRecord = RecordedActionRecord(
      id = UUID.randomUUID().toString(),
      recordingId = existingSession.id,
      sequenceNumber = current.size + 1,
      actionType = RecordedActionType.EXTRACT_DATA,
      description = description?.takeIf { it.isNotBlank() }
        ?: "Extract \"$extractionDefinitionName\"$varHint",
      payload = RecordedActionPayload(
        pageUrl = pageUrl,
        extractionDefinitionId = extractionDefinitionId,
        extractionOutputVariable = outputVariableName?.takeIf { it.isNotBlank() },
        extractionFailurePolicy = failurePolicy,
      ),
      target = RecordedTargetMetadata(
        tagName = "document",
        accessibleName = extractionDefinitionName,
      ),
      timestampMillis = now,
    )
    val validated = RecordingValidator.validateAction(rawRecord)
    if (validated is AppResult.Failure) return validated
    val cleanRecord = (validated as AppResult.Success).value
    val insertPos = insertAtIndex?.coerceIn(0, current.size) ?: current.size
    current.add(insertPos, cleanRecord)
    persistence.replaceActions(
      recordingId = recordingId,
      actions = current.mapIndexed { i, rec -> recordToEntity(rec.copy(sequenceNumber = i + 1)) },
      updatedAtMillis = now,
    )
    return AppResult.Success(cleanRecord.copy(sequenceNumber = insertPos + 1))
  }

  /**
   * Inserts a complete paired Milestone 7 IF ... END_IF block into the recording draft.
   */
  suspend fun addConditionalBlock(
    recordingId: String,
    conditionExpressionJson: String,
    conditionSummary: String,
    conditionErrorPolicy: String = "FAIL_EXECUTION",
    pageUrl: String = "",
    description: String? = null,
    insertAtIndex: Int? = null,
  ): AppResult<Pair<RecordedActionRecord, RecordedActionRecord>> {
    val existingSession = persistence.getSession(recordingId)
      ?: return AppResult.Failure(UabError.Validation("Recording not found."))
    val current = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord).toMutableList()
    val now = System.currentTimeMillis()
    val blockId = "cond_${UUID.randomUUID().toString().take(8)}"
    val safeSummary = RecorderSensitiveDataGuard.sanitizeText(conditionSummary, 220).ifBlank { "Condition" }

    val ifAction = RecordedActionRecord(
      id = UUID.randomUUID().toString(),
      recordingId = existingSession.id,
      sequenceNumber = 1,
      actionType = RecordedActionType.IF,
      description = description?.takeIf { it.isNotBlank() } ?: "IF $safeSummary",
      payload = RecordedActionPayload(
        pageUrl = pageUrl,
        conditionBlockId = blockId,
        conditionExpressionJson = conditionExpressionJson,
        conditionErrorPolicy = conditionErrorPolicy,
        conditionSummary = safeSummary,
      ),
      target = RecordedTargetMetadata(tagName = "condition", accessibleName = "IF $safeSummary"),
      timestampMillis = now,
    )
    val endIfAction = RecordedActionRecord(
      id = UUID.randomUUID().toString(),
      recordingId = existingSession.id,
      sequenceNumber = 2,
      actionType = RecordedActionType.END_IF,
      description = "END IF",
      payload = RecordedActionPayload(
        pageUrl = pageUrl,
        conditionBlockId = blockId,
        conditionSummary = safeSummary,
      ),
      target = RecordedTargetMetadata(tagName = "condition", accessibleName = "END IF"),
      timestampMillis = now,
    )

    val validIf = RecordingValidator.validateAction(ifAction)
    if (validIf is AppResult.Failure) return AppResult.Failure(validIf.error)
    val validEndIf = RecordingValidator.validateAction(endIfAction)
    if (validEndIf is AppResult.Failure) return AppResult.Failure(validEndIf.error)

    val cleanIf = (validIf as AppResult.Success).value
    val cleanEndIf = (validEndIf as AppResult.Success).value
    val insertPos = insertAtIndex?.coerceIn(0, current.size) ?: current.size
    current.add(insertPos, cleanIf)
    current.add(insertPos + 1, cleanEndIf)

    val renumbered = current.mapIndexed { i, rec -> rec.copy(sequenceNumber = i + 1) }
    val blockCheck = RecordingBlockIntegrityValidator.validate(renumbered)
    if (blockCheck is AppResult.Failure) return AppResult.Failure(blockCheck.error)

    persistence.replaceActions(
      recordingId = recordingId,
      actions = renumbered.map(::recordToEntity),
      updatedAtMillis = now,
    )
    return AppResult.Success(renumbered[insertPos] to renumbered[insertPos + 1])
  }

  /**
   * Inserts an ELSE_IF branch inside an existing conditional block before ELSE or END_IF.
   */
  suspend fun addElseIfBranch(
    recordingId: String,
    blockId: String,
    conditionExpressionJson: String,
    conditionSummary: String,
    conditionErrorPolicy: String = "FAIL_EXECUTION",
    pageUrl: String = "",
    description: String? = null,
  ): AppResult<RecordedActionRecord> {
    val existingSession = persistence.getSession(recordingId)
      ?: return AppResult.Failure(UabError.Validation("Recording not found."))
    val current = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord).toMutableList()
    val elseIdx = current.indexOfFirst { it.actionType == RecordedActionType.ELSE && it.payload.conditionBlockId == blockId }
    val endIfIdx = current.indexOfFirst { it.actionType == RecordedActionType.END_IF && it.payload.conditionBlockId == blockId }
    if (endIfIdx < 0) {
      return AppResult.Failure(UabError.Validation("Target conditional block '$blockId' not found."))
    }
    val insertPos = if (elseIdx >= 0) elseIdx else endIfIdx
    val now = System.currentTimeMillis()
    val safeSummary = RecorderSensitiveDataGuard.sanitizeText(conditionSummary, 220).ifBlank { "Condition" }
    val rawElseIf = RecordedActionRecord(
      id = UUID.randomUUID().toString(),
      recordingId = existingSession.id,
      sequenceNumber = insertPos + 1,
      actionType = RecordedActionType.ELSE_IF,
      description = description?.takeIf { it.isNotBlank() } ?: "ELSE IF $safeSummary",
      payload = RecordedActionPayload(
        pageUrl = pageUrl,
        conditionBlockId = blockId,
        conditionExpressionJson = conditionExpressionJson,
        conditionErrorPolicy = conditionErrorPolicy,
        conditionSummary = safeSummary,
      ),
      target = RecordedTargetMetadata(tagName = "condition", accessibleName = "ELSE IF $safeSummary"),
      timestampMillis = now,
    )
    val validated = RecordingValidator.validateAction(rawElseIf)
    if (validated is AppResult.Failure) return validated
    current.add(insertPos, (validated as AppResult.Success).value)
    val renumbered = current.mapIndexed { i, rec -> rec.copy(sequenceNumber = i + 1) }
    val blockCheck = RecordingBlockIntegrityValidator.validate(renumbered)
    if (blockCheck is AppResult.Failure) return AppResult.Failure(blockCheck.error)
    persistence.replaceActions(
      recordingId = recordingId,
      actions = renumbered.map(::recordToEntity),
      updatedAtMillis = now,
    )
    return AppResult.Success(renumbered[insertPos])
  }

  /**
   * Inserts an ELSE branch right before the END_IF of an existing conditional block.
   */
  suspend fun addElseBranch(
    recordingId: String,
    blockId: String,
    pageUrl: String = "",
  ): AppResult<RecordedActionRecord> {
    val existingSession = persistence.getSession(recordingId)
      ?: return AppResult.Failure(UabError.Validation("Recording not found."))
    val current = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord).toMutableList()
    if (current.any { it.actionType == RecordedActionType.ELSE && it.payload.conditionBlockId == blockId }) {
      return AppResult.Failure(UabError.Validation("Conditional block already has an ELSE branch."))
    }
    val endIfIdx = current.indexOfFirst { it.actionType == RecordedActionType.END_IF && it.payload.conditionBlockId == blockId }
    if (endIfIdx < 0) {
      return AppResult.Failure(UabError.Validation("Target conditional block '$blockId' not found."))
    }
    val now = System.currentTimeMillis()
    val rawElse = RecordedActionRecord(
      id = UUID.randomUUID().toString(),
      recordingId = existingSession.id,
      sequenceNumber = endIfIdx + 1,
      actionType = RecordedActionType.ELSE,
      description = "ELSE (Fallback Branch)",
      payload = RecordedActionPayload(
        pageUrl = pageUrl,
        conditionBlockId = blockId,
      ),
      target = RecordedTargetMetadata(tagName = "condition", accessibleName = "ELSE"),
      timestampMillis = now,
    )
    val validated = RecordingValidator.validateAction(rawElse)
    if (validated is AppResult.Failure) return validated
    current.add(endIfIdx, (validated as AppResult.Success).value)
    val renumbered = current.mapIndexed { i, rec -> rec.copy(sequenceNumber = i + 1) }
    val blockCheck = RecordingBlockIntegrityValidator.validate(renumbered)
    if (blockCheck is AppResult.Failure) return AppResult.Failure(blockCheck.error)
    persistence.replaceActions(
      recordingId = recordingId,
      actions = renumbered.map(::recordToEntity),
      updatedAtMillis = now,
    )
    return AppResult.Success(renumbered[endIfIdx])
  }

  suspend fun updateConditionAction(
    recordingId: String,
    actionId: String,
    conditionExpressionJson: String,
    conditionSummary: String,
    conditionErrorPolicy: String = "FAIL_EXECUTION",
    description: String? = null,
  ): AppResult<Unit> {
    val actions = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord).toMutableList()
    val idx = actions.indexOfFirst { it.id == actionId }
    if (idx < 0) return AppResult.Failure(UabError.Validation("Condition step not found."))
    val target = actions[idx]
    if (target.actionType != RecordedActionType.IF && target.actionType != RecordedActionType.ELSE_IF) {
      return AppResult.Failure(UabError.Validation("Only IF and ELSE_IF steps hold condition expressions."))
    }
    val safeSummary = RecorderSensitiveDataGuard.sanitizeText(conditionSummary, 220).ifBlank { "Condition" }
    val prefix = if (target.actionType == RecordedActionType.IF) "IF" else "ELSE IF"
    val updated = target.copy(
      description = description?.takeIf { it.isNotBlank() } ?: "$prefix $safeSummary",
      payload = target.payload.copy(
        conditionExpressionJson = conditionExpressionJson,
        conditionSummary = safeSummary,
        conditionErrorPolicy = conditionErrorPolicy,
      ),
      target = target.target.copy(accessibleName = "$prefix $safeSummary"),
    )
    val validated = RecordingValidator.validateAction(updated)
    if (validated is AppResult.Failure) return AppResult.Failure(validated.error)
    actions[idx] = (validated as AppResult.Success).value
    persistence.replaceActions(
      recordingId = recordingId,
      actions = actions.mapIndexed { i, rec -> recordToEntity(rec.copy(sequenceNumber = i + 1)) },
      updatedAtMillis = System.currentTimeMillis(),
    )
    return AppResult.Success(Unit)
  }

  suspend fun addExecuteScriptAction(
    recordingId: String,
    scriptName: String,
    scriptExecutionPayloadJson: String,
    pageUrl: String = "",
    description: String? = null,
    insertAtIndex: Int? = null,
  ): AppResult<RecordedActionRecord> {
    val existingSession = persistence.getSession(recordingId)
      ?: return AppResult.Failure(UabError.Validation("Recording not found."))
    val current = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord).toMutableList()
    val now = System.currentTimeMillis()
    val rawRecord = RecordedActionRecord(
      id = UUID.randomUUID().toString(),
      recordingId = existingSession.id,
      sequenceNumber = current.size + 1,
      actionType = RecordedActionType.EXECUTE_SCRIPT,
      description = description?.takeIf { it.isNotBlank() }
        ?: "Execute script \"$scriptName\"",
      payload = RecordedActionPayload(
        pageUrl = pageUrl,
        scriptExecutionPayloadJson = scriptExecutionPayloadJson,
      ),
      target = RecordedTargetMetadata(
        tagName = "script",
        accessibleName = scriptName,
      ),
      timestampMillis = now,
    )
    val validated = RecordingValidator.validateAction(rawRecord)
    if (validated is AppResult.Failure) return validated
    val cleanRecord = (validated as AppResult.Success).value
    val insertPos = insertAtIndex?.coerceIn(0, current.size) ?: current.size
    current.add(insertPos, cleanRecord)
    persistence.replaceActions(
      recordingId = recordingId,
      actions = current.mapIndexed { i, rec -> recordToEntity(rec.copy(sequenceNumber = i + 1)) },
      updatedAtMillis = now,
    )
    return AppResult.Success(cleanRecord.copy(sequenceNumber = insertPos + 1))
  }

  suspend fun addVisualClickAction(
    recordingId: String,
    visualSelectorName: String,
    visualSelectorJson: String,
    fallbackDomSelector: String? = null,
    pageUrl: String = "",
    description: String? = null,
    insertAtIndex: Int? = null,
  ): AppResult<RecordedActionRecord> {
    val existingSession = persistence.getSession(recordingId)
      ?: return AppResult.Failure(UabError.Validation("Recording not found."))
    val current = persistence.getActions(recordingId).mapNotNull(::actionEntityToRecord).toMutableList()
    val now = System.currentTimeMillis()
    val fallbackSerialized = fallbackDomSelector?.trim()?.takeIf { it.isNotBlank() }?.let {
      SerializedSelector(type = com.uab.inspector.SelectorType.CSS.name, value = it, confidence = 0.85f)
    }
    val rawRecord = RecordedActionRecord(
      id = UUID.randomUUID().toString(),
      recordingId = existingSession.id,
      sequenceNumber = current.size + 1,
      actionType = RecordedActionType.VISUAL_CLICK,
      description = description?.takeIf { it.isNotBlank() }
        ?: "Visual click \"$visualSelectorName\"",
      payload = RecordedActionPayload(
        pageUrl = pageUrl,
        visualSelectorJson = visualSelectorJson,
      ),
      target = RecordedTargetMetadata(
        primarySelector = fallbackSerialized,
        tagName = "visual",
        accessibleName = visualSelectorName,
      ),
      timestampMillis = now,
    )
    val validated = RecordingValidator.validateAction(rawRecord)
    if (validated is AppResult.Failure) return validated
    val cleanRecord = (validated as AppResult.Success).value
    val insertPos = insertAtIndex?.coerceIn(0, current.size) ?: current.size
    current.add(insertPos, cleanRecord)
    persistence.replaceActions(
      recordingId = recordingId,
      actions = current.mapIndexed { i, rec -> recordToEntity(rec.copy(sequenceNumber = i + 1)) },
      updatedAtMillis = now,
    )
    return AppResult.Success(cleanRecord.copy(sequenceNumber = insertPos + 1))
  }

  suspend fun appendActionsToRecording(
    recordingId: String,
    newActions: List<RecordedActionRecord>,
  ): AppResult<RecordingDraft> {
    val existingDraft = getRecordingDraft(recordingId)
      ?: return AppResult.Failure(UabError.Validation("Recording not found."))
    if (newActions.isEmpty()) {
      return AppResult.Success(existingDraft)
    }

    val validatedNew = mutableListOf<RecordedActionRecord>()
    for (action in newActions) {
      when (val res = RecordingValidator.validateAction(action)) {
        is AppResult.Failure -> return res
        is AppResult.Success -> validatedNew += res.value
      }
    }

    val clonedNew = cloneActionsWithFreshIds(
      actions = validatedNew,
      targetRecordingId = recordingId,
      startingSequence = existingDraft.actions.size + 1,
    )
    val combined = (existingDraft.actions + clonedNew).mapIndexed { index, rec ->
      rec.copy(recordingId = recordingId, sequenceNumber = index + 1)
    }
    val now = System.currentTimeMillis()
    persistence.replaceActions(
      recordingId = recordingId,
      actions = combined.map(::recordToEntity),
      updatedAtMillis = now,
    )
    return AppResult.Success(
      existingDraft.copy(
        actions = combined,
        actionCount = combined.size,
        endTimestampMillis = now,
        updatedAtMillis = now,
        status = RecordingSessionStatus.COMPLETED,
      )
    )
  }

  suspend fun duplicateRecording(
    recordingId: String,
    newName: String? = null,
  ): AppResult<RecordingDraft> {
    val source = getRecordingDraft(recordingId)
      ?: return AppResult.Failure(UabError.Validation("Recording not found."))
    val rawName = newName?.trim()?.takeIf { it.isNotBlank() } ?: "${source.name} (Copy)"
    val copyName = rawName.take(RecordingValidator.MAX_RECORDING_NAME_LENGTH)
    val now = System.currentTimeMillis()
    val newId = "rec_${UUID.randomUUID().toString().take(12)}"
    val clonedActions = cloneActionsWithFreshIds(
      actions = source.actions,
      targetRecordingId = newId,
      startingSequence = 1,
    )
    val duplicate = source.copy(
      id = newId,
      name = copyName,
      startTimestampMillis = now,
      endTimestampMillis = now,
      createdAtMillis = now,
      updatedAtMillis = now,
      status = RecordingSessionStatus.COMPLETED,
      actionCount = clonedActions.size,
      actions = clonedActions,
    )
    return saveRecordingDraft(duplicate)
  }

  suspend fun copyRecordingIntoTarget(
    sourceRecordingId: String,
    targetRecordingId: String,
  ): AppResult<RecordingDraft> {
    val source = getRecordingDraft(sourceRecordingId)
      ?: return AppResult.Failure(UabError.Validation("Source automation flow was not found."))
    if (source.actions.isEmpty()) {
      return AppResult.Failure(UabError.Validation("\"${source.name}\" has no steps to copy."))
    }
    return appendActionsToRecording(targetRecordingId, source.actions)
  }

  private fun cloneActionsWithFreshIds(
    actions: List<RecordedActionRecord>,
    targetRecordingId: String,
    startingSequence: Int,
  ): List<RecordedActionRecord> {
    val conditionBlockMap = mutableMapOf<String, String>()
    val loopBlockMap = mutableMapOf<String, String>()
    val now = System.currentTimeMillis()
    return actions.mapIndexed { idx, action ->
      val remappedCondBlock = action.payload.conditionBlockId?.takeIf { it.isNotBlank() }?.let { oldId ->
        conditionBlockMap.getOrPut(oldId) { "cond_${UUID.randomUUID().toString().take(8)}" }
      }
      val remappedLoopBlock = action.payload.loopBlockId?.takeIf { it.isNotBlank() }?.let { oldId ->
        loopBlockMap.getOrPut(oldId) { "loop_${UUID.randomUUID().toString().take(8)}" }
      }
      action.copy(
        id = UUID.randomUUID().toString(),
        recordingId = targetRecordingId,
        sequenceNumber = startingSequence + idx,
        payload = action.payload.copy(
          conditionBlockId = remappedCondBlock,
          loopBlockId = remappedLoopBlock,
        ),
        timestampMillis = now + idx,
      )
    }
  }

  suspend fun deleteRecording(recordingId: String) {
    persistence.deleteSession(recordingId)
  }

  private fun sessionEntityToSummaryDraft(entity: RecordingSessionEntity): RecordingDraft =
    RecordingDraft(
      id = entity.id,
      name = entity.name,
      description = entity.description,
      profileId = entity.profileId,
      sourceTabId = entity.sourceTabId,
      startUrl = entity.startUrl,
      startTimestampMillis = entity.startTimestampMillis,
      endTimestampMillis = entity.endTimestampMillis,
      status = RecordingSessionStatus.entries.firstOrNull { it.name == entity.status }
        ?: RecordingSessionStatus.COMPLETED,
      actionCount = entity.actionCount,
      createdAtMillis = entity.createdAtMillis,
      updatedAtMillis = entity.updatedAtMillis,
      actions = emptyList(),
    )

  private fun actionEntityToRecord(entity: RecordedActionEntity): RecordedActionRecord? {
    val payloadRes = RecorderSerializer.deserializePayload(entity.actionPayloadJson)
    val targetRes = RecorderSerializer.deserializeTarget(entity.targetMetadataJson)
    if (payloadRes is AppResult.Failure || targetRes is AppResult.Failure) return null
    val actionType = RecordedActionType.entries.firstOrNull { it.name == entity.actionType }
      ?: RecordedActionType.CLICK
    return RecordedActionRecord(
      id = entity.id,
      recordingId = entity.recordingId,
      sequenceNumber = entity.sequenceNumber,
      actionType = actionType,
      description = entity.description,
      payload = (payloadRes as AppResult.Success).value,
      target = (targetRes as AppResult.Success).value,
      timestampMillis = entity.timestampMillis,
    )
  }

  private fun recordToEntity(record: RecordedActionRecord): RecordedActionEntity =
    RecordedActionEntity(
      id = record.id,
      recordingId = record.recordingId,
      sequenceNumber = record.sequenceNumber,
      actionType = record.actionType.name,
      description = record.description,
      actionPayloadJson = RecorderSerializer.serializePayload(record.payload, record.target),
      targetMetadataJson = RecorderSerializer.serializeTarget(record.target),
      timestampMillis = record.timestampMillis,
    )
}
