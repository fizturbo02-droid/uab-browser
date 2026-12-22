package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.BrowserFileUiState
import com.example.viewmodel.BrowserFileViewModel
import com.example.viewmodel.MediaVaultUiState
import com.example.viewmodel.MediaVaultViewModel
import com.uab.browser.BrowserFileSecurityPolicy
import com.uab.browser.FileUploadStatus
import com.uab.browser.JsDialogType
import com.uab.browser.PendingDownloadRequest
import com.uab.browser.PendingJsDialog
import com.uab.browser.PendingWebsitePermissionRequest

/**
 * Hosts Milestone 12 native browser SAF launchers, runtime permission launchers,
 * upload/download status banners, download approval dialog, website permission prompt,
 * and native JS Alert / Confirm / Prompt dialogs inside BrowserScreen.
 */
@Composable
fun BrowserNativeFileStatusBanners(
  fileUiState: BrowserFileUiState,
  onLaunchPendingUploadPicker: () -> Unit,
  onCancelPendingUpload: (String) -> Unit,
  onDismissUploadStatus: () -> Unit,
  onOpenDownloads: () -> Unit,
  onDismissDownloadBanners: () -> Unit,
  onDismissPermissionStatus: () -> Unit,
) {
  val uploadState = fileUiState.uploadState
  AnimatedVisibility(
    visible = uploadState.status != FileUploadStatus.IDLE && !uploadState.statusMessage.isNullOrBlank(),
  ) {
    val isError = uploadState.status == FileUploadStatus.REJECTED
    Surface(
      color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("browser_upload_status_banner"),
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.UploadFile,
          contentDescription = null,
          tint = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
          modifier = Modifier.size(18.dp),
        )
        Text(
          text = uploadState.statusMessage.orEmpty(),
          style = MaterialTheme.typography.bodySmall,
          color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
          modifier = Modifier.weight(1f),
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        val activeProfileId = fileUiState.activeProfile?.id
        val pending = uploadState.pendingRequest?.takeIf { activeProfileId == null || it.profileId == activeProfileId }
        if (pending != null) {
          TextButton(
            onClick = onLaunchPendingUploadPicker,
            modifier = Modifier.testTag("browser_upload_choose_button"),
          ) {
            Text(stringResource(R.string.upload_choose_file))
          }
          TextButton(
            onClick = { onCancelPendingUpload(pending.requestId) },
            modifier = Modifier.testTag("browser_upload_cancel_button"),
          ) {
            Text(stringResource(R.string.downloads_cancel))
          }
        } else {
          TextButton(
            onClick = onDismissUploadStatus,
            modifier = Modifier.testTag("browser_upload_dismiss_button"),
          ) {
            Text(stringResource(R.string.action_dismiss))
          }
        }
      }
    }
  }

  val downloadState = fileUiState.downloadState
  val downloadBanner = downloadState.errorBannerMessage ?: downloadState.statusBannerMessage
  val isDownloadError = !downloadState.errorBannerMessage.isNullOrBlank()
  AnimatedVisibility(visible = !downloadBanner.isNullOrBlank() || downloadState.activeDownloads.isNotEmpty()) {
    Surface(
      color = if (isDownloadError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("browser_download_status_banner"),
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.Download,
          contentDescription = null,
          tint = if (isDownloadError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
          modifier = Modifier.size(18.dp),
        )
        val message = downloadBanner ?: run {
          val active = downloadState.activeDownloads.values.firstOrNull()
          if (active != null) {
            "Downloading ${active.resolvedFilename} (${formatDownloadBytes(active.downloadedBytes, active.totalBytes)})"
          } else {
            ""
          }
        }
        Text(
          text = message,
          style = MaterialTheme.typography.bodySmall,
          color = if (isDownloadError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
          modifier = Modifier.weight(1f),
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        TextButton(
          onClick = onOpenDownloads,
          modifier = Modifier.testTag("browser_open_downloads_from_banner"),
        ) {
          Text(stringResource(R.string.downloads_title))
        }
        if (!downloadBanner.isNullOrBlank()) {
          TextButton(onClick = onDismissDownloadBanners) {
            Text(stringResource(R.string.action_dismiss))
          }
        }
      }
    }
  }

  val permMsg = fileUiState.permissionState.statusMessage
  AnimatedVisibility(visible = !permMsg.isNullOrBlank()) {
    Surface(
      color = MaterialTheme.colorScheme.surfaceContainerHigh,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("browser_permission_status_banner"),
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.Security,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(18.dp),
        )
        Text(
          text = permMsg.orEmpty(),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurface,
          modifier = Modifier.weight(1f),
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        TextButton(onClick = onDismissPermissionStatus) {
          Text(stringResource(R.string.action_dismiss))
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserNativeDialogsHost(
  fileViewModel: BrowserFileViewModel,
  fileUiState: BrowserFileUiState,
  activeTabId: String?,
  activePageUrl: String,
  navigationGenerationProvider: (profileId: String, tabId: String) -> Long?,
  isSitePermissionsSheetVisible: Boolean,
  onDismissSitePermissionsSheet: () -> Unit,
  onOpenDownloadsScreen: () -> Unit,
  launchPickerTrigger: Int,
  mediaVaultViewModel: MediaVaultViewModel? = null,
  isAutomationRunning: Boolean = false,
  onOpenMediaVaults: () -> Unit = {},
) {
  val context = LocalContext.current
  val downloadPrefs = remember(context) {
    context.getSharedPreferences(PREFS_DOWNLOAD_SAF, Context.MODE_PRIVATE)
  }
  var persistedDownloadTreeUri by remember {
    mutableStateOf(downloadPrefs.getString(KEY_DOWNLOAD_TREE_URI, null))
  }
  var activeUploadRequestIdForPicker by rememberSaveable { mutableStateOf<String?>(null) }
  var pendingQuickImportVaultId by rememberSaveable { mutableStateOf<String?>(null) }
  var dismissedVaultSheetRequestId by rememberSaveable { mutableStateOf<String?>(null) }
  var lastHandledManualTrigger by rememberSaveable { mutableStateOf(0) }
  var pendingDownloadForSaf by remember { mutableStateOf<Pair<PendingDownloadRequest, Boolean>?>(null) }
  var pendingPermissionForAndroidRuntime by remember { mutableStateOf<PendingWebsitePermissionRequest?>(null) }

  val vaultUiState = mediaVaultViewModel?.uiState?.collectAsStateWithLifecycle()?.value ?: MediaVaultUiState()

  // CRITICAL LIFECYCLE FIX: Register quick-import launcher directly in parent host (not inside ModalBottomSheet).
  val quickImportLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.StartActivityForResult(),
  ) { result ->
    val targetVaultId = pendingQuickImportVaultId
    pendingQuickImportVaultId = null
    if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
    val uris = VaultPickerHelpers.extractPickedUris(result.data)
    if (uris.isEmpty()) {
      mediaVaultViewModel?.reportError(
        VaultPickerHelpers.buildEmptySelectionDiagnostic(result.resultCode, result.data),
      )
      return@rememberLauncherForActivityResult
    }
    if (targetVaultId.isNullOrBlank()) return@rememberLauncherForActivityResult
    VaultPickerHelpers.takePersistableReadIfGranted(context, result.data, uris)
    mediaVaultViewModel?.importFilesIntoVault(vaultId = targetVaultId, uris = uris)
  }

  // Resilient Phone Files fallback launcher preserving resultCode & raw Intent extras.
  val phoneFilesLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.StartActivityForResult(),
  ) { result ->
    val reqId = activeUploadRequestIdForPicker
    activeUploadRequestIdForPicker = null
    if (reqId != null) {
      val req = fileUiState.uploadState.pendingRequest
      val currentGen = if (req != null) navigationGenerationProvider(req.profileId, req.tabId) else null
      if (result.resultCode != Activity.RESULT_OK) {
        fileViewModel.cancelPendingUpload(reqId, "File selection cancelled.")
      } else {
        val uris = VaultPickerHelpers.extractPickedUris(result.data)
        if (uris.isEmpty()) {
          fileViewModel.cancelPendingUpload(
            reqId,
            VaultPickerHelpers.buildEmptySelectionDiagnostic(result.resultCode, result.data),
          )
        } else {
          VaultPickerHelpers.takePersistableReadIfGranted(context, result.data, uris)
          fileViewModel.deliverSelectedUploadUris(
            context = context,
            requestId = reqId,
            uris = uris,
            currentTabId = activeTabId,
            currentNavigationGeneration = currentGen,
          )
        }
      }
    }
  }

  val singleDocumentLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument(),
  ) { uri ->
    val reqId = activeUploadRequestIdForPicker
    activeUploadRequestIdForPicker = null
    if (reqId != null) {
      val req = fileUiState.uploadState.pendingRequest
      val currentGen = if (req != null) navigationGenerationProvider(req.profileId, req.tabId) else null
      if (uri == null) {
        fileViewModel.cancelPendingUpload(reqId, "File selection cancelled.")
      } else {
        fileViewModel.deliverSelectedUploadUris(
          context = context,
          requestId = reqId,
          uris = listOf(uri),
          currentTabId = activeTabId,
          currentNavigationGeneration = currentGen,
        )
      }
    }
  }

  val multiDocumentLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenMultipleDocuments(),
  ) { uris ->
    val reqId = activeUploadRequestIdForPicker
    activeUploadRequestIdForPicker = null
    if (reqId != null) {
      val req = fileUiState.uploadState.pendingRequest
      val currentGen = if (req != null) navigationGenerationProvider(req.profileId, req.tabId) else null
      if (uris.isEmpty()) {
        fileViewModel.cancelPendingUpload(reqId, "File selection cancelled.")
      } else {
        fileViewModel.deliverSelectedUploadUris(
          context = context,
          requestId = reqId,
          uris = uris,
          currentTabId = activeTabId,
          currentNavigationGeneration = currentGen,
        )
      }
    }
  }

  val createDocumentLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("*/*"),
  ) { uri ->
    val pendingPair = pendingDownloadForSaf
    pendingDownloadForSaf = null
    if (pendingPair != null) {
      val (req, dangerConfirmed) = pendingPair
      if (uri == null) {
        fileViewModel.declinePendingDownload(req.requestId, pageUrl = activePageUrl)
      } else {
        fileViewModel.startApprovedDownload(
          requestId = req.requestId,
          destinationUri = uri,
          dangerousRiskConfirmed = dangerConfirmed,
          persistedTreeUri = persistedDownloadTreeUri,
          pageUrl = activePageUrl,
        )
      }
    }
  }

  val selectDownloadFolderLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocumentTree(),
  ) { treeUri ->
    if (treeUri != null) {
      val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
      runCatching { context.contentResolver.takePersistableUriPermission(treeUri, flags) }
      val str = treeUri.toString()
      downloadPrefs.edit().putString(KEY_DOWNLOAD_TREE_URI, str).apply()
      persistedDownloadTreeUri = str
    }
  }

  val runtimePermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestMultiplePermissions(),
  ) { grantMap ->
    val req = pendingPermissionForAndroidRuntime
    pendingPermissionForAndroidRuntime = null
    if (req != null) {
      val allGranted = req.permissions.all { permType ->
        if (permType == com.uab.browser.WebsitePermissionType.GEOLOCATION) {
          permType.androidPermissions.any { grantMap[it] == true }
        } else {
          permType.androidPermissions.all { grantMap[it] == true }
        }
      }
      val currentGen = navigationGenerationProvider(req.profileId, req.tabId)
      fileViewModel.approvePendingPermission(
        requestId = req.requestId,
        androidPermissionsGranted = allGranted,
        currentNavigationGeneration = currentGen,
        pageUrl = activePageUrl,
      )
    }
  }

  val activeProfileId = fileUiState.activeProfile?.id
  val pendingUpload = fileUiState.uploadState.pendingRequest?.takeIf {
    activeProfileId == null || it.profileId == activeProfileId
  }
  val manuallyTriggeredThisRequest = launchPickerTrigger > lastHandledManualTrigger
  LaunchedEffect(launchPickerTrigger, pendingUpload?.requestId) {
    if (pendingUpload != null && launchPickerTrigger > lastHandledManualTrigger) {
      lastHandledManualTrigger = launchPickerTrigger
      dismissedVaultSheetRequestId = null
    }
  }

  val launchSystemPhoneFiles: (com.uab.browser.PendingFileUploadRequest) -> Unit = { req ->
    activeUploadRequestIdForPicker = req.requestId
    dismissedVaultSheetRequestId = req.requestId
    val mimeArray = req.pickerMimeTypes.ifEmpty { listOf("*/*") }.toTypedArray()
    VaultPickerHelpers.launchFilePicker(
      launcher = phoneFilesLauncher,
      mimeTypes = mimeArray,
      allowMultiple = req.allowMultiple,
      onError = {
        activeUploadRequestIdForPicker = null
        fileViewModel.cancelPendingUpload(req.requestId, "Unable to open system file picker.")
      },
    )
  }

  // If no MediaVaultViewModel is provided, fall back directly to the resilient Phone Files picker.
  LaunchedEffect(pendingUpload?.requestId, isAutomationRunning, mediaVaultViewModel != null) {
    val req = pendingUpload ?: return@LaunchedEffect
    if (isAutomationRunning && !manuallyTriggeredThisRequest) return@LaunchedEffect
    if (mediaVaultViewModel == null && activeUploadRequestIdForPicker != req.requestId) {
      launchSystemPhoneFiles(req)
    }
  }

  // Curated Upload Vault Picker Sheet — skipped while automation is running unless user tapped Choose File.
  if (
    pendingUpload != null &&
    mediaVaultViewModel != null &&
    dismissedVaultSheetRequestId != pendingUpload.requestId &&
    (!isAutomationRunning || manuallyTriggeredThisRequest)
  ) {
    MediaVaultUploadPickerSheet(
      pendingRequest = pendingUpload,
      vaultUiState = vaultUiState,
      onSelectVaultFiles = { vault, items ->
        val descriptors = mediaVaultViewModel.resolveUploadDescriptors(vault, items)
        val currentGen = navigationGenerationProvider(pendingUpload.profileId, pendingUpload.tabId)
        dismissedVaultSheetRequestId = pendingUpload.requestId
        if (descriptors.isEmpty()) {
          fileViewModel.cancelPendingUpload(
            pendingUpload.requestId,
            "Selected vault files could not be opened securely.",
          )
        } else {
          fileViewModel.deliverSelectedUploadDescriptors(
            requestId = pendingUpload.requestId,
            descriptors = descriptors,
            currentTabId = activeTabId,
            currentNavigationGeneration = currentGen,
          )
        }
      },
      onQuickAddPhotos = { vaultId ->
        pendingQuickImportVaultId = vaultId
        VaultPickerHelpers.launchPhotoPicker(
          context = context,
          launcher = quickImportLauncher,
          onError = { err ->
            pendingQuickImportVaultId = null
            mediaVaultViewModel.reportError(err)
          },
        )
      },
      onQuickAddFiles = { vaultId ->
        pendingQuickImportVaultId = vaultId
        VaultPickerHelpers.launchFilePicker(
          launcher = quickImportLauncher,
          onError = { err ->
            pendingQuickImportVaultId = null
            mediaVaultViewModel.reportError(err)
          },
        )
      },
      onRefreshSafVault = { vault -> mediaVaultViewModel.refreshSafVault(vault) },
      onUsePhoneFiles = { launchSystemPhoneFiles(pendingUpload) },
      onOpenManageVaults = {
        dismissedVaultSheetRequestId = pendingUpload.requestId
        onOpenMediaVaults()
      },
      onDismiss = {
        dismissedVaultSheetRequestId = pendingUpload.requestId
        fileViewModel.cancelPendingUpload(pendingUpload.requestId, "File selection cancelled.")
      },
    )
  }

  // 1. Download Approval & Dangerous-File Warning Dialog
  fileUiState.downloadState.pendingRequest
    ?.takeIf { activeProfileId == null || it.profileId == activeProfileId }
    ?.let { req ->
    var dangerAcknowledged by remember(req.requestId) { mutableStateOf(false) }
    val hasAutoFolder = !persistedDownloadTreeUri.isNullOrBlank()
    AlertDialog(
      onDismissRequest = { fileViewModel.declinePendingDownload(req.requestId, pageUrl = activePageUrl) },
      title = {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
            imageVector = if (req.isDangerous) Icons.Rounded.WarningAmber else Icons.Rounded.Download,
            contentDescription = null,
            tint = if (req.isDangerous) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
          )
          Text(
            text = stringResource(
              if (req.isDangerous) R.string.download_dangerous_title else R.string.download_confirm_title
            ),
          )
        }
      },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            text = req.resolvedFilename,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
          )
          Text(
            text = "Origin: ${req.origin}",
            style = MaterialTheme.typography.bodySmall,
            fontFamily = JetBrainsMonoFontFamily,
          )
          Text(
            text = "Type: ${req.mimeType} • Size: ${formatDownloadBytes(0L, req.contentLength)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Surface(
            onClick = { runCatching { selectDownloadFolderLauncher.launch(null) } },
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .testTag("download_auto_folder_picker"),
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.FolderOpen,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = if (hasAutoFolder) {
                  stringResource(R.string.download_auto_folder_ready)
                } else {
                  stringResource(R.string.download_auto_folder_set)
                },
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
              )
            }
          }
          if (req.isDangerous) {
            Surface(
              color = MaterialTheme.colorScheme.errorContainer,
              shape = RoundedCornerShape(10.dp),
            ) {
              Text(
                text = req.dangerReason.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(10.dp),
              )
            }
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Checkbox(
                checked = dangerAcknowledged,
                onCheckedChange = { dangerAcknowledged = it },
                modifier = Modifier.testTag("download_danger_ack_checkbox"),
              )
              Text(
                text = stringResource(R.string.download_danger_ack_label),
                style = MaterialTheme.typography.bodySmall,
              )
            }
          }
        }
      },
      confirmButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          if (hasAutoFolder) {
            OutlinedButton(
              onClick = {
                val created = createDocumentInTree(
                  context = context,
                  treeUriString = persistedDownloadTreeUri!!,
                  mimeType = req.mimeType,
                  displayName = req.resolvedFilename,
                )
                if (created != null) {
                  fileViewModel.startApprovedDownload(
                    requestId = req.requestId,
                    destinationUri = created,
                    dangerousRiskConfirmed = dangerAcknowledged,
                    persistedTreeUri = persistedDownloadTreeUri,
                    pageUrl = activePageUrl,
                  )
                } else {
                  pendingDownloadForSaf = req to dangerAcknowledged
                  runCatching { createDocumentLauncher.launch(req.resolvedFilename) }
                }
              },
              enabled = !req.isDangerous || dangerAcknowledged,
              modifier = Modifier.testTag("download_save_to_folder_button"),
            ) {
              Text(stringResource(R.string.download_save_to_folder))
            }
          }
          Button(
            onClick = {
              pendingDownloadForSaf = req to dangerAcknowledged
              runCatching {
                createDocumentLauncher.launch(req.resolvedFilename)
              }.onFailure {
                pendingDownloadForSaf = null
                fileViewModel.declinePendingDownload(req.requestId, pageUrl = activePageUrl)
              }
            },
            enabled = !req.isDangerous || dangerAcknowledged,
            colors = if (req.isDangerous) {
              ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            } else {
              ButtonDefaults.buttonColors()
            },
            modifier = Modifier.testTag("download_choose_location_button"),
          ) {
            Text(stringResource(R.string.download_choose_destination))
          }
        }
      },
      dismissButton = {
        TextButton(
          onClick = { fileViewModel.declinePendingDownload(req.requestId, pageUrl = activePageUrl) },
          modifier = Modifier.testTag("download_decline_button"),
        ) {
          Text(stringResource(R.string.downloads_cancel))
        }
      },
      modifier = Modifier.testTag("download_approval_dialog"),
    )
  }

  // 2. Website Permission Request Dialog (Camera, Microphone, Geolocation)
  fileUiState.permissionState.pendingRequest
    ?.takeIf { activeProfileId == null || it.profileId == activeProfileId }
    ?.let { req ->
    val resourceList = req.permissions.joinToString(", ") { it.displayName }
    AlertDialog(
      onDismissRequest = { fileViewModel.denyPendingPermission(req.requestId, pageUrl = activePageUrl) },
      title = {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.Security,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
          )
          Text(stringResource(R.string.permission_prompt_title))
        }
      },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            text = req.origin,
            style = MaterialTheme.typography.titleSmall,
            fontFamily = JetBrainsMonoFontFamily,
            fontWeight = FontWeight.SemiBold,
          )
          Text(
            text = "This website is requesting access to: $resourceList.",
            style = MaterialTheme.typography.bodyMedium,
          )
          Text(
            text = stringResource(R.string.permission_prompt_scope_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      },
      confirmButton = {
        Button(
          onClick = {
            val missingPermissions = req.requiredAndroidPermissions.filter { perm ->
              ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
            }
            val alreadySatisfied = req.permissions.all { permType ->
              if (permType == com.uab.browser.WebsitePermissionType.GEOLOCATION) {
                permType.androidPermissions.any {
                  ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
                }
              } else {
                permType.androidPermissions.all {
                  ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
                }
              }
            }
            if (alreadySatisfied || missingPermissions.isEmpty()) {
              val currentGen = navigationGenerationProvider(req.profileId, req.tabId)
              fileViewModel.approvePendingPermission(
                requestId = req.requestId,
                androidPermissionsGranted = true,
                currentNavigationGeneration = currentGen,
                pageUrl = activePageUrl,
              )
            } else {
              pendingPermissionForAndroidRuntime = req
              runtimePermissionLauncher.launch(missingPermissions.toTypedArray())
            }
          },
          modifier = Modifier.testTag("website_permission_allow_button"),
        ) {
          Text(stringResource(R.string.permission_allow_once))
        }
      },
      dismissButton = {
        TextButton(
          onClick = { fileViewModel.denyPendingPermission(req.requestId, pageUrl = activePageUrl) },
          modifier = Modifier.testTag("website_permission_deny_button"),
        ) {
          Text(stringResource(R.string.permission_deny))
        }
      },
      modifier = Modifier.testTag("website_permission_dialog"),
    )
  }

  // 3. Native JavaScript Alert / Confirm / Prompt Dialogs
  fileUiState.pendingJsDialog
    ?.takeIf { activeProfileId == null || it.profileId == activeProfileId }
    ?.let { dlg ->
    NativeJsDialogView(
      dialog = dlg,
      onConfirm = { promptVal ->
        fileViewModel.confirmJsDialog(dlg.dialogId, promptVal, pageUrl = activePageUrl)
      },
      onCancel = {
        fileViewModel.cancelJsDialog(dlg.dialogId, pageUrl = activePageUrl)
      },
    )
  }

  // 4. In-Browser Site Permissions Quick Sheet
  if (isSitePermissionsSheetVisible) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val currentOrigin = BrowserFileSecurityPolicy.extractOrigin(activePageUrl)
    val originRecords = fileUiState.sitePermissions.filter { it.origin == currentOrigin }
    ModalBottomSheet(
      onDismissRequest = onDismissSitePermissionsSheet,
      sheetState = sheetState,
      modifier = Modifier.testTag("site_permissions_sheet"),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = stringResource(R.string.site_permissions_sheet_title),
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.SemiBold,
        )
        Text(
          text = currentOrigin,
          style = MaterialTheme.typography.bodySmall,
          fontFamily = JetBrainsMonoFontFamily,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (originRecords.isEmpty()) {
          Text(
            text = stringResource(R.string.site_permissions_none_for_site),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        } else {
          originRecords.forEach { rec ->
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = rec.permissionType.displayName,
                  style = MaterialTheme.typography.bodyMedium,
                  fontWeight = FontWeight.Medium,
                )
                Text(
                  text = rec.decision.name,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              OutlinedButton(
                onClick = { fileViewModel.revokePermission(rec.origin, rec.permissionType) },
                modifier = Modifier.minimumInteractiveComponentSize(),
              ) {
                Text(stringResource(R.string.permissions_revoke))
              }
            }
          }
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.End,
        ) {
          TextButton(
            onClick = {
              onDismissSitePermissionsSheet()
              onOpenDownloadsScreen()
            },
            modifier = Modifier.testTag("site_permissions_manage_all_button"),
          ) {
            Text(stringResource(R.string.site_permissions_manage_all))
          }
        }
        Spacer(modifier = Modifier.height(12.dp))
      }
    }
  }
}

@Composable
private fun NativeJsDialogView(
  dialog: PendingJsDialog,
  onConfirm: (String?) -> Unit,
  onCancel: () -> Unit,
) {
  var promptInput by remember(dialog.dialogId) { mutableStateOf(dialog.defaultPromptValue) }
  val testTagName = when (dialog.type) {
    JsDialogType.ALERT -> "js_alert_dialog"
    JsDialogType.CONFIRM -> "js_confirm_dialog"
    JsDialogType.PROMPT -> "js_prompt_dialog"
  }
  AlertDialog(
    onDismissRequest = onCancel,
    title = {
      Column {
        Text(
          text = when (dialog.type) {
            JsDialogType.ALERT -> stringResource(R.string.js_dialog_alert_title)
            JsDialogType.CONFIRM -> stringResource(R.string.js_dialog_confirm_title)
            JsDialogType.PROMPT -> stringResource(R.string.js_dialog_prompt_title)
          },
          style = MaterialTheme.typography.titleMedium,
        )
        Text(
          text = dialog.origin,
          style = MaterialTheme.typography.bodySmall,
          fontFamily = JetBrainsMonoFontFamily,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (dialog.message.isNotBlank()) {
          Text(
            text = dialog.message,
            style = MaterialTheme.typography.bodyMedium,
          )
        }
        if (dialog.type == JsDialogType.PROMPT) {
          OutlinedTextField(
            value = promptInput,
            onValueChange = { promptInput = it },
            singleLine = true,
            label = { Text(stringResource(R.string.js_dialog_prompt_input_label)) },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("js_prompt_input"),
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          onConfirm(if (dialog.type == JsDialogType.PROMPT) promptInput else null)
        },
        modifier = Modifier.testTag("js_dialog_confirm_button"),
      ) {
        Text(stringResource(R.string.js_dialog_ok))
      }
    },
    dismissButton = if (dialog.type != JsDialogType.ALERT) {
      {
        TextButton(
          onClick = onCancel,
          modifier = Modifier.testTag("js_dialog_cancel_button"),
        ) {
          Text(stringResource(R.string.downloads_cancel))
        }
      }
    } else {
      null
    },
    modifier = Modifier.testTag(testTagName),
  )
}

internal const val PREFS_DOWNLOAD_SAF = "uab_download_prefs"
internal const val KEY_DOWNLOAD_TREE_URI = "download_tree_uri"

internal fun createDocumentInTree(
  context: Context,
  treeUriString: String,
  mimeType: String,
  displayName: String,
): Uri? = runCatching {
  val treeUri = Uri.parse(treeUriString)
  val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
  val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
  DocumentsContract.createDocument(
    context.contentResolver,
    parentDocUri,
    mimeType.ifBlank { "application/octet-stream" },
    displayName.ifBlank { "download" },
  )
}.getOrNull()
