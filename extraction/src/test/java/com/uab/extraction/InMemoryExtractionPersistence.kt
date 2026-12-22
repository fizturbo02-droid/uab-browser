package com.uab.extraction

import com.uab.storage.entities.ExtractionDefinitionEntity
import com.uab.storage.entities.ExtractionFieldEntity
import com.uab.storage.entities.ExtractionRecordEntity
import com.uab.storage.entities.ExtractionRunEntity
import com.uab.storage.entities.ExtractionVariableEntity
import com.uab.storage.repository.ExtractionPersistenceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class InMemoryExtractionPersistence : ExtractionPersistenceRepository {
  private val defs = MutableStateFlow<List<ExtractionDefinitionEntity>>(emptyList())
  private val fields = MutableStateFlow<Map<String, List<ExtractionFieldEntity>>>(emptyMap())
  private val runs = MutableStateFlow<List<ExtractionRunEntity>>(emptyList())
  private val records = MutableStateFlow<Map<String, List<ExtractionRecordEntity>>>(emptyMap())
  private val vars = MutableStateFlow<List<ExtractionVariableEntity>>(emptyList())

  override fun observeAllDefinitions(): Flow<List<ExtractionDefinitionEntity>> = defs

  override fun observeDefinitionsForProfile(profileId: String): Flow<List<ExtractionDefinitionEntity>> =
    defs.map { list -> list.filter { it.profileId == profileId || it.profileId == null } }

  override suspend fun getDefinition(definitionId: String): ExtractionDefinitionEntity? =
    defs.value.firstOrNull { it.id == definitionId }

  override fun observeFields(definitionId: String): Flow<List<ExtractionFieldEntity>> =
    fields.map { it[definitionId].orEmpty().sortedBy { f -> f.orderIndex } }

  override suspend fun getFields(definitionId: String): List<ExtractionFieldEntity> =
    fields.value[definitionId].orEmpty().sortedBy { it.orderIndex }

  override suspend fun saveDefinitionWithFields(
    definition: ExtractionDefinitionEntity,
    fields: List<ExtractionFieldEntity>,
  ) {
    defs.value = defs.value.filterNot { it.id == definition.id } + definition
    this.fields.value = this.fields.value + (definition.id to fields.sortedBy { it.orderIndex })
  }

  override suspend fun deleteDefinition(definitionId: String) {
    defs.value = defs.value.filterNot { it.id == definitionId }
    fields.value = fields.value - definitionId
  }

  override fun observeAllRuns(limit: Int): Flow<List<ExtractionRunEntity>> =
    runs.map { it.sortedByDescending { r -> r.createdAtMillis }.take(limit) }

  override fun observeRunsForDefinition(definitionId: String, limit: Int): Flow<List<ExtractionRunEntity>> =
    runs.map { it.filter { r -> r.definitionId == definitionId }.take(limit) }

  override fun observeRunsForExecution(executionId: String): Flow<List<ExtractionRunEntity>> =
    runs.map { it.filter { r -> r.executionId == executionId } }

  override fun observeRunsForProfile(profileId: String, limit: Int): Flow<List<ExtractionRunEntity>> =
    runs.map { it.filter { r -> r.profileId == profileId }.take(limit) }

  override suspend fun getRun(runId: String): ExtractionRunEntity? =
    runs.value.firstOrNull { it.id == runId }

  override suspend fun getRecordsForRun(runId: String): List<ExtractionRecordEntity> =
    records.value[runId].orEmpty().sortedBy { it.recordIndex }

  override fun observeRecordsForRun(runId: String): Flow<List<ExtractionRecordEntity>> =
    records.map { it[runId].orEmpty().sortedBy { r -> r.recordIndex } }

  override suspend fun saveRunWithRecords(
    run: ExtractionRunEntity,
    records: List<ExtractionRecordEntity>,
  ) {
    runs.value = runs.value.filterNot { it.id == run.id } + run
    this.records.value = this.records.value + (run.id to records.sortedBy { it.recordIndex })
  }

  override suspend fun deleteRun(runId: String) {
    runs.value = runs.value.filterNot { it.id == runId }
    records.value = records.value - runId
  }

  override fun observeAllUserDefinedVariables(): Flow<List<ExtractionVariableEntity>> =
    vars.map { it.filter { v -> v.scope == VariableScope.USER_DEFINED.name } }

  override fun observeUserDefinedVariables(profileId: String?): Flow<List<ExtractionVariableEntity>> =
    vars.map {
      it.filter { v ->
        v.scope == VariableScope.USER_DEFINED.name &&
          (profileId == null || v.profileId == null || v.profileId == profileId)
      }
    }

  override fun observeExecutionVariables(executionId: String): Flow<List<ExtractionVariableEntity>> =
    vars.map { it.filter { v -> v.executionId == executionId } }

  override suspend fun getExecutionVariables(executionId: String): List<ExtractionVariableEntity> =
    vars.value.filter { it.executionId == executionId }

  override suspend fun getUserDefinedVariables(profileId: String?): List<ExtractionVariableEntity> =
    vars.value.filter {
      it.scope == VariableScope.USER_DEFINED.name &&
        (profileId == null || it.profileId == null || it.profileId == profileId)
    }

  override suspend fun getUserDefinedVariableByName(name: String, profileId: String?): ExtractionVariableEntity? =
    vars.value.firstOrNull {
      it.scope == VariableScope.USER_DEFINED.name &&
        it.name == name &&
        (it.profileId == profileId)
    }

  override suspend fun getExecutionVariableByName(executionId: String, name: String): ExtractionVariableEntity? =
    vars.value.firstOrNull { it.executionId == executionId && it.name == name }

  override suspend fun upsertVariable(variable: ExtractionVariableEntity) {
    vars.value = vars.value.filterNot { it.id == variable.id } + variable
  }

  override suspend fun deleteVariable(variableId: String) {
    vars.value = vars.value.filterNot { it.id == variableId }
  }

  override suspend fun deleteVariablesForExecution(executionId: String) {
    vars.value = vars.value.filterNot { it.executionId == executionId }
  }
}
