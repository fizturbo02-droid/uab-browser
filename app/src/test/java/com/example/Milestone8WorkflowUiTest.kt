package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone8WorkflowUiTest {

  @get:Rule
  val composeTestRule = createAndroidComposeRule<MainActivity>()

  @Test
  fun `visual workflow builder opens from automations screen creates workflow adds nodes opens preview sheet and rejects malformed JSON import`() {
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("browser_home_view").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.waitForIdle()

    // Navigate to Automations tab -> click Visual Workflows button
    composeTestRule.onNodeWithTag("nav_automations").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("recordings_open_workflows_button").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("workflows_screen").assertIsDisplayed()
    composeTestRule.onNodeWithTag("workflows_empty_state").assertIsDisplayed()

    // Test invalid JSON paste import rejection
    composeTestRule.onNodeWithTag("workflows_paste_import_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("workflow_paste_json_input").performTextInput("{ invalid json payload }")
    composeTestRule.onNodeWithTag("workflow_paste_json_confirm").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("workflows_error_banner").assertIsDisplayed()

    // Create a new visual workflow
    composeTestRule.onNodeWithTag("workflows_create_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("workflow_create_name_input").performTextInput("Order Verification Flow")
    composeTestRule.onNodeWithTag("workflow_create_desc_input").performTextInput("Visual DAG workflow")
    composeTestRule.onNodeWithTag("workflow_create_confirm_button").performClick()
    composeTestRule.waitForIdle()

    // Editor opens with valid starter graph (START -> END)
    composeTestRule.onNodeWithTag("workflow_editor_screen").assertIsDisplayed()
    composeTestRule.onNodeWithTag("workflow_canvas").assertIsDisplayed()
    composeTestRule.onNodeWithTag("workflow_validation_status_chip").assertIsDisplayed()
    composeTestRule.onNodeWithTag("workflow_editor_run_button").assertIsEnabled()

    // Add a Note node (remains valid since NOTE nodes are non-executable annotations)
    composeTestRule.onNodeWithTag("workflow_add_note_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("workflow_editor_run_button").assertIsEnabled()

    // Save workflow revision
    composeTestRule.onNodeWithTag("workflow_editor_save_button").performClick()
    composeTestRule.waitForIdle()

    // Open compiled plan preview & validation sheet
    composeTestRule.onNodeWithTag("workflow_editor_preview_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("workflow_validation_preview_sheet").assertIsDisplayed()
    composeTestRule.onNodeWithTag("workflow_tab_compiled").assertIsDisplayed()
    composeTestRule.onNodeWithTag("workflow_tab_validation").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("workflow_validation_clean_card").assertIsDisplayed()
  }
}
