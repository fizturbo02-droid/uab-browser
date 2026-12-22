package com.uab.conditions

import com.uab.core.AppResult
import com.uab.inspector.ElementSelector

sealed interface ConditionExpression {
  data class Comparison(
    val operator: ConditionOperator,
    val selector: ElementSelector? = null,
    val variableName: String? = null,
    val expectedValue: String? = null,
  ) : ConditionExpression

  data class And(val expressions: List<ConditionExpression>) : ConditionExpression
  data class Or(val expressions: List<ConditionExpression>) : ConditionExpression
  data class Not(val expression: ConditionExpression) : ConditionExpression
}

sealed interface ControlFlowNode {
  data class IfElse(
    val condition: ConditionExpression,
    val thenStepIds: List<String>,
    val elseStepIds: List<String>,
  ) : ControlFlowNode

  data class ForEach(
    val selector: ElementSelector,
    val itemVariable: String,
    val bodyStepIds: List<String>,
  ) : ControlFlowNode

  data class WhileLoop(
    val condition: ConditionExpression,
    val maxIterations: Int,
    val bodyStepIds: List<String>,
  ) : ControlFlowNode

  data class RepeatN(
    val count: Int,
    val bodyStepIds: List<String>,
  ) : ControlFlowNode

  data class WaitUntil(
    val condition: ConditionExpression,
    val timeoutMillis: Long,
  ) : ControlFlowNode

  data object Break : ControlFlowNode
  data object Continue : ControlFlowNode
}

interface ConditionEvaluatorContract {
  suspend fun evaluate(
    expression: ConditionExpression,
    variables: Map<String, String>,
  ): AppResult<Boolean>
}
