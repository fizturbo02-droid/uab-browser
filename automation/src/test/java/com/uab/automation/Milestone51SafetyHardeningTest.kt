package com.uab.automation

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.inspector.DomInspectionFilter
import com.uab.inspector.DomInspectionResult
import com.uab.inspector.DomInspector
import com.uab.inspector.ElementSelectionResolution
import com.uab.inspector.ElementSelector
import com.uab.inspector.FormDirtyState
import com.uab.inspector.InspectedElement
import com.uab.inspector.InspectionLimits
import com.uab.inspector.InspectionMode
import com.uab.inspector.InspectorSessionState
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.inspector.RelativeNodeDirection
import com.uab.inspector.SelectorProbeEntry
import com.uab.inspector.SelectorType
import com.uab.inspector.SingleElementQuery
import com.uab.profiles.BrowserProfile
import com.uab.profiles.DefaultProfileSwitchGuard
import com.uab.profiles.ProfileAvatarIcon
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileManager
import com.uab.profiles.ProfileSessionStatus
import com.uab.recorder.ElementReidentifier
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionRepository
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecordingDraft
import com.uab.recorder.RecordingSessionStatus
import com.uab.recorder.SensitiveFieldCategory
import com.uab.recorder.SerializedSelector
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.repository.RecordingPersistenceRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone51SafetyHardeningTest {

  private val testDispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Default
    override val io: CoroutineDispatcher = Dispatchers.Default
    override val default: CoroutineDispatcher = Dispatchers.Default
  }

  private val fastConfig = AutomationExecutionConfig(
    timeoutPolicy = AutomationTimeoutPolicy(
      elementResolutionMillis = 2_000L,
      elementWaitMillis = 2_000L,
      standardActionMillis = 2_000L,
      pageNavigationMillis = 2_000L,
      pollIntervalMillis = 25L,
    ),
    retryPolicy = AutomationRetryPolicy(
      maxRetries = 2,
      initialDelayMillis = 15L,
      backoffMultiplier = 1.5,
      maxDelayMillis = 80L,
    ),
  )

  // -------------------- Consequential Classification Tests --------------------

  @Test
  fun `classifies purchase checkout payment send publish delete account and ordinary actions accurately`() {
    val guard = AutomationSafetyGuard(FakeProfileManager())

    // Purchase
    val purchase = guard.assessConsequentialAction(
      action = clickAction(1, "#buy-btn", "Buy Now"),
      semanticMetadata = TargetSemanticMetadata(tagName = "button", accessibleName = "Buy Now", visibleText = "Buy Now"),
    )
    assertTrue(purchase.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.PURCHASE_OR_CHECKOUT, purchase.category)

    // Checkout via destination URL + submit control
    val checkout = guard.assessConsequentialAction(
      action = clickAction(2, "#proceed", "Continue"),
      semanticMetadata = TargetSemanticMetadata(
        tagName = "button",
        inputType = "submit",
        isSubmitControl = true,
        hasAssociatedForm = true,
        formMethod = "POST",
        formActionUrl = "https://store.example.com/checkout/complete",
        accessibleName = "Continue",
      ),
    )
    assertTrue(checkout.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.PURCHASE_OR_CHECKOUT, checkout.category)

    // Payment confirmation
    val payment = guard.assessConsequentialAction(
      action = clickAction(3, "#pay-confirm", "Confirm Payment"),
      semanticMetadata = TargetSemanticMetadata(
        tagName = "button",
        accessibleName = "Confirm Payment",
        formActionUrl = "https://bank.example.com/payment/authorize",
      ),
    )
    assertTrue(payment.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.PAYMENT_OR_TRANSFER, payment.category)

    // Send message
    val sendMsg = guard.assessConsequentialAction(
      action = clickAction(4, "#send-btn", "Send Message"),
      semanticMetadata = TargetSemanticMetadata(tagName = "button", accessibleName = "Send Message"),
    )
    assertTrue(sendMsg.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.SEND_OR_SUBMIT_MESSAGE, sendMsg.category)

    // Publish post
    val publish = guard.assessConsequentialAction(
      action = clickAction(5, "#publish-btn", "Publish Post"),
      semanticMetadata = TargetSemanticMetadata(tagName = "button", accessibleName = "Publish Post"),
    )
    assertTrue(publish.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.PUBLISH_OR_POST, publish.category)

    // Delete via data-method attribute without destructive text
    val deleteByAttr = guard.assessConsequentialAction(
      action = clickAction(6, "#action-btn", "Item Action"),
      semanticMetadata = TargetSemanticMetadata(
        tagName = "button",
        accessibleName = "Item Action",
        dataAttributes = mapOf("data-method" to "delete", "data-action" to "delete-record"),
      ),
    )
    assertTrue(deleteByAttr.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.DELETE_OR_REMOVE, deleteByAttr.category)

    // Account / subscription change
    val cancelSub = guard.assessConsequentialAction(
      action = clickAction(7, "#cancel-plan", "Cancel Subscription"),
      semanticMetadata = TargetSemanticMetadata(tagName = "button", accessibleName = "Cancel Subscription"),
    )
    assertTrue(cancelSub.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.ACCOUNT_OR_SUBSCRIPTION_CHANGE, cancelSub.category)

    // Ordinary navigation link
    val navLink = guard.assessConsequentialAction(
      action = clickAction(8, "#docs-link", "Documentation"),
      semanticMetadata = TargetSemanticMetadata(
        tagName = "a",
        accessibleName = "Documentation",
        visibleText = "Documentation",
        destinationUrl = "https://example.com/docs/getting-started",
      ),
    )
    assertFalse(navLink.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.ORDINARY_INTERACTION, navLink.category)

    // Ordinary non-consequential button
    val ordinaryBtn = guard.assessConsequentialAction(
      action = clickAction(9, "#filter-btn", "Filter"),
      semanticMetadata = TargetSemanticMetadata(
        tagName = "button",
        inputType = "button",
        accessibleName = "Filter",
        visibleText = "Filter",
      ),
    )
    assertFalse(ordinaryBtn.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.ORDINARY_INTERACTION, ordinaryBtn.category)

    // Ambiguous / uncertain potentially irreversible action -> conservative UNKNOWN_CONSEQUENTIAL
    val ambiguousSubmit = guard.assessConsequentialAction(
      action = clickAction(10, "#icon-btn", ""),
      semanticMetadata = TargetSemanticMetadata(
        tagName = "button",
        inputType = "submit",
        isSubmitControl = true,
        hasAssociatedForm = true,
        formMethod = "POST",
        formActionUrl = "https://app.example.com/workflow/run",
        accessibleName = "",
        visibleText = "",
      ),
    )
    assertTrue(ambiguousSubmit.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.UNKNOWN_CONSEQUENTIAL, ambiguousSubmit.category)

    // Ambiguous "Confirm" inside danger modal
    val modalConfirm = guard.assessConsequentialAction(
      action = clickAction(11, "#ok-btn", "Confirm"),
      semanticMetadata = TargetSemanticMetadata(
        tagName = "button",
        accessibleName = "Confirm",
        containerContext = "Are you sure? This action cannot be undone",
      ),
    )
    assertTrue(modalConfirm.requiresConfirmation)
    assertEquals(ConsequentialActionCategory.UNKNOWN_CONSEQUENTIAL, modalConfirm.category)
  }

  // -------------------- Confirmation Lifecycle & Binding Tests --------------------

  @Test
  fun `approval authorizes ONLY current consequential action and is NEVER reused for second consequential step or second session`() = runBlocking {
    val harness = createHarness()
    val draft = buildDraft(
      id = "rec_two_conseq",
      actions = listOf(
        clickAction(1, "#delete-1", "Delete Draft"),
        clickAction(2, "#publish-2", "Publish Article"),
      ),
    )
    harness.recordingRepo.saveRecordingDraft(draft)

    harness.port.scriptResponder = { script ->
      when {
        script.contains("targetFingerprint: computeTargetFingerprint") -> {
          if (script.contains("#delete-1")) {
            inspectJson(label = "Delete Draft", fingerprint = "main|button|||delete-1||||Delete Draft")
          } else {
            inspectJson(label = "Publish Article", fingerprint = "main|button|||publish-2||||Publish Article")
          }
        }
        else -> """{"ok":true,"verified":true,"mechanism":"SYNTHETIC_DOM_EVENT","eventIsTrusted":false,"message":"Clicked"}"""
      }
    }

    val start = harness.coordinator.startRecordingExecution(draft.id, "p1", "tab1", fastConfig)
    assertTrue(start is AppResult.Success)
    val execId = (start as AppResult.Success).value

    // Step 1 must pause for confirmation
    val wait1 = withTimeout(3_000L) {
      harness.coordinator.executionState.first {
        it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION &&
          it.pendingConfirmation?.sequenceNumber == 1
      }
    }
    val prompt1 = wait1.pendingConfirmation as UserConfirmationPrompt.ConsequentialActionConfirmation
    assertEquals(ConsequentialActionCategory.DELETE_OR_REMOVE, prompt1.category)
    assertEquals(execId, prompt1.executionId)

    // Persisted execution snapshot must record WAITING_FOR_USER_CONFIRMATION
    val persistedWait = harness.execRepo.getExecutionWithResults(execId)
    assertNotNull(persistedWait)
    assertEquals(AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION.name, persistedWait!!.finalStatus)

    // Approve Step 1
    assertTrue(harness.coordinator.approvePendingConfirmation() is AppResult.Success)

    // Step 2 MUST ALSO pause for its own explicit confirmation (Step 1 approval NOT reused!)
    val wait2 = withTimeout(3_000L) {
      harness.coordinator.executionState.first {
        it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION &&
          it.pendingConfirmation?.sequenceNumber == 2
      }
    }
    val prompt2 = wait2.pendingConfirmation as UserConfirmationPrompt.ConsequentialActionConfirmation
    assertEquals(ConsequentialActionCategory.PUBLISH_OR_POST, prompt2.category)
    assertTrue(prompt2.confirmationId != prompt1.confirmationId)

    // Approve Step 2 -> completes
    assertTrue(harness.coordinator.approvePendingConfirmation() is AppResult.Success)
    val completed = withTimeout(3_000L) {
      harness.coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.COMPLETED, completed.status)
    assertEquals(2, completed.successfulActionCount)

    // Verify new Milestone 5.1 diagnostics were persisted
    val diagTypes = harness.execRepo.getDiagnostics(execId).map { it.eventType }
    assertTrue(diagTypes.contains(AutomationDiagnosticEventType.CONSEQUENTIAL_ACTION_DETECTED))
    assertTrue(diagTypes.contains(AutomationDiagnosticEventType.CONSEQUENTIAL_CONFIRMATION_REQUIRED))
    assertTrue(diagTypes.contains(AutomationDiagnosticEventType.CONSEQUENTIAL_ACTION_APPROVED))

    // Running the same recording in a SECOND execution session must require confirmation again (no session carry-over)
    val start2 = harness.coordinator.startRecordingExecution(draft.id, "p1", "tab1", fastConfig)
    assertTrue(start2 is AppResult.Success)
    val waitSession2 = withTimeout(3_000L) {
      harness.coordinator.executionState.first {
        it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION &&
          it.pendingConfirmation?.sequenceNumber == 1
      }
    }
    assertNotNull(waitSession2.pendingConfirmation)
    harness.coordinator.declinePendingConfirmation("Declined in second session")
    val declined = withTimeout(3_000L) {
      harness.coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.FAILED, declined.status)
    assertEquals(AutomationFailureCategory.USER_DECLINED_CONFIRMATION, declined.lastFailure?.category)
    assertFalse(harness.switchGuard.isAutomationRunning())
  }

  @Test
  fun `page navigation while awaiting confirmation invalidates pending approval and re-resolves on new page`() = runBlocking {
    val harness = createHarness()
    val draft = buildDraft(
      id = "rec_nav_invalidate",
      actions = listOf(clickAction(1, "#pay-btn", "Pay Now")),
    )
    harness.recordingRepo.saveRecordingDraft(draft)

    harness.port.currentUrl = "https://shop.example.com/pay-step-1"
    harness.port.navigationGeneration = 1L
    harness.port.scriptResponder = { script ->
      when {
        script.contains("targetFingerprint: computeTargetFingerprint") -> {
          inspectJson(
            label = "Pay Now",
            fingerprint = "main|button|||pay-btn|||${harness.port.currentUrl}|Pay Now",
            pageUrl = harness.port.currentUrl,
          )
        }
        else -> """{"ok":true,"verified":true,"mechanism":"SYNTHETIC_DOM_EVENT","eventIsTrusted":false,"message":"Clicked"}"""
      }
    }

    val start = harness.coordinator.startRecordingExecution(draft.id, "p1", "tab1", fastConfig)
    assertTrue(start is AppResult.Success)
    val execId = (start as AppResult.Success).value

    val wait1 = withTimeout(3_000L) {
      harness.coordinator.executionState.first { it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION }
    }
    val prompt1 = wait1.pendingConfirmation as UserConfirmationPrompt.ConsequentialActionConfirmation
    assertEquals(1L, prompt1.navigationGeneration)

    // Simulate navigation while confirmation dialog is open
    harness.port.currentUrl = "https://shop.example.com/pay-step-2"
    harness.port.navigationGeneration = 2L
    harness.coordinator.onPageStarted("p1", "tab1", "https://shop.example.com/pay-step-2")
    harness.coordinator.onPageFinished("p1", "tab1", "https://shop.example.com/pay-step-2")

    // Coordinator must invalidate old prompt and re-resolve on generation 2 with a NEW confirmationId
    val wait2 = withTimeout(3_000L) {
      harness.coordinator.executionState.first {
        it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION &&
          (it.pendingConfirmation as? UserConfirmationPrompt.ConsequentialActionConfirmation)?.navigationGeneration == 2L
      }
    }
    val prompt2 = wait2.pendingConfirmation as UserConfirmationPrompt.ConsequentialActionConfirmation
    assertTrue(prompt2.confirmationId != prompt1.confirmationId)
    assertEquals("https://shop.example.com/pay-step-2", prompt2.pageUrl)

    // Decline cleanly
    harness.coordinator.declinePendingConfirmation("Stopped after navigation")
    val terminal = withTimeout(3_000L) {
      harness.coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.FAILED, terminal.status)
    assertTrue(
      harness.execRepo.getDiagnostics(execId).any {
        it.eventType == AutomationDiagnosticEventType.CONSEQUENTIAL_ACTION_DECLINED &&
          it.message.contains("invalidated", ignoreCase = true)
      }
    )
  }

  @Test
  fun `target mutation between confirmation and execution invalidates approval and re-prompts`() = runBlocking {
    val harness = createHarness()
    val draft = buildDraft(
      id = "rec_target_mutated",
      actions = listOf(clickAction(1, "#action-btn", "Send Message")),
    )
    harness.recordingRepo.saveRecordingDraft(draft)

    var inspectCalls = 0
    harness.port.scriptResponder = { script ->
      when {
        script.contains("targetFingerprint: computeTargetFingerprint") -> {
          inspectCalls++
          if (inspectCalls == 1) {
            inspectJson(label = "Send Message", fingerprint = "main|button|||action-btn||||Send Message")
          } else {
            // Target mutated into Delete Account before grant is consumed!
            inspectJson(label = "Delete Account", fingerprint = "main|button|||action-btn||||Delete Account")
          }
        }
        else -> """{"ok":true,"verified":true,"mechanism":"SYNTHETIC_DOM_EVENT","eventIsTrusted":false,"message":"Clicked"}"""
      }
    }

    val start = harness.coordinator.startRecordingExecution(draft.id, "p1", "tab1", fastConfig)
    assertTrue(start is AppResult.Success)

    val wait1 = withTimeout(3_000L) {
      harness.coordinator.executionState.first { it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION }
    }
    val prompt1 = wait1.pendingConfirmation as UserConfirmationPrompt.ConsequentialActionConfirmation
    assertEquals(ConsequentialActionCategory.SEND_OR_SUBMIT_MESSAGE, prompt1.category)

    // Approve prompt 1; when executor re-inspects target, fingerprint changed -> MUST re-prompt!
    assertTrue(harness.coordinator.approvePendingConfirmation() is AppResult.Success)

    val wait2 = withTimeout(3_000L) {
      harness.coordinator.executionState.first {
        it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION &&
          (it.pendingConfirmation as? UserConfirmationPrompt.ConsequentialActionConfirmation)?.targetLabel == "Delete Account"
      }
    }
    val prompt2 = wait2.pendingConfirmation as UserConfirmationPrompt.ConsequentialActionConfirmation
    assertEquals(ConsequentialActionCategory.DELETE_OR_REMOVE, prompt2.category)
    assertTrue(prompt2.confirmationId != prompt1.confirmationId)

    harness.coordinator.cancel("User cancelled after target changed")
    val terminal = withTimeout(3_000L) {
      harness.coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.CANCELLED, terminal.status)
    assertNull(terminal.pendingConfirmation)
    assertFalse(harness.switchGuard.isAutomationRunning())
  }

  @Test
  fun `webview destruction while awaiting confirmation invalidates prompt and releases profile lock`() = runBlocking {
    val harness = createHarness()
    val draft = buildDraft(
      id = "rec_wv_destroy_confirm",
      actions = listOf(clickAction(1, "#buy-btn", "Buy Now")),
    )
    harness.recordingRepo.saveRecordingDraft(draft)

    harness.port.scriptResponder = { script ->
      if (script.contains("targetFingerprint: computeTargetFingerprint")) {
        inspectJson(label = "Buy Now", fingerprint = "main|button|||buy-btn||||Buy Now")
      } else {
        """{"ok":true}"""
      }
    }

    val start = harness.coordinator.startRecordingExecution(draft.id, "p1", "tab1", fastConfig)
    assertTrue(start is AppResult.Success)

    withTimeout(3_000L) {
      harness.coordinator.executionState.first { it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION }
    }
    assertTrue(harness.switchGuard.isAutomationRunning())

    // Destroy tab/WebView while awaiting confirmation
    harness.port.isDestroyed = true
    harness.coordinator.onTabDestroyed("p1", "tab1")

    val terminal = withTimeout(3_000L) {
      harness.coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.FAILED, terminal.status)
    assertEquals(AutomationFailureCategory.WEBVIEW_DESTROYED, terminal.lastFailure?.category)
    assertNull(terminal.pendingConfirmation)
    assertFalse(harness.switchGuard.isAutomationRunning())
  }

  // -------------------- Sensitive Input Protection Tests --------------------

  @Test
  fun `blocks all sensitive categories unconditionally with no opt-in bypass and never leaks secret values`() = runBlocking {
    // 1. Verify AutomationExecutionConfig has no mutable bypass parameters
    val cfg = AutomationExecutionConfig()
    assertTrue(cfg.blockSensitiveInputs)
    assertTrue(cfg.requireConfirmationForConsequentialActions)
    val ctorParamNames = AutomationExecutionConfig::class.java.declaredConstructors
      .flatMap { it.parameters.map { p -> p.name } }
    assertFalse(ctorParamNames.contains("blockSensitiveInputs"))
    assertFalse(ctorParamNames.contains("requireConfirmationForConsequentialActions"))

    // 2. Verify all 7 sensitive categories are blocked during pre-execution validation
    val guard = AutomationSafetyGuard(FakeProfileManager())
    val sensitiveFieldCases = listOf(
      Triple("#pwd", "password", SensitiveFieldCategory.PASSWORD),
      Triple("#card-num", "cc-number", SensitiveFieldCategory.PAYMENT_CARD),
      Triple("#card-cvv", "cvv", SensitiveFieldCategory.PAYMENT_SECURITY_CODE),
      Triple("#iban-field", "iban", SensitiveFieldCategory.BANK_CREDENTIAL),
      Triple("#otp-code", "one-time-code", SensitiveFieldCategory.OTP_OR_AUTH_CODE),
      Triple("#api-tok", "access_token", SensitiveFieldCategory.ACCESS_OR_SESSION_TOKEN),
      Triple("#seed-box", "recovery_phrase", SensitiveFieldCategory.PRIVATE_KEY_OR_RECOVERY_PHRASE),
    )
    sensitiveFieldCases.forEachIndexed { idx, (selector, nameAttr, expectedCat) ->
      val action = RecordedActionRecord(
        id = "sens_$idx",
        recordingId = "rec_sens",
        sequenceNumber = 1,
        actionType = RecordedActionType.TEXT_CHANGE,
        description = "Type into $nameAttr",
        payload = RecordedActionPayload(pageUrl = "https://bank.example.com", inputText = "should-never-enter"),
        target = RecordedTargetMetadata(
          tagName = "input",
          elementCategory = "TEXT_INPUT",
          nameAttribute = nameAttr,
          accessibleName = nameAttr,
          primarySelector = SerializedSelector(SelectorType.ID.name, selector, 0.95f),
        ),
        timestampMillis = 1000L,
      )
      assertEquals(expectedCat, guard.classifySensitiveAction(action))
    }

    // 3. Live DOM sensitive field takes precedence over ordinary selector (#plain-box)
    val harness = createHarness()
    val secretPayload = "4242-ordinary-looking-val"
    val ordinarySelectorAction = RecordedActionRecord(
      id = "live_override_1",
      recordingId = "rec_live_override",
      sequenceNumber = 1,
      actionType = RecordedActionType.TEXT_CHANGE,
      description = "Type into field",
      payload = RecordedActionPayload(pageUrl = "https://app.example.com/step", inputText = secretPayload),
      target = RecordedTargetMetadata(
        tagName = "input",
        elementCategory = "TEXT_INPUT",
        elementId = "plain-box",
        nameAttribute = "field_a",
        accessibleName = "Field A",
        isSensitiveField = false,
        primarySelector = SerializedSelector(SelectorType.ID.name, "#plain-box", 0.95f),
      ),
      timestampMillis = 1000L,
    )
    val draft = buildDraft("rec_live_override", listOf(ordinarySelectorAction))
    harness.recordingRepo.saveRecordingDraft(draft)

    // Live DOM inspection reveals the element is actually an OTP input
    harness.port.scriptResponder = { script ->
      if (script.contains("targetFingerprint: computeTargetFingerprint")) {
        """
        {
          "frameAvailable": true, "syntaxValid": true, "matchCount": 1,
          "resolved": {
            "index": 0, "tagName": "input", "inputType": "text", "category": "TEXT_INPUT",
            "accessibleName": "One-Time Verification Code", "elementId": "plain-box",
            "visible": true, "enabled": true, "obscured": false,
            "sensitive": true, "sensitiveCategory": "OTP_OR_AUTH_CODE",
            "bounds": {"x": 10, "y": 10, "width": 200, "height": 40}, "normX": 0.5, "normY": 0.5
          },
          "candidates": []
        }
        """.trimIndent()
      } else {
        error("Text entry script MUST NOT run once live DOM classifies field as sensitive")
      }
    }

    val start = harness.coordinator.startRecordingExecution(draft.id, "p1", "tab1", fastConfig)
    assertTrue(start is AppResult.Success)
    val execId = (start as AppResult.Success).value

    val terminal = withTimeout(3_000L) {
      harness.coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.FAILED, terminal.status)
    assertEquals(AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED, terminal.lastFailure?.category)

    val diagnostics = harness.execRepo.getDiagnostics(execId)
    val blockedDiag = diagnostics.firstOrNull { it.eventType == AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED }
    assertNotNull("Expected SENSITIVE_FIELD_BLOCKED diagnostic", blockedDiag)
    assertTrue(blockedDiag!!.message.contains("OTP_OR_AUTH_CODE"))
    assertTrue(blockedDiag.message.contains(execId))
    assertEquals(1, blockedDiag.sequenceNumber)
    // Verify secret value NEVER appears in any diagnostic or persisted failure message
    assertTrue(diagnostics.none { it.message.contains(secretPayload) })
    assertFalse(terminal.lastFailure!!.message.contains(secretPayload))
  }

  // -------------------- WebView Interaction Verification & Diagnostics Tests --------------------

  @Test
  fun `native tap probe records mechanism and userActivation, falls back on ordinary failure, and never retries consequential failure`() = runBlocking {
    val harness = createHarness()
    harness.port.supportsNativeTap = true

    // Case 1: Ordinary click where native tap probe reports target NOT reached -> records INTERACTION_VERIFICATION_FAILED and falls back to synthetic DOM click
    val ordinaryDraft = buildDraft("rec_tap_fallback", listOf(clickAction(1, "#next-btn", "Next")))
    harness.recordingRepo.saveRecordingDraft(ordinaryDraft)
    var probeInstalledId: String? = null
    harness.port.scriptResponder = { script ->
      when {
        script.contains("targetFingerprint: computeTargetFingerprint") ->
          inspectJson(label = "Next", fingerprint = "main|button|||next-btn||||Next")
        script.contains("__uabClickProbe") && script.contains("addEventListener") -> {
          probeInstalledId = "installed"
          """{"ok":true,"probeInstalled":true,"probeId":"p"}"""
        }
        script.contains("__uabClickProbe") ->
          """{"ok":true,"probeInstalled":true,"reachedTarget":false,"urlChanged":false,"stateChanged":false,"clickIsTrusted":null}"""
        script.contains("CONTROLLED_DOM_CLICK") ->
          """{"ok":true,"verified":true,"mechanism":"SYNTHETIC_DOM_EVENT","eventIsTrusted":false,"reachedTarget":true,"message":"Synthetic DOM click dispatched"}"""
        else -> """{"ok":true}"""
      }
    }

    val start1 = harness.coordinator.startRecordingExecution(ordinaryDraft.id, "p1", "tab1", fastConfig)
    assertTrue(start1 is AppResult.Success)
    val execId1 = (start1 as AppResult.Success).value
    val term1 = withTimeout(3_000L) { harness.coordinator.executionState.first { it.status.isTerminal() } }
    assertEquals(AutomationExecutionStatus.COMPLETED, term1.status)
    val diags1 = harness.execRepo.getDiagnostics(execId1)
    assertTrue(diags1.any { it.eventType == AutomationDiagnosticEventType.INTERACTION_METHOD_RECORDED && it.message.contains("NATIVE_WEBVIEW_MOTION_EVENT") && it.message.contains("UNVERIFIED") })
    assertTrue(diags1.any { it.eventType == AutomationDiagnosticEventType.INTERACTION_VERIFICATION_FAILED })
    assertTrue(diags1.any { it.eventType == AutomationDiagnosticEventType.INTERACTION_METHOD_RECORDED && it.message.contains("SYNTHETIC_DOM_EVENT") && it.message.contains("UNTRUSTED_SYNTHETIC_EVENT") })

    // Case 2: Consequential click where native tap probe fails verification -> MUST FAIL immediately with ZERO retries (no silent fallback!)
    val conseqDraft = buildDraft("rec_conseq_no_retry", listOf(clickAction(1, "#buy-btn", "Buy Now")))
    harness.recordingRepo.saveRecordingDraft(conseqDraft)
    var tapAttempts = 0
    harness.port.onNativeTap = { tapAttempts++; true }
    harness.port.scriptResponder = { script ->
      when {
        script.contains("targetFingerprint: computeTargetFingerprint") ->
          inspectJson(label = "Buy Now", fingerprint = "main|button|||buy-btn||||Buy Now")
        script.contains("__uabClickProbe") && script.contains("addEventListener") ->
          """{"ok":true,"probeInstalled":true,"probeId":"p"}"""
        script.contains("__uabClickProbe") ->
          """{"ok":true,"probeInstalled":true,"reachedTarget":false,"urlChanged":false,"stateChanged":false,"clickIsTrusted":null}"""
        else -> error("Synthetic fallback MUST NOT run on unverified consequential tap")
      }
    }

    val start2 = harness.coordinator.startRecordingExecution(conseqDraft.id, "p1", "tab1", fastConfig)
    assertTrue(start2 is AppResult.Success)
    val execId2 = (start2 as AppResult.Success).value
    withTimeout(3_000L) {
      harness.coordinator.executionState.first { it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION }
    }
    assertTrue(harness.coordinator.approvePendingConfirmation() is AppResult.Success)
    val term2 = withTimeout(3_000L) { harness.coordinator.executionState.first { it.status.isTerminal() } }
    assertEquals(AutomationExecutionStatus.FAILED, term2.status)
    assertEquals(AutomationFailureCategory.VERIFICATION_FAILED, term2.lastFailure?.category)
    assertEquals("Consequential uncertain tap must NEVER be retried", 1, tapAttempts)
    assertTrue(harness.execRepo.getDiagnostics(execId2).none { it.eventType == AutomationDiagnosticEventType.RETRY_STARTED })
  }

  @Test
  fun `diagnostic event enum preserves all 24 Milestone 5_1 entries plus Milestone 7 condition Milestone 9 script Milestone 10 visual and Milestone 11 wait recovery checkpoint events`() {
    assertEquals(49, AutomationDiagnosticEventType.entries.size)
    val required = setOf(
      AutomationDiagnosticEventType.EXECUTION_STARTED,
      AutomationDiagnosticEventType.VALIDATION_COMPLETED,
      AutomationDiagnosticEventType.ACTION_STARTED,
      AutomationDiagnosticEventType.TARGET_RESOLVED,
      AutomationDiagnosticEventType.SELECTOR_FALLBACK_USED,
      AutomationDiagnosticEventType.ACTION_SUCCEEDED,
      AutomationDiagnosticEventType.ACTION_FAILED,
      AutomationDiagnosticEventType.RETRY_STARTED,
      AutomationDiagnosticEventType.WAITING_STARTED,
      AutomationDiagnosticEventType.WAITING_COMPLETED,
      AutomationDiagnosticEventType.USER_CONFIRMATION_REQUESTED,
      AutomationDiagnosticEventType.USER_CONFIRMATION_APPROVED,
      AutomationDiagnosticEventType.USER_CONFIRMATION_DECLINED,
      AutomationDiagnosticEventType.EXECUTION_PAUSED,
      AutomationDiagnosticEventType.EXECUTION_RESUMED,
      AutomationDiagnosticEventType.EXECUTION_CANCELLED,
      AutomationDiagnosticEventType.EXECUTION_COMPLETED,
      AutomationDiagnosticEventType.CONSEQUENTIAL_ACTION_DETECTED,
      AutomationDiagnosticEventType.CONSEQUENTIAL_CONFIRMATION_REQUIRED,
      AutomationDiagnosticEventType.CONSEQUENTIAL_ACTION_APPROVED,
      AutomationDiagnosticEventType.CONSEQUENTIAL_ACTION_DECLINED,
      AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
      AutomationDiagnosticEventType.INTERACTION_METHOD_RECORDED,
      AutomationDiagnosticEventType.INTERACTION_VERIFICATION_FAILED,
      AutomationDiagnosticEventType.CONDITION_EVALUATION_STARTED,
      AutomationDiagnosticEventType.CONDITION_EVALUATION_COMPLETED,
      AutomationDiagnosticEventType.CONDITION_EVALUATION_FAILED,
      AutomationDiagnosticEventType.CONDITIONAL_BRANCH_SELECTED,
      AutomationDiagnosticEventType.CONDITIONAL_BRANCH_SKIPPED,
      AutomationDiagnosticEventType.CONDITIONAL_BLOCK_ENTERED,
      AutomationDiagnosticEventType.CONDITIONAL_BLOCK_COMPLETED,
      AutomationDiagnosticEventType.SCRIPT_EXECUTION_STARTED,
      AutomationDiagnosticEventType.SCRIPT_EXECUTION_COMPLETED,
      AutomationDiagnosticEventType.SCRIPT_EXECUTION_FAILED,
      AutomationDiagnosticEventType.VISUAL_OCR_CAPTURE_STARTED,
      AutomationDiagnosticEventType.VISUAL_OCR_TARGET_RESOLVED,
      AutomationDiagnosticEventType.VISUAL_OCR_CONFIRMATION_REQUIRED,
      AutomationDiagnosticEventType.VISUAL_OCR_FAILED,
      AutomationDiagnosticEventType.WAIT_CONDITION_STARTED,
      AutomationDiagnosticEventType.WAIT_CONDITION_SATISFIED,
      AutomationDiagnosticEventType.WAIT_CONDITION_TIMED_OUT,
      AutomationDiagnosticEventType.RECOVERY_DECISION_APPLIED,
      AutomationDiagnosticEventType.CHECKPOINT_RECORDED,
      AutomationDiagnosticEventType.CHECKPOINT_RESTORED,
    )
    assertTrue(AutomationDiagnosticEventType.entries.containsAll(required))
  }

  // -------------------- Test Helpers --------------------

  private data class TestHarness(
    val recordingRepo: RecordedActionRepository,
    val execRepo: InMemoryExecutionRepo,
    val switchGuard: DefaultProfileSwitchGuard,
    val port: FakePort,
    val coordinator: AutomationExecutionCoordinator,
  )

  private fun createHarness(): TestHarness {
    val recPersistence = InMemoryRecordingPersistence()
    val recordingRepo = RecordedActionRepository(recPersistence)
    val execRepo = InMemoryExecutionRepo()
    val switchGuard = DefaultProfileSwitchGuard()
    val profileManager = FakeProfileManager()
    val port = FakePort()
    val jsBridge = JavaScriptInspectionBridge(testDispatchers)
    val domInspector = FakeDomInspector()
    val reidentifier = ElementReidentifier(domInspector)
    val safetyGuard = AutomationSafetyGuard(profileManager)
    val executor = AutomationActionExecutor(domInspector, reidentifier, jsBridge, safetyGuard)
    val dispatcher = AutomationActionDispatcher(executor, safetyGuard)
    val coordinator = AutomationExecutionCoordinator(
      recordingRepository = recordingRepo,
      executionRepository = execRepo,
      safetyGuard = safetyGuard,
      dispatcher = dispatcher,
      domInspector = domInspector,
      switchGuard = switchGuard,
      dispatchers = testDispatchers,
    )
    coordinator.attachPortProvider(object : AutomationPortProvider {
      override fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort? =
        if (profileId == port.profileId && tabId == port.tabId) port else null
    })
    coordinator.onActiveTargetChanged("p1", "tab1", port.currentUrl)
    return TestHarness(recordingRepo, execRepo, switchGuard, port, coordinator)
  }

  private fun clickAction(seq: Int, selector: String, label: String): RecordedActionRecord =
    RecordedActionRecord(
      id = "act_$seq",
      recordingId = "rec",
      sequenceNumber = seq,
      actionType = RecordedActionType.CLICK,
      description = "Click $label",
      payload = RecordedActionPayload(pageUrl = "https://shop.example.com/page"),
      target = RecordedTargetMetadata(
        tagName = "button",
        elementCategory = "BUTTON",
        accessibleName = label,
        sanitizedText = label,
        primarySelector = SerializedSelector(SelectorType.ID.name, selector, 0.95f),
      ),
      timestampMillis = 1000L + seq,
    )

  private fun buildDraft(id: String, actions: List<RecordedActionRecord>): RecordingDraft =
    RecordingDraft(
      id = id,
      name = "Draft $id",
      profileId = "p1",
      sourceTabId = "tab1",
      startUrl = "https://shop.example.com/page",
      startTimestampMillis = 1000L,
      endTimestampMillis = 2000L,
      status = RecordingSessionStatus.COMPLETED,
      actionCount = actions.size,
      createdAtMillis = 1000L,
      updatedAtMillis = 2000L,
      actions = actions.map { it.copy(recordingId = id) },
    )

  private fun inspectJson(
    label: String,
    fingerprint: String,
    pageUrl: String = "https://shop.example.com/page",
  ): String = """
    {
      "frameAvailable": true, "syntaxValid": true, "matchCount": 1,
      "resolved": {
        "index": 0, "tagName": "button", "inputType": "button", "category": "BUTTON",
        "accessibleName": "$label", "visibleText": "$label",
        "pageUrl": "$pageUrl", "targetFingerprint": "$fingerprint",
        "visible": true, "enabled": true, "obscured": false, "sensitive": false,
        "bounds": {"x": 20, "y": 40, "width": 160, "height": 48}, "normX": 0.5, "normY": 0.4
      },
      "candidates": []
    }
  """.trimIndent()

  private class FakePort : AutomationWebViewPort {
    override val profileId: String = "p1"
    override val tabId: String = "tab1"
    override var currentUrl: String = "https://shop.example.com/page"
    override var navigationGeneration: Long = 1L
    override var isDestroyed: Boolean = false
    override val isJavaScriptEnabled: Boolean = true
    override val webViewInstanceId: String = "wv_1"
    override val isLoading: Boolean = false
    override var supportsNativeTap: Boolean = false
    var onNativeTap: () -> Boolean = { true }
    var scriptResponder: (String) -> String? = { """{"ok":true}""" }

    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      onResult(scriptResponder(script))
    }

    override fun dispatchNativeTap(normalizedX: Float, normalizedY: Float, onResult: (Boolean) -> Unit) {
      onResult(onNativeTap())
    }
  }

  private class FakeDomInspector : DomInspector {
    override val inspectedTree: Flow<List<InspectedElement>> = MutableStateFlow(emptyList())
    override val sessionState: StateFlow<InspectorSessionState> = MutableStateFlow(InspectorSessionState())
    override val formDirtyState: StateFlow<FormDirtyState> = MutableStateFlow(FormDirtyState())

    override suspend fun inspectCurrentPage(filter: DomInspectionFilter): AppResult<List<InspectedElement>> =
      AppResult.Success(emptyList())

    override suspend fun inspectPage(
      mode: InspectionMode,
      filter: DomInspectionFilter,
      limits: InspectionLimits,
      forceRefresh: Boolean,
    ): AppResult<DomInspectionResult> = error("unused")

    override suspend fun inspectSingleElement(
      query: SingleElementQuery,
      limits: InspectionLimits,
    ): AppResult<InspectedElement> = error("unused")

    override suspend fun inspectElementAtNormalizedPoint(
      normalizedX: Float,
      normalizedY: Float,
      limits: InspectionLimits,
    ): AppResult<ElementSelectionResolution> = error("unused")

    override suspend fun inspectRelativeElement(
      nodeId: String,
      direction: RelativeNodeDirection,
      childIndex: Int,
      limits: InspectionLimits,
    ): AppResult<ElementSelectionResolution> = error("unused")

    override suspend fun probeSelectors(
      selectors: List<ElementSelector>,
      frameId: String?,
      framePath: List<String>,
      timeoutMillis: Long,
    ): AppResult<List<SelectorProbeEntry>> {
      return AppResult.Success(
        selectors.map { SelectorProbeEntry(selector = it, matchCount = 1, isSyntaxValid = true, frameAvailable = true) }
      )
    }

    override suspend fun highlightElement(selector: ElementSelector): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun highlightInspectedElement(element: InspectedElement): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun clearHighlights() = Unit
  }

  private class FakeProfileManager : ProfileManager {
    private val defaultProfile = BrowserProfile(
      id = "p1",
      profileName = "Default",
      profileKey = "Default",
      avatarIcon = ProfileAvatarIcon.GLOBE,
      isDefault = true,
      isActive = true,
    )
    private val compat = ProfileCompatibilityStatus(true, "Supported")
    override val profiles: StateFlow<List<BrowserProfile>> = MutableStateFlow(listOf(defaultProfile))
    override val activeProfile: StateFlow<BrowserProfile?> = MutableStateFlow(defaultProfile)
    override val compatibilityStatus: StateFlow<ProfileCompatibilityStatus> = MutableStateFlow(compat)
    override val tabCountsByProfile: StateFlow<Map<String, Int>> = MutableStateFlow(mapOf("p1" to 1))

    override suspend fun initialize() = Unit
    override suspend fun getAllProfiles(): List<BrowserProfile> = listOf(defaultProfile)
    override suspend fun getProfile(profileId: String): BrowserProfile? = if (profileId == "p1") defaultProfile else null
    override suspend fun getActiveProfile(): BrowserProfile? = defaultProfile
    override suspend fun createProfile(
      profileName: String,
      description: String,
      avatarColor: Long,
      avatarIcon: ProfileAvatarIcon,
    ): AppResult<BrowserProfile> = error("unused")

    override suspend fun updateProfile(
      profileId: String,
      profileName: String,
      description: String,
      avatarColor: Long,
      avatarIcon: ProfileAvatarIcon,
    ): AppResult<BrowserProfile> = error("unused")

    override suspend fun deleteProfile(profileId: String): AppResult<Unit> = error("unused")
    override suspend fun activateProfile(profileId: String): AppResult<BrowserProfile> = error("unused")
    override fun checkCompatibility(): ProfileCompatibilityStatus = compat
    override suspend fun restoreProfileSession(profileId: String): AppResult<BrowserProfile> = error("unused")
    override suspend fun getProfileSessionStatus(profileId: String): ProfileSessionStatus = ProfileSessionStatus.ACTIVE
  }

  private class InMemoryRecordingPersistence : RecordingPersistenceRepository {
    private val sessions = MutableStateFlow<List<RecordingSessionEntity>>(emptyList())
    private val actions = MutableStateFlow<Map<String, List<RecordedActionEntity>>>(emptyMap())
    override fun observeAllSessions(): Flow<List<RecordingSessionEntity>> = sessions
    override fun observeSessionsForProfile(profileId: String): Flow<List<RecordingSessionEntity>> =
      sessions.map { it.filter { s -> s.profileId == profileId } }
    override fun observeSession(recordingId: String): Flow<RecordingSessionEntity?> =
      sessions.map { it.firstOrNull { s -> s.id == recordingId } }
    override fun observeActions(recordingId: String): Flow<List<RecordedActionEntity>> =
      actions.map { it[recordingId].orEmpty().sortedBy { a -> a.sequenceNumber } }
    override suspend fun getSession(recordingId: String): RecordingSessionEntity? =
      sessions.value.firstOrNull { it.id == recordingId }
    override suspend fun getActions(recordingId: String): List<RecordedActionEntity> =
      actions.value[recordingId].orEmpty().sortedBy { it.sequenceNumber }
    override suspend fun saveSessionWithActions(session: RecordingSessionEntity, actions: List<RecordedActionEntity>) {
      sessions.value = sessions.value.filterNot { it.id == session.id } + session
      this.actions.value = this.actions.value + (session.id to actions)
    }
    override suspend fun replaceActions(recordingId: String, actions: List<RecordedActionEntity>, updatedAtMillis: Long) {
      this.actions.value = this.actions.value + (recordingId to actions)
    }
    override suspend fun updateSessionMetadata(recordingId: String, name: String, description: String, updatedAtMillis: Long) = Unit
    override suspend fun deleteSession(recordingId: String) {
      sessions.value = sessions.value.filterNot { it.id == recordingId }
      actions.value = actions.value - recordingId
    }
    override suspend fun deleteSessionsForProfile(profileId: String) = Unit
  }

  private class InMemoryExecutionRepo : AutomationExecutionRepository {
    val sessions = linkedMapOf<String, AutomationResult>()
    val actionResultsByExec = linkedMapOf<String, MutableList<AutomationActionResult>>()
    val diagnosticsByExec = linkedMapOf<String, MutableList<AutomationDiagnosticEntry>>()
    override fun observeAllExecutions(limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(sessions.values.toList())
    override fun observeExecutionsForRecording(recordingId: String, limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(emptyList())
    override fun observeExecutionsForProfile(profileId: String, limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(emptyList())
    override fun observeActionResults(executionId: String): Flow<List<AutomationActionResult>> = MutableStateFlow(actionResultsByExec[executionId].orEmpty())
    override fun observeDiagnostics(executionId: String, limit: Int): Flow<List<AutomationDiagnosticEntry>> = MutableStateFlow(diagnosticsByExec[executionId].orEmpty())
    override suspend fun getExecutionWithResults(executionId: String): AutomationResult? = sessions[executionId]
    override suspend fun getDiagnostics(executionId: String, limit: Int): List<AutomationDiagnosticEntry> = diagnosticsByExec[executionId].orEmpty()
    override suspend fun saveExecutionSnapshot(result: AutomationResult) {
      sessions[result.executionId] = result
      actionResultsByExec[result.executionId] = result.actionResults.toMutableList()
    }
    override suspend fun saveActionResult(result: AutomationActionResult) {
      val list = actionResultsByExec.getOrPut(result.executionId) { mutableListOf() }
      list.removeAll { it.id == result.id }
      list.add(result)
    }
    override suspend fun recordDiagnostic(entry: AutomationDiagnosticEntry) {
      diagnosticsByExec.getOrPut(entry.executionId) { mutableListOf() }.add(entry)
    }
    override suspend fun deleteExecution(executionId: String) {
      sessions.remove(executionId)
      actionResultsByExec.remove(executionId)
      diagnosticsByExec.remove(executionId)
    }
  }
}
