package com.uab.automation

import com.uab.inspector.ElementBounds
import com.uab.inspector.ElementCategory
import com.uab.inspector.SelectorType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.SerializedBounds
import com.uab.recorder.SerializedSelector
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SmartElementRecognizerTest {

  @Test
  fun `locates dynamic button accurately when id and hashed classes regenerate`() {
    val recordedTarget = RecordedTargetMetadata(
      tagName = "button",
      elementCategory = ElementCategory.BUTTON.name,
      accessibleName = "Add to Cart",
      sanitizedText = "Add to Cart",
      elementId = "radix-:r1a:",
      primarySelector = SerializedSelector(SelectorType.ID.name, "#radix-\\:r1a\\:", 0.44f),
      stableAttributes = mapOf(
        "aria-label" to "Add to Cart",
        "data-action" to "add-item",
        "uab_landmark" to "main",
        "uab_heading" to "Wireless Headphones",
        "uab_vp_x" to "0.52",
        "uab_vp_y" to "0.61",
      ),
      bounds = SerializedBounds(x = 120f, y = 420f, width = 180f, height = 44f),
    )

    val liveCandidates = listOf(
      SmartDomCandidate(
        smartIndex = 0,
        smartSelector = """[data-uab-smart-idx="0"]""",
        tagName = "button",
        elementCategory = ElementCategory.BUTTON.name,
        accessibleName = "Save for Later",
        visibleText = "Save for Later",
        ariaLabel = "Save for Later",
        elementId = "radix-:r99:",
        landmark = "main",
        heading = "Wireless Headphones",
        normX = 0.25f,
        normY = 0.61f,
      ),
      SmartDomCandidate(
        smartIndex = 1,
        smartSelector = """[data-uab-smart-idx="1"]""",
        tagName = "button",
        elementCategory = ElementCategory.BUTTON.name,
        accessibleName = "Add to Cart",
        visibleText = "Add to Cart",
        ariaLabel = "Add to Cart",
        dataAction = "add-item",
        elementId = "radix-:r4z:",
        landmark = "main",
        heading = "Wireless Headphones",
        bounds = ElementBounds(left = 124f, top = 425f, width = 180f, height = 44f),
        normX = 0.53f,
        normY = 0.62f,
      ),
      SmartDomCandidate(
        smartIndex = 2,
        smartSelector = """[data-uab-smart-idx="2"]""",
        tagName = "a",
        elementCategory = ElementCategory.LINK.name,
        accessibleName = "View Cart",
        visibleText = "View Cart",
        hrefPath = "/cart",
        landmark = "header",
        normX = 0.90f,
        normY = 0.06f,
      ),
    )

    val decision = SmartElementScorer.scoreCandidates(recordedTarget, liveCandidates)
    assertTrue("Expected Matched decision, got $decision", decision is SmartRecognitionDecision.Matched)
    val matched = decision as SmartRecognitionDecision.Matched
    assertEquals(1, matched.scored.candidate.smartIndex)
    assertEquals("""[data-uab-smart-idx="1"]""", matched.scored.candidate.smartSelector)
    assertTrue("Expected high confidence >= 0.85, got ${matched.scored.score}", matched.scored.score >= 0.85f)
  }

  @Test
  fun `matches elements with dynamic numeric counters or badges`() {
    val recordedTarget = RecordedTargetMetadata(
      tagName = "button",
      elementCategory = ElementCategory.BUTTON.name,
      accessibleName = "Cart (2)",
      sanitizedText = "Cart (2)",
      stableAttributes = mapOf("uab_landmark" to "header"),
    )

    val candidates = listOf(
      SmartDomCandidate(
        smartIndex = 0,
        smartSelector = """[data-uab-smart-idx="0"]""",
        tagName = "button",
        elementCategory = ElementCategory.BUTTON.name,
        accessibleName = "Cart (14)",
        visibleText = "Cart (14)",
        landmark = "header",
      ),
      SmartDomCandidate(
        smartIndex = 1,
        smartSelector = """[data-uab-smart-idx="1"]""",
        tagName = "button",
        elementCategory = ElementCategory.BUTTON.name,
        accessibleName = "Sign Out",
        visibleText = "Sign Out",
        landmark = "header",
      ),
    )

    val decision = SmartElementScorer.scoreCandidates(recordedTarget, candidates)
    assertTrue("Expected Matched decision, got $decision", decision is SmartRecognitionDecision.Matched)
    assertEquals(0, (decision as SmartRecognitionDecision.Matched).scored.candidate.smartIndex)
  }

  @Test
  fun `matches links when dynamic query parameters change while pathname stays stable`() {
    val recordedTarget = RecordedTargetMetadata(
      tagName = "a",
      elementCategory = ElementCategory.LINK.name,
      accessibleName = "Checkout",
      sanitizedText = "Checkout",
      stableAttributes = mapOf(
        "uab_href_path" to "/store/checkout/summary",
        "uab_landmark" to "main",
      ),
    )

    val candidates = listOf(
      SmartDomCandidate(
        smartIndex = 0,
        smartSelector = """[data-uab-smart-idx="0"]""",
        tagName = "a",
        elementCategory = ElementCategory.LINK.name,
        accessibleName = "Continue Shopping",
        visibleText = "Continue Shopping",
        hrefPath = "/store/catalog",
        destinationUrl = "https://shop.example.com/store/catalog?ref=nav",
        landmark = "main",
      ),
      SmartDomCandidate(
        smartIndex = 1,
        smartSelector = """[data-uab-smart-idx="1"]""",
        tagName = "a",
        elementCategory = ElementCategory.LINK.name,
        accessibleName = "Proceed to Checkout",
        visibleText = "Proceed to Checkout",
        hrefPath = "/store/checkout/summary",
        destinationUrl = "https://shop.example.com/store/checkout/summary?sid=998877&ei=xyz",
        landmark = "main",
      ),
    )

    val decision = SmartElementScorer.scoreCandidates(recordedTarget, candidates)
    assertTrue("Expected Matched decision, got $decision", decision is SmartRecognitionDecision.Matched)
    assertEquals(1, (decision as SmartRecognitionDecision.Matched).scored.candidate.smartIndex)
  }

  @Test
  fun `returns Ambiguous safety gate instead of guessing between two nearly identical buttons`() {
    val recordedTarget = RecordedTargetMetadata(
      tagName = "button",
      elementCategory = ElementCategory.BUTTON.name,
      accessibleName = "Remove",
      sanitizedText = "Remove",
      stableAttributes = mapOf("uab_landmark" to "main"),
    )

    val candidates = listOf(
      SmartDomCandidate(
        smartIndex = 0,
        smartSelector = """[data-uab-smart-idx="0"]""",
        tagName = "button",
        elementCategory = ElementCategory.BUTTON.name,
        accessibleName = "Remove",
        visibleText = "Remove",
        landmark = "main",
      ),
      SmartDomCandidate(
        smartIndex = 1,
        smartSelector = """[data-uab-smart-idx="1"]""",
        tagName = "button",
        elementCategory = ElementCategory.BUTTON.name,
        accessibleName = "Remove",
        visibleText = "Remove",
        landmark = "main",
      ),
    )

    val decision = SmartElementScorer.scoreCandidates(recordedTarget, candidates)
    assertTrue("Expected Ambiguous safety decision, got $decision", decision is SmartRecognitionDecision.Ambiguous)
    assertEquals(2, (decision as SmartRecognitionDecision.Ambiguous).candidates.size)
  }

  @Test
  fun `rejects incompatible element categories even if label text matches`() {
    val recordedTarget = RecordedTargetMetadata(
      tagName = "input",
      elementCategory = ElementCategory.TEXT_INPUT.name,
      accessibleName = "Search",
      stableAttributes = mapOf("placeholder" to "Search"),
    )

    val candidates = listOf(
      SmartDomCandidate(
        smartIndex = 0,
        smartSelector = """[data-uab-smart-idx="0"]""",
        tagName = "button",
        elementCategory = ElementCategory.BUTTON.name,
        accessibleName = "Search",
        visibleText = "Search",
      ),
    )

    val decision = SmartElementScorer.scoreCandidates(recordedTarget, candidates)
    assertTrue("Expected NotFound for incompatible category, got $decision", decision is SmartRecognitionDecision.NotFound)
  }

  @Test
  fun `parseSmartScanPayload ignores non-smart-recognition payloads`() {
    val nonSmart = JSONObject("""{"frameAvailable": true, "matchCount": 0}""")
    assertTrue(SmartElementScorer.parseSmartScanPayload(nonSmart, "https://example.com").isEmpty())

    val smartJson = JSONObject(
      """
      {
        "smartRecognition": true,
        "frameAvailable": true,
        "smartCandidates": [
          {
            "smartIndex": 3,
            "smartSelector": "[data-uab-smart-idx=\"3\"]",
            "tagName": "button",
            "category": "BUTTON",
            "accessibleName": "Submit Order",
            "visibleText": "Submit Order",
            "visible": true,
            "enabled": true,
            "obscured": false,
            "sensitive": false,
            "bounds": {"x": 10, "y": 20, "width": 100, "height": 40},
            "normX": 0.5,
            "normY": 0.4
          }
        ]
      }
      """.trimIndent()
    )
    val parsed = SmartElementScorer.parseSmartScanPayload(smartJson, "https://example.com")
    assertEquals(1, parsed.size)
    assertEquals(3, parsed.first().smartIndex)
    assertEquals("Submit Order", parsed.first().accessibleName)
  }

  @Test
  fun `matches dynamic hashed element IDs by stable stem when labels are sparse`() {
    val recordedTarget = RecordedTargetMetadata(
      tagName = "button",
      elementCategory = ElementCategory.BUTTON.name,
      elementId = "checkout-submit-9f3a2c",
      primarySelector = SerializedSelector(SelectorType.ID.name, "#checkout-submit-9f3a2c", 0.7f),
    )

    val candidates = listOf(
      SmartDomCandidate(
        smartIndex = 0,
        smartSelector = """[data-uab-smart-idx="0"]""",
        tagName = "button",
        elementCategory = ElementCategory.BUTTON.name,
        elementId = "cancel-order-11aa22",
        visibleText = "Back",
      ),
      SmartDomCandidate(
        smartIndex = 1,
        smartSelector = """[data-uab-smart-idx="1"]""",
        tagName = "button",
        elementCategory = ElementCategory.BUTTON.name,
        elementId = "checkout-submit-77b1d0",
        visibleText = "Go",
      ),
    )

    val decision = SmartElementScorer.scoreCandidates(recordedTarget, candidates)
    assertTrue("Expected Matched via stable ID stem, got $decision", decision is SmartRecognitionDecision.Matched)
    val matched = decision as SmartRecognitionDecision.Matched
    assertEquals(1, matched.scored.candidate.smartIndex)
    assertTrue(matched.scored.matchedSignals.any { it.contains("id-stem") })
  }

  @Test
  fun `extracts semantic clues from manual CSS selector when accessibleName is blank`() {
    val manualTarget = RecordedTargetMetadata(
      primarySelector = SerializedSelector(
        type = SelectorType.CSS.name,
        value = """button[aria-label="Send Message"]""",
        confidence = 0.85f,
      ),
    )

    val candidates = listOf(
      SmartDomCandidate(
        smartIndex = 0,
        smartSelector = """[data-uab-smart-idx="0"]""",
        tagName = "button",
        elementCategory = ElementCategory.BUTTON.name,
        accessibleName = "Attach File",
        ariaLabel = "Attach File",
        visibleText = "Attach",
      ),
      SmartDomCandidate(
        smartIndex = 1,
        smartSelector = """[data-uab-smart-idx="1"]""",
        tagName = "button",
        elementCategory = ElementCategory.BUTTON.name,
        accessibleName = "Send Message",
        ariaLabel = "Send Message",
        visibleText = "Send",
      ),
    )

    val decision = SmartElementScorer.scoreCandidates(manualTarget, candidates)
    assertTrue("Expected Matched from manual selector semantic clue, got $decision", decision is SmartRecognitionDecision.Matched)
    assertEquals(1, (decision as SmartRecognitionDecision.Matched).scored.candidate.smartIndex)
  }

  @Test
  fun `matches dynamic input using nearbyLabel when input id and placeholder change`() {
    val recordedTarget = RecordedTargetMetadata(
      tagName = "input",
      elementCategory = ElementCategory.TEXT_INPUT.name,
      accessibleName = "Shipping Postal Code",
      stableAttributes = mapOf("uab_landmark" to "form"),
    )

    val candidates = listOf(
      SmartDomCandidate(
        smartIndex = 0,
        smartSelector = """[data-uab-smart-idx="0"]""",
        tagName = "input",
        elementCategory = ElementCategory.TEXT_INPUT.name,
        elementId = "field-aaa111",
        nearbyLabel = "Full Name",
        landmark = "form",
      ),
      SmartDomCandidate(
        smartIndex = 1,
        smartSelector = """[data-uab-smart-idx="1"]""",
        tagName = "input",
        elementCategory = ElementCategory.TEXT_INPUT.name,
        elementId = "field-bbb222",
        nearbyLabel = "Shipping Postal Code",
        landmark = "form",
      ),
    )

    val decision = SmartElementScorer.scoreCandidates(recordedTarget, candidates)
    assertTrue("Expected Matched via nearbyLabel, got $decision", decision is SmartRecognitionDecision.Matched)
    assertEquals(1, (decision as SmartRecognitionDecision.Matched).scored.candidate.smartIndex)
  }

  @Test
  fun `parseSmartScanPayload preserves shadowPath and nearbyLabel for shadow DOM objects`() {
    val smartJson = JSONObject(
      """
      {
        "smartRecognition": true,
        "frameAvailable": true,
        "smartCandidates": [
          {
            "smartIndex": 5,
            "smartSelector": "[data-uab-smart-idx=\"5\"]",
            "tagName": "button",
            "category": "BUTTON",
            "accessibleName": "Publish Draft",
            "nearbyLabel": "Draft Actions",
            "shadowPath": ["app-shell", "editor-toolbar"],
            "visible": true,
            "enabled": true,
            "obscured": false,
            "sensitive": false,
            "bounds": {"x": 20, "y": 40, "width": 140, "height": 42}
          }
        ]
      }
      """.trimIndent()
    )

    val parsed = SmartElementScorer.parseSmartScanPayload(smartJson, "https://example.com")
    assertEquals(1, parsed.size)
    assertEquals("Draft Actions", parsed.first().nearbyLabel)
    assertEquals(listOf("app-shell", "editor-toolbar"), parsed.first().shadowPath)
  }

  @Test
  fun `parseSmartScanPayload parses durableSelector and toUpdatedRecordedTarget excludes ephemeral scan attribute`() {
    val smartJson = JSONObject(
      """
      {
        "smartRecognition": true,
        "frameAvailable": true,
        "smartCandidates": [
          {
            "smartIndex": 4,
            "smartSelector": "[data-uab-smart-idx=\"4\"]",
            "durableSelector": "[data-testid=\"confirm-booking\"]",
            "durableSelectorType": "CSS",
            "tagName": "button",
            "category": "BUTTON",
            "accessibleName": "Confirm Booking",
            "visibleText": "Confirm Booking",
            "ariaLabel": "Confirm Booking",
            "testId": "confirm-booking",
            "visible": true,
            "enabled": true,
            "obscured": false,
            "sensitive": false
          }
        ]
      }
      """.trimIndent()
    )

    val parsed = SmartElementScorer.parseSmartScanPayload(smartJson, "https://travel.example.com")
    assertEquals(1, parsed.size)
    val cand = parsed.first()
    assertEquals("""[data-testid="confirm-booking"]""", cand.durableSelector)
    assertEquals("CSS", cand.durableSelectorType)

    val previous = RecordedTargetMetadata(
      tagName = "button",
      elementCategory = ElementCategory.BUTTON.name,
      accessibleName = "Book Now",
      primarySelector = SerializedSelector(SelectorType.ID.name, "#old-book-btn", 0.9f),
    )
    val updated = cand.toUpdatedRecordedTarget(previous)!!
    assertEquals("""[data-testid="confirm-booking"]""", updated.primarySelector?.value)
    assertEquals(SelectorType.CSS.name, updated.primarySelector?.type)
    assertTrue(updated.primarySelector?.value?.contains("data-uab-smart-idx") == false)
    assertEquals("Confirm Booking", updated.accessibleName)
    assertTrue(updated.alternativeSelectors.any { it.value == "#old-book-btn" })
  }

  @Test
  fun `rankUserSuggestions returns ranked category-compatible candidates when auto-match fails`() {
    val recordedTarget = RecordedTargetMetadata(
      tagName = "button",
      elementCategory = ElementCategory.BUTTON.name,
      accessibleName = "Old Submit Label",
      sanitizedText = "Old Submit Label",
    )
    val candidates = listOf(
      SmartDomCandidate(
        smartIndex = 0,
        smartSelector = """[data-uab-smart-idx="0"]""",
        durableSelector = "#help-link",
        durableSelectorType = "ID",
        tagName = "a",
        elementCategory = ElementCategory.LINK.name,
        accessibleName = "Help Center",
        visibleText = "Help Center",
        visible = true,
        enabled = true,
      ),
      SmartDomCandidate(
        smartIndex = 1,
        smartSelector = """[data-uab-smart-idx="1"]""",
        durableSelector = """[data-testid="continue-order"]""",
        durableSelectorType = "CSS",
        tagName = "button",
        elementCategory = ElementCategory.BUTTON.name,
        accessibleName = "Continue Order",
        visibleText = "Continue Order",
        testId = "continue-order",
        visible = true,
        enabled = true,
      ),
      SmartDomCandidate(
        smartIndex = 2,
        smartSelector = """[data-uab-smart-idx="2"]""",
        tagName = "button",
        elementCategory = ElementCategory.BUTTON.name,
        accessibleName = "Hidden Action",
        visible = false,
        enabled = true,
      ),
    )

    val decision = SmartElementScorer.scoreCandidates(recordedTarget, candidates)
    assertTrue("Expected NotFound when labels diverged, got $decision", decision is SmartRecognitionDecision.NotFound)

    val suggestions = SmartElementScorer.rankUserSuggestions(recordedTarget, candidates)
    assertEquals(2, suggestions.size) // excludes hidden candidate #2
    assertEquals(1, suggestions.first().candidate.smartIndex) // matching BUTTON tag ranks above LINK
  }
}

