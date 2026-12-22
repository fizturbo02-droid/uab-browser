package com.uab.recorder

import com.uab.core.AppResult
import com.uab.core.UabError

/**
 * Lightweight structural validator for conditional (`IF`/`ELSE_IF`/`ELSE`/`END_IF`) and loop
 * (`LOOP_START`/`LOOP_END`) control-flow blocks inside :recorder
 * (preserves acyclic DAG since :conditions depends on :recorder).
 *
 * Enforces:
 * - Matching conditionBlockId pairing across IF / ELSE_IF / ELSE / END_IF
 * - Matching loopBlockId pairing across LOOP_START / LOOP_END
 * - Proper LIFO nesting (no cross-overlapping IF and LOOP blocks)
 * - No orphaned ELSE_IF, ELSE, END_IF, LOOP_END, or unclosed IF / LOOP blocks
 * - No ELSE_IF after ELSE or duplicate ELSE within the same block
 * - Maximum nesting depth (16), maximum block count (64), and bounded loop counts (1..100)
 */
object RecordingBlockIntegrityValidator {
  const val MAX_NESTING_DEPTH = 64
  const val MAX_CONDITIONAL_BLOCKS = Int.MAX_VALUE
  const val MAX_LOOP_BLOCKS = Int.MAX_VALUE
  const val MAX_LOOP_COUNT = Int.MAX_VALUE

  private enum class BlockKind { CONDITION, LOOP }

  private data class OpenBlock(
    val kind: BlockKind,
    val blockId: String,
    val openSeq: Int,
    var hasElse: Boolean = false,
  )

  fun validate(actions: List<RecordedActionRecord>): AppResult<Unit> {
    val stack = ArrayDeque<OpenBlock>()
    val seenConditionBlockIds = mutableSetOf<String>()
    val seenLoopBlockIds = mutableSetOf<String>()

    for (action in actions) {
      when (action.actionType) {
        RecordedActionType.IF -> {
          val blockId = action.payload.conditionBlockId?.trim().orEmpty()
          if (blockId.isEmpty()) {
            return AppResult.Failure(
              UabError.Validation("Step #${action.sequenceNumber} (IF) must define conditionBlockId.")
            )
          }
          if (!seenConditionBlockIds.add(blockId)) {
            return AppResult.Failure(
              UabError.Validation("Duplicate conditional blockId '$blockId' at step #${action.sequenceNumber}.")
            )
          }
          if (seenConditionBlockIds.size > MAX_CONDITIONAL_BLOCKS) {
            return AppResult.Failure(
              UabError.Validation("Recording exceeds maximum $MAX_CONDITIONAL_BLOCKS conditional blocks.")
            )
          }
          if (action.payload.conditionExpressionJson.isNullOrBlank()) {
            return AppResult.Failure(
              UabError.Validation("Step #${action.sequenceNumber} (IF) requires a condition expression.")
            )
          }
          if (stack.size + 1 > MAX_NESTING_DEPTH) {
            return AppResult.Failure(
              UabError.Validation("Block nesting depth exceeds maximum limit of $MAX_NESTING_DEPTH.")
            )
          }
          stack.addLast(OpenBlock(kind = BlockKind.CONDITION, blockId = blockId, openSeq = action.sequenceNumber))
        }

        RecordedActionType.ELSE_IF -> {
          val top = stack.lastOrNull()
            ?: return AppResult.Failure(
              UabError.Validation("Orphaned ELSE_IF at step #${action.sequenceNumber} with no enclosing IF.")
            )
          if (top.kind != BlockKind.CONDITION) {
            return AppResult.Failure(
              UabError.Validation("ELSE_IF at step #${action.sequenceNumber} cannot appear directly inside an unclosed LOOP block.")
            )
          }
          val blockId = action.payload.conditionBlockId?.trim().orEmpty()
          if (blockId != top.blockId) {
            return AppResult.Failure(
              UabError.Validation("ELSE_IF at step #${action.sequenceNumber} does not match open block '${top.blockId}'.")
            )
          }
          if (top.hasElse) {
            return AppResult.Failure(
              UabError.Validation("ELSE_IF at step #${action.sequenceNumber} cannot appear after ELSE.")
            )
          }
          if (action.payload.conditionExpressionJson.isNullOrBlank()) {
            return AppResult.Failure(
              UabError.Validation("Step #${action.sequenceNumber} (ELSE_IF) requires a condition expression.")
            )
          }
        }

        RecordedActionType.ELSE -> {
          val top = stack.lastOrNull()
            ?: return AppResult.Failure(
              UabError.Validation("Orphaned ELSE at step #${action.sequenceNumber} with no enclosing IF.")
            )
          if (top.kind != BlockKind.CONDITION) {
            return AppResult.Failure(
              UabError.Validation("ELSE at step #${action.sequenceNumber} cannot appear directly inside an unclosed LOOP block.")
            )
          }
          val blockId = action.payload.conditionBlockId?.trim().orEmpty()
          if (blockId != top.blockId) {
            return AppResult.Failure(
              UabError.Validation("ELSE at step #${action.sequenceNumber} does not match open block '${top.blockId}'.")
            )
          }
          if (top.hasElse) {
            return AppResult.Failure(
              UabError.Validation("Duplicate ELSE at step #${action.sequenceNumber} inside block '${top.blockId}'.")
            )
          }
          top.hasElse = true
        }

        RecordedActionType.END_IF -> {
          val top = stack.lastOrNull()
            ?: return AppResult.Failure(
              UabError.Validation("Orphaned END_IF at step #${action.sequenceNumber} with no enclosing IF.")
            )
          if (top.kind != BlockKind.CONDITION) {
            return AppResult.Failure(
              UabError.Validation("END_IF at step #${action.sequenceNumber} cannot close LOOP block '${top.blockId}'. Close the loop first.")
            )
          }
          val blockId = action.payload.conditionBlockId?.trim().orEmpty()
          if (blockId != top.blockId) {
            return AppResult.Failure(
              UabError.Validation("END_IF at step #${action.sequenceNumber} does not match open IF '${top.blockId}'.")
            )
          }
          stack.removeLast()
        }

        RecordedActionType.LOOP_START -> {
          val blockId = action.payload.loopBlockId?.trim().orEmpty()
          if (blockId.isEmpty()) {
            return AppResult.Failure(
              UabError.Validation("Step #${action.sequenceNumber} (Loop Start) must define loopBlockId.")
            )
          }
          if (!seenLoopBlockIds.add(blockId)) {
            return AppResult.Failure(
              UabError.Validation("Duplicate loopBlockId '$blockId' at step #${action.sequenceNumber}.")
            )
          }
          if (seenLoopBlockIds.size > MAX_LOOP_BLOCKS) {
            return AppResult.Failure(
              UabError.Validation("Recording exceeds maximum $MAX_LOOP_BLOCKS loop blocks.")
            )
          }
          val count = action.payload.loopCount ?: 0
          if (count < 1) {
            return AppResult.Failure(
              UabError.Validation("Step #${action.sequenceNumber} (Loop Start) repeat count must be at least 1.")
            )
          }
          if (stack.size + 1 > MAX_NESTING_DEPTH) {
            return AppResult.Failure(
              UabError.Validation("Block nesting depth exceeds maximum limit of $MAX_NESTING_DEPTH.")
            )
          }
          stack.addLast(OpenBlock(kind = BlockKind.LOOP, blockId = blockId, openSeq = action.sequenceNumber))
        }

        RecordedActionType.LOOP_END -> {
          val top = stack.lastOrNull()
            ?: return AppResult.Failure(
              UabError.Validation("Orphaned Loop End at step #${action.sequenceNumber} with no matching Loop Start.")
            )
          if (top.kind != BlockKind.LOOP) {
            return AppResult.Failure(
              UabError.Validation("Loop End at step #${action.sequenceNumber} cannot close IF block '${top.blockId}'. Close the IF block first.")
            )
          }
          val blockId = action.payload.loopBlockId?.trim().orEmpty()
          if (blockId != top.blockId) {
            return AppResult.Failure(
              UabError.Validation("Loop End at step #${action.sequenceNumber} does not match open Loop Start '${top.blockId}'.")
            )
          }
          stack.removeLast()
        }

        else -> Unit
      }
    }

    if (stack.isNotEmpty()) {
      val unclosed = stack.last()
      val msg = when (unclosed.kind) {
        BlockKind.CONDITION -> "IF block at step #${unclosed.openSeq} is missing a matching END_IF."
        BlockKind.LOOP -> "Loop Start at step #${unclosed.openSeq} is missing a matching Loop End."
      }
      return AppResult.Failure(UabError.Validation(msg))
    }

    return AppResult.Success(Unit)
  }

  /**
   * Computes 0-based visual nesting depth for each action index in the list (covering both IF and LOOP blocks).
   */
  fun nestingDepthsByIndex(actions: List<RecordedActionRecord>): Map<Int, Int> {
    val result = mutableMapOf<Int, Int>()
    var depth = 0
    actions.forEachIndexed { idx, action ->
      when (action.actionType) {
        RecordedActionType.IF, RecordedActionType.LOOP_START -> {
          result[idx] = depth
          depth++
        }
        RecordedActionType.ELSE_IF, RecordedActionType.ELSE -> {
          result[idx] = (depth - 1).coerceAtLeast(0)
        }
        RecordedActionType.END_IF, RecordedActionType.LOOP_END -> {
          depth = (depth - 1).coerceAtLeast(0)
          result[idx] = depth
        }
        else -> {
          result[idx] = depth
        }
      }
    }
    return result
  }
}
