package com.uab.profiles

import android.content.Context
import android.webkit.WebView
import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.core.UabError
import com.uab.core.WebKitCapabilityReport
import com.uab.storage.entities.BrowserProfileEntity
import com.uab.storage.repository.ProfilePersistenceRepository
import com.uab.storage.repository.RoomBrowserPersistenceRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultProfileManagerTest {
  private val testDispatcher = StandardTestDispatcher()
  private val dispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = testDispatcher
    override val io: CoroutineDispatcher = testDispatcher
    override val default: CoroutineDispatcher = testDispatcher
  }

  private lateinit var persistence: InMemoryProfilePersistence
  private lateinit var storeAdapter: FakeProfileStoreAdapter
  private lateinit var compatChecker: FakeCompatChecker
  private lateinit var switchGuard: DefaultProfileSwitchGuard
  private lateinit var liveRegistry: FakeLiveWebViewRegistry
  private lateinit var manager: DefaultProfileManager

  @Before
  fun setup() {
    Dispatchers.setMain(testDispatcher)
    persistence = InMemoryProfilePersistence()
    storeAdapter = FakeProfileStoreAdapter(supported = true)
    compatChecker = FakeCompatChecker(supported = true)
    switchGuard = DefaultProfileSwitchGuard()
    liveRegistry = FakeLiveWebViewRegistry()
    manager = DefaultProfileManager(
      persistence = persistence,
      profileStoreAdapter = storeAdapter,
      compatibilityChecker = compatChecker,
      switchGuard = switchGuard,
      dispatchers = dispatchers,
      liveWebViewRegistry = liveRegistry,
    )
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `createProfile creates isolated profile and prevents case-insensitive duplicates`() = runTest(testDispatcher) {
    manager.initialize()
    val created = manager.createProfile("Work Account", "Enterprise logins")
    assertTrue(created is AppResult.Success)
    val work = (created as AppResult.Success).value
    assertEquals("Work Account", work.profileName)
    assertTrue(work.profileKey.startsWith("uab_p_work_account_"))
    assertTrue(storeAdapter.storeProfiles.contains(work.profileKey))

    val duplicate = manager.createProfile("work account")
    assertTrue(duplicate is AppResult.Failure)
    assertTrue((duplicate as AppResult.Failure).error is UabError.Validation)
  }

  @Test
  fun `updateProfile renames profile while keeping immutable profileKey`() = runTest(testDispatcher) {
    manager.initialize()
    val work = (manager.createProfile("Work") as AppResult.Success).value
    val updated = manager.updateProfile(
      profileId = work.id,
      profileName = "Client QA",
      description = "Staging account",
      avatarColor = ProfileAvatarPalette.colors[2],
      avatarIcon = ProfileAvatarIcon.LAB,
    )
    assertTrue(updated is AppResult.Success)
    val renamed = (updated as AppResult.Success).value
    assertEquals("Client QA", renamed.profileName)
    assertEquals(work.profileKey, renamed.profileKey)
    assertEquals(ProfileAvatarIcon.LAB, renamed.avatarIcon)
  }

  @Test
  fun `deleteProfile protects default, active, and live-webview-referenced profiles`() = runTest(testDispatcher) {
    manager.initialize()
    val defaultProfile = manager.getActiveProfile()!!
    val second = (manager.createProfile("Research") as AppResult.Success).value

    // Cannot delete default
    val deleteDefault = manager.deleteProfile(defaultProfile.id)
    assertTrue(deleteDefault is AppResult.Failure)

    // Activate second, then cannot delete active
    assertTrue(manager.activateProfile(second.id) is AppResult.Success)
    val deleteActive = manager.deleteProfile(second.id)
    assertTrue(deleteActive is AppResult.Failure)

    // Switch back to default, simulate live WebView ref blocking delete
    assertTrue(manager.activateProfile(defaultProfile.id) is AppResult.Success)
    liveRegistry.liveProfileIds.add(second.id)
    val deleteWhileLive = manager.deleteProfile(second.id)
    assertTrue(deleteWhileLive is AppResult.Failure)

    // Clear live ref -> deletion succeeds and deletes from ProfileStore + DB
    liveRegistry.liveProfileIds.clear()
    val deleteOk = manager.deleteProfile(second.id)
    assertTrue(deleteOk is AppResult.Success)
    assertFalse(storeAdapter.storeProfiles.contains(second.profileKey))
    assertEquals(1, manager.getAllProfiles().size)
  }

  @Test
  fun `unsupported MULTI_PROFILE disables isolated creation and non-default activation`() = runTest(testDispatcher) {
    storeAdapter.supported = false
    compatChecker.supported = false
    manager.initialize()

    val createRes = manager.createProfile("Blocked Profile")
    assertTrue(createRes is AppResult.Failure)
    assertTrue((createRes as AppResult.Failure).error is UabError.UnsupportedCapability)

    // Even if a non-default row existed in DB from backup, cannot activate when unsupported
    persistence.saveProfile(
      BrowserProfileEntity(
        id = "p2",
        profileName = "Legacy",
        profileKey = "uab_p_legacy",
        createdAt = 1L,
        updatedAt = 1L,
        lastUsedAt = 1L,
      )
    )
    val activateRes = manager.activateProfile("p2")
    assertTrue(activateRes is AppResult.Failure)
    assertTrue((activateRes as AppResult.Failure).error is UabError.UnsupportedCapability)
  }

  @Test
  fun `unsupported MULTI_PROFILE falls back cleanly to migrated custom default profile ID`() = runTest(testDispatcher) {
    persistence.saveProfile(
      BrowserProfileEntity(
        id = "custom_def_id",
        profileName = "Default",
        profileKey = "Default",
        isDefault = true,
        isActive = false,
        createdAt = 1L,
        updatedAt = 1L,
        lastUsedAt = 1L,
        sessionStatus = "IDLE",
      )
    )
    persistence.saveProfile(
      BrowserProfileEntity(
        id = "p_work",
        profileName = "Work",
        profileKey = "uab_p_work",
        isDefault = false,
        isActive = true,
        createdAt = 2L,
        updatedAt = 2L,
        lastUsedAt = 2L,
        sessionStatus = "ACTIVE",
      )
    )
    storeAdapter.supported = false
    compatChecker.supported = false

    manager.initialize()

    val active = manager.getActiveProfile()
    assertEquals("custom_def_id", active?.id)
    assertEquals(ProfileSessionStatus.ACTIVE, active?.sessionStatus)
  }

  @Test
  fun `activateProfile respects ProfileSwitchGuard when automation is running`() = runTest(testDispatcher) {
    manager.initialize()
    val second = (manager.createProfile("Second") as AppResult.Success).value

    switchGuard.registerActiveRecording("Checkout workflow running")
    val precheck = switchGuard.evaluateSwitchPrecheck(isActiveTabLoading = false)
    assertTrue(precheck.blockedByAutomation)

    val blockedResult = manager.activateProfile(second.id)
    assertTrue(blockedResult is AppResult.Failure)
    assertNotEquals(second.id, manager.getActiveProfile()?.id)

    switchGuard.clearActiveRecording()
    val allowedResult = manager.activateProfile(second.id)
    assertTrue(allowedResult is AppResult.Success)
    assertEquals(second.id, manager.getActiveProfile()?.id)
    advanceUntilIdle()
  }

  private class FakeLiveWebViewRegistry : LiveWebViewRegistry {
    val liveProfileIds = mutableSetOf<String>()
    override fun hasLiveWebViewsForProfile(profileId: String): Boolean = profileId in liveProfileIds
    override fun releaseProfileReferences(profileId: String) {
      liveProfileIds.remove(profileId)
    }
  }

  private class FakeCompatChecker(var supported: Boolean) : ProfileCompatibilityChecker {
    override fun checkCompatibility(): ProfileCompatibilityStatus =
      ProfileCompatibilityStatus(supported, if (supported) "Supported" else "Unsupported")

    override fun inspectWebKitCapabilities(context: Context): WebKitCapabilityReport =
      WebKitCapabilityReport("com.google.android.webview", "131", supported, true, true)
  }

  private class FakeProfileStoreAdapter(var supported: Boolean) : ProfileStoreAdapter {
    val storeProfiles = mutableSetOf("Default")
    override fun isMultiProfileSupported(): Boolean = supported
    override fun getOrCreateProfile(profileKey: String): Boolean {
      if (!supported) return false
      storeProfiles.add(profileKey)
      return true
    }
    override fun hasProfile(profileKey: String): Boolean = profileKey in storeProfiles
    override fun getAllProfileNames(): List<String> = storeProfiles.toList()
    override fun deleteProfile(profileKey: String): Boolean = storeProfiles.remove(profileKey)
    override fun assignProfileToWebView(webView: WebView, profileKey: String): Boolean = supported
    override fun getAssignedProfileName(webView: WebView): String? = null
  }

  private class InMemoryProfilePersistence : ProfilePersistenceRepository {
    private val map = linkedMapOf<String, BrowserProfileEntity>()
    private val flow = MutableStateFlow<List<BrowserProfileEntity>>(emptyList())

    override fun observeProfiles(): Flow<List<BrowserProfileEntity>> = flow
    override fun observeTabCountsByProfile(): Flow<Map<String, Int>> = flow.map { emptyMap() }

    override suspend fun ensureDefaultProfile(compatibilityStatus: String): BrowserProfileEntity {
      val existing = map.values.firstOrNull { it.isDefault } ?: map[RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID]
      if (existing != null) return map.values.firstOrNull { it.isActive } ?: existing
      val def = BrowserProfileEntity(
        id = RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID,
        profileName = "Default",
        profileKey = "Default",
        isDefault = true,
        isActive = true,
        createdAt = 100L,
        updatedAt = 100L,
        lastUsedAt = 100L,
        sessionStatus = "ACTIVE",
        compatibilityStatus = compatibilityStatus,
      )
      map[def.id] = def
      emit()
      return def
    }

    override suspend fun getAllProfiles(): List<BrowserProfileEntity> = map.values.toList()
    override suspend fun getProfileById(profileId: String): BrowserProfileEntity? = map[profileId]
    override suspend fun getProfileByName(profileName: String): BrowserProfileEntity? =
      map.values.firstOrNull { it.profileName.equals(profileName, ignoreCase = true) }
    override suspend fun getProfileByKey(profileKey: String): BrowserProfileEntity? =
      map.values.firstOrNull { it.profileKey == profileKey }
    override suspend fun getDefaultProfile(): BrowserProfileEntity? =
      map.values.firstOrNull { it.isDefault }
    override suspend fun getActiveProfile(): BrowserProfileEntity? =
      map.values.firstOrNull { it.isActive }
    override suspend fun saveProfile(profile: BrowserProfileEntity) {
      map[profile.id] = profile
      emit()
    }
    override suspend fun activateProfile(
      profileId: String,
      lastUsedAt: Long,
      activeStatus: String,
      idleStatus: String,
    ) {
      map.keys.toList().forEach { id ->
        val current = map[id]!!
        map[id] = if (id == profileId) {
          current.copy(isActive = true, lastUsedAt = lastUsedAt, updatedAt = lastUsedAt, sessionStatus = activeStatus)
        } else {
          current.copy(isActive = false, sessionStatus = idleStatus)
        }
      }
      emit()
    }
    override suspend fun updateAllCompatibilityStatuses(compatibilityStatus: String) {
      map.keys.toList().forEach { id ->
        map[id] = map[id]!!.copy(compatibilityStatus = compatibilityStatus)
      }
      emit()
    }
    override suspend fun deleteProfileAndAssociatedData(profileId: String): Boolean {
      val target = map[profileId] ?: return false
      if (target.isDefault) return false
      map.remove(profileId)
      emit()
      return true
    }

    private fun emit() {
      flow.value = map.values.toList()
    }
  }
}
