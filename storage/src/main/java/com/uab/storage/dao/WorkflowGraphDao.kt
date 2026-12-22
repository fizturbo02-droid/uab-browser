package com.uab.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.uab.storage.entities.WorkflowGraphConnectionEntity
import com.uab.storage.entities.WorkflowGraphDefinitionEntity
import com.uab.storage.entities.WorkflowGraphNodeEntity
import com.uab.storage.entities.WorkflowGraphRevisionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface WorkflowGraphDao {
  @Query("SELECT * FROM workflow_definitions ORDER BY updatedAtMillis DESC")
  fun observeAllWorkflows(): Flow<List<WorkflowGraphDefinitionEntity>>

  @Query("SELECT * FROM workflow_definitions WHERE profileId = :profileId ORDER BY updatedAtMillis DESC")
  fun observeWorkflowsForProfile(profileId: String): Flow<List<WorkflowGraphDefinitionEntity>>

  @Query("SELECT * FROM workflow_definitions WHERE id = :workflowId LIMIT 1")
  fun observeWorkflowById(workflowId: String): Flow<WorkflowGraphDefinitionEntity?>

  @Query("SELECT * FROM workflow_definitions ORDER BY updatedAtMillis DESC")
  suspend fun getAllWorkflows(): List<WorkflowGraphDefinitionEntity>

  @Query("SELECT * FROM workflow_definitions WHERE profileId = :profileId ORDER BY updatedAtMillis DESC")
  suspend fun getWorkflowsForProfile(profileId: String): List<WorkflowGraphDefinitionEntity>

  @Query("SELECT * FROM workflow_definitions WHERE id = :workflowId LIMIT 1")
  suspend fun getWorkflowById(workflowId: String): WorkflowGraphDefinitionEntity?

  @Query("SELECT * FROM workflow_nodes WHERE workflowId = :workflowId ORDER BY orderHint ASC, id ASC")
  suspend fun getNodesForWorkflow(workflowId: String): List<WorkflowGraphNodeEntity>

  @Query("SELECT * FROM workflow_nodes WHERE workflowId = :workflowId ORDER BY orderHint ASC, id ASC")
  fun observeNodesForWorkflow(workflowId: String): Flow<List<WorkflowGraphNodeEntity>>

  @Query("SELECT * FROM workflow_connections WHERE workflowId = :workflowId ORDER BY id ASC")
  suspend fun getConnectionsForWorkflow(workflowId: String): List<WorkflowGraphConnectionEntity>

  @Query("SELECT * FROM workflow_connections WHERE workflowId = :workflowId ORDER BY id ASC")
  fun observeConnectionsForWorkflow(workflowId: String): Flow<List<WorkflowGraphConnectionEntity>>

  @Query("SELECT * FROM workflow_revisions WHERE workflowId = :workflowId ORDER BY revisionNumber DESC LIMIT :limit")
  suspend fun getRevisionsForWorkflow(workflowId: String, limit: Int = 20): List<WorkflowGraphRevisionEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertWorkflow(definition: WorkflowGraphDefinitionEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertNodes(nodes: List<WorkflowGraphNodeEntity>)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertConnections(connections: List<WorkflowGraphConnectionEntity>)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertRevision(revision: WorkflowGraphRevisionEntity)

  @Query("DELETE FROM workflow_nodes WHERE workflowId = :workflowId")
  suspend fun deleteNodesForWorkflow(workflowId: String)

  @Query("DELETE FROM workflow_connections WHERE workflowId = :workflowId")
  suspend fun deleteConnectionsForWorkflow(workflowId: String)

  @Query("DELETE FROM workflow_definitions WHERE id = :workflowId")
  suspend fun deleteWorkflowById(workflowId: String)

  @Query("DELETE FROM workflow_definitions WHERE profileId = :profileId")
  suspend fun deleteWorkflowsForProfile(profileId: String)

  @Query(
    """
    DELETE FROM workflow_revisions
    WHERE workflowId = :workflowId
      AND id NOT IN (
        SELECT id FROM workflow_revisions
        WHERE workflowId = :workflowId
        ORDER BY revisionNumber DESC
        LIMIT :maxRevisions
      )
    """
  )
  suspend fun trimRevisionsForWorkflow(workflowId: String, maxRevisions: Int = 20)
}
