package com.uab.conditions

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class ConditionValueType(val displayName: String) {
  NUMBER("Number"),
  STRING("Text"),
  BOOLEAN("Boolean"),
  DATE("Date"),
  DATETIME("Date & Time"),
  OBJECT("Object"),
  ARRAY("Array"),
  NULL("Null"),
}

@Serializable
enum class ConditionOperator(
  val displayName: String,
  val symbol: String,
  val requiresRightOperand: Boolean = true,
) {
  // General equality & null / existence
  EQUALS("Equals", "=="),
  NOT_EQUALS("Not Equals", "!="),
  EXISTS("Exists", "exists", requiresRightOperand = false),
  NOT_EXISTS("Does Not Exist", "!exists", requiresRightOperand = false),
  IS_NULL("Is Null", "is null", requiresRightOperand = false),
  IS_NOT_NULL("Is Not Null", "is not null", requiresRightOperand = false),

  // Numeric comparisons
  GREATER_THAN("Greater Than", ">"),
  GREATER_THAN_OR_EQUAL("Greater Than Or Equal", ">="),
  LESS_THAN("Less Than", "<"),
  LESS_THAN_OR_EQUAL("Less Than Or Equal", "<="),

  // String / Text comparisons
  EQUALS_IGNORE_CASE("Equals (Ignore Case)", "~="),
  CONTAINS("Contains", "contains"),
  NOT_CONTAINS("Does Not Contain", "!contains"),
  STARTS_WITH("Starts With", "starts with"),
  ENDS_WITH("Ends With", "ends with"),

  // Boolean explicit predicates
  IS_TRUE("Is True", "is true", requiresRightOperand = false),
  IS_FALSE("Is False", "is false", requiresRightOperand = false),

  // Date & DateTime comparisons
  BEFORE("Before", "before"),
  AFTER("After", "after"),
  ON_OR_BEFORE("On Or Before", "on or before"),
  ON_OR_AFTER("On Or After", "on or after"),

  // Array & Object / String emptiness & collections
  IS_EMPTY("Is Empty", "is empty", requiresRightOperand = false),
  IS_NOT_EMPTY("Is Not Empty", "is not empty", requiresRightOperand = false),
  ARRAY_LENGTH_EQUALS("Length Equals", "len =="),
  ARRAY_LENGTH_GREATER_THAN("Length Greater Than", "len >"),
  ARRAY_LENGTH_LESS_THAN("Length Less Than", "len <"),
  ARRAY_CONTAINS("Array Contains", "in");

  fun compatibleLeftTypes(): Set<ConditionValueType> = when (this) {
    EQUALS, NOT_EQUALS -> setOf(
      ConditionValueType.NUMBER,
      ConditionValueType.STRING,
      ConditionValueType.BOOLEAN,
      ConditionValueType.DATE,
      ConditionValueType.DATETIME,
      ConditionValueType.NULL,
    )
    EXISTS, NOT_EXISTS -> ConditionValueType.entries.toSet()
    IS_NULL, IS_NOT_NULL -> ConditionValueType.entries.toSet()
    GREATER_THAN, GREATER_THAN_OR_EQUAL, LESS_THAN, LESS_THAN_OR_EQUAL ->
      setOf(ConditionValueType.NUMBER)
    EQUALS_IGNORE_CASE, CONTAINS, NOT_CONTAINS, STARTS_WITH, ENDS_WITH ->
      setOf(ConditionValueType.STRING)
    IS_TRUE, IS_FALSE -> setOf(ConditionValueType.BOOLEAN)
    BEFORE, AFTER, ON_OR_BEFORE, ON_OR_AFTER ->
      setOf(ConditionValueType.DATE, ConditionValueType.DATETIME)
    IS_EMPTY, IS_NOT_EMPTY ->
      setOf(ConditionValueType.STRING, ConditionValueType.ARRAY, ConditionValueType.OBJECT)
    ARRAY_LENGTH_EQUALS, ARRAY_LENGTH_GREATER_THAN, ARRAY_LENGTH_LESS_THAN, ARRAY_CONTAINS ->
      setOf(ConditionValueType.ARRAY)
  }

  fun expectedRightType(leftType: ConditionValueType?): ConditionValueType? {
    if (!requiresRightOperand) return null
    return when (this) {
      ARRAY_LENGTH_EQUALS, ARRAY_LENGTH_GREATER_THAN, ARRAY_LENGTH_LESS_THAN ->
        ConditionValueType.NUMBER
      ARRAY_CONTAINS -> null // Scalar primitive or literal
      else -> leftType
    }
  }

  companion object {
    fun operatorsForType(type: ConditionValueType?): List<ConditionOperator> {
      if (type == null) return entries
      return entries.filter { type in it.compatibleLeftTypes() }
    }
  }
}

@Serializable
enum class LogicalOperator(val displayName: String) {
  AND("AND (All Must Match)"),
  OR("OR (Any Must Match)"),
  NOT("NOT (Negate)"),
}

@Serializable
enum class ConditionErrorPolicy(val displayName: String) {
  FAIL_EXECUTION("Fail Execution (Default)"),
  SKIP_CONDITIONAL_BLOCK("Skip Conditional Block"),
}

@Serializable
enum class ConditionOperandType(val displayName: String) {
  VARIABLE_REFERENCE("Variable"),
  LITERAL_STRING("Text Literal"),
  LITERAL_NUMBER("Number Literal"),
  LITERAL_BOOLEAN("Boolean Literal"),
  LITERAL_NULL("Null Literal"),
  OBJECT_PATH("Object Path"),
  ARRAY_LENGTH("Array Length"),
  ACTION_RESULT("Previous Action Result"),
  INTERNET_CONNECTION("Internet Connection"),
  NETWORK_TYPE("Network Type"),
  ELEMENT_EXISTS("Element Found"),
  ELEMENT_TEXT("Element Text"),
  IMAGE_AT_LOCATION("Image at Location"),
  PAGE_URL("Page URL"),
  PAGE_TITLE("Page Title"),
  PAGE_TEXT("Page Text"),
  ACTIVE_PROFILE_NUMBER("Active Profile #"),
  ACTIVE_PROFILE_NAME("Active Profile Name");

  fun isLiveRuntimeCondition(): Boolean = when (this) {
    INTERNET_CONNECTION,
    NETWORK_TYPE,
    ELEMENT_EXISTS,
    ELEMENT_TEXT,
    IMAGE_AT_LOCATION,
    PAGE_URL,
    PAGE_TITLE,
    PAGE_TEXT,
    ACTIVE_PROFILE_NUMBER,
    ACTIVE_PROFILE_NAME,
    -> true
    else -> false
  }
}

@Serializable
enum class ActionResultSelectorMode(val displayName: String) {
  LATEST_COMPLETED("Latest Completed Step"),
  BY_SEQUENCE_NUMBER("Specific Step #"),
}

@Serializable
enum class ActionResultField(
  val displayName: String,
  val valueType: ConditionValueType,
) {
  STATUS("Status (SUCCEEDED / FAILED)", ConditionValueType.STRING),
  ACTION_TYPE("Action Type", ConditionValueType.STRING),
  SEQUENCE_NUMBER("Step Number", ConditionValueType.NUMBER),
  ERROR_CATEGORY("Error Category", ConditionValueType.STRING),
  EXTRACTED_RECORD_COUNT("Extracted Record Count", ConditionValueType.NUMBER),
  REIDENTIFICATION_OUTCOME("Element Match Outcome", ConditionValueType.STRING),
}

@Serializable
data class ConditionOperand(
  val operandType: ConditionOperandType,
  val variablePath: String? = null,
  val literalValue: String? = null,
  val expectedValueType: ConditionValueType? = null,
  val actionResultMode: ActionResultSelectorMode = ActionResultSelectorMode.LATEST_COMPLETED,
  val actionSequenceNumber: Int? = null,
  val actionResultField: ActionResultField? = null,
  // Live DOM element condition fields (ELEMENT_EXISTS, ELEMENT_TEXT)
  val elementSelector: String? = null,
  val elementSelectorType: LiveElementSelectorType = LiveElementSelectorType.AUTO,
  val requireElementVisible: Boolean = true,
  // Live visual/image-at-location condition fields (IMAGE_AT_LOCATION)
  val regionX: Float? = null,
  val regionY: Float? = null,
  val regionWidth: Float? = null,
  val regionHeight: Float? = null,
  val imageDetectionMode: ImageLocationDetectionMode = ImageLocationDetectionMode.ANY_IMAGE_OR_VISUAL,
  val expectedVisualText: String? = null,
  val referenceImageUri: String? = null,
  val minMatchConfidence: Float = 0.70f,
) {
  fun staticValueType(): ConditionValueType? = when (operandType) {
    ConditionOperandType.LITERAL_NUMBER -> ConditionValueType.NUMBER
    ConditionOperandType.LITERAL_BOOLEAN -> ConditionValueType.BOOLEAN
    ConditionOperandType.LITERAL_NULL -> ConditionValueType.NULL
    ConditionOperandType.ARRAY_LENGTH -> ConditionValueType.NUMBER
    ConditionOperandType.LITERAL_STRING -> when (expectedValueType) {
      ConditionValueType.DATE -> ConditionValueType.DATE
      ConditionValueType.DATETIME -> ConditionValueType.DATETIME
      else -> ConditionValueType.STRING
    }
    ConditionOperandType.ACTION_RESULT -> actionResultField?.valueType ?: ConditionValueType.STRING
    ConditionOperandType.INTERNET_CONNECTION,
    ConditionOperandType.ELEMENT_EXISTS,
    ConditionOperandType.IMAGE_AT_LOCATION,
    -> ConditionValueType.BOOLEAN
    ConditionOperandType.NETWORK_TYPE,
    ConditionOperandType.ELEMENT_TEXT,
    ConditionOperandType.PAGE_URL,
    ConditionOperandType.PAGE_TITLE,
    ConditionOperandType.PAGE_TEXT,
    ConditionOperandType.ACTIVE_PROFILE_NAME,
    -> ConditionValueType.STRING
    ConditionOperandType.ACTIVE_PROFILE_NUMBER,
    -> ConditionValueType.NUMBER
    ConditionOperandType.VARIABLE_REFERENCE,
    ConditionOperandType.OBJECT_PATH,
    -> expectedValueType
  }
}

@Serializable
sealed interface ConditionNode {
  val id: String

  @Serializable
  @SerialName("comparison")
  data class Comparison(
    override val id: String = UUID.randomUUID().toString(),
    val left: ConditionOperand,
    val operator: ConditionOperator,
    val right: ConditionOperand? = null,
    val label: String = "",
  ) : ConditionNode

  @Serializable
  @SerialName("group")
  data class Group(
    override val id: String = UUID.randomUUID().toString(),
    val operator: LogicalOperator = LogicalOperator.AND,
    val children: List<ConditionNode> = emptyList(),
  ) : ConditionNode
}

@Serializable
data class ConditionDefinition(
  val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
  val root: ConditionNode.Group,
  val errorPolicy: ConditionErrorPolicy = ConditionErrorPolicy.FAIL_EXECUTION,
  val summary: String = "",
) {
  companion object {
    const val CURRENT_SCHEMA_VERSION = 1
  }
}

data class ConditionEvaluationLimits(
  val maxNestingDepth: Int = 16,
  val maxConditionsPerGroup: Int = 24,
  val maxTotalNodesPerCondition: Int = 128,
  val maxConditionalBlocksPerRecording: Int = 64,
  val maxVariablePathLength: Int = 256,
  val maxEvaluationDurationMillis: Long = 2_000L,
  val maxCollectionScanElements: Int = 500,
)

/**
 * Approved non-sensitive snapshot of a previous automation step's outcome exposed to conditions.
 * Never exposes DOM HTML, raw form inputs, cookies, tokens, or secrets.
 */
data class ActionResultSnapshot(
  val sequenceNumber: Int,
  val actionType: String,
  val status: String,
  val errorCategory: String? = null,
  val extractedRecordCount: Int = 0,
  val reidentificationOutcome: String? = null,
)

enum class ConditionErrorCode {
  INVALID_CONDITION_DEFINITION,
  DEPTH_LIMIT_EXCEEDED,
  GROUP_SIZE_LIMIT_EXCEEDED,
  PATH_LENGTH_EXCEEDED,
  INVALID_VARIABLE_PATH,
  VARIABLE_NOT_FOUND,
  INDEX_OUT_OF_BOUNDS,
  ACTION_RESULT_UNAVAILABLE,
  TYPE_MISMATCH,
  MALFORMED_NUMBER,
  MALFORMED_DATE_TIME,
  INVALID_OPERATOR,
  SENSITIVE_DATA_BLOCKED,
  EVALUATION_TIMEOUT,
  MALFORMED_CONDITIONAL_BLOCK,
  LIVE_PROBE_UNAVAILABLE,
  ELEMENT_NOT_FOUND,
}

data class ConditionEvaluationTraceEntry(
  val nodeId: String,
  val description: String,
  val evaluated: Boolean,
  val shortCircuited: Boolean = false,
  val result: Boolean? = null,
)

sealed interface ConditionEvaluationOutcome {
  data class Succeeded(
    val result: Boolean,
    val conditionResultLabel: String,
    val evaluationDurationMillis: Long,
    val trace: List<ConditionEvaluationTraceEntry>,
    val summary: String,
  ) : ConditionEvaluationOutcome

  data class Failed(
    val errorCode: ConditionErrorCode,
    val message: String,
    val failedNodeId: String? = null,
    val evaluationDurationMillis: Long = 0L,
    val trace: List<ConditionEvaluationTraceEntry> = emptyList(),
  ) : ConditionEvaluationOutcome
}
