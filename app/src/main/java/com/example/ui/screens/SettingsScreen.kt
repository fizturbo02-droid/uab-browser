package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.SettingsViewModel
import com.uab.core.SearchEngine
import com.uab.core.ThemeMode
import com.uab.core.UserAgentMode

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
  viewModel: SettingsViewModel,
  modifier: Modifier = Modifier,
) {
  val settings by viewModel.settings.collectAsStateWithLifecycle()
  val profiles by viewModel.profiles.collectAsStateWithLifecycle()
  val selectedProfileId by viewModel.selectedProfileId.collectAsStateWithLifecycle()
  val activeProfileId by viewModel.activeProfileId.collectAsStateWithLifecycle()
  val profileSummaries by viewModel.profileSettingsSummaries.collectAsStateWithLifecycle()
  val selectedProfile = profiles.firstOrNull { it.id == selectedProfileId }
  val selectedProfileLabel = selectedProfile?.profileName ?: "Default"
  val isSelectedProfileActive = selectedProfileId == activeProfileId
  val webKit = viewModel.webKitCapabilities

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .testTag("settings_screen"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    item {
      Column(
        modifier = Modifier
          .widthIn(max = 720.dp)
          .fillMaxWidth(),
      ) {
        Text(
          text = stringResource(R.string.settings_title),
          style = MaterialTheme.typography.headlineMedium,
          color = MaterialTheme.colorScheme.onBackground,
        )
      }
    }

    item {
      DiagnosticsExportHostCard(
        settingsViewModel = viewModel,
        modifier = Modifier.widthIn(max = 720.dp),
      )
    }

    item {
      SettingsSectionCard(
        title = stringResource(R.string.settings_section_profile_scope),
      ) {
        Text(
          text = stringResource(R.string.settings_profile_scope_desc),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          profiles.forEach { profile ->
            val summary = profileSummaries[profile.id]
            val modeLabel = if (summary?.defaultUserAgentMode == UserAgentMode.DESKTOP) {
              stringResource(R.string.browser_ua_desktop)
            } else {
              stringResource(R.string.browser_ua_mobile)
            }
            val activeTag = if (profile.id == activeProfileId) " • Active" else ""
            FilterChip(
              selected = profile.id == selectedProfileId,
              onClick = { viewModel.selectSettingsProfile(profile.id) },
              label = { Text("${profile.profileName} ($modeLabel$activeTag)") },
              modifier = Modifier.testTag("settings_profile_chip_${profile.id}"),
            )
          }
        }
        Surface(
          shape = MaterialTheme.shapes.small,
          color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_selected_profile_banner"),
        ) {
          Text(
            text = if (isSelectedProfileActive) {
              stringResource(R.string.settings_configuring_active_profile, selectedProfileLabel)
            } else {
              stringResource(R.string.settings_configuring_other_profile, selectedProfileLabel)
            },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
          )
        }
      }
    }

    item {
      SettingsSectionCard(
        title = "${stringResource(R.string.settings_section_browser)} • $selectedProfileLabel",
      ) {
        Text(
          text = stringResource(R.string.settings_search_engine),
          style = MaterialTheme.typography.titleSmall,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          SearchEngine.entries.forEach { engine ->
            FilterChip(
              selected = settings.searchEngine == engine,
              onClick = { viewModel.setSearchEngine(engine) },
              label = { Text(engine.displayName) },
              modifier = Modifier.testTag("search_engine_${engine.name.lowercase()}"),
            )
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))

        Text(
          text = stringResource(R.string.settings_default_ua),
          style = MaterialTheme.typography.titleSmall,
        )
        Text(
          text = stringResource(R.string.settings_default_ua_desc),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          UserAgentMode.entries.forEach { mode ->
            FilterChip(
              selected = settings.defaultUserAgentMode == mode,
              onClick = { viewModel.setDefaultUserAgentMode(mode) },
              label = {
                Text(
                  if (mode == UserAgentMode.MOBILE) {
                    stringResource(R.string.browser_ua_mobile)
                  } else {
                    stringResource(R.string.browser_ua_desktop)
                  }
                )
              },
              modifier = Modifier.testTag("default_ua_${mode.name.lowercase()}"),
            )
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))

        SettingsSwitchRow(
          title = stringResource(R.string.settings_javascript),
          subtitle = stringResource(R.string.settings_javascript_desc),
          checked = settings.javaScriptEnabled,
          onCheckedChange = viewModel::setJavaScriptEnabled,
          testTag = "settings_js_switch",
        )

        SettingsSwitchRow(
          title = stringResource(R.string.settings_https_only),
          subtitle = stringResource(R.string.settings_https_only_desc),
          checked = settings.httpsOnly,
          onCheckedChange = viewModel::setHttpsOnly,
          testTag = "settings_https_switch",
        )

        SettingsSwitchRow(
          title = stringResource(R.string.settings_smart_recognition),
          subtitle = stringResource(R.string.settings_smart_recognition_desc),
          checked = settings.smartElementRecognition,
          onCheckedChange = viewModel::setSmartElementRecognition,
          testTag = "settings_smart_recognition_switch",
        )
      }
    }

    item {
      TabsAndSessionSettingsCard(
        maxTabsPerProfile = settings.maxTabsPerProfile,
        maxLiveWebViewsPerProfile = settings.maxLiveWebViewsPerProfile,
        autoSuspendBackgroundTabs = settings.autoSuspendBackgroundTabs,
        askBeforeRestoringSession = settings.askBeforeRestoringSession,
        onMaxTabsSelected = viewModel::setMaxTabsPerProfile,
        onMaxLiveWebViewsSelected = viewModel::setMaxLiveWebViewsPerProfile,
        onAutoSuspendChanged = viewModel::setAutoSuspendBackgroundTabs,
        onAskRestoreChanged = viewModel::setAskBeforeRestoringSession,
      )
    }

    item {
      SettingsSectionCard(
        title = stringResource(R.string.settings_section_appearance),
      ) {
        Text(
          text = stringResource(R.string.settings_theme_mode),
          style = MaterialTheme.typography.titleSmall,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          ThemeMode.entries.forEach { mode ->
            FilterChip(
              selected = settings.themeMode == mode,
              onClick = { viewModel.setThemeMode(mode) },
              label = { Text(mode.displayName) },
              modifier = Modifier.testTag("theme_mode_${mode.name.lowercase()}"),
            )
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))

        SettingsSwitchRow(
          title = stringResource(R.string.settings_dynamic_color),
          subtitle = stringResource(R.string.settings_dynamic_color_desc),
          checked = settings.dynamicColorEnabled,
          onCheckedChange = viewModel::setDynamicColorEnabled,
          testTag = "settings_dynamic_color_switch",
        )
      }
    }

    item {
      SettingsSectionCard(
        title = stringResource(R.string.settings_section_compatibility),
      ) {
        DiagnosticKeyValueRow(
          label = stringResource(R.string.settings_webview_pkg),
          value = webKit.webViewPackageName,
        )
        DiagnosticKeyValueRow(
          label = stringResource(R.string.settings_webview_version),
          value = webKit.webViewVersionName,
        )
        DiagnosticKeyValueRow(
          label = stringResource(R.string.settings_multiprofile_api),
          value = stringResource(
            if (webKit.multiProfileSupported) R.string.settings_supported else R.string.settings_unavailable
          ),
        )
        DiagnosticKeyValueRow(
          label = stringResource(R.string.settings_android_sdk),
          value = "Android ${viewModel.androidRelease} (API ${viewModel.androidApiLevel})",
        )
        Surface(
          shape = MaterialTheme.shapes.small,
          color = if (webKit.multiProfileSupported) {
            MaterialTheme.colorScheme.secondaryContainer
          } else {
            MaterialTheme.colorScheme.errorContainer
          },
          modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_compat_notice"),
        ) {
          Text(
            text = viewModel.profileCompatibility.fallbackStrategyDescription,
            style = MaterialTheme.typography.bodySmall,
            color = if (webKit.multiProfileSupported) {
              MaterialTheme.colorScheme.onSecondaryContainer
            } else {
              MaterialTheme.colorScheme.onErrorContainer
            },
            modifier = Modifier.padding(10.dp),
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TabsAndSessionSettingsCard(
  maxTabsPerProfile: Int,
  maxLiveWebViewsPerProfile: Int,
  autoSuspendBackgroundTabs: Boolean,
  askBeforeRestoringSession: Boolean,
  onMaxTabsSelected: (Int) -> Unit,
  onMaxLiveWebViewsSelected: (Int) -> Unit,
  onAutoSuspendChanged: (Boolean) -> Unit,
  onAskRestoreChanged: (Boolean) -> Unit,
) {
  SettingsSectionCard(
    title = stringResource(R.string.settings_section_tabs_session),
  ) {
    Text(
      text = stringResource(R.string.settings_max_tabs_label),
      style = MaterialTheme.typography.titleSmall,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      listOf(10, 15, 25, 40, 50).forEach { limit ->
        FilterChip(
          selected = maxTabsPerProfile == limit,
          onClick = { onMaxTabsSelected(limit) },
          label = { Text(limit.toString()) },
          modifier = Modifier.testTag("max_tabs_limit_$limit"),
        )
      }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))

    Text(
      text = stringResource(R.string.settings_max_live_webviews_label),
      style = MaterialTheme.typography.titleSmall,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      listOf(2, 4, 6, 8).forEach { limit ->
        FilterChip(
          selected = maxLiveWebViewsPerProfile == limit,
          onClick = { onMaxLiveWebViewsSelected(limit) },
          label = { Text(limit.toString()) },
          modifier = Modifier.testTag("max_live_webviews_$limit"),
        )
      }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))

    SettingsSwitchRow(
      title = stringResource(R.string.settings_auto_suspend_title),
      subtitle = stringResource(R.string.settings_auto_suspend_desc),
      checked = autoSuspendBackgroundTabs,
      onCheckedChange = onAutoSuspendChanged,
      testTag = "settings_auto_suspend_switch",
    )

    SettingsSwitchRow(
      title = stringResource(R.string.settings_ask_restore_title),
      subtitle = stringResource(R.string.settings_ask_restore_desc),
      checked = askBeforeRestoringSession,
      onCheckedChange = onAskRestoreChanged,
      testTag = "settings_ask_restore_switch",
    )
  }
}

@Composable
private fun SettingsSectionCard(
  title: String,
  content: @Composable () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)),
    modifier = Modifier
      .widthIn(max = 720.dp)
      .fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
      )
      content()
    }
  }
}

@Composable
private fun SettingsSwitchRow(
  title: String,
  subtitle: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  testTag: String,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
      modifier = Modifier.testTag(testTag),
    )
  }
}

@Composable
private fun DiagnosticKeyValueRow(
  label: String,
  value: String,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Surface(
      shape = MaterialTheme.shapes.small,
      color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
      Text(
        text = value,
        style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
      )
    }
  }
}
