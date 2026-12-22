package com.uab.storage

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.uab.storage.dao.AutomationExecutionDao
import com.uab.storage.dao.BookmarkDao
import com.uab.storage.dao.BrowserFileDao
import com.uab.storage.dao.BrowserHistoryDao
import com.uab.storage.dao.BrowserProfileDao
import com.uab.storage.dao.BrowserTabDao
import com.uab.storage.dao.ExecutionDao
import com.uab.storage.dao.ExtractionDao
import com.uab.storage.dao.MediaVaultDao
import com.uab.storage.dao.RecordingDao
import com.uab.storage.dao.ScriptDao
import com.uab.storage.dao.TabSessionDao
import com.uab.storage.dao.VisualSelectorDao
import com.uab.storage.dao.WorkflowDao
import com.uab.storage.dao.WorkflowGraphDao
import com.uab.storage.entities.AutomationActionResultEntity
import com.uab.storage.entities.AutomationDiagnosticEventEntity
import com.uab.storage.entities.AutomationExecutionSessionEntity
import com.uab.storage.entities.BookmarkEntity
import com.uab.storage.entities.BrowserDownloadEntity
import com.uab.storage.entities.BrowserHistoryEntity
import com.uab.storage.entities.BrowserProfileEntity
import com.uab.storage.entities.BrowserSessionStateEntity
import com.uab.storage.entities.BrowserTabEntity
import com.uab.storage.entities.SitePermissionRecordEntity
import com.uab.storage.entities.ExecutionEntity
import com.uab.storage.entities.ExecutionLogEntity
import com.uab.storage.entities.ExtractionDefinitionEntity
import com.uab.storage.entities.ExtractionFieldEntity
import com.uab.storage.entities.ExtractionRecordEntity
import com.uab.storage.entities.ExtractionRunEntity
import com.uab.storage.entities.ExtractionVariableEntity
import com.uab.storage.entities.MediaVaultEntity
import com.uab.storage.entities.MediaVaultItemEntity
import com.uab.storage.entities.RecentlyClosedTabEntity
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.entities.ScriptDefinitionEntity
import com.uab.storage.entities.ScriptRevisionEntity
import com.uab.storage.entities.TabGroupEntity
import com.uab.storage.entities.VisualSelectorEntity
import com.uab.storage.entities.WorkflowEntity
import com.uab.storage.entities.WorkflowGraphConnectionEntity
import com.uab.storage.entities.WorkflowGraphDefinitionEntity
import com.uab.storage.entities.WorkflowGraphNodeEntity
import com.uab.storage.entities.WorkflowGraphRevisionEntity
import com.uab.storage.entities.WorkflowStepEntity
import com.uab.storage.entities.WorkflowVariableEntity

object UabDatabaseMigrations {
  val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
      // Recreate browser_profiles with Milestone 2 fields while preserving all existing v1 rows.
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `browser_profiles_new` (
          `id` TEXT NOT NULL,
          `profileName` TEXT NOT NULL,
          `profileKey` TEXT NOT NULL,
          `description` TEXT NOT NULL,
          `avatarColor` INTEGER NOT NULL,
          `avatarIcon` TEXT NOT NULL,
          `userAgentMode` TEXT NOT NULL,
          `isDefault` INTEGER NOT NULL,
          `isActive` INTEGER NOT NULL,
          `createdAt` INTEGER NOT NULL,
          `updatedAt` INTEGER NOT NULL,
          `lastUsedAt` INTEGER NOT NULL,
          `sessionStatus` TEXT NOT NULL,
          `compatibilityStatus` TEXT NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )

      val usedKeys = mutableSetOf<String>()
      var activeClaimed = false
      val cursor = db.query(
        """
        SELECT `id`, `name`, `webKitProfileName`, `userAgentMode`, `isDefault`, `isActive`, `createdAtMillis`
        FROM `browser_profiles`
        ORDER BY `isDefault` DESC, `isActive` DESC, `createdAtMillis` ASC, `id` ASC
        """.trimIndent()
      )
      cursor.use { c ->
        while (c.moveToNext()) {
          val id = c.getString(0)
          val name = c.getString(1)
          val rawKey = c.getString(2).trim()
          val userAgentMode = c.getString(3).ifBlank { "MOBILE" }
          val isDefault = c.getInt(4)
          val rawActive = c.getInt(5)
          val createdAt = c.getLong(6)

          val uniqueKey = resolveUniqueMigratedKey(rawKey, id, usedKeys)
          usedKeys.add(uniqueKey)

          val effectiveActive = if (rawActive == 1 && !activeClaimed) {
            activeClaimed = true
            1
          } else {
            0
          }
          val sessionStatus = if (effectiveActive == 1) "ACTIVE" else "IDLE"

          db.execSQL(
            """
            INSERT INTO `browser_profiles_new` (
              `id`, `profileName`, `profileKey`, `description`, `avatarColor`, `avatarIcon`,
              `userAgentMode`, `isDefault`, `isActive`, `createdAt`, `updatedAt`, `lastUsedAt`,
              `sessionStatus`, `compatibilityStatus`
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            arrayOf<Any>(
              id,
              name,
              uniqueKey,
              "",
              4278236376L,
              "PERSON",
              userAgentMode,
              isDefault,
              effectiveActive,
              createdAt,
              createdAt,
              createdAt,
              sessionStatus,
              "UNKNOWN",
            ),
          )
        }
      }

      db.execSQL("DROP TABLE `browser_profiles`")
      db.execSQL("ALTER TABLE `browser_profiles_new` RENAME TO `browser_profiles`")
      db.execSQL(
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_browser_profiles_profileKey` ON `browser_profiles` (`profileKey`)"
      )

      // Preserve existing tabs and add navigation metadata columns.
      db.execSQL("ALTER TABLE `browser_tabs` ADD COLUMN `canGoBack` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `browser_tabs` ADD COLUMN `canGoForward` INTEGER NOT NULL DEFAULT 0")
    }

    private fun resolveUniqueMigratedKey(
      rawKey: String,
      profileId: String,
      usedKeys: Set<String>,
    ): String {
      if (rawKey.isNotBlank() && rawKey !in usedKeys) {
        return rawKey
      }
      val sanitizedId = profileId.lowercase()
        .replace(Regex("[^a-z0-9_]"), "_")
        .trim('_')
        .take(20)
        .ifBlank { "profile" }
      var candidate = "uab_p_migrated_$sanitizedId"
      var suffix = 1
      while (candidate in usedKeys) {
        candidate = "uab_p_migrated_${sanitizedId}_$suffix"
        suffix++
      }
      return candidate
    }
  }

  val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `recording_sessions` (
          `id` TEXT NOT NULL,
          `name` TEXT NOT NULL,
          `description` TEXT NOT NULL,
          `profileId` TEXT NOT NULL,
          `sourceTabId` TEXT NOT NULL,
          `startUrl` TEXT NOT NULL,
          `startTimestampMillis` INTEGER NOT NULL,
          `endTimestampMillis` INTEGER,
          `status` TEXT NOT NULL,
          `actionCount` INTEGER NOT NULL,
          `createdAtMillis` INTEGER NOT NULL,
          `updatedAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_recording_sessions_profileId` ON `recording_sessions` (`profileId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_recording_sessions_updatedAtMillis` ON `recording_sessions` (`updatedAtMillis`)"
      )

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `recorded_actions` (
          `id` TEXT NOT NULL,
          `recordingId` TEXT NOT NULL,
          `sequenceNumber` INTEGER NOT NULL,
          `actionType` TEXT NOT NULL,
          `description` TEXT NOT NULL,
          `actionPayloadJson` TEXT NOT NULL,
          `targetMetadataJson` TEXT NOT NULL,
          `timestampMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`recordingId`) REFERENCES `recording_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_recorded_actions_recordingId` ON `recorded_actions` (`recordingId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_recorded_actions_recordingId_sequenceNumber` ON `recorded_actions` (`recordingId`, `sequenceNumber`)"
      )
    }
  }

  val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `automation_execution_sessions` (
          `id` TEXT NOT NULL,
          `recordingId` TEXT NOT NULL,
          `recordingName` TEXT NOT NULL,
          `profileId` TEXT NOT NULL,
          `tabId` TEXT NOT NULL,
          `startedAtMillis` INTEGER NOT NULL,
          `completedAtMillis` INTEGER,
          `finalStatus` TEXT NOT NULL,
          `totalActionCount` INTEGER NOT NULL,
          `successfulActionCount` INTEGER NOT NULL,
          `failedActionCount` INTEGER NOT NULL,
          `cancelledActionCount` INTEGER NOT NULL,
          `currentActionIndex` INTEGER NOT NULL,
          `failureSummary` TEXT,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_automation_execution_sessions_recordingId` ON `automation_execution_sessions` (`recordingId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_automation_execution_sessions_profileId` ON `automation_execution_sessions` (`profileId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_automation_execution_sessions_startedAtMillis` ON `automation_execution_sessions` (`startedAtMillis`)"
      )

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `automation_action_results` (
          `id` TEXT NOT NULL,
          `executionId` TEXT NOT NULL,
          `actionId` TEXT NOT NULL,
          `sequenceNumber` INTEGER NOT NULL,
          `actionType` TEXT NOT NULL,
          `actionDescription` TEXT NOT NULL,
          `status` TEXT NOT NULL,
          `startedAtMillis` INTEGER NOT NULL,
          `endedAtMillis` INTEGER,
          `durationMillis` INTEGER NOT NULL,
          `resolvedSelector` TEXT,
          `reidentificationOutcome` TEXT,
          `retryCount` INTEGER NOT NULL,
          `errorCategory` TEXT,
          `diagnosticMessage` TEXT NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`executionId`) REFERENCES `automation_execution_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_automation_action_results_executionId` ON `automation_action_results` (`executionId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_automation_action_results_executionId_sequenceNumber` ON `automation_action_results` (`executionId`, `sequenceNumber`)"
      )

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `automation_diagnostic_events` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `executionId` TEXT NOT NULL,
          `recordingId` TEXT NOT NULL,
          `profileId` TEXT NOT NULL,
          `tabId` TEXT NOT NULL,
          `actionId` TEXT,
          `sequenceNumber` INTEGER,
          `eventType` TEXT NOT NULL,
          `severity` TEXT NOT NULL,
          `pageUrl` TEXT NOT NULL,
          `message` TEXT NOT NULL,
          `timestampMillis` INTEGER NOT NULL,
          FOREIGN KEY(`executionId`) REFERENCES `automation_execution_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_automation_diagnostic_events_executionId` ON `automation_diagnostic_events` (`executionId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_automation_diagnostic_events_executionId_timestampMillis` ON `automation_diagnostic_events` (`executionId`, `timestampMillis`)"
      )
    }
  }

  val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `extraction_definitions` (
          `id` TEXT NOT NULL,
          `name` TEXT NOT NULL,
          `description` TEXT NOT NULL,
          `schemaVersion` INTEGER NOT NULL,
          `profileId` TEXT,
          `targetUrlPattern` TEXT NOT NULL,
          `targetDomain` TEXT NOT NULL,
          `isCollection` INTEGER NOT NULL,
          `collectionConfigJson` TEXT,
          `failurePolicy` TEXT NOT NULL,
          `outputVariableName` TEXT NOT NULL,
          `createdAtMillis` INTEGER NOT NULL,
          `updatedAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_extraction_definitions_profileId` ON `extraction_definitions` (`profileId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_extraction_definitions_updatedAtMillis` ON `extraction_definitions` (`updatedAtMillis`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_extraction_definitions_targetDomain` ON `extraction_definitions` (`targetDomain`)"
      )

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `extraction_fields` (
          `id` TEXT NOT NULL,
          `definitionId` TEXT NOT NULL,
          `orderIndex` INTEGER NOT NULL,
          `fieldName` TEXT NOT NULL,
          `label` TEXT NOT NULL,
          `dataType` TEXT NOT NULL,
          `extractionMethod` TEXT NOT NULL,
          `attributeOrPropertyName` TEXT,
          `targetSelectorJson` TEXT NOT NULL,
          `alternativeSelectorsJson` TEXT NOT NULL,
          `isRequired` INTEGER NOT NULL,
          `defaultValueJson` TEXT,
          `normalizationRulesJson` TEXT NOT NULL,
          `validationRulesJson` TEXT NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`definitionId`) REFERENCES `extraction_definitions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_extraction_fields_definitionId` ON `extraction_fields` (`definitionId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_extraction_fields_definitionId_orderIndex` ON `extraction_fields` (`definitionId`, `orderIndex`)"
      )

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `extraction_runs` (
          `id` TEXT NOT NULL,
          `executionId` TEXT,
          `definitionId` TEXT NOT NULL,
          `definitionName` TEXT NOT NULL,
          `profileId` TEXT NOT NULL,
          `tabId` TEXT NOT NULL,
          `sourcePageUrl` TEXT NOT NULL,
          `status` TEXT NOT NULL,
          `recordCount` INTEGER NOT NULL,
          `isPartialResult` INTEGER NOT NULL,
          `durationMillis` INTEGER NOT NULL,
          `extractedDataJson` TEXT NOT NULL,
          `fieldErrorsJson` TEXT NOT NULL,
          `warningsJson` TEXT NOT NULL,
          `createdAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`executionId`) REFERENCES `automation_execution_sessions`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_extraction_runs_definitionId` ON `extraction_runs` (`definitionId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_extraction_runs_executionId` ON `extraction_runs` (`executionId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_extraction_runs_profileId` ON `extraction_runs` (`profileId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_extraction_runs_createdAtMillis` ON `extraction_runs` (`createdAtMillis`)"
      )

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `extraction_records` (
          `id` TEXT NOT NULL,
          `runId` TEXT NOT NULL,
          `recordIndex` INTEGER NOT NULL,
          `recordJson` TEXT NOT NULL,
          `hasFieldErrors` INTEGER NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`runId`) REFERENCES `extraction_runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_extraction_records_runId` ON `extraction_records` (`runId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_extraction_records_runId_recordIndex` ON `extraction_records` (`runId`, `recordIndex`)"
      )

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `extraction_variables` (
          `id` TEXT NOT NULL,
          `executionId` TEXT,
          `profileId` TEXT,
          `name` TEXT NOT NULL,
          `dataType` TEXT NOT NULL,
          `valueJson` TEXT NOT NULL,
          `scope` TEXT NOT NULL,
          `source` TEXT NOT NULL,
          `description` TEXT NOT NULL,
          `createdAtMillis` INTEGER NOT NULL,
          `updatedAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`executionId`) REFERENCES `automation_execution_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_extraction_variables_executionId` ON `extraction_variables` (`executionId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_extraction_variables_scope` ON `extraction_variables` (`scope`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_extraction_variables_profileId` ON `extraction_variables` (`profileId`)"
      )
      db.execSQL(
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_extraction_variables_scope_executionId_name` ON `extraction_variables` (`scope`, `executionId`, `name`)"
      )
    }
  }

  val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `workflow_definitions` (
          `id` TEXT NOT NULL,
          `name` TEXT NOT NULL,
          `description` TEXT NOT NULL,
          `profileId` TEXT NOT NULL,
          `schemaVersion` INTEGER NOT NULL,
          `revision` INTEGER NOT NULL,
          `createdAtMillis` INTEGER NOT NULL,
          `updatedAtMillis` INTEGER NOT NULL,
          `startNodeId` TEXT,
          `endNodeIdsJson` TEXT NOT NULL,
          `lastCompiledFingerprint` TEXT,
          `lastCompiledRevision` INTEGER,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_workflow_definitions_profileId` ON `workflow_definitions` (`profileId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_workflow_definitions_updatedAtMillis` ON `workflow_definitions` (`updatedAtMillis`)"
      )

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `workflow_nodes` (
          `id` TEXT NOT NULL,
          `workflowId` TEXT NOT NULL,
          `nodeType` TEXT NOT NULL,
          `displayName` TEXT NOT NULL,
          `posX` REAL NOT NULL,
          `posY` REAL NOT NULL,
          `configSchemaVersion` INTEGER NOT NULL,
          `configJson` TEXT NOT NULL,
          `linkedRecordingId` TEXT,
          `linkedActionId` TEXT,
          `linkedExtractionDefinitionId` TEXT,
          `enabled` INTEGER NOT NULL,
          `notes` TEXT NOT NULL,
          `orderHint` INTEGER NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`workflowId`) REFERENCES `workflow_definitions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_workflow_nodes_workflowId` ON `workflow_nodes` (`workflowId`)"
      )

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `workflow_connections` (
          `id` TEXT NOT NULL,
          `workflowId` TEXT NOT NULL,
          `sourceNodeId` TEXT NOT NULL,
          `sourcePortId` TEXT NOT NULL,
          `destinationNodeId` TEXT NOT NULL,
          `destinationPortId` TEXT NOT NULL,
          `connectionType` TEXT NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`workflowId`) REFERENCES `workflow_definitions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_workflow_connections_workflowId` ON `workflow_connections` (`workflowId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_workflow_connections_sourceNodeId` ON `workflow_connections` (`sourceNodeId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_workflow_connections_destinationNodeId` ON `workflow_connections` (`destinationNodeId`)"
      )

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `workflow_revisions` (
          `id` TEXT NOT NULL,
          `workflowId` TEXT NOT NULL,
          `revisionNumber` INTEGER NOT NULL,
          `compiledFingerprint` TEXT,
          `snapshotSummary` TEXT NOT NULL,
          `createdAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`workflowId`) REFERENCES `workflow_definitions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_workflow_revisions_workflowId` ON `workflow_revisions` (`workflowId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_workflow_revisions_workflowId_revisionNumber` ON `workflow_revisions` (`workflowId`, `revisionNumber`)"
      )
    }
  }

  val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL("ALTER TABLE `workflow_nodes` ADD COLUMN `linkedScriptId` TEXT")

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `script_definitions` (
          `id` TEXT NOT NULL,
          `name` TEXT NOT NULL,
          `description` TEXT NOT NULL,
          `profileId` TEXT NOT NULL,
          `sourceCode` TEXT NOT NULL,
          `inputParametersJson` TEXT NOT NULL,
          `outputMappingsJson` TEXT NOT NULL,
          `schemaVersion` INTEGER NOT NULL,
          `revision` INTEGER NOT NULL,
          `isValid` INTEGER NOT NULL,
          `sourceFingerprint` TEXT NOT NULL,
          `createdAtMillis` INTEGER NOT NULL,
          `updatedAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_script_definitions_profileId` ON `script_definitions` (`profileId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_script_definitions_updatedAtMillis` ON `script_definitions` (`updatedAtMillis`)"
      )

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `script_revisions` (
          `id` TEXT NOT NULL,
          `scriptId` TEXT NOT NULL,
          `revisionNumber` INTEGER NOT NULL,
          `sourceCode` TEXT NOT NULL,
          `sourceFingerprint` TEXT NOT NULL,
          `snapshotSummary` TEXT NOT NULL,
          `createdAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`scriptId`) REFERENCES `script_definitions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_script_revisions_scriptId` ON `script_revisions` (`scriptId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_script_revisions_scriptId_revisionNumber` ON `script_revisions` (`scriptId`, `revisionNumber`)"
      )
    }
  }

  val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `visual_selectors` (
          `id` TEXT NOT NULL,
          `name` TEXT NOT NULL,
          `description` TEXT NOT NULL,
          `profileId` TEXT NOT NULL,
          `targetDomain` TEXT NOT NULL,
          `pageUrlPattern` TEXT NOT NULL,
          `expectedText` TEXT NOT NULL,
          `matchMode` TEXT NOT NULL,
          `minConfidence` REAL NOT NULL,
          `boundingBoxJson` TEXT NOT NULL,
          `normalizedRegionJson` TEXT NOT NULL,
          `viewportMetadataJson` TEXT NOT NULL,
          `anchorText` TEXT,
          `preferDomFirst` INTEGER NOT NULL,
          `fallbackDomSelector` TEXT,
          `screenshotContentHash` TEXT NOT NULL,
          `schemaVersion` INTEGER NOT NULL,
          `createdAtMillis` INTEGER NOT NULL,
          `updatedAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_visual_selectors_profileId` ON `visual_selectors` (`profileId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_visual_selectors_targetDomain` ON `visual_selectors` (`targetDomain`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_visual_selectors_updatedAtMillis` ON `visual_selectors` (`updatedAtMillis`)"
      )
    }
  }

  val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `browser_downloads` (
          `id` TEXT NOT NULL,
          `profileId` TEXT NOT NULL,
          `tabId` TEXT NOT NULL,
          `origin` TEXT NOT NULL,
          `sanitizedUrl` TEXT NOT NULL,
          `suggestedFilename` TEXT NOT NULL,
          `resolvedFilename` TEXT NOT NULL,
          `mimeType` TEXT NOT NULL,
          `totalBytes` INTEGER NOT NULL,
          `downloadedBytes` INTEGER NOT NULL,
          `status` TEXT NOT NULL,
          `destinationUri` TEXT,
          `isDangerousType` INTEGER NOT NULL,
          `errorMessage` TEXT,
          `createdAtMillis` INTEGER NOT NULL,
          `updatedAtMillis` INTEGER NOT NULL,
          `completedAtMillis` INTEGER,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_browser_downloads_profileId` ON `browser_downloads` (`profileId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_browser_downloads_status` ON `browser_downloads` (`status`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_browser_downloads_createdAtMillis` ON `browser_downloads` (`createdAtMillis`)"
      )

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `site_permissions` (
          `id` TEXT NOT NULL,
          `profileId` TEXT NOT NULL,
          `origin` TEXT NOT NULL,
          `permissionType` TEXT NOT NULL,
          `decision` TEXT NOT NULL,
          `updatedAtMillis` INTEGER NOT NULL,
          `revokedAtMillis` INTEGER,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_site_permissions_profileId` ON `site_permissions` (`profileId`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_site_permissions_origin` ON `site_permissions` (`origin`)"
      )
      db.execSQL(
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_site_permissions_profileId_origin_permissionType` ON `site_permissions` (`profileId`, `origin`, `permissionType`)"
      )
    }
  }

  val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL("ALTER TABLE `browser_tabs` ADD COLUMN `groupId` TEXT")
      db.execSQL("ALTER TABLE `browser_tabs` ADD COLUMN `isPinned` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `browser_tabs` ADD COLUMN `isSuspended` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `browser_tabs` ADD COLUMN `lastActivatedAtMillis` INTEGER NOT NULL DEFAULT 0")

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `tab_groups` (
          `id` TEXT NOT NULL,
          `profileId` TEXT NOT NULL,
          `name` TEXT NOT NULL,
          `colorArgb` INTEGER NOT NULL,
          `isCollapsed` INTEGER NOT NULL,
          `orderIndex` INTEGER NOT NULL,
          `createdAtMillis` INTEGER NOT NULL,
          `updatedAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`profileId`) REFERENCES `browser_profiles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_tab_groups_profileId` ON `tab_groups` (`profileId`)")

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `recently_closed_tabs` (
          `id` TEXT NOT NULL,
          `profileId` TEXT NOT NULL,
          `originalTabId` TEXT NOT NULL,
          `title` TEXT NOT NULL,
          `sanitizedUrl` TEXT NOT NULL,
          `userAgentMode` TEXT NOT NULL,
          `groupId` TEXT,
          `groupName` TEXT,
          `groupColorArgb` INTEGER,
          `wasPinned` INTEGER NOT NULL,
          `closedAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`profileId`) REFERENCES `browser_profiles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_recently_closed_tabs_profileId` ON `recently_closed_tabs` (`profileId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_recently_closed_tabs_closedAtMillis` ON `recently_closed_tabs` (`closedAtMillis`)")

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `browser_session_states` (
          `profileId` TEXT NOT NULL,
          `lastActiveTabId` TEXT,
          `hasPendingRestorePrompt` INTEGER NOT NULL,
          `savedTabCount` INTEGER NOT NULL,
          `lastCleanShutdown` INTEGER NOT NULL,
          `savedAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`profileId`),
          FOREIGN KEY(`profileId`) REFERENCES `browser_profiles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
    }
  }

  private fun ensureProfileGoogleAccountsTable(db: SupportSQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS `profile_google_accounts` (
        `profileId` TEXT NOT NULL,
        `accountEmail` TEXT NOT NULL,
        `displayName` TEXT,
        `avatarUrl` TEXT,
        `androidAccountStatus` TEXT NOT NULL,
        `websiteLoginStatus` TEXT NOT NULL,
        `websiteLoginOrigin` TEXT,
        `connectedAtMillis` INTEGER NOT NULL,
        `updatedAtMillis` INTEGER NOT NULL,
        `websiteLoginVerifiedAtMillis` INTEGER,
        `credentialExpiresAtMillis` INTEGER,
        `lastStatusReason` TEXT,
        PRIMARY KEY(`profileId`),
        FOREIGN KEY(`profileId`) REFERENCES `browser_profiles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
      )
      """.trimIndent()
    )
    db.execSQL(
      "CREATE INDEX IF NOT EXISTS `index_profile_google_accounts_accountEmail` ON `profile_google_accounts` (`accountEmail`)"
    )
  }

  private fun ensureProfileNumberColumnAndBackfill(db: SupportSQLiteDatabase) {
    var hasProfileNumber = false
    db.query("PRAGMA table_info(`browser_profiles`)").use { cursor ->
      val nameIndex = cursor.getColumnIndex("name")
      while (cursor.moveToNext()) {
        if (nameIndex >= 0 && cursor.getString(nameIndex).equals("profileNumber", ignoreCase = true)) {
          hasProfileNumber = true
          break
        }
      }
    }

    if (!hasProfileNumber) {
      db.execSQL("ALTER TABLE `browser_profiles` ADD COLUMN `profileNumber` INTEGER NOT NULL DEFAULT 1")
      val orderedIds = mutableListOf<String>()
      db.query(
        "SELECT `id` FROM `browser_profiles` ORDER BY `isDefault` DESC, `createdAt` ASC, `id` ASC"
      ).use { cursor ->
        while (cursor.moveToNext()) {
          orderedIds += cursor.getString(0)
        }
      }
      orderedIds.forEachIndexed { index, profileId ->
        db.execSQL(
          "UPDATE `browser_profiles` SET `profileNumber` = ? WHERE `id` = ?",
          arrayOf<Any>(index + 1, profileId),
        )
      }
    } else {
      // Repair any invalid (< 1) or duplicate profile numbers while preserving valid assignments.
      val rows = mutableListOf<Pair<String, Int>>()
      db.query(
        "SELECT `id`, `profileNumber` FROM `browser_profiles` ORDER BY `isDefault` DESC, `profileNumber` ASC, `createdAt` ASC, `id` ASC"
      ).use { cursor ->
        while (cursor.moveToNext()) {
          rows += cursor.getString(0) to cursor.getInt(1)
        }
      }
      val seenNumbers = mutableSetOf<Int>()
      val needsBackfill = rows.any { (_, num) -> num < 1 || !seenNumbers.add(num) }
      if (needsBackfill) {
        rows.forEachIndexed { index, (profileId, _) ->
          db.execSQL(
            "UPDATE `browser_profiles` SET `profileNumber` = ? WHERE `id` = ?",
            arrayOf<Any>(index + 1, profileId),
          )
        }
      }
    }
  }

  val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
      ensureProfileGoogleAccountsTable(db)
    }
  }

  val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
      // Idempotently ensure both schema additions exist so devices upgrading from either
      // earlier v11 schema (profile_google_accounts OR profileNumber) migrate cleanly to v12.
      ensureProfileGoogleAccountsTable(db)
      ensureProfileNumberColumnAndBackfill(db)
    }
  }

  val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL("DROP TABLE IF EXISTS `profile_google_accounts`")
    }
  }

  val MIGRATION_13_14 = object : Migration(13, 14) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `media_vaults` (
          `id` TEXT NOT NULL,
          `name` TEXT NOT NULL,
          `profileId` TEXT,
          `sourceType` TEXT NOT NULL,
          `treeUri` TEXT,
          `defaultDomainPattern` TEXT NOT NULL,
          `isDefault` INTEGER NOT NULL,
          `createdAtMillis` INTEGER NOT NULL,
          `updatedAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_vaults_profileId` ON `media_vaults` (`profileId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_vaults_isDefault` ON `media_vaults` (`isDefault`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_vaults_updatedAtMillis` ON `media_vaults` (`updatedAtMillis`)")

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `media_vault_items` (
          `id` TEXT NOT NULL,
          `vaultId` TEXT NOT NULL,
          `displayName` TEXT NOT NULL,
          `relativePath` TEXT NOT NULL,
          `mimeType` TEXT NOT NULL,
          `sizeBytes` INTEGER NOT NULL,
          `addedAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`vaultId`) REFERENCES `media_vaults`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_vault_items_vaultId` ON `media_vault_items` (`vaultId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_vault_items_addedAtMillis` ON `media_vault_items` (`addedAtMillis`)")
    }
  }

  // Explicit migration registry — future schema increments MUST append explicit Migration objects
  // here and NEVER enable destructive fallback.
  val ALL_MIGRATIONS: Array<Migration> = arrayOf(
    MIGRATION_1_2,
    MIGRATION_2_3,
    MIGRATION_3_4,
    MIGRATION_4_5,
    MIGRATION_5_6,
    MIGRATION_6_7,
    MIGRATION_7_8,
    MIGRATION_8_9,
    MIGRATION_9_10,
    MIGRATION_10_11,
    MIGRATION_11_12,
    MIGRATION_12_13,
    MIGRATION_13_14,
  )
}

@Database(
  entities = [
    BrowserProfileEntity::class,
    BrowserTabEntity::class,
    WorkflowEntity::class,
    WorkflowStepEntity::class,
    WorkflowVariableEntity::class,
    ExecutionEntity::class,
    ExecutionLogEntity::class,
    BookmarkEntity::class,
    BrowserHistoryEntity::class,
    RecordingSessionEntity::class,
    RecordedActionEntity::class,
    AutomationExecutionSessionEntity::class,
    AutomationActionResultEntity::class,
    AutomationDiagnosticEventEntity::class,
    ExtractionDefinitionEntity::class,
    ExtractionFieldEntity::class,
    ExtractionRunEntity::class,
    ExtractionRecordEntity::class,
    ExtractionVariableEntity::class,
    WorkflowGraphDefinitionEntity::class,
    WorkflowGraphNodeEntity::class,
    WorkflowGraphConnectionEntity::class,
    WorkflowGraphRevisionEntity::class,
    ScriptDefinitionEntity::class,
    ScriptRevisionEntity::class,
    VisualSelectorEntity::class,
    BrowserDownloadEntity::class,
    SitePermissionRecordEntity::class,
    TabGroupEntity::class,
    RecentlyClosedTabEntity::class,
    BrowserSessionStateEntity::class,
    MediaVaultEntity::class,
    MediaVaultItemEntity::class,
  ],
  version = 14,
  exportSchema = false,
)
abstract class UabDatabase : RoomDatabase() {
  abstract fun browserProfileDao(): BrowserProfileDao
  abstract fun browserTabDao(): BrowserTabDao
  abstract fun bookmarkDao(): BookmarkDao
  abstract fun browserHistoryDao(): BrowserHistoryDao
  abstract fun workflowDao(): WorkflowDao
  abstract fun executionDao(): ExecutionDao
  abstract fun recordingDao(): RecordingDao
  abstract fun automationExecutionDao(): AutomationExecutionDao
  abstract fun extractionDao(): ExtractionDao
  abstract fun workflowGraphDao(): WorkflowGraphDao
  abstract fun scriptDao(): ScriptDao
  abstract fun visualSelectorDao(): VisualSelectorDao
  abstract fun browserFileDao(): BrowserFileDao
  abstract fun tabSessionDao(): TabSessionDao
  abstract fun mediaVaultDao(): MediaVaultDao

  companion object {
    private const val DB_NAME = "uab_browser.db"

    @Volatile
    private var instance: UabDatabase? = null

    fun getInstance(context: Context): UabDatabase {
      return instance ?: synchronized(this) {
        instance ?: Room.databaseBuilder(
          context.applicationContext,
          UabDatabase::class.java,
          DB_NAME,
        )
          .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
          .build()
          .also { instance = it }
      }
    }
  }
}
