package com.uab.recorder

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.inspector.SelectorType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeypadRecordingTest {

  private fun searchInputTarget() = RecordedTargetMetadata(
    primarySelector = SerializedSelector(type = SelectorType.ID.name, value = "#search-box", isVerifiedUnique = true, matchCount = 1),
    tagName = "input",
    elementCategory = "SEARCH_INPUT",
    accessibleName = "Search",
    elementId = "search-box",
  )

  private fun passwordInputTarget() = RecordedTargetMetadata(
    primarySelector = SerializedSelector(type = SelectorType.ID.name, value = "#pwd", isVerifiedUnique = true, matchCount = 1),
    tagName = "input",
    elementCategory = "PASSWORD_INPUT",
    accessibleName = "Password",
    elementId = "pwd",
    stableAttributes = mapOf("type" to "password"),
    isSensitiveField = true,
  )

  @Test
  fun `normalizer flushes text input before Enter and records Delete Backspace Tab Escape and shortcuts`() {
    val normalizer = ActionNormalizer()
    val target = searchInputTarget()
    val events = listOf(
      RawCapturedEvent(
        eventId = "e1",
        rawEventType = "input",
        timestampMillis = 1_000L,
        pageUrl = "https://example.com",
        target = target,
        inputValue = "shoes",
      ),
      RawCapturedEvent(
        eventId = "e2",
        rawEventType = "key_press",
        timestampMillis = 1_150L,
        pageUrl = "https://example.com",
        target = target,
        keyName = "Enter",
        keyCode = "Enter",
      ),
      RawCapturedEvent(
        eventId = "e3",
        rawEventType = "key_press",
        timestampMillis = 1_400L,
        pageUrl = "https://example.com",
        target = target,
        keyName = "Delete",
        keyCode = "Delete",
      ),
      RawCapturedEvent(
        eventId = "e4",
        rawEventType = "key_press",
        timestampMillis = 2_200L,
        pageUrl = "https://example.com",
        target = target,
        keyName = "a",
        keyCode = "KeyA",
        keyModifiers = listOf("Ctrl"),
      ),
      RawCapturedEvent(
        eventId = "e5",
        rawEventType = "key_press",
        timestampMillis = 2_600L,
        pageUrl = "https://example.com",
        target = RecordedTargetMetadata(tagName = "document", accessibleName = "Page"),
        keyName = "Escape",
        keyCode = "Escape",
      ),
    )

    val actions = normalizer.processEvents("rec_keypad", events)

    assertEquals(5, actions.size)
    assertEquals(RecordedActionType.TEXT_CHANGE, actions[0].actionType)
    assertEquals("shoes", actions[0].payload.inputText)

    assertEquals(RecordedActionType.KEY_PRESS, actions[1].actionType)
    assertEquals("Enter", actions[1].payload.keyName)
    assertEquals("Press Enter on Search", actions[1].description)

    assertEquals(RecordedActionType.KEY_PRESS, actions[2].actionType)
    assertEquals("Delete", actions[2].payload.keyName)
    assertEquals("Press Delete on Search", actions[2].description)

    assertEquals(RecordedActionType.KEY_PRESS, actions[3].actionType)
    assertEquals(listOf("Ctrl"), actions[3].payload.keyModifiers)
    assertEquals("Ctrl+a", actions[3].payload.formattedKeyChord())
    assertEquals("Press Ctrl+a on Search", actions[3].description)

    assertEquals(RecordedActionType.KEY_PRESS, actions[4].actionType)
    assertEquals("Escape", actions[4].payload.keyName)
    assertEquals("Press Esc", actions[4].description)
  }

  @Test
  fun `rapid repeatable Backspace presses merge into repeatCount while discrete Enter presses stay separate`() {
    val normalizer = ActionNormalizer()
    val target = searchInputTarget()
    val events = listOf(
      RawCapturedEvent("b1", "key_press", 1_000L, "https://example.com", target = target, keyName = "Backspace", keyCode = "Backspace"),
      RawCapturedEvent("b2", "key_press", 1_120L, "https://example.com", target = target, keyName = "Backspace", keyCode = "Backspace"),
      RawCapturedEvent("b3", "key_press", 1_240L, "https://example.com", target = target, keyName = "Backspace", keyCode = "Backspace"),
      RawCapturedEvent("en1", "key_press", 1_350L, "https://example.com", target = target, keyName = "Enter", keyCode = "Enter"),
      RawCapturedEvent("en2", "key_press", 1_450L, "https://example.com", target = target, keyName = "Enter", keyCode = "Enter"),
    )

    val actions = normalizer.processEvents("rec_repeat", events)

    assertEquals(3, actions.size)
    assertEquals("Backspace", actions[0].payload.keyName)
    assertEquals(3, actions[0].payload.keyRepeatCount)
    assertEquals("Press Backspace ×3 on Search", actions[0].description)

    assertEquals("Enter", actions[1].payload.keyName)
    assertEquals(1, actions[1].payload.keyRepeatCount)
    assertEquals("Enter", actions[2].payload.keyName)
    assertEquals(1, actions[2].payload.keyRepeatCount)
  }

  @Test
  fun `sensitive field allows control keypad clicks like Enter and Backspace but drops character keys`() {
    val normalizer = ActionNormalizer()
    val pwdTarget = passwordInputTarget()
    val events = listOf(
      RawCapturedEvent("k1", "key_press", 1_000L, "https://example.com/login", target = pwdTarget, keyName = "s", keyCode = "KeyS", isSensitiveField = true),
      RawCapturedEvent("k2", "key_press", 1_050L, "https://example.com/login", target = pwdTarget, keyName = "Backspace", keyCode = "Backspace", isSensitiveField = true),
      RawCapturedEvent("k3", "key_press", 1_300L, "https://example.com/login", target = pwdTarget, keyName = "Enter", keyCode = "Enter", isSensitiveField = true),
    )

    val actions = normalizer.processEvents("rec_pwd", events)

    assertEquals(2, actions.size)
    assertEquals("Backspace", actions[0].payload.keyName)
    assertEquals("Enter", actions[1].payload.keyName)
  }

  @Test
  fun `capture bridge parses key_press drain payload and serializer round trips keypad fields`() {
    val dispatchers = object : DispatcherProvider {
      override val main: CoroutineDispatcher = Dispatchers.Default
      override val io: CoroutineDispatcher = Dispatchers.Default
      override val default: CoroutineDispatcher = Dispatchers.Default
    }
    val bridge = InteractionCaptureBridge(JavaScriptInspectionBridge(dispatchers))
    val rawJson = """
      {
        "active": true,
        "paused": false,
        "events": [
          {
            "eventId": "s1_1",
            "rawEventType": "key_press",
            "timestampMillis": 5000,
            "pageUrl": "https://example.com/search",
            "pageTitle": "Search",
            "targetKey": "main|#q",
            "keyName": "Enter",
            "keyCode": "NumpadEnter",
            "keyModifiers": ["Ctrl", "Shift"],
            "keyRepeatCount": 1,
            "isSensitiveField": false,
            "target": {
              "tagName": "input",
              "elementCategory": "SEARCH_INPUT",
              "accessibleName": "Search",
              "selectors": [{"type": "ID", "value": "#q", "matchCount": 1, "isVerifiedUnique": true}]
            }
          },
          {
            "eventId": "s1_2",
            "rawEventType": "key_press",
            "timestampMillis": 5100,
            "pageUrl": "https://example.com/login",
            "targetKey": "main|#pwd",
            "keyName": "a",
            "keyCode": "KeyA",
            "isSensitiveField": true,
            "target": {
              "tagName": "input",
              "elementCategory": "PASSWORD_INPUT",
              "isSensitiveField": true,
              "selectors": [{"type": "ID", "value": "#pwd", "matchCount": 1, "isVerifiedUnique": true}]
            }
          }
        ]
      }
    """.trimIndent()

    val parsed = bridge.parseDrainPayload(rawJson)
    assertTrue(parsed is AppResult.Success)
    val events = (parsed as AppResult.Success).value.events
    assertEquals(2, events.size)
    assertEquals("Enter", events[0].keyName)
    assertEquals("NumpadEnter", events[0].keyCode)
    assertEquals(listOf("Ctrl", "Shift"), events[0].keyModifiers)
    assertNull(events[1].keyName)

    val payload = RecordedActionPayload(
      pageUrl = "https://example.com/search",
      keyName = "Delete",
      keyCode = "Delete",
      keyModifiers = listOf("Shift"),
      keyRepeatCount = 2,
    )
    val encoded = RecorderSerializer.serializePayload(payload, searchInputTarget())
    val decoded = RecorderSerializer.deserializePayload(encoded)
    assertTrue(decoded is AppResult.Success)
    val restored = (decoded as AppResult.Success).value
    assertEquals("Delete", restored.keyName)
    assertEquals("Delete", restored.keyCode)
    assertEquals(listOf("Shift"), restored.keyModifiers)
    assertEquals(2, restored.keyRepeatCount)
    assertEquals("Shift+Delete ×2", restored.formattedKeyChord())
  }

  @Test
  fun `validator rejects blank keyName and install script wires keydown and beforeinput listeners`() {
    val invalidAction = RecordedActionRecord(
      id = "a1",
      recordingId = "rec1",
      sequenceNumber = 1,
      actionType = RecordedActionType.KEY_PRESS,
      description = "Press Key",
      payload = RecordedActionPayload(pageUrl = "https://example.com", keyName = ""),
      target = searchInputTarget(),
      timestampMillis = 100L,
    )
    val validation = RecordingValidator.validateAction(invalidAction)
    assertTrue(validation is AppResult.Failure)

    val script = RecorderScriptProvider.buildInstallCaptureScript("sess_key", 180)
    assertTrue(script.contains("addEventListener('keydown', onKeyDown, true)"))
    assertTrue(script.contains("addEventListener('beforeinput', onBeforeInput, true)"))
    assertTrue(script.contains("removeEventListener('keydown', h.onKeyDown, true)"))
    assertTrue(script.contains("removeEventListener('beforeinput', h.onBeforeInput, true)"))
    assertTrue(script.contains("deleteContentBackward"))
    assertTrue(script.contains("deleteContentForward"))
    assertFalse(script.isBlank())
  }
}
