package com.uab.automation

import com.uab.conditions.ConditionExecutionPlanner
import com.uab.conditions.ConditionalPlanResult
import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.core.UabError
import com.uab.core.UrlNormalizer
import com.uab.diagnostics.DiagnosticEvent
import com.uab.diagnostics.DiagnosticSeverity
import com.uab.diagnostics.DiagnosticsLogger
import com.uab.extraction.VariableManager
import com.uab.extraction.VariableResolver
import com.uab.extraction.VariableResult
import com.uab.extraction.VariableScope
import com.uab.inspector.DomInspector
import com.uab.profiles.ProfileSwitchGuard
import com.uab.recorder.BrowserNavigationActionType
import com.uab.recorder.DownloadConfirmDecision
import com.uab.recorder.JsDialogActionDecision
import com.uab.recorder.PermissionActionDecision
import com.uab.recorder.ProfileSwitchTargetMode
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionRepository
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecorderSensitiveDataGuard
import com.uab.recorder.RecordingBlockIntegrityValidator
import com.uab.recorder.RecordingDraft
import com.uab.recorder.RecordingSessionStatus
import com.uab.recorder.TabSwitchTargetMode
import com.uab.workflow.CompiledWorkflowPlan
import com.uab.workflow.WorkflowDefinition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

private sealed interface ConfirmationDecision {
  data class Approved(val grant: ConfirmationGrant) : ConfirmationDecision
  data class CandidateChosen(val index: Int, val saveUpdatedTarget: Boolean = false) : ConfirmationDecision
  data object RetryScan : ConfirmationDecision
  data class Declined(val reason: String) : ConfirmationDecision
  data class Invalidated(val reason: String, val shouldReResolve: Boolean) : ConfirmationDecision
}

private data class StepExecutionControl(
  val succeeded: Boolean,
  val conditionResult: Boolean? = null,
  val conditionSummary: String? = null,
  val conditionSkippedBlockByPolicy: Boolean = false,
  val wasConsequentialConfirmed: Boolean = false,
)

private data class ResumeCheckpointSeed(
  val checkpoint: ExecutionCheckpoint,
  val sanitizedVariables: List<RestorableExecutionVariable>,
)

private data class ActiveLoopFrame(
  val loopBlockId: String,
  val loopStartIndex: Int,
  val loopEndIndex: Int,
  val totalCount: Int,
  var currentIteration: Int,
  val indexVariable: String?,
)

private data class ExecutionSafetyBudget(
  var executedStepTransitions: Int = 0,
) {
  companion object {
    const val MAX_STEP_TRANSITIONS = Int.MAX_VALUE
    const val MAX_SUB_JOB_DEPTH = 64
  }
}

data class AutomationProfileInfo(
  val id: String,
  val profileNumber: Int,
  val profileName: String,
  val isDefault: Boolean = false,
)

data class AutomationProfileSwitchOutcome(
  val profileId: String,
  val profileNumber: Int,
  val profileName: String,
  val activeTabId: String,
  val activeTabUrl: String = "",
)

data class AutomationTabInfo(
  val id: String,
  val tabNumber: Int,
  val title: String,
  val url: String,
  val isActive: Boolean = false,
)

data class AutomationTabSwitchOutcome(
  val profileId: String,
  val tabId: String,
  val tabNumber: Int,
  val tabTitle: String,
  val tabUrl: String = "",
)

data class AutomationBookmarkInfo(
  val id: String,
  val bookmarkNumber: Int,
  val title: String,
  val url: String,
)

enum class AutomationBrowserNavAction {
  BACK,
  FORWARD,
  RELOAD,
  HOME,
  SET_USER_AGENT_MOBILE,
  SET_USER_AGENT_DESKTOP,
}

data class AutomationDownloadReplayRequest(
  val profileId: String,
  val tabId: String,
  val decision: DownloadConfirmDecision,
  val filenamePattern: String?,
  val mimeType: String?,
  val origin: String?,
  val acknowledgeDanger: Boolean,
  val treeUri: String?,
  val timeoutMillis: Long,
)

sealed interface AutomationDownloadReplayOutcome {
  data class Completed(val message: String) : AutomationDownloadReplayOutcome
  data class Declined(val message: String) : AutomationDownloadReplayOutcome
  data class Failed(val message: String, val isRetryable: Boolean = false) : AutomationDownloadReplayOutcome
}

data class AutomationDialogReplayRequest(
  val profileId: String,
  val tabId: String,
  val dialogType: String,
  val decision: JsDialogActionDecision,
  val promptText: String?,
  val messageContains: String?,
  val timeoutMillis: Long,
)

sealed interface AutomationDialogReplayOutcome {
  data class Handled(val message: String) : AutomationDialogReplayOutcome
  data class Failed(val message: String, val isRetryable: Boolean = true) : AutomationDialogReplayOutcome
}

data class AutomationPermissionReplayRequest(
  val profileId: String,
  val tabId: String,
  val decision: PermissionActionDecision,
  val permissionTypes: List<String>,
  val origin: String?,
  val timeoutMillis: Long,
)

sealed interface AutomationPermissionReplayOutcome {
  data class Handled(val message: String) : AutomationPermissionReplayOutcome
  data class Failed(val message: String, val isRetryable: Boolean = false) : AutomationPermissionReplayOutcome
}

data class AutomationVaultUploadReplayRequest(
  val profileId: String,
  val tabId: String,
  val vaultId: String?,
  val vaultName: String?,
  val selectionMode: com.uab.recorder.VaultUploadSelectionMode,
  val filePattern: String?,
  val maxFiles: Int,
  val timeoutMillis: Long,
)

sealed interface AutomationVaultUploadReplayOutcome {
  data class Uploaded(val message: String) : AutomationVaultUploadReplayOutcome
  data class Failed(val message: String, val isRetryable: Boolean = false) : AutomationVaultUploadReplayOutcome
}

/**
 * Coordinates Milestone 5 controlled sequential execution of ONE saved recording at a time
 * inside a strictly bound (profileId, tabId, webViewInstanceId) execution context.
 */
class AutomationExecutionCoordinator(
  private val recordingRepository: RecordedActionRepository,
  private val executionRepository: AutomationExecutionRepository,
  private val safetyGuard: AutomationSafetyGuard,
  private val dispatcher: AutomationActionDispatcher,
  private val domInspector: DomInspector,
  private val switchGuard: ProfileSwitchGuard,
  private val dispatchers: DispatcherProvider,
  private val variableManager: VariableManager? = null,
  val checkpointManager: ExecutionCheckpointManager = ExecutionCheckpointManager(),
  private val diagnosticsLogger: DiagnosticsLogger? = null,
  private val tabNavigator: (suspend (profileId: String, tabId: String, url: String) -> Boolean)? = null,
  private val workflowActionTargetUpdater: (suspend (workflowId: String, actionId: String, updatedTarget: RecordedTargetMetadata) -> Boolean)? = null,
  private val profileDirectoryProvider: (suspend () -> List<AutomationProfileInfo>)? = null,
  private val profileSwitcher: (suspend (targetProfileId: String) -> AppResult<AutomationProfileSwitchOutcome>)? = null,
  private val tabDirectoryProvider: (suspend () -> List<AutomationTabInfo>)? = null,
  private val tabSwitcher: (suspend (targetTabId: String?, openNewTab: Boolean, initialUrl: String?) -> AppResult<AutomationTabSwitchOutcome>)? = null,
  private val bookmarkDirectoryProvider: (suspend () -> List<AutomationBookmarkInfo>)? = null,
  private val tabWebViewEnsurer: (suspend (profileId: String, tabId: String) -> Boolean)? = null,
  private val browserActionHandler: (suspend (profileId: String, tabId: String, action: AutomationBrowserNavAction) -> AppResult<String>)? = null,
  private val downloadConfirmationHandler: (suspend (AutomationDownloadReplayRequest) -> AutomationDownloadReplayOutcome)? = null,
  private val dialogResponseHandler: (suspend (AutomationDialogReplayRequest) -> AutomationDialogReplayOutcome)? = null,
  private val permissionResponseHandler: (suspend (AutomationPermissionReplayRequest) -> AutomationPermissionReplayOutcome)? = null,
  private val vaultUploadHandler: (suspend (AutomationVaultUploadReplayRequest) -> AutomationVaultUploadReplayOutcome)? = null,
  private val programmaticReplayStateCallback: ((Boolean) -> Unit)? = null,
) : AutomationEngine, AutomationLifecycleListener {

  private val scope = CoroutineScope(SupervisorJob() + dispatchers.default)
  private val controlMutex = Mutex()

  private val _executionState = MutableStateFlow(AutomationExecutionState())
  override val executionState: StateFlow<AutomationExecutionState> = _executionState.asStateFlow()

  @Volatile
  private var portProvider: AutomationPortProvider? = null

  @Volatile
  private var activeProfileId: String = ""

  @Volatile
  private var activeTabId: String? = null

  @Volatile
  private var activePageUrl: String = ""

  @Volatile
  private var activeContext: AutomationContext? = null

  @Volatile
  private var activeConfig: AutomationExecutionConfig = AutomationExecutionConfig()

  @Volatile
  private var pauseRequested: Boolean = false

  @Volatile
  private var cancelRequestedReason: String? = null

  @Volatile
  private var unexpectedNavigationReason: String? = null

  @Volatile
  private var expectingStepNavigation: Boolean = false

  @Volatile
  private var expectingProfileSwitch: Boolean = false

  @Volatile
  private var pageLoadDeferred: CompletableDeferred<Unit>? = null

  private var executionJob: Job? = null
  private var resumeDeferred: CompletableDeferred<Boolean>? = null
  private var confirmationDeferred: CompletableDeferred<ConfirmationDecision>? = null

  @Volatile
  private var activePendingConfirmation: UserConfirmationPrompt? = null

  @Volatile
  private var activePendingConfirmationWebViewId: String? = null

  fun attachPortProvider(provider: AutomationPortProvider) {
    portProvider = provider
  }

  fun detachPortProvider(provider: AutomationPortProvider) {
    if (portProvider === provider) {
      portProvider = null
      val ctx = activeContext
      if (ctx != null && _executionState.value.status.isActive()) {
        scope.launch {
          abortForLifecycleFailure(
            category = AutomationFailureCategory.WEBVIEW_DESTROYED,
            message = "WebView host detached during active automation execution.",
          )
        }
      }
    }
  }

  override fun onActiveTargetChanged(profileId: String, tabId: String?, url: String?) {
    val prevProfile = activeProfileId
    val prevTab = activeTabId
    activeProfileId = profileId
    activeTabId = tabId
    activePageUrl = url.orEmpty()

    val ctx = activeContext ?: return
    if (!_executionState.value.status.isActive()) return
    if (expectingProfileSwitch) return

    if (profileId != ctx.profileId || (tabId != null && tabId != ctx.tabId)) {
      val nextTabId = tabId ?: ctx.tabId
      val livePort = portProvider?.getExecutionPort(profileId, nextTabId)
      val nextUrl = RecorderSensitiveDataGuard.sanitizeUrl(
        livePort?.currentUrl?.takeIf { it.isNotBlank() } ?: url.orEmpty().ifBlank { ctx.currentPageUrl }
      )
      val rebound = ctx.copy(
        profileId = profileId,
        tabId = nextTabId,
        webViewInstanceId = livePort?.webViewInstanceId ?: ctx.webViewInstanceId,
        currentPageUrl = nextUrl,
      )
      activeContext = rebound
      _executionState.value = _executionState.value.copy(
        profileId = rebound.profileId,
        tabId = rebound.tabId,
        currentPageUrl = rebound.currentPageUrl,
      )
    }
  }

  override fun onPageStarted(profileId: String, tabId: String, url: String) {
    if (activeProfileId == profileId && activeTabId == tabId) {
      activePageUrl = url
    }
    val ctx = activeContext ?: return
    if (!_executionState.value.status.isActive()) return
    if (expectingProfileSwitch) return
    if (ctx.profileId != profileId || ctx.tabId != tabId) return

    val safeUrl = RecorderSensitiveDataGuard.sanitizeUrl(url)
    activeContext = ctx.copy(currentPageUrl = safeUrl)
    _executionState.value = _executionState.value.copy(
      currentPageUrl = safeUrl,
    )

    if (url == UrlNormalizer.INTERNAL_HOME_URL || url.isBlank()) {
      unexpectedNavigationReason = "Browser navigated to Start Page during execution."
      invalidatePendingConfirmationImmediate(
        reason = "Browser navigated to Start Page while awaiting confirmation.",
        shouldReResolve = false,
      )
      scope.launch {
        abortForLifecycleFailure(
          category = AutomationFailureCategory.NAVIGATION_UNEXPECTED,
          message = "Execution stopped because the active tab navigated back to UAB Start Page.",
        )
      }
      return
    }

    if (pageLoadDeferred == null || pageLoadDeferred?.isCompleted == true) {
      pageLoadDeferred = CompletableDeferred()
    }

    // If page navigates while awaiting user confirmation, immediately invalidate pending approval
    // and force the coordinator to re-resolve the action on the new page state.
    if (_executionState.value.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION) {
      invalidatePendingConfirmationImmediate(
        reason = "Page navigated to $safeUrl while awaiting user confirmation; pending approval invalidated.",
        shouldReResolve = true,
      )
      return
    }

    if (
      activeConfig.stopOnUnexpectedNavigation &&
      !expectingStepNavigation &&
      _executionState.value.status == AutomationExecutionStatus.PAUSED
    ) {
      unexpectedNavigationReason = "Page navigated while execution was paused ($safeUrl)."
    }
  }

  private fun invalidatePendingConfirmationImmediate(
    reason: String,
    shouldReResolve: Boolean,
  ) {
    activePendingConfirmation = null
    activePendingConfirmationWebViewId = null
    if (_executionState.value.pendingConfirmation != null) {
      _executionState.value = _executionState.value.copy(pendingConfirmation = null)
    }
    confirmationDeferred?.complete(
      ConfirmationDecision.Invalidated(reason = reason, shouldReResolve = shouldReResolve)
    )
  }

  override fun onPageFinished(profileId: String, tabId: String, url: String) {
    if (activeProfileId == profileId && activeTabId == tabId) {
      activePageUrl = url
    }
    val ctx = activeContext ?: return
    if (ctx.profileId == profileId && ctx.tabId == tabId) {
      val safeUrl = RecorderSensitiveDataGuard.sanitizeUrl(url)
      activeContext = ctx.copy(currentPageUrl = safeUrl)
      _executionState.value = _executionState.value.copy(currentPageUrl = safeUrl)
      pageLoadDeferred?.complete(Unit)
    }
  }

  override fun onTabDestroyed(profileId: String, tabId: String) {
    val ctx = activeContext ?: return
    if (!_executionState.value.status.isActive()) return
    if (expectingProfileSwitch) return
    if (ctx.profileId == profileId && ctx.tabId == tabId) {
      scope.launch {
        abortForLifecycleFailure(
          category = AutomationFailureCategory.WEBVIEW_DESTROYED,
          message = "Bound browser tab or WebView was closed/destroyed during execution.",
        )
      }
    }
  }

  override fun onProfileSwitched(oldProfileId: String, newProfileId: String, newTabId: String?) {
    activeProfileId = newProfileId
    activeTabId = newTabId
    val ctx = activeContext ?: return
    if (!_executionState.value.status.isActive()) return
    if (expectingProfileSwitch) return
    if (ctx.profileId != newProfileId) {
      val nextTabId = newTabId ?: ctx.tabId
      val livePort = if (nextTabId.isNotBlank()) portProvider?.getExecutionPort(newProfileId, nextTabId) else null
      val nextUrl = RecorderSensitiveDataGuard.sanitizeUrl(livePort?.currentUrl.orEmpty())
      val rebound = ctx.copy(
        profileId = newProfileId,
        tabId = nextTabId,
        webViewInstanceId = livePort?.webViewInstanceId ?: "",
        currentPageUrl = nextUrl,
      )
      activeContext = rebound
      _executionState.value = _executionState.value.copy(
        profileId = rebound.profileId,
        tabId = rebound.tabId,
        currentPageUrl = rebound.currentPageUrl,
      )
    }
  }

  override suspend fun validateRecording(
    recordingId: String,
    profileId: String,
    tabId: String?,
  ): RecordingExecutionValidationReport {
    val draft = recordingRepository.getRecordingDraft(recordingId)
    val port = if (!tabId.isNullOrBlank()) portProvider?.getExecutionPort(profileId, tabId) else null
    return safetyGuard.validateRecordingForExecution(
      draft = draft,
      recordingId = recordingId,
      activeProfileId = profileId,
      activeTabId = tabId,
      port = port,
      config = activeConfig,
      canOpenStartUrlInBrowser = tabNavigator != null,
    )
  }

  override suspend fun start(
    workflow: WorkflowDefinition,
    config: AutomationExecutionConfig,
  ): AppResult<Unit> {
    return AppResult.Failure(
      UabError.UnsupportedCapability(
        message = "Use WorkflowExecutionAdapter.prepareAndStartWorkflow() or startCompiledPlanExecution() with an active profileId and tabId.",
        capability = "WORKFLOW_EXECUTION",
      )
    )
  }

  fun buildCompiledWorkflowDraft(
    plan: CompiledWorkflowPlan,
    tabId: String,
    activeProfileId: String = plan.profileId,
  ): RecordingDraft = RecordingDraft(
    id = "workflow:${plan.workflowId}",
    name = plan.workflowName,
    description = "Compiled visual workflow rev ${plan.sourceRevision}",
    profileId = activeProfileId.ifBlank { plan.profileId },
    sourceTabId = tabId,
    startUrl = plan.startUrl,
    startTimestampMillis = plan.compiledAtMillis,
    endTimestampMillis = plan.compiledAtMillis,
    status = RecordingSessionStatus.COMPLETED,
    actionCount = plan.compiledActions.size,
    createdAtMillis = plan.compiledAtMillis,
    updatedAtMillis = plan.compiledAtMillis,
    actions = plan.compiledActions,
  )

  suspend fun validateCompiledWorkflowPlan(
    plan: CompiledWorkflowPlan,
    profileId: String,
    tabId: String?,
    config: AutomationExecutionConfig = activeConfig,
  ): RecordingExecutionValidationReport {
    val draft = buildCompiledWorkflowDraft(plan, tabId.orEmpty(), activeProfileId = profileId)
    val port = if (!tabId.isNullOrBlank()) portProvider?.getExecutionPort(profileId, tabId) else null
    return safetyGuard.validateRecordingForExecution(
      draft = draft,
      recordingId = draft.id,
      activeProfileId = profileId,
      activeTabId = tabId,
      port = port,
      config = config,
      canOpenStartUrlInBrowser = tabNavigator != null,
    )
  }

  suspend fun startCompiledPlanExecution(
    plan: CompiledWorkflowPlan,
    profileId: String,
    tabId: String,
    config: AutomationExecutionConfig = AutomationExecutionConfig(),
    scriptFingerprints: Map<String, String> = emptyMap(),
    startActionIndex: Int = 0,
  ): AppResult<String> {
    val draft = buildCompiledWorkflowDraft(plan, tabId, activeProfileId = profileId)
    val checkpointCtx = WorkflowCheckpointContext(
      workflowId = plan.workflowId,
      workflowName = plan.workflowName,
      workflowRevision = plan.sourceRevision,
      compilationFingerprint = plan.compilationFingerprint,
      scriptFingerprints = scriptFingerprints,
    )
    return prepareAndRunDraftExecution(
      recordingId = draft.id,
      draftProvider = { draft },
      profileId = profileId,
      tabId = tabId,
      config = config,
      workflowCheckpointContext = checkpointCtx,
      resumeSeed = null,
      startActionIndexOverride = startActionIndex,
    )
  }

  /**
   * Resumes a compiled workflow from a validated in-session checkpoint.
   * Rejects cross-session, cross-profile, cross-tab/WebView, workflow-revision/fingerprint,
   * script-fingerprint, and consequential-action replay violations.
   */
  suspend fun resumeFromCheckpoint(
    checkpointId: String,
    plan: CompiledWorkflowPlan,
    currentScriptFingerprints: Map<String, String> = emptyMap(),
    profileId: String,
    tabId: String,
    config: AutomationExecutionConfig = AutomationExecutionConfig(),
  ): AppResult<String> {
    val port = portProvider?.getExecutionPort(profileId, tabId)
    val validation = checkpointManager.validateForRecovery(
      checkpointId = checkpointId,
      plan = plan,
      currentScriptFingerprints = currentScriptFingerprints,
      activeProfileId = profileId,
      activeTabId = tabId,
      port = port,
    )
    if (validation is CheckpointValidationResult.Rejected) {
      return AppResult.Failure(UabError.Validation("[${validation.code.name}] ${validation.reason}"))
    }
    val valid = validation as CheckpointValidationResult.Valid
    val draft = buildCompiledWorkflowDraft(plan, tabId, activeProfileId = profileId)
    val checkpointCtx = WorkflowCheckpointContext(
      workflowId = plan.workflowId,
      workflowName = plan.workflowName,
      workflowRevision = plan.sourceRevision,
      compilationFingerprint = plan.compilationFingerprint,
      scriptFingerprints = currentScriptFingerprints,
    )
    return prepareAndRunDraftExecution(
      recordingId = draft.id,
      draftProvider = { draft },
      profileId = profileId,
      tabId = tabId,
      config = config,
      workflowCheckpointContext = checkpointCtx,
      resumeSeed = ResumeCheckpointSeed(
        checkpoint = valid.checkpoint,
        sanitizedVariables = valid.sanitizedVariables,
      ),
    )
  }

  override suspend fun startRecordingExecution(
    recordingId: String,
    profileId: String,
    tabId: String,
    config: AutomationExecutionConfig,
  ): AppResult<String> {
    return prepareAndRunDraftExecution(
      recordingId = recordingId,
      draftProvider = { recordingRepository.getRecordingDraft(recordingId) },
      profileId = profileId,
      tabId = tabId,
      config = config,
      workflowCheckpointContext = null,
      resumeSeed = null,
    )
  }

  private suspend fun prepareAndRunDraftExecution(
    recordingId: String,
    draftProvider: suspend () -> RecordingDraft?,
    profileId: String,
    tabId: String,
    config: AutomationExecutionConfig,
    workflowCheckpointContext: WorkflowCheckpointContext? = null,
    resumeSeed: ResumeCheckpointSeed? = null,
    startActionIndexOverride: Int = 0,
  ): AppResult<String> {
    val prepared = controlMutex.withLock {
      val currentStatus = _executionState.value.status
      if (currentStatus.isActive()) {
        return@withLock AppResult.Failure(
          UabError.Validation("Another automation execution is already active (${currentStatus.name}).")
        )
      }

      val validTransition = AutomationStateMachine.validateTransition(currentStatus, AutomationExecutionStatus.VALIDATING)
      if (validTransition is AppResult.Failure) return@withLock validTransition

      activeConfig = config
      pauseRequested = false
      cancelRequestedReason = null
      unexpectedNavigationReason = null
      expectingStepNavigation = false
      expectingProfileSwitch = false
      pageLoadDeferred = null

      val executionId = UUID.randomUUID().toString()
      val startedAt = System.currentTimeMillis()
      _executionState.value = AutomationExecutionState(
        executionId = executionId,
        recordingId = recordingId,
        profileId = profileId,
        tabId = tabId,
        status = AutomationExecutionStatus.VALIDATING,
        statusMessage = "Validating execution plan and browser context...",
        startedAtMillis = startedAt,
      )

      val draft = draftProvider()
      val port = portProvider?.getExecutionPort(profileId, tabId)
      val canOpenViaNavigator = tabNavigator != null && resumeSeed == null
      val report = safetyGuard.validateRecordingForExecution(
        draft = draft,
        recordingId = recordingId,
        activeProfileId = profileId,
        activeTabId = tabId,
        port = port,
        config = config,
        canOpenStartUrlInBrowser = canOpenViaNavigator,
      )

      val clampedOverrideIndex = startActionIndexOverride.coerceIn(0, (draft?.actions?.size ?: 1).minus(1).coerceAtLeast(0))
      val effectiveStartUrl = draft?.let { safetyGuard.resolveEffectiveStartUrl(it) }.orEmpty()
      val firstStartsHostFlow = draft?.actions?.getOrNull(if (resumeSeed == null) clampedOverrideIndex else 0)?.actionType in setOf(
        RecordedActionType.NAVIGATE_URL,
        RecordedActionType.OPEN_BOOKMARK,
        RecordedActionType.SWITCH_PROFILE,
        RecordedActionType.SWITCH_TAB,
        RecordedActionType.BROWSER_ACTION,
        RecordedActionType.WAIT_DELAY,
        RecordedActionType.SET_VARIABLE,
        RecordedActionType.COMMENT,
      )
      val canDeferPortMount = port == null && canOpenViaNavigator &&
        ((clampedOverrideIndex == 0 && effectiveStartUrl.isNotBlank()) || firstStartsHostFlow)

      if (!report.isValid || draft == null || (port == null && !canDeferPortMount)) {
        val summary = report.blockingIssues.joinToString(" | ") { it.message }
          .ifBlank { "Execution validation failed." }
        val failure = AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = summary,
          isRetryable = false,
        )
        transitionStateLocked(
          AutomationExecutionStatus.FAILED,
          statusMessage = "Validation failed",
          lastFailure = failure,
          completedAtMillis = System.currentTimeMillis(),
        )
        return@withLock AppResult.Failure(UabError.Validation(summary))
      }

      val startIndex = resumeSeed?.checkpoint?.nextActionIndex
        ?: startActionIndexOverride.coerceIn(0, (draft.actions.size - 1).coerceAtLeast(0))
      val initialContext = AutomationContext(
        executionId = executionId,
        recordingId = draft.id,
        recordingName = draft.name,
        profileId = profileId,
        tabId = tabId,
        webViewInstanceId = port?.webViewInstanceId.orEmpty(),
        currentPageUrl = RecorderSensitiveDataGuard.sanitizeUrl(
          port?.currentUrl?.takeIf { it.isNotBlank() } ?: effectiveStartUrl
        ),
        currentActionIndex = startIndex,
        startedAtMillis = startedAt,
        status = AutomationExecutionStatus.INITIALIZING,
      )
      activeContext = initialContext

      // Acquire strict ProfileSwitchGuard lock (no pause callback -> profile switches are strictly BLOCKED)
      switchGuard.registerActiveAutomationAction(
        reason = "Executing automation \"${draft.name}\" on tab $tabId.",
        onPauseRequested = null,
      )

      transitionStateLocked(
        AutomationExecutionStatus.INITIALIZING,
        recordingName = draft.name,
        currentPageUrl = initialContext.currentPageUrl,
        totalActions = draft.actions.size,
        statusMessage = when {
          resumeSeed != null ->
            "Resuming \"${draft.name}\" from checkpoint at step #${startIndex + 1}/${draft.actions.size}..."
          startIndex > 0 ->
            "Starting \"${draft.name}\" from step #${startIndex + 1}/${draft.actions.size}..."
          else ->
            "Initializing execution for \"${draft.name}\"..."
        },
      )

      val priorResultsByActionId = resumeSeed?.checkpoint?.completedResults?.associateBy { it.actionId }.orEmpty()
      val initialResults = draft.actions.mapIndexed { idx, action ->
        val prior = if (idx < startIndex) priorResultsByActionId[action.id] else null
        when {
          prior != null && (prior.status == ActionExecutionStatus.SUCCEEDED || prior.status == ActionExecutionStatus.SKIPPED) ->
            prior.copy(
              id = "${executionId}_${action.sequenceNumber}_${action.id}",
              executionId = executionId,
            )
          resumeSeed == null && idx < startIndex ->
            AutomationActionResult(
              id = "${executionId}_${action.sequenceNumber}_${action.id}",
              executionId = executionId,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
              actionType = action.actionType.name,
              actionDescription = action.description,
              status = ActionExecutionStatus.SKIPPED,
              diagnosticMessage = "Skipped (started from step #${startIndex + 1})",
              startedAtMillis = startedAt,
              endedAtMillis = startedAt,
            )
          else ->
            AutomationActionResult(
              id = "${executionId}_${action.sequenceNumber}_${action.id}",
              executionId = executionId,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
              actionType = action.actionType.name,
              actionDescription = action.description,
              status = ActionExecutionStatus.PENDING,
              startedAtMillis = startedAt,
            )
        }
      }
      _executionState.value = _executionState.value.copy(
        currentActionIndex = startIndex,
        successfulActionCount = initialResults.count { it.status == ActionExecutionStatus.SUCCEEDED },
        skippedActionCount = initialResults.count { it.status == ActionExecutionStatus.SKIPPED },
        actionResults = initialResults,
        lastCheckpointId = resumeSeed?.checkpoint?.checkpointId,
        completedCheckpointStepCount = resumeSeed?.checkpoint?.completedStepCount ?: 0,
      )

      AppResult.Success(Triple(initialContext, draft, report))
    }

    if (prepared is AppResult.Failure) return prepared
    val (context, draft, report) = (prepared as AppResult.Success).value

    executionJob = scope.launch {
      runExecutionLoop(
        initialContext = context,
        draft = draft,
        validationReport = report,
        config = config,
        workflowCheckpointContext = workflowCheckpointContext,
        resumeSeed = resumeSeed,
      )
    }
    return AppResult.Success(context.executionId)
  }

  override suspend fun pause(): AppResult<Unit> = controlMutex.withLock {
    val current = _executionState.value.status
    if (current == AutomationExecutionStatus.PAUSED || current == AutomationExecutionStatus.PAUSING) {
      return@withLock AppResult.Success(Unit)
    }
    val check = AutomationStateMachine.validateTransition(current, AutomationExecutionStatus.PAUSING)
    if (check is AppResult.Failure) return@withLock check

    pauseRequested = true
    transitionStateLocked(
      AutomationExecutionStatus.PAUSING,
      statusMessage = "Pausing execution at next safe boundary...",
    )
    AppResult.Success(Unit)
  }

  override suspend fun resume(): AppResult<Unit> = controlMutex.withLock {
    val current = _executionState.value.status
    if (current != AutomationExecutionStatus.PAUSED) {
      return@withLock AppResult.Failure(UabError.Validation("Cannot resume execution from state ${current.name}."))
    }
    val ctx = activeContext
      ?: return@withLock AppResult.Failure(UabError.Validation("No active execution context to resume."))

    val check = AutomationStateMachine.validateTransition(current, AutomationExecutionStatus.RESUMING)
    if (check is AppResult.Failure) return@withLock check

    transitionStateLocked(
      AutomationExecutionStatus.RESUMING,
      statusMessage = "Revalidating WebView, profile ownership, and page state...",
    )

    // Revalidate ownership, WebView instance identity, and unexpected navigation before resuming
    val port = portProvider?.getExecutionPort(ctx.profileId, ctx.tabId)
    val ownershipError = safetyGuard.validateOwnership(ctx, port, activeProfileId, activeTabId)
    if (ownershipError != null) {
      val reason = ownershipError.message
      resumeDeferred?.complete(false)
      executionJob?.cancel(CancellationException(reason))
      finalizeTerminalLocked(
        status = AutomationExecutionStatus.FAILED,
        failure = ownershipError,
        summaryMessage = reason,
      )
      return@withLock AppResult.Failure(UabError.Execution(reason))
    }

    val navReason = unexpectedNavigationReason
    if (navReason != null && activeConfig.stopOnUnexpectedNavigation) {
      val failure = AutomationFailure(
        category = AutomationFailureCategory.NAVIGATION_UNEXPECTED,
        message = navReason,
        isRetryable = false,
      )
      resumeDeferred?.complete(false)
      executionJob?.cancel(CancellationException(navReason))
      finalizeTerminalLocked(
        status = AutomationExecutionStatus.FAILED,
        failure = failure,
        summaryMessage = navReason,
      )
      return@withLock AppResult.Failure(UabError.Execution(navReason))
    }

    // Reinspect active page availability (non-blocking sanity check via DomInspector)
    if (port!!.currentUrl.isBlank() || port.currentUrl == UrlNormalizer.INTERNAL_HOME_URL) {
      val failure = AutomationFailure(
        category = AutomationFailureCategory.NAVIGATION_UNEXPECTED,
        message = "Cannot resume because active tab is on Start Page.",
        isRetryable = false,
      )
      resumeDeferred?.complete(false)
      finalizeTerminalLocked(
        status = AutomationExecutionStatus.FAILED,
        failure = failure,
        summaryMessage = failure.message,
      )
      return@withLock AppResult.Failure(UabError.Execution(failure.message))
    }

    pauseRequested = false
    emitDiagnostic(
      context = ctx,
      type = AutomationDiagnosticEventType.EXECUTION_RESUMED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Execution resumed cleanly at step #${ctx.currentActionIndex + 1}.",
    )
    transitionStateLocked(
      AutomationExecutionStatus.RUNNING,
      statusMessage = "Resumed execution at step #${ctx.currentActionIndex + 1}...",
    )
    resumeDeferred?.complete(true)
    AppResult.Success(Unit)
  }

  override suspend fun cancel(reason: String): AppResult<Unit> {
    val safeReason = AutomationResultSerializer.sanitizeSafeMessage(reason.ifBlank { "Cancelled by user." })
    val jobToCancel: Job?
    val shouldFinalizeNow: Boolean
    controlMutex.withLock {
      val current = _executionState.value.status
      if (!current.isActive()) {
        return AppResult.Success(Unit)
      }
      cancelRequestedReason = safeReason
      if (AutomationStateMachine.canTransition(current, AutomationExecutionStatus.CANCELLING)) {
        transitionStateLocked(
          AutomationExecutionStatus.CANCELLING,
          statusMessage = "Cancelling execution...",
          pendingConfirmation = null,
        )
      }
      activePendingConfirmation = null
      activePendingConfirmationWebViewId = null
      confirmationDeferred?.cancel(CancellationException(safeReason))
      resumeDeferred?.complete(false)
      pageLoadDeferred?.cancel()
      jobToCancel = executionJob
      shouldFinalizeNow = jobToCancel == null || !jobToCancel.isActive
      if (shouldFinalizeNow) {
        finalizeTerminalLocked(
          status = AutomationExecutionStatus.CANCELLED,
          failure = AutomationFailure(
            category = AutomationFailureCategory.USER_CANCELLED,
            message = safeReason,
            isRetryable = false,
          ),
          summaryMessage = safeReason,
        )
      }
    }
    jobToCancel?.cancel(CancellationException(safeReason))
    jobToCancel?.join()
    activeContext?.executionId?.let { execId ->
      runCatching { variableManager?.clearExecutionVariables(execId) }
    }
    runCatching { domInspector.clearHighlights() }
    return AppResult.Success(Unit)
  }

  override suspend fun approvePendingConfirmation(): AppResult<Unit> = controlMutex.withLock {
    val state = _executionState.value
    val prompt = state.pendingConfirmation
    val expected = activePendingConfirmation
    val ctx = activeContext
    if (
      state.status != AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION ||
      prompt == null ||
      expected == null ||
      ctx == null
    ) {
      return@withLock AppResult.Failure(UabError.Validation("No pending user confirmation."))
    }
    val expectedConfirmationId: String
    val promptConfirmationId: String
    val promptTargetFingerprint: String
    val promptPageUrl: String
    val promptNavGen: Long
    val promptCategory: ConsequentialActionCategory
    val isSecurityReview: Boolean
    when {
      prompt is UserConfirmationPrompt.ConsequentialActionConfirmation &&
        expected is UserConfirmationPrompt.ConsequentialActionConfirmation -> {
        expectedConfirmationId = expected.confirmationId
        promptConfirmationId = prompt.confirmationId
        promptTargetFingerprint = prompt.targetFingerprint
        promptPageUrl = prompt.pageUrl
        promptNavGen = prompt.navigationGeneration
        promptCategory = prompt.category
        isSecurityReview = false
      }
      prompt is UserConfirmationPrompt.SecurityReviewConfirmation &&
        expected is UserConfirmationPrompt.SecurityReviewConfirmation -> {
        expectedConfirmationId = expected.confirmationId
        promptConfirmationId = prompt.confirmationId
        promptTargetFingerprint = prompt.targetFingerprint
        promptPageUrl = prompt.pageUrl
        promptNavGen = prompt.navigationGeneration
        promptCategory = ConsequentialActionCategory.ORDINARY_INTERACTION
        isSecurityReview = true
      }
      prompt is UserConfirmationPrompt.AmbiguousTargetSelection -> {
        return@withLock AppResult.Failure(UabError.Validation("Select a candidate element for ambiguous target prompt."))
      }
      else -> {
        activePendingConfirmation = null
        activePendingConfirmationWebViewId = null
        _executionState.value = state.copy(pendingConfirmation = null)
        confirmationDeferred?.complete(
          ConfirmationDecision.Invalidated(
            reason = "Confirmation type mismatch; pending approval invalidated.",
            shouldReResolve = false,
          )
        )
        return@withLock AppResult.Failure(UabError.Validation("Pending confirmation was invalidated because execution state changed."))
      }
    }

    if (promptConfirmationId != expectedConfirmationId || prompt.executionId != ctx.executionId) {
      activePendingConfirmation = null
      activePendingConfirmationWebViewId = null
      _executionState.value = state.copy(pendingConfirmation = null)
      confirmationDeferred?.complete(
        ConfirmationDecision.Invalidated(
          reason = "Confirmation binding mismatch; pending approval invalidated.",
          shouldReResolve = false,
        )
      )
      return@withLock AppResult.Failure(UabError.Validation("Pending confirmation was invalidated because execution state changed."))
    }

    // Revalidate live WebView, navigation generation, and URL BEFORE granting single-use approval
    val port = portProvider?.getExecutionPort(ctx.profileId, ctx.tabId)
    val expectedWebViewId = activePendingConfirmationWebViewId ?: ctx.webViewInstanceId
    if (port == null || port.isDestroyed || port.webViewInstanceId != expectedWebViewId) {
      activePendingConfirmation = null
      activePendingConfirmationWebViewId = null
      _executionState.value = state.copy(pendingConfirmation = null)
      confirmationDeferred?.complete(
        ConfirmationDecision.Invalidated(
          reason = "Bound WebView was destroyed or replaced while awaiting confirmation.",
          shouldReResolve = false,
        )
      )
      return@withLock AppResult.Failure(UabError.Validation("Pending confirmation invalidated because WebView changed or was destroyed."))
    }
    val currentSafeUrl = RecorderSensitiveDataGuard.sanitizeUrl(port.currentUrl)
    if (port.navigationGeneration != promptNavGen || currentSafeUrl != promptPageUrl) {
      activePendingConfirmation = null
      activePendingConfirmationWebViewId = null
      _executionState.value = state.copy(pendingConfirmation = null)
      confirmationDeferred?.complete(
        ConfirmationDecision.Invalidated(
          reason = "Page state changed before approval was granted (expected $promptPageUrl gen=$promptNavGen, found $currentSafeUrl gen=${port.navigationGeneration}); re-resolving action.",
          shouldReResolve = true,
        )
      )
      return@withLock AppResult.Failure(UabError.Validation("Page navigated before confirmation was granted; action will be re-resolved."))
    }

    val singleUseGrant = ConfirmationGrant(
      confirmationId = promptConfirmationId,
      executionId = prompt.executionId,
      actionId = prompt.actionId,
      sequenceNumber = prompt.sequenceNumber,
      targetFingerprint = promptTargetFingerprint,
      pageUrl = promptPageUrl,
      navigationGeneration = promptNavGen,
      webViewInstanceId = port.webViewInstanceId,
      category = promptCategory,
      isSecurityReviewGrant = isSecurityReview,
    )
    activePendingConfirmation = null
    activePendingConfirmationWebViewId = null
    confirmationDeferred?.complete(ConfirmationDecision.Approved(singleUseGrant))
    AppResult.Success(Unit)
  }

  override suspend fun declinePendingConfirmation(reason: String): AppResult<Unit> = controlMutex.withLock {
    val state = _executionState.value
    if (state.status != AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION || state.pendingConfirmation == null) {
      return@withLock AppResult.Failure(UabError.Validation("No pending user confirmation to decline."))
    }
    activePendingConfirmation = null
    activePendingConfirmationWebViewId = null
    confirmationDeferred?.complete(ConfirmationDecision.Declined(reason))
    AppResult.Success(Unit)
  }

  override suspend fun selectAmbiguousCandidate(candidateIndex: Int): AppResult<Unit> =
    selectAmbiguousCandidate(candidateIndex = candidateIndex, saveUpdatedTarget = false)

  override suspend fun selectAmbiguousCandidate(
    candidateIndex: Int,
    saveUpdatedTarget: Boolean,
  ): AppResult<Unit> = controlMutex.withLock {
    val state = _executionState.value
    val prompt = state.pendingConfirmation
    if (state.status != AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION ||
      prompt !is UserConfirmationPrompt.AmbiguousTargetSelection
    ) {
      return@withLock AppResult.Failure(UabError.Validation("No pending ambiguous target selection."))
    }
    if (prompt.candidates.none { it.index == candidateIndex }) {
      return@withLock AppResult.Failure(UabError.Validation("Selected candidate index $candidateIndex is invalid."))
    }
    confirmationDeferred?.complete(
      ConfirmationDecision.CandidateChosen(
        index = candidateIndex,
        saveUpdatedTarget = saveUpdatedTarget,
      )
    )
    AppResult.Success(Unit)
  }

  override suspend fun retryTargetResolution(): AppResult<Unit> = controlMutex.withLock {
    val state = _executionState.value
    val prompt = state.pendingConfirmation
    if (state.status != AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION ||
      prompt !is UserConfirmationPrompt.AmbiguousTargetSelection
    ) {
      return@withLock AppResult.Failure(UabError.Validation("No pending element selection to re-scan."))
    }
    confirmationDeferred?.complete(ConfirmationDecision.RetryScan)
    AppResult.Success(Unit)
  }

  fun resetIdleIfTerminal() {
    val st = _executionState.value.status
    if (st.isTerminal()) {
      _executionState.value = AutomationExecutionState()
    }
  }

  // -------------------- Execution Loop --------------------

  private suspend fun runExecutionLoop(
    initialContext: AutomationContext,
    draft: RecordingDraft,
    validationReport: RecordingExecutionValidationReport,
    config: AutomationExecutionConfig,
    workflowCheckpointContext: WorkflowCheckpointContext? = null,
    resumeSeed: ResumeCheckpointSeed? = null,
  ) {
    var context = initialContext
    val actionResults = _executionState.value.actionResults.toMutableList()
    programmaticReplayStateCallback?.invoke(true)

    try {
      persistSnapshot(context, actionResults, AutomationExecutionStatus.INITIALIZING, null, null)

      emitDiagnostic(
        context = context,
        type = AutomationDiagnosticEventType.EXECUTION_STARTED,
        severity = AutomationDiagnosticSeverity.INFO,
        message = "Started execution of \"${draft.name}\" (${draft.actions.size} actions) on profile ${context.profileId}.",
      )
      emitDiagnostic(
        context = context,
        type = AutomationDiagnosticEventType.VALIDATION_COMPLETED,
        severity = AutomationDiagnosticSeverity.INFO,
        message = "Recording validated (${validationReport.actionCount} steps, ${validationReport.warnings.size} warning(s)).",
      )

      if (resumeSeed != null) {
        var restoredVarCount = 0
        if (variableManager != null) {
          for (v in resumeSeed.sanitizedVariables) {
            if (ExecutionCheckpointManager.isVariableSafeForCheckpoint(v.name, v.valueJson)) {
              val stored = variableManager.setExecutionVariable(
                executionId = context.executionId,
                profileId = context.profileId,
                name = v.name,
                valueJson = v.valueJson,
                scope = v.scope,
                source = "checkpoint:${resumeSeed.checkpoint.checkpointId}",
                description = v.description,
              )
              if (stored is com.uab.extraction.VariableResult.Success) {
                restoredVarCount++
              }
            }
          }
        }
        actionResults.take(resumeSeed.checkpoint.nextActionIndex).forEach { prior ->
          executionRepository.saveActionResult(prior)
        }
        emitDiagnostic(
          context = context,
          type = AutomationDiagnosticEventType.CHECKPOINT_RESTORED,
          severity = AutomationDiagnosticSeverity.INFO,
          message = "Restored checkpoint ${resumeSeed.checkpoint.checkpointId}: resuming at step #${resumeSeed.checkpoint.nextActionIndex + 1}/${draft.actions.size} ($restoredVarCount non-sensitive execution variable(s) restored; ${resumeSeed.checkpoint.completedConsequentialActionIds.size} completed consequential step(s) skipped safely).",
        )
        _executionState.value = _executionState.value.copy(
          executionVariableCount = restoredVarCount,
          lastRecoveryDecision = "Resumed from checkpoint at step #${resumeSeed.checkpoint.nextActionIndex + 1}",
        )
      }

      val planRes = ConditionExecutionPlanner.validateAndPlan(draft.actions)
      if (planRes is ConditionalPlanResult.Invalid) {
        val msg = planRes.issues.firstOrNull()?.message ?: "Invalid conditional block structure."
        failExecution(
          context = context,
          failedIndex = resumeSeed?.checkpoint?.nextActionIndex ?: 0,
          actionResults = actionResults,
          failure = AutomationFailure(
            category = AutomationFailureCategory.VALIDATION_ERROR,
            message = msg,
            isRetryable = false,
          ),
        )
        return
      }
      val executionPlan = (planRes as ConditionalPlanResult.Valid).plan
      val completedConditionBlocks = (resumeSeed?.checkpoint?.completedConditionBlocks ?: emptySet()).toMutableSet()
      val completedActionIds = (resumeSeed?.checkpoint?.completedActionIds ?: emptySet()).toMutableSet()
      val completedConsequentialActionIds = (resumeSeed?.checkpoint?.completedConsequentialActionIds ?: emptySet()).toMutableSet()
      val safetyBudget = ExecutionSafetyBudget()
      val labelIndices = buildLabelIndexMap(draft.actions)
      val loopStartToEnd = buildLoopStartToEndMap(draft.actions)
      val loopStack = ArrayDeque<ActiveLoopFrame>()

      controlMutex.withLock {
        if (_executionState.value.status == AutomationExecutionStatus.INITIALIZING && !pauseRequested) {
          transitionStateLocked(
            AutomationExecutionStatus.RUNNING,
            statusMessage = "Running \"${draft.name}\"...",
          )
        }
      }

      // Always navigate to the full starting website address before Step #1 (for fresh full runs).
      // When starting from a later step, stay on the current page/tab so users can continue directly there.
      if (resumeSeed == null && context.currentActionIndex == 0) {
        val navContext = ensureStartWebsiteLoaded(
          context = context,
          draft = draft,
          config = config,
          actionResults = actionResults,
        ) ?: return
        context = navContext
      }

      var index = context.currentActionIndex
      while (index < draft.actions.size) {
        // Check pause or cancel boundary BEFORE starting next action
        if (!handlePauseOrCancelBoundary(context, index, actionResults)) {
          return
        }

        // Track executed step transitions without imposing an artificial step limit
        // so universal multi-profile rotation loops can run continuously until stopped.
        safetyBudget.executedStepTransitions++

        // Wait for any in-flight page load from previous navigation action up to pageNavigationMillis
        val inFlightLoad = pageLoadDeferred
        if (inFlightLoad != null && !inFlightLoad.isCompleted) {
          controlMutex.withLock {
            if (_executionState.value.status == AutomationExecutionStatus.RUNNING) {
              transitionStateLocked(
                AutomationExecutionStatus.WAITING,
                statusMessage = "Waiting for page navigation to complete...",
              )
            }
          }
          val loaded = withTimeoutOrNull(config.timeoutPolicy.pageNavigationMillis) {
            inFlightLoad.await()
            true
          } ?: false
          if (!loaded) {
            val timeoutFailure = AutomationFailure(
              category = AutomationFailureCategory.TIMEOUT,
              message = "Page navigation timed out after ${config.timeoutPolicy.pageNavigationMillis}ms.",
              isRetryable = false,
            )
            failExecution(context, index, actionResults, timeoutFailure)
            return
          }
          controlMutex.withLock {
            if (_executionState.value.status == AutomationExecutionStatus.WAITING) {
              transitionStateLocked(AutomationExecutionStatus.RUNNING)
            }
          }
        }

        val action = draft.actions[index]
        val nestingDepth = executionPlan.nestingDepthByIndex[index] ?: 0
        val blockId = action.payload.conditionBlockId ?: executionPlan.enclosingBlockIdByIndex[index]

        // If an earlier branch (IF or ELSE_IF) of this block was already selected,
        // skip all trailing ELSE_IF / ELSE branches cleanly directly to END_IF.
        if (
          (action.actionType == RecordedActionType.ELSE_IF || action.actionType == RecordedActionType.ELSE) &&
          blockId != null &&
          blockId in completedConditionBlocks
        ) {
          val endIfIdx = executionPlan.blocksById[blockId]?.endIfIndex ?: (index + 1)
          markSkippedRange(
            context = context,
            actions = draft.actions,
            actionResults = actionResults,
            startInclusive = index,
            endExclusive = endIfIdx,
            reason = "Skipped ${action.actionType.displayName} branch because an earlier branch in block was executed.",
          )
          emitDiagnostic(
            context = context,
            type = AutomationDiagnosticEventType.CONDITIONAL_BRANCH_SKIPPED,
            severity = AutomationDiagnosticSeverity.INFO,
            message = "Skipped ${action.actionType.displayName} branch (steps #${index + 1}..#$endIfIdx) after prior branch succeeded.",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
          _executionState.value = _executionState.value.copy(
            skippedActionCount = actionResults.count { it.status == ActionExecutionStatus.SKIPPED },
            activeNestingDepth = executionPlan.nestingDepthByIndex[endIfIdx] ?: 0,
            lastBranchDecision = "Skipped ${action.actionType.displayName} branch",
            actionResults = actionResults.toList(),
          )
          index = endIfIdx
          context = context.copy(currentActionIndex = index)
          activeContext = context
          persistSnapshot(context, actionResults, _executionState.value.status, null, null)
          continue
        }

        // Sync context with live active profile/tab in case the user or another step switched profiles
        val liveProfileId = activeProfileId.ifBlank { context.profileId }
        val liveTabId = activeTabId?.takeIf { it.isNotBlank() } ?: context.tabId
        val livePort = portProvider?.getExecutionPort(liveProfileId, liveTabId)
        context = context.copy(
          profileId = liveProfileId,
          tabId = liveTabId,
          webViewInstanceId = livePort?.webViewInstanceId ?: context.webViewInstanceId,
          currentActionIndex = index,
          currentPageUrl = RecorderSensitiveDataGuard.sanitizeUrl(
            livePort?.currentUrl?.takeIf { it.isNotBlank() } ?: context.currentPageUrl
          ),
          status = AutomationExecutionStatus.RUNNING,
        )
        activeContext = context

        // Mark current action RUNNING in UI state
        val stepStart = System.currentTimeMillis()
        actionResults[index] = actionResults[index].copy(
          status = ActionExecutionStatus.RUNNING,
          startedAtMillis = stepStart,
        )
        _executionState.value = _executionState.value.copy(
          currentActionIndex = index,
          currentActionId = action.id,
          currentActionType = action.actionType,
          currentTargetDescription = action.target.preferredDisplayLabel(),
          currentPageUrl = context.currentPageUrl,
          actionResults = actionResults.toList(),
          isExtractingData = action.actionType == RecordedActionType.EXTRACT_DATA,
          activeNestingDepth = if (action.actionType == RecordedActionType.IF || action.actionType == RecordedActionType.LOOP_START) nestingDepth + 1 else nestingDepth,
          statusMessage = "Step ${index + 1}/${draft.actions.size}: ${action.description}",
        )

        if (action.actionType == RecordedActionType.IF && blockId != null) {
          emitDiagnostic(
            context = context,
            type = AutomationDiagnosticEventType.CONDITIONAL_BLOCK_ENTERED,
            severity = AutomationDiagnosticSeverity.INFO,
            message = "Entered conditional block $blockId at depth ${nestingDepth + 1} (step #${action.sequenceNumber}).",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        }

        emitDiagnostic(
          context = context,
          type = AutomationDiagnosticEventType.ACTION_STARTED,
          severity = AutomationDiagnosticSeverity.INFO,
          message = "Starting step #${action.sequenceNumber}: ${action.actionType.displayName} (${action.description}).",
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )

        val preConditionDecision = if (!action.actionType.isConditionalControlFlow() &&
          action.actionType != RecordedActionType.SWITCH_PROFILE &&
          !action.payload.conditionExpressionJson.isNullOrBlank()
        ) {
          evaluateStepPreCondition(
            action = action,
            index = index,
            context = context,
            actionResults = actionResults,
            stepStart = stepStart,
            recordIntoActionResults = true,
          )
        } else StepPreConditionDecision.PROCEED

        if (preConditionDecision == StepPreConditionDecision.FAILED) {
          return
        }
        if (preConditionDecision == StepPreConditionDecision.SKIPPED) {
          index += 1
          continue
        }

        val stepControl = when (action.actionType) {
          RecordedActionType.NAVIGATE_URL -> {
            val updatedNavCtx = executeNavigateUrlStep(
              action = action,
              index = index,
              context = context,
              actionResults = actionResults,
              config = config,
              stepStart = stepStart,
            ) ?: return
            context = updatedNavCtx
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.DO_JOB -> {
            val updatedSubCtx = executeDoJobStep(
              action = action,
              index = index,
              context = context,
              actionResults = actionResults,
              config = config,
              stepStart = stepStart,
              activeJobCallStack = setOf(draft.id),
              subJobDepth = 0,
              safetyBudget = safetyBudget,
            ) ?: return
            context = updatedSubCtx
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.SWITCH_PROFILE -> {
            val updatedProfileCtx = executeSwitchProfileStep(
              action = action,
              index = index,
              context = context,
              actionResults = actionResults,
              config = config,
              stepStart = stepStart,
            ) ?: return
            context = updatedProfileCtx
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.SWITCH_TAB -> {
            val updatedTabCtx = executeSwitchTabStep(
              action = action,
              index = index,
              context = context,
              actionResults = actionResults,
              config = config,
              stepStart = stepStart,
            ) ?: return
            context = updatedTabCtx
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.OPEN_BOOKMARK -> {
            val updatedBookmarkCtx = executeOpenBookmarkStep(
              action = action,
              index = index,
              context = context,
              actionResults = actionResults,
              config = config,
              stepStart = stepStart,
            ) ?: return
            context = updatedBookmarkCtx
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.BROWSER_ACTION -> {
            val updatedBrowserCtx = executeBrowserActionStep(
              action = action,
              index = index,
              context = context,
              actionResults = actionResults,
              config = config,
              stepStart = stepStart,
            ) ?: return
            context = updatedBrowserCtx
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.DOWNLOAD_CONFIRM -> {
            val ok = executeDownloadConfirmStep(
              action = action,
              index = index,
              context = context,
              actionResults = actionResults,
              config = config,
              stepStart = stepStart,
            )
            if (!ok) return
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.DIALOG_RESPONSE -> {
            val ok = executeDialogResponseStep(
              action = action,
              index = index,
              context = context,
              actionResults = actionResults,
              config = config,
              stepStart = stepStart,
            )
            if (!ok) return
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.PERMISSION_RESPONSE -> {
            val ok = executePermissionResponseStep(
              action = action,
              index = index,
              context = context,
              actionResults = actionResults,
              config = config,
              stepStart = stepStart,
            )
            if (!ok) return
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.UPLOAD_FROM_VAULT -> {
            val ok = executeUploadFromVaultStep(
              action = action,
              index = index,
              context = context,
              actionResults = actionResults,
              config = config,
              stepStart = stepStart,
            )
            if (!ok) return
            StepExecutionControl(succeeded = true)
          }
          else -> executeSingleStepWithConfirmations(
            action = action,
            index = index,
            context = context,
            actionResults = actionResults,
            config = config,
            workflowCheckpointContext = workflowCheckpointContext,
          )
        }

        if (!stepControl.succeeded) {
          return
        }

        val nextIndex = when (action.actionType) {
          RecordedActionType.IF, RecordedActionType.ELSE_IF -> {
            val blockEndIf = blockId?.let { executionPlan.blocksById[it]?.endIfIndex } ?: (index + 1)
            when {
              stepControl.conditionSkippedBlockByPolicy -> {
                if (blockId != null) completedConditionBlocks.add(blockId)
                markSkippedRange(
                  context = context,
                  actions = draft.actions,
                  actionResults = actionResults,
                  startInclusive = index + 1,
                  endExclusive = blockEndIf,
                  reason = "Skipped conditional block due to error policy (SKIP_CONDITIONAL_BLOCK).",
                )
                _executionState.value = _executionState.value.copy(
                  skippedActionCount = actionResults.count { it.status == ActionExecutionStatus.SKIPPED },
                  activeConditionSummary = stepControl.conditionSummary,
                  lastConditionResult = false,
                  lastBranchDecision = "Skipped block (error policy)",
                  lastConditionError = stepControl.conditionSummary,
                  activeNestingDepth = executionPlan.nestingDepthByIndex[blockEndIf] ?: 0,
                  actionResults = actionResults.toList(),
                )
                blockEndIf
              }
              stepControl.conditionResult == true -> {
                if (blockId != null) completedConditionBlocks.add(blockId)
                emitDiagnostic(
                  context = context,
                  type = AutomationDiagnosticEventType.CONDITIONAL_BRANCH_SELECTED,
                  severity = AutomationDiagnosticSeverity.INFO,
                  message = "Selected ${action.actionType.name} branch at step #${action.sequenceNumber} (TRUE).",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
                _executionState.value = _executionState.value.copy(
                  activeConditionSummary = stepControl.conditionSummary,
                  lastConditionResult = true,
                  lastBranchDecision = "Entered ${action.actionType.displayName}",
                  lastConditionError = null,
                  activeNestingDepth = nestingDepth + 1,
                )
                index + 1
              }
              else -> {
                val targetBranchIdx = executionPlan.nextBranchIndex(index) ?: (index + 1)
                markSkippedRange(
                  context = context,
                  actions = draft.actions,
                  actionResults = actionResults,
                  startInclusive = index + 1,
                  endExclusive = targetBranchIdx,
                  reason = "Skipped ${action.actionType.displayName} branch body (condition evaluated FALSE).",
                )
                emitDiagnostic(
                  context = context,
                  type = AutomationDiagnosticEventType.CONDITIONAL_BRANCH_SKIPPED,
                  severity = AutomationDiagnosticSeverity.INFO,
                  message = "Condition FALSE at step #${action.sequenceNumber}; skipped steps #${index + 2}..#$targetBranchIdx and jumped to #${targetBranchIdx + 1}.",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
                _executionState.value = _executionState.value.copy(
                  skippedActionCount = actionResults.count { it.status == ActionExecutionStatus.SKIPPED },
                  activeConditionSummary = stepControl.conditionSummary,
                  lastConditionResult = false,
                  lastBranchDecision = "Skipped ${action.actionType.displayName} (FALSE)",
                  lastConditionError = null,
                  activeNestingDepth = executionPlan.nestingDepthByIndex[targetBranchIdx] ?: 0,
                  actionResults = actionResults.toList(),
                )
                targetBranchIdx
              }
            }
          }
          RecordedActionType.ELSE -> {
            if (blockId != null) completedConditionBlocks.add(blockId)
            emitDiagnostic(
              context = context,
              type = AutomationDiagnosticEventType.CONDITIONAL_BRANCH_SELECTED,
              severity = AutomationDiagnosticSeverity.INFO,
              message = "Entered ELSE branch at step #${action.sequenceNumber}.",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
            _executionState.value = _executionState.value.copy(
              lastBranchDecision = "Entered ELSE branch",
              activeNestingDepth = nestingDepth + 1,
            )
            index + 1
          }
          RecordedActionType.END_IF -> {
            if (blockId != null) completedConditionBlocks.remove(blockId)
            emitDiagnostic(
              context = context,
              type = AutomationDiagnosticEventType.CONDITIONAL_BLOCK_COMPLETED,
              severity = AutomationDiagnosticSeverity.INFO,
              message = "Completed conditional block ${blockId.orEmpty()} at step #${action.sequenceNumber}.",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
            _executionState.value = _executionState.value.copy(
              activeNestingDepth = nestingDepth,
              lastBranchDecision = "Completed conditional block",
            )
            index + 1
          }
          RecordedActionType.LOOP_START -> {
            val loopId = action.payload.loopBlockId?.trim().orEmpty()
            val totalCount = (action.payload.loopCount ?: 1).coerceAtLeast(1)
            val endIdx = loopStartToEnd[index] ?: (index + 1)
            val indexVar = action.payload.loopIndexVariable?.trim()?.takeIf { it.isNotBlank() }
            loopStack.addLast(
              ActiveLoopFrame(
                loopBlockId = loopId,
                loopStartIndex = index,
                loopEndIndex = endIdx,
                totalCount = totalCount,
                currentIteration = 1,
                indexVariable = indexVar,
              )
            )
            updateLoopIndexVariable(context, indexVar, 1)
            _executionState.value = _executionState.value.copy(
              lastBranchDecision = "Loop 1/$totalCount",
              statusMessage = "Loop \"${action.description}\" — iteration 1/$totalCount",
            )
            index + 1
          }
          RecordedActionType.LOOP_END -> {
            val loopId = action.payload.loopBlockId?.trim().orEmpty()
            val top = loopStack.lastOrNull()
            if (top != null && top.loopBlockId == loopId && top.currentIteration < top.totalCount) {
              top.currentIteration++
              updateLoopIndexVariable(context, top.indexVariable, top.currentIteration)
              // Reset any IF blocks inside the loop so they evaluate freshly on the next iteration
              for (innerIdx in (top.loopStartIndex + 1) until index) {
                draft.actions[innerIdx].payload.conditionBlockId?.let { completedConditionBlocks.remove(it) }
              }
              _executionState.value = _executionState.value.copy(
                lastBranchDecision = "Loop ${top.currentIteration}/${top.totalCount}",
                statusMessage = "Loop iteration ${top.currentIteration}/${top.totalCount}",
              )
              top.loopStartIndex + 1
            } else {
              if (top != null && top.loopBlockId == loopId) {
                loopStack.removeLast()
              }
              _executionState.value = _executionState.value.copy(
                lastBranchDecision = "Completed loop",
              )
              index + 1
            }
          }
          RecordedActionType.GOTO_LABEL -> {
            val targetName = action.payload.targetLabelName?.trim().orEmpty()
            val targetIdx = labelIndices[targetName.lowercase()]
            if (targetIdx == null) {
              failExecution(
                context = context,
                failedIndex = index,
                actionResults = actionResults,
                failure = AutomationFailure(
                  category = AutomationFailureCategory.VALIDATION_ERROR,
                  message = "Target label '$targetName' was not found in \"${draft.name}\".",
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                ),
              )
              return
            }
            // Pop any loop frames we jumped outside of
            while (loopStack.isNotEmpty()) {
              val top = loopStack.last()
              if (targetIdx <= top.loopStartIndex || targetIdx > top.loopEndIndex) {
                loopStack.removeLast()
              } else {
                break
              }
            }
            if (targetIdx <= index) {
              completedConditionBlocks.clear()
            }
            _executionState.value = _executionState.value.copy(
              lastBranchDecision = "Jumped to label '$targetName'",
            )
            targetIdx
          }
          else -> index + 1
        }

        // Track completed step & consequential status for safe in-session checkpointing
        completedActionIds.add(action.id)
        if (stepControl.wasConsequentialConfirmed || ExecutionCheckpointManager.isActionConsequential(action, safetyGuard)) {
          completedConsequentialActionIds.add(action.id)
        }
        // Also mark any branch-skipped steps between index+1 and nextIndex as completed for replay guard
        if (nextIndex > index + 1 && action.actionType != RecordedActionType.GOTO_LABEL) {
          for (skipIdx in (index + 1) until nextIndex.coerceAtMost(draft.actions.size)) {
            completedActionIds.add(draft.actions[skipIdx].id)
          }
        }

        index = nextIndex
        context = context.copy(currentActionIndex = index)
        activeContext = context

        if (workflowCheckpointContext != null && index < draft.actions.size) {
          val liveExecVars = runCatching {
            variableManager?.listVariables(context.executionId, context.profileId)
              ?.filter { it.scope.isTemporaryExecutionScoped }
              ?: emptyList()
          }.getOrDefault(emptyList())
          val chk = checkpointManager.recordCheckpoint(
            context = context,
            workflowContext = workflowCheckpointContext,
            nextActionIndex = index,
            totalActions = draft.actions.size,
            completedActionIds = completedActionIds,
            completedConsequentialActionIds = completedConsequentialActionIds,
            completedConditionBlocks = completedConditionBlocks,
            actionResults = actionResults.toList(),
            executionVariables = liveExecVars,
          )
          _executionState.value = _executionState.value.copy(
            lastCheckpointId = chk.checkpointId,
            completedCheckpointStepCount = chk.completedStepCount,
          )
          emitDiagnostic(
            context = context,
            type = AutomationDiagnosticEventType.CHECKPOINT_RECORDED,
            severity = AutomationDiagnosticSeverity.INFO,
            message = "Checkpoint ${chk.checkpointId} recorded after step #${action.sequenceNumber} (next=#${index + 1}/${draft.actions.size}, ${chk.restorableVariables.size} non-sensitive var(s)).",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        }

        persistSnapshot(context, actionResults, _executionState.value.status, null, null)
      }

      // All steps completed (succeeded or intentionally skipped by branches) -> COMPLETED!
      if (workflowCheckpointContext != null) {
        checkpointManager.clearForWorkflow(workflowCheckpointContext.workflowId, context.profileId)
      }
      val completedAt = System.currentTimeMillis()
      val okCount = actionResults.count { it.status == ActionExecutionStatus.SUCCEEDED }
      val skippedCount = actionResults.count { it.status == ActionExecutionStatus.SKIPPED }
      emitDiagnostic(
        context = context,
        type = AutomationDiagnosticEventType.EXECUTION_COMPLETED,
        severity = AutomationDiagnosticSeverity.INFO,
        message = "Completed \"${draft.name}\": $okCount succeeded, $skippedCount skipped out of ${draft.actions.size} total steps.",
      )
      controlMutex.withLock {
        finalizeTerminalLocked(
          status = AutomationExecutionStatus.COMPLETED,
          failure = null,
          summaryMessage = "Completed ${draft.actions.size}/${draft.actions.size} actions.",
          completedAt = completedAt,
          actionResultsOverride = actionResults.toList(),
        )
      }
      persistSnapshot(context, actionResults, AutomationExecutionStatus.COMPLETED, null, completedAt)
    } catch (_: CancellationException) {
      val reason = cancelRequestedReason ?: "Cancelled by user."
      val now = System.currentTimeMillis()
      markRemainingCancelled(actionResults, now, reason)
      emitDiagnostic(
        context = context,
        type = AutomationDiagnosticEventType.EXECUTION_CANCELLED,
        severity = AutomationDiagnosticSeverity.WARNING,
        message = "Execution cancelled: $reason",
      )
      val cancelFailure = AutomationFailure(
        category = AutomationFailureCategory.USER_CANCELLED,
        message = reason,
        isRetryable = false,
      )
      controlMutex.withLock {
        if (!_executionState.value.status.isTerminal()) {
          finalizeTerminalLocked(
            status = AutomationExecutionStatus.CANCELLED,
            failure = cancelFailure,
            summaryMessage = reason,
            completedAt = now,
            actionResultsOverride = actionResults.toList(),
          )
        }
      }
      persistSnapshot(context, actionResults, AutomationExecutionStatus.CANCELLED, reason, now)
    } catch (t: Throwable) {
      val safeMsg = AutomationResultSerializer.sanitizeSafeMessage(t.message ?: "Unexpected execution error.")
      val errFailure = AutomationFailure(
        category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
        message = safeMsg,
        isRetryable = false,
      )
      failExecution(context, context.currentActionIndex, actionResults, errFailure)
    } finally {
      expectingStepNavigation = false
      expectingProfileSwitch = false
      switchGuard.clearActiveAutomationAction()
      runCatching { variableManager?.clearExecutionVariables(context.executionId) }
      _executionState.value = _executionState.value.copy(
        isExtractingData = false,
        executionVariableCount = 0,
      )
      runCatching { domInspector.clearHighlights() }
    }
  }

  private suspend fun markSkippedRange(
    context: AutomationContext,
    actions: List<RecordedActionRecord>,
    actionResults: MutableList<AutomationActionResult>,
    startInclusive: Int,
    endExclusive: Int,
    reason: String,
  ) {
    if (startInclusive >= endExclusive) return
    val now = System.currentTimeMillis()
    val safeReason = AutomationResultSerializer.sanitizeSafeMessage(reason)
    val cappedEnd = endExclusive.coerceAtMost(actionResults.size)
    for (idx in startInclusive.coerceAtLeast(0) until cappedEnd) {
      val current = actionResults[idx]
      if (current.status == ActionExecutionStatus.PENDING || current.status == ActionExecutionStatus.RUNNING) {
        val skipped = current.copy(
          status = ActionExecutionStatus.SKIPPED,
          startedAtMillis = now,
          endedAtMillis = now,
          durationMillis = 0L,
          diagnosticMessage = safeReason,
        )
        actionResults[idx] = skipped
        executionRepository.saveActionResult(skipped)
      }
    }
  }

  private suspend fun executeSingleStepWithConfirmations(
    action: RecordedActionRecord,
    index: Int,
    context: AutomationContext,
    actionResults: MutableList<AutomationActionResult>,
    config: AutomationExecutionConfig,
    workflowCheckpointContext: WorkflowCheckpointContext? = null,
  ): StepExecutionControl {
    var selectedCandidateIndex: Int? = null
    var activeGrant: ConfirmationGrant? = null
    var activeSecurityReviewGrant: ConfirmationGrant? = null
    var retryCarry = 0
    var wasConsequentialApproved = false

    val waitConditionLabel = if (action.actionType == RecordedActionType.WAIT_FOR_ELEMENT) {
      WaitAndRecoveryCodec.decodeWaitConfig(action.payload.waitConditionConfigJson)?.conditionType?.displayName
        ?: "Wait Condition"
    } else null

    while (true) {
      expectingStepNavigation = action.actionType == com.uab.recorder.RecordedActionType.CLICK ||
        action.actionType == com.uab.recorder.RecordedActionType.FORM_SUBMIT ||
        (action.actionType == com.uab.recorder.RecordedActionType.KEY_PRESS &&
          action.payload.keyName.equals("Enter", ignoreCase = true))

      val grantForThisDispatch = activeGrant
      val securityReviewGrantForThisDispatch = activeSecurityReviewGrant
      // Single-use grants: clear immediately after handing to dispatch so they can NEVER be reused
      activeGrant = null
      activeSecurityReviewGrant = null

      _executionState.value = _executionState.value.copy(
        activeWaitConditionLabel = waitConditionLabel,
        activeRetryAttempt = retryCarry,
        maxRetryAttempts = WaitAndRecoveryCodec.decodeRecoveryConfig(action.payload.recoveryPolicyConfigJson)?.normalized()?.maxRetries
          ?: config.retryPolicy.maxRetries,
      )

      val dispatchResult = dispatcher.dispatch(
        action = action,
        context = context,
        portProvider = { portProvider?.getExecutionPort(context.profileId, context.tabId) },
        activeProfileProvider = { activeProfileId },
        activeTabProvider = { activeTabId },
        config = config,
        selectedCandidateIndex = selectedCandidateIndex,
        confirmationGrant = grantForThisDispatch,
        securityReviewGrant = securityReviewGrantForThisDispatch,
        startingRetryCount = retryCarry,
        actionResultsSnapshot = actionResults.toList(),
        onStateWaiting = { waiting ->
          controlMutex.withLock {
            val st = _executionState.value.status
            if (waiting && st == AutomationExecutionStatus.RUNNING) {
              transitionStateLocked(
                AutomationExecutionStatus.WAITING,
                statusMessage = "Waiting (${waitConditionLabel ?: action.target.preferredDisplayLabel()})...",
              )
            } else if (!waiting && st == AutomationExecutionStatus.WAITING) {
              transitionStateLocked(AutomationExecutionStatus.RUNNING)
            }
          }
        },
        onAutoWaitStatus = { waiting, message ->
          controlMutex.withLock {
            val st = _executionState.value.status
            if (waiting && st == AutomationExecutionStatus.RUNNING) {
              transitionStateLocked(
                AutomationExecutionStatus.WAITING,
                statusMessage = message ?: "Waiting for '${action.target.preferredDisplayLabel()}' to appear...",
              )
            } else if (!waiting && st == AutomationExecutionStatus.WAITING) {
              transitionStateLocked(AutomationExecutionStatus.RUNNING)
            }
          }
        },
        onRetryAttempt = { attempt, maxRetries ->
          _executionState.value = _executionState.value.copy(
            activeRetryAttempt = attempt,
            maxRetryAttempts = maxRetries,
            statusMessage = "Retrying step #${action.sequenceNumber} ($attempt/$maxRetries)...",
          )
        },
        onDiagnostic = { type, severity, msg ->
          emitDiagnostic(
            context = context,
            type = type,
            severity = severity,
            message = msg,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        },
      )

      expectingStepNavigation = false
      _executionState.value = _executionState.value.copy(
        activeWaitConditionLabel = null,
        activeRetryAttempt = 0,
      )

      when (dispatchResult) {
        is DispatchStepResult.SkippedByRecovery -> {
          actionResults[index] = dispatchResult.actionResult
          executionRepository.saveActionResult(dispatchResult.actionResult)
          val skippedCount = actionResults.count { it.status == ActionExecutionStatus.SKIPPED }
          _executionState.value = _executionState.value.copy(
            skippedActionCount = skippedCount,
            actionResults = actionResults.toList(),
            isExtractingData = false,
            lastRecoveryDecision = dispatchResult.recoveryReason,
            statusMessage = "Skipped step #${action.sequenceNumber} (recovery policy)",
          )
          persistSnapshot(context.copy(currentActionIndex = index + 1), actionResults, _executionState.value.status, null, null)
          return StepExecutionControl(succeeded = true)
        }

        is DispatchStepResult.PauseForUserRecovery -> {
          val gate = CompletableDeferred<Boolean>()
          controlMutex.withLock {
            resumeDeferred = gate
            pauseRequested = true
            val updatedCtx = context.copy(
              currentActionIndex = index,
              status = AutomationExecutionStatus.PAUSED,
            )
            activeContext = updatedCtx
            val curStatus = _executionState.value.status
            if (curStatus != AutomationExecutionStatus.PAUSING && curStatus != AutomationExecutionStatus.PAUSED) {
              transitionStateLocked(
                AutomationExecutionStatus.PAUSING,
                currentActionIndex = index,
                statusMessage = "Pausing for user recovery...",
              )
            }
            transitionStateLocked(
              AutomationExecutionStatus.PAUSED,
              currentActionIndex = index,
              statusMessage = dispatchResult.recoveryReason,
              lastFailure = dispatchResult.failure,
              lastRecoveryDecision = dispatchResult.recoveryReason,
            )
          }
          emitDiagnostic(
            context = context,
            type = AutomationDiagnosticEventType.EXECUTION_PAUSED,
            severity = AutomationDiagnosticSeverity.WARNING,
            message = "Paused at step #${action.sequenceNumber} by PAUSE_FOR_USER recovery policy: ${dispatchResult.recoveryReason}",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
          persistSnapshot(
            context = context.copy(currentActionIndex = index),
            actionResults = actionResults,
            status = AutomationExecutionStatus.PAUSED,
            failureSummary = dispatchResult.failure.message,
            completedAtMillis = null,
          )

          val shouldContinue = gate.await()
          controlMutex.withLock {
            resumeDeferred = null
          }
          if (!shouldContinue) {
            if (cancelRequestedReason != null) {
              throw CancellationException(cancelRequestedReason!!)
            }
            return StepExecutionControl(succeeded = false)
          }
          // User resumed -> reset retry counter and force fresh target re-resolution
          retryCarry = 0
          selectedCandidateIndex = null
          continue
        }

        is DispatchStepResult.Completed -> {
          actionResults[index] = dispatchResult.actionResult
          executionRepository.saveActionResult(dispatchResult.actionResult)

          val succeededCount = actionResults.count { it.status == ActionExecutionStatus.SUCCEEDED }
          val failedCount = actionResults.count { it.status == ActionExecutionStatus.FAILED }
          val skippedCount = actionResults.count { it.status == ActionExecutionStatus.SKIPPED }
          val tempVarCount = runCatching {
            variableManager?.listVariables(context.executionId, context.profileId)
              ?.count { it.scope.isTemporaryExecutionScoped }
              ?: _executionState.value.executionVariableCount
          }.getOrDefault(_executionState.value.executionVariableCount)
          val prevState = _executionState.value
          _executionState.value = prevState.copy(
            successfulActionCount = succeededCount,
            failedActionCount = failedCount,
            skippedActionCount = skippedCount,
            actionResults = actionResults.toList(),
            isExtractingData = false,
            executionVariableCount = tempVarCount,
            lastExtractionSummary = if (dispatchResult.succeeded && action.actionType == RecordedActionType.EXTRACT_DATA) {
              dispatchResult.actionResult.diagnosticMessage
            } else {
              prevState.lastExtractionSummary
            },
            lastExtractedRecordCount = if (dispatchResult.succeeded && action.actionType == RecordedActionType.EXTRACT_DATA) {
              dispatchResult.extractedRecordCount
            } else {
              prevState.lastExtractedRecordCount
            },
            lastExtractionWarnings = if (dispatchResult.succeeded && action.actionType == RecordedActionType.EXTRACT_DATA) {
              dispatchResult.extractionWarnings
            } else {
              prevState.lastExtractionWarnings
            },
          )

          if (!dispatchResult.succeeded) {
            // Never silently advance past a failed action!
            val failure = dispatchResult.failure ?: AutomationFailure(
              category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
              message = dispatchResult.actionResult.diagnosticMessage,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
            failExecution(context, index, actionResults, failure)
            return StepExecutionControl(succeeded = false)
          }
          persistSnapshot(context.copy(currentActionIndex = index + 1), actionResults, _executionState.value.status, null, null)
          return StepExecutionControl(
            succeeded = true,
            conditionResult = dispatchResult.conditionResult,
            conditionSummary = dispatchResult.conditionSummary,
            conditionSkippedBlockByPolicy = dispatchResult.conditionSkippedBlockByPolicy,
            wasConsequentialConfirmed = wasConsequentialApproved,
          )
        }

        is DispatchStepResult.NeedsUserPrompt -> {
          retryCarry = dispatchResult.retryCountSoFar
          val rawPrompt = dispatchResult.prompt
          val prompt = if (rawPrompt is UserConfirmationPrompt.AmbiguousTargetSelection) {
            val canPersistUpdate = rawPrompt.canUpdateSavedStep &&
              (workflowCheckpointContext == null || workflowActionTargetUpdater != null)
            rawPrompt.copy(canUpdateSavedStep = canPersistUpdate)
          } else {
            rawPrompt
          }
          val deferred = CompletableDeferred<ConfirmationDecision>()
          val consequentialPrompt = prompt as? UserConfirmationPrompt.ConsequentialActionConfirmation
          val securityReviewPrompt = prompt as? UserConfirmationPrompt.SecurityReviewConfirmation
          val bindablePrompt: UserConfirmationPrompt? = consequentialPrompt ?: securityReviewPrompt
          controlMutex.withLock {
            confirmationDeferred = deferred
            activePendingConfirmation = bindablePrompt
            activePendingConfirmationWebViewId = if (bindablePrompt != null) context.webViewInstanceId else null
            transitionStateLocked(
              AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION,
              statusMessage = prompt.title,
              pendingConfirmation = prompt,
            )
          }
          // Persist WAITING_FOR_USER_CONFIRMATION state and diagnostic record
          persistSnapshot(
            context = context.copy(currentActionIndex = index, status = AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION),
            actionResults = actionResults,
            status = AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION,
            failureSummary = null,
            completedAtMillis = null,
          )
          if (consequentialPrompt != null) {
            emitDiagnostic(
              context = context,
              type = AutomationDiagnosticEventType.CONSEQUENTIAL_CONFIRMATION_REQUIRED,
              severity = AutomationDiagnosticSeverity.WARNING,
              message = "[${consequentialPrompt.category.name}] ${consequentialPrompt.title}: ${consequentialPrompt.explanation} (binding=${consequentialPrompt.confirmationId})",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          }
          emitDiagnostic(
            context = context,
            type = AutomationDiagnosticEventType.USER_CONFIRMATION_REQUESTED,
            severity = AutomationDiagnosticSeverity.WARNING,
            message = "${prompt.title}: ${prompt.explanation}",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )

          val decision = deferred.await()
          controlMutex.withLock {
            confirmationDeferred = null
            activePendingConfirmation = null
            activePendingConfirmationWebViewId = null
            _executionState.value = _executionState.value.copy(pendingConfirmation = null)
          }
          cancelRequestedReason?.let { throw CancellationException(it) }

          when (decision) {
            is ConfirmationDecision.Approved -> {
              if (decision.grant.isSecurityReviewGrant) {
                activeSecurityReviewGrant = decision.grant
                emitDiagnostic(
                  context = context,
                  type = AutomationDiagnosticEventType.SECURITY_REVIEW_APPROVED,
                  severity = AutomationDiagnosticSeverity.INFO,
                  message = "User reviewed ambiguous security signal and allowed step #${action.sequenceNumber} to continue (binding=${decision.grant.confirmationId}).",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
                emitDiagnostic(
                  context = context,
                  type = AutomationDiagnosticEventType.USER_CONFIRMATION_APPROVED,
                  severity = AutomationDiagnosticSeverity.INFO,
                  message = "User confirmed security review for step #${action.sequenceNumber}.",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              } else {
                activeGrant = decision.grant
                wasConsequentialApproved = true
                emitDiagnostic(
                  context = context,
                  type = AutomationDiagnosticEventType.CONSEQUENTIAL_ACTION_APPROVED,
                  severity = AutomationDiagnosticSeverity.INFO,
                  message = "User granted single-use approval for step #${action.sequenceNumber} [${decision.grant.category.name}] (binding=${decision.grant.confirmationId}).",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
                emitDiagnostic(
                  context = context,
                  type = AutomationDiagnosticEventType.USER_CONFIRMATION_APPROVED,
                  severity = AutomationDiagnosticSeverity.INFO,
                  message = "User confirmed consequential step #${action.sequenceNumber}.",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              }
              controlMutex.withLock {
                if (_executionState.value.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION) {
                  transitionStateLocked(AutomationExecutionStatus.RUNNING, statusMessage = "Continuing step #${action.sequenceNumber}...")
                }
              }
            }
            is ConfirmationDecision.CandidateChosen -> {
              selectedCandidateIndex = decision.index
              val ambiguousPrompt = prompt as? UserConfirmationPrompt.AmbiguousTargetSelection
              val chosenCandidate = ambiguousPrompt?.candidates?.firstOrNull { it.index == decision.index }
              var savedTargetUpdated = false
              if (decision.saveUpdatedTarget && chosenCandidate?.updatedTarget != null) {
                savedTargetUpdated = if (workflowCheckpointContext != null) {
                  runCatching {
                    workflowActionTargetUpdater?.invoke(
                      workflowCheckpointContext.workflowId,
                      action.id,
                      chosenCandidate.updatedTarget,
                    ) == true
                  }.getOrDefault(false)
                } else {
                  recordingRepository.updateActionTarget(
                    recordingId = context.recordingId,
                    actionId = action.id,
                    newTarget = chosenCandidate.updatedTarget,
                  ) is AppResult.Success
                }
                if (savedTargetUpdated) {
                  emitDiagnostic(
                    context = context,
                    type = AutomationDiagnosticEventType.USER_CONFIRMATION_APPROVED,
                    severity = AutomationDiagnosticSeverity.INFO,
                    message = "User approved updating saved step #${action.sequenceNumber} target selector to ${chosenCandidate.durableSelector ?: chosenCandidate.selector}.",
                    actionId = action.id,
                    sequenceNumber = action.sequenceNumber,
                  )
                }
              }
              emitDiagnostic(
                context = context,
                type = AutomationDiagnosticEventType.USER_CONFIRMATION_APPROVED,
                severity = AutomationDiagnosticSeverity.INFO,
                message = buildString {
                  append("User selected target candidate #${decision.index + 1} for step #${action.sequenceNumber}")
                  if (savedTargetUpdated) append(" (saved step updated)")
                  append(".")
                },
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
              controlMutex.withLock {
                if (_executionState.value.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION) {
                  val msg = if (savedTargetUpdated) {
                    "Updated saved step #${action.sequenceNumber}; continuing..."
                  } else {
                    "Executing selected target for step #${action.sequenceNumber}..."
                  }
                  transitionStateLocked(AutomationExecutionStatus.RUNNING, statusMessage = msg)
                }
              }
            }
            is ConfirmationDecision.RetryScan -> {
              selectedCandidateIndex = null
              emitDiagnostic(
                context = context,
                type = AutomationDiagnosticEventType.RETRY_STARTED,
                severity = AutomationDiagnosticSeverity.INFO,
                message = "User requested waiting and re-scanning page for step #${action.sequenceNumber}.",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
              controlMutex.withLock {
                if (_executionState.value.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION) {
                  transitionStateLocked(
                    AutomationExecutionStatus.RUNNING,
                    statusMessage = "Re-scanning page for step #${action.sequenceNumber}...",
                  )
                }
              }
            }
            is ConfirmationDecision.Invalidated -> {
              activeGrant = null
              selectedCandidateIndex = null
              emitDiagnostic(
                context = context,
                type = AutomationDiagnosticEventType.CONSEQUENTIAL_ACTION_DECLINED,
                severity = AutomationDiagnosticSeverity.WARNING,
                message = "Pending confirmation invalidated for step #${action.sequenceNumber}: ${decision.reason}",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
              if (decision.shouldReResolve && _executionState.value.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION) {
                controlMutex.withLock {
                  if (_executionState.value.status == AutomationExecutionStatus.WAITING_FOR_USER_CONFIRMATION) {
                    transitionStateLocked(
                      AutomationExecutionStatus.RUNNING,
                      statusMessage = "Page changed; re-resolving step #${action.sequenceNumber}...",
                    )
                  }
                }
                // Wait briefly for in-flight page load before re-resolving
                val loadWait = pageLoadDeferred
                if (loadWait != null && !loadWait.isCompleted) {
                  withTimeoutOrNull(config.timeoutPolicy.pageNavigationMillis) {
                    loadWait.await()
                  }
                }
              } else {
                val invalidFailure = AutomationFailure(
                  category = AutomationFailureCategory.NAVIGATION_UNEXPECTED,
                  message = decision.reason,
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
                val endedAt = System.currentTimeMillis()
                actionResults[index] = actionResults[index].copy(
                  status = ActionExecutionStatus.FAILED,
                  endedAtMillis = endedAt,
                  durationMillis = (endedAt - actionResults[index].startedAtMillis).coerceAtLeast(0L),
                  errorCategory = AutomationFailureCategory.NAVIGATION_UNEXPECTED,
                  diagnosticMessage = decision.reason,
                )
                executionRepository.saveActionResult(actionResults[index])
                failExecution(context, index, actionResults, invalidFailure)
                return StepExecutionControl(succeeded = false)
              }
            }
            is ConfirmationDecision.Declined -> {
              activeGrant = null
              if (consequentialPrompt != null) {
                emitDiagnostic(
                  context = context,
                  type = AutomationDiagnosticEventType.CONSEQUENTIAL_ACTION_DECLINED,
                  severity = AutomationDiagnosticSeverity.WARNING,
                  message = "User declined consequential step #${action.sequenceNumber} [${consequentialPrompt.category.name}]: ${decision.reason}",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              }
              emitDiagnostic(
                context = context,
                type = AutomationDiagnosticEventType.USER_CONFIRMATION_DECLINED,
                severity = AutomationDiagnosticSeverity.WARNING,
                message = "User declined confirmation for step #${action.sequenceNumber}: ${decision.reason}",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
              val declineFailure = AutomationFailure(
                category = AutomationFailureCategory.USER_DECLINED_CONFIRMATION,
                message = decision.reason,
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
              val endedAt = System.currentTimeMillis()
              actionResults[index] = actionResults[index].copy(
                status = ActionExecutionStatus.FAILED,
                endedAtMillis = endedAt,
                durationMillis = (endedAt - actionResults[index].startedAtMillis).coerceAtLeast(0L),
                errorCategory = AutomationFailureCategory.USER_DECLINED_CONFIRMATION,
                diagnosticMessage = decision.reason,
              )
              executionRepository.saveActionResult(actionResults[index])
              failExecution(context, index, actionResults, declineFailure)
              return StepExecutionControl(succeeded = false)
            }
          }
        }
      }
    }
  }

  private suspend fun handlePauseOrCancelBoundary(
    context: AutomationContext,
    nextIndex: Int,
    actionResults: MutableList<AutomationActionResult>,
  ): Boolean {
    if (cancelRequestedReason != null) {
      throw CancellationException(cancelRequestedReason!!)
    }
    if (!pauseRequested) return true

    val gate = CompletableDeferred<Boolean>()
    controlMutex.withLock {
      resumeDeferred = gate
      val updatedCtx = context.copy(
        currentActionIndex = nextIndex,
        status = AutomationExecutionStatus.PAUSED,
      )
      activeContext = updatedCtx
      transitionStateLocked(
        AutomationExecutionStatus.PAUSED,
        currentActionIndex = nextIndex,
        statusMessage = "Paused safely before step #${nextIndex + 1}.",
      )
    }
    emitDiagnostic(
      context = context,
      type = AutomationDiagnosticEventType.EXECUTION_PAUSED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Execution paused at safe boundary before step #${nextIndex + 1}.",
    )
    persistSnapshot(
      context = context.copy(currentActionIndex = nextIndex),
      actionResults = actionResults,
      status = AutomationExecutionStatus.PAUSED,
      failureSummary = null,
      completedAtMillis = null,
    )

    val shouldContinue = gate.await()
    controlMutex.withLock {
      resumeDeferred = null
    }
    if (!shouldContinue) {
      if (cancelRequestedReason != null) {
        throw CancellationException(cancelRequestedReason!!)
      }
      return false
    }
    return true
  }

  private suspend fun abortForLifecycleFailure(
    category: AutomationFailureCategory,
    message: String,
  ) {
    val safeMsg = AutomationResultSerializer.sanitizeSafeMessage(message)
    val jobToStop: Job?
    val ctxSnapshot: AutomationContext?
    val resultsCopy: List<AutomationActionResult>
    val now = System.currentTimeMillis()

    controlMutex.withLock {
      if (!_executionState.value.status.isActive()) return
      ctxSnapshot = activeContext
      val failure = AutomationFailure(category = category, message = safeMsg, isRetryable = false)
      val updatedResults = _executionState.value.actionResults.map { res ->
        if (res.status == ActionExecutionStatus.PENDING || res.status == ActionExecutionStatus.RUNNING || res.status == ActionExecutionStatus.WAITING) {
          res.copy(
            status = ActionExecutionStatus.FAILED,
            endedAtMillis = now,
            errorCategory = category,
            diagnosticMessage = safeMsg,
          )
        } else {
          res
        }
      }
      resultsCopy = updatedResults
      activePendingConfirmation = null
      activePendingConfirmationWebViewId = null
      confirmationDeferred?.complete(ConfirmationDecision.Declined(safeMsg))
      resumeDeferred?.complete(false)
      pageLoadDeferred?.cancel()
      jobToStop = executionJob
      jobToStop?.cancel(CancellationException(safeMsg))
      finalizeTerminalLocked(
        status = AutomationExecutionStatus.FAILED,
        failure = failure,
        summaryMessage = safeMsg,
        completedAt = now,
        actionResultsOverride = updatedResults,
      )
    }

    if (ctxSnapshot != null) {
      runCatching { variableManager?.clearExecutionVariables(ctxSnapshot.executionId) }
      emitDiagnostic(
        context = ctxSnapshot,
        type = AutomationDiagnosticEventType.ACTION_FAILED,
        severity = AutomationDiagnosticSeverity.ERROR,
        message = safeMsg,
      )
      persistSnapshot(ctxSnapshot, resultsCopy, AutomationExecutionStatus.FAILED, safeMsg, now)
    }
    switchGuard.clearActiveAutomationAction()
  }

  private suspend fun failExecution(
    context: AutomationContext,
    failedIndex: Int,
    actionResults: MutableList<AutomationActionResult>,
    failure: AutomationFailure,
  ) {
    val now = System.currentTimeMillis()
    if (failedIndex in actionResults.indices) {
      val failedEntry = actionResults[failedIndex]
      if (failedEntry.status == ActionExecutionStatus.RUNNING || failedEntry.status == ActionExecutionStatus.WAITING) {
        val updatedFailed = failedEntry.copy(
          status = ActionExecutionStatus.FAILED,
          endedAtMillis = now,
          durationMillis = if (failedEntry.startedAtMillis > 0L) {
            (now - failedEntry.startedAtMillis).coerceAtLeast(0L)
          } else {
            0L
          },
          resolvedSelector = failure.resolvedSelector ?: failedEntry.resolvedSelector,
          reidentificationOutcome = failure.reidentificationOutcome ?: failedEntry.reidentificationOutcome,
          errorCategory = failure.category,
          diagnosticMessage = AutomationResultSerializer.sanitizeSafeMessage(failure.message),
        )
        actionResults[failedIndex] = updatedFailed
        executionRepository.saveActionResult(updatedFailed)
      }
    }
    for (i in (failedIndex + 1) until actionResults.size) {
      if (actionResults[i].status == ActionExecutionStatus.PENDING) {
        actionResults[i] = actionResults[i].copy(
          status = ActionExecutionStatus.CANCELLED,
          endedAtMillis = now,
          diagnosticMessage = "Not executed because step #${failedIndex + 1} failed.",
        )
      }
    }
    controlMutex.withLock {
      if (!_executionState.value.status.isTerminal()) {
        finalizeTerminalLocked(
          status = AutomationExecutionStatus.FAILED,
          failure = failure,
          summaryMessage = failure.message,
          completedAt = now,
          actionResultsOverride = actionResults.toList(),
        )
      }
    }
    persistSnapshot(context, actionResults, AutomationExecutionStatus.FAILED, failure.message, now)
  }

  private fun markRemainingCancelled(
    actionResults: MutableList<AutomationActionResult>,
    now: Long,
    reason: String,
  ) {
    for (i in actionResults.indices) {
      val s = actionResults[i].status
      if (s == ActionExecutionStatus.PENDING || s == ActionExecutionStatus.RUNNING || s == ActionExecutionStatus.WAITING) {
        actionResults[i] = actionResults[i].copy(
          status = ActionExecutionStatus.CANCELLED,
          endedAtMillis = now,
          durationMillis = if (s == ActionExecutionStatus.PENDING) 0L else (now - actionResults[i].startedAtMillis).coerceAtLeast(0L),
          errorCategory = AutomationFailureCategory.USER_CANCELLED,
          diagnosticMessage = reason,
        )
      }
    }
  }

  private suspend fun finalizeTerminalLocked(
    status: AutomationExecutionStatus,
    failure: AutomationFailure?,
    summaryMessage: String?,
    completedAt: Long = System.currentTimeMillis(),
    actionResultsOverride: List<AutomationActionResult>? = null,
  ) {
    val current = _executionState.value
    val execIdToClear = activeContext?.executionId ?: current.executionId
    if (!execIdToClear.isNullOrBlank()) {
      runCatching { variableManager?.clearExecutionVariables(execIdToClear) }
    }
    val results = actionResultsOverride ?: current.actionResults
    val succeededCount = results.count { it.status == ActionExecutionStatus.SUCCEEDED }
    val failedCount = results.count { it.status == ActionExecutionStatus.FAILED }
    val cancelledCount = results.count { it.status == ActionExecutionStatus.CANCELLED }
    val skippedCount = results.count { it.status == ActionExecutionStatus.SKIPPED }

    _executionState.value = current.copy(
      status = status,
      successfulActionCount = succeededCount,
      failedActionCount = failedCount,
      cancelledActionCount = cancelledCount,
      skippedActionCount = skippedCount,
      pendingConfirmation = null,
      lastFailure = failure,
      statusMessage = summaryMessage,
      actionResults = results,
      isExtractingData = false,
      executionVariableCount = 0,
      completedAtMillis = completedAt,
    )
    activeContext = activeContext?.copy(status = status)
    activePendingConfirmation = null
    activePendingConfirmationWebViewId = null
    pauseRequested = false
    switchGuard.clearActiveAutomationAction()
    programmaticReplayStateCallback?.invoke(false)

    val logger = diagnosticsLogger
    if (status == AutomationExecutionStatus.FAILED && logger != null) {
      val categoryName = failure?.category?.name ?: "FAILED"
      val detail = buildString {
        if (current.recordingName.isNotBlank()) {
          append("[")
          append(current.recordingName)
          append("] ")
        }
        val msg = summaryMessage?.takeIf { it.isNotBlank() } ?: failure?.message.orEmpty()
        append(msg.ifBlank { "Automation execution failed." })
      }
      runCatching {
        logger.log(
          DiagnosticEvent(
            id = 0L,
            profileId = activeContext?.profileId ?: current.profileId,
            workflowId = current.recordingId,
            currentUrl = current.currentPageUrl,
            actionName = "AUTOMATION_$categoryName",
            severity = DiagnosticSeverity.ERROR,
            timestampMillis = completedAt,
            status = "FAILED ($failedCount/${results.size.coerceAtLeast(current.totalActions)})",
            errorDetails = detail,
          )
        )
      }
    }
  }

  /**
   * Navigates the bound browser tab to the recording/workflow's full starting website address
   * before executing Step #1 so dynamic DOM targets are resolved on the right webpage.
   * Returns the updated AutomationContext on success, or null if execution failed/cancelled.
   */
  private suspend fun ensureStartWebsiteLoaded(
    context: AutomationContext,
    draft: RecordingDraft,
    config: AutomationExecutionConfig,
    actionResults: MutableList<AutomationActionResult>,
  ): AutomationContext? {
    val effectiveStartUrl = safetyGuard.resolveEffectiveStartUrl(draft)
    if (effectiveStartUrl.isBlank()) return context

    val existingPort = portProvider?.getExecutionPort(context.profileId, context.tabId)
    if (
      existingPort != null &&
      !existingPort.isDestroyed &&
      UrlNormalizer.isSameNavigationTarget(existingPort.currentUrl, effectiveStartUrl)
    ) {
      val synced = context.copy(
        webViewInstanceId = existingPort.webViewInstanceId,
        currentPageUrl = RecorderSensitiveDataGuard.sanitizeUrl(existingPort.currentUrl),
      )
      activeContext = synced
      return synced
    }

    val canNavigate = tabNavigator != null || existingPort?.supportsNavigation == true
    if (!canNavigate) {
      return context
    }

    val safeStartUrl = RecorderSensitiveDataGuard.sanitizeUrl(effectiveStartUrl)
    controlMutex.withLock {
      if (_executionState.value.status == AutomationExecutionStatus.RUNNING) {
        transitionStateLocked(
          AutomationExecutionStatus.WAITING,
          currentPageUrl = safeStartUrl,
          statusMessage = "Opening $safeStartUrl...",
        )
      }
    }
    emitDiagnostic(
      context = context,
      type = AutomationDiagnosticEventType.WAITING_STARTED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Opening full start website address before Step #1: $safeStartUrl",
    )

    val loadWaiter = CompletableDeferred<Unit>()
    expectingStepNavigation = true
    pageLoadDeferred = loadWaiter

    val navDispatched = try {
      val viaNavigator = if (tabNavigator != null) {
        tabNavigator.invoke(context.profileId, context.tabId, effectiveStartUrl)
      } else {
        false
      }
      if (viaNavigator) true else (existingPort?.loadUrl(effectiveStartUrl) == true)
    } catch (t: Throwable) {
      if (t is CancellationException) throw t
      false
    }

    if (!navDispatched) {
      expectingStepNavigation = false
      pageLoadDeferred = null
      failExecution(
        context = context,
        failedIndex = 0,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.NAVIGATION_UNEXPECTED,
          message = "Failed to open starting website address ($safeStartUrl) before starting actions.",
          isRetryable = true,
        ),
      )
      return null
    }

    val timeoutMs = config.timeoutPolicy.pageNavigationMillis.coerceAtLeast(1_000L)
    val startWaitClock = System.currentTimeMillis()
    val deadline = startWaitClock + timeoutMs
    var resolvedPort: AutomationWebViewPort? = null
    var loadCompleted = false
    var attemptedEnsure = false

    try {
      while (System.currentTimeMillis() < deadline) {
        val cancelReason = cancelRequestedReason
        if (cancelReason != null) {
          throw CancellationException(cancelReason)
        }

        var currentPort = portProvider?.getExecutionPort(context.profileId, context.tabId)
        if (
          (currentPort == null || currentPort.isDestroyed) &&
          !attemptedEnsure &&
          tabWebViewEnsurer != null &&
          System.currentTimeMillis() - startWaitClock >= 300L
        ) {
          attemptedEnsure = true
          runCatching { tabWebViewEnsurer?.invoke(context.profileId, context.tabId) }
          currentPort = portProvider?.getExecutionPort(context.profileId, context.tabId)
        }
        if (currentPort != null && !currentPort.isDestroyed) {
          resolvedPort = currentPort
          if (activeContext?.webViewInstanceId.isNullOrBlank()) {
            activeContext = activeContext?.copy(webViewInstanceId = currentPort.webViewInstanceId)
          }
          val onTargetUrl = UrlNormalizer.isSameNavigationTarget(currentPort.currentUrl, effectiveStartUrl)
          val nonHomeLoaded = currentPort.currentUrl.isNotBlank() &&
            currentPort.currentUrl != UrlNormalizer.INTERNAL_HOME_URL &&
            !currentPort.isLoading
          if ((loadWaiter.isCompleted && nonHomeLoaded) || (onTargetUrl && !currentPort.isLoading)) {
            loadCompleted = true
            break
          }
        }
        delay(50L)
      }
    } finally {
      expectingStepNavigation = false
      if (pageLoadDeferred === loadWaiter) {
        pageLoadDeferred = null
      }
    }

    val finalPort = resolvedPort ?: portProvider?.getExecutionPort(context.profileId, context.tabId)
    if (!loadCompleted || finalPort == null || finalPort.isDestroyed) {
      failExecution(
        context = context,
        failedIndex = 0,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.TIMEOUT,
          message = "Timed out waiting for starting website ($safeStartUrl) to finish loading after ${timeoutMs}ms.",
          isRetryable = true,
        ),
      )
      return null
    }

    if (finalPort.profileId != context.profileId || finalPort.tabId != context.tabId) {
      failExecution(
        context = context,
        failedIndex = 0,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.OWNERSHIP_MISMATCH,
          message = "Browser tab/profile ownership changed while loading starting website ($safeStartUrl).",
          isRetryable = false,
        ),
      )
      return null
    }

    if (!finalPort.isJavaScriptEnabled) {
      failExecution(
        context = context,
        failedIndex = 0,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = "JavaScript is disabled on the loaded webpage. Enable JavaScript in Settings to run automations.",
          isRetryable = false,
        ),
      )
      return null
    }

    // Brief SPA hydration settle so dynamic elements mount before Step #1 resolution
    val settleMs = (config.timeoutPolicy.pollIntervalMillis * 2L).coerceIn(50L, 300L)
    delay(settleMs)

    val loadedSafeUrl = RecorderSensitiveDataGuard.sanitizeUrl(
      finalPort.currentUrl.ifBlank { effectiveStartUrl }
    )
    val updatedContext = context.copy(
      webViewInstanceId = finalPort.webViewInstanceId,
      currentPageUrl = loadedSafeUrl,
    )
    activeContext = updatedContext

    emitDiagnostic(
      context = updatedContext,
      type = AutomationDiagnosticEventType.WAITING_COMPLETED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Loaded starting website address before Step #1: $loadedSafeUrl",
    )
    controlMutex.withLock {
      if (_executionState.value.status == AutomationExecutionStatus.WAITING) {
        transitionStateLocked(
          AutomationExecutionStatus.RUNNING,
          currentPageUrl = loadedSafeUrl,
          statusMessage = "Running \"${draft.name}\"...",
        )
      }
    }
    return updatedContext
  }

  private fun buildLabelIndexMap(actions: List<RecordedActionRecord>): Map<String, Int> {
    val map = linkedMapOf<String, Int>()
    actions.forEachIndexed { idx, action ->
      if (action.actionType == RecordedActionType.LABEL) {
        val key = action.payload.labelName?.trim()?.lowercase().orEmpty()
        if (key.isNotEmpty() && !map.containsKey(key)) {
          map[key] = idx
        }
      }
    }
    return map
  }

  private fun buildLoopStartToEndMap(actions: List<RecordedActionRecord>): Map<Int, Int> {
    val startIndicesByBlockId = mutableMapOf<String, Int>()
    val result = mutableMapOf<Int, Int>()
    actions.forEachIndexed { idx, action ->
      when (action.actionType) {
        RecordedActionType.LOOP_START -> {
          action.payload.loopBlockId?.trim()?.takeIf { it.isNotEmpty() }?.let { startIndicesByBlockId[it] = idx }
        }
        RecordedActionType.LOOP_END -> {
          action.payload.loopBlockId?.trim()?.let { id ->
            startIndicesByBlockId[id]?.let { startIdx -> result[startIdx] = idx }
          }
        }
        else -> Unit
      }
    }
    return result
  }

  private suspend fun updateLoopIndexVariable(
    context: AutomationContext,
    variableName: String?,
    iteration: Int,
  ) {
    val name = variableName?.trim()?.takeIf { it.isNotBlank() } ?: return
    val vm = variableManager ?: return
    runCatching {
      vm.setExecutionVariable(
        executionId = context.executionId,
        profileId = context.profileId,
        name = name,
        valueJson = iteration.toString(),
        scope = VariableScope.EXECUTION,
        source = "loop",
        description = "Loop iteration index ($iteration)",
      )
    }
  }

  /**
   * Navigates the bound tab to a URL for a NAVIGATE_URL step (supporting {{variable}} interpolation).
   */
  private suspend fun executeNavigateUrlStep(
    action: RecordedActionRecord,
    index: Int,
    context: AutomationContext,
    actionResults: MutableList<AutomationActionResult>,
    config: AutomationExecutionConfig,
    stepStart: Long,
    recordIntoActionResults: Boolean = true,
  ): AutomationContext? {
    val rawUrl = action.payload.navigateUrl?.trim().orEmpty()
    val resolvedUrl = if (VariableResolver.containsTemplateReference(rawUrl)) {
      val vm = variableManager
      if (vm == null) {
        failExecution(
          context = context,
          failedIndex = index,
          actionResults = actionResults,
          failure = AutomationFailure(
            category = AutomationFailureCategory.VARIABLE_NOT_FOUND,
            message = "Variable Manager is unavailable to resolve URL template in step #${action.sequenceNumber}.",
            isRetryable = false,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          ),
        )
        return null
      }
      when (val interpolated = vm.interpolateTemplate(rawUrl, executionId = context.executionId, profileId = context.profileId)) {
        is VariableResult.Success -> interpolated.value.trim()
        is VariableResult.Failure -> {
          failExecution(
            context = context,
            failedIndex = index,
            actionResults = actionResults,
            failure = AutomationFailure(
              category = AutomationFailureCategory.VARIABLE_NOT_FOUND,
              message = "Could not resolve URL variable in step #${action.sequenceNumber}: ${interpolated.message}",
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            ),
          )
          return null
        }
      }
    } else {
      rawUrl
    }

    val normalizedUrl = UrlNormalizer.normalizeStartUrl(resolvedUrl)
    if (normalizedUrl == null) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = "Step #${action.sequenceNumber} (Open URL) resolved to an invalid website address.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }

    val safeUrl = RecorderSensitiveDataGuard.sanitizeUrl(normalizedUrl)
    val existingPort = portProvider?.getExecutionPort(context.profileId, context.tabId)
    val loadWaiter = CompletableDeferred<Unit>()
    expectingStepNavigation = true
    pageLoadDeferred = loadWaiter

    controlMutex.withLock {
      if (_executionState.value.status == AutomationExecutionStatus.RUNNING) {
        transitionStateLocked(
          AutomationExecutionStatus.WAITING,
          currentPageUrl = safeUrl,
          statusMessage = "Opening $safeUrl...",
        )
      }
    }

    val dispatched = try {
      val viaNavigator = tabNavigator?.invoke(context.profileId, context.tabId, normalizedUrl) ?: false
      if (viaNavigator) true else (existingPort?.loadUrl(normalizedUrl) == true)
    } catch (t: Throwable) {
      if (t is CancellationException) throw t
      false
    }

    if (!dispatched) {
      expectingStepNavigation = false
      pageLoadDeferred = null
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.NAVIGATION_UNEXPECTED,
          message = "Failed to navigate browser tab to $safeUrl at step #${action.sequenceNumber}.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }

    val timeoutMs = config.timeoutPolicy.pageNavigationMillis.coerceAtLeast(1_000L)
    val startWaitClock = System.currentTimeMillis()
    val deadline = startWaitClock + timeoutMs
    var resolvedPort: AutomationWebViewPort? = null
    var loadCompleted = false
    var attemptedEnsure = false
    try {
      while (System.currentTimeMillis() < deadline) {
        cancelRequestedReason?.let { throw CancellationException(it) }
        var currentPort = portProvider?.getExecutionPort(context.profileId, context.tabId)
        if (
          (currentPort == null || currentPort.isDestroyed) &&
          !attemptedEnsure &&
          tabWebViewEnsurer != null &&
          System.currentTimeMillis() - startWaitClock >= 300L
        ) {
          attemptedEnsure = true
          runCatching { tabWebViewEnsurer?.invoke(context.profileId, context.tabId) }
          currentPort = portProvider?.getExecutionPort(context.profileId, context.tabId)
        }
        if (currentPort != null && !currentPort.isDestroyed) {
          resolvedPort = currentPort
          val onTarget = UrlNormalizer.isSameNavigationTarget(currentPort.currentUrl, normalizedUrl)
          val nonHomeReady = currentPort.currentUrl.isNotBlank() &&
            currentPort.currentUrl != UrlNormalizer.INTERNAL_HOME_URL &&
            !currentPort.isLoading
          if ((loadWaiter.isCompleted && nonHomeReady) || (onTarget && !currentPort.isLoading)) {
            loadCompleted = true
            break
          }
        }
        delay(50L)
      }
    } finally {
      expectingStepNavigation = false
      if (pageLoadDeferred === loadWaiter) {
        pageLoadDeferred = null
      }
    }

    val finalPort = resolvedPort ?: portProvider?.getExecutionPort(context.profileId, context.tabId)
    if (!loadCompleted || finalPort == null || finalPort.isDestroyed) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.TIMEOUT,
          message = "Timed out waiting for $safeUrl to load at step #${action.sequenceNumber}.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }

    val loadedSafeUrl = RecorderSensitiveDataGuard.sanitizeUrl(finalPort.currentUrl.ifBlank { normalizedUrl })
    val updatedCtx = context.copy(
      webViewInstanceId = finalPort.webViewInstanceId,
      currentPageUrl = loadedSafeUrl,
    )
    activeContext = updatedCtx
    controlMutex.withLock {
      if (_executionState.value.status == AutomationExecutionStatus.WAITING) {
        transitionStateLocked(AutomationExecutionStatus.RUNNING, currentPageUrl = loadedSafeUrl)
      }
    }

    val endedAt = System.currentTimeMillis()
    if (recordIntoActionResults && index in actionResults.indices) {
      val result = AutomationActionResult(
        id = "${context.executionId}_${action.sequenceNumber}_${action.id}",
        executionId = context.executionId,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        actionType = action.actionType.name,
        actionDescription = action.description,
        status = ActionExecutionStatus.SUCCEEDED,
        startedAtMillis = stepStart,
        endedAtMillis = endedAt,
        durationMillis = (endedAt - stepStart).coerceAtLeast(0L),
        diagnosticMessage = "Opened $loadedSafeUrl.",
      )
      actionResults[index] = result
      executionRepository.saveActionResult(result)
      _executionState.value = _executionState.value.copy(
        successfulActionCount = actionResults.count { it.status == ActionExecutionStatus.SUCCEEDED },
        currentPageUrl = loadedSafeUrl,
        actionResults = actionResults.toList(),
      )
    }
    emitDiagnostic(
      context = updatedCtx,
      type = AutomationDiagnosticEventType.ACTION_SUCCEEDED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Step #${action.sequenceNumber} (Open URL) navigated to $loadedSafeUrl.",
      actionId = action.id,
      sequenceNumber = action.sequenceNumber,
    )
    return updatedCtx
  }

  private enum class StepPreConditionDecision { PROCEED, SKIPPED, FAILED }

  private suspend fun evaluateStepPreCondition(
    action: RecordedActionRecord,
    index: Int,
    context: AutomationContext,
    actionResults: MutableList<AutomationActionResult>,
    stepStart: Long,
    recordIntoActionResults: Boolean,
  ): StepPreConditionDecision {
    val currentPort = portProvider?.getExecutionPort(context.profileId, context.tabId)
    if (currentPort == null || currentPort.isDestroyed) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.WEBVIEW_DESTROYED,
          message = "Active browser tab is unavailable to evaluate condition at step #${action.sequenceNumber}.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return StepPreConditionDecision.FAILED
    }

    val condOutcome = dispatcher.evaluateInlineCondition(
      action = action,
      context = context,
      port = currentPort,
      actionResultsSnapshot = actionResults.toList(),
      onDiagnostic = { type, severity, msg ->
        emitDiagnostic(
          context = context,
          type = type,
          severity = severity,
          message = msg,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      },
    )

    return when (condOutcome) {
      is ActionStepOutcome.Failed -> {
        failExecution(
          context = context,
          failedIndex = index,
          actionResults = actionResults,
          failure = condOutcome.failure.copy(
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          ),
        )
        StepPreConditionDecision.FAILED
      }
      is ActionStepOutcome.Succeeded -> {
        val summary = condOutcome.conditionSummary ?: action.payload.conditionSummary ?: "condition"
        val matched = condOutcome.conditionResult == true && !condOutcome.conditionSkippedBlockByPolicy
        _executionState.value = _executionState.value.copy(
          activeConditionSummary = summary,
          lastConditionResult = condOutcome.conditionResult,
          lastBranchDecision = if (matched) {
            "Step condition matched (TRUE)"
          } else {
            "Step skipped (condition FALSE)"
          },
        )
        if (!matched) {
          val endedAt = System.currentTimeMillis()
          val skipMsg = "Condition not met ($summary); step skipped."
          if (recordIntoActionResults && index in actionResults.indices) {
            val skippedResult = AutomationActionResult(
              id = "${context.executionId}_${action.sequenceNumber}_${action.id}",
              executionId = context.executionId,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
              actionType = action.actionType.name,
              actionDescription = action.description,
              status = ActionExecutionStatus.SKIPPED,
              startedAtMillis = stepStart,
              endedAtMillis = endedAt,
              durationMillis = (endedAt - stepStart).coerceAtLeast(0L),
              diagnosticMessage = skipMsg,
            )
            actionResults[index] = skippedResult
            executionRepository.saveActionResult(skippedResult)
            _executionState.value = _executionState.value.copy(
              skippedActionCount = actionResults.count { it.status == ActionExecutionStatus.SKIPPED },
              actionResults = actionResults.toList(),
            )
          }
          emitDiagnostic(
            context = context,
            type = AutomationDiagnosticEventType.CONDITIONAL_BRANCH_SKIPPED,
            severity = AutomationDiagnosticSeverity.INFO,
            message = "Step #${action.sequenceNumber} (${action.actionType.displayName}) skipped: $skipMsg",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
          StepPreConditionDecision.SKIPPED
        } else {
          StepPreConditionDecision.PROCEED
        }
      }
      else -> StepPreConditionDecision.PROCEED
    }
  }

  /**
   * Executes a SWITCH_PROFILE automation step:
   * 1) Evaluates any optional inline condition against the currently active profile BEFORE switching.
   *    If the condition evaluates to false (or skips by policy), keeps the active profile and continues.
   * 2) Resolves the target profile using SPECIFIC_NUMBER (#N / ID / {{variable}}), NEXT_PROFILE (N+1),
   *    or PREVIOUS_PROFILE (N-1) with optional wrap-around rotation.
   * 3) Safely coordinates ProfileSwitchGuard, switches the browser profile, waits for the new profile's
   *    WebView execution port to mount, updates execution context/state, and optionally opens navigateUrl.
   */
  private suspend fun executeSwitchProfileStep(
    action: RecordedActionRecord,
    index: Int,
    context: AutomationContext,
    actionResults: MutableList<AutomationActionResult>,
    config: AutomationExecutionConfig,
    stepStart: Long,
    recordIntoActionResults: Boolean = true,
  ): AutomationContext? {
    val payload = action.payload
    var conditionNote: String? = null

    if (!payload.conditionExpressionJson.isNullOrBlank()) {
      val currentPort = portProvider?.getExecutionPort(context.profileId, context.tabId)
      if (currentPort == null || currentPort.isDestroyed) {
        failExecution(
          context = context,
          failedIndex = index,
          actionResults = actionResults,
          failure = AutomationFailure(
            category = AutomationFailureCategory.WEBVIEW_DESTROYED,
            message = "Active browser tab is unavailable to evaluate Switch Profile condition at step #${action.sequenceNumber}.",
            isRetryable = false,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          ),
        )
        return null
      }

      val condOutcome = dispatcher.evaluateInlineCondition(
        action = action,
        context = context,
        port = currentPort,
        actionResultsSnapshot = actionResults.toList(),
        onDiagnostic = { type, severity, msg ->
          emitDiagnostic(
            context = context,
            type = type,
            severity = severity,
            message = msg,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        },
      )

      when (condOutcome) {
        is ActionStepOutcome.Failed -> {
          failExecution(
            context = context,
            failedIndex = index,
            actionResults = actionResults,
            failure = condOutcome.failure.copy(
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            ),
          )
          return null
        }
        is ActionStepOutcome.Succeeded -> {
          val summary = condOutcome.conditionSummary ?: payload.conditionSummary ?: "condition"
          _executionState.value = _executionState.value.copy(
            activeConditionSummary = summary,
            lastConditionResult = condOutcome.conditionResult,
            lastBranchDecision = if (condOutcome.conditionResult == true && !condOutcome.conditionSkippedBlockByPolicy) {
              "Switch profile condition matched (TRUE)"
            } else {
              "Switch profile skipped (condition FALSE)"
            },
          )
          if (condOutcome.conditionSkippedBlockByPolicy || condOutcome.conditionResult != true) {
            val endedAt = System.currentTimeMillis()
            val skipMsg = "Condition not met ($summary); stayed on active profile."
            if (recordIntoActionResults && index in actionResults.indices) {
              val skippedResult = AutomationActionResult(
                id = "${context.executionId}_${action.sequenceNumber}_${action.id}",
                executionId = context.executionId,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
                actionType = action.actionType.name,
                actionDescription = action.description,
                status = ActionExecutionStatus.SKIPPED,
                startedAtMillis = stepStart,
                endedAtMillis = endedAt,
                durationMillis = (endedAt - stepStart).coerceAtLeast(0L),
                diagnosticMessage = skipMsg,
              )
              actionResults[index] = skippedResult
              executionRepository.saveActionResult(skippedResult)
              _executionState.value = _executionState.value.copy(
                skippedActionCount = actionResults.count { it.status == ActionExecutionStatus.SKIPPED },
                actionResults = actionResults.toList(),
              )
            }
            emitDiagnostic(
              context = context,
              type = AutomationDiagnosticEventType.CONDITIONAL_BRANCH_SKIPPED,
              severity = AutomationDiagnosticSeverity.INFO,
              message = "Step #${action.sequenceNumber} (Switch Profile) skipped: $skipMsg",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
            return context
          }
          conditionNote = "Condition matched ($summary)"
        }
        else -> {
          failExecution(
            context = context,
            failedIndex = index,
            actionResults = actionResults,
            failure = AutomationFailure(
              category = AutomationFailureCategory.EVALUATION_FAILED,
              message = "Unexpected condition evaluation outcome at Switch Profile step #${action.sequenceNumber}.",
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            ),
          )
          return null
        }
      }
    }

    val directoryProvider = profileDirectoryProvider
    val switcher = profileSwitcher
    if (directoryProvider == null || switcher == null) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
          message = "Profile switching is unavailable in the current runtime environment (step #${action.sequenceNumber}).",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }

    val profiles = directoryProvider()
      .sortedWith(compareBy<AutomationProfileInfo>({ it.profileNumber }, { !it.isDefault }, { it.id }))
    if (profiles.isEmpty()) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = "No browser profiles are available to switch to at step #${action.sequenceNumber}.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }

    val currentIndex = profiles.indexOfFirst { it.id == context.profileId }
    val mode = payload.resolvedProfileSwitchMode()
    val targetProfile: AutomationProfileInfo = when (mode) {
      ProfileSwitchTargetMode.SPECIFIC_NUMBER -> {
        val rawExpr = payload.targetProfileNumberExpression?.trim().orEmpty()
        if (rawExpr.isNotBlank()) {
          val resolvedExpr = if (VariableResolver.containsTemplateReference(rawExpr)) {
            val vm = variableManager
            if (vm == null) {
              failExecution(
                context = context,
                failedIndex = index,
                actionResults = actionResults,
                failure = AutomationFailure(
                  category = AutomationFailureCategory.VARIABLE_NOT_FOUND,
                  message = "Variable Manager is unavailable to resolve profile number \"$rawExpr\" at step #${action.sequenceNumber}.",
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                ),
              )
              return null
            }
            when (val interpolated = vm.interpolateTemplate(rawExpr, executionId = context.executionId, profileId = context.profileId)) {
              is VariableResult.Success -> interpolated.value.trim()
              is VariableResult.Failure -> {
                failExecution(
                  context = context,
                  failedIndex = index,
                  actionResults = actionResults,
                  failure = AutomationFailure(
                    category = AutomationFailureCategory.VARIABLE_NOT_FOUND,
                    message = "Could not resolve profile number variable \"$rawExpr\" at step #${action.sequenceNumber}: ${interpolated.message}",
                    isRetryable = false,
                    actionId = action.id,
                    sequenceNumber = action.sequenceNumber,
                  ),
                )
                return null
              }
            }
          } else {
            rawExpr
          }
          val parsedNumber = resolvedExpr.removePrefix("#").trim().toDoubleOrNull()?.toInt()
          if (parsedNumber == null || parsedNumber < 1) {
            failExecution(
              context = context,
              failedIndex = index,
              actionResults = actionResults,
              failure = AutomationFailure(
                category = AutomationFailureCategory.VALIDATION_ERROR,
                message = "Profile number expression \"$rawExpr\" resolved to \"$resolvedExpr\" (expected profile number >= 1) at step #${action.sequenceNumber}.",
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              ),
            )
            return null
          }
          profiles.firstOrNull { it.profileNumber == parsedNumber }.also { match ->
            if (match == null) {
              failExecution(
                context = context,
                failedIndex = index,
                actionResults = actionResults,
                failure = AutomationFailure(
                  category = AutomationFailureCategory.VALIDATION_ERROR,
                  message = "Profile #$parsedNumber does not exist (available: ${profiles.joinToString { "#${it.profileNumber}" }}) at step #${action.sequenceNumber}.",
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                ),
              )
            }
          }
        } else if (payload.targetProfileNumber != null) {
          val num = payload.targetProfileNumber!!
          profiles.firstOrNull { it.profileNumber == num }.also { match ->
            if (match == null) {
              failExecution(
                context = context,
                failedIndex = index,
                actionResults = actionResults,
                failure = AutomationFailure(
                  category = AutomationFailureCategory.VALIDATION_ERROR,
                  message = "Profile #$num does not exist (available: ${profiles.joinToString { "#${it.profileNumber}" }}) at step #${action.sequenceNumber}.",
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                ),
              )
            }
          }
        } else if (!payload.targetProfileId.isNullOrBlank()) {
          profiles.firstOrNull { it.id == payload.targetProfileId }.also { match ->
            if (match == null) {
              failExecution(
                context = context,
                failedIndex = index,
                actionResults = actionResults,
                failure = AutomationFailure(
                  category = AutomationFailureCategory.VALIDATION_ERROR,
                  message = "Selected target profile (${payload.targetProfileName ?: payload.targetProfileId}) no longer exists at step #${action.sequenceNumber}.",
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                ),
              )
            }
          }
        } else {
          failExecution(
            context = context,
            failedIndex = index,
            actionResults = actionResults,
            failure = AutomationFailure(
              category = AutomationFailureCategory.VALIDATION_ERROR,
              message = "Switch Profile step #${action.sequenceNumber} is missing a target profile number.",
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            ),
          )
          null
        }
      }
      ProfileSwitchTargetMode.NEXT_PROFILE -> {
        when {
          currentIndex < 0 -> profiles.first()
          currentIndex + 1 < profiles.size -> profiles[currentIndex + 1]
          payload.switchProfileWrapAround -> profiles.first()
          else -> {
            val current = profiles[currentIndex]
            failExecution(
              context = context,
              failedIndex = index,
              actionResults = actionResults,
              failure = AutomationFailure(
                category = AutomationFailureCategory.VALIDATION_ERROR,
                message = "Reached last profile (#${current.profileNumber} ${current.profileName}) and rotation wrap-around is disabled at step #${action.sequenceNumber}.",
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              ),
            )
            null
          }
        }
      }
      ProfileSwitchTargetMode.PREVIOUS_PROFILE -> {
        when {
          currentIndex < 0 -> profiles.last()
          currentIndex - 1 >= 0 -> profiles[currentIndex - 1]
          payload.switchProfileWrapAround -> profiles.last()
          else -> {
            val current = profiles[currentIndex]
            failExecution(
              context = context,
              failedIndex = index,
              actionResults = actionResults,
              failure = AutomationFailure(
                category = AutomationFailureCategory.VALIDATION_ERROR,
                message = "Already on first profile (#${current.profileNumber} ${current.profileName}) and rotation wrap-around is disabled at step #${action.sequenceNumber}.",
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              ),
            )
            null
          }
        }
      }
    } ?: return null

    var updatedCtx = context
    var switchSummary = "Already active on Profile #${targetProfile.profileNumber} (${targetProfile.profileName})."

    if (targetProfile.id != context.profileId) {
      controlMutex.withLock {
        if (_executionState.value.status == AutomationExecutionStatus.RUNNING) {
          transitionStateLocked(
            AutomationExecutionStatus.WAITING,
            statusMessage = "Switching to Profile #${targetProfile.profileNumber} (${targetProfile.profileName})...",
          )
        }
      }

      expectingProfileSwitch = true
      var switchOutcome: AutomationProfileSwitchOutcome? = null
      try {
        switchGuard.clearActiveAutomationAction()
        when (val switchRes = switcher(targetProfile.id)) {
          is AppResult.Failure -> {
            failExecution(
              context = context,
              failedIndex = index,
              actionResults = actionResults,
              failure = AutomationFailure(
                category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
                message = "Failed to switch to Profile #${targetProfile.profileNumber} (${targetProfile.profileName}): ${switchRes.error.message}",
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              ),
            )
            return null
          }
          is AppResult.Success -> {
            switchOutcome = switchRes.value
          }
        }

        val outcome = switchOutcome!!
        activeProfileId = outcome.profileId
        activeTabId = outcome.activeTabId
        activePageUrl = outcome.activeTabUrl

        val isTargetOnHomePage = outcome.activeTabUrl.isBlank() ||
          outcome.activeTabUrl == UrlNormalizer.INTERNAL_HOME_URL
        val willNavigateImmediately = !payload.navigateUrl.isNullOrBlank()
        val waitTimeoutMs = when {
          isTargetOnHomePage && willNavigateImmediately -> 400L
          isTargetOnHomePage -> 800L
          else -> config.timeoutPolicy.pageNavigationMillis.coerceIn(3_000L, 12_000L)
        }
        val startWaitClock = System.currentTimeMillis()
        val deadline = startWaitClock + waitTimeoutMs
        var mountedPort: AutomationWebViewPort? = null
        var attemptedEnsure = false
        while (System.currentTimeMillis() < deadline) {
          cancelRequestedReason?.let { throw CancellationException(it) }
          var candidate = portProvider?.getExecutionPort(outcome.profileId, outcome.activeTabId)
          if (
            (candidate == null || candidate.isDestroyed) &&
            !isTargetOnHomePage &&
            !willNavigateImmediately &&
            !attemptedEnsure &&
            tabWebViewEnsurer != null &&
            System.currentTimeMillis() - startWaitClock >= 300L
          ) {
            attemptedEnsure = true
            runCatching { tabWebViewEnsurer?.invoke(outcome.profileId, outcome.activeTabId) }
            candidate = portProvider?.getExecutionPort(outcome.profileId, outcome.activeTabId)
          }
          if (candidate != null && !candidate.isDestroyed) {
            if (attemptedEnsure && candidate.isLoading && System.currentTimeMillis() < deadline) {
              delay(60L)
              continue
            }
            mountedPort = candidate
            break
          }
          delay(60L)
        }

        if (mountedPort == null && !isTargetOnHomePage && !willNavigateImmediately) {
          failExecution(
            context = context,
            failedIndex = index,
            actionResults = actionResults,
            failure = AutomationFailure(
              category = AutomationFailureCategory.WEBVIEW_DESTROYED,
              message = "Timed out waiting for Profile #${outcome.profileNumber} (${outcome.profileName}) WebView to become ready.",
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            ),
          )
          return null
        }

        val resolvedUrl = RecorderSensitiveDataGuard.sanitizeUrl(
          mountedPort?.currentUrl?.takeIf { it.isNotBlank() } ?: outcome.activeTabUrl
        )
        activePageUrl = resolvedUrl
        updatedCtx = context.copy(
          profileId = outcome.profileId,
          tabId = outcome.activeTabId,
          webViewInstanceId = mountedPort?.webViewInstanceId.orEmpty(),
          currentPageUrl = resolvedUrl,
        )
        activeContext = updatedCtx

        controlMutex.withLock {
          if (_executionState.value.status == AutomationExecutionStatus.WAITING || _executionState.value.status == AutomationExecutionStatus.RUNNING) {
            _executionState.value = _executionState.value.copy(
              profileId = updatedCtx.profileId,
              tabId = updatedCtx.tabId,
              currentPageUrl = updatedCtx.currentPageUrl,
              status = AutomationExecutionStatus.RUNNING,
              statusMessage = "Switched to Profile #${outcome.profileNumber} (${outcome.profileName}).",
            )
          }
        }

        val wrappedNote = if (
          (mode == ProfileSwitchTargetMode.NEXT_PROFILE && currentIndex == profiles.lastIndex && targetProfile.id == profiles.first().id) ||
          (mode == ProfileSwitchTargetMode.PREVIOUS_PROFILE && currentIndex == 0 && targetProfile.id == profiles.last().id)
        ) " (rotated)" else ""
        switchSummary = "Switched to Profile #${outcome.profileNumber} (${outcome.profileName})$wrappedNote."
      } finally {
        expectingProfileSwitch = false
        if (_executionState.value.status.isActive()) {
          val boundTabId = activeContext?.tabId ?: updatedCtx.tabId
          switchGuard.registerActiveAutomationAction(
            reason = "Executing automation \"${_executionState.value.recordingName}\" on tab $boundTabId.",
            onPauseRequested = null,
          )
        }
      }
    }

    if (!payload.navigateUrl.isNullOrBlank()) {
      updatedCtx = executeNavigateUrlStep(
        action = action,
        index = index,
        context = updatedCtx,
        actionResults = actionResults,
        config = config,
        stepStart = stepStart,
        recordIntoActionResults = false,
      ) ?: return null
      switchSummary = "$switchSummary Opened ${updatedCtx.currentPageUrl}."
    }

    val fullMessage = listOfNotNull(conditionNote, switchSummary).joinToString(" • ")
    val endedAt = System.currentTimeMillis()
    if (recordIntoActionResults && index in actionResults.indices) {
      val result = AutomationActionResult(
        id = "${context.executionId}_${action.sequenceNumber}_${action.id}",
        executionId = context.executionId,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        actionType = action.actionType.name,
        actionDescription = action.description,
        status = ActionExecutionStatus.SUCCEEDED,
        startedAtMillis = stepStart,
        endedAtMillis = endedAt,
        durationMillis = (endedAt - stepStart).coerceAtLeast(0L),
        diagnosticMessage = fullMessage,
      )
      actionResults[index] = result
      executionRepository.saveActionResult(result)
      _executionState.value = _executionState.value.copy(
        successfulActionCount = actionResults.count { it.status == ActionExecutionStatus.SUCCEEDED },
        profileId = updatedCtx.profileId,
        tabId = updatedCtx.tabId,
        currentPageUrl = updatedCtx.currentPageUrl,
        actionResults = actionResults.toList(),
      )
    }

    emitDiagnostic(
      context = updatedCtx,
      type = AutomationDiagnosticEventType.ACTION_SUCCEEDED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Step #${action.sequenceNumber} (Switch Profile): $fullMessage",
      actionId = action.id,
      sequenceNumber = action.sequenceNumber,
    )
    return updatedCtx
  }

  /**
   * Executes a SWITCH_TAB automation step within the currently active browser profile:
   * supports Tab #N (or {{variable}}), Next Tab (N+1, optional wrap), Previous Tab (N-1, optional wrap),
   * and New Tab, plus optional post-switch URL navigation.
   */
  private suspend fun executeSwitchTabStep(
    action: RecordedActionRecord,
    index: Int,
    context: AutomationContext,
    actionResults: MutableList<AutomationActionResult>,
    config: AutomationExecutionConfig,
    stepStart: Long,
    recordIntoActionResults: Boolean = true,
  ): AutomationContext? {
    val directoryProvider = tabDirectoryProvider
    val switcher = tabSwitcher
    if (directoryProvider == null || switcher == null) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
          message = "Tab switching is unavailable in the current runtime environment (step #${action.sequenceNumber}).",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }

    val payload = action.payload
    val mode = payload.resolvedTabSwitchMode()
    val tabs = directoryProvider().sortedBy { it.tabNumber }
    val currentIndex = tabs.indexOfFirst { it.id == context.tabId || it.isActive }
    var targetTabId: String? = null
    var openNewTab = false
    var wrappedNote = ""

    when (mode) {
      TabSwitchTargetMode.NEW_TAB -> {
        openNewTab = true
      }
      TabSwitchTargetMode.SPECIFIC_NUMBER -> {
        if (tabs.isEmpty()) {
          failExecution(
            context = context,
            failedIndex = index,
            actionResults = actionResults,
            failure = AutomationFailure(
              category = AutomationFailureCategory.VALIDATION_ERROR,
              message = "No browser tabs are open in the active profile (step #${action.sequenceNumber}).",
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            ),
          )
          return null
        }
        val rawExpr = payload.targetTabNumberExpression?.trim().orEmpty()
        val resolvedNum: Int? = if (rawExpr.isNotBlank()) {
          val resolvedExpr = if (VariableResolver.containsTemplateReference(rawExpr)) {
            val vm = variableManager
            if (vm == null) {
              failExecution(
                context = context,
                failedIndex = index,
                actionResults = actionResults,
                failure = AutomationFailure(
                  category = AutomationFailureCategory.VALIDATION_ERROR,
                  message = "Variable resolution is unavailable for Switch Tab expression \"$rawExpr\" at step #${action.sequenceNumber}.",
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                ),
              )
              return null
            }
            when (val res = vm.interpolateTemplate(rawExpr, executionId = context.executionId, profileId = context.profileId)) {
              is VariableResult.Success -> res.value.trim()
              is VariableResult.Failure -> {
                failExecution(
                  context = context,
                  failedIndex = index,
                  actionResults = actionResults,
                  failure = AutomationFailure(
                    category = AutomationFailureCategory.VARIABLE_NOT_FOUND,
                    message = "Failed to resolve Switch Tab expression \"$rawExpr\": ${res.message}",
                    isRetryable = false,
                    actionId = action.id,
                    sequenceNumber = action.sequenceNumber,
                  ),
                )
                return null
              }
            }
          } else {
            rawExpr
          }
          resolvedExpr.trim().removePrefix("#").toIntOrNull()
        } else {
          payload.targetTabNumber
        }

        val targetTab = resolvedNum?.let { num ->
          tabs.firstOrNull { it.tabNumber == num } ?: tabs.getOrNull(num - 1)
        }
        if (targetTab == null) {
          val availableNums = tabs.joinToString(", ") { "#${it.tabNumber}" }
          failExecution(
            context = context,
            failedIndex = index,
            actionResults = actionResults,
            failure = AutomationFailure(
              category = AutomationFailureCategory.VALIDATION_ERROR,
              message = "Target Tab #${resolvedNum ?: "?"} was not found at step #${action.sequenceNumber}. Open tabs: $availableNums.",
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            ),
          )
          return null
        }
        targetTabId = targetTab.id
      }
      TabSwitchTargetMode.NEXT_TAB -> {
        if (tabs.isEmpty()) {
          openNewTab = true
        } else {
          val baseIdx = if (currentIndex >= 0) currentIndex else 0
          val nextIdx = baseIdx + 1
          val resolved = if (nextIdx < tabs.size) {
            tabs[nextIdx]
          } else if (payload.switchTabWrapAround) {
            wrappedNote = " (rotated)"
            tabs.first()
          } else {
            failExecution(
              context = context,
              failedIndex = index,
              actionResults = actionResults,
              failure = AutomationFailure(
                category = AutomationFailureCategory.VALIDATION_ERROR,
                message = "Already on the last tab (#${tabs.last().tabNumber}) and wrap-around rotation is disabled (step #${action.sequenceNumber}).",
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              ),
            )
            return null
          }
          targetTabId = resolved.id
        }
      }
      TabSwitchTargetMode.PREVIOUS_TAB -> {
        if (tabs.isEmpty()) {
          openNewTab = true
        } else {
          val baseIdx = if (currentIndex >= 0) currentIndex else 0
          val prevIdx = baseIdx - 1
          val resolved = if (prevIdx >= 0) {
            tabs[prevIdx]
          } else if (payload.switchTabWrapAround) {
            wrappedNote = " (rotated)"
            tabs.last()
          } else {
            failExecution(
              context = context,
              failedIndex = index,
              actionResults = actionResults,
              failure = AutomationFailure(
                category = AutomationFailureCategory.VALIDATION_ERROR,
                message = "Already on the first tab (#${tabs.first().tabNumber}) and wrap-around rotation is disabled (step #${action.sequenceNumber}).",
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              ),
            )
            return null
          }
          targetTabId = resolved.id
        }
      }
    }

    var updatedCtx = context
    var switchSummary: String
    expectingProfileSwitch = true
    try {
      val switchResult = switcher(targetTabId, openNewTab, null)
      if (switchResult is AppResult.Failure) {
        failExecution(
          context = context,
          failedIndex = index,
          actionResults = actionResults,
          failure = AutomationFailure(
            category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
            message = "Failed to switch tab at step #${action.sequenceNumber}: ${switchResult.error.message}",
            isRetryable = false,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          ),
        )
        return null
      }
      val outcome = (switchResult as AppResult.Success).value
      activeProfileId = outcome.profileId
      activeTabId = outcome.tabId

      val isTargetOnHomePage = outcome.tabUrl.isBlank() || outcome.tabUrl == UrlNormalizer.INTERNAL_HOME_URL
      val willNavigateImmediately = !payload.navigateUrl.isNullOrBlank()
      val waitTimeoutMs = when {
        isTargetOnHomePage && willNavigateImmediately -> 250L
        isTargetOnHomePage -> 400L
        else -> config.timeoutPolicy.pageNavigationMillis.coerceIn(2_000L, 10_000L)
      }
      val startWaitClock = System.currentTimeMillis()
      val deadline = startWaitClock + waitTimeoutMs
      var mountedPort: AutomationWebViewPort? = null
      var attemptedEnsure = false
      while (System.currentTimeMillis() < deadline) {
        cancelRequestedReason?.let { throw CancellationException(it) }
        var candidate = portProvider?.getExecutionPort(outcome.profileId, outcome.tabId)
        if (
          (candidate == null || candidate.isDestroyed) &&
          !isTargetOnHomePage &&
          !willNavigateImmediately &&
          !attemptedEnsure &&
          tabWebViewEnsurer != null &&
          System.currentTimeMillis() - startWaitClock >= 300L
        ) {
          attemptedEnsure = true
          runCatching { tabWebViewEnsurer?.invoke(outcome.profileId, outcome.tabId) }
          candidate = portProvider?.getExecutionPort(outcome.profileId, outcome.tabId)
        }
        if (candidate != null && !candidate.isDestroyed) {
          if (attemptedEnsure && candidate.isLoading && System.currentTimeMillis() < deadline) {
            delay(50L)
            continue
          }
          mountedPort = candidate
          break
        }
        delay(50L)
      }

      if (mountedPort == null && !isTargetOnHomePage && !willNavigateImmediately) {
        failExecution(
          context = context,
          failedIndex = index,
          actionResults = actionResults,
          failure = AutomationFailure(
            category = AutomationFailureCategory.WEBVIEW_DESTROYED,
            message = "Timed out waiting for Tab #${outcome.tabNumber} (${outcome.tabTitle}) WebView to become ready.",
            isRetryable = false,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          ),
        )
        return null
      }

      val resolvedUrl = RecorderSensitiveDataGuard.sanitizeUrl(
        mountedPort?.currentUrl?.takeIf { it.isNotBlank() } ?: outcome.tabUrl
      )
      activePageUrl = resolvedUrl
      updatedCtx = context.copy(
        profileId = outcome.profileId,
        tabId = outcome.tabId,
        webViewInstanceId = mountedPort?.webViewInstanceId.orEmpty(),
        currentPageUrl = resolvedUrl,
      )
      activeContext = updatedCtx

      runCatching {
        variableManager?.setExecutionVariable(
          executionId = updatedCtx.executionId,
          profileId = updatedCtx.profileId,
          name = "active_tab_number",
          valueJson = outcome.tabNumber.toString(),
          scope = VariableScope.EXECUTION,
          source = "switch_tab",
        )
        variableManager?.setExecutionVariable(
          executionId = updatedCtx.executionId,
          profileId = updatedCtx.profileId,
          name = "active_tab_title",
          valueJson = kotlinx.serialization.json.JsonPrimitive(outcome.tabTitle).toString(),
          scope = VariableScope.EXECUTION,
          source = "switch_tab",
        )
        variableManager?.setExecutionVariable(
          executionId = updatedCtx.executionId,
          profileId = updatedCtx.profileId,
          name = "active_tab_url",
          valueJson = kotlinx.serialization.json.JsonPrimitive(resolvedUrl).toString(),
          scope = VariableScope.EXECUTION,
          source = "switch_tab",
        )
      }

      switchSummary = if (openNewTab) {
        "Opened New Tab #${outcome.tabNumber}."
      } else {
        "Switched to Tab #${outcome.tabNumber} (${outcome.tabTitle.ifBlank { resolvedUrl }})$wrappedNote."
      }
      controlMutex.withLock {
        if (_executionState.value.status == AutomationExecutionStatus.WAITING || _executionState.value.status == AutomationExecutionStatus.RUNNING) {
          _executionState.value = _executionState.value.copy(
            profileId = updatedCtx.profileId,
            tabId = updatedCtx.tabId,
            currentPageUrl = updatedCtx.currentPageUrl,
            status = AutomationExecutionStatus.RUNNING,
            statusMessage = switchSummary,
          )
        }
      }
    } finally {
      expectingProfileSwitch = false
    }

    if (!payload.navigateUrl.isNullOrBlank()) {
      updatedCtx = executeNavigateUrlStep(
        action = action,
        index = index,
        context = updatedCtx,
        actionResults = actionResults,
        config = config,
        stepStart = stepStart,
        recordIntoActionResults = false,
      ) ?: return null
      switchSummary = "$switchSummary Opened ${updatedCtx.currentPageUrl}."
    }

    val endedAt = System.currentTimeMillis()
    if (recordIntoActionResults && index in actionResults.indices) {
      val result = AutomationActionResult(
        id = "${context.executionId}_${action.sequenceNumber}_${action.id}",
        executionId = context.executionId,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        actionType = action.actionType.name,
        actionDescription = action.description,
        status = ActionExecutionStatus.SUCCEEDED,
        startedAtMillis = stepStart,
        endedAtMillis = endedAt,
        durationMillis = (endedAt - stepStart).coerceAtLeast(0L),
        diagnosticMessage = switchSummary,
      )
      actionResults[index] = result
      executionRepository.saveActionResult(result)
      _executionState.value = _executionState.value.copy(
        successfulActionCount = actionResults.count { it.status == ActionExecutionStatus.SUCCEEDED },
        profileId = updatedCtx.profileId,
        tabId = updatedCtx.tabId,
        currentPageUrl = updatedCtx.currentPageUrl,
        actionResults = actionResults.toList(),
      )
    }

    emitDiagnostic(
      context = updatedCtx,
      type = AutomationDiagnosticEventType.ACTION_SUCCEEDED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Step #${action.sequenceNumber} (Switch Tab): $switchSummary",
      actionId = action.id,
      sequenceNumber = action.sequenceNumber,
    )
    return updatedCtx
  }

  /**
   * Executes an OPEN_BOOKMARK automation step by resolving a universal bookmark (#1, #2, ...,
   * {{variable}}, or bookmarkId) and opening it in the current tab or a new tab.
   */
  private suspend fun executeOpenBookmarkStep(
    action: RecordedActionRecord,
    index: Int,
    context: AutomationContext,
    actionResults: MutableList<AutomationActionResult>,
    config: AutomationExecutionConfig,
    stepStart: Long,
    recordIntoActionResults: Boolean = true,
  ): AutomationContext? {
    val directoryProvider = bookmarkDirectoryProvider
    if (directoryProvider == null) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
          message = "Universal bookmarks are unavailable in the current runtime environment (step #${action.sequenceNumber}).",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }

    val payload = action.payload
    val bookmarks = directoryProvider().sortedBy { it.bookmarkNumber }
    if (bookmarks.isEmpty()) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = "No universal bookmarks are saved yet (step #${action.sequenceNumber}).",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }

    val rawExpr = payload.targetBookmarkNumberExpression?.trim().orEmpty()
    val resolvedNum: Int? = if (rawExpr.isNotBlank()) {
      val resolvedExpr = if (VariableResolver.containsTemplateReference(rawExpr)) {
        val vm = variableManager
        if (vm == null) {
          failExecution(
            context = context,
            failedIndex = index,
            actionResults = actionResults,
            failure = AutomationFailure(
              category = AutomationFailureCategory.VALIDATION_ERROR,
              message = "Variable resolution is unavailable for Open Bookmark expression \"$rawExpr\" at step #${action.sequenceNumber}.",
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            ),
          )
          return null
        }
        when (val res = vm.interpolateTemplate(rawExpr, executionId = context.executionId, profileId = context.profileId)) {
          is VariableResult.Success -> res.value.trim()
          is VariableResult.Failure -> {
            failExecution(
              context = context,
              failedIndex = index,
              actionResults = actionResults,
              failure = AutomationFailure(
                category = AutomationFailureCategory.VARIABLE_NOT_FOUND,
                message = "Failed to resolve Open Bookmark expression \"$rawExpr\": ${res.message}",
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              ),
            )
            return null
          }
        }
      } else {
        rawExpr
      }
      resolvedExpr.trim().removePrefix("#").toIntOrNull()
    } else {
      payload.targetBookmarkNumber
    }

    val targetBookmark = resolvedNum?.let { num ->
      bookmarks.firstOrNull { it.bookmarkNumber == num } ?: bookmarks.getOrNull(num - 1)
    } ?: payload.targetBookmarkId?.trim()?.takeIf { it.isNotBlank() }?.let { id ->
      bookmarks.firstOrNull { it.id == id }
    }

    if (targetBookmark == null) {
      val available = bookmarks.joinToString(", ") { "#${it.bookmarkNumber} (${it.title})" }
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = "Universal Bookmark #${resolvedNum ?: "?"} was not found at step #${action.sequenceNumber}. Saved bookmarks: $available.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }

    var updatedCtx = context
    if (payload.openBookmarkInNewTab) {
      val switcher = tabSwitcher
      if (switcher == null) {
        failExecution(
          context = context,
          failedIndex = index,
          actionResults = actionResults,
          failure = AutomationFailure(
            category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
            message = "Opening a bookmark in a new tab is unavailable in this runtime environment (step #${action.sequenceNumber}).",
            isRetryable = false,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          ),
        )
        return null
      }
      expectingProfileSwitch = true
      try {
        val tabRes = switcher(null, true, null)
        if (tabRes is AppResult.Failure) {
          failExecution(
            context = context,
            failedIndex = index,
            actionResults = actionResults,
            failure = AutomationFailure(
              category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
              message = "Failed to open new tab for Bookmark #${targetBookmark.bookmarkNumber}: ${tabRes.error.message}",
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            ),
          )
          return null
        }
        val outcome = (tabRes as AppResult.Success).value
        activeProfileId = outcome.profileId
        activeTabId = outcome.tabId
        updatedCtx = context.copy(
          profileId = outcome.profileId,
          tabId = outcome.tabId,
          webViewInstanceId = "",
          currentPageUrl = outcome.tabUrl,
        )
        activeContext = updatedCtx
        runCatching {
          variableManager?.setExecutionVariable(
            executionId = updatedCtx.executionId,
            profileId = updatedCtx.profileId,
            name = "active_tab_number",
            valueJson = outcome.tabNumber.toString(),
            scope = VariableScope.EXECUTION,
            source = "open_bookmark",
          )
        }
      } finally {
        expectingProfileSwitch = false
      }
    }

    val navAction = action.copy(payload = payload.copy(navigateUrl = targetBookmark.url))
    updatedCtx = executeNavigateUrlStep(
      action = navAction,
      index = index,
      context = updatedCtx,
      actionResults = actionResults,
      config = config,
      stepStart = stepStart,
      recordIntoActionResults = false,
    ) ?: return null

    runCatching {
      variableManager?.setExecutionVariable(
        executionId = updatedCtx.executionId,
        profileId = updatedCtx.profileId,
        name = "active_bookmark_number",
        valueJson = targetBookmark.bookmarkNumber.toString(),
        scope = VariableScope.EXECUTION,
        source = "open_bookmark",
      )
      variableManager?.setExecutionVariable(
        executionId = updatedCtx.executionId,
        profileId = updatedCtx.profileId,
        name = "active_bookmark_title",
        valueJson = kotlinx.serialization.json.JsonPrimitive(targetBookmark.title).toString(),
        scope = VariableScope.EXECUTION,
        source = "open_bookmark",
      )
      variableManager?.setExecutionVariable(
        executionId = updatedCtx.executionId,
        profileId = updatedCtx.profileId,
        name = "active_bookmark_url",
        valueJson = kotlinx.serialization.json.JsonPrimitive(targetBookmark.url).toString(),
        scope = VariableScope.EXECUTION,
        source = "open_bookmark",
      )
    }

    val summary = buildString {
      append("Opened Universal Bookmark #${targetBookmark.bookmarkNumber} (${targetBookmark.title})")
      if (payload.openBookmarkInNewTab) append(" in new tab")
      append(".")
    }
    val endedAt = System.currentTimeMillis()
    if (recordIntoActionResults && index in actionResults.indices) {
      val result = AutomationActionResult(
        id = "${context.executionId}_${action.sequenceNumber}_${action.id}",
        executionId = context.executionId,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        actionType = action.actionType.name,
        actionDescription = action.description,
        status = ActionExecutionStatus.SUCCEEDED,
        startedAtMillis = stepStart,
        endedAtMillis = endedAt,
        durationMillis = (endedAt - stepStart).coerceAtLeast(0L),
        diagnosticMessage = summary,
      )
      actionResults[index] = result
      executionRepository.saveActionResult(result)
      _executionState.value = _executionState.value.copy(
        successfulActionCount = actionResults.count { it.status == ActionExecutionStatus.SUCCEEDED },
        profileId = updatedCtx.profileId,
        tabId = updatedCtx.tabId,
        currentPageUrl = updatedCtx.currentPageUrl,
        actionResults = actionResults.toList(),
      )
    }

    emitDiagnostic(
      context = updatedCtx,
      type = AutomationDiagnosticEventType.ACTION_SUCCEEDED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Step #${action.sequenceNumber} (Open Bookmark): $summary",
      actionId = action.id,
      sequenceNumber = action.sequenceNumber,
    )
    return updatedCtx
  }

  private suspend fun executeBrowserActionStep(
    action: RecordedActionRecord,
    index: Int,
    context: AutomationContext,
    actionResults: MutableList<AutomationActionResult>,
    config: AutomationExecutionConfig,
    stepStart: Long,
    recordIntoActionResults: Boolean = true,
  ): AutomationContext? {
    val handler = browserActionHandler
    if (handler == null) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
          message = "Browser navigation actions are unavailable in this runtime environment (step #${action.sequenceNumber}).",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }

    val mapped = when (action.payload.resolvedBrowserActionType()) {
      BrowserNavigationActionType.BACK -> AutomationBrowserNavAction.BACK
      BrowserNavigationActionType.FORWARD -> AutomationBrowserNavAction.FORWARD
      BrowserNavigationActionType.RELOAD -> AutomationBrowserNavAction.RELOAD
      BrowserNavigationActionType.HOME -> AutomationBrowserNavAction.HOME
      BrowserNavigationActionType.SET_USER_AGENT -> {
        if (action.payload.userAgentMode?.trim()?.uppercase() == "MOBILE") {
          AutomationBrowserNavAction.SET_USER_AGENT_MOBILE
        } else {
          AutomationBrowserNavAction.SET_USER_AGENT_DESKTOP
        }
      }
    }

    expectingStepNavigation = true
    var updatedCtx = context
    val summary: String = try {
      when (val res = handler(context.profileId, context.tabId, mapped)) {
        is AppResult.Failure -> {
          failExecution(
            context = context,
            failedIndex = index,
            actionResults = actionResults,
            failure = AutomationFailure(
              category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
              message = res.error.message,
              isRetryable = true,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            ),
          )
          return null
        }
        is AppResult.Success -> {
          if (mapped == AutomationBrowserNavAction.HOME) {
            updatedCtx = context.copy(
              currentPageUrl = UrlNormalizer.INTERNAL_HOME_URL,
              webViewInstanceId = "",
            )
            activePageUrl = UrlNormalizer.INTERNAL_HOME_URL
            activeContext = updatedCtx
          } else {
            delay(200L)
            val deadline = System.currentTimeMillis() + minOf(config.timeoutPolicy.pageNavigationMillis, 12_000L)
            while (System.currentTimeMillis() < deadline) {
              cancelRequestedReason?.let { throw CancellationException(it) }
              val livePort = portProvider?.getExecutionPort(context.profileId, context.tabId)
              if (livePort == null || !livePort.isLoading) break
              delay(100L)
            }
            val settledPort = portProvider?.getExecutionPort(context.profileId, context.tabId)
            val nextUrl = RecorderSensitiveDataGuard.sanitizeUrl(
              settledPort?.currentUrl?.takeIf { it.isNotBlank() } ?: context.currentPageUrl
            )
            updatedCtx = context.copy(
              webViewInstanceId = settledPort?.webViewInstanceId ?: context.webViewInstanceId,
              currentPageUrl = nextUrl,
            )
            activePageUrl = nextUrl
            activeContext = updatedCtx
          }
          res.value
        }
      }
    } finally {
      expectingStepNavigation = false
    }

    val endedAt = System.currentTimeMillis()
    if (recordIntoActionResults && index in actionResults.indices) {
      val result = AutomationActionResult(
        id = "${context.executionId}_${action.sequenceNumber}_${action.id}",
        executionId = context.executionId,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        actionType = action.actionType.name,
        actionDescription = action.description,
        status = ActionExecutionStatus.SUCCEEDED,
        startedAtMillis = stepStart,
        endedAtMillis = endedAt,
        durationMillis = (endedAt - stepStart).coerceAtLeast(0L),
        diagnosticMessage = summary,
      )
      actionResults[index] = result
      executionRepository.saveActionResult(result)
      _executionState.value = _executionState.value.copy(
        successfulActionCount = actionResults.count { it.status == ActionExecutionStatus.SUCCEEDED },
        currentPageUrl = updatedCtx.currentPageUrl,
        actionResults = actionResults.toList(),
      )
    }

    emitDiagnostic(
      context = updatedCtx,
      type = AutomationDiagnosticEventType.ACTION_SUCCEEDED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Step #${action.sequenceNumber} (Browser Action): $summary",
      actionId = action.id,
      sequenceNumber = action.sequenceNumber,
    )
    return updatedCtx
  }

  private suspend fun executeDownloadConfirmStep(
    action: RecordedActionRecord,
    index: Int,
    context: AutomationContext,
    actionResults: MutableList<AutomationActionResult>,
    config: AutomationExecutionConfig,
    stepStart: Long,
    recordIntoActionResults: Boolean = true,
  ): Boolean {
    val handler = downloadConfirmationHandler
    if (handler == null) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
          message = "Download confirmation handler is unavailable (step #${action.sequenceNumber}).",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return false
    }

    val payload = action.payload
    val request = AutomationDownloadReplayRequest(
      profileId = context.profileId,
      tabId = context.tabId,
      decision = payload.resolvedDownloadDecision(),
      filenamePattern = payload.downloadFilenamePattern,
      mimeType = payload.downloadMimeType,
      origin = payload.downloadOrigin,
      acknowledgeDanger = payload.downloadAcknowledgeDanger,
      treeUri = payload.downloadTreeUri,
      timeoutMillis = config.timeoutPolicy.autoWaitForElementMillis.coerceIn(5_000L, 30_000L),
    )

    val summary = when (val outcome = handler(request)) {
      is AutomationDownloadReplayOutcome.Completed -> outcome.message
      is AutomationDownloadReplayOutcome.Declined -> outcome.message
      is AutomationDownloadReplayOutcome.Failed -> {
        failExecution(
          context = context,
          failedIndex = index,
          actionResults = actionResults,
          failure = AutomationFailure(
            category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
            message = outcome.message,
            isRetryable = outcome.isRetryable,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          ),
        )
        return false
      }
    }

    val endedAt = System.currentTimeMillis()
    if (recordIntoActionResults && index in actionResults.indices) {
      val result = AutomationActionResult(
        id = "${context.executionId}_${action.sequenceNumber}_${action.id}",
        executionId = context.executionId,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        actionType = action.actionType.name,
        actionDescription = action.description,
        status = ActionExecutionStatus.SUCCEEDED,
        startedAtMillis = stepStart,
        endedAtMillis = endedAt,
        durationMillis = (endedAt - stepStart).coerceAtLeast(0L),
        diagnosticMessage = summary,
      )
      actionResults[index] = result
      executionRepository.saveActionResult(result)
      _executionState.value = _executionState.value.copy(
        successfulActionCount = actionResults.count { it.status == ActionExecutionStatus.SUCCEEDED },
        actionResults = actionResults.toList(),
      )
    }

    emitDiagnostic(
      context = context,
      type = AutomationDiagnosticEventType.ACTION_SUCCEEDED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Step #${action.sequenceNumber} (Download Confirm): $summary",
      actionId = action.id,
      sequenceNumber = action.sequenceNumber,
    )
    return true
  }

  private suspend fun executeDialogResponseStep(
    action: RecordedActionRecord,
    index: Int,
    context: AutomationContext,
    actionResults: MutableList<AutomationActionResult>,
    config: AutomationExecutionConfig,
    stepStart: Long,
    recordIntoActionResults: Boolean = true,
  ): Boolean {
    val handler = dialogResponseHandler
    if (handler == null) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
          message = "Dialog response handler is unavailable (step #${action.sequenceNumber}).",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return false
    }

    val payload = action.payload
    val rawPrompt = payload.dialogPromptText
    val resolvedPrompt = if (rawPrompt != null && VariableResolver.containsTemplateReference(rawPrompt)) {
      val vm = variableManager
      if (vm != null) {
        when (val res = vm.interpolateTemplate(rawPrompt, executionId = context.executionId, profileId = context.profileId)) {
          is VariableResult.Success -> res.value
          is VariableResult.Failure -> rawPrompt
        }
      } else {
        rawPrompt
      }
    } else {
      rawPrompt
    }

    val request = AutomationDialogReplayRequest(
      profileId = context.profileId,
      tabId = context.tabId,
      dialogType = payload.dialogType?.uppercase()?.ifBlank { "CONFIRM" } ?: "CONFIRM",
      decision = payload.resolvedDialogDecision(),
      promptText = resolvedPrompt,
      messageContains = payload.dialogMessageContains,
      timeoutMillis = config.timeoutPolicy.autoWaitForElementMillis.coerceIn(5_000L, 20_000L),
    )

    val summary = when (val outcome = handler(request)) {
      is AutomationDialogReplayOutcome.Handled -> outcome.message
      is AutomationDialogReplayOutcome.Failed -> {
        failExecution(
          context = context,
          failedIndex = index,
          actionResults = actionResults,
          failure = AutomationFailure(
            category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
            message = outcome.message,
            isRetryable = outcome.isRetryable,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          ),
        )
        return false
      }
    }

    val endedAt = System.currentTimeMillis()
    if (recordIntoActionResults && index in actionResults.indices) {
      val result = AutomationActionResult(
        id = "${context.executionId}_${action.sequenceNumber}_${action.id}",
        executionId = context.executionId,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        actionType = action.actionType.name,
        actionDescription = action.description,
        status = ActionExecutionStatus.SUCCEEDED,
        startedAtMillis = stepStart,
        endedAtMillis = endedAt,
        durationMillis = (endedAt - stepStart).coerceAtLeast(0L),
        diagnosticMessage = summary,
      )
      actionResults[index] = result
      executionRepository.saveActionResult(result)
      _executionState.value = _executionState.value.copy(
        successfulActionCount = actionResults.count { it.status == ActionExecutionStatus.SUCCEEDED },
        actionResults = actionResults.toList(),
      )
    }

    emitDiagnostic(
      context = context,
      type = AutomationDiagnosticEventType.ACTION_SUCCEEDED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Step #${action.sequenceNumber} (Dialog Response): $summary",
      actionId = action.id,
      sequenceNumber = action.sequenceNumber,
    )
    return true
  }

  private suspend fun executePermissionResponseStep(
    action: RecordedActionRecord,
    index: Int,
    context: AutomationContext,
    actionResults: MutableList<AutomationActionResult>,
    config: AutomationExecutionConfig,
    stepStart: Long,
    recordIntoActionResults: Boolean = true,
  ): Boolean {
    val handler = permissionResponseHandler
    if (handler == null) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
          message = "Permission response handler is unavailable (step #${action.sequenceNumber}).",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return false
    }

    val payload = action.payload
    val request = AutomationPermissionReplayRequest(
      profileId = context.profileId,
      tabId = context.tabId,
      decision = payload.resolvedPermissionDecision(),
      permissionTypes = payload.permissionTypes,
      origin = payload.permissionOrigin,
      timeoutMillis = config.timeoutPolicy.autoWaitForElementMillis.coerceIn(5_000L, 25_000L),
    )

    val summary = when (val outcome = handler(request)) {
      is AutomationPermissionReplayOutcome.Handled -> outcome.message
      is AutomationPermissionReplayOutcome.Failed -> {
        failExecution(
          context = context,
          failedIndex = index,
          actionResults = actionResults,
          failure = AutomationFailure(
            category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
            message = outcome.message,
            isRetryable = outcome.isRetryable,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          ),
        )
        return false
      }
    }

    val endedAt = System.currentTimeMillis()
    if (recordIntoActionResults && index in actionResults.indices) {
      val result = AutomationActionResult(
        id = "${context.executionId}_${action.sequenceNumber}_${action.id}",
        executionId = context.executionId,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        actionType = action.actionType.name,
        actionDescription = action.description,
        status = ActionExecutionStatus.SUCCEEDED,
        startedAtMillis = stepStart,
        endedAtMillis = endedAt,
        durationMillis = (endedAt - stepStart).coerceAtLeast(0L),
        diagnosticMessage = summary,
      )
      actionResults[index] = result
      executionRepository.saveActionResult(result)
      _executionState.value = _executionState.value.copy(
        successfulActionCount = actionResults.count { it.status == ActionExecutionStatus.SUCCEEDED },
        actionResults = actionResults.toList(),
      )
    }

    emitDiagnostic(
      context = context,
      type = AutomationDiagnosticEventType.ACTION_SUCCEEDED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Step #${action.sequenceNumber} (Permission Response): $summary",
      actionId = action.id,
      sequenceNumber = action.sequenceNumber,
    )
    return true
  }

  private suspend fun executeUploadFromVaultStep(
    action: RecordedActionRecord,
    index: Int,
    context: AutomationContext,
    actionResults: MutableList<AutomationActionResult>,
    config: AutomationExecutionConfig,
    stepStart: Long,
    recordIntoActionResults: Boolean = true,
  ): Boolean {
    val handler = vaultUploadHandler
    if (handler == null) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
          message = "Upload Vault handler is unavailable (step #${action.sequenceNumber}).",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return false
    }

    val payload = action.payload
    val rawPattern = payload.uploadFilePattern?.trim()?.takeIf { it.isNotBlank() }
    val resolvedPattern = if (rawPattern != null && VariableResolver.containsTemplateReference(rawPattern)) {
      val vm = variableManager
      if (vm != null) {
        when (val res = vm.interpolateTemplate(rawPattern, executionId = context.executionId, profileId = context.profileId)) {
          is VariableResult.Success -> res.value
          is VariableResult.Failure -> rawPattern
        }
      } else {
        rawPattern
      }
    } else {
      rawPattern
    }
    val request = AutomationVaultUploadReplayRequest(
      profileId = context.profileId,
      tabId = context.tabId,
      vaultId = payload.uploadVaultId?.trim()?.takeIf { it.isNotBlank() },
      vaultName = payload.uploadVaultName?.trim()?.takeIf { it.isNotBlank() },
      selectionMode = payload.resolvedUploadSelectionMode(),
      filePattern = resolvedPattern,
      maxFiles = (payload.uploadMaxFiles ?: 1).coerceIn(1, 20),
      timeoutMillis = (payload.uploadWaitTimeoutMillis ?: config.timeoutPolicy.autoWaitForElementMillis)
        .coerceIn(5_000L, 30_000L),
    )

    val summary = when (val outcome = handler(request)) {
      is AutomationVaultUploadReplayOutcome.Uploaded -> outcome.message
      is AutomationVaultUploadReplayOutcome.Failed -> {
        failExecution(
          context = context,
          failedIndex = index,
          actionResults = actionResults,
          failure = AutomationFailure(
            category = AutomationFailureCategory.ACTION_EXECUTION_FAILED,
            message = outcome.message,
            isRetryable = outcome.isRetryable,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          ),
        )
        return false
      }
    }

    val endedAt = System.currentTimeMillis()
    if (recordIntoActionResults && index in actionResults.indices) {
      val result = AutomationActionResult(
        id = "${context.executionId}_${action.sequenceNumber}_${action.id}",
        executionId = context.executionId,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        actionType = action.actionType.name,
        actionDescription = action.description,
        status = ActionExecutionStatus.SUCCEEDED,
        startedAtMillis = stepStart,
        endedAtMillis = endedAt,
        durationMillis = (endedAt - stepStart).coerceAtLeast(0L),
        diagnosticMessage = summary,
      )
      actionResults[index] = result
      executionRepository.saveActionResult(result)
      _executionState.value = _executionState.value.copy(
        successfulActionCount = actionResults.count { it.status == ActionExecutionStatus.SUCCEEDED },
        actionResults = actionResults.toList(),
      )
    }

    emitDiagnostic(
      context = context,
      type = AutomationDiagnosticEventType.ACTION_SUCCEEDED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Step #${action.sequenceNumber} (Upload From Vault): $summary",
      actionId = action.id,
      sequenceNumber = action.sequenceNumber,
    )
    return true
  }

  /**
   * Runs another saved automation flow/recording inline as a reusable sub-job (DO_JOB),
   * enforcing profile isolation, cycle/recursion guards, nesting depth limits, and shared step budgets.
   */
  private suspend fun executeDoJobStep(
    action: RecordedActionRecord,
    index: Int,
    context: AutomationContext,
    actionResults: MutableList<AutomationActionResult>,
    config: AutomationExecutionConfig,
    stepStart: Long,
    activeJobCallStack: Set<String>,
    subJobDepth: Int,
    safetyBudget: ExecutionSafetyBudget,
    recordIntoActionResults: Boolean = true,
  ): AutomationContext? {
    val jobId = action.payload.jobRecordingId?.trim().orEmpty()
    val jobLabel = action.payload.jobName?.trim()?.takeIf { it.isNotBlank() } ?: jobId
    if (jobId.isEmpty()) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = "Step #${action.sequenceNumber} (Do Job) has no selected sub-job.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }
    if (jobId in activeJobCallStack) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = "Cyclic Do Job detected: \"$jobLabel\" is already running in the current call stack.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }
    if (subJobDepth >= ExecutionSafetyBudget.MAX_SUB_JOB_DEPTH) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.EVALUATION_FAILED,
          message = "Maximum Do Job nesting depth (${ExecutionSafetyBudget.MAX_SUB_JOB_DEPTH}) exceeded while starting \"$jobLabel\".",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }

    val subDraft = recordingRepository.getRecordingDraft(jobId)
    if (subDraft == null) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = "Sub-job \"$jobLabel\" ($jobId) no longer exists.",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }
    // Sub-jobs are universal across all profiles and run under the currently active execution profile.
    if (subDraft.actions.isEmpty()) {
      val endedAt = System.currentTimeMillis()
      if (recordIntoActionResults && index in actionResults.indices) {
        val result = AutomationActionResult(
          id = "${context.executionId}_${action.sequenceNumber}_${action.id}",
          executionId = context.executionId,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
          actionType = action.actionType.name,
          actionDescription = action.description,
          status = ActionExecutionStatus.SUCCEEDED,
          startedAtMillis = stepStart,
          endedAtMillis = endedAt,
          durationMillis = (endedAt - stepStart).coerceAtLeast(0L),
          diagnosticMessage = "Sub-job \"${subDraft.name}\" had 0 steps.",
        )
        actionResults[index] = result
        executionRepository.saveActionResult(result)
      }
      return context
    }

    val subBlockCheck = RecordingBlockIntegrityValidator.validate(subDraft.actions)
    if (subBlockCheck is AppResult.Failure) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = "Sub-job \"${subDraft.name}\" has invalid control flow: ${subBlockCheck.error.message}",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }
    val subPlanRes = ConditionExecutionPlanner.validateAndPlan(subDraft.actions)
    if (subPlanRes is ConditionalPlanResult.Invalid) {
      failExecution(
        context = context,
        failedIndex = index,
        actionResults = actionResults,
        failure = AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = "Sub-job \"${subDraft.name}\" has invalid conditions: ${subPlanRes.issues.firstOrNull()?.message.orEmpty()}",
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        ),
      )
      return null
    }
    val subPlan = (subPlanRes as ConditionalPlanResult.Valid).plan
    val subLabels = buildLabelIndexMap(subDraft.actions)
    val subLoops = buildLoopStartToEndMap(subDraft.actions)
    val repeatCount = (action.payload.jobRepeatCount ?: 1).coerceAtLeast(1)
    val nextCallStack = activeJobCallStack + subDraft.id
    var currentCtx = context
    var subStepsExecuted = 0

    emitDiagnostic(
      context = currentCtx,
      type = AutomationDiagnosticEventType.ACTION_STARTED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Starting Do Job \"${subDraft.name}\" (${subDraft.actions.size} step(s), repeat ${repeatCount}×, depth ${subJobDepth + 1}).",
      actionId = action.id,
      sequenceNumber = action.sequenceNumber,
    )

    for (runNum in 1..repeatCount) {
      // If sub-job defines an explicit start URL, ensure we are on it before running its steps
      if (UrlNormalizer.isValidHttpOrHttpsUrl(subDraft.startUrl.trim())) {
        val navAction = RecordedActionRecord(
          id = "${action.id}_subnav_$runNum",
          recordingId = subDraft.id,
          sequenceNumber = 0,
          actionType = RecordedActionType.NAVIGATE_URL,
          description = "Open sub-job start URL",
          payload = com.uab.recorder.RecordedActionPayload(navigateUrl = subDraft.startUrl.trim()),
          target = RecordedTargetMetadata(tagName = "page"),
          timestampMillis = System.currentTimeMillis(),
        )
        val liveUrl = portProvider?.getExecutionPort(currentCtx.profileId, currentCtx.tabId)?.currentUrl.orEmpty()
        if (!UrlNormalizer.isSameNavigationTarget(liveUrl, subDraft.startUrl.trim())) {
          currentCtx = executeNavigateUrlStep(
            action = navAction,
            index = index,
            context = currentCtx,
            actionResults = actionResults,
            config = config,
            stepStart = System.currentTimeMillis(),
            recordIntoActionResults = false,
          ) ?: return null
        }
      }

      val subResults = subDraft.actions.map { subAct ->
        AutomationActionResult(
          id = "${currentCtx.executionId}_job${subJobDepth + 1}_${runNum}_${subAct.sequenceNumber}_${subAct.id}",
          executionId = currentCtx.executionId,
          actionId = subAct.id,
          sequenceNumber = subAct.sequenceNumber,
          actionType = subAct.actionType.name,
          actionDescription = subAct.description,
          status = ActionExecutionStatus.PENDING,
          startedAtMillis = 0L,
        )
      }.toMutableList()

      val subCompletedConditions = mutableSetOf<String>()
      val subLoopStack = ArrayDeque<ActiveLoopFrame>()
      var subIdx = 0

      while (subIdx < subDraft.actions.size) {
        if (!handlePauseOrCancelBoundary(currentCtx, index, actionResults)) {
          return null
        }
        safetyBudget.executedStepTransitions++

        val subAction = subDraft.actions[subIdx]
        val subBlockId = subAction.payload.conditionBlockId ?: subPlan.enclosingBlockIdByIndex[subIdx]
        if (
          (subAction.actionType == RecordedActionType.ELSE_IF || subAction.actionType == RecordedActionType.ELSE) &&
          subBlockId != null &&
          subBlockId in subCompletedConditions
        ) {
          subIdx = subPlan.blocksById[subBlockId]?.endIfIndex ?: (subIdx + 1)
          continue
        }

        _executionState.value = _executionState.value.copy(
          statusMessage = "Job \"${subDraft.name}\" ($runNum/$repeatCount) • Step ${subIdx + 1}/${subDraft.actions.size}: ${subAction.description}",
        )

        val subStepStart = System.currentTimeMillis()
        val subPreCond = if (!subAction.actionType.isConditionalControlFlow() &&
          subAction.actionType != RecordedActionType.SWITCH_PROFILE &&
          !subAction.payload.conditionExpressionJson.isNullOrBlank()
        ) {
          evaluateStepPreCondition(
            action = subAction,
            index = index,
            context = currentCtx,
            actionResults = actionResults,
            stepStart = subStepStart,
            recordIntoActionResults = false,
          )
        } else StepPreConditionDecision.PROCEED
        if (subPreCond == StepPreConditionDecision.FAILED) return null
        if (subPreCond == StepPreConditionDecision.SKIPPED) {
          subStepsExecuted++
          subIdx += 1
          continue
        }
        val subControl = when (subAction.actionType) {
          RecordedActionType.NAVIGATE_URL -> {
            currentCtx = executeNavigateUrlStep(
              action = subAction,
              index = index,
              context = currentCtx,
              actionResults = actionResults,
              config = config,
              stepStart = subStepStart,
              recordIntoActionResults = false,
            ) ?: return null
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.DO_JOB -> {
            currentCtx = executeDoJobStep(
              action = subAction,
              index = index,
              context = currentCtx,
              actionResults = actionResults,
              config = config,
              stepStart = subStepStart,
              activeJobCallStack = nextCallStack,
              subJobDepth = subJobDepth + 1,
              safetyBudget = safetyBudget,
              recordIntoActionResults = false,
            ) ?: return null
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.SWITCH_PROFILE -> {
            currentCtx = executeSwitchProfileStep(
              action = subAction,
              index = index,
              context = currentCtx,
              actionResults = actionResults,
              config = config,
              stepStart = subStepStart,
              recordIntoActionResults = false,
            ) ?: return null
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.SWITCH_TAB -> {
            currentCtx = executeSwitchTabStep(
              action = subAction,
              index = index,
              context = currentCtx,
              actionResults = actionResults,
              config = config,
              stepStart = subStepStart,
              recordIntoActionResults = false,
            ) ?: return null
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.OPEN_BOOKMARK -> {
            currentCtx = executeOpenBookmarkStep(
              action = subAction,
              index = index,
              context = currentCtx,
              actionResults = actionResults,
              config = config,
              stepStart = subStepStart,
              recordIntoActionResults = false,
            ) ?: return null
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.BROWSER_ACTION -> {
            currentCtx = executeBrowserActionStep(
              action = subAction,
              index = index,
              context = currentCtx,
              actionResults = actionResults,
              config = config,
              stepStart = subStepStart,
              recordIntoActionResults = false,
            ) ?: return null
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.DOWNLOAD_CONFIRM -> {
            val ok = executeDownloadConfirmStep(
              action = subAction,
              index = index,
              context = currentCtx,
              actionResults = actionResults,
              config = config,
              stepStart = subStepStart,
              recordIntoActionResults = false,
            )
            if (!ok) return null
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.DIALOG_RESPONSE -> {
            val ok = executeDialogResponseStep(
              action = subAction,
              index = index,
              context = currentCtx,
              actionResults = actionResults,
              config = config,
              stepStart = subStepStart,
              recordIntoActionResults = false,
            )
            if (!ok) return null
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.PERMISSION_RESPONSE -> {
            val ok = executePermissionResponseStep(
              action = subAction,
              index = index,
              context = currentCtx,
              actionResults = actionResults,
              config = config,
              stepStart = subStepStart,
              recordIntoActionResults = false,
            )
            if (!ok) return null
            StepExecutionControl(succeeded = true)
          }
          RecordedActionType.UPLOAD_FROM_VAULT -> {
            val ok = executeUploadFromVaultStep(
              action = subAction,
              index = index,
              context = currentCtx,
              actionResults = actionResults,
              config = config,
              stepStart = subStepStart,
              recordIntoActionResults = false,
            )
            if (!ok) return null
            StepExecutionControl(succeeded = true)
          }
          else -> executeSingleStepWithConfirmations(
            action = subAction,
            index = subIdx,
            context = currentCtx,
            actionResults = subResults,
            config = config,
            workflowCheckpointContext = null,
          )
        }
        if (!subControl.succeeded) {
          return null
        }
        subStepsExecuted++

        subIdx = when (subAction.actionType) {
          RecordedActionType.IF, RecordedActionType.ELSE_IF -> {
            val endIf = subBlockId?.let { subPlan.blocksById[it]?.endIfIndex } ?: (subIdx + 1)
            when {
              subControl.conditionSkippedBlockByPolicy -> {
                if (subBlockId != null) subCompletedConditions.add(subBlockId)
                endIf
              }
              subControl.conditionResult == true -> {
                if (subBlockId != null) subCompletedConditions.add(subBlockId)
                subIdx + 1
              }
              else -> subPlan.nextBranchIndex(subIdx) ?: (subIdx + 1)
            }
          }
          RecordedActionType.ELSE -> {
            if (subBlockId != null) subCompletedConditions.add(subBlockId)
            subIdx + 1
          }
          RecordedActionType.END_IF -> {
            if (subBlockId != null) subCompletedConditions.remove(subBlockId)
            subIdx + 1
          }
          RecordedActionType.LOOP_START -> {
            val lId = subAction.payload.loopBlockId?.trim().orEmpty()
            val count = (subAction.payload.loopCount ?: 1).coerceAtLeast(1)
            val endIdx = subLoops[subIdx] ?: (subIdx + 1)
            val idxVar = subAction.payload.loopIndexVariable?.trim()?.takeIf { it.isNotBlank() }
            subLoopStack.addLast(ActiveLoopFrame(lId, subIdx, endIdx, count, 1, idxVar))
            updateLoopIndexVariable(currentCtx, idxVar, 1)
            subIdx + 1
          }
          RecordedActionType.LOOP_END -> {
            val lId = subAction.payload.loopBlockId?.trim().orEmpty()
            val top = subLoopStack.lastOrNull()
            if (top != null && top.loopBlockId == lId && top.currentIteration < top.totalCount) {
              top.currentIteration++
              updateLoopIndexVariable(currentCtx, top.indexVariable, top.currentIteration)
              for (inner in (top.loopStartIndex + 1) until subIdx) {
                subDraft.actions[inner].payload.conditionBlockId?.let { subCompletedConditions.remove(it) }
              }
              top.loopStartIndex + 1
            } else {
              if (top != null && top.loopBlockId == lId) subLoopStack.removeLast()
              subIdx + 1
            }
          }
          RecordedActionType.GOTO_LABEL -> {
            val targetName = subAction.payload.targetLabelName?.trim().orEmpty()
            val targetIdx = subLabels[targetName.lowercase()]
            if (targetIdx == null) {
              failExecution(
                context = currentCtx,
                failedIndex = index,
                actionResults = actionResults,
                failure = AutomationFailure(
                  category = AutomationFailureCategory.VALIDATION_ERROR,
                  message = "Target label '$targetName' was not found in sub-job \"${subDraft.name}\".",
                  isRetryable = false,
                  actionId = subAction.id,
                  sequenceNumber = subAction.sequenceNumber,
                ),
              )
              return null
            }
            while (subLoopStack.isNotEmpty()) {
              val top = subLoopStack.last()
              if (targetIdx <= top.loopStartIndex || targetIdx > top.loopEndIndex) {
                subLoopStack.removeLast()
              } else {
                break
              }
            }
            if (targetIdx <= subIdx) subCompletedConditions.clear()
            targetIdx
          }
          else -> subIdx + 1
        }
      }
    }

    val endedAt = System.currentTimeMillis()
    if (recordIntoActionResults && index in actionResults.indices) {
      val result = AutomationActionResult(
        id = "${context.executionId}_${action.sequenceNumber}_${action.id}",
        executionId = context.executionId,
        actionId = action.id,
        sequenceNumber = action.sequenceNumber,
        actionType = action.actionType.name,
        actionDescription = action.description,
        status = ActionExecutionStatus.SUCCEEDED,
        startedAtMillis = stepStart,
        endedAtMillis = endedAt,
        durationMillis = (endedAt - stepStart).coerceAtLeast(0L),
        diagnosticMessage = "Completed Do Job \"${subDraft.name}\" (${repeatCount}×, $subStepsExecuted step(s)).",
      )
      actionResults[index] = result
      executionRepository.saveActionResult(result)
      _executionState.value = _executionState.value.copy(
        successfulActionCount = actionResults.count { it.status == ActionExecutionStatus.SUCCEEDED },
        actionResults = actionResults.toList(),
      )
    }
    emitDiagnostic(
      context = currentCtx,
      type = AutomationDiagnosticEventType.ACTION_SUCCEEDED,
      severity = AutomationDiagnosticSeverity.INFO,
      message = "Step #${action.sequenceNumber} (Do Job) completed \"${subDraft.name}\" (${repeatCount}×, $subStepsExecuted sub-step(s)).",
      actionId = action.id,
      sequenceNumber = action.sequenceNumber,
    )
    return currentCtx
  }

  private fun transitionStateLocked(
    nextStatus: AutomationExecutionStatus,
    recordingName: String? = null,
    currentPageUrl: String? = null,
    currentActionIndex: Int? = null,
    totalActions: Int? = null,
    statusMessage: String? = null,
    lastFailure: AutomationFailure? = _executionState.value.lastFailure,
    pendingConfirmation: UserConfirmationPrompt? = _executionState.value.pendingConfirmation,
    completedAtMillis: Long? = _executionState.value.completedAtMillis,
    lastRecoveryDecision: String? = _executionState.value.lastRecoveryDecision,
  ) {
    val cur = _executionState.value
    if (!AutomationStateMachine.canTransition(cur.status, nextStatus)) {
      return
    }
    _executionState.value = cur.copy(
      status = nextStatus,
      recordingName = recordingName ?: cur.recordingName,
      currentPageUrl = currentPageUrl ?: cur.currentPageUrl,
      currentActionIndex = currentActionIndex ?: cur.currentActionIndex,
      totalActions = totalActions ?: cur.totalActions,
      statusMessage = statusMessage ?: cur.statusMessage,
      lastFailure = lastFailure,
      pendingConfirmation = pendingConfirmation,
      completedAtMillis = completedAtMillis,
      lastRecoveryDecision = lastRecoveryDecision,
    )
  }

  private suspend fun emitDiagnostic(
    context: AutomationContext,
    type: AutomationDiagnosticEventType,
    severity: AutomationDiagnosticSeverity,
    message: String,
    actionId: String? = null,
    sequenceNumber: Int? = null,
  ) {
    val entry = AutomationDiagnosticEntry(
      executionId = context.executionId,
      recordingId = context.recordingId,
      profileId = context.profileId,
      tabId = context.tabId,
      actionId = actionId,
      sequenceNumber = sequenceNumber,
      eventType = type,
      severity = severity,
      pageUrl = RecorderSensitiveDataGuard.sanitizeUrl(context.currentPageUrl),
      message = AutomationResultSerializer.sanitizeSafeMessage(message),
      timestampMillis = System.currentTimeMillis(),
    )
    val updated = (_executionState.value.recentDiagnostics + entry).takeLast(60)
    _executionState.value = _executionState.value.copy(recentDiagnostics = updated)
    runCatching { executionRepository.recordDiagnostic(entry) }
  }

  private suspend fun persistSnapshot(
    context: AutomationContext,
    actionResults: List<AutomationActionResult>,
    status: AutomationExecutionStatus,
    failureSummary: String?,
    completedAtMillis: Long?,
  ) {
    val result = AutomationResult(
      executionId = context.executionId,
      recordingId = context.recordingId,
      recordingName = context.recordingName,
      profileId = context.profileId,
      tabId = context.tabId,
      startedAtMillis = context.startedAtMillis,
      completedAtMillis = completedAtMillis,
      finalStatus = status.name,
      totalActionCount = actionResults.size,
      successfulActionCount = actionResults.count { it.status == ActionExecutionStatus.SUCCEEDED },
      failedActionCount = actionResults.count { it.status == ActionExecutionStatus.FAILED },
      cancelledActionCount = actionResults.count { it.status == ActionExecutionStatus.CANCELLED },
      skippedActionCount = actionResults.count { it.status == ActionExecutionStatus.SKIPPED },
      currentActionIndex = context.currentActionIndex,
      failureSummary = failureSummary,
      actionResults = actionResults.toList(),
    )
    runCatching { executionRepository.saveExecutionSnapshot(result) }
  }
}
