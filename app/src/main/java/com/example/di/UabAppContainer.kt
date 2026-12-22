package com.example.di

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import com.example.ui.screens.KEY_DOWNLOAD_TREE_URI
import com.example.ui.screens.PREFS_DOWNLOAD_SAF
import android.content.MutableContextWrapper
import com.uab.automation.AutomationActionDispatcher
import com.uab.automation.AutomationActionExecutor
import com.uab.automation.AutomationExecutionCoordinator
import com.uab.automation.AutomationExecutionRepository
import com.uab.automation.AutomationRecoveryEngine
import com.uab.automation.AutomationSafetyGuard
import com.uab.automation.ExecutionCheckpointManager
import com.uab.automation.RoomAutomationExecutionRepository
import com.uab.automation.RepositoryWorkflowReferenceLookup
import com.uab.automation.ScriptExecutionAdapter
import com.uab.automation.VisualAutomationAdapter
import com.uab.automation.WorkflowExecutionAdapter
import com.uab.browser.BrowserDialogCoordinator
import com.uab.browser.BrowserDownloadCoordinator
import com.uab.browser.BrowserEngine
import com.uab.browser.BrowserFileUploadCoordinator
import com.uab.browser.BrowserPermissionCoordinator
import com.uab.browser.BrowserTabState
import com.uab.browser.ContentResolverDownloadDestinationWriter
import com.uab.browser.DefaultBrowserEngine
import com.uab.browser.HttpUrlConnectionDownloadTransport
import com.uab.browser.UabWebViewManager
import com.uab.conditions.ConditionEngine
import com.uab.core.DefaultDispatcherProvider
import com.uab.core.DispatcherProvider
import com.uab.core.ModuleBoundaryStatus
import com.uab.core.UrlNormalizer
import com.uab.core.WebKitCapabilityReport
import com.uab.diagnostics.InMemoryDiagnosticsLogger
import com.uab.extraction.DataExtractionEngine
import com.uab.extraction.ExtractionCoordinator
import com.uab.extraction.ExtractionRepository
import com.uab.extraction.VariableManager
import com.uab.inspector.DomInspectionCoordinator
import com.uab.inspector.FormStateMonitor
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.profiles.AndroidXWebKitProfileCompatibilityChecker
import com.uab.profiles.AndroidXWebKitProfileStoreAdapter
import com.uab.profiles.DefaultProfileManager
import com.uab.profiles.DefaultProfileSwitchGuard
import com.uab.profiles.LiveWebViewRegistry
import com.uab.profiles.ProfileCompatibilityChecker
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileManager
import com.uab.profiles.ProfileStoreAdapter
import com.uab.profiles.ProfileSwitchGuard
import com.uab.recorder.ActionNormalizer
import com.uab.recorder.ElementReidentifier
import com.uab.recorder.InteractionCaptureBridge
import com.uab.recorder.RecordedActionRepository
import com.uab.recorder.RecordingSessionManager
import com.uab.scripting.DefaultScriptRepository
import com.uab.scripting.SandboxedUabScriptingEngine
import com.uab.scripting.ScriptRepository
import com.uab.scripting.ScriptingEngine
import com.uab.storage.UabDatabase
import com.uab.storage.repository.AutomationExecutionPersistenceRepository
import com.uab.storage.repository.BrowserFilePersistenceRepository
import com.uab.storage.repository.BrowserPersistenceRepository
import com.uab.storage.repository.DataStoreSettingsRepository
import com.uab.storage.repository.ExtractionPersistenceRepository
import com.uab.storage.repository.ProfilePersistenceRepository
import com.uab.storage.repository.RecordingPersistenceRepository
import com.uab.storage.repository.RoomAutomationExecutionPersistenceRepository
import com.uab.storage.repository.RoomBrowserFilePersistenceRepository
import com.uab.storage.repository.RoomBrowserPersistenceRepository
import com.uab.storage.repository.RoomExtractionPersistenceRepository
import com.uab.storage.repository.RoomProfilePersistenceRepository
import com.uab.storage.repository.RoomRecordingPersistenceRepository
import com.uab.storage.repository.RoomScriptPersistenceRepository
import com.uab.storage.repository.RoomVisualSelectorPersistenceRepository
import com.uab.storage.repository.RoomWorkflowPersistenceRepository
import com.uab.storage.repository.ScriptPersistenceRepository
import com.uab.storage.repository.SettingsRepository
import com.uab.storage.repository.VisualSelectorPersistenceRepository
import com.uab.storage.repository.WorkflowPersistenceRepository
import com.uab.visual.MlKitOcrEngine
import com.uab.visual.OcrTextRecognizer
import com.uab.visual.VisualInspectionCoordinator
import com.uab.visual.VisualSelectorRepository
import com.uab.visual.VisualTargetResolver
import com.uab.workflow.WorkflowDiagnostics
import com.uab.workflow.WorkflowReferenceLookup
import com.uab.workflow.WorkflowRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

class DelegatingLiveWebViewRegistry : LiveWebViewRegistry {
  @Volatile
  private var delegate: LiveWebViewRegistry? = null

  fun attach(registry: LiveWebViewRegistry) {
    delegate = registry
  }

  fun detach(registry: LiveWebViewRegistry) {
    if (delegate === registry) {
      delegate = null
    }
  }

  override fun hasLiveWebViewsForProfile(profileId: String): Boolean =
    delegate?.hasLiveWebViewsForProfile(profileId) ?: false

  override fun releaseProfileReferences(profileId: String) {
    delegate?.releaseProfileReferences(profileId)
  }

  fun getNavigationGeneration(profileId: String, tabId: String): Long? =
    (delegate as? UabWebViewManager)?.getNavigationGeneration(profileId, tabId)

  fun ensureTabWebView(
    context: Context,
    tab: BrowserTabState,
    settings: com.uab.storage.repository.AppSettings,
  ): Boolean {
    val manager = delegate as? UabWebViewManager ?: return false
    manager.getOrCreateWebView(
      context = MutableContextWrapper(context.applicationContext),
      tabId = tab.id,
      profileId = tab.profileId,
      profileKey = tab.profileKey,
      settings = settings,
      userAgentMode = tab.userAgentMode,
      targetUrl = tab.url,
    )
    return true
  }
}

class UabAppContainer(context: Context) {
  private val appContext = context.applicationContext

  val dispatchers: DispatcherProvider = DefaultDispatcherProvider()
  private val containerScope = CoroutineScope(SupervisorJob() + dispatchers.io)
  private val httpsOnlyFlag = AtomicBoolean(true)

  val diagnosticsLogger: InMemoryDiagnosticsLogger by lazy {
    InMemoryDiagnosticsLogger()
  }

  val database: UabDatabase by lazy {
    UabDatabase.getInstance(appContext)
  }

  val settingsRepository: SettingsRepository by lazy {
    DataStoreSettingsRepository(appContext).also { repo ->
      containerScope.launch {
        repo.settings.collect { latest ->
          httpsOnlyFlag.set(latest.httpsOnly)
        }
      }
    }
  }

  val browserPersistenceRepository: BrowserPersistenceRepository by lazy {
    RoomBrowserPersistenceRepository(database)
  }

  val browserFilePersistenceRepository: BrowserFilePersistenceRepository by lazy {
    RoomBrowserFilePersistenceRepository(database)
  }

  val profilePersistenceRepository: ProfilePersistenceRepository by lazy {
    RoomProfilePersistenceRepository(database)
  }

  val profileCompatibilityChecker: ProfileCompatibilityChecker by lazy {
    AndroidXWebKitProfileCompatibilityChecker()
  }

  val profileStoreAdapter: ProfileStoreAdapter by lazy {
    AndroidXWebKitProfileStoreAdapter()
  }

  val profileSwitchGuard: ProfileSwitchGuard by lazy {
    DefaultProfileSwitchGuard()
  }

  val liveWebViewRegistry: DelegatingLiveWebViewRegistry = DelegatingLiveWebViewRegistry()

  val javaScriptInspectionBridge: JavaScriptInspectionBridge by lazy {
    JavaScriptInspectionBridge(dispatchers = dispatchers)
  }

  val formStateMonitor: FormStateMonitor by lazy {
    FormStateMonitor(
      bridge = javaScriptInspectionBridge,
      onActiveFormDirtyChanged = { isDirty ->
        profileSwitchGuard.setPageFormDirty(isDirty)
      },
    )
  }

  val domInspectionCoordinator: DomInspectionCoordinator by lazy {
    DomInspectionCoordinator(
      bridge = javaScriptInspectionBridge,
      formStateMonitor = formStateMonitor,
      dispatchers = dispatchers,
    )
  }

  val recordingPersistenceRepository: RecordingPersistenceRepository by lazy {
    RoomRecordingPersistenceRepository(database)
  }

  val recordedActionRepository: RecordedActionRepository by lazy {
    RecordedActionRepository(persistence = recordingPersistenceRepository)
  }

  val interactionCaptureBridge: InteractionCaptureBridge by lazy {
    InteractionCaptureBridge(jsBridge = javaScriptInspectionBridge)
  }

  val elementReidentifier: ElementReidentifier by lazy {
    ElementReidentifier(domInspector = domInspectionCoordinator)
  }

  val recordingSessionManager: RecordingSessionManager by lazy {
    RecordingSessionManager(
      domInspector = domInspectionCoordinator,
      captureBridge = interactionCaptureBridge,
      repository = recordedActionRepository,
      switchGuard = profileSwitchGuard,
      dispatchers = dispatchers,
      normalizer = ActionNormalizer(),
      onWorkflowRecordingCompleted = { workflowId, actions ->
        when (val res = workflowRepository.appendRecordedActionsToWorkflow(workflowId, actions)) {
          is com.uab.core.AppResult.Success -> com.uab.core.AppResult.Success(actions.size)
          is com.uab.core.AppResult.Failure -> res
        }
      },
    )
  }

  val profileManager: ProfileManager by lazy {
    DefaultProfileManager(
      persistence = profilePersistenceRepository,
      profileStoreAdapter = profileStoreAdapter,
      compatibilityChecker = profileCompatibilityChecker,
      switchGuard = profileSwitchGuard,
      dispatchers = dispatchers,
      liveWebViewRegistry = liveWebViewRegistry,
    )
  }

  val automationExecutionPersistenceRepository: AutomationExecutionPersistenceRepository by lazy {
    RoomAutomationExecutionPersistenceRepository(database)
  }

  val automationExecutionRepository: AutomationExecutionRepository by lazy {
    RoomAutomationExecutionRepository(persistence = automationExecutionPersistenceRepository)
  }

  val automationSafetyGuard: AutomationSafetyGuard by lazy {
    AutomationSafetyGuard(profileManager = profileManager)
  }

  val extractionPersistenceRepository: ExtractionPersistenceRepository by lazy {
    RoomExtractionPersistenceRepository(database)
  }

  val extractionRepository: ExtractionRepository by lazy {
    ExtractionRepository(persistence = extractionPersistenceRepository)
  }

  val variableManager: VariableManager by lazy {
    VariableManager(persistence = extractionPersistenceRepository)
  }

  val dataExtractionEngine: DataExtractionEngine by lazy {
    DataExtractionEngine(jsBridge = javaScriptInspectionBridge)
  }

  val extractionCoordinator: ExtractionCoordinator by lazy {
    ExtractionCoordinator(
      engine = dataExtractionEngine,
      repository = extractionRepository,
      portProvider = domInspectionCoordinator,
    )
  }

  val conditionEngine: ConditionEngine by lazy {
    ConditionEngine(variableManager = variableManager)
  }

  val scriptPersistenceRepository: ScriptPersistenceRepository by lazy {
    RoomScriptPersistenceRepository(database)
  }

  val scriptRepository: ScriptRepository by lazy {
    DefaultScriptRepository(persistenceRepository = scriptPersistenceRepository)
  }

  val scriptingEngine: ScriptingEngine by lazy {
    SandboxedUabScriptingEngine()
  }

  val scriptExecutionAdapter: ScriptExecutionAdapter by lazy {
    ScriptExecutionAdapter(
      scriptRepository = scriptRepository,
      variableManager = variableManager,
    )
  }

  val visualSelectorPersistenceRepository: VisualSelectorPersistenceRepository by lazy {
    RoomVisualSelectorPersistenceRepository(database)
  }

  val visualSelectorRepository: VisualSelectorRepository by lazy {
    VisualSelectorRepository(persistenceRepository = visualSelectorPersistenceRepository)
  }

  val ocrTextRecognizer: OcrTextRecognizer by lazy {
    MlKitOcrEngine()
  }

  val visualTargetResolver: VisualTargetResolver by lazy {
    VisualTargetResolver()
  }

  val visualInspectionCoordinator: VisualInspectionCoordinator by lazy {
    VisualInspectionCoordinator(
      ocrRecognizer = ocrTextRecognizer,
      targetResolver = visualTargetResolver,
    )
  }

  val visualAutomationAdapter: VisualAutomationAdapter by lazy {
    VisualAutomationAdapter(
      ocrRecognizer = ocrTextRecognizer,
      safetyGuard = automationSafetyGuard,
      targetResolver = visualTargetResolver,
    )
  }

  val automationActionExecutor: AutomationActionExecutor by lazy {
    AutomationActionExecutor(
      domInspector = domInspectionCoordinator,
      elementReidentifier = elementReidentifier,
      jsBridge = javaScriptInspectionBridge,
      safetyGuard = automationSafetyGuard,
      dataExtractionEngine = dataExtractionEngine,
      extractionRepository = extractionRepository,
      variableManager = variableManager,
      conditionEngine = conditionEngine,
      scriptExecutionAdapter = scriptExecutionAdapter,
      visualAutomationAdapter = visualAutomationAdapter,
      connectivityStatusProvider = com.uab.automation.AndroidConnectivityStatusProvider(appContext),
      ocrTextRecognizer = ocrTextRecognizer,
      referenceBitmapLoader = com.uab.automation.AndroidReferenceBitmapLoader(appContext),
      activeProfileInfoProvider = { profileId ->
        val profile = profileManager.getProfile(profileId) ?: profileManager.activeProfile.value
        (profile?.profileNumber ?: 1) to (profile?.profileName ?: "Default")
      },
    )
  }

  val automationRecoveryEngine: AutomationRecoveryEngine by lazy {
    AutomationRecoveryEngine(safetyGuard = automationSafetyGuard)
  }

  val executionCheckpointManager: ExecutionCheckpointManager by lazy {
    ExecutionCheckpointManager()
  }

  val automationActionDispatcher: AutomationActionDispatcher by lazy {
    AutomationActionDispatcher(
      executor = automationActionExecutor,
      safetyGuard = automationSafetyGuard,
      recoveryEngine = automationRecoveryEngine,
    )
  }

  val automationExecutionCoordinator: AutomationExecutionCoordinator by lazy {
    AutomationExecutionCoordinator(
      recordingRepository = recordedActionRepository,
      executionRepository = automationExecutionRepository,
      safetyGuard = automationSafetyGuard,
      dispatcher = automationActionDispatcher,
      domInspector = domInspectionCoordinator,
      switchGuard = profileSwitchGuard,
      dispatchers = dispatchers,
      variableManager = variableManager,
      checkpointManager = executionCheckpointManager,
      diagnosticsLogger = diagnosticsLogger,
      tabNavigator = { profileId, tabId, url ->
        if (
          browserEngine.activeProfileId.value == profileId &&
          browserEngine.activeTabId.value == tabId &&
          UrlNormalizer.isValidHttpOrHttpsUrl(url)
        ) {
          browserEngine.navigateTo(url)
          true
        } else {
          false
        }
      },
      workflowActionTargetUpdater = { workflowId, actionId, updatedTarget ->
        val wf = workflowRepository.getWorkflow(workflowId)
        if (wf == null) {
          false
        } else {
          val prefix = "wf_${workflowId}_"
          var updatedAny = false
          val updatedNodes = wf.graph.nodes.map { node ->
            val matchesNode = actionId.startsWith("${prefix}${node.id}_") || actionId == node.linkedActionId
            if (matchesNode && node.config is com.uab.workflow.WorkflowNodeConfig.ActionConfig) {
              val actionCfg = node.config as com.uab.workflow.WorkflowNodeConfig.ActionConfig
              updatedAny = true
              val linkedRecId = node.linkedRecordingId ?: actionCfg.sourceRecordingId
              val linkedActId = node.linkedActionId ?: actionCfg.sourceActionId
              if (!linkedRecId.isNullOrBlank() && !linkedActId.isNullOrBlank()) {
                recordedActionRepository.updateActionTarget(linkedRecId, linkedActId, updatedTarget)
              }
              node.copy(config = actionCfg.copy(target = updatedTarget))
            } else {
              node
            }
          }
          if (!updatedAny) {
            false
          } else {
            val updatedWorkflow = wf.copy(graph = wf.graph.copy(nodes = updatedNodes))
            workflowRepository.saveWorkflowDraft(
              workflow = updatedWorkflow,
              recordRevision = true,
              snapshotSummary = "Updated step target element (user approved)",
            ) is com.uab.core.AppResult.Success
          }
        }
      },
      profileDirectoryProvider = {
        profileManager.getAllProfiles().map { p ->
          com.uab.automation.AutomationProfileInfo(
            id = p.id,
            profileNumber = p.profileNumber,
            profileName = p.profileName,
            isDefault = p.isDefault,
          )
        }
      },
      profileSwitcher = { targetProfileId ->
        when (val res = browserEngine.switchToProfile(targetProfileId)) {
          is com.uab.core.AppResult.Failure -> res
          is com.uab.core.AppResult.Success -> {
            val switchedProfile = res.value
            val tabId = browserEngine.activeTabId.value
              ?: browserEngine.tabs.value.firstOrNull()?.id
              ?: return@AutomationExecutionCoordinator com.uab.core.AppResult.Failure(
                com.uab.core.UabError.Execution(
                  "No active tab available in Profile #${switchedProfile.profileNumber} (${switchedProfile.profileName})."
                )
              )
            val tabUrl = browserEngine.activeTab.value?.url.orEmpty()
            com.uab.core.AppResult.Success(
              com.uab.automation.AutomationProfileSwitchOutcome(
                profileId = switchedProfile.id,
                profileNumber = switchedProfile.profileNumber,
                profileName = switchedProfile.profileName,
                activeTabId = tabId,
                activeTabUrl = tabUrl,
              )
            )
          }
        }
      },
      tabDirectoryProvider = {
        val activeId = browserEngine.activeTabId.value
        browserEngine.tabs.value.mapIndexed { idx, tab ->
          com.uab.automation.AutomationTabInfo(
            id = tab.id,
            tabNumber = idx + 1,
            title = tab.title,
            url = tab.url,
            isActive = tab.id == activeId,
          )
        }
      },
      tabSwitcher = { targetTabId, openNewTab, initialUrl ->
        val profileId = browserEngine.activeProfileId.value
        if (openNewTab) {
          val created = browserEngine.openNewTab(
            initialUrl = initialUrl?.takeIf { it.isNotBlank() } ?: UrlNormalizer.INTERNAL_HOME_URL,
            activate = true,
          )
          val tabsList = browserEngine.tabs.value
          val num = (tabsList.indexOfFirst { it.id == created.id }.takeIf { it >= 0 } ?: tabsList.lastIndex) + 1
          com.uab.core.AppResult.Success(
            com.uab.automation.AutomationTabSwitchOutcome(
              profileId = profileId,
              tabId = created.id,
              tabNumber = num,
              tabTitle = created.title,
              tabUrl = created.url,
            )
          )
        } else {
          val tabsList = browserEngine.tabs.value
          val target = tabsList.firstOrNull { it.id == targetTabId }
            ?: return@AutomationExecutionCoordinator com.uab.core.AppResult.Failure(
              com.uab.core.UabError.Validation("Target tab does not exist in active profile.")
            )
          browserEngine.selectTab(target.id)
          val updatedTabs = browserEngine.tabs.value
          val num = (updatedTabs.indexOfFirst { it.id == target.id }.takeIf { it >= 0 } ?: 0) + 1
          val activeTab = browserEngine.activeTab.value ?: target
          com.uab.core.AppResult.Success(
            com.uab.automation.AutomationTabSwitchOutcome(
              profileId = profileId,
              tabId = activeTab.id,
              tabNumber = num,
              tabTitle = activeTab.title,
              tabUrl = activeTab.url,
            )
          )
        }
      },
      bookmarkDirectoryProvider = {
        browserPersistenceRepository.observeAllBookmarks().first().mapIndexed { idx, bm ->
          com.uab.automation.AutomationBookmarkInfo(
            id = bm.id,
            bookmarkNumber = idx + 1,
            title = bm.title,
            url = bm.url,
          )
        }
      },
      tabWebViewEnsurer = { profileId, tabId ->
        val tab = browserEngine.tabs.value.firstOrNull { it.id == tabId && it.profileId == profileId }
        if (tab == null) {
          false
        } else {
          val settings = settingsRepository.getSettingsForProfile(profileId)
          withContext(dispatchers.main) {
            liveWebViewRegistry.ensureTabWebView(appContext, tab, settings)
          }
        }
      },
      browserActionHandler = { _, _, navAction ->
        when (navAction) {
          com.uab.automation.AutomationBrowserNavAction.BACK -> {
            val active = browserEngine.activeTab.value
            if (active != null && active.canGoBack) {
              browserEngine.goBack()
              com.uab.core.AppResult.Success("Navigated Back.")
            } else {
              com.uab.core.AppResult.Success("Back skipped (no prior page in tab history).")
            }
          }
          com.uab.automation.AutomationBrowserNavAction.FORWARD -> {
            val active = browserEngine.activeTab.value
            if (active != null && active.canGoForward) {
              browserEngine.goForward()
              com.uab.core.AppResult.Success("Navigated Forward.")
            } else {
              com.uab.core.AppResult.Success("Forward skipped (no next page in tab history).")
            }
          }
          com.uab.automation.AutomationBrowserNavAction.RELOAD -> {
            browserEngine.reload()
            com.uab.core.AppResult.Success("Reloaded active page.")
          }
          com.uab.automation.AutomationBrowserNavAction.HOME -> {
            browserEngine.goHome()
            com.uab.core.AppResult.Success("Navigated to Start Page.")
          }
          com.uab.automation.AutomationBrowserNavAction.SET_USER_AGENT_MOBILE -> {
            browserEngine.setUserAgentMode(com.uab.core.UserAgentMode.MOBILE)
            com.uab.core.AppResult.Success("Switched tab to Mobile User-Agent.")
          }
          com.uab.automation.AutomationBrowserNavAction.SET_USER_AGENT_DESKTOP -> {
            browserEngine.setUserAgentMode(com.uab.core.UserAgentMode.DESKTOP)
            com.uab.core.AppResult.Success("Switched tab to Desktop User-Agent.")
          }
        }
      },
      downloadConfirmationHandler = { req ->
        val deadline = System.currentTimeMillis() + req.timeoutMillis
        var pending = browserDownloadCoordinator.currentPendingRequest()
        while (pending == null && System.currentTimeMillis() < deadline) {
          kotlinx.coroutines.delay(100L)
          pending = browserDownloadCoordinator.currentPendingRequest()
        }
        val activeReq = pending
        if (activeReq == null) {
          com.uab.automation.AutomationDownloadReplayOutcome.Failed(
            message = "Timed out waiting for a download confirmation dialog.",
            isRetryable = true,
          )
        } else if (req.decision == com.uab.recorder.DownloadConfirmDecision.DECLINE) {
          browserDownloadCoordinator.declinePendingDownload(
            requestId = activeReq.requestId,
            reason = "Declined automatically by automation step.",
          )
          com.uab.automation.AutomationDownloadReplayOutcome.Declined(
            "Declined download: ${activeReq.resolvedFilename}",
          )
        } else {
          val storedTree = appContext.getSharedPreferences(PREFS_DOWNLOAD_SAF, Context.MODE_PRIVATE)
            .getString(KEY_DOWNLOAD_TREE_URI, null)
          val treeUriStr = req.treeUri?.takeIf { it.startsWith("content://") } ?: storedTree
          if (activeReq.isDangerous && !req.acknowledgeDanger) {
            // Wait up to remaining timeout for manual user confirmation if dangerous ack wasn't pre-recorded
            while (browserDownloadCoordinator.currentPendingRequest()?.requestId == activeReq.requestId &&
              System.currentTimeMillis() < deadline
            ) {
              kotlinx.coroutines.delay(150L)
            }
            if (browserDownloadCoordinator.currentPendingRequest()?.requestId == activeReq.requestId) {
              com.uab.automation.AutomationDownloadReplayOutcome.Failed(
                message = "Dangerous file (${activeReq.resolvedFilename}) requires explicit user confirmation.",
                isRetryable = false,
              )
            } else {
              com.uab.automation.AutomationDownloadReplayOutcome.Completed("Resolved dangerous download prompt: ${activeReq.resolvedFilename}")
            }
          } else if (treeUriStr != null) {
            val destUri = runCatching {
              val treeUri = Uri.parse(treeUriStr)
              val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
              val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
              DocumentsContract.createDocument(
                appContext.contentResolver,
                parentDocUri,
                activeReq.mimeType.ifBlank { "application/octet-stream" },
                activeReq.resolvedFilename.ifBlank { "download" },
              )
            }.getOrNull()
            if (destUri != null) {
              browserDownloadCoordinator.startApprovedDownload(
                requestId = activeReq.requestId,
                destinationUri = destUri,
                dangerousRiskConfirmed = req.acknowledgeDanger,
              )
              com.uab.automation.AutomationDownloadReplayOutcome.Completed(
                "Approved and started download: ${activeReq.resolvedFilename}",
              )
            } else {
              com.uab.automation.AutomationDownloadReplayOutcome.Failed(
                message = "Could not create SAF file in persisted auto-save folder. Re-select Auto-Save Folder in Browser.",
                isRetryable = false,
              )
            }
          } else {
            // Wait up to 30s for manual SAF destination selection if no auto-save folder was persisted
            val manualDeadline = System.currentTimeMillis() + 30_000L
            while (browserDownloadCoordinator.currentPendingRequest()?.requestId == activeReq.requestId &&
              System.currentTimeMillis() < manualDeadline
            ) {
              kotlinx.coroutines.delay(150L)
            }
            if (browserDownloadCoordinator.currentPendingRequest()?.requestId == activeReq.requestId) {
              com.uab.automation.AutomationDownloadReplayOutcome.Failed(
                message = "Download requires a persisted SAF Auto-Save Folder (tap Set Auto-Save Folder during download) or manual destination.",
                isRetryable = false,
              )
            } else {
              com.uab.automation.AutomationDownloadReplayOutcome.Completed(
                "Completed download confirmation: ${activeReq.resolvedFilename}",
              )
            }
          }
        }
      },
      dialogResponseHandler = { req ->
        val deadline = System.currentTimeMillis() + req.timeoutMillis
        val msgHint = req.messageContains?.trim()?.takeIf { it.isNotBlank() }
        var pending = browserDialogCoordinator.currentPendingDialog()
        while (
          (pending == null ||
            (msgHint != null && !pending.message.contains(msgHint, ignoreCase = true))) &&
          System.currentTimeMillis() < deadline
        ) {
          kotlinx.coroutines.delay(80L)
          pending = browserDialogCoordinator.currentPendingDialog()
        }
        val activeDlg = pending
        if (activeDlg == null) {
          com.uab.automation.AutomationDialogReplayOutcome.Failed(
            message = "Timed out waiting for JavaScript ${req.dialogType} dialog.",
            isRetryable = true,
          )
        } else {
          if (req.decision == com.uab.recorder.JsDialogActionDecision.CONFIRM) {
            browserDialogCoordinator.confirmDialog(activeDlg.dialogId, req.promptText)
            com.uab.automation.AutomationDialogReplayOutcome.Handled(
              "Confirmed ${activeDlg.type} dialog.",
            )
          } else {
            browserDialogCoordinator.cancelDialog(activeDlg.dialogId)
            com.uab.automation.AutomationDialogReplayOutcome.Handled(
              "Dismissed ${activeDlg.type} dialog.",
            )
          }
        }
      },
      permissionResponseHandler = { req ->
        val deadline = System.currentTimeMillis() + req.timeoutMillis
        var pending = browserPermissionCoordinator.currentPendingRequest()
        while (pending == null && System.currentTimeMillis() < deadline) {
          kotlinx.coroutines.delay(100L)
          pending = browserPermissionCoordinator.currentPendingRequest()
        }
        val activePerm = pending
        if (activePerm == null) {
          com.uab.automation.AutomationPermissionReplayOutcome.Failed(
            message = "Timed out waiting for website permission prompt.",
            isRetryable = true,
          )
        } else if (req.decision == com.uab.recorder.PermissionActionDecision.DENY) {
          browserPermissionCoordinator.denyPendingRequest(
            requestId = activePerm.requestId,
            reason = "Denied by automation step.",
          )
          com.uab.automation.AutomationPermissionReplayOutcome.Handled(
            "Denied ${activePerm.permissions.joinToString { it.displayName }} for ${activePerm.origin}.",
          )
        } else {
          val androidGranted = activePerm.permissions.all { permType ->
            if (permType == com.uab.browser.WebsitePermissionType.GEOLOCATION) {
              permType.androidPermissions.any {
                ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED
              }
            } else {
              permType.androidPermissions.all {
                ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED
              }
            }
          }
          if (androidGranted) {
            val navGen = liveWebViewRegistry.getNavigationGeneration(activePerm.profileId, activePerm.tabId)
            val ok = browserPermissionCoordinator.approvePendingRequest(
              requestId = activePerm.requestId,
              androidPermissionsGranted = true,
              currentNavigationGeneration = navGen,
            )
            if (ok) {
              com.uab.automation.AutomationPermissionReplayOutcome.Handled(
                "Allowed ${activePerm.permissions.joinToString { it.displayName }} for ${activePerm.origin}.",
              )
            } else {
              com.uab.automation.AutomationPermissionReplayOutcome.Failed(
                message = "Permission prompt changed before approval could complete.",
                isRetryable = false,
              )
            }
          } else {
            // Wait up to 30s for user to respond manually when OS runtime permission is not yet granted
            val manualDeadline = System.currentTimeMillis() + 30_000L
            while (browserPermissionCoordinator.currentPendingRequest()?.requestId == activePerm.requestId &&
              System.currentTimeMillis() < manualDeadline
            ) {
              kotlinx.coroutines.delay(150L)
            }
            if (browserPermissionCoordinator.currentPendingRequest()?.requestId == activePerm.requestId) {
              com.uab.automation.AutomationPermissionReplayOutcome.Failed(
                message = "Android system permission is required before allowing ${activePerm.origin}.",
                isRetryable = false,
              )
            } else {
              com.uab.automation.AutomationPermissionReplayOutcome.Handled(
                "Resolved permission prompt for ${activePerm.origin}.",
              )
            }
          }
        }
      },
      vaultUploadHandler = { req ->
        val deadline = System.currentTimeMillis() + req.timeoutMillis
        var pending = browserFileUploadCoordinator.uiState.value.pendingRequest?.takeIf {
          it.profileId == req.profileId && it.tabId == req.tabId
        } ?: browserFileUploadCoordinator.uiState.value.pendingRequest
        while (pending == null && System.currentTimeMillis() < deadline) {
          kotlinx.coroutines.delay(100L)
          pending = browserFileUploadCoordinator.uiState.value.pendingRequest?.takeIf {
            it.profileId == req.profileId && it.tabId == req.tabId
          } ?: browserFileUploadCoordinator.uiState.value.pendingRequest
        }
        val activeUpload = pending
        if (activeUpload == null) {
          com.uab.automation.AutomationVaultUploadReplayOutcome.Failed(
            message = "Timed out waiting for the website file chooser (<input type=\"file\">).",
            isRetryable = true,
          )
        } else {
          val allVaults = mediaVaultCoordinator.getAllVaults()
          val visibleVaults = com.uab.browser.MediaVaultRules.vaultsVisibleToProfile(req.profileId, allVaults)
          val vault = req.vaultId?.let { id -> allVaults.firstOrNull { it.id == id } }
            ?: req.vaultName?.let { name -> visibleVaults.firstOrNull { it.name.equals(name, ignoreCase = true) } }
            ?: com.uab.browser.MediaVaultRules.resolvePreferredVault(activeUpload.origin, req.profileId, visibleVaults)

          if (vault == null) {
            com.uab.automation.AutomationVaultUploadReplayOutcome.Failed(
              message = "No matching Upload Vault found. Create a vault or select one in this step.",
              isRetryable = false,
            )
          } else {
            val items = mediaVaultCoordinator.getItemsForVault(
              vault = vault,
              forceRefreshSaf = com.uab.browser.MediaVaultRules.isSafTreeVault(vault),
            )
            val maxAllowed = if (activeUpload.allowMultiple) req.maxFiles.coerceIn(1, 20) else 1
            val chosenItems = com.uab.browser.MediaVaultRules.selectVaultItemsForAutomation(
              items = items,
              selectionMode = req.selectionMode,
              pattern = req.filePattern,
              maxFiles = maxAllowed,
              rawAcceptTypes = activeUpload.rawAcceptTypes,
            )
            if (chosenItems.isEmpty()) {
              com.uab.automation.AutomationVaultUploadReplayOutcome.Failed(
                message = "No files in vault '${vault.name}' matched mode '${req.selectionMode.displayName}'" +
                  (req.filePattern?.takeIf { it.isNotBlank() }?.let { " / '$it'" } ?: "") + ".",
                isRetryable = false,
              )
            } else {
              val descriptors = mediaVaultCoordinator.resolveUploadDescriptors(vault, chosenItems)
              if (descriptors.isEmpty()) {
                com.uab.automation.AutomationVaultUploadReplayOutcome.Failed(
                  message = "Matched file(s) in vault '${vault.name}' could not be opened securely.",
                  isRetryable = false,
                )
              } else {
                val navGen = liveWebViewRegistry.getNavigationGeneration(activeUpload.profileId, activeUpload.tabId)
                val delivered = browserFileUploadCoordinator.onFilesSelected(
                  requestId = activeUpload.requestId,
                  selectedFiles = descriptors,
                  currentProfileId = activeUpload.profileId,
                  currentTabId = activeUpload.tabId,
                  currentNavigationGeneration = navGen,
                )
                if (delivered.isValid) {
                  com.uab.automation.AutomationVaultUploadReplayOutcome.Uploaded(
                    "Uploaded ${descriptors.size} file(s) from '${vault.name}': ${descriptors.joinToString { it.displayName }}",
                  )
                } else {
                  val err = delivered.errorMessage
                    ?: browserFileUploadCoordinator.uiState.value.statusMessage
                    ?: "Upload rejected by website file chooser validation."
                  com.uab.automation.AutomationVaultUploadReplayOutcome.Failed(
                    message = err,
                    isRetryable = false,
                  )
                }
              }
            }
          }
        }
      },
      programmaticReplayStateCallback = { active ->
        recordingSessionManager.setProgrammaticReplayActive(active)
      },
    )
  }

  val workflowPersistenceRepository: WorkflowPersistenceRepository by lazy {
    RoomWorkflowPersistenceRepository(database)
  }

  val workflowDiagnostics: WorkflowDiagnostics by lazy {
    WorkflowDiagnostics(diagnosticsLogger = diagnosticsLogger)
  }

  val workflowReferenceLookup: WorkflowReferenceLookup by lazy {
    RepositoryWorkflowReferenceLookup(
      recordingRepository = recordedActionRepository,
      extractionRepository = extractionRepository,
      scriptRepository = scriptRepository,
    )
  }

  val workflowRepository: WorkflowRepository by lazy {
    WorkflowRepository(
      persistence = workflowPersistenceRepository,
      diagnostics = workflowDiagnostics,
      referenceLookup = workflowReferenceLookup,
    )
  }

  val workflowExecutionAdapter: WorkflowExecutionAdapter by lazy {
    WorkflowExecutionAdapter(
      workflowRepository = workflowRepository,
      executionCoordinator = automationExecutionCoordinator,
      referenceLookup = workflowReferenceLookup,
      diagnostics = workflowDiagnostics,
    )
  }

  val browserFileUploadCoordinator: BrowserFileUploadCoordinator by lazy {
    BrowserFileUploadCoordinator(
      activeProfileIdProvider = { profileManager.activeProfile.value?.id },
    )
  }

  val mediaVaultCoordinator: com.uab.browser.MediaVaultCoordinator by lazy {
    com.uab.browser.MediaVaultCoordinator(
      context = appContext,
      mediaVaultDao = com.uab.storage.dao.MediaVaultDaoProvider.from(database),
      dispatchers = dispatchers,
    )
  }

  val browserDownloadCoordinator: BrowserDownloadCoordinator by lazy {
    // Ensure settings collector is active before reading httpsOnlyFlag.
    settingsRepository
    BrowserDownloadCoordinator(
      persistence = browserFilePersistenceRepository,
      transport = HttpUrlConnectionDownloadTransport(),
      destinationWriter = ContentResolverDownloadDestinationWriter(appContext),
      dispatchers = dispatchers,
      httpsOnlyProvider = { httpsOnlyFlag.get() },
      cookieHeaderProvider = { profileId, url -> resolveProfileCookieHeader(profileId, url) },
    )
  }

  val browserPermissionCoordinator: BrowserPermissionCoordinator by lazy {
    BrowserPermissionCoordinator(
      persistence = browserFilePersistenceRepository,
      dispatchers = dispatchers,
      activeProfileIdProvider = { profileManager.activeProfile.value?.id },
      onProfileGeolocationOriginRevoked = { profileId, origin ->
        containerScope.launch {
          val profileKey = resolveProfileKey(profileId)
          withContext(dispatchers.main) {
            profileStoreAdapter.clearGeolocationForOrigin(profileKey, origin)
          }
        }
      },
    )
  }

  private suspend fun resolveProfileKey(profileId: String): String {
    val active = profileManager.activeProfile.value
    if (active != null && active.id == profileId) return active.profileKey
    return profileManager.getProfile(profileId)?.profileKey
      ?: com.uab.profiles.ProfileKeySanitizer.DEFAULT_WEBKIT_PROFILE_KEY
  }

  private suspend fun resolveProfileCookieHeader(profileId: String, url: String): String? {
    val profileKey = resolveProfileKey(profileId)
    return withContext(dispatchers.main) {
      profileStoreAdapter.getCookieHeader(profileKey, url)
    }
  }

  val browserDialogCoordinator: BrowserDialogCoordinator by lazy {
    BrowserDialogCoordinator(
      activeProfileIdProvider = { profileManager.activeProfile.value?.id },
    )
  }

  val browserEngine: BrowserEngine by lazy {
    DefaultBrowserEngine(
      persistence = browserPersistenceRepository,
      settingsRepository = settingsRepository,
      profileManager = profileManager,
      switchGuard = profileSwitchGuard,
      dispatchers = dispatchers,
      inspectorCoordinator = domInspectionCoordinator,
      recordingSessionManager = recordingSessionManager,
      automationLifecycleListener = automationExecutionCoordinator,
      fileUploadCoordinator = browserFileUploadCoordinator,
      downloadCoordinator = browserDownloadCoordinator,
      permissionCoordinator = browserPermissionCoordinator,
      dialogCoordinator = browserDialogCoordinator,
      visualSelectionActiveProvider = { recordingSessionManager.visualSelection.value.isActive },
      diagnosticsLogger = diagnosticsLogger,
    )
  }

  fun getWebKitCapabilityReport(): WebKitCapabilityReport =
    profileCompatibilityChecker.inspectWebKitCapabilities(appContext)

  fun getProfileCompatibilityStatus(): ProfileCompatibilityStatus =
    profileCompatibilityChecker.checkCompatibility()

  val moduleBoundaries: List<ModuleBoundaryStatus> = listOf(
    ModuleBoundaryStatus(":app", "Milestone 1–13", true, "Compose UI shell, Advanced Tab Overview, Browser, Downloads, Permissions, Profiles, DOM & Visual OCR Inspector, Recorder, Execution, Extraction, Conditions, Workflows & Scripts"),
    ModuleBoundaryStatus(":core", "Milestone 1", true, "Dispatchers, Result/Error types, URL normalizer"),
    ModuleBoundaryStatus(":storage", "Milestone 1–14", true, "Room DB v14 (33 entities + MIGRATION_1_2..MIGRATION_13_14) & DataStore"),
    ModuleBoundaryStatus(":browser", "Milestone 1–5, 10, 12–13", true, "Profile-isolated BrowserEngine, Tab groups/pin/suspend/session persistence, WebView ports, SAF uploads/downloads, permissions & dialogs"),
    ModuleBoundaryStatus(":profiles", "Milestone 2", true, "ProfileManager, ProfileStore adapter & SwitchGuard"),
    ModuleBoundaryStatus(":inspector", "Milestone 3–4", true, "Universal DOM inspection, hit-testing, Shadow DOM, iframes, selectors & form monitor"),
    ModuleBoundaryStatus(":recorder", "Milestone 4, 6–11", true, "Visual selector, interaction recorder, EXTRACT_DATA, SET_VARIABLE, EXECUTE_SCRIPT, VISUAL_CLICK, WAIT & IF/ELSE blocks"),
    ModuleBoundaryStatus(":automation", "Milestone 5–11", true, "Controlled sequential execution, wait/sync/recovery engine, safety guard, variable ops, extraction, conditions, Workflow, Script & Visual OCR Adapters"),
    ModuleBoundaryStatus(":extraction", "Milestone 6", true, "DataExtractionEngine, CollectionExtractionEngine, VariableManager, Resolver & JSON/CSV Exporters"),
    ModuleBoundaryStatus(":conditions", "Milestone 7", true, "ConditionEngine, typed ConditionEvaluator, Validator, ExpressionParser & ExecutionPlanner active"),
    ModuleBoundaryStatus(":workflow", "Milestone 8–9", true, "Visual Workflow Builder, DAG Validator, WorkflowCompiler (with revision-bound SCRIPT nodes), Strict JSON Serializer & Room persistence"),
    ModuleBoundaryStatus(":scripting", "Milestone 9", true, "UAB Script Lexer, Parser, AST Validator, Deterministic Sandboxed Interpreter, ScriptSerializer & Room Repository"),
    ModuleBoundaryStatus(":visual", "Milestone 10", true, "ML Kit on-device OCR, visible WebView screenshot capture, coordinate mapper, staleness guard, visual target resolver & selector repository"),
    ModuleBoundaryStatus(":diagnostics", "Milestone 11", true, "DiagnosticsLogger & SensitiveDataRedactor active"),
  )
}
