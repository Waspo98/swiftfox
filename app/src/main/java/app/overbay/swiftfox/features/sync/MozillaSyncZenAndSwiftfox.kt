package app.overbay.swiftfox.features.sync

import androidx.room.withTransaction
import androidx.work.WorkManager
import app.overbay.swiftfox.data.db.EssentialEntity
import app.overbay.swiftfox.data.db.SpaceEntity
import app.overbay.swiftfox.data.db.SwiftfoxDatabase
import app.overbay.swiftfox.data.db.ZenPinnedItemEntity
import app.overbay.swiftfox.features.icons.CustomIconSpec
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import mozilla.components.concept.sync.OAuthAccount
import mozilla.components.service.fxa.asSyncAuthInfo
import mozilla.components.service.fxa.manager.SCOPE_SYNC


internal fun MozillaSyncCoordinator.scheduleSwiftfoxPushImpl(debounceMs: Long = MozillaSyncCoordinator.SWIFTFOX_PUSH_DEBOUNCE_MS) {
    if (isSigningOut.get()) return
    val mgr = accountManager ?: return
    if (mgr.connectedAccount() == null || mgr.accountNeedsReauth()) return
    val gen = authGeneration.get()
    synchronized(swiftfoxPushLock) {
        if (isSwiftfoxPushInFlight) {
            swiftfoxPushRequestedAgain = true
            return
        }
        swiftfoxPushJob?.cancel()
        launchSwiftfoxPushLocked(debounceMs = debounceMs, gen = gen)
    }
}

/**
 * Battery-mindful foreground pull for lightweight Zen Spaces & Swiftfox data:
 * runs at most once per [MozillaSyncCoordinator.FOREGROUND_SYNC_COOLDOWN_MS] when app resumes to foreground
 * and auto-sync interval is enabled (> 0), without waking Firefox Places/WorkManager engines.
 */
internal fun MozillaSyncCoordinator.syncSwiftfoxAndZenOnForegroundIfDueImpl() {
    if (isSigningOut.get()) return
    scope.launch(Dispatchers.IO) {
        val preSettings = prefs.settingsFlow.first()
        if (!preSettings.syncHasConnectedAccount && !hasPersistedAccountHint()) return@launch
        if (preSettings.syncPeriodicIntervalMinutes <= 0) return@launch
        if (!preSettings.syncZenSpacesEnabled && !preSettings.syncSwiftfoxEnabled) return@launch

        val nowBeforeLock = System.currentTimeMillis()
        val lastBeforeLock = maxOf(lastForegroundSyncAtMs, preSettings.syncLastTimestampMs)
        if (nowBeforeLock - lastBeforeLock < MozillaSyncCoordinator.FOREGROUND_SYNC_COOLDOWN_MS) return@launch

        awaitInitialized()
        val mgr = accountManager ?: return@launch
        if (isSigningOut.get() || mgr.accountNeedsReauth()) return@launch
        if (mgr.connectedAccount() == null) return@launch

        syncMutex.withLock {
            if (isSigningOut.get() || mgr.accountNeedsReauth()) return@withLock
            val account = mgr.connectedAccount() ?: return@withLock
            val settings = prefs.settingsFlow.first()
            if (settings.syncPeriodicIntervalMinutes <= 0) return@withLock
            if (!settings.syncZenSpacesEnabled && !settings.syncSwiftfoxEnabled) return@withLock

            val nowMs = System.currentTimeMillis()
            val latestCheckMs = maxOf(lastForegroundSyncAtMs, settings.syncLastTimestampMs)
            if (nowMs - latestCheckMs < MozillaSyncCoordinator.FOREGROUND_SYNC_COOLDOWN_MS) return@withLock

            var zenNote: String? = null
            var swiftfoxNote: String? = null
            var checkedNetwork = false
            if (settings.syncZenSpacesEnabled) {
                val outcome = syncZenSpacesSection(account)
                zenNote = outcome.note
                if (outcome.networkCompleted) checkedNetwork = true
            }
            if (settings.syncSwiftfoxEnabled) {
                val outcome = syncSwiftfoxSection(account, rethrowOnError = false)
                swiftfoxNote = outcome.note
                if (outcome.networkCompleted) checkedNetwork = true
            }
            if (checkedNetwork) {
                lastForegroundSyncAtMs = System.currentTimeMillis()
                _status.update { current ->
                    current.copy(
                        zenStatusNote = zenNote ?: current.zenStatusNote,
                        swiftfoxStatusNote = swiftfoxNote ?: current.swiftfoxStatusNote
                    )
                }
            }
        }
    }
}

private fun MozillaSyncCoordinator.launchSwiftfoxPushLocked(debounceMs: Long, gen: Long) {
    swiftfoxPushJob = scope.launch(Dispatchers.IO) {
        if (debounceMs > 0L) delay(debounceMs)
        val proceed = synchronized(swiftfoxPushLock) {
            if (authGeneration.get() != gen || isSigningOut.get()) {
                false
            } else {
                isSwiftfoxPushInFlight = true
                swiftfoxPushRequestedAgain = false
                true
            }
        }
        if (!proceed) return@launch
        try {
            pushSwiftfoxNowIfEligible(expectedAuthGeneration = gen)
        } finally {
            synchronized(swiftfoxPushLock) {
                isSwiftfoxPushInFlight = false
                if (swiftfoxPushRequestedAgain &&
                    !isSigningOut.get() &&
                    accountManager?.connectedAccount() != null &&
                    accountManager?.accountNeedsReauth() != true
                ) {
                    swiftfoxPushRequestedAgain = false
                    launchSwiftfoxPushLocked(
                        debounceMs = MozillaSyncCoordinator.SWIFTFOX_PUSH_DEBOUNCE_MS,
                        gen = authGeneration.get()
                    )
                }
            }
        }
    }
}

private suspend fun MozillaSyncCoordinator.pushSwiftfoxNowIfEligible(expectedAuthGeneration: Long) {
    syncMutex.withLock {
        if (authGeneration.get() != expectedAuthGeneration || isSigningOut.get()) return@withLock
        val mgr = accountManager ?: return@withLock
        if (mgr.accountNeedsReauth()) return@withLock
        val account = mgr.connectedAccount() ?: return@withLock
        val settings = prefs.settingsFlow.first()
        if (!settings.syncSwiftfoxEnabled) return@withLock

        val outcome = syncSwiftfoxSection(account, rethrowOnError = false)
        if (outcome.note != null) {
            _status.update { it.copy(swiftfoxStatusNote = outcome.note) }
        }
    }
}

internal data class ZenSectionOutcome(
    val syncedSpaceCount: Int?,
    val note: String,
    val networkCompleted: Boolean
)

internal data class SwiftfoxSectionOutcome(
    val note: String?,
    val succeeded: Boolean,
    val networkCompleted: Boolean
)

internal suspend fun MozillaSyncCoordinator.syncZenSpacesSection(account: OAuthAccount): ZenSectionOutcome {
    return try {
        val tokenInfo = account.getAccessToken(SCOPE_SYNC)
        val tokenUrl = account.getTokenServerEndpointURL()
        if (tokenInfo != null && tokenUrl != null && tokenInfo.key != null) {
            val syncAuth = tokenInfo.asSyncAuthInfo(tokenUrl)
            var pushedZenOpsCount = 0
            var deferredByNewLocalEdit = false
            val zenResult = zenMutationMutex.withLock {
                val pendingOps = zenPendingOpsStore.snapshotPending()
                if (pendingOps.isNotEmpty()) {
                    pushedZenOpsCount = zenClient.applyPendingMutations(
                        kid = syncAuth.kid,
                        fxaAccessToken = syncAuth.fxaAccessToken,
                        syncKeyBase64 = syncAuth.syncKey,
                        tokenServerUrl = syncAuth.tokenServerUrl,
                        ops = pendingOps
                    ).getOrThrow()
                    zenPendingOpsStore.removeApplied(pendingOps)
                }
                val fetched = zenClient.fetchZenSnapshot(
                    kid = syncAuth.kid,
                    fxaAccessToken = syncAuth.fxaAccessToken,
                    syncKeyBase64 = syncAuth.syncKey,
                    tokenServerUrl = syncAuth.tokenServerUrl
                )
                if (fetched is ZenFetchResult.Success && zenPendingOpsStore.hasPending()) {
                    deferredByNewLocalEdit = true
                }
                fetched
            }
            when (zenResult) {
                is ZenFetchResult.Success -> {
                    val syncedSpaceCount = if (deferredByNewLocalEdit) {
                        prefs.setSyncZenSeparateEssentials(zenResult.snapshot.separateEssentials)
                        db.spaceDao().getAll().count { !it.syncGuid.isNullOrBlank() }
                    } else {
                        val count = reconcileZenSnapshotIntoRoom(zenResult.snapshot)
                        prefs.setSyncZenSeparateEssentials(zenResult.snapshot.separateEssentials)
                        count
                    }
                    val baseZenNote = if (zenResult.snapshot.normalTabsEnabled) {
                        "Synced Spaces, Essentials, pinned & normal Zen tabs"
                    } else {
                        "Synced Spaces, Essentials & pinned Zen tabs"
                    }
                    val note = if (pushedZenOpsCount > 0) {
                        "$baseZenNote (pushed local edits)"
                    } else {
                        baseZenNote
                    }
                    ZenSectionOutcome(syncedSpaceCount = syncedSpaceCount, note = note, networkCompleted = true)
                }
                ZenFetchResult.CollectionAbsent -> {
                    ZenSectionOutcome(
                        syncedSpaceCount = null,
                        note = "Standard Firefox Sync active (no Zen Spaces found on account)",
                        networkCompleted = true
                    )
                }
            }
        } else {
            ZenSectionOutcome(
                syncedSpaceCount = null,
                note = "Could not obtain Sync key for Zen Spaces",
                networkCompleted = false
            )
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (zenErr: Throwable) {
        ZenSectionOutcome(
            syncedSpaceCount = null,
            note = "Zen Spaces sync issue: ${zenErr.message ?: "error"}",
            networkCompleted = false
        )
    }
}

internal suspend fun MozillaSyncCoordinator.syncSwiftfoxSection(
    account: OAuthAccount,
    rethrowOnError: Boolean
): SwiftfoxSectionOutcome {
    return try {
        val tokenInfo = account.getAccessToken(SCOPE_SYNC)
        val tokenUrl = account.getTokenServerEndpointURL()
        if (tokenInfo != null && tokenUrl != null && tokenInfo.key != null) {
            val syncAuth = tokenInfo.asSyncAuthInfo(tokenUrl)
            when (
                val sfResult = swiftfoxClient.sync(
                    kid = syncAuth.kid,
                    fxaAccessToken = syncAuth.fxaAccessToken,
                    syncKeyBase64 = syncAuth.syncKey,
                    tokenServerUrl = syncAuth.tokenServerUrl
                )
            ) {
                is SwiftfoxSyncResult.Success -> {
                    if (sfResult.localDataChanged) {
                        _swiftfoxDataRevision.update { it + 1L }
                    }
                    SwiftfoxSectionOutcome(
                        note = formatSwiftfoxResultNote(sfResult),
                        succeeded = true,
                        networkCompleted = true
                    )
                }
                is SwiftfoxSyncResult.KeysNotInitialized -> {
                    SwiftfoxSectionOutcome(
                        note = sfResult.message,
                        succeeded = false,
                        networkCompleted = true
                    )
                }
            }
        } else {
            SwiftfoxSectionOutcome(
                note = "Could not obtain Sync key for Swiftfox data",
                succeeded = false,
                networkCompleted = false
            )
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (sfErr: Throwable) {
        if (rethrowOnError) throw sfErr
        SwiftfoxSectionOutcome(
            note = "Swiftfox sync issue: ${sfErr.message ?: "error"}",
            succeeded = false,
            networkCompleted = false
        )
    }
}

private fun MozillaSyncCoordinator.formatSwiftfoxResultNote(sfResult: SwiftfoxSyncResult.Success): String {
    val baseNote = when {
        sfResult.pulledCount == 0 && sfResult.pushedCount == 0 ->
            "Swiftfox client data up to date"
        else -> buildList {
            if (sfResult.pulledCount > 0) add("pulled ${sfResult.pulledCount}")
            if (sfResult.pushedCount > 0) add("pushed ${sfResult.pushedCount}")
        }.joinToString(" · ", prefix = "Swiftfox sync: ")
    }
    return if (sfResult.skippedOversizedCount > 0) {
        val itemLabel = if (sfResult.skippedOversizedCount == 1) "item" else "items"
        "$baseNote (${sfResult.skippedOversizedCount} oversized $itemLabel skipped)"
    } else {
        baseNote
    }
}

internal fun MozillaSyncCoordinator.mirrorZenPinnedUpdatedImpl(item: ZenPinnedItemEntity) {
    val tabId = ZenSpacesCodec.extractTabId(item.id, item.zenWorkspaceUuid) ?: return
    enqueueZenOpAndFlushAsync(
        ZenSpacesCodec.ZenPendingOp.UpdatePin(
            workspaceUuid = item.zenWorkspaceUuid,
            tabId = tabId,
            title = item.title,
            url = item.url,
            updatedAtMs = System.currentTimeMillis()
        )
    )
}

internal fun MozillaSyncCoordinator.mirrorZenPinnedDeletedImpl(item: ZenPinnedItemEntity) {
    val tabId = ZenSpacesCodec.extractTabId(item.id, item.zenWorkspaceUuid) ?: return
    enqueueZenOpAndFlushAsync(
        ZenSpacesCodec.ZenPendingOp.DeletePin(
            workspaceUuid = item.zenWorkspaceUuid,
            tabId = tabId,
            updatedAtMs = System.currentTimeMillis()
        )
    )
}

internal fun MozillaSyncCoordinator.mirrorZenPinnedReorderedImpl(workspaceUuid: String, orderedItems: List<ZenPinnedItemEntity>) {
    if (workspaceUuid.isBlank()) return
    val orderedTabIds = orderedItems.mapNotNull { item ->
        if (item.zenWorkspaceUuid != workspaceUuid) null
        else ZenSpacesCodec.extractTabId(item.id, workspaceUuid)
    }
    if (orderedTabIds.size < 2) return
    enqueueZenOpAndFlushAsync(
        ZenSpacesCodec.ZenPendingOp.ReorderPins(
            workspaceUuid = workspaceUuid,
            orderedTabIds = orderedTabIds,
            updatedAtMs = System.currentTimeMillis()
        )
    )
}

internal fun MozillaSyncCoordinator.onZenSpacesSyncEnabledChangedImpl(enabled: Boolean) {
    lastKnownZenSpacesSyncEnabled = enabled
    if (!enabled) {
        scope.launch(Dispatchers.IO) {
            zenPendingOpsStore.clear()
        }
    }
}

private fun MozillaSyncCoordinator.enqueueZenOpAndFlushAsync(op: ZenSpacesCodec.ZenPendingOp) {
    if (accountManager?.connectedAccount() == null || isSigningOut.get()) return
    if (!lastKnownZenSpacesSyncEnabled) return
    val gen = authGeneration.get()
    scope.launch(Dispatchers.IO) {
        val settings = prefs.settingsFlow.first()
        lastKnownZenSpacesSyncEnabled = settings.syncZenSpacesEnabled
        zenMutationMutex.withLock {
            if (!settings.syncZenSpacesEnabled) {
                zenPendingOpsStore.clear()
                return@withLock
            }
            if (authGeneration.get() != gen || isSigningOut.get() || !lastKnownZenSpacesSyncEnabled) {
                return@withLock
            }
            val account = accountManager?.connectedAccount() ?: return@withLock
            zenPendingOpsStore.enqueueBuffered(op)
            zenPendingOpsStore.persistPendingToDisk()
            val pendingOps = zenPendingOpsStore.snapshotPending()
            if (pendingOps.isEmpty()) return@withLock
            runCatching {
                val tokenInfo = account.getAccessToken(SCOPE_SYNC) ?: return@runCatching
                val tokenUrl = account.getTokenServerEndpointURL() ?: return@runCatching
                if (tokenInfo.key == null) return@runCatching
                val syncAuth = tokenInfo.asSyncAuthInfo(tokenUrl)
                zenClient.applyPendingMutations(
                    kid = syncAuth.kid,
                    fxaAccessToken = syncAuth.fxaAccessToken,
                    syncKeyBase64 = syncAuth.syncKey,
                    tokenServerUrl = syncAuth.tokenServerUrl,
                    ops = pendingOps
                ).getOrThrow()
                zenPendingOpsStore.removeApplied(pendingOps)
            }
        }
    }
}

// Live write-through helpers (no-op cleanly if signed out or corresponding engine disabled)

internal suspend fun MozillaSyncCoordinator.reconcileZenSnapshotIntoRoom(
    snapshot: ZenSpacesCodec.ZenSyncSnapshot
): Int {
    return db.withTransaction {
        val existingSpaces = db.spaceDao().getAll()
        val existingBySyncGuid = existingSpaces.filter { it.syncGuid != null }.associateBy { it.syncGuid!! }
        val existingById = existingSpaces.associateBy { it.id }

        val zenSpaceIdMap = mutableMapOf<String, String>()
        val syncedSpaceEntities = mutableListOf<SpaceEntity>()
        val seenSpaceSyncGuids = mutableSetOf<String>()

        snapshot.spaces.forEachIndexed { idx, zenSpace ->
            seenSpaceSyncGuids += zenSpace.uuid
            val prev = existingBySyncGuid[zenSpace.uuid] ?: existingById["zen_${zenSpace.uuid}"]
            val localId = prev?.id ?: "zen_${zenSpace.uuid}"
            zenSpaceIdMap[zenSpace.uuid] = localId
            val prevIconKey = prev?.iconKey
            val resolvedIconKey = if (CustomIconSpec.isExplicitCustomIcon(prevIconKey)) {
                prevIconKey!!
            } else {
                ZenSpacesCodec.mapZenIconToSwiftfoxKey(zenSpace.icon, zenSpace.name)
            }
            syncedSpaceEntities += SpaceEntity(
                id = localId,
                name = zenSpace.name,
                iconKey = resolvedIconKey,
                sortOrder = idx,
                createdAt = prev?.createdAt ?: System.currentTimeMillis(),
                syncGuid = zenSpace.uuid,
                themeColorHex = zenSpace.themeColorHex,
                zenContainerGuid = zenSpace.containerGuid
            )
        }

        val syncedSpaceIds = syncedSpaceEntities.mapTo(mutableSetOf()) { it.id }
        val localOnlySpaces = existingSpaces.filter { it.syncGuid == null && it.id !in syncedSpaceIds }

        if (syncedSpaceEntities.isNotEmpty()) {
            db.spaceDao().upsertAll(syncedSpaceEntities)
            // Keep local-only spaces sorted after Zen synced spaces
            val shiftedLocal = localOnlySpaces.mapIndexed { idx, sp ->
                sp.copy(sortOrder = syncedSpaceEntities.size + idx)
            }
            if (shiftedLocal.isNotEmpty()) db.spaceDao().upsertAll(shiftedLocal)
        }

        val ensuredDefaultSpace = if (syncedSpaceEntities.isEmpty() && localOnlySpaces.isEmpty()) {
            SpaceEntity(
                id = SwiftfoxDatabase.DEFAULT_SPACE_ID,
                name = "Personal",
                iconKey = "home",
                sortOrder = 0
            ).also { db.spaceDao().upsert(it) }
        } else {
            null
        }

        val fallbackSpaceId = syncedSpaceEntities.firstOrNull()?.id
            ?: localOnlySpaces.firstOrNull()?.id
            ?: ensuredDefaultSpace?.id
            ?: SwiftfoxDatabase.DEFAULT_SPACE_ID

        // Capture existing Zen Pinned items before deleting removed Spaces so bound tabs are also cleaned up
        val existingPinnedById = db.zenPinnedItemDao().getAll().associateBy { it.id }

        for (oldSynced in existingSpaces.filter { it.syncGuid != null && it.syncGuid !in seenSpaceSyncGuids }) {
            // Migrate open regular/pinned tabs out of removed synced Spaces so tabs are never orphaned
            db.tabDao().reassignSpace(oldSynced.id, fallbackSpaceId)
            db.zenPinnedItemDao().deleteBySpace(oldSynced.id)
            db.spaceDao().deleteById(oldSynced.id)
        }

        // Reconcile Zen Essentials
        val existingEssentials = db.essentialDao().getAll()
        val essBySyncGuid = existingEssentials.filter { it.syncGuid != null }.associateBy { it.syncGuid!! }
        val essById = existingEssentials.associateBy { it.id }
        val syncedEssentials = mutableListOf<EssentialEntity>()
        val seenEssSyncGuids = mutableSetOf<String>()

        var essIndex = 0
        for ((bucket, entries) in snapshot.essentialsByContainer) {
            for (entry in entries) {
                seenEssSyncGuids += entry.tabId
                val prev = essBySyncGuid[entry.tabId] ?: essById["zen_ess_${entry.tabId}"]
                val host = OmniboxEngine.extractHost(entry.url).ifBlank { entry.url }
                syncedEssentials += EssentialEntity(
                    id = prev?.id ?: "zen_ess_${entry.tabId}",
                    spaceId = null,
                    title = entry.title,
                    url = entry.url,
                    domain = host,
                    sortOrder = essIndex++,
                    syncGuid = entry.tabId,
                    zenContainerGuid = bucket,
                    customIcon = prev?.customIcon
                )
            }
        }
        val syncedEssIds = syncedEssentials.mapTo(mutableSetOf()) { it.id }
        val localOnlyEss = existingEssentials.filter { it.syncGuid == null && it.id !in syncedEssIds }
        if (syncedEssentials.isNotEmpty()) {
            db.essentialDao().upsertAll(syncedEssentials)
            val shiftedLocalEss = localOnlyEss.mapIndexed { idx, ess ->
                ess.copy(sortOrder = syncedEssentials.size + idx)
            }
            if (shiftedLocalEss.isNotEmpty()) db.essentialDao().upsertAll(shiftedLocalEss)
        }
        for (oldEss in existingEssentials.filter { it.syncGuid != null && it.syncGuid !in seenEssSyncGuids }) {
            db.tabDao().deleteByEssentialId(oldEss.id)
            db.essentialDao().deleteById(oldEss.id)
        }

        // Replace Zen Pinned items per space while preserving local custom icons
        val pinnedEntities = mutableListOf<ZenPinnedItemEntity>()
        for ((workspaceUuid, entries) in snapshot.pinnedBySpace) {
            val spaceId = zenSpaceIdMap[workspaceUuid] ?: continue
            entries.forEachIndexed { idx, entry ->
                val pinnedId = "${workspaceUuid}_${entry.tabId}"
                val prevPinned = existingPinnedById[pinnedId]
                pinnedEntities += ZenPinnedItemEntity(
                    id = pinnedId,
                    spaceId = spaceId,
                    zenWorkspaceUuid = workspaceUuid,
                    title = entry.title,
                    url = entry.url,
                    folderName = entry.folderName,
                    isPinned = entry.isPinned,
                    sortOrder = idx,
                    customIcon = prevPinned?.customIcon
                )
            }
        }
        val newPinnedIds = pinnedEntities.mapTo(mutableSetOf()) { it.id }
        existingPinnedById.keys
            .filterNot { it in newPinnedIds }
            .forEach { removedPinnedId ->
                db.tabDao().deleteByZenPinnedId(removedPinnedId)
            }
        db.zenPinnedItemDao().replaceAll(pinnedEntities)

        syncedSpaceEntities.size
    }
}

