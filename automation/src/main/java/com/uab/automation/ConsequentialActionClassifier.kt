package com.uab.automation

import com.uab.recorder.RecordedActionRecord
import com.uab.recorder.RecordedActionType
import com.uab.recorder.RecorderSensitiveDataGuard

/**
 * Multi-signal, conservative classifier for potentially consequential actions (Milestone 5.1).
 *
 * Combines:
 * - Action type (FORM_SUBMIT and CLICK)
 * - Element tag, input type, ARIA role, and submit semantics
 * - Accessible name, visible text, ARIA label, and button value
 * - Element attributes (id, name, data-*)
 * - Associated form metadata (method, action URL, sensitive fields, field count, form label)
 * - Link destination URL
 * - Surrounding container/dialog/section context
 *
 * Classification is intentionally conservative: when an action carries potentially irreversible
 * signals and its intent cannot be confidently established as ordinary navigation/UI interaction,
 * it is classified as UNKNOWN_CONSEQUENTIAL and requires explicit user confirmation.
 */
object ConsequentialActionClassifier {

  private val PAYMENT_TEXT_REGEX = Regex(
    """\b(pay\s*now|pay\s+\$|pay\b|payment|confirm\s+payment|authorize\s+payment|authorize\s+charge|charge\s+card|send\s+money|wire\s+transfer|bank\s+transfer|transfer\s+funds|transfer|withdraw|payout|donate|tip\s+now|send\s+crypto|sign\s+transaction|capture\s+payment|submit\s+payment|make\s+payment)\b""",
    RegexOption.IGNORE_CASE,
  )

  private val PURCHASE_TEXT_REGEX = Regex(
    """\b(buy\s*now|buy\b|purchase|place\s+order|complete\s+order|confirm\s+order|submit\s+order|complete\s+purchase|confirm\s+purchase|checkout|check\s+out|proceed\s+to\s+checkout|order\s+now|book\s+now|reserve\s+now|finalize\s+order)\b""",
    RegexOption.IGNORE_CASE,
  )

  private val DELETE_TEXT_REGEX = Regex(
    """\b(delete|delete\s+permanently|remove\s+account|delete\s+account|erase|destroy|purge|wipe|trash|discard\s+permanently|terminate|revoke|revoke\s+access|clear\s+all|drop\s+table|uninstall|remove\s+forever)\b""",
    RegexOption.IGNORE_CASE,
  )

  private val REMOVE_WORD_REGEX = Regex("""\bremove\b""", RegexOption.IGNORE_CASE)

  private val ACCOUNT_TEXT_REGEX = Regex(
    """\b(subscribe|unsubscribe|cancel\s+subscription|cancel\s+plan|upgrade\s+plan|downgrade\s+plan|close\s+account|deactivate|disable\s+account|suspend\s+account|reset\s+password|change\s+password|update\s+password|change\s+email|update\s+billing|enable\s+2fa|disable\s+2fa|sign\s+out|log\s+out|logout|grant\s+access|grant\s+permission|approve\s+access|authorize\s+app|transfer\s+ownership|leave\s+team|leave\s+organization)\b""",
    RegexOption.IGNORE_CASE,
  )

  private val SEND_MESSAGE_TEXT_REGEX = Regex(
    """\b(send\s+message|send\s+email|send\s+reply|send\s+invite|send\s+request|send\s+inquiry|send\b|submit\s+message|submit\s+feedback|submit\s+ticket|submit\s+application|submit\s+request|submit\s+inquiry|submit\s+form|forward\s+message)\b""",
    RegexOption.IGNORE_CASE,
  )

  private val PUBLISH_POST_TEXT_REGEX = Regex(
    """\b(publish|post\s+comment|post\s+reply|create\s+post|publish\s+post|share\s+publicly|go\s+live|broadcast|deploy|release\s+version|merge\s+pull\s+request|tweet|repost|\bpost\b)\b""",
    RegexOption.IGNORE_CASE,
  )

  private val AMBIGUOUS_COMMIT_VERB_REGEX = Regex(
    """\b(confirm|approve|authorize|execute|commit|finalize|complete|finish|apply\s+changes|save\s+changes|accept|agree|submit|proceed|yes\b)\b""",
    RegexOption.IGNORE_CASE,
  )

  private val BENIGN_NAV_OR_UI_TEXT_REGEX = Regex(
    """^(next|back|previous|prev|cancel|close|dismiss|skip|filter|sort|search|more|details|view|open|menu|home|about|docs|documentation|help|products|catalog|categories|profile|settings|tab|expand|collapse|show|hide|start|continue|learn\s+more|read\s+more|step\s+\d+|item\s*\w*)$""",
    RegexOption.IGNORE_CASE,
  )

  private val PAYMENT_URL_REGEX = Regex(
    """(/pay\b|/payment|/transfer|/wire|/withdraw|/donate|/charge|/payout|/billing/pay|[?&]action=(pay|transfer|charge|withdraw))""",
    RegexOption.IGNORE_CASE,
  )

  private val PURCHASE_URL_REGEX = Regex(
    """(/checkout|/order/(place|confirm|complete|submit)|/purchase|/buy\b|[?&]action=(buy|purchase|checkout|order))""",
    RegexOption.IGNORE_CASE,
  )

  private val DELETE_URL_REGEX = Regex(
    """(/delete|/remove|/destroy|/purge|/revoke|/terminate|[?&](action|method|_method)=(delete|remove|destroy|revoke))""",
    RegexOption.IGNORE_CASE,
  )

  private val ACCOUNT_URL_REGEX = Regex(
    """(/account/(close|delete|deactivate|security|billing)|/subscription|/cancel[-_]?plan|/password/(reset|change)|/oauth/authorize|/permissions/grant|/logout|/signout)""",
    RegexOption.IGNORE_CASE,
  )

  private val SEND_URL_REGEX = Regex(
    """(/send\b|/messages?/send|/mail/send|/contact/submit|/ticket/create|/inquiry|/apply\b|^mailto:|^sms:|^tel:)""",
    RegexOption.IGNORE_CASE,
  )

  private val PUBLISH_URL_REGEX = Regex(
    """(/publish|/posts?/create|/comments?/create|/broadcast|/deploy|/release|/merge\b)""",
    RegexOption.IGNORE_CASE,
  )

  private val MUTATING_URL_HINT_REGEX = Regex(
    """(/confirm|/approve|/authorize|/execute|/commit|/submit|[?&](action|cmd|op|method|_method)=(post|put|patch|delete|confirm|approve|submit|execute))""",
    RegexOption.IGNORE_CASE,
  )

  private val HIGH_RISK_CONTAINER_REGEX = Regex(
    """\b(checkout|payment|billing|order\s+summary|confirm\s+your|are\s+you\s+sure|cannot\s+be\s+undone|irreversible|permanently|danger\s+zone|delete\s+account|wire\s+transfer|authorize|send\s+message|compose|publish)\b""",
    RegexOption.IGNORE_CASE,
  )

  private val HIGH_RISK_PAGE_URL_REGEX = Regex(
    """(/checkout|/pay|/payment|/billing|/transfer|/delete|/account|/security|/admin|/confirm|/order|/compose|/publish)""",
    RegexOption.IGNORE_CASE,
  )

  private val MUTATING_HTTP_METHODS = setOf("POST", "PUT", "PATCH", "DELETE")

  fun classify(
    action: RecordedActionRecord,
    semantic: TargetSemanticMetadata? = null,
    formActionHost: String? = null,
    hasSensitiveFormFields: Boolean = false,
    resolvedLabel: String? = null,
  ): ConsequentialAssessment {
    val isEnterKeyPress = action.actionType == RecordedActionType.KEY_PRESS &&
      action.payload.keyName.equals("Enter", ignoreCase = true)
    if (action.actionType != RecordedActionType.FORM_SUBMIT &&
      action.actionType != RecordedActionType.CLICK &&
      action.actionType != RecordedActionType.VISUAL_CLICK &&
      !isEnterKeyPress
    ) {
      return ConsequentialAssessment(
        requiresConfirmation = false,
        category = ConsequentialActionCategory.ORDINARY_INTERACTION,
      )
    }

    val tag = semantic?.tagName?.lowercase()?.ifBlank { action.target.tagName.lowercase() }
      ?: action.target.tagName.lowercase()
    val inputType = semantic?.inputType?.lowercase().orEmpty()
    val ariaRole = semantic?.ariaRole?.lowercase().orEmpty()
    val isLink = tag == "a" || ariaRole == "link"
    val isSubmitControl = (semantic?.isSubmitControl == true) ||
      (tag == "input" && inputType == "submit") ||
      (tag == "button" && inputType == "submit")
    val hasAssociatedForm = (semantic?.hasAssociatedForm == true) || action.actionType == RecordedActionType.FORM_SUBMIT
    val effectiveFormMethod = (semantic?.formMethod ?: action.payload.formMethod)?.uppercase()
    val effectiveFormAction = semantic?.formActionUrl ?: formActionHost ?: action.payload.formAction
    val effectiveDestination = semantic?.destinationUrl ?: effectiveFormAction
    val effectiveFormSensitive = (semantic?.formHasSensitiveFields == true) || hasSensitiveFormFields
    val containerContext = semantic?.containerContext.orEmpty()
    val currentPageUrl = semantic?.currentPageUrl?.ifBlank { action.payload.pageUrl } ?: action.payload.pageUrl

    val displayLabel = resolvedLabel?.takeIf { it.isNotBlank() }
      ?: semantic?.accessibleName?.takeIf { it.isNotBlank() }
      ?: semantic?.ariaLabel?.takeIf { it.isNotBlank() }
      ?: semantic?.visibleText?.takeIf { it.isNotBlank() }
      ?: action.target.preferredDisplayLabel()

    // Direct text/label signals on the target element itself
    val targetTextSignals = listOfNotNull(
      resolvedLabel,
      semantic?.accessibleName,
      semantic?.ariaLabel,
      semantic?.visibleText,
      semantic?.buttonValue,
      action.target.accessibleName,
      action.target.sanitizedText,
      action.description,
    ).joinToString(" ").trim()

    // Attribute & data-* signals on the target element
    val dataAttrText = buildList {
      semantic?.dataAttributes?.forEach { (k, v) -> add("$k $v") }
      action.target.stableAttributes.forEach { (k, v) -> add("$k $v") }
    }.joinToString(" ")

    val attributeSignals = listOfNotNull(
      semantic?.elementId ?: action.target.elementId,
      semantic?.nameAttribute ?: action.target.nameAttribute,
      dataAttrText.takeIf { it.isNotBlank() },
      semantic?.formLabel,
    ).joinToString(" ").trim()

    val combinedTargetAndAttrs = "$targetTextSignals $attributeSignals".trim()
    val combinedWithContext = "$combinedTargetAndAttrs $containerContext".trim()

    val isBenignReadOnlyLink = isLink &&
      !isSubmitControl &&
      !hasAssociatedForm &&
      !hasMutatingDataAttribute(semantic, action) &&
      BENIGN_NAV_OR_UI_TEXT_REGEX.matches(displayLabel.trim()) &&
      effectiveDestination?.let { !isConsequentialDestinationUrl(it) } != false

    if (action.actionType == RecordedActionType.CLICK && isBenignReadOnlyLink) {
      return ConsequentialAssessment(
        requiresConfirmation = false,
        category = ConsequentialActionCategory.ORDINARY_INTERACTION,
      )
    }

    val reasons = mutableListOf<String>()

    // 1. Specific high-confidence category detection combining text, attributes, destination URL, and form context
    val detectedCategory = detectSpecificCategory(
      action = action,
      targetText = targetTextSignals,
      attributeSignals = attributeSignals,
      containerContext = containerContext,
      destinationUrl = effectiveDestination,
      formActionUrl = effectiveFormAction,
      isLink = isLink,
      isSubmitControl = isSubmitControl,
      hasAssociatedForm = hasAssociatedForm,
      formMethod = effectiveFormMethod,
      reasons = reasons,
    )

    if (detectedCategory != null) {
      appendFormAndDestinationReasons(
        action = action,
        formMethod = effectiveFormMethod,
        destinationUrl = effectiveDestination,
        hasSensitiveFormFields = effectiveFormSensitive,
        containerContext = containerContext,
        reasons = reasons,
      )
      return buildConsequentialAssessment(
        action = action,
        category = detectedCategory,
        displayLabel = displayLabel,
        destinationUrl = effectiveDestination,
        reasons = reasons.distinct(),
      )
    }

    // 2. Conservative fallback rules for FORM_SUBMIT and ambiguous/uncertain consequential CLICKs
    val mutatingDataAttr = hasMutatingDataAttribute(semantic, action)
    val mutatingForm = hasAssociatedForm && (effectiveFormMethod in MUTATING_HTTP_METHODS || effectiveFormSensitive)
    val mutatingDestination = !effectiveDestination.isNullOrBlank() && MUTATING_URL_HINT_REGEX.containsMatchIn(effectiveDestination)
    val highRiskContainer = containerContext.isNotBlank() && HIGH_RISK_CONTAINER_REGEX.containsMatchIn(containerContext)
    val hasAmbiguousCommitVerb = AMBIGUOUS_COMMIT_VERB_REGEX.containsMatchIn(combinedTargetAndAttrs)
    val onHighRiskPage = currentPageUrl.isNotBlank() && HIGH_RISK_PAGE_URL_REGEX.containsMatchIn(currentPageUrl)
    val isUnlabeledOrIconOnlyButton = (tag == "button" || ariaRole == "button" || isSubmitControl) &&
      (semantic?.visibleText.isNullOrBlank() && semantic?.ariaLabel.isNullOrBlank() && semantic?.accessibleName.isNullOrBlank())

    if (action.actionType == RecordedActionType.FORM_SUBMIT) {
      reasons.add("Submits a web form (${effectiveFormMethod ?: "POST/GET"}) whose side effects cannot be guaranteed reversible")
      appendFormAndDestinationReasons(
        action = action,
        formMethod = effectiveFormMethod,
        destinationUrl = effectiveDestination,
        hasSensitiveFormFields = effectiveFormSensitive,
        containerContext = containerContext,
        reasons = reasons,
      )
      return buildConsequentialAssessment(
        action = action,
        category = ConsequentialActionCategory.UNKNOWN_CONSEQUENTIAL,
        displayLabel = displayLabel,
        destinationUrl = effectiveDestination,
        reasons = reasons.distinct(),
      )
    }

    // CLICK conservative checks
    if (isSubmitControl && hasAssociatedForm) {
      reasons.add("Clicks a form submit control (${if (effectiveFormMethod != null) effectiveFormMethod else "form"} submission)")
      appendFormAndDestinationReasons(
        action = action,
        formMethod = effectiveFormMethod,
        destinationUrl = effectiveDestination,
        hasSensitiveFormFields = effectiveFormSensitive,
        containerContext = containerContext,
        reasons = reasons,
      )
      return buildConsequentialAssessment(
        action = action,
        category = ConsequentialActionCategory.UNKNOWN_CONSEQUENTIAL,
        displayLabel = displayLabel,
        destinationUrl = effectiveDestination,
        reasons = reasons.distinct(),
      )
    }

    if (mutatingDataAttr) {
      reasons.add("Target carries mutating or confirmation data-* attributes")
    }
    if (mutatingDestination) {
      reasons.add("Destination URL indicates a state-changing endpoint")
    }
    if (hasAmbiguousCommitVerb && (mutatingForm || highRiskContainer || onHighRiskPage || mutatingDestination)) {
      reasons.add("Confirmation/commit verb detected inside a sensitive, mutating, or high-risk context")
    }
    if (isUnlabeledOrIconOnlyButton && (mutatingForm || highRiskContainer)) {
      reasons.add("Unlabeled or icon-only control inside a mutating form or confirmation container; intent cannot be verified safely")
    }
    if (highRiskContainer && !BENIGN_NAV_OR_UI_TEXT_REGEX.matches(displayLabel.trim()) && (hasAmbiguousCommitVerb || isSubmitControl || mutatingForm)) {
      reasons.add("Surrounding container indicates a potentially irreversible confirmation flow")
    }

    if (reasons.isNotEmpty()) {
      appendFormAndDestinationReasons(
        action = action,
        formMethod = effectiveFormMethod,
        destinationUrl = effectiveDestination,
        hasSensitiveFormFields = effectiveFormSensitive,
        containerContext = containerContext,
        reasons = reasons,
      )
      return buildConsequentialAssessment(
        action = action,
        category = ConsequentialActionCategory.UNKNOWN_CONSEQUENTIAL,
        displayLabel = displayLabel,
        destinationUrl = effectiveDestination,
        reasons = reasons.distinct(),
      )
    }

    // Check ambiguous standalone confirm/authorize/approve even without container when not benign nav
    if (
      Regex("""\b(confirm|authorize|approve|commit|finalize|submit)\b""", RegexOption.IGNORE_CASE)
        .containsMatchIn(targetTextSignals) &&
      !isLink
    ) {
      reasons.add("Ambiguous confirmation or submission control; conservatively requiring user approval")
      appendFormAndDestinationReasons(
        action = action,
        formMethod = effectiveFormMethod,
        destinationUrl = effectiveDestination,
        hasSensitiveFormFields = effectiveFormSensitive,
        containerContext = containerContext,
        reasons = reasons,
      )
      return buildConsequentialAssessment(
        action = action,
        category = ConsequentialActionCategory.UNKNOWN_CONSEQUENTIAL,
        displayLabel = displayLabel,
        destinationUrl = effectiveDestination,
        reasons = reasons.distinct(),
      )
    }

    return ConsequentialAssessment(
      requiresConfirmation = false,
      category = ConsequentialActionCategory.ORDINARY_INTERACTION,
    )
  }

  private fun detectSpecificCategory(
    action: RecordedActionRecord,
    targetText: String,
    attributeSignals: String,
    containerContext: String,
    destinationUrl: String?,
    formActionUrl: String?,
    isLink: Boolean,
    isSubmitControl: Boolean,
    hasAssociatedForm: Boolean,
    formMethod: String?,
    reasons: MutableList<String>,
  ): ConsequentialActionCategory? {
    val directSignals = "$targetText $attributeSignals".trim()
    val urlSignals = listOfNotNull(destinationUrl, formActionUrl).joinToString(" ")
    val isOrdinaryNavLabel = isLink && !isSubmitControl && BENIGN_NAV_OR_UI_TEXT_REGEX.matches(targetText.trim())

    // 1. PAYMENT_OR_TRANSFER
    if (PAYMENT_TEXT_REGEX.containsMatchIn(directSignals)) {
      reasons.add("Target semantics indicate a payment, charge, donation, or money transfer")
      return ConsequentialActionCategory.PAYMENT_OR_TRANSFER
    }
    if (!isOrdinaryNavLabel && urlSignals.isNotBlank() && PAYMENT_URL_REGEX.containsMatchIn(urlSignals)) {
      reasons.add("Destination URL targets a payment or funds transfer endpoint")
      return ConsequentialActionCategory.PAYMENT_OR_TRANSFER
    }
    if (
      (isSubmitControl || action.actionType == RecordedActionType.FORM_SUBMIT || AMBIGUOUS_COMMIT_VERB_REGEX.containsMatchIn(targetText)) &&
      PAYMENT_TEXT_REGEX.containsMatchIn(containerContext)
    ) {
      reasons.add("Action commits inside a payment or funds transfer container")
      return ConsequentialActionCategory.PAYMENT_OR_TRANSFER
    }

    // 2. PURCHASE_OR_CHECKOUT
    if (PURCHASE_TEXT_REGEX.containsMatchIn(directSignals)) {
      reasons.add("Target semantics indicate a purchase, order placement, or checkout action")
      return ConsequentialActionCategory.PURCHASE_OR_CHECKOUT
    }
    if (
      !isOrdinaryNavLabel &&
      urlSignals.isNotBlank() &&
      PURCHASE_URL_REGEX.containsMatchIn(urlSignals) &&
      (isSubmitControl || action.actionType == RecordedActionType.FORM_SUBMIT || hasAssociatedForm || !isLink || AMBIGUOUS_COMMIT_VERB_REGEX.containsMatchIn(targetText))
    ) {
      reasons.add("Destination URL targets a purchase or checkout endpoint")
      return ConsequentialActionCategory.PURCHASE_OR_CHECKOUT
    }
    if (
      (isSubmitControl || action.actionType == RecordedActionType.FORM_SUBMIT || AMBIGUOUS_COMMIT_VERB_REGEX.containsMatchIn(targetText)) &&
      PURCHASE_TEXT_REGEX.containsMatchIn(containerContext)
    ) {
      reasons.add("Action commits inside a purchase or checkout container")
      return ConsequentialActionCategory.PURCHASE_OR_CHECKOUT
    }

    // 3. DELETE_OR_REMOVE
    if (DELETE_TEXT_REGEX.containsMatchIn(directSignals)) {
      reasons.add("Target semantics indicate deletion, removal, or revocation")
      return ConsequentialActionCategory.DELETE_OR_REMOVE
    }
    if (REMOVE_WORD_REGEX.containsMatchIn(targetText) && !Regex("""\bremove\s+(filter|tag|search|sort)\b""", RegexOption.IGNORE_CASE).containsMatchIn(targetText)) {
      reasons.add("Target triggers a removal operation")
      return ConsequentialActionCategory.DELETE_OR_REMOVE
    }
    if (urlSignals.isNotBlank() && DELETE_URL_REGEX.containsMatchIn(urlSignals)) {
      reasons.add("Destination URL targets a delete or revocation endpoint")
      return ConsequentialActionCategory.DELETE_OR_REMOVE
    }
    if (
      (isSubmitControl || action.actionType == RecordedActionType.FORM_SUBMIT || AMBIGUOUS_COMMIT_VERB_REGEX.containsMatchIn(targetText)) &&
      (DELETE_TEXT_REGEX.containsMatchIn(containerContext) || formMethod == "DELETE")
    ) {
      reasons.add("Action confirms a deletion or destructive container operation")
      return ConsequentialActionCategory.DELETE_OR_REMOVE
    }

    // 4. ACCOUNT_OR_SUBSCRIPTION_CHANGE
    if (ACCOUNT_TEXT_REGEX.containsMatchIn(directSignals)) {
      reasons.add("Target semantics indicate an account, credential, permission, or subscription change")
      return ConsequentialActionCategory.ACCOUNT_OR_SUBSCRIPTION_CHANGE
    }
    if (!isOrdinaryNavLabel && urlSignals.isNotBlank() && ACCOUNT_URL_REGEX.containsMatchIn(urlSignals)) {
      reasons.add("Destination URL targets an account, security, or subscription modification endpoint")
      return ConsequentialActionCategory.ACCOUNT_OR_SUBSCRIPTION_CHANGE
    }
    if (
      (isSubmitControl || action.actionType == RecordedActionType.FORM_SUBMIT || AMBIGUOUS_COMMIT_VERB_REGEX.containsMatchIn(targetText)) &&
      ACCOUNT_TEXT_REGEX.containsMatchIn(containerContext)
    ) {
      reasons.add("Action commits inside an account or subscription management container")
      return ConsequentialActionCategory.ACCOUNT_OR_SUBSCRIPTION_CHANGE
    }

    // 5. PUBLISH_OR_POST
    if (PUBLISH_POST_TEXT_REGEX.containsMatchIn(directSignals)) {
      reasons.add("Target semantics indicate publishing, posting, or public broadcast")
      return ConsequentialActionCategory.PUBLISH_OR_POST
    }
    if (
      !isOrdinaryNavLabel &&
      urlSignals.isNotBlank() &&
      PUBLISH_URL_REGEX.containsMatchIn(urlSignals) &&
      (isSubmitControl || action.actionType == RecordedActionType.FORM_SUBMIT || !isLink)
    ) {
      reasons.add("Destination URL targets a publish or post creation endpoint")
      return ConsequentialActionCategory.PUBLISH_OR_POST
    }
    if (
      (isSubmitControl || action.actionType == RecordedActionType.FORM_SUBMIT || AMBIGUOUS_COMMIT_VERB_REGEX.containsMatchIn(targetText)) &&
      PUBLISH_POST_TEXT_REGEX.containsMatchIn(containerContext)
    ) {
      reasons.add("Action commits inside a publish or post authoring container")
      return ConsequentialActionCategory.PUBLISH_OR_POST
    }

    // 6. SEND_OR_SUBMIT_MESSAGE
    if (SEND_MESSAGE_TEXT_REGEX.containsMatchIn(directSignals)) {
      reasons.add("Target semantics indicate sending a message, email, or external submission")
      return ConsequentialActionCategory.SEND_OR_SUBMIT_MESSAGE
    }
    if (!isOrdinaryNavLabel && urlSignals.isNotBlank() && SEND_URL_REGEX.containsMatchIn(urlSignals)) {
      reasons.add("Destination URL initiates message transmission or submission")
      return ConsequentialActionCategory.SEND_OR_SUBMIT_MESSAGE
    }
    if (
      (isSubmitControl || action.actionType == RecordedActionType.FORM_SUBMIT || AMBIGUOUS_COMMIT_VERB_REGEX.containsMatchIn(targetText)) &&
      SEND_MESSAGE_TEXT_REGEX.containsMatchIn(containerContext)
    ) {
      reasons.add("Action commits inside a message composition or submission container")
      return ConsequentialActionCategory.SEND_OR_SUBMIT_MESSAGE
    }

    return null
  }

  private fun hasMutatingDataAttribute(
    semantic: TargetSemanticMetadata?,
    action: RecordedActionRecord,
  ): Boolean {
    val combined = buildMap {
      putAll(action.target.stableAttributes)
      semantic?.dataAttributes?.let { putAll(it) }
    }
    return combined.entries.any { (k, v) ->
      val key = k.lowercase()
      val value = v.lowercase()
      (key == "data-method" && value in setOf("post", "put", "patch", "delete")) ||
        (key == "data-confirm" && value.isNotBlank()) ||
        (key == "data-destructive" && value == "true") ||
        (key == "data-action" && Regex("""(delete|remove|pay|buy|purchase|checkout|send|publish|post|submit|confirm|approve|authorize|revoke|cancel|deactivate|transfer)""").containsMatchIn(value)) ||
        (key == "data-consequential" && value == "true")
    }
  }

  private fun isConsequentialDestinationUrl(url: String): Boolean =
    PAYMENT_URL_REGEX.containsMatchIn(url) ||
      PURCHASE_URL_REGEX.containsMatchIn(url) ||
      DELETE_URL_REGEX.containsMatchIn(url) ||
      ACCOUNT_URL_REGEX.containsMatchIn(url) ||
      SEND_URL_REGEX.containsMatchIn(url) ||
      PUBLISH_URL_REGEX.containsMatchIn(url) ||
      MUTATING_URL_HINT_REGEX.containsMatchIn(url)

  private fun appendFormAndDestinationReasons(
    action: RecordedActionRecord,
    formMethod: String?,
    destinationUrl: String?,
    hasSensitiveFormFields: Boolean,
    containerContext: String,
    reasons: MutableList<String>,
  ) {
    if (action.actionType == RecordedActionType.FORM_SUBMIT && !formMethod.isNullOrBlank()) {
      reasons.add("HTTP form method: $formMethod")
    }
    if (!destinationUrl.isNullOrBlank()) {
      reasons.add("Destination: ${RecorderSensitiveDataGuard.sanitizeUrl(destinationUrl)}")
    }
    if (hasSensitiveFormFields) {
      reasons.add("Associated form contains sensitive or credential fields")
    }
    if (containerContext.isNotBlank() && HIGH_RISK_CONTAINER_REGEX.containsMatchIn(containerContext)) {
      reasons.add("Context: ${containerContext.take(90)}")
    }
  }

  private fun buildConsequentialAssessment(
    action: RecordedActionRecord,
    category: ConsequentialActionCategory,
    displayLabel: String,
    destinationUrl: String?,
    reasons: List<String>,
  ): ConsequentialAssessment {
    val sanitizedDest = destinationUrl?.takeIf { it.isNotBlank() }?.let(RecorderSensitiveDataGuard::sanitizeUrl)
    val title = when (category) {
      ConsequentialActionCategory.PURCHASE_OR_CHECKOUT -> "Confirm Purchase / Checkout"
      ConsequentialActionCategory.PAYMENT_OR_TRANSFER -> "Confirm Payment / Transfer"
      ConsequentialActionCategory.SEND_OR_SUBMIT_MESSAGE -> "Confirm Sending / Submission"
      ConsequentialActionCategory.PUBLISH_OR_POST -> "Confirm Publish / Post"
      ConsequentialActionCategory.DELETE_OR_REMOVE -> "Confirm Delete / Removal"
      ConsequentialActionCategory.ACCOUNT_OR_SUBSCRIPTION_CHANGE -> "Confirm Account / Subscription Change"
      ConsequentialActionCategory.UNKNOWN_CONSEQUENTIAL ->
        if (action.actionType == RecordedActionType.FORM_SUBMIT) "Confirm Form Submission" else "Confirm Potentially Consequential Action"
      ConsequentialActionCategory.ORDINARY_INTERACTION -> ""
    }
    val actionVerb = when (action.actionType) {
      RecordedActionType.FORM_SUBMIT -> "submit"
      RecordedActionType.KEY_PRESS -> "press Enter on"
      else -> "click"
    }
    val explanation = "Step #${action.sequenceNumber} will $actionVerb \"$displayLabel\" (${category.displayName}). Review the target and consequences before granting one-time approval."

    return ConsequentialAssessment(
      requiresConfirmation = category.requiresConfirmation(),
      category = category,
      title = title,
      explanation = explanation,
      riskReasons = reasons,
      formTargetHost = sanitizedDest,
      destinationUrl = sanitizedDest,
    )
  }
}
