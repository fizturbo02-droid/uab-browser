package com.uab.scripting

import com.uab.core.AppResult
import com.uab.core.UabError
import kotlinx.serialization.json.JsonObject

data class ScriptPolicy(
  val allowDomReads: Boolean = false,
  val allowDomMutations: Boolean = false,
  val maxExecutionMillis: Long = UabScriptLimits.MAX_EXECUTION_TIME_MILLIS,
  val exposeAndroidApis: Boolean = false,
  val exposeAuthSecrets: Boolean = false,
)

data class ScriptExecutionRequest(
  val scriptBody: String,
  val variables: Map<String, String> = emptyMap(),
  val policy: ScriptPolicy = ScriptPolicy(),
)

data class ScriptExecutionResult(
  val outputJson: String,
  val durationMillis: Long,
)

interface ScriptingEngine {
  suspend fun execute(request: ScriptExecutionRequest): AppResult<ScriptExecutionResult>
}

class SandboxedUabScriptingEngine : ScriptingEngine {

  override suspend fun execute(request: ScriptExecutionRequest): AppResult<ScriptExecutionResult> {
    if (request.policy.exposeAndroidApis || request.policy.exposeAuthSecrets || request.policy.allowDomMutations) {
      return AppResult.Failure(
        UabError.Validation("UAB Script sandbox forbids Android APIs, auth secrets, and direct DOM mutations.")
      )
    }

    val inputs = LinkedHashMap<String, ScriptValue>()
    for ((k, v) in request.variables) {
      val nameErr = UabScriptSecurityGuard.validateIdentifierName(k, "input variable")
      if (nameErr != null) {
        return AppResult.Failure(UabError.Validation(nameErr.message))
      }
      val strVal = ScriptValue.StringVal(v)
      val valErr = UabScriptSecurityGuard.validateRuntimeValue(strVal)
      if (valErr != null) {
        return AppResult.Failure(UabError.Validation(valErr.message))
      }
      inputs[k] = strVal
    }

    val effectiveTimeout = request.policy.maxExecutionMillis.coerceIn(1L, UabScriptLimits.MAX_EXECUTION_TIME_MILLIS)
    return when (
      val outcome = UabScriptInterpreter.execute(
        sourceCode = request.scriptBody,
        inputSnapshot = inputs,
        maxExecutionMillis = effectiveTimeout,
      )
    ) {
      is ScriptRuntimeOutcome.Succeeded -> {
        val jsonObj = JsonObject(outcome.outputs.mapValues { (_, v) -> v.toJsonElement() })
        AppResult.Success(
          ScriptExecutionResult(
            outputJson = jsonObj.toString(),
            durationMillis = outcome.durationMillis,
          )
        )
      }
      is ScriptRuntimeOutcome.Failed -> {
        val issue = outcome.issue
        AppResult.Failure(
          UabError.Validation("${issue.code} (L${issue.line}:C${issue.column}): ${issue.message}")
        )
      }
    }
  }
}
