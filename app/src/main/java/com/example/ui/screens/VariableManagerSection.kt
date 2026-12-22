package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.example.R
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.ExtractionUiState
import com.uab.extraction.UabVariable
import com.uab.extraction.VariableDataType

@Composable
fun VariableManagerSection(
  uiState: ExtractionUiState,
  onSaveUserVariable: (
    existingId: String?,
    name: String,
    valueJson: String,
    dataType: VariableDataType,
    profileScoped: Boolean,
    description: String,
  ) -> Unit,
  onDeleteVariable: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  var editingVar by remember { mutableStateOf<UabVariable?>(null) }
  var showCreateDialog by remember { mutableStateOf(false) }
  var pendingDeleteVar by remember { mutableStateOf<UabVariable?>(null) }

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .testTag("variable_manager_list"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    item {
      Row(
        modifier = Modifier
          .widthIn(max = 760.dp)
          .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.variables_user_defined_title),
            style = MaterialTheme.typography.titleMedium,
          )
          Text(
            text = "Reference in steps as {{name}} or {{record.field}} / {{items[0].title}}.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Button(
          onClick = { showCreateDialog = true },
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("variables_new_button"),
        ) {
          Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text(stringResource(R.string.variables_new_button))
        }
      }
    }

    if (!uiState.activeExecutionId.isNullOrBlank()) {
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f)),
          modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth()
            .testTag("active_execution_variables_card"),
        ) {
          Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.size(16.dp),
              )
              Text(
                text = "${stringResource(R.string.variables_active_execution_title)} (${uiState.activeExecutionVariables.size})",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
              )
            }
            if (uiState.activeExecutionVariables.isEmpty()) {
              Text(
                text = "Execution ${uiState.activeExecutionId.take(8)} active — temporary extracted variables appear here during execution and clean up automatically when finished.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
              )
            } else {
              uiState.activeExecutionVariables.forEach { v ->
                Surface(
                  shape = MaterialTheme.shapes.small,
                  color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Column(modifier = Modifier.padding(8.dp)) {
                    Text(
                      text = "{{${v.name}}} • ${v.dataType.displayName} (${v.scope.displayName})",
                      style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                      ),
                    )
                    Text(
                      text = v.valueJson,
                      style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                }
              }
            }
          }
        }
      }
    }

    if (uiState.userVariables.isEmpty()) {
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
          modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth()
            .testTag("variables_empty_state"),
        ) {
          Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            Icon(
              imageVector = Icons.Rounded.DataObject,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(28.dp),
            )
            Text(
              text = stringResource(R.string.extraction_empty_variables),
              style = MaterialTheme.typography.titleMedium,
            )
            Text(
              text = stringResource(R.string.extraction_empty_variables_desc),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    } else {
      items(uiState.userVariables, key = { it.id }) { variable ->
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)),
          modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth()
            .testTag("variable_card_${variable.id}"),
        ) {
          Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
              ) {
                Surface(
                  shape = RoundedCornerShape(6.dp),
                  color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                  Text(
                    text = "{{${variable.name}}}",
                    style = MaterialTheme.typography.labelMedium.copy(
                      fontFamily = JetBrainsMonoFontFamily,
                      fontWeight = FontWeight.Bold,
                    ),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                  )
                }
                Surface(
                  shape = RoundedCornerShape(6.dp),
                  color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                  Text(
                    text = variable.dataType.displayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                  )
                }
                Text(
                  text = if (variable.profileId == null) "Global" else "Profile",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Row {
                IconButton(
                  onClick = { editingVar = variable },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("variable_edit_${variable.id}"),
                ) {
                  Icon(Icons.Rounded.Edit, contentDescription = "Edit variable")
                }
                IconButton(
                  onClick = { pendingDeleteVar = variable },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("variable_delete_${variable.id}"),
                ) {
                  Icon(
                    Icons.Rounded.Delete,
                    contentDescription = "Delete variable",
                    tint = MaterialTheme.colorScheme.error,
                  )
                }
              }
            }

            if (variable.description.isNotBlank()) {
              Text(
                text = variable.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }

            Surface(
              shape = MaterialTheme.shapes.small,
              color = MaterialTheme.colorScheme.surfaceContainer,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                text = variable.valueJson,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(8.dp),
              )
            }
          }
        }
      }
    }
  }

  if (showCreateDialog) {
    VariableEditorDialog(
      existing = null,
      activeProfileName = uiState.activeProfileName,
      onDismiss = { showCreateDialog = false },
      onSave = { name, valJson, type, profileScoped, desc ->
        onSaveUserVariable(null, name, valJson, type, profileScoped, desc)
        showCreateDialog = false
      },
    )
  }

  editingVar?.let { current ->
    VariableEditorDialog(
      existing = current,
      activeProfileName = uiState.activeProfileName,
      onDismiss = { editingVar = null },
      onSave = { name, valJson, type, profileScoped, desc ->
        onSaveUserVariable(current.id, name, valJson, type, profileScoped, desc)
        editingVar = null
      },
    )
  }

  pendingDeleteVar?.let { target ->
    AlertDialog(
      onDismissRequest = { pendingDeleteVar = null },
      title = { Text("Delete Variable?") },
      text = { Text("Remove user-defined variable {{${target.name}}} permanently?") },
      confirmButton = {
        Button(
          onClick = {
            onDeleteVariable(target.id)
            pendingDeleteVar = null
          },
          modifier = Modifier.testTag("variable_confirm_delete_button"),
        ) {
          Text("Delete")
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingDeleteVar = null }) { Text("Cancel") }
      },
    )
  }
}

@Composable
private fun VariableEditorDialog(
  existing: UabVariable?,
  activeProfileName: String,
  onDismiss: () -> Unit,
  onSave: (
    name: String,
    valueJson: String,
    dataType: VariableDataType,
    profileScoped: Boolean,
    description: String,
  ) -> Unit,
) {
  var nameInput by remember(existing) { mutableStateOf(existing?.name ?: "") }
  var dataType by remember(existing) { mutableStateOf(existing?.dataType ?: VariableDataType.STRING) }
  var valueInput by remember(existing) {
    val raw = existing?.valueJson.orEmpty()
    val display = if (existing?.dataType == VariableDataType.STRING && raw.startsWith("\"") && raw.endsWith("\"") && raw.length >= 2) {
      raw.substring(1, raw.length - 1)
    } else {
      raw
    }
    mutableStateOf(display)
  }
  var profileScoped by remember(existing) { mutableStateOf(existing?.profileId != null) }
  var descInput by remember(existing) { mutableStateOf(existing?.description ?: "") }

  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.testTag("variable_editor_dialog"),
    title = {
      Text(
        stringResource(
          if (existing == null) R.string.variables_create_title else R.string.variables_edit_title
        )
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = nameInput,
          onValueChange = { nameInput = it },
          label = { Text("Variable Name (e.g. search_term)") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("variable_name_input"),
        )
        Text("Data Type", style = MaterialTheme.typography.labelMedium)
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          VariableDataType.entries.forEach { t ->
            FilterChip(
              selected = dataType == t,
              onClick = { dataType = t },
              label = { Text(t.displayName) },
              modifier = Modifier.testTag("variable_type_${t.name}"),
            )
          }
        }
        OutlinedTextField(
          value = valueInput,
          onValueChange = { valueInput = it },
          label = {
            Text(
              when (dataType) {
                VariableDataType.STRING -> "Text Value"
                VariableDataType.NUMBER -> "Numeric Value (e.g. 42.5)"
                VariableDataType.BOOLEAN -> "Boolean (true or false)"
                VariableDataType.OBJECT -> "JSON Object (e.g. {\"key\":\"val\"})"
                VariableDataType.ARRAY -> "JSON Array (e.g. [\"a\",\"b\"])"
                VariableDataType.NULL -> "Null (leave empty or type null)"
              }
            )
          },
          maxLines = 4,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("variable_value_input"),
        )
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Checkbox(
            checked = profileScoped,
            onCheckedChange = { profileScoped = it },
            modifier = Modifier.testTag("variable_profile_scope_checkbox"),
          )
          Text(
            text = "Scope to active profile ($activeProfileName)",
            style = MaterialTheme.typography.bodySmall,
          )
        }
        OutlinedTextField(
          value = descInput,
          onValueChange = { descInput = it },
          label = { Text("Description (optional)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        Surface(
          shape = MaterialTheme.shapes.small,
          color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(Icons.Rounded.Shield, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(
              text = "Credentials, tokens, OTP codes, and payment secrets are rejected.",
              style = MaterialTheme.typography.labelSmall,
            )
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onSave(nameInput, valueInput, dataType, profileScoped, descInput) },
        enabled = nameInput.isNotBlank(),
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("variable_save_button"),
      ) {
        Text("Save")
      }
    },
    dismissButton = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.minimumInteractiveComponentSize(),
      ) {
        Text("Cancel")
      }
    },
  )
}
