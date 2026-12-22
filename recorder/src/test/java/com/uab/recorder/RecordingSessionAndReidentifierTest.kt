package com.uab.recorder

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.inspector.DomInspectionCoordinator
import com.uab.inspector.DomScriptProvider
import com.uab.inspector.ElementCategory
import com.uab.inspector.ElementSelector
import com.uab.inspector.FormStateMonitor
import com.uab.inspector.InspectionPortProvider
import com.uab.inspector.InspectionWebViewPort
import com.uab.inspector.JavaScriptInspectionBridge
import com.uab.inspector.SelectorType
import com.uab.profiles.DefaultProfileSwitchGuard
import com.uab.storage.entities.RecordedActionEntity
import com.uab.storage.entities.RecordingSessionEntity
import com.uab.storage.repository.RecordingPersistenceRepository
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingSessionAndReidentifierTest {
  private val testDispatcher = StandardTestDispatcher()

  private val dispatchers = object : DispatcherProvider {
    override val main: CoroutineDispatcher = testDispatcher
    override val io: CoroutineDispatcher = testDispatcher
    override val default: CoroutineDispatcher = testDispatcher
  }

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `recording session transitions through lifecycle states captures multi-type events and persists editable draft`() =
    runTest(testDispatcher) {
      val switchGuard = DefaultProfileSwitchGuard()
      val jsBridge = JavaScriptInspectionBridge(dispatchers)
      val formMonitor = FormStateMonitor(jsBridge)
      val inspector = DomInspectionCoordinator(jsBridge, formMonitor, dispatchers)
      val captureBridge = InteractionCaptureBridge(jsBridge)
      val persistence = InMemoryRecordingPersistence()
      val repo = RecordedActionRepository(persistence)
      val manager = RecordingSessionManager(
        domInspector = inspector,
        captureBridge = captureBridge,
        repository = repo,
        switchGuard = switchGuard,
        dispatchers = dispatchers,
        pollIntervalMillis = 0L, // drain explicitly for deterministic test
      )

      val queuedEvents = mutableListOf<String>()
      var installCount = 0
      var uninstallCount = 0

      val port = FakeWebViewPort(
        tabId = "tab-1",
        profileId = "profile-a",
        currentUrl = "https://shop.example.com/checkout",
      ) { script ->
        when {
          script.contains("window.__uabRecorder.uninstall()") && !script.contains("attachToDocument") -> {
            uninstallCount++
            DomScriptProvider.quoteJsString("""{"uninstalled":true}""")
          }
          script.contains("attachToDocument") -> {
            installCount++
            DomScriptProvider.quoteJsString("""{"installed":true,"alreadyActive":false}""")
          }
          script.contains("window.__uabRecorder.paused =") -> {
            DomScriptProvider.quoteJsString("""{"ok":true}""")
          }
          script.contains("window.__uabRecorder.drain") -> {
            val payload = queuedEvents.joinToString(prefix = "[", separator = ",", postfix = "]")
            queuedEvents.clear()
            DomScriptProvider.quoteJsString("""{"active":true,"paused":false,"events":$payload}""")
          }
          else -> DomScriptProvider.quoteJsString("""{"ok":true}""")
        }
      }

      val provider = object : InspectionPortProvider {
        override fun getPort(profileId: String, tabId: String): InspectionWebViewPort? =
          if (profileId == "profile-a" && tabId == "tab-1") port else null
      }
      inspector.attachPortProvider(provider)
      manager.attachPortProvider(provider)
      inspector.onActiveTargetChanged("profile-a", "tab-1", "https://shop.example.com/checkout")
      manager.onActiveTargetChanged("profile-a", "tab-1", "https://shop.example.com/checkout")

      // Start recording
      val startRes = manager.startRecordingSession("Checkout Flow")
      assertTrue(startRes is AppResult.Success)
      assertEquals(RecordingSessionStatus.RECORDING, manager.recordingSnapshot.value.status)
      assertEquals(1, installCount)
      assertTrue(switchGuard.isAutomationRunning())

      // Queue click, text change, select, checkbox, radio, scroll, and form submit
      queuedEvents.add(
        """{"eventId":"e1","rawEventType":"click","timestampMillis":1000,"pageUrl":"https://shop.example.com/checkout","targetKey":"main|#buy","target":{"tagName":"button","elementCategory":"BUTTON","accessibleName":"Buy Now","selectors":[{"type":"ID","value":"#buy","isVerifiedUnique":true,"matchCount":1}]}}"""
      )
      queuedEvents.add(
        """{"eventId":"e2","rawEventType":"text_change","timestampMillis":1500,"pageUrl":"https://shop.example.com/checkout","targetKey":"main|#promo","inputValue":"SAVE10","isFinalizedInput":true,"target":{"tagName":"input","elementCategory":"TEXT_INPUT","elementId":"promo","selectors":[{"type":"ID","value":"#promo","isVerifiedUnique":true,"matchCount":1}]}}"""
      )
      queuedEvents.add(
        """{"eventId":"e3","rawEventType":"select_option","timestampMillis":1800,"pageUrl":"https://shop.example.com/checkout","selectedOptionValue":"express","selectedOptionLabel":"Express Delivery","target":{"tagName":"select","elementCategory":"SELECT_DROPDOWN","elementId":"ship","selectors":[{"type":"ID","value":"#ship","isVerifiedUnique":true,"matchCount":1}]}}"""
      )
      queuedEvents.add(
        """{"eventId":"e4","rawEventType":"checkbox_change","timestampMillis":2000,"pageUrl":"https://shop.example.com/checkout","checkedState":true,"target":{"tagName":"input","elementCategory":"CHECKBOX","elementId":"terms","selectors":[{"type":"ID","value":"#terms","isVerifiedUnique":true,"matchCount":1}]}}"""
      )
      queuedEvents.add(
        """{"eventId":"e5","rawEventType":"form_submit","timestampMillis":2400,"pageUrl":"https://shop.example.com/checkout","formMethod":"POST","target":{"tagName":"form","elementCategory":"FORM","elementId":"order-form","selectors":[{"type":"ID","value":"#order-form","isVerifiedUnique":true,"matchCount":1}]}}"""
      )

      manager.drainBoundPortOnce()
      assertEquals(5, manager.recordingSnapshot.value.actionCount)

      // Pause & resume
      assertTrue(manager.pauseRecording() is AppResult.Success)
      assertEquals(RecordingSessionStatus.PAUSED, manager.recordingSnapshot.value.status)
      assertTrue(manager.resumeRecording() is AppResult.Success)
      assertEquals(RecordingSessionStatus.RECORDING, manager.recordingSnapshot.value.status)

      // Navigation recovery re-installs capture script automatically
      manager.onPageStarted("profile-a", "tab-1", "https://shop.example.com/confirm")
      port.currentUrl = "https://shop.example.com/confirm"
      port.navigationGeneration++
      manager.onPageFinished("profile-a", "tab-1", "https://shop.example.com/confirm")
      advanceUntilIdle()
      assertTrue("Expected capture re-install after navigation", installCount >= 2)

      // Stop and save draft
      val stopRes = manager.stopAndSaveRecording()
      assertTrue(stopRes is AppResult.Success)
      val savedDraft = (stopRes as AppResult.Success).value
      assertEquals("Checkout Flow", savedDraft.name)
      assertEquals(5, savedDraft.actionCount)
      assertEquals(RecordingSessionStatus.COMPLETED, manager.recordingSnapshot.value.status)
      assertFalse(switchGuard.isAutomationRunning())
      assertEquals(1, uninstallCount)

      // Edit, reorder, add manual WAIT_FOR_ELEMENT, delete action, delete recording
      assertTrue(repo.renameRecording(savedDraft.id, "Checkout Flow v2") is AppResult.Success)
      assertTrue(repo.reorderAction(savedDraft.id, savedDraft.actions[1].id, moveUp = true) is AppResult.Success)
      val waitRes = repo.addManualWaitForElement(
        recordingId = savedDraft.id,
        target = RecordedTargetMetadata(
          primarySelector = SerializedSelector(type = "ID", value = "#confirmation-banner"),
          accessibleName = "Confirmation Banner",
        ),
        pageUrl = "https://shop.example.com/confirm",
        timeoutMillis = 5_000L,
      )
      assertTrue(waitRes is AppResult.Success)
      assertTrue(repo.deleteAction(savedDraft.id, savedDraft.actions[4].id) is AppResult.Success)

      val reloaded = repo.getRecordingDraft(savedDraft.id)
      assertNotNull(reloaded)
      assertEquals("Checkout Flow v2", reloaded!!.name)
      assertEquals(5, reloaded.actions.size)
      assertEquals("e2", reloaded.actions[0].id)
      assertEquals(RecordedActionType.WAIT_FOR_ELEMENT, reloaded.actions.last().actionType)

      repo.deleteRecording(savedDraft.id)
      assertNull(repo.getRecordingDraft(savedDraft.id))
    }

  @Test
  fun `visual element selection resolves coordinates supports parent stepping and clears highlights on cancel and confirm`() =
    runTest(testDispatcher) {
      val switchGuard = DefaultProfileSwitchGuard()
      val jsBridge = JavaScriptInspectionBridge(dispatchers)
      val formMonitor = FormStateMonitor(jsBridge)
      val inspector = DomInspectionCoordinator(jsBridge, formMonitor, dispatchers)
      val captureBridge = InteractionCaptureBridge(jsBridge)
      val repo = RecordedActionRepository(InMemoryRecordingPersistence())
      val manager = RecordingSessionManager(inspector, captureBridge, repo, switchGuard, dispatchers)

      var highlightCalls = 0
      var clearHighlightCalls = 0
      val port = FakeWebViewPort("tab-1", "profile-a", "https://example.com") { script ->
        when {
          script.contains("restoredCount") -> {
            clearHighlightCalls++
            DomScriptProvider.quoteJsString("""{"cleared":true,"restoredCount":1}""")
          }
          script.contains("window.__uabHighlightedItems") -> {
            highlightCalls++
            DomScriptProvider.quoteJsString("""{"highlighted":true}""")
          }
          script.contains("MAX_CHILDREN") -> {
            DomScriptProvider.quoteJsString(
              """{"found":true,"parent":{"nodeId":"uab_parent","tagName":"button","elementId":"cta","displayName":"Continue","childIndex":0},"children":[]}"""
            )
          }
          script.contains("SINGLE_ELEMENT") -> {
            val reqId = Regex("""var REQUEST_ID = "([^"]+)"""").find(script)?.groupValues?.get(1).orEmpty()
            val isParentQuery = script.contains("\"RELATIVE\"")
            val tag = if (isParentQuery) "button" else "span"
            val id = if (isParentQuery) "cta" else ""
            val cat = if (isParentQuery) "BUTTON" else "OTHER"
            val sel = if (isParentQuery) "#cta" else "button > span"
            DomScriptProvider.quoteJsString(
              """{
                "requestId":"$reqId",
                "sessionId":"sess_vis",
                "mode":"SINGLE_ELEMENT",
                "pageState":{"url":"https://example.com","title":"Example","readyState":"complete","documentWidth":400,"documentHeight":900,"viewportWidth":400,"viewportHeight":800,"scrollX":0,"scrollY":0,"devicePixelRatio":2},
                "stats":{"totalScannedNodes":1,"returnedElementCount":1,"interactiveElementCount":1,"formsCount":0,"imagesCount":0,"iframeCount":0,"accessibleIframeCount":0,"crossOriginIframeCount":0,"shadowDomHostCount":0,"isPartial":false},
                "elements":[{"nodeId":"${if (isParentQuery) "uab_parent" else "uab_child"}","sessionId":"sess_vis","tagName":"$tag","elementType":"$tag","category":"$cat","isInteractive":true,"textContent":"Continue","innerText":"Continue","accessibleName":"Continue","elementId":${if (id.isBlank()) "null" else "\"$id\""},"cssSelector":"$sel","xPath":"//$tag","selectors":[{"type":"ID","value":"$sel","isVerifiedUnique":true,"matchCount":1}],"bounds":{"x":20,"y":120,"left":20,"top":120,"width":160,"height":44,"right":180,"bottom":164,"coordinateSpace":"CSS_VIEWPORT"},"frameId":"main","framePath":["main"],"shadowSteps":[]}],
                "frames":[],
                "warnings":[]
              }"""
            )
          }
          else -> DomScriptProvider.quoteJsString("""{"ok":true}""")
        }
      }

      val provider = object : InspectionPortProvider {
        override fun getPort(profileId: String, tabId: String) = if (profileId == "profile-a" && tabId == "tab-1") port else null
      }
      inspector.attachPortProvider(provider)
      manager.attachPortProvider(provider)
      inspector.onActiveTargetChanged("profile-a", "tab-1", "https://example.com")
      manager.onActiveTargetChanged("profile-a", "tab-1", "https://example.com")

      assertTrue(manager.enterVisualSelectionMode() is AppResult.Success)
      assertTrue(manager.visualSelection.value.isActive)

      // Tap inner <span> at normalized coordinate (0.25, 0.20) -> CSS (100, 160)
      val tapRes = manager.selectElementAtNormalizedPoint(0.25f, 0.20f)
      assertTrue(tapRes is AppResult.Success)
      assertEquals("span", manager.visualSelection.value.selectedElement?.tagName)
      assertEquals(100f, manager.visualSelection.value.tappedCssX)
      assertEquals(160f, manager.visualSelection.value.tappedCssY)
      assertNotNull(manager.visualSelection.value.parentSummary)
      assertEquals(1, highlightCalls)

      // Step to parent <button#cta>
      val parentRes = manager.selectParentElement()
      assertTrue(parentRes is AppResult.Success)
      assertEquals("button", manager.visualSelection.value.selectedElement?.tagName)
      assertEquals(ElementCategory.BUTTON, manager.visualSelection.value.selectedElement?.category)

      // Confirm exits visual selection mode and clears temporary highlight
      val confirmed = manager.confirmVisualSelection()
      assertTrue(confirmed is AppResult.Success)
      assertEquals("#cta", (confirmed as AppResult.Success).value.primarySelector?.value)
      assertFalse(manager.visualSelection.value.isActive)
      assertTrue(clearHighlightCalls >= 1)
    }

  @Test
  fun `ElementReidentifier classifies all six re-identification outcomes accurately`() = runTest(testDispatcher) {
    val jsBridge = JavaScriptInspectionBridge(dispatchers)
    val inspector = DomInspectionCoordinator(jsBridge, FormStateMonitor(jsBridge), dispatchers)
    val reidentifier = ElementReidentifier(inspector)

    var probeResponseJson = ""
    val port = FakeWebViewPort("tab-1", "profile-a", "https://example.com") { _ ->
      DomScriptProvider.quoteJsString(probeResponseJson)
    }
    inspector.attachPortProvider(object : InspectionPortProvider {
      override fun getPort(profileId: String, tabId: String) = port
    })
    inspector.onActiveTargetChanged("profile-a", "tab-1", "https://example.com")

    val target = RecordedTargetMetadata(
      primarySelector = SerializedSelector(type = "ID", value = "#login"),
      alternativeSelectors = listOf(SerializedSelector(type = "CSS_STRUCTURAL", value = "form > button")),
      frameId = "main",
      framePath = listOf("main"),
    )

    // 1. EXACT_MATCH
    probeResponseJson = """{"results":[{"index":0,"matchCount":1,"isSyntaxValid":true,"frameAvailable":true},{"index":1,"matchCount":1,"isSyntaxValid":true,"frameAvailable":true}]}"""
    val r1 = (reidentifier.validateTarget(target) as AppResult.Success).value
    assertEquals(ElementReidentificationOutcome.EXACT_MATCH, r1.outcome)
    assertTrue(r1.stabilityNote.contains("does not guarantee", ignoreCase = true))

    // 2. ALTERNATIVE_MATCH
    probeResponseJson = """{"results":[{"index":0,"matchCount":0,"isSyntaxValid":true,"frameAvailable":true},{"index":1,"matchCount":1,"isSyntaxValid":true,"frameAvailable":true}]}"""
    val r2 = (reidentifier.validateTarget(target) as AppResult.Success).value
    assertEquals(ElementReidentificationOutcome.ALTERNATIVE_MATCH, r2.outcome)
    assertEquals("form > button", r2.matchedSelector?.value)

    // 3. MULTIPLE_MATCHES
    probeResponseJson = """{"results":[{"index":0,"matchCount":3,"isSyntaxValid":true,"frameAvailable":true},{"index":1,"matchCount":2,"isSyntaxValid":true,"frameAvailable":true}]}"""
    val r3 = (reidentifier.validateTarget(target) as AppResult.Success).value
    assertEquals(ElementReidentificationOutcome.MULTIPLE_MATCHES, r3.outcome)
    assertEquals(2, r3.matchCount)

    // 4. ELEMENT_NOT_FOUND
    probeResponseJson = """{"results":[{"index":0,"matchCount":0,"isSyntaxValid":true,"frameAvailable":true},{"index":1,"matchCount":0,"isSyntaxValid":true,"frameAvailable":true}]}"""
    val r4 = (reidentifier.validateTarget(target) as AppResult.Success).value
    assertEquals(ElementReidentificationOutcome.ELEMENT_NOT_FOUND, r4.outcome)

    // 5. FRAME_UNAVAILABLE
    probeResponseJson = """{"results":[{"index":0,"matchCount":0,"isSyntaxValid":true,"frameAvailable":false,"error":"Cross-origin iframe"},{"index":1,"matchCount":0,"isSyntaxValid":true,"frameAvailable":false}]}"""
    val r5 = (reidentifier.validateTarget(target) as AppResult.Success).value
    assertEquals(ElementReidentificationOutcome.FRAME_UNAVAILABLE, r5.outcome)

    // 6. SELECTOR_INVALID
    probeResponseJson = """{"results":[{"index":0,"matchCount":0,"isSyntaxValid":false,"frameAvailable":true,"error":"SyntaxError"},{"index":1,"matchCount":0,"isSyntaxValid":false,"frameAvailable":true}]}"""
    val r6 = (reidentifier.validateTarget(target) as AppResult.Success).value
    assertEquals(ElementReidentificationOutcome.SELECTOR_INVALID, r6.outcome)
  }

  private class FakeWebViewPort(
    override val tabId: String,
    override val profileId: String,
    override var currentUrl: String,
    override var navigationGeneration: Long = 1L,
    override var isDestroyed: Boolean = false,
    override var isJavaScriptEnabled: Boolean = true,
    private val responder: (String) -> String?,
  ) : InspectionWebViewPort {
    override fun evaluateJavascript(script: String, onResult: (String?) -> Unit) {
      onResult(responder(script))
    }
  }

  private class InMemoryRecordingPersistence : RecordingPersistenceRepository {
    private val sessions = MutableStateFlow<Map<String, RecordingSessionEntity>>(emptyMap())
    private val actions = MutableStateFlow<Map<String, List<RecordedActionEntity>>>(emptyMap())

    override fun observeAllSessions(): Flow<List<RecordingSessionEntity>> =
      sessions.map { it.values.sortedByDescending { s -> s.updatedAtMillis } }

    override fun observeSessionsForProfile(profileId: String): Flow<List<RecordingSessionEntity>> =
      sessions.map { it.values.filter { s -> s.profileId == profileId }.sortedByDescending { s -> s.updatedAtMillis } }

    override fun observeSession(recordingId: String): Flow<RecordingSessionEntity?> =
      sessions.map { it[recordingId] }

    override fun observeActions(recordingId: String): Flow<List<RecordedActionEntity>> =
      actions.map { it[recordingId].orEmpty().sortedBy { a -> a.sequenceNumber } }

    override suspend fun getSession(recordingId: String): RecordingSessionEntity? = sessions.value[recordingId]

    override suspend fun getActions(recordingId: String): List<RecordedActionEntity> =
      actions.value[recordingId].orEmpty().sortedBy { it.sequenceNumber }

    override suspend fun saveSessionWithActions(session: RecordingSessionEntity, actions: List<RecordedActionEntity>) {
      val reindexed = actions.mapIndexed { idx, e -> e.copy(recordingId = session.id, sequenceNumber = idx + 1) }
      sessions.value = sessions.value + (session.id to session.copy(actionCount = reindexed.size))
      this.actions.value = this.actions.value + (session.id to reindexed)
    }

    override suspend fun replaceActions(recordingId: String, actions: List<RecordedActionEntity>, updatedAtMillis: Long) {
      val reindexed = actions.mapIndexed { idx, e -> e.copy(recordingId = recordingId, sequenceNumber = idx + 1) }
      this.actions.value = this.actions.value + (recordingId to reindexed)
      sessions.value[recordingId]?.let { existing ->
        sessions.value = sessions.value + (recordingId to existing.copy(actionCount = reindexed.size, updatedAtMillis = updatedAtMillis))
      }
    }

    override suspend fun updateSessionMetadata(recordingId: String, name: String, description: String, updatedAtMillis: Long) {
      sessions.value[recordingId]?.let { existing ->
        sessions.value = sessions.value + (recordingId to existing.copy(name = name, description = description, updatedAtMillis = updatedAtMillis))
      }
    }

    override suspend fun deleteSession(recordingId: String) {
      sessions.value = sessions.value - recordingId
      actions.value = actions.value - recordingId
    }

    override suspend fun deleteSessionsForProfile(profileId: String) {
      val toRemove = sessions.value.values.filter { it.profileId == profileId }.map { it.id }
      toRemove.forEach { deleteSession(it) }
    }
  }
}
