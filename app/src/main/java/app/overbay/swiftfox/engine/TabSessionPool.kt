package app.overbay.swiftfox.engine

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import app.overbay.swiftfox.features.darkreader.DarkReaderInjector
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
class TabSessionPool(
    private val maxWarmSessions: Int = 5,
    private val maxThumbnailCacheBytes: Long = DEFAULT_MAX_THUMBNAIL_BYTES,
    private val maxHibernatedBundles: Int = DEFAULT_MAX_HIBERNATED_BUNDLES,
    private val diskStore: TabStateDiskStore? = null,
    private val ioScope: CoroutineScope? = null,
    private val diskDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
) {
    private val lock = Any()
    private val warmSessions = LinkedHashMap<String, BrowserSession>(maxWarmSessions)
    private val lastActivatedAtByTab = HashMap<String, Long>(maxWarmSessions * 2)
    private val pinnedOrEssentialTabIds = HashSet<String>()
    private val cleanSnapshottedTabIds = HashSet<String>()
    private val activationClock = AtomicLong(0L)
    private val hibernatedBundles = LinkedHashMap<String, Bundle>(16, 0.75f, true)
    private val pendingDiskRestores = HashSet<String>()
    private val thumbnails = LinkedHashMap<String, Bitmap>(16, 0.75f, true)
    private var thumbnailCacheBytes: Long = 0L
    private var currentHostContext: Context? = null
    @Volatile
    private var currentActiveTabId: String? = null
    @Volatile
    var onThumbnailsEvicted: ((Set<String>) -> Unit)? = null
    @Volatile
    var onThumbnailCaptured: ((String) -> Unit)? = null

    private fun nextActivationTimestamp(): Long {
        while (true) {
            val prev = activationClock.get()
            val candidate = System.currentTimeMillis().coerceAtLeast(prev + 1L)
            if (activationClock.compareAndSet(prev, candidate)) {
                return candidate
            }
        }
    }

    private fun touchActivationLocked(tabId: String, timestamp: Long = nextActivationTimestamp()) {
        lastActivatedAtByTab[tabId] = timestamp
    }

    private fun storeHibernatedBundleLocked(tabId: String, bundle: Bundle) {
        hibernatedBundles[tabId] = bundle
        while (hibernatedBundles.size > maxHibernatedBundles) {
            val eldestKey = hibernatedBundles.entries.firstOrNull { it.key != currentActiveTabId }?.key
                ?: hibernatedBundles.entries.firstOrNull()?.key
                ?: break
            hibernatedBundles.remove(eldestKey)
        }
    }

    private fun persistStateBundleAsync(tabId: String, bundle: Bundle, isPrivate: Boolean) {
        if (isPrivate) return
        val store = diskStore ?: return
        val scope = ioScope ?: return
        val rawBytes = store.marshallBundle(bundle) ?: return
        scope.launch(diskDispatcher) {
            store.saveMarshalledState(tabId, rawBytes, isPrivate = false)
        }
    }

    private fun persistThumbnailAsync(tabId: String, bitmap: Bitmap, isPrivate: Boolean) {
        if (isPrivate) return
        val store = diskStore ?: return
        val scope = ioScope ?: return
        scope.launch(diskDispatcher) {
            store.saveThumbnail(tabId, bitmap, isPrivate = false)
        }
    }

    private fun deleteDiskStateAsync(tabId: String) {
        val store = diskStore ?: return
        val scope = ioScope
        if (scope != null) {
            scope.launch(diskDispatcher) { store.deleteState(tabId) }
        } else {
            store.deleteState(tabId)
        }
    }

    private fun deleteAllDiskForTabAsync(tabId: String) {
        val store = diskStore ?: return
        val scope = ioScope
        if (scope != null) {
            scope.launch(diskDispatcher) { store.deleteAllForTab(tabId) }
        } else {
            store.deleteAllForTab(tabId)
        }
    }

    private fun putThumbnailLocked(tabId: String, bitmap: Bitmap): Set<String> {
        val addedBytes = bitmapByteSize(bitmap)
        thumbnails.remove(tabId)?.let { prev ->
            thumbnailCacheBytes = (thumbnailCacheBytes - bitmapByteSize(prev)).coerceAtLeast(0L)
        }
        thumbnails[tabId] = bitmap
        thumbnailCacheBytes += addedBytes
        if (thumbnailCacheBytes <= maxThumbnailCacheBytes) return emptySet()

        val evictedKeys = mutableSetOf<String>()
        while (thumbnailCacheBytes > maxThumbnailCacheBytes && thumbnails.size > 1) {
            val eldestKey = thumbnails.entries.firstOrNull { it.key != currentActiveTabId && it.key != tabId }?.key
                ?: thumbnails.entries.firstOrNull { it.key != tabId }?.key
                ?: break
            val removed = thumbnails.remove(eldestKey) ?: break
            thumbnailCacheBytes = (thumbnailCacheBytes - bitmapByteSize(removed)).coerceAtLeast(0L)
            evictedKeys += eldestKey
        }
        return evictedKeys
    }

    private fun removeThumbnailLocked(tabId: String): Boolean {
        val removed = thumbnails.remove(tabId) ?: return false
        thumbnailCacheBytes = (thumbnailCacheBytes - bitmapByteSize(removed)).coerceAtLeast(0L)
        return true
    }

    private fun bitmapByteSize(bitmap: Bitmap): Long =
        runCatching { bitmap.allocationByteCount.toLong() }.getOrDefault(0L).coerceAtLeast(1024L)

    fun updatePinnedOrEssentialIds(ids: Set<String>) {
        synchronized(lock) {
            pinnedOrEssentialTabIds.clear()
            pinnedOrEssentialTabIds.addAll(ids)
        }
    }

    fun setActiveTab(tabId: String?) {
        currentActiveTabId = tabId
        val snapshot = synchronized(lock) {
            if (tabId != null) {
                touchActivationLocked(tabId)
                cleanSnapshottedTabIds.remove(tabId)
            }
            warmSessions.entries.toList()
        }
        snapshot.forEach { (id, session) ->
            if (id == tabId) {
                session.resumeIfActive()
            } else {
                session.pauseIfBackground()
            }
        }
    }

    fun markAllBackgroundWebDarkDirty(activeTabId: String?) {
        val snapshot = synchronized(lock) { warmSessions.entries.toList() }
        snapshot.forEach { (id, session) ->
            if (id != activeTabId) {
                session.webDarkDirty = true
            }
        }
    }

    fun trimThumbnailsOnly(keepTabId: String? = currentActiveTabId) {
        val evictedThumbKeys = mutableSetOf<String>()
        synchronized(lock) {
            val thumbKeysToClear = thumbnails.keys.filter { it != keepTabId }
            thumbKeysToClear.forEach {
                if (removeThumbnailLocked(it)) {
                    evictedThumbKeys += it
                }
            }
        }
        if (evictedThumbKeys.isNotEmpty()) {
            onThumbnailsEvicted?.invoke(evictedThumbKeys)
        }
    }

    fun trimWarmSessionsTo(
        targetCount: Int,
        keepTabId: String? = currentActiveTabId,
        evictThumbnails: Boolean = true
    ) {
        val normalizedTarget = targetCount.coerceAtLeast(1)
        val evicted = mutableListOf<Pair<String, BrowserSession>>()
        val evictedThumbKeys = mutableSetOf<String>()
        synchronized(lock) {
            while (warmSessions.size > normalizedTarget) {
                val candidates = warmSessions.entries
                    .filter { (id, session) ->
                        id != keepTabId && !session.webView.isMediaCurrentlyPlaying
                    }
                    .map { (id, session) ->
                        WarmSessionMeta(
                            tabId = id,
                            lastActivatedAt = lastActivatedAtByTab[id] ?: 0L,
                            isPlayingMedia = session.webView.isMediaCurrentlyPlaying,
                            isPinnedOrEssential = id in pinnedOrEssentialTabIds
                        )
                    }
                val victimId = TabMemoryPolicy.selectEvictionVictim(candidates, keepTabId) ?: break
                val session = warmSessions.remove(victimId) ?: break
                lastActivatedAtByTab.remove(victimId)
                cleanSnapshottedTabIds.remove(victimId)
                evicted += victimId to session
            }
            if (evictThumbnails) {
                val thumbKeysToClear = thumbnails.keys.filter { it != keepTabId }
                thumbKeysToClear.forEach {
                    if (removeThumbnailLocked(it)) {
                        evictedThumbKeys += it
                    }
                }
            }
        }
        val capturedIds = mutableListOf<String>()
        evicted.forEach { (id, session) ->
            if (!evictThumbnails && !session.isPrivate) {
                val hasThumb = synchronized(lock) { thumbnails.containsKey(id) }
                if (!hasThumb) {
                    session.captureThumbnail()?.let { bmp ->
                        synchronized(lock) {
                            evictedThumbKeys += putThumbnailLocked(id, bmp)
                        }
                        persistThumbnailAsync(id, bmp, isPrivate = false)
                        capturedIds += id
                    }
                }
            }
            val bundle = Bundle()
            session.saveState(bundle)
            synchronized(lock) {
                if (!warmSessions.containsKey(id)) {
                    storeHibernatedBundleLocked(id, bundle)
                }
            }
            if (!session.isPrivate) {
                persistStateBundleAsync(id, bundle, isPrivate = false)
            }
            (session.webView.parent as? ViewGroup)?.removeView(session.webView)
            session.destroy()
        }
        if (evictedThumbKeys.isNotEmpty()) {
            onThumbnailsEvicted?.invoke(evictedThumbKeys)
        }
        capturedIds.forEach { id ->
            onThumbnailCaptured?.invoke(id)
        }
    }

    fun snapshotSessionState(tabId: String) {
        val session = synchronized(lock) { warmSessions[tabId] } ?: return
        if (session.isDestroyed || session.isPrivate) return
        val bundle = Bundle()
        session.saveState(bundle)
        synchronized(lock) {
            storeHibernatedBundleLocked(tabId, bundle)
            cleanSnapshottedTabIds.add(tabId)
        }
        persistStateBundleAsync(tabId, bundle, isPrivate = false)
    }

    fun snapshotAllNormalSessions() {
        val activeId = currentActiveTabId
        val snapshot = synchronized(lock) {
            warmSessions.entries
                .filter { (id, _) -> id == activeId || id !in cleanSnapshottedTabIds }
                .map { it.key to it.value }
        }
        snapshot.forEach { (id, session) ->
            if (!session.isDestroyed && !session.isPrivate) {
                val bundle = Bundle()
                session.saveState(bundle)
                synchronized(lock) {
                    storeHibernatedBundleLocked(id, bundle)
                    cleanSnapshottedTabIds.add(id)
                }
                persistStateBundleAsync(id, bundle, isPrivate = false)
            }
        }
    }

    fun evictCrashedSession(tabId: String, didCrash: Boolean = true) {
        val session = synchronized(lock) {
            if (didCrash) {
                hibernatedBundles.remove(tabId)
            }
            lastActivatedAtByTab.remove(tabId)
            cleanSnapshottedTabIds.remove(tabId)
            warmSessions.remove(tabId)
        }
        if (didCrash) {
            deleteDiskStateAsync(tabId)
        }
        if (session != null) {
            (session.webView.parent as? ViewGroup)?.removeView(session.webView)
            session.destroy()
        }
    }

    fun rebindActivityContext(context: Context) {
        val snapshot = synchronized(lock) {
            currentHostContext = context
            warmSessions.values.toList()
        }
        snapshot.forEach { it.rebindContext(context) }
    }

    fun rebindAllCallbacks(callbacks: SessionHostCallbacks) {
        val snapshot = synchronized(lock) { warmSessions.values.toList() }
        snapshot.forEach { it.rebindCallbacks(callbacks) }
    }

    fun detachCallbacksOnCleared(destroyPrivateSessions: Boolean = false) {
        val privateEvicted = mutableListOf<BrowserSession>()
        val nonPrivateSnapshot: List<BrowserSession>
        synchronized(lock) {
            if (destroyPrivateSessions) {
                val privIds = warmSessions.entries.filter { it.value.isPrivate }.map { it.key }
                privIds.forEach { id ->
                    hibernatedBundles.remove(id)
                    lastActivatedAtByTab.remove(id)
                    removeThumbnailLocked(id)
                    warmSessions.remove(id)?.let { privateEvicted += it }
                }
            }
            nonPrivateSnapshot = warmSessions.values.toList()
        }
        nonPrivateSnapshot.forEach { it.rebindCallbacks(NoOpSessionHostCallbacks) }
        if (privateEvicted.isNotEmpty()) {
            privateEvicted.forEach { session ->
                (session.webView.parent as? ViewGroup)?.removeView(session.webView)
                session.destroy()
            }
            clearPrivateProfileData()
        }
    }

    fun unbindHostActivity(activityContext: Context, fallbackApplicationContext: Context) {
        val snapshot = synchronized(lock) {
            if (currentHostContext !== activityContext) {
                return
            }
            currentHostContext = fallbackApplicationContext
            warmSessions.values.toList()
        }
        snapshot.forEach { it.rebindContext(fallbackApplicationContext) }
    }

    fun getOrCreate(
        tabId: String,
        isPrivate: Boolean,
        context: Context,
        callbacks: SessionHostCallbacks,
        beforeRestore: (BrowserSession) -> Unit = {},
        onDiskRestoreFailed: ((BrowserSession) -> Unit)? = null
    ): BrowserSession {
        val profileName = if (isPrivate) {
            BrowserSession.PRIVATE_PROFILE_NAME
        } else {
            BrowserSession.DEFAULT_PROFILE_NAME
        }

        var hostCtx: Context = context
        var staleProfileSession: BrowserSession? = null
        val existing = synchronized(lock) {
            hostCtx = currentHostContext ?: context
            val current = warmSessions[tabId]
            if (current != null && current.profileName != profileName) {
                warmSessions.remove(tabId)
                lastActivatedAtByTab.remove(tabId)
                cleanSnapshottedTabIds.remove(tabId)
                hibernatedBundles.remove(tabId)
                pendingDiskRestores.remove(tabId)
                staleProfileSession = current
                null
            } else {
                if (current != null) {
                    touchActivationLocked(tabId)
                }
                current
            }
        }
        staleProfileSession?.let { stale ->
            deleteDiskStateAsync(tabId)
            (stale.webView.parent as? ViewGroup)?.removeView(stale.webView)
            stale.destroy()
        }
        if (existing != null) {
            existing.rebindCallbacks(callbacks)
            existing.rebindContext(hostCtx)
            return existing
        }

        val created = BrowserSession(
            tabId = tabId,
            isPrivate = isPrivate,
            profileName = profileName,
            context = hostCtx,
            hostCallbacks = callbacks
        )

        var duplicateCreated = false
        val winner: BrowserSession
        var raceEvicted: BrowserSession? = null
        val lruEvicted = mutableListOf<Pair<String, BrowserSession>>()
        var savedBundle: Bundle? = null
        synchronized(lock) {
            val raceWinner = warmSessions[tabId]
            if (raceWinner != null && raceWinner.profileName == profileName) {
                duplicateCreated = true
                touchActivationLocked(tabId)
                winner = raceWinner
            } else {
                if (raceWinner != null) {
                    warmSessions.remove(tabId)
                    cleanSnapshottedTabIds.remove(tabId)
                    raceEvicted = raceWinner
                }
                savedBundle = hibernatedBundles.remove(tabId)
                warmSessions[tabId] = created
                touchActivationLocked(tabId)
                cleanSnapshottedTabIds.remove(tabId)
                evictIfNeededLocked(activeTabId = tabId, outEvicted = lruEvicted)
                winner = created
            }
        }
        if (duplicateCreated) {
            created.destroy()
            winner.rebindCallbacks(callbacks)
            winner.rebindContext(hostCtx)
        } else {
            val skipDiskRestore = staleProfileSession != null || raceEvicted != null
            // Apply posture UA, site overrides, JS/cookie policies, and surface background
            // BEFORE restoreState() triggers Chromium's navigation load.
            beforeRestore(created)
            if (savedBundle != null) {
                created.restoreState(savedBundle)
            } else if (!isPrivate && !skipDiskRestore && diskStore?.hasState(tabId) == true) {
                val scope = ioScope
                if (scope != null) {
                    synchronized(lock) {
                        pendingDiskRestores.add(tabId)
                    }
                    scope.launch(diskDispatcher) {
                        val loaded = diskStore.loadStateBlocking(tabId, isPrivate = false)
                        withContext(Dispatchers.Main) {
                            val isStillCurrent = synchronized(lock) {
                                pendingDiskRestores.remove(tabId)
                                warmSessions[tabId] === created
                            }
                            if (isStillCurrent && !created.isDestroyed && created.webView.url.isNullOrBlank()) {
                                if (loaded != null) {
                                    beforeRestore(created)
                                    created.restoreState(loaded)
                                } else {
                                    onDiskRestoreFailed?.invoke(created)
                                }
                            }
                        }
                    }
                } else {
                    diskStore.loadStateBlocking(tabId, isPrivate = false)?.let { loaded ->
                        created.restoreState(loaded)
                    }
                }
            }
        }
        raceEvicted?.let { session ->
            (session.webView.parent as? ViewGroup)?.removeView(session.webView)
            session.destroy()
        }
        if (lruEvicted.isNotEmpty()) {
            val evictedThumbKeys = mutableSetOf<String>()
            val capturedTabIds = mutableListOf<String>()
            for ((evictedId, session) in lruEvicted) {
                val hasCachedThumb = synchronized(lock) { thumbnails.containsKey(evictedId) }
                val capturedThumb = if (hasCachedThumb) null else session.captureThumbnail()
                val bundle = Bundle()
                session.saveState(bundle)
                synchronized(lock) {
                    // Only commit hibernated state/thumbnail if the tab wasn't removed or re-warmed
                    if (!warmSessions.containsKey(evictedId)) {
                        storeHibernatedBundleLocked(evictedId, bundle)
                        if (capturedThumb != null) {
                            evictedThumbKeys += putThumbnailLocked(evictedId, capturedThumb)
                            capturedTabIds += evictedId
                        }
                    }
                }
                persistStateBundleAsync(evictedId, bundle, isPrivate = session.isPrivate)
                if (capturedThumb != null && !session.isPrivate) {
                    persistThumbnailAsync(evictedId, capturedThumb, isPrivate = false)
                }
                (session.webView.parent as? ViewGroup)?.removeView(session.webView)
                session.destroy()
            }
            if (evictedThumbKeys.isNotEmpty()) {
                onThumbnailsEvicted?.invoke(evictedThumbKeys)
            }
            capturedTabIds.forEach { id ->
                onThumbnailCaptured?.invoke(id)
            }
        }
        return winner
    }

    /**
     * Strictly read-only lookup; never mutates LRU eviction order.
     */
    fun getExisting(tabId: String): BrowserSession? = synchronized(lock) {
        warmSessions[tabId]
    }

    fun clearAllDocumentStartScripts() {
        val snapshot = synchronized(lock) { warmSessions.values.toList() }
        snapshot.forEach { it.clearDocumentStartScripts() }
    }

    fun updateAllProactiveDocumentStartUserscripts(
        enabled: Boolean,
        scriptsWithStorage: List<Pair<app.overbay.swiftfox.data.db.UserscriptEntity, Map<String, String>>>,
        userscriptBridge: app.overbay.swiftfox.features.userscripts.UserscriptBridge
    ) {
        val snapshot = synchronized(lock) { warmSessions.values.toList() }
        snapshot.forEach { session ->
            if (!enabled || scriptsWithStorage.isEmpty()) {
                session.updateProactiveDocumentStartUserscripts("", emptyList())
            } else {
                val merged = scriptsWithStorage
                val gmShim = userscriptBridge.buildShimInitScript(session.proactiveGmToken, session.proactiveGmKey)
                val snippets = userscriptBridge.buildPerScriptSnippets(
                    scriptsWithStorage = merged,
                    runAt = app.overbay.swiftfox.features.userscripts.UserscriptRunAt.DOCUMENT_START,
                    bridgeToken = session.proactiveGmToken,
                    runtimeKey = session.proactiveGmKey,
                    includeUrlGuard = true
                )
                session.updateProactiveDocumentStartUserscripts(gmShim, snippets)
            }
        }
    }

    fun updateAllGlobalPrepaintDarkScripts(
        normalScript: String,
        privateScript: String,
        normalSubframeDarkEnabled: Boolean = false,
        privateSubframeDarkEnabled: Boolean = false,
        darkReaderInjector: DarkReaderInjector? = null
    ) {
        val snapshot = synchronized(lock) { warmSessions.values.toList() }
        snapshot.forEach { session ->
            if (darkReaderInjector != null) {
                val subframeEnabled = if (session.isPrivate) privateSubframeDarkEnabled else normalSubframeDarkEnabled
                session.updateSubframeDarkReaderRuntime(subframeEnabled, darkReaderInjector)
            }
            session.updateGlobalPrepaintDarkScript(if (session.isPrivate) privateScript else normalScript)
        }
    }

    fun discardHibernatedState(tabId: String) {
        synchronized(lock) {
            hibernatedBundles.remove(tabId)
            pendingDiskRestores.remove(tabId)
            cleanSnapshottedTabIds.remove(tabId)
        }
        deleteDiskStateAsync(tabId)
    }

    fun isDiskRestorePending(tabId: String): Boolean = synchronized(lock) {
        pendingDiskRestores.contains(tabId)
    }

    fun preloadDiskStateAsync(
        tabId: String,
        isPrivate: Boolean,
        onLoaded: (() -> Unit)? = null
    ) {
        if (isPrivate) return
        val store = diskStore ?: return
        val scope = ioScope ?: return
        val alreadyWarmOrCached = synchronized(lock) {
            warmSessions.containsKey(tabId) || hibernatedBundles.containsKey(tabId)
        }
        if (alreadyWarmOrCached || !store.hasState(tabId)) return
        scope.launch(diskDispatcher) {
            val loaded = store.loadStateBlocking(tabId, isPrivate = false) ?: return@launch
            withContext(Dispatchers.Main) {
                synchronized(lock) {
                    if (!warmSessions.containsKey(tabId) && !hibernatedBundles.containsKey(tabId)) {
                        storeHibernatedBundleLocked(tabId, loaded)
                    }
                }
                onLoaded?.invoke()
            }
        }
    }

    fun captureAndStoreThumbnailAsync(
        tabId: String,
        onFinished: (Boolean) -> Unit = {}
    ) {
        val session = synchronized(lock) { warmSessions[tabId] }
        if (session == null) {
            onFinished(false)
            return
        }
        session.captureThumbnailAsync { bmp ->
            if (bmp == null) {
                onFinished(false)
                return@captureThumbnailAsync
            }
            val evictedKeys = synchronized(lock) {
                putThumbnailLocked(tabId, bmp)
            }
            if (!session.isPrivate) {
                persistThumbnailAsync(tabId, bmp, isPrivate = false)
            }
            if (evictedKeys.isNotEmpty()) {
                onThumbnailsEvicted?.invoke(evictedKeys)
            }
            onThumbnailCaptured?.invoke(tabId)
            onFinished(true)
        }
    }

    fun captureAndStoreThumbnail(tabId: String): Boolean {
        val session = synchronized(lock) { warmSessions[tabId] } ?: return false
        val bmp = session.captureThumbnail() ?: return false
        val evictedKeys = synchronized(lock) {
            putThumbnailLocked(tabId, bmp)
        }
        if (!session.isPrivate) {
            persistThumbnailAsync(tabId, bmp, isPrivate = false)
        }
        if (evictedKeys.isNotEmpty()) {
            onThumbnailsEvicted?.invoke(evictedKeys)
        }
        onThumbnailCaptured?.invoke(tabId)
        return true
    }

    fun loadThumbnailFromDiskAsync(
        tabId: String,
        isPrivate: Boolean,
        isTabStillLive: () -> Boolean = { true },
        onLoaded: (Bitmap) -> Unit = {}
    ) {
        if (isPrivate) return
        val existing = synchronized(lock) { thumbnails[tabId] }
        if (existing != null) {
            onLoaded(existing)
            return
        }
        val store = diskStore ?: return
        val scope = ioScope ?: return
        scope.launch(Dispatchers.IO) {
            val loaded = store.loadThumbnail(tabId, isPrivate = false) ?: return@launch
            withContext(Dispatchers.Main) {
                if (!isTabStillLive()) return@withContext
                var inserted = false
                var evictedKeys: Set<String> = emptySet()
                val resolved = synchronized(lock) {
                    val existingNow = thumbnails[tabId]
                    if (existingNow != null) {
                        existingNow
                    } else {
                        inserted = true
                        evictedKeys = putThumbnailLocked(tabId, loaded)
                        loaded
                    }
                }
                if (inserted) {
                    if (evictedKeys.isNotEmpty()) {
                        onThumbnailsEvicted?.invoke(evictedKeys)
                    }
                    onThumbnailCaptured?.invoke(tabId)
                }
                onLoaded(resolved)
            }
        }
    }

    fun getThumbnail(tabId: String): Bitmap? = synchronized(lock) {
        thumbnails[tabId]
    }

    fun remove(tabId: String) {
        val session = synchronized(lock) {
            hibernatedBundles.remove(tabId)
            pendingDiskRestores.remove(tabId)
            lastActivatedAtByTab.remove(tabId)
            cleanSnapshottedTabIds.remove(tabId)
            removeThumbnailLocked(tabId)
            warmSessions.remove(tabId)
        }
        deleteAllDiskForTabAsync(tabId)
        if (session != null) {
            (session.webView.parent as? ViewGroup)?.removeView(session.webView)
            session.destroy()
        }
    }

    fun pruneDiskOrphans(liveNormalTabIds: Set<String>) {
        val store = diskStore ?: return
        val scope = ioScope
        if (scope != null) {
            scope.launch(diskDispatcher) {
                store.pruneOrphans(liveNormalTabIds)
            }
        } else {
            store.pruneOrphans(liveNormalTabIds)
        }
    }

    fun clearPrivateProfileData() {
        deleteWebViewProfile(BrowserSession.PRIVATE_PROFILE_NAME)
    }

    /**
     * Flushes persistent WebView cookies to disk for the default profile so fresh sign-in / 2FA
     * trust cookies survive app backgrounding or process eviction. Must be called on the Main thread.
     */
    fun flushPersistentCookies() {
        runCatching { CookieManager.getInstance().flush() }
    }

    private fun deleteWebViewProfile(profileName: String) {
        if (profileName.isBlank() || profileName == BrowserSession.DEFAULT_PROFILE_NAME) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        val hasWarm = synchronized(lock) { warmSessions.values.any { it.profileName == profileName } }
        if (hasWarm) return
        runCatching {
            val store = ProfileStore.getInstance()
            val profile = store.getProfile(profileName) ?: return
            profile.webStorage.deleteAllData()
            profile.cookieManager.removeAllCookies {
                runCatching {
                    profile.cookieManager.flush()
                    val stillNoWarm = synchronized(lock) {
                        warmSessions.values.none { it.profileName == profileName }
                    }
                    if (stillNoWarm) {
                        store.deleteProfile(profileName)
                    }
                }
            }
        }
    }

    fun clearProfilesData(
        clearHistory: Boolean,
        clearCookiesAndSiteData: Boolean,
        clearCache: Boolean
    ) {
        val warmSnapshot = synchronized(lock) {
            if (clearHistory) {
                hibernatedBundles.clear()
                pendingDiskRestores.clear()
                cleanSnapshottedTabIds.clear()
            }
            if (clearCache) {
                thumbnails.clear()
                thumbnailCacheBytes = 0L
            }
            warmSessions.values.toList()
        }
        val store = diskStore
        if (store != null && (clearHistory || clearCache)) {
            val scope = ioScope
            val cleanupTask = {
                if (clearHistory) store.clearAllStates()
                if (clearCache) store.clearAllThumbnails()
            }
            if (scope != null) {
                scope.launch(diskDispatcher) { cleanupTask() }
            } else {
                cleanupTask()
            }
        }
        if (clearCookiesAndSiteData) {
            runCatching {
                val defaultCm = CookieManager.getInstance()
                defaultCm.removeAllCookies {
                    runCatching { defaultCm.flush() }
                }
                WebStorage.getInstance().deleteAllData()
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                val store = runCatching { ProfileStore.getInstance() }.getOrNull()
                if (store != null) {
                    val allNames = store.allProfileNames
                        .filter { it.isNotBlank() && it != BrowserSession.DEFAULT_PROFILE_NAME }
                        .distinct()
                    allNames.forEach { name ->
                        runCatching {
                            val profile = store.getProfile(name) ?: return@runCatching
                            profile.webStorage.deleteAllData()
                            profile.cookieManager.removeAllCookies {
                                runCatching { profile.cookieManager.flush() }
                            }
                        }
                    }
                }
            }
        }
        warmSnapshot.forEach { session ->
            runCatching {
                if (clearCache) {
                    session.webView.clearCache(true)
                }
                if (clearCookiesAndSiteData) {
                    session.webView.clearFormData()
                }
                if (clearHistory) {
                    session.webView.clearHistory()
                }
            }
        }
    }

    private fun evictIfNeededLocked(
        activeTabId: String,
        outEvicted: MutableList<Pair<String, BrowserSession>>
    ) {
        while (warmSessions.size > maxWarmSessions) {
            val candidates = warmSessions.entries.map { (id, session) ->
                WarmSessionMeta(
                    tabId = id,
                    lastActivatedAt = lastActivatedAtByTab[id] ?: 0L,
                    isPlayingMedia = session.webView.isMediaCurrentlyPlaying,
                    isPinnedOrEssential = id in pinnedOrEssentialTabIds
                )
            }
            val eldestKey = TabMemoryPolicy.selectEvictionVictim(candidates, activeTabId) ?: break
            val session = warmSessions.remove(eldestKey) ?: break
            lastActivatedAtByTab.remove(eldestKey)
            cleanSnapshottedTabIds.remove(eldestKey)
            outEvicted += eldestKey to session
        }
    }

    companion object {
        private const val DEFAULT_MAX_THUMBNAIL_BYTES = 8L * 1024L * 1024L
        private const val DEFAULT_MAX_HIBERNATED_BUNDLES = 40
    }
}
