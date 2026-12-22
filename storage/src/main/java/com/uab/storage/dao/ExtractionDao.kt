package com.uab.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.uab.storage.entities.ExtractionDefinitionEntity
import com.uab.storage.entities.ExtractionFieldEntity
import com.uab.storage.entities.ExtractionRecordEntity
import com.uab.storage.entities.ExtractionRunEntity
import com.uab.storage.entities.ExtractionVariableEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ExtractionDao {
  // --- Extraction Definitions & Fields ---
  @Query("SELECT * FROM extraction_definitions ORDER BY updatedAtMillis DESC")
  fun observeAllDefinitions(): Flow<List<ExtractionDefinitionEntity>>

  @Query(
    """
    SELECT * FROM extraction_definitions
    WHERE profileId IS NULL OR profileId = :profileId
    ORDER BY updatedAtMillis DESC
    """
  )
  fun observeDefinitionsForProfile(profileId: String): Flow<List<ExtractionDefinitionEntity>>

  @Query("SELECT * FROM extraction_definitions WHERE id = :definitionId LIMIT 1")
  suspend fun getDefinitionById(definitionId: String): ExtractionDefinitionEntity?

  @Query("SELECT * FROM extraction_fields WHERE definitionId = :definitionId ORDER BY orderIndex ASC")
  fun observeFieldsForDefinition(definitionId: String): Flow<List<ExtractionFieldEntity>>

  @Query("SELECT * FROM extraction_fields WHERE definitionId = :definitionId ORDER BY orderIndex ASC")
  suspend fun getFieldsForDefinition(definitionId: String): List<ExtractionFieldEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertDefinition(definition: ExtractionDefinitionEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertFields(fields: List<ExtractionFieldEntity>)

  @Query("DELETE FROM extraction_fields WHERE definitionId = :definitionId")
  suspend fun deleteFieldsForDefinition(definitionId: String)

  @Query("DELETE FROM extraction_definitions WHERE id = :definitionId")
  suspend fun deleteDefinitionById(definitionId: String)

  @Query("DELETE FROM extraction_definitions WHERE profileId = :profileId")
  suspend fun deleteDefinitionsForProfile(profileId: String)

  // --- Extraction Runs & Records ---
  @Query("SELECT * FROM extraction_runs ORDER BY createdAtMillis DESC LIMIT :limit")
  fun observeAllRuns(limit: Int = 100): Flow<List<ExtractionRunEntity>>

  @Query("SELECT * FROM extraction_runs WHERE definitionId = :definitionId ORDER BY createdAtMillis DESC LIMIT :limit")
  fun observeRunsForDefinition(definitionId: String, limit: Int = 50): Flow<List<ExtractionRunEntity>>

  @Query("SELECT * FROM extraction_runs WHERE executionId = :executionId ORDER BY createdAtMillis ASC")
  fun observeRunsForExecution(executionId: String): Flow<List<ExtractionRunEntity>>

  @Query("SELECT * FROM extraction_runs WHERE profileId = :profileId ORDER BY createdAtMillis DESC LIMIT :limit")
  fun observeRunsForProfile(profileId: String, limit: Int = 100): Flow<List<ExtractionRunEntity>>

  @Query("SELECT * FROM extraction_runs WHERE id = :runId LIMIT 1")
  suspend fun getRunById(runId: String): ExtractionRunEntity?

  @Query("SELECT * FROM extraction_records WHERE runId = :runId ORDER BY recordIndex ASC")
  suspend fun getRecordsForRun(runId: String): List<ExtractionRecordEntity>

  @Query("SELECT * FROM extraction_records WHERE runId = :runId ORDER BY recordIndex ASC")
  fun observeRecordsForRun(runId: String): Flow<List<ExtractionRecordEntity>>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertRun(run: ExtractionRunEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertRecords(records: List<ExtractionRecordEntity>)

  @Query("DELETE FROM extraction_records WHERE runId = :runId")
  suspend fun deleteRecordsForRun(runId: String)

  @Query("DELETE FROM extraction_runs WHERE id = :runId")
  suspend fun deleteRunById(runId: String)

  @Query("DELETE FROM extraction_runs WHERE profileId = :profileId")
  suspend fun deleteRunsForProfile(profileId: String)

  @Query(
    """
    DELETE FROM extraction_runs
    WHERE id NOT IN (
      SELECT id FROM extraction_runs
      ORDER BY createdAtMillis DESC
      LIMIT :maxRuns
    )
    """
  )
  suspend fun trimOldRuns(maxRuns: Int = 200)

  // --- Variables ---
  @Query("SELECT * FROM extraction_variables WHERE scope = 'USER_DEFINED' AND (profileId IS NULL OR profileId = :profileId) ORDER BY name ASC")
  fun observeUserDefinedVariables(profileId: String?): Flow<List<ExtractionVariableEntity>>

  @Query("SELECT * FROM extraction_variables WHERE scope = 'USER_DEFINED' ORDER BY name ASC")
  fun observeAllUserDefinedVariables(): Flow<List<ExtractionVariableEntity>>

  @Query("SELECT * FROM extraction_variables WHERE executionId = :executionId ORDER BY name ASC")
  fun observeExecutionVariables(executionId: String): Flow<List<ExtractionVariableEntity>>

  @Query("SELECT * FROM extraction_variables WHERE executionId = :executionId ORDER BY name ASC")
  suspend fun getExecutionVariables(executionId: String): List<ExtractionVariableEntity>

  @Query("SELECT * FROM extraction_variables WHERE scope = 'USER_DEFINED' AND (profileId IS NULL OR profileId = :profileId) ORDER BY name ASC")
  suspend fun getUserDefinedVariables(profileId: String?): List<ExtractionVariableEntity>

  @Query("SELECT * FROM extraction_variables WHERE scope = 'USER_DEFINED' AND name = :name AND (profileId = :profileId OR (profileId IS NULL AND :profileId IS NULL)) LIMIT 1")
  suspend fun getUserDefinedVariableByName(name: String, profileId: String?): ExtractionVariableEntity?

  @Query("SELECT * FROM extraction_variables WHERE executionId = :executionId AND name = :name LIMIT 1")
  suspend fun getExecutionVariableByName(executionId: String, name: String): ExtractionVariableEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertVariable(variable: ExtractionVariableEntity)

  @Query("DELETE FROM extraction_variables WHERE id = :variableId")
  suspend fun deleteVariableById(variableId: String)

  @Query("DELETE FROM extraction_variables WHERE executionId = :executionId")
  suspend fun deleteVariablesForExecution(executionId: String)

  @Query("DELETE FROM extraction_variables WHERE profileId = :profileId")
  suspend fun deleteVariablesForProfile(profileId: String)
}
