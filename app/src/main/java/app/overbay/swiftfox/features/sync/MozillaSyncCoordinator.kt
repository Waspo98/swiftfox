package app.overbay.swiftfox.features.sync

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.withTransaction
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.overbay.swiftfox.data.db.BookmarkEntity
import app.overbay.swiftfox.data.db.SwiftfoxDatabase
import app.overbay.swiftfox.data.db.ZenPinnedItemEntity
import app.overbay.swiftfox.data.prefs.PreferencesRepository
import app.overbay.swiftfox.features.adblock.FilterListRepository
import app.overbay.swiftfox.features.userscripts.UserscriptRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import mozilla.components.browser.storage.sync.PlacesBookmarksStorage
import mozilla.components.browser.storage.sync.PlacesHistoryStorage
import mozilla.components.browser.storage.sync.RemoteTabsStorage
import mozilla.components.concept.base.crash.Breadcrumb
import mozilla.components.concept.base.crash.CrashReporting
import mozilla.components.concept.sync.AccountObserver
import mozilla.components.concept.sync.AuthFlowError
import mozilla.components.concept.sync.AuthType
import mozilla.components.concept.sync.DeviceConfig
import mozilla.components.concept.sync.DeviceType
import mozilla.components.concept.sync.FxAEntryPoint
import mozilla.components.concept.sync.OAuthAccount
import mozilla.components.concept.sync.Profile
import mozilla.components.lib.fetch.okhttp.OkHttpClient as MozOkHttpClient
import mozilla.components.service.fxa.FxaAuthData
import mozilla.components.service.fxa.SyncAuthInfoCache
import mozilla.components.service.fxa.SyncConfig
import mozilla.components.service.fxa.SyncEngine
import mozilla.components.service.fxa.asSyncAuthInfo
import mozilla.components.service.fxa.manager.FxaAccountManager
import mozilla.components.service.fxa.manager.SCOPE_SYNC
import mozilla.components.service.fxa.manager.SyncEnginesStorage
import mozilla.components.service.fxa.sync.GlobalSyncableStoreProvider
import mozilla.components.service.fxa.sync.SyncReason
import mozilla.components.service.fxa.sync.SyncStatusObserver
import mozilla.components.service.fxa.toAuthType
import mozilla.components.support.AppServicesInitializer
import mozilla.components.support.base.log.Log
import mozilla.components.support.rusthttp.RustHttpConfig
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import mozilla.appservices.fxaclient.FxaConfig
import mozilla.appservices.fxaclient.FxaServer

private object SwiftfoxEntryPoint : FxAEntryPoint {
    override val entryName: String = "swiftfox-sync-settings"
}

private class NoOpCrashReporter : CrashReporting {
    override fun submitCaughtException(throwable: Throwable) =
        kotlinx.coroutines.Job().apply { complete() }

    override fun recordCrashBreadcrumb(breadcrumb: Breadcrumb) = Unit
}

class MozillaSyncCoordinator(
    internal val context: Context,
    internal val db: SwiftfoxDatabase,
    internal val prefs: PreferencesRepository,
    internal val scope: CoroutineScope,
    private val httpClientProvider: () -> OkHttpClient,
    private val filterListRepository: FilterListRepository? = null,
    private val userscriptRepository: UserscriptRepository? = null
) {
    constructor(
        context: Context,
        db: SwiftfoxDatabase,
        prefs: PreferencesRepository,
        scope: CoroutineScope,
        httpClient: OkHttpClient
    ) : this(context, db, prefs, scope, { httpClient }, null, null)

    internal val _status = MutableStateFlow(SyncStatusSnapshot())
    val status: StateFlow<SyncStatusSnapshot> = _status.asStateFlow()

    internal val _swiftfoxDataRevision = MutableStateFlow(0L)
    val swiftfoxDataRevision: StateFlow<Long> = _swiftfoxDataRevision.asStateFlow()

    internal val syncMutex = Mutex()
    private val signOutMutex = Mutex()
    internal val bookmarkMirrorMutex = Mutex()
    internal val historyMirrorMutex = Mutex()
    internal val zenMutationMutex = Mutex()
    internal val pendingDeletedBookmarkGuids: MutableSet<String> =
        java.util.concurrent.ConcurrentHashMap.newKeySet()
    internal val sync15Transport = Sync15Transport(httpClientProvider)
    internal val zenClient = Sync15SpacesClient(sync15Transport)
    internal val zenPendingOpsStore = ZenSpacesPendingOpsStore(context, sync15Transport.json)
    internal val swiftfoxClient = Sync15SwiftfoxClient(
        context = context,
        db = db,
        prefs = prefs,
        filterListRepository = filterListRepository,
        userscriptRepository = userscriptRepository,
        transport = sync15Transport
    )
    private val crashReporter = NoOpCrashReporter()
    private val initComplete = CompletableDeferred<Unit>()
    internal val authGeneration = AtomicLong(0L)
    private val syncStartedFlag = AtomicBoolean(false)
    internal val isSigningOut = AtomicBoolean(false)
    private val initialized = AtomicBoolean(false)
    internal val swiftfoxPushLock = Any()
    internal var swiftfoxPushJob: Job? = null
    internal var isSwiftfoxPushInFlight = false
    internal var swiftfoxPushRequestedAgain = false

    @Volatile
    internal var lastForegroundSyncAtMs = 0L

    @Volatile
    internal var lastKnownZenSpacesSyncEnabled = true

    @Volatile
    private var isOrchestratedSync = false

    @Volatile
    private var pendingAuthCompletion: CompletableDeferred<Result<Unit>>? = null

    @Volatile
    private var activeSyncDeferred: CompletableDeferred<Result<Unit>>? = null

    @Volatile
    internal var bookmarksStorage: PlacesBookmarksStorage? = null

    @Volatile
    internal var historyStorage: PlacesHistoryStorage? = null

    @Volatile
    internal var remoteTabsStorage: RemoteTabsStorage? = null

    @Volatile
    internal var accountManager: FxaAccountManager? = null

    private val accountObserver = object : AccountObserver {
        override fun onReady(authenticatedAccount: OAuthAccount?) {
            val mgr = accountManager
            if (authenticatedAccount != null) {
                val profile = mgr?.accountProfile()
                if (mgr?.accountNeedsReauth() == true) {
                    _status.update {
                        it.copy(
                            accountState = SyncAccountState.NeedsReauth(
                                email = profile?.email,
                                message = "Mozilla Account session expired. Please sign in again."
                            ),
                            isSyncing = false
                        )
                    }
                    SwiftfoxSyncWorker.cancel(context)
                } else {
                    updateConnectedFromProfile(profile)
                    val gen = authGeneration.get()
                    scope.launch {
                        prefs.setSyncHasConnectedAccount(true)
                        val settings = prefs.settingsFlow.first()
                        if (authGeneration.get() == gen && accountManager?.connectedAccount() != null) {
                            SwiftfoxSyncWorker.schedulePeriodic(context, settings.syncPeriodicIntervalMinutes)
                        }
                    }
                }
            } else {
                scope.launch {
                    prefs.setSyncHasConnectedAccount(false)
                }
                _status.update {
                    it.copy(accountState = SyncAccountState.SignedOut, isSyncing = false)
                }
            }
        }

        override fun onAuthenticated(account: OAuthAccount, authType: AuthType) {
            pendingAuthCompletion?.complete(Result.success(Unit))
            val gen = authGeneration.get()
            val profile = accountManager?.accountProfile()
            updateConnectedFromProfile(profile)
            scope.launch {
                prefs.setSyncHasConnectedAccount(true)
                val freshProfile = runCatching { account.getProfile(ignoreCache = false) }.getOrNull()
                if (authGeneration.get() != gen || accountManager?.connectedAccount() == null) return@launch
                if (freshProfile != null) {
                    updateConnectedFromProfile(freshProfile)
                }
                val settings = prefs.settingsFlow.first()
                if (authGeneration.get() != gen || accountManager?.connectedAccount() == null) return@launch
                SwiftfoxSyncWorker.schedulePeriodic(context, settings.syncPeriodicIntervalMinutes)
                if (authType != AuthType.Existing) {
                    // Join or run a full orchestrated sync so Room + Zen Spaces populate right away
                    syncNow(SyncReason.User)
                }
            }
        }

        override fun onProfileUpdated(profile: Profile) {
            if (accountManager?.accountNeedsReauth() == true) return
            updateConnectedFromProfile(profile)
        }

        override fun onAuthenticationProblems() {
            pendingAuthCompletion?.complete(
                Result.failure(IOException("Mozilla Account requires re-authentication"))
            )
            val prevEmail = (_status.value.accountState as? SyncAccountState.Connected)?.email
                ?: (_status.value.accountState as? SyncAccountState.NeedsReauth)?.email
                ?: accountManager?.accountProfile()?.email
            _status.update {
                it.copy(
                    accountState = SyncAccountState.NeedsReauth(
                        email = prevEmail,
                        message = "Mozilla Account session expired. Please sign in again."
                    ),
                    isSyncing = false
                )
            }
        }

        override fun onFlowError(error: AuthFlowError) {
            pendingAuthCompletion?.complete(
                Result.failure(IOException("Authentication failed (${error.name})"))
            )
            _status.update {
                it.copy(
                    accountState = if (it.accountState is SyncAccountState.Authenticating) {
                        SyncAccountState.SignedOut
                    } else {
                        it.accountState
                    },
                    lastSyncError = "Authentication failed (${error.name})",
                    isSyncing = false
                )
            }
        }

        override fun onLoggedOut() {
            pendingAuthCompletion?.complete(
                Result.failure(IOException("Mozilla Account signed out"))
            )
            zenClient.invalidateAuthCache()
            SwiftfoxSyncWorker.cancel(context)
            // During explicit signOut(), wait until local Places/Room/profile teardown finishes
            // before exposing SignedOut UI so rapid re-sign-in cannot race with cleanup.
            if (!isSigningOut.get()) {
                scope.launch { prefs.setSyncHasConnectedAccount(false) }
                _status.update {
                    SyncStatusSnapshot(
                        accountState = SyncAccountState.SignedOut,
                        isEngineAvailable = it.isEngineAvailable
                    )
                }
            }
        }
    }

    private val syncStatusObserver = object : SyncStatusObserver {
        override fun onStarted() {
            syncStartedFlag.set(true)
            _status.update { it.copy(isSyncing = true, lastSyncError = null) }
        }

        override fun onIdle() {
            if (isOrchestratedSync) {
                // WorkManagerSyncDispatcher fires onIdle() for SUCCEEDED, FAILED, AND CANCELLED
                // and for prior finished jobs — let wmMonitorJob be the sole completion authority.
                return
            }
            _status.update { it.copy(isSyncing = false) }
            // Reconcile local Room tables when FxaAccountManager finishes an automatic startup sync
            scope.launch(Dispatchers.IO) {
                reconcileFromLocalStoresIfIdle()
            }
        }

        override fun onError(error: Exception?) {
            if (isOrchestratedSync) {
                activeSyncDeferred?.complete(
                    Result.failure(error ?: IOException("Mozilla Sync encountered an error"))
                )
            } else {
                _status.update {
                    it.copy(
                        isSyncing = false,
                        lastSyncError = error?.message ?: "Sync encountered an error"
                    )
                }
            }
        }
    }

    /**
     * Checks whether Mozilla FxA state preferences exist on disk without loading JNA/megazord,
     * ensuring existing signed-in users upgrading from older versions still initialize eagerly.
     */
    fun hasPersistedAccountHint(): Boolean =
        runCatching {
            val sharedPrefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
            File(sharedPrefsDir, "mozilla_fxa_state_machine_prefs.xml").isFile
        }.getOrDefault(false)

    fun initialize() {
        if (!initialized.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                AppServicesInitializer.init(
                    AppServicesInitializer.Config(
                        crashReporting = null,
                        logLevel = Log.Priority.WARN
                    )
                )
                RustHttpConfig.setClient(lazy { MozOkHttpClient(httpClientProvider(), context) })

                val bStore = PlacesBookmarksStorage(context)
                val hStore = PlacesHistoryStorage(context, crashReporter)
                val tStore = RemoteTabsStorage(context, crashReporter)

                bookmarksStorage = bStore
                historyStorage = hStore
                remoteTabsStorage = tStore

                GlobalSyncableStoreProvider.configureStore(SyncEngine.Bookmarks to lazy { bStore })
                GlobalSyncableStoreProvider.configureStore(SyncEngine.History to lazy { hStore })
                GlobalSyncableStoreProvider.configureStore(SyncEngine.Tabs to lazy { tStore })

                val deviceName =
                    "${Build.MANUFACTURER.replaceFirstChar { it.uppercase(Locale.ROOT) }} ${Build.MODEL} (Swiftfox)"

                // FxaAccountManager.<init> registers a LiveData.observeForever() observer inside
                // WorkManagerSyncManager, which MUST execute on the Main thread.
                val mgr = withContext(Dispatchers.Main) {
                    FxaAccountManager(
                        context = context,
                        serverConfig = FxaConfig(
                            server = FxaServer.Release,
                            clientId = FENIX_CLIENT_ID,
                            redirectUri = FENIX_REDIRECT_URI
                        ),
                        deviceConfig = DeviceConfig(
                            name = deviceName,
                            type = DeviceType.MOBILE,
                            capabilities = emptySet(),
                            secureStateAtRest = true
                        ),
                        syncConfig = SyncConfig(
                            supportedEngines = setOf(
                                SyncEngine.Bookmarks,
                                SyncEngine.History,
                                SyncEngine.Tabs
                            ),
                            periodicSyncConfig = null
                        )
                    ).also { created ->
                        created.register(accountObserver)
                        created.syncStatusObserverRegistry.register(syncStatusObserver)
                    }
                }
                accountManager = mgr

                val settings = prefs.settingsFlow.first()
                lastKnownZenSpacesSyncEnabled = settings.syncZenSpacesEnabled
                if (!settings.syncZenSpacesEnabled) {
                    zenPendingOpsStore.clear()
                }
                _status.update { it.copy(lastSyncAtMs = settings.syncLastTimestampMs) }
                updateEnginePreferences(
                    bookmarks = settings.syncBookmarksEnabled,
                    history = settings.syncHistoryEnabled,
                    tabs = settings.syncTabsEnabled
                )
                runCatching { bStore.warmUp() }
                runCatching { hStore.warmUp() }
                runCatching { tStore.warmUp() }
                try {
                    mgr.start()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    _status.update {
                        it.copy(lastSyncError = "FxA init error: ${err.message}")
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _status.update {
                    it.copy(
                        isEngineAvailable = false,
                        lastSyncError = "Mozilla sync runtime unavailable: ${err.message}"
                    )
                }
            } finally {
                initComplete.complete(Unit)
            }
            scope.launch(Dispatchers.IO) {
                var lastSeenRevision = prefs.localSettingsMutationRevision.value
                prefs.localSettingsMutationRevision.collect { revision ->
                    if (revision > lastSeenRevision) {
                        lastSeenRevision = revision
                        scheduleSwiftfoxPush()
                    }
                }
            }
            scope.launch(Dispatchers.IO) {
                prefs.settingsFlow
                    .map { it.syncZenSpacesEnabled }
                    .distinctUntilChanged()
                    .collect { enabled ->
                        onZenSpacesSyncEnabledChanged(enabled)
                    }
            }
        }
    }

    internal suspend fun awaitInitialized() {
        initialize()
        if (!initComplete.isCompleted) {
            withTimeoutOrNull(15_000L) { initComplete.await() }
        }
    }

    suspend fun beginOAuthSignIn(): Result<String> = withContext(Dispatchers.IO) {
        awaitInitialized()
        // Wait for any in-flight signOut() teardown to finish before starting a new auth session
        signOutMutex.withLock {}
        try {
            val mgr = accountManager ?: error("Mozilla Sync runtime unavailable")
            _status.update { it.copy(lastSyncError = null) }
            val url = mgr.beginAuthentication(
                pairingUrl = null,
                entrypoint = SwiftfoxEntryPoint
            ) ?: error("Could not start Mozilla OAuth sign-in")
            Result.success(url)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        }
    }

    suspend fun beginPairing(rawPairingUrl: String): Result<String> = withContext(Dispatchers.IO) {
        awaitInitialized()
        signOutMutex.withLock {}
        try {
            val trimmed = rawPairingUrl.trim()
            require(isValidPairingUrl(trimmed)) { "Not a valid Mozilla pairing QR link" }

            val mgr = accountManager ?: error("Mozilla Sync runtime unavailable")
            _status.update { it.copy(lastSyncError = null) }
            val url = mgr.beginAuthentication(
                pairingUrl = trimmed,
                entrypoint = SwiftfoxEntryPoint
            ) ?: error("Could not start Firefox/Zen QR pairing")
            Result.success(url)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        }
    }

    suspend fun completeAuthRedirect(redirectUrl: String): Result<Unit> = withContext(Dispatchers.IO) {
        awaitInitialized()
        val previousState = _status.value.accountState
        _status.update { it.copy(accountState = SyncAccountState.Authenticating, lastSyncError = null) }
        val deferred = CompletableDeferred<Result<Unit>>()
        pendingAuthCompletion = deferred
        var completedSuccessfully = false
        try {
            val result = try {
                val uri = Uri.parse(redirectUrl)
                val code = uri.getQueryParameter("code")?.takeIf { it.isNotBlank() }
                    ?: error("Missing OAuth authorization code")
                val state = uri.getQueryParameter("state")?.takeIf { it.isNotBlank() }
                    ?: error("Missing OAuth state")
                val authType = uri.getQueryParameter("action").toAuthType()

                val mgr = accountManager ?: error("Mozilla Sync runtime unavailable")
                // Ensure Mozilla's SyncEnginesStorage reflects the user's pre-sign-in selections
                // immediately before finishAuthentication() triggers FxaAccountManager's FirstSync.
                val currentSettings = prefs.settingsFlow.first()
                updateEnginePreferences(
                    bookmarks = currentSettings.syncBookmarksEnabled,
                    history = currentSettings.syncHistoryEnabled,
                    tabs = currentSettings.syncTabsEnabled
                )
                onZenSpacesSyncEnabledChanged(currentSettings.syncZenSpacesEnabled)
                val ok = mgr.finishAuthentication(
                    FxaAuthData(
                        authType = authType,
                        code = code,
                        state = state
                    )
                )
                check(ok) { "Mozilla account authorization rejected" }
                val authResult = withTimeoutOrNull(20_000L) { deferred.await() }
                    ?: throw IOException("Mozilla authentication timed out")
                authResult.getOrThrow()
                completedSuccessfully = true
                Result.success(Unit)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                Result.failure(err)
            }
            result.onFailure { err ->
                _status.update {
                    it.copy(
                        accountState = when (previousState) {
                            is SyncAccountState.Connected,
                            is SyncAccountState.NeedsReauth -> previousState
                            else -> SyncAccountState.SignedOut
                        },
                        lastSyncError = err.message ?: "Mozilla sign-in failed"
                    )
                }
            }
            result
        } finally {
            if (pendingAuthCompletion === deferred) {
                pendingAuthCompletion = null
            }
            if (!completedSuccessfully && _status.value.accountState == SyncAccountState.Authenticating) {
                _status.update {
                    it.copy(
                        accountState = when (previousState) {
                            is SyncAccountState.Connected,
                            is SyncAccountState.NeedsReauth -> previousState
                            else -> SyncAccountState.SignedOut
                        }
                    )
                }
            }
        }
    }

    fun isOAuthRedirectUrl(url: String): Boolean {
        val uri = runCatching { Uri.parse(url.trim()) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("accounts.firefox.com", ignoreCase = true) &&
            uri.port == -1 &&
            uri.userInfo == null &&
            uri.path == "/oauth/success/$FENIX_CLIENT_ID"
    }

    suspend fun syncNow(reason: SyncReason = SyncReason.User): Result<String> = syncMutex.withLock {
        awaitInitialized()
        withContext(Dispatchers.IO) {
            isOrchestratedSync = true
            try {
                try {
                    val mgr = accountManager ?: throw SyncAuthRequiredException("Mozilla Sync engine unavailable")
                    if (mgr.accountNeedsReauth()) {
                        throw SyncAuthRequiredException("Mozilla Account session expired. Please sign in again.")
                    }
                    val account = mgr.connectedAccount()
                        ?: throw SyncAuthRequiredException("Sign in to your Mozilla Account first")

                    val backoffSec = sync15Transport.remainingBackoffSeconds()
                    if (backoffSec > 0L) {
                        throw IOException("Sync server requested backoff (${backoffSec}s remaining)")
                    }

                    _status.update { it.copy(isSyncing = true, lastSyncError = null) }
                    val settings = prefs.settingsFlow.first()

                    // Wait for any pre-existing automatic startup "Immediate" WorkManager sync
                    // BEFORE pushing new local rows into Places so ExistingWorkPolicy.KEEP never
                    // drops our post-push sync pass.
                    awaitActiveMozillaImmediateWorkIfAny()

                    // 1. Pre-sync local push into Places / RemoteTabs
                    if (settings.syncBookmarksEnabled) {
                        bookmarkMirrorMutex.withLock {
                            pushUnsyncedBookmarksToPlaces()
                        }
                    }
                    if (settings.syncHistoryEnabled && !settings.syncLocalHistorySeeded) {
                        historyMirrorMutex.withLock {
                            pushRecentLocalHistoryToPlaces()
                            prefs.setSyncLocalHistorySeeded(true)
                        }
                    }
                    if (settings.syncTabsEnabled) {
                        pushLocalOpenTabsToPlaces()
                    }

                    // 2. Run Mozilla Sync15 engines and await the actual WorkManager job result
                    updateEnginePreferences(
                        bookmarks = settings.syncBookmarksEnabled,
                        history = settings.syncHistoryEnabled,
                        tabs = settings.syncTabsEnabled
                    )

                    val subset = buildList {
                        if (settings.syncBookmarksEnabled) add(SyncEngine.Bookmarks)
                        if (settings.syncHistoryEnabled) add(SyncEngine.History)
                        if (settings.syncTabsEnabled) add(SyncEngine.Tabs)
                    }
                    if (subset.isNotEmpty()) {
                        runAndAwaitMozillaSync(
                            mgr = mgr,
                            reason = reason,
                            debounce = reason == SyncReason.Startup,
                            subset = subset
                        )
                    }

                    // 3. Reconcile Places + Remote Tabs -> Room
                    val summaryParts = mutableListOf<String>()
                    if (settings.syncBookmarksEnabled) {
                        val count = bookmarkMirrorMutex.withLock {
                            pullPlacesBookmarksIntoRoom()
                        }
                        summaryParts += "$count bookmarks"
                    }
                    if (settings.syncHistoryEnabled) {
                        val count = historyMirrorMutex.withLock {
                            pullPlacesHistoryIntoRoom()
                        }
                        summaryParts += "$count history"
                    }
                    if (settings.syncTabsEnabled) {
                        val count = pullRemoteTabsIntoRoom(account)
                        summaryParts += "$count remote tabs"
                    }

                    // 4. Sync Zen Browser Spaces & Essentials (isolated so transient Zen issues don't fail Firefox Sync)
                    val zenNote: String? = if (settings.syncZenSpacesEnabled) {
                        val zenOutcome = syncZenSpacesSection(account)
                        if (zenOutcome.syncedSpaceCount != null) {
                            summaryParts += "${zenOutcome.syncedSpaceCount} Zen Spaces"
                        }
                        zenOutcome.note
                    } else {
                        "Zen Spaces sync disabled"
                    }

                    // 5. Sync Swiftfox-only client data (settings, site/zapper rules, filter lists, userscripts, local Spaces, Essentials & pinned tabs)
                    val swiftfoxNote: String? = if (settings.syncSwiftfoxEnabled) {
                        val sfOutcome = syncSwiftfoxSection(
                            account = account,
                            rethrowOnError = (subset.isEmpty() && !settings.syncZenSpacesEnabled)
                        )
                        if (sfOutcome.succeeded) {
                            summaryParts += "Swiftfox data"
                        }
                        sfOutcome.note
                    } else {
                        "Swiftfox client sync disabled"
                    }

                    val now = System.currentTimeMillis()
                    lastForegroundSyncAtMs = now
                    prefs.setSyncLastTimestampMs(now)
                    val summary = formatSyncCompletionSummary(
                        summaryParts = summaryParts,
                        selection = SyncSelection(
                            bookmarks = settings.syncBookmarksEnabled,
                            history = settings.syncHistoryEnabled,
                            tabs = settings.syncTabsEnabled,
                            zenSpaces = settings.syncZenSpacesEnabled,
                            swiftfox = settings.syncSwiftfoxEnabled
                        )
                    )
                    _status.update {
                        it.copy(
                            isSyncing = false,
                            lastSyncAtMs = now,
                            lastSyncSummary = summary,
                            lastSyncError = null,
                            zenStatusNote = zenNote,
                            swiftfoxStatusNote = swiftfoxNote
                        )
                    }
                    Result.success(summary)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    _status.update {
                        it.copy(
                            isSyncing = false,
                            lastSyncError = err.message ?: "Sync failed"
                        )
                    }
                    Result.failure(err)
                }
            } finally {
                isOrchestratedSync = false
                if (_status.value.isSyncing) {
                    _status.update { it.copy(isSyncing = false) }
                }
            }
        }
    }

    private suspend fun awaitActiveMozillaImmediateWorkIfAny() {
        val wm = WorkManager.getInstance(context.applicationContext)
        val initialInfos = wm.getWorkInfosForUniqueWorkFlow(MOZILLA_IMMEDIATE_WORK_NAME).first()
        if (initialInfos.any { it.state == WorkInfo.State.RUNNING }) {
            withTimeoutOrNull(15_000L) {
                wm.getWorkInfosForUniqueWorkFlow(MOZILLA_IMMEDIATE_WORK_NAME).first { infos ->
                    infos.none { it.state == WorkInfo.State.RUNNING }
                }
            }
        }
    }

    /**
     * Triggers `FxaAccountManager.syncNow` and awaits either `SyncStatusObserver.onIdle`/`onError`
     * or the exact WorkManager `"Immediate"` job transition so backed-off `Result.retry()` and
     * skipped enqueues fail fast instead of hanging 60s.
     */
    private suspend fun runAndAwaitMozillaSync(
        mgr: FxaAccountManager,
        reason: SyncReason,
        debounce: Boolean,
        subset: List<SyncEngine>
    ) {
        val wm = WorkManager.getInstance(context.applicationContext)
        val initialInfos = wm.getWorkInfosForUniqueWorkFlow(MOZILLA_IMMEDIATE_WORK_NAME).first()
        val hasRunning = initialInfos.any { it.state == WorkInfo.State.RUNNING }
        val hasBackedOffQueued = !hasRunning && initialInfos.any {
            it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
        }
        if (hasBackedOffQueued) {
            wm.cancelUniqueWork(MOZILLA_IMMEDIATE_WORK_NAME)
            withTimeoutOrNull(2_000L) {
                wm.getWorkInfosForUniqueWorkFlow(MOZILLA_IMMEDIATE_WORK_NAME).first { infos ->
                    infos.none { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
                }
            }
        }

        val beforeInfos = wm.getWorkInfosForUniqueWorkFlow(MOZILLA_IMMEDIATE_WORK_NAME).first()
        val previouslyFinishedIds = beforeInfos.filter { it.state.isFinished }.mapTo(mutableSetOf()) { it.id }
        val existingActiveId = beforeInfos.firstOrNull { !it.state.isFinished }?.id

        syncStartedFlag.set(false)
        val syncDone = CompletableDeferred<Result<Unit>>()
        activeSyncDeferred = syncDone
        try {
            mgr.syncNow(
                reason = reason,
                debounce = debounce,
                customEngineSubset = subset
            )
            coroutineScope {
                val wmMonitorJob = launch {
                    var observedRunning = false
                    wm.getWorkInfosForUniqueWorkFlow(MOZILLA_IMMEDIATE_WORK_NAME).collect { infos ->
                        val target = infos.firstOrNull { it.id == existingActiveId }
                            ?: infos.firstOrNull { it.id !in previouslyFinishedIds }
                            ?: return@collect
                        when (target.state) {
                            WorkInfo.State.RUNNING -> observedRunning = true
                            WorkInfo.State.SUCCEEDED -> syncDone.complete(Result.success(Unit))
                            WorkInfo.State.FAILED -> syncDone.complete(
                                Result.failure(IOException("Mozilla Sync failed — check network or sign in again"))
                            )
                            WorkInfo.State.CANCELLED -> syncDone.complete(
                                Result.failure(IOException("Mozilla Sync was cancelled"))
                            )
                            WorkInfo.State.ENQUEUED -> {
                                if (observedRunning) {
                                    syncDone.complete(
                                        Result.failure(IOException("Mozilla Sync deferred for retry — check network and try again"))
                                    )
                                }
                            }
                            WorkInfo.State.BLOCKED -> Unit
                        }
                    }
                }
                val noStartGuard = launch {
                    delay(4_500L)
                    val infos = wm.getWorkInfosForUniqueWorkFlow(MOZILLA_IMMEDIATE_WORK_NAME).first()
                    val target = infos.firstOrNull { it.id == existingActiveId }
                        ?: infos.firstOrNull { it.id !in previouslyFinishedIds }
                    if (target == null && !syncStartedFlag.get()) {
                        if (debounce) {
                            // Debounced background sync was intentionally skipped by Mozilla Sync
                            syncDone.complete(Result.success(Unit))
                        } else {
                            syncDone.complete(
                                Result.failure(IOException("Mozilla Sync did not start — verify sign-in and network"))
                            )
                        }
                    }
                }
                val awaited = withTimeoutOrNull(SYNC_WAIT_TIMEOUT_MS) { syncDone.await() }
                wmMonitorJob.cancel()
                noStartGuard.cancel()
                if (awaited == null) {
                    throw IOException("Mozilla Sync timed out waiting for background worker")
                }
                awaited.getOrThrow()
            }
        } finally {
            if (activeSyncDeferred === syncDone) {
                activeSyncDeferred = null
            }
        }
    }

    private suspend fun reconcileFromLocalStoresIfIdle() {
        if (!syncMutex.tryLock()) return
        try {
            val account = accountManager?.connectedAccount() ?: return
            val settings = prefs.settingsFlow.first()
            if (settings.syncBookmarksEnabled) {
                bookmarkMirrorMutex.withLock {
                    pullPlacesBookmarksIntoRoom()
                }
            }
            if (settings.syncHistoryEnabled) {
                historyMirrorMutex.withLock {
                    pullPlacesHistoryIntoRoom()
                }
            }
            if (settings.syncTabsEnabled) pullRemoteTabsIntoRoom(account)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort background refresh after automatic FxA startup sync
        } finally {
            syncMutex.unlock()
        }
    }

    suspend fun sendTabToZenSpace(
        spaceSyncGuid: String,
        url: String,
        title: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        awaitInitialized()
        try {
            val mgr = accountManager ?: error("Mozilla Sync unavailable")
            val account = mgr.connectedAccount() ?: error("Sign in to your Mozilla Account first")
            val tokenInfo = account.getAccessToken(SCOPE_SYNC) ?: error("Missing Sync access token")
            val tokenUrl = account.getTokenServerEndpointURL() ?: error("Missing Token Server URL")
            val syncAuth = tokenInfo.asSyncAuthInfo(tokenUrl)

            zenClient.sendTabToZenSpace(
                kid = syncAuth.kid,
                fxaAccessToken = syncAuth.fxaAccessToken,
                syncKeyBase64 = syncAuth.syncKey,
                tokenServerUrl = syncAuth.tokenServerUrl,
                workspaceUuid = spaceSyncGuid,
                url = url,
                title = title
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        }
    }

    suspend fun signOut() = withContext(NonCancellable + Dispatchers.IO) {
        signOutMutex.withLock {
            syncMutex.withLock {
                bookmarkMirrorMutex.withLock {
                    historyMirrorMutex.withLock {
                        zenMutationMutex.withLock {
                        isSigningOut.set(true)
                        try {
                            authGeneration.incrementAndGet()
                            synchronized(swiftfoxPushLock) {
                                swiftfoxPushRequestedAgain = false
                                swiftfoxPushJob?.cancel()
                                swiftfoxPushJob = null
                            }
                            lastForegroundSyncAtMs = 0L
                            pendingDeletedBookmarkGuids.clear()
                            runCatching { accountManager?.logout() }
                            SwiftfoxSyncWorker.cancel(context)

                            // Wipe local Mozilla Places SQLite database using public PlacesStorage cleanup()
                            // before deleting places.sqlite* and reconstructing fresh storage instances.
                            val oldBookmarks = bookmarksStorage
                            val oldHistory = historyStorage
                            bookmarksStorage = null
                            historyStorage = null
                            runCatching { oldBookmarks?.cancelWrites() }
                            runCatching { oldBookmarks?.cancelReads() }
                            runCatching { oldHistory?.cancelWrites() }
                            runCatching { oldHistory?.cancelReads() }
                            runCatching { oldBookmarks?.cleanup() }
                            runCatching { oldHistory?.cleanup() }
                            listOf("places.sqlite", "places.sqlite-wal", "places.sqlite-shm").forEach { name ->
                                runCatching { File(context.filesDir, name).delete() }
                            }
                            runCatching {
                                val freshBookmarks = PlacesBookmarksStorage(context)
                                val freshHistory = PlacesHistoryStorage(context, crashReporter)
                                bookmarksStorage = freshBookmarks
                                historyStorage = freshHistory
                                GlobalSyncableStoreProvider.configureStore(SyncEngine.Bookmarks to lazy { freshBookmarks })
                                GlobalSyncableStoreProvider.configureStore(SyncEngine.History to lazy { freshHistory })
                                freshBookmarks.warmUp()
                                freshHistory.warmUp()
                            }

                            // Wipe staged local tabs + cached remote device tabs in tabs.sqlite
                            val oldRemoteTabs = remoteTabsStorage
                            remoteTabsStorage = null
                            runCatching { oldRemoteTabs?.store(emptyList()) }
                            runCatching { oldRemoteTabs?.cleanup() }
                            listOf("tabs.sqlite", "tabs.sqlite-wal", "tabs.sqlite-shm").forEach { name ->
                                runCatching { File(context.filesDir, name).delete() }
                            }
                            runCatching {
                                val freshTabsStore = RemoteTabsStorage(context, crashReporter)
                                remoteTabsStorage = freshTabsStore
                                GlobalSyncableStoreProvider.configureStore(SyncEngine.Tabs to lazy { freshTabsStore })
                                freshTabsStore.warmUp()
                            }

                            runCatching { SyncAuthInfoCache(context).clear() }

                            // Preserve user's local Room bookmarks/spaces/essentials while detaching sync GUIDs
                            // so signing into another account won't delete local items as "removed remotely".
                            db.withTransaction {
                                db.bookmarkDao().clearSyncMetadata()
                                db.spaceDao().clearSyncMetadata()
                                db.essentialDao().clearSyncMetadata()
                                db.syncedRemoteTabDao().clearAll()
                                db.zenPinnedItemDao().clearAll()
                                db.tabDao().deleteAllZenPinnedTabs()
                            }

                            prefs.setSyncLastTimestampMs(0L)
                            prefs.setSyncLocalHistorySeeded(false)
                            prefs.setSyncZenSeparateEssentials(null)
                            prefs.setSyncHasConnectedAccount(false)
                            swiftfoxClient.clearBaseline()
                            zenPendingOpsStore.clear()
                            zenClient.invalidateAuthCache()
                            clearIsolatedFxAAuthProfile()

                            _status.update {
                                SyncStatusSnapshot(
                                    accountState = SyncAccountState.SignedOut,
                                    isEngineAvailable = it.isEngineAvailable
                                )
                            }
                        } finally {
                            isSigningOut.set(false)
                        }
                        }
                    }
                }
            }
        }
    }

    private suspend fun clearIsolatedFxAAuthProfile() {
        withContext(Dispatchers.Main) {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return@withContext
            try {
                val store = ProfileStore.getInstance()
                val profile = store.getProfile(FXA_AUTH_PROFILE_NAME) ?: return@withContext
                profile.webStorage.deleteAllData()
                suspendCancellableCoroutine { cont ->
                    profile.cookieManager.removeAllCookies {
                        runCatching {
                            profile.cookieManager.flush()
                            store.deleteProfile(FXA_AUTH_PROFILE_NAME)
                        }
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort cleanup of isolated auth profile
            }
        }
    }

    /**
     * Schedules a debounced background push (via two-way `swiftfox` collection sync) whenever
     * local synced settings, Essentials, local pinned tabs, or local Spaces change.
     */

    fun scheduleSwiftfoxPush(debounceMs: Long = SWIFTFOX_PUSH_DEBOUNCE_MS) =
        scheduleSwiftfoxPushImpl(debounceMs)

    fun syncSwiftfoxAndZenOnForegroundIfDue() = syncSwiftfoxAndZenOnForegroundIfDueImpl()

    fun mirrorZenPinnedUpdated(item: ZenPinnedItemEntity) = mirrorZenPinnedUpdatedImpl(item)

    fun mirrorZenPinnedDeleted(item: ZenPinnedItemEntity) = mirrorZenPinnedDeletedImpl(item)

    fun mirrorZenPinnedReordered(workspaceUuid: String, orderedItems: List<ZenPinnedItemEntity>) =
        mirrorZenPinnedReorderedImpl(workspaceUuid, orderedItems)

    fun onZenSpacesSyncEnabledChanged(enabled: Boolean) = onZenSpacesSyncEnabledChangedImpl(enabled)

    fun mirrorBookmarkAdded(entity: BookmarkEntity) = mirrorBookmarkAddedImpl(entity)

    fun mirrorBookmarksBatchAdded(entities: List<BookmarkEntity>) =
        mirrorBookmarksBatchAddedImpl(entities)

    fun mirrorBookmarkDeleted(entity: BookmarkEntity) = mirrorBookmarkDeletedImpl(entity)

    fun mirrorHistoryVisit(url: String, title: String) = mirrorHistoryVisitImpl(url, title)

    fun mirrorHistoryTitleUpdated(url: String, title: String) =
        mirrorHistoryTitleUpdatedImpl(url, title)

    fun mirrorHistoryDeleted(url: String) = mirrorHistoryDeletedImpl(url)

    fun mirrorHistoryCleared() = mirrorHistoryClearedImpl()

    fun updateEnginePreferences(
        bookmarks: Boolean,
        history: Boolean,
        tabs: Boolean
    ) {
        runCatching {
            val enginesStorage = SyncEnginesStorage(context)
            enginesStorage.setStatus(SyncEngine.Bookmarks, bookmarks)
            enginesStorage.setStatus(SyncEngine.History, history)
            enginesStorage.setStatus(SyncEngine.Tabs, tabs)
        }
    }

    fun updatePeriodicSchedule(intervalMinutes: Int) {
        if (accountManager?.connectedAccount() != null) {
            SwiftfoxSyncWorker.schedulePeriodic(context, intervalMinutes)
        } else {
            SwiftfoxSyncWorker.cancel(context)
        }
    }


    data class PlacesOmniboxMatch(
        val url: String,
        val title: String,
        val score: Int,
        val fromAutocomplete: Boolean
    )

    /**
     * Queries the full on-device Mozilla `PlacesHistoryStorage` directly so synced desktop
     * Zen/Firefox history beyond the 400-visit Room mirror still powers omnibox autocomplete
     * and suggestions. Safe to call during sign-out or when signed out (returns empty).
     */

    suspend fun querySyncedHistoryForOmnibox(
        query: String,
        limit: Int = 10
    ): List<PlacesOmniboxMatch> = querySyncedHistoryForOmniboxImpl(query, limit)

    private fun updateConnectedFromProfile(profile: Profile?) {
        _status.update {
            it.copy(
                accountState = SyncAccountState.Connected(
                    email = profile?.email,
                    displayName = profile?.displayName
                )
            )
        }
    }

    companion object {
        const val FENIX_CLIENT_ID = "a2270f727f45f648"
        const val FENIX_REDIRECT_URI = "https://accounts.firefox.com/oauth/success/a2270f727f45f648"
        const val FXA_AUTH_PROFILE_NAME = "swiftfox_fxa_auth"
        private const val MOZILLA_IMMEDIATE_WORK_NAME = "Immediate"
        private const val SYNC_WAIT_TIMEOUT_MS = 60_000L
        internal const val SWIFTFOX_PUSH_DEBOUNCE_MS = 1_500L
        internal const val FOREGROUND_SYNC_COOLDOWN_MS = 120_000L

        fun isValidPairingUrl(rawUrl: String): Boolean {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return false
            val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return false
            val path = uri.path.orEmpty()
            val pathMatches = (path == "/pair" || path.startsWith("/pair/")) && !path.contains("..")
            return uri.scheme.equals("https", ignoreCase = true) &&
                uri.host.equals("accounts.firefox.com", ignoreCase = true) &&
                uri.port == -1 &&
                uri.userInfo == null &&
                pathMatches
        }
    }
}
