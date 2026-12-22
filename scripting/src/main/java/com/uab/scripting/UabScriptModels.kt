package com.uab.scripting

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import java.security.MessageDigest
import java.util.UUID

object UabScriptVersion {
  const val CURRENT_SCHEMA_VERSION = 1
  const val EXPORT_FORMAT_V1 = "UAB_SCRIPT_V1"
}

object UabScriptLimits {
  const val MAX_SOURCE_BYTES = 32 * 1024 // 32 KB
  const val MAX_TOKENS = 8_000
  const val MAX_AST_NODES = 4_000
  const val MAX_NESTING_DEPTH = 32
  const val MAX_ITERATIONS_PER_LOOP = 500
  const val MAX_TOTAL_LOOP_ITERATIONS = 1_000
  const val MAX_INSTRUCTIONS = 20_000
  const val MAX_EXECUTION_TIME_MILLIS = 250L

  const val MAX_STRING_LENGTH = 8_192
  const val MAX_ARRAY_ELEMENTS = 500
  const val MAX_OBJECT_KEYS = 200
  const val MAX_COLLECTION_DEPTH = 12
  const val MAX_VARIABLES = 128
  const val MAX_NAME_LENGTH = 80
  const val MAX_DESCRIPTION_LENGTH = 240
  const val MAX_JSON_IMPORT_BYTES = 128 * 1024 // 128 KB

  val MAX_SAFE_NUMERIC_MAGNITUDE: BigDecimal = BigDecimal("999999999999")
  const val MAX_SAFE_NUMERIC_SCALE: Int = 12
}

@Serializable
enum class ScriptErrorCategory {
  SYNTAX_ERROR,
  STATIC_VALIDATION_ERROR,
  PROHIBITED_CONSTRUCT,
  SENSITIVE_DATA_BLOCKED,
  TYPE_MISMATCH,
  UNDEFINED_VARIABLE,
  DIVISION_BY_ZERO,
  INDEX_OUT_OF_BOUNDS,
  BUILTIN_ARGUMENT_ERROR,
  RESOURCE_LIMIT_EXCEEDED,
  EXECUTION_TIMEOUT,
  CANCELLED,
}

@Serializable
data class ScriptDiagnosticIssue(
  val category: ScriptErrorCategory,
  val code: String,
  val message: String,
  val line: Int = 1,
  val column: Int = 1,
  val isBlocking: Boolean = true,
)

data class ScriptStaticValidationResult(
  val issues: List<ScriptDiagnosticIssue> = emptyList(),
  val tokenCount: Int = 0,
  val astNodeCount: Int = 0,
  val maxNestingDepth: Int = 0,
) {
  val isValid: Boolean
    get() = issues.none { it.isBlocking }

  val errors: List<ScriptDiagnosticIssue>
    get() = issues.filter { it.isBlocking }
}

sealed interface ScriptValue {
  val typeName: String

  data class StringVal(val value: String) : ScriptValue {
    override val typeName: String = "String"
  }

  data class NumberVal(val value: BigDecimal) : ScriptValue {
    override val typeName: String = "Number"
    val normalized: BigDecimal = value.stripTrailingZeros().let {
      if (it.scale() < 0) it.setScale(0) else it
    }

    override fun equals(other: Any?): Boolean {
      if (this === other) return true
      if (other !is NumberVal) return false
      return value.compareTo(other.value) == 0
    }

    override fun hashCode(): Int = normalized.toPlainString().hashCode()
  }

  data class BooleanVal(val value: Boolean) : ScriptValue {
    override val typeName: String = "Boolean"
  }

  data object NullVal : ScriptValue {
    override val typeName: String = "Null"
  }

  data class ArrayVal(val elements: List<ScriptValue>) : ScriptValue {
    override val typeName: String = "Array"
  }

  data class ObjectVal(val properties: Map<String, ScriptValue>) : ScriptValue {
    override val typeName: String = "Object"
  }

  fun toJsonElement(): JsonElement = when (this) {
    is StringVal -> JsonPrimitive(value)
    is NumberVal -> {
      val plain = normalized.toPlainString()
      val asLong = normalized.takeIf { it.scale() <= 0 }?.runCatching { longValueExact() }?.getOrNull()
      if (asLong != null) JsonPrimitive(asLong) else JsonPrimitive(plain.toDoubleOrNull() ?: 0.0)
    }
    is BooleanVal -> JsonPrimitive(value)
    is NullVal -> JsonNull
    is ArrayVal -> JsonArray(elements.map { it.toJsonElement() })
    is ObjectVal -> JsonObject(properties.mapValues { (_, v) -> v.toJsonElement() })
  }

  fun toCanonicalJsonString(): String = when (this) {
    is StringVal -> JsonPrimitive(value).toString()
    is NumberVal -> normalized.toPlainString()
    is BooleanVal -> value.toString()
    is NullVal -> "null"
    is ArrayVal -> elements.joinToString(prefix = "[", postfix = "]", separator = ",") { it.toCanonicalJsonString() }
    is ObjectVal -> properties.entries.joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) ->
      "${JsonPrimitive(k)}:${v.toCanonicalJsonString()}"
    }
  }

  fun toDisplayScalar(): String = when (this) {
    is StringVal -> value
    is NumberVal -> normalized.toPlainString()
    is BooleanVal -> value.toString()
    is NullVal -> "null"
    is ArrayVal, is ObjectVal -> toCanonicalJsonString()
  }

  companion object {
    fun fromJsonElement(
      element: JsonElement,
      depth: Int = 0,
    ): Result<ScriptValue> {
      if (depth > UabScriptLimits.MAX_COLLECTION_DEPTH) {
        return Result.failure(
          IllegalArgumentException("Collection nesting depth exceeds limit (${UabScriptLimits.MAX_COLLECTION_DEPTH}).")
        )
      }
      return when (element) {
        is JsonNull -> Result.success(NullVal)
        is JsonPrimitive -> {
          if (element.isString) {
            val s = element.content
            if (s.length > UabScriptLimits.MAX_STRING_LENGTH) {
              Result.failure(
                IllegalArgumentException("String length (${s.length}) exceeds limit (${UabScriptLimits.MAX_STRING_LENGTH}).")
              )
            } else {
              Result.success(StringVal(s))
            }
          } else {
            val raw = element.content.trim()
            when {
              raw.equals("true", ignoreCase = true) -> Result.success(BooleanVal(true))
              raw.equals("false", ignoreCase = true) -> Result.success(BooleanVal(false))
              raw.equals("null", ignoreCase = true) -> Result.success(NullVal)
              else -> {
                val bd = runCatching { BigDecimal(raw) }.getOrNull()
                if (bd == null ||
                  bd.abs() > UabScriptLimits.MAX_SAFE_NUMERIC_MAGNITUDE ||
                  bd.stripTrailingZeros().scale() > UabScriptLimits.MAX_SAFE_NUMERIC_SCALE
                ) {
                  Result.failure(
                    IllegalArgumentException("Number '$raw' is malformed or exceeds bounded numeric limits.")
                  )
                } else {
                  Result.success(NumberVal(bd.stripTrailingZeros()))
                }
              }
            }
          }
        }
        is JsonArray -> {
          if (element.size > UabScriptLimits.MAX_ARRAY_ELEMENTS) {
            return Result.failure(
              IllegalArgumentException("Array size (${element.size}) exceeds limit (${UabScriptLimits.MAX_ARRAY_ELEMENTS}).")
            )
          }
          val list = ArrayList<ScriptValue>(element.size)
          for (item in element) {
            val conv = fromJsonElement(item, depth + 1).getOrElse { return Result.failure(it) }
            list.add(conv)
          }
          Result.success(ArrayVal(list))
        }
        is JsonObject -> {
          if (element.size > UabScriptLimits.MAX_OBJECT_KEYS) {
            return Result.failure(
              IllegalArgumentException("Object key count (${element.size}) exceeds limit (${UabScriptLimits.MAX_OBJECT_KEYS}).")
            )
          }
          val map = LinkedHashMap<String, ScriptValue>(element.size)
          for ((k, v) in element.entries) {
            if (k.length > UabScriptLimits.MAX_NAME_LENGTH) {
              return Result.failure(
                IllegalArgumentException("Object key '$k' exceeds maximum key length (${UabScriptLimits.MAX_NAME_LENGTH}).")
              )
            }
            val conv = fromJsonElement(v, depth + 1).getOrElse { return Result.failure(it) }
            map[k] = conv
          }
          Result.success(ObjectVal(map))
        }
      }
    }
  }
}

@Serializable
enum class ScriptOutputScope {
  EXECUTION,
  PERSISTENT,
}

@Serializable
data class ScriptOutputMapping(
  val scriptOutputKey: String,
  val targetVariableName: String,
  val targetScope: ScriptOutputScope = ScriptOutputScope.EXECUTION,
)

@Serializable
enum class ScriptFailurePolicy(val displayName: String) {
  FAIL_EXECUTION("Fail Execution"),
  CONTINUE_WITHOUT_COMMIT("Continue Without Committing Outputs"),
}

@Serializable
data class ScriptActionExecutionPayload(
  val schemaVersion: Int = UabScriptVersion.CURRENT_SCHEMA_VERSION,
  val scriptId: String,
  val scriptName: String = "",
  val expectedRevision: Int = 1,
  val expectedFingerprint: String = "",
  val inputVariables: List<String> = emptyList(),
  val outputMappings: List<ScriptOutputMapping> = emptyList(),
  val failurePolicy: ScriptFailurePolicy = ScriptFailurePolicy.FAIL_EXECUTION,
)

@Serializable
data class ScriptDefinition(
  val id: String = UUID.randomUUID().toString(),
  val name: String,
  val description: String = "",
  val profileId: String,
  val sourceCode: String,
  val inputParameters: List<String> = emptyList(),
  val outputMappings: List<ScriptOutputMapping> = emptyList(),
  val schemaVersion: Int = UabScriptVersion.CURRENT_SCHEMA_VERSION,
  val revision: Int = 1,
  val isValid: Boolean = true,
  val sourceFingerprint: String = computeSourceFingerprint(sourceCode, inputParameters, outputMappings),
  val createdAtMillis: Long = System.currentTimeMillis(),
  val updatedAtMillis: Long = System.currentTimeMillis(),
) {
  companion object {
    fun computeSourceFingerprint(
      sourceCode: String,
      inputParameters: List<String> = emptyList(),
      outputMappings: List<ScriptOutputMapping> = emptyList(),
    ): String {
      val canonical = buildString {
        append("v=").append(UabScriptVersion.CURRENT_SCHEMA_VERSION)
        append("|in=").append(inputParameters.map { it.trim() }.sorted().joinToString(","))
        append("|out=").append(
          outputMappings.sortedBy { "${it.scriptOutputKey}->${it.targetVariableName}:${it.targetScope.name}" }
            .joinToString(",") { "${it.scriptOutputKey}->${it.targetVariableName}:${it.targetScope.name}" }
        )
        append("|src=").append(sourceCode.replace("\r\n", "\n").trim())
      }
      val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
      return digest.joinToString("") { "%02x".format(it) }
    }
  }
}

data class ScriptRevisionSummary(
  val id: String,
  val scriptId: String,
  val revisionNumber: Int,
  val sourceCode: String,
  val sourceFingerprint: String,
  val snapshotSummary: String,
  val createdAtMillis: Long,
)

sealed interface ScriptRuntimeOutcome {
  data class Succeeded(
    val outputs: Map<String, ScriptValue>,
    val returnValue: ScriptValue,
    val instructionCount: Int,
    val totalLoopIterations: Int,
    val durationMillis: Long,
  ) : ScriptRuntimeOutcome

  data class Failed(
    val issue: ScriptDiagnosticIssue,
    val instructionCount: Int,
    val totalLoopIterations: Int,
    val durationMillis: Long,
  ) : ScriptRuntimeOutcome
}
