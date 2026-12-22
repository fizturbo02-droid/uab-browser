package com.uab.core

import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

object UrlNormalizer {
  const val INTERNAL_HOME_URL = "uab://home"

  private val domainRegex =
    Regex("^[a-zA-Z0-9-]+(\\.[a-zA-Z0-9-]+)*\\.[a-zA-Z]{2,}(:\\d{1,5})?([/?#].*)?$")
  private val localhostRegex =
    Regex("^localhost(:\\d{1,5})?([/?#].*)?$", RegexOption.IGNORE_CASE)
  private val ipv4CandidateRegex =
    Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})(:\\d{1,5})?([/?#].*)?$")

  fun normalizeInput(
    rawInput: String,
    searchEngine: SearchEngine = SearchEngine.DUCKDUCKGO,
    httpsOnly: Boolean = true,
  ): String {
    val trimmed = rawInput.trim()
    if (trimmed.isEmpty() || trimmed.equals(INTERNAL_HOME_URL, ignoreCase = true)) {
      return INTERNAL_HOME_URL
    }
    if (trimmed.equals("about:blank", ignoreCase = true)) {
      return INTERNAL_HOME_URL
    }

    val lower = trimmed.lowercase()
    if (lower.startsWith("https://")) {
      return "https://" + trimmed.substring(8)
    }
    if (lower.startsWith("http://")) {
      return if (httpsOnly) {
        "https://" + trimmed.substring(7)
      } else {
        "http://" + trimmed.substring(7)
      }
    }
    if (lower.startsWith("javascript:") || lower.startsWith("file:") || lower.startsWith("content:")) {
      // Block unsafe direct address bar schemes in Milestone 1
      val encoded = URLEncoder.encode(trimmed, StandardCharsets.UTF_8.name())
      return searchEngine.buildSearchUrl(encoded)
    }

    if (!trimmed.contains(' ')) {
      val isLocalhost = localhostRegex.matches(trimmed)
      val isIpv4 = isValidIpv4Candidate(trimmed)
      if (isLocalhost || isIpv4) {
        val scheme = if (httpsOnly) "https://" else "http://"
        return "$scheme$trimmed"
      }
      if (domainRegex.matches(trimmed)) {
        return "https://$trimmed"
      }
    }

    val encoded = URLEncoder.encode(trimmed, StandardCharsets.UTF_8.name())
    return searchEngine.buildSearchUrl(encoded)
  }

  private fun isValidIpv4Candidate(input: String): Boolean {
    val match = ipv4CandidateRegex.matchEntire(input) ?: return false
    for (i in 1..4) {
      val octet = match.groupValues[i].toIntOrNull() ?: return false
      if (octet !in 0..255) return false
    }
    val portGroup = match.groupValues[5]
    if (portGroup.isNotEmpty()) {
      val port = portGroup.removePrefix(":").toIntOrNull() ?: return false
      if (port !in 1..65535) return false
    }
    return true
  }

  fun upgradeToHttpsIfNeeded(url: String, httpsOnly: Boolean): String {
    if (!httpsOnly) return url
    return if (url.startsWith("http://", ignoreCase = true)) {
      "https://" + url.substring(7)
    } else {
      url
    }
  }

  fun downgradeToHttp(url: String): String {
    val trimmed = url.trim()
    return if (trimmed.startsWith("https://", ignoreCase = true)) {
      "http://" + trimmed.substring(8)
    } else {
      trimmed
    }
  }

  fun extractHost(url: String): String {
    if (url == INTERNAL_HOME_URL) return "Start"
    val trimmed = url.trim()
    val targetForUri = if (trimmed.startsWith("blob:", ignoreCase = true)) {
      trimmed.substring(5)
    } else {
      trimmed
    }
    return runCatching { URI(targetForUri).host?.removePrefix("www.") ?: url }.getOrDefault(url)
  }

  fun isSecureUrl(url: String): Boolean {
    val trimmed = url.trim()
    return trimmed.startsWith("https://", ignoreCase = true) ||
      trimmed.startsWith("blob:https://", ignoreCase = true) ||
      trimmed == INTERNAL_HOME_URL
  }

  /**
   * Validates `blob:` navigations (in-memory Web Object URLs) against browser security policy:
   * - Permits `blob:https://<host>/...` (and `blob:http://<host>/...` when [httpsOnly] is false).
   * - Permits opaque sandboxed-iframe `blob:null/<id>` strictly in subframes (![isForMainFrame]).
   * - Rejects nested dangerous/non-web schemes (`blob:file:`, `blob:content:`, `blob:javascript:`,
   *   `blob:data:`, `blob:blob:`), whitespace/control chars, and oversized URLs.
   */
  fun isSafeBlobNavigationUrl(
    rawUrl: String?,
    isForMainFrame: Boolean,
    httpsOnly: Boolean,
  ): Boolean {
    val trimmed = rawUrl?.trim().orEmpty()
    if (!trimmed.startsWith("blob:", ignoreCase = true) || trimmed.length > 2048) {
      return false
    }
    if (trimmed.any { it.isISOControl() || it.isWhitespace() }) {
      return false
    }
    val inner = trimmed.substring(5)
    if (inner.isEmpty()) return false
    val lowerInner = inner.lowercase()

    if (lowerInner.startsWith("null/")) {
      if (isForMainFrame) return false
      val opaqueSuffix = inner.substring(5)
      return opaqueSuffix.isNotEmpty() && !opaqueSuffix.contains(':') && !opaqueSuffix.contains("//")
    }

    val schemeAllowedByPrefix = lowerInner.startsWith("https://") ||
      (!httpsOnly && lowerInner.startsWith("http://"))
    if (!schemeAllowedByPrefix) {
      return false
    }

    return runCatching {
      val uri = URI(inner)
      val innerScheme = uri.scheme?.lowercase()
      val schemeOk = innerScheme == "https" || (!httpsOnly && innerScheme == "http")
      schemeOk && !uri.host.isNullOrBlank()
    }.getOrDefault(false)
  }

  /**
   * Returns true only when [rawUrl] is a syntactically valid http:// or https:// website URL
   * with a non-blank host (rejects javascript:, file:, data:, content:, about:, uab://).
   */
  fun isValidHttpOrHttpsUrl(rawUrl: String): Boolean {
    val trimmed = rawUrl.trim()
    if (trimmed.isBlank() || trimmed.length > 2048) return false
    val lower = trimmed.lowercase()
    if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
    return runCatching {
      val uri = URI(trimmed)
      val scheme = uri.scheme?.lowercase()
      (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }.getOrDefault(false)
  }

  /**
   * Normalizes a user-entered starting website address for automations.
   * - Blank input returns "".
   * - Rejects unsafe schemes (javascript:, file:, data:, content:, about:, uab://) by returning null.
   * - Prepends https:// when the user enters a bare domain/path (e.g. "example.com/login").
   * - Preserves full path, query string, and hash fragment.
   */
  fun normalizeStartUrl(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.length > 2048 || trimmed.any { it.isWhitespace() }) return null
    val lower = trimmed.lowercase()
    if (
      lower.startsWith("javascript:") ||
      lower.startsWith("file:") ||
      lower.startsWith("data:") ||
      lower.startsWith("content:") ||
      lower.startsWith("about:") ||
      lower.startsWith("uab://")
    ) {
      return null
    }
    val candidate = when {
      lower.startsWith("https://") -> "https://" + trimmed.substring(8)
      lower.startsWith("http://") -> "http://" + trimmed.substring(7)
      domainRegex.matches(trimmed) || localhostRegex.matches(trimmed) || isValidIpv4Candidate(trimmed) -> "https://$trimmed"
      else -> return null
    }
    return if (isValidHttpOrHttpsUrl(candidate)) candidate else null
  }

  /**
   * Compares two web URLs to decide whether the browser is already at the exact target page
   * (case-insensitive scheme/host, normalized root trailing slash, exact path & query match).
   */
  fun isSameNavigationTarget(currentUrl: String, targetUrl: String): Boolean {
    val cur = currentUrl.trim()
    val tgt = targetUrl.trim()
    if (cur.isBlank() || tgt.isBlank()) return false
    if (cur == tgt) return true
    return runCatching {
      val u1 = URI(cur)
      val u2 = URI(tgt)
      val s1 = u1.scheme?.lowercase().orEmpty()
      val s2 = u2.scheme?.lowercase().orEmpty()
      val h1 = u1.host?.lowercase().orEmpty()
      val h2 = u2.host?.lowercase().orEmpty()
      val p1 = (u1.rawPath?.takeIf { it.isNotEmpty() } ?: "/").let { if (it.length > 1) it.trimEnd('/') else it }
      val p2 = (u2.rawPath?.takeIf { it.isNotEmpty() } ?: "/").let { if (it.length > 1) it.trimEnd('/') else it }
      val port1 = if (u1.port == -1) (if (s1 == "https") 443 else 80) else u1.port
      val port2 = if (u2.port == -1) (if (s2 == "https") 443 else 80) else u2.port
      val q1 = u1.rawQuery.orEmpty()
      val q2 = u2.rawQuery.orEmpty()
      s1 == s2 && h1 == h2 && port1 == port2 && p1 == p2 && q1 == q2
    }.getOrDefault(false)
  }
}
