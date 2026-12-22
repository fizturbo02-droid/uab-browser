package com.uab.visual

import com.uab.core.AppResult
import com.uab.core.UabError
import com.uab.storage.entities.VisualSelectorEntity
import com.uab.storage.repository.VisualSelectorPersistenceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Domain repository for saving, loading, validating, and serializing [VisualSelectorDefinition]
 * records backed by Room v8 (`visual_selectors`).
 */
class VisualSelectorRepository(
  private val persistenceRepository: VisualSelectorPersistenceRepository,
  private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = false
  }

  fun observeAllSelectors(): Flow<List<VisualSelectorDefinition>> =
    persistenceRepository.observeAllSelectors().map { list -> list.mapNotNull(::toDomainOrNull) }

  fun observeSelectorsForProfile(profileId: String): Flow<List<VisualSelectorDefinition>> =
    persistenceRepository.observeSelectorsForProfile(profileId).map { list -> list.mapNotNull(::toDomainOrNull) }

  suspend fun getSelector(selectorId: String): VisualSelectorDefinition? =
    persistenceRepository.getSelector(selectorId)?.let(::toDomainOrNull)

  suspend fun getSelectorsForProfile(profileId: String): List<VisualSelectorDefinition> =
    persistenceRepository.getSelectorsForProfile(profileId).mapNotNull(::toDomainOrNull)

  suspend fun saveSelector(definition: VisualSelectorDefinition): AppResult<VisualSelectorDefinition> {
    val cleanName = definition.name.trim()
    val cleanText = definition.expectedText.trim()
    if (cleanName.isBlank()) {
      return AppResult.Failure(UabError.Validation("Visual selector name cannot be blank."))
    }
    if (cleanText.isBlank()) {
      return AppResult.Failure(UabError.Validation("Visual selector expected OCR text cannot be blank."))
    }
    VisualSafetyClassifier.detectCaptchaBlockReason(cleanName, cleanText, definition.anchorText)?.let { reason ->
      return AppResult.Failure(UabError.Validation(reason))
    }
    VisualSafetyClassifier.detectSensitiveDataWarning(cleanText)?.let { warning ->
      return AppResult.Failure(
        UabError.Validation("Refused to persist sensitive text in visual selector: $warning"),
      )
    }

    val now = nowMillis()
    val normalized = definition.copy(
      id = definition.id.ifBlank { "vsel_${UUID.randomUUID().toString().take(12)}" },
      name = cleanName,
      description = definition.description.trim(),
      expectedText = cleanText,
      minConfidence = definition.minConfidence.coerceIn(
        VisualSelectorDefinition.MIN_ALLOWED_CONFIDENCE,
        VisualSelectorDefinition.MAX_ALLOWED_CONFIDENCE,
      ),
      normalizedRegion = definition.normalizedRegion.clamped(),
      targetDomain = definition.targetDomain.trim().ifBlank {
        VisualStalenessGuard.extractHost(definition.viewportMetadata.pageUrl)
      },
      anchorText = definition.anchorText?.trim()?.takeIf { it.isNotBlank() },
      fallbackDomSelector = definition.fallbackDomSelector?.trim()?.takeIf { it.isNotBlank() },
      createdAtMillis = if (definition.createdAtMillis > 0L) definition.createdAtMillis else now,
      updatedAtMillis = now,
    )

    return try {
      persistenceRepository.saveSelector(toEntity(normalized))
      AppResult.Success(normalized)
    } catch (t: Throwable) {
      AppResult.Failure(UabError.Storage("Failed to save visual selector: ${t.message}", t))
    }
  }

  suspend fun deleteSelector(selectorId: String): AppResult<Unit> {
    return try {
      persistenceRepository.deleteSelector(selectorId)
      AppResult.Success(Unit)
    } catch (t: Throwable) {
      AppResult.Failure(UabError.Storage("Failed to delete visual selector: ${t.message}", t))
    }
  }

  fun encodeActionPayload(payload: VisualActionPayload): String =
    json.encodeToString(payload)

  fun decodeActionPayload(rawJson: String): VisualActionPayload? =
    runCatching { json.decodeFromString<VisualActionPayload>(rawJson) }.getOrNull()

  fun encodeSelector(selector: VisualSelectorDefinition): String =
    json.encodeToString(selector)

  fun decodeSelector(rawJson: String): VisualSelectorDefinition? =
    runCatching { json.decodeFromString<VisualSelectorDefinition>(rawJson) }.getOrNull()

  private fun toEntity(model: VisualSelectorDefinition): VisualSelectorEntity =
    VisualSelectorEntity(
      id = model.id,
      name = model.name,
      description = model.description,
      profileId = model.profileId,
      targetDomain = model.targetDomain,
      pageUrlPattern = model.pageUrlPattern,
      expectedText = model.expectedText,
      matchMode = model.matchMode.name,
      minConfidence = model.minConfidence,
      boundingBoxJson = json.encodeToString(model.boundingBox),
      normalizedRegionJson = json.encodeToString(model.normalizedRegion),
      viewportMetadataJson = json.encodeToString(model.viewportMetadata),
      anchorText = model.anchorText,
      preferDomFirst = model.preferDomFirst,
      fallbackDomSelector = model.fallbackDomSelector,
      screenshotContentHash = model.screenshotContentHash,
      schemaVersion = model.schemaVersion,
      createdAtMillis = model.createdAtMillis,
      updatedAtMillis = model.updatedAtMillis,
    )

  private fun toDomainOrNull(entity: VisualSelectorEntity): VisualSelectorDefinition? =
    runCatching {
      VisualSelectorDefinition(
        id = entity.id,
        name = entity.name,
        description = entity.description,
        profileId = entity.profileId,
        targetDomain = entity.targetDomain,
        pageUrlPattern = entity.pageUrlPattern,
        expectedText = entity.expectedText,
        matchMode = VisualTextMatchMode.fromNameOrDefault(entity.matchMode),
        minConfidence = entity.minConfidence.coerceIn(
          VisualSelectorDefinition.MIN_ALLOWED_CONFIDENCE,
          VisualSelectorDefinition.MAX_ALLOWED_CONFIDENCE,
        ),
        boundingBox = json.decodeFromString<OcrBoundingBox>(entity.boundingBoxJson),
        normalizedRegion = json.decodeFromString<NormalizedRect>(entity.normalizedRegionJson),
        viewportMetadata = json.decodeFromString<ViewportMetadata>(entity.viewportMetadataJson),
        anchorText = entity.anchorText,
        preferDomFirst = entity.preferDomFirst,
        fallbackDomSelector = entity.fallbackDomSelector,
        screenshotContentHash = entity.screenshotContentHash,
        schemaVersion = entity.schemaVersion,
        createdAtMillis = entity.createdAtMillis,
        updatedAtMillis = entity.updatedAtMillis,
      )
    }.getOrNull()
}
