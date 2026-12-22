package com.example

import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.uab.automation.AutomationExecutionConfig
import com.uab.automation.AutomationExecutionStatus
import com.uab.automation.AutomationPortProvider
import com.uab.automation.AutomationWebViewPort
import com.uab.browser.AndroidWebViewAutomationPort
import com.uab.core.AppResult
import com.uab.extraction.CollectionExtractionConfig
import com.uab.extraction.ExtractionDataType
import com.uab.extraction.ExtractionDefinition
import com.uab.extraction.ExtractionFieldDefinition
import com.uab.extraction.ExtractionMethod
import com.uab.extraction.ExtractionRunStatus
import com.uab.extraction.TextNormalizationRules
import com.uab.inspector.InspectionWebViewPort
import com.uab.inspector.SelectorType
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecordingDraft
import com.uab.recorder.RecordingSessionStatus
import com.uab.recorder.SerializedSelector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android instrumentation test verifying real Android WebView single-object extraction,
 * bounded collection extraction, and feeding extracted variables into subsequent input steps.
 * Note: Compiled via :app:compileDebugAndroidTestKotlin; executes on physical device or emulator.
 */
@RunWith(AndroidJUnit4::class)
class WebViewExtractionInstrumentedTest {

  private val htmlFixture = """
    <!DOCTYPE html>
    <html>
      <head><title>Catalog Fixture</title></head>
      <body>
        <h1 id="featured-name">Mechanical Keyboard</h1>
        <span id="featured-price">$149.50</span>
        <ul id="catalog-list">
          <li class="card"><span class="item-name">Mouse</span><span class="item-price">$39.00</span></li>
          <li class="card"><span class="item-name">Stand</span><span class="item-price">$24.50</span></li>
        </ul>
        <input id="summary-input" type="text" placeholder="Summary" />
      </body>
    </html>
  """.trimIndent()

  @SuppressLint("SetJavaScriptEnabled")
  @Test
  fun extractsSingleAndCollectionAndFeedsVariableIntoSubsequentInputOnRealWebView() = runBlocking {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val app = instrumentation.targetContext.applicationContext as UabApplication
    val container = app.appContainer

    container.profileManager.initialize()
    val activeProfileId = container.profileManager.getActiveProfile()!!.id
    val expectedTabId = "ext_inst_tab_1"
    val pageLoaded = CompletableDeferred<Unit>()
    lateinit var webView: WebView

    instrumentation.runOnMainSync {
      webView = WebView(instrumentation.targetContext).apply {
        settings.javaScriptEnabled = true
        layout(0, 0, 1080, 1920)
        webViewClient = object : WebViewClient() {
          override fun onPageFinished(view: WebView?, url: String?) {
            if (!pageLoaded.isCompleted) pageLoaded.complete(Unit)
          }
        }
        loadDataWithBaseURL("https://uab.test.local/catalog", htmlFixture, "text/html", "UTF-8", null)
      }
    }

    withTimeout(10_000L) { pageLoaded.await() }

    val inspectionDelegate = object : InspectionWebViewPort {
      override val profileId: String = activeProfileId
      override val tabId: String = expectedTabId
      override val currentUrl: String = "https://uab.test.local/catalog"
      override val navigationGeneration: Long = 1L
      override val isDestroyed: Boolean = false
      override val isJavaScriptEnabled: Boolean = true
      override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
        webView.post { webView.evaluateJavascript(script) { onResult(it) } }
      }
    }

    val singleDef = ExtractionDefinition(
      id = "inst_def_single",
      name = "Featured Item",
      outputVariableName = "featured",
      fields = listOf(
        ExtractionFieldDefinition(
          id = "f_name",
          fieldName = "title",
          dataType = ExtractionDataType.STRING,
          extractionMethod = ExtractionMethod.TEXT_CONTENT,
          targetSelector = SerializedSelector(SelectorType.ID.name, "#featured-name"),
          isRequired = true,
        ),
        ExtractionFieldDefinition(
          id = "f_price",
          fieldName = "price",
          dataType = ExtractionDataType.NUMBER,
          extractionMethod = ExtractionMethod.TEXT_CONTENT,
          targetSelector = SerializedSelector(SelectorType.ID.name, "#featured-price"),
          normalizationRules = TextNormalizationRules(stripCurrencySymbols = true),
          isRequired = true,
        ),
      ),
    )
    assertTrue(container.extractionRepository.saveDefinition(singleDef) is AppResult.Success)

    val singleRun = container.dataExtractionEngine.executeExtraction(
      definition = singleDef,
      port = inspectionDelegate,
      profileId = activeProfileId,
      tabId = expectedTabId,
    )
    assertEquals(ExtractionRunStatus.COMPLETED, singleRun.status)
    assertTrue(singleRun.structuredDataJson.contains("Mechanical Keyboard"))
    assertTrue(singleRun.structuredDataJson.contains("149.5"))

    val collectionDef = ExtractionDefinition(
      id = "inst_def_col",
      name = "Catalog Cards",
      isCollection = true,
      collectionConfig = CollectionExtractionConfig(
        itemContainerSelector = SerializedSelector(SelectorType.CSS.name, "#catalog-list .card"),
        maxRecords = 5,
      ),
      fields = listOf(
        ExtractionFieldDefinition(
          id = "c_name",
          fieldName = "name",
          dataType = ExtractionDataType.STRING,
          extractionMethod = ExtractionMethod.TEXT_CONTENT,
          targetSelector = SerializedSelector(SelectorType.CSS.name, ".item-name"),
          isRequired = true,
        ),
      ),
    )
    val colRun = container.dataExtractionEngine.executeExtraction(
      definition = collectionDef,
      port = inspectionDelegate,
      profileId = activeProfileId,
      tabId = expectedTabId,
    )
    assertEquals(ExtractionRunStatus.COMPLETED, colRun.status)
    assertEquals(2, colRun.recordCount)

    // Execute automation extracting `featured` -> writing {{featured.title}} into #summary-input
    val automationPort = AndroidWebViewAutomationPort(
      webView = webView,
      delegate = inspectionDelegate,
      webViewInstanceId = "wv_ext_${System.identityHashCode(webView)}",
      loadingProvider = { false },
    )
    val portProvider = object : AutomationPortProvider {
      override fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort? =
        if (profileId == activeProfileId && tabId == expectedTabId) automationPort else null
    }

    val now = System.currentTimeMillis()
    val draftId = "inst_ext_rec_$now"
    val draft = RecordingDraft(
      id = draftId,
      name = "Extract & Fill Fixture",
      profileId = activeProfileId,
      sourceTabId = expectedTabId,
      startUrl = "https://uab.test.local/catalog",
      startTimestampMillis = now,
      endTimestampMillis = now,
      status = RecordingSessionStatus.COMPLETED,
      actionCount = 2,
      createdAtMillis = now,
      updatedAtMillis = now,
      actions = listOf(
        RecordedActionRecord(
          id = "ext_a1",
          recordingId = draftId,
          sequenceNumber = 1,
          actionType = RecordedActionType.EXTRACT_DATA,
          description = "Extract Featured Item",
          payload = RecordedActionPayload(
            pageUrl = "https://uab.test.local/catalog",
            extractionDefinitionId = singleDef.id,
            extractionOutputVariable = "featured",
          ),
          target = RecordedTargetMetadata(tagName = "body", elementCategory = "OTHER"),
          timestampMillis = now,
        ),
        RecordedActionRecord(
          id = "ext_a2",
          recordingId = draftId,
          sequenceNumber = 2,
          actionType = RecordedActionType.TEXT_CHANGE,
          description = "Fill Summary",
          payload = RecordedActionPayload(
            pageUrl = "https://uab.test.local/catalog",
            inputText = "{{featured.title}}",
          ),
          target = RecordedTargetMetadata(
            tagName = "input",
            elementCategory = "TEXT_INPUT",
            accessibleName = "Summary",
            primarySelector = SerializedSelector(SelectorType.ID.name, "#summary-input", 0.95f),
          ),
          timestampMillis = now,
        ),
      ),
    )

    assertTrue(container.recordedActionRepository.saveRecordingDraft(draft) is AppResult.Success)
    container.automationExecutionCoordinator.attachPortProvider(portProvider)
    container.automationExecutionCoordinator.onActiveTargetChanged(activeProfileId, expectedTabId, "https://uab.test.local/catalog")

    val start = container.automationExecutionCoordinator.startRecordingExecution(
      recordingId = draft.id,
      profileId = activeProfileId,
      tabId = expectedTabId,
      config = AutomationExecutionConfig(preferNativeTapForClicks = false),
    )
    assertTrue(start is AppResult.Success)
    val execId = (start as AppResult.Success).value

    val terminal = withTimeout(15_000L) {
      container.automationExecutionCoordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.COMPLETED, terminal.status)
    assertEquals(2, terminal.successfulActionCount)
    assertFalse(container.variableManager.variableExists("featured", executionId = execId, profileId = activeProfileId))

    container.automationExecutionCoordinator.detachPortProvider(portProvider)
    instrumentation.runOnMainSync { webView.destroy() }
  }
}
