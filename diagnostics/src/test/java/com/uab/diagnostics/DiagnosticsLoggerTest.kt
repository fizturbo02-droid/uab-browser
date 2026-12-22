package com.uab.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsLoggerTest {

  @Test
  fun `redacts sensitive tokens in url and error details`() {
    val logger = InMemoryDiagnosticsLogger()
    logger.recordBrowserEvent(
      severity = DiagnosticSeverity.ERROR,
      action = "WEBVIEW_LOAD_ERROR",
      url = "https://example.com/callback?access_token=superSecret123&page=2",
      status = "ERROR_-2",
      details = "Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig password=myPassword123",
    )

    val recorded = logger.events.value
    assertEquals(1, recorded.size)
    val event = recorded.first()
    assertFalse(event.currentUrl.contains("superSecret123"))
    assertTrue(event.currentUrl.contains("access_token=[REDACTED]"))
    assertTrue(event.currentUrl.contains("page=2"))
    assertFalse(event.errorDetails.orEmpty().contains("myPassword123"))
    assertFalse(event.errorDetails.orEmpty().contains("eyJhbGciOiJIUzI1NiJ9"))
    assertTrue(event.errorDetails.orEmpty().contains("[REDACTED]"))
  }

  @Test
  fun `stores newest events first and respects maxEvents bound`() {
    val logger = InMemoryDiagnosticsLogger(maxEvents = 3)
    for (i in 1..5) {
      logger.recordBrowserEvent(
        severity = DiagnosticSeverity.INFO,
        action = "EVENT_$i",
      )
    }

    val recorded = logger.events.value
    assertEquals(3, recorded.size)
    assertEquals("EVENT_5", recorded[0].actionName)
    assertEquals("EVENT_4", recorded[1].actionName)
    assertEquals("EVENT_3", recorded[2].actionName)
  }

  @Test
  fun `clearNow removes all logged events`() {
    val logger = InMemoryDiagnosticsLogger()
    logger.recordBrowserEvent(DiagnosticSeverity.WARNING, "HTTPS_ONLY_UPGRADE", url = "http://example.com")
    assertEquals(1, logger.events.value.size)

    logger.clearNow()
    assertTrue(logger.events.value.isEmpty())
  }
}
