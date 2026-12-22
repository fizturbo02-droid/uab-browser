package com.uab.extraction

import kotlinx.serialization.Serializable

@Serializable
enum class VariableDataType(val displayName: String) {
  STRING("String"),
  NUMBER("Number"),
  BOOLEAN("Boolean"),
  OBJECT("Object"),
  ARRAY("Array"),
  NULL("Null"),
}

@Serializable
enum class VariableScope(val displayName: String) {
  EXECUTION("Execution"),
  EXTRACTION_RESULT("Extraction Result"),
  USER_DEFINED("User Defined");

  val isTemporaryExecutionScoped: Boolean
    get() = this == EXECUTION || this == EXTRACTION_RESULT
}

@Serializable
enum class VariableErrorCode(val displayName: String) {
  INVALID_NAME("Invalid Variable Name"),
  DUPLICATE_VARIABLE("Duplicate Variable"),
  VARIABLE_NOT_FOUND("Variable Not Found"),
  VARIABLE_TYPE_MISMATCH("Variable Type Mismatch"),
  INVALID_PATH("Invalid Variable Path"),
  INDEX_OUT_OF_BOUNDS("Array Index Out of Bounds"),
  SENSITIVE_VALUE_REJECTED("Sensitive Value Rejected"),
  SCOPE_VIOLATION("Variable Scope Violation"),
  INVALID_JSON_VALUE("Invalid Value Format"),
}

@Serializable
data class UabVariable(
  val id: String,
  val name: String,
  val dataType: VariableDataType,
  val valueJson: String,
  val scope: VariableScope,
  val executionId: String? = null,
  val profileId: String? = null,
  val source: String = "user",
  val description: String = "",
  val createdAtMillis: Long = System.currentTimeMillis(),
  val updatedAtMillis: Long = System.currentTimeMillis(),
)

sealed interface VariableResult<out T> {
  data class Success<T>(val value: T) : VariableResult<T>
  data class Failure(
    val code: VariableErrorCode,
    val message: String,
    val variablePath: String? = null,
  ) : VariableResult<Nothing>
}
