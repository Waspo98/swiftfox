package app.overbay.swiftfox.ui.browser

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Message
import android.util.Log
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.overbay.swiftfox.SwiftfoxApp
import app.overbay.swiftfox.data.db.BookmarkEntity
import app.overbay.swiftfox.data.db.DownloadRecordEntity
import app.overbay.swiftfox.data.db.EssentialEntity
import app.overbay.swiftfox.data.db.FilterListEntity
import app.overbay.swiftfox.data.db.HistoryEntity
import app.overbay.swiftfox.data.db.PinnedFolderEntity
import app.overbay.swiftfox.data.db.SiteOverrideEntity
import app.overbay.swiftfox.data.db.SpaceEntity
import app.overbay.swiftfox.data.db.SyncedRemoteTabEntity
import app.overbay.swiftfox.data.db.UserscriptEntity
import app.overbay.swiftfox.data.db.WebAppEntity
import app.overbay.swiftfox.data.db.ZappedRuleEntity
import app.overbay.swiftfox.data.prefs.AccentPreset
import app.overbay.swiftfox.data.prefs.AppIconBackgroundMode
import app.overbay.swiftfox.data.prefs.AppIconColorStyle
import app.overbay.swiftfox.data.prefs.BrowserSettings
import app.overbay.swiftfox.data.prefs.DevicePosture
import app.overbay.swiftfox.data.prefs.ExternalAppLinkPolicy
import app.overbay.swiftfox.data.prefs.NightSurfaceStyle
import app.overbay.swiftfox.data.prefs.ReaderFontFamily
import app.overbay.swiftfox.data.prefs.ReaderSurfaceMode
import app.overbay.swiftfox.data.prefs.SearchEngineId
import app.overbay.swiftfox.data.prefs.SiteMode
import app.overbay.swiftfox.data.prefs.TabAutoClearDuration
import app.overbay.swiftfox.data.prefs.ThemeMode
import app.overbay.swiftfox.data.prefs.ToolbarPlacement
import app.overbay.swiftfox.data.prefs.WebDarkModePreference
import app.overbay.swiftfox.engine.BackgroundMediaService
import app.overbay.swiftfox.engine.BrowserSession
import app.overbay.swiftfox.engine.GlobalPrepaintDarkConfig
import app.overbay.swiftfox.engine.SessionHostCallbacks
import app.overbay.swiftfox.features.userscripts.UserscriptRunAt
import app.overbay.swiftfox.features.foldable.FoldableWindowState
import app.overbay.swiftfox.features.foldable.SiteModeResolver
import app.overbay.swiftfox.features.icons.CustomIconSpec
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.features.omnibox.OmniboxSearchScope
import app.overbay.swiftfox.features.sync.SyncSelection
import app.overbay.swiftfox.features.webapps.PageInstallCandidate
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class BrowserViewModel(application: Application) : AndroidViewModel(application) {

    internal val app = application as SwiftfoxApp
    internal val db = app.database
    internal val prefs = app.preferencesRepository
    internal val pool = app.tabSessionPool

    internal val _uiState = MutableStateFlow(
        BrowserUiState(
            isSystemDark = (application.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        )
    )
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    internal val _bookmarks = MutableStateFlow<List<BookmarkEntity>>(emptyList())
    val bookmarksFlow: StateFlow<List<BookmarkEntity>> = _bookmarks.asStateFlow()

    internal val _history = MutableStateFlow<List<HistoryEntity>>(emptyList())
    val historyFlow: StateFlow<List<HistoryEntity>> = _history.asStateFlow()

    internal val _downloads = MutableStateFlow<List<DownloadRecordEntity>>(emptyList())
    val downloadsFlow: StateFlow<List<DownloadRecordEntity>> = _downloads.asStateFlow()

    internal val _filterLists = MutableStateFlow<List<FilterListEntity>>(emptyList())
    val filterListsFlow: StateFlow<List<FilterListEntity>> = _filterLists.asStateFlow()

    internal val _zappedRules = MutableStateFlow<List<ZappedRuleEntity>>(emptyList())
    val zappedRulesFlow: StateFlow<List<ZappedRuleEntity>> = _zappedRules.asStateFlow()

    internal val _userscripts = MutableStateFlow<List<UserscriptEntity>>(emptyList())
    val userscriptsFlow: StateFlow<List<UserscriptEntity>> = _userscripts.asStateFlow()

    internal val _syncedRemoteTabs = MutableStateFlow<List<SyncedRemoteTabEntity>>(emptyList())
    val syncedRemoteTabsFlow: StateFlow<List<SyncedRemoteTabEntity>> = _syncedRemoteTabs.asStateFlow()

    internal val _webApps = MutableStateFlow<List<WebAppEntity>>(emptyList())
    val webAppsFlow: StateFlow<List<WebAppEntity>> = _webApps.asStateFlow()

    internal val omniboxHolder = OmniboxStateHolder(
        scope = viewModelScope,
        db = db,
        topDomainsRepository = app.topDomainsRepository,
        syncCoordinator = app.mozillaSyncCoordinator,
        browserStateProvider = { _uiState.value },
        bookmarksProvider = { _bookmarks.value },
        historyProvider = { _history.value },
        syncedRemoteTabsProvider = { _syncedRemoteTabs.value },
        onPreconnectOrigin = { origin -> app.preconnectOrigin(origin) }
    )
    val omniboxState: StateFlow<OmniboxUiState> = omniboxHolder.state

    internal val progressByTab = ConcurrentHashMap<String, Int>()
    internal val _activeTabProgress = MutableStateFlow(0)
    val activeTabProgress: StateFlow<Int> = _activeTabProgress.asStateFlow()

    internal val blockedCountByTab = ConcurrentHashMap<String, AtomicInteger>()
    internal val _activeTabBlockedCount = MutableStateFlow(0)
    val activeTabBlockedCount: StateFlow<Int> = _activeTabBlockedCount.asStateFlow()

    internal val _thumbnails = MutableStateFlow(TabThumbnailsSnapshot())
    val thumbnails: StateFlow<TabThumbnailsSnapshot> = _thumbnails.asStateFlow()

    // Activity bridges registered while MainActivity is active
    var onLaunchExternalIntentBridge: ((Intent) -> Boolean)? = null
    var onShowFileChooserBridge: ((ValueCallback<Array<Uri>>, Intent) -> Boolean)? = null
    var onRequestAndroidPermissionsBridge: ((List<String>, (Map<String, Boolean>) -> Unit) -> Unit)? = null
    var onShowFullscreenViewBridge: ((View, WebChromeClient.CustomViewCallback) -> Unit)? = null
    var onHideFullscreenViewBridge: (() -> Unit)? = null
    var onClientCertRequestBridge: ((android.webkit.ClientCertRequest) -> Unit)? = null
    var onSystemDarkThemeProvider: (() -> Boolean)? = null
    var onImportUserscriptFileBridge: (() -> Unit)? = null
    var onImportBookmarksHtmlBridge: (() -> Unit)? = null
    var onExportBookmarksHtmlBridge: (() -> Unit)? = null

    internal var readerExtractJob: Job? = null
    internal var subframeDarkWarmupJob: Job? = null
    internal var thumbnailHydrationJob: Job? = null
    internal var cachedNormalPrepaintConfig: GlobalPrepaintDarkConfig? = null
    internal var cachedNormalPrepaintScript: String = ""
    internal var cachedPrivatePrepaintConfig: GlobalPrepaintDarkConfig? = null
    internal var cachedPrivatePrepaintScript: String = ""
    internal val readerRequestCounter = AtomicLong(0L)
    internal val incomingIntentLock = Any()
    internal var initialTabsLoaded = false
    @Volatile
    internal var lastLoadedSettings: BrowserSettings? = null
    internal val startupTabReconciliationDone = AtomicBoolean(false)
    internal var hasReceivedInitialPosture = false
    internal var hasAskedNotificationPermission = false
    internal data class PendingIncomingIntent(
        val url: String? = null,
        val searchQuery: String? = null,
        val isExternalApp: Boolean
    )

    internal val pendingIncomingIntents = mutableListOf<PendingIncomingIntent>()
    internal val pendingProgrammaticHttpsUpgrades = ConcurrentHashMap<String, Pair<String, String>>()
    internal val lastRecordedHistoryUrlByTab = ConcurrentHashMap<String, String>()
    internal val lastRecordedHistoryTitleByTab = ConcurrentHashMap<String, String>()
    internal var activeMediaTabId: String? = null
    internal val snackbarCounter = AtomicLong(0L)
    internal val blockedCountFlushScheduled = AtomicBoolean(false)
    internal val filterUpdateInFlight = AtomicInteger(0)
    internal val cosmeticExceptionsByTab = ConcurrentHashMap<String, Set<String>>()
    @Volatile
    internal var enabledZappedRulesByHost: Map<String, List<ZappedRuleEntity>> = emptyMap()
    internal val spaCheckJobByTab = ConcurrentHashMap<String, Job>()
    internal val pageStartedInjectJobByTab = ConcurrentHashMap<String, Job>()
    internal val pageFinishedInjectJobByTab = ConcurrentHashMap<String, Job>()
    internal val loadErrorDiagJobByTab = ConcurrentHashMap<String, Job>()
    internal val lastCookieFlushMsByProfile = ConcurrentHashMap<String, Long>()
    internal val privateSessionGeneration = AtomicLong(0L)
    internal val privateUserscriptStorageLock = Any()
    internal val privateUserscriptStorage = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()
    internal val privateDeletedUserscriptKeys = ConcurrentHashMap<String, MutableSet<String>>()
    internal val tabDbMutex = Mutex()
    internal val siteOverrideWrites = SiteOverrideWriteCoordinator<Map<String, SiteOverrideEntity>>()
    internal val syncPrefsMutex = Mutex()
    internal val pendingCreatedSpaces = ConcurrentHashMap<String, SpaceEntity>()
    internal val pendingCreatedEssentials = ConcurrentHashMap<String, EssentialEntity>()
    internal val pendingCreatedPinnedFolders = ConcurrentHashMap<String, PinnedFolderEntity>()
    internal val viewModelJson = Json { ignoreUnknownKeys = true }
    internal val ioExceptionHandler = CoroutineExceptionHandler { _, err ->
        Log.w("BrowserViewModel", "Unhandled background coroutine error: ${err.message}")
    }

    internal fun syncActiveTabProgressAndBlocked(activeId: String? = _uiState.value.activeTabId) {
        _activeTabProgress.value = if (activeId != null) (progressByTab[activeId] ?: 0) else 0
        _activeTabBlockedCount.value = if (activeId != null) (blockedCountByTab[activeId]?.get() ?: 0) else 0
    }

    internal fun effectiveSiteOverride(host: String, isPrivate: Boolean): SiteOverrideEntity? {
        val state = _uiState.value
        val normalized = OmniboxEngine.normalizeHost(host)
        if (normalized.isBlank()) return null
        return if (isPrivate) {
            state.privateSiteOverrides[normalized] ?: state.siteOverrides[normalized]
        } else {
            state.siteOverrides[normalized]
        }
    }

    internal fun mergePrivateUserscriptStorage(
        scriptsWithStorage: List<Pair<UserscriptEntity, Map<String, String>>>
    ): List<Pair<UserscriptEntity, Map<String, String>>> {
        if (scriptsWithStorage.isEmpty()) return scriptsWithStorage
        return synchronized(privateUserscriptStorageLock) {
            if (privateUserscriptStorage.isEmpty() && privateDeletedUserscriptKeys.isEmpty()) {
                return@synchronized scriptsWithStorage
            }
            scriptsWithStorage.map { (script, persisted) ->
                val ephemeral = privateUserscriptStorage[script.id]
                val deleted = privateDeletedUserscriptKeys[script.id]
                if (ephemeral.isNullOrEmpty() && deleted.isNullOrEmpty()) {
                    script to persisted
                } else {
                    val merged = LinkedHashMap<String, String>(persisted)
                    deleted?.forEach { merged.remove(it) }
                    ephemeral?.forEach { (k, v) -> merged[k] = v }
                    script to merged
                }
            }
        }
    }


    internal val sessionCallbacks: SessionHostCallbacks = createSessionCallbacks()

    init {
        pool.rebindAllCallbacks(sessionCallbacks)
        pool.onThumbnailsEvicted = { evictedIds ->
            _thumbnails.update { current ->
                TabThumbnailsSnapshot(current.bitmaps - evictedIds)
            }
        }
        pool.onThumbnailCaptured = { tabId ->
            pool.getThumbnail(tabId)?.let { bmp ->
                _thumbnails.update { current ->
                    if (current.bitmaps[tabId] === bmp) current
                    else current.copy(bitmaps = current.bitmaps + (tabId to bmp))
                }
            }
        }
        observePersistence()
    }


    fun updateSystemDarkTheme(isDark: Boolean) {
        if (_uiState.value.isSystemDark == isDark) return
        _uiState.update { it.copy(isSystemDark = isDark) }
        val settings = _uiState.value.settings
        if (settings.themeMode == ThemeMode.SYSTEM) {
            syncAllWarmSessionsWithSettings(
                reloadActiveOnSiteModeChange = false,
                updateSiteOverrides = false,
                updateWebDark = true,
                updateBgMedia = false
            )
            if (settings.appIconBackgroundMode == AppIconBackgroundMode.FOLLOW_THEME) {
                syncLauncherIconIfLoaded()
            }
        }
    }

    fun onFullscreenVideoExited() {
        if (_uiState.value.isFullscreenVideo) {
            _uiState.update { it.copy(isFullscreenVideo = false) }
        }
    }

    fun onFoldableWindowStateChanged(newState: FoldableWindowState) {
        val previous = _uiState.value.windowState
        val isInitialEmission = !hasReceivedInitialPosture
        hasReceivedInitialPosture = true
        if (!isInitialEmission && previous == newState) return

        val postureChanged = previous.posture != newState.posture
        _uiState.update {
            it.copy(
                windowState = newState,
                isFoldedSidebarOpen = if (postureChanged) false else it.isFoldedSidebarOpen
            )
        }

        if (isInitialEmission) {
            // Apply initial posture profile quietly without reloading or flashing a snackbar
            syncAllWarmSessionsWithSettings(reloadActiveOnSiteModeChange = false)
            return
        }

        if (postureChanged) {
            val newProfile = _uiState.value.settings.profileFor(newState.posture)
            val activeTab = _uiState.value.activeTab
            if (activeTab == null) {
                refreshResolvedSiteModesForAllTabs(newProfile)
                return
            }
            val activeSiteOverrideEntity = effectiveSiteOverride(activeTab.displayHost, activeTab.isPrivate)
            val siteOverride = SiteModeResolver.parseOrNull(activeSiteOverrideEntity?.siteModeOverride)
            val resolved = SiteModeResolver.resolve(
                tabOverride = activeTab.siteModeOverride,
                siteOverride = siteOverride,
                postureProfile = newProfile
            )
            val hasCustomUa = !activeSiteOverrideEntity?.customUserAgent.isNullOrBlank()
            val shouldReload = !hasCustomUa && SiteModeResolver.shouldReloadOnTransition(
                previousMode = activeTab.resolvedSiteMode,
                newMode = resolved,
                currentUrl = activeTab.url
            )
            // Keep resolvedSiteMode accurate across all tabs (including hibernated & warm background tabs)
            refreshResolvedSiteModesForAllTabs(newProfile)
            _uiState.value.tabs.forEach { tab ->
                val session = pool.getExisting(tab.id) ?: return@forEach
                val isActive = tab.id == activeTab.id
                applySettingsToSession(
                    tab = tab,
                    session = session,
                    reloadIfModeChanged = shouldReload && isActive,
                    updateWebDark = false,
                    applyIfWebDarkDirty = false,
                    updateBgMedia = false
                )
            }
            if (shouldReload) {
                showSnackbar("Switched to ${resolved.label} view (${newState.posture.label})")
            }
        }
    }

    fun onPictureInPictureChanged(inPip: Boolean) {
        _uiState.update {
            it.copy(
                isInPictureInPicture = inPip,
                isFoldedSidebarOpen = if (inPip) false else it.isFoldedSidebarOpen
            )
        }
    }

    fun getExistingSession(tabId: String): BrowserSession? = pool.getExisting(tabId)


    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch { prefs.setThemeMode(mode) }
    fun setNightSurfaceStyle(style: NightSurfaceStyle) = viewModelScope.launch { prefs.setNightSurfaceStyle(style) }
    fun setAccentPreset(preset: AccentPreset) = viewModelScope.launch { prefs.setAccentPreset(preset) }
    fun setUseDynamicColor(enabled: Boolean) = viewModelScope.launch { prefs.setUseDynamicColor(enabled) }
    fun setAppIconBackgroundMode(mode: AppIconBackgroundMode) =
        viewModelScope.launch { prefs.setAppIconBackgroundMode(mode) }
    fun setAppIconColorStyle(style: AppIconColorStyle) =
        viewModelScope.launch { prefs.setAppIconColorStyle(style) }
    fun setAppIconMatchAccent(enabled: Boolean) =
        viewModelScope.launch { prefs.setAppIconMatchAccent(enabled) }
    fun setSyncAppIconInApp(enabled: Boolean) =
        viewModelScope.launch { prefs.setSyncAppIconInApp(enabled) }
    fun setWebDarkMode(pref: WebDarkModePreference) = viewModelScope.launch { prefs.setWebDarkMode(pref) }
    fun setDarkReaderAmoled(enabled: Boolean) = viewModelScope.launch { prefs.setDarkReaderAmoled(enabled) }
    fun setDarkReaderBrightness(value: Int) = viewModelScope.launch { prefs.setDarkReaderBrightness(value) }
    fun setDarkReaderContrast(value: Int) = viewModelScope.launch { prefs.setDarkReaderContrast(value) }
    fun setDarkReaderSepia(value: Int) = viewModelScope.launch { prefs.setDarkReaderSepia(value) }
    fun resetDarkReaderAdjustments() = viewModelScope.launch {
        prefs.setDarkReaderBrightness(100)
        prefs.setDarkReaderContrast(100)
        prefs.setDarkReaderSepia(0)
    }
    fun setDarkReaderSkipNativeDark(enabled: Boolean) = viewModelScope.launch { prefs.setDarkReaderSkipNativeDark(enabled) }

    fun setAdblockEnabled(enabled: Boolean) = viewModelScope.launch {
        prefs.setAdblockEnabled(enabled)
        pool.clearAllDocumentStartScripts()
    }

    fun setAdblockCosmeticEnabled(enabled: Boolean) = viewModelScope.launch {
        prefs.setAdblockCosmeticEnabled(enabled)
        pool.clearAllDocumentStartScripts()
    }

    @Volatile
    internal var cachedProactiveDocStartScripts: List<Pair<UserscriptEntity, Map<String, String>>> = emptyList()

    @Volatile
    internal var proactiveDocStartCacheLoaded: Boolean = false

    fun setUserscriptsEnabled(enabled: Boolean) = viewModelScope.launch {
        prefs.setUserscriptsEnabled(enabled)
        pool.clearAllDocumentStartScripts()
        syncProactiveDocumentStartUserscripts(enabledOverride = enabled)
    }

    internal fun applyProactiveDocumentStartUserscriptsToSession(
        session: BrowserSession,
        enabled: Boolean = _uiState.value.settings.userscriptsEnabled
    ) {
        val hasAnyEnabled = _userscripts.value.any { it.enabled } || cachedProactiveDocStartScripts.isNotEmpty()
        if (!enabled || !hasAnyEnabled) {
            session.updateProactiveDocumentStartUserscripts("", emptyList())
            return
        }
        val gmShim = app.userscriptBridge.buildShimInitScript(session.proactiveGmToken, session.proactiveGmKey)
        if (session.isPrivate) {
            session.updateProactiveDocumentStartUserscripts(gmShim, emptyList())
            return
        }
        val snippets = app.userscriptBridge.buildPerScriptSnippets(
            scriptsWithStorage = cachedProactiveDocStartScripts,
            runAt = UserscriptRunAt.DOCUMENT_START,
            bridgeToken = session.proactiveGmToken,
            runtimeKey = session.proactiveGmKey,
            includeUrlGuard = true
        )
        session.updateProactiveDocumentStartUserscripts(gmShim, snippets)
    }

    internal fun syncProactiveDocumentStartUserscripts(enabledOverride: Boolean? = null) {
        viewModelScope.launch {
            val enabled = enabledOverride ?: _uiState.value.settings.userscriptsEnabled
            val scripts = if (enabled) {
                withContext(Dispatchers.IO) {
                    app.userscriptRepository.allDocumentStartScriptsWithStorage()
                }
            } else {
                emptyList()
            }
            val hasAnyEnabled = enabled && (_userscripts.value.any { it.enabled } || scripts.isNotEmpty())
            cachedProactiveDocStartScripts = scripts
            proactiveDocStartCacheLoaded = true
            pool.updateAllProactiveDocumentStartUserscripts(
                enabled = enabled,
                scriptsWithStorage = scripts,
                userscriptBridge = app.userscriptBridge,
                hasAnyEnabledUserscripts = hasAnyEnabled
            )
        }
    }

    fun setReaderFontFamily(family: ReaderFontFamily) = viewModelScope.launch { prefs.setReaderFontFamily(family) }
    fun setReaderFontSizeSp(sizeSp: Int) = viewModelScope.launch { prefs.setReaderFontSizeSp(sizeSp) }
    fun setReaderLineHeight(lineHeight: Float) = viewModelScope.launch { prefs.setReaderLineHeight(lineHeight) }
    fun setReaderSurfaceMode(mode: ReaderSurfaceMode) = viewModelScope.launch { prefs.setReaderSurfaceMode(mode) }

    fun setToolbarPlacement(posture: DevicePosture, placement: ToolbarPlacement) =
        viewModelScope.launch { prefs.setToolbarPlacement(posture, placement) }

    fun setDefaultSiteMode(posture: DevicePosture, mode: SiteMode) = viewModelScope.launch {
        prefs.setDefaultSiteMode(posture, mode)
    }

    fun setUnfoldedSpacesSidebar(visible: Boolean) = viewModelScope.launch {
        prefs.setUnfoldedSpacesSidebar(visible)
    }

    fun setUnfoldedToolbarInSidebar(enabled: Boolean) = viewModelScope.launch {
        prefs.setUnfoldedToolbarInSidebar(enabled)
    }

    fun setSearchEngine(engine: SearchEngineId) = viewModelScope.launch { prefs.setSearchEngine(engine) }
    fun setCustomSearchUrlTemplate(template: String) = viewModelScope.launch { prefs.setCustomSearchUrlTemplate(template) }
    fun setSearchSuggestionsEnabled(enabled: Boolean) = viewModelScope.launch { prefs.setSearchSuggestionsEnabled(enabled) }
    fun setHttpsOnlyMode(enabled: Boolean) = viewModelScope.launch { prefs.setHttpsOnlyMode(enabled) }
    fun setExternalAppLinkPolicy(policy: ExternalAppLinkPolicy) = viewModelScope.launch { prefs.setExternalAppLinkPolicy(policy) }
    fun setPullToRefreshEnabled(enabled: Boolean) = viewModelScope.launch { prefs.setPullToRefreshEnabled(enabled) }
    fun setSwipeUrlBarSwitchTabs(enabled: Boolean) = viewModelScope.launch { prefs.setSwipeUrlBarSwitchTabs(enabled) }
    fun setHideToolbarsOnScroll(enabled: Boolean) = viewModelScope.launch { prefs.setHideToolbarsOnScroll(enabled) }
    fun setConfirmClosePinnedOnSecondTap(enabled: Boolean) = viewModelScope.launch { prefs.setConfirmClosePinnedOnSecondTap(enabled) }
    fun setConfirmExitOnBack(enabled: Boolean) = viewModelScope.launch { prefs.setConfirmExitOnBack(enabled) }
    fun setTabAutoClearDuration(duration: TabAutoClearDuration) = viewModelScope.launch { prefs.setTabAutoClearDuration(duration) }
    fun setBackgroundMediaEnabled(enabled: Boolean) = viewModelScope.launch { prefs.setBackgroundMediaEnabled(enabled) }
    fun setPictureInPictureEnabled(enabled: Boolean) = viewModelScope.launch { prefs.setPictureInPictureEnabled(enabled) }
    fun setBlockThirdPartyCookies(enabled: Boolean) = viewModelScope.launch { prefs.setBlockThirdPartyCookies(enabled) }
    fun setAllowExternalFaviconFallback(enabled: Boolean) = viewModelScope.launch { prefs.setAllowExternalFaviconFallback(enabled) }

    fun onAppForegrounded() {
        if (!startupTabReconciliationDone.get()) return
        runAutoClearStaleTabsIfNeeded()
        // Re-apply active tab site overrides because onAppBackgrounded() restores profile cookies default.
        _uiState.value.activeTabId?.let { activeId ->
            applyResolvedSettingsToTab(
                tabId = activeId,
                reloadIfModeChanged = false,
                updateWebDark = false,
                applyIfWebDarkDirty = false
            )
        }
        app.mozillaSyncCoordinator.syncSwiftfoxAndZenOnForegroundIfDue()
    }

    fun onAppBackgrounded() {
        _uiState.update {
            if (it.isExitConfirmDialogVisible) {
                it.copy(isExitConfirmDialogVisible = false)
            } else {
                it
            }
        }
        val activeId = _uiState.value.activeTabId
        if (activeId != null) {
            touchTabLastAccessed(activeId, persistIfNormal = true)
            pool.getExisting(activeId)?.restoreProfileCookiesDefault()
        }
        pool.snapshotAllNormalSessions()
    }


    fun showSnackbar(message: String) {
        val discardedClosedIcon = _uiState.value.recentlyClosedTab?.customIcon
        val discardedAutoClearedIcons = _uiState.value.recentlyAutoClearedTabs?.allCustomIcons.orEmpty()
        _uiState.update {
            it.copy(
                snackbarMessage = message,
                snackbarId = snackbarCounter.incrementAndGet(),
                recentlyClosedTab = null,
                recentlyResetSiteOverride = null,
                recentlyAutoClearedTabs = null
            )
        }
        cleanupUnusedCustomImage(discardedClosedIcon)
        discardedAutoClearedIcons.forEach(::cleanupUnusedCustomImage)
    }

    fun clearSnackbar() {
        val discardedClosedIcon = _uiState.value.recentlyClosedTab?.customIcon
        val discardedAutoClearedIcons = _uiState.value.recentlyAutoClearedTabs?.allCustomIcons.orEmpty()
        _uiState.update {
            it.copy(
                snackbarMessage = null,
                recentlyClosedTab = null,
                recentlyResetSiteOverride = null,
                recentlyAutoClearedTabs = null
            )
        }
        cleanupUnusedCustomImage(discardedClosedIcon)
        discardedAutoClearedIcons.forEach(::cleanupUnusedCustomImage)
    }


    fun ensureSession(tab: BrowserTabUi, context: Context): BrowserSession = ensureSessionImpl(tab, context)

    fun createTab(
        url: String = OmniboxEngine.NEW_TAB_URL,
        isPrivate: Boolean = _uiState.value.isPrivateView,
        spaceId: String = _uiState.value.activeSpaceId,
        selectImmediately: Boolean = true,
        isPopupWindow: Boolean = false,
        parentTabId: String? = null,
        closeFoldedSidebar: Boolean = true,
        closeTabSwitcher: Boolean = true,
        dismissAllOverlays: Boolean = false,
        isPinned: Boolean = false,
        customIcon: String? = null,
        customTitle: String? = null,
        essentialId: String? = null,
        zenPinnedId: String? = null,
        pinnedUrl: String? = null,
        folderId: String? = null,
        openedFromExternalApp: Boolean = false
    ): BrowserTabUi = createTabImpl(url, isPrivate, spaceId, selectImmediately, isPopupWindow, parentTabId, closeFoldedSidebar, closeTabSwitcher, dismissAllOverlays, isPinned, customIcon, customTitle, essentialId, zenPinnedId, pinnedUrl, folderId, openedFromExternalApp)

    fun selectTab(tabId: String) = selectTabImpl(tabId)

    fun switchAdjacentTab(direction: Int) = switchAdjacentTabImpl(direction)

    fun closeTab(tabId: String) = closeTabImpl(tabId)

    fun deletePinnedTab(tabId: String) = deletePinnedTabImpl(tabId)

    fun undoCloseTab() = undoCloseTabImpl()

    fun runAutoClearStaleTabsIfNeeded(nowMs: Long = System.currentTimeMillis()) = runAutoClearStaleTabsIfNeededImpl(nowMs)

    fun restoreAutoClearedTabs() = restoreAutoClearedTabsImpl()

    fun switchStartPageSpace(spaceId: String) = switchStartPageSpaceImpl(spaceId)

    fun selectSpace(spaceId: String) = selectSpaceImpl(spaceId)

    fun togglePrivateView(enabled: Boolean) = togglePrivateViewImpl(enabled)

    fun createSpace(name: String, iconKey: String) = createSpaceImpl(name, iconKey)

    fun deleteSpace(spaceId: String) = deleteSpaceImpl(spaceId)

    fun renameSpace(spaceId: String, newName: String) = renameSpaceImpl(spaceId, newName)

    fun setSpaceIcon(spaceId: String, iconKey: String) = setSpaceIconImpl(spaceId, iconKey)

    fun reorderSpaces(orderedIds: List<String>) = reorderSpacesImpl(orderedIds)

    fun addEssential(title: String, rawUrl: String, customIcon: String? = null) = addEssentialImpl(title, rawUrl, customIcon)

    fun updateEssential(id: String, title: String, rawUrl: String) = updateEssentialImpl(id, title, rawUrl)

    fun setEssentialCustomIcon(id: String, customIcon: String?) = setEssentialCustomIconImpl(id, customIcon)

    fun reorderEssentials(orderedIds: List<String>) = reorderEssentialsImpl(orderedIds)

    fun removeEssential(id: String) = removeEssentialImpl(id)

    fun activateEssential(essentialId: String) = activateEssentialImpl(essentialId)

    fun closeEssentialTab(essentialId: String) = closeEssentialTabImpl(essentialId)

    fun resetEssentialTab(essentialId: String) = resetEssentialTabImpl(essentialId)

    fun activateZenPinned(zenPinnedId: String) = activateZenPinnedImpl(zenPinnedId)

    fun closeZenPinnedTab(zenPinnedId: String) = closeZenPinnedTabImpl(zenPinnedId)

    fun resetZenPinnedTab(zenPinnedId: String) = resetZenPinnedTabImpl(zenPinnedId)

    fun activatePinnedTab(tabId: String) = activatePinnedTabImpl(tabId)

    fun unloadPinnedTab(tabId: String) = unloadPinnedTabImpl(tabId)

    fun resetPinnedTab(tabId: String) = resetPinnedTabImpl(tabId)

    fun confirmClosePendingPinTab(dontShowAgain: Boolean) = confirmClosePendingPinTabImpl(dontShowAgain)

    fun dismissPendingPinClose() = dismissPendingPinCloseImpl()

    fun closeAllLoadedEssentialsAndPins() = closeAllLoadedEssentialsAndPinsImpl()

    fun closeAllOpenTabsInActiveSpace() = closeAllOpenTabsInActiveSpaceImpl()

    fun closeEverythingInActiveSpace() = closeEverythingInActiveSpaceImpl()

    fun pinCurrentTabToEssentials() = pinCurrentTabToEssentialsImpl()

    fun addTabToEssentials(tabId: String) = addTabToEssentialsImpl(tabId)

    fun setTabPinned(tabId: String, pinned: Boolean) = setTabPinnedImpl(tabId, pinned)

    fun editTabTitleAndUrl(tabId: String, title: String, rawUrl: String) = editTabTitleAndUrlImpl(tabId, title, rawUrl)

    fun setTabCustomIcon(tabId: String, customIcon: String?) = setTabCustomIconImpl(tabId, customIcon)

    fun reorderTabs(orderedIds: List<String>, pinnedSection: Boolean) = reorderTabsImpl(orderedIds, pinnedSection)

    fun createPinnedFolder(
        name: String,
        initialTabId: String? = null,
        spaceId: String = _uiState.value.activeSpaceId
    ) = createPinnedFolderImpl(name, initialTabId, spaceId)

    fun togglePinnedFolderExpanded(folderId: String) = togglePinnedFolderExpandedImpl(folderId)

    fun renamePinnedFolder(folderId: String, newName: String) = renamePinnedFolderImpl(folderId, newName)

    fun setPinnedFolderCustomIcon(folderId: String, customIcon: String?) = setPinnedFolderCustomIconImpl(folderId, customIcon)

    fun movePinnedTabToFolder(tabId: String, folderId: String?) = movePinnedTabToFolderImpl(tabId, folderId)

    fun reorderTopLevelPinned(orderedKeys: List<String>) = reorderTopLevelPinnedImpl(orderedKeys)

    fun reorderFolderPinnedTabs(folderId: String, orderedTabIds: List<String>) = reorderFolderPinnedTabsImpl(folderId, orderedTabIds)

    fun deletePinnedFolder(folderId: String, deleteContainedTabs: Boolean) = deletePinnedFolderImpl(folderId, deleteContainedTabs)

    fun toggleZenFolderExpanded(spaceId: String, folderName: String) = toggleZenFolderExpandedImpl(spaceId, folderName)

    fun moveTabToSpace(tabId: String, targetSpaceId: String) = moveTabToSpaceImpl(tabId, targetSpaceId)

    fun moveZenPinnedToSpace(zenPinnedId: String, targetSpaceId: String) = moveZenPinnedToSpaceImpl(zenPinnedId, targetSpaceId)

    fun updateZenPinnedItem(id: String, title: String, rawUrl: String) = updateZenPinnedItemImpl(id, title, rawUrl)

    fun setZenPinnedCustomIcon(id: String, customIcon: String?) = setZenPinnedCustomIconImpl(id, customIcon)

    fun addZenPinnedToEssentials(id: String) = addZenPinnedToEssentialsImpl(id)

    fun deleteZenPinnedItem(id: String) = deleteZenPinnedItemImpl(id)

    fun reorderZenPinnedItems(orderedIds: List<String>) = reorderZenPinnedItemsImpl(orderedIds)

    fun submitOmnibox(rawInput: String) = submitOmniboxImpl(rawInput)

    fun navigateActiveTab(url: String) = navigateActiveTabImpl(url)

    fun openExternalIncomingIntent(intent: Intent?) = openExternalIncomingIntentImpl(intent)

    fun focusOmnibox(
        prefillCurrentUrl: Boolean = true,
        searchScope: OmniboxSearchScope? = null
    ) = focusOmniboxImpl(prefillCurrentUrl, searchScope)

    fun setOmniboxSearchScope(scope: OmniboxSearchScope?) = setOmniboxSearchScopeImpl(scope)

    fun openSearchSettings() = openSearchSettingsImpl()

    fun dismissOmnibox() = dismissOmniboxImpl()

    fun onOmniboxQueryChanged(query: String) = onOmniboxQueryChangedImpl(query)

    fun applyOmniboxSuggestionQuery(query: String) = applyOmniboxSuggestionQueryImpl(query)

    fun goBack(): Boolean = goBackImpl()

    fun handleSystemBackNavigation(): SystemBackOutcome = handleSystemBackNavigationImpl()

    fun showExitConfirmDialog() {
        _uiState.update { it.copy(isExitConfirmDialogVisible = true) }
    }

    fun dismissExitConfirmDialog() {
        _uiState.update { it.copy(isExitConfirmDialogVisible = false) }
    }

    fun goForward() = goForwardImpl()

    fun reloadOrStop() = reloadOrStopImpl()

    fun reloadActiveTab() = reloadActiveTabImpl()

    fun dismissActiveLoadError() = dismissActiveLoadErrorImpl()

    fun saveContextMenuImage(imageUrl: String) = saveContextMenuImageImpl(imageUrl)

    fun setFoldedSidebarOpen(open: Boolean) = setFoldedSidebarOpenImpl(open)

    fun toggleWorkspaceSidebar() = toggleWorkspaceSidebarImpl()

    fun toggleShieldSheet(open: Boolean) = toggleShieldSheetImpl(open)

    fun toggleSiteRulesSheet(open: Boolean) = toggleSiteRulesSheetImpl(open)

    fun setOverlay(overlay: BrowserOverlay) = setOverlayImpl(overlay)

    fun setSettingsCategory(category: SettingsCategory?) = setSettingsCategoryImpl(category)

    fun navigateBackFromOverlay() = navigateBackFromOverlayImpl()

    fun openDownload(record: DownloadRecordEntity) = openDownloadImpl(record)

    fun deleteDownloadRecord(record: DownloadRecordEntity) = deleteDownloadRecordImpl(record)

    fun clearAllDownloads() = clearAllDownloadsImpl()

    fun openInstallWebAppSheet() = openInstallWebAppSheetImpl()

    fun dismissInstallWebAppSheet(installed: Boolean = false) = dismissInstallWebAppSheetImpl(installed)

    fun confirmInstallWebApp(
        candidate: PageInstallCandidate,
        name: String,
        openAsStandalone: Boolean,
        showSlimHeader: Boolean,
        drawBehindStatusBar: Boolean = false,
        customIconSpec: String?
    ) = confirmInstallWebAppImpl(candidate, name, openAsStandalone, showSlimHeader, drawBehindStatusBar, customIconSpec)

    fun launchWebApp(webApp: WebAppEntity) = launchWebAppImpl(webApp)

    fun repinWebApp(webApp: WebAppEntity) = repinWebAppImpl(webApp)

    fun updateWebApp(
        existing: WebAppEntity,
        name: String,
        openAsStandalone: Boolean,
        showSlimHeader: Boolean,
        drawBehindStatusBar: Boolean = existing.drawBehindStatusBar,
        customIconSpec: String?
    ) = updateWebAppImpl(existing, name, openAsStandalone, showSlimHeader, drawBehindStatusBar, customIconSpec)

    fun removeWebApp(webApp: WebAppEntity) = removeWebAppImpl(webApp)

    fun toggleUnfoldedRailExpanded() = toggleUnfoldedRailExpandedImpl()

    fun toggleActiveTabSiteMode() = toggleActiveTabSiteModeImpl()

    fun toggleActiveSiteAdblock() = toggleActiveSiteAdblockImpl()

    fun setSiteAdblockDisabled(host: String, disabled: Boolean) = setSiteAdblockDisabledImpl(host, disabled)

    fun cycleActiveSiteWebDarkOverride() = cycleActiveSiteWebDarkOverrideImpl()

    fun setSiteWebDarkOverride(host: String, override: Boolean?) = setSiteWebDarkOverrideImpl(host, override)

    fun setSiteModeOverride(host: String, mode: SiteMode?) = setSiteModeOverrideImpl(host, mode)

    fun setSiteJavascriptEnabled(host: String, enabled: Boolean) = setSiteJavascriptEnabledImpl(host, enabled)

    fun setSiteCookiesEnabled(host: String, enabled: Boolean) = setSiteCookiesEnabledImpl(host, enabled)

    fun setSiteHttpsBypass(host: String, bypass: Boolean) = setSiteHttpsBypassImpl(host, bypass)

    fun setSiteCustomUserAgent(host: String, userAgent: String?) = setSiteCustomUserAgentImpl(host, userAgent)

    fun updateAllFilterLists() = updateAllFilterListsImpl()

    fun toggleFilterList(id: String, enabled: Boolean) = toggleFilterListImpl(id, enabled)

    fun addCustomFilterList(name: String, url: String) = addCustomFilterListImpl(name, url)

    fun deleteCustomFilterList(id: String) = deleteCustomFilterListImpl(id)

    fun startElementZapper(accentHex: String = "#E86A17") = startElementZapperImpl(accentHex)

    fun stopElementZapper() = stopElementZapperImpl()

    fun adjustZapperScope(delta: Int) = adjustZapperScopeImpl(delta)

    fun setZapperScopeDepth(depth: Int) = setZapperScopeDepthImpl(depth)

    fun setZapperPreview(enabled: Boolean) = setZapperPreviewImpl(enabled)

    fun zapSelectedElementOnce() = zapSelectedElementOnceImpl()

    fun undoZapperTemporaryZap() = undoZapperTemporaryZapImpl()

    fun blockSelectedElementPermanently() = blockSelectedElementPermanentlyImpl()

    fun toggleZappedRule(id: String, enabled: Boolean) = toggleZappedRuleImpl(id, enabled)

    fun deleteZappedRule(id: String) = deleteZappedRuleImpl(id)

    fun clearZappedRulesForHost(host: String) = clearZappedRulesForHostImpl(host)

    fun toggleUserscript(id: String, enabled: Boolean) = toggleUserscriptImpl(id, enabled)

    fun installUserscriptFromUrl(url: String) = installUserscriptFromUrlImpl(url)

    fun installUserscriptFromCode(code: String, fallbackName: String = "Custom Userscript") = installUserscriptFromCodeImpl(code, fallbackName)

    fun saveUserscriptCode(existingId: String?, code: String) = saveUserscriptCodeImpl(existingId, code)

    suspend fun loadUserscriptCode(id: String): String? = loadUserscriptCodeImpl(id)

    fun deleteUserscript(id: String) = deleteUserscriptImpl(id)

    fun triggerImportUserscriptFile() = triggerImportUserscriptFileImpl()

    fun openReaderMode() = openReaderModeImpl()

    fun cancelReaderLoading() = cancelReaderLoadingImpl()

    fun closeReaderMode() = closeReaderModeImpl()

    fun toggleBookmarkForActiveTab() = toggleBookmarkForActiveTabImpl()

    fun deleteBookmark(id: String) = deleteBookmarkImpl(id)

    fun clearHistory() = clearHistoryImpl()

    fun deleteHistoryEntry(url: String) = deleteHistoryEntryImpl(url)

    fun clearBrowsingData(
        clearHistory: Boolean,
        clearCookiesAndSiteData: Boolean,
        clearCache: Boolean
    ) = clearBrowsingDataImpl(clearHistory, clearCookiesAndSiteData, clearCache)

    fun openFindInPage() = openFindInPageImpl()

    fun updateFindInPageQuery(query: String) = updateFindInPageQueryImpl(query)

    fun findNextMatch(forward: Boolean) = findNextMatchImpl(forward)

    fun closeFindInPage() = closeFindInPageImpl()

    fun getCleanSharePayload(rawUrl: String? = null): Pair<String, Int>? = getCleanSharePayloadImpl(rawUrl)

    fun dismissContextMenu() = dismissContextMenuImpl()

    fun openActiveTabInExternalApp(intent: Intent, appLabel: String) = openActiveTabInExternalAppImpl(intent, appLabel)

    fun resolveExternalAppPrompt(openNative: Boolean) = resolveExternalAppPromptImpl(openNative)

    fun resolveHttpsErrorPrompt(allowHttpForSite: Boolean) = resolveHttpsErrorPromptImpl(allowHttpForSite)

    fun resolveSslErrorPrompt(proceedAnyway: Boolean) = resolveSslErrorPromptImpl(proceedAnyway)

    fun resolveHttpAuthPrompt(username: String?, password: String?) =
        resolveHttpAuthPromptImpl(username, password)

    fun resolveJsDialogPrompt(confirm: Boolean, inputText: String?, suppressFutureDialogs: Boolean) =
        resolveJsDialogPromptImpl(confirm, inputText, suppressFutureDialogs)

    fun resolvePermissionPrompt(allow: Boolean, rememberForSite: Boolean) = resolvePermissionPromptImpl(allow, rememberForSite)

    fun resetSiteOverride(host: String, forcePersistent: Boolean = false) = resetSiteOverrideImpl(host, forcePersistent)

    fun undoResetSiteOverride() = undoResetSiteOverrideImpl()

    fun getActivePrintSession(): Pair<BrowserSession, String>? = getActivePrintSessionImpl()

    fun startMozillaSignIn() = startMozillaSignInImpl()

    fun startMozillaSignInWithSelection(selection: SyncSelection) =
        startMozillaSignInWithSelectionImpl(selection)

    fun openQrPairingWithSelection(selection: SyncSelection) =
        openQrPairingWithSelectionImpl(selection)

    fun closeQrPairing() = closeQrPairingImpl()

    fun submitPairingUrl(pairingUrl: String) = submitPairingUrlImpl(pairingUrl)

    fun isFxAOAuthRedirectUrl(url: String): Boolean = isFxAOAuthRedirectUrlImpl(url)

    fun handleFxAAuthRedirect(redirectUrl: String) = handleFxAAuthRedirectImpl(redirectUrl)

    fun cancelFxAAuth() = cancelFxAAuthImpl()

    fun triggerManualSync() = triggerManualSyncImpl()

    fun signOutMozillaSync() = signOutMozillaSyncImpl()

    fun sendActiveTabToZenSpace() = sendActiveTabToZenSpaceImpl()

    fun setSyncBookmarksEnabled(enabled: Boolean) = setSyncBookmarksEnabledImpl(enabled)

    fun setSyncHistoryEnabled(enabled: Boolean) = setSyncHistoryEnabledImpl(enabled)

    fun setSyncTabsEnabled(enabled: Boolean) = setSyncTabsEnabledImpl(enabled)

    fun setSyncZenSpacesEnabled(enabled: Boolean) = setSyncZenSpacesEnabledImpl(enabled)

    fun setSyncSwiftfoxEnabled(enabled: Boolean) = setSyncSwiftfoxEnabledImpl(enabled)

    fun setSyncPeriodicIntervalMinutes(minutes: Int) = setSyncPeriodicIntervalMinutesImpl(minutes)

    fun triggerImportBookmarksHtml() = triggerImportBookmarksHtmlImpl()

    fun triggerExportBookmarksHtml() = triggerExportBookmarksHtmlImpl()

    fun importBookmarksFromHtml(html: String) = importBookmarksFromHtmlImpl(html)

    fun buildBookmarksExportHtml(): String = buildBookmarksExportHtmlImpl()

    override fun onCleared() {
        super.onCleared()
        pool.onThumbnailsEvicted = null
        pool.onThumbnailCaptured = null
        pool.detachCallbacksOnCleared(destroyPrivateSessions = false)
        BackgroundMediaService.releasePlaybackOwner(
            owner = this@BrowserViewModel,
            context = app,
            stopService = false
        )
        omniboxHolder.reset()
        readerExtractJob?.cancel()
        subframeDarkWarmupJob?.cancel()
        thumbnailHydrationJob?.cancel()
        spaCheckJobByTab.values.forEach { it.cancel() }
        spaCheckJobByTab.clear()
        pageStartedInjectJobByTab.values.forEach { it.cancel() }
        pageStartedInjectJobByTab.clear()
        pageFinishedInjectJobByTab.values.forEach { it.cancel() }
        pageFinishedInjectJobByTab.clear()
        loadErrorDiagJobByTab.values.forEach { it.cancel() }
        loadErrorDiagJobByTab.clear()
    }
}
