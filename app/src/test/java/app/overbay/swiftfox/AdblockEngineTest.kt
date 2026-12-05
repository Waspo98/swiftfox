package app.overbay.swiftfox

import app.overbay.swiftfox.data.db.FilterListEntity
import app.overbay.swiftfox.features.adblock.AdblockEngine
import app.overbay.swiftfox.features.adblock.BuiltInFilterLists
import app.overbay.swiftfox.features.adblock.FallbackKotlinAdblockMatcher
import app.overbay.swiftfox.features.adblock.ServiceWorkerAdblockHelper
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdblockEngineTest {

    @Test
    fun infersResourceTypeFromHeadersAndUrlExtension() {
        val engine = AdblockEngine.createForTesting("")

        assertEquals(
            "script",
            engine.inferResourceType(
                "https://cdn.example.com/bundle",
                mapOf("sec-fetch-dest" to "script")
            )
        )
        assertEquals(
            "stylesheet",
            engine.inferResourceType(
                "https://cdn.example.com/asset",
                mapOf("Sec-Fetch-Dest" to "style")
            )
        )
        assertEquals(
            "image",
            engine.inferResourceType(
                "https://cdn.example.com/photo",
                mapOf("Accept" to "image/avif,image/webp,*/*")
            )
        )
        assertEquals(
            "script",
            engine.inferResourceType("https://cdn.example.com/app.js?v=123", emptyMap())
        )
        assertEquals(
            "stylesheet",
            engine.inferResourceType("https://cdn.example.com/main.css", emptyMap())
        )
        assertEquals(
            "image",
            engine.inferResourceType("https://cdn.example.com/logo.webp", emptyMap())
        )
        assertEquals(
            "font",
            engine.inferResourceType("https://cdn.example.com/roboto.woff2", emptyMap())
        )
        assertEquals(
            "media",
            engine.inferResourceType("https://cdn.example.com/stream.m3u8", emptyMap())
        )
        assertEquals(
            "xmlhttprequest",
            engine.inferResourceType(
                "https://api.example.com/data",
                mapOf("Sec-Fetch-Dest" to "empty")
            )
        )
        assertEquals(
            "other",
            engine.inferResourceType("https://example.com", emptyMap())
        )
        // HTML Accept header containing image/webp must classify as subdocument, not image
        assertEquals(
            "subdocument",
            engine.inferResourceType(
                "https://example.com/embed",
                mapOf("Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8")
            )
        )
    }

    @Test
    fun fallbackMatcherHandlesDomainBlockAndExceptionRules() {
        val rules = """
            ! Starter test rules
            ||doubleclick.net^
            ||ads.example.com^
            @@||safe.ads.example.com^
            ||tracker.test/pixel.js${'$'}third-party
        """.trimIndent()

        val matcher = FallbackKotlinAdblockMatcher(rules)

        assertTrue(
            matcher.checkNetworkRequest(
                url = "https://ad.doubleclick.net/pixel.js",
                sourceUrl = "https://news.example.org/article",
                requestType = "script"
            )
        )
        assertFalse(
            matcher.checkNetworkRequest(
                url = "https://notdoubleclick.net/app.js",
                sourceUrl = "https://news.example.org/article",
                requestType = "script"
            )
        )
        assertTrue(
            matcher.checkNetworkRequest(
                url = "https://ads.example.com/banner.png",
                sourceUrl = "https://news.example.org/",
                requestType = "image"
            )
        )
        assertFalse(
            matcher.checkNetworkRequest(
                url = "https://safe.ads.example.com/script.js",
                sourceUrl = "https://news.example.org/",
                requestType = "script"
            )
        )
        assertTrue(
            matcher.checkNetworkRequest(
                url = "https://tracker.test/pixel.js?uid=1",
                sourceUrl = "https://news.example.org/",
                requestType = "script"
            )
        )
        assertFalse(
            matcher.checkNetworkRequest(
                url = "https://tracker.test/pixel.js?uid=1",
                sourceUrl = "https://tracker.test/home",
                requestType = "script"
            )
        )
    }

    @Test
    fun fallbackMatcherHandlesGlobalAndDomainCosmeticSelectors() {
        val rules = """
            ##.ad-banner
            ##.sponsored-slot
            example.com##.promo
            other.org##.only-other
        """.trimIndent()

        val matcher = FallbackKotlinAdblockMatcher(rules)

        val exampleCosmetic = matcher.cosmeticResources("https://sub.example.com/page")
        assertFalse(exampleCosmetic.css.contains(".ad-banner"))
        assertFalse(exampleCosmetic.css.contains(".sponsored-slot"))
        assertTrue(exampleCosmetic.css.contains(".promo"))
        assertFalse(exampleCosmetic.css.contains(".only-other"))
        assertTrue(exampleCosmetic.css.contains("{display:none!important}"))

        val genericCss = matcher.hiddenClassIdCss(
            classes = listOf("ad-banner", "sponsored-slot", "safe-card"),
            ids = emptyList(),
            exceptions = exampleCosmetic.exceptions.toSet()
        )
        assertTrue(genericCss.contains(".ad-banner{display:none!important}"))
        assertTrue(genericCss.contains(".sponsored-slot{display:none!important}"))
        assertFalse(genericCss.contains(".safe-card"))
    }

    @Test
    fun exemptsLanLocalhostAndNonHttpSchemes() {
        val engine = AdblockEngine.createForTesting(
            """
            ||localhost^
            ||192.168.1.10^
            ||overbay.home^
            ||doubleclick.net^
            ##.ad-banner
            """.trimIndent()
        )

        assertFalse(
            engine.shouldBlock(
                requestUrl = "http://localhost:3000/ads.js",
                pageUrl = "http://localhost:3000/",
                resourceType = "script",
                globalEnabled = true,
                siteDisabled = false
            )
        )
        assertFalse(
            engine.shouldBlock(
                requestUrl = "http://192.168.1.10:8080/tracker.js",
                pageUrl = "http://192.168.1.10:8080/",
                resourceType = "script",
                globalEnabled = true,
                siteDisabled = false
            )
        )
        assertFalse(
            engine.shouldBlock(
                requestUrl = "https://stats.overbay.home/script.js",
                pageUrl = "https://dash.overbay.home/",
                resourceType = "script",
                globalEnabled = true,
                siteDisabled = false
            )
        )
        assertFalse(
            engine.shouldBlock(
                requestUrl = "data:text/javascript,alert(1)",
                pageUrl = "https://example.com/",
                resourceType = "script",
                globalEnabled = true,
                siteDisabled = false
            )
        )
        assertTrue(
            engine.shouldBlock(
                requestUrl = "https://doubleclick.net/ads.js",
                pageUrl = "https://example.com/",
                resourceType = "script",
                globalEnabled = true,
                siteDisabled = false
            )
        )
        assertFalse(
            engine.shouldBlock(
                requestUrl = "https://doubleclick.net/ads.js",
                pageUrl = "https://example.com/",
                resourceType = "script",
                globalEnabled = true,
                siteDisabled = true
            )
        )
        assertEquals(
            "",
            engine.cosmeticForUrl(
                url = "http://192.168.1.10:8080/",
                globalEnabled = true,
                cosmeticEnabled = true,
                siteDisabled = false
            ).css
        )
    }

    @Test
    fun fallbackMatcherParsesDomainAndTypeModifiersAndMultiPartTlds() {
        val rules = """
            ||cdn.tracker.net^${'$'}script,domain=news.example.com|~safe.news.example.com
            ||ads.co.uk/pixel.js${'$'}third-party
            ||good.example.com^${'$'}badfilter
            ||good.example.com^${'$'}csp=script-src 'none'
            ||good.example.com^${'$'}redirect=noopjs
        """.trimIndent()

        val matcher = FallbackKotlinAdblockMatcher(rules)

        // Domain + script match
        assertTrue(
            matcher.checkNetworkRequest(
                url = "https://cdn.tracker.net/t.js",
                sourceUrl = "https://news.example.com/post",
                requestType = "script"
            )
        )
        // Wrong resource type -> not blocked
        assertFalse(
            matcher.checkNetworkRequest(
                url = "https://cdn.tracker.net/logo.png",
                sourceUrl = "https://news.example.com/post",
                requestType = "image"
            )
        )
        // Negated domain -> not blocked
        assertFalse(
            matcher.checkNetworkRequest(
                url = "https://cdn.tracker.net/t.js",
                sourceUrl = "https://safe.news.example.com/post",
                requestType = "script"
            )
        )
        // Unrelated domain -> not blocked
        assertFalse(
            matcher.checkNetworkRequest(
                url = "https://cdn.tracker.net/t.js",
                sourceUrl = "https://other.org/",
                requestType = "script"
            )
        )
        // Multi-part public suffix: bbc.co.uk vs ads.co.uk MUST be third-party!
        assertTrue(
            matcher.checkNetworkRequest(
                url = "https://ads.co.uk/pixel.js",
                sourceUrl = "https://www.bbc.co.uk/news",
                requestType = "script"
            )
        )
        // Same registrable site under .co.uk is first-party -> allowed
        assertFalse(
            matcher.checkNetworkRequest(
                url = "https://ads.co.uk/pixel.js",
                sourceUrl = "https://sub.ads.co.uk/home",
                requestType = "script"
            )
        )
        // Unsupported modifiers ($badfilter, $csp, $redirect) must not become blanket blocks
        assertFalse(
            matcher.checkNetworkRequest(
                url = "https://good.example.com/app.js",
                sourceUrl = "https://other.org/",
                requestType = "script"
            )
        )
    }

    @Test
    fun fallbackMatcherIsolatesCosmeticRulesSkipsProceduralAndSupportsGenericLookup() {
        val rules = """
            ##.generic-ad
            ###banner-slot
            ##div:has-text(Sponsored)
            ##.promo:style(opacity:0)
            example.com#@#.generic-ad
            example.com##.site-specific
        """.trimIndent()

        val matcher = FallbackKotlinAdblockMatcher(rules)
        val payload = matcher.cosmeticResources("https://example.com/article")

        assertTrue(payload.css.contains(".site-specific{display:none!important}"))
        assertFalse(payload.css.contains(":has-text("))
        assertFalse(payload.css.contains(":style("))
        assertTrue(payload.exceptions.contains(".generic-ad"))

        val genericCss = matcher.hiddenClassIdCss(
            classes = listOf("generic-ad", "regular-card"),
            ids = listOf("banner-slot", "main"),
            exceptions = payload.exceptions.toSet()
        )
        assertTrue(genericCss.contains("#banner-slot{display:none!important}"))
        assertFalse(genericCss.contains(".generic-ad"))
    }

    @Test
    fun fallbackMatcherHandlesWwwNegationUnknownOptionsImportantPathBoundaryAndCssComments() {
        val rules = """
            ||cdn.tracker.net^${'$'}script,domain=news.example.com|~www.safe.news.example.com
            ||unknown-opt.test^${'$'}futuremodifier
            ||forced.test/ad.js${'$'}script,important
            @@||forced.test/ad.js^
            ||suffix.test/ad^
            example.com##.ad/*comment*/
            example.com##.good-hide
        """.trimIndent()

        val matcher = FallbackKotlinAdblockMatcher(rules)

        assertTrue(matcher.checkNetworkRequest("https://cdn.tracker.net/x.js", "https://news.example.com/", "script"))
        assertFalse(matcher.checkNetworkRequest("https://cdn.tracker.net/x.js", "https://safe.news.example.com/", "script"))
        assertFalse(matcher.checkNetworkRequest("https://unknown-opt.test/app.js", "https://example.com/", "script"))
        assertTrue(matcher.checkNetworkRequest("https://forced.test/ad.js", "https://example.com/", "script"))

        assertTrue(matcher.checkNetworkRequest("https://suffix.test/ad?v=1", "https://example.com/", "script"))
        assertTrue(matcher.checkNetworkRequest("https://suffix.test/ad/", "https://example.com/", "script"))
        assertFalse(matcher.checkNetworkRequest("https://suffix.test/admin.js", "https://example.com/", "script"))

        val css = matcher.cosmeticResources("https://example.com/").css
        assertTrue(css.contains(".good-hide{display:none!important}"))
        assertFalse(css.contains("/*comment*/"))
    }

    @Test
    fun fallbackMatcherPreservesImportantPrecedenceLenientUrlsAndBareHostPath() {
        val rules = """
            ||order.test/ad.js
            @@||order.test/ad.js^
            ||order.test/ad.js${'$'}script,important
            ||lenient.test/pixel^
            ||barehost.test/^
        """.trimIndent()

        val matcher = FallbackKotlinAdblockMatcher(rules)

        // Later $important rule must still override the exception rule even when an earlier non-important rule matched first
        assertTrue(matcher.checkNetworkRequest("https://order.test/ad.js", "https://example.com/", "script"))

        // Unencoded query characters (|, {, }) must still be parsed leniently and blocked
        assertTrue(
            matcher.checkNetworkRequest(
                url = "https://lenient.test/pixel?a=1|2&b={foo}",
                sourceUrl = "https://example.com/article?x={1}",
                requestType = "image"
            )
        )

        // Bare host URL normalizes rawPath to "/" so ||barehost.test/^ matches
        assertTrue(
            matcher.checkNetworkRequest(
                url = "https://barehost.test",
                sourceUrl = "https://example.com/",
                requestType = "script"
            )
        )
    }

    @Test
    fun builtInFilterListsReconcilesStaleAnnoyancesUrlAndSeedsNewDefaultLists() {
        val annoyancesDef = BuiltInFilterLists.defaults.first { it.id == BuiltInFilterLists.ID_UBO_ANNOYANCES }
        assertEquals(
            "https://ublockorigin.github.io/uAssetsCDN/filters/annoyances.min.txt",
            annoyancesDef.url
        )
        val appBannersDef = BuiltInFilterLists.defaults.first { it.id == BuiltInFilterLists.ID_ADGUARD_MOBILE_APP_BANNERS }
        assertTrue(appBannersDef.enabled)
        val bpcDef = BuiltInFilterLists.defaults.first { it.id == BuiltInFilterLists.ID_BYPASS_PAYWALLS_CLEAN }
        assertFalse(bpcDef.enabled)

        // Legacy install with broken 404 annoyances-others.min.txt URL and user having enabled it
        val legacyLists = listOf(
            FilterListEntity(
                id = BuiltInFilterLists.ID_EASYLIST,
                name = "EasyList",
                url = "https://easylist.to/easylist/easylist.txt",
                enabled = true,
                isBuiltIn = true,
                ruleCount = 50000,
                lastUpdatedAt = 1700000000L
            ),
            FilterListEntity(
                id = BuiltInFilterLists.ID_EASYPRIVACY,
                name = "EasyPrivacy",
                url = "https://easylist.to/easylist/easyprivacy.txt",
                enabled = true,
                isBuiltIn = true
            ),
            FilterListEntity(
                id = BuiltInFilterLists.ID_UBO_FILTERS,
                name = "uBlock Origin Filters",
                url = "https://ublockorigin.github.io/uAssetsCDN/filters/filters.min.txt",
                enabled = true,
                isBuiltIn = true
            ),
            FilterListEntity(
                id = BuiltInFilterLists.ID_UBO_BADWARE,
                name = "uBlock Badware Risks",
                url = "https://ublockorigin.github.io/uAssetsCDN/filters/badware.min.txt",
                enabled = true,
                isBuiltIn = true
            ),
            FilterListEntity(
                id = BuiltInFilterLists.ID_UBO_ANNOYANCES,
                name = "uBlock Annoyances",
                url = "https://ublockorigin.github.io/uAssetsCDN/filters/annoyances-others.min.txt",
                enabled = true,
                isBuiltIn = true,
                etag = "\"stale\"",
                lastUpdatedAt = 1234L,
                lastError = "HTTP 404"
            )
        )

        val upserts = BuiltInFilterLists.computeReconciliationUpserts(legacyLists)
        val byId = upserts.associateBy { it.id }

        // Fixes broken uBlock Annoyances URL while keeping user's enabled=true and clearing 404 error
        val fixedAnnoyances = byId[BuiltInFilterLists.ID_UBO_ANNOYANCES]
        assertTrue(fixedAnnoyances != null)
        assertEquals(annoyancesDef.url, fixedAnnoyances!!.url)
        assertTrue(fixedAnnoyances.enabled)
        assertEquals(null, fixedAnnoyances.lastError)
        assertEquals(null, fixedAnnoyances.etag)
        assertEquals(0L, fixedAnnoyances.lastUpdatedAt)

        // Adds AdGuard Mobile App Banners enabled by default, and Bypass Paywalls Clean opt-in (disabled by default)
        assertEquals(true, byId[BuiltInFilterLists.ID_ADGUARD_MOBILE_APP_BANNERS]?.enabled)
        assertEquals(false, byId[BuiltInFilterLists.ID_BYPASS_PAYWALLS_CLEAN]?.enabled)

        // Once reconciled, user toggles (enabling BPC or disabling App Banners) must NOT be reverted
        val afterUserToggles = (legacyLists.filterNot { it.id in byId } + upserts).map {
            when (it.id) {
                BuiltInFilterLists.ID_BYPASS_PAYWALLS_CLEAN -> it.copy(enabled = true)
                BuiltInFilterLists.ID_ADGUARD_MOBILE_APP_BANNERS -> it.copy(enabled = false)
                else -> it
            }
        }
        assertTrue(BuiltInFilterLists.computeReconciliationUpserts(afterUserToggles).isEmpty())

        // Does not duplicate if user already manually added the same Bypass Paywalls URL as a custom list
        val withCustomBpc = legacyLists + FilterListEntity(
            id = "fl_custom_bpc",
            name = "My BPC",
            url = bpcDef.url,
            enabled = true,
            isBuiltIn = false
        )
        val upsertsWithCustom = BuiltInFilterLists.computeReconciliationUpserts(withCustomBpc)
        assertFalse(upsertsWithCustom.any { it.id == BuiltInFilterLists.ID_BYPASS_PAYWALLS_CLEAN })
    }

    @Test
    fun starterFiltersHideRecaptchaBadgeOnGoogleFiAndCommonMobileAppBanners() {
        val assetFile = listOf(
            File("src/main/assets/adblock/starter_filters.txt"),
            File("app/src/main/assets/adblock/starter_filters.txt")
        ).first { it.isFile }
        val matcher = FallbackKotlinAdblockMatcher(assetFile.readText())

        // Domain-specific rule fires at document-start for fi.google.com
        val fiCosmetic = matcher.cosmeticResources("https://fi.google.com/account")
        assertTrue(fiCosmetic.css.contains(".grecaptcha-badge{display:none!important}"))

        // Generic rule also hides .grecaptcha-badge on any other site
        val genericCss = matcher.hiddenClassIdCss(
            classes = listOf("grecaptcha-badge", "smartbanner"),
            ids = emptyList(),
            exceptions = emptySet()
        )
        assertTrue(genericCss.contains(".grecaptcha-badge{display:none!important}"))
        assertTrue(genericCss.contains(".smartbanner{display:none!important}"))

        // Reddit mobile xpromo app-banner rule fires on reddit.com
        val redditCosmetic = matcher.cosmeticResources("https://www.reddit.com/r/android/")
        assertTrue(redditCosmetic.css.contains("xpromo-app-selector{display:none!important}"))
    }

    @Test
    fun serviceWorkerAdblockHelperRespectsMainFrameGlobalAndSiteDisablePolicy() {
        val engine = AdblockEngine.createForTesting(
            """
            ||ads.example.com^
            ||tracker.test/pixel.js${'$'}third-party
            """.trimIndent()
        )
        val helper = ServiceWorkerAdblockHelper(engine)

        // Subresource fetched via Service Worker on an enabled host is blocked
        assertTrue(
            helper.shouldBlockServiceWorkerRequest(
                requestUrl = "https://tracker.test/pixel.js",
                isForMainFrame = false,
                headers = mapOf("Referer" to "https://news.example.org/story")
            )
        )

        // Top-level main-frame navigation must never be blocked by SW helper
        assertFalse(
            helper.shouldBlockServiceWorkerRequest(
                requestUrl = "https://ads.example.com/landing",
                isForMainFrame = true,
                headers = emptyMap()
            )
        )

        // Non-HTTP(S) URLs are ignored
        assertFalse(
            helper.shouldBlockServiceWorkerRequest(
                requestUrl = "data:text/javascript,console.log(1)",
                isForMainFrame = false,
                headers = emptyMap()
            )
        )

        // Per-site exception via normalized Origin/Referer disables SW blocking on that host
        helper.updatePolicy(globalEnabled = true, disabledHosts = setOf("news.example.org"))
        assertFalse(
            helper.shouldBlockServiceWorkerRequest(
                requestUrl = "https://tracker.test/pixel.js",
                isForMainFrame = false,
                headers = mapOf("Origin" to "https://www.news.example.org")
            )
        )

        // Global disable turns off SW blocking across all hosts
        helper.updatePolicy(globalEnabled = false, disabledHosts = emptySet())
        assertFalse(
            helper.shouldBlockServiceWorkerRequest(
                requestUrl = "https://ads.example.com/banner.js",
                isForMainFrame = false,
                headers = mapOf("Referer" to "https://other.example.org/")
            )
        )
    }

    @Test
    fun surrogateResponseDecodesBase64DataUriAndFallsBackWhenNull() {
        val b64 = java.util.Base64.getEncoder().encodeToString("window.ga=function(){};".toByteArray())
        val decoded = app.overbay.swiftfox.engine.SwiftfoxWebViewClient.decodeSurrogateDataUri(
            "data:application/javascript;base64,$b64"
        )!!
        assertEquals("application/javascript", decoded.mimeType)
        assertEquals("UTF-8", decoded.encoding)
        assertEquals("window.ga=function(){};", decoded.bytes.decodeToString())

        assertEquals(
            null,
            app.overbay.swiftfox.engine.SwiftfoxWebViewClient.decodeSurrogateDataUri(null)
        )
    }

    @Test
    fun infersXmlHttpRequestWhenSecFetchDestAbsentOnWebView() {
        val engine = AdblockEngine.createForTesting("")
        assertEquals(
            "xmlhttprequest",
            engine.inferResourceType(
                "https://www.nytimes.com/svc/onsite-messaging/query",
                mapOf("Accept" to "*/*")
            )
        )
        assertEquals(
            "xmlhttprequest",
            engine.inferResourceType(
                "https://api.example.com/v1/meter",
                mapOf("Accept" to "application/json, text/plain, */*")
            )
        )
        assertEquals(
            "xmlhttprequest",
            engine.inferResourceType(
                "https://meter-svc.nytimes.com/meter.js",
                mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "*/*")
            )
        )
        // Regular script tag with .js extension and Accept: */* must remain script
        assertEquals(
            "script",
            engine.inferResourceType(
                "https://cdn.example.com/app.js",
                mapOf("Accept" to "*/*")
            )
        )
    }
}
