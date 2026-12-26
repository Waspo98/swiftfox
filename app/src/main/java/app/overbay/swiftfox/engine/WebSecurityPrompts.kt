package app.overbay.swiftfox.engine

import android.net.http.SslError
import android.webkit.HttpAuthHandler
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.SslErrorHandler

data class SslErrorPrompt(
    val tabId: String = "",
    val host: String,
    val url: String,
    val primaryError: Int,
    val reason: String,
    val handler: SslErrorHandler
)

data class HttpAuthPrompt(
    val tabId: String = "",
    val host: String,
    val realm: String,
    val handler: HttpAuthHandler
)

enum class JsDialogKind {
    ALERT,
    CONFIRM,
    PROMPT,
    BEFORE_UNLOAD
}

data class JsDialogPrompt(
    val tabId: String = "",
    val origin: String,
    val host: String,
    val kind: JsDialogKind,
    val message: String,
    val defaultValue: String = "",
    val result: JsResult? = null,
    val promptResult: JsPromptResult? = null
) {
    fun dismissSilently() {
        runCatching {
            if (kind == JsDialogKind.BEFORE_UNLOAD) {
                result?.confirm()
            } else {
                promptResult?.cancel()
                result?.cancel()
            }
        }
    }
}

internal fun describeSslPrimaryError(primaryError: Int): String = when (primaryError) {
    SslError.SSL_EXPIRED -> "This site's security certificate has expired."
    SslError.SSL_NOTYETVALID -> "This site's security certificate is not yet valid."
    SslError.SSL_IDMISMATCH -> "This certificate does not match the site's hostname."
    SslError.SSL_UNTRUSTED -> "This site's certificate is self-signed or not trusted by Android."
    SslError.SSL_DATE_INVALID -> "The certificate date is invalid."
    else -> "The site's security certificate could not be verified."
}
