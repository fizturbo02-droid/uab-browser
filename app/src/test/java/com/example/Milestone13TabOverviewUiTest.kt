package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.example.ui.screens.ProtectedTabCloseDialog
import com.example.ui.screens.SessionRestoreBanner
import com.example.ui.screens.TabOverviewSheetContent
import com.example.ui.screens.TabsAndSessionSettingsCard
import com.example.ui.theme.UabTheme
import com.example.viewmodel.BrowserUiState
import com.uab.browser.BrowserTabState
import com.uab.browser.DefaultBrowserEngine
import com.uab.browser.RecentlyClosedTab
import com.uab.browser.TabFilterMode
import com.uab.browser.TabFilterQuery
import com.uab.browser.TabGroup
import com.uab.browser.TabGroupPalette
import com.uab.browser.TabProtectionStatus
import com.uab.browser.TabThumbnailEntry
import com.uab.browser.TabThumbnailStatus
import com.uab.storage.repository.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class Milestone13TabOverviewUiTest {

  @get:Rule
  val composeRule = createComposeRule()

  @Test
  fun `tab overview renders groups, redacted thumbnails, filters, group creation, and recently closed restore`() {
    var createdGroupName: String? = null
    var restoredClosedId: String? = null
    var selectedFilter: TabFilterMode? = null
    var searchText = ""

    val group = TabGroup(
      id = "grp_1",
      profileId = "default_profile",
      name = "Research",
      colorArgb = TabGroupPalette.colors[0],
      orderIndex = 0,
    )
    val t1 = BrowserTabState(
      id = "t1",
      profileId = "default_profile",
      title = "MDN Reference",
      url = "https://developer.mozilla.org",
      isPinned = true,
      groupId = "grp_1",
    )
    val t2 = BrowserTabState(
      id = "t2",
      profileId = "default_profile",
      title = "Account Sign In",
      url = "https://accounts.example.com/login",
      isSuspended = true,
      protectionStatus = TabProtectionStatus(isProtected = true, reasons = listOf("Unsaved edits")),
    )
    val closed = RecentlyClosedTab(
      id = "closed_1",
      profileId = "default_profile",
      originalTabId = "t_old",
      title = "Closed Docs",
      sanitizedUrl = "https://example.com/docs",
    )

    val allTabs = listOf(t1, t2)
    val query = TabFilterQuery()
    val uiState = BrowserUiState(
      tabs = allTabs,
      filteredTabs = DefaultBrowserEngine.filterTabs(allTabs, query),
      activeTab = t1,
      tabGroups = listOf(group),
      recentlyClosedTabs = listOf(closed),
      tabFilterQuery = query,
      tabThumbnails = mapOf(
        "t2" to TabThumbnailEntry(
          tabId = "t2",
          profileId = "default_profile",
          status = TabThumbnailStatus.SENSITIVE_REDACTED,
          redactionReason = "Sensitive login page",
        )
      ),
      settings = AppSettings(maxTabsPerProfile = 25, maxLiveWebViewsPerProfile = 4),
    )

    composeRule.setContent {
      UabTheme {
        TabOverviewSheetContent(
          uiState = uiState,
          onNewTab = {},
          onSelectTab = {},
          onCloseTab = {},
          onDuplicateTab = {},
          onPinTab = { _, _ -> },
          onMoveTabUp = {},
          onMoveTabDown = {},
          onSuspendTab = {},
          onSearchQueryChanged = { searchText = it },
          onFilterModeChanged = { selectedFilter = it },
          onGroupFilterSelected = {},
          onCreateGroup = { name, _, _ -> createdGroupName = name },
          onUpdateGroup = { _, _, _ -> },
          onDeleteGroup = { _, _ -> },
          onToggleGroupCollapsed = {},
          onAssignTabToGroup = { _, _ -> },
          onRestoreClosedTab = { restoredClosedId = it },
          onClearRecentlyClosed = {},
        )
      }
    }

    composeRule.onNodeWithTag("tab_item_t1").assertIsDisplayed()
    composeRule.onNodeWithTag("tab_overview_list")
      .performScrollToNode(hasTestTag("tab_item_t2"))
    composeRule.onNodeWithTag("tab_item_t2").assertIsDisplayed()
    composeRule.onNodeWithTag("tab_thumbnail_redacted_t2", useUnmergedTree = true).assertIsDisplayed()
    composeRule.onNodeWithText("Preview hidden for privacy", useUnmergedTree = true).assertIsDisplayed()

    // Search & filter callbacks
    composeRule.onNodeWithTag("tab_search_input").performTextInput("mdn")
    composeRule.waitForIdle()
    assertEquals("mdn", searchText)

    composeRule.onNodeWithTag("tab_filter_pinned").performClick()
    composeRule.waitForIdle()
    assertEquals(TabFilterMode.PINNED, selectedFilter)

    // Restore recently closed tab (scroll LazyColumn first)
    composeRule.onNodeWithTag("tab_overview_list")
      .performScrollToNode(hasTestTag("recently_closed_section"))
    composeRule.onNodeWithTag("restore_closed_tab_closed_1")
      .performScrollTo()
      .performClick()
    composeRule.waitForIdle()
    assertEquals("closed_1", restoredClosedId)

    // Create group dialog end-to-end inside TabOverviewSheetContent
    composeRule.onNodeWithTag("create_tab_group_button").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("tab_group_dialog").assertIsDisplayed()
    composeRule.onNodeWithTag("tab_group_name_input").performTextInput("Work Tabs")
    composeRule.onNodeWithTag("tab_group_color_2").performClick()
    composeRule.onNodeWithTag("tab_group_save_button").performClick()
    composeRule.waitForIdle()
    assertEquals("Work Tabs", createdGroupName)
  }

  @Test
  fun `tab group editor dialog creates group with name and color`() {
    var savedName: String? = null
    var savedColor: Long? = null

    composeRule.setContent {
      UabTheme {
        com.example.ui.screens.TabGroupEditorDialog(
          existingGroup = null,
          onDismiss = {},
          onSave = { name, color ->
            savedName = name
            savedColor = color
          },
        )
      }
    }

    composeRule.onNodeWithTag("tab_group_dialog").assertIsDisplayed()
    composeRule.onNodeWithTag("tab_group_name_input").performTextInput("Work Tabs")
    composeRule.onNodeWithTag("tab_group_color_2").performClick()
    composeRule.onNodeWithTag("tab_group_save_button").performClick()
    composeRule.waitForIdle()
    assertEquals("Work Tabs", savedName)
    assertEquals(TabGroupPalette.colors[2], savedColor)
  }

  @Test
  fun `session restore banner and protected tab close dialog invoke expected actions`() {
    var restoreChosen: Boolean? = null
    var closeConfirmed: Boolean? = null

    composeRule.setContent {
      UabTheme {
        SessionRestoreBanner(
          tabCount = 3,
          profileName = "Work",
          onRestore = { restoreChosen = true },
          onStartFresh = { restoreChosen = false },
        )
        ProtectedTabCloseDialog(
          tabTitle = "Checkout",
          reasons = listOf("Active automation is running on this tab."),
          onConfirmClose = { closeConfirmed = true },
          onKeepTab = { closeConfirmed = false },
        )
      }
    }

    composeRule.onNodeWithTag("session_restore_banner").assertIsDisplayed()
    composeRule.onNodeWithTag("restore_session_button").performClick()
    assertEquals(true, restoreChosen)

    composeRule.onNodeWithTag("start_fresh_session_button").performClick()
    assertEquals(false, restoreChosen)

    composeRule.onNodeWithTag("confirm_close_protected_tab_dialog").assertIsDisplayed()
    composeRule.onNodeWithText("• Active automation is running on this tab.").assertIsDisplayed()
    composeRule.onNodeWithTag("cancel_close_protected_tab_button").performClick()
    assertEquals(false, closeConfirmed)

    composeRule.onNodeWithTag("confirm_close_protected_tab_button").performClick()
    assertEquals(true, closeConfirmed)
  }

  @Test
  fun `settings tabs and session card triggers tab limits and restore toggles`() {
    var selectedMaxTabs = 25
    var selectedLiveLimit = 4
    var autoSuspend = true
    var askRestore = true

    composeRule.setContent {
      UabTheme {
        TabsAndSessionSettingsCard(
          maxTabsPerProfile = selectedMaxTabs,
          maxLiveWebViewsPerProfile = selectedLiveLimit,
          autoSuspendBackgroundTabs = autoSuspend,
          askBeforeRestoringSession = askRestore,
          onMaxTabsSelected = { selectedMaxTabs = it },
          onMaxLiveWebViewsSelected = { selectedLiveLimit = it },
          onAutoSuspendChanged = { autoSuspend = it },
          onAskRestoreChanged = { askRestore = it },
        )
      }
    }

    composeRule.onNodeWithTag("max_tabs_limit_40").performClick()
    assertEquals(40, selectedMaxTabs)

    composeRule.onNodeWithTag("max_live_webviews_6").performClick()
    assertEquals(6, selectedLiveLimit)

    composeRule.onNodeWithTag("settings_auto_suspend_switch").performClick()
    assertTrue(!autoSuspend)

    composeRule.onNodeWithTag("settings_ask_restore_switch").performClick()
    assertTrue(!askRestore)
  }
}
