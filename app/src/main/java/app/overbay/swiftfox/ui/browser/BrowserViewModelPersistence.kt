package app.overbay.swiftfox.ui.browser

import androidx.lifecycle.viewModelScope
import app.overbay.swiftfox.data.db.HistoryEntity
import app.overbay.swiftfox.data.db.SwiftfoxDatabase
import app.overbay.swiftfox.data.db.TabEntity
import app.overbay.swiftfox.data.prefs.AccentPreset
import app.overbay.swiftfox.data.prefs.AppIconBackgroundMode
import app.overbay.swiftfox.data.prefs.AppIconColorStyle
import app.overbay.swiftfox.data.prefs.TabAutoClearDuration
import app.overbay.swiftfox.data.prefs.ThemeMode
import app.overbay.swiftfox.engine.BackgroundMediaService
import app.overbay.swiftfox.engine.ExternalAppPrompt
import app.overbay.swiftfox.features.foldable.SiteModeResolver
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.features.zapper.ZapperUiState
import app.overbay.swiftfox.ui.tabs.PendingPinCloseTarget
import app.overbay.swiftfox.ui.tabs.WorkspacePinnedFolderLogic
import app.overbay.swiftfox.ui.tabs.WorkspaceTabResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext


internal fun BrowserViewModel.observePersistence() {
    viewModelScope.launch {
        prefs.settingsFlow.collectLatest { newSettings ->
            lastLoadedSettings = newSettings
            app.faviconRepository.allowExternalFaviconFallback = newSettings.allowExternalFaviconFallback
            val wasLoaded = _uiState.value.hasLoadedSettings
            val oldSettings = _uiState.value.settings
            val posture = _uiState.value.windowState.posture
            val activePostureSiteModeChanged =
                oldSettings.profileFor(posture).defaultSiteMode != newSettings.profileFor(posture).defaultSiteMode
            val webDarkChanged = !wasLoaded ||
                oldSettings.themeMode != newSettings.themeMode ||
                oldSettings.webDarkMode != newSettings.webDarkMode ||
                oldSettings.darkReaderAmoled != newSettings.darkReaderAmoled ||
                oldSettings.darkReaderBrightness != newSettings.darkReaderBrightness ||
                oldSettings.darkReaderContrast != newSettings.darkReaderContrast ||
                oldSettings.darkReaderSepia != newSettings.darkReaderSepia ||
                oldSettings.darkReaderSkipNativeDark != newSettings.darkReaderSkipNativeDark
            val thirdPartyCookiesChanged = oldSettings.blockThirdPartyCookies != newSettings.blockThirdPartyCookies
            val bgMediaChanged = oldSettings.backgroundMediaEnabled != newSettings.backgroundMediaEnabled
            val docStartPrefChanged = wasLoaded && (
                oldSettings.adblockEnabled != newSettings.adblockEnabled ||
                    oldSettings.adblockCosmeticEnabled != newSettings.adblockCosmeticEnabled ||
                    oldSettings.userscriptsEnabled != newSettings.userscriptsEnabled
                )
            val autoClearEnabledOrShortened = wasLoaded &&
                startupTabReconciliationDone.get() &&
                newSettings.tabAutoClearDuration != oldSettings.tabAutoClearDuration &&
                newSettings.tabAutoClearDuration.isMoreAggressiveThan(oldSettings.tabAutoClearDuration)
            val iconChanged = !wasLoaded ||
                oldSettings.themeMode != newSettings.themeMode ||
                oldSettings.accentPreset != newSettings.accentPreset ||
                oldSettings.appIconBackgroundMode != newSettings.appIconBackgroundMode ||
                oldSettings.appIconColorStyle != newSettings.appIconColorStyle ||
                oldSettings.appIconMatchAccent != newSettings.appIconMatchAccent

            _uiState.update { it.copy(settings = newSettings, hasLoadedSettings = true) }
            if (iconChanged) {
                syncLauncherIconIfLoaded()
            }
            if (!newSettings.backgroundMediaEnabled && oldSettings.backgroundMediaEnabled) {
                activeMediaTabId = null
                BackgroundMediaService.stop(app)
            }
            if (activePostureSiteModeChanged || webDarkChanged || thirdPartyCookiesChanged || bgMediaChanged) {
                syncAllWarmSessionsWithSettings(
                    reloadActiveOnSiteModeChange = activePostureSiteModeChanged,
                    updateSiteOverrides = activePostureSiteModeChanged || thirdPartyCookiesChanged,
                    updateWebDark = webDarkChanged,
                    updateBgMedia = bgMediaChanged
                )
            }
            if (docStartPrefChanged) {
                pool.clearAllDocumentStartScripts()
            }
            if (autoClearEnabledOrShortened) {
                runAutoClearStaleTabsIfNeeded()
            }
        }
    }

    viewModelScope.launch {
        app.adblockEngine.status.collectLatest { status ->
            _uiState.update { it.copy(adblockStatus = status) }
        }
    }

    viewModelScope.launch {
        db.filterListDao().observeAll().distinctUntilChanged().collectLatest { lists ->
            _filterLists.value = lists
        }
    }

    viewModelScope.launch {
        db.zappedRuleDao().observeAll().distinctUntilChanged().collectLatest { rules ->
            enabledZappedRulesByHost = rules
                .asSequence()
                .filter { it.enabled }
                .groupBy { OmniboxEngine.normalizeHost(it.host) }
            _zappedRules.value = rules
        }
    }

    viewModelScope.launch {
        db.userscriptDao().observeSummaries()
            .distinctUntilChanged()
            .map { summaries -> summaries.map { it.toMetadataEntity() } }
            .collectLatest { scripts ->
                _userscripts.value = scripts
                syncProactiveDocumentStartUserscripts()
            }
    }

    viewModelScope.launch {
        db.spaceDao().observeAll().distinctUntilChanged().collectLatest { dbSpaces ->
            if (dbSpaces.isNotEmpty()) {
                val dbIds = dbSpaces.mapTo(mutableSetOf()) { it.id }
                // Clear any optimistic newly created space once Room emits it
                dbIds.forEach { pendingCreatedSpaces.remove(it) }
                val mergedSpaces = if (pendingCreatedSpaces.isEmpty()) {
                    dbSpaces
                } else {
                    dbSpaces + pendingCreatedSpaces.values.filter { it.id !in dbIds }
                }
                val migratedToPersist = mutableListOf<BrowserTabUi>()
                _uiState.update { state ->
                    val validSpaceIds = mergedSpaces.mapTo(mutableSetOf()) { it.id }
                    val resolvedSpaceId = if (state.activeSpaceId in validSpaceIds) {
                        state.activeSpaceId
                    } else {
                        mergedSpaces.first().id
                    }
                    val hasOrphanedTab = state.tabs.any {
                        !it.isPrivate &&
                            !(it.isEssentialTab && it.spaceId == WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID) &&
                            it.spaceId !in validSpaceIds
                    }
                    val migratedTabs = if (hasOrphanedTab) {
                        state.tabs.map { tab ->
                            if (!tab.isPrivate &&
                                !(tab.isEssentialTab && tab.spaceId == WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID) &&
                                tab.spaceId !in validSpaceIds
                            ) {
                                tab.copy(spaceId = resolvedSpaceId).also { migratedToPersist += it }
                            } else {
                                tab
                            }
                        }
                    } else {
                        state.tabs
                    }
                    state.copy(
                        spaces = mergedSpaces,
                        activeSpaceId = resolvedSpaceId,
                        tabs = migratedTabs
                    )
                }
                migratedToPersist.forEach { persistTab(it) }
            }
        }
    }

    viewModelScope.launch {
        db.essentialDao().observeAll().distinctUntilChanged().collectLatest { dbEssentials ->
            val dbIds = dbEssentials.mapTo(mutableSetOf()) { it.id }
            dbIds.forEach { pendingCreatedEssentials.remove(it) }
            val mergedEssentials = if (pendingCreatedEssentials.isEmpty()) {
                dbEssentials
            } else {
                dbEssentials + pendingCreatedEssentials.values.filter { it.id !in dbIds }
            }
            _uiState.update { it.copy(essentials = mergedEssentials) }
            if (startupTabReconciliationDone.get()) {
                val validEssIds = mergedEssentials.mapTo(mutableSetOf()) { it.id }
                val orphaned = _uiState.value.tabs
                    .filter { it.essentialId != null && it.essentialId !in validEssIds }
                    .map { it.id }
                if (orphaned.isNotEmpty()) {
                    pruneOrphanedBoundTabs(orphaned)
                }
            }
        }
    }

    viewModelScope.launch {
        db.pinnedFolderDao().observeAll().distinctUntilChanged().collectLatest { dbFolders ->
            val dbIds = dbFolders.mapTo(mutableSetOf()) { it.id }
            dbIds.forEach { pendingCreatedPinnedFolders.remove(it) }
            val mergedFolders = if (pendingCreatedPinnedFolders.isEmpty()) {
                dbFolders
            } else {
                dbFolders + pendingCreatedPinnedFolders.values.filter { it.id !in dbIds }
            }
            _uiState.update { state ->
                val folderSpaceById = mergedFolders.associate { it.id to it.spaceId }
                val updatedTabs = if (startupTabReconciliationDone.get()) {
                    state.tabs.map { tab ->
                        val fId = tab.folderId
                        if (!tab.isPrivate && tab.isPinned && !tab.isBoundWorkspaceTab &&
                            fId != null && folderSpaceById[fId] != tab.spaceId
                        ) {
                            tab.copy(folderId = null)
                        } else {
                            tab
                        }
                    }
                } else {
                    state.tabs
                }
                state.copy(pinnedFolders = mergedFolders, tabs = updatedTabs)
            }
        }
    }

    viewModelScope.launch {
        db.bookmarkDao().observeAll().distinctUntilChanged().collectLatest { bookmarks ->
            _bookmarks.value = bookmarks
            val urlSet = if (bookmarks.isEmpty()) {
                emptySet()
            } else {
                bookmarks.mapTo(HashSet(bookmarks.size * 2)) { it.url }
            }
            if (_uiState.value.bookmarkedUrls != urlSet) {
                _uiState.update { it.copy(bookmarkedUrls = urlSet) }
            }
        }
    }

    viewModelScope.launch {
        db.historyDao().observeRecent(200).distinctUntilChanged().collectLatest { history ->
            _history.value = history
        }
    }

    viewModelScope.launch {
        db.downloadRecordDao().observeAll().distinctUntilChanged().collectLatest { downloads ->
            _downloads.value = downloads
        }
    }

    viewModelScope.launch {
        app.webAppRepository.observeAll().distinctUntilChanged().collectLatest { apps ->
            _webApps.value = apps
            val byUrl = apps.associateBy { it.startUrl }
            _uiState.update { state ->
                if (state.pwaCandidatesByTab.isEmpty()) return@update state
                var anyChanged = false
                val updatedCandidates = state.pwaCandidatesByTab.mapValues { (_, cand) ->
                    val matchedId = (byUrl[cand.startUrl] ?: byUrl[cand.pageUrl])?.id
                    if (cand.existingInstalledAppId != matchedId) {
                        anyChanged = true
                        cand.copy(existingInstalledAppId = matchedId)
                    } else {
                        cand
                    }
                }
                if (!anyChanged) return@update state
                state.copy(
                    pwaCandidatesByTab = updatedCandidates,
                    tabs = state.tabs.map { tab ->
                        val cand = updatedCandidates[tab.id]
                        val avail = cand != null && cand.isStandaloneCapable && cand.existingInstalledAppId == null
                        if (tab.isPwaInstallAvailable != avail) {
                            tab.copy(isPwaInstallAvailable = avail)
                        } else {
                            tab
                        }
                    }
                )
            }
        }
    }

    viewModelScope.launch {
        app.mozillaSyncCoordinator.status.collectLatest { syncSnapshot ->
            _uiState.update { it.copy(syncStatus = syncSnapshot) }
        }
    }

    viewModelScope.launch {
        app.mozillaSyncCoordinator.swiftfoxDataRevision.collect { rev ->
            if (rev > 0L) {
                pool.clearAllDocumentStartScripts()
                val active = _uiState.value.activeTab
                if (active != null && !active.isStartPage && active.displayHost.isNotBlank()) {
                    refreshZappedCssForHost(active.displayHost)
                }
                if (startupTabReconciliationDone.get()) {
                    reconcileSyncedPinnedTabsFromDb()
                }
            }
        }
    }

    viewModelScope.launch {
        db.syncedRemoteTabDao().observeAll().distinctUntilChanged().collectLatest { remoteTabs ->
            _syncedRemoteTabs.value = remoteTabs
        }
    }

    viewModelScope.launch {
        _uiState.map { state ->
            state.tabs.asSequence()
                .filter { !it.isPrivate && (it.isPinned || it.isBoundWorkspaceTab) }
                .mapTo(HashSet()) { it.id }
        }.distinctUntilChanged().collectLatest { pinnedIds ->
            pool.updatePinnedOrEssentialIds(pinnedIds)
        }
    }

    viewModelScope.launch {
        db.zenPinnedItemDao().observeAll().distinctUntilChanged().collectLatest { zenPinned ->
            _uiState.update { it.copy(zenPinnedItems = zenPinned) }
            if (startupTabReconciliationDone.get()) {
                val validZenIds = zenPinned.mapTo(mutableSetOf()) { it.id }
                val orphaned = _uiState.value.tabs
                    .filter { it.zenPinnedId != null && it.zenPinnedId !in validZenIds }
                    .map { it.id }
                if (orphaned.isNotEmpty()) {
                    pruneOrphanedBoundTabs(orphaned)
                }
            }
        }
    }

    viewModelScope.launch {
        db.siteOverrideDao().observeAll().distinctUntilChanged().collectLatest { overrides ->
            if (siteOverrideWrites.hasPendingWrites) return@collectLatest
            val newMap = overrides.associateBy { o -> OmniboxEngine.normalizeHost(o.host) }
            val oldMap = _uiState.value.siteOverrides
            if (oldMap != newMap) {
                _uiState.update { it.copy(siteOverrides = newMap) }
                syncGlobalPrepaintDarkScripts()
                refreshResolvedSiteModesForAllTabs(_uiState.value.activeProfile)
                val activeId = _uiState.value.activeTab?.id
                pool.markAllBackgroundWebDarkDirty(activeId)
                if (activeId != null) {
                    applyResolvedSettingsToTab(activeId, reloadIfModeChanged = false)
                }
            }
        }
    }

    viewModelScope.launch {
        prefs.migrateLegacyUnfoldedDesktopDefaultIfNeeded()
        prefs.migrateLegacyConfirmExitDefaultIfNeeded()
        val currentSettings = prefs.settingsFlow.first()
        if (lastLoadedSettings == null) {
            lastLoadedSettings = currentSettings
        }
        if (!currentSettings.hasClearedLegacyWebDarkOverrides) {
            val cleanupGen = siteOverrideWrites.beginWrite()
            siteOverrideWrites.runSerializedWrite(
                generation = cleanupGen,
                writeToDb = {
                    db.siteOverrideDao().clearAllWebDarkModeOverridesAndPrune()
                    prefs.setHasClearedLegacyWebDarkOverrides(true)
                },
                readSettledFromDb = {
                    db.siteOverrideDao().getAll()
                        .associateBy { o -> OmniboxEngine.normalizeHost(o.host) }
                },
                onSettled = { settled ->
                    if (_uiState.value.siteOverrides != settled) {
                        _uiState.update { it.copy(siteOverrides = settled) }
                        syncGlobalPrepaintDarkScripts()
                        refreshResolvedSiteModesForAllTabs(_uiState.value.activeProfile)
                    }
                }
            )
        }
        val initialOverrides = db.siteOverrideDao().getAll()
            .associateBy { o -> OmniboxEngine.normalizeHost(o.host) }
        val shouldSeed = !currentSettings.hasSeededDefaults
        db.seedDefaultsIfEmpty(seedInitialContent = shouldSeed)
        if (shouldSeed) {
            prefs.setHasSeededDefaults(true)
        }
        if (!synchronized(incomingIntentLock) { initialTabsLoaded }) {
            val swiftfoxRevBeforeInitialLoad = app.mozillaSyncCoordinator.swiftfoxDataRevision.value
            val initialEssIds = db.essentialDao().getAll().mapTo(mutableSetOf()) { it.id }
            val initialZenIds = db.zenPinnedItemDao().getAll().mapTo(mutableSetOf()) { it.id }
            val initialFolders = db.pinnedFolderDao().getAll()
            val rawSavedTabs = db.tabDao().getNormalTabs()
            val orphanedSavedIds = rawSavedTabs.filter { entity ->
                (entity.essentialId != null && entity.essentialId !in initialEssIds) ||
                    (entity.zenPinnedId != null && entity.zenPinnedId !in initialZenIds)
            }.map { it.id }
            if (orphanedSavedIds.isNotEmpty()) {
                tabDbMutex.withLock {
                    db.tabDao().deleteByIds(orphanedSavedIds)
                }
            }
            val orphanSet = orphanedSavedIds.toSet()
            val savedTabs = rawSavedTabs.filterNot { it.id in orphanSet }
            val existingInMemory = _uiState.value.tabs
            val hasQueuedIncoming = synchronized(incomingIntentLock) { pendingIncomingIntents.isNotEmpty() }
            if (savedTabs.isEmpty() && existingInMemory.isEmpty() && !hasQueuedIncoming) {
                _uiState.update { it.copy(pinnedFolders = initialFolders) }
                createTab(
                    url = OmniboxEngine.NEW_TAB_URL,
                    isPrivate = false,
                    spaceId = SwiftfoxDatabase.DEFAULT_SPACE_ID,
                    selectImmediately = true
                )
            } else if (savedTabs.isNotEmpty()) {
                val profile = currentSettings.profileFor(_uiState.value.windowState.posture)
                val initialFolderSpaceById = initialFolders.associate { it.id to it.spaceId }
                val restored = savedTabs.map { entity ->
                    val tabOverride = SiteModeResolver.parseOrNull(entity.siteModeOverride)
                    val host = OmniboxEngine.extractHost(entity.url)
                    val siteOverride = SiteModeResolver.parseOrNull(
                        initialOverrides[host]?.siteModeOverride
                    )
                    val validFolderId = entity.folderId?.takeIf {
                        entity.isPinned && initialFolderSpaceById[it] == entity.spaceId
                    }
                    BrowserTabUi(
                        id = entity.id,
                        spaceId = entity.spaceId,
                        title = entity.title,
                        url = entity.url,
                        isPrivate = false,
                        isPinned = entity.isPinned,
                        essentialId = entity.essentialId,
                        zenPinnedId = entity.zenPinnedId,
                        isUnloaded = entity.isUnloaded,
                        pinnedUrl = entity.pinnedUrl,
                        customIcon = entity.customIcon,
                        customTitle = entity.customTitle,
                        folderId = validFolderId,
                        sortOrder = entity.sortOrder,
                        openedFromExternalApp = entity.openedFromExternalApp && !entity.isPinned && entity.essentialId == null && entity.zenPinnedId == null,
                        siteModeOverride = tabOverride,
                        resolvedSiteMode = SiteModeResolver.resolve(tabOverride, siteOverride, profile),
                        lastAccessedAt = entity.lastAccessedAt
                    )
                }
                val restoredIds = restored.mapTo(mutableSetOf()) { it.id }
                val merged = restored + existingInMemory.filterNot { it.id in restoredIds }
                val first = existingInMemory.lastOrNull { !it.isUnloaded }
                    ?: restored.filter { !it.isUnloaded }.maxByOrNull { it.lastAccessedAt }
                val fallbackSpaceId = restored
                    .filter {
                        !it.isEssentialTab &&
                            !it.isUnloaded &&
                            it.spaceId != WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID
                    }
                    .maxByOrNull { it.lastAccessedAt }
                    ?.spaceId
                    ?: _uiState.value.spaces.firstOrNull()?.id
                    ?: SwiftfoxDatabase.DEFAULT_SPACE_ID
                if (first != null) {
                    val resolvedSpaceId = if (
                        !first.isEssentialTab &&
                        first.spaceId != WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID
                    ) {
                        first.spaceId
                    } else {
                        fallbackSpaceId
                    }
                    _uiState.update {
                        it.copy(
                            pinnedFolders = initialFolders,
                            tabs = merged,
                            activeTabId = first.id,
                            activeSpaceId = resolvedSpaceId
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            pinnedFolders = initialFolders,
                            tabs = merged,
                            activeSpaceId = fallbackSpaceId
                        )
                    }
                    val hasQueuedIncomingFallback = synchronized(incomingIntentLock) { pendingIncomingIntents.isNotEmpty() }
                    if (!hasQueuedIncomingFallback) {
                        createTab(
                            url = OmniboxEngine.NEW_TAB_URL,
                            isPrivate = false,
                            spaceId = fallbackSpaceId,
                            selectImmediately = true
                        )
                    }
                }
            }
            startupTabReconciliationDone.set(true)
            if (app.mozillaSyncCoordinator.swiftfoxDataRevision.value > swiftfoxRevBeforeInitialLoad) {
                reconcileSyncedPinnedTabsFromDb()
            }
            val queued = synchronized(incomingIntentLock) {
                initialTabsLoaded = true
                if (pendingIncomingIntents.isEmpty()) emptyList()
                else pendingIncomingIntents.toList().also { pendingIncomingIntents.clear() }
            }
            queued.forEach { incoming ->
                val resolvedUrl = incoming.url
                    ?: incoming.searchQuery?.let { OmniboxEngine.resolveInput(it, lastLoadedSettings ?: currentSettings) }
                    ?: return@forEach
                val previousActiveId = _uiState.value.activeTab?.takeIf { !it.isPrivate }?.id
                val created = createTab(
                    url = resolvedUrl,
                    isPrivate = false,
                    selectImmediately = true,
                    parentTabId = if (incoming.isExternalApp) previousActiveId else null,
                    dismissAllOverlays = true,
                    openedFromExternalApp = incoming.isExternalApp
                )
                if (incoming.isExternalApp) {
                    _uiState.update { it.copy(immediateExternalReturnTabId = created.id) }
                }
            }
            syncActiveTabProgressAndBlocked()
            runAutoClearStaleTabsIfNeeded()
            val liveNormalIds = _uiState.value.tabs.asSequence()
                .filter { !it.isPrivate }
                .mapTo(HashSet()) { it.id }
            pool.pruneDiskOrphans(liveNormalIds)
            app.mozillaSyncCoordinator.syncSwiftfoxAndZenOnForegroundIfDue()
        }
    }
}


internal fun BrowserViewModel.computeNormalTabOrderIndex(tabs: List<BrowserTabUi>, target: BrowserTabUi): Int {
    if (target.isBoundWorkspaceTab) return 0
    if (target.isPinned) {
        return WorkspacePinnedFolderLogic.computeLocalPinnedOrderIndex(
            _uiState.value.pinnedFolders,
            tabs,
            target
        )
    }
    return tabs
        .filter {
            !it.isPrivate &&
                !it.isBoundWorkspaceTab &&
                it.spaceId == target.spaceId &&
                !it.isPinned
        }
        .indexOfFirst { it.id == target.id }
        .coerceAtLeast(0)
}

internal fun BrowserViewModel.toTabEntity(tab: BrowserTabUi, sortOrder: Int): TabEntity = TabEntity(
    id = tab.id,
    spaceId = tab.spaceId,
    title = tab.title,
    url = tab.url,
    isPrivate = false,
    isPinned = tab.isPinned,
    siteModeOverride = tab.siteModeOverride?.name,
    lastAccessedAt = tab.lastAccessedAt,
    sortOrder = sortOrder,
    customIcon = tab.customIcon,
    customTitle = tab.customTitle,
    essentialId = tab.essentialId,
    zenPinnedId = tab.zenPinnedId,
    isUnloaded = tab.isUnloaded,
    pinnedUrl = tab.pinnedUrl,
    folderId = tab.folderId,
    openedFromExternalApp = tab.openedFromExternalApp
)

internal fun BrowserViewModel.persistTab(tab: BrowserTabUi, scheduleSwiftfoxPush: Boolean = false) {
    if (tab.isPrivate) return
    viewModelScope.launch {
        tabDbMutex.withLock {
            // Read latest live state under lock so superseded async writes never overwrite a reset/closed pin
            val latest = _uiState.value.tabs.firstOrNull { it.id == tab.id } ?: return@withLock
            if (latest.isPrivate) return@withLock
            val orderIdx = computeNormalTabOrderIndex(_uiState.value.tabs, latest)
            db.tabDao().upsert(toTabEntity(latest, orderIdx))
        }
        if (scheduleSwiftfoxPush) {
            app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        }
    }
}

internal fun BrowserViewModel.persistPinnedFolder(folderId: String, scheduleSwiftfoxPush: Boolean = false) {
    viewModelScope.launch {
        tabDbMutex.withLock {
            // Read latest live state under lock so superseded async writes never overwrite newer edits or resurrect deleted folders
            val latest = _uiState.value.pinnedFolders.firstOrNull { it.id == folderId } ?: return@withLock
            db.pinnedFolderDao().upsert(latest)
        }
        if (scheduleSwiftfoxPush) {
            app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        }
    }
}

internal fun BrowserViewModel.persistSpacePinnedState(
    spaceId: String,
    includeRegularTabs: Boolean,
    scheduleSwiftfoxPush: Boolean
) {
    viewModelScope.launch {
        tabDbMutex.withLock {
            val liveState = _uiState.value
            val liveFolders = liveState.pinnedFolders.filter { it.spaceId == spaceId }
            val spaceTabs = liveState.tabs.filter {
                !it.isPrivate && !it.isBoundWorkspaceTab && it.spaceId == spaceId
            }
            val pinnedEntities = spaceTabs.filter { it.isPinned }.map { tab ->
                toTabEntity(
                    tab,
                    WorkspacePinnedFolderLogic.computeLocalPinnedOrderIndex(
                        liveState.pinnedFolders,
                        liveState.tabs,
                        tab
                    )
                )
            }
            val regularEntities = if (includeRegularTabs) {
                spaceTabs.filter { !it.isPinned }.mapIndexed { idx, tab ->
                    toTabEntity(tab.copy(isUnloaded = false, pinnedUrl = null, folderId = null), idx)
                }
            } else {
                emptyList()
            }
            val liveTabs = pinnedEntities + regularEntities
            if (liveFolders.isEmpty() && liveTabs.isEmpty()) return@withLock
            if (liveFolders.isNotEmpty()) {
                db.pinnedFolderDao().upsertAll(liveFolders)
            }
            if (liveTabs.isNotEmpty()) {
                db.tabDao().upsertAll(liveTabs)
            }
        }
        if (scheduleSwiftfoxPush) {
            app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        }
    }
}

internal fun BrowserViewModel.persistTabsForSpace(spaceId: String, scheduleSwiftfoxPush: Boolean = false) {
    viewModelScope.launch {
        tabDbMutex.withLock {
            val liveState = _uiState.value
            val spaceTabs = liveState.tabs.filter {
                !it.isPrivate && !it.isBoundWorkspaceTab && it.spaceId == spaceId
            }
            val pinnedEntities = spaceTabs.filter { it.isPinned }.map { tab ->
                toTabEntity(
                    tab,
                    WorkspacePinnedFolderLogic.computeLocalPinnedOrderIndex(
                        liveState.pinnedFolders,
                        liveState.tabs,
                        tab
                    )
                )
            }
            val regularEntities = spaceTabs.filter { !it.isPinned }.mapIndexed { idx, tab ->
                toTabEntity(tab.copy(isUnloaded = false, pinnedUrl = null, folderId = null), idx)
            }
            val liveEntities = pinnedEntities + regularEntities
            if (liveEntities.isEmpty()) return@withLock
            db.tabDao().upsertAll(liveEntities)
        }
        if (scheduleSwiftfoxPush) {
            app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        }
    }
}


internal fun BrowserViewModel.recordHistory(url: String, title: String) {
    if (url == OmniboxEngine.NEW_TAB_URL ||
        (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true))
    ) {
        return
    }
    val canonicalUrl = OmniboxEngine.canonicalizeUrlSchemeAndHost(url)
    viewModelScope.launch {
        val existing = db.historyDao().findByUrl(canonicalUrl)
            ?: if (canonicalUrl != url) db.historyDao().findByUrl(url) else null
        val resolvedTitle = title
            .trim()
            .takeUnless { it.isEmpty() || it.equals("New Tab", ignoreCase = true) }
            ?: OmniboxEngine.extractHost(canonicalUrl).ifBlank { canonicalUrl }
        if (existing != null && existing.url != canonicalUrl) {
            db.historyDao().deleteByUrl(existing.url)
        }
        db.historyDao().upsert(
            HistoryEntity(
                url = canonicalUrl,
                title = resolvedTitle,
                visitCount = (existing?.visitCount ?: 0) + 1,
                lastVisitedAt = System.currentTimeMillis()
            )
        )
        app.mozillaSyncCoordinator.mirrorHistoryVisit(canonicalUrl, resolvedTitle)
    }
}

internal fun BrowserViewModel.maybeUpdateRecordedHistoryTitle(tabId: String, url: String, title: String) {
    val clean = title.trim()
    if (clean.isEmpty()) return
    if (url == OmniboxEngine.NEW_TAB_URL ||
        (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true))
    ) {
        return
    }
    if (lastRecordedHistoryTitleByTab[tabId] == clean) return
    lastRecordedHistoryTitleByTab[tabId] = clean
    val canonicalUrl = OmniboxEngine.canonicalizeUrlSchemeAndHost(url)
    viewModelScope.launch {
        val existing = db.historyDao().findByUrl(canonicalUrl)
            ?: (if (canonicalUrl != url) db.historyDao().findByUrl(url) else null)
            ?: return@launch
        if (existing.title != clean || existing.url != canonicalUrl) {
            if (existing.url != canonicalUrl) {
                db.historyDao().deleteByUrl(existing.url)
            }
            db.historyDao().upsert(existing.copy(url = canonicalUrl, title = clean))
            app.mozillaSyncCoordinator.mirrorHistoryTitleUpdated(canonicalUrl, clean)
        }
    }
}


internal suspend fun BrowserViewModel.reconcileSyncedPinnedTabsFromDb() {
    val (dbSpaces, dbFolders, dbPinnedTabs) = tabDbMutex.withLock {
        withContext(Dispatchers.IO) {
            val spaces = db.spaceDao().getAll()
            val folders = db.pinnedFolderDao().getAll()
            val pinned = db.tabDao().getNormalTabs().filter {
                !it.isPrivate && it.isPinned && it.essentialId == null && it.zenPinnedId == null
            }
            Triple(spaces, folders, pinned)
        }
    }

    val stateBefore = _uiState.value
    val result = WorkspaceTabResolver.reconcileSyncedPinnedTabs(
        currentTabs = stateBefore.tabs,
        dbPinnedTabs = dbPinnedTabs,
        siteOverrides = stateBefore.siteOverrides,
        postureProfile = stateBefore.activeProfile
    )
    if (result.mergedTabs == stateBefore.tabs &&
        result.removedTabIds.isEmpty() &&
        result.updatedHomeUrlTabs.isEmpty() &&
        dbFolders == stateBefore.pinnedFolders &&
        dbSpaces.isEmpty()
    ) {
        return
    }

    val removedSet = result.removedTabIds.toSet()
    val updatedHomeUrlSet = result.updatedHomeUrlTabs.mapTo(mutableSetOf()) { it.id }
    val sessionResetIds = removedSet + updatedHomeUrlSet
    val oldTabIcons = stateBefore.tabs.mapNotNull { it.customIcon }.distinct()
    val oldFolderIcons = stateBefore.pinnedFolders.mapNotNull { it.customIcon }.distinct()

    result.updatedHomeUrlTabs.forEach { updated ->
        pool.discardHibernatedState(updated.id)
    }
    sessionResetIds.forEach { tabId ->
        releaseTabSessionResources(tabId, wasActive = tabId == stateBefore.activeTabId)
    }
    if (sessionResetIds.isNotEmpty()) {
        _thumbnails.update { current -> current.copy(bitmaps = current.bitmaps - sessionResetIds) }
        if (activeMediaTabId in sessionResetIds ||
            stateBefore.tabs.any { it.id in sessionResetIds && it.isPlayingMedia }
        ) {
            handoffOrStopMediaService(
                activeMediaTabId ?: "",
                candidateTabs = result.mergedTabs.filter { !it.isUnloaded }
            )
        }
    }

    val wasActiveInvalidated = stateBefore.activeTabId != null && stateBefore.activeTabId in sessionResetIds
    val activeTabIdBefore = stateBefore.activeTabId
    var resolvedNextActiveId: String? = activeTabIdBefore
    var resolvedActiveSpaceId = stateBefore.activeSpaceId

    if (sessionResetIds.isNotEmpty() || wasActiveInvalidated) {
        cancelTabSecurityPrompts(tabIds = sessionResetIds, clearAll = wasActiveInvalidated)
    }

    _uiState.update { current ->
        val currentSpaceIds = current.spaces.mapTo(mutableSetOf()) { it.id }
        val mergedSpaces = if (dbSpaces.isEmpty()) {
            current.spaces
        } else {
            val dbSpaceIds = dbSpaces.mapTo(mutableSetOf()) { it.id }
            dbSpaces + current.spaces.filter { it.id in pendingCreatedSpaces.keys && it.id !in dbSpaceIds }
        }
        val dbFolderIds = dbFolders.mapTo(mutableSetOf()) { it.id }
        val mergedFolders = dbFolders + pendingCreatedPinnedFolders.values.filter { it.id !in dbFolderIds }
        val folderSpaceById = mergedFolders.associate { it.id to it.spaceId }
        val sanitizedMergedTabs = result.mergedTabs.map { tab ->
            val fId = tab.folderId
            if (!tab.isPrivate && tab.isPinned && !tab.isBoundWorkspaceTab &&
                fId != null && folderSpaceById[fId] != tab.spaceId
            ) {
                tab.copy(folderId = null)
            } else {
                tab
            }
        }
        val validSpaceIds = mergedSpaces.mapTo(mutableSetOf()) { it.id }
        val nextActiveSpaceId = if (current.activeSpaceId in validSpaceIds) {
            current.activeSpaceId
        } else {
            mergedSpaces.firstOrNull()?.id ?: current.activeSpaceId
        }
        resolvedActiveSpaceId = nextActiveSpaceId
        val nextActiveId = if (wasActiveInvalidated) {
            WorkspaceTabResolver.resolveFallbackTabId(
                remainingTabs = sanitizedMergedTabs,
                activeSpaceId = nextActiveSpaceId,
                isPrivateView = current.isPrivateView
            )
        } else {
            current.activeTabId
        }
        resolvedNextActiveId = nextActiveId
        current.copy(
            spaces = if (mergedSpaces != current.spaces && currentSpaceIds != mergedSpaces.mapTo(mutableSetOf()) { it.id }) {
                mergedSpaces
            } else {
                current.spaces
            },
            pinnedFolders = mergedFolders,
            activeSpaceId = nextActiveSpaceId,
            tabs = sanitizedMergedTabs,
            activeTabId = nextActiveId,
            pwaCandidatesByTab = if (sessionResetIds.isEmpty()) current.pwaCandidatesByTab else current.pwaCandidatesByTab - sessionResetIds,
            pendingPinCloseTarget = if (current.pendingPinCloseTarget?.tabId in sessionResetIds) null else current.pendingPinCloseTarget,
            zapper = if (wasActiveInvalidated) ZapperUiState() else current.zapper,
            readerArticle = if (wasActiveInvalidated) null else current.readerArticle,
            isReaderLoading = if (wasActiveInvalidated) false else current.isReaderLoading,
            findInPage = if (wasActiveInvalidated) FindInPageState() else current.findInPage,
            isShieldSheetOpen = if (wasActiveInvalidated) false else current.isShieldSheetOpen,
            isSiteRulesOpen = if (wasActiveInvalidated) false else current.isSiteRulesOpen,
            contextMenuHit = if (wasActiveInvalidated) null else current.contextMenuHit,
            installSheetCandidate = if (wasActiveInvalidated) null else current.installSheetCandidate,
            externalAppPrompt = if (current.externalAppPrompt?.tabId in sessionResetIds || wasActiveInvalidated) null else current.externalAppPrompt,
            httpsErrorPrompt = if (current.httpsErrorPrompt?.tabId in sessionResetIds || wasActiveInvalidated) null else current.httpsErrorPrompt,
            permissionPrompt = if (current.permissionPrompt?.tabId in sessionResetIds || wasActiveInvalidated) null else current.permissionPrompt,
            sslErrorPrompt = if (current.sslErrorPrompt?.tabId in sessionResetIds || wasActiveInvalidated) null else current.sslErrorPrompt,
            httpAuthPrompt = if (current.httpAuthPrompt?.tabId in sessionResetIds || wasActiveInvalidated) null else current.httpAuthPrompt,
            jsDialogPrompt = if (current.jsDialogPrompt?.tabId in sessionResetIds || wasActiveInvalidated) null else current.jsDialogPrompt
        )
    }

    oldTabIcons.forEach(::cleanupUnusedCustomImage)
    oldFolderIcons.forEach(::cleanupUnusedCustomImage)

    if (wasActiveInvalidated) {
        val nextActive = resolvedNextActiveId
        if (nextActive != null) {
            pool.setActiveTab(nextActive)
            syncActiveTabProgressAndBlocked(nextActive)
            applyResolvedSettingsToTab(nextActive, reloadIfModeChanged = true)
        } else if (!_uiState.value.isPrivateView) {
            createTab(
                spaceId = resolvedActiveSpaceId,
                isPrivate = false,
                selectImmediately = true,
                closeFoldedSidebar = false,
                closeTabSwitcher = false
            )
        }
    }
}

