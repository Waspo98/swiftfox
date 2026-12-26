package app.overbay.swiftfox.ui.browser

import androidx.lifecycle.viewModelScope
import app.overbay.swiftfox.data.db.EssentialEntity
import app.overbay.swiftfox.data.db.SpaceEntity
import app.overbay.swiftfox.data.db.SwiftfoxDatabase
import app.overbay.swiftfox.engine.ExternalAppPrompt
import app.overbay.swiftfox.features.icons.CustomIconSpec
import app.overbay.swiftfox.features.icons.FaviconRepository
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.features.zapper.ZapperUiState
import app.overbay.swiftfox.ui.tabs.PendingPinCloseTarget
import app.overbay.swiftfox.ui.tabs.PinnedTabKind
import app.overbay.swiftfox.ui.tabs.WorkspaceTabResolver
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.util.UUID


internal fun BrowserViewModel.switchStartPageSpaceImpl(spaceId: String) {
    val current = _uiState.value
    if (current.spaces.none { it.id == spaceId }) return
    if (!current.isPrivateView && current.activeSpaceId == spaceId) return
    omniboxHolder.cancelJobsAndClearSuggestions()
    _uiState.update {
        it.copy(
            isPrivateView = false,
            activeSpaceId = spaceId
        )
    }
}

internal fun BrowserViewModel.selectSpaceImpl(spaceId: String) {
    stopActiveZapperIfRunning()
    omniboxHolder.cancelJobsAndClearSuggestions()
    readerExtractJob?.cancel()
    readerExtractJob = null
    readerRequestCounter.incrementAndGet()
    val prevTabId = _uiState.value.activeTabId
    if (prevTabId != null) {
        touchTabLastAccessed(prevTabId)
        pool.getExisting(prevTabId)?.clearFindMatches()
    }
    val currentState = _uiState.value
    val spaceTabs = currentState.tabs.filter {
        !it.isPrivate && !it.isUnloaded && !it.isEssentialTab && it.spaceId == spaceId
    }
    if (spaceTabs.isNotEmpty()) {
        val nextTabId = spaceTabs.maxByOrNull { t -> t.lastAccessedAt }?.id ?: spaceTabs.first().id
        cancelTabSecurityPrompts(clearAll = true)
        _uiState.update {
            it.copy(
                isPrivateView = false,
                activeSpaceId = spaceId,
                activeTabId = nextTabId,
                isShieldSheetOpen = false,
                isSiteRulesOpen = false,
                contextMenuHit = null,
                installSheetCandidate = null,
                findInPage = FindInPageState(),
                zapper = ZapperUiState(),
                readerArticle = null,
                isReaderLoading = false,
                externalAppPrompt = null,
                httpsErrorPrompt = null,
                permissionPrompt = null,
                sslErrorPrompt = null,
                httpAuthPrompt = null,
                jsDialogPrompt = null,
                immediateExternalReturnTabId = null,
                isExitConfirmDialogVisible = false
            )
        }
        pool.setActiveTab(nextTabId)
        syncActiveTabProgressAndBlocked(nextTabId)
        applyResolvedSettingsToTab(nextTabId, reloadIfModeChanged = true)
    } else {
        val keepCurrentStartPage = WorkspaceTabResolver.shouldKeepStartPageOnSpaceSwitch(currentState, spaceId)
        cancelTabSecurityPrompts(clearAll = true)
        _uiState.update {
            it.copy(
                isPrivateView = false,
                activeSpaceId = spaceId,
                isShieldSheetOpen = false,
                isSiteRulesOpen = false,
                contextMenuHit = null,
                installSheetCandidate = null,
                findInPage = FindInPageState(),
                zapper = ZapperUiState(),
                readerArticle = null,
                isReaderLoading = false,
                externalAppPrompt = null,
                httpsErrorPrompt = null,
                permissionPrompt = null,
                sslErrorPrompt = null,
                httpAuthPrompt = null,
                jsDialogPrompt = null,
                immediateExternalReturnTabId = null,
                isExitConfirmDialogVisible = false
            )
        }
        if (!keepCurrentStartPage) {
            createTab(spaceId = spaceId, isPrivate = false, selectImmediately = true, closeFoldedSidebar = false)
        }
    }
}

internal fun BrowserViewModel.togglePrivateViewImpl(enabled: Boolean) {
    stopActiveZapperIfRunning()
    omniboxHolder.cancelJobsAndClearSuggestions()
    readerExtractJob?.cancel()
    readerExtractJob = null
    readerRequestCounter.incrementAndGet()
    val prevTabId = _uiState.value.activeTabId
    if (prevTabId != null) {
        touchTabLastAccessed(prevTabId)
        pool.getExisting(prevTabId)?.clearFindMatches()
    }
    if (enabled) {
        val privateTabs = _uiState.value.tabs.filter { it.isPrivate }
        if (privateTabs.isNotEmpty()) {
            val nextTabId = privateTabs.last().id
            cancelTabSecurityPrompts(clearAll = true)
            _uiState.update {
                it.copy(
                    isPrivateView = true,
                    activeTabId = nextTabId,
                    isShieldSheetOpen = false,
                    isSiteRulesOpen = false,
                    contextMenuHit = null,
                    installSheetCandidate = null,
                    findInPage = FindInPageState(),
                    zapper = ZapperUiState(),
                    readerArticle = null,
                    isReaderLoading = false,
                    externalAppPrompt = null,
                    httpsErrorPrompt = null,
                    permissionPrompt = null,
                    sslErrorPrompt = null,
                    httpAuthPrompt = null,
                    jsDialogPrompt = null,
                    immediateExternalReturnTabId = null,
                    isExitConfirmDialogVisible = false
                )
            }
            pool.setActiveTab(nextTabId)
            syncActiveTabProgressAndBlocked(nextTabId)
            applyResolvedSettingsToTab(nextTabId, reloadIfModeChanged = true)
        } else {
            createTab(isPrivate = true, selectImmediately = true, closeFoldedSidebar = false)
        }
    } else {
        val validSpaceId = _uiState.value.spaces
            .firstOrNull { it.id == _uiState.value.activeSpaceId }?.id
            ?: _uiState.value.spaces.firstOrNull()?.id
            ?: SwiftfoxDatabase.DEFAULT_SPACE_ID
        selectSpace(validSpaceId)
    }
}

internal fun BrowserViewModel.createSpaceImpl(name: String, iconKey: String) {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return
    val id = "space_${UUID.randomUUID().toString().take(8)}"
    val space = SpaceEntity(
        id = id,
        name = trimmed,
        iconKey = iconKey,
        sortOrder = _uiState.value.spaces.size
    )
    pendingCreatedSpaces[id] = space
    _uiState.update { current ->
        if (current.spaces.any { it.id == id }) current
        else current.copy(spaces = current.spaces + space)
    }
    viewModelScope.launch {
        db.spaceDao().upsert(space)
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
    }
    selectSpace(id)
}

internal fun BrowserViewModel.deleteSpaceImpl(spaceId: String) {
    if (_uiState.value.spaces.size <= 1) return
    val spaceToDelete = _uiState.value.spaces.firstOrNull { it.id == spaceId } ?: return
    val fallback = _uiState.value.spaces.first { it.id != spaceId }
    val wasViewingDeletedSpace = !_uiState.value.isPrivateView && _uiState.value.activeSpaceId == spaceId
    val wasActiveSpacePointer = _uiState.value.activeSpaceId == spaceId
    val affectedTabs = _uiState.value.tabs.filter { !it.isPrivate && it.spaceId == spaceId }
    val affectedIds = affectedTabs.mapTo(mutableSetOf()) { it.id }
    val wasActiveTabRemoved = _uiState.value.activeTabId in affectedIds
    affectedTabs.forEach { tab ->
        pool.remove(tab.id)
        app.userscriptBridge.cancelCallsForTab(tab.id)
        progressByTab.remove(tab.id)
        blockedCountByTab.remove(tab.id)
        lastRecordedHistoryUrlByTab.remove(tab.id)
        lastRecordedHistoryTitleByTab.remove(tab.id)
        pendingProgrammaticHttpsUpgrades.remove(tab.id)
        cosmeticExceptionsByTab.remove(tab.id)
        spaCheckJobByTab.remove(tab.id)?.cancel()
        pageStartedInjectJobByTab.remove(tab.id)?.cancel()
        pageFinishedInjectJobByTab.remove(tab.id)?.cancel()
        loadErrorDiagJobByTab.remove(tab.id)?.cancel()
    }
    val remainingAfter = _uiState.value.tabs.filterNot { !it.isPrivate && it.spaceId == spaceId }
    if (activeMediaTabId in affectedIds) {
        handoffOrStopMediaService(activeMediaTabId ?: "", candidateTabs = remainingAfter)
    }
    cancelTabSecurityPrompts(
        tabIds = affectedIds,
        clearAll = wasViewingDeletedSpace || wasActiveTabRemoved
    )
    _thumbnails.update { current ->
        current.copy(bitmaps = current.bitmaps - affectedIds)
    }
    pendingCreatedSpaces.remove(spaceId)
    val affectedFolders = _uiState.value.pinnedFolders.filter { it.spaceId == spaceId }
    affectedFolders.forEach { pendingCreatedPinnedFolders.remove(it.id) }
    val affectedFolderIcons = affectedFolders.mapNotNull { it.customIcon }
    val affectedZenPinnedIcons = _uiState.value.zenPinnedItems
        .filter { it.spaceId == spaceId }
        .mapNotNull { it.customIcon }
    val affectedTabIcons = affectedTabs.mapNotNull { it.customIcon }
    _uiState.update { state ->
        val nextActiveSpaceId = if (wasActiveSpacePointer) fallback.id else state.activeSpaceId
        val nextActiveTabId = if (!wasViewingDeletedSpace && state.activeTabId in affectedIds) {
            WorkspaceTabResolver.resolveFallbackTabId(
                remainingTabs = remainingAfter,
                activeSpaceId = nextActiveSpaceId,
                isPrivateView = state.isPrivateView
            )
        } else {
            state.activeTabId
        }
        state.copy(
            spaces = state.spaces.filterNot { it.id == spaceId },
            activeSpaceId = nextActiveSpaceId,
            activeTabId = nextActiveTabId,
            pinnedFolders = state.pinnedFolders.filterNot { it.spaceId == spaceId },
            tabs = remainingAfter,
            pwaCandidatesByTab = state.pwaCandidatesByTab - affectedIds,
            zenPinnedItems = state.zenPinnedItems.filterNot { it.spaceId == spaceId },
            externalAppPrompt = if (wasViewingDeletedSpace || wasActiveTabRemoved || state.externalAppPrompt?.tabId in affectedIds) null else state.externalAppPrompt,
            httpsErrorPrompt = if (wasViewingDeletedSpace || wasActiveTabRemoved || state.httpsErrorPrompt?.tabId in affectedIds) null else state.httpsErrorPrompt,
            permissionPrompt = if (wasViewingDeletedSpace || wasActiveTabRemoved || state.permissionPrompt?.tabId in affectedIds) null else state.permissionPrompt,
            sslErrorPrompt = if (wasViewingDeletedSpace || wasActiveTabRemoved || state.sslErrorPrompt?.tabId in affectedIds) null else state.sslErrorPrompt,
            httpAuthPrompt = if (wasViewingDeletedSpace || wasActiveTabRemoved || state.httpAuthPrompt?.tabId in affectedIds) null else state.httpAuthPrompt,
            jsDialogPrompt = if (wasViewingDeletedSpace || wasActiveTabRemoved || state.jsDialogPrompt?.tabId in affectedIds) null else state.jsDialogPrompt,
            isShieldSheetOpen = if (wasViewingDeletedSpace || wasActiveTabRemoved) false else state.isShieldSheetOpen,
            isSiteRulesOpen = if (wasViewingDeletedSpace || wasActiveTabRemoved) false else state.isSiteRulesOpen,
            contextMenuHit = if (wasViewingDeletedSpace || wasActiveTabRemoved) null else state.contextMenuHit,
            installSheetCandidate = if (wasViewingDeletedSpace || wasActiveTabRemoved) null else state.installSheetCandidate
        )
    }
    val shouldPushDelete = spaceToDelete.syncGuid.isNullOrBlank() ||
        affectedFolders.isNotEmpty() ||
        affectedTabs.any { it.isPinned && !it.isBoundWorkspaceTab }
    viewModelScope.launch {
        tabDbMutex.withLock {
            db.tabDao().deleteBySpace(spaceId)
            db.pinnedFolderDao().deleteBySpace(spaceId)
            db.zenPinnedItemDao().deleteBySpace(spaceId)
            db.spaceDao().deleteById(spaceId)
        }
        if (shouldPushDelete) {
            app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        }
    }
    if (wasViewingDeletedSpace) {
        selectSpace(fallback.id)
    } else if (wasActiveTabRemoved) {
        val nextTabId = _uiState.value.activeTabId
        val nextSpaceId = _uiState.value.activeSpaceId
        if (nextTabId != null) {
            pool.setActiveTab(nextTabId)
            syncActiveTabProgressAndBlocked(nextTabId)
            applyResolvedSettingsToTab(nextTabId, reloadIfModeChanged = true)
        } else {
            createTab(
                url = OmniboxEngine.NEW_TAB_URL,
                isPrivate = _uiState.value.isPrivateView,
                spaceId = nextSpaceId,
                selectImmediately = true
            )
        }
    }
    showSnackbar("Deleted Space \"${spaceToDelete.name}\"")
    cleanupUnusedCustomImage(spaceToDelete.iconKey)
    affectedFolderIcons.forEach(::cleanupUnusedCustomImage)
    affectedTabIcons.forEach(::cleanupUnusedCustomImage)
    affectedZenPinnedIcons.forEach(::cleanupUnusedCustomImage)
}

internal fun BrowserViewModel.renameSpaceImpl(spaceId: String, newName: String) {
    val trimmed = newName.trim()
    if (trimmed.isEmpty()) return
    val existing = _uiState.value.spaces.firstOrNull { it.id == spaceId } ?: return
    val updated = existing.copy(name = trimmed)
    _uiState.update { state ->
        state.copy(spaces = state.spaces.map { if (it.id == spaceId) updated else it })
    }
    viewModelScope.launch {
        db.spaceDao().upsert(updated)
        if (updated.syncGuid.isNullOrBlank()) {
            app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        }
    }
    showSnackbar("Renamed Space to \"$trimmed\"")
}

internal fun BrowserViewModel.setSpaceIconImpl(spaceId: String, iconKey: String) {
    val existing = _uiState.value.spaces.firstOrNull { it.id == spaceId } ?: return
    val oldIcon = existing.iconKey
    val nextKey = CustomIconSpec.parse(iconKey).encodeExplicit() ?: "${CustomIconSpec.ICON_PREFIX}layers"
    val updated = existing.copy(iconKey = nextKey)
    _uiState.update { state ->
        state.copy(spaces = state.spaces.map { if (it.id == spaceId) updated else it })
    }
    viewModelScope.launch {
        db.spaceDao().upsert(updated)
        if (updated.syncGuid.isNullOrBlank()) {
            app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        }
    }
    if (oldIcon != nextKey) cleanupUnusedCustomImage(oldIcon)
}

internal fun BrowserViewModel.reorderSpacesImpl(orderedIds: List<String>) {
    if (orderedIds.isEmpty()) return
    val current = _uiState.value.spaces
    val byId = current.associateBy { it.id }
    val seen = mutableSetOf<String>()
    val reordered = buildList {
        for (id in orderedIds) {
            val space = byId[id]
            if (space != null && seen.add(id)) add(space)
        }
        for (space in current) {
            if (seen.add(space.id)) add(space)
        }
    }.mapIndexed { idx, space -> space.copy(sortOrder = idx) }

    _uiState.update { it.copy(spaces = reordered) }
    viewModelScope.launch {
        db.spaceDao().upsertAll(reordered)
        if (reordered.any { it.syncGuid.isNullOrBlank() }) {
            app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        }
    }
}

internal fun BrowserViewModel.addEssentialImpl(title: String, rawUrl: String, customIcon: String? = null) {
    val resolved = OmniboxEngine.resolveInput(rawUrl, _uiState.value.settings)
    val host = OmniboxEngine.extractHost(resolved)
    val essential = EssentialEntity(
        id = "ess_${UUID.randomUUID().toString().take(8)}",
        title = title.trim().ifBlank { host.ifBlank { "Site" } },
        url = resolved,
        domain = host.ifBlank { resolved },
        sortOrder = _uiState.value.essentials.size,
        customIcon = customIcon
    )
    pendingCreatedEssentials[essential.id] = essential
    _uiState.update { state ->
        if (state.essentials.any { it.id == essential.id }) state else state.copy(essentials = state.essentials + essential)
    }
    viewModelScope.launch {
        db.essentialDao().upsert(essential)
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        showSnackbar("Pinned ${essential.title} to Essentials")
    }
}

internal fun BrowserViewModel.updateEssentialImpl(id: String, title: String, rawUrl: String) {
    val existing = _uiState.value.essentials.firstOrNull { it.id == id } ?: return
    val resolved = OmniboxEngine.resolveInput(rawUrl, _uiState.value.settings)
    val urlChanged = !resolved.equals(existing.url, ignoreCase = false)
    val host = OmniboxEngine.extractHost(resolved)
    val updated = existing.copy(
        title = title.trim().ifBlank { host.ifBlank { existing.title } },
        url = resolved,
        domain = host.ifBlank { resolved }
    )
    val boundTab = _uiState.value.tabForEssential(id)
    _uiState.update { state ->
        state.copy(
            essentials = state.essentials.map { if (it.id == id) updated else it },
            tabs = if (boundTab != null) {
                state.tabs.map { tab ->
                    if (tab.id == boundTab.id) {
                        tab.copy(
                            customTitle = updated.title,
                            pinnedUrl = updated.url,
                            url = if (urlChanged) updated.url else tab.url,
                            title = if (urlChanged) updated.title else tab.title
                        )
                    } else {
                        tab
                    }
                }
            } else {
                state.tabs
            }
        )
    }
    if (boundTab != null) {
        if (urlChanged) {
            pool.discardHibernatedState(boundTab.id)
            val existingSession = pool.getExisting(boundTab.id)
            if (existingSession != null && !existingSession.isDestroyed) {
                val effective = resolveHttpsOnlyForProgrammaticLoad(boundTab.id, updated.url, existingSession)
                existingSession.loadUrl(effective)
            }
        }
        _uiState.value.tabs.firstOrNull { it.id == boundTab.id }?.let { persistTab(it) }
    }
    viewModelScope.launch {
        db.essentialDao().upsert(updated)
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
    }
    showSnackbar("Updated ${updated.title}")
}

internal fun BrowserViewModel.setEssentialCustomIconImpl(id: String, customIcon: String?) {
    val existing = _uiState.value.essentials.firstOrNull { it.id == id } ?: return
    val oldIcon = existing.customIcon
    val updated = existing.copy(customIcon = customIcon)
    val boundTab = _uiState.value.tabForEssential(id)
    _uiState.update { state ->
        state.copy(
            essentials = state.essentials.map { if (it.id == id) updated else it },
            tabs = if (boundTab != null) {
                state.tabs.map { if (it.id == boundTab.id) it.copy(customIcon = customIcon) else it }
            } else {
                state.tabs
            }
        )
    }
    if (boundTab != null) {
        _uiState.value.tabs.firstOrNull { it.id == boundTab.id }?.let { persistTab(it) }
    }
    viewModelScope.launch {
        db.essentialDao().upsert(updated)
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
    }
    if (oldIcon != customIcon) cleanupUnusedCustomImage(oldIcon)
}

internal fun BrowserViewModel.reorderEssentialsImpl(orderedIds: List<String>) {
    if (orderedIds.isEmpty()) return
    val current = _uiState.value.essentials
    val byId = current.associateBy { it.id }
    val targetSet = orderedIds.toSet()
    val orderedSubset = orderedIds.mapNotNull { byId[it] }
    if (orderedSubset.isEmpty()) return

    // Place reordered visible essentials back into the slots they occupied so hidden container essentials keep relative order
    var subsetCursor = 0
    val merged = current.map { ess ->
        if (ess.id in targetSet && subsetCursor < orderedSubset.size) {
            orderedSubset[subsetCursor++]
        } else {
            ess
        }
    }.mapIndexed { idx, ess -> ess.copy(sortOrder = idx) }

    _uiState.update { it.copy(essentials = merged) }
    viewModelScope.launch {
        db.essentialDao().upsertAll(merged)
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
    }
}

internal fun BrowserViewModel.removeEssentialImpl(id: String) {
    val existing = _uiState.value.essentials.firstOrNull { it.id == id }
    val boundTab = _uiState.value.tabForEssential(id)
    pendingCreatedEssentials.remove(id)
    if (boundTab != null) {
        closePinnedOrBoundTab(boundTab.id, showClosedSnackbar = false)
    }
    _uiState.update { state ->
        state.copy(essentials = state.essentials.filterNot { it.id == id })
    }
    viewModelScope.launch {
        tabDbMutex.withLock {
            db.tabDao().deleteByEssentialId(id)
        }
        db.essentialDao().deleteById(id)
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
    }
    cleanupUnusedCustomImage(existing?.customIcon)
}

internal fun BrowserViewModel.activateEssentialImpl(essentialId: String) {
    val state = _uiState.value
    val essential = state.essentials.firstOrNull { it.id == essentialId } ?: return
    val existing = state.tabForEssential(essentialId)
    if (existing == null) {
        val targetSpaceId = WorkspaceTabResolver.resolveEssentialSpaceId(
            essential = essential,
            spaces = state.spaces,
            activeSpaceId = state.activeSpaceId,
            settings = state.settings,
            allEssentials = state.essentials
        )
        createTab(
            url = essential.url,
            isPrivate = false,
            spaceId = targetSpaceId,
            selectImmediately = true,
            closeFoldedSidebar = true,
            dismissAllOverlays = true,
            customIcon = essential.customIcon,
            customTitle = essential.title,
            essentialId = essential.id,
            pinnedUrl = essential.url
        )
    } else if (state.activeTabId == existing.id && !state.isPrivateView) {
        requestClosePinnedOrBoundTab(existing.id, essential.title, PinnedTabKind.ESSENTIAL)
    } else {
        selectTab(existing.id)
    }
}

internal fun BrowserViewModel.closeEssentialTabImpl(essentialId: String) {
    val boundTab = _uiState.value.tabForEssential(essentialId) ?: return
    closePinnedOrBoundTab(boundTab.id)
}

internal fun BrowserViewModel.resetEssentialTabImpl(essentialId: String) {
    val essential = _uiState.value.essentials.firstOrNull { it.id == essentialId } ?: return
    val boundTab = _uiState.value.tabForEssential(essentialId) ?: return
    navigateBoundTabToUrl(boundTab.id, essential.url)
}

internal fun BrowserViewModel.activateZenPinnedImpl(zenPinnedId: String) {
    val state = _uiState.value
    val item = state.zenPinnedItems.firstOrNull { it.id == zenPinnedId } ?: return
    val existing = state.tabForZenPinned(zenPinnedId)
    if (existing == null) {
        createTab(
            url = item.url,
            isPrivate = false,
            spaceId = item.spaceId,
            selectImmediately = true,
            closeFoldedSidebar = true,
            dismissAllOverlays = true,
            customIcon = item.customIcon,
            customTitle = item.title,
            zenPinnedId = item.id,
            pinnedUrl = item.url
        )
    } else if (state.activeTabId == existing.id && !state.isPrivateView) {
        requestClosePinnedOrBoundTab(existing.id, item.title, PinnedTabKind.ZEN_PINNED)
    } else {
        selectTab(existing.id)
    }
}

internal fun BrowserViewModel.closeZenPinnedTabImpl(zenPinnedId: String) {
    val boundTab = _uiState.value.tabForZenPinned(zenPinnedId) ?: return
    closePinnedOrBoundTab(boundTab.id)
}

internal fun BrowserViewModel.resetZenPinnedTabImpl(zenPinnedId: String) {
    val item = _uiState.value.zenPinnedItems.firstOrNull { it.id == zenPinnedId } ?: return
    val boundTab = _uiState.value.tabForZenPinned(zenPinnedId) ?: return
    navigateBoundTabToUrl(boundTab.id, item.url)
}

internal fun BrowserViewModel.activatePinnedTabImpl(tabId: String) {
    val state = _uiState.value
    val target = state.tabs.firstOrNull { it.id == tabId } ?: return
    if (!target.isPinned || target.isPrivate || target.isBoundWorkspaceTab) {
        selectTab(tabId)
        return
    }
    when {
        target.isUnloaded -> selectTab(tabId)
        state.activeTabId == tabId && !state.isPrivateView -> {
            requestClosePinnedOrBoundTab(target.id, target.displayTitle, PinnedTabKind.PINNED_TAB)
        }
        else -> selectTab(tabId)
    }
}

internal fun BrowserViewModel.unloadPinnedTabImpl(tabId: String) {
    val target = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
    if (!target.isPinned || target.isPrivate || target.isUnloaded) return
    closePinnedOrBoundTab(tabId)
}

internal fun BrowserViewModel.resetPinnedTabImpl(tabId: String) {
    val target = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
    val homeUrl = target.pinnedUrl?.takeIf { it.isNotBlank() } ?: return
    navigateBoundTabToUrl(tabId, homeUrl)
}

internal fun BrowserViewModel.requestClosePinnedOrBoundTab(tabId: String, title: String, kind: PinnedTabKind) {
    if (_uiState.value.settings.confirmClosePinnedOnSecondTap) {
        _uiState.update {
            it.copy(pendingPinCloseTarget = PendingPinCloseTarget(tabId = tabId, title = title, kind = kind))
        }
    } else {
        closePinnedOrBoundTab(tabId)
    }
}

internal fun BrowserViewModel.confirmClosePendingPinTabImpl(dontShowAgain: Boolean) {
    val pending = _uiState.value.pendingPinCloseTarget ?: return
    _uiState.update { it.copy(pendingPinCloseTarget = null) }
    if (dontShowAgain) {
        setConfirmClosePinnedOnSecondTap(false)
    }
    closePinnedOrBoundTab(pending.tabId)
}

internal fun BrowserViewModel.dismissPendingPinCloseImpl() {
    _uiState.update { it.copy(pendingPinCloseTarget = null) }
}


internal fun BrowserViewModel.closeAllLoadedEssentialsAndPinsImpl() {
    val state = _uiState.value
    val targets = WorkspaceTabResolver.collectLoadedEssentialsAndPinsInScope(state)
    if (targets.isEmpty()) return
    val targetIds = targets.mapTo(mutableSetOf()) { it.id }
    val boundIdsToDelete = targets.filter { it.isBoundWorkspaceTab }.map { it.id }
    val wasActiveClosed = state.activeTabId in targetIds

    targets.forEach { tab ->
        releaseTabSessionResources(tab.id, wasActive = tab.id == state.activeTabId)
    }
    _thumbnails.update { current -> current.copy(bitmaps = current.bitmaps - targetIds) }

    val unloadedLocals = mutableListOf<BrowserTabUi>()
    val updatedTabs = buildList {
        for (tab in state.tabs) {
            if (tab.id !in targetIds) {
                add(tab)
            } else if (!tab.isBoundWorkspaceTab && tab.isPinned) {
                val unloaded = WorkspaceTabResolver.toUnloadedPinnedTab(tab)
                unloadedLocals += unloaded
                add(unloaded)
            }
        }
    }

    if (activeMediaTabId in targetIds || targets.any { it.isPlayingMedia }) {
        handoffOrStopMediaService(activeMediaTabId ?: "", candidateTabs = updatedTabs.filter { !it.isUnloaded })
    }

    val nextActiveId = if (wasActiveClosed) {
        WorkspaceTabResolver.resolveFallbackTabId(
            remainingTabs = updatedTabs,
            activeSpaceId = state.activeSpaceId,
            isPrivateView = false
        )
    } else {
        state.activeTabId
    }

    val prevAutoClearedIcons = _uiState.value.recentlyAutoClearedTabs?.allCustomIcons.orEmpty()
    val count = targets.size
    cancelTabSecurityPrompts(tabIds = targetIds, clearAll = wasActiveClosed)
    _uiState.update { current ->
        current.copy(
            tabs = updatedTabs,
            activeTabId = nextActiveId,
            pwaCandidatesByTab = current.pwaCandidatesByTab - targetIds,
            pendingPinCloseTarget = if (current.pendingPinCloseTarget?.tabId in targetIds) null else current.pendingPinCloseTarget,
            recentlyClosedTab = null,
            recentlyAutoClearedTabs = null,
            snackbarMessage = "Closed $count loaded ${if (count == 1) "tab" else "tabs"}",
            snackbarId = snackbarCounter.incrementAndGet(),
            zapper = if (wasActiveClosed) ZapperUiState() else current.zapper,
            readerArticle = if (wasActiveClosed) null else current.readerArticle,
            isReaderLoading = if (wasActiveClosed) false else current.isReaderLoading,
            findInPage = if (wasActiveClosed) FindInPageState() else current.findInPage,
            isShieldSheetOpen = if (wasActiveClosed) false else current.isShieldSheetOpen,
            isSiteRulesOpen = if (wasActiveClosed) false else current.isSiteRulesOpen,
            contextMenuHit = if (wasActiveClosed) null else current.contextMenuHit,
            installSheetCandidate = if (wasActiveClosed) null else current.installSheetCandidate,
            externalAppPrompt = if (current.externalAppPrompt?.tabId in targetIds || wasActiveClosed) null else current.externalAppPrompt,
            httpsErrorPrompt = if (current.httpsErrorPrompt?.tabId in targetIds || wasActiveClosed) null else current.httpsErrorPrompt,
            permissionPrompt = if (current.permissionPrompt?.tabId in targetIds || wasActiveClosed) null else current.permissionPrompt,
            sslErrorPrompt = if (current.sslErrorPrompt?.tabId in targetIds || wasActiveClosed) null else current.sslErrorPrompt,
            httpAuthPrompt = if (current.httpAuthPrompt?.tabId in targetIds || wasActiveClosed) null else current.httpAuthPrompt,
            jsDialogPrompt = if (current.jsDialogPrompt?.tabId in targetIds || wasActiveClosed) null else current.jsDialogPrompt
        )
    }

    if (boundIdsToDelete.isNotEmpty()) {
        viewModelScope.launch {
            tabDbMutex.withLock {
                db.tabDao().deleteByIds(boundIdsToDelete)
            }
        }
    }
    unloadedLocals.forEach { persistTab(it) }
    prevAutoClearedIcons.forEach(::cleanupUnusedCustomImage)

    if (wasActiveClosed) {
        if (nextActiveId != null) {
            pool.setActiveTab(nextActiveId)
            syncActiveTabProgressAndBlocked(nextActiveId)
            applyResolvedSettingsToTab(nextActiveId, reloadIfModeChanged = true)
        } else {
            createTab(
                spaceId = state.activeSpaceId,
                isPrivate = false,
                selectImmediately = true,
                closeFoldedSidebar = false,
                closeTabSwitcher = false
            )
        }
    }
}

internal fun BrowserViewModel.closeAllOpenTabsInActiveSpaceImpl() {
    val state = _uiState.value
    val targets = if (state.isPrivateView) {
        state.tabs.filter { it.isPrivate }
    } else {
        state.visibleRegularTabs
    }
    if (targets.isEmpty()) return
    val targetIds = targets.mapTo(mutableSetOf()) { it.id }
    val wasActiveClosed = state.activeTabId in targetIds
    val affectedIcons = targets.mapNotNull { it.customIcon }

    targets.forEach { tab ->
        releaseTabSessionResources(tab.id, wasActive = tab.id == state.activeTabId)
    }
    _thumbnails.update { current -> current.copy(bitmaps = current.bitmaps - targetIds) }

    val remaining = state.tabs.filterNot { it.id in targetIds }
    if (activeMediaTabId in targetIds || targets.any { it.isPlayingMedia }) {
        handoffOrStopMediaService(activeMediaTabId ?: "", candidateTabs = remaining.filter { !it.isUnloaded })
    }

    if (state.isPrivateView) {
        val prevAutoClearedIcons = _uiState.value.recentlyAutoClearedTabs?.allCustomIcons.orEmpty()
        app.faviconRepository.clearAllPrivateIcons()
        synchronized(privateUserscriptStorageLock) {
            privateSessionGeneration.incrementAndGet()
            privateUserscriptStorage.clear()
            privateDeletedUserscriptKeys.clear()
        }
        pool.clearPrivateProfileData()
        val validSpaceId = state.spaces.firstOrNull { it.id == state.activeSpaceId }?.id
            ?: state.spaces.firstOrNull()?.id
            ?: SwiftfoxDatabase.DEFAULT_SPACE_ID
        cancelTabSecurityPrompts(clearAll = true)
        _uiState.update { current ->
            current.copy(
                tabs = remaining,
                activeTabId = null,
                pwaCandidatesByTab = current.pwaCandidatesByTab - targetIds,
                privateSiteOverrides = emptyMap(),
                privateZappedRules = emptyMap(),
                pendingPinCloseTarget = null,
                recentlyClosedTab = null,
                recentlyAutoClearedTabs = null,
                snackbarMessage = "Closed all private tabs",
                snackbarId = snackbarCounter.incrementAndGet(),
                zapper = ZapperUiState(),
                readerArticle = null,
                isReaderLoading = false,
                findInPage = FindInPageState(),
                isShieldSheetOpen = false,
                isSiteRulesOpen = false,
                contextMenuHit = null,
                installSheetCandidate = null,
                externalAppPrompt = null,
                httpsErrorPrompt = null,
                permissionPrompt = null,
                sslErrorPrompt = null,
                httpAuthPrompt = null,
                jsDialogPrompt = null
            )
        }
        prevAutoClearedIcons.forEach(::cleanupUnusedCustomImage)
        selectSpace(validSpaceId)
        return
    }

    val nextActiveId = if (wasActiveClosed) {
        WorkspaceTabResolver.resolveFallbackTabId(
            remainingTabs = remaining,
            activeSpaceId = state.activeSpaceId,
            isPrivateView = false
        )
    } else {
        state.activeTabId
    }
    val prevAutoClearedIcons = _uiState.value.recentlyAutoClearedTabs?.allCustomIcons.orEmpty()
    val count = targets.size
    cancelTabSecurityPrompts(tabIds = targetIds, clearAll = wasActiveClosed)
    _uiState.update { current ->
        current.copy(
            tabs = remaining,
            activeTabId = nextActiveId,
            pwaCandidatesByTab = current.pwaCandidatesByTab - targetIds,
            recentlyClosedTab = null,
            recentlyAutoClearedTabs = null,
            snackbarMessage = "Closed $count open ${if (count == 1) "tab" else "tabs"}",
            snackbarId = snackbarCounter.incrementAndGet(),
            zapper = if (wasActiveClosed) ZapperUiState() else current.zapper,
            readerArticle = if (wasActiveClosed) null else current.readerArticle,
            isReaderLoading = if (wasActiveClosed) false else current.isReaderLoading,
            findInPage = if (wasActiveClosed) FindInPageState() else current.findInPage,
            isShieldSheetOpen = if (wasActiveClosed) false else current.isShieldSheetOpen,
            isSiteRulesOpen = if (wasActiveClosed) false else current.isSiteRulesOpen,
            contextMenuHit = if (wasActiveClosed) null else current.contextMenuHit,
            installSheetCandidate = if (wasActiveClosed) null else current.installSheetCandidate,
            externalAppPrompt = if (current.externalAppPrompt?.tabId in targetIds || wasActiveClosed) null else current.externalAppPrompt,
            httpsErrorPrompt = if (current.httpsErrorPrompt?.tabId in targetIds || wasActiveClosed) null else current.httpsErrorPrompt,
            permissionPrompt = if (current.permissionPrompt?.tabId in targetIds || wasActiveClosed) null else current.permissionPrompt,
            sslErrorPrompt = if (current.sslErrorPrompt?.tabId in targetIds || wasActiveClosed) null else current.sslErrorPrompt,
            httpAuthPrompt = if (current.httpAuthPrompt?.tabId in targetIds || wasActiveClosed) null else current.httpAuthPrompt,
            jsDialogPrompt = if (current.jsDialogPrompt?.tabId in targetIds || wasActiveClosed) null else current.jsDialogPrompt
        )
    }
    viewModelScope.launch {
        tabDbMutex.withLock {
            db.tabDao().deleteByIds(targets.map { it.id })
        }
    }
    affectedIcons.forEach(::cleanupUnusedCustomImage)
    prevAutoClearedIcons.forEach(::cleanupUnusedCustomImage)

    if (wasActiveClosed) {
        if (nextActiveId != null) {
            pool.setActiveTab(nextActiveId)
            syncActiveTabProgressAndBlocked(nextActiveId)
            applyResolvedSettingsToTab(nextActiveId, reloadIfModeChanged = true)
        } else {
            createTab(
                spaceId = state.activeSpaceId,
                isPrivate = false,
                selectImmediately = true,
                closeFoldedSidebar = false,
                closeTabSwitcher = false
            )
        }
    }
}

internal fun BrowserViewModel.closeEverythingInActiveSpaceImpl() {
    val state = _uiState.value
    if (state.isPrivateView) {
        closeAllOpenTabsInActiveSpace()
        return
    }
    val boundAndPins = WorkspaceTabResolver.collectLoadedEssentialsAndPinsInScope(state)
    val regularTabs = state.visibleRegularTabs
    if (boundAndPins.isEmpty() && regularTabs.isEmpty()) return

    val boundIdsToDelete = boundAndPins.filter { it.isBoundWorkspaceTab }.map { it.id }
    val localPinIdsToUnload = boundAndPins.filter { !it.isBoundWorkspaceTab && it.isPinned }.mapTo(mutableSetOf()) { it.id }
    val regularIdsToDelete = regularTabs.map { it.id }
    val allAffectedIds = (boundIdsToDelete + localPinIdsToUnload + regularIdsToDelete).toSet()
    val wasActiveClosed = state.activeTabId in allAffectedIds
    val regularIcons = regularTabs.mapNotNull { it.customIcon }

    allAffectedIds.forEach { id ->
        releaseTabSessionResources(id, wasActive = id == state.activeTabId)
    }
    _thumbnails.update { current -> current.copy(bitmaps = current.bitmaps - allAffectedIds) }

    val idsToRemove = (boundIdsToDelete + regularIdsToDelete).toSet()
    val unloadedLocals = mutableListOf<BrowserTabUi>()
    val updatedTabs = buildList {
        for (tab in state.tabs) {
            when {
                tab.id in idsToRemove -> Unit
                tab.id in localPinIdsToUnload -> {
                    val unloaded = WorkspaceTabResolver.toUnloadedPinnedTab(tab)
                    unloadedLocals += unloaded
                    add(unloaded)
                }
                else -> add(tab)
            }
        }
    }

    if (activeMediaTabId in allAffectedIds || state.tabs.any { it.id in allAffectedIds && it.isPlayingMedia }) {
        handoffOrStopMediaService(activeMediaTabId ?: "", candidateTabs = updatedTabs.filter { !it.isUnloaded })
    }
    cancelTabSecurityPrompts(tabIds = allAffectedIds, clearAll = wasActiveClosed)

    val prevAutoClearedIcons = _uiState.value.recentlyAutoClearedTabs?.allCustomIcons.orEmpty()
    _uiState.update { current ->
        current.copy(
            tabs = updatedTabs,
            activeTabId = if (wasActiveClosed) null else current.activeTabId,
            pwaCandidatesByTab = current.pwaCandidatesByTab - allAffectedIds,
            pendingPinCloseTarget = null,
            recentlyClosedTab = null,
            recentlyAutoClearedTabs = null,
            snackbarMessage = "Closed all tabs in ${state.activeSpace?.name ?: "Space"}",
            snackbarId = snackbarCounter.incrementAndGet(),
            zapper = if (wasActiveClosed) ZapperUiState() else current.zapper,
            readerArticle = if (wasActiveClosed) null else current.readerArticle,
            isReaderLoading = if (wasActiveClosed) false else current.isReaderLoading,
            findInPage = if (wasActiveClosed) FindInPageState() else current.findInPage,
            isShieldSheetOpen = if (wasActiveClosed) false else current.isShieldSheetOpen,
            isSiteRulesOpen = if (wasActiveClosed) false else current.isSiteRulesOpen,
            contextMenuHit = if (wasActiveClosed) null else current.contextMenuHit,
            installSheetCandidate = if (wasActiveClosed) null else current.installSheetCandidate,
            externalAppPrompt = if (current.externalAppPrompt?.tabId in allAffectedIds || wasActiveClosed) null else current.externalAppPrompt,
            httpsErrorPrompt = if (current.httpsErrorPrompt?.tabId in allAffectedIds || wasActiveClosed) null else current.httpsErrorPrompt,
            permissionPrompt = if (current.permissionPrompt?.tabId in allAffectedIds || wasActiveClosed) null else current.permissionPrompt,
            sslErrorPrompt = if (current.sslErrorPrompt?.tabId in allAffectedIds || wasActiveClosed) null else current.sslErrorPrompt,
            httpAuthPrompt = if (current.httpAuthPrompt?.tabId in allAffectedIds || wasActiveClosed) null else current.httpAuthPrompt,
            jsDialogPrompt = if (current.jsDialogPrompt?.tabId in allAffectedIds || wasActiveClosed) null else current.jsDialogPrompt
        )
    }

    val allDeletes = boundIdsToDelete + regularIdsToDelete
    if (allDeletes.isNotEmpty()) {
        viewModelScope.launch {
            tabDbMutex.withLock {
                db.tabDao().deleteByIds(allDeletes)
            }
        }
    }
    unloadedLocals.forEach { persistTab(it) }
    regularIcons.forEach(::cleanupUnusedCustomImage)
    prevAutoClearedIcons.forEach(::cleanupUnusedCustomImage)

    if (wasActiveClosed || _uiState.value.activeTab == null) {
        createTab(
            spaceId = state.activeSpaceId,
            isPrivate = false,
            selectImmediately = true,
            closeFoldedSidebar = false,
            closeTabSwitcher = false
        )
    } else {
        syncActiveTabProgressAndBlocked()
    }
}

internal fun BrowserViewModel.pinCurrentTabToEssentialsImpl() {
    val tab = _uiState.value.activeTab ?: return
    if (tab.isPrivate || tab.isStartPage) return
    if (tab.isEssentialTab) {
        showSnackbar("Already in Essentials")
        return
    }
    promoteOrAddTabToEssentials(tab)
}

internal fun BrowserViewModel.addTabToEssentialsImpl(tabId: String) {
    val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
    if (tab.isPrivate || tab.isStartPage) return
    if (tab.isEssentialTab) {
        showSnackbar("Already in Essentials")
        return
    }
    promoteOrAddTabToEssentials(tab)
}

internal fun BrowserViewModel.promoteOrAddTabToEssentials(tab: BrowserTabUi) {
    val state = _uiState.value
    val host = OmniboxEngine.extractHost(tab.url)
    val essential = EssentialEntity(
        id = "ess_${UUID.randomUUID().toString().take(8)}",
        title = tab.displayTitle.take(24).trim().ifBlank { host.ifBlank { "Site" } },
        url = tab.url,
        domain = host.ifBlank { tab.url },
        sortOrder = state.essentials.size,
        customIcon = tab.customIcon
    )
    pendingCreatedEssentials[essential.id] = essential

    val shouldConvertInPlace = !tab.isPinned && !tab.isBoundWorkspaceTab
    val resolvedSpaceId = WorkspaceTabResolver.resolveEssentialSpaceId(
        essential = essential,
        spaces = state.spaces,
        activeSpaceId = state.activeSpaceId,
        settings = state.settings,
        allEssentials = state.essentials + essential
    )
    _uiState.update { current ->
        current.copy(
            essentials = current.essentials + essential,
            tabs = if (shouldConvertInPlace) {
                current.tabs.map {
                    if (it.id == tab.id) {
                        it.copy(
                            essentialId = essential.id,
                            spaceId = resolvedSpaceId,
                            pinnedUrl = tab.url,
                            customTitle = essential.title,
                            parentTabId = null,
                            openedFromExternalApp = false
                        )
                    } else {
                        it
                    }
                }
            } else {
                current.tabs
            }
        )
    }
    if (shouldConvertInPlace) {
        _uiState.value.tabs.firstOrNull { it.id == tab.id }?.let { persistTab(it) }
    }
    viewModelScope.launch {
        db.essentialDao().upsert(essential)
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        showSnackbar("Pinned ${essential.title} to Essentials")
    }
}

