package com.uab.storage.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "script_definitions",
  indices = [
    Index(value = ["profileId"]),
    Index(value = ["updatedAtMillis"]),
  ],
)
data class ScriptDefinitionEntity(
  @PrimaryKey val id: String,
  val name: String,
  val description: String = "",
  val profileId: String,
  val sourceCode: String,
  val inputParametersJson: String = "[]",
  val outputMappingsJson: String = "[]",
  val schemaVersion: Int = 1,
  val revision: Int = 1,
  val isValid: Boolean = true,
  val sourceFingerprint: String = "",
  val createdAtMillis: Long,
  val updatedAtMillis: Long,
)

@Entity(
  tableName = "script_revisions",
  foreignKeys = [
    ForeignKey(
      entity = ScriptDefinitionEntity::class,
      parentColumns = ["id"],
      childColumns = ["scriptId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [
    Index(value = ["scriptId"]),
    Index(value = ["scriptId", "revisionNumber"]),
  ],
)
data class ScriptRevisionEntity(
  @PrimaryKey val id: String,
  val scriptId: String,
  val revisionNumber: Int,
  val sourceCode: String,
  val sourceFingerprint: String,
  val snapshotSummary: String = "",
  val createdAtMillis: Long,
)
