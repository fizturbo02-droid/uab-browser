package com.uab.recorder

import com.uab.core.AppResult
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.repository.RecordingPersistenceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlexibleActionsAndStepEditingTest {

  @Test
  fun `addFlexibleAction supports insertAtIndex above and below existing steps with renumbering`() = runTest {
    val repo = RecordedActionRepository(InMemoryPersistence())
    val draft = (repo.createEmptyDraft(profileId = "p1", name = "Insert Flow", startUrl = "https://example.com") as AppResult.Success).value

    val labelA = (repo.addFlexibleAction(
      recordingId = draft.id,
      actionType = RecordedActionType.LABEL,
      target = RecordedTargetMetadata(),
      payload = RecordedActionPayload(labelName = "step_a"),
      description = "Label A",
    ) as AppResult.Success).value

    val waitEnd = (repo.addFlexibleAction(
      recordingId = draft.id,
      actionType = RecordedActionType.WAIT_DELAY,
      target = RecordedTargetMetadata(),
      payload = RecordedActionPayload(delayMillis = 1500L),
      description = "Wait 1.5s",
    ) as AppResult.Success).value

    // Add Step Above #1 (insertAtIndex = 0)
    val navFirst = (repo.addFlexibleAction(
      recordingId = draft.id,
      actionType = RecordedActionType.NAVIGATE_URL,
      target = RecordedTargetMetadata(),
      payload = RecordedActionPayload(navigateUrl = "https://example.com/start"),
      description = "Open Start",
      insertAtIndex = 0,
    ) as AppResult.Success).value

    // Add Step Below #2 (insertAtIndex = 2, between labelA and waitEnd)
    val commentMiddle = (repo.addFlexibleAction(
      recordingId = draft.id,
      actionType = RecordedActionType.COMMENT,
      target = RecordedTargetMetadata(),
      payload = RecordedActionPayload(commentText = "Middle checkpoint"),
      description = "Middle checkpoint",
      insertAtIndex = 2,
    ) as AppResult.Success).value

    val reloaded = repo.getRecordingDraft(draft.id)!!
    assertEquals(listOf(navFirst.id, labelA.id, commentMiddle.id, waitEnd.id), reloaded.actions.map { it.id })
    assertEquals(listOf(1, 2, 3, 4), reloaded.actions.map { it.sequenceNumber })
  }

  @Test
  fun `addLoopBlock inserts paired LOOP_START and LOOP_END, tracks nesting depths, and supports unwrap vs full block delete`() = runTest {
    val repo = RecordedActionRepository(InMemoryPersistence())
    val draft = (repo.createEmptyDraft(profileId = "p1", name = "Loop Flow", startUrl = "https://example.com") as AppResult.Success).value

    val loopPair = (repo.addLoopBlock(
      recordingId = draft.id,
      loopCount = 3,
      loopIndexVariable = "loop_i",
    ) as AppResult.Success).value
    assertEquals(RecordedActionType.LOOP_START, loopPair.first.actionType)
    assertEquals(RecordedActionType.LOOP_END, loopPair.second.actionType)
    assertEquals(loopPair.first.payload.loopBlockId, loopPair.second.payload.loopBlockId)

    // Insert a step inside the loop (index 1, right below LOOP_START)
    val innerStep = (repo.addFlexibleAction(
      recordingId = draft.id,
      actionType = RecordedActionType.WAIT_DELAY,
      target = RecordedTargetMetadata(),
      payload = RecordedActionPayload(delayMillis = 500L),
      description = "Wait inside loop",
      insertAtIndex = 1,
    ) as AppResult.Success).value

    val afterInner = repo.getRecordingDraft(draft.id)!!
    assertEquals(
      listOf(RecordedActionType.LOOP_START, RecordedActionType.WAIT_DELAY, RecordedActionType.LOOP_END),
      afterInner.actions.map { it.actionType },
    )
    assertEquals(mapOf(0 to 0, 1 to 1, 2 to 0), RecordingBlockIntegrityValidator.nestingDepthsByIndex(afterInner.actions))

    // Duplicating a single LOOP_START marker must be rejected to keep block pairing intact
    val dupLoopMarker = repo.duplicateAction(draft.id, loopPair.first.id)
    assertTrue(dupLoopMarker is AppResult.Failure)

    // Unwrap markers only (deleteEntireBlockWhenIfSelected = false) preserves inner step
    val unwrapRes = repo.deleteAction(draft.id, loopPair.first.id, deleteEntireBlockWhenIfSelected = false)
    assertTrue(unwrapRes is AppResult.Success)
    val afterUnwrap = repo.getRecordingDraft(draft.id)!!
    assertEquals(listOf(innerStep.id), afterUnwrap.actions.map { it.id })
    assertEquals(listOf(1), afterUnwrap.actions.map { it.sequenceNumber })

    // Add another loop above the existing step (insertAtIndex = 0), put a comment inside, and delete the entire loop block
    val loop2 = (repo.addLoopBlock(
      recordingId = draft.id,
      loopCount = 2,
      loopIndexVariable = "i",
      insertAtIndex = 0,
    ) as AppResult.Success).value
    assertTrue(
      repo.addFlexibleAction(
        recordingId = draft.id,
        actionType = RecordedActionType.COMMENT,
        target = RecordedTargetMetadata(),
        payload = RecordedActionPayload(commentText = "Inside second loop"),
        insertAtIndex = 1,
      ) is AppResult.Success
    )

    val deleteWholeRes = repo.deleteAction(draft.id, loop2.first.id, deleteEntireBlockWhenIfSelected = true)
    assertTrue(deleteWholeRes is AppResult.Success)
    val afterDeleteWhole = repo.getRecordingDraft(draft.id)!!
    assertEquals(listOf(innerStep.id), afterDeleteWhole.actions.map { it.id })
  }

  @Test
  fun `RecordingBlockIntegrityValidator allows valid IF-LOOP nesting and rejects cross-overlapping or unclosed loops`() {
    val validNested = listOf(
      action(1, RecordedActionType.LOOP_START, RecordedActionPayload(loopBlockId = "lp_1", loopCount = 3)),
      action(2, RecordedActionType.IF, RecordedActionPayload(conditionBlockId = "if_1", conditionExpressionJson = """{"id":"c1"}""")),
      action(3, RecordedActionType.COMMENT, RecordedActionPayload(commentText = "Body")),
      action(4, RecordedActionType.END_IF, RecordedActionPayload(conditionBlockId = "if_1")),
      action(5, RecordedActionType.LOOP_END, RecordedActionPayload(loopBlockId = "lp_1")),
    )
    assertTrue(RecordingBlockIntegrityValidator.validate(validNested) is AppResult.Success)
    assertEquals(
      mapOf(0 to 0, 1 to 1, 2 to 2, 3 to 1, 4 to 0),
      RecordingBlockIntegrityValidator.nestingDepthsByIndex(validNested),
    )

    // Cross-overlapping: LOOP_START, IF, LOOP_END, END_IF -> invalid
    val crossOverlapping = listOf(
      action(1, RecordedActionType.LOOP_START, RecordedActionPayload(loopBlockId = "lp_1", loopCount = 2)),
      action(2, RecordedActionType.IF, RecordedActionPayload(conditionBlockId = "if_1", conditionExpressionJson = """{"id":"c1"}""")),
      action(3, RecordedActionType.LOOP_END, RecordedActionPayload(loopBlockId = "lp_1")),
      action(4, RecordedActionType.END_IF, RecordedActionPayload(conditionBlockId = "if_1")),
    )
    assertTrue(RecordingBlockIntegrityValidator.validate(crossOverlapping) is AppResult.Failure)

    // Unclosed loop -> invalid
    val unclosedLoop = listOf(
      action(1, RecordedActionType.LOOP_START, RecordedActionPayload(loopBlockId = "lp_2", loopCount = 2)),
      action(2, RecordedActionType.COMMENT, RecordedActionPayload(commentText = "Orphan")),
    )
    assertTrue(RecordingBlockIntegrityValidator.validate(unclosedLoop) is AppResult.Failure)

    // Out-of-range loop count -> invalid
    val badCount = listOf(
      action(1, RecordedActionType.LOOP_START, RecordedActionPayload(loopBlockId = "lp_3", loopCount = 500)),
      action(2, RecordedActionType.LOOP_END, RecordedActionPayload(loopBlockId = "lp_3")),
    )
    assertTrue(RecordingBlockIntegrityValidator.validate(badCount) is AppResult.Failure)
  }

  @Test
  fun `RecordingValidator validates LABEL, GOTO_LABEL, DO_JOB, WAIT_DELAY, NAVIGATE_URL, and COMMENT`() {
    val validLabel = action(1, RecordedActionType.LABEL, RecordedActionPayload(labelName = "retry_start"))
    val validGoto = action(2, RecordedActionType.GOTO_LABEL, RecordedActionPayload(targetLabelName = "retry_start"))
    val validJob = action(3, RecordedActionType.DO_JOB, RecordedActionPayload(jobRecordingId = "rec_sub", jobName = "Sub Flow", jobRepeatCount = 2))
    val validDelay = action(4, RecordedActionType.WAIT_DELAY, RecordedActionPayload(delayMillis = 2000L))
    val validUrl = action(5, RecordedActionType.NAVIGATE_URL, RecordedActionPayload(navigateUrl = "https://example.com/page/{{loop_i}}"))
    val validComment = action(6, RecordedActionType.COMMENT, RecordedActionPayload(commentText = "All good"))

    listOf(validLabel, validGoto, validJob, validDelay, validUrl, validComment).forEach {
      val res = RecordingValidator.validateAction(it)
      assertTrue("Expected valid for ${it.actionType}, got $res", res is AppResult.Success)
    }

    // Invalid blank label
    assertTrue(
      RecordingValidator.validateAction(
        action(1, RecordedActionType.LABEL, RecordedActionPayload(labelName = "   "))
      ) is AppResult.Failure
    )

    // Invalid self-referencing DO_JOB
    assertTrue(
      RecordingValidator.validateAction(
        action(1, RecordedActionType.DO_JOB, RecordedActionPayload(jobRecordingId = "rec_1", jobRepeatCount = 1))
      ) is AppResult.Failure
    )

    // Invalid javascript: URL
    assertTrue(
      RecordingValidator.validateAction(
        action(1, RecordedActionType.NAVIGATE_URL, RecordedActionPayload(navigateUrl = "javascript:alert(1)"))
      ) is AppResult.Failure
    )

    // Invalid delay out of bounds
    assertTrue(
      RecordingValidator.validateAction(
        action(1, RecordedActionType.WAIT_DELAY, RecordedActionPayload(delayMillis = 999_999L))
      ) is AppResult.Failure
    )
  }

  @Test
  fun `duplicateAction clones LABEL and DO_JOB cleanly`() = runTest {
    val repo = RecordedActionRepository(InMemoryPersistence())
    val draft = (repo.createEmptyDraft(profileId = "p1", name = "Clone Job Flow") as AppResult.Success).value

    val jobStep = (repo.addFlexibleAction(
      recordingId = draft.id,
      actionType = RecordedActionType.DO_JOB,
      target = RecordedTargetMetadata(),
      payload = RecordedActionPayload(jobRecordingId = "rec_other", jobName = "Helper Job", jobRepeatCount = 2),
      description = "Do Job: Helper Job (x2)",
    ) as AppResult.Success).value

    val dupRes = repo.duplicateAction(draft.id, jobStep.id)
    assertTrue(dupRes is AppResult.Success)
    val dup = (dupRes as AppResult.Success).value
    assertNotEquals(jobStep.id, dup.id)
    assertEquals("rec_other", dup.payload.jobRecordingId)
    assertEquals(2, dup.payload.jobRepeatCount)
  }

  private fun action(
    seq: Int,
    type: RecordedActionType,
    payload: RecordedActionPayload,
    recordingId: String = "rec_1",
  ): RecordedActionRecord = RecordedActionRecord(
    id = "act_$seq",
    recordingId = recordingId,
    sequenceNumber = seq,
    actionType = type,
    description = type.name,
    payload = payload,
    target = RecordedTargetMetadata(),
    timestampMillis = 1700000000L + seq,
  )

  private class InMemoryPersistence : RecordingPersistenceRepository {
    private val sessions = MutableStateFlow<Map<String, RecordingSessionEntity>>(emptyMap())
    private val actions = MutableStateFlow<Map<String, List<RecordedActionEntity>>>(emptyMap())

    override fun observeAllSessions(): Flow<List<RecordingSessionEntity>> =
      sessions.map { it.values.sortedByDescending { s -> s.updatedAtMillis } }

    override fun observeSessionsForProfile(profileId: String): Flow<List<RecordingSessionEntity>> =
      sessions.map { it.values.filter { s -> s.profileId == profileId } }

    override fun observeSession(recordingId: String): Flow<RecordingSessionEntity?> =
      sessions.map { it[recordingId] }

    override fun observeActions(recordingId: String): Flow<List<RecordedActionEntity>> =
      actions.map { it[recordingId].orEmpty().sortedBy { a -> a.sequenceNumber } }

    override suspend fun getSession(recordingId: String): RecordingSessionEntity? = sessions.value[recordingId]

    override suspend fun getActions(recordingId: String): List<RecordedActionEntity> =
      actions.value[recordingId].orEmpty().sortedBy { it.sequenceNumber }

    override suspend fun saveSessionWithActions(session: RecordingSessionEntity, actions: List<RecordedActionEntity>) {
      val reindexed = actions.mapIndexed { idx, e -> e.copy(recordingId = session.id, sequenceNumber = idx + 1) }
      sessions.value = sessions.value + (session.id to session.copy(actionCount = reindexed.size))
      this.actions.value = this.actions.value + (session.id to reindexed)
    }

    override suspend fun replaceActions(recordingId: String, actions: List<RecordedActionEntity>, updatedAtMillis: Long) {
      val reindexed = actions.mapIndexed { idx, e -> e.copy(recordingId = recordingId, sequenceNumber = idx + 1) }
      this.actions.value = this.actions.value + (recordingId to reindexed)
      sessions.value[recordingId]?.let { existing ->
        sessions.value = sessions.value + (recordingId to existing.copy(actionCount = reindexed.size, updatedAtMillis = updatedAtMillis))
      }
    }

    override suspend fun updateSessionMetadata(recordingId: String, name: String, description: String, updatedAtMillis: Long) {
      sessions.value[recordingId]?.let { existing ->
        sessions.value = sessions.value + (recordingId to existing.copy(name = name, description = description, updatedAtMillis = updatedAtMillis))
      }
    }

    override suspend fun updateSessionStartUrl(recordingId: String, startUrl: String, updatedAtMillis: Long) {
      sessions.value[recordingId]?.let { existing ->
        sessions.value = sessions.value + (recordingId to existing.copy(startUrl = startUrl, updatedAtMillis = updatedAtMillis))
      }
    }

    override suspend fun deleteSession(recordingId: String) {
      sessions.value = sessions.value - recordingId
      actions.value = actions.value - recordingId
    }

    override suspend fun deleteSessionsForProfile(profileId: String) {
      val toRemove = sessions.value.values.filter { it.profileId == profileId }.map { it.id }
      toRemove.forEach { deleteSession(it) }
    }
  }
}
