package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.InspectorUiState
import com.example.viewmodel.InspectorViewModel
import com.example.viewmodel.VisualInspectorViewModel
import com.uab.inspector.DomInspectionResult
import com.uab.inspector.ElementCategory
import com.uab.inspector.InspectedElement
import com.uab.inspector.InspectionExecutionStatus
import kotlin.math.roundToInt

private val quickFilterCategories = listOf(
  ElementCategory.BUTTON,
  ElementCategory.LINK,
  ElementCategory.TEXT_INPUT,
  ElementCategory.PASSWORD_INPUT,
  ElementCategory.CHECKBOX,
  ElementCategory.SELECT_DROPDOWN,
  ElementCategory.TEXTAREA,
  ElementCategory.FORM,
  ElementCategory.IMAGE,
  ElementCategory.HEADING,
  ElementCategory.ARIA_INTERACTIVE,
  ElementCategory.GENERIC_CLICKABLE,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InspectorScreen(
  viewModel: InspectorViewModel,
  onNavigateToBrowser: () -> Unit,
  visualViewModel: VisualInspectorViewModel? = null,
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  var isVisualOcrMode by rememberSaveable { mutableStateOf(false) }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
      .testTag("inspector_screen"),
  ) {
    if (visualViewModel != null) {
      Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          FilterChip(
            selected = !isVisualOcrMode,
            onClick = { isVisualOcrMode = false },
            label = { Text(stringResource(R.string.inspector_mode_dom)) },
            modifier = Modifier.testTag("inspector_mode_dom_chip"),
          )
          FilterChip(
            selected = isVisualOcrMode,
            onClick = { isVisualOcrMode = true },
            label = { Text(stringResource(R.string.inspector_mode_visual_ocr)) },
            modifier = Modifier.testTag("inspector_mode_visual_ocr_chip"),
          )
        }
      }
      HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))
    }

    if (isVisualOcrMode && visualViewModel != null) {
      VisualOcrInspectorPanel(
        viewModel = visualViewModel,
        onNavigateToBrowser = onNavigateToBrowser,
        modifier = Modifier.weight(1f).fillMaxWidth(),
      )
      return@Column
    }

    BoxWithConstraints(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth(),
    ) {
      val isExpanded = maxWidth >= 840.dp

      BackHandler(enabled = !isExpanded && uiState.selectedElement != null) {
        viewModel.selectElement(null)
      }

    if (isExpanded) {
      Row(modifier = Modifier.fillMaxSize()) {
        InspectorMainColumn(
          uiState = uiState,
          viewModel = viewModel,
          onNavigateToBrowser = onNavigateToBrowser,
          modifier = Modifier
            .weight(0.56f)
            .fillMaxHeight(),
        )
        VerticalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
        Box(
          modifier = Modifier
            .weight(0.44f)
            .fillMaxHeight(),
        ) {
          val selected = uiState.selectedElement
          if (selected != null) {
            InspectorDetailPanel(
              element = selected,
              isHighlighted = uiState.highlightedElementId == selected.nodeId,
              onHighlightElement = viewModel::highlightElement,
              onHighlightSelector = viewModel::highlightSelector,
              onClearHighlight = viewModel::clearHighlights,
              onReinspectElement = viewModel::reinspectSelectedElement,
              onViewInBrowser = onNavigateToBrowser,
              onClose = { viewModel.selectElement(null) },
              modifier = Modifier.fillMaxSize(),
            )
          } else {
            Box(
              modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
              contentAlignment = Alignment.Center,
            ) {
              Text(
                text = "Select an inspected element to view ranked selectors, attributes, bounds, frame path, and Shadow DOM hierarchy.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }
      }
    } else {
      InspectorMainColumn(
        uiState = uiState,
        viewModel = viewModel,
        onNavigateToBrowser = onNavigateToBrowser,
        modifier = Modifier.fillMaxSize(),
      )

      val selected = uiState.selectedElement
      if (selected != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
          onDismissRequest = { viewModel.selectElement(null) },
          sheetState = sheetState,
          modifier = Modifier.testTag("inspector_detail_sheet"),
        ) {
          InspectorDetailPanel(
            element = selected,
            isHighlighted = uiState.highlightedElementId == selected.nodeId,
            onHighlightElement = viewModel::highlightElement,
            onHighlightSelector = viewModel::highlightSelector,
            onClearHighlight = viewModel::clearHighlights,
            onReinspectElement = viewModel::reinspectSelectedElement,
            onViewInBrowser = {
              viewModel.selectElement(null)
              onNavigateToBrowser()
            },
            onClose = { viewModel.selectElement(null) },
            modifier = Modifier
              .fillMaxWidth()
              .padding(bottom = 16.dp),
          )
        }
      }
    }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InspectorMainColumn(
  uiState: InspectorUiState,
  viewModel: InspectorViewModel,
  onNavigateToBrowser: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(modifier = modifier) {
    InspectorTopHeader(
      uiState = uiState,
      onRefreshFormState = viewModel::refreshFormDirtyState,
    )

    AnimatedVisibility(visible = uiState.status == InspectionExecutionStatus.INSPECTING) {
      LinearProgressIndicator(
        modifier = Modifier
          .fillMaxWidth()
          .height(3.dp)
          .testTag("inspector_progress_indicator"),
      )
    }

    AnimatedVisibility(visible = !uiState.errorMessage.isNullOrBlank()) {
      Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("inspector_error_banner"),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onErrorContainer,
          )
          Text(
            text = uiState.errorMessage.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.weight(1f),
          )
        }
      }
    }

    LazyColumn(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth()
        .testTag("inspector_element_list"),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        InspectorControlsCard(
          uiState = uiState,
          onInspectFull = { viewModel.inspectFullPage(forceRefresh = false) },
          onInspectInteractive = { viewModel.inspectInteractiveOnly(forceRefresh = false) },
          onForceRefresh = { viewModel.inspectFullPage(forceRefresh = true) },
          onToggleHidden = viewModel::toggleIncludeHidden,
          onToggleIframes = viewModel::toggleIncludeIframes,
          onToggleShadow = viewModel::toggleIncludeShadowDom,
          onSingleQueryChange = viewModel::onSingleQueryInputChanged,
          onSingleQueryModeChange = viewModel::onSingleQueryModeChanged,
          onSingleLookup = viewModel::inspectSingleElementByInput,
        )
      }

      if (uiState.hasActiveHighlight) {
        item {
          Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("inspector_active_highlight_bar"),
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Highlight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
              )
              Text(
                text = "Element highlight active",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
              )
              TextButton(onClick = onNavigateToBrowser) {
                Text(stringResource(R.string.inspector_view_in_browser))
              }
              TextButton(
                onClick = viewModel::clearHighlights,
                modifier = Modifier.testTag("inspector_banner_clear_highlight_button"),
              ) {
                Text(stringResource(R.string.inspector_clear_highlight))
              }
            }
          }
        }
      }

      if (!uiState.statusMessage.isNullOrBlank()) {
        item {
          Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("inspector_status_banner"),
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = uiState.statusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
              )
              TextButton(onClick = viewModel::dismissStatusMessage) {
                Text("Dismiss")
              }
            }
          }
        }
      }

      val result = uiState.lastResult
      if (result != null) {
        item {
          InspectorSummaryCard(
            result = result,
            dirtyControlCount = uiState.formDirtyState.dirtyControlCount,
          )
        }

        if (result.stats.isPartial) {
          item {
            Surface(
              shape = MaterialTheme.shapes.medium,
              color = MaterialTheme.colorScheme.tertiaryContainer,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("inspector_partial_banner"),
            ) {
              Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                Icon(
                  imageVector = Icons.Rounded.WarningAmber,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = stringResource(R.string.inspector_partial_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                  )
                  Text(
                    text = result.stats.partialReason
                      ?: "Element limit reached; narrow mode to Interactive Only or inspect a single selector.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                  )
                }
              }
            }
          }
        }

        if (result.warnings.isNotEmpty()) {
          item {
            Card(
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("inspector_warnings_card"),
            ) {
              Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                Text(
                  text = "Inspection Notes & Warnings (${result.warnings.size})",
                  style = MaterialTheme.typography.labelLarge,
                  color = MaterialTheme.colorScheme.primary,
                )
                result.warnings.take(6).forEach { warn ->
                  Text(
                    text = "• $warn",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
            }
          }
        }

        item {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
              value = uiState.searchQuery,
              onValueChange = viewModel::onSearchQueryChanged,
              placeholder = { Text(stringResource(R.string.inspector_search_placeholder)) },
              leadingIcon = { Icon(imageVector = Icons.Rounded.Search, contentDescription = null) },
              trailingIcon = {
                if (uiState.searchQuery.isNotEmpty()) {
                  IconButton(onClick = { viewModel.onSearchQueryChanged("") }) {
                    Icon(imageVector = Icons.Rounded.Clear, contentDescription = "Clear search")
                  }
                }
              },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("inspector_search_input"),
            )

            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              FilterChip(
                selected = uiState.selectedCategory == null,
                onClick = { viewModel.onCategorySelected(null) },
                label = { Text("${stringResource(R.string.inspector_category_all)} (${result.elements.size})") },
                modifier = Modifier.testTag("inspector_cat_all"),
              )
              quickFilterCategories.forEach { category ->
                val count = result.elements.count { it.category == category }
                if (count > 0 || uiState.selectedCategory == category) {
                  FilterChip(
                    selected = uiState.selectedCategory == category,
                    onClick = {
                      viewModel.onCategorySelected(
                        if (uiState.selectedCategory == category) null else category
                      )
                    },
                    label = { Text("${category.displayName} ($count)") },
                    modifier = Modifier.testTag("inspector_cat_${category.name.lowercase()}"),
                  )
                }
              }
            }
          }
        }

        if (uiState.filteredElements.isEmpty()) {
          item {
            Card(
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                text = "No inspected elements match your current search or category filter.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
              )
            }
          }
        } else {
          items(uiState.filteredElements, key = { it.nodeId }) { element ->
            InspectedElementRowCard(
              element = element,
              isSelected = uiState.selectedElement?.nodeId == element.nodeId,
              isHighlighted = uiState.highlightedElementId == element.nodeId,
              onClick = { viewModel.selectElement(element) },
            )
          }
        }
      } else {
        item {
          InspectorEmptyStateCard(onNavigateToBrowser = onNavigateToBrowser)
        }
      }
    }
  }
}

@Composable
private fun InspectorTopHeader(
  uiState: InspectorUiState,
  onRefreshFormState: () -> Unit,
) {
  Surface(
    color = MaterialTheme.colorScheme.surface,
    tonalElevation = 2.dp,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.inspector_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
          )
          val profileName = uiState.activeProfile?.profileName ?: "Default"
          val tabLabel = uiState.activeTab?.let { tab ->
            if (tab.isHomePage) "Start Page" else tab.url
          } ?: "No active tab"
          Text(
            text = "$profileName • $tabLabel",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }

        val isDirty = uiState.formDirtyState.isDirty
        Surface(
          onClick = onRefreshFormState,
          shape = RoundedCornerShape(10.dp),
          color = if (isDirty) {
            MaterialTheme.colorScheme.errorContainer
          } else {
            MaterialTheme.colorScheme.surfaceContainer
          },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("inspector_form_dirty_badge"),
        ) {
          Text(
            text = if (isDirty) {
              "${stringResource(R.string.inspector_forms_dirty_badge)} (${uiState.formDirtyState.dirtyControlCount})"
            } else {
              stringResource(R.string.inspector_forms_clean_badge)
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (isDirty) {
              MaterialTheme.colorScheme.onErrorContainer
            } else {
              MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
          )
        }
      }
    }
  }
  HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InspectorControlsCard(
  uiState: InspectorUiState,
  onInspectFull: () -> Unit,
  onInspectInteractive: () -> Unit,
  onForceRefresh: () -> Unit,
  onToggleHidden: () -> Unit,
  onToggleIframes: () -> Unit,
  onToggleShadow: () -> Unit,
  onSingleQueryChange: (String) -> Unit,
  onSingleQueryModeChange: (Boolean) -> Unit,
  onSingleLookup: () -> Unit,
) {
  val busy = uiState.status == InspectionExecutionStatus.INSPECTING
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.18f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Button(
          onClick = onInspectFull,
          enabled = !busy,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("inspector_inspect_full_button"),
        ) {
          Icon(imageVector = Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text(stringResource(R.string.inspector_inspect_full))
        }

        FilledTonalButton(
          onClick = onInspectInteractive,
          enabled = !busy,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("inspector_inspect_interactive_button"),
        ) {
          Icon(imageVector = Icons.Rounded.TouchApp, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text(stringResource(R.string.inspector_inspect_interactive))
        }

        OutlinedButton(
          onClick = onForceRefresh,
          enabled = !busy,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("inspector_force_refresh_button"),
        ) {
          Icon(imageVector = Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text(stringResource(R.string.inspector_force_refresh))
        }
      }

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        FilterChip(
          selected = uiState.includeHidden,
          onClick = onToggleHidden,
          label = { Text(stringResource(R.string.inspector_include_hidden)) },
          modifier = Modifier.testTag("inspector_toggle_hidden_chip"),
        )
        FilterChip(
          selected = uiState.includeIframes,
          onClick = onToggleIframes,
          label = { Text(stringResource(R.string.inspector_include_iframes)) },
          modifier = Modifier.testTag("inspector_toggle_iframes_chip"),
        )
        FilterChip(
          selected = uiState.includeShadowDom,
          onClick = onToggleShadow,
          label = { Text(stringResource(R.string.inspector_include_shadow)) },
          modifier = Modifier.testTag("inspector_toggle_shadow_chip"),
        )
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))

      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        FilterChip(
          selected = !uiState.singleQueryIsXPath,
          onClick = { onSingleQueryModeChange(false) },
          label = { Text("CSS") },
          modifier = Modifier.testTag("inspector_query_css_chip"),
        )
        FilterChip(
          selected = uiState.singleQueryIsXPath,
          onClick = { onSingleQueryModeChange(true) },
          label = { Text("XPath") },
          modifier = Modifier.testTag("inspector_query_xpath_chip"),
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OutlinedTextField(
          value = uiState.singleQueryInput,
          onValueChange = onSingleQueryChange,
          placeholder = {
            Text(
              text = stringResource(R.string.inspector_single_query_placeholder),
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          },
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("inspector_single_query_input"),
        )
        FilledTonalButton(
          onClick = onSingleLookup,
          enabled = !busy,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("inspector_single_query_button"),
        ) {
          Text(stringResource(R.string.inspector_single_lookup))
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InspectorSummaryCard(
  result: DomInspectionResult,
  dirtyControlCount: Int,
) {
  val page = result.pageState
  val stats = result.stats
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("inspector_summary_card"),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = page.title.ifBlank { "Untitled Document" },
          style = MaterialTheme.typography.titleMedium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        Surface(
          shape = RoundedCornerShape(6.dp),
          color = MaterialTheme.colorScheme.primaryContainer,
        ) {
          Text(
            text = "${page.readyState}${if (result.fromCache) " • cached" else ""}",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
          )
        }
      }

      Text(
        text = page.url,
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )

      Text(
        text = "Viewport ${page.viewportWidth.roundToInt()}×${page.viewportHeight.roundToInt()} • Doc ${page.documentWidth.roundToInt()}×${page.documentHeight.roundToInt()} • Scroll (${page.scrollX.roundToInt()}, ${page.scrollY.roundToInt()})",
        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        MetricBadge("Elements", "${stats.returnedElementCount}/${stats.totalScannedNodes}")
        MetricBadge("Interactive", stats.interactiveElementCount.toString())
        MetricBadge("Forms", if (dirtyControlCount > 0) "${stats.formsCount} ($dirtyControlCount dirty)" else stats.formsCount.toString())
        MetricBadge("Iframes", "${stats.accessibleIframeCount} ok / ${stats.crossOriginIframeCount} x-origin")
        MetricBadge("Shadow Hosts", stats.shadowDomHostCount.toString())
      }
    }
  }
}

@Composable
private fun MetricBadge(label: String, value: String) {
  Surface(
    shape = RoundedCornerShape(8.dp),
    color = MaterialTheme.colorScheme.surface,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
      horizontalArrangement = Arrangement.spacedBy(4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "$label:",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Text(
        text = value,
        style = MaterialTheme.typography.labelSmall.copy(
          fontFamily = JetBrainsMonoFontFamily,
          fontWeight = FontWeight.SemiBold,
        ),
        color = MaterialTheme.colorScheme.onSurface,
      )
    }
  }
}

@Composable
private fun InspectedElementRowCard(
  element: InspectedElement,
  isSelected: Boolean,
  isHighlighted: Boolean,
  onClick: () -> Unit,
) {
  val primarySelector = element.selectors.firstOrNull { it.isVerifiedUnique } ?: element.selectors.firstOrNull()
  Card(
    onClick = onClick,
    colors = CardDefaults.cardColors(
      containerColor = if (isSelected) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
      } else {
        MaterialTheme.colorScheme.surface
      }
    ),
    border = BorderStroke(
      width = if (isSelected || isHighlighted) 1.5.dp else 1.dp,
      color = when {
        isHighlighted -> MaterialTheme.colorScheme.tertiary
        isSelected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)
      },
    ),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("inspector_element_card_${element.nodeId}"),
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Surface(
          shape = RoundedCornerShape(6.dp),
          color = if (element.isInteractive) {
            MaterialTheme.colorScheme.primaryContainer
          } else {
            MaterialTheme.colorScheme.surfaceVariant
          },
        ) {
          Text(
            text = element.category.displayName,
            style = MaterialTheme.typography.labelSmall,
            color = if (element.isInteractive) {
              MaterialTheme.colorScheme.onPrimaryContainer
            } else {
              MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
          )
        }

        Text(
          text = "<${element.tagName}>",
          style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
          color = MaterialTheme.colorScheme.primary,
        )

        element.elementId?.let { id ->
          Text(
            text = "#$id",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.secondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
        }

        Spacer(modifier = Modifier.weight(1f))

        if (!element.isVisible) {
          Icon(
            imageVector = Icons.Rounded.VisibilityOff,
            contentDescription = "Hidden element",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
          )
        }
        if (element.isSensitiveField) {
          Icon(
            imageVector = Icons.Rounded.Lock,
            contentDescription = "Sensitive redacted field",
            tint = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.size(16.dp),
          )
        }
        if (element.isInShadowDom) {
          Icon(
            imageVector = Icons.Rounded.Layers,
            contentDescription = "Inside open Shadow DOM",
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(16.dp),
          )
        }
        if (isHighlighted) {
          Icon(
            imageVector = Icons.Rounded.Highlight,
            contentDescription = "Highlighted in browser",
            tint = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.size(16.dp),
          )
        }
      }

      Text(
        text = element.preferredDisplayName(),
        style = MaterialTheme.typography.titleSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )

      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        if (primarySelector?.isVerifiedUnique == true) {
          Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = "Verified unique selector",
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(14.dp),
          )
        }
        Text(
          text = primarySelector?.value ?: element.cssSelector,
          style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        if (element.frameId != "main") {
          Text(
            text = element.frameId,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.secondary,
          )
        }
      }
    }
  }
}

@Composable
private fun InspectorEmptyStateCard(
  onNavigateToBrowser: () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("inspector_empty_state"),
  ) {
    Column(
      modifier = Modifier.padding(20.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Text(
        text = stringResource(R.string.inspector_empty_title),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
      )
      Text(
        text = stringResource(R.string.inspector_empty_desc),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Spacer(modifier = Modifier.height(4.dp))
      OutlinedButton(
        onClick = onNavigateToBrowser,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("inspector_open_browser_button"),
      ) {
        Icon(imageVector = Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text(stringResource(R.string.inspector_open_browser))
      }
    }
  }
}
