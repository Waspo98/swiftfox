package app.overbay.swiftfox

import android.content.ComponentCallbacks2
import app.overbay.swiftfox.engine.TabMemoryPolicy
import app.overbay.swiftfox.engine.TabStateDiskStore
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

    @Test
    fun shouldKeepRendererImportantTracksForegroundAndBackgroundMediaTransitions() {
        // Active foreground tab is always important regardless of media state
        assertTrue(
            TabMemoryPolicy.shouldKeepRendererImportant(
                isBackgrounded = false,
                allowBackgroundPlayback = false,
                isMediaPlaying = false
            )
        )
        // Background tab playing media with background playback enabled stays important
        assertTrue(
            TabMemoryPolicy.shouldKeepRendererImportant(
                isBackgrounded = true,
                allowBackgroundPlayback = true,
                isMediaPlaying = true
            )
        )
        // Background tab demotes when media stops playing
        assertFalse(
            TabMemoryPolicy.shouldKeepRendererImportant(
                isBackgrounded = true,
                allowBackgroundPlayback = true,
                isMediaPlaying = false
            )
        )
        // Background tab demotes when background playback setting is turned off
        assertFalse(
            TabMemoryPolicy.shouldKeepRendererImportant(
                isBackgrounded = true,
                allowBackgroundPlayback = false,
                isMediaPlaying = true
            )
        )
    }

    @Test
    fun tabStateFilesConcurrentWriteAndPruneNeverCorruptsLiveTabState() {
        val root = Files.createTempDirectory("sf_tab_state_race_test").toFile()
        try {
            val store = TabStateFiles(File(root, "states"), File(root, "thumbs"))
            val liveIds = setOf("tab-live-1", "tab-live-2")
            val payload = ByteArray(16 * 1024) { (it % 97).toByte() }
            val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()

            val writer = Thread {
                runCatching {
                    repeat(25) { i ->
                        val id = if (i % 2 == 0) "tab-live-1" else "tab-live-2"
                        assertTrue("write failed on iteration $i", store.writeStateBytes(id, payload, isPrivate = false))
                    }
                }.onFailure { failures += it }
            }
            val pruner = Thread {
                runCatching {
                    repeat(25) {
                        store.pruneOrphans(liveIds)
                    }
                }.onFailure { failures += it }
            }

            writer.start()
            pruner.start()
            writer.join()
            pruner.join()

            assertTrue("Concurrent write/prune failed: $failures", failures.isEmpty())
            assertArrayEquals(payload, store.readStateBytes("tab-live-1", isPrivate = false))
            assertArrayEquals(payload, store.readStateBytes("tab-live-2", isPrivate = false))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun sfwv1EncodingRoundTripsValidPayloadsAndRejectsInvalidOnes() {
        val raw = byteArrayOf(10, 20, 30, 40, 50)
        val encoded = TabStateDiskStore.encodeSfwv1(raw)
        assertTrue(encoded != null && TabStateDiskStore.hasSfwv1Header(encoded))
        assertArrayEquals(raw, TabStateDiskStore.decodeSfwv1OrNull(encoded!!))

        assertNull(TabStateDiskStore.encodeSfwv1(ByteArray(0)))
        assertNull(TabStateDiskStore.encodeSfwv1(ByteArray(TabStateFiles.MAX_UNCOMPRESSED_STATE_BYTES)))
        assertNull(TabStateDiskStore.decodeSfwv1OrNull("SFWV1".encodeToByteArray()))
        assertNull(TabStateDiskStore.decodeSfwv1OrNull(byteArrayOf(1, 2, 3, 4, 5, 6)))
        assertFalse(TabStateDiskStore.hasSfwv1Header(byteArrayOf(1, 2, 3)))
    }
}
