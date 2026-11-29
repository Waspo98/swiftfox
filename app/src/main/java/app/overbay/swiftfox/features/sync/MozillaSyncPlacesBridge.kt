package app.overbay.swiftfox.features.sync

import android.content.Context
import androidx.room.withTransaction
import app.overbay.swiftfox.data.db.BookmarkEntity
import app.overbay.swiftfox.data.db.HistoryEntity
import app.overbay.swiftfox.data.db.SyncedRemoteTabEntity
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import mozilla.appservices.places.BookmarkRoot
import mozilla.appservices.remotetabs.TabsStore
import mozilla.components.browser.storage.sync.PlacesBookmarksStorage
import mozilla.components.browser.storage.sync.RemoteTabsStorage
import mozilla.components.browser.storage.sync.TabEntry
import mozilla.components.concept.storage.BookmarkNode
import mozilla.components.concept.storage.BookmarkNodeType
import mozilla.components.concept.storage.PageObservation
import mozilla.components.concept.storage.PageVisit
import mozilla.components.concept.storage.VisitType
import mozilla.components.concept.sync.DeviceType
import mozilla.components.concept.sync.OAuthAccount
import java.io.File
import java.util.Locale
import mozilla.components.browser.storage.sync.Tab as MozTab


internal fun MozillaSyncCoordinator.mirrorBookmarkAddedImpl(entity: BookmarkEntity) {
    mirrorBookmarksBatchAdded(listOf(entity))
}

internal fun MozillaSyncCoordinator.mirrorBookmarksBatchAddedImpl(entities: List<BookmarkEntity>) {
    if (entities.isEmpty()) return
    val store = bookmarksStorage ?: return
    if (accountManager?.connectedAccount() == null) return
    val gen = authGeneration.get()
    scope.launch(Dispatchers.IO) {
        val settings = prefs.settingsFlow.first()
        if (!settings.syncBookmarksEnabled) return@launch
        bookmarkMirrorMutex.withLock {
            if (authGeneration.get() != gen || accountManager?.connectedAccount() == null) return@withLock
            val folderCache = mutableMapOf<String, String>()
            val pendingUpdates = ArrayList<Pair<BookmarkEntity, String>>(minOf(entities.size, 64))

            suspend fun flushChunk() {
                if (pendingUpdates.isEmpty()) return
                val toVerify = pendingUpdates.toList()
                pendingUpdates.clear()
                val cancelledGuids = mutableListOf<String>()
                db.withTransaction {
                    val validUpserts = ArrayList<BookmarkEntity>(toVerify.size)
                    for ((updatedEntity, createdGuid) in toVerify) {
                        if (db.bookmarkDao().findById(updatedEntity.id) == null) {
                            cancelledGuids += createdGuid
                        } else {
                            validUpserts += updatedEntity
                        }
                    }
                    if (validUpserts.isNotEmpty()) {
                        db.bookmarkDao().upsertAll(validUpserts)
                    }
                }
                cancelledGuids.forEach { guid -> runCatching { store.deleteNode(guid) } }
            }

            for (entity in entities) {
                if (authGeneration.get() != gen) break
                val stillPresent = db.bookmarkDao().findById(entity.id) ?: continue
                if (stillPresent.syncGuid != null) continue
                val parentGuid = folderCache.getOrPut(stillPresent.folder) {
                    ensurePlacesFolderPath(store, stillPresent.folder)
                }
                val createdGuid = store.addItem(
                    parentGuid = parentGuid,
                    url = stillPresent.url,
                    title = stillPresent.title,
                    position = null
                ).getOrNull() ?: continue
                if (authGeneration.get() != gen) break
                pendingUpdates += stillPresent.copy(
                    syncGuid = createdGuid,
                    parentGuid = parentGuid,
                    updatedAt = System.currentTimeMillis()
                ) to createdGuid
                if (pendingUpdates.size >= 64) {
                    flushChunk()
                }
            }
            if (authGeneration.get() == gen) {
                flushChunk()
            }
        }
    }
}

internal fun MozillaSyncCoordinator.mirrorBookmarkDeletedImpl(entity: BookmarkEntity) {
    val guid = entity.syncGuid ?: return
    val store = bookmarksStorage ?: return
    if (accountManager?.connectedAccount() == null) return
    val gen = authGeneration.get()
    pendingDeletedBookmarkGuids.add(guid)
    scope.launch(Dispatchers.IO) {
        try {
            val settings = prefs.settingsFlow.first()
            if (!settings.syncBookmarksEnabled) return@launch
            bookmarkMirrorMutex.withLock {
                if (authGeneration.get() != gen || accountManager?.connectedAccount() == null) return@withLock
                runCatching { store.deleteNode(guid) }
            }
        } finally {
            pendingDeletedBookmarkGuids.remove(guid)
        }
    }
}

internal fun MozillaSyncCoordinator.mirrorHistoryVisitImpl(url: String, title: String) {
    if (accountManager?.connectedAccount() == null) return
    val gen = authGeneration.get()
    scope.launch(Dispatchers.IO) {
        val settings = prefs.settingsFlow.first()
        if (!settings.syncHistoryEnabled) return@launch
        historyMirrorMutex.withLock {
            val store = historyStorage ?: return@withLock
            if (authGeneration.get() != gen || accountManager?.connectedAccount() == null) return@withLock
            if (!store.canAddUri(url)) return@withLock
            runCatching {
                store.recordVisit(url, PageVisit(VisitType.LINK))
                if (title.isNotBlank()) {
                    store.recordObservation(url, PageObservation(title = title))
                }
            }
        }
    }
}

internal fun MozillaSyncCoordinator.mirrorHistoryTitleUpdatedImpl(url: String, title: String) {
    if (title.isBlank() || accountManager?.connectedAccount() == null) return
    val gen = authGeneration.get()
    scope.launch(Dispatchers.IO) {
        val settings = prefs.settingsFlow.first()
        if (!settings.syncHistoryEnabled) return@launch
        historyMirrorMutex.withLock {
            val store = historyStorage ?: return@withLock
            if (authGeneration.get() != gen || accountManager?.connectedAccount() == null) return@withLock
            if (!store.canAddUri(url)) return@withLock
            runCatching {
                store.recordObservation(url, PageObservation(title = title))
            }
        }
    }
}

internal fun MozillaSyncCoordinator.mirrorHistoryDeletedImpl(url: String) {
    if (accountManager?.connectedAccount() == null) return
    val gen = authGeneration.get()
    scope.launch(Dispatchers.IO) {
        val settings = prefs.settingsFlow.first()
        if (!settings.syncHistoryEnabled) return@launch
        historyMirrorMutex.withLock {
            val store = historyStorage ?: return@withLock
            if (authGeneration.get() != gen || accountManager?.connectedAccount() == null) return@withLock
            runCatching { store.deleteVisitsFor(url) }
        }
    }
}

internal fun MozillaSyncCoordinator.mirrorHistoryClearedImpl() {
    if (accountManager?.connectedAccount() == null) return
    val gen = authGeneration.get()
    scope.launch(Dispatchers.IO) {
        val settings = prefs.settingsFlow.first()
        if (!settings.syncHistoryEnabled) return@launch
        historyMirrorMutex.withLock {
            val store = historyStorage ?: return@withLock
            if (authGeneration.get() != gen || accountManager?.connectedAccount() == null) return@withLock
            runCatching { store.deleteEverything() }
        }
    }
}


internal suspend fun MozillaSyncCoordinator.pushUnsyncedBookmarksToPlaces() {
    val store = bookmarksStorage ?: return
    val allBookmarks = db.bookmarkDao().getAll()
    val claimedGuids = allBookmarks.mapNotNullTo(mutableSetOf()) { it.syncGuid }
    val localUnsynced = allBookmarks.filter { it.syncGuid == null }
    if (localUnsynced.isEmpty()) return
    val folderCache = mutableMapOf<String, String>()
    data class StagedPush(val entity: BookmarkEntity, val guid: String, val createdNew: Boolean)
    val staged = ArrayList<StagedPush>(localUnsynced.size)

    for (bm in localUnsynced) {
        val currentRow = db.bookmarkDao().findById(bm.id) ?: continue
        if (currentRow.syncGuid != null) continue
        val existingRemote = store.getBookmarksWithUrl(currentRow.url).getOrNull()
            .orEmpty()
            .firstOrNull { it.guid !in claimedGuids }
        val resolvedParentGuid: String
        val guid: String?
        val createdNew: Boolean
        if (existingRemote != null) {
            guid = existingRemote.guid
            resolvedParentGuid = existingRemote.parentGuid ?: BookmarkRoot.Mobile.id
            createdNew = false
        } else {
            resolvedParentGuid = folderCache.getOrPut(currentRow.folder) {
                ensurePlacesFolderPath(store, currentRow.folder)
            }
            guid = store.addItem(resolvedParentGuid, currentRow.url, currentRow.title, null).getOrNull()
            createdNew = true
        }
        if (guid != null) {
            claimedGuids += guid
            staged += StagedPush(
                entity = currentRow.copy(syncGuid = guid, parentGuid = resolvedParentGuid),
                guid = guid,
                createdNew = createdNew
            )
        }
    }
    if (staged.isEmpty()) return
    val rollbackGuids = mutableListOf<String>()
    db.withTransaction {
        val validUpserts = ArrayList<BookmarkEntity>(staged.size)
        for (item in staged) {
            if (db.bookmarkDao().findById(item.entity.id) == null) {
                if (item.createdNew) rollbackGuids += item.guid
            } else {
                validUpserts += item.entity
            }
        }
        if (validUpserts.isNotEmpty()) {
            db.bookmarkDao().upsertAll(validUpserts)
        }
    }
    rollbackGuids.forEach { guid -> runCatching { store.deleteNode(guid) } }
}

internal suspend fun MozillaSyncCoordinator.pushRecentLocalHistoryToPlaces() {
    val store = historyStorage ?: return
    val localRecent = db.historyDao().getRecent(limit = 200)
    for (entry in localRecent) {
        if (!entry.url.startsWith("http://") && !entry.url.startsWith("https://")) continue
        if (!store.canAddUri(entry.url)) continue
        runCatching {
            store.recordVisit(entry.url, PageVisit(VisitType.LINK))
            if (entry.title.isNotBlank()) {
                store.recordObservation(entry.url, PageObservation(title = entry.title))
            }
        }
    }
}

private suspend fun MozillaSyncCoordinator.ensurePlacesFolderPath(
    store: PlacesBookmarksStorage,
    folderPath: String
): String {
    val segments = folderPath.split(" / ").map { it.trim() }.filter { it.isNotEmpty() }
    if (segments.isEmpty() || (segments.first().equals("Bookmarks", ignoreCase = true) && segments.size == 1)) {
        return BookmarkRoot.Mobile.id
    }
    val firstLower = segments.first().lowercase(Locale.ROOT)
    var currentGuid = when (firstLower) {
        "bookmarks toolbar", "bookmarks bar", "favorites bar", "toolbar" -> BookmarkRoot.Toolbar.id
        "bookmarks menu", "menu" -> BookmarkRoot.Menu.id
        "other bookmarks", "unfiled bookmarks", "unfiled" -> BookmarkRoot.Unfiled.id
        "mobile bookmarks", "mobile" -> BookmarkRoot.Mobile.id
        else -> BookmarkRoot.Mobile.id
    }
    val remaining = if (
        firstLower in setOf(
            "bookmarks toolbar", "bookmarks bar", "favorites bar", "toolbar",
            "bookmarks menu", "menu",
            "other bookmarks", "unfiled bookmarks", "unfiled",
            "mobile bookmarks", "mobile",
            "bookmarks"
        )
    ) {
        segments.drop(1)
    } else {
        segments
    }

    for (name in remaining) {
        val tree = store.getTree(currentGuid, recursive = false).getOrNull()
        val match = tree?.children?.firstOrNull {
            it.type == BookmarkNodeType.FOLDER && it.title.equals(name, ignoreCase = true)
        }
        currentGuid = match?.guid ?: (store.addFolder(currentGuid, name, null).getOrNull() ?: currentGuid)
    }
    return currentGuid
}

internal suspend fun MozillaSyncCoordinator.pushLocalOpenTabsToPlaces() {
    val store = remoteTabsStorage ?: return
    val tabs = db.tabDao().getNormalTabs()
        .filter { !it.isUnloaded && (it.url.startsWith("http://") || it.url.startsWith("https://")) }
        .map { entity ->
            MozTab(
                history = listOf(
                    TabEntry(
                        title = entity.title.ifBlank { OmniboxEngine.extractHost(entity.url) },
                        url = entity.url,
                        iconUrl = null
                    )
                ),
                active = 0,
                lastUsed = entity.lastAccessedAt,
                inactive = false
            )
        }
    store.store(tabs)
}

internal suspend fun MozillaSyncCoordinator.pullPlacesBookmarksIntoRoom(): Int {
    val store = bookmarksStorage ?: return 0
    val rootTree = store.getTree(BookmarkRoot.Root.id, recursive = true).getOrNull() ?: return 0

    data class RemoteBm(
        val guid: String,
        val parentGuid: String?,
        val title: String,
        val url: String,
        val folder: String,
        val dateAdded: Long,
        val lastModified: Long
    )

    val remoteList = mutableListOf<RemoteBm>()

    fun walk(node: BookmarkNode, folderPath: String) {
        when (node.type) {
            BookmarkNodeType.ITEM -> {
                val u = node.url.orEmpty()
                if (u.startsWith("http://") || u.startsWith("https://")) {
                    remoteList += RemoteBm(
                        guid = node.guid,
                        parentGuid = node.parentGuid,
                        title = node.title?.takeIf { it.isNotBlank() } ?: OmniboxEngine.extractHost(u),
                        url = u,
                        folder = folderPath.ifBlank { "Bookmarks" },
                        dateAdded = node.dateAdded,
                        lastModified = node.lastModified
                    )
                }
            }
            BookmarkNodeType.FOLDER -> {
                val nextPath = when (node.guid) {
                    BookmarkRoot.Root.id -> ""
                    BookmarkRoot.Toolbar.id -> "Bookmarks Toolbar"
                    BookmarkRoot.Menu.id -> "Bookmarks Menu"
                    BookmarkRoot.Mobile.id -> "Mobile Bookmarks"
                    BookmarkRoot.Unfiled.id -> "Other Bookmarks"
                    else -> {
                        val name = node.title?.trim().orEmpty()
                        when {
                            folderPath.isBlank() -> name
                            name.isBlank() -> folderPath
                            else -> "$folderPath / $name"
                        }
                    }
                }
                node.children.orEmpty().forEach { walk(it, nextPath) }
            }
            BookmarkNodeType.SEPARATOR -> Unit
        }
    }
    walk(rootTree, "")

    return db.withTransaction {
        val existingAll = db.bookmarkDao().getAll()
        val bySyncGuid = existingAll.filter { it.syncGuid != null }.associateBy { it.syncGuid!! }
        val unsyncedByUrl = existingAll
            .filter { it.syncGuid == null }
            .groupBy { it.url }
            .mapValues { it.value.toMutableList() }

        val upserts = mutableListOf<BookmarkEntity>()
        val seenGuids = mutableSetOf<String>()
        val claimedLocalIds = mutableSetOf<String>()
        val now = System.currentTimeMillis()
        val pendingDeletes = pendingDeletedBookmarkGuids.toSet()

        for (r in remoteList) {
            if (r.guid in pendingDeletes) {
                continue
            }
            seenGuids += r.guid
            val normalizedUrl = OmniboxEngine.canonicalizeUrlSchemeAndHost(r.url)
            val matchedExisting = bySyncGuid[r.guid]?.takeIf { claimedLocalIds.add(it.id) }
                ?: unsyncedByUrl[normalizedUrl]?.firstOrNull { claimedLocalIds.add(it.id) }
                ?: unsyncedByUrl[r.url]?.firstOrNull { claimedLocalIds.add(it.id) }

            upserts += if (matchedExisting != null) {
                matchedExisting.copy(
                    title = r.title,
                    url = normalizedUrl,
                    folder = r.folder,
                    syncGuid = r.guid,
                    parentGuid = r.parentGuid,
                    updatedAt = if (r.lastModified > 0L) r.lastModified else now
                )
            } else {
                BookmarkEntity(
                    id = "fx_${r.guid}",
                    title = r.title,
                    url = normalizedUrl,
                    folder = r.folder,
                    createdAt = if (r.dateAdded > 0L) r.dateAdded else now,
                    syncGuid = r.guid,
                    parentGuid = r.parentGuid,
                    updatedAt = if (r.lastModified > 0L) r.lastModified else now
                )
            }
        }

        if (upserts.isNotEmpty()) {
            db.bookmarkDao().upsertAll(upserts)
        }
        // Delete only bookmarks previously synced that were removed remotely
        val idsToDelete = existingAll.mapNotNull { existing ->
            val sg = existing.syncGuid
            if (sg != null && sg !in seenGuids) existing.id else null
        }
        for (chunk in idsToDelete.chunked(400)) {
            db.bookmarkDao().deleteByIds(chunk)
        }
        seenGuids.size
    }
}

internal suspend fun MozillaSyncCoordinator.pullPlacesHistoryIntoRoom(): Int {
    val store = historyStorage ?: return 0
    val visits = store.getVisitsPaginated(offset = 0L, count = 400L, excludeTypes = emptyList())
    val httpVisits = visits.filter {
        it.url.startsWith("http://", ignoreCase = true) || it.url.startsWith("https://", ignoreCase = true)
    }
    if (httpVisits.isEmpty()) return 0

    val visitCountsInWindow = HashMap<String, Int>(httpVisits.size)
    for (v in httpVisits) {
        val normalizedUrl = OmniboxEngine.canonicalizeUrlSchemeAndHost(v.url)
        visitCountsInWindow[normalizedUrl] = (visitCountsInWindow[normalizedUrl] ?: 0) + 1
    }

    val distinctUrls = visitCountsInWindow.keys.toList()
    val existing = buildMap {
        for (chunk in distinctUrls.chunked(200)) {
            db.historyDao().findByUrls(chunk).forEach { put(it.url, it) }
        }
    }

    val deduped = linkedMapOf<String, HistoryEntity>()
    for (v in httpVisits) {
        val normalizedUrl = OmniboxEngine.canonicalizeUrlSchemeAndHost(v.url)
        val prev = deduped[normalizedUrl] ?: existing[normalizedUrl]
        val resolvedTitle = v.title?.takeIf { it.isNotBlank() }
            ?: prev?.title
            ?: OmniboxEngine.extractHost(normalizedUrl)
        val visitTime = maxOf(v.visitTime, prev?.lastVisitedAt ?: 0L)
        val remoteWindowCount = visitCountsInWindow[normalizedUrl] ?: 1
        deduped[normalizedUrl] = HistoryEntity(
            url = normalizedUrl,
            title = resolvedTitle,
            visitCount = maxOf(remoteWindowCount, prev?.visitCount ?: 0).coerceAtLeast(1),
            lastVisitedAt = visitTime
        )
    }
    if (deduped.isNotEmpty()) {
        db.historyDao().upsertAll(deduped.values.toList())
    }
    return deduped.size
}

internal suspend fun MozillaSyncCoordinator.pullRemoteTabsIntoRoom(account: OAuthAccount): Int {
    val store = remoteTabsStorage ?: return 0
    runCatching { account.deviceConstellation().refreshDevices() }
    val constellation = account.deviceConstellation().state()
    val devicesById = constellation?.otherDevices.orEmpty().associateBy { it.id }
    val currentDeviceId = constellation?.currentDevice?.id

    val allRemote = store.getAll()
    val needsTabsStoreFallback = allRemote.any { (client, _) ->
        client.id != currentDeviceId && devicesById[client.id]?.displayName.isNullOrBlank()
    }
    val clientMetaById = if (needsTabsStoreFallback) {
        runCatching {
            val tabsDbPath = File(context.filesDir, "tabs.sqlite").canonicalPath
            TabsStore(tabsDbPath).use { tabsStore ->
                tabsStore.getAll().associate { crt ->
                    crt.clientId to (crt.clientName to crt.deviceType.name)
                }
            }
        }.getOrDefault(emptyMap())
    } else {
        emptyMap()
    }

    val entities = mutableListOf<SyncedRemoteTabEntity>()
    for ((client, tabs) in allRemote) {
        if (client.id == currentDeviceId) continue
        val device = devicesById[client.id]
        val richMeta = clientMetaById[client.id]
        val deviceName = device?.displayName?.takeIf { it.isNotBlank() }
            ?: richMeta?.first?.takeIf { it.isNotBlank() }
            ?: "Firefox Device"
        val deviceType = device?.deviceType?.name?.takeIf { it.isNotBlank() && it != "UNKNOWN" }
            ?: richMeta?.second?.takeIf { it.isNotBlank() && it != "UNKNOWN" }
            ?: "DESKTOP"
        tabs.forEachIndexed { idx, tab ->
            val activeEntry = runCatching { tab.active() }.getOrNull() ?: return@forEachIndexed
            if (!activeEntry.url.startsWith("http://") && !activeEntry.url.startsWith("https://")) {
                return@forEachIndexed
            }
            entities += SyncedRemoteTabEntity(
                id = "${client.id}_${idx}_${activeEntry.url.hashCode()}",
                deviceId = client.id,
                deviceName = deviceName,
                deviceType = deviceType,
                title = activeEntry.title.ifBlank { OmniboxEngine.extractHost(activeEntry.url) },
                url = activeEntry.url,
                iconUrl = activeEntry.iconUrl,
                lastUsedAt = tab.lastUsed,
                position = idx
            )
        }
    }
    db.syncedRemoteTabDao().replaceAll(entities)
    return entities.size
}


internal suspend fun MozillaSyncCoordinator.querySyncedHistoryForOmniboxImpl(
    query: String,
    limit: Int = 10
): List<MozillaSyncCoordinator.PlacesOmniboxMatch> = withContext(Dispatchers.IO) {
    val trimmed = query.trim()
    if (trimmed.isEmpty() || limit <= 0) return@withContext emptyList()
    if (trimmed.startsWith("!") || trimmed.startsWith("@")) return@withContext emptyList()
    if (isSigningOut.get()) return@withContext emptyList()
    val mgr = accountManager ?: return@withContext emptyList()
    if (mgr.connectedAccount() == null) return@withContext emptyList()
    val settings = try {
        prefs.settingsFlow.first()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        return@withContext emptyList()
    }
    if (!settings.syncHistoryEnabled) return@withContext emptyList()
    if (isSigningOut.get()) return@withContext emptyList()
    val store = historyStorage ?: return@withContext emptyList()

    val indexByUrl = HashMap<String, Int>(limit + 2)
    val matches = ArrayList<MozillaSyncCoordinator.PlacesOmniboxMatch>(limit + 2)

    fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    fun urlKey(url: String): String = url.trimEnd('/').lowercase(Locale.ROOT)

    try {
        val autoHit = store.getAutocompleteSuggestion(trimmed)
        val autoUrl = autoHit?.url?.trim().orEmpty()
        if (autoUrl.isNotEmpty() && isHttpUrl(autoUrl)) {
            val key = urlKey(autoUrl)
            val fallbackTitle = OmniboxEngine.extractHost(autoUrl)
                .ifBlank { autoHit?.text?.trim()?.trimEnd('/').orEmpty() }
                .ifBlank { autoUrl }
            indexByUrl[key] = matches.size
            matches += MozillaSyncCoordinator.PlacesOmniboxMatch(
                url = autoUrl,
                title = fallbackTitle,
                score = 1000,
                fromAutocomplete = true
            )
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        // Places store may be resetting during sign-out or unavailable; degrade gracefully.
    }

    if (isSigningOut.get()) return@withContext emptyList()

    try {
        val searchResults = store.getSuggestions(trimmed, limit)
        for (hit in searchResults) {
            val url = hit.url.trim()
            if (url.isEmpty() || !isHttpUrl(url)) continue
            val key = urlKey(url)
            val resolvedTitle = hit.title?.takeIf { it.isNotBlank() }
            val existingIdx = indexByUrl[key]
            if (existingIdx != null) {
                val existing = matches[existingIdx]
                if (resolvedTitle != null) {
                    matches[existingIdx] = existing.copy(
                        title = resolvedTitle,
                        score = maxOf(existing.score, hit.score)
                    )
                }
            } else {
                indexByUrl[key] = matches.size
                matches += MozillaSyncCoordinator.PlacesOmniboxMatch(
                    url = url,
                    title = resolvedTitle ?: OmniboxEngine.extractHost(url).ifBlank { url },
                    score = hit.score,
                    fromAutocomplete = false
                )
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        // Ignore transient Places reader errors.
    }

    matches
}

