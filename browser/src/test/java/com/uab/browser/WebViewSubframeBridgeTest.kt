package com.uab.browser

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class WebViewSubframeBridgeTest {

  private class FakeReplyChannel : WebViewSubframeBridge.ReplyChannel {
    val sentMessages = mutableListOf<String>()
    override fun postMessage(payload: String): Boolean {
      sentMessages.add(payload)
      return true
    }
  }

  @Test
  fun agentScript_isCspSafeAndCrossOriginScoped() {
    val script = SubframeAgentScriptProvider.buildDocumentStartAgentScript()
    assertTrue(script.contains("window === window.top"))
    assertTrue(script.contains("window.__uabFrameBridge"))
    assertFalse("Must not use eval() under strict CSP", script.contains("eval("))
    assertFalse("Must not use new Function() under strict CSP", script.contains("new Function"))
  }

  @Test
  fun agentScript_handlesHiddenInputsViaVisibleLabelProxy() {
    val script = SubframeAgentScriptProvider.buildDocumentStartAgentScript()
    assertTrue(script.contains("function findVisibleLabelProxy(el)"))
    assertTrue(script.contains("function isInteractablyVisibleElement(el)"))
    assertTrue(script.contains("visible: isInteractablyVisibleElement(el)"))
    assertTrue(script.contains("viaLabelProxy: !!proxyEl"))
    assertTrue(script.contains("if (cType === 'file' || isVisuallyHiddenInput(ctrl))"))
    assertFalse(script.contains("if (cur.control) return cur.control;"))
  }

  @Test
  fun lateMountingFlowToolSubframe_automaticallyReceivesActiveRecordingStateAndDrainsEvents() {
    var interactionNotifiedCount = 0
    val bridge = WebViewSubframeBridge(
      profileId = "default_profile",
      tabId = "tab_flow",
      onSubframeEventReceived = { interactionNotifiedCount++ },
    )

    // Recording starts BEFORE the Flow Tool iframe mounts.
    bridge.syncRecordingState(sessionId = "sess_1", active = true, paused = false)

    val channel = FakeReplyChannel()
    val flowOrigin = "https://abc123.scf.usercontent.goog"
    bridge.handleIncomingMessage(
      rawJson = JSONObject()
        .put("type", "hello")
        .put("frameToken", "xf_flow1")
        .put("frameId", "xframe:$flowOrigin")
        .put("origin", flowOrigin)
        .put("url", "$flowOrigin/tool/index.html")
        .put("width", 400)
        .put("height", 720)
        .toString(),
      sourceOrigin = flowOrigin,
      channel = channel,
    )

    // Subframe should immediately receive record_control(active=true, sessionId=sess_1).
    assertEquals(1, channel.sentMessages.size)
    val syncMsg = JSONObject(channel.sentMessages.first())
    assertEquals("record_control", syncMsg.getString("cmd"))
    assertTrue(syncMsg.getBoolean("active"))
    assertFalse(syncMsg.getBoolean("paused"))
    assertEquals("sess_1", syncMsg.getString("sessionId"))

    // Simulate user clicking a button inside the embedded Flow Tool iframe.
    val clickEvent = JSONObject()
      .put("eventId", "xf_flow1_e1")
      .put("rawEventType", "click")
      .put("timestampMillis", 1_700_000_000_000L)
      .put("targetKey", "xframe:$flowOrigin|button|Generate")
      .put(
        "target",
        JSONObject()
          .put("tagName", "button")
          .put("elementCategory", "BUTTON")
          .put("accessibleName", "Generate")
          .put("frameId", "xframe:$flowOrigin"),
      )
    bridge.handleIncomingMessage(
      rawJson = JSONObject()
        .put("type", "recorded_event")
        .put("sessionId", "sess_1")
        .put("frameToken", "xf_flow1")
        .put("frameId", "xframe:$flowOrigin")
        .put("origin", flowOrigin)
        .put("url", "$flowOrigin/tool/index.html")
        .put("event", clickEvent)
        .toString(),
      sourceOrigin = flowOrigin,
      channel = channel,
    )

    assertEquals(1, interactionNotifiedCount)
    val drained = bridge.drainRecordedEvents("sess_1")
    assertEquals(1, drained.size)
    assertEquals("xframe:$flowOrigin", drained.first().frameId)
    assertTrue(bridge.drainRecordedEvents("sess_1").isEmpty())

    // Main-frame navigation resets active subframes cleanly.
    bridge.onMainFrameNavigationStarted()
    assertFalse(bridge.hasSubframes())
  }

  @Test
  fun dispatchCommand_correlatesReplyFromMatchingFlowToolSubframe() = runTest {
    val bridge = WebViewSubframeBridge(profileId = "default_profile", tabId = "tab_flow")
    val flowOrigin = "https://tool99.scf.usercontent.goog"

    val channel = object : WebViewSubframeBridge.ReplyChannel {
      override fun postMessage(payload: String): Boolean {
        val req = JSONObject(payload)
        val reqId = req.getString("reqId")
        bridge.handleIncomingMessage(
          rawJson = JSONObject()
            .put("type", "reply")
            .put("reqId", reqId)
            .put("frameToken", "xf_tool99")
            .put("frameId", "xframe:$flowOrigin")
            .put("origin", flowOrigin)
            .put("url", "$flowOrigin/app")
            .put("ok", true)
            .put("payload", JSONObject().put("ok", true).put("message", "Clicked Run button"))
            .toString(),
          sourceOrigin = flowOrigin,
          channel = this,
        )
        return true
      }
    }

    bridge.handleIncomingMessage(
      rawJson = JSONObject()
        .put("type", "hello")
        .put("frameToken", "xf_tool99")
        .put("frameId", "xframe:$flowOrigin")
        .put("origin", flowOrigin)
        .put("url", "$flowOrigin/app")
        .put("width", 412)
        .put("height", 800)
        .toString(),
      sourceOrigin = flowOrigin,
      channel = channel,
    )

    val replyDeferred = async {
      bridge.dispatchCommand(
        commandJson = JSONObject().put("cmd", "execute_action").put("actionType", "CLICK").toString(),
        targetFrameId = "xframe:$flowOrigin",
        timeoutMillis = 2_000L,
      )
    }
    val reply = replyDeferred.await()
    assertTrue(reply.ok)
    assertEquals("xframe:$flowOrigin", reply.frameId)
    assertTrue(reply.payloadJson.orEmpty().contains("Clicked Run button"))

    bridge.close()
    assertFalse(bridge.hasSubframes())
  }
}
