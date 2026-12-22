package com.uab.inspector

import com.uab.core.AppResult
import com.uab.core.DispatcherProvider
import com.uab.core.UabError
import com.uab.core.UrlNormalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates safe, session-isolated DOM inspection, visual highlight preview, and form dirty-state
 * monitoring across browser tabs and profiles.
 */
class DomInspectionCoordinator(
  private val bridge: JavaScriptInspectionBridge,
  private val formStateMonitor: FormStateMonitor,
  private val dispatchers: DispatcherProvider,
) : DomInspector, InspectionPortProvider {

  private data class CacheKey(
    val sessionKey: InspectionSessionKey,
    val navigationGeneration: Long,
    val mode: InspectionMode,
    val includeHidden: Boolean,
    val includeIframes: Boolean,
    val includeShadowDom: Boolean,
    val maxElements: Int,
  )

  private val scope = CoroutineScope(SupervisorJob() + dispatchers.default)

  @Volatile
  private var portProvider: InspectionPortProvider? = null

  @Volatile
  private var activeProfileId: String = ""

  @Volatile
  private var activeTabId: String? = null

  @Volatile
  private var activeTabUrl: String = UrlNormalizer.INTERNAL_HOME_URL

  private val sessionMutexes = ConcurrentHashMap<InspectionSessionKey, Mutex>()
  private val sessionStates = ConcurrentHashMap<InspectionSessionKey, InspectorSessionState>()
  private val sessionIds = ConcurrentHashMap<InspectionSessionKey, String>()
  private val resultCache = ConcurrentHashMap<CacheKey, DomInspectionResult>()

  private var debouncedFormCheckJob: Job? = null

  private val _sessionState = MutableStateFlow(InspectorSessionState())
  override val sessionState: StateFlow<InspectorSessionState> = _sessionState.asStateFlow()

  override val inspectedTree: Flow<List<InspectedElement>> =
    _sessionState.map { it.lastResult?.elements.orEmpty() }

  override val formDirtyState: StateFlow<FormDirtyState> = formStateMonitor.activeFormDirtyState

  fun attachPortProvider(provider: InspectionPortProvider) {
    portProvider = provider
  }

  fun detachPortProvider(provider: InspectionPortProvider) {
    if (portProvider === provider) {
      portProvider = null
    }
  }

  override fun getPort(profileId: String, tabId: String): InspectionWebViewPort? =
    portProvider?.getPort(profileId, tabId)

  fun onActiveTargetChanged(profileId: String, tabId: String?, url: String?) {
    activeProfileId = profileId
    activeTabId = tabId
    activeTabUrl = url ?: UrlNormalizer.INTERNAL_HOME_URL

    val key = tabId?.let { InspectionSessionKey(profileId, it) }
    formStateMonitor.setActiveSession(key)

    val existing = key?.let { sessionStates[it] } ?: InspectorSessionState(
      sessionKey = key,
      formDirtyState = formStateMonitor.activeFormDirtyState.value,
    )
    _sessionState.value = existing.copy(formDirtyState = formStateMonitor.activeFormDirtyState.value)
  }

  fun onPageStarted(profileId: String, tabId: String, url: String) {
    val key = InspectionSessionKey(profileId, tabId)
    invalidateSessionCache(key)
    sessionIds.remove(key)
    formStateMonitor.resetForNavigation(profileId, tabId, url)

    if (activeProfileId == profileId && activeTabId == tabId) {
      activeTabUrl = url
    }

    val resetState = InspectorSessionState(
      sessionKey = key,
      status = InspectionExecutionStatus.IDLE,
      lastResult = null,
      highlightedElementId = null,
      highlightedSelector = null,
      formDirtyState = formStateMonitor.getDirtyState(profileId, tabId),
      errorMessage = null,
    )
    updateSessionState(key, resetState)
  }

  fun onPageFinished(profileId: String, tabId: String, url: String) {
    if (activeProfileId == profileId && activeTabId == tabId) {
      activeTabUrl = url
    }
    if (url.isBlank() || url == UrlNormalizer.INTERNAL_HOME_URL || url == "about:blank") {
      formStateMonitor.resetForNavigation(profileId, tabId, url)
      return
    }
    scope.launch {
      val port = portProvider?.getPort(profileId, tabId) ?: return@launch
      if (port.isDestroyed || !port.isJavaScriptEnabled) return@launch
      val installed = formStateMonitor.installMonitor(port)
      if (installed) {
        val state = formStateMonitor.refreshDirtyState(port)
        syncFormStateIntoSession(InspectionSessionKey(profileId, tabId), state)
      }
    }
  }

  fun onUserInteractionHint(profileId: String, tabId: String) {
    if (activeProfileId != profileId || activeTabId != tabId) return
    debouncedFormCheckJob?.cancel()
    debouncedFormCheckJob = scope.launch {
      delay(350L)
      refreshFormDirtyState(profileId, tabId)
    }
  }

  suspend fun refreshActiveFormDirtyState(): FormDirtyState {
    val profileId = activeProfileId
    val tabId = activeTabId ?: return FormDirtyState(profileId = profileId, isDirty = false)
    return refreshFormDirtyState(profileId, tabId)
  }

  suspend fun refreshFormDirtyState(profileId: String, tabId: String): FormDirtyState {
    val key = InspectionSessionKey(profileId, tabId)
    val port = portProvider?.getPort(profileId, tabId)
    if (port == null || port.isDestroyed || !port.isJavaScriptEnabled) {
      return formStateMonitor.getDirtyState(profileId, tabId)
    }
    val url = port.currentUrl
    if (url.isBlank() || url == UrlNormalizer.INTERNAL_HOME_URL || url == "about:blank") {
      formStateMonitor.resetForNavigation(profileId, tabId, url)
      return formStateMonitor.getDirtyState(profileId, tabId)
    }
    val state = formStateMonitor.refreshDirtyState(port)
    syncFormStateIntoSession(key, state)
    return state
  }

  fun onTabDestroyed(profileId: String, tabId: String) {
    val key = InspectionSessionKey(profileId, tabId)
    invalidateSessionCache(key)
    sessionStates.remove(key)
    sessionIds.remove(key)
    sessionMutexes.remove(key)
    formStateMonitor.clearTab(profileId, tabId)

    if (activeProfileId == profileId && activeTabId == tabId) {
      _sessionState.value = InspectorSessionState(
        sessionKey = null,
        status = InspectionExecutionStatus.IDLE,
        formDirtyState = formStateMonitor.activeFormDirtyState.value,
      )
    }
  }

  fun onProfileSwitched(oldProfileId: String, newProfileId: String, newTabId: String? = null) {
    debouncedFormCheckJob?.cancel()
    val keysToClear = sessionStates.keys.filter { it.profileId == oldProfileId }
    keysToClear.forEach { key ->
      invalidateSessionCache(key)
      sessionStates.remove(key)
      sessionIds.remove(key)
      sessionMutexes.remove(key)
    }
    formStateMonitor.clearProfile(oldProfileId)

    activeProfileId = newProfileId
    activeTabId = newTabId
    val newKey = newTabId?.let { InspectionSessionKey(newProfileId, it) }
    formStateMonitor.setActiveSession(newKey)
    _sessionState.value = newKey?.let { sessionStates[it] } ?: InspectorSessionState(
      sessionKey = newKey,
      status = InspectionExecutionStatus.IDLE,
      formDirtyState = formStateMonitor.activeFormDirtyState.value,
    )
  }

  override suspend fun inspectCurrentPage(filter: DomInspectionFilter): AppResult<List<InspectedElement>> =
    when (val res = inspectPage(mode = InspectionMode.FULL_PAGE, filter = filter)) {
      is AppResult.Success -> AppResult.Success(applyFilter(res.value.elements, filter))
      is AppResult.Failure -> res
    }

  override suspend fun inspectPage(
    mode: InspectionMode,
    filter: DomInspectionFilter,
    limits: InspectionLimits,
    forceRefresh: Boolean,
  ): AppResult<DomInspectionResult> {
    val resolved = resolveActivePort()
    if (resolved is AppResult.Failure) {
      publishActiveError(resolved.error.message)
      return resolved
    }
    val (key, port) = (resolved as AppResult.Success).value
    val mutex = sessionMutexes.computeIfAbsent(key) { Mutex() }

    return mutex.withLock {
      val currentGen = port.navigationGeneration
      val cacheKey = CacheKey(
        sessionKey = key,
        navigationGeneration = currentGen,
        mode = mode,
        includeHidden = filter.includeHidden,
        includeIframes = filter.includeIframes,
        includeShadowDom = filter.includeShadowDom,
        maxElements = limits.maxElements,
      )

      if (!forceRefresh) {
        val cached = resultCache[cacheKey]
        if (cached != null && !port.isDestroyed && port.navigationGeneration == currentGen) {
          val cachedResult = cached.copy(fromCache = true)
          val updated = currentStateFor(key).copy(
            sessionKey = key,
            status = if (cachedResult.stats.isPartial) InspectionExecutionStatus.PARTIAL else InspectionExecutionStatus.SUCCESS,
            lastResult = cachedResult,
            errorMessage = null,
          )
          updateSessionState(key, updated)
          return@withLock AppResult.Success(cachedResult)
        }
      }

      updateSessionState(
        key,
        currentStateFor(key).copy(
          sessionKey = key,
          status = InspectionExecutionStatus.INSPECTING,
          errorMessage = null,
        ),
      )

      val requestId = UUID.randomUUID().toString()
      val sessionId = sessionIds.computeIfAbsent(key) { "sess_${UUID.randomUUID().toString().take(12)}" }
      val script = DomScriptProvider.buildInspectionScript(
        requestId = requestId,
        sessionId = sessionId,
        mode = mode,
        limits = limits,
        includeHidden = filter.includeHidden,
        includeIframes = filter.includeIframes,
        includeShadowDom = filter.includeShadowDom,
      )

      val evalResult = bridge.evaluateScript(
        port = port,
        script = script,
        expectedProfileId = key.profileId,
        expectedTabId = key.tabId,
        timeoutMillis = limits.timeoutMillis,
      )

      when (evalResult) {
        is AppResult.Failure -> {
          updateSessionState(
            key,
            currentStateFor(key).copy(
              sessionKey = key,
              status = InspectionExecutionStatus.ERROR,
              errorMessage = evalResult.error.message,
            ),
          )
          evalResult
        }

        is AppResult.Success -> {
          val parsed = withContext(dispatchers.default) {
            DomElementParser.parseInspectionResult(
              rawEvalOutput = evalResult.value,
              expectedRequestId = requestId,
              profileId = key.profileId,
              tabId = key.tabId,
              limits = limits,
            )
          }
          when (parsed) {
            is AppResult.Failure -> {
              updateSessionState(
                key,
                currentStateFor(key).copy(
                  sessionKey = key,
                  status = InspectionExecutionStatus.ERROR,
                  errorMessage = parsed.error.message,
                ),
              )
              parsed
            }

            is AppResult.Success -> {
              if (port.isDestroyed || port.navigationGeneration != currentGen || activeProfileId != key.profileId) {
                val staleError = InspectionErrorHandler.toUabError(
                  if (activeProfileId != key.profileId) InspectionFailureReason.ProfileSwitched
                  else InspectionFailureReason.StaleNavigation
                )
                updateSessionState(
                  key,
                  currentStateFor(key).copy(
                    sessionKey = key,
                    status = InspectionExecutionStatus.ERROR,
                    errorMessage = staleError.message,
                  ),
                )
                return@withLock AppResult.Failure(staleError)
              }

              val baseResult = parsed.value
              val inspectionResult = if (filter.includeIframes && port.subframeBridge?.hasSubframes() == true) {
                mergeCrossOriginSubframeDom(
                  base = baseResult,
                  port = port,
                  key = key,
                  sessionId = sessionId,
                  mode = mode,
                  includeHidden = filter.includeHidden,
                  limits = limits,
                )
              } else {
                baseResult
              }
              resultCache[cacheKey] = inspectionResult

              // Refresh form dirty state alongside inspection so UI summary stays accurate.
              val dirtyState = formStateMonitor.refreshDirtyState(port)

              updateSessionState(
                key,
                currentStateFor(key).copy(
                  sessionKey = key,
                  status = if (inspectionResult.stats.isPartial) {
                    InspectionExecutionStatus.PARTIAL
                  } else {
                    InspectionExecutionStatus.SUCCESS
                  },
                  lastResult = inspectionResult,
                  formDirtyState = dirtyState,
                  errorMessage = null,
                ),
              )
              AppResult.Success(inspectionResult)
            }
          }
        }
      }
    }
  }

  override suspend fun inspectSingleElement(
    query: SingleElementQuery,
    limits: InspectionLimits,
  ): AppResult<InspectedElement> {
    val resolved = resolveActivePort()
    if (resolved is AppResult.Failure) {
      publishActiveError(resolved.error.message)
      return resolved
    }
    val (key, port) = (resolved as AppResult.Success).value
    val mutex = sessionMutexes.computeIfAbsent(key) { Mutex() }

    return mutex.withLock {
      val requestId = UUID.randomUUID().toString()
      val sessionId = sessionIds.computeIfAbsent(key) { "sess_${UUID.randomUUID().toString().take(12)}" }
      val script = DomScriptProvider.buildInspectionScript(
        requestId = requestId,
        sessionId = sessionId,
        mode = InspectionMode.SINGLE_ELEMENT,
        limits = limits,
        includeHidden = true,
        includeIframes = true,
        includeShadowDom = true,
        singleQuery = query,
      )

      val evalResult = bridge.evaluateScript(
        port = port,
        script = script,
        expectedProfileId = key.profileId,
        expectedTabId = key.tabId,
        timeoutMillis = limits.timeoutMillis,
      )
      if (evalResult is AppResult.Failure) return@withLock evalResult

      val parsed = withContext(dispatchers.default) {
        DomElementParser.parseInspectionResult(
          rawEvalOutput = (evalResult as AppResult.Success).value,
          expectedRequestId = requestId,
          profileId = key.profileId,
          tabId = key.tabId,
          limits = limits,
        )
      }
      when (parsed) {
        is AppResult.Failure -> parsed
        is AppResult.Success -> {
          val element = parsed.value.elements.firstOrNull()
            ?: return@withLock AppResult.Failure(
              UabError.Validation(
                parsed.value.warnings.firstOrNull() ?: "No DOM element matched the provided query."
              )
            )
          AppResult.Success(element)
        }
      }
    }
  }

  override suspend fun inspectElementAtNormalizedPoint(
    normalizedX: Float,
    normalizedY: Float,
    limits: InspectionLimits,
  ): AppResult<ElementSelectionResolution> {
    val clampedX = normalizedX.coerceIn(0f, 1f)
    val clampedY = normalizedY.coerceIn(0f, 1f)
    return inspectSingleWithHierarchy(
      query = SingleElementQuery.ByViewportPoint(clampedX, clampedY),
      limits = limits,
      tappedNormX = clampedX,
      tappedNormY = clampedY,
    )
  }

  override suspend fun inspectRelativeElement(
    nodeId: String,
    direction: RelativeNodeDirection,
    childIndex: Int,
    limits: InspectionLimits,
  ): AppResult<ElementSelectionResolution> =
    inspectSingleWithHierarchy(
      query = SingleElementQuery.ByRelativeNode(
        nodeId = nodeId,
        direction = direction,
        childIndex = childIndex,
      ),
      limits = limits,
      tappedNormX = null,
      tappedNormY = null,
    )

  override suspend fun probeSelectors(
    selectors: List<ElementSelector>,
    frameId: String?,
    framePath: List<String>,
    timeoutMillis: Long,
  ): AppResult<List<SelectorProbeEntry>> {
    if (selectors.isEmpty()) return AppResult.Success(emptyList())
    val resolved = resolveActivePort()
    if (resolved is AppResult.Failure) return resolved
    val (key, port) = (resolved as AppResult.Success).value

    val xframeId = frameId?.takeIf { CrossOriginFrameIds.isCrossOriginFrameId(it) }
      ?: framePath.firstOrNull { CrossOriginFrameIds.isCrossOriginFrameId(it) }
      ?: selectors.firstOrNull { CrossOriginFrameIds.isCrossOriginFrameId(it.frameId) }?.frameId
    val subframeBridge = port.subframeBridge
    if (xframeId != null && subframeBridge != null) {
      val cmdJson = buildJsonObject {
        put("cmd", "probe_selectors")
        put(
          "selectors",
          buildJsonArray {
            selectors.forEach { sel ->
              add(
                buildJsonObject {
                  put("type", sel.type.name)
                  put("value", sel.value)
                  put("shadowPath", buildJsonArray { sel.shadowPath.forEach { add(it) } })
                }
              )
            }
          }
        )
      }.toString()
      val reply = subframeBridge.dispatchCommand(
        commandJson = cmdJson,
        targetFrameId = xframeId,
        timeoutMillis = timeoutMillis.coerceIn(1_000L, 6_000L),
      )
      if (reply.ok && !reply.payloadJson.isNullOrBlank()) {
        return withContext(dispatchers.default) {
          DomElementParser.parseSelectorProbeResults(
            rawEvalOutput = reply.payloadJson,
            selectors = selectors,
          )
        }
      }
      return AppResult.Success(
        selectors.map { sel ->
          SelectorProbeEntry(
            selector = sel,
            matchCount = 0,
            isSyntaxValid = true,
            frameAvailable = false,
            error = reply.error ?: "Embedded cross-origin tool frame is not available.",
          )
        }
      )
    }

    val script = DomSelectionAndProbeScripts.buildSelectorProbeScript(
      selectors = selectors,
      frameId = frameId,
      framePath = framePath,
    )
    val evalResult = bridge.evaluateScript(
      port = port,
      script = script,
      expectedProfileId = key.profileId,
      expectedTabId = key.tabId,
      timeoutMillis = timeoutMillis,
    )
    if (evalResult is AppResult.Failure) return evalResult
    return withContext(dispatchers.default) {
      DomElementParser.parseSelectorProbeResults(
        rawEvalOutput = (evalResult as AppResult.Success).value,
        selectors = selectors,
      )
    }
  }

  private suspend fun inspectSingleWithHierarchy(
    query: SingleElementQuery,
    limits: InspectionLimits,
    tappedNormX: Float?,
    tappedNormY: Float?,
  ): AppResult<ElementSelectionResolution> {
    val resolved = resolveActivePort()
    if (resolved is AppResult.Failure) return resolved
    val (key, port) = (resolved as AppResult.Success).value
    val mutex = sessionMutexes.computeIfAbsent(key) { Mutex() }

    return mutex.withLock {
      val requestId = UUID.randomUUID().toString()
      val sessionId = sessionIds.computeIfAbsent(key) { "sess_${UUID.randomUUID().toString().take(12)}" }

      // Route relative parent/child stepping directly to the owning cross-origin subframe.
      if (query is SingleElementQuery.ByRelativeNode && CrossOriginFrameIds.isCrossOriginNodeId(query.nodeId)) {
        val subBridge = port.subframeBridge
        if (subBridge != null) {
          val token = CrossOriginFrameIds.extractFrameTokenFromNodeId(query.nodeId)
          val cmdJson = buildJsonObject {
            put("cmd", "inspect_relative")
            put("requestId", requestId)
            put("sessionId", sessionId)
            put("nodeId", query.nodeId)
            put("direction", query.direction.name)
            put("childIndex", query.childIndex)
          }.toString()
          val reply = subBridge.dispatchCommand(
            commandJson = cmdJson,
            targetFrameToken = token,
            timeoutMillis = limits.timeoutMillis.coerceIn(1_500L, 6_000L),
          )
          if (reply.ok && !reply.payloadJson.isNullOrBlank()) {
            val subParsed = withContext(dispatchers.default) {
              DomElementParser.parseInspectionResult(
                rawEvalOutput = reply.payloadJson,
                expectedRequestId = requestId,
                profileId = key.profileId,
                tabId = key.tabId,
                limits = limits,
              )
            }
            if (subParsed is AppResult.Success) {
              val subElem = subParsed.value.elements.firstOrNull()
              if (subElem != null) {
                val (subParent, subChildren) = DomElementParser.parseHierarchyContext(reply.payloadJson)
                return@withLock AppResult.Success(
                  ElementSelectionResolution(
                    element = subElem,
                    parent = subParent,
                    children = subChildren,
                    pageUrl = subParsed.value.pageState.url.ifBlank { port.currentUrl },
                    pageTitle = subParsed.value.pageState.title,
                    tappedCssX = null,
                    tappedCssY = null,
                  )
                )
              }
            }
          }
          return@withLock AppResult.Failure(
            UabError.Validation(reply.error ?: "Could not navigate hierarchy inside embedded tool.")
          )
        }
      }

      val script = DomScriptProvider.buildInspectionScript(
        requestId = requestId,
        sessionId = sessionId,
        mode = InspectionMode.SINGLE_ELEMENT,
        limits = limits,
        includeHidden = true,
        includeIframes = true,
        includeShadowDom = true,
        singleQuery = query,
      )
      val evalResult = bridge.evaluateScript(
        port = port,
        script = script,
        expectedProfileId = key.profileId,
        expectedTabId = key.tabId,
        timeoutMillis = limits.timeoutMillis,
      )
      if (evalResult is AppResult.Failure) return@withLock evalResult

      val parsed = withContext(dispatchers.default) {
        DomElementParser.parseInspectionResult(
          rawEvalOutput = (evalResult as AppResult.Success).value,
          expectedRequestId = requestId,
          profileId = key.profileId,
          tabId = key.tabId,
          limits = limits,
        )
      }
      if (parsed is AppResult.Failure) return@withLock parsed
      val inspectionResult = (parsed as AppResult.Success).value
      val element = inspectionResult.elements.firstOrNull()
        ?: return@withLock AppResult.Failure(
          UabError.Validation(
            inspectionResult.warnings.firstOrNull() ?: "No webpage element found at the selected location."
          )
        )

      val tappedCssX = tappedNormX?.let { it * inspectionResult.pageState.viewportWidth }
      val tappedCssY = tappedNormY?.let { it * inspectionResult.pageState.viewportHeight }

      // If visual selection tapped a cross-origin iframe (e.g., an embedded Flow Tool),
      // pierce into the registered subframe via WebMessageListener to select the actual inner element.
      val subBridge = port.subframeBridge
      if (
        query is SingleElementQuery.ByViewportPoint &&
        element.tagName.equals("iframe", ignoreCase = true) &&
        subBridge != null &&
        subBridge.hasSubframes()
      ) {
        val relX = element.attributes["uab_xframe_rel_x"]?.toFloatOrNull()
          ?: if (tappedCssX != null && element.bounds != null) (tappedCssX - element.bounds.left) else null
        val relY = element.attributes["uab_xframe_rel_y"]?.toFloatOrNull()
          ?: if (tappedCssY != null && element.bounds != null) (tappedCssY - element.bounds.top) else null
        val offsetX = element.attributes["uab_xframe_offset_x"]?.toFloatOrNull() ?: element.bounds?.left ?: 0f
        val offsetY = element.attributes["uab_xframe_offset_y"]?.toFloatOrNull() ?: element.bounds?.top ?: 0f
        val urlHint = element.attributes["uab_xframe_src"]?.takeIf { it.isNotBlank() } ?: element.src
        if (relX != null && relY != null && relX >= 0f && relY >= 0f) {
          val subReqId = UUID.randomUUID().toString()
          val cmdJson = buildJsonObject {
            put("cmd", "inspect_point")
            put("requestId", subReqId)
            put("sessionId", sessionId)
            put("x", relX.toDouble())
            put("y", relY.toDouble())
            put("offsetX", offsetX.toDouble())
            put("offsetY", offsetY.toDouble())
          }.toString()
          val reply = subBridge.dispatchCommand(
            commandJson = cmdJson,
            targetUrlHint = urlHint,
            timeoutMillis = limits.timeoutMillis.coerceIn(1_500L, 6_000L),
          )
          if (reply.ok && !reply.payloadJson.isNullOrBlank()) {
            val subParsed = withContext(dispatchers.default) {
              DomElementParser.parseInspectionResult(
                rawEvalOutput = reply.payloadJson,
                expectedRequestId = subReqId,
                profileId = key.profileId,
                tabId = key.tabId,
                limits = limits,
              )
            }
            if (subParsed is AppResult.Success) {
              val subElement = subParsed.value.elements.firstOrNull()
              if (subElement != null) {
                val (subParent, subChildren) = DomElementParser.parseHierarchyContext(reply.payloadJson)
                return@withLock AppResult.Success(
                  ElementSelectionResolution(
                    element = subElement,
                    parent = subParent,
                    children = subChildren,
                    pageUrl = inspectionResult.pageState.url,
                    pageTitle = inspectionResult.pageState.title,
                    tappedCssX = tappedCssX,
                    tappedCssY = tappedCssY,
                  )
                )
              }
            }
          }
        }
      }

      val hierarchyScript = DomSelectionAndProbeScripts.buildNodeHierarchyScript(
        sessionId = sessionId,
        nodeId = element.nodeId,
      )
      val hierarchyEval = bridge.evaluateScript(
        port = port,
        script = hierarchyScript,
        expectedProfileId = key.profileId,
        expectedTabId = key.tabId,
        timeoutMillis = 2_500L,
      )
      val (parent, children) = if (hierarchyEval is AppResult.Success) {
        DomElementParser.parseHierarchyContext(hierarchyEval.value)
      } else {
        null to emptyList()
      }

      AppResult.Success(
        ElementSelectionResolution(
          element = element,
          parent = parent,
          children = children,
          pageUrl = inspectionResult.pageState.url,
          pageTitle = inspectionResult.pageState.title,
          tappedCssX = tappedCssX,
          tappedCssY = tappedCssY,
        )
      )
    }
  }

  override suspend fun highlightElement(selector: ElementSelector): AppResult<Unit> =
    highlightInternal(nodeId = null, selector = selector)

  override suspend fun highlightInspectedElement(element: InspectedElement): AppResult<Unit> {
    val preferredSelector = element.selectors.firstOrNull {
      it.type != SelectorType.SEMANTIC && it.type != SelectorType.ACCESSIBLE_NAME
    } ?: element.cssSelector.takeIf { it.isNotBlank() }?.let {
      ElementSelector(
        type = SelectorType.CSS,
        value = it,
        shadowPath = element.shadowDomPath?.steps?.map { step -> step.hostSelector }.orEmpty(),
        frameId = element.frameId,
      )
    }
    return highlightInternal(nodeId = element.nodeId, selector = preferredSelector)
  }

  override suspend fun clearHighlights() {
    val resolved = resolveActivePort()
    if (resolved is AppResult.Success) {
      val (key, port) = resolved.value
      port.subframeBridge?.broadcastCommand(
        buildJsonObject { put("cmd", "clear_highlight") }.toString()
      )
      bridge.evaluateScript(
        port = port,
        script = DomScriptProvider.buildClearHighlightScript(),
        expectedProfileId = key.profileId,
        expectedTabId = key.tabId,
        timeoutMillis = 2_500L,
      )
      updateSessionState(
        key,
        currentStateFor(key).copy(
          highlightedElementId = null,
          highlightedSelector = null,
        ),
      )
    } else {
      _sessionState.value = _sessionState.value.copy(
        highlightedElementId = null,
        highlightedSelector = null,
      )
    }
  }

  private suspend fun highlightInternal(
    nodeId: String?,
    selector: ElementSelector?,
  ): AppResult<Unit> {
    val resolved = resolveActivePort()
    if (resolved is AppResult.Failure) return resolved
    val (key, port) = (resolved as AppResult.Success).value
    val sessionId = sessionIds[key].orEmpty()

    val isSubframeTarget = CrossOriginFrameIds.isCrossOriginNodeId(nodeId) ||
      CrossOriginFrameIds.isCrossOriginFrameId(selector?.frameId)
    val subBridge = port.subframeBridge
    if (isSubframeTarget && subBridge != null) {
      // Clear any main-frame highlight box first so only the embedded tool element is highlighted.
      bridge.evaluateScript(
        port = port,
        script = DomScriptProvider.buildClearHighlightScript(),
        expectedProfileId = key.profileId,
        expectedTabId = key.tabId,
        timeoutMillis = 1_500L,
      )
      val cmdJson = buildJsonObject {
        put("cmd", "highlight")
        if (!nodeId.isNullOrBlank()) put("nodeId", nodeId)
        if (selector != null) {
          put("selectorType", selector.type.name)
          put("selectorValue", selector.value)
          put("shadowPath", buildJsonArray { selector.shadowPath.forEach { add(it) } })
        }
      }.toString()
      val reply = subBridge.dispatchCommand(
        commandJson = cmdJson,
        targetFrameId = selector?.frameId,
        targetFrameToken = CrossOriginFrameIds.extractFrameTokenFromNodeId(nodeId),
        timeoutMillis = 3_000L,
      )
      val outcome = if (reply.ok && !reply.payloadJson.isNullOrBlank()) {
        DomElementParser.parseHighlightOutcome(reply.payloadJson)
      } else {
        AppResult.Failure(UabError.Execution(reply.error ?: "Could not highlight element inside embedded tool."))
      }
      if (outcome is AppResult.Success) {
        updateSessionState(
          key,
          currentStateFor(key).copy(
            highlightedElementId = nodeId,
            highlightedSelector = selector,
          ),
        )
      }
      return outcome
    }

    subBridge?.broadcastCommand(buildJsonObject { put("cmd", "clear_highlight") }.toString())
    val script = DomScriptProvider.buildHighlightScript(
      sessionId = sessionId,
      nodeId = nodeId,
      selector = selector,
    )
    val evalResult = bridge.evaluateScript(
      port = port,
      script = script,
      expectedProfileId = key.profileId,
      expectedTabId = key.tabId,
      timeoutMillis = 3_000L,
    )
    if (evalResult is AppResult.Failure) return evalResult

    val outcome = DomElementParser.parseHighlightOutcome((evalResult as AppResult.Success).value)
    if (outcome is AppResult.Success) {
      updateSessionState(
        key,
        currentStateFor(key).copy(
          highlightedElementId = nodeId,
          highlightedSelector = selector,
        ),
      )
    }
    return outcome
  }

  private suspend fun mergeCrossOriginSubframeDom(
    base: DomInspectionResult,
    port: InspectionWebViewPort,
    key: InspectionSessionKey,
    sessionId: String,
    mode: InspectionMode,
    includeHidden: Boolean,
    limits: InspectionLimits,
  ): DomInspectionResult {
    val subBridge = port.subframeBridge ?: return base
    val remainingCapacity = (limits.maxElements - base.elements.size).coerceAtLeast(30).coerceAtMost(150)
    val subReqId = UUID.randomUUID().toString()
    val cmdJson = buildJsonObject {
      put("cmd", "inspect_dom")
      put("requestId", subReqId)
      put("sessionId", sessionId)
      put("mode", mode.name)
      put("includeHidden", includeHidden)
      put("maxElements", remainingCapacity)
    }.toString()
    val replies = subBridge.dispatchCommandToAll(
      commandJson = cmdJson,
      timeoutMillis = limits.timeoutMillis.coerceIn(1_500L, 4_000L),
    )
    if (replies.isEmpty()) return base

    val extraElements = mutableListOf<InspectedElement>()
    val extraFrames = mutableListOf<DomFrameInfo>()
    for (reply in replies) {
      if (!reply.ok || reply.payloadJson.isNullOrBlank()) continue
      val parsed = withContext(dispatchers.default) {
        DomElementParser.parseInspectionResult(
          rawEvalOutput = reply.payloadJson,
          expectedRequestId = subReqId,
          profileId = key.profileId,
          tabId = key.tabId,
          limits = limits,
        )
      }
      if (parsed is AppResult.Success) {
        extraElements.addAll(parsed.value.elements)
        extraFrames.addAll(parsed.value.frames)
      }
    }
    if (extraElements.isEmpty() && extraFrames.isEmpty()) return base

    val mergedElements = base.elements + extraElements
    val existingFrameIds = base.frames.map { it.frameId }.toSet()
    val mergedFrames = base.frames + extraFrames.filter { it.frameId !in existingFrameIds }
    val updatedStats = base.stats.copy(
      totalScannedNodes = base.stats.totalScannedNodes + extraElements.size,
      returnedElementCount = mergedElements.size,
      interactiveElementCount = mergedElements.count { it.isInteractive },
      accessibleIframeCount = base.stats.accessibleIframeCount + extraFrames.size,
    )
    return base.copy(
      elements = mergedElements,
      frames = mergedFrames,
      stats = updatedStats,
    )
  }

  private fun resolveActivePort(): AppResult<Pair<InspectionSessionKey, InspectionWebViewPort>> {
    val profileId = activeProfileId
    val tabId = activeTabId
    if (profileId.isBlank() || tabId.isNullOrBlank()) {
      return AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.NoActiveWebView, retryable = false)
      )
    }
    if (activeTabUrl == UrlNormalizer.INTERNAL_HOME_URL) {
      return AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.InternalHomePage, retryable = false)
      )
    }
    val port = portProvider?.getPort(profileId, tabId)
      ?: return AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.NoActiveWebView, retryable = false)
      )
    if (port.isDestroyed) {
      return AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.WebViewDestroyed)
      )
    }
    if (!port.isJavaScriptEnabled) {
      return AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.JavaScriptDisabled, retryable = false)
      )
    }
    return AppResult.Success(InspectionSessionKey(profileId, tabId) to port)
  }

  private fun applyFilter(
    elements: List<InspectedElement>,
    filter: DomInspectionFilter,
  ): List<InspectedElement> {
    val query = filter.query.trim().lowercase()
    return elements.filter { el ->
      val visibilityOk = filter.includeHidden || el.isVisible
      val categoryOk = filter.categoryFilter == null || el.category == filter.categoryFilter
      val queryOk = query.isBlank() ||
        el.tagName.lowercase().contains(query) ||
        el.textContent.lowercase().contains(query) ||
        (el.accessibleName?.lowercase()?.contains(query) == true) ||
        (el.elementId?.lowercase()?.contains(query) == true) ||
        (el.nameAttribute?.lowercase()?.contains(query) == true) ||
        el.cssSelector.lowercase().contains(query) ||
        el.category.displayName.lowercase().contains(query)
      visibilityOk && categoryOk && queryOk
    }
  }

  private fun currentStateFor(key: InspectionSessionKey): InspectorSessionState =
    sessionStates[key] ?: InspectorSessionState(
      sessionKey = key,
      formDirtyState = formStateMonitor.getDirtyState(key.profileId, key.tabId),
    )

  private fun updateSessionState(key: InspectionSessionKey, state: InspectorSessionState) {
    sessionStates[key] = state
    if (activeProfileId == key.profileId && activeTabId == key.tabId) {
      _sessionState.value = state
    }
  }

  private fun syncFormStateIntoSession(key: InspectionSessionKey, formState: FormDirtyState) {
    val existing = sessionStates[key] ?: InspectorSessionState(sessionKey = key)
    val updated = existing.copy(formDirtyState = formState)
    updateSessionState(key, updated)
  }

  private fun publishActiveError(message: String) {
    val key = activeTabId?.let { InspectionSessionKey(activeProfileId, it) }
    val updated = _sessionState.value.copy(
      sessionKey = key,
      status = InspectionExecutionStatus.ERROR,
      errorMessage = message,
    )
    if (key != null) {
      sessionStates[key] = updated
    }
    _sessionState.value = updated
  }

  private fun invalidateSessionCache(key: InspectionSessionKey) {
    val toRemove = resultCache.keys.filter { it.sessionKey == key }
    toRemove.forEach { resultCache.remove(it) }
  }
}
