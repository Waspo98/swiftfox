package app.overbay.swiftfox.ui.tabs

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import app.overbay.swiftfox.ui.components.safeChrome
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import app.overbay.swiftfox.ui.browser.BrowserUiState
import app.overbay.swiftfox.ui.browser.EmphasizedDecelerateEasing
import app.overbay.swiftfox.ui.theme.rememberReduceMotion


internal enum class SidebarReorderMode {
    NONE,
    SPACES,
    ESSENTIALS,
    PINNED_TABS,
    FOLDER_TABS,
    ZEN_PINNED,
    OPEN_TABS
}

@Composable
fun SpacesSidebar(
    state: BrowserUiState,
    expanded: Boolean,
    isOverlayDrawer: Boolean,
    bottomBarPresent: Boolean,
    onToggleExpanded: () -> Unit,
    onCloseDrawer: () -> Unit,
    onSelectSpace: (String) -> Unit,
    onTogglePrivate: (Boolean) -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onCreateTab: () -> Unit,
    onCreatePrivateTab: () -> Unit,
    onCreateSpace: (String, String) -> Unit,
    onDeleteSpace: (String) -> Unit,
    itemCallbacks: WorkspaceItemCallbacks = WorkspaceItemCallbacks(onDeleteSpace = onDeleteSpace),
    modifier: Modifier = Modifier
) {
    val dialogState = remember { SpacesSidebarDialogState() }
    var reorderMode by remember { mutableStateOf(SidebarReorderMode.NONE) }
    var reorderingFolderId by remember { mutableStateOf<String?>(null) }

    val reduceMotion = rememberReduceMotion()
    val isEffectiveExpanded = isOverlayDrawer || expanded

    // Exit reorder mode cleanly if the sidebar collapses or switches private/space view
    LaunchedEffect(isEffectiveExpanded, state.isPrivateView, state.activeSpaceId) {
        reorderMode = SidebarReorderMode.NONE
        reorderingFolderId = null
    }
    LaunchedEffect(reorderMode) {
        if (reorderMode != SidebarReorderMode.FOLDER_TABS) {
            reorderingFolderId = null
        }
    }

    val layoutDirection = LocalLayoutDirection.current
    val dockedStartInsetDp = if (isOverlayDrawer) {
        0.dp
    } else {
        WindowInsets.safeChrome
            .only(WindowInsetsSides.Start)
            .asPaddingValues()
            .calculateStartPadding(layoutDirection)
    }
    val expandedWidth = if (state.windowState.windowWidthDp < 780) 232.dp else 264.dp
    val targetWidth = if (expanded) expandedWidth else 72.dp
    val animatedWidthState = animateDpAsState(
        targetValue = targetWidth,
        animationSpec = if (reduceMotion) snap() else tween(260, easing = EmphasizedDecelerateEasing),
        label = "arc_sidebar_width"
    )
    val contentTargetWidth = (if (isEffectiveExpanded) expandedWidth else 72.dp) + dockedStartInsetDp

    val containerModifier = if (isOverlayDrawer) {
        modifier
            .fillMaxWidth(0.82f)
            .widthIn(max = 304.dp)
            .fillMaxHeight()
    } else {
        modifier
            .layout { measurable, constraints ->
                val widthPx = (animatedWidthState.value + dockedStartInsetDp).roundToPx().coerceIn(
                    constraints.minWidth,
                    constraints.maxWidth
                )
                val placeable = measurable.measure(
                    constraints.copy(minWidth = widthPx, maxWidth = widthPx)
                )
                layout(widthPx, placeable.height) {
                    placeable.placeRelative(0, 0)
                }
            }
            .fillMaxHeight()
            .clipToBounds()
    }

    val drawerShape = if (isOverlayDrawer) {
        RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp)
    } else {
        RectangleShape
    }

    Surface(
        modifier = containerModifier,
        shape = drawerShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = if (isOverlayDrawer) 3.dp else 1.dp,
        border = if (isOverlayDrawer) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        } else {
            null
        }
    ) {
        val innerColumnModifier = if (isOverlayDrawer) {
            Modifier.fillMaxSize()
        } else {
            Modifier
                .fillMaxHeight()
                .wrapContentWidth(align = Alignment.Start, unbounded = true)
                .width(contentTargetWidth)
        }
        Crossfade(
            targetState = isEffectiveExpanded,
            animationSpec = if (reduceMotion) snap() else tween(200),
            modifier = innerColumnModifier,
            label = "arc_sidebar_mode_crossfade"
        ) { showExpanded ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(
                        WindowInsets.safeChrome.only(
                            if (bottomBarPresent) {
                                WindowInsetsSides.Top + WindowInsetsSides.Start
                            } else {
                                WindowInsetsSides.Top + WindowInsetsSides.Start + WindowInsetsSides.Bottom
                            }
                        )
                    )
                    .padding(
                        horizontal = when {
                            isOverlayDrawer -> 14.dp
                            showExpanded -> 12.dp
                            else -> 8.dp
                        },
                        vertical = if (isOverlayDrawer) 12.dp else 10.dp
                    ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (showExpanded) {
                    ExpandedSpacesSidebarContent(
                        state = state,
                        isOverlayDrawer = isOverlayDrawer,
                        reorderMode = reorderMode,
                        reorderingFolderId = reorderingFolderId,
                        onExitReorderMode = {
                            reorderMode = SidebarReorderMode.NONE
                            reorderingFolderId = null
                        },
                        onToggleExpanded = onToggleExpanded,
                        onCloseDrawer = onCloseDrawer,
                        onSelectSpace = onSelectSpace,
                        onTogglePrivate = onTogglePrivate,
                        onSelectTab = onSelectTab,
                        onCloseTab = onCloseTab,
                        onCreateTab = onCreateTab,
                        onCreatePrivateTab = onCreatePrivateTab,
                        onRequestCreateSpace = { dialogState.showCreateSpaceDialog = true },
                        onRequestCreateFolder = {
                            dialogState.createFolderInitialTabId = null
                            dialogState.showCreateFolderDialog = true
                        },
                        onRequestCloseAll = { dialogState.showCloseAllSheet = true },
                        onLongPressSpace = { dialogState.actionSpace = it },
                        onLongPressEssential = { dialogState.actionEssential = it },
                        onLongPressFolder = { dialogState.actionFolder = it },
                        onLongPressTab = { dialogState.actionTab = it },
                        onLongPressZenPinned = { dialogState.actionZenPinned = it },
                        itemCallbacks = itemCallbacks
                    )
                } else {
                    CollapsedSpacesSidebarRail(
                        state = state,
                        onToggleExpanded = onToggleExpanded,
                        onSelectSpace = onSelectSpace,
                        onTogglePrivate = onTogglePrivate,
                        onSelectTab = onSelectTab,
                        onCreateTab = onCreateTab,
                        onCreatePrivateTab = onCreatePrivateTab,
                        onLongPressSpace = { dialogState.actionSpace = it },
                        onLongPressEssential = { dialogState.actionEssential = it },
                        onOpenLocalFolderQuickPick = { folderId -> dialogState.railQuickPickLocalFolderId = folderId },
                        onOpenZenFolderQuickPick = { spaceId, folderName ->
                            dialogState.railQuickPickZenFolder = spaceId to folderName
                        },
                        onLongPressFolder = { dialogState.actionFolder = it },
                        onLongPressTab = { dialogState.actionTab = it },
                        onLongPressZenPinned = { dialogState.actionZenPinned = it },
                        itemCallbacks = itemCallbacks
                    )
                }
            }
        }
    }

    SpacesSidebarDialogsHost(
        state = state,
        dialogState = dialogState,
        isEffectiveExpanded = isEffectiveExpanded,
        onCreateSpace = onCreateSpace,
        onDeleteSpace = onDeleteSpace,
        onCloseTab = onCloseTab,
        onEnterReorderMode = { mode, folderId ->
            reorderMode = mode
            reorderingFolderId = folderId
        },
        itemCallbacks = itemCallbacks
    )
}
