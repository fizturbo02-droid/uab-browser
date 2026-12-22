package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.BrowserFileUiState
import com.example.viewmodel.BrowserFileViewModel
import com.uab.browser.BrowserDownloadItem
import com.uab.browser.DownloadStatus
import com.uab.browser.SitePermissionRecord
import com.uab.browser.WebsitePermissionDecision
import com.uab.browser.WebsitePermissionType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
  viewModel: BrowserFileViewModel,
  onNavigateBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  DownloadsScreenContent(
    uiState = uiState,
    onNavigateBack = onNavigateBack,
    onCancelDownload = viewModel::cancelActiveDownload,
    onDeleteDownload = viewModel::deleteDownload,
    onClearFinishedDownloads = viewModel::clearFinishedDownloads,
    onRevokePermission = viewModel::revokePermission,
    onRevokeAllForOrigin = viewModel::revokeAllPermissionsForOrigin,
    onDismissBanners = {
      viewModel.dismissDownloadBanners()
      viewModel.dismissPermissionStatus()
    },
    modifier = modifier,
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreenContent(
  uiState: BrowserFileUiState,
  onNavigateBack: () -> Unit,
  onCancelDownload: (String) -> Unit,
  onDeleteDownload: (String) -> Unit,
  onClearFinishedDownloads: () -> Unit,
  onRevokePermission: (String, WebsitePermissionType) -> Unit,
  onRevokeAllForOrigin: (String) -> Unit,
  onDismissBanners: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var selectedTab by rememberSaveable { mutableIntStateOf(0) }
  val activeDownloads = uiState.downloadState.activeDownloads.values.sortedByDescending { it.createdAtMillis }
  val historyItems = uiState.downloadHistory.filterNot { it.id in uiState.downloadState.activeDownloads }

  Column(
    modifier = modifier
      .fillMaxSize()
      .testTag("downloads_screen"),
  ) {
    TopAppBar(
      title = {
        Column {
          Text(
            text = stringResource(R.string.downloads_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
          )
          Text(
            text = "Profile: ${uiState.activeProfile?.profileName ?: "Default"}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      },
      navigationIcon = {
        IconButton(
          onClick = onNavigateBack,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("downloads_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.downloads_back_cd),
          )
        }
      },
      actions = {
        if (selectedTab == 0 && historyItems.isNotEmpty()) {
          TextButton(
            onClick = onClearFinishedDownloads,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("downloads_clear_finished_button"),
          ) {
            Text(stringResource(R.string.downloads_clear_finished))
          }
        }
      },
    )

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 6.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      FilterChip(
        selected = selectedTab == 0,
        onClick = { selectedTab = 0 },
        label = {
          val total = activeDownloads.size + historyItems.size
          Text(stringResource(R.string.downloads_tab_files) + if (total > 0) " ($total)" else "")
        },
        modifier = Modifier.testTag("downloads_tab_files"),
      )
      FilterChip(
        selected = selectedTab == 1,
        onClick = { selectedTab = 1 },
        label = {
          Text(
            stringResource(R.string.downloads_tab_permissions) +
              if (uiState.sitePermissions.isNotEmpty()) " (${uiState.sitePermissions.size})" else ""
          )
        },
        modifier = Modifier.testTag("downloads_tab_permissions"),
      )
    }

    val bannerMsg = uiState.downloadState.errorBannerMessage
      ?: uiState.downloadState.statusBannerMessage
      ?: uiState.permissionState.statusMessage
    val isErrorBanner = !uiState.downloadState.errorBannerMessage.isNullOrBlank()
    if (!bannerMsg.isNullOrBlank()) {
      Surface(
        color = if (isErrorBanner) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 4.dp)
          .testTag("downloads_status_banner"),
        shape = RoundedCornerShape(12.dp),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = bannerMsg,
            style = MaterialTheme.typography.bodySmall,
            color = if (isErrorBanner) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.weight(1f),
          )
          TextButton(onClick = onDismissBanners) {
            Text("Dismiss")
          }
        }
      }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))

    Box(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth(),
      contentAlignment = Alignment.TopCenter,
    ) {
      if (selectedTab == 0) {
        DownloadsListSection(
          activeDownloads = activeDownloads,
          historyItems = historyItems,
          onCancelDownload = onCancelDownload,
          onDeleteDownload = onDeleteDownload,
        )
      } else {
        WebsitePermissionsSection(
          records = uiState.sitePermissions,
          onRevokePermission = onRevokePermission,
          onRevokeAllForOrigin = onRevokeAllForOrigin,
        )
      }
    }
  }
}

@Composable
private fun DownloadsListSection(
  activeDownloads: List<BrowserDownloadItem>,
  historyItems: List<BrowserDownloadItem>,
  onCancelDownload: (String) -> Unit,
  onDeleteDownload: (String) -> Unit,
) {
  if (activeDownloads.isEmpty() && historyItems.isEmpty()) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(24.dp)
        .testTag("downloads_empty_state"),
      verticalArrangement = Arrangement.Center,
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Icon(
        imageVector = Icons.Rounded.Download,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(48.dp),
      )
      Spacer(modifier = Modifier.height(12.dp))
      Text(
        text = stringResource(R.string.downloads_empty_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
      )
      Spacer(modifier = Modifier.height(6.dp))
      Text(
        text = stringResource(R.string.downloads_empty_desc),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    return
  }

  LazyColumn(
    modifier = Modifier
      .fillMaxWidth()
      .widthIn(max = 680.dp)
      .testTag("downloads_list"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    if (activeDownloads.isNotEmpty()) {
      item(key = "active_header") {
        Text(
          text = stringResource(R.string.downloads_active_section),
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.primary,
          fontWeight = FontWeight.SemiBold,
        )
      }
      items(activeDownloads, key = { "active_${it.id}" }) { item ->
        DownloadItemCard(
          item = item,
          onCancel = { onCancelDownload(item.id) },
          onDelete = { onDeleteDownload(item.id) },
        )
      }
    }

    if (historyItems.isNotEmpty()) {
      item(key = "history_header") {
        Text(
          text = stringResource(R.string.downloads_history_section),
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.padding(top = if (activeDownloads.isNotEmpty()) 8.dp else 0.dp),
        )
      }
      items(historyItems, key = { "hist_${it.id}" }) { item ->
        DownloadItemCard(
          item = item,
          onCancel = { onCancelDownload(item.id) },
          onDelete = { onDeleteDownload(item.id) },
        )
      }
    }
  }
}

@Composable
private fun DownloadItemCard(
  item: BrowserDownloadItem,
  onCancel: () -> Unit,
  onDelete: () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(
      containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ),
    border = BorderStroke(
      width = 1.dp,
      color = if (item.status == DownloadStatus.BLOCKED || item.status == DownloadStatus.FAILED) {
        MaterialTheme.colorScheme.error.copy(alpha = 0.4f)
      } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
      },
    ),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("download_card_${item.id}"),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        val statusIcon = when (item.status) {
          DownloadStatus.COMPLETED -> Icons.Rounded.CheckCircle
          DownloadStatus.FAILED -> Icons.Rounded.ErrorOutline
          DownloadStatus.BLOCKED -> Icons.Rounded.Block
          DownloadStatus.CANCELLED -> Icons.Rounded.Cancel
          else -> Icons.Rounded.Download
        }
        val statusTint = when (item.status) {
          DownloadStatus.COMPLETED -> MaterialTheme.colorScheme.secondary
          DownloadStatus.FAILED, DownloadStatus.BLOCKED -> MaterialTheme.colorScheme.error
          DownloadStatus.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
          else -> MaterialTheme.colorScheme.primary
        }
        Icon(
          imageVector = statusIcon,
          contentDescription = item.status.name,
          tint = statusTint,
          modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = item.resolvedFilename,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = item.origin,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = JetBrainsMonoFontFamily,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        if (item.isActive) {
          OutlinedButton(
            onClick = onCancel,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("download_cancel_${item.id}"),
          ) {
            Text(stringResource(R.string.downloads_cancel))
          }
        } else {
          IconButton(
            onClick = onDelete,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("download_delete_${item.id}"),
          ) {
            Icon(
              imageVector = Icons.Rounded.DeleteOutline,
              contentDescription = stringResource(R.string.downloads_delete_cd),
            )
          }
        }
      }

      if (item.status == DownloadStatus.DOWNLOADING) {
        val fraction = item.progressFraction
        if (fraction != null) {
          LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
              .fillMaxWidth()
              .height(6.dp),
          )
        } else {
          LinearProgressIndicator(
            modifier = Modifier
              .fillMaxWidth()
              .height(6.dp),
          )
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "${item.status.name} • ${item.mimeType}",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
          text = formatDownloadBytes(item.downloadedBytes, item.totalBytes),
          style = MaterialTheme.typography.labelSmall,
          fontFamily = JetBrainsMonoFontFamily,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      if (item.isDangerousType) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.WarningAmber,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(16.dp),
          )
          Text(
            text = stringResource(R.string.downloads_dangerous_type_badge),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
          )
        }
      }

      if (!item.errorMessage.isNullOrBlank()) {
        Text(
          text = item.errorMessage.orEmpty(),
          style = MaterialTheme.typography.bodySmall,
          color = if (item.status == DownloadStatus.CANCELLED) {
            MaterialTheme.colorScheme.onSurfaceVariant
          } else {
            MaterialTheme.colorScheme.error
          },
        )
      }
    }
  }
}

@Composable
private fun WebsitePermissionsSection(
  records: List<SitePermissionRecord>,
  onRevokePermission: (String, WebsitePermissionType) -> Unit,
  onRevokeAllForOrigin: (String) -> Unit,
) {
  LazyColumn(
    modifier = Modifier
      .fillMaxWidth()
      .widthIn(max = 680.dp)
      .testTag("site_permissions_list"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    item(key = "perm_policy_notice") {
      Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier.padding(12.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector = Icons.Rounded.Security,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
          )
          Text(
            text = stringResource(R.string.permissions_policy_notice),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }

    if (records.isEmpty()) {
      item(key = "perm_empty") {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 36.dp)
            .testTag("site_permissions_empty"),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(
            text = stringResource(R.string.permissions_empty_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
          )
          Text(
            text = stringResource(R.string.permissions_empty_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    } else {
      val groupedByOrigin = records.groupBy { it.origin }
      groupedByOrigin.forEach { (origin, originRecords) ->
        item(key = "origin_$origin") {
          Card(
            colors = CardDefaults.cardColors(
              containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("site_permission_origin_card_$origin"),
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = origin,
                  style = MaterialTheme.typography.titleSmall,
                  fontFamily = JetBrainsMonoFontFamily,
                  fontWeight = FontWeight.SemiBold,
                  modifier = Modifier.weight(1f),
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                TextButton(
                  onClick = { onRevokeAllForOrigin(origin) },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("revoke_all_$origin"),
                ) {
                  Text(stringResource(R.string.permissions_revoke_all))
                }
              }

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
                      text = when (rec.decision) {
                        WebsitePermissionDecision.GRANTED_ONCE -> "Granted once (prompts again next time)"
                        WebsitePermissionDecision.DENIED -> "Denied"
                        WebsitePermissionDecision.REVOKED -> "Revoked"
                      },
                      style = MaterialTheme.typography.bodySmall,
                      color = when (rec.decision) {
                        WebsitePermissionDecision.GRANTED_ONCE -> MaterialTheme.colorScheme.secondary
                        WebsitePermissionDecision.DENIED -> MaterialTheme.colorScheme.error
                        WebsitePermissionDecision.REVOKED -> MaterialTheme.colorScheme.onSurfaceVariant
                      },
                    )
                  }
                  if (rec.decision != WebsitePermissionDecision.REVOKED) {
                    OutlinedButton(
                      onClick = { onRevokePermission(rec.origin, rec.permissionType) },
                      modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("revoke_permission_${rec.id}"),
                    ) {
                      Text(stringResource(R.string.permissions_revoke))
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

internal fun formatDownloadBytes(downloaded: Long, total: Long): String {
  fun human(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format("%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
  }
  return when {
    total > 0L && downloaded < total -> "${human(downloaded)} / ${human(total)}"
    total > 0L -> human(total)
    downloaded > 0L -> human(downloaded)
    else -> "Unknown size"
  }
}
