package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.example.ui.screens.ConditionBuilderMode
import com.example.ui.screens.ConditionBuilderSheetContent
import com.example.ui.screens.ExecutionProgressCard
import com.example.ui.theme.UabTheme
import com.example.viewmodel.AvailableConditionVariableHint
import com.uab.automation.AutomationExecutionState
import com.uab.automation.AutomationExecutionStatus
import com.uab.conditions.ConditionDefinition
import com.uab.conditions.ConditionErrorPolicy
import com.uab.conditions.ConditionValueType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Milestone7ConditionUiTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `condition builder sheet previews expression validates errors and saves structured AST`() {
    var savedDef: ConditionDefinition? = null
    var savedDesc: String? = null

    composeTestRule.setContent {
      UabTheme {
        ConditionBuilderSheetContent(
          mode = ConditionBuilderMode.CREATE_IF,
          initialDefinition = null,
          availableVariables = listOf(
            AvailableConditionVariableHint("price", ConditionValueType.NUMBER, "Extracted (#1)"),
            AvailableConditionVariableHint("in_stock", ConditionValueType.BOOLEAN, "User Defined"),
          ),
          onSave = { def, desc ->
            savedDef = def
            savedDesc = desc
          },
          onClose = {},
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("condition_builder_sheet").assertIsDisplayed()
    composeTestRule.onNodeWithTag("condition_builder_preview_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("condition_builder_save_button").assertIsEnabled()

    // Invalid empty variable path disables save and displays validation banner
    composeTestRule.onNodeWithTag("condition_left_path_input").performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("condition_builder_validation_error").assertIsDisplayed()
    composeTestRule.onNodeWithTag("condition_builder_save_button").assertIsNotEnabled()

    // Enter valid nested object path and custom error policy + save
    composeTestRule.onNodeWithTag("condition_left_path_input").performScrollTo().performTextReplacement("product.price")
    composeTestRule.onNodeWithTag("condition_error_policy_SKIP_CONDITIONAL_BLOCK").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("condition_builder_description_input").performScrollTo().performTextReplacement("Discount Check")
    composeTestRule.onNodeWithTag("condition_builder_save_button").performClick()
    composeTestRule.waitForIdle()

    assertNotNull(savedDef)
    assertEquals(ConditionErrorPolicy.SKIP_CONDITIONAL_BLOCK, savedDef!!.errorPolicy)
    assertEquals("Discount Check", savedDesc)
  }

  @Test
  fun `execution progress card renders skipped action count and conditional branch outcome badge`() {
    val state = AutomationExecutionState(
      executionId = "exec_ui_1",
      recordingId = "rec_1",
      recordingName = "Price Branch Flow",
      profileId = "p1",
      tabId = "tab1",
      status = AutomationExecutionStatus.RUNNING,
      totalActions = 6,
      currentActionIndex = 3,
      successfulActionCount = 2,
      failedActionCount = 0,
      skippedActionCount = 2,
      activeConditionSummary = "price < 100",
      lastConditionResult = false,
      lastBranchDecision = "ELSE branch selected",
      activeNestingDepth = 1,
    )

    composeTestRule.setContent {
      UabTheme {
        ExecutionProgressCard(
          state = state,
          onPause = {},
          onResume = {},
          onCancel = {},
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("execution_progress_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("execution_skipped_count").assertIsDisplayed()
    composeTestRule.onNodeWithTag("execution_condition_branch_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("execution_condition_result_badge").assertIsDisplayed()
    composeTestRule.onNodeWithTag("execution_branch_decision_text").assertIsDisplayed()
  }

  @Test
  fun `condition builder defaults to live internet check without variables and supports element found`() {
    var savedDef: ConditionDefinition? = null

    composeTestRule.setContent {
      UabTheme {
        ConditionBuilderSheetContent(
          mode = ConditionBuilderMode.CREATE_IF,
          initialDefinition = null,
          availableVariables = emptyList(),
          onSave = { def, _ -> savedDef = def },
          onClose = {},
        )
      }
    }

    composeTestRule.waitForIdle()
    // Defaults to live Internet Connection check instead of hardcoded "price" placeholder
    composeTestRule.onNodeWithTag("condition_live_internet_card").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("condition_builder_save_button").assertIsEnabled()

    // Switch to Element Found live condition
    composeTestRule.onNodeWithTag("condition_type_chip_ELEMENT_EXISTS").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    // Empty selector is invalid until user fills selector
    composeTestRule.onNodeWithTag("condition_builder_save_button").assertIsNotEnabled()
    composeTestRule.onNodeWithTag("condition_element_selector_input").performScrollTo().performTextReplacement("#checkout-submit")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("condition_builder_save_button").assertIsEnabled()
    composeTestRule.onNodeWithTag("condition_builder_save_button").performClick()
    composeTestRule.waitForIdle()

    assertNotNull(savedDef)
    assertEquals(
      com.uab.conditions.ConditionOperandType.ELEMENT_EXISTS,
      (savedDef!!.root.children.first() as com.uab.conditions.ConditionNode.Comparison).left.operandType,
    )
  }
}
