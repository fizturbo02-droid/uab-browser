package com.uab.scripting

import java.math.BigDecimal

/**
 * Static validator for UAB Script.
 * Runs Lexer + Parser + static AST and security checks before persistence or execution.
 */
object UabScriptValidator {

  private enum class InferredType {
    STRING,
    NUMBER,
    BOOLEAN,
    NULL,
    ARRAY,
    OBJECT,
    DYNAMIC,
  }

  private data class VarSymbol(
    val name: String,
    val isConst: Boolean,
    var inferredType: InferredType,
  )

  fun validateSource(
    sourceCode: String,
    declaredInputs: Collection<String> = emptyList(),
  ): ScriptStaticValidationResult {
    if (sourceCode.isBlank()) {
      return ScriptStaticValidationResult(
        issues = listOf(
          ScriptDiagnosticIssue(
            category = ScriptErrorCategory.SYNTAX_ERROR,
            code = "EMPTY_SCRIPT_SOURCE",
            message = "Script source code cannot be empty.",
            line = 1,
            column = 1,
          )
        )
      )
    }

    val lexRes = UabScriptLexer.tokenize(sourceCode)
    if (lexRes is LexerOutcome.Failure) {
      return ScriptStaticValidationResult(issues = listOf(lexRes.issue))
    }
    val tokens = (lexRes as LexerOutcome.Success).tokens

    val parseRes = UabScriptParser.parse(tokens)
    if (parseRes is ParseOutcome.Failure) {
      return ScriptStaticValidationResult(
        issues = listOf(parseRes.issue),
        tokenCount = tokens.size,
      )
    }
    val program = (parseRes as ParseOutcome.Success).program
    val issues = validateProgramAst(program, declaredInputs)
    return ScriptStaticValidationResult(
      issues = issues,
      tokenCount = tokens.size,
      astNodeCount = program.astNodeCount,
      maxNestingDepth = program.maxNestingDepth,
    )
  }

  fun validateProgramAst(
    program: UabScriptProgram,
    declaredInputs: Collection<String> = emptyList(),
  ): List<ScriptDiagnosticIssue> {
    val issues = mutableListOf<ScriptDiagnosticIssue>()

    if (program.statements.isEmpty()) {
      issues.add(
        ScriptDiagnosticIssue(
          category = ScriptErrorCategory.STATIC_VALIDATION_ERROR,
          code = "EMPTY_SCRIPT_BODY",
          message = "Script must contain at least one statement.",
          line = program.line,
          column = program.column,
        )
      )
      return issues
    }

    val scopes = ArrayDeque<MutableMap<String, VarSymbol>>()
    val rootScope = LinkedHashMap<String, VarSymbol>()
    rootScope["input"] = VarSymbol("input", isConst = true, inferredType = InferredType.OBJECT)
    for (inputName in declaredInputs) {
      val trimmed = inputName.trim()
      if (trimmed.isNotEmpty()) {
        UabScriptSecurityGuard.checkIdentifierSafety(trimmed, 1, 1)?.let { issues.add(it) }
        rootScope[trimmed] = VarSymbol(trimmed, isConst = true, inferredType = InferredType.DYNAMIC)
      }
    }
    scopes.addLast(rootScope)

    var totalDeclaredVariables = rootScope.size

    fun lookupSymbol(name: String): VarSymbol? {
      for (i in scopes.indices.reversed()) {
        scopes.elementAt(i)[name]?.let { return it }
      }
      return null
    }

    fun inferExpr(expr: UabExpr): InferredType {
      return when (expr) {
        is UabExpr.LiteralExpr -> {
          UabScriptSecurityGuard.checkScriptValueSafety(expr.value, keyHint = null, depth = 0, line = expr.line, column = expr.column)
            ?.let { issues.add(it) }
          when (expr.value) {
            is ScriptValue.StringVal -> InferredType.STRING
            is ScriptValue.NumberVal -> InferredType.NUMBER
            is ScriptValue.BooleanVal -> InferredType.BOOLEAN
            is ScriptValue.NullVal -> InferredType.NULL
            is ScriptValue.ArrayVal -> InferredType.ARRAY
            is ScriptValue.ObjectVal -> InferredType.OBJECT
          }
        }

        is UabExpr.IdentifierExpr -> {
          if (expr.name != "input") {
            UabScriptSecurityGuard.checkIdentifierSafety(expr.name, expr.line, expr.column)?.let {
              issues.add(it)
            }
          }
          val sym = lookupSymbol(expr.name)
          sym?.inferredType ?: InferredType.DYNAMIC
        }

        is UabExpr.ArrayLiteralExpr -> {
          if (expr.elements.size > UabScriptLimits.MAX_ARRAY_ELEMENTS) {
            issues.add(
              ScriptDiagnosticIssue(
                category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
                code = "ARRAY_LIMIT_EXCEEDED",
                message = "Array literal exceeds maximum size (${UabScriptLimits.MAX_ARRAY_ELEMENTS}).",
                line = expr.line,
                column = expr.column,
              )
            )
          }
          expr.elements.forEach { inferExpr(it) }
          InferredType.ARRAY
        }

        is UabExpr.ObjectLiteralExpr -> {
          val seenKeys = mutableSetOf<String>()
          for ((k, v) in expr.entries) {
            if (!seenKeys.add(k)) {
              issues.add(
                ScriptDiagnosticIssue(
                  category = ScriptErrorCategory.STATIC_VALIDATION_ERROR,
                  code = "DUPLICATE_OBJECT_KEY",
                  message = "Duplicate key '$k' in object literal.",
                  line = expr.line,
                  column = expr.column,
                )
              )
            }
            if (UabScriptSecurityGuard.isProhibitedHostIdentifier(k)) {
              issues.add(
                ScriptDiagnosticIssue(
                  category = ScriptErrorCategory.PROHIBITED_CONSTRUCT,
                  code = "PROHIBITED_OBJECT_KEY",
                  message = "Object key '$k' is prohibited by sandbox policy.",
                  line = expr.line,
                  column = expr.column,
                )
              )
            }
            UabScriptSecurityGuard.checkLiteralOrTextSafety(k, keyHint = k, line = expr.line, column = expr.column)
              ?.let { issues.add(it) }
            inferExpr(v)
          }
          InferredType.OBJECT
        }

        is UabExpr.MemberAccessExpr -> {
          val targetType = inferExpr(expr.target)
          UabScriptSecurityGuard.checkIdentifierSafety(expr.property, expr.line, expr.column)?.let {
            issues.add(it)
          }
          if (targetType != InferredType.DYNAMIC && targetType != InferredType.OBJECT) {
            issues.add(
              ScriptDiagnosticIssue(
                category = ScriptErrorCategory.TYPE_MISMATCH,
                code = "INVALID_MEMBER_ACCESS",
                message = "Cannot access property '.${expr.property}' on value of type $targetType.",
                line = expr.line,
                column = expr.column,
              )
            )
          }
          InferredType.DYNAMIC
        }

        is UabExpr.IndexAccessExpr -> {
          val targetType = inferExpr(expr.target)
          val idxType = inferExpr(expr.index)
          if (targetType != InferredType.DYNAMIC &&
            targetType != InferredType.ARRAY &&
            targetType != InferredType.OBJECT &&
            targetType != InferredType.STRING
          ) {
            issues.add(
              ScriptDiagnosticIssue(
                category = ScriptErrorCategory.TYPE_MISMATCH,
                code = "INVALID_INDEX_TARGET",
                message = "Cannot index into value of type $targetType.",
                line = expr.line,
                column = expr.column,
              )
            )
          }
          if (targetType == InferredType.ARRAY && idxType != InferredType.DYNAMIC && idxType != InferredType.NUMBER) {
            issues.add(
              ScriptDiagnosticIssue(
                category = ScriptErrorCategory.TYPE_MISMATCH,
                code = "ARRAY_INDEX_MUST_BE_NUMBER",
                message = "Array index must be a Number, got $idxType.",
                line = expr.line,
                column = expr.column,
              )
            )
          }
          InferredType.DYNAMIC
        }

        is UabExpr.UnaryExpr -> {
          val opType = inferExpr(expr.operand)
          when (expr.operator) {
            UnaryOp.NEGATE -> {
              if (opType != InferredType.DYNAMIC && opType != InferredType.NUMBER) {
                issues.add(
                  ScriptDiagnosticIssue(
                    category = ScriptErrorCategory.TYPE_MISMATCH,
                    code = "UNARY_MINUS_REQUIRES_NUMBER",
                    message = "Unary '-' requires a Number operand, got $opType.",
                    line = expr.line,
                    column = expr.column,
                  )
                )
              }
              InferredType.NUMBER
            }
            UnaryOp.NOT -> {
              if (opType != InferredType.DYNAMIC && opType != InferredType.BOOLEAN) {
                issues.add(
                  ScriptDiagnosticIssue(
                    category = ScriptErrorCategory.TYPE_MISMATCH,
                    code = "LOGICAL_NOT_REQUIRES_BOOLEAN",
                    message = "Logical '!' requires a Boolean operand, got $opType.",
                    line = expr.line,
                    column = expr.column,
                  )
                )
              }
              InferredType.BOOLEAN
            }
          }
        }

        is UabExpr.BinaryExpr -> {
          val lt = inferExpr(expr.left)
          val rt = inferExpr(expr.right)
          when (expr.operator) {
            BinaryOp.ADD -> {
              val validAdd = (lt == InferredType.DYNAMIC || rt == InferredType.DYNAMIC) ||
                (lt == InferredType.NUMBER && rt == InferredType.NUMBER) ||
                (lt == InferredType.STRING || rt == InferredType.STRING)
              if (!validAdd) {
                issues.add(
                  ScriptDiagnosticIssue(
                    category = ScriptErrorCategory.TYPE_MISMATCH,
                    code = "INVALID_ADD_OPERANDS",
                    message = "Operator '+' cannot be applied to $lt and $rt.",
                    line = expr.line,
                    column = expr.column,
                  )
                )
              }
              if (lt == InferredType.STRING || rt == InferredType.STRING) InferredType.STRING
              else if (lt == InferredType.NUMBER && rt == InferredType.NUMBER) InferredType.NUMBER
              else InferredType.DYNAMIC
            }

            BinaryOp.SUB, BinaryOp.MUL, BinaryOp.DIV, BinaryOp.MOD -> {
              if ((lt != InferredType.DYNAMIC && lt != InferredType.NUMBER) ||
                (rt != InferredType.DYNAMIC && rt != InferredType.NUMBER)
              ) {
                issues.add(
                  ScriptDiagnosticIssue(
                    category = ScriptErrorCategory.TYPE_MISMATCH,
                    code = "ARITHMETIC_REQUIRES_NUMBERS",
                    message = "Operator '${expr.operator.symbol}' requires Number operands, got $lt and $rt.",
                    line = expr.line,
                    column = expr.column,
                  )
                )
              }
              if ((expr.operator == BinaryOp.DIV || expr.operator == BinaryOp.MOD) &&
                expr.right is UabExpr.LiteralExpr &&
                expr.right.value is ScriptValue.NumberVal &&
                expr.right.value.value.compareTo(BigDecimal.ZERO) == 0
              ) {
                issues.add(
                  ScriptDiagnosticIssue(
                    category = ScriptErrorCategory.DIVISION_BY_ZERO,
                    code = "STATIC_DIVISION_BY_ZERO",
                    message = "Division or modulo by zero literal is not allowed.",
                    line = expr.line,
                    column = expr.column,
                  )
                )
              }
              InferredType.NUMBER
            }

            BinaryOp.LT, BinaryOp.LTE, BinaryOp.GT, BinaryOp.GTE -> {
              val bothNumbers = (lt == InferredType.NUMBER || lt == InferredType.DYNAMIC) &&
                (rt == InferredType.NUMBER || rt == InferredType.DYNAMIC)
              val bothStrings = (lt == InferredType.STRING || lt == InferredType.DYNAMIC) &&
                (rt == InferredType.STRING || rt == InferredType.DYNAMIC)
              if (!bothNumbers && !bothStrings) {
                issues.add(
                  ScriptDiagnosticIssue(
                    category = ScriptErrorCategory.TYPE_MISMATCH,
                    code = "INVALID_COMPARISON_OPERANDS",
                    message = "Comparison '${expr.operator.symbol}' requires two Numbers or two Strings, got $lt and $rt.",
                    line = expr.line,
                    column = expr.column,
                  )
                )
              }
              InferredType.BOOLEAN
            }

            BinaryOp.EQ, BinaryOp.NEQ -> InferredType.BOOLEAN

            BinaryOp.AND, BinaryOp.OR -> {
              if ((lt != InferredType.DYNAMIC && lt != InferredType.BOOLEAN) ||
                (rt != InferredType.DYNAMIC && rt != InferredType.BOOLEAN)
              ) {
                issues.add(
                  ScriptDiagnosticIssue(
                    category = ScriptErrorCategory.TYPE_MISMATCH,
                    code = "LOGICAL_OPERATOR_REQUIRES_BOOLEAN",
                    message = "Logical operator '${expr.operator.symbol}' requires Boolean operands, got $lt and $rt.",
                    line = expr.line,
                    column = expr.column,
                  )
                )
              }
              InferredType.BOOLEAN
            }
          }
        }

        is UabExpr.BuiltinCallExpr -> {
          if (UabScriptSecurityGuard.isProhibitedHostIdentifier(expr.functionName)) {
            issues.add(
              ScriptDiagnosticIssue(
                category = ScriptErrorCategory.PROHIBITED_CONSTRUCT,
                code = "PROHIBITED_FUNCTION_CALL",
                message = "Call to '${expr.functionName}' is prohibited by UAB Script sandbox policy.",
                line = expr.line,
                column = expr.column,
              )
            )
          } else {
            val spec = UabScriptBuiltins.REGISTRY[expr.functionName]
            if (spec == null) {
              issues.add(
                ScriptDiagnosticIssue(
                  category = ScriptErrorCategory.PROHIBITED_CONSTRUCT,
                  code = "UNKNOWN_OR_PROHIBITED_FUNCTION",
                  message = "Function '${expr.functionName}' is not a whitelisted UAB Script built-in function.",
                  line = expr.line,
                  column = expr.column,
                )
              )
            } else if (expr.arguments.size !in spec.minArgs..spec.maxArgs) {
              issues.add(
                ScriptDiagnosticIssue(
                  category = ScriptErrorCategory.BUILTIN_ARGUMENT_ERROR,
                  code = "INVALID_ARGUMENT_COUNT",
                  message = "Built-in '${expr.functionName}' expects ${spec.minArgs}..${spec.maxArgs} argument(s), got ${expr.arguments.size}.",
                  line = expr.line,
                  column = expr.column,
                )
              )
            }
          }
          expr.arguments.forEach { inferExpr(it) }
          when (expr.functionName) {
            "trim", "lower", "upper", "substring", "replace", "join", "toString", "typeOf" -> InferredType.STRING
            "length", "toNumber", "round", "floor", "ceil", "abs", "min", "max", "clamp", "count", "sum", "avg" -> InferredType.NUMBER
            "contains", "startsWith", "endsWith", "isEmpty", "hasKey", "isNull", "isNumber", "isString", "isBoolean", "isArray", "isObject" -> InferredType.BOOLEAN
            "split", "keys", "values", "slice", "append" -> InferredType.ARRAY
            else -> InferredType.DYNAMIC
          }
        }
      }
    }

    fun checkStmt(stmt: UabStmt) {
      when (stmt) {
        is UabStmt.VarDeclStmt -> {
          if (stmt.name == "input" || stmt.name == "output") {
            issues.add(
              ScriptDiagnosticIssue(
                category = ScriptErrorCategory.STATIC_VALIDATION_ERROR,
                code = "RESERVED_IDENTIFIER",
                message = "Identifier '${stmt.name}' is reserved and cannot be redeclared.",
                line = stmt.line,
                column = stmt.column,
              )
            )
          } else {
            UabScriptSecurityGuard.checkIdentifierSafety(stmt.name, stmt.line, stmt.column)?.let {
              issues.add(it)
            }
          }
          val initType = inferExpr(stmt.initializer)
          val currentScope = scopes.last()
          if (stmt.name in currentScope) {
            issues.add(
              ScriptDiagnosticIssue(
                category = ScriptErrorCategory.STATIC_VALIDATION_ERROR,
                code = "DUPLICATE_VARIABLE_DECLARATION",
                message = "Variable '${stmt.name}' is already declared in this scope.",
                line = stmt.line,
                column = stmt.column,
              )
            )
          } else {
            totalDeclaredVariables++
            if (totalDeclaredVariables > UabScriptLimits.MAX_VARIABLES) {
              issues.add(
                ScriptDiagnosticIssue(
                  category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
                  code = "VARIABLE_LIMIT_EXCEEDED",
                  message = "Script declares more than ${UabScriptLimits.MAX_VARIABLES} variables.",
                  line = stmt.line,
                  column = stmt.column,
                )
              )
            }
            currentScope[stmt.name] = VarSymbol(stmt.name, isConst = stmt.isConst, inferredType = initType)
          }
        }

        is UabStmt.AssignStmt -> {
          if (stmt.name == "input" || stmt.name == "output") {
            issues.add(
              ScriptDiagnosticIssue(
                category = ScriptErrorCategory.STATIC_VALIDATION_ERROR,
                code = "RESERVED_IDENTIFIER",
                message = "Cannot assign directly to reserved identifier '${stmt.name}'. Use 'output.<key> = ...' for outputs.",
                line = stmt.line,
                column = stmt.column,
              )
            )
          } else {
            UabScriptSecurityGuard.checkIdentifierSafety(stmt.name, stmt.line, stmt.column)?.let {
              issues.add(it)
            }
          }
          val rhsType = inferExpr(stmt.value)
          val existing = lookupSymbol(stmt.name)
          if (existing == null) {
            issues.add(
              ScriptDiagnosticIssue(
                category = ScriptErrorCategory.UNDEFINED_VARIABLE,
                code = "ASSIGN_TO_UNDECLARED_VARIABLE",
                message = "Variable '${stmt.name}' must be declared with 'let' before assignment.",
                line = stmt.line,
                column = stmt.column,
              )
            )
          } else if (existing.isConst) {
            issues.add(
              ScriptDiagnosticIssue(
                category = ScriptErrorCategory.STATIC_VALIDATION_ERROR,
                code = "CONST_REASSIGNMENT",
                message = "Cannot reassign constant or read-only input variable '${stmt.name}'.",
                line = stmt.line,
                column = stmt.column,
              )
            )
          } else {
            existing.inferredType = rhsType
          }
        }

        is UabStmt.OutputAssignStmt -> {
          UabScriptSecurityGuard.checkIdentifierSafety(stmt.key, stmt.line, stmt.column)?.let {
            issues.add(it)
          }
          inferExpr(stmt.value)
        }

        is UabStmt.IfStmt -> {
          val condType = inferExpr(stmt.condition)
          if (condType != InferredType.DYNAMIC && condType != InferredType.BOOLEAN) {
            issues.add(
              ScriptDiagnosticIssue(
                category = ScriptErrorCategory.TYPE_MISMATCH,
                code = "IF_CONDITION_MUST_BE_BOOLEAN",
                message = "'if' condition must evaluate to a Boolean, got $condType.",
                line = stmt.line,
                column = stmt.column,
              )
            )
          }
          scopes.addLast(LinkedHashMap())
          stmt.thenBranch.forEach { checkStmt(it) }
          scopes.removeLast()

          if (stmt.elseBranch.isNotEmpty()) {
            scopes.addLast(LinkedHashMap())
            stmt.elseBranch.forEach { checkStmt(it) }
            scopes.removeLast()
          }
        }

        is UabStmt.ForEachStmt -> {
          UabScriptSecurityGuard.checkIdentifierSafety(stmt.itemVar, stmt.line, stmt.column)?.let {
            issues.add(it)
          }
          if (stmt.indexVar != null) {
            UabScriptSecurityGuard.checkIdentifierSafety(stmt.indexVar, stmt.line, stmt.column)?.let {
              issues.add(it)
            }
          }
          val iterType = inferExpr(stmt.iterable)
          if (iterType != InferredType.DYNAMIC && iterType != InferredType.ARRAY) {
            issues.add(
              ScriptDiagnosticIssue(
                category = ScriptErrorCategory.TYPE_MISMATCH,
                code = "FOR_EACH_REQUIRES_ARRAY",
                message = "'for each' loop requires an Array collection, got $iterType.",
                line = stmt.line,
                column = stmt.column,
              )
            )
          }
          val loopScope = LinkedHashMap<String, VarSymbol>()
          loopScope[stmt.itemVar] = VarSymbol(stmt.itemVar, isConst = true, inferredType = InferredType.DYNAMIC)
          if (stmt.indexVar != null) {
            loopScope[stmt.indexVar] = VarSymbol(stmt.indexVar, isConst = true, inferredType = InferredType.NUMBER)
          }
          scopes.addLast(loopScope)
          stmt.body.forEach { checkStmt(it) }
          scopes.removeLast()
        }

        is UabStmt.ReturnStmt -> {
          if (stmt.expression != null) {
            inferExpr(stmt.expression)
          }
        }
      }
    }

    program.statements.forEach { checkStmt(it) }
    return issues
  }
}
