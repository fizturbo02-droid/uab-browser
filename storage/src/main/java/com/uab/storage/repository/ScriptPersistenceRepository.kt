package com.uab.storage.repository

import androidx.room.withTransaction
import com.uab.storage.UabDatabase
import com.uab.storage.entities.ScriptDefinitionEntity
import com.uab.storage.entities.ScriptRevisionEntity
import kotlinx.coroutines.flow.Flow

interface ScriptPersistenceRepository {
  fun observeAllScripts(): Flow<List<ScriptDefinitionEntity>>
  fun observeScriptsForProfile(profileId: String): Flow<List<ScriptDefinitionEntity>>
  fun observeScript(scriptId: String): Flow<ScriptDefinitionEntity?>
  suspend fun getAllScripts(): List<ScriptDefinitionEntity>
  suspend fun getScriptsForProfile(profileId: String): List<ScriptDefinitionEntity>
  suspend fun getScript(scriptId: String): ScriptDefinitionEntity?
  suspend fun getRevisions(scriptId: String, limit: Int = 25): List<ScriptRevisionEntity>
  suspend fun getRevisionByNumber(scriptId: String, revisionNumber: Int): ScriptRevisionEntity?
  suspend fun saveScript(
    definition: ScriptDefinitionEntity,
    revisionEntry: ScriptRevisionEntity? = null,
  )
  suspend fun deleteScript(scriptId: String)
  suspend fun deleteScriptsForProfile(profileId: String)
}

class RoomScriptPersistenceRepository(
  private val database: UabDatabase,
) : ScriptPersistenceRepository {
  override fun observeAllScripts(): Flow<List<ScriptDefinitionEntity>> =
    database.scriptDao().observeAllScripts()

  override fun observeScriptsForProfile(profileId: String): Flow<List<ScriptDefinitionEntity>> =
    database.scriptDao().observeScriptsForProfile(profileId)

  override fun observeScript(scriptId: String): Flow<ScriptDefinitionEntity?> =
    database.scriptDao().observeScriptById(scriptId)

  override suspend fun getAllScripts(): List<ScriptDefinitionEntity> =
    database.scriptDao().getAllScripts()

  override suspend fun getScriptsForProfile(profileId: String): List<ScriptDefinitionEntity> =
    database.scriptDao().getScriptsForProfile(profileId)

  override suspend fun getScript(scriptId: String): ScriptDefinitionEntity? =
    database.scriptDao().getScriptById(scriptId)

  override suspend fun getRevisions(scriptId: String, limit: Int): List<ScriptRevisionEntity> =
    database.scriptDao().getRevisionsForScript(scriptId, limit)

  override suspend fun getRevisionByNumber(scriptId: String, revisionNumber: Int): ScriptRevisionEntity? =
    database.scriptDao().getRevisionByNumber(scriptId, revisionNumber)

  override suspend fun saveScript(
    definition: ScriptDefinitionEntity,
    revisionEntry: ScriptRevisionEntity?,
  ) {
    database.withTransaction {
      val dao = database.scriptDao()
      dao.upsertScript(definition)
      if (revisionEntry != null) {
        dao.insertRevision(revisionEntry)
        dao.trimRevisionsForScript(definition.id, maxRevisions = 25)
      }
    }
  }

  override suspend fun deleteScript(scriptId: String) {
    database.scriptDao().deleteScriptById(scriptId)
  }

  override suspend fun deleteScriptsForProfile(profileId: String) {
    database.scriptDao().deleteScriptsForProfile(profileId)
  }
}
