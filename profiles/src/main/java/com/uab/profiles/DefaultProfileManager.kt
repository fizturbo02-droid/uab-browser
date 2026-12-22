package com.uab.profiles

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.core.UabError
import com.uab.core.UserAgentMode
import com.uab.storage.entities.BrowserProfileEntity
import com.uab.storage.repository.ProfilePersistenceRepository
import com.uab.storage.repository.RoomBrowserPersistenceRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

object ProfileKeySanitizer {
  const val DEFAULT_WEBKIT_PROFILE_KEY = "Default"
  private val unsafeChars = Regex("[^a-z0-9_]")

  fun generateProfileKey(profileName: String, profileId: String): String {
    val slug = profileName.trim()
      .lowercase()
      .replace(' ', '_')
      .replace(unsafeChars, "")
      .take(20)
      .ifBlank { "profile" }
    val suffix = profileId.filter { it.isLetterOrDigit() }.lowercase().take(8)
    return "uab_p_${slug}_$suffix"
  }
}

class DefaultProfileManager(
  private val persistence: ProfilePersistenceRepository,
  private val profileStoreAdapter: ProfileStoreAdapter,
  private val compatibilityChecker: ProfileCompatibilityChecker,
  private val switchGuard: ProfileSwitchGuard,
  private val dispatchers: DispatcherProvider,
  private val liveWebViewRegistry: LiveWebViewRegistry? = null,
) : ProfileManager {
  private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
  private val mutationMutex = Mutex()

  private val _compatibilityStatus = MutableStateFlow(compatibilityChecker.checkCompatibility())
  override val compatibilityStatus: StateFlow<ProfileCompatibilityStatus> = _compatibilityStatus.asStateFlow()

  override val profiles: StateFlow<List<BrowserProfile>> =
    persistence.observeProfiles()
      .map { entities -> entities.map { it.toDomain() } }
      .stateIn(scope, SharingStarted.Eagerly, emptyList())

  override val activeProfile: StateFlow<BrowserProfile?> =
    profiles
      .map { list -> list.firstOrNull { it.isActive } ?: list.firstOrNull { it.isDefault } }
      .stateIn(scope, SharingStarted.Eagerly, null)

  override val tabCountsByProfile: StateFlow<Map<String, Int>> =
    persistence.observeTabCountsByProfile()
      .stateIn(scope, SharingStarted.Eagerly, emptyMap())

  private var initialized = false

  override suspend fun initialize() {
    mutationMutex.withLock {
      if (initialized) return
      val compat = checkCompatibility()
      val compatState = compat.toCompatibilityState()
      var active = persistence.ensureDefaultProfile(compatState.name)
      persistence.updateAllCompatibilityStatuses(compatState.name)
      if (!compat.multiProfileSupported && !active.isDefault) {
        // Safe fallback on unsupported devices: force back to Default single-profile mode.
        val defaultId = persistence.getDefaultProfile()?.id
          ?: RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID
        persistence.activateProfile(
          profileId = defaultId,
          lastUsedAt = System.currentTimeMillis(),
          activeStatus = ProfileSessionStatus.ACTIVE.name,
          idleStatus = ProfileSessionStatus.IDLE.name,
        )
        active = persistence.getProfileById(defaultId) ?: active
      }
      if (compat.multiProfileSupported) {
        withContext(dispatchers.main) {
          profileStoreAdapter.getOrCreateProfile(active.profileKey)
        }
      }
      initialized = true
    }
  }

  override suspend fun createProfile(
    profileName: String,
    description: String,
    avatarColor: Long,
    avatarIcon: ProfileAvatarIcon,
  ): AppResult<BrowserProfile> = mutationMutex.withLock {
    val compat = checkCompatibility()
    if (!compat.multiProfileSupported) {
      return@withLock AppResult.Failure(
        UabError.UnsupportedCapability(
          message = "Isolated multi-profile creation requires WebView MULTI_PROFILE support.",
          capability = "MULTI_PROFILE",
        )
      )
    }

    val cleanName = profileName.trim()
    if (cleanName.isBlank()) {
      return@withLock AppResult.Failure(UabError.Validation("Profile name cannot be empty."))
    }
    if (cleanName.length > 32) {
      return@withLock AppResult.Failure(UabError.Validation("Profile name must be 32 characters or fewer."))
    }
    if (persistence.getProfileByName(cleanName) != null) {
      return@withLock AppResult.Failure(UabError.Validation("A profile named \"$cleanName\" already exists."))
    }

    val id = UUID.randomUUID().toString()
    var key = ProfileKeySanitizer.generateProfileKey(cleanName, id)
    if (persistence.getProfileByKey(key) != null) {
      key = "${key}_${UUID.randomUUID().toString().take(4)}"
    }

    val createdInStore = withContext(dispatchers.main) {
      profileStoreAdapter.getOrCreateProfile(key)
    }
    if (!createdInStore) {
      return@withLock AppResult.Failure(
        UabError.Execution("Failed to provision WebKit ProfileStore directory for $cleanName.")
      )
    }

    val nextProfileNumber = (persistence.getMaxProfileNumber().coerceAtLeast(0)) + 1
    val now = System.currentTimeMillis()
    val entity = BrowserProfileEntity(
      id = id,
      profileName = cleanName,
      profileKey = key,
      description = description.trim(),
      avatarColor = avatarColor,
      avatarIcon = avatarIcon.name,
      userAgentMode = UserAgentMode.MOBILE.name,
      isDefault = false,
      isActive = false,
      createdAt = now,
      updatedAt = now,
      lastUsedAt = now,
      sessionStatus = ProfileSessionStatus.IDLE.name,
      compatibilityStatus = ProfileCompatibilityState.ISOLATED_SUPPORTED.name,
      profileNumber = nextProfileNumber,
    )
    persistence.saveProfile(entity)
    AppResult.Success(entity.toDomain())
  }

  override suspend fun getProfile(profileId: String): BrowserProfile? =
    persistence.getProfileById(profileId)?.toDomain()

  override suspend fun getProfileByNumber(profileNumber: Int): BrowserProfile? =
    persistence.getProfileByNumber(profileNumber)?.toDomain()

  override suspend fun getAllProfiles(): List<BrowserProfile> =
    persistence.getAllProfiles().map { it.toDomain() }

  override suspend fun updateProfile(
    profileId: String,
    profileName: String,
    description: String,
    avatarColor: Long,
    avatarIcon: ProfileAvatarIcon,
  ): AppResult<BrowserProfile> = mutationMutex.withLock {
    val existing = persistence.getProfileById(profileId)
      ?: return@withLock AppResult.Failure(UabError.Validation("Profile not found."))

    val cleanName = profileName.trim()
    if (cleanName.isBlank()) {
      return@withLock AppResult.Failure(UabError.Validation("Profile name cannot be empty."))
    }
    val duplicate = persistence.getProfileByName(cleanName)
    if (duplicate != null && duplicate.id != profileId) {
      return@withLock AppResult.Failure(UabError.Validation("Another profile is already named \"$cleanName\"."))
    }

    val updated = existing.copy(
      profileName = cleanName,
      description = description.trim(),
      avatarColor = avatarColor,
      avatarIcon = avatarIcon.name,
      updatedAt = System.currentTimeMillis(),
    )
    persistence.saveProfile(updated)
    AppResult.Success(updated.toDomain())
  }

  override suspend fun deleteProfile(profileId: String): AppResult<Unit> = mutationMutex.withLock {
    val target = persistence.getProfileById(profileId)
      ?: return@withLock AppResult.Failure(UabError.Validation("Profile not found."))

    if (target.isDefault) {
      return@withLock AppResult.Failure(UabError.Validation("The Default profile cannot be deleted."))
    }
    if (target.isActive) {
      return@withLock AppResult.Failure(UabError.Validation("Switch to another profile before deleting \"${target.profileName}\"."))
    }
    if (liveWebViewRegistry?.hasLiveWebViewsForProfile(profileId) == true) {
      return@withLock AppResult.Failure(
        UabError.Execution("Cannot delete profile while live WebViews still reference it.")
      )
    }

    liveWebViewRegistry?.releaseProfileReferences(profileId)

    if (checkCompatibility().multiProfileSupported) {
      val deletedFromStore = withContext(dispatchers.main) {
        profileStoreAdapter.deleteProfile(target.profileKey)
      }
      if (!deletedFromStore) {
        return@withLock AppResult.Failure(
          UabError.Execution("WebKit ProfileStore refused to delete \"${target.profileName}\".")
        )
      }
    }

    val deletedFromDb = persistence.deleteProfileAndAssociatedData(profileId)
    if (!deletedFromDb) {
      return@withLock AppResult.Failure(UabError.Storage("Failed to remove profile database records."))
    }
    AppResult.Success(Unit)
  }

  override suspend fun activateProfile(profileId: String): AppResult<BrowserProfile> = mutationMutex.withLock {
    val target = persistence.getProfileById(profileId)
      ?: return@withLock AppResult.Failure(UabError.Validation("Target profile does not exist."))

    val compat = checkCompatibility()
    if (!compat.multiProfileSupported && !target.isDefault) {
      return@withLock AppResult.Failure(
        UabError.UnsupportedCapability(
          message = "Cannot activate isolated profile without WebView MULTI_PROFILE support.",
          capability = "MULTI_PROFILE",
        )
      )
    }

    if (switchGuard.isAutomationRunning()) {
      val allowed = switchGuard.requestSafeSwitchPause()
      if (!allowed) {
        return@withLock AppResult.Failure(
          UabError.Execution(switchGuard.activeOperationReason() ?: "Automation is currently running.")
        )
      }
    }

    if (compat.multiProfileSupported) {
      val ensured = withContext(dispatchers.main) {
        profileStoreAdapter.getOrCreateProfile(target.profileKey)
      }
      if (!ensured) {
        return@withLock AppResult.Failure(
          UabError.Execution("Unable to initialize WebKit ProfileStore for ${target.profileName}.")
        )
      }
    }

    val now = System.currentTimeMillis()
    persistence.activateProfile(
      profileId = profileId,
      lastUsedAt = now,
      activeStatus = ProfileSessionStatus.ACTIVE.name,
      idleStatus = ProfileSessionStatus.IDLE.name,
    )
    switchGuard.setPageFormDirty(false)

    val updated = persistence.getProfileById(profileId) ?: target.copy(
      isActive = true,
      lastUsedAt = now,
      updatedAt = now,
      sessionStatus = ProfileSessionStatus.ACTIVE.name,
    )
    AppResult.Success(updated.toDomain())
  }

  override suspend fun getActiveProfile(): BrowserProfile? =
    persistence.getActiveProfile()?.toDomain()

  override fun checkCompatibility(): ProfileCompatibilityStatus {
    val status = compatibilityChecker.checkCompatibility()
    _compatibilityStatus.value = status
    return status
  }

  override suspend fun restoreProfileSession(profileId: String): AppResult<BrowserProfile> {
    val profile = persistence.getProfileById(profileId)
      ?: return AppResult.Failure(UabError.Validation("Profile not found."))
    val compat = checkCompatibility()
    if (compat.multiProfileSupported) {
      val ok = withContext(dispatchers.main) {
        profileStoreAdapter.getOrCreateProfile(profile.profileKey)
      }
      if (!ok) {
        return AppResult.Failure(UabError.Execution("Failed to restore WebKit profile storage."))
      }
    }
    return AppResult.Success(profile.toDomain())
  }

  override suspend fun getProfileSessionStatus(profileId: String): ProfileSessionStatus {
    val entity = persistence.getProfileById(profileId) ?: return ProfileSessionStatus.IDLE
    return ProfileSessionStatus.entries.firstOrNull { it.name == entity.sessionStatus }
      ?: ProfileSessionStatus.IDLE
  }

  private fun ProfileCompatibilityStatus.toCompatibilityState(): ProfileCompatibilityState =
    if (multiProfileSupported) {
      ProfileCompatibilityState.ISOLATED_SUPPORTED
    } else {
      ProfileCompatibilityState.SINGLE_PROFILE_FALLBACK
    }

  private fun BrowserProfileEntity.toDomain(): BrowserProfile =
    BrowserProfile(
      id = id,
      profileName = profileName,
      profileKey = profileKey,
      description = description,
      avatarColor = avatarColor,
      avatarIcon = ProfileAvatarIcon.entries.firstOrNull { it.name == avatarIcon } ?: ProfileAvatarIcon.PERSON,
      userAgentMode = UserAgentMode.entries.firstOrNull { it.name == userAgentMode } ?: UserAgentMode.MOBILE,
      isDefault = isDefault,
      isActive = isActive,
      createdAt = createdAt,
      updatedAt = updatedAt,
      lastUsedAt = lastUsedAt,
      sessionStatus = ProfileSessionStatus.entries.firstOrNull { it.name == sessionStatus }
        ?: ProfileSessionStatus.IDLE,
      compatibilityStatus = ProfileCompatibilityState.entries.firstOrNull { it.name == compatibilityStatus }
        ?: ProfileCompatibilityState.UNKNOWN,
      profileNumber = profileNumber.coerceAtLeast(1),
    )
}
