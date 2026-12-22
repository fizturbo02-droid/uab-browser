package com.uab.storage.repository

import com.uab.storage.UabDatabase
import com.uab.storage.entities.BrowserDownloadEntity
import com.uab.storage.entities.SitePermissionRecordEntity
import kotlinx.coroutines.flow.Flow

interface BrowserFilePersistenceRepository {
  fun observeDownloadsForProfile(profileId: String): Flow<List<BrowserDownloadEntity>>
  suspend fun getDownloadsForProfile(profileId: String): List<BrowserDownloadEntity>
  suspend fun getDownloadById(id: String): BrowserDownloadEntity?
  suspend fun upsertDownload(entity: BrowserDownloadEntity)
  suspend fun deleteDownload(id: String)
  suspend fun clearFinishedDownloadsForProfile(profileId: String)
  suspend fun deleteDownloadsForProfile(profileId: String)

  fun observeSitePermissionsForProfile(profileId: String): Flow<List<SitePermissionRecordEntity>>
  suspend fun getSitePermissionsForProfile(profileId: String): List<SitePermissionRecordEntity>
  suspend fun getSitePermission(
    profileId: String,
    origin: String,
    permissionType: String,
  ): SitePermissionRecordEntity?
  suspend fun upsertSitePermission(entity: SitePermissionRecordEntity)
  suspend fun revokeSitePermission(
    profileId: String,
    origin: String,
    permissionType: String,
    timestampMillis: Long,
  )
  suspend fun revokeAllPermissionsForOrigin(
    profileId: String,
    origin: String,
    timestampMillis: Long,
  )
  suspend fun deleteSitePermissionsForProfile(profileId: String)
}

class RoomBrowserFilePersistenceRepository(
  private val database: UabDatabase,
) : BrowserFilePersistenceRepository {
  private val dao = database.browserFileDao()

  override fun observeDownloadsForProfile(profileId: String): Flow<List<BrowserDownloadEntity>> =
    dao.observeDownloadsForProfile(profileId)

  override suspend fun getDownloadsForProfile(profileId: String): List<BrowserDownloadEntity> =
    dao.getDownloadsForProfile(profileId)

  override suspend fun getDownloadById(id: String): BrowserDownloadEntity? =
    dao.getDownloadById(id)

  override suspend fun upsertDownload(entity: BrowserDownloadEntity) {
    dao.upsertDownload(entity)
  }

  override suspend fun deleteDownload(id: String) {
    dao.deleteDownloadById(id)
  }

  override suspend fun clearFinishedDownloadsForProfile(profileId: String) {
    dao.clearCompletedDownloadsForProfile(profileId)
  }

  override suspend fun deleteDownloadsForProfile(profileId: String) {
    dao.deleteDownloadsForProfile(profileId)
  }

  override fun observeSitePermissionsForProfile(profileId: String): Flow<List<SitePermissionRecordEntity>> =
    dao.observeSitePermissionsForProfile(profileId)

  override suspend fun getSitePermissionsForProfile(profileId: String): List<SitePermissionRecordEntity> =
    dao.getSitePermissionsForProfile(profileId)

  override suspend fun getSitePermission(
    profileId: String,
    origin: String,
    permissionType: String,
  ): SitePermissionRecordEntity? = dao.getSitePermission(profileId, origin, permissionType)

  override suspend fun upsertSitePermission(entity: SitePermissionRecordEntity) {
    dao.upsertSitePermission(entity)
  }

  override suspend fun revokeSitePermission(
    profileId: String,
    origin: String,
    permissionType: String,
    timestampMillis: Long,
  ) {
    dao.revokeSitePermission(profileId, origin, permissionType, timestampMillis)
  }

  override suspend fun revokeAllPermissionsForOrigin(
    profileId: String,
    origin: String,
    timestampMillis: Long,
  ) {
    dao.revokeAllPermissionsForOrigin(profileId, origin, timestampMillis)
  }

  override suspend fun deleteSitePermissionsForProfile(profileId: String) {
    dao.deleteSitePermissionsForProfile(profileId)
  }
}
