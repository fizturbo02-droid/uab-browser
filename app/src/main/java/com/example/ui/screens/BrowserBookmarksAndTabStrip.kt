package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.ProfileAvatarBadge
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.uab.browser.BrowserTabState
import com.uab.core.UrlNormalizer
import com.uab.profiles.BrowserProfile
import com.uab.profiles.ProfileAvatarIcon
import com.uab.profiles.ProfileAvatarPalette
import com.uab.storage.entities.BookmarkEntity

@Composable
fun BrowserProfileTabStrip(
  activeProfile: BrowserProfile?,
  tabs: List<BrowserTabState>,
  activeTabId: String?,
  onSelectTab: (String) -> Unit,
  onCloseTab: (String) -> Unit,
  onNewTab: () -> Unit,
  onOpenProfileSelector: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val listState = rememberLazyListState()
  val activeIndex = remember(tabs, activeTabId) {
    tabs.indexOfFirst { it.id == activeTabId }
  }

  LaunchedEffect(activeIndex, activeProfile?.id) {
    if (activeIndex >= 0) {
      listState.animateScrollToItem(activeIndex)
    }
  }

  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    modifier = modifier
      .fillMaxWidth()
      .testTag("browser_profile_tab_strip"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 8.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Surface(
        onClick = onOpenProfileSelector,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
        modifier = Modifier.testTag("tab_strip_profile_badge"),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          ProfileAvatarBadge(
            colorHex = activeProfile?.avatarColor ?: ProfileAvatarPalette.colors.first(),
            icon = activeProfile?.avatarIcon ?: ProfileAvatarIcon.PERSON,
            size = 16.dp,
          )
          Text(
            text = "#${activeProfile?.profileNumber ?: 1}",
            style = MaterialTheme.typography.labelSmall.copy(
              fontFamily = JetBrainsMonoFontFamily,
              fontWeight = FontWeight.Bold,
            ),
            color = MaterialTheme.colorScheme.onSecondaryContainer,
          )
        }
      }

      LazyRow(
        state = listState,
        modifier = Modifier.weight(1f),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        contentPadding = PaddingValues(end = 4.dp),
      ) {
        itemsIndexed(tabs, key = { _, tab -> tab.id }) { idx, tab ->
          val tabNumber = idx + 1
          val isActive = tab.id == activeTabId
          val displayTitle = when {
            tab.isHomePage -> stringResource(R.string.tab_strip_start_page)
            tab.title.isNotBlank() -> tab.title
            else -> UrlNormalizer.extractHost(tab.url).ifBlank { tab.url }
          }

          Surface(
            onClick = { onSelectTab(tab.id) },
            shape = RoundedCornerShape(10.dp),
            color = if (isActive) {
              MaterialTheme.colorScheme.primaryContainer
            } else {
              MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f)
            },
            border = BorderStroke(
              width = if (isActive) 1.25.dp else 0.75.dp,
              color = if (isActive) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
              } else {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)
              },
            ),
            modifier = Modifier
              .widthIn(min = 96.dp, max = 180.dp)
              .height(34.dp)
              .testTag("tab_strip_item_${tab.id}"),
          ) {
            Row(
              modifier = Modifier.padding(start = 6.dp, end = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
              Surface(
                shape = RoundedCornerShape(5.dp),
                color = if (isActive) {
                  MaterialTheme.colorScheme.primary
                } else {
                  MaterialTheme.colorScheme.surfaceContainerHighest
                },
              ) {
                Text(
                  text = "#$tabNumber",
                  style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                  ),
                  color = if (isActive) {
                    MaterialTheme.colorScheme.onPrimary
                  } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                  },
                  modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                )
              }
              if (tab.isPinned) {
                Icon(
                  imageVector = Icons.Rounded.PushPin,
                  contentDescription = null,
                  tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.size(12.dp),
                )
              }
              Text(
                text = displayTitle,
                style = MaterialTheme.typography.labelMedium.copy(
                  fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = if (isActive) {
                  MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                  MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
              )
              if (tabs.size > 1 || !tab.isHomePage) {
                Box(
                  modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .clickable { onCloseTab(tab.id) }
                    .testTag("tab_strip_close_${tab.id}"),
                  contentAlignment = Alignment.Center,
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.tabs_close_cd),
                    tint = if (isActive) {
                      MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    } else {
                      MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                    },
                    modifier = Modifier.size(13.dp),
                  )
                }
              }
            }
          }
        }
      }

      Surface(
        onClick = onNewTab,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier
          .size(34.dp)
          .testTag("tab_strip_new_tab_button"),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Rounded.Add,
            contentDescription = stringResource(R.string.tabs_new_tab),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
          )
        }
      }
    }
  }
}

@Composable
fun UniversalBookmarksBar(
  bookmarks: List<BookmarkEntity>,
  isVisible: Boolean,
  onOpenBookmark: (BookmarkEntity, Int) -> Unit,
  onOpenBookmarksSheet: () -> Unit,
  onHideBar: () -> Unit,
  modifier: Modifier = Modifier,
) {
  AnimatedVisibility(visible = isVisible && bookmarks.isNotEmpty()) {
    Surface(
      color = MaterialTheme.colorScheme.surface,
      modifier = modifier
        .fillMaxWidth()
        .testTag("universal_bookmarks_bar"),
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Surface(
          onClick = onOpenBookmarksSheet,
          shape = RoundedCornerShape(8.dp),
          color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
          modifier = Modifier
            .height(28.dp)
            .testTag("bookmarks_bar_manage_chip"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.Bookmarks,
              contentDescription = stringResource(R.string.browser_bookmarks_open_cd),
              tint = MaterialTheme.colorScheme.onTertiaryContainer,
              modifier = Modifier.size(13.dp),
            )
            Text(
              text = bookmarks.size.toString(),
              style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
              ),
              color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
          }
        }

        LazyRow(
          modifier = Modifier.weight(1f),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          itemsIndexed(bookmarks, key = { _, b -> b.id }) { idx, bookmark ->
            val bookmarkNumber = idx + 1
            Surface(
              onClick = { onOpenBookmark(bookmark, bookmarkNumber) },
              shape = RoundedCornerShape(8.dp),
              color = MaterialTheme.colorScheme.surfaceContainer,
              border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
              modifier = Modifier
                .widthIn(max = 168.dp)
                .height(28.dp)
                .testTag("bookmarks_bar_item_${bookmark.id}"),
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                Surface(
                  shape = RoundedCornerShape(4.dp),
                  color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                  Text(
                    text = "#$bookmarkNumber",
                    style = MaterialTheme.typography.labelSmall.copy(
                      fontFamily = JetBrainsMonoFontFamily,
                      fontWeight = FontWeight.Bold,
                    ),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 4.dp),
                  )
                }
                Text(
                  text = bookmark.title.ifBlank { UrlNormalizer.extractHost(bookmark.url) },
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurface,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }
          }
        }

        Box(
          modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .clickable(onClick = onHideBar)
            .testTag("bookmarks_bar_hide_button"),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.ExpandLess,
            contentDescription = stringResource(R.string.bookmarks_hide_bar_cd),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
          )
        }
      }
    }
  }
}

@Composable
fun UniversalBookmarksSheetContent(
  bookmarks: List<BookmarkEntity>,
  searchQuery: String,
  isBookmarksBarVisible: Boolean,
  activeTab: BrowserTabState?,
  isCurrentUrlBookmarked: Boolean,
  onSearchQueryChanged: (String) -> Unit,
  onToggleBookmarksBar: (Boolean) -> Unit,
  onOpenBookmark: (BookmarkEntity, Int, Boolean) -> Unit,
  onBookmarkCurrentPage: () -> Unit,
  onAddBookmark: (String, String) -> Unit,
  onUpdateBookmark: (String, String, String) -> Unit,
  onDeleteBookmark: (String) -> Unit,
) {
  var isAddDialogOpen by remember { mutableStateOf(false) }
  var editingBookmark by remember { mutableStateOf<BookmarkEntity?>(null) }

  val numberedBookmarks = remember(bookmarks) {
    bookmarks.mapIndexed { index, bookmark -> (index + 1) to bookmark }
  }
  val filteredBookmarks = remember(numberedBookmarks, searchQuery) {
    val q = searchQuery.trim()
    if (q.isEmpty()) {
      numberedBookmarks
    } else {
      numberedBookmarks.filter { (num, bm) ->
        "#$num".contains(q, ignoreCase = true) ||
          bm.title.contains(q, ignoreCase = true) ||
          bm.url.contains(q, ignoreCase = true)
      }
    }
  }

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(max = 620.dp)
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
        Text(
          text = "${stringResource(R.string.bookmarks_sheet_title)} (${bookmarks.size})",
          style = MaterialTheme.typography.titleLarge,
        )
        Text(
          text = stringResource(R.string.bookmarks_sheet_subtitle),
          style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
          color = MaterialTheme.colorScheme.primary,
        )
      }
      Button(
        onClick = { isAddDialogOpen = true },
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("bookmarks_add_button"),
      ) {
        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text(stringResource(R.string.bookmarks_add_action))
      }
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      FilterChip(
        selected = isBookmarksBarVisible,
        onClick = { onToggleBookmarksBar(!isBookmarksBarVisible) },
        label = { Text(stringResource(R.string.bookmarks_show_bar_chip)) },
        leadingIcon = {
          Icon(
            imageVector = Icons.Rounded.Bookmarks,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
          )
        },
        modifier = Modifier.testTag("bookmarks_bar_toggle_chip"),
      )
      if (activeTab != null && !activeTab.isHomePage && !isCurrentUrlBookmarked) {
        OutlinedButton(
          onClick = onBookmarkCurrentPage,
          modifier = Modifier.testTag("bookmarks_save_current_page_button"),
        ) {
          Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text(stringResource(R.string.bookmarks_save_current))
        }
      }
    }

    OutlinedTextField(
      value = searchQuery,
      onValueChange = onSearchQueryChanged,
      singleLine = true,
      leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
      trailingIcon = {
        if (searchQuery.isNotEmpty()) {
          IconButton(onClick = { onSearchQueryChanged("") }) {
            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.browser_clear_url_cd))
          }
        }
      },
      placeholder = { Text(stringResource(R.string.bookmarks_search_placeholder)) },
      shape = RoundedCornerShape(14.dp),
      modifier = Modifier
        .fillMaxWidth()
        .testTag("bookmarks_search_input"),
    )

    if (filteredBookmarks.isEmpty()) {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("bookmarks_empty_state"),
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.Bookmarks,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(34.dp),
          )
          Text(
            text = if (bookmarks.isEmpty()) {
              stringResource(R.string.bookmarks_empty_title)
            } else {
              stringResource(R.string.bookmarks_empty_search)
            },
            style = MaterialTheme.typography.titleMedium,
          )
          Text(
            text = stringResource(R.string.bookmarks_empty_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    } else {
      LazyColumn(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
          .fillMaxWidth()
          .weight(1f, fill = false)
          .testTag("bookmarks_list"),
      ) {
        items(filteredBookmarks, key = { (_, bm) -> bm.id }) { (bookmarkNumber, bookmark) ->
          val host = UrlNormalizer.extractHost(bookmark.url).ifBlank { bookmark.url }

          Card(
            onClick = { onOpenBookmark(bookmark, bookmarkNumber, false) },
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("bookmark_row_${bookmark.id}"),
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.height(36.dp).widthIn(min = 38.dp),
              ) {
                Box(
                  modifier = Modifier.padding(horizontal = 6.dp),
                  contentAlignment = Alignment.Center,
                ) {
                  Text(
                    text = "#$bookmarkNumber",
                    style = MaterialTheme.typography.labelLarge.copy(
                      fontFamily = JetBrainsMonoFontFamily,
                      fontWeight = FontWeight.Bold,
                    ),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                  )
                }
              }

              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = bookmark.title.ifBlank { host },
                  style = MaterialTheme.typography.titleSmall,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                Text(
                  text = bookmark.url,
                  style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }

              IconButton(
                onClick = { onOpenBookmark(bookmark, bookmarkNumber, true) },
                modifier = Modifier
                  .size(36.dp)
                  .testTag("bookmark_open_new_tab_${bookmark.id}"),
              ) {
                Icon(
                  imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                  contentDescription = stringResource(R.string.bookmarks_open_new_tab_cd),
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(18.dp),
                )
              }

              IconButton(
                onClick = { editingBookmark = bookmark },
                modifier = Modifier
                  .size(36.dp)
                  .testTag("bookmark_edit_${bookmark.id}"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Edit,
                  contentDescription = stringResource(R.string.bookmarks_edit_cd),
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.size(18.dp),
                )
              }

              IconButton(
                onClick = { onDeleteBookmark(bookmark.id) },
                modifier = Modifier
                  .size(36.dp)
                  .testTag("bookmark_delete_${bookmark.id}"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.DeleteOutline,
                  contentDescription = stringResource(R.string.bookmarks_delete_cd),
                  tint = MaterialTheme.colorScheme.error,
                  modifier = Modifier.size(18.dp),
                )
              }
            }
          }
        }
      }
    }
  }

  if (isAddDialogOpen) {
    BookmarkEditorDialog(
      titleText = stringResource(R.string.bookmarks_add_dialog_title),
      initialTitle = if (activeTab != null && !activeTab.isHomePage) activeTab.title else "",
      initialUrl = if (activeTab != null && !activeTab.isHomePage) activeTab.url else "",
      onDismiss = { isAddDialogOpen = false },
      onSave = { title, url ->
        onAddBookmark(title, url)
        isAddDialogOpen = false
      },
    )
  }

  editingBookmark?.let { target ->
    BookmarkEditorDialog(
      titleText = stringResource(R.string.bookmarks_edit_dialog_title),
      initialTitle = target.title,
      initialUrl = target.url,
      onDismiss = { editingBookmark = null },
      onSave = { title, url ->
        onUpdateBookmark(target.id, title, url)
        editingBookmark = null
      },
    )
  }
}

@Composable
private fun BookmarkEditorDialog(
  titleText: String,
  initialTitle: String,
  initialUrl: String,
  onDismiss: () -> Unit,
  onSave: (String, String) -> Unit,
) {
  var titleInput by remember(initialTitle) { mutableStateOf(initialTitle) }
  var urlInput by remember(initialUrl) { mutableStateOf(initialUrl) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(titleText) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = titleInput,
          onValueChange = { titleInput = it },
          label = { Text(stringResource(R.string.bookmarks_title_label)) },
          placeholder = { Text(stringResource(R.string.bookmarks_title_placeholder)) },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("bookmark_editor_title_input"),
        )
        OutlinedTextField(
          value = urlInput,
          onValueChange = { urlInput = it },
          label = { Text(stringResource(R.string.bookmarks_url_label)) },
          placeholder = { Text(stringResource(R.string.bookmarks_url_placeholder)) },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("bookmark_editor_url_input"),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = { onSave(titleInput, urlInput) },
        enabled = urlInput.trim().isNotEmpty(),
        modifier = Modifier.testTag("bookmark_editor_save_button"),
      ) {
        Text(stringResource(R.string.profiles_save))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(R.string.profiles_cancel))
      }
    },
  )
}
