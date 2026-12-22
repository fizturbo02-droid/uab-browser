package com.uab.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.uab.storage.entities.AutomationActionResultEntity
import com.uab.storage.entities.AutomationDiagnosticEventEntity
import com.uab.storage.entities.AutomationExecutionSessionEntity
import com.uab.storage.entities.BookmarkEntity
import com.uab.storage.entities.BrowserHistoryEntity
import com.uab.storage.entities.BrowserProfileEntity
import com.uab.storage.entities.BrowserSessionStateEntity
import com.uab.storage.entities.BrowserTabEntity
import com.uab.storage.entities.ExecutionEntity
import com.uab.storage.entities.ExecutionLogEntity
import com.uab.storage.entities.RecentlyClosedTabEntity
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.entities.TabGroupEntity
import com.uab.storage.entities.WorkflowEntity
import com.uab.storage.entities.WorkflowStepEntity
import com.uab.storage.entities.WorkflowVariableEntity
import kotlinx.coroutines.flow.Flow

data class ProfileTabCountTuple(
  val profileId: String,
  val tabCount: Int,
)

@Dao
interface BrowserProfileDao {
  @Query("SELECT * FROM browser_profiles ORDER BY isDefault DESC, profileNumber ASC, createdAt ASC")
  fun observeProfiles(): Flow<List<BrowserProfileEntity>>

  @Query("SELECT * FROM browser_profiles ORDER BY isDefault DESC, profileNumber ASC, createdAt ASC")
  suspend fun getAllProfiles(): List<BrowserProfileEntity>

  @Query("SELECT * FROM browser_profiles WHERE id = :profileId LIMIT 1")
  suspend fun getProfileById(profileId: String): BrowserProfileEntity?

  @Query("SELECT * FROM browser_profiles WHERE profileNumber = :profileNumber LIMIT 1")
  suspend fun getProfileByNumber(profileNumber: Int): BrowserProfileEntity?

  @Query("SELECT MAX(profileNumber) FROM browser_profiles")
  suspend fun getMaxProfileNumber(): Int?

  @Query("SELECT * FROM browser_profiles WHERE LOWER(profileName) = LOWER(:profileName) LIMIT 1")
  suspend fun getProfileByName(profileName: String): BrowserProfileEntity?

  @Query("SELECT * FROM browser_profiles WHERE profileKey = :profileKey LIMIT 1")
  suspend fun getProfileByKey(profileKey: String): BrowserProfileEntity?

  @Query("SELECT * FROM browser_profiles WHERE isDefault = 1 LIMIT 1")
  suspend fun getDefaultProfile(): BrowserProfileEntity?

  @Query("SELECT * FROM browser_profiles WHERE isActive = 1 LIMIT 1")
  suspend fun getActiveProfile(): BrowserProfileEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertProfile(profile: BrowserProfileEntity)

  @Query(
    """
    UPDATE browser_profiles
    SET isActive = CASE WHEN id = :activeProfileId THEN 1 ELSE 0 END,
        lastUsedAt = CASE WHEN id = :activeProfileId THEN :lastUsedAt ELSE lastUsedAt END,
        updatedAt = CASE WHEN id = :activeProfileId THEN :lastUsedAt ELSE updatedAt END,
        sessionStatus = CASE WHEN id = :activeProfileId THEN :activeStatus ELSE :idleStatus END
    """
  )
  suspend fun activateProfileState(
    activeProfileId: String,
    lastUsedAt: Long,
    activeStatus: String,
    idleStatus: String,
  )

  @Query("UPDATE browser_profiles SET compatibilityStatus = :compatibilityStatus")
  suspend fun updateAllCompatibilityStatuses(compatibilityStatus: String)

  @Query("DELETE FROM browser_profiles WHERE id = :profileId AND isDefault = 0")
  suspend fun deleteNonDefaultProfile(profileId: String): Int
}

@Dao
interface BrowserTabDao {
  @Query("SELECT * FROM browser_tabs ORDER BY profileId ASC, orderIndex ASC")
  fun observeAllTabs(): Flow<List<BrowserTabEntity>>

  @Query("SELECT * FROM browser_tabs WHERE profileId = :profileId ORDER BY orderIndex ASC")
  fun observeTabsForProfile(profileId: String): Flow<List<BrowserTabEntity>>

  @Query("SELECT * FROM browser_tabs WHERE profileId = :profileId ORDER BY orderIndex ASC")
  suspend fun getTabsForProfile(profileId: String): List<BrowserTabEntity>

  @Query("SELECT profileId, COUNT(*) AS tabCount FROM browser_tabs GROUP BY profileId")
  fun observeTabCountsByProfile(): Flow<List<ProfileTabCountTuple>>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertTab(tab: BrowserTabEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertTabs(tabs: List<BrowserTabEntity>)

  @Update
  suspend fun updateTab(tab: BrowserTabEntity)

  @Query("DELETE FROM browser_tabs WHERE id = :tabId")
  suspend fun deleteTabById(tabId: String)

  @Query("DELETE FROM browser_tabs WHERE profileId = :profileId")
  suspend fun deleteTabsForProfile(profileId: String)

  @Query("UPDATE browser_tabs SET isActive = (id = :activeTabId) WHERE profileId = :profileId")
  suspend fun setActiveTab(profileId: String, activeTabId: String)

  @Query("UPDATE browser_tabs SET groupId = NULL WHERE profileId = :profileId AND groupId = :groupId")
  suspend fun clearGroupAssignment(profileId: String, groupId: String)
}

@Dao
interface BookmarkDao {
  @Query("SELECT * FROM bookmarks ORDER BY createdAtMillis ASC")
  fun observeAllBookmarks(): Flow<List<BookmarkEntity>>

  @Query("SELECT * FROM bookmarks WHERE profileId = :profileId ORDER BY createdAtMillis ASC")
  fun observeBookmarks(profileId: String): Flow<List<BookmarkEntity>>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertBookmark(bookmark: BookmarkEntity)

  @Query("DELETE FROM bookmarks WHERE id = :bookmarkId")
  suspend fun deleteBookmark(bookmarkId: String)

  @Query("DELETE FROM bookmarks WHERE profileId = :profileId")
  suspend fun deleteBookmarksForProfile(profileId: String)
}

@Dao
interface BrowserHistoryDao {
  @Query("SELECT * FROM browser_history WHERE profileId = :profileId ORDER BY visitedAtMillis DESC LIMIT :limit")
  fun observeHistory(profileId: String, limit: Int = 500): Flow<List<BrowserHistoryEntity>>

  @Query("SELECT * FROM browser_history WHERE profileId = :profileId ORDER BY visitedAtMillis DESC LIMIT 1")
  suspend fun getLatestEntry(profileId: String): BrowserHistoryEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertEntry(entry: BrowserHistoryEntity)

  @Query("UPDATE browser_history SET title = :title, visitedAtMillis = :visitedAtMillis WHERE id = :entryId AND profileId = :profileId")
  suspend fun updateEntry(profileId: String, entryId: Long, title: String, visitedAtMillis: Long)

  @Query("DELETE FROM browser_history WHERE id = :entryId AND profileId = :profileId")
  suspend fun deleteEntry(profileId: String, entryId: Long)

  @Query("DELETE FROM browser_history WHERE profileId = :profileId")
  suspend fun clearProfileHistory(profileId: String)
}

@Dao
interface WorkflowDao {
  @Query("SELECT * FROM workflows ORDER BY updatedAtMillis DESC")
  fun observeWorkflows(): Flow<List<WorkflowEntity>>

  @Query("SELECT * FROM workflow_steps WHERE workflowId = :workflowId ORDER BY orderIndex ASC")
  fun observeSteps(workflowId: String): Flow<List<WorkflowStepEntity>>

  @Query("SELECT * FROM workflow_variables WHERE workflowId = :workflowId")
  fun observeVariables(workflowId: String): Flow<List<WorkflowVariableEntity>>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertWorkflow(workflow: WorkflowEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertSteps(steps: List<WorkflowStepEntity>)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertVariables(variables: List<WorkflowVariableEntity>)

  @Query("DELETE FROM workflows WHERE id = :workflowId")
  suspend fun deleteWorkflow(workflowId: String)
}

@Dao
interface ExecutionDao {
  @Query("SELECT * FROM executions ORDER BY startedAtMillis DESC")
  fun observeExecutions(): Flow<List<ExecutionEntity>>

  @Query("SELECT * FROM execution_logs WHERE executionId = :executionId ORDER BY timestampMillis ASC")
  fun observeExecutionLogs(executionId: String): Flow<List<ExecutionLogEntity>>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertExecution(execution: ExecutionEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertLog(log: ExecutionLogEntity)
}

@Dao
interface RecordingDao {
  @Query("SELECT * FROM recording_sessions ORDER BY updatedAtMillis DESC")
  fun observeAllSessions(): Flow<List<RecordingSessionEntity>>

  @Query("SELECT * FROM recording_sessions WHERE profileId = :profileId ORDER BY updatedAtMillis DESC")
  fun observeSessionsForProfile(profileId: String): Flow<List<RecordingSessionEntity>>

  @Query("SELECT * FROM recording_sessions WHERE id = :recordingId LIMIT 1")
  suspend fun getSessionById(recordingId: String): RecordingSessionEntity?

  @Query("SELECT * FROM recording_sessions WHERE id = :recordingId LIMIT 1")
  fun observeSessionById(recordingId: String): Flow<RecordingSessionEntity?>

  @Query("SELECT * FROM recorded_actions WHERE recordingId = :recordingId ORDER BY sequenceNumber ASC")
  fun observeActionsForRecording(recordingId: String): Flow<List<RecordedActionEntity>>

  @Query("SELECT * FROM recorded_actions WHERE recordingId = :recordingId ORDER BY sequenceNumber ASC")
  suspend fun getActionsForRecording(recordingId: String): List<RecordedActionEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertSession(session: RecordingSessionEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertAction(action: RecordedActionEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertActions(actions: List<RecordedActionEntity>)

  @Query("DELETE FROM recorded_actions WHERE id = :actionId")
  suspend fun deleteActionById(actionId: String)

  @Query("DELETE FROM recorded_actions WHERE recordingId = :recordingId")
  suspend fun deleteActionsForRecording(recordingId: String)

  @Query("DELETE FROM recording_sessions WHERE id = :recordingId")
  suspend fun deleteSessionById(recordingId: String)

  @Query("DELETE FROM recording_sessions WHERE profileId = :profileId")
  suspend fun deleteSessionsForProfile(profileId: String)

  @Query("UPDATE recording_sessions SET name = :name, description = :description, updatedAtMillis = :updatedAtMillis WHERE id = :recordingId")
  suspend fun updateSessionMetadata(
    recordingId: String,
    name: String,
    description: String,
    updatedAtMillis: Long,
  )

  @Query("UPDATE recording_sessions SET startUrl = :startUrl, updatedAtMillis = :updatedAtMillis WHERE id = :recordingId")
  suspend fun updateSessionStartUrl(
    recordingId: String,
    startUrl: String,
    updatedAtMillis: Long,
  )

  @Query("UPDATE recording_sessions SET actionCount = :actionCount, updatedAtMillis = :updatedAtMillis WHERE id = :recordingId")
  suspend fun updateSessionActionCount(
    recordingId: String,
    actionCount: Int,
    updatedAtMillis: Long,
  )
}

@Dao
interface AutomationExecutionDao {
  @Query("SELECT * FROM automation_execution_sessions ORDER BY startedAtMillis DESC LIMIT :limit")
  fun observeAllExecutions(limit: Int = 100): Flow<List<AutomationExecutionSessionEntity>>

  @Query("SELECT * FROM automation_execution_sessions WHERE recordingId = :recordingId ORDER BY startedAtMillis DESC LIMIT :limit")
  fun observeExecutionsForRecording(recordingId: String, limit: Int = 50): Flow<List<AutomationExecutionSessionEntity>>

  @Query("SELECT * FROM automation_execution_sessions WHERE profileId = :profileId ORDER BY startedAtMillis DESC LIMIT :limit")
  fun observeExecutionsForProfile(profileId: String, limit: Int = 100): Flow<List<AutomationExecutionSessionEntity>>

  @Query("SELECT * FROM automation_execution_sessions WHERE id = :executionId LIMIT 1")
  fun observeExecutionById(executionId: String): Flow<AutomationExecutionSessionEntity?>

  @Query("SELECT * FROM automation_execution_sessions WHERE id = :executionId LIMIT 1")
  suspend fun getExecutionById(executionId: String): AutomationExecutionSessionEntity?

  @Query("SELECT * FROM automation_action_results WHERE executionId = :executionId ORDER BY sequenceNumber ASC")
  fun observeActionResults(executionId: String): Flow<List<AutomationActionResultEntity>>

  @Query("SELECT * FROM automation_action_results WHERE executionId = :executionId ORDER BY sequenceNumber ASC")
  suspend fun getActionResults(executionId: String): List<AutomationActionResultEntity>

  @Query("SELECT * FROM automation_diagnostic_events WHERE executionId = :executionId ORDER BY timestampMillis ASC, id ASC LIMIT :limit")
  fun observeDiagnosticEvents(executionId: String, limit: Int = 500): Flow<List<AutomationDiagnosticEventEntity>>

  @Query("SELECT * FROM automation_diagnostic_events WHERE executionId = :executionId ORDER BY timestampMillis ASC, id ASC LIMIT :limit")
  suspend fun getDiagnosticEvents(executionId: String, limit: Int = 500): List<AutomationDiagnosticEventEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertExecution(session: AutomationExecutionSessionEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertActionResult(result: AutomationActionResultEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertActionResults(results: List<AutomationActionResultEntity>)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertDiagnosticEvent(event: AutomationDiagnosticEventEntity)

  @Query(
    """
    DELETE FROM automation_diagnostic_events
    WHERE executionId = :executionId
      AND id NOT IN (
        SELECT id FROM automation_diagnostic_events
        WHERE executionId = :executionId
        ORDER BY timestampMillis DESC, id DESC
        LIMIT :maxEntries
      )
    """
  )
  suspend fun trimDiagnosticEvents(executionId: String, maxEntries: Int = 400)

  @Query("DELETE FROM automation_execution_sessions WHERE id = :executionId")
  suspend fun deleteExecutionById(executionId: String)

  @Query("DELETE FROM automation_execution_sessions WHERE profileId = :profileId")
  suspend fun deleteExecutionsForProfile(profileId: String)

  @Query(
    """
    DELETE FROM automation_execution_sessions
    WHERE id NOT IN (
      SELECT id FROM automation_execution_sessions
      ORDER BY startedAtMillis DESC
      LIMIT :maxSessions
    )
    """
  )
  suspend fun trimOldSessions(maxSessions: Int = 100)
}

@Dao
interface TabSessionDao {
  @Query("SELECT * FROM tab_groups WHERE profileId = :profileId ORDER BY orderIndex ASC, createdAtMillis ASC")
  fun observeTabGroupsForProfile(profileId: String): Flow<List<TabGroupEntity>>

  @Query("SELECT * FROM tab_groups WHERE profileId = :profileId ORDER BY orderIndex ASC, createdAtMillis ASC")
  suspend fun getTabGroupsForProfile(profileId: String): List<TabGroupEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertTabGroup(group: TabGroupEntity)

  @Query("DELETE FROM tab_groups WHERE id = :groupId AND profileId = :profileId")
  suspend fun deleteTabGroup(profileId: String, groupId: String)

  @Query("DELETE FROM tab_groups WHERE profileId = :profileId")
  suspend fun deleteTabGroupsForProfile(profileId: String)

  @Query("SELECT * FROM recently_closed_tabs WHERE profileId = :profileId ORDER BY closedAtMillis DESC LIMIT :limit")
  fun observeRecentlyClosedTabsForProfile(profileId: String, limit: Int = 25): Flow<List<RecentlyClosedTabEntity>>

  @Query("SELECT * FROM recently_closed_tabs WHERE profileId = :profileId ORDER BY closedAtMillis DESC LIMIT :limit")
  suspend fun getRecentlyClosedTabsForProfile(profileId: String, limit: Int = 25): List<RecentlyClosedTabEntity>

  @Query("SELECT * FROM recently_closed_tabs WHERE id = :closedId AND profileId = :profileId LIMIT 1")
  suspend fun getRecentlyClosedTab(profileId: String, closedId: String): RecentlyClosedTabEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertRecentlyClosedTab(entry: RecentlyClosedTabEntity)

  @Query("DELETE FROM recently_closed_tabs WHERE id = :closedId AND profileId = :profileId")
  suspend fun deleteRecentlyClosedTab(profileId: String, closedId: String)

  @Query("DELETE FROM recently_closed_tabs WHERE profileId = :profileId")
  suspend fun clearRecentlyClosedTabsForProfile(profileId: String)

  @Query(
    """
    DELETE FROM recently_closed_tabs
    WHERE profileId = :profileId
      AND id NOT IN (
        SELECT id FROM recently_closed_tabs
        WHERE profileId = :profileId
        ORDER BY closedAtMillis DESC
        LIMIT :maxEntries
      )
    """
  )
  suspend fun trimRecentlyClosedTabs(profileId: String, maxEntries: Int = 25)

  @Query("SELECT * FROM browser_session_states WHERE profileId = :profileId LIMIT 1")
  suspend fun getSessionState(profileId: String): BrowserSessionStateEntity?

  @Query("SELECT * FROM browser_session_states WHERE profileId = :profileId LIMIT 1")
  fun observeSessionState(profileId: String): Flow<BrowserSessionStateEntity?>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertSessionState(state: BrowserSessionStateEntity)

  @Query("DELETE FROM browser_session_states WHERE profileId = :profileId")
  suspend fun deleteSessionStateForProfile(profileId: String)
}


