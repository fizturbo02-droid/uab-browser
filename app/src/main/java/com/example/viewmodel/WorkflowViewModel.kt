package com.example.viewmodel

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.uab.automation.AutomationExecutionConfig
import com.uab.automation.AutomationExecutionCoordinator
import com.uab.automation.AutomationExecutionState
import com.uab.automation.ExecutionCheckpoint
import com.uab.automation.WorkflowExecutionAdapter
import com.uab.automation.WorkflowExecutionPreparationReport
import com.uab.browser.BrowserEngine
import com.uab.browser.BrowserTabState
import com.uab.conditions.ConditionDefinition
import com.uab.conditions.ConditionErrorPolicy
import com.uab.conditions.ConditionNode
import com.uab.conditions.ConditionOperand
import com.uab.conditions.ConditionOperandType
import com.uab.conditions.ConditionOperator
import com.uab.conditions.ConditionValueType
import com.uab.conditions.LogicalOperator
import com.uab.core.AppResult
import com.uab.extraction.ExtractionDefinition
import com.uab.extraction.ExtractionRepository
import com.uab.extraction.VariableDataType
import com.uab.extraction.VariableManager
import com.uab.inspector.SelectorType
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileManager
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionRepository
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecordingDraft
import com.uab.recorder.SerializedSelector
import com.uab.scripting.ScriptDefinition
import com.uab.scripting.ScriptFailurePolicy
import com.uab.scripting.ScriptRepository
import com.uab.storage.entities.BookmarkEntity
import com.uab.storage.repository.SettingsRepository
import com.uab.workflow.CompiledWorkflowPlan
import com.uab.workflow.WorkflowCompilationError
import com.uab.workflow.WorkflowCompilationResult
import com.uab.workflow.WorkflowCompiler
import com.uab.workflow.WorkflowConnection
import com.uab.workflow.WorkflowConnectionType
import com.uab.workflow.WorkflowDefinition
import com.uab.workflow.WorkflowDiagnosticEntry
import com.uab.workflow.WorkflowExecutionReference
import com.uab.workflow.WorkflowGraph
import com.uab.workflow.WorkflowGraphValidator
import com.uab.workflow.WorkflowLimits
import com.uab.workflow.WorkflowMetadata
import com.uab.workflow.WorkflowNode
import com.uab.workflow.WorkflowNodeConfig
import com.uab.workflow.WorkflowNodePosition
import com.uab.workflow.WorkflowNodeType
import com.uab.workflow.WorkflowPorts
import com.uab.workflow.WorkflowReferenceLookup
import com.uab.workflow.WorkflowRepository
import com.uab.workflow.WorkflowRevisionSummary
import com.uab.workflow.WorkflowValidationResult
import com.uab.workflow.WorkflowVariableOperationType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.UUID

data class PendingConnectionDrag(
  val sourceNodeId: String,
  val sourcePortId: String,
  val connectionType: WorkflowConnectionType,
)

data class WorkflowCanvasViewport(
  val scale: Float = 1f,
  val panX: Float = 40f,
  val panY: Float = 40f,
)

data class WorkflowUiState(
  val activeProfileId: String = "",
  val activeProfileName: String = "Default",
  val availableProfiles: List<BrowserProfile> = emptyList(),
  val activeProfileTabs: List<BrowserTabState> = emptyList(),
  val universalBookmarks: List<BookmarkEntity> = emptyList(),
  val activeTabId: String? = null,
  val activePageUrl: String = "",
  val showAllProfiles: Boolean = true,
  val searchQuery: String = "",
  val workflows: List<WorkflowMetadata> = emptyList(),
  val activeWorkflow: WorkflowDefinition? = null,
  val hasUnsavedChanges: Boolean = false,
  val dragOffsets: Map<String, WorkflowNodePosition> = emptyMap(),
  val selectedNodeId: String? = null,
  val selectedConnectionId: String? = null,
  val pendingConnection: PendingConnectionDrag? = null,
  val canvasViewport: WorkflowCanvasViewport = WorkflowCanvasViewport(),
  val validationResult: WorkflowValidationResult = WorkflowValidationResult(),
  val compiledPlan: CompiledWorkflowPlan? = null,
  val compilationErrors: List<WorkflowCompilationError> = emptyList(),
  val isCompiling: Boolean = false,
  val revisions: List<WorkflowRevisionSummary> = emptyList(),
  val diagnostics: List<WorkflowDiagnosticEntry> = emptyList(),
  val availableRecordings: List<RecordingDraft> = emptyList(),
  val availableExtractions: List<ExtractionDefinition> = emptyList(),
  val availableScripts: List<ScriptDefinition> = emptyList(),
  val availableConditionVariables: List<AvailableConditionVariableHint> = emptyList(),
  val executionState: AutomationExecutionState = AutomationExecutionState(),
  val preRunPreparation: WorkflowExecutionPreparationReport? = null,
  val resumableCheckpoint: ExecutionCheckpoint? = null,
  val lastExportJson: String? = null,
  val feedbackMessage: String? = null,
  val errorMessage: String? = null,
) {
  val isValidCompiledPlanReady: Boolean
    get() = activeWorkflow != null &&
      validationResult.isValid &&
      compiledPlan != null &&
      compilationErrors.isEmpty() &&
      !isCompiling
}

@OptIn(ExperimentalCoroutinesApi::class)
class WorkflowViewModel(
  private val workflowRepository: WorkflowRepository,
  private val workflowExecutionAdapter: WorkflowExecutionAdapter,
  private val recordingRepository: RecordedActionRepository,
  private val extractionRepository: ExtractionRepository,
  private val variableManager: VariableManager,
  private val automationCoordinator: AutomationExecutionCoordinator,
  private val browserEngine: BrowserEngine,
  private val profileManager: ProfileManager,
  private val referenceLookup: WorkflowReferenceLookup? = null,
  private val scriptRepository: ScriptRepository? = null,
  private val settingsRepository: SettingsRepository? = null,
) : ViewModel() {

  private val _showAllProfiles = MutableStateFlow(true)
  private val _searchQuery = MutableStateFlow("")
  private val _activeWorkflow = MutableStateFlow<WorkflowDefinition?>(null)
  private val _hasUnsavedChanges = MutableStateFlow(false)
  private val _dragOffsets = MutableStateFlow<Map<String, WorkflowNodePosition>>(emptyMap())
  private val _selectedNodeId = MutableStateFlow<String?>(null)
  private val _selectedConnectionId = MutableStateFlow<String?>(null)
  private val _pendingConnection = MutableStateFlow<PendingConnectionDrag?>(null)
  private val _canvasViewport = MutableStateFlow(WorkflowCanvasViewport())
  private val _validationResult = MutableStateFlow(WorkflowValidationResult())
  private val _compiledPlan = MutableStateFlow<CompiledWorkflowPlan?>(null)
  private val _compilationErrors = MutableStateFlow<List<WorkflowCompilationError>>(emptyList())
  private val _isCompiling = MutableStateFlow(false)
  private val _revisions = MutableStateFlow<List<WorkflowRevisionSummary>>(emptyList())
  private val _preRunPreparation = MutableStateFlow<WorkflowExecutionPreparationReport?>(null)
  private val _lastExportJson = MutableStateFlow<String?>(null)
  private val _feedbackMessage = MutableStateFlow<String?>(null)
  private val _errorMessage = MutableStateFlow<String?>(null)

  private var compileJob: Job? = null
  private var activeExecutionTrackingRef: WorkflowExecutionReference? = null

  private val workflowsListFlow = combine(
    browserEngine.activeProfileId,
    _showAllProfiles,
  ) { profileId, showAll ->
    profileId to showAll
  }.flatMapLatest { (profileId, showAll) ->
    if (showAll || profileId.isBlank()) {
      workflowRepository.observeAllWorkflowMetadata()
    } else {
      workflowRepository.observeWorkflowMetadataForProfile(profileId)
    }
  }

  private val recordingsFlow = recordingRepository.observeAllRecordings()

  private val extractionsFlow = extractionRepository.observeDefinitions(null)

  private val userVarsFlow = variableManager.observeAllUserDefinedVariables()

  private val scriptsFlow = scriptRepository?.observeAllScripts() ?: flowOf(emptyList())

  private val checkpointsFlow = browserEngine.activeProfileId.flatMapLatest { profileId ->
    if (profileId.isBlank()) flowOf(emptyList())
    else workflowExecutionAdapter.observeCheckpointsForProfile(profileId)
  }

  private data class ListSlice(
    val profileId: String,
    val profileName: String,
    val availableProfiles: List<BrowserProfile>,
    val activeProfileTabs: List<BrowserTabState>,
    val universalBookmarks: List<BookmarkEntity>,
    val activeTabId: String?,
    val activePageUrl: String,
    val showAllProfiles: Boolean,
    val searchQuery: String,
    val workflows: List<WorkflowMetadata>,
  )

  private val listSliceFlow = combine(
    browserEngine.activeProfileId,
    profileManager.profiles,
    browserEngine.activeTab,
    _showAllProfiles,
    _searchQuery,
    workflowsListFlow,
    browserEngine.tabs,
    browserEngine.bookmarks,
  ) { values ->
    @Suppress("UNCHECKED_CAST")
    val profileId = values[0] as String
    val profiles = (values[1] as List<BrowserProfile>).sortedBy { it.profileNumber }
    val activeTab = values[2] as BrowserTabState?
    val showAll = values[3] as Boolean
    val query = values[4] as String
    val workflows = values[5] as List<WorkflowMetadata>
    @Suppress("UNCHECKED_CAST")
    val tabs = values[6] as List<BrowserTabState>
    @Suppress("UNCHECKED_CAST")
    val bookmarks = values[7] as List<BookmarkEntity>
    val profileName = profiles.firstOrNull { it.id == profileId }?.profileName ?: "Default"
    val activePageUrl = activeTab?.url?.takeIf { !activeTab.isHomePage }.orEmpty()
    val filtered = if (query.isBlank()) workflows else {
      val q = query.trim().lowercase()
      workflows.filter { it.name.lowercase().contains(q) || it.description.lowercase().contains(q) }
    }
    ListSlice(profileId, profileName, profiles, tabs, bookmarks, activeTab?.id, activePageUrl, showAll, query, filtered)
  }

  private data class EditorSlice(
    val activeWorkflow: WorkflowDefinition?,
    val hasUnsavedChanges: Boolean,
    val dragOffsets: Map<String, WorkflowNodePosition>,
    val selectedNodeId: String?,
    val selectedConnectionId: String?,
    val pendingConnection: PendingConnectionDrag?,
    val viewport: WorkflowCanvasViewport,
  )

  private val editorSliceFlow = combine(
    _activeWorkflow,
    _hasUnsavedChanges,
    _dragOffsets,
    _selectedNodeId,
    _selectedConnectionId,
    _pendingConnection,
    _canvasViewport,
  ) { values ->
    @Suppress("UNCHECKED_CAST")
    EditorSlice(
      activeWorkflow = values[0] as WorkflowDefinition?,
      hasUnsavedChanges = values[1] as Boolean,
      dragOffsets = values[2] as Map<String, WorkflowNodePosition>,
      selectedNodeId = values[3] as String?,
      selectedConnectionId = values[4] as String?,
      pendingConnection = values[5] as PendingConnectionDrag?,
      viewport = values[6] as WorkflowCanvasViewport,
    )
  }

  private data class CompileSlice(
    val validation: WorkflowValidationResult,
    val plan: CompiledWorkflowPlan?,
    val errors: List<WorkflowCompilationError>,
    val isCompiling: Boolean,
    val revisions: List<WorkflowRevisionSummary>,
    val diagnostics: List<WorkflowDiagnosticEntry>,
  )

  private val compileSliceFlow = combine(
    _validationResult,
    _compiledPlan,
    _compilationErrors,
    _isCompiling,
    _revisions,
    workflowRepository.observeDiagnosticEvents(),
  ) { values ->
    @Suppress("UNCHECKED_CAST")
    CompileSlice(
      validation = values[0] as WorkflowValidationResult,
      plan = values[1] as CompiledWorkflowPlan?,
      errors = values[2] as List<WorkflowCompilationError>,
      isCompiling = values[3] as Boolean,
      revisions = values[4] as List<WorkflowRevisionSummary>,
      diagnostics = values[5] as List<WorkflowDiagnosticEntry>,
    )
  }

  private data class ResourcesAndFeedbackSlice(
    val recordings: List<RecordingDraft>,
    val extractions: List<ExtractionDefinition>,
    val scripts: List<ScriptDefinition>,
    val variableHints: List<AvailableConditionVariableHint>,
    val execState: AutomationExecutionState,
    val preRunPrep: WorkflowExecutionPreparationReport?,
    val lastExportJson: String?,
    val feedback: String?,
    val error: String?,
  )

  private val resourcesSliceFlow = combine(
    recordingsFlow,
    extractionsFlow,
    scriptsFlow,
    userVarsFlow,
    _activeWorkflow,
    automationCoordinator.executionState,
    _preRunPreparation,
    _lastExportJson,
    _feedbackMessage,
    _errorMessage,
  ) { values ->
    @Suppress("UNCHECKED_CAST")
    val recordings = values[0] as List<RecordingDraft>
    val extractions = values[1] as List<ExtractionDefinition>
    val scripts = values[2] as List<ScriptDefinition>
    val userVars = values[3] as List<com.uab.extraction.UabVariable>
    val wf = values[4] as WorkflowDefinition?
    val execState = values[5] as AutomationExecutionState
    val prep = values[6] as WorkflowExecutionPreparationReport?
    val exportJson = values[7] as String?
    val fb = values[8] as String?
    val err = values[9] as String?

    val hints = linkedMapOf<String, AvailableConditionVariableHint>()
    userVars.forEach { v ->
      hints[v.name] = AvailableConditionVariableHint(
        name = v.name,
        valueType = v.dataType.toConditionValueType(),
        scopeLabel = v.scope.displayName,
      )
    }
    extractions.filter { it.outputVariableName.isNotBlank() }.forEach { ext ->
      hints.putIfAbsent(
        ext.outputVariableName,
        AvailableConditionVariableHint(
          name = ext.outputVariableName,
          valueType = null,
          scopeLabel = "Extraction: ${ext.name}",
        )
      )
    }
    wf?.graph?.nodes?.forEach { node ->
      when (val cfg = node.config) {
        is WorkflowNodeConfig.ExtractionConfig -> {
          val outVar = cfg.outputVariableName.trim()
          if (outVar.isNotBlank()) {
            hints.putIfAbsent(
              outVar,
              AvailableConditionVariableHint(outVar, null, "Node: ${node.displayName}")
            )
          }
        }
        is WorkflowNodeConfig.VariableConfig -> {
          val varName = cfg.variableName.trim()
          if (varName.isNotBlank()) {
            val type = if (cfg.operation == WorkflowVariableOperationType.INCREMENT) {
              ConditionValueType.NUMBER
            } else cfg.dataType.toConditionValueType()
            hints[varName] = AvailableConditionVariableHint(varName, type, "Workflow Variable")
          }
        }
        is WorkflowNodeConfig.ScriptConfig -> {
          cfg.outputMappings.forEach { mapping ->
            val target = mapping.targetVariableName.trim()
            if (target.isNotBlank()) {
              hints.putIfAbsent(
                target,
                AvailableConditionVariableHint(target, null, "Script Output: ${cfg.scriptName.ifBlank { node.displayName }}")
              )
            }
          }
        }
        else -> Unit
      }
    }

    ResourcesAndFeedbackSlice(
      recordings = recordings,
      extractions = extractions,
      scripts = scripts,
      variableHints = hints.values.sortedBy { it.name },
      execState = execState,
      preRunPrep = prep,
      lastExportJson = exportJson,
      feedback = fb,
      error = err,
    )
  }

  val uiState: StateFlow<WorkflowUiState> = combine(
    listSliceFlow,
    editorSliceFlow,
    compileSliceFlow,
    resourcesSliceFlow,
    checkpointsFlow,
  ) { listSlice, editorSlice, compileSlice, resSlice, checkpoints ->
    val activeWf = editorSlice.activeWorkflow
    val matchingCheckpoint = if (activeWf != null) {
      checkpoints.firstOrNull { chk ->
        chk.workflowId == activeWf.id &&
          chk.workflowRevision == activeWf.revision &&
          chk.profileId == listSlice.profileId &&
          (listSlice.activeTabId == null || chk.tabId == listSlice.activeTabId)
      }
    } else null

    WorkflowUiState(
      activeProfileId = listSlice.profileId,
      activeProfileName = listSlice.profileName,
      availableProfiles = listSlice.availableProfiles,
      activeProfileTabs = listSlice.activeProfileTabs,
      universalBookmarks = listSlice.universalBookmarks,
      activeTabId = listSlice.activeTabId,
      activePageUrl = listSlice.activePageUrl,
      showAllProfiles = listSlice.showAllProfiles,
      searchQuery = listSlice.searchQuery,
      workflows = listSlice.workflows,
      activeWorkflow = activeWf,
      hasUnsavedChanges = editorSlice.hasUnsavedChanges,
      dragOffsets = editorSlice.dragOffsets,
      selectedNodeId = editorSlice.selectedNodeId,
      selectedConnectionId = editorSlice.selectedConnectionId,
      pendingConnection = editorSlice.pendingConnection,
      canvasViewport = editorSlice.viewport,
      validationResult = compileSlice.validation,
      compiledPlan = compileSlice.plan,
      compilationErrors = compileSlice.errors,
      isCompiling = compileSlice.isCompiling,
      revisions = compileSlice.revisions,
      diagnostics = compileSlice.diagnostics,
      availableRecordings = resSlice.recordings,
      availableExtractions = resSlice.extractions,
      availableScripts = resSlice.scripts,
      availableConditionVariables = resSlice.variableHints,
      executionState = resSlice.execState,
      preRunPreparation = resSlice.preRunPrep,
      resumableCheckpoint = matchingCheckpoint,
      lastExportJson = resSlice.lastExportJson,
      feedbackMessage = resSlice.feedback,
      errorMessage = resSlice.error,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5_000L),
    initialValue = WorkflowUiState(),
  )

  init {
    viewModelScope.launch {
      automationCoordinator.executionState.collect { execState ->
        val ref = activeExecutionTrackingRef
        if (ref != null && execState.status.isTerminal() && execState.recordingId == "workflow:${ref.workflowId}") {
          activeExecutionTrackingRef = null
          workflowExecutionAdapter.recordWorkflowExecutionOutcome(
            workflowId = ref.workflowId,
            profileId = ref.profileId,
            revision = ref.revision,
            state = execState,
          )
        }
      }
    }
  }

  fun setShowAllProfiles(showAll: Boolean) {
    _showAllProfiles.value = showAll
  }

  fun setSearchQuery(query: String) {
    _searchQuery.value = query
  }

  fun dismissMessages() {
    _feedbackMessage.value = null
    _errorMessage.value = null
  }

  fun createWorkflow(
    name: String,
    description: String = "",
    startUrl: String = "",
    onCreated: ((WorkflowDefinition) -> Unit)? = null,
  ) {
    dismissMessages()
    viewModelScope.launch {
      val profileId = browserEngine.activeProfileId.value.ifBlank { "default_profile" }
      when (
        val res = workflowRepository.createWorkflow(
          name = name,
          description = description,
          profileId = profileId,
          startUrl = startUrl,
        )
      ) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          loadWorkflowIntoEditor(res.value)
          _feedbackMessage.value = "Created workflow \"${res.value.name}\"."
          onCreated?.invoke(res.value)
        }
      }
    }
  }

  fun openWorkflow(workflowId: String, onLoaded: (() -> Unit)? = null) {
    dismissMessages()
    viewModelScope.launch {
      val loaded = workflowRepository.getWorkflow(workflowId)
      if (loaded == null) {
        _errorMessage.value = "Workflow was not found."
        return@launch
      }
      loadWorkflowIntoEditor(loaded)
      onLoaded?.invoke()
    }
  }

  fun closeEditor() {
    compileJob?.cancel()
    _activeWorkflow.value = null
    _hasUnsavedChanges.value = false
    _dragOffsets.value = emptyMap()
    _selectedNodeId.value = null
    _selectedConnectionId.value = null
    _pendingConnection.value = null
    _preRunPreparation.value = null
  }

  private fun loadWorkflowIntoEditor(workflow: WorkflowDefinition) {
    _activeWorkflow.value = workflow
    _hasUnsavedChanges.value = false
    _dragOffsets.value = emptyMap()
    _selectedNodeId.value = workflow.startNodeId ?: workflow.graph.nodes.firstOrNull()?.id
    _selectedConnectionId.value = null
    _pendingConnection.value = null
    _canvasViewport.value = WorkflowCanvasViewport(scale = 1f, panX = 40f, panY = 80f)
    scheduleRecompile(workflow, debounceMillis = 0L)
    viewModelScope.launch {
      _revisions.value = workflowRepository.getRevisions(workflow.id)
    }
  }

  fun renameWorkflow(workflowId: String, newName: String, newDescription: String? = null) {
    dismissMessages()
    viewModelScope.launch {
      when (val res = workflowRepository.renameWorkflow(workflowId, newName, newDescription)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          if (_activeWorkflow.value?.id == workflowId) {
            _activeWorkflow.value = res.value
            _revisions.value = workflowRepository.getRevisions(workflowId)
          }
          _feedbackMessage.value = "Renamed workflow to \"${res.value.name}\"."
        }
      }
    }
  }

  fun duplicateWorkflow(
    workflowId: String,
    newName: String? = null,
    openAfterDuplicate: Boolean = false,
  ) {
    dismissMessages()
    viewModelScope.launch {
      when (val res = workflowRepository.duplicateWorkflow(workflowId, newName)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          if (openAfterDuplicate) {
            loadWorkflowIntoEditor(res.value)
          }
          _feedbackMessage.value = "Duplicated as \"${res.value.name}\"."
        }
      }
    }
  }

  fun copyWorkflowIntoAnother(
    sourceWorkflowId: String,
    targetWorkflowId: String,
  ) {
    dismissMessages()
    viewModelScope.launch {
      when (val res = workflowRepository.copyWorkflowIntoTarget(sourceWorkflowId, targetWorkflowId)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          if (_activeWorkflow.value?.id == targetWorkflowId) {
            loadWorkflowIntoEditor(res.value)
          }
          _feedbackMessage.value = "Copied whole workflow into \"${res.value.name}\" (rev ${res.value.revision})."
        }
      }
    }
  }

  fun refreshActiveWorkflowIfMatches(workflowId: String) {
    if (_activeWorkflow.value?.id != workflowId) return
    viewModelScope.launch {
      val refreshed = workflowRepository.getWorkflow(workflowId) ?: return@launch
      loadWorkflowIntoEditor(refreshed)
    }
  }

  fun resolveWorkflowStartUrl(workflowId: String, onResolved: (String) -> Unit) {
    viewModelScope.launch {
      val wf = _activeWorkflow.value?.takeIf { it.id == workflowId }
        ?: workflowRepository.getWorkflow(workflowId)
      val startUrl = wf?.graph?.nodes
        ?.firstOrNull { it.nodeType == WorkflowNodeType.START }
        ?.let { it.config as? WorkflowNodeConfig.StartConfig }
        ?.startUrl
        .orEmpty()
      onResolved(startUrl)
    }
  }

  fun deleteWorkflow(workflowId: String) {
    dismissMessages()
    viewModelScope.launch {
      when (val res = workflowRepository.deleteWorkflow(workflowId)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          if (_activeWorkflow.value?.id == workflowId) {
            closeEditor()
          }
          _feedbackMessage.value = "Workflow deleted. Recordings, extractions, variables, and history preserved."
        }
      }
    }
  }

  fun exportWorkflowToUri(contentResolver: ContentResolver, uri: Uri, workflowId: String) {
    dismissMessages()
    viewModelScope.launch {
      when (val res = workflowRepository.exportJson(workflowId)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          val written = runCatching {
            contentResolver.openOutputStream(uri)?.use { out ->
              out.write(res.value.toByteArray(Charsets.UTF_8))
            } ?: error("Cannot open output stream.")
          }
          if (written.isSuccess) {
            _lastExportJson.value = res.value
            _feedbackMessage.value = "Exported workflow JSON successfully."
          } else {
            _errorMessage.value = "Failed writing export file: ${written.exceptionOrNull()?.message}"
          }
        }
      }
    }
  }

  fun importWorkflowFromUri(contentResolver: ContentResolver, uri: Uri, openAfterImport: Boolean = false) {
    dismissMessages()
    viewModelScope.launch {
      val readRes = runCatching {
        contentResolver.openInputStream(uri)?.use { stream ->
          val buffer = ByteArray(8192)
          val baos = ByteArrayOutputStream()
          var total = 0
          while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            total += read
            if (total > WorkflowLimits.MAX_JSON_IMPORT_BYTES) {
              error("Selected JSON file exceeds maximum allowed size (${WorkflowLimits.MAX_JSON_IMPORT_BYTES / 1024} KB).")
            }
            baos.write(buffer, 0, read)
          }
          baos.toString(Charsets.UTF_8.name())
        } ?: error("Cannot open selected file.")
      }
      if (readRes.isFailure) {
        _errorMessage.value = readRes.exceptionOrNull()?.message ?: "Failed to read selected workflow file."
        return@launch
      }
      importWorkflowJson(readRes.getOrThrow(), openAfterImport)
    }
  }

  fun importWorkflowJson(rawJson: String, openAfterImport: Boolean = false) {
    dismissMessages()
    viewModelScope.launch {
      val activeProfile = browserEngine.activeProfileId.value.takeIf { it.isNotBlank() }
      when (val res = workflowRepository.importWorkflowJson(rawJson, targetProfileId = activeProfile)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          _feedbackMessage.value = "Imported workflow \"${res.value.name}\"."
          if (openAfterImport) {
            loadWorkflowIntoEditor(res.value)
          }
        }
      }
    }
  }

  // -------------------- Editor Graph Operations --------------------

  fun selectNode(nodeId: String?) {
    val pending = _pendingConnection.value
    if (pending != null && nodeId != null) {
      if (nodeId == pending.sourceNodeId) {
        _pendingConnection.value = null
        return
      }
      completeConnection(nodeId)
      return
    }
    _selectedNodeId.value = nodeId
    if (nodeId != null) {
      _selectedConnectionId.value = null
    }
  }

  fun selectConnection(connectionId: String?) {
    _pendingConnection.value = null
    _selectedConnectionId.value = connectionId
    if (connectionId != null) {
      _selectedNodeId.value = null
    }
  }

  fun startPortConnection(
    sourceNodeId: String,
    sourcePortId: String,
    connectionType: WorkflowConnectionType,
  ) {
    val wf = _activeWorkflow.value ?: return
    val srcNode = wf.graph.nodes.firstOrNull { it.id == sourceNodeId } ?: return
    if (!srcNode.nodeType.canHaveOutgoing()) {
      _errorMessage.value = "${srcNode.nodeType.displayName} nodes cannot have outgoing connections."
      return
    }
    _pendingConnection.value = PendingConnectionDrag(sourceNodeId, sourcePortId, connectionType)
    _selectedConnectionId.value = null
  }

  fun cancelPortConnection() {
    _pendingConnection.value = null
  }

  fun completeConnection(destinationNodeId: String) {
    val pending = _pendingConnection.value ?: return
    val wf = _activeWorkflow.value ?: return
    _pendingConnection.value = null

    if (pending.sourceNodeId == destinationNodeId) {
      _errorMessage.value = "Self-loop connections are not permitted."
      return
    }
    val destNode = wf.graph.nodes.firstOrNull { it.id == destinationNodeId } ?: return
    if (!destNode.nodeType.canHaveIncoming()) {
      _errorMessage.value = "${destNode.nodeType.displayName} nodes cannot accept incoming connections."
      return
    }

    val cleanedConnections = wf.graph.connections.filterNot {
      it.sourceNodeId == pending.sourceNodeId && it.sourcePortId == pending.sourcePortId
    }
    val newConn = WorkflowConnection(
      id = UUID.randomUUID().toString(),
      sourceNodeId = pending.sourceNodeId,
      sourcePortId = pending.sourcePortId,
      destinationNodeId = destinationNodeId,
      destinationPortId = WorkflowPorts.PORT_IN,
      connectionType = pending.connectionType,
    )
    updateWorkingGraph(
      graph = wf.graph.copy(connections = cleanedConnections + newConn),
      reselectNodeId = destinationNodeId,
      reselectConnId = null,
    )
  }

  fun deleteConnection(connectionId: String) {
    val wf = _activeWorkflow.value ?: return
    updateWorkingGraph(
      graph = wf.graph.copy(connections = wf.graph.connections.filterNot { it.id == connectionId }),
      reselectConnId = null,
    )
  }

  fun onNodeDragDelta(nodeId: String, dxCanvas: Float, dyCanvas: Float) {
    val wf = _activeWorkflow.value ?: return
    val node = wf.graph.nodes.firstOrNull { it.id == nodeId } ?: return
    val base = _dragOffsets.value[nodeId] ?: node.position
    _dragOffsets.value = _dragOffsets.value + (
      nodeId to WorkflowNodePosition(
        x = (base.x + dxCanvas).coerceIn(-600f, 4800f),
        y = (base.y + dyCanvas).coerceIn(-600f, 4800f),
      )
      )
  }

  fun commitNodeDrag(nodeId: String) {
    val dragged = _dragOffsets.value[nodeId] ?: return
    _dragOffsets.value = _dragOffsets.value - nodeId
    val wf = _activeWorkflow.value ?: return
    val updatedNodes = wf.graph.nodes.map { node ->
      if (node.id == nodeId) node.copy(position = dragged) else node
    }
    _activeWorkflow.value = wf.copy(graph = wf.graph.copy(nodes = updatedNodes))
    _hasUnsavedChanges.value = true
  }

  fun updateCanvasViewport(scale: Float, panX: Float, panY: Float) {
    _canvasViewport.value = WorkflowCanvasViewport(
      scale = scale.coerceIn(0.45f, 1.85f),
      panX = panX.coerceIn(-4000f, 2400f),
      panY = panY.coerceIn(-4000f, 2400f),
    )
  }

  fun zoomIn() {
    val v = _canvasViewport.value
    updateCanvasViewport((v.scale + 0.15f), v.panX, v.panY)
  }

  fun zoomOut() {
    val v = _canvasViewport.value
    updateCanvasViewport((v.scale - 0.15f), v.panX, v.panY)
  }

  fun resetZoom() {
    _canvasViewport.value = WorkflowCanvasViewport(scale = 1f, panX = 40f, panY = 80f)
  }

  fun fitCanvasToNodes(viewportWidthPx: Float, viewportHeightPx: Float) {
    val wf = _activeWorkflow.value ?: return
    if (wf.graph.nodes.isEmpty() || viewportWidthPx <= 0f || viewportHeightPx <= 0f) return
    val minX = wf.graph.nodes.minOf { it.position.x }
    val minY = wf.graph.nodes.minOf { it.position.y }
    val maxX = wf.graph.nodes.maxOf { it.position.x } + 230f
    val maxY = wf.graph.nodes.maxOf { it.position.y } + 130f
    val contentW = (maxX - minX).coerceAtLeast(240f)
    val contentH = (maxY - minY).coerceAtLeast(160f)
    val scale = minOf(
      (viewportWidthPx * 0.85f) / contentW,
      (viewportHeightPx * 0.80f) / contentH,
    ).coerceIn(0.45f, 1.25f)
    val panX = (viewportWidthPx - contentW * scale) * 0.5f - minX * scale
    val panY = (viewportHeightPx - contentH * scale) * 0.5f - minY * scale
    _canvasViewport.value = WorkflowCanvasViewport(scale = scale, panX = panX, panY = panY)
  }

  fun focusNode(nodeId: String, viewportWidthPx: Float = 800f, viewportHeightPx: Float = 600f) {
    val wf = _activeWorkflow.value ?: return
    val node = wf.graph.nodes.firstOrNull { it.id == nodeId } ?: return
    _selectedNodeId.value = nodeId
    _selectedConnectionId.value = null
    val scale = _canvasViewport.value.scale.coerceAtLeast(0.85f)
    val panX = viewportWidthPx * 0.5f - (node.position.x + 110f) * scale
    val panY = viewportHeightPx * 0.45f - (node.position.y + 55f) * scale
    _canvasViewport.value = WorkflowCanvasViewport(scale = scale, panX = panX, panY = panY)
  }

  fun addNode(
    nodeType: WorkflowNodeType,
    autoConnectFromSelected: Boolean = true,
  ): WorkflowNode? {
    val wf = _activeWorkflow.value ?: return null
    if (wf.graph.nodes.size >= WorkflowLimits.MAX_NODES) {
      _errorMessage.value = "Workflow node limit (${WorkflowLimits.MAX_NODES}) reached."
      return null
    }
    if (nodeType == WorkflowNodeType.START && wf.graph.nodes.any { it.nodeType == WorkflowNodeType.START }) {
      _errorMessage.value = "A workflow can contain only one START node."
      return null
    }

    val anchor = wf.graph.nodes.firstOrNull { it.id == _selectedNodeId.value }
      ?: wf.graph.nodes.lastOrNull()
    val pos = if (anchor != null) {
      WorkflowNodePosition(
        x = (anchor.position.x + 280f).coerceAtMost(4200f),
        y = anchor.position.y + if (wf.graph.nodes.any { kotlin.math.abs(it.position.x - (anchor.position.x + 280f)) < 40f }) 140f else 0f,
      )
    } else {
      WorkflowNodePosition(120f, 160f)
    }

    val firstVar = uiState.value.availableConditionVariables.firstOrNull()
    val firstExt = uiState.value.availableExtractions.firstOrNull()
    val firstRec = uiState.value.availableRecordings.firstOrNull()
    val firstScript = uiState.value.availableScripts.firstOrNull()
    val firstRecAction = firstRec?.actions?.firstOrNull { !it.actionType.isConditionalControlFlow() }

    val config: WorkflowNodeConfig = when (nodeType) {
      WorkflowNodeType.START -> WorkflowNodeConfig.StartConfig()
      WorkflowNodeType.END -> WorkflowNodeConfig.EndConfig()
      WorkflowNodeType.ACTION -> {
        if (firstRec != null && firstRecAction != null) {
          WorkflowNodeConfig.ActionConfig(
            sourceRecordingId = firstRec.id,
            sourceActionId = firstRecAction.id,
            actionType = firstRecAction.actionType,
            description = firstRecAction.description,
            target = firstRecAction.target,
            payload = firstRecAction.payload,
          )
        } else {
          WorkflowNodeConfig.ActionConfig(
            actionType = RecordedActionType.CLICK,
            description = "Click element",
            target = RecordedTargetMetadata(
              primarySelector = SerializedSelector(SelectorType.CSS.name, "button"),
              tagName = "button",
            ),
            payload = RecordedActionPayload(),
          )
        }
      }
      WorkflowNodeType.CONDITION -> WorkflowNodeConfig.ConditionConfig(
        conditionDefinition = ConditionDefinition(
          root = ConditionNode.Group(
            operator = LogicalOperator.AND,
            children = listOf(
              if (firstVar != null) {
                val varType = firstVar.valueType
                val defaultOp = when (varType) {
                  ConditionValueType.BOOLEAN -> ConditionOperator.IS_TRUE
                  ConditionValueType.NUMBER -> ConditionOperator.GREATER_THAN
                  else -> ConditionOperator.IS_NOT_EMPTY
                }
                ConditionNode.Comparison(
                  left = ConditionOperand(
                    operandType = ConditionOperandType.VARIABLE_REFERENCE,
                    variablePath = firstVar.name,
                    expectedValueType = varType,
                  ),
                  operator = defaultOp,
                  right = if (defaultOp.requiresRightOperand) {
                    ConditionOperand(
                      operandType = ConditionOperandType.LITERAL_NUMBER,
                      literalValue = "0",
                      expectedValueType = ConditionValueType.NUMBER,
                    )
                  } else {
                    null
                  },
                )
              } else {
                ConditionNode.Comparison(
                  left = ConditionOperand(
                    operandType = ConditionOperandType.INTERNET_CONNECTION,
                    expectedValueType = ConditionValueType.BOOLEAN,
                  ),
                  operator = ConditionOperator.IS_TRUE,
                  right = null,
                )
              }
            ),
          ),
          errorPolicy = ConditionErrorPolicy.FAIL_EXECUTION,
        ),
        label = "Check condition",
      )
      WorkflowNodeType.EXTRACTION -> WorkflowNodeConfig.ExtractionConfig(
        extractionDefinitionId = firstExt?.id.orEmpty(),
        extractionDefinitionName = firstExt?.name.orEmpty(),
        outputVariableName = firstExt?.outputVariableName.orEmpty().ifBlank { "extracted_data" },
      )
      WorkflowNodeType.VARIABLE -> WorkflowNodeConfig.VariableConfig(
        operation = WorkflowVariableOperationType.SET,
        variableName = "step_flag",
        valueExpression = "ready",
        dataType = VariableDataType.STRING,
      )
      WorkflowNodeType.SCRIPT -> WorkflowNodeConfig.ScriptConfig(
        scriptId = firstScript?.id.orEmpty(),
        scriptName = firstScript?.name.orEmpty(),
        boundRevision = firstScript?.revision ?: 1,
        boundFingerprint = firstScript?.sourceFingerprint.orEmpty(),
        inputVariables = firstScript?.inputParameters.orEmpty(),
        outputMappings = firstScript?.outputMappings.orEmpty(),
        failurePolicy = ScriptFailurePolicy.FAIL_EXECUTION,
      )
      WorkflowNodeType.NOTE -> WorkflowNodeConfig.NoteConfig(
        text = "Documentation note (ignored during execution)"
      )
    }

    val newNode = WorkflowNode(
      id = UUID.randomUUID().toString(),
      nodeType = nodeType,
      displayName = when (nodeType) {
        WorkflowNodeType.ACTION -> (config as WorkflowNodeConfig.ActionConfig).description.ifBlank { "Action" }
        WorkflowNodeType.CONDITION -> "Branch Condition"
        WorkflowNodeType.EXTRACTION -> firstExt?.name?.ifBlank { "Extract Data" } ?: "Extract Data"
        WorkflowNodeType.VARIABLE -> "Set Variable"
        WorkflowNodeType.SCRIPT -> firstScript?.name?.ifBlank { "Run Script" } ?: "Run Script"
        WorkflowNodeType.END -> "End"
        WorkflowNodeType.NOTE -> "Note"
        WorkflowNodeType.START -> "Start"
      },
      position = pos,
      config = config,
      linkedRecordingId = (config as? WorkflowNodeConfig.ActionConfig)?.sourceRecordingId,
      linkedActionId = (config as? WorkflowNodeConfig.ActionConfig)?.sourceActionId,
      linkedExtractionDefinitionId = (config as? WorkflowNodeConfig.ExtractionConfig)?.extractionDefinitionId?.takeIf { it.isNotBlank() },
      linkedScriptId = (config as? WorkflowNodeConfig.ScriptConfig)?.scriptId?.takeIf { it.isNotBlank() },
      orderHint = wf.graph.nodes.size,
    )

    var newConnections = wf.graph.connections
    if (autoConnectFromSelected && nodeType.canHaveIncoming() && anchor != null && anchor.nodeType.canHaveOutgoing()) {
      val existingOut = wf.graph.connections.filter { it.sourceNodeId == anchor.id }
      val autoEdge = when (anchor.nodeType) {
        WorkflowNodeType.CONDITION -> {
          val hasTrue = existingOut.any { it.connectionType == WorkflowConnectionType.CONDITION_TRUE }
          val hasFalse = existingOut.any { it.connectionType == WorkflowConnectionType.CONDITION_FALSE }
          when {
            !hasTrue -> WorkflowConnection(
              id = UUID.randomUUID().toString(),
              sourceNodeId = anchor.id,
              sourcePortId = WorkflowPorts.PORT_TRUE,
              destinationNodeId = newNode.id,
              destinationPortId = WorkflowPorts.PORT_IN,
              connectionType = WorkflowConnectionType.CONDITION_TRUE,
            )
            !hasFalse -> WorkflowConnection(
              id = UUID.randomUUID().toString(),
              sourceNodeId = anchor.id,
              sourcePortId = WorkflowPorts.PORT_FALSE,
              destinationNodeId = newNode.id,
              destinationPortId = WorkflowPorts.PORT_IN,
              connectionType = WorkflowConnectionType.CONDITION_FALSE,
            )
            else -> null
          }
        }
        else -> if (existingOut.isEmpty()) {
          WorkflowConnection(
            id = UUID.randomUUID().toString(),
            sourceNodeId = anchor.id,
            sourcePortId = WorkflowPorts.PORT_OUT,
            destinationNodeId = newNode.id,
            destinationPortId = WorkflowPorts.PORT_IN,
            connectionType = WorkflowConnectionType.SEQUENCE,
          )
        } else null
      }
      if (autoEdge != null) {
        newConnections = newConnections + autoEdge
      }
    }

    updateWorkingGraph(
      graph = wf.graph.copy(nodes = wf.graph.nodes + newNode, connections = newConnections),
      reselectNodeId = newNode.id,
      reselectConnId = null,
    )
    return newNode
  }

  fun updateNode(
    nodeId: String,
    displayName: String,
    notes: String,
    enabled: Boolean,
    config: WorkflowNodeConfig,
    linkedRecordingId: String? = null,
    linkedActionId: String? = null,
    linkedExtractionDefinitionId: String? = null,
    linkedScriptId: String? = null,
    newNodeType: WorkflowNodeType? = null,
  ) {
    val wf = _activeWorkflow.value ?: return
    val existing = wf.graph.nodes.firstOrNull { it.id == nodeId } ?: return
    val resolvedType = if (
      newNodeType != null &&
      existing.nodeType != WorkflowNodeType.START &&
      newNodeType != WorkflowNodeType.START
    ) {
      newNodeType
    } else {
      existing.nodeType
    }

    val updatedNodes = wf.graph.nodes.map { node ->
      if (node.id == nodeId) {
        node.copy(
          nodeType = resolvedType,
          displayName = displayName.trim().ifBlank { resolvedType.displayName }.take(WorkflowLimits.MAX_NAME_LENGTH),
          notes = notes.take(WorkflowLimits.MAX_NOTE_LENGTH),
          enabled = if (resolvedType.supportsDisable()) enabled else true,
          config = config,
          linkedRecordingId = if (resolvedType == WorkflowNodeType.ACTION) linkedRecordingId else null,
          linkedActionId = if (resolvedType == WorkflowNodeType.ACTION) linkedActionId else null,
          linkedExtractionDefinitionId = if (resolvedType == WorkflowNodeType.EXTRACTION) linkedExtractionDefinitionId else null,
          linkedScriptId = if (resolvedType == WorkflowNodeType.SCRIPT) linkedScriptId else null,
        )
      } else node
    }

    val updatedConnections = if (resolvedType != existing.nodeType) {
      rewireConnectionsForNodeTypeChange(
        connections = wf.graph.connections,
        nodeId = nodeId,
        oldType = existing.nodeType,
        newType = resolvedType,
      )
    } else {
      wf.graph.connections
    }

    updateWorkingGraph(
      wf.graph.copy(
        nodes = updatedNodes,
        connections = updatedConnections,
      )
    )
  }

  fun updateNodeCondition(
    nodeId: String,
    condition: ConditionDefinition?,
  ) {
    val wf = _activeWorkflow.value ?: return
    val node = wf.graph.nodes.firstOrNull { it.id == nodeId } ?: return
    val formatted = condition?.let {
      it.copy(summary = com.uab.conditions.ConditionExpressionParser.formatSummary(it.root))
    }
    val updatedConfig: WorkflowNodeConfig = when (val cfg = node.config) {
      is WorkflowNodeConfig.ConditionConfig -> {
        if (formatted == null) return
        cfg.copy(conditionDefinition = formatted)
      }
      is WorkflowNodeConfig.ActionConfig -> {
        val condJson = formatted?.let { com.uab.conditions.ConditionExpressionParser.serializeDefinition(it) }
        cfg.copy(
          runCondition = formatted,
          payload = cfg.payload.copy(
            conditionExpressionJson = condJson,
            conditionSummary = formatted?.summary,
            conditionErrorPolicy = formatted?.errorPolicy?.name,
          ),
        )
      }
      is WorkflowNodeConfig.ExtractionConfig -> cfg.copy(runCondition = formatted)
      is WorkflowNodeConfig.VariableConfig -> cfg.copy(runCondition = formatted)
      is WorkflowNodeConfig.ScriptConfig -> cfg.copy(runCondition = formatted)
      else -> return
    }
    val updatedNodes = wf.graph.nodes.map {
      if (it.id == nodeId) it.copy(config = updatedConfig) else it
    }
    updateWorkingGraph(wf.graph.copy(nodes = updatedNodes))
  }

  private fun rewireConnectionsForNodeTypeChange(
    connections: List<WorkflowConnection>,
    nodeId: String,
    oldType: WorkflowNodeType,
    newType: WorkflowNodeType,
  ): List<WorkflowConnection> {
    // Drop all connections for NOTE (documentation-only)
    if (newType == WorkflowNodeType.NOTE) {
      return connections.filterNot { it.sourceNodeId == nodeId || it.destinationNodeId == nodeId }
    }
    // Drop outgoing connections for END
    if (newType == WorkflowNodeType.END) {
      return connections.filterNot { it.sourceNodeId == nodeId }
    }
    val incomingAndOther = connections.filterNot { it.sourceNodeId == nodeId }
    val outgoing = connections.filter { it.sourceNodeId == nodeId }

    return when {
      // CONDITION -> single-output node: preserve primary outgoing edge as SEQUENCE
      oldType == WorkflowNodeType.CONDITION && newType != WorkflowNodeType.CONDITION -> {
        val primary = outgoing.firstOrNull { it.connectionType == WorkflowConnectionType.CONDITION_TRUE }
          ?: outgoing.firstOrNull()
        if (primary != null) {
          incomingAndOther + primary.copy(
            sourcePortId = WorkflowPorts.PORT_OUT,
            connectionType = WorkflowConnectionType.SEQUENCE,
          )
        } else {
          incomingAndOther
        }
      }
      // Single-output node -> CONDITION: preserve existing outgoing edge as TRUE branch
      oldType != WorkflowNodeType.CONDITION && newType == WorkflowNodeType.CONDITION -> {
        val firstOut = outgoing.firstOrNull()
        if (firstOut != null) {
          incomingAndOther + firstOut.copy(
            sourcePortId = WorkflowPorts.PORT_TRUE,
            connectionType = WorkflowConnectionType.CONDITION_TRUE,
          )
        } else {
          incomingAndOther
        }
      }
      else -> connections
    }
  }

  fun toggleNodeEnabled(nodeId: String) {
    val wf = _activeWorkflow.value ?: return
    val node = wf.graph.nodes.firstOrNull { it.id == nodeId } ?: return
    if (!node.nodeType.supportsDisable()) {
      _errorMessage.value = "${node.nodeType.displayName} nodes cannot be disabled."
      return
    }
    val updatedNodes = wf.graph.nodes.map {
      if (it.id == nodeId) it.copy(enabled = !it.enabled) else it
    }
    updateWorkingGraph(wf.graph.copy(nodes = updatedNodes))
  }

  fun duplicateNode(nodeId: String) {
    val wf = _activeWorkflow.value ?: return
    val source = wf.graph.nodes.firstOrNull { it.id == nodeId } ?: return
    if (source.nodeType == WorkflowNodeType.START) {
      _errorMessage.value = "START node cannot be duplicated."
      return
    }
    if (wf.graph.nodes.size >= WorkflowLimits.MAX_NODES) {
      _errorMessage.value = "Workflow node limit reached."
      return
    }
    val clone = source.copy(
      id = UUID.randomUUID().toString(),
      displayName = "${source.displayName} (Copy)".take(WorkflowLimits.MAX_NAME_LENGTH),
      position = WorkflowNodePosition(source.position.x + 60f, source.position.y + 110f),
      orderHint = wf.graph.nodes.size,
    )
    updateWorkingGraph(
      graph = wf.graph.copy(nodes = wf.graph.nodes + clone),
      reselectNodeId = clone.id,
      reselectConnId = null,
    )
  }

  fun deleteNode(nodeId: String) {
    val wf = _activeWorkflow.value ?: return
    val target = wf.graph.nodes.firstOrNull { it.id == nodeId } ?: return
    if (target.nodeType == WorkflowNodeType.START) {
      _errorMessage.value = "Cannot delete the START node."
      return
    }
    val remainingNodes = wf.graph.nodes.filterNot { it.id == nodeId }
    val remainingConns = wf.graph.connections.filterNot {
      it.sourceNodeId == nodeId || it.destinationNodeId == nodeId
    }
    updateWorkingGraph(
      graph = wf.graph.copy(nodes = remainingNodes, connections = remainingConns),
      reselectNodeId = if (_selectedNodeId.value == nodeId) null else _selectedNodeId.value,
      reselectConnId = null,
    )
  }

  private fun updateWorkingGraph(
    graph: WorkflowGraph,
    reselectNodeId: String? = _selectedNodeId.value,
    reselectConnId: String? = _selectedConnectionId.value,
  ) {
    val current = _activeWorkflow.value ?: return
    val startId = graph.nodes.firstOrNull { it.nodeType == WorkflowNodeType.START }?.id
    val endIds = graph.nodes.filter { it.nodeType == WorkflowNodeType.END }.map { it.id }
    val updated = current.copy(
      graph = graph,
      startNodeId = startId,
      endNodeIds = endIds,
      updatedAtMillis = System.currentTimeMillis(),
    )
    _activeWorkflow.value = updated
    _hasUnsavedChanges.value = true
    _selectedNodeId.value = reselectNodeId
    _selectedConnectionId.value = reselectConnId
    scheduleRecompile(updated, debounceMillis = 120L)
  }

  fun validateNow() {
    val wf = _activeWorkflow.value ?: return
    viewModelScope.launch {
      _isCompiling.value = true
      val res = workflowRepository.compileWorkflow(wf, persistCompilationState = false)
      applyCompileResult(res)
    }
  }

  fun saveActiveWorkflow(onSaved: (() -> Unit)? = null) {
    dismissMessages()
    val wf = _activeWorkflow.value ?: return
    viewModelScope.launch {
      when (val res = workflowRepository.saveWorkflowDraft(wf, recordRevision = true)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          _activeWorkflow.value = res.value
          _hasUnsavedChanges.value = false
          _revisions.value = workflowRepository.getRevisions(res.value.id)
          scheduleRecompile(res.value, debounceMillis = 0L)
          _feedbackMessage.value = "Saved \"${res.value.name}\" (rev ${res.value.revision})."
          onSaved?.invoke()
        }
      }
    }
  }

  fun prepareRunActiveWorkflow() {
    dismissMessages()
    val wf = _activeWorkflow.value ?: return
    viewModelScope.launch {
      val readyWorkflow = if (_hasUnsavedChanges.value) {
        when (val saved = workflowRepository.saveWorkflowDraft(wf, recordRevision = true, snapshotSummary = "Saved before execution")) {
          is AppResult.Failure -> {
            _errorMessage.value = saved.error.message
            return@launch
          }
          is AppResult.Success -> {
            _activeWorkflow.value = saved.value
            _hasUnsavedChanges.value = false
            _revisions.value = workflowRepository.getRevisions(saved.value.id)
            saved.value
          }
        }
      } else wf

      prepareRunWorkflowById(readyWorkflow.id, readyWorkflow.revision)
    }
  }

  fun prepareRunFromNode(nodeId: String) {
    dismissMessages()
    val wf = _activeWorkflow.value ?: return
    viewModelScope.launch {
      val readyWorkflow = if (_hasUnsavedChanges.value) {
        when (val saved = workflowRepository.saveWorkflowDraft(wf, recordRevision = true, snapshotSummary = "Saved before run from step")) {
          is AppResult.Failure -> {
            _errorMessage.value = saved.error.message
            return@launch
          }
          is AppResult.Success -> {
            _activeWorkflow.value = saved.value
            _hasUnsavedChanges.value = false
            _revisions.value = workflowRepository.getRevisions(saved.value.id)
            saved.value
          }
        }
      } else wf

      prepareRunWorkflowById(readyWorkflow.id, readyWorkflow.revision, startFromNodeId = nodeId)
    }
  }

  fun prepareRunWorkflowById(
    workflowId: String,
    expectedRevision: Int? = null,
    startFromNodeId: String? = null,
  ) {
    dismissMessages()
    viewModelScope.launch {
      val profileId = browserEngine.activeProfileId.value
      val tabId = browserEngine.activeTab.value?.id
      when (
        val prep = workflowExecutionAdapter.prepareWorkflowExecution(
          workflowId = workflowId,
          expectedRevision = expectedRevision,
          activeProfileId = profileId,
          activeTabId = tabId,
          startFromNodeId = startFromNodeId,
        )
      ) {
        is AppResult.Failure -> _errorMessage.value = prep.error.message
        is AppResult.Success -> _preRunPreparation.value = prep.value
      }
    }
  }

  fun dismissPreRunPreparation() {
    _preRunPreparation.value = null
  }

  fun confirmAndStartPreparedWorkflow(
    config: AutomationExecutionConfig = AutomationExecutionConfig(),
    onStartedNavigateToBrowser: (() -> Unit)? = null,
  ) {
    val prep = _preRunPreparation.value ?: return
    val profileId = browserEngine.activeProfileId.value
    val tabId = browserEngine.activeTab.value?.id
    if (tabId.isNullOrBlank()) {
      _errorMessage.value = "No active browser tab available."
      return
    }
    _preRunPreparation.value = null
    dismissMessages()
    viewModelScope.launch {
      val smartEnabled = settingsRepository?.getSettingsForProfile(profileId)?.smartElementRecognition
        ?: config.smartRecognition.enabled
      val effectiveConfig = config.copy(
        smartRecognition = config.smartRecognition.copy(enabled = smartEnabled),
      )
      when (
        val res = workflowExecutionAdapter.startPreparedWorkflow(
          preparation = prep,
          activeProfileId = profileId,
          activeTabId = tabId,
          config = effectiveConfig,
        )
      ) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          activeExecutionTrackingRef = prep.reference
          val fromSuffix = if (prep.startActionIndex > 0) " from step #${prep.startActionIndex + 1}" else ""
          _feedbackMessage.value = "Started workflow \"${prep.workflow.name}\" (rev ${prep.workflow.revision})$fromSuffix."
          onStartedNavigateToBrowser?.invoke()
        }
      }
    }
  }

  fun resumeActiveWorkflowFromCheckpoint(
    config: AutomationExecutionConfig = AutomationExecutionConfig(),
    onStartedNavigateToBrowser: (() -> Unit)? = null,
  ) {
    val wf = _activeWorkflow.value ?: return
    val profileId = browserEngine.activeProfileId.value
    val tabId = browserEngine.activeTab.value?.id
    if (tabId.isNullOrBlank()) {
      _errorMessage.value = "No active browser tab available for checkpoint recovery."
      return
    }
    val chk = workflowExecutionAdapter.getLatestCheckpoint(wf.id, profileId, tabId)
    if (chk == null) {
      _errorMessage.value = "No in-session checkpoint available for this workflow and tab."
      return
    }
    dismissMessages()
    viewModelScope.launch {
      val smartEnabled = settingsRepository?.getSettingsForProfile(profileId)?.smartElementRecognition
        ?: config.smartRecognition.enabled
      val effectiveConfig = config.copy(
        smartRecognition = config.smartRecognition.copy(enabled = smartEnabled),
      )
      when (
        val res = workflowExecutionAdapter.resumeWorkflowFromCheckpoint(
          checkpointId = chk.checkpointId,
          workflowId = wf.id,
          activeProfileId = profileId,
          activeTabId = tabId,
          config = effectiveConfig,
        )
      ) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          _feedbackMessage.value = "Resumed \"${wf.name}\" from checkpoint at step #${chk.nextActionIndex + 1}/${chk.totalActions}."
          onStartedNavigateToBrowser?.invoke()
        }
      }
    }
  }

  fun discardActiveCheckpoint() {
    val wf = _activeWorkflow.value ?: return
    val profileId = browserEngine.activeProfileId.value
    automationCoordinator.checkpointManager.clearForWorkflow(wf.id, profileId)
    _feedbackMessage.value = "Discarded in-session checkpoint for \"${wf.name}\"."
  }

  private fun scheduleRecompile(workflow: WorkflowDefinition, debounceMillis: Long) {
    compileJob?.cancel()
    compileJob = viewModelScope.launch {
      _isCompiling.value = true
      if (debounceMillis > 0L) delay(debounceMillis)
      val res = WorkflowCompiler.compile(workflow, referenceLookup)
      applyCompileResult(res)
    }
  }

  private fun applyCompileResult(res: WorkflowCompilationResult) {
    _isCompiling.value = false
    when (res) {
      is WorkflowCompilationResult.Success -> {
        _compiledPlan.value = res.plan
        _compilationErrors.value = emptyList()
        _validationResult.value = WorkflowValidationResult(res.plan.warnings)
      }
      is WorkflowCompilationResult.Failure -> {
        _compiledPlan.value = null
        _compilationErrors.value = res.errors
        _validationResult.value = res.validationResult
      }
    }
  }

  private fun VariableDataType.toConditionValueType(): ConditionValueType = when (this) {
    VariableDataType.STRING -> ConditionValueType.STRING
    VariableDataType.NUMBER -> ConditionValueType.NUMBER
    VariableDataType.BOOLEAN -> ConditionValueType.BOOLEAN
    VariableDataType.OBJECT -> ConditionValueType.OBJECT
    VariableDataType.ARRAY -> ConditionValueType.ARRAY
    VariableDataType.NULL -> ConditionValueType.NULL
  }

  class Factory(
    private val workflowRepository: WorkflowRepository,
    private val workflowExecutionAdapter: WorkflowExecutionAdapter,
    private val recordingRepository: RecordedActionRepository,
    private val extractionRepository: ExtractionRepository,
    private val variableManager: VariableManager,
    private val automationCoordinator: AutomationExecutionCoordinator,
    private val browserEngine: BrowserEngine,
    private val profileManager: ProfileManager,
    private val referenceLookup: WorkflowReferenceLookup? = null,
    private val scriptRepository: ScriptRepository? = null,
    private val settingsRepository: SettingsRepository? = null,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return WorkflowViewModel(
        workflowRepository = workflowRepository,
        workflowExecutionAdapter = workflowExecutionAdapter,
        recordingRepository = recordingRepository,
        extractionRepository = extractionRepository,
        variableManager = variableManager,
        automationCoordinator = automationCoordinator,
        browserEngine = browserEngine,
        profileManager = profileManager,
        referenceLookup = referenceLookup,
        scriptRepository = scriptRepository,
        settingsRepository = settingsRepository,
      ) as T
    }
  }
}
