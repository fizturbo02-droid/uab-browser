package com.uab.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.uab.storage.entities.AutomationActionResultEntity
import com.uab.storage.entities.AutomationDiagnosticEventEntity
import com.uab.storage.entities.AutomationExecutionSessionEntity
import com.uab.storage.entities.ExtractionDefinitionEntity
import com.uab.storage.entities.ExtractionFieldEntity
import com.uab.storage.entities.ExtractionRecordEntity
import com.uab.storage.entities.ExtractionRunEntity
import com.uab.storage.entities.ExtractionVariableEntity
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.repository.RoomAutomationExecutionPersistenceRepository
import com.uab.storage.repository.RoomBrowserPersistenceRepository
import com.uab.storage.repository.RoomExtractionPersistenceRepository
import com.uab.storage.repository.RoomProfilePersistenceRepository
import com.uab.storage.repository.RoomRecordingPersistenceRepository
import com.uab.storage.repository.RoomWorkflowPersistenceRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UabDatabaseMigrationTest {

  @Test
  fun `migration 1 to 2 preserves active profile default profile tabs bookmarks and history with exact field values`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_test_${System.currentTimeMillis()}.db"
      createV1Database(context, dbName) { db ->
        // Default profile was NOT active when user upgraded; Work profile was active.
        db.execSQL(
          "INSERT INTO browser_profiles VALUES ('default_profile', 'Default', 'Default', 'MOBILE', 1, 0, 1700000000)"
        )
        db.execSQL(
          "INSERT INTO browser_profiles VALUES ('work_profile', 'Work Session', 'uab_p_work', 'DESKTOP', 0, 1, 1700000500)"
        )
        db.execSQL(
          "INSERT INTO browser_tabs VALUES ('tab_1', 'default_profile', 'Example', 'https://example.com', 1, 0, 'MOBILE', 1700000100)"
        )
        db.execSQL(
          "INSERT INTO browser_tabs VALUES ('tab_2', 'work_profile', 'MDN Docs', 'https://developer.mozilla.org', 1, 0, 'DESKTOP', 1700000600)"
        )
        db.execSQL(
          "INSERT INTO bookmarks VALUES ('bm_1', 'default_profile', 'Example', 'https://example.com', 1700000200)"
        )
        db.execSQL(
          "INSERT INTO bookmarks VALUES ('bm_2', 'work_profile', 'MDN', 'https://developer.mozilla.org', 1700000700)"
        )
        db.execSQL(
          "INSERT INTO browser_history (id, profileId, title, url, visitedAtMillis) VALUES (10, 'default_profile', 'Example', 'https://example.com', 1700000300)"
        )
        db.execSQL(
          "INSERT INTO browser_history (id, profileId, title, url, visitedAtMillis) VALUES (11, 'work_profile', 'MDN', 'https://developer.mozilla.org', 1700000800)"
        )
      }

      val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        val defaultProfile = migratedDb.browserProfileDao().getProfileById("default_profile")
        assertNotNull(defaultProfile)
        assertEquals("Default", defaultProfile!!.profileName)
        assertEquals("Default", defaultProfile.profileKey)
        assertEquals("", defaultProfile.description)
        assertEquals(0xFF00B4D8L, defaultProfile.avatarColor)
        assertEquals("PERSON", defaultProfile.avatarIcon)
        assertEquals("MOBILE", defaultProfile.userAgentMode)
        assertTrue(defaultProfile.isDefault)
        assertFalse(defaultProfile.isActive)
        assertEquals(1700000000L, defaultProfile.createdAt)
        assertEquals(1700000000L, defaultProfile.updatedAt)
        assertEquals(1700000000L, defaultProfile.lastUsedAt)
        assertEquals("IDLE", defaultProfile.sessionStatus)
        assertEquals("UNKNOWN", defaultProfile.compatibilityStatus)

        val workProfile = migratedDb.browserProfileDao().getProfileById("work_profile")
        assertNotNull(workProfile)
        assertEquals("Work Session", workProfile!!.profileName)
        assertEquals("uab_p_work", workProfile.profileKey)
        assertEquals("DESKTOP", workProfile.userAgentMode)
        assertFalse(workProfile.isDefault)
        assertTrue(workProfile.isActive)
        assertEquals(1700000500L, workProfile.createdAt)
        assertEquals(1700000500L, workProfile.updatedAt)
        assertEquals(1700000500L, workProfile.lastUsedAt)
        assertEquals("ACTIVE", workProfile.sessionStatus)
        assertEquals("UNKNOWN", workProfile.compatibilityStatus)

        val active = migratedDb.browserProfileDao().getActiveProfile()
        assertEquals("work_profile", active?.id)

        val defaultTabs = migratedDb.browserTabDao().getTabsForProfile("default_profile")
        assertEquals(1, defaultTabs.size)
        assertEquals("tab_1", defaultTabs.first().id)
        assertEquals("default_profile", defaultTabs.first().profileId)
        assertEquals("Example", defaultTabs.first().title)
        assertEquals("https://example.com", defaultTabs.first().url)
        assertTrue(defaultTabs.first().isActive)
        assertEquals(0, defaultTabs.first().orderIndex)
        assertEquals("MOBILE", defaultTabs.first().userAgentMode)
        assertEquals(1700000100L, defaultTabs.first().updatedAtMillis)
        assertFalse(defaultTabs.first().canGoBack)
        assertFalse(defaultTabs.first().canGoForward)

        val workTabs = migratedDb.browserTabDao().getTabsForProfile("work_profile")
        assertEquals(1, workTabs.size)
        assertEquals("tab_2", workTabs.first().id)
        assertEquals("MDN Docs", workTabs.first().title)
        assertEquals("https://developer.mozilla.org", workTabs.first().url)
        assertEquals("DESKTOP", workTabs.first().userAgentMode)
        assertEquals(1700000600L, workTabs.first().updatedAtMillis)

        val defaultBookmarks = migratedDb.bookmarkDao().observeBookmarks("default_profile").first()
        assertEquals(1, defaultBookmarks.size)
        assertEquals("bm_1", defaultBookmarks.first().id)
        assertEquals("https://example.com", defaultBookmarks.first().url)
        assertEquals(1700000200L, defaultBookmarks.first().createdAtMillis)

        val workBookmarks = migratedDb.bookmarkDao().observeBookmarks("work_profile").first()
        assertEquals(1, workBookmarks.size)
        assertEquals("bm_2", workBookmarks.first().id)
        assertEquals("MDN", workBookmarks.first().title)

        val defaultHistory = migratedDb.browserHistoryDao().observeHistory("default_profile").first()
        assertEquals(1, defaultHistory.size)
        assertEquals(10L, defaultHistory.first().id)
        assertEquals("https://example.com", defaultHistory.first().url)
        assertEquals(1700000300L, defaultHistory.first().visitedAtMillis)

        val workHistory = migratedDb.browserHistoryDao().observeHistory("work_profile").first()
        assertEquals(1, workHistory.size)
        assertEquals(11L, workHistory.first().id)
        assertEquals("https://developer.mozilla.org", workHistory.first().url)
        assertEquals(1700000800L, workHistory.first().visitedAtMillis)

        // Ensure repository initialization preserves the migrated active profile and does not recreate defaults.
        val profileRepo = RoomProfilePersistenceRepository(migratedDb)
        val ensuredActive = profileRepo.ensureDefaultProfile("ISOLATED_SUPPORTED")
        assertEquals("work_profile", ensuredActive.id)
        assertEquals(2, profileRepo.getAllProfiles().size)
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  @Test
  fun `migration 1 to 2 repairs duplicate or blank profileKeys preserves custom default ID and disables destructive fallback`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_edge_${System.currentTimeMillis()}.db"
      createV1Database(context, dbName) { db ->
        // Custom default ID + duplicate/blank webKitProfileName + duplicate isActive=1 flags
        db.execSQL(
          "INSERT INTO browser_profiles VALUES ('custom_default_id', 'Default', 'Default', 'MOBILE', 1, 1, 1700000000)"
        )
        db.execSQL(
          "INSERT INTO browser_profiles VALUES ('dup_profile', 'Duplicate Key', 'Default', 'MOBILE', 0, 1, 1700000100)"
        )
        db.execSQL(
          "INSERT INTO browser_profiles VALUES ('blank_profile', 'Blank Key', '   ', 'MOBILE', 0, 0, 1700000200)"
        )
        db.execSQL(
          "INSERT INTO browser_tabs VALUES ('tab_c', 'custom_default_id', 'Home', 'about:home', 1, 0, 'MOBILE', 1700000300)"
        )
      }

      // Opening v1 DB without migrations must throw (destructive migration is disabled).
      var failedWithoutMigration = false
      val noMigDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .allowMainThreadQueries()
        .build()
      try {
        noMigDb.browserProfileDao().getAllProfiles()
      } catch (_: IllegalStateException) {
        failedWithoutMigration = true
      } finally {
        noMigDb.close()
      }
      assertTrue("Expected Room to fail rather than destructively drop v1 data", failedWithoutMigration)

      val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        val profiles = migratedDb.browserProfileDao().getAllProfiles()
        assertEquals(3, profiles.size)
        val keys = profiles.map { it.profileKey }.toSet()
        assertEquals(3, keys.size)

        val def = migratedDb.browserProfileDao().getProfileById("custom_default_id")!!
        assertEquals("Default", def.profileKey)
        assertTrue(def.isDefault)
        assertTrue(def.isActive)
        assertEquals("ACTIVE", def.sessionStatus)

        val dup = migratedDb.browserProfileDao().getProfileById("dup_profile")!!
        assertNotEquals("Default", dup.profileKey)
        assertTrue(dup.profileKey.startsWith("uab_p_migrated_"))
        assertFalse(dup.isActive)
        assertEquals("IDLE", dup.sessionStatus)

        val blank = migratedDb.browserProfileDao().getProfileById("blank_profile")!!
        assertTrue(blank.profileKey.startsWith("uab_p_migrated_"))
        assertFalse(blank.isActive)
        assertEquals("IDLE", blank.sessionStatus)

        // Ensure both repositories reuse migrated custom default ID without UNIQUE collision.
        val profileRepo = RoomProfilePersistenceRepository(migratedDb)
        val ensured = profileRepo.ensureDefaultProfile("ISOLATED_SUPPORTED")
        assertEquals("custom_default_id", ensured.id)
        assertEquals(3, profileRepo.getAllProfiles().size)

        val browserRepo = RoomBrowserPersistenceRepository(migratedDb)
        assertEquals("custom_default_id", browserRepo.ensureDefaultProfile().id)
        assertEquals(1, browserRepo.getTabs("custom_default_id").size)
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  @Test
  fun `migration 2 to 3 preserves v2 profiles and tabs and supports recording drafts transactional reorder and cascade delete`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_v2_v3_${System.currentTimeMillis()}.db"
      createV2Database(context, dbName) { db ->
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'default_profile', 'Default', 'Default', 'Primary', 4278236376, 'PERSON',
            'MOBILE', 1, 1, 1700000000, 1700000000, 1700000000, 'ACTIVE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO browser_tabs VALUES (
            'tab_v2', 'default_profile', 'Shop', 'https://shop.example.com', 1, 0, 'MOBILE', 1700000100, 1, 0
          )
          """.trimIndent()
        )
      }

      val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        // Verify existing v2 data survived untouched.
        val profile = migratedDb.browserProfileDao().getProfileById("default_profile")
        assertNotNull(profile)
        assertEquals("ISOLATED_SUPPORTED", profile!!.compatibilityStatus)
        val tabs = migratedDb.browserTabDao().getTabsForProfile("default_profile")
        assertEquals(1, tabs.size)
        assertTrue(tabs.first().canGoBack)

        // Verify v3 recording_sessions & recorded_actions persistence, reindexing, and cascade deletion.
        val recordingRepo = RoomRecordingPersistenceRepository(migratedDb)
        val session = RecordingSessionEntity(
          id = "rec_01",
          name = "Checkout Draft",
          description = "Recorded clicks",
          profileId = "default_profile",
          sourceTabId = "tab_v2",
          startUrl = "https://shop.example.com",
          startTimestampMillis = 1700001000L,
          endTimestampMillis = 1700002000L,
          status = "COMPLETED",
          actionCount = 2,
          createdAtMillis = 1700001000L,
          updatedAtMillis = 1700002000L,
        )
        val actions = listOf(
          RecordedActionEntity(
            id = "act_1",
            recordingId = "rec_01",
            sequenceNumber = 1,
            actionType = "CLICK",
            description = "Click Cart",
            actionPayloadJson = """{"schemaVersion":1,"pageUrl":"https://shop.example.com"}""",
            targetMetadataJson = """{"schemaVersion":1,"tagName":"button"}""",
            timestampMillis = 1700001100L,
          ),
          RecordedActionEntity(
            id = "act_2",
            recordingId = "rec_01",
            sequenceNumber = 2,
            actionType = "FORM_SUBMIT",
            description = "Submit Order",
            actionPayloadJson = """{"schemaVersion":1,"pageUrl":"https://shop.example.com/cart"}""",
            targetMetadataJson = """{"schemaVersion":1,"tagName":"form"}""",
            timestampMillis = 1700001500L,
          ),
        )
        recordingRepo.saveSessionWithActions(session, actions)

        val loadedSession = recordingRepo.getSession("rec_01")
        assertNotNull(loadedSession)
        assertEquals("Checkout Draft", loadedSession!!.name)
        assertEquals(2, loadedSession.actionCount)

        val loadedActions = recordingRepo.getActions("rec_01")
        assertEquals(listOf("act_1", "act_2"), loadedActions.map { it.id })
        assertEquals(listOf(1, 2), loadedActions.map { it.sequenceNumber })

        // Reorder actions transactionally
        recordingRepo.replaceActions("rec_01", listOf(actions[1], actions[0]), updatedAtMillis = 1700003000L)
        val reordered = recordingRepo.getActions("rec_01")
        assertEquals(listOf("act_2", "act_1"), reordered.map { it.id })
        assertEquals(listOf(1, 2), reordered.map { it.sequenceNumber })

        // Deleting parent session cascades to child recorded_actions
        recordingRepo.deleteSession("rec_01")
        assertEquals(null, recordingRepo.getSession("rec_01"))
        assertTrue(recordingRepo.getActions("rec_01").isEmpty())
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  @Test
  fun `migration 3 to 4 preserves v3 recordings and supports execution sessions action results bounded diagnostics and cascade delete`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_v3_v4_${System.currentTimeMillis()}.db"
      createV3Database(context, dbName) { db ->
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'default_profile', 'Default', 'Default', 'Primary', 4278236376, 'PERSON',
            'MOBILE', 1, 1, 1700000000, 1700000000, 1700000000, 'ACTIVE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO browser_tabs VALUES (
            'tab_v3', 'default_profile', 'Portal', 'https://portal.example.com', 1, 0, 'MOBILE', 1700000100, 0, 0
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO recording_sessions VALUES (
            'rec_v3', 'Saved Draft', 'Milestone 4 Draft', 'default_profile', 'tab_v3',
            'https://portal.example.com', 1700001000, 1700002000, 'COMPLETED', 1, 1700001000, 1700002000
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO recorded_actions VALUES (
            'act_v3_1', 'rec_v3', 1, 'CLICK', 'Click Continue',
            '{"schemaVersion":1,"pageUrl":"https://portal.example.com"}',
            '{"schemaVersion":1,"tagName":"button"}', 1700001500
          )
          """.trimIndent()
        )
      }

      val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        // Verify v3 profiles, tabs, and recordings survived untouched
        val recordingRepo = RoomRecordingPersistenceRepository(migratedDb)
        val preservedDraft = recordingRepo.getSession("rec_v3")
        assertNotNull(preservedDraft)
        assertEquals("Saved Draft", preservedDraft!!.name)
        assertEquals(1, recordingRepo.getActions("rec_v3").size)

        // Verify v4 execution sessions, action results, and bounded diagnostics
        val execRepo = RoomAutomationExecutionPersistenceRepository(migratedDb)
        val session = AutomationExecutionSessionEntity(
          id = "exec_01",
          recordingId = "rec_v3",
          recordingName = "Saved Draft",
          profileId = "default_profile",
          tabId = "tab_v3",
          startedAtMillis = 1700010000L,
          completedAtMillis = 1700010500L,
          finalStatus = "COMPLETED",
          totalActionCount = 2,
          successfulActionCount = 2,
          failedActionCount = 0,
          cancelledActionCount = 0,
          currentActionIndex = 2,
          failureSummary = null,
        )
        val results = listOf(
          AutomationActionResultEntity(
            id = "res_1",
            executionId = "exec_01",
            actionId = "act_v3_1",
            sequenceNumber = 1,
            actionType = "CLICK",
            actionDescription = "Click Continue",
            status = "SUCCEEDED",
            startedAtMillis = 1700010050L,
            endedAtMillis = 1700010200L,
            durationMillis = 150L,
            resolvedSelector = "#continue-btn",
            reidentificationOutcome = "EXACT_MATCH",
            retryCount = 0,
            errorCategory = null,
            diagnosticMessage = "Clicked cleanly.",
          ),
          AutomationActionResultEntity(
            id = "res_2",
            executionId = "exec_01",
            actionId = "act_v3_2",
            sequenceNumber = 2,
            actionType = "SCROLL",
            actionDescription = "Scroll down",
            status = "SUCCEEDED",
            startedAtMillis = 1700010250L,
            endedAtMillis = 1700010400L,
            durationMillis = 150L,
            resolvedSelector = null,
            reidentificationOutcome = null,
            retryCount = 0,
            errorCategory = null,
            diagnosticMessage = "Scrolled cleanly.",
          ),
        )
        execRepo.upsertExecutionWithResults(session, results)

        val loaded = execRepo.getExecution("exec_01")
        assertNotNull(loaded)
        assertEquals("COMPLETED", loaded!!.finalStatus)
        assertEquals(2, execRepo.getActionResults("exec_01").size)

        // Verify bounded diagnostic event storage trims beyond 400 events per execution
        for (i in 1..405) {
          execRepo.appendDiagnosticEvent(
            event = AutomationDiagnosticEventEntity(
              executionId = "exec_01",
              recordingId = "rec_v3",
              profileId = "default_profile",
              tabId = "tab_v3",
              actionId = "act_v3_1",
              sequenceNumber = 1,
              eventType = "ACTION_STARTED",
              severity = "INFO",
              pageUrl = "https://portal.example.com",
              message = "Diagnostic entry #$i",
              timestampMillis = 1700010000L + i,
            ),
          )
        }
        val storedEvents = execRepo.getDiagnosticEvents("exec_01", limit = 500)
        assertEquals(400, storedEvents.size)
        assertEquals("Diagnostic entry #405", storedEvents.last().message)

        // Verify cascade delete removes child action results and diagnostic events
        execRepo.deleteExecution("exec_01")
        assertEquals(null, execRepo.getExecution("exec_01"))
        assertTrue(execRepo.getActionResults("exec_01").isEmpty())
        assertTrue(execRepo.getDiagnosticEvents("exec_01", limit = 100).isEmpty())
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  @Test
  fun `migration 4 to 5 preserves v4 execution sessions disables destructive fallback and supports extraction tables and cascades`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_v4_v5_${System.currentTimeMillis()}.db"
      createV4Database(context, dbName) { db ->
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'default_profile', 'Default', 'Default', 'Primary', 4278236376, 'PERSON',
            'MOBILE', 1, 1, 1700000000, 1700000000, 1700000000, 'ACTIVE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO recording_sessions VALUES (
            'rec_v4', 'Saved Draft', 'Milestone 5 Draft', 'default_profile', 'tab_v4',
            'https://shop.example.com', 1700001000, 1700002000, 'COMPLETED', 1, 1700001000, 1700002000
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO automation_execution_sessions VALUES (
            'exec_v4', 'rec_v4', 'Saved Draft', 'default_profile', 'tab_v4',
            1700010000, 1700010500, 'COMPLETED', 1, 1, 0, 0, 1, NULL
          )
          """.trimIndent()
        )
      }

      // Opening v4 DB without migrations must fail rather than destructively drop tables.
      var failedWithoutMigration = false
      val noMigDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .allowMainThreadQueries()
        .build()
      try {
        noMigDb.extractionDao().getDefinitionById("any")
      } catch (_: IllegalStateException) {
        failedWithoutMigration = true
      } finally {
        noMigDb.close()
      }
      assertTrue("Expected Room to fail rather than destructively drop v4 data", failedWithoutMigration)

      val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        // Verify v4 data survived untouched
        val execRepo = RoomAutomationExecutionPersistenceRepository(migratedDb)
        val preservedExec = execRepo.getExecution("exec_v4")
        assertNotNull(preservedExec)
        assertEquals("Saved Draft", preservedExec!!.recordingName)

        // Verify v5 Extraction CRUD
        val extractionRepo = RoomExtractionPersistenceRepository(migratedDb)
        val def = ExtractionDefinitionEntity(
          id = "def_01",
          name = "Product Schema",
          description = "Extract catalog item",
          schemaVersion = 1,
          profileId = "default_profile",
          targetUrlPattern = "https://shop.example.com/*",
          targetDomain = "shop.example.com",
          isCollection = false,
          collectionConfigJson = null,
          failurePolicy = "FAIL_EXECUTION",
          outputVariableName = "product",
          createdAtMillis = 1700020000L,
          updatedAtMillis = 1700020000L,
        )
        val fields = listOf(
          ExtractionFieldEntity(
            id = "fld_01",
            definitionId = "def_01",
            orderIndex = 0,
            fieldName = "title",
            label = "Title",
            dataType = "STRING",
            extractionMethod = "TEXT_CONTENT",
            attributeOrPropertyName = null,
            targetSelectorJson = """{"type":"CSS","value":"h1.title"}""",
            alternativeSelectorsJson = "[]",
            isRequired = true,
            defaultValueJson = null,
            normalizationRulesJson = "{}",
            validationRulesJson = "{}",
          )
        )
        extractionRepo.saveDefinitionWithFields(def, fields)
        assertNotNull(extractionRepo.getDefinition("def_01"))
        assertEquals(1, extractionRepo.getFields("def_01").size)

        val run = ExtractionRunEntity(
          id = "run_01",
          executionId = "exec_v4",
          definitionId = "def_01",
          definitionName = "Product Schema",
          profileId = "default_profile",
          tabId = "tab_v4",
          sourcePageUrl = "https://shop.example.com/item",
          status = "COMPLETED",
          recordCount = 1,
          isPartialResult = false,
          durationMillis = 45L,
          extractedDataJson = """{"title":"Laptop"}""",
          fieldErrorsJson = "[]",
          warningsJson = "[]",
          createdAtMillis = 1700021000L,
        )
        val records = listOf(
          ExtractionRecordEntity(
            id = "rec_row_0",
            runId = "run_01",
            recordIndex = 0,
            recordJson = """{"title":"Laptop"}""",
            hasFieldErrors = false,
          )
        )
        extractionRepo.saveRunWithRecords(run, records)
        assertEquals(1, extractionRepo.getRecordsForRun("run_01").size)

        // Store both execution-scoped variable and persistent user-defined variable
        extractionRepo.upsertVariable(
          ExtractionVariableEntity(
            id = "var_exec_1",
            executionId = "exec_v4",
            profileId = "default_profile",
            name = "product",
            dataType = "OBJECT",
            valueJson = """{"title":"Laptop"}""",
            scope = "EXTRACTION_RESULT",
            source = "extraction",
            description = "Temp",
            createdAtMillis = 1700021000L,
            updatedAtMillis = 1700021000L,
          )
        )
        extractionRepo.upsertVariable(
          ExtractionVariableEntity(
            id = "var_user_1",
            executionId = null,
            profileId = "default_profile",
            name = "default_coupon",
            dataType = "STRING",
            valueJson = "\"SAVE10\"",
            scope = "USER_DEFINED",
            source = "user",
            description = "Persistent coupon",
            createdAtMillis = 1700021000L,
            updatedAtMillis = 1700021000L,
          )
        )
        assertEquals(1, extractionRepo.getExecutionVariables("exec_v4").size)
        assertEquals(1, extractionRepo.getUserDefinedVariables("default_profile").size)

        // Deleting execution session cascades execution-scoped variable delete and sets run.executionId = NULL,
        // while keeping USER_DEFINED variables and persisted ExtractionRunEntity intact.
        execRepo.deleteExecution("exec_v4")
        assertTrue(extractionRepo.getExecutionVariables("exec_v4").isEmpty())
        val survivingRun = extractionRepo.getRun("run_01")
        assertNotNull(survivingRun)
        assertEquals(null, survivingRun!!.executionId)
        assertNotNull(extractionRepo.getUserDefinedVariableByName("default_coupon", "default_profile"))

        // Cascade delete run -> records, definition -> fields
        extractionRepo.deleteRun("run_01")
        assertTrue(extractionRepo.getRecordsForRun("run_01").isEmpty())
        extractionRepo.deleteDefinition("def_01")
        assertTrue(extractionRepo.getFields("def_01").isEmpty())
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  @Test
  fun `room v5 stores and reloads conditional recording steps and skipped execution results cleanly`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "m7_cond_v5_${System.currentTimeMillis()}.db"
      val db = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        val recordingRepo = RoomRecordingPersistenceRepository(db)
        val execRepo = RoomAutomationExecutionPersistenceRepository(db)

        val session = RecordingSessionEntity(
          id = "rec_m7_db",
          name = "Conditional Flow",
          description = "Branching",
          profileId = "default_profile",
          sourceTabId = "tab_1",
          startUrl = "https://shop.example.com",
          startTimestampMillis = 1000L,
          endTimestampMillis = 2000L,
          status = "COMPLETED",
          actionCount = 4,
          createdAtMillis = 1000L,
          updatedAtMillis = 2000L,
        )
        val actions = listOf(
          RecordedActionEntity(
            id = "a_if",
            recordingId = "rec_m7_db",
            sequenceNumber = 1,
            actionType = "IF",
            description = "IF price < 100",
            actionPayloadJson = """{"schemaVersion":1,"pageUrl":"https://shop.example.com","conditionBlockId":"blk1","conditionSummary":"price < 100","conditionErrorPolicy":"FAIL_EXECUTION"}""",
            targetMetadataJson = """{"schemaVersion":1,"tagName":"condition"}""",
            timestampMillis = 1001L,
          ),
          RecordedActionEntity(
            id = "a_click",
            recordingId = "rec_m7_db",
            sequenceNumber = 2,
            actionType = "CLICK",
            description = "Click Deal",
            actionPayloadJson = """{"schemaVersion":1,"pageUrl":"https://shop.example.com"}""",
            targetMetadataJson = """{"schemaVersion":1,"tagName":"button"}""",
            timestampMillis = 1002L,
          ),
          RecordedActionEntity(
            id = "a_else",
            recordingId = "rec_m7_db",
            sequenceNumber = 3,
            actionType = "ELSE",
            description = "ELSE",
            actionPayloadJson = """{"schemaVersion":1,"pageUrl":"https://shop.example.com","conditionBlockId":"blk1"}""",
            targetMetadataJson = """{"schemaVersion":1,"tagName":"condition"}""",
            timestampMillis = 1003L,
          ),
          RecordedActionEntity(
            id = "a_endif",
            recordingId = "rec_m7_db",
            sequenceNumber = 4,
            actionType = "END_IF",
            description = "END IF",
            actionPayloadJson = """{"schemaVersion":1,"pageUrl":"https://shop.example.com","conditionBlockId":"blk1"}""",
            targetMetadataJson = """{"schemaVersion":1,"tagName":"condition"}""",
            timestampMillis = 1004L,
          ),
        )
        recordingRepo.saveSessionWithActions(session, actions)
        val loadedActions = recordingRepo.getActions("rec_m7_db")
        assertEquals(listOf("IF", "CLICK", "ELSE", "END_IF"), loadedActions.map { it.actionType })

        execRepo.upsertExecutionWithResults(
          session = AutomationExecutionSessionEntity(
            id = "exec_m7_1",
            recordingId = "rec_m7_db",
            recordingName = "Conditional Flow",
            profileId = "default_profile",
            tabId = "tab_1",
            startedAtMillis = 5000L,
            completedAtMillis = 5500L,
            finalStatus = "COMPLETED",
            totalActionCount = 4,
            successfulActionCount = 3,
            failedActionCount = 0,
            cancelledActionCount = 0,
            currentActionIndex = 4,
          ),
          results = listOf(
            AutomationActionResultEntity(
              id = "r_click",
              executionId = "exec_m7_1",
              actionId = "a_click",
              sequenceNumber = 2,
              actionType = "CLICK",
              actionDescription = "Click Deal",
              status = "SKIPPED",
              startedAtMillis = 5100L,
              endedAtMillis = 5100L,
              durationMillis = 0L,
              resolvedSelector = null,
              reidentificationOutcome = null,
              retryCount = 0,
              errorCategory = null,
              diagnosticMessage = "Skipped: FALSE branch",
            )
          ),
        )
        execRepo.appendDiagnosticEvent(
          AutomationDiagnosticEventEntity(
            executionId = "exec_m7_1",
            recordingId = "rec_m7_db",
            profileId = "default_profile",
            tabId = "tab_1",
            actionId = "a_if",
            sequenceNumber = 1,
            eventType = "CONDITION_EVALUATION_STARTED",
            severity = "INFO",
            pageUrl = "https://shop.example.com",
            message = "Evaluating IF price < 100",
            timestampMillis = 5050L,
          )
        )
        assertEquals("SKIPPED", execRepo.getActionResults("exec_m7_1").single().status)
        assertEquals("CONDITION_EVALUATION_STARTED", execRepo.getDiagnosticEvents("exec_m7_1", 10).single().eventType)
      } finally {
        db.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  @Test
  fun `migration 5 to 6 preserves v5 data and supports workflow graph CRUD cascade delete and non-cascade preservation of recordings and extractions`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_v5_v6_${System.currentTimeMillis()}.db"
      createV4Database(context, dbName) { db ->
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'default_profile', 'Default', 'Default', 'Primary', 4278236376, 'PERSON',
            'MOBILE', 1, 1, 1700000000, 1700000000, 1700000000, 'ACTIVE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO recording_sessions VALUES (
            'rec_v5', 'Saved Recording', 'Survives workflow deletion', 'default_profile', 'tab_v5',
            'https://shop.example.com', 1700001000, 1700002000, 'COMPLETED', 1, 1700001000, 1700002000
          )
          """.trimIndent()
        )
        UabDatabaseMigrations.MIGRATION_4_5.migrate(
          FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
              .name(dbName)
              .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(5) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
              })
              .build()
          ).writableDatabase
        )
        db.version = 5
        db.execSQL(
          """
          INSERT INTO extraction_definitions VALUES (
            'ext_v5', 'Price Schema', 'Survives workflow deletion', 1, 'default_profile',
            'https://shop.example.com/*', 'shop.example.com', 0, NULL, 'FAIL_EXECUTION', 'price',
            1700002000, 1700002000
          )
          """.trimIndent()
        )
      }

      val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        val recordingRepo = RoomRecordingPersistenceRepository(migratedDb)
        val extractionRepo = RoomExtractionPersistenceRepository(migratedDb)
        val workflowRepo = RoomWorkflowPersistenceRepository(migratedDb)

        assertNotNull(recordingRepo.getSession("rec_v5"))
        assertNotNull(extractionRepo.getDefinition("ext_v5"))

        val wfDef = com.uab.storage.entities.WorkflowGraphDefinitionEntity(
          id = "wf_v6_1",
          name = "Visual Checkout Flow",
          description = "Authoring graph",
          profileId = "default_profile",
          schemaVersion = 1,
          revision = 1,
          createdAtMillis = 1700030000L,
          updatedAtMillis = 1700030000L,
          startNodeId = "n_start",
          endNodeIdsJson = """["n_end"]""",
          lastCompiledFingerprint = "abc123fingerprint",
          lastCompiledRevision = 1,
        )
        val nodes = listOf(
          com.uab.storage.entities.WorkflowGraphNodeEntity(
            id = "n_start",
            workflowId = "wf_v6_1",
            nodeType = "START",
            displayName = "Start",
            posX = 100f,
            posY = 60f,
            configSchemaVersion = 1,
            configJson = """{"type":"start"}""",
            orderHint = 0,
          ),
          com.uab.storage.entities.WorkflowGraphNodeEntity(
            id = "n_act",
            workflowId = "wf_v6_1",
            nodeType = "ACTION",
            displayName = "Click Buy",
            posX = 100f,
            posY = 180f,
            configSchemaVersion = 1,
            configJson = """{"type":"action","actionType":"CLICK"}""",
            linkedRecordingId = "rec_v5",
            linkedExtractionDefinitionId = "ext_v5",
            orderHint = 1,
          ),
          com.uab.storage.entities.WorkflowGraphNodeEntity(
            id = "n_end",
            workflowId = "wf_v6_1",
            nodeType = "END",
            displayName = "End",
            posX = 100f,
            posY = 300f,
            configSchemaVersion = 1,
            configJson = """{"type":"end"}""",
            orderHint = 2,
          ),
        )
        val connections = listOf(
          com.uab.storage.entities.WorkflowGraphConnectionEntity(
            id = "c_1",
            workflowId = "wf_v6_1",
            sourceNodeId = "n_start",
            sourcePortId = "out",
            destinationNodeId = "n_act",
            destinationPortId = "in",
            connectionType = "SEQUENCE",
          ),
          com.uab.storage.entities.WorkflowGraphConnectionEntity(
            id = "c_2",
            workflowId = "wf_v6_1",
            sourceNodeId = "n_act",
            sourcePortId = "out",
            destinationNodeId = "n_end",
            destinationPortId = "in",
            connectionType = "SEQUENCE",
          ),
        )
        val revision = com.uab.storage.entities.WorkflowGraphRevisionEntity(
          id = "rev_1",
          workflowId = "wf_v6_1",
          revisionNumber = 1,
          compiledFingerprint = "abc123fingerprint",
          snapshotSummary = "Initial save",
          createdAtMillis = 1700030000L,
        )

        workflowRepo.saveWorkflowGraph(wfDef, nodes, connections, revision)

        val agg = workflowRepo.getWorkflowAggregate("wf_v6_1")
        assertNotNull(agg)
        assertEquals(3, agg!!.nodes.size)
        assertEquals(2, agg.connections.size)
        assertEquals(1, workflowRepo.getRevisions("wf_v6_1").size)

        // Deleting workflow cascades child nodes, connections, and revisions, while preserving rec_v5 and ext_v5
        workflowRepo.deleteWorkflow("wf_v6_1")
        assertNull(workflowRepo.getWorkflowAggregate("wf_v6_1"))
        assertTrue(workflowRepo.getRevisions("wf_v6_1").isEmpty())

        assertNotNull(recordingRepo.getSession("rec_v5"))
        assertNotNull(extractionRepo.getDefinition("ext_v5"))
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  @Test
  fun `migration 6 to 7 preserves v6 workflows and data and supports script definitions revisions linkedScriptId and cascade delete`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_v6_v7_${System.currentTimeMillis()}.db"
      createV4Database(context, dbName) { db ->
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'default_profile', 'Default', 'Default', 'Primary', 4278236376, 'PERSON',
            'MOBILE', 1, 1, 1700000000, 1700000000, 1700000000, 'ACTIVE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        val supportDb = FrameworkSQLiteOpenHelperFactory().create(
          androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(6) {
              override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
              override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        ).writableDatabase
        UabDatabaseMigrations.MIGRATION_4_5.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_5_6.migrate(supportDb)
        db.version = 6
        db.execSQL(
          """
          INSERT INTO workflow_definitions VALUES (
            'wf_v6_preserved', 'Existing Flow', 'Survives v7 migration', 'default_profile',
            1, 2, 1700030000, 1700030500, 'n_start', '["n_end"]', 'fp_v6', 2
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO workflow_nodes VALUES (
            'n_start', 'wf_v6_preserved', 'START', 'Start', 100.0, 60.0, 1, '{"type":"start"}',
            NULL, NULL, NULL, 1, '', 0
          )
          """.trimIndent()
        )
      }

      val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        // 1. Existing v6 workflow & node survived untouched with linkedScriptId defaulted to NULL
        val workflowRepo = RoomWorkflowPersistenceRepository(migratedDb)
        val preservedWf = workflowRepo.getWorkflowAggregate("wf_v6_preserved")
        assertNotNull(preservedWf)
        assertEquals("Existing Flow", preservedWf!!.definition.name)
        assertEquals(1, preservedWf.nodes.size)
        assertNull(preservedWf.nodes.first().linkedScriptId)

        // 2. Script definitions & revision history CRUD + cascade deletion
        val scriptRepo = com.uab.storage.repository.RoomScriptPersistenceRepository(migratedDb)
        val scriptDef = com.uab.storage.entities.ScriptDefinitionEntity(
          id = "scr_01",
          name = "Discount Calculator",
          description = "Computes 10% off",
          profileId = "default_profile",
          sourceCode = "output.discounted = round(price * 0.9, 2)",
          inputParametersJson = """["price"]""",
          outputMappingsJson = """[{"scriptOutputKey":"discounted","targetVariableName":"discounted","targetScope":"EXECUTION"}]""",
          schemaVersion = 1,
          revision = 1,
          isValid = true,
          sourceFingerprint = "fp_scr_rev1",
          createdAtMillis = 1700040000L,
          updatedAtMillis = 1700040000L,
        )
        val scriptRev = com.uab.storage.entities.ScriptRevisionEntity(
          id = "scr_01:rev:1",
          scriptId = "scr_01",
          revisionNumber = 1,
          sourceCode = scriptDef.sourceCode,
          sourceFingerprint = "fp_scr_rev1",
          snapshotSummary = "Rev 1",
          createdAtMillis = 1700040000L,
        )
        scriptRepo.saveScript(scriptDef, scriptRev)

        val loadedScript = scriptRepo.getScript("scr_01")
        assertNotNull(loadedScript)
        assertEquals("Discount Calculator", loadedScript!!.name)
        assertEquals(1, scriptRepo.getScriptsForProfile("default_profile").size)
        assertEquals(1, scriptRepo.getRevisions("scr_01").size)

        // 3. Workflow node can persist linkedScriptId cleanly
        val updatedNode = preservedWf.nodes.first().copy(linkedScriptId = "scr_01")
        workflowRepo.saveWorkflowGraph(
          definition = preservedWf.definition,
          nodes = listOf(updatedNode),
          connections = emptyList(),
          revisionEntry = null,
        )
        assertEquals("scr_01", workflowRepo.getWorkflowAggregate("wf_v6_preserved")!!.nodes.first().linkedScriptId)

        // 4. Deleting script cascades child script_revisions while preserving workflows
        scriptRepo.deleteScript("scr_01")
        assertNull(scriptRepo.getScript("scr_01"))
        assertTrue(scriptRepo.getRevisions("scr_01").isEmpty())
        assertNotNull(workflowRepo.getWorkflowAggregate("wf_v6_preserved"))
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  @Test
  fun `migration 7 to 8 preserves v7 scripts and workflows and supports visual_selectors CRUD and profile deletion`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_v7_v8_${System.currentTimeMillis()}.db"
      createV4Database(context, dbName) { db ->
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'default_profile', 'Default', 'Default', 'Primary', 4278236376, 'PERSON',
            'MOBILE', 1, 1, 1700000000, 1700000000, 1700000000, 'ACTIVE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        val supportDb = FrameworkSQLiteOpenHelperFactory().create(
          androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(7) {
              override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
              override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        ).writableDatabase
        UabDatabaseMigrations.MIGRATION_4_5.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_5_6.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_6_7.migrate(supportDb)
        db.version = 7
        db.execSQL(
          """
          INSERT INTO workflow_definitions VALUES (
            'wf_v7_preserved', 'V7 Flow', 'Survives v8 migration', 'default_profile',
            1, 1, 1700050000, 1700050500, 'n_start', '["n_end"]', 'fp_v7', 2
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO script_definitions VALUES (
            'scr_v7_preserved', 'Price Normalizer', 'Survives v8 migration', 'default_profile',
            'output.ok = true', '[]', '[]', 1, 1, 1, 'fp_scr_v7', 1700050000, 1700050500
          )
          """.trimIndent()
        )
      }

      val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        // 1. Existing v7 workflows and scripts survived untouched
        val workflowRepo = RoomWorkflowPersistenceRepository(migratedDb)
        val scriptRepo = com.uab.storage.repository.RoomScriptPersistenceRepository(migratedDb)
        assertNotNull(workflowRepo.getWorkflowAggregate("wf_v7_preserved"))
        assertNotNull(scriptRepo.getScript("scr_v7_preserved"))

        // 2. New v8 visual_selectors table supports save, domain/profile query, update, and delete
        val visualRepo = com.uab.storage.repository.RoomVisualSelectorPersistenceRepository(migratedDb)
        val selector1 = com.uab.storage.entities.VisualSelectorEntity(
          id = "vsel_1",
          name = "Visual: Continue",
          description = "Continue button OCR target",
          profileId = "default_profile",
          targetDomain = "shop.example.com",
          pageUrlPattern = "https://shop.example.com/cart",
          expectedText = "Continue",
          matchMode = "CONTAINS_IGNORE_CASE",
          minConfidence = 0.75f,
          boundingBoxJson = """{"left":100,"top":200,"right":320,"bottom":260}""",
          normalizedRegionJson = """{"left":0.1,"top":0.2,"right":0.32,"bottom":0.26}""",
          viewportMetadataJson = """{"widthPx":1000,"heightPx":1000,"scrollX":0,"scrollY":0,"density":2.5,"scale":1.0}""",
          anchorText = "Order Summary",
          preferDomFirst = true,
          fallbackDomSelector = "#continue-btn",
          screenshotContentHash = "hash_abc",
          schemaVersion = 1,
          createdAtMillis = 1700060000L,
          updatedAtMillis = 1700060000L,
        )
        val selector2 = selector1.copy(
          id = "vsel_2",
          profileId = "other_profile",
          name = "Visual: Next",
          expectedText = "Next",
          targetDomain = "docs.example.com",
        )
        visualRepo.saveSelector(selector1)
        visualRepo.saveSelector(selector2)

        assertEquals(1, visualRepo.getSelectorsForProfile("default_profile").size)
        assertEquals(2, visualRepo.getAllSelectors().size)
        val loaded = visualRepo.getSelector("vsel_1")
        assertNotNull(loaded)
        assertEquals("Continue", loaded!!.expectedText)
        assertEquals("#continue-btn", loaded.fallbackDomSelector)
        assertTrue(loaded.preferDomFirst)

        visualRepo.deleteSelectorsForProfile("default_profile")
        assertNull(visualRepo.getSelector("vsel_1"))
        assertNotNull(visualRepo.getSelector("vsel_2"))
        assertNotNull(scriptRepo.getScript("scr_v7_preserved"))
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  @Test
  fun `migration 8 to 9 preserves v8 visual selectors and supports browser_downloads and site_permissions CRUD with profile isolation`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_v8_v9_${System.currentTimeMillis()}.db"
      createV4Database(context, dbName) { db ->
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'default_profile', 'Default', 'Default', 'Primary', 4278236376, 'PERSON',
            'MOBILE', 1, 1, 1700000000, 1700000000, 1700000000, 'ACTIVE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        val supportDb = FrameworkSQLiteOpenHelperFactory().create(
          androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(8) {
              override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
              override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        ).writableDatabase
        UabDatabaseMigrations.MIGRATION_4_5.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_5_6.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_6_7.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_7_8.migrate(supportDb)
        db.version = 8
        db.execSQL(
          """
          INSERT INTO visual_selectors VALUES (
            'vsel_v8_preserved', 'Visual: Pay', 'Survives v9 migration', 'default_profile',
            'shop.example.com', 'https://shop.example.com/pay', 'Pay', 'EXACT', 0.8,
            '{}', '{}', '{}', NULL, 1, '#pay-btn', 'hash_v8', 1, 1700070000, 1700070000
          )
          """.trimIndent()
        )
      }

      val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        // 1. Existing v8 data survives untouched
        val visualRepo = com.uab.storage.repository.RoomVisualSelectorPersistenceRepository(migratedDb)
        assertNotNull(visualRepo.getSelector("vsel_v8_preserved"))

        // 2. New v9 browser_downloads and site_permissions tables support profile-isolated CRUD
        val fileRepo = com.uab.storage.repository.RoomBrowserFilePersistenceRepository(migratedDb)
        val dl1 = com.uab.storage.entities.BrowserDownloadEntity(
          id = "dl_1",
          profileId = "default_profile",
          tabId = "tab_1",
          origin = "https://files.example.com",
          sanitizedUrl = "https://files.example.com/report.pdf",
          suggestedFilename = "report.pdf",
          resolvedFilename = "report.pdf",
          mimeType = "application/pdf",
          totalBytes = 4096L,
          downloadedBytes = 4096L,
          status = "COMPLETED",
          destinationUri = "content://com.android.externalstorage.documents/document/report.pdf",
          isDangerousType = false,
          errorMessage = null,
          createdAtMillis = 1700080000L,
          updatedAtMillis = 1700080100L,
          completedAtMillis = 1700080100L,
        )
        val dl2 = dl1.copy(id = "dl_2", profileId = "work_profile", resolvedFilename = "budget.csv")
        fileRepo.upsertDownload(dl1)
        fileRepo.upsertDownload(dl2)

        assertEquals(1, fileRepo.getDownloadsForProfile("default_profile").size)
        assertEquals(1, fileRepo.getDownloadsForProfile("work_profile").size)
        assertEquals("report.pdf", fileRepo.getDownloadById("dl_1")?.resolvedFilename)

        val perm1 = com.uab.storage.entities.SitePermissionRecordEntity(
          id = "default_profile|https://meet.example.com|CAMERA",
          profileId = "default_profile",
          origin = "https://meet.example.com",
          permissionType = "CAMERA",
          decision = "GRANTED_ONCE",
          updatedAtMillis = 1700080200L,
        )
        fileRepo.upsertSitePermission(perm1)
        assertEquals(1, fileRepo.getSitePermissionsForProfile("default_profile").size)
        assertTrue(fileRepo.getSitePermissionsForProfile("work_profile").isEmpty())

        fileRepo.revokeSitePermission("default_profile", "https://meet.example.com", "CAMERA", 1700080300L)
        val revoked = fileRepo.getSitePermission("default_profile", "https://meet.example.com", "CAMERA")
        assertEquals("REVOKED", revoked?.decision)
        assertEquals(1700080300L, revoked?.revokedAtMillis)

        fileRepo.deleteDownloadsForProfile("default_profile")
        assertTrue(fileRepo.getDownloadsForProfile("default_profile").isEmpty())
        assertEquals(1, fileRepo.getDownloadsForProfile("work_profile").size)
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  @Test
  fun `migration 9 to 10 preserves v9 tabs and supports tab groups bounded recently closed and session state with profile cascade`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_v9_v10_${System.currentTimeMillis()}.db"
      createV4Database(context, dbName) { db ->
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'default_profile', 'Default', 'Default', 'Primary', 4278236376, 'PERSON',
            'MOBILE', 1, 1, 1700000000, 1700000000, 1700000000, 'ACTIVE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'work_profile', 'Work', 'uab_p_work', 'Work', 4278236376, 'WORK',
            'DESKTOP', 0, 0, 1700000001, 1700000001, 1700000001, 'IDLE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO browser_tabs VALUES (
            'tab_v9', 'default_profile', 'Docs', 'https://developer.mozilla.org', 1, 0, 'MOBILE', 1700000100, 1, 0
          )
          """.trimIndent()
        )
        val supportDb = FrameworkSQLiteOpenHelperFactory().create(
          androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(9) {
              override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
              override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        ).writableDatabase
        UabDatabaseMigrations.MIGRATION_4_5.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_5_6.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_6_7.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_7_8.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_8_9.migrate(supportDb)
        db.version = 9
      }

      val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        val browserRepo = RoomBrowserPersistenceRepository(migratedDb)
        val profileRepo = RoomProfilePersistenceRepository(migratedDb)

        // 1. Existing v9 tab preserved with Milestone 13 column defaults
        val migratedTabs = browserRepo.getTabs("default_profile")
        assertEquals(1, migratedTabs.size)
        val preserved = migratedTabs.single()
        assertEquals("tab_v9", preserved.id)
        assertNull(preserved.groupId)
        assertFalse(preserved.isPinned)
        assertFalse(preserved.isSuspended)
        assertEquals(0L, preserved.lastActivatedAtMillis)

        // 2. Tab groups CRUD + ungrouping on delete
        val workGroup = com.uab.storage.entities.TabGroupEntity(
          id = "grp_work",
          profileId = "work_profile",
          name = "Research",
          colorArgb = 0xFF0D9488L,
          isCollapsed = false,
          orderIndex = 0,
          createdAtMillis = 1700090000L,
          updatedAtMillis = 1700090000L,
        )
        browserRepo.saveTabGroup(workGroup)
        val workTab = com.uab.storage.entities.BrowserTabEntity(
          id = "tab_work_1",
          profileId = "work_profile",
          title = "Spec",
          url = "https://example.org/spec",
          isActive = true,
          orderIndex = 0,
          userAgentMode = "DESKTOP",
          updatedAtMillis = 1700090100L,
          groupId = "grp_work",
          isPinned = true,
          isSuspended = false,
          lastActivatedAtMillis = 1700090100L,
        )
        browserRepo.saveTab(workTab)
        assertEquals(1, browserRepo.getTabGroups("work_profile").size)
        assertTrue(browserRepo.getTabGroups("default_profile").isEmpty())

        // 3. Bounded recently closed tabs trim to maxEntries = 25
        for (i in 1..30) {
          browserRepo.saveRecentlyClosedTab(
            entry = com.uab.storage.entities.RecentlyClosedTabEntity(
              id = "closed_$i",
              profileId = "default_profile",
              originalTabId = "old_$i",
              title = "Page $i",
              sanitizedUrl = "https://example.com/p$i",
              userAgentMode = "MOBILE",
              closedAtMillis = 1700090000L + i,
            ),
            maxEntries = 25,
          )
        }
        val closedList = browserRepo.getRecentlyClosedTabs("default_profile", limit = 50)
        assertEquals(25, closedList.size)
        assertEquals("closed_30", closedList.first().id)

        // 4. Session state per profile + deleting group unassigns tabs
        browserRepo.saveSessionState(
          com.uab.storage.entities.BrowserSessionStateEntity(
            profileId = "work_profile",
            lastActiveTabId = "tab_work_1",
            hasPendingRestorePrompt = true,
            savedTabCount = 1,
            lastCleanShutdown = true,
            savedAtMillis = 1700090200L,
          )
        )
        assertNotNull(browserRepo.getSessionState("work_profile"))
        browserRepo.deleteTabGroup("work_profile", "grp_work")
        assertNull(browserRepo.getTabs("work_profile").single().groupId)

        // 5. Re-add work group + recently closed and delete work_profile verifying full FK cleanup
        browserRepo.saveTabGroup(workGroup)
        browserRepo.saveRecentlyClosedTab(
          com.uab.storage.entities.RecentlyClosedTabEntity(
            id = "work_closed_1",
            profileId = "work_profile",
            originalTabId = "tab_work_1",
            title = "Spec",
            sanitizedUrl = "https://example.org/spec",
            userAgentMode = "DESKTOP",
            closedAtMillis = 1700090300L,
          )
        )
        assertTrue(profileRepo.deleteProfileAndAssociatedData("work_profile"))
        assertTrue(browserRepo.getTabGroups("work_profile").isEmpty())
        assertTrue(browserRepo.getRecentlyClosedTabs("work_profile").isEmpty())
        assertNull(browserRepo.getSessionState("work_profile"))
        assertEquals(25, browserRepo.getRecentlyClosedTabs("default_profile", limit = 50).size)
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  @Test
  fun `chained migration 1 through 10 upgrades legacy database without data loss or foreign key violations`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_v1_v10_chain_${System.currentTimeMillis()}.db"
      createV1Database(context, dbName) { db ->
        db.execSQL(
          "INSERT INTO browser_profiles VALUES ('default_profile', 'Default', 'Default', 'MOBILE', 1, 1, 1700000000)"
        )
        db.execSQL(
          "INSERT INTO browser_profiles VALUES ('personal_profile', 'Personal', 'uab_p_personal', 'DESKTOP', 0, 0, 1700000100)"
        )
        db.execSQL(
          "INSERT INTO browser_tabs VALUES ('tab_def_1', 'default_profile', 'Start', 'https://example.com', 1, 0, 'MOBILE', 1700000200)"
        )
        db.execSQL(
          "INSERT INTO browser_tabs VALUES ('tab_per_1', 'personal_profile', 'Docs', 'https://docs.example.org', 1, 0, 'DESKTOP', 1700000300)"
        )
        db.execSQL(
          "INSERT INTO bookmarks VALUES ('bm_per_1', 'personal_profile', 'Docs', 'https://docs.example.org', 1700000400)"
        )
        db.execSQL(
          "INSERT INTO browser_history (id, profileId, title, url, visitedAtMillis) VALUES (1, 'personal_profile', 'Docs', 'https://docs.example.org', 1700000500)"
        )
      }

      val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        // Verify SQLite schema version reached 11 and zero foreign-key violations exist.
        val supportDb = migratedDb.openHelper.writableDatabase
        assertEquals(11, supportDb.version)
        val fkViolations = mutableListOf<String>()
        supportDb.query("PRAGMA foreign_key_check").use { cursor ->
          while (cursor.moveToNext()) {
            fkViolations += "${cursor.getString(0)}:${cursor.getString(1)}:${cursor.getString(2)}"
          }
        }
        assertTrue("Expected zero foreign-key violations after chained migration v1->v11, found: $fkViolations", fkViolations.isEmpty())

        // Verify v1 rows survived intact across all intermediate migrations and received sequential profileNumber.
        val profileRepo = RoomProfilePersistenceRepository(migratedDb)
        val defaultProfile = migratedDb.browserProfileDao().getProfileById("default_profile")
        val personalProfile = migratedDb.browserProfileDao().getProfileById("personal_profile")
        assertNotNull(defaultProfile)
        assertNotNull(personalProfile)
        assertEquals("Default", defaultProfile!!.profileKey)
        assertEquals(1, defaultProfile.profileNumber)
        assertEquals("uab_p_personal", personalProfile!!.profileKey)
        assertEquals(2, personalProfile.profileNumber)
        assertEquals(1, migratedDb.browserTabDao().getTabsForProfile("default_profile").size)
        assertEquals(1, migratedDb.browserTabDao().getTabsForProfile("personal_profile").size)
        assertEquals(1, migratedDb.bookmarkDao().observeBookmarks("personal_profile").first().size)
        assertEquals(1, migratedDb.browserHistoryDao().observeHistory("personal_profile").first().size)

        // Deleting non-active personal profile must purge all profile-owned records while leaving default intact.
        assertTrue(profileRepo.deleteProfileAndAssociatedData("personal_profile"))
        assertNull(migratedDb.browserProfileDao().getProfileById("personal_profile"))
        assertTrue(migratedDb.browserTabDao().getTabsForProfile("personal_profile").isEmpty())
        assertTrue(migratedDb.bookmarkDao().observeBookmarks("personal_profile").first().isEmpty())
        assertTrue(migratedDb.browserHistoryDao().observeHistory("personal_profile").first().isEmpty())
        assertEquals(1, migratedDb.browserTabDao().getTabsForProfile("default_profile").size)
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  @Test
  fun `migration 10 to 11 backfills sequential profile numbers with Default as 1 and supports lookup by number`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_v10_v11_${System.currentTimeMillis()}.db"
      createV4Database(context, dbName) { db ->
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'default_profile', 'Default', 'Default', 'Primary', 4278236376, 'PERSON',
            'MOBILE', 1, 1, 1700000100, 1700000100, 1700000100, 'ACTIVE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'acct_a', 'Account A', 'uab_p_acct_a', 'First extra', 4278236376, 'WORK',
            'MOBILE', 0, 0, 1700000050, 1700000050, 1700000050, 'IDLE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'acct_b', 'Account B', 'uab_p_acct_b', 'Second extra', 4278236376, 'BOLT',
            'MOBILE', 0, 0, 1700000200, 1700000200, 1700000200, 'IDLE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        val supportDb = FrameworkSQLiteOpenHelperFactory().create(
          androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(10) {
              override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
              override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        ).writableDatabase
        UabDatabaseMigrations.MIGRATION_4_5.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_5_6.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_6_7.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_7_8.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_8_9.migrate(supportDb)
        UabDatabaseMigrations.MIGRATION_9_10.migrate(supportDb)
        db.version = 10
      }

      val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        val profileRepo = RoomProfilePersistenceRepository(migratedDb)
        val ordered = profileRepo.getAllProfiles()
        assertEquals(3, ordered.size)
        // Default is always #1 even if createdAt is newer, then ordered by createdAt ASC
        assertEquals("default_profile", ordered[0].id)
        assertEquals(1, ordered[0].profileNumber)
        assertEquals("acct_a", ordered[1].id)
        assertEquals(2, ordered[1].profileNumber)
        assertEquals("acct_b", ordered[2].id)
        assertEquals(3, ordered[2].profileNumber)
        assertEquals(3, profileRepo.getMaxProfileNumber())
        assertEquals("acct_b", profileRepo.getProfileByNumber(3)?.id)
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  @Test
  fun `migration 11 legacy google account schema to 13 backfills sequential profileNumber and drops profile_google_accounts`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_v11_legacy_google_to_v13_${System.currentTimeMillis()}.db"
      createV4Database(context, dbName) { db ->
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'default_profile', 'Default', 'Default', 'Primary', 4278236376, 'PERSON',
            'MOBILE', 1, 1, 1700000100, 1700000100, 1700000100, 'ACTIVE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'work_profile', 'Work', 'uab_p_work', 'Second profile', 4278236376, 'WORK',
            'DESKTOP', 0, 0, 1700000200, 1700000200, 1700000200, 'IDLE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        val supportHelper = FrameworkSQLiteOpenHelperFactory().create(
          androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(11) {
              override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
              override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        )
        supportHelper.writableDatabase.use { supportDb ->
          UabDatabaseMigrations.MIGRATION_4_5.migrate(supportDb)
          UabDatabaseMigrations.MIGRATION_5_6.migrate(supportDb)
          UabDatabaseMigrations.MIGRATION_6_7.migrate(supportDb)
          UabDatabaseMigrations.MIGRATION_7_8.migrate(supportDb)
          UabDatabaseMigrations.MIGRATION_8_9.migrate(supportDb)
          UabDatabaseMigrations.MIGRATION_9_10.migrate(supportDb)
          UabDatabaseMigrations.MIGRATION_10_11.migrate(supportDb)
        }
        supportHelper.close()
        db.execSQL(
          """
          INSERT INTO profile_google_accounts (
            profileId, accountEmail, displayName, androidAccountStatus,
            websiteLoginStatus, websiteLoginOrigin, connectedAtMillis,
            updatedAtMillis, websiteLoginVerifiedAtMillis
          ) VALUES (
            'work_profile', 'work@example.com', 'Work User', 'CONNECTED',
            'SIGNED_IN_VERIFIED', 'https://myaccount.google.com', 1700000300,
            1700000400, 1700000400
          )
          """.trimIndent()
        )
        db.version = 11
      }

      val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        val profileRepo = RoomProfilePersistenceRepository(migratedDb)
        val ordered = profileRepo.getAllProfiles()
        assertEquals(2, ordered.size)
        assertEquals("default_profile", ordered[0].id)
        assertEquals(1, ordered[0].profileNumber)
        assertEquals("work_profile", ordered[1].id)
        assertEquals(2, ordered[1].profileNumber)
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  @Test
  fun `migration 11 switch profile schema to 13 preserves profileNumber cleanly`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_v11_switch_profile_to_v13_${System.currentTimeMillis()}.db"
      createV4Database(context, dbName) { db ->
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'default_profile', 'Default', 'Default', 'Primary', 4278236376, 'PERSON',
            'MOBILE', 1, 1, 1700000100, 1700000100, 1700000100, 'ACTIVE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO browser_profiles VALUES (
            'acct_2', 'Account Two', 'uab_p_acct_2', 'Second', 4278236376, 'WORK',
            'MOBILE', 0, 0, 1700000200, 1700000200, 1700000200, 'IDLE', 'ISOLATED_SUPPORTED'
          )
          """.trimIndent()
        )
        val supportHelper = FrameworkSQLiteOpenHelperFactory().create(
          androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(11) {
              override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
              override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        )
        supportHelper.writableDatabase.use { supportDb ->
          UabDatabaseMigrations.MIGRATION_4_5.migrate(supportDb)
          UabDatabaseMigrations.MIGRATION_5_6.migrate(supportDb)
          UabDatabaseMigrations.MIGRATION_6_7.migrate(supportDb)
          UabDatabaseMigrations.MIGRATION_7_8.migrate(supportDb)
          UabDatabaseMigrations.MIGRATION_8_9.migrate(supportDb)
          UabDatabaseMigrations.MIGRATION_9_10.migrate(supportDb)
        }
        supportHelper.close()
        // Simulate switch-profile v11 DB: has profileNumber column, NO profile_google_accounts table
        db.execSQL("ALTER TABLE `browser_profiles` ADD COLUMN `profileNumber` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE `browser_profiles` SET `profileNumber` = 1 WHERE `id` = 'default_profile'")
        db.execSQL("UPDATE `browser_profiles` SET `profileNumber` = 5 WHERE `id` = 'acct_2'")
        db.version = 11
      }

      val migratedDb = Room.databaseBuilder(context, UabDatabase::class.java, dbName)
        .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
        .addMigrations(*UabDatabaseMigrations.ALL_MIGRATIONS)
        .allowMainThreadQueries()
        .build()

      try {
        val profileRepo = RoomProfilePersistenceRepository(migratedDb)
        assertEquals(1, profileRepo.getProfileById("default_profile")?.profileNumber)
        assertEquals(5, profileRepo.getProfileById("acct_2")?.profileNumber)
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }
  }

  private fun createV4Database(
    context: Context,
    dbName: String,
    seed: (SQLiteDatabase) -> Unit,
  ) {
    createV3Database(context, dbName) { }
    val dbFile = context.getDatabasePath(dbName)
    val db = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE)
    db.use {
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `automation_execution_sessions` (
          `id` TEXT NOT NULL, `recordingId` TEXT NOT NULL, `recordingName` TEXT NOT NULL,
          `profileId` TEXT NOT NULL, `tabId` TEXT NOT NULL, `startedAtMillis` INTEGER NOT NULL,
          `completedAtMillis` INTEGER, `finalStatus` TEXT NOT NULL, `totalActionCount` INTEGER NOT NULL,
          `successfulActionCount` INTEGER NOT NULL, `failedActionCount` INTEGER NOT NULL,
          `cancelledActionCount` INTEGER NOT NULL, `currentActionIndex` INTEGER NOT NULL,
          `failureSummary` TEXT, PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_automation_execution_sessions_recordingId` ON `automation_execution_sessions` (`recordingId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_automation_execution_sessions_profileId` ON `automation_execution_sessions` (`profileId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_automation_execution_sessions_startedAtMillis` ON `automation_execution_sessions` (`startedAtMillis`)")
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `automation_action_results` (
          `id` TEXT NOT NULL, `executionId` TEXT NOT NULL, `actionId` TEXT NOT NULL,
          `sequenceNumber` INTEGER NOT NULL, `actionType` TEXT NOT NULL, `actionDescription` TEXT NOT NULL,
          `status` TEXT NOT NULL, `startedAtMillis` INTEGER NOT NULL, `endedAtMillis` INTEGER,
          `durationMillis` INTEGER NOT NULL, `resolvedSelector` TEXT, `reidentificationOutcome` TEXT,
          `retryCount` INTEGER NOT NULL, `errorCategory` TEXT, `diagnosticMessage` TEXT NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`executionId`) REFERENCES `automation_execution_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_automation_action_results_executionId` ON `automation_action_results` (`executionId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_automation_action_results_executionId_sequenceNumber` ON `automation_action_results` (`executionId`, `sequenceNumber`)")
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `automation_diagnostic_events` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `executionId` TEXT NOT NULL,
          `recordingId` TEXT NOT NULL, `profileId` TEXT NOT NULL, `tabId` TEXT NOT NULL,
          `actionId` TEXT, `sequenceNumber` INTEGER, `eventType` TEXT NOT NULL,
          `severity` TEXT NOT NULL, `pageUrl` TEXT NOT NULL, `message` TEXT NOT NULL,
          `timestampMillis` INTEGER NOT NULL,
          FOREIGN KEY(`executionId`) REFERENCES `automation_execution_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_automation_diagnostic_events_executionId` ON `automation_diagnostic_events` (`executionId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_automation_diagnostic_events_executionId_timestampMillis` ON `automation_diagnostic_events` (`executionId`, `timestampMillis`)")
      db.version = 4
      seed(db)
    }
  }

  private fun createV3Database(
    context: Context,
    dbName: String,
    seed: (SQLiteDatabase) -> Unit,
  ) {
    createV2Database(context, dbName) { }
    val dbFile = context.getDatabasePath(dbName)
    val db = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE)
    db.use {
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `recording_sessions` (
          `id` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL,
          `profileId` TEXT NOT NULL, `sourceTabId` TEXT NOT NULL, `startUrl` TEXT NOT NULL,
          `startTimestampMillis` INTEGER NOT NULL, `endTimestampMillis` INTEGER,
          `status` TEXT NOT NULL, `actionCount` INTEGER NOT NULL,
          `createdAtMillis` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_recording_sessions_profileId` ON `recording_sessions` (`profileId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_recording_sessions_updatedAtMillis` ON `recording_sessions` (`updatedAtMillis`)")
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `recorded_actions` (
          `id` TEXT NOT NULL, `recordingId` TEXT NOT NULL, `sequenceNumber` INTEGER NOT NULL,
          `actionType` TEXT NOT NULL, `description` TEXT NOT NULL,
          `actionPayloadJson` TEXT NOT NULL, `targetMetadataJson` TEXT NOT NULL,
          `timestampMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`),
          FOREIGN KEY(`recordingId`) REFERENCES `recording_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_recorded_actions_recordingId` ON `recorded_actions` (`recordingId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_recorded_actions_recordingId_sequenceNumber` ON `recorded_actions` (`recordingId`, `sequenceNumber`)")
      db.version = 3
      seed(db)
    }
  }

  private fun createV2Database(
    context: Context,
    dbName: String,
    seed: (SQLiteDatabase) -> Unit,
  ) {
    createV1Database(context, dbName) { }
    val dbFile = context.getDatabasePath(dbName)
    val db = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE)
    db.use {
      // Upgrade schema to exact v2 structure
      db.execSQL("DROP TABLE browser_profiles")
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `browser_profiles` (
          `id` TEXT NOT NULL, `profileName` TEXT NOT NULL, `profileKey` TEXT NOT NULL,
          `description` TEXT NOT NULL, `avatarColor` INTEGER NOT NULL, `avatarIcon` TEXT NOT NULL,
          `userAgentMode` TEXT NOT NULL, `isDefault` INTEGER NOT NULL, `isActive` INTEGER NOT NULL,
          `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `lastUsedAt` INTEGER NOT NULL,
          `sessionStatus` TEXT NOT NULL, `compatibilityStatus` TEXT NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_browser_profiles_profileKey` ON `browser_profiles` (`profileKey`)")
      db.execSQL("ALTER TABLE `browser_tabs` ADD COLUMN `canGoBack` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `browser_tabs` ADD COLUMN `canGoForward` INTEGER NOT NULL DEFAULT 0")
      db.version = 2
      seed(db)
    }
  }

  private fun createV1Database(
    context: Context,
    dbName: String,
    seed: (SQLiteDatabase) -> Unit,
  ) {
    val dbFile = context.getDatabasePath(dbName)
    dbFile.parentFile?.mkdirs()

    val helper = object : SQLiteOpenHelper(context, dbName, null, 1) {
      override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `browser_profiles` (
            `id` TEXT NOT NULL,
            `name` TEXT NOT NULL,
            `webKitProfileName` TEXT NOT NULL,
            `userAgentMode` TEXT NOT NULL,
            `isDefault` INTEGER NOT NULL,
            `isActive` INTEGER NOT NULL,
            `createdAtMillis` INTEGER NOT NULL,
            PRIMARY KEY(`id`)
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `browser_tabs` (
            `id` TEXT NOT NULL,
            `profileId` TEXT NOT NULL,
            `title` TEXT NOT NULL,
            `url` TEXT NOT NULL,
            `isActive` INTEGER NOT NULL,
            `orderIndex` INTEGER NOT NULL,
            `userAgentMode` TEXT NOT NULL,
            `updatedAtMillis` INTEGER NOT NULL,
            PRIMARY KEY(`id`),
            FOREIGN KEY(`profileId`) REFERENCES `browser_profiles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
          )
          """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_browser_tabs_profileId` ON `browser_tabs` (`profileId`)")
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `workflows` (
            `id` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL,
            `profileId` TEXT, `createdAtMillis` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL,
            PRIMARY KEY(`id`)
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `workflow_steps` (
            `id` TEXT NOT NULL, `workflowId` TEXT NOT NULL, `parentStepId` TEXT,
            `orderIndex` INTEGER NOT NULL, `stepType` TEXT NOT NULL, `label` TEXT NOT NULL,
            `configJson` TEXT NOT NULL, PRIMARY KEY(`id`),
            FOREIGN KEY(`workflowId`) REFERENCES `workflows`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
          )
          """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_workflow_steps_workflowId` ON `workflow_steps` (`workflowId`)")
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `workflow_variables` (
            `id` TEXT NOT NULL, `workflowId` TEXT NOT NULL, `name` TEXT NOT NULL,
            `value` TEXT NOT NULL, `isSecret` INTEGER NOT NULL, PRIMARY KEY(`id`),
            FOREIGN KEY(`workflowId`) REFERENCES `workflows`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
          )
          """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_workflow_variables_workflowId` ON `workflow_variables` (`workflowId`)")
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `executions` (
            `id` TEXT NOT NULL, `workflowId` TEXT NOT NULL, `profileId` TEXT NOT NULL,
            `status` TEXT NOT NULL, `startedAtMillis` INTEGER NOT NULL, `completedAtMillis` INTEGER,
            `summary` TEXT, PRIMARY KEY(`id`)
          )
          """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_executions_workflowId` ON `executions` (`workflowId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_executions_profileId` ON `executions` (`profileId`)")
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `execution_logs` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `executionId` TEXT NOT NULL,
            `workflowId` TEXT NOT NULL, `profileId` TEXT NOT NULL, `currentUrl` TEXT NOT NULL,
            `actionName` TEXT NOT NULL, `status` TEXT NOT NULL, `durationMillis` INTEGER NOT NULL,
            `errorDetails` TEXT, `retryAttempts` INTEGER NOT NULL, `timestampMillis` INTEGER NOT NULL,
            FOREIGN KEY(`executionId`) REFERENCES `executions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
          )
          """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_execution_logs_executionId` ON `execution_logs` (`executionId`)")
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `bookmarks` (
            `id` TEXT NOT NULL, `profileId` TEXT NOT NULL, `title` TEXT NOT NULL,
            `url` TEXT NOT NULL, `createdAtMillis` INTEGER NOT NULL, PRIMARY KEY(`id`)
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `browser_history` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` TEXT NOT NULL,
            `title` TEXT NOT NULL, `url` TEXT NOT NULL, `visitedAtMillis` INTEGER NOT NULL
          )
          """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_browser_history_profileId` ON `browser_history` (`profileId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_browser_history_visitedAtMillis` ON `browser_history` (`visitedAtMillis`)")
        seed(db)
      }

      override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
    helper.writableDatabase.close()
    helper.close()
  }
}
