package com.uab.automation

import com.uab.core.AppResult
import com.uab.extraction.VariableErrorCode
import com.uab.extraction.VariableManager
import com.uab.extraction.VariableResult
import com.uab.extraction.VariableScope
import com.uab.recorder.RecordedActionRecord
import com.uab.scripting.ScriptErrorCategory
import com.uab.scripting.ScriptFailurePolicy
import com.uab.scripting.ScriptOutputMapping
import com.uab.scripting.ScriptOutputScope
import com.uab.scripting.ScriptRepository
import com.uab.scripting.ScriptRuntimeOutcome
import com.uab.scripting.ScriptSerializer
import com.uab.scripting.ScriptValue
import com.uab.scripting.UabScriptInterpreter
import com.uab.scripting.UabScriptLimits
import com.uab.scripting.UabScriptSecurityGuard
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json

class ScriptExecutionAdapter(
  private val scriptRepository: ScriptRepository,
  private val variableManager: VariableManager,
  private val serializer: ScriptSerializer = ScriptSerializer(),
) {
  private val strictJson = Json { isLenient = false }

  suspend fun executeScriptStep(
    action: RecordedActionRecord,
    context: AutomationContext,
    onDiagnostic: suspend (AutomationDiagnosticEventType, AutomationDiagnosticSeverity, String) -> Unit,
  ): ActionStepOutcome {
    currentCoroutineContext().ensureActive()

    val rawPayload = action.payload.scriptExecutionPayloadJson
    val parsedPayloadRes = serializer.deserializeActionPayload(rawPayload)
    if (parsedPayloadRes is AppResult.Failure) {
      onDiagnostic(
        AutomationDiagnosticEventType.SCRIPT_EXECUTION_FAILED,
        AutomationDiagnosticSeverity.ERROR,
        "Step #${action.sequenceNumber} malformed script payload: ${parsedPayloadRes.error.message}",
      )
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.VALIDATION_ERROR,
          message = parsedPayloadRes.error.message,
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }
    val payload = (parsedPayloadRes as AppResult.Success).value

    val script = scriptRepository.getScriptById(payload.scriptId)
    if (script == null) {
      val msg = "Referenced script '${payload.scriptName.ifBlank { payload.scriptId }}' (${payload.scriptId}) was not found."
      onDiagnostic(
        AutomationDiagnosticEventType.SCRIPT_EXECUTION_FAILED,
        AutomationDiagnosticSeverity.ERROR,
        "Step #${action.sequenceNumber}: $msg",
      )
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.SCRIPT_EXECUTION_FAILED,
          message = msg,
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    // Scripts are universal app-wide assets and can execute in any active profile.

    val revisionMismatch = script.revision != payload.expectedRevision
    val fingerprintMismatch = payload.expectedFingerprint.isNotBlank() &&
      script.sourceFingerprint != payload.expectedFingerprint
    if (revisionMismatch || fingerprintMismatch) {
      val msg = "Script '${script.name}' changed since compilation (bound rev ${payload.expectedRevision}, current rev ${script.revision}). Rebind and recompile workflow before running."
      onDiagnostic(
        AutomationDiagnosticEventType.SCRIPT_EXECUTION_FAILED,
        AutomationDiagnosticSeverity.ERROR,
        "Step #${action.sequenceNumber} [SCRIPT_REVISION_MISMATCH]: $msg",
      )
      return ActionStepOutcome.Failed(
        AutomationFailure(
          category = AutomationFailureCategory.SCRIPT_REVISION_MISMATCH,
          message = msg,
          isRetryable = false,
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    val requestedInputs = (payload.inputVariables + script.inputParameters)
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .distinct()

    val inputSnapshot = LinkedHashMap<String, ScriptValue>()
    for (inputName in requestedInputs) {
      val nameErr = UabScriptSecurityGuard.validateIdentifierName(inputName, "input variable")
      if (nameErr != null) {
        onDiagnostic(
          AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
          AutomationDiagnosticSeverity.WARNING,
          "Step #${action.sequenceNumber} blocked prohibited input variable '$inputName': ${nameErr.message}",
        )
        return ActionStepOutcome.Failed(
          AutomationFailure(
            category = AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
            message = nameErr.message,
            isRetryable = false,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }

      when (val readRes = variableManager.readVariable(inputName, context.executionId, context.profileId)) {
        is VariableResult.Failure -> {
          val errMsg = "Required script input variable '$inputName' was not found for '${script.name}'."
          onDiagnostic(
            AutomationDiagnosticEventType.SCRIPT_EXECUTION_FAILED,
            AutomationDiagnosticSeverity.ERROR,
            "Step #${action.sequenceNumber}: $errMsg",
          )
          if (payload.failurePolicy == ScriptFailurePolicy.CONTINUE_WITHOUT_COMMIT) {
            return ActionStepOutcome.Succeeded(
              resolvedSelector = null,
              reidentificationOutcome = null,
              message = "Script '${script.name}' skipped committing outputs because input '$inputName' was missing (CONTINUE_WITHOUT_COMMIT).",
            )
          }
          return ActionStepOutcome.Failed(
            AutomationFailure(
              category = AutomationFailureCategory.VARIABLE_NOT_FOUND,
              message = errMsg,
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
        is VariableResult.Success -> {
          val jsonElem = runCatching { strictJson.parseToJsonElement(readRes.value.valueJson) }.getOrElse { e ->
            return ActionStepOutcome.Failed(
              AutomationFailure(
                category = AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
                message = "Input variable '$inputName' contains malformed JSON: ${e.message}",
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
          val scriptVal = ScriptValue.fromJsonElement(jsonElem).getOrElse { e ->
            return ActionStepOutcome.Failed(
              AutomationFailure(
                category = AutomationFailureCategory.VARIABLE_TYPE_MISMATCH,
                message = "Input variable '$inputName' exceeds script value limits: ${e.message}",
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
          val safetyIssue = UabScriptSecurityGuard.validateRuntimeValue(scriptVal)
          if (safetyIssue != null) {
            onDiagnostic(
              AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
              AutomationDiagnosticSeverity.WARNING,
              "Step #${action.sequenceNumber} blocked sensitive value in input variable '$inputName'.",
            )
            return ActionStepOutcome.Failed(
              AutomationFailure(
                category = AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
                message = "Input variable '$inputName' rejected: ${safetyIssue.message}",
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
          inputSnapshot[inputName] = scriptVal
        }
      }
    }

    onDiagnostic(
      AutomationDiagnosticEventType.SCRIPT_EXECUTION_STARTED,
      AutomationDiagnosticSeverity.INFO,
      "Step #${action.sequenceNumber} starting sandboxed script '${script.name}' rev ${script.revision} (inputs=${inputSnapshot.keys.joinToString(",")}).",
    )

    val outcome = UabScriptInterpreter.execute(
      sourceCode = script.sourceCode,
      inputSnapshot = inputSnapshot,
      maxExecutionMillis = UabScriptLimits.MAX_EXECUTION_TIME_MILLIS,
    )

    // Ensure coroutine has not been cancelled before committing any outputs
    currentCoroutineContext().ensureActive()

    when (outcome) {
      is ScriptRuntimeOutcome.Failed -> {
        val issue = outcome.issue
        val formattedMsg = "Script '${script.name}' failed [${issue.code} at L${issue.line}:C${issue.column}]: ${issue.message}"
        onDiagnostic(
          AutomationDiagnosticEventType.SCRIPT_EXECUTION_FAILED,
          AutomationDiagnosticSeverity.ERROR,
          "Step #${action.sequenceNumber}: $formattedMsg (instructions=${outcome.instructionCount}, loops=${outcome.totalLoopIterations}, ${outcome.durationMillis}ms).",
        )
        if (issue.category == ScriptErrorCategory.SENSITIVE_DATA_BLOCKED ||
          issue.category == ScriptErrorCategory.PROHIBITED_CONSTRUCT
        ) {
          onDiagnostic(
            AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
            AutomationDiagnosticSeverity.WARNING,
            "SENSITIVE_FIELD_BLOCKED | executionId=${context.executionId} | step=${action.sequenceNumber} | script=${script.id}",
          )
          return ActionStepOutcome.Failed(
            AutomationFailure(
              category = if (issue.category == ScriptErrorCategory.SENSITIVE_DATA_BLOCKED) {
                AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED
              } else {
                AutomationFailureCategory.SECURITY_RESTRICTION
              },
              message = formattedMsg,
              isRetryable = false,
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }

        if (payload.failurePolicy == ScriptFailurePolicy.CONTINUE_WITHOUT_COMMIT &&
          issue.category != ScriptErrorCategory.CANCELLED
        ) {
          return ActionStepOutcome.Succeeded(
            resolvedSelector = null,
            reidentificationOutcome = null,
            message = "$formattedMsg (continued without committing outputs per CONTINUE_WITHOUT_COMMIT policy).",
          )
        }

        val failureCat = when (issue.category) {
          ScriptErrorCategory.EXECUTION_TIMEOUT -> AutomationFailureCategory.TIMEOUT
          ScriptErrorCategory.CANCELLED -> AutomationFailureCategory.USER_CANCELLED
          else -> AutomationFailureCategory.SCRIPT_EXECUTION_FAILED
        }
        return ActionStepOutcome.Failed(
          AutomationFailure(
            category = failureCat,
            message = formattedMsg,
            isRetryable = false,
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }

      is ScriptRuntimeOutcome.Succeeded -> {
        val activeMappings: List<ScriptOutputMapping> = if (payload.outputMappings.isNotEmpty()) {
          payload.outputMappings
        } else if (script.outputMappings.isNotEmpty()) {
          script.outputMappings
        } else {
          outcome.outputs.keys.map { outKey ->
            ScriptOutputMapping(
              scriptOutputKey = outKey,
              targetVariableName = outKey,
              targetScope = ScriptOutputScope.EXECUTION,
            )
          }
        }

        // Phase 1: Stage & pre-validate ALL mapped outputs before writing ANY variable to Room (atomic commit guarantee)
        data class StagedOutputCommit(
          val targetVariableName: String,
          val targetScope: ScriptOutputScope,
          val canonicalJson: String,
        )

        val stagedCommits = ArrayList<StagedOutputCommit>(activeMappings.size)
        for (mapping in activeMappings) {
          val outKey = mapping.scriptOutputKey.trim()
          val targetVar = mapping.targetVariableName.trim()
          val outValue = outcome.outputs[outKey]
          if (outValue == null) {
            val missingMsg = "Script '${script.name}' did not produce declared output key '$outKey' (mapped to '$targetVar')."
            onDiagnostic(
              AutomationDiagnosticEventType.SCRIPT_EXECUTION_FAILED,
              AutomationDiagnosticSeverity.ERROR,
              "Step #${action.sequenceNumber}: $missingMsg",
            )
            if (payload.failurePolicy == ScriptFailurePolicy.CONTINUE_WITHOUT_COMMIT) {
              return ActionStepOutcome.Succeeded(
                resolvedSelector = null,
                reidentificationOutcome = null,
                message = "$missingMsg (zero outputs committed per CONTINUE_WITHOUT_COMMIT).",
              )
            }
            return ActionStepOutcome.Failed(
              AutomationFailure(
                category = AutomationFailureCategory.SCRIPT_EXECUTION_FAILED,
                message = missingMsg,
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }

          val valSafety = UabScriptSecurityGuard.validateRuntimeValue(outValue)
          if (valSafety != null) {
            onDiagnostic(
              AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
              AutomationDiagnosticSeverity.WARNING,
              "Step #${action.sequenceNumber} blocked sensitive output '$outKey -> $targetVar': ${valSafety.message}",
            )
            return ActionStepOutcome.Failed(
              AutomationFailure(
                category = AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED,
                message = "Script output '$outKey' rejected: ${valSafety.message}",
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }

          val canonicalJson = outValue.toCanonicalJsonString()
          val varScope = if (mapping.targetScope == ScriptOutputScope.PERSISTENT) {
            VariableScope.USER_DEFINED
          } else {
            VariableScope.EXECUTION
          }
          when (
            val candidateCheck = variableManager.validateCandidateValue(
              name = targetVar,
              valueJson = canonicalJson,
              scope = varScope,
              executionId = context.executionId,
            )
          ) {
            is VariableResult.Failure -> {
              val isSens = candidateCheck.code == VariableErrorCode.SENSITIVE_VALUE_REJECTED
              if (isSens) {
                onDiagnostic(
                  AutomationDiagnosticEventType.SENSITIVE_FIELD_BLOCKED,
                  AutomationDiagnosticSeverity.WARNING,
                  "SENSITIVE_FIELD_BLOCKED | executionId=${context.executionId} | step=${action.sequenceNumber} | var=$targetVar",
                )
              }
              return ActionStepOutcome.Failed(
                AutomationFailure(
                  category = if (isSens) AutomationFailureCategory.SENSITIVE_FIELD_BLOCKED else AutomationFailureCategory.SCRIPT_EXECUTION_FAILED,
                  message = candidateCheck.message,
                  isRetryable = false,
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            is VariableResult.Success -> {
              stagedCommits.add(
                StagedOutputCommit(
                  targetVariableName = targetVar,
                  targetScope = mapping.targetScope,
                  canonicalJson = canonicalJson,
                )
              )
            }
          }
        }

        // Check cancellation one last time right before committing pre-validated staged outputs
        currentCoroutineContext().ensureActive()

        // Phase 2: Commit pre-validated outputs
        for (commit in stagedCommits) {
          val writeRes = when (commit.targetScope) {
            ScriptOutputScope.EXECUTION -> variableManager.setExecutionVariable(
              executionId = context.executionId,
              profileId = context.profileId,
              name = commit.targetVariableName,
              valueJson = commit.canonicalJson,
              scope = VariableScope.EXECUTION,
              source = "script:${script.id}:rev${script.revision}",
              description = "Script '${script.name}' rev ${script.revision} output",
            )
            ScriptOutputScope.PERSISTENT -> variableManager.setPersistentVariable(
              profileId = context.profileId,
              name = commit.targetVariableName,
              valueJson = commit.canonicalJson,
              source = "script:${script.id}:rev${script.revision}",
              description = "Script '${script.name}' rev ${script.revision} persistent output",
            )
          }
          if (writeRes is VariableResult.Failure) {
            return ActionStepOutcome.Failed(
              AutomationFailure(
                category = AutomationFailureCategory.SCRIPT_EXECUTION_FAILED,
                message = writeRes.message,
                isRetryable = false,
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
        }

        val committedNames = stagedCommits.joinToString(", ") { "${it.targetVariableName} (${it.targetScope.name})" }
        onDiagnostic(
          AutomationDiagnosticEventType.SCRIPT_EXECUTION_COMPLETED,
          AutomationDiagnosticSeverity.INFO,
          "Step #${action.sequenceNumber} script '${script.name}' rev ${script.revision} succeeded in ${outcome.durationMillis}ms (${outcome.instructionCount} instructions, ${outcome.totalLoopIterations} loop iterations, committed=[$committedNames]).",
        )
        return ActionStepOutcome.Succeeded(
          resolvedSelector = null,
          reidentificationOutcome = null,
          message = "Executed script '${script.name}' rev ${script.revision} (${stagedCommits.size} output(s) committed in ${outcome.durationMillis}ms).",
        )
      }
    }
  }
}
