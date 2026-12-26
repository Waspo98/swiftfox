package app.overbay.swiftfox.features.webapps

import android.content.Context
import app.overbay.swiftfox.data.db.WebAppDao
import app.overbay.swiftfox.data.db.WebAppEntity
import app.overbay.swiftfox.engine.BrowserSession
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.features.sharing.SafeHttpFetchHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.UUID

/**
 * Coordinates manifest retrieval, Room persistence, local icon storage, and launcher shortcut
 * lifecycle for installed PWAs and home-screen web shortcuts.
 */
class WebAppRepository(
    private val context: Context,
    private val webAppDao: WebAppDao,
    private val httpClientProvider: () -> OkHttpClient,
    val iconHelper: WebAppIconHelper,
    private val isCustomIconReferenced: suspend (String) -> Boolean = { false }
) {

    fun observeAll(): Flow<List<WebAppEntity>> = webAppDao.observeAll()

    suspend fun getById(id: String): WebAppEntity? = webAppDao.getById(id)

    suspend fun markLaunched(id: String) {
        webAppDao.updateLastLaunched(id, System.currentTimeMillis())
    }

    suspend fun resolveInstallCandidate(
        meta: PageWebAppMetadata,
        hasBeforeInstallPrompt: Boolean = false,
        profileName: String = BrowserSession.DEFAULT_PROFILE_NAME,
        isPrivate: Boolean = false
    ): PageInstallCandidate {
        val manifestJson = meta.inlineManifestJson ?: meta.manifestUrl?.let { url ->
            fetchManifestText(url, meta.pageUrl, profileName = profileName, isPrivate = isPrivate)
        }
        val parsed = if (!manifestJson.isNullOrBlank()) {
            WebAppManifestParser.parseManifest(
                rawJson = manifestJson,
                manifestUrl = meta.manifestUrl,
                pageUrl = meta.pageUrl,
                fallbackTitle = meta.pageTitle
            )
        } else {
            null
        }
        val candidate = WebAppManifestParser.buildInstallCandidate(
            meta = meta,
            manifest = parsed,
            hasBeforeInstallPrompt = hasBeforeInstallPrompt
        )
        val existing = webAppDao.findByStartUrl(candidate.startUrl)
            ?: webAppDao.findByStartUrl(meta.pageUrl)
        return candidate.copy(existingInstalledAppId = existing?.id)
    }

    suspend fun installOrUpdateFromCandidate(
        candidate: PageInstallCandidate,
        customName: String,
        openAsStandalone: Boolean,
        showSlimHeader: Boolean,
        drawBehindStatusBar: Boolean = false,
        customIconSpec: String?,
        pinToHomeScreen: Boolean = true,
        profileName: String = BrowserSession.DEFAULT_PROFILE_NAME,
        isPrivate: Boolean = false
    ): Result<Pair<WebAppEntity, Boolean>> = runCatching {
        val existing = candidate.existingInstalledAppId?.let { webAppDao.getById(it) }
            ?: webAppDao.findByStartUrl(candidate.startUrl)
        val id = existing?.id ?: "pwa_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val cleanName = customName.trim().ifBlank { candidate.suggestedName }.ifBlank { "Web App" }
        val shortName = if (cleanName == candidate.suggestedName) {
            candidate.suggestedShortName.ifBlank { cleanName }
        } else {
            cleanName
        }
        val normalizedHost = OmniboxEngine.normalizeHost(OmniboxEngine.extractHost(candidate.startUrl))
            .ifBlank { OmniboxEngine.extractHost(candidate.pageUrl) }

        val iconUrlChanged = existing != null && existing.iconUrl != candidate.bestIconUrl
        val resolvedBitmap = iconHelper.resolveDisplayBitmap(
            appId = id,
            iconPath = if (iconUrlChanged) null else existing?.iconPath,
            iconUrl = candidate.bestIconUrl,
            pageUrl = candidate.startUrl,
            customIconSpec = customIconSpec,
            fallbackLabel = cleanName,
            backgroundColorHex = candidate.backgroundColorHex ?: candidate.themeColorHex,
            profileName = profileName,
            isPrivate = isPrivate
        )
        val savedIconPath = if (customIconSpec.isNullOrBlank()) {
            iconHelper.saveAppIconBitmap(id, resolvedBitmap) ?: existing?.iconPath
        } else {
            existing?.iconPath
        }

        val now = System.currentTimeMillis()
        val normalizedCustomIcon = customIconSpec?.takeIf { it.isNotBlank() }
        val entity = WebAppEntity(
            id = id,
            name = cleanName,
            shortName = shortName,
            startUrl = candidate.startUrl,
            scopeUrl = candidate.scopeUrl,
            manifestUrl = candidate.manifestUrl,
            host = normalizedHost,
            displayMode = candidate.displayMode.wireValue,
            openAsStandalone = openAsStandalone,
            showSlimHeader = showSlimHeader,
            drawBehindStatusBar = drawBehindStatusBar,
            themeColorHex = candidate.themeColorHex,
            backgroundColorHex = candidate.backgroundColorHex,
            iconUrl = candidate.bestIconUrl,
            iconPath = savedIconPath,
            iconMaskable = candidate.bestIconMaskable,
            customIcon = normalizedCustomIcon,
            shortcutsJson = WebAppManifestParser.encodeShortcutsJson(candidate.shortcuts),
            isPwaCapable = candidate.isStandaloneCapable,
            pinnedShortcutId = existing?.pinnedShortcutId ?: "sf_webapp_$id",
            createdAt = existing?.createdAt ?: now,
            lastLaunchedAt = now
        )
        webAppDao.upsert(entity)
        if (existing?.customIcon != null && existing.customIcon != normalizedCustomIcon) {
            cleanupCustomImageIfUnused(existing.customIcon)
        }
        val pinned = if (pinToHomeScreen) {
            WebAppShortcutManager.requestPinShortcut(context, entity, resolvedBitmap, iconHelper)
        } else {
            WebAppShortcutManager.updatePinnedShortcut(context, entity, resolvedBitmap, iconHelper)
            true
        }
        entity to pinned
    }

    suspend fun updateExistingWebApp(
        existing: WebAppEntity,
        name: String,
        openAsStandalone: Boolean,
        showSlimHeader: Boolean,
        drawBehindStatusBar: Boolean = existing.drawBehindStatusBar,
        customIconSpec: String?
    ): WebAppEntity {
        val cleanName = name.trim().ifBlank { existing.name }
        val updated = existing.copy(
            name = cleanName,
            shortName = cleanName,
            openAsStandalone = openAsStandalone,
            showSlimHeader = showSlimHeader,
            drawBehindStatusBar = drawBehindStatusBar,
            customIcon = customIconSpec?.takeIf { it.isNotBlank() }
        )
        webAppDao.upsert(updated)
        if (existing.customIcon != updated.customIcon) {
            cleanupCustomImageIfUnused(existing.customIcon)
        }
        val bmp = iconHelper.resolveDisplayBitmap(
            appId = updated.id,
            iconPath = updated.iconPath,
            iconUrl = updated.iconUrl,
            pageUrl = updated.startUrl,
            customIconSpec = updated.customIcon,
            fallbackLabel = updated.name,
            backgroundColorHex = updated.backgroundColorHex ?: updated.themeColorHex
        )
        WebAppShortcutManager.updatePinnedShortcut(context, updated, bmp, iconHelper)
        return updated
    }

    suspend fun repinWebApp(webApp: WebAppEntity): Boolean {
        val bmp = iconHelper.resolveDisplayBitmap(
            appId = webApp.id,
            iconPath = webApp.iconPath,
            iconUrl = webApp.iconUrl,
            pageUrl = webApp.startUrl,
            customIconSpec = webApp.customIcon,
            fallbackLabel = webApp.name,
            backgroundColorHex = webApp.backgroundColorHex ?: webApp.themeColorHex
        )
        return WebAppShortcutManager.requestPinShortcut(context, webApp, bmp, iconHelper)
    }

    suspend fun removeWebApp(webApp: WebAppEntity) {
        webAppDao.deleteById(webApp.id)
        iconHelper.deleteCachedIconFile(webApp.id, webApp.iconPath)
        cleanupCustomImageIfUnused(webApp.customIcon)
        WebAppShortcutManager.disablePinnedShortcut(context, webApp.pinnedShortcutId)
    }

    private suspend fun cleanupCustomImageIfUnused(spec: String?) {
        if (spec.isNullOrBlank()) return
        if (!isCustomIconReferenced(spec)) {
            iconHelper.deleteCustomImageIfUnused(spec)
        }
    }

    private suspend fun fetchManifestText(
        manifestUrl: String,
        pageUrl: String,
        profileName: String = BrowserSession.DEFAULT_PROFILE_NAME,
        isPrivate: Boolean = false
    ): String? =
        withContext(Dispatchers.IO) {
            try {
                var currentUrl = manifestUrl.toHttpUrlOrNull() ?: return@withContext null
                if (currentUrl.scheme != "http" && currentUrl.scheme != "https") return@withContext null
                val sourceHost = OmniboxEngine.extractHost(pageUrl)
                val sourceIsPublic = sourceHost.isNotBlank() && !OmniboxEngine.isLocalHostOrLan(sourceHost)
                val client = SafeHttpFetchHelper.buildGuardedNoRedirectClient(
                    baseClient = httpClientProvider(),
                    blockLocalDns = sourceIsPublic
                )
                var hops = 0
                while (hops <= 5) {
                    if (SafeHttpFetchHelper.isBlockedPublicToLocalTarget(currentUrl, sourceIsPublic)) {
                        return@withContext null
                    }
                    val cookie = if (!isPrivate && SafeHttpFetchHelper.isSameOrigin(currentUrl.toString(), pageUrl)) {
                        SafeHttpFetchHelper.cookiesForProfileOnMain(currentUrl.toString(), profileName, isPrivate)
                    } else {
                        null
                    }
                    val req = Request.Builder()
                        .url(currentUrl)
                        .header("Accept", "application/manifest+json, application/json;q=0.9, */*;q=0.8")
                        .apply {
                            if (!cookie.isNullOrBlank()) {
                                header("Cookie", cookie)
                            }
                        }
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.isRedirect) {
                            val location = resp.header("Location") ?: return@withContext null
                            val nextUrl = currentUrl.resolve(location) ?: return@withContext null
                            if (nextUrl.scheme != "http" && nextUrl.scheme != "https") return@withContext null
                            currentUrl = nextUrl
                            hops++
                            return@use
                        }
                        if (!resp.isSuccessful) return@withContext null
                        val body = resp.body
                        val bytes = body.byteStream().use { stream ->
                            SafeHttpFetchHelper.readBoundedBytes(stream, MAX_MANIFEST_BYTES, body.contentLength())
                        } ?: return@withContext null
                        return@withContext bytes.toString(Charsets.UTF_8)
                    }
                }
                null
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
        }

    companion object {
        private const val MAX_MANIFEST_BYTES = 256 * 1024
    }
}
