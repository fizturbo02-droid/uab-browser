package com.uab.browser

import com.uab.recorder.VaultUploadSelectionMode
import com.uab.storage.entities.MediaVaultEntity
import com.uab.storage.entities.MediaVaultItemEntity
import com.uab.storage.entities.VaultSourceType
import java.net.URI
import java.util.Locale

data class VaultImportResult(
  val importedCount: Int,
  val totalBytesCopied: Long,
  val importedNames: List<String> = emptyList(),
  val skippedReasons: List<String> = emptyList(),
)

/**
 * Pure-JVM validation, filename sanitization, domain-pattern matching, and automation selection
 * helpers for Upload Vaults.
 *
 * Intentionally avoids `android.util.Log` and `android.net.Uri` so all rules can be unit-tested
 * directly on the JVM without Robolectric stubs.
 */
object MediaVaultRules {
  const val VAULTS_ROOT_DIR_NAME: String = "uab_vaults"
  const val MAX_VAULT_FILE_COUNT: Int = 200
  const val MAX_VAULT_SINGLE_FILE_BYTES: Long = BrowserFileSecurityPolicy.MAX_UPLOAD_SINGLE_FILE_BYTES
  const val MAX_VAULT_TOTAL_BYTES: Long = 500L * 1024L * 1024L
  const val MAX_AUTOMATION_UPLOAD_FILES: Int = BrowserFileSecurityPolicy.MAX_UPLOAD_FILE_COUNT

  fun sanitizeVaultDisplayName(rawName: String?, fallbackMimeType: String? = null): String {
    return BrowserFileSecurityPolicy.sanitizeFilename(
      rawName = rawName,
      fallbackMimeType = fallbackMimeType,
    )
  }

  fun resolveDuplicateFilename(
    desiredName: String,
    existingNames: Collection<String>,
  ): String {
    return BrowserFileSecurityPolicy.resolveDuplicateFilename(
      desiredFilename = desiredName,
      existingFilenames = existingNames,
    )
  }

  fun isBlockedExecutableFile(
    displayName: String,
    mimeType: String?,
  ): Boolean {
    return BrowserFileSecurityPolicy.classifyDangerousDownload(
      filename = displayName,
      mimeType = mimeType,
    ).isHardBlocked
  }

  fun sanitizeVaultName(rawName: String?): String {
    val cleaned = rawName.orEmpty()
      .replace(Regex("[\\u0000-\\u001F\\u007F-\\u009F]"), "")
      .replace(Regex("\\s+"), " ")
      .trim()
      .take(60)
    return cleaned.ifBlank { "Untitled Vault" }
  }

  fun normalizeDomainPattern(rawPattern: String?): String {
    val trimmed = rawPattern.orEmpty().trim().lowercase(Locale.ROOT)
    if (trimmed.isBlank()) return ""
    val withoutScheme = trimmed
      .removePrefix("https://")
      .removePrefix("http://")
      .substringBefore('/')
      .substringBefore('?')
      .substringBefore('#')
      .substringBefore(':')
      .trim()
    return withoutScheme.trimStart('.')
  }

  fun extractHostFromOrigin(originOrUrl: String?): String {
    val raw = originOrUrl.orEmpty().trim()
    if (raw.isBlank() || raw == "unknown-origin") return ""
    val candidate = if (raw.contains("://")) raw else "https://$raw"
    val parsed = runCatching { URI(candidate).host?.lowercase(Locale.ROOT) }.getOrNull()
    if (!parsed.isNullOrBlank()) return parsed
    return normalizeDomainPattern(raw)
  }

  /**
   * Matches a website origin/URL against a vault's `defaultDomainPattern`.
   * Supports exact host (`studio.example.com`), wildcard prefix (`*.example.com`),
   * bare domain suffix (`example.com` matches `sub.example.com`), and comma-separated patterns.
   */
  fun matchesDomainPattern(origin: String?, pattern: String?): Boolean {
    val host = extractHostFromOrigin(origin)
    if (host.isBlank()) return false
    val rawPatterns = pattern.orEmpty()
      .split(',', ';', ' ')
      .map { it.trim().lowercase(Locale.ROOT) }
      .filter { it.isNotBlank() }
    if (rawPatterns.isEmpty()) return false

    return rawPatterns.any { token ->
      val normalized = normalizeDomainPattern(
        if (token.startsWith("*.")) token.removePrefix("*.") else token
      )
      if (normalized.isBlank()) {
        false
      } else if (token.startsWith("*.")) {
        host == normalized || host.endsWith(".$normalized")
      } else {
        host == normalized || host.endsWith(".$normalized")
      }
    }
  }

  /**
   * Resolves the preferred vault for an upload request on [origin] in [profileId]:
   * 1. Active profile vault whose `defaultDomainPattern` matches the website origin
   * 2. Any shared vault (`profileId == null`) matching the website origin
   * 3. Active profile vault marked `isDefault`
   * 4. Shared vault marked `isDefault`
   * 5. First matching profile/shared vault
   */
  fun resolvePreferredVault(
    origin: String?,
    profileId: String?,
    vaults: List<MediaVaultEntity>,
  ): MediaVaultEntity? {
    if (vaults.isEmpty()) return null
    val profileVaults = if (profileId != null) vaults.filter { it.profileId == profileId } else emptyList()
    val sharedVaults = vaults.filter { it.profileId == null }

    // 1. Active profile vault matching origin
    profileVaults.firstOrNull { matchesDomainPattern(origin, it.defaultDomainPattern) }?.let { return it }
    // 2. Any shared vault matching origin
    sharedVaults.firstOrNull { matchesDomainPattern(origin, it.defaultDomainPattern) }?.let { return it }
    // 3. Active profile vault marked isDefault
    profileVaults.firstOrNull { it.isDefault }?.let { return it }
    // 4. Shared vault marked isDefault
    sharedVaults.firstOrNull { it.isDefault }?.let { return it }
    // 5. First matching profile or shared vault
    return profileVaults.firstOrNull() ?: sharedVaults.firstOrNull()
  }

  fun vaultsVisibleToProfile(
    profileId: String?,
    vaults: List<MediaVaultEntity>,
  ): List<MediaVaultEntity> {
    if (profileId == null) return vaults
    return vaults.filter { it.profileId == null || it.profileId == profileId }
  }

  fun matchesAcceptRestrictions(
    displayName: String,
    mimeType: String?,
    normalizedAccepts: List<String>,
  ): Boolean = BrowserFileSecurityPolicy.matchesAcceptRestrictions(
    displayName = displayName,
    mimeType = mimeType,
    normalizedAccepts = normalizedAccepts,
  )

  fun normalizeRawAcceptList(rawAcceptTypes: List<String>): List<String> = rawAcceptTypes
    .flatMap { it.split(',') }
    .map { it.trim().lowercase(Locale.ROOT) }
    .filter { it.isNotBlank() }

  /**
   * Selects matching vault items for an `UPLOAD_FROM_VAULT` automation step.
   */
  fun selectVaultItemsForAutomation(
    items: List<MediaVaultItemEntity>,
    selectionMode: VaultUploadSelectionMode,
    pattern: String?,
    maxFiles: Int,
    rawAcceptTypes: List<String> = emptyList(),
  ): List<MediaVaultItemEntity> {
    if (items.isEmpty()) return emptyList()
    val limit = maxFiles.coerceIn(1, MAX_AUTOMATION_UPLOAD_FILES)
    val accepts = normalizeRawAcceptList(rawAcceptTypes)
    val acceptFiltered = if (accepts.isEmpty()) {
      items
    } else {
      items.filter { matchesAcceptRestrictions(it.displayName, it.mimeType, accepts) }
    }
    if (acceptFiltered.isEmpty()) return emptyList()

    val cleanPattern = pattern.orEmpty().trim()
    val selected = when (selectionMode) {
      VaultUploadSelectionMode.LATEST -> {
        acceptFiltered.sortedByDescending { it.addedAtMillis }
      }
      VaultUploadSelectionMode.FIRST -> {
        acceptFiltered.sortedBy { it.addedAtMillis }
      }
      VaultUploadSelectionMode.SPECIFIC_FILE -> {
        if (cleanPattern.isBlank()) {
          emptyList()
        } else {
          val exact = acceptFiltered.filter { it.displayName.equals(cleanPattern, ignoreCase = true) }
          if (exact.isNotEmpty()) {
            exact.sortedByDescending { it.addedAtMillis }
          } else {
            acceptFiltered
              .filter { it.displayName.contains(cleanPattern, ignoreCase = true) }
              .sortedByDescending { it.addedAtMillis }
          }
        }
      }
      VaultUploadSelectionMode.MATCH_PATTERN -> {
        if (cleanPattern.isBlank()) {
          acceptFiltered.sortedByDescending { it.addedAtMillis }
        } else {
          val regex = wildcardToRegex(cleanPattern)
          acceptFiltered
            .filter { item ->
              regex.matches(item.displayName) || item.displayName.contains(cleanPattern, ignoreCase = true)
            }
            .sortedByDescending { it.addedAtMillis }
        }
      }
    }
    return selected.take(limit)
  }

  private fun wildcardToRegex(wildcard: String): Regex {
    val sb = StringBuilder("^")
    for (ch in wildcard) {
      when (ch) {
        '*' -> sb.append(".*")
        '?' -> sb.append('.')
        '.', '(', ')', '+', '|', '^', '$', '[', ']', '{', '}', '\\' -> sb.append('\\').append(ch)
        else -> sb.append(ch)
      }
    }
    sb.append('$')
    return Regex(sb.toString(), RegexOption.IGNORE_CASE)
  }

  fun isSafeVaultRelativePath(relativePath: String): Boolean {
    if (relativePath.isBlank()) return false
    if (relativePath.startsWith("/") || relativePath.startsWith("\\")) return false
    if (relativePath.contains("..")) return false
    if (relativePath.contains('\u0000')) return false
    return true
  }

  fun isAppVault(vault: MediaVaultEntity): Boolean = vault.sourceType == VaultSourceType.APP_VAULT

  fun isSafTreeVault(vault: MediaVaultEntity): Boolean = vault.sourceType == VaultSourceType.SAF_TREE

  fun formatFileSize(bytes: Long): String {
    if (bytes < 0L) return "Unknown"
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f GB", gb)
  }
}
