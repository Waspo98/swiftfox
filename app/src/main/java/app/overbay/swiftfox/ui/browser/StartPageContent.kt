package app.overbay.swiftfox.ui.browser

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import app.overbay.swiftfox.ui.components.bottomSafeChrome
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import app.overbay.swiftfox.ui.icons.rounded.Bookmark
import app.overbay.swiftfox.ui.icons.rounded.DesktopWindows
import app.overbay.swiftfox.ui.icons.rounded.Folder
import app.overbay.swiftfox.ui.icons.rounded.History
import app.overbay.swiftfox.ui.icons.rounded.Palette
import app.overbay.swiftfox.ui.icons.rounded.Tab
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.overbay.swiftfox.data.db.BookmarkEntity
import app.overbay.swiftfox.data.db.HistoryEntity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import app.overbay.swiftfox.data.prefs.AccentPreset
import app.overbay.swiftfox.data.prefs.AppIconPalette
import app.overbay.swiftfox.data.prefs.DevicePosture
import app.overbay.swiftfox.data.prefs.SiteMode
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.features.omnibox.OmniboxSearchScope
import app.overbay.swiftfox.ui.components.DragAxis
import app.overbay.swiftfox.ui.components.EditorialSpacesTabStrip
import app.overbay.swiftfox.ui.components.ReorderModeBanner
import app.overbay.swiftfox.ui.components.SiteIconBadge
import app.overbay.swiftfox.ui.components.dragReorderContainer
import app.overbay.swiftfox.ui.components.dragReorderItem
import app.overbay.swiftfox.ui.components.horizontalFadingEdges
import app.overbay.swiftfox.ui.components.rememberDragReorderController
import app.overbay.swiftfox.ui.tabs.SidebarPinnedEntry
import app.overbay.swiftfox.ui.tabs.SidebarZenPinnedEntry
import app.overbay.swiftfox.ui.tabs.WorkspaceItemCallbacks
import app.overbay.swiftfox.ui.tabs.WorkspacePinnedFolderLogic
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxBrandAppearance
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxColors
import app.overbay.swiftfox.ui.theme.SwiftfoxBrand
import app.overbay.swiftfox.ui.theme.SwiftfoxBrandLockup
import app.overbay.swiftfox.ui.theme.SwiftfoxEmblem
import app.overbay.swiftfox.ui.theme.SwiftfoxEmblemVariant


internal enum class StartPageRowReorderMode {
    NONE,
    ESSENTIALS,
    PINNED_TABS,
    ZEN_PINNED
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StartPageContent(
    state: BrowserUiState,
    onFocusOmnibox: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onSelectSpace: (String) -> Unit,
    onSelectStartPageSpace: (String) -> Unit = onSelectSpace,
    onSelectTab: (String) -> Unit,
    onAddEssential: (String, String) -> Unit,
    onRemoveEssential: (String) -> Unit,
    onCloseTab: (String) -> Unit = {},
    bookmarksFlow: StateFlow<List<BookmarkEntity>>? = null,
    historyFlow: StateFlow<List<HistoryEntity>>? = null,
    onFocusOmniboxFromRect: (Rect?) -> Unit = { onFocusOmnibox() },
    onFocusOmniboxWithScope: (Rect?, OmniboxSearchScope) -> Unit = { rect, _ -> onFocusOmniboxFromRect(rect) },
    onOpenSearchSettings: () -> Unit = {},
    hideSearchCapsuleProvider: () -> Boolean = { false },
    itemCallbacks: WorkspaceItemCallbacks = WorkspaceItemCallbacks(
        onAddEssential = onAddEssential,
        onRemoveEssential = onRemoveEssential
    ),
    addBottomNavInset: Boolean = false,
    extraBottomPadding: Dp = 0.dp,
    modifier: Modifier = Modifier
) {
    val dialogState = remember { StartPageDialogState() }
    var rowReorderMode by remember { mutableStateOf(StartPageRowReorderMode.NONE) }
    var isReorderingSpaces by remember { mutableStateOf(false) }
    val searchCapsuleBounds = remember { BoundsHolder() }

    val foxColors = LocalSwiftfoxColors.current
    val isPrivate = state.activeTab?.isPrivate == true || state.isPrivateView
    val isUnfolded = state.windowState.posture == DevicePosture.UNFOLDED

    LaunchedEffect(isPrivate, state.activeSpaceId) {
        rowReorderMode = StartPageRowReorderMode.NONE
        isReorderingSpaces = false
        dialogState.quickPickLocalFolderId = null
        dialogState.quickPickZenFolder = null
    }

    val essentials = remember(
        state.essentials,
        state.spaces,
        state.activeSpaceId,
        state.settings.syncZenSeparateEssentials
    ) {
        state.activeSpaceEssentials
    }
    val localPinnedEntries = remember(state.pinnedFolders, state.tabs, state.activeSpaceId, isPrivate) {
        if (isPrivate) emptyList()
        else WorkspacePinnedFolderLogic.buildLocalPinnedDisplayList(
            folders = state.pinnedFolders,
            pinnedTabs = state.tabs,
            spaceId = state.activeSpaceId
        )
    }
    val zenPinned = remember(state.zenPinnedItems, state.activeSpaceId, isPrivate) {
        if (isPrivate) emptyList() else state.activeSpaceZenPinned
    }
    val zenPinnedEntries = remember(zenPinned, state.activeSpaceId, isPrivate) {
        if (isPrivate) emptyList()
        else WorkspacePinnedFolderLogic.buildZenPinnedDisplayList(zenPinned, state.activeSpaceId)
    }
    val tabByEssentialId = remember(state.tabs) {
        buildMap {
            for (tab in state.tabs) {
                if (!tab.isPrivate && tab.essentialId != null && !containsKey(tab.essentialId)) {
                    put(tab.essentialId, tab)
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
    val isReorderingRow = rowReorderMode != StartPageRowReorderMode.NONE
    val essentialsReorder = rememberDragReorderController(
        sourceItems = essentials,
        keyOf = { it.id },
        axis = DragAxis.BOTH,
        onCommitOrder = itemCallbacks.onReorderEssentials,
        enabled = rowReorderMode == StartPageRowReorderMode.ESSENTIALS
    )
    val pinnedEntriesReorder = rememberDragReorderController(
        sourceItems = localPinnedEntries,
        keyOf = { it.entryKey },
        axis = DragAxis.BOTH,
        onCommitOrder = itemCallbacks.onReorderTopLevelPinned,
        enabled = rowReorderMode == StartPageRowReorderMode.PINNED_TABS
    )
    val zenPinnedReorder = rememberDragReorderController(
        sourceItems = zenPinned,
        keyOf = { it.id },
        axis = DragAxis.BOTH,
        onCommitOrder = itemCallbacks.onReorderZenPinned,
        enabled = rowReorderMode == StartPageRowReorderMode.ZEN_PINNED
    )
    val spacesReorder = rememberDragReorderController(
        sourceItems = state.spaces,
        keyOf = { it.id },
        axis = DragAxis.HORIZONTAL,
        onCommitOrder = itemCallbacks.onReorderSpaces,
        enabled = isReorderingSpaces
    )

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        val contentMaxWidth = if (isUnfolded) 720.dp else 540.dp
        val effectiveContentWidthDp = minOf(maxWidth.value.toInt().coerceAtLeast(0), contentMaxWidth.value.toInt())
        val tileColumns = resolveStartPageTileColumns(effectiveContentWidthDp)
        val jumpBackInColumns = resolveJumpBackInColumns(effectiveContentWidthDp)

        Column(
            modifier = Modifier
                .widthIn(max = contentMaxWidth)
                .fillMaxWidth()
                .verticalScroll(
                    state = rememberScrollState(),
                    enabled = !isReorderingRow
                )
                .padding(vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // Brand mark & wordmark
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = if (isUnfolded) 12.dp else 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isPrivate) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = foxColors.privateContainer,
                        border = BorderStroke(1.dp, foxColors.privateAccent.copy(alpha = 0.35f)),
                        modifier = Modifier.size(60.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            SwiftfoxEmblem(
                                size = 38.dp,
                                variant = SwiftfoxEmblemVariant.PURPLE
                            )
                        }
                    }
                    Text(
                        text = "Private Space",
                        style = MaterialTheme.typography.headlineMedium,
                        color = foxColors.privateAccent
                    )
                    Text(
                        text = "Isolated WebView profile. History and cookies clear when your last private tab closes.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                } else {
                    val brandAppearance = LocalSwiftfoxBrandAppearance.current
                    val accentMatchesIcon = when (state.settings.accentPreset) {
                        AccentPreset.FOX_AMBER -> brandAppearance.resolvedIcon.palette == AppIconPalette.FOX_AMBER
                        AccentPreset.MIDNIGHT_INDIGO ->
                            brandAppearance.resolvedIcon.palette == AppIconPalette.MIDNIGHT_INDIGO
                        AccentPreset.FOREST -> brandAppearance.resolvedIcon.palette == AppIconPalette.FOREST
                        AccentPreset.MONOCHROME -> brandAppearance.resolvedIcon.palette == AppIconPalette.MONOCHROME
                    }
                    val wordmarkColor = if (
                        !state.settings.useDynamicColor &&
                        (
                            (!brandAppearance.syncInApp && state.settings.accentPreset == AccentPreset.FOX_AMBER) ||
                                (brandAppearance.syncInApp && accentMatchesIcon)
                            )
                    ) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onBackground
                    }
                    SwiftfoxBrandLockup(
                        emblemSize = if (brandAppearance.syncInApp) 42.dp else 40.dp,
                        wordmarkSize = 32.sp,
                        variant = brandAppearance.effectiveEmblemVariant,
                        useAppIconTile = brandAppearance.syncInApp,
                        isLightIconBackground = if (brandAppearance.syncInApp) {
                            brandAppearance.effectiveAppIconLightBackground
                        } else {
                            brandAppearance.isLightChrome
                        },
                        wordmarkColor = wordmarkColor,
                        showBetaBadge = SwiftfoxBrand.isBetaBuild
                    )
                }
            }

            // Primary Search Capsule (queries live root bounds at tap time for smooth Omnibox morph expand)
            Surface(
                onClick = { onFocusOmniboxFromRect(searchCapsuleBounds.currentBoundsInRoot()) },
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isPrivate) {
                        foxColors.privateAccent.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .heightIn(min = 56.dp)
                    .onPlaced { coords ->
                        searchCapsuleBounds.coordinates = coords
                    }
                    .graphicsLayer {
                        alpha = if (hideSearchCapsuleProvider()) 0f else 1f
                    }
            ) {
                Row(
                    modifier = Modifier.padding(start = 6.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SearchScopeSelectorAnchor(
                        defaultEngine = state.settings.searchEngine,
                        customSearchUrlTemplate = state.settings.customSearchUrlTemplate,
                        activeScope = null,
                        isPrivate = isPrivate,
                        compact = false,
                        onSelectScope = { scope ->
                            onFocusOmniboxWithScope(searchCapsuleBounds.currentBoundsInRoot(), scope)
                        },
                        onOpenSearchSettings = onOpenSearchSettings
                    )
                    Text(
                        text = "Search ${state.settings.searchEngine.displayName(state.settings.customSearchUrlTemplate)} or type URL",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Full-bleed Editorial Spaces tab strip (hidden in Private mode or when unfolded sidebar shows Spaces)
            val sidebarVisible = isUnfolded && state.activeProfile.showSpacesSidebar
            if (!isPrivate && !sidebarVisible && state.spaces.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ReorderModeBanner(
                        visible = isReorderingSpaces,
                        label = "Drag Spaces to reorder",
                        onDone = { isReorderingSpaces = false },
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                    val displayedSpaces = if (isReorderingSpaces) spacesReorder.items.toList() else state.spaces
                    EditorialSpacesTabStrip(
                        spaces = displayedSpaces,
                        selectedSpaceId = state.activeSpaceId,
                        onSelectSpace = onSelectStartPageSpace,
                        onLongPressSpace = { dialogState.actionSpace = it },
                        horizontalPadding = 20.dp,
                        iconSize = 16.dp,
                        isReorderMode = isReorderingSpaces,
                        reorderController = spacesReorder
                    )
                }
            }

            // Unified horizontally scrollable "Essentials & Pinned" row (Essentials first, then active Space's pins)
            if (!isPrivate) {
                val displayedEssentials = if (rowReorderMode == StartPageRowReorderMode.ESSENTIALS) {
                    essentialsReorder.items.toList()
                } else {
                    essentials
                }
                val displayedLocalPinnedEntries = if (rowReorderMode == StartPageRowReorderMode.PINNED_TABS) {
                    pinnedEntriesReorder.items.toList()
                } else {
                    localPinnedEntries
                }
                val displayedZenPinned = if (rowReorderMode == StartPageRowReorderMode.ZEN_PINNED) {
                    zenPinnedReorder.items.toList()
                } else {
                    zenPinned
                }
                val hasPinnedInSpace = displayedLocalPinnedEntries.isNotEmpty() || displayedZenPinned.isNotEmpty()
                val rowListState = rememberLazyListState()
                val canScrollBackwardState = remember(rowListState) { derivedStateOf { rowListState.canScrollBackward } }
                val canScrollForwardState = remember(rowListState) { derivedStateOf { rowListState.canScrollForward } }

                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Essentials & Pinned",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )

                    ReorderModeBanner(
                        visible = isReorderingRow,
                        label = when (rowReorderMode) {
                            StartPageRowReorderMode.ESSENTIALS -> "Drag essentials to reorder"
                            StartPageRowReorderMode.PINNED_TABS -> "Drag pinned tabs to reorder"
                            StartPageRowReorderMode.ZEN_PINNED -> "Drag synced pins to reorder"
                            StartPageRowReorderMode.NONE -> "Drag tiles to reorder"
                        },
                        onDone = { rowReorderMode = StartPageRowReorderMode.NONE },
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )

                    if (isReorderingRow) {
                        val columns = tileColumns
                        when (rowReorderMode) {
                            StartPageRowReorderMode.ESSENTIALS -> {
                                val rows = displayedEssentials.chunked(columns)
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp)
                                        .dragReorderContainer(
                                            enabled = true,
                                            controller = essentialsReorder
                                        ),
                                    verticalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    rows.forEach { rowItems ->
                                        val rowHasDragging = rowItems.any { it.id == essentialsReorder.draggingKey }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .zIndex(if (rowHasDragging) 12f else 0f),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            rowItems.forEach { item ->
                                                val boundTab = tabByEssentialId[item.id]
                                                WorkspaceLauncherTile(
                                                    title = item.title,
                                                    url = item.url,
                                                    customIcon = item.customIcon,
                                                    isLoaded = boundTab != null,
                                                    isReorderMode = true,
                                                    onClick = {},
                                                    onLongClick = {},
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .dragReorderItem(
                                                            key = item.id,
                                                            enabled = true,
                                                            controller = essentialsReorder,
                                                            handlePointerInput = false
                                                        )
                                                )
                                            }
                                            repeat(columns - rowItems.size) {
                                                Spacer(Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                            }
                            StartPageRowReorderMode.PINNED_TABS -> {
                                val rows = displayedLocalPinnedEntries.chunked(columns)
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp)
                                        .dragReorderContainer(
                                            enabled = true,
                                            controller = pinnedEntriesReorder
                                        ),
                                    verticalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    rows.forEach { rowItems ->
                                        val rowHasDragging = rowItems.any { it.entryKey == pinnedEntriesReorder.draggingKey }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .zIndex(if (rowHasDragging) 12f else 0f),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            rowItems.forEach { entry ->
                                                val itemModifier = Modifier
                                                    .weight(1f)
                                                    .dragReorderItem(
                                                        key = entry.entryKey,
                                                        enabled = true,
                                                        controller = pinnedEntriesReorder,
                                                        handlePointerInput = false
                                                    )
                                                when (entry) {
                                                    is SidebarPinnedEntry.FolderGroup -> {
                                                        WorkspaceFolderLauncherTile(
                                                            name = entry.folder.name,
                                                            customIcon = entry.folder.customIcon,
                                                            isLoaded = entry.tabs.any { !it.isUnloaded },
                                                            isReorderMode = true,
                                                            onClick = {},
                                                            onLongClick = {},
                                                            modifier = itemModifier
                                                        )
                                                    }
                                                    is SidebarPinnedEntry.StandalonePin -> {
                                                        val tab = entry.tab
                                                        WorkspaceLauncherTile(
                                                            title = tab.displayTitle,
                                                            url = tab.url,
                                                            customIcon = tab.customIcon,
                                                            isLoaded = !tab.isUnloaded,
                                                            isReorderMode = true,
                                                            onClick = {},
                                                            onLongClick = {},
                                                            modifier = itemModifier
                                                        )
                                                    }
                                                }
                                            }
                                            repeat(columns - rowItems.size) {
                                                Spacer(Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                            }
                            StartPageRowReorderMode.ZEN_PINNED -> {
                                val rows = displayedZenPinned.chunked(columns)
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp)
                                        .dragReorderContainer(
                                            enabled = true,
                                            controller = zenPinnedReorder
                                        ),
                                    verticalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    rows.forEach { rowItems ->
                                        val rowHasDragging = rowItems.any { it.id == zenPinnedReorder.draggingKey }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .zIndex(if (rowHasDragging) 12f else 0f),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            rowItems.forEach { item ->
                                                val boundTab = tabByZenPinnedId[item.id]
                                                WorkspaceLauncherTile(
                                                    title = item.title,
                                                    url = item.url,
                                                    customIcon = item.customIcon,
                                                    isLoaded = boundTab != null,
                                                    isReorderMode = true,
                                                    onClick = {},
                                                    onLongClick = {},
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .dragReorderItem(
                                                            key = item.id,
                                                            enabled = true,
                                                            controller = zenPinnedReorder,
                                                            handlePointerInput = false
                                                        )
                                                )
                                            }
                                            repeat(columns - rowItems.size) {
                                                Spacer(Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                            }
                            StartPageRowReorderMode.NONE -> Unit
                        }
                    } else {
                        LazyRow(
                            state = rowListState,
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalFadingEdges(
                                    showStartFadeProvider = { canScrollBackwardState.value },
                                    showEndFadeProvider = { canScrollForwardState.value }
                                )
                        ) {
                            items(
                                items = essentials,
                                key = { "ess_${it.id}" },
                                contentType = { "launcher_tile" }
                            ) { item ->
                                val boundTab = tabByEssentialId[item.id]
                                WorkspaceLauncherTile(
                                    title = item.title,
                                    url = item.url,
                                    customIcon = item.customIcon,
                                    isLoaded = boundTab != null,
                                    isReorderMode = false,
                                    onClick = { itemCallbacks.onActivateEssential(item.id) },
                                    onLongClick = { dialogState.actionEssential = item },
                                    modifier = Modifier
                                        .width(68.dp)
                                        .animateItem()
                                )
                            }

                            if (essentials.isNotEmpty() && hasPinnedInSpace) {
                                item(key = "essentials_pinned_divider", contentType = "launcher_divider") {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 4.dp)
                                            .height(56.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(1.dp)
                                                .height(28.dp)
                                                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                                        )
                                    }
                                }
                            }

                            items(
                                items = localPinnedEntries,
                                key = { "pin_${it.entryKey}" },
                                contentType = { entry ->
                                    when (entry) {
                                        is SidebarPinnedEntry.FolderGroup -> "launcher_folder_tile"
                                        is SidebarPinnedEntry.StandalonePin -> "launcher_tile"
                                    }
                                }
                            ) { entry ->
                                when (entry) {
                                    is SidebarPinnedEntry.FolderGroup -> {
                                        val isLoaded = entry.tabs.any { !it.isUnloaded }
                                        WorkspaceFolderLauncherTile(
                                            name = entry.folder.name,
                                            customIcon = entry.folder.customIcon,
                                            isLoaded = isLoaded,
                                            isReorderMode = false,
                                            onClick = { dialogState.quickPickLocalFolderId = entry.folder.id },
                                            onLongClick = { dialogState.actionFolder = entry.folder },
                                            modifier = Modifier
                                                .width(68.dp)
                                                .animateItem()
                                        )
                                    }
                                    is SidebarPinnedEntry.StandalonePin -> {
                                        val tab = entry.tab
                                        WorkspaceLauncherTile(
                                            title = tab.displayTitle,
                                            url = tab.url,
                                            customIcon = tab.customIcon,
                                            isLoaded = !tab.isUnloaded,
                                            isReorderMode = false,
                                            onClick = { itemCallbacks.onActivatePinnedTab(tab.id) },
                                            onLongClick = { dialogState.actionPinnedTab = tab },
                                            modifier = Modifier
                                                .width(68.dp)
                                                .animateItem()
                                        )
                                    }
                                }
                            }

                            items(
                                items = zenPinnedEntries,
                                key = { "zen_${it.entryKey}" },
                                contentType = { entry ->
                                    when (entry) {
                                        is SidebarZenPinnedEntry.FolderGroup -> "launcher_folder_tile"
                                        is SidebarZenPinnedEntry.StandaloneItem -> "launcher_tile"
                                    }
                                }
                            ) { entry ->
                                when (entry) {
                                    is SidebarZenPinnedEntry.FolderGroup -> {
                                        val isLoaded = entry.items.any { tabByZenPinnedId[it.id] != null }
                                        WorkspaceFolderLauncherTile(
                                            name = entry.folderName,
                                            customIcon = null,
                                            isLoaded = isLoaded,
                                            isReorderMode = false,
                                            onClick = { dialogState.quickPickZenFolder = state.activeSpaceId to entry.folderName },
                                            onLongClick = {},
                                            modifier = Modifier
                                                .width(68.dp)
                                                .animateItem()
                                        )
                                    }
                                    is SidebarZenPinnedEntry.StandaloneItem -> {
                                        val item = entry.item
                                        val boundTab = tabByZenPinnedId[item.id]
                                        WorkspaceLauncherTile(
                                            title = item.title,
                                            url = item.url,
                                            customIcon = item.customIcon,
                                            isLoaded = boundTab != null,
                                            isReorderMode = false,
                                            onClick = { itemCallbacks.onActivateZenPinned(item.id) },
                                            onLongClick = { dialogState.actionZenPinned = item },
                                            modifier = Modifier
                                                .width(68.dp)
                                                .animateItem()
                                        )
                                    }
                                }
                            }

                            item(key = "add_essential_tile", contentType = "launcher_add") {
                                AddEssentialTile(
                                    onClick = { dialogState.showAddEssentialDialog = true },
                                    modifier = Modifier.width(68.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Active open tabs / recent jump cards with web favicons
            val expandedSidebarVisible = isUnfolded && state.activeProfile.showSpacesSidebar && state.isUnfoldedRailExpanded
            val jumpTabs = remember(
                expandedSidebarVisible,
                state.tabs,
                state.activeSpaceId,
                state.activeTabId,
                state.isPrivateView
            ) {
                if (expandedSidebarVisible) {
                    emptyList()
                } else {
                    state.visibleTabs.filter { !it.isStartPage && !it.isUnloaded && it.id != state.activeTabId }.take(4)
                }
            }
            val bookmarks by bookmarksFlow?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(emptyList()) }
            val history by historyFlow?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(emptyList()) }
            val recentBookmarks = remember(bookmarks) { bookmarks.take(4) }
            val recentHistory = remember(history) { history.take(4) }

            if (!isPrivate && (jumpTabs.isNotEmpty() || recentBookmarks.isNotEmpty() || recentHistory.isNotEmpty())) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val sectionTitle = when {
                        jumpTabs.isNotEmpty() -> "Open in ${state.activeSpace?.name ?: "Space"}"
                        recentBookmarks.isNotEmpty() -> "Bookmarks"
                        else -> "Recent"
                    }
                    Text(
                        text = sectionTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )

                    val cards: List<StartJumpItem> = remember(jumpTabs, recentBookmarks, recentHistory, onSelectTab, onOpenUrl) {
                        when {
                            jumpTabs.isNotEmpty() -> jumpTabs.map {
                                StartJumpItem(
                                    title = it.displayTitle.ifBlank { it.displayHost },
                                    subtitle = buildString {
                                        append(it.displayHost)
                                        if (it.resolvedSiteMode == SiteMode.DESKTOP) append(" · Desktop")
                                    },
                                    url = it.url,
                                    customIcon = it.customIcon,
                                    fallbackIcon = if (it.resolvedSiteMode == SiteMode.DESKTOP) Icons.Rounded.DesktopWindows else Icons.Rounded.Tab,
                                    onClick = { onSelectTab(it.id) }
                                )
                            }
                            recentBookmarks.isNotEmpty() -> recentBookmarks.map {
                                StartJumpItem(
                                    title = it.title,
                                    subtitle = OmniboxEngine.extractHost(it.url),
                                    url = it.url,
                                    customIcon = null,
                                    fallbackIcon = Icons.Rounded.Bookmark,
                                    onClick = { onOpenUrl(it.url) }
                                )
                            }
                            else -> recentHistory.map {
                                StartJumpItem(
                                    title = it.title,
                                    subtitle = OmniboxEngine.extractHost(it.url),
                                    url = it.url,
                                    customIcon = null,
                                    fallbackIcon = Icons.Rounded.History,
                                    onClick = { onOpenUrl(it.url) }
                                )
                            }
                        }
                    }

                    cards.chunked(jumpBackInColumns).forEach { rowCards ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            rowCards.forEach { card ->
                                Surface(
                                    onClick = card.onClick,
                                    shape = RoundedCornerShape(18.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(
                                        1.dp,
                                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 84.dp)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            SiteIconBadge(
                                                url = card.url,
                                                fallbackLabel = card.title,
                                                customIcon = card.customIcon,
                                                size = 22.dp,
                                                iconSize = 16.dp,
                                                shape = RoundedCornerShape(6.dp),
                                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                                fallbackVector = card.fallbackIcon,
                                                fillImageToContainer = true
                                            )
                                            Text(
                                                text = card.title,
                                                style = MaterialTheme.typography.titleSmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Spacer(Modifier.height(10.dp))
                                        Text(
                                            text = card.subtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            repeat(jumpBackInColumns - rowCards.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            if (addBottomNavInset) {
                Spacer(modifier = Modifier.windowInsetsBottomHeight(WindowInsets.bottomSafeChrome))
            }
            if (extraBottomPadding > 0.dp) {
                Spacer(modifier = Modifier.height(extraBottomPadding))
            }
        }
    }


    StartPageDialogsHost(
        state = state,
        dialogState = dialogState,
        essentials = essentials,
        localPinnedEntries = localPinnedEntries,
        zenPinned = zenPinned,
        onAddEssential = onAddEssential,
        onRemoveEssential = onRemoveEssential,
        onEnterRowReorderMode = { mode -> rowReorderMode = mode },
        onEnterSpacesReorderMode = { isReorderingSpaces = true },
        itemCallbacks = itemCallbacks
    )
}

internal fun resolveStartPageTileColumns(availableWidthDp: Int): Int = when {
    availableWidthDp < 340 -> 3
    availableWidthDp < 540 -> 4
    else -> 5
}

internal fun resolveJumpBackInColumns(availableWidthDp: Int): Int = when {
    availableWidthDp < 320 -> 1
    availableWidthDp < 600 -> 2
    else -> 3
}
