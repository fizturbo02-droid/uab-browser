package com.uab.scripting

import com.uab.core.AppResult
import com.uab.core.UabError
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class ExportedScriptDocument(
  val format: String = UabScriptVersion.EXPORT_FORMAT_V1,
  val schemaVersion: Int = UabScriptVersion.CURRENT_SCHEMA_VERSION,
  val exportedAtMillis: Long = System.currentTimeMillis(),
  val script: ExportedScriptPayload,
)

@Serializable
data class ExportedScriptPayload(
  val id: String,
  val name: String,
  val description: String = "",
  val sourceCode: String,
  val inputParameters: List<String> = emptyList(),
  val outputMappings: List<ScriptOutputMapping> = emptyList(),
  val revision: Int = 1,
  val sourceFingerprint: String = "",
)

class ScriptSerializer {

  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = true
  }

  private val compactJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = false
  }

  fun exportToJson(script: ScriptDefinition): AppResult<String> {
    if (UabScriptSecurityGuard.containsSensitiveToken(script.name) != null ||
      UabScriptSecurityGuard.containsSensitiveToken(script.description) != null ||
      UabScriptSecurityGuard.containsSensitiveToken(script.sourceCode) != null
    ) {
      return AppResult.Failure(
        UabError.Validation("Cannot export script containing sensitive or credential patterns.")
      )
    }

    val staticResult = UabScriptValidator.validateSource(
      sourceCode = script.sourceCode,
      declaredInputs = script.inputParameters,
    )
    if (!staticResult.isValid) {
      val firstErr = staticResult.errors.first()
      return AppResult.Failure(
        UabError.Validation(
          "Cannot export invalid script (${firstErr.code} at L${firstErr.line}:C${firstErr.column}): ${firstErr.message}"
        )
      )
    }

    return runCatching {
      val doc = ExportedScriptDocument(
        format = UabScriptVersion.EXPORT_FORMAT_V1,
        schemaVersion = UabScriptVersion.CURRENT_SCHEMA_VERSION,
        exportedAtMillis = System.currentTimeMillis(),
        script = ExportedScriptPayload(
          id = script.id,
          name = script.name,
          description = script.description,
          sourceCode = script.sourceCode,
          inputParameters = script.inputParameters,
          outputMappings = script.outputMappings,
          revision = script.revision,
          sourceFingerprint = ScriptDefinition.computeSourceFingerprint(
            sourceCode = script.sourceCode,
            inputParameters = script.inputParameters,
            outputMappings = script.outputMappings,
          ),
        ),
      )
      json.encodeToString(doc)
    }.fold(
      onSuccess = { AppResult.Success(it) },
      onFailure = { e ->
        AppResult.Failure(UabError.Validation("Failed to export script JSON: ${e.message}"))
      },
    )
  }

  fun importFromJson(
    rawJson: String,
    targetProfileId: String,
    assignNewId: Boolean = true,
  ): AppResult<ScriptDefinition> {
    val trimmed = rawJson.trim()
    if (trimmed.isEmpty()) {
      return AppResult.Failure(UabError.Validation("Imported script JSON cannot be empty."))
    }
    val byteSize = trimmed.toByteArray(Charsets.UTF_8).size
    if (byteSize > UabScriptLimits.MAX_JSON_IMPORT_BYTES) {
      return AppResult.Failure(
        UabError.Validation(
          "Imported script JSON ($byteSize bytes) exceeds maximum limit (${UabScriptLimits.MAX_JSON_IMPORT_BYTES} bytes)."
        )
      )
    }

    if (EXTERNAL_IMPORT_REF_REGEX.containsMatchIn(trimmed)) {
      return AppResult.Failure(
        UabError.Validation("Imported script JSON contains prohibited external URL, file, or dynamic script references.")
      )
    }

    val document = runCatching {
      json.decodeFromString<ExportedScriptDocument>(trimmed)
    }.getOrElse { e ->
      return AppResult.Failure(
        UabError.Validation("Malformed script JSON document: ${e.message}")
      )
    }

    if (document.format != UabScriptVersion.EXPORT_FORMAT_V1) {
      return AppResult.Failure(
        UabError.Validation("Unsupported script format '${document.format}'. Expected '${UabScriptVersion.EXPORT_FORMAT_V1}'.")
      )
    }

    if (document.schemaVersion != UabScriptVersion.CURRENT_SCHEMA_VERSION) {
      return AppResult.Failure(
        UabError.Validation(
          "Unsupported script schema version ${document.schemaVersion}. Expected ${UabScriptVersion.CURRENT_SCHEMA_VERSION}."
        )
      )
    }

    val payload = document.script
    if (UabScriptSecurityGuard.containsSensitiveToken(payload.name) != null ||
      UabScriptSecurityGuard.containsSensitiveToken(payload.description) != null ||
      UabScriptSecurityGuard.containsSensitiveToken(payload.sourceCode) != null
    ) {
      return AppResult.Failure(
        UabError.Validation("Imported script JSON rejected: sensitive token, secret, or credential literal detected.")
      )
    }

    val cleanName = payload.name.trim()
    if (cleanName.isEmpty() || cleanName.length > UabScriptLimits.MAX_NAME_LENGTH) {
      return AppResult.Failure(
        UabError.Validation("Imported script name must be 1..${UabScriptLimits.MAX_NAME_LENGTH} characters.")
      )
    }
    if (payload.description.length > UabScriptLimits.MAX_DESCRIPTION_LENGTH) {
      return AppResult.Failure(
        UabError.Validation("Imported script description exceeds ${UabScriptLimits.MAX_DESCRIPTION_LENGTH} characters.")
      )
    }

    for (inputParam in payload.inputParameters) {
      val nameErr = UabScriptSecurityGuard.validateIdentifierName(inputParam, "input parameter")
      if (nameErr != null) {
        return AppResult.Failure(UabError.Validation(nameErr.message))
      }
    }

    for (mapping in payload.outputMappings) {
      val outKeyErr = UabScriptSecurityGuard.validateIdentifierName(mapping.scriptOutputKey, "script output key")
      if (outKeyErr != null) {
        return AppResult.Failure(UabError.Validation(outKeyErr.message))
      }
      val targetErr = UabScriptSecurityGuard.validateIdentifierName(mapping.targetVariableName, "target variable name")
      if (targetErr != null) {
        return AppResult.Failure(UabError.Validation(targetErr.message))
      }
    }

    val staticValidation = UabScriptValidator.validateSource(
      sourceCode = payload.sourceCode,
      declaredInputs = payload.inputParameters,
    )
    if (!staticValidation.isValid) {
      val firstErr = staticValidation.errors.first()
      return AppResult.Failure(
        UabError.Validation(
          "Imported script failed static validation (${firstErr.code} at L${firstErr.line}:C${firstErr.column}): ${firstErr.message}"
        )
      )
    }

    val now = System.currentTimeMillis()
    val computedFingerprint = ScriptDefinition.computeSourceFingerprint(
      sourceCode = payload.sourceCode,
      inputParameters = payload.inputParameters,
      outputMappings = payload.outputMappings,
    )

    val definition = ScriptDefinition(
      id = if (assignNewId || payload.id.isBlank()) UUID.randomUUID().toString() else payload.id,
      name = cleanName,
      description = payload.description.trim(),
      profileId = targetProfileId,
      sourceCode = payload.sourceCode,
      inputParameters = payload.inputParameters.distinct(),
      outputMappings = payload.outputMappings,
      schemaVersion = UabScriptVersion.CURRENT_SCHEMA_VERSION,
      revision = 1,
      isValid = true,
      sourceFingerprint = computedFingerprint,
      createdAtMillis = now,
      updatedAtMillis = now,
    )
    return AppResult.Success(definition)
  }

  fun serializeActionPayload(payload: ScriptActionExecutionPayload): String =
    compactJson.encodeToString(payload)

  fun deserializeActionPayload(raw: String?): AppResult<ScriptActionExecutionPayload> {
    if (raw.isNullOrBlank()) {
      return AppResult.Failure(UabError.Validation("EXECUTE_SCRIPT action payload is missing."))
    }
    return runCatching {
      compactJson.decodeFromString<ScriptActionExecutionPayload>(raw)
    }.fold(
      onSuccess = { decoded ->
        if (decoded.scriptId.isBlank()) {
          AppResult.Failure(UabError.Validation("EXECUTE_SCRIPT action payload requires a non-blank scriptId."))
        } else if (decoded.expectedRevision < 1) {
          AppResult.Failure(UabError.Validation("EXECUTE_SCRIPT action payload requires expectedRevision >= 1."))
        } else {
          AppResult.Success(decoded)
        }
      },
      onFailure = { e ->
        AppResult.Failure(UabError.Validation("Malformed EXECUTE_SCRIPT action payload: ${e.message}"))
      },
    )
  }

  fun serializeInputParameters(params: List<String>): String =
    compactJson.encodeToString(params)

  fun deserializeInputParameters(raw: String): List<String> =
    runCatching { compactJson.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())

  fun serializeOutputMappings(mappings: List<ScriptOutputMapping>): String =
    compactJson.encodeToString(mappings)

  fun deserializeOutputMappings(raw: String): List<ScriptOutputMapping> =
    runCatching { compactJson.decodeFromString<List<ScriptOutputMapping>>(raw) }.getOrDefault(emptyList())

  companion object {
    private val EXTERNAL_IMPORT_REF_REGEX = Regex(
      pattern = "(?i)(https?://|file://|content://|javascript:|data:text/javascript|<script\\b|\\bimport\\s+from\\b|\\brequire\\s*\\()",
    )
  }
}
