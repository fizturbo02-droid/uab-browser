package com.uab.conditions

import com.uab.core.AppResult
import com.uab.extraction.UabVariable
import com.uab.extraction.VariableManager

/**
 * Primary facade for evaluating structured Milestone 7 conditions against active execution/profile
 * variables and approved previous action results.
 */
class ConditionEngine(
  private val variableManager: VariableManager? = null,
  private val limits: ConditionEvaluationLimits = ConditionEvaluationLimits(),
  private val evaluator: ConditionEvaluator = ConditionEvaluator(limits),
) {

  suspend fun evaluateJson(
    conditionJson: String,
    executionId: String,
    profileId: String,
    actionResultsBySequence: Map<Int, ActionResultSnapshot> = emptyMap(),
    latestActionResult: ActionResultSnapshot? = null,
    explicitVariables: Map<String, UabVariable>? = null,
    liveProbe: LiveConditionProbe? = null,
  ): Pair<ConditionDefinition?, ConditionEvaluationOutcome> {
    val parsed = ConditionExpressionParser.deserializeDefinition(conditionJson)
    if (parsed is AppResult.Failure) {
      return null to ConditionEvaluationOutcome.Failed(
        errorCode = ConditionErrorCode.INVALID_CONDITION_DEFINITION,
        message = parsed.error.message,
      )
    }
    val definition = (parsed as AppResult.Success).value
    val outcome = evaluateDefinition(
      definition = definition,
      executionId = executionId,
      profileId = profileId,
      actionResultsBySequence = actionResultsBySequence,
      latestActionResult = latestActionResult,
      explicitVariables = explicitVariables,
      liveProbe = liveProbe,
    )
    return definition to outcome
  }

  suspend fun evaluateDefinition(
    definition: ConditionDefinition,
    executionId: String,
    profileId: String,
    actionResultsBySequence: Map<Int, ActionResultSnapshot> = emptyMap(),
    latestActionResult: ActionResultSnapshot? = null,
    explicitVariables: Map<String, UabVariable>? = null,
    liveProbe: LiveConditionProbe? = null,
  ): ConditionEvaluationOutcome {
    val variables = explicitVariables
      ?: variableManager?.resolveVariablesMap(executionId = executionId, profileId = profileId)
      ?: emptyMap()
    return evaluator.evaluate(
      definition = definition,
      variablesByName = variables,
      actionResultsBySequence = actionResultsBySequence,
      latestActionResult = latestActionResult,
      liveProbe = liveProbe,
    )
  }
}
