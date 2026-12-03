package app.overbay.swiftfox

import app.overbay.swiftfox.data.prefs.BrowserSettings
import app.overbay.swiftfox.engine.NetworkErrorDiagnostics
import app.overbay.swiftfox.features.icons.FaviconRepository
import app.overbay.swiftfox.features.reader.ReaderBlock
import app.overbay.swiftfox.features.reader.ReaderHtmlParser
import app.overbay.swiftfox.features.sync.Sync15Transport
import app.overbay.swiftfox.features.webapps.WebAppDetector
import app.overbay.swiftfox.features.webapps.WebAppManifestParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Phase4FixesTest {

    @Test
    fun externalFaviconFallbackDefaultsToDisabled() {
        assertFalse(BrowserSettings().allowExternalFaviconFallback)
    }

    @Test
    fun faviconDiskCachePrunesOldestFilesAndChecksTtlAndSvg() {
        val dir = Files.createTempDirectory("sf_fav_prune_test").toFile()
        try {
            val f1 = File(dir, "a.png").apply { writeBytes(ByteArray(100)); setLastModified(1000L) }
            val f2 = File(dir, "b.png").apply { writeBytes(ByteArray(100)); setLastModified(2000L) }
            val f3 = File(dir, "c.png").apply { writeBytes(ByteArray(100)); setLastModified(3000L) }

            val deleted = FaviconRepository.pruneDiskCache(dir, maxFiles = 2, maxBytes = 250L)
            assertEquals(1, deleted)
            assertFalse(f1.exists())
            assertTrue(f2.exists())
            assertTrue(f3.exists())

            val now = 20_000_000_000L
            assertFalse(FaviconRepository.isDiskCacheEntryExpired(now - 1000L, nowMs = now))
            assertTrue(
                FaviconRepository.isDiskCacheEntryExpired(
                    now - FaviconRepository.DISK_CACHE_TTL_MS - 1L,
                    nowMs = now
                )
            )
            assertTrue(
                FaviconRepository.isSvgIconPayload(
                    url = "https://example.com/icon.svg",
                    contentType = "image/svg+xml",
                    bytes = "<svg></svg>".encodeToByteArray()
                )
            )
            assertFalse(
                FaviconRepository.isSvgIconPayload(
                    url = "https://example.com/icon.png",
                    contentType = "image/png",
                    bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
                )
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun readerHtmlParserPreservesInlineSpansInHeadingAndQuote() {
        val html = """
            <article>
              <h2>Hello <a href="https://example.com">World</a> <code>code</code></h2>
              <blockquote>Quote with <strong>bold</strong> and <a href="https://example.com/q">link</a></blockquote>
            </article>
        """.trimIndent()
        val blocks = ReaderHtmlParser.parse(html, baseUrl = "https://example.com/post")
        val heading = blocks.filterIsInstance<ReaderBlock.Heading>().first()
        val quote = blocks.filterIsInstance<ReaderBlock.Quote>().first()

        assertTrue(heading.runs.any { it.linkUrl == "https://example.com" })
        assertTrue(heading.runs.any { it.code && it.text == "code" })
        assertTrue(quote.runs.any { it.bold && it.text == "bold" })
        assertTrue(quote.runs.any { it.linkUrl == "https://example.com/q" })
    }

    @Test
    fun pwaOAuthRedirectIsNarrowedAndResolverIsTokenScoped() {
        assertFalse(
            WebAppManifestParser.isLikelyAuthOrOAuthRedirect(
                targetUrl = "https://news.ycombinator.com/item?id=1",
                isRedirect = true,
                hasGesture = false
            )
        )
        assertTrue(
            WebAppManifestParser.isLikelyAuthOrOAuthRedirect(
                targetUrl = "https://accounts.google.com/o/oauth2/v2/auth",
                isRedirect = false,
                hasGesture = true
            )
        )
        val script = WebAppDetector.buildResolveBeforeInstallChoiceScript(
            accepted = true,
            bridgeToken = "abcdef1234567890"
        )
        assertTrue(script.contains("__sfResolveInstallChoice_abcdef123456"))
        assertFalse(script.contains("window.__sfResolveInstallChoice "))
    }

    @Test
    fun privateDiagnosticsSkipsDeviceDnsLookup() {
        assertFalse(NetworkErrorDiagnostics.shouldRunDnsLookup(isPrivate = true, hasInternetConnectivity = true))
        assertFalse(NetworkErrorDiagnostics.shouldRunDnsLookup(isPrivate = false, hasInternetConnectivity = false))
        assertTrue(NetworkErrorDiagnostics.shouldRunDnsLookup(isPrivate = false, hasInternetConnectivity = true))
    }

    @Test
    fun sync15ParsesBackoffHeadersAndBuildsNewerQuery() {
        assertEquals(
            120L,
            Sync15Transport.parseBackoffSeconds("120", null, null, 200)
        )
        assertEquals(
            45L,
            Sync15Transport.parseBackoffSeconds(null, "45", null, 200)
        )
        assertEquals(
            300L,
            Sync15Transport.parseBackoffSeconds(null, null, "300", 503)
        )
        assertEquals(
            60L,
            Sync15Transport.parseBackoffSeconds(null, null, null, 429)
        )
        assertNull(Sync15Transport.parseBackoffSeconds(null, null, null, 200))

        val path = Sync15Transport.buildCollectionPath(
            collection = "bookmarks",
            limit = 500,
            newer = "1700000000.12",
            offset = "abc"
        )
        assertEquals("/storage/bookmarks?full=1&limit=500&newer=1700000000.12&offset=abc", path)
    }

    @Test
    fun sslErrorFilterAcceptsMainFrameAndRejectsThirdPartySubresources() {
        assertTrue(
            app.overbay.swiftfox.engine.SwiftfoxWebViewClient.isMainFrameSslError(
                failedUrl = "https://selfsigned.local/dashboard/",
                lastRequestedMainFrameUrl = "https://selfsigned.local/dashboard",
                committedMainFrameUrl = "https://example.com/",
                viewUrl = "https://example.com/"
            )
        )
        assertTrue(
            app.overbay.swiftfox.engine.SwiftfoxWebViewClient.isMainFrameSslError(
                failedUrl = "https://selfsigned.local/login",
                lastRequestedMainFrameUrl = "https://selfsigned.local/",
                committedMainFrameUrl = "https://example.com/",
                viewUrl = "https://example.com/"
            )
        )
        assertFalse(
            app.overbay.swiftfox.engine.SwiftfoxWebViewClient.isMainFrameSslError(
                failedUrl = "https://badcert-tracker.example.net/pixel.gif",
                lastRequestedMainFrameUrl = "https://legit.example.com/article",
                committedMainFrameUrl = "https://legit.example.com/article",
                viewUrl = "https://legit.example.com/article"
            )
        )
    }

    @Test
    fun standaloneDisplayModeShimMatchesExactQueriesOnly() {
        val shim = app.overbay.swiftfox.engine.ScriptInjector.buildStandaloneDisplayModeShimScript()
        assertTrue(shim.contains("q === '(display-mode:standalone)'"))
        assertTrue(shim.contains("q === '(display-mode:browser)'"))
        assertFalse(shim.contains("q.indexOf('(display-mode:standalone)')"))
        assertFalse(shim.contains("q.indexOf('(display-mode:browser)')"))
    }
}
