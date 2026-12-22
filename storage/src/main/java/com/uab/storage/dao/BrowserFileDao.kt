package com.uab.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.uab.storage.entities.BrowserDownloadEntity
import com.uab.storage.entities.SitePermissionRecordEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface BrowserFileDao {
  @Query("SELECT * FROM browser_downloads WHERE profileId = :profileId ORDER BY createdAtMillis DESC")
  fun observeDownloadsForProfile(profileId: String): Flow<List<BrowserDownloadEntity>>

  @Query("SELECT * FROM browser_downloads WHERE profileId = :profileId ORDER BY createdAtMillis DESC")
  suspend fun getDownloadsForProfile(profileId: String): List<BrowserDownloadEntity>

  @Query("SELECT * FROM browser_downloads WHERE id = :id LIMIT 1")
  suspend fun getDownloadById(id: String): BrowserDownloadEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertDownload(entity: BrowserDownloadEntity)

  @Query("DELETE FROM browser_downloads WHERE id = :id")
  suspend fun deleteDownloadById(id: String)

  @Query("DELETE FROM browser_downloads WHERE profileId = :profileId AND status IN ('COMPLETED', 'FAILED', 'CANCELLED', 'BLOCKED')")
  suspend fun clearCompletedDownloadsForProfile(profileId: String)

  @Query("DELETE FROM browser_downloads WHERE profileId = :profileId")
  suspend fun deleteDownloadsForProfile(profileId: String)

  @Query("SELECT * FROM site_permissions WHERE profileId = :profileId ORDER BY updatedAtMillis DESC")
  fun observeSitePermissionsForProfile(profileId: String): Flow<List<SitePermissionRecordEntity>>

  @Query("SELECT * FROM site_permissions WHERE profileId = :profileId ORDER BY updatedAtMillis DESC")
  suspend fun getSitePermissionsForProfile(profileId: String): List<SitePermissionRecordEntity>

  @Query("SELECT * FROM site_permissions WHERE profileId = :profileId AND origin = :origin AND permissionType = :permissionType LIMIT 1")
  suspend fun getSitePermission(profileId: String, origin: String, permissionType: String): SitePermissionRecordEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertSitePermission(entity: SitePermissionRecordEntity)

  @Query("UPDATE site_permissions SET decision = 'REVOKED', updatedAtMillis = :timestampMillis, revokedAtMillis = :timestampMillis WHERE profileId = :profileId AND origin = :origin AND permissionType = :permissionType")
  suspend fun revokeSitePermission(profileId: String, origin: String, permissionType: String, timestampMillis: Long)

  @Query("UPDATE site_permissions SET decision = 'REVOKED', updatedAtMillis = :timestampMillis, revokedAtMillis = :timestampMillis WHERE profileId = :profileId AND origin = :origin")
  suspend fun revokeAllPermissionsForOrigin(profileId: String, origin: String, timestampMillis: Long)

  @Query("DELETE FROM site_permissions WHERE profileId = :profileId")
  suspend fun deleteSitePermissionsForProfile(profileId: String)
}
