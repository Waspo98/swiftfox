package app.overbay.swiftfox.ui.tabs

import app.overbay.swiftfox.data.db.EssentialEntity
import app.overbay.swiftfox.data.db.SiteOverrideEntity
import app.overbay.swiftfox.data.db.SpaceEntity
import app.overbay.swiftfox.data.db.TabEntity
import app.overbay.swiftfox.data.db.ZenPinnedItemEntity
import app.overbay.swiftfox.data.prefs.BrowserSettings
import app.overbay.swiftfox.data.prefs.ExternalAppLinkPolicy
import app.overbay.swiftfox.data.prefs.TabAutoClearDuration
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.ui.browser.BrowserOverlay
import app.overbay.swiftfox.ui.browser.BrowserTabUi
import app.overbay.swiftfox.ui.browser.BrowserUiState
import app.overbay.swiftfox.ui.browser.MainFrameLoadError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceTabResolverTest {

    private val personalSpace = SpaceEntity(id = "space_personal", name = "Personal", zenContainerGuid = "default")
    private val workSpace = SpaceEntity(
        id = "space_work",
        name = "Work",
        zenContainerGuid = "container-work"
    )
    private val spaces = listOf(personalSpace, workSpace)

    @Test
    fun resolveEssentialSpaceId_usesGlobalSentinelWhenSharedAcrossSpaces() {
        val ess = EssentialEntity(
            id = "ess_gmail",
            title = "Gmail",
            url = "https://mail.google.com",
            domain = "mail.google.com"
        )
        val resolved = WorkspaceTabResolver.resolveEssentialSpaceId(
            essential = ess,
            spaces = spaces,
            activeSpaceId = "space_work",
            settings = BrowserSettings(syncZenSeparateEssentials = false),
            allEssentials = listOf(ess)
        )
        assertEquals(WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID, resolved)
    }

    @Test
    fun resolveEssentialSpaceId_matchesContainerSpaceWhenSeparated() {
        val workEss = EssentialEntity(
            id = "zen_ess_jira",
            title = "Jira",
            url = "https://jira.example.com",
            domain = "jira.example.com",
            syncGuid = "jira",
            zenContainerGuid = "container-work"
        )
        val resolved = WorkspaceTabResolver.resolveEssentialSpaceId(
            essential = workEss,
            spaces = spaces,
            activeSpaceId = "space_personal",
            settings = BrowserSettings(syncZenSeparateEssentials = null),
            allEssentials = listOf(workEss)
        )
        assertEquals("space_work", resolved)
    }

    @Test
    fun boundEssentialAndZenPinnedTabsStayOutOfRegularTabsList() {
        val ess = EssentialEntity(id = "ess_gh", title = "GitHub", url = "https://github.com", domain = "github.com")
        val zenPin = ZenPinnedItemEntity(
            id = "ws_docs",
            spaceId = "space_personal",
            zenWorkspaceUuid = "ws",
            title = "Docs",
            url = "https://developer.android.com"
        )
        val essTab = BrowserTabUi(
            id = "tab_ess",
            spaceId = WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID,
            title = "GitHub",
            url = "https://github.com",
            essentialId = ess.id
        )
        val zenTab = BrowserTabUi(
            id = "tab_zen",
            spaceId = "space_personal",
            title = "Docs",
            url = "https://developer.android.com",
            zenPinnedId = zenPin.id
        )
        val unloadedLocalPin = BrowserTabUi(
            id = "tab_pin_unloaded",
            spaceId = "space_personal",
            title = "News",
            url = "https://news.ycombinator.com",
            isPinned = true,
            isUnloaded = true,
            pinnedUrl = "https://news.ycombinator.com"
        )
        val regularTab = BrowserTabUi(
            id = "tab_reg",
            spaceId = "space_personal",
            title = "Start Page",
            url = OmniboxEngine.NEW_TAB_URL
        )
        val state = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            essentials = listOf(ess),
            zenPinnedItems = listOf(zenPin),
            tabs = listOf(essTab, zenTab, unloadedLocalPin, regularTab),
            activeTabId = essTab.id
        )

        assertEquals(essTab, state.activeTab)
        assertEquals(essTab, state.tabForEssential(ess.id))
        assertEquals(zenTab, state.tabForZenPinned(zenPin.id))
        assertEquals(listOf(regularTab), state.visibleRegularTabs)
        assertEquals(listOf(unloadedLocalPin), state.visiblePinnedTabs)
        assertEquals(listOf(unloadedLocalPin, regularTab), state.visibleTabs)
        // Unloaded local pin is excluded from loadedNavigableTabs, while loaded Essential & Zen Pin are included
        assertEquals(listOf(essTab, zenTab, regularTab), state.loadedNavigableTabs)
    }

    @Test
    fun resolveFallbackTabId_prefersMostRecentLoadedTabInActiveSpace() {
        val olderReg = BrowserTabUi(
            id = "tab_old",
            spaceId = "space_personal",
            title = "Older",
            url = "https://example.com/1",
            lastAccessedAt = 100L
        )
        val newerReg = BrowserTabUi(
            id = "tab_new",
            spaceId = "space_personal",
            title = "Newer",
            url = "https://example.com/2",
            lastAccessedAt = 500L
        )
        val unloadedPin = BrowserTabUi(
            id = "tab_unloaded_pin",
            spaceId = "space_personal",
            title = "Sleeping Pin",
            url = "https://example.com/pin",
            isPinned = true,
            isUnloaded = true,
            lastAccessedAt = 999L
        )
        val otherSpaceTab = BrowserTabUi(
            id = "tab_work",
            spaceId = "space_work",
            title = "Work",
            url = "https://work.example.com",
            lastAccessedAt = 1200L
        )
        val globalEss = BrowserTabUi(
            id = "tab_ess_other",
            spaceId = WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID,
            title = "Other Essential",
            url = "https://mail.google.com",
            essentialId = "ess_mail",
            lastAccessedAt = 1500L
        )

        val fallback = WorkspaceTabResolver.resolveFallbackTabId(
            remainingTabs = listOf(olderReg, newerReg, unloadedPin, otherSpaceTab, globalEss),
            activeSpaceId = "space_personal",
            isPrivateView = false
        )
        assertEquals("tab_new", fallback)
    }

    @Test
    fun resolveFallbackTabId_returnsNullWhenOnlyUnloadedPinsRemainInSpace() {
        val unloadedPin = BrowserTabUi(
            id = "tab_unloaded_pin",
            spaceId = "space_personal",
            title = "Sleeping Pin",
            url = "https://example.com/pin",
            isPinned = true,
            isUnloaded = true
        )
        val fallback = WorkspaceTabResolver.resolveFallbackTabId(
            remainingTabs = listOf(unloadedPin),
            activeSpaceId = "space_personal",
            isPrivateView = false
        )
        assertNull(fallback)
    }

    @Test
    fun closeAllScoping_detectsLoadedEssentialsAndPinsWithoutCountingBlankStartPage() {
        val ess = EssentialEntity(id = "ess_yt", title = "YouTube", url = "https://youtube.com", domain = "youtube.com")
        val loadedEssTab = BrowserTabUi(
            id = "tab_ess_yt",
            spaceId = WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID,
            title = "YouTube",
            url = "https://youtube.com",
            essentialId = ess.id
        )
        val unloadedPin = BrowserTabUi(
            id = "tab_pin_sleep",
            spaceId = "space_personal",
            title = "Docs",
            url = "https://docs.example.com",
            isPinned = true,
            isUnloaded = true
        )
        val blankStartPage = BrowserTabUi(
            id = "tab_start",
            spaceId = "space_personal",
            title = "New Tab",
            url = OmniboxEngine.NEW_TAB_URL
        )

        val stateWithLoadedEss = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            essentials = listOf(ess),
            tabs = listOf(loadedEssTab, unloadedPin, blankStartPage),
            activeTabId = loadedEssTab.id
        )
        assertEquals(listOf(loadedEssTab), WorkspaceTabResolver.collectLoadedEssentialsAndPinsInScope(stateWithLoadedEss))
        assertFalse(WorkspaceTabResolver.hasClosableRegularTabs(stateWithLoadedEss))
        assertTrue(WorkspaceTabResolver.hasAnythingToCloseAll(stateWithLoadedEss))

        val cleanState = stateWithLoadedEss.copy(tabs = listOf(unloadedPin, blankStartPage), activeTabId = blankStartPage.id)
        assertTrue(WorkspaceTabResolver.collectLoadedEssentialsAndPinsInScope(cleanState).isEmpty())
        assertFalse(WorkspaceTabResolver.hasClosableRegularTabs(cleanState))
        assertFalse(WorkspaceTabResolver.hasAnythingToCloseAll(cleanState))
    }

    @Test
    fun resolveChildTabSpaceId_fallsBackToActiveSpaceForGlobalEssentialParent() {
        assertEquals(
            "space_work",
            WorkspaceTabResolver.resolveChildTabSpaceId(
                parentSpaceId = WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID,
                activeSpaceId = "space_work"
            )
        )
        assertEquals(
            "space_work",
            WorkspaceTabResolver.resolveChildTabSpaceId(
                parentSpaceId = null,
                activeSpaceId = "space_work"
            )
        )
        assertEquals(
            "space_personal",
            WorkspaceTabResolver.resolveChildTabSpaceId(
                parentSpaceId = "space_personal",
                activeSpaceId = "space_work"
            )
        )
    }

    @Test
    fun toUnloadedPinnedTab_resetsUrlAndTransientSessionFlags() {
        val loadedPin = BrowserTabUi(
            id = "tab_pin",
            spaceId = "space_personal",
            title = "Subpage Title",
            url = "https://docs.example.com/guide/step-2",
            isPinned = true,
            isUnloaded = false,
            pinnedUrl = "https://docs.example.com",
            customTitle = "Docs",
            isLoading = true,
            progress = 75,
            canGoBack = true,
            canGoForward = true,
            isPlayingMedia = true,
            isPlayingVideo = true,
            isReaderAvailable = true,
            darkReaderSkippedNative = true,
            loadError = MainFrameLoadError(
                url = "https://docs.example.com/guide/step-2",
                host = "docs.example.com",
                description = "net::ERR_CONNECTION_REFUSED"
            )
        )

        val unloaded = WorkspaceTabResolver.toUnloadedPinnedTab(loadedPin)
        assertTrue(unloaded.isUnloaded)
        assertEquals("https://docs.example.com", unloaded.url)
        assertEquals("https://docs.example.com", unloaded.pinnedUrl)
        assertEquals("Docs", unloaded.title)
        assertEquals(loadedPin.sessionRevision + 1, unloaded.sessionRevision)
        assertFalse(unloaded.isLoading)
        assertEquals(0, unloaded.progress)
        assertFalse(unloaded.canGoBack)
        assertFalse(unloaded.canGoForward)
        assertFalse(unloaded.isPlayingMedia)
        assertFalse(unloaded.isPlayingVideo)
        assertFalse(unloaded.isReaderAvailable)
        assertFalse(unloaded.darkReaderSkippedNative)
        assertNull(unloaded.loadError)
    }

    @Test
    fun findReusableBlankTab_reusesMatchingScopeBlankAndRespectsSpaceAndPrivacy() {
        val personalPage = BrowserTabUi(
            id = "tab_web",
            spaceId = "space_personal",
            title = "Bleacher Nation",
            url = "https://www.bleachernation.com/",
            lastAccessedAt = 100L
        )
        val personalBlank = BrowserTabUi(
            id = "tab_blank_personal",
            spaceId = "space_personal",
            title = "New Tab",
            url = OmniboxEngine.NEW_TAB_URL,
            lastAccessedAt = 200L
        )
        val privateBlank = BrowserTabUi(
            id = "tab_blank_private",
            spaceId = "space_personal",
            title = "New Tab",
            url = OmniboxEngine.NEW_TAB_URL,
            isPrivate = true,
            lastAccessedAt = 300L
        )
        val popupBlank = BrowserTabUi(
            id = "tab_popup",
            spaceId = "space_work",
            title = "New Tab",
            url = OmniboxEngine.NEW_TAB_URL,
            isPopupWindow = true,
            lastAccessedAt = 400L
        )
        val tabs = listOf(personalPage, personalBlank, privateBlank, popupBlank)

        // When on a webpage in Personal, jumps to existing Personal blank tab
        assertEquals(
            personalBlank,
            WorkspaceTabResolver.findReusableBlankTab(
                tabs = tabs,
                activeTabId = personalPage.id,
                spaceId = "space_personal",
                isPrivate = false
            )
        )
        // When already on Personal blank tab, stays on it
        assertEquals(
            personalBlank,
            WorkspaceTabResolver.findReusableBlankTab(
                tabs = tabs,
                activeTabId = personalBlank.id,
                spaceId = "space_personal",
                isPrivate = false
            )
        )
        // Work space has only a popup blank (not a Start Page), so returns null
        assertNull(
            WorkspaceTabResolver.findReusableBlankTab(
                tabs = tabs,
                activeTabId = personalPage.id,
                spaceId = "space_work",
                isPrivate = false
            )
        )
        // Private request reuses private blank tab, not personal blank tab
        assertEquals(
            privateBlank,
            WorkspaceTabResolver.findReusableBlankTab(
                tabs = tabs,
                activeTabId = personalPage.id,
                spaceId = "space_work",
                isPrivate = true
            )
        )
    }

    @Test
    fun resolveFallbackTabId_returnsToPopupParentTabIncludingEssentials() {
        val essentialParent = BrowserTabUi(
            id = "tab_ess_gmail",
            spaceId = WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID,
            title = "Gmail",
            url = "https://mail.google.com/",
            essentialId = "ess_gmail",
            lastAccessedAt = 100L
        )
        val workTab = BrowserTabUi(
            id = "tab_work",
            spaceId = "space_work",
            title = "Docs",
            url = "https://docs.example.com/",
            lastAccessedAt = 500L
        )

        assertEquals(
            "tab_ess_gmail",
            WorkspaceTabResolver.resolveFallbackTabId(
                remainingTabs = listOf(essentialParent, workTab),
                activeSpaceId = "space_work",
                isPrivateView = false,
                preferredTabId = "tab_ess_gmail"
            )
        )
        // Without a preferred parent tab, regular Space fallback still picks workTab over Essential
        assertEquals(
            "tab_work",
            WorkspaceTabResolver.resolveFallbackTabId(
                remainingTabs = listOf(essentialParent, workTab),
                activeSpaceId = "space_work",
                isPrivateView = false
            )
        )
    }

    @Test
    fun tabSwitcherTabsAndCountsIncludeLoadedEssentialsWithoutDoubleCounting() {
        val loadedEss = EssentialEntity(
            id = "ess_verge",
            title = "The Verge",
            url = "https://www.theverge.com",
            domain = "theverge.com"
        )
        val unloadedEss = EssentialEntity(
            id = "ess_bn",
            title = "Bleacher Nation",
            url = "https://www.bleachernation.com",
            domain = "bleachernation.com"
        )
        val workOnlyEss = EssentialEntity(
            id = "ess_jira",
            title = "Jira",
            url = "https://jira.example.com",
            domain = "jira.example.com",
            syncGuid = "jira",
            zenContainerGuid = "container-work"
        )
        val loadedEssTab = BrowserTabUi(
            id = "tab_ess_verge",
            spaceId = WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID,
            title = "The Verge",
            url = "https://www.theverge.com",
            essentialId = loadedEss.id
        )
        val workEssTab = BrowserTabUi(
            id = "tab_ess_jira",
            spaceId = "space_work",
            title = "Jira",
            url = "https://jira.example.com",
            essentialId = workOnlyEss.id
        )
        val personalTab = BrowserTabUi(
            id = "tab_personal_1",
            spaceId = "space_personal",
            title = "New Tab",
            url = OmniboxEngine.NEW_TAB_URL
        )
        val privateTab = BrowserTabUi(
            id = "tab_priv_1",
            spaceId = "space_personal",
            title = "Private",
            url = "https://example.org",
            isPrivate = true
        )

        val sharedState = BrowserUiState(
            settings = BrowserSettings(syncZenSeparateEssentials = false),
            spaces = spaces,
            activeSpaceId = "space_personal",
            essentials = listOf(loadedEss, unloadedEss),
            tabs = listOf(loadedEssTab, personalTab, privateTab),
            activeTabId = personalTab.id
        )

        // Open Essentials appear in tabSwitcherTabs alongside regular tabs; unloaded Essentials do not.
        assertEquals(listOf(loadedEssTab, personalTab), sharedState.tabSwitcherTabs)
        assertEquals(2, sharedState.tabSwitcherCountForSpace("space_personal"))
        assertEquals(1, sharedState.tabSwitcherCountForSpace("space_work"))

        // Private view remains strictly isolated from normal Essentials and tabs.
        val privateState = sharedState.copy(isPrivateView = true, activeTabId = privateTab.id)
        assertEquals(listOf(privateTab), privateState.tabSwitcherTabs)

        // Container-separated Essential stored under space_work is counted once (no double-count).
        val separatedState = BrowserUiState(
            settings = BrowserSettings(syncZenSeparateEssentials = true),
            spaces = spaces,
            activeSpaceId = "space_work",
            essentials = listOf(loadedEss, workOnlyEss),
            tabs = listOf(loadedEssTab, workEssTab, personalTab),
            activeTabId = workEssTab.id
        )
        assertEquals(listOf(loadedEssTab, workEssTab), separatedState.tabSwitcherTabs)
        assertEquals(2, separatedState.tabSwitcherCountForSpace("space_work"))
        assertEquals(2, separatedState.tabSwitcherCountForSpace("space_personal"))
    }

    @Test
    fun resolveTabCardSwipeDismissDirection_handlesDistanceVelocityReversalAndFloor() {
        val width = 400f
        val minFling = 800f

        // Slow drag past 32% distance dismisses in drag direction
        assertEquals(1, resolveTabCardSwipeDismissDirection(offsetX = 132f, velocityX = 100f, cardWidthPx = width, minFlingVelocityPxPerSec = minFling))
        assertEquals(-1, resolveTabCardSwipeDismissDirection(offsetX = -132f, velocityX = -100f, cardWidthPx = width, minFlingVelocityPxPerSec = minFling))

        // Slow drag below 32% snaps back
        assertEquals(0, resolveTabCardSwipeDismissDirection(offsetX = 110f, velocityX = 200f, cardWidthPx = width, minFlingVelocityPxPerSec = minFling))
        assertEquals(0, resolveTabCardSwipeDismissDirection(offsetX = -110f, velocityX = -200f, cardWidthPx = width, minFlingVelocityPxPerSec = minFling))

        // Fast fling past 10% floor dismisses cleanly
        assertEquals(1, resolveTabCardSwipeDismissDirection(offsetX = 48f, velocityX = 1000f, cardWidthPx = width, minFlingVelocityPxPerSec = minFling))
        assertEquals(-1, resolveTabCardSwipeDismissDirection(offsetX = -48f, velocityX = -1000f, cardWidthPx = width, minFlingVelocityPxPerSec = minFling))

        // Tiny jitter (< 10% floor) with high velocity does not accidentally dismiss
        assertEquals(0, resolveTabCardSwipeDismissDirection(offsetX = 24f, velocityX = 1800f, cardWidthPx = width, minFlingVelocityPxPerSec = minFling))

        // Dragged right past threshold but flicked sharply back left cancels cleanly
        assertEquals(0, resolveTabCardSwipeDismissDirection(offsetX = 160f, velocityX = -1000f, cardWidthPx = width, minFlingVelocityPxPerSec = minFling))
        assertEquals(0, resolveTabCardSwipeDismissDirection(offsetX = -160f, velocityX = 1000f, cardWidthPx = width, minFlingVelocityPxPerSec = minFling))

        // Unmeasured card width never dismisses
        assertEquals(0, resolveTabCardSwipeDismissDirection(offsetX = 200f, velocityX = 2000f, cardWidthPx = 0f, minFlingVelocityPxPerSec = minFling))

        // Exit animation duration carries release velocity and stays snappy (50..105ms)
        assertEquals(50, computeTabCardSwipeExitDurationMs(remainingDistancePx = 220f, velocityX = 6000f, minExitSpeedPxPerSec = 4000f))
        assertEquals(105, computeTabCardSwipeExitDurationMs(remainingDistancePx = 800f, velocityX = 200f, minExitSpeedPxPerSec = 4000f))
        assertTrue(computeTabCardSwipeExitDurationMs(remainingDistancePx = 300f, velocityX = 4000f, minExitSpeedPxPerSec = 4000f) in 50..105)
    }

    @Test
    fun tabSwitcherExcludesUnloadedPinnedTabsAndIncludesOpenPinnedAndZenTabs() {
        val loadedPin = BrowserTabUi(
            id = "tab_pin_open",
            spaceId = "space_personal",
            title = "Open Pin",
            url = "https://example.com/open-pin",
            isPinned = true,
            isUnloaded = false
        )
        val unloadedPin = BrowserTabUi(
            id = "tab_pin_closed",
            spaceId = "space_personal",
            title = "Closed Pin",
            url = "https://example.com/closed-pin",
            isPinned = true,
            isUnloaded = true
        )
        val openZenItem = ZenPinnedItemEntity(
            id = "zen_open",
            spaceId = "space_personal",
            zenWorkspaceUuid = "ws_1",
            title = "Zen Open",
            url = "https://kotlinlang.org"
        )
        val closedZenItem = ZenPinnedItemEntity(
            id = "zen_closed",
            spaceId = "space_personal",
            zenWorkspaceUuid = "ws_1",
            title = "Zen Closed",
            url = "https://developer.android.com"
        )
        val openZenTab = BrowserTabUi(
            id = "tab_zen_open",
            spaceId = "space_personal",
            title = "Zen Open",
            url = "https://kotlinlang.org",
            zenPinnedId = openZenItem.id
        )
        val regularTab = BrowserTabUi(
            id = "tab_reg_1",
            spaceId = "space_personal",
            title = "Regular",
            url = "https://example.org"
        )
        val state = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            zenPinnedItems = listOf(openZenItem, closedZenItem),
            tabs = listOf(loadedPin, unloadedPin, openZenTab, regularTab),
            activeTabId = regularTab.id
        )

        // Tab switcher shows ONLY actively open tabs — unloaded local pin and closed Zen pin are omitted
        assertEquals(listOf(loadedPin, openZenTab, regularTab), state.tabSwitcherTabs)
        assertEquals(3, state.tabSwitcherCountForSpace("space_personal"))
        // Visible pinned tabs (used by Start Page & Sidebar) still include both loaded and unloaded pins
        assertEquals(listOf(loadedPin, unloadedPin), state.visiblePinnedTabs)
        assertEquals(listOf(openZenItem, closedZenItem), state.activeSpaceZenPinned)
    }

    @Test
    fun defaultExternalAppLinkPolicyBlocksExternalAppPopupsByDefault() {
        assertEquals(
            ExternalAppLinkPolicy.ALWAYS_IN_SWIFTFOX,
            BrowserSettings().externalAppLinkPolicy
        )
    }

    @Test
    fun defaultTabAutoClearDurationIsOneWeek() {
        assertEquals(
            TabAutoClearDuration.WEEK_1,
            BrowserSettings().tabAutoClearDuration
        )
    }

    @Test
    fun startPageSpaceSwitchPreservesStartPageWhenTargetSpaceIsEmptyAndRebindsOnNavigation() {
        val personalStart = BrowserTabUi(
            id = "tab_start",
            spaceId = "space_personal",
            title = "New Tab",
            url = OmniboxEngine.NEW_TAB_URL
        )
        val workPage = BrowserTabUi(
            id = "tab_work",
            spaceId = "space_work",
            title = "Docs",
            url = "https://docs.example.com"
        )
        val startState = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(personalStart),
            activeTabId = personalStart.id
        )

        assertTrue(WorkspaceTabResolver.shouldKeepStartPageOnSpaceSwitch(startState, "space_work"))
        assertFalse(
            WorkspaceTabResolver.shouldKeepStartPageOnSpaceSwitch(
                startState.copy(activeOverlay = BrowserOverlay.TAB_SWITCHER),
                "space_work"
            )
        )
        assertFalse(
            WorkspaceTabResolver.shouldKeepStartPageOnSpaceSwitch(
                startState.copy(tabs = listOf(personalStart, workPage)),
                "space_work"
            )
        )

        // Navigating from the Start Page after switching workspace to Work moves the tab into Work
        assertEquals(
            "space_work",
            WorkspaceTabResolver.resolveNavigationTabSpaceId(personalStart, "space_work")
        )
        // Existing webpage tabs stay in their own Space
        assertEquals(
            "space_work",
            WorkspaceTabResolver.resolveNavigationTabSpaceId(workPage, "space_personal")
        )
    }

    @Test
    fun reconcileSyncedPinnedTabsPreservesLoadedTabsReloadsChangedHomeUrlsAndAddsNewUnloadedPins() {
        val regularTab = BrowserTabUi(
            id = "tab_regular",
            spaceId = "space_personal",
            title = "Notes",
            url = "https://notes.example",
            isPinned = false
        )
        val openPinnedSameUrl = BrowserTabUi(
            id = "pin_same",
            spaceId = "space_personal",
            title = "Subpage Article",
            url = "https://site.example/article/42",
            isPinned = true,
            isUnloaded = false,
            pinnedUrl = "https://site.example/",
            customTitle = "Old Title",
            sortOrder = 0
        )
        val openPinnedChangedHome = BrowserTabUi(
            id = "pin_changed",
            spaceId = "space_personal",
            title = "Old Home",
            url = "https://old.example/page",
            isPinned = true,
            isUnloaded = false,
            pinnedUrl = "https://old.example/",
            customTitle = "Old Home",
            sortOrder = 1
        )
        val removedPin = BrowserTabUi(
            id = "pin_removed",
            spaceId = "space_personal",
            title = "Gone",
            url = "https://gone.example",
            isPinned = true,
            pinnedUrl = "https://gone.example",
            sortOrder = 2
        )

        val dbPins = listOf(
            TabEntity(
                id = "pin_same",
                spaceId = "space_personal",
                title = "Renamed Site",
                url = "https://site.example/",
                isPrivate = false,
                isPinned = true,
                sortOrder = 1,
                customIcon = "emoji:\u2B50",
                customTitle = "Renamed Site",
                pinnedUrl = "https://site.example/",
                isUnloaded = true
            ),
            TabEntity(
                id = "pin_changed",
                spaceId = "space_personal",
                title = "New Home",
                url = "https://new.example/",
                isPrivate = false,
                isPinned = true,
                sortOrder = 0,
                customTitle = "New Home",
                pinnedUrl = "https://new.example/",
                isUnloaded = true
            ),
            TabEntity(
                id = "pin_added",
                spaceId = "space_work",
                title = "Work Board",
                url = "https://linear.app",
                isPrivate = false,
                isPinned = true,
                sortOrder = 0,
                customTitle = "Work Board",
                pinnedUrl = "https://linear.app",
                isUnloaded = true
            )
        )

        val result = WorkspaceTabResolver.reconcileSyncedPinnedTabs(
            currentTabs = listOf(openPinnedSameUrl, openPinnedChangedHome, removedPin, regularTab),
            dbPinnedTabs = dbPins,
            siteOverrides = emptyMap<String, SiteOverrideEntity>(),
            postureProfile = BrowserSettings().foldedProfile
        )

        assertEquals(listOf("pin_removed"), result.removedTabIds)
        assertEquals(listOf("pin_changed"), result.updatedHomeUrlTabs.map { it.id })

        val mergedById = result.mergedTabs.associateBy { it.id }
        val sameTab = mergedById.getValue("pin_same")
        assertFalse(sameTab.isUnloaded)
        assertEquals("https://site.example/article/42", sameTab.url)
        assertEquals("Renamed Site", sameTab.customTitle)
        assertEquals("emoji:\u2B50", sameTab.customIcon)

        val changedTab = mergedById.getValue("pin_changed")
        assertTrue(changedTab.isUnloaded)
        assertEquals("https://new.example/", changedTab.url)
        assertEquals("https://new.example/", changedTab.pinnedUrl)

        val addedTab = mergedById.getValue("pin_added")
        assertTrue(addedTab.isUnloaded)
        assertEquals("space_work", addedTab.spaceId)

        assertTrue(mergedById.containsKey("tab_regular"))
        assertFalse(mergedById.containsKey("pin_removed"))
    }

    @Test
    fun resolveBackCloseAction_returnsParentTabWhenLoaded() {
        val parent = BrowserTabUi(
            id = "tab_a",
            spaceId = "space_personal",
            title = "Tab A",
            url = "https://example.com"
        )
        val child = BrowserTabUi(
            id = "tab_b",
            spaceId = "space_personal",
            title = "Tab B",
            url = "https://example.com/article",
            parentTabId = parent.id,
            canGoBack = false
        )
        val state = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(parent, child),
            activeTabId = child.id
        )

        assertEquals(
            WorkspaceTabResolver.BackCloseAction.CloseAndSelectTab(parent),
            WorkspaceTabResolver.resolveBackCloseAction(state)
        )
        assertTrue(state.canActiveTabGoBack)
    }

    @Test
    fun resolveBackCloseAction_returnsLoadedEssentialParentTab() {
        val essentialParent = BrowserTabUi(
            id = "tab_ess_a",
            spaceId = WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID,
            title = "Gmail",
            url = "https://mail.google.com",
            essentialId = "ess_gmail"
        )
        val child = BrowserTabUi(
            id = "tab_b",
            spaceId = "space_personal",
            title = "Message Link",
            url = "https://example.com/doc",
            parentTabId = essentialParent.id,
            canGoBack = false
        )
        val state = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(essentialParent, child),
            activeTabId = child.id
        )

        assertEquals(
            WorkspaceTabResolver.BackCloseAction.CloseAndSelectTab(essentialParent),
            WorkspaceTabResolver.resolveBackCloseAction(state)
        )
        assertTrue(state.canActiveTabGoBack)
    }

    @Test
    fun resolveBackCloseAction_handlesPrivateChildOpenedFromNormalParent() {
        val normalParent = BrowserTabUi(
            id = "tab_a",
            spaceId = "space_personal",
            title = "Tab A",
            url = "https://example.com",
            isPrivate = false
        )
        val privateChild = BrowserTabUi(
            id = "tab_priv_b",
            spaceId = "space_personal",
            title = "Private Link",
            url = "https://example.org",
            isPrivate = true,
            parentTabId = normalParent.id,
            canGoBack = false
        )
        val otherPrivate = BrowserTabUi(
            id = "tab_priv_other",
            spaceId = "space_personal",
            title = "Other Private",
            url = "https://private.example",
            isPrivate = true,
            lastAccessedAt = 500L
        )

        // When normal Tab A is still loaded, return directly to Tab A.
        val withParentState = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            isPrivateView = true,
            tabs = listOf(normalParent, otherPrivate, privateChild),
            activeTabId = privateChild.id
        )
        assertEquals(
            WorkspaceTabResolver.BackCloseAction.CloseAndSelectTab(normalParent),
            WorkspaceTabResolver.resolveBackCloseAction(withParentState)
        )
        assertTrue(withParentState.canActiveTabGoBack)

        // When Tab A was closed/unloaded and another private tab exists, return to the MRU private tab.
        val unloadedParent = normalParent.copy(isUnloaded = true)
        val fallbackPrivateState = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            isPrivateView = true,
            tabs = listOf(unloadedParent, otherPrivate, privateChild),
            activeTabId = privateChild.id
        )
        assertEquals(
            WorkspaceTabResolver.BackCloseAction.CloseAndSelectTab(otherPrivate),
            WorkspaceTabResolver.resolveBackCloseAction(fallbackPrivateState)
        )
        assertTrue(fallbackPrivateState.canActiveTabGoBack)

        // When Tab A is gone and no other private tab exists, close to a Private New Tab page
        // so Back never exits Swiftfox from a non-Start-Page tab.
        val lastPrivateState = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            isPrivateView = true,
            tabs = listOf(privateChild),
            activeTabId = privateChild.id
        )
        assertEquals(
            WorkspaceTabResolver.BackCloseAction.CloseToStartPage,
            WorkspaceTabResolver.resolveBackCloseAction(lastPrivateState)
        )
        assertTrue(lastPrivateState.canActiveTabGoBack)
    }

    @Test
    fun resolveBackCloseAction_fallsBackToMruLoadedTabInSameSpaceWhenParentClosed() {
        val unloadedOther = BrowserTabUi(
            id = "tab_unloaded",
            spaceId = "space_personal",
            title = "Sleeping Pin",
            url = "https://pin.example",
            isPinned = true,
            isUnloaded = true,
            lastAccessedAt = 999L
        )
        val otherSpaceTab = BrowserTabUi(
            id = "tab_work",
            spaceId = "space_work",
            title = "Work Tab",
            url = "https://work.example",
            lastAccessedAt = 900L
        )
        val olderSameSpace = BrowserTabUi(
            id = "tab_older",
            spaceId = "space_personal",
            title = "Older",
            url = "https://older.example",
            lastAccessedAt = 100L
        )
        val mruSameSpace = BrowserTabUi(
            id = "tab_mru",
            spaceId = "space_personal",
            title = "MRU",
            url = "https://mru.example",
            lastAccessedAt = 400L
        )
        val child = BrowserTabUi(
            id = "tab_b",
            spaceId = "space_personal",
            title = "Child",
            url = "https://child.example",
            parentTabId = "missing_parent",
            canGoBack = false,
            lastAccessedAt = 500L
        )
        val state = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(unloadedOther, otherSpaceTab, olderSameSpace, mruSameSpace, child),
            activeTabId = child.id
        )

        assertEquals(
            WorkspaceTabResolver.BackCloseAction.CloseAndSelectTab(mruSameSpace),
            WorkspaceTabResolver.resolveBackCloseAction(state)
        )
        assertTrue(state.canActiveTabGoBack)
    }

    @Test
    fun resolveBackCloseAction_closesLastChildTabInSpaceToStartPage() {
        val otherSpaceTab = BrowserTabUi(
            id = "tab_work",
            spaceId = "space_work",
            title = "Work Tab",
            url = "https://work.example"
        )
        val child = BrowserTabUi(
            id = "tab_b",
            spaceId = "space_personal",
            title = "Child",
            url = "https://child.example",
            parentTabId = "closed_parent",
            canGoBack = false
        )
        val state = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(otherSpaceTab, child),
            activeTabId = child.id
        )

        assertEquals(
            WorkspaceTabResolver.BackCloseAction.CloseToStartPage,
            WorkspaceTabResolver.resolveBackCloseAction(state)
        )
        assertTrue(state.canActiveTabGoBack)
    }

    @Test
    fun resolveBackCloseAction_closesRegularTabAndSwitchesPinnedOrBoundToStartPage() {
        val other = BrowserTabUi(
            id = "tab_a",
            spaceId = "space_personal",
            title = "Tab A",
            url = "https://a.example"
        )
        val standalone = BrowserTabUi(
            id = "tab_standalone",
            spaceId = "space_personal",
            title = "Standalone",
            url = "https://b.example",
            parentTabId = null,
            canGoBack = false
        )
        val pinnedChild = standalone.copy(
            id = "tab_pinned",
            parentTabId = other.id,
            isPinned = true
        )
        val boundChild = standalone.copy(
            id = "tab_bound",
            parentTabId = other.id,
            zenPinnedId = "zen_1"
        )
        val essentialTab = standalone.copy(
            id = "tab_essential",
            spaceId = WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID,
            essentialId = "ess_mail"
        )

        val standaloneState = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(other, standalone),
            activeTabId = standalone.id
        )
        assertEquals(
            WorkspaceTabResolver.BackCloseAction.CloseToStartPage,
            WorkspaceTabResolver.resolveBackCloseAction(standaloneState)
        )
        assertTrue(standaloneState.canActiveTabGoBack)

        val pinnedState = standaloneState.copy(
            tabs = listOf(other, pinnedChild),
            activeTabId = pinnedChild.id
        )
        assertEquals(
            WorkspaceTabResolver.BackCloseAction.SwitchToStartPage,
            WorkspaceTabResolver.resolveBackCloseAction(pinnedState)
        )
        assertTrue(pinnedState.canActiveTabGoBack)

        val boundState = standaloneState.copy(
            tabs = listOf(other, boundChild),
            activeTabId = boundChild.id
        )
        assertEquals(
            WorkspaceTabResolver.BackCloseAction.SwitchToStartPage,
            WorkspaceTabResolver.resolveBackCloseAction(boundState)
        )
        assertTrue(boundState.canActiveTabGoBack)

        val essentialState = standaloneState.copy(
            tabs = listOf(other, essentialTab),
            activeTabId = essentialTab.id
        )
        assertEquals(
            WorkspaceTabResolver.BackCloseAction.SwitchToStartPage,
            WorkspaceTabResolver.resolveBackCloseAction(essentialState)
        )
        assertTrue(essentialState.canActiveTabGoBack)
    }

    @Test
    fun resolveFallbackTabId_respectsAllowCrossModePreferredFlag() {
        val normalParent = BrowserTabUi(
            id = "tab_a",
            spaceId = "space_personal",
            title = "Tab A",
            url = "https://a.example",
            isPrivate = false
        )
        val otherPrivate = BrowserTabUi(
            id = "tab_priv",
            spaceId = "space_personal",
            title = "Private",
            url = "https://priv.example",
            isPrivate = true,
            lastAccessedAt = 200L
        )

        assertEquals(
            otherPrivate.id,
            WorkspaceTabResolver.resolveFallbackTabId(
                remainingTabs = listOf(normalParent, otherPrivate),
                activeSpaceId = "space_personal",
                isPrivateView = true,
                preferredTabId = normalParent.id
            )
        )
        assertEquals(
            normalParent.id,
            WorkspaceTabResolver.resolveFallbackTabId(
                remainingTabs = listOf(normalParent, otherPrivate),
                activeSpaceId = "space_personal",
                isPrivateView = true,
                preferredTabId = normalParent.id,
                allowCrossModePreferred = true
            )
        )
    }

    @Test
    fun resolveBackCloseAction_ignoresNormalParentMovedToAnotherSpace() {
        val parentMovedToWork = BrowserTabUi(
            id = "tab_parent_work",
            spaceId = "space_work",
            title = "Moved Parent",
            url = "https://work.example",
            lastAccessedAt = 900L
        )
        val otherPersonal = BrowserTabUi(
            id = "tab_other_personal",
            spaceId = "space_personal",
            title = "Personal Tab",
            url = "https://personal.example",
            lastAccessedAt = 200L
        )
        val childInPersonal = BrowserTabUi(
            id = "tab_child_personal",
            spaceId = "space_personal",
            title = "Child",
            url = "https://child.example",
            parentTabId = parentMovedToWork.id,
            canGoBack = false,
            lastAccessedAt = 500L
        )

        val stateWithPersonalSibling = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(parentMovedToWork, otherPersonal, childInPersonal),
            activeTabId = childInPersonal.id
        )
        assertEquals(
            WorkspaceTabResolver.BackCloseAction.CloseAndSelectTab(otherPersonal),
            WorkspaceTabResolver.resolveBackCloseAction(stateWithPersonalSibling)
        )
        assertTrue(stateWithPersonalSibling.canActiveTabGoBack)

        val stateWithoutPersonalSibling = stateWithPersonalSibling.copy(
            tabs = listOf(parentMovedToWork, childInPersonal)
        )
        assertEquals(
            WorkspaceTabResolver.BackCloseAction.CloseToStartPage,
            WorkspaceTabResolver.resolveBackCloseAction(stateWithoutPersonalSibling)
        )
        assertTrue(stateWithoutPersonalSibling.canActiveTabGoBack)
    }

    @Test
    fun resolveFallbackTabId_ignoresNormalPreferredTabInDifferentSpace() {
        val parentInWork = BrowserTabUi(
            id = "tab_parent_work",
            spaceId = "space_work",
            title = "Work Parent",
            url = "https://work.example",
            lastAccessedAt = 900L
        )
        val otherPersonal = BrowserTabUi(
            id = "tab_other_personal",
            spaceId = "space_personal",
            title = "Personal",
            url = "https://personal.example",
            lastAccessedAt = 200L
        )
        val globalEssential = BrowserTabUi(
            id = "tab_ess_global",
            spaceId = WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID,
            title = "Gmail",
            url = "https://mail.google.com",
            essentialId = "ess_gmail"
        )

        assertEquals(
            otherPersonal.id,
            WorkspaceTabResolver.resolveFallbackTabId(
                remainingTabs = listOf(parentInWork, otherPersonal),
                activeSpaceId = "space_personal",
                isPrivateView = false,
                preferredTabId = parentInWork.id
            )
        )
        assertEquals(
            globalEssential.id,
            WorkspaceTabResolver.resolveFallbackTabId(
                remainingTabs = listOf(globalEssential, otherPersonal),
                activeSpaceId = "space_personal",
                isPrivateView = false,
                preferredTabId = globalEssential.id
            )
        )
    }

    @Test
    fun resolveBackCloseAction_alwaysClosesExternalTabToStartPageEvenWithSiblingsOrParent() {
        val essentialParent = BrowserTabUi(
            id = "tab_ess_mail",
            spaceId = WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID,
            title = "Mail",
            url = "https://mail.example",
            essentialId = "ess_mail",
            lastAccessedAt = 200L
        )
        val mruTab = BrowserTabUi(
            id = "tab_mru",
            spaceId = "space_personal",
            title = "Previous Tab",
            url = "https://previous.example",
            lastAccessedAt = 400L
        )
        val externalTab = BrowserTabUi(
            id = "tab_external",
            spaceId = "space_personal",
            title = "Shared Link",
            url = "https://shared.example",
            parentTabId = essentialParent.id,
            openedFromExternalApp = true,
            canGoBack = false,
            lastAccessedAt = 900L
        )

        val stateWithSiblings = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(essentialParent, mruTab, externalTab),
            activeTabId = externalTab.id
        )
        assertEquals(
            WorkspaceTabResolver.BackCloseAction.CloseToStartPage,
            WorkspaceTabResolver.resolveBackCloseAction(stateWithSiblings)
        )
        assertTrue(stateWithSiblings.canActiveTabGoBack)

        val loneState = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(externalTab),
            activeTabId = externalTab.id
        )
        assertEquals(
            WorkspaceTabResolver.BackCloseAction.CloseToStartPage,
            WorkspaceTabResolver.resolveBackCloseAction(loneState)
        )
        assertTrue(loneState.canActiveTabGoBack)
    }

    @Test
    fun resolveBackCloseAction_returnsNullOnlyOnStartPage() {
        val normalStartPage = BrowserTabUi(
            id = "tab_start",
            spaceId = "space_personal",
            title = "New Tab",
            url = OmniboxEngine.NEW_TAB_URL,
            openedFromExternalApp = true,
            canGoBack = true // Even if stale, Start Page must never treat WebView as backable
        )
        val privateStartPage = BrowserTabUi(
            id = "tab_private_start",
            spaceId = "space_personal",
            title = "New Tab",
            url = OmniboxEngine.NEW_TAB_URL,
            isPrivate = true
        )
        val normalStartState = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(normalStartPage),
            activeTabId = normalStartPage.id
        )
        assertNull(WorkspaceTabResolver.resolveBackCloseAction(normalStartState))
        assertFalse(normalStartState.canActiveTabGoBack)

        val privateStartState = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            isPrivateView = true,
            tabs = listOf(privateStartPage),
            activeTabId = privateStartPage.id
        )
        assertNull(WorkspaceTabResolver.resolveBackCloseAction(privateStartState))
        assertFalse(privateStartState.canActiveTabGoBack)
    }

    @Test
    fun resolveBackCloseAction_pinnedExternalTabStaysOpenAndSwitchesToStartPage() {
        val pinned = BrowserTabUi(
            id = "tab_pin",
            spaceId = "space_personal",
            title = "Pinned",
            url = "https://pinned.example",
            isPinned = true,
            openedFromExternalApp = true
        )
        val pinnedState = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(pinned),
            activeTabId = pinned.id
        )
        assertEquals(
            WorkspaceTabResolver.BackCloseAction.SwitchToStartPage,
            WorkspaceTabResolver.resolveBackCloseAction(pinnedState)
        )
        assertTrue(pinnedState.canActiveTabGoBack)
    }

    @Test
    fun isImmediateExternalReturnTab_trueOnlyForMatchingRegularExternalTab() {
        val externalTab = BrowserTabUi(
            id = "tab_ext",
            spaceId = "space_personal",
            title = "Gemini Link",
            url = "https://example.com/article",
            openedFromExternalApp = true
        )
        val regularTab = BrowserTabUi(
            id = "tab_regular",
            spaceId = "space_personal",
            title = "Regular",
            url = "https://regular.example",
            openedFromExternalApp = false
        )
        val pinnedExternal = externalTab.copy(id = "tab_pin_ext", isPinned = true)
        val boundExternal = externalTab.copy(id = "tab_bound_ext", essentialId = "ess_1")
        val startPageExternal = externalTab.copy(id = "tab_start_ext", url = OmniboxEngine.NEW_TAB_URL)

        val immediateState = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(regularTab, externalTab),
            activeTabId = externalTab.id,
            immediateExternalReturnTabId = externalTab.id
        )
        assertTrue(WorkspaceTabResolver.isImmediateExternalReturnTab(immediateState))
        assertTrue(immediateState.canImmediateExternalBackExit)

        val nullIdState = immediateState.copy(immediateExternalReturnTabId = null)
        assertFalse(WorkspaceTabResolver.isImmediateExternalReturnTab(nullIdState))
        assertFalse(nullIdState.canImmediateExternalBackExit)

        val mismatchedIdState = immediateState.copy(immediateExternalReturnTabId = regularTab.id)
        assertFalse(WorkspaceTabResolver.isImmediateExternalReturnTab(mismatchedIdState))
        assertFalse(mismatchedIdState.canImmediateExternalBackExit)

        val pinnedState = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(pinnedExternal),
            activeTabId = pinnedExternal.id,
            immediateExternalReturnTabId = pinnedExternal.id
        )
        assertFalse(WorkspaceTabResolver.isImmediateExternalReturnTab(pinnedState))
        assertFalse(pinnedState.canImmediateExternalBackExit)

        val boundState = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(boundExternal),
            activeTabId = boundExternal.id,
            immediateExternalReturnTabId = boundExternal.id
        )
        assertFalse(WorkspaceTabResolver.isImmediateExternalReturnTab(boundState))
        assertFalse(boundState.canImmediateExternalBackExit)

        val startPageState = BrowserUiState(
            spaces = spaces,
            activeSpaceId = "space_personal",
            tabs = listOf(startPageExternal),
            activeTabId = startPageExternal.id,
            immediateExternalReturnTabId = startPageExternal.id
        )
        assertFalse(WorkspaceTabResolver.isImmediateExternalReturnTab(startPageState))
        assertFalse(startPageState.canImmediateExternalBackExit)
    }
}
