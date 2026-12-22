package com.uab.automation

import com.uab.core.AppResult
import com.uab.core.UrlNormalizer
import com.uab.inspector.SelectorType
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileAvatarIcon
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileManager
import com.uab.profiles.ProfileSessionStatus
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecordingDraft
import com.uab.recorder.RecordingSessionStatus
import com.uab.recorder.SerializedSelector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationStateMachineAndSafetyTest {

  private class FakeProfileManager(
    profilesList: List<BrowserProfile>,
  ) : ProfileManager {
    private val map = profilesList.associateBy { it.id }.toMutableMap()
    private val compat = ProfileCompatibilityStatus(
      multiProfileSupported = true,
      fallbackStrategyDescription = "Supported",
    )
    override val profiles: StateFlow<List<BrowserProfile>> = MutableStateFlow(profilesList)
    override val activeProfile: StateFlow<BrowserProfile?> = MutableStateFlow(profilesList.firstOrNull())
    override val compatibilityStatus: StateFlow<ProfileCompatibilityStatus> = MutableStateFlow(compat)
    override val tabCountsByProfile: StateFlow<Map<String, Int>> = MutableStateFlow(emptyMap())

    override suspend fun initialize() = Unit
    override suspend fun getAllProfiles(): List<BrowserProfile> = map.values.toList()
    override suspend fun getProfile(profileId: String): BrowserProfile? = map[profileId]
    override suspend fun getActiveProfile(): BrowserProfile? = map.values.firstOrNull()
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

  private class StubPort(
    override val profileId: String = "p1",
    override val tabId: String = "t1",
    override val webViewInstanceId: String = "wv_1",
    override val currentUrl: String = "https://example.com/form",
    override val navigationGeneration: Long = 1L,
    override val isDestroyed: Boolean = false,
    override val isJavaScriptEnabled: Boolean = true,
    override val isLoading: Boolean = false,
    override val supportsNativeTap: Boolean = true,
  ) : AutomationWebViewPort {
    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) = onResult("null")
    override fun dispatchNativeTap(normalizedX: Float, normalizedY: Float, onResult: (Boolean) -> Unit) = onResult(true)
  }

  private val defaultProfile = BrowserProfile(
    id = "p1",
    profileName = "Default",
    profileKey = "Default",
    isDefault = true,
    isActive = true,
  )

  private fun draftOf(
    id: String,
    name: String,
    profileId: String = "p1",
    actions: List<RecordedActionRecord>,
  ): RecordingDraft = RecordingDraft(
    id = id,
    name = name,
    description = "",
    profileId = profileId,
    sourceTabId = "t1",
    startUrl = "https://example.com/form",
    startTimestampMillis = 1700000000L,
    endTimestampMillis = 1700001000L,
    status = RecordingSessionStatus.COMPLETED,
    actionCount = actions.size,
    createdAtMillis = 1700000000L,
    updatedAtMillis = 1700001000L,
    actions = actions,
  )

  private fun sampleAction(
    id: String = "a1",
    seq: Int = 1,
    type: RecordedActionType = RecordedActionType.CLICK,
    selector: String = "#submit-btn",
    selectorType: SelectorType = SelectorType.ID,
    description: String = "Click Next",
    payload: RecordedActionPayload = RecordedActionPayload(pageUrl = "https://example.com/form"),
    sensitive: Boolean = false,
  ): RecordedActionRecord = RecordedActionRecord(
    id = id,
    recordingId = "rec_1",
    sequenceNumber = seq,
    actionType = type,
    description = description,
    payload = payload,
    target = RecordedTargetMetadata(
      tagName = if (type == RecordedActionType.INPUT || type == RecordedActionType.TEXT_CHANGE) "input" else "button",
      elementCategory = if (type == RecordedActionType.INPUT || type == RecordedActionType.TEXT_CHANGE) "TEXT_INPUT" else "BUTTON",
      accessibleName = description,
      isSensitiveField = sensitive,
      primarySelector = SerializedSelector(
        type = selectorType.name,
        value = selector,
        confidence = 0.95f,
      ),
    ),
    timestampMillis = 1700000000L,
  )

  @Test
  fun `state machine permits all legal transitions and rejects illegal shortcuts`() {
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.IDLE, AutomationExecutionStatus.VALIDATING))
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.VALIDATING, AutomationExecutionStatus.INITIALIZING))
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.INITIALIZING, AutomationExecutionStatus.RUNNING))
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.RUNNING, AutomationExecutionStatus.WAITING))
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.WAITING, AutomationExecutionStatus.RUNNING))
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.RUNNING, AutomationExecutionStatus.PAUSING))
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.PAUSING, AutomationExecutionStatus.PAUSED))
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.PAUSED, AutomationExecutionStatus.RESUMING))
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.RESUMING, AutomationExecutionStatus.RUNNING))
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.RUNNING, AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION))
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION, AutomationExecutionStatus.RUNNING))
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.RUNNING, AutomationExecutionStatus.CANCELLING))
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.CANCELLING, AutomationExecutionStatus.CANCELLED))
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.RUNNING, AutomationExecutionStatus.COMPLETED))
    assertTrue(AutomationStateMachine.canTransition(AutomationExecutionStatus.COMPLETED, AutomationExecutionStatus.VALIDATING))

    // Illegal shortcuts
    assertFalse(AutomationStateMachine.canTransition(AutomationExecutionStatus.IDLE, AutomationExecutionStatus.RUNNING))
    assertFalse(AutomationStateMachine.canTransition(AutomationExecutionStatus.IDLE, AutomationExecutionStatus.PAUSED))
    assertFalse(AutomationStateMachine.canTransition(AutomationExecutionStatus.PAUSED, AutomationExecutionStatus.COMPLETED))
    assertFalse(AutomationStateMachine.canTransition(AutomationExecutionStatus.CANCELLING, AutomationExecutionStatus.RUNNING))
    assertTrue(AutomationStateMachine.validateTransition(AutomationExecutionStatus.IDLE, AutomationExecutionStatus.COMPLETED) is AppResult.Failure)
  }

  @Test
  fun `pre-execution validation rejects missing empty non-contiguous malformed selector sensitive input and disabled JS`() = runBlocking {
    val guard = AutomationSafetyGuard(FakeProfileManager(listOf(defaultProfile)))
    val config = AutomationExecutionConfig()

    // 1. Missing recording
    val missingReport = guard.validateRecordingForExecution(null, "rec_missing", "p1", "t1", StubPort(), config)
    assertFalse(missingReport.isValid)
    assertTrue(missingReport.blockingIssues.any { it.code == "RECORDING_NOT_FOUND" })

    // 2. Empty recording
    val emptyDraft = draftOf(id = "rec_empty", name = "Empty", actions = emptyList())
    val emptyReport = guard.validateRecordingForExecution(emptyDraft, "rec_empty", "p1", "t1", StubPort(), config)
    assertFalse(emptyReport.isValid)
    assertTrue(emptyReport.blockingIssues.any { it.code == "RECORDING_EMPTY" })

    // 3. Non-contiguous sequence numbers (must fail, never silently repair)
    val badSeqDraft = draftOf(
      id = "rec_seq",
      name = "Bad Seq",
      actions = listOf(sampleAction(id = "a1", seq = 1), sampleAction(id = "a2", seq = 3)),
    )
    val badSeqReport = guard.validateRecordingForExecution(badSeqDraft, "rec_seq", "p1", "t1", StubPort(), config)
    assertFalse(badSeqReport.isValid)
    assertTrue(badSeqReport.blockingIssues.any { it.code == "INVALID_SEQUENCE_NUMBER" })

    // 4. Unsupported schema version & malformed CSS selector
    val malformedAction = sampleAction(
      id = "a_bad",
      seq = 1,
      selector = "div[data-id='unterminated",
      selectorType = SelectorType.CSS,
      payload = RecordedActionPayload(schemaVersion = 99, pageUrl = "https://example.com"),
    )
    val malformedDraft = draftOf(id = "rec_bad", name = "Malformed", actions = listOf(malformedAction))
    val malformedReport = guard.validateRecordingForExecution(malformedDraft, "rec_bad", "p1", "t1", StubPort(), config)
    assertFalse(malformedReport.isValid)
    assertTrue(malformedReport.blockingIssues.any { it.code == "UNSUPPORTED_PAYLOAD_SCHEMA" })
    assertTrue(malformedReport.blockingIssues.any { it.code == "INVALID_SELECTOR_SYNTAX" })

    // 5. Sensitive password input blocked by default
    val sensitiveAction = sampleAction(
      id = "a_pw",
      seq = 1,
      type = RecordedActionType.TEXT_CHANGE,
      selector = "#password",
      description = "Type Password",
      payload = RecordedActionPayload(pageUrl = "https://example.com", inputText = "not-allowed"),
      sensitive = true,
    )
    val sensitiveDraft = draftOf(id = "rec_pw", name = "Password", actions = listOf(sensitiveAction))
    val sensitiveReport = guard.validateRecordingForExecution(sensitiveDraft, "rec_pw", "p1", "t1", StubPort(), config)
    assertFalse(sensitiveReport.isValid)
    assertTrue(sensitiveReport.blockingIssues.any { it.code == "SENSITIVE_INPUT_REJECTED" })

    // 6. Profile mismatch, Start Page, and JS disabled
    val validDraft = draftOf(id = "rec_ok", name = "Valid", actions = listOf(sampleAction()))
    val envReport = guard.validateRecordingForExecution(
      draft = validDraft,
      recordingId = "rec_ok",
      activeProfileId = "p_other",
      activeTabId = "t1",
      port = StubPort(currentUrl = UrlNormalizer.INTERNAL_HOME_URL, isJavaScriptEnabled = false),
      config = config,
    )
    assertFalse(envReport.isValid)
    assertTrue(envReport.blockingIssues.any { it.code == "PROFILE_MISMATCH" })
    assertTrue(envReport.blockingIssues.any { it.code == "INTERNAL_HOME_PAGE" })
    assertTrue(envReport.blockingIssues.any { it.code == "JAVASCRIPT_DISABLED" })

    // 7. Valid recording with FORM_SUBMIT passes validation with non-blocking confirmation warning
    val formDraft = draftOf(
      id = "rec_form",
      name = "Submit Form",
      actions = listOf(
        sampleAction(
          id = "a_form",
          seq = 1,
          type = RecordedActionType.FORM_SUBMIT,
          selector = "#checkout-form",
          description = "Submit checkout form",
          payload = RecordedActionPayload(pageUrl = "https://example.com/cart", formAction = "https://example.com/pay"),
        )
      ),
    )
    val formReport = guard.validateRecordingForExecution(formDraft, "rec_form", "p1", "t1", StubPort(), config)
    assertTrue(formReport.isValid)
    assertEquals(listOf(1), formReport.consequentialStepNumbers)
    assertTrue(formReport.warnings.any { it.code == "CONSEQUENTIAL_STEP_CONFIRMATION" })
  }

  @Test
  fun `retry policy and timeout policy enforce bounds exponential backoff and never retry uncertain consequential actions`() {
    val retryPolicy = AutomationRetryPolicy(maxRetries = 2, initialDelayMillis = 300L, backoffMultiplier = 2.0, maxDelayMillis = 1_000L)
    val transient = AutomationFailure(AutomationFailureCategory.ELEMENT_NOT_FOUND, "Missing", isRetryable = true)
    assertTrue(retryPolicy.shouldRetry(transient, attemptNumber = 0, isConsequentialAction = false, outcomeUncertain = false))
    assertTrue(retryPolicy.shouldRetry(transient, attemptNumber = 1, isConsequentialAction = false, outcomeUncertain = false))
    assertFalse(retryPolicy.shouldRetry(transient, attemptNumber = 2, isConsequentialAction = false, outcomeUncertain = false))

    val nonRetryable = AutomationFailure(AutomationFailureCategory.SELECTOR_INVALID, "Bad selector")
    assertFalse(retryPolicy.shouldRetry(nonRetryable, attemptNumber = 0, isConsequentialAction = false, outcomeUncertain = false))
    assertFalse(retryPolicy.shouldRetry(transient, attemptNumber = 0, isConsequentialAction = true, outcomeUncertain = true))

    assertEquals(300L, retryPolicy.delayForRetryAttempt(0))
    assertEquals(600L, retryPolicy.delayForRetryAttempt(1))
    assertEquals(1_000L, retryPolicy.delayForRetryAttempt(2))

    val timeoutDefaults = AutomationTimeoutPolicy()
    assertEquals(5_000L, timeoutDefaults.elementResolutionMillis)
    assertEquals(15_000L, timeoutDefaults.elementWaitMillis)
    assertEquals(10_000L, timeoutDefaults.standardActionMillis)
    assertEquals(30_000L, timeoutDefaults.pageNavigationMillis)
  }

  @Test
  fun `consequential action assessment and challenge text detection classify risks accurately`() {
    val guard = AutomationSafetyGuard(FakeProfileManager(listOf(defaultProfile)))

    val benignClick = sampleAction(description = "Open Details Tab", selector = "#details-tab")
    assertFalse(guard.assessConsequentialAction(benignClick).requiresConfirmation)

    val purchaseClick = sampleAction(description = "Place Order & Pay", selector = "#place-order")
    val purchaseAssessment = guard.assessConsequentialAction(purchaseClick)
    assertTrue(purchaseAssessment.requiresConfirmation)
    assertTrue(purchaseAssessment.riskReasons.isNotEmpty())

    assertNotNull(guard.detectChallengeText("Please complete reCAPTCHA to continue"))
    assertNotNull(guard.detectChallengeText("Enter your two-factor authenticator code"))
    assertNull(guard.detectChallengeText("Welcome to UAB documentation"))
  }

  @Test
  fun `execution result serializer round-trips cleanly redacts sensitive tokens and rejects bad schema version`() {
    val original = AutomationResult(
      executionId = "exec_99",
      recordingId = "rec_1",
      recordingName = "Checkout",
      profileId = "p1",
      tabId = "t1",
      startedAtMillis = 1000L,
      completedAtMillis = 2500L,
      finalStatus = "FAILED",
      totalActionCount = 1,
      successfulActionCount = 0,
      failedActionCount = 1,
      cancelledActionCount = 0,
      failureSummary = "Bearer secret_token_123456 failed",
      actionResults = listOf(
        AutomationActionResult(
          id = "r1",
          executionId = "exec_99",
          actionId = "a1",
          sequenceNumber = 1,
          actionType = "CLICK",
          actionDescription = "Click button",
          status = ActionExecutionStatus.FAILED,
          startedAtMillis = 1000L,
          endedAtMillis = 2500L,
          durationMillis = 1500L,
          errorCategory = AutomationFailureCategory.ELEMENT_NOT_FOUND,
          diagnosticMessage = "password=superSecretPassword99 was never typed",
        )
      ),
    )

    val serialized = AutomationResultSerializer.serializeResult(original)
    assertFalse(serialized.contains("secret_token_123456"))
    assertFalse(serialized.contains("superSecretPassword99"))

    val parsed = AutomationResultSerializer.deserializeResult(serialized)
    assertTrue(parsed is AppResult.Success)
    val value = (parsed as AppResult.Success).value
    assertEquals("exec_99", value.executionId)
    assertEquals(1, value.actionResults.size)

    val unsupported = AutomationResultSerializer.deserializeResult(
      """{"schemaVersion":99,"executionId":"x","recordingId":"r","recordingName":"n","profileId":"p","tabId":"t","startedAtMillis":1,"finalStatus":"FAILED","totalActionCount":0,"successfulActionCount":0,"failedActionCount":0,"cancelledActionCount":0}"""
    )
    assertTrue(unsupported is AppResult.Failure)
  }
}
