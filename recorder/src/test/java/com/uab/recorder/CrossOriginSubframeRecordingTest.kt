package com.uab.recorder

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.inspector.InspectionWebViewPort
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.inspector.SubframeBridgePort
import com.uab.inspector.SubframeCommandResult
import com.uab.inspector.SubframeEndpointInfo
import com.uab.inspector.SubframeRecordedEventEnvelope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CrossOriginSubframeRecordingTest {

  private val testDispatcher = UnconfinedTestDispatcher()
  private val dispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = testDispatcher
    override val io: CoroutineDispatcher = testDispatcher
    override val default: CoroutineDispatcher = testDispatcher
  }

  @Test
  fun captureBridge_syncsRecordingAndMergesMainAndCrossOriginFlowToolEventsChronologically() = runTest {
    val flowOrigin = "https://mytool.scf.usercontent.goog"
    val flowFrameId = "xframe:$flowOrigin"
    val syncLog = mutableListOf<Triple<String?, Boolean, Boolean>>()
    val queuedSubframeEvents = mutableListOf(
      SubframeRecordedEventEnvelope(
        sessionId = "sess_flow",
        frameToken = "xf_1",
        frameId = flowFrameId,
        origin = flowOrigin,
        url = "$flowOrigin/tool",
        eventJson = """
          {
            "eventId": "xf_1_e1",
            "rawEventType": "click",
            "timestampMillis": 2000,
            "pageUrl": "$flowOrigin/tool",
            "pageTitle": "Flow Tool",
            "targetKey": "$flowFrameId|button|Generate",
            "target": {
              "tagName": "button",
              "elementCategory": "BUTTON",
              "accessibleName": "Generate",
              "sanitizedText": "Generate",
              "frameId": "$flowFrameId",
              "framePath": ["main", "$flowFrameId"],
              "selectors": [{ "type": "DATA_ATTRIBUTE", "value": "button[data-testid=\"gen\"]", "isVerifiedUnique": true, "matchCount": 1, "frameId": "$flowFrameId" }]
            }
          }
        """.trimIndent(),
      ),
      SubframeRecordedEventEnvelope(
        sessionId = "sess_flow",
        frameToken = "xf_1",
        frameId = flowFrameId,
        origin = flowOrigin,
        url = "$flowOrigin/tool",
        eventJson = """
          {
            "eventId": "xf_1_e2",
            "rawEventType": "text_change",
            "timestampMillis": 3000,
            "pageUrl": "$flowOrigin/tool",
            "pageTitle": "Flow Tool",
            "targetKey": "$flowFrameId|input|api_key",
            "inputValue": "sk-secret-value-should-be-redacted",
            "isSensitiveField": true,
            "target": {
              "tagName": "input",
              "elementCategory": "INPUT",
              "nameAttribute": "api_key",
              "isSensitiveField": true,
              "frameId": "$flowFrameId",
              "framePath": ["main", "$flowFrameId"],
              "selectors": [{ "type": "NAME", "value": "input[name=\"api_key\"]", "isVerifiedUnique": true, "matchCount": 1, "frameId": "$flowFrameId" }]
            }
          }
        """.trimIndent(),
      ),
    )

    val fakeSubframeBridge = object : SubframeBridgePort {
      override fun listSubframes(): List<SubframeEndpointInfo> = emptyList()
      override fun syncRecordingState(sessionId: String?, active: Boolean, paused: Boolean) {
        syncLog.add(Triple(sessionId, active, paused))
      }

      override fun drainRecordedEvents(sessionId: String): List<SubframeRecordedEventEnvelope> {
        val out = queuedSubframeEvents.filter { it.sessionId == sessionId }
        queuedSubframeEvents.removeAll(out)
        return out
      }

      override suspend fun dispatchCommand(
        commandJson: String,
        targetFrameId: String?,
        targetUrlHint: String?,
        targetFrameToken: String?,
        timeoutMillis: Long,
      ): SubframeCommandResult = SubframeCommandResult(ok = false)

      override suspend fun dispatchCommandToAll(commandJson: String, timeoutMillis: Long): List<SubframeCommandResult> = emptyList()
      override fun broadcastCommand(commandJson: String) = Unit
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
        when {
          script.contains("alreadyActive") -> onResult("""{"installed":true,"alreadyActive":false,"sessionId":"sess_flow"}""")
          script.contains(".drain(") -> onResult(
            """
            {
              "active": true,
              "paused": false,
              "events": [{
                "eventId": "main_e1",
                "rawEventType": "click",
                "timestampMillis": 1000,
                "pageUrl": "https://flow.google.com/project/p1/tool/t1",
                "pageTitle": "Google Flow",
                "targetKey": "main|button|Open",
                "target": {
                  "tagName": "button",
                  "elementCategory": "BUTTON",
                  "accessibleName": "Open",
                  "frameId": "main",
                  "framePath": ["main"],
                  "selectors": [{ "type": "CSS", "value": "button.open", "isVerifiedUnique": true, "matchCount": 1 }]
                }
              }]
            }
            """.trimIndent()
          )
          else -> onResult("""{"ok":true,"uninstalled":true}""")
        }
      }
    }

    val bridge = InteractionCaptureBridge(JavaScriptInspectionBridge(dispatchers))
    val installed = bridge.installCapture(fakePort, "default_profile", "tab_1", "sess_flow")
    assertTrue(installed is AppResult.Success)
    assertEquals(Triple("sess_flow", true, false), syncLog.last())

    val drained = bridge.drainCapturedEvents(fakePort, "default_profile", "tab_1", "sess_flow")
    assertTrue(drained is AppResult.Success)
    val events = (drained as AppResult.Success).value.events
    assertEquals(3, events.size)
    // Chronological order: main(1000) -> flow click(2000) -> flow sensitive input(3000)
    assertEquals("main", events[0].target.frameId)
    assertEquals(flowFrameId, events[1].target.frameId)
    assertEquals("Generate", events[1].target.accessibleName)
    assertEquals(flowOrigin, events[1].target.stableAttributes["uab_frame_origin"])
    // Sensitive input value inside Flow Tool iframe must remain redacted!
    assertTrue(events[2].isSensitiveField)
    assertNull(events[2].inputValue)

    bridge.uninstallCapture(fakePort, "default_profile", "tab_1")
    assertEquals(Triple(null, false, false), syncLog.last())
  }
}
