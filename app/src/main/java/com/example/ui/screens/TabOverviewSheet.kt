package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.ProfileAvatarBadge
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.BrowserUiState
import com.uab.browser.BrowserTabState
import com.uab.browser.TabFilterMode
import com.uab.browser.TabGroup
import com.uab.browser.TabThumbnailEntry
import com.uab.browser.TabThumbnailStatus
import com.uab.core.UrlNormalizer
import com.uab.storage.entities.BrowserTabEntity

@Composable
fun TabOverviewSheetContent(
  uiState: BrowserUiState,
  onNewTab: () -> Unit,
  onSelectTab: (String) -> Unit,
  onCloseTab: (String) -> Unit,
  onDuplicateTab: (String) -> Unit,
  onPinTab: (String, Boolean) -> Unit,
  onMoveTabUp: (String) -> Unit,
  onMoveTabDown: (String) -> Unit,
  onSuspendTab: (String) -> Unit,
  onSearchQueryChanged: (String) -> Unit,
  onFilterModeChanged: (TabFilterMode) -> Unit,
  onGroupFilterSelected: (String?) -> Unit,
  onCreateGroup: (String, Long, List<String>) -> Unit,
  onUpdateGroup: (String, String, Long) -> Unit,
  onDeleteGroup: (String, Boolean) -> Unit,
  onToggleGroupCollapsed: (String) -> Unit,
  onAssignTabToGroup: (String, String?) -> Unit,
  onRestoreClosedTab: (String) -> Unit,
  onClearRecentlyClosed: () -> Unit,
  onSelectTabInProfile: (String, String) -> Unit = { _, tabId -> onSelectTab(tabId) },
  onNewTabInProfile: (String) -> Unit = { _ -> onNewTab() },
) {
  var isGroupEditorOpen by remember { mutableStateOf(false) }
  var editingGroup by remember { mutableStateOf<TabGroup?>(null) }
  var groupPickerTabId by remember { mutableStateOf<String?>(null) }
  var isRecentlyClosedExpanded by remember { mutableStateOf(true) }
  var selectedProfileId by remember(uiState.activeProfile?.id) {
    mutableStateOf(uiState.activeProfile?.id.orEmpty())
  }
  val activeProfileId = uiState.activeProfile?.id.orEmpty()
  val viewingProfile = uiState.profiles.firstOrNull { it.id == selectedProfileId } ?: uiState.activeProfile
  val isViewingActiveProfile = viewingProfile == null || viewingProfile.id == activeProfileId
  val otherProfileTabs: List<BrowserTabEntity> = remember(viewingProfile?.id, uiState.tabsByProfile, uiState.tabFilterQuery.searchQuery) {
    if (isViewingActiveProfile || viewingProfile == null) {
      emptyList()
    } else {
      val raw = uiState.tabsByProfile[viewingProfile.id].orEmpty()
      val q = uiState.tabFilterQuery.searchQuery.trim()
      if (q.isEmpty()) raw else raw.filter {
        it.title.contains(q, ignoreCase = true) || it.url.contains(q, ignoreCase = true)
      }
    }
  }

  val groupsById = remember(uiState.tabGroups) { uiState.tabGroups.associateBy { it.id } }
  val collapsedGroupIds = remember(uiState.tabGroups) {
    uiState.tabGroups.filter { it.isCollapsed }.map { it.id }.toSet()
  }
  val hasActiveFilter = uiState.tabFilterQuery.searchQuery.isNotBlank() ||
    uiState.tabFilterQuery.filterMode != TabFilterMode.ALL ||
    uiState.tabFilterQuery.selectedGroupId != null

  val visibleTabs = remember(uiState.filteredTabs, collapsedGroupIds, hasActiveFilter, uiState.activeTab?.id) {
    if (hasActiveFilter) {
      uiState.filteredTabs
    } else {
      uiState.filteredTabs.filter { tab ->
        val gid = tab.groupId
        gid == null || gid !in collapsedGroupIds || tab.id == uiState.activeTab?.id
      }
    }
  }
  val selectedGroup = uiState.tabFilterQuery.selectedGroupId?.let { groupsById[it] }

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(max = 640.dp)
      .padding(horizontal = 16.dp)
      .padding(bottom = 24.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        val displayedCount = if (isViewingActiveProfile) uiState.tabs.size else otherProfileTabs.size
        Text(
          text = "${stringResource(R.string.tabs_sheet_title)} ($displayedCount)",
          style = MaterialTheme.typography.titleLarge,
        )
        Text(
          text = "#${viewingProfile?.profileNumber ?: 1} ${viewingProfile?.profileName ?: "Default"} • Max ${uiState.settings.maxTabsPerProfile} • Live ${uiState.settings.maxLiveWebViewsPerProfile}",
          style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
          color = MaterialTheme.colorScheme.primary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (isViewingActiveProfile) {
          OutlinedButton(
            onClick = {
              editingGroup = null
              isGroupEditorOpen = true
            },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("create_tab_group_button"),
          ) {
            Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(stringResource(R.string.tabs_new_group))
          }
        }
        Button(
          onClick = {
            val targetId = viewingProfile?.id
            if (isViewingActiveProfile || targetId.isNullOrBlank()) {
              onNewTab()
            } else {
              onNewTabInProfile(targetId)
            }
          },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("new_tab_button"),
        ) {
          Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text(stringResource(R.string.tabs_new_tab))
        }
      }
    }

    if (uiState.profiles.isNotEmpty()) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .testTag("tabs_profile_selector_row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        uiState.profiles.forEach { profile ->
          val selected = profile.id == viewingProfile?.id
          val tabCount = if (profile.id == activeProfileId) {
            uiState.tabs.size
          } else {
            uiState.tabsByProfile[profile.id]?.size ?: uiState.tabCountsByProfile[profile.id] ?: 0
          }
          FilterChip(
            selected = selected,
            onClick = { selectedProfileId = profile.id },
            leadingIcon = {
              ProfileAvatarBadge(
                colorHex = profile.avatarColor,
                icon = profile.avatarIcon,
                size = 18.dp,
              )
            },
            label = { Text("#${profile.profileNumber} ${profile.profileName} ($tabCount)") },
            modifier = Modifier.testTag("tabs_profile_chip_${profile.id}"),
          )
        }
      }
    }

    OutlinedTextField(
      value = uiState.tabFilterQuery.searchQuery,
      onValueChange = onSearchQueryChanged,
      singleLine = true,
      leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
      trailingIcon = {
        if (uiState.tabFilterQuery.searchQuery.isNotEmpty()) {
          IconButton(
            onClick = { onSearchQueryChanged("") },
            modifier = Modifier.testTag("tab_search_clear_button"),
          ) {
            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.tabs_clear_recently_closed))
          }
        }
      },
      placeholder = { Text(stringResource(R.string.tabs_search_placeholder)) },
      shape = RoundedCornerShape(14.dp),
      modifier = Modifier
        .fillMaxWidth()
        .testTag("tab_search_input"),
    )

    if (isViewingActiveProfile) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        TabFilterMode.entries.forEach { mode ->
          FilterChip(
            selected = uiState.tabFilterQuery.filterMode == mode,
            onClick = { onFilterModeChanged(mode) },
            label = { Text(mode.displayName) },
            modifier = Modifier.testTag("tab_filter_${mode.name.lowercase()}"),
          )
        }
        uiState.tabGroups.forEach { group ->
          val isSelected = uiState.tabFilterQuery.selectedGroupId == group.id
          val count = uiState.tabs.count { it.groupId == group.id }
          FilterChip(
            selected = isSelected,
            onClick = { onGroupFilterSelected(if (isSelected) null else group.id) },
            leadingIcon = {
              Box(
                modifier = Modifier
                  .size(10.dp)
                  .clip(CircleShape)
                  .background(Color(group.colorArgb)),
              )
            },
            label = { Text("${group.name} ($count)") },
            modifier = Modifier.testTag("tab_group_chip_${group.id}"),
          )
        }
      }

      if (selectedGroup != null) {
        GroupManagementBar(
          group = selectedGroup,
          onToggleCollapsed = { onToggleGroupCollapsed(selectedGroup.id) },
          onEdit = {
            editingGroup = selectedGroup
            isGroupEditorOpen = true
          },
          onUngroupTabs = { onDeleteGroup(selectedGroup.id, false) },
          onDeleteGroupWithTabs = { onDeleteGroup(selectedGroup.id, true) },
        )
      }

      LazyColumn(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
          .fillMaxWidth()
          .weight(1f, fill = false)
          .testTag("tab_overview_list"),
      ) {
        if (visibleTabs.isEmpty()) {
          item(key = "empty_tabs") {
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("tabs_empty_filtered_banner"),
            ) {
              Text(
                text = stringResource(R.string.tabs_empty_filtered),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
              )
            }
          }
        } else {
          items(visibleTabs, key = { it.id }) { tab ->
            val fullIndex = uiState.tabs.indexOfFirst { it.id == tab.id }
            TabOverviewCard(
              tab = tab,
              tabNumber = (fullIndex + 1).coerceAtLeast(1),
              group = tab.groupId?.let { groupsById[it] },
              thumbnail = uiState.tabThumbnails[tab.id],
              isActive = tab.id == uiState.activeTab?.id,
              canMoveUp = fullIndex > 0,
              canMoveDown = fullIndex >= 0 && fullIndex < uiState.tabs.lastIndex,
              onSelect = { onSelectTab(tab.id) },
              onClose = { onCloseTab(tab.id) },
              onDuplicate = { onDuplicateTab(tab.id) },
              onPinToggle = { onPinTab(tab.id, !tab.isPinned) },
              onMoveUp = { onMoveTabUp(tab.id) },
              onMoveDown = { onMoveTabDown(tab.id) },
              onSuspend = { onSuspendTab(tab.id) },
              onAssignGroup = { groupPickerTabId = tab.id },
            )
          }
        }

        if (uiState.recentlyClosedTabs.isNotEmpty()) {
          item(key = "recently_closed_section") {
            RecentlyClosedTabsSection(
              entries = uiState.recentlyClosedTabs,
              isExpanded = isRecentlyClosedExpanded,
              onToggleExpanded = { isRecentlyClosedExpanded = !isRecentlyClosedExpanded },
              onRestore = onRestoreClosedTab,
              onClearAll = onClearRecentlyClosed,
            )
          }
        }
      }
    } else if (viewingProfile != null) {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = stringResource(R.string.tabs_other_profile_banner, "#${viewingProfile.profileNumber} ${viewingProfile.profileName}"),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSecondaryContainer,
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
      }

      LazyColumn(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
          .fillMaxWidth()
          .weight(1f, fill = false)
          .testTag("other_profile_tabs_list"),
      ) {
        if (otherProfileTabs.isEmpty()) {
          item(key = "empty_other_profile_tabs") {
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                text = stringResource(R.string.tabs_other_profile_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
              )
            }
          }
        } else {
          val allProfileTabs = uiState.tabsByProfile[viewingProfile.id].orEmpty()
          itemsIndexed(otherProfileTabs, key = { _, savedTab -> savedTab.id }) { idx, savedTab ->
            val tabNumber = (allProfileTabs.indexOfFirst { it.id == savedTab.id }.takeIf { it >= 0 } ?: idx) + 1
            val isHome = savedTab.url == UrlNormalizer.INTERNAL_HOME_URL || savedTab.url.isBlank()
            val title = when {
              isHome -> stringResource(R.string.tab_strip_start_page)
              savedTab.title.isNotBlank() -> savedTab.title
              else -> UrlNormalizer.extractHost(savedTab.url).ifBlank { savedTab.url }
            }
            Card(
              onClick = { onSelectTabInProfile(viewingProfile.id, savedTab.id) },
              colors = CardDefaults.cardColors(
                containerColor = if (savedTab.isActive) {
                  MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                } else {
                  MaterialTheme.colorScheme.surfaceContainer
                },
              ),
              border = if (savedTab.isActive) {
                BorderStroke(1.25.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f))
              } else {
                BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))
              },
              modifier = Modifier
                .fillMaxWidth()
                .testTag("other_profile_tab_${savedTab.id}"),
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                Surface(
                  shape = RoundedCornerShape(6.dp),
                  color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                  Text(
                    text = "#$tabNumber",
                    style = MaterialTheme.typography.labelSmall.copy(
                      fontFamily = JetBrainsMonoFontFamily,
                      fontWeight = FontWeight.Bold,
                    ),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                  )
                }
                Icon(
                  imageVector = when {
                    savedTab.isPinned -> Icons.Rounded.PushPin
                    isHome -> Icons.Rounded.Home
                    else -> Icons.Rounded.Language
                  },
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                  Text(
                    text = if (isHome) stringResource(R.string.browser_security_home_cd) else savedTab.url,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
                if (savedTab.isActive) {
                  Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.primary,
                  ) {
                    Text(
                      text = stringResource(R.string.tabs_active_badge),
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onPrimary,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                  }
                }
              }
            }
          }
        }
      }
    }
  }

  if (isGroupEditorOpen) {
    TabGroupEditorDialog(
      existingGroup = editingGroup,
      onDismiss = {
        isGroupEditorOpen = false
        editingGroup = null
      },
      onSave = { name, colorArgb ->
        val existing = editingGroup
        if (existing != null) {
          onUpdateGroup(existing.id, name, colorArgb)
        } else {
          val initialIds = uiState.activeTab?.id?.let(::listOf) ?: emptyList()
          onCreateGroup(name, colorArgb, initialIds)
        }
        isGroupEditorOpen = false
        editingGroup = null
      },
    )
  }

  groupPickerTabId?.let { targetTabId ->
    val currentGroupId = uiState.tabs.firstOrNull { it.id == targetTabId }?.groupId
    TabGroupPickerDialog(
      groups = uiState.tabGroups,
      currentGroupId = currentGroupId,
      onSelectGroup = { selectedGroupId ->
        onAssignTabToGroup(targetTabId, selectedGroupId)
        groupPickerTabId = null
      },
      onDismiss = { groupPickerTabId = null },
    )
  }
}

@Composable
private fun GroupManagementBar(
  group: TabGroup,
  onToggleCollapsed: () -> Unit,
  onEdit: () -> Unit,
  onUngroupTabs: () -> Unit,
  onDeleteGroupWithTabs: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    border = BorderStroke(1.dp, Color(group.colorArgb).copy(alpha = 0.55f)),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("selected_group_bar_${group.id}"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.weight(1f),
      ) {
        Box(
          modifier = Modifier
            .size(12.dp)
            .clip(CircleShape)
            .background(Color(group.colorArgb)),
        )
        Text(
          text = group.name,
          style = MaterialTheme.typography.titleSmall,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(
          onClick = onToggleCollapsed,
          modifier = Modifier.testTag("group_collapse_${group.id}"),
        ) {
          Icon(
            imageVector = if (group.isCollapsed) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
            contentDescription = group.name,
          )
        }
        IconButton(
          onClick = onEdit,
          modifier = Modifier.testTag("group_edit_${group.id}"),
        ) {
          Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.tabs_edit_group))
        }
        TextButton(
          onClick = onUngroupTabs,
          modifier = Modifier.testTag("ungroup_tabs_button"),
        ) {
          Text(stringResource(R.string.tabs_group_ungroup))
        }
        IconButton(
          onClick = onDeleteGroupWithTabs,
          modifier = Modifier.testTag("delete_group_tabs_button"),
        ) {
          Icon(
            Icons.Rounded.DeleteOutline,
            contentDescription = stringResource(R.string.tabs_group_delete_with_tabs),
            tint = MaterialTheme.colorScheme.error,
          )
        }
      }
    }
  }
}

@Composable
private fun TabOverviewCard(
  tab: BrowserTabState,
  tabNumber: Int,
  group: TabGroup?,
  thumbnail: TabThumbnailEntry?,
  isActive: Boolean,
  canMoveUp: Boolean,
  canMoveDown: Boolean,
  onSelect: () -> Unit,
  onClose: () -> Unit,
  onDuplicate: () -> Unit,
  onPinToggle: () -> Unit,
  onMoveUp: () -> Unit,
  onMoveDown: () -> Unit,
  onSuspend: () -> Unit,
  onAssignGroup: () -> Unit,
) {
  var menuExpanded by remember { mutableStateOf(false) }

  Card(
    onClick = onSelect,
    colors = CardDefaults.cardColors(
      containerColor = if (isActive) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
      } else {
        MaterialTheme.colorScheme.surfaceContainer
      },
    ),
    border = when {
      isActive -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
      group != null -> BorderStroke(1.dp, Color(group.colorArgb).copy(alpha = 0.5f))
      else -> null
    },
    modifier = Modifier
      .fillMaxWidth()
      .testTag("tab_item_${tab.id}"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      TabThumbnailPreview(
        tab = tab,
        thumbnail = thumbnail,
        isActive = isActive,
      )

      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Surface(
            shape = RoundedCornerShape(6.dp),
            color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
          ) {
            Text(
              text = "#$tabNumber",
              style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
              ),
              color = if (isActive) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
              modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            )
          }
          Text(
            text = tab.title.ifBlank { UrlNormalizer.extractHost(tab.url) },
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
          if (isActive) {
            StatusPill(
              text = stringResource(R.string.tabs_active_badge),
              containerColor = MaterialTheme.colorScheme.primary,
              contentColor = MaterialTheme.colorScheme.onPrimary,
            )
          }
          if (tab.isPinned) {
            StatusPill(
              text = stringResource(R.string.tabs_pinned_badge),
              containerColor = MaterialTheme.colorScheme.tertiaryContainer,
              contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            )
          }
          if (tab.isSuspended) {
            StatusPill(
              text = stringResource(R.string.tabs_suspended_badge),
              containerColor = MaterialTheme.colorScheme.secondaryContainer,
              contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )
          }
          if (tab.protectionStatus.isProtected) {
            StatusPill(
              text = stringResource(R.string.tabs_protected_badge),
              containerColor = MaterialTheme.colorScheme.errorContainer,
              contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
          }
        }

        Text(
          text = tab.url,
          style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )

        if (group != null || thumbnail?.status == TabThumbnailStatus.SENSITIVE_REDACTED) {
          Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            if (group != null) {
              Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color(group.colorArgb).copy(alpha = 0.16f),
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(4.dp),
                  modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                  Box(
                    modifier = Modifier
                      .size(7.dp)
                      .clip(CircleShape)
                      .background(Color(group.colorArgb)),
                  )
                  Text(
                    text = group.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                  )
                }
              }
            }
            if (thumbnail?.status == TabThumbnailStatus.SENSITIVE_REDACTED) {
              Text(
                text = stringResource(R.string.tabs_thumbnail_redacted),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
      }

      Box {
        IconButton(
          onClick = { menuExpanded = true },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("tab_menu_${tab.id}"),
        ) {
          Icon(
            imageVector = Icons.Rounded.MoreVert,
            contentDescription = stringResource(R.string.tabs_more_options_cd),
          )
        }
        DropdownMenu(
          expanded = menuExpanded,
          onDismissRequest = { menuExpanded = false },
        ) {
          DropdownMenuItem(
            text = { Text(stringResource(R.string.tabs_action_duplicate)) },
            leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
            onClick = {
              menuExpanded = false
              onDuplicate()
            },
            modifier = Modifier.testTag("tab_action_duplicate_${tab.id}"),
          )
          DropdownMenuItem(
            text = {
              Text(
                stringResource(
                  if (tab.isPinned) R.string.tabs_action_unpin else R.string.tabs_action_pin,
                ),
              )
            },
            leadingIcon = { Icon(Icons.Rounded.PushPin, contentDescription = null) },
            onClick = {
              menuExpanded = false
              onPinToggle()
            },
            modifier = Modifier.testTag("tab_action_pin_${tab.id}"),
          )
          if (canMoveUp) {
            DropdownMenuItem(
              text = { Text(stringResource(R.string.tabs_action_move_up)) },
              leadingIcon = { Icon(Icons.Rounded.ArrowUpward, contentDescription = null) },
              onClick = {
                menuExpanded = false
                onMoveUp()
              },
              modifier = Modifier.testTag("tab_action_move_up_${tab.id}"),
            )
          }
          if (canMoveDown) {
            DropdownMenuItem(
              text = { Text(stringResource(R.string.tabs_action_move_down)) },
              leadingIcon = { Icon(Icons.Rounded.ArrowDownward, contentDescription = null) },
              onClick = {
                menuExpanded = false
                onMoveDown()
              },
              modifier = Modifier.testTag("tab_action_move_down_${tab.id}"),
            )
          }
          DropdownMenuItem(
            text = { Text(stringResource(R.string.tabs_action_assign_group)) },
            leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null) },
            onClick = {
              menuExpanded = false
              onAssignGroup()
            },
            modifier = Modifier.testTag("tab_action_group_${tab.id}"),
          )
          if (!isActive && !tab.isSuspended && !tab.protectionStatus.isProtected) {
            DropdownMenuItem(
              text = { Text(stringResource(R.string.tabs_action_suspend)) },
              leadingIcon = { Icon(Icons.Rounded.Bedtime, contentDescription = null) },
              onClick = {
                menuExpanded = false
                onSuspend()
              },
              modifier = Modifier.testTag("tab_action_suspend_${tab.id}"),
            )
          }
        }
      }

      IconButton(
        onClick = onClose,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("close_tab_${tab.id}"),
      ) {
        Icon(
          imageVector = Icons.Rounded.Close,
          contentDescription = stringResource(R.string.tabs_close_cd),
        )
      }
    }
  }
}
