package app.overbay.swiftfox

import android.content.ComponentCallbacks2
import app.overbay.swiftfox.engine.TabMemoryPolicy
import app.overbay.swiftfox.engine.TabStateFiles
import app.overbay.swiftfox.engine.WarmSessionMeta
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TabMemoryPolicyAndPoolTest {

    private val gib = 1024L * 1024L * 1024L
    private val mib = 1024L * 1024L

    @Test
    fun resolveMaxWarmSessionsScalesWithDeviceRamAndLowRamFlag() {
        assertEquals(5, TabMemoryPolicy.resolveMaxWarmSessions(totalRamBytes = 4L * gib, isLowRamDevice = false))
        assertEquals(5, TabMemoryPolicy.resolveMaxWarmSessions(totalRamBytes = 12L * gib, isLowRamDevice = true))
        assertEquals(7, TabMemoryPolicy.resolveMaxWarmSessions(totalRamBytes = 6L * gib, isLowRamDevice = false))
        assertEquals(9, TabMemoryPolicy.resolveMaxWarmSessions(totalRamBytes = 8L * gib, isLowRamDevice = false))
        assertEquals(12, TabMemoryPolicy.resolveMaxWarmSessions(totalRamBytes = 12L * gib, isLowRamDevice = false))
        assertEquals(14, TabMemoryPolicy.resolveMaxWarmSessions(totalRamBytes = 16L * gib, isLowRamDevice = false))
    }

    @Test
    @Suppress("DEPRECATION")
    fun resolveTrimActionProtectsBackgroundTabsUnderHealthyRamAndTrimsUnderPressure() {
        val uiHidden = TabMemoryPolicy.resolveTrimAction(
            level = ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
            totalRamBytes = 8L * gib,
            availRamBytes = 2L * gib,
            isLowMemory = false,
            maxWarmSessions = 9
        )
        assertFalse(uiHidden.trimCaches)
        assertNull(uiHidden.targetWarmSessions)

        // Routine TRIM_MEMORY_BACKGROUND on healthy device must keep warm WebViews alive
        val bgHealthy = TabMemoryPolicy.resolveTrimAction(
            level = ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            totalRamBytes = 8L * gib,
            availRamBytes = 2L * gib,
            isLowMemory = false,
            maxWarmSessions = 9
        )
        assertTrue(bgHealthy.trimCaches)
        assertFalse(bgHealthy.evictAllCaches)
        assertNull(bgHealthy.targetWarmSessions)

        // TRIM_MEMORY_BACKGROUND on tight RAM trims half the warm pool
        val bgTight = TabMemoryPolicy.resolveTrimAction(
            level = ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            totalRamBytes = 8L * gib,
            availRamBytes = 256L * mib,
            isLowMemory = false,
            maxWarmSessions = 9
        )
        assertTrue(bgTight.trimCaches)
        assertEquals(4, bgTight.targetWarmSessions)

        // RUNNING_LOW trims moderately without wiping everything
        val runningLow = TabMemoryPolicy.resolveTrimAction(
            level = ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            totalRamBytes = 12L * gib,
            availRamBytes = 1L * gib,
            isLowMemory = false,
            maxWarmSessions = 12
        )
        assertTrue(runningLow.trimCaches)
        assertFalse(runningLow.evictAllCaches)
        assertEquals(4, runningLow.targetWarmSessions)

        // RUNNING_CRITICAL / COMPLETE hibernates down to 1 active tab and clears caches
        val critical = TabMemoryPolicy.resolveTrimAction(
            level = ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            totalRamBytes = 8L * gib,
            availRamBytes = 100L * mib,
            isLowMemory = true,
            maxWarmSessions = 9
        )
        assertTrue(critical.trimCaches)
        assertTrue(critical.evictAllCaches)
        assertEquals(1, critical.targetWarmSessions)
    }

    @Test
    fun selectEvictionVictimHonorsMruMediaAndPinnedProtection() {
        val now = 1_000_000L
        val candidates = listOf(
            WarmSessionMeta("active", lastActivatedAt = now - 10_000_000L, isPlayingMedia = false, isPinnedOrEssential = false),
            WarmSessionMeta("media", lastActivatedAt = now - 9_000_000L, isPlayingMedia = true, isPinnedOrEssential = false),
            WarmSessionMeta("pinned_old", lastActivatedAt = now - 120_000L, isPlayingMedia = false, isPinnedOrEssential = true),
            WarmSessionMeta("regular_newer", lastActivatedAt = now - 30_000L, isPlayingMedia = false, isPinnedOrEssential = false)
        )
        // pinned_old effective recency = now - 120s + 300s = now + 180s > regular_newer (now - 30s)
        assertEquals("regular_newer", TabMemoryPolicy.selectEvictionVictim(candidates, activeTabId = "active"))

        // If pinned tab is much older (> 5 min older than regular), pinned becomes eligible
        val olderPinned = listOf(
            WarmSessionMeta("active", lastActivatedAt = now, isPlayingMedia = false, isPinnedOrEssential = false),
            WarmSessionMeta("pinned_ancient", lastActivatedAt = now - 900_000L, isPlayingMedia = false, isPinnedOrEssential = true),
            WarmSessionMeta("regular_recent", lastActivatedAt = now - 10_000L, isPlayingMedia = false, isPinnedOrEssential = false)
        )
        assertEquals("pinned_ancient", TabMemoryPolicy.selectEvictionVictim(olderPinned, activeTabId = "active"))

        // Media-playing tab is only evicted if no non-media non-active tab exists
        val onlyMedia = listOf(
            WarmSessionMeta("active", lastActivatedAt = now, isPlayingMedia = false, isPinnedOrEssential = false),
            WarmSessionMeta("media", lastActivatedAt = now - 5_000L, isPlayingMedia = true, isPinnedOrEssential = false)
        )
        assertEquals("media", TabMemoryPolicy.selectEvictionVictim(onlyMedia, activeTabId = "active"))
    }

    @Test
    fun tabStateFilesRoundTripsGzippedStateIsolatesPrivateAndRecoversFromCorruption() {
        val root = Files.createTempDirectory("sf_tab_state_test").toFile()
        try {
            val stateDir = File(root, "states")
            val thumbDir = File(root, "thumbs")
            val store = TabStateFiles(stateDir, thumbDir)

            val sample = ByteArray(4096) { (it % 127).toByte() }
            assertTrue(store.writeStateBytes("tab-1", sample, isPrivate = false))
            assertTrue(store.hasState("tab-1"))
            assertArrayEquals(sample, store.readStateBytes("tab-1", isPrivate = false))

            // Private tabs never write or read disk state/thumbnails
            assertFalse(store.writeStateBytes("priv-1", sample, isPrivate = true))
            assertFalse(store.hasState("priv-1"))
            assertNull(store.readStateBytes("priv-1", isPrivate = true))
            assertFalse(store.writeThumbnailBytes("priv-1", byteArrayOf(1, 2, 3), isPrivate = true))
            assertNull(store.thumbnailFile("priv-1", isPrivate = true))

            // Oversized state is rejected
            val oversized = ByteArray(TabStateFiles.MAX_UNCOMPRESSED_STATE_BYTES + 1)
            assertFalse(store.writeStateBytes("tab-big", oversized, isPrivate = false))

            // Corrupt state file is deleted and returns null cleanly
            val corruptFile = File(stateDir, "tab-corrupt.bin")
            stateDir.mkdirs()
            corruptFile.writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04))
            store.warmIndex()
            assertTrue(store.hasState("tab-corrupt"))
            assertNull(store.readStateBytes("tab-corrupt", isPrivate = false))
            assertFalse(corruptFile.exists())
            assertFalse(store.hasState("tab-corrupt"))

            // Orphan pruning keeps live normal tabs and removes dead ones
            assertTrue(store.writeStateBytes("tab-stale", sample, isPrivate = false))
            assertTrue(store.writeThumbnailBytes("tab-stale", byteArrayOf(9, 8, 7), isPrivate = false))
            assertTrue(store.writeThumbnailBytes("tab-1", byteArrayOf(4, 5, 6), isPrivate = false))
            store.pruneOrphans(setOf("tab-1"))
            assertTrue(store.hasState("tab-1"))
            assertTrue(store.thumbnailFile("tab-1", isPrivate = false) != null)
            assertFalse(store.hasState("tab-stale"))
            assertNull(store.thumbnailFile("tab-stale", isPrivate = false))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun tabStateFilesWarmIndexPreservesWritesAndHonorsDeletesBeforeWarm() {
        val root = Files.createTempDirectory("sf_tab_state_warm_test").toFile()
        try {
            val stateDir = File(root, "states")
            val thumbDir = File(root, "thumbs")
            val preExisting = TabStateFiles(stateDir, thumbDir)
            val sample = ByteArray(1024) { (it % 61).toByte() }
            assertTrue(preExisting.writeStateBytes("tab-disk-keep", sample, isPrivate = false))
            assertTrue(preExisting.writeStateBytes("tab-disk-del", sample, isPrivate = false))

            // Simulate a fresh cold-start store before warmIndex() runs
            val fresh = TabStateFiles(stateDir, thumbDir)
            assertTrue(fresh.writeStateBytes("tab-new-before-warm", sample, isPrivate = false))
            fresh.deleteState("tab-disk-del")

            fresh.warmIndex()
            assertTrue(fresh.hasState("tab-disk-keep"))
            assertTrue(fresh.hasState("tab-new-before-warm"))
            assertFalse(fresh.hasState("tab-disk-del"))
            assertArrayEquals(sample, fresh.readStateBytes("tab-new-before-warm", isPrivate = false))
            assertNull(fresh.readStateBytes("tab-disk-del", isPrivate = false))
        } finally {
            root.deleteRecursively()
        }
    }
}
