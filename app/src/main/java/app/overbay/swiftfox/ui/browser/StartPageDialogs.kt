package app.overbay.swiftfox.ui.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import app.overbay.swiftfox.ui.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import app.overbay.swiftfox.ui.icons.rounded.DriveFileMove
import app.overbay.swiftfox.ui.icons.rounded.Folder
import app.overbay.swiftfox.ui.icons.rounded.FolderOpen
import app.overbay.swiftfox.ui.icons.rounded.Palette
import app.overbay.swiftfox.ui.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import app.overbay.swiftfox.ui.icons.rounded.StarOutline
import app.overbay.swiftfox.ui.icons.rounded.SwapVert
import app.overbay.swiftfox.ui.icons.rounded.Tab
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.overbay.swiftfox.data.db.EssentialEntity
import app.overbay.swiftfox.data.db.PinnedFolderEntity
import app.overbay.swiftfox.data.db.SpaceEntity
import app.overbay.swiftfox.data.db.ZenPinnedItemEntity
import app.overbay.swiftfox.data.prefs.SiteMode
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.ui.components.CustomIconPickerSheet
import app.overbay.swiftfox.ui.components.EditTitleAndUrlDialog
import app.overbay.swiftfox.ui.components.ItemActionBottomSheet
import app.overbay.swiftfox.ui.components.RenameSpaceDialog
import app.overbay.swiftfox.ui.components.SheetActionItem
import app.overbay.swiftfox.ui.components.SiteIconBadge
import app.overbay.swiftfox.ui.components.SpaceIconGlyph
import app.overbay.swiftfox.ui.tabs.CollapsedRailFolderQuickPickSheet
import app.overbay.swiftfox.ui.tabs.DeletePinnedFolderDialog
import app.overbay.swiftfox.ui.tabs.DeleteSpaceDialog
import app.overbay.swiftfox.ui.tabs.MoveToFolderBottomSheet
import app.overbay.swiftfox.ui.tabs.MoveToSpaceBottomSheet
import app.overbay.swiftfox.ui.tabs.PinnedFolderNameDialog
import app.overbay.swiftfox.ui.tabs.RailFolderQuickPickItem
import app.overbay.swiftfox.ui.tabs.SidebarPinnedEntry
import app.overbay.swiftfox.ui.tabs.WorkspaceItemCallbacks


internal class StartPageDialogState {
    var showAddEssentialDialog by mutableStateOf(false)

    var actionEssential by mutableStateOf<EssentialEntity?>(null)
    var essentialToEdit by mutableStateOf<EssentialEntity?>(null)
    var essentialToPickIcon by mutableStateOf<EssentialEntity?>(null)

    var actionPinnedTab by mutableStateOf<BrowserTabUi?>(null)
    var pinnedTabToEdit by mutableStateOf<BrowserTabUi?>(null)
    var pinnedTabToPickIcon by mutableStateOf<BrowserTabUi?>(null)
    var pinnedTabToMoveToFolder by mutableStateOf<BrowserTabUi?>(null)
    var pinnedTabToMoveToSpace by mutableStateOf<BrowserTabUi?>(null)
    var showCreateFolderDialog by mutableStateOf(false)
    var createFolderInitialTabId by mutableStateOf<String?>(null)

    var actionFolder by mutableStateOf<PinnedFolderEntity?>(null)
    var folderToRename by mutableStateOf<PinnedFolderEntity?>(null)
    var folderToPickIcon by mutableStateOf<PinnedFolderEntity?>(null)
    var folderToDelete by mutableStateOf<PinnedFolderEntity?>(null)
    var quickPickLocalFolderId by mutableStateOf<String?>(null)
    var quickPickZenFolder by mutableStateOf<Pair<String, String>?>(null)

    var actionZenPinned by mutableStateOf<ZenPinnedItemEntity?>(null)
    var zenPinnedToEdit by mutableStateOf<ZenPinnedItemEntity?>(null)
    var zenPinnedToPickIcon by mutableStateOf<ZenPinnedItemEntity?>(null)
    var zenPinnedToMoveToSpace by mutableStateOf<ZenPinnedItemEntity?>(null)

    var actionSpace by mutableStateOf<SpaceEntity?>(null)
    var spaceToRename by mutableStateOf<SpaceEntity?>(null)
    var spaceToPickIcon by mutableStateOf<SpaceEntity?>(null)
    var spaceToDelete by mutableStateOf<SpaceEntity?>(null)
}

@Composable
internal fun StartPageDialogsHost(
    state: BrowserUiState,
    dialogState: StartPageDialogState,
    essentials: List<EssentialEntity>,
    localPinnedEntries: List<SidebarPinnedEntry>,
    zenPinned: List<ZenPinnedItemEntity>,
    onAddEssential: (String, String) -> Unit,
    onRemoveEssential: (String) -> Unit,
    onEnterRowReorderMode: (StartPageRowReorderMode) -> Unit,
    onEnterSpacesReorderMode: () -> Unit,
    itemCallbacks: WorkspaceItemCallbacks
) {
    if (dialogState.showAddEssentialDialog) {
        AddEssentialDialog(
            onDismiss = { dialogState.showAddEssentialDialog = false },
            onConfirm = { title, url ->
                dialogState.showAddEssentialDialog = false
                onAddEssential(title, url)
            }
        )
    }

    dialogState.actionEssential?.let { target ->
        val boundTab = state.tabForEssential(target.id)
        val actions = buildList {
            if (boundTab != null) {
                add(
                    SheetActionItem(
                        label = "Close tab",
                        icon = Icons.Rounded.Close,
                        onClick = { itemCallbacks.onCloseEssentialTab(target.id) }
                    )
                )
                if (!boundTab.url.equals(target.url, ignoreCase = true)) {
                    add(
                        SheetActionItem(
                            label = "Reset to pinned URL",
                            icon = Icons.Rounded.Refresh,
                            onClick = { itemCallbacks.onResetEssentialTab(target.id) }
                        )
                    )
                }
            }
            add(
                SheetActionItem(
                    label = "Edit title & URL",
                    icon = Icons.Rounded.Edit,
                    onClick = { dialogState.essentialToEdit = target }
                )
            )
            add(
                SheetActionItem(
                    label = "Set custom icon",
                    icon = Icons.Rounded.Palette,
                    onClick = { dialogState.essentialToPickIcon = target }
                )
            )
            add(
                SheetActionItem(
                    label = "Reorder",
                    icon = Icons.Rounded.SwapVert,
                    enabled = essentials.size > 1,
                    onClick = { onEnterRowReorderMode(StartPageRowReorderMode.ESSENTIALS) }
                )
            )
            add(
                SheetActionItem(
                    label = "Delete",
                    icon = Icons.Rounded.DeleteOutline,
                    isDestructive = true,
                    onClick = { onRemoveEssential(target.id) }
                )
            )
        }
        ItemActionBottomSheet(
            title = target.title,
            subtitle = if (boundTab != null) "${target.domain} · Open" else target.domain,
            leadingIcon = {
                SiteIconBadge(
                    url = target.url,
                    fallbackLabel = target.title,
                    customIcon = target.customIcon,
                    size = 40.dp,
                    iconSize = 24.dp,
                    shape = RoundedCornerShape(12.dp),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    fillImageToContainer = true
                )
            },
            actions = actions,
            onDismiss = { dialogState.actionEssential = null }
        )
    }

    dialogState.essentialToEdit?.let { target ->
        EditTitleAndUrlDialog(
            dialogTitle = "Edit Essential",
            initialTitle = target.title,
            initialUrl = target.url,
            onDismiss = { dialogState.essentialToEdit = null },
            onConfirm = { title, url ->
                itemCallbacks.onUpdateEssential(target.id, title, url)
                dialogState.essentialToEdit = null
            }
        )
    }

    dialogState.essentialToPickIcon?.let { target ->
        CustomIconPickerSheet(
            title = "Icon for ${target.title}",
            currentIconSpec = target.customIcon,
            allowResetToFavicon = true,
            previewUrl = target.url,
            previewLabel = target.title,
            onSelectIcon = { spec ->
                itemCallbacks.onSetEssentialCustomIcon(target.id, spec)
            },
            onDismiss = { dialogState.essentialToPickIcon = null }
        )
    }

    dialogState.actionPinnedTab?.let { target ->
        val actions = buildList {
            if (!target.isUnloaded) {
                add(
                    SheetActionItem(
                        label = "Close tab",
                        icon = Icons.Rounded.Close,
                        onClick = { itemCallbacks.onClosePinnedTab(target.id) }
                    )
                )
                if (!target.pinnedUrl.isNullOrBlank() && !target.url.equals(target.pinnedUrl, ignoreCase = true)) {
                    add(
                        SheetActionItem(
                            label = "Reset to pinned URL",
                            icon = Icons.Rounded.Refresh,
                            onClick = { itemCallbacks.onResetPinnedTab(target.id) }
                        )
                    )
                }
            }
            add(
                SheetActionItem(
                    label = "Unpin tab",
                    icon = Icons.Rounded.PushPin,
                    onClick = { itemCallbacks.onSetTabPinned(target.id, false) }
                )
            )
            add(
                SheetActionItem(
                    label = "Move to folder",
                    icon = Icons.Rounded.FolderOpen,
                    onClick = { dialogState.pinnedTabToMoveToFolder = target }
                )
            )
            if (state.spaces.size > 1) {
                add(
                    SheetActionItem(
                        label = "Move to Space",
                        icon = Icons.Rounded.DriveFileMove,
                        onClick = { dialogState.pinnedTabToMoveToSpace = target }
                    )
                )
            }
            if (!target.isStartPage) {
                add(
                    SheetActionItem(
                        label = "Add to Essentials",
                        icon = Icons.Rounded.StarOutline,
                        onClick = { itemCallbacks.onAddTabToEssentials(target.id) }
                    )
                )
            }
            add(
                SheetActionItem(
                    label = "Edit pinned URL & label",
                    icon = Icons.Rounded.Edit,
                    onClick = { dialogState.pinnedTabToEdit = target }
                )
            )
            add(
                SheetActionItem(
                    label = "Set custom icon",
                    icon = Icons.Rounded.Palette,
                    onClick = { dialogState.pinnedTabToPickIcon = target }
                )
            )
            add(
                SheetActionItem(
                    label = "Reorder pinned",
                    icon = Icons.Rounded.SwapVert,
                    enabled = localPinnedEntries.size > 1,
                    onClick = { onEnterRowReorderMode(StartPageRowReorderMode.PINNED_TABS) }
                )
            )
            add(
                SheetActionItem(
                    label = "Delete pin",
                    icon = Icons.Rounded.DeleteOutline,
                    isDestructive = true,
                    onClick = { itemCallbacks.onDeletePinnedTab(target.id) }
                )
            )
        }
        val subtitle = buildString {
            append(target.displayHost.ifBlank { "Start Page" })
            append(if (target.isUnloaded) " · Unloaded" else " · Open")
        }
        ItemActionBottomSheet(
            title = target.displayTitle,
            subtitle = subtitle,
            leadingIcon = {
                SiteIconBadge(
                    url = target.url,
                    fallbackLabel = target.displayHost.ifBlank { target.displayTitle },
                    customIcon = target.customIcon,
                    size = 40.dp,
                    iconSize = 24.dp,
                    shape = RoundedCornerShape(12.dp),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    fillImageToContainer = true
                )
            },
            actions = actions,
            onDismiss = { dialogState.actionPinnedTab = null }
        )
    }

    dialogState.pinnedTabToEdit?.let { target ->
        EditTitleAndUrlDialog(
            dialogTitle = "Edit Pinned Tab",
            initialTitle = target.displayTitle,
            initialUrl = if (target.isStartPage) "" else target.url,
            onDismiss = { dialogState.pinnedTabToEdit = null },
            onConfirm = { title, url ->
                itemCallbacks.onEditTabTitleAndUrl(target.id, title, url)
                dialogState.pinnedTabToEdit = null
            }
        )
    }

    dialogState.pinnedTabToPickIcon?.let { target ->
        CustomIconPickerSheet(
            title = "Icon for ${target.displayTitle}",
            currentIconSpec = target.customIcon,
            allowResetToFavicon = true,
            previewUrl = target.url,
            previewLabel = target.displayHost.ifBlank { target.displayTitle },
            onSelectIcon = { spec -> itemCallbacks.onSetTabCustomIcon(target.id, spec) },
            onDismiss = { dialogState.pinnedTabToPickIcon = null }
        )
    }

    dialogState.actionZenPinned?.let { target ->
        val boundTab = state.tabForZenPinned(target.id)
        val actions = buildList {
            if (boundTab != null) {
                add(
                    SheetActionItem(
                        label = "Close tab",
                        icon = Icons.Rounded.Close,
                        onClick = { itemCallbacks.onCloseZenPinnedTab(target.id) }
                    )
                )
                if (!boundTab.url.equals(target.url, ignoreCase = true)) {
                    add(
                        SheetActionItem(
                            label = "Reset to pinned URL",
                            icon = Icons.Rounded.Refresh,
                            onClick = { itemCallbacks.onResetZenPinnedTab(target.id) }
                        )
                    )
                }
            }
            add(
                SheetActionItem(
                    label = "Edit title & URL",
                    icon = Icons.Rounded.Edit,
                    onClick = { dialogState.zenPinnedToEdit = target }
                )
            )
            add(
                SheetActionItem(
                    label = "Set custom icon",
                    icon = Icons.Rounded.Palette,
                    onClick = { dialogState.zenPinnedToPickIcon = target }
                )
            )
            add(
                SheetActionItem(
                    label = "Add to Essentials",
                    icon = Icons.Rounded.StarOutline,
                    onClick = { itemCallbacks.onAddZenPinnedToEssentials(target.id) }
                )
            )
            if (state.spaces.size > 1) {
                add(
                    SheetActionItem(
                        label = "Move to Space",
                        icon = Icons.Rounded.DriveFileMove,
                        onClick = { dialogState.zenPinnedToMoveToSpace = target }
                    )
                )
            }
            add(
                SheetActionItem(
                    label = "Reorder synced pinned",
                    icon = Icons.Rounded.SwapVert,
                    enabled = zenPinned.size > 1,
                    onClick = { onEnterRowReorderMode(StartPageRowReorderMode.ZEN_PINNED) }
                )
            )
            add(
                SheetActionItem(
                    label = "Delete",
                    icon = Icons.Rounded.DeleteOutline,
                    isDestructive = true,
                    onClick = { itemCallbacks.onDeleteZenPinned(target.id) }
                )
            )
        }
        val hostLabel = OmniboxEngine.extractHost(target.url).ifBlank { target.url }
        ItemActionBottomSheet(
            title = target.title,
            subtitle = if (boundTab != null) "$hostLabel · Open" else hostLabel,
            leadingIcon = {
                SiteIconBadge(
                    url = target.url,
                    fallbackLabel = target.title,
                    customIcon = target.customIcon,
                    size = 40.dp,
                    iconSize = 24.dp,
                    shape = RoundedCornerShape(12.dp),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    fillImageToContainer = true
                )
            },
            actions = actions,
            onDismiss = { dialogState.actionZenPinned = null }
        )
    }

    dialogState.zenPinnedToEdit?.let { target ->
        EditTitleAndUrlDialog(
            dialogTitle = "Edit Pinned Item",
            initialTitle = target.title,
            initialUrl = target.url,
            onDismiss = { dialogState.zenPinnedToEdit = null },
            onConfirm = { title, url ->
                itemCallbacks.onUpdateZenPinned(target.id, title, url)
                dialogState.zenPinnedToEdit = null
            }
        )
    }

    dialogState.zenPinnedToPickIcon?.let { target ->
        CustomIconPickerSheet(
            title = "Icon for ${target.title}",
            currentIconSpec = target.customIcon,
            allowResetToFavicon = true,
            previewUrl = target.url,
            previewLabel = target.title,
            onSelectIcon = { spec -> itemCallbacks.onSetZenPinnedCustomIcon(target.id, spec) },
            onDismiss = { dialogState.zenPinnedToPickIcon = null }
        )
    }

    dialogState.pinnedTabToMoveToFolder?.let { target ->
        val spaceFolders = remember(state.pinnedFolders, target.spaceId) {
            state.pinnedFolders
                .filter { it.spaceId == target.spaceId }
                .sortedWith(compareBy({ it.sortOrder }, { it.createdAt }))
        }
        val tabCounts = remember(state.tabs, target.spaceId) {
            state.tabs
                .filter { !it.isPrivate && it.isPinned && !it.isBoundWorkspaceTab && it.spaceId == target.spaceId && it.folderId != null }
                .groupingBy { it.folderId!! }
                .eachCount()
        }
        MoveToFolderBottomSheet(
            tabTitle = target.displayTitle,
            currentFolderId = target.folderId,
            foldersInSpace = spaceFolders,
            tabCountByFolder = tabCounts,
            onMoveToFolder = { folderId -> itemCallbacks.onMovePinnedTabToFolder(target.id, folderId) },
            onRequestNewFolder = {
                dialogState.createFolderInitialTabId = target.id
                dialogState.showCreateFolderDialog = true
            },
            onDismiss = { dialogState.pinnedTabToMoveToFolder = null }
        )
    }

    if (dialogState.showCreateFolderDialog) {
        PinnedFolderNameDialog(
            dialogTitle = "New Pinned Folder",
            confirmLabel = "Create",
            onDismiss = {
                dialogState.showCreateFolderDialog = false
                dialogState.createFolderInitialTabId = null
            },
            onConfirm = { name ->
                val initialId = dialogState.createFolderInitialTabId
                dialogState.showCreateFolderDialog = false
                dialogState.createFolderInitialTabId = null
                itemCallbacks.onCreatePinnedFolder(name, initialId)
            }
        )
    }

    dialogState.pinnedTabToMoveToSpace?.let { target ->
        MoveToSpaceBottomSheet(
            tabTitle = target.displayTitle,
            currentSpaceId = target.spaceId,
            spaces = state.spaces,
            onSelectSpace = { destSpaceId -> itemCallbacks.onMoveTabToSpace(target.id, destSpaceId) },
            onDismiss = { dialogState.pinnedTabToMoveToSpace = null }
        )
    }

    dialogState.zenPinnedToMoveToSpace?.let { target ->
        MoveToSpaceBottomSheet(
            tabTitle = target.title,
            currentSpaceId = target.spaceId,
            spaces = state.spaces,
            onSelectSpace = { destSpaceId -> itemCallbacks.onMoveZenPinnedToSpace(target.id, destSpaceId) },
            onDismiss = { dialogState.zenPinnedToMoveToSpace = null }
        )
    }

    dialogState.actionFolder?.let { target ->
        val folderTabs = state.tabs.filter {
            !it.isPrivate && it.isPinned && !it.isBoundWorkspaceTab &&
                it.spaceId == target.spaceId && it.folderId == target.id
        }
        ItemActionBottomSheet(
            title = target.name,
            subtitle = "Pinned folder · ${folderTabs.size} ${if (folderTabs.size == 1) "tab" else "tabs"}",
            leadingIcon = {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        val iconSpec = target.customIcon
                        if (iconSpec != null) {
                            SpaceIconGlyph(
                                iconKey = iconSpec,
                                tint = MaterialTheme.colorScheme.primary,
                                size = 22.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            },
            actions = listOf(
                SheetActionItem(
                    label = "Rename folder",
                    icon = Icons.Rounded.Edit,
                    onClick = { dialogState.folderToRename = target }
                ),
                SheetActionItem(
                    label = "Set custom icon",
                    icon = Icons.Rounded.Palette,
                    onClick = { dialogState.folderToPickIcon = target }
                ),
                SheetActionItem(
                    label = "Reorder pinned",
                    icon = Icons.Rounded.SwapVert,
                    enabled = localPinnedEntries.size > 1,
                    onClick = { onEnterRowReorderMode(StartPageRowReorderMode.PINNED_TABS) }
                ),
                SheetActionItem(
                    label = "Delete folder",
                    icon = Icons.Rounded.DeleteOutline,
                    isDestructive = true,
                    onClick = { dialogState.folderToDelete = target }
                )
            ),
            onDismiss = { dialogState.actionFolder = null }
        )
    }

    dialogState.folderToRename?.let { target ->
        PinnedFolderNameDialog(
            dialogTitle = "Rename Folder",
            initialName = target.name,
            confirmLabel = "Save",
            onDismiss = { dialogState.folderToRename = null },
            onConfirm = { newName ->
                itemCallbacks.onRenamePinnedFolder(target.id, newName)
                dialogState.folderToRename = null
            }
        )
    }

    dialogState.folderToPickIcon?.let { target ->
        CustomIconPickerSheet(
            title = "Icon for ${target.name}",
            currentIconSpec = target.customIcon ?: "icon:folder",
            allowResetToFavicon = false,
            onSelectIcon = { spec -> itemCallbacks.onSetPinnedFolderCustomIcon(target.id, spec) },
            onDismiss = { dialogState.folderToPickIcon = null }
        )
    }

    dialogState.folderToDelete?.let { target ->
        val containedCount = state.tabs.count {
            !it.isPrivate && it.isPinned && !it.isBoundWorkspaceTab &&
                it.spaceId == target.spaceId && it.folderId == target.id
        }
        DeletePinnedFolderDialog(
            folder = target,
            containedTabCount = containedCount,
            onDismiss = { dialogState.folderToDelete = null },
            onKeepPinnedTabs = {
                dialogState.folderToDelete = null
                itemCallbacks.onDeletePinnedFolder(target.id, false)
            },
            onDeleteFolderAndPins = {
                dialogState.folderToDelete = null
                itemCallbacks.onDeletePinnedFolder(target.id, true)
            }
        )
    }

    dialogState.quickPickLocalFolderId?.let { folderId ->
        val folder = state.pinnedFolders.firstOrNull { it.id == folderId }
        if (folder == null) {
            LaunchedEffect(folderId) { dialogState.quickPickLocalFolderId = null }
        } else {
            val childTabs = remember(state.tabs, folder.id, folder.spaceId) {
                state.tabs
                    .filter {
                        !it.isPrivate && it.isPinned && !it.isBoundWorkspaceTab &&
                            it.spaceId == folder.spaceId && it.folderId == folder.id
                    }
                    .sortedWith(compareBy<BrowserTabUi> { it.sortOrder }.thenBy { it.id })
            }
            val quickItems = remember(childTabs, state.activeTabId) {
                childTabs.map { tab ->
                    RailFolderQuickPickItem(
                        id = tab.id,
                        title = tab.displayTitle,
                        url = tab.url,
                        subtitle = tab.displayHost.ifBlank { "Start Page" },
                        customIcon = tab.customIcon,
                        isLoaded = !tab.isUnloaded,
                        isActive = !tab.isUnloaded && tab.id == state.activeTabId,
                        isDesktopMode = tab.resolvedSiteMode == SiteMode.DESKTOP,
                        isPlayingMedia = tab.isPlayingMedia
                    )
                }
            }
            CollapsedRailFolderQuickPickSheet(
                folderName = folder.name,
                folderCustomIcon = folder.customIcon,
                isSyncedZenFolder = false,
                items = quickItems,
                onSelectItem = { tabId -> itemCallbacks.onActivatePinnedTab(tabId) },
                onLongPressItem = { tabId ->
                    dialogState.actionPinnedTab = childTabs.firstOrNull { it.id == tabId }
                },
                onCloseLoadedItem = { tabId -> itemCallbacks.onClosePinnedTab(tabId) },
                onManageFolder = { dialogState.actionFolder = folder },
                onDismiss = { dialogState.quickPickLocalFolderId = null }
            )
        }
    }

    dialogState.quickPickZenFolder?.let { (spaceId, folderName) ->
        val zenItems = remember(state.zenPinnedItems, spaceId, folderName) {
            state.zenPinnedItems.filter {
                it.spaceId == spaceId && it.folderName?.trim() == folderName
            }
        }
        val quickItems = remember(zenItems, state.tabs, state.activeTabId) {
            zenItems.map { item ->
                val boundTab = state.tabForZenPinned(item.id)
                RailFolderQuickPickItem(
                    id = item.id,
                    title = item.title,
                    url = item.url,
                    subtitle = boundTab?.displayHost?.takeIf { it.isNotBlank() }
                        ?: OmniboxEngine.extractHost(item.url),
                    customIcon = item.customIcon,
                    isLoaded = boundTab != null,
                    isActive = boundTab != null && boundTab.id == state.activeTabId,
                    isDesktopMode = boundTab?.resolvedSiteMode == SiteMode.DESKTOP,
                    isPlayingMedia = boundTab?.isPlayingMedia == true
                )
            }
        }
        CollapsedRailFolderQuickPickSheet(
            folderName = folderName,
            folderCustomIcon = null,
            isSyncedZenFolder = true,
            items = quickItems,
            onSelectItem = { zenId -> itemCallbacks.onActivateZenPinned(zenId) },
            onLongPressItem = { zenId ->
                dialogState.actionZenPinned = zenItems.firstOrNull { it.id == zenId }
            },
            onCloseLoadedItem = { zenId -> itemCallbacks.onCloseZenPinnedTab(zenId) },
            onManageFolder = null,
            onDismiss = { dialogState.quickPickZenFolder = null }
        )
    }

    dialogState.actionSpace?.let { target ->
        ItemActionBottomSheet(
            title = target.name,
            subtitle = "Space",
            leadingIcon = {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        SpaceIconGlyph(
                            iconKey = target.iconKey,
                            tint = MaterialTheme.colorScheme.primary,
                            size = 22.dp
                        )
                    }
                }
            },
            actions = listOf(
                SheetActionItem(
                    label = "Rename Space",
                    icon = Icons.Rounded.Edit,
                    onClick = { dialogState.spaceToRename = target }
                ),
                SheetActionItem(
                    label = "Change icon",
                    icon = Icons.Rounded.Palette,
                    onClick = { dialogState.spaceToPickIcon = target }
                ),
                SheetActionItem(
                    label = "Reorder Spaces",
                    icon = Icons.Rounded.SwapVert,
                    enabled = state.spaces.size > 1,
                    onClick = { onEnterSpacesReorderMode() }
                ),
                SheetActionItem(
                    label = "Delete Space",
                    icon = Icons.Rounded.DeleteOutline,
                    isDestructive = true,
                    enabled = state.spaces.size > 1,
                    onClick = { dialogState.spaceToDelete = target }
                )
            ),
            onDismiss = { dialogState.actionSpace = null }
        )
    }

    dialogState.spaceToRename?.let { target ->
        RenameSpaceDialog(
            initialName = target.name,
            onDismiss = { dialogState.spaceToRename = null },
            onConfirm = { newName ->
                itemCallbacks.onRenameSpace(target.id, newName)
                dialogState.spaceToRename = null
            }
        )
    }

    dialogState.spaceToPickIcon?.let { target ->
        CustomIconPickerSheet(
            title = "Icon for ${target.name}",
            currentIconSpec = target.iconKey,
            allowResetToFavicon = false,
            onSelectIcon = { spec ->
                if (spec != null) itemCallbacks.onSetSpaceIcon(target.id, spec)
            },
            onDismiss = { dialogState.spaceToPickIcon = null }
        )
    }

    dialogState.spaceToDelete?.let { target ->
        DeleteSpaceDialog(
            space = target,
            onDismiss = { dialogState.spaceToDelete = null },
            onConfirm = {
                itemCallbacks.onDeleteSpace(target.id)
                dialogState.spaceToDelete = null
            }
        )
    }
}

@Composable
internal fun AddEssentialDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pin Essential") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Label") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Address (e.g. github.com)") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (url.isNotBlank()) onConfirm(title, url) },
                enabled = url.isNotBlank()
            ) {
                Text("Pin")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
