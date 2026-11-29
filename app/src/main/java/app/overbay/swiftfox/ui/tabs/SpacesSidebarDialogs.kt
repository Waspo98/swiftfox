package app.overbay.swiftfox.ui.tabs

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import app.overbay.swiftfox.ui.icons.rounded.CreateNewFolder
import app.overbay.swiftfox.ui.icons.rounded.DeleteOutline
import app.overbay.swiftfox.ui.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Edit
import app.overbay.swiftfox.ui.icons.rounded.Folder
import app.overbay.swiftfox.ui.icons.rounded.FolderOpen
import app.overbay.swiftfox.ui.icons.rounded.Palette
import app.overbay.swiftfox.ui.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import app.overbay.swiftfox.ui.icons.rounded.StarOutline
import app.overbay.swiftfox.ui.icons.rounded.SwapVert
import app.overbay.swiftfox.ui.icons.rounded.Tab
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import app.overbay.swiftfox.data.db.EssentialEntity
import app.overbay.swiftfox.data.db.PinnedFolderEntity
import app.overbay.swiftfox.data.db.SpaceEntity
import app.overbay.swiftfox.data.db.ZenPinnedItemEntity
import app.overbay.swiftfox.data.prefs.SiteMode
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.ui.browser.BrowserTabUi
import app.overbay.swiftfox.ui.browser.BrowserUiState
import app.overbay.swiftfox.ui.components.CustomIconPickerSheet
import app.overbay.swiftfox.ui.components.EditTitleAndUrlDialog
import app.overbay.swiftfox.ui.components.ItemActionBottomSheet
import app.overbay.swiftfox.ui.components.RenameSpaceDialog
import app.overbay.swiftfox.ui.components.SheetActionItem
import app.overbay.swiftfox.ui.components.SiteIconBadge
import app.overbay.swiftfox.ui.components.SpaceIconGlyph
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxBrandAppearance
import app.overbay.swiftfox.ui.theme.SwiftfoxEmblem
import app.overbay.swiftfox.ui.theme.SwiftfoxEmblemVariant


internal class SpacesSidebarDialogState {
    var showCreateSpaceDialog by mutableStateOf(false)
    var showCloseAllSheet by mutableStateOf(false)

    var actionSpace by mutableStateOf<SpaceEntity?>(null)
    var spaceToRename by mutableStateOf<SpaceEntity?>(null)
    var spaceToPickIcon by mutableStateOf<SpaceEntity?>(null)
    var spaceToDelete by mutableStateOf<SpaceEntity?>(null)

    var actionEssential by mutableStateOf<EssentialEntity?>(null)
    var essentialToEdit by mutableStateOf<EssentialEntity?>(null)
    var essentialToPickIcon by mutableStateOf<EssentialEntity?>(null)

    var showCreateFolderDialog by mutableStateOf(false)
    var createFolderInitialTabId by mutableStateOf<String?>(null)
    var actionFolder by mutableStateOf<PinnedFolderEntity?>(null)
    var folderToRename by mutableStateOf<PinnedFolderEntity?>(null)
    var folderToPickIcon by mutableStateOf<PinnedFolderEntity?>(null)
    var folderToDelete by mutableStateOf<PinnedFolderEntity?>(null)

    var actionTab by mutableStateOf<BrowserTabUi?>(null)
    var tabToEdit by mutableStateOf<BrowserTabUi?>(null)
    var tabToPickIcon by mutableStateOf<BrowserTabUi?>(null)
    var tabToMoveToFolder by mutableStateOf<BrowserTabUi?>(null)
    var tabToMoveToSpace by mutableStateOf<BrowserTabUi?>(null)

    var actionZenPinned by mutableStateOf<ZenPinnedItemEntity?>(null)
    var zenPinnedToEdit by mutableStateOf<ZenPinnedItemEntity?>(null)
    var zenPinnedToPickIcon by mutableStateOf<ZenPinnedItemEntity?>(null)
    var zenPinnedToMoveToSpace by mutableStateOf<ZenPinnedItemEntity?>(null)

    var railQuickPickLocalFolderId by mutableStateOf<String?>(null)
    var railQuickPickZenFolder by mutableStateOf<Pair<String, String>?>(null)
}

@Composable
internal fun SpacesSidebarDialogsHost(
    state: BrowserUiState,
    dialogState: SpacesSidebarDialogState,
    isEffectiveExpanded: Boolean,
    onCreateSpace: (String, String) -> Unit,
    onDeleteSpace: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onEnterReorderMode: (SidebarReorderMode, String?) -> Unit,
    itemCallbacks: WorkspaceItemCallbacks
) {
    // --- Dialogs & Action Sheets ---

    if (dialogState.showCreateSpaceDialog) {
        CreateSpaceDialog(
            onDismiss = { dialogState.showCreateSpaceDialog = false },
            onConfirm = { name, iconKey ->
                dialogState.showCreateSpaceDialog = false
                onCreateSpace(name, iconKey)
            }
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
            actions = buildList {
                add(
                    SheetActionItem(
                        label = "Rename Space",
                        icon = Icons.Rounded.Edit,
                        onClick = { dialogState.spaceToRename = target }
                    )
                )
                add(
                    SheetActionItem(
                        label = "Change icon",
                        icon = Icons.Rounded.Palette,
                        onClick = { dialogState.spaceToPickIcon = target }
                    )
                )
                if (!state.isPrivateView && target.id == state.activeSpaceId) {
                    add(
                        SheetActionItem(
                            label = "New pinned folder",
                            icon = Icons.Rounded.CreateNewFolder,
                            onClick = {
                                dialogState.createFolderInitialTabId = null
                                dialogState.showCreateFolderDialog = true
                            }
                        )
                    )
                }
                add(
                    SheetActionItem(
                        label = "Reorder Spaces",
                        icon = Icons.Rounded.SwapVert,
                        enabled = state.spaces.size > 1 && isEffectiveExpanded,
                        onClick = { onEnterReorderMode(SidebarReorderMode.SPACES, null) }
                    )
                )
                add(
                    SheetActionItem(
                        label = "Delete Space",
                        icon = Icons.Rounded.DeleteOutline,
                        isDestructive = true,
                        enabled = state.spaces.size > 1,
                        onClick = { dialogState.spaceToDelete = target }
                    )
                )
            },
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
                onDeleteSpace(target.id)
                dialogState.spaceToDelete = null
            }
        )
    }

    if (dialogState.showCloseAllSheet) {
        CloseAllTabsSheet(
            state = state,
            onCloseLoadedPinnedAndEssentials = itemCallbacks.onCloseAllLoadedPinnedAndEssentials,
            onCloseOpenTabsInSpace = itemCallbacks.onCloseAllOpenTabsInSpace,
            onCloseEverythingInSpace = itemCallbacks.onCloseEverythingInSpace,
            onDismiss = { dialogState.showCloseAllSheet = false }
        )
    }

    dialogState.actionEssential?.let { target ->
        val boundTab = state.tabForEssential(target.id)
        val essentialActions = buildList {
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
                    label = "Reorder essentials",
                    icon = Icons.Rounded.SwapVert,
                    enabled = state.activeSpaceEssentials.size > 1,
                    onClick = { onEnterReorderMode(SidebarReorderMode.ESSENTIALS, null) }
                )
            )
            add(
                SheetActionItem(
                    label = "Delete",
                    icon = Icons.Rounded.DeleteOutline,
                    isDestructive = true,
                    onClick = { itemCallbacks.onRemoveEssential(target.id) }
                )
            )
        }
        val subtitleText = when {
            boundTab == null -> target.domain
            boundTab.displayHost.isNotBlank() && !boundTab.displayHost.equals(target.domain, ignoreCase = true) ->
                "${boundTab.displayHost} · Open"
            else -> "${target.domain} · Open"
        }
        ItemActionBottomSheet(
            title = target.title,
            subtitle = subtitleText,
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
            actions = essentialActions,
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

    dialogState.actionTab?.let { target ->
        val isPrivate = target.isPrivate
        val tabActions = buildList {
            if (!isPrivate) {
                if (target.isPinned && !target.isUnloaded) {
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
                        label = if (target.isPinned) "Unpin tab" else "Pin tab",
                        icon = Icons.Rounded.PushPin,
                        onClick = { itemCallbacks.onSetTabPinned(target.id, !target.isPinned) }
                    )
                )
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
                        label = if (target.isPinned) "Edit pinned URL & label" else "Edit tab URL & label",
                        icon = Icons.Rounded.Edit,
                        onClick = { dialogState.tabToEdit = target }
                    )
                )
                add(
                    SheetActionItem(
                        label = "Set custom icon",
                        icon = Icons.Rounded.Palette,
                        onClick = { dialogState.tabToPickIcon = target }
                    )
                )
                if (target.isPinned) {
                    add(
                        SheetActionItem(
                            label = "Move to folder",
                            icon = Icons.Rounded.FolderOpen,
                            onClick = { dialogState.tabToMoveToFolder = target }
                        )
                    )
                }
                if (state.spaces.size > 1) {
                    add(
                        SheetActionItem(
                            label = "Move to Space",
                            icon = Icons.Rounded.DriveFileMove,
                            onClick = { dialogState.tabToMoveToSpace = target }
                        )
                    )
                }
            }
            if (isEffectiveExpanded) {
                if (target.isPinned && !isPrivate) {
                    val folderId = target.folderId
                    if (folderId != null) {
                        val folderTabCount = state.visiblePinnedTabs.count { it.folderId == folderId }
                        add(
                            SheetActionItem(
                                label = "Reorder tabs in folder",
                                icon = Icons.Rounded.SwapVert,
                                enabled = folderTabCount > 1,
                                onClick = {
                                    onEnterReorderMode(SidebarReorderMode.FOLDER_TABS, folderId)
                                }
                            )
                        )
                    }
                    val topLevelCount = WorkspacePinnedFolderLogic.buildLocalPinnedDisplayList(
                        state.pinnedFolders,
                        state.tabs,
                        target.spaceId
                    ).size
                    add(
                        SheetActionItem(
                            label = "Reorder pinned",
                            icon = Icons.Rounded.SwapVert,
                            enabled = topLevelCount > 1,
                            onClick = { onEnterReorderMode(SidebarReorderMode.PINNED_TABS, null) }
                        )
                    )
                } else {
                    add(
                        SheetActionItem(
                            label = "Reorder tabs",
                            icon = Icons.Rounded.SwapVert,
                            enabled = state.visibleRegularTabs.size > 1,
                            onClick = { onEnterReorderMode(SidebarReorderMode.OPEN_TABS, null) }
                        )
                    )
                }
            }
            add(
                SheetActionItem(
                    label = if (target.isPinned) "Delete pin" else "Close tab",
                    icon = Icons.Rounded.DeleteOutline,
                    isDestructive = true,
                    onClick = {
                        if (target.isPinned) {
                            itemCallbacks.onDeletePinnedTab(target.id)
                        } else {
                            onCloseTab(target.id)
                        }
                    }
                )
            )
        }
        val tabSubtitle = buildString {
            append(target.displayHost.ifBlank { "Start Page" })
            if (target.isPinned && !isPrivate) {
                append(if (target.isUnloaded) " · Unloaded" else " · Open")
            }
        }
        ItemActionBottomSheet(
            title = target.displayTitle,
            subtitle = tabSubtitle,
            leadingIcon = {
                if (target.isStartPage && target.customIcon == null) {
                    val brandAppearance = LocalSwiftfoxBrandAppearance.current
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            SwiftfoxEmblem(
                                size = 22.dp,
                                variant = if (isPrivate) {
                                    SwiftfoxEmblemVariant.PURPLE
                                } else {
                                    brandAppearance.effectiveEmblemVariant
                                },
                                isLightBackground = !isPrivate && brandAppearance.isLightChrome
                            )
                        }
                    }
                } else {
                    SiteIconBadge(
                        url = target.url,
                        fallbackLabel = target.displayHost.ifBlank { target.displayTitle },
                        customIcon = if (isPrivate) null else target.customIcon,
                        privateTabId = if (isPrivate) target.id else null,
                        size = 40.dp,
                        iconSize = 24.dp,
                        shape = RoundedCornerShape(12.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        fillImageToContainer = true
                    )
                }
            },
            actions = tabActions,
            onDismiss = { dialogState.actionTab = null }
        )
    }

    dialogState.tabToEdit?.let { target ->
        EditTitleAndUrlDialog(
            dialogTitle = if (target.isPinned) "Edit Pinned Tab" else "Edit Tab",
            initialTitle = target.displayTitle,
            initialUrl = if (target.isStartPage) "" else target.url,
            onDismiss = { dialogState.tabToEdit = null },
            onConfirm = { title, url ->
                itemCallbacks.onEditTabTitleAndUrl(target.id, title, url)
                dialogState.tabToEdit = null
            }
        )
    }

    dialogState.tabToPickIcon?.let { target ->
        CustomIconPickerSheet(
            title = "Icon for ${target.displayTitle}",
            currentIconSpec = target.customIcon,
            allowResetToFavicon = true,
            previewUrl = target.url,
            previewLabel = target.displayHost.ifBlank { target.displayTitle },
            onSelectIcon = { spec ->
                itemCallbacks.onSetTabCustomIcon(target.id, spec)
            },
            onDismiss = { dialogState.tabToPickIcon = null }
        )
    }

    dialogState.actionZenPinned?.let { target ->
        val boundTab = state.tabForZenPinned(target.id)
        val zenActions = buildList {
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
                    enabled = state.activeSpaceZenPinned.size > 1,
                    onClick = { onEnterReorderMode(SidebarReorderMode.ZEN_PINNED, null) }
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
        val zenSubtitle = if (boundTab != null) "$hostLabel · Open" else hostLabel
        ItemActionBottomSheet(
            title = target.title,
            subtitle = zenSubtitle,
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
            actions = zenActions,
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
            onSelectIcon = { spec ->
                itemCallbacks.onSetZenPinnedCustomIcon(target.id, spec)
            },
            onDismiss = { dialogState.zenPinnedToPickIcon = null }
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

    dialogState.actionFolder?.let { target ->
        val folderTabs = state.tabs.filter {
            !it.isPrivate && it.isPinned && !it.isBoundWorkspaceTab &&
                it.spaceId == target.spaceId && it.folderId == target.id
        }
        val topLevelCount = WorkspacePinnedFolderLogic.buildLocalPinnedDisplayList(
            state.pinnedFolders,
            state.tabs,
            target.spaceId
        ).size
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
            actions = buildList {
                add(
                    SheetActionItem(
                        label = "Rename folder",
                        icon = Icons.Rounded.Edit,
                        onClick = { dialogState.folderToRename = target }
                    )
                )
                add(
                    SheetActionItem(
                        label = "Set custom icon",
                        icon = Icons.Rounded.Palette,
                        onClick = { dialogState.folderToPickIcon = target }
                    )
                )
                if (isEffectiveExpanded) {
                    add(
                        SheetActionItem(
                            label = "Reorder tabs in folder",
                            icon = Icons.Rounded.SwapVert,
                            enabled = folderTabs.size > 1,
                            onClick = {
                                if (!target.isExpanded) {
                                    itemCallbacks.onTogglePinnedFolderExpanded(target.id)
                                }
                                onEnterReorderMode(SidebarReorderMode.FOLDER_TABS, target.id)
                            }
                        )
                    )
                    add(
                        SheetActionItem(
                            label = "Reorder pinned",
                            icon = Icons.Rounded.SwapVert,
                            enabled = topLevelCount > 1,
                            onClick = { onEnterReorderMode(SidebarReorderMode.PINNED_TABS, null) }
                        )
                    )
                }
                add(
                    SheetActionItem(
                        label = "Delete folder",
                        icon = Icons.Rounded.DeleteOutline,
                        isDestructive = true,
                        onClick = { dialogState.folderToDelete = target }
                    )
                )
            },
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
            onSelectIcon = { spec ->
                itemCallbacks.onSetPinnedFolderCustomIcon(target.id, spec)
            },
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

    dialogState.tabToMoveToFolder?.let { target ->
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
            onDismiss = { dialogState.tabToMoveToFolder = null }
        )
    }

    dialogState.tabToMoveToSpace?.let { target ->
        MoveToSpaceBottomSheet(
            tabTitle = target.displayTitle,
            currentSpaceId = target.spaceId,
            spaces = state.spaces,
            onSelectSpace = { destSpaceId -> itemCallbacks.onMoveTabToSpace(target.id, destSpaceId) },
            onDismiss = { dialogState.tabToMoveToSpace = null }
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

    dialogState.railQuickPickLocalFolderId?.let { folderId ->
        val folder = state.pinnedFolders.firstOrNull { it.id == folderId }
        if (folder == null) {
            LaunchedEffect(folderId) { dialogState.railQuickPickLocalFolderId = null }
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
                    dialogState.actionTab = childTabs.firstOrNull { it.id == tabId }
                },
                onCloseLoadedItem = { tabId -> itemCallbacks.onClosePinnedTab(tabId) },
                onManageFolder = { dialogState.actionFolder = folder },
                onDismiss = { dialogState.railQuickPickLocalFolderId = null }
            )
        }
    }

    dialogState.railQuickPickZenFolder?.let { (spaceId, folderName) ->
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
            onDismiss = { dialogState.railQuickPickZenFolder = null }
        )
    }
}
