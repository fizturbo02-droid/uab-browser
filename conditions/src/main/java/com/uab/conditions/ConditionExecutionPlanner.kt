package com.uab.conditions

import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType

data class ConditionalBlockDescriptor(
  val blockId: String,
  val ifIndex: Int,
  val elseIfIndices: List<Int>,
  val elseIndex: Int?,
  val endIfIndex: Int,
  val nestingDepth: Int,
)

data class ConditionalBlockIssue(
  val code: String,
  val message: String,
  val actionId: String? = null,
  val sequenceNumber: Int? = null,
)

data class ConditionalExecutionPlan(
  val blocksById: Map<String, ConditionalBlockDescriptor>,
  val nextBranchOnFalse: Map<Int, Int>,
  val enclosingBlockIdByIndex: Map<Int, String?>,
  val nestingDepthByIndex: Map<Int, Int>,
) {
  fun nextBranchIndex(branchHeaderIndex: Int): Int? = nextBranchOnFalse[branchHeaderIndex]
}

sealed interface ConditionalPlanResult {
  data class Valid(val plan: ConditionalExecutionPlan) : ConditionalPlanResult
  data class Invalid(val issues: List<ConditionalBlockIssue>) : ConditionalPlanResult
}

/**
 * Validates conditional block pairing (`IF` / `ELSE_IF` / `ELSE` / `END_IF`), condition payloads,
 * maximum nesting depth, and compiles a deterministic jump table (`ConditionalExecutionPlan`).
 */
object ConditionExecutionPlanner {

  private data class OpenBlockFrame(
    val blockId: String,
    val ifIndex: Int,
    val depth: Int,
    val elseIfIndices: MutableList<Int> = mutableListOf(),
    var elseIndex: Int? = null,
  )

  fun validateAndPlan(
    actions: List<RecordedActionRecord>,
    limits: ConditionEvaluationLimits = ConditionEvaluationLimits(),
  ): ConditionalPlanResult {
    val issues = mutableListOf<ConditionalBlockIssue>()
    val stack = ArrayDeque<OpenBlockFrame>()
    val blocksById = linkedMapOf<String, ConditionalBlockDescriptor>()
    val enclosingBlockIdByIndex = mutableMapOf<Int, String?>()
    val nestingDepthByIndex = mutableMapOf<Int, Int>()
    val seenBlockIds = mutableSetOf<String>()

    actions.forEachIndexed { idx, action ->
      val currentDepth = stack.size
      when (action.actionType) {
        RecordedActionType.IF -> {
          val blockId = action.payload.conditionBlockId?.trim().orEmpty()
          if (blockId.isEmpty()) {
            issues.add(
              ConditionalBlockIssue(
                code = "MISSING_CONDITION_BLOCK_ID",
                message = "Step #${action.sequenceNumber} (IF) is missing conditionBlockId.",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
            return@forEachIndexed
          }
          if (!seenBlockIds.add(blockId)) {
            issues.add(
              ConditionalBlockIssue(
                code = "DUPLICATE_CONDITION_BLOCK_ID",
                message = "Step #${action.sequenceNumber} duplicates conditional block ID '$blockId'.",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
          val newDepth = currentDepth + 1
          if (newDepth > limits.maxNestingDepth) {
            issues.add(
              ConditionalBlockIssue(
                code = "CONDITION_BLOCK_DEPTH_EXCEEDED",
                message = "Step #${action.sequenceNumber} exceeds maximum conditional nesting depth (${limits.maxNestingDepth}).",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
          if (seenBlockIds.size > limits.maxConditionalBlocksPerRecording) {
            issues.add(
              ConditionalBlockIssue(
                code = "CONDITION_BLOCK_LIMIT_EXCEEDED",
                message = "Recording exceeds maximum conditional blocks (${limits.maxConditionalBlocksPerRecording}).",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }

          validateConditionPayload(action, limits, issues)
          stack.addLast(OpenBlockFrame(blockId = blockId, ifIndex = idx, depth = newDepth))
          nestingDepthByIndex[idx] = currentDepth
          enclosingBlockIdByIndex[idx] = blockId
        }

        RecordedActionType.ELSE_IF -> {
          val top = stack.lastOrNull()
          val blockId = action.payload.conditionBlockId?.trim().orEmpty()
          if (top == null) {
            issues.add(
              ConditionalBlockIssue(
                code = "ORPHANED_ELSE_IF",
                message = "Step #${action.sequenceNumber} (ELSE IF) has no matching IF.",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
            return@forEachIndexed
          }
          if (blockId != top.blockId) {
            issues.add(
              ConditionalBlockIssue(
                code = "MISMATCHED_ELSE_IF_BLOCK",
                message = "Step #${action.sequenceNumber} (ELSE IF) does not match enclosing IF block (${top.blockId}).",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
          if (top.elseIndex != null) {
            issues.add(
              ConditionalBlockIssue(
                code = "ELSE_IF_AFTER_ELSE",
                message = "Step #${action.sequenceNumber} (ELSE IF) cannot appear after ELSE.",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
          validateConditionPayload(action, limits, issues)
          top.elseIfIndices.add(idx)
          nestingDepthByIndex[idx] = (top.depth - 1).coerceAtLeast(0)
          enclosingBlockIdByIndex[idx] = top.blockId
        }

        RecordedActionType.ELSE -> {
          val top = stack.lastOrNull()
          val blockId = action.payload.conditionBlockId?.trim().orEmpty()
          if (top == null) {
            issues.add(
              ConditionalBlockIssue(
                code = "ORPHANED_ELSE",
                message = "Step #${action.sequenceNumber} (ELSE) has no matching IF.",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
            return@forEachIndexed
          }
          if (blockId != top.blockId) {
            issues.add(
              ConditionalBlockIssue(
                code = "MISMATCHED_ELSE_BLOCK",
                message = "Step #${action.sequenceNumber} (ELSE) does not match enclosing IF block (${top.blockId}).",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
          if (top.elseIndex != null) {
            issues.add(
              ConditionalBlockIssue(
                code = "DUPLICATE_ELSE",
                message = "Step #${action.sequenceNumber} (ELSE) duplicates an existing ELSE in the same block.",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          } else {
            top.elseIndex = idx
          }
          nestingDepthByIndex[idx] = (top.depth - 1).coerceAtLeast(0)
          enclosingBlockIdByIndex[idx] = top.blockId
        }

        RecordedActionType.END_IF -> {
          val top = stack.lastOrNull()
          val blockId = action.payload.conditionBlockId?.trim().orEmpty()
          if (top == null) {
            issues.add(
              ConditionalBlockIssue(
                code = "ORPHANED_END_IF",
                message = "Step #${action.sequenceNumber} (END IF) has no matching IF.",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
            return@forEachIndexed
          }
          if (blockId != top.blockId) {
            issues.add(
              ConditionalBlockIssue(
                code = "MISMATCHED_END_IF_BLOCK",
                message = "Step #${action.sequenceNumber} (END IF) closes block '$blockId' instead of '${top.blockId}'.",
                actionId = action.id,
                sequenceNumber = action.sequenceNumber,
              )
            )
          }
          stack.removeLast()
          nestingDepthByIndex[idx] = (top.depth - 1).coerceAtLeast(0)
          enclosingBlockIdByIndex[idx] = top.blockId
          blocksById[top.blockId] = ConditionalBlockDescriptor(
            blockId = top.blockId,
            ifIndex = top.ifIndex,
            elseIfIndices = top.elseIfIndices.toList(),
            elseIndex = top.elseIndex,
            endIfIndex = idx,
            nestingDepth = top.depth,
          )
        }

        else -> {
          nestingDepthByIndex[idx] = currentDepth
          enclosingBlockIdByIndex[idx] = stack.lastOrNull()?.blockId
        }
      }
    }

    while (stack.isNotEmpty()) {
      val unclosed = stack.removeLast()
      val action = actions[unclosed.ifIndex]
      issues.add(
        ConditionalBlockIssue(
          code = "UNCLOSED_IF_BLOCK",
          message = "Step #${action.sequenceNumber} (IF) is missing a matching END IF.",
          actionId = action.id,
          sequenceNumber = action.sequenceNumber,
        )
      )
    }

    if (issues.isNotEmpty()) {
      return ConditionalPlanResult.Invalid(issues)
    }

    val nextBranchOnFalse = mutableMapOf<Int, Int>()
    blocksById.values.forEach { block ->
      val headers = buildList {
        add(block.ifIndex)
        addAll(block.elseIfIndices)
      }
      val fallbackTarget = block.elseIndex ?: block.endIfIndex
      for (i in headers.indices) {
        val currentHeader = headers[i]
        val nextTarget = if (i + 1 < headers.size) headers[i + 1] else fallbackTarget
        nextBranchOnFalse[currentHeader] = nextTarget
      }
    }

    return ConditionalPlanResult.Valid(
      ConditionalExecutionPlan(
        blocksById = blocksById.toMap(),
        nextBranchOnFalse = nextBranchOnFalse.toMap(),
        enclosingBlockIdByIndex = enclosingBlockIdByIndex.toMap(),
        nestingDepthByIndex = nestingDepthByIndex.toMap(),
      )
    )
  }

  private fun validateConditionPayload(
    action: RecordedActionRecord,
    limits: ConditionEvaluationLimits,
    issues: MutableList<ConditionalBlockIssue>,
  ) {
    val rawJson = action.payload.conditionExpressionJson.orEmpty()
    when (val parsed = ConditionExpressionParser.deserializeDefinition(rawJson)) {
      is com.uab.core.AppResult.Failure -> {
        issues.add(
          ConditionalBlockIssue(
            code = "INVALID_CONDITION_EXPRESSION",
            message = "Step #${action.sequenceNumber}: ${parsed.error.message}",
            actionId = action.id,
            sequenceNumber = action.sequenceNumber,
          )
        )
      }
      is com.uab.core.AppResult.Success -> {
        val validation = ConditionValidator.validate(parsed.value, limits)
        validation.issues.forEach { vIssue ->
          issues.add(
            ConditionalBlockIssue(
              code = vIssue.errorCode.name,
              message = "Step #${action.sequenceNumber}: ${vIssue.message}",
              actionId = action.id,
              sequenceNumber = action.sequenceNumber,
            )
          )
        }
      }
    }
  }
}
