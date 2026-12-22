package com.uab.storage.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Profile-scoped browser download history entry (Milestone 12, Room schema v9).
 * Stores only sanitized URLs (no auth tokens/userinfo/sensitive query strings)
 * and user-selected SAF destination URI strings (never raw filesystem paths).
 */
@Entity(
  tableName = "browser_downloads",
  indices = [
    Index(value = ["profileId"]),
    Index(value = ["status"]),
    Index(value = ["createdAtMillis"]),
  ],
)
data class BrowserDownloadEntity(
  @PrimaryKey val id: String,
  val profileId: String,
  val tabId: String,
  val origin: String,
  val sanitizedUrl: String,
  val suggestedFilename: String,
  val resolvedFilename: String,
  val mimeType: String,
  val totalBytes: Long,
  val downloadedBytes: Long,
  val status: String,
  val destinationUri: String? = null,
  val isDangerousType: Boolean = false,
  val errorMessage: String? = null,
  val createdAtMillis: Long,
  val updatedAtMillis: Long,
  val completedAtMillis: Long? = null,
)

/**
 * Profile-scoped website permission audit / state record (Milestone 12, Room schema v9).
 * Tracks explicit per-origin decisions and revocations for Camera, Microphone, and Geolocation.
 * Never used to silently auto-grant permissions; every WebView request still prompts explicitly.
 */
@Entity(
  tableName = "site_permissions",
  indices = [
    Index(value = ["profileId"]),
    Index(value = ["origin"]),
    Index(value = ["profileId", "origin", "permissionType"], unique = true),
  ],
)
data class SitePermissionRecordEntity(
  @PrimaryKey val id: String,
  val profileId: String,
  val origin: String,
  val permissionType: String,
  val decision: String,
  val updatedAtMillis: Long,
  val revokedAtMillis: Long? = null,
)
