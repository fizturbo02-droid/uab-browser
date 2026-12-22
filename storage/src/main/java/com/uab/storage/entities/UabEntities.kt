package com.uab.storage.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "browser_profiles",
  indices = [Index(value = ["profileKey"], unique = true)],
)
data class BrowserProfileEntity(
  @PrimaryKey val id: String,
  val profileName: String,
  val profileKey: String,
  val description: String = "",
  val avatarColor: Long = 0xFF00B4D8L,
  val avatarIcon: String = "PERSON",
  val userAgentMode: String = "MOBILE",
  val isDefault: Boolean = false,
  val isActive: Boolean = false,
  val createdAt: Long,
  val updatedAt: Long,
  val lastUsedAt: Long,
  val sessionStatus: String = "IDLE",
  val compatibilityStatus: String = "UNKNOWN",
  val profileNumber: Int = 1,
)

@Entity(
  tableName = "browser_tabs",
  foreignKeys = [
    ForeignKey(
      entity = BrowserProfileEntity::class,
      parentColumns = ["id"],
      childColumns = ["profileId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [Index("profileId")],
)
data class BrowserTabEntity(
  @PrimaryKey val id: String,
  val profileId: String,
  val title: String,
  val url: String,
  val isActive: Boolean,
  val orderIndex: Int,
  val userAgentMode: String,
  val updatedAtMillis: Long,
  val canGoBack: Boolean = false,
  val canGoForward: Boolean = false,
  val groupId: String? = null,
  val isPinned: Boolean = false,
  val isSuspended: Boolean = false,
  val lastActivatedAtMillis: Long = 0L,
)

@Entity(tableName = "workflows")
data class WorkflowEntity(
  @PrimaryKey val id: String,
  val name: String,
  val description: String,
  val profileId: String?,
  val createdAtMillis: Long,
  val updatedAtMillis: Long,
)

@Entity(
  tableName = "workflow_steps",
  foreignKeys = [
    ForeignKey(
      entity = WorkflowEntity::class,
      parentColumns = ["id"],
      childColumns = ["workflowId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [Index("workflowId")],
)
data class WorkflowStepEntity(
  @PrimaryKey val id: String,
  val workflowId: String,
  val parentStepId: String?,
  val orderIndex: Int,
  val stepType: String,
  val label: String,
  val configJson: String,
)

@Entity(
  tableName = "workflow_variables",
  foreignKeys = [
    ForeignKey(
      entity = WorkflowEntity::class,
      parentColumns = ["id"],
      childColumns = ["workflowId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [Index("workflowId")],
)
data class WorkflowVariableEntity(
  @PrimaryKey val id: String,
  val workflowId: String,
  val name: String,
  val value: String,
  val isSecret: Boolean,
)

@Entity(
  tableName = "executions",
  indices = [Index("workflowId"), Index("profileId")],
)
data class ExecutionEntity(
  @PrimaryKey val id: String,
  val workflowId: String,
  val profileId: String,
  val status: String,
  val startedAtMillis: Long,
  val completedAtMillis: Long?,
  val summary: String?,
)

@Entity(
  tableName = "execution_logs",
  foreignKeys = [
    ForeignKey(
      entity = ExecutionEntity::class,
      parentColumns = ["id"],
      childColumns = ["executionId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [Index("executionId")],
)
data class ExecutionLogEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val executionId: String,
  val workflowId: String,
  val profileId: String,
  val currentUrl: String,
  val actionName: String,
  val status: String,
  val durationMillis: Long,
  val errorDetails: String?,
  val retryAttempts: Int,
  val timestampMillis: Long,
)

@Entity(tableName = "bookmarks")
data class BookmarkEntity(
  @PrimaryKey val id: String,
  val profileId: String,
  val title: String,
  val url: String,
  val createdAtMillis: Long,
)

@Entity(
  tableName = "browser_history",
  indices = [Index("profileId"), Index("visitedAtMillis")],
)
data class BrowserHistoryEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val profileId: String,
  val title: String,
  val url: String,
  val visitedAtMillis: Long,
)

@Entity(
  tableName = "recording_sessions",
  indices = [
    Index(value = ["profileId"]),
    Index(value = ["updatedAtMillis"]),
  ],
)
data class RecordingSessionEntity(
  @PrimaryKey val id: String,
  val name: String,
  val description: String = "",
  val profileId: String,
  val sourceTabId: String,
  val startUrl: String = "",
  val startTimestampMillis: Long,
  val endTimestampMillis: Long? = null,
  val status: String,
  val actionCount: Int = 0,
  val createdAtMillis: Long,
  val updatedAtMillis: Long,
)

@Entity(
  tableName = "recorded_actions",
  foreignKeys = [
    ForeignKey(
      entity = RecordingSessionEntity::class,
      parentColumns = ["id"],
      childColumns = ["recordingId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [
    Index(value = ["recordingId"]),
    Index(value = ["recordingId", "sequenceNumber"]),
  ],
)
data class RecordedActionEntity(
  @PrimaryKey val id: String,
  val recordingId: String,
  val sequenceNumber: Int,
  val actionType: String,
  val description: String = "",
  val actionPayloadJson: String,
  val targetMetadataJson: String,
  val timestampMillis: Long,
)

@Entity(
  tableName = "automation_execution_sessions",
  indices = [
    Index(value = ["recordingId"]),
    Index(value = ["profileId"]),
    Index(value = ["startedAtMillis"]),
  ],
)
data class AutomationExecutionSessionEntity(
  @PrimaryKey val id: String,
  val recordingId: String,
  val recordingName: String,
  val profileId: String,
  val tabId: String,
  val startedAtMillis: Long,
  val completedAtMillis: Long? = null,
  val finalStatus: String,
  val totalActionCount: Int = 0,
  val successfulActionCount: Int = 0,
  val failedActionCount: Int = 0,
  val cancelledActionCount: Int = 0,
  val currentActionIndex: Int = 0,
  val failureSummary: String? = null,
)

@Entity(
  tableName = "automation_action_results",
  foreignKeys = [
    ForeignKey(
      entity = AutomationExecutionSessionEntity::class,
      parentColumns = ["id"],
      childColumns = ["executionId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [
    Index(value = ["executionId"]),
    Index(value = ["executionId", "sequenceNumber"]),
  ],
)
data class AutomationActionResultEntity(
  @PrimaryKey val id: String,
  val executionId: String,
  val actionId: String,
  val sequenceNumber: Int,
  val actionType: String,
  val actionDescription: String,
  val status: String,
  val startedAtMillis: Long,
  val endedAtMillis: Long? = null,
  val durationMillis: Long = 0L,
  val resolvedSelector: String? = null,
  val reidentificationOutcome: String? = null,
  val retryCount: Int = 0,
  val errorCategory: String? = null,
  val diagnosticMessage: String = "",
)

@Entity(
  tableName = "automation_diagnostic_events",
  foreignKeys = [
    ForeignKey(
      entity = AutomationExecutionSessionEntity::class,
      parentColumns = ["id"],
      childColumns = ["executionId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [
    Index(value = ["executionId"]),
    Index(value = ["executionId", "timestampMillis"]),
  ],
)
data class AutomationDiagnosticEventEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0L,
  val executionId: String,
  val recordingId: String,
  val profileId: String,
  val tabId: String,
  val actionId: String? = null,
  val sequenceNumber: Int? = null,
  val eventType: String,
  val severity: String,
  val pageUrl: String = "",
  val message: String,
  val timestampMillis: Long,
)

