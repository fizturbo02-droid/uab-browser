package com.uab.inspector

enum class SelectorType {
  CSS,
  XPATH,
  ID,
  ATTRIBUTE,
  NAME,
  CLASS_LIST,
  CSS_STRUCTURAL,
  SEMANTIC,
  ACCESSIBLE_NAME,
  SHADOW_PIERCING,
}

enum class CoordinateSpace {
  /**
   * Coordinates returned by DOM Element.getBoundingClientRect(), expressed in CSS pixels
   * relative to the top-level WebView viewport (already accounting for current page scroll
   * and same-origin iframe offsets). NOT raw Android physical screen pixels.
   */
  CSS_VIEWPORT,
}

data class ScreenBounds(
  val leftPx: Float,
  val topPx: Float,
  val widthPx: Float,
  val heightPx: Float,
  val rightPx: Float = leftPx + widthPx,
  val bottomPx: Float = topPx + heightPx,
)

data class ElementBounds(
  val left: Float,
  val top: Float,
  val width: Float,
  val height: Float,
  val x: Float = left,
  val y: Float = top,
  val right: Float = left + width,
  val bottom: Float = top + height,
  val coordinateSpace: CoordinateSpace = CoordinateSpace.CSS_VIEWPORT,
) {
  /**
   * Translates CSS viewport coordinates into Android screen pixel coordinates using
   * window.devicePixelRatio (or WebView scale) and the WebView's screen origin.
   */
  fun toAndroidScreenCoordinates(
    scaleFactor: Float,
    webViewOriginXPx: Float = 0f,
    webViewOriginYPx: Float = 0f,
  ): ScreenBounds {
    val safeScale = if (scaleFactor > 0f) scaleFactor else 1f
    val screenLeft = webViewOriginXPx + (x * safeScale)
    val screenTop = webViewOriginYPx + (y * safeScale)
    val screenWidth = width * safeScale
    val screenHeight = height * safeScale
    return ScreenBounds(
      leftPx = screenLeft,
      topPx = screenTop,
      widthPx = screenWidth,
      heightPx = screenHeight,
      rightPx = screenLeft + screenWidth,
      bottomPx = screenTop + screenHeight,
    )
  }
}

data class ElementSelector(
  val type: SelectorType,
  val value: String,
  val confidence: Float = 1.0f,
  val isVerifiedUnique: Boolean = false,
  val matchCount: Int = -1,
  val shadowPath: List<String> = emptyList(),
  val frameId: String? = null,
)

enum class ElementCategory(
  val displayName: String,
  val isInteractiveCategory: Boolean,
) {
  BUTTON("Button", true),
  LINK("Link", true),
  TEXT_INPUT("Text Input", true),
  PASSWORD_INPUT("Password Input", true),
  EMAIL_INPUT("Email Input", true),
  NUMBER_INPUT("Number Input", true),
  SEARCH_INPUT("Search Input", true),
  CHECKBOX("Checkbox", true),
  RADIO_BUTTON("Radio Button", true),
  SELECT_DROPDOWN("Select Dropdown", true),
  TEXTAREA("Textarea", true),
  FORM("Form", false),
  IMAGE("Image", false),
  VIDEO("Video", false),
  TABLE("Table", false),
  LIST_ITEM("List Item", false),
  HEADING("Heading", false),
  NAVIGATION("Navigation", false),
  CONTENT_CONTAINER("Container", false),
  GENERIC_CLICKABLE("Clickable Element", true),
  ARIA_INTERACTIVE("ARIA Interactive", true),
  OTHER("Element", false),
}

data class ShadowHostStep(
  val hostSelector: String,
  val hostTagName: String,
  val hostElementId: String? = null,
  val shadowMode: String = "open",
)

data class ShadowDomPath(
  val depth: Int,
  val steps: List<ShadowHostStep>,
  val closedRootsNote: String = "Closed Shadow DOM roots are inaccessible to page JavaScript by web standard.",
)

data class DomFrameInfo(
  val frameId: String,
  val parentFrameId: String? = null,
  val frameUrl: String,
  val title: String = "",
  val bounds: ElementBounds? = null,
  val isSameOrigin: Boolean = true,
  val isAccessible: Boolean = true,
  val warning: String? = null,
  val elementCount: Int = 0,
)

data class DomPageState(
  val profileId: String,
  val tabId: String,
  val url: String,
  val title: String,
  val readyState: String,
  val documentWidth: Float,
  val documentHeight: Float,
  val viewportWidth: Float,
  val viewportHeight: Float,
  val scrollX: Float,
  val scrollY: Float,
  val devicePixelRatio: Float = 1f,
  val inspectionSessionId: String = "",
  val inspectedAtMillis: Long = System.currentTimeMillis(),
  val contentFingerprint: String = "",
)

data class InspectedElement(
  /**
   * Session-scoped inspection identifier valid only for the active DOM snapshot before reload/navigation.
   * Do not treat as a permanent cross-reload identity.
   */
  val nodeId: String,
  val tagName: String,
  val textContent: String,
  val elementId: String? = null,
  val className: String? = null,
  val nameAttribute: String? = null,
  val placeholder: String? = null,
  val ariaRole: String? = null,
  val accessibleName: String? = null,
  val currentValue: String? = null,
  val attributes: Map<String, String> = emptyMap(),
  val isVisible: Boolean = true,
  val isEnabled: Boolean = true,
  val isSensitiveField: Boolean = false,
  val cssSelector: String = "",
  val xPath: String = "",
  val bounds: ElementBounds? = null,
  val children: List<InspectedElement> = emptyList(),
  val sessionId: String = "",
  val elementType: String = "",
  val category: ElementCategory = ElementCategory.OTHER,
  val isInteractive: Boolean = false,
  val innerText: String = textContent,
  val ariaLabel: String? = null,
  val titleAttribute: String? = null,
  val classNames: List<String> = emptyList(),
  val href: String? = null,
  val src: String? = null,
  val altText: String? = null,
  val isDisabled: Boolean = !isEnabled,
  val isReadOnly: Boolean = false,
  val isChecked: Boolean? = null,
  val isSelected: Boolean? = null,
  val isRequired: Boolean = false,
  val isValueRedacted: Boolean = isSensitiveField,
  val selectors: List<ElementSelector> = emptyList(),
  val frameId: String = "main",
  val framePath: List<String> = listOf("main"),
  val shadowDomPath: ShadowDomPath? = null,
  val isInShadowDom: Boolean = shadowDomPath != null,
) {
  fun preferredDisplayName(): String =
    accessibleName?.takeIf { it.isNotBlank() }
      ?: ariaLabel?.takeIf { it.isNotBlank() }
      ?: textContent.takeIf { it.isNotBlank() }
      ?: placeholder?.takeIf { it.isNotBlank() }
      ?: elementId?.let { "#$it" }
      ?: nameAttribute?.takeIf { it.isNotBlank() }
      ?: altText?.takeIf { it.isNotBlank() }
      ?: "<$tagName>"
}

enum class InspectionMode {
  FULL_PAGE,
  INTERACTIVE_ONLY,
  SINGLE_ELEMENT,
}

data class InspectionLimits(
  val maxElements: Int = 500,
  val maxTextLength: Int = 180,
  val maxValueLength: Int = 120,
  val maxAttributeLength: Int = 120,
  val maxIframeDepth: Int = 3,
  val maxShadowDepth: Int = 4,
  val timeoutMillis: Long = 8_000L,
)

enum class RelativeNodeDirection {
  PARENT,
  CHILD,
}

data class HierarchyNodeSummary(
  val nodeId: String,
  val tagName: String,
  val elementId: String? = null,
  val displayName: String,
  val childIndex: Int = 0,
)

data class ElementSelectionResolution(
  val element: InspectedElement,
  val parent: HierarchyNodeSummary? = null,
  val children: List<HierarchyNodeSummary> = emptyList(),
  val pageUrl: String = "",
  val pageTitle: String = "",
  val tappedCssX: Float? = null,
  val tappedCssY: Float? = null,
)

data class SelectorProbeEntry(
  val selector: ElementSelector,
  val matchCount: Int,
  val isSyntaxValid: Boolean,
  val frameAvailable: Boolean,
  val error: String? = null,
)

sealed interface SingleElementQuery {
  data class ByNodeId(val nodeId: String) : SingleElementQuery
  data class ByCss(
    val selector: String,
    val shadowPath: List<String> = emptyList(),
    val frameId: String? = null,
  ) : SingleElementQuery
  data class ByXPath(
    val xPath: String,
    val frameId: String? = null,
  ) : SingleElementQuery
  data class ByViewportPoint(
    val normalizedX: Float,
    val normalizedY: Float,
  ) : SingleElementQuery
  data class ByRelativeNode(
    val nodeId: String,
    val direction: RelativeNodeDirection,
    val childIndex: Int = 0,
  ) : SingleElementQuery
}

data class DomInspectionFilter(
  val query: String = "",
  val includeHidden: Boolean = false,
  val includeIframes: Boolean = true,
  val includeShadowDom: Boolean = true,
  val categoryFilter: ElementCategory? = null,
)

data class FormDirtyState(
  val profileId: String = "",
  val tabId: String = "",
  val url: String = "",
  val isDirty: Boolean = false,
  val dirtyControlCount: Int = 0,
  val activeFormsCount: Int = 0,
  val updatedAtMillis: Long = System.currentTimeMillis(),
)

data class InspectionSessionKey(
  val profileId: String,
  val tabId: String,
)
