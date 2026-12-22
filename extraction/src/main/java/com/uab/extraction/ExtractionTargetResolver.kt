package com.uab.extraction

import com.uab.core.AppResult
import com.uab.core.UabError
import java.net.URI

/**
 * Validates target URL/domain constraints and profile compatibility before executing an extraction.
 */
object ExtractionTargetResolver {

  fun validatePageConstraints(
    definition: ExtractionDefinition,
    currentUrl: String,
    activeProfileId: String,
    enforceDomainConstraints: Boolean = true,
  ): AppResult<Unit> {
    // Extraction definitions are universal across all profiles and can run in any active profile.

    if (!enforceDomainConstraints) return AppResult.Success(Unit)

    val domainConstraint = definition.targetDomain.trim().lowercase()
    if (domainConstraint.isNotBlank()) {
      val host = extractHost(currentUrl)
      if (host.isBlank() || (host != domainConstraint && !host.endsWith(".$domainConstraint"))) {
        return AppResult.Failure(
          UabError.Validation(
            "Current page host '${host.ifBlank { "unknown" }}' does not match required domain '$domainConstraint'."
          )
        )
      }
    }

    val urlPattern = definition.targetUrlPattern.trim()
    if (urlPattern.isNotBlank()) {
      if (!matchesGlob(currentUrl, urlPattern)) {
        return AppResult.Failure(
          UabError.Validation(
            "Current page URL does not match target URL pattern '$urlPattern'."
          )
        )
      }
    }

    return AppResult.Success(Unit)
  }

  fun extractHost(rawUrl: String): String {
    if (rawUrl.isBlank()) return ""
    return runCatching {
      URI(rawUrl).host?.lowercase().orEmpty()
    }.getOrDefault("")
  }

  fun matchesGlob(value: String, pattern: String): Boolean {
    if (pattern == "*") return true
    val regexStr = buildString {
      append("^")
      for (ch in pattern) {
        when (ch) {
          '*' -> append(".*")
          '?' -> append('.')
          '.', '+', '(', ')', '[', ']', '{', '}', '^', '$', '|', '\\' -> {
            append('\\')
            append(ch)
          }
          else -> append(ch)
        }
      }
      append("$")
    }
    return runCatching {
      Regex(regexStr, RegexOption.IGNORE_CASE).matches(value)
    }.getOrDefault(false)
  }
}
