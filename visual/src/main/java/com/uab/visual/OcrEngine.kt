package com.uab.visual

import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.uab.core.AppResult
import com.uab.core.UabError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Abstraction for OCR text recognition so production uses Google ML Kit Text Recognition while
 * unit/Robolectric tests can supply deterministic mocked OCR results without GPU/device ML Kit runs.
 */
interface OcrTextRecognizer {
  suspend fun recognize(screenshot: CapturedWebViewScreenshot): AppResult<OcrRecognitionResult>
  fun close() {}
}

/**
 * Safety & privacy classifier for OCR text and visual selectors.
 * Strictly blocks CAPTCHA/anti-bot bypass attempts and redacts/flags sensitive credential patterns.
 */
object VisualSafetyClassifier {
  private val captchaKeywords = listOf(
    "captcha",
    "recaptcha",
    "hcaptcha",
    "i'm not a robot",
    "i am not a robot",
    "verify you are human",
    "human verification",
    "cloudflare turnstile",
    "security check",
    "type the characters",
    "select all images with",
    "press and hold to verify",
  )

  private val sensitiveFieldKeywords = listOf(
    "password",
    "passcode",
    "pin code",
    "cvv",
    "cvc",
    "security code",
    "credit card",
    "card number",
    "ssn",
    "social security",
    "one-time password",
    "otp",
    "2fa",
    "two-factor",
    "authenticator code",
    "secret key",
    "api key",
    "private key",
    "bearer ",
  )

  private val sensitiveValuePatterns = listOf(
    Regex("\\b\\d{13,19}\\b"), // Potential payment card PAN
    Regex("\\b\\d{3}-\\d{2}-\\d{4}\\b"), // Potential SSN
    Regex("(?i)(sk-[a-z0-9]{16,}|AIza[0-9A-Za-z_-]{20,}|ghp_[A-Za-z0-9]{20,})"),
  )

  fun detectCaptchaBlockReason(vararg texts: String?): String? {
    val combined = texts.filterNotNull().joinToString(" ").lowercase()
    val hit = captchaKeywords.firstOrNull { keyword -> combined.contains(keyword) }
    return hit?.let {
      "Visual automation cannot target CAPTCHA or anti-bot verification challenges ('$it'). Complete verification manually."
    }
  }

  fun detectSensitiveDataWarning(vararg texts: String?): String? {
    val combined = texts.filterNotNull().joinToString(" ")
    val lower = combined.lowercase()
    val keywordHit = sensitiveFieldKeywords.firstOrNull { lower.contains(it) }
    if (keywordHit != null) {
      return "Visual text references sensitive credential/payment content ('$keywordHit')."
    }
    if (sensitiveValuePatterns.any { it.containsMatchIn(combined) }) {
      return "Visual text matches a sensitive token, card number, or identifier pattern."
    }
    return null
  }

  fun sanitizeForDiagnosticLog(rawText: String, maxLength: Int = 80): String {
    val normalized = rawText.replace(Regex("\\s+"), " ").trim()
    if (normalized.isEmpty()) return ""
    if (detectSensitiveDataWarning(normalized) != null) {
      return "[REDACTED_VISUAL_TEXT]"
    }
    return if (normalized.length <= maxLength) {
      normalized
    } else {
      normalized.take(maxLength - 1) + "…"
    }
  }
}

/**
 * Raw intermediate OCR block used for deterministic parsing & grouping (both from ML Kit output
 * and unit-test fixtures).
 */
data class RawOcrElement(
  val text: String,
  val boundingBox: OcrBoundingBox,
  val confidence: Float? = null,
)

data class RawOcrLine(
  val text: String,
  val boundingBox: OcrBoundingBox,
  val confidence: Float? = null,
  val elements: List<RawOcrElement> = emptyList(),
)

data class RawOcrBlock(
  val text: String,
  val boundingBox: OcrBoundingBox,
  val lines: List<RawOcrLine>,
)

/**
 * Converts raw OCR block/line/element hierarchies into normalized [OcrRecognitionResult] with
 * deterministic IDs, calibrated confidence scores, normalized bounding boxes, and sorting.
 */
object OcrResultParser {
  fun parse(
    rawBlocks: List<RawOcrBlock>,
    bitmapWidthPx: Int,
    bitmapHeightPx: Int,
    processingTimeMillis: Long,
    engineName: String,
  ): OcrRecognitionResult {
    val parsedBlocks = mutableListOf<OcrTextBlock>()
    val parsedLines = mutableListOf<OcrTextLine>()
    val warnings = mutableListOf<String>()

    val sortedBlocks = rawBlocks
      .filter { it.boundingBox.isValid() && it.text.isNotBlank() }
      .sortedWith(compareBy<RawOcrBlock> { it.boundingBox.top }.thenBy { it.boundingBox.left })

    sortedBlocks.forEachIndexed { blockIdx, rawBlock ->
      val blockId = "blk_$blockIdx"
      val linesForBlock = mutableListOf<OcrTextLine>()
      val sortedRawLines = rawBlock.lines
        .filter { it.boundingBox.isValid() && it.text.isNotBlank() }
        .sortedWith(compareBy<RawOcrLine> { it.boundingBox.top }.thenBy { it.boundingBox.left })

      sortedRawLines.forEachIndexed { lineIdx, rawLine ->
        val lineId = "${blockId}_ln_$lineIdx"
        val elements = rawLine.elements
          .filter { it.boundingBox.isValid() && it.text.isNotBlank() }
          .mapIndexed { elemIdx, elem ->
            OcrTextElement(
              id = "${lineId}_el_$elemIdx",
              text = elem.text.trim(),
              boundingBox = clampBox(elem.boundingBox, bitmapWidthPx, bitmapHeightPx),
              confidence = elem.confidence?.coerceIn(0f, 1f),
            )
          }

        val lineBox = clampBox(rawLine.boundingBox, bitmapWidthPx, bitmapHeightPx)
        val lineConfidence = computeLineConfidence(rawLine.confidence, elements, rawLine.text)
        val parsedLine = OcrTextLine(
          id = lineId,
          blockId = blockId,
          text = rawLine.text.trim(),
          boundingBox = lineBox,
          normalizedBounds = VisualCoordinateMapper.ocrToNormalized(lineBox, bitmapWidthPx, bitmapHeightPx),
          confidence = lineConfidence,
          elements = elements,
        )
        linesForBlock += parsedLine
        parsedLines += parsedLine
      }

      val blockBox = clampBox(rawBlock.boundingBox, bitmapWidthPx, bitmapHeightPx)
      val blockConfidence = if (linesForBlock.isNotEmpty()) {
        linesForBlock.map { it.confidence }.average().toFloat().coerceIn(0f, 1f)
      } else {
        estimateFallbackConfidence(rawBlock.text)
      }
      parsedBlocks += OcrTextBlock(
        id = blockId,
        text = rawBlock.text.trim(),
        boundingBox = blockBox,
        normalizedBounds = VisualCoordinateMapper.ocrToNormalized(blockBox, bitmapWidthPx, bitmapHeightPx),
        confidence = blockConfidence,
        lines = linesForBlock,
      )
    }

    val fullText = parsedBlocks.joinToString("\n") { it.text }
    if (VisualSafetyClassifier.detectCaptchaBlockReason(fullText) != null) {
      warnings += "CAPTCHA or anti-bot challenge detected on page. Visual automation will not target it."
    }

    return OcrRecognitionResult(
      fullText = fullText,
      blocks = parsedBlocks,
      lines = parsedLines,
      processingTimeMillis = processingTimeMillis.coerceAtLeast(0L),
      engineName = engineName,
      warnings = warnings,
    )
  }

  private fun computeLineConfidence(
    reportedLineConfidence: Float?,
    elements: List<OcrTextElement>,
    text: String,
  ): Float {
    if (reportedLineConfidence != null && reportedLineConfidence.isFinite() && reportedLineConfidence > 0f) {
      return reportedLineConfidence.coerceIn(0f, 1f)
    }
    val elementConfidences = elements.mapNotNull { it.confidence?.takeIf { c -> c.isFinite() && c > 0f } }
    if (elementConfidences.isNotEmpty()) {
      return elementConfidences.average().toFloat().coerceIn(0f, 1f)
    }
    return estimateFallbackConfidence(text)
  }

  private fun estimateFallbackConfidence(text: String): Float {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return 0f
    val readableChars = trimmed.count { it.isLetterOrDigit() || it.isWhitespace() || it in "-_.,:/$%@#&()+" }
    val ratio = readableChars.toFloat() / trimmed.length.toFloat()
    // Conservative cap (0.78) when the OCR engine does not supply per-line probability
    return (0.45f + 0.33f * ratio).coerceIn(0.35f, 0.78f)
  }

  private fun clampBox(box: OcrBoundingBox, width: Int, height: Int): OcrBoundingBox {
    if (width <= 0 || height <= 0) return box
    val l = box.left.coerceIn(0, width)
    val t = box.top.coerceIn(0, height)
    val r = box.right.coerceIn(l, width)
    val b = box.bottom.coerceIn(t, height)
    return OcrBoundingBox(l, t, r, b)
  }
}

/**
 * Production on-device OCR engine backed by Google ML Kit Text Recognition (Latin bundled model).
 * Operates exclusively on visible in-app WebView screenshots.
 */
class MlKitOcrEngine(
  private val recognizerFactory: () -> TextRecognizer = {
    TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
  },
) : OcrTextRecognizer {

  @Volatile
  private var recognizer: TextRecognizer? = null

  private fun getOrCreateRecognizer(): TextRecognizer {
    return recognizer ?: synchronized(this) {
      recognizer ?: recognizerFactory().also { recognizer = it }
    }
  }

  override suspend fun recognize(
    screenshot: CapturedWebViewScreenshot,
  ): AppResult<OcrRecognitionResult> {
    val bitmap = screenshot.bitmap
      ?: return AppResult.Failure(
        UabError.Execution("WebView screenshot bitmap is unavailable for OCR analysis."),
      )
    if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
      return AppResult.Failure(
        UabError.Execution("WebView screenshot bitmap is empty or recycled."),
      )
    }

    val startedAt = System.currentTimeMillis()
    return try {
      val inputImage = InputImage.fromBitmap(bitmap, 0)
      val mlKitText = awaitMlKitResult(getOrCreateRecognizer(), inputImage)
      val rawBlocks = mlKitText.textBlocks.mapNotNull { block ->
        val blockRect = block.boundingBox ?: return@mapNotNull null
        val rawLines = block.lines.mapNotNull { line ->
          val lineRect = line.boundingBox ?: return@mapNotNull null
          val rawElements = line.elements.mapNotNull { element ->
            val elemRect = element.boundingBox ?: return@mapNotNull null
            RawOcrElement(
              text = element.text,
              boundingBox = OcrBoundingBox(
                left = elemRect.left,
                top = elemRect.top,
                right = elemRect.right,
                bottom = elemRect.bottom,
              ),
              confidence = runCatching { element.confidence }.getOrNull(),
            )
          }
          RawOcrLine(
            text = line.text,
            boundingBox = OcrBoundingBox(
              left = lineRect.left,
              top = lineRect.top,
              right = lineRect.right,
              bottom = lineRect.bottom,
            ),
            confidence = runCatching { line.confidence }.getOrNull(),
            elements = rawElements,
          )
        }
        RawOcrBlock(
          text = block.text,
          boundingBox = OcrBoundingBox(
            left = blockRect.left,
            top = blockRect.top,
            right = blockRect.right,
            bottom = blockRect.bottom,
          ),
          lines = rawLines,
        )
      }
      val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
      AppResult.Success(
        OcrResultParser.parse(
          rawBlocks = rawBlocks,
          bitmapWidthPx = bitmap.width,
          bitmapHeightPx = bitmap.height,
          processingTimeMillis = elapsed,
          engineName = ENGINE_NAME,
        ),
      )
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      AppResult.Failure(
        UabError.Execution("ML Kit OCR analysis failed: ${t.message ?: t::class.simpleName}"),
      )
    }
  }

  private suspend fun awaitMlKitResult(
    client: TextRecognizer,
    inputImage: InputImage,
  ): Text = suspendCancellableCoroutine { cont ->
    client.process(inputImage)
      .addOnSuccessListener { result ->
        if (cont.isActive) cont.resume(result)
      }
      .addOnFailureListener { error ->
        if (cont.isActive) {
          cont.resumeWith(Result.failure(error))
        }
      }
  }

  override fun close() {
    synchronized(this) {
      runCatching { recognizer?.close() }
      recognizer = null
    }
  }

  companion object {
    const val ENGINE_NAME = "ML Kit Text Recognition (on-device)"
  }
}
