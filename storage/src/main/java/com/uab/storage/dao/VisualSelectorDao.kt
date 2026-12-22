package com.uab.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.uab.storage.entities.VisualSelectorEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface VisualSelectorDao {
  @Query("SELECT * FROM visual_selectors ORDER BY updatedAtMillis DESC")
  fun observeAllSelectors(): Flow<List<VisualSelectorEntity>>

  @Query("SELECT * FROM visual_selectors WHERE profileId = :profileId ORDER BY updatedAtMillis DESC")
  fun observeSelectorsForProfile(profileId: String): Flow<List<VisualSelectorEntity>>

  @Query("SELECT * FROM visual_selectors WHERE id = :selectorId LIMIT 1")
  fun observeSelectorById(selectorId: String): Flow<VisualSelectorEntity?>

  @Query("SELECT * FROM visual_selectors ORDER BY updatedAtMillis DESC")
  suspend fun getAllSelectors(): List<VisualSelectorEntity>

  @Query("SELECT * FROM visual_selectors WHERE profileId = :profileId ORDER BY updatedAtMillis DESC")
  suspend fun getSelectorsForProfile(profileId: String): List<VisualSelectorEntity>

  @Query("SELECT * FROM visual_selectors WHERE id = :selectorId LIMIT 1")
  suspend fun getSelectorById(selectorId: String): VisualSelectorEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertSelector(entity: VisualSelectorEntity)

  @Query("DELETE FROM visual_selectors WHERE id = :selectorId")
  suspend fun deleteSelectorById(selectorId: String)

  @Query("DELETE FROM visual_selectors WHERE profileId = :profileId")
  suspend fun deleteSelectorsForProfile(profileId: String)
}
