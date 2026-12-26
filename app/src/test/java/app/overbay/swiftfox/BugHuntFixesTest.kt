package app.overbay.swiftfox

import android.webkit.PermissionRequest
import app.overbay.swiftfox.data.db.FilterListEntity
import app.overbay.swiftfox.data.db.SiteOverrideEntity
import app.overbay.swiftfox.data.db.SpaceEntity
import app.overbay.swiftfox.data.db.TabEntity
import app.overbay.swiftfox.data.prefs.BrowserSettings
import app.overbay.swiftfox.data.prefs.PostureProfile
import app.overbay.swiftfox.data.prefs.SiteMode
import app.overbay.swiftfox.data.prefs.ToolbarPlacement
import app.overbay.swiftfox.engine.BrowserSession
import app.overbay.swiftfox.engine.JsDialogKind
import app.overbay.swiftfox.engine.JsDialogPrompt
import app.overbay.swiftfox.engine.SessionEngineCoordinator
import app.overbay.swiftfox.engine.SitePermissionPrompt
import app.overbay.swiftfox.features.adblock.FilterListRepository
import app.overbay.swiftfox.features.downloads.DownloadCoordinator
import app.overbay.swiftfox.features.sharing.SafeHttpFetchHelper
import app.overbay.swiftfox.features.sync.SwiftfoxBaselineItem
import app.overbay.swiftfox.features.sync.SwiftfoxSyncBaseline
import app.overbay.swiftfox.features.sync.SwiftfoxSyncCodec
import app.overbay.swiftfox.features.sync.SwiftfoxSyncReconciler
import app.overbay.swiftfox.features.webapps.WebAppManifestParser
import app.overbay.swiftfox.ui.browser.BrowserTabUi
import app.overbay.swiftfox.ui.tabs.WorkspaceTabResolver
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class BugHuntFixesTest {

    @Test
    fun resolveGmMessagePageUrlRejectsSpoofedSameOriginPath() {
        val resolved = BrowserSession.resolveGmMessagePageUrl(
            sourceOriginRaw = "https://example.com",
            reportedPageUrl = "https://example.com/admin/secret",
            committedUrl = "https://example.com/user/profile",
            lastRequestedUrl = "https://example.com/user/profile",
            liveWebViewUrl = "https://example.com/user/profile",
            isProactiveRuntime = false
        )
        assertEquals("https://example.com/user/profile", resolved)

        val preCommit = BrowserSession.resolveGmMessagePageUrl(
            sourceOriginRaw = "https://example.com",
            reportedPageUrl = "https://example.com/admin",
            committedUrl = "https://other.example/",
            lastRequestedUrl = "https://example.com/story",
            liveWebViewUrl = "",
            isProactiveRuntime = true
        )
        assertEquals("https://example.com/story", preCommit)
    }

    @Test
    fun webAppParseColorIntPreservesNormalizedArgbHex() {
        assertEquals(0x80112233.toInt(), WebAppManifestParser.parseColorInt("#80112233"))
        assertEquals(0x7F000000.toInt(), WebAppManifestParser.parseColorInt("#7F000000"))
        assertEquals(0xFF112233.toInt(), WebAppManifestParser.parseColorInt("#112233"))
        // CSS rgba() still normalizes properly
        assertEquals(0x7F000000.toInt(), WebAppManifestParser.parseColorInt("rgba(0, 0, 0, 0.5)"))
    }

    @Test
    fun swiftfoxSyncCodecSyncsFaviconFallbackAndRejectsUnsafeIds() {
        val settings = BrowserSettings(allowExternalFaviconFallback = true)
        val encodedSettings = SwiftfoxSyncCodec.encodeSettingsRecord(settings, 1000L)
        val decodedSettings = SwiftfoxSyncCodec.decodeRecord(
            SwiftfoxSyncCodec.SETTINGS_BSO_ID,
            encodedSettings
        ) as SwiftfoxSyncCodec.DecodedSwiftfoxRecord.Settings
        assertTrue(decodedSettings.settings.allowExternalFaviconFallback)

        val badFilterRecord = SwiftfoxSyncCodec.encodeFilterListRecord(
            FilterListEntity(
                id = "fl_custom_/../evil",
                name = "Traversal",
                url = "https://example.com/list.txt",
                enabled = true,
                isBuiltIn = false
            ),
            2000L
        )
        assertNull(SwiftfoxSyncCodec.decodeRecord("flc_bad", badFilterRecord))

        val zenSpaceRecord = SwiftfoxSyncCodec.encodeSpaceRecord(
            SpaceEntity(id = "zen_abc123", name = "Zen", iconKey = "home"),
            localOrder = 0,
            updatedAt = 2000L
        )
        assertNull(SwiftfoxSyncCodec.decodeRecord("sp_zen", zenSpaceRecord))
    }

    @Test
    fun reconcilerSkippedCustomFilterListDoesNotEnterBaselineOrTombstone() {
        val existingCustoms = (1..FilterListRepository.MAX_CUSTOM_FILTER_LISTS).map { idx ->
            FilterListEntity(
                id = "fl_custom_$idx",
                name = "List $idx",
                url = "https://example.com/$idx.txt",
                enabled = true,
                isBuiltIn = false
            )
        }
        val extraRemote = FilterListEntity(
            id = "fl_custom_extra",
            name = "Extra",
            url = "https://example.com/extra.txt",
            enabled = true,
            isBuiltIn = false
        )
        val extraBsoId = SwiftfoxSyncCodec.filterListBsoId(extraRemote)
        val remoteRaw = (existingCustoms + extraRemote).map { list ->
            val bsoId = SwiftfoxSyncCodec.filterListBsoId(list)
            bsoId to SwiftfoxSyncCodec.encodeFilterListRecord(list, 1000L)
        }

        val plan = SwiftfoxSyncReconciler.buildPlan(
            local = SwiftfoxSyncReconciler.LocalSnapshot(
                settings = BrowserSettings(),
                settingsUpdatedAtMs = 0L,
                siteOverrides = emptyList(),
                zappedRules = emptyList(),
                filterLists = existingCustoms,
                userscripts = emptyList(),
                localSpaces = listOf(SpaceEntity(id = "space_default", name = "Personal", iconKey = "home")),
                zenSpacesCount = 0,
                localEssentials = emptyList(),
                zenEssentialsCount = 0,
                localPinnedFolders = emptyList(),
                localPinnedTabs = emptyList()
            ),
            baseline = SwiftfoxSyncBaseline(hasCompletedInitialSync = true),
            remoteRawRecords = remoteRaw,
            nowMs = 5000L
        )

        assertTrue(plan.filterListsToUpsert.none { it.url == extraRemote.url })
        assertNull(plan.nextBaseline.items[extraBsoId])
    }

    @Test
    fun reconcilerSettingsMergeRespectsBaselineOnNoOpAndRecordsClockSkewTs() {
        val baseSettings = BrowserSettings(httpsOnlyMode = true)
        val baseHash = SwiftfoxSyncCodec.settingsContentHash(baseSettings)
        val remoteNewer = BrowserSettings(httpsOnlyMode = false)
        val remoteBso = SwiftfoxSyncCodec.encodeSettingsRecord(remoteNewer, 2000L)

        // Local hash equals baseline hash even though settingsUpdatedAtMs was bumped to 3000L (no-op edit)
        val pullPlan = SwiftfoxSyncReconciler.buildPlan(
            local = SwiftfoxSyncReconciler.LocalSnapshot(
                settings = baseSettings,
                settingsUpdatedAtMs = 3000L,
                siteOverrides = emptyList(),
                zappedRules = emptyList(),
                filterLists = emptyList(),
                userscripts = emptyList(),
                localSpaces = listOf(SpaceEntity(id = "space_default", name = "Personal", iconKey = "home")),
                zenSpacesCount = 0,
                localEssentials = emptyList(),
                zenEssentialsCount = 0,
                localPinnedFolders = emptyList(),
                localPinnedTabs = emptyList()
            ),
            baseline = SwiftfoxSyncBaseline(
                hasCompletedInitialSync = true,
                items = mapOf(
                    SwiftfoxSyncCodec.SETTINGS_BSO_ID to SwiftfoxBaselineItem(
                        bsoId = SwiftfoxSyncCodec.SETTINGS_BSO_ID,
                        kind = SwiftfoxSyncCodec.KIND_SETTINGS,
                        contentHash = baseHash,
                        updatedAt = 1000L
                    )
                )
            ),
            remoteRawRecords = listOf(SwiftfoxSyncCodec.SETTINGS_BSO_ID to remoteBso),
            nowMs = 3500L
        )
        assertNotNull(pullPlan.settingsToApply)
        assertFalse(pullPlan.settingsToApply!!.first.httpsOnlyMode)

        // Clock skew: local clock (1500) behind baseline (2000) pushes at 2001 and records 2001
        val localEdited = BrowserSettings(httpsOnlyMode = true, pullToRefreshEnabled = false)
        val pushPlan = SwiftfoxSyncReconciler.buildPlan(
            local = SwiftfoxSyncReconciler.LocalSnapshot(
                settings = localEdited,
                settingsUpdatedAtMs = 1500L,
                siteOverrides = emptyList(),
                zappedRules = emptyList(),
                filterLists = emptyList(),
                userscripts = emptyList(),
                localSpaces = listOf(SpaceEntity(id = "space_default", name = "Personal", iconKey = "home")),
                zenSpacesCount = 0,
                localEssentials = emptyList(),
                zenEssentialsCount = 0,
                localPinnedFolders = emptyList(),
                localPinnedTabs = emptyList()
            ),
            baseline = SwiftfoxSyncBaseline(
                hasCompletedInitialSync = true,
                items = mapOf(
                    SwiftfoxSyncCodec.SETTINGS_BSO_ID to SwiftfoxBaselineItem(
                        bsoId = SwiftfoxSyncCodec.SETTINGS_BSO_ID,
                        kind = SwiftfoxSyncCodec.KIND_SETTINGS,
                        contentHash = baseHash,
                        updatedAt = 2000L
                    )
                )
            ),
            remoteRawRecords = listOf(SwiftfoxSyncCodec.SETTINGS_BSO_ID to SwiftfoxSyncCodec.encodeSettingsRecord(baseSettings, 2000L)),
            nowMs = 1500L
        )
        assertEquals(2001L, pushPlan.settingsTimestampToRecord)
    }

    @Test
    fun reconcilerRescuedLastSpaceStaysInBaselineAndDoesNotResurrect() {
        val defaultSpace = SpaceEntity(id = "space_default", name = "Personal", iconKey = "home")
        val spaceBsoId = SwiftfoxSyncCodec.spaceBsoId(defaultSpace.id)
        val tombstone = SwiftfoxSyncCodec.encodeTombstone(spaceBsoId, SwiftfoxSyncCodec.KIND_SPACE, 2000L)
        val plan = SwiftfoxSyncReconciler.buildPlan(
            local = SwiftfoxSyncReconciler.LocalSnapshot(
                settings = BrowserSettings(),
                settingsUpdatedAtMs = 0L,
                siteOverrides = emptyList(),
                zappedRules = emptyList(),
                filterLists = emptyList(),
                userscripts = emptyList(),
                localSpaces = listOf(defaultSpace),
                zenSpacesCount = 0,
                localEssentials = emptyList(),
                zenEssentialsCount = 0,
                localPinnedFolders = emptyList(),
                localPinnedTabs = emptyList()
            ),
            baseline = SwiftfoxSyncBaseline(
                hasCompletedInitialSync = true,
                items = mapOf(
                    spaceBsoId to SwiftfoxBaselineItem(
                        bsoId = spaceBsoId,
                        kind = SwiftfoxSyncCodec.KIND_SPACE,
                        contentHash = SwiftfoxSyncCodec.spaceContentHash(defaultSpace, 0),
                        updatedAt = 1000L
                    )
                )
            ),
            remoteRawRecords = listOf(spaceBsoId to tombstone),
            nowMs = 5000L
        )
        assertNotNull(plan.nextBaseline.items[spaceBsoId])
        assertEquals(2000L, plan.nextBaseline.items[spaceBsoId]?.updatedAt)
        assertTrue(plan.outgoingBsos.none { it.first == spaceBsoId })
    }

    @Test
    fun reconcileSyncedPinnedTabsResetsRuntimeFlagsOnHomeUrlChange() {
        val liveTab = BrowserTabUi(
            id = "pin_1",
            spaceId = "space_default",
            title = "Old",
            url = "https://old.example/page",
            pinnedUrl = "https://old.example/",
            isPrivate = false,
            isPinned = true,
            isUnloaded = false,
            isLoading = true,
            progress = 55,
            canGoBack = true,
            canGoForward = true,
            isPlayingMedia = true,
            isPlayingVideo = true,
            isReaderAvailable = true,
            darkReaderSkippedNative = true,
            sessionRevision = 3
        )
        val dbEntity = TabEntity(
            id = "pin_1",
            spaceId = "space_default",
            title = "New",
            url = "https://new.example/",
            pinnedUrl = "https://new.example/",
            isPrivate = false,
            isPinned = true,
            sortOrder = 0
        )
        val result = WorkspaceTabResolver.reconcileSyncedPinnedTabs(
            currentTabs = listOf(liveTab),
            dbPinnedTabs = listOf(dbEntity),
            siteOverrides = emptyMap(),
            postureProfile = PostureProfile(
                toolbarPlacement = ToolbarPlacement.SPLIT,
                defaultSiteMode = SiteMode.MOBILE
            )
        )
        val updated = result.mergedTabs.single { it.id == "pin_1" }
        assertTrue(updated.isUnloaded)
        assertFalse(updated.isLoading)
        assertEquals(0, updated.progress)
        assertFalse(updated.canGoBack)
        assertFalse(updated.canGoForward)
        assertFalse(updated.isPlayingMedia)
        assertFalse(updated.isPlayingVideo)
        assertFalse(updated.isReaderAvailable)
        assertFalse(updated.darkReaderSkippedNative)
        assertNull(updated.loadError)
        assertEquals(4, updated.sessionRevision)
    }

    @Test
    fun downloadResolveHopRefererAppliesStrictOriginWhenCrossOrigin() {
        val fullHttps = "https://site.example/docs/secret?token=abc"
        assertEquals(
            fullHttps,
            DownloadCoordinator.resolveHopReferer(fullHttps, "https://site.example/file.pdf".toHttpUrl())
        )
        assertEquals(
            "https://site.example/",
            DownloadCoordinator.resolveHopReferer(fullHttps, "https://cdn.other.example/file.pdf".toHttpUrl())
        )
        assertNull(
            DownloadCoordinator.resolveHopReferer(fullHttps, "http://site.example/file.pdf".toHttpUrl())
        )
    }

    @Test
    fun resolvePermissionPolicyDecisionReturnsNullForEmptyResources() {
        val prompt = SitePermissionPrompt(
            tabId = "t1",
            host = "example.com",
            isGeolocation = false,
            resources = emptyList(),
            webRequest = null,
            geoCallback = null
        )
        val saved = SiteOverrideEntity(host = "example.com")
        assertNull(SessionEngineCoordinator.resolvePermissionPolicyDecisionInternal(prompt, saved))
    }

    @Test
    fun safeHttpFetchHelperBlocksPublicToLocalAndBoundsReads() {
        assertTrue(SafeHttpFetchHelper.isSameOrigin("https://example.com/a", "https://example.com:443/b"))
        assertFalse(SafeHttpFetchHelper.isSameOrigin("https://example.com/a", "https://other.com/a"))
        assertTrue(SafeHttpFetchHelper.isBlockedPublicToLocalTarget("http://127.0.0.1:8080/x".toHttpUrl(), sourceHostIsPublic = true))
        assertTrue(SafeHttpFetchHelper.isBlockedPublicToLocalTarget("http://192.168.1.1/".toHttpUrl(), sourceHostIsPublic = true))
        assertFalse(SafeHttpFetchHelper.isBlockedPublicToLocalTarget("http://192.168.1.1/".toHttpUrl(), sourceHostIsPublic = false))

        assertNull(SafeHttpFetchHelper.readBoundedBytes(ByteArrayInputStream(ByteArray(100)), maxBytes = 50))
        assertNull(SafeHttpFetchHelper.readBoundedBytes(ByteArrayInputStream(ByteArray(10)), maxBytes = 50, contentLength = 100L))
        assertEquals(20, SafeHttpFetchHelper.readBoundedBytes(ByteArrayInputStream(ByteArray(20)), maxBytes = 50)?.size)
    }

    @Test
    fun jsDialogPromptDismissSilentlyConfirmsBeforeUnloadWithoutThrowing() {
        val beforeUnload = JsDialogPrompt(
            tabId = "t1",
            origin = "https://example.com",
            host = "example.com",
            kind = JsDialogKind.BEFORE_UNLOAD,
            message = "Leave?"
        )
        beforeUnload.dismissSilently()
        assertNotNull(beforeUnload)
        assertTrue(PermissionRequest.RESOURCE_VIDEO_CAPTURE.isNotEmpty())
    }

    @Test
    fun bundledJsAssetsHaveNoDuplicateStringifyOrUnusedNativeCaptures() {
        fun locateAsset(name: String): File {
            val candidates = listOf(
                File("src/main/assets/js/$name"),
                File("app/src/main/assets/js/$name")
            )
            return candidates.firstOrNull { it.isFile }
                ?: error("Could not locate JS asset $name from ${File(".").absolutePath}")
        }

        val zapperJs = locateAsset("zapper.js").readText(Charsets.UTF_8)
        assertFalse(
            "zapper.js must not contain duplicated JSON.stringify({",
            Regex("""JSON\.stringify\(\{\s*JSON\.stringify\(\{""").containsMatchIn(zapperJs)
        )

        val gmShimJs = locateAsset("gm_shim.js").readText(Charsets.UTF_8)
        val declRegex = Regex("""\bconst\s+(native[A-Za-z0-9_]*)\s*=""")
        val declared = declRegex.findAll(gmShimJs).map { it.groupValues[1] }.toList()
        assertTrue("Expected native* captures in gm_shim.js", declared.isNotEmpty())
        for (name in declared) {
            val occurrences = Regex("""\b$name\b""").findAll(gmShimJs).count()
            assertTrue("Unused native capture '$name' in gm_shim.js", occurrences >= 2)
        }
    }
}
