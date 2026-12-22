package com.uab.automation

import com.uab.inspector.ElementBounds
import com.uab.inspector.ElementCategory
import com.uab.inspector.SelectorType
import com.uab.recorder.RecordedTargetMetadata
import com.uab.recorder.RecorderSensitiveDataGuard
import com.uab.recorder.SensitiveFieldCategory
import com.uab.recorder.SerializedBounds
import com.uab.recorder.SerializedSelector
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import org.json.JSONObject

/**
 * Configuration for on-device multi-signal smart recognition of dynamic website elements
 * whose IDs, CSS classes, or DOM paths change across sessions or renders.
 */
data class SmartRecognitionConfig(
  val enabled: Boolean = true,
  val minimumConfidenceScore: Float = 0.56f,
  val minimumAmbiguityMargin: Float = 0.12f,
  val dynamicRenderRetries: Int = 2,
  val dynamicRenderRetryDelayMillis: Long = 300L,
  val promptUserWhenNotFound: Boolean = false,
  val autoPickBestMatch: Boolean = true,
  val minimumSuggestionScore: Float = 0.15f,
  val maxUserSuggestions: Int = 6,
)

/**
 * Live DOM candidate snapshot collected by [AutomationScriptProvider.buildSmartElementScanScript].
 */
data class SmartDomCandidate(
  val smartIndex: Int,
  val smartSelector: String,
  val tagName: String,
  val elementCategory: String,
  val accessibleName: String = "",
  val visibleText: String = "",
  val ariaLabel: String = "",
  val placeholder: String = "",
  val title: String = "",
  val nameAttr: String? = null,
  val ariaRole: String = "",
  val inputType: String = "",
  val autocomplete: String = "",
  val testId: String? = null,
  val dataAction: String? = null,
  val hrefPath: String = "",
  val landmark: String = "",
  val heading: String = "",
  val elementId: String? = null,
  val buttonValue: String? = null,
  val destinationUrl: String? = null,
  val isSubmitControl: Boolean = false,
  val hasAssociatedForm: Boolean = false,
  val formMethod: String? = null,
  val formActionUrl: String? = null,
  val formHasSensitiveFields: Boolean = false,
  val formFieldCount: Int = 0,
  val formLabel: String? = null,
  val containerContext: String = "",
  val pageUrl: String = "",
  val targetFingerprint: String = "",
  val dataAttributes: Map<String, String> = emptyMap(),
  val bounds: ElementBounds? = null,
  val normX: Float? = null,
  val normY: Float? = null,
  val visible: Boolean = true,
  val enabled: Boolean = true,
  val obscured: Boolean = false,
  val sensitive: Boolean = false,
  val sensitiveCategory: SensitiveFieldCategory? = null,
  val nearbyLabel: String = "",
  val shadowPath: List<String> = emptyList(),
  val durableSelector: String = "",
  val durableSelectorType: String = SelectorType.CSS.name,
) {
  /**
   * Computes the best non-ephemeral selector for persisting an approved element update.
   * Never returns the transient `[data-uab-smart-idx="..."]` scan marker.
   */
  fun resolveDurableSelectorPair(): Pair<String, String>? {
    val cleanDurable = durableSelector.trim()
    if (cleanDurable.isNotBlank() && !cleanDurable.contains("data-uab-smart-idx")) {
      val normType = durableSelectorType.trim().uppercase().takeIf { it == SelectorType.ID.name || it == SelectorType.CSS.name }
        ?: SelectorType.CSS.name
      return cleanDurable to normType
    }
    val tid = testId?.trim().orEmpty()
    if (tid.isNotBlank()) return """[data-testid="${escapeAttrValue(tid)}"]""" to SelectorType.CSS.name
    val nm = nameAttr?.trim().orEmpty()
    if (nm.isNotBlank()) return """${tagName.lowercase()}[name="${escapeAttrValue(nm)}"]""" to SelectorType.CSS.name
    val aria = ariaLabel.trim()
    if (aria.isNotBlank()) return """${tagName.lowercase()}[aria-label="${escapeAttrValue(aria)}"]""" to SelectorType.CSS.name
    val ph = placeholder.trim()
    if (ph.isNotBlank()) return """${tagName.lowercase()}[placeholder="${escapeAttrValue(ph)}"]""" to SelectorType.CSS.name
    val da = dataAction?.trim().orEmpty()
    if (da.isNotBlank()) return """${tagName.lowercase()}[data-action="${escapeAttrValue(da)}"]""" to SelectorType.CSS.name
    val eid = elementId?.trim().orEmpty()
    if (eid.isNotBlank() && !eid.startsWith("uab-", ignoreCase = true)) {
      return "#$eid" to SelectorType.ID.name
    }
    return null
  }

  /**
   * Builds a clean, durable [RecordedTargetMetadata] from this live smart candidate so that
   * when the user explicitly approves updating the saved step, future runs find the element directly.
   */
  fun toUpdatedRecordedTarget(previousTarget: RecordedTargetMetadata): RecordedTargetMetadata? {
    val (durableSel, durableType) = resolveDurableSelectorPair() ?: return null
    val effectiveShadowPath = shadowPath.ifEmpty { previousTarget.shadowHostSelectors }
    val primary = SerializedSelector(
      type = durableType,
      value = durableSel,
      confidence = 0.88f,
      shadowPath = effectiveShadowPath,
    )

    val alternatives = mutableListOf<SerializedSelector>()
    fun addAlt(type: String, value: String, conf: Float) {
      val trimmed = value.trim()
      if (trimmed.isBlank() || trimmed == durableSel || trimmed.contains("data-uab-smart-idx")) return
      if (alternatives.none { it.value == trimmed }) {
        alternatives.add(
          SerializedSelector(
            type = type,
            value = trimmed,
            confidence = conf,
            shadowPath = effectiveShadowPath,
          )
        )
      }
    }

    testId?.trim()?.takeIf { it.isNotBlank() }?.let {
      addAlt(SelectorType.CSS.name, """[data-testid="${escapeAttrValue(it)}"]""", 0.90f)
    }
    nameAttr?.trim()?.takeIf { it.isNotBlank() }?.let {
      addAlt(SelectorType.CSS.name, """${tagName.lowercase()}[name="${escapeAttrValue(it)}"]""", 0.82f)
    }
    ariaLabel.trim().takeIf { it.isNotBlank() }?.let {
      addAlt(SelectorType.CSS.name, """${tagName.lowercase()}[aria-label="${escapeAttrValue(it)}"]""", 0.80f)
    }
    placeholder.trim().takeIf { it.isNotBlank() }?.let {
      addAlt(SelectorType.CSS.name, """${tagName.lowercase()}[placeholder="${escapeAttrValue(it)}"]""", 0.78f)
    }
    dataAction?.trim()?.takeIf { it.isNotBlank() }?.let {
      addAlt(SelectorType.CSS.name, """${tagName.lowercase()}[data-action="${escapeAttrValue(it)}"]""", 0.78f)
    }
    // Preserve previous selector as a low-priority fallback in case page reverts
    previousTarget.primarySelector?.let { prev ->
      if (!prev.value.contains("data-uab-smart-idx")) {
        addAlt(prev.type, prev.value, prev.confidence.coerceAtMost(0.55f))
      }
    }

    val safeAccessible = accessibleName.ifBlank { ariaLabel.ifBlank { nearbyLabel.ifBlank { visibleText } } }.take(120)
    val safeVisible = if (sensitive) "" else RecorderSensitiveDataGuard.sanitizeText(visibleText.ifBlank { safeAccessible })
    val safeAttrs = buildMap<String, String> {
      testId?.takeIf { it.isNotBlank() }?.let { put("data-testid", it.take(80)) }
      ariaLabel.takeIf { it.isNotBlank() }?.let { put("aria-label", it.take(120)) }
      placeholder.takeIf { it.isNotBlank() }?.let { put("placeholder", it.take(120)) }
      title.takeIf { it.isNotBlank() }?.let { put("title", it.take(120)) }
      dataAction?.takeIf { it.isNotBlank() }?.let { put("data-action", it.take(80)) }
      ariaRole.takeIf { it.isNotBlank() }?.let { put("role", it.take(40)) }
      inputType.takeIf { it.isNotBlank() }?.let { put("type", it.take(40)) }
      autocomplete.takeIf { it.isNotBlank() }?.let { put("autocomplete", it.take(40)) }
      hrefPath.takeIf { it.isNotBlank() }?.let { put("uab_href_path", it.take(140)) }
      landmark.takeIf { it.isNotBlank() }?.let { put("uab_landmark", it.take(40)) }
      heading.takeIf { it.isNotBlank() }?.let { put("uab_heading", it.take(80)) }
      normX?.let { put("uab_vp_x", "%.3f".format(it)) }
      normY?.let { put("uab_vp_y", "%.3f".format(it)) }
    }

    return RecorderSensitiveDataGuard.sanitizeTarget(
      previousTarget.copy(
        tagName = tagName.ifBlank { previousTarget.tagName },
        elementCategory = elementCategory.ifBlank { previousTarget.elementCategory },
        accessibleName = safeAccessible.ifBlank { previousTarget.accessibleName },
        sanitizedText = safeVisible,
        elementId = elementId?.take(80),
        nameAttribute = nameAttr?.take(80),
        primarySelector = primary,
        alternativeSelectors = alternatives.take(5),
        stableAttributes = safeAttrs,
        bounds = bounds?.let { SerializedBounds(it.x, it.y, it.width, it.height) } ?: previousTarget.bounds,
        shadowHostSelectors = effectiveShadowPath,
      )
    )
  }

  private fun escapeAttrValue(raw: String): String =
    raw.replace("\\", "\\\\").replace("\"", "\\\"")
}

data class ScoredSmartCandidate(
  val candidate: SmartDomCandidate,
  val score: Float,
  val matchedSignals: List<String>,
)

sealed interface SmartRecognitionDecision {
  data class Matched(
    val scored: ScoredSmartCandidate,
    val margin: Float,
    val runnerUpScore: Float,
  ) : SmartRecognitionDecision

  data class Ambiguous(
    val candidates: List<ScoredSmartCandidate>,
    val reason: String,
  ) : SmartRecognitionDecision

  data class NotFound(
    val bestScore: Float,
    val reason: String,
  ) : SmartRecognitionDecision
}

/**
 * Deterministic, on-device, privacy-safe multi-signal heuristic engine for locating dynamic
 * DOM elements when primary/alternative CSS or XPath selectors break or match multiple elements.
 */
object SmartElementScorer {

  private val multiSpaceRegex = Regex("""\s+""")
  private val punctuationRegex = Regex("""[^\p{L}\p{N}\s]""")
  private val digitsRegex = Regex("""\d+""")
  private val uuidRegex = Regex("""[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}""", RegexOption.IGNORE_CASE)
  private val reactAutoIdRegex = Regex(""":r[0-9a-z]+:""", RegexOption.IGNORE_CASE)
  private val dynamicHashTokenRegex = Regex("""^(?:[0-9a-f]{6,}|[0-9]+|[a-z]{1,2}\d{3,}|(?:[a-z]+\d+[a-z0-9]*|\d+[a-z]+[a-z0-9]*))$""", RegexOption.IGNORE_CASE)
  private val cssAttrHintRegex = Regex("""\[([a-zA-Z0-9_-]+)\s*(?:[*^$|~]?=)\s*['"]([^'"]{1,120})['"]\]""")
  private val cssIdHintRegex = Regex("""#([a-zA-Z_][a-zA-Z0-9_:-]{1,80})""")
  private val xpathTextHintRegex = Regex("""(?:text\(\)|normalize-space\(\.\)|@aria-label|@placeholder|@title|@name|@data-testid)\s*,\s*['"]([^'"]{1,120})['"]|(?:text\(\)|normalize-space\(\.\)|@aria-label|@placeholder|@title|@name|@data-testid)\s*=\s*['"]([^'"]{1,120})['"]""")

  private data class SelectorDerivedHints(
    val testId: String = "",
    val nameAttr: String = "",
    val ariaLabel: String = "",
    val placeholder: String = "",
    val title: String = "",
    val dataAction: String = "",
    val role: String = "",
    val inputType: String = "",
    val elementId: String = "",
    val textHint: String = "",
  )

  private fun extractSelectorHints(target: RecordedTargetMetadata): SelectorDerivedHints {
    var testId = ""
    var nameAttr = ""
    var ariaLabel = ""
    var placeholder = ""
    var title = ""
    var dataAction = ""
    var role = ""
    var inputType = ""
    var elementId = ""
    var textHint = ""

    target.allCandidateSelectors().forEach { sel ->
      val raw = sel.value.trim()
      if (raw.isEmpty()) return@forEach
      cssAttrHintRegex.findAll(raw).forEach { match ->
        val attr = match.groupValues[1].lowercase()
        val v = match.groupValues[2].trim()
        if (v.isBlank()) return@forEach
        when (attr) {
          "data-testid", "data-qa", "data-cy" -> if (testId.isBlank()) testId = v
          "name" -> if (nameAttr.isBlank()) nameAttr = v
          "aria-label" -> if (ariaLabel.isBlank()) ariaLabel = v
          "placeholder" -> if (placeholder.isBlank()) placeholder = v
          "title", "alt" -> if (title.isBlank()) title = v
          "data-action" -> if (dataAction.isBlank()) dataAction = v
          "role" -> if (role.isBlank()) role = v.lowercase()
          "type" -> if (inputType.isBlank()) inputType = v.lowercase()
          "id" -> if (elementId.isBlank()) elementId = v
        }
      }
      if (elementId.isBlank()) {
        cssIdHintRegex.find(raw)?.groupValues?.getOrNull(1)?.let { foundId ->
          elementId = foundId
        }
      }
      if (textHint.isBlank()) {
        xpathTextHintRegex.find(raw)?.let { m ->
          val extracted = m.groupValues[1].ifBlank { m.groupValues[2] }.trim()
          if (extracted.isNotBlank()) textHint = extracted
        }
      }
    }

    return SelectorDerivedHints(
      testId = testId,
      nameAttr = nameAttr,
      ariaLabel = ariaLabel,
      placeholder = placeholder,
      title = title,
      dataAction = dataAction,
      role = role,
      inputType = inputType,
      elementId = elementId,
      textHint = textHint,
    )
  }

  /**
   * Strips dynamic framework hash suffixes, UUIDs, and random auto-IDs from an element ID,
   * leaving stable human-meaningful tokens (e.g. "checkout-btn-9f3a2c" -> "checkout btn").
   */
  internal fun extractStableIdStem(rawId: String): String {
    val trimmed = rawId.trim()
    if (trimmed.isBlank()) return ""
    val withoutUuid = uuidRegex.replace(trimmed, " ")
    val withoutReact = reactAutoIdRegex.replace(withoutUuid, " ")
    // Split camelCase as well as hyphens/underscores/colons
    val splitCamel = withoutReact.replace(Regex("""([a-z])([A-Z])"""), "$1 $2")
    val cleaned = punctuationRegex.replace(splitCamel, " ").lowercase()
    val tokens = multiSpaceRegex.split(cleaned.trim())
      .filter { token ->
        token.length >= 2 &&
          !dynamicHashTokenRegex.matches(token) &&
          !(token.length >= 8 && token.any { it.isDigit() } && token.any { it.isLetter() })
      }
    return tokens.joinToString(" ").trim()
  }

  fun scoreCandidates(
    target: RecordedTargetMetadata,
    candidates: List<SmartDomCandidate>,
    config: SmartRecognitionConfig = SmartRecognitionConfig(),
  ): SmartRecognitionDecision {
    if (!config.enabled) {
      return SmartRecognitionDecision.NotFound(0f, "Smart dynamic element recognition is disabled.")
    }
    if (candidates.isEmpty()) {
      return SmartRecognitionDecision.NotFound(0f, "No live DOM candidates were found for smart recognition.")
    }

    val scored = candidates
      .map { scoreCandidate(target, it) }
      .sortedByDescending { it.score }

    val top = scored.first()
    val runnerUp = scored.getOrNull(1)
    val runnerUpScore = runnerUp?.score ?: 0f
    val margin = (top.score - runnerUpScore).coerceAtLeast(0f)

    if (top.score < config.minimumConfidenceScore) {
      return SmartRecognitionDecision.NotFound(
        bestScore = top.score,
        reason = "Smart recognition best candidate confidence (${(top.score * 100).toInt()}%) is below threshold (${(config.minimumConfidenceScore * 100).toInt()}%).",
      )
    }

    if (runnerUp != null && runnerUp.score >= config.minimumConfidenceScore * 0.85f && margin < config.minimumAmbiguityMargin) {
      val closeCandidates = scored
        .filter { it.score >= (top.score - config.minimumAmbiguityMargin).coerceAtLeast(config.minimumConfidenceScore * 0.8f) }
        .take(6)
      return SmartRecognitionDecision.Ambiguous(
        candidates = closeCandidates,
        reason = "Smart recognition found ${closeCandidates.size} closely matching dynamic elements (top=${(top.score * 100).toInt()}%, runner-up=${(runnerUpScore * 100).toInt()}%).",
      )
    }

    return SmartRecognitionDecision.Matched(
      scored = top,
      margin = margin,
      runnerUpScore = runnerUpScore,
    )
  }

  /**
   * Produces a ranked, category-appropriate list of live interactive elements for user-assisted
   * smart element selection when exact/alternative selectors and high-confidence auto-matching fail.
   */
  fun rankUserSuggestions(
    target: RecordedTargetMetadata,
    candidates: List<SmartDomCandidate>,
    config: SmartRecognitionConfig = SmartRecognitionConfig(),
  ): List<ScoredSmartCandidate> {
    if (!config.enabled || !config.promptUserWhenNotFound || candidates.isEmpty()) return emptyList()
    val scored = candidates
      .map { scoreCandidate(target, it) }
      .filter { it.candidate.visible && it.candidate.enabled }

    val compatible = scored
      .filter { isSmartCategoryCompatible(target.elementCategory, it.candidate.elementCategory) }
      .sortedByDescending { it.score }

    val strongCompatible = compatible.filter { it.score >= config.minimumSuggestionScore }
    if (strongCompatible.isNotEmpty()) {
      return strongCompatible.take(config.maxUserSuggestions.coerceIn(1, 10))
    }
    if (compatible.isNotEmpty()) {
      return compatible.take(config.maxUserSuggestions.coerceIn(1, 10))
    }

    // For generic / click actions where category may have shifted (e.g. div -> button/link),
    // still offer top visible interactive controls if the recorded target was not strictly a text field.
    val strictTextInputs = setOf(
      ElementCategory.TEXT_INPUT.name,
      ElementCategory.SEARCH_INPUT.name,
      ElementCategory.EMAIL_INPUT.name,
      ElementCategory.NUMBER_INPUT.name,
      ElementCategory.TEXTAREA.name,
    )
    if (target.elementCategory !in strictTextInputs) {
      return scored
        .sortedByDescending { it.score }
        .take(config.maxUserSuggestions.coerceIn(1, 10))
    }
    return emptyList()
  }

  /**
   * Automatically picks the single best matching live DOM element based on recorded element
   * characteristics, prioritizing category compatibility, interactability (visible, enabled,
   * unobstructed), and overall characteristic similarity score.
   */
  fun pickBestMatchCandidate(
    target: RecordedTargetMetadata,
    candidates: List<SmartDomCandidate>,
    config: SmartRecognitionConfig = SmartRecognitionConfig(),
  ): ScoredSmartCandidate? {
    if (!config.enabled || candidates.isEmpty()) return null
    val scored = candidates.map { scoreCandidate(target, it) }
    val compatible = scored.filter { isSmartCategoryCompatible(target.elementCategory, it.candidate.elementCategory) }
    val pool = if (compatible.isNotEmpty()) compatible else {
      val strictTextInputs = setOf(
        ElementCategory.TEXT_INPUT.name,
        ElementCategory.SEARCH_INPUT.name,
        ElementCategory.EMAIL_INPUT.name,
        ElementCategory.NUMBER_INPUT.name,
        ElementCategory.TEXTAREA.name,
      )
      if (target.elementCategory in strictTextInputs) return null else scored
    }
    return pool.sortedWith(
      compareByDescending<ScoredSmartCandidate> { it.candidate.visible && it.candidate.enabled && !it.candidate.obscured }
        .thenByDescending { it.candidate.visible && it.candidate.enabled }
        .thenByDescending { it.score }
    ).firstOrNull()?.takeIf { it.score >= config.minimumSuggestionScore || compatible.isNotEmpty() }
  }

  internal fun scoreCandidate(
    target: RecordedTargetMetadata,
    candidate: SmartDomCandidate,
  ): ScoredSmartCandidate {
    val attrs = target.stableAttributes
    val hints = extractSelectorHints(target)
    var earned = 0f
    var possible = 0f
    var semanticHitCount = 0
    val signals = mutableListOf<String>()

    // 1. Test / automation attributes (highest stability across dynamic builds)
    val recTestId = (attrs["data-testid"] ?: attrs["data-qa"] ?: attrs["data-cy"]).orEmpty().trim()
      .ifBlank { hints.testId }
    if (recTestId.isNotBlank()) {
      possible += 0.36f
      val candTestId = candidate.testId.orEmpty().trim()
      if (candTestId.isNotBlank()) {
        val sim = max(
          textSimilarity(recTestId, candTestId),
          textSimilarity(extractStableIdStem(recTestId), extractStableIdStem(candTestId)) * 0.92f,
        )
        if (sim >= 0.99f) {
          earned += 0.36f
          semanticHitCount++
          signals.add("test-id")
        } else if (sim >= 0.65f) {
          earned += 0.36f * sim
          semanticHitCount++
          signals.add("test-id~${(sim * 100).toInt()}%")
        }
      }
    }

    // 2. Stable form field name attribute
    val recName = target.nameAttribute.orEmpty().trim().ifBlank { hints.nameAttr }
    if (recName.isNotBlank()) {
      possible += 0.26f
      val candName = candidate.nameAttr.orEmpty().trim()
      if (candName.isNotBlank()) {
        val sim = textSimilarity(recName, candName)
        if (sim >= 0.99f) {
          earned += 0.26f
          semanticHitCount++
          signals.add("name=$candName")
        } else if (sim >= 0.72f) {
          earned += 0.26f * sim
          semanticHitCount++
          signals.add("name~${(sim * 100).toInt()}%")
        }
      }
    }

    // 2b. Dynamic element ID stable-stem matching (handles hashed/versioned IDs like btn-submit-9f3a2c)
    val recRawId = target.elementId.orEmpty().trim().ifBlank { hints.elementId }
    val recIdStem = extractStableIdStem(recRawId)
    if (recIdStem.length >= 3) {
      possible += 0.22f
      val candIdStem = extractStableIdStem(candidate.elementId.orEmpty())
      val idStemSim = if (candIdStem.length >= 3) textSimilarity(recIdStem, candIdStem) else 0f
      val labelCrossSim = listOf(candidate.accessibleName, candidate.visibleText, candidate.ariaLabel, candidate.nearbyLabel)
        .filter { it.isNotBlank() }
        .maxOfOrNull { textSimilarity(recIdStem, it) } ?: 0f
      val bestIdSim = max(idStemSim, labelCrossSim * 0.85f)
      if (bestIdSim >= 0.60f) {
        earned += 0.22f * bestIdSim
        semanticHitCount++
        signals.add("id-stem~${(bestIdSim * 100).toInt()}%")
      }
    }

    // 3. Explicit aria-label / placeholder / title / data-action
    val recAria = attrs["aria-label"].orEmpty().trim().ifBlank { hints.ariaLabel }
    if (recAria.isNotBlank()) {
      possible += 0.30f
      val candAria = listOf(candidate.ariaLabel, candidate.accessibleName, candidate.nearbyLabel)
        .filter { it.isNotBlank() }
        .maxOfOrNull { textSimilarity(recAria, it) } ?: 0f
      if (candAria >= 0.55f) {
        earned += 0.30f * candAria
        semanticHitCount++
        signals.add("aria-label~${(candAria * 100).toInt()}%")
      }
    }

    val recPlaceholder = attrs["placeholder"].orEmpty().trim().ifBlank { hints.placeholder }
    if (recPlaceholder.isNotBlank()) {
      possible += 0.26f
      val candPlaceholder = listOf(candidate.placeholder, candidate.accessibleName, candidate.nearbyLabel)
        .filter { it.isNotBlank() }
        .maxOfOrNull { textSimilarity(recPlaceholder, it) } ?: 0f
      if (candPlaceholder >= 0.55f) {
        earned += 0.26f * candPlaceholder
        semanticHitCount++
        signals.add("placeholder~${(candPlaceholder * 100).toInt()}%")
      }
    }

    val recTitle = attrs["title"].orEmpty().trim().ifBlank { hints.title }
    if (recTitle.isNotBlank()) {
      possible += 0.18f
      val sim = listOf(candidate.title, candidate.accessibleName, candidate.ariaLabel)
        .filter { it.isNotBlank() }
        .maxOfOrNull { textSimilarity(recTitle, it) } ?: 0f
      if (sim >= 0.6f) {
        earned += 0.18f * sim
        semanticHitCount++
        signals.add("title~${(sim * 100).toInt()}%")
      }
    }

    val recDataAction = attrs["data-action"].orEmpty().trim().ifBlank { hints.dataAction }
    if (recDataAction.isNotBlank()) {
      possible += 0.22f
      val sim = textSimilarity(recDataAction, candidate.dataAction.orEmpty())
      if (sim >= 0.85f) {
        earned += 0.22f * sim
        semanticHitCount++
        signals.add("data-action")
      }
    }

    // 4. Accessible name & visible text similarity (handles dynamic counters/badges and external <label> tags)
    val recAcc = target.accessibleName.orEmpty().trim().ifBlank { hints.textHint }
    if (recAcc.isNotBlank() && recAcc != recAria && recAcc != recPlaceholder) {
      possible += 0.30f
      val candBestText = listOf(
        candidate.accessibleName,
        candidate.visibleText,
        candidate.ariaLabel,
        candidate.placeholder,
        candidate.nearbyLabel,
        candidate.title,
      )
        .filter { it.isNotBlank() }
        .maxOfOrNull { textSimilarity(recAcc, it) } ?: 0f
      if (candBestText >= 0.50f) {
        earned += 0.30f * candBestText
        if (candBestText >= 0.55f) semanticHitCount++
        signals.add("label~${(candBestText * 100).toInt()}%")
      }
    }

    val recText = target.sanitizedText.trim()
    if (recText.isNotBlank() && recText != recAcc) {
      possible += 0.24f
      val candBestText = listOf(candidate.visibleText, candidate.accessibleName, candidate.nearbyLabel)
        .filter { it.isNotBlank() }
        .maxOfOrNull { textSimilarity(recText, it) } ?: 0f
      if (candBestText >= 0.50f) {
        earned += 0.24f * candBestText
        if (candBestText >= 0.55f) semanticHitCount++
        signals.add("text~${(candBestText * 100).toInt()}%")
      }
    }

    // 5. Stable href path (ignores dynamic query parameters like ?ei=...&ved=...&ref=...)
    val recHrefPath = normalizeHrefPath(attrs["uab_href_path"].orEmpty().ifBlank { attrs["href"].orEmpty() })
    if (recHrefPath.length > 1) {
      possible += 0.24f
      val candHrefPath = normalizeHrefPath(candidate.hrefPath.ifBlank { candidate.destinationUrl.orEmpty() })
      if (candHrefPath.length > 1) {
        val hrefSim = when {
          candHrefPath == recHrefPath -> 1.0f
          candHrefPath.startsWith(recHrefPath) || recHrefPath.startsWith(candHrefPath) -> 0.80f
          else -> pathSegmentOverlap(recHrefPath, candHrefPath)
        }
        if (hrefSim >= 0.60f) {
          earned += 0.24f * hrefSim
          semanticHitCount++
          signals.add("href~${(hrefSim * 100).toInt()}%")
        }
      }
    }

    // 6. Role / input type / autocomplete alignment
    val recRole = attrs["role"].orEmpty().trim().lowercase().ifBlank { hints.role }
    if (recRole.isNotBlank()) {
      possible += 0.12f
      if (candidate.ariaRole.lowercase() == recRole) {
        earned += 0.12f
        signals.add("role=$recRole")
      }
    }

    val recType = attrs["type"].orEmpty().trim().lowercase().ifBlank { hints.inputType }
    if (recType.isNotBlank()) {
      possible += 0.10f
      if (candidate.inputType.lowercase() == recType) {
        earned += 0.10f
        signals.add("type=$recType")
      }
    }

    val recAutocomplete = attrs["autocomplete"].orEmpty().trim().lowercase()
    if (recAutocomplete.isNotBlank() && recAutocomplete != "off") {
      possible += 0.14f
      if (candidate.autocomplete.lowercase() == recAutocomplete) {
        earned += 0.14f
        semanticHitCount++
        signals.add("autocomplete=$recAutocomplete")
      }
    }

    // 7. Landmark, nearest heading, and form/container context
    val recLandmark = attrs["uab_landmark"].orEmpty().trim().lowercase()
    if (recLandmark.isNotBlank()) {
      possible += 0.10f
      if (candidate.landmark.lowercase() == recLandmark) {
        earned += 0.10f
        signals.add("landmark=$recLandmark")
      }
    }

    val recHeading = attrs["uab_heading"].orEmpty().trim()
    if (recHeading.isNotBlank()) {
      possible += 0.10f
      val hSim = max(
        textSimilarity(recHeading, candidate.heading),
        textSimilarity(recHeading, candidate.formLabel.orEmpty()) * 0.9f,
      )
      if (hSim >= 0.60f) {
        earned += 0.10f * hSim
        signals.add("heading~${(hSim * 100).toInt()}%")
      }
    }

    // 8. Tag & category compatibility
    possible += 0.18f
    val exactTag = target.tagName.isNotBlank() && target.tagName.equals(candidate.tagName, ignoreCase = true)
    val categoryCompatible = isSmartCategoryCompatible(target.elementCategory, candidate.elementCategory)
    if (exactTag && categoryCompatible) {
      earned += 0.18f
      signals.add("tag:${candidate.tagName}")
    } else if (categoryCompatible) {
      earned += 0.12f
      signals.add("category:${candidate.elementCategory}")
    } else {
      // Incompatible element type (e.g. BUTTON vs TEXT_INPUT) receives strong penalty
      earned -= 0.35f
    }

    // 9. Relative viewport position proximity (secondary tie-breaker for dynamic layouts)
    val recVpX = attrs["uab_vp_x"]?.toFloatOrNull()
    val recVpY = attrs["uab_vp_y"]?.toFloatOrNull()
    if (recVpX != null && recVpY != null && candidate.normX != null && candidate.normY != null) {
      possible += 0.10f
      val dist = hypot((recVpX - candidate.normX).toDouble(), (recVpY - candidate.normY).toDouble()).toFloat()
      val posScore = (1f - (dist / 0.65f)).coerceIn(0f, 1f)
      if (posScore >= 0.45f) {
        earned += 0.10f * posScore
        signals.add("pos~${(posScore * 100).toInt()}%")
      }
    } else if (target.bounds != null && candidate.bounds != null && target.bounds!!.width > 0f && candidate.bounds.width > 0f) {
      possible += 0.08f
      val dx = abs(target.bounds!!.x - candidate.bounds.x)
      val dy = abs(target.bounds!!.y - candidate.bounds.y)
      val distPx = hypot(dx.toDouble(), dy.toDouble()).toFloat()
      val posScore = (1f - (distPx / 420f)).coerceIn(0f, 1f)
      if (posScore >= 0.45f) {
        earned += 0.08f * posScore
        signals.add("bounds~${(posScore * 100).toInt()}%")
      }
    }

    // Base normalized ratio
    var normalized = if (possible > 0f) (earned / possible) else 0f

    // Require at least one semantic identity signal whenever the recorded target had any semantic cues
    val targetHadSemanticCues = recTestId.isNotBlank() || recName.isNotBlank() || recIdStem.length >= 3 ||
      recAria.isNotBlank() || recPlaceholder.isNotBlank() || recTitle.isNotBlank() ||
      recAcc.isNotBlank() || recText.isNotBlank() || recHrefPath.length > 1 ||
      recDataAction.isNotBlank() || (recAutocomplete.isNotBlank() && recAutocomplete != "off")
    if (targetHadSemanticCues && semanticHitCount == 0) {
      normalized *= 0.45f
    }

    // Interactability adjustments
    if (candidate.visible && candidate.enabled && !candidate.obscured) {
      normalized += 0.04f
    } else {
      if (!candidate.visible) normalized -= 0.25f
      if (candidate.obscured) normalized -= 0.18f
      if (!candidate.enabled) normalized -= 0.12f
    }

    return ScoredSmartCandidate(
      candidate = candidate,
      score = normalized.coerceIn(0f, 1f),
      matchedSignals = signals,
    )
  }

  fun parseSmartScanPayload(json: JSONObject, fallbackPageUrl: String): List<SmartDomCandidate> {
    if (!json.optBoolean("smartRecognition", false)) return emptyList()
    val arr = json.optJSONArray("smartCandidates") ?: return emptyList()
    val result = mutableListOf<SmartDomCandidate>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      val smartIndex = obj.optInt("smartIndex", i)
      val smartSelector = obj.optCleanString("smartSelector")
        ?: "[data-uab-smart-idx=\"$smartIndex\"]"
      val boundsObj = obj.optJSONObject("bounds")
      val bounds = boundsObj?.let {
        ElementBounds(
          left = it.optDouble("x", 0.0).toFloat(),
          top = it.optDouble("y", 0.0).toFloat(),
          width = it.optDouble("width", 0.0).toFloat(),
          height = it.optDouble("height", 0.0).toFloat(),
        )
      }
      val formCtxObj = obj.optJSONObject("formContext")
      val dataAttrs = buildMap<String, String> {
        val dObj = obj.optJSONObject("dataAttributes")
        if (dObj != null) {
          val keys = dObj.keys()
          while (keys.hasNext()) {
            val k = keys.next()
            put(k, dObj.optCleanString(k).orEmpty())
          }
        }
      }
      val sensStr = obj.optCleanString("sensitiveCategory")
      val sensCategory = sensStr?.let { name ->
        SensitiveFieldCategory.entries.firstOrNull { it.name == name }
      }
      val shadowArr = obj.optJSONArray("shadowPath")
      val shadowPath = buildList {
        if (shadowArr != null) {
          for (sIdx in 0 until shadowArr.length()) {
            shadowArr.optString(sIdx, "").trim().takeIf { it.isNotBlank() }?.let(::add)
          }
        }
      }
      result.add(
        SmartDomCandidate(
          smartIndex = smartIndex,
          smartSelector = smartSelector,
          tagName = obj.optCleanString("tagName") ?: "div",
          elementCategory = obj.optCleanString("category") ?: ElementCategory.OTHER.name,
          accessibleName = obj.optCleanString("accessibleName").orEmpty(),
          visibleText = obj.optCleanString("visibleText").orEmpty(),
          ariaLabel = obj.optCleanString("ariaLabel").orEmpty(),
          placeholder = obj.optCleanString("placeholder").orEmpty(),
          title = obj.optCleanString("title").orEmpty(),
          nameAttr = obj.optCleanString("nameAttr"),
          ariaRole = obj.optCleanString("ariaRole").orEmpty(),
          inputType = obj.optCleanString("inputType").orEmpty(),
          autocomplete = obj.optCleanString("autocomplete").orEmpty(),
          testId = obj.optCleanString("testId"),
          dataAction = obj.optCleanString("dataAction"),
          hrefPath = obj.optCleanString("hrefPath").orEmpty(),
          landmark = obj.optCleanString("landmark").orEmpty(),
          heading = obj.optCleanString("heading").orEmpty(),
          elementId = obj.optCleanString("elementId"),
          buttonValue = obj.optCleanString("buttonValue"),
          destinationUrl = obj.optCleanString("destinationUrl"),
          isSubmitControl = obj.optBoolean("isSubmitControl", false),
          hasAssociatedForm = formCtxObj?.optBoolean("hasForm", false) ?: false,
          formMethod = formCtxObj?.optCleanString("method"),
          formActionUrl = formCtxObj?.optCleanString("actionUrl"),
          formHasSensitiveFields = formCtxObj?.optBoolean("hasSensitiveFields", false) ?: false,
          formFieldCount = formCtxObj?.optInt("fieldCount", 0) ?: 0,
          formLabel = formCtxObj?.optCleanString("label"),
          containerContext = obj.optCleanString("containerContext").orEmpty(),
          pageUrl = RecorderSensitiveDataGuard.sanitizeUrl(
            obj.optCleanString("pageUrl").orEmpty().ifBlank { fallbackPageUrl }
          ),
          targetFingerprint = obj.optCleanString("targetFingerprint").orEmpty(),
          dataAttributes = dataAttrs,
          bounds = bounds,
          normX = if (obj.has("normX") && !obj.isNull("normX")) obj.optDouble("normX").toFloat() else null,
          normY = if (obj.has("normY") && !obj.isNull("normY")) obj.optDouble("normY").toFloat() else null,
          visible = obj.optBoolean("visible", false),
          enabled = obj.optBoolean("enabled", false),
          obscured = obj.optBoolean("obscured", false),
          sensitive = obj.optBoolean("sensitive", false) || sensCategory != null,
          sensitiveCategory = sensCategory,
          nearbyLabel = obj.optCleanString("nearbyLabel").orEmpty(),
          shadowPath = shadowPath,
          durableSelector = obj.optCleanString("durableSelector").orEmpty(),
          durableSelectorType = obj.optCleanString("durableSelectorType") ?: SelectorType.CSS.name,
        )
      )
    }
    return result
  }

  internal fun textSimilarity(a: String, b: String): Float {
    val normA = normalizeText(a)
    val normB = normalizeText(b)
    if (normA.isBlank() || normB.isBlank()) return 0f
    if (normA == normB) return 1.0f

    // Normalize numeric badges/counters (e.g. "Cart (3)" vs "Cart (5)")
    val numNormA = digitsRegex.replace(normA, "#")
    val numNormB = digitsRegex.replace(normB, "#")
    if (numNormA == numNormB) return 0.94f

    // Substring containment (e.g. "Search" inside "Search Google")
    val shorter = if (normA.length <= normB.length) normA else normB
    val longer = if (normA.length <= normB.length) normB else normA
    val containmentScore = if (shorter.length >= 3 && longer.contains(shorter)) {
      0.72f + (0.20f * (shorter.length.toFloat() / longer.length.toFloat()))
    } else 0f

    // Token Jaccard similarity
    val tokensA = numNormA.split(' ').filter { it.length >= 2 }.toSet()
    val tokensB = numNormB.split(' ').filter { it.length >= 2 }.toSet()
    val jaccardScore = if (tokensA.isNotEmpty() && tokensB.isNotEmpty()) {
      val inter = tokensA.intersect(tokensB).size.toFloat()
      val union = tokensA.union(tokensB).size.toFloat()
      if (union > 0f) inter / union else 0f
    } else 0f

    // Bounded Levenshtein ratio for short labels / minor wording changes
    val editScore = if (numNormA.length <= 64 && numNormB.length <= 64) {
      val dist = levenshtein(numNormA, numNormB)
      val maxLen = max(numNormA.length, numNormB.length).coerceAtLeast(1)
      (1f - (dist.toFloat() / maxLen.toFloat())).coerceIn(0f, 1f)
    } else 0f

    return max(containmentScore, max(jaccardScore, editScore))
  }

  internal fun normalizeText(raw: String): String {
    val cleaned = punctuationRegex.replace(raw.lowercase().trim(), " ")
    return multiSpaceRegex.replace(cleaned, " ").trim()
  }

  internal fun normalizeHrefPath(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isBlank() || trimmed == "#" || trimmed.startsWith("javascript:", ignoreCase = true)) return ""
    val withoutQuery = trimmed.substringBefore('?').substringBefore('#')
    val afterScheme = if (withoutQuery.contains("://")) {
      val idx = withoutQuery.indexOf('/', startIndex = withoutQuery.indexOf("://") + 3)
      if (idx >= 0) withoutQuery.substring(idx) else "/"
    } else {
      withoutQuery
    }
    return afterScheme.lowercase().trimEnd('/').ifBlank { "/" }
  }

  private fun pathSegmentOverlap(pathA: String, pathB: String): Float {
    val segA = pathA.split('/').filter { it.isNotBlank() }.map { digitsRegex.replace(it, "#") }
    val segB = pathB.split('/').filter { it.isNotBlank() }.map { digitsRegex.replace(it, "#") }
    if (segA.isEmpty() || segB.isEmpty()) return 0f
    val inter = segA.toSet().intersect(segB.toSet()).size.toFloat()
    val union = segA.toSet().union(segB.toSet()).size.toFloat()
    return if (union > 0f) inter / union else 0f
  }

  internal fun isSmartCategoryCompatible(recorded: String, live: String): Boolean {
    if (recorded == live) return true
    if (recorded == ElementCategory.OTHER.name || live == ElementCategory.OTHER.name) return true
    val textInputSet = setOf(
      ElementCategory.TEXT_INPUT.name,
      ElementCategory.SEARCH_INPUT.name,
      ElementCategory.EMAIL_INPUT.name,
      ElementCategory.NUMBER_INPUT.name,
      ElementCategory.TEXTAREA.name,
    )
    if (recorded in textInputSet && live in textInputSet) return true
    val clickableSet = setOf(
      ElementCategory.BUTTON.name,
      ElementCategory.LINK.name,
      ElementCategory.ARIA_INTERACTIVE.name,
      ElementCategory.IMAGE.name,
    )
    if (recorded in clickableSet && live in clickableSet) return true
    return false
  }

  private fun levenshtein(a: String, b: String): Int {
    if (a == b) return 0
    if (a.isEmpty()) return b.length
    if (b.isEmpty()) return a.length
    var prev = IntArray(b.length + 1) { it }
    var curr = IntArray(b.length + 1)
    for (i in 1..a.length) {
      curr[0] = i
      for (j in 1..b.length) {
        val cost = if (a[i - 1] == b[j - 1]) 0 else 1
        curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
      }
      val tmp = prev
      prev = curr
      curr = tmp
    }
    return prev[b.length]
  }

  private fun JSONObject.optCleanString(key: String): String? =
    if (isNull(key)) null else optString(key, "").takeIf { it.isNotBlank() && it != "null" }
}
