package com.uab.browser

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.uab.core.DispatcherProvider
import com.uab.storage.dao.MediaVaultDao
import com.uab.storage.entities.MediaVaultEntity
import com.uab.storage.entities.MediaVaultItemEntity
import com.uab.storage.entities.VaultSourceType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * Coordinates curated Upload Vault storage for both private app-managed vaults (`APP_VAULT`)
 * and linked Storage Access Framework directory vaults (`SAF_TREE`).
 *
 * Security guarantees:
 * - Zero broad storage permissions.
 * - Private files live under `filesDir/uab_vaults/<vaultId>/` and are verified via `canonicalPath`.
 * - Exposed to WebView strictly via non-exported `FileProvider` (`${applicationId}.fileprovider`).
 * - Blocks executable Android package / dynamic code files (.apk, .aab, .dex, .jar, .so).
 * - Never calls `OnConflictStrategy.REPLACE` on `media_vaults`; uses `@Upsert` and `touchVaultUpdatedAt`.
 */
class MediaVaultCoordinator(
  private val context: Context,
  private val mediaVaultDao: MediaVaultDao,
  private val dispatchers: DispatcherProvider,
) {
  private val appContext = context.applicationContext
  private val fileProviderAuthority: String
    get() = "${appContext.packageName}.fileprovider"

  private val _safItemsByVaultId = MutableStateFlow<Map<String, List<MediaVaultItemEntity>>>(emptyMap())
  val safItemsByVaultId: StateFlow<Map<String, List<MediaVaultItemEntity>>> = _safItemsByVaultId.asStateFlow()

  private val _safErrorsByVaultId = MutableStateFlow<Map<String, String>>(emptyMap())
  val safErrorsByVaultId: StateFlow<Map<String, String>> = _safErrorsByVaultId.asStateFlow()

  fun observeAllVaults(): Flow<List<MediaVaultEntity>> = mediaVaultDao.observeAllVaults()

  fun observeAllAppVaultItems(): Flow<List<MediaVaultItemEntity>> = mediaVaultDao.observeAllItems()

  suspend fun getAllVaults(): List<MediaVaultEntity> = withContext(dispatchers.io) {
    mediaVaultDao.getAllVaults()
  }

  suspend fun getVaultById(vaultId: String): MediaVaultEntity? = withContext(dispatchers.io) {
    mediaVaultDao.getVaultById(vaultId)
  }

  suspend fun createAppVault(
    name: String,
    profileId: String?,
    defaultDomainPattern: String,
    isDefault: Boolean,
  ): Result<MediaVaultEntity> = withContext(dispatchers.io) {
    try {
      val now = System.currentTimeMillis()
      val vaultId = "vault_${UUID.randomUUID().toString().take(12)}"
      val vault = MediaVaultEntity(
        id = vaultId,
        name = MediaVaultRules.sanitizeVaultName(name),
        profileId = profileId,
        sourceType = VaultSourceType.APP_VAULT,
        treeUri = null,
        defaultDomainPattern = MediaVaultRules.normalizeDomainPattern(defaultDomainPattern),
        isDefault = false,
        createdAtMillis = now,
        updatedAtMillis = now,
      )
      mediaVaultDao.upsertVault(vault)
      if (isDefault) {
        mediaVaultDao.setDefaultVault(vault.id, profileId, now)
      }
      ensureVaultDirectory(vaultId)
      Result.success(mediaVaultDao.getVaultById(vaultId) ?: vault.copy(isDefault = isDefault))
    } catch (t: Throwable) {
      Result.failure(t)
    }
  }

  suspend fun linkSafTreeVault(
    name: String,
    treeUri: Uri,
    profileId: String?,
    defaultDomainPattern: String,
    isDefault: Boolean,
  ): Result<MediaVaultEntity> = withContext(dispatchers.io) {
    try {
      val now = System.currentTimeMillis()
      val vaultId = "vault_${UUID.randomUUID().toString().take(12)}"
      val vault = MediaVaultEntity(
        id = vaultId,
        name = MediaVaultRules.sanitizeVaultName(name),
        profileId = profileId,
        sourceType = VaultSourceType.SAF_TREE,
        treeUri = treeUri.toString(),
        defaultDomainPattern = MediaVaultRules.normalizeDomainPattern(defaultDomainPattern),
        isDefault = false,
        createdAtMillis = now,
        updatedAtMillis = now,
      )
      mediaVaultDao.upsertVault(vault)
      if (isDefault) {
        mediaVaultDao.setDefaultVault(vault.id, profileId, now)
      }
      refreshSafVaultListing(vault)
      Result.success(mediaVaultDao.getVaultById(vaultId) ?: vault.copy(isDefault = isDefault))
    } catch (t: Throwable) {
      Result.failure(t)
    }
  }

  suspend fun updateVault(
    vaultId: String,
    name: String,
    profileId: String?,
    defaultDomainPattern: String,
    isDefault: Boolean,
  ): Result<Unit> = withContext(dispatchers.io) {
    try {
      val existing = mediaVaultDao.getVaultById(vaultId)
        ?: return@withContext Result.failure(IllegalArgumentException("Vault not found."))
      val now = System.currentTimeMillis()
      mediaVaultDao.updateVaultMetadata(
        vaultId = existing.id,
        name = MediaVaultRules.sanitizeVaultName(name),
        profileId = profileId,
        defaultDomainPattern = MediaVaultRules.normalizeDomainPattern(defaultDomainPattern),
        updatedAtMillis = now,
      )
      if (isDefault) {
        mediaVaultDao.setDefaultVault(existing.id, profileId, now)
      } else if (existing.isDefault) {
        mediaVaultDao.updateVaultDefaultFlag(existing.id, isDefault = false, updatedAtMillis = now)
      }
      Result.success(Unit)
    } catch (t: Throwable) {
      Result.failure(t)
    }
  }

  suspend fun setDefaultVault(vaultId: String): Result<Unit> = withContext(dispatchers.io) {
    try {
      val existing = mediaVaultDao.getVaultById(vaultId)
        ?: return@withContext Result.failure(IllegalArgumentException("Vault not found."))
      val now = System.currentTimeMillis()
      mediaVaultDao.setDefaultVault(existing.id, existing.profileId, now)
      Result.success(Unit)
    } catch (t: Throwable) {
      Result.failure(t)
    }
  }

  suspend fun deleteVault(vaultId: String): Result<Unit> = withContext(dispatchers.io) {
    try {
      val existing = mediaVaultDao.getVaultById(vaultId)
      mediaVaultDao.deleteVaultById(vaultId)
      if (existing != null && MediaVaultRules.isAppVault(existing)) {
        runCatching {
          val dir = resolveCanonicalVaultDir(vaultId)
          if (dir != null && dir.exists()) {
            dir.deleteRecursively()
          }
        }
      }
      _safItemsByVaultId.update { it - vaultId }
      _safErrorsByVaultId.update { it - vaultId }
      Result.success(Unit)
    } catch (t: Throwable) {
      Result.failure(t)
    }
  }

  suspend fun deleteVaultItem(
    vault: MediaVaultEntity,
    item: MediaVaultItemEntity,
  ): Result<Unit> = withContext(dispatchers.io) {
    try {
      if (MediaVaultRules.isAppVault(vault)) {
        mediaVaultDao.deleteItemById(item.id)
        val file = resolveCanonicalVaultFile(vault.id, item.relativePath)
        if (file != null && file.exists()) {
          file.delete()
        }
        mediaVaultDao.touchVaultUpdatedAt(vault.id, System.currentTimeMillis())
        Result.success(Unit)
      } else {
        val docUri = runCatching { Uri.parse(item.relativePath) }.getOrNull()
          ?: return@withContext Result.failure(IllegalArgumentException("Invalid folder item URI."))
        val deleted = runCatching {
          DocumentsContract.deleteDocument(appContext.contentResolver, docUri)
        }.getOrElse { err ->
          return@withContext Result.failure(
            IllegalStateException("Could not delete file from linked folder: ${err.message ?: "permission denied"}")
          )
        }
        if (!deleted) {
          return@withContext Result.failure(IllegalStateException("Folder did not allow deleting '${item.displayName}'."))
        }
        refreshSafVaultListing(vault)
        Result.success(Unit)
      }
    } catch (t: Throwable) {
      Result.failure(t)
    }
  }

  suspend fun getItemsForVault(vault: MediaVaultEntity, forceRefreshSaf: Boolean = false): List<MediaVaultItemEntity> =
    withContext(dispatchers.io) {
      if (MediaVaultRules.isAppVault(vault)) {
        mediaVaultDao.getItemsForVault(vault.id)
      } else {
        val cached = _safItemsByVaultId.value[vault.id]
        if (cached != null && !forceRefreshSaf) {
          cached
        } else {
          refreshSafVaultListing(vault).getOrDefault(emptyList())
        }
      }
    }

  suspend fun refreshSafVaultListing(vault: MediaVaultEntity): Result<List<MediaVaultItemEntity>> =
    withContext(dispatchers.io) {
      if (!MediaVaultRules.isSafTreeVault(vault)) {
        return@withContext Result.success(mediaVaultDao.getItemsForVault(vault.id))
      }
      val treeUriStr = vault.treeUri
      if (treeUriStr.isNullOrBlank()) {
        val msg = "Linked folder URI is missing. Re-link this folder."
        _safErrorsByVaultId.update { it + (vault.id to msg) }
        return@withContext Result.failure(IllegalStateException(msg))
      }
      try {
        val treeUri = Uri.parse(treeUriStr)
        val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
          DocumentsContract.Document.COLUMN_DOCUMENT_ID,
          DocumentsContract.Document.COLUMN_DISPLAY_NAME,
          DocumentsContract.Document.COLUMN_MIME_TYPE,
          DocumentsContract.Document.COLUMN_SIZE,
          DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val items = mutableListOf<MediaVaultItemEntity>()
        val cursor = appContext.contentResolver.query(childrenUri, projection, null, null, null)
          ?: throw IllegalStateException("Cannot read linked folder. Re-grant folder permission.")

        cursor.use { c ->
          val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
          val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
          val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
          val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
          val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
          while (c.moveToNext()) {
            val docId = if (idIdx >= 0) c.getString(idIdx) else continue
            val rawMime = if (mimeIdx >= 0 && !c.isNull(mimeIdx)) c.getString(mimeIdx) else "application/octet-stream"
            if (rawMime == DocumentsContract.Document.MIME_TYPE_DIR) continue
            val rawName = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx) else docId.substringAfterLast('/')
            val cleanMime = BrowserFileSecurityPolicy.normalizeMimeType(rawMime)
            val safeName = MediaVaultRules.sanitizeVaultDisplayName(rawName, cleanMime)
            if (MediaVaultRules.isBlockedExecutableFile(safeName, cleanMime)) continue
            val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx).coerceAtLeast(0L) else 0L
            val lastMod = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx).coerceAtLeast(0L) else 0L
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            items += MediaVaultItemEntity(
              id = "saf_${vault.id}_${docId.hashCode()}",
              vaultId = vault.id,
              displayName = safeName,
              relativePath = docUri.toString(),
              mimeType = cleanMime,
              sizeBytes = size,
              addedAtMillis = lastMod,
            )
          }
        }
        val sorted = items.sortedWith(compareByDescending<MediaVaultItemEntity> { it.addedAtMillis }.thenBy { it.displayName.lowercase() })
        _safItemsByVaultId.update { it + (vault.id to sorted) }
        _safErrorsByVaultId.update { it - vault.id }
        Result.success(sorted)
      } catch (t: Throwable) {
        val msg = when (t) {
          is SecurityException -> "Folder permission denied. Re-link this folder."
          else -> t.message?.takeIf { it.isNotBlank() } ?: "Unable to read linked folder."
        }
        _safErrorsByVaultId.update { it + (vault.id to msg) }
        Result.failure(IllegalStateException(msg, t))
      }
    }

  /**
   * Imports one or more picked `content://` URIs into either an `APP_VAULT` or a linked `SAF_TREE`.
   * Wrapped entirely in `try { ... } catch (t: Throwable)` so no failure ever leaves UI stuck.
   */
  suspend fun importFilesIntoVault(
    vaultId: String,
    sourceUris: List<Uri>,
  ): Result<VaultImportResult> = withContext(dispatchers.io) {
    try {
      if (sourceUris.isEmpty()) {
        return@withContext Result.failure(IllegalArgumentException("No files were selected."))
      }
      val vault = mediaVaultDao.getVaultById(vaultId)
        ?: return@withContext Result.failure(IllegalArgumentException("Selected vault no longer exists."))

      val result = if (MediaVaultRules.isAppVault(vault)) {
        importIntoAppVault(vault, sourceUris)
      } else {
        importIntoSafTreeVault(vault, sourceUris)
      }
      Result.success(result)
    } catch (t: Throwable) {
      Result.failure(t)
    }
  }

  private suspend fun importIntoAppVault(
    vault: MediaVaultEntity,
    sourceUris: List<Uri>,
  ): VaultImportResult {
    val existingItems = mediaVaultDao.getItemsForVault(vault.id)
    val existingNames = existingItems.map { it.displayName }.toMutableList()
    var currentCount = existingItems.size
    var currentTotalBytes = existingItems.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    val vaultDir = ensureVaultDirectory(vault.id)
      ?: throw IllegalStateException("Could not create private storage folder for vault '${vault.name}'.")

    val resolver = appContext.contentResolver
    val importedNames = mutableListOf<String>()
    val skippedReasons = mutableListOf<String>()
    var totalCopied = 0L

    for (uri in sourceUris) {
      if (currentCount >= MediaVaultRules.MAX_VAULT_FILE_COUNT) {
        skippedReasons += "Vault file limit reached (${MediaVaultRules.MAX_VAULT_FILE_COUNT} files)."
        break
      }
      val (rawName, rawMime, reportedSize) = inspectSourceUri(resolver, uri)
      val cleanMime = BrowserFileSecurityPolicy.normalizeMimeType(rawMime)
      val sanitizedBaseName = MediaVaultRules.sanitizeVaultDisplayName(rawName, cleanMime)

      if (MediaVaultRules.isBlockedExecutableFile(sanitizedBaseName, cleanMime)) {
        skippedReasons += "$sanitizedBaseName: blocked executable file type."
        continue
      }
      if (reportedSize > MediaVaultRules.MAX_VAULT_SINGLE_FILE_BYTES) {
        skippedReasons += "$sanitizedBaseName: exceeds ${MediaVaultRules.MAX_VAULT_SINGLE_FILE_BYTES / (1024L * 1024L)} MB limit."
        continue
      }
      if (reportedSize > 0L && currentTotalBytes + reportedSize > MediaVaultRules.MAX_VAULT_TOTAL_BYTES) {
        skippedReasons += "$sanitizedBaseName: vault total storage limit reached."
        continue
      }

      val uniqueDisplayName = MediaVaultRules.resolveDuplicateFilename(sanitizedBaseName, existingNames)
      val itemId = "item_${UUID.randomUUID().toString().take(12)}"
      val safeExt = uniqueDisplayName.substringAfterLast('.', "")
        .replace(Regex("[^A-Za-z0-9]"), "")
        .lowercase()
        .take(12)
      val diskFileName = if (safeExt.isNotBlank()) "$itemId.$safeExt" else itemId
      val targetFile = resolveCanonicalVaultFile(vault.id, diskFileName)
      if (targetFile == null) {
        skippedReasons += "$uniqueDisplayName: unsafe file path blocked."
        continue
      }

      val (bytesCopied, copyError) = copyUriToFile(
        resolver = resolver,
        sourceUri = uri,
        destinationFile = targetFile,
        maxBytes = MediaVaultRules.MAX_VAULT_SINGLE_FILE_BYTES,
      )
      if (bytesCopied == null || copyError != null) {
        runCatching { targetFile.delete() }
        skippedReasons += "$uniqueDisplayName: ${copyError ?: "could not read file."}"
        continue
      }
      if (currentTotalBytes + bytesCopied > MediaVaultRules.MAX_VAULT_TOTAL_BYTES) {
        runCatching { targetFile.delete() }
        skippedReasons += "$uniqueDisplayName: vault total storage limit reached."
        continue
      }

      val now = System.currentTimeMillis()
      val effectiveMime = if (cleanMime == "application/octet-stream") {
        BrowserFileSecurityPolicy.mimeTypeForExtension(safeExt) ?: cleanMime
      } else {
        cleanMime
      }
      val item = MediaVaultItemEntity(
        id = itemId,
        vaultId = vault.id,
        displayName = uniqueDisplayName,
        relativePath = diskFileName,
        mimeType = effectiveMime,
        sizeBytes = bytesCopied,
        addedAtMillis = now,
      )
      mediaVaultDao.upsertItem(item)
      existingNames += uniqueDisplayName
      importedNames += uniqueDisplayName
      totalCopied += bytesCopied
      currentCount++
      currentTotalBytes += bytesCopied
    }

    if (importedNames.isNotEmpty()) {
      mediaVaultDao.touchVaultUpdatedAt(vault.id, System.currentTimeMillis())
    }
    return VaultImportResult(
      importedCount = importedNames.size,
      totalBytesCopied = totalCopied,
      importedNames = importedNames,
      skippedReasons = skippedReasons,
    )
  }

  private suspend fun importIntoSafTreeVault(
    vault: MediaVaultEntity,
    sourceUris: List<Uri>,
  ): VaultImportResult {
    val treeUriStr = vault.treeUri
      ?: throw IllegalStateException("Linked folder URI is missing. Re-link this folder.")
    val treeUri = Uri.parse(treeUriStr)
    val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
    val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
    val resolver = appContext.contentResolver

    val existingNames = _safItemsByVaultId.value[vault.id]
      ?.map { it.displayName }
      ?.toMutableList()
      ?: refreshSafVaultListing(vault).getOrDefault(emptyList()).map { it.displayName }.toMutableList()

    val importedNames = mutableListOf<String>()
    val skippedReasons = mutableListOf<String>()
    var totalCopied = 0L

    for (uri in sourceUris) {
      val (rawName, rawMime, reportedSize) = inspectSourceUri(resolver, uri)
      val cleanMime = BrowserFileSecurityPolicy.normalizeMimeType(rawMime)
      val sanitizedBaseName = MediaVaultRules.sanitizeVaultDisplayName(rawName, cleanMime)
      if (MediaVaultRules.isBlockedExecutableFile(sanitizedBaseName, cleanMime)) {
        skippedReasons += "$sanitizedBaseName: blocked executable file type."
        continue
      }
      if (reportedSize > MediaVaultRules.MAX_VAULT_SINGLE_FILE_BYTES) {
        skippedReasons += "$sanitizedBaseName: exceeds ${MediaVaultRules.MAX_VAULT_SINGLE_FILE_BYTES / (1024L * 1024L)} MB limit."
        continue
      }

      val uniqueDisplayName = MediaVaultRules.resolveDuplicateFilename(sanitizedBaseName, existingNames)
      val safeExt = uniqueDisplayName.substringAfterLast('.', "").lowercase()
      val effectiveMime = if (cleanMime == "application/octet-stream") {
        BrowserFileSecurityPolicy.mimeTypeForExtension(safeExt) ?: cleanMime
      } else {
        cleanMime
      }

      val destUri = try {
        DocumentsContract.createDocument(resolver, parentDocUri, effectiveMime, uniqueDisplayName)
      } catch (se: SecurityException) {
        skippedReasons += "$uniqueDisplayName: read-only folder or permission denied."
        continue
      } catch (t: Throwable) {
        skippedReasons += "$uniqueDisplayName: ${t.message ?: "could not create file in folder."}"
        continue
      }
      if (destUri == null) {
        skippedReasons += "$uniqueDisplayName: linked folder did not allow creating file."
        continue
      }

      val (bytesCopied, copyError) = copyUriToDocumentUri(
        resolver = resolver,
        sourceUri = uri,
        destinationUri = destUri,
        maxBytes = MediaVaultRules.MAX_VAULT_SINGLE_FILE_BYTES,
      )
      if (bytesCopied == null || copyError != null) {
        runCatching { DocumentsContract.deleteDocument(resolver, destUri) }
        skippedReasons += "$uniqueDisplayName: ${copyError ?: "could not copy file."}"
        continue
      }
      existingNames += uniqueDisplayName
      importedNames += uniqueDisplayName
      totalCopied += bytesCopied
    }

    if (importedNames.isNotEmpty()) {
      mediaVaultDao.touchVaultUpdatedAt(vault.id, System.currentTimeMillis())
      refreshSafVaultListing(vault)
    }
    return VaultImportResult(
      importedCount = importedNames.size,
      totalBytesCopied = totalCopied,
      importedNames = importedNames,
      skippedReasons = skippedReasons,
    )
  }

  /**
   * Resolves a stored vault item to a WebView-safe `content://` [UploadFileDescriptor].
   * `APP_VAULT` files are served exclusively via non-exported [FileProvider].
   */
  fun resolveToUploadDescriptor(
    vault: MediaVaultEntity,
    item: MediaVaultItemEntity,
  ): UploadFileDescriptor? {
    return if (MediaVaultRules.isAppVault(vault)) {
      val file = resolveCanonicalVaultFile(vault.id, item.relativePath) ?: return null
      if (!file.exists() || !file.isFile) return null
      val contentUri = runCatching {
        FileProvider.getUriForFile(appContext, fileProviderAuthority, file)
      }.getOrNull() ?: return null
      UploadFileDescriptor(
        uri = contentUri,
        displayName = item.displayName,
        mimeType = item.mimeType,
        sizeBytes = file.length().coerceAtLeast(item.sizeBytes),
      )
    } else {
      val docUri = runCatching { Uri.parse(item.relativePath) }.getOrNull() ?: return null
      if (docUri.scheme?.lowercase() != "content") return null
      UploadFileDescriptor(
        uri = docUri,
        displayName = item.displayName,
        mimeType = item.mimeType,
        sizeBytes = item.sizeBytes,
      )
    }
  }

  fun resolveUploadDescriptors(
    vault: MediaVaultEntity,
    items: List<MediaVaultItemEntity>,
  ): List<UploadFileDescriptor> = items.mapNotNull { resolveToUploadDescriptor(vault, it) }

  private fun copyUriToFile(
    resolver: ContentResolver,
    sourceUri: Uri,
    destinationFile: File,
    maxBytes: Long,
  ): Pair<Long?, String?> {
    val (input, openError) = openInputStreamWithFallbacks(resolver, sourceUri)
    if (input == null) {
      return null to (openError ?: "Unable to open source file stream.")
    }
    return try {
      input.use { src ->
        destinationFile.outputStream().use { out ->
          val buffer = ByteArray(16 * 1024)
          var total = 0L
          while (true) {
            val read = src.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
              return null to "File exceeds ${maxBytes / (1024L * 1024L)} MB limit."
            }
            out.write(buffer, 0, read)
          }
          out.flush()
          total to null
        }
      }
    } catch (se: SecurityException) {
      null to "Permission denied while reading source file."
    } catch (t: Throwable) {
      null to (t.message?.takeIf { it.isNotBlank() } ?: "Failed copying file.")
    }
  }

  private fun copyUriToDocumentUri(
    resolver: ContentResolver,
    sourceUri: Uri,
    destinationUri: Uri,
    maxBytes: Long,
  ): Pair<Long?, String?> {
    val (input, openError) = openInputStreamWithFallbacks(resolver, sourceUri)
    if (input == null) {
      return null to (openError ?: "Unable to open source file stream.")
    }
    return try {
      val output = resolver.openOutputStream(destinationUri, "w")
        ?: return null to "Linked folder is read-only or rejected write access."
      input.use { src ->
        output.use { out ->
          val buffer = ByteArray(16 * 1024)
          var total = 0L
          while (true) {
            val read = src.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
              return null to "File exceeds ${maxBytes / (1024L * 1024L)} MB limit."
            }
            out.write(buffer, 0, read)
          }
          out.flush()
          total to null
        }
      }
    } catch (se: SecurityException) {
      null to "Permission denied writing to linked folder."
    } catch (t: Throwable) {
      null to (t.message?.takeIf { it.isNotBlank() } ?: "Failed copying file to linked folder.")
    }
  }

  /**
   * 3-tier stream fallback required for Photo Picker, cloud providers, and virtual URIs:
   * 1. `openInputStream(uri)`
   * 2. `openAssetFileDescriptor(uri, "r")?.createInputStream()`
   * 3. `openTypedAssetFileDescriptor(uri, "all types", null)?.createInputStream()`
   */
  private fun openInputStreamWithFallbacks(
    resolver: ContentResolver,
    uri: Uri,
  ): Pair<InputStream?, String?> {
    var lastError: String? = null

    val direct = runCatching { resolver.openInputStream(uri) }
      .onFailure { lastError = errorReason(it) }
      .getOrNull()
    if (direct != null) return direct to null

    val afdStream = runCatching { resolver.openAssetFileDescriptor(uri, "r")?.createInputStream() }
      .onFailure { lastError = errorReason(it) }
      .getOrNull()
    if (afdStream != null) return afdStream to null

    val typedStream = runCatching { resolver.openTypedAssetFileDescriptor(uri, "*/*", null)?.createInputStream() }
      .onFailure { lastError = errorReason(it) }
      .getOrNull()
    if (typedStream != null) return typedStream to null

    return null to (lastError ?: "Unreadable stream (provider returned null).")
  }

  private fun errorReason(t: Throwable): String = when (t) {
    is SecurityException -> "Permission denied by source app."
    else -> t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
  }

  private fun inspectSourceUri(
    resolver: ContentResolver,
    uri: Uri,
  ): Triple<String, String?, Long> {
    var displayName: String? = null
    var sizeBytes = -1L
    runCatching {
      resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
          val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
          if (nIdx >= 0 && !c.isNull(nIdx)) displayName = c.getString(nIdx)
          if (sIdx >= 0 && !c.isNull(sIdx)) sizeBytes = c.getLong(sIdx)
        }
      }
    }
    val mimeType = runCatching { resolver.getType(uri) }.getOrNull()
    val fallbackName = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "file"
    return Triple(displayName?.takeIf { it.isNotBlank() } ?: fallbackName, mimeType, sizeBytes)
  }

  private fun vaultsRootDir(): File = File(appContext.filesDir, MediaVaultRules.VAULTS_ROOT_DIR_NAME)

  private fun ensureVaultDirectory(vaultId: String): File? {
    val dir = resolveCanonicalVaultDir(vaultId) ?: return null
    if (!dir.exists() && !dir.mkdirs()) return null
    return dir
  }

  private fun resolveCanonicalVaultDir(vaultId: String): File? {
    val safeId = vaultId.replace(Regex("[^A-Za-z0-9_-]"), "")
    if (safeId.isBlank()) return null
    val root = vaultsRootDir()
    val candidate = File(root, safeId)
    val rootCanon = runCatching { root.canonicalPath }.getOrNull() ?: return null
    val candidateCanon = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
    return if (candidateCanon == rootCanon || candidateCanon.startsWith(rootCanon + File.separator)) {
      candidate
    } else {
      null
    }
  }

  private fun resolveCanonicalVaultFile(vaultId: String, relativePath: String): File? {
    if (!MediaVaultRules.isSafeVaultRelativePath(relativePath)) return null
    val vaultDir = resolveCanonicalVaultDir(vaultId) ?: return null
    val candidate = File(vaultDir, relativePath)
    val dirCanon = runCatching { vaultDir.canonicalPath }.getOrNull() ?: return null
    val fileCanon = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
    return if (fileCanon.startsWith(dirCanon + File.separator)) candidate else null
  }
}
