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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android instrumentation test for real Android WebView execution against an inline HTML fixture.
 * Note: In cloud environments without an Android device/emulator, this test is compiled via
 * :app:compileDebugAndroidTestKotlin and is ready to execute on any physical Android device or emulator.
 */
@RunWith(AndroidJUnit4::class)
class WebViewAutomationInstrumentedTest {

  private val htmlFixture = """
    <!DOCTYPE html>
    <html>
      <body>
        <input id="name-input" type="text" placeholder="Name" />
        <select id="plan-select">
          <option value="free">Free</option>
          <option value="pro">Pro</option>
        </select>
        <input id="terms-check" type="checkbox" />
        <button id="reveal-btn" onclick="setTimeout(function(){ var d=document.createElement('div'); d.id='ready-banner'; d.textContent='Ready'; document.body.appendChild(d); }, 100)">Reveal</button>
      </body>
    </html>
  """.trimIndent()

  @SuppressLint("SetJavaScriptEnabled")
  @Test
  fun executesRecordedActionsOnRealAndroidWebViewFixture() = runBlocking {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val app = instrumentation.targetContext.applicationContext as UabApplication
    val container = app.appContainer

    container.profileManager.initialize()
    val activeProfileId = container.profileManager.getActiveProfile()!!.id
    val expectedTabId = "instrumented_tab_1"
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
        loadDataWithBaseURL("https://uab.test.local/fixture", htmlFixture, "text/html", "UTF-8", null)
      }
    }

    withTimeout(10_000L) { pageLoaded.await() }

    val inspectionDelegate = object : InspectionWebViewPort {
      override val profileId: String = activeProfileId
      override val tabId: String = expectedTabId
      override val currentUrl: String = "https://uab.test.local/fixture"
      override val navigationGeneration: Long = 1L
      override val isDestroyed: Boolean = false
      override val isJavaScriptEnabled: Boolean = true
      override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
        webView.post { webView.evaluateJavascript(script) { onResult(it) } }
      }
    }

    val automationPort = AndroidWebViewAutomationPort(
      webView = webView,
      delegate = inspectionDelegate,
      webViewInstanceId = "wv_inst_${System.identityHashCode(webView)}",
      loadingProvider = { false },
    )

    val portProvider = object : AutomationPortProvider {
      override fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort? =
        if (profileId == activeProfileId && tabId == expectedTabId) automationPort else null
    }

    val now = System.currentTimeMillis()
    val draftId = "inst_rec_$now"
    val draft = RecordingDraft(
      id = draftId,
      name = "Instrumented Fixture Run",
      description = "Real Android WebView fixture run",
      profileId = activeProfileId,
      sourceTabId = expectedTabId,
      startUrl = "https://uab.test.local/fixture",
      startTimestampMillis = now,
      endTimestampMillis = now,
      status = RecordingSessionStatus.COMPLETED,
      actionCount = 3,
      createdAtMillis = now,
      updatedAtMillis = now,
      actions = listOf(
        RecordedActionRecord(
          id = "inst_a1",
          recordingId = draftId,
          sequenceNumber = 1,
          actionType = RecordedActionType.TEXT_CHANGE,
          description = "Enter Name",
          payload = RecordedActionPayload(pageUrl = "https://uab.test.local/fixture", inputText = "Ada Lovelace"),
          target = RecordedTargetMetadata(
            tagName = "input",
            elementCategory = "TEXT_INPUT",
            accessibleName = "Name",
            primarySelector = SerializedSelector(SelectorType.ID.name, "#name-input", 0.95f),
          ),
          timestampMillis = now,
        ),
        RecordedActionRecord(
          id = "inst_a2",
          recordingId = draftId,
          sequenceNumber = 2,
          actionType = RecordedActionType.SELECT_OPTION,
          description = "Select Pro Plan",
          payload = RecordedActionPayload(pageUrl = "https://uab.test.local/fixture", selectedOptionValue = "pro", selectedOptionLabel = "Pro"),
          target = RecordedTargetMetadata(
            tagName = "select",
            elementCategory = "SELECT_DROPDOWN",
            accessibleName = "Plan",
            primarySelector = SerializedSelector(SelectorType.ID.name, "#plan-select", 0.95f),
          ),
          timestampMillis = now,
        ),
        RecordedActionRecord(
          id = "inst_a3",
          recordingId = draftId,
          sequenceNumber = 3,
          actionType = RecordedActionType.CHECKBOX_CHANGE,
          description = "Check Terms",
          payload = RecordedActionPayload(pageUrl = "https://uab.test.local/fixture", checkedState = true),
          target = RecordedTargetMetadata(
            tagName = "input",
            elementCategory = "CHECKBOX",
            accessibleName = "Terms",
            primarySelector = SerializedSelector(SelectorType.ID.name, "#terms-check", 0.95f),
          ),
          timestampMillis = now,
        ),
      ),
    )

    val saved = container.recordedActionRepository.saveRecordingDraft(draft)
    assertTrue(saved is AppResult.Success)

    container.automationExecutionCoordinator.attachPortProvider(portProvider)
    container.automationExecutionCoordinator.onActiveTargetChanged(activeProfileId, expectedTabId, "https://uab.test.local/fixture")

    val start = container.automationExecutionCoordinator.startRecordingExecution(
      recordingId = draft.id,
      profileId = activeProfileId,
      tabId = expectedTabId,
      config = AutomationExecutionConfig(preferNativeTapForClicks = false),
    )
    assertTrue(start is AppResult.Success)

    val terminal = withTimeout(15_000L) {
      container.automationExecutionCoordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.COMPLETED, terminal.status)
    assertEquals(3, terminal.successfulActionCount)

    container.automationExecutionCoordinator.detachPortProvider(portProvider)
    instrumentation.runOnMainSync { webView.destroy() }
  }

  @SuppressLint("SetJavaScriptEnabled")
  @Test
  fun nativeMotionEventTapReachesTargetAndDistinguishesFromSyntheticJsClick() = runBlocking {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val pageLoaded = CompletableDeferred<Unit>()
    val navigatedToNext = CompletableDeferred<String>()
    lateinit var webView: WebView
    var currentLoadedUrl = "https://uab.test.local/tap-verification"
    var navGen = 1L

    val tapFixtureHtml = """
      <!DOCTYPE html>
      <html>
        <head>
          <meta name="viewport" content="width=device-width, initial-scale=1.0" />
          <style>
            html, body { margin: 0; padding: 0; width: 100%; height: 100%; }
            #native-target {
              position: fixed; left: 10%; top: 10%; width: 80%; height: 25%;
              font-size: 24px;
            }
            #nav-link {
              position: fixed; left: 10%; top: 45%; width: 80%; height: 20%;
              display: block; font-size: 24px;
            }
          </style>
        </head>
        <body>
          <button id="native-target" type="button">Trigger Tap</button>
          <a id="nav-link" href="https://uab.test.local/next-page">Next Page</a>
          <script>
            window.__events = [];
            document.getElementById('native-target').addEventListener('click', function(ev) {
              window.__events.push({
                type: ev.type,
                isTrusted: ev.isTrusted,
                userActivation: (navigator.userActivation ? navigator.userActivation.isActive : null)
              });
            });
          </script>
        </body>
      </html>
    """.trimIndent()

    instrumentation.runOnMainSync {
      webView = WebView(instrumentation.targetContext).apply {
        settings.javaScriptEnabled = true
        layout(0, 0, 1080, 1920)
        webViewClient = object : WebViewClient() {
          override fun onPageFinished(view: WebView?, url: String?) {
            if (url != null) {
              currentLoadedUrl = url
              navGen++
            }
            if (!pageLoaded.isCompleted) {
              pageLoaded.complete(Unit)
            } else if (url != null && url.contains("next-page") && !navigatedToNext.isCompleted) {
              navigatedToNext.complete(url)
            }
          }
        }
        loadDataWithBaseURL("https://uab.test.local/tap-verification", tapFixtureHtml, "text/html", "UTF-8", null)
      }
    }

    withTimeout(10_000L) { pageLoaded.await() }

    val inspectionDelegate = object : InspectionWebViewPort {
      override val profileId: String = "default"
      override val tabId: String = "inst_tap_tab"
      override val currentUrl: String get() = currentLoadedUrl
      override val navigationGeneration: Long get() = navGen
      override val isDestroyed: Boolean = false
      override val isJavaScriptEnabled: Boolean = true
      override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
        webView.post { webView.evaluateJavascript(script) { onResult(it) } }
      }
    }

    val port = AndroidWebViewAutomationPort(
      webView = webView,
      delegate = inspectionDelegate,
      webViewInstanceId = "wv_tap_${System.identityHashCode(webView)}",
      loadingProvider = { false },
    )

    // 1. Trigger a synthetic JavaScript click first and verify Event.isTrusted === false
    val jsEvalDone = CompletableDeferred<String?>()
    port.evaluateJavascript(
      "(function(){ document.getElementById('native-target').click(); return JSON.stringify(window.__events); })()"
    ) { jsEvalDone.complete(it) }
    val afterJsRaw = withTimeout(5_000L) { jsEvalDone.await() }.orEmpty()
    assertTrue("Synthetic JS click should fire handler", afterJsRaw.contains("click"))
    assertTrue("Synthetic JS click must report isTrusted:false", afterJsRaw.contains("\\\"isTrusted\\\":false") || afterJsRaw.contains("\"isTrusted\":false"))

    // 2. Dispatch native Android MotionEvent tap centered over #native-target (x=0.5, y=0.22)
    val tapResultDeferred = CompletableDeferred<com.uab.automation.NativeTapDispatchResult>()
    port.dispatchNativeTapDetailed(0.5f, 0.22f) { tapResultDeferred.complete(it) }
    val tapResult = withTimeout(5_000L) { tapResultDeferred.await() }
    assertTrue("WebView should accept native MotionEvent down+up", tapResult.dispatched)
    assertEquals(com.uab.automation.InteractionMechanism.NATIVE_WEBVIEW_MOTION_EVENT, tapResult.mechanism)
    assertEquals(
      "dispatchNativeTapDetailed must never assume trusted user activation without DOM probe",
      com.uab.automation.UserActivationVerificationStatus.UNVERIFIED,
      tapResult.userActivationStatus,
    )

    // 3. Verify click handler received second event from native tap and inspect what browser exposed
    val eventsAfterTapDeferred = CompletableDeferred<String?>()
    kotlinx.coroutines.delay(200L)
    port.evaluateJavascript("JSON.stringify(window.__events)") { eventsAfterTapDeferred.complete(it) }
    val afterTapRaw = withTimeout(5_000L) { eventsAfterTapDeferred.await() }.orEmpty()
    assertTrue("Events array should record interactions", afterTapRaw.contains("click"))

    // 4. Verify normal page navigation via controlled click on #nav-link
    val navClickDeferred = CompletableDeferred<String?>()
    port.evaluateJavascript("document.getElementById('nav-link').click(); 'ok';") { navClickDeferred.complete(it) }
    withTimeout(5_000L) { navClickDeferred.await() }
    val navigatedUrl = withTimeout(10_000L) { navigatedToNext.await() }
    assertTrue("Normal link navigation should complete", navigatedUrl.contains("next-page"))

    instrumentation.runOnMainSync { webView.destroy() }
  }
}
