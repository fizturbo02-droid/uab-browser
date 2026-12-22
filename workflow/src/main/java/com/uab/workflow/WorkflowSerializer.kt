package com.uab.workflow

import com.uab.conditions.ConditionExpressionParser
import com.uab.conditions.ConditionOperandResolver
import com.uab.conditions.ConditionValidator
import com.uab.core.AppResult
import com.uab.core.UabError
import com.uab.extraction.ExtractionSchemaValidator
import com.uab.extraction.ExtractionSanitizer
import com.uab.extraction.VariableResolver
import com.uab.extraction.VariableResult
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecorderSensitiveDataGuard
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ExportedWorkflowDocument(
  val exportFormat: String = EXPORT_FORMAT_V1,
  val schemaVersion: Int = WorkflowVersion.CURRENT_SCHEMA_VERSION,
  val id: String,
  val name: String,
  val description: String = "",
  val profileId: String = "default_profile",
  val revision: Int = 1,
  val createdAtMillis: Long = System.currentTimeMillis(),
  val updatedAtMillis: Long = System.currentTimeMillis(),
  val graph: WorkflowGraph = WorkflowGraph(),
) {
  companion object {
    const val EXPORT_FORMAT_V1 = "UAB_WORKFLOW_V1"
  }
}

/**
 * Versioned, strict JSON serializer for workflow definitions, node configurations,
 * variable operations, and full export/import packages.
 */
object WorkflowSerializer {
  private val strictJson = Json {
    ignoreUnknownKeys = false
    encodeDefaults = true
    isLenient = false
    classDiscriminator = "kind"
  }

  private val unicodeEscapeRegex = Regex("""\\u([0-9a-fA-F]{4})""")
  private val percentEscapeRegex = Regex("""%([0-9a-fA-F]{2})""")
  private val htmlNumericEntityRegex = Regex("""&#(x?[0-9a-fA-F]+);""")
  private val unsupportedExternalSchemeRegex = Regex("""^\s*(https?|file|content|ftp|javascript|data|ws|wss):""", RegexOption.IGNORE_CASE)

  fun serializeNodeConfig(config: WorkflowNodeConfig): String =
    strictJson.encodeToString(WorkflowNodeConfig.serializer(), config)

  fun deserializeNodeConfig(
    nodeType: WorkflowNodeType,
    rawJson: String,
  ): AppResult<WorkflowNodeConfig> {
    if (rawJson.isBlank()) {
      return AppResult.Failure(UabError.Validation("Node configuration JSON cannot be empty."))
    }
    if (containsProhibitedSecrets(rawJson)) {
      return AppResult.Failure(UabError.Validation("Node configuration contains prohibited sensitive data."))
    }
    val parsed = runCatching {
      strictJson.decodeFromString(WorkflowNodeConfig.serializer(), rawJson)
    }.getOrElse { err ->
      return AppResult.Failure(
        UabError.Validation("Malformed node configuration JSON: ${err.message}")
      )
    }

    if (parsed.configSchemaVersion <= 0 ||
      parsed.configSchemaVersion > WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION
    ) {
      return AppResult.Failure(
        UabError.Validation("Unsupported node configuration schema version: ${parsed.configSchemaVersion}")
      )
    }

    val typeMatches = when (nodeType) {
      WorkflowNodeType.START -> parsed is WorkflowNodeConfig.StartConfig
      WorkflowNodeType.END -> parsed is WorkflowNodeConfig.EndConfig
      WorkflowNodeType.ACTION -> parsed is WorkflowNodeConfig.ActionConfig
      WorkflowNodeType.CONDITION -> parsed is WorkflowNodeConfig.ConditionConfig
      WorkflowNodeType.EXTRACTION -> parsed is WorkflowNodeConfig.ExtractionConfig
      WorkflowNodeType.VARIABLE -> parsed is WorkflowNodeConfig.VariableConfig
      WorkflowNodeType.SCRIPT -> parsed is WorkflowNodeConfig.ScriptConfig
      WorkflowNodeType.NOTE -> parsed is WorkflowNodeConfig.NoteConfig
    }
    if (!typeMatches) {
      return AppResult.Failure(
        UabError.Validation("Node configuration type does not match nodeType ${nodeType.name}.")
      )
    }

    val sanitizedConfig = sanitizeNodeConfig(parsed)
      ?: return AppResult.Failure(
        UabError.Validation("Node configuration contains prohibited sensitive data or invalid payload.")
      )
    return AppResult.Success(sanitizedConfig)
  }

  fun serializeVariableOperation(operation: WorkflowVariableOperation): String =
    strictJson.encodeToString(WorkflowVariableOperation.serializer(), operation)

  fun deserializeVariableOperation(rawJson: String): AppResult<WorkflowVariableOperation> {
    if (rawJson.isBlank()) {
      return AppResult.Failure(UabError.Validation("Variable operation JSON cannot be empty."))
    }
    if (containsProhibitedSecrets(rawJson)) {
      return AppResult.Failure(UabError.Validation("Variable operation JSON contains prohibited sensitive data."))
    }
    val parsed = runCatching {
      strictJson.decodeFromString(WorkflowVariableOperation.serializer(), rawJson)
    }.getOrElse { err ->
      return AppResult.Failure(
        UabError.Validation("Malformed variable operation JSON: ${err.message}")
      )
    }
    if (parsed.schemaVersion <= 0 || parsed.schemaVersion > WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION) {
      return AppResult.Failure(
        UabError.Validation("Unsupported variable operation schema version: ${parsed.schemaVersion}")
      )
    }
    return AppResult.Success(parsed)
  }

  fun exportWorkflowJson(workflow: WorkflowDefinition): AppResult<String> {
    val docCheck = checkWorkflowExportSafety(workflow)
    if (docCheck != null) {
      return AppResult.Failure(UabError.Validation(docCheck))
    }

    val sanitizedNodes = workflow.graph.nodes.map { node ->
      val cleanConfig = sanitizeNodeConfig(node.config) ?: node.config
      node.copy(
        displayName = RecorderSensitiveDataGuard.sanitizeText(node.displayName, WorkflowLimits.MAX_NAME_LENGTH)
          .ifBlank { node.nodeType.displayName },
        notes = RecorderSensitiveDataGuard.sanitizeText(node.notes, WorkflowLimits.MAX_NOTE_LENGTH),
        configSchemaVersion = WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION,
        config = cleanConfig,
      )
    }

    val document = ExportedWorkflowDocument(
      exportFormat = ExportedWorkflowDocument.EXPORT_FORMAT_V1,
      schemaVersion = WorkflowVersion.CURRENT_SCHEMA_VERSION,
      id = workflow.id,
      name = RecorderSensitiveDataGuard.sanitizeText(workflow.name, WorkflowLimits.MAX_NAME_LENGTH),
      description = RecorderSensitiveDataGuard.sanitizeText(workflow.description, WorkflowLimits.MAX_DESCRIPTION_LENGTH),
      profileId = workflow.profileId,
      revision = workflow.revision,
      createdAtMillis = workflow.createdAtMillis,
      updatedAtMillis = workflow.updatedAtMillis,
      graph = workflow.graph.copy(nodes = sanitizedNodes),
    )
    return AppResult.Success(strictJson.encodeToString(ExportedWorkflowDocument.serializer(), document))
  }

  fun importWorkflowJson(
    rawJson: String,
    overrideProfileId: String? = null,
  ): AppResult<WorkflowDefinition> {
    if (rawJson.isBlank()) {
      return AppResult.Failure(UabError.Validation("Imported workflow JSON is empty."))
    }
    if (rawJson.toByteArray(Charsets.UTF_8).size > WorkflowLimits.MAX_JSON_IMPORT_BYTES) {
      return AppResult.Failure(
        UabError.Validation("Imported workflow JSON exceeds maximum allowed size (${WorkflowLimits.MAX_JSON_IMPORT_BYTES / 1024} KB).")
      )
    }
    if (containsProhibitedSecrets(rawJson)) {
      return AppResult.Failure(
        UabError.Validation("Imported workflow JSON contains prohibited sensitive tokens, cookies, or browser storage references.")
      )
    }

    val document = runCatching {
      strictJson.decodeFromString(ExportedWorkflowDocument.serializer(), rawJson)
    }.getOrElse { err ->
      return AppResult.Failure(
        UabError.Validation("Malformed or unsupported workflow JSON: ${err.message}")
      )
    }

    if (document.exportFormat != ExportedWorkflowDocument.EXPORT_FORMAT_V1) {
      return AppResult.Failure(
        UabError.Validation("Unsupported workflow export format: '${document.exportFormat}'.")
      )
    }
    if (document.schemaVersion <= 0 || document.schemaVersion > WorkflowVersion.CURRENT_SCHEMA_VERSION) {
      return AppResult.Failure(
        UabError.Validation("Unsupported workflow schema version: ${document.schemaVersion}.")
      )
    }
    if (document.id.isBlank() || hasUnsupportedExternalReference(document.id)) {
      return AppResult.Failure(UabError.Validation("Imported workflow ID is blank or uses an unsupported external reference."))
    }
    val safeName = document.name.trim()
    if (safeName.isBlank() || safeName.length > WorkflowLimits.MAX_NAME_LENGTH) {
      return AppResult.Failure(
        UabError.Validation("Imported workflow name must be 1..${WorkflowLimits.MAX_NAME_LENGTH} characters.")
      )
    }
    if (containsProhibitedSecrets(document.name) || containsProhibitedSecrets(document.description)) {
      return AppResult.Failure(
        UabError.Validation("Imported workflow metadata contains prohibited sensitive tokens or credentials.")
      )
    }
    if (document.graph.nodes.size > WorkflowLimits.MAX_NODES) {
      return AppResult.Failure(
        UabError.Validation("Imported workflow exceeds max node limit (${WorkflowLimits.MAX_NODES}).")
      )
    }
    if (document.graph.connections.size > WorkflowLimits.MAX_CONNECTIONS) {
      return AppResult.Failure(
        UabError.Validation("Imported workflow exceeds max connection limit (${WorkflowLimits.MAX_CONNECTIONS}).")
      )
    }

    val seenNodeIds = mutableSetOf<String>()
    val validatedNodes = mutableListOf<WorkflowNode>()
    for (node in document.graph.nodes) {
      if (node.id.isBlank()) {
        return AppResult.Failure(UabError.Validation("Imported workflow contains a node with blank ID."))
      }
      if (!seenNodeIds.add(node.id)) {
        return AppResult.Failure(
          UabError.Validation("Imported workflow contains duplicate node ID '${node.id}'.")
        )
      }
      if (containsProhibitedSecrets(node.displayName) || containsProhibitedSecrets(node.notes)) {
        return AppResult.Failure(
          UabError.Validation("Node '${node.displayName}' metadata contains prohibited sensitive data.")
        )
      }
      if (hasUnsupportedExternalReference(node.linkedRecordingId) ||
        hasUnsupportedExternalReference(node.linkedActionId) ||
        hasUnsupportedExternalReference(node.linkedExtractionDefinitionId) ||
        hasUnsupportedExternalReference(node.linkedScriptId)
      ) {
        return AppResult.Failure(
          UabError.Validation("Node '${node.displayName}' contains an unsupported external reference.")
        )
      }
      if (node.configSchemaVersion <= 0 ||
        node.configSchemaVersion > WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION ||
        node.config.configSchemaVersion <= 0 ||
        node.config.configSchemaVersion > WorkflowVersion.CURRENT_CONFIG_SCHEMA_VERSION
      ) {
        return AppResult.Failure(
          UabError.Validation("Node '${node.displayName}' uses unsupported config schema version.")
        )
      }
      val expectedConfigMatches = when (node.nodeType) {
        WorkflowNodeType.START -> node.config is WorkflowNodeConfig.StartConfig
        WorkflowNodeType.END -> node.config is WorkflowNodeConfig.EndConfig
        WorkflowNodeType.ACTION -> node.config is WorkflowNodeConfig.ActionConfig
        WorkflowNodeType.CONDITION -> node.config is WorkflowNodeConfig.ConditionConfig
        WorkflowNodeType.EXTRACTION -> node.config is WorkflowNodeConfig.ExtractionConfig
        WorkflowNodeType.VARIABLE -> node.config is WorkflowNodeConfig.VariableConfig
        WorkflowNodeType.SCRIPT -> node.config is WorkflowNodeConfig.ScriptConfig
        WorkflowNodeType.NOTE -> node.config is WorkflowNodeConfig.NoteConfig
      }
      if (!expectedConfigMatches) {
        return AppResult.Failure(
          UabError.Validation("Node '${node.id}' config payload does not match node type ${node.nodeType.name}.")
        )
      }
      val cleanConfig = sanitizeNodeConfig(node.config)
        ?: return AppResult.Failure(
          UabError.Validation("Node '${node.displayName}' contains prohibited sensitive data or an invalid configuration payload.")
        )

      if (cleanConfig is WorkflowNodeConfig.ConditionConfig) {
        val condVal = ConditionValidator.validate(cleanConfig.conditionDefinition)
        if (!condVal.isValid) {
          return AppResult.Failure(
            UabError.Validation("Imported condition in node '${node.displayName}' is invalid: ${condVal.issues.firstOrNull()?.message}")
          )
        }
      } else {
        cleanConfig.effectiveRunCondition()?.let { stepCond ->
          val condVal = ConditionValidator.validate(stepCond)
          if (!condVal.isValid) {
            return AppResult.Failure(
              UabError.Validation("Imported step condition in node '${node.displayName}' is invalid: ${condVal.issues.firstOrNull()?.message}")
            )
          }
        }
      }

      validatedNodes.add(
        node.copy(
          displayName = RecorderSensitiveDataGuard.sanitizeText(node.displayName, WorkflowLimits.MAX_NAME_LENGTH)
            .ifBlank { node.nodeType.displayName },
          notes = RecorderSensitiveDataGuard.sanitizeText(node.notes, WorkflowLimits.MAX_NOTE_LENGTH),
          config = cleanConfig,
        )
      )
    }

    val seenConnectionIds = mutableSetOf<String>()
    for (conn in document.graph.connections) {
      if (conn.id.isBlank() || conn.sourceNodeId.isBlank() || conn.destinationNodeId.isBlank()) {
        return AppResult.Failure(UabError.Validation("Imported workflow contains malformed connection metadata."))
      }
      if (!seenConnectionIds.add(conn.id)) {
        return AppResult.Failure(
          UabError.Validation("Imported workflow contains duplicate connection ID '${conn.id}'.")
        )
      }
      if (conn.sourceNodeId !in seenNodeIds || conn.destinationNodeId !in seenNodeIds) {
        return AppResult.Failure(
          UabError.Validation("Connection '${conn.id}' references a missing node in imported workflow.")
        )
      }
    }

    val effectiveProfileId = overrideProfileId?.takeIf { it.isNotBlank() }
      ?: document.profileId.takeIf { it.isNotBlank() }
      ?: "default_profile"
    val now = System.currentTimeMillis()
    val definition = WorkflowDefinition(
      id = document.id.trim(),
      name = safeName,
      description = RecorderSensitiveDataGuard.sanitizeText(document.description, WorkflowLimits.MAX_DESCRIPTION_LENGTH),
      profileId = effectiveProfileId,
      schemaVersion = document.schemaVersion,
      revision = document.revision.coerceAtLeast(1),
      createdAtMillis = document.createdAtMillis,
      updatedAtMillis = now,
      graph = WorkflowGraph(
        nodes = validatedNodes,
        connections = document.graph.connections,
      ),
      startNodeId = validatedNodes.firstOrNull { it.nodeType == WorkflowNodeType.START }?.id,
      endNodeIds = validatedNodes.filter { it.nodeType == WorkflowNodeType.END }.map { it.id },
    )
    return AppResult.Success(definition)
  }

  private fun sanitizeNodeConfig(config: WorkflowNodeConfig): WorkflowNodeConfig? = when (config) {
    is WorkflowNodeConfig.StartConfig -> config
    is WorkflowNodeConfig.EndConfig -> config.copy(
      summary = RecorderSensitiveDataGuard.sanitizeText(config.summary, WorkflowLimits.MAX_DESCRIPTION_LENGTH)
    )
    is WorkflowNodeConfig.ActionConfig -> {
      if (config.actionType.isConditionalControlFlow() ||
        config.actionType == RecordedActionType.SET_VARIABLE ||
        config.actionType == RecordedActionType.EXECUTE_SCRIPT
      ) {
        return null
      }
      if (hasUnsupportedExternalReference(config.sourceRecordingId) || hasUnsupportedExternalReference(config.sourceActionId)) {
        return null
      }
      val safeTarget = RecorderSensitiveDataGuard.sanitizeTarget(config.target)
      val safePayload = RecorderSensitiveDataGuard.sanitizePayload(config.payload, safeTarget)
      val rawInput = config.payload.inputText
      if ((config.actionType == RecordedActionType.INPUT || config.actionType == RecordedActionType.TEXT_CHANGE) &&
        (safeTarget.isSensitiveField ||
          safePayload.isValueRedacted ||
          rawInput.isNullOrEmpty() ||
          containsProhibitedSecrets(rawInput) ||
          ExtractionSanitizer.checkValueSafety(rawInput, config.target.nameAttribute).isSensitive)
      ) {
        return null
      }
      if (!rawInput.isNullOrBlank() && VariableResolver.containsTemplateReference(rawInput)) {
        if (VariableResolver.hasMalformedTemplateSyntax(rawInput)) return null
        for (path in VariableResolver.extractTemplatePaths(rawInput)) {
          if (VariableResolver.parsePath(path) is VariableResult.Failure) return null
          if (ConditionOperandResolver.checkPathSafety(path) != null) return null
        }
      }
      val (condSafe, cleanRunCond) = sanitizeOptionalRunCondition(config.runCondition)
      if (!condSafe) return null
      config.copy(
        description = RecorderSensitiveDataGuard.sanitizeText(config.description, WorkflowLimits.MAX_DESCRIPTION_LENGTH),
        target = safeTarget,
        payload = safePayload,
        runCondition = cleanRunCond,
      )
    }
    is WorkflowNodeConfig.ConditionConfig -> {
      val condJson = ConditionExpressionParser.serializeDefinition(config.conditionDefinition)
      if (containsProhibitedSecrets(condJson)) return null
      config.copy(
        conditionDefinition = config.conditionDefinition.copy(
          summary = ConditionExpressionParser.formatSummary(config.conditionDefinition.root)
        ),
        label = RecorderSensitiveDataGuard.sanitizeText(config.label, WorkflowLimits.MAX_NAME_LENGTH),
      )
    }
    is WorkflowNodeConfig.ExtractionConfig -> {
      val defId = config.extractionDefinitionId.trim()
      if (defId.isEmpty() || hasUnsupportedExternalReference(defId) || containsProhibitedSecrets(defId)) {
        return null
      }
      val outVar = config.outputVariableName.trim()
      if (outVar.isNotEmpty() && (
          !ExtractionSchemaValidator.VALID_IDENTIFIER_REGEX.matches(outVar) ||
            ExtractionSanitizer.checkValueSafety(null, outVar).isSensitive ||
            containsProhibitedSecrets(outVar)
          )
      ) {
        return null
      }
      val (condSafe, cleanRunCond) = sanitizeOptionalRunCondition(config.runCondition)
      if (!condSafe) return null
      config.copy(
        extractionDefinitionId = defId,
        extractionDefinitionName = RecorderSensitiveDataGuard.sanitizeText(config.extractionDefinitionName, WorkflowLimits.MAX_NAME_LENGTH),
        outputVariableName = outVar,
        runCondition = cleanRunCond,
      )
    }
    is WorkflowNodeConfig.VariableConfig -> {
      val varName = config.variableName.trim()
      if (varName.isNotEmpty() && (
          !ExtractionSchemaValidator.VALID_IDENTIFIER_REGEX.matches(varName) ||
            ExtractionSanitizer.checkValueSafety(null, varName).isSensitive ||
            containsProhibitedSecrets(varName)
          )
      ) {
        return null
      }
      if (containsProhibitedSecrets(config.valueExpression) ||
        containsProhibitedSecrets(config.sourceVariablePath) ||
        ExtractionSanitizer.checkValueSafety(config.valueExpression, varName).isSensitive
      ) {
        return null
      }
      if (VariableResolver.containsTemplateReference(config.valueExpression)) {
        if (VariableResolver.hasMalformedTemplateSyntax(config.valueExpression)) return null
        for (path in VariableResolver.extractTemplatePaths(config.valueExpression)) {
          if (VariableResolver.parsePath(path) is VariableResult.Failure) return null
          if (ConditionOperandResolver.checkPathSafety(path) != null) return null
        }
      } else {
        val parsedJson = runCatching { strictJson.parseToJsonElement(config.valueExpression.trim()) }.getOrNull()
        if (parsedJson != null && WorkflowGraphValidator.inspectJsonElementSensitive(parsedJson, varName) != null) {
          return null
        }
      }
      if (config.operation == WorkflowVariableOperationType.COPY) {
        val src = config.sourceVariablePath.trim()
        if (src.isEmpty() || VariableResolver.parsePath(src) is VariableResult.Failure) return null
        if (ConditionOperandResolver.checkPathSafety(src) != null) return null
      }
      val (condSafe, cleanRunCond) = sanitizeOptionalRunCondition(config.runCondition)
      if (!condSafe) return null
      config.copy(
        variableName = varName,
        sourceVariablePath = config.sourceVariablePath.trim(),
        incrementBy = config.incrementBy.trim(),
        runCondition = cleanRunCond,
      )
    }
    is WorkflowNodeConfig.ScriptConfig -> {
      val sId = config.scriptId.trim()
      if (sId.isEmpty() || hasUnsupportedExternalReference(sId) || containsProhibitedSecrets(sId)) {
        return null
      }
      if (config.boundRevision < 1) return null
      val cleanInputs = mutableListOf<String>()
      for (inVar in config.inputVariables) {
        val v = inVar.trim()
        if (v.isEmpty() ||
          !ExtractionSchemaValidator.VALID_IDENTIFIER_REGEX.matches(v) ||
          ExtractionSanitizer.checkValueSafety(null, v).isSensitive ||
          containsProhibitedSecrets(v)
        ) {
          return null
        }
        cleanInputs.add(v)
      }
      val cleanMappings = mutableListOf<com.uab.scripting.ScriptOutputMapping>()
      for (mapping in config.outputMappings) {
        val outKey = mapping.scriptOutputKey.trim()
        val targetVar = mapping.targetVariableName.trim()
        if (outKey.isEmpty() ||
          targetVar.isEmpty() ||
          !ExtractionSchemaValidator.VALID_IDENTIFIER_REGEX.matches(outKey) ||
          !ExtractionSchemaValidator.VALID_IDENTIFIER_REGEX.matches(targetVar) ||
          ExtractionSanitizer.checkValueSafety(null, outKey).isSensitive ||
          ExtractionSanitizer.checkValueSafety(null, targetVar).isSensitive ||
          containsProhibitedSecrets(outKey) ||
          containsProhibitedSecrets(targetVar)
        ) {
          return null
        }
        cleanMappings.add(
          mapping.copy(
            scriptOutputKey = outKey,
            targetVariableName = targetVar,
          )
        )
      }
      val (condSafe, cleanRunCond) = sanitizeOptionalRunCondition(config.runCondition)
      if (!condSafe) return null
      config.copy(
        scriptId = sId,
        scriptName = RecorderSensitiveDataGuard.sanitizeText(config.scriptName, WorkflowLimits.MAX_NAME_LENGTH),
        boundFingerprint = config.boundFingerprint.trim(),
        inputVariables = cleanInputs.distinct(),
        outputMappings = cleanMappings,
        runCondition = cleanRunCond,
      )
    }
    is WorkflowNodeConfig.NoteConfig -> {
      if (containsProhibitedSecrets(config.text)) return null
      config.copy(
        text = RecorderSensitiveDataGuard.sanitizeText(config.text, WorkflowLimits.MAX_NOTE_LENGTH)
      )
    }
  }

  private fun sanitizeOptionalRunCondition(
    condition: com.uab.conditions.ConditionDefinition?,
  ): Pair<Boolean, com.uab.conditions.ConditionDefinition?> {
    if (condition == null) return true to null
    val condJson = ConditionExpressionParser.serializeDefinition(condition)
    if (containsProhibitedSecrets(condJson)) return false to null
    return true to condition.copy(
      summary = ConditionExpressionParser.formatSummary(condition.root)
    )
  }

  private fun checkWorkflowExportSafety(workflow: WorkflowDefinition): String? {
    if (containsProhibitedSecrets(workflow.name) || containsProhibitedSecrets(workflow.description)) {
      return "Workflow metadata contains prohibited sensitive tokens."
    }
    for (node in workflow.graph.nodes) {
      if (containsProhibitedSecrets(node.displayName) || containsProhibitedSecrets(node.notes)) {
        return "Node '${node.displayName}' contains prohibited sensitive tokens."
      }
      when (val cfg = node.config) {
        is WorkflowNodeConfig.ActionConfig -> {
          val valSafety = ExtractionSanitizer.checkValueSafety(cfg.payload.inputText, cfg.target.nameAttribute)
          if (valSafety.isSensitive) {
            return "Action node '${node.displayName}' contains sensitive data that cannot be exported."
          }
        }
        is WorkflowNodeConfig.VariableConfig -> {
          if (ExtractionSanitizer.checkValueSafety(cfg.valueExpression, cfg.variableName).isSensitive) {
            return "Variable node '${node.displayName}' contains prohibited sensitive data."
          }
          val parsedJson = runCatching { strictJson.parseToJsonElement(cfg.valueExpression.trim()) }.getOrNull()
          if (parsedJson != null && WorkflowGraphValidator.inspectJsonElementSensitive(parsedJson, cfg.variableName) != null) {
            return "Variable node '${node.displayName}' contains prohibited nested sensitive data."
          }
        }
        else -> Unit
      }
    }
    return null
  }

  internal fun hasUnsupportedExternalReference(ref: String?): Boolean {
    if (ref.isNullOrBlank()) return false
    val decoded = decodeEscapedText(ref).trim()
    return unsupportedExternalSchemeRegex.containsMatchIn(decoded) ||
      decoded.contains("..") ||
      decoded.startsWith("/") ||
      decoded.contains("\\")
  }

  internal fun decodeEscapedText(raw: String): String {
    var current = raw
    repeat(2) {
      val afterUnicode = unicodeEscapeRegex.replace(current) { match ->
        match.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: match.value
      }
      val afterPercent = percentEscapeRegex.replace(afterUnicode) { match ->
        match.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: match.value
      }
      val afterHtml = htmlNumericEntityRegex.replace(afterPercent) { match ->
        val token = match.groupValues[1]
        val code = if (token.startsWith("x", ignoreCase = true)) {
          token.drop(1).toIntOrNull(16)
        } else {
          token.toIntOrNull(10)
        }
        code?.toChar()?.toString() ?: match.value
      }
      if (afterHtml == current) return current
      current = afterHtml
    }
    return current
  }

  fun containsProhibitedSecrets(text: String?): Boolean {
    if (text.isNullOrBlank()) return false
    val candidates = listOf(text, decodeEscapedText(text))
    for (candidate in candidates) {
      if (RecorderSensitiveDataGuard.containsSensitiveToken(candidate)) return true
      if (candidate.contains("document.cookie", ignoreCase = true) ||
        candidate.contains("window.localStorage", ignoreCase = true) ||
        candidate.contains("window.sessionStorage", ignoreCase = true)
      ) {
        return true
      }
      val lower = candidate.lowercase()
      if (lower.contains("localstorage.") ||
        lower.contains("sessionstorage.") ||
        lower.contains("indexeddb.")
      ) {
        return true
      }
    }
    return false
  }
}
