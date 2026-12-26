package app.overbay.swiftfox.ui.browser

import androidx.lifecycle.viewModelScope
import app.overbay.swiftfox.engine.ExternalAppPrompt
import app.overbay.swiftfox.features.icons.CustomIconSpec
import app.overbay.swiftfox.features.icons.FaviconRepository
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.features.zapper.ZapperUiState
import app.overbay.swiftfox.ui.tabs.PendingPinCloseTarget
import app.overbay.swiftfox.ui.tabs.SidebarPinnedEntry
import app.overbay.swiftfox.ui.tabs.WorkspacePinnedFolderLogic
import app.overbay.swiftfox.ui.tabs.WorkspaceTabResolver
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock


internal fun BrowserViewModel.navigateBoundTabToUrl(tabId: String, url: String) {
    val target = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
    pool.discardHibernatedState(tabId)
    app.userscriptBridge.cancelCallsForTab(tabId)
    val existingSession = pool.getExisting(tabId)
    existingSession?.clearFindMatches()
    val effectiveUrl = resolveHttpsOnlyForProgrammaticLoad(tabId, url, existingSession)
    if (activeMediaTabId == tabId) {
        handoffOrStopMediaService(tabId)
    }
    val initialProgress = if (effectiveUrl == OmniboxEngine.NEW_TAB_URL) 0 else 10
    progressByTab[tabId] = initialProgress
    blockedCountByTab.remove(tabId)
    updateTab(tabId) {
        it.copy(
            url = effectiveUrl,
            isUnloaded = false,
            isLoading = effectiveUrl != OmniboxEngine.NEW_TAB_URL,
            progress = initialProgress,
            isPlayingMedia = false,
            isPlayingVideo = false,
            isReaderAvailable = false,
            darkReaderSkippedNative = false
        )
    }
    _uiState.value.tabs.firstOrNull { it.id == tabId }?.let { persistTab(it) }
    if (existingSession != null && !existingSession.isDestroyed) {
        val currentTab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: target
        applySettingsToSession(currentTab, existingSession, reloadIfModeChanged = false)
        existingSession.loadUrl(effectiveUrl)
    }
    selectTab(tabId)
}

internal fun BrowserViewModel.releaseTabSessionResources(tabId: String, wasActive: Boolean) {
    if (wasActive) {
        stopActiveZapperIfRunning()
        readerExtractJob?.cancel()
        readerExtractJob = null
        pool.getExisting(tabId)?.clearFindMatches()
    }
    pool.remove(tabId)
    app.userscriptBridge.cancelCallsForTab(tabId)
    progressByTab.remove(tabId)
    blockedCountByTab.remove(tabId)
    lastRecordedHistoryUrlByTab.remove(tabId)
    lastRecordedHistoryTitleByTab.remove(tabId)
    pendingProgrammaticHttpsUpgrades.remove(tabId)
    cosmeticExceptionsByTab.remove(tabId)
    spaCheckJobByTab.remove(tabId)?.cancel()
    pageStartedInjectJobByTab.remove(tabId)?.cancel()
    pageFinishedInjectJobByTab.remove(tabId)?.cancel()
    loadErrorDiagJobByTab.remove(tabId)?.cancel()
}

internal fun BrowserViewModel.closePinnedOrBoundTab(tabId: String, showClosedSnackbar: Boolean = true) {
    val state = _uiState.value
    val target = state.tabs.firstOrNull { it.id == tabId } ?: return
    if (target.isPrivate) return
    val wasActive = state.activeTabId == tabId
    releaseTabSessionResources(tabId, wasActive)

    _thumbnails.update { current ->
        if (tabId in current.bitmaps) current.copy(bitmaps = current.bitmaps - tabId) else current
    }

    val updatedTabs: List<BrowserTabUi>
    val unloadedTabToPersist: BrowserTabUi?
    val shouldDeleteFromDb: Boolean
    if (target.isBoundWorkspaceTab) {
        updatedTabs = state.tabs.filterNot { it.id == tabId }
        unloadedTabToPersist = null
        shouldDeleteFromDb = true
    } else if (target.isPinned) {
        val unloaded = WorkspaceTabResolver.toUnloadedPinnedTab(target)
        updatedTabs = state.tabs.map { if (it.id == tabId) unloaded else it }
        unloadedTabToPersist = unloaded
        shouldDeleteFromDb = false
    } else {
        return
    }

    if (activeMediaTabId == tabId || target.isPlayingMedia) {
        handoffOrStopMediaService(tabId, candidateTabs = updatedTabs.filter { !it.isUnloaded })
    }

    val fallbackSpaceId = state.activeSpaceId
    val nextActiveId = if (wasActive) {
        WorkspaceTabResolver.resolveFallbackTabId(
            remainingTabs = updatedTabs,
            activeSpaceId = fallbackSpaceId,
            isPrivateView = state.isPrivateView
        )
    } else {
        state.activeTabId
    }

    val displayName = when {
        target.essentialId != null -> state.essentials.firstOrNull { it.id == target.essentialId }?.title ?: target.displayTitle
        target.zenPinnedId != null -> state.zenPinnedItems.firstOrNull { it.id == target.zenPinnedId }?.title ?: target.displayTitle
        else -> target.displayTitle
    }

    val prevAutoClearedIcons = if (showClosedSnackbar) _uiState.value.recentlyAutoClearedTabs?.allCustomIcons.orEmpty() else emptyList()
    cancelTabSecurityPrompts(tabIds = setOf(tabId), clearAll = wasActive)
    _uiState.update { current ->
        current.copy(
            tabs = updatedTabs,
            activeTabId = nextActiveId,
            pwaCandidatesByTab = current.pwaCandidatesByTab - tabId,
            pendingPinCloseTarget = if (current.pendingPinCloseTarget?.tabId == tabId) null else current.pendingPinCloseTarget,
            recentlyClosedTab = null,
            recentlyAutoClearedTabs = if (showClosedSnackbar) null else current.recentlyAutoClearedTabs,
            snackbarMessage = if (showClosedSnackbar) "Closed $displayName" else current.snackbarMessage,
            snackbarId = if (showClosedSnackbar) snackbarCounter.incrementAndGet() else current.snackbarId,
            zapper = if (wasActive) ZapperUiState() else current.zapper,
            readerArticle = if (wasActive) null else current.readerArticle,
            isReaderLoading = if (wasActive) false else current.isReaderLoading,
            findInPage = if (wasActive) FindInPageState() else current.findInPage,
            isShieldSheetOpen = if (wasActive) false else current.isShieldSheetOpen,
            isSiteRulesOpen = if (wasActive) false else current.isSiteRulesOpen,
            contextMenuHit = if (wasActive) null else current.contextMenuHit,
            installSheetCandidate = if (wasActive) null else current.installSheetCandidate,
            externalAppPrompt = if (current.externalAppPrompt?.tabId == tabId || wasActive) null else current.externalAppPrompt,
            httpsErrorPrompt = if (current.httpsErrorPrompt?.tabId == tabId || wasActive) null else current.httpsErrorPrompt,
            permissionPrompt = if (current.permissionPrompt?.tabId == tabId || wasActive) null else current.permissionPrompt,
            sslErrorPrompt = if (current.sslErrorPrompt?.tabId == tabId || wasActive) null else current.sslErrorPrompt,
            httpAuthPrompt = if (current.httpAuthPrompt?.tabId == tabId || wasActive) null else current.httpAuthPrompt,
            jsDialogPrompt = if (current.jsDialogPrompt?.tabId == tabId || wasActive) null else current.jsDialogPrompt
        )
    }

    if (shouldDeleteFromDb) {
        viewModelScope.launch {
            tabDbMutex.withLock {
                db.tabDao().deleteById(tabId)
            }
        }
    } else if (unloadedTabToPersist != null) {
        persistTab(unloadedTabToPersist)
    }
    prevAutoClearedIcons.forEach(::cleanupUnusedCustomImage)

    if (wasActive) {
        if (nextActiveId != null) {
            pool.setActiveTab(nextActiveId)
            syncActiveTabProgressAndBlocked(nextActiveId)
            applyResolvedSettingsToTab(nextActiveId, reloadIfModeChanged = true)
        } else if (!state.isPrivateView) {
            createTab(
                spaceId = fallbackSpaceId,
                isPrivate = false,
                selectImmediately = true,
                closeFoldedSidebar = false,
                closeTabSwitcher = false
            )
        }
    }
}

internal fun BrowserViewModel.pruneOrphanedBoundTabs(orphanedTabIds: List<String>) {
    if (orphanedTabIds.isEmpty()) return
    val orphanSet = orphanedTabIds.toSet()
    val state = _uiState.value
    val toRemove = state.tabs.filter { it.id in orphanSet }
    if (toRemove.isEmpty()) return
    val wasActiveRemoved = state.activeTabId in orphanSet
    toRemove.forEach { tab ->
        releaseTabSessionResources(tab.id, wasActive = tab.id == state.activeTabId)
    }
    val remaining = state.tabs.filterNot { it.id in orphanSet }
    _thumbnails.update { current -> current.copy(bitmaps = current.bitmaps - orphanSet) }
    if (activeMediaTabId in orphanSet) {
        handoffOrStopMediaService(activeMediaTabId ?: "", candidateTabs = remaining.filter { !it.isUnloaded })
    }
    val nextActiveId = if (wasActiveRemoved) {
        WorkspaceTabResolver.resolveFallbackTabId(
            remainingTabs = remaining,
            activeSpaceId = state.activeSpaceId,
            isPrivateView = state.isPrivateView
        )
    } else {
        state.activeTabId
    }
    cancelTabSecurityPrompts(tabIds = orphanSet, clearAll = wasActiveRemoved)
    _uiState.update { current ->
        current.copy(
            tabs = remaining,
            activeTabId = nextActiveId,
            pwaCandidatesByTab = current.pwaCandidatesByTab - orphanSet,
            pendingPinCloseTarget = if (current.pendingPinCloseTarget?.tabId in orphanSet) null else current.pendingPinCloseTarget,
            zapper = if (wasActiveRemoved) ZapperUiState() else current.zapper,
            readerArticle = if (wasActiveRemoved) null else current.readerArticle,
            isReaderLoading = if (wasActiveRemoved) false else current.isReaderLoading,
            findInPage = if (wasActiveRemoved) FindInPageState() else current.findInPage,
            isShieldSheetOpen = if (wasActiveRemoved) false else current.isShieldSheetOpen,
            isSiteRulesOpen = if (wasActiveRemoved) false else current.isSiteRulesOpen,
            contextMenuHit = if (wasActiveRemoved) null else current.contextMenuHit,
            installSheetCandidate = if (wasActiveRemoved) null else current.installSheetCandidate,
            externalAppPrompt = if (current.externalAppPrompt?.tabId in orphanSet || wasActiveRemoved) null else current.externalAppPrompt,
            httpsErrorPrompt = if (current.httpsErrorPrompt?.tabId in orphanSet || wasActiveRemoved) null else current.httpsErrorPrompt,
            permissionPrompt = if (current.permissionPrompt?.tabId in orphanSet || wasActiveRemoved) null else current.permissionPrompt,
            sslErrorPrompt = if (current.sslErrorPrompt?.tabId in orphanSet || wasActiveRemoved) null else current.sslErrorPrompt,
            httpAuthPrompt = if (current.httpAuthPrompt?.tabId in orphanSet || wasActiveRemoved) null else current.httpAuthPrompt,
            jsDialogPrompt = if (current.jsDialogPrompt?.tabId in orphanSet || wasActiveRemoved) null else current.jsDialogPrompt
        )
    }
    viewModelScope.launch {
        tabDbMutex.withLock {
            db.tabDao().deleteByIds(orphanedTabIds)
        }
    }
    if (wasActiveRemoved) {
        if (nextActiveId != null) {
            pool.setActiveTab(nextActiveId)
            syncActiveTabProgressAndBlocked(nextActiveId)
            applyResolvedSettingsToTab(nextActiveId, reloadIfModeChanged = true)
        } else if (!state.isPrivateView) {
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


internal fun BrowserViewModel.setTabPinnedImpl(tabId: String, pinned: Boolean) {
    val current = _uiState.value
    val target = current.tabs.firstOrNull { it.id == tabId } ?: return
    if (target.isPrivate || target.isBoundWorkspaceTab || target.isPinned == pinned) return
    val baselineTitle = target.customTitle?.takeIf { it.isNotBlank() }
        ?: target.title.takeIf { it.isNotBlank() && !target.isStartPage && !it.equals("New Tab", ignoreCase = true) }
    val nextSortOrder = if (pinned) {
        WorkspacePinnedFolderLogic.nextTopLevelSortOrder(current.pinnedFolders, current.tabs, target.spaceId)
    } else {
        0
    }
    val updatedTab = target.copy(
        isPinned = pinned,
        isUnloaded = false,
        pinnedUrl = if (pinned) (target.pinnedUrl?.takeIf { it.isNotBlank() } ?: target.url) else null,
        customTitle = if (pinned) baselineTitle else if (target.title.isNotBlank()) null else target.customTitle,
        folderId = null,
        sortOrder = nextSortOrder,
        parentTabId = if (pinned) null else target.parentTabId,
        openedFromExternalApp = if (pinned) false else target.openedFromExternalApp
    )
    _uiState.update { state ->
        val otherTabs = state.tabs.filterNot { it.id == tabId }
        val reordered = if (pinned) {
            val spacePinned = otherTabs.filter {
                !it.isPrivate && !it.isBoundWorkspaceTab && it.spaceId == target.spaceId && it.isPinned
            }
            val insertAfterId = spacePinned.lastOrNull()?.id
            if (insertAfterId != null) {
                val idx = otherTabs.indexOfFirst { it.id == insertAfterId } + 1
                otherTabs.toMutableList().apply { add(idx, updatedTab) }
            } else {
                listOf(updatedTab) + otherTabs
            }
        } else {
            otherTabs + updatedTab
        }
        val normalized = WorkspacePinnedFolderLogic.normalizeSpacePinnedOrders(
            state.pinnedFolders,
            reordered,
            target.spaceId
        )
        state.copy(
            pinnedFolders = normalized.folders,
            tabs = normalized.tabs,
            immediateExternalReturnTabId = if (pinned && state.immediateExternalReturnTabId == tabId) {
                null
            } else {
                state.immediateExternalReturnTabId
            }
        )
    }
    persistSpacePinnedState(target.spaceId, includeRegularTabs = true, scheduleSwiftfoxPush = true)
    showSnackbar(if (pinned) "Pinned ${updatedTab.displayTitle}" else "Unpinned ${updatedTab.displayTitle}")
}

internal fun BrowserViewModel.editTabTitleAndUrlImpl(tabId: String, title: String, rawUrl: String) {
    val target = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
    val resolvedUrl = OmniboxEngine.resolveInput(rawUrl, _uiState.value.settings)
    val urlChanged = !resolvedUrl.equals(target.url, ignoreCase = false)
    val host = OmniboxEngine.extractHost(resolvedUrl)
    val cleanTitle = title.trim().ifBlank { host.ifBlank { target.title } }
    val updatedTab = target.copy(
        title = if (urlChanged) cleanTitle else target.title,
        customTitle = cleanTitle,
        url = resolvedUrl,
        pinnedUrl = if (target.isPinned) resolvedUrl else target.pinnedUrl
    )
    updateTab(tabId) { updatedTab }
    if (urlChanged && !target.isUnloaded) {
        pool.discardHibernatedState(tabId)
        val existingSession = pool.getExisting(tabId)
        if (existingSession != null && !existingSession.isDestroyed) {
            val effective = resolveHttpsOnlyForProgrammaticLoad(tabId, resolvedUrl, existingSession)
            existingSession.loadUrl(effective)
        }
    }
    if (!target.isPrivate) {
        persistTab(updatedTab, scheduleSwiftfoxPush = target.isPinned && !target.isBoundWorkspaceTab)
    }
    showSnackbar("Updated $cleanTitle")
}

internal fun BrowserViewModel.setTabCustomIconImpl(tabId: String, customIcon: String?) {
    val target = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
    if (target.isPrivate) return
    val oldIcon = target.customIcon
    val updatedTab = target.copy(customIcon = customIcon)
    updateTab(tabId) { updatedTab }
    persistTab(updatedTab, scheduleSwiftfoxPush = target.isPinned && !target.isBoundWorkspaceTab)
    if (oldIcon != customIcon) cleanupUnusedCustomImage(oldIcon)
}

internal fun BrowserViewModel.reorderTabsImpl(orderedIds: List<String>, pinnedSection: Boolean) {
    if (orderedIds.isEmpty()) return
    val state = _uiState.value
    val isPrivate = state.isPrivateView
    val activeSpace = state.activeSpaceId
    val targetSet = orderedIds.toSet()
    val byId = state.tabs.associateBy { it.id }
    val orderedSubset = orderedIds.mapNotNull { byId[it] }
    if (orderedSubset.isEmpty()) return

    var cursor = 0
    val reorderedTabs = state.tabs.map { tab ->
        val belongsToSection = if (isPrivate) {
            tab.isPrivate
        } else {
            !tab.isPrivate && !tab.isBoundWorkspaceTab && tab.spaceId == activeSpace && tab.isPinned == pinnedSection
        }
        if (belongsToSection && tab.id in targetSet && cursor < orderedSubset.size) {
            orderedSubset[cursor++]
        } else {
            tab
        }
    }
    if (!isPrivate && pinnedSection) {
        val spaceFolders = state.pinnedFolders.filter { it.spaceId == activeSpace }
        val validFolderIds = spaceFolders.mapTo(mutableSetOf()) { it.id }
        val orderedUngroupedIds = orderedSubset.filter { it.folderId == null || it.folderId !in validFolderIds }.map { it.id }
        var nextTabs = reorderedTabs
        // Assign updated per-folder sortOrders while keeping top-level folders interleaved safely
        for (folder in spaceFolders) {
            val childIds = orderedSubset.filter { it.folderId == folder.id }.map { it.id }
            if (childIds.size > 1) {
                nextTabs = WorkspacePinnedFolderLogic.applyReorderFolderPinnedTabs(
                    tabs = nextTabs,
                    spaceId = activeSpace,
                    folderId = folder.id,
                    orderedTabIds = childIds
                ).first
            }
        }
        val currentTop = WorkspacePinnedFolderLogic.buildLocalPinnedDisplayList(state.pinnedFolders, nextTabs, activeSpace)
        var ungroupedIdx = 0
        val newTopKeys = currentTop.map { entry ->
            when (entry) {
                is SidebarPinnedEntry.FolderGroup -> entry.entryKey
                is SidebarPinnedEntry.StandalonePin -> {
                    val id = orderedUngroupedIds.getOrNull(ungroupedIdx++) ?: entry.tab.id
                    SidebarPinnedEntry.tabEntryKey(id)
                }
            }
        }
        val normalized = WorkspacePinnedFolderLogic.applyReorderTopLevelPinned(
            folders = state.pinnedFolders,
            tabs = nextTabs,
            spaceId = activeSpace,
            orderedEntryKeys = newTopKeys
        )
        _uiState.update { it.copy(pinnedFolders = normalized.folders, tabs = normalized.tabs) }
        persistSpacePinnedState(activeSpace, includeRegularTabs = false, scheduleSwiftfoxPush = true)
    } else {
        _uiState.update { it.copy(tabs = reorderedTabs) }
        if (!isPrivate) {
            persistTabsForSpace(activeSpace, scheduleSwiftfoxPush = false)
        }
    }
}

internal fun BrowserViewModel.createPinnedFolderImpl(
    name: String,
    initialTabId: String? = null,
    spaceId: String = _uiState.value.activeSpaceId
) {
    val state = _uiState.value
    if (state.isPrivateView || state.spaces.none { it.id == spaceId }) return
    val created = WorkspacePinnedFolderLogic.applyCreatePinnedFolder(
        folders = state.pinnedFolders,
        tabs = state.tabs,
        spaceId = spaceId,
        folderName = name,
        initialTabId = initialTabId
    ) ?: return
    val (newFolder, normalized) = created
    pendingCreatedPinnedFolders[newFolder.id] = newFolder
    _uiState.update { current ->
        current.copy(
            pinnedFolders = normalized.folders,
            tabs = normalized.tabs
        )
    }
    persistSpacePinnedState(spaceId, includeRegularTabs = false, scheduleSwiftfoxPush = true)
    showSnackbar("Created folder \"${newFolder.name}\"")
}

internal fun BrowserViewModel.togglePinnedFolderExpandedImpl(folderId: String) {
    val existing = _uiState.value.pinnedFolders.firstOrNull { it.id == folderId } ?: return
    val updated = existing.copy(isExpanded = !existing.isExpanded)
    _uiState.update { state ->
        state.copy(pinnedFolders = state.pinnedFolders.map { if (it.id == folderId) updated else it })
    }
    persistPinnedFolder(folderId, scheduleSwiftfoxPush = false)
}

internal fun BrowserViewModel.renamePinnedFolderImpl(folderId: String, newName: String) {
    val trimmed = newName.trim()
    if (trimmed.isEmpty()) return
    val existing = _uiState.value.pinnedFolders.firstOrNull { it.id == folderId } ?: return
    val updated = existing.copy(name = trimmed)
    _uiState.update { state ->
        state.copy(pinnedFolders = state.pinnedFolders.map { if (it.id == folderId) updated else it })
    }
    persistPinnedFolder(folderId, scheduleSwiftfoxPush = true)
    showSnackbar("Renamed folder to \"$trimmed\"")
}

internal fun BrowserViewModel.setPinnedFolderCustomIconImpl(folderId: String, customIcon: String?) {
    val existing = _uiState.value.pinnedFolders.firstOrNull { it.id == folderId } ?: return
    val oldIcon = existing.customIcon
    val nextIcon = CustomIconSpec.parse(customIcon).encodeExplicit()
    val updated = existing.copy(customIcon = nextIcon)
    _uiState.update { state ->
        state.copy(pinnedFolders = state.pinnedFolders.map { if (it.id == folderId) updated else it })
    }
    persistPinnedFolder(folderId, scheduleSwiftfoxPush = true)
    if (oldIcon != nextIcon) cleanupUnusedCustomImage(oldIcon)
}

internal fun BrowserViewModel.movePinnedTabToFolderImpl(tabId: String, folderId: String?) {
    val state = _uiState.value
    val tab = state.tabs.firstOrNull { it.id == tabId } ?: return
    val normalized = WorkspacePinnedFolderLogic.applyMovePinnedTabToFolder(
        folders = state.pinnedFolders,
        tabs = state.tabs,
        tabId = tabId,
        targetFolderId = folderId
    ) ?: return
    _uiState.update { current ->
        current.copy(pinnedFolders = normalized.folders, tabs = normalized.tabs)
    }
    persistSpacePinnedState(tab.spaceId, includeRegularTabs = false, scheduleSwiftfoxPush = true)
    val folderName = folderId?.let { id -> normalized.folders.firstOrNull { it.id == id }?.name }
    showSnackbar(
        if (folderName != null) "Moved ${tab.displayTitle} to $folderName"
        else "Removed ${tab.displayTitle} from folder"
    )
}

internal fun BrowserViewModel.reorderTopLevelPinnedImpl(orderedKeys: List<String>) {
    if (orderedKeys.isEmpty()) return
    val state = _uiState.value
    if (state.isPrivateView) return
    val spaceId = state.activeSpaceId
    val normalized = WorkspacePinnedFolderLogic.applyReorderTopLevelPinned(
        folders = state.pinnedFolders,
        tabs = state.tabs,
        spaceId = spaceId,
        orderedEntryKeys = orderedKeys
    )
    _uiState.update { it.copy(pinnedFolders = normalized.folders, tabs = normalized.tabs) }
    persistSpacePinnedState(spaceId, includeRegularTabs = false, scheduleSwiftfoxPush = true)
}

internal fun BrowserViewModel.reorderFolderPinnedTabsImpl(folderId: String, orderedTabIds: List<String>) {
    if (orderedTabIds.isEmpty()) return
    val state = _uiState.value
    if (state.isPrivateView) return
    val folder = state.pinnedFolders.firstOrNull { it.id == folderId } ?: return
    val (nextTabs, _) = WorkspacePinnedFolderLogic.applyReorderFolderPinnedTabs(
        tabs = state.tabs,
        spaceId = folder.spaceId,
        folderId = folderId,
        orderedTabIds = orderedTabIds
    )
    _uiState.update { it.copy(tabs = nextTabs) }
    persistSpacePinnedState(folder.spaceId, includeRegularTabs = false, scheduleSwiftfoxPush = true)
}

internal fun BrowserViewModel.deletePinnedFolderImpl(folderId: String, deleteContainedTabs: Boolean) {
    val state = _uiState.value
    val targetFolder = state.pinnedFolders.firstOrNull { it.id == folderId } ?: return
    val spaceId = targetFolder.spaceId
    val result = WorkspacePinnedFolderLogic.applyDeletePinnedFolder(
        folders = state.pinnedFolders,
        tabs = state.tabs,
        folderId = folderId,
        deleteContainedTabs = deleteContainedTabs
    ) ?: return

    pendingCreatedPinnedFolders.remove(folderId)
    val removedIds = result.removedTabs.mapTo(mutableSetOf()) { it.id }
    val wasActiveRemoved = state.activeTabId in removedIds
    if (removedIds.isNotEmpty()) {
        result.removedTabs.forEach { tab ->
            releaseTabSessionResources(tab.id, wasActive = tab.id == state.activeTabId)
        }
        _thumbnails.update { current -> current.copy(bitmaps = current.bitmaps - removedIds) }
        if (activeMediaTabId in removedIds || result.removedTabs.any { it.isPlayingMedia }) {
            handoffOrStopMediaService(
                activeMediaTabId ?: "",
                candidateTabs = result.updatedTabs.filter { !it.isUnloaded }
            )
        }
    }

    val nextActiveId = if (wasActiveRemoved) {
        WorkspaceTabResolver.resolveFallbackTabId(
            remainingTabs = result.updatedTabs,
            activeSpaceId = spaceId,
            isPrivateView = state.isPrivateView
        )
    } else {
        state.activeTabId
    }

    cancelTabSecurityPrompts(tabIds = removedIds, clearAll = wasActiveRemoved)
    _uiState.update { current ->
        current.copy(
            pinnedFolders = result.updatedFolders,
            tabs = result.updatedTabs,
            activeTabId = nextActiveId,
            pwaCandidatesByTab = current.pwaCandidatesByTab - removedIds,
            pendingPinCloseTarget = if (current.pendingPinCloseTarget?.tabId in removedIds) null else current.pendingPinCloseTarget,
            zapper = if (wasActiveRemoved) ZapperUiState() else current.zapper,
            readerArticle = if (wasActiveRemoved) null else current.readerArticle,
            isReaderLoading = if (wasActiveRemoved) false else current.isReaderLoading,
            findInPage = if (wasActiveRemoved) FindInPageState() else current.findInPage,
            isShieldSheetOpen = if (wasActiveRemoved) false else current.isShieldSheetOpen,
            isSiteRulesOpen = if (wasActiveRemoved) false else current.isSiteRulesOpen,
            contextMenuHit = if (wasActiveRemoved) null else current.contextMenuHit,
            installSheetCandidate = if (wasActiveRemoved) null else current.installSheetCandidate,
            externalAppPrompt = if (current.externalAppPrompt?.tabId in removedIds || wasActiveRemoved) null else current.externalAppPrompt,
            httpsErrorPrompt = if (current.httpsErrorPrompt?.tabId in removedIds || wasActiveRemoved) null else current.httpsErrorPrompt,
            permissionPrompt = if (current.permissionPrompt?.tabId in removedIds || wasActiveRemoved) null else current.permissionPrompt,
            sslErrorPrompt = if (current.sslErrorPrompt?.tabId in removedIds || wasActiveRemoved) null else current.sslErrorPrompt,
            httpAuthPrompt = if (current.httpAuthPrompt?.tabId in removedIds || wasActiveRemoved) null else current.httpAuthPrompt,
            jsDialogPrompt = if (current.jsDialogPrompt?.tabId in removedIds || wasActiveRemoved) null else current.jsDialogPrompt
        )
    }

    val removedList = result.removedTabs.map { it.id }
    viewModelScope.launch {
        tabDbMutex.withLock {
            val liveState = _uiState.value
            val foldersToUpsert = liveState.pinnedFolders.filter { it.spaceId == spaceId }
            val tabsToUpsert = liveState.tabs
                .filter { !it.isPrivate && it.isPinned && !it.isBoundWorkspaceTab && it.spaceId == spaceId }
                .map { tab ->
                    toTabEntity(
                        tab,
                        WorkspacePinnedFolderLogic.computeLocalPinnedOrderIndex(
                            liveState.pinnedFolders,
                            liveState.tabs,
                            tab
                        )
                    )
                }
            if (removedList.isNotEmpty()) {
                db.tabDao().deleteByIds(removedList)
            }
            if (tabsToUpsert.isNotEmpty()) {
                db.tabDao().upsertAll(tabsToUpsert)
            }
            if (foldersToUpsert.isNotEmpty()) {
                db.pinnedFolderDao().upsertAll(foldersToUpsert)
            }
            db.pinnedFolderDao().deleteById(folderId)
        }
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
    }

    cleanupUnusedCustomImage(targetFolder.customIcon)
    result.removedTabs.mapNotNull { it.customIcon }.forEach(::cleanupUnusedCustomImage)

    if (wasActiveRemoved) {
        if (nextActiveId != null) {
            pool.setActiveTab(nextActiveId)
            syncActiveTabProgressAndBlocked(nextActiveId)
            applyResolvedSettingsToTab(nextActiveId, reloadIfModeChanged = true)
        } else if (!state.isPrivateView) {
            createTab(
                spaceId = spaceId,
                isPrivate = false,
                selectImmediately = true,
                closeFoldedSidebar = false,
                closeTabSwitcher = false
            )
        }
    }
    showSnackbar(
        if (deleteContainedTabs && removedIds.isNotEmpty()) {
            "Deleted \"${targetFolder.name}\" and ${removedIds.size} pinned ${if (removedIds.size == 1) "tab" else "tabs"}"
        } else {
            "Deleted folder \"${targetFolder.name}\""
        }
    )
}

internal fun BrowserViewModel.toggleZenFolderExpandedImpl(spaceId: String, folderName: String) {
    val key = BrowserUiState.zenFolderKey(spaceId, folderName)
    _uiState.update { state ->
        val next = if (key in state.collapsedZenFolders) {
            state.collapsedZenFolders - key
        } else {
            state.collapsedZenFolders + key
        }
        state.copy(collapsedZenFolders = next)
    }
}

internal fun BrowserViewModel.moveTabToSpaceImpl(tabId: String, targetSpaceId: String) {
    val state = _uiState.value
    val sourceTab = state.tabs.firstOrNull { it.id == tabId } ?: return
    val result = WorkspacePinnedFolderLogic.applyMoveTabToSpace(state, tabId, targetSpaceId) ?: return
    val destSpaceName = state.spaces.firstOrNull { it.id == targetSpaceId }?.name ?: "Space"
    val sourceSpaceId = sourceTab.spaceId

    _uiState.update { current ->
        current.copy(
            pinnedFolders = result.updatedFolders,
            tabs = result.updatedTabs,
            activeSpaceId = result.nextActiveSpaceId,
            activeTabId = result.nextActiveTabId
        )
    }

    if (sourceTab.isPinned) {
        persistSpacePinnedState(sourceSpaceId, includeRegularTabs = false, scheduleSwiftfoxPush = false)
        persistSpacePinnedState(targetSpaceId, includeRegularTabs = false, scheduleSwiftfoxPush = true)
    } else {
        persistTabsForSpace(sourceSpaceId, scheduleSwiftfoxPush = false)
        persistTabsForSpace(targetSpaceId, scheduleSwiftfoxPush = false)
    }
    showSnackbar("Moved ${result.movedTab.displayTitle} to $destSpaceName")
}

internal fun BrowserViewModel.moveZenPinnedToSpaceImpl(zenPinnedId: String, targetSpaceId: String) {
    val state = _uiState.value
    val zenItem = state.zenPinnedItems.firstOrNull { it.id == zenPinnedId } ?: return
    val result = WorkspacePinnedFolderLogic.applyMoveZenPinnedToSpace(state, zenPinnedId, targetSpaceId) ?: return
    val destSpaceName = state.spaces.firstOrNull { it.id == targetSpaceId }?.name ?: "Space"

    // Update _uiState synchronously first so clearing zenPinnedId happens before Room observeAll() fires
    _uiState.update { current ->
        current.copy(
            zenPinnedItems = result.updatedZenItems,
            tabs = result.updatedTabs,
            activeSpaceId = result.nextActiveSpaceId,
            activeTabId = result.nextActiveTabId
        )
    }

    val convertedTabId = result.createdOrUpdatedLocalTab.id
    viewModelScope.launch {
        tabDbMutex.withLock {
            val liveState = _uiState.value
            val liveTab = liveState.tabs.firstOrNull { it.id == convertedTabId }
            if (liveTab != null && !liveTab.isPrivate) {
                val persistedEntity = toTabEntity(
                    liveTab,
                    WorkspacePinnedFolderLogic.computeLocalPinnedOrderIndex(
                        liveState.pinnedFolders,
                        liveState.tabs,
                        liveTab
                    )
                )
                db.tabDao().upsert(persistedEntity)
            }
            db.zenPinnedItemDao().deleteById(zenPinnedId)
        }
        app.mozillaSyncCoordinator.mirrorZenPinnedDeleted(zenItem)
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
    }
    showSnackbar("Moved ${zenItem.title} to $destSpaceName")
}

internal fun BrowserViewModel.updateZenPinnedItemImpl(id: String, title: String, rawUrl: String) {
    val existing = _uiState.value.zenPinnedItems.firstOrNull { it.id == id } ?: return
    val resolved = OmniboxEngine.resolveInput(rawUrl, _uiState.value.settings)
    val urlChanged = !resolved.equals(existing.url, ignoreCase = false)
    val host = OmniboxEngine.extractHost(resolved)
    val updated = existing.copy(
        title = title.trim().ifBlank { host.ifBlank { existing.title } },
        url = resolved
    )
    val boundTab = _uiState.value.tabForZenPinned(id)
    _uiState.update { state ->
        state.copy(
            zenPinnedItems = state.zenPinnedItems.map { if (it.id == id) updated else it },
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
        db.zenPinnedItemDao().upsert(updated)
        app.mozillaSyncCoordinator.mirrorZenPinnedUpdated(updated)
    }
    showSnackbar("Updated ${updated.title}")
}

internal fun BrowserViewModel.setZenPinnedCustomIconImpl(id: String, customIcon: String?) {
    val existing = _uiState.value.zenPinnedItems.firstOrNull { it.id == id } ?: return
    val oldIcon = existing.customIcon
    val updated = existing.copy(customIcon = customIcon)
    val boundTab = _uiState.value.tabForZenPinned(id)
    _uiState.update { state ->
        state.copy(
            zenPinnedItems = state.zenPinnedItems.map { if (it.id == id) updated else it },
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
    viewModelScope.launch { db.zenPinnedItemDao().upsert(updated) }
    if (oldIcon != customIcon) cleanupUnusedCustomImage(oldIcon)
}

internal fun BrowserViewModel.addZenPinnedToEssentialsImpl(id: String) {
    val item = _uiState.value.zenPinnedItems.firstOrNull { it.id == id } ?: return
    addEssential(item.title.take(24), item.url, item.customIcon)
}

internal fun BrowserViewModel.deleteZenPinnedItemImpl(id: String) {
    val existing = _uiState.value.zenPinnedItems.firstOrNull { it.id == id }
    val boundTab = _uiState.value.tabForZenPinned(id)
    if (boundTab != null) {
        closePinnedOrBoundTab(boundTab.id, showClosedSnackbar = false)
    }
    _uiState.update { state ->
        state.copy(zenPinnedItems = state.zenPinnedItems.filterNot { it.id == id })
    }
    viewModelScope.launch {
        tabDbMutex.withLock {
            db.tabDao().deleteByZenPinnedId(id)
        }
        db.zenPinnedItemDao().deleteById(id)
        if (existing != null) {
            app.mozillaSyncCoordinator.mirrorZenPinnedDeleted(existing)
        }
    }
    cleanupUnusedCustomImage(existing?.customIcon)
}

internal fun BrowserViewModel.reorderZenPinnedItemsImpl(orderedIds: List<String>) {
    if (orderedIds.isEmpty()) return
    val current = _uiState.value.zenPinnedItems
    val byId = current.associateBy { it.id }
    val targetSet = orderedIds.toSet()
    val orderedSubset = orderedIds.mapNotNull { byId[it] }
    if (orderedSubset.isEmpty()) return

    var cursor = 0
    val merged = current.map { item ->
        if (item.id in targetSet && cursor < orderedSubset.size) {
            orderedSubset[cursor++]
        } else {
            item
        }
    }.mapIndexed { idx, item -> item.copy(sortOrder = idx) }

    _uiState.update { it.copy(zenPinnedItems = merged) }
    val affectedByWorkspace = merged
        .filter { it.id in targetSet }
        .groupBy { it.zenWorkspaceUuid }
    viewModelScope.launch {
        db.zenPinnedItemDao().upsertAll(merged)
        affectedByWorkspace.forEach { (wsUuid, items) ->
            app.mozillaSyncCoordinator.mirrorZenPinnedReordered(wsUuid, items)
        }
    }
}

internal fun BrowserViewModel.cleanupUnusedCustomImage(oldSpec: String?) {
    if (oldSpec.isNullOrBlank() || !oldSpec.startsWith(CustomIconSpec.IMAGE_PREFIX)) {
        return
    }
    val state = _uiState.value
    val stillReferenced = state.spaces.any { it.iconKey == oldSpec } ||
        state.essentials.any { it.customIcon == oldSpec } ||
        state.pinnedFolders.any { it.customIcon == oldSpec } ||
        state.tabs.any { it.customIcon == oldSpec } ||
        state.zenPinnedItems.any { it.customIcon == oldSpec } ||
        _webApps.value.any { it.customIcon == oldSpec } ||
        state.recentlyClosedTab?.customIcon == oldSpec ||
        state.recentlyAutoClearedTabs?.allCustomIcons?.contains(oldSpec) == true
    if (!stillReferenced) {
        app.faviconRepository.deleteCustomImageIfUnused(oldSpec)
    }
}

