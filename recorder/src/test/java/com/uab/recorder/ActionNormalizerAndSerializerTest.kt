package com.uab.recorder

import com.uab.core.AppResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionNormalizerAndSerializerTest {

  @Test
  fun `normalizer suppresses duplicate clicks from bubbling within window while preserving distinct clicks`() {
    val normalizer = ActionNormalizer(NormalizationPolicy(duplicateClickWindowMillis = 300L))
    val btnTarget = RecordedTargetMetadata(
      primarySelector = SerializedSelector(type = "ID", value = "#submit-btn", isVerifiedUnique = true, matchCount = 1),
      tagName = "button",
      elementCategory = "BUTTON",
      accessibleName = "Submit",
    )

    normalizer.processEvents(
      recordingId = "rec_1",
      events = listOf(
        RawCapturedEvent(
          eventId = "e1",
          rawEventType = "click",
          timestampMillis = 1_000L,
          pageUrl = "https://example.com",
          targetKey = "main|#submit-btn",
          target = btnTarget,
        ),
        RawCapturedEvent(
          eventId = "e2",
          rawEventType = "click",
          timestampMillis = 1_120L,
          pageUrl = "https://example.com",
          targetKey = "main|#submit-btn",
          target = btnTarget,
        ),
        RawCapturedEvent(
          eventId = "e3",
          rawEventType = "click",
          timestampMillis = 1_500L,
          pageUrl = "https://example.com",
          targetKey = "main|#submit-btn",
          target = btnTarget,
        ),
      ),
    )

    val actions = normalizer.snapshot()
    assertEquals(2, actions.size)
    assertEquals(listOf(1, 2), actions.map { it.sequenceNumber })
    assertEquals(RecordedActionType.CLICK, actions[0].actionType)
  }

  @Test
  fun `normalizer collapses consecutive text input events into single stabilized TEXT_CHANGE action`() {
    val normalizer = ActionNormalizer(NormalizationPolicy(inputGroupWindowMillis = 2_000L))
    val fieldTarget = RecordedTargetMetadata(
      primarySelector = SerializedSelector(type = "NAME", value = "input[name=\"email\"]", isVerifiedUnique = true, matchCount = 1),
      tagName = "input",
      elementCategory = "EMAIL_INPUT",
      nameAttribute = "email",
      accessibleName = "Email",
    )

    normalizer.processEvents(
      recordingId = "rec_2",
      events = listOf(
        RawCapturedEvent("e1", "input", 2_000L, "https://example.com/login", targetKey = "main|email", target = fieldTarget, inputValue = "a"),
        RawCapturedEvent("e2", "input", 2_100L, "https://example.com/login", targetKey = "main|email", target = fieldTarget, inputValue = "alex@"),
        RawCapturedEvent("e3", "text_change", 2_350L, "https://example.com/login", targetKey = "main|email", target = fieldTarget, inputValue = "alex@example.com", isFinalizedInput = true),
      ),
    )

    val actions = normalizer.snapshot()
    assertEquals(1, actions.size)
    assertEquals(RecordedActionType.TEXT_CHANGE, actions[0].actionType)
    assertEquals("alex@example.com", actions[0].payload.inputText)
    assertFalse(actions[0].payload.isValueRedacted)
  }

  @Test
  fun `normalizer excludes password credit card bearer tokens and UAB overlay events`() {
    val normalizer = ActionNormalizer()
    val passwordTarget = RecordedTargetMetadata(
      primarySelector = SerializedSelector(type = "ID", value = "#pwd"),
      tagName = "input",
      elementCategory = "PASSWORD_INPUT",
      elementId = "pwd",
      stableAttributes = mapOf("type" to "password", "autocomplete" to "current-password"),
      isSensitiveField = true,
    )
    val cardTarget = RecordedTargetMetadata(
      primarySelector = SerializedSelector(type = "NAME", value = "input[name=\"cardnumber\"]"),
      tagName = "input",
      elementCategory = "TEXT_INPUT",
      nameAttribute = "cardnumber",
    )

    normalizer.processEvents(
      recordingId = "rec_3",
      events = listOf(
        RawCapturedEvent(
          eventId = "e_overlay",
          rawEventType = "click",
          timestampMillis = 1_000L,
          pageUrl = "https://bank.example.com?token=secret123",
          isFromUabOverlay = true,
        ),
        RawCapturedEvent(
          eventId = "e_pwd",
          rawEventType = "text_change",
          timestampMillis = 1_200L,
          pageUrl = "https://bank.example.com/login?token=supersecret",
          target = passwordTarget,
          inputValue = "MySuperSecretPassword!",
          isSensitiveField = true,
          isFinalizedInput = true,
        ),
        RawCapturedEvent(
          eventId = "e_card",
          rawEventType = "text_change",
          timestampMillis = 1_500L,
          pageUrl = "https://bank.example.com/pay",
          target = cardTarget,
          inputValue = "4111 1111 1111 1111",
          isFinalizedInput = true,
        ),
      ),
    )

    val actions = normalizer.snapshot()
    assertEquals(2, actions.size)
    // Overlay event ignored completely
    assertTrue(actions.none { it.id == "e_overlay" })

    // Password input redacted & query token scrubbed
    assertNull(actions[0].payload.inputText)
    assertTrue(actions[0].payload.isValueRedacted)
    assertFalse(actions[0].payload.pageUrl.contains("supersecret"))
    assertTrue(actions[0].payload.pageUrl.contains("token=[REDACTED]"))

    // Card number input redacted
    assertNull(actions[1].payload.inputText)
    assertTrue(actions[1].payload.isValueRedacted)

    // Serialized JSON contains zero raw secrets
    val payloadJson = RecorderSerializer.serializePayload(actions[0].payload, actions[0].target)
    assertFalse(payloadJson.contains("MySuperSecretPassword"))
    assertFalse(payloadJson.contains("supersecret"))
  }

  @Test
  fun `normalizer debounces and merges repeated scroll events into one directional scroll action`() {
    val normalizer = ActionNormalizer(NormalizationPolicy(scrollMergeWindowMillis = 1_000L, minScrollDeltaPx = 20f))

    normalizer.processEvents(
      recordingId = "rec_4",
      events = listOf(
        RawCapturedEvent("s1", "scroll", 1_000L, "https://news.example.com", scrollX = 0f, scrollY = 120f, scrollDeltaX = 0f, scrollDeltaY = 120f),
        RawCapturedEvent("s2", "scroll", 1_250L, "https://news.example.com", scrollX = 0f, scrollY = 380f, scrollDeltaX = 0f, scrollDeltaY = 260f),
        RawCapturedEvent("s3", "scroll", 1_500L, "https://news.example.com", scrollX = 0f, scrollY = 640f, scrollDeltaX = 0f, scrollDeltaY = 260f),
      ),
    )

    val actions = normalizer.snapshot()
    assertEquals(1, actions.size)
    assertEquals(RecordedActionType.SCROLL, actions[0].actionType)
    assertEquals("DOWN", actions[0].payload.scrollDirection)
    assertEquals(640f, actions[0].payload.scrollTargetY)
    assertEquals(640f, actions[0].payload.scrollDeltaY)
  }

  @Test
  fun `serializer round-trips versioned payload and target metadata and validator rejects blank names`() {
    val target = RecordedTargetMetadata(
      primarySelector = SerializedSelector(type = "ID", value = "#checkout", isVerifiedUnique = true, matchCount = 1),
      alternativeSelectors = listOf(SerializedSelector(type = "CSS_STRUCTURAL", value = "main > button")),
      tagName = "button",
      elementCategory = "BUTTON",
      accessibleName = "Checkout",
      frameId = "main",
      framePath = listOf("main"),
    )
    val payload = RecordedActionPayload(
      pageUrl = "https://shop.example.com/cart",
      pageTitle = "Cart",
      waitTimeoutMillis = 5_000L,
    )

    val payloadJson = RecorderSerializer.serializePayload(payload, target)
    val targetJson = RecorderSerializer.serializeTarget(target)

    val decodedPayload = RecorderSerializer.deserializePayload(payloadJson)
    val decodedTarget = RecorderSerializer.deserializeTarget(targetJson)

    assertTrue(decodedPayload is AppResult.Success)
    assertTrue(decodedTarget is AppResult.Success)
    assertEquals(5_000L, (decodedPayload as AppResult.Success).value.waitTimeoutMillis)
    assertEquals("#checkout", (decodedTarget as AppResult.Success).value.primarySelector?.value)

    assertTrue(RecordingValidator.validateRecordingName("   ") is AppResult.Failure)
    assertTrue(RecordingValidator.validateRecordingName("Valid Draft") is AppResult.Success)
  }
}
