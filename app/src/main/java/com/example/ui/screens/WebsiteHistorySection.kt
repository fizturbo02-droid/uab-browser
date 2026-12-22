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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.ProfileAvatarBadge
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.uab.core.UrlNormalizer
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileAvatarIcon
import com.uab.profiles.ProfileAvatarPalette
import com.uab.storage.entities.BrowserHistoryEntity
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

private data class HistoryDaySection(
  val key: String,
  val label: String,
  val entries: List<BrowserHistoryEntity>,
)

@Composable
private fun rememberGroupedHistory(
  entries: List<BrowserHistoryEntity>,
  searchQuery: String,
): List<HistoryDaySection> {
  val todayLabel = stringResource(R.string.website_history_group_today)
  val yesterdayLabel = stringResource(R.string.website_history_group_yesterday)
  return remember(entries, searchQuery, todayLabel, yesterdayLabel) {
    val trimmed = searchQuery.trim().lowercase()
    val filtered = if (trimmed.isEmpty()) {
      entries
    } else {
      entries.filter { entry ->
        entry.title.lowercase().contains(trimmed) ||
          entry.url.lowercase().contains(trimmed) ||
          UrlNormalizer.extractHost(entry.url).lowercase().contains(trimmed)
      }
    }
    if (filtered.isEmpty()) return@remember emptyList()

    val nowCal = Calendar.getInstance()
    val todayYear = nowCal.get(Calendar.YEAR)
    val todayDay = nowCal.get(Calendar.DAY_OF_YEAR)
    val yesterdayCal = (nowCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    val yesterdayYear = yesterdayCal.get(Calendar.YEAR)
    val yesterdayDay = yesterdayCal.get(Calendar.DAY_OF_YEAR)
    val dayFormatter = DateFormat.getDateInstance(DateFormat.MEDIUM)

    val grouped = LinkedHashMap<String, Pair<String, MutableList<BrowserHistoryEntity>>>()
    filtered.forEach { entry ->
      val cal = Calendar.getInstance().apply { timeInMillis = entry.visitedAtMillis }
      val year = cal.get(Calendar.YEAR)
      val day = cal.get(Calendar.DAY_OF_YEAR)
      val (key, label) = when {
        year == todayYear && day == todayDay -> "today" to todayLabel
        year == yesterdayYear && day == yesterdayDay -> "yesterday" to yesterdayLabel
        else -> "$year-$day" to dayFormatter.format(Date(entry.visitedAtMillis))
      }
      val bucket = grouped.getOrPut(key) { label to mutableListOf() }
      bucket.second.add(entry)
    }
    grouped.entries.map { (key, value) ->
      HistoryDaySection(key = key, label = value.first, entries = value.second)
    }
  }
}

@Composable
fun WebsiteHistorySheetContent(
  activeProfile: BrowserProfile?,
  entries: List<BrowserHistoryEntity>,
  searchQuery: String,
  onSearchQueryChanged: (String) -> Unit,
  onOpenUrl: (String, Boolean) -> Unit,
  onDeleteEntry: (Long) -> Unit,
  onClearHistory: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val profileName = activeProfile?.profileName ?: "Default"
  var confirmClearVisible by remember { mutableStateOf(false) }
  val sections = rememberGroupedHistory(entries = entries, searchQuery = searchQuery)

  Column(
    modifier = modifier
      .fillMaxWidth()
      .heightIn(max = 580.dp)
      .padding(horizontal = 16.dp)
      .padding(bottom = 24.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.weight(1f),
      ) {
        ProfileAvatarBadge(
          colorHex = activeProfile?.avatarColor ?: ProfileAvatarPalette.colors.first(),
          icon = activeProfile?.avatarIcon ?: ProfileAvatarIcon.PERSON,
          size = 32.dp,
        )
        Column {
          Text(
            text = stringResource(R.string.website_history_title),
            style = MaterialTheme.typography.titleMedium,
          )
          Text(
            text = stringResource(R.string.website_history_profile_badge_fmt, profileName, entries.size),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      if (entries.isNotEmpty()) {
        TextButton(
          onClick = { confirmClearVisible = true },
          colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("website_history_clear_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.DeleteSweep,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Spacer(modifier = Modifier.width(4.dp))
          Text(stringResource(R.string.website_history_clear_button))
        }
      }
    }

    WebsiteHistorySearchField(
      query = searchQuery,
      onQueryChanged = onSearchQueryChanged,
      testTag = "website_history_sheet_search",
    )

    if (sections.isEmpty()) {
      WebsiteHistoryEmptyCard(
        profileName = profileName,
        isSearching = searchQuery.isNotBlank(),
        onOpenBrowser = null,
        modifier = Modifier.fillMaxWidth(),
      )
    } else {
      LazyColumn(
        modifier = Modifier
          .fillMaxWidth()
          .weight(1f, fill = false)
          .testTag("website_history_sheet_list"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 8.dp),
      ) {
        sections.forEach { section ->
          item(key = "sheet_header_${section.key}") {
            HistorySectionHeader(label = section.label)
          }
          items(section.entries, key = { "sheet_entry_${it.id}_${it.visitedAtMillis}" }) { entry ->
            WebsiteHistoryEntryCard(
              entry = entry,
              onOpenCurrentTab = { onOpenUrl(entry.url, false) },
              onOpenNewTab = { onOpenUrl(entry.url, true) },
              onDelete = { onDeleteEntry(entry.id) },
            )
          }
        }
      }
    }
  }

  if (confirmClearVisible) {
    ClearProfileHistoryDialog(
      profileName = profileName,
      onConfirm = {
        confirmClearVisible = false
        onClearHistory()
      },
      onDismiss = { confirmClearVisible = false },
    )
  }
}

@Composable
fun ProfileWebsiteHistoryPane(
  profiles: List<BrowserProfile>,
  activeProfileId: String?,
  selectedProfileId: String?,
  entries: List<BrowserHistoryEntity>,
  searchQuery: String,
  onSelectProfile: (String) -> Unit,
  onSearchQueryChanged: (String) -> Unit,
  onOpenEntry: (url: String, inNewTab: Boolean, targetProfileId: String) -> Unit,
  onDeleteEntry: (entryId: Long, profileId: String) -> Unit,
  onClearHistory: (profileId: String) -> Unit,
  onOpenBrowser: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val effectiveProfile = profiles.firstOrNull { it.id == selectedProfileId }
    ?: profiles.firstOrNull { it.id == activeProfileId }
    ?: profiles.firstOrNull()
  val effectiveProfileId = effectiveProfile?.id ?: activeProfileId.orEmpty()
  val effectiveProfileName = effectiveProfile?.profileName ?: "Default"
  var confirmClearVisible by remember(effectiveProfileId) { mutableStateOf(false) }
  val sections = rememberGroupedHistory(entries = entries, searchQuery = searchQuery)

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .testTag("website_history_screen_list"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    item {
      Column(
        modifier = Modifier
          .widthIn(max = 760.dp)
          .fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.website_history_title),
              style = MaterialTheme.typography.headlineSmall,
            )
            Text(
              text = stringResource(R.string.website_history_subtitle),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          if (entries.isNotEmpty() && effectiveProfileId.isNotBlank()) {
            TextButton(
              onClick = { confirmClearVisible = true },
              colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("website_history_screen_clear_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.DeleteSweep,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(stringResource(R.string.website_history_clear_button))
            }
          }
        }

        if (profiles.isNotEmpty()) {
          LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("website_history_profile_selector"),
          ) {
            items(profiles, key = { it.id }) { profile ->
              val selected = profile.id == effectiveProfileId
              val label = if (profile.id == activeProfileId) {
                "${profile.profileName} (${stringResource(R.string.profiles_active_badge)})"
              } else {
                profile.profileName
              }
              FilterChip(
                selected = selected,
                onClick = { onSelectProfile(profile.id) },
                leadingIcon = {
                  ProfileAvatarBadge(
                    colorHex = profile.avatarColor,
                    icon = profile.avatarIcon,
                    size = 18.dp,
                  )
                },
                label = {
                  Text(
                    text = label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("website_history_profile_chip_${profile.id}"),
              )
            }
          }
        }

        WebsiteHistorySearchField(
          query = searchQuery,
          onQueryChanged = onSearchQueryChanged,
          testTag = "website_history_screen_search",
        )
      }
    }

    if (sections.isEmpty()) {
      item {
        WebsiteHistoryEmptyCard(
          profileName = effectiveProfileName,
          isSearching = searchQuery.isNotBlank(),
          onOpenBrowser = onOpenBrowser,
          modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth(),
        )
      }
    } else {
      sections.forEach { section ->
        item(key = "screen_header_${section.key}") {
          Box(
            modifier = Modifier
              .widthIn(max = 760.dp)
              .fillMaxWidth(),
          ) {
            HistorySectionHeader(label = section.label)
          }
        }
        items(section.entries, key = { "screen_entry_${it.id}_${it.visitedAtMillis}" }) { entry ->
          WebsiteHistoryEntryCard(
            entry = entry,
            onOpenCurrentTab = { onOpenEntry(entry.url, false, effectiveProfileId) },
            onOpenNewTab = { onOpenEntry(entry.url, true, effectiveProfileId) },
            onDelete = { onDeleteEntry(entry.id, effectiveProfileId) },
            modifier = Modifier
              .widthIn(max = 760.dp)
              .fillMaxWidth(),
          )
        }
      }
    }
  }

  if (confirmClearVisible && effectiveProfileId.isNotBlank()) {
    ClearProfileHistoryDialog(
      profileName = effectiveProfileName,
      onConfirm = {
        confirmClearVisible = false
        onClearHistory(effectiveProfileId)
      },
      onDismiss = { confirmClearVisible = false },
    )
  }
}

@Composable
fun RecentHistoryHomeSection(
  history: List<BrowserHistoryEntity>,
  onOpenUrl: (String) -> Unit,
  onViewAllHistory: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val recentDistinct = remember(history) {
    val seen = LinkedHashSet<String>()
    history.filter { entry -> seen.add(entry.url) }.take(5)
  }
  if (recentDistinct.isEmpty()) return

  Column(
    modifier = modifier,
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = stringResource(R.string.website_history_recent_section),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onBackground,
      )
      TextButton(
        onClick = onViewAllHistory,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("home_view_all_history_button"),
      ) {
        Text(stringResource(R.string.website_history_view_all))
      }
    }

    Card(
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)),
      modifier = Modifier
        .fillMaxWidth()
        .testTag("home_recent_history_card"),
    ) {
      Column(modifier = Modifier.fillMaxWidth()) {
        val timeFmt = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
        recentDistinct.forEachIndexed { idx, entry ->
          Surface(
            onClick = { onOpenUrl(entry.url) },
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("home_recent_history_item_${entry.id}"),
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
              ) {
                Icon(
                  imageVector = Icons.Rounded.History,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.onSecondaryContainer,
                  modifier = Modifier
                    .padding(7.dp)
                    .size(16.dp),
                )
              }
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = entry.title.ifBlank { UrlNormalizer.extractHost(entry.url) },
                  style = MaterialTheme.typography.titleSmall,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                Text(
                  text = UrlNormalizer.extractHost(entry.url).ifBlank { entry.url },
                  style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              Text(
                text = timeFmt.format(Date(entry.visitedAtMillis)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
          if (idx < recentDistinct.lastIndex) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))
          }
        }
      }
    }
  }
}

@Composable
private fun WebsiteHistorySearchField(
  query: String,
  onQueryChanged: (String) -> Unit,
  testTag: String,
) {
  OutlinedTextField(
    value = query,
    onValueChange = onQueryChanged,
    singleLine = true,
    placeholder = {
      Text(
        text = stringResource(R.string.website_history_search_placeholder),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    },
    leadingIcon = {
      Icon(
        imageVector = Icons.Rounded.Search,
        contentDescription = null,
      )
    },
    trailingIcon = {
      if (query.isNotEmpty()) {
        IconButton(
          onClick = { onQueryChanged("") },
          modifier = Modifier.minimumInteractiveComponentSize(),
        ) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.website_history_search_clear_cd),
          )
        }
      }
    },
    shape = RoundedCornerShape(14.dp),
    modifier = Modifier
      .fillMaxWidth()
      .testTag(testTag),
  )
}

@Composable
private fun HistorySectionHeader(label: String) {
  Text(
    text = label,
    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
  )
}

@Composable
private fun WebsiteHistoryEntryCard(
  entry: BrowserHistoryEntity,
  onOpenCurrentTab: () -> Unit,
  onOpenNewTab: () -> Unit,
  onDelete: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val timeFmt = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
  val host = remember(entry.url) { UrlNormalizer.extractHost(entry.url).ifBlank { entry.url } }

  Card(
    onClick = onOpenCurrentTab,
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.18f)),
    modifier = modifier.testTag("website_history_entry_${entry.id}"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
      ) {
        Icon(
          imageVector = Icons.Rounded.Public,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onPrimaryContainer,
          modifier = Modifier
            .padding(8.dp)
            .size(18.dp),
        )
      }

      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(
          text = entry.title.ifBlank { host },
          style = MaterialTheme.typography.titleSmall,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = entry.url,
          style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = "$host • ${timeFmt.format(Date(entry.visitedAtMillis))}",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }

      IconButton(
        onClick = onOpenNewTab,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("website_history_open_new_tab_${entry.id}"),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
          contentDescription = stringResource(R.string.website_history_open_new_tab_cd),
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(18.dp),
        )
      }

      IconButton(
        onClick = onDelete,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("website_history_delete_${entry.id}"),
      ) {
        Icon(
          imageVector = Icons.Rounded.DeleteOutline,
          contentDescription = stringResource(R.string.website_history_delete_entry_cd),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(19.dp),
        )
      }
    }
  }
}

@Composable
private fun WebsiteHistoryEmptyCard(
  profileName: String,
  isSearching: Boolean,
  onOpenBrowser: (() -> Unit)?,
  modifier: Modifier = Modifier,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
    modifier = modifier.testTag("website_history_empty"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(24.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
        Icon(
          imageVector = if (isSearching) Icons.Rounded.Search else Icons.Rounded.History,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier
            .padding(12.dp)
            .size(24.dp),
        )
      }
      Text(
        text = stringResource(
          if (isSearching) R.string.website_history_empty_search_title
          else R.string.website_history_empty_title
        ),
        style = MaterialTheme.typography.titleMedium,
      )
      Text(
        text = if (isSearching) {
          stringResource(R.string.website_history_empty_search_desc)
        } else {
          stringResource(R.string.website_history_empty_desc, profileName)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      if (!isSearching && onOpenBrowser != null) {
        Button(
          onClick = onOpenBrowser,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("website_history_open_browser_button"),
        ) {
          Text(stringResource(R.string.website_history_open_browser))
        }
      }
    }
  }
}

@Composable
private fun ClearProfileHistoryDialog(
  profileName: String,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.website_history_clear_dialog_title)) },
    text = { Text(stringResource(R.string.website_history_clear_dialog_message, profileName)) },
    confirmButton = {
      Button(
        onClick = onConfirm,
        colors = ButtonDefaults.buttonColors(
          containerColor = MaterialTheme.colorScheme.error,
          contentColor = MaterialTheme.colorScheme.onError,
        ),
        modifier = Modifier.testTag("website_history_clear_confirm_button"),
      ) {
        Text(stringResource(R.string.website_history_clear_confirm))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(R.string.profiles_cancel))
      }
    },
    modifier = Modifier.testTag("website_history_clear_dialog"),
  )
}
