package app.overbay.swiftfox

import androidx.webkit.UserAgentMetadata
import app.overbay.swiftfox.data.prefs.ExternalAppLinkPolicy
import app.overbay.swiftfox.data.prefs.SiteMode
import app.overbay.swiftfox.engine.BridgeTokenSet
import app.overbay.swiftfox.engine.BrowserSession
import app.overbay.swiftfox.engine.ExternalAppResolver
import app.overbay.swiftfox.engine.NetworkErrorDiagnostics
import app.overbay.swiftfox.engine.SwiftfoxWebViewClient
import app.overbay.swiftfox.ui.browser.ExternalAppPromptResolution
import app.overbay.swiftfox.ui.browser.resolveExternalAppPromptAction
import app.overbay.swiftfox.ui.components.DragAxis
import app.overbay.swiftfox.ui.components.DragReorderController
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class BrowserSessionAndDiagnosticsTest {

    @Test
    fun sanitizeMobileUserAgentStripsWebViewMarkers() {
        val raw = "Mozilla/5.0 (Linux; Android 15; Pixel 9 Pro Fold Build/AP3A.241005.015; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/136.0.7103.60 Mobile Safari/537.36"
        val cleaned = BrowserSession.sanitizeMobileUserAgent(raw)
        assertFalse(cleaned.contains("; wv"))
        assertFalse(cleaned.contains("Version/4.0"))
        assertEquals(
            "Mozilla/5.0 (Linux; Android 15; Pixel 9 Pro Fold Build/AP3A.241005.015) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.7103.60 Mobile Safari/537.36",
            cleaned
        )
    }

    @Test
    fun sanitizeMobileUserAgentLeavesCleanDesktopUaUntouched() {
        val desktop = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"
        assertEquals(desktop, BrowserSession.sanitizeMobileUserAgent(desktop))
    }

    @Test
    fun networkDiagnosticsExtractsRawHostAndOriginForUrlsWithUnencodedQueries() {
        val messyUrl = "https://www.overbay.app/search?q=cubs|bears {2026} [live]&token=secret"
        assertEquals("www.overbay.app", NetworkErrorDiagnostics.extractRawHost(messyUrl))
        assertEquals("https://www.overbay.app/", NetworkErrorDiagnostics.buildOriginProbeUrl(messyUrl))

        val customPort = "https://service.overbay.app:8443/api/v1?x=a b"
        assertEquals("service.overbay.app", NetworkErrorDiagnostics.extractRawHost(customPort))
        assertEquals("https://service.overbay.app:8443/", NetworkErrorDiagnostics.buildOriginProbeUrl(customPort))

        val ipv6 = "http://[::1]:8080/status?filter=a|b"
        assertEquals("::1", NetworkErrorDiagnostics.extractRawHost(ipv6))
        assertEquals("http://[::1]:8080/", NetworkErrorDiagnostics.buildOriginProbeUrl(ipv6))
    }

    @Test
    fun networkDiagnosticsSkipsDirectHttpProbeWhenDisabledForPrivateTabs() = runTest {
        val probeCalls = AtomicInteger(0)
        val instrumentedClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                probeCalls.incrementAndGet()
                chain.proceed(chain.request())
            }
            .build()

        val result = NetworkErrorDiagnostics.diagnose(
            url = "https://127.0.0.1/private?secret=1",
            description = "net::ERR_CONNECTION_REFUSED",
            baseClient = instrumentedClient,
            runDirectProbe = false
        )
        assertEquals(0, probeCalls.get())
        assertNull(result.directProbeSummary)
        assertTrue(result.hasSinkholeOrLoopbackIp)
    }

    @Test
    fun networkDiagnosticsFlagsSinkholeLoopbackAndUnexpectedLanIpsForPublicHosts() {
        assertTrue(
            NetworkErrorDiagnostics.isSinkholeOrUnexpectedLocalIp(
                "overbay.app",
                InetAddress.getByName("0.0.0.0")
            )
        )
        assertTrue(
            NetworkErrorDiagnostics.isSinkholeOrUnexpectedLocalIp(
                "overbay.app",
                InetAddress.getByName("127.0.0.1")
            )
        )
        assertTrue(
            NetworkErrorDiagnostics.isSinkholeOrUnexpectedLocalIp(
                "overbay.app",
                InetAddress.getByName("::1")
            )
        )
        assertTrue(
            NetworkErrorDiagnostics.isSinkholeOrUnexpectedLocalIp(
                "overbay.app",
                InetAddress.getByName("192.168.86.200")
            )
        )
        assertFalse(
            NetworkErrorDiagnostics.isSinkholeOrUnexpectedLocalIp(
                "overbay.app",
                InetAddress.getByName("104.21.80.141")
            )
        )
        // Genuine LAN hosts should not be flagged as unexpected LAN redirects
        assertFalse(
            NetworkErrorDiagnostics.isSinkholeOrUnexpectedLocalIp(
                "192.168.86.200",
                InetAddress.getByName("192.168.86.200")
            )
        )
    }

    @Test
    fun networkDiagnosticsFormatsClearMessages() {
        val sinkholeMsg = NetworkErrorDiagnostics.formatDiagnosticMessage(
            host = "overbay.app",
            description = "net::ERR_CONNECTION_REFUSED",
            resolvedIps = listOf("0.0.0.0"),
            hasSinkholeOrLoopbackIp = true,
            directProbeSummary = null
        )
        assertTrue(sinkholeMsg.contains("0.0.0.0"))
        assertTrue(sinkholeMsg.contains("Private DNS"))

        val publicProbeMsg = NetworkErrorDiagnostics.formatDiagnosticMessage(
            host = "overbay.app",
            description = "net::ERR_CONNECTION_REFUSED",
            resolvedIps = listOf("104.21.80.141", "172.67.185.14"),
            hasSinkholeOrLoopbackIp = false,
            directProbeSummary = "HTTP 200 (reachable outside WebView)"
        )
        assertTrue(publicProbeMsg.contains("104.21.80.141"))
        assertTrue(publicProbeMsg.contains("HTTP 200"))
    }

    @Test
    fun generateHexTokenAndBridgeTokenSetProduceUnique32CharHexTokens() {
        val generated = (1..64).map { BrowserSession.generateHexToken() }
        assertEquals(64, generated.toSet().size)
        for (token in generated) {
            assertEquals(32, token.length)
            assertTrue(token.all { it in '0'..'9' || it in 'a'..'f' })
        }

        val set = BridgeTokenSet.generate()
        assertEquals(
            6,
            setOf(
                set.mediaToken,
                set.zapperToken,
                set.darkReaderToken,
                set.cosmeticToken,
                set.gmToken,
                set.readerToken
            ).size
        )
        assertTrue(set.cosmeticKey.startsWith("__sfCosm_"))
    }

    @Test
    fun selectTokensForOriginRetainsBfCacheTokensAcrossOriginsAndEvictsOldest() {
        val cache = LinkedHashMap<String, BridgeTokenSet>(8, 0.75f, true)
        val originA = BrowserSession.selectTokensForOrigin("https://a.example", cache, maxEntries = 3)
        val originB = BrowserSession.selectTokensForOrigin("https://b.example", cache, maxEntries = 3)
        assertNotEquals(originA.gmToken, originB.gmToken)

        // Navigating back to origin A (e.g. WebView BFCache restore) reuses its exact token set
        val originABack = BrowserSession.selectTokensForOrigin("https://a.example", cache, maxEntries = 3)
        assertSame(originA, originABack)

        // Touching A made B the eldest entry; adding C and D evicts B while retaining A
        BrowserSession.selectTokensForOrigin("https://c.example", cache, maxEntries = 3)
        BrowserSession.selectTokensForOrigin("https://d.example", cache, maxEntries = 3)
        assertEquals(3, cache.size)
        assertSame(originA, cache["https://a.example"])
        assertNull(cache["https://b.example"])
    }

    @Test
    fun postureOverrideTransitionTracksCommittedSnapshotAcrossBackgroundChanges() {
        val mobile = BrowserSession.SiteOverrideSnapshot(
            effectiveMode = SiteMode.MOBILE,
            customUa = null,
            jsEnabled = true,
            cookiesEnabled = true
        )
        val desktop = mobile.copy(effectiveMode = SiteMode.DESKTOP)

        // Tab loaded in MOBILE goes to background while device unfolds to DESKTOP (reloadIfChanged = false)
        val (bgReload, committedAfterUnfold) = BrowserSession.shouldReloadForOverrideTransition(
            committedSnapshot = mobile,
            previousAppliedSnapshot = mobile,
            nextSnapshot = desktop,
            reloadIfChanged = false,
            currentUrl = "https://arstechnica.com/gadgets/"
        )
        assertFalse(bgReload)
        assertEquals(mobile, committedAfterUnfold)

        // Case A: User switches to that background tab while still unfolded -> reloads once into DESKTOP
        val (fgReloadOnSelect, committedAfterSelect) = BrowserSession.shouldReloadForOverrideTransition(
            committedSnapshot = committedAfterUnfold,
            previousAppliedSnapshot = desktop,
            nextSnapshot = desktop,
            reloadIfChanged = true,
            currentUrl = "https://arstechnica.com/gadgets/"
        )
        assertTrue(fgReloadOnSelect)
        assertEquals(desktop, committedAfterSelect)

        // Case B: User refolds back to MOBILE before ever viewing the tab -> zero reload needed
        val (fgReloadAfterRefold, committedAfterRefold) = BrowserSession.shouldReloadForOverrideTransition(
            committedSnapshot = committedAfterUnfold,
            previousAppliedSnapshot = desktop,
            nextSnapshot = mobile,
            reloadIfChanged = true,
            currentUrl = "https://arstechnica.com/gadgets/"
        )
        assertFalse(fgReloadAfterRefold)
        assertEquals(mobile, committedAfterRefold)

        // Start page / non-HTTP URLs never trigger smart reload
        val (blankReload, _) = BrowserSession.shouldReloadForOverrideTransition(
            committedSnapshot = mobile,
            previousAppliedSnapshot = mobile,
            nextSnapshot = desktop,
            reloadIfChanged = true,
            currentUrl = "about:blank"
        )
        assertFalse(blankReload)
    }

    @Test
    fun webViewClientResolveCachedPageHostRemainsAtomicUnderConcurrentAccess() {
        val client = app.overbay.swiftfox.engine.SwiftfoxWebViewClient(
            tabId = "tab-race",
            callbacks = app.overbay.swiftfox.engine.NoOpSessionHostCallbacks
        )
        val urlsAndExpected = listOf(
            "https://www.github.com/Waspo98/swiftfox" to "github.com",
            "https://news.ycombinator.com/item?id=1" to "news.ycombinator.com",
            "https://docs.overbay.app/guide" to "docs.overbay.app",
            "http://192.168.1.20:8080/status" to "192.168.1.20"
        )
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val start = java.util.concurrent.CountDownLatch(1)
        val threads = (0 until 6).map { tid ->
            Thread {
                try {
                    start.await()
                    repeat(200) { i ->
                        val (url, expected) = urlsAndExpected[(tid + i) % urlsAndExpected.size]
                        assertEquals(expected, client.resolveCachedPageHost(url))
                    }
                } catch (t: Throwable) {
                    errors += t
                }
            }
        }
        threads.forEach { it.start() }
        start.countDown()
        threads.forEach { it.join(10_000) }
        assertTrue("Concurrent resolveCachedPageHost errors: $errors", errors.isEmpty())
    }

    @Test
    fun externalAppResolverFiltersSelfAndBrowsersAndValidatesHttpUrls() {
        assertTrue(ExternalAppResolver.isHttpSchemeUrl("https://www.youtube.com/watch?v=123"))
        assertTrue(ExternalAppResolver.isHttpSchemeUrl("  HTTP://example.com/path  "))
        assertFalse(ExternalAppResolver.isHttpSchemeUrl("mailto:test@example.com"))
        assertFalse(ExternalAppResolver.isHttpSchemeUrl("tel:+15551234567"))
        assertFalse(ExternalAppResolver.isHttpSchemeUrl("about:blank"))

        val browsers = setOf("com.android.chrome", "org.mozilla.firefox", "app.overbay.swiftfox")
        assertEquals(
            "com.google.android.youtube",
            ExternalAppResolver.selectDedicatedPackage(
                candidatePackages = listOf(
                    "",
                    "app.overbay.swiftfox.beta",
                    "com.android.chrome",
                    "com.google.android.youtube",
                    "org.mozilla.firefox"
                ),
                selfPackage = "app.overbay.swiftfox.beta",
                genericBrowserPackages = browsers
            )
        )
        assertNull(
            ExternalAppResolver.selectDedicatedPackage(
                candidatePackages = listOf("app.overbay.swiftfox.beta", "com.android.chrome"),
                selfPackage = "app.overbay.swiftfox.beta",
                genericBrowserPackages = browsers
            )
        )
    }

    @Test
    fun alwaysInSwiftfoxPromptsOnlyForUnrenderableSystemUtilitySchemesWithoutFallback() {
        // System utility schemes with no web fallback should prompt instead of silently dying
        assertTrue(SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox("tel", null))
        assertTrue(SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox("MAILTO", ""))
        assertTrue(SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox("sms", null))
        assertTrue(SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox("smsto", null))
        assertTrue(SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox("geo", null))

        // Anything with a web fallback stays in Swiftfox
        assertFalse(
            SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox(
                "tel",
                "https://example.com/contact"
            )
        )
        // App-hijacking intent:// and third-party custom schemes stay blocked under ALWAYS_IN_SWIFTFOX
        assertFalse(SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox("intent", null))
        assertFalse(SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox("reddit", null))
        assertFalse(SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox("market", null))
        assertFalse(SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox(null, null))
    }

    @Test
    fun normalBrowsingTabBlocksCustomSchemesAndNonGestureRedirectsUnderAlwaysInSwiftfox() {
        val blockedUrls = listOf(
            "reddit://r/android",
            "market://details?id=com.example.app",
            "intent://auth/callback#Intent;scheme=overbayhome;end",
            "overbayhome://auth/callback?code=abc&state=xyz",
            "orbitmoney://auth/callback?code=123&state=456",
            "app.immich:///oauth-callback?code=789&state=012"
        )
        for (url in blockedUrls) {
            val scheme = java.net.URI.create(url).scheme
            assertFalse(
                "Normal tab should block tapped $url under ALWAYS_IN_SWIFTFOX",
                SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox(
                    scheme = scheme,
                    fallbackUrl = null,
                    openedFromExternalApp = false,
                    url = url
                )
            )
            assertFalse(
                "Normal tab should block non-gesture redirect to $url",
                SwiftfoxWebViewClient.shouldAllowNonHttpNavigationWithoutGesture(
                    scheme = scheme,
                    url = url,
                    isForMainFrame = true,
                    openedFromExternalApp = false
                )
            )
            assertFalse(
                "Normal tab should not auto-close on launch for $url",
                SwiftfoxWebViewClient.shouldCloseTabOnExternalAppLaunch(
                    openedFromExternalApp = false,
                    scheme = scheme,
                    fallbackUrl = null,
                    url = url
                )
            )
        }
    }

    @Test
    fun externallyOpenedTabAllowsOAuthCallbackSchemesWhileBlockingDangerousAndNonAuthSchemes() {
        val oauthCallbacks = listOf(
            "overbayhome://auth/callback?code=abc123&state=xyz789",
            "OVERBAYHOME://auth/callback?error=access_denied&state=xyz789",
            "orbitmoney://auth/callback?code=456&state=def",
            "app.immich:///oauth-callback?code=789&state=ghi",
            "APP.IMMICH:///oauth-callback?code=789&state=ghi",
            "myapp://done#access_token=tok123&token_type=Bearer",
            "customapp://complete?code=xyz987"
        )
        for (url in oauthCallbacks) {
            val scheme = java.net.URI.create(url).scheme
            assertTrue(
                "External-app tab should allow main-frame OAuth redirect without gesture for $url",
                SwiftfoxWebViewClient.shouldAllowNonHttpNavigationWithoutGesture(
                    scheme = scheme,
                    url = url,
                    isForMainFrame = true,
                    openedFromExternalApp = true
                )
            )
            assertFalse(
                "Subframe OAuth redirect should stay blocked even on external-app tab for $url",
                SwiftfoxWebViewClient.shouldAllowNonHttpNavigationWithoutGesture(
                    scheme = scheme,
                    url = url,
                    isForMainFrame = false,
                    openedFromExternalApp = true
                )
            )
            assertTrue(
                "External-app tab should prompt under ALWAYS_IN_SWIFTFOX for $url without fallback",
                SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox(
                    scheme = scheme,
                    fallbackUrl = null,
                    openedFromExternalApp = true,
                    url = url
                )
            )
            assertFalse(
                "External-app tab should prefer http(s) fallback over prompting for $url",
                SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox(
                    scheme = scheme,
                    fallbackUrl = "https://auth.overbay.app/done",
                    openedFromExternalApp = true,
                    url = url
                )
            )
            assertTrue(
                "External-app OAuth callback should mark tab for close-on-launch for $url",
                SwiftfoxWebViewClient.shouldCloseTabOnExternalAppLaunch(
                    openedFromExternalApp = true,
                    scheme = scheme,
                    fallbackUrl = null,
                    url = url
                )
            )
            assertTrue(SwiftfoxWebViewClient.isEligibleExternalAppCallbackScheme(scheme))
        }

        // Non-auth app deep links (e.g., Reddit/Spotify/Discord opened from a Gmail/Messages article)
        // stay blocked from gesture-less redirects, ALWAYS_IN_SWIFTFOX prompts, and silent tab closure.
        val nonAuthDeepLinks = listOf(
            "reddit://r/android",
            "spotify://track/4cOdK2wGLETKBW3PvgPWqT",
            "discord://channels/12345/67890",
            "youtube://watch?v=dQw4w9WgXcQ",
            "tiktok://video/123456"
        )
        for (url in nonAuthDeepLinks) {
            val scheme = java.net.URI.create(url).scheme
            assertFalse(
                "External-app tab must block non-gesture redirect for non-auth deep link $url",
                SwiftfoxWebViewClient.shouldAllowNonHttpNavigationWithoutGesture(
                    scheme = scheme,
                    url = url,
                    isForMainFrame = true,
                    openedFromExternalApp = true
                )
            )
            assertFalse(
                "External-app tab must block ALWAYS_IN_SWIFTFOX prompt for non-auth deep link $url",
                SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox(
                    scheme = scheme,
                    fallbackUrl = null,
                    openedFromExternalApp = true,
                    url = url
                )
            )
            assertFalse(
                "External-app tab must not silently close tab for non-auth deep link $url",
                SwiftfoxWebViewClient.shouldCloseTabOnExternalAppLaunch(
                    openedFromExternalApp = true,
                    scheme = scheme,
                    fallbackUrl = null,
                    url = url
                )
            )
        }

        // Dangerous, local, store, and intent schemes remain blocked on tap and redirect
        val blockedSchemes = listOf(
            "file",
            "content",
            "javascript",
            "market",
            "intent",
            "android-app",
            "about",
            "data",
            "blob",
            "http",
            "https",
            "",
            "123bad",
            null
        )
        for (scheme in blockedSchemes) {
            val authShapedUrl = if (scheme.isNullOrBlank()) "auth/callback?code=1" else "$scheme://auth/callback?code=1"
            assertFalse(
                "External-app tab must block non-gesture redirect for scheme=$scheme",
                SwiftfoxWebViewClient.shouldAllowNonHttpNavigationWithoutGesture(
                    scheme = scheme,
                    url = authShapedUrl,
                    isForMainFrame = true,
                    openedFromExternalApp = true
                )
            )
            assertFalse(
                "External-app tab must block ALWAYS_IN_SWIFTFOX prompt for scheme=$scheme",
                SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox(
                    scheme = scheme,
                    fallbackUrl = null,
                    openedFromExternalApp = true,
                    url = authShapedUrl
                )
            )
        }

        // System utility schemes still require a user gesture (no auto-dial/auto-email redirects)
        for (utility in listOf("tel", "mailto", "sms", "smsto", "geo")) {
            val utilityUrl = "$utility:auth/callback?code=1"
            assertFalse(
                SwiftfoxWebViewClient.shouldAllowNonHttpNavigationWithoutGesture(
                    scheme = utility,
                    url = utilityUrl,
                    isForMainFrame = true,
                    openedFromExternalApp = true
                )
            )
            assertTrue(
                SwiftfoxWebViewClient.shouldPromptNonHttpUnderAlwaysInSwiftfox(
                    scheme = utility,
                    fallbackUrl = null,
                    openedFromExternalApp = true,
                    url = utilityUrl
                )
            )
            assertFalse(SwiftfoxWebViewClient.isEligibleExternalAppCallbackScheme(utility))
        }
    }

    @Test
    fun nonGestureRedirectsNeverAutoLaunchUnderNativeAppAndUseRootLocale() {
        assertEquals(
            ExternalAppLinkPolicy.ASK,
            SwiftfoxWebViewClient.resolveNonHttpEffectivePolicy(
                policy = ExternalAppLinkPolicy.NATIVE_APP,
                hasGesture = false
            )
        )
        assertEquals(
            ExternalAppLinkPolicy.NATIVE_APP,
            SwiftfoxWebViewClient.resolveNonHttpEffectivePolicy(
                policy = ExternalAppLinkPolicy.NATIVE_APP,
                hasGesture = true
            )
        )
        assertEquals(
            ExternalAppLinkPolicy.ASK,
            SwiftfoxWebViewClient.resolveNonHttpEffectivePolicy(
                policy = ExternalAppLinkPolicy.ASK,
                hasGesture = false
            )
        )
        assertEquals(
            ExternalAppLinkPolicy.ALWAYS_IN_SWIFTFOX,
            SwiftfoxWebViewClient.resolveNonHttpEffectivePolicy(
                policy = ExternalAppLinkPolicy.ALWAYS_IN_SWIFTFOX,
                hasGesture = false
            )
        )

        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale("tr", "TR"))
            val url = "APP.IMMICH:///oauth-callback?code=789&state=ghi"
            assertTrue(
                SwiftfoxWebViewClient.shouldAllowNonHttpNavigationWithoutGesture(
                    scheme = "APP.IMMICH",
                    url = url,
                    isForMainFrame = true,
                    openedFromExternalApp = true
                )
            )
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun resolveExternalAppPromptActionCoversCloseFallbackAndErrorBranches() {
        assertEquals(
            ExternalAppPromptResolution.CloseExternalTab("tab-1"),
            resolveExternalAppPromptAction(
                openNative = true,
                launched = true,
                closeTabOnLaunch = true,
                targetTabId = "tab-1",
                targetTabOpenedFromExternalApp = true,
                fallbackUrl = null,
                appLabel = "Overbay Home"
            )
        )
        assertEquals(
            ExternalAppPromptResolution.None,
            resolveExternalAppPromptAction(
                openNative = true,
                launched = true,
                closeTabOnLaunch = false,
                targetTabId = "tab-1",
                targetTabOpenedFromExternalApp = true,
                fallbackUrl = null,
                appLabel = "Spotify"
            )
        )
        assertEquals(
            ExternalAppPromptResolution.None,
            resolveExternalAppPromptAction(
                openNative = true,
                launched = true,
                closeTabOnLaunch = true,
                targetTabId = "tab-1",
                targetTabOpenedFromExternalApp = false,
                fallbackUrl = null,
                appLabel = "Overbay Home"
            )
        )
        assertEquals(
            ExternalAppPromptResolution.LoadFallback("tab-1", "https://auth.overbay.app/done"),
            resolveExternalAppPromptAction(
                openNative = true,
                launched = false,
                closeTabOnLaunch = false,
                targetTabId = "tab-1",
                targetTabOpenedFromExternalApp = true,
                fallbackUrl = "https://auth.overbay.app/done",
                appLabel = "Overbay Home"
            )
        )
        assertEquals(
            ExternalAppPromptResolution.ShowLaunchFailed("Overbay Home"),
            resolveExternalAppPromptAction(
                openNative = true,
                launched = false,
                closeTabOnLaunch = true,
                targetTabId = "tab-1",
                targetTabOpenedFromExternalApp = true,
                fallbackUrl = null,
                appLabel = "Overbay Home"
            )
        )
        assertEquals(
            ExternalAppPromptResolution.LoadFallback("tab-1", "https://example.com/fallback"),
            resolveExternalAppPromptAction(
                openNative = false,
                launched = false,
                closeTabOnLaunch = false,
                targetTabId = "tab-1",
                targetTabOpenedFromExternalApp = false,
                fallbackUrl = "https://example.com/fallback",
                appLabel = "Reddit"
            )
        )
        assertEquals(
            ExternalAppPromptResolution.None,
            resolveExternalAppPromptAction(
                openNative = false,
                launched = false,
                closeTabOnLaunch = true,
                targetTabId = "tab-1",
                targetTabOpenedFromExternalApp = true,
                fallbackUrl = null,
                appLabel = "Overbay Home"
            )
        )
    }

    @Test
    fun dragReorderControllerCancelDragUnblocksSourceSync() {
        val controller = DragReorderController<String>(
            keyOf = { it },
            axis = DragAxis.BOTH,
            onCommitOrder = {}
        )
        controller.syncFromSource(listOf("a", "b", "c"))
        controller.startDrag("a", haptic = null)
        assertEquals("a", controller.draggingKey)

        // While dragging, external sync is deferred
        controller.syncFromSource(listOf("x", "y"))
        assertEquals(listOf("a", "b", "c"), controller.items.toList())

        // Canceling drag clears draggingKey and lets syncFromSource apply immediately
        controller.cancelDrag()
        assertNull(controller.draggingKey)
        controller.syncFromSource(listOf("x", "y"))
        assertEquals(listOf("x", "y"), controller.items.toList())
    }

    @Test
    fun extractChromiumVersionAndDesktopUaBuildHonestTabletAndExplicitLinuxAgents() {
        val rawTabletUa = "Mozilla/5.0 (Linux; Android 15; Pixel Tablet Build/AP3A; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/151.0.7900.42 Mobile Safari/537.36"

        assertEquals("151" to "151.0.7900.42", BrowserSession.extractChromiumVersion(rawTabletUa))
        // Default Desktop mode uses an honest Android Tablet UA (strips ; wv, Version/4.0, and Mobile)
        assertEquals(
            "Mozilla/5.0 (Linux; Android 15; Pixel Tablet Build/AP3A) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/151.0.7900.42 Safari/537.36",
            BrowserSession.buildDesktopUserAgent(rawTabletUa)
        )
        // Explicit Linux Desktop escape hatch preserves real Chromium major version
        assertEquals(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/151.0.0.0 Safari/537.36",
            BrowserSession.buildLinuxDesktopUserAgent(rawTabletUa)
        )
        assertNull(BrowserSession.extractChromiumVersion("CustomAgent/1.0"))
        assertEquals(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36",
            BrowserSession.buildLinuxDesktopUserAgent("CustomAgent/1.0")
        )
    }

    @Test
    fun userAgentMetadataSyncsHonestTabletLinuxAndCustomClientHints() {
        val rawTabletUa = "Mozilla/5.0 (Linux; Android 15; Pixel Tablet Build/AP3A; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/151.0.7900.42 Safari/537.36"
        val baseWebViewMetadata = UserAgentMetadata.Builder()
            .setBrandVersionList(
                listOf(
                    UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Not(A:Brand")
                        .setMajorVersion("99")
                        .setFullVersion("99.0.0.0")
                        .build(),
                    UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Android WebView")
                        .setMajorVersion("151")
                        .setFullVersion("151.0.7900.42")
                        .build(),
                    UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Chromium")
                        .setMajorVersion("151")
                        .setFullVersion("151.0.7900.42")
                        .build()
                )
            )
            .setFullVersion("151.0.7900.42")
            .setPlatform("Android")
            .setPlatformVersion("15.0.0")
            .setArchitecture("")
            .setModel("Pixel Tablet")
            .setMobile(false)
            .setBitness(UserAgentMetadata.BITNESS_DEFAULT)
            .build()

        // Default Desktop mode keeps honest Android platform & model while setting mobile = false
        val desktopMeta = BrowserSession.buildDesktopUserAgentMetadata(
            rawUa = rawTabletUa,
            baseMetadata = baseWebViewMetadata,
            includeDesktopFormFactor = false
        )
        val desktopBrands = desktopMeta.brandVersionList.associateBy { it.brand }
        assertFalse(desktopBrands.containsKey("Android WebView"))
        assertEquals("151", desktopBrands["Google Chrome"]?.majorVersion)
        assertEquals("151", desktopBrands["Chromium"]?.majorVersion)
        assertEquals("99", desktopBrands["Not(A:Brand"]?.majorVersion)
        assertEquals("Android", desktopMeta.platform)
        assertEquals("15.0.0", desktopMeta.platformVersion)
        assertEquals("Pixel Tablet", desktopMeta.model)
        assertFalse(desktopMeta.isMobile)

        // Explicit Linux spoof preset sets Linux x86_64
        val linuxMeta = BrowserSession.buildLinuxDesktopUserAgentMetadata(
            rawUa = rawTabletUa,
            baseMetadata = baseWebViewMetadata,
            includeDesktopFormFactor = false
        )
        assertEquals("Linux", linuxMeta.platform)
        assertEquals("x86", linuxMeta.architecture)
        assertEquals(64, linuxMeta.bitness)
        assertEquals("", linuxMeta.model)
        assertFalse(linuxMeta.isMobile)

        // Custom UA aligns platform & mobile hint instead of leaking Android WebView
        val iosMeta = BrowserSession.buildCustomUserAgentMetadata(
            customUa = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_3 like Mac OS X) Mobile/15E148 Safari/604.1",
            rawUa = rawTabletUa,
            baseMetadata = baseWebViewMetadata,
            includeFormFactors = false
        )
        assertFalse(iosMeta.brandVersionList.any { it.brand == "Android WebView" })
        assertEquals("iOS", iosMeta.platform)
        assertTrue(iosMeta.isMobile)

        val mobileMeta = BrowserSession.buildMobileUserAgentMetadata(
            rawUa = rawTabletUa,
            baseMetadata = baseWebViewMetadata
        )!!
        val mobileBrands = mobileMeta.brandVersionList.associateBy { it.brand }
        assertFalse(mobileBrands.containsKey("Android WebView"))
        assertEquals("151", mobileBrands["Google Chrome"]?.majorVersion)
        assertTrue(mobileMeta.isMobile)
    }

    @Test
    fun buildDesktopUserAgentMetadataFallsBackWhenBaseMetadataIsNull() {
        val rawTabletUa = "Mozilla/5.0 (Linux; Android 15; Pixel Tablet) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/149.0.1234.5 Safari/537.36"
        val desktopMeta = BrowserSession.buildDesktopUserAgentMetadata(
            rawUa = rawTabletUa,
            baseMetadata = null,
            includeDesktopFormFactor = false
        )
        val desktopBrands = desktopMeta.brandVersionList.associateBy { it.brand }
        assertEquals("149", desktopBrands["Google Chrome"]?.majorVersion)
        assertEquals("149.0.1234.5", desktopBrands["Google Chrome"]?.fullVersion)
        assertEquals("149", desktopBrands["Chromium"]?.majorVersion)
        assertEquals("Android", desktopMeta.platform)
        assertFalse(desktopMeta.isMobile)
    }

    @Test
    fun wideViewportScriptTargets1120pxAndStopsObserverOnLoad() {
        val js = app.overbay.swiftfox.engine.ScriptInjector.buildEnsureWideViewportScript(1120)
        assertTrue(js.contains("width=1120"))
        assertTrue(js.contains("stopObserver"))
        assertTrue(js.contains("document.head || document.documentElement"))
    }
}
