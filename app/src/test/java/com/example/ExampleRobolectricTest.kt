package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.uab.storage.repository.RoomBrowserPersistenceRepository
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @get:Rule
  val composeTestRule = createAndroidComposeRule<MainActivity>()

  @Test
  fun `app name matches UAB Browser`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("UAB Browser", appName)
  }

  @Test
  fun `navigation shell switches between browser, profiles, placeholders, and settings`() {
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("browser_home_view").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("address_bar_input").assertIsDisplayed()
    composeTestRule.onNodeWithTag("browser_home_view").assertIsDisplayed()
    composeTestRule.onNodeWithTag("browser_profile_selector").assertIsDisplayed()
    composeTestRule.onNodeWithTag("browser_recorder_strip").assertIsDisplayed()
    composeTestRule.onNodeWithTag("browser_select_element_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("browser_record_start_button").assertIsDisplayed()

    composeTestRule.onNodeWithTag("nav_automations").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("recordings_screen").assertIsDisplayed()
    composeTestRule.onNodeWithTag("recordings_milestone5_notice").assertIsDisplayed()
    composeTestRule.onNodeWithTag("recordings_list")
      .performScrollToNode(hasTestTag("recordings_open_browser_button"))
    composeTestRule.onNodeWithTag("recordings_open_browser_button").assertIsDisplayed()

    composeTestRule.onNodeWithTag("nav_inspector").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("inspector_screen").assertIsDisplayed()
    composeTestRule.onNodeWithTag("inspector_inspect_full_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("inspector_inspect_interactive_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("inspector_form_dirty_badge").assertIsDisplayed()
    composeTestRule.onNodeWithTag("inspector_inspect_full_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("inspector_error_banner").assertIsDisplayed()

    composeTestRule.onNodeWithTag("nav_profiles").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("profiles_screen").assertIsDisplayed()
    composeTestRule.onNodeWithTag("profiles_compatibility_banner").assertIsDisplayed()
    composeTestRule.onNodeWithTag("profile_card_${RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID}")
      .assertIsDisplayed()

    composeTestRule.onNodeWithTag("nav_history").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("execution_history_screen").assertIsDisplayed()
    composeTestRule.onNodeWithTag("diagnostics_export_json_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("diagnostics_export_txt_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("diagnostics_copy_report_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("execution_history_list")
      .performScrollToNode(hasTestTag("execution_history_empty"))
    composeTestRule.onNodeWithTag("execution_history_empty").assertIsDisplayed()
    composeTestRule.onNodeWithTag("execution_history_open_recordings").assertIsDisplayed()

    composeTestRule.onNodeWithTag("nav_settings").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("settings_screen").assertIsDisplayed()
    composeTestRule.onNodeWithTag("diagnostics_export_json_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("diagnostics_export_txt_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("diagnostics_copy_report_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("settings_screen").performScrollToNode(hasTestTag("settings_compat_notice"))
    composeTestRule.onNodeWithTag("settings_compat_notice").assertIsDisplayed()

    composeTestRule.onNodeWithTag("nav_browser").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("address_bar_input").assertIsDisplayed()
  }

  @Test
  fun `tab switcher and profile quick selector sheets open from browser toolbar`() {
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("browser_home_view").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("browser_tabs_button").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("tab_switcher_sheet").assertIsDisplayed()
    composeTestRule.onNodeWithTag("new_tab_button").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("browser_profile_selector").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("profile_selector_sheet").assertIsDisplayed()
    composeTestRule.onNodeWithTag("quick_switch_profile_${RoomBrowserPersistenceRepository.DEFAULT_PROFILE_ID}")
      .assertIsDisplayed()
  }

  @Test
  fun `extraction screen opens from automations and switches between definitions runs and variables tabs`() {
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("browser_home_view").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("nav_automations").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("recordings_open_extraction_button").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("extraction_screen").assertIsDisplayed()
    composeTestRule.onNodeWithTag("extraction_empty_definitions").assertIsDisplayed()

    composeTestRule.onNodeWithTag("extraction_tab_history").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("extraction_runs_empty").assertIsDisplayed()

    composeTestRule.onNodeWithTag("extraction_tab_variables").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("extraction_back_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("recordings_screen").assertIsDisplayed()
  }
}
