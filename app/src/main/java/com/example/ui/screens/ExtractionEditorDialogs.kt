package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Preview
import androidx.compose.material.icons.rounded.WarningAmber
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import com.uab.extraction.ApprovedHtmlMetadataKey
import com.uab.extraction.CollectionExtractionConfig
import com.uab.extraction.ExtractionDataType
import com.uab.extraction.ExtractionDefinition
import com.uab.extraction.ExtractionFailurePolicy
import com.uab.extraction.ExtractionFieldDefinition
import com.uab.extraction.ExtractionMethod
import com.uab.extraction.ExtractionRunResult
import com.uab.extraction.ExtractionRunStatus
import com.uab.extraction.FieldPreviewResult
import com.uab.extraction.TextNormalizationRules
import com.uab.inspector.SelectorType
import com.uab.recorder.SerializedSelector
import java.text.DateFormat
import java.util.Date
import java.util.UUID

@Composable
fun ExtractionDefinitionEditorSheetContent(
  initial: ExtractionDefinition,
  livePreview: FieldPreviewResult?,
  isOnWebPage: Boolean,
  onPreviewField: (ExtractionFieldDefinition) -> Unit,
  onSave: (ExtractionDefinition) -> Unit,
  onCancel: () -> Unit,
) {
  var nameInput by remember(initial.id) { mutableStateOf(initial.name) }
  var descInput by remember(initial.id) { mutableStateOf(initial.description) }
  var domainInput by remember(initial.id) { mutableStateOf(initial.targetDomain) }
  var urlPatternInput by remember(initial.id) { mutableStateOf(initial.targetUrlPattern) }
  var outputVarInput by remember(initial.id) { mutableStateOf(initial.outputVariableName) }
  var isCollection by remember(initial.id) { mutableStateOf(initial.isCollection) }
  var containerSelectorInput by remember(initial.id) {
    mutableStateOf(initial.collectionConfig?.itemContainerSelector?.value.orEmpty())
  }
  var containerSelectorType by remember(initial.id) {
    val raw = initial.collectionConfig?.itemContainerSelector?.type
    mutableStateOf(if (raw == SelectorType.XPATH.name) SelectorType.XPATH else SelectorType.CSS)
  }
  var maxRecordsInput by remember(initial.id) {
    mutableStateOf((initial.collectionConfig?.maxRecords ?: CollectionExtractionConfig.DEFAULT_MAX_RECORDS).toString())
  }
  var skipEmptyRecords by remember(initial.id) {
    mutableStateOf(initial.collectionConfig?.skipEmptyRecords ?: true)
  }
  var detectPagination by remember(initial.id) {
    mutableStateOf(initial.collectionConfig?.detectPaginationMetadata ?: false)
  }
  var failurePolicy by remember(initial.id) { mutableStateOf(initial.failurePolicy) }

  val fieldsState = remember(initial.id) {
    mutableStateListOf<ExtractionFieldDefinition>().apply { addAll(initial.fields) }
  }
  var editingField by remember { mutableStateOf<ExtractionFieldDefinition?>(null) }
  var addingNewField by remember { mutableStateOf(false) }

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp)
      .padding(bottom = 24.dp)
      .testTag("extraction_definition_editor_sheet"),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = stringResource(
          if (initial.name.isBlank()) R.string.extraction_new_definition else R.string.extraction_edit_definition
        ),
        style = MaterialTheme.typography.titleLarge,
      )
      TextButton(onClick = onCancel) { Text("Cancel") }
    }

    LazyColumn(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f, fill = false),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      item {
        OutlinedTextField(
          value = nameInput,
          onValueChange = { nameInput = it },
          label = { Text("Definition Name") },
          placeholder = { Text("e.g. Product Catalog Cards") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("extraction_def_name_input"),
        )
      }

      item {
        OutlinedTextField(
          value = outputVarInput,
          onValueChange = { outputVarInput = it },
          label = { Text("Output Variable Name (optional, e.g. products)") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("extraction_def_var_input"),
        )
      }

      item {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedTextField(
            value = domainInput,
            onValueChange = { domainInput = it },
            label = { Text("Target Domain (optional)") },
            singleLine = true,
            modifier = Modifier.weight(1f),
          )
          OutlinedTextField(
            value = urlPatternInput,
            onValueChange = { urlPatternInput = it },
            label = { Text("URL Pattern (optional)") },
            singleLine = true,
            modifier = Modifier.weight(1f),
          )
        }
      }

      item {
        Text("Failure Policy", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          ExtractionFailurePolicy.entries.forEach { pol ->
            FilterChip(
              selected = failurePolicy == pol,
              onClick = { failurePolicy = pol },
              label = { Text(pol.displayName) },
              modifier = Modifier.testTag("extraction_policy_${pol.name}"),
            )
          }
        }
      }

      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
          modifier = Modifier.fillMaxWidth(),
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
                Text("Repeated Collection Mode", style = MaterialTheme.typography.titleSmall)
                Text(
                  text = "Extract bounded items from a container selector on current page only.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Switch(
                checked = isCollection,
                onCheckedChange = { isCollection = it },
                modifier = Modifier.testTag("extraction_collection_switch"),
              )
            }

            if (isCollection) {
              OutlinedTextField(
                value = containerSelectorInput,
                onValueChange = { containerSelectorInput = it },
                label = { Text("Item Container Selector (e.g. .product-card)") },
                singleLine = true,
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("extraction_container_selector_input"),
              )
              Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                FilterChip(
                  selected = containerSelectorType == SelectorType.CSS,
                  onClick = { containerSelectorType = SelectorType.CSS },
                  label = { Text("CSS") },
                )
                FilterChip(
                  selected = containerSelectorType == SelectorType.XPATH,
                  onClick = { containerSelectorType = SelectorType.XPATH },
                  label = { Text("XPath") },
                )
                OutlinedTextField(
                  value = maxRecordsInput,
                  onValueChange = { maxRecordsInput = it.filter(Char::isDigit) },
                  label = { Text("Max Records (1–500)") },
                  singleLine = true,
                  modifier = Modifier
                    .weight(1f)
                    .testTag("extraction_max_records_input"),
                )
              }
              Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = skipEmptyRecords, onCheckedChange = { skipEmptyRecords = it })
                Text("Skip empty records", style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.width(8.dp))
                Checkbox(checked = detectPagination, onCheckedChange = { detectPagination = it })
                Text("Report next-page metadata", style = MaterialTheme.typography.bodySmall)
              }
            }
          }
        }
      }

      if (livePreview != null) {
        item {
          FieldPreviewBanner(preview = livePreview)
        }
      }

      item {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text("Fields (${fieldsState.size})", style = MaterialTheme.typography.titleMedium)
          OutlinedButton(
            onClick = { addingNewField = true },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("extraction_add_field_button"),
          ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("Add Field")
          }
        }
      }

      items(fieldsState, key = { it.id }) { field ->
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("extraction_field_card_${field.fieldName}"),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                text = "${field.fieldName} • ${field.dataType.displayName} • ${field.extractionMethod.displayName}" +
                  if (field.isRequired) " (Required)" else "",
                style = MaterialTheme.typography.labelMedium,
              )
              Text(
                text = field.targetSelector?.value
                  ?: field.attributeOrPropertyName
                  ?: "Document metadata",
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            IconButton(
              onClick = { onPreviewField(field) },
              enabled = isOnWebPage,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("preview_field_${field.fieldName}"),
            ) {
              Icon(Icons.Rounded.Preview, contentDescription = stringResource(R.string.extraction_preview_field))
            }
            IconButton(
              onClick = { editingField = field },
              modifier = Modifier.minimumInteractiveComponentSize(),
            ) {
              Icon(Icons.Rounded.Edit, contentDescription = "Edit field")
            }
            IconButton(
              onClick = { fieldsState.remove(field) },
              modifier = Modifier.minimumInteractiveComponentSize(),
            ) {
              Icon(Icons.Rounded.Delete, contentDescription = "Remove field", tint = MaterialTheme.colorScheme.error)
            }
          }
        }
      }
    }

    HorizontalDivider()

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.End,
    ) {
      Button(
        onClick = {
          val maxRec = (maxRecordsInput.toIntOrNull() ?: CollectionExtractionConfig.DEFAULT_MAX_RECORDS)
            .coerceIn(CollectionExtractionConfig.MIN_MAX_RECORDS, CollectionExtractionConfig.ABSOLUTE_MAX_RECORDS)
          val colConfig = if (isCollection) {
            CollectionExtractionConfig(
              itemContainerSelector = SerializedSelector(
                type = containerSelectorType.name,
                value = containerSelectorInput.trim(),
              ),
              maxRecords = maxRec,
              skipEmptyRecords = skipEmptyRecords,
              detectPaginationMetadata = detectPagination,
            )
          } else {
            null
          }
          onSave(
            initial.copy(
              name = nameInput.trim(),
              description = descInput.trim(),
              targetDomain = domainInput.trim(),
              targetUrlPattern = urlPatternInput.trim(),
              outputVariableName = outputVarInput.trim(),
              isCollection = isCollection,
              collectionConfig = colConfig,
              failurePolicy = failurePolicy,
              fields = fieldsState.toList(),
            )
          )
        },
        enabled = nameInput.isNotBlank() && fieldsState.isNotEmpty(),
        modifier = Modifier
          .fillMaxWidth()
          .minimumInteractiveComponentSize()
          .testTag("extraction_def_save_button"),
      ) {
        Text("Save Extraction Definition")
      }
    }
  }

  if (addingNewField) {
    FieldEditorDialog(
      existing = null,
      isOnWebPage = isOnWebPage,
      livePreview = livePreview,
      onPreview = onPreviewField,
      onDismiss = { addingNewField = false },
      onConfirm = { newField ->
        fieldsState.add(newField.copy(orderIndex = fieldsState.size))
        addingNewField = false
      },
    )
  }

  editingField?.let { target ->
    FieldEditorDialog(
      existing = target,
      isOnWebPage = isOnWebPage,
      livePreview = livePreview,
      onPreview = onPreviewField,
      onDismiss = { editingField = null },
      onConfirm = { updated ->
        val idx = fieldsState.indexOfFirst { it.id == updated.id }
        if (idx >= 0) fieldsState[idx] = updated
        editingField = null
      },
    )
  }
}

@Composable
private fun FieldPreviewBanner(preview: FieldPreviewResult) {
  val bg = when {
    preview.isSensitiveBlocked || !preview.matched -> MaterialTheme.colorScheme.errorContainer
    preview.isAmbiguous -> MaterialTheme.colorScheme.tertiaryContainer
    else -> MaterialTheme.colorScheme.secondaryContainer
  }
  val fg = when {
    preview.isSensitiveBlocked || !preview.matched -> MaterialTheme.colorScheme.onErrorContainer
    preview.isAmbiguous -> MaterialTheme.colorScheme.onTertiaryContainer
    else -> MaterialTheme.colorScheme.onSecondaryContainer
  }
  Surface(
    shape = MaterialTheme.shapes.small,
    color = bg,
    modifier = Modifier
      .fillMaxWidth()
      .testTag("field_preview_result_banner"),
  ) {
    Column(
      modifier = Modifier.padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (preview.isAmbiguous || !preview.matched) {
          Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        }
        Text(
          text = "Live Preview (${preview.fieldName}): matches=${preview.matchCount}" +
            if (preview.isAmbiguous) " • AMBIGUOUS" else "",
          style = MaterialTheme.typography.labelMedium,
          color = fg,
        )
      }
      if (!preview.errorMessage.isNullOrBlank()) {
        Text(text = preview.errorMessage!!, style = MaterialTheme.typography.bodySmall, color = fg)
      } else {
        Text(
          text = "Typed JSON: ${preview.typedValueJson ?: preview.normalizedValue ?: "(empty)"}",
          style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
          color = fg,
          maxLines = 3,
          overflow = TextOverflow.Ellipsis,
        )
      }
      preview.warningMessage?.let { warn ->
        Text(text = warn, style = MaterialTheme.typography.labelSmall, color = fg)
      }
    }
  }
}

@Composable
private fun FieldEditorDialog(
  existing: ExtractionFieldDefinition?,
  isOnWebPage: Boolean,
  livePreview: FieldPreviewResult?,
  onPreview: (ExtractionFieldDefinition) -> Unit,
  onDismiss: () -> Unit,
  onConfirm: (ExtractionFieldDefinition) -> Unit,
) {
  var fieldName by remember(existing) { mutableStateOf(existing?.fieldName ?: "") }
  var label by remember(existing) { mutableStateOf(existing?.label ?: "") }
  var dataType by remember(existing) { mutableStateOf(existing?.dataType ?: ExtractionDataType.STRING) }
  var method by remember(existing) { mutableStateOf(existing?.extractionMethod ?: ExtractionMethod.TEXT_CONTENT) }
  var attrOrKey by remember(existing) { mutableStateOf(existing?.attributeOrPropertyName ?: "") }
  var selectorValue by remember(existing) { mutableStateOf(existing?.targetSelector?.value ?: "") }
  var selectorType by remember(existing) {
    val raw = existing?.targetSelector?.type
    mutableStateOf(if (raw == SelectorType.XPATH.name) SelectorType.XPATH else SelectorType.CSS)
  }
  var isRequired by remember(existing) { mutableStateOf(existing?.isRequired ?: false) }
  var stripCurrency by remember(existing) {
    mutableStateOf(existing?.normalizationRules?.stripCurrencySymbols ?: false)
  }

  fun buildCandidate(): ExtractionFieldDefinition = ExtractionFieldDefinition(
    id = existing?.id ?: UUID.randomUUID().toString(),
    fieldName = fieldName.trim(),
    label = label.trim(),
    dataType = dataType,
    extractionMethod = method,
    attributeOrPropertyName = attrOrKey.trim().takeIf { it.isNotBlank() },
    targetSelector = selectorValue.trim().takeIf { it.isNotBlank() }?.let {
      SerializedSelector(type = selectorType.name, value = it)
    },
    alternativeSelectors = existing?.alternativeSelectors ?: emptyList(),
    isRequired = isRequired,
    normalizationRules = TextNormalizationRules(
      trim = true,
      collapseWhitespace = true,
      stripCurrencySymbols = stripCurrency,
    ),
    orderIndex = existing?.orderIndex ?: 0,
  )

  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.testTag("field_editor_dialog"),
    title = { Text(if (existing == null) "Add Extraction Field" else "Edit Field") },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 440.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OutlinedTextField(
          value = fieldName,
          onValueChange = { fieldName = it },
          label = { Text("Field Key (e.g. price)") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("field_name_input"),
        )
        OutlinedTextField(
          value = label,
          onValueChange = { label = it },
          label = { Text("Display Label (optional)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        Text("Data Type", style = MaterialTheme.typography.labelMedium)
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          ExtractionDataType.entries.forEach { t ->
            FilterChip(
              selected = dataType == t,
              onClick = { dataType = t },
              label = { Text(t.displayName) },
            )
          }
        }
        Text("Extraction Method", style = MaterialTheme.typography.labelMedium)
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          ExtractionMethod.entries.forEach { m ->
            FilterChip(
              selected = method == m,
              onClick = {
                method = m
                if (m == ExtractionMethod.HTML_METADATA && attrOrKey.isBlank()) {
                  attrOrKey = ApprovedHtmlMetadataKey.TITLE.key
                }
              },
              label = { Text(m.displayName) },
            )
          }
        }
        if (method == ExtractionMethod.HTML_METADATA) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            ApprovedHtmlMetadataKey.entries.forEach { k ->
              FilterChip(
                selected = attrOrKey == k.key,
                onClick = { attrOrKey = k.key },
                label = { Text(k.key) },
              )
            }
          }
        } else if (method.requiresAttributeOrKey) {
          OutlinedTextField(
            value = attrOrKey,
            onValueChange = { attrOrKey = it },
            label = { Text("Attribute / Property Name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
          )
        }
        if (method != ExtractionMethod.HTML_METADATA) {
          OutlinedTextField(
            value = selectorValue,
            onValueChange = { selectorValue = it },
            label = { Text("CSS or XPath Selector") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("field_selector_input"),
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
        Row(verticalAlignment = Alignment.CenterVertically) {
          Checkbox(checked = isRequired, onCheckedChange = { isRequired = it })
          Text("Required field", style = MaterialTheme.typography.bodySmall)
          Spacer(modifier = Modifier.width(8.dp))
          Checkbox(checked = stripCurrency, onCheckedChange = { stripCurrency = it })
          Text("Strip currency ($/€)", style = MaterialTheme.typography.bodySmall)
        }
        if (livePreview != null && livePreview.fieldName == fieldName.trim()) {
          FieldPreviewBanner(preview = livePreview)
        }
      }
    },
    confirmButton = {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (isOnWebPage) {
          OutlinedButton(
            onClick = { onPreview(buildCandidate()) },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("field_dialog_preview_button"),
          ) {
            Text("Preview")
          }
        }
        Button(
          onClick = { onConfirm(buildCandidate()) },
          enabled = fieldName.isNotBlank(),
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("field_dialog_confirm_button"),
        ) {
          Text("Save Field")
        }
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}

@Composable
fun ExtractionRunDetailSheetContent(
  run: ExtractionRunResult,
  onExportJson: () -> Unit,
  onExportCsv: () -> Unit,
  onClose: () -> Unit,
) {
  val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp)
      .padding(bottom = 24.dp)
      .testTag("extraction_run_detail_sheet"),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(text = run.definitionName, style = MaterialTheme.typography.titleLarge)
        Text(
          text = "${run.status.displayName} • ${run.recordCount} record(s) • ${run.durationMillis}ms • ${fmt.format(Date(run.createdAtMillis))}",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      TextButton(onClick = onClose) { Text("Close") }
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Button(
        onClick = onExportJson,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        modifier = Modifier
          .weight(1f)
          .minimumInteractiveComponentSize()
          .testTag("export_json_button"),
      ) {
        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(stringResource(R.string.extraction_export_json))
      }
      OutlinedButton(
        onClick = onExportCsv,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        modifier = Modifier
          .weight(1f)
          .minimumInteractiveComponentSize()
          .testTag("export_csv_button"),
      ) {
        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(stringResource(R.string.extraction_export_csv))
      }
    }

    LazyColumn(
      modifier = Modifier
        .fillMaxWidth()
        .heightIn(max = 380.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      run.paginationMetadata?.takeIf { it.hasNextPageIndicator }?.let { pg ->
        item {
          Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text = "Pagination detected on page: ${pg.nextPageLabel ?: "Next page link present"} (UAB does not auto-navigate).",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSecondaryContainer,
              modifier = Modifier.padding(10.dp),
            )
          }
        }
      }

      if (run.fieldErrors.isNotEmpty()) {
        item {
          Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text(
                text = "Field Errors (${run.fieldErrors.size})",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
              )
              run.fieldErrors.take(10).forEach { err ->
                Text(
                  text = "• ${err.fieldName}${err.recordIndex?.let { " [$it]" } ?: ""}: ${err.message}",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onErrorContainer,
                )
              }
            }
          }
        }
      }

      if (run.warnings.isNotEmpty()) {
        item {
          Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.tertiaryContainer,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text(
                text = "Warnings (${run.warnings.size})",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
              )
              run.warnings.take(10).forEach { w ->
                Text(
                  text = "• ${w.message}",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
              }
            }
          }
        }
      }

      item {
        Text("Structured Output", style = MaterialTheme.typography.titleSmall)
        Spacer(modifier = Modifier.height(4.dp))
        Surface(
          shape = MaterialTheme.shapes.small,
          color = MaterialTheme.colorScheme.surfaceContainer,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = run.structuredDataJson,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            modifier = Modifier
              .padding(10.dp)
              .testTag("extraction_run_json_preview"),
          )
        }
      }

      if (run.recordsJson.isNotEmpty()) {
        item {
          Text("Individual Records (${run.recordsJson.size})", style = MaterialTheme.typography.titleSmall)
        }
        items(run.recordsJson.indices.toList()) { idx ->
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text = "#${idx + 1}: ${run.recordsJson[idx]}",
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
              modifier = Modifier.padding(8.dp),
            )
          }
        }
      }
    }
  }
}

@Composable
fun ExtractionRunStatusBadge(status: ExtractionRunStatus) {
  val (bg, fg) = when (status) {
    ExtractionRunStatus.COMPLETED -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    ExtractionRunStatus.PARTIALLY_COMPLETED -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    ExtractionRunStatus.FAILED -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    ExtractionRunStatus.CANCELLED -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
  }
  Surface(shape = RoundedCornerShape(6.dp), color = bg) {
    Text(
      text = status.displayName,
      style = MaterialTheme.typography.labelSmall,
      color = fg,
      modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
    )
  }
}
