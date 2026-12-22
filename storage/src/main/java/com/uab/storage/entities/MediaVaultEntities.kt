package com.uab.storage.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

object VaultSourceType {
  const val APP_VAULT = "APP_VAULT"
  const val SAF_TREE = "SAF_TREE"
}

/**
 * Curated Upload Vault folder definition (Room schema v14).
 * Can be scoped to a specific browser profile (`profileId != null`) or shared across profiles (`profileId == null`).
 *
 * `sourceType`:
 * - [VaultSourceType.APP_VAULT]: private files stored inside `filesDir/uab_vaults/<vaultId>/`,
 *   served to WebView strictly through a non-exported `FileProvider`.
 * - [VaultSourceType.SAF_TREE]: user-selected Storage Access Framework directory URI.
 */
@Entity(
  tableName = "media_vaults",
  indices = [
    Index(value = ["profileId"]),
    Index(value = ["isDefault"]),
    Index(value = ["updatedAtMillis"]),
  ],
)
data class MediaVaultEntity(
  @PrimaryKey val id: String,
  val name: String,
  val profileId: String? = null,
  val sourceType: String = VaultSourceType.APP_VAULT,
  val treeUri: String? = null,
  val defaultDomainPattern: String = "",
  val isDefault: Boolean = false,
  val createdAtMillis: Long,
  val updatedAtMillis: Long,
)

/**
 * File entry stored inside an [MediaVaultEntity] (Room schema v14).
 * `vaultId` cascades on vault deletion — always use `@Upsert` on `media_vaults` (never
 * `OnConflictStrategy.REPLACE`) so updating a vault row never wipes its items.
 */
@Entity(
  tableName = "media_vault_items",
  foreignKeys = [
    ForeignKey(
      entity = MediaVaultEntity::class,
      parentColumns = ["id"],
      childColumns = ["vaultId"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
  indices = [
    Index(value = ["vaultId"]),
    Index(value = ["addedAtMillis"]),
  ],
)
data class MediaVaultItemEntity(
  @PrimaryKey val id: String,
  val vaultId: String,
  val displayName: String,
  val relativePath: String,
  val mimeType: String,
  val sizeBytes: Long,
  val addedAtMillis: Long,
)
