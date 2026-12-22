package com.example.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.R
import kotlinx.serialization.Serializable

sealed interface UabRoute {
  @Serializable data object Browser : UabRoute
  @Serializable data object Automations : UabRoute
  @Serializable data object Extraction : UabRoute
  @Serializable data object Workflows : UabRoute
  @Serializable data class WorkflowEditor(val workflowId: String) : UabRoute
  @Serializable data object Scripts : UabRoute
  @Serializable data object Inspector : UabRoute
  @Serializable data object Profiles : UabRoute
  @Serializable data object History : UabRoute
  @Serializable data object Downloads : UabRoute
  @Serializable data object MediaVaults : UabRoute
  @Serializable data object Settings : UabRoute
}

data class TopLevelDestination(
  val route: UabRoute,
  @StringRes val labelRes: Int,
  val selectedIcon: ImageVector,
  val unselectedIcon: ImageVector,
  val testTag: String,
)

object UabDestinations {
  val topLevel: List<TopLevelDestination> = listOf(
    TopLevelDestination(
      route = UabRoute.Browser,
      labelRes = R.string.nav_browser,
      selectedIcon = Icons.Rounded.Language,
      unselectedIcon = Icons.Outlined.Language,
      testTag = "nav_browser",
    ),
    TopLevelDestination(
      route = UabRoute.Automations,
      labelRes = R.string.nav_automations,
      selectedIcon = Icons.Rounded.Bolt,
      unselectedIcon = Icons.Outlined.Bolt,
      testTag = "nav_automations",
    ),
    TopLevelDestination(
      route = UabRoute.Inspector,
      labelRes = R.string.nav_inspector,
      selectedIcon = Icons.Rounded.BugReport,
      unselectedIcon = Icons.Outlined.BugReport,
      testTag = "nav_inspector",
    ),
    TopLevelDestination(
      route = UabRoute.Profiles,
      labelRes = R.string.nav_profiles,
      selectedIcon = Icons.Rounded.AccountCircle,
      unselectedIcon = Icons.Outlined.AccountCircle,
      testTag = "nav_profiles",
    ),
    TopLevelDestination(
      route = UabRoute.History,
      labelRes = R.string.nav_history,
      selectedIcon = Icons.Rounded.History,
      unselectedIcon = Icons.Outlined.History,
      testTag = "nav_history",
    ),
    TopLevelDestination(
      route = UabRoute.Settings,
      labelRes = R.string.nav_settings,
      selectedIcon = Icons.Rounded.Settings,
      unselectedIcon = Icons.Outlined.Settings,
      testTag = "nav_settings",
    ),
  )
}
