@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.AvailableConditionVariableHint
import com.uab.automation.AdvancedWaitConditionType
import com.uab.automation.AdvancedWaitConfig
import com.uab.automation.RecoveryFailurePolicy
import com.uab.automation.StepRecoveryConfig
import com.uab.automation.WaitAndRecoveryCodec
import com.uab.core.UrlNormalizer
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import com.uab.conditions.ConditionDefinition
import com.uab.conditions.ConditionExpressionParser
import com.uab.conditions.ConditionNode
import com.uab.conditions.ConditionOperand
import com.uab.conditions.ConditionOperandType
import com.uab.conditions.ConditionOperator
import com.uab.conditions.ConditionValueType
import com.uab.conditions.LogicalOperator
import com.uab.extraction.ExtractionDefinition
import com.uab.extraction.ExtractionFailurePolicy
import com.uab.extraction.VariableDataType
import com.uab.inspector.SelectorType
import com.uab.profiles.BrowserProfile
import com.uab.browser.BrowserTabState
import com.uab.recorder.BrowserNavigationActionType
import com.uab.recorder.DownloadConfirmDecision
import com.uab.recorder.JsDialogActionDecision
import com.uab.recorder.PermissionActionDecision
import com.uab.recorder.ProfileSwitchTargetMode
import com.uab.recorder.RecordedActionPayload
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecordingDraft
import com.uab.recorder.SerializedSelector
import com.uab.recorder.TabSwitchTargetMode
import com.uab.recorder.VaultUploadSelectionMode
import com.uab.scripting.ScriptDefinition
import com.uab.scripting.ScriptFailurePolicy
import com.uab.storage.entities.BookmarkEntity
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uab.workflow.WorkflowNode
import com.uab.workflow.WorkflowNodeConfig
import com.uab.workflow.WorkflowNodeType
import com.uab.workflow.WorkflowVariableOperationType
import com.uab.workflow.effectiveRunCondition
import com.uab.workflow.supportsRunCondition
import androidx.compose.ui.res.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkflowNodeConfigSheetContent(
  node: WorkflowNode,
  availableRecordings: List<RecordingDraft>,
  availableExtractions: List<ExtractionDefinition>,
  availableVariables: List<AvailableConditionVariableHint>,
  availableScripts: List<ScriptDefinition> = emptyList(),
  availableProfiles: List<BrowserProfile> = emptyList(),
  availableTabs: List<BrowserTabState> = emptyList(),
  availableBookmarks: List<BookmarkEntity> = emptyList(),
  activePageUrl: String = "",
  onSave: (
    displayName: String,
    notes: String,
    enabled: Boolean,
    config: WorkflowNodeConfig,
    linkedRecordingId: String?,
    linkedActionId: String?,
    linkedExtractionId: String?,
    linkedScriptId: String?,
    newNodeType: WorkflowNodeType,
  ) -> Unit,
  onClose: () -> Unit,
  canRunFromHere: Boolean = true,
  onRunFromHere: (() -> Unit)? = null,
) {
  var selectedNodeType by remember(node.id) { mutableStateOf(node.nodeType) }
  var displayName by remember(node.id) { mutableStateOf(node.displayName) }
  var notes by remember(node.id) { mutableStateOf(node.notes) }
  var enabled by remember(node.id) { mutableStateOf(node.enabled) }

  // Condition branch node state (also editable if switching step type to CONDITION)
  val initConditionCfg = node.config as? WorkflowNodeConfig.ConditionConfig
  var branchConditionDef by remember(node.id) {
    mutableStateOf(
      initConditionCfg?.conditionDefinition
        ?: node.config.effectiveRunCondition()
        ?: defaultWorkflowStepCondition(availableVariables)
    )
  }
  var showBranchConditionSheet by remember(node.id) { mutableStateOf(false) }

  // Unified optional step run condition for ACTION, EXTRACTION, VARIABLE, SCRIPT
  var stepRunConditionDef by remember(node.id) {
    mutableStateOf(
      if (node.config.supportsRunCondition()) node.config.effectiveRunCondition() else null
    )
  }
  var stepRunConditionEnabled by remember(node.id) {
    mutableStateOf(stepRunConditionDef != null)
  }
  var showStepConditionSheet by remember(node.id) { mutableStateOf(false) }

  // Start node config state
  val initStartCfg = node.config as? WorkflowNodeConfig.StartConfig
  var startUrlInput by remember(node.id) { mutableStateOf(initStartCfg?.startUrl.orEmpty()) }

  // Action config states
  val initActionCfg = node.config as? WorkflowNodeConfig.ActionConfig
  var selectedRecordingId by remember(node.id) { mutableStateOf(node.linkedRecordingId ?: initActionCfg?.sourceRecordingId) }
  var selectedActionId by remember(node.id) { mutableStateOf(node.linkedActionId ?: initActionCfg?.sourceActionId) }
  var actionType by remember(node.id) { mutableStateOf(initActionCfg?.actionType ?: RecordedActionType.CLICK) }
  var actionDescription by remember(node.id) { mutableStateOf(initActionCfg?.description.orEmpty()) }
  var selectorTypeName by remember(node.id) {
    mutableStateOf(initActionCfg?.target?.primarySelector?.type ?: SelectorType.CSS.name)
  }
  var selectorValue by remember(node.id) {
    mutableStateOf(initActionCfg?.target?.primarySelector?.value.orEmpty())
  }
  var smartObjectHint by remember(node.id) {
    mutableStateOf(
      initActionCfg?.target?.accessibleName?.takeIf { it.isNotBlank() }
        ?: initActionCfg?.target?.sanitizedText.orEmpty()
    )
  }
  var inputText by remember(node.id) { mutableStateOf(initActionCfg?.payload?.inputText.orEmpty()) }
  var selectValue by remember(node.id) { mutableStateOf(initActionCfg?.payload?.selectedOptionValue.orEmpty()) }
  var checkedState by remember(node.id) { mutableStateOf(initActionCfg?.payload?.checkedState ?: true) }
  var waitTimeout by remember(node.id) { mutableStateOf((initActionCfg?.payload?.waitTimeoutMillis ?: 10_000L).toString()) }
  var scrollDeltaY by remember(node.id) { mutableStateOf((initActionCfg?.payload?.scrollDeltaY ?: 400f).toInt().toString()) }
  var keyName by remember(node.id) { mutableStateOf(initActionCfg?.payload?.keyName?.ifEmpty { "Enter" } ?: "Enter") }
  var keyModifiers by remember(node.id) { mutableStateOf(initActionCfg?.payload?.keyModifiers.orEmpty()) }
  var keyRepeatCount by remember(node.id) { mutableStateOf(initActionCfg?.payload?.keyRepeatCount ?: 1) }
  var switchProfileMode by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.resolvedProfileSwitchMode() ?: ProfileSwitchTargetMode.NEXT_PROFILE)
  }
  var switchTargetProfileId by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.targetProfileId.orEmpty())
  }
  var switchTargetNumberInput by remember(node.id) {
    mutableStateOf(
      initActionCfg?.payload?.targetProfileNumberExpression?.takeIf { it.isNotBlank() }
        ?: initActionCfg?.payload?.targetProfileNumber?.toString()
        ?: (availableProfiles.firstOrNull { !it.isActive }?.profileNumber ?: 2).toString()
    )
  }
  var switchWrapAround by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.switchProfileWrapAround ?: true)
  }
  var switchPostNavigateUrl by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.navigateUrl.orEmpty())
  }
  var switchTabMode by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.resolvedTabSwitchMode() ?: TabSwitchTargetMode.SPECIFIC_NUMBER)
  }
  var switchTabNumberInput by remember(node.id) {
    mutableStateOf(
      initActionCfg?.payload?.targetTabNumberExpression?.takeIf { it.isNotBlank() }
        ?: initActionCfg?.payload?.targetTabNumber?.toString()
        ?: (if (availableTabs.size >= 2) 2 else 1).toString()
    )
  }
  var switchTabWrapAround by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.switchTabWrapAround ?: true)
  }
  var openBookmarkId by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.targetBookmarkId.orEmpty())
  }
  var openBookmarkNumberInput by remember(node.id) {
    mutableStateOf(
      initActionCfg?.payload?.targetBookmarkNumberExpression?.takeIf { it.isNotBlank() }
        ?: initActionCfg?.payload?.targetBookmarkNumber?.toString()
        ?: "1"
    )
  }
  var openBookmarkNewTab by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.openBookmarkInNewTab ?: false)
  }
  var downloadDecision by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.resolvedDownloadDecision() ?: DownloadConfirmDecision.APPROVE)
  }
  var downloadFilenamePattern by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.downloadFilenamePattern.orEmpty())
  }
  var downloadAckDanger by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.downloadAcknowledgeDanger ?: false)
  }
  var dialogType by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.dialogType?.ifBlank { null } ?: "CONFIRM")
  }
  var dialogDecision by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.resolvedDialogDecision() ?: JsDialogActionDecision.CONFIRM)
  }
  var dialogPromptText by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.dialogPromptText.orEmpty())
  }
  var dialogMessageContains by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.dialogMessageContains.orEmpty())
  }
  var permissionDecision by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.resolvedPermissionDecision() ?: PermissionActionDecision.ALLOW)
  }
  var permissionTypesInput by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.permissionTypes?.joinToString(", ").orEmpty())
  }
  var uploadVaultId by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.uploadVaultId.orEmpty())
  }
  var uploadVaultName by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.uploadVaultName.orEmpty())
  }
  var uploadSelectionMode by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.resolvedUploadSelectionMode() ?: VaultUploadSelectionMode.LATEST)
  }
  var uploadFilePattern by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.uploadFilePattern.orEmpty())
  }
  var uploadMaxFilesInput by remember(node.id) {
    mutableStateOf((initActionCfg?.payload?.uploadMaxFiles ?: 1).coerceIn(1, 20).toString())
  }
  val contextForVaults = LocalContext.current
  val availableVaultsFlow = remember(contextForVaults) {
    (contextForVaults.applicationContext as? com.example.UabApplication)
      ?.appContainer
      ?.mediaVaultCoordinator
      ?.observeAllVaults()
      ?: kotlinx.coroutines.flow.flowOf(emptyList())
  }
  val availableVaults by availableVaultsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
  var browserActionType by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.resolvedBrowserActionType() ?: BrowserNavigationActionType.BACK)
  }
  var userAgentMode by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.userAgentMode?.ifBlank { null } ?: "DESKTOP")
  }
  var navigateUrlInput by remember(node.id) {
    mutableStateOf(initActionCfg?.payload?.navigateUrl.orEmpty())
  }
  var delayMillisInput by remember(node.id) {
    mutableStateOf((initActionCfg?.payload?.delayMillis ?: 1_000L).toString())
  }
  var preservedTarget by remember(node.id) { mutableStateOf(initActionCfg?.target ?: RecordedTargetMetadata()) }
  var preservedPayload by remember(node.id) { mutableStateOf(initActionCfg?.payload ?: RecordedActionPayload()) }

  // Milestone 11 advanced wait & recovery states
  val initWaitCfg = remember(node.id) {
    WaitAndRecoveryCodec.decodeWaitConfig(initActionCfg?.payload?.waitConditionConfigJson)
      ?: AdvancedWaitConfig(timeoutMillis = initActionCfg?.payload?.waitTimeoutMillis ?: 10_000L)
  }
  var waitConditionType by remember(node.id) { mutableStateOf(initWaitCfg.conditionType) }
  var waitPollInterval by remember(node.id) { mutableStateOf(initWaitCfg.pollIntervalMillis.toString()) }
  var waitStabilityWindow by remember(node.id) { mutableStateOf(initWaitCfg.stabilityWindowMillis.toString()) }
  var waitExpectedText by remember(node.id) { mutableStateOf(initWaitCfg.expectedText) }
  var waitExpectedUrl by remember(node.id) { mutableStateOf(initWaitCfg.expectedUrlContains) }
  var waitCaseSensitive by remember(node.id) { mutableStateOf(initWaitCfg.caseSensitive) }
  var waitVisualConfidence by remember(node.id) { mutableStateOf((initWaitCfg.visualMinConfidence * 100).toInt().toString()) }
  var waitFailurePolicy by remember(node.id) { mutableStateOf(initWaitCfg.failurePolicy) }

  val initRecoveryCfg = remember(node.id) {
    WaitAndRecoveryCodec.decodeRecoveryConfig(initActionCfg?.payload?.recoveryPolicyConfigJson)
      ?: StepRecoveryConfig()
  }
  var recoveryMaxRetries by remember(node.id) { mutableStateOf(initRecoveryCfg.maxRetries) }
  var recoveryInitialBackoff by remember(node.id) { mutableStateOf(initRecoveryCfg.initialBackoffMillis.toString()) }
  var recoveryMaxBackoff by remember(node.id) { mutableStateOf(initRecoveryCfg.maxBackoffMillis.toString()) }
  var recoveryFailurePolicy by remember(node.id) { mutableStateOf(initRecoveryCfg.failurePolicy) }
  var recoveryReResolve by remember(node.id) { mutableStateOf(initRecoveryCfg.reResolveBeforeRetry) }

  // Extraction config states
  val initExtCfg = node.config as? WorkflowNodeConfig.ExtractionConfig
  var selectedExtId by remember(node.id) {
    mutableStateOf(node.linkedExtractionDefinitionId ?: initExtCfg?.extractionDefinitionId.orEmpty())
  }
  var extOutputVar by remember(node.id) { mutableStateOf(initExtCfg?.outputVariableName.orEmpty()) }
  var extFailurePolicy by remember(node.id) { mutableStateOf(initExtCfg?.failurePolicy) }

  // Variable config states
  val initVarCfg = node.config as? WorkflowNodeConfig.VariableConfig
  var varOperation by remember(node.id) { mutableStateOf(initVarCfg?.operation ?: WorkflowVariableOperationType.SET) }
  var varName by remember(node.id) { mutableStateOf(initVarCfg?.variableName.orEmpty()) }
  var varDataType by remember(node.id) { mutableStateOf(initVarCfg?.dataType ?: VariableDataType.STRING) }
  var varValueExpr by remember(node.id) { mutableStateOf(initVarCfg?.valueExpression.orEmpty()) }
  var varIncrementBy by remember(node.id) { mutableStateOf(initVarCfg?.incrementBy ?: "1") }
  var varSourcePath by remember(node.id) { mutableStateOf(initVarCfg?.sourceVariablePath.orEmpty()) }

  // Script config states
  val initScriptCfg = node.config as? WorkflowNodeConfig.ScriptConfig
  var selectedScriptId by remember(node.id) {
    mutableStateOf(node.linkedScriptId ?: initScriptCfg?.scriptId.orEmpty())
  }
  var boundScriptName by remember(node.id) { mutableStateOf(initScriptCfg?.scriptName.orEmpty()) }
  var boundScriptRev by remember(node.id) { mutableStateOf(initScriptCfg?.boundRevision ?: 1) }
  var boundScriptFp by remember(node.id) { mutableStateOf(initScriptCfg?.boundFingerprint.orEmpty()) }
  var scriptInputsText by remember(node.id) {
    mutableStateOf(initScriptCfg?.inputVariables.orEmpty().joinToString(", "))
  }
  var scriptOutputMappings by remember(node.id) {
    mutableStateOf(initScriptCfg?.outputMappings.orEmpty())
  }
  var scriptFailurePolicy by remember(node.id) {
    mutableStateOf(initScriptCfg?.failurePolicy ?: ScriptFailurePolicy.FAIL_EXECUTION)
  }

  // End / Note states
  var endSummary by remember(node.id) { mutableStateOf((node.config as? WorkflowNodeConfig.EndConfig)?.summary.orEmpty()) }
  var noteText by remember(node.id) { mutableStateOf((node.config as? WorkflowNodeConfig.NoteConfig)?.text.orEmpty()) }

  val editableActionTypes = listOf(
    RecordedActionType.CLICK,
    RecordedActionType.INPUT,
    RecordedActionType.NAVIGATE_URL,
    RecordedActionType.WAIT_DELAY,
    RecordedActionType.WAIT_FOR_ELEMENT,
    RecordedActionType.KEY_PRESS,
    RecordedActionType.SELECT_OPTION,
    RecordedActionType.CHECKBOX_CHANGE,
    RecordedActionType.SCROLL,
    RecordedActionType.FORM_SUBMIT,
    RecordedActionType.SWITCH_TAB,
    RecordedActionType.OPEN_BOOKMARK,
    RecordedActionType.SWITCH_PROFILE,
    RecordedActionType.DOWNLOAD_CONFIRM,
    RecordedActionType.DIALOG_RESPONSE,
    RecordedActionType.PERMISSION_RESPONSE,
    RecordedActionType.UPLOAD_FROM_VAULT,
    RecordedActionType.BROWSER_ACTION,
  )
  val switchableNodeTypes = listOf(
    WorkflowNodeType.ACTION,
    WorkflowNodeType.CONDITION,
    WorkflowNodeType.EXTRACTION,
    WorkflowNodeType.VARIABLE,
    WorkflowNodeType.SCRIPT,
    WorkflowNodeType.END,
    WorkflowNodeType.NOTE,
  )

  LazyColumn(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(max = 620.dp)
      .padding(horizontal = 16.dp, vertical = 10.dp)
      .testTag("workflow_node_config_sheet"),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = "Configure ${selectedNodeType.displayName} Step",
          style = MaterialTheme.typography.titleLarge,
          fontWeight = FontWeight.SemiBold,
        )
        IconButton(onClick = onClose, modifier = Modifier.testTag("workflow_node_config_close")) {
          Icon(Icons.Rounded.Close, contentDescription = "Close node settings")
        }
      }
      HorizontalDivider()
    }

    item {
      OutlinedTextField(
        value = displayName,
        onValueChange = { displayName = it },
        label = { Text("Node Display Name") },
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("workflow_node_name_input"),
      )
    }

    if (node.nodeType != WorkflowNodeType.START) {
      item {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = stringResource(R.string.workflow_step_type_label),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
          )
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            switchableNodeTypes.forEach { type ->
              FilterChip(
                selected = selectedNodeType == type,
                onClick = {
                  if (selectedNodeType != type) {
                    if (type == WorkflowNodeType.CONDITION && stepRunConditionDef != null) {
                      branchConditionDef = stepRunConditionDef!!
                    }
                    selectedNodeType = type
                  }
                },
                label = { Text(type.displayName) },
                modifier = Modifier.testTag("workflow_step_type_${type.name.lowercase()}"),
              )
            }
          }
          if (selectedNodeType != node.nodeType) {
            Text(
              text = stringResource(R.string.workflow_step_type_change_hint),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.tertiary,
            )
          }
        }
      }
    }

    if (selectedNodeType.supportsDisable()) {
      item {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text("Node Enabled", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
              "Disabled nodes stay in the graph but are omitted during compilation.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Switch(
            checked = enabled,
            onCheckedChange = { enabled = it },
            modifier = Modifier.testTag("workflow_node_enabled_switch"),
          )
        }
      }
    }

    when (selectedNodeType) {
      WorkflowNodeType.ACTION -> {
        item {
          Text(
            text = "Import Step from Saved Recording (optional)",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
          )
          if (availableRecordings.isEmpty()) {
            Text(
              text = "No saved recordings found yet; configure selector manually below.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          } else {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              availableRecordings.forEach { rec ->
                FilterChip(
                  selected = selectedRecordingId == rec.id,
                  onClick = { selectedRecordingId = rec.id },
                  label = { Text("${rec.name} (${rec.actions.size})") },
                )
              }
            }
            val selectedRec = availableRecordings.firstOrNull { it.id == selectedRecordingId }
            if (selectedRec != null) {
              Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                selectedRec.actions
                  .filter { !it.actionType.isConditionalControlFlow() && it.actionType != RecordedActionType.SET_VARIABLE }
                  .forEach { act ->
                    val isChosen = selectedActionId == act.id
                    Surface(
                      shape = RoundedCornerShape(8.dp),
                      color = if (isChosen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                      modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                          selectedActionId = act.id
                          actionType = act.actionType
                          actionDescription = act.description
                          if (displayName.startsWith("Action") || displayName.startsWith("Click")) {
                            displayName = act.description.ifBlank { act.actionType.displayName }
                          }
                          preservedTarget = act.target
                          preservedPayload = act.payload
                          selectorTypeName = act.target.primarySelector?.type ?: SelectorType.CSS.name
                          selectorValue = act.target.primarySelector?.value.orEmpty()
                          smartObjectHint = act.target.accessibleName?.takeIf { it.isNotBlank() }
                            ?: act.target.sanitizedText
                          inputText = act.payload.inputText.orEmpty()
                          selectValue = act.payload.selectedOptionValue.orEmpty()
                          checkedState = act.payload.checkedState ?: true
                          waitTimeout = (act.payload.waitTimeoutMillis ?: 5_000L).toString()
                          navigateUrlInput = act.payload.navigateUrl.orEmpty()
                          delayMillisInput = (act.payload.delayMillis ?: 1_000L).toString()
                        },
                    ) {
                      Row(
                        modifier = Modifier.padding(8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                      ) {
                        Text(
                          "#${act.sequenceNumber} ${act.actionType.displayName}: ${act.description}",
                          style = MaterialTheme.typography.bodySmall,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                          modifier = Modifier.weight(1f),
                        )
                        Text(
                          act.target.primarySelector?.value.orEmpty(),
                          style = MaterialTheme.typography.labelSmall,
                          fontFamily = JetBrainsMonoFontFamily,
                          maxLines = 1,
                        )
                      }
                    }
                  }
              }
            }
          }
        }

        item {
          Text("Action Type", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            editableActionTypes.forEach { type ->
              FilterChip(
                selected = actionType == type,
                onClick = { actionType = type },
                label = { Text(type.displayName) },
                modifier = Modifier.testTag("workflow_action_type_${type.name.lowercase()}"),
              )
            }
          }
        }

        val showSelectorField = actionType != RecordedActionType.SCROLL &&
          actionType != RecordedActionType.SWITCH_PROFILE &&
          actionType != RecordedActionType.SWITCH_TAB &&
          actionType != RecordedActionType.OPEN_BOOKMARK &&
          actionType != RecordedActionType.DOWNLOAD_CONFIRM &&
          actionType != RecordedActionType.DIALOG_RESPONSE &&
          actionType != RecordedActionType.PERMISSION_RESPONSE &&
          actionType != RecordedActionType.UPLOAD_FROM_VAULT &&
          actionType != RecordedActionType.BROWSER_ACTION &&
          actionType != RecordedActionType.NAVIGATE_URL &&
          actionType != RecordedActionType.WAIT_DELAY &&
          !(actionType == RecordedActionType.WAIT_FOR_ELEMENT &&
            (waitConditionType == AdvancedWaitConditionType.URL_CHANGED ||
              waitConditionType == AdvancedWaitConditionType.PAGE_LOADED ||
              waitConditionType == AdvancedWaitConditionType.VISUAL_TARGET_READY))
        if (showSelectorField) {
          item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              FilterChip(
                selected = selectorTypeName == SelectorType.CSS.name,
                onClick = { selectorTypeName = SelectorType.CSS.name },
                label = { Text("CSS") },
              )
              FilterChip(
                selected = selectorTypeName == SelectorType.ID.name,
                onClick = { selectorTypeName = SelectorType.ID.name },
                label = { Text("ID") },
              )
              FilterChip(
                selected = selectorTypeName == SelectorType.XPATH.name,
                onClick = { selectorTypeName = SelectorType.XPATH.name },
                label = { Text("XPath") },
              )
            }
            val selectorLabel = when {
              actionType == RecordedActionType.WAIT_FOR_ELEMENT && !waitConditionType.requiresDomSelector ->
                "Scoped Target Selector (optional — defaults to page body)"
              actionType == RecordedActionType.KEY_PRESS ->
                stringResource(R.string.workspace_key_press_selector_hint)
              else -> "Target Selector"
            }
            OutlinedTextField(
              value = selectorValue,
              onValueChange = { selectorValue = it },
              label = { Text(selectorLabel) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("workflow_action_selector_input"),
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
                .testTag("workflow_action_smart_label_input"),
            )
          }
        }

        when (actionType) {
          RecordedActionType.INPUT, RecordedActionType.TEXT_CHANGE -> {
            item {
              OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                label = { Text("Input Text (supports {{variable}})") },
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("workflow_action_text_input"),
              )
              Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Row(
                  modifier = Modifier.padding(8.dp),
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(Icons.Rounded.WarningAmber, contentDescription = null, modifier = Modifier.size(16.dp))
                  Text(
                    "Sensitive inputs (passwords, payment cards, OTP, tokens) are blocked by UAB safety policy.",
                    style = MaterialTheme.typography.labelSmall,
                  )
                }
              }
            }
          }
          RecordedActionType.SELECT_OPTION -> {
            item {
              OutlinedTextField(
                value = selectValue,
                onValueChange = { selectValue = it },
                label = { Text("Selected Option Value / Label") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
              )
            }
          }
          RecordedActionType.CHECKBOX_CHANGE -> {
            item {
              Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Text("Target Checked State", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = checkedState, onCheckedChange = { checkedState = it })
              }
            }
          }
          RecordedActionType.SWITCH_PROFILE -> {
            item {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                  text = stringResource(R.string.switch_profile_mode_label),
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.SemiBold,
                )
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  FilterChip(
                    selected = switchProfileMode == ProfileSwitchTargetMode.NEXT_PROFILE,
                    onClick = { switchProfileMode = ProfileSwitchTargetMode.NEXT_PROFILE },
                    label = { Text(stringResource(R.string.switch_profile_mode_next)) },
                    modifier = Modifier.testTag("workflow_switch_mode_next"),
                  )
                  FilterChip(
                    selected = switchProfileMode == ProfileSwitchTargetMode.SPECIFIC_NUMBER,
                    onClick = { switchProfileMode = ProfileSwitchTargetMode.SPECIFIC_NUMBER },
                    label = { Text(stringResource(R.string.switch_profile_mode_specific)) },
                    modifier = Modifier.testTag("workflow_switch_mode_specific"),
                  )
                  FilterChip(
                    selected = switchProfileMode == ProfileSwitchTargetMode.PREVIOUS_PROFILE,
                    onClick = { switchProfileMode = ProfileSwitchTargetMode.PREVIOUS_PROFILE },
                    label = { Text(stringResource(R.string.switch_profile_mode_previous)) },
                    modifier = Modifier.testTag("workflow_switch_mode_previous"),
                  )
                }

                if (switchProfileMode == ProfileSwitchTargetMode.SPECIFIC_NUMBER) {
                  if (availableProfiles.isNotEmpty()) {
                    Row(
                      modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                      horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                      availableProfiles.forEach { profile ->
                        FilterChip(
                          selected = switchTargetProfileId == profile.id &&
                            switchTargetNumberInput.trim() == profile.profileNumber.toString(),
                          onClick = {
                            switchTargetProfileId = profile.id
                            switchTargetNumberInput = profile.profileNumber.toString()
                          },
                          label = { Text("#${profile.profileNumber} ${profile.profileName}") },
                          modifier = Modifier.testTag("workflow_switch_profile_chip_${profile.profileNumber}"),
                        )
                      }
                    }
                  }
                  OutlinedTextField(
                    value = switchTargetNumberInput,
                    onValueChange = { raw ->
                      switchTargetNumberInput = raw
                      val num = raw.trim().removePrefix("#").toIntOrNull()
                      switchTargetProfileId = if (num != null) {
                        availableProfiles.firstOrNull { it.profileNumber == num }?.id.orEmpty()
                      } else ""
                    },
                    label = { Text(stringResource(R.string.switch_profile_number_input_label)) },
                    singleLine = true,
                    modifier = Modifier
                      .fillMaxWidth()
                      .testTag("workflow_switch_profile_number_input"),
                  )
                } else {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                  ) {
                    Column(modifier = Modifier.weight(1f)) {
                      Text(stringResource(R.string.switch_profile_rotate_label), style = MaterialTheme.typography.bodyMedium)
                      Text(
                        stringResource(R.string.switch_profile_rotate_helper),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                    }
                    Switch(
                      checked = switchWrapAround,
                      onCheckedChange = { switchWrapAround = it },
                      modifier = Modifier.testTag("workflow_switch_rotate_switch"),
                    )
                  }
                }

                OutlinedTextField(
                  value = switchPostNavigateUrl,
                  onValueChange = { switchPostNavigateUrl = it },
                  label = { Text(stringResource(R.string.switch_profile_optional_url_label)) },
                  singleLine = true,
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("workflow_switch_post_url_input"),
                )
              }
            }
          }
          RecordedActionType.SWITCH_TAB -> {
            item {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                  text = stringResource(R.string.switch_tab_mode_label),
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.SemiBold,
                )
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  FilterChip(
                    selected = switchTabMode == TabSwitchTargetMode.SPECIFIC_NUMBER,
                    onClick = { switchTabMode = TabSwitchTargetMode.SPECIFIC_NUMBER },
                    label = { Text(stringResource(R.string.switch_tab_mode_specific)) },
                    modifier = Modifier.testTag("workflow_switch_tab_mode_specific"),
                  )
                  FilterChip(
                    selected = switchTabMode == TabSwitchTargetMode.NEXT_TAB,
                    onClick = { switchTabMode = TabSwitchTargetMode.NEXT_TAB },
                    label = { Text(stringResource(R.string.switch_tab_mode_next)) },
                    modifier = Modifier.testTag("workflow_switch_tab_mode_next"),
                  )
                  FilterChip(
                    selected = switchTabMode == TabSwitchTargetMode.PREVIOUS_TAB,
                    onClick = { switchTabMode = TabSwitchTargetMode.PREVIOUS_TAB },
                    label = { Text(stringResource(R.string.switch_tab_mode_previous)) },
                    modifier = Modifier.testTag("workflow_switch_tab_mode_previous"),
                  )
                  FilterChip(
                    selected = switchTabMode == TabSwitchTargetMode.NEW_TAB,
                    onClick = { switchTabMode = TabSwitchTargetMode.NEW_TAB },
                    label = { Text(stringResource(R.string.switch_tab_mode_new)) },
                    modifier = Modifier.testTag("workflow_switch_tab_mode_new"),
                  )
                }

                if (switchTabMode == TabSwitchTargetMode.SPECIFIC_NUMBER) {
                  if (availableTabs.isNotEmpty()) {
                    Row(
                      modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                      horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                      availableTabs.forEachIndexed { idx, tab ->
                        val tabNum = idx + 1
                        val title = tab.title.ifBlank { UrlNormalizer.extractHost(tab.url).ifBlank { "New Tab" } }
                        FilterChip(
                          selected = switchTabNumberInput.trim().removePrefix("#") == tabNum.toString(),
                          onClick = { switchTabNumberInput = tabNum.toString() },
                          label = { Text("#$tabNum ${title.take(18)}") },
                          modifier = Modifier.testTag("workflow_switch_tab_chip_$tabNum"),
                        )
                      }
                    }
                  }
                  OutlinedTextField(
                    value = switchTabNumberInput,
                    onValueChange = { switchTabNumberInput = it },
                    label = { Text(stringResource(R.string.switch_tab_number_input_label)) },
                    singleLine = true,
                    modifier = Modifier
                      .fillMaxWidth()
                      .testTag("workflow_switch_tab_number_input"),
                  )
                } else if (switchTabMode == TabSwitchTargetMode.NEXT_TAB || switchTabMode == TabSwitchTargetMode.PREVIOUS_TAB) {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                  ) {
                    Column(modifier = Modifier.weight(1f)) {
                      Text(stringResource(R.string.switch_tab_rotate_label), style = MaterialTheme.typography.bodyMedium)
                      Text(
                        stringResource(R.string.switch_tab_rotate_helper),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                    }
                    Switch(
                      checked = switchTabWrapAround,
                      onCheckedChange = { switchTabWrapAround = it },
                      modifier = Modifier.testTag("workflow_switch_tab_rotate_switch"),
                    )
                  }
                }

                OutlinedTextField(
                  value = switchPostNavigateUrl,
                  onValueChange = { switchPostNavigateUrl = it },
                  label = { Text(stringResource(R.string.switch_tab_optional_url_label)) },
                  singleLine = true,
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("workflow_switch_tab_post_url_input"),
                )
              }
            }
          }
          RecordedActionType.OPEN_BOOKMARK -> {
            item {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                  text = stringResource(R.string.open_bookmark_pick_label),
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.SemiBold,
                )
                if (availableBookmarks.isNotEmpty()) {
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                  ) {
                    availableBookmarks.forEachIndexed { idx, bm ->
                      val bmNum = idx + 1
                      val title = bm.title.ifBlank { UrlNormalizer.extractHost(bm.url) }
                      FilterChip(
                        selected = openBookmarkId == bm.id &&
                          openBookmarkNumberInput.trim().removePrefix("#") == bmNum.toString(),
                        onClick = {
                          openBookmarkId = bm.id
                          openBookmarkNumberInput = bmNum.toString()
                        },
                        label = { Text("#$bmNum ${title.take(18)}") },
                        modifier = Modifier.testTag("workflow_open_bookmark_chip_$bmNum"),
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
                  value = openBookmarkNumberInput,
                  onValueChange = { raw ->
                    openBookmarkNumberInput = raw
                    val num = raw.trim().removePrefix("#").toIntOrNull()
                    openBookmarkId = if (num != null && num in 1..availableBookmarks.size) {
                      availableBookmarks[num - 1].id
                    } else ""
                  },
                  label = { Text(stringResource(R.string.open_bookmark_number_input_label)) },
                  singleLine = true,
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("workflow_open_bookmark_number_input"),
                )
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.open_bookmark_new_tab_label), style = MaterialTheme.typography.bodyMedium)
                    Text(
                      stringResource(R.string.open_bookmark_new_tab_helper),
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                  Switch(
                    checked = openBookmarkNewTab,
                    onCheckedChange = { openBookmarkNewTab = it },
                    modifier = Modifier.testTag("workflow_open_bookmark_new_tab_switch"),
                  )
                }
              }
            }
          }
          RecordedActionType.DOWNLOAD_CONFIRM -> {
            item {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                  text = stringResource(R.string.step_download_decision_label),
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  FilterChip(
                    selected = downloadDecision == DownloadConfirmDecision.APPROVE,
                    onClick = { downloadDecision = DownloadConfirmDecision.APPROVE },
                    label = { Text(stringResource(R.string.step_download_decision_approve)) },
                    modifier = Modifier.testTag("workflow_download_approve"),
                  )
                  FilterChip(
                    selected = downloadDecision == DownloadConfirmDecision.DECLINE,
                    onClick = { downloadDecision = DownloadConfirmDecision.DECLINE },
                    label = { Text(stringResource(R.string.step_download_decision_decline)) },
                    modifier = Modifier.testTag("workflow_download_decline"),
                  )
                }
                OutlinedTextField(
                  value = downloadFilenamePattern,
                  onValueChange = { downloadFilenamePattern = it },
                  label = { Text(stringResource(R.string.step_download_filename_label)) },
                  singleLine = true,
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("workflow_download_filename_input"),
                )
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.step_download_danger_ack_label), style = MaterialTheme.typography.bodyMedium)
                    Text(
                      stringResource(R.string.step_download_danger_ack_helper),
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                  Switch(
                    checked = downloadAckDanger,
                    onCheckedChange = { downloadAckDanger = it },
                    modifier = Modifier.testTag("workflow_download_danger_switch"),
                  )
                }
              }
            }
          }
          RecordedActionType.DIALOG_RESPONSE -> {
            item {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                  text = stringResource(R.string.step_dialog_decision_label),
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  FilterChip(
                    selected = dialogDecision == JsDialogActionDecision.CONFIRM,
                    onClick = { dialogDecision = JsDialogActionDecision.CONFIRM },
                    label = { Text(stringResource(R.string.step_dialog_decision_confirm)) },
                    modifier = Modifier.testTag("workflow_dialog_confirm"),
                  )
                  FilterChip(
                    selected = dialogDecision == JsDialogActionDecision.CANCEL,
                    onClick = { dialogDecision = JsDialogActionDecision.CANCEL },
                    label = { Text(stringResource(R.string.step_dialog_decision_cancel)) },
                    modifier = Modifier.testTag("workflow_dialog_cancel"),
                  )
                }
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  listOf("ALERT", "CONFIRM", "PROMPT", "BEFORE_UNLOAD").forEach { dType ->
                    FilterChip(
                      selected = dialogType == dType,
                      onClick = { dialogType = dType },
                      label = { Text(dType) },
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
                      .testTag("workflow_dialog_prompt_input"),
                  )
                }
                OutlinedTextField(
                  value = dialogMessageContains,
                  onValueChange = { dialogMessageContains = it },
                  label = { Text(stringResource(R.string.step_dialog_message_filter_label)) },
                  singleLine = true,
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("workflow_dialog_message_input"),
                )
              }
            }
          }
          RecordedActionType.PERMISSION_RESPONSE -> {
            item {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                  text = stringResource(R.string.step_permission_decision_label),
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  FilterChip(
                    selected = permissionDecision == PermissionActionDecision.ALLOW,
                    onClick = { permissionDecision = PermissionActionDecision.ALLOW },
                    label = { Text(stringResource(R.string.step_permission_decision_allow)) },
                    modifier = Modifier.testTag("workflow_permission_allow"),
                  )
                  FilterChip(
                    selected = permissionDecision == PermissionActionDecision.DENY,
                    onClick = { permissionDecision = PermissionActionDecision.DENY },
                    label = { Text(stringResource(R.string.step_permission_decision_deny)) },
                    modifier = Modifier.testTag("workflow_permission_deny"),
                  )
                }
                OutlinedTextField(
                  value = permissionTypesInput,
                  onValueChange = { permissionTypesInput = it },
                  label = { Text(stringResource(R.string.step_permission_types_label)) },
                  singleLine = true,
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("workflow_permission_types_input"),
                )
              }
            }
          }
          RecordedActionType.UPLOAD_FROM_VAULT -> {
            item {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                  text = stringResource(R.string.step_upload_vault_label),
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.SemiBold,
                )
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  FilterChip(
                    selected = uploadVaultId.isBlank(),
                    onClick = {
                      uploadVaultId = ""
                      uploadVaultName = ""
                    },
                    label = { Text("Auto / Default") },
                    modifier = Modifier.testTag("workflow_upload_vault_auto"),
                  )
                  availableVaults.forEach { vault ->
                    FilterChip(
                      selected = uploadVaultId == vault.id,
                      onClick = {
                        uploadVaultId = vault.id
                        uploadVaultName = vault.name
                      },
                      label = { Text(vault.name) },
                      modifier = Modifier.testTag("workflow_upload_vault_${vault.id}"),
                    )
                  }
                }
                Text(
                  text = stringResource(R.string.step_upload_mode_label),
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.SemiBold,
                )
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  VaultUploadSelectionMode.entries.forEach { mode ->
                    FilterChip(
                      selected = uploadSelectionMode == mode,
                      onClick = { uploadSelectionMode = mode },
                      label = { Text(mode.displayName) },
                      modifier = Modifier.testTag("workflow_upload_mode_${mode.name.lowercase()}"),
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
                      .testTag("workflow_upload_pattern_input"),
                  )
                }
                OutlinedTextField(
                  value = uploadMaxFilesInput,
                  onValueChange = { uploadMaxFilesInput = it.filter(Char::isDigit).take(2) },
                  label = { Text(stringResource(R.string.step_upload_max_files_label)) },
                  singleLine = true,
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("workflow_upload_max_files_input"),
                )
              }
            }
          }
          RecordedActionType.BROWSER_ACTION -> {
            item {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                  text = stringResource(R.string.step_browser_action_label),
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.SemiBold,
                )
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  BrowserNavigationActionType.entries.forEach { navType ->
                    FilterChip(
                      selected = browserActionType == navType,
                      onClick = { browserActionType = navType },
                      label = { Text(navType.displayName) },
                      modifier = Modifier.testTag("workflow_browser_action_${navType.name.lowercase()}"),
                    )
                  }
                }
                if (browserActionType == BrowserNavigationActionType.SET_USER_AGENT) {
                  Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("DESKTOP", "MOBILE").forEach { mode ->
                      FilterChip(
                        selected = userAgentMode == mode,
                        onClick = { userAgentMode = mode },
                        label = { Text(mode) },
                        modifier = Modifier.testTag("workflow_browser_ua_${mode.lowercase()}"),
                      )
                    }
                  }
                }
              }
            }
          }
          RecordedActionType.NAVIGATE_URL -> {
            item {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                  value = navigateUrlInput,
                  onValueChange = { navigateUrlInput = it },
                  label = { Text(stringResource(R.string.workflow_action_open_url_label)) },
                  placeholder = { Text(stringResource(R.string.start_url_field_placeholder)) },
                  singleLine = true,
                  textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("workflow_action_navigate_url_input"),
                )
                if (activePageUrl.isNotBlank() && activePageUrl != UrlNormalizer.INTERNAL_HOME_URL) {
                  OutlinedButton(
                    onClick = { navigateUrlInput = activePageUrl },
                    modifier = Modifier.testTag("workflow_action_use_current_url_button"),
                  ) {
                    Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.start_url_use_current_page))
                  }
                }
              }
            }
          }
          RecordedActionType.WAIT_DELAY -> {
            item {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                  value = delayMillisInput,
                  onValueChange = { delayMillisInput = it.filter { ch -> ch.isDigit() } },
                  label = { Text(stringResource(R.string.workflow_action_wait_delay_label)) },
                  singleLine = true,
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("workflow_action_wait_delay_input"),
                )
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  listOf(
                    500L to "500 ms",
                    1_000L to "1 s",
                    2_000L to "2 s",
                    5_000L to "5 s",
                    10_000L to "10 s",
                  ).forEach { (ms, label) ->
                    FilterChip(
                      selected = delayMillisInput.toLongOrNull() == ms,
                      onClick = { delayMillisInput = ms.toString() },
                      label = { Text(label) },
                      modifier = Modifier.testTag("workflow_delay_preset_$ms"),
                    )
                  }
                }
              }
            }
          }
          RecordedActionType.WAIT_FOR_ELEMENT -> {
            item {
              Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("workflow_wait_condition_card"),
              ) {
                Column(
                  modifier = Modifier.padding(10.dp),
                  verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Text(
                    text = stringResource(R.string.m11_wait_section_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                  )
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                  ) {
                    AdvancedWaitConditionType.entries.forEach { cond ->
                      FilterChip(
                        selected = waitConditionType == cond,
                        onClick = { waitConditionType = cond },
                        label = { Text(cond.displayName) },
                        modifier = Modifier.testTag("wait_cond_chip_${cond.name.lowercase()}"),
                      )
                    }
                  }
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                  ) {
                    OutlinedTextField(
                      value = waitTimeout,
                      onValueChange = { waitTimeout = it.filter { ch -> ch.isDigit() } },
                      label = { Text("Timeout (ms)") },
                      singleLine = true,
                      modifier = Modifier
                        .weight(1f)
                        .testTag("wait_timeout_input"),
                    )
                    OutlinedTextField(
                      value = waitPollInterval,
                      onValueChange = { waitPollInterval = it.filter { ch -> ch.isDigit() } },
                      label = { Text("Poll (ms)") },
                      singleLine = true,
                      modifier = Modifier
                        .weight(1f)
                        .testTag("wait_poll_interval_input"),
                    )
                  }
                  if (waitConditionType.supportsStabilityWindow) {
                    OutlinedTextField(
                      value = waitStabilityWindow,
                      onValueChange = { waitStabilityWindow = it.filter { ch -> ch.isDigit() } },
                      label = { Text("DOM Stability Window (ms, 100–15000)") },
                      singleLine = true,
                      modifier = Modifier
                        .fillMaxWidth()
                        .testTag("wait_stability_window_input"),
                    )
                  }
                  if (waitConditionType.supportsExpectedText) {
                    OutlinedTextField(
                      value = waitExpectedText,
                      onValueChange = { waitExpectedText = it },
                      label = {
                        Text(
                          when (waitConditionType) {
                            AdvancedWaitConditionType.TEXT_CHANGED -> "Expected New Text (optional)"
                            AdvancedWaitConditionType.VISUAL_TARGET_READY -> "Expected OCR Text"
                            else -> "Expected Text (required)"
                          }
                        )
                      },
                      singleLine = true,
                      modifier = Modifier
                        .fillMaxWidth()
                        .testTag("wait_expected_text_input"),
                    )
                    if (!waitConditionType.usesVisualOcr) {
                      Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                      ) {
                        Text("Case-Sensitive Text Match", style = MaterialTheme.typography.bodySmall)
                        Switch(checked = waitCaseSensitive, onCheckedChange = { waitCaseSensitive = it })
                      }
                    }
                  }
                  if (waitConditionType.supportsExpectedUrl) {
                    OutlinedTextField(
                      value = waitExpectedUrl,
                      onValueChange = { waitExpectedUrl = it },
                      label = { Text("Expected URL Contains (optional)") },
                      singleLine = true,
                      modifier = Modifier
                        .fillMaxWidth()
                        .testTag("wait_expected_url_input"),
                    )
                  }
                  if (waitConditionType.usesVisualOcr) {
                    OutlinedTextField(
                      value = waitVisualConfidence,
                      onValueChange = { waitVisualConfidence = it.filter { ch -> ch.isDigit() } },
                      label = { Text("Min OCR Confidence (%, 30–99)") },
                      singleLine = true,
                      modifier = Modifier
                        .fillMaxWidth()
                        .testTag("wait_visual_confidence_input"),
                    )
                  }
                  Text("Wait Timeout Failure Policy", style = MaterialTheme.typography.labelMedium)
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                  ) {
                    RecoveryFailurePolicy.entries.forEach { policy ->
                      FilterChip(
                        selected = waitFailurePolicy == policy,
                        onClick = {
                          waitFailurePolicy = policy
                          recoveryFailurePolicy = policy
                        },
                        label = { Text(policy.displayName) },
                        modifier = Modifier.testTag("wait_failure_policy_${policy.name.lowercase()}"),
                      )
                    }
                  }
                }
              }
            }
          }
          RecordedActionType.SCROLL -> {
            item {
              OutlinedTextField(
                value = scrollDeltaY,
                onValueChange = { scrollDeltaY = it },
                label = { Text("Scroll Delta Y (px)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
              )
            }
          }
          RecordedActionType.KEY_PRESS -> {
            item {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                  text = stringResource(R.string.workspace_key_press_label),
                  style = MaterialTheme.typography.labelLarge,
                )
                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                  listOf(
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
                  ).forEach { (value, label) ->
                    FilterChip(
                      selected = keyName == value,
                      onClick = { keyName = value },
                      label = { Text(label) },
                      modifier = Modifier.testTag("workflow_key_chip_${label.lowercase()}"),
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
                    .testTag("workflow_key_custom_input"),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  listOf("Ctrl", "Shift", "Alt").forEach { mod ->
                    val selected = mod in keyModifiers
                    FilterChip(
                      selected = selected,
                      onClick = {
                        keyModifiers = if (selected) keyModifiers - mod else keyModifiers + mod
                      },
                      label = { Text(mod) },
                    )
                  }
                  listOf(1, 2, 3, 5).forEach { count ->
                    FilterChip(
                      selected = keyRepeatCount == count,
                      onClick = { keyRepeatCount = count },
                      label = { Text("${count}×") },
                    )
                  }
                }
              }
            }
          }
          else -> Unit
        }

        // Milestone 11 per-step retry & recovery configuration for all ACTION nodes
        item {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("workflow_recovery_policy_card"),
          ) {
            Column(
              modifier = Modifier.padding(10.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = stringResource(R.string.m11_recovery_section_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
              )
              if (actionType != RecordedActionType.WAIT_FOR_ELEMENT) {
                Text("Max Safe Retries (0–5)", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  (0..5).forEach { count ->
                    FilterChip(
                      selected = recoveryMaxRetries == count,
                      onClick = { recoveryMaxRetries = count },
                      label = { Text("$count") },
                      modifier = Modifier.testTag("recovery_max_retries_$count"),
                    )
                  }
                }
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  OutlinedTextField(
                    value = recoveryInitialBackoff,
                    onValueChange = { recoveryInitialBackoff = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Initial Backoff (ms)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                  )
                  OutlinedTextField(
                    value = recoveryMaxBackoff,
                    onValueChange = { recoveryMaxBackoff = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Max Backoff (ms)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                  )
                }
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Text("Re-resolve Target Before Retry", style = MaterialTheme.typography.bodySmall)
                  Switch(checked = recoveryReResolve, onCheckedChange = { recoveryReResolve = it })
                }
              }
              Text("Failure Policy", style = MaterialTheme.typography.labelMedium)
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                RecoveryFailurePolicy.entries.forEach { policy ->
                  FilterChip(
                    selected = recoveryFailurePolicy == policy,
                    onClick = {
                      recoveryFailurePolicy = policy
                      if (actionType == RecordedActionType.WAIT_FOR_ELEMENT) {
                        waitFailurePolicy = policy
                      }
                    },
                    label = { Text(policy.displayName) },
                    modifier = Modifier.testTag("recovery_policy_${policy.name.lowercase()}"),
                  )
                }
              }
              Text(
                text = stringResource(R.string.m11_recovery_safety_notice),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }
      }

      WorkflowNodeType.EXTRACTION -> {
        item {
          Text("Select Saved Extraction Definition", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
          if (availableExtractions.isEmpty()) {
            Text(
              "No extraction definitions available. Create one in Data Extraction & Variables first.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
            )
          } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              availableExtractions.forEach { ext ->
                val isSelected = selectedExtId == ext.id
                Surface(
                  shape = RoundedCornerShape(10.dp),
                  color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                  border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                  modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                      selectedExtId = ext.id
                      if (extOutputVar.isBlank()) extOutputVar = ext.outputVariableName
                      if (displayName == "Extract Data") displayName = ext.name
                    }
                    .testTag("workflow_extraction_pick_${ext.id}"),
                ) {
                  Column(modifier = Modifier.padding(10.dp)) {
                    Text(ext.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                      "${ext.fields.size} field(s) • collection=${ext.isCollection} • default var={{${ext.outputVariableName}}}",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                }
              }
            }
          }
        }
        item {
          OutlinedTextField(
            value = extOutputVar,
            onValueChange = { extOutputVar = it },
            label = { Text("Output Execution Variable Name") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("workflow_extraction_var_input"),
          )
        }
        item {
          Text("Failure Policy Override", style = MaterialTheme.typography.labelMedium)
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            FilterChip(
              selected = extFailurePolicy == null,
              onClick = { extFailurePolicy = null },
              label = { Text("Use Definition Default") },
            )
            ExtractionFailurePolicy.entries.forEach { p ->
              FilterChip(
                selected = extFailurePolicy == p,
                onClick = { extFailurePolicy = p },
                label = { Text(p.displayName) },
              )
            }
          }
        }
      }

      WorkflowNodeType.VARIABLE -> {
        item {
          Text("Variable Operation", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            WorkflowVariableOperationType.entries.forEach { op ->
              FilterChip(
                selected = varOperation == op,
                onClick = { varOperation = op },
                label = { Text(op.displayName) },
                modifier = Modifier.testTag("workflow_var_op_${op.name}"),
              )
            }
          }
        }
        item {
          OutlinedTextField(
            value = varName,
            onValueChange = { varName = it },
            label = { Text("Target Variable Name") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("workflow_var_name_input"),
          )
        }
        when (varOperation) {
          WorkflowVariableOperationType.SET -> {
            item {
              Text("Data Type", style = MaterialTheme.typography.labelMedium)
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                listOf(VariableDataType.STRING, VariableDataType.NUMBER, VariableDataType.BOOLEAN).forEach { dt ->
                  FilterChip(
                    selected = varDataType == dt,
                    onClick = { varDataType = dt },
                    label = { Text(dt.displayName) },
                  )
                }
              }
              OutlinedTextField(
                value = varValueExpr,
                onValueChange = { varValueExpr = it },
                label = { Text("Value or Template ({{otherVar}})") },
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("workflow_var_value_input"),
              )
            }
          }
          WorkflowVariableOperationType.INCREMENT -> {
            item {
              OutlinedTextField(
                value = varIncrementBy,
                onValueChange = { varIncrementBy = it },
                label = { Text("Increment By (e.g. 1 or -1)") },
                singleLine = true,
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("workflow_var_increment_input"),
              )
            }
          }
          WorkflowVariableOperationType.COPY -> {
            item {
              OutlinedTextField(
                value = varSourcePath,
                onValueChange = { varSourcePath = it },
                label = { Text("Source Variable Path (e.g. product.price)") },
                singleLine = true,
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("workflow_var_source_input"),
              )
            }
          }
        }
      }

      WorkflowNodeType.END -> {
        item {
          OutlinedTextField(
            value = endSummary,
            onValueChange = { endSummary = it },
            label = { Text("End Summary (optional)") },
            modifier = Modifier.fillMaxWidth(),
          )
        }
      }

      WorkflowNodeType.NOTE -> {
        item {
          OutlinedTextField(
            value = noteText,
            onValueChange = { noteText = it },
            label = { Text("Note Text (visual annotation only)") },
            minLines = 3,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("workflow_note_text_input"),
          )
        }
      }

      WorkflowNodeType.SCRIPT -> {
        item {
          Text("Select Saved UAB Script", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
          if (availableScripts.isEmpty()) {
            Text(
              "No saved scripts found yet. Open the Scripts editor from Automations or Workflows to author and save a UAB Script first.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
            )
          } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              availableScripts.forEach { script ->
                val isSelected = selectedScriptId == script.id
                Surface(
                  shape = RoundedCornerShape(10.dp),
                  color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                  border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                  modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                      selectedScriptId = script.id
                      boundScriptName = script.name
                      boundScriptRev = script.revision
                      boundScriptFp = script.sourceFingerprint
                      scriptInputsText = script.inputParameters.joinToString(", ")
                      scriptOutputMappings = script.outputMappings
                      if (displayName == "Run Script" || displayName == "Script") {
                        displayName = script.name
                      }
                    }
                    .testTag("workflow_script_pick_${script.id}"),
                ) {
                  Column(modifier = Modifier.padding(10.dp)) {
                    Text(script.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                      "rev ${script.revision} • fp ${script.sourceFingerprint.take(8)} • ${script.inputParameters.size} in / ${script.outputMappings.size} out",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                }
              }
            }
          }
        }
        val chosenScript = availableScripts.firstOrNull { it.id == selectedScriptId }
        if (chosenScript != null) {
          val isOutdated = chosenScript.revision != boundScriptRev ||
            (boundScriptFp.isNotBlank() && chosenScript.sourceFingerprint != boundScriptFp)
          item {
            if (isOutdated) {
              Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                  Text(
                    "Script revision mismatch: node is bound to rev $boundScriptRev, saved script is rev ${chosenScript.revision}. Rebind to allow recompilation.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                  )
                  Button(
                    onClick = {
                      boundScriptName = chosenScript.name
                      boundScriptRev = chosenScript.revision
                      boundScriptFp = chosenScript.sourceFingerprint
                      scriptInputsText = chosenScript.inputParameters.joinToString(", ")
                      scriptOutputMappings = chosenScript.outputMappings
                    },
                    modifier = Modifier.testTag("workflow_script_rebind_button"),
                  ) {
                    Text("Rebind to rev ${chosenScript.revision}")
                  }
                }
              }
            } else {
              Text(
                "Bound to rev $boundScriptRev • fingerprint ${boundScriptFp.take(8)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
              )
            }
          }
        }
        item {
          OutlinedTextField(
            value = scriptInputsText,
            onValueChange = { scriptInputsText = it },
            label = { Text("Approved Input Variables (comma-separated)") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("workflow_script_inputs_field"),
          )
        }
        item {
          Text("Failure Policy", style = MaterialTheme.typography.labelMedium)
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            ScriptFailurePolicy.entries.forEach { policy ->
              FilterChip(
                selected = scriptFailurePolicy == policy,
                onClick = { scriptFailurePolicy = policy },
                label = { Text(policy.displayName) },
              )
            }
          }
        }
      }

      WorkflowNodeType.START -> {
        item {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
              text = stringResource(R.string.workflow_start_url_title),
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.SemiBold,
            )
            Text(
              text = stringResource(R.string.workflow_start_url_desc),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
              value = startUrlInput,
              onValueChange = { startUrlInput = it },
              label = { Text(stringResource(R.string.start_url_field_label)) },
              placeholder = { Text(stringResource(R.string.start_url_field_placeholder)) },
              singleLine = true,
              textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("workflow_start_url_input"),
            )
            if (activePageUrl.isNotBlank() && activePageUrl != UrlNormalizer.INTERNAL_HOME_URL) {
              OutlinedButton(
                onClick = { startUrlInput = activePageUrl },
                modifier = Modifier.testTag("workflow_start_use_current_page_button"),
              ) {
                Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.start_url_use_current_page))
              }
            }
          }
        }
      }
      WorkflowNodeType.CONDITION -> {
        item {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("workflow_branch_condition_card"),
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = stringResource(R.string.workflow_branch_condition_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
              )
              Text(
                text = stringResource(R.string.workflow_branch_condition_helper),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Text(
                  text = "IF ${ConditionExpressionParser.formatSummary(branchConditionDef.root)}",
                  style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                  color = MaterialTheme.colorScheme.tertiary,
                  modifier = Modifier.padding(10.dp),
                )
              }
              FilledTonalButton(
                onClick = { showBranchConditionSheet = true },
                modifier = Modifier.testTag("workflow_branch_edit_condition_button"),
              ) {
                Icon(Icons.Rounded.AccountTree, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.workflow_branch_condition_edit))
              }
            }
          }
        }
      }
    }

    // Unified per-step Run Condition for all executable steps (Action, Extract, Variable, Script)
    if (selectedNodeType in setOf(
        WorkflowNodeType.ACTION,
        WorkflowNodeType.EXTRACTION,
        WorkflowNodeType.VARIABLE,
        WorkflowNodeType.SCRIPT,
      )
    ) {
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("workflow_step_condition_card"),
        ) {
          Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = stringResource(R.string.workflow_step_condition_title),
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.SemiBold,
                )
                Text(
                  text = stringResource(R.string.workflow_step_condition_helper),
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Switch(
                checked = stepRunConditionEnabled,
                onCheckedChange = { checked ->
                  stepRunConditionEnabled = checked
                  if (checked && stepRunConditionDef == null) {
                    showStepConditionSheet = true
                  }
                },
                modifier = Modifier.testTag("workflow_step_condition_toggle"),
              )
            }
            if (stepRunConditionEnabled) {
              stepRunConditionDef?.let { def ->
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = MaterialTheme.colorScheme.surface,
                  border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Text(
                    text = "IF ${ConditionExpressionParser.formatSummary(def.root)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(8.dp),
                  )
                }
              }
              Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                FilledTonalButton(
                  onClick = { showStepConditionSheet = true },
                  modifier = Modifier.testTag("workflow_step_configure_condition_button"),
                ) {
                  Icon(Icons.Rounded.AccountTree, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(Modifier.width(6.dp))
                  Text(
                    stringResource(
                      if (stepRunConditionDef == null) {
                        R.string.workflow_step_condition_add
                      } else {
                        R.string.workflow_step_condition_edit
                      }
                    )
                  )
                }
                if (stepRunConditionDef != null) {
                  TextButton(
                    onClick = {
                      stepRunConditionDef = null
                      stepRunConditionEnabled = false
                    },
                    modifier = Modifier.testTag("workflow_step_clear_condition_button"),
                  ) {
                    Text(stringResource(R.string.workflow_step_condition_clear))
                  }
                }
              }
            }
          }
        }
      }
    }

    item {
      OutlinedTextField(
        value = notes,
        onValueChange = { notes = it },
        label = { Text("Node Notes (optional)") },
        maxLines = 3,
        modifier = Modifier.fillMaxWidth(),
      )
    }

    item {
      FlowRow(
        modifier = Modifier
          .fillMaxWidth()
          .padding(bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
      ) {
        if (
          onRunFromHere != null &&
          enabled &&
          selectedNodeType != WorkflowNodeType.START &&
          selectedNodeType != WorkflowNodeType.NOTE &&
          selectedNodeType != WorkflowNodeType.END
        ) {
          FilledTonalButton(
            onClick = {
              onClose()
              onRunFromHere()
            },
            enabled = canRunFromHere,
            modifier = Modifier.testTag("workflow_node_config_run_from_button"),
          ) {
            Icon(
              Icons.Rounded.PlayArrow,
              contentDescription = stringResource(R.string.workflow_step_run_from_here_cd),
              modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.workflow_step_run_from_here))
          }
        }
        TextButton(onClick = onClose) { Text("Cancel") }
        Button(
          onClick = {
            val activeStepCondition = if (stepRunConditionEnabled) {
              stepRunConditionDef?.let { def ->
                def.copy(summary = ConditionExpressionParser.formatSummary(def.root))
              }
            } else null

            when (selectedNodeType) {
              WorkflowNodeType.ACTION -> {
                val cleanSelector = selectorValue.trim()
                val updatedSelector = if (cleanSelector.isNotBlank()) {
                  SerializedSelector(selectorTypeName, cleanSelector)
                } else if (
                  actionType == RecordedActionType.NAVIGATE_URL ||
                  actionType == RecordedActionType.WAIT_DELAY ||
                  actionType == RecordedActionType.SCROLL ||
                  actionType == RecordedActionType.SWITCH_PROFILE ||
                  actionType == RecordedActionType.SWITCH_TAB ||
                  actionType == RecordedActionType.OPEN_BOOKMARK ||
                  actionType == RecordedActionType.DOWNLOAD_CONFIRM ||
                  actionType == RecordedActionType.DIALOG_RESPONSE ||
                  actionType == RecordedActionType.PERMISSION_RESPONSE ||
                  actionType == RecordedActionType.UPLOAD_FROM_VAULT ||
                  actionType == RecordedActionType.BROWSER_ACTION ||
                  (actionType == RecordedActionType.WAIT_FOR_ELEMENT && !waitConditionType.requiresDomSelector)
                ) {
                  null
                } else preservedTarget.primarySelector
                val trimmedHint = smartObjectHint.trim()
                val updatedTarget = preservedTarget.copy(
                  primarySelector = updatedSelector,
                  accessibleName = trimmedHint.takeIf { it.isNotBlank() } ?: preservedTarget.accessibleName,
                  sanitizedText = trimmedHint.ifBlank { preservedTarget.sanitizedText },
                )

                val waitTimeoutMs = waitTimeout.toLongOrNull()?.coerceIn(250L, 120_000L) ?: 10_000L
                val encodedWaitJson = if (actionType == RecordedActionType.WAIT_FOR_ELEMENT) {
                  WaitAndRecoveryCodec.encodeWaitConfig(
                    AdvancedWaitConfig(
                      conditionType = waitConditionType,
                      timeoutMillis = waitTimeoutMs,
                      pollIntervalMillis = waitPollInterval.toLongOrNull() ?: 250L,
                      stabilityWindowMillis = waitStabilityWindow.toLongOrNull() ?: 600L,
                      expectedText = waitExpectedText.trim(),
                      expectedUrlContains = waitExpectedUrl.trim(),
                      caseSensitive = waitCaseSensitive,
                      visualMinConfidence = ((waitVisualConfidence.toIntOrNull() ?: 75).coerceIn(30, 99)) / 100f,
                      failurePolicy = waitFailurePolicy,
                    )
                  )
                } else null

                val encodedRecoveryJson = WaitAndRecoveryCodec.encodeRecoveryConfig(
                  StepRecoveryConfig(
                    maxRetries = if (actionType == RecordedActionType.WAIT_FOR_ELEMENT) 0 else recoveryMaxRetries,
                    initialBackoffMillis = recoveryInitialBackoff.toLongOrNull() ?: 400L,
                    maxBackoffMillis = recoveryMaxBackoff.toLongOrNull() ?: 4_000L,
                    failurePolicy = recoveryFailurePolicy,
                    reResolveBeforeRetry = recoveryReResolve,
                  )
                )

                val trimmedSwitchExpr = switchTargetNumberInput.trim()
                val isSwitchVarExpr = trimmedSwitchExpr.contains("{{") && trimmedSwitchExpr.contains("}}")
                val parsedSwitchNum = trimmedSwitchExpr.removePrefix("#").toIntOrNull()
                val matchedSwitchProfile = availableProfiles.firstOrNull {
                  (switchTargetProfileId.isNotBlank() && it.id == switchTargetProfileId) ||
                    (parsedSwitchNum != null && it.profileNumber == parsedSwitchNum)
                }
                val inlineCondSummary = activeStepCondition?.summary?.takeIf { it.isNotBlank() }
                val inlineCondJson = activeStepCondition?.let {
                  ConditionExpressionParser.serializeDefinition(it)
                }
                val rawSwitchPostUrl = switchPostNavigateUrl.trim()
                val resolvedSwitchPostUrl = when {
                  rawSwitchPostUrl.isBlank() -> null
                  rawSwitchPostUrl.contains("{{") && rawSwitchPostUrl.contains("}}") -> rawSwitchPostUrl
                  else -> UrlNormalizer.normalizeStartUrl(rawSwitchPostUrl) ?: rawSwitchPostUrl
                }
                val rawNavUrl = navigateUrlInput.trim()
                val resolvedNavUrl = when {
                  rawNavUrl.isBlank() -> null
                  rawNavUrl.contains("{{") && rawNavUrl.contains("}}") -> rawNavUrl
                  else -> UrlNormalizer.normalizeStartUrl(rawNavUrl) ?: rawNavUrl
                }
                val resolvedDelayMs = delayMillisInput.toLongOrNull()?.coerceIn(100L, 120_000L) ?: 1_000L

                val trimmedTabExpr = switchTabNumberInput.trim()
                val isTabVarExpr = trimmedTabExpr.contains("{{") && trimmedTabExpr.contains("}}")
                val parsedTabNum = trimmedTabExpr.removePrefix("#").toIntOrNull()
                val trimmedBmExpr = openBookmarkNumberInput.trim()
                val isBmVarExpr = trimmedBmExpr.contains("{{") && trimmedBmExpr.contains("}}")
                val parsedBmNum = trimmedBmExpr.removePrefix("#").toIntOrNull()
                val matchedBookmark = when {
                  openBookmarkId.isNotBlank() -> availableBookmarks.firstOrNull { it.id == openBookmarkId }
                  parsedBmNum != null && parsedBmNum in 1..availableBookmarks.size -> availableBookmarks[parsedBmNum - 1]
                  else -> null
                }

                val updatedPayload = preservedPayload.copy(
                  inputText = if (actionType == RecordedActionType.INPUT || actionType == RecordedActionType.TEXT_CHANGE) inputText else preservedPayload.inputText,
                  selectedOptionValue = if (actionType == RecordedActionType.SELECT_OPTION) selectValue else preservedPayload.selectedOptionValue,
                  checkedState = if (actionType == RecordedActionType.CHECKBOX_CHANGE) checkedState else preservedPayload.checkedState,
                  waitTimeoutMillis = if (actionType == RecordedActionType.WAIT_FOR_ELEMENT) waitTimeoutMs else preservedPayload.waitTimeoutMillis,
                  delayMillis = if (actionType == RecordedActionType.WAIT_DELAY) resolvedDelayMs else preservedPayload.delayMillis,
                  scrollDeltaY = if (actionType == RecordedActionType.SCROLL) scrollDeltaY.toFloatOrNull() ?: 400f else preservedPayload.scrollDeltaY,
                  keyName = if (actionType == RecordedActionType.KEY_PRESS) keyName.ifEmpty { "Enter" } else preservedPayload.keyName,
                  keyCode = if (actionType == RecordedActionType.KEY_PRESS) keyName.ifEmpty { "Enter" } else preservedPayload.keyCode,
                  keyModifiers = if (actionType == RecordedActionType.KEY_PRESS) keyModifiers else preservedPayload.keyModifiers,
                  keyRepeatCount = if (actionType == RecordedActionType.KEY_PRESS) keyRepeatCount.coerceIn(1, 50) else preservedPayload.keyRepeatCount,
                  targetProfileMode = if (actionType == RecordedActionType.SWITCH_PROFILE) switchProfileMode.name else preservedPayload.targetProfileMode,
                  targetProfileId = if (actionType == RecordedActionType.SWITCH_PROFILE && switchProfileMode == ProfileSwitchTargetMode.SPECIFIC_NUMBER && !isSwitchVarExpr) {
                    matchedSwitchProfile?.id
                  } else if (actionType == RecordedActionType.SWITCH_PROFILE) null else preservedPayload.targetProfileId,
                  targetProfileName = if (actionType == RecordedActionType.SWITCH_PROFILE && switchProfileMode == ProfileSwitchTargetMode.SPECIFIC_NUMBER && !isSwitchVarExpr) {
                    matchedSwitchProfile?.profileName
                  } else if (actionType == RecordedActionType.SWITCH_PROFILE) null else preservedPayload.targetProfileName,
                  targetProfileNumber = if (actionType == RecordedActionType.SWITCH_PROFILE && switchProfileMode == ProfileSwitchTargetMode.SPECIFIC_NUMBER && !isSwitchVarExpr) {
                    parsedSwitchNum ?: matchedSwitchProfile?.profileNumber
                  } else if (actionType == RecordedActionType.SWITCH_PROFILE) null else preservedPayload.targetProfileNumber,
                  targetProfileNumberExpression = if (actionType == RecordedActionType.SWITCH_PROFILE && switchProfileMode == ProfileSwitchTargetMode.SPECIFIC_NUMBER && isSwitchVarExpr) {
                    trimmedSwitchExpr
                  } else if (actionType == RecordedActionType.SWITCH_PROFILE) null else preservedPayload.targetProfileNumberExpression,
                  switchProfileWrapAround = if (actionType == RecordedActionType.SWITCH_PROFILE) switchWrapAround else preservedPayload.switchProfileWrapAround,
                  targetTabMode = if (actionType == RecordedActionType.SWITCH_TAB) switchTabMode.name else preservedPayload.targetTabMode,
                  targetTabNumber = if (actionType == RecordedActionType.SWITCH_TAB && switchTabMode == TabSwitchTargetMode.SPECIFIC_NUMBER && !isTabVarExpr) {
                    parsedTabNum
                  } else if (actionType == RecordedActionType.SWITCH_TAB) null else preservedPayload.targetTabNumber,
                  targetTabNumberExpression = if (actionType == RecordedActionType.SWITCH_TAB && switchTabMode == TabSwitchTargetMode.SPECIFIC_NUMBER && isTabVarExpr) {
                    trimmedTabExpr
                  } else if (actionType == RecordedActionType.SWITCH_TAB) null else preservedPayload.targetTabNumberExpression,
                  switchTabWrapAround = if (actionType == RecordedActionType.SWITCH_TAB) switchTabWrapAround else preservedPayload.switchTabWrapAround,
                  targetBookmarkId = if (actionType == RecordedActionType.OPEN_BOOKMARK && !isBmVarExpr) {
                    matchedBookmark?.id
                  } else if (actionType == RecordedActionType.OPEN_BOOKMARK) null else preservedPayload.targetBookmarkId,
                  targetBookmarkTitle = if (actionType == RecordedActionType.OPEN_BOOKMARK && !isBmVarExpr) {
                    matchedBookmark?.title
                  } else if (actionType == RecordedActionType.OPEN_BOOKMARK) null else preservedPayload.targetBookmarkTitle,
                  targetBookmarkNumber = if (actionType == RecordedActionType.OPEN_BOOKMARK && !isBmVarExpr) {
                    parsedBmNum ?: matchedBookmark?.let { bm ->
                      availableBookmarks.indexOfFirst { it.id == bm.id }.takeIf { it >= 0 }?.plus(1)
                    }
                  } else if (actionType == RecordedActionType.OPEN_BOOKMARK) null else preservedPayload.targetBookmarkNumber,
                  targetBookmarkNumberExpression = if (actionType == RecordedActionType.OPEN_BOOKMARK && isBmVarExpr) {
                    trimmedBmExpr
                  } else if (actionType == RecordedActionType.OPEN_BOOKMARK) null else preservedPayload.targetBookmarkNumberExpression,
                  openBookmarkInNewTab = if (actionType == RecordedActionType.OPEN_BOOKMARK) openBookmarkNewTab else preservedPayload.openBookmarkInNewTab,
                  downloadDecision = if (actionType == RecordedActionType.DOWNLOAD_CONFIRM) downloadDecision.name else preservedPayload.downloadDecision,
                  downloadFilenamePattern = if (actionType == RecordedActionType.DOWNLOAD_CONFIRM) downloadFilenamePattern.trim().takeIf { it.isNotBlank() } else preservedPayload.downloadFilenamePattern,
                  downloadAcknowledgeDanger = if (actionType == RecordedActionType.DOWNLOAD_CONFIRM) downloadAckDanger else preservedPayload.downloadAcknowledgeDanger,
                  dialogType = if (actionType == RecordedActionType.DIALOG_RESPONSE) dialogType else preservedPayload.dialogType,
                  dialogDecision = if (actionType == RecordedActionType.DIALOG_RESPONSE) dialogDecision.name else preservedPayload.dialogDecision,
                  dialogPromptText = if (actionType == RecordedActionType.DIALOG_RESPONSE) dialogPromptText.takeIf { it.isNotBlank() } else preservedPayload.dialogPromptText,
                  dialogMessageContains = if (actionType == RecordedActionType.DIALOG_RESPONSE) dialogMessageContains.trim().takeIf { it.isNotBlank() } else preservedPayload.dialogMessageContains,
                  permissionDecision = if (actionType == RecordedActionType.PERMISSION_RESPONSE) permissionDecision.name else preservedPayload.permissionDecision,
                  permissionTypes = if (actionType == RecordedActionType.PERMISSION_RESPONSE) {
                    permissionTypesInput.split(",").map { it.trim() }.filter { it.isNotBlank() }
                  } else preservedPayload.permissionTypes,
                  uploadVaultId = if (actionType == RecordedActionType.UPLOAD_FROM_VAULT) uploadVaultId.trim().takeIf { it.isNotBlank() } else preservedPayload.uploadVaultId,
                  uploadVaultName = if (actionType == RecordedActionType.UPLOAD_FROM_VAULT) uploadVaultName.trim().takeIf { it.isNotBlank() } else preservedPayload.uploadVaultName,
                  uploadSelectionMode = if (actionType == RecordedActionType.UPLOAD_FROM_VAULT) uploadSelectionMode.name else preservedPayload.uploadSelectionMode,
                  uploadFilePattern = if (actionType == RecordedActionType.UPLOAD_FROM_VAULT) uploadFilePattern.trim().takeIf { it.isNotBlank() } else preservedPayload.uploadFilePattern,
                  uploadMaxFiles = if (actionType == RecordedActionType.UPLOAD_FROM_VAULT) (uploadMaxFilesInput.toIntOrNull() ?: 1).coerceIn(1, 20) else preservedPayload.uploadMaxFiles,
                  browserActionType = if (actionType == RecordedActionType.BROWSER_ACTION) browserActionType.name else preservedPayload.browserActionType,
                  userAgentMode = if (actionType == RecordedActionType.BROWSER_ACTION && browserActionType == BrowserNavigationActionType.SET_USER_AGENT) {
                    userAgentMode
                  } else if (actionType == RecordedActionType.BROWSER_ACTION) null else preservedPayload.userAgentMode,
                  navigateUrl = when (actionType) {
                    RecordedActionType.NAVIGATE_URL -> resolvedNavUrl
                    RecordedActionType.SWITCH_PROFILE, RecordedActionType.SWITCH_TAB -> resolvedSwitchPostUrl
                    else -> preservedPayload.navigateUrl
                  },
                  conditionExpressionJson = inlineCondJson,
                  conditionSummary = inlineCondSummary,
                  conditionErrorPolicy = activeStepCondition?.errorPolicy?.name,
                  waitConditionConfigJson = encodedWaitJson,
                  recoveryPolicyConfigJson = encodedRecoveryJson,
                )
                val cfg = WorkflowNodeConfig.ActionConfig(
                  sourceRecordingId = selectedRecordingId,
                  sourceActionId = selectedActionId,
                  actionType = actionType,
                  description = actionDescription.ifBlank { displayName },
                  target = updatedTarget,
                  payload = updatedPayload,
                  runCondition = activeStepCondition,
                )
                onSave(displayName, notes, enabled, cfg, selectedRecordingId, selectedActionId, null, null, selectedNodeType)
              }
              WorkflowNodeType.CONDITION -> {
                val formatted = branchConditionDef.copy(
                  summary = ConditionExpressionParser.formatSummary(branchConditionDef.root),
                )
                val label = displayName.trim().ifBlank { "Condition" }
                val cfg = WorkflowNodeConfig.ConditionConfig(
                  conditionDefinition = formatted,
                  label = label,
                )
                onSave(label, notes, true, cfg, null, null, null, null, selectedNodeType)
              }
              WorkflowNodeType.EXTRACTION -> {
                val chosenExt = availableExtractions.firstOrNull { it.id == selectedExtId }
                val cfg = WorkflowNodeConfig.ExtractionConfig(
                  extractionDefinitionId = selectedExtId.trim(),
                  extractionDefinitionName = chosenExt?.name.orEmpty(),
                  outputVariableName = extOutputVar.trim(),
                  failurePolicy = extFailurePolicy,
                  runCondition = activeStepCondition,
                )
                onSave(displayName, notes, enabled, cfg, null, null, selectedExtId.trim().takeIf { it.isNotBlank() }, null, selectedNodeType)
              }
              WorkflowNodeType.VARIABLE -> {
                val cfg = WorkflowNodeConfig.VariableConfig(
                  operation = varOperation,
                  variableName = varName.trim(),
                  valueExpression = varValueExpr,
                  dataType = varDataType,
                  incrementBy = varIncrementBy.trim().ifEmpty { "1" },
                  sourceVariablePath = varSourcePath.trim(),
                  runCondition = activeStepCondition,
                )
                onSave(displayName, notes, enabled, cfg, null, null, null, null, selectedNodeType)
              }
              WorkflowNodeType.SCRIPT -> {
                val chosen = availableScripts.firstOrNull { it.id == selectedScriptId }
                val inputs = scriptInputsText.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                val cfg = WorkflowNodeConfig.ScriptConfig(
                  scriptId = selectedScriptId.trim(),
                  scriptName = boundScriptName.ifBlank { chosen?.name.orEmpty() },
                  boundRevision = boundScriptRev,
                  boundFingerprint = boundScriptFp.ifBlank { chosen?.sourceFingerprint.orEmpty() },
                  inputVariables = inputs,
                  outputMappings = scriptOutputMappings,
                  failurePolicy = scriptFailurePolicy,
                  runCondition = activeStepCondition,
                )
                onSave(displayName, notes, enabled, cfg, null, null, null, selectedScriptId.trim().takeIf { it.isNotBlank() }, selectedNodeType)
              }
              WorkflowNodeType.END -> {
                onSave(displayName, notes, true, WorkflowNodeConfig.EndConfig(summary = endSummary), null, null, null, null, selectedNodeType)
              }
              WorkflowNodeType.NOTE -> {
                onSave(displayName, notes, true, WorkflowNodeConfig.NoteConfig(text = noteText), null, null, null, null, selectedNodeType)
              }
              WorkflowNodeType.START -> {
                val rawStart = startUrlInput.trim()
                val resolvedStartUrl = if (rawStart.isBlank()) {
                  ""
                } else {
                  UrlNormalizer.normalizeStartUrl(rawStart) ?: rawStart
                }
                onSave(displayName, notes, true, WorkflowNodeConfig.StartConfig(startUrl = resolvedStartUrl), null, null, null, null, WorkflowNodeType.START)
              }
            }
            onClose()
          },
          modifier = Modifier.testTag("workflow_node_config_save_button"),
        ) {
          Text("Apply Changes")
        }
      }
    }
  }

  if (showStepConditionSheet) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = { showStepConditionSheet = false },
      sheetState = sheetState,
    ) {
      ConditionBuilderSheetContent(
        mode = if (stepRunConditionDef == null) ConditionBuilderMode.CREATE_IF else ConditionBuilderMode.EDIT_CONDITION,
        initialDefinition = stepRunConditionDef,
        availableVariables = availableVariables,
        onSave = { def, _ ->
          stepRunConditionDef = def
          stepRunConditionEnabled = true
          showStepConditionSheet = false
        },
        onClose = { showStepConditionSheet = false },
      )
    }
  }

  if (showBranchConditionSheet) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = { showBranchConditionSheet = false },
      sheetState = sheetState,
    ) {
      ConditionBuilderSheetContent(
        mode = ConditionBuilderMode.EDIT_CONDITION,
        initialDefinition = branchConditionDef,
        initialDescription = displayName,
        availableVariables = availableVariables,
        onSave = { def, updatedDesc ->
          branchConditionDef = def
          updatedDesc?.trim()?.takeIf { it.isNotBlank() }?.let { displayName = it }
          showBranchConditionSheet = false
        },
        onClose = { showBranchConditionSheet = false },
      )
    }
  }
}

private fun defaultWorkflowStepCondition(
  availableVariables: List<AvailableConditionVariableHint>,
): ConditionDefinition {
  val firstVar = availableVariables.firstOrNull()
  val root = ConditionNode.Group(
    operator = LogicalOperator.AND,
    children = listOf(
      if (firstVar != null) {
        val varType = firstVar.valueType
        val defaultOp = when (varType) {
          ConditionValueType.BOOLEAN -> ConditionOperator.IS_TRUE
          ConditionValueType.NUMBER -> ConditionOperator.GREATER_THAN
          else -> ConditionOperator.IS_NOT_EMPTY
        }
        ConditionNode.Comparison(
          left = ConditionOperand(
            operandType = ConditionOperandType.VARIABLE_REFERENCE,
            variablePath = firstVar.name,
            expectedValueType = varType,
          ),
          operator = defaultOp,
          right = if (defaultOp.requiresRightOperand) {
            ConditionOperand(
              operandType = ConditionOperandType.LITERAL_NUMBER,
              literalValue = "0",
              expectedValueType = ConditionValueType.NUMBER,
            )
          } else {
            null
          },
        )
      } else {
        ConditionNode.Comparison(
          left = ConditionOperand(
            operandType = ConditionOperandType.INTERNET_CONNECTION,
            expectedValueType = ConditionValueType.BOOLEAN,
          ),
          operator = ConditionOperator.IS_TRUE,
        )
      }
    ),
  )
  return ConditionDefinition(
    schemaVersion = ConditionDefinition.CURRENT_SCHEMA_VERSION,
    root = root,
    summary = ConditionExpressionParser.formatSummary(root),
  )
}
