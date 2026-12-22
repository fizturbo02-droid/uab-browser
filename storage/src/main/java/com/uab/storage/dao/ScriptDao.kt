package com.uab.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.uab.storage.entities.ScriptDefinitionEntity
import com.uab.storage.entities.ScriptRevisionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ScriptDao {
  @Query("SELECT * FROM script_definitions ORDER BY updatedAtMillis DESC, id ASC")
  fun observeAllScripts(): Flow<List<ScriptDefinitionEntity>>

  @Query("SELECT * FROM script_definitions WHERE profileId = :profileId ORDER BY updatedAtMillis DESC, id ASC")
  fun observeScriptsForProfile(profileId: String): Flow<List<ScriptDefinitionEntity>>

  @Query("SELECT * FROM script_definitions WHERE id = :scriptId LIMIT 1")
  fun observeScriptById(scriptId: String): Flow<ScriptDefinitionEntity?>

  @Query("SELECT * FROM script_definitions ORDER BY updatedAtMillis DESC, id ASC")
  suspend fun getAllScripts(): List<ScriptDefinitionEntity>

  @Query("SELECT * FROM script_definitions WHERE profileId = :profileId ORDER BY updatedAtMillis DESC, id ASC")
  suspend fun getScriptsForProfile(profileId: String): List<ScriptDefinitionEntity>

  @Query("SELECT * FROM script_definitions WHERE id = :scriptId LIMIT 1")
  suspend fun getScriptById(scriptId: String): ScriptDefinitionEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertScript(script: ScriptDefinitionEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertRevision(revision: ScriptRevisionEntity)

  @Query(
    """
    SELECT * FROM script_revisions
    WHERE scriptId = :scriptId
    ORDER BY revisionNumber DESC, createdAtMillis DESC
    LIMIT :limit
    """
  )
  suspend fun getRevisionsForScript(scriptId: String, limit: Int = 25): List<ScriptRevisionEntity>

  @Query(
    """
    SELECT * FROM script_revisions
    WHERE scriptId = :scriptId AND revisionNumber = :revisionNumber
    LIMIT 1
    """
  )
  suspend fun getRevisionByNumber(scriptId: String, revisionNumber: Int): ScriptRevisionEntity?

  @Query(
    """
    DELETE FROM script_revisions
    WHERE scriptId = :scriptId
      AND id NOT IN (
        SELECT id FROM script_revisions
        WHERE scriptId = :scriptId
        ORDER BY revisionNumber DESC, createdAtMillis DESC
        LIMIT :maxRevisions
      )
    """
  )
  suspend fun trimRevisionsForScript(scriptId: String, maxRevisions: Int = 25)

  @Query("DELETE FROM script_definitions WHERE id = :scriptId")
  suspend fun deleteScriptById(scriptId: String)

  @Query("DELETE FROM script_definitions WHERE profileId = :profileId")
  suspend fun deleteScriptsForProfile(profileId: String)
}
