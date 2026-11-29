package app.overbay.swiftfox.ui.tabs

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import app.overbay.swiftfox.ui.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.Close
import app.overbay.swiftfox.ui.icons.rounded.CreateNewFolder
import app.overbay.swiftfox.ui.icons.rounded.Folder
import app.overbay.swiftfox.ui.icons.rounded.Shield
import app.overbay.swiftfox.ui.icons.rounded.Tab
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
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
import app.overbay.swiftfox.ui.components.horizontalFadingEdges
import app.overbay.swiftfox.ui.components.parseSpaceColorHexOrNull
import app.overbay.swiftfox.ui.components.rememberDragReorderController
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxBrandAppearance
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxColors
import app.overbay.swiftfox.ui.theme.SwiftfoxAppIcon
import app.overbay.swiftfox.ui.theme.SwiftfoxEmblem
import app.overbay.swiftfox.ui.theme.SwiftfoxEmblemVariant
import app.overbay.swiftfox.ui.theme.rememberReduceMotion


@Composable
internal fun ColumnScope.ExpandedSpacesSidebarContent(
    state: BrowserUiState,
    isOverlayDrawer: Boolean,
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
    onLongPressFolder: (PinnedFolderEntity) -> Unit,
    onLongPressTab: (BrowserTabUi) -> Unit,
    onLongPressZenPinned: (ZenPinnedItemEntity) -> Unit,
    itemCallbacks: WorkspaceItemCallbacks
) {
    val foxColors = LocalSwiftfoxColors.current
    val brandAppearance = LocalSwiftfoxBrandAppearance.current
    val emblemVariant = if (state.isPrivateView) {
        SwiftfoxEmblemVariant.PURPLE
    } else {
        brandAppearance.effectiveEmblemVariant
    }
    val activeSpace = state.activeSpace

    // Drag-and-drop reorder controllers per section (active only in Reorder Mode)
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

    // 1. Header: emblem + active Space title + collapse/close button
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!state.isPrivateView && brandAppearance.syncInApp) {
            SwiftfoxAppIcon(
                size = 26.dp,
                variant = brandAppearance.effectiveAppIconVariant,
                isLightBackground = brandAppearance.effectiveAppIconLightBackground
            )
        } else {
            SwiftfoxEmblem(
                size = 24.dp,
                variant = emblemVariant,
                isLightBackground = !state.isPrivateView && brandAppearance.isLightChrome
            )
        }
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = if (state.isPrivateView) "Private" else (activeSpace?.name ?: "Spaces"),
                style = MaterialTheme.typography.titleMedium,
                color = if (state.isPrivateView) foxColors.privateAccent else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
        IconButton(
            onClick = if (isOverlayDrawer) onCloseDrawer else onToggleExpanded,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                imageVector = if (isOverlayDrawer) Icons.Rounded.Close else Icons.Rounded.ChevronLeft,
                contentDescription = if (isOverlayDrawer) "Close Spaces sidebar" else "Collapse Spaces sidebar"
            )
        }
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

    // 2. Scrollable Essentials icon grid + Pinned Tabs section + Open Tabs + New Tab row
    val displayedEssentials = if (reorderMode == SidebarReorderMode.ESSENTIALS) essentialsReorder.items.toList() else essentials
    val displayedTopLevelPinned = if (reorderMode == SidebarReorderMode.PINNED_TABS) topLevelPinnedReorder.items.toList() else localPinnedEntries
    val displayedZenPinned = if (reorderMode == SidebarReorderMode.ZEN_PINNED) zenPinnedReorder.items.toList() else zenPinned
    val displayedRegularTabs = if (reorderMode == SidebarReorderMode.OPEN_TABS) openTabsReorder.items.toList() else regularTabs

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f),
        userScrollEnabled = !isVerticalListReordering,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (!state.isPrivateView && displayedEssentials.isNotEmpty()) {
            item(key = "sidebar_essentials_grid", contentType = "sidebar_essentials_grid") {
                val isReorderingEss = reorderMode == SidebarReorderMode.ESSENTIALS
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .dragReorderContainer(
                            enabled = isReorderingEss,
                            controller = essentialsReorder
                        )
                        .padding(bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    displayedEssentials.chunked(4).forEach { rowItems ->
                        val rowHasDragging = isReorderingEss &&
                            rowItems.any { it.id == essentialsReorder.draggingKey }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .zIndex(if (rowHasDragging) 12f else 0f),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowItems.forEach { ess ->
                                val boundTab = tabByEssentialId[ess.id]
                                val isEssLoaded = boundTab != null
                                val isEssActive = boundTab != null && boundTab.id == state.activeTabId
                                SidebarEssentialTile(
                                    essential = ess,
                                    isLoaded = isEssLoaded,
                                    isActive = isEssActive,
                                    isPlayingMedia = boundTab?.isPlayingMedia == true,
                                    isReorderMode = isReorderingEss,
                                    onClick = {
                                        if (!isReorderingEss) itemCallbacks.onActivateEssential(ess.id)
                                    },
                                    onLongClick = {
                                        if (!isReorderingEss) onLongPressEssential(ess)
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .dragReorderItem(
                                            key = ess.id,
                                            enabled = isReorderingEss,
                                            controller = essentialsReorder,
                                            handlePointerInput = false
                                        )
                                )
                            }
                            repeat(4 - rowItems.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        // Dedicated Arc/Zen-style Pinned Tabs section (local folders + local pinned tabs + Zen synced pinned items)
        if (!state.isPrivateView && (displayedTopLevelPinned.isNotEmpty() || displayedZenPinned.isNotEmpty())) {
            item(key = "pinned_section_header", contentType = "sidebar_section_header") {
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
                            SidebarCollapsibleFolderRow(
                                name = folder.name,
                                itemCount = entry.tabs.size,
                                customIcon = folder.customIcon,
                                isExpanded = isExpandedInUi,
                                isSyncedZenFolder = false,
                                hasActiveChild = hasActiveChild,
                                hasLoadedChild = hasLoadedChild,
                                isReorderMode = isReorderingTopLevel,
                                onToggleExpand = {
                                    if (!isReorderingTopLevel && !isReorderingThisFolderTabs) {
                                        itemCallbacks.onTogglePinnedFolderExpanded(folder.id)
                                    }
                                },
                                onLongPress = {
                                    if (!isVerticalListReordering) {
                                        onLongPressFolder(folder)
                                    }
                                },
                                modifier = Modifier
                                    .then(if (!isReorderingTopLevel) Modifier.animateItem() else Modifier)
                                    .dragReorderItem(
                                        key = entry.entryKey,
                                        enabled = isReorderingTopLevel,
                                        controller = topLevelPinnedReorder
                                    )
                            )
                        }

                        if (isExpandedInUi) {
                            val childTabs = if (isReorderingThisFolderTabs) {
                                folderTabsReorder.items.toList()
                            } else {
                                entry.tabs
                            }
                            if (childTabs.isEmpty()) {
                                item(
                                    key = "empty_folder_${folder.id}",
                                    contentType = "sidebar_empty_folder_hint"
                                ) {
                                    Text(
                                        text = "Empty folder · Long-press a pin to add",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                        modifier = Modifier.padding(start = 26.dp, top = 2.dp, bottom = 4.dp)
                                    )
                                }
                            } else {
                                items(
                                    items = childTabs,
                                    key = { "pinned_${it.id}" },
                                    contentType = { "sidebar_pinned_tab_row" }
                                ) { tab ->
                                    SidebarTabRow(
                                        tab = tab,
                                        isActive = !tab.isUnloaded && tab.id == state.activeTabId,
                                        isPinnedStyle = true,
                                        isLoaded = !tab.isUnloaded,
                                        isReorderMode = isReorderingThisFolderTabs,
                                        onSelect = {
                                            if (!isReorderingThisFolderTabs) itemCallbacks.onActivatePinnedTab(tab.id)
                                        },
                                        onLongPress = {
                                            if (!isVerticalListReordering) onLongPressTab(tab)
                                        },
                                        onClose = { itemCallbacks.onClosePinnedTab(tab.id) },
                                        modifier = Modifier
                                            .then(if (!isReorderingThisFolderTabs) Modifier.animateItem() else Modifier)
                                            .padding(start = 16.dp)
                                            .dragReorderItem(
                                                key = tab.id,
                                                enabled = isReorderingThisFolderTabs,
                                                controller = folderTabsReorder
                                            )
                                    )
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
                            SidebarTabRow(
                                tab = tab,
                                isActive = !tab.isUnloaded && tab.id == state.activeTabId,
                                isPinnedStyle = true,
                                isLoaded = !tab.isUnloaded,
                                isReorderMode = isReorderingPinned,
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
                                    .then(if (!isReorderingPinned) Modifier.animateItem() else Modifier)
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
                    SidebarZenPinnedRow(
                        item = item,
                        boundTab = boundTab,
                        isActive = boundTab != null && boundTab.id == state.activeTabId,
                        isReorderMode = true,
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
                                SidebarCollapsibleFolderRow(
                                    name = zenEntry.folderName,
                                    itemCount = zenEntry.items.size,
                                    customIcon = null,
                                    isExpanded = isExpanded,
                                    isSyncedZenFolder = true,
                                    hasActiveChild = hasActive,
                                    hasLoadedChild = hasLoaded,
                                    isReorderMode = false,
                                    onToggleExpand = {
                                        if (!isVerticalListReordering) {
                                            itemCallbacks.onToggleZenFolderExpanded(state.activeSpaceId, zenEntry.folderName)
                                        }
                                    },
                                    onLongPress = null,
                                    modifier = Modifier.animateItem()
                                )
                            }
                            if (isExpanded) {
                                items(
                                    items = zenEntry.items,
                                    key = { "zen_${it.id}" },
                                    contentType = { "sidebar_zen_pinned_row" }
                                ) { item ->
                                    val boundTab = tabByZenPinnedId[item.id]
                                    SidebarZenPinnedRow(
                                        item = item,
                                        boundTab = boundTab,
                                        isActive = boundTab != null && boundTab.id == state.activeTabId,
                                        isReorderMode = false,
                                        showFolderSubtitle = false,
                                        onClick = {
                                            if (!isVerticalListReordering) itemCallbacks.onActivateZenPinned(item.id)
                                        },
                                        onLongPress = {
                                            if (!isVerticalListReordering) onLongPressZenPinned(item)
                                        },
                                        modifier = Modifier
                                            .animateItem()
                                            .padding(start = 16.dp)
                                    )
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
                                SidebarZenPinnedRow(
                                    item = item,
                                    boundTab = boundTab,
                                    isActive = boundTab != null && boundTab.id == state.activeTabId,
                                    isReorderMode = false,
                                    onClick = {
                                        if (!isVerticalListReordering) itemCallbacks.onActivateZenPinned(item.id)
                                    },
                                    onLongPress = {
                                        if (!isVerticalListReordering) onLongPressZenPinned(item)
                                    },
                                    modifier = Modifier.animateItem()
                                )
                            }
                        }
                    }
                }
            }

            item(key = "pinned_section_divider", contentType = "sidebar_divider") {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
            }
        }

        // Open Tabs header with Close all button
        val canCloseAll = !isVerticalListReordering && WorkspaceTabResolver.hasAnythingToCloseAll(state)
        if (displayedRegularTabs.isNotEmpty() || canCloseAll) {
            item(key = "open_tabs_header", contentType = "sidebar_section_header") {
                WorkspaceTabsHeaderRow(
                    title = if (state.isPrivateView) "Private tabs" else "Open tabs",
                    showCloseAll = canCloseAll,
                    isPrivate = state.isPrivateView,
                    onClickCloseAll = onRequestCloseAll
                )
            }
        }

        // Open Tabs list
        items(
            items = displayedRegularTabs,
            key = { it.id },
            contentType = { "sidebar_tab_row" }
        ) { tab ->
            val isReorderingTabs = reorderMode == SidebarReorderMode.OPEN_TABS
            SidebarTabRow(
                tab = tab,
                isActive = tab.id == state.activeTabId,
                isPinnedStyle = false,
                isLoaded = true,
                isReorderMode = isReorderingTabs,
                onSelect = { if (!isReorderingTabs) onSelectTab(tab.id) },
                onLongPress = { if (!isReorderingTabs) onLongPressTab(tab) },
                onClose = { onCloseTab(tab.id) },
                modifier = Modifier
                    .then(if (!isReorderingTabs) Modifier.animateItem() else Modifier)
                    .dragReorderItem(
                        key = tab.id,
                        enabled = isReorderingTabs,
                        controller = openTabsReorder
                    )
            )
        }

        item(key = "sidebar_new_tab_row", contentType = "sidebar_new_tab_row") {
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

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = onCreateTab,
                    shape = RoundedCornerShape(20.dp),
                    color = newTabContainerColor,
                    contentColor = newTabContentColor,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = newTabLabel,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(newTabLabel, style = MaterialTheme.typography.labelLarge)
                    }
                }
                if (!newTabIsPrivate) {
                    Surface(
                        onClick = onCreatePrivateTab,
                        shape = RoundedCornerShape(16.dp),
                        color = foxColors.privateContainer,
                        contentColor = foxColors.privateAccent,
                        modifier = Modifier.size(48.dp)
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
            }
        }
    }

    // 4. Bottom Editorial Bare-Glyph Spaces Switcher & Private Toggle pinned in thumb reach
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.36f))

    if (reorderMode == SidebarReorderMode.SPACES) {
        ReorderModeBanner(
            visible = true,
            label = "Drag Spaces",
            onDone = onExitReorderMode
        )
    }

    val isReorderingSpaces = reorderMode == SidebarReorderMode.SPACES
    val displayedSpaces = if (isReorderingSpaces) spacesReorder.items.toList() else state.spaces
    val reduceMotion = rememberReduceMotion()
    val footerListState = rememberLazyListState()
    val footerCanScrollBackwardState = remember(footerListState) { derivedStateOf { footerListState.canScrollBackward } }
    val footerCanScrollForwardState = remember(footerListState) { derivedStateOf { footerListState.canScrollForward } }

    LaunchedEffect(state.activeSpaceId, state.isPrivateView, displayedSpaces.size, isReorderingSpaces) {
        if (isReorderingSpaces) return@LaunchedEffect
        val targetIndex = if (state.isPrivateView) {
            displayedSpaces.size + 1 // Spaces + 1 divider item before the Private glyph
        } else {
            displayedSpaces.indexOfFirst { it.id == state.activeSpaceId }
        }
        if (targetIndex >= 0) {
            val visible = footerListState.layoutInfo.visibleItemsInfo.any { item ->
                item.index == targetIndex &&
                    item.offset >= 0 &&
                    item.offset + item.size <= footerListState.layoutInfo.viewportEndOffset
            }
            if (!visible) {
                if (reduceMotion) {
                    footerListState.scrollToItem(targetIndex)
                } else {
                    footerListState.animateScrollToItem(targetIndex)
                }
            }
        }
    }

    LazyRow(
        state = footerListState,
        modifier = Modifier
            .fillMaxWidth()
            .horizontalFadingEdges(
                showStartFadeProvider = { !isReorderingSpaces && footerCanScrollBackwardState.value },
                showEndFadeProvider = { !isReorderingSpaces && footerCanScrollForwardState.value },
                startFadeWidth = 14.dp,
                endFadeWidth = 22.dp
            ),
        userScrollEnabled = !isReorderingSpaces,
        contentPadding = PaddingValues(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items(
            items = displayedSpaces,
            key = { it.id },
            contentType = { "sidebar_bottom_space_icon" }
        ) { space ->
            val selected = !state.isPrivateView && state.activeSpaceId == space.id
            EditorialSpaceFooterGlyph(
                selected = selected,
                accentColor = MaterialTheme.colorScheme.primary,
                contentDescriptionText = "${space.name} Space",
                onClick = { if (!isReorderingSpaces) onSelectSpace(space.id) },
                onLongClick = { if (!isReorderingSpaces) onLongPressSpace(space) },
                isReorderMode = isReorderingSpaces,
                themeDotColor = parseSpaceColorHexOrNull(space.themeColorHex),
                modifier = Modifier
                    .then(if (!isReorderingSpaces) Modifier.animateItem() else Modifier)
                    .dragReorderItem(
                        key = space.id,
                        enabled = isReorderingSpaces,
                        controller = spacesReorder
                    )
            ) { glyphTint ->
                SpaceIconGlyph(
                    iconKey = space.iconKey,
                    tint = glyphTint,
                    size = 20.dp
                )
            }
        }

        if (!isReorderingSpaces) {
            item(key = "sidebar_bottom_divider", contentType = "sidebar_bottom_divider") {
                Box(
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .width(1.dp)
                        .height(18.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                )
            }

            item(key = "sidebar_bottom_private", contentType = "sidebar_bottom_private") {
                EditorialSpaceFooterGlyph(
                    selected = state.isPrivateView,
                    accentColor = foxColors.privateAccent,
                    contentDescriptionText = "Private Space",
                    onClick = { onTogglePrivate(!state.isPrivateView) }
                ) { glyphTint ->
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = glyphTint,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            item(key = "sidebar_bottom_add_space", contentType = "sidebar_bottom_add_space") {
                EditorialFooterActionGlyph(
                    icon = Icons.Rounded.Add,
                    contentDescription = "New Space",
                    onClick = onRequestCreateSpace
                )
            }
        }
    }
}
