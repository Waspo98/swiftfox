package app.overbay.swiftfox.engine

import android.content.ComponentCallbacks2

data class WarmSessionMeta(
    val tabId: String,
    val lastActivatedAt: Long,
    val isPlayingMedia: Boolean,
    val isPinnedOrEssential: Boolean
)

data class MemoryTrimAction(
    val trimCaches: Boolean,
    val evictAllCaches: Boolean,
    val targetWarmSessions: Int?
)

/**
 * Pure policy for sizing the warm WebView pool by device RAM, reacting to OS memory trim
 * signals without wiping background tabs on routine app switching, and selecting LRU eviction
 * victims while protecting active, media-playing, and pinned/essential tabs.
 */
object TabMemoryPolicy {
    const val PINNED_RECENCY_BONUS_MS: Long = 5L * 60L * 1000L

    private const val MIB: Long = 1024L * 1024L
    private const val GIB: Long = 1024L * MIB

    fun resolveMaxWarmSessions(totalRamBytes: Long, isLowRamDevice: Boolean): Int {
        if (isLowRamDevice || totalRamBytes <= 0L || totalRamBytes <= 4L * GIB) {
            return 5
        }
        return when {
            totalRamBytes <= 6L * GIB -> 7
            totalRamBytes <= 8L * GIB -> 9
            totalRamBytes <= 12L * GIB -> 12
            else -> 14
        }
    }

    @Suppress("DEPRECATION")
    fun resolveTrimAction(
        level: Int,
        totalRamBytes: Long,
        availRamBytes: Long,
        isLowMemory: Boolean,
        maxWarmSessions: Int
    ): MemoryTrimAction {
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            return MemoryTrimAction(
                trimCaches = false,
                evictAllCaches = false,
                targetWarmSessions = null
            )
        }
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            return MemoryTrimAction(
                trimCaches = true,
                evictAllCaches = true,
                targetWarmSessions = 1
            )
        }
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_MODERATE
        ) {
            return MemoryTrimAction(
                trimCaches = true,
                evictAllCaches = false,
                targetWarmSessions = (maxWarmSessions / 2).coerceIn(2, 4)
            )
        }
        if (level == ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            val healthyThreshold = maxOf((totalRamBytes * 15L) / 100L, 512L * MIB)
            val isHealthyRam = !isLowMemory && (totalRamBytes <= 0L || availRamBytes >= healthyThreshold)
            return if (isHealthyRam) {
                MemoryTrimAction(
                    trimCaches = true,
                    evictAllCaches = false,
                    targetWarmSessions = null
                )
            } else {
                MemoryTrimAction(
                    trimCaches = true,
                    evictAllCaches = false,
                    targetWarmSessions = (maxWarmSessions / 2).coerceAtLeast(3)
                )
            }
        }
        return MemoryTrimAction(
            trimCaches = false,
            evictAllCaches = false,
            targetWarmSessions = null
        )
    }

    fun shouldKeepRendererImportant(
        isBackgrounded: Boolean,
        allowBackgroundPlayback: Boolean,
        isMediaPlaying: Boolean
    ): Boolean = !isBackgrounded || (allowBackgroundPlayback && isMediaPlaying)

    fun selectEvictionVictim(
        candidates: Collection<WarmSessionMeta>,
        activeTabId: String?
    ): String? {
        val eligible = candidates.filter { it.tabId != activeTabId }
        if (eligible.isEmpty()) return null
        val nonMedia = eligible.filter { !it.isPlayingMedia }
        val pool = nonMedia.ifEmpty { eligible }
        return pool.minWithOrNull(
            compareBy<WarmSessionMeta>(
                { it.lastActivatedAt + if (it.isPinnedOrEssential) PINNED_RECENCY_BONUS_MS else 0L },
                { it.lastActivatedAt },
                { it.tabId }
            )
        )?.tabId
    }
}
