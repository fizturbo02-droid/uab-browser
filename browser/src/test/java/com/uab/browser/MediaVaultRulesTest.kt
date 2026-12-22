package com.uab.browser

import com.uab.recorder.VaultUploadSelectionMode
import com.uab.storage.entities.MediaVaultEntity
import com.uab.storage.entities.MediaVaultItemEntity
import com.uab.storage.entities.VaultSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaVaultRulesTest {

  private fun vault(
    id: String,
    profileId: String? = null,
    domain: String = "",
    isDefault: Boolean = false,
  ) = MediaVaultEntity(
    id = id,
    name = id,
    profileId = profileId,
    sourceType = VaultSourceType.APP_VAULT,
    treeUri = null,
    defaultDomainPattern = domain,
    isDefault = isDefault,
    createdAtMillis = 1L,
    updatedAtMillis = 1L,
  )

  private fun item(
    id: String,
    name: String,
    mime: String,
    addedAt: Long,
  ) = MediaVaultItemEntity(
    id = id,
    vaultId = "v1",
    displayName = name,
    relativePath = "$id.bin",
    mimeType = mime,
    sizeBytes = 1024L,
    addedAtMillis = addedAt,
  )

  @Test
  fun matchesDomainPattern_handlesExactSubdomainWildcardAndLists() {
    assertTrue(MediaVaultRules.matchesDomainPattern("https://flow.google.com/studio", "flow.google.com"))
    assertTrue(MediaVaultRules.matchesDomainPattern("https://sub.flow.google.com", "flow.google.com"))
    assertTrue(MediaVaultRules.matchesDomainPattern("https://app.example.com", "*.example.com"))
    assertTrue(MediaVaultRules.matchesDomainPattern("https://example.com", "*.example.com"))
    assertTrue(MediaVaultRules.matchesDomainPattern("https://cdn.site.io", "other.com, site.io"))
    assertFalse(MediaVaultRules.matchesDomainPattern("https://evil-example.com", "example.com"))
    assertFalse(MediaVaultRules.matchesDomainPattern("unknown-origin", "example.com"))
    assertFalse(MediaVaultRules.matchesDomainPattern("https://example.com", ""))
  }

  @Test
  fun resolvePreferredVault_followsFiveTierPriority() {
    val profileDomain = vault("p_domain", profileId = "p1", domain = "flow.google.com")
    val sharedDomain = vault("s_domain", profileId = null, domain = "flow.google.com")
    val profileDefault = vault("p_default", profileId = "p1", isDefault = true)
    val sharedDefault = vault("s_default", profileId = null, isDefault = true)
    val profileOther = vault("p_other", profileId = "p1")
    val sharedOther = vault("s_other", profileId = null)

    // 1. Active profile vault matching origin wins over everything
    assertEquals(
      "p_domain",
      MediaVaultRules.resolvePreferredVault(
        origin = "https://flow.google.com",
        profileId = "p1",
        vaults = listOf(sharedOther, profileOther, sharedDefault, profileDefault, sharedDomain, profileDomain),
      )?.id,
    )
    // 2. Shared vault matching origin beats defaults
    assertEquals(
      "s_domain",
      MediaVaultRules.resolvePreferredVault(
        origin = "https://flow.google.com",
        profileId = "p1",
        vaults = listOf(sharedOther, profileOther, sharedDefault, profileDefault, sharedDomain),
      )?.id,
    )
    // 3. Active profile default beats shared default
    assertEquals(
      "p_default",
      MediaVaultRules.resolvePreferredVault(
        origin = "https://unrelated.test",
        profileId = "p1",
        vaults = listOf(sharedOther, profileOther, sharedDefault, profileDefault),
      )?.id,
    )
    // 4. Shared default beats first fallback
    assertEquals(
      "s_default",
      MediaVaultRules.resolvePreferredVault(
        origin = "https://unrelated.test",
        profileId = "p1",
        vaults = listOf(sharedOther, profileOther, sharedDefault),
      )?.id,
    )
    // 5. First matching profile/shared vault
    assertEquals(
      "p_other",
      MediaVaultRules.resolvePreferredVault(
        origin = "https://unrelated.test",
        profileId = "p1",
        vaults = listOf(sharedOther, profileOther),
      )?.id,
    )
    assertNull(MediaVaultRules.resolvePreferredVault("https://a.com", "p1", emptyList()))
  }

  @Test
  fun sanitizeVaultDisplayName_stripsTraversalAndControlChars() {
    val sanitized = MediaVaultRules.sanitizeVaultDisplayName("../../evil\u0000\u202E/shot:1?.png", "image/png")
    assertFalse(sanitized.contains(".."))
    assertFalse(sanitized.contains("/"))
    assertFalse(sanitized.contains(":"))
    assertTrue(sanitized.endsWith(".png"))
  }

  @Test
  fun isBlockedExecutableFile_blocksDynamicCodeAndAllowsMedia() {
    assertTrue(MediaVaultRules.isBlockedExecutableFile("app.apk", "application/octet-stream"))
    assertTrue(MediaVaultRules.isBlockedExecutableFile("bundle.aab", "application/octet-stream"))
    assertTrue(MediaVaultRules.isBlockedExecutableFile("classes.dex", "application/octet-stream"))
    assertTrue(MediaVaultRules.isBlockedExecutableFile("lib.jar", "application/octet-stream"))
    assertTrue(MediaVaultRules.isBlockedExecutableFile("native.so", "application/octet-stream"))
    assertFalse(MediaVaultRules.isBlockedExecutableFile("photo.jpg", "image/jpeg"))
    assertFalse(MediaVaultRules.isBlockedExecutableFile("doc.pdf", "application/pdf"))
  }

  @Test
  fun matchesAcceptRestrictions_pureJvmOverloadWorks() {
    assertTrue(MediaVaultRules.matchesAcceptRestrictions("hero.png", "image/png", listOf("image/*")))
    assertTrue(MediaVaultRules.matchesAcceptRestrictions("hero.PNG", "", listOf(".png")))
    assertTrue(MediaVaultRules.matchesAcceptRestrictions("report.pdf", "application/pdf", listOf("application/pdf")))
    assertTrue(MediaVaultRules.matchesAcceptRestrictions("any.bin", "application/octet-stream", listOf("*/*")))
    assertFalse(MediaVaultRules.matchesAcceptRestrictions("report.pdf", "application/pdf", listOf("image/*")))
    assertFalse(MediaVaultRules.matchesAcceptRestrictions("clip.mp4", "video/mp4", listOf(".png", ".jpg")))
  }

  @Test
  fun selectVaultItemsForAutomation_supportsAllModesAndLimits() {
    val items = listOf(
      item("i1", "product_a.jpg", "image/jpeg", 100L),
      item("i2", "banner.png", "image/png", 200L),
      item("i3", "product_b.jpg", "image/jpeg", 300L),
      item("i4", "spec.pdf", "application/pdf", 400L),
    )

    // LATEST with image/* filter
    assertEquals(
      listOf("i3"),
      MediaVaultRules.selectVaultItemsForAutomation(
        items = items,
        selectionMode = VaultUploadSelectionMode.LATEST,
        pattern = null,
        maxFiles = 1,
        rawAcceptTypes = listOf("image/*"),
      ).map { it.id },
    )

    // FIRST
    assertEquals(
      listOf("i1"),
      MediaVaultRules.selectVaultItemsForAutomation(
        items = items,
        selectionMode = VaultUploadSelectionMode.FIRST,
        pattern = null,
        maxFiles = 1,
      ).map { it.id },
    )

    // SPECIFIC_FILE
    assertEquals(
      listOf("i2"),
      MediaVaultRules.selectVaultItemsForAutomation(
        items = items,
        selectionMode = VaultUploadSelectionMode.SPECIFIC_FILE,
        pattern = "banner.png",
        maxFiles = 1,
      ).map { it.id },
    )

    // MATCH_PATTERN wildcard
    assertEquals(
      listOf("i3", "i1"),
      MediaVaultRules.selectVaultItemsForAutomation(
        items = items,
        selectionMode = VaultUploadSelectionMode.MATCH_PATTERN,
        pattern = "product_*.jpg",
        maxFiles = 5,
      ).map { it.id },
    )
  }

  @Test
  fun resolveDuplicateFilename_appendsIncrementingSuffix() {
    val unique = MediaVaultRules.resolveDuplicateFilename(
      desiredName = "shot.png",
      existingNames = listOf("shot.png", "shot (1).png"),
    )
    assertEquals("shot (2).png", unique)
  }
}
