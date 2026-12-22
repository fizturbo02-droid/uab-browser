package com.uab.extraction

import com.uab.core.DispatcherProvider
import com.uab.inspector.InspectionPortProvider
import com.uab.inspector.InspectionWebViewPort
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.recorder.SerializedSelector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExtractionEngineTest {

  private val testDispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Default
    override val io: CoroutineDispatcher = Dispatchers.Default
    override val default: CoroutineDispatcher = Dispatchers.Default
  }

  private fun createEngine(port: FakeInspectionPort): Pair<DataExtractionEngine, ExtractionCoordinator> {
    val bridge = JavaScriptInspectionBridge(testDispatchers)
    val engine = DataExtractionEngine(bridge)
    val persistence = InMemoryExtractionPersistence()
    val repo = ExtractionRepository(persistence)
    val provider = object : InspectionPortProvider {
      override fun getPort(profileId: String, tabId: String): InspectionWebViewPort? =
        if (profileId == port.profileId && tabId == port.tabId) port else null
    }
    return engine to ExtractionCoordinator(engine, repo, provider)
  }

  @Test
  fun `extracts typed single-object fields cleanly with normalization and validation`() = runBlocking {
    val port = FakeInspectionPort(currentUrl = "https://store.example.com/product/42")
    port.responder = { _ ->
      """
      {
        "ok": true,
        "mode": "SINGLE",
        "pageUrl": "https://store.example.com/product/42",
        "fields": [
          {"fieldName":"title","matched":true,"matchCount":1,"ambiguous":false,"visible":true,"rawValue":"  Mechanical Keyboard  "},
          {"fieldName":"price","matched":true,"matchCount":1,"ambiguous":false,"visible":true,"rawValue":"$149.95"},
          {"fieldName":"in_stock","matched":true,"matchCount":1,"ambiguous":false,"visible":true,"rawValue":"true"},
          {"fieldName":"released","matched":true,"matchCount":1,"ambiguous":false,"visible":true,"rawValue":"2026-03-15"},
          {"fieldName":"product_url","matched":true,"matchCount":1,"ambiguous":false,"visible":true,"rawValue":"/product/42"},
          {"fieldName":"specs","matched":true,"matchCount":1,"ambiguous":false,"visible":true,"rawValue":"{\"switches\":\"Tactile\"}"},
          {"fieldName":"tags","matched":true,"matchCount":1,"ambiguous":false,"visible":true,"rawValue":"[\"wireless\",\"rgb\"]"}
        ]
      }
      """.trimIndent()
    }
    val (engine, _) = createEngine(port)
    val def = ExtractionDefinition(
      id = "def_single",
      name = "Product Page",
      targetDomain = "store.example.com",
      fields = listOf(
        field("title", ExtractionDataType.STRING, "#title", isRequired = true),
        field("price", ExtractionDataType.NUMBER, ".price", stripCurrency = true, validation = FieldValidationRules(minNumber = 1.0)),
        field("in_stock", ExtractionDataType.BOOLEAN, ".stock"),
        field("released", ExtractionDataType.DATE, ".date"),
        field("product_url", ExtractionDataType.URL, "a.canonical", ExtractionMethod.LINK_HREF),
        field("specs", ExtractionDataType.OBJECT, ".specs"),
        field("tags", ExtractionDataType.ARRAY, ".tags"),
      ),
    )

    val run = engine.executeExtraction(def, port, "p1", "tab1")
    assertEquals(ExtractionRunStatus.COMPLETED, run.status)
    assertEquals(1, run.recordCount)
    assertFalse(run.isPartialResult)
    assertTrue(run.structuredDataJson.contains("\"title\":\"Mechanical Keyboard\""))
    assertTrue(run.structuredDataJson.contains("\"price\":149.95"))
    assertTrue(run.structuredDataJson.contains("\"in_stock\":true"))
    assertTrue(run.structuredDataJson.contains("\"released\":\"2026-03-15\""))
    assertTrue(run.structuredDataJson.contains("\"product_url\":\"https://store.example.com/product/42\""))
    assertTrue(run.structuredDataJson.contains("\"switches\":\"Tactile\""))
    assertTrue(run.structuredDataJson.contains("\"wireless\""))
  }

  @Test
  fun `extracts bounded collection and emits record limit warning`() = runBlocking {
    val port = FakeInspectionPort(currentUrl = "https://store.example.com/catalog")
    port.responder = { _ ->
      """
      {
        "ok": true,
        "mode": "COLLECTION",
        "pageUrl": "https://store.example.com/catalog",
        "totalContainersFound": 25,
        "limitReached": true,
        "maxRecords": 2,
        "pagination": {"hasNextPageIndicator": true, "nextPageLabel": "Next"},
        "records": [
          {"recordIndex":0,"fields":[
            {"fieldName":"name","matched":true,"matchCount":1,"visible":true,"rawValue":"Item A"},
            {"fieldName":"price","matched":true,"matchCount":1,"visible":true,"rawValue":"$19.50"}
          ]},
          {"recordIndex":1,"fields":[
            {"fieldName":"name","matched":true,"matchCount":1,"visible":true,"rawValue":"Item B"},
            {"fieldName":"price","matched":true,"matchCount":1,"visible":true,"rawValue":"$29.00"}
          ]}
        ]
      }
      """.trimIndent()
    }
    val (engine, _) = createEngine(port)
    val def = ExtractionDefinition(
      id = "def_col",
      name = "Catalog Grid",
      isCollection = true,
      collectionConfig = CollectionExtractionConfig(
        itemContainerSelector = SerializedSelector("CSS", ".product-card"),
        maxRecords = 2,
        detectPaginationMetadata = true,
      ),
      fields = listOf(
        field("name", ExtractionDataType.STRING, ".name", isRequired = true),
        field("price", ExtractionDataType.NUMBER, ".price", stripCurrency = true),
      ),
    )

    val run = engine.executeExtraction(def, port, "p1", "tab1")
    assertEquals(ExtractionRunStatus.PARTIALLY_COMPLETED, run.status)
    assertTrue(run.isCollection)
    assertEquals(2, run.recordCount)
    assertEquals(2, run.recordsJson.size)
    assertTrue(run.warnings.any { it.code == ExtractionErrorCode.RECORD_LIMIT_REACHED })
    assertEquals("Next", run.paginationMetadata?.nextPageLabel)
  }

  @Test
  fun `missing required field always fails even when partial failure policy selected`() = runBlocking {
    val port = FakeInspectionPort()
    port.responder = { _ ->
      """
      {
        "ok": true,
        "mode": "SINGLE",
        "pageUrl": "https://shop.example.com/item",
        "fields": [
          {"fieldName":"sku","matched":false,"matchCount":0,"visible":false,"rawValue":null},
          {"fieldName":"note","matched":true,"matchCount":1,"visible":true,"rawValue":"Optional ok"}
        ]
      }
      """.trimIndent()
    }
    val (engine, _) = createEngine(port)
    val def = ExtractionDefinition(
      id = "def_req",
      name = "Required Check",
      failurePolicy = ExtractionFailurePolicy.CONTINUE_WITH_PARTIAL_RESULT,
      fields = listOf(
        field("sku", ExtractionDataType.STRING, "#sku", isRequired = true),
        field("note", ExtractionDataType.STRING, "#note", isRequired = false),
      ),
    )

    val run = engine.executeExtraction(def, port, "p1", "tab1")
    assertEquals(ExtractionRunStatus.FAILED, run.status)
    assertTrue(run.fieldErrors.any { it.fieldName == "sku" && it.code == ExtractionErrorCode.REQUIRED_FIELD_MISSING })
  }

  @Test
  fun `optional field failure yields PARTIALLY_COMPLETED and type mismatch fails validation`() = runBlocking {
    val port = FakeInspectionPort()
    port.responder = { _ ->
      """
      {
        "ok": true,
        "mode": "SINGLE",
        "pageUrl": "https://shop.example.com/item",
        "fields": [
          {"fieldName":"title","matched":true,"matchCount":1,"visible":true,"rawValue":"Widget"},
          {"fieldName":"qty","matched":true,"matchCount":1,"visible":true,"rawValue":"not-a-number"}
        ]
      }
      """.trimIndent()
    }
    val (engine, _) = createEngine(port)
    val def = ExtractionDefinition(
      id = "def_opt",
      name = "Optional Conversion Check",
      failurePolicy = ExtractionFailurePolicy.CONTINUE_WITH_PARTIAL_RESULT,
      fields = listOf(
        field("title", ExtractionDataType.STRING, "#title", isRequired = true),
        field("qty", ExtractionDataType.NUMBER, "#qty", isRequired = false),
      ),
    )

    val run = engine.executeExtraction(def, port, "p1", "tab1")
    assertEquals(ExtractionRunStatus.PARTIALLY_COMPLETED, run.status)
    assertTrue(run.isPartialResult)
    assertTrue(run.fieldErrors.any { it.fieldName == "qty" && it.code == ExtractionErrorCode.TYPE_CONVERSION_FAILED })
    assertTrue(run.structuredDataJson.contains("\"title\":\"Widget\""))
  }

  @Test
  fun `ambiguous selector in single mode is reported transparently as SELECTOR_AMBIGUOUS`() = runBlocking {
    val port = FakeInspectionPort()
    port.responder = { _ ->
      """
      {
        "ok": true,
        "mode": "SINGLE",
        "pageUrl": "https://shop.example.com/item",
        "fields": [
          {"fieldName":"price","matched":true,"matchCount":4,"ambiguous":true,"visible":true,"selectorUsed":".price","rawValue":"$10"}
        ]
      }
      """.trimIndent()
    }
    val (engine, _) = createEngine(port)
    val def = ExtractionDefinition(
      id = "def_ambig",
      name = "Ambiguous Check",
      fields = listOf(field("price", ExtractionDataType.STRING, ".price", isRequired = false)),
    )

    val run = engine.executeExtraction(def, port, "p1", "tab1")
    assertEquals(ExtractionRunStatus.FAILED, run.status)
    assertTrue(run.fieldErrors.any { it.code == ExtractionErrorCode.SELECTOR_AMBIGUOUS && it.matchCount == 4 })
  }

  @Test
  fun `blocks sensitive fields attributes HTML metadata keys and CAPTCHA pages`() = runBlocking {
    val port = FakeInspectionPort()
    val (engine, _) = createEngine(port)

    // 1. Sensitive field selector (password) blocked before JS runs
    var scriptCalled = false
    port.responder = {
      scriptCalled = true
      """{"ok":true}"""
    }
    val pwdDef = ExtractionDefinition(
      id = "def_pwd",
      name = "Password Grab",
      fields = listOf(field("user_pass", ExtractionDataType.STRING, "input[type='password']", ExtractionMethod.INPUT_VALUE)),
    )
    val pwdRun = engine.executeExtraction(pwdDef, port, "p1", "tab1")
    assertEquals(ExtractionRunStatus.FAILED, pwdRun.status)
    assertFalse("Sensitive schema should fail before evaluating JS", scriptCalled)
    assertTrue(pwdRun.fieldErrors.any { it.code == ExtractionErrorCode.SENSITIVE_DATA_BLOCKED })

    // 2. Disallowed attribute innerHTML blocked
    val innerHtmlDef = ExtractionDefinition(
      id = "def_html",
      name = "Raw HTML",
      fields = listOf(
        ExtractionFieldDefinition(
          id = "f_html",
          fieldName = "raw_html",
          extractionMethod = ExtractionMethod.ATTRIBUTE,
          attributeOrPropertyName = "innerHTML",
          targetSelector = SerializedSelector("CSS", "#main"),
        )
      ),
    )
    val htmlRun = engine.executeExtraction(innerHtmlDef, port, "p1", "tab1")
    assertEquals(ExtractionRunStatus.FAILED, htmlRun.status)
    assertTrue(htmlRun.fieldErrors.any { it.code == ExtractionErrorCode.DISALLOWED_ATTRIBUTE_OR_PROPERTY })

    // 3. Disallowed HTML_METADATA key blocked while allowlisted ApprovedHtmlMetadataKey succeeds
    val badMetaDef = ExtractionDefinition(
      id = "def_bad_meta",
      name = "Cookie Meta",
      fields = listOf(
        ExtractionFieldDefinition(
          id = "f_meta",
          fieldName = "cookies",
          extractionMethod = ExtractionMethod.HTML_METADATA,
          attributeOrPropertyName = "document_cookie",
        )
      ),
    )
    val badMetaRun = engine.executeExtraction(badMetaDef, port, "p1", "tab1")
    assertEquals(ExtractionRunStatus.FAILED, badMetaRun.status)
    assertNotNull(ApprovedHtmlMetadataKey.fromKey("og:title"))

    // 4. CAPTCHA / anti-bot interstitial stops immediately
    port.responder = { _ ->
      """{"ok":false,"captchaDetected":true,"error":"CAPTCHA detected","pageUrl":"https://shop.example.com"}"""
    }
    val cleanDef = ExtractionDefinition(
      id = "def_clean",
      name = "Normal",
      fields = listOf(field("heading", ExtractionDataType.STRING, "h1")),
    )
    val captchaRun = engine.executeExtraction(cleanDef, port, "p1", "tab1")
    assertEquals(ExtractionRunStatus.FAILED, captchaRun.status)
    assertTrue(captchaRun.fieldErrors.any { it.code == ExtractionErrorCode.CAPTCHA_OR_ANTIBOT_DETECTED })
  }

  @Test
  fun `enforces domain profile mismatch and previewField and cancellation`() = runBlocking {
    val port = FakeInspectionPort(profileId = "p1", tabId = "tab1", currentUrl = "https://other.example.org/home")
    val (engine, coordinator) = createEngine(port)

    val domainRestricted = ExtractionDefinition(
      id = "def_domain",
      name = "Domain Check",
      profileId = "p1",
      targetDomain = "shop.example.com",
      fields = listOf(field("title", ExtractionDataType.STRING, "h1")),
    )
    val mismatchRun = engine.executeExtraction(domainRestricted, port, "p1", "tab1")
    assertEquals(ExtractionRunStatus.FAILED, mismatchRun.status)
    assertEquals(ExtractionErrorCode.URL_OR_DOMAIN_MISMATCH, mismatchRun.fieldErrors.first().code)

    // Preview field works cleanly
    port.currentUrl = "https://shop.example.com/item"
    port.responder = { _ ->
      """
      {
        "ok": true,
        "mode": "SINGLE",
        "pageUrl": "https://shop.example.com/item",
        "fields": [{"fieldName":"price","matched":true,"matchCount":1,"ambiguous":false,"visible":true,"selectorUsed":".price","rawValue":"$49.00"}]
      }
      """.trimIndent()
    }
    val preview = engine.previewField(field("price", ExtractionDataType.NUMBER, ".price", stripCurrency = true), port, "p1", "tab1")
    assertTrue(preview.matched)
    assertEquals(49.0, preview.normalizedValue?.toDoubleOrNull() ?: 0.0, 0.001)

    // Cancellation mid-extraction propagates CancellationException cleanly
    port.delayMillis = 1_500L
    val job = async {
      coordinator.runManualExtraction(
        definition = domainRestricted,
        profileId = "p1",
        tabId = "tab1",
      )
    }
    delay(40L)
    coordinator.cancelActiveExtraction()
    var cancelled = false
    try {
      job.await()
    } catch (_: CancellationException) {
      cancelled = true
    }
    assertTrue(cancelled)
    assertFalse(coordinator.sessionState.value.isRunning)
  }

  private fun field(
    name: String,
    type: ExtractionDataType,
    css: String,
    method: ExtractionMethod = ExtractionMethod.TEXT_CONTENT,
    isRequired: Boolean = false,
    stripCurrency: Boolean = false,
    validation: FieldValidationRules = FieldValidationRules(),
  ) = ExtractionFieldDefinition(
    id = "f_$name",
    fieldName = name,
    dataType = type,
    extractionMethod = method,
    targetSelector = SerializedSelector("CSS", css),
    isRequired = isRequired,
    normalizationRules = TextNormalizationRules(stripCurrencySymbols = stripCurrency),
    validationRules = validation,
  )

  private class FakeInspectionPort(
    override val profileId: String = "p1",
    override val tabId: String = "tab1",
    override var currentUrl: String = "https://shop.example.com/item",
  ) : InspectionWebViewPort {
    override var navigationGeneration: Long = 1L
    override var isDestroyed: Boolean = false
    override val isJavaScriptEnabled: Boolean = true
    var delayMillis: Long = 0L
    var responder: (String) -> String? = { """{"ok":true}""" }

    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      if (delayMillis > 0L) {
        Thread {
          Thread.sleep(delayMillis)
          onResult(responder(script))
        }.start()
      } else {
        onResult(responder(script))
      }
    }
  }
}
