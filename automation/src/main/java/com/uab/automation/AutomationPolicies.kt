package com.uab.automation

import com.uab.recorder.RecorderSensitiveDataGuard
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.min
import kotlin.math.pow

@Serializable
enum class AdvancedWaitConditionType(
  val displayName: String,
  val requiresDomSelector: Boolean,
  val supportsExpectedText: Boolean = false,
  val supportsExpectedUrl: Boolean = false,
  val supportsStabilityWindow: Boolean = false,
  val usesVisualOcr: Boolean = false,
) {
  ELEMENT_VISIBLE("Element Visible", requiresDomSelector = true),
  ELEMENT_HIDDEN("Element Hidden", requiresDomSelector = true),
  ELEMENT_EXISTS("Element Exists", requiresDomSelector = true),
  ELEMENT_REMOVED("Element Removed", requiresDomSelector = true),
  TEXT_PRESENT("Text Present", requiresDomSelector = false, supportsExpectedText = true),
  TEXT_CHANGED("Text Changed", requiresDomSelector = false, supportsExpectedText = true),
  URL_CHANGED("URL Changed", requiresDomSelector = false, supportsExpectedUrl = true),
  PAGE_LOADED("Page Loaded", requiresDomSelector = false),
  DOM_STABLE("DOM Stable", requiresDomSelector = false, supportsStabilityWindow = true),
  VISUAL_TARGET_READY("Visual Target Ready (OCR)", requiresDomSelector = false, supportsExpectedText = true, usesVisualOcr = true);

  companion object {
    fun fromNameOrNull(raw: String?): AdvancedWaitConditionType? =
      raw?.trim()?.let { name -> entries.firstOrNull { it.name.equals(name, ignoreCase = true) } }
  }
}

@Serializable
enum class RecoveryFailurePolicy(val displayName: String) {
  STOP("Stop Execution"),
  SKIP("Skip Step (Safe Only)"),
  PAUSE_FOR_USER("Pause For User");

  companion object {
    fun fromNameOrDefault(raw: String?): RecoveryFailurePolicy =
      raw?.trim()?.let { name -> entries.firstOrNull { it.name.equals(name, ignoreCase = true) } } ?: STOP
  }
}

/**
 * Serializable configuration for Milestone 11 advanced wait & synchronization steps.
 */
@Serializable
data class AdvancedWaitConfig(
  val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
  val conditionType: AdvancedWaitConditionType = AdvancedWaitConditionType.ELEMENT_VISIBLE,
  val timeoutMillis: Long = 10_000L,
  val pollIntervalMillis: Long = 250L,
  val stabilityWindowMillis: Long = 600L,
  val expectedText: String = "",
  val expectedUrlContains: String = "",
  val caseSensitive: Boolean = false,
  val visualMinConfidence: Float = 0.75f,
  val failurePolicy: RecoveryFailurePolicy = RecoveryFailurePolicy.STOP,
) {
  fun normalized(): AdvancedWaitConfig = copy(
    timeoutMillis = timeoutMillis.coerceIn(MIN_TIMEOUT_MILLIS, MAX_TIMEOUT_MILLIS),
    pollIntervalMillis = pollIntervalMillis.coerceIn(MIN_POLL_INTERVAL_MILLIS, MAX_POLL_INTERVAL_MILLIS),
    stabilityWindowMillis = stabilityWindowMillis.coerceIn(MIN_STABILITY_WINDOW_MILLIS, MAX_STABILITY_WINDOW_MILLIS),
    expectedText = expectedText.trim(),
    expectedUrlContains = expectedUrlContains.trim(),
    visualMinConfidence = visualMinConfidence.coerceIn(0.30f, 0.99f),
  )

  fun validate(): String? {
    if (timeoutMillis !in MIN_TIMEOUT_MILLIS..MAX_TIMEOUT_MILLIS) {
      return "Wait timeout ($timeoutMillis ms) must be between $MIN_TIMEOUT_MILLIS and $MAX_TIMEOUT_MILLIS ms."
    }
    if (pollIntervalMillis !in MIN_POLL_INTERVAL_MILLIS..MAX_POLL_INTERVAL_MILLIS) {
      return "Wait polling interval ($pollIntervalMillis ms) must be between $MIN_POLL_INTERVAL_MILLIS and $MAX_POLL_INTERVAL_MILLIS ms."
    }
    if (conditionType == AdvancedWaitConditionType.DOM_STABLE &&
      stabilityWindowMillis !in MIN_STABILITY_WINDOW_MILLIS..MAX_STABILITY_WINDOW_MILLIS
    ) {
      return "DOM stability window ($stabilityWindowMillis ms) must be between $MIN_STABILITY_WINDOW_MILLIS and $MAX_STABILITY_WINDOW_MILLIS ms."
    }
    if (conditionType == AdvancedWaitConditionType.TEXT_PRESENT && expectedText.isBlank()) {
      return "TEXT_PRESENT wait condition requires non-empty expectedText."
    }
    if (conditionType == AdvancedWaitConditionType.VISUAL_TARGET_READY && expectedText.isBlank()) {
      return "VISUAL_TARGET_READY wait condition requires non-empty expectedText (or visual selector)."
    }
    if (RecorderSensitiveDataGuard.containsSensitiveToken(expectedText) ||
      RecorderSensitiveDataGuard.containsSensitiveToken(expectedUrlContains)
    ) {
      return "Wait condition text/URL must not contain sensitive credentials, tokens, or payment numbers."
    }
    return null
  }

  companion object {
    const val CURRENT_SCHEMA_VERSION = 1
    const val MIN_TIMEOUT_MILLIS = 250L
    const val MAX_TIMEOUT_MILLIS = 120_000L
    const val MIN_POLL_INTERVAL_MILLIS = 25L
    const val MAX_POLL_INTERVAL_MILLIS = 5_000L
    const val MIN_STABILITY_WINDOW_MILLIS = 100L
    const val MAX_STABILITY_WINDOW_MILLIS = 15_000L
  }
}

/**
 * Per-step retry & recovery configuration serialized into RecordedActionPayload.recoveryPolicyConfigJson.
 */
@Serializable
data class StepRecoveryConfig(
  val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
  val maxRetries: Int = 2,
  val initialBackoffMillis: Long = 400L,
  val backoffMultiplier: Double = 2.0,
  val maxBackoffMillis: Long = 4_000L,
  val failurePolicy: RecoveryFailurePolicy = RecoveryFailurePolicy.STOP,
  val reResolveBeforeRetry: Boolean = true,
) {
  fun normalized(): StepRecoveryConfig {
    val safeInitial = initialBackoffMillis.coerceIn(0L, 10_000L)
    val safeMax = maxBackoffMillis.coerceIn(safeInitial, 30_000L)
    return copy(
      maxRetries = maxRetries.coerceIn(0, 5),
      initialBackoffMillis = safeInitial,
      backoffMultiplier = backoffMultiplier.coerceIn(1.0, 4.0),
      maxBackoffMillis = safeMax,
    )
  }

  fun toRetryPolicy(): AutomationRetryPolicy {
    val norm = normalized()
    return AutomationRetryPolicy(
      maxRetries = norm.maxRetries,
      initialDelayMillis = norm.initialBackoffMillis,
      backoffMultiplier = norm.backoffMultiplier,
      maxDelayMillis = norm.maxBackoffMillis,
    )
  }

  fun validate(): String? {
    if (maxRetries !in 0..5) return "maxRetries ($maxRetries) must be between 0 and 5."
    if (initialBackoffMillis !in 0L..10_000L) return "initialBackoffMillis ($initialBackoffMillis) out of bounds (0..10000)."
    if (backoffMultiplier < 1.0 || backoffMultiplier > 4.0) return "backoffMultiplier ($backoffMultiplier) must be between 1.0 and 4.0."
    if (maxBackoffMillis < initialBackoffMillis || maxBackoffMillis > 30_000L) {
      return "maxBackoffMillis ($maxBackoffMillis) must be >= initialBackoffMillis and <= 30000."
    }
    return null
  }

  companion object {
    const val CURRENT_SCHEMA_VERSION = 1
  }
}

object WaitAndRecoveryCodec {
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
  }

  fun encodeWaitConfig(config: AdvancedWaitConfig): String = json.encodeToString(config.normalized())

  fun decodeWaitConfig(rawJson: String?): AdvancedWaitConfig? {
    if (rawJson.isNullOrBlank()) return null
    return runCatching { json.decodeFromString<AdvancedWaitConfig>(rawJson) }.getOrNull()
  }

  fun encodeRecoveryConfig(config: StepRecoveryConfig): String = json.encodeToString(config.normalized())

  fun decodeRecoveryConfig(rawJson: String?): StepRecoveryConfig? {
    if (rawJson.isNullOrBlank()) return null
    return runCatching { json.decodeFromString<StepRecoveryConfig>(rawJson) }.getOrNull()
  }
}

data class AutomationTimeoutPolicy(
  val elementResolutionMillis: Long = 5_000L,
  val elementWaitMillis: Long = 15_000L,
  val standardActionMillis: Long = 10_000L,
  val pageNavigationMillis: Long = 30_000L,
  val pollIntervalMillis: Long = 250L,
  val autoWaitForElementMillis: Long = 4_000L,
) {
  init {
    require(elementResolutionMillis in 250L..60_000L) { "elementResolutionMillis out of bounds" }
    require(elementWaitMillis in 250L..120_000L) { "elementWaitMillis out of bounds" }
    require(standardActionMillis in 250L..60_000L) { "standardActionMillis out of bounds" }
    require(pageNavigationMillis in 500L..120_000L) { "pageNavigationMillis out of bounds" }
    require(pollIntervalMillis in 25L..5_000L) { "pollIntervalMillis out of bounds" }
    require(autoWaitForElementMillis in 0L..30_000L) { "autoWaitForElementMillis out of bounds" }
  }
}

data class AutomationRetryPolicy(
  val maxRetries: Int = 2,
  val initialDelayMillis: Long = 400L,
  val backoffMultiplier: Double = 2.0,
  val maxDelayMillis: Long = 4_000L,
) {
  init {
    require(maxRetries in 0..5) { "maxRetries must be between 0 and 5" }
    require(initialDelayMillis >= 0L) { "initialDelayMillis must be >= 0" }
    require(backoffMultiplier >= 1.0) { "backoffMultiplier must be >= 1.0" }
    require(maxDelayMillis >= initialDelayMillis) { "maxDelayMillis must be >= initialDelayMillis" }
  }

  /**
   * Determines whether a failed attempt may be retried safely.
   * Never retries non-retryable failures or consequential actions with uncertain outcomes.
   */
  fun shouldRetry(
    failure: AutomationFailure,
    attemptNumber: Int,
    isConsequentialAction: Boolean,
    outcomeUncertain: Boolean,
  ): Boolean {
    if (attemptNumber >= maxRetries) return false
    if (!failure.isRetryable || !failure.category.isRetryableByDefault()) return false
    if (isConsequentialAction && outcomeUncertain) return false
    return true
  }

  fun delayForRetryAttempt(retryIndexZeroBased: Int): Long {
    if (initialDelayMillis == 0L) return 0L
    val computed = (initialDelayMillis * backoffMultiplier.pow(retryIndexZeroBased.coerceAtLeast(0).toDouble())).toLong()
    return min(computed, maxDelayMillis)
  }
}

data class AlternativeSelectorConfidencePolicy(
  val allowAlternativeSelectors: Boolean = true,
  val minimumConfidenceScore: Float = 0.50f,
  val requireCategoryCompatibility: Boolean = true,
)
