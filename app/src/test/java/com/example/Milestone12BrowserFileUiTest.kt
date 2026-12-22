package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.ui.screens.DownloadsScreenContent
import com.example.ui.theme.UabTheme
import com.example.viewmodel.BrowserFileUiState
import com.uab.browser.BrowserDownloadItem
import com.uab.browser.DownloadStatus
import com.uab.browser.DownloadUiState
import com.uab.browser.SitePermissionRecord
import com.uab.browser.WebsitePermissionDecision
import com.uab.browser.WebsitePermissionType
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone12BrowserFileUiTest {

  @get:Rule
  val composeRule = createComposeRule()

  @Test
  fun `downloads screen renders active download cancel action history and website permission revocation`() {
    var cancelledId: String? = null
    var revokedPair: Pair<String, WebsitePermissionType>? = null

    val activeDownload = BrowserDownloadItem(
      id = "dl_active",
      profileId = "default_profile",
      tabId = "tab_1",
      origin = "https://files.example.com",
      sanitizedUrl = "https://files.example.com/archive.zip",
      suggestedFilename = "archive.zip",
      resolvedFilename = "archive.zip",
      mimeType = "application/zip",
      totalBytes = 10_000L,
      downloadedBytes = 4_000L,
      status = DownloadStatus.DOWNLOADING,
      destinationUri = "content://saf/archive.zip",
      isDangerousType = false,
      errorMessage = null,
      createdAtMillis = 1000L,
      updatedAtMillis = 1500L,
      completedAtMillis = null,
    )
    val completedDownload = activeDownload.copy(
      id = "dl_done",
      resolvedFilename = "report.pdf",
      mimeType = "application/pdf",
      downloadedBytes = 10_000L,
      status = DownloadStatus.COMPLETED,
      completedAtMillis = 2000L,
    )
    val permRecord = SitePermissionRecord(
      id = "default_profile|https://meet.example.com|CAMERA",
      profileId = "default_profile",
      origin = "https://meet.example.com",
      permissionType = WebsitePermissionType.CAMERA,
      decision = WebsitePermissionDecision.GRANTED_ONCE,
      updatedAtMillis = 3000L,
      revokedAtMillis = null,
    )

    val uiState = BrowserFileUiState(
      downloadState = DownloadUiState(activeDownloads = mapOf(activeDownload.id to activeDownload)),
      downloadHistory = listOf(completedDownload),
      sitePermissions = listOf(permRecord),
    )

    composeRule.setContent {
      UabTheme {
        DownloadsScreenContent(
          uiState = uiState,
          onNavigateBack = {},
          onCancelDownload = { cancelledId = it },
          onDeleteDownload = {},
          onClearFinishedDownloads = {},
          onRevokePermission = { origin, type -> revokedPair = origin to type },
          onRevokeAllForOrigin = {},
          onDismissBanners = {},
        )
      }
    }

    composeRule.onNodeWithTag("downloads_screen").assertIsDisplayed()
    composeRule.onNodeWithText("archive.zip").assertIsDisplayed()
    composeRule.onNodeWithText("report.pdf").assertIsDisplayed()

    composeRule.onNodeWithTag("download_cancel_dl_active").performClick()
    assertEquals("dl_active", cancelledId)

    // Switch to Site Permissions tab and trigger revocation
    composeRule.onNodeWithTag("downloads_tab_permissions").performClick()
    composeRule.onNodeWithText("https://meet.example.com").assertIsDisplayed()
    composeRule.onNodeWithTag("revoke_permission_${permRecord.id}").performClick()
    assertEquals("https://meet.example.com" to WebsitePermissionType.CAMERA, revokedPair)
  }
}
