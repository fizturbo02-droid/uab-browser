package com.uab.storage.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "workflow_definitions",
  indices = [
    Index(value = ["profileId"]),
    Index(value = ["updatedAtMillis"]),
  ],
)
data class WorkflowGraphDefinitionEntity(
  @PrimaryKey val id: String,
  val name: String,
  val description: String = "",
  val profileId: String,
  val schemaVersion: Int,
  val revision: Int,
  val createdAtMillis: Long,
  val updatedAtMillis: Long,
  val startNodeId: String? = null,
  val endNodeIdsJson: String = "[]",
  val lastCompiledFingerprint: String? = null,
  val lastCompiledRevision: Int? = null,
)

@Entity(
  tableName = "workflow_nodes",
  foreignKeys = [
    ForeignKey(
      entity = WorkflowGraphDefinitionEntity::class,
      parentColumns = ["id"],
      childColumns = ["workflowId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [
    Index(value = ["workflowId"]),
  ],
)
data class WorkflowGraphNodeEntity(
  @PrimaryKey val id: String,
  val workflowId: String,
  val nodeType: String,
  val displayName: String,
  val posX: Float,
  val posY: Float,
  val configSchemaVersion: Int,
  val configJson: String,
  val linkedRecordingId: String? = null,
  val linkedActionId: String? = null,
  val linkedExtractionDefinitionId: String? = null,
  val linkedScriptId: String? = null,
  val enabled: Boolean = true,
  val notes: String = "",
  val orderHint: Int = 0,
)

@Entity(
  tableName = "workflow_connections",
  foreignKeys = [
    ForeignKey(
      entity = WorkflowGraphDefinitionEntity::class,
      parentColumns = ["id"],
      childColumns = ["workflowId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [
    Index(value = ["workflowId"]),
    Index(value = ["sourceNodeId"]),
    Index(value = ["destinationNodeId"]),
  ],
)
data class WorkflowGraphConnectionEntity(
  @PrimaryKey val id: String,
  val workflowId: String,
  val sourceNodeId: String,
  val sourcePortId: String,
  val destinationNodeId: String,
  val destinationPortId: String,
  val connectionType: String,
)

@Entity(
  tableName = "workflow_revisions",
  foreignKeys = [
    ForeignKey(
      entity = WorkflowGraphDefinitionEntity::class,
      parentColumns = ["id"],
      childColumns = ["workflowId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [
    Index(value = ["workflowId"]),
    Index(value = ["workflowId", "revisionNumber"]),
  ],
)
data class WorkflowGraphRevisionEntity(
  @PrimaryKey val id: String,
  val workflowId: String,
  val revisionNumber: Int,
  val compiledFingerprint: String? = null,
  val snapshotSummary: String = "",
  val createdAtMillis: Long,
)
