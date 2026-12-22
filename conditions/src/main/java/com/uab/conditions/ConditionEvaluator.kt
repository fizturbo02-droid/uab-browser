package com.uab.conditions

import com.uab.extraction.UabVariable
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Deterministic, bounded, short-circuiting evaluator for validated ConditionDefinitions.
 * Zero code evaluation, zero reflection, zero JS string interpolation, zero regex.
 */
class ConditionEvaluator(
  private val limits: ConditionEvaluationLimits = ConditionEvaluationLimits(),
) {

  suspend fun evaluate(
    definition: ConditionDefinition,
    variablesByName: Map<String, UabVariable>,
    actionResultsBySequence: Map<Int, ActionResultSnapshot> = emptyMap(),
    latestActionResult: ActionResultSnapshot? = null,
    clockMillis: () -> Long = System::currentTimeMillis,
    liveProbe: LiveConditionProbe? = null,
  ): ConditionEvaluationOutcome {
    val startMs = clockMillis()
    val validation = ConditionValidator.validate(definition, limits)
    if (!validation.isValid) {
      val first = validation.issues.first()
      return ConditionEvaluationOutcome.Failed(
        errorCode = first.errorCode,
        message = first.message,
        failedNodeId = first.nodeId,
        evaluationDurationMillis = (clockMillis() - startMs).coerceAtLeast(0L),
      )
    }

    val trace = mutableListOf<ConditionEvaluationTraceEntry>()
    val rawBudgetMs = limits.maxEvaluationDurationMillis.coerceAtLeast(0L)
    if (rawBudgetMs == 0L) {
      return ConditionEvaluationOutcome.Failed(
        errorCode = ConditionErrorCode.EVALUATION_TIMEOUT,
        message = "Condition evaluation exceeded ${limits.maxEvaluationDurationMillis}ms time limit.",
        failedNodeId = definition.root.id,
        evaluationDurationMillis = (clockMillis() - startMs).coerceAtLeast(0L),
        trace = trace.toList(),
      )
    }
    val hasLiveOperands = containsLiveRuntimeOperand(definition.root)
    val budgetMs = if (hasLiveOperands) maxOf(rawBudgetMs, 8_000L) else rawBudgetMs
    val deadlineNano = System.nanoTime() + (budgetMs * 1_000_000L)

    val evalResult = withTimeoutOrNull(budgetMs) {
      evaluateNode(
        node = definition.root,
        variablesByName = variablesByName,
        actionResultsBySequence = actionResultsBySequence,
        latestActionResult = latestActionResult,
        trace = trace,
        deadlineNano = deadlineNano,
        liveProbe = liveProbe,
      )
    }

    val durationMs = (clockMillis() - startMs).coerceAtLeast(0L)
    if (evalResult == null) {
      return ConditionEvaluationOutcome.Failed(
        errorCode = ConditionErrorCode.EVALUATION_TIMEOUT,
        message = "Condition evaluation exceeded ${budgetMs}ms time limit.",
        failedNodeId = definition.root.id,
        evaluationDurationMillis = durationMs,
        trace = trace.toList(),
      )
    }

    return when (evalResult) {
      is InternalEvalResult.Success -> {
        val summary = definition.summary.ifBlank { ConditionExpressionParser.formatSummary(definition.root) }
        ConditionEvaluationOutcome.Succeeded(
          result = evalResult.value,
          conditionResultLabel = if (evalResult.value) "TRUE" else "FALSE",
          evaluationDurationMillis = durationMs,
          trace = trace.toList(),
          summary = summary,
        )
      }
      is InternalEvalResult.Failure -> ConditionEvaluationOutcome.Failed(
        errorCode = evalResult.errorCode,
        message = evalResult.message,
        failedNodeId = evalResult.nodeId,
        evaluationDurationMillis = durationMs,
        trace = trace.toList(),
      )
    }
  }

  private fun containsLiveRuntimeOperand(node: ConditionNode): Boolean = when (node) {
    is ConditionNode.Group -> node.children.any { containsLiveRuntimeOperand(it) }
    is ConditionNode.Comparison ->
      node.left.operandType.isLiveRuntimeCondition() ||
        (node.right?.operandType?.isLiveRuntimeCondition() == true)
  }

  private sealed interface InternalEvalResult {
    data class Success(val value: Boolean) : InternalEvalResult
    data class Failure(
      val errorCode: ConditionErrorCode,
      val message: String,
      val nodeId: String,
    ) : InternalEvalResult
  }

  private suspend fun evaluateNode(
    node: ConditionNode,
    variablesByName: Map<String, UabVariable>,
    actionResultsBySequence: Map<Int, ActionResultSnapshot>,
    latestActionResult: ActionResultSnapshot?,
    trace: MutableList<ConditionEvaluationTraceEntry>,
    deadlineNano: Long,
    liveProbe: LiveConditionProbe?,
  ): InternalEvalResult {
    if (System.nanoTime() > deadlineNano) {
      return InternalEvalResult.Failure(
        ConditionErrorCode.EVALUATION_TIMEOUT,
        "Condition evaluation exceeded ${limits.maxEvaluationDurationMillis}ms budget.",
        node.id,
      )
    }

    return when (node) {
      is ConditionNode.Group -> evaluateGroup(
        group = node,
        variablesByName = variablesByName,
        actionResultsBySequence = actionResultsBySequence,
        latestActionResult = latestActionResult,
        trace = trace,
        deadlineNano = deadlineNano,
        liveProbe = liveProbe,
      )
      is ConditionNode.Comparison -> evaluateComparison(
        comparison = node,
        variablesByName = variablesByName,
        actionResultsBySequence = actionResultsBySequence,
        latestActionResult = latestActionResult,
        trace = trace,
        liveProbe = liveProbe,
      )
    }
  }

  private suspend fun evaluateGroup(
    group: ConditionNode.Group,
    variablesByName: Map<String, UabVariable>,
    actionResultsBySequence: Map<Int, ActionResultSnapshot>,
    latestActionResult: ActionResultSnapshot?,
    trace: MutableList<ConditionEvaluationTraceEntry>,
    deadlineNano: Long,
    liveProbe: LiveConditionProbe?,
  ): InternalEvalResult {
    return when (group.operator) {
      LogicalOperator.NOT -> {
        val child = group.children.firstOrNull() ?: return InternalEvalResult.Failure(
          ConditionErrorCode.INVALID_CONDITION_DEFINITION,
          "NOT group is missing child condition.",
          group.id,
        )
        when (val res = evaluateNode(child, variablesByName, actionResultsBySequence, latestActionResult, trace, deadlineNano, liveProbe)) {
          is InternalEvalResult.Failure -> res
          is InternalEvalResult.Success -> {
            val negated = !res.value
            trace.add(
              ConditionEvaluationTraceEntry(
                nodeId = group.id,
                description = "NOT group",
                evaluated = true,
                result = negated,
              )
            )
            InternalEvalResult.Success(negated)
          }
        }
      }

      LogicalOperator.AND -> {
        var finalValue = true
        for (idx in group.children.indices) {
          val child = group.children[idx]
          when (val res = evaluateNode(child, variablesByName, actionResultsBySequence, latestActionResult, trace, deadlineNano, liveProbe)) {
            is InternalEvalResult.Failure -> return res
            is InternalEvalResult.Success -> {
              if (!res.value) {
                finalValue = false
                // Record remaining children as short-circuited
                for (remIdx in (idx + 1) until group.children.size) {
                  val skippedChild = group.children[remIdx]
                  trace.add(
                    ConditionEvaluationTraceEntry(
                      nodeId = skippedChild.id,
                      description = ConditionExpressionParser.formatSummary(skippedChild),
                      evaluated = false,
                      shortCircuited = true,
                      result = null,
                    )
                  )
                }
                break
              }
            }
          }
        }
        trace.add(
          ConditionEvaluationTraceEntry(
            nodeId = group.id,
            description = "AND group",
            evaluated = true,
            result = finalValue,
          )
        )
        InternalEvalResult.Success(finalValue)
      }

      LogicalOperator.OR -> {
        var finalValue = false
        for (idx in group.children.indices) {
          val child = group.children[idx]
          when (val res = evaluateNode(child, variablesByName, actionResultsBySequence, latestActionResult, trace, deadlineNano, liveProbe)) {
            is InternalEvalResult.Failure -> return res
            is InternalEvalResult.Success -> {
              if (res.value) {
                finalValue = true
                for (remIdx in (idx + 1) until group.children.size) {
                  val skippedChild = group.children[remIdx]
                  trace.add(
                    ConditionEvaluationTraceEntry(
                      nodeId = skippedChild.id,
                      description = ConditionExpressionParser.formatSummary(skippedChild),
                      evaluated = false,
                      shortCircuited = true,
                      result = null,
                    )
                  )
                }
                break
              }
            }
          }
        }
        trace.add(
          ConditionEvaluationTraceEntry(
            nodeId = group.id,
            description = "OR group",
            evaluated = true,
            result = finalValue,
          )
        )
        InternalEvalResult.Success(finalValue)
      }
    }
  }

  private suspend fun evaluateComparison(
    comparison: ConditionNode.Comparison,
    variablesByName: Map<String, UabVariable>,
    actionResultsBySequence: Map<Int, ActionResultSnapshot>,
    latestActionResult: ActionResultSnapshot?,
    trace: MutableList<ConditionEvaluationTraceEntry>,
    liveProbe: LiveConditionProbe?,
  ): InternalEvalResult {
    val inferredLeftHint = when {
      comparison.operator == ConditionOperator.IS_TRUE || comparison.operator == ConditionOperator.IS_FALSE ->
        ConditionValueType.BOOLEAN
      comparison.right?.expectedValueType == ConditionValueType.DATE -> ConditionValueType.DATE
      comparison.right?.expectedValueType == ConditionValueType.DATETIME -> ConditionValueType.DATETIME
      comparison.right?.expectedValueType == ConditionValueType.BOOLEAN -> ConditionValueType.BOOLEAN
      else -> null
    }
    val leftRes = ConditionOperandResolver.resolveWithProbe(
      operand = comparison.left,
      variablesByName = variablesByName,
      actionResultsBySequence = actionResultsBySequence,
      latestActionResult = latestActionResult,
      limits = limits,
      overrideExpectedTypeHint = comparison.left.expectedValueType ?: inferredLeftHint,
      liveProbe = liveProbe,
    )

    if (comparison.operator == ConditionOperator.EXISTS || comparison.operator == ConditionOperator.NOT_EXISTS) {
      val existsBool = when (leftRes) {
        is OperandResolutionResult.Present -> {
          if (comparison.left.operandType == ConditionOperandType.ELEMENT_EXISTS ||
            comparison.left.operandType == ConditionOperandType.IMAGE_AT_LOCATION ||
            comparison.left.operandType == ConditionOperandType.INTERNET_CONNECTION
          ) {
            (leftRes.value as? TypedConditionValue.BooleanValue)?.flag ?: true
          } else {
            true
          }
        }
        is OperandResolutionResult.Missing -> false
        is OperandResolutionResult.Error -> return InternalEvalResult.Failure(
          leftRes.errorCode,
          leftRes.message,
          comparison.id,
        )
      }
      val outcome = if (comparison.operator == ConditionOperator.EXISTS) existsBool else !existsBool
      trace.add(
        ConditionEvaluationTraceEntry(
          nodeId = comparison.id,
          description = ConditionExpressionParser.formatSummary(comparison),
          evaluated = true,
          result = outcome,
        )
      )
      return InternalEvalResult.Success(outcome)
    }

    val leftTyped = when (leftRes) {
      is OperandResolutionResult.Present -> leftRes.value
      is OperandResolutionResult.Missing -> return InternalEvalResult.Failure(
        leftRes.errorCode,
        leftRes.message,
        comparison.id,
      )
      is OperandResolutionResult.Error -> return InternalEvalResult.Failure(
        leftRes.errorCode,
        leftRes.message,
        comparison.id,
      )
    }

    val rightTyped: TypedConditionValue? = if (comparison.operator.requiresRightOperand) {
      val rightOp = comparison.right ?: return InternalEvalResult.Failure(
        ConditionErrorCode.INVALID_OPERATOR,
        "Missing right-hand operand for operator ${comparison.operator.displayName}.",
        comparison.id,
      )
      val inferredRightHint = when {
        rightOp.expectedValueType != null -> rightOp.expectedValueType
        leftTyped.valueType == ConditionValueType.DATE -> ConditionValueType.DATE
        leftTyped.valueType == ConditionValueType.DATETIME -> ConditionValueType.DATETIME
        else -> null
      }
      when (
        val rRes = ConditionOperandResolver.resolveWithProbe(
          operand = rightOp,
          variablesByName = variablesByName,
          actionResultsBySequence = actionResultsBySequence,
          latestActionResult = latestActionResult,
          limits = limits,
          overrideExpectedTypeHint = inferredRightHint,
          liveProbe = liveProbe,
        )
      ) {
        is OperandResolutionResult.Present -> rRes.value
        is OperandResolutionResult.Missing -> return InternalEvalResult.Failure(
          rRes.errorCode,
          rRes.message,
          comparison.id,
        )
        is OperandResolutionResult.Error -> return InternalEvalResult.Failure(
          rRes.errorCode,
          rRes.message,
          comparison.id,
        )
      }
    } else {
      null
    }

    return when (val cmp = ConditionTypeResolver.compare(leftTyped, comparison.operator, rightTyped, limits)) {
      is TypeResolutionResult.Success -> {
        trace.add(
          ConditionEvaluationTraceEntry(
            nodeId = comparison.id,
            description = ConditionExpressionParser.formatSummary(comparison),
            evaluated = true,
            result = cmp.value,
          )
        )
        InternalEvalResult.Success(cmp.value)
      }
      is TypeResolutionResult.Failure -> InternalEvalResult.Failure(
        cmp.errorCode,
        cmp.message,
        comparison.id,
      )
    }
  }
}
