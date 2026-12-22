package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AdsClick
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.rememberModalBottomSheetState
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.AvailableConditionVariableHint
import com.example.viewmodel.CopiedElementItem
import com.example.viewmodel.FlexibleStepSpec
import com.example.viewmodel.SlideDirection
import com.uab.browser.BrowserTabState
import com.uab.conditions.ConditionDefinition
import com.uab.conditions.ConditionExpressionParser
import com.uab.core.UrlNormalizer
import com.uab.inspector.SelectorType
import com.uab.profiles.BrowserProfile
import com.uab.recorder.BrowserNavigationActionType
import com.uab.recorder.DownloadConfirmDecision
import com.uab.recorder.JsDialogActionDecision
import com.uab.recorder.PermissionActionDecision
import com.uab.recorder.ProfileSwitchTargetMode
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecordingDraft
import com.uab.recorder.TabSwitchTargetMode
import com.uab.recorder.VaultUploadSelectionMode
import com.uab.storage.entities.BookmarkEntity
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun BrowserConnectedWorkspaceBar(
  activeProfileName: String,
  activePageUrl: String,
  isOnWebPage: Boolean,
  onPickElementFromBrowser: () -> Unit,
  onCreateNewFlow: (() -> Unit)? = null,
  onOpenBrowser: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val pageLabel = if (isOnWebPage && activePageUrl.isNotBlank()) {
    UrlNormalizer.extractHost(activePageUrl).ifBlank { activePageUrl }
  } else {
    stringResource(R.string.workspace_no_active_page)
  }

  Card(
    colors = CardDefaults.cardColors(
      containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)),
    modifier = modifier
      .fillMaxWidth()
      .testTag("workspace_browser_connection_bar"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.Language,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(18.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.workspace_connected_browser_title, activeProfileName),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = pageLabel,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        TextButton(
          onClick = onOpenBrowser,
          modifier = Modifier.testTag("workspace_go_browser_button"),
        ) {
          Text(stringResource(R.string.nav_browser))
        }
      }

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Button(
          onClick = onPickElementFromBrowser,
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("workspace_pick_from_browser_button"),
        ) {
          Icon(Icons.Rounded.AdsClick, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text(stringResource(R.string.workspace_pick_from_browser), maxLines = 1)
        }

        if (onCreateNewFlow != null) {
          FilledTonalButton(
            onClick = onCreateNewFlow,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("workspace_new_flow_button"),
          ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(stringResource(R.string.workspace_new_flow), maxLines = 1)
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CopiedElementClipboardCard(
  copiedElement: CopiedElementItem?,
  copiedHistory: List<CopiedElementItem>,
  onSelectCopiedHistoryItem: (String) -> Unit,
  onClearCopied: () -> Unit,
  onQuickAddClick: (CopiedElementItem) -> Unit,
  onQuickAddWait: (CopiedElementItem) -> Unit,
  onOpenBuilderForCopied: (CopiedElementItem, RecordedActionType) -> Unit,
  onPickFromBrowser: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Card(
    colors = CardDefaults.cardColors(
      containerColor = if (copiedElement != null) {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
      } else {
        MaterialTheme.colorScheme.surfaceContainerLow
      },
    ),
    border = BorderStroke(
      width = 1.dp,
      color = if (copiedElement != null) {
        MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)
      } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.18f)
      },
    ),
    modifier = modifier
      .fillMaxWidth()
      .testTag("workspace_element_clipboard_card"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.ContentPaste,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.secondary,
          modifier = Modifier.size(18.dp),
        )
        Text(
          text = stringResource(R.string.workspace_clipboard_title),
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.weight(1f),
        )
        if (copiedElement != null) {
          IconButton(
            onClick = onClearCopied,
            modifier = Modifier
              .size(32.dp)
              .testTag("workspace_clear_clipboard_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Close,
              contentDescription = stringResource(R.string.workspace_clear_clipboard_cd),
              modifier = Modifier.size(16.dp),
            )
          }
        }
      }

      if (copiedElement == null) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            text = stringResource(R.string.workspace_clipboard_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
          )
          OutlinedButton(
            onClick = onPickFromBrowser,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier.testTag("workspace_clipboard_pick_button"),
          ) {
            Text(stringResource(R.string.recorder_select_element), maxLines = 1)
          }
        }
      } else {
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = MaterialTheme.colorScheme.surface,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
          ) {
            Text(
              text = "${copiedElement.displayLabel} (${copiedElement.categoryLabel})",
              style = MaterialTheme.typography.labelLarge,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.testTag("workspace_copied_element_label"),
            )
            Text(
              text = copiedElement.selectorPreview,
              style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
              color = MaterialTheme.colorScheme.primary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        // One-tap Insert Copied Element actions
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          AssistChip(
            onClick = { onQuickAddClick(copiedElement) },
            label = { Text("+ Click") },
            leadingIcon = { Icon(Icons.Rounded.TouchApp, contentDescription = null, modifier = Modifier.size(15.dp)) },
            modifier = Modifier.testTag("workspace_paste_click_button"),
          )
          AssistChip(
            onClick = { onOpenBuilderForCopied(copiedElement, RecordedActionType.INPUT) },
            label = { Text("+ Type") },
            leadingIcon = { Icon(Icons.Rounded.Keyboard, contentDescription = null, modifier = Modifier.size(15.dp)) },
            modifier = Modifier.testTag("workspace_paste_type_button"),
          )
          AssistChip(
            onClick = { onOpenBuilderForCopied(copiedElement, RecordedActionType.SCROLL) },
            label = { Text("+ Slide / Scroll") },
            leadingIcon = { Icon(Icons.Rounded.SwapVert, contentDescription = null, modifier = Modifier.size(15.dp)) },
            modifier = Modifier.testTag("workspace_paste_slide_button"),
          )
          AssistChip(
            onClick = { onQuickAddWait(copiedElement) },
            label = { Text("+ Wait") },
            leadingIcon = { Icon(Icons.Rounded.HourglassTop, contentDescription = null, modifier = Modifier.size(15.dp)) },
            modifier = Modifier.testTag("workspace_paste_wait_button"),
          )
          AssistChip(
            onClick = { onOpenBuilderForCopied(copiedElement, RecordedActionType.SELECT_OPTION) },
            label = { Text("+ More") },
            leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(15.dp)) },
            modifier = Modifier.testTag("workspace_paste_more_button"),
          )
        }

        if (copiedHistory.size > 1) {
          Text(
            text = stringResource(R.string.workspace_recent_copied_label),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            copiedHistory.take(5).forEachIndexed { idx, item ->
              FilterChip(
                selected = item.id == copiedElement.id,
                onClick = { onSelectCopiedHistoryItem(item.id) },
                label = {
                  Text(
                    text = item.displayLabel.take(20),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                },
                modifier = Modifier.testTag("workspace_copied_history_chip_$idx"),
              )
            }
          }
        }
      }
    }
  }
}

@Composable
fun StartWebsiteAddressCard(
  startUrl: String,
  activePageUrl: String,
  isOnWebPage: Boolean,
  onSaveStartUrl: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  var urlInput by remember(startUrl) { mutableStateOf(startUrl) }
  val isDirty = urlInput.trim() != startUrl.trim()

  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    border = BorderStroke(
      width = 1.dp,
      color = if (startUrl.isBlank()) {
        MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
      } else {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)
      },
    ),
    modifier = modifier
      .fillMaxWidth()
      .testTag("editor_start_url_card"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.Language,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(18.dp),
        )
        Text(
          text = stringResource(R.string.start_url_card_title),
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
        )
      }
      Text(
        text = if (startUrl.isBlank()) {
          stringResource(R.string.start_url_not_set_hint)
        } else {
          stringResource(R.string.start_url_card_desc)
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (startUrl.isBlank()) {
          MaterialTheme.colorScheme.error
        } else {
          MaterialTheme.colorScheme.onSurfaceVariant
        },
      )
      OutlinedTextField(
        value = urlInput,
        onValueChange = { urlInput = it },
        label = { Text(stringResource(R.string.start_url_field_label)) },
        placeholder = { Text(stringResource(R.string.start_url_field_placeholder)) },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("editor_start_url_input"),
      )
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (isOnWebPage && activePageUrl.isNotBlank() && activePageUrl != UrlNormalizer.INTERNAL_HOME_URL) {
          OutlinedButton(
            onClick = {
              urlInput = activePageUrl
              onSaveStartUrl(activePageUrl)
            },
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("editor_use_current_page_url_button"),
          ) {
            Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.start_url_use_current_page))
          }
        }
        Spacer(modifier = Modifier.weight(1f))
        Button(
          onClick = { onSaveStartUrl(urlInput) },
          enabled = isDirty,
          contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("editor_save_start_url_button"),
        ) {
          Text(stringResource(R.string.start_url_save_action))
        }
      }
    }
  }
}

@Composable
fun NewAutomationFlowDialog(
  suggestedName: String,
  suggestedStartUrl: String = "",
  onDismiss: () -> Unit,
  onCreate: (name: String, description: String, startUrl: String) -> Unit,
) {
  var nameInput by remember(suggestedName) { mutableStateOf(suggestedName) }
  var startUrlInput by remember(suggestedStartUrl) { mutableStateOf(suggestedStartUrl) }
  var descInput by remember { mutableStateOf("") }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.workspace_new_flow_dialog_title)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
          text = stringResource(R.string.workspace_new_flow_dialog_desc),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
          value = nameInput,
          onValueChange = { nameInput = it },
          label = { Text(stringResource(R.string.workspace_flow_name_label)) },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("new_flow_name_input"),
        )
        OutlinedTextField(
          value = startUrlInput,
          onValueChange = { startUrlInput = it },
          label = { Text(stringResource(R.string.start_url_field_label)) },
          placeholder = { Text(stringResource(R.string.start_url_field_placeholder)) },
          supportingText = { Text(stringResource(R.string.start_url_card_desc)) },
          singleLine = true,
          textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("new_flow_start_url_input"),
        )
        OutlinedTextField(
          value = descInput,
          onValueChange = { descInput = it },
          label = { Text(stringResource(R.string.profiles_desc_label)) },
          maxLines = 3,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("new_flow_desc_input"),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = {
          onCreate(nameInput, descInput, startUrlInput)
          onDismiss()
        },
        modifier = Modifier.testTag("new_flow_create_confirm_button"),
      ) {
        Text(stringResource(R.string.profiles_create))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(R.string.profiles_cancel))
      }
    },
  )
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun FlexibleStepBuilderDialog(
  initialActionType: RecordedActionType,
  initialCopiedElement: CopiedElementItem?,
  copiedElement: CopiedElementItem?,
  copiedHistory: List<CopiedElementItem>,
  availableJobs: List<RecordingDraft> = emptyList(),
  availableProfiles: List<BrowserProfile> = emptyList(),
  availableTabs: List<BrowserTabState> = emptyList(),
  availableBookmarks: List<BookmarkEntity> = emptyList(),
  availableConditionVariables: List<AvailableConditionVariableHint> = emptyList(),
  existingLabels: List<String> = emptyList(),
  insertAtIndex: Int? = null,
  dialogTitleOverride: String? = null,
  onPickFromBrowser: () -> Unit,
  onDismiss: () -> Unit,
  onConfirmAddStep: (FlexibleStepSpec) -> Unit,
) {
  val startingElement = initialCopiedElement ?: copiedElement
  var selectedAction by remember(initialActionType) { mutableStateOf(initialActionType) }
  var attachedTarget by remember(startingElement?.id) { mutableStateOf(startingElement?.target) }
  var selectorInput by remember(startingElement?.id) {
    mutableStateOf(startingElement?.selectorPreview.orEmpty())
  }
  var smartObjectHint by remember(startingElement?.id) {
    mutableStateOf(startingElement?.displayLabel.orEmpty())
  }
  var selectorType by remember { mutableStateOf(SelectorType.CSS) }
  var inputText by remember { mutableStateOf("") }
  var slideDirection by remember { mutableStateOf(if (startingElement != null) SlideDirection.TO_ELEMENT else SlideDirection.DOWN) }
  var scrollDistancePx by remember { mutableFloatStateOf(520f) }
  var waitTimeoutMillis by remember { mutableLongStateOf(5_000L) }
  var selectOptionLabel by remember { mutableStateOf("") }
  var checkboxChecked by remember { mutableStateOf(true) }
  var keyName by remember { mutableStateOf("Enter") }
  var keyModifiers by remember { mutableStateOf<List<String>>(emptyList()) }
  var keyRepeatCount by remember { mutableStateOf(1) }
  var labelName by remember { mutableStateOf("") }
  var targetLabelName by remember(existingLabels) { mutableStateOf(existingLabels.firstOrNull().orEmpty()) }
  var loopCountInput by remember { mutableStateOf("3") }
  var loopIndexVariable by remember { mutableStateOf("loop_i") }
  var selectedJobId by remember(availableJobs) { mutableStateOf(availableJobs.firstOrNull()?.id.orEmpty()) }
  var jobRepeatCount by remember { mutableStateOf(1) }
  var delayMillis by remember { mutableLongStateOf(2_000L) }
  var customDelayText by remember { mutableStateOf("2000") }
  var navigateUrl by remember { mutableStateOf("") }
  var variableName by remember { mutableStateOf("") }
  var variableValue by remember { mutableStateOf("") }
  var commentText by remember { mutableStateOf("") }
  var profileSwitchMode by remember { mutableStateOf(ProfileSwitchTargetMode.NEXT_PROFILE) }
  var selectedTargetProfileId by remember(availableProfiles) {
    mutableStateOf(availableProfiles.firstOrNull { !it.isActive }?.id ?: availableProfiles.firstOrNull()?.id.orEmpty())
  }
  var targetProfileNumberInput by remember(availableProfiles) {
    mutableStateOf((availableProfiles.firstOrNull { !it.isActive }?.profileNumber ?: 2).toString())
  }
  var switchProfileWrapAround by remember { mutableStateOf(true) }
  var switchConditionEnabled by remember { mutableStateOf(false) }
  var switchConditionDef by remember { mutableStateOf<ConditionDefinition?>(null) }
  var showSwitchConditionSheet by remember { mutableStateOf(false) }
  var switchPostNavigateUrl by remember { mutableStateOf("") }
  var tabSwitchMode by remember { mutableStateOf(TabSwitchTargetMode.SPECIFIC_NUMBER) }
  var targetTabNumberInput by remember(availableTabs) {
    mutableStateOf((if (availableTabs.size >= 2) 2 else 1).toString())
  }
  var switchTabWrapAround by remember { mutableStateOf(true) }
  var selectedBookmarkId by remember(availableBookmarks) {
    mutableStateOf(availableBookmarks.firstOrNull()?.id.orEmpty())
  }
  var targetBookmarkNumberInput by remember(availableBookmarks) {
    mutableStateOf("1")
  }
  var openBookmarkInNewTab by remember { mutableStateOf(false) }
  var downloadDecision by remember { mutableStateOf(DownloadConfirmDecision.APPROVE) }
  var downloadFilenamePattern by remember { mutableStateOf("") }
  var downloadAckDanger by remember { mutableStateOf(false) }
  var dialogType by remember { mutableStateOf("CONFIRM") }
  var dialogDecision by remember { mutableStateOf(JsDialogActionDecision.CONFIRM) }
  var dialogPromptText by remember { mutableStateOf("") }
  var dialogMessageContains by remember { mutableStateOf("") }
  var permissionDecision by remember { mutableStateOf(PermissionActionDecision.ALLOW) }
  var permissionTypesInput by remember { mutableStateOf("") }
  var uploadVaultId by remember { mutableStateOf("") }
  var uploadVaultName by remember { mutableStateOf("") }
  var uploadSelectionMode by remember { mutableStateOf(VaultUploadSelectionMode.LATEST) }
  var uploadFilePattern by remember { mutableStateOf("") }
  var uploadMaxFilesInput by remember { mutableStateOf("1") }
  val contextForVaults = LocalContext.current
  val availableVaultsFlow = remember(contextForVaults) {
    (contextForVaults.applicationContext as? com.example.UabApplication)
      ?.appContainer
      ?.mediaVaultCoordinator
      ?.observeAllVaults()
      ?: kotlinx.coroutines.flow.flowOf(emptyList())
  }
  val availableVaults by availableVaultsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
  var browserActionType by remember { mutableStateOf(BrowserNavigationActionType.BACK) }
  var userAgentMode by remember { mutableStateOf("DESKTOP") }
  var customDescription by remember { mutableStateOf("") }

  val webActions = listOf(
    RecordedActionType.CLICK to "Click",
    RecordedActionType.INPUT to "Type Text",
    RecordedActionType.KEY_PRESS to stringResource(R.string.workspace_action_press_key),
    RecordedActionType.SCROLL to "Slide / Scroll",
    RecordedActionType.WAIT_FOR_ELEMENT to "Wait Element",
    RecordedActionType.SELECT_OPTION to "Select",
    RecordedActionType.CHECKBOX_CHANGE to "Checkbox",
    RecordedActionType.FORM_SUBMIT to "Submit",
    RecordedActionType.NAVIGATE_URL to stringResource(R.string.workspace_action_open_url),
  )

  val flowAndJobActions = listOf(
    RecordedActionType.SWITCH_TAB to stringResource(R.string.workspace_action_switch_tab),
    RecordedActionType.OPEN_BOOKMARK to stringResource(R.string.workspace_action_open_bookmark),
    RecordedActionType.SWITCH_PROFILE to stringResource(R.string.workspace_action_switch_profile),
    RecordedActionType.DOWNLOAD_CONFIRM to stringResource(R.string.workspace_action_download_confirm),
    RecordedActionType.DIALOG_RESPONSE to stringResource(R.string.workspace_action_dialog_response),
    RecordedActionType.PERMISSION_RESPONSE to stringResource(R.string.workspace_action_permission_response),
    RecordedActionType.UPLOAD_FROM_VAULT to "Upload Vault",
    RecordedActionType.BROWSER_ACTION to stringResource(R.string.workspace_action_browser_action),
    RecordedActionType.DO_JOB to stringResource(R.string.workspace_action_do_job),
    RecordedActionType.LOOP_START to stringResource(R.string.workspace_action_loop),
    RecordedActionType.LABEL to stringResource(R.string.workspace_action_label),
    RecordedActionType.GOTO_LABEL to stringResource(R.string.workspace_action_goto_label),
    RecordedActionType.WAIT_DELAY to stringResource(R.string.workspace_action_wait_delay),
    RecordedActionType.SET_VARIABLE to stringResource(R.string.workspace_action_set_variable),
    RecordedActionType.COMMENT to stringResource(R.string.workspace_action_note),
  )

  val needsDomTarget = !selectedAction.isFlowControlOrUtility()

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(dialogTitleOverride ?: stringResource(R.string.workspace_step_builder_title))
    },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = stringResource(R.string.workspace_category_web_actions),
          style = MaterialTheme.typography.labelLarge,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          webActions.forEach { (type, label) ->
            FilterChip(
              selected = selectedAction == type,
              onClick = { selectedAction = type },
              label = { Text(label, style = MaterialTheme.typography.labelMedium) },
              modifier = Modifier.testTag("step_builder_type_${type.name.lowercase()}"),
            )
          }
        }

        Text(
          text = stringResource(R.string.workspace_category_flow_jobs),
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.primary,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          flowAndJobActions.forEach { (type, label) ->
            FilterChip(
              selected = selectedAction == type,
              onClick = { selectedAction = type },
              label = { Text(label, style = MaterialTheme.typography.labelMedium) },
              modifier = Modifier.testTag("step_builder_type_${type.name.lowercase()}"),
            )
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))

        if (needsDomTarget) {
          Text(
            text = stringResource(R.string.workspace_step_target_label),
            style = MaterialTheme.typography.labelLarge,
          )

          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            if (copiedElement != null) {
              FilledTonalButton(
                onClick = {
                  attachedTarget = copiedElement.target
                  selectorInput = copiedElement.selectorPreview
                  smartObjectHint = copiedElement.displayLabel
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.testTag("step_builder_paste_copied_button"),
              ) {
                Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Paste: ${copiedElement.displayLabel.take(18)}", maxLines = 1)
              }
            }
            OutlinedButton(
              onClick = {
                onDismiss()
                onPickFromBrowser()
              },
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
              modifier = Modifier.testTag("step_builder_pick_browser_button"),
            ) {
              Icon(Icons.Rounded.AdsClick, contentDescription = null, modifier = Modifier.size(15.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text(stringResource(R.string.workspace_pick_from_browser), maxLines = 1)
            }
          }

          if (copiedHistory.size > 1) {
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              copiedHistory.take(4).forEachIndexed { idx, item ->
                AssistChip(
                  onClick = {
                    attachedTarget = item.target
                    selectorInput = item.selectorPreview
                    smartObjectHint = item.displayLabel
                  },
                  label = { Text(item.displayLabel.take(18), style = MaterialTheme.typography.labelSmall) },
                  leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(13.dp)) },
                  modifier = Modifier.testTag("step_builder_history_chip_$idx"),
                )
              }
            }
          }

          OutlinedTextField(
            value = selectorInput,
            onValueChange = {
              selectorInput = it
              if (attachedTarget != null && it != attachedTarget?.primarySelector?.value) {
                attachedTarget = null
              }
            },
            label = {
              Text(
                when (selectedAction) {
                  RecordedActionType.SCROLL -> "Target Selector (optional for page scroll)"
                  RecordedActionType.KEY_PRESS -> stringResource(R.string.workspace_key_press_selector_hint)
                  else -> "Target CSS or XPath Selector"
                }
              )
            },
            placeholder = { Text("#submit-button or //button[text()='Next']") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("step_builder_selector_input"),
          )

          OutlinedTextField(
            value = smartObjectHint,
            onValueChange = { smartObjectHint = it },
            label = { Text(stringResource(R.string.smart_object_label_field)) },
            placeholder = { Text(stringResource(R.string.smart_object_label_placeholder)) },
            supportingText = { Text(stringResource(R.string.smart_object_label_helper)) },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("step_builder_smart_label_input"),
          )

          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
              selected = selectorType == SelectorType.CSS,
              onClick = { selectorType = SelectorType.CSS },
              label = { Text("CSS") },
            )
            FilterChip(
              selected = selectorType == SelectorType.XPATH,
              onClick = { selectorType = SelectorType.XPATH },
              label = { Text("XPath") },
            )
          }
        }

        when (selectedAction) {
          RecordedActionType.INPUT -> {
            OutlinedTextField(
              value = inputText,
              onValueChange = { inputText = it },
              label = { Text(stringResource(R.string.workspace_input_text_label)) },
              placeholder = { Text(stringResource(R.string.workspace_input_text_hint)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_input_text"),
            )
          }
          RecordedActionType.SCROLL -> {
            Text(
              text = stringResource(R.string.workspace_slide_direction_label),
              style = MaterialTheme.typography.labelMedium,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              SlideDirection.entries.forEach { dir ->
                FilterChip(
                  selected = slideDirection == dir,
                  onClick = { slideDirection = dir },
                  label = { Text(dir.displayName, style = MaterialTheme.typography.labelSmall) },
                  modifier = Modifier.testTag("step_builder_slide_${dir.name.lowercase()}"),
                )
              }
            }
            if (slideDirection != SlideDirection.TO_ELEMENT) {
              FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(280f to "Short (280px)", 520f to "Medium (520px)", 900f to "Long (900px)").forEach { (dist, label) ->
                  FilterChip(
                    selected = scrollDistancePx == dist,
                    onClick = { scrollDistancePx = dist },
                    label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                  )
                }
              }
            }
          }
          RecordedActionType.WAIT_FOR_ELEMENT -> {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              listOf(3_000L to "3s", 5_000L to "5s", 10_000L to "10s", 20_000L to "20s", 30_000L to "30s").forEach { (ms, label) ->
                FilterChip(
                  selected = waitTimeoutMillis == ms,
                  onClick = { waitTimeoutMillis = ms },
                  label = { Text("Timeout $label", style = MaterialTheme.typography.labelSmall) },
                )
              }
            }
          }
          RecordedActionType.SELECT_OPTION -> {
            OutlinedTextField(
              value = selectOptionLabel,
              onValueChange = { selectOptionLabel = it },
              label = { Text(stringResource(R.string.workspace_select_option_label)) },
              placeholder = { Text(stringResource(R.string.workspace_select_option_hint)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_select_option"),
            )
          }
          RecordedActionType.CHECKBOX_CHANGE -> {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              FilterChip(
                selected = checkboxChecked,
                onClick = { checkboxChecked = true },
                leadingIcon = { Icon(Icons.Rounded.CheckBox, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text("Check (ON)") },
              )
              FilterChip(
                selected = !checkboxChecked,
                onClick = { checkboxChecked = false },
                label = { Text("Uncheck (OFF)") },
              )
            }
          }
          RecordedActionType.KEY_PRESS -> {
            val commonKeys = listOf(
              "Enter" to "Enter",
              "Backspace" to "Backspace",
              "Delete" to "Del",
              "Tab" to "Tab",
              "Escape" to "Esc",
              " " to "Space",
              "ArrowUp" to "↑",
              "ArrowDown" to "↓",
              "ArrowLeft" to "←",
              "ArrowRight" to "→",
            )
            Text(
              text = stringResource(R.string.workspace_key_press_label),
              style = MaterialTheme.typography.labelMedium,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              commonKeys.forEach { (value, label) ->
                FilterChip(
                  selected = keyName == value,
                  onClick = { keyName = value },
                  label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                  modifier = Modifier.testTag("step_builder_key_${label.lowercase()}"),
                )
              }
            }
            OutlinedTextField(
              value = if (keyName == " ") "Space" else keyName,
              onValueChange = { raw -> keyName = if (raw.equals("Space", ignoreCase = true)) " " else raw },
              label = { Text(stringResource(R.string.workspace_key_press_custom_label)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_custom_key_input"),
            )
            Text(
              text = stringResource(R.string.workspace_key_press_modifiers_label),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              listOf("Ctrl", "Shift", "Alt").forEach { mod ->
                val selected = mod in keyModifiers
                FilterChip(
                  selected = selected,
                  onClick = {
                    keyModifiers = if (selected) keyModifiers - mod else keyModifiers + mod
                  },
                  label = { Text(mod, style = MaterialTheme.typography.labelSmall) },
                  modifier = Modifier.testTag("step_builder_mod_${mod.lowercase()}"),
                )
              }
            }
            Text(
              text = stringResource(R.string.workspace_key_press_repeat_label),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              listOf(1, 2, 3, 5, 10).forEach { count ->
                FilterChip(
                  selected = keyRepeatCount == count,
                  onClick = { keyRepeatCount = count },
                  label = { Text("${count}×", style = MaterialTheme.typography.labelSmall) },
                  modifier = Modifier.testTag("step_builder_repeat_$count"),
                )
              }
            }
          }
          RecordedActionType.DO_JOB -> {
            Text(
              text = stringResource(R.string.workspace_do_job_picker_label),
              style = MaterialTheme.typography.labelLarge,
            )
            if (availableJobs.isEmpty()) {
              Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
              ) {
                Text(
                  text = stringResource(R.string.workspace_do_job_empty),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.padding(10.dp),
                )
              }
            } else {
              Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                availableJobs.forEach { job ->
                  val isSelected = selectedJobId == job.id
                  Card(
                    onClick = { selectedJobId = job.id },
                    colors = CardDefaults.cardColors(
                      containerColor = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer
                      } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                      },
                    ),
                    border = BorderStroke(
                      width = if (isSelected) 1.5.dp else 1.dp,
                      color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.22f),
                    ),
                    modifier = Modifier
                      .fillMaxWidth()
                      .testTag("step_builder_job_option_${job.id}"),
                  ) {
                    Column(
                      modifier = Modifier.padding(10.dp),
                      verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                      Text(
                        text = job.name,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                      Text(
                        text = "${job.actions.size} step(s) • ${UrlNormalizer.extractHost(job.startUrl)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                    }
                  }
                }
              }
              Text(
                text = stringResource(R.string.workspace_do_job_repeat_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(1, 2, 3, 5, 10).forEach { count ->
                  FilterChip(
                    selected = jobRepeatCount == count,
                    onClick = { jobRepeatCount = count },
                    label = { Text("${count}×", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("step_builder_job_repeat_$count"),
                  )
                }
              }
            }
          }
          RecordedActionType.LOOP_START -> {
            Text(
              text = stringResource(R.string.workspace_loop_count_label),
              style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              listOf(2, 3, 5, 10, 20).forEach { count ->
                FilterChip(
                  selected = loopCountInput.toIntOrNull() == count,
                  onClick = { loopCountInput = count.toString() },
                  label = { Text("${count}×", style = MaterialTheme.typography.labelSmall) },
                  modifier = Modifier.testTag("step_builder_loop_preset_$count"),
                )
              }
            }
            OutlinedTextField(
              value = loopCountInput,
              onValueChange = { loopCountInput = it.filter(Char::isDigit).take(7) },
              label = { Text(stringResource(R.string.workspace_loop_count_label)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_loop_count_input"),
            )
            OutlinedTextField(
              value = loopIndexVariable,
              onValueChange = { loopIndexVariable = it },
              label = { Text(stringResource(R.string.workspace_loop_index_var_label)) },
              supportingText = { Text(stringResource(R.string.workspace_loop_index_var_helper)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_loop_var_input"),
            )
          }
          RecordedActionType.LABEL -> {
            OutlinedTextField(
              value = labelName,
              onValueChange = { labelName = it },
              label = { Text(stringResource(R.string.workspace_label_name_field)) },
              placeholder = { Text(stringResource(R.string.workspace_label_name_placeholder)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_label_name_input"),
            )
          }
          RecordedActionType.GOTO_LABEL -> {
            if (existingLabels.isNotEmpty()) {
              Text(
                text = stringResource(R.string.workspace_goto_existing_labels),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                existingLabels.forEach { existing ->
                  FilterChip(
                    selected = targetLabelName.equals(existing, ignoreCase = true),
                    onClick = { targetLabelName = existing },
                    label = { Text("@$existing", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("step_builder_goto_label_chip_$existing"),
                  )
                }
              }
            }
            OutlinedTextField(
              value = targetLabelName,
              onValueChange = { targetLabelName = it },
              label = { Text(stringResource(R.string.workspace_goto_label_field)) },
              placeholder = { Text(stringResource(R.string.workspace_label_name_placeholder)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_goto_label_input"),
            )
          }
          RecordedActionType.WAIT_DELAY -> {
            Text(
              text = stringResource(R.string.workspace_delay_duration_label),
              style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              listOf(
                500L to "500ms",
                1_000L to "1s",
                2_000L to "2s",
                3_000L to "3s",
                5_000L to "5s",
                10_000L to "10s",
                30_000L to "30s",
              ).forEach { (ms, label) ->
                FilterChip(
                  selected = delayMillis == ms,
                  onClick = {
                    delayMillis = ms
                    customDelayText = ms.toString()
                  },
                  label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                  modifier = Modifier.testTag("step_builder_delay_${label}"),
                )
              }
            }
            OutlinedTextField(
              value = customDelayText,
              onValueChange = { raw ->
                val digits = raw.filter(Char::isDigit).take(5)
                customDelayText = digits
                digits.toLongOrNull()?.let { delayMillis = it }
              },
              label = { Text(stringResource(R.string.workspace_delay_custom_ms_label)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_delay_custom_input"),
            )
          }
          RecordedActionType.NAVIGATE_URL -> {
            OutlinedTextField(
              value = navigateUrl,
              onValueChange = { navigateUrl = it },
              label = { Text(stringResource(R.string.workspace_open_url_label)) },
              placeholder = { Text(stringResource(R.string.workspace_open_url_placeholder)) },
              singleLine = true,
              textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_navigate_url_input"),
            )
          }
          RecordedActionType.SET_VARIABLE -> {
            OutlinedTextField(
              value = variableName,
              onValueChange = { variableName = it },
              label = { Text(stringResource(R.string.workspace_var_name_label)) },
              placeholder = { Text(stringResource(R.string.workspace_var_name_placeholder)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_var_name_input"),
            )
            OutlinedTextField(
              value = variableValue,
              onValueChange = { variableValue = it },
              label = { Text(stringResource(R.string.workspace_var_value_label)) },
              placeholder = { Text(stringResource(R.string.workspace_var_value_placeholder)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_var_value_input"),
            )
          }
          RecordedActionType.COMMENT -> {
            OutlinedTextField(
              value = commentText,
              onValueChange = { commentText = it },
              label = { Text(stringResource(R.string.workspace_note_text_label)) },
              placeholder = { Text(stringResource(R.string.workspace_note_text_placeholder)) },
              maxLines = 3,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_note_input"),
            )
          }
          RecordedActionType.SWITCH_PROFILE -> {
            Text(
              text = stringResource(R.string.switch_profile_mode_label),
              style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              FilterChip(
                selected = profileSwitchMode == ProfileSwitchTargetMode.NEXT_PROFILE,
                onClick = { profileSwitchMode = ProfileSwitchTargetMode.NEXT_PROFILE },
                label = { Text(stringResource(R.string.switch_profile_mode_next), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("step_builder_switch_mode_next"),
              )
              FilterChip(
                selected = profileSwitchMode == ProfileSwitchTargetMode.SPECIFIC_NUMBER,
                onClick = { profileSwitchMode = ProfileSwitchTargetMode.SPECIFIC_NUMBER },
                label = { Text(stringResource(R.string.switch_profile_mode_specific), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("step_builder_switch_mode_specific"),
              )
              FilterChip(
                selected = profileSwitchMode == ProfileSwitchTargetMode.PREVIOUS_PROFILE,
                onClick = { profileSwitchMode = ProfileSwitchTargetMode.PREVIOUS_PROFILE },
                label = { Text(stringResource(R.string.switch_profile_mode_previous), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("step_builder_switch_mode_previous"),
              )
            }

            if (profileSwitchMode == ProfileSwitchTargetMode.SPECIFIC_NUMBER) {
              if (availableProfiles.isNotEmpty()) {
                Text(
                  text = stringResource(R.string.switch_profile_pick_label),
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  availableProfiles.forEach { profile ->
                    val isSelected = selectedTargetProfileId == profile.id &&
                      targetProfileNumberInput.trim() == profile.profileNumber.toString()
                    FilterChip(
                      selected = isSelected,
                      onClick = {
                        selectedTargetProfileId = profile.id
                        targetProfileNumberInput = profile.profileNumber.toString()
                      },
                      label = {
                        Text(
                          text = "#${profile.profileNumber} ${profile.profileName}",
                          style = MaterialTheme.typography.labelSmall,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                        )
                      },
                      modifier = Modifier.testTag("step_builder_profile_chip_${profile.profileNumber}"),
                    )
                  }
                }
              }
              OutlinedTextField(
                value = targetProfileNumberInput,
                onValueChange = { raw ->
                  targetProfileNumberInput = raw
                  val num = raw.trim().removePrefix("#").toIntOrNull()
                  selectedTargetProfileId = if (num != null) {
                    availableProfiles.firstOrNull { it.profileNumber == num }?.id.orEmpty()
                  } else ""
                },
                label = { Text(stringResource(R.string.switch_profile_number_input_label)) },
                placeholder = { Text(stringResource(R.string.switch_profile_number_input_placeholder)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("step_builder_profile_number_input"),
              )
            } else {
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                      text = stringResource(R.string.switch_profile_rotate_label),
                      style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                      text = stringResource(R.string.switch_profile_rotate_helper),
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                  Switch(
                    checked = switchProfileWrapAround,
                    onCheckedChange = { switchProfileWrapAround = it },
                    modifier = Modifier.testTag("step_builder_profile_rotate_switch"),
                  )
                }
              }
            }

            // Optional Conditional Switch Trigger
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = if (switchConditionEnabled) {
                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.35f)
              } else {
                MaterialTheme.colorScheme.surfaceContainerLow
              },
              border = BorderStroke(
                width = 1.dp,
                color = if (switchConditionEnabled) {
                  MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f)
                } else {
                  MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)
                },
              ),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                      text = stringResource(R.string.switch_profile_condition_title),
                      style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                      text = stringResource(R.string.switch_profile_condition_helper),
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                  Switch(
                    checked = switchConditionEnabled,
                    onCheckedChange = { checked ->
                      switchConditionEnabled = checked
                      if (checked && switchConditionDef == null) {
                        showSwitchConditionSheet = true
                      }
                    },
                    modifier = Modifier.testTag("step_builder_switch_condition_toggle"),
                  )
                }

                if (switchConditionEnabled) {
                  switchConditionDef?.let { def ->
                    val summary = remember(def) { ConditionExpressionParser.formatSummary(def.root) }
                    Text(
                      text = "IF $summary",
                      style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Medium,
                      ),
                      color = MaterialTheme.colorScheme.tertiary,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                      modifier = Modifier.testTag("step_builder_switch_condition_summary"),
                    )
                  }
                  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                      onClick = { showSwitchConditionSheet = true },
                      contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                      modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("step_builder_switch_configure_condition_button"),
                    ) {
                      Icon(Icons.Rounded.AccountTree, contentDescription = null, modifier = Modifier.size(16.dp))
                      Spacer(modifier = Modifier.width(6.dp))
                      Text(
                        text = stringResource(
                          if (switchConditionDef == null) {
                            R.string.switch_profile_configure_condition
                          } else {
                            R.string.switch_profile_edit_condition
                          }
                        ),
                      )
                    }
                    if (switchConditionDef != null) {
                      TextButton(
                        onClick = {
                          switchConditionDef = null
                          switchConditionEnabled = false
                        },
                        modifier = Modifier.testTag("step_builder_switch_clear_condition_button"),
                      ) {
                        Text(stringResource(R.string.switch_profile_clear_condition))
                      }
                    }
                  }
                }
              }
            }

            OutlinedTextField(
              value = switchPostNavigateUrl,
              onValueChange = { switchPostNavigateUrl = it },
              label = { Text(stringResource(R.string.switch_profile_optional_url_label)) },
              placeholder = { Text(stringResource(R.string.switch_profile_optional_url_placeholder)) },
              singleLine = true,
              textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_switch_post_url_input"),
            )
          }
          RecordedActionType.SWITCH_TAB -> {
            Text(
              text = stringResource(R.string.switch_tab_mode_label),
              style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              FilterChip(
                selected = tabSwitchMode == TabSwitchTargetMode.SPECIFIC_NUMBER,
                onClick = { tabSwitchMode = TabSwitchTargetMode.SPECIFIC_NUMBER },
                label = { Text(stringResource(R.string.switch_tab_mode_specific), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("step_builder_tab_mode_specific"),
              )
              FilterChip(
                selected = tabSwitchMode == TabSwitchTargetMode.NEXT_TAB,
                onClick = { tabSwitchMode = TabSwitchTargetMode.NEXT_TAB },
                label = { Text(stringResource(R.string.switch_tab_mode_next), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("step_builder_tab_mode_next"),
              )
              FilterChip(
                selected = tabSwitchMode == TabSwitchTargetMode.PREVIOUS_TAB,
                onClick = { tabSwitchMode = TabSwitchTargetMode.PREVIOUS_TAB },
                label = { Text(stringResource(R.string.switch_tab_mode_previous), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("step_builder_tab_mode_previous"),
              )
              FilterChip(
                selected = tabSwitchMode == TabSwitchTargetMode.NEW_TAB,
                onClick = { tabSwitchMode = TabSwitchTargetMode.NEW_TAB },
                label = { Text(stringResource(R.string.switch_tab_mode_new), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("step_builder_tab_mode_new"),
              )
            }

            if (tabSwitchMode == TabSwitchTargetMode.SPECIFIC_NUMBER) {
              if (availableTabs.isNotEmpty()) {
                Text(
                  text = stringResource(R.string.switch_tab_pick_label),
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  availableTabs.forEachIndexed { idx, tab ->
                    val tabNum = idx + 1
                    val tabLabel = tab.title.ifBlank { UrlNormalizer.extractHost(tab.url).ifBlank { "New Tab" } }
                    val isSelected = targetTabNumberInput.trim().removePrefix("#") == tabNum.toString()
                    FilterChip(
                      selected = isSelected,
                      onClick = { targetTabNumberInput = tabNum.toString() },
                      label = {
                        Text(
                          text = "#$tabNum ${tabLabel.take(20)}",
                          style = MaterialTheme.typography.labelSmall,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                        )
                      },
                      modifier = Modifier.testTag("step_builder_tab_chip_$tabNum"),
                    )
                  }
                }
              }
              OutlinedTextField(
                value = targetTabNumberInput,
                onValueChange = { targetTabNumberInput = it },
                label = { Text(stringResource(R.string.switch_tab_number_input_label)) },
                placeholder = { Text(stringResource(R.string.switch_tab_number_input_placeholder)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("step_builder_tab_number_input"),
              )
            } else if (tabSwitchMode == TabSwitchTargetMode.NEXT_TAB || tabSwitchMode == TabSwitchTargetMode.PREVIOUS_TAB) {
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                      text = stringResource(R.string.switch_tab_rotate_label),
                      style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                      text = stringResource(R.string.switch_tab_rotate_helper),
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                  Switch(
                    checked = switchTabWrapAround,
                    onCheckedChange = { switchTabWrapAround = it },
                    modifier = Modifier.testTag("step_builder_tab_rotate_switch"),
                  )
                }
              }
            }

            // Optional Conditional Switch Tab Trigger
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = if (switchConditionEnabled) {
                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.35f)
              } else {
                MaterialTheme.colorScheme.surfaceContainerLow
              },
              border = BorderStroke(
                width = 1.dp,
                color = if (switchConditionEnabled) {
                  MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f)
                } else {
                  MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)
                },
              ),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                      text = stringResource(R.string.switch_tab_condition_title),
                      style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                      text = stringResource(R.string.switch_tab_condition_helper),
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                  Switch(
                    checked = switchConditionEnabled,
                    onCheckedChange = { checked ->
                      switchConditionEnabled = checked
                      if (checked && switchConditionDef == null) {
                        showSwitchConditionSheet = true
                      }
                    },
                    modifier = Modifier.testTag("step_builder_tab_condition_toggle"),
                  )
                }
                if (switchConditionEnabled) {
                  switchConditionDef?.let { def ->
                    val summary = remember(def) { ConditionExpressionParser.formatSummary(def.root) }
                    Text(
                      text = "IF $summary",
                      style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Medium,
                      ),
                      color = MaterialTheme.colorScheme.tertiary,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                      onClick = { showSwitchConditionSheet = true },
                      contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                      modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                      Icon(Icons.Rounded.AccountTree, contentDescription = null, modifier = Modifier.size(16.dp))
                      Spacer(modifier = Modifier.width(6.dp))
                      Text(
                        text = stringResource(
                          if (switchConditionDef == null) {
                            R.string.switch_profile_configure_condition
                          } else {
                            R.string.switch_profile_edit_condition
                          }
                        ),
                      )
                    }
                    if (switchConditionDef != null) {
                      TextButton(
                        onClick = {
                          switchConditionDef = null
                          switchConditionEnabled = false
                        },
                      ) {
                        Text(stringResource(R.string.switch_profile_clear_condition))
                      }
                    }
                  }
                }
              }
            }

            OutlinedTextField(
              value = switchPostNavigateUrl,
              onValueChange = { switchPostNavigateUrl = it },
              label = { Text(stringResource(R.string.switch_tab_optional_url_label)) },
              placeholder = { Text(stringResource(R.string.switch_tab_optional_url_placeholder)) },
              singleLine = true,
              textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_tab_post_url_input"),
            )
          }
          RecordedActionType.OPEN_BOOKMARK -> {
            Text(
              text = stringResource(R.string.open_bookmark_pick_label),
              style = MaterialTheme.typography.labelLarge,
            )
            if (availableBookmarks.isNotEmpty()) {
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                availableBookmarks.forEachIndexed { idx, bm ->
                  val bmNum = idx + 1
                  val isSelected = selectedBookmarkId == bm.id &&
                    targetBookmarkNumberInput.trim().removePrefix("#") == bmNum.toString()
                  FilterChip(
                    selected = isSelected,
                    onClick = {
                      selectedBookmarkId = bm.id
                      targetBookmarkNumberInput = bmNum.toString()
                    },
                    label = {
                      Text(
                        text = "#$bmNum ${bm.title.ifBlank { UrlNormalizer.extractHost(bm.url) }.take(20)}",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                    },
                    modifier = Modifier.testTag("step_builder_bookmark_chip_$bmNum"),
                  )
                }
              }
            } else {
              Text(
                text = stringResource(R.string.open_bookmark_empty_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            OutlinedTextField(
              value = targetBookmarkNumberInput,
              onValueChange = { raw ->
                targetBookmarkNumberInput = raw
                val num = raw.trim().removePrefix("#").toIntOrNull()
                selectedBookmarkId = if (num != null && num in 1..availableBookmarks.size) {
                  availableBookmarks[num - 1].id
                } else ""
              },
              label = { Text(stringResource(R.string.open_bookmark_number_input_label)) },
              placeholder = { Text(stringResource(R.string.open_bookmark_number_input_placeholder)) },
              singleLine = true,
              textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_bookmark_number_input"),
            )
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                  Text(
                    text = stringResource(R.string.open_bookmark_new_tab_label),
                    style = MaterialTheme.typography.labelLarge,
                  )
                  Text(
                    text = stringResource(R.string.open_bookmark_new_tab_helper),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
                Switch(
                  checked = openBookmarkInNewTab,
                  onCheckedChange = { openBookmarkInNewTab = it },
                  modifier = Modifier.testTag("step_builder_bookmark_new_tab_switch"),
                )
              }
            }

            // Optional Conditional Open Bookmark Trigger
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = if (switchConditionEnabled) {
                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.35f)
              } else {
                MaterialTheme.colorScheme.surfaceContainerLow
              },
              border = BorderStroke(
                width = 1.dp,
                color = if (switchConditionEnabled) {
                  MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f)
                } else {
                  MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)
                },
              ),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                      text = stringResource(R.string.open_bookmark_condition_title),
                      style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                      text = stringResource(R.string.open_bookmark_condition_helper),
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                  Switch(
                    checked = switchConditionEnabled,
                    onCheckedChange = { checked ->
                      switchConditionEnabled = checked
                      if (checked && switchConditionDef == null) {
                        showSwitchConditionSheet = true
                      }
                    },
                    modifier = Modifier.testTag("step_builder_bookmark_condition_toggle"),
                  )
                }
                if (switchConditionEnabled) {
                  switchConditionDef?.let { def ->
                    val summary = remember(def) { ConditionExpressionParser.formatSummary(def.root) }
                    Text(
                      text = "IF $summary",
                      style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Medium,
                      ),
                      color = MaterialTheme.colorScheme.tertiary,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                      onClick = { showSwitchConditionSheet = true },
                      contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                      modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                      Icon(Icons.Rounded.AccountTree, contentDescription = null, modifier = Modifier.size(16.dp))
                      Spacer(modifier = Modifier.width(6.dp))
                      Text(
                        text = stringResource(
                          if (switchConditionDef == null) {
                            R.string.switch_profile_configure_condition
                          } else {
                            R.string.switch_profile_edit_condition
                          }
                        ),
                      )
                    }
                    if (switchConditionDef != null) {
                      TextButton(
                        onClick = {
                          switchConditionDef = null
                          switchConditionEnabled = false
                        },
                      ) {
                        Text(stringResource(R.string.switch_profile_clear_condition))
                      }
                    }
                  }
                }
              }
            }
          }
          RecordedActionType.DOWNLOAD_CONFIRM -> {
            Text(
              text = stringResource(R.string.step_download_decision_label),
              style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              FilterChip(
                selected = downloadDecision == DownloadConfirmDecision.APPROVE,
                onClick = { downloadDecision = DownloadConfirmDecision.APPROVE },
                label = { Text(stringResource(R.string.step_download_decision_approve), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("step_builder_download_approve"),
              )
              FilterChip(
                selected = downloadDecision == DownloadConfirmDecision.DECLINE,
                onClick = { downloadDecision = DownloadConfirmDecision.DECLINE },
                label = { Text(stringResource(R.string.step_download_decision_decline), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("step_builder_download_decline"),
              )
            }
            OutlinedTextField(
              value = downloadFilenamePattern,
              onValueChange = { downloadFilenamePattern = it },
              label = { Text(stringResource(R.string.step_download_filename_label)) },
              singleLine = true,
              textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_download_filename_input"),
            )
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                  Text(stringResource(R.string.step_download_danger_ack_label), style = MaterialTheme.typography.labelLarge)
                  Text(
                    stringResource(R.string.step_download_danger_ack_helper),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
                Switch(
                  checked = downloadAckDanger,
                  onCheckedChange = { downloadAckDanger = it },
                  modifier = Modifier.testTag("step_builder_download_danger_switch"),
                )
              }
            }
          }
          RecordedActionType.DIALOG_RESPONSE -> {
            Text(
              text = stringResource(R.string.step_dialog_decision_label),
              style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              FilterChip(
                selected = dialogDecision == JsDialogActionDecision.CONFIRM,
                onClick = { dialogDecision = JsDialogActionDecision.CONFIRM },
                label = { Text(stringResource(R.string.step_dialog_decision_confirm), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("step_builder_dialog_confirm"),
              )
              FilterChip(
                selected = dialogDecision == JsDialogActionDecision.CANCEL,
                onClick = { dialogDecision = JsDialogActionDecision.CANCEL },
                label = { Text(stringResource(R.string.step_dialog_decision_cancel), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("step_builder_dialog_cancel"),
              )
            }
            Text(
              text = stringResource(R.string.step_dialog_type_label),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              listOf("ALERT", "CONFIRM", "PROMPT", "BEFORE_UNLOAD").forEach { dType ->
                FilterChip(
                  selected = dialogType == dType,
                  onClick = { dialogType = dType },
                  label = { Text(dType, style = MaterialTheme.typography.labelSmall) },
                )
              }
            }
            if (dialogType == "PROMPT") {
              OutlinedTextField(
                value = dialogPromptText,
                onValueChange = { dialogPromptText = it },
                label = { Text(stringResource(R.string.step_dialog_prompt_label)) },
                singleLine = true,
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("step_builder_dialog_prompt_input"),
              )
            }
            OutlinedTextField(
              value = dialogMessageContains,
              onValueChange = { dialogMessageContains = it },
              label = { Text(stringResource(R.string.step_dialog_message_filter_label)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_dialog_message_input"),
            )
          }
          RecordedActionType.PERMISSION_RESPONSE -> {
            Text(
              text = stringResource(R.string.step_permission_decision_label),
              style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              FilterChip(
                selected = permissionDecision == PermissionActionDecision.ALLOW,
                onClick = { permissionDecision = PermissionActionDecision.ALLOW },
                label = { Text(stringResource(R.string.step_permission_decision_allow), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("step_builder_permission_allow"),
              )
              FilterChip(
                selected = permissionDecision == PermissionActionDecision.DENY,
                onClick = { permissionDecision = PermissionActionDecision.DENY },
                label = { Text(stringResource(R.string.step_permission_decision_deny), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("step_builder_permission_deny"),
              )
            }
            OutlinedTextField(
              value = permissionTypesInput,
              onValueChange = { permissionTypesInput = it },
              label = { Text(stringResource(R.string.step_permission_types_label)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_permission_types_input"),
            )
          }
          RecordedActionType.UPLOAD_FROM_VAULT -> {
            Text(
              text = stringResource(R.string.step_upload_vault_label),
              style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              FilterChip(
                selected = uploadVaultId.isBlank(),
                onClick = {
                  uploadVaultId = ""
                  uploadVaultName = ""
                },
                label = { Text("Auto / Default", style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("step_builder_upload_vault_auto"),
              )
              availableVaults.forEach { vault ->
                FilterChip(
                  selected = uploadVaultId == vault.id,
                  onClick = {
                    uploadVaultId = vault.id
                    uploadVaultName = vault.name
                  },
                  label = { Text(vault.name, style = MaterialTheme.typography.labelSmall) },
                  modifier = Modifier.testTag("step_builder_upload_vault_${vault.id}"),
                )
              }
            }
            Text(
              text = stringResource(R.string.step_upload_mode_label),
              style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              VaultUploadSelectionMode.entries.forEach { mode ->
                FilterChip(
                  selected = uploadSelectionMode == mode,
                  onClick = { uploadSelectionMode = mode },
                  label = { Text(mode.displayName, style = MaterialTheme.typography.labelSmall) },
                  modifier = Modifier.testTag("step_builder_upload_mode_${mode.name.lowercase()}"),
                )
              }
            }
            if (
              uploadSelectionMode == VaultUploadSelectionMode.SPECIFIC_FILE ||
              uploadSelectionMode == VaultUploadSelectionMode.MATCH_PATTERN
            ) {
              OutlinedTextField(
                value = uploadFilePattern,
                onValueChange = { uploadFilePattern = it },
                label = { Text(stringResource(R.string.step_upload_pattern_label)) },
                placeholder = { Text(stringResource(R.string.step_upload_pattern_placeholder)) },
                singleLine = true,
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("step_builder_upload_pattern_input"),
              )
            }
            OutlinedTextField(
              value = uploadMaxFilesInput,
              onValueChange = { uploadMaxFilesInput = it.filter(Char::isDigit).take(2) },
              label = { Text(stringResource(R.string.step_upload_max_files_label)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("step_builder_upload_max_files_input"),
            )
          }
          RecordedActionType.BROWSER_ACTION -> {
            Text(
              text = stringResource(R.string.step_browser_action_label),
              style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              BrowserNavigationActionType.entries.forEach { navType ->
                FilterChip(
                  selected = browserActionType == navType,
                  onClick = { browserActionType = navType },
                  label = { Text(navType.displayName, style = MaterialTheme.typography.labelSmall) },
                  modifier = Modifier.testTag("step_builder_browser_action_${navType.name.lowercase()}"),
                )
              }
            }
            if (browserActionType == BrowserNavigationActionType.SET_USER_AGENT) {
              Text(
                text = stringResource(R.string.step_browser_ua_mode_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("DESKTOP", "MOBILE").forEach { mode ->
                  FilterChip(
                    selected = userAgentMode == mode,
                    onClick = { userAgentMode = mode },
                    label = { Text(mode, style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("step_builder_browser_ua_${mode.lowercase()}"),
                  )
                }
              }
            }
          }
          else -> Unit
        }

        OutlinedTextField(
          value = customDescription,
          onValueChange = { customDescription = it },
          label = { Text("Step Description (optional)") },
          placeholder = { Text("Auto-generated from action") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("step_builder_description_input"),
        )
      }
    },
    confirmButton = {
      val selectedJob = availableJobs.firstOrNull { it.id == selectedJobId }
      val trimmedProfileNumExpr = targetProfileNumberInput.trim()
      val parsedProfileNum = trimmedProfileNumExpr.removePrefix("#").toIntOrNull()
      val matchedProfile = availableProfiles.firstOrNull {
        (selectedTargetProfileId.isNotBlank() && it.id == selectedTargetProfileId) ||
          (parsedProfileNum != null && it.profileNumber == parsedProfileNum)
      }
      val switchProfileValid = when (profileSwitchMode) {
        ProfileSwitchTargetMode.SPECIFIC_NUMBER -> {
          val hasValidTarget = (parsedProfileNum != null && parsedProfileNum >= 1) ||
            (trimmedProfileNumExpr.contains("{{") && trimmedProfileNumExpr.contains("}}")) ||
            matchedProfile != null
          hasValidTarget && (!switchConditionEnabled || switchConditionDef != null)
        }
        ProfileSwitchTargetMode.NEXT_PROFILE,
        ProfileSwitchTargetMode.PREVIOUS_PROFILE,
        -> !switchConditionEnabled || switchConditionDef != null
      }
      val trimmedTabNumExpr = targetTabNumberInput.trim()
      val parsedTabNum = trimmedTabNumExpr.removePrefix("#").toIntOrNull()
      val isTabVarExpr = trimmedTabNumExpr.contains("{{") && trimmedTabNumExpr.contains("}}")
      val switchTabValid = when (tabSwitchMode) {
        TabSwitchTargetMode.SPECIFIC_NUMBER -> {
          val hasValidTarget = (parsedTabNum != null && parsedTabNum >= 1) || isTabVarExpr
          hasValidTarget && (!switchConditionEnabled || switchConditionDef != null)
        }
        TabSwitchTargetMode.NEXT_TAB,
        TabSwitchTargetMode.PREVIOUS_TAB,
        TabSwitchTargetMode.NEW_TAB,
        -> !switchConditionEnabled || switchConditionDef != null
      }
      val trimmedBmNumExpr = targetBookmarkNumberInput.trim()
      val parsedBmNum = trimmedBmNumExpr.removePrefix("#").toIntOrNull()
      val isBmVarExpr = trimmedBmNumExpr.contains("{{") && trimmedBmNumExpr.contains("}}")
      val matchedBookmark = when {
        selectedBookmarkId.isNotBlank() -> availableBookmarks.firstOrNull { it.id == selectedBookmarkId }
        parsedBmNum != null && parsedBmNum in 1..availableBookmarks.size -> availableBookmarks[parsedBmNum - 1]
        else -> null
      }
      val openBookmarkValid = (
        (parsedBmNum != null && parsedBmNum >= 1) ||
          isBmVarExpr ||
          matchedBookmark != null
      ) && (!switchConditionEnabled || switchConditionDef != null)

      val confirmEnabled = when (selectedAction) {
        RecordedActionType.DO_JOB -> selectedJob != null
        RecordedActionType.LABEL -> labelName.trim().isNotBlank()
        RecordedActionType.GOTO_LABEL -> targetLabelName.trim().isNotBlank()
        RecordedActionType.NAVIGATE_URL -> navigateUrl.trim().isNotBlank()
        RecordedActionType.SET_VARIABLE -> variableName.trim().isNotBlank()
        RecordedActionType.SWITCH_PROFILE -> switchProfileValid
        RecordedActionType.SWITCH_TAB -> switchTabValid
        RecordedActionType.OPEN_BOOKMARK -> openBookmarkValid
        else -> true
      }
      Button(
        onClick = {
          val isVarExpr = trimmedProfileNumExpr.contains("{{") && trimmedProfileNumExpr.contains("}}")
          onConfirmAddStep(
            FlexibleStepSpec(
              actionType = selectedAction,
              target = attachedTarget,
              manualSelector = selectorInput,
              manualSelectorType = selectorType,
              inputText = inputText,
              slideDirection = slideDirection,
              scrollDistancePx = scrollDistancePx,
              waitTimeoutMillis = waitTimeoutMillis,
              selectOptionLabel = selectOptionLabel,
              checkboxChecked = checkboxChecked,
              keyName = keyName,
              keyModifiers = keyModifiers,
              keyRepeatCount = keyRepeatCount,
              labelName = labelName.trim(),
              targetLabelName = targetLabelName.trim(),
              loopCount = (loopCountInput.toIntOrNull() ?: 3).coerceAtLeast(1),
              loopIndexVariable = loopIndexVariable.trim(),
              jobRecordingId = selectedJob?.id.orEmpty(),
              jobName = selectedJob?.name.orEmpty(),
              jobRepeatCount = jobRepeatCount,
              delayMillis = delayMillis.coerceIn(100L, 60_000L),
              navigateUrl = navigateUrl.trim(),
              variableName = variableName.trim(),
              variableValue = variableValue,
              commentText = commentText.trim(),
              profileSwitchMode = profileSwitchMode,
              targetProfileId = if (profileSwitchMode == ProfileSwitchTargetMode.SPECIFIC_NUMBER && !isVarExpr) {
                matchedProfile?.id.orEmpty()
              } else "",
              targetProfileName = if (profileSwitchMode == ProfileSwitchTargetMode.SPECIFIC_NUMBER && !isVarExpr) {
                matchedProfile?.profileName.orEmpty()
              } else "",
              targetProfileNumber = if (profileSwitchMode == ProfileSwitchTargetMode.SPECIFIC_NUMBER && !isVarExpr) {
                parsedProfileNum ?: matchedProfile?.profileNumber
              } else null,
              targetProfileNumberExpression = if (profileSwitchMode == ProfileSwitchTargetMode.SPECIFIC_NUMBER && isVarExpr) {
                trimmedProfileNumExpr
              } else "",
              switchProfileWrapAround = switchProfileWrapAround,
              switchConditionDefinition = if (switchConditionEnabled) switchConditionDef else null,
              switchPostNavigateUrl = switchPostNavigateUrl.trim(),
              tabSwitchMode = tabSwitchMode,
              targetTabNumber = if (tabSwitchMode == TabSwitchTargetMode.SPECIFIC_NUMBER && !isTabVarExpr) {
                parsedTabNum
              } else null,
              targetTabNumberExpression = if (tabSwitchMode == TabSwitchTargetMode.SPECIFIC_NUMBER && isTabVarExpr) {
                trimmedTabNumExpr
              } else "",
              switchTabWrapAround = switchTabWrapAround,
              targetBookmarkId = if (!isBmVarExpr) matchedBookmark?.id.orEmpty() else "",
              targetBookmarkTitle = if (!isBmVarExpr) matchedBookmark?.title.orEmpty() else "",
              targetBookmarkNumber = if (!isBmVarExpr) {
                parsedBmNum ?: matchedBookmark?.let { bm ->
                  availableBookmarks.indexOfFirst { it.id == bm.id }.takeIf { it >= 0 }?.plus(1)
                }
              } else null,
              targetBookmarkNumberExpression = if (isBmVarExpr) trimmedBmNumExpr else "",
              openBookmarkInNewTab = openBookmarkInNewTab,
              downloadDecision = downloadDecision,
              downloadFilenamePattern = downloadFilenamePattern.trim(),
              downloadAcknowledgeDanger = downloadAckDanger,
              dialogType = dialogType,
              dialogDecision = dialogDecision,
              dialogPromptText = dialogPromptText,
              dialogMessageContains = dialogMessageContains.trim(),
              permissionDecision = permissionDecision,
              permissionTypes = permissionTypesInput.split(",").map { it.trim() }.filter { it.isNotBlank() },
              uploadVaultId = uploadVaultId.trim(),
              uploadVaultName = uploadVaultName.trim(),
              uploadSelectionMode = uploadSelectionMode,
              uploadFilePattern = uploadFilePattern.trim(),
              uploadMaxFiles = (uploadMaxFilesInput.toIntOrNull() ?: 1).coerceIn(1, 20),
              browserActionType = browserActionType,
              userAgentMode = userAgentMode,
              customDescription = customDescription,
              smartObjectHint = smartObjectHint,
              insertAtIndex = insertAtIndex,
            )
          )
          onDismiss()
        },
        enabled = confirmEnabled,
        modifier = Modifier.testTag("step_builder_confirm_button"),
      ) {
        Icon(
          imageVector = when (selectedAction) {
            RecordedActionType.SWITCH_PROFILE -> Icons.Rounded.SwapHoriz
            RecordedActionType.SWITCH_TAB -> Icons.Rounded.Tab
            RecordedActionType.OPEN_BOOKMARK -> Icons.Rounded.Bookmark
            RecordedActionType.DOWNLOAD_CONFIRM -> Icons.Rounded.Download
            RecordedActionType.DIALOG_RESPONSE -> Icons.Rounded.Info
            RecordedActionType.PERMISSION_RESPONSE -> Icons.Rounded.Security
            RecordedActionType.UPLOAD_FROM_VAULT -> Icons.Rounded.FolderOpen
            RecordedActionType.BROWSER_ACTION -> Icons.Rounded.Public
            else -> Icons.Rounded.Add
          },
          contentDescription = null,
          modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(stringResource(R.string.workspace_add_step_action))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(R.string.profiles_cancel))
      }
    },
  )

  if (showSwitchConditionSheet) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = { showSwitchConditionSheet = false },
      sheetState = sheetState,
    ) {
      ConditionBuilderSheetContent(
        mode = if (switchConditionDef == null) ConditionBuilderMode.CREATE_IF else ConditionBuilderMode.EDIT_CONDITION,
        initialDefinition = switchConditionDef,
        availableVariables = availableConditionVariables,
        onSave = { def, _ ->
          switchConditionDef = def
          switchConditionEnabled = true
          showSwitchConditionSheet = false
        },
        onClose = { showSwitchConditionSheet = false },
      )
    }
  }
}
