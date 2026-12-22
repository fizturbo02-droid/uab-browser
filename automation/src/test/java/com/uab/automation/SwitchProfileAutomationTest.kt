package com.uab.automation

import com.uab.conditions.ConditionDefinition
import com.uab.conditions.ConditionEngine
import com.uab.conditions.ConditionExpressionParser
import com.uab.conditions.ConditionNode
import com.uab.conditions.ConditionOperand
import com.uab.conditions.ConditionOperandType
import com.uab.conditions.ConditionOperator
import com.uab.conditions.ConditionValueType
import com.uab.conditions.LogicalOperator
import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.core.UabError
import com.uab.extraction.VariableDataType
import com.uab.extraction.VariableManager
import com.uab.extraction.VariableScope
import com.uab.inspector.DomInspectionFilter
import com.uab.inspector.DomInspectionResult
import com.uab.inspector.DomInspector
import com.uab.inspector.ElementSelectionResolution
import com.uab.inspector.ElementSelector
import com.uab.inspector.FormDirtyState
import com.uab.inspector.InspectedElement
import com.uab.inspector.InspectionLimits
import com.uab.inspector.InspectionMode
import com.uab.inspector.InspectorSessionState
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.inspector.RelativeNodeDirection
import com.uab.inspector.SelectorProbeEntry
import com.uab.inspector.SelectorType
import com.uab.inspector.SingleElementQuery
import com.uab.profiles.BrowserProfile
import com.uab.profiles.DefaultProfileSwitchGuard
import com.uab.profiles.ProfileAvatarIcon
import com.uab.profiles.ProfileCompatibilityStatus
import com.uab.profiles.ProfileManager
import com.uab.profiles.ProfileSessionStatus
import com.uab.recorder.ElementReidentifier
import com.uab.recorder.ProfileSwitchTargetMode
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionRepository
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecordingDraft
import com.uab.recorder.RecordingSessionStatus
import com.uab.storage.entities.ExtractionDefinitionEntity
import com.uab.storage.entities.ExtractionFieldEntity
import com.uab.storage.entities.ExtractionRecordEntity
import com.uab.storage.entities.ExtractionRunEntity
import com.uab.storage.entities.ExtractionVariableEntity
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.repository.ExtractionPersistenceRepository
import com.uab.storage.repository.RecordingPersistenceRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SwitchProfileAutomationTest {

  private val testDispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Default
    override val io: CoroutineDispatcher = Dispatchers.Default
    override val default: CoroutineDispatcher = Dispatchers.Default
  }

  private val fastConfig = AutomationExecutionConfig(
    timeoutPolicy = AutomationTimeoutPolicy(
      elementResolutionMillis = 2_500L,
      elementWaitMillis = 2_500L,
      standardActionMillis = 2_500L,
      pageNavigationMillis = 3_000L,
      pollIntervalMillis = 25L,
    ),
    retryPolicy = AutomationRetryPolicy(maxRetries = 0),
    smartRecognition = SmartRecognitionConfig(dynamicRenderRetries = 0),
  )

  @Test
  fun `conditional SWITCH_PROFILE skips switch when account is not depleted and stays on profile 1`() = runBlocking {
    val env = MultiProfileTestEnv(
      pageTexts = mutableMapOf(
        "p1" to "Credits remaining: 42",
        "p2" to "Credits remaining: 100",
        "p3" to "Credits remaining: 100",
      ),
    )

    val depletedCondition = buildPageTextContainsCondition("depleted")
    val draft = buildDraft(
      id = "rec_skip_switch",
      name = "Skip When Healthy",
      actions = listOf(
        step(
          seq = 1,
          recordingId = "rec_skip_switch",
          type = RecordedActionType.SWITCH_PROFILE,
          payload = RecordedActionPayload(
            targetProfileMode = ProfileSwitchTargetMode.NEXT_PROFILE.name,
            switchProfileWrapAround = true,
            conditionExpressionJson = ConditionExpressionParser.serializeDefinition(depletedCondition),
            conditionSummary = ConditionExpressionParser.formatSummary(depletedCondition.root),
          ),
        ),
        step(
          seq = 2,
          recordingId = "rec_skip_switch",
          type = RecordedActionType.NAVIGATE_URL,
          payload = RecordedActionPayload(navigateUrl = "https://example.com/work"),
        ),
      ),
    )

    val coordinator = env.buildCoordinator(listOf(draft))
    val startRes = coordinator.startRecordingExecution("rec_skip_switch", "p1", "t1", fastConfig)
    assertTrue("Expected start Success, got $startRes", startRes is AppResult.Success)

    val finalState = withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals("Failure: ${finalState.lastFailure}", AutomationExecutionStatus.COMPLETED, finalState.status)
    assertEquals("p1", env.activeProfileId)
    assertEquals(emptyList<String>(), env.switchHistory)
    assertEquals(listOf("p1" to "https://example.com/work"), env.navigationsByProfile)
    assertEquals(ActionExecutionStatus.SKIPPED, finalState.actionResults.first().status)
  }

  @Test
  fun `conditional SWITCH_PROFILE auto-switches N to N+1 when account is depleted and rotates from last profile back to 1`() = runBlocking {
    val env = MultiProfileTestEnv(
      pageTexts = mutableMapOf(
        "p1" to "Error: Account quota depleted!",
        "p2" to "Error: Account quota depleted!",
        "p3" to "Error: Account quota depleted!",
      ),
    )

    val depletedCondition = buildPageTextContainsCondition("depleted")
    val condJson = ConditionExpressionParser.serializeDefinition(depletedCondition)
    val condSummary = ConditionExpressionParser.formatSummary(depletedCondition.root)

    val draft = buildDraft(
      id = "rec_rotate_all",
      name = "Rotate Depleted Accounts",
      actions = listOf(
        // Start on #1 -> depleted -> switch to #2
        step(
          seq = 1,
          recordingId = "rec_rotate_all",
          type = RecordedActionType.SWITCH_PROFILE,
          payload = RecordedActionPayload(
            targetProfileMode = ProfileSwitchTargetMode.NEXT_PROFILE.name,
            switchProfileWrapAround = true,
            conditionExpressionJson = condJson,
            conditionSummary = condSummary,
          ),
        ),
        step(
          seq = 2,
          recordingId = "rec_rotate_all",
          type = RecordedActionType.NAVIGATE_URL,
          payload = RecordedActionPayload(navigateUrl = "https://example.com/on-profile-2"),
        ),
        // On #2 -> depleted -> switch to #3
        step(
          seq = 3,
          recordingId = "rec_rotate_all",
          type = RecordedActionType.SWITCH_PROFILE,
          payload = RecordedActionPayload(
            targetProfileMode = ProfileSwitchTargetMode.NEXT_PROFILE.name,
            switchProfileWrapAround = true,
            conditionExpressionJson = condJson,
            conditionSummary = condSummary,
          ),
        ),
        // On #3 -> depleted -> rotate wrap-around back to #1
        step(
          seq = 4,
          recordingId = "rec_rotate_all",
          type = RecordedActionType.SWITCH_PROFILE,
          payload = RecordedActionPayload(
            targetProfileMode = ProfileSwitchTargetMode.NEXT_PROFILE.name,
            switchProfileWrapAround = true,
            conditionExpressionJson = condJson,
            conditionSummary = condSummary,
          ),
        ),
        step(
          seq = 5,
          recordingId = "rec_rotate_all",
          type = RecordedActionType.NAVIGATE_URL,
          payload = RecordedActionPayload(navigateUrl = "https://example.com/back-on-profile-1"),
        ),
      ),
    )

    val coordinator = env.buildCoordinator(listOf(draft))
    val startRes = coordinator.startRecordingExecution("rec_rotate_all", "p1", "t1", fastConfig)
    assertTrue("Expected start Success, got $startRes", startRes is AppResult.Success)

    val finalState = withTimeout(8_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals("Failure: ${finalState.lastFailure}", AutomationExecutionStatus.COMPLETED, finalState.status)
    assertEquals(listOf("p2", "p3", "p1"), env.switchHistory)
    assertEquals("p1", env.activeProfileId)
    assertEquals(
      listOf(
        "p2" to "https://example.com/on-profile-2",
        "p1" to "https://example.com/back-on-profile-1",
      ),
      env.navigationsByProfile,
    )
  }

  @Test
  fun `SWITCH_PROFILE fails cleanly at last profile when rotation wrap-around is disabled`() = runBlocking {
    val env = MultiProfileTestEnv(initialProfileId = "p3")
    val draft = buildDraft(
      id = "rec_no_wrap",
      name = "No Wrap Around",
      profileId = "p3",
      actions = listOf(
        step(
          seq = 1,
          recordingId = "rec_no_wrap",
          type = RecordedActionType.SWITCH_PROFILE,
          payload = RecordedActionPayload(
            targetProfileMode = ProfileSwitchTargetMode.NEXT_PROFILE.name,
            switchProfileWrapAround = false,
          ),
        ),
      ),
    )

    val coordinator = env.buildCoordinator(listOf(draft))
    assertTrue(coordinator.startRecordingExecution("rec_no_wrap", "p3", "t3", fastConfig) is AppResult.Success)

    val finalState = withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.FAILED, finalState.status)
    assertTrue(
      "Expected wrap-around disabled message, got: ${finalState.lastFailure?.message}",
      finalState.lastFailure?.message?.contains("last profile", ignoreCase = true) == true,
    )
  }

  @Test
  fun `SWITCH_PROFILE supports specific profile number via variable and ACTIVE_PROFILE_NUMBER live condition`() = runBlocking {
    val env = MultiProfileTestEnv()
    val isProfile3Condition = ConditionDefinition(
      root = ConditionNode.Group(
        id = "g_prof",
        operator = LogicalOperator.AND,
        children = listOf(
          ConditionNode.Comparison(
            id = "c_prof",
            left = ConditionOperand(
              operandType = ConditionOperandType.ACTIVE_PROFILE_NUMBER,
              expectedValueType = ConditionValueType.NUMBER,
            ),
            operator = ConditionOperator.EQUALS,
            right = ConditionOperand(
              operandType = ConditionOperandType.LITERAL_NUMBER,
              literalValue = "3",
              expectedValueType = ConditionValueType.NUMBER,
            ),
          )
        ),
      ),
    )

    val draft = buildDraft(
      id = "rec_specific_n",
      name = "Jump To Specific N",
      actions = listOf(
        // Jump directly to profile #3 using {{target_n}} variable
        step(
          seq = 1,
          recordingId = "rec_specific_n",
          type = RecordedActionType.SWITCH_PROFILE,
          payload = RecordedActionPayload(
            targetProfileMode = ProfileSwitchTargetMode.SPECIFIC_NUMBER.name,
            targetProfileNumberExpression = "{{target_n}}",
          ),
        ),
        // Verify live ACTIVE_PROFILE_NUMBER == 3 triggers switch to profile #2
        step(
          seq = 2,
          recordingId = "rec_specific_n",
          type = RecordedActionType.SWITCH_PROFILE,
          payload = RecordedActionPayload(
            targetProfileMode = ProfileSwitchTargetMode.SPECIFIC_NUMBER.name,
            targetProfileNumber = 2,
            conditionExpressionJson = ConditionExpressionParser.serializeDefinition(isProfile3Condition),
            conditionSummary = ConditionExpressionParser.formatSummary(isProfile3Condition.root),
          ),
        ),
      ),
    )

    val coordinator = env.buildCoordinator(listOf(draft))
    env.variableManager.createVariable(
      name = "target_n",
      valueJson = "3",
      dataType = VariableDataType.NUMBER,
      scope = VariableScope.USER_DEFINED,
      profileId = "p1",
    )

    assertTrue(coordinator.startRecordingExecution("rec_specific_n", "p1", "t1", fastConfig) is AppResult.Success)
    val finalState = withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals("Failure: ${finalState.lastFailure}", AutomationExecutionStatus.COMPLETED, finalState.status)
    assertEquals(listOf("p3", "p2"), env.switchHistory)
    assertEquals("p2", env.activeProfileId)
  }

  @Test
  fun `SWITCH_PROFILE invokes tabWebViewEnsurer when target WebView is not yet mounted and succeeds`() = runBlocking {
    val env = MultiProfileTestEnv(
      initialProfileId = "p1",
      unmountedProfiles = mutableSetOf("p2"),
      ensureSucceeds = true,
    )
    val draft = buildDraft(
      id = "rec_ensure_wv",
      name = "Ensure Unmounted Profile WebView",
      actions = listOf(
        step(
          seq = 1,
          recordingId = "rec_ensure_wv",
          type = RecordedActionType.SWITCH_PROFILE,
          payload = RecordedActionPayload(
            targetProfileMode = ProfileSwitchTargetMode.SPECIFIC_NUMBER.name,
            targetProfileNumber = 2,
          ),
        ),
        step(
          seq = 2,
          recordingId = "rec_ensure_wv",
          type = RecordedActionType.NAVIGATE_URL,
          payload = RecordedActionPayload(navigateUrl = "https://flow.google.com/shared/tool/123"),
        ),
      ),
    )

    val coordinator = env.buildCoordinator(listOf(draft))
    assertTrue(coordinator.startRecordingExecution("rec_ensure_wv", "p1", "t1", fastConfig) is AppResult.Success)

    val finalState = withTimeout(5_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals("Failure: ${finalState.lastFailure}", AutomationExecutionStatus.COMPLETED, finalState.status)
    assertEquals(listOf("p2" to "t2"), env.ensuredRequests)
    assertEquals(listOf("p2"), env.switchHistory)
    assertEquals(2, finalState.successfulActionCount)
  }

  @Test
  fun `SWITCH_PROFILE timeout records failed step as FAILED so failedActionCount is 1 instead of 0`() = runBlocking {
    val env = MultiProfileTestEnv(
      initialProfileId = "p1",
      unmountedProfiles = mutableSetOf("p2"),
      ensureSucceeds = false,
    )
    val draft = buildDraft(
      id = "rec_switch_fail_count",
      name = "Switch Timeout Count",
      actions = listOf(
        step(
          seq = 1,
          recordingId = "rec_switch_fail_count",
          type = RecordedActionType.SWITCH_PROFILE,
          payload = RecordedActionPayload(
            targetProfileMode = ProfileSwitchTargetMode.SPECIFIC_NUMBER.name,
            targetProfileNumber = 2,
          ),
        ),
        step(
          seq = 2,
          recordingId = "rec_switch_fail_count",
          type = RecordedActionType.NAVIGATE_URL,
          payload = RecordedActionPayload(navigateUrl = "https://flow.google.com/shared/tool/123"),
        ),
      ),
    )

    val coordinator = env.buildCoordinator(listOf(draft))
    assertTrue(coordinator.startRecordingExecution("rec_switch_fail_count", "p1", "t1", fastConfig) is AppResult.Success)

    val finalState = withTimeout(6_000L) {
      coordinator.executionState.first { it.status.isTerminal() }
    }
    assertEquals(AutomationExecutionStatus.FAILED, finalState.status)
    assertEquals(AutomationFailureCategory.WEBVIEW_DESTROYED, finalState.lastFailure?.category)
    assertEquals(1, finalState.failedActionCount)
    assertEquals(1, finalState.cancelledActionCount)
    assertEquals(ActionExecutionStatus.FAILED, finalState.actionResults[0].status)
    assertEquals(ActionExecutionStatus.CANCELLED, finalState.actionResults[1].status)
  }

  private fun buildPageTextContainsCondition(needle: String): ConditionDefinition = ConditionDefinition(
    root = ConditionNode.Group(
      id = "grp_1",
      operator = LogicalOperator.AND,
      children = listOf(
        ConditionNode.Comparison(
          id = "cmp_1",
          left = ConditionOperand(
            operandType = ConditionOperandType.PAGE_TEXT,
            expectedValueType = ConditionValueType.STRING,
          ),
          operator = ConditionOperator.CONTAINS,
          right = ConditionOperand(
            operandType = ConditionOperandType.LITERAL_STRING,
            literalValue = needle,
            expectedValueType = ConditionValueType.STRING,
          ),
        )
      ),
    ),
  )

  private inner class MultiProfileTestEnv(
    private val initialProfileId: String = "p1",
    val pageTexts: MutableMap<String, String> = mutableMapOf(
      "p1" to "Profile 1 ready",
      "p2" to "Profile 2 ready",
      "p3" to "Profile 3 ready",
    ),
    val unmountedProfiles: MutableSet<String> = mutableSetOf(),
    val ensureSucceeds: Boolean = true,
  ) {
    val profiles = listOf(
      BrowserProfile(id = "p1", profileNumber = 1, profileName = "Default", profileKey = "Default", isDefault = true, isActive = initialProfileId == "p1"),
      BrowserProfile(id = "p2", profileNumber = 2, profileName = "Account 2", profileKey = "Account2", isDefault = false, isActive = initialProfileId == "p2"),
      BrowserProfile(id = "p3", profileNumber = 3, profileName = "Account 3", profileKey = "Account3", isDefault = false, isActive = initialProfileId == "p3"),
    )
    var activeProfileId: String = initialProfileId
    val switchHistory = mutableListOf<String>()
    val ensuredRequests = mutableListOf<Pair<String, String>>()
    val navigationsByProfile = mutableListOf<Pair<String, String>>()
    val variableManager = VariableManager(InMemoryExtractionPersistence())
    private val ports = mutableMapOf<String, FakePort>()
    private lateinit var coordinatorRef: AutomationExecutionCoordinator

    private fun tabIdFor(profileId: String): String = when (profileId) {
      "p1" -> "t1"
      "p2" -> "t2"
      else -> "t3"
    }

    suspend fun buildCoordinator(drafts: List<RecordingDraft>): AutomationExecutionCoordinator {
      val recordingRepo = RecordedActionRepository(InMemoryRecordingPersistence())
      drafts.forEach { assertTrue(recordingRepo.saveRecordingDraft(it) is AppResult.Success) }
      val execRepo = InMemoryExecutionRepo()
      val domInspector = NoOpDomInspector()
      val profileMgr = MultiFakeProfileManager(profiles, initialProfileId)
      val switchGuard = DefaultProfileSwitchGuard()
      val safetyGuard = AutomationSafetyGuard(profileMgr)
      val conditionEngine = ConditionEngine(variableManager = variableManager)

      profiles.forEach { p ->
        val tid = tabIdFor(p.id)
        ports[p.id] = FakePort(
          profileId = p.id,
          tabId = tid,
          webViewInstanceId = "wv_${p.id}",
          currentUrl = "https://example.com/${p.id}",
          pageTextProvider = { pageTexts[p.id].orEmpty() },
          onLoadUrl = { url ->
            navigationsByProfile += (p.id to url)
            this.currentUrl = url
            this.navigationGeneration += 1L
            coordinatorRef.onPageFinished(p.id, tid, url)
            true
          },
        )
      }

      val executor = AutomationActionExecutor(
        domInspector = domInspector,
        elementReidentifier = ElementReidentifier(domInspector),
        jsBridge = JavaScriptInspectionBridge(testDispatchers),
        safetyGuard = safetyGuard,
        variableManager = variableManager,
        conditionEngine = conditionEngine,
        activeProfileInfoProvider = { pid ->
          val p = profiles.firstOrNull { it.id == pid } ?: profiles.first()
          p.profileNumber to p.profileName
        },
      )
      val dispatcher = AutomationActionDispatcher(executor = executor, safetyGuard = safetyGuard)

      coordinatorRef = AutomationExecutionCoordinator(
        recordingRepository = recordingRepo,
        executionRepository = execRepo,
        safetyGuard = safetyGuard,
        dispatcher = dispatcher,
        domInspector = domInspector,
        switchGuard = switchGuard,
        dispatchers = testDispatchers,
        variableManager = variableManager,
        profileDirectoryProvider = {
          profiles.map { AutomationProfileInfo(it.id, it.profileNumber, it.profileName, it.isDefault) }
        },
        profileSwitcher = { targetProfileId ->
          // Verify coordinator released ProfileSwitchGuard before switching!
          if (switchGuard.isAutomationRunning()) {
            return@AutomationExecutionCoordinator AppResult.Failure(
              UabError.Execution("ProfileSwitchGuard was still locked during SWITCH_PROFILE.")
            )
          }
          val target = profiles.firstOrNull { it.id == targetProfileId }
            ?: return@AutomationExecutionCoordinator AppResult.Failure(UabError.Execution("Profile not found"))
          val oldProfile = activeProfileId
          val oldTab = tabIdFor(oldProfile)
          val newTab = tabIdFor(target.id)
          activeProfileId = target.id
          switchHistory += target.id
          profileMgr.setActive(target.id)
          // Simulate real BrowserEngine lifecycle callbacks fired during profile switch
          coordinatorRef.onTabDestroyed(oldProfile, oldTab)
          coordinatorRef.onActiveTargetChanged(target.id, newTab, ports[target.id]?.currentUrl)
          coordinatorRef.onProfileSwitched(oldProfile, target.id, newTab)
          AppResult.Success(
            AutomationProfileSwitchOutcome(
              profileId = target.id,
              profileNumber = target.profileNumber,
              profileName = target.profileName,
              activeTabId = newTab,
              activeTabUrl = ports[target.id]?.currentUrl.orEmpty(),
            )
          )
        },
        tabWebViewEnsurer = { profileId, tabId ->
          ensuredRequests += (profileId to tabId)
          if (ensureSucceeds) {
            unmountedProfiles.remove(profileId)
            true
          } else {
            false
          }
        },
      )
      coordinatorRef.attachPortProvider(object : AutomationPortProvider {
        override fun getExecutionPort(profileId: String, tabId: String): AutomationWebViewPort? {
          if (profileId in unmountedProfiles) return null
          val port = ports[profileId]
          return if (port != null && port.tabId == tabId) port else null
        }
      })
      coordinatorRef.onActiveTargetChanged(activeProfileId, tabIdFor(activeProfileId), ports[activeProfileId]?.currentUrl)
      return coordinatorRef
    }
  }

  private fun buildDraft(
    id: String,
    name: String,
    actions: List<RecordedActionRecord>,
    profileId: String = "p1",
  ): RecordingDraft = RecordingDraft(
    id = id,
    name = name,
    description = "",
    profileId = profileId,
    sourceTabId = if (profileId == "p3") "t3" else "t1",
    startUrl = "https://example.com/$profileId",
    startTimestampMillis = 1700000000L,
    endTimestampMillis = 1700001000L,
    status = RecordingSessionStatus.COMPLETED,
    actionCount = actions.size,
    createdAtMillis = 1700000000L,
    updatedAtMillis = 1700001000L,
    actions = actions,
  )

  private fun step(
    seq: Int,
    recordingId: String,
    type: RecordedActionType,
    payload: RecordedActionPayload,
  ): RecordedActionRecord = RecordedActionRecord(
    id = "${recordingId}_act_$seq",
    recordingId = recordingId,
    sequenceNumber = seq,
    actionType = type,
    description = type.displayName,
    payload = payload,
    target = RecordedTargetMetadata(),
    timestampMillis = 1700000000L + seq,
  )

  private class FakePort(
    override val profileId: String,
    override val tabId: String,
    override val webViewInstanceId: String,
    override var currentUrl: String,
    override var navigationGeneration: Long = 1L,
    override var isDestroyed: Boolean = false,
    override var isJavaScriptEnabled: Boolean = true,
    override var isLoading: Boolean = false,
    override val supportsNativeTap: Boolean = true,
    override val supportsNavigation: Boolean = true,
    private val pageTextProvider: () -> String,
    private val onLoadUrl: (FakePort.(String) -> Boolean),
  ) : AutomationWebViewPort {
    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      val escapedText = org.json.JSONObject.quote(pageTextProvider())
      val escapedUrl = org.json.JSONObject.quote(currentUrl)
      when {
        script.contains("innerText") || script.contains("textContent") -> {
          onResult("""{"ok":true,"visibleText":$escapedText,"title":"Test Page","url":$escapedUrl}""")
        }
        else -> onResult("""{"ok":true,"message":"OK"}""")
      }
    }

    override fun dispatchNativeTap(normalizedX: Float, normalizedY: Float, onResult: (Boolean) -> Unit) {
      onResult(true)
    }

    override fun loadUrl(url: String): Boolean = onLoadUrl.invoke(this, url)
  }

  private class MultiFakeProfileManager(
    initialProfiles: List<BrowserProfile>,
    initialActiveId: String,
  ) : ProfileManager {
    private val _profiles = MutableStateFlow(initialProfiles)
    private val _active = MutableStateFlow(initialProfiles.first { it.id == initialActiveId })
    private val compat = ProfileCompatibilityStatus(true, "Supported")
    override val profiles: StateFlow<List<BrowserProfile>> = _profiles
    override val activeProfile: StateFlow<BrowserProfile?> = _active
    override val compatibilityStatus: StateFlow<ProfileCompatibilityStatus> = MutableStateFlow(compat)
    override val tabCountsByProfile: StateFlow<Map<String, Int>> = MutableStateFlow(initialProfiles.associate { it.id to 1 })
    fun setActive(profileId: String) {
      _profiles.value = _profiles.value.map { it.copy(isActive = it.id == profileId) }
      _active.value = _profiles.value.first { it.id == profileId }
    }
    override suspend fun initialize() = Unit
    override suspend fun getAllProfiles(): List<BrowserProfile> = _profiles.value
    override suspend fun getProfile(profileId: String): BrowserProfile? = _profiles.value.firstOrNull { it.id == profileId }
    override suspend fun getActiveProfile(): BrowserProfile? = _active.value
    override suspend fun createProfile(profileName: String, description: String, avatarColor: Long, avatarIcon: ProfileAvatarIcon): AppResult<BrowserProfile> = error("unused")
    override suspend fun updateProfile(profileId: String, profileName: String, description: String, avatarColor: Long, avatarIcon: ProfileAvatarIcon): AppResult<BrowserProfile> = error("unused")
    override suspend fun deleteProfile(profileId: String): AppResult<Unit> = error("unused")
    override suspend fun activateProfile(profileId: String): AppResult<BrowserProfile> {
      setActive(profileId)
      return AppResult.Success(_active.value)
    }
    override fun checkCompatibility(): ProfileCompatibilityStatus = compat
    override suspend fun restoreProfileSession(profileId: String): AppResult<BrowserProfile> = AppResult.Success(_active.value)
    override suspend fun getProfileSessionStatus(profileId: String): ProfileSessionStatus = ProfileSessionStatus.ACTIVE
  }

  private class InMemoryRecordingPersistence : RecordingPersistenceRepository {
    private val sessions = MutableStateFlow<List<RecordingSessionEntity>>(emptyList())
    private val actions = MutableStateFlow<Map<String, List<RecordedActionEntity>>>(emptyMap())
    override fun observeAllSessions(): Flow<List<RecordingSessionEntity>> = sessions
    override fun observeSessionsForProfile(profileId: String): Flow<List<RecordingSessionEntity>> =
      sessions.map { list -> list.filter { it.profileId == profileId } }
    override fun observeSession(recordingId: String): Flow<RecordingSessionEntity?> =
      sessions.map { list -> list.firstOrNull { it.id == recordingId } }
    override fun observeActions(recordingId: String): Flow<List<RecordedActionEntity>> =
      actions.map { map -> map[recordingId].orEmpty().sortedBy { it.sequenceNumber } }
    override suspend fun getSession(recordingId: String): RecordingSessionEntity? =
      sessions.value.firstOrNull { it.id == recordingId }
    override suspend fun getActions(recordingId: String): List<RecordedActionEntity> =
      actions.value[recordingId].orEmpty().sortedBy { it.sequenceNumber }
    override suspend fun saveSessionWithActions(session: RecordingSessionEntity, actions: List<RecordedActionEntity>) {
      sessions.value = sessions.value.filterNot { it.id == session.id } + session
      this.actions.value = this.actions.value + (session.id to actions)
    }
    override suspend fun replaceActions(recordingId: String, actions: List<RecordedActionEntity>, updatedAtMillis: Long) {
      this.actions.value = this.actions.value + (recordingId to actions)
    }
    override suspend fun updateSessionMetadata(recordingId: String, name: String, description: String, updatedAtMillis: Long) = Unit
    override suspend fun updateSessionStartUrl(recordingId: String, startUrl: String, updatedAtMillis: Long) = Unit
    override suspend fun deleteSession(recordingId: String) = Unit
    override suspend fun deleteSessionsForProfile(profileId: String) = Unit
  }

  private class InMemoryExecutionRepo : AutomationExecutionRepository {
    val sessions = linkedMapOf<String, AutomationResult>()
    val actionResultsByExec = linkedMapOf<String, MutableList<AutomationActionResult>>()
    val diagnosticsByExec = linkedMapOf<String, MutableList<AutomationDiagnosticEntry>>()
    override fun observeAllExecutions(limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(sessions.values.toList())
    override fun observeExecutionsForRecording(recordingId: String, limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(emptyList())
    override fun observeExecutionsForProfile(profileId: String, limit: Int): Flow<List<AutomationResult>> = MutableStateFlow(emptyList())
    override fun observeActionResults(executionId: String): Flow<List<AutomationActionResult>> = MutableStateFlow(actionResultsByExec[executionId].orEmpty())
    override fun observeDiagnostics(executionId: String, limit: Int): Flow<List<AutomationDiagnosticEntry>> = MutableStateFlow(diagnosticsByExec[executionId].orEmpty())
    override suspend fun getExecutionWithResults(executionId: String): AutomationResult? = sessions[executionId]
    override suspend fun getDiagnostics(executionId: String, limit: Int): List<AutomationDiagnosticEntry> = diagnosticsByExec[executionId].orEmpty()
    override suspend fun saveExecutionSnapshot(result: AutomationResult) {
      sessions[result.executionId] = result
      actionResultsByExec[result.executionId] = result.actionResults.toMutableList()
    }
    override suspend fun saveActionResult(result: AutomationActionResult) {
      val list = actionResultsByExec.getOrPut(result.executionId) { mutableListOf() }
      list.removeAll { it.id == result.id }
      list.add(result)
    }
    override suspend fun recordDiagnostic(entry: AutomationDiagnosticEntry) {
      diagnosticsByExec.getOrPut(entry.executionId) { mutableListOf() }.add(entry)
    }
    override suspend fun deleteExecution(executionId: String) {
      sessions.remove(executionId)
      actionResultsByExec.remove(executionId)
      diagnosticsByExec.remove(executionId)
    }
  }

  private class InMemoryExtractionPersistence : ExtractionPersistenceRepository {
    private val defs = MutableStateFlow<List<ExtractionDefinitionEntity>>(emptyList())
    private val fields = MutableStateFlow<Map<String, List<ExtractionFieldEntity>>>(emptyMap())
    private val runs = MutableStateFlow<List<ExtractionRunEntity>>(emptyList())
    private val records = MutableStateFlow<Map<String, List<ExtractionRecordEntity>>>(emptyMap())
    private val vars = MutableStateFlow<List<ExtractionVariableEntity>>(emptyList())
    override fun observeAllDefinitions(): Flow<List<ExtractionDefinitionEntity>> = defs
    override fun observeDefinitionsForProfile(profileId: String): Flow<List<ExtractionDefinitionEntity>> = defs
    override suspend fun getDefinition(definitionId: String): ExtractionDefinitionEntity? = defs.value.firstOrNull { it.id == definitionId }
    override fun observeFields(definitionId: String): Flow<List<ExtractionFieldEntity>> = fields.map { it[definitionId].orEmpty() }
    override suspend fun getFields(definitionId: String): List<ExtractionFieldEntity> = fields.value[definitionId].orEmpty()
    override suspend fun saveDefinitionWithFields(definition: ExtractionDefinitionEntity, fields: List<ExtractionFieldEntity>) {
      defs.value = defs.value.filterNot { it.id == definition.id } + definition
      this.fields.value = this.fields.value + (definition.id to fields)
    }
    override suspend fun deleteDefinition(definitionId: String) = Unit
    override fun observeAllRuns(limit: Int): Flow<List<ExtractionRunEntity>> = runs
    override fun observeRunsForDefinition(definitionId: String, limit: Int): Flow<List<ExtractionRunEntity>> = runs
    override fun observeRunsForExecution(executionId: String): Flow<List<ExtractionRunEntity>> = runs
    override fun observeRunsForProfile(profileId: String, limit: Int): Flow<List<ExtractionRunEntity>> = runs
    override suspend fun getRun(runId: String): ExtractionRunEntity? = runs.value.firstOrNull { it.id == runId }
    override suspend fun getRecordsForRun(runId: String): List<ExtractionRecordEntity> = records.value[runId].orEmpty()
    override fun observeRecordsForRun(runId: String): Flow<List<ExtractionRecordEntity>> = records.map { it[runId].orEmpty() }
    override suspend fun saveRunWithRecords(run: ExtractionRunEntity, records: List<ExtractionRecordEntity>) {
      runs.value = runs.value.filterNot { it.id == run.id } + run
      this.records.value = this.records.value + (run.id to records)
    }
    override suspend fun deleteRun(runId: String) = Unit
    override fun observeAllUserDefinedVariables(): Flow<List<ExtractionVariableEntity>> = vars
    override fun observeUserDefinedVariables(profileId: String?): Flow<List<ExtractionVariableEntity>> = vars
    override fun observeExecutionVariables(executionId: String): Flow<List<ExtractionVariableEntity>> = vars.map { it.filter { v -> v.executionId == executionId } }
    override suspend fun getExecutionVariables(executionId: String): List<ExtractionVariableEntity> = vars.value.filter { it.executionId == executionId }
    override suspend fun getUserDefinedVariables(profileId: String?): List<ExtractionVariableEntity> =
      vars.value.filter { it.scope == VariableScope.USER_DEFINED.name && (profileId == null || it.profileId == null || it.profileId == profileId) }
    override suspend fun getUserDefinedVariableByName(name: String, profileId: String?): ExtractionVariableEntity? =
      vars.value.firstOrNull { it.scope == VariableScope.USER_DEFINED.name && it.name == name && it.profileId == profileId }
    override suspend fun getExecutionVariableByName(executionId: String, name: String): ExtractionVariableEntity? =
      vars.value.firstOrNull { it.executionId == executionId && it.name == name }
    override suspend fun upsertVariable(variable: ExtractionVariableEntity) {
      vars.value = vars.value.filterNot { it.id == variable.id } + variable
    }
    override suspend fun deleteVariable(variableId: String) {
      vars.value = vars.value.filterNot { it.id == variableId }
    }
    override suspend fun deleteVariablesForExecution(executionId: String) {
      vars.value = vars.value.filterNot { it.executionId == executionId }
    }
  }

  private class NoOpDomInspector : DomInspector {
    override val inspectedTree: Flow<List<InspectedElement>> = MutableStateFlow(emptyList())
    override val sessionState: StateFlow<InspectorSessionState> = MutableStateFlow(InspectorSessionState())
    override val formDirtyState: StateFlow<FormDirtyState> = MutableStateFlow(FormDirtyState())
    override suspend fun inspectCurrentPage(filter: DomInspectionFilter): AppResult<List<InspectedElement>> = AppResult.Success(emptyList())
    override suspend fun inspectPage(mode: InspectionMode, filter: DomInspectionFilter, limits: InspectionLimits, forceRefresh: Boolean): AppResult<DomInspectionResult> = error("unused")
    override suspend fun inspectSingleElement(query: SingleElementQuery, limits: InspectionLimits): AppResult<InspectedElement> = error("unused")
    override suspend fun inspectElementAtNormalizedPoint(normalizedX: Float, normalizedY: Float, limits: InspectionLimits): AppResult<ElementSelectionResolution> = error("unused")
    override suspend fun inspectRelativeElement(nodeId: String, direction: RelativeNodeDirection, childIndex: Int, limits: InspectionLimits): AppResult<ElementSelectionResolution> = error("unused")
    override suspend fun probeSelectors(selectors: List<ElementSelector>, frameId: String?, framePath: List<String>, timeoutMillis: Long): AppResult<List<SelectorProbeEntry>> = AppResult.Success(emptyList())
    override suspend fun highlightElement(selector: ElementSelector): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun highlightInspectedElement(element: InspectedElement): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun clearHighlights() = Unit
  }
}
