package com.uab.recorder

import java.util.UUID
import kotlin.math.abs

/**
 * Normalizes noisy raw browser events into clean, deterministic, structured recorded actions:
 * - Suppresses duplicate clicks from bubbling or overlapping listeners within a configurable window.
 * - Groups consecutive text input events on the same field into a single stabilized TEXT_CHANGE action.
 * - Debounces and merges repeated scroll events into meaningful SCROLL actions with direction & destination.
 * - Filters out any event originating from UAB overlay/selection UI.
 * - Enforces sensitive-data redaction on every field value.
 */
class ActionNormalizer(
  private val policy: NormalizationPolicy = NormalizationPolicy(),
) {
  private val normalizedActions = mutableListOf<RecordedActionRecord>()
  private var lastClickTargetKey: String? = null
  private var lastClickTimestamp: Long = 0L

  private var pendingInputTargetKey: String? = null
  private var pendingInputActionIndex: Int = -1
  private var pendingInputLastTimestamp: Long = 0L

  private var lastScrollActionIndex: Int = -1
  private var lastScrollTimestamp: Long = 0L

  private var lastKeyPressActionIndex: Int = -1
  private var lastKeyPressTargetKey: String? = null
  private var lastKeyPressSignature: String? = null
  private var lastKeyPressTimestamp: Long = 0L

  private var lastNativeDedupKey: String? = null
  private var lastNativeDedupTimestamp: Long = 0L

  fun reset() {
    normalizedActions.clear()
    lastClickTargetKey = null
    lastClickTimestamp = 0L
    pendingInputTargetKey = null
    pendingInputActionIndex = -1
    pendingInputLastTimestamp = 0L
    lastScrollActionIndex = -1
    lastScrollTimestamp = 0L
    lastKeyPressActionIndex = -1
    lastKeyPressTargetKey = null
    lastKeyPressSignature = null
    lastKeyPressTimestamp = 0L
    lastNativeDedupKey = null
    lastNativeDedupTimestamp = 0L
  }

  fun snapshot(): List<RecordedActionRecord> = reindex(normalizedActions)

  fun flushPending(): List<RecordedActionRecord> {
    pendingInputTargetKey = null
    pendingInputActionIndex = -1
    lastScrollActionIndex = -1
    lastKeyPressActionIndex = -1
    lastKeyPressTargetKey = null
    lastKeyPressSignature = null
    return snapshot()
  }

  /**
   * Appends a native browser/chrome/dialog action in exact chronological order, flushing any
   * in-progress typing/scroll/key group first so page DOM actions always precede chrome transitions.
   */
  fun appendNativeAction(
    recordingId: String,
    actionType: RecordedActionType,
    description: String,
    payload: RecordedActionPayload,
    target: RecordedTargetMetadata = RecordedTargetMetadata(tagName = "browser", accessibleName = actionType.displayName),
    timestampMillis: Long = System.currentTimeMillis(),
    dedupKey: String? = null,
    dedupWindowMillis: Long = 300L,
  ): List<RecordedActionRecord> {
    flushPending()
    if (dedupKey != null &&
      lastNativeDedupKey == dedupKey &&
      (timestampMillis - lastNativeDedupTimestamp) in 0L..dedupWindowMillis
    ) {
      return snapshot()
    }
    if (dedupKey != null) {
      lastNativeDedupKey = dedupKey
      lastNativeDedupTimestamp = timestampMillis
    } else {
      lastNativeDedupKey = null
      lastNativeDedupTimestamp = 0L
    }

    val safeTarget = RecorderSensitiveDataGuard.sanitizeTarget(target)
    val safePayload = RecorderSensitiveDataGuard.sanitizePayload(payload, safeTarget, policy.maxTextLength)
    val safeDesc = RecorderSensitiveDataGuard.sanitizeText(description, 180)
      .ifBlank { actionType.displayName }

    normalizedActions.add(
      RecordedActionRecord(
        id = UUID.randomUUID().toString(),
        recordingId = recordingId,
        sequenceNumber = normalizedActions.size + 1,
        actionType = actionType,
        description = safeDesc,
        payload = safePayload,
        target = safeTarget,
        timestampMillis = timestampMillis,
      )
    )
    return snapshot()
  }

  /**
   * Processes a batch of raw captured events and returns the full updated normalized list.
   */
  fun processEvents(
    recordingId: String,
    events: List<RawCapturedEvent>,
  ): List<RecordedActionRecord> {
    events.sortedBy { it.timestampMillis }.forEach { event ->
      processSingleEvent(recordingId, event)
    }
    return snapshot()
  }

  fun processSingleEvent(
    recordingId: String,
    raw: RawCapturedEvent,
  ): List<RecordedActionRecord> {
    if (raw.isFromUabOverlay) return snapshot()

    val safeTarget = RecorderSensitiveDataGuard.sanitizeTarget(
      raw.target.copy(isSensitiveField = raw.isSensitiveField || raw.target.isSensitiveField)
    )
    val effectiveTargetKey = resolveTargetKey(raw, safeTarget)

    when (raw.rawEventType.lowercase()) {
      "click" -> handleClick(recordingId, raw, safeTarget, effectiveTargetKey)
      "input", "text_change", "blur" -> handleTextInput(recordingId, raw, safeTarget, effectiveTargetKey)
      "key_press", "keydown" -> handleKeyPress(recordingId, raw, safeTarget, effectiveTargetKey)
      "select_option" -> handleSelectOption(recordingId, raw, safeTarget)
      "checkbox_change" -> handleToggle(recordingId, raw, safeTarget, RecordedActionType.CHECKBOX_CHANGE)
      "radio_change" -> handleToggle(recordingId, raw, safeTarget, RecordedActionType.RADIO_CHANGE)
      "scroll" -> handleScroll(recordingId, raw, safeTarget)
      "form_submit", "submit" -> handleFormSubmit(recordingId, raw, safeTarget)
    }
    return snapshot()
  }

  private fun handleClick(
    recordingId: String,
    raw: RawCapturedEvent,
    target: RecordedTargetMetadata,
    targetKey: String,
  ) {
    // Clicking elsewhere finalizes any in-progress text input grouping.
    if (pendingInputTargetKey != null && pendingInputTargetKey != targetKey) {
      pendingInputTargetKey = null
      pendingInputActionIndex = -1
    }

    val isDuplicate = lastClickTargetKey != null &&
      lastClickTargetKey == targetKey &&
      (raw.timestampMillis - lastClickTimestamp) in 0L..policy.duplicateClickWindowMillis
    if (isDuplicate) return

    lastClickTargetKey = targetKey
    lastClickTimestamp = raw.timestampMillis
    lastScrollActionIndex = -1
    lastKeyPressActionIndex = -1

    val payload = RecorderSensitiveDataGuard.sanitizePayload(
      payload = RecordedActionPayload(
        pageUrl = raw.pageUrl,
        pageTitle = raw.pageTitle,
      ),
      target = target,
      maxLength = policy.maxTextLength,
    )
    normalizedActions.add(
      RecordedActionRecord(
        id = raw.eventId.ifBlank { UUID.randomUUID().toString() },
        recordingId = recordingId,
        sequenceNumber = normalizedActions.size + 1,
        actionType = RecordedActionType.CLICK,
        description = "Click ${target.preferredDisplayLabel()}",
        payload = payload,
        target = target,
        timestampMillis = raw.timestampMillis,
      )
    )
  }

  private fun handleTextInput(
    recordingId: String,
    raw: RawCapturedEvent,
    target: RecordedTargetMetadata,
    targetKey: String,
  ) {
    lastScrollActionIndex = -1
    lastKeyPressActionIndex = -1
    val (safeText, isRedacted) = RecorderSensitiveDataGuard.sanitizeInputValue(
      rawValue = raw.inputValue,
      isSensitiveField = target.isSensitiveField || raw.isSensitiveField,
      maxLength = policy.maxTextLength,
    )
    val effectiveTarget = if (isRedacted && !target.isSensitiveField) {
      RecorderSensitiveDataGuard.sanitizeTarget(target.copy(isSensitiveField = true))
    } else {
      target
    }
    val payload = RecorderSensitiveDataGuard.sanitizePayload(
      payload = RecordedActionPayload(
        pageUrl = raw.pageUrl,
        pageTitle = raw.pageTitle,
        inputText = safeText,
        isValueRedacted = isRedacted,
      ),
      target = effectiveTarget,
      maxLength = policy.maxTextLength,
    )
    val label = effectiveTarget.preferredDisplayLabel()
    val description = if (payload.isValueRedacted || effectiveTarget.isSensitiveField) {
      "Enter sensitive value into $label (redacted)"
    } else if (!payload.inputText.isNullOrBlank()) {
      "Type \"${payload.inputText.take(36)}\" into $label"
    } else {
      "Clear text in $label"
    }

    val canMergeWithPending = pendingInputTargetKey == targetKey &&
      pendingInputActionIndex in normalizedActions.indices &&
      (raw.timestampMillis - pendingInputLastTimestamp) in 0L..policy.inputGroupWindowMillis

    if (canMergeWithPending) {
      val existing = normalizedActions[pendingInputActionIndex]
      normalizedActions[pendingInputActionIndex] = existing.copy(
        actionType = RecordedActionType.TEXT_CHANGE,
        description = description,
        payload = payload,
        target = effectiveTarget,
        timestampMillis = raw.timestampMillis,
      )
    } else {
      normalizedActions.add(
        RecordedActionRecord(
          id = raw.eventId.ifBlank { UUID.randomUUID().toString() },
          recordingId = recordingId,
          sequenceNumber = normalizedActions.size + 1,
          actionType = RecordedActionType.TEXT_CHANGE,
          description = description,
          payload = payload,
          target = effectiveTarget,
          timestampMillis = raw.timestampMillis,
        )
      )
      pendingInputActionIndex = normalizedActions.lastIndex
      pendingInputTargetKey = targetKey
    }
    pendingInputLastTimestamp = raw.timestampMillis

    if (raw.isFinalizedInput || raw.rawEventType.equals("blur", ignoreCase = true)) {
      pendingInputTargetKey = null
      pendingInputActionIndex = -1
    }
  }

  private fun handleSelectOption(
    recordingId: String,
    raw: RawCapturedEvent,
    target: RecordedTargetMetadata,
  ) {
    pendingInputTargetKey = null
    pendingInputActionIndex = -1
    lastScrollActionIndex = -1
    lastKeyPressActionIndex = -1

    val payload = RecorderSensitiveDataGuard.sanitizePayload(
      payload = RecordedActionPayload(
        pageUrl = raw.pageUrl,
        pageTitle = raw.pageTitle,
        selectedOptionValue = raw.selectedOptionValue,
        selectedOptionLabel = raw.selectedOptionLabel,
      ),
      target = target,
      maxLength = policy.maxTextLength,
    )
    val optLabel = payload.selectedOptionLabel?.takeIf { it.isNotBlank() }
      ?: payload.selectedOptionValue?.takeIf { it.isNotBlank() }
      ?: "option"
    normalizedActions.add(
      RecordedActionRecord(
        id = raw.eventId.ifBlank { UUID.randomUUID().toString() },
        recordingId = recordingId,
        sequenceNumber = normalizedActions.size + 1,
        actionType = RecordedActionType.SELECT_OPTION,
        description = "Select \"$optLabel\" in ${target.preferredDisplayLabel()}",
        payload = payload,
        target = target,
        timestampMillis = raw.timestampMillis,
      )
    )
  }

  private fun handleToggle(
    recordingId: String,
    raw: RawCapturedEvent,
    target: RecordedTargetMetadata,
    type: RecordedActionType,
  ) {
    pendingInputTargetKey = null
    pendingInputActionIndex = -1
    lastScrollActionIndex = -1
    lastKeyPressActionIndex = -1

    val checked = raw.checkedState ?: true
    val payload = RecorderSensitiveDataGuard.sanitizePayload(
      payload = RecordedActionPayload(
        pageUrl = raw.pageUrl,
        pageTitle = raw.pageTitle,
        checkedState = checked,
      ),
      target = target,
      maxLength = policy.maxTextLength,
    )
    val verb = when (type) {
      RecordedActionType.CHECKBOX_CHANGE -> if (checked) "Check" else "Uncheck"
      RecordedActionType.RADIO_CHANGE -> "Select radio"
      else -> "Toggle"
    }
    normalizedActions.add(
      RecordedActionRecord(
        id = raw.eventId.ifBlank { UUID.randomUUID().toString() },
        recordingId = recordingId,
        sequenceNumber = normalizedActions.size + 1,
        actionType = type,
        description = "$verb ${target.preferredDisplayLabel()}",
        payload = payload,
        target = target,
        timestampMillis = raw.timestampMillis,
      )
    )
  }

  private fun handleScroll(
    recordingId: String,
    raw: RawCapturedEvent,
    target: RecordedTargetMetadata,
  ) {
    pendingInputTargetKey = null
    pendingInputActionIndex = -1
    lastKeyPressActionIndex = -1

    val dx = raw.scrollDeltaX ?: 0f
    val dy = raw.scrollDeltaY ?: 0f
    if (abs(dx) < policy.minScrollDeltaPx && abs(dy) < policy.minScrollDeltaPx && lastScrollActionIndex !in normalizedActions.indices) {
      return
    }

    val canMerge = lastScrollActionIndex in normalizedActions.indices &&
      (raw.timestampMillis - lastScrollTimestamp) in 0L..policy.scrollMergeWindowMillis

    if (canMerge) {
      val existing = normalizedActions[lastScrollActionIndex]
      val totalDx = (existing.payload.scrollDeltaX ?: 0f) + dx
      val totalDy = (existing.payload.scrollDeltaY ?: 0f) + dy
      val dir = resolveScrollDirection(totalDx, totalDy)
      val destX = raw.scrollX ?: existing.payload.scrollTargetX ?: 0f
      val destY = raw.scrollY ?: existing.payload.scrollTargetY ?: 0f
      normalizedActions[lastScrollActionIndex] = existing.copy(
        description = "Scroll $dir to (${destX.toInt()}, ${destY.toInt()})",
        payload = existing.payload.copy(
          pageUrl = RecorderSensitiveDataGuard.sanitizeUrl(raw.pageUrl),
          scrollDirection = dir,
          scrollTargetX = destX,
          scrollTargetY = destY,
          scrollDeltaX = totalDx,
          scrollDeltaY = totalDy,
        ),
        timestampMillis = raw.timestampMillis,
      )
      lastScrollTimestamp = raw.timestampMillis
      return
    }

    val dir = resolveScrollDirection(dx, dy)
    val destX = raw.scrollX ?: 0f
    val destY = raw.scrollY ?: 0f
    val payload = RecorderSensitiveDataGuard.sanitizePayload(
      payload = RecordedActionPayload(
        pageUrl = raw.pageUrl,
        pageTitle = raw.pageTitle,
        scrollDirection = dir,
        scrollTargetX = destX,
        scrollTargetY = destY,
        scrollDeltaX = dx,
        scrollDeltaY = dy,
      ),
      target = target,
      maxLength = policy.maxTextLength,
    )
    normalizedActions.add(
      RecordedActionRecord(
        id = raw.eventId.ifBlank { UUID.randomUUID().toString() },
        recordingId = recordingId,
        sequenceNumber = normalizedActions.size + 1,
        actionType = RecordedActionType.SCROLL,
        description = "Scroll $dir to (${destX.toInt()}, ${destY.toInt()})",
        payload = payload,
        target = target,
        timestampMillis = raw.timestampMillis,
      )
    )
    lastScrollActionIndex = normalizedActions.lastIndex
    lastScrollTimestamp = raw.timestampMillis
  }

  private fun handleFormSubmit(
    recordingId: String,
    raw: RawCapturedEvent,
    target: RecordedTargetMetadata,
  ) {
    pendingInputTargetKey = null
    pendingInputActionIndex = -1
    lastScrollActionIndex = -1
    lastKeyPressActionIndex = -1

    val payload = RecorderSensitiveDataGuard.sanitizePayload(
      payload = RecordedActionPayload(
        pageUrl = raw.pageUrl,
        pageTitle = raw.pageTitle,
        formAction = raw.formAction,
        formMethod = raw.formMethod,
      ),
      target = target,
      maxLength = policy.maxTextLength,
    )
    normalizedActions.add(
      RecordedActionRecord(
        id = raw.eventId.ifBlank { UUID.randomUUID().toString() },
        recordingId = recordingId,
        sequenceNumber = normalizedActions.size + 1,
        actionType = RecordedActionType.FORM_SUBMIT,
        description = "Submit form ${target.preferredDisplayLabel()}",
        payload = payload,
        target = target,
        timestampMillis = raw.timestampMillis,
      )
    )
  }

  private fun handleKeyPress(
    recordingId: String,
    raw: RawCapturedEvent,
    target: RecordedTargetMetadata,
    targetKey: String,
  ) {
    val safeKeyName = RecorderSensitiveDataGuard.sanitizeKeyName(
      rawKey = raw.keyName,
      isSensitiveField = target.isSensitiveField || raw.isSensitiveField,
    ) ?: return
    val safeKeyCode = RecorderSensitiveDataGuard.sanitizeKeyCode(raw.keyCode) ?: safeKeyName
    val safeModifiers = RecorderSensitiveDataGuard.sanitizeKeyModifiers(raw.keyModifiers)
    val repeatIncrement = raw.keyRepeatCount.coerceIn(1, 50)

    // Finalize any pending text input grouping so "Type ..." is cleanly followed by "Press Enter/Backspace/etc."
    pendingInputTargetKey = null
    pendingInputActionIndex = -1
    lastScrollActionIndex = -1

    val signature = "${safeModifiers.joinToString("+")}|$safeKeyName"
    val isRepeatableKey = safeKeyName in REPEATABLE_KEYS
    val canMergeRepeat = isRepeatableKey &&
      lastKeyPressActionIndex in normalizedActions.indices &&
      lastKeyPressTargetKey == targetKey &&
      lastKeyPressSignature == signature &&
      (raw.timestampMillis - lastKeyPressTimestamp) in 0L..policy.keyRepeatMergeWindowMillis

    if (canMergeRepeat) {
      val existing = normalizedActions[lastKeyPressActionIndex]
      val mergedCount = (existing.payload.keyRepeatCount + repeatIncrement).coerceIn(1, 50)
      val mergedPayload = existing.payload.copy(
        pageUrl = RecorderSensitiveDataGuard.sanitizeUrl(raw.pageUrl),
        keyRepeatCount = mergedCount,
      )
      normalizedActions[lastKeyPressActionIndex] = existing.copy(
        description = buildKeyPressDescription(mergedPayload, existing.target),
        payload = mergedPayload,
        timestampMillis = raw.timestampMillis,
      )
      lastKeyPressTimestamp = raw.timestampMillis
      return
    }

    val payload = RecorderSensitiveDataGuard.sanitizePayload(
      payload = RecordedActionPayload(
        pageUrl = raw.pageUrl,
        pageTitle = raw.pageTitle,
        keyName = safeKeyName,
        keyCode = safeKeyCode,
        keyModifiers = safeModifiers,
        keyRepeatCount = repeatIncrement,
      ),
      target = target,
      maxLength = policy.maxTextLength,
    )
    normalizedActions.add(
      RecordedActionRecord(
        id = raw.eventId.ifBlank { UUID.randomUUID().toString() },
        recordingId = recordingId,
        sequenceNumber = normalizedActions.size + 1,
        actionType = RecordedActionType.KEY_PRESS,
        description = buildKeyPressDescription(payload, target),
        payload = payload,
        target = target,
        timestampMillis = raw.timestampMillis,
      )
    )
    lastKeyPressActionIndex = normalizedActions.lastIndex
    lastKeyPressTargetKey = targetKey
    lastKeyPressSignature = signature
    lastKeyPressTimestamp = raw.timestampMillis
  }

  private fun buildKeyPressDescription(
    payload: RecordedActionPayload,
    target: RecordedTargetMetadata,
  ): String {
    val chord = payload.formattedKeyChord().ifBlank { "Key" }
    val hasConcreteTarget = target.allCandidateSelectors().isNotEmpty() &&
      target.tagName.lowercase() !in setOf("", "body", "html", "document")
    return if (hasConcreteTarget) {
      "Press $chord on ${target.preferredDisplayLabel()}"
    } else {
      "Press $chord"
    }
  }

  companion object {
    private val REPEATABLE_KEYS = setOf(
      "Backspace", "Delete", "ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight", "PageUp", "PageDown", "Tab",
    )
  }

  private fun resolveTargetKey(raw: RawCapturedEvent, target: RecordedTargetMetadata): String =
    raw.targetKey.takeIf { it.isNotBlank() }
      ?: listOfNotNull(
        target.frameId,
        target.shadowHostSelectors.joinToString(">>>").takeIf { it.isNotBlank() },
        target.primarySelector?.value,
        target.elementId?.let { "#$it" },
        target.nameAttribute?.let { "[name=$it]" },
        target.tagName,
      ).joinToString("|")

  private fun resolveScrollDirection(dx: Float, dy: Float): String =
    if (abs(dy) >= abs(dx)) {
      if (dy >= 0f) "DOWN" else "UP"
    } else {
      if (dx >= 0f) "RIGHT" else "LEFT"
    }

  private fun reindex(list: List<RecordedActionRecord>): List<RecordedActionRecord> =
    list.mapIndexed { idx, record -> record.copy(sequenceNumber = idx + 1) }
}
