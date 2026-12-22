package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.uab.core.ModuleBoundaryStatus

enum class PlaceholderDomain(
  val icon: ImageVector,
  val targetMilestone: String,
  val relatedModules: List<String>,
  val testTag: String,
) {
  AUTOMATIONS(
    icon = Icons.Rounded.Bolt,
    targetMilestone = "Milestones 4–10",
    relatedModules = listOf(":recorder", ":automation", ":conditions", ":extraction", ":workflow", ":scripting", ":visual"),
    testTag = "placeholder_automations_screen",
  ),
  INSPECTOR(
    icon = Icons.Rounded.BugReport,
    targetMilestone = "Milestone 3",
    relatedModules = listOf(":inspector", ":extraction"),
    testTag = "placeholder_inspector_screen",
  ),
  PROFILES(
    icon = Icons.Rounded.AccountCircle,
    targetMilestone = "Milestone 2",
    relatedModules = listOf(":profiles", ":storage"),
    testTag = "placeholder_profiles_screen",
  ),
  HISTORY(
    icon = Icons.Rounded.History,
    targetMilestone = "Milestone 11",
    relatedModules = listOf(":diagnostics", ":storage"),
    testTag = "placeholder_history_screen",
  ),
}

@Composable
fun MilestonePlaceholderScreen(
  domain: PlaceholderDomain,
  moduleBoundaries: List<ModuleBoundaryStatus>,
  extraDiagnosticNote: String? = null,
  modifier: Modifier = Modifier,
) {
  val (titleRes, descRes) = when (domain) {
    PlaceholderDomain.AUTOMATIONS -> R.string.placeholder_automations_title to R.string.placeholder_automations_desc
    PlaceholderDomain.INSPECTOR -> R.string.placeholder_inspector_title to R.string.placeholder_inspector_desc
    PlaceholderDomain.PROFILES -> R.string.placeholder_profiles_title to R.string.placeholder_profiles_desc
    PlaceholderDomain.HISTORY -> R.string.placeholder_history_title to R.string.placeholder_history_desc
  }

  val relevantModules = moduleBoundaries.filter { it.moduleName in domain.relatedModules }

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .testTag(domain.testTag),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    item {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.18f)),
        modifier = Modifier
          .widthIn(max = 720.dp)
          .fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier.padding(20.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Surface(
              shape = CircleShape,
              color = MaterialTheme.colorScheme.primaryContainer,
            ) {
              Icon(
                imageVector = domain.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier
                  .padding(12.dp)
                  .size(24.dp),
              )
            }
            Column {
              Text(
                text = stringResource(titleRes),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                text = "${stringResource(R.string.placeholder_milestone_tag)}: ${domain.targetMilestone}",
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                color = MaterialTheme.colorScheme.primary,
              )
            }
          }

          Text(
            text = stringResource(descRes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )

          if (!extraDiagnosticNote.isNullOrBlank()) {
            Surface(
              shape = MaterialTheme.shapes.small,
              color = MaterialTheme.colorScheme.secondaryContainer,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                text = extraDiagnosticNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(12.dp),
              )
            }
          }
        }
      }
    }

    item {
      Text(
        text = stringResource(R.string.placeholder_boundary_ready),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
          .widthIn(max = 720.dp)
          .fillMaxWidth(),
      )
    }

    items(relevantModules, key = { it.moduleName }) { module ->
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier
          .widthIn(max = 720.dp)
          .fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(14.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Icon(
            imageVector = if (module.implemented) Icons.Rounded.CheckCircle else Icons.Rounded.Schedule,
            contentDescription = null,
            tint = if (module.implemented) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
          )
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = module.moduleName,
              style = MaterialTheme.typography.titleSmall.copy(fontFamily = JetBrainsMonoFontFamily),
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = module.summary,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surface,
          ) {
            Text(
              text = module.milestoneLabel,
              style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
          }
        }
      }
    }
  }
}
