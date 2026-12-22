package com.uab.browser

import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import com.uab.core.DefaultDispatcherProvider
import com.uab.core.DispatcherProvider
import com.uab.storage.repository.BrowserFilePersistenceRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Coordinates website permission requests (Camera, Microphone, Geolocation) for Milestone 12.
 *
 * Security & privacy guarantees:
 * - NO automatic permission grants: every WebView request displays the exact website origin
 *   and requires explicit user approval per request.
 * - Android runtime permissions must be granted before WebView grant() is invoked.
 * - Strictly single-completion callbacks guarded against navigation, cancellation, and WebView destruction.
 * - Profile-scoped audit & revocation stored in Room (`site_permissions`).
 */
class BrowserPermissionCoordinator(
  private val persistence: BrowserFilePersistenceRepository,
  private val dispatchers: DispatcherProvider = DefaultDispatcherProvider(),
  private val activeProfileIdProvider: () -> String? = { null },
  private val onGeolocationOriginRevoked: ((origin: String) -> Unit)? = { origin ->
    runOnMainThread {
      runCatching { GeolocationPermissions.getInstance()?.clear(origin) }
    }
  },
  private val onProfileGeolocationOriginRevoked: ((profileId: String, origin: String) -> Unit)? = null,
  private val clock: () -> Long = { System.currentTimeMillis() },
  scope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatchers.io),
) {
  private data class ActivePermissionSession(
    val request: PendingWebsitePermissionRequest,
    val responder: SingleUsePermissionResponder,
  )

  private val lock = Any()
  private var activeSession: ActivePermissionSession? = null
  private val persistenceScope = scope

  private val _uiState = MutableStateFlow(WebsitePermissionUiState())
  val uiState: StateFlow<WebsitePermissionUiState> = _uiState.asStateFlow()

  fun observeSitePermissionsForProfile(profileId: String): Flow<List<SitePermissionRecord>> =
    persistence.observeSitePermissionsForProfile(profileId).map { list ->
      list.map(SitePermissionRecord::fromEntity)
    }

  fun onMediaPermissionRequested(
    profileId: String,
    tabId: String,
    webViewInstanceId: String,
    navigationGeneration: Long,
    originUrl: String,
    resources: Array<String>,
    responder: SingleUsePermissionResponder,
  ): Boolean {
    val mapped = mapWebViewResources(resources)
    if (mapped.isEmpty()) {
      responder.deny()
      _uiState.update {
        it.copy(statusMessage = "Denied unsupported browser permission request.")
      }
      return false
    }
    return enqueuePermissionRequest(
      profileId = profileId,
      tabId = tabId,
      webViewInstanceId = webViewInstanceId,
      navigationGeneration = navigationGeneration,
      originUrl = originUrl,
      permissions = mapped,
      responder = responder,
    )
  }

  fun onGeolocationPermissionRequested(
    profileId: String,
    tabId: String,
    webViewInstanceId: String,
    navigationGeneration: Long,
    originUrl: String,
    responder: SingleUsePermissionResponder,
  ): Boolean = enqueuePermissionRequest(
    profileId = profileId,
    tabId = tabId,
    webViewInstanceId = webViewInstanceId,
    navigationGeneration = navigationGeneration,
    originUrl = originUrl,
    permissions = setOf(WebsitePermissionType.GEOLOCATION),
    responder = responder,
  )

  private fun enqueuePermissionRequest(
    profileId: String,
    tabId: String,
    webViewInstanceId: String,
    navigationGeneration: Long,
    originUrl: String,
    permissions: Set<WebsitePermissionType>,
    responder: SingleUsePermissionResponder,
  ): Boolean {
    val activeProfile = activeProfileIdProvider()
    if (activeProfile != null && activeProfile != profileId) {
      responder.deny()
      return false
    }

    val origin = BrowserFileSecurityPolicy.extractOrigin(originUrl)
    if (origin == "unknown-origin") {
      responder.deny()
      _uiState.update {
        it.copy(statusMessage = "Denied permission request from an unrecognized or non-HTTP(S) origin.")
      }
      return false
    }

    val pending = PendingWebsitePermissionRequest(
      requestId = "perm_${UUID.randomUUID()}",
      profileId = profileId,
      tabId = tabId,
      webViewInstanceId = webViewInstanceId,
      navigationGeneration = navigationGeneration,
      origin = origin,
      permissions = permissions,
      createdAtMillis = clock(),
    )

    val superseded = synchronized(lock) {
      val prev = activeSession
      activeSession = ActivePermissionSession(pending, responder)
      prev
    }
    // Always deny any previously superseded request cleanly before prompting for the new one.
    superseded?.responder?.deny()

    _uiState.value = WebsitePermissionUiState(
      pendingRequest = pending,
      statusMessage = null,
    )
    return true
  }

  fun approvePendingRequest(
    requestId: String,
    androidPermissionsGranted: Boolean,
    currentNavigationGeneration: Long? = null,
  ): Boolean {
    val session = synchronized(lock) {
      val current = activeSession
      if (current == null || current.request.requestId != requestId) return false
      activeSession = null
      current
    }

    val req = session.request
    if (currentNavigationGeneration != null && currentNavigationGeneration != req.navigationGeneration) {
      session.responder.deny()
      _uiState.value = WebsitePermissionUiState(
        pendingRequest = null,
        statusMessage = "Permission request cancelled because the page navigated.",
      )
      return false
    }

    if (!androidPermissionsGranted) {
      session.responder.deny()
      recordDecisionAsync(req, WebsitePermissionDecision.DENIED)
      _uiState.value = WebsitePermissionUiState(
        pendingRequest = null,
        statusMessage = "Android system permission denied for ${req.origin}. Website request was denied.",
      )
      return false
    }

    session.responder.grant()
    recordDecisionAsync(req, WebsitePermissionDecision.GRANTED_ONCE)
    val labels = req.permissions.joinToString(", ") { it.displayName }
    _uiState.value = WebsitePermissionUiState(
      pendingRequest = null,
      statusMessage = "Granted $labels to ${req.origin} for this request.",
    )
    return true
  }

  fun denyPendingRequest(
    requestId: String,
    reason: String? = null,
  ) {
    val session = synchronized(lock) {
      val current = activeSession
      if (current == null || current.request.requestId != requestId) return
      activeSession = null
      current
    }
    session.responder.deny()
    recordDecisionAsync(session.request, WebsitePermissionDecision.DENIED)
    val labels = session.request.permissions.joinToString(", ") { it.displayName }
    _uiState.value = WebsitePermissionUiState(
      pendingRequest = null,
      statusMessage = reason ?: "Denied $labels for ${session.request.origin}.",
    )
  }

  fun onPermissionRequestCanceled(rawRequest: Any?) {
    val cancelled = synchronized(lock) {
      val current = activeSession ?: return
      if (rawRequest == null || current.responder.rawRequestIdentity === rawRequest) {
        activeSession = null
        current
      } else {
        null
      }
    }
    if (cancelled != null) {
      cancelled.responder.deny()
      _uiState.value = WebsitePermissionUiState(
        pendingRequest = null,
        statusMessage = "Website permission request from ${cancelled.request.origin} was cancelled.",
      )
    }
  }

  fun onGeolocationPromptHidden(profileId: String, tabId: String) {
    val cancelled = synchronized(lock) {
      val current = activeSession ?: return
      if (current.request.profileId == profileId &&
        current.request.tabId == tabId &&
        WebsitePermissionType.GEOLOCATION in current.request.permissions
      ) {
        activeSession = null
        current
      } else {
        null
      }
    }
    if (cancelled != null) {
      cancelled.responder.deny()
      _uiState.value = WebsitePermissionUiState(
        pendingRequest = null,
        statusMessage = "Location permission prompt from ${cancelled.request.origin} was dismissed.",
      )
    }
  }

  fun onNavigationChanged(profileId: String, tabId: String, newGeneration: Long) {
    val cancelled = synchronized(lock) {
      val current = activeSession ?: return
      if (current.request.profileId == profileId &&
        current.request.tabId == tabId &&
        current.request.navigationGeneration != newGeneration
      ) {
        activeSession = null
        current
      } else {
        null
      }
    }
    if (cancelled != null) {
      cancelled.responder.deny()
      _uiState.value = WebsitePermissionUiState(
        pendingRequest = null,
        statusMessage = "Permission prompt cancelled due to page navigation.",
      )
    }
  }

  fun onTabDestroyed(profileId: String, tabId: String) {
    val cancelled = synchronized(lock) {
      val current = activeSession ?: return
      if (current.request.profileId == profileId && current.request.tabId == tabId) {
        activeSession = null
        current
      } else {
        null
      }
    }
    if (cancelled != null) {
      cancelled.responder.deny()
      _uiState.value = WebsitePermissionUiState(
        pendingRequest = null,
        statusMessage = null,
      )
    }
  }

  fun onProfileChangedOrClosed(profileId: String) {
    val cancelled = synchronized(lock) {
      val current = activeSession ?: return
      if (current.request.profileId == profileId) {
        activeSession = null
        current
      } else {
        null
      }
    }
    if (cancelled != null) {
      cancelled.responder.deny()
      _uiState.value = WebsitePermissionUiState(
        pendingRequest = null,
        statusMessage = "Permission prompt cancelled because the browser profile changed.",
      )
    }
  }

  private fun invokeGeolocationRevocation(profileId: String, origin: String) {
    if (onProfileGeolocationOriginRevoked != null) {
      onProfileGeolocationOriginRevoked.invoke(profileId, origin)
    } else {
      onGeolocationOriginRevoked?.invoke(origin)
    }
  }

  suspend fun revokePermission(
    profileId: String,
    origin: String,
    permissionType: WebsitePermissionType,
  ) {
    val now = clock()
    persistence.revokeSitePermission(
      profileId = profileId,
      origin = origin,
      permissionType = permissionType.name,
      timestampMillis = now,
    )
    if (permissionType == WebsitePermissionType.GEOLOCATION) {
      invokeGeolocationRevocation(profileId, origin)
    }
    _uiState.update {
      it.copy(statusMessage = "Revoked ${permissionType.displayName} permission for $origin.")
    }
  }

  suspend fun revokeAllPermissionsForOrigin(
    profileId: String,
    origin: String,
  ) {
    val now = clock()
    persistence.revokeAllPermissionsForOrigin(
      profileId = profileId,
      origin = origin,
      timestampMillis = now,
    )
    invokeGeolocationRevocation(profileId, origin)
    _uiState.update {
      it.copy(statusMessage = "Revoked all permissions for $origin.")
    }
  }

  suspend fun deletePermissionsForProfile(profileId: String) {
    val records = persistence.getSitePermissionsForProfile(profileId)
    records.map { it.origin }.distinct().forEach { origin ->
      invokeGeolocationRevocation(profileId, origin)
    }
    persistence.deleteSitePermissionsForProfile(profileId)
  }

  fun currentPendingRequest(): PendingWebsitePermissionRequest? = synchronized(lock) {
    activeSession?.request
  }

  fun hasPendingForTab(profileId: String, tabId: String): Boolean = synchronized(lock) {
    val current = activeSession ?: return false
    current.request.profileId == profileId && current.request.tabId == tabId
  }

  fun dismissStatus() {
    _uiState.update { it.copy(statusMessage = null) }
  }

  private fun recordDecisionAsync(
    request: PendingWebsitePermissionRequest,
    decision: WebsitePermissionDecision,
  ) {
    val now = clock()
    persistenceScope.launch {
      request.permissions.forEach { permType ->
        val record = SitePermissionRecord(
          id = SitePermissionRecord.buildId(request.profileId, request.origin, permType),
          profileId = request.profileId,
          origin = request.origin,
          permissionType = permType,
          decision = decision,
          updatedAtMillis = now,
          revokedAtMillis = if (decision == WebsitePermissionDecision.REVOKED) now else null,
        )
        persistence.upsertSitePermission(record.toEntity())
      }
    }
  }

  companion object {
    fun mapWebViewResources(resources: Array<String>): Set<WebsitePermissionType> {
      val mapped = linkedSetOf<WebsitePermissionType>()
      for (resource in resources) {
        when (resource) {
          PermissionRequest.RESOURCE_VIDEO_CAPTURE -> mapped += WebsitePermissionType.CAMERA
          PermissionRequest.RESOURCE_AUDIO_CAPTURE -> mapped += WebsitePermissionType.MICROPHONE
        }
      }
      return mapped
    }

    fun filterGrantableResources(resources: Array<String>): Array<String> =
      resources.filter {
        it == PermissionRequest.RESOURCE_VIDEO_CAPTURE ||
          it == PermissionRequest.RESOURCE_AUDIO_CAPTURE
      }.toTypedArray()
  }
}
