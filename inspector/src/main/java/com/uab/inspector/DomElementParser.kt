package com.uab.inspector

import com.uab.core.AppResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * Parses and sanitizes structured JSON returned by WebView evaluateJavascript calls.
 * Enforces field truncation limits, redacts residual sensitive values, and verifies selector metadata.
 */
object DomElementParser {
  private val json = Json {
    ignoreUnknownKeys = true
    isLenient = true
  }

  private val sensitiveNamePattern = Regex(
    """(password|passwd|pwd|secret|token|pin|cvv|cvc|ssn|apikey|api_key|auth)""",
    RegexOption.IGNORE_CASE,
  )

  fun decodeEvalResult(rawResult: String?): String? {
    if (rawResult.isNullOrBlank() || rawResult == "null") return null
    val trimmed = rawResult.trim()
    return if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
      runCatching {
        val parsed = json.parseToJsonElement(trimmed)
        (parsed as? JsonPrimitive)?.contentOrNull
      }.getOrNull()
    } else {
      trimmed
    }
  }

  fun parseInspectionResult(
    rawEvalOutput: String?,
    expectedRequestId: String,
    profileId: String,
    tabId: String,
    limits: InspectionLimits = InspectionLimits(),
  ): AppResult<DomInspectionResult> {
    val unwrapped = decodeEvalResult(rawEvalOutput)
      ?: return AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.MalformedPayload("Empty JavaScript response."))
      )

    val rootObj = runCatching { json.parseToJsonElement(unwrapped).jsonObject }.getOrElse { err ->
      return AppResult.Failure(
        InspectionErrorHandler.toUabError(
          InspectionFailureReason.MalformedPayload(err.message ?: "Invalid JSON")
        )
      )
    }

    val scriptError = rootObj.stringOrNull("error")
    if (!scriptError.isNullOrBlank()) {
      return AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.ScriptError(scriptError))
      )
    }

    val responseRequestId = rootObj.stringOrNull("requestId").orEmpty()
    if (responseRequestId.isNotBlank() && responseRequestId != expectedRequestId) {
      return AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.StaleNavigation)
      )
    }

    val sessionId = rootObj.stringOrNull("sessionId").orEmpty()
    val mode = rootObj.stringOrNull("mode")
      ?.let { m -> InspectionMode.entries.firstOrNull { it.name == m } }
      ?: InspectionMode.FULL_PAGE

    val pageObj = rootObj["pageState"] as? JsonObject
      ?: return AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.MalformedPayload("Missing pageState object."))
      )

    val pageState = DomPageState(
      profileId = profileId,
      tabId = tabId,
      url = pageObj.stringOrNull("url").orEmpty(),
      title = pageObj.stringOrNull("title").orEmpty(),
      readyState = pageObj.stringOrNull("readyState") ?: "unknown",
      documentWidth = pageObj.floatOrZero("documentWidth"),
      documentHeight = pageObj.floatOrZero("documentHeight"),
      viewportWidth = pageObj.floatOrZero("viewportWidth"),
      viewportHeight = pageObj.floatOrZero("viewportHeight"),
      scrollX = pageObj.floatOrZero("scrollX"),
      scrollY = pageObj.floatOrZero("scrollY"),
      devicePixelRatio = pageObj.floatOrNull("devicePixelRatio")?.takeIf { it > 0f } ?: 1f,
      inspectionSessionId = sessionId,
      contentFingerprint = pageObj.stringOrNull("contentFingerprint").orEmpty(),
    )

    val statsObj = rootObj["stats"] as? JsonObject
    val elementsArray = (rootObj["elements"] as? JsonArray) ?: JsonArray(emptyList())
    val parsedElements = elementsArray.mapNotNull { elemJson ->
      (elemJson as? JsonObject)?.let { parseElement(it, sessionId, limits) }
    }

    val framesArray = (rootObj["frames"] as? JsonArray) ?: JsonArray(emptyList())
    val parsedFrames = framesArray.mapNotNull { frameJson ->
      (frameJson as? JsonObject)?.let(::parseFrameInfo)
    }

    val warnings = ((rootObj["warnings"] as? JsonArray) ?: JsonArray(emptyList()))
      .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
      .filter { it.isNotBlank() }

    val stats = if (statsObj != null) {
      DomInspectionStats(
        totalScannedNodes = statsObj.intOrZero("totalScannedNodes"),
        returnedElementCount = statsObj.intOrZero("returnedElementCount").let {
          if (it > 0) it else parsedElements.size
        },
        interactiveElementCount = statsObj.intOrZero("interactiveElementCount").let {
          if (it > 0 || parsedElements.isEmpty()) it else parsedElements.count { el -> el.isInteractive }
        },
        formsCount = statsObj.intOrZero("formsCount"),
        imagesCount = statsObj.intOrZero("imagesCount"),
        iframeCount = statsObj.intOrZero("iframeCount"),
        accessibleIframeCount = statsObj.intOrZero("accessibleIframeCount"),
        crossOriginIframeCount = statsObj.intOrZero("crossOriginIframeCount"),
        shadowDomHostCount = statsObj.intOrZero("shadowDomHostCount"),
        isPartial = statsObj.booleanOrFalse("isPartial"),
        partialReason = statsObj.stringOrNull("partialReason"),
      )
    } else {
      DomInspectionStats(
        totalScannedNodes = parsedElements.size,
        returnedElementCount = parsedElements.size,
        interactiveElementCount = parsedElements.count { it.isInteractive },
        formsCount = parsedElements.count { it.category == ElementCategory.FORM },
        imagesCount = parsedElements.count { it.category == ElementCategory.IMAGE },
        iframeCount = (parsedFrames.size - 1).coerceAtLeast(0),
        accessibleIframeCount = parsedFrames.count { it.frameId != "main" && it.isAccessible },
        crossOriginIframeCount = parsedFrames.count { !it.isSameOrigin },
        shadowDomHostCount = parsedElements.count { it.isInShadowDom },
        isPartial = false,
        partialReason = null,
      )
    }

    return AppResult.Success(
      DomInspectionResult(
        sessionId = sessionId,
        requestId = expectedRequestId,
        mode = mode,
        pageState = pageState,
        stats = stats,
        elements = parsedElements,
        frames = parsedFrames,
        warnings = warnings,
      )
    )
  }

  fun parseFormDirtyState(
    rawEvalOutput: String?,
    profileId: String,
    tabId: String,
    url: String,
  ): FormDirtyState? {
    val unwrapped = decodeEvalResult(rawEvalOutput) ?: return null
    val obj = runCatching { json.parseToJsonElement(unwrapped).jsonObject }.getOrNull() ?: return null
    return FormDirtyState(
      profileId = profileId,
      tabId = tabId,
      url = url,
      isDirty = obj.booleanOrFalse("dirty"),
      dirtyControlCount = obj.intOrZero("dirtyControlCount"),
      activeFormsCount = obj.intOrZero("formsCount"),
    )
  }

  fun parseHighlightOutcome(rawEvalOutput: String?): AppResult<Unit> {
    val unwrapped = decodeEvalResult(rawEvalOutput)
      ?: return AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.MalformedPayload("Empty highlight response."))
      )
    val obj = runCatching { json.parseToJsonElement(unwrapped).jsonObject }.getOrNull()
      ?: return AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.MalformedPayload("Invalid highlight JSON."))
      )
    return if (obj.booleanOrFalse("highlighted")) {
      AppResult.Success(Unit)
    } else {
      val reason = obj.stringOrNull("reason") ?: "Could not highlight target DOM element."
      AppResult.Failure(UabErrorCompat.execution(reason))
    }
  }

  fun parseHierarchyContext(
    rawEvalOutput: String?,
  ): Pair<HierarchyNodeSummary?, List<HierarchyNodeSummary>> {
    val unwrapped = decodeEvalResult(rawEvalOutput) ?: return null to emptyList()
    val obj = runCatching { json.parseToJsonElement(unwrapped).jsonObject }.getOrNull()
      ?: return null to emptyList()

    fun parseSummary(item: JsonObject?): HierarchyNodeSummary? {
      if (item == null) return null
      val nodeId = item.stringOrNull("nodeId")?.takeIf { it.isNotBlank() } ?: return null
      val tag = item.stringOrNull("tagName").orEmpty().ifBlank { "div" }
      return HierarchyNodeSummary(
        nodeId = nodeId,
        tagName = tag,
        elementId = item.stringOrNull("elementId")?.takeIf { it.isNotBlank() },
        displayName = item.stringOrNull("displayName").orEmpty().ifBlank { "<$tag>" },
        childIndex = item.intOrZero("childIndex"),
      )
    }

    val parent = parseSummary(obj["parent"] as? JsonObject)
    val children = (obj["children"] as? JsonArray)?.mapNotNull { el ->
      parseSummary(el as? JsonObject)
    }.orEmpty()
    return parent to children
  }

  fun parseSelectorProbeResults(
    rawEvalOutput: String?,
    selectors: List<ElementSelector>,
  ): AppResult<List<SelectorProbeEntry>> {
    val unwrapped = decodeEvalResult(rawEvalOutput)
      ?: return AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.MalformedPayload("Empty selector probe response."))
      )
    val obj = runCatching { json.parseToJsonElement(unwrapped).jsonObject }.getOrNull()
      ?: return AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.MalformedPayload("Invalid selector probe JSON."))
      )
    val scriptError = obj.stringOrNull("error")
    if (!scriptError.isNullOrBlank()) {
      return AppResult.Failure(
        InspectionErrorHandler.toUabError(InspectionFailureReason.ScriptError(scriptError))
      )
    }
    val arr = obj["results"] as? JsonArray ?: JsonArray(emptyList())
    val entries = arr.mapNotNull { el ->
      val item = el as? JsonObject ?: return@mapNotNull null
      val idx = item.intOrNull("index") ?: return@mapNotNull null
      val selector = selectors.getOrNull(idx) ?: return@mapNotNull null
      SelectorProbeEntry(
        selector = selector,
        matchCount = item.intOrZero("matchCount"),
        isSyntaxValid = item.booleanOrNull("isSyntaxValid") ?: true,
        frameAvailable = item.booleanOrNull("frameAvailable") ?: true,
        error = item.stringOrNull("error")?.takeIf { it.isNotBlank() },
      )
    }
    return AppResult.Success(entries)
  }

  private object UabErrorCompat {
    fun execution(msg: String) = com.uab.core.UabError.Execution(msg, retryable = true)
  }

  private fun parseElement(
    obj: JsonObject,
    defaultSessionId: String,
    limits: InspectionLimits,
  ): InspectedElement? {
    val nodeId = obj.stringOrNull("nodeId")?.takeIf { it.isNotBlank() } ?: return null
    val tagName = (obj.stringOrNull("tagName") ?: "div").lowercase()
    val elementId = obj.stringOrNull("elementId")?.takeIf { it.isNotBlank() }
    val nameAttr = obj.stringOrNull("nameAttribute")?.takeIf { it.isNotBlank() }
    val elementType = obj.stringOrNull("elementType").orEmpty().ifBlank { tagName }

    val rawAttributes = (obj["attributes"] as? JsonObject)?.entries
      ?.associate { (k, v) -> k to ((v as? JsonPrimitive)?.contentOrNull.orEmpty()) }
      .orEmpty()

    val isSensitive = obj.booleanOrFalse("isSensitiveField") ||
      (tagName == "input" && rawAttributes["type"].equals("password", ignoreCase = true)) ||
      (nameAttr != null && sensitiveNamePattern.containsMatchIn(nameAttr)) ||
      (elementId != null && sensitiveNamePattern.containsMatchIn(elementId))

    val safeAttributes = rawAttributes
      .filterKeys { key -> !(isSensitive && key.equals("value", ignoreCase = true)) && !sensitiveNamePattern.containsMatchIn(key) }
      .mapValues { (_, v) -> clip(v, limits.maxAttributeLength) }

    val rawValue = if (isSensitive) null else obj.stringOrNull("currentValue")?.let { clip(it, limits.maxValueLength) }

    val category = obj.stringOrNull("category")
      ?.let { c -> ElementCategory.entries.firstOrNull { it.name == c } }
      ?: classifyFallback(tagName, elementType, obj.stringOrNull("ariaRole"))

    val isInteractive = obj.booleanOrNull("isInteractive") ?: category.isInteractiveCategory

    val rawSelectors = (obj["selectors"] as? JsonArray)?.mapNotNull { item ->
      parseSelector(item as? JsonObject)
    }.orEmpty()
    val rankedSelectors = DomSelectorGenerator.normalizeAndRank(rawSelectors)
    val preferredCss = DomSelectorGenerator.pickPreferredCssSelector(
      selectors = rankedSelectors,
      fallbackCss = obj.stringOrNull("cssSelector").orEmpty(),
    )
    val preferredXPath = DomSelectorGenerator.pickPreferredXPath(
      selectors = rankedSelectors,
      fallbackXPath = obj.stringOrNull("xPath").orEmpty(),
    )

    val frameId = obj.stringOrNull("frameId") ?: "main"
    val framePath = (obj["framePath"] as? JsonArray)
      ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
      ?.takeIf { it.isNotEmpty() }
      ?: listOf(frameId)

    val shadowSteps = (obj["shadowSteps"] as? JsonArray)?.mapNotNull { stepEl ->
      val stepObj = stepEl as? JsonObject ?: return@mapNotNull null
      ShadowHostStep(
        hostSelector = stepObj.stringOrNull("hostSelector").orEmpty(),
        hostTagName = stepObj.stringOrNull("hostTagName") ?: "custom-element",
        hostElementId = stepObj.stringOrNull("hostElementId"),
        shadowMode = stepObj.stringOrNull("shadowMode") ?: "open",
      )
    }.orEmpty()

    val shadowDomPath = if (shadowSteps.isNotEmpty()) {
      ShadowDomPath(depth = shadowSteps.size, steps = shadowSteps)
    } else {
      null
    }

    val visibleText = clip(obj.stringOrNull("textContent").orEmpty(), limits.maxTextLength)
    val innerText = clip(obj.stringOrNull("innerText") ?: visibleText, limits.maxTextLength)
    val isDisabled = obj.booleanOrFalse("isDisabled")
    val isEnabled = obj.booleanOrNull("isEnabled") ?: !isDisabled

    return InspectedElement(
      nodeId = nodeId,
      sessionId = obj.stringOrNull("sessionId").orEmpty().ifBlank { defaultSessionId },
      tagName = tagName,
      elementType = elementType,
      category = category,
      isInteractive = isInteractive,
      textContent = visibleText,
      innerText = innerText,
      elementId = elementId,
      className = obj.stringOrNull("className"),
      classNames = (obj["classNames"] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        .orEmpty(),
      nameAttribute = nameAttr,
      placeholder = obj.stringOrNull("placeholder"),
      titleAttribute = obj.stringOrNull("titleAttribute"),
      ariaRole = obj.stringOrNull("ariaRole"),
      ariaLabel = obj.stringOrNull("ariaLabel"),
      accessibleName = obj.stringOrNull("accessibleName")?.let { clip(it, limits.maxTextLength) },
      currentValue = rawValue,
      href = obj.stringOrNull("href"),
      src = obj.stringOrNull("src"),
      altText = obj.stringOrNull("altText"),
      attributes = safeAttributes,
      isDisabled = isDisabled,
      isReadOnly = obj.booleanOrFalse("isReadOnly"),
      isChecked = obj.booleanOrNull("isChecked"),
      isSelected = obj.booleanOrNull("isSelected"),
      isRequired = obj.booleanOrFalse("isRequired"),
      isVisible = obj.booleanOrNull("isVisible") ?: true,
      isEnabled = isEnabled,
      isSensitiveField = isSensitive,
      isValueRedacted = isSensitive || obj.booleanOrFalse("isValueRedacted"),
      cssSelector = preferredCss,
      xPath = preferredXPath,
      selectors = rankedSelectors,
      bounds = parseBounds(obj["bounds"] as? JsonObject),
      frameId = frameId,
      framePath = framePath,
      shadowDomPath = shadowDomPath,
      isInShadowDom = shadowDomPath != null,
    )
  }

  private fun parseSelector(obj: JsonObject?): ElementSelector? {
    if (obj == null) return null
    val value = obj.stringOrNull("value")?.takeIf { it.isNotBlank() } ?: return null
    val type = obj.stringOrNull("type")
      ?.let { name -> SelectorType.entries.firstOrNull { it.name == name } }
      ?: SelectorType.CSS
    val shadowPath = (obj["shadowPath"] as? JsonArray)
      ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
      .orEmpty()
    val matchCount = obj.intOrNull("matchCount") ?: -1
    val verifiedUnique = obj.booleanOrFalse("isVerifiedUnique") && matchCount == 1
    return ElementSelector(
      type = type,
      value = value,
      isVerifiedUnique = verifiedUnique,
      matchCount = matchCount,
      shadowPath = shadowPath,
      frameId = obj.stringOrNull("frameId"),
    )
  }

  private fun parseFrameInfo(obj: JsonObject): DomFrameInfo? {
    val frameId = obj.stringOrNull("frameId") ?: return null
    return DomFrameInfo(
      frameId = frameId,
      parentFrameId = obj.stringOrNull("parentFrameId"),
      frameUrl = obj.stringOrNull("frameUrl").orEmpty(),
      title = obj.stringOrNull("title").orEmpty(),
      bounds = parseBounds(obj["bounds"] as? JsonObject),
      isSameOrigin = obj.booleanOrNull("isSameOrigin") ?: true,
      isAccessible = obj.booleanOrNull("isAccessible") ?: true,
      warning = obj.stringOrNull("warning"),
      elementCount = obj.intOrZero("elementCount"),
    )
  }

  private fun parseBounds(obj: JsonObject?): ElementBounds? {
    if (obj == null) return null
    val left = obj.floatOrNull("left") ?: obj.floatOrNull("x") ?: return null
    val top = obj.floatOrNull("top") ?: obj.floatOrNull("y") ?: return null
    val width = obj.floatOrNull("width") ?: 0f
    val height = obj.floatOrNull("height") ?: 0f
    return ElementBounds(
      left = left,
      top = top,
      width = width,
      height = height,
      x = obj.floatOrNull("x") ?: left,
      y = obj.floatOrNull("y") ?: top,
      right = obj.floatOrNull("right") ?: (left + width),
      bottom = obj.floatOrNull("bottom") ?: (top + height),
      coordinateSpace = CoordinateSpace.CSS_VIEWPORT,
    )
  }

  private fun classifyFallback(tagName: String, type: String, role: String?): ElementCategory =
    when {
      tagName == "button" || role == "button" -> ElementCategory.BUTTON
      tagName == "a" || role == "link" -> ElementCategory.LINK
      tagName == "input" && type == "password" -> ElementCategory.PASSWORD_INPUT
      tagName == "input" && type == "email" -> ElementCategory.EMAIL_INPUT
      tagName == "input" && type == "number" -> ElementCategory.NUMBER_INPUT
      tagName == "input" && type == "search" -> ElementCategory.SEARCH_INPUT
      tagName == "input" && type == "checkbox" -> ElementCategory.CHECKBOX
      tagName == "input" && type == "radio" -> ElementCategory.RADIO_BUTTON
      tagName == "input" -> ElementCategory.TEXT_INPUT
      tagName == "textarea" -> ElementCategory.TEXTAREA
      tagName == "select" -> ElementCategory.SELECT_DROPDOWN
      tagName == "form" -> ElementCategory.FORM
      tagName == "img" -> ElementCategory.IMAGE
      tagName == "video" -> ElementCategory.VIDEO
      tagName == "table" -> ElementCategory.TABLE
      tagName == "li" -> ElementCategory.LIST_ITEM
      tagName in setOf("h1", "h2", "h3", "h4", "h5", "h6") -> ElementCategory.HEADING
      tagName == "nav" || role == "navigation" -> ElementCategory.NAVIGATION
      else -> ElementCategory.OTHER
    }

  private fun clip(value: String, maxLen: Int): String =
    if (value.length <= maxLen) value else value.take(maxLen) + "..."

  private fun JsonObject.stringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

  private fun JsonObject.floatOrNull(key: String): Float? =
    (this[key] as? JsonPrimitive)?.floatOrNull

  private fun JsonObject.floatOrZero(key: String): Float =
    floatOrNull(key) ?: 0f

  private fun JsonObject.intOrNull(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull

  private fun JsonObject.intOrZero(key: String): Int =
    intOrNull(key) ?: 0

  private fun JsonObject.booleanOrNull(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.booleanOrNull

  private fun JsonObject.booleanOrFalse(key: String): Boolean =
    booleanOrNull(key) ?: false
}
