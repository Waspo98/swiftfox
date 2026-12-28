package app.overbay.swiftfox.ui.tabs

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.overbay.swiftfox.data.db.EssentialEntity
import app.overbay.swiftfox.data.db.PinnedFolderEntity
import app.overbay.swiftfox.data.db.SpaceEntity
import app.overbay.swiftfox.data.db.ZenPinnedItemEntity
import app.overbay.swiftfox.ui.browser.BrowserTabUi
import app.overbay.swiftfox.ui.browser.BrowserUiState
import app.overbay.swiftfox.ui.components.DragAxis
import app.overbay.swiftfox.ui.components.EditorialFooterActionGlyph
import app.overbay.swiftfox.ui.components.EditorialSpaceFooterGlyph
import app.overbay.swiftfox.ui.components.ReorderModeBanner
import app.overbay.swiftfox.ui.components.SpaceIconGlyph
import app.overbay.swiftfox.ui.components.dragReorderContainer
import app.overbay.swiftfox.ui.components.dragReorderItem
import app.overbay.swiftfox.ui.components.parseSpaceColorHexOrNull
import app.overbay.swiftfox.ui.components.rememberDragReorderController
import app.overbay.swiftfox.ui.icons.rounded.ChevronRight
import app.overbay.swiftfox.ui.icons.rounded.CreateNewFolder
import app.overbay.swiftfox.ui.icons.rounded.Shield
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxBrandAppearance
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxColors
import app.overbay.swiftfox.ui.theme.SwiftfoxAppIcon
import app.overbay.swiftfox.ui.theme.SwiftfoxEmblem
import app.overbay.swiftfox.ui.theme.SwiftfoxEmblemVariant
import app.overbay.swiftfox.ui.theme.rememberReduceMotion
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun ColumnScope.UnifiedSpacesSidebarContent(
    state: BrowserUiState,
    isOverlayDrawer: Boolean,
    isExpandedTarget: Boolean,
    expandProgressProvider: () -> Float,
    expandedContentWidthDp: Dp,
    reorderMode: SidebarReorderMode,
    reorderingFolderId: String?,
    onExitReorderMode: () -> Unit,
    onToggleExpanded: () -> Unit,
    onCloseDrawer: () -> Unit,
    onSelectSpace: (String) -> Unit,
    onTogglePrivate: (Boolean) -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onCreateTab: () -> Unit,
    onCreatePrivateTab: () -> Unit,
    onRequestCreateSpace: () -> Unit,
    onRequestCreateFolder: () -> Unit,
    onRequestCloseAll: () -> Unit,
    onLongPressSpace: (SpaceEntity) -> Unit,
    onLongPressEssential: (EssentialEntity) -> Unit,
    onOpenLocalFolderQuickPick: (String) -> Unit,
    onOpenZenFolderQuickPick: (spaceId: String, folderName: String) -> Unit,
    onLongPressFolder: (PinnedFolderEntity) -> Unit,
    onLongPressTab: (BrowserTabUi) -> Unit,
    onLongPressZenPinned: (ZenPinnedItemEntity) -> Unit,
    itemCallbacks: WorkspaceItemCallbacks,
    showToolbarInSidebar: Boolean = false,
    toolbarCallbacks: SidebarToolbarCallbacks? = null
) {
    val foxColors = LocalSwiftfoxColors.current
    val brandAppearance = LocalSwiftfoxBrandAppearance.current
    val reduceMotion = rememberReduceMotion()
    val emblemVariant = if (state.isPrivateView) {
        SwiftfoxEmblemVariant.PURPLE
    } else {
        brandAppearance.effectiveEmblemVariant
    }
    val activeSpace = state.activeSpace

    // Derived workspace collections (shared across collapsed & expanded states — single tree, single scroll state)
    val essentials = remember(
        state.essentials,
        state.spaces,
        state.activeSpaceId,
        state.isPrivateView,
        state.settings.syncZenSeparateEssentials
    ) {
        state.activeSpaceEssentials
    }
    val localPinnedEntries = remember(
        state.pinnedFolders,
        state.tabs,
        state.activeSpaceId,
        state.isPrivateView
    ) {
        if (state.isPrivateView) emptyList()
        else WorkspacePinnedFolderLogic.buildLocalPinnedDisplayList(
            folders = state.pinnedFolders,
            pinnedTabs = state.tabs,
            spaceId = state.activeSpaceId
        )
    }
    val activeReorderingFolderTabs = remember(localPinnedEntries, reorderingFolderId) {
        if (reorderingFolderId == null) emptyList()
        else {
            (localPinnedEntries.firstOrNull {
                it is SidebarPinnedEntry.FolderGroup && it.folder.id == reorderingFolderId
            } as? SidebarPinnedEntry.FolderGroup)?.tabs.orEmpty()
        }
    }
    val zenPinned = remember(state.zenPinnedItems, state.activeSpaceId, state.isPrivateView) {
        state.activeSpaceZenPinned
    }
    val zenPinnedEntries = remember(zenPinned, state.activeSpaceId, state.isPrivateView) {
        if (state.isPrivateView) emptyList()
        else WorkspacePinnedFolderLogic.buildZenPinnedDisplayList(zenPinned, state.activeSpaceId)
    }
    val regularTabs = remember(state.tabs, state.activeSpaceId, state.isPrivateView) {
        state.visibleRegularTabs
    }
    val tabByEssentialId = remember(state.tabs) {
        buildMap {
            for (tab in state.tabs) {
                val essId = tab.essentialId
                if (!tab.isPrivate && essId != null && !containsKey(essId)) {
                    put(essId, tab)
                }
            }
        }
    }
    val tabByZenPinnedId = remember(state.tabs) {
        buildMap {
            for (tab in state.tabs) {
                val zenId = tab.zenPinnedId
                if (!tab.isPrivate && zenId != null && !containsKey(zenId)) {
                    put(zenId, tab)
                }
            }
        }
    }

    // Drag-and-drop reorder controllers (active only in expanded Reorder Mode)
    val spacesReorder = rememberDragReorderController(
        sourceItems = state.spaces,
        keyOf = { it.id },
        axis = DragAxis.HORIZONTAL,
        onCommitOrder = itemCallbacks.onReorderSpaces,
        enabled = reorderMode == SidebarReorderMode.SPACES
    )
    val essentialsReorder = rememberDragReorderController(
        sourceItems = essentials,
        keyOf = { it.id },
        axis = DragAxis.BOTH,
        onCommitOrder = itemCallbacks.onReorderEssentials,
        enabled = reorderMode == SidebarReorderMode.ESSENTIALS
    )
    val topLevelPinnedReorder = rememberDragReorderController(
        sourceItems = localPinnedEntries,
        keyOf = { it.entryKey },
        axis = DragAxis.VERTICAL,
        onCommitOrder = itemCallbacks.onReorderTopLevelPinned,
        enabled = reorderMode == SidebarReorderMode.PINNED_TABS
    )
    val folderTabsReorder = rememberDragReorderController(
        sourceItems = activeReorderingFolderTabs,
        keyOf = { it.id },
        axis = DragAxis.VERTICAL,
        onCommitOrder = { ids ->
            reorderingFolderId?.let { folderId ->
                itemCallbacks.onReorderFolderPinnedTabs(folderId, ids)
            }
        },
        enabled = reorderMode == SidebarReorderMode.FOLDER_TABS && reorderingFolderId != null
    )
    val zenPinnedReorder = rememberDragReorderController(
        sourceItems = zenPinned,
        keyOf = { it.id },
        axis = DragAxis.VERTICAL,
        onCommitOrder = itemCallbacks.onReorderZenPinned,
        enabled = reorderMode == SidebarReorderMode.ZEN_PINNED
    )
    val openTabsReorder = rememberDragReorderController(
        sourceItems = regularTabs,
        keyOf = { it.id },
        axis = DragAxis.VERTICAL,
        onCommitOrder = { ids -> itemCallbacks.onReorderTabs(ids, false) },
        enabled = reorderMode == SidebarReorderMode.OPEN_TABS
    )

    // 1. Unified morphing header: emblem + active Space title + rotating collapse/expand chevron (or close)
    MorphingSidebarHeader(
        expandProgressProvider = expandProgressProvider,
        expandedContentWidthDp = expandedContentWidthDp,
        emblem = {
            if (!state.isPrivateView && brandAppearance.syncInApp) {
                SwiftfoxAppIcon(
                    size = 26.dp,
                    variant = brandAppearance.effectiveAppIconVariant,
                    isLightBackground = brandAppearance.effectiveAppIconLightBackground
                )
            } else {
                SwiftfoxEmblem(
                    size = 25.dp,
                    variant = emblemVariant,
                    isLightBackground = !state.isPrivateView && brandAppearance.isLightChrome
                )
            }
        },
        title = {
            Text(
                text = if (state.isPrivateView) "Private" else (activeSpace?.name ?: "Spaces"),
                style = MaterialTheme.typography.titleMedium,
                color = if (state.isPrivateView) foxColors.privateAccent else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        actionButton = {
            IconButton(
                onClick = if (isOverlayDrawer) onCloseDrawer else onToggleExpanded,
                modifier = Modifier.size(48.dp)
            ) {
                if (isOverlayDrawer) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close Spaces sidebar"
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = if (isExpandedTarget) "Collapse Spaces sidebar" else "Expand Spaces sidebar",
                        modifier = Modifier.graphicsLayer {
                            rotationZ = 180f * expandProgressProvider()
                        }
                    )
                }
            }
        }
    )

    // Optional Zen-style single-toolbar section embedded directly inside the docked sidebar
    if (showToolbarInSidebar && !isOverlayDrawer && toolbarCallbacks != null) {
        MorphingSidebarToolbarSection(
            state = state,
            expandProgressProvider = expandProgressProvider,
            expandedContentWidthDp = expandedContentWidthDp,
            callbacks = toolbarCallbacks
        )
    }

    // Active reorder mode banner for list/grid sections
    val isVerticalListReordering = reorderMode == SidebarReorderMode.ESSENTIALS ||
        reorderMode == SidebarReorderMode.PINNED_TABS ||
        reorderMode == SidebarReorderMode.FOLDER_TABS ||
        reorderMode == SidebarReorderMode.ZEN_PINNED ||
        reorderMode == SidebarReorderMode.OPEN_TABS
    if (isVerticalListReordering) {
        val bannerText = when (reorderMode) {
            SidebarReorderMode.ESSENTIALS -> "Drag essentials to reorder"
            SidebarReorderMode.PINNED_TABS -> "Drag folders & pinned tabs"
            SidebarReorderMode.FOLDER_TABS -> "Drag folder tabs to reorder"
            SidebarReorderMode.ZEN_PINNED -> "Drag synced pinned"
            SidebarReorderMode.OPEN_TABS -> "Drag tabs to reorder"
            SidebarReorderMode.SPACES, SidebarReorderMode.NONE -> "Drag to reorder"
        }
        ReorderModeBanner(
            visible = true,
            label = bannerText,
            onDone = onExitReorderMode
        )
    }

    // 2. Single unified scrollable LazyColumn (scroll state preserved 1:1 across rail <-> sidebar morph)
    val displayedEssentials = if (reorderMode == SidebarReorderMode.ESSENTIALS) essentialsReorder.items.toList() else essentials
    val displayedTopLevelPinned = if (reorderMode == SidebarReorderMode.PINNED_TABS) topLevelPinnedReorder.items.toList() else localPinnedEntries
    val displayedZenPinned = if (reorderMode == SidebarReorderMode.ZEN_PINNED) zenPinnedReorder.items.toList() else zenPinned
    val displayedRegularTabs = if (reorderMode == SidebarReorderMode.OPEN_TABS) openTabsReorder.items.toList() else regularTabs
    val expandedChildWidthDp = if (isOverlayDrawer) {
        0.dp
    } else {
        (expandedContentWidthDp - 16.dp).coerceAtLeast(120.dp)
    }
    val itemFadeInSpec = remember(reduceMotion) {
        if (reduceMotion) null else tween<Float>(160)
    }
    val itemFadeOutSpec = remember(reduceMotion) {
        if (reduceMotion) null else tween<Float>(140)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f),
        userScrollEnabled = !isVerticalListReordering,
        verticalArrangement = Arrangement.Top
    ) {
        // 2a. Essentials: smoothly reflows between 1-column rail stack and 4-column grid
        if (!state.isPrivateView && displayedEssentials.isNotEmpty()) {
            item(key = "sidebar_essentials_grid", contentType = "sidebar_essentials_grid") {
                val isReorderingEss = reorderMode == SidebarReorderMode.ESSENTIALS
                val draggingIdx = if (isReorderingEss) {
                    displayedEssentials.indexOfFirst { it.id == essentialsReorder.draggingKey }
                } else {
                    -1
                }
                MorphingEssentialsGrid(
                    expandProgressProvider = expandProgressProvider,
                    expandedContentWidthDp = expandedContentWidthDp,
                    draggingIndex = draggingIdx,
                    modifier = Modifier
                        .dragReorderContainer(
                            enabled = isReorderingEss,
                            controller = essentialsReorder
                        )
                        .padding(bottom = 8.dp)
                ) {
                    displayedEssentials.forEach { ess ->
                        key(ess.id) {
                            val boundTab = tabByEssentialId[ess.id]
                            SidebarEssentialTile(
                                essential = ess,
                                isLoaded = boundTab != null,
                                isActive = boundTab != null && boundTab.id == state.activeTabId,
                                isPlayingMedia = boundTab?.isPlayingMedia == true,
                                isReorderMode = isReorderingEss,
                                onClick = {
                                    if (!isReorderingEss) itemCallbacks.onActivateEssential(ess.id)
                                },
                                onLongClick = {
                                    if (!isReorderingEss) onLongPressEssential(ess)
                                },
                                modifier = Modifier.dragReorderItem(
                                    key = ess.id,
                                    enabled = isReorderingEss,
                                    controller = essentialsReorder,
                                    handlePointerInput = false
                                )
                            )
                        }
                    }
                }
            }
        }

        // 2b. Dedicated Arc/Zen Pinned Tabs section (local folders + local pins + Zen synced pins)
        if (!state.isPrivateView && (displayedTopLevelPinned.isNotEmpty() || displayedZenPinned.isNotEmpty())) {
            item(key = "pinned_section_header", contentType = "sidebar_section_header") {
                MorphingExpandHeightSlot(
                    expandProgressProvider = expandProgressProvider,
                    expandedContentWidthDp = expandedContentWidthDp,
                    bottomSpacingDp = 4.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Pinned",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (!isVerticalListReordering) {
                            IconButton(
                                onClick = onRequestCreateFolder,
                                enabled = isExpandedTarget,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CreateNewFolder,
                                    contentDescription = "New pinned folder",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            displayedTopLevelPinned.forEach { entry ->
                when (entry) {
                    is SidebarPinnedEntry.FolderGroup -> {
                        val folder = entry.folder
                        val isReorderingTopLevel = reorderMode == SidebarReorderMode.PINNED_TABS
                        val isReorderingThisFolderTabs = reorderMode == SidebarReorderMode.FOLDER_TABS &&
                            reorderingFolderId == folder.id
                        val hasActiveChild = entry.tabs.any { !it.isUnloaded && it.id == state.activeTabId }
                        val hasLoadedChild = entry.tabs.any { !it.isUnloaded }
                        val isExpandedInUi = (folder.isExpanded || isReorderingThisFolderTabs) && !isReorderingTopLevel

                        item(
                            key = entry.entryKey,
                            contentType = "sidebar_pinned_folder_row"
                        ) {
                            MorphingSidebarFolderRow(
                                name = folder.name,
                                itemCount = entry.tabs.size,
                                customIcon = folder.customIcon,
                                isFolderExpanded = isExpandedInUi,
                                isSyncedZenFolder = false,
                                hasActiveChild = hasActiveChild,
                                hasLoadedChild = hasLoadedChild,
                                isReorderMode = isReorderingTopLevel,
                                isExpandedTarget = isExpandedTarget,
                                expandProgressProvider = expandProgressProvider,
                                expandedContentWidthDp = expandedContentWidthDp,
                                onToggleExpand = {
                                    if (!isReorderingTopLevel && !isReorderingThisFolderTabs) {
                                        itemCallbacks.onTogglePinnedFolderExpanded(folder.id)
                                    }
                                },
                                onOpenQuickPick = { onOpenLocalFolderQuickPick(folder.id) },
                                onLongPress = {
                                    if (!isVerticalListReordering) onLongPressFolder(folder)
                                },
                                modifier = Modifier
                                    .then(
                                        if (!isReorderingTopLevel) {
                                            Modifier.animateItem(
                                                fadeInSpec = itemFadeInSpec,
                                                placementSpec = null,
                                                fadeOutSpec = itemFadeOutSpec
                                            )
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .dragReorderItem(
                                        key = entry.entryKey,
                                        enabled = isReorderingTopLevel,
                                        controller = topLevelPinnedReorder
                                    )
                            )
                        }

                        item(
                            key = "folder_children_${folder.id}",
                            contentType = "sidebar_folder_children"
                        ) {
                            val childTabs = if (isReorderingThisFolderTabs) {
                                folderTabsReorder.items.toList()
                            } else {
                                entry.tabs
                            }
                            FolderChildrenExpandBox(
                                isFolderExpanded = isExpandedInUi,
                                sidebarExpandProgressProvider = expandProgressProvider,
                                isReorderingChildren = isReorderingThisFolderTabs,
                                reduceMotion = reduceMotion
                            ) { effectiveProgressProvider ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .dragReorderContainer(
                                            enabled = isReorderingThisFolderTabs,
                                            controller = folderTabsReorder
                                        )
                                ) {
                                    if (childTabs.isEmpty()) {
                                        Text(
                                            text = "Empty folder · Long-press a pin to add",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                            modifier = Modifier
                                                .folderChildUnfold(0, effectiveProgressProvider)
                                                .padding(start = 26.dp, top = 2.dp, bottom = 8.dp)
                                        )
                                    } else {
                                        childTabs.forEachIndexed { index, tab ->
                                            key(tab.id) {
                                                MorphingSidebarTabRow(
                                                    tab = tab,
                                                    isActive = !tab.isUnloaded && tab.id == state.activeTabId,
                                                    isPinnedStyle = true,
                                                    isLoaded = !tab.isUnloaded,
                                                    isReorderMode = isReorderingThisFolderTabs,
                                                    isExpandedTarget = isExpandedTarget,
                                                    expandProgressProvider = { 1f },
                                                    expandedContentWidthDp = expandedChildWidthDp,
                                                    onSelect = {
                                                        if (!isReorderingThisFolderTabs) itemCallbacks.onActivatePinnedTab(tab.id)
                                                    },
                                                    onLongPress = {
                                                        if (!isVerticalListReordering) onLongPressTab(tab)
                                                    },
                                                    onClose = { itemCallbacks.onClosePinnedTab(tab.id) },
                                                    modifier = Modifier
                                                        .padding(start = 16.dp)
                                                        .folderChildUnfold(
                                                            index = index,
                                                            effectiveProgressProvider = effectiveProgressProvider,
                                                            enabled = !isReorderingThisFolderTabs
                                                        )
                                                        .dragReorderItem(
                                                            key = tab.id,
                                                            enabled = isReorderingThisFolderTabs,
                                                            controller = folderTabsReorder,
                                                            handlePointerInput = false
                                                        )
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    is SidebarPinnedEntry.StandalonePin -> {
                        val tab = entry.tab
                        val isReorderingPinned = reorderMode == SidebarReorderMode.PINNED_TABS
                        item(
                            key = "pinned_${tab.id}",
                            contentType = "sidebar_pinned_tab_row"
                        ) {
                            MorphingSidebarTabRow(
                                tab = tab,
                                isActive = !tab.isUnloaded && tab.id == state.activeTabId,
                                isPinnedStyle = true,
                                isLoaded = !tab.isUnloaded,
                                isReorderMode = isReorderingPinned,
                                isExpandedTarget = isExpandedTarget,
                                expandProgressProvider = expandProgressProvider,
                                expandedContentWidthDp = expandedContentWidthDp,
                                onSelect = {
                                    if (!isReorderingPinned && reorderMode != SidebarReorderMode.FOLDER_TABS) {
                                        itemCallbacks.onActivatePinnedTab(tab.id)
                                    }
                                },
                                onLongPress = {
                                    if (!isVerticalListReordering) onLongPressTab(tab)
                                },
                                onClose = { itemCallbacks.onClosePinnedTab(tab.id) },
                                modifier = Modifier
                                    .then(
                                        if (!isReorderingPinned) {
                                            Modifier.animateItem(
                                                fadeInSpec = itemFadeInSpec,
                                                placementSpec = null,
                                                fadeOutSpec = itemFadeOutSpec
                                            )
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .dragReorderItem(
                                        key = entry.entryKey,
                                        enabled = isReorderingPinned,
                                        controller = topLevelPinnedReorder
                                    )
                            )
                        }
                    }
                }
            }

            if (reorderMode == SidebarReorderMode.ZEN_PINNED) {
                items(
                    items = displayedZenPinned,
                    key = { "zen_${it.id}" },
                    contentType = { "sidebar_zen_pinned_row" }
                ) { item ->
                    val boundTab = tabByZenPinnedId[item.id]
                    MorphingSidebarZenPinnedRow(
                        item = item,
                        boundTab = boundTab,
                        isActive = boundTab != null && boundTab.id == state.activeTabId,
                        isReorderMode = true,
                        expandProgressProvider = expandProgressProvider,
                        expandedContentWidthDp = expandedContentWidthDp,
                        onClick = {},
                        onLongPress = {},
                        modifier = Modifier.dragReorderItem(
                            key = item.id,
                            enabled = true,
                            controller = zenPinnedReorder
                        )
                    )
                }
            } else {
                zenPinnedEntries.forEach { zenEntry ->
                    when (zenEntry) {
                        is SidebarZenPinnedEntry.FolderGroup -> {
                            val isExpanded = state.isZenFolderExpanded(state.activeSpaceId, zenEntry.folderName)
                            val hasActive = zenEntry.items.any { item ->
                                val bound = tabByZenPinnedId[item.id]
                                bound != null && bound.id == state.activeTabId
                            }
                            val hasLoaded = zenEntry.items.any { item -> tabByZenPinnedId[item.id] != null }
                            item(
                                key = zenEntry.entryKey,
                                contentType = "sidebar_zen_folder_row"
                            ) {
                                MorphingSidebarFolderRow(
                                    name = zenEntry.folderName,
                                    itemCount = zenEntry.items.size,
                                    customIcon = null,
                                    isFolderExpanded = isExpanded,
                                    isSyncedZenFolder = true,
                                    hasActiveChild = hasActive,
                                    hasLoadedChild = hasLoaded,
                                    isReorderMode = false,
                                    isExpandedTarget = isExpandedTarget,
                                    expandProgressProvider = expandProgressProvider,
                                    expandedContentWidthDp = expandedContentWidthDp,
                                    onToggleExpand = {
                                        if (!isVerticalListReordering) {
                                            itemCallbacks.onToggleZenFolderExpanded(state.activeSpaceId, zenEntry.folderName)
                                        }
                                    },
                                    onOpenQuickPick = {
                                        onOpenZenFolderQuickPick(state.activeSpaceId, zenEntry.folderName)
                                    },
                                    onLongPress = null,
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = itemFadeInSpec,
                                        placementSpec = null,
                                        fadeOutSpec = itemFadeOutSpec
                                    )
                                )
                            }
                            item(
                                key = "zen_folder_children_${zenEntry.entryKey}",
                                contentType = "sidebar_zen_folder_children"
                            ) {
                                FolderChildrenExpandBox(
                                    isFolderExpanded = isExpanded,
                                    sidebarExpandProgressProvider = expandProgressProvider,
                                    isReorderingChildren = false,
                                    reduceMotion = reduceMotion
                                ) { effectiveProgressProvider ->
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        zenEntry.items.forEachIndexed { index, item ->
                                            key(item.id) {
                                                val boundTab = tabByZenPinnedId[item.id]
                                                MorphingSidebarZenPinnedRow(
                                                    item = item,
                                                    boundTab = boundTab,
                                                    isActive = boundTab != null && boundTab.id == state.activeTabId,
                                                    isReorderMode = false,
                                                    expandProgressProvider = { 1f },
                                                    expandedContentWidthDp = expandedChildWidthDp,
                                                    showFolderSubtitle = false,
                                                    onClick = {
                                                        if (!isVerticalListReordering) itemCallbacks.onActivateZenPinned(item.id)
                                                    },
                                                    onLongPress = {
                                                        if (!isVerticalListReordering) onLongPressZenPinned(item)
                                                    },
                                                    modifier = Modifier
                                                        .padding(start = 16.dp)
                                                        .folderChildUnfold(index, effectiveProgressProvider)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        is SidebarZenPinnedEntry.StandaloneItem -> {
                            val item = zenEntry.item
                            val boundTab = tabByZenPinnedId[item.id]
                            item(
                                key = "zen_${item.id}",
                                contentType = "sidebar_zen_pinned_row"
                            ) {
                                MorphingSidebarZenPinnedRow(
                                    item = item,
                                    boundTab = boundTab,
                                    isActive = boundTab != null && boundTab.id == state.activeTabId,
                                    isReorderMode = false,
                                    expandProgressProvider = expandProgressProvider,
                                    expandedContentWidthDp = expandedContentWidthDp,
                                    onClick = {
                                        if (!isVerticalListReordering) itemCallbacks.onActivateZenPinned(item.id)
                                    },
                                    onLongPress = {
                                        if (!isVerticalListReordering) onLongPressZenPinned(item)
                                    },
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = itemFadeInSpec,
                                        placementSpec = null,
                                        fadeOutSpec = itemFadeOutSpec
                                    )
                                )
                            }
                        }
                    }
                }
            }

            item(key = "pinned_section_divider", contentType = "sidebar_divider") {
                MorphingExpandHeightSlot(
                    expandProgressProvider = expandProgressProvider,
                    expandedContentWidthDp = expandedContentWidthDp,
                    bottomSpacingDp = 4.dp
                ) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                }
            }
        }

        // 2c. Open / Private Tabs header with Close all button
        val canCloseAll = !isVerticalListReordering && WorkspaceTabResolver.hasAnythingToCloseAll(state)
        if (displayedRegularTabs.isNotEmpty() || canCloseAll) {
            item(key = "open_tabs_header", contentType = "sidebar_section_header") {
                MorphingExpandHeightSlot(
                    expandProgressProvider = expandProgressProvider,
                    expandedContentWidthDp = expandedContentWidthDp,
                    bottomSpacingDp = 4.dp
                ) {
                    WorkspaceTabsHeaderRow(
                        title = if (state.isPrivateView) "Private tabs" else "Open tabs",
                        showCloseAll = canCloseAll,
                        isPrivate = state.isPrivateView,
                        onClickCloseAll = onRequestCloseAll
                    )
                }
            }
        }

        // 2d. Open / Private Tabs list
        items(
            items = displayedRegularTabs,
            key = { it.id },
            contentType = { "sidebar_tab_row" }
        ) { tab ->
            val isReorderingTabs = reorderMode == SidebarReorderMode.OPEN_TABS
            MorphingSidebarTabRow(
                tab = tab,
                isActive = !tab.isUnloaded && tab.id == state.activeTabId,
                isPinnedStyle = false,
                isLoaded = !tab.isUnloaded,
                isReorderMode = isReorderingTabs,
                isExpandedTarget = isExpandedTarget,
                expandProgressProvider = expandProgressProvider,
                expandedContentWidthDp = expandedContentWidthDp,
                onSelect = { if (!isReorderingTabs) onSelectTab(tab.id) },
                onLongPress = { if (!isReorderingTabs) onLongPressTab(tab) },
                onClose = { onCloseTab(tab.id) },
                modifier = Modifier
                    .then(
                        if (!isReorderingTabs) {
                            Modifier.animateItem(
                                fadeInSpec = itemFadeInSpec,
                                placementSpec = null,
                                fadeOutSpec = itemFadeOutSpec
                            )
                        } else {
                            Modifier
                        }
                    )
                    .dragReorderItem(
                        key = tab.id,
                        enabled = isReorderingTabs,
                        controller = openTabsReorder
                    )
            )
        }
    }

    // 3. Always-reachable New Tab + Private Tab actions (morphs from stacked rail buttons <-> side-by-side row)
    val newTabIsPrivate = state.isPrivateView
    val newTabContainerColor = if (newTabIsPrivate) {
        foxColors.privateAccent
    } else {
        MaterialTheme.colorScheme.primary
    }
    val newTabContentColor = if (newTabIsPrivate) {
        foxColors.onPrivateAccent
    } else {
        MaterialTheme.colorScheme.onPrimary
    }
    val newTabLabel = if (newTabIsPrivate) "Private tab" else "New tab"

    MorphingNewTabActions(
        showPrivateButton = !newTabIsPrivate,
        expandProgressProvider = expandProgressProvider,
        newTabButton = {
            Surface(
                onClick = onCreateTab,
                shape = RoundedCornerShape(20.dp),
                color = newTabContainerColor,
                contentColor = newTabContentColor,
                modifier = Modifier.fillMaxSize()
            ) {
                MorphingNewTabButtonContent(
                    label = newTabLabel,
                    expandProgressProvider = expandProgressProvider
                )
            }
        },
        privateButton = {
            Surface(
                onClick = onCreatePrivateTab,
                shape = RoundedCornerShape(16.dp),
                color = foxColors.privateContainer,
                contentColor = foxColors.privateAccent,
                modifier = Modifier.fillMaxSize()
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = "New private tab",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    )

    // 4. Bottom Editorial Spaces Switcher & Private Toggle (anchored in thumb reach in both collapsed & expanded modes)
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f))

    if (reorderMode == SidebarReorderMode.SPACES) {
        ReorderModeBanner(
            visible = true,
            label = "Drag Spaces",
            onDone = onExitReorderMode
        )
    }

    val isReorderingSpaces = reorderMode == SidebarReorderMode.SPACES
    val displayedSpaces = if (isReorderingSpaces) spacesReorder.items.toList() else state.spaces
    val verticalSpacesScrollState = rememberScrollState()
    val horizontalSpacesScrollState = rememberScrollState()
    val spaceStridePx = with(LocalDensity.current) { 56.dp.roundToPx() }
    val dividerExtraPx = with(LocalDensity.current) { 17.dp.roundToPx() }

    // Keep inactive scroll axis reset so vertical <-> horizontal morph always aligns cleanly at origin
    LaunchedEffect(isExpandedTarget) {
        if (isExpandedTarget) {
            if (verticalSpacesScrollState.value != 0) verticalSpacesScrollState.scrollTo(0)
        } else {
            if (horizontalSpacesScrollState.value != 0) horizontalSpacesScrollState.scrollTo(0)
        }
    }

    // Auto-scroll active Space into view once the morph settles on the target axis
    LaunchedEffect(state.activeSpaceId, state.isPrivateView, displayedSpaces.size, isExpandedTarget, isReorderingSpaces) {
        if (isReorderingSpaces) return@LaunchedEffect
        val targetIndex = if (state.isPrivateView) {
            displayedSpaces.size
        } else {
            displayedSpaces.indexOfFirst { it.id == state.activeSpaceId }
        }
        if (targetIndex < 0) return@LaunchedEffect

        val targetProgress = if (isExpandedTarget) 1f else 0f
        if (!reduceMotion && abs(expandProgressProvider() - targetProgress) >= 0.01f) {
            delay(SIDEBAR_MORPH_DURATION_MS.toLong())
            // Honor scaled Animator duration scales and frame drops without waking per-frame mid-morph
            while (abs(expandProgressProvider() - targetProgress) >= 0.01f) {
                withFrameNanos { }
            }
        }
        // Let the settled layout pass complete so ScrollState.maxValue and viewportSize are current
        withFrameNanos { }

        val activeScrollState = if (isExpandedTarget) horizontalSpacesScrollState else verticalSpacesScrollState
        val viewport = activeScrollState.viewportSize
        if (viewport > 0) {
            val dividerOffset = if (isExpandedTarget && state.isPrivateView) dividerExtraPx else 0
            val targetOffset = (targetIndex * spaceStridePx + dividerOffset).coerceAtLeast(0)
            val current = activeScrollState.value
            if (targetOffset < current || targetOffset + spaceStridePx > current + viewport) {
                val dest = (targetOffset - viewport / 3).coerceIn(0, activeScrollState.maxValue)
                if (reduceMotion) {
                    activeScrollState.scrollTo(dest)
                } else {
                    activeScrollState.animateScrollTo(dest)
                }
            }
        }
    }

    val verticalIndicatorProvider = remember(expandProgressProvider) {
        { 1f - expandProgressProvider() }
    }

    MorphingBottomSpacesSwitcher(
        expandProgressProvider = expandProgressProvider,
        isExpandedTarget = isExpandedTarget,
        isReorderingSpaces = isReorderingSpaces,
        spacesCount = displayedSpaces.size,
        verticalScrollState = verticalSpacesScrollState,
        horizontalScrollState = horizontalSpacesScrollState,
        modifier = Modifier.dragReorderContainer(
            enabled = isReorderingSpaces,
            controller = spacesReorder
        )
    ) {
        displayedSpaces.forEach { space ->
            key(space.id) {
                val selected = !state.isPrivateView && state.activeSpaceId == space.id
                EditorialSpaceFooterGlyph(
                    selected = selected,
                    accentColor = MaterialTheme.colorScheme.primary,
                    contentDescriptionText = "${space.name} Space",
                    onClick = { if (!isReorderingSpaces) onSelectSpace(space.id) },
                    onLongClick = { if (!isReorderingSpaces) onLongPressSpace(space) },
                    isReorderMode = isReorderingSpaces,
                    themeDotColor = parseSpaceColorHexOrNull(space.themeColorHex),
                    verticalIndicatorProgressProvider = verticalIndicatorProvider,
                    modifier = Modifier.dragReorderItem(
                        key = space.id,
                        enabled = isReorderingSpaces,
                        controller = spacesReorder,
                        handlePointerInput = false
                    )
                ) { glyphTint ->
                    SpaceIconGlyph(
                        iconKey = space.iconKey,
                        tint = glyphTint,
                        size = 20.dp
                    )
                }
            }
        }

        if (!isReorderingSpaces) {
            Box(
                modifier = Modifier
                    .layoutId("space_divider")
                    .padding(horizontal = 4.dp)
                    .width(1.dp)
                    .height(18.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            )

            EditorialSpaceFooterGlyph(
                selected = state.isPrivateView,
                accentColor = foxColors.privateAccent,
                contentDescriptionText = "Private Space",
                onClick = { onTogglePrivate(!state.isPrivateView) },
                verticalIndicatorProgressProvider = verticalIndicatorProvider,
                modifier = Modifier.layoutId("space_private")
            ) { glyphTint ->
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = glyphTint,
                    modifier = Modifier.size(20.dp)
                )
            }

            EditorialFooterActionGlyph(
                icon = Icons.Rounded.Add,
                contentDescription = "New Space",
                onClick = { if (isExpandedTarget) onRequestCreateSpace() },
                modifier = Modifier.layoutId("space_add")
            )
        }
    }
}

@Composable
private fun MorphingNewTabButtonContent(
    label: String,
    expandProgressProvider: () -> Float
) {
    Layout(
        content = {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = label,
                modifier = Modifier
                    .layoutId("plus_icon")
                    .size(20.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.layoutId("plus_label")
            )
        },
        modifier = Modifier.fillMaxSize()
    ) { measurables, constraints ->
        val p = expandProgressProvider().coerceIn(0f, 1f)
        val loose = Constraints()
        val iconPlaceable = measurables.first { it.layoutId == "plus_icon" }.measure(loose)
        val labelPlaceable = measurables.first { it.layoutId == "plus_label" }.measure(loose)

        val gapPx = 8.dp.roundToPx()
        val w = constraints.maxWidth
        val h = constraints.maxHeight

        val collapsedIconX = ((w - iconPlaceable.width) / 2f).coerceAtLeast(0f)
        val expandedGroupW = iconPlaceable.width + gapPx + labelPlaceable.width
        val expandedIconX = ((w - expandedGroupW) / 2f).coerceAtLeast(0f)
        val iconX = lerp(collapsedIconX, expandedIconX, p)
        val iconY = ((h - iconPlaceable.height) / 2f).roundToInt()

        val labelAlpha = sidebarRevealAlpha(p, startAt = 0.30f)
        val labelX = iconX + iconPlaceable.width + gapPx
        val labelY = ((h - labelPlaceable.height) / 2f).roundToInt()
        val labelSlidePx = (1f - p) * (-6.dp.toPx())

        val dir = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
        layout(w, h) {
            iconPlaceable.placeRelativeWithLayer(0, iconY) {
                translationX = dir * iconX
            }
            if (labelAlpha > 0.001f) {
                labelPlaceable.placeRelativeWithLayer(0, labelY) {
                    alpha = labelAlpha
                    translationX = dir * (labelX + labelSlidePx)
                }
            }
        }
    }
}
