package app.overbay.swiftfox.features.sharing

import android.webkit.CookieManager
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Shared HTTP fetch hardening helpers enforcing same-origin cookie boundaries,
 * profile-isolated cookie lookup on the Main thread, public-to-local/LAN SSRF
 * blocking (with DNS rebinding protection), and strict bounded body reads.
 */
internal object SafeHttpFetchHelper {

    fun isSameOrigin(urlA: String, urlB: String): Boolean {
        val a = urlA.toHttpUrlOrNull() ?: return false
        val b = urlB.toHttpUrlOrNull() ?: return false
        return a.scheme.equals(b.scheme, ignoreCase = true) &&
            a.host.equals(b.host, ignoreCase = true) &&
            a.port == b.port
    }

    fun isBlockedPublicToLocalTarget(targetUrl: HttpUrl, sourceHostIsPublic: Boolean): Boolean =
        sourceHostIsPublic && OmniboxEngine.isLocalHostOrLan(targetUrl.host)

    fun buildGuardedNoRedirectClient(
        baseClient: OkHttpClient,
        blockLocalDns: Boolean
    ): OkHttpClient {
        val builder = baseClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
        if (blockLocalDns) {
            builder.dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (OmniboxEngine.isLocalHostOrLan(hostname)) {
                        throw UnknownHostException("Blocked local/private host")
                    }
                    val resolved = Dns.SYSTEM.lookup(hostname)
                    if (resolved.any { OmniboxEngine.isLocalOrPrivateInetAddress(it) }) {
                        throw UnknownHostException("Blocked local/private address")
                    }
                    return resolved
                }
            })
        }
        return builder.build()
    }

    /**
     * Resolves WebView cookies for [url] strictly from [profileName]'s isolated `CookieManager`.
     * Always queries `ProfileStore.getInstance()` on the Main thread per project invariant.
     */
    suspend fun cookiesForProfileOnMain(
        url: String,
        profileName: String?,
        isPrivate: Boolean
    ): String? {
        if (isPrivate) return null
        return withContext(Dispatchers.Main) {
            runCatching {
                val cm = if (!profileName.isNullOrBlank() &&
                    profileName != Profile.DEFAULT_PROFILE_NAME &&
                    WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
                ) {
                    ProfileStore.getInstance().getProfile(profileName)?.cookieManager
                } else {
                    CookieManager.getInstance()
                }
                cm?.getCookie(url)
            }.getOrNull()
        }
    }

    fun readBoundedBytes(
        stream: InputStream,
        maxBytes: Int,
        contentLength: Long = -1L
    ): ByteArray? {
        if (contentLength > maxBytes.toLong()) return null
        val out = ByteArrayOutputStream(
            when {
                contentLength > 0L -> minOf(contentLength.toInt(), 64 * 1024)
                else -> 8 * 1024
            }
        )
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) return null
            out.write(buffer, 0, read)
        }
        return if (total == 0) null else out.toByteArray()
    }
}
