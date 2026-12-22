package com.uab.scripting

import java.math.BigDecimal

sealed interface ParseOutcome {
  data class Success(val program: UabScriptProgram) : ParseOutcome
  data class Failure(val issue: ScriptDiagnosticIssue) : ParseOutcome
}

private class ScriptParseAbort(val issue: ScriptDiagnosticIssue) : RuntimeException(issue.message)

/**
 * Deterministic recursive-descent parser for UAB Script.
 * Enforces AST node limit (<= 4,000) and nesting depth limit (<= 32) during parsing.
 */
object UabScriptParser {

  fun parse(
    tokens: List<UabToken>,
    maxAstNodes: Int = UabScriptLimits.MAX_AST_NODES,
    maxNestingDepth: Int = UabScriptLimits.MAX_NESTING_DEPTH,
  ): ParseOutcome {
    return try {
      val state = ParserState(tokens, maxAstNodes, maxNestingDepth)
      val program = state.parseProgram()
      ParseOutcome.Success(program)
    } catch (e: ScriptParseAbort) {
      ParseOutcome.Failure(e.issue)
    }
  }

  private class ParserState(
    private val tokens: List<UabToken>,
    private val maxAstNodes: Int,
    private val maxNestingDepth: Int,
  ) {
    private var cursor = 0
    private var astNodes = 0
    private var currentDepth = 0
    private var observedMaxDepth = 0

    private fun countNode(token: UabToken) {
      astNodes++
      if (astNodes > maxAstNodes) {
        abort(
          category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
          code = "AST_NODE_LIMIT_EXCEEDED",
          message = "Script exceeds maximum AST node limit ($maxAstNodes nodes).",
          token = token,
        )
      }
    }

    private inline fun <T> withDepth(token: UabToken, block: () -> T): T {
      currentDepth++
      if (currentDepth > maxNestingDepth) {
        abort(
          category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
          code = "NESTING_DEPTH_LIMIT_EXCEEDED",
          message = "Script exceeds maximum nesting depth ($maxNestingDepth levels).",
          token = token,
        )
      }
      if (currentDepth > observedMaxDepth) {
        observedMaxDepth = currentDepth
      }
      return try {
        block()
      } finally {
        currentDepth--
      }
    }

    private fun peek(offset: Int = 0): UabToken {
      val idx = (cursor + offset).coerceAtMost(tokens.lastIndex)
      return tokens[idx]
    }

    private fun isAtEnd(): Boolean = peek().type == UabTokenType.EOF

    private fun advance(): UabToken {
      val tok = peek()
      if (!isAtEnd()) cursor++
      return tok
    }

    private fun match(vararg types: UabTokenType): Boolean {
      if (peek().type in types) {
        advance()
        return true
      }
      return false
    }

    private fun expect(type: UabTokenType, code: String, message: String): UabToken {
      val tok = peek()
      if (tok.type == type) return advance()
      abort(ScriptErrorCategory.SYNTAX_ERROR, code, message, tok)
    }

    private fun consumeOptionalSemicolons() {
      while (peek().type == UabTokenType.SEMICOLON) {
        advance()
      }
    }

    private fun abort(
      category: ScriptErrorCategory,
      code: String,
      message: String,
      token: UabToken,
    ): Nothing {
      throw ScriptParseAbort(
        ScriptDiagnosticIssue(
          category = category,
          code = code,
          message = message,
          line = token.line,
          column = token.column,
        )
      )
    }

    fun parseProgram(): UabScriptProgram {
      val startTok = peek()
      countNode(startTok)
      val statements = mutableListOf<UabStmt>()
      consumeOptionalSemicolons()
      while (!isAtEnd()) {
        statements.add(parseStatement())
        consumeOptionalSemicolons()
      }
      return UabScriptProgram(
        statements = statements,
        astNodeCount = astNodes,
        maxNestingDepth = observedMaxDepth,
        line = startTok.line,
        column = startTok.column,
      )
    }

    private fun parseStatement(): UabStmt {
      val tok = peek()
      return when (tok.type) {
        UabTokenType.LET -> parseVarDecl(isConst = false)
        UabTokenType.CONST -> parseVarDecl(isConst = true)
        UabTokenType.SET -> parseSetStatement()
        UabTokenType.EMIT -> parseEmitStatement()
        UabTokenType.IF -> parseIfStatement()
        UabTokenType.FOR -> parseForEachStatement()
        UabTokenType.RETURN -> parseReturnStatement()
        UabTokenType.IDENTIFIER -> parseIdentifierLedStatement()
        else -> abort(
          category = ScriptErrorCategory.SYNTAX_ERROR,
          code = "UNEXPECTED_STATEMENT_TOKEN",
          message = "Unexpected token '${tok.lexeme}' at start of statement (line ${tok.line}, col ${tok.column}).",
          token = tok,
        )
      }
    }

    private fun parseVarDecl(isConst: Boolean): UabStmt.VarDeclStmt {
      val kw = advance()
      countNode(kw)
      val ident = expect(
        UabTokenType.IDENTIFIER,
        "EXPECTED_VARIABLE_NAME",
        "Expected variable identifier after '${kw.lexeme}'.",
      )
      expect(
        UabTokenType.ASSIGN,
        "EXPECTED_ASSIGNMENT_OPERATOR",
        "Expected '=' after variable '${ident.lexeme}'.",
      )
      val initExpr = parseExpression()
      return UabStmt.VarDeclStmt(
        name = ident.lexeme,
        initializer = initExpr,
        isConst = isConst,
        line = kw.line,
        column = kw.column,
      )
    }

    private fun parseSetStatement(): UabStmt {
      val setTok = advance()
      countNode(setTok)
      val ident = expect(
        UabTokenType.IDENTIFIER,
        "EXPECTED_VARIABLE_NAME",
        "Expected variable name after 'set'.",
      )
      if (ident.lexeme == "output" && match(UabTokenType.DOT)) {
        val keyTok = expect(
          UabTokenType.IDENTIFIER,
          "EXPECTED_OUTPUT_KEY",
          "Expected output property name after 'output.'.",
        )
        expect(
          UabTokenType.ASSIGN,
          "EXPECTED_ASSIGNMENT_OPERATOR",
          "Expected '=' in output assignment.",
        )
        val expr = parseExpression()
        return UabStmt.OutputAssignStmt(
          key = keyTok.lexeme,
          value = expr,
          line = setTok.line,
          column = setTok.column,
        )
      }
      expect(
        UabTokenType.ASSIGN,
        "EXPECTED_ASSIGNMENT_OPERATOR",
        "Expected '=' after 'set ${ident.lexeme}'.",
      )
      val value = parseExpression()
      return UabStmt.AssignStmt(
        name = ident.lexeme,
        value = value,
        line = setTok.line,
        column = setTok.column,
      )
    }

    private fun parseEmitStatement(): UabStmt.OutputAssignStmt {
      val emitTok = advance()
      countNode(emitTok)
      val keyTok = peek()
      val key = when (keyTok.type) {
        UabTokenType.IDENTIFIER, UabTokenType.STRING -> advance().lexeme
        else -> abort(
          ScriptErrorCategory.SYNTAX_ERROR,
          "EXPECTED_EMIT_KEY",
          "Expected output key identifier or string after 'emit'.",
          keyTok,
        )
      }
      if (!match(UabTokenType.ASSIGN) && !match(UabTokenType.COLON)) {
        abort(
          ScriptErrorCategory.SYNTAX_ERROR,
          "EXPECTED_EMIT_ASSIGN",
          "Expected '=' or ':' after 'emit $key'.",
          peek(),
        )
      }
      val valueExpr = parseExpression()
      return UabStmt.OutputAssignStmt(
        key = key,
        value = valueExpr,
        line = emitTok.line,
        column = emitTok.column,
      )
    }

    private fun parseIdentifierLedStatement(): UabStmt {
      val identTok = advance()
      countNode(identTok)

      // Check for prohibited construct keywords written as statements (e.g., while(...), eval(...), function(...))
      val lower = identTok.lexeme.lowercase()
      if (lower in setOf("while", "do", "function", "fun", "def", "eval", "import", "package", "class")) {
        abort(
          category = ScriptErrorCategory.PROHIBITED_CONSTRUCT,
          code = "PROHIBITED_LANGUAGE_CONSTRUCT",
          message = "Construct '${identTok.lexeme}' is prohibited in UAB Script. Use bounded 'for each' loops and built-in functions only.",
          token = identTok,
        )
      }

      // setOutput("key", expr)
      if (identTok.lexeme == "setOutput" && match(UabTokenType.LPAREN)) {
        val keyTok = expect(
          UabTokenType.STRING,
          "EXPECTED_OUTPUT_KEY_STRING",
          "Expected string literal output key as first argument to setOutput(\"key\", value).",
        )
        expect(
          UabTokenType.COMMA,
          "EXPECTED_COMMA",
          "Expected ',' after output key in setOutput(\"${keyTok.lexeme}\", value).",
        )
        val valueExpr = parseExpression()
        expect(
          UabTokenType.RPAREN,
          "EXPECTED_RPAREN",
          "Expected ')' after value in setOutput(\"${keyTok.lexeme}\", value).",
        )
        return UabStmt.OutputAssignStmt(
          key = keyTok.lexeme,
          value = valueExpr,
          line = identTok.line,
          column = identTok.column,
        )
      }

      // output.key = expr or output["key"] = expr
      if (identTok.lexeme == "output") {
        if (match(UabTokenType.DOT)) {
          val propTok = expect(
            UabTokenType.IDENTIFIER,
            "EXPECTED_OUTPUT_KEY",
            "Expected output property name after 'output.'.",
          )
          expect(
            UabTokenType.ASSIGN,
            "EXPECTED_ASSIGNMENT_OPERATOR",
            "Expected '=' after 'output.${propTok.lexeme}'.",
          )
          val valueExpr = parseExpression()
          return UabStmt.OutputAssignStmt(
            key = propTok.lexeme,
            value = valueExpr,
            line = identTok.line,
            column = identTok.column,
          )
        } else if (match(UabTokenType.LBRACKET)) {
          val keyTok = expect(
            UabTokenType.STRING,
            "EXPECTED_OUTPUT_KEY_STRING",
            "Expected string literal key inside 'output[...]'.",
          )
          expect(
            UabTokenType.RBRACKET,
            "EXPECTED_RBRACKET",
            "Expected ']' after output key.",
          )
          expect(
            UabTokenType.ASSIGN,
            "EXPECTED_ASSIGNMENT_OPERATOR",
            "Expected '=' after 'output[\"${keyTok.lexeme}\"]'.",
          )
          val valueExpr = parseExpression()
          return UabStmt.OutputAssignStmt(
            key = keyTok.lexeme,
            value = valueExpr,
            line = identTok.line,
            column = identTok.column,
          )
        }
      }

      if (match(UabTokenType.ASSIGN)) {
        val valueExpr = parseExpression()
        return UabStmt.AssignStmt(
          name = identTok.lexeme,
          value = valueExpr,
          line = identTok.line,
          column = identTok.column,
        )
      }

      abort(
        category = ScriptErrorCategory.SYNTAX_ERROR,
        code = "INVALID_STATEMENT",
        message = "Expected variable assignment '=' after '${identTok.lexeme}' (standalone expression statements are not permitted).",
        token = peek(),
      )
    }

    private fun parseIfStatement(): UabStmt.IfStmt {
      val ifTok = advance()
      countNode(ifTok)
      return withDepth(ifTok) {
        val hasParen = match(UabTokenType.LPAREN)
        val condition = parseExpression()
        if (hasParen) {
          expect(
            UabTokenType.RPAREN,
            "EXPECTED_RPAREN",
            "Expected ')' after if condition.",
          )
        }
        val thenBranch = parseBlock("if")
        val elseBranch = if (match(UabTokenType.ELSE)) {
          if (peek().type == UabTokenType.IF) {
            listOf(parseIfStatement())
          } else {
            parseBlock("else")
          }
        } else {
          emptyList()
        }
        UabStmt.IfStmt(
          condition = condition,
          thenBranch = thenBranch,
          elseBranch = elseBranch,
          line = ifTok.line,
          column = ifTok.column,
        )
      }
    }

    private fun parseForEachStatement(): UabStmt.ForEachStmt {
      val forTok = advance()
      countNode(forTok)
      return withDepth(forTok) {
        // Supports:
        // for each item in list { ... }
        // for each (item in list) { ... }
        // for each item, idx in list { ... }
        // for (item in list) { ... }
        match(UabTokenType.EACH)
        val hasParen = match(UabTokenType.LPAREN)
        if (!hasParen) {
          match(UabTokenType.EACH)
        }
        val itemTok = expect(
          UabTokenType.IDENTIFIER,
          "EXPECTED_LOOP_VARIABLE",
          "Expected loop item variable identifier in 'for each' statement.",
        )
        val indexVar = if (match(UabTokenType.COMMA)) {
          expect(
            UabTokenType.IDENTIFIER,
            "EXPECTED_LOOP_INDEX_VARIABLE",
            "Expected loop index variable identifier after ','.",
          ).lexeme
        } else {
          null
        }
        if (!match(UabTokenType.IN)) {
          abort(
            category = ScriptErrorCategory.PROHIBITED_CONSTRUCT,
            code = "UNBOUNDED_FOR_LOOP_PROHIBITED",
            message = "Only bounded 'for each <item> in <collection>' loops are permitted in UAB Script.",
            token = peek(),
          )
        }
        val iterable = parseExpression()
        if (hasParen) {
          expect(
            UabTokenType.RPAREN,
            "EXPECTED_RPAREN",
            "Expected ')' after 'for each' header.",
          )
        }
        val body = parseBlock("for each")
        UabStmt.ForEachStmt(
          itemVar = itemTok.lexeme,
          indexVar = indexVar,
          iterable = iterable,
          body = body,
          line = forTok.line,
          column = forTok.column,
        )
      }
    }

    private fun parseReturnStatement(): UabStmt.ReturnStmt {
      val retTok = advance()
      countNode(retTok)
      val next = peek()
      val expr = if (next.type == UabTokenType.SEMICOLON ||
        next.type == UabTokenType.RBRACE ||
        next.type == UabTokenType.EOF
      ) {
        null
      } else {
        parseExpression()
      }
      return UabStmt.ReturnStmt(
        expression = expr,
        line = retTok.line,
        column = retTok.column,
      )
    }

    private fun parseBlock(contextName: String): List<UabStmt> {
      expect(
        UabTokenType.LBRACE,
        "EXPECTED_LBRACE",
        "Expected '{' to open $contextName block.",
      )
      val stmts = mutableListOf<UabStmt>()
      consumeOptionalSemicolons()
      while (!isAtEnd() && peek().type != UabTokenType.RBRACE) {
        stmts.add(parseStatement())
        consumeOptionalSemicolons()
      }
      expect(
        UabTokenType.RBRACE,
        "EXPECTED_RBRACE",
        "Expected '}' to close $contextName block.",
      )
      return stmts
    }

    private fun parseExpression(): UabExpr {
      val tok = peek()
      return withDepth(tok) {
        parseLogicalOr()
      }
    }

    private fun parseLogicalOr(): UabExpr {
      var left = parseLogicalAnd()
      while (peek().type == UabTokenType.OR_OR || peek().type == UabTokenType.OR) {
        val opTok = advance()
        countNode(opTok)
        val right = parseLogicalAnd()
        left = UabExpr.BinaryExpr(
          operator = BinaryOp.OR,
          left = left,
          right = right,
          line = opTok.line,
          column = opTok.column,
        )
      }
      return left
    }

    private fun parseLogicalAnd(): UabExpr {
      var left = parseEquality()
      while (peek().type == UabTokenType.AND_AND || peek().type == UabTokenType.AND) {
        val opTok = advance()
        countNode(opTok)
        val right = parseEquality()
        left = UabExpr.BinaryExpr(
          operator = BinaryOp.AND,
          left = left,
          right = right,
          line = opTok.line,
          column = opTok.column,
        )
      }
      return left
    }

    private fun parseEquality(): UabExpr {
      var left = parseComparison()
      while (peek().type == UabTokenType.EQ || peek().type == UabTokenType.NEQ) {
        val opTok = advance()
        countNode(opTok)
        val op = if (opTok.type == UabTokenType.EQ) BinaryOp.EQ else BinaryOp.NEQ
        val right = parseComparison()
        left = UabExpr.BinaryExpr(op, left, right, opTok.line, opTok.column)
      }
      return left
    }

    private fun parseComparison(): UabExpr {
      var left = parseAdditive()
      while (
        peek().type == UabTokenType.LT ||
        peek().type == UabTokenType.LTE ||
        peek().type == UabTokenType.GT ||
        peek().type == UabTokenType.GTE
      ) {
        val opTok = advance()
        countNode(opTok)
        val op = when (opTok.type) {
          UabTokenType.LT -> BinaryOp.LT
          UabTokenType.LTE -> BinaryOp.LTE
          UabTokenType.GT -> BinaryOp.GT
          UabTokenType.GTE -> BinaryOp.GTE
          else -> error("unreachable")
        }
        val right = parseAdditive()
        left = UabExpr.BinaryExpr(op, left, right, opTok.line, opTok.column)
      }
      return left
    }

    private fun parseAdditive(): UabExpr {
      var left = parseMultiplicative()
      while (peek().type == UabTokenType.PLUS || peek().type == UabTokenType.MINUS) {
        val opTok = advance()
        countNode(opTok)
        val op = if (opTok.type == UabTokenType.PLUS) BinaryOp.ADD else BinaryOp.SUB
        val right = parseMultiplicative()
        left = UabExpr.BinaryExpr(op, left, right, opTok.line, opTok.column)
      }
      return left
    }

    private fun parseMultiplicative(): UabExpr {
      var left = parseUnary()
      while (
        peek().type == UabTokenType.STAR ||
        peek().type == UabTokenType.SLASH ||
        peek().type == UabTokenType.PERCENT
      ) {
        val opTok = advance()
        countNode(opTok)
        val op = when (opTok.type) {
          UabTokenType.STAR -> BinaryOp.MUL
          UabTokenType.SLASH -> BinaryOp.DIV
          UabTokenType.PERCENT -> BinaryOp.MOD
          else -> error("unreachable")
        }
        val right = parseUnary()
        left = UabExpr.BinaryExpr(op, left, right, opTok.line, opTok.column)
      }
      return left
    }

    private fun parseUnary(): UabExpr {
      val tok = peek()
      if (tok.type == UabTokenType.MINUS || tok.type == UabTokenType.BANG || tok.type == UabTokenType.NOT) {
        val opTok = advance()
        countNode(opTok)
        val op = if (opTok.type == UabTokenType.MINUS) UnaryOp.NEGATE else UnaryOp.NOT
        val operand = withDepth(opTok) { parseUnary() }
        return UabExpr.UnaryExpr(op, operand, opTok.line, opTok.column)
      }
      return parsePostfix()
    }

    private fun parsePostfix(): UabExpr {
      var expr = parsePrimary()
      while (true) {
        when (peek().type) {
          UabTokenType.DOT -> {
            val dotTok = advance()
            countNode(dotTok)
            val propTok = expect(
              UabTokenType.IDENTIFIER,
              "EXPECTED_PROPERTY_NAME",
              "Expected property identifier after '.'.",
            )
            if (peek().type == UabTokenType.LPAREN) {
              abort(
                category = ScriptErrorCategory.PROHIBITED_CONSTRUCT,
                code = "METHOD_INVOCATION_PROHIBITED",
                message = "Object method calls ('${propTok.lexeme}(...)') are prohibited; use built-in functions like '${propTok.lexeme}(target, ...)' instead.",
                token = propTok,
              )
            }
            expr = UabExpr.MemberAccessExpr(
              target = expr,
              property = propTok.lexeme,
              line = dotTok.line,
              column = dotTok.column,
            )
          }

          UabTokenType.LBRACKET -> {
            val brTok = advance()
            countNode(brTok)
            val indexExpr = parseExpression()
            expect(
              UabTokenType.RBRACKET,
              "EXPECTED_RBRACKET",
              "Expected ']' after index expression.",
            )
            expr = UabExpr.IndexAccessExpr(
              target = expr,
              index = indexExpr,
              line = brTok.line,
              column = brTok.column,
            )
          }

          UabTokenType.LPAREN -> {
            val lpTok = peek()
            abort(
              category = ScriptErrorCategory.PROHIBITED_CONSTRUCT,
              code = "DYNAMIC_CALL_PROHIBITED",
              message = "Dynamic or indirect function calls are prohibited in UAB Script.",
              token = lpTok,
            )
          }

          else -> break
        }
      }
      return expr
    }

    private fun parsePrimary(): UabExpr {
      val tok = peek()
      return when (tok.type) {
        UabTokenType.NUMBER -> {
          val numTok = advance()
          countNode(numTok)
          val bd = runCatching { BigDecimal(numTok.lexeme) }.getOrNull()
            ?: abort(
              ScriptErrorCategory.SYNTAX_ERROR,
              "MALFORMED_NUMBER",
              "Invalid number literal '${numTok.lexeme}'.",
              numTok,
            )
          UabScriptSecurityGuard.validateBoundedBigDecimal(bd, numTok.line, numTok.column)?.let {
            throw ScriptParseAbort(it)
          }
          UabExpr.LiteralExpr(ScriptValue.NumberVal(bd.stripTrailingZeros()), numTok.line, numTok.column)
        }

        UabTokenType.STRING -> {
          val strTok = advance()
          countNode(strTok)
          UabExpr.LiteralExpr(ScriptValue.StringVal(strTok.lexeme), strTok.line, strTok.column)
        }

        UabTokenType.TRUE -> {
          val tTok = advance()
          countNode(tTok)
          UabExpr.LiteralExpr(ScriptValue.BooleanVal(true), tTok.line, tTok.column)
        }

        UabTokenType.FALSE -> {
          val fTok = advance()
          countNode(fTok)
          UabExpr.LiteralExpr(ScriptValue.BooleanVal(false), fTok.line, fTok.column)
        }

        UabTokenType.NULL -> {
          val nTok = advance()
          countNode(nTok)
          UabExpr.LiteralExpr(ScriptValue.NullVal, nTok.line, nTok.column)
        }

        UabTokenType.LPAREN -> {
          val lp = advance()
          countNode(lp)
          val inner = parseExpression()
          expect(
            UabTokenType.RPAREN,
            "EXPECTED_RPAREN",
            "Expected ')' after grouped expression.",
          )
          inner
        }

        UabTokenType.LBRACKET -> parseArrayLiteral()

        UabTokenType.LBRACE -> parseObjectLiteral()

        UabTokenType.IDENTIFIER -> {
          val idTok = advance()
          countNode(idTok)
          if (match(UabTokenType.LPAREN)) {
            val args = mutableListOf<UabExpr>()
            if (peek().type != UabTokenType.RPAREN) {
              do {
                args.add(parseExpression())
              } while (match(UabTokenType.COMMA))
            }
            expect(
              UabTokenType.RPAREN,
              "EXPECTED_RPAREN",
              "Expected ')' after arguments to '${idTok.lexeme}'.",
            )
            UabExpr.BuiltinCallExpr(
              functionName = idTok.lexeme,
              arguments = args,
              line = idTok.line,
              column = idTok.column,
            )
          } else {
            UabExpr.IdentifierExpr(
              name = idTok.lexeme,
              line = idTok.line,
              column = idTok.column,
            )
          }
        }

        else -> abort(
          category = ScriptErrorCategory.SYNTAX_ERROR,
          code = "UNEXPECTED_EXPRESSION_TOKEN",
          message = "Unexpected token '${tok.lexeme}' in expression (line ${tok.line}, col ${tok.column}).",
          token = tok,
        )
      }
    }

    private fun parseArrayLiteral(): UabExpr.ArrayLiteralExpr {
      val lb = advance()
      countNode(lb)
      return withDepth(lb) {
        val elements = mutableListOf<UabExpr>()
        if (peek().type != UabTokenType.RBRACKET) {
          do {
            if (peek().type == UabTokenType.RBRACKET) break
            elements.add(parseExpression())
            if (elements.size > UabScriptLimits.MAX_ARRAY_ELEMENTS) {
              abort(
                ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
                "ARRAY_LIMIT_EXCEEDED",
                "Array literal exceeds maximum element limit (${UabScriptLimits.MAX_ARRAY_ELEMENTS}).",
                lb,
              )
            }
          } while (match(UabTokenType.COMMA))
        }
        expect(
          UabTokenType.RBRACKET,
          "EXPECTED_RBRACKET",
          "Expected ']' to close array literal.",
        )
        UabExpr.ArrayLiteralExpr(elements, lb.line, lb.column)
      }
    }

    private fun parseObjectLiteral(): UabExpr.ObjectLiteralExpr {
      val lbrace = advance()
      countNode(lbrace)
      return withDepth(lbrace) {
        val entries = mutableListOf<Pair<String, UabExpr>>()
        if (peek().type != UabTokenType.RBRACE) {
          do {
            if (peek().type == UabTokenType.RBRACE) break
            val keyTok = peek()
            val key = when (keyTok.type) {
              UabTokenType.IDENTIFIER, UabTokenType.STRING -> advance().lexeme
              else -> abort(
                ScriptErrorCategory.SYNTAX_ERROR,
                "EXPECTED_OBJECT_KEY",
                "Expected object key identifier or string literal.",
                keyTok,
              )
            }
            expect(
              UabTokenType.COLON,
              "EXPECTED_COLON",
              "Expected ':' after object key '$key'.",
            )
            val valExpr = parseExpression()
            entries.add(key to valExpr)
            if (entries.size > UabScriptLimits.MAX_OBJECT_KEYS) {
              abort(
                ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
                "OBJECT_KEY_LIMIT_EXCEEDED",
                "Object literal exceeds maximum property limit (${UabScriptLimits.MAX_OBJECT_KEYS}).",
                lbrace,
              )
            }
          } while (match(UabTokenType.COMMA))
        }
        expect(
          UabTokenType.RBRACE,
          "EXPECTED_RBRACE",
          "Expected '}' to close object literal.",
        )
        UabExpr.ObjectLiteralExpr(entries, lbrace.line, lbrace.column)
      }
    }
  }
}
