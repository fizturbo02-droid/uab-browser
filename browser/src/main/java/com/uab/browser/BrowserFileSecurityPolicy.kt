package com.uab.browser

import android.webkit.MimeTypeMap
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * Security and validation rules for Milestone 12 Native Browser File Handling.
 *
 * Guarantees:
 * - Filename sanitization removes traversal sequences, control characters, BiDi overrides, and reserved symbols.
 * - Hard-blocks Android dynamic-code / installer binaries (.apk, .aab, .dex, .jar, .so) per Play & UAB safety policy.
 * - Flags high-risk executables/scripts for explicit user warning (never silently downloaded).
 * - Sanitizes download URLs so credentials, tokens, and session parameters are never stored in history or logs.
 * - Validates upload URIs strictly to SAF `content://` scheme (no raw `file://` filesystem exposure).
 */
object BrowserFileSecurityPolicy {
  const val MAX_UPLOAD_FILE_COUNT: Int = 20
  const val MAX_UPLOAD_SINGLE_FILE_BYTES: Long = 50L * 1024L * 1024L
  const val MAX_UPLOAD_TOTAL_BYTES: Long = 100L * 1024L * 1024L
  const val MAX_DOWNLOAD_SIZE_BYTES: Long = 250L * 1024L * 1024L
  const val MAX_FILENAME_LENGTH: Int = 120
  const val MAX_DIALOG_MESSAGE_LENGTH: Int = 1000
  const val MAX_URL_STORAGE_LENGTH: Int = 512

  private val HARD_BLOCKED_EXTENSIONS = setOf(
    "apk", "apks", "apkm", "xapk", "aab", "dex", "odex", "vdex", "jar", "so",
  )

  private val HARD_BLOCKED_MIME_TYPES = setOf(
    "application/vnd.android.package-archive",
    "application/java-archive",
    "application/x-dex",
    "application/x-sharedlib",
  )

  private val DANGEROUS_WARNING_EXTENSIONS = setOf(
    "exe", "msi", "msp", "bat", "cmd", "sh", "bash", "zsh", "ps1", "vbs", "vbe",
    "js", "jse", "mjs", "scr", "com", "pif", "hta", "reg", "dmg", "pkg", "deb", "rpm", "elf", "bin",
  )

  private val DANGEROUS_WARNING_MIME_TYPES = setOf(
    "application/x-msdownload",
    "application/x-msdos-program",
    "application/x-msi",
    "application/x-executable",
    "application/x-sh",
    "application/x-shellscript",
    "application/x-bat",
    "application/x-dosexec",
    "application/x-apple-diskimage",
  )

  private val SENSITIVE_QUERY_KEYS = setOf(
    "token", "access_token", "id_token", "refresh_token", "auth", "authorization",
    "key", "api_key", "apikey", "secret", "password", "passwd", "pwd", "sig",
    "signature", "session", "sessionid", "sid", "cookie", "jwt", "code", "credential",
    "x-amz-signature", "x-amz-credential", "x-amz-security-token",
  )

  private val EXTENSION_TO_MIME = mapOf(
    "pdf" to "application/pdf",
    "txt" to "text/plain",
    "csv" to "text/csv",
    "json" to "application/json",
    "xml" to "application/xml",
    "html" to "text/html",
    "htm" to "text/html",
    "png" to "image/png",
    "jpg" to "image/jpeg",
    "jpeg" to "image/jpeg",
    "gif" to "image/gif",
    "webp" to "image/webp",
    "svg" to "image/svg+xml",
    "mp4" to "video/mp4",
    "webm" to "video/webm",
    "mp3" to "audio/mpeg",
    "wav" to "audio/wav",
    "zip" to "application/zip",
    "doc" to "application/msword",
    "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "xls" to "application/vnd.ms-excel",
    "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
  )

  private val MIME_TO_EXTENSION = mapOf(
    "application/pdf" to "pdf",
    "text/plain" to "txt",
    "text/csv" to "csv",
    "application/json" to "json",
    "application/xml" to "xml",
    "text/html" to "html",
    "image/png" to "png",
    "image/jpeg" to "jpg",
    "image/gif" to "gif",
    "image/webp" to "webp",
    "video/mp4" to "mp4",
    "audio/mpeg" to "mp3",
    "application/zip" to "zip",
  )

  private val BIDI_AND_CONTROL_REGEX = Regex("[\\u0000-\\u001F\\u007F-\\u009F\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")
  private val RESERVED_FILENAME_CHARS = Regex("[\\\\/:*?\"<>|]")

  fun extractOrigin(rawUrl: String?): String {
    if (rawUrl.isNullOrBlank()) return "unknown-origin"
    return try {
      val trimmed = rawUrl.trim()
      val candidate = if (trimmed.startsWith("blob:", ignoreCase = true)) {
        trimmed.substring(5).trim()
      } else {
        trimmed
      }
      val uri = URI(candidate)
      val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return "unknown-origin"
      if (scheme != "http" && scheme != "https") return "unknown-origin"
      val host = uri.host?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() } ?: return "unknown-origin"
      val port = uri.port
      val defaultPort = (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
      if (port > 0 && !defaultPort) "$scheme://$host:$port" else "$scheme://$host"
    } catch (_: Throwable) {
      "unknown-origin"
    }
  }

  fun sanitizeUrlForStorage(rawUrl: String?): String {
    if (rawUrl.isNullOrBlank()) return ""
    return try {
      val trimmed = rawUrl.trim()
      val isBlob = trimmed.startsWith("blob:", ignoreCase = true)
      val candidate = if (isBlob) trimmed.substring(5).trim() else trimmed
      val uri = URI(candidate)
      val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return ""
      if (scheme != "http" && scheme != "https") {
        return if (isBlob) "blob://[blocked]" else "$scheme://[blocked]"
      }
      val host = uri.host?.lowercase(Locale.ROOT) ?: return ""
      val portPart = if (uri.port > 0) ":${uri.port}" else ""
      val pathPart = uri.rawPath.orEmpty()
      val queryPart = uri.rawQuery?.let { rawQuery ->
        val redactedParams = rawQuery.split("&")
          .filter { it.isNotBlank() }
          .map { pair ->
            val eqIdx = pair.indexOf('=')
            val key = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val lowerKey = key.lowercase(Locale.ROOT)
            val isSensitive = SENSITIVE_QUERY_KEYS.any { sensitive ->
              lowerKey == sensitive || lowerKey.contains(sensitive)
            }
            if (isSensitive) "$key=[REDACTED]" else pair
          }
        if (redactedParams.isEmpty()) "" else "?${redactedParams.joinToString("&")}"
      }.orEmpty()
      val sanitizedBase = "$scheme://$host$portPart$pathPart$queryPart"
      (if (isBlob) "blob:$sanitizedBase" else sanitizedBase).take(MAX_URL_STORAGE_LENGTH)
    } catch (_: Throwable) {
      val trimmed = rawUrl.trim()
      if (trimmed.startsWith("blob:", ignoreCase = true)) {
        "blob://[blocked]"
      } else {
        trimmed.substringBefore('?').substringBefore('#').take(MAX_URL_STORAGE_LENGTH)
      }
    }
  }

  fun validateDownloadUrl(rawUrl: String?, httpsOnly: Boolean): String? {
    if (rawUrl.isNullOrBlank()) return "Download URL is empty."
    val uri = runCatching { URI(rawUrl.trim()) }.getOrNull()
      ?: return "Download URL is malformed and cannot be processed."
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    return when {
      scheme == "https" -> if (uri.host.isNullOrBlank()) "Download URL is missing a valid host." else null
      scheme == "http" -> when {
        uri.host.isNullOrBlank() -> "Download URL is missing a valid host."
        httpsOnly -> "Insecure HTTP download blocked while HTTPS-Only mode is enabled."
        else -> null
      }
      else -> "Unsupported or unsafe download scheme '$scheme'. Only HTTPS/HTTP downloads are allowed."
    }
  }

  fun detectFilename(
    url: String,
    contentDisposition: String?,
    mimeType: String?,
  ): String {
    val fromDisposition = extractFilenameFromContentDisposition(contentDisposition)
    if (!fromDisposition.isNullOrBlank()) {
      return sanitizeFilename(fromDisposition, mimeType)
    }

    val fromUrl = runCatching {
      val path = URI(url.trim()).rawPath.orEmpty().trimEnd('/')
      val lastSegment = path.substringAfterLast('/', "")
      if (lastSegment.isNotBlank()) {
        URLDecoder.decode(lastSegment, Charsets.UTF_8.name())
      } else {
        null
      }
    }.getOrNull()

    if (!fromUrl.isNullOrBlank()) {
      return sanitizeFilename(fromUrl, mimeType)
    }

    return sanitizeFilename("download", mimeType)
  }

  private fun extractFilenameFromContentDisposition(header: String?): String? {
    if (header.isNullOrBlank()) return null
    // RFC 5987 filename*=UTF-8''encoded-name
    val extMatch = Regex("""filename\*\s*=\s*([^;\r\n]+)""", RegexOption.IGNORE_CASE).find(header)
    if (extMatch != null) {
      val rawVal = extMatch.groupValues[1].trim().trim('"', '\'')
      val encodedPart = rawVal.substringAfter("''", rawVal)
      val decoded = runCatching { URLDecoder.decode(encodedPart, Charsets.UTF_8.name()) }.getOrNull()
      if (!decoded.isNullOrBlank()) return decoded
    }
    // Standard filename="report.pdf" or filename=report.pdf
    val stdMatch = Regex("""filename\s*=\s*"([^"]+)"|filename\s*=\s*([^;\r\n]+)""", RegexOption.IGNORE_CASE).find(header)
    if (stdMatch != null) {
      val value = stdMatch.groupValues[1].ifBlank { stdMatch.groupValues[2] }.trim().trim('"', '\'')
      if (value.isNotBlank()) return value
    }
    return null
  }

  fun sanitizeFilename(rawName: String?, fallbackMimeType: String? = null): String {
    var cleaned = rawName.orEmpty()
      .replace(BIDI_AND_CONTROL_REGEX, "")
      .trim()

    // Take only the terminal path component to prevent traversal like ../../etc/passwd or ..\file
    cleaned = cleaned.substringAfterLast('/').substringAfterLast('\\')
    cleaned = cleaned.replace("..", "_")
    cleaned = cleaned.replace(RESERVED_FILENAME_CHARS, "_")
    cleaned = cleaned.replace(Regex("\\s+"), " ").trim()
    cleaned = cleaned.trimStart('.').trim()

    val cleanMime = normalizeMimeType(fallbackMimeType)
    val defaultExt = extensionForMimeType(cleanMime)

    if (cleaned.isBlank() || cleaned == "_" || cleaned == ".") {
      return if (defaultExt != null) "download.$defaultExt" else "download.bin"
    }

    val lastDot = cleaned.lastIndexOf('.')
    var base = if (lastDot > 0 && lastDot < cleaned.length - 1) {
      cleaned.substring(0, lastDot).trim()
    } else {
      cleaned
    }
    var ext = if (lastDot > 0 && lastDot < cleaned.length - 1) {
      cleaned.substring(lastDot + 1).replace(Regex("[^A-Za-z0-9]"), "").lowercase(Locale.ROOT).take(12)
    } else {
      ""
    }

    if (base.isBlank()) base = "download"
    if (ext.isBlank() && defaultExt != null) {
      ext = defaultExt
    }

    val maxBaseLen = if (ext.isNotBlank()) {
      (MAX_FILENAME_LENGTH - ext.length - 1).coerceAtLeast(16)
    } else {
      MAX_FILENAME_LENGTH
    }
    base = base.take(maxBaseLen).trimEnd('.', ' ')
    if (base.isBlank()) base = "download"

    return if (ext.isNotBlank()) "$base.$ext" else base
  }

  fun resolveDuplicateFilename(
    desiredFilename: String,
    existingFilenames: Collection<String>,
  ): String {
    val sanitized = sanitizeFilename(desiredFilename)
    val existingLower = existingFilenames.map { it.lowercase(Locale.ROOT) }.toSet()
    if (sanitized.lowercase(Locale.ROOT) !in existingLower) {
      return sanitized
    }

    val dotIdx = sanitized.lastIndexOf('.')
    val base = if (dotIdx > 0 && dotIdx < sanitized.length - 1) sanitized.substring(0, dotIdx) else sanitized
    val ext = if (dotIdx > 0 && dotIdx < sanitized.length - 1) sanitized.substring(dotIdx) else ""

    var counter = 1
    while (counter <= 10_000) {
      val suffix = " ($counter)"
      val trimmedBase = base.take((MAX_FILENAME_LENGTH - ext.length - suffix.length).coerceAtLeast(8))
      val candidate = "$trimmedBase$suffix$ext"
      if (candidate.lowercase(Locale.ROOT) !in existingLower) {
        return candidate
      }
      counter++
    }
    return "${base.take(32)}_${System.currentTimeMillis()}$ext"
  }

  fun classifyDangerousDownload(
    filename: String,
    mimeType: String?,
  ): DangerousFileClassification {
    val ext = filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val mime = normalizeMimeType(mimeType)

    if (ext in HARD_BLOCKED_EXTENSIONS || mime in HARD_BLOCKED_MIME_TYPES) {
      return DangerousFileClassification(
        isDangerous = true,
        isHardBlocked = true,
        reason = "Executable Android package or dynamic code files (.$ext / $mime) are blocked for security and Google Play policy compliance.",
      )
    }
    if (ext in DANGEROUS_WARNING_EXTENSIONS || mime in DANGEROUS_WARNING_MIME_TYPES) {
      return DangerousFileClassification(
        isDangerous = true,
        isHardBlocked = false,
        reason = "This file type (.$ext / $mime) can contain executable code or scripts. Confirm only if you trust the website origin.",
      )
    }
    return DangerousFileClassification(isDangerous = false, isHardBlocked = false)
  }

  fun normalizeMimeType(rawMime: String?): String {
    val base = rawMime.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
    return if (base.contains('/')) base else "application/octet-stream"
  }

  fun extensionForMimeType(mimeType: String?): String? {
    val clean = normalizeMimeType(mimeType)
    if (clean == "application/octet-stream") return null
    return MIME_TO_EXTENSION[clean]
      ?: runCatching { MimeTypeMap.getSingleton()?.getExtensionFromMimeType(clean) }.getOrNull()
        ?.takeIf { it.isNotBlank() }
  }

  fun mimeTypeForExtension(extension: String): String? {
    val cleanExt = extension.trimStart('.').lowercase(Locale.ROOT)
    if (cleanExt.isBlank()) return null
    return EXTENSION_TO_MIME[cleanExt]
      ?: runCatching { MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(cleanExt) }.getOrNull()
        ?.takeIf { it.isNotBlank() }
  }

  fun normalizeAcceptMimeTypes(acceptTypes: Array<String>?): List<String> {
    if (acceptTypes.isNullOrEmpty()) return listOf("*/*")
    val resolved = mutableSetOf<String>()
    for (raw in acceptTypes) {
      raw.split(',').forEach { token ->
        val clean = token.trim().lowercase(Locale.ROOT)
        when {
          clean.isBlank() -> Unit
          clean == "*/*" -> return listOf("*/*")
          clean.contains('/') -> resolved += clean
          clean.startsWith('.') -> {
            val mapped = mimeTypeForExtension(clean)
            if (mapped != null) {
              resolved += mapped
            } else {
              // Unknown custom extension: allow SAF picker to display files, then validate by extension.
              return listOf("*/*")
            }
          }
        }
      }
    }
    return if (resolved.isEmpty()) listOf("*/*") else resolved.toList()
  }

  fun validateUploadSelection(
    files: List<UploadFileDescriptor>,
    allowMultiple: Boolean,
    rawAcceptTypes: List<String>,
    maxFileCount: Int = MAX_UPLOAD_FILE_COUNT,
    maxSingleFileBytes: Long = MAX_UPLOAD_SINGLE_FILE_BYTES,
    maxTotalBytes: Long = MAX_UPLOAD_TOTAL_BYTES,
  ): UploadValidationResult {
    if (files.isEmpty()) {
      return UploadValidationResult(isValid = false, errorMessage = "No files were selected.")
    }
    if (!allowMultiple && files.size > 1) {
      return UploadValidationResult(
        isValid = false,
        errorMessage = "This website accepts only a single file, but ${files.size} files were selected.",
      )
    }
    if (files.size > maxFileCount) {
      return UploadValidationResult(
        isValid = false,
        errorMessage = "Too many files selected (${files.size}). Maximum allowed is $maxFileCount files.",
      )
    }

    var totalBytes = 0L
    val normalizedAccepts = rawAcceptTypes
      .flatMap { it.split(',') }
      .map { it.trim().lowercase(Locale.ROOT) }
      .filter { it.isNotBlank() }

    for (file in files) {
      val scheme = file.uri.scheme?.lowercase(Locale.ROOT)
      if (scheme != "content") {
        return UploadValidationResult(
          isValid = false,
          errorMessage = "Only Storage Access Framework (content://) documents may be uploaded.",
        )
      }
      if (file.sizeBytes < 0L) {
        return UploadValidationResult(
          isValid = false,
          errorMessage = "Unable to verify file size for '${sanitizeFilename(file.displayName)}'.",
        )
      }
      if (file.sizeBytes > maxSingleFileBytes) {
        val maxMb = maxSingleFileBytes / (1024L * 1024L)
        return UploadValidationResult(
          isValid = false,
          errorMessage = "File '${sanitizeFilename(file.displayName)}' exceeds the ${maxMb} MB single-file upload limit.",
        )
      }
      totalBytes += file.sizeBytes
      if (totalBytes > maxTotalBytes) {
        val maxTotalMb = maxTotalBytes / (1024L * 1024L)
        return UploadValidationResult(
          isValid = false,
          errorMessage = "Selected files exceed the ${maxTotalMb} MB total upload limit.",
        )
      }
      if (!matchesAcceptRestrictions(file, normalizedAccepts)) {
        return UploadValidationResult(
          isValid = false,
          errorMessage = "File '${sanitizeFilename(file.displayName)}' (${file.mimeType ?: "unknown type"}) does not match accepted types: ${normalizedAccepts.joinToString(", ")}.",
        )
      }
    }

    return UploadValidationResult(isValid = true, acceptedFiles = files)
  }

  fun matchesAcceptRestrictions(
    file: UploadFileDescriptor,
    normalizedAccepts: List<String>,
  ): Boolean = matchesAcceptRestrictions(
    displayName = file.displayName,
    mimeType = file.mimeType,
    normalizedAccepts = normalizedAccepts,
  )

  fun matchesAcceptRestrictions(
    displayName: String,
    mimeType: String?,
    normalizedAccepts: List<String>,
  ): Boolean {
    if (normalizedAccepts.isEmpty() || normalizedAccepts.any { it == "*/*" || it == "*" }) {
      return true
    }
    val fileMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val fileExt = "." + displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val inferredMime = if (fileExt.length > 1) mimeTypeForExtension(fileExt).orEmpty() else ""
    val effectiveMime = fileMime.ifBlank { inferredMime }

    return normalizedAccepts.any { accept ->
      when {
        accept.startsWith('.') -> fileExt == accept
        accept.endsWith("/*") -> {
          val prefix = accept.removeSuffix("*")
          effectiveMime.startsWith(prefix)
        }
        accept.contains('/') -> effectiveMime == accept
        else -> false
      }
    }
  }

  fun sanitizeDialogText(raw: String?): String {
    if (raw.isNullOrEmpty()) return ""
    val cleaned = raw.replace(BIDI_AND_CONTROL_REGEX) { match ->
      if (match.value == "\n" || match.value == "\t") match.value else ""
    }
    return if (cleaned.length > MAX_DIALOG_MESSAGE_LENGTH) {
      cleaned.take(MAX_DIALOG_MESSAGE_LENGTH) + "…"
    } else {
      cleaned
    }
  }
}
