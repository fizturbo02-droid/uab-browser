package com.uab.recorder

import com.uab.inspector.SelectorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveDataProtectionAuditTest {

  @Test
  fun `normalizer and serializer redact every required sensitive category and never persist raw values`() {
    val normalizer = ActionNormalizer()
    val sensitiveCases = listOf(
      Triple("password", "MySuperSecretP@ss123", SensitiveFieldCategory.PASSWORD),
      Triple("card_number", "4111 1111 1111 1111", SensitiveFieldCategory.PAYMENT_CARD),
      Triple("cvv", "739", SensitiveFieldCategory.PAYMENT_SECURITY_CODE),
      Triple("bank_iban", "DE89370400440532013000", SensitiveFieldCategory.BANK_CREDENTIAL),
      Triple("otp_code", "847291", SensitiveFieldCategory.OTP_OR_AUTH_CODE),
      Triple("access_token", "Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.signature12345", SensitiveFieldCategory.ACCESS_OR_SESSION_TOKEN),
      Triple("recovery_phrase", "apple banana cherry delta echo foxtrot golf hotel india juliet kilo lima", SensitiveFieldCategory.PRIVATE_KEY_OR_RECOVERY_PHRASE),
    )

    sensitiveCases.forEachIndexed { idx, (fieldName, secretValue, expectedCategory) ->
      val target = RecordedTargetMetadata(
        tagName = "input",
        elementCategory = "TEXT_INPUT",
        elementId = "f_$idx",
        nameAttribute = fieldName,
        accessibleName = fieldName,
        primarySelector = SerializedSelector(SelectorType.ID.name, "#f_$idx", 0.95f),
      )
      assertEquals(
        expectedCategory,
        RecorderSensitiveDataGuard.classifySensitiveField(
          tagName = target.tagName,
          elementCategory = target.elementCategory,
          elementId = target.elementId,
          nameAttribute = target.nameAttribute,
          accessibleName = target.accessibleName,
          attributes = target.stableAttributes,
        ),
      )

      val raw = RawCapturedEvent(
        eventId = "ev_$idx",
        rawEventType = "input",
        timestampMillis = 1000L + idx * 5000L,
        pageUrl = "https://example.com/form?token=$secretValue",
        pageTitle = "Form",
        targetKey = "#f_$idx",
        target = target,
        inputValue = secretValue,
        isSensitiveField = false,
      )
      val actions = normalizer.processSingleEvent("rec_audit", raw)
      val recorded = actions.last()

      assertTrue("Expected target marked sensitive for $fieldName", recorded.target.isSensitiveField)
      assertTrue("Expected payload redacted for $fieldName", recorded.payload.isValueRedacted)
      assertNull("Expected null inputText for $fieldName", recorded.payload.inputText)
      assertFalse("Secret value leaked in description for $fieldName", recorded.description.contains(secretValue))

      val serializedPayload = RecorderSerializer.serializePayload(recorded.payload, recorded.target)
      val serializedTarget = RecorderSerializer.serializeTarget(recorded.target)
      assertFalse("Secret value leaked in serialized payload for $fieldName", serializedPayload.contains(secretValue))
      assertFalse("Secret value leaked in serialized target for $fieldName", serializedTarget.contains(secretValue))
    }
  }

  @Test
  fun `sensitive values typed into ordinary unlabeled fields are still detected and redacted`() {
    val normalizer = ActionNormalizer()
    val ordinaryTarget = RecordedTargetMetadata(
      tagName = "input",
      elementCategory = "TEXT_INPUT",
      elementId = "notes_box",
      nameAttribute = "notes",
      accessibleName = "Notes",
      isSensitiveField = false,
      primarySelector = SerializedSelector(SelectorType.ID.name, "#notes_box", 0.95f),
    )

    val valueSecrets = listOf(
      "4532 0151 1283 0366",
      "-----BEGIN RSA PRIVATE KEY-----\nMIIEowIBAAKCAQEA",
      "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJ1c2VyIjoiYWRtaW4ifQ.abc123def456",
      "abandon ability able about above absent absorb abstract absurd abuse access accident",
    )

    valueSecrets.forEachIndexed { idx, secret ->
      normalizer.reset()
      val actions = normalizer.processSingleEvent(
        recordingId = "rec_val_audit",
        raw = RawCapturedEvent(
          eventId = "v_$idx",
          rawEventType = "input",
          timestampMillis = 2000L + idx * 5000L,
          pageUrl = "https://example.com/notes",
          pageTitle = "Notes",
          targetKey = "#notes_box",
          target = ordinaryTarget,
          inputValue = secret,
          isSensitiveField = false,
        ),
      )
      val recorded = actions.single()
      assertTrue("Value-triggered redaction must mark isValueRedacted for case $idx", recorded.payload.isValueRedacted)
      assertTrue("Value-triggered redaction must mark target.isSensitiveField for case $idx", recorded.target.isSensitiveField)
      assertNull("Sensitive value must never be stored in inputText for case $idx", recorded.payload.inputText)
      assertFalse("Sensitive value must not appear in description for case $idx", recorded.description.contains(secret.take(12)))
    }
  }
}
