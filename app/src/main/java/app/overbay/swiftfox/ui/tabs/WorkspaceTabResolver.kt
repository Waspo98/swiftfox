package app.overbay.swiftfox.ui.tabs

import app.overbay.swiftfox.data.db.EssentialEntity
import app.overbay.swiftfox.data.db.SiteOverrideEntity
import app.overbay.swiftfox.data.db.SpaceEntity
import app.overbay.swiftfox.data.db.TabEntity
import app.overbay.swiftfox.data.prefs.BrowserSettings
import app.overbay.swiftfox.data.prefs.PostureProfile
import app.overbay.swiftfox.features.foldable.SiteModeResolver
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.ui.browser.BrowserOverlay
import app.overbay.swiftfox.ui.browser.BrowserTabUi
import app.overbay.swiftfox.ui.browser.BrowserUiState

enum class PinnedTabKind {
    ESSENTIAL,
    PINNED_TAB,
    ZEN_PINNED
}

data class PendingPinCloseTarget(
    val tabId: String,
    val title: String,
    val kind: PinnedTabKind
)

data class SyncedPinnedTabReconciliation(
    val mergedTabs: List<BrowserTabUi>,
    val removedTabIds: List<String>,
    val updatedHomeUrlTabs: List<BrowserTabUi>
)

/**
 * Pure helper rules for Essentials and Pinned tabs living directly on their workspace tiles/rows.
 */
object WorkspaceTabResolver {
    /**
     * Sentinel spaceId used for global (cross-Space) Essential backing tabs so they keep a consistent
     * WebView profile and survive any individual Space deletion or Space reconciliation.
     */
    const val ESSENTIAL_GLOBAL_SPACE_ID = "__essential_global__"

    fun isContainerSeparatedEssentials(
        settings: BrowserSettings,
        allEssentials: List<EssentialEntity>
    ): Boolean {
        val explicit = settings.syncZenSeparateEssentials
        if (explicit != null) return explicit
        return allEssentials.any {
            !it.zenContainerGuid.isNullOrBlank() && it.zenContainerGuid != "default"
        }
    }

    fun resolveEssentialSpaceId(
        essential: EssentialEntity,
        spaces: List<SpaceEntity>,
        activeSpaceId: String,
        settings: BrowserSettings,
        allEssentials: List<EssentialEntity>
    ): String {
        val separated = isContainerSeparatedEssentials(settings, allEssentials)
        if (separated && !essential.zenContainerGuid.isNullOrBlank() && essential.zenContainerGuid != "default") {
            val matchedSpace = spaces.firstOrNull { it.zenContainerGuid == essential.zenContainerGuid }
            if (matchedSpace != null) return matchedSpace.id
            if (spaces.any { it.id == activeSpaceId }) return activeSpaceId
        }
        if (!essential.spaceId.isNullOrBlank() && spaces.any { it.id == essential.spaceId }) {
            return essential.spaceId
        }
        return ESSENTIAL_GLOBAL_SPACE_ID
    }

    /**
     * Resolves the Space ID for a newly opened child/popup tab so tabs spawned from a global
     * Essential tab land in the user's active Space instead of the global Essential sentinel.
     */
    fun resolveChildTabSpaceId(
        parentSpaceId: String?,
        activeSpaceId: String
    ): String {
        return if (parentSpaceId.isNullOrBlank() || parentSpaceId == ESSENTIAL_GLOBAL_SPACE_ID) {
            activeSpaceId
        } else {
            parentSpaceId
        }
    }

    /**
     * Finds an existing blank Start Page tab in the target browsing scope so tapping "New tab"
     * jumps to or stays on that blank tab instead of creating duplicate blank tabs.
     */
    fun findReusableBlankTab(
        tabs: List<BrowserTabUi>,
        activeTabId: String?,
        spaceId: String,
        isPrivate: Boolean
    ): BrowserTabUi? {
        val matching = tabs.filter { tab ->
            tab.isStartPage &&
                !tab.isUnloaded &&
                !tab.isPinned &&
                !tab.isBoundWorkspaceTab &&
                tab.isPrivate == isPrivate &&
                (isPrivate || tab.spaceId == spaceId)
        }
        if (matching.isEmpty()) return null
        return matching.firstOrNull { it.id == activeTabId }
            ?: matching.maxByOrNull { it.lastAccessedAt }
    }

    /**
     * Resets a local pinned tab to its unloaded ("sleeping") representation at its pinned URL.
     */
    fun toUnloadedPinnedTab(tab: BrowserTabUi): BrowserTabUi {
        val homeUrl = tab.pinnedUrl?.takeIf { it.isNotBlank() } ?: tab.url
        val resetHost = OmniboxEngine.extractHost(homeUrl)
        return tab.copy(
            url = homeUrl,
            pinnedUrl = homeUrl,
            title = tab.customTitle?.takeIf { it.isNotBlank() } ?: resetHost.ifBlank { tab.title },
            isUnloaded = true,
            isLoading = false,
            progress = 0,
            canGoBack = false,
            canGoForward = false,
            isPlayingMedia = false,
            isPlayingVideo = false,
            isReaderAvailable = false,
            darkReaderSkippedNative = false,
            loadError = null,
            sessionRevision = tab.sessionRevision + 1
        )
    }

    /**
     * Picks the best fallback active tab after closing or unloading one or more tabs.
     * When [preferredTabId] is provided (e.g., closing a child/popup tab whose parent tab is still
     * loaded), returns directly to that parent tab.
     * Returns null when the active Space has no remaining loaded tab (caller should open a Start Page).
     */
    fun resolveFallbackTabId(
        remainingTabs: List<BrowserTabUi>,
        activeSpaceId: String,
        isPrivateView: Boolean,
        preferredTabId: String? = null,
        allowCrossModePreferred: Boolean = false
    ): String? {
        if (!preferredTabId.isNullOrBlank()) {
            val preferred = remainingTabs.firstOrNull { tab ->
                tab.id == preferredTabId &&
                    !tab.isUnloaded &&
                    (allowCrossModePreferred || tab.isPrivate == isPrivateView) &&
                    (
                        isPrivateView || (
                            !tab.isPrivate && (
                                (tab.isEssentialTab && (tab.spaceId == ESSENTIAL_GLOBAL_SPACE_ID || tab.spaceId == activeSpaceId)) ||
                                    (!tab.isEssentialTab && tab.spaceId == activeSpaceId)
                                )
                            )
                        )
            }
            if (preferred != null) return preferred.id
        }
        if (isPrivateView) {
            return remainingTabs
                .filter { it.isPrivate }
                .maxByOrNull { it.lastAccessedAt }
                ?.id
        }
        return remainingTabs
            .filter { !it.isPrivate && !it.isUnloaded && !it.isEssentialTab && it.spaceId == activeSpaceId }
            .maxByOrNull { it.lastAccessedAt }
            ?.id
    }

    sealed interface BackCloseAction {
        /** Close the active child tab and focus [targetTab] (parent or MRU sibling). */
        data class CloseAndSelectTab(val targetTab: BrowserTabUi) : BackCloseAction

        /** Close the active tab (regular or externally opened) and land on a New Tab page. */
        data object CloseToStartPage : BackCloseAction

        /** Keep the active pinned, Essential, or Zen Pinned tab open and switch to a New Tab page. */
        data object SwitchToStartPage : BackCloseAction
    }

    /**
     * Returns true when the active tab is the freshly-opened external-link tab that should close
     * and return straight to the calling app on system Back (once WebView history is exhausted).
     */
    fun isImmediateExternalReturnTab(state: BrowserUiState): Boolean {
        val active = state.activeTab ?: return false
        return active.openedFromExternalApp &&
            state.immediateExternalReturnTabId == active.id &&
            !active.isPinned &&
            !active.isBoundWorkspaceTab &&
            !active.isStartPage
    }

    /**
     * Resolves what pressing Back at the start of the active tab's history should do:
     * - New Tab / Start Page (`active == null || active.isStartPage`): returns `null` so system Back
     *   can ONLY close/exit Swiftfox from the New Tab page.
     * - Pinned / Essential / Zen Pinned tabs: returns [BackCloseAction.SwitchToStartPage] so the
     *   pinned/bound tab stays open while Back returns to a New Tab page.
     * - Externally-opened tabs ([BrowserTabUi.openedFromExternalApp]): always returns
     *   [BackCloseAction.CloseToStartPage].
     * - Child tabs (non-null [BrowserTabUi.parentTabId]): closes to parent or MRU sibling when
     *   available, otherwise falls back to [BackCloseAction.CloseToStartPage].
     * - Regular standalone tabs (normal or private): returns [BackCloseAction.CloseToStartPage].
     */
    fun resolveBackCloseAction(state: BrowserUiState): BackCloseAction? {
        val active = state.activeTab ?: return null
        if (active.isStartPage) return null
        if (active.isPinned || active.isBoundWorkspaceTab) {
            return BackCloseAction.SwitchToStartPage
        }
        if (active.openedFromExternalApp) {
            return BackCloseAction.CloseToStartPage
        }

        val parentId = active.parentTabId
        if (!parentId.isNullOrBlank()) {
            val activeScopeSpaceId = if (active.isEssentialTab || active.spaceId == ESSENTIAL_GLOBAL_SPACE_ID) {
                state.activeSpaceId
            } else {
                active.spaceId
            }

            // 1. Prefer the parent tab if it is still open, loaded, and valid to return to
            //    (private children may return to a normal parent across modes; normal children
            //    only return to a normal parent in the same Space or an Essential tab in scope).
            for (tab in state.tabs) {
                if (tab.id == parentId && tab.id != active.id && !tab.isUnloaded) {
                    val parentEligible = if (active.isPrivate) {
                        true
                    } else {
                        !tab.isPrivate && (
                            (tab.isEssentialTab && (
                                tab.spaceId == ESSENTIAL_GLOBAL_SPACE_ID ||
                                    tab.spaceId == activeScopeSpaceId ||
                                    (tab.essentialId != null && state.essentialsForSpace(activeScopeSpaceId).any { it.id == tab.essentialId })
                                )) ||
                                (!tab.isEssentialTab && tab.spaceId == activeScopeSpaceId)
                            )
                    }
                    if (parentEligible) return BackCloseAction.CloseAndSelectTab(tab)
                }
            }

            // 2. Parent was closed or unloaded: fall back to the most recently used loaded tab
            //    in the same browsing scope, if any exists.
            var bestFallback: BrowserTabUi? = null
            for (tab in state.tabs) {
                if (tab.id == active.id || tab.isUnloaded) continue
                val eligible = if (active.isPrivate) {
                    tab.isPrivate
                } else {
                    !tab.isPrivate && !tab.isEssentialTab && tab.spaceId == activeScopeSpaceId
                }
                if (eligible && (bestFallback == null || tab.lastAccessedAt > bestFallback.lastAccessedAt)) {
                    bestFallback = tab
                }
            }
            if (bestFallback != null) {
                return BackCloseAction.CloseAndSelectTab(bestFallback)
            }
        }

        // 3. Regular tabs (and child tabs with no remaining parent/sibling in scope) close
        //    cleanly to a New Tab page so system Back only exits Swiftfox from the New Tab page.
        return BackCloseAction.CloseToStartPage
    }

    fun collectLoadedEssentialsAndPinsInScope(state: BrowserUiState): List<BrowserTabUi> {
        if (state.isPrivateView) return emptyList()
        val visibleEssIds = state.activeSpaceEssentials.mapTo(mutableSetOf()) { it.id }
        val visibleZenIds = state.activeSpaceZenPinned.mapTo(mutableSetOf()) { it.id }
        return state.tabs.filter { tab ->
            !tab.isPrivate && !tab.isUnloaded && (
                (tab.essentialId != null && tab.essentialId in visibleEssIds) ||
                    (tab.zenPinnedId != null && tab.zenPinnedId in visibleZenIds) ||
                    (tab.isPinned && !tab.isBoundWorkspaceTab && tab.spaceId == state.activeSpaceId)
                )
        }
    }

    fun hasClosableRegularTabs(state: BrowserUiState): Boolean {
        if (state.isPrivateView) {
            return state.tabs.any { it.isPrivate }
        }
        val regular = state.visibleRegularTabs
        return regular.size > 1 || regular.any { !it.isStartPage }
    }

    fun hasAnythingToCloseAll(state: BrowserUiState): Boolean {
        if (state.isPrivateView) {
            return state.tabs.any { it.isPrivate }
        }
        return collectLoadedEssentialsAndPinsInScope(state).isNotEmpty() || hasClosableRegularTabs(state)
    }

    /**
     * When the user is already looking at a non-private Start Page in the main browser shell and
     * switches to a Space that has no open regular tabs, stay on the Start Page and only change
     * `activeSpaceId` instead of spawning an extra blank tab inside that Space.
     */
    fun shouldKeepStartPageOnSpaceSwitch(
        state: BrowserUiState,
        targetSpaceId: String
    ): Boolean {
        if (state.activeOverlay != BrowserOverlay.NONE || state.isPrivateView) return false
        val active = state.activeTab ?: return false
        if (!active.isStartPage || active.isPrivate) return false
        return state.tabs.none { !it.isPrivate && !it.isUnloaded && !it.isEssentialTab && it.spaceId == targetSpaceId }
    }

    /**
     * Aligns an unpinned Start Page tab's `spaceId` with the currently previewed [activeSpaceId]
     * when the user navigates from the Start Page after switching workspaces there.
     */
    fun resolveNavigationTabSpaceId(
        activeTab: BrowserTabUi,
        activeSpaceId: String
    ): String {
        return if (
            activeTab.isStartPage &&
            !activeTab.isPrivate &&
            !activeTab.isPinned &&
            !activeTab.isBoundWorkspaceTab &&
            activeSpaceId.isNotBlank() &&
            activeSpaceId != ESSENTIAL_GLOBAL_SPACE_ID
        ) {
            activeSpaceId
        } else {
            activeTab.spaceId
        }
    }

    /**
     * Merges synced local pinned tabs from Room into the live in-memory tab list while
     * preserving active WebView state for unchanged pinned tabs and surfacing removed or
     * re-targeted pinned tabs for session resource cleanup/reload.
     */
    fun reconcileSyncedPinnedTabs(
        currentTabs: List<BrowserTabUi>,
        dbPinnedTabs: List<TabEntity>,
        siteOverrides: Map<String, SiteOverrideEntity>,
        postureProfile: PostureProfile
    ): SyncedPinnedTabReconciliation {
        fun isLocalPinned(tab: BrowserTabUi): Boolean =
            !tab.isPrivate && tab.isPinned && tab.essentialId == null && tab.zenPinnedId == null

        val dbPinnedById = dbPinnedTabs.associateBy { it.id }
        val removedTabIds = currentTabs
            .filter { isLocalPinned(it) && it.id !in dbPinnedById }
            .map { it.id }
        val removedSet = removedTabIds.toSet()
        val existingById = currentTabs
            .filterNot { it.id in removedSet }
            .associateBy { it.id }
        val updatedHomeUrlTabs = mutableListOf<BrowserTabUi>()

        val reconciledPinned = dbPinnedTabs
            .sortedWith(compareBy<TabEntity> { it.spaceId }.thenBy { it.sortOrder }.thenByDescending { it.lastAccessedAt })
            .map { entity ->
                val homeUrl = entity.pinnedUrl?.takeIf { it.isNotBlank() } ?: entity.url
                val displayTitle = entity.customTitle?.takeIf { it.isNotBlank() } ?: entity.title
                val prev = existingById[entity.id]
                if (prev != null) {
                    val prevHomeUrl = prev.pinnedUrl?.takeIf { it.isNotBlank() } ?: prev.url
                    val homeUrlChanged = !prevHomeUrl.equals(homeUrl, ignoreCase = false)
                    val updated = if (homeUrlChanged && !prev.isUnloaded) {
                        prev.copy(
                            spaceId = entity.spaceId,
                            isPinned = true,
                            title = entity.title,
                            url = homeUrl,
                            customTitle = displayTitle,
                            customIcon = entity.customIcon,
                            folderId = entity.folderId,
                            sortOrder = entity.sortOrder,
                            pinnedUrl = homeUrl,
                            isUnloaded = true,
                            isLoading = false,
                            progress = 0,
                            canGoBack = false,
                            canGoForward = false,
                            isPlayingMedia = false,
                            isPlayingVideo = false,
                            isReaderAvailable = false,
                            darkReaderSkippedNative = false,
                            loadError = null,
                            sessionRevision = prev.sessionRevision + 1
                        )
                    } else {
                        prev.copy(
                            spaceId = entity.spaceId,
                            isPinned = true,
                            title = if (homeUrlChanged || prev.isUnloaded) entity.title else prev.title,
                            url = if (homeUrlChanged || prev.isUnloaded) homeUrl else prev.url,
                            customTitle = displayTitle,
                            customIcon = entity.customIcon,
                            folderId = entity.folderId,
                            sortOrder = entity.sortOrder,
                            pinnedUrl = homeUrl,
                            isUnloaded = if (homeUrlChanged) true else prev.isUnloaded
                        )
                    }
                    if (homeUrlChanged && !prev.isUnloaded) {
                        updatedHomeUrlTabs += updated
                    }
                    updated
                } else {
                    val host = OmniboxEngine.extractHost(homeUrl)
                    val tabOverride = SiteModeResolver.parseOrNull(entity.siteModeOverride)
                    val siteOverride = SiteModeResolver.parseOrNull(siteOverrides[host]?.siteModeOverride)
                    BrowserTabUi(
                        id = entity.id,
                        spaceId = entity.spaceId,
                        title = entity.title,
                        url = homeUrl,
                        isPrivate = false,
                        isPinned = true,
                        essentialId = null,
                        zenPinnedId = null,
                        isUnloaded = true,
                        pinnedUrl = homeUrl,
                        customIcon = entity.customIcon,
                        customTitle = displayTitle,
                        folderId = entity.folderId,
                        sortOrder = entity.sortOrder,
                        siteModeOverride = tabOverride,
                        resolvedSiteMode = SiteModeResolver.resolve(tabOverride, siteOverride, postureProfile),
                        lastAccessedAt = entity.lastAccessedAt
                    )
                }
            }

        val otherTabs = currentTabs.filter { !isLocalPinned(it) && it.id !in dbPinnedById }
        return SyncedPinnedTabReconciliation(
            mergedTabs = reconciledPinned + otherTabs,
            removedTabIds = removedTabIds,
            updatedHomeUrlTabs = updatedHomeUrlTabs
        )
    }
}
