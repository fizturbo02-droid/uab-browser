package com.uab.automation

import com.uab.recorder.RecorderSensitiveDataGuard
import kotlinx.serialization.Serializable
import org.json.JSONObject

/**
 * Classification disposition for potential CAPTCHA, MFA, or anti-bot detections.
 */
@Serializable
enum class SecurityChallengeDisposition {
  /** Confirmed ordinary page or passive background telemetry (e.g., invisible reCAPTCHA v3 badge). */
  NONE,

  /** Confirmed active CAPTCHA, MFA, or anti-bot challenge blocking the page; automation must stop. */
  CONFIRMED_BLOCK,

  /** Partial or ambiguous signal; pause conservatively and ask the user to inspect the live page. */
  AMBIGUOUS_REVIEW,
}

@Serializable
enum class SecurityChallengeCategory(val displayName: String) {
  NONE("No Challenge"),
  PASSIVE_TELEMETRY_IGNORED("Passive Anti-Abuse Badge (Ignored)"),
  CAPTCHA_WIDGET("Visible CAPTCHA Widget"),
  CAPTCHA_INTERSTITIAL("CAPTCHA Interstitial Page"),
  ANTI_BOT_INTERSTITIAL("Anti-Bot Interstitial Page"),
  MFA_CHALLENGE("MFA / Verification Challenge"),
  AMBIGUOUS_SIGNAL("Ambiguous Security Signal"),
}

@Serializable
enum class DetectionConfidence {
  HIGH,
  MEDIUM,
  LOW,
}

/**
 * Structured, privacy-safe evidence assessment for CAPTCHA / MFA / anti-bot detection.
 * Never includes passwords, cookies, tokens, query parameters, or sensitive page content.
 */
@Serializable
data class SecurityChallengeAssessment(
  val disposition: SecurityChallengeDisposition,
  val category: SecurityChallengeCategory,
  val triggeringRule: String,
  val confidence: DetectionConfidence,
  val sanitizedReason: String,
) {
  fun toStructuredDiagnosticSummary(): String =
    "[category=${category.name}, rule=$triggeringRule, confidence=${confidence.name}] $sanitizedReason"

  companion object {
    val NONE = SecurityChallengeAssessment(
      disposition = SecurityChallengeDisposition.NONE,
      category = SecurityChallengeCategory.NONE,
      triggeringRule = "NONE",
      confidence = DetectionConfidence.HIGH,
      sanitizedReason = "No security challenge detected.",
    )
  }
}

data class VisibleChallengeIframeSignal(
  val provider: String,
  val width: Int,
  val height: Int,
  val inBadge: Boolean = false,
  val isInvisibleParam: Boolean = false,
)

data class VisibleChallengeContainerSignal(
  val kind: String,
  val hasVisibleIframe: Boolean,
  val isInvisibleAttr: Boolean = false,
  val inBadge: Boolean = false,
  val width: Int = 0,
  val height: Int = 0,
)

/**
 * Sanitized structural DOM signals gathered from the page during target inspection.
 * Deliberately excludes raw input values, cookies, auth tokens, query strings, and full page text.
 */
data class PageChallengeSignals(
  val urlHost: String = "",
  val urlPath: String = "",
  val bodyTextLength: Int = 0,
  val hasInterstitialTitle: Boolean = false,
  val hasInterstitialKeywords: Boolean = false,
  val visibleActiveIframes: List<VisibleChallengeIframeSignal> = emptyList(),
  val passiveBadgesCount: Int = 0,
  val visibleChallengeContainers: List<VisibleChallengeContainerSignal> = emptyList(),
  val visibleMfaGate: Boolean = false,
  val ambiguousDialogs: List<String> = emptyList(),
)

/**
 * Evidence-based classifier that distinguishes:
 * 1. Confirmed active CAPTCHA / MFA / anti-bot challenges (hard block, never bypassed or auto-retried),
 * 2. Ambiguous security signals (conservative pause for explicit user review), and
 * 3. Ordinary web content & passive background telemetry such as invisible reCAPTCHA v3 / Enterprise
 *    badges and hidden offscreen bframes used on normal pages like Google Flow.
 */
object SecurityChallengeClassifier {

  private val DEDICATED_CHALLENGE_PATH_PREFIXES = listOf(
    "/cdn-cgi/challenge-platform",
    "/cdn-cgi/l/chk_captcha",
    "/captcha/challenge",
    "/arkose/challenge",
    "/verify-human",
    "/bot-check",
  )

  private val EXPLICIT_CAPTCHA_PHRASES = listOf(
    "i'm not a robot",
    "i am not a robot",
    "verify you are human",
    "verify that you are human",
    "complete recaptcha",
    "complete the recaptcha",
    "complete captcha",
    "complete the captcha",
    "solve captcha",
    "solve the captcha",
    "solve this puzzle",
    "select all images with",
    "select all squares with",
    "press and hold to verify",
    "type the characters you see",
    "enter the characters you see",
    "cloudflare turnstile",
    "hcaptcha checkbox",
    "prove you are human",
    "confirm you are not a robot",
  )

  private val EXPLICIT_MFA_PHRASES = listOf(
    "enter one-time passcode",
    "enter your one-time passcode",
    "enter authenticator code",
    "enter your authenticator code",
    "two-factor authenticator code",
    "enter your two-factor",
    "enter 6-digit verification code",
    "enter verification code to continue",
    "two-factor authentication code",
    "2-step verification code",
  )

  private val BENIGN_CONTEXT_MARKERS = listOf(
    "protected by recaptcha",
    "recaptcha privacy",
    "recaptcha terms",
    "privacy - terms",
    "privacy policy",
    "terms of service",
    "security checkup",
    "rate limit",
    "rate limits",
    "access denied log",
    "access denied error",
    "2fa settings",
    "mfa settings",
    "two-factor settings",
    "enable 2fa",
    "enable mfa",
    "enable two-factor",
    "manage 2fa",
    "manage mfa",
    "configure mfa",
    "configure 2fa",
    "documentation",
    "about recaptcha",
    "about captcha",
    "what is captcha",
    "what is recaptcha",
    "how recaptcha",
    "how captcha",
    "learn more",
    "help center",
    "faq",
    "guide",
  )

  private val AMBIGUOUS_STANDALONE_TARGET_LABELS = setOf(
    "captcha",
    "recaptcha",
    "hcaptcha",
    "turnstile",
    "security check",
    "human verification",
    "bot check",
    "verify human",
    "robot check",
    "security verification",
  )

  private val SENSITIVE_PATTERN = Regex(
    "(?i)(bearer\\s+[a-z0-9._-]+|sxsrf=[^&\\s]+|token=[^&\\s]+|cookie=[^&\\s]+|password=[^&\\s]+|AIza[0-9A-Za-z_-]{20,}|sk-[a-zA-Z0-9]{16,})"
  )

  fun parseSignals(signalsJson: JSONObject?): PageChallengeSignals? {
    if (signalsJson == null) return null

    val iframes = mutableListOf<VisibleChallengeIframeSignal>()
    val iframeArr = signalsJson.optJSONArray("visibleActiveIframes")
    if (iframeArr != null) {
      for (i in 0 until iframeArr.length()) {
        val obj = iframeArr.optJSONObject(i) ?: continue
        val provider = obj.optString("provider", "").trim().lowercase()
        if (provider.isEmpty()) continue
        iframes.add(
          VisibleChallengeIframeSignal(
            provider = provider,
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            inBadge = obj.optBoolean("inBadge", false),
            isInvisibleParam = obj.optBoolean("isInvisibleParam", false),
          )
        )
      }
    }

    val containers = mutableListOf<VisibleChallengeContainerSignal>()
    val containerArr = signalsJson.optJSONArray("visibleChallengeContainers")
    if (containerArr != null) {
      for (i in 0 until containerArr.length()) {
        val obj = containerArr.optJSONObject(i) ?: continue
        val kind = obj.optString("kind", "").trim().lowercase()
        if (kind.isEmpty()) continue
        containers.add(
          VisibleChallengeContainerSignal(
            kind = kind,
            hasVisibleIframe = obj.optBoolean("hasVisibleIframe", false),
            isInvisibleAttr = obj.optBoolean("isInvisibleAttr", false),
            inBadge = obj.optBoolean("inBadge", false),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
          )
        )
      }
    }

    val dialogs = mutableListOf<String>()
    val dialogArr = signalsJson.optJSONArray("ambiguousDialogs")
    if (dialogArr != null) {
      for (i in 0 until dialogArr.length()) {
        val tag = dialogArr.optString(i, "").trim()
        if (tag.isNotEmpty()) dialogs.add(tag)
      }
    }

    return PageChallengeSignals(
      urlHost = signalsJson.optString("urlHost", "").trim().lowercase(),
      urlPath = signalsJson.optString("urlPath", "").trim().lowercase().substringBefore('?').substringBefore('#'),
      bodyTextLength = signalsJson.optInt("bodyTextLength", 0),
      hasInterstitialTitle = signalsJson.optBoolean("hasInterstitialTitle", false),
      hasInterstitialKeywords = signalsJson.optBoolean("hasInterstitialKeywords", false),
      visibleActiveIframes = iframes,
      passiveBadgesCount = signalsJson.optInt("passiveBadgesCount", 0),
      visibleChallengeContainers = containers,
      visibleMfaGate = signalsJson.optBoolean("visibleMfaGate", false),
      ambiguousDialogs = dialogs,
    )
  }

  /**
   * Evaluates structured page DOM signals, optional legacy string fallback, and resolved target text.
   * Confirmed blocks always take precedence over ambiguous signals, which take precedence over benign/none.
   */
  fun assessPageAndTarget(
    signals: PageChallengeSignals?,
    legacyChallengeString: String? = null,
    targetAccessibleName: String? = null,
    targetVisibleText: String? = null,
  ): SecurityChallengeAssessment {
    val pageAssessment = if (signals != null) {
      assessPageSignals(signals)
    } else if (!legacyChallengeString.isNullOrBlank()) {
      SecurityChallengeAssessment(
        disposition = SecurityChallengeDisposition.CONFIRMED_BLOCK,
        category = SecurityChallengeCategory.CAPTCHA_WIDGET,
        triggeringRule = "LEGACY_PAGE_CHALLENGE_SIGNAL",
        confidence = DetectionConfidence.HIGH,
        sanitizedReason = sanitizeReason(legacyChallengeString),
      )
    } else {
      SecurityChallengeAssessment.NONE
    }

    if (pageAssessment.disposition == SecurityChallengeDisposition.CONFIRMED_BLOCK) {
      return pageAssessment
    }

    val targetAssessment = assessTargetText(
      listOfNotNull(targetAccessibleName, targetVisibleText)
        .filter { it.isNotBlank() }
        .distinct()
        .joinToString(" ")
    )

    if (targetAssessment.disposition == SecurityChallengeDisposition.CONFIRMED_BLOCK) {
      return targetAssessment
    }

    if (pageAssessment.disposition == SecurityChallengeDisposition.AMBIGUOUS_REVIEW) {
      return pageAssessment
    }

    if (targetAssessment.disposition == SecurityChallengeDisposition.AMBIGUOUS_REVIEW) {
      return targetAssessment
    }

    return pageAssessment
  }

  fun assessPageSignals(signals: PageChallengeSignals): SecurityChallengeAssessment {
    val host = signals.urlHost.lowercase()
    val path = signals.urlPath.lowercase().substringBefore('?').substringBefore('#')

    // 1. Dedicated challenge URL path (strictly path/host, never arbitrary query strings like ?q=recaptcha)
    val isGoogleSorry = (host == "google.com" || host.endsWith(".google.com")) &&
      (path == "/sorry" || path.startsWith("/sorry/"))
    val isDedicatedPath = isGoogleSorry || DEDICATED_CHALLENGE_PATH_PREFIXES.any { path.startsWith(it) || path.contains(it) }
    if (isDedicatedPath) {
      return SecurityChallengeAssessment(
        disposition = SecurityChallengeDisposition.CONFIRMED_BLOCK,
        category = SecurityChallengeCategory.CAPTCHA_INTERSTITIAL,
        triggeringRule = "DEDICATED_CHALLENGE_URL_PATH",
        confidence = DetectionConfidence.HIGH,
        sanitizedReason = "Dedicated anti-bot or CAPTCHA challenge page path detected (${sanitizePathForLog(path)}).",
      )
    }

    // 2. Confirmed visible interactive CAPTCHA / anti-bot iframes
    for (iframe in signals.visibleActiveIframes) {
      if (iframe.inBadge || iframe.isInvisibleParam) {
        // Passive invisible reCAPTCHA v3 / Enterprise badge — never a blocking challenge
        continue
      }
      when (iframe.provider) {
        "recaptcha_bframe" -> {
          if (iframe.width >= 120 && iframe.height >= 120) {
            return SecurityChallengeAssessment(
              disposition = SecurityChallengeDisposition.CONFIRMED_BLOCK,
              category = SecurityChallengeCategory.CAPTCHA_WIDGET,
              triggeringRule = "VISIBLE_RECAPTCHA_BFRAME_OVERLAY",
              confidence = DetectionConfidence.HIGH,
              sanitizedReason = "Visible interactive reCAPTCHA challenge overlay detected (${iframe.width}x${iframe.height}px).",
            )
          }
        }
        "recaptcha_anchor" -> {
          if (iframe.width >= 150 && iframe.height >= 50) {
            return SecurityChallengeAssessment(
              disposition = SecurityChallengeDisposition.CONFIRMED_BLOCK,
              category = SecurityChallengeCategory.CAPTCHA_WIDGET,
              triggeringRule = "VISIBLE_RECAPTCHA_CHECKBOX_ANCHOR",
              confidence = DetectionConfidence.HIGH,
              sanitizedReason = "Visible interactive reCAPTCHA checkbox widget detected (${iframe.width}x${iframe.height}px).",
            )
          }
        }
        "hcaptcha" -> {
          if (iframe.width >= 120 && iframe.height >= 50) {
            return SecurityChallengeAssessment(
              disposition = SecurityChallengeDisposition.CONFIRMED_BLOCK,
              category = SecurityChallengeCategory.CAPTCHA_WIDGET,
              triggeringRule = "VISIBLE_HCAPTCHA_IFRAME",
              confidence = DetectionConfidence.HIGH,
              sanitizedReason = "Visible interactive hCaptcha challenge iframe detected (${iframe.width}x${iframe.height}px).",
            )
          }
        }
        "turnstile" -> {
          if (iframe.width >= 120 && iframe.height >= 40) {
            return SecurityChallengeAssessment(
              disposition = SecurityChallengeDisposition.CONFIRMED_BLOCK,
              category = SecurityChallengeCategory.CAPTCHA_WIDGET,
              triggeringRule = "VISIBLE_CLOUDFLARE_TURNSTILE_IFRAME",
              confidence = DetectionConfidence.HIGH,
              sanitizedReason = "Visible Cloudflare Turnstile verification iframe detected (${iframe.width}x${iframe.height}px).",
            )
          }
        }
        "arkose", "geetest" -> {
          if (iframe.width >= 120 && iframe.height >= 80) {
            return SecurityChallengeAssessment(
              disposition = SecurityChallengeDisposition.CONFIRMED_BLOCK,
              category = SecurityChallengeCategory.CAPTCHA_WIDGET,
              triggeringRule = "VISIBLE_ANTIBOT_CHALLENGE_IFRAME",
              confidence = DetectionConfidence.HIGH,
              sanitizedReason = "Visible ${iframe.provider} anti-bot challenge iframe detected (${iframe.width}x${iframe.height}px).",
            )
          }
        }
      }
    }

    // 3. Confirmed visible Cloudflare / anti-bot interstitial DOM elements
    val visibleInterstitialDom = signals.visibleChallengeContainers.firstOrNull {
      it.kind == "cf-challenge-running" || it.kind == "challenge-running" || it.kind == "challenge-form"
    }
    if (visibleInterstitialDom != null) {
      return SecurityChallengeAssessment(
        disposition = SecurityChallengeDisposition.CONFIRMED_BLOCK,
        category = SecurityChallengeCategory.ANTI_BOT_INTERSTITIAL,
        triggeringRule = "VISIBLE_CLOUDFLARE_CHALLENGE_DOM",
        confidence = DetectionConfidence.HIGH,
        sanitizedReason = "Visible anti-bot interstitial container (${visibleInterstitialDom.kind}) detected on page.",
      )
    }

    // 4. Confirmed visible interactive CAPTCHA container with an active visible iframe
    val activeContainer = signals.visibleChallengeContainers.firstOrNull {
      !it.isInvisibleAttr && !it.inBadge && it.hasVisibleIframe &&
        (it.kind == "g-recaptcha" || it.kind == "h-captcha" || it.kind == "cf-turnstile")
    }
    if (activeContainer != null) {
      return SecurityChallengeAssessment(
        disposition = SecurityChallengeDisposition.CONFIRMED_BLOCK,
        category = SecurityChallengeCategory.CAPTCHA_WIDGET,
        triggeringRule = "VISIBLE_ACTIVE_CAPTCHA_CONTAINER",
        confidence = DetectionConfidence.HIGH,
        sanitizedReason = "Visible CAPTCHA widget container (${activeContainer.kind}) with active challenge frame detected.",
      )
    }

    // 5. Confirmed short interstitial page (title + body keywords + compact interstitial body)
    if (signals.hasInterstitialTitle && signals.hasInterstitialKeywords && signals.bodyTextLength <= 2500) {
      return SecurityChallengeAssessment(
        disposition = SecurityChallengeDisposition.CONFIRMED_BLOCK,
        category = SecurityChallengeCategory.ANTI_BOT_INTERSTITIAL,
        triggeringRule = "INTERSTITIAL_TITLE_AND_BODY_MATCH",
        confidence = DetectionConfidence.HIGH,
        sanitizedReason = "Anti-bot human verification interstitial page detected.",
      )
    }

    // 6. Confirmed visible MFA / OTP verification gate
    if (signals.visibleMfaGate) {
      return SecurityChallengeAssessment(
        disposition = SecurityChallengeDisposition.CONFIRMED_BLOCK,
        category = SecurityChallengeCategory.MFA_CHALLENGE,
        triggeringRule = "VISIBLE_MFA_OTP_GATE",
        confidence = DetectionConfidence.HIGH,
        sanitizedReason = "Visible multi-factor authentication or one-time code verification gate detected on page.",
      )
    }

    // 7. Ambiguous signals -> conservative manual review instead of silent pass or blind hard block
    val unloadedVisibleContainer = signals.visibleChallengeContainers.firstOrNull {
      !it.isInvisibleAttr && !it.inBadge && !it.hasVisibleIframe &&
        (it.kind == "g-recaptcha" || it.kind == "h-captcha" || it.kind == "cf-turnstile") &&
        it.width >= 80 && it.height >= 40
    }
    if (unloadedVisibleContainer != null) {
      return SecurityChallengeAssessment(
        disposition = SecurityChallengeDisposition.AMBIGUOUS_REVIEW,
        category = SecurityChallengeCategory.AMBIGUOUS_SIGNAL,
        triggeringRule = "AMBIGUOUS_VISIBLE_CAPTCHA_CONTAINER_NO_IFRAME",
        confidence = DetectionConfidence.MEDIUM,
        sanitizedReason = "Visible ${unloadedVisibleContainer.kind} container (${unloadedVisibleContainer.width}x${unloadedVisibleContainer.height}px) detected without a loaded challenge iframe. Please inspect the page before continuing.",
      )
    }

    if (signals.ambiguousDialogs.isNotEmpty()) {
      return SecurityChallengeAssessment(
        disposition = SecurityChallengeDisposition.AMBIGUOUS_REVIEW,
        category = SecurityChallengeCategory.AMBIGUOUS_SIGNAL,
        triggeringRule = "AMBIGUOUS_VERIFICATION_DIALOG",
        confidence = DetectionConfidence.MEDIUM,
        sanitizedReason = "Visible dialog contains security verification wording (${signals.ambiguousDialogs.first().take(48)}) without a confirmed CAPTCHA widget. Please review the page.",
      )
    }

    if (signals.hasInterstitialTitle && !signals.hasInterstitialKeywords && signals.bodyTextLength in 1..1500) {
      return SecurityChallengeAssessment(
        disposition = SecurityChallengeDisposition.AMBIGUOUS_REVIEW,
        category = SecurityChallengeCategory.AMBIGUOUS_SIGNAL,
        triggeringRule = "AMBIGUOUS_INTERSTITIAL_TITLE",
        confidence = DetectionConfidence.LOW,
        sanitizedReason = "Compact page title resembles a verification interstitial without confirmed anti-bot markers. Please inspect the page.",
      )
    }

    // 8. Passive invisible reCAPTCHA v3 / Enterprise badge or hidden offscreen bframe safely ignored
    val ignoredPassiveCount = signals.passiveBadgesCount +
      signals.visibleActiveIframes.count { it.inBadge || it.isInvisibleParam } +
      signals.visibleChallengeContainers.count { it.inBadge || it.isInvisibleAttr }
    if (ignoredPassiveCount > 0) {
      return SecurityChallengeAssessment(
        disposition = SecurityChallengeDisposition.NONE,
        category = SecurityChallengeCategory.PASSIVE_TELEMETRY_IGNORED,
        triggeringRule = "PASSIVE_RECAPTCHA_TELEMETRY_IGNORED",
        confidence = DetectionConfidence.HIGH,
        sanitizedReason = "Ignored $ignoredPassiveCount passive/invisible anti-abuse badge or hidden offscreen challenge element(s); no active challenge is blocking the page.",
      )
    }

    return SecurityChallengeAssessment.NONE
  }

  /**
   * Evidence-based assessment of a target element's accessible name / visible text.
   * Rejects overly broad substring matches on ordinary website UI (e.g., "Protected by reCAPTCHA",
   * "Security Checkup", "API Rate Limits", "2FA Settings", "What is CAPTCHA?").
   */
  fun assessTargetText(rawText: String?): SecurityChallengeAssessment {
    if (rawText.isNullOrBlank()) return SecurityChallengeAssessment.NONE
    val normalized = rawText.trim().replace(Regex("\\s+"), " ")
    val lower = normalized.lowercase()

    // Explicit active CAPTCHA prompt phrases are always confirmed blocks (even if short or long)
    val explicitCaptcha = EXPLICIT_CAPTCHA_PHRASES.firstOrNull { lower.contains(it) }
    if (explicitCaptcha != null) {
      return SecurityChallengeAssessment(
        disposition = SecurityChallengeDisposition.CONFIRMED_BLOCK,
        category = SecurityChallengeCategory.CAPTCHA_WIDGET,
        triggeringRule = "TARGET_EXPLICIT_CAPTCHA_PHRASE",
        confidence = DetectionConfidence.HIGH,
        sanitizedReason = "Target control matches active CAPTCHA verification prompt ('$explicitCaptcha').",
      )
    }

    // Explicit active MFA verification prompts
    val explicitMfa = EXPLICIT_MFA_PHRASES.firstOrNull { lower.contains(it) }
    if (explicitMfa != null) {
      return SecurityChallengeAssessment(
        disposition = SecurityChallengeDisposition.CONFIRMED_BLOCK,
        category = SecurityChallengeCategory.MFA_CHALLENGE,
        triggeringRule = "TARGET_EXPLICIT_MFA_PHRASE",
        confidence = DetectionConfidence.HIGH,
        sanitizedReason = "Target control matches active multi-factor authentication prompt ('$explicitMfa').",
      )
    }

    // Benign informational / settings / footer wording must NOT trigger a block or false review
    if (BENIGN_CONTEXT_MARKERS.any { lower.contains(it) }) {
      return SecurityChallengeAssessment.NONE
    }

    // Standalone ambiguous challenge label on a control -> conservative manual review
    val stripped = lower.trim('.', '!', '?', ':', ';', '-', ' ')
    if (stripped in AMBIGUOUS_STANDALONE_TARGET_LABELS) {
      return SecurityChallengeAssessment(
        disposition = SecurityChallengeDisposition.AMBIGUOUS_REVIEW,
        category = SecurityChallengeCategory.AMBIGUOUS_SIGNAL,
        triggeringRule = "AMBIGUOUS_TARGET_CHALLENGE_LABEL",
        confidence = DetectionConfidence.LOW,
        sanitizedReason = "Target element has an ambiguous security-related label ('$stripped'). Please confirm it is not a CAPTCHA or verification gate.",
      )
    }

    return SecurityChallengeAssessment.NONE
  }

  fun sanitizeReason(raw: String): String {
    val trimmed = raw.trim().replace(Regex("\\s+"), " ").take(240)
    val noSecrets = SENSITIVE_PATTERN.replace(trimmed, "[REDACTED]")
    val safeUrlStripped = if (noSecrets.contains("http://") || noSecrets.contains("https://")) {
      noSecrets.replace(Regex("https?://[^\\s)]+")) { match ->
        RecorderSensitiveDataGuard.sanitizeUrl(match.value)
      }
    } else {
      noSecrets
    }
    return AutomationResultSerializer.sanitizeSafeMessage(safeUrlStripped)
  }

  private fun sanitizePathForLog(path: String): String {
    val clean = path.substringBefore('?').substringBefore('#').take(80)
    return if (clean.isBlank()) "/" else clean
  }
}
