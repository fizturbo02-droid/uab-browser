package com.uab.storage.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "tab_groups",
  foreignKeys = [
    ForeignKey(
      entity = BrowserProfileEntity::class,
      parentColumns = ["id"],
      childColumns = ["profileId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [Index("profileId")],
)
data class TabGroupEntity(
  @PrimaryKey val id: String,
  val profileId: String,
  val name: String,
  val colorArgb: Long,
  val isCollapsed: Boolean = false,
  val orderIndex: Int = 0,
  val createdAtMillis: Long,
  val updatedAtMillis: Long,
)

@Entity(
  tableName = "recently_closed_tabs",
  foreignKeys = [
    ForeignKey(
      entity = BrowserProfileEntity::class,
      parentColumns = ["id"],
      childColumns = ["profileId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [
    Index("profileId"),
    Index("closedAtMillis"),
  ],
)
data class RecentlyClosedTabEntity(
  @PrimaryKey val id: String,
  val profileId: String,
  val originalTabId: String,
  val title: String,
  val sanitizedUrl: String,
  val userAgentMode: String,
  val groupId: String? = null,
  val groupName: String? = null,
  val groupColorArgb: Long? = null,
  val wasPinned: Boolean = false,
  val closedAtMillis: Long,
)

@Entity(
  tableName = "browser_session_states",
  foreignKeys = [
    ForeignKey(
      entity = BrowserProfileEntity::class,
      parentColumns = ["id"],
      childColumns = ["profileId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
)
data class BrowserSessionStateEntity(
  @PrimaryKey val profileId: String,
  val lastActiveTabId: String? = null,
  val hasPendingRestorePrompt: Boolean = false,
  val savedTabCount: Int = 0,
  val lastCleanShutdown: Boolean = false,
  val savedAtMillis: Long = 0L,
)
