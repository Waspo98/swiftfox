package app.overbay.swiftfox.ui.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import app.overbay.swiftfox.ui.icons.rounded.ChevronRight
import app.overbay.swiftfox.ui.icons.rounded.Folder
import app.overbay.swiftfox.ui.icons.rounded.Shield
import app.overbay.swiftfox.ui.icons.rounded.Tab
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.overbay.swiftfox.data.db.EssentialEntity
import app.overbay.swiftfox.data.db.PinnedFolderEntity
import app.overbay.swiftfox.data.db.SpaceEntity
import app.overbay.swiftfox.data.db.ZenPinnedItemEntity
import app.overbay.swiftfox.ui.browser.BrowserTabUi
import app.overbay.swiftfox.ui.browser.BrowserUiState
import app.overbay.swiftfox.ui.components.EditorialSpaceRailGlyph
import app.overbay.swiftfox.ui.components.SiteIconBadge
import app.overbay.swiftfox.ui.components.SpaceIconGlyph
import app.overbay.swiftfox.ui.components.parseSpaceColorHexOrNull
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxBrandAppearance
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxColors
import app.overbay.swiftfox.ui.theme.SwiftfoxAppIcon
import app.overbay.swiftfox.ui.theme.SwiftfoxEmblem
import app.overbay.swiftfox.ui.theme.SwiftfoxEmblemVariant


@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.CollapsedSpacesSidebarRail(
    state: BrowserUiState,
    onToggleExpanded: () -> Unit,
    onSelectSpace: (String) -> Unit,
    onTogglePrivate: (Boolean) -> Unit,
    onSelectTab: (String) -> Unit,
    onCreateTab: () -> Unit,
    onCreatePrivateTab: () -> Unit,
    onLongPressSpace: (SpaceEntity) -> Unit,
    onLongPressEssential: (EssentialEntity) -> Unit,
    onOpenLocalFolderQuickPick: (String) -> Unit,
    onOpenZenFolderQuickPick: (spaceId: String, folderName: String) -> Unit,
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

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!state.isPrivateView && brandAppearance.syncInApp) {
            SwiftfoxAppIcon(
                size = 28.dp,
                variant = brandAppearance.effectiveAppIconVariant,
                isLightBackground = brandAppearance.effectiveAppIconLightBackground
            )
        } else {
            SwiftfoxEmblem(
                size = 26.dp,
                variant = emblemVariant,
                isLightBackground = !state.isPrivateView && brandAppearance.isLightChrome
            )
        }
        IconButton(
            onClick = onToggleExpanded,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = "Expand Spaces sidebar"
            )
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 260.dp)
            .verticalScroll(rememberScrollState())
    ) {
        state.spaces.forEach { space ->
            val selected = !state.isPrivateView && state.activeSpaceId == space.id
            EditorialSpaceRailGlyph(
                selected = selected,
                accentColor = MaterialTheme.colorScheme.primary,
                contentDescriptionText = "${space.name} Space",
                onClick = { onSelectSpace(space.id) },
                onLongClick = { onLongPressSpace(space) },
                themeDotColor = parseSpaceColorHexOrNull(space.themeColorHex)
            ) { glyphTint ->
                SpaceIconGlyph(
                    iconKey = space.iconKey,
                    tint = glyphTint,
                    size = 20.dp
                )
            }
        }
        EditorialSpaceRailGlyph(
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

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

    val railEssentials = remember(
        state.essentials,
        state.spaces,
        state.activeSpaceId,
        state.isPrivateView,
        state.settings.syncZenSeparateEssentials
    ) {
        state.activeSpaceEssentials
    }
    val railZenPinned = remember(state.zenPinnedItems, state.activeSpaceId, state.isPrivateView) {
        state.activeSpaceZenPinned
    }
    val railLocalPinnedEntries = remember(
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
    val railZenEntries = remember(railZenPinned, state.activeSpaceId, state.isPrivateView) {
        if (state.isPrivateView) emptyList()
        else WorkspacePinnedFolderLogic.buildZenPinnedDisplayList(railZenPinned, state.activeSpaceId)
    }
    val railOpenOrPrivateTabs = remember(state.tabs, state.activeSpaceId, state.isPrivateView) {
        if (state.isPrivateView) state.visibleTabs else state.visibleRegularTabs
    }
    val railTabByEssentialId = remember(state.tabs) {
        buildMap {
            for (tab in state.tabs) {
                val essId = tab.essentialId
                if (!tab.isPrivate && essId != null && !containsKey(essId)) {
                    put(essId, tab)
                }
            }
        }
    }
    val railTabByZenPinnedId = remember(state.tabs) {
        buildMap {
            for (tab in state.tabs) {
                val zenId = tab.zenPinnedId
                if (!tab.isPrivate && zenId != null && !containsKey(zenId)) {
                    put(zenId, tab)
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!state.isPrivateView && railEssentials.isNotEmpty()) {
            items(
                items = railEssentials,
                key = { "rail_ess_${it.id}" },
                contentType = { "sidebar_ess_collapsed" }
            ) { ess ->
                val boundTab = railTabByEssentialId[ess.id]
                SidebarEssentialTile(
                    essential = ess,
                    isLoaded = boundTab != null,
                    isActive = boundTab != null && boundTab.id == state.activeTabId,
                    isPlayingMedia = boundTab?.isPlayingMedia == true,
                    isReorderMode = false,
                    onClick = { itemCallbacks.onActivateEssential(ess.id) },
                    onLongClick = { onLongPressEssential(ess) },
                    modifier = Modifier
                        .animateItem()
                        .size(48.dp)
                )
            }
        }
        if (!state.isPrivateView && railLocalPinnedEntries.isNotEmpty()) {
            items(
                items = railLocalPinnedEntries,
                key = { "rail_${it.entryKey}" },
                contentType = { entry ->
                    when (entry) {
                        is SidebarPinnedEntry.FolderGroup -> "sidebar_folder_collapsed"
                        is SidebarPinnedEntry.StandalonePin -> "sidebar_tab_collapsed"
                    }
                }
            ) { entry ->
                when (entry) {
                    is SidebarPinnedEntry.FolderGroup -> {
                        val hasActive = entry.tabs.any { !it.isUnloaded && it.id == state.activeTabId }
                        val hasLoaded = entry.tabs.any { !it.isUnloaded }
                        CollapsedRailFolderTile(
                            name = entry.folder.name,
                            customIcon = entry.folder.customIcon,
                            isActive = hasActive,
                            isLoaded = hasLoaded,
                            onClick = { onOpenLocalFolderQuickPick(entry.folder.id) },
                            onLongClick = { onLongPressFolder(entry.folder) },
                            modifier = Modifier.animateItem()
                        )
                    }

                    is SidebarPinnedEntry.StandalonePin -> {
                        val tab = entry.tab
                        CollapsedRailTabTile(
                            tab = tab,
                            isActive = !tab.isUnloaded && tab.id == state.activeTabId,
                            isLoaded = !tab.isUnloaded,
                            onClick = { itemCallbacks.onActivatePinnedTab(tab.id) },
                            onLongClick = { onLongPressTab(tab) },
                            modifier = Modifier.animateItem()
                        )
                    }
                }
            }
        }
        if (!state.isPrivateView && railZenEntries.isNotEmpty()) {
            items(
                items = railZenEntries,
                key = { "rail_${it.entryKey}" },
                contentType = { entry ->
                    when (entry) {
                        is SidebarZenPinnedEntry.FolderGroup -> "sidebar_zen_folder_collapsed"
                        is SidebarZenPinnedEntry.StandaloneItem -> "sidebar_zen_collapsed"
                    }
                }
            ) { entry ->
                when (entry) {
                    is SidebarZenPinnedEntry.FolderGroup -> {
                        val hasActive = entry.items.any { item ->
                            val bound = railTabByZenPinnedId[item.id]
                            bound != null && bound.id == state.activeTabId
                        }
                        val hasLoaded = entry.items.any { item -> railTabByZenPinnedId[item.id] != null }
                        CollapsedRailFolderTile(
                            name = entry.folderName,
                            customIcon = null,
                            isActive = hasActive,
                            isLoaded = hasLoaded,
                            onClick = { onOpenZenFolderQuickPick(state.activeSpaceId, entry.folderName) },
                            onLongClick = null,
                            modifier = Modifier.animateItem()
                        )
                    }

                    is SidebarZenPinnedEntry.StandaloneItem -> {
                        val item = entry.item
                        val boundTab = railTabByZenPinnedId[item.id]
                        val isLoaded = boundTab != null
                        val isActive = boundTab != null && boundTab.id == state.activeTabId
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = when {
                                isActive -> MaterialTheme.colorScheme.primaryContainer
                                isLoaded -> MaterialTheme.colorScheme.surfaceContainerHigh
                                else -> MaterialTheme.colorScheme.surfaceContainer
                            },
                            border = when {
                                isActive -> BorderStroke(1.8.dp, MaterialTheme.colorScheme.primary)
                                isLoaded -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.48f))
                                else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f))
                            },
                            modifier = Modifier
                                .animateItem()
                                .size(48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .combinedClickable(
                                    onClick = { itemCallbacks.onActivateZenPinned(item.id) },
                                    onLongClick = { onLongPressZenPinned(item) }
                                )
                                .semantics {
                                    val status = when {
                                        isActive -> "Active"
                                        isLoaded -> "Loaded"
                                        else -> "Unloaded"
                                    }
                                    contentDescription = "${item.title}, $status"
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                SiteIconBadge(
                                    url = item.url,
                                    fallbackLabel = item.title,
                                    customIcon = item.customIcon,
                                    size = 48.dp,
                                    iconSize = 24.dp,
                                    shape = RoundedCornerShape(14.dp),
                                    tint = if (isActive || isLoaded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fillImageToContainer = true,
                                    modifier = Modifier.graphicsLayer { alpha = if (isLoaded || isActive) 1f else 0.66f }
                                )
                                if (isLoaded) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primary,
                                        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.surface.copy(alpha = 0.75f)),
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .padding(bottom = 3.5.dp)
                                            .width(if (isActive) 20.dp else 12.dp)
                                            .height(3.5.dp)
                                    ) {}
                                }
                            }
                        }
                    }
                }
            }
        }
        items(
            items = railOpenOrPrivateTabs,
            key = { it.id },
            contentType = { "sidebar_tab_collapsed" }
        ) { tab ->
            CollapsedRailTabTile(
                tab = tab,
                isActive = !tab.isUnloaded && tab.id == state.activeTabId,
                isLoaded = !tab.isUnloaded,
                onClick = { onSelectTab(tab.id) },
                onLongClick = { onLongPressTab(tab) },
                modifier = Modifier.animateItem()
            )
        }
    }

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

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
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
        Surface(
            onClick = onCreateTab,
            shape = RoundedCornerShape(20.dp),
            color = newTabContainerColor,
            contentColor = newTabContentColor,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = newTabLabel,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CollapsedRailFolderTile(
    name: String,
    customIcon: String?,
    isActive: Boolean,
    isLoaded: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = when {
            isActive -> MaterialTheme.colorScheme.primaryContainer
            isLoaded -> MaterialTheme.colorScheme.surfaceContainerHigh
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        border = when {
            isActive -> BorderStroke(1.8.dp, MaterialTheme.colorScheme.primary)
            isLoaded -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.48f))
            else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f))
        },
        modifier = modifier
            .size(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .semantics {
                contentDescription = "$name folder"
            }
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (customIcon != null) {
                SpaceIconGlyph(
                    iconKey = customIcon,
                    tint = if (isActive || isLoaded) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    size = 22.dp
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = if (isActive || isLoaded) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(22.dp)
                )
            }
            if (isLoaded) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.surface.copy(alpha = 0.75f)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 3.5.dp)
                        .width(if (isActive) 20.dp else 12.dp)
                        .height(3.5.dp)
                ) {}
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CollapsedRailTabTile(
    tab: BrowserTabUi,
    isActive: Boolean,
    isLoaded: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val foxColors = LocalSwiftfoxColors.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = when {
            isActive && tab.isPrivate -> foxColors.privateContainer
            isActive -> MaterialTheme.colorScheme.primaryContainer
            tab.isPinned && !isLoaded -> MaterialTheme.colorScheme.surfaceContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHigh
        },
        border = when {
            isActive && tab.isPrivate -> BorderStroke(1.5.dp, foxColors.privateAccent)
            isActive -> BorderStroke(1.8.dp, MaterialTheme.colorScheme.primary)
            tab.isPinned && isLoaded -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.48f))
            tab.isPinned -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f))
            else -> null
        },
        modifier = modifier
            .size(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .semantics {
                contentDescription = "Switch to ${tab.displayTitle} (${tab.displayHost.ifBlank { "Start Page" }})"
            }
    ) {
        Box(contentAlignment = Alignment.Center) {
            val iconAlpha = if (isLoaded || isActive || !tab.isPinned) 1f else 0.66f
            if (tab.isStartPage && tab.customIcon == null) {
                val brandAppearance = LocalSwiftfoxBrandAppearance.current
                SwiftfoxEmblem(
                    size = 22.dp,
                    variant = if (tab.isPrivate) {
                        SwiftfoxEmblemVariant.PURPLE
                    } else {
                        brandAppearance.effectiveEmblemVariant
                    },
                    isLightBackground = !tab.isPrivate && brandAppearance.isLightChrome,
                    modifier = Modifier.graphicsLayer { alpha = iconAlpha }
                )
            } else {
                SiteIconBadge(
                    url = tab.url,
                    fallbackLabel = tab.displayHost.ifBlank { tab.displayTitle },
                    customIcon = if (tab.isPrivate) null else tab.customIcon,
                    privateTabId = if (tab.isPrivate) tab.id else null,
                    size = 48.dp,
                    iconSize = 24.dp,
                    shape = RoundedCornerShape(14.dp),
                    tint = when {
                        isActive && tab.isPrivate -> foxColors.privateAccent
                        isActive -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                    fillImageToContainer = true,
                    modifier = Modifier.graphicsLayer { alpha = iconAlpha }
                )
            }
            if (tab.isPinned && !tab.isPrivate && isLoaded) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.surface.copy(alpha = 0.75f)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 3.5.dp)
                        .width(if (isActive) 20.dp else 12.dp)
                        .height(3.5.dp)
                ) {}
            }
        }
    }
}
