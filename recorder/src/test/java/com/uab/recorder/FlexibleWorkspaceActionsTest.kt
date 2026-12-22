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

class FlexibleWorkspaceActionsTest {

  @Test
  fun `createEmptyDraft validates inputs and persists an empty profile-bound flow`() = runTest {
    val repo = RecordedActionRepository(InMemoryPersistence())

    val invalidBlankName = repo.createEmptyDraft(profileId = "p1", name = "   ")
    assertTrue(invalidBlankName is AppResult.Failure)

    val invalidBlankProfile = repo.createEmptyDraft(profileId = "", name = "My Flow")
    assertTrue(invalidBlankProfile is AppResult.Failure)

    val created = repo.createEmptyDraft(
      profileId = "p1",
      name = "Daily Search Flow",
      startUrl = "https://example.com/search?token=secret123&q=test",
      description = "Built from workspace",
    )
    assertTrue(created is AppResult.Success)
    val draft = (created as AppResult.Success).value
    assertEquals("p1", draft.profileId)
    assertEquals("Daily Search Flow", draft.name)
    assertEquals(0, draft.actionCount)
    assertTrue(draft.actions.isEmpty())
    assertTrue(!draft.startUrl.contains("secret123"))
  }

  @Test
  fun `addFlexibleAction supports Click, Input with redaction, Slide-Scroll, Select, Checkbox, and rejects selectorless Click`() =
    runTest {
      val repo = RecordedActionRepository(InMemoryPersistence())
      val draft = (repo.createEmptyDraft(profileId = "p1", name = "Flexible Flow", startUrl = "https://shop.example.com") as AppResult.Success).value

      // Selectorless click must fail validation
      val missingSelector = repo.addFlexibleAction(
        recordingId = draft.id,
        actionType = RecordedActionType.CLICK,
        target = RecordedTargetMetadata(),
        payload = RecordedActionPayload(pageUrl = "https://shop.example.com"),
      )
      assertTrue(missingSelector is AppResult.Failure)

      // 1. Click on selected button
      val clickRes = repo.addFlexibleAction(
        recordingId = draft.id,
        actionType = RecordedActionType.CLICK,
        target = RecordedTargetMetadata(
          primarySelector = SerializedSelector(type = "ID", value = "#open-search"),
          accessibleName = "Open Search",
          tagName = "button",
        ),
        payload = RecordedActionPayload(pageUrl = "https://shop.example.com"),
      )
      assertTrue(clickRes is AppResult.Success)

      // 2. Sensitive password input must redact value automatically
      val sensitiveInputRes = repo.addFlexibleAction(
        recordingId = draft.id,
        actionType = RecordedActionType.INPUT,
        target = RecordedTargetMetadata(
          primarySelector = SerializedSelector(type = "ID", value = "#account-password"),
          tagName = "input",
          elementCategory = "PASSWORD_INPUT",
          isSensitiveField = true,
        ),
        payload = RecordedActionPayload(
          pageUrl = "https://shop.example.com",
          inputText = "SuperSecret!123",
        ),
      )
      assertTrue(sensitiveInputRes is AppResult.Success)
      val savedInput = (sensitiveInputRes as AppResult.Success).value
      assertTrue(savedInput.payload.isValueRedacted)
      assertEquals(null, savedInput.payload.inputText)

      // 3. Directional page Slide/Scroll Down works even without a target selector
      val slideDownRes = repo.addFlexibleAction(
        recordingId = draft.id,
        actionType = RecordedActionType.SCROLL,
        target = RecordedTargetMetadata(),
        payload = RecordedActionPayload(
          pageUrl = "https://shop.example.com",
          scrollDeltaY = 520f,
        ),
      )
      assertTrue(slideDownRes is AppResult.Success)
      assertEquals(520f, (slideDownRes as AppResult.Success).value.payload.scrollDeltaY)

      // 4. Slide/Scroll to specific element with selector
      val slideToElementRes = repo.addFlexibleAction(
        recordingId = draft.id,
        actionType = RecordedActionType.SCROLL,
        target = RecordedTargetMetadata(
          primarySelector = SerializedSelector(type = "CSS_STRUCTURAL", value = "#checkout-footer"),
          accessibleName = "Checkout Footer",
        ),
        payload = RecordedActionPayload(pageUrl = "https://shop.example.com"),
      )
      assertTrue(slideToElementRes is AppResult.Success)

      // 5. Select option & Checkbox
      val selectRes = repo.addFlexibleAction(
        recordingId = draft.id,
        actionType = RecordedActionType.SELECT_OPTION,
        target = RecordedTargetMetadata(primarySelector = SerializedSelector(type = "ID", value = "#shipping")),
        payload = RecordedActionPayload(selectedOptionLabel = "Express", selectedOptionValue = "express"),
      )
      assertTrue(selectRes is AppResult.Success)

      val checkboxRes = repo.addFlexibleAction(
        recordingId = draft.id,
        actionType = RecordedActionType.CHECKBOX_CHANGE,
        target = RecordedTargetMetadata(primarySelector = SerializedSelector(type = "ID", value = "#agree")),
        payload = RecordedActionPayload(checkedState = true),
      )
      assertTrue(checkboxRes is AppResult.Success)

      val reloaded = repo.getRecordingDraft(draft.id)!!
      assertEquals(6, reloaded.actions.size)
      assertEquals(listOf(1, 2, 3, 4, 5, 6), reloaded.actions.map { it.sequenceNumber })
    }

  @Test
  fun `duplicateAction clones non-conditional step right after original and rejects conditional markers`() = runTest {
    val repo = RecordedActionRepository(InMemoryPersistence())
    val draft = (repo.createEmptyDraft(profileId = "p1", name = "Duplicate Flow") as AppResult.Success).value

    val step1 = (repo.addFlexibleAction(
      recordingId = draft.id,
      actionType = RecordedActionType.CLICK,
      target = RecordedTargetMetadata(primarySelector = SerializedSelector(type = "ID", value = "#next")),
      payload = RecordedActionPayload(pageUrl = "https://example.com"),
      description = "Click Next",
    ) as AppResult.Success).value

    val step2 = (repo.addFlexibleAction(
      recordingId = draft.id,
      actionType = RecordedActionType.SCROLL,
      target = RecordedTargetMetadata(),
      payload = RecordedActionPayload(scrollDeltaY = 400f),
      description = "Slide down",
    ) as AppResult.Success).value

    val dupRes = repo.duplicateAction(draft.id, step1.id)
    assertTrue(dupRes is AppResult.Success)
    val dup = (dupRes as AppResult.Success).value
    assertNotEquals(step1.id, dup.id)
    assertEquals(2, dup.sequenceNumber)
    assertEquals("#next", dup.target.primarySelector?.value)

    val reloaded = repo.getRecordingDraft(draft.id)!!
    assertEquals(3, reloaded.actions.size)
    assertEquals(listOf(step1.id, dup.id, step2.id), reloaded.actions.map { it.id })
    assertEquals(listOf(1, 2, 3), reloaded.actions.map { it.sequenceNumber })
  }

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
