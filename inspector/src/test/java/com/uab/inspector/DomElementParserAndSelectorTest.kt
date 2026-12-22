package com.uab.inspector

import com.uab.core.AppResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DomElementParserAndSelectorTest {

  @Test
  fun `parses rich DOM payload including categories, selectors, bounds, iframes, and open Shadow DOM`() {
    val rawJson = """
      {
        "requestId": "req-1",
        "sessionId": "sess-abc",
        "mode": "FULL_PAGE",
        "pageState": {
          "url": "https://shop.example.com/login",
          "title": "Sign In - Shop",
          "readyState": "complete",
          "documentWidth": 412,
          "documentHeight": 1480,
          "viewportWidth": 412,
          "viewportHeight": 890,
          "scrollX": 0,
          "scrollY": 120,
          "devicePixelRatio": 2.5,
          "contentFingerprint": "fp-1"
        },
        "stats": {
          "totalScannedNodes": 48,
          "returnedElementCount": 3,
          "interactiveElementCount": 3,
          "formsCount": 1,
          "imagesCount": 2,
          "iframeCount": 2,
          "accessibleIframeCount": 1,
          "crossOriginIframeCount": 1,
          "shadowDomHostCount": 1,
          "isPartial": false,
          "partialReason": null
        },
        "frames": [
          {
            "frameId": "main",
            "parentFrameId": null,
            "frameUrl": "https://shop.example.com/login",
            "title": "Sign In - Shop",
            "bounds": {"x": 0, "y": 0, "left": 0, "top": 0, "width": 412, "height": 890, "right": 412, "bottom": 890},
            "isSameOrigin": true,
            "isAccessible": true,
            "warning": null,
            "elementCount": 2
          },
          {
            "frameId": "main/iframe_1",
            "parentFrameId": "main",
            "frameUrl": "https://shop.example.com/help",
            "title": "Help",
            "bounds": {"x": 16, "y": 500, "left": 16, "top": 500, "width": 380, "height": 220, "right": 396, "bottom": 720},
            "isSameOrigin": true,
            "isAccessible": true,
            "warning": null,
            "elementCount": 1
          },
          {
            "frameId": "main/iframe_2",
            "parentFrameId": "main",
            "frameUrl": "https://payments.thirdparty.example/card",
            "title": "Card Frame",
            "bounds": {"x": 16, "y": 740, "left": 16, "top": 740, "width": 380, "height": 120, "right": 396, "bottom": 860},
            "isSameOrigin": false,
            "isAccessible": false,
            "warning": "Cross-origin iframe restricted",
            "elementCount": 0
          }
        ],
        "warnings": [
          "Cross-origin or restricted iframe \"https://payments.thirdparty.example/card\" cannot be inspected due to browser same-origin policy."
        ],
        "elements": [
          {
            "nodeId": "uab_1",
            "sessionId": "sess-abc",
            "tagName": "button",
            "elementType": "submit",
            "category": "BUTTON",
            "isInteractive": true,
            "textContent": "Sign In",
            "innerText": "Sign In",
            "accessibleName": "Sign In",
            "elementId": "login-btn",
            "className": "btn-primary css-1x8ab9",
            "classNames": ["btn-primary", "css-1x8ab9"],
            "attributes": {"id": "login-btn", "type": "submit", "data-testid": "login-submit"},
            "isDisabled": false,
            "isReadOnly": false,
            "isRequired": false,
            "isVisible": true,
            "isEnabled": true,
            "isSensitiveField": false,
            "isValueRedacted": false,
            "cssSelector": "#login-btn",
            "xPath": "//button[@id='login-btn']",
            "selectors": [
              {"type": "CLASS_LIST", "value": "button.btn-primary", "isVerifiedUnique": true, "matchCount": 3, "shadowPath": [], "frameId": "main"},
              {"type": "ID", "value": "#login-btn", "isVerifiedUnique": true, "matchCount": 1, "shadowPath": [], "frameId": "main"},
              {"type": "ATTRIBUTE", "value": "button[data-testid=\"login-submit\"]", "isVerifiedUnique": true, "matchCount": 1, "shadowPath": [], "frameId": "main"}
            ],
            "bounds": {"x": 20, "y": 300, "left": 20, "top": 300, "width": 200, "height": 48, "right": 220, "bottom": 348, "coordinateSpace": "CSS_VIEWPORT"},
            "frameId": "main",
            "framePath": ["main"],
            "shadowSteps": []
          },
          {
            "nodeId": "uab_2",
            "sessionId": "sess-abc",
            "tagName": "input",
            "elementType": "password",
            "category": "PASSWORD_INPUT",
            "isInteractive": true,
            "textContent": "",
            "innerText": "",
            "accessibleName": "Password",
            "elementId": "user_password",
            "nameAttribute": "password",
            "currentValue": "SHOULD_BE_STRIPPED",
            "attributes": {"type": "password", "name": "password", "value": "LEAKED_ATTR", "data-auth-token": "SECRET", "autocomplete": "current-password"},
            "isDisabled": false,
            "isReadOnly": false,
            "isRequired": true,
            "isVisible": true,
            "isEnabled": true,
            "isSensitiveField": true,
            "isValueRedacted": true,
            "cssSelector": "#user_password",
            "xPath": "//input[@id='user_password']",
            "selectors": [
              {"type": "ID", "value": "#user_password", "isVerifiedUnique": true, "matchCount": 1, "shadowPath": [], "frameId": "main"}
            ],
            "bounds": {"x": 20, "y": 220, "left": 20, "top": 220, "width": 200, "height": 44, "right": 220, "bottom": 264},
            "frameId": "main",
            "framePath": ["main"],
            "shadowSteps": []
          },
          {
            "nodeId": "uab_3",
            "sessionId": "sess-abc",
            "tagName": "button",
            "elementType": "button",
            "category": "BUTTON",
            "isInteractive": true,
            "textContent": "Need Help?",
            "innerText": "Need Help?",
            "accessibleName": "Need Help?",
            "attributes": {"data-testid": "help-btn"},
            "isVisible": true,
            "isEnabled": true,
            "cssSelector": "button[data-testid=\"help-btn\"]",
            "xPath": "/div/button",
            "selectors": [
              {"type": "SHADOW_PIERCING", "value": "help-widget >>> button[data-testid=\"help-btn\"]", "isVerifiedUnique": true, "matchCount": 1, "shadowPath": ["help-widget"], "frameId": "main/iframe_1"}
            ],
            "bounds": {"x": 30, "y": 540, "left": 30, "top": 540, "width": 120, "height": 40, "right": 150, "bottom": 580},
            "frameId": "main/iframe_1",
            "framePath": ["main", "main/iframe_1"],
            "shadowSteps": [
              {"hostSelector": "help-widget", "hostTagName": "help-widget", "hostElementId": "helpHost", "shadowMode": "open"}
            ]
          }
        ]
      }
    """.trimIndent()

    val res = DomElementParser.parseInspectionResult(
      rawEvalOutput = DomScriptProvider.quoteJsString(rawJson),
      expectedRequestId = "req-1",
      profileId = "profile-default",
      tabId = "tab-1",
    )

    assertTrue(res is AppResult.Success)
    val inspection = (res as AppResult.Success).value

    assertEquals("https://shop.example.com/login", inspection.pageState.url)
    assertEquals("complete", inspection.pageState.readyState)
    assertEquals(3, inspection.elements.size)
    assertEquals(1, inspection.stats.accessibleIframeCount)
    assertEquals(1, inspection.stats.crossOriginIframeCount)
    assertEquals(1, inspection.stats.shadowDomHostCount)
    assertEquals(1, inspection.warnings.size)

    // Selector ranking and strict uniqueness enforcement (matchCount == 3 MUST NOT be marked unique!)
    val loginBtn = inspection.elements[0]
    assertEquals(ElementCategory.BUTTON, loginBtn.category)
    assertEquals("#login-btn", loginBtn.cssSelector)
    assertEquals(SelectorType.ID, loginBtn.selectors.first().type)
    assertTrue(loginBtn.selectors.first().isVerifiedUnique)
    val classSelector = loginBtn.selectors.first { it.type == SelectorType.CLASS_LIST }
    assertFalse("Multi-match selector must not be marked unique", classSelector.isVerifiedUnique)

    // Bounds coordinate space & Android screen coordinate conversion
    val bounds = loginBtn.bounds
    assertNotNull(bounds)
    assertEquals(CoordinateSpace.CSS_VIEWPORT, bounds!!.coordinateSpace)
    val screen = bounds.toAndroidScreenCoordinates(scaleFactor = 2.5f, webViewOriginXPx = 0f, webViewOriginYPx = 100f)
    assertEquals(50f, screen.leftPx, 0.01f)
    assertEquals(850f, screen.topPx, 0.01f)
    assertEquals(500f, screen.widthPx, 0.01f)
    assertEquals(120f, screen.heightPx, 0.01f)

    // Sensitive password value & secret attributes are stripped completely
    val pwInput = inspection.elements[1]
    assertEquals(ElementCategory.PASSWORD_INPUT, pwInput.category)
    assertTrue(pwInput.isSensitiveField)
    assertTrue(pwInput.isValueRedacted)
    assertNull(pwInput.currentValue)
    assertFalse(pwInput.attributes.containsKey("value"))
    assertFalse(pwInput.attributes.containsKey("data-auth-token"))

    // Open Shadow DOM + same-origin iframe hierarchy preserved
    val shadowBtn = inspection.elements[2]
    assertTrue(shadowBtn.isInShadowDom)
    assertEquals(1, shadowBtn.shadowDomPath?.depth)
    assertEquals("help-widget", shadowBtn.shadowDomPath?.steps?.first()?.hostSelector)
    assertEquals("main/iframe_1", shadowBtn.frameId)
    assertEquals(listOf("main", "main/iframe_1"), shadowBtn.framePath)
    assertEquals(SelectorType.SHADOW_PIERCING, shadowBtn.selectors.first().type)
  }

  @Test
  fun `enforces partial inspection flag and field truncation limits`() {
    val longText = "A".repeat(400)
    val rawJson = """
      {
        "requestId": "req-partial",
        "sessionId": "sess-p",
        "mode": "FULL_PAGE",
        "pageState": {"url": "https://big.example.com", "title": "Big", "readyState": "complete"},
        "stats": {
          "totalScannedNodes": 2500,
          "returnedElementCount": 1,
          "interactiveElementCount": 0,
          "formsCount": 0,
          "imagesCount": 0,
          "iframeCount": 0,
          "accessibleIframeCount": 0,
          "crossOriginIframeCount": 0,
          "shadowDomHostCount": 0,
          "isPartial": true,
          "partialReason": "Configured element limit (500) reached"
        },
        "elements": [
          {
            "nodeId": "uab_p1",
            "tagName": "div",
            "textContent": "$longText",
            "attributes": {"title": "$longText"}
          }
        ],
        "frames": [],
        "warnings": []
      }
    """.trimIndent()

    val limits = InspectionLimits(maxTextLength = 60, maxAttributeLength = 50)
    val res = DomElementParser.parseInspectionResult(rawJson, "req-partial", "p1", "t1", limits)
    assertTrue(res is AppResult.Success)
    val data = (res as AppResult.Success).value
    assertTrue(data.stats.isPartial)
    assertEquals("Configured element limit (500) reached", data.stats.partialReason)
    assertTrue(data.elements.first().textContent.length <= 63)
    assertTrue((data.elements.first().attributes["title"]?.length ?: 0) <= 53)
  }

  @Test
  fun `rejects malformed JSON, empty responses, script errors, and mismatched requestIds`() {
    assertTrue(DomElementParser.parseInspectionResult(null, "r1", "p1", "t1") is AppResult.Failure)
    assertTrue(DomElementParser.parseInspectionResult("null", "r1", "p1", "t1") is AppResult.Failure)
    assertTrue(DomElementParser.parseInspectionResult("not-json", "r1", "p1", "t1") is AppResult.Failure)
    assertTrue(
      DomElementParser.parseInspectionResult("""{"error":"SecurityError"}""", "r1", "p1", "t1") is AppResult.Failure
    )
    assertTrue(
      DomElementParser.parseInspectionResult(
        """{"requestId":"other-req","pageState":{"url":"https://a.com"}}""",
        "r1",
        "p1",
        "t1",
      ) is AppResult.Failure
    )
  }

  @Test
  fun `selector generator filters dynamic classes and IDs and escapes XPath safely`() {
    assertTrue(DomSelectorGenerator.isLikelyDynamicClass("css-1a2b3c"))
    assertTrue(DomSelectorGenerator.isLikelyDynamicClass("sc-dkrFOg"))
    assertTrue(DomSelectorGenerator.isLikelyDynamicClass("jss42"))
    assertTrue(DomSelectorGenerator.isLikelyDynamicClass("_ngcontent-xyz-c12"))
    assertTrue(DomSelectorGenerator.isLikelyDynamicClass("Button_root__a1B2c"))
    assertTrue(DomSelectorGenerator.isLikelyDynamicClass("r-1awozwy"))
    assertFalse(DomSelectorGenerator.isLikelyDynamicClass("btn-primary"))
    assertFalse(DomSelectorGenerator.isLikelyDynamicClass("card__title"))

    assertTrue(DomSelectorGenerator.isLikelyDynamicId(":r1a:"))
    assertTrue(DomSelectorGenerator.isLikelyDynamicId("radix-:r2b:"))
    assertTrue(DomSelectorGenerator.isLikelyDynamicId("headlessui-menu-button-12"))
    assertTrue(DomSelectorGenerator.isLikelyDynamicId("mui-12345"))
    assertTrue(DomSelectorGenerator.isLikelyDynamicId("item-987654"))
    assertFalse(DomSelectorGenerator.isLikelyDynamicId("checkout-submit"))

    val ranked = DomSelectorGenerator.normalizeAndRank(
      listOf(
        ElementSelector(type = SelectorType.ID, value = "#radix-\\:r1a\\:", isVerifiedUnique = true, matchCount = 1),
        ElementSelector(type = SelectorType.ATTRIBUTE, value = """button[data-testid="checkout"]""", isVerifiedUnique = true, matchCount = 1),
      ),
    )
    assertEquals(SelectorType.ATTRIBUTE, ranked.first().type)
    assertTrue("Dynamic ID should have reduced confidence", ranked.last().confidence <= 0.5f)

    assertEquals("'hello'", DomSelectorGenerator.escapeXPathLiteral("hello"))
    assertEquals("\"it's\"", DomSelectorGenerator.escapeXPathLiteral("it's"))
    assertTrue(DomSelectorGenerator.escapeXPathLiteral("a'b\"c").startsWith("concat("))
  }

  @Test
  fun `script provider safely quotes inputs and never reads password text in form monitor`() {
    val maliciousQuery = SingleElementQuery.ByCss(selector = """button[name="x\"];alert(1);//"]""")
    val script = DomScriptProvider.buildInspectionScript(
      requestId = "req-safe",
      sessionId = "sess-safe",
      mode = InspectionMode.SINGLE_ELEMENT,
      limits = InspectionLimits(),
      includeHidden = true,
      includeIframes = true,
      includeShadowDom = true,
      singleQuery = maliciousQuery,
    )
    assertTrue(script.contains("REQUEST_ID"))
    assertFalse(script.contains("@JavascriptInterface"))

    val formScript = DomScriptProvider.buildInstallFormMonitorScript()
    assertTrue(formScript.contains("window.__uabFormMonitor"))
    assertTrue(formScript.contains("'pw:'"))
  }
}
