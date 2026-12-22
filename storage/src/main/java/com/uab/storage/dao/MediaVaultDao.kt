package com.uab.storage.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.uab.storage.entities.MediaVaultEntity
import com.uab.storage.entities.MediaVaultItemEntity
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for Upload Vaults.
 *
 * IMPORTANT: Always uses `@Upsert` (INSERT ... ON CONFLICT DO UPDATE) instead of
 * `@Insert(onConflict = OnConflictStrategy.REPLACE)` because SQLite's REPLACE executes
 * DELETE + INSERT and would trigger ON DELETE CASCADE on `media_vault_items`, silently
 * wiping every file in the vault whenever a vault row is edited or touched.
 */
@Dao
interface MediaVaultDao {
  @Query("SELECT * FROM media_vaults ORDER BY isDefault DESC, updatedAtMillis DESC, name COLLATE NOCASE ASC")
  fun observeAllVaults(): Flow<List<MediaVaultEntity>>

  @Query("SELECT * FROM media_vaults ORDER BY isDefault DESC, updatedAtMillis DESC, name COLLATE NOCASE ASC")
  suspend fun getAllVaults(): List<MediaVaultEntity>

  @Query("SELECT * FROM media_vaults WHERE id = :vaultId LIMIT 1")
  suspend fun getVaultById(vaultId: String): MediaVaultEntity?

  @Upsert
  suspend fun upsertVault(vault: MediaVaultEntity)

  @Query("UPDATE media_vaults SET updatedAtMillis = :updatedAtMillis WHERE id = :vaultId")
  suspend fun touchVaultUpdatedAt(vaultId: String, updatedAtMillis: Long)

  @Query(
    """
    UPDATE media_vaults
    SET name = :name,
        profileId = :profileId,
        defaultDomainPattern = :defaultDomainPattern,
        updatedAtMillis = :updatedAtMillis
    WHERE id = :vaultId
    """
  )
  suspend fun updateVaultMetadata(
    vaultId: String,
    name: String,
    profileId: String?,
    defaultDomainPattern: String,
    updatedAtMillis: Long,
  )

  @Query("UPDATE media_vaults SET isDefault = 0, updatedAtMillis = :updatedAtMillis WHERE profileId = :profileId")
  suspend fun clearDefaultForProfile(profileId: String, updatedAtMillis: Long)

  @Query("UPDATE media_vaults SET isDefault = 0, updatedAtMillis = :updatedAtMillis WHERE profileId IS NULL")
  suspend fun clearDefaultForShared(updatedAtMillis: Long)

  @Query("UPDATE media_vaults SET isDefault = :isDefault, updatedAtMillis = :updatedAtMillis WHERE id = :vaultId")
  suspend fun updateVaultDefaultFlag(vaultId: String, isDefault: Boolean, updatedAtMillis: Long)

  @Transaction
  suspend fun setDefaultVault(vaultId: String, profileId: String?, updatedAtMillis: Long) {
    if (profileId == null) {
      clearDefaultForShared(updatedAtMillis)
    } else {
      clearDefaultForProfile(profileId, updatedAtMillis)
    }
    updateVaultDefaultFlag(vaultId = vaultId, isDefault = true, updatedAtMillis = updatedAtMillis)
  }

  @Query("DELETE FROM media_vaults WHERE id = :vaultId")
  suspend fun deleteVaultById(vaultId: String)

  @Query("SELECT * FROM media_vault_items ORDER BY addedAtMillis DESC, displayName COLLATE NOCASE ASC")
  fun observeAllItems(): Flow<List<MediaVaultItemEntity>>

  @Query("SELECT * FROM media_vault_items WHERE vaultId = :vaultId ORDER BY addedAtMillis DESC, displayName COLLATE NOCASE ASC")
  fun observeItemsForVault(vaultId: String): Flow<List<MediaVaultItemEntity>>

  @Query("SELECT * FROM media_vault_items WHERE vaultId = :vaultId ORDER BY addedAtMillis DESC, displayName COLLATE NOCASE ASC")
  suspend fun getItemsForVault(vaultId: String): List<MediaVaultItemEntity>

  @Query("SELECT * FROM media_vault_items WHERE id = :itemId LIMIT 1")
  suspend fun getItemById(itemId: String): MediaVaultItemEntity?

  @Upsert
  suspend fun upsertItem(item: MediaVaultItemEntity)

  @Query("DELETE FROM media_vault_items WHERE id = :itemId")
  suspend fun deleteItemById(itemId: String)

  @Query("DELETE FROM media_vault_items WHERE vaultId = :vaultId")
  suspend fun deleteItemsForVault(vaultId: String)
}

object MediaVaultDaoProvider {
  fun from(database: com.uab.storage.UabDatabase): MediaVaultDao = database.mediaVaultDao()
}
