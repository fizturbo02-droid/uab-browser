package com.uab.storage.repository

import androidx.room.withTransaction
import com.uab.storage.UabDatabase
import com.uab.storage.entities.ExtractionDefinitionEntity
import com.uab.storage.entities.ExtractionFieldEntity
import com.uab.storage.entities.ExtractionRecordEntity
import com.uab.storage.entities.ExtractionRunEntity
import com.uab.storage.entities.ExtractionVariableEntity
import kotlinx.coroutines.flow.Flow

interface ExtractionPersistenceRepository {
  fun observeAllDefinitions(): Flow<List<ExtractionDefinitionEntity>>
  fun observeDefinitionsForProfile(profileId: String): Flow<List<ExtractionDefinitionEntity>>
  suspend fun getDefinition(definitionId: String): ExtractionDefinitionEntity?
  fun observeFields(definitionId: String): Flow<List<ExtractionFieldEntity>>
  suspend fun getFields(definitionId: String): List<ExtractionFieldEntity>
  suspend fun saveDefinitionWithFields(
    definition: ExtractionDefinitionEntity,
    fields: List<ExtractionFieldEntity>,
  )
  suspend fun deleteDefinition(definitionId: String)

  fun observeAllRuns(limit: Int = 100): Flow<List<ExtractionRunEntity>>
  fun observeRunsForDefinition(definitionId: String, limit: Int = 50): Flow<List<ExtractionRunEntity>>
  fun observeRunsForExecution(executionId: String): Flow<List<ExtractionRunEntity>>
  fun observeRunsForProfile(profileId: String, limit: Int = 100): Flow<List<ExtractionRunEntity>>
  suspend fun getRun(runId: String): ExtractionRunEntity?
  suspend fun getRecordsForRun(runId: String): List<ExtractionRecordEntity>
  fun observeRecordsForRun(runId: String): Flow<List<ExtractionRecordEntity>>
  suspend fun saveRunWithRecords(
    run: ExtractionRunEntity,
    records: List<ExtractionRecordEntity>,
  )
  suspend fun deleteRun(runId: String)

  fun observeAllUserDefinedVariables(): Flow<List<ExtractionVariableEntity>>
  fun observeUserDefinedVariables(profileId: String?): Flow<List<ExtractionVariableEntity>>
  fun observeExecutionVariables(executionId: String): Flow<List<ExtractionVariableEntity>>
  suspend fun getExecutionVariables(executionId: String): List<ExtractionVariableEntity>
  suspend fun getUserDefinedVariables(profileId: String?): List<ExtractionVariableEntity>
  suspend fun getUserDefinedVariableByName(name: String, profileId: String?): ExtractionVariableEntity?
  suspend fun getExecutionVariableByName(executionId: String, name: String): ExtractionVariableEntity?
  suspend fun upsertVariable(variable: ExtractionVariableEntity)
  suspend fun deleteVariable(variableId: String)
  suspend fun deleteVariablesForExecution(executionId: String)
}

class RoomExtractionPersistenceRepository(
  private val database: UabDatabase,
) : ExtractionPersistenceRepository {

  override fun observeAllDefinitions(): Flow<List<ExtractionDefinitionEntity>> =
    database.extractionDao().observeAllDefinitions()

  override fun observeDefinitionsForProfile(profileId: String): Flow<List<ExtractionDefinitionEntity>> =
    database.extractionDao().observeDefinitionsForProfile(profileId)

  override suspend fun getDefinition(definitionId: String): ExtractionDefinitionEntity? =
    database.extractionDao().getDefinitionById(definitionId)

  override fun observeFields(definitionId: String): Flow<List<ExtractionFieldEntity>> =
    database.extractionDao().observeFieldsForDefinition(definitionId)

  override suspend fun getFields(definitionId: String): List<ExtractionFieldEntity> =
    database.extractionDao().getFieldsForDefinition(definitionId)

  override suspend fun saveDefinitionWithFields(
    definition: ExtractionDefinitionEntity,
    fields: List<ExtractionFieldEntity>,
  ) {
    val reindexed = fields.mapIndexed { idx, field ->
      field.copy(definitionId = definition.id, orderIndex = idx)
    }
    database.withTransaction {
      val dao = database.extractionDao()
      dao.upsertDefinition(definition)
      dao.deleteFieldsForDefinition(definition.id)
      if (reindexed.isNotEmpty()) {
        dao.upsertFields(reindexed)
      }
    }
  }

  override suspend fun deleteDefinition(definitionId: String) {
    database.extractionDao().deleteDefinitionById(definitionId)
  }

  override fun observeAllRuns(limit: Int): Flow<List<ExtractionRunEntity>> =
    database.extractionDao().observeAllRuns(limit)

  override fun observeRunsForDefinition(definitionId: String, limit: Int): Flow<List<ExtractionRunEntity>> =
    database.extractionDao().observeRunsForDefinition(definitionId, limit)

  override fun observeRunsForExecution(executionId: String): Flow<List<ExtractionRunEntity>> =
    database.extractionDao().observeRunsForExecution(executionId)

  override fun observeRunsForProfile(profileId: String, limit: Int): Flow<List<ExtractionRunEntity>> =
    database.extractionDao().observeRunsForProfile(profileId, limit)

  override suspend fun getRun(runId: String): ExtractionRunEntity? =
    database.extractionDao().getRunById(runId)

  override suspend fun getRecordsForRun(runId: String): List<ExtractionRecordEntity> =
    database.extractionDao().getRecordsForRun(runId)

  override fun observeRecordsForRun(runId: String): Flow<List<ExtractionRecordEntity>> =
    database.extractionDao().observeRecordsForRun(runId)

  override suspend fun saveRunWithRecords(
    run: ExtractionRunEntity,
    records: List<ExtractionRecordEntity>,
  ) {
    val normalizedRecords = records.mapIndexed { idx, rec ->
      rec.copy(runId = run.id, recordIndex = idx)
    }
    database.withTransaction {
      val dao = database.extractionDao()
      dao.upsertRun(run)
      dao.deleteRecordsForRun(run.id)
      if (normalizedRecords.isNotEmpty()) {
        dao.upsertRecords(normalizedRecords)
      }
      dao.trimOldRuns(maxRuns = 200)
    }
  }

  override suspend fun deleteRun(runId: String) {
    database.extractionDao().deleteRunById(runId)
  }

  override fun observeAllUserDefinedVariables(): Flow<List<ExtractionVariableEntity>> =
    database.extractionDao().observeAllUserDefinedVariables()

  override fun observeUserDefinedVariables(profileId: String?): Flow<List<ExtractionVariableEntity>> =
    database.extractionDao().observeUserDefinedVariables(profileId)

  override fun observeExecutionVariables(executionId: String): Flow<List<ExtractionVariableEntity>> =
    database.extractionDao().observeExecutionVariables(executionId)

  override suspend fun getExecutionVariables(executionId: String): List<ExtractionVariableEntity> =
    database.extractionDao().getExecutionVariables(executionId)

  override suspend fun getUserDefinedVariables(profileId: String?): List<ExtractionVariableEntity> =
    database.extractionDao().getUserDefinedVariables(profileId)

  override suspend fun getUserDefinedVariableByName(name: String, profileId: String?): ExtractionVariableEntity? =
    database.extractionDao().getUserDefinedVariableByName(name, profileId)

  override suspend fun getExecutionVariableByName(executionId: String, name: String): ExtractionVariableEntity? =
    database.extractionDao().getExecutionVariableByName(executionId, name)

  override suspend fun upsertVariable(variable: ExtractionVariableEntity) {
    database.extractionDao().upsertVariable(variable)
  }

  override suspend fun deleteVariable(variableId: String) {
    database.extractionDao().deleteVariableById(variableId)
  }

  override suspend fun deleteVariablesForExecution(executionId: String) {
    database.extractionDao().deleteVariablesForExecution(executionId)
  }
}
