package com.uab.conditions

import com.uab.core.AppResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveRuntimeConditionsTest {

  private class FakeLiveProbe(
    var internetConnected: Boolean = true,
    var networkType: String = "WIFI",
    var elementResults: Map<String, LiveElementProbeResult> = emptyMap(),
    var visualResult: LiveVisualProbeResult = LiveVisualProbeResult(detected = false),
    var pageSnapshot: LivePageSnapshot = LivePageSnapshot(
      url = "https://example.com/dashboard",
      title = "Dashboard",
      visibleText = "Welcome back, order confirmed",
    ),
  ) : LiveConditionProbe {
    var lastVisualRegion: FloatArray? = null
    var lastVisualMode: ImageLocationDetectionMode? = null

    override suspend fun isInternetConnected(): Boolean = internetConnected
    override suspend fun getNetworkType(): String = networkType

    override suspend fun checkElement(
      selector: String,
      selectorType: LiveElementSelectorType,
      requireVisible: Boolean,
    ): LiveElementProbeResult = elementResults[selector]
      ?: LiveElementProbeResult(exists = false, visible = false, matchCount = 0)

    override suspend fun checkImageAtLocation(
      regionX: Float,
      regionY: Float,
      regionWidth: Float,
      regionHeight: Float,
      mode: ImageLocationDetectionMode,
      expectedText: String?,
      referenceImageUri: String?,
      minConfidence: Float,
    ): LiveVisualProbeResult {
      lastVisualRegion = floatArrayOf(regionX, regionY, regionWidth, regionHeight)
      lastVisualMode = mode
      return visualResult
    }

    override suspend fun getPageSnapshot(): LivePageSnapshot = pageSnapshot
  }

  private val evaluator = ConditionEvaluator()

  @Test
  fun `internet connection and network type evaluate against live probe`() = runTest {
    val probe = FakeLiveProbe(internetConnected = true, networkType = "WIFI")

    val onlineDef = ConditionDefinition(
      root = ConditionNode.Group(
        operator = LogicalOperator.AND,
        children = listOf(
          ConditionNode.Comparison(
            left = ConditionOperand(ConditionOperandType.INTERNET_CONNECTION),
            operator = ConditionOperator.IS_TRUE,
          ),
          ConditionNode.Comparison(
            left = ConditionOperand(ConditionOperandType.NETWORK_TYPE),
            operator = ConditionOperator.EQUALS_IGNORE_CASE,
            right = ConditionOperand(ConditionOperandType.LITERAL_STRING, literalValue = "wifi"),
          ),
        ),
      ),
    )

    val onlineRes = evaluator.evaluate(onlineDef, emptyMap(), liveProbe = probe)
    assertTrue(onlineRes is ConditionEvaluationOutcome.Succeeded)
    assertTrue((onlineRes as ConditionEvaluationOutcome.Succeeded).result)
    assertTrue(onlineRes.summary.contains("Internet is connected"))

    probe.internetConnected = false
    probe.networkType = "OFFLINE"
    val offlineRes = evaluator.evaluate(onlineDef, emptyMap(), liveProbe = probe)
    assertTrue(offlineRes is ConditionEvaluationOutcome.Succeeded)
    assertFalse((offlineRes as ConditionEvaluationOutcome.Succeeded).result)
  }

  @Test
  fun `element exists and element text respect visibility and missing state`() = runTest {
    val probe = FakeLiveProbe(
      elementResults = mapOf(
        "#submit-btn" to LiveElementProbeResult(exists = true, visible = true, text = "Pay Now"),
        "#hidden-banner" to LiveElementProbeResult(exists = true, visible = false, text = "Hidden"),
      ),
    )

    val visibleFoundDef = ConditionDefinition(
      root = ConditionNode.Group(
        children = listOf(
          ConditionNode.Comparison(
            left = ConditionOperand(
              operandType = ConditionOperandType.ELEMENT_EXISTS,
              elementSelector = "#submit-btn",
              elementSelectorType = LiveElementSelectorType.CSS,
              requireElementVisible = true,
            ),
            operator = ConditionOperator.IS_TRUE,
          ),
          ConditionNode.Comparison(
            left = ConditionOperand(
              operandType = ConditionOperandType.ELEMENT_TEXT,
              elementSelector = "#submit-btn",
            ),
            operator = ConditionOperator.CONTAINS,
            right = ConditionOperand(ConditionOperandType.LITERAL_STRING, literalValue = "Pay"),
          ),
        ),
      ),
    )
    val res1 = evaluator.evaluate(visibleFoundDef, emptyMap(), liveProbe = probe)
    assertTrue(res1 is ConditionEvaluationOutcome.Succeeded && res1.result)

    val hiddenRequiredVisible = ConditionDefinition(
      root = ConditionNode.Group(
        children = listOf(
          ConditionNode.Comparison(
            left = ConditionOperand(
              operandType = ConditionOperandType.ELEMENT_EXISTS,
              elementSelector = "#hidden-banner",
              requireElementVisible = true,
            ),
            operator = ConditionOperator.IS_TRUE,
          ),
        ),
      ),
    )
    val res2 = evaluator.evaluate(hiddenRequiredVisible, emptyMap(), liveProbe = probe)
    assertTrue(res2 is ConditionEvaluationOutcome.Succeeded && !res2.result)

    val hiddenNotRequiredVisible = ConditionDefinition(
      root = ConditionNode.Group(
        children = listOf(
          ConditionNode.Comparison(
            left = ConditionOperand(
              operandType = ConditionOperandType.ELEMENT_EXISTS,
              elementSelector = "#hidden-banner",
              requireElementVisible = false,
            ),
            operator = ConditionOperator.IS_TRUE,
          ),
        ),
      ),
    )
    val res3 = evaluator.evaluate(hiddenNotRequiredVisible, emptyMap(), liveProbe = probe)
    assertTrue(res3 is ConditionEvaluationOutcome.Succeeded && res3.result)
  }

  @Test
  fun `image at location evaluates and round trips cleanly through JSON parser`() = runTest {
    val probe = FakeLiveProbe(
      visualResult = LiveVisualProbeResult(detected = true, confidence = 0.92f, matchedText = "Done"),
    )
    val def = ConditionDefinition(
      root = ConditionNode.Group(
        children = listOf(
          ConditionNode.Comparison(
            left = ConditionOperand(
              operandType = ConditionOperandType.IMAGE_AT_LOCATION,
              regionX = 0.10f,
              regionY = 0.20f,
              regionWidth = 0.50f,
              regionHeight = 0.30f,
              imageDetectionMode = ImageLocationDetectionMode.TEXT_IN_REGION,
              expectedVisualText = "Done",
              minMatchConfidence = 0.75f,
            ),
            operator = ConditionOperator.IS_TRUE,
          ),
        ),
      ),
    )

    val json = ConditionExpressionParser.serializeDefinition(def)
    val parsed = ConditionExpressionParser.deserializeDefinition(json)
    assertTrue(parsed is AppResult.Success)
    val restored = (parsed as AppResult.Success).value
    assertTrue(restored.summary.contains("OCR \"Done\" at (10%, 20%, 50%×30%) is detected"))

    val eval = evaluator.evaluate(restored, emptyMap(), liveProbe = probe)
    assertTrue(eval is ConditionEvaluationOutcome.Succeeded && eval.result)
    assertEquals(ImageLocationDetectionMode.TEXT_IN_REGION, probe.lastVisualMode)
    assertEquals(0.10f, probe.lastVisualRegion!![0], 0.001f)
  }

  @Test
  fun `page url title and text conditions evaluate live page snapshot`() = runTest {
    val probe = FakeLiveProbe()
    val def = ConditionDefinition(
      root = ConditionNode.Group(
        operator = LogicalOperator.AND,
        children = listOf(
          ConditionNode.Comparison(
            left = ConditionOperand(ConditionOperandType.PAGE_URL),
            operator = ConditionOperator.CONTAINS,
            right = ConditionOperand(ConditionOperandType.LITERAL_STRING, literalValue = "/dashboard"),
          ),
          ConditionNode.Comparison(
            left = ConditionOperand(ConditionOperandType.PAGE_TITLE),
            operator = ConditionOperator.EQUALS,
            right = ConditionOperand(ConditionOperandType.LITERAL_STRING, literalValue = "Dashboard"),
          ),
          ConditionNode.Comparison(
            left = ConditionOperand(ConditionOperandType.PAGE_TEXT),
            operator = ConditionOperator.CONTAINS,
            right = ConditionOperand(ConditionOperandType.LITERAL_STRING, literalValue = "order confirmed"),
          ),
        ),
      ),
    )

    val eval = evaluator.evaluate(def, emptyMap(), liveProbe = probe)
    assertTrue(eval is ConditionEvaluationOutcome.Succeeded && eval.result)
  }

  @Test
  fun `validator catches missing element selector and missing image mode inputs`() {
    val missingSelector = ConditionDefinition(
      root = ConditionNode.Group(
        children = listOf(
          ConditionNode.Comparison(
            left = ConditionOperand(ConditionOperandType.ELEMENT_EXISTS, elementSelector = "   "),
            operator = ConditionOperator.IS_TRUE,
          ),
        ),
      ),
    )
    assertFalse(ConditionValidator.validate(missingSelector).isValid)

    val missingOcrText = ConditionDefinition(
      root = ConditionNode.Group(
        children = listOf(
          ConditionNode.Comparison(
            left = ConditionOperand(
              operandType = ConditionOperandType.IMAGE_AT_LOCATION,
              regionX = 0.1f,
              regionY = 0.1f,
              regionWidth = 0.4f,
              regionHeight = 0.4f,
              imageDetectionMode = ImageLocationDetectionMode.TEXT_IN_REGION,
              expectedVisualText = "",
            ),
            operator = ConditionOperator.IS_TRUE,
          ),
        ),
      ),
    )
    assertFalse(ConditionValidator.validate(missingOcrText).isValid)

    val missingRefImg = ConditionDefinition(
      root = ConditionNode.Group(
        children = listOf(
          ConditionNode.Comparison(
            left = ConditionOperand(
              operandType = ConditionOperandType.IMAGE_AT_LOCATION,
              regionX = 0.1f,
              regionY = 0.1f,
              regionWidth = 0.4f,
              regionHeight = 0.4f,
              imageDetectionMode = ImageLocationDetectionMode.REFERENCE_IMAGE,
              referenceImageUri = null,
            ),
            operator = ConditionOperator.IS_TRUE,
          ),
        ),
      ),
    )
    assertFalse(ConditionValidator.validate(missingRefImg).isValid)
  }
}
