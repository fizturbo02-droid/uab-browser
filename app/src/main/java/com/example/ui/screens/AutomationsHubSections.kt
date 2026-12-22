package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.viewmodel.WorkflowUiState
import com.uab.workflow.WorkflowMetadata

internal enum class AutomationsHubTab {
  RECORDED,
  WORKFLOWS,
  TOOLS,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AutomationsHubHeader(
  selectedTab: AutomationsHubTab,
  recordedCount: Int,
  workflowCount: Int,
  hasCopiedElement: Boolean,
  onSelectTab: (AutomationsHubTab) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier
      .widthIn(max = 760.dp)
      .fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(
      text = stringResource(R.string.automations_hub_title),
      style = MaterialTheme.typography.headlineSmall,
      fontWeight = FontWeight.SemiBold,
    )
    PrimaryTabRow(
      selectedTabIndex = selectedTab.ordinal,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("automations_hub_tabs"),
    ) {
      Tab(
        selected = selectedTab == AutomationsHubTab.RECORDED,
        onClick = { onSelectTab(AutomationsHubTab.RECORDED) },
        icon = { Icon(Icons.Rounded.FiberManualRecord, contentDescription = null, modifier = Modifier.size(16.dp)) },
        text = {
          Text(
            text = "${stringResource(R.string.automations_tab_recorded)} ($recordedCount)",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        },
        modifier = Modifier.testTag("automations_tab_recorded"),
      )
      Tab(
        selected = selectedTab == AutomationsHubTab.WORKFLOWS,
        onClick = { onSelectTab(AutomationsHubTab.WORKFLOWS) },
        icon = { Icon(Icons.Rounded.AccountTree, contentDescription = null, modifier = Modifier.size(16.dp)) },
        text = {
          Text(
            text = "${stringResource(R.string.automations_tab_workflows)} ($workflowCount)",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        },
        modifier = Modifier.testTag("automations_tab_workflows"),
      )
      Tab(
        selected = selectedTab == AutomationsHubTab.TOOLS,
        onClick = { onSelectTab(AutomationsHubTab.TOOLS) },
        icon = { Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(16.dp)) },
        text = {
          val suffix = if (hasCopiedElement) " •" else ""
          Text(
            text = "${stringResource(R.string.automations_tab_tools)}$suffix",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        },
        modifier = Modifier.testTag("automations_tab_tools"),
      )
    }
  }
}

@Composable
internal fun AutomationsSectionHeaderCard(
  title: String,
  subtitle: String,
  count: Int? = null,
  icon: ImageVector,
  modifier: Modifier = Modifier,
  action: (@Composable () -> Unit)? = null,
) {
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    modifier = modifier
      .widthIn(max = 760.dp)
      .fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
      ) {
        Icon(
          imageVector = icon,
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
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          if (count != null) {
            Surface(
              shape = RoundedCornerShape(999.dp),
              color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
              Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
              )
            }
          }
        }
        Text(
          text = subtitle,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
      if (action != null) {
        action()
      }
    }
  }
}

@Composable
internal fun AutomationsToolNavCard(
  title: String,
  description: String,
  icon: ImageVector,
  testTag: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Card(
    onClick = onClick,
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = modifier
      .widthIn(max = 760.dp)
      .fillMaxWidth()
      .minimumInteractiveComponentSize()
      .testTag(testTag),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
      ) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSecondaryContainer,
          modifier = Modifier
            .padding(10.dp)
            .size(20.dp),
        )
      }
      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(
          text = title,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
        )
        Text(
          text = description,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      Icon(
        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
internal fun VisualWorkflowsTabHeaderControls(
  workflowState: WorkflowUiState,
  onSearchQueryChange: (String) -> Unit,
  onToggleShowAllProfiles: (Boolean) -> Unit,
  onCreateWorkflow: () -> Unit,
  onOpenFullManager: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier
      .widthIn(max = 760.dp)
      .fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    AutomationsSectionHeaderCard(
      title = stringResource(R.string.visual_workflows_section_title),
      subtitle = stringResource(R.string.visual_workflows_section_subtitle),
      count = workflowState.workflows.size,
      icon = Icons.Rounded.AccountTree,
      action = {
        Button(
          onClick = onCreateWorkflow,
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("automations_new_visual_workflow_button"),
        ) {
          Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(4.dp))
          Text(stringResource(R.string.workflows_new_button), maxLines = 1)
        }
      },
    )
    OutlinedTextField(
      value = workflowState.searchQuery,
      onValueChange = onSearchQueryChange,
      label = { Text("Filter visual workflows") },
      singleLine = true,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("automations_workflows_search_input"),
    )
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      FilterChip(
        selected = !workflowState.showAllProfiles,
        onClick = { onToggleShowAllProfiles(false) },
        label = { Text("${stringResource(R.string.recordings_filter_active)}: ${workflowState.activeProfileName}") },
        modifier = Modifier.testTag("automations_workflows_filter_active"),
      )
      FilterChip(
        selected = workflowState.showAllProfiles,
        onClick = { onToggleShowAllProfiles(true) },
        label = { Text(stringResource(R.string.recordings_filter_all)) },
        modifier = Modifier.testTag("automations_workflows_filter_all"),
      )
      AssistChip(
        onClick = onOpenFullManager,
        label = { Text(stringResource(R.string.visual_workflows_manage_all)) },
        leadingIcon = { Icon(Icons.Rounded.AccountTree, contentDescription = null, modifier = Modifier.size(16.dp)) },
        modifier = Modifier.testTag("recordings_open_workflows_button"),
      )
    }
  }
}

@Composable
internal fun VisualWorkflowsEmptyStateCard(
  onCreateWorkflow: () -> Unit,
  onOpenFullManager: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = modifier
      .widthIn(max = 760.dp)
      .fillMaxWidth()
      .testTag("automations_workflows_empty_state"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(24.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Icon(
        imageVector = Icons.Rounded.AccountTree,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(36.dp),
      )
      Text(
        text = stringResource(R.string.workflows_empty_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
      )
      Text(
        text = stringResource(R.string.workflows_empty_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Button(
          onClick = onCreateWorkflow,
          modifier = Modifier.minimumInteractiveComponentSize(),
        ) {
          Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(4.dp))
          Text(stringResource(R.string.workflows_new_button))
        }
        OutlinedButton(
          onClick = onOpenFullManager,
          modifier = Modifier.minimumInteractiveComponentSize(),
        ) {
          Text(stringResource(R.string.visual_workflows_manage_all))
        }
      }
    }
  }
}

@Composable
internal fun AutomationToolCardsGroup(
  onNavigateToWorkflows: () -> Unit,
  onNavigateToScripts: () -> Unit,
  onNavigateToExtraction: () -> Unit,
  onNavigateToMediaVaults: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier
      .widthIn(max = 760.dp)
      .fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    AutomationsToolNavCard(
      title = stringResource(R.string.automations_tools_vaults_title),
      description = stringResource(R.string.automations_tools_vaults_desc),
      icon = Icons.Rounded.FolderOpen,
      testTag = "automations_tool_vaults_card",
      onClick = onNavigateToMediaVaults,
    )
    AutomationsToolNavCard(
      title = stringResource(R.string.workflows_open_button),
      description = stringResource(R.string.automations_tools_workflows_desc),
      icon = Icons.Rounded.AccountTree,
      testTag = "automations_tool_workflows_card",
      onClick = onNavigateToWorkflows,
    )
    AutomationsToolNavCard(
      title = stringResource(R.string.scripts_open_button),
      description = stringResource(R.string.automations_tools_scripts_desc),
      icon = Icons.Rounded.Code,
      testTag = "recordings_open_scripts_button",
      onClick = onNavigateToScripts,
    )
    AutomationsToolNavCard(
      title = stringResource(R.string.recordings_data_variables),
      description = stringResource(R.string.automations_tools_extraction_desc),
      icon = Icons.Rounded.TableChart,
      testTag = "recordings_open_extraction_button",
      onClick = onNavigateToExtraction,
    )
  }
}
