package com.uab.scripting

/**
 * Immutable AST nodes for the sandboxed UAB Script language.
 */
data class UabScriptProgram(
  val statements: List<UabStmt>,
  val astNodeCount: Int,
  val maxNestingDepth: Int,
  val line: Int = 1,
  val column: Int = 1,
)

enum class BinaryOp(val symbol: String) {
  ADD("+"),
  SUB("-"),
  MUL("*"),
  DIV("/"),
  MOD("%"),
  EQ("=="),
  NEQ("!="),
  LT("<"),
  LTE("<="),
  GT(">"),
  GTE(">="),
  AND("&&"),
  OR("||"),
}

enum class UnaryOp(val symbol: String) {
  NEGATE("-"),
  NOT("!"),
}

sealed interface UabStmt {
  val line: Int
  val column: Int

  data class VarDeclStmt(
    val name: String,
    val initializer: UabExpr,
    val isConst: Boolean,
    override val line: Int,
    override val column: Int,
  ) : UabStmt

  data class AssignStmt(
    val name: String,
    val value: UabExpr,
    override val line: Int,
    override val column: Int,
  ) : UabStmt

  data class OutputAssignStmt(
    val key: String,
    val value: UabExpr,
    override val line: Int,
    override val column: Int,
  ) : UabStmt

  data class IfStmt(
    val condition: UabExpr,
    val thenBranch: List<UabStmt>,
    val elseBranch: List<UabStmt>,
    override val line: Int,
    override val column: Int,
  ) : UabStmt

  data class ForEachStmt(
    val itemVar: String,
    val indexVar: String?,
    val iterable: UabExpr,
    val body: List<UabStmt>,
    override val line: Int,
    override val column: Int,
  ) : UabStmt

  data class ReturnStmt(
    val expression: UabExpr?,
    override val line: Int,
    override val column: Int,
  ) : UabStmt
}

sealed interface UabExpr {
  val line: Int
  val column: Int

  data class LiteralExpr(
    val value: ScriptValue,
    override val line: Int,
    override val column: Int,
  ) : UabExpr

  data class IdentifierExpr(
    val name: String,
    override val line: Int,
    override val column: Int,
  ) : UabExpr

  data class ArrayLiteralExpr(
    val elements: List<UabExpr>,
    override val line: Int,
    override val column: Int,
  ) : UabExpr

  data class ObjectLiteralExpr(
    val entries: List<Pair<String, UabExpr>>,
    override val line: Int,
    override val column: Int,
  ) : UabExpr

  data class MemberAccessExpr(
    val target: UabExpr,
    val property: String,
    override val line: Int,
    override val column: Int,
  ) : UabExpr

  data class IndexAccessExpr(
    val target: UabExpr,
    val index: UabExpr,
    override val line: Int,
    override val column: Int,
  ) : UabExpr

  data class UnaryExpr(
    val operator: UnaryOp,
    val operand: UabExpr,
    override val line: Int,
    override val column: Int,
  ) : UabExpr

  data class BinaryExpr(
    val operator: BinaryOp,
    val left: UabExpr,
    val right: UabExpr,
    override val line: Int,
    override val column: Int,
  ) : UabExpr

  data class BuiltinCallExpr(
    val functionName: String,
    val arguments: List<UabExpr>,
    override val line: Int,
    override val column: Int,
  ) : UabExpr
}
