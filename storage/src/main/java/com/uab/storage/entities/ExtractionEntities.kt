package com.uab.storage.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "extraction_definitions",
  indices = [
    Index(value = ["profileId"]),
    Index(value = ["updatedAtMillis"]),
    Index(value = ["targetDomain"]),
  ],
)
data class ExtractionDefinitionEntity(
  @PrimaryKey val id: String,
  val name: String,
  val description: String = "",
  val schemaVersion: Int = 1,
  val profileId: String? = null,
  val targetUrlPattern: String = "",
  val targetDomain: String = "",
  val isCollection: Boolean = false,
  val collectionConfigJson: String? = null,
  val failurePolicy: String = "FAIL_EXECUTION",
  val outputVariableName: String = "",
  val createdAtMillis: Long,
  val updatedAtMillis: Long,
)

@Entity(
  tableName = "extraction_fields",
  foreignKeys = [
    ForeignKey(
      entity = ExtractionDefinitionEntity::class,
      parentColumns = ["id"],
      childColumns = ["definitionId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [
    Index(value = ["definitionId"]),
    Index(value = ["definitionId", "orderIndex"]),
  ],
)
data class ExtractionFieldEntity(
  @PrimaryKey val id: String,
  val definitionId: String,
  val orderIndex: Int,
  val fieldName: String,
  val label: String = "",
  val dataType: String = "STRING",
  val extractionMethod: String = "TEXT_CONTENT",
  val attributeOrPropertyName: String? = null,
  val targetSelectorJson: String,
  val alternativeSelectorsJson: String = "[]",
  val isRequired: Boolean = false,
  val defaultValueJson: String? = null,
  val normalizationRulesJson: String = "{}",
  val validationRulesJson: String = "{}",
)

@Entity(
  tableName = "extraction_runs",
  foreignKeys = [
    ForeignKey(
      entity = AutomationExecutionSessionEntity::class,
      parentColumns = ["id"],
      childColumns = ["executionId"],
      onDelete = ForeignKey.SET_NULL,
    )
  ],
  indices = [
    Index(value = ["definitionId"]),
    Index(value = ["executionId"]),
    Index(value = ["profileId"]),
    Index(value = ["createdAtMillis"]),
  ],
)
data class ExtractionRunEntity(
  @PrimaryKey val id: String,
  val executionId: String? = null,
  val definitionId: String,
  val definitionName: String = "",
  val profileId: String,
  val tabId: String,
  val sourcePageUrl: String = "",
  val status: String,
  val recordCount: Int = 0,
  val isPartialResult: Boolean = false,
  val durationMillis: Long = 0L,
  val extractedDataJson: String = "{}",
  val fieldErrorsJson: String = "[]",
  val warningsJson: String = "[]",
  val createdAtMillis: Long,
)

@Entity(
  tableName = "extraction_records",
  foreignKeys = [
    ForeignKey(
      entity = ExtractionRunEntity::class,
      parentColumns = ["id"],
      childColumns = ["runId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [
    Index(value = ["runId"]),
    Index(value = ["runId", "recordIndex"]),
  ],
)
data class ExtractionRecordEntity(
  @PrimaryKey val id: String,
  val runId: String,
  val recordIndex: Int,
  val recordJson: String,
  val hasFieldErrors: Boolean = false,
)

@Entity(
  tableName = "extraction_variables",
  foreignKeys = [
    ForeignKey(
      entity = AutomationExecutionSessionEntity::class,
      parentColumns = ["id"],
      childColumns = ["executionId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [
    Index(value = ["executionId"]),
    Index(value = ["scope"]),
    Index(value = ["profileId"]),
    Index(value = ["scope", "executionId", "name"], unique = true),
  ],
)
data class ExtractionVariableEntity(
  @PrimaryKey val id: String,
  val executionId: String? = null,
  val profileId: String? = null,
  val name: String,
  val dataType: String = "STRING",
  val valueJson: String = "null",
  val scope: String = "USER_DEFINED",
  val source: String = "user",
  val description: String = "",
  val createdAtMillis: Long,
  val updatedAtMillis: Long,
)
