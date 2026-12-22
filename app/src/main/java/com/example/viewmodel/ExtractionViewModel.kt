package com.example.viewmodel

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.uab.automation.AutomationExecutionCoordinator
import com.uab.browser.BrowserEngine
import com.uab.core.AppResult
import com.uab.core.UrlNormalizer
import com.uab.extraction.CollectionExtractionConfig
import com.uab.extraction.ExtractionCoordinator
import com.uab.extraction.ExtractionCsvExporter
import com.uab.extraction.ExtractionDataType
import com.uab.extraction.ExtractionDefinition
import com.uab.extraction.ExtractionExecutionConfig
import com.uab.extraction.ExtractionFailurePolicy
import com.uab.extraction.ExtractionFieldDefinition
import com.uab.extraction.ExtractionJsonExporter
import com.uab.extraction.ExtractionMethod
import com.uab.extraction.ExtractionRepository
import com.uab.extraction.ExtractionRunResult
import com.uab.extraction.ExtractionSessionState
import com.uab.extraction.FieldPreviewResult
import com.uab.extraction.TextNormalizationRules
import com.uab.extraction.UabVariable
import com.uab.extraction.VariableDataType
import com.uab.extraction.VariableManager
import com.uab.extraction.VariableResult
import com.uab.extraction.VariableScope
import com.uab.profiles.ProfileManager
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.SerializedSelector
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

enum class ExtractionScreenTab(val label: String) {
  DEFINITIONS("Definitions"),
  HISTORY("Results"),
  VARIABLES("Variables"),
}

data class ExtractionUiState(
  val activeProfileId: String = "",
  val activeProfileName: String = "Default",
  val activeTabId: String = "",
  val activePageUrl: String = "",
  val isOnWebPage: Boolean = false,
  val selectedTab: ExtractionScreenTab = ExtractionScreenTab.DEFINITIONS,
  val showAllProfiles: Boolean = true,
  val searchQuery: String = "",
  val definitions: List<ExtractionDefinition> = emptyList(),
  val recentRuns: List<ExtractionRunResult> = emptyList(),
  val userVariables: List<UabVariable> = emptyList(),
  val activeExecutionVariables: List<UabVariable> = emptyList(),
  val activeExecutionId: String? = null,
  val sessionState: ExtractionSessionState = ExtractionSessionState(),
  val editingDefinition: ExtractionDefinition? = null,
  val inspectedRun: ExtractionRunResult? = null,
  val liveFieldPreview: FieldPreviewResult? = null,
  val feedbackMessage: String? = null,
  val errorMessage: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class ExtractionViewModel(
  private val extractionCoordinator: ExtractionCoordinator,
  private val extractionRepository: ExtractionRepository,
  private val variableManager: VariableManager,
  private val automationCoordinator: AutomationExecutionCoordinator,
  private val browserEngine: BrowserEngine,
  private val profileManager: ProfileManager,
) : ViewModel() {

  private val _selectedTab = MutableStateFlow(ExtractionScreenTab.DEFINITIONS)
  private val _showAllProfiles = MutableStateFlow(true)
  private val _searchQuery = MutableStateFlow("")
  private val _editingDefinition = MutableStateFlow<ExtractionDefinition?>(null)
  private val _inspectedRun = MutableStateFlow<ExtractionRunResult?>(null)
  private val _liveFieldPreview = MutableStateFlow<FieldPreviewResult?>(null)
  private val _feedbackMessage = MutableStateFlow<String?>(null)
  private val _errorMessage = MutableStateFlow<String?>(null)

  private val definitionsFlow = combine(
    browserEngine.activeProfileId,
    _showAllProfiles,
  ) { profileId, showAll ->
    if (showAll || profileId.isBlank()) null else profileId
  }.flatMapLatest { filterProfile ->
    extractionRepository.observeDefinitions(filterProfile)
  }

  private val runsFlow = combine(
    browserEngine.activeProfileId,
    _showAllProfiles,
  ) { profileId, showAll ->
    if (showAll || profileId.isBlank()) null else profileId
  }.flatMapLatest { filterProfile ->
    extractionRepository.observeRecentRuns(filterProfile, limit = 100)
  }

  private val activeExecVarsFlow = automationCoordinator.executionState.flatMapLatest { execState ->
    val execId = execState.executionId
    if (execId.isNullOrBlank()) flowOf(emptyList())
    else variableManager.observeExecutionVariables(execId)
  }

  private data class BrowserSlice(
    val activeProfileId: String,
    val activeProfileName: String,
    val activeTabId: String,
    val activePageUrl: String,
    val isOnWebPage: Boolean,
  )

  private val browserSliceFlow = combine(
    browserEngine.activeTab,
    profileManager.activeProfile,
  ) { activeTab, activeProfile ->
    BrowserSlice(
      activeProfileId = activeProfile?.id ?: browserEngine.activeProfileId.value,
      activeProfileName = activeProfile?.profileName ?: "Default",
      activeTabId = activeTab?.id.orEmpty(),
      activePageUrl = activeTab?.url.orEmpty(),
      isOnWebPage = activeTab != null && !activeTab.isHomePage && activeTab.error == null,
    )
  }

  private data class DataSlice(
    val definitions: List<ExtractionDefinition>,
    val runs: List<ExtractionRunResult>,
    val userVars: List<UabVariable>,
    val execVars: List<UabVariable>,
    val execId: String?,
  )

  private val dataSliceFlow = combine(
    definitionsFlow,
    runsFlow,
    variableManager.observeAllUserDefinedVariables(),
    activeExecVarsFlow,
    automationCoordinator.executionState,
  ) { defs, runs, userVars, execVars, execState ->
    DataSlice(
      definitions = defs,
      runs = runs,
      userVars = userVars,
      execVars = execVars,
      execId = execState.executionId,
    )
  }

  private data class UiControlSlice(
    val selectedTab: ExtractionScreenTab,
    val showAllProfiles: Boolean,
    val searchQuery: String,
    val editingDef: ExtractionDefinition?,
    val inspectedRun: ExtractionRunResult?,
    val livePreview: FieldPreviewResult?,
    val session: ExtractionSessionState,
    val feedback: String?,
    val error: String?,
  )

  private val uiControlSliceFlow = combine(
    _selectedTab,
    _showAllProfiles,
    _searchQuery,
    _editingDefinition,
    _inspectedRun,
    _liveFieldPreview,
    extractionCoordinator.sessionState,
    _feedbackMessage,
    _errorMessage,
  ) { flows ->
    UiControlSlice(
      selectedTab = flows[0] as ExtractionScreenTab,
      showAllProfiles = flows[1] as Boolean,
      searchQuery = flows[2] as String,
      editingDef = flows[3] as ExtractionDefinition?,
      inspectedRun = flows[4] as ExtractionRunResult?,
      livePreview = flows[5] as FieldPreviewResult?,
      session = flows[6] as ExtractionSessionState,
      feedback = flows[7] as String?,
      error = flows[8] as String?,
    )
  }

  val uiState: StateFlow<ExtractionUiState> = combine(
    browserSliceFlow,
    dataSliceFlow,
    uiControlSliceFlow,
  ) { browser, data, ctrl ->
    val query = ctrl.searchQuery.trim().lowercase()
    val filteredDefs = if (query.isBlank()) {
      data.definitions
    } else {
      data.definitions.filter { def ->
        def.name.lowercase().contains(query) ||
          def.description.lowercase().contains(query) ||
          def.targetDomain.lowercase().contains(query) ||
          def.outputVariableName.lowercase().contains(query) ||
          def.fields.any { it.fieldName.lowercase().contains(query) }
      }
    }
    val filteredUserVars = if (query.isBlank()) {
      data.userVars
    } else {
      data.userVars.filter {
        it.name.lowercase().contains(query) || it.description.lowercase().contains(query)
      }
    }
    ExtractionUiState(
      activeProfileId = browser.activeProfileId,
      activeProfileName = browser.activeProfileName,
      activeTabId = browser.activeTabId,
      activePageUrl = browser.activePageUrl,
      isOnWebPage = browser.isOnWebPage,
      selectedTab = ctrl.selectedTab,
      showAllProfiles = ctrl.showAllProfiles,
      searchQuery = ctrl.searchQuery,
      definitions = filteredDefs,
      recentRuns = data.runs,
      userVariables = filteredUserVars,
      activeExecutionVariables = data.execVars,
      activeExecutionId = data.execId,
      sessionState = ctrl.session,
      editingDefinition = ctrl.editingDef,
      inspectedRun = ctrl.inspectedRun,
      liveFieldPreview = ctrl.livePreview,
      feedbackMessage = ctrl.feedback ?: ctrl.session.statusMessage,
      errorMessage = ctrl.error ?: ctrl.session.errorMessage,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5_000L),
    initialValue = ExtractionUiState(),
  )

  fun setSelectedTab(tab: ExtractionScreenTab) {
    _selectedTab.value = tab
  }

  fun setShowAllProfiles(showAll: Boolean) {
    _showAllProfiles.value = showAll
  }

  fun setSearchQuery(query: String) {
    _searchQuery.value = query
  }

  fun openNewDefinitionDialog() {
    clearMessages()
    _liveFieldPreview.value = null
    val state = uiState.value
    val host = UrlNormalizer.extractHost(state.activePageUrl)
    _editingDefinition.value = ExtractionDefinition(
      id = UUID.randomUUID().toString(),
      name = "",
      profileId = state.activeProfileId.takeIf { it.isNotBlank() },
      targetDomain = host,
      outputVariableName = "extracted_data",
      fields = listOf(
        ExtractionFieldDefinition(
          id = UUID.randomUUID().toString(),
          fieldName = "title",
          label = "Title",
          dataType = ExtractionDataType.STRING,
          extractionMethod = ExtractionMethod.TEXT_CONTENT,
          targetSelector = SerializedSelector(type = "CSS", value = "h1"),
          isRequired = true,
        )
      ),
    )
  }

  fun openEditDefinitionDialog(definition: ExtractionDefinition) {
    clearMessages()
    _liveFieldPreview.value = null
    _editingDefinition.value = definition
  }

  fun closeDefinitionEditor() {
    _editingDefinition.value = null
    _liveFieldPreview.value = null
  }

  /**
   * Called from Browser -> Select Element -> "Extract Field".
   * Pre-fills an ExtractionDefinition from the selected element and runs a live field preview immediately.
   */
  fun prepareFromVisualSelection(target: RecordedTargetMetadata, pageUrl: String) {
    clearMessages()
    _selectedTab.value = ExtractionScreenTab.DEFINITIONS
    val state = uiState.value
    val host = UrlNormalizer.extractHost(pageUrl).ifBlank { UrlNormalizer.extractHost(state.activePageUrl) }
    val safeSlug = deriveSafeFieldName(target)
    val guessedMethod = when (target.tagName.lowercase()) {
      "a" -> ExtractionMethod.LINK_HREF
      "img" -> ExtractionMethod.IMAGE_SRC
      "input", "textarea", "select" -> ExtractionMethod.INPUT_VALUE
      else -> ExtractionMethod.TEXT_CONTENT
    }
    val guessedType = when (guessedMethod) {
      ExtractionMethod.LINK_HREF, ExtractionMethod.IMAGE_SRC -> ExtractionDataType.URL
      else -> ExtractionDataType.STRING
    }
    val initialField = ExtractionFieldDefinition(
      id = UUID.randomUUID().toString(),
      fieldName = safeSlug,
      label = target.preferredDisplayLabel(),
      dataType = guessedType,
      extractionMethod = guessedMethod,
      targetSelector = target.primarySelector,
      alternativeSelectors = target.alternativeSelectors,
      isRequired = true,
      normalizationRules = TextNormalizationRules(trim = true, collapseWhitespace = true),
    )
    _editingDefinition.value = ExtractionDefinition(
      id = UUID.randomUUID().toString(),
      name = "Extract ${target.preferredDisplayLabel()}".take(60),
      description = "Created via Visual Selection on ${host.ifBlank { "webpage" }}",
      profileId = state.activeProfileId.takeIf { it.isNotBlank() },
      targetDomain = host,
      outputVariableName = safeSlug,
      fields = listOf(initialField),
      failurePolicy = ExtractionFailurePolicy.FAIL_EXECUTION,
    )
    previewField(initialField)
  }

  fun saveDefinition(definition: ExtractionDefinition) {
    clearMessages()
    viewModelScope.launch {
      when (val res = extractionRepository.saveDefinition(definition)) {
        is AppResult.Success -> {
          _editingDefinition.value = null
          _liveFieldPreview.value = null
          _feedbackMessage.value = "Saved extraction definition \"${res.value.name}\"."
        }
        is AppResult.Failure -> {
          _errorMessage.value = res.error.message
        }
      }
    }
  }

  fun deleteDefinition(definitionId: String) {
    clearMessages()
    viewModelScope.launch {
      extractionRepository.deleteDefinition(definitionId)
      _feedbackMessage.value = "Deleted extraction definition."
    }
  }

  fun previewField(field: ExtractionFieldDefinition) {
    clearMessages()
    val state = uiState.value
    if (state.activeProfileId.isBlank() || state.activeTabId.isBlank() || !state.isOnWebPage) {
      _errorMessage.value = "Open a webpage in Browser first to preview field selectors live."
      return
    }
    viewModelScope.launch {
      val preview = extractionCoordinator.previewFieldOnCurrentPage(
        field = field,
        profileId = state.activeProfileId,
        tabId = state.activeTabId,
      )
      _liveFieldPreview.value = preview
    }
  }

  fun runExtraction(definition: ExtractionDefinition) {
    clearMessages()
    val state = uiState.value
    if (state.activeProfileId.isBlank() || state.activeTabId.isBlank() || !state.isOnWebPage) {
      _errorMessage.value = "Open a webpage in Browser before running data extraction."
      return
    }
    viewModelScope.launch {
      val result = extractionCoordinator.runManualExtraction(
        definition = definition,
        profileId = state.activeProfileId,
        tabId = state.activeTabId,
        config = ExtractionExecutionConfig(
          maxRecordsCap = definition.collectionConfig?.maxRecords
            ?: CollectionExtractionConfig.DEFAULT_MAX_RECORDS,
        ),
      )
      _inspectedRun.value = result
    }
  }

  fun cancelExtraction() {
    extractionCoordinator.cancelActiveExtraction()
  }

  fun openRunDetail(runId: String) {
    clearMessages()
    viewModelScope.launch {
      val full = extractionRepository.getRunResult(runId)
      if (full == null) {
        _errorMessage.value = "Extraction run record was not found."
      } else {
        _inspectedRun.value = full
      }
    }
  }

  fun closeRunDetail() {
    _inspectedRun.value = null
  }

  fun deleteRun(runId: String) {
    clearMessages()
    viewModelScope.launch {
      extractionRepository.deleteRun(runId)
      if (_inspectedRun.value?.id == runId) {
        _inspectedRun.value = null
      }
      _feedbackMessage.value = "Deleted extraction run result."
    }
  }

  fun buildJsonExport(run: ExtractionRunResult): String =
    ExtractionJsonExporter.exportToPrettyJson(run, includeMetadataEnvelope = true)

  fun buildCsvExport(run: ExtractionRunResult): String {
    val defFields = uiState.value.definitions
      .firstOrNull { it.id == run.definitionId }
      ?.fields
      ?.map { it.fieldName }
      .orEmpty()
    return ExtractionCsvExporter.exportToCsv(run, orderedFieldNames = defFields)
  }

  fun suggestedFileName(run: ExtractionRunResult, ext: String): String =
    ExtractionJsonExporter.suggestedFileName(run, ext)

  fun writeExportToUri(contentResolver: ContentResolver, uri: Uri, content: String) {
    clearMessages()
    viewModelScope.launch {
      val res = runCatching {
        contentResolver.openOutputStream(uri)?.use { stream ->
          stream.write(content.toByteArray(Charsets.UTF_8))
          stream.flush()
        } ?: error("Unable to open destination file.")
      }
      if (res.isSuccess) {
        _feedbackMessage.value = "Exported data to file successfully."
      } else {
        _errorMessage.value = res.exceptionOrNull()?.message ?: "Failed to export file."
      }
    }
  }

  // -------------------- Variables CRUD --------------------

  fun saveUserVariable(
    existingId: String?,
    name: String,
    valueJson: String,
    dataType: VariableDataType,
    profileScoped: Boolean,
    description: String,
  ) {
    clearMessages()
    val profileId = if (profileScoped) uiState.value.activeProfileId.takeIf { it.isNotBlank() } else null
    viewModelScope.launch {
      val result = if (existingId.isNullOrBlank()) {
        variableManager.createVariable(
          name = name,
          valueJson = valueJson,
          dataType = dataType,
          scope = VariableScope.USER_DEFINED,
          executionId = null,
          profileId = profileId,
          source = "user",
          description = description,
        )
      } else {
        variableManager.updateVariable(
          variableId = existingId,
          name = name,
          valueJson = valueJson,
          dataType = dataType,
          scope = VariableScope.USER_DEFINED,
          executionId = null,
          profileId = profileId,
          description = description,
        )
      }
      when (result) {
        is VariableResult.Success -> _feedbackMessage.value = "Saved variable {{${result.value.name}}}."
        is VariableResult.Failure -> _errorMessage.value = result.message
      }
    }
  }

  fun deleteVariable(variableId: String) {
    clearMessages()
    viewModelScope.launch {
      variableManager.deleteVariable(variableId)
      _feedbackMessage.value = "Deleted variable."
    }
  }

  fun dismissMessages() {
    clearMessages()
    extractionCoordinator.clearMessages()
  }

  private fun clearMessages() {
    _feedbackMessage.value = null
    _errorMessage.value = null
  }

  private fun deriveSafeFieldName(target: RecordedTargetMetadata): String {
    val raw = target.nameAttribute
      ?: target.elementId
      ?: target.accessibleName
      ?: target.tagName
    val normalized = raw.lowercase()
      .replace(Regex("[^a-z0-9_]+"), "_")
      .trim('_')
      .take(28)
      .ifBlank { "field" }
    return if (normalized.first().isDigit()) "f_$normalized" else normalized
  }

  class Factory(
    private val extractionCoordinator: ExtractionCoordinator,
    private val extractionRepository: ExtractionRepository,
    private val variableManager: VariableManager,
    private val automationCoordinator: AutomationExecutionCoordinator,
    private val browserEngine: BrowserEngine,
    private val profileManager: ProfileManager,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return ExtractionViewModel(
        extractionCoordinator = extractionCoordinator,
        extractionRepository = extractionRepository,
        variableManager = variableManager,
        automationCoordinator = automationCoordinator,
        browserEngine = browserEngine,
        profileManager = profileManager,
      ) as T
    }
  }
}
