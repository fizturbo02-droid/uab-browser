package com.uab.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Coordinates native JavaScript Alert, Confirm, and Prompt dialogs (`WebChromeClient`).
 *
 * Guarantees:
 * - Every `JsResult` / `JsPromptResult` is completed at most once on the Android main thread.
 * - Website origin and bounded, sanitized dialog text are always displayed to the user.
 * - Pending dialogs are automatically cancelled when the page navigates, tab closes, or WebView is destroyed.
 */
class BrowserDialogCoordinator(
  private val activeProfileIdProvider: () -> String? = { null },
  private val clock: () -> Long = { System.currentTimeMillis() },
) {
  private data class ActiveDialogEntry(
    val dialog: PendingJsDialog,
    val responder: SingleUseJsDialogResponder,
  )

  private val lock = Any()
  private var activeDialog: ActiveDialogEntry? = null

  private val _pendingDialog = MutableStateFlow<PendingJsDialog?>(null)
  val pendingDialog: StateFlow<PendingJsDialog?> = _pendingDialog.asStateFlow()

  fun onJsDialogRequested(
    profileId: String,
    tabId: String,
    webViewInstanceId: String,
    navigationGeneration: Long,
    type: JsDialogType,
    pageUrl: String?,
    message: String?,
    defaultPromptValue: String? = null,
    responder: SingleUseJsDialogResponder,
  ): Boolean {
    val activeProfile = activeProfileIdProvider()
    if (activeProfile != null && activeProfile != profileId) {
      responder.cancel()
      return true
    }

    val pending = PendingJsDialog(
      dialogId = "jsdlg_${UUID.randomUUID()}",
      profileId = profileId,
      tabId = tabId,
      webViewInstanceId = webViewInstanceId,
      navigationGeneration = navigationGeneration,
      type = type,
      origin = BrowserFileSecurityPolicy.extractOrigin(pageUrl),
      message = BrowserFileSecurityPolicy.sanitizeDialogText(message),
      defaultPromptValue = BrowserFileSecurityPolicy.sanitizeDialogText(defaultPromptValue),
      createdAtMillis = clock(),
    )

    val superseded = synchronized(lock) {
      val prev = activeDialog
      activeDialog = ActiveDialogEntry(pending, responder)
      prev
    }
    superseded?.responder?.cancel()

    _pendingDialog.value = pending
    return true
  }

  fun confirmDialog(dialogId: String, promptValue: String? = null) {
    val entry = synchronized(lock) {
      val current = activeDialog
      if (current == null || current.dialog.dialogId != dialogId) return
      activeDialog = null
      current
    }
    _pendingDialog.value = null
    entry.responder.confirm(promptValue)
  }

  fun cancelDialog(dialogId: String) {
    val entry = synchronized(lock) {
      val current = activeDialog
      if (current == null || current.dialog.dialogId != dialogId) return
      activeDialog = null
      current
    }
    _pendingDialog.value = null
    entry.responder.cancel()
  }

  fun onNavigationChanged(profileId: String, tabId: String, newGeneration: Long) {
    val cancelled = synchronized(lock) {
      val current = activeDialog ?: return
      if (current.dialog.profileId == profileId &&
        current.dialog.tabId == tabId &&
        current.dialog.navigationGeneration != newGeneration
      ) {
        activeDialog = null
        current
      } else {
        null
      }
    }
    if (cancelled != null) {
      _pendingDialog.value = null
      cancelled.responder.cancel()
    }
  }

  fun onTabDestroyed(profileId: String, tabId: String) {
    val cancelled = synchronized(lock) {
      val current = activeDialog ?: return
      if (current.dialog.profileId == profileId && current.dialog.tabId == tabId) {
        activeDialog = null
        current
      } else {
        null
      }
    }
    if (cancelled != null) {
      _pendingDialog.value = null
      cancelled.responder.cancel()
    }
  }

  fun currentPendingDialog(): PendingJsDialog? = synchronized(lock) {
    activeDialog?.dialog
  }

  fun hasPendingForTab(profileId: String, tabId: String): Boolean = synchronized(lock) {
    val current = activeDialog ?: return false
    current.dialog.profileId == profileId && current.dialog.tabId == tabId
  }

  fun onProfileChangedOrClosed(profileId: String) {
    val cancelled = synchronized(lock) {
      val current = activeDialog ?: return
      if (current.dialog.profileId == profileId) {
        activeDialog = null
        current
      } else {
        null
      }
    }
    if (cancelled != null) {
      _pendingDialog.value = null
      cancelled.responder.cancel()
    }
  }
}
