package com.uab.storage

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.uab.storage.entities.MediaVaultEntity
import com.uab.storage.entities.MediaVaultItemEntity
import com.uab.storage.entities.VaultSourceType
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaVaultDaoCascadeTest {
  private lateinit var db: UabDatabase

  @Before
  fun setUp() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    db = Room.inMemoryDatabaseBuilder(context, UabDatabase::class.java)
      .allowMainThreadQueries()
      .build()
  }

  @After
  fun tearDown() {
    db.close()
  }

  @Test
  fun upsertTouchEditAndSetDefault_neverWipeExistingVaultItems() = runTest {
    val dao = db.mediaVaultDao()
    val vault1 = MediaVaultEntity(
      id = "v1",
      name = "Product Shots",
      profileId = "p1",
      sourceType = VaultSourceType.APP_VAULT,
      defaultDomainPattern = "example.com",
      isDefault = false,
      createdAtMillis = 100L,
      updatedAtMillis = 100L,
    )
    val vault2 = MediaVaultEntity(
      id = "v2",
      name = "Docs",
      profileId = "p1",
      sourceType = VaultSourceType.APP_VAULT,
      defaultDomainPattern = "",
      isDefault = true,
      createdAtMillis = 100L,
      updatedAtMillis = 100L,
    )
    dao.upsertVault(vault1)
    dao.upsertVault(vault2)

    val itemA = MediaVaultItemEntity(
      id = "i1",
      vaultId = "v1",
      displayName = "banner.png",
      relativePath = "i1.png",
      mimeType = "image/png",
      sizeBytes = 42_000L,
      addedAtMillis = 200L,
    )
    val itemB = MediaVaultItemEntity(
      id = "i2",
      vaultId = "v1",
      displayName = "hero.jpg",
      relativePath = "i2.jpg",
      mimeType = "image/jpeg",
      sizeBytes = 84_000L,
      addedAtMillis = 250L,
    )
    dao.upsertItem(itemA)
    dao.upsertItem(itemB)

    // 1. Touch vault timestamp (used after imports)
    dao.touchVaultUpdatedAt("v1", 300L)
    assertEquals(2, dao.getItemsForVault("v1").size)

    // 2. Edit vault metadata via @Upsert
    dao.upsertVault(vault1.copy(name = "Renamed Shots", updatedAtMillis = 400L))
    assertEquals(2, dao.getItemsForVault("v1").size)

    // 3. Edit vault metadata via explicit UPDATE query
    dao.updateVaultMetadata("v1", "Final Shots", "p1", "flow.google.com", 500L)
    assertEquals(2, dao.getItemsForVault("v1").size)

    // 4. Switch default vault (transaction UPDATE)
    dao.setDefaultVault(vaultId = "v1", profileId = "p1", updatedAtMillis = 600L)
    assertEquals(2, dao.getItemsForVault("v1").size)
    assertTrue(dao.getVaultById("v1")?.isDefault == true)
    assertTrue(dao.getVaultById("v2")?.isDefault == false)

    // 5. Explicit vault deletion SHOULD cascade-delete its items
    dao.deleteVaultById("v1")
    assertEquals(0, dao.getItemsForVault("v1").size)
  }
}
