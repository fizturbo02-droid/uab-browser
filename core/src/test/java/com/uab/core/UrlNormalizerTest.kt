package com.uab.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlNormalizerTest {
  @Test
  fun `normalizes bare domain to https`() {
    val result = UrlNormalizer.normalizeInput("example.com")
    assertEquals("https://example.com", result)
  }

  @Test
  fun `upgrades http to https when httpsOnly enabled`() {
    val result = UrlNormalizer.normalizeInput("http://example.com/path", httpsOnly = true)
    assertEquals("https://example.com/path", result)
  }

  @Test
  fun `preserves http when httpsOnly disabled`() {
    val result = UrlNormalizer.normalizeInput("http://example.com/path", httpsOnly = false)
    assertEquals("http://example.com/path", result)
  }

  @Test
  fun `encodes search query with selected search engine`() {
    val result = UrlNormalizer.normalizeInput(
      rawInput = "android webview",
      searchEngine = SearchEngine.DUCKDUCKGO,
    )
    assertEquals("https://duckduckgo.com/?q=android+webview", result)
  }

  @Test
  fun `redirects javascript scheme to safe search`() {
    val result = UrlNormalizer.normalizeInput("javascript:alert(1)")
    assertTrue(result.startsWith("https://duckduckgo.com/?q="))
  }

  @Test
  fun `detects secure vs insecure urls`() {
    assertTrue(UrlNormalizer.isSecureUrl("https://example.com"))
    assertTrue(UrlNormalizer.isSecureUrl(UrlNormalizer.INTERNAL_HOME_URL))
    assertFalse(UrlNormalizer.isSecureUrl("http://example.com"))
  }

  @Test
  fun `normalizes domain with port and query string`() {
    assertEquals("https://mysite.com:8080/app?tab=1", UrlNormalizer.normalizeInput("mysite.com:8080/app?tab=1"))
    assertEquals("https://example.com?q=test", UrlNormalizer.normalizeInput("example.com?q=test"))
  }

  @Test
  fun `normalizes ipv4 and localhost with port`() {
    assertEquals(
      "http://192.168.1.25:3000/dashboard",
      UrlNormalizer.normalizeInput("192.168.1.25:3000/dashboard", httpsOnly = false),
    )
    assertEquals(
      "https://192.168.1.25:3000/dashboard",
      UrlNormalizer.normalizeInput("192.168.1.25:3000/dashboard", httpsOnly = true),
    )
    assertEquals(
      "http://localhost:8080/api",
      UrlNormalizer.normalizeInput("localhost:8080/api", httpsOnly = false),
    )
  }

  @Test
  fun `treats invalid ipv4 octets as search query`() {
    val result = UrlNormalizer.normalizeInput("999.999.999.999")
    assertTrue(result.startsWith("https://duckduckgo.com/?q="))
  }

  @Test
  fun `downgrades https url to http when user allows http retry`() {
    assertEquals("http://192.168.1.10:8080/test", UrlNormalizer.downgradeToHttp("https://192.168.1.10:8080/test"))
  }
}
