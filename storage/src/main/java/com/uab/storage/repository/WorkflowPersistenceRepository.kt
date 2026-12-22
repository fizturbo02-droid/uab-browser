package com.uab.storage.repository

import androidx.room.withTransaction
import com.uab.storage.UabDatabase
import com.uab.storage.entities.WorkflowGraphConnectionEntity
import com.uab.storage.entities.WorkflowGraphDefinitionEntity
import com.uab.storage.entities.WorkflowGraphNodeEntity
import com.uab.storage.entities.WorkflowGraphRevisionEntity
import kotlinx.coroutines.flow.Flow

data class WorkflowGraphAggregate(
  val definition: WorkflowGraphDefinitionEntity,
  val nodes: List<WorkflowGraphNodeEntity>,
  val connections: List<WorkflowGraphConnectionEntity>,
)

interface WorkflowPersistenceRepository {
  fun observeAllWorkflows(): Flow<List<WorkflowGraphDefinitionEntity>>
  fun observeWorkflowsForProfile(profileId: String): Flow<List<WorkflowGraphDefinitionEntity>>
  fun observeWorkflow(workflowId: String): Flow<WorkflowGraphDefinitionEntity?>
  suspend fun getAllWorkflows(): List<WorkflowGraphDefinitionEntity>
  suspend fun getWorkflowsForProfile(profileId: String): List<WorkflowGraphDefinitionEntity>
  suspend fun getWorkflowAggregate(workflowId: String): WorkflowGraphAggregate?
  suspend fun getRevisions(workflowId: String, limit: Int = 20): List<WorkflowGraphRevisionEntity>
  suspend fun saveWorkflowGraph(
    definition: WorkflowGraphDefinitionEntity,
    nodes: List<WorkflowGraphNodeEntity>,
    connections: List<WorkflowGraphConnectionEntity>,
    revisionEntry: WorkflowGraphRevisionEntity? = null,
  )
  suspend fun updateCompilationState(
    workflowId: String,
    revision: Int,
    compiledFingerprint: String,
    updatedAtMillis: Long,
  )
  suspend fun deleteWorkflow(workflowId: String)
  suspend fun deleteWorkflowsForProfile(profileId: String)
}

class RoomWorkflowPersistenceRepository(
  private val database: UabDatabase,
) : WorkflowPersistenceRepository {
  override fun observeAllWorkflows(): Flow<List<WorkflowGraphDefinitionEntity>> =
    database.workflowGraphDao().observeAllWorkflows()

  override fun observeWorkflowsForProfile(profileId: String): Flow<List<WorkflowGraphDefinitionEntity>> =
    database.workflowGraphDao().observeWorkflowsForProfile(profileId)

  override fun observeWorkflow(workflowId: String): Flow<WorkflowGraphDefinitionEntity?> =
    database.workflowGraphDao().observeWorkflowById(workflowId)

  override suspend fun getAllWorkflows(): List<WorkflowGraphDefinitionEntity> =
    database.workflowGraphDao().getAllWorkflows()

  override suspend fun getWorkflowsForProfile(profileId: String): List<WorkflowGraphDefinitionEntity> =
    database.workflowGraphDao().getWorkflowsForProfile(profileId)

  override suspend fun getWorkflowAggregate(workflowId: String): WorkflowGraphAggregate? {
    val dao = database.workflowGraphDao()
    val def = dao.getWorkflowById(workflowId) ?: return null
    val nodes = dao.getNodesForWorkflow(workflowId)
    val connections = dao.getConnectionsForWorkflow(workflowId)
    return WorkflowGraphAggregate(
      definition = def,
      nodes = nodes,
      connections = connections,
    )
  }

  override suspend fun getRevisions(workflowId: String, limit: Int): List<WorkflowGraphRevisionEntity> =
    database.workflowGraphDao().getRevisionsForWorkflow(workflowId, limit)

  override suspend fun saveWorkflowGraph(
    definition: WorkflowGraphDefinitionEntity,
    nodes: List<WorkflowGraphNodeEntity>,
    connections: List<WorkflowGraphConnectionEntity>,
    revisionEntry: WorkflowGraphRevisionEntity?,
  ) {
    database.withTransaction {
      val dao = database.workflowGraphDao()
      dao.upsertWorkflow(definition)
      dao.deleteConnectionsForWorkflow(definition.id)
      dao.deleteNodesForWorkflow(definition.id)
      if (nodes.isNotEmpty()) {
        dao.upsertNodes(nodes)
      }
      if (connections.isNotEmpty()) {
        dao.upsertConnections(connections)
      }
      if (revisionEntry != null) {
        dao.insertRevision(revisionEntry)
        dao.trimRevisionsForWorkflow(definition.id, maxRevisions = 20)
      }
    }
  }

  override suspend fun updateCompilationState(
    workflowId: String,
    revision: Int,
    compiledFingerprint: String,
    updatedAtMillis: Long,
  ) {
    database.withTransaction {
      val dao = database.workflowGraphDao()
      val existing = dao.getWorkflowById(workflowId) ?: return@withTransaction
      if (existing.revision == revision) {
        dao.upsertWorkflow(
          existing.copy(
            lastCompiledFingerprint = compiledFingerprint,
            lastCompiledRevision = revision,
            updatedAtMillis = updatedAtMillis,
          )
        )
      }
    }
  }

  override suspend fun deleteWorkflow(workflowId: String) {
    database.workflowGraphDao().deleteWorkflowById(workflowId)
  }

  override suspend fun deleteWorkflowsForProfile(profileId: String) {
    database.workflowGraphDao().deleteWorkflowsForProfile(profileId)
  }
}
