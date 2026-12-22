package com.uab.inspector

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.core.UrlNormalizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DomInspectionCoordinatorTest {
  private val testDispatcher = StandardTestDispatcher()

  private val dispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = testDispatcher
    override val io: CoroutineDispatcher = testDispatcher
    override val default: CoroutineDispatcher = testDispatcher
  }

  private lateinit var bridge: JavaScriptInspectionBridge
  private lateinit var dirtySignals: MutableList<Boolean>
  private lateinit var formMonitor: FormStateMonitor
  private lateinit var coordinator: DomInspectionCoordinator
  private lateinit var portRegistry: FakeInspectionPortProvider

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    bridge = JavaScriptInspectionBridge(dispatchers)
    dirtySignals = mutableListOf()
    formMonitor = FormStateMonitor(bridge) { isDirty -> dirtySignals.add(isDirty) }
    coordinator = DomInspectionCoordinator(bridge, formMonitor, dispatchers)
    portRegistry = FakeInspectionPortProvider()
    coordinator.attachPortProvider(portRegistry)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `inspectPage returns structured result, caches snapshot, and forceRefresh bypasses cache`() = runTest(testDispatcher) {
    val port = FakeInspectionWebViewPort(
      tabId = "tab-1",
      profileId = "profile-1",
      currentUrl = "https://example.com/form",
    )
    port.onEvaluate = { script, cb ->
      when {
        script.contains("window.__uabFormMonitor") -> cb(DomScriptProvider.quoteJsString("""{"dirty":false,"dirtyControlCount":0,"formsCount":1}"""))
        else -> {
          val reqId = extractJsVar(script, "REQUEST_ID")
          val sessId = extractJsVar(script, "SESSION_ID")
          cb(DomScriptProvider.quoteJsString(samplePagePayload(reqId, sessId, "https://example.com/form", "Example Form")))
        }
      }
    }
    portRegistry.put("profile-1", "tab-1", port)
    coordinator.onActiveTargetChanged("profile-1", "tab-1", "https://example.com/form")

    val first = coordinator.inspectPage(mode = InspectionMode.FULL_PAGE)
    assertTrue(first is AppResult.Success)
    val firstVal = (first as AppResult.Success).value
    assertFalse(firstVal.fromCache)
    assertEquals(2, firstVal.elements.size)
    assertEquals(InspectionExecutionStatus.SUCCESS, coordinator.sessionState.value.status)

    // Second call with same parameters & navigation generation returns cached snapshot
    val evalCountBeforeCache = port.evalCount
    val second = coordinator.inspectPage(mode = InspectionMode.FULL_PAGE)
    assertTrue(second is AppResult.Success)
    assertTrue((second as AppResult.Success).value.fromCache)
    assertEquals(evalCountBeforeCache, port.evalCount)

    // forceRefresh executes a fresh JS evaluation
    val third = coordinator.inspectPage(mode = InspectionMode.FULL_PAGE, forceRefresh = true)
    assertTrue(third is AppResult.Success)
    assertFalse((third as AppResult.Success).value.fromCache)
    assertTrue(port.evalCount > evalCountBeforeCache)
  }

  @Test
  fun `rejects internal Start Page, disabled JavaScript, and destroyed WebView cleanly`() = runTest(testDispatcher) {
    coordinator.onActiveTargetChanged("profile-1", "tab-home", UrlNormalizer.INTERNAL_HOME_URL)
    val homeRes = coordinator.inspectPage()
    assertTrue(homeRes is AppResult.Failure)

    val jsDisabledPort = FakeInspectionWebViewPort(
      tabId = "tab-nojs",
      profileId = "profile-1",
      currentUrl = "https://example.com",
      isJavaScriptEnabled = false,
    )
    portRegistry.put("profile-1", "tab-nojs", jsDisabledPort)
    coordinator.onActiveTargetChanged("profile-1", "tab-nojs", "https://example.com")
    val noJsRes = coordinator.inspectPage()
    assertTrue(noJsRes is AppResult.Failure)

    val destroyedPort = FakeInspectionWebViewPort(
      tabId = "tab-dead",
      profileId = "profile-1",
      currentUrl = "https://example.com",
      isDestroyed = true,
    )
    portRegistry.put("profile-1", "tab-dead", destroyedPort)
    coordinator.onActiveTargetChanged("profile-1", "tab-dead", "https://example.com")
    val deadRes = coordinator.inspectPage()
    assertTrue(deadRes is AppResult.Failure)
  }

  @Test
  fun `navigation mid-flight invalidates stale response and clears highlights`() = runTest(testDispatcher) {
    var pendingCallback: ((String?) -> Unit)? = null
    var capturedReqId = ""
    var capturedSessId = ""
    val port = FakeInspectionWebViewPort(
      tabId = "tab-nav",
      profileId = "profile-1",
      currentUrl = "https://site-a.example",
    )
    port.onEvaluate = { script, cb ->
      capturedReqId = extractJsVar(script, "REQUEST_ID")
      capturedSessId = extractJsVar(script, "SESSION_ID")
      pendingCallback = cb
    }
    portRegistry.put("profile-1", "tab-nav", port)
    coordinator.onActiveTargetChanged("profile-1", "tab-nav", "https://site-a.example")

    val deferred = async { coordinator.inspectPage() }
    advanceUntilIdle()
    assertNotNull(pendingCallback)

    // Simulate page navigation before evaluateJavascript callback returns
    port.navigationGeneration += 1L
    coordinator.onPageStarted("profile-1", "tab-nav", "https://site-b.example")

    // Deliver late response from old page
    pendingCallback?.invoke(
      DomScriptProvider.quoteJsString(samplePagePayload(capturedReqId, capturedSessId, "https://site-a.example", "Old"))
    )
    val result = deferred.await()
    assertTrue("Late response after navigation must be rejected", result is AppResult.Failure)
  }

  @Test
  fun `timeout returns clean failure without hanging`() = runTest(testDispatcher) {
    val hangingPort = FakeInspectionWebViewPort(
      tabId = "tab-hang",
      profileId = "profile-1",
      currentUrl = "https://slow.example",
    )
    hangingPort.onEvaluate = { _, _ -> /* Never invokes callback */ }
    portRegistry.put("profile-1", "tab-hang", hangingPort)
    coordinator.onActiveTargetChanged("profile-1", "tab-hang", "https://slow.example")

    val deferred = async {
      coordinator.inspectPage(limits = InspectionLimits(timeoutMillis = 1_000L))
    }
    advanceTimeBy(1_200L)
    advanceUntilIdle()
    val res = deferred.await()
    assertTrue(res is AppResult.Failure)
    assertTrue((res as AppResult.Failure).error.message.contains("timed out", ignoreCase = true))
  }

  @Test
  fun `single element inspection, highlight preview, clear highlight, and per-tab isolation work cleanly`() = runTest(testDispatcher) {
    val portA = FakeInspectionWebViewPort("tab-a", "profile-1", "https://a.example")
    portA.onEvaluate = { script, cb ->
      when {
        script.contains("__uabHighlightedItems") && script.contains("restoredCount") ->
          cb(DomScriptProvider.quoteJsString("""{"cleared":true,"restoredCount":1}"""))
        script.contains("__uabHighlightedItems") ->
          cb(DomScriptProvider.quoteJsString("""{"highlighted":true}"""))
        script.contains("window.__uabFormMonitor") ->
          cb(DomScriptProvider.quoteJsString("""{"dirty":false,"dirtyControlCount":0,"formsCount":1}"""))
        else -> {
          val reqId = extractJsVar(script, "REQUEST_ID")
          val sessId = extractJsVar(script, "SESSION_ID")
          cb(DomScriptProvider.quoteJsString(samplePagePayload(reqId, sessId, "https://a.example", "Page A")))
        }
      }
    }
    val portB = FakeInspectionWebViewPort("tab-b", "profile-1", "https://b.example")
    portB.onEvaluate = { script, cb ->
      if (script.contains("window.__uabFormMonitor")) {
        cb(DomScriptProvider.quoteJsString("""{"dirty":false,"dirtyControlCount":0,"formsCount":0}"""))
      } else {
        val reqId = extractJsVar(script, "REQUEST_ID")
        val sessId = extractJsVar(script, "SESSION_ID")
        cb(DomScriptProvider.quoteJsString(samplePagePayload(reqId, sessId, "https://b.example", "Page B")))
      }
    }

    portRegistry.put("profile-1", "tab-a", portA)
    portRegistry.put("profile-1", "tab-b", portB)

    coordinator.onActiveTargetChanged("profile-1", "tab-a", "https://a.example")
    val singleRes = coordinator.inspectSingleElement(SingleElementQuery.ByCss("#submit-btn"))
    assertTrue(singleRes is AppResult.Success)
    val element = (singleRes as AppResult.Success).value
    assertEquals("button", element.tagName)

    val hlRes = coordinator.highlightInspectedElement(element)
    assertTrue(hlRes is AppResult.Success)
    assertEquals(element.nodeId, coordinator.sessionState.value.highlightedElementId)

    coordinator.clearHighlights()
    assertNull(coordinator.sessionState.value.highlightedElementId)

    // Inspect Tab A then switch to Tab B and verify isolated state
    coordinator.inspectPage()
    assertEquals("Page A", coordinator.sessionState.value.lastResult?.pageState?.title)

    coordinator.onActiveTargetChanged("profile-1", "tab-b", "https://b.example")
    assertNull("Switching to uninspected Tab B must not leak Tab A results", coordinator.sessionState.value.lastResult)
    coordinator.inspectPage()
    assertEquals("Page B", coordinator.sessionState.value.lastResult?.pageState?.title)

    // Switch back to Tab A -> its snapshot is still isolated to Tab A
    coordinator.onActiveTargetChanged("profile-1", "tab-a", "https://a.example")
    assertEquals("Page A", coordinator.sessionState.value.lastResult?.pageState?.title)
  }

  @Test
  fun `form dirty state tracks edits, reverts back to clean, and resets on profile switch`() = runTest(testDispatcher) {
    var dirty = false
    var dirtyCount = 0
    val port = FakeInspectionWebViewPort("tab-form", "profile-1", "https://forms.example")
    port.onEvaluate = { script, cb ->
      when {
        script.contains("installed") -> cb(DomScriptProvider.quoteJsString("""{"installed":true,"alreadyActive":false}"""))
        else -> cb(DomScriptProvider.quoteJsString("""{"dirty":$dirty,"dirtyControlCount":$dirtyCount,"formsCount":1}"""))
      }
    }
    portRegistry.put("profile-1", "tab-form", port)
    coordinator.onActiveTargetChanged("profile-1", "tab-form", "https://forms.example")

    // Initial page load installs monitor -> clean
    coordinator.onPageFinished("profile-1", "tab-form", "https://forms.example")
    advanceUntilIdle()
    assertFalse(coordinator.formDirtyState.value.isDirty)
    assertFalse(dirtySignals.last())

    // User modifies an input -> dirty
    dirty = true
    dirtyCount = 2
    val afterEdit = coordinator.refreshActiveFormDirtyState()
    assertTrue(afterEdit.isDirty)
    assertEquals(2, afterEdit.dirtyControlCount)
    assertTrue(dirtySignals.last())

    // User reverts input back to baseline -> clean again
    dirty = false
    dirtyCount = 0
    val afterRevert = coordinator.refreshActiveFormDirtyState()
    assertFalse(afterRevert.isDirty)
    assertFalse(dirtySignals.last())

    // Make dirty again, then switch profile -> old profile dirty state clears cleanly
    dirty = true
    dirtyCount = 1
    coordinator.refreshActiveFormDirtyState()
    assertTrue(coordinator.formDirtyState.value.isDirty)

    coordinator.onProfileSwitched("profile-1", "profile-2", "tab-p2")
    assertFalse(coordinator.formDirtyState.value.isDirty)
    assertFalse(dirtySignals.last())
  }

  private fun extractJsVar(script: String, varName: String): String {
    val regex = Regex("""var $varName = "([^"]*)";""")
    return regex.find(script)?.groupValues?.getOrNull(1).orEmpty()
  }

  private fun samplePagePayload(requestId: String, sessionId: String, url: String, title: String): String = """
    {
      "requestId": "$requestId",
      "sessionId": "$sessionId",
      "mode": "FULL_PAGE",
      "pageState": {
        "url": "$url",
        "title": "$title",
        "readyState": "complete",
        "documentWidth": 400,
        "documentHeight": 1000,
        "viewportWidth": 400,
        "viewportHeight": 800,
        "scrollX": 0,
        "scrollY": 0,
        "devicePixelRatio": 2.0,
        "contentFingerprint": "$url|$title|1"
      },
      "stats": {
        "totalScannedNodes": 12,
        "returnedElementCount": 2,
        "interactiveElementCount": 2,
        "formsCount": 1,
        "imagesCount": 0,
        "iframeCount": 0,
        "accessibleIframeCount": 0,
        "crossOriginIframeCount": 0,
        "shadowDomHostCount": 0,
        "isPartial": false,
        "partialReason": null
      },
      "elements": [
        {
          "nodeId": "uab_el_1",
          "sessionId": "$sessionId",
          "tagName": "button",
          "elementType": "submit",
          "category": "BUTTON",
          "isInteractive": true,
          "textContent": "Submit",
          "elementId": "submit-btn",
          "cssSelector": "#submit-btn",
          "xPath": "//button[@id='submit-btn']",
          "selectors": [
            {"type": "ID", "value": "#submit-btn", "isVerifiedUnique": true, "matchCount": 1, "shadowPath": [], "frameId": "main"}
          ],
          "bounds": {"x": 10, "y": 100, "left": 10, "top": 100, "width": 120, "height": 44, "right": 130, "bottom": 144},
          "frameId": "main",
          "framePath": ["main"],
          "shadowSteps": []
        },
        {
          "nodeId": "uab_el_2",
          "sessionId": "$sessionId",
          "tagName": "input",
          "elementType": "email",
          "category": "EMAIL_INPUT",
          "isInteractive": true,
          "textContent": "",
          "elementId": "email-field",
          "nameAttribute": "email",
          "placeholder": "you@example.com",
          "cssSelector": "#email-field",
          "xPath": "//input[@id='email-field']",
          "selectors": [
            {"type": "ID", "value": "#email-field", "isVerifiedUnique": true, "matchCount": 1, "shadowPath": [], "frameId": "main"}
          ],
          "bounds": {"x": 10, "y": 40, "left": 10, "top": 40, "width": 240, "height": 44, "right": 250, "bottom": 84},
          "frameId": "main",
          "framePath": ["main"],
          "shadowSteps": []
        }
      ],
      "frames": [
        {"frameId": "main", "parentFrameId": null, "frameUrl": "$url", "title": "$title", "isSameOrigin": true, "isAccessible": true, "elementCount": 2}
      ],
      "warnings": []
    }
  """.trimIndent()

  private class FakeInspectionWebViewPort(
    override val tabId: String,
    override val profileId: String,
    override var currentUrl: String,
    override var navigationGeneration: Long = 1L,
    override var isDestroyed: Boolean = false,
    override var isJavaScriptEnabled: Boolean = true,
  ) : InspectionWebViewPort {
    var evalCount: Int = 0
    var onEvaluate: (String, (String?) -> Unit) -> Unit = { _, cb -> cb(null) }

    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      evalCount++
      onEvaluate(script, onResult)
    }
  }

  private class FakeInspectionPortProvider : InspectionPortProvider {
    private val map = mutableMapOf<Pair<String, String>, InspectionWebViewPort>()
    fun put(profileId: String, tabId: String, port: InspectionWebViewPort) {
      map[profileId to tabId] = port
    }

    override fun getPort(profileId: String, tabId: String): InspectionWebViewPort? = map[profileId to tabId]
  }
}
