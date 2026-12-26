package app.overbay.swiftfox

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewStartUpConfig
import app.overbay.swiftfox.data.db.SwiftfoxDatabase
import app.overbay.swiftfox.data.prefs.PreferencesRepository
import app.overbay.swiftfox.data.prefs.WebDarkModePreference
import app.overbay.swiftfox.engine.SessionEngineCoordinator
import app.overbay.swiftfox.engine.TabMemoryPolicy
import app.overbay.swiftfox.engine.TabSessionPool
import app.overbay.swiftfox.engine.TabStateDiskStore
import app.overbay.swiftfox.features.adblock.AdblockEngine
import app.overbay.swiftfox.features.adblock.FilterListRepository
import app.overbay.swiftfox.features.adblock.FilterListUpdateWorker
import app.overbay.swiftfox.features.adblock.FilterListWorkerBridge
import app.overbay.swiftfox.features.adblock.ServiceWorkerAdblockHelper
import app.overbay.swiftfox.features.darkreader.DarkReaderInjector
import app.overbay.swiftfox.features.downloads.DownloadCoordinator
import app.overbay.swiftfox.features.icons.FaviconRepository
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.features.omnibox.TopDomainsRepository
import app.overbay.swiftfox.features.reader.ReaderExtractor
import app.overbay.swiftfox.features.sync.MozillaSyncCoordinator
import app.overbay.swiftfox.features.sync.SyncWorkerBridge
import app.overbay.swiftfox.features.userscripts.UserscriptBridge
import app.overbay.swiftfox.features.userscripts.UserscriptRepository
import app.overbay.swiftfox.features.webapps.WebAppIconHelper
import app.overbay.swiftfox.features.webapps.WebAppRepository
import app.overbay.swiftfox.features.zapper.ZapperController
import app.overbay.swiftfox.ui.reader.clearGlobalReaderImageCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import mozilla.components.service.fxa.sync.SyncReason
import okhttp3.OkHttpClient
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SwiftfoxApp : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val webViewStartupExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "swiftfox-wv-startup").apply { isDaemon = true }
    }

    val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    lateinit var database: SwiftfoxDatabase
        private set

    lateinit var preferencesRepository: PreferencesRepository
        private set

    lateinit var downloadCoordinator: DownloadCoordinator
        private set

    lateinit var adblockEngine: AdblockEngine
        private set

    lateinit var filterListRepository: FilterListRepository
        private set

    lateinit var zapperController: ZapperController
        private set

    lateinit var darkReaderInjector: DarkReaderInjector
        private set

    lateinit var userscriptRepository: UserscriptRepository
        private set

    lateinit var userscriptBridge: UserscriptBridge
        private set

    lateinit var readerExtractor: ReaderExtractor
        private set

    lateinit var mozillaSyncCoordinator: MozillaSyncCoordinator
        private set

    lateinit var faviconRepository: FaviconRepository
        private set

    lateinit var topDomainsRepository: TopDomainsRepository
        private set

    lateinit var webAppRepository: WebAppRepository
        private set

    lateinit var sessionEngineCoordinator: SessionEngineCoordinator
        private set

    lateinit var serviceWorkerAdblockHelper: ServiceWorkerAdblockHelper
        private set

    lateinit var tabStateDiskStore: TabStateDiskStore
        private set

    lateinit var tabSessionPool: TabSessionPool
        private set

    private var resolvedMaxWarmSessions: Int = 5

    @androidx.annotation.OptIn(
        markerClass = [
            androidx.webkit.Profile.ExperimentalWarmUpRendererProcess::class,
            androidx.webkit.WebViewCompat.ExperimentalAsyncStartUp::class
        ]
    )
    override fun onCreate() {
        super.onCreate()
        val memInfo = ActivityManager.MemoryInfo()
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        am?.getMemoryInfo(memInfo)
        resolvedMaxWarmSessions = TabMemoryPolicy.resolveMaxWarmSessions(
            totalRamBytes = memInfo.totalMem,
            isLowRamDevice = am?.isLowRamDevice == true
        )
        tabStateDiskStore = TabStateDiskStore(this)
        tabSessionPool = TabSessionPool(
            maxWarmSessions = resolvedMaxWarmSessions,
            diskStore = tabStateDiskStore,
            ioScope = appScope,
            onProfileDeleted = { profileName ->
                if (::serviceWorkerAdblockHelper.isInitialized) {
                    serviceWorkerAdblockHelper.onProfileDeleted(profileName)
                }
            }
        )
        appScope.launch {
            tabStateDiskStore.warmIndex()
            app.overbay.swiftfox.engine.FileChooserCameraHelper.cleanupStaleCaptures(
                this@SwiftfoxApp,
                maxAgeMs = 0L
            )
            runCatching {
                cacheDir.listFiles { f ->
                    f.isFile && f.name.startsWith("sf_blob_") && f.name.endsWith(".tmp")
                }?.forEach { runCatching { it.delete() } }
            }
        }
        database = SwiftfoxDatabase.getInstance(this)
        preferencesRepository = PreferencesRepository(this)
        val lazyClientProvider: () -> OkHttpClient = { httpClient }

        faviconRepository = FaviconRepository(this, lazyClientProvider, appScope)
        topDomainsRepository = TopDomainsRepository(this)
        webAppRepository = WebAppRepository(
            context = this,
            webAppDao = database.webAppDao(),
            httpClientProvider = lazyClientProvider,
            iconHelper = WebAppIconHelper(
                context = this,
                httpClientProvider = lazyClientProvider,
                faviconRepository = faviconRepository
            ),
            isCustomIconReferenced = { spec ->
                database.webAppDao().countByCustomIcon(spec) > 0 ||
                    database.spaceDao().getAll().any { it.iconKey == spec } ||
                    database.essentialDao().getAll().any { it.customIcon == spec } ||
                    database.pinnedFolderDao().getAll().any { it.customIcon == spec } ||
                    database.tabDao().getNormalTabs().any { it.customIcon == spec } ||
                    database.zenPinnedItemDao().getAll().any { it.customIcon == spec }
            }
        )
        sessionEngineCoordinator = SessionEngineCoordinator(this)
        OmniboxEngine.configureHttpClientProvider(lazyClientProvider)
        downloadCoordinator = DownloadCoordinator(
            context = this,
            downloadRecordDao = database.downloadRecordDao(),
            httpClientProvider = lazyClientProvider,
            downloadScope = appScope
        )

        adblockEngine = AdblockEngine(this)
        serviceWorkerAdblockHelper = ServiceWorkerAdblockHelper(adblockEngine)
        filterListRepository = FilterListRepository(
            context = this,
            dao = database.filterListDao(),
            engine = adblockEngine,
            clientProvider = lazyClientProvider
        )
        zapperController = ZapperController(this)
        darkReaderInjector = DarkReaderInjector(this)
        userscriptRepository = UserscriptRepository(
            scriptDao = database.userscriptDao(),
            storageDao = database.userscriptStorageDao(),
            clientProvider = lazyClientProvider
        )
        userscriptBridge = UserscriptBridge(
            context = this,
            scope = appScope,
            scriptDao = database.userscriptDao(),
            storageDao = database.userscriptStorageDao(),
            clientProvider = lazyClientProvider
        )
        readerExtractor = ReaderExtractor(this)
        mozillaSyncCoordinator = MozillaSyncCoordinator(
            context = this,
            db = database,
            prefs = preferencesRepository,
            scope = appScope,
            httpClientProvider = lazyClientProvider,
            filterListRepository = filterListRepository,
            userscriptRepository = userscriptRepository
        )
        SyncWorkerBridge.onRunSync = {
            mozillaSyncCoordinator.syncNow(SyncReason.Startup)
        }

        FilterListWorkerBridge.onRunUpdate = {
            try {
                kotlin.Result.success(filterListRepository.updateAllEnabled())
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                kotlin.Result.failure(t)
            }
        }

        // Load warm engine.dat immediately on IO without waiting behind DataStore/Room setup
        appScope.launch {
            adblockEngine.tryLoadWarmCacheFast()
        }
        app.overbay.swiftfox.engine.ExternalAppResolver.warmGenericBrowserCacheAsync(this)

        // Register download receiver and reconcile active downloads immediately off WebView startup.
        downloadCoordinator.registerCompletionReceiver(appScope)
        appScope.launch {
            downloadCoordinator.reconcileActiveSystemDownloads()
        }

        val finishWebViewStartupOnMain = {
            if (BuildConfig.DEBUG) {
                runCatching { WebView.setWebContentsDebuggingEnabled(true) }
            }
            serviceWorkerAdblockHelper.installIfSupported()
            tabSessionPool.clearPrivateProfileData()
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.WARM_UP_RENDERER_PROCESS)
            ) {
                runCatching {
                    ProfileStore.getInstance()
                        .getProfile(app.overbay.swiftfox.engine.BrowserSession.DEFAULT_PROFILE_NAME)
                        ?.warmUpRendererProcess()
                }
            }
        }

        // Offload heavy WebView native initialization to background executor via startUpWebView
        // when supported, falling back to Main Looper IdleHandler on older WebViews.
        val startedAsync = runCatching {
            val cfg = WebViewStartUpConfig.Builder(webViewStartupExecutor)
                .setShouldRunUiThreadStartUpTasks(true)
                .build()
            WebViewCompat.startUpWebView(this, cfg, WebViewCompat.WebViewStartUpCallback {
                mainHandler.post(finishWebViewStartupOnMain)
            })
            true
        }.getOrDefault(false)

        if (!startedAsync) {
            Looper.getMainLooper().queue.addIdleHandler {
                finishWebViewStartupOnMain()
                false
            }
        }

        appScope.launch {
            combine(
                preferencesRepository.settingsFlow.map { it.adblockEnabled }.distinctUntilChanged(),
                database.siteOverrideDao().observeAll().map { list ->
                    list.asSequence()
                        .filter { it.adblockDisabled }
                        .map { OmniboxEngine.normalizeHost(it.host) }
                        .filter { it.isNotBlank() }
                        .toSet()
                }.distinctUntilChanged()
            ) { globalEnabled, disabledHosts -> globalEnabled to disabledHosts }
                .collectLatest { (globalEnabled, disabledHosts) ->
                    serviceWorkerAdblockHelper.updatePolicy(globalEnabled, disabledHosts)
                }
        }

        // Warm core navigation assets & schedule periodic filter updates off the main thread.
        // Zapper and Readability JS remain lazily loaded on demand to save cold-start I/O & RAM.
        appScope.launch {
            topDomainsRepository.warmUp()
            userscriptBridge.warmUpAssets()
            FilterListUpdateWorker.schedulePeriodic(this@SwiftfoxApp)
        }

        appScope.launch {
            val initialSettings = preferencesRepository.settingsFlow.first()
            if (initialSettings.webDarkMode != WebDarkModePreference.OFF) {
                darkReaderInjector.warmUpAssets()
            }
            database.seedDefaultsIfEmpty(seedInitialContent = !initialSettings.hasSeededDefaults)
            if (!initialSettings.hasSeededDefaults) {
                preferencesRepository.setHasSeededDefaults(true)
            }
            // Only load JNA/megazord & Places/Tabs SQLite at cold start when a Sync account is connected.
            if (initialSettings.syncHasConnectedAccount || mozillaSyncCoordinator.hasPersistedAccountHint()) {
                mozillaSyncCoordinator.initialize()
            }
            val allLists = database.filterListDao().getAll()
            val enabledLists = allLists.filter { it.enabled }
            adblockEngine.initialize(enabledLists, hasAnyConfiguredLists = allLists.isNotEmpty())
            filterListRepository.syncIfNeverUpdated()
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val memInfo = ActivityManager.MemoryInfo()
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        am?.getMemoryInfo(memInfo)
        val action = TabMemoryPolicy.resolveTrimAction(
            level = level,
            totalRamBytes = memInfo.totalMem,
            availRamBytes = memInfo.availMem,
            isLowMemory = memInfo.lowMemory,
            maxWarmSessions = resolvedMaxWarmSessions
        )
        if (action.targetWarmSessions != null) {
            tabSessionPool.trimWarmSessionsTo(
                targetCount = action.targetWarmSessions,
                evictThumbnails = action.trimCaches
            )
        } else if (action.trimCaches) {
            tabSessionPool.trimThumbnailsOnly()
        }
        if (action.trimCaches) {
            faviconRepository.trimMemory(evictAll = action.evictAllCaches)
            clearGlobalReaderImageCache()
            if (action.evictAllCaches) {
                darkReaderInjector.trimMemory()
            }
        }
    }

    /**
     * Speculatively preconnects to a high-confidence HTTPS origin on the Main thread
     * for non-private browsing when supported by the system WebView.
     */
    @androidx.annotation.OptIn(markerClass = [androidx.webkit.Profile.ExperimentalPreconnect::class])
    fun preconnectOrigin(origin: String) {
        if (!origin.startsWith("https://", ignoreCase = true)) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.PRECONNECT)
        ) {
            return
        }
        mainHandler.post {
            runCatching {
                ProfileStore.getInstance()
                    .getProfile(app.overbay.swiftfox.engine.BrowserSession.DEFAULT_PROFILE_NAME)
                    ?.preconnect(origin)
            }
        }
    }
}
