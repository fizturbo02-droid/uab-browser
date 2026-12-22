package com.uab.automation

import com.uab.conditions.ConditionExecutionPlanner
import com.uab.conditions.ConditionalPlanResult
import com.uab.core.AppResult
import com.uab.core.UrlNormalizer
import com.uab.extraction.ExtractionSanitizer
import com.uab.inspector.SelectorType
import com.uab.profiles.ProfileManager
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecorderSensitiveDataGuard
import com.uab.recorder.RecordingBlockIntegrityValidator
import com.uab.recorder.RecordingDraft
import com.uab.recorder.RecordingValidator
import com.uab.recorder.SensitiveFieldCategory
import com.uab.workflow.WorkflowSerializer
import com.uab.workflow.WorkflowVariableOperationType

data class ConsequentialAssessment(
  val requiresConfirmation: Boolean,
  val category: ConsequentialActionCategory = if (requiresConfirmation) {
    ConsequentialActionCategory.UNKNOWN_CONSEQUENTIAL
  } else {
    ConsequentialActionCategory.ORDINARY_INTERACTION
  },
  val title: String = "",
  val explanation: String = "",
  val riskReasons: List<String> = emptyList(),
  val formTargetHost: String? = null,
  val destinationUrl: String? = formTargetHost,
)

/**
 * Enforces Milestone 5 safety boundaries:
 * - Pre-execution recording integrity & environment validation (never silently repairs malformed data).
 * - Per-action profile / tab / WebView instance ownership verification.
 * - Sensitive input rejection (passwords, cards, CVV, auth tokens).
 * - Consequential action detection (FORM_SUBMIT, checkout/payment/delete/account mutations).
 * - CAPTCHA / MFA / anti-bot challenge detection (refuses bypass, reports explicit restriction).
 */
class AutomationSafetyGuard(
  private val profileManager: ProfileManager,
) {
  companion object {
    private val CONSEQUENTIAL_KEYWORDS = listOf(
      "buy", "purchase", "checkout", "pay", "payment", "place order", "complete order",
      "confirm order", "subscribe", "donate", "transfer", "wire", "withdraw",
      "delete", "remove account", "close account", "deactivate", "terminate",
      "revoke", "reset password", "change password", "send", "publish", "submit",
      "post", "confirm", "authorize", "approve", "grant", "sign out", "logout",
    )
  }

  fun resolveEffectiveStartUrl(draft: RecordingDraft): String {
    val explicit = draft.startUrl.trim()
    if (UrlNormalizer.isValidHttpOrHttpsUrl(explicit)) {
      return explicit
    }
    val firstType = draft.actions.firstOrNull()?.actionType
    if (
      firstType == RecordedActionType.SWITCH_PROFILE ||
      firstType == RecordedActionType.SWITCH_TAB ||
      firstType == RecordedActionType.OPEN_BOOKMARK ||
      firstType == RecordedActionType.NAVIGATE_URL
    ) {
      return ""
    }
    return draft.actions
      .firstOrNull { UrlNormalizer.isValidHttpOrHttpsUrl(it.payload.pageUrl) }
      ?.payload
      ?.pageUrl
      ?.trim()
      .orEmpty()
  }

  suspend fun validateRecordingForExecution(
    draft: RecordingDraft?,
    recordingId: String,
    activeProfileId: String,
    activeTabId: String?,
    port: AutomationWebViewPort?,
    config: AutomationExecutionConfig,
    canOpenStartUrlInBrowser: Boolean = false,
  ): RecordingExecutionValidationReport {
    val issues = mutableListOf<AutomationValidationIssue>()
    val consequentialSteps = mutableListOf<Int>()

    if (draft == null) {
      issues.add(
        AutomationValidationIssue(
          code = "RECORDING_NOT_FOUND",
          message = "Recording ($recordingId) does not exist or could not be loaded.",
        )
      )
      return RecordingExecutionValidationReport(
        recordingId = recordingId,
        profileId = activeProfileId,
        tabId = activeTabId,
        issues = issues,
      )
    }

    if (draft.actions.isEmpty()) {
      issues.add(
        AutomationValidationIssue(
          code = "RECORDING_EMPTY",
          message = "Recording \"${draft.name}\" contains no actions to execute.",
        )
      )
    }

    // Universal automation execution: validate that an active browser profile is available
    // (automations are stored app-wide and can run in any profile).
    if (activeProfileId.isBlank()) {
      issues.add(
        AutomationValidationIssue(
          code = "PROFILE_UNAVAILABLE",
          message = "No active browser profile is selected.",
        )
      )
    } else if (profileManager.getProfile(activeProfileId) == null) {
      issues.add(
        AutomationValidationIssue(
          code = "PROFILE_UNAVAILABLE",
          message = "Active browser profile ($activeProfileId) is unavailable.",
        )
      )
    }

    val effectiveStartUrl = resolveEffectiveStartUrl(draft)
    val safeStartUrl = RecorderSensitiveDataGuard.sanitizeUrl(effectiveStartUrl)
    val canAutoNavigate = effectiveStartUrl.isNotBlank() &&
      (port?.supportsNavigation == true || canOpenStartUrlInBrowser)
    val firstActionStartsHostFlow = draft.actions.firstOrNull()?.actionType in setOf(
      RecordedActionType.NAVIGATE_URL,
      RecordedActionType.OPEN_BOOKMARK,
      RecordedActionType.SWITCH_PROFILE,
      RecordedActionType.SWITCH_TAB,
      RecordedActionType.BROWSER_ACTION,
      RecordedActionType.WAIT_DELAY,
      RecordedActionType.SET_VARIABLE,
      RecordedActionType.COMMENT,
    )

    // Tab & WebView availability check
    if (activeTabId.isNullOrBlank()) {
      issues.add(
        AutomationValidationIssue(
          code = "NO_ACTIVE_TAB",
          message = "No active browser tab is available in the selected profile.",
        )
      )
    }
    if (port == null || port.isDestroyed) {
      if (canOpenStartUrlInBrowser && effectiveStartUrl.isNotBlank() && !activeTabId.isNullOrBlank()) {
        issues.add(
          AutomationValidationIssue(
            code = "START_URL_AUTO_NAVIGATION",
            message = "Will open $safeStartUrl in the browser before executing Step #1.",
            isBlocking = false,
          )
        )
      } else if (canOpenStartUrlInBrowser && firstActionStartsHostFlow && !activeTabId.isNullOrBlank()) {
        // Starts safely on Start Page when Step #1 itself navigates/switches profile/opens bookmark.
      } else {
        issues.add(
          AutomationValidationIssue(
            code = "WEBVIEW_UNAVAILABLE",
            message = "No active webpage WebView is mounted. Open a website in the browser or set a Start Website Address first.",
          )
        )
      }
    } else {
      if (activeProfileId.isNotBlank() && port.profileId != activeProfileId) {
        issues.add(
          AutomationValidationIssue(
            code = "TAB_PROFILE_OWNERSHIP_MISMATCH",
            message = "Selected tab belongs to profile (${port.profileId}) rather than active profile ($activeProfileId).",
          )
        )
      }
      if (!activeTabId.isNullOrBlank() && port.tabId != activeTabId) {
        issues.add(
          AutomationValidationIssue(
            code = "TAB_MISMATCH",
            message = "Execution port tab (${port.tabId}) does not match selected tab ($activeTabId).",
          )
        )
      }
      if (port.currentUrl.isBlank() || port.currentUrl == UrlNormalizer.INTERNAL_HOME_URL) {
        if (canAutoNavigate) {
          issues.add(
            AutomationValidationIssue(
              code = "START_URL_AUTO_NAVIGATION",
              message = "Will open $safeStartUrl before executing Step #1.",
              isBlocking = false,
            )
          )
        } else if (canOpenStartUrlInBrowser && firstActionStartsHostFlow) {
          // Step #1 initiates navigation or profile/tab switch cleanly.
        } else {
          issues.add(
            AutomationValidationIssue(
              code = "INTERNAL_HOME_PAGE",
              message = "Cannot execute automation on the UAB Start Page. Navigate to a website first.",
            )
          )
        }
      } else if (canAutoNavigate && !UrlNormalizer.isSameNavigationTarget(port.currentUrl, effectiveStartUrl)) {
        issues.add(
          AutomationValidationIssue(
            code = "START_URL_AUTO_NAVIGATION",
            message = "Will navigate to $safeStartUrl before executing Step #1.",
            isBlocking = false,
          )
        )
      }
      if (!port.isJavaScriptEnabled) {
        issues.add(
          AutomationValidationIssue(
            code = "JAVASCRIPT_DISABLED",
            message = "JavaScript is disabled in Settings. Enable JavaScript to resolve and execute actions.",
          )
        )
      }
    }

    // Validate sequence numbers strictly (do NOT silently repair!)
    val seenSeq = mutableSetOf<Int>()
    draft.actions.forEachIndexed { index, action ->
      val expectedSeq = index + 1
      if (action.sequenceNumber != expectedSeq || !seenSeq.add(action.sequenceNumber)) {
        issues.add(
          AutomationValidationIssue(
            code = "INVALID_SEQUENCE_NUMBER",
            message = "Step at position $expectedSeq has invalid or duplicate sequence number (${action.sequenceNumber}).",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }

      // Schema version validation
      if (action.payload.schemaVersion <= 0 || action.payload.schemaVersion > RecordedActionPayload.CURRENT_SCHEMA_VERSION) {
        issues.add(
          AutomationValidationIssue(
            code = "UNSUPPORTED_PAYLOAD_SCHEMA",
            message = "Step #${action.sequenceNumber} uses unsupported payload schema version ${action.payload.schemaVersion}.",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }
      if (action.target.schemaVersion <= 0 || action.target.schemaVersion > RecordedTargetMetadata.CURRENT_SCHEMA_VERSION) {
        issues.add(
          AutomationValidationIssue(
            code = "UNSUPPORTED_TARGET_SCHEMA",
            message = "Step #${action.sequenceNumber} uses unsupported target metadata schema version ${action.target.schemaVersion}.",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }

      // Base recorder validator check
      val baseValidation = RecordingValidator.validateAction(action)
      if (baseValidation is com.uab.core.AppResult.Failure) {
        issues.add(
          AutomationValidationIssue(
            code = "MALFORMED_ACTION",
            message = "Step #${action.sequenceNumber}: ${baseValidation.error.message}",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }

      validateActionTargetAndPayload(action, config, issues)

      val consequential = assessConsequentialAction(action, formActionHost = action.payload.formAction, hasSensitiveFormFields = action.target.isSensitiveField)
      if (consequential.requiresConfirmation) {
        consequentialSteps.add(action.sequenceNumber)
        issues.add(
          AutomationValidationIssue(
            code = "CONSEQUENTIAL_STEP_CONFIRMATION",
            message = "Step #${action.sequenceNumber} (${action.actionType.displayName}) will pause for explicit user confirmation at execution time.",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
            isBlocking = false,
          )
        )
      }
    }

    // Validate conditional block pairing and semantic ASTs across the full recording
    when (val planRes = ConditionExecutionPlanner.validateAndPlan(draft.actions)) {
      is ConditionalPlanResult.Invalid -> {
        planRes.issues.forEach { cIssue ->
          issues.add(
            AutomationValidationIssue(
              code = cIssue.code,
              message = cIssue.message,
              actionId = cIssue.actionId,
              sequenceNumber = cIssue.sequenceNumber,
              isBlocking = true,
            )
          )
        }
      }
      is ConditionalPlanResult.Valid -> Unit
    }

    // Validate unified IF/LOOP block pairing & nesting integrity
    when (val blockRes = RecordingBlockIntegrityValidator.validate(draft.actions)) {
      is AppResult.Failure -> {
        issues.add(
          AutomationValidationIssue(
            code = "INVALID_CONTROL_FLOW_BLOCK",
            message = blockRes.error.message,
            isBlocking = true,
          )
        )
      }
      is AppResult.Success -> Unit
    }

    // Validate that every GOTO_LABEL references a defined LABEL in the recording
    val definedLabels = draft.actions
      .filter { it.actionType == RecordedActionType.LABEL }
      .mapNotNull { it.payload.labelName?.trim()?.lowercase()?.takeIf(String::isNotBlank) }
      .toSet()
    draft.actions
      .filter { it.actionType == RecordedActionType.GOTO_LABEL }
      .forEach { gotoAction ->
        val target = gotoAction.payload.targetLabelName?.trim().orEmpty()
        if (target.isNotEmpty() && target.lowercase() !in definedLabels) {
          issues.add(
            AutomationValidationIssue(
              code = "MISSING_TARGET_LABEL",
              message = "Step #${gotoAction.sequenceNumber} (Go to Label) references unknown label '$target'. Add a matching Label step first.",
              actionId = gotoAction.id,
              sequenceNumber = gotoAction.sequenceNumber,
              isBlocking = true,
            )
          )
        }
      }

    // Validate DO_JOB does not directly self-call
    draft.actions
      .filter { it.actionType == RecordedActionType.DO_JOB }
      .forEach { jobAction ->
        if (jobAction.payload.jobRecordingId?.trim() == draft.id) {
          issues.add(
            AutomationValidationIssue(
              code = "CYCLIC_DO_JOB",
              message = "Step #${jobAction.sequenceNumber} (Do Job) cannot directly call the same recording.",
              actionId = jobAction.id,
              sequenceNumber = jobAction.sequenceNumber,
              isBlocking = true,
            )
          )
        }
      }

    return RecordingExecutionValidationReport(
      recordingId = draft.id,
      recordingName = draft.name,
      profileId = activeProfileId.ifBlank { draft.profileId },
      tabId = activeTabId,
      actionCount = draft.actions.size,
      issues = issues,
      consequentialStepNumbers = consequentialSteps,
    )
  }

  private fun validateActionTargetAndPayload(
    action: RecordedActionRecord,
    config: AutomationExecutionConfig,
    issues: MutableList<AutomationValidationIssue>,
  ) {
    val requiresTarget = action.actionType != RecordedActionType.SCROLL &&
      action.actionType != RecordedActionType.EXTRACT_DATA &&
      action.actionType != RecordedActionType.SET_VARIABLE &&
      action.actionType != RecordedActionType.EXECUTE_SCRIPT &&
      action.actionType != RecordedActionType.VISUAL_CLICK &&
      action.actionType != RecordedActionType.KEY_PRESS &&
      !(action.actionType == RecordedActionType.WAIT_FOR_ELEMENT && !action.payload.waitRequiresDomSelector()) &&
      !action.actionType.isFlowControlOrUtility()
    val candidates = action.target.allCandidateSelectors().filter {
      it.type != SelectorType.SEMANTIC && it.type != SelectorType.ACCESSIBLE_NAME
    }

    if (requiresTarget && candidates.isEmpty()) {
      issues.add(
        AutomationValidationIssue(
          code = "MISSING_TARGET_SELECTOR",
          message = "Step #${action.sequenceNumber} (${action.actionType.displayName}) has no executable CSS, ID, XPath, or Shadow selector.",
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    candidates.forEach { selector ->
      if (!isSelectorStructurallyValid(selector.type, selector.value)) {
        issues.add(
          AutomationValidationIssue(
            code = "INVALID_SELECTOR_SYNTAX",
            message = "Step #${action.sequenceNumber} contains a malformed ${selector.type.name} selector.",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }
    }

    when (action.actionType) {
      RecordedActionType.INPUT, RecordedActionType.TEXT_CHANGE -> {
        val sensitiveCategory = classifySensitiveAction(action)
        if (sensitiveCategory != null) {
          issues.add(
            AutomationValidationIssue(
              code = "SENSITIVE_INPUT_REJECTED",
              message = "Step #${action.sequenceNumber} targets a protected sensitive field (${sensitiveCategory.displayName}); automated entry into sensitive fields is always blocked.",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        } else if (action.payload.isValueRedacted || action.payload.inputText == null) {
          issues.add(
            AutomationValidationIssue(
              code = "MISSING_TEXT_PAYLOAD",
              message = "Step #${action.sequenceNumber} (${action.actionType.displayName}) has no non-redacted text payload.",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
      }
      RecordedActionType.SELECT_OPTION -> {
        if (action.payload.selectedOptionValue.isNullOrBlank() && action.payload.selectedOptionLabel.isNullOrBlank()) {
          issues.add(
            AutomationValidationIssue(
              code = "MISSING_SELECT_OPTION",
              message = "Step #${action.sequenceNumber} (Select Option) requires a recorded option value or label.",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
      }
      RecordedActionType.CHECKBOX_CHANGE -> {
        if (action.payload.checkedState == null) {
          issues.add(
            AutomationValidationIssue(
              code = "MISSING_CHECKBOX_STATE",
              message = "Step #${action.sequenceNumber} (Checkbox Change) requires a desired checked state.",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
      }
      RecordedActionType.SCROLL -> {
        val hasTarget = candidates.isNotEmpty()
        val hasDelta = action.payload.scrollDeltaX != null || action.payload.scrollDeltaY != null
        val hasPos = action.payload.scrollTargetX != null || action.payload.scrollTargetY != null
        if (!hasTarget && !hasDelta && !hasPos) {
          issues.add(
            AutomationValidationIssue(
              code = "MISSING_SCROLL_PARAMS",
              message = "Step #${action.sequenceNumber} (Scroll) requires a target element, scroll delta, or scroll position.",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
      }
      RecordedActionType.WAIT_FOR_ELEMENT -> {
        val rawWaitJson = action.payload.waitConditionConfigJson
        if (!rawWaitJson.isNullOrBlank()) {
          val parsedWait = WaitAndRecoveryCodec.decodeWaitConfig(rawWaitJson)
          if (parsedWait == null) {
            issues.add(
              AutomationValidationIssue(
                code = "INVALID_WAIT_CONDITION",
                message = "Step #${action.sequenceNumber} has unreadable waitConditionConfigJson.",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          } else {
            val effectiveWait = if (
              parsedWait.conditionType == AdvancedWaitConditionType.VISUAL_TARGET_READY &&
              parsedWait.expectedText.isBlank() &&
              !action.payload.visualSelectorJson.isNullOrBlank()
            ) {
              val vs = runCatching {
                kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                  .decodeFromString<com.uab.visual.VisualActionPayload>(action.payload.visualSelectorJson!!)
              }.getOrNull()
              if (vs != null && vs.selector.expectedText.isNotBlank()) {
                parsedWait.copy(expectedText = vs.selector.expectedText)
              } else parsedWait
            } else parsedWait

            effectiveWait.validate()?.let { err ->
              issues.add(
                AutomationValidationIssue(
                  code = "INVALID_WAIT_CONDITION",
                  message = "Step #${action.sequenceNumber}: $err",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            com.uab.visual.VisualSafetyClassifier.detectCaptchaBlockReason(
              effectiveWait.expectedText,
              effectiveWait.expectedUrlContains,
            )?.let { reason ->
              issues.add(
                AutomationValidationIssue(
                  code = "CAPTCHA_AUTOMATION_PROHIBITED",
                  message = "Step #${action.sequenceNumber}: $reason",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            if (WorkflowSerializer.containsProhibitedSecrets(rawWaitJson)) {
              issues.add(
                AutomationValidationIssue(
                  code = "SENSITIVE_INPUT_REJECTED",
                  message = "Step #${action.sequenceNumber} wait condition payload contains prohibited sensitive tokens.",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
          }
        } else {
          val timeout = action.payload.waitTimeoutMillis ?: 15_000L
          if (timeout !in 250L..120_000L) {
            issues.add(
              AutomationValidationIssue(
                code = "INVALID_WAIT_TIMEOUT",
                message = "Step #${action.sequenceNumber} wait timeout ($timeout ms) is outside the valid range (250–120,000 ms).",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
        }
      }
      RecordedActionType.EXTRACT_DATA -> {
        if (action.payload.extractionDefinitionId.isNullOrBlank()) {
          issues.add(
            AutomationValidationIssue(
              code = "MISSING_EXTRACTION_DEFINITION",
              message = "Step #${action.sequenceNumber} (Extract Data) requires a valid extraction definition.",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
      }
      RecordedActionType.SET_VARIABLE -> {
        val rawOp = action.payload.variableOperationJson
        if (rawOp.isNullOrBlank()) {
          issues.add(
            AutomationValidationIssue(
              code = "MISSING_VARIABLE_OPERATION",
              message = "Step #${action.sequenceNumber} (Set Variable) is missing its variable operation payload.",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        } else {
          when (val parsed = WorkflowSerializer.deserializeVariableOperation(rawOp)) {
            is AppResult.Failure -> {
              issues.add(
                AutomationValidationIssue(
                  code = "INVALID_VARIABLE_OPERATION",
                  message = "Step #${action.sequenceNumber} variable operation is invalid: ${parsed.error.message}",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            is AppResult.Success -> {
              val op = parsed.value
              val nameCheck = ExtractionSanitizer.checkValueSafety(null, op.variableName)
              val exprCheck = ExtractionSanitizer.checkValueSafety(op.valueExpression, op.variableName)
              val srcCheck = ExtractionSanitizer.checkValueSafety(op.sourceVariablePath, null)
              if (nameCheck.isSensitive || exprCheck.isSensitive || srcCheck.isSensitive) {
                issues.add(
                  AutomationValidationIssue(
                    code = "SENSITIVE_INPUT_REJECTED",
                    message = "Step #${action.sequenceNumber} references a prohibited sensitive variable name, token, or cookie.",
                    actionId = action.id,
                    sequenceNumber = action.sequenceNumber,
                  )
                )
              } else if (op.variableName.isBlank()) {
                issues.add(
                  AutomationValidationIssue(
                    code = "INVALID_VARIABLE_OPERATION",
                    message = "Step #${action.sequenceNumber} requires a target variable name.",
                    actionId = action.id,
                    sequenceNumber = action.sequenceNumber,
                  )
                )
              } else if (op.operation == WorkflowVariableOperationType.INCREMENT &&
                op.incrementBy.toDoubleOrNull()?.isFinite() != true
              ) {
                issues.add(
                  AutomationValidationIssue(
                    code = "INVALID_VARIABLE_OPERATION",
                    message = "Step #${action.sequenceNumber} INCREMENT operation requires a finite number.",
                    actionId = action.id,
                    sequenceNumber = action.sequenceNumber,
                  )
                )
              } else if (op.operation == WorkflowVariableOperationType.COPY &&
                op.sourceVariablePath.isBlank()
              ) {
                issues.add(
                  AutomationValidationIssue(
                    code = "INVALID_VARIABLE_OPERATION",
                    message = "Step #${action.sequenceNumber} COPY operation requires a source variable path.",
                    actionId = action.id,
                    sequenceNumber = action.sequenceNumber,
                  )
                )
              }
            }
          }
        }
      }
      RecordedActionType.EXECUTE_SCRIPT -> {
        val rawScriptPayload = action.payload.scriptExecutionPayloadJson
        if (rawScriptPayload.isNullOrBlank()) {
          issues.add(
            AutomationValidationIssue(
              code = "MISSING_SCRIPT_PAYLOAD",
              message = "Step #${action.sequenceNumber} (Execute Script) is missing its script execution payload.",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        } else {
          when (val parsed = com.uab.scripting.ScriptSerializer().deserializeActionPayload(rawScriptPayload)) {
            is AppResult.Failure -> {
              issues.add(
                AutomationValidationIssue(
                  code = "INVALID_SCRIPT_PAYLOAD",
                  message = "Step #${action.sequenceNumber} script payload is invalid: ${parsed.error.message}",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            is AppResult.Success -> {
              val payload = parsed.value
              if (WorkflowSerializer.containsProhibitedSecrets(rawScriptPayload)) {
                issues.add(
                  AutomationValidationIssue(
                    code = "SENSITIVE_INPUT_REJECTED",
                    message = "Step #${action.sequenceNumber} script payload contains prohibited sensitive tokens.",
                    actionId = action.id,
                    sequenceNumber = action.sequenceNumber,
                  )
                )
              }
              for (inVar in payload.inputVariables) {
                if (ExtractionSanitizer.checkValueSafety(null, inVar).isSensitive) {
                  issues.add(
                    AutomationValidationIssue(
                      code = "SENSITIVE_INPUT_REJECTED",
                      message = "Step #${action.sequenceNumber} script input variable '$inVar' is blocked by sensitive-data policy.",
                      actionId = action.id,
                      sequenceNumber = action.sequenceNumber,
                    )
                  )
                }
              }
              for (mapping in payload.outputMappings) {
                if (ExtractionSanitizer.checkValueSafety(null, mapping.scriptOutputKey).isSensitive ||
                  ExtractionSanitizer.checkValueSafety(null, mapping.targetVariableName).isSensitive
                ) {
                  issues.add(
                    AutomationValidationIssue(
                      code = "SENSITIVE_INPUT_REJECTED",
                      message = "Step #${action.sequenceNumber} script output mapping '${mapping.scriptOutputKey} -> ${mapping.targetVariableName}' is blocked by sensitive-data policy.",
                      actionId = action.id,
                      sequenceNumber = action.sequenceNumber,
                    )
                  )
                }
              }
            }
          }
        }
      }
      RecordedActionType.VISUAL_CLICK -> {
        val rawVisualJson = action.payload.visualSelectorJson
        if (rawVisualJson.isNullOrBlank()) {
          issues.add(
            AutomationValidationIssue(
              code = "MISSING_VISUAL_SELECTOR",
              message = "Step #${action.sequenceNumber} (Visual Click) is missing its visual selector payload.",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        } else {
          val parsedPayload = runCatching {
            kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
              .decodeFromString<com.uab.visual.VisualActionPayload>(rawVisualJson)
          }.getOrNull()
          if (parsedPayload == null) {
            issues.add(
              AutomationValidationIssue(
                code = "INVALID_VISUAL_SELECTOR",
                message = "Step #${action.sequenceNumber} (Visual Click) contains an unreadable visual selector payload.",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          } else {
            val sel = parsedPayload.selector
            if (sel.expectedText.isBlank()) {
              issues.add(
                AutomationValidationIssue(
                  code = "INVALID_VISUAL_SELECTOR",
                  message = "Step #${action.sequenceNumber} (Visual Click) requires non-empty expected OCR text.",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            com.uab.visual.VisualSafetyClassifier.detectCaptchaBlockReason(
              sel.expectedText,
              sel.name,
              sel.anchorText,
            )?.let { reason ->
              issues.add(
                AutomationValidationIssue(
                  code = "CAPTCHA_AUTOMATION_PROHIBITED",
                  message = "Step #${action.sequenceNumber}: $reason",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
            if (WorkflowSerializer.containsProhibitedSecrets(rawVisualJson)) {
              issues.add(
                AutomationValidationIssue(
                  code = "SENSITIVE_INPUT_REJECTED",
                  message = "Step #${action.sequenceNumber} visual selector payload contains prohibited sensitive tokens.",
                  actionId = action.id,
                  sequenceNumber = action.sequenceNumber,
                )
              )
            }
          }
        }
      }
      RecordedActionType.KEY_PRESS -> {
        val sensitiveCategory = classifySensitiveAction(action)
        val rawKey = action.payload.keyName
        val safeKey = RecorderSensitiveDataGuard.sanitizeKeyName(rawKey, sensitiveCategory != null)
        if (sensitiveCategory != null && !RecorderSensitiveDataGuard.isSafeSensitiveControlKey(rawKey)) {
          issues.add(
            AutomationValidationIssue(
              code = "SENSITIVE_INPUT_REJECTED",
              message = "Step #${action.sequenceNumber} cannot send character keys to protected sensitive field (${sensitiveCategory.displayName}).",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        } else if (safeKey == null) {
          issues.add(
            AutomationValidationIssue(
              code = "INVALID_KEY_PRESS",
              message = "Step #${action.sequenceNumber} (Key Press) requires a valid key name (e.g., Enter, Backspace, Delete, Tab, Escape).",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
      }
      RecordedActionType.SWITCH_PROFILE -> {
        val mode = action.payload.resolvedProfileSwitchMode()
        val targetNum = action.payload.targetProfileNumber
        val targetId = action.payload.targetProfileId?.trim().orEmpty()
        val expr = action.payload.targetProfileNumberExpression?.trim().orEmpty()
        if (mode == com.uab.recorder.ProfileSwitchTargetMode.SPECIFIC_NUMBER &&
          (targetNum == null || targetNum < 1) &&
          targetId.isEmpty() &&
          expr.isEmpty()
        ) {
          issues.add(
            AutomationValidationIssue(
              code = "INVALID_SWITCH_PROFILE_TARGET",
              message = "Step #${action.sequenceNumber} (Switch Profile) requires a valid target profile #N, selected profile, or expression.",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
      }
      RecordedActionType.SWITCH_TAB -> {
        val mode = action.payload.resolvedTabSwitchMode()
        val targetNum = action.payload.targetTabNumber
        val expr = action.payload.targetTabNumberExpression?.trim().orEmpty()
        if (mode == com.uab.recorder.TabSwitchTargetMode.SPECIFIC_NUMBER &&
          (targetNum == null || targetNum < 1) &&
          expr.isEmpty()
        ) {
          issues.add(
            AutomationValidationIssue(
              code = "INVALID_SWITCH_TAB_TARGET",
              message = "Step #${action.sequenceNumber} (Switch Tab) requires a valid target tab #N or expression.",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
      }
      RecordedActionType.OPEN_BOOKMARK -> {
        val targetNum = action.payload.targetBookmarkNumber
        val targetId = action.payload.targetBookmarkId?.trim().orEmpty()
        val expr = action.payload.targetBookmarkNumberExpression?.trim().orEmpty()
        if ((targetNum == null || targetNum < 1) && targetId.isEmpty() && expr.isEmpty()) {
          issues.add(
            AutomationValidationIssue(
              code = "INVALID_OPEN_BOOKMARK_TARGET",
              message = "Step #${action.sequenceNumber} (Open Bookmark) requires a valid universal bookmark #N, selected bookmark, or expression.",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
      }
      RecordedActionType.CLICK,
      RecordedActionType.RADIO_CHANGE,
      RecordedActionType.FORM_SUBMIT,
      RecordedActionType.IF,
      RecordedActionType.ELSE_IF,
      RecordedActionType.ELSE,
      RecordedActionType.END_IF,
      RecordedActionType.LABEL,
      RecordedActionType.GOTO_LABEL,
      RecordedActionType.LOOP_START,
      RecordedActionType.LOOP_END,
      RecordedActionType.DO_JOB,
      RecordedActionType.WAIT_DELAY,
      RecordedActionType.NAVIGATE_URL,
      RecordedActionType.COMMENT,
      RecordedActionType.DOWNLOAD_CONFIRM,
      RecordedActionType.DIALOG_RESPONSE,
      RecordedActionType.PERMISSION_RESPONSE,
      RecordedActionType.UPLOAD_FROM_VAULT,
      RecordedActionType.BROWSER_ACTION,
      -> Unit
    }

    if (!action.actionType.isConditionalControlFlow()) {
      val rawInlineCond = action.payload.conditionExpressionJson?.trim().orEmpty()
      if (rawInlineCond.isNotEmpty()) {
        val errorCode = if (action.actionType == RecordedActionType.SWITCH_PROFILE) {
          "INVALID_SWITCH_PROFILE_CONDITION"
        } else {
          "INVALID_STEP_CONDITION"
        }
        val parsedCond = com.uab.conditions.ConditionExpressionParser.deserializeDefinition(rawInlineCond)
        if (parsedCond is com.uab.core.AppResult.Failure) {
          issues.add(
            AutomationValidationIssue(
              code = errorCode,
              message = "Step #${action.sequenceNumber} (${action.actionType.displayName}) has malformed condition JSON: ${parsedCond.error.message}",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        } else {
          val validation = com.uab.conditions.ConditionValidator.validate((parsedCond as com.uab.core.AppResult.Success).value)
          if (!validation.isValid) {
            issues.add(
              AutomationValidationIssue(
                code = errorCode,
                message = "Step #${action.sequenceNumber} (${action.actionType.displayName}) condition is invalid: ${validation.issues.firstOrNull()?.message.orEmpty()}",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
        }
      }
    }

    val rawRecoveryJson = action.payload.recoveryPolicyConfigJson
    if (!rawRecoveryJson.isNullOrBlank()) {
      val parsedRecovery = WaitAndRecoveryCodec.decodeRecoveryConfig(rawRecoveryJson)
      if (parsedRecovery == null) {
        issues.add(
          AutomationValidationIssue(
            code = "INVALID_RECOVERY_POLICY",
            message = "Step #${action.sequenceNumber} contains unreadable recoveryPolicyConfigJson.",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      } else {
        parsedRecovery.validate()?.let { err ->
          issues.add(
            AutomationValidationIssue(
              code = "INVALID_RECOVERY_POLICY",
              message = "Step #${action.sequenceNumber}: $err",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
      }
      if (WorkflowSerializer.containsProhibitedSecrets(rawRecoveryJson)) {
        issues.add(
          AutomationValidationIssue(
            code = "SENSITIVE_INPUT_REJECTED",
            message = "Step #${action.sequenceNumber} recovery policy payload contains prohibited sensitive tokens.",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }
    }
  }

  fun validateOwnership(
    context: AutomationContext,
    port: AutomationWebViewPort?,
    currentActiveProfileId: String,
    currentActiveTabId: String?,
  ): AutomationFailure? {
    if (port == null || port.isDestroyed) {
      return AutomationFailure(
        category = AutomationFailureCategory.WEBVIEW_DESTROYED,
        message = "Bound browser WebView was destroyed or detached. Execution stopped safely.",
        isRetryable = false,
      )
    }
    if (currentActiveProfileId != context.profileId || port.profileId != context.profileId) {
      return AutomationFailure(
        category = AutomationFailureCategory.OWNERSHIP_MISMATCH,
        message = "Browser profile ownership changed unexpectedly (expected ${context.profileId}). Execution aborted to prevent cross-profile actions.",
        isRetryable = false,
      )
    }
    if (currentActiveTabId != context.tabId || port.tabId != context.tabId) {
      return AutomationFailure(
        category = AutomationFailureCategory.OWNERSHIP_MISMATCH,
        message = "Browser tab ownership changed unexpectedly (expected tab ${context.tabId}). Execution stopped safely.",
        isRetryable = false,
      )
    }
    if (port.webViewInstanceId != context.webViewInstanceId) {
      return AutomationFailure(
        category = AutomationFailureCategory.WEBVIEW_DESTROYED,
        message = "WebView instance identity changed (${port.webViewInstanceId} != ${context.webViewInstanceId}). Execution stopped safely.",
        isRetryable = false,
      )
    }
    if (!port.isJavaScriptEnabled) {
      return AutomationFailure(
        category = AutomationFailureCategory.SECURITY_RESTRICTION,
        message = "JavaScript was disabled during execution. Enable JavaScript to resume.",
        isRetryable = false,
      )
    }
    return null
  }

  /**
   * Classifies whether an action targets or carries sensitive data.
   * Live DOM sensitive classification ALWAYS takes precedence over ordinary selectors
   * (even when the recorded selector does not indicate a password or sensitive field).
   */
  fun classifySensitiveAction(
    action: RecordedActionRecord,
    liveMatch: ResolvedTargetMatch? = null,
  ): SensitiveFieldCategory? {
    // 1. Live DOM sensitive inspection takes highest precedence
    if (liveMatch != null) {
      if (liveMatch.sensitiveCategory != null) return liveMatch.sensitiveCategory
      val liveMetaCategory = RecorderSensitiveDataGuard.classifySensitiveField(
        tagName = liveMatch.tagName,
        elementCategory = liveMatch.elementCategory,
        elementId = liveMatch.semanticMetadata.elementId,
        nameAttribute = liveMatch.semanticMetadata.nameAttribute,
        accessibleName = liveMatch.accessibleName.ifBlank { liveMatch.semanticMetadata.accessibleName },
        attributes = buildMap {
          putAll(liveMatch.semanticMetadata.dataAttributes)
          if (liveMatch.semanticMetadata.inputType.isNotBlank()) put("type", liveMatch.semanticMetadata.inputType)
          if (liveMatch.semanticMetadata.ariaLabel.isNotBlank()) put("aria-label", liveMatch.semanticMetadata.ariaLabel)
        },
        selectorHint = liveMatch.matchedSelectorValue,
      )
      if (liveMetaCategory != null) return liveMetaCategory
      if (liveMatch.isSensitiveField) return SensitiveFieldCategory.GENERIC_SENSITIVE
    }

    // 2. Recorded metadata & selector hints
    val recordedMetaCategory = RecorderSensitiveDataGuard.classifySensitiveField(
      tagName = action.target.tagName,
      elementCategory = action.target.elementCategory,
      elementId = action.target.elementId,
      nameAttribute = action.target.nameAttribute,
      accessibleName = action.target.accessibleName,
      attributes = action.target.stableAttributes,
      selectorHint = action.target.primarySelector?.value,
    )
    if (recordedMetaCategory != null) return recordedMetaCategory

    // 3. Recorded payload value inspection (never logs or echoes the value)
    val valueCategory = RecorderSensitiveDataGuard.classifySensitiveValue(action.payload.inputText)
      ?: RecorderSensitiveDataGuard.classifySensitiveValue(action.payload.selectedOptionValue)
    if (valueCategory != null) return valueCategory

    if (action.target.isSensitiveField || action.payload.isValueRedacted) {
      return SensitiveFieldCategory.GENERIC_SENSITIVE
    }
    return null
  }

  fun isSensitiveAction(
    action: RecordedActionRecord,
    liveMatch: ResolvedTargetMatch? = null,
  ): Boolean = classifySensitiveAction(action, liveMatch) != null

  fun assessConsequentialAction(
    action: RecordedActionRecord,
    formActionHost: String? = null,
    hasSensitiveFormFields: Boolean = false,
    resolvedLabel: String? = null,
    semanticMetadata: TargetSemanticMetadata? = null,
  ): ConsequentialAssessment {
    return ConsequentialActionClassifier.classify(
      action = action,
      semantic = semanticMetadata,
      formActionHost = formActionHost,
      hasSensitiveFormFields = hasSensitiveFormFields,
      resolvedLabel = resolvedLabel,
    )
  }

  fun detectChallengeText(rawText: String?): String? {
    val assessment = SecurityChallengeClassifier.assessTargetText(rawText)
    return if (assessment.disposition == SecurityChallengeDisposition.CONFIRMED_BLOCK) {
      assessment.sanitizedReason
    } else {
      null
    }
  }

  fun assessChallengeText(rawText: String?): SecurityChallengeAssessment =
    SecurityChallengeClassifier.assessTargetText(rawText)

  fun isSelectorStructurallyValid(type: SelectorType, value: String): Boolean {
    val trimmed = value.trim()
    if (trimmed.isBlank() || trimmed.length > 512) return false
    // Reject obvious control characters or unbalanced brackets/parens/quotes
    if (trimmed.any { it == '\u0000' || it == '\n' || it == '\r' }) return false
    var parenDepth = 0
    var bracketDepth = 0
    var inSingle = false
    var inDouble = false
    var escaped = false
    for (ch in trimmed) {
      if (escaped) {
        escaped = false
        continue
      }
      if (ch == '\\') {
        escaped = true
        continue
      }
      when (ch) {
        '\'' -> if (!inDouble) inSingle = !inSingle
        '"' -> if (!inSingle) inDouble = !inDouble
        '(' -> if (!inSingle && !inDouble) parenDepth++
        ')' -> if (!inSingle && !inDouble) {
          parenDepth--
          if (parenDepth < 0) return false
        }
        '[' -> if (!inSingle && !inDouble) bracketDepth++
        ']' -> if (!inSingle && !inDouble) {
          bracketDepth--
          if (bracketDepth < 0) return false
        }
      }
    }
    if (inSingle || inDouble || parenDepth != 0 || bracketDepth != 0) return false
    return when (type) {
      SelectorType.ID -> trimmed.startsWith("#") && trimmed.length > 1
      SelectorType.XPATH -> trimmed.startsWith("/") || trimmed.startsWith("./") || trimmed.startsWith("(")
      else -> !trimmed.endsWith(">") && !trimmed.endsWith("+") && !trimmed.endsWith("~") && !trimmed.startsWith(">")
    }
  }
}
