package app.overbay.swiftfox.ui.browser

import android.content.Context
import android.os.Message
import android.webkit.WebView
import androidx.lifecycle.viewModelScope
import app.overbay.swiftfox.data.db.BookmarkEntity
import app.overbay.swiftfox.data.db.SiteOverrideEntity
import app.overbay.swiftfox.data.db.UserscriptEntity
import app.overbay.swiftfox.data.prefs.ThemeMode
import app.overbay.swiftfox.engine.BackgroundMediaService
import app.overbay.swiftfox.engine.BrowserSession
import app.overbay.swiftfox.engine.GlobalPrepaintDarkConfig
import app.overbay.swiftfox.engine.ScriptInjector
import app.overbay.swiftfox.features.darkreader.DarkReaderConfig
import app.overbay.swiftfox.features.darkreader.ResolvedWebDarkState
import app.overbay.swiftfox.features.foldable.SiteModeResolver
import app.overbay.swiftfox.features.icons.LauncherIconManager
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.features.sync.ChromeBookmarkHtmlCodec
import app.overbay.swiftfox.features.sync.SyncSelection
import app.overbay.swiftfox.features.userscripts.UserscriptRunAt
import app.overbay.swiftfox.features.webapps.WebAppDetector
import app.overbay.swiftfox.features.zapper.ZapperUiState
import app.overbay.swiftfox.ui.theme.SwiftfoxBrand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import mozilla.components.service.fxa.sync.SyncReason
import java.util.UUID


private suspend fun BrowserViewModel.applySyncSelectionLocked(selection: SyncSelection) {
    syncPrefsMutex.withLock {
        prefs.setSyncPreferences(
            bookmarks = selection.bookmarks,
            history = selection.history,
            tabs = selection.tabs,
            zenSpaces = selection.zenSpaces,
            swiftfox = selection.swiftfox
        )
        app.mozillaSyncCoordinator.updateEnginePreferences(
            bookmarks = selection.bookmarks,
            history = selection.history,
            tabs = selection.tabs
        )
        app.mozillaSyncCoordinator.onZenSpacesSyncEnabledChanged(selection.zenSpaces)
    }
}

internal fun BrowserViewModel.startMozillaSignInImpl() {
    viewModelScope.launch {
        app.mozillaSyncCoordinator.beginOAuthSignIn()
            .onSuccess { authUrl ->
                _uiState.update { it.copy(fxaAuthUrl = authUrl) }
            }
            .onFailure { err ->
                showSnackbar("Could not open Mozilla sign-in: ${err.message ?: "error"}")
            }
    }
}

internal fun BrowserViewModel.startMozillaSignInWithSelectionImpl(selection: SyncSelection) {
    viewModelScope.launch {
        applySyncSelectionLocked(selection)
        app.mozillaSyncCoordinator.beginOAuthSignIn()
            .onSuccess { authUrl ->
                _uiState.update { it.copy(fxaAuthUrl = authUrl) }
            }
            .onFailure { err ->
                showSnackbar("Could not open Mozilla sign-in: ${err.message ?: "error"}")
            }
    }
}

internal fun BrowserViewModel.openQrPairingWithSelectionImpl(selection: SyncSelection) {
    viewModelScope.launch {
        applySyncSelectionLocked(selection)
        _uiState.update { it.copy(isQrPairingOpen = true) }
    }
}

internal fun BrowserViewModel.closeQrPairingImpl() {
    _uiState.update { it.copy(isQrPairingOpen = false) }
}

internal fun BrowserViewModel.submitPairingUrlImpl(pairingUrl: String) {
    _uiState.update { it.copy(isQrPairingOpen = false) }
    viewModelScope.launch {
        app.mozillaSyncCoordinator.beginPairing(pairingUrl)
            .onSuccess { authUrl ->
                _uiState.update { it.copy(fxaAuthUrl = authUrl) }
            }
            .onFailure { err ->
                showSnackbar("Pairing failed: ${err.message ?: "invalid link"}")
            }
    }
}

internal fun BrowserViewModel.isFxAOAuthRedirectUrlImpl(url: String): Boolean =
    app.mozillaSyncCoordinator.isOAuthRedirectUrl(url)

internal fun BrowserViewModel.handleFxAAuthRedirectImpl(redirectUrl: String) {
    _uiState.update { it.copy(fxaAuthUrl = null) }
    viewModelScope.launch {
        app.mozillaSyncCoordinator.completeAuthRedirect(redirectUrl)
            .onSuccess {
                showSnackbar("Signed in to Mozilla Sync")
            }
            .onFailure { err ->
                showSnackbar("Sign-in failed: ${err.message ?: "error"}")
            }
    }
}

internal fun BrowserViewModel.cancelFxAAuthImpl() {
    _uiState.update { it.copy(fxaAuthUrl = null) }
}

internal fun BrowserViewModel.triggerManualSyncImpl() {
    viewModelScope.launch {
        app.mozillaSyncCoordinator.syncNow(SyncReason.User)
            .onSuccess { summary -> showSnackbar(summary) }
            .onFailure { err -> showSnackbar("Sync error: ${err.message ?: "failed"}") }
    }
}

internal fun BrowserViewModel.signOutMozillaSyncImpl() {
    viewModelScope.launch {
        app.mozillaSyncCoordinator.signOut()
        showSnackbar("Signed out (local bookmarks and tabs preserved)")
    }
}

internal fun BrowserViewModel.sendActiveTabToZenSpaceImpl() {
    val activeTab = _uiState.value.activeTab ?: return
    if (activeTab.isPrivate || activeTab.isStartPage) return
    val space = _uiState.value.activeSpace
    val spaceGuid = space?.syncGuid
    if (spaceGuid.isNullOrBlank()) {
        showSnackbar("Switch to a synced Zen Space first")
        return
    }
    viewModelScope.launch {
        app.mozillaSyncCoordinator.sendTabToZenSpace(
            spaceSyncGuid = spaceGuid,
            url = activeTab.url,
            title = activeTab.title.ifBlank { activeTab.displayHost }
        ).onSuccess {
            showSnackbar("Sent to Zen Space \"${space.name}\"")
            app.mozillaSyncCoordinator.syncNow(SyncReason.User)
        }.onFailure { err ->
            showSnackbar("Could not send to Zen: ${err.message ?: "error"}")
        }
    }
}

internal fun BrowserViewModel.setSyncBookmarksEnabledImpl(enabled: Boolean) = viewModelScope.launch {
    syncPrefsMutex.withLock {
        prefs.setSyncBookmarksEnabled(enabled)
        val s = prefs.settingsFlow.first()
        app.mozillaSyncCoordinator.updateEnginePreferences(
            bookmarks = s.syncBookmarksEnabled,
            history = s.syncHistoryEnabled,
            tabs = s.syncTabsEnabled
        )
    }
}

internal fun BrowserViewModel.setSyncHistoryEnabledImpl(enabled: Boolean) = viewModelScope.launch {
    syncPrefsMutex.withLock {
        prefs.setSyncHistoryEnabled(enabled)
        val s = prefs.settingsFlow.first()
        app.mozillaSyncCoordinator.updateEnginePreferences(
            bookmarks = s.syncBookmarksEnabled,
            history = s.syncHistoryEnabled,
            tabs = s.syncTabsEnabled
        )
    }
}

internal fun BrowserViewModel.setSyncTabsEnabledImpl(enabled: Boolean) = viewModelScope.launch {
    syncPrefsMutex.withLock {
        prefs.setSyncTabsEnabled(enabled)
        val s = prefs.settingsFlow.first()
        app.mozillaSyncCoordinator.updateEnginePreferences(
            bookmarks = s.syncBookmarksEnabled,
            history = s.syncHistoryEnabled,
            tabs = s.syncTabsEnabled
        )
    }
}

internal fun BrowserViewModel.setSyncZenSpacesEnabledImpl(enabled: Boolean) = viewModelScope.launch {
    prefs.setSyncZenSpacesEnabled(enabled)
    app.mozillaSyncCoordinator.onZenSpacesSyncEnabledChanged(enabled)
}

internal fun BrowserViewModel.setSyncSwiftfoxEnabledImpl(enabled: Boolean) = viewModelScope.launch { prefs.setSyncSwiftfoxEnabled(enabled) }

internal fun BrowserViewModel.setSyncPeriodicIntervalMinutesImpl(minutes: Int) {
    viewModelScope.launch {
        prefs.setSyncPeriodicIntervalMinutes(minutes)
        app.mozillaSyncCoordinator.updatePeriodicSchedule(minutes)
    }
}

internal fun BrowserViewModel.triggerImportBookmarksHtmlImpl() {
    onImportBookmarksHtmlBridge?.invoke()
}

internal fun BrowserViewModel.triggerExportBookmarksHtmlImpl() {
    onExportBookmarksHtmlBridge?.invoke()
}

internal fun BrowserViewModel.importBookmarksFromHtmlImpl(html: String) {
    viewModelScope.launch {
        val parsed = withContext(Dispatchers.Default) {
            ChromeBookmarkHtmlCodec.parse(html)
        }
        if (parsed.isEmpty()) {
            showSnackbar("No valid bookmarks found in HTML file")
            return@launch
        }
        val existingUrls = db.bookmarkDao().getAll().mapTo(mutableSetOf()) { it.url }
        val toInsert = mutableListOf<BookmarkEntity>()
        var skipped = 0
        for (item in parsed) {
            if (!existingUrls.add(item.url)) {
                skipped++
                continue
            }
            toInsert += BookmarkEntity(
                id = "imp_${UUID.randomUUID().toString().take(12)}",
                title = item.title,
                url = item.url,
                folder = item.folder,
                createdAt = item.addedAtMs
            )
        }
        if (toInsert.isNotEmpty()) {
            db.bookmarkDao().upsertAll(toInsert)
            app.mozillaSyncCoordinator.mirrorBookmarksBatchAdded(toInsert)
        }
        val msg = if (skipped > 0) {
            "Imported ${toInsert.size} bookmarks ($skipped duplicates skipped)"
        } else {
            "Imported ${toInsert.size} bookmarks"
        }
        showSnackbar(msg)
    }
}

internal fun BrowserViewModel.buildBookmarksExportHtmlImpl(): String =
    ChromeBookmarkHtmlCodec.export(_bookmarks.value)


internal fun BrowserViewModel.isChromeDark(): Boolean =
    _uiState.value.settings.themeMode.isDarkActive(
        onSystemDarkThemeProvider?.invoke() ?: _uiState.value.isSystemDark
    )

internal fun BrowserViewModel.syncLauncherIconIfLoaded() {
    val state = _uiState.value
    if (!state.hasLoadedSettings) return
    val resolved = state.settings.resolveAppIcon(
        isChromeDark = isChromeDark(),
        isBetaBuild = SwiftfoxBrand.isBetaBuild
    )
    viewModelScope.launch {
        LauncherIconManager.syncIcon(app, resolved)
    }
}

internal fun BrowserViewModel.resolveWebSurfaceDarkColors(darkState: ResolvedWebDarkState): Pair<Boolean, Boolean> =
    app.sessionEngineCoordinator.resolveWebSurfaceDarkColors(darkState)

internal fun BrowserViewModel.buildGlobalPrepaintDarkConfig(isPrivate: Boolean): GlobalPrepaintDarkConfig {
    val state = _uiState.value
    return app.sessionEngineCoordinator.buildGlobalPrepaintDarkConfig(
        settings = state.settings,
        isChromeDark = isChromeDark(),
        siteOverrides = state.siteOverrides,
        privateSiteOverrides = state.privateSiteOverrides,
        isPrivate = isPrivate
    )
}

internal fun BrowserViewModel.shouldEnableSubframeDarkRuntime(config: GlobalPrepaintDarkConfig): Boolean =
    config.globalEnabled || config.includedHosts.isNotEmpty()

internal fun BrowserViewModel.scheduleSubframeDarkRuntimeWarmup() {
    if (app.darkReaderInjector.isSubframeRuntimeWarmed || subframeDarkWarmupJob?.isActive == true) {
        return
    }
    subframeDarkWarmupJob = viewModelScope.launch(Dispatchers.IO) {
        app.darkReaderInjector.warmUpAssets()
        withContext(Dispatchers.Main) {
            syncGlobalPrepaintDarkScripts()
        }
    }
}

internal fun BrowserViewModel.getCachedPrepaintDarkScript(isPrivate: Boolean, config: GlobalPrepaintDarkConfig): String {
    if (isPrivate) {
        if (cachedPrivatePrepaintConfig == config) return cachedPrivatePrepaintScript
        return ScriptInjector.buildGlobalPrepaintDarkScript(config).also {
            cachedPrivatePrepaintConfig = config
            cachedPrivatePrepaintScript = it
        }
    }
    if (cachedNormalPrepaintConfig == config) return cachedNormalPrepaintScript
    return ScriptInjector.buildGlobalPrepaintDarkScript(config).also {
        cachedNormalPrepaintConfig = config
        cachedNormalPrepaintScript = it
    }
}

internal fun BrowserViewModel.syncGlobalPrepaintDarkScripts() {
    val normalConfig = buildGlobalPrepaintDarkConfig(isPrivate = false)
    val privateConfig = buildGlobalPrepaintDarkConfig(isPrivate = true)
    val normalSubframe = shouldEnableSubframeDarkRuntime(normalConfig)
    val privateSubframe = shouldEnableSubframeDarkRuntime(privateConfig)
    val needsWarmup = (normalSubframe || privateSubframe) && !app.darkReaderInjector.isSubframeRuntimeWarmed
    if (needsWarmup) {
        scheduleSubframeDarkRuntimeWarmup()
    }
    pool.updateAllGlobalPrepaintDarkScripts(
        normalScript = getCachedPrepaintDarkScript(isPrivate = false, config = normalConfig),
        privateScript = getCachedPrepaintDarkScript(isPrivate = true, config = privateConfig),
        normalSubframeDarkEnabled = normalSubframe,
        privateSubframeDarkEnabled = privateSubframe,
        darkReaderInjector = if (needsWarmup) null else app.darkReaderInjector
    )
}

internal fun BrowserViewModel.reloadActiveTabIfHost(host: String) {
    val active = _uiState.value.activeTab ?: return
    if (OmniboxEngine.normalizeHost(active.displayHost) == OmniboxEngine.normalizeHost(host)) {
        pool.getExisting(active.id)?.reload()
    }
}

internal fun BrowserViewModel.updateTab(tabId: String, transform: (BrowserTabUi) -> BrowserTabUi) {
    _uiState.update { state ->
        state.copy(
            tabs = state.tabs.map { if (it.id == tabId) transform(it) else it }
        )
    }
}


internal fun BrowserViewModel.handoffOrStopMediaService(
    stoppingTabId: String,
    candidateTabs: List<BrowserTabUi> = _uiState.value.tabs
) {
    val otherPlaying = candidateTabs.firstOrNull { it.id != stoppingTabId && it.isPlayingMedia }
    if (otherPlaying != null && _uiState.value.settings.backgroundMediaEnabled) {
        activeMediaTabId = otherPlaying.id
        BackgroundMediaService.claimPlayback(
            owner = this,
            context = app,
            controller = createMediaCommandController(otherPlaying.id),
            title = otherPlaying.title.ifBlank { "Media playback" },
            host = otherPlaying.displayHost.ifBlank { "Swiftfox" },
            isPlaying = true,
            isPrivate = otherPlaying.isPrivate
        )
    } else if (activeMediaTabId == stoppingTabId || candidateTabs.none { it.id != stoppingTabId && it.isPlayingMedia }) {
        activeMediaTabId = null
        BackgroundMediaService.releasePlaybackOwner(
            owner = this,
            context = app,
            stopService = true
        )
    }
}

internal fun BrowserViewModel.createMediaCommandController(targetTabId: String): BackgroundMediaService.MediaCommandController =
    BackgroundMediaService.MediaCommandController { cmd ->
        viewModelScope.launch(Dispatchers.Main) {
            val session = pool.getExisting(targetTabId)
            when (cmd) {
                BackgroundMediaService.MediaCommand.PLAY -> session?.setMediaPaused(false)
                BackgroundMediaService.MediaCommand.PAUSE -> session?.setMediaPaused(true)
                BackgroundMediaService.MediaCommand.STOP -> {
                    session?.setMediaPaused(true)
                    activeMediaTabId = null
                    updateTab(targetTabId) { it.copy(isPlayingMedia = false, isPlayingVideo = false) }
                }
            }
        }
    }


internal fun BrowserViewModel.captureThumbnailFor(tabId: String) {
    pool.captureAndStoreThumbnailAsync(tabId) { captured ->
        if (!captured) {
            val bmp = pool.getThumbnail(tabId) ?: return@captureAndStoreThumbnailAsync
            _thumbnails.update { current ->
                if (current.bitmaps[tabId] === bmp) current
                else current.copy(bitmaps = current.bitmaps + (tabId to bmp))
            }
        }
    }
}

internal fun BrowserViewModel.stopActiveZapperIfRunning() {
    if (!_uiState.value.zapper.isActive) return
    val activeId = _uiState.value.activeTabId
    if (activeId != null) {
        pool.getExisting(activeId)?.let { session ->
            session.evaluateInIsolatedWorldOrPage(
                script = app.zapperController.buildStopScript(session.tokens.zapperKey),
                isStop = true
            )
        }
    }
    _uiState.update { it.copy(zapper = ZapperUiState()) }
}

internal fun BrowserViewModel.scheduleActiveBlockedCountFlush() {
    if (!blockedCountFlushScheduled.compareAndSet(false, true)) return
    viewModelScope.launch {
        try {
            delay(200)
            val state = _uiState.value
            val activeId = state.activeTabId
            if (activeId != null) {
                _activeTabBlockedCount.value = blockedCountByTab[activeId]?.get() ?: 0
            }
        } finally {
            blockedCountFlushScheduled.set(false)
        }
    }
}

internal fun BrowserViewModel.scheduleSpaNavigationRefresh(tabId: String, url: String) {
    spaCheckJobByTab.remove(tabId)?.cancel()
    val expectedOrigin = ScriptInjector.extractOrigin(url) ?: return
    spaCheckJobByTab[tabId] = viewModelScope.launch {
        delay(350)
        val session = pool.getExisting(tabId) ?: return@launch
        if (session.isDestroyed) return@launch
        val state = _uiState.value
        val tabIsPrivate = state.tabs.firstOrNull { it.id == tabId }?.isPrivate ?: session.isPrivate
        val tokens = session.tokens
        val (rawDocStart, rawDocEnd, rawDocIdle) = withContext(Dispatchers.IO) {
            if (state.settings.userscriptsEnabled) {
                Triple(
                    app.userscriptRepository.matchingScriptsFor(url, UserscriptRunAt.DOCUMENT_START),
                    app.userscriptRepository.matchingScriptsFor(url, UserscriptRunAt.DOCUMENT_END),
                    app.userscriptRepository.matchingScriptsFor(url, UserscriptRunAt.DOCUMENT_IDLE)
                )
            } else {
                Triple(emptyList(), emptyList(), emptyList())
            }
        }
        val docStart = if (tabIsPrivate) mergePrivateUserscriptStorage(rawDocStart) else rawDocStart
        val docEnd = if (tabIsPrivate) mergePrivateUserscriptStorage(rawDocEnd) else rawDocEnd
        val docIdle = if (tabIsPrivate) mergePrivateUserscriptStorage(rawDocIdle) else rawDocIdle
        if (session.isDestroyed) return@launch
        val liveUrl = session.webView.url.orEmpty()
        if (liveUrl.isNotBlank() && liveUrl != url) {
            return@launch
        }
        if (docStart.isNotEmpty() || docEnd.isNotEmpty() || docIdle.isNotEmpty()) {
            val shimJs = app.userscriptBridge.buildShimInitScript(tokens.gmToken, tokens.gmKey)
            if (shimJs.isNotBlank()) session.evaluateJavascript(shimJs)
            app.userscriptBridge.buildPerScriptSnippets(
                scriptsWithStorage = docStart,
                runAt = UserscriptRunAt.DOCUMENT_START,
                bridgeToken = tokens.gmToken,
                runtimeKey = tokens.gmKey,
                skipIfClaimedRuntime = if (!tabIsPrivate) {
                    session.proactiveGmKey to session.proactiveGmToken
                } else {
                    null
                }
            ).forEach { session.evaluateJavascript(it) }
            app.userscriptBridge.buildPerScriptSnippets(
                scriptsWithStorage = docEnd,
                runAt = UserscriptRunAt.DOCUMENT_END,
                bridgeToken = tokens.gmToken,
                runtimeKey = tokens.gmKey
            ).forEach { session.evaluateJavascript(it) }
            app.userscriptBridge.buildPerScriptSnippets(
                scriptsWithStorage = docIdle,
                runAt = UserscriptRunAt.DOCUMENT_IDLE,
                bridgeToken = tokens.gmToken,
                runtimeKey = tokens.gmKey
            ).forEach { session.evaluateJavascript(it) }
        }
        session.evaluateJavascript(app.readerExtractor.buildCheckReadableScript()) { raw ->
            if (session.isDestroyed) return@evaluateJavascript
            val nowUrl = session.webView.url.orEmpty()
            if (nowUrl.isNotBlank() && (nowUrl != url || ScriptInjector.extractOrigin(nowUrl) != expectedOrigin)) {
                return@evaluateJavascript
            }
            val readable = raw?.trim().equals("true", ignoreCase = true)
            updateTab(tabId) { it.copy(isReaderAvailable = readable) }
        }
        if (!tabIsPrivate) {
            session.evaluateJavascript(
                WebAppDetector.buildInspectPageScript(tokens.pwaToken, expectedOrigin)
            )
        }
    }
}

internal fun BrowserViewModel.refreshResolvedSiteModesForAllTabs(postureProfile: app.overbay.swiftfox.data.prefs.PostureProfile) {
    _uiState.update { state ->
        val updatedTabs = state.tabs.map { tab ->
            val siteOverride = SiteModeResolver.parseOrNull(
                effectiveSiteOverride(tab.displayHost, tab.isPrivate)?.siteModeOverride
            )
            val resolved = SiteModeResolver.resolve(
                tabOverride = tab.siteModeOverride,
                siteOverride = siteOverride,
                postureProfile = postureProfile
            )
            if (tab.resolvedSiteMode != resolved) tab.copy(resolvedSiteMode = resolved) else tab
        }
        state.copy(tabs = updatedTabs)
    }
}

internal fun BrowserViewModel.applyResolvedSettingsToTab(
    tabId: String,
    reloadIfModeChanged: Boolean,
    updateWebDark: Boolean = true,
    applyIfWebDarkDirty: Boolean = true
): Boolean {
    val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return false
    val session = pool.getExisting(tabId) ?: return false
    return applySettingsToSession(
        tab = tab,
        session = session,
        reloadIfModeChanged = reloadIfModeChanged,
        updateWebDark = updateWebDark,
        applyIfWebDarkDirty = applyIfWebDarkDirty
    )
}

internal fun BrowserViewModel.syncAllWarmSessionsWithSettings(
    reloadActiveOnSiteModeChange: Boolean,
    updateSiteOverrides: Boolean = true,
    updateWebDark: Boolean = true,
    updateBgMedia: Boolean = true
) {
    if (updateSiteOverrides) {
        refreshResolvedSiteModesForAllTabs(_uiState.value.activeProfile)
    }
    val state = _uiState.value
    val activeId = state.activeTab?.id
    val chromeDark = isChromeDark()
    if (updateWebDark) {
        syncGlobalPrepaintDarkScripts()
        // Avoid broadcasting Dark Reader JS to every background WebView simultaneously;
        // apply immediately to the active tab and refresh background tabs lazily on switch.
        pool.markAllBackgroundWebDarkDirty(activeId)
    }
    state.tabs.forEach { tab ->
        val session = pool.getExisting(tab.id) ?: return@forEach
        val isActive = tab.id == activeId
        if (updateWebDark) {
            val normalizedHost = OmniboxEngine.normalizeHost(tab.displayHost)
            val siteOverrideEntity = if (normalizedHost.isBlank()) null else effectiveSiteOverride(normalizedHost, tab.isPrivate)
            val darkState = DarkReaderConfig.resolve(state.settings, siteOverrideEntity, chromeDark)
            val (isDarkSurface, isAmoledSurface) = resolveWebSurfaceDarkColors(darkState)
            session.applySurfaceBackground(isDarkSurface, isAmoledSurface)
        }
        applySettingsToSession(
            tab = tab,
            session = session,
            reloadIfModeChanged = reloadActiveOnSiteModeChange && isActive,
            updateSiteOverrides = updateSiteOverrides,
            updateWebDark = updateWebDark && isActive,
            applyIfWebDarkDirty = isActive,
            updateBgMedia = updateBgMedia
        )
    }
}

internal fun BrowserViewModel.applySettingsToSession(
    tab: BrowserTabUi,
    session: BrowserSession,
    reloadIfModeChanged: Boolean,
    updateSiteOverrides: Boolean = true,
    updateWebDark: Boolean = true,
    applyIfWebDarkDirty: Boolean = true,
    updateBgMedia: Boolean = true
): Boolean {
    val state = _uiState.value
    val normalizedHost = OmniboxEngine.normalizeHost(tab.displayHost)
    val siteOverrideEntity = if (normalizedHost.isBlank()) null else effectiveSiteOverride(normalizedHost, tab.isPrivate)
    var didReload = false

    if (updateSiteOverrides) {
        val siteOverride = SiteModeResolver.parseOrNull(siteOverrideEntity?.siteModeOverride)
        val resolvedMode = SiteModeResolver.resolve(
            tabOverride = tab.siteModeOverride,
            siteOverride = siteOverride,
            postureProfile = state.activeProfile
        )
        if (tab.resolvedSiteMode != resolvedMode) {
            updateTab(tab.id) { it.copy(resolvedSiteMode = resolvedMode) }
        }
        didReload = session.applySiteOverrides(
            mode = resolvedMode,
            customUserAgent = siteOverrideEntity?.customUserAgent,
            javascriptEnabled = siteOverrideEntity?.javascriptEnabled ?: true,
            cookiesEnabled = siteOverrideEntity?.cookiesEnabled ?: true,
            blockThirdParty = if (tab.isPopupWindow) {
                false
            } else {
                tab.isPrivate || state.settings.blockThirdPartyCookies
            },
            reloadIfChanged = reloadIfModeChanged,
            applyProfileCookiePolicy = (tab.id == state.activeTabId)
        )
    }

    if (updateWebDark || (applyIfWebDarkDirty && session.webDarkDirty)) {
        val chromeDark = isChromeDark()
        val darkState = DarkReaderConfig.resolve(
            settings = state.settings,
            siteOverride = siteOverrideEntity,
            isChromeDark = chromeDark
        )
        val (isDarkSurface, isAmoledSurface) = resolveWebSurfaceDarkColors(darkState)
        session.applySurfaceBackground(isDarkSurface, isAmoledSurface)
        if (!darkState.enabled && tab.darkReaderSkippedNative) {
            updateTab(tab.id) { it.copy(darkReaderSkippedNative = false) }
        }
        session.applyWebDarkMode(darkState, app.darkReaderInjector)
    }

    if (updateBgMedia) {
        session.applyBackgroundPlayback(state.settings.backgroundMediaEnabled)
    }
    session.setAudioMuted(tab.isMuted)
    return didReload
}

internal fun BrowserViewModel.toggleTabMute(tabId: String) {
    val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
    val nextMuted = !tab.isMuted
    updateTab(tabId) { it.copy(isMuted = nextMuted) }
    pool.getExisting(tabId)?.setAudioMuted(nextMuted)
}

