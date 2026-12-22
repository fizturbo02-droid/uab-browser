package com.uab.recorder

import com.uab.core.AppResult
import com.uab.inspector.DomInspector
import com.uab.inspector.SelectorType

/**
 * Validates whether a recorded target element can be re-identified on the current webpage DOM
 * using its stored primary and alternative selectors (including Shadow DOM and same-origin frames).
 *
 * Strictly read-only: NEVER clicks, types, submits, or executes actions against the page.
 */
class ElementReidentifier(
  private val domInspector: DomInspector,
) {
  suspend fun validateTarget(target: RecordedTargetMetadata): AppResult<ElementReidentificationResult> {
    val candidates = target.allCandidateSelectors().filter {
      it.type != SelectorType.SEMANTIC && it.type != SelectorType.ACCESSIBLE_NAME
    }
    if (candidates.isEmpty()) {
      return AppResult.Success(
        ElementReidentificationResult(
          outcome = ElementReidentificationOutcome.SELECTOR_INVALID,
          matchCount = 0,
          checkedSelectorCount = 0,
          message = "No executable CSS/ID/XPath/Shadow selectors are stored for this action.",
        )
      )
    }

    val probeResult = domInspector.probeSelectors(
      selectors = candidates,
      frameId = target.frameId,
      framePath = target.framePath,
    )
    if (probeResult is AppResult.Failure) {
      return probeResult
    }
    val probes = (probeResult as AppResult.Success).value
    if (probes.isEmpty()) {
      return AppResult.Success(
        ElementReidentificationResult(
          outcome = ElementReidentificationOutcome.ELEMENT_NOT_FOUND,
          matchCount = 0,
          checkedSelectorCount = candidates.size,
          message = "Selector probe returned no matches on the active page.",
        )
      )
    }

    // 1. Check if the recorded frame is unavailable for all candidates.
    if (probes.all { !it.frameAvailable }) {
      return AppResult.Success(
        ElementReidentificationResult(
          outcome = ElementReidentificationOutcome.FRAME_UNAVAILABLE,
          matchCount = 0,
          checkedSelectorCount = probes.size,
          message = probes.firstNotNullOfOrNull { it.error }
            ?: "Recorded iframe (${target.frameId}) is unavailable or cross-origin on the current page.",
        )
      )
    }

    // 2. Check primary selector first (index 0 when primarySelector is present).
    val primaryProbe = probes.firstOrNull { probe ->
      target.primarySelector != null &&
        probe.selector.value == target.primarySelector.value &&
        probe.selector.type.name == target.primarySelector.type
    } ?: probes.first()

    if (primaryProbe.frameAvailable && primaryProbe.isSyntaxValid && primaryProbe.matchCount == 1) {
      return AppResult.Success(
        ElementReidentificationResult(
          outcome = ElementReidentificationOutcome.EXACT_MATCH,
          matchedSelector = primaryProbe.selector,
          matchCount = 1,
          checkedSelectorCount = probes.size,
          message = "Primary selector (${primaryProbe.selector.type.name}) matched 1 element on the current DOM.",
        )
      )
    }

    // 3. Check alternative selectors for an exact unique match.
    val uniqueAlternative = probes.firstOrNull { probe ->
      probe != primaryProbe && probe.frameAvailable && probe.isSyntaxValid && probe.matchCount == 1
    }
    if (uniqueAlternative != null) {
      return AppResult.Success(
        ElementReidentificationResult(
          outcome = ElementReidentificationOutcome.ALTERNATIVE_MATCH,
          matchedSelector = uniqueAlternative.selector,
          matchCount = 1,
          checkedSelectorCount = probes.size,
          message = "Primary selector did not match uniquely; alternative selector (${uniqueAlternative.selector.type.name}) matched 1 element.",
        )
      )
    }

    // 4. Check if any valid selector matched multiple elements (ambiguous).
    val multiMatch = probes
      .filter { it.frameAvailable && it.isSyntaxValid && it.matchCount > 1 }
      .minByOrNull { it.matchCount }
    if (multiMatch != null) {
      return AppResult.Success(
        ElementReidentificationResult(
          outcome = ElementReidentificationOutcome.MULTIPLE_MATCHES,
          matchedSelector = multiMatch.selector,
          matchCount = multiMatch.matchCount,
          checkedSelectorCount = probes.size,
          message = "Selector \"${multiMatch.selector.value}\" matched ${multiMatch.matchCount} elements (ambiguous).",
        )
      )
    }

    // 5. Check if selectors failed due to invalid syntax.
    if (probes.all { !it.isSyntaxValid } || (!primaryProbe.isSyntaxValid && probes.none { it.matchCount > 0 })) {
      return AppResult.Success(
        ElementReidentificationResult(
          outcome = ElementReidentificationOutcome.SELECTOR_INVALID,
          matchCount = 0,
          checkedSelectorCount = probes.size,
          message = probes.firstNotNullOfOrNull { it.error } ?: "Recorded selector syntax is invalid.",
        )
      )
    }

    // 6. Otherwise valid selectors simply found 0 matching nodes.
    return AppResult.Success(
      ElementReidentificationResult(
        outcome = ElementReidentificationOutcome.ELEMENT_NOT_FOUND,
        matchCount = 0,
        checkedSelectorCount = probes.size,
        message = "Element was not found on the current page across ${probes.size} checked selector(s).",
      )
    )
  }
}
