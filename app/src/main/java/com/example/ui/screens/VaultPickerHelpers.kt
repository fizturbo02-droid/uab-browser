package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat

/**
 * Resilient picker launch helpers and universal URI extraction for Upload Vaults.
 *
 * Uses `StartActivityForResult` instead of `PickMultipleVisualMedia` / `OpenMultipleDocuments`
 * callbacks directly so `resultCode` and raw `Intent?` extras are preserved across OEM galleries,
 * emulators, and non-standard pickers.
 */
object VaultPickerHelpers {
  const val DEFAULT_MAX_PHOTO_PICK_ITEMS = 20

  fun launchPhotoPicker(
    context: Context,
    launcher: ActivityResultLauncher<Intent>,
    maxItems: Int = DEFAULT_MAX_PHOTO_PICK_ITEMS,
    onError: (String) -> Unit,
  ) {
    val candidates = buildPhotoPickerIntents(context, maxItems)
    launchFirstAvailable(candidates, launcher, onError, "No compatible photo picker was found on this device.")
  }

  fun launchFilePicker(
    launcher: ActivityResultLauncher<Intent>,
    mimeTypes: Array<String> = arrayOf("*/*"),
    allowMultiple: Boolean = true,
    onError: (String) -> Unit,
  ) {
    val candidates = buildFilePickerIntents(mimeTypes, allowMultiple)
    launchFirstAvailable(candidates, launcher, onError, "No compatible file picker was found on this device.")
  }

  fun buildPhotoPickerIntents(
    context: Context,
    maxItems: Int = DEFAULT_MAX_PHOTO_PICK_ITEMS,
  ): List<Intent> {
    val safeMax = maxItems.coerceIn(2, 100)
    val photoPickerIntent = runCatching {
      ActivityResultContracts.PickMultipleVisualMedia(maxItems = safeMax)
        .createIntent(
          context,
          PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
        )
    }.getOrNull()

    val openDocIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
      addCategory(Intent.CATEGORY_OPENABLE)
      putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
      type = "image/*"
      putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    }

    val getContentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
      addCategory(Intent.CATEGORY_OPENABLE)
      putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
      type = "image/*"
      putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    return listOfNotNull(photoPickerIntent, openDocIntent, getContentIntent)
  }

  fun buildFilePickerIntents(
    mimeTypes: Array<String> = arrayOf("*/*"),
    allowMultiple: Boolean = true,
  ): List<Intent> {
    val cleanMimes = mimeTypes.filter { it.isNotBlank() }.ifEmpty { listOf("*/*") }.toTypedArray()
    val primaryType = if (cleanMimes.size == 1) cleanMimes[0] else "*/*"

    val openDocIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
      addCategory(Intent.CATEGORY_OPENABLE)
      putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
      type = primaryType
      if (cleanMimes.size > 1) {
        putExtra(Intent.EXTRA_MIME_TYPES, cleanMimes)
      }
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    }

    val getContentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
      addCategory(Intent.CATEGORY_OPENABLE)
      putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
      type = primaryType
      if (cleanMimes.size > 1) {
        putExtra(Intent.EXTRA_MIME_TYPES, cleanMimes)
      }
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    return listOf(openDocIntent, getContentIntent)
  }

  private fun launchFirstAvailable(
    intents: List<Intent>,
    launcher: ActivityResultLauncher<Intent>,
    onError: (String) -> Unit,
    fallbackMessage: String,
  ) {
    var lastError: String? = null
    for (intent in intents) {
      val launched = runCatching { launcher.launch(intent) }
        .onFailure { lastError = it.message }
        .isSuccess
      if (launched) return
    }
    onError(lastError?.takeIf { it.isNotBlank() } ?: fallbackMessage)
  }

  /**
   * Collects deduplicated picked URIs in priority order:
   * 1. `intent.clipData` (all items)
   * 2. `intent.data`
   * 3. `IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)`
   * 4. `IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)`
   * 5. Raw `intent.extras` values (`Uri`, `ArrayList<*>`, `Array<*>`) if still empty
   */
  fun extractPickedUris(intent: Intent?): List<Uri> {
    if (intent == null) return emptyList()
    val collected = LinkedHashSet<Uri>()

    intent.clipData?.let { clip ->
      for (i in 0 until clip.itemCount) {
        clip.getItemAt(i)?.uri?.let { collected += it }
      }
    }

    intent.data?.let { collected += it }

    runCatching {
      IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
    }.getOrNull()?.forEach { uri ->
      if (uri != null) collected += uri
    }

    runCatching {
      IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
    }.getOrNull()?.let { collected += it }

    if (collected.isEmpty()) {
      val extras = intent.extras
      if (extras != null) {
        for (key in extras.keySet()) {
          @Suppress("DEPRECATION")
          val value = extras.get(key)
          when (value) {
            is Uri -> collected += value
            is ArrayList<*> -> value.forEach { entry ->
              if (entry is Uri) collected += entry
            }
            is Array<*> -> value.forEach { entry ->
              if (entry is Uri) collected += entry
            }
          }
        }
      }
    }

    return collected.toList()
  }

  /**
   * Takes persistable read URI permission on any extracted URI if the returning intent carries
   * `FLAG_GRANT_PERSISTABLE_URI_PERMISSION`.
   */
  fun takePersistableReadIfGranted(
    context: Context,
    resultIntent: Intent?,
    uris: List<Uri>,
  ) {
    if (resultIntent == null) return
    val flags = resultIntent.flags
    val hasPersistable = (flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0
    if (!hasPersistable) return
    val resolver = context.contentResolver
    for (uri in uris) {
      runCatching {
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
    }
  }

  /**
   * Builds a diagnostic error banner when `RESULT_OK` arrives with zero extracted URIs.
   */
  fun buildEmptySelectionDiagnostic(
    resultCode: Int,
    data: Intent?,
  ): String {
    if (resultCode != Activity.RESULT_OK) {
      return "Selection cancelled."
    }
    val hasData = data != null
    val clipCount = data?.clipData?.itemCount ?: 0
    val extraKeys = data?.extras?.keySet()?.sorted()?.joinToString(", ").orEmpty().ifBlank { "none" }
    val sdk = Build.VERSION.SDK_INT
    return "Picker returned no readable files (data=$hasData, clipCount=$clipCount, extras=[$extraKeys], api=$sdk). Try Add Files instead."
  }
}
