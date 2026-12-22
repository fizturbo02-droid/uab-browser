package com.uab.inspector

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CrossOriginSubframeInspectionTest {

  private val testDispatcher = UnconfinedTestDispatcher()
  private val dispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = testDispatcher
    override val io: CoroutineDispatcher = testDispatcher
    override val default: CoroutineDispatcher = testDispatcher
  }

  @Test
  fun inspectElementAtPoint_piercesTappedCrossOriginFlowToolIframe() = runTest {
    val flowOrigin = "https://tool42.scf.usercontent.goog"
    val flowFrameId = "xframe:$flowOrigin"
    val dispatchedCommands = mutableListOf<String>()

    val fakeSubframeBridge = object : SubframeBridgePort {
      override fun listSubframes(): List<SubframeEndpointInfo> = listOf(
        SubframeEndpointInfo(
          frameToken = "xf_tool42",
          frameId = flowFrameId,
          origin = flowOrigin,
          url = "$flowOrigin/index.html",
          width = 360,
          height = 640,
          lastSeenMillis = 100L,
        )
      )

      override fun syncRecordingState(sessionId: String?, active: Boolean, paused: Boolean) = Unit
      override fun drainRecordedEvents(sessionId: String): List<SubframeRecordedEventEnvelope> = emptyList()
      override suspend fun dispatchCommandToAll(commandJson: String, timeoutMillis: Long): List<SubframeCommandResult> = emptyList()
      override fun broadcastCommand(commandJson: String) = Unit

      override suspend fun dispatchCommand(
        commandJson: String,
        targetFrameId: String?,
        targetUrlHint: String?,
        targetFrameToken: String?,
        timeoutMillis: Long,
      ): SubframeCommandResult {
        dispatchedCommands.add(commandJson)
        val reqIdMatch = Regex("\"requestId\"\\s*:\\s*\"([^\"]+)\"").find(commandJson)?.groupValues?.get(1).orEmpty()
        if (commandJson.contains("\"inspect_point\"")) {
          val payload = """
            {
              "requestId": "$reqIdMatch",
              "sessionId": "sess_1",
              "mode": "SINGLE_ELEMENT",
              "pageState": {
                "url": "$flowOrigin/index.html",
                "title": "My Flow Tool",
                "readyState": "complete",
                "documentWidth": 360,
                "documentHeight": 640,
                "viewportWidth": 360,
                "viewportHeight": 640,
                "scrollX": 0,
                "scrollY": 0,
                "devicePixelRatio": 2
              },
              "elements": [{
                "nodeId": "xf_tool42_n1",
                "tagName": "button",
                "elementType": "button",
                "category": "BUTTON",
                "isInteractive": true,
                "textContent": "Run Tool",
                "accessibleName": "Run Tool",
                "cssSelector": "button[data-testid=\"run-btn\"]",
                "selectors": [{
                  "type": "DATA_ATTRIBUTE",
                  "value": "button[data-testid=\"run-btn\"]",
                  "isVerifiedUnique": true,
                  "matchCount": 1,
                  "frameId": "$flowFrameId"
                }],
                "bounds": { "x": 40, "y": 140, "width": 120, "height": 44 },
                "frameId": "$flowFrameId",
                "framePath": ["main", "$flowFrameId"]
              }],
              "frames": [{
                "frameId": "$flowFrameId",
                "parentFrameId": "main",
                "frameUrl": "$flowOrigin/index.html",
                "isSameOrigin": false,
                "isAccessible": true,
                "elementCount": 1
              }],
              "parent": { "nodeId": "xf_tool42_n2", "tagName": "div", "displayName": "<div> toolbar", "childIndex": 0 },
              "children": []
            }
          """.trimIndent()
          return SubframeCommandResult(
            ok = true,
            frameToken = "xf_tool42",
            frameId = flowFrameId,
            origin = flowOrigin,
            url = "$flowOrigin/index.html",
            payloadJson = payload,
          )
        }
        if (commandJson.contains("\"probe_selectors\"")) {
          return SubframeCommandResult(
            ok = true,
            frameToken = "xf_tool42",
            frameId = flowFrameId,
            origin = flowOrigin,
            url = "$flowOrigin/index.html",
            payloadJson = """{"results":[{"index":0,"matchCount":1,"isSyntaxValid":true,"frameAvailable":true}]}""",
          )
        }
        if (commandJson.contains("\"highlight\"")) {
          return SubframeCommandResult(
            ok = true,
            frameToken = "xf_tool42",
            frameId = flowFrameId,
            origin = flowOrigin,
            url = "$flowOrigin/index.html",
            payloadJson = """{"highlighted":true}""",
          )
        }
        return SubframeCommandResult(ok = false, error = "Unsupported command")
      }
    }

    val fakePort = object : InspectionWebViewPort {
      override val tabId: String = "tab_1"
      override val profileId: String = "default_profile"
      override val currentUrl: String = "https://flow.google.com/project/p1/tool/t1"
      override val navigationGeneration: Long = 1L
      override val isDestroyed: Boolean = false
      override val isJavaScriptEnabled: Boolean = true
      override val subframeBridge: SubframeBridgePort = fakeSubframeBridge

      override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
        if (script.contains("__uabClearHighlight") || script.contains("uab-highlight-overlay")) {
          onResult("""{"cleared":true}""")
          return
        }
        val reqId = Regex("var REQUEST_ID = \"([^\"]+)\"").find(script)?.groupValues?.get(1).orEmpty()
        // Main frame hits the cross-origin iframe and reports relative coordinates inside it.
        val iframeResponse = """
          {
            "requestId": "$reqId",
            "sessionId": "sess_1",
            "mode": "SINGLE_ELEMENT",
            "pageState": {
              "url": "https://flow.google.com/project/p1/tool/t1",
              "title": "Google Flow",
              "readyState": "complete",
              "documentWidth": 400,
              "documentHeight": 800,
              "viewportWidth": 400,
              "viewportHeight": 800,
              "scrollX": 0,
              "scrollY": 0,
              "devicePixelRatio": 2
            },
            "elements": [{
              "nodeId": "n_iframe_1",
              "tagName": "iframe",
              "elementType": "iframe",
              "category": "IFRAME",
              "isInteractive": false,
              "src": "$flowOrigin/index.html",
              "attributes": {
                "uab_xframe_src": "$flowOrigin/index.html",
                "uab_xframe_rel_x": "80",
                "uab_xframe_rel_y": "110",
                "uab_xframe_offset_x": "20",
                "uab_xframe_offset_y": "60"
              },
              "cssSelector": "iframe",
              "bounds": { "x": 20, "y": 60, "width": 360, "height": 640 },
              "frameId": "main",
              "framePath": ["main"]
            }],
            "frames": [{ "frameId": "main", "frameUrl": "https://flow.google.com/project/p1/tool/t1", "isSameOrigin": true, "isAccessible": true, "elementCount": 1 }],
            "warnings": ["Tapped cross-origin iframe cannot be inspected inside due to same-origin policy."]
          }
        """.trimIndent()
        onResult(iframeResponse)
      }
    }

    val jsBridge = JavaScriptInspectionBridge(dispatchers)
    val coordinator = DomInspectionCoordinator(
      bridge = jsBridge,
      formStateMonitor = FormStateMonitor(jsBridge),
      dispatchers = dispatchers,
    )
    coordinator.attachPortProvider(object : InspectionPortProvider {
      override fun getPort(profileId: String, tabId: String): InspectionWebViewPort = fakePort
    })
    coordinator.onActiveTargetChanged("default_profile", "tab_1", "https://flow.google.com/project/p1/tool/t1")

    val res = coordinator.inspectElementAtNormalizedPoint(0.25f, 0.21f)
    assertTrue("Expected Success but got $res", res is AppResult.Success)
    val selection = (res as AppResult.Success).value
    assertEquals("button", selection.element.tagName)
    assertEquals("Run Tool", selection.element.accessibleName)
    assertEquals(flowFrameId, selection.element.frameId)
    assertEquals("xf_tool42_n2", selection.parent?.nodeId)

    // Probe selectors inside the cross-origin frameId should route to subframe bridge.
    val probeRes = coordinator.probeSelectors(
      selectors = selection.element.selectors,
      frameId = flowFrameId,
      framePath = listOf("main", flowFrameId),
    )
    assertTrue(probeRes is AppResult.Success)
    assertEquals(1, (probeRes as AppResult.Success).value.first().matchCount)
    assertTrue(probeRes.value.first().frameAvailable)

    // Highlighting the inspected Flow Tool element routes to subframe bridge.
    val highlightRes = coordinator.highlightInspectedElement(selection.element)
    assertTrue(highlightRes is AppResult.Success)
    assertTrue(dispatchedCommands.any { it.contains("\"highlight\"") && it.contains("xf_tool42_n1") })
  }
}
