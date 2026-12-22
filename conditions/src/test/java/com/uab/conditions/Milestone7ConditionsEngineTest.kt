package com.uab.conditions

import com.uab.core.AppResult
import com.uab.extraction.UabVariable
import com.uab.extraction.VariableDataType
import com.uab.extraction.VariableScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class Milestone7ConditionsEngineTest {

  private val evaluator = ConditionEvaluator()

  @Test
  fun `numeric comparisons use BigDecimal accurately and reject NaN Infinity and non-numeric strings`() = runBlocking {
    val vars = mapOf(
      "price" to numVar("price", "99.95"),
      "discount" to numVar("discount", "99.950"),
      "bad_text" to strVar("bad_text", "abc"),
      "nan_text" to strVar("nan_text", "NaN"),
    )

    // 99.95 < 100 -> true
    val ltDef = singleComparison(
      left = varOp("price"),
      op = ConditionOperator.LESS_THAN,
      right = numLit("100"),
    )
    val ltRes = evaluator.evaluate(ltDef, vars) as ConditionEvaluationOutcome.Succeeded
    assertTrue(ltRes.result)
    assertEquals("TRUE", ltRes.conditionResultLabel)

    // BigDecimal scale normalization: 99.95 == 99.950 -> true
    val eqDef = singleComparison(
      left = varOp("price"),
      op = ConditionOperator.EQUALS,
      right = varOp("discount"),
    )
    val eqRes = evaluator.evaluate(eqDef, vars) as ConditionEvaluationOutcome.Succeeded
    assertTrue(eqRes.result)

    // String vs numeric coercion forbidden / fails explicitly
    val badStrDef = singleComparison(
      left = varOp("bad_text"),
      op = ConditionOperator.GREATER_THAN,
      right = numLit("10"),
    )
    val badStrRes = evaluator.evaluate(badStrDef, vars) as ConditionEvaluationOutcome.Failed
    assertEquals(ConditionErrorCode.TYPE_MISMATCH, badStrRes.errorCode)

    // NaN literal rejected cleanly by validator and evaluator
    val nanDef = singleComparison(
      left = varOp("price"),
      op = ConditionOperator.LESS_THAN,
      right = numLit("NaN"),
    )
    val nanVal = ConditionValidator.validate(nanDef)
    assertFalse(nanVal.isValid)
    val infDef = singleComparison(
      left = varOp("price"),
      op = ConditionOperator.LESS_THAN,
      right = numLit("Infinity"),
    )
    assertFalse(ConditionValidator.validate(infDef).isValid)
  }

  @Test
  fun `string comparisons handle unicode ignore-case contains starts-ends and emptiness`() = runBlocking {
    val vars = mapOf(
      "title" to strVar("title", "Café Deluxe — Pro Edition"),
      "empty_str" to strVar("empty_str", ""),
    )

    val eqIgnore = evaluator.evaluate(
      singleComparison(varOp("title"), ConditionOperator.EQUALS_IGNORE_CASE, strLit("CAFÉ DELUXE — PRO EDITION")),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(eqIgnore.result)

    val contains = evaluator.evaluate(
      singleComparison(varOp("title"), ConditionOperator.CONTAINS, strLit("Deluxe")),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(contains.result)

    val notContains = evaluator.evaluate(
      singleComparison(varOp("title"), ConditionOperator.NOT_CONTAINS, strLit("Refurbished")),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(notContains.result)

    val starts = evaluator.evaluate(
      singleComparison(varOp("title"), ConditionOperator.STARTS_WITH, strLit("Café")),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(starts.result)

    val ends = evaluator.evaluate(
      singleComparison(varOp("title"), ConditionOperator.ENDS_WITH, strLit("Edition")),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(ends.result)

    val isEmpty = evaluator.evaluate(
      singleComparison(varOp("empty_str"), ConditionOperator.IS_EMPTY, null),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(isEmpty.result)
  }

  @Test
  fun `boolean evaluation is strict and rejects ambiguous strings yes or 1`() = runBlocking {
    val vars = mapOf(
      "in_stock" to boolVar("in_stock", true),
      "flag_str" to strVar("flag_str", "true"),
      "ambiguous_yes" to strVar("ambiguous_yes", "yes"),
      "ambiguous_one" to strVar("ambiguous_one", "1"),
    )

    val isTrue = evaluator.evaluate(
      singleComparison(varOp("in_stock"), ConditionOperator.IS_TRUE, null),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(isTrue.result)

    val strTrue = evaluator.evaluate(
      singleComparison(varOp("flag_str"), ConditionOperator.IS_TRUE, null),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(strTrue.result)

    val failYes = evaluator.evaluate(
      singleComparison(varOp("ambiguous_yes"), ConditionOperator.IS_TRUE, null),
      vars,
    ) as ConditionEvaluationOutcome.Failed
    assertEquals(ConditionErrorCode.TYPE_MISMATCH, failYes.errorCode)

    val failOne = evaluator.evaluate(
      singleComparison(varOp("ambiguous_one"), ConditionOperator.IS_TRUE, null),
      vars,
    ) as ConditionEvaluationOutcome.Failed
    assertEquals(ConditionErrorCode.TYPE_MISMATCH, failOne.errorCode)
  }

  @Test
  fun `date and offset datetime comparisons are timezone-aware and reject malformed dates on all API levels`() = runBlocking {
    val vars = mapOf(
      "release_date" to strVar("release_date", "2026-06-15"),
      "utc_instant" to strVar("utc_instant", "2026-06-15T12:00:00Z"),
      "bad_date" to strVar("bad_date", "2026-02-30"),
    )

    val beforeRes = evaluator.evaluate(
      singleComparison(
        left = varOp("release_date", ConditionValueType.DATE),
        op = ConditionOperator.BEFORE,
        right = dateLit("2026-07-01"),
      ),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(beforeRes.result)

    // Same instant expressed with +02:00 offset equals 12:00:00Z
    val tzEq = evaluator.evaluate(
      singleComparison(
        left = varOp("utc_instant", ConditionValueType.DATETIME),
        op = ConditionOperator.EQUALS,
        right = dateTimeLit("2026-06-15T14:00:00+02:00"),
      ),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(tzEq.result)

    // Invalid calendar date (Feb 30) fails cleanly
    val badDateRes = evaluator.evaluate(
      singleComparison(
        left = varOp("bad_date", ConditionValueType.DATE),
        op = ConditionOperator.AFTER,
        right = dateLit("2026-01-01"),
      ),
      vars,
    ) as ConditionEvaluationOutcome.Failed
    assertEquals(ConditionErrorCode.MALFORMED_DATE_TIME, badDateRes.errorCode)
  }

  @Test
  fun `arrays objects nested paths and strict null vs missing distinction work accurately`() = runBlocking {
    val vars = mapOf(
      "order" to objVar("order", """{"customer":{"tier":"gold"},"items":[{"sku":"A1","qty":3},{"sku":"B2","qty":1}]}"""),
      "tags" to arrVar("tags", """["sale","featured","express"]"""),
      "empty_arr" to arrVar("empty_arr", """[]"""),
      "coupon" to nullVar("coupon"),
    )

    val nestedObj = evaluator.evaluate(
      singleComparison(varOp("order.items[0].qty"), ConditionOperator.GREATER_THAN_OR_EQUAL, numLit("2")),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(nestedObj.result)

    val lenGt = evaluator.evaluate(
      singleComparison(varOp("tags"), ConditionOperator.ARRAY_LENGTH_GREATER_THAN, numLit("2")),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(lenGt.result)

    val arrLenOp = evaluator.evaluate(
      singleComparison(
        ConditionOperand(ConditionOperandType.ARRAY_LENGTH, variablePath = "tags"),
        ConditionOperator.EQUALS,
        numLit("3"),
      ),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(arrLenOp.result)

    val arrContains = evaluator.evaluate(
      singleComparison(varOp("tags"), ConditionOperator.ARRAY_CONTAINS, strLit("featured")),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(arrContains.result)

    val emptyArrRes = evaluator.evaluate(
      singleComparison(varOp("empty_arr"), ConditionOperator.IS_EMPTY, null),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(emptyArrRes.result)

    // Null variable EXISTS, IS_NULL == true
    val nullExists = evaluator.evaluate(
      singleComparison(varOp("coupon"), ConditionOperator.EXISTS, null),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(nullExists.result)

    val isNull = evaluator.evaluate(
      singleComparison(varOp("coupon"), ConditionOperator.IS_NULL, null),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(isNull.result)

    // Missing variable: EXISTS == false, NOT_EXISTS == true, but IS_NULL fails with VARIABLE_NOT_FOUND
    val missingExists = evaluator.evaluate(
      singleComparison(varOp("missing_var"), ConditionOperator.NOT_EXISTS, null),
      vars,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(missingExists.result)

    val missingIsNull = evaluator.evaluate(
      singleComparison(varOp("missing_var"), ConditionOperator.IS_NULL, null),
      vars,
    ) as ConditionEvaluationOutcome.Failed
    assertEquals(ConditionErrorCode.VARIABLE_NOT_FOUND, missingIsNull.errorCode)
  }

  @Test
  fun `nested AND OR NOT groups short-circuit deterministically and enforce limits`() = runBlocking {
    val vars = mapOf(
      "a" to numVar("a", "5"),
      "b" to boolVar("b", false),
    )

    // OR short-circuit: first branch is true, second points to missing variable -> succeeds true and skips second!
    val shortCircuitOr = ConditionDefinition(
      root = ConditionNode.Group(
        operator = LogicalOperator.OR,
        children = listOf(
          ConditionNode.Comparison(left = varOp("a"), operator = ConditionOperator.EQUALS, right = numLit("5")),
          ConditionNode.Comparison(left = varOp("does_not_exist"), operator = ConditionOperator.EQUALS, right = numLit("1")),
        ),
      ),
    )
    val orOutcome = evaluator.evaluate(shortCircuitOr, vars) as ConditionEvaluationOutcome.Succeeded
    assertTrue(orOutcome.result)
    assertTrue(orOutcome.trace.any { it.shortCircuited })

    // Nested NOT(b) AND a > 2
    val nested = ConditionDefinition(
      root = ConditionNode.Group(
        operator = LogicalOperator.AND,
        children = listOf(
          ConditionNode.Group(
            operator = LogicalOperator.NOT,
            children = listOf(ConditionNode.Comparison(left = varOp("b"), operator = ConditionOperator.IS_TRUE)),
          ),
          ConditionNode.Comparison(left = varOp("a"), operator = ConditionOperator.GREATER_THAN, right = numLit("2")),
        ),
      ),
    )
    val nestedOutcome = evaluator.evaluate(nested, vars) as ConditionEvaluationOutcome.Succeeded
    assertTrue(nestedOutcome.result)

    // Depth limit: 16 passes, 17 fails
    fun buildNestedAst(levels: Int): ConditionDefinition {
      var node: ConditionNode = ConditionNode.Comparison(left = varOp("a"), operator = ConditionOperator.EQUALS, right = numLit("5"))
      for (d in 1 until levels) {
        node = ConditionNode.Group(operator = LogicalOperator.AND, children = listOf(node))
      }
      val root = if (node is ConditionNode.Group) node else ConditionNode.Group(children = listOf(node))
      return ConditionDefinition(root = root)
    }
    assertTrue(ConditionValidator.validate(buildNestedAst(16)).isValid)
    val depth17 = ConditionValidator.validate(buildNestedAst(17))
    assertFalse(depth17.isValid)
    assertTrue(depth17.issues.any { it.errorCode == ConditionErrorCode.DEPTH_LIMIT_EXCEEDED })

    // NOT with 2 children rejected
    val badNot = ConditionDefinition(
      root = ConditionNode.Group(
        operator = LogicalOperator.NOT,
        children = listOf(
          ConditionNode.Comparison(left = varOp("a"), operator = ConditionOperator.EQUALS, right = numLit("5")),
          ConditionNode.Comparison(left = varOp("b"), operator = ConditionOperator.IS_FALSE),
        ),
      ),
    )
    assertFalse(ConditionValidator.validate(badNot).isValid)

    // Path > 256 rejected
    val longPath = "a".repeat(257)
    val longPathVal = ConditionValidator.validate(
      singleComparison(varOp(longPath), ConditionOperator.EXISTS, null)
    )
    assertFalse(longPathVal.isValid)
    assertEquals(ConditionErrorCode.PATH_LENGTH_EXCEEDED, longPathVal.issues.first().errorCode)
  }

  @Test
  fun `sensitive fields cookies and storage keys are blocked from conditions and summaries`() = runBlocking {
    val cookieDef = singleComparison(varOp("document.cookie"), ConditionOperator.IS_NOT_EMPTY, null)
    assertFalse(ConditionValidator.validate(cookieDef).isValid)
    val cookieEval = evaluator.evaluate(cookieDef, emptyMap()) as ConditionEvaluationOutcome.Failed
    assertEquals(ConditionErrorCode.SENSITIVE_DATA_BLOCKED, cookieEval.errorCode)

    val localStorageDef = singleComparison(varOp("localStorage_token"), ConditionOperator.EXISTS, null)
    assertFalse(ConditionValidator.validate(localStorageDef).isValid)

    val vars = mapOf(
      "user_password" to strVar("user_password", "Secret123!"),
    )
    val pwdEval = evaluator.evaluate(
      singleComparison(varOp("user_password"), ConditionOperator.IS_NOT_EMPTY, null),
      vars,
    ) as ConditionEvaluationOutcome.Failed
    assertEquals(ConditionErrorCode.SENSITIVE_DATA_BLOCKED, pwdEval.errorCode)
  }

  @Test
  fun `serialization parser and action result evaluation round-trip cleanly`() = runBlocking {
    val def = ConditionDefinition(
      root = ConditionNode.Group(
        operator = LogicalOperator.AND,
        children = listOf(
          ConditionNode.Comparison(
            left = ConditionOperand(
              operandType = ConditionOperandType.ACTION_RESULT,
              actionResultMode = ActionResultSelectorMode.LATEST_COMPLETED,
              actionResultField = ActionResultField.EXTRACTED_RECORD_COUNT,
            ),
            operator = ConditionOperator.GREATER_THAN,
            right = numLit("0"),
          ),
          ConditionNode.Comparison(
            left = ConditionOperand(
              operandType = ConditionOperandType.ACTION_RESULT,
              actionResultMode = ActionResultSelectorMode.BY_SEQUENCE_NUMBER,
              actionSequenceNumber = 1,
              actionResultField = ActionResultField.STATUS,
            ),
            operator = ConditionOperator.EQUALS,
            right = strLit("SUCCEEDED"),
          ),
        ),
      ),
      errorPolicy = ConditionErrorPolicy.SKIP_CONDITIONAL_BLOCK,
    )
    val json = ConditionExpressionParser.serializeDefinition(def)
    val decoded = ConditionExpressionParser.deserializeDefinition(json)
    assertTrue(decoded is AppResult.Success)
    val parsed = (decoded as AppResult.Success).value
    assertEquals(ConditionErrorPolicy.SKIP_CONDITIONAL_BLOCK, parsed.errorPolicy)

    val step1 = ActionResultSnapshot(sequenceNumber = 1, actionType = "EXTRACT_DATA", status = "SUCCEEDED", extractedRecordCount = 4)
    val outcome = evaluator.evaluate(
      definition = parsed,
      variablesByName = emptyMap(),
      actionResultsBySequence = mapOf(1 to step1),
      latestActionResult = step1,
    ) as ConditionEvaluationOutcome.Succeeded
    assertTrue(outcome.result)
  }

  @Test
  fun `evaluation timeout limit returns EVALUATION_TIMEOUT cleanly`() = runBlocking {
    val tinyTimeoutEvaluator = ConditionEvaluator(
      ConditionEvaluationLimits(maxEvaluationDurationMillis = 0L)
    )
    val outcome = tinyTimeoutEvaluator.evaluate(
      singleComparison(varOp("price"), ConditionOperator.LESS_THAN, numLit("100")),
      mapOf("price" to numVar("price", "40")),
    ) as ConditionEvaluationOutcome.Failed
    assertEquals(ConditionErrorCode.EVALUATION_TIMEOUT, outcome.errorCode)
  }

  @Test
  fun `execution planner validates valid nested and chained blocks and rejects malformed block structures`() {
    val valid = listOf(
      ifRec(1, "b1"),
      clickRec(2),
      ifRec(3, "b2"),
      clickRec(4),
      elseRec(5, "b2"),
      clickRec(6),
      endIfRec(7, "b2"),
      elseIfRec(8, "b1"),
      clickRec(9),
      elseRec(10, "b1"),
      clickRec(11),
      endIfRec(12, "b1"),
    )
    val planRes = ConditionExecutionPlanner.validateAndPlan(valid)
    assertTrue(planRes is ConditionalPlanResult.Valid)
    val plan = (planRes as ConditionalPlanResult.Valid).plan
    assertEquals(2, plan.blocksById.size)
    assertEquals(7, plan.nextBranchOnFalse[0])
    assertEquals(9, plan.nextBranchOnFalse[7])

    // Unclosed IF rejected
    assertTrue(ConditionExecutionPlanner.validateAndPlan(listOf(ifRec(1, "b1"), clickRec(2))) is ConditionalPlanResult.Invalid)

    // ELSE_IF after ELSE rejected
    val badOrder = listOf(ifRec(1, "b1"), elseRec(2, "b1"), elseIfRec(3, "b1"), endIfRec(4, "b1"))
    assertTrue(ConditionExecutionPlanner.validateAndPlan(badOrder) is ConditionalPlanResult.Invalid)

    // Duplicate ELSE rejected
    val dupElse = listOf(ifRec(1, "b1"), elseRec(2, "b1"), elseRec(3, "b1"), endIfRec(4, "b1"))
    assertTrue(ConditionExecutionPlanner.validateAndPlan(dupElse) is ConditionalPlanResult.Invalid)
  }

  private fun singleComparison(left: ConditionOperand, op: ConditionOperator, right: ConditionOperand?) =
    ConditionDefinition(
      root = ConditionNode.Group(
        operator = LogicalOperator.AND,
        children = listOf(ConditionNode.Comparison(left = left, operator = op, right = right)),
      ),
    )

  private fun varOp(path: String, hint: ConditionValueType? = null) =
    ConditionOperand(ConditionOperandType.VARIABLE_REFERENCE, variablePath = path, expectedValueType = hint)

  private fun numLit(v: String) = ConditionOperand(ConditionOperandType.LITERAL_NUMBER, literalValue = v, expectedValueType = ConditionValueType.NUMBER)
  private fun strLit(v: String) = ConditionOperand(ConditionOperandType.LITERAL_STRING, literalValue = v, expectedValueType = ConditionValueType.STRING)
  private fun dateLit(v: String) = ConditionOperand(ConditionOperandType.LITERAL_STRING, literalValue = v, expectedValueType = ConditionValueType.DATE)
  private fun dateTimeLit(v: String) = ConditionOperand(ConditionOperandType.LITERAL_STRING, literalValue = v, expectedValueType = ConditionValueType.DATETIME)

  private fun numVar(name: String, value: String) =
    UabVariable(id = UUID.randomUUID().toString(), name = name, dataType = VariableDataType.NUMBER, valueJson = value, scope = VariableScope.USER_DEFINED)

  private fun strVar(name: String, value: String) =
    UabVariable(id = UUID.randomUUID().toString(), name = name, dataType = VariableDataType.STRING, valueJson = "\"$value\"", scope = VariableScope.USER_DEFINED)

  private fun boolVar(name: String, value: Boolean) =
    UabVariable(id = UUID.randomUUID().toString(), name = name, dataType = VariableDataType.BOOLEAN, valueJson = value.toString(), scope = VariableScope.USER_DEFINED)

  private fun objVar(name: String, json: String) =
    UabVariable(id = UUID.randomUUID().toString(), name = name, dataType = VariableDataType.OBJECT, valueJson = json, scope = VariableScope.EXTRACTION_RESULT)

  private fun arrVar(name: String, json: String) =
    UabVariable(id = UUID.randomUUID().toString(), name = name, dataType = VariableDataType.ARRAY, valueJson = json, scope = VariableScope.EXTRACTION_RESULT)

  private fun nullVar(name: String) =
    UabVariable(id = UUID.randomUUID().toString(), name = name, dataType = VariableDataType.NULL, valueJson = "null", scope = VariableScope.EXECUTION)

  private fun condPayload(blockId: String, hasExpr: Boolean) = com.uab.recorder.RecordedActionPayload(
    pageUrl = "https://shop.example.com",
    conditionBlockId = blockId,
    conditionExpressionJson = if (hasExpr) ConditionExpressionParser.serializeDefinition(singleComparison(varOp("price"), ConditionOperator.LESS_THAN, numLit("100"))) else null,
    conditionSummary = if (hasExpr) "price < 100" else null,
  )

  private fun ifRec(seq: Int, blockId: String) = com.uab.recorder.RecordedActionRecord(
    id = "a$seq", recordingId = "r1", sequenceNumber = seq,
    actionType = com.uab.recorder.RecordedActionType.IF,
    description = "IF $blockId", payload = condPayload(blockId, true),
    target = com.uab.recorder.RecordedTargetMetadata(tagName = "condition"), timestampMillis = 1000L + seq,
  )

  private fun elseIfRec(seq: Int, blockId: String) = com.uab.recorder.RecordedActionRecord(
    id = "a$seq", recordingId = "r1", sequenceNumber = seq,
    actionType = com.uab.recorder.RecordedActionType.ELSE_IF,
    description = "ELSE IF $blockId", payload = condPayload(blockId, true),
    target = com.uab.recorder.RecordedTargetMetadata(tagName = "condition"), timestampMillis = 1000L + seq,
  )

  private fun elseRec(seq: Int, blockId: String) = com.uab.recorder.RecordedActionRecord(
    id = "a$seq", recordingId = "r1", sequenceNumber = seq,
    actionType = com.uab.recorder.RecordedActionType.ELSE,
    description = "ELSE $blockId", payload = condPayload(blockId, false),
    target = com.uab.recorder.RecordedTargetMetadata(tagName = "condition"), timestampMillis = 1000L + seq,
  )

  private fun endIfRec(seq: Int, blockId: String) = com.uab.recorder.RecordedActionRecord(
    id = "a$seq", recordingId = "r1", sequenceNumber = seq,
    actionType = com.uab.recorder.RecordedActionType.END_IF,
    description = "END IF $blockId", payload = condPayload(blockId, false),
    target = com.uab.recorder.RecordedTargetMetadata(tagName = "condition"), timestampMillis = 1000L + seq,
  )

  private fun clickRec(seq: Int) = com.uab.recorder.RecordedActionRecord(
    id = "a$seq", recordingId = "r1", sequenceNumber = seq,
    actionType = com.uab.recorder.RecordedActionType.CLICK,
    description = "Click $seq",
    payload = com.uab.recorder.RecordedActionPayload(pageUrl = "https://shop.example.com"),
    target = com.uab.recorder.RecordedTargetMetadata(tagName = "button", primarySelector = com.uab.recorder.SerializedSelector("CSS", "#btn$seq")),
    timestampMillis = 1000L + seq,
  )
}
