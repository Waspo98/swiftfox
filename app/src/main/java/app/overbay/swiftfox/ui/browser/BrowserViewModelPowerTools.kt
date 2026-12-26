package app.overbay.swiftfox.ui.browser

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Message
import android.view.View
import android.webkit.PermissionRequest
import android.webkit.WebView
import androidx.lifecycle.viewModelScope
import app.overbay.swiftfox.data.db.BookmarkEntity
import app.overbay.swiftfox.data.db.SiteOverrideEntity
import app.overbay.swiftfox.data.prefs.SiteMode
import app.overbay.swiftfox.engine.BrowserSession
import app.overbay.swiftfox.engine.ContextMenuHit
import app.overbay.swiftfox.engine.ExternalAppPrompt
import app.overbay.swiftfox.engine.ScriptInjector
import app.overbay.swiftfox.engine.SitePermissionPrompt
import app.overbay.swiftfox.features.darkreader.DarkReaderConfig
import app.overbay.swiftfox.features.foldable.SiteModeResolver
import app.overbay.swiftfox.features.icons.FaviconRepository
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.features.sharing.CleanUrlSanitizer
import app.overbay.swiftfox.features.userscripts.UserscriptParser
import app.overbay.swiftfox.features.zapper.ZapperUiState
import app.overbay.swiftfox.ui.reader.clearGlobalReaderImageCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.util.UUID


internal fun BrowserViewModel.toggleActiveTabSiteModeImpl() {
    val active = _uiState.value.activeTab ?: return
    if (active.isStartPage) return
    val nextMode = if (active.resolvedSiteMode == SiteMode.DESKTOP) {
        SiteMode.MOBILE
    } else {
        SiteMode.DESKTOP
    }
    val host = OmniboxEngine.normalizeHost(active.displayHost)
    val siteOverride = SiteModeResolver.parseOrNull(
        effectiveSiteOverride(host, active.isPrivate)?.siteModeOverride
    )
    val defaultWithoutTabOverride = siteOverride ?: _uiState.value.activeProfile.defaultSiteMode
    // Clear tab override only when returning to the mode this tab would naturally use without one
    val nextTabOverride = if (nextMode == defaultWithoutTabOverride) null else nextMode
    updateTab(active.id) {
        it.copy(siteModeOverride = nextTabOverride, resolvedSiteMode = nextMode)
    }
    if (!active.isPrivate) {
        _uiState.value.tabs.firstOrNull { it.id == active.id }?.let { persistTab(it) }
    }
    pool.getExisting(active.id)?.let { session ->
        val updated = _uiState.value.tabs.firstOrNull { it.id == active.id } ?: active
        applySettingsToSession(updated, session, reloadIfModeChanged = true)
    }
    val label = when {
        nextTabOverride == null && siteOverride == null -> "${nextMode.label} view (auto posture default)"
        nextTabOverride == null -> "${nextMode.label} view (site rule)"
        else -> "${nextMode.label} view for this tab"
    }
    showSnackbar(label)
}

internal fun BrowserViewModel.mutateSiteOverride(
    host: String,
    onUpdated: (SiteOverrideEntity) -> Unit = {},
    transform: (SiteOverrideEntity) -> SiteOverrideEntity
) {
    val normalizedHost = OmniboxEngine.normalizeHost(host)
    if (normalizedHost.isBlank()) return
    val isPrivate = _uiState.value.activeTab?.isPrivate ?: _uiState.value.isPrivateView
    val current = effectiveSiteOverride(normalizedHost, isPrivate) ?: SiteOverrideEntity(host = normalizedHost)
    val optimistic = transform(current).copy(host = normalizedHost)
    val isDefaultOverride = optimistic.isDefault()
    if (isPrivate) {
        _uiState.update { state ->
            val nextPrivate = if (isDefaultOverride && normalizedHost !in state.siteOverrides) {
                state.privateSiteOverrides - normalizedHost
            } else {
                state.privateSiteOverrides + (normalizedHost to optimistic)
            }
            state.copy(privateSiteOverrides = nextPrivate)
        }
        onUpdated(optimistic)
        return
    }
    _uiState.update { state ->
        val nextOverrides = if (isDefaultOverride) {
            state.siteOverrides - normalizedHost
        } else {
            state.siteOverrides + (normalizedHost to optimistic)
        }
        state.copy(siteOverrides = nextOverrides)
    }
    onUpdated(optimistic)
    val writeGen = siteOverrideWrites.beginWrite()
    viewModelScope.launch {
        siteOverrideWrites.runSerializedWrite(
            generation = writeGen,
            writeToDb = {
                val existingDb = db.siteOverrideDao().getByHost(normalizedHost) ?: SiteOverrideEntity(host = normalizedHost)
                val saved = transform(existingDb).copy(host = normalizedHost)
                if (saved.isDefault()) {
                    db.siteOverrideDao().deleteByHost(normalizedHost)
                } else {
                    db.siteOverrideDao().upsert(saved)
                }
            },
            readSettledFromDb = {
                db.siteOverrideDao().getAll()
                    .associateBy { o -> OmniboxEngine.normalizeHost(o.host) }
            },
            onSettled = { settled ->
                if (_uiState.value.siteOverrides != settled) {
                    _uiState.update { it.copy(siteOverrides = settled) }
                    refreshResolvedSiteModesForAllTabs(_uiState.value.activeProfile)
                }
            }
        )
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
    }
}

internal fun BrowserViewModel.toggleActiveSiteAdblockImpl() {
    val active = _uiState.value.activeTab
    val host = OmniboxEngine.normalizeHost(active?.displayHost)
    if (active == null || active.isStartPage || host.isBlank()) {
        val next = !_uiState.value.settings.adblockEnabled
        setAdblockEnabled(next)
        showSnackbar(if (next) "Ad blocking enabled" else "Ad blocking paused")
        return
    }
    if (!_uiState.value.settings.adblockEnabled) {
        showSnackbar("Enable global Ad Blocking in Settings first")
        return
    }
    val currentlyDisabled = effectiveSiteOverride(host, active.isPrivate)?.adblockDisabled == true
    setSiteAdblockDisabled(host, !currentlyDisabled)
}

// Per-site override mutations
internal fun BrowserViewModel.setSiteAdblockDisabledImpl(host: String, disabled: Boolean) {
    val normalizedHost = OmniboxEngine.normalizeHost(host)
    if (normalizedHost.isBlank()) return
    mutateSiteOverride(normalizedHost, onUpdated = {
        pool.clearAllDocumentStartScripts()
        reloadActiveTabIfHost(normalizedHost)
        showSnackbar(if (disabled) "Ad blocking paused on $normalizedHost" else "Ad blocking active on $normalizedHost")
    }) { it.copy(adblockDisabled = disabled) }
}

internal fun BrowserViewModel.cycleActiveSiteWebDarkOverrideImpl() {
    val active = _uiState.value.activeTab ?: return
    if (active.isStartPage) return
    val host = OmniboxEngine.extractHost(active.url)
    if (host.isBlank()) return
    val current = effectiveSiteOverride(host, active.isPrivate)?.webDarkModeOverride
    val next = DarkReaderConfig.nextSiteOverride(current)
    setSiteWebDarkOverride(host, next)
    val message = when (next) {
        true -> "Web Dark: Force dark on $host"
        false -> "Web Dark: Force light on $host"
        null -> "Web Dark: Auto on $host"
    }
    showSnackbar(message)
}

internal fun BrowserViewModel.setSiteWebDarkOverrideImpl(host: String, override: Boolean?) {
    val normalizedHost = OmniboxEngine.normalizeHost(host)
    if (normalizedHost.isBlank()) return
    mutateSiteOverride(normalizedHost, onUpdated = { updated ->
        val active = _uiState.value.activeTab
        syncGlobalPrepaintDarkScripts()
        pool.markAllBackgroundWebDarkDirty(active?.id)
        if (active != null && OmniboxEngine.normalizeHost(active.displayHost) == normalizedHost) {
            val darkState = DarkReaderConfig.resolve(_uiState.value.settings, updated, isChromeDark())
            val (isDarkSurface, isAmoledSurface) = resolveWebSurfaceDarkColors(darkState)
            if (!darkState.enabled && active.darkReaderSkippedNative) {
                updateTab(active.id) { it.copy(darkReaderSkippedNative = false) }
            }
            pool.getExisting(active.id)?.let { session ->
                session.applySurfaceBackground(isDarkSurface, isAmoledSurface)
                session.applyWebDarkMode(darkState, app.darkReaderInjector)
            }
        }
    }) { it.copy(webDarkModeOverride = override) }
}

internal fun BrowserViewModel.setSiteModeOverrideImpl(host: String, mode: SiteMode?) {
    val normalizedHost = OmniboxEngine.normalizeHost(host)
    if (normalizedHost.isBlank()) return
    mutateSiteOverride(normalizedHost, onUpdated = {
        val active = _uiState.value.activeTab
        if (active != null && OmniboxEngine.normalizeHost(active.displayHost) == normalizedHost) {
            updateTab(active.id) { it.copy(siteModeOverride = null) }
            if (!active.isPrivate) {
                _uiState.value.tabs.firstOrNull { it.id == active.id }?.let { persistTab(it) }
            }
            applyResolvedSettingsToTab(active.id, reloadIfModeChanged = true)
        }
    }) { it.copy(siteModeOverride = mode?.name) }
}

internal fun BrowserViewModel.setSiteJavascriptEnabledImpl(host: String, enabled: Boolean) {
    val normalizedHost = OmniboxEngine.normalizeHost(host)
    if (normalizedHost.isBlank()) return
    mutateSiteOverride(normalizedHost, onUpdated = {
        val active = _uiState.value.activeTab
        if (active != null && OmniboxEngine.normalizeHost(active.displayHost) == normalizedHost) {
            applyResolvedSettingsToTab(active.id, reloadIfModeChanged = true)
        }
        showSnackbar(if (enabled) "JavaScript enabled on $normalizedHost" else "JavaScript disabled on $normalizedHost")
    }) { it.copy(javascriptEnabled = enabled) }
}

internal fun BrowserViewModel.setSiteCookiesEnabledImpl(host: String, enabled: Boolean) {
    val normalizedHost = OmniboxEngine.normalizeHost(host)
    if (normalizedHost.isBlank()) return
    mutateSiteOverride(normalizedHost, onUpdated = {
        val active = _uiState.value.activeTab
        if (active != null && OmniboxEngine.normalizeHost(active.displayHost) == normalizedHost) {
            applyResolvedSettingsToTab(active.id, reloadIfModeChanged = true)
        }
        showSnackbar(if (enabled) "Cookies enabled on $normalizedHost" else "Cookies blocked on $normalizedHost")
    }) { it.copy(cookiesEnabled = enabled) }
}

internal fun BrowserViewModel.setSiteHttpsBypassImpl(host: String, bypass: Boolean) {
    mutateSiteOverride(host) { it.copy(httpsOnlyBypass = bypass) }
}

internal fun BrowserViewModel.setSiteCustomUserAgentImpl(host: String, userAgent: String?) {
    val normalizedHost = OmniboxEngine.normalizeHost(host)
    if (normalizedHost.isBlank()) return
    val trimmed = userAgent?.trim()
    if (!trimmed.isNullOrEmpty() && trimmed.any { it !in '\u0020'..'\u007E' }) {
        showSnackbar("User-Agent must use standard printable ASCII characters")
        return
    }
    val normalizedUa = trimmed?.takeIf { it.isNotEmpty() }
    mutateSiteOverride(normalizedHost, onUpdated = {
        val active = _uiState.value.activeTab
        if (active != null && OmniboxEngine.normalizeHost(active.displayHost) == normalizedHost) {
            applyResolvedSettingsToTab(active.id, reloadIfModeChanged = true)
        }
        showSnackbar(if (normalizedUa != null) "Custom User-Agent applied for $normalizedHost" else "Default User-Agent restored")
    }) { it.copy(customUserAgent = normalizedUa) }
}

internal fun BrowserViewModel.beginFilterUpdate() {
    val count = filterUpdateInFlight.incrementAndGet()
    if (count == 1) {
        _uiState.update { it.copy(isUpdatingFilterLists = true) }
    }
}

internal fun BrowserViewModel.endFilterUpdate() {
    val count = filterUpdateInFlight.decrementAndGet().coerceAtLeast(0)
    if (count == 0) {
        _uiState.update { it.copy(isUpdatingFilterLists = false) }
    }
}

// Filter lists actions
internal fun BrowserViewModel.updateAllFilterListsImpl() {
    viewModelScope.launch {
        beginFilterUpdate()
        try {
            val updated = app.filterListRepository.updateAllEnabled()
            pool.clearAllDocumentStartScripts()
            showSnackbar("Synced $updated filter lists")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            showSnackbar("Filter update failed: ${e.message ?: "error"}")
        } finally {
            endFilterUpdate()
        }
    }
}

internal fun BrowserViewModel.toggleFilterListImpl(id: String, enabled: Boolean) {
    viewModelScope.launch {
        beginFilterUpdate()
        try {
            val result = app.filterListRepository.toggleList(id, enabled)
            result.onFailure { err ->
                showSnackbar("Filter list update failed: ${err.message ?: "error"}")
            }
            if (result.getOrNull() != null || result.isFailure) {
                app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
            }
            pool.clearAllDocumentStartScripts()
        } finally {
            endFilterUpdate()
        }
    }
}

internal fun BrowserViewModel.addCustomFilterListImpl(name: String, url: String) {
    viewModelScope.launch {
        beginFilterUpdate()
        try {
            val result = app.filterListRepository.addCustomList(name, url)
            result.onSuccess { entity ->
                app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
                pool.clearAllDocumentStartScripts()
                showSnackbar("Added ${entity.name} (${entity.ruleCount} rules)")
            }.onFailure { err ->
                showSnackbar("Could not add list: ${err.message ?: "error"}")
            }
        } finally {
            endFilterUpdate()
        }
    }
}

internal fun BrowserViewModel.deleteCustomFilterListImpl(id: String) {
    viewModelScope.launch {
        app.filterListRepository.deleteCustomList(id)
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        pool.clearAllDocumentStartScripts()
        showSnackbar("Removed filter list")
    }
}

// Element Zapper actions
internal fun BrowserViewModel.startElementZapperImpl(accentHex: String = "#E86A17") {
    val active = _uiState.value.activeTab ?: return
    if (active.isStartPage) {
        showSnackbar("Open a webpage to use Element Zapper")
        return
    }
    val siteOverride = effectiveSiteOverride(active.displayHost, active.isPrivate)
    if (siteOverride?.javascriptEnabled == false) {
        showSnackbar("Enable JavaScript for this site to use Element Zapper")
        return
    }
    val session = pool.getExisting(active.id) ?: return
    _uiState.update {
        it.copy(
            isFoldedSidebarOpen = false,
            isShieldSheetOpen = false,
            isSiteRulesOpen = false,
            activeOverlay = BrowserOverlay.NONE,
            overlayBackStack = emptyList(),
            zapper = ZapperUiState(isActive = true)
        )
    }
    session.evaluateInIsolatedWorldOrPage(
        script = app.zapperController.buildStartScript(
            accentHex = accentHex,
            bridgeToken = session.tokens.zapperToken,
            runtimeKey = session.tokens.zapperKey
        ),
        isStart = true
    )
}

internal fun BrowserViewModel.stopElementZapperImpl() {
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

internal fun BrowserViewModel.adjustZapperScopeImpl(delta: Int) {
    val activeId = _uiState.value.activeTabId ?: return
    pool.getExisting(activeId)?.let { session ->
        session.evaluateInIsolatedWorldOrPage(app.zapperController.buildAdjustScopeScript(delta, session.tokens.zapperKey))
    }
}

internal fun BrowserViewModel.setZapperScopeDepthImpl(depth: Int) {
    val activeId = _uiState.value.activeTabId ?: return
    pool.getExisting(activeId)?.let { session ->
        session.evaluateInIsolatedWorldOrPage(app.zapperController.buildSetScopeScript(depth, session.tokens.zapperKey))
    }
}

internal fun BrowserViewModel.setZapperPreviewImpl(enabled: Boolean) {
    val current = _uiState.value
    if (!current.zapper.isActive || current.zapper.selectedSelector == null) return
    val activeId = current.activeTabId ?: return
    _uiState.update { state ->
        state.copy(zapper = state.zapper.copy(isPreviewing = enabled))
    }
    pool.getExisting(activeId)?.let { session ->
        session.evaluateInIsolatedWorldOrPage(
            app.zapperController.buildSetPreviewScript(enabled, session.tokens.zapperKey)
        )
    }
}

internal fun BrowserViewModel.zapSelectedElementOnceImpl() {
    val activeId = _uiState.value.activeTabId ?: return
    pool.getExisting(activeId)?.let { session ->
        session.evaluateInIsolatedWorldOrPage(app.zapperController.buildZapOnceScript(session.tokens.zapperKey))
    }
}

internal fun BrowserViewModel.undoZapperTemporaryZapImpl() {
    val activeId = _uiState.value.activeTabId ?: return
    pool.getExisting(activeId)?.let { session ->
        session.evaluateInIsolatedWorldOrPage(app.zapperController.buildUndoLastZapScript(session.tokens.zapperKey))
    }
}

internal fun BrowserViewModel.blockSelectedElementPermanentlyImpl() {
    val activeId = _uiState.value.activeTabId ?: return
    pool.getExisting(activeId)?.let { session ->
        session.evaluateInIsolatedWorldOrPage(app.zapperController.buildConfirmBlockPermanentScript(session.tokens.zapperKey))
    }
}

internal fun BrowserViewModel.toggleZappedRuleImpl(id: String, enabled: Boolean) {
    viewModelScope.launch {
        val current = _zappedRules.value.firstOrNull { it.id == id } ?: return@launch
        db.zappedRuleDao().upsert(current.copy(enabled = enabled))
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        pool.clearAllDocumentStartScripts()
        refreshZappedCssForHost(current.host)
    }
}

internal fun BrowserViewModel.deleteZappedRuleImpl(id: String) {
    val privateEntry = _uiState.value.privateZappedRules.entries
        .firstOrNull { (_, list) -> list.any { it.id == id } }
    if (privateEntry != null) {
        val host = privateEntry.key
        val remaining = privateEntry.value.filterNot { it.id == id }
        _uiState.update { state ->
            val updatedMap = if (remaining.isEmpty()) {
                state.privateZappedRules - host
            } else {
                state.privateZappedRules + (host to remaining)
            }
            state.copy(privateZappedRules = updatedMap)
        }
        pool.clearAllDocumentStartScripts()
        viewModelScope.launch { refreshZappedCssForHost(host, isPrivateOnly = true) }
        return
    }
    // Prevent Private Mode Site Rules sheet from silently deleting persistent normal-mode Room rules
    if (_uiState.value.activeOverlay == BrowserOverlay.NONE &&
        (_uiState.value.activeTab?.isPrivate ?: _uiState.value.isPrivateView)
    ) {
        showSnackbar("Manage saved normal-mode zaps from Settings or a normal tab")
        return
    }
    viewModelScope.launch {
        val host = _zappedRules.value.firstOrNull { it.id == id }?.host
        db.zappedRuleDao().deleteById(id)
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        pool.clearAllDocumentStartScripts()
        if (host != null) {
            refreshZappedCssForHost(host)
        }
    }
}

internal fun BrowserViewModel.clearZappedRulesForHostImpl(host: String) {
    viewModelScope.launch {
        db.zappedRuleDao().deleteByHost(host)
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        pool.clearAllDocumentStartScripts()
        refreshZappedCssForHost(host)
        showSnackbar("Cleared zapped rules for $host")
    }
}

internal suspend fun BrowserViewModel.refreshZappedCssForHost(host: String, isPrivateOnly: Boolean = false) {
    val normalizedHost = OmniboxEngine.normalizeHost(host)
    val enabledRules = withContext(Dispatchers.IO) {
        db.zappedRuleDao().getEnabledForHost(normalizedHost)
    }
    val privateRules = _uiState.value.privateZappedRules[normalizedHost].orEmpty().filter { it.enabled }
    val normalScript = if (!isPrivateOnly) app.zapperController.buildApplyZappedCssScript(enabledRules) else ""
    val privateScript = app.zapperController.buildApplyZappedCssScript(enabledRules + privateRules)
    withContext(Dispatchers.Main) {
        _uiState.value.tabs
            .filter {
                (!isPrivateOnly || it.isPrivate) &&
                    OmniboxEngine.normalizeHost(it.displayHost) == normalizedHost
            }
            .forEach { tab ->
                pool.getExisting(tab.id)?.evaluateJavascript(
                    if (tab.isPrivate) privateScript else normalScript
                )
            }
    }
}

// Userscripts actions
internal fun BrowserViewModel.toggleUserscriptImpl(id: String, enabled: Boolean) {
    viewModelScope.launch {
        app.userscriptRepository.setEnabled(id, enabled)
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        pool.clearAllDocumentStartScripts()
    }
}

internal fun BrowserViewModel.installUserscriptFromUrlImpl(url: String) {
    viewModelScope.launch {
        val result = app.userscriptRepository.installFromUrl(url)
        result.onSuccess { script ->
            app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
            pool.clearAllDocumentStartScripts()
            val unsupported = UserscriptParser.parse(script.code, script.name).unsupportedDirectives
            val suffix = if (unsupported.isNotEmpty()) {
                " (note: ${unsupported.joinToString(", ")} not supported)"
            } else {
                ""
            }
            showSnackbar("Installed userscript ${script.name}$suffix")
        }.onFailure { err ->
            showSnackbar("Userscript install failed: ${err.message ?: "error"}")
        }
    }
}

internal fun BrowserViewModel.installUserscriptFromCodeImpl(code: String, fallbackName: String = "Custom Userscript") {
    viewModelScope.launch {
        val result = app.userscriptRepository.installFromCode(code, fallbackName)
        result.onSuccess { script ->
            app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
            pool.clearAllDocumentStartScripts()
            val unsupported = UserscriptParser.parse(script.code, script.name).unsupportedDirectives
            val suffix = if (unsupported.isNotEmpty()) {
                " (note: ${unsupported.joinToString(", ")} not supported)"
            } else {
                ""
            }
            showSnackbar("Installed userscript ${script.name}$suffix")
        }.onFailure { err ->
            showSnackbar("Could not install userscript: ${err.message ?: "error"}")
        }
    }
}

internal fun BrowserViewModel.saveUserscriptCodeImpl(existingId: String?, code: String) {
    viewModelScope.launch {
        val result = if (existingId != null) {
            app.userscriptRepository.updateCode(existingId, code)
        } else {
            app.userscriptRepository.installFromCode(code)
        }
        result.onSuccess { script ->
            app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
            pool.clearAllDocumentStartScripts()
            val unsupported = UserscriptParser.parse(script.code, script.name).unsupportedDirectives
            val suffix = if (unsupported.isNotEmpty()) {
                " (note: ${unsupported.joinToString(", ")} not supported)"
            } else {
                ""
            }
            showSnackbar("Saved ${script.name}$suffix")
        }.onFailure { err ->
            showSnackbar("Save failed: ${err.message ?: "error"}")
        }
    }
}

internal suspend fun BrowserViewModel.loadUserscriptCodeImpl(id: String): String? = withContext(Dispatchers.IO) {
    app.userscriptRepository.getScriptById(id)?.code
}

internal fun BrowserViewModel.deleteUserscriptImpl(id: String) {
    viewModelScope.launch {
        app.userscriptRepository.deleteScript(id)
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        synchronized(privateUserscriptStorageLock) {
            privateUserscriptStorage.remove(id)
            privateDeletedUserscriptKeys.remove(id)
        }
        pool.clearAllDocumentStartScripts()
        showSnackbar("Deleted userscript")
    }
}

internal fun BrowserViewModel.triggerImportUserscriptFileImpl() {
    onImportUserscriptFileBridge?.invoke()
}

// Reader Mode actions
internal fun BrowserViewModel.openReaderModeImpl() {
    stopActiveZapperIfRunning()
    val active = _uiState.value.activeTab ?: return
    if (active.isStartPage) {
        showSnackbar("Open an article to enter Reader Mode")
        return
    }
    val siteOverride = effectiveSiteOverride(active.displayHost, active.isPrivate)
    if (siteOverride?.javascriptEnabled == false) {
        showSnackbar("Enable JavaScript in Site Rules to use Reader Mode")
        return
    }
    val session = pool.getExisting(active.id) ?: return
    if (session.isDestroyed) return
    val expectedTabId = active.id
    val expectedUrl = active.url
    val expectedOrigin = ScriptInjector.extractOrigin(expectedUrl)
    val readerKey = session.tokens.readerKey
    val readerKeyLit = viewModelJson.encodeToString(readerKey)
    val requestId = readerRequestCounter.incrementAndGet()
    readerExtractJob?.cancel()
    readerExtractJob = null
    _uiState.update {
        it.copy(
            isFoldedSidebarOpen = false,
            activeOverlay = BrowserOverlay.NONE,
            overlayBackStack = emptyList(),
            isReaderLoading = true
        )
    }

    fun handleExtracted(rawResult: String?) {
        if (readerRequestCounter.get() != requestId || !_uiState.value.isReaderLoading) {
            return
        }
        readerExtractJob?.cancel()
        readerExtractJob = viewModelScope.launch(Dispatchers.Default) {
            val article = app.readerExtractor.parseExtractionResult(rawResult)
            withContext(Dispatchers.Main) {
                if (readerRequestCounter.get() != requestId) return@withContext
                val liveActive = _uiState.value.activeTab
                if (liveActive == null || liveActive.id != expectedTabId || liveActive.url != expectedUrl) {
                    _uiState.update { it.copy(isReaderLoading = false) }
                    return@withContext
                }
                _uiState.update { state ->
                    if (article != null) {
                        state.copy(readerArticle = article, isReaderLoading = false)
                    } else {
                        state.copy(
                            isReaderLoading = false,
                            snackbarMessage = "Reader view unavailable for this page",
                            snackbarId = snackbarCounter.incrementAndGet(),
                            recentlyClosedTab = null,
                            recentlyAutoClearedTabs = null
                        )
                    }
                }
            }
        }
    }

    // Fast-path when Readability + bridge are already attached under session runtimeKey
    session.evaluateJavascript(
        "Object.prototype.hasOwnProperty.call(window, $readerKeyLit)"
    ) { loaded ->
        if (readerRequestCounter.get() != requestId) return@evaluateJavascript
        val nowOrigin = ScriptInjector.extractOrigin(session.webView.url.orEmpty())
        if (session.isDestroyed || (expectedOrigin != null && nowOrigin != null && nowOrigin != expectedOrigin)) {
            _uiState.update { it.copy(isReaderLoading = false) }
            return@evaluateJavascript
        }
        val script = if (loaded?.trim().equals("true", ignoreCase = true)) {
            app.readerExtractor.buildFastExtractScript(readerKey)
        } else {
            app.readerExtractor.buildExtractScript(readerKey)
        }
        if (session.isDestroyed) {
            _uiState.update { it.copy(isReaderLoading = false) }
            return@evaluateJavascript
        }
        session.evaluateJavascript(script) { rawResult ->
            if (readerRequestCounter.get() != requestId) return@evaluateJavascript
            handleExtracted(rawResult)
        }
    }
}

internal fun BrowserViewModel.cancelReaderLoadingImpl() {
    readerRequestCounter.incrementAndGet()
    readerExtractJob?.cancel()
    readerExtractJob = null
    _uiState.update { it.copy(isReaderLoading = false) }
}

internal fun BrowserViewModel.closeReaderModeImpl() {
    readerRequestCounter.incrementAndGet()
    readerExtractJob?.cancel()
    readerExtractJob = null
    _uiState.update { it.copy(readerArticle = null, isReaderLoading = false) }
}

internal fun BrowserViewModel.toggleBookmarkForActiveTabImpl() {
    val active = _uiState.value.activeTab ?: return
    if (active.isStartPage) return
    val canonicalUrl = OmniboxEngine.canonicalizeUrlSchemeAndHost(active.url)
    viewModelScope.launch {
        val existingAll = (db.bookmarkDao().findAllByUrl(canonicalUrl) +
            if (canonicalUrl != active.url) db.bookmarkDao().findAllByUrl(active.url) else emptyList())
            .distinctBy { it.id }
        if (existingAll.isNotEmpty()) {
            db.bookmarkDao().deleteByIds(existingAll.map { it.id })
            existingAll.forEach { entity ->
                app.mozillaSyncCoordinator.mirrorBookmarkDeleted(entity)
            }
            showSnackbar("Removed bookmark")
        } else {
            val entity = BookmarkEntity(
                id = UUID.randomUUID().toString(),
                title = active.title.ifBlank { active.displayHost },
                url = canonicalUrl
            )
            db.bookmarkDao().upsert(entity)
            app.mozillaSyncCoordinator.mirrorBookmarkAdded(entity)
            showSnackbar("Bookmarked ${active.title}")
        }
    }
}

internal fun BrowserViewModel.deleteBookmarkImpl(id: String) {
    viewModelScope.launch {
        val existing = db.bookmarkDao().findById(id)
            ?: _bookmarks.value.firstOrNull { it.id == id }
        db.bookmarkDao().deleteById(id)
        if (existing != null) {
            app.mozillaSyncCoordinator.mirrorBookmarkDeleted(existing)
        }
    }
}

internal fun BrowserViewModel.clearHistoryImpl() {
    lastRecordedHistoryUrlByTab.clear()
    lastRecordedHistoryTitleByTab.clear()
    viewModelScope.launch {
        db.historyDao().clearAll()
        app.mozillaSyncCoordinator.mirrorHistoryCleared()
        showSnackbar("Browsing history cleared")
    }
}

internal fun BrowserViewModel.deleteHistoryEntryImpl(url: String) {
    lastRecordedHistoryUrlByTab.entries.removeIf { it.value == url }
    viewModelScope.launch {
        db.historyDao().deleteByUrl(url)
        app.mozillaSyncCoordinator.mirrorHistoryDeleted(url)
    }
}

internal fun BrowserViewModel.clearBrowsingDataImpl(
    clearHistory: Boolean,
    clearCookiesAndSiteData: Boolean,
    clearCache: Boolean
) {
    if (!clearHistory && !clearCookiesAndSiteData && !clearCache) return
    if (clearHistory) {
        lastRecordedHistoryUrlByTab.clear()
        lastRecordedHistoryTitleByTab.clear()
    }
    if (clearHistory || clearCache) {
        clearGlobalReaderImageCache()
    }
    if (clearCache) {
        _thumbnails.update { TabThumbnailsSnapshot() }
    }
    viewModelScope.launch {
        if (clearHistory) {
            db.historyDao().clearAll()
            app.mozillaSyncCoordinator.mirrorHistoryCleared()
        }
        if (clearHistory || clearCache) {
            app.faviconRepository.clearFaviconCache()
        }
        pool.clearProfilesData(
            clearHistory = clearHistory,
            clearCookiesAndSiteData = clearCookiesAndSiteData,
            clearCache = clearCache
        )
        val clearedParts = buildList {
            if (clearHistory) add("history")
            if (clearCookiesAndSiteData) add("cookies & site data")
            if (clearCache) add("cache")
        }
        val summary = when (clearedParts.size) {
            1 -> clearedParts.first()
            2 -> "${clearedParts[0]} and ${clearedParts[1]}"
            else -> "${clearedParts[0]}, ${clearedParts[1]}, and ${clearedParts[2]}"
        }
        showSnackbar("Cleared $summary")
    }
}

internal fun BrowserViewModel.openFindInPageImpl() {
    _uiState.update {
        it.copy(
            isFoldedSidebarOpen = false,
            activeOverlay = BrowserOverlay.NONE,
            overlayBackStack = emptyList(),
            findInPage = FindInPageState(visible = true)
        )
    }
}

internal fun BrowserViewModel.updateFindInPageQueryImpl(query: String) {
    _uiState.update { state ->
        state.copy(findInPage = state.findInPage.copy(query = query))
    }
    val activeId = _uiState.value.activeTabId ?: return
    pool.getExisting(activeId)?.findAllAsync(query)
}

internal fun BrowserViewModel.findNextMatchImpl(forward: Boolean) {
    val activeId = _uiState.value.activeTabId ?: return
    pool.getExisting(activeId)?.findNext(forward)
}

internal fun BrowserViewModel.closeFindInPageImpl() {
    val activeId = _uiState.value.activeTabId
    if (activeId != null) {
        pool.getExisting(activeId)?.clearFindMatches()
    }
    _uiState.update { it.copy(findInPage = FindInPageState()) }
}

internal fun BrowserViewModel.getCleanSharePayloadImpl(rawUrl: String? = null): Pair<String, Int>? {
    val url = rawUrl ?: _uiState.value.activeTab?.url ?: return null
    if (url == OmniboxEngine.NEW_TAB_URL) return null
    val sanitized = CleanUrlSanitizer.sanitize(url)
    return sanitized.url to sanitized.strippedCount
}

internal fun BrowserViewModel.dismissContextMenuImpl() {
    _uiState.update { it.copy(contextMenuHit = null) }
}

internal fun BrowserViewModel.openActiveTabInExternalAppImpl(intent: Intent, appLabel: String) {
    setOverlay(BrowserOverlay.NONE)
    val launched = onLaunchExternalIntentBridge?.invoke(intent) ?: false
    if (!launched) {
        showSnackbar("Could not open in $appLabel")
    }
}

internal sealed interface ExternalAppPromptResolution {
    data object None : ExternalAppPromptResolution
    data class CloseExternalTab(val tabId: String) : ExternalAppPromptResolution
    data class LoadFallback(val targetTabId: String, val fallbackUrl: String) : ExternalAppPromptResolution
    data class ShowLaunchFailed(val appLabel: String) : ExternalAppPromptResolution
}

internal fun resolveExternalAppPromptAction(
    openNative: Boolean,
    launched: Boolean,
    closeTabOnLaunch: Boolean,
    targetTabId: String,
    targetTabOpenedFromExternalApp: Boolean,
    fallbackUrl: String?,
    appLabel: String
): ExternalAppPromptResolution {
    val cleanFallback = fallbackUrl?.takeIf { it.isNotBlank() }
    return if (openNative) {
        when {
            launched && closeTabOnLaunch && targetTabId.isNotBlank() && targetTabOpenedFromExternalApp ->
                ExternalAppPromptResolution.CloseExternalTab(targetTabId)
            launched -> ExternalAppPromptResolution.None
            cleanFallback != null -> ExternalAppPromptResolution.LoadFallback(targetTabId, cleanFallback)
            else -> ExternalAppPromptResolution.ShowLaunchFailed(appLabel)
        }
    } else if (cleanFallback != null) {
        ExternalAppPromptResolution.LoadFallback(targetTabId, cleanFallback)
    } else {
        ExternalAppPromptResolution.None
    }
}

internal fun BrowserViewModel.resolveExternalAppPromptImpl(openNative: Boolean) {
    val prompt = _uiState.value.externalAppPrompt ?: return
    _uiState.update { it.copy(externalAppPrompt = null) }
    val targetTabId = prompt.tabId.ifBlank { _uiState.value.activeTabId.orEmpty() }
    val launched = if (openNative) {
        onLaunchExternalIntentBridge?.invoke(prompt.launchIntent) ?: false
    } else {
        false
    }
    val targetTabOpenedFromExternalApp = targetTabId.isNotBlank() &&
        _uiState.value.tabs.firstOrNull { it.id == targetTabId }?.openedFromExternalApp == true

    when (
        val action = resolveExternalAppPromptAction(
            openNative = openNative,
            launched = launched,
            closeTabOnLaunch = prompt.closeTabOnLaunch,
            targetTabId = targetTabId,
            targetTabOpenedFromExternalApp = targetTabOpenedFromExternalApp,
            fallbackUrl = prompt.fallbackUrl,
            appLabel = prompt.appLabel
        )
    ) {
        ExternalAppPromptResolution.None -> Unit
        is ExternalAppPromptResolution.CloseExternalTab -> {
            closeTabInternal(
                tabId = action.tabId,
                allowDeletingPinned = false,
                showClosedSnackbar = false
            )
        }
        is ExternalAppPromptResolution.LoadFallback -> {
            action.targetTabId.takeIf { it.isNotBlank() }?.let {
                pool.getExisting(it)?.webViewClient?.allowNextLoadInApp(action.fallbackUrl)
            }
            navigateActiveTab(action.fallbackUrl)
        }
        is ExternalAppPromptResolution.ShowLaunchFailed -> {
            showSnackbar("Could not open in ${action.appLabel}")
        }
    }
}

internal fun BrowserViewModel.resolveHttpsErrorPromptImpl(allowHttpForSite: Boolean) {
    val prompt = _uiState.value.httpsErrorPrompt ?: return
    _uiState.update { it.copy(httpsErrorPrompt = null) }
    if (allowHttpForSite) {
        mutateSiteOverride(prompt.host) { it.copy(httpsOnlyBypass = true) }
        navigateActiveTab(prompt.originalHttpUrl)
    } else {
        val snapshot = _uiState.value
        val active = snapshot.activeTab
        if (active != null && snapshot.canActiveTabGoBack) {
            goBack()
        } else if (active != null) {
            navigateActiveTab(OmniboxEngine.NEW_TAB_URL)
        }
    }
}

internal fun BrowserViewModel.resolveSslErrorPromptImpl(proceedAnyway: Boolean) {
    val prompt = _uiState.value.sslErrorPrompt ?: return
    _uiState.update { it.copy(sslErrorPrompt = null) }
    if (proceedAnyway) {
        pool.getExisting(prompt.tabId)?.webViewClient?.approveSslErrorForSession(prompt.host, prompt.primaryError)
        runCatching { prompt.handler.proceed() }
    } else {
        runCatching { prompt.handler.cancel() }
        val snapshot = _uiState.value
        val active = snapshot.activeTab
        if (active != null && active.id == prompt.tabId) {
            if (snapshot.canActiveTabGoBack) {
                goBack()
            } else {
                navigateActiveTab(OmniboxEngine.NEW_TAB_URL)
            }
        }
    }
}

internal fun BrowserViewModel.cancelTabSecurityPrompts(
    tabIds: Set<String>? = null,
    clearAll: Boolean = false
) {
    val state = _uiState.value
    val matchesTab: (String) -> Boolean = { id ->
        clearAll || (tabIds != null && id in tabIds)
    }
    state.permissionPrompt?.takeIf { matchesTab(it.tabId) }?.let(::denyPromptSilently)
    state.sslErrorPrompt?.takeIf { matchesTab(it.tabId) }?.let { runCatching { it.handler.cancel() } }
    state.httpAuthPrompt?.takeIf { matchesTab(it.tabId) }?.let { runCatching { it.handler.cancel() } }
    state.jsDialogPrompt?.takeIf { matchesTab(it.tabId) }?.dismissSilently()
    _uiState.update { current ->
        current.copy(
            externalAppPrompt = if (current.externalAppPrompt?.let { matchesTab(it.tabId) } == true) null else current.externalAppPrompt,
            httpsErrorPrompt = if (current.httpsErrorPrompt?.let { matchesTab(it.tabId) } == true) null else current.httpsErrorPrompt,
            permissionPrompt = if (current.permissionPrompt?.let { matchesTab(it.tabId) } == true) null else current.permissionPrompt,
            sslErrorPrompt = if (current.sslErrorPrompt?.let { matchesTab(it.tabId) } == true) null else current.sslErrorPrompt,
            httpAuthPrompt = if (current.httpAuthPrompt?.let { matchesTab(it.tabId) } == true) null else current.httpAuthPrompt,
            jsDialogPrompt = if (current.jsDialogPrompt?.let { matchesTab(it.tabId) } == true) null else current.jsDialogPrompt
        )
    }
}

internal fun BrowserViewModel.resolveHttpAuthPromptImpl(username: String?, password: String?) {
    val prompt = _uiState.value.httpAuthPrompt ?: return
    _uiState.update { it.copy(httpAuthPrompt = null) }
    if (username != null && password != null) {
        runCatching { prompt.handler.proceed(username, password) }
    } else {
        runCatching { prompt.handler.cancel() }
    }
}

internal fun BrowserViewModel.resolveJsDialogPromptImpl(
    confirm: Boolean,
    inputText: String?,
    suppressFutureDialogs: Boolean
) {
    val prompt = _uiState.value.jsDialogPrompt ?: return
    _uiState.update { it.copy(jsDialogPrompt = null) }
    if (suppressFutureDialogs && prompt.origin.isNotBlank()) {
        pool.getExisting(prompt.tabId)?.chromeClient?.suppressJsDialogsForOrigin(prompt.origin)
    }
    if (confirm) {
        if (prompt.promptResult != null) {
            runCatching { prompt.promptResult.confirm(inputText.orEmpty()) }
        } else {
            runCatching { prompt.result?.confirm() }
        }
    } else {
        runCatching {
            prompt.promptResult?.cancel()
            prompt.result?.cancel()
        }
    }
}

internal fun BrowserViewModel.resolvePermissionPromptImpl(allow: Boolean, rememberForSite: Boolean) {
    val prompt = _uiState.value.permissionPrompt ?: return
    _uiState.update { it.copy(permissionPrompt = null) }

    if (allow) {
        grantPermissionWithRuntimeCheck(prompt, rememberForSite)
    } else {
        denyPromptSilently(prompt)
        if (rememberForSite && prompt.host.isNotBlank()) {
            persistSitePermission(prompt, allow = false)
        }
    }
}

internal fun BrowserViewModel.denyPromptSilently(prompt: SitePermissionPrompt) {
    runCatching {
        if (prompt.isGeolocation) {
            prompt.geoCallback?.invoke(prompt.geoOrigin, false, false)
        } else {
            prompt.webRequest?.deny()
        }
    }
}

internal fun BrowserViewModel.requiredAndroidPermissionsFor(prompt: SitePermissionPrompt): List<String> {
    if (prompt.isGeolocation) {
        return listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    return buildList {
        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in prompt.resources) {
            add(Manifest.permission.CAMERA)
        }
        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in prompt.resources) {
            add(Manifest.permission.RECORD_AUDIO)
        }
    }
}

internal fun BrowserViewModel.grantPermissionWithRuntimeCheck(prompt: SitePermissionPrompt, rememberForSite: Boolean) {
    val needed = requiredAndroidPermissionsFor(prompt)
    if (needed.isEmpty()) {
        applyWebGrant(prompt, rememberForSite)
        return
    }
    val bridge = onRequestAndroidPermissionsBridge
    if (bridge == null) {
        denyPromptSilently(prompt)
        return
    }
    bridge.invoke(needed) { grantMap ->
        val allGranted = if (prompt.isGeolocation) {
            grantMap[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                grantMap[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        } else {
            needed.all { grantMap[it] == true }
        }
        if (allGranted) {
            applyWebGrant(prompt, rememberForSite)
        } else {
            denyPromptSilently(prompt)
            showSnackbar("Android system permission required for ${prompt.host}")
        }
    }
}

internal fun BrowserViewModel.applyWebGrant(prompt: SitePermissionPrompt, rememberForSite: Boolean) {
    runCatching {
        if (prompt.isGeolocation) {
            prompt.geoCallback?.invoke(prompt.geoOrigin, true, rememberForSite)
        } else {
            prompt.webRequest?.grant(prompt.resources.toTypedArray())
        }
    }
    if (rememberForSite && prompt.host.isNotBlank()) {
        persistSitePermission(prompt, allow = true)
    }
}

internal fun BrowserViewModel.persistSitePermission(prompt: SitePermissionPrompt, allow: Boolean) {
    mutateSiteOverride(prompt.host) { current ->
        var entity = current
        if (prompt.isGeolocation) {
            entity = entity.copy(allowLocation = allow)
        } else {
            prompt.resources.forEach { res ->
                entity = when (res) {
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> entity.copy(allowCamera = allow)
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> entity.copy(allowMic = allow)
                    PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> entity.copy(allowProtectedMedia = allow)
                    else -> entity
                }
            }
        }
        entity
    }
}

internal fun BrowserViewModel.maybeRequestNotificationPermissionOnce() {
    if (hasAskedNotificationPermission || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    hasAskedNotificationPermission = true
    onRequestAndroidPermissionsBridge?.invoke(listOf(Manifest.permission.POST_NOTIFICATIONS)) { }
}

internal fun BrowserViewModel.resetSiteOverrideImpl(host: String, forcePersistent: Boolean = false) {
    val normalizedHost = OmniboxEngine.normalizeHost(host)
    val isPrivate = !forcePersistent && (_uiState.value.activeTab?.isPrivate ?: _uiState.value.isPrivateView)
    val prevOverride = effectiveSiteOverride(normalizedHost, isPrivate)
    val hadAdblockDisabled = prevOverride?.adblockDisabled == true
    if (isPrivate) {
        // If persistent Room overrides exist for this host, store a clean default entry in
        // privateSiteOverrides to shadow them for this private session instead of falling back.
        _uiState.update { state ->
            val nextPrivate = if (normalizedHost in state.siteOverrides) {
                state.privateSiteOverrides + (normalizedHost to SiteOverrideEntity(host = normalizedHost))
            } else {
                state.privateSiteOverrides - normalizedHost
            }
            state.copy(privateSiteOverrides = nextPrivate)
        }
        _uiState.value.tabs
            .filter { it.isPrivate && OmniboxEngine.normalizeHost(it.displayHost) == normalizedHost }
            .forEach { matching ->
                updateTab(matching.id) { it.copy(siteModeOverride = null) }
            }
        pool.clearAllDocumentStartScripts()
        syncGlobalPrepaintDarkScripts()
        val active = _uiState.value.activeTab
        pool.markAllBackgroundWebDarkDirty(active?.id)
        if (active != null && OmniboxEngine.normalizeHost(active.displayHost) == normalizedHost) {
            val reloaded = applyResolvedSettingsToTab(active.id, reloadIfModeChanged = true)
            if (hadAdblockDisabled && !reloaded) {
                reloadActiveTabIfHost(normalizedHost)
            }
        }
        showSnackbar("Reset site overrides for $normalizedHost")
        return
    }
    _uiState.update { it.copy(siteOverrides = it.siteOverrides - normalizedHost) }
    val writeGen = siteOverrideWrites.beginWrite()
    viewModelScope.launch {
        siteOverrideWrites.runSerializedWrite(
            generation = writeGen,
            writeToDb = {
                db.siteOverrideDao().deleteByHost(host)
                if (normalizedHost != host) {
                    db.siteOverrideDao().deleteByHost(normalizedHost)
                }
            },
            readSettledFromDb = {
                db.siteOverrideDao().getAll()
                    .associateBy { o -> OmniboxEngine.normalizeHost(o.host) }
            },
            onSettled = { settled ->
                if (_uiState.value.siteOverrides != settled) {
                    _uiState.update { it.copy(siteOverrides = settled) }
                    refreshResolvedSiteModesForAllTabs(_uiState.value.activeProfile)
                }
            }
        )
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        withContext(Dispatchers.Main) {
            // Also clear any tab-level siteModeOverride on matching tabs so posture defaults resume
            _uiState.value.tabs
                .filter { !it.isPrivate && OmniboxEngine.normalizeHost(it.displayHost) == normalizedHost }
                .forEach { matching ->
                    updateTab(matching.id) { it.copy(siteModeOverride = null) }
                    _uiState.value.tabs.firstOrNull { it.id == matching.id }?.let { persistTab(it) }
                }
            pool.clearAllDocumentStartScripts()
            syncGlobalPrepaintDarkScripts()
            val active = _uiState.value.activeTab
            pool.markAllBackgroundWebDarkDirty(active?.id)
            if (active != null && OmniboxEngine.normalizeHost(active.displayHost) == normalizedHost) {
                val reloaded = applyResolvedSettingsToTab(active.id, reloadIfModeChanged = true)
                if (hadAdblockDisabled && !reloaded) {
                    reloadActiveTabIfHost(normalizedHost)
                }
            }
            if (prevOverride != null) {
                val discardedClosedIcon = _uiState.value.recentlyClosedTab?.customIcon
                val discardedAutoClearedIcons = _uiState.value.recentlyAutoClearedTabs?.allCustomIcons.orEmpty()
                _uiState.update {
                    it.copy(
                        snackbarMessage = "Reset overrides for $normalizedHost",
                        snackbarId = snackbarCounter.incrementAndGet(),
                        recentlyClosedTab = null,
                        recentlyResetSiteOverride = prevOverride,
                        recentlyAutoClearedTabs = null
                    )
                }
                cleanupUnusedCustomImage(discardedClosedIcon)
                discardedAutoClearedIcons.forEach(::cleanupUnusedCustomImage)
            } else {
                showSnackbar("Reset site overrides for $normalizedHost")
            }
        }
    }
}

internal fun BrowserViewModel.undoResetSiteOverrideImpl() {
    val restored = _uiState.value.recentlyResetSiteOverride ?: return
    val normalizedHost = OmniboxEngine.normalizeHost(restored.host)
    val normalizedEntity = restored.copy(host = normalizedHost)
    _uiState.update {
        it.copy(
            siteOverrides = it.siteOverrides + (normalizedHost to normalizedEntity),
            recentlyResetSiteOverride = null,
            snackbarMessage = null
        )
    }
    val writeGen = siteOverrideWrites.beginWrite()
    viewModelScope.launch {
        siteOverrideWrites.runSerializedWrite(
            generation = writeGen,
            writeToDb = {
                db.siteOverrideDao().upsert(normalizedEntity)
            },
            readSettledFromDb = {
                db.siteOverrideDao().getAll()
                    .associateBy { o -> OmniboxEngine.normalizeHost(o.host) }
            },
            onSettled = { settled ->
                if (_uiState.value.siteOverrides != settled) {
                    _uiState.update { it.copy(siteOverrides = settled) }
                    refreshResolvedSiteModesForAllTabs(_uiState.value.activeProfile)
                }
            }
        )
        app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
        withContext(Dispatchers.Main) {
            refreshResolvedSiteModesForAllTabs(_uiState.value.activeProfile)
            pool.clearAllDocumentStartScripts()
            syncGlobalPrepaintDarkScripts()
            val active = _uiState.value.activeTab
            pool.markAllBackgroundWebDarkDirty(active?.id)
            if (active != null && OmniboxEngine.normalizeHost(active.displayHost) == normalizedHost) {
                applyResolvedSettingsToTab(active.id, reloadIfModeChanged = true)
            }
            showSnackbar("Restored overrides for $normalizedHost")
        }
    }
}

internal fun BrowserViewModel.getActivePrintSessionImpl(): Pair<BrowserSession, String>? {
    val active = _uiState.value.activeTab ?: return null
    if (active.isStartPage) return null
    val session = pool.getExisting(active.id) ?: return null
    return session to active.title
}

// Settings mutators
