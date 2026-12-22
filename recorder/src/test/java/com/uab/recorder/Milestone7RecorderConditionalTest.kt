package com.uab.recorder

import com.uab.core.AppResult
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.repository.RecordingPersistenceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Milestone7RecorderConditionalTest {

  private lateinit var persistence: InMemoryRecordingPersistence
  private lateinit var repository: RecordedActionRepository

  @Before
  fun setUp() {
    persistence = InMemoryRecordingPersistence()
    repository = RecordedActionRepository(persistence)
  }

  @Test
  fun `conditional blocks branches updates safe reordering and delete strategies work cleanly`() = runBlocking {
    val draft = RecordingDraft(
      id = "rec_m7",
      name = "Conditional Checkout",
      profileId = "p1",
      sourceTabId = "tab1",
      startUrl = "https://shop.example.com",
      startTimestampMillis = 1000L,
      endTimestampMillis = 2000L,
      status = RecordingSessionStatus.COMPLETED,
      actionCount = 1,
      createdAtMillis = 1000L,
      updatedAtMillis = 2000L,
      actions = listOf(
        RecordedActionRecord(
          id = "step_click_1",
          recordingId = "rec_m7",
          sequenceNumber = 1,
          actionType = RecordedActionType.CLICK,
          description = "Click Item",
          payload = RecordedActionPayload(pageUrl = "https://shop.example.com"),
          target = RecordedTargetMetadata(tagName = "button", primarySelector = SerializedSelector("CSS", "#item")),
          timestampMillis = 1001L,
        )
      ),
    )
    assertTrue(repository.saveRecordingDraft(draft) is AppResult.Success)

    // Add paired IF ... END_IF
    val condJson = """{"schemaVersion":1,"root":{"kind":"group","id":"g1","operator":"AND","children":[{"kind":"comparison","id":"c1","left":{"operandType":"VARIABLE_REFERENCE","variablePath":"price"},"operator":"LESS_THAN","right":{"operandType":"LITERAL_NUMBER","literalValue":"100","expectedValueType":"NUMBER"}}]},"errorPolicy":"FAIL_EXECUTION","summary":"price < 100"}"""
    val added = repository.addConditionalBlock(
      recordingId = "rec_m7",
      conditionExpressionJson = condJson,
      conditionSummary = "price < 100",
      pageUrl = "https://shop.example.com",
    ) as AppResult.Success
    val blockId = added.value.first.payload.conditionBlockId!!

    // Add ELSE_IF and ELSE
    assertTrue(
      repository.addElseIfBranch(
        recordingId = "rec_m7",
        blockId = blockId,
        conditionExpressionJson = condJson,
        conditionSummary = "price < 200",
      ) is AppResult.Success
    )
    assertTrue(repository.addElseBranch("rec_m7", blockId) is AppResult.Success)
    // Duplicate ELSE must be rejected
    assertTrue(repository.addElseBranch("rec_m7", blockId) is AppResult.Failure)

    val loaded = repository.getRecordingDraft("rec_m7")!!
    assertEquals(
      listOf(
        RecordedActionType.CLICK,
        RecordedActionType.IF,
        RecordedActionType.ELSE_IF,
        RecordedActionType.ELSE,
        RecordedActionType.END_IF,
      ),
      loaded.actions.map { it.actionType },
    )

    // Reordering END_IF above ELSE would break block pairing -> must be rejected
    val endIfId = loaded.actions.last().id
    assertTrue(repository.reorderAction("rec_m7", endIfId, moveUp = true) is AppResult.Failure)

    // Update condition summary
    val ifId = loaded.actions[1].id
    assertTrue(
      repository.updateConditionAction(
        recordingId = "rec_m7",
        actionId = ifId,
        conditionExpressionJson = condJson,
        conditionSummary = "price < 50",
        conditionErrorPolicy = "SKIP_CONDITIONAL_BLOCK",
      ) is AppResult.Success
    )
    val afterUpdate = repository.getRecordingDraft("rec_m7")!!
    assertEquals("price < 50", afterUpdate.actions[1].payload.conditionSummary)
    assertEquals("SKIP_CONDITIONAL_BLOCK", afterUpdate.actions[1].payload.conditionErrorPolicy)

    // Unwrapping IF markers keeps non-conditional CLICK step untouched
    assertTrue(repository.deleteAction("rec_m7", ifId, deleteEntireBlockWhenIfSelected = false) is AppResult.Success)
    val afterUnwrap = repository.getRecordingDraft("rec_m7")!!
    assertEquals(listOf(RecordedActionType.CLICK), afterUnwrap.actions.map { it.actionType })
  }

  @Test
  fun `deserializer remains backwards compatible with Milestone 1-6 payloads without condition fields`() {
    val legacyPayloadJson = """{"schemaVersion":1,"pageUrl":"https://example.com","inputText":"hello"}"""
    val res = RecorderSerializer.deserializePayload(legacyPayloadJson)
    assertTrue(res is AppResult.Success)
    val payload = (res as AppResult.Success).value
    assertEquals("hello", payload.inputText)
    assertNull(payload.conditionBlockId)
    assertNull(payload.conditionExpressionJson)
    assertNull(payload.conditionErrorPolicy)
    assertNull(payload.conditionSummary)
  }

  @Test
  fun `sensitive credential keywords inside condition expressions are rejected before persistence`() {
    val draft = RecordingDraft(
      id = "rec_sec",
      name = "Bad Cond",
      profileId = "p1",
      sourceTabId = "t1",
      startUrl = "https://example.com",
      startTimestampMillis = 1000L,
      endTimestampMillis = 2000L,
      status = RecordingSessionStatus.COMPLETED,
      actionCount = 2,
      createdAtMillis = 1000L,
      updatedAtMillis = 2000L,
      actions = listOf(
        RecordedActionRecord(
          id = "c_if",
          recordingId = "rec_sec",
          sequenceNumber = 1,
          actionType = RecordedActionType.IF,
          description = "IF password",
          payload = RecordedActionPayload(
            pageUrl = "https://example.com",
            conditionBlockId = "blk1",
            conditionExpressionJson = """{"schemaVersion":1,"variablePath":"user_password","secret":"Bearer abcdef1234567890"}""",
            conditionSummary = "user_password exists",
          ),
          target = RecordedTargetMetadata(tagName = "condition"),
          timestampMillis = 1001L,
        ),
        RecordedActionRecord(
          id = "c_end",
          recordingId = "rec_sec",
          sequenceNumber = 2,
          actionType = RecordedActionType.END_IF,
          description = "END IF",
          payload = RecordedActionPayload(pageUrl = "https://example.com", conditionBlockId = "blk1"),
          target = RecordedTargetMetadata(tagName = "condition"),
          timestampMillis = 1002L,
        ),
      ),
    )
    val validated = RecordingValidator.validateDraft(draft)
    assertTrue(validated is AppResult.Failure)
  }

  private class InMemoryRecordingPersistence : RecordingPersistenceRepository {
    private val sessions = MutableStateFlow<List<RecordingSessionEntity>>(emptyList())
    private val actions = MutableStateFlow<Map<String, List<RecordedActionEntity>>>(emptyMap())
    override fun observeAllSessions(): Flow<List<RecordingSessionEntity>> = sessions
    override fun observeSessionsForProfile(profileId: String): Flow<List<RecordingSessionEntity>> =
      sessions.map { it.filter { s -> s.profileId == profileId } }
    override fun observeSession(recordingId: String): Flow<RecordingSessionEntity?> =
      sessions.map { it.firstOrNull { s -> s.id == recordingId } }
    override fun observeActions(recordingId: String): Flow<List<RecordedActionEntity>> =
      actions.map { it[recordingId].orEmpty().sortedBy { a -> a.sequenceNumber } }
    override suspend fun getSession(recordingId: String): RecordingSessionEntity? =
      sessions.value.firstOrNull { it.id == recordingId }
    override suspend fun getActions(recordingId: String): List<RecordedActionEntity> =
      actions.value[recordingId].orEmpty().sortedBy { it.sequenceNumber }
    override suspend fun saveSessionWithActions(session: RecordingSessionEntity, actions: List<RecordedActionEntity>) {
      sessions.value = sessions.value.filterNot { it.id == session.id } + session
      this.actions.value = this.actions.value + (session.id to actions)
    }
    override suspend fun replaceActions(recordingId: String, actions: List<RecordedActionEntity>, updatedAtMillis: Long) {
      this.actions.value = this.actions.value + (recordingId to actions)
      sessions.value = sessions.value.map {
        if (it.id == recordingId) it.copy(actionCount = actions.size, updatedAtMillis = updatedAtMillis) else it
      }
    }
    override suspend fun updateSessionMetadata(recordingId: String, name: String, description: String, updatedAtMillis: Long) = Unit
    override suspend fun deleteSession(recordingId: String) {
      sessions.value = sessions.value.filterNot { it.id == recordingId }
      actions.value = actions.value - recordingId
    }
    override suspend fun deleteSessionsForProfile(profileId: String) = Unit
  }
}
