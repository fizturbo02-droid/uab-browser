package com.example.viewmodel

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.uab.browser.BrowserEngine
import com.uab.core.AppResult
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileManager
import com.uab.scripting.DefaultScriptRepository
import com.uab.scripting.ScriptDefinition
import com.uab.scripting.ScriptOutputMapping
import com.uab.scripting.ScriptOutputScope
import com.uab.scripting.ScriptRepository
import com.uab.scripting.ScriptRevisionSummary
import com.uab.scripting.ScriptSandboxTestReport
import com.uab.scripting.ScriptStaticValidationResult
import com.uab.scripting.UabScriptLimits
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream

data class ScriptEditorDraft(
  val id: String? = null,
  val name: String = "Price Filter Transform",
  val description: String = "Filters extracted prices under threshold and computes summary metrics",
  val sourceCode: String = DefaultScriptRepository.STARTER_PRICE_FILTER_SCRIPT,
  val inputParameters: List<String> = listOf("prices"),
  val outputMappings: List<ScriptOutputMapping> = listOf(
    ScriptOutputMapping(
      scriptOutputKey = "qualifyingCount",
      targetVariableName = "qualifying_count",
      targetScope = ScriptOutputScope.EXECUTION,
    ),
    ScriptOutputMapping(
      scriptOutputKey = "qualifyingTotal",
      targetVariableName = "qualifying_total",
      targetScope = ScriptOutputScope.EXECUTION,
    ),
    ScriptOutputMapping(
      scriptOutputKey = "isEligible",
      targetVariableName = "is_eligible",
      targetScope = ScriptOutputScope.EXECUTION,
    ),
  ),
  val revision: Int = 1,
  val sourceFingerprint: String = "",
)

data class ScriptUiState(
  val activeProfileId: String = "default_profile",
  val activeProfileName: String = "Default",
  val scripts: List<ScriptDefinition> = emptyList(),
  val selectedScriptId: String? = null,
  val draft: ScriptEditorDraft = ScriptEditorDraft(),
  val validationResult: ScriptStaticValidationResult = ScriptStaticValidationResult(),
  val testInputJson: String = DefaultScriptRepository.STARTER_SAMPLE_INPUT_JSON,
  val lastTestReport: ScriptSandboxTestReport? = null,
  val revisionHistory: List<ScriptRevisionSummary> = emptyList(),
  val exportedJsonPreview: String? = null,
  val feedbackMessage: String? = null,
  val errorMessage: String? = null,
) {
  val isValidSyntax: Boolean get() = validationResult.isValid
}

@OptIn(ExperimentalCoroutinesApi::class)
class ScriptViewModel(
  private val scriptRepository: ScriptRepository,
  private val browserEngine: BrowserEngine,
  private val profileManager: ProfileManager,
) : ViewModel() {

  private val _selectedScriptId = MutableStateFlow<String?>(null)
  private val _draft = MutableStateFlow(ScriptEditorDraft())
  private val _validationResult = MutableStateFlow(ScriptStaticValidationResult())
  private val _testInputJson = MutableStateFlow(DefaultScriptRepository.STARTER_SAMPLE_INPUT_JSON)
  private val _lastTestReport = MutableStateFlow<ScriptSandboxTestReport?>(null)
  private val _revisionHistory = MutableStateFlow<List<ScriptRevisionSummary>>(emptyList())
  private val _exportedJsonPreview = MutableStateFlow<String?>(null)
  private val _feedbackMessage = MutableStateFlow<String?>(null)
  private val _errorMessage = MutableStateFlow<String?>(null)

  private val profileScriptsFlow = scriptRepository.observeAllScripts()

  private data class ProfileSlice(
    val profileId: String,
    val profileName: String,
    val scripts: List<ScriptDefinition>,
  )

  private data class EditorSlice(
    val selectedScriptId: String?,
    val draft: ScriptEditorDraft,
    val validationResult: ScriptStaticValidationResult,
    val testInputJson: String,
    val lastTestReport: ScriptSandboxTestReport?,
  )

  private data class MetaSlice(
    val revisions: List<ScriptRevisionSummary>,
    val exportedJson: String?,
    val feedback: String?,
    val error: String?,
  )

  private val profileSliceFlow = combine(
    browserEngine.activeProfileId,
    profileManager.profiles,
    profileScriptsFlow,
  ) { profileId: String, profiles: List<BrowserProfile>, scripts: List<ScriptDefinition> ->
    val resolvedId = profileId.ifBlank { "default_profile" }
    val name = profiles.firstOrNull { it.id == resolvedId }?.profileName ?: "Default"
    ProfileSlice(resolvedId, name, scripts)
  }

  private val editorSliceFlow = combine(
    _selectedScriptId,
    _draft,
    _validationResult,
    _testInputJson,
    _lastTestReport,
  ) { selId, draft, validation, testJson, testReport ->
    EditorSlice(selId, draft, validation, testJson, testReport)
  }

  private val metaSliceFlow = combine(
    _revisionHistory,
    _exportedJsonPreview,
    _feedbackMessage,
    _errorMessage,
  ) { revisions, exported, feedback, err ->
    MetaSlice(revisions, exported, feedback, err)
  }

  val uiState: StateFlow<ScriptUiState> = combine(
    profileSliceFlow,
    editorSliceFlow,
    metaSliceFlow,
  ) { profile, editor, meta ->
    ScriptUiState(
      activeProfileId = profile.profileId,
      activeProfileName = profile.profileName,
      scripts = profile.scripts,
      selectedScriptId = editor.selectedScriptId,
      draft = editor.draft,
      validationResult = editor.validationResult,
      testInputJson = editor.testInputJson,
      lastTestReport = editor.lastTestReport,
      revisionHistory = meta.revisions,
      exportedJsonPreview = meta.exportedJson,
      feedbackMessage = meta.feedback,
      errorMessage = meta.error,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5_000L),
    initialValue = ScriptUiState(),
  )

  init {
    validateCurrentDraft()
  }

  fun dismissMessages() {
    _feedbackMessage.value = null
    _errorMessage.value = null
  }

  fun startNewDraft() {
    dismissMessages()
    _selectedScriptId.value = null
    _draft.value = ScriptEditorDraft()
    _lastTestReport.value = null
    _revisionHistory.value = emptyList()
    _exportedJsonPreview.value = null
    _feedbackMessage.value = "New UAB Script draft ready."
    validateCurrentDraft()
  }

  fun selectScript(scriptId: String) {
    dismissMessages()
    viewModelScope.launch {
      val script = scriptRepository.getScriptById(scriptId)
      if (script == null) {
        _errorMessage.value = "Script was not found."
        return@launch
      }
      _selectedScriptId.value = script.id
      _draft.value = ScriptEditorDraft(
        id = script.id,
        name = script.name,
        description = script.description,
        sourceCode = script.sourceCode,
        inputParameters = script.inputParameters,
        outputMappings = script.outputMappings,
        revision = script.revision,
        sourceFingerprint = script.sourceFingerprint,
      )
      _lastTestReport.value = null
      _revisionHistory.value = scriptRepository.getRevisionsForScript(script.id)
      _feedbackMessage.value = "Loaded \"${script.name}\" (rev ${script.revision})."
      validateCurrentDraft()
    }
  }

  fun updateDraftName(name: String) {
    _draft.value = _draft.value.copy(name = name)
  }

  fun updateDraftDescription(description: String) {
    _draft.value = _draft.value.copy(description = description)
  }

  fun updateDraftSourceCode(sourceCode: String) {
    _draft.value = _draft.value.copy(sourceCode = sourceCode)
    validateCurrentDraft()
  }

  fun addInputParameter(name: String) {
    val clean = name.trim()
    if (clean.isEmpty()) return
    val current = _draft.value.inputParameters
    if (!current.contains(clean)) {
      _draft.value = _draft.value.copy(inputParameters = current + clean)
      validateCurrentDraft()
    }
  }

  fun removeInputParameter(name: String) {
    _draft.value = _draft.value.copy(
      inputParameters = _draft.value.inputParameters.filterNot { it == name }
    )
    validateCurrentDraft()
  }

  fun addOutputMapping(mapping: ScriptOutputMapping) {
    val clean = mapping.copy(
      scriptOutputKey = mapping.scriptOutputKey.trim(),
      targetVariableName = mapping.targetVariableName.trim(),
    )
    if (clean.scriptOutputKey.isEmpty() || clean.targetVariableName.isEmpty()) return
    val filtered = _draft.value.outputMappings.filterNot {
      it.scriptOutputKey == clean.scriptOutputKey && it.targetVariableName == clean.targetVariableName
    }
    _draft.value = _draft.value.copy(outputMappings = filtered + clean)
    validateCurrentDraft()
  }

  fun removeOutputMapping(scriptOutputKey: String, targetVariableName: String) {
    _draft.value = _draft.value.copy(
      outputMappings = _draft.value.outputMappings.filterNot {
        it.scriptOutputKey == scriptOutputKey && it.targetVariableName == targetVariableName
      }
    )
    validateCurrentDraft()
  }

  fun updateTestInputJson(json: String) {
    _testInputJson.value = json
  }

  fun validateCurrentDraft() {
    val d = _draft.value
    _validationResult.value = scriptRepository.validateSource(
      sourceCode = d.sourceCode,
      declaredInputParameters = d.inputParameters.toSet(),
    )
  }

  fun runIsolatedTest() {
    dismissMessages()
    val d = _draft.value
    viewModelScope.launch {
      when (
        val res = scriptRepository.runIsolatedTest(
          sourceCode = d.sourceCode,
          inputJson = _testInputJson.value,
          declaredInputParameters = d.inputParameters.toSet(),
        )
      ) {
        is AppResult.Failure -> {
          _errorMessage.value = res.error.message
        }
        is AppResult.Success -> {
          val report = res.value
          _validationResult.value = report.validationResult
          _lastTestReport.value = report
          if (!report.validationResult.isValid) {
            val first = report.validationResult.errors.first()
            _errorMessage.value = "[${first.code}] Line ${first.line}, Col ${first.column}: ${first.message}"
          } else {
            when (val outcome = report.runtimeOutcome) {
              is com.uab.scripting.ScriptRuntimeOutcome.Succeeded -> {
                _feedbackMessage.value =
                  "Sandbox test passed in ${outcome.durationMillis} ms (${outcome.instructionCount} instructions, ${outcome.totalLoopIterations} loop iters)."
              }
              is com.uab.scripting.ScriptRuntimeOutcome.Failed -> {
                _errorMessage.value =
                  "[${outcome.issue.code}] Line ${outcome.issue.line}, Col ${outcome.issue.column}: ${outcome.issue.message}"
              }
              null -> Unit
            }
          }
        }
      }
    }
  }

  fun saveCurrentScript() {
    dismissMessages()
    val d = _draft.value
    val profileId = browserEngine.activeProfileId.value.ifBlank { "default_profile" }
    viewModelScope.launch {
      when (
        val res = scriptRepository.saveScript(
          id = d.id,
          name = d.name,
          description = d.description,
          profileId = profileId,
          sourceCode = d.sourceCode,
          inputParameters = d.inputParameters,
          outputMappings = d.outputMappings,
        )
      ) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          val saved = res.value
          _selectedScriptId.value = saved.id
          _draft.value = d.copy(
            id = saved.id,
            name = saved.name,
            description = saved.description,
            inputParameters = saved.inputParameters,
            outputMappings = saved.outputMappings,
            revision = saved.revision,
            sourceFingerprint = saved.sourceFingerprint,
          )
          _revisionHistory.value = scriptRepository.getRevisionsForScript(saved.id)
          _feedbackMessage.value =
            "Saved \"${saved.name}\" (rev ${saved.revision}, fingerprint ${saved.sourceFingerprint.take(8)})."
        }
      }
    }
  }

  fun deleteScript(scriptId: String) {
    dismissMessages()
    viewModelScope.launch {
      when (val res = scriptRepository.deleteScript(scriptId)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          if (_selectedScriptId.value == scriptId) {
            startNewDraft()
          }
          _feedbackMessage.value = "Deleted script."
        }
      }
    }
  }

  fun exportSelectedScriptPreview() {
    dismissMessages()
    val id = _selectedScriptId.value
    if (id == null) {
      _errorMessage.value = "Save the script first before exporting."
      return
    }
    viewModelScope.launch {
      val script = scriptRepository.getScriptById(id)
      if (script == null) {
        _errorMessage.value = "Script was not found."
        return@launch
      }
      when (val res = scriptRepository.exportScriptToJson(script)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          _exportedJsonPreview.value = res.value
          _feedbackMessage.value = "Exported UAB_SCRIPT_V1 JSON."
        }
      }
    }
  }

  fun exportScriptToUri(contentResolver: ContentResolver, uri: Uri, scriptId: String) {
    dismissMessages()
    viewModelScope.launch {
      val script = scriptRepository.getScriptById(scriptId)
      if (script == null) {
        _errorMessage.value = "Script was not found."
        return@launch
      }
      when (val res = scriptRepository.exportScriptToJson(script)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          val written = runCatching {
            contentResolver.openOutputStream(uri)?.use { out ->
              out.write(res.value.toByteArray(Charsets.UTF_8))
            } ?: error("Cannot open output stream.")
          }
          if (written.isSuccess) {
            _exportedJsonPreview.value = res.value
            _feedbackMessage.value = "Exported script JSON file successfully."
          } else {
            _errorMessage.value = "Failed writing script file: ${written.exceptionOrNull()?.message}"
          }
        }
      }
    }
  }

  fun importScriptFromUri(contentResolver: ContentResolver, uri: Uri) {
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
            if (total > UabScriptLimits.MAX_JSON_IMPORT_BYTES) {
              error("Selected JSON file exceeds maximum allowed size (${UabScriptLimits.MAX_JSON_IMPORT_BYTES / 1024} KB).")
            }
            baos.write(buffer, 0, read)
          }
          baos.toString(Charsets.UTF_8.name())
        } ?: error("Cannot open selected file.")
      }
      if (readRes.isFailure) {
        _errorMessage.value = readRes.exceptionOrNull()?.message ?: "Failed to read script JSON file."
        return@launch
      }
      importScriptJson(readRes.getOrThrow())
    }
  }

  fun importScriptJson(rawJson: String) {
    dismissMessages()
    val profileId = browserEngine.activeProfileId.value.ifBlank { "default_profile" }
    viewModelScope.launch {
      when (val res = scriptRepository.importScriptFromJson(rawJson, profileId)) {
        is AppResult.Failure -> _errorMessage.value = res.error.message
        is AppResult.Success -> {
          selectScript(res.value.id)
          _feedbackMessage.value = "Imported script \"${res.value.name}\" (rev ${res.value.revision})."
        }
      }
    }
  }

  fun dismissExportPreview() {
    _exportedJsonPreview.value = null
  }

  class Factory(
    private val scriptRepository: ScriptRepository,
    private val browserEngine: BrowserEngine,
    private val profileManager: ProfileManager,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return ScriptViewModel(
        scriptRepository = scriptRepository,
        browserEngine = browserEngine,
        profileManager = profileManager,
      ) as T
    }
  }
}
