package com.uab.storage.repository

import com.uab.storage.UabDatabase
import com.uab.storage.entities.VisualSelectorEntity
import kotlinx.coroutines.flow.Flow

interface VisualSelectorPersistenceRepository {
  fun observeAllSelectors(): Flow<List<VisualSelectorEntity>>
  fun observeSelectorsForProfile(profileId: String): Flow<List<VisualSelectorEntity>>
  fun observeSelector(selectorId: String): Flow<VisualSelectorEntity?>
  suspend fun getAllSelectors(): List<VisualSelectorEntity>
  suspend fun getSelectorsForProfile(profileId: String): List<VisualSelectorEntity>
  suspend fun getSelector(selectorId: String): VisualSelectorEntity?
  suspend fun saveSelector(entity: VisualSelectorEntity)
  suspend fun deleteSelector(selectorId: String)
  suspend fun deleteSelectorsForProfile(profileId: String)
}

class RoomVisualSelectorPersistenceRepository(
  private val database: UabDatabase,
) : VisualSelectorPersistenceRepository {
  override fun observeAllSelectors(): Flow<List<VisualSelectorEntity>> =
    database.visualSelectorDao().observeAllSelectors()

  override fun observeSelectorsForProfile(profileId: String): Flow<List<VisualSelectorEntity>> =
    database.visualSelectorDao().observeSelectorsForProfile(profileId)

  override fun observeSelector(selectorId: String): Flow<VisualSelectorEntity?> =
    database.visualSelectorDao().observeSelectorById(selectorId)

  override suspend fun getAllSelectors(): List<VisualSelectorEntity> =
    database.visualSelectorDao().getAllSelectors()

  override suspend fun getSelectorsForProfile(profileId: String): List<VisualSelectorEntity> =
    database.visualSelectorDao().getSelectorsForProfile(profileId)

  override suspend fun getSelector(selectorId: String): VisualSelectorEntity? =
    database.visualSelectorDao().getSelectorById(selectorId)

  override suspend fun saveSelector(entity: VisualSelectorEntity) {
    database.visualSelectorDao().upsertSelector(entity)
  }

  override suspend fun deleteSelector(selectorId: String) {
    database.visualSelectorDao().deleteSelectorById(selectorId)
  }

  override suspend fun deleteSelectorsForProfile(profileId: String) {
    database.visualSelectorDao().deleteSelectorsForProfile(profileId)
  }
}
