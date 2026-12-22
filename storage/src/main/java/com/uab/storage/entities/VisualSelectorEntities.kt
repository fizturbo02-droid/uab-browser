package com.uab.storage.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "visual_selectors",
  indices = [
    Index(value = ["profileId"]),
    Index(value = ["targetDomain"]),
    Index(value = ["updatedAtMillis"]),
  ],
)
data class VisualSelectorEntity(
  @PrimaryKey val id: String,
  val name: String,
  val description: String = "",
  val profileId: String,
  val targetDomain: String = "",
  val pageUrlPattern: String = "",
  val expectedText: String,
  val matchMode: String = "CONTAINS_IGNORE_CASE",
  val minConfidence: Float = 0.72f,
  val boundingBoxJson: String = "{}",
  val normalizedRegionJson: String = "{}",
  val viewportMetadataJson: String = "{}",
  val anchorText: String? = null,
  val preferDomFirst: Boolean = true,
  val fallbackDomSelector: String? = null,
  val screenshotContentHash: String = "",
  val schemaVersion: Int = 1,
  val createdAtMillis: Long,
  val updatedAtMillis: Long,
)
