package com.uab.inspector

object DomSelectorGenerator {
  private val dynamicClassPattern = Regex(
    """^(css-[a-z0-9]+|sc-[a-zA-Z0-9]+|jss\d+|emotion-[a-z0-9]+|chakra-[a-z0-9-]+|svelte-[a-z0-9]+|ng-tns-c\d+-\d+|_ngcontent-[a-z0-9-]+|_nghost-[a-z0-9-]+|r-[a-z0-9]{5,}|x[a-z0-9]{6,}|_[a-zA-Z0-9]{5,}|[a-z]{1,3}_[a-f0-9]{4,}|makeStyles-[a-zA-Z0-9-]+)$"""
  )
  private val dynamicIdPattern = Regex(
    """^(:r[0-9a-z]+:|react-select-\d+.*|react-aria\d+.*|headlessui-[a-z-]+-\d+.*|radix-:?[a-z0-9]+:?|ember\d+|mui-[0-9]+|comp-[a-z0-9]{6,}|[a-z_-]*[0-9]{5,}[a-z0-9_-]*|[a-f0-9]{8}-[a-f0-9]{4}-.*|[a-f0-9]{12,})$""",
    RegexOption.IGNORE_CASE,
  )
  private val digitTokenPattern = Regex("""\d{4,}""")

  fun isLikelyDynamicClass(className: String): Boolean {
    val trimmed = className.trim()
    if (trimmed.isBlank()) return true
    if (trimmed.length > 40) return true
    if (dynamicClassPattern.matches(trimmed)) return true
    // Detect CSS Modules hashed suffixes (e.g. Button_root__a1B2c, Card__3f9a1) while preserving readable BEM (card__title)
    val dblIdx = trimmed.indexOf("__")
    if (dblIdx > 0 && dblIdx + 2 < trimmed.length) {
      val suffix = trimmed.substring(dblIdx + 2)
      if (suffix.length >= 4 && (suffix.any { it.isDigit() } || (suffix.any { it.isUpperCase() } && suffix.any { it.isLowerCase() }))) {
        return true
      }
    }
    // Detect obfuscated mixed-case/alphanumeric utility hashes (e.g. aB3x9K, gLFyf2) without rejecting clean kebab-case words
    if (!trimmed.contains('-') && !trimmed.contains('_') && trimmed.length in 5..14) {
      val hasUpper = trimmed.any { it.isUpperCase() }
      val hasLower = trimmed.any { it.isLowerCase() }
      val hasDigit = trimmed.any { it.isDigit() }
      if (hasUpper && hasLower && hasDigit) return true
    }
    return false
  }

  fun isLikelyDynamicId(id: String): Boolean {
    val trimmed = id.trim()
    if (trimmed.isBlank()) return true
    if (trimmed.length > 48) return true
    if (dynamicIdPattern.matches(trimmed)) return true
    if (digitTokenPattern.containsMatchIn(trimmed)) return true
    return false
  }

  fun escapeCssIdentifier(raw: String): String =
    buildString(raw.length + 4) {
      for (ch in raw) {
        when {
          ch.isLetterOrDigit() || ch == '-' || ch == '_' -> append(ch)
          ch.code < 0x20 || ch == '\u007F' -> Unit
          else -> {
            append('\\')
            append(ch)
          }
        }
      }
    }

  fun escapeCssAttributeValue(raw: String): String =
    raw.replace("\\", "\\\\").replace("\"", "\\\"")

  fun escapeXPathLiteral(raw: String): String {
    if (!raw.contains('\'')) return "'$raw'"
    if (!raw.contains('"')) return "\"$raw\""
    val parts = raw.split('\'')
    return parts.joinToString(prefix = "concat(", separator = ", \"'\", ", postfix = ")") { "'$it'" }
  }

  /**
   * Computes confidence score for a selector based on strategy stability and verified DOM uniqueness.
   */
  fun computeConfidence(
    type: SelectorType,
    rawValue: String,
    isVerifiedUnique: Boolean,
    matchCount: Int,
  ): Float {
    val base = when (type) {
      SelectorType.ID -> if (isLikelyDynamicId(rawValue.removePrefix("#").replace("\\", ""))) 0.44f else 0.96f
      SelectorType.ATTRIBUTE -> 0.91f
      SelectorType.NAME -> 0.87f
      SelectorType.SHADOW_PIERCING -> 0.82f
      SelectorType.CLASS_LIST -> 0.74f
      SelectorType.CSS -> 0.78f
      SelectorType.CSS_STRUCTURAL -> 0.68f
      SelectorType.XPATH -> 0.76f
      SelectorType.SEMANTIC, SelectorType.ACCESSIBLE_NAME -> 0.60f
    }
    return when {
      isVerifiedUnique && matchCount == 1 -> base.coerceIn(0.1f, 1.0f)
      matchCount > 1 -> (base * 0.55f).coerceIn(0.1f, 0.75f)
      matchCount == 0 -> 0.1f
      else -> (base * 0.7f).coerceIn(0.1f, 0.8f)
    }
  }

  /**
   * Normalizes and ranks candidate selectors, ensuring `isVerifiedUnique` is ONLY true when
   * `matchCount == 1` was actually verified against the DOM.
   */
  fun normalizeAndRank(candidates: List<ElementSelector>): List<ElementSelector> {
    if (candidates.isEmpty()) return emptyList()
    return candidates
      .asSequence()
      .filter { it.value.isNotBlank() }
      .map { selector ->
        val verifiedUnique = selector.isVerifiedUnique && selector.matchCount == 1
        val rankedConfidence = computeConfidence(
          type = selector.type,
          rawValue = selector.value,
          isVerifiedUnique = verifiedUnique,
          matchCount = selector.matchCount,
        )
        selector.copy(
          value = selector.value.trim(),
          isVerifiedUnique = verifiedUnique,
          confidence = rankedConfidence,
        )
      }
      .distinctBy { it.type to it.value }
      .sortedWith(
        compareByDescending<ElementSelector> { it.isVerifiedUnique }
          .thenByDescending { it.confidence }
          .thenBy { it.value.length }
      )
      .toList()
  }

  fun pickPreferredCssSelector(selectors: List<ElementSelector>, fallbackCss: String): String =
    selectors.firstOrNull {
      it.type in setOf(
        SelectorType.ID,
        SelectorType.ATTRIBUTE,
        SelectorType.NAME,
        SelectorType.CLASS_LIST,
        SelectorType.CSS,
        SelectorType.CSS_STRUCTURAL,
        SelectorType.SHADOW_PIERCING,
      ) && it.isVerifiedUnique
    }?.value
      ?: fallbackCss.ifBlank {
        selectors.firstOrNull { it.type != SelectorType.XPATH && it.type != SelectorType.SEMANTIC }?.value.orEmpty()
      }

  fun pickPreferredXPath(selectors: List<ElementSelector>, fallbackXPath: String): String =
    selectors.firstOrNull { it.type == SelectorType.XPATH && it.isVerifiedUnique }?.value
      ?: fallbackXPath.ifBlank {
        selectors.firstOrNull { it.type == SelectorType.XPATH }?.value.orEmpty()
      }
}
