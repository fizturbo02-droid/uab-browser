package com.uab.automation

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.extraction.UabVariable
import com.uab.extraction.VariableDataType
import com.uab.extraction.VariableManager
import com.uab.extraction.VariableScope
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
import com.uab.recorder.SerializedSelector
import com.uab.storage.entities.ExtractionDefinitionEntity
import com.uab.storage.entities.ExtractionFieldEntity
import com.uab.storage.entities.ExtractionRecordEntity
import com.uab.storage.entities.ExtractionRunEntity
import com.uab.storage.entities.ExtractionVariableEntity
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.repository.ExtractionPersistenceRepository
import com.uab.storage.repository.RecordingPersistenceRepository
import com.uab.workflow.CompiledWorkflowPlan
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
class Milestone11RecoveryAndCheckpointTest {

  private val testDispatchers = object : DispatcherProvider {
    override val io: CoroutineDispatcher = Dispatchers.Default
    override val default: CoroutineDispatcher = Dispatchers.Default
    override val main: CoroutineDispatcher = Dispatchers.Default
  }

  private val fastConfig = AutomationExecutionConfig(
    timeoutPolicy = AutomationTimeoutPolicy(
      elementResolutionMillis = 1_500L,
      elementWaitMillis = 1_500L,
      standardActionMillis = 1_500L,
      pageNavigationMillis = 1_500L,
      pollIntervalMillis = 25L,
    ),
    retryPolicy = AutomationRetryPolicy(
      maxRetries = 2,
      initialDelayMillis = 15L,
      backoffMultiplier = 2.0,
      maxDelayMillis = 80L,
    ),
  )

  @Test
  fun `bounded retries apply exponential backoff, re-resolve targets fresh, and stop at retry limit`() = runBlocking {
    val harness = createHarness()
    var probeCalls = 0
    harness.domInspector.probeOverride = {
      probeCalls++
      // First 2 probes fail (not found); 3rd probe succeeds!
      if (probeCalls <= 2) 0 else 1
    }
    harness.port.scriptResponder = { script ->
      when {
        script.contains("targetFingerprint: computeTargetFingerprint") ->
          inspectJson("Refresh List", "main|button|||refresh-btn||||Refresh List")
        script.contains("__uabClickProbe") && script.contains("addEventListener") ->
          """{"ok":true,"probeInstalled":true,"probeId":"p1"}"""
        script.contains("__uabClickProbe") ->
          """{"ok":true,"probeInstalled":true,"reachedTarget":true,"urlChanged":false,"stateChanged":true,"clickIsTrusted":true}"""
        else -> """{"ok":true,"verified":true,"message":"Clicked"}"""
      }
    }

    val retryCfg = StepRecoveryConfig(
      maxRetries = 2,
      initialBackoffMillis = 20L,
      backoffMultiplier = 2.0,
      maxBackoffMillis = 100L,
      failurePolicy = RecoveryFailurePolicy.STOP,
      reResolveBeforeRetry = true,
    )
    assertEquals(20L, retryCfg.toRetryPolicy().delayForRetryAttempt(0))
    assertEquals(40L, retryCfg.toRetryPolicy().delayForRetryAttempt(1))
    assertEquals(80L, retryCfg.toRetryPolicy().delayForRetryAttempt(2))

    val rec = recording(
      id = "rec-retry-ok",
      actions = listOf(clickAction(1, "#refresh-btn", "Refresh List", recoveryConfig = retryCfg)),
    )
    harness.recordingRepo.saveRecordingDraft(rec)

    val execId = (harness.coordinator.startRecordingExecution(rec.id, "profile_1", "tab_1", fastConfig) as AppResult.Success).value
    val finalState = awaitTerminal(harness.coordinator)

    assertEquals(AutomationExecutionStatus.COMPLETED, finalState.status)
    assertEquals(3, probeCalls) // 1 initial + 2 retries with fresh re-resolution
    assertEquals(2, finalState.actionResults.first().retryCount)
    val retries = harness.execRepo.getDiagnostics(execId).filter { it.eventType == AutomationDiagnosticEventType.RETRY_STARTED }
    assertEquals(2, retries.size)
  }

  @Test
  fun `navigation change mid-retry aborts automatic retry and consequential actions are never auto-retried`() = runBlocking {
    val harness = createHarness()
    val recovery = AutomationRecoveryEngine(harness.safetyGuard)
    val ctx = AutomationContext(
      executionId = "exec-1",
      recordingId = "rec-1",
      recordingName = "Test",
      profileId = "profile_1",
      tabId = "tab_1",
      webViewInstanceId = "wv_1",
      currentPageUrl = "https://shop.example.com/cart",
      currentActionIndex = 0,
      startedAtMillis = 1L,
      status = AutomationExecutionStatus.RUNNING,
    )

    // 1. Navigation change detected -> retry aborted
    harness.port.navigationGeneration = 5L
    val navDecision = recovery.evaluateRetry(
      action = clickAction(1, "#load-more", "Load More"),
      failure = AutomationFailure(AutomationFailureCategory.ELEMENT_NOT_FOUND, "Not found", isRetryable = true),
      attemptCountSoFar = 0,
      isConsequential = false,
      outcomeUncertain = false,
      hasActiveConfirmationGrant = false,
      stepConfig = StepRecoveryConfig(maxRetries = 3),
      context = ctx,
      port = harness.port,
      stepStartNavGen = 4L,
      activeProfileId = "profile_1",
      activeTabId = "tab_1",
    )
    assertTrue("Navigation change must block retry", navDecision is RetryDecision.DoNotRetry && navDecision.blockedBySafetyPolicy)

    // 2. Consequential / uncertain action -> NEVER automatically retried
    val consequentialDecision = recovery.evaluateRetry(
      action = clickAction(2, "#buy-now", "Buy Now"),
      failure = AutomationFailure(AutomationFailureCategory.TIMEOUT, "Timed out", isRetryable = true),
      attemptCountSoFar = 0,
      isConsequential = true,
      outcomeUncertain = true,
      hasActiveConfirmationGrant = true,
      stepConfig = StepRecoveryConfig(maxRetries = 3),
      context = ctx,
      port = harness.port,
      stepStartNavGen = 5L,
      activeProfileId = "profile_1",
      activeTabId = "tab_1",
    )
    assertTrue("Consequential uncertain action must NEVER be retried", consequentialDecision is RetryDecision.DoNotRetry && consequentialDecision.blockedBySafetyPolicy)

    // 3. Consequential action cannot be auto-skipped by SKIP policy (downgraded to STOP)
    val downgradeDecision = recovery.evaluateFailurePolicy(
      action = clickAction(2, "#buy-now", "Buy Now"),
      failure = AutomationFailure(AutomationFailureCategory.ELEMENT_NOT_FOUND, "Missing", isRetryable = false),
      isConsequential = true,
      stepConfig = StepRecoveryConfig(failurePolicy = RecoveryFailurePolicy.SKIP),
    )
    assertTrue(downgradeDecision is RecoveryDecision.Stop)
    assertEquals(RecoveryFailurePolicy.SKIP, (downgradeDecision as RecoveryDecision.Stop).downgradedFromPolicy)
  }

  @Test
  fun `SKIP policy skips safe failing step preserving failure history and continues execution`() = runBlocking {
    val harness = createHarness()
    harness.domInspector.probeOverride = { selector ->
      if (selector.contains("optional-banner")) 0 else 1
    }
    harness.port.scriptResponder = { script ->
      when {
        script.contains("targetFingerprint: computeTargetFingerprint") ->
          inspectJson("Next Page", "main|button|||next-btn||||Next Page")
        script.contains("__uabClickProbe") && script.contains("addEventListener") ->
          """{"ok":true,"probeInstalled":true,"probeId":"p1"}"""
        script.contains("__uabClickProbe") ->
          """{"ok":true,"probeInstalled":true,"reachedTarget":true,"urlChanged":false,"stateChanged":true,"clickIsTrusted":true}"""
        else -> """{"ok":true,"verified":true,"message":"Clicked"}"""
      }
    }

    val skipCfg = StepRecoveryConfig(maxRetries = 0, failurePolicy = RecoveryFailurePolicy.SKIP)
    val rec = recording(
      id = "rec-skip-safe",
      actions = listOf(
        clickAction(1, "#optional-banner", "Dismiss Banner", recoveryConfig = skipCfg),
        clickAction(2, "#next-btn", "Next Page"),
      ),
    )
    harness.recordingRepo.saveRecordingDraft(rec)

    val execId = (harness.coordinator.startRecordingExecution(rec.id, "profile_1", "tab_1", fastConfig) as AppResult.Success).value
    val finalState = awaitTerminal(harness.coordinator)

    assertEquals(AutomationExecutionStatus.COMPLETED, finalState.status)
    assertEquals(1, finalState.skippedActionCount)
    assertEquals(1, finalState.successfulActionCount)
    val step1 = finalState.actionResults[0]
    assertEquals(ActionExecutionStatus.SKIPPED, step1.status)
    assertEquals(AutomationFailureCategory.ELEMENT_NOT_FOUND, step1.errorCategory)
    assertTrue(step1.diagnosticMessage.contains("Skipped safe non-consequential step"))
    assertTrue(harness.execRepo.getDiagnostics(execId).any { it.eventType == AutomationDiagnosticEventType.RECOVERY_DECISION_APPLIED })
  }

  @Test
  fun `PAUSE_FOR_USER recovery policy pauses on failure and completes cleanly after user resumes`() = runBlocking {
    val harness = createHarness()
    var elementAvailable = false
    harness.domInspector.probeOverride = { if (elementAvailable) 1 else 0 }
    harness.port.scriptResponder = { script ->
      when {
        script.contains("targetFingerprint: computeTargetFingerprint") ->
          inspectJson("Continue", "main|button|||continue-btn||||Continue")
        script.contains("__uabClickProbe") && script.contains("addEventListener") ->
          """{"ok":true,"probeInstalled":true,"probeId":"p1"}"""
        script.contains("__uabClickProbe") ->
          """{"ok":true,"probeInstalled":true,"reachedTarget":true,"urlChanged":false,"stateChanged":true,"clickIsTrusted":true}"""
        else -> """{"ok":true,"verified":true,"message":"Clicked"}"""
      }
    }

    val pauseCfg = StepRecoveryConfig(maxRetries = 0, failurePolicy = RecoveryFailurePolicy.PAUSE_FOR_USER)
    val rec = recording(
      id = "rec-pause-recover",
      actions = listOf(clickAction(1, "#continue-btn", "Continue", recoveryConfig = pauseCfg)),
    )
    harness.recordingRepo.saveRecordingDraft(rec)

    harness.coordinator.startRecordingExecution(rec.id, "profile_1", "tab_1", fastConfig)
    val pausedState = withTimeout(5_000L) {
      harness.coordinator.executionState.first { it.status == AutomationExecutionStatus.PAUSED }
    }
    assertNotNull(pausedState.lastRecoveryDecision)

    // User fixes page state so target appears, then taps Resume
    elementAvailable = true
    assertTrue(harness.coordinator.resume() is AppResult.Success)
    val finalState = awaitTerminal(harness.coordinator)
    assertEquals(AutomationExecutionStatus.COMPLETED, finalState.status)
    assertEquals(1, finalState.successfulActionCount)
  }

  @Test
  fun `checkpoints record non-sensitive variables, resume from exact step without replaying completed consequential actions, and enforce revision script profile and session integrity`() = runBlocking {
    val harness = createHarness()
    val executedSteps = mutableListOf<String>()
    var failStep3 = true

    harness.domInspector.probeOverride = { selector ->
      if (selector.contains("step3-btn") && failStep3) 0 else 1
    }
    harness.port.scriptResponder = { script ->
      when {
        script.contains("targetFingerprint: computeTargetFingerprint") -> {
          when {
            script.contains("step1-btn") -> {
              executedSteps += "step1"
              inspectJson("Open Cart", "main|button|||step1-btn||||Open Cart")
            }
            script.contains("step2-pay") -> {
              executedSteps += "step2_consequential"
              inspectJson("Buy Now", "main|button|||step2-pay||||Buy Now")
            }
            else -> {
              executedSteps += "step3"
              inspectJson("Download Receipt", "main|button|||step3-btn||||Download Receipt")
            }
          }
        }
        script.contains("__uabClickProbe") && script.contains("addEventListener") ->
          """{"ok":true,"probeInstalled":true,"probeId":"p1"}"""
        script.contains("__uabClickProbe") ->
          """{"ok":true,"probeInstalled":true,"reachedTarget":true,"urlChanged":false,"stateChanged":true,"clickIsTrusted":true}"""
        else -> """{"ok":true,"verified":true,"message":"Clicked"}"""
      }
    }

    val step1 = clickAction(1, "#step1-btn", "Open Cart", actionId = "act-1")
    val step2Consequential = clickAction(2, "#step2-pay", "Buy Now", actionId = "act-2")
    val step3 = clickAction(3, "#step3-btn", "Download Receipt", actionId = "act-3", recoveryConfig = StepRecoveryConfig(maxRetries = 0))

    val plan = CompiledWorkflowPlan(
      workflowId = "wf-long-1",
      workflowName = "Checkout Flow",
      profileId = "profile_1",
      sourceRevision = 3,
      compiledAtMillis = 1_000L,
      compiledActions = listOf(step1, step2Consequential, step3),
      sourceNodeIdToActionIndices = emptyMap(),
      warnings = emptyList(),
      compilationFingerprint = "fp_rev3_abc",
    )
    val scriptFps = mapOf("script-1" to "sha256_script_v1")

    // Start run #1 -> step1 succeeds -> step2 requires consequential confirmation -> approve -> step3 fails
    val run1Res = harness.coordinator.startCompiledPlanExecution(
      plan = plan,
      profileId = "profile_1",
      tabId = "tab_1",
      config = fastConfig,
      scriptFingerprints = scriptFps,
    )
    assertTrue(run1Res is AppResult.Success)
    val run1ExecId = (run1Res as AppResult.Success).value

    // Inject one non-sensitive variable into execution scope while waiting for consequential confirmation
    harness.variableManager.setExecutionVariable(
      executionId = run1ExecId,
      profileId = "profile_1",
      name = "order_total",
      valueJson = "\"49.99\"",
      scope = VariableScope.EXECUTION,
    )

    withTimeout(5_000L) {
      harness.coordinator.executionState.first { it.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION }
    }
    assertTrue(harness.coordinator.approvePendingConfirmation() is AppResult.Success)

    val run1Final = awaitTerminal(harness.coordinator)
    assertEquals(AutomationExecutionStatus.FAILED, run1Final.status)

    // Verify in-session checkpoint was captured right after step 2 (nextActionIndex == 2)
    val checkpoint = harness.coordinator.checkpointManager.getLatestCheckpointForWorkflow("wf-long-1", "profile_1", "tab_1")
    assertNotNull("Checkpoint must exist after step 2 completed", checkpoint)
    assertEquals(2, checkpoint!!.nextActionIndex)
    assertTrue("act-2" in checkpoint.completedConsequentialActionIds)
    assertTrue(checkpoint.restorableVariables.any { it.name == "order_total" && it.valueJson == "\"49.99\"" })

    // Security & integrity rejections:
    // A. Workflow revision changed -> rejected
    val revChangedPlan = plan.copy(sourceRevision = 4)
    val revFail = harness.coordinator.resumeFromCheckpoint(checkpoint.checkpointId, revChangedPlan, scriptFps, "profile_1", "tab_1", fastConfig)
    assertTrue(revFail is AppResult.Failure && revFail.error.message.contains("WORKFLOW_REVISION_MISMATCH"))

    // B. Compilation fingerprint changed -> rejected
    val fpChangedPlan = plan.copy(compilationFingerprint = "fp_rev3_MODIFIED")
    val fpFail = harness.coordinator.resumeFromCheckpoint(checkpoint.checkpointId, fpChangedPlan, scriptFps, "profile_1", "tab_1", fastConfig)
    assertTrue(fpFail is AppResult.Failure && fpFail.error.message.contains("COMPILATION_FINGERPRINT_MISMATCH"))

    // C. Script fingerprint changed -> rejected
    val scriptFail = harness.coordinator.resumeFromCheckpoint(checkpoint.checkpointId, plan, mapOf("script-1" to "sha256_script_v2"), "profile_1", "tab_1", fastConfig)
    assertTrue(scriptFail is AppResult.Failure && scriptFail.error.message.contains("SCRIPT_FINGERPRINT_MISMATCH"))

    // D. Different profile -> rejected
    val profileFail = harness.coordinator.resumeFromCheckpoint(checkpoint.checkpointId, plan, scriptFps, "profile_2", "tab_1", fastConfig)
    assertTrue(profileFail is AppResult.Failure && profileFail.error.message.contains("PROFILE_MISMATCH"))

    // E. Different tab / WebView instance -> rejected
    val tabFail = harness.coordinator.resumeFromCheckpoint(checkpoint.checkpointId, plan, scriptFps, "profile_1", "tab_other", fastConfig)
    assertTrue(tabFail is AppResult.Failure && (tabFail.error.message.contains("TAB_OR_WEBVIEW_MISMATCH") || tabFail.error.message.contains("WEBVIEW_DESTROYED")))

    // F. Different browser session (process death / new session manager) -> rejected
    val newSessionManager = ExecutionCheckpointManager(browserSessionId = "session_after_restart")
    val sessionCheck = newSessionManager.validateForRecovery(checkpoint.checkpointId, plan, scriptFps, "profile_1", "tab_1", harness.port)
    assertTrue(sessionCheck is CheckpointValidationResult.Rejected)

    // G. Valid recovery: step 3 now available -> resumes strictly at step 3 without replaying step1 or step2_consequential!
    failStep3 = false
    executedSteps.clear()
    val resumeRes = harness.coordinator.resumeFromCheckpoint(checkpoint.checkpointId, plan, scriptFps, "profile_1", "tab_1", fastConfig)
    assertTrue("Valid checkpoint resume must succeed", resumeRes is AppResult.Success)
    val resumeExecId = (resumeRes as AppResult.Success).value
    val run2Final = awaitTerminal(harness.coordinator)

    assertEquals(AutomationExecutionStatus.COMPLETED, run2Final.status)
    assertEquals("Only step 3 should execute after checkpoint resume; step 1 and consequential step 2 must NEVER replay", listOf("step3"), executedSteps)
    assertTrue(harness.execRepo.getDiagnostics(resumeExecId).any { it.eventType == AutomationDiagnosticEventType.CHECKPOINT_RESTORED })
    // Checkpoint cleared upon full completion
    assertNull(harness.coordinator.checkpointManager.getLatestCheckpointForWorkflow("wf-long-1", "profile_1", "tab_1"))
  }

  @Test
  fun `checkpoint manager strictly excludes sensitive variables and blocks consequential action replay`() {
    val mgr = ExecutionCheckpointManager(browserSessionId = "sess_1")
    val ctx = AutomationContext(
      executionId = "e1",
      recordingId = "workflow:wf1",
      recordingName = "WF",
      profileId = "profile_1",
      tabId = "tab_1",
      webViewInstanceId = "wv_1",
      currentPageUrl = "https://example.com/pay?token=secret123",
      currentActionIndex = 1,
      startedAtMillis = 1L,
      status = AutomationExecutionStatus.RUNNING,
    )
    val wfCtx = WorkflowCheckpointContext("wf1", "WF", 1, "fp_1")
    val vars = listOf(
      UabVariable(id = "v1", name = "item_count", dataType = VariableDataType.NUMBER, valueJson = "3", scope = VariableScope.EXECUTION, executionId = "e1", profileId = "profile_1", source = "ext", description = "", createdAtMillis = 1L, updatedAtMillis = 1L),
      UabVariable(id = "v2", name = "user_password", dataType = VariableDataType.STRING, valueJson = "\"hunter2\"", scope = VariableScope.EXECUTION, executionId = "e1", profileId = "profile_1", source = "ext", description = "", createdAtMillis = 1L, updatedAtMillis = 1L),
      UabVariable(id = "v3", name = "session_note", dataType = VariableDataType.STRING, valueJson = "\"Bearer eyJhbGciOiJIUzI1NiJ9.aaa.bbb\"", scope = VariableScope.EXECUTION, executionId = "e1", profileId = "profile_1", source = "ext", description = "", createdAtMillis = 1L, updatedAtMillis = 1L),
    )

    val chk = mgr.recordCheckpoint(
      context = ctx,
      workflowContext = wfCtx,
      nextActionIndex = 0, // intentionally points back to index 0 where completed consequential act-1 sits
      totalActions = 2,
      completedActionIds = setOf("act-1"),
      completedConsequentialActionIds = setOf("act-1"),
      completedConditionBlocks = emptySet(),
      actionResults = emptyList(),
      executionVariables = vars,
    )

    assertEquals(listOf("item_count"), chk.restorableVariables.map { it.name })
    assertFalse("Sanitized URL must not expose raw token", chk.lastPageUrl.contains("secret123"))

    val plan = CompiledWorkflowPlan(
      workflowId = "wf1",
      workflowName = "WF",
      profileId = "profile_1",
      sourceRevision = 1,
      compiledAtMillis = 1L,
      compiledActions = listOf(
        clickAction(1, "#pay", "Buy Now", actionId = "act-1"),
        clickAction(2, "#done", "Done", actionId = "act-2"),
      ),
      sourceNodeIdToActionIndices = emptyMap(),
      warnings = emptyList(),
      compilationFingerprint = "fp_1",
    )
    val port = FakePort()
    val validation = mgr.validateForRecovery(chk.checkpointId, plan, emptyMap(), "profile_1", "tab_1", port)
    assertTrue(validation is CheckpointValidationResult.Rejected)
    assertEquals(CheckpointRejectionCode.CONSEQUENTIAL_REPLAY_BLOCKED, (validation as CheckpointValidationResult.Rejected).code)
  }

  // -------------------- Test Harness & Fakes --------------------

  private data class Harness(
    val recordingRepo: RecordedActionRepository,
    val execRepo: InMemoryExecRepo,
    val variableManager: VariableManager,
    val safetyGuard: AutomationSafetyGuard,
    val domInspector: FakeDomInspector,
    val port: FakePort,
    val coordinator: AutomationExecutionCoordinator,
  )

  private fun createHarness(): Harness {
    val recRepo = RecordedActionRepository(InMemoryRecPersistence())
    val execRepo = InMemoryExecRepo()
    val varMgr = VariableManager(InMemoryExtPersistence())
    val profileMgr = FakeProfileManager()
    val safetyGuard = AutomationSafetyGuard(profileMgr)
    val domInspector = FakeDomInspector()
    val jsBridge = JavaScriptInspectionBridge(testDispatchers)
    val executor = AutomationActionExecutor(
      domInspector = domInspector,
      elementReidentifier = ElementReidentifier(domInspector),
      jsBridge = jsBridge,
      safetyGuard = safetyGuard,
      variableManager = varMgr,
    )
    val dispatcher = AutomationActionDispatcher(
      executor = executor,
      safetyGuard = safetyGuard,
      recoveryEngine = AutomationRecoveryEngine(safetyGuard),
    )
    val coordinator = AutomationExecutionCoordinator(
      recordingRepository = recRepo,
      executionRepository = execRepo,
      safetyGuard = safetyGuard,
      dispatcher = dispatcher,
      domInspector = domInspector,
      switchGuard = DefaultProfileSwitchGuard(),
      dispatchers = testDispatchers,
      variableManager = varMgr,
      checkpointManager = ExecutionCheckpointManager(browserSessionId = "test_session_1"),
    )
    val port = FakePort()
    coordinator.attachPortProvider(object : AutomationPortProvider {
      override fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort? =
        if (profileId == port.profileId && tabId == port.tabId) port else null
    })
    coordinator.onActiveTargetChanged("profile_1", "tab_1", port.currentUrl)
    return Harness(recRepo, execRepo, varMgr, safetyGuard, domInspector, port, coordinator)
  }

  private suspend fun awaitTerminal(coordinator: AutomationExecutionCoordinator): AutomationExecutionState =
    withTimeout(6_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }

  private fun clickAction(
    seq: Int,
    css: String,
    label: String,
    actionId: String = "act-$seq",
    recoveryConfig: StepRecoveryConfig? = null,
  ) = RecordedActionRecord(
    id = actionId,
    recordingId = "rec-1",
    sequenceNumber = seq,
    timestampMillis = 1_000L + seq,
    actionType = RecordedActionType.CLICK,
    description = "Click $label",
    target = RecordedTargetMetadata(
      tagName = "button",
      elementCategory = "BUTTON",
      accessibleName = label,
      primarySelector = SerializedSelector(SelectorType.CSS.name, css, 0.95f),
    ),
    payload = RecordedActionPayload(
      recoveryPolicyConfigJson = recoveryConfig?.let { WaitAndRecoveryCodec.encodeRecoveryConfig(it) },
    ),
  )

  private fun recording(id: String, actions: List<RecordedActionRecord>) = RecordingDraft(
    id = id,
    name = "Test $id",
    description = "",
    profileId = "profile_1",
    sourceTabId = "tab_1",
    startTimestampMillis = 1_000L,
    endTimestampMillis = 2_000L,
    status = RecordingSessionStatus.COMPLETED,
    actionCount = actions.size,
    createdAtMillis = 1_000L,
    updatedAtMillis = 2_000L,
    actions = actions.map { it.copy(recordingId = id) },
  )

  private fun inspectJson(label: String, fp: String) =
    """{"frameAvailable":true,"syntaxValid":true,"matchCount":1,"resolved":{"index":0,"tagName":"button","inputType":"button","category":"BUTTON","accessibleName":"$label","visibleText":"$label","pageUrl":"https://shop.example.com/cart","targetFingerprint":"$fp","visible":true,"enabled":true,"obscured":false,"sensitive":false,"bounds":{"x":20,"y":40,"width":140,"height":44},"normX":0.3,"normY":0.4},"candidates":[]}"""

  private class FakePort(
    override val profileId: String = "profile_1",
    override val tabId: String = "tab_1",
    override val webViewInstanceId: String = "wv_1",
  ) : AutomationWebViewPort {
    override var currentUrl: String = "https://shop.example.com/cart"
    override var navigationGeneration: Long = 1L
    override var isDestroyed: Boolean = false
    override val isJavaScriptEnabled: Boolean = true
    override var isLoading: Boolean = false
    override val supportsNativeTap: Boolean = true
    var scriptResponder: (String) -> String? = { """{"ok":true}""" }

    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      onResult(scriptResponder(script))
    }

    override fun dispatchNativeTap(normalizedX: Float, normalizedY: Float, onResult: (Boolean) -> Unit) {
      onResult(!isDestroyed)
    }
  }

  private class FakeDomInspector : DomInspector {
    var probeOverride: (String) -> Int = { 1 }
    override val inspectedTree: Flow<List<InspectedElement>> = MutableStateFlow(emptyList())
    override val sessionState: StateFlow<InspectorSessionState> = MutableStateFlow(InspectorSessionState())
    override val formDirtyState: StateFlow<FormDirtyState> = MutableStateFlow(FormDirtyState())
    override suspend fun inspectCurrentPage(filter: DomInspectionFilter): AppResult<List<InspectedElement>> = AppResult.Success(emptyList())
    override suspend fun inspectPage(mode: InspectionMode, filter: DomInspectionFilter, limits: InspectionLimits, forceRefresh: Boolean): AppResult<DomInspectionResult> = error("unused")
    override suspend fun inspectSingleElement(query: SingleElementQuery, limits: InspectionLimits): AppResult<InspectedElement> = error("unused")
    override suspend fun inspectElementAtNormalizedPoint(normalizedX: Float, normalizedY: Float, limits: InspectionLimits): AppResult<ElementSelectionResolution> = error("unused")
    override suspend fun inspectRelativeElement(nodeId: String, direction: RelativeNodeDirection, childIndex: Int, limits: InspectionLimits): AppResult<ElementSelectionResolution> = error("unused")
    override suspend fun probeSelectors(selectors: List<ElementSelector>, frameId: String?, framePath: List<String>, timeoutMillis: Long): AppResult<List<SelectorProbeEntry>> =
      AppResult.Success(selectors.map { SelectorProbeEntry(it, matchCount = probeOverride(it.value), isSyntaxValid = true, frameAvailable = true) })
    override suspend fun highlightElement(selector: ElementSelector): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun highlightInspectedElement(element: InspectedElement): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun clearHighlights() = Unit
  }

  private class FakeProfileManager : ProfileManager {
    private val p1 = BrowserProfile("profile_1", "Personal", "Personal", avatarIcon = ProfileAvatarIcon.GLOBE, isDefault = true, isActive = true)
    private val p2 = BrowserProfile("profile_2", "Work", "Work", avatarIcon = ProfileAvatarIcon.WORK, isDefault = false, isActive = false)
    private val compat = ProfileCompatibilityStatus(true, "Supported")
    override val profiles: StateFlow<List<BrowserProfile>> = MutableStateFlow(listOf(p1, p2))
    override val activeProfile: StateFlow<BrowserProfile?> = MutableStateFlow(p1)
    override val compatibilityStatus: StateFlow<ProfileCompatibilityStatus> = MutableStateFlow(compat)
    override val tabCountsByProfile: StateFlow<Map<String, Int>> = MutableStateFlow(mapOf("profile_1" to 1, "profile_2" to 1))
    override suspend fun initialize() = Unit
    override suspend fun getAllProfiles(): List<BrowserProfile> = listOf(p1, p2)
    override suspend fun getProfile(profileId: String): BrowserProfile? = listOf(p1, p2).firstOrNull { it.id == profileId }
    override suspend fun getActiveProfile(): BrowserProfile? = p1
    override suspend fun createProfile(profileName: String, description: String, avatarColor: Long, avatarIcon: ProfileAvatarIcon): AppResult<BrowserProfile> = AppResult.Success(p1)
    override suspend fun updateProfile(profileId: String, profileName: String, description: String, avatarColor: Long, avatarIcon: ProfileAvatarIcon): AppResult<BrowserProfile> = AppResult.Success(p1)
    override suspend fun deleteProfile(profileId: String): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun activateProfile(profileId: String): AppResult<BrowserProfile> = AppResult.Success(p1)
    override fun checkCompatibility(): ProfileCompatibilityStatus = compat
    override suspend fun restoreProfileSession(profileId: String): AppResult<BrowserProfile> = AppResult.Success(p1)
    override suspend fun getProfileSessionStatus(profileId: String): ProfileSessionStatus = ProfileSessionStatus.ACTIVE
  }

  private class InMemoryRecPersistence : RecordingPersistenceRepository {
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

  private class InMemoryExecRepo : AutomationExecutionRepository {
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

  private class InMemoryExtPersistence : ExtractionPersistenceRepository {
    private val defs = MutableStateFlow<List<ExtractionDefinitionEntity>>(emptyList())
    private val fields = MutableStateFlow<Map<String, List<ExtractionFieldEntity>>>(emptyMap())
    private val runs = MutableStateFlow<List<ExtractionRunEntity>>(emptyList())
    private val records = MutableStateFlow<Map<String, List<ExtractionRecordEntity>>>(emptyMap())
    private val vars = MutableStateFlow<List<ExtractionVariableEntity>>(emptyList())

    override fun observeAllDefinitions(): Flow<List<ExtractionDefinitionEntity>> = defs
    override fun observeDefinitionsForProfile(profileId: String): Flow<List<ExtractionDefinitionEntity>> =
      defs.map { list -> list.filter { it.profileId == profileId || it.profileId == null } }
    override suspend fun getDefinition(definitionId: String): ExtractionDefinitionEntity? =
      defs.value.firstOrNull { it.id == definitionId }
    override fun observeFields(definitionId: String): Flow<List<ExtractionFieldEntity>> =
      fields.map { it[definitionId].orEmpty().sortedBy { f -> f.orderIndex } }
    override suspend fun getFields(definitionId: String): List<ExtractionFieldEntity> =
      fields.value[definitionId].orEmpty().sortedBy { it.orderIndex }
    override suspend fun saveDefinitionWithFields(definition: ExtractionDefinitionEntity, fields: List<ExtractionFieldEntity>) {
      defs.value = defs.value.filterNot { it.id == definition.id } + definition
      this.fields.value = this.fields.value + (definition.id to fields.sortedBy { it.orderIndex })
    }
    override suspend fun deleteDefinition(definitionId: String) {
      defs.value = defs.value.filterNot { it.id == definitionId }
      fields.value = fields.value - definitionId
    }
    override fun observeAllRuns(limit: Int): Flow<List<ExtractionRunEntity>> =
      runs.map { it.sortedByDescending { r -> r.createdAtMillis }.take(limit) }
    override fun observeRunsForDefinition(definitionId: String, limit: Int): Flow<List<ExtractionRunEntity>> =
      runs.map { it.filter { r -> r.definitionId == definitionId }.take(limit) }
    override fun observeRunsForExecution(executionId: String): Flow<List<ExtractionRunEntity>> =
      runs.map { it.filter { r -> r.executionId == executionId } }
    override fun observeRunsForProfile(profileId: String, limit: Int): Flow<List<ExtractionRunEntity>> =
      runs.map { it.filter { r -> r.profileId == profileId }.take(limit) }
    override suspend fun getRun(runId: String): ExtractionRunEntity? =
      runs.value.firstOrNull { it.id == runId }
    override suspend fun getRecordsForRun(runId: String): List<ExtractionRecordEntity> =
      records.value[runId].orEmpty().sortedBy { it.recordIndex }
    override fun observeRecordsForRun(runId: String): Flow<List<ExtractionRecordEntity>> =
      records.map { it[runId].orEmpty().sortedBy { r -> r.recordIndex } }
    override suspend fun saveRunWithRecords(run: ExtractionRunEntity, records: List<ExtractionRecordEntity>) {
      runs.value = runs.value.filterNot { it.id == run.id } + run
      this.records.value = this.records.value + (run.id to records.sortedBy { it.recordIndex })
    }
    override suspend fun deleteRun(runId: String) {
      runs.value = runs.value.filterNot { it.id == runId }
      records.value = records.value - runId
    }
    override fun observeAllUserDefinedVariables(): Flow<List<ExtractionVariableEntity>> =
      vars.map { it.filter { v -> v.scope == VariableScope.USER_DEFINED.name } }
    override fun observeUserDefinedVariables(profileId: String?): Flow<List<ExtractionVariableEntity>> =
      vars.map {
        it.filter { v ->
          v.scope == VariableScope.USER_DEFINED.name &&
            (profileId == null || v.profileId == null || v.profileId == profileId)
        }
      }
    override fun observeExecutionVariables(executionId: String): Flow<List<ExtractionVariableEntity>> =
      vars.map { it.filter { v -> v.executionId == executionId } }
    override suspend fun getExecutionVariables(executionId: String): List<ExtractionVariableEntity> =
      vars.value.filter { it.executionId == executionId }
    override suspend fun getUserDefinedVariables(profileId: String?): List<ExtractionVariableEntity> =
      vars.value.filter {
        it.scope == VariableScope.USER_DEFINED.name &&
          (profileId == null || it.profileId == null || it.profileId == profileId)
      }
    override suspend fun getUserDefinedVariableByName(name: String, profileId: String?): ExtractionVariableEntity? =
      vars.value.firstOrNull {
        it.scope == VariableScope.USER_DEFINED.name && it.name == name && it.profileId == profileId
      }
    override suspend fun getExecutionVariableByName(executionId: String, name: String): ExtractionVariableEntity? =
      vars.value.firstOrNull { it.executionId == executionId && it.name == name }
    override suspend fun upsertVariable(variable: ExtractionVariableEntity) {
      vars.value = vars.value.filterNot { it.id == variable.id } + variable
    }
    override suspend fun deleteVariable(variableId: String) {
      vars.value = vars.value.filterNot { it.id == variableId }
    }
    override suspend fun deleteVariablesForExecution(executionId: String) {
      vars.value = vars.value.filterNot { it.executionId == executionId }
    }
  }
}
