package com.uab.scripting

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.min

data class BuiltinSpec(
  val name: String,
  val minArgs: Int,
  val maxArgs: Int,
)

/**
 * Strictly whitelisted, deterministic built-in functions for UAB Script.
 * No host APIs, reflection, regex, I/O, randomness, or system clock access.
 */
object UabScriptBuiltins {
  val REGISTRY: Map<String, BuiltinSpec> = listOf(
    // String functions
    BuiltinSpec("trim", 1, 1),
    BuiltinSpec("lower", 1, 1),
    BuiltinSpec("upper", 1, 1),
    BuiltinSpec("substring", 2, 3),
    BuiltinSpec("replace", 3, 3),
    BuiltinSpec("split", 2, 2),
    BuiltinSpec("join", 1, 2),
    BuiltinSpec("startsWith", 2, 2),
    BuiltinSpec("endsWith", 2, 2),
    BuiltinSpec("contains", 2, 2),
    BuiltinSpec("length", 1, 1),
    BuiltinSpec("toString", 1, 1),
    // Numeric functions
    BuiltinSpec("toNumber", 1, 1),
    BuiltinSpec("round", 1, 2),
    BuiltinSpec("floor", 1, 1),
    BuiltinSpec("ceil", 1, 1),
    BuiltinSpec("abs", 1, 1),
    BuiltinSpec("min", 1, 64),
    BuiltinSpec("max", 1, 64),
    BuiltinSpec("clamp", 3, 3),
    // Collection & Object functions
    BuiltinSpec("count", 1, 1),
    BuiltinSpec("sum", 1, 1),
    BuiltinSpec("avg", 1, 1),
    BuiltinSpec("first", 1, 1),
    BuiltinSpec("last", 1, 1),
    BuiltinSpec("slice", 2, 3),
    BuiltinSpec("append", 2, 2),
    BuiltinSpec("keys", 1, 1),
    BuiltinSpec("values", 1, 1),
    BuiltinSpec("hasKey", 2, 2),
    BuiltinSpec("isEmpty", 1, 1),
    // Type & Null utilities
    BuiltinSpec("coalesce", 1, 64),
    BuiltinSpec("typeOf", 1, 1),
    BuiltinSpec("toBoolean", 1, 1),
    BuiltinSpec("isNull", 1, 1),
    BuiltinSpec("isNumber", 1, 1),
    BuiltinSpec("isString", 1, 1),
    BuiltinSpec("isBoolean", 1, 1),
    BuiltinSpec("isArray", 1, 1),
    BuiltinSpec("isObject", 1, 1),
  ).associateBy { it.name }
}

private class ScriptRuntimeAbort(val issue: ScriptDiagnosticIssue) : RuntimeException(issue.message)
private class ScriptReturnSignal(val value: ScriptValue) : RuntimeException(null, null, false, false)

/**
 * Deterministic, sandboxed tree-walking interpreter for UAB Script.
 * Enforces instruction budget, bounded loop caps, wall-clock timeout, coroutine cancellation,
 * bounded numeric precision, collection caps, and sensitive-data isolation.
 */
object UabScriptInterpreter {

  private val DIVISION_CONTEXT = MathContext(16, RoundingMode.HALF_UP)

  suspend fun execute(
    sourceCode: String,
    inputSnapshot: Map<String, ScriptValue> = emptyMap(),
    maxExecutionMillis: Long = UabScriptLimits.MAX_EXECUTION_TIME_MILLIS,
    maxInstructions: Int = UabScriptLimits.MAX_INSTRUCTIONS,
    maxIterationsPerLoop: Int = UabScriptLimits.MAX_ITERATIONS_PER_LOOP,
    maxTotalLoopIterations: Int = UabScriptLimits.MAX_TOTAL_LOOP_ITERATIONS,
  ): ScriptRuntimeOutcome {
    val startNanos = System.nanoTime()
    currentCoroutineContext().ensureActive()

    // Validate all input keys & values before lexing/running
    for ((k, v) in inputSnapshot) {
      UabScriptSecurityGuard.checkIdentifierSafety(k, 1, 1)?.let { issue ->
        return ScriptRuntimeOutcome.Failed(issue, 0, 0, elapsedMillis(startNanos))
      }
      UabScriptSecurityGuard.checkScriptValueSafety(v, keyHint = k, depth = 0, line = 1, column = 1)?.let { issue ->
        return ScriptRuntimeOutcome.Failed(issue, 0, 0, elapsedMillis(startNanos))
      }
    }

    val lexRes = UabScriptLexer.tokenize(sourceCode)
    if (lexRes is LexerOutcome.Failure) {
      return ScriptRuntimeOutcome.Failed(lexRes.issue, 0, 0, elapsedMillis(startNanos))
    }
    val tokens = (lexRes as LexerOutcome.Success).tokens

    val parseRes = UabScriptParser.parse(tokens)
    if (parseRes is ParseOutcome.Failure) {
      return ScriptRuntimeOutcome.Failed(parseRes.issue, 0, 0, elapsedMillis(startNanos))
    }
    val program = (parseRes as ParseOutcome.Success).program

    val staticIssues = UabScriptValidator.validateProgramAst(program, inputSnapshot.keys)
    val blockingStatic = staticIssues.firstOrNull { it.isBlocking }
    if (blockingStatic != null) {
      return ScriptRuntimeOutcome.Failed(blockingStatic, 0, 0, elapsedMillis(startNanos))
    }

    val runtime = RuntimeState(
      inputSnapshot = inputSnapshot,
      startNanos = startNanos,
      maxExecutionMillis = maxExecutionMillis.coerceAtLeast(1L),
      maxInstructions = maxInstructions.coerceAtLeast(1),
      maxIterationsPerLoop = maxIterationsPerLoop.coerceAtLeast(1),
      maxTotalLoopIterations = maxTotalLoopIterations.coerceAtLeast(1),
    )

    return try {
      val returnVal = runtime.executeProgram(program)
      // Final safety pass on all outputs
      for ((k, v) in runtime.outputs) {
        UabScriptSecurityGuard.checkScriptValueSafety(v, keyHint = k, depth = 0, line = 1, column = 1)?.let { issue ->
          return ScriptRuntimeOutcome.Failed(
            issue = issue,
            instructionCount = runtime.instructionCount,
            totalLoopIterations = runtime.totalLoopIterations,
            durationMillis = elapsedMillis(startNanos),
          )
        }
      }
      ScriptRuntimeOutcome.Succeeded(
        outputs = LinkedHashMap(runtime.outputs),
        returnValue = returnVal,
        instructionCount = runtime.instructionCount,
        totalLoopIterations = runtime.totalLoopIterations,
        durationMillis = elapsedMillis(startNanos),
      )
    } catch (ce: CancellationException) {
      throw ce
    } catch (abort: ScriptRuntimeAbort) {
      ScriptRuntimeOutcome.Failed(
        issue = abort.issue,
        instructionCount = runtime.instructionCount,
        totalLoopIterations = runtime.totalLoopIterations,
        durationMillis = elapsedMillis(startNanos),
      )
    }
  }

  private fun elapsedMillis(startNanos: Long): Long =
    ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)

  private data class RuntimeVar(
    var value: ScriptValue,
    val isConst: Boolean,
  )

  private class RuntimeState(
    inputSnapshot: Map<String, ScriptValue>,
    private val startNanos: Long,
    private val maxExecutionMillis: Long,
    private val maxInstructions: Int,
    private val maxIterationsPerLoop: Int,
    private val maxTotalLoopIterations: Int,
  ) {
    var instructionCount: Int = 0
      private set
    var totalLoopIterations: Int = 0
      private set

    val outputs = LinkedHashMap<String, ScriptValue>()
    private val scopes = ArrayDeque<MutableMap<String, RuntimeVar>>()
    private var totalVariables = 0

    init {
      val root = LinkedHashMap<String, RuntimeVar>()
      root["input"] = RuntimeVar(ScriptValue.ObjectVal(LinkedHashMap(inputSnapshot)), isConst = true)
      for ((k, v) in inputSnapshot) {
        root[k] = RuntimeVar(v, isConst = true)
      }
      totalVariables = root.size
      scopes.addLast(root)
    }

    private suspend fun stepBudget(line: Int, column: Int) {
      instructionCount++
      if (instructionCount % 32 == 0) {
        currentCoroutineContext().ensureActive()
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
        if (elapsedMs > maxExecutionMillis) {
          fail(
            ScriptErrorCategory.EXECUTION_TIMEOUT,
            "SCRIPT_EXECUTION_TIMEOUT",
            "Script exceeded maximum execution time (${maxExecutionMillis}ms).",
            line,
            column,
          )
        }
      }
      if (instructionCount > maxInstructions) {
        fail(
          ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
          "INSTRUCTION_LIMIT_EXCEEDED",
          "Script exceeded maximum instruction budget ($maxInstructions instructions).",
          line,
          column,
        )
      }
    }

    private fun fail(
      category: ScriptErrorCategory,
      code: String,
      message: String,
      line: Int,
      column: Int,
    ): Nothing {
      throw ScriptRuntimeAbort(
        ScriptDiagnosticIssue(
          category = category,
          code = code,
          message = UabScriptSecurityGuard.sanitizeDiagnosticMessage(message),
          line = line,
          column = column,
        )
      )
    }

    private fun checkValueSafe(value: ScriptValue, keyHint: String?, line: Int, column: Int): ScriptValue {
      UabScriptSecurityGuard.checkScriptValueSafety(value, keyHint, depth = 0, line = line, column = column)?.let {
        throw ScriptRuntimeAbort(it)
      }
      return value
    }

    private fun normalizeBoundedNumber(bd: BigDecimal, line: Int, column: Int): ScriptValue.NumberVal {
      val normalized = bd.stripTrailingZeros().let {
        if (it.scale() > UabScriptLimits.MAX_SAFE_NUMERIC_SCALE) {
          it.setScale(UabScriptLimits.MAX_SAFE_NUMERIC_SCALE, RoundingMode.HALF_UP).stripTrailingZeros()
        } else {
          it
        }
      }
      UabScriptSecurityGuard.validateBoundedBigDecimal(normalized, line, column)?.let {
        throw ScriptRuntimeAbort(it)
      }
      return ScriptValue.NumberVal(normalized)
    }

    private fun lookupVar(name: String): RuntimeVar? {
      for (i in scopes.indices.reversed()) {
        scopes.elementAt(i)[name]?.let { return it }
      }
      return null
    }

    suspend fun executeProgram(program: UabScriptProgram): ScriptValue {
      return try {
        executeBlock(program.statements)
        ScriptValue.NullVal
      } catch (ret: ScriptReturnSignal) {
        ret.value
      }
    }

    private suspend fun executeBlock(statements: List<UabStmt>) {
      for (stmt in statements) {
        executeStmt(stmt)
      }
    }

    private suspend fun executeStmt(stmt: UabStmt) {
      stepBudget(stmt.line, stmt.column)
      when (stmt) {
        is UabStmt.VarDeclStmt -> {
          val value = checkValueSafe(evalExpr(stmt.initializer), stmt.name, stmt.line, stmt.column)
          val scope = scopes.last()
          if (stmt.name in scope) {
            fail(
              ScriptErrorCategory.STATIC_VALIDATION_ERROR,
              "DUPLICATE_VARIABLE_DECLARATION",
              "Variable '${stmt.name}' is already declared in this scope.",
              stmt.line,
              stmt.column,
            )
          }
          totalVariables++
          if (totalVariables > UabScriptLimits.MAX_VARIABLES) {
            fail(
              ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
              "VARIABLE_LIMIT_EXCEEDED",
              "Script exceeded maximum variable limit (${UabScriptLimits.MAX_VARIABLES}).",
              stmt.line,
              stmt.column,
            )
          }
          scope[stmt.name] = RuntimeVar(value, isConst = stmt.isConst)
        }

        is UabStmt.AssignStmt -> {
          val existing = lookupVar(stmt.name)
            ?: fail(
              ScriptErrorCategory.UNDEFINED_VARIABLE,
              "UNDEFINED_VARIABLE",
              "Variable '${stmt.name}' is not defined.",
              stmt.line,
              stmt.column,
            )
          if (existing.isConst) {
            fail(
              ScriptErrorCategory.STATIC_VALIDATION_ERROR,
              "CONST_REASSIGNMENT",
              "Cannot reassign constant variable '${stmt.name}'.",
              stmt.line,
              stmt.column,
            )
          }
          existing.value = checkValueSafe(evalExpr(stmt.value), stmt.name, stmt.line, stmt.column)
        }

        is UabStmt.OutputAssignStmt -> {
          UabScriptSecurityGuard.checkIdentifierSafety(stmt.key, stmt.line, stmt.column)?.let {
            throw ScriptRuntimeAbort(it)
          }
          val value = checkValueSafe(evalExpr(stmt.value), stmt.key, stmt.line, stmt.column)
          if (stmt.key !in outputs && outputs.size >= UabScriptLimits.MAX_OBJECT_KEYS) {
            fail(
              ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
              "OUTPUT_KEY_LIMIT_EXCEEDED",
              "Output count exceeds maximum limit (${UabScriptLimits.MAX_OBJECT_KEYS}).",
              stmt.line,
              stmt.column,
            )
          }
          outputs[stmt.key] = value
        }

        is UabStmt.IfStmt -> {
          val condVal = evalExpr(stmt.condition)
          if (condVal !is ScriptValue.BooleanVal) {
            fail(
              ScriptErrorCategory.TYPE_MISMATCH,
              "IF_CONDITION_MUST_BE_BOOLEAN",
              "'if' condition must evaluate to Boolean, got ${condVal.typeName}.",
              stmt.line,
              stmt.column,
            )
          }
          val branch = if (condVal.value) stmt.thenBranch else stmt.elseBranch
          if (branch.isNotEmpty()) {
            scopes.addLast(LinkedHashMap())
            try {
              executeBlock(branch)
            } finally {
              scopes.removeLast()
            }
          }
        }

        is UabStmt.ForEachStmt -> {
          val iterVal = evalExpr(stmt.iterable)
          if (iterVal !is ScriptValue.ArrayVal) {
            fail(
              ScriptErrorCategory.TYPE_MISMATCH,
              "FOR_EACH_REQUIRES_ARRAY",
              "'for each' requires an Array, got ${iterVal.typeName}.",
              stmt.line,
              stmt.column,
            )
          }
          var perLoopCount = 0
          for ((idx, elem) in iterVal.elements.withIndex()) {
            perLoopCount++
            if (perLoopCount > maxIterationsPerLoop) {
              fail(
                ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
                "PER_LOOP_ITERATION_LIMIT_EXCEEDED",
                "Loop exceeded maximum per-loop iteration cap ($maxIterationsPerLoop).",
                stmt.line,
                stmt.column,
              )
            }
            totalLoopIterations++
            if (totalLoopIterations > maxTotalLoopIterations) {
              fail(
                ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
                "TOTAL_LOOP_ITERATION_LIMIT_EXCEEDED",
                "Script exceeded maximum total loop iteration cap ($maxTotalLoopIterations).",
                stmt.line,
                stmt.column,
              )
            }
            stepBudget(stmt.line, stmt.column)
            val loopScope = LinkedHashMap<String, RuntimeVar>()
            loopScope[stmt.itemVar] = RuntimeVar(elem, isConst = true)
            if (stmt.indexVar != null) {
              loopScope[stmt.indexVar] = RuntimeVar(ScriptValue.NumberVal(BigDecimal(idx)), isConst = true)
            }
            scopes.addLast(loopScope)
            try {
              executeBlock(stmt.body)
            } finally {
              scopes.removeLast()
            }
          }
        }

        is UabStmt.ReturnStmt -> {
          val retVal = if (stmt.expression != null) {
            checkValueSafe(evalExpr(stmt.expression), keyHint = null, line = stmt.line, column = stmt.column)
          } else {
            ScriptValue.NullVal
          }
          throw ScriptReturnSignal(retVal)
        }
      }
    }

    private suspend fun evalExpr(expr: UabExpr): ScriptValue {
      stepBudget(expr.line, expr.column)
      return when (expr) {
        is UabExpr.LiteralExpr -> expr.value

        is UabExpr.IdentifierExpr -> {
          lookupVar(expr.name)?.value
            ?: fail(
              ScriptErrorCategory.UNDEFINED_VARIABLE,
              "UNDEFINED_VARIABLE",
              "Undefined variable '${expr.name}'.",
              expr.line,
              expr.column,
            )
        }

        is UabExpr.ArrayLiteralExpr -> {
          if (expr.elements.size > UabScriptLimits.MAX_ARRAY_ELEMENTS) {
            fail(
              ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
              "ARRAY_LIMIT_EXCEEDED",
              "Array exceeds maximum size (${UabScriptLimits.MAX_ARRAY_ELEMENTS}).",
              expr.line,
              expr.column,
            )
          }
          val list = ArrayList<ScriptValue>(expr.elements.size)
          for (e in expr.elements) {
            list.add(evalExpr(e))
          }
          checkValueSafe(ScriptValue.ArrayVal(list), null, expr.line, expr.column)
        }

        is UabExpr.ObjectLiteralExpr -> {
          if (expr.entries.size > UabScriptLimits.MAX_OBJECT_KEYS) {
            fail(
              ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
              "OBJECT_KEY_LIMIT_EXCEEDED",
              "Object exceeds maximum key limit (${UabScriptLimits.MAX_OBJECT_KEYS}).",
              expr.line,
              expr.column,
            )
          }
          val map = LinkedHashMap<String, ScriptValue>(expr.entries.size)
          for ((k, vExpr) in expr.entries) {
            map[k] = evalExpr(vExpr)
          }
          checkValueSafe(ScriptValue.ObjectVal(map), null, expr.line, expr.column)
        }

        is UabExpr.MemberAccessExpr -> {
          val target = evalExpr(expr.target)
          if (target !is ScriptValue.ObjectVal) {
            fail(
              ScriptErrorCategory.TYPE_MISMATCH,
              "INVALID_MEMBER_ACCESS",
              "Cannot access property '.${expr.property}' on ${target.typeName}.",
              expr.line,
              expr.column,
            )
          }
          target.properties[expr.property] ?: ScriptValue.NullVal
        }

        is UabExpr.IndexAccessExpr -> {
          val target = evalExpr(expr.target)
          val index = evalExpr(expr.index)
          when (target) {
            is ScriptValue.ArrayVal -> {
              val i = requireExactIntIndex(index, expr.line, expr.column)
              if (i < 0 || i >= target.elements.size) {
                fail(
                  ScriptErrorCategory.INDEX_OUT_OF_BOUNDS,
                  "ARRAY_INDEX_OUT_OF_BOUNDS",
                  "Array index $i out of bounds for size ${target.elements.size}.",
                  expr.line,
                  expr.column,
                )
              }
              target.elements[i]
            }
            is ScriptValue.StringVal -> {
              val i = requireExactIntIndex(index, expr.line, expr.column)
              if (i < 0 || i >= target.value.length) {
                fail(
                  ScriptErrorCategory.INDEX_OUT_OF_BOUNDS,
                  "STRING_INDEX_OUT_OF_BOUNDS",
                  "String index $i out of bounds for length ${target.value.length}.",
                  expr.line,
                  expr.column,
                )
              }
              ScriptValue.StringVal(target.value[i].toString())
            }
            is ScriptValue.ObjectVal -> {
              if (index !is ScriptValue.StringVal) {
                fail(
                  ScriptErrorCategory.TYPE_MISMATCH,
                  "OBJECT_INDEX_MUST_BE_STRING",
                  "Object key index must be String, got ${index.typeName}.",
                  expr.line,
                  expr.column,
                )
              }
              target.properties[index.value] ?: ScriptValue.NullVal
            }
            else -> fail(
              ScriptErrorCategory.TYPE_MISMATCH,
              "INVALID_INDEX_TARGET",
              "Cannot index into value of type ${target.typeName}.",
              expr.line,
              expr.column,
            )
          }
        }

        is UabExpr.UnaryExpr -> {
          val operand = evalExpr(expr.operand)
          when (expr.operator) {
            UnaryOp.NEGATE -> {
              if (operand !is ScriptValue.NumberVal) {
                fail(
                  ScriptErrorCategory.TYPE_MISMATCH,
                  "UNARY_MINUS_REQUIRES_NUMBER",
                  "Unary '-' requires Number, got ${operand.typeName}.",
                  expr.line,
                  expr.column,
                )
              }
              normalizeBoundedNumber(operand.value.negate(), expr.line, expr.column)
            }
            UnaryOp.NOT -> {
              if (operand !is ScriptValue.BooleanVal) {
                fail(
                  ScriptErrorCategory.TYPE_MISMATCH,
                  "LOGICAL_NOT_REQUIRES_BOOLEAN",
                  "Logical '!' requires Boolean, got ${operand.typeName}.",
                  expr.line,
                  expr.column,
                )
              }
              ScriptValue.BooleanVal(!operand.value)
            }
          }
        }

        is UabExpr.BinaryExpr -> evalBinary(expr)

        is UabExpr.BuiltinCallExpr -> evalBuiltin(expr)
      }
    }

    private suspend fun evalBinary(expr: UabExpr.BinaryExpr): ScriptValue {
      // Short-circuit logical operators
      if (expr.operator == BinaryOp.AND) {
        val left = evalExpr(expr.left)
        if (left !is ScriptValue.BooleanVal) {
          fail(
            ScriptErrorCategory.TYPE_MISMATCH,
            "LOGICAL_OPERATOR_REQUIRES_BOOLEAN",
            "Operator '&&' requires Boolean operands, got ${left.typeName}.",
            expr.line,
            expr.column,
          )
        }
        if (!left.value) return ScriptValue.BooleanVal(false)
        val right = evalExpr(expr.right)
        if (right !is ScriptValue.BooleanVal) {
          fail(
            ScriptErrorCategory.TYPE_MISMATCH,
            "LOGICAL_OPERATOR_REQUIRES_BOOLEAN",
            "Operator '&&' requires Boolean operands, got ${right.typeName}.",
            expr.line,
            expr.column,
          )
        }
        return ScriptValue.BooleanVal(right.value)
      }

      if (expr.operator == BinaryOp.OR) {
        val left = evalExpr(expr.left)
        if (left !is ScriptValue.BooleanVal) {
          fail(
            ScriptErrorCategory.TYPE_MISMATCH,
            "LOGICAL_OPERATOR_REQUIRES_BOOLEAN",
            "Operator '||' requires Boolean operands, got ${left.typeName}.",
            expr.line,
            expr.column,
          )
        }
        if (left.value) return ScriptValue.BooleanVal(true)
        val right = evalExpr(expr.right)
        if (right !is ScriptValue.BooleanVal) {
          fail(
            ScriptErrorCategory.TYPE_MISMATCH,
            "LOGICAL_OPERATOR_REQUIRES_BOOLEAN",
            "Operator '||' requires Boolean operands, got ${right.typeName}.",
            expr.line,
            expr.column,
          )
        }
        return ScriptValue.BooleanVal(right.value)
      }

      val left = evalExpr(expr.left)
      val right = evalExpr(expr.right)

      return when (expr.operator) {
        BinaryOp.EQ -> ScriptValue.BooleanVal(left == right)
        BinaryOp.NEQ -> ScriptValue.BooleanVal(left != right)

        BinaryOp.ADD -> when {
          left is ScriptValue.NumberVal && right is ScriptValue.NumberVal ->
            normalizeBoundedNumber(left.value.add(right.value), expr.line, expr.column)
          left is ScriptValue.StringVal || right is ScriptValue.StringVal -> {
            val combined = left.toDisplayScalar() + right.toDisplayScalar()
            checkValueSafe(ScriptValue.StringVal(combined), null, expr.line, expr.column)
          }
          else -> fail(
            ScriptErrorCategory.TYPE_MISMATCH,
            "INVALID_ADD_OPERANDS",
            "Operator '+' cannot be applied to ${left.typeName} and ${right.typeName}.",
            expr.line,
            expr.column,
          )
        }

        BinaryOp.SUB -> {
          val (l, r) = requireNumberPair(left, right, "-", expr.line, expr.column)
          normalizeBoundedNumber(l.subtract(r), expr.line, expr.column)
        }

        BinaryOp.MUL -> {
          val (l, r) = requireNumberPair(left, right, "*", expr.line, expr.column)
          normalizeBoundedNumber(l.multiply(r), expr.line, expr.column)
        }

        BinaryOp.DIV -> {
          val (l, r) = requireNumberPair(left, right, "/", expr.line, expr.column)
          if (r.compareTo(BigDecimal.ZERO) == 0) {
            fail(
              ScriptErrorCategory.DIVISION_BY_ZERO,
              "DIVISION_BY_ZERO",
              "Division by zero.",
              expr.line,
              expr.column,
            )
          }
          normalizeBoundedNumber(l.divide(r, DIVISION_CONTEXT), expr.line, expr.column)
        }

        BinaryOp.MOD -> {
          val (l, r) = requireNumberPair(left, right, "%", expr.line, expr.column)
          if (r.compareTo(BigDecimal.ZERO) == 0) {
            fail(
              ScriptErrorCategory.DIVISION_BY_ZERO,
              "MODULO_BY_ZERO",
              "Modulo by zero.",
              expr.line,
              expr.column,
            )
          }
          normalizeBoundedNumber(l.remainder(r, DIVISION_CONTEXT), expr.line, expr.column)
        }

        BinaryOp.LT, BinaryOp.LTE, BinaryOp.GT, BinaryOp.GTE -> {
          val cmp = when {
            left is ScriptValue.NumberVal && right is ScriptValue.NumberVal ->
              left.value.compareTo(right.value)
            left is ScriptValue.StringVal && right is ScriptValue.StringVal ->
              left.value.compareTo(right.value)
            else -> fail(
              ScriptErrorCategory.TYPE_MISMATCH,
              "INVALID_COMPARISON_OPERANDS",
              "Operator '${expr.operator.symbol}' requires two Numbers or two Strings, got ${left.typeName} and ${right.typeName}.",
              expr.line,
              expr.column,
            )
          }
          val res = when (expr.operator) {
            BinaryOp.LT -> cmp < 0
            BinaryOp.LTE -> cmp <= 0
            BinaryOp.GT -> cmp > 0
            BinaryOp.GTE -> cmp >= 0
          }
          ScriptValue.BooleanVal(res)
        }

        BinaryOp.AND, BinaryOp.OR -> error("Handled above")
      }
    }

    private fun requireNumberPair(
      left: ScriptValue,
      right: ScriptValue,
      op: String,
      line: Int,
      column: Int,
    ): Pair<BigDecimal, BigDecimal> {
      if (left !is ScriptValue.NumberVal || right !is ScriptValue.NumberVal) {
        fail(
          ScriptErrorCategory.TYPE_MISMATCH,
          "ARITHMETIC_REQUIRES_NUMBERS",
          "Operator '$op' requires Number operands, got ${left.typeName} and ${right.typeName}.",
          line,
          column,
        )
      }
      return left.value to right.value
    }

    private fun requireExactIntIndex(value: ScriptValue, line: Int, column: Int): Int {
      if (value !is ScriptValue.NumberVal) {
        fail(
          ScriptErrorCategory.TYPE_MISMATCH,
          "INDEX_MUST_BE_NUMBER",
          "Index must be a Number, got ${value.typeName}.",
          line,
          column,
        )
      }
      return runCatching { value.normalized.intValueExact() }.getOrElse {
        fail(
          ScriptErrorCategory.TYPE_MISMATCH,
          "INDEX_MUST_BE_INTEGER",
          "Index must be an integer, got '${value.normalized.toPlainString()}'.",
          line,
          column,
        )
      }
    }

    private suspend fun evalBuiltin(expr: UabExpr.BuiltinCallExpr): ScriptValue {
      val spec = UabScriptBuiltins.REGISTRY[expr.functionName]
        ?: fail(
          ScriptErrorCategory.PROHIBITED_CONSTRUCT,
          "UNKNOWN_OR_PROHIBITED_FUNCTION",
          "Function '${expr.functionName}' is not a whitelisted UAB Script built-in.",
          expr.line,
          expr.column,
        )
      if (expr.arguments.size !in spec.minArgs..spec.maxArgs) {
        fail(
          ScriptErrorCategory.BUILTIN_ARGUMENT_ERROR,
          "INVALID_ARGUMENT_COUNT",
          "Built-in '${expr.functionName}' expects ${spec.minArgs}..${spec.maxArgs} argument(s), got ${expr.arguments.size}.",
          expr.line,
          expr.column,
        )
      }

      val args = ArrayList<ScriptValue>(expr.arguments.size)
      for (argExpr in expr.arguments) {
        args.add(evalExpr(argExpr))
      }

      val result: ScriptValue = when (expr.functionName) {
        "trim" -> ScriptValue.StringVal(requireString(args[0], "trim", expr).trim())
        "lower" -> ScriptValue.StringVal(requireString(args[0], "lower", expr).lowercase())
        "upper" -> ScriptValue.StringVal(requireString(args[0], "upper", expr).uppercase())
        "toString" -> ScriptValue.StringVal(args[0].toDisplayScalar())

        "substring" -> {
          val s = requireString(args[0], "substring", expr)
          val start = requireExactIntIndex(args[1], expr.line, expr.column).coerceIn(0, s.length)
          val end = if (args.size == 3) {
            requireExactIntIndex(args[2], expr.line, expr.column).coerceIn(start, s.length)
          } else {
            s.length
          }
          ScriptValue.StringVal(s.substring(start, end))
        }

        "replace" -> {
          val s = requireString(args[0], "replace", expr)
          val target = requireString(args[1], "replace", expr)
          val replacement = requireString(args[2], "replace", expr)
          val replaced = if (target.isEmpty()) s else s.replace(target, replacement)
          ScriptValue.StringVal(replaced)
        }

        "split" -> {
          val s = requireString(args[0], "split", expr)
          val delim = requireString(args[1], "split", expr)
          val parts = if (delim.isEmpty()) {
            s.map { it.toString() }
          } else {
            s.split(delim)
          }
          if (parts.size > UabScriptLimits.MAX_ARRAY_ELEMENTS) {
            fail(
              ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
              "ARRAY_LIMIT_EXCEEDED",
              "split() output (${parts.size}) exceeds maximum array size (${UabScriptLimits.MAX_ARRAY_ELEMENTS}).",
              expr.line,
              expr.column,
            )
          }
          ScriptValue.ArrayVal(parts.map { ScriptValue.StringVal(it) })
        }

        "join" -> {
          val arr = requireArray(args[0], "join", expr)
          val sep = if (args.size == 2) requireString(args[1], "join", expr) else ","
          val joined = arr.elements.joinToString(sep) { it.toDisplayScalar() }
          ScriptValue.StringVal(joined)
        }

        "startsWith" -> {
          val s = requireString(args[0], "startsWith", expr)
          val prefix = requireString(args[1], "startsWith", expr)
          ScriptValue.BooleanVal(s.startsWith(prefix))
        }

        "endsWith" -> {
          val s = requireString(args[0], "endsWith", expr)
          val suffix = requireString(args[1], "endsWith", expr)
          ScriptValue.BooleanVal(s.endsWith(suffix))
        }

        "contains" -> when (val container = args[0]) {
          is ScriptValue.StringVal -> {
            val sub = requireString(args[1], "contains", expr)
            ScriptValue.BooleanVal(container.value.contains(sub))
          }
          is ScriptValue.ArrayVal -> {
            ScriptValue.BooleanVal(container.elements.any { it == args[1] })
          }
          else -> fail(
            ScriptErrorCategory.BUILTIN_ARGUMENT_ERROR,
            "INVALID_ARGUMENT_TYPE",
            "contains() first argument must be String or Array, got ${container.typeName}.",
            expr.line,
            expr.column,
          )
        }

        "length", "count" -> when (val v = args[0]) {
          is ScriptValue.StringVal -> ScriptValue.NumberVal(BigDecimal(v.value.length))
          is ScriptValue.ArrayVal -> ScriptValue.NumberVal(BigDecimal(v.elements.size))
          is ScriptValue.ObjectVal -> ScriptValue.NumberVal(BigDecimal(v.properties.size))
          else -> fail(
            ScriptErrorCategory.BUILTIN_ARGUMENT_ERROR,
            "INVALID_ARGUMENT_TYPE",
            "${expr.functionName}() requires String, Array, or Object, got ${v.typeName}.",
            expr.line,
            expr.column,
          )
        }

        "toNumber" -> when (val v = args[0]) {
          is ScriptValue.NumberVal -> v
          is ScriptValue.BooleanVal -> ScriptValue.NumberVal(if (v.value) BigDecimal.ONE else BigDecimal.ZERO)
          is ScriptValue.StringVal -> {
            val cleaned = v.value.trim().replace(",", "")
            val bd = runCatching { BigDecimal(cleaned) }.getOrNull()
              ?: fail(
                ScriptErrorCategory.BUILTIN_ARGUMENT_ERROR,
                "INVALID_NUMBER_CONVERSION",
                "Cannot convert '${v.value}' to Number.",
                expr.line,
                expr.column,
              )
            normalizeBoundedNumber(bd, expr.line, expr.column)
          }
          else -> fail(
            ScriptErrorCategory.BUILTIN_ARGUMENT_ERROR,
            "INVALID_NUMBER_CONVERSION",
            "Cannot convert ${v.typeName} to Number.",
            expr.line,
            expr.column,
          )
        }

        "round" -> {
          val n = requireNumber(args[0], "round", expr)
          val decimals = if (args.size == 2) {
            requireExactIntIndex(args[1], expr.line, expr.column).coerceIn(0, UabScriptLimits.MAX_SAFE_NUMERIC_SCALE)
          } else {
            0
          }
          normalizeBoundedNumber(n.setScale(decimals, RoundingMode.HALF_UP), expr.line, expr.column)
        }

        "floor" -> {
          val n = requireNumber(args[0], "floor", expr)
          normalizeBoundedNumber(n.setScale(0, RoundingMode.FLOOR), expr.line, expr.column)
        }

        "ceil" -> {
          val n = requireNumber(args[0], "ceil", expr)
          normalizeBoundedNumber(n.setScale(0, RoundingMode.CEILING), expr.line, expr.column)
        }

        "abs" -> {
          val n = requireNumber(args[0], "abs", expr)
          normalizeBoundedNumber(n.abs(), expr.line, expr.column)
        }

        "min" -> {
          val nums = extractNumericVarargs(args, "min", expr)
          normalizeBoundedNumber(nums.min(), expr.line, expr.column)
        }

        "max" -> {
          val nums = extractNumericVarargs(args, "max", expr)
          normalizeBoundedNumber(nums.max(), expr.line, expr.column)
        }

        "clamp" -> {
          val v = requireNumber(args[0], "clamp", expr)
          val lo = requireNumber(args[1], "clamp", expr)
          val hi = requireNumber(args[2], "clamp", expr)
          if (lo > hi) {
            fail(
              ScriptErrorCategory.BUILTIN_ARGUMENT_ERROR,
              "INVALID_CLAMP_RANGE",
              "clamp() minimum cannot be greater than maximum.",
              expr.line,
              expr.column,
            )
          }
          val clamped = when {
            v < lo -> lo
            v > hi -> hi
            else -> v
          }
          normalizeBoundedNumber(clamped, expr.line, expr.column)
        }

        "sum" -> {
          val arr = requireArray(args[0], "sum", expr)
          var total = BigDecimal.ZERO
          for (elem in arr.elements) {
            val n = requireNumber(elem, "sum", expr)
            total = total.add(n)
          }
          normalizeBoundedNumber(total, expr.line, expr.column)
        }

        "avg" -> {
          val arr = requireArray(args[0], "avg", expr)
          if (arr.elements.isEmpty()) {
            ScriptValue.NumberVal(BigDecimal.ZERO)
          } else {
            var total = BigDecimal.ZERO
            for (elem in arr.elements) {
              total = total.add(requireNumber(elem, "avg", expr))
            }
            val mean = total.divide(BigDecimal(arr.elements.size), DIVISION_CONTEXT)
            normalizeBoundedNumber(mean, expr.line, expr.column)
          }
        }

        "first" -> {
          val arr = requireArray(args[0], "first", expr)
          arr.elements.firstOrNull() ?: ScriptValue.NullVal
        }

        "last" -> {
          val arr = requireArray(args[0], "last", expr)
          arr.elements.lastOrNull() ?: ScriptValue.NullVal
        }

        "slice" -> {
          val arr = requireArray(args[0], "slice", expr)
          val start = requireExactIntIndex(args[1], expr.line, expr.column).coerceIn(0, arr.elements.size)
          val end = if (args.size == 3) {
            requireExactIntIndex(args[2], expr.line, expr.column).coerceIn(start, arr.elements.size)
          } else {
            arr.elements.size
          }
          ScriptValue.ArrayVal(arr.elements.subList(start, min(end, arr.elements.size)).toList())
        }

        "append" -> {
          val arr = requireArray(args[0], "append", expr)
          if (arr.elements.size + 1 > UabScriptLimits.MAX_ARRAY_ELEMENTS) {
            fail(
              ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
              "ARRAY_LIMIT_EXCEEDED",
              "append() exceeds maximum array size (${UabScriptLimits.MAX_ARRAY_ELEMENTS}).",
              expr.line,
              expr.column,
            )
          }
          ScriptValue.ArrayVal(arr.elements + args[1])
        }

        "keys" -> {
          val obj = requireObject(args[0], "keys", expr)
          ScriptValue.ArrayVal(obj.properties.keys.map { ScriptValue.StringVal(it) })
        }

        "values" -> {
          val obj = requireObject(args[0], "values", expr)
          ScriptValue.ArrayVal(obj.properties.values.toList())
        }

        "hasKey" -> {
          val obj = requireObject(args[0], "hasKey", expr)
          val key = requireString(args[1], "hasKey", expr)
          ScriptValue.BooleanVal(key in obj.properties)
        }

        "isEmpty" -> when (val v = args[0]) {
          is ScriptValue.NullVal -> ScriptValue.BooleanVal(true)
          is ScriptValue.StringVal -> ScriptValue.BooleanVal(v.value.isEmpty())
          is ScriptValue.ArrayVal -> ScriptValue.BooleanVal(v.elements.isEmpty())
          is ScriptValue.ObjectVal -> ScriptValue.BooleanVal(v.properties.isEmpty())
          else -> ScriptValue.BooleanVal(false)
        }

        "coalesce" -> args.firstOrNull { it !is ScriptValue.NullVal } ?: ScriptValue.NullVal

        "typeOf" -> ScriptValue.StringVal(args[0].typeName)

        "toBoolean" -> when (val v = args[0]) {
          is ScriptValue.BooleanVal -> v
          is ScriptValue.NumberVal -> ScriptValue.BooleanVal(v.value.compareTo(BigDecimal.ZERO) != 0)
          is ScriptValue.StringVal -> ScriptValue.BooleanVal(
            v.value.trim().equals("true", ignoreCase = true) || v.value.trim() == "1"
          )
          is ScriptValue.NullVal -> ScriptValue.BooleanVal(false)
          is ScriptValue.ArrayVal -> ScriptValue.BooleanVal(v.elements.isNotEmpty())
          is ScriptValue.ObjectVal -> ScriptValue.BooleanVal(v.properties.isNotEmpty())
        }

        "isNull" -> ScriptValue.BooleanVal(args[0] is ScriptValue.NullVal)
        "isNumber" -> ScriptValue.BooleanVal(args[0] is ScriptValue.NumberVal)
        "isString" -> ScriptValue.BooleanVal(args[0] is ScriptValue.StringVal)
        "isBoolean" -> ScriptValue.BooleanVal(args[0] is ScriptValue.BooleanVal)
        "isArray" -> ScriptValue.BooleanVal(args[0] is ScriptValue.ArrayVal)
        "isObject" -> ScriptValue.BooleanVal(args[0] is ScriptValue.ObjectVal)

        else -> fail(
          ScriptErrorCategory.PROHIBITED_CONSTRUCT,
          "UNKNOWN_OR_PROHIBITED_FUNCTION",
          "Built-in '${expr.functionName}' is not implemented.",
          expr.line,
          expr.column,
        )
      }

      return checkValueSafe(result, null, expr.line, expr.column)
    }

    private fun requireString(v: ScriptValue, fn: String, expr: UabExpr): String {
      if (v !is ScriptValue.StringVal) {
        fail(
          ScriptErrorCategory.BUILTIN_ARGUMENT_ERROR,
          "INVALID_ARGUMENT_TYPE",
          "$fn() expects String argument, got ${v.typeName}.",
          expr.line,
          expr.column,
        )
      }
      return v.value
    }

    private fun requireNumber(v: ScriptValue, fn: String, expr: UabExpr): BigDecimal {
      if (v !is ScriptValue.NumberVal) {
        fail(
          ScriptErrorCategory.BUILTIN_ARGUMENT_ERROR,
          "INVALID_ARGUMENT_TYPE",
          "$fn() expects Number argument, got ${v.typeName}.",
          expr.line,
          expr.column,
        )
      }
      return v.value
    }

    private fun requireArray(v: ScriptValue, fn: String, expr: UabExpr): ScriptValue.ArrayVal {
      if (v !is ScriptValue.ArrayVal) {
        fail(
          ScriptErrorCategory.BUILTIN_ARGUMENT_ERROR,
          "INVALID_ARGUMENT_TYPE",
          "$fn() expects Array argument, got ${v.typeName}.",
          expr.line,
          expr.column,
        )
      }
      return v
    }

    private fun requireObject(v: ScriptValue, fn: String, expr: UabExpr): ScriptValue.ObjectVal {
      if (v !is ScriptValue.ObjectVal) {
        fail(
          ScriptErrorCategory.BUILTIN_ARGUMENT_ERROR,
          "INVALID_ARGUMENT_TYPE",
          "$fn() expects Object argument, got ${v.typeName}.",
          expr.line,
          expr.column,
        )
      }
      return v
    }

    private fun extractNumericVarargs(
      args: List<ScriptValue>,
      fn: String,
      expr: UabExpr,
    ): List<BigDecimal> {
      val list = if (args.size == 1 && args[0] is ScriptValue.ArrayVal) {
        val elems = (args[0] as ScriptValue.ArrayVal).elements
        if (elems.isEmpty()) {
          fail(
            ScriptErrorCategory.BUILTIN_ARGUMENT_ERROR,
            "EMPTY_COLLECTION",
            "$fn() cannot operate on an empty array.",
            expr.line,
            expr.column,
          )
        }
        elems.map { requireNumber(it, fn, expr) }
      } else {
        args.map { requireNumber(it, fn, expr) }
      }
      return list
    }
  }
}
