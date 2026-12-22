package com.uab.scripting

enum class UabTokenType {
  // Keywords
  LET,
  CONST,
  SET,
  IF,
  ELSE,
  FOR,
  EACH,
  IN,
  RETURN,
  EMIT,
  TRUE,
  FALSE,
  NULL,
  AND,
  OR,
  NOT,

  // Literals & identifiers
  IDENTIFIER,
  NUMBER,
  STRING,

  // Operators & punctuation
  PLUS,          // +
  MINUS,         // -
  STAR,          // *
  SLASH,         // /
  PERCENT,       // %
  ASSIGN,        // =
  EQ,            // ==
  NEQ,           // !=
  LT,            // <
  LTE,           // <=
  GT,            // >
  GTE,           // >=
  AND_AND,       // &&
  OR_OR,         // ||
  BANG,          // !
  LPAREN,        // (
  RPAREN,        // )
  LBRACE,        // {
  RBRACE,        // }
  LBRACKET,      // [
  RBRACKET,      // ]
  COMMA,         // ,
  COLON,         // :
  SEMICOLON,     // ;
  DOT,           // .

  EOF,
}

data class UabToken(
  val type: UabTokenType,
  val lexeme: String,
  val line: Int,
  val column: Int,
)

sealed interface LexerOutcome {
  data class Success(val tokens: List<UabToken>) : LexerOutcome
  data class Failure(val issue: ScriptDiagnosticIssue) : LexerOutcome
}

/**
 * Deterministic, bounded lexer for UAB Script.
 * Enforces source byte size (<= 32 KB) and token count (<= 8,000) limits.
 */
object UabScriptLexer {

  private val keywords: Map<String, UabTokenType> = mapOf(
    "let" to UabTokenType.LET,
    "var" to UabTokenType.LET,
    "const" to UabTokenType.CONST,
    "set" to UabTokenType.SET,
    "if" to UabTokenType.IF,
    "else" to UabTokenType.ELSE,
    "for" to UabTokenType.FOR,
    "each" to UabTokenType.EACH,
    "in" to UabTokenType.IN,
    "return" to UabTokenType.RETURN,
    "emit" to UabTokenType.EMIT,
    "true" to UabTokenType.TRUE,
    "false" to UabTokenType.FALSE,
    "null" to UabTokenType.NULL,
    "and" to UabTokenType.AND,
    "or" to UabTokenType.OR,
    "not" to UabTokenType.NOT,
  )

  fun tokenize(
    source: String,
    maxSourceBytes: Int = UabScriptLimits.MAX_SOURCE_BYTES,
    maxTokens: Int = UabScriptLimits.MAX_TOKENS,
  ): LexerOutcome {
    val utf8Bytes = source.toByteArray(Charsets.UTF_8).size
    if (utf8Bytes > maxSourceBytes) {
      return LexerOutcome.Failure(
        ScriptDiagnosticIssue(
          category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
          code = "SOURCE_SIZE_LIMIT_EXCEEDED",
          message = "Script source size ($utf8Bytes bytes) exceeds maximum allowed limit ($maxSourceBytes bytes / 32 KB).",
          line = 1,
          column = 1,
        )
      )
    }

    val tokens = ArrayList<UabToken>(minOf(source.length / 2 + 4, maxTokens + 2))
    var i = 0
    val len = source.length
    var line = 1
    var col = 1

    fun addToken(type: UabTokenType, lexeme: String, tokenLine: Int, tokenCol: Int): ScriptDiagnosticIssue? {
      if (type != UabTokenType.EOF && tokens.size >= maxTokens) {
        return ScriptDiagnosticIssue(
          category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
          code = "TOKEN_LIMIT_EXCEEDED",
          message = "Script exceeds maximum token limit ($maxTokens tokens).",
          line = tokenLine,
          column = tokenCol,
        )
      }
      tokens.add(UabToken(type, lexeme, tokenLine, tokenCol))
      return null
    }

    while (i < len) {
      val ch = source[i]

      // Whitespace
      if (ch == ' ' || ch == '\t' || ch == '\r') {
        i++
        col++
        continue
      }
      if (ch == '\n') {
        i++
        line++
        col = 1
        continue
      }

      // Single-line comment //
      if (ch == '/' && i + 1 < len && source[i + 1] == '/') {
        i += 2
        col += 2
        while (i < len && source[i] != '\n') {
          i++
          col++
        }
        continue
      }

      // Block comment /* ... */
      if (ch == '/' && i + 1 < len && source[i + 1] == '*') {
        val commentStartLine = line
        val commentStartCol = col
        i += 2
        col += 2
        var closed = false
        while (i < len) {
          if (source[i] == '*' && i + 1 < len && source[i + 1] == '/') {
            i += 2
            col += 2
            closed = true
            break
          }
          if (source[i] == '\n') {
            line++
            col = 1
          } else {
            col++
          }
          i++
        }
        if (!closed) {
          return LexerOutcome.Failure(
            ScriptDiagnosticIssue(
              category = ScriptErrorCategory.SYNTAX_ERROR,
              code = "UNTERMINATED_BLOCK_COMMENT",
              message = "Unterminated block comment starting at line $commentStartLine, column $commentStartCol.",
              line = commentStartLine,
              column = commentStartCol,
            )
          )
        }
        continue
      }

      val startLine = line
      val startCol = col

      // String literal "..." or '...'
      if (ch == '"' || ch == '\'') {
        val quote = ch
        i++
        col++
        val sb = StringBuilder()
        var closed = false
        while (i < len) {
          val c = source[i]
          if (c == quote) {
            i++
            col++
            closed = true
            break
          }
          if (c == '\n' || c == '\r') {
            return LexerOutcome.Failure(
              ScriptDiagnosticIssue(
                category = ScriptErrorCategory.SYNTAX_ERROR,
                code = "UNTERMINATED_STRING_LITERAL",
                message = "Unterminated string literal at line $startLine, column $startCol.",
                line = startLine,
                column = startCol,
              )
            )
          }
          if (c == '\\') {
            if (i + 1 >= len) {
              return LexerOutcome.Failure(
                ScriptDiagnosticIssue(
                  category = ScriptErrorCategory.SYNTAX_ERROR,
                  code = "UNTERMINATED_STRING_LITERAL",
                  message = "Unterminated escape sequence in string literal at line $line, column $col.",
                  line = startLine,
                  column = startCol,
                )
              )
            }
            val next = source[i + 1]
            when (next) {
              'n' -> {
                sb.append('\n')
                i += 2
                col += 2
              }
              't' -> {
                sb.append('\t')
                i += 2
                col += 2
              }
              'r' -> {
                sb.append('\r')
                i += 2
                col += 2
              }
              '"' -> {
                sb.append('"')
                i += 2
                col += 2
              }
              '\'' -> {
                sb.append('\'')
                i += 2
                col += 2
              }
              '\\' -> {
                sb.append('\\')
                i += 2
                col += 2
              }
              'u' -> {
                if (i + 5 >= len) {
                  return LexerOutcome.Failure(
                    ScriptDiagnosticIssue(
                      category = ScriptErrorCategory.SYNTAX_ERROR,
                      code = "INVALID_UNICODE_ESCAPE",
                      message = "Incomplete unicode escape in string literal at line $line, column $col.",
                      line = line,
                      column = col,
                    )
                  )
                }
                val hex = source.substring(i + 2, i + 6)
                val codePoint = hex.toIntOrNull(16)
                  ?: return LexerOutcome.Failure(
                    ScriptDiagnosticIssue(
                      category = ScriptErrorCategory.SYNTAX_ERROR,
                      code = "INVALID_UNICODE_ESCAPE",
                      message = "Invalid unicode escape '\\u$hex' at line $line, column $col.",
                      line = line,
                      column = col,
                    )
                  )
                sb.append(codePoint.toChar())
                i += 6
                col += 6
              }
              else -> {
                return LexerOutcome.Failure(
                  ScriptDiagnosticIssue(
                    category = ScriptErrorCategory.SYNTAX_ERROR,
                    code = "INVALID_ESCAPE_SEQUENCE",
                    message = "Unsupported escape sequence '\\$next' at line $line, column $col.",
                    line = line,
                    column = col,
                  )
                )
              }
            }
          } else {
            sb.append(c)
            i++
            col++
          }
          if (sb.length > UabScriptLimits.MAX_STRING_LENGTH) {
            return LexerOutcome.Failure(
              ScriptDiagnosticIssue(
                category = ScriptErrorCategory.RESOURCE_LIMIT_EXCEEDED,
                code = "STRING_LENGTH_LIMIT_EXCEEDED",
                message = "String literal exceeds maximum length (${UabScriptLimits.MAX_STRING_LENGTH} characters).",
                line = startLine,
                column = startCol,
              )
            )
          }
        }
        if (!closed) {
          return LexerOutcome.Failure(
            ScriptDiagnosticIssue(
              category = ScriptErrorCategory.SYNTAX_ERROR,
              code = "UNTERMINATED_STRING_LITERAL",
              message = "Unterminated string literal starting at line $startLine, column $startCol.",
              line = startLine,
              column = startCol,
            )
          )
        }
        addToken(UabTokenType.STRING, sb.toString(), startLine, startCol)?.let {
          return LexerOutcome.Failure(it)
        }
        continue
      }

      // Number literal
      if (ch.isDigit()) {
        val startIdx = i
        while (i < len && source[i].isDigit()) {
          i++
          col++
        }
        if (i < len && source[i] == '.' && i + 1 < len && source[i + 1].isDigit()) {
          i++
          col++
          while (i < len && source[i].isDigit()) {
            i++
            col++
          }
        }
        if (i < len && (source[i].isLetter() || source[i] == '_')) {
          return LexerOutcome.Failure(
            ScriptDiagnosticIssue(
              category = ScriptErrorCategory.SYNTAX_ERROR,
              code = "MALFORMED_NUMBER_TOKEN",
              message = "Invalid number token at line $startLine, column $startCol.",
              line = startLine,
              column = startCol,
            )
          )
        }
        val numText = source.substring(startIdx, i)
        addToken(UabTokenType.NUMBER, numText, startLine, startCol)?.let {
          return LexerOutcome.Failure(it)
        }
        continue
      }

      // Identifier or keyword
      if (ch.isLetter() || ch == '_') {
        val startIdx = i
        while (i < len && (source[i].isLetterOrDigit() || source[i] == '_')) {
          i++
          col++
        }
        val ident = source.substring(startIdx, i)
        val kwType = keywords[ident]
        addToken(kwType ?: UabTokenType.IDENTIFIER, ident, startLine, startCol)?.let {
          return LexerOutcome.Failure(it)
        }
        continue
      }

      // Two-character operators
      if (i + 1 < len) {
        val two = source.substring(i, i + 2)
        val twoType = when (two) {
          "==" -> UabTokenType.EQ
          "!=" -> UabTokenType.NEQ
          "<=" -> UabTokenType.LTE
          ">=" -> UabTokenType.GTE
          "&&" -> UabTokenType.AND_AND
          "||" -> UabTokenType.OR_OR
          else -> null
        }
        if (twoType != null) {
          i += 2
          col += 2
          addToken(twoType, two, startLine, startCol)?.let {
            return LexerOutcome.Failure(it)
          }
          continue
        }
      }

      // Single-character operators and delimiters
      val singleType = when (ch) {
        '+' -> UabTokenType.PLUS
        '-' -> UabTokenType.MINUS
        '*' -> UabTokenType.STAR
        '/' -> UabTokenType.SLASH
        '%' -> UabTokenType.PERCENT
        '=' -> UabTokenType.ASSIGN
        '<' -> UabTokenType.LT
        '>' -> UabTokenType.GT
        '!' -> UabTokenType.BANG
        '(' -> UabTokenType.LPAREN
        ')' -> UabTokenType.RPAREN
        '{' -> UabTokenType.LBRACE
        '}' -> UabTokenType.RBRACE
        '[' -> UabTokenType.LBRACKET
        ']' -> UabTokenType.RBRACKET
        ',' -> UabTokenType.COMMA
        ':' -> UabTokenType.COLON
        ';' -> UabTokenType.SEMICOLON
        '.' -> UabTokenType.DOT
        else -> null
      }
      if (singleType != null) {
        i++
        col++
        addToken(singleType, ch.toString(), startLine, startCol)?.let {
          return LexerOutcome.Failure(it)
        }
        continue
      }

      return LexerOutcome.Failure(
        ScriptDiagnosticIssue(
          category = ScriptErrorCategory.SYNTAX_ERROR,
          code = "UNEXPECTED_CHARACTER",
          message = "Unexpected character '$ch' at line $startLine, column $startCol.",
          line = startLine,
          column = startCol,
        )
      )
    }

    tokens.add(UabToken(UabTokenType.EOF, "", line, col))
    return LexerOutcome.Success(tokens)
  }
}
