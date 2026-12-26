package app.overbay.swiftfox.engine

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.security.KeyChain
import android.webkit.ClientCertRequest
import android.webkit.WebChromeClient
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

internal object FileChooserCameraHelper {

    data class PreparedChooser(
        val intent: Intent,
        val captureOutputUri: Uri?
    )

    fun prepareChooserIntent(context: Context, rawIntent: Intent): PreparedChooser {
        val captureEnabled = rawIntent.getBooleanExtra(SwiftfoxChromeClient.EXTRA_CAPTURE_ENABLED, false)
        val mediaType = rawIntent.getStringExtra(SwiftfoxChromeClient.EXTRA_CAPTURE_MEDIA_TYPE)
        val cleanIntent = Intent(rawIntent).apply {
            removeExtra(SwiftfoxChromeClient.EXTRA_CAPTURE_ENABLED)
            removeExtra(SwiftfoxChromeClient.EXTRA_CAPTURE_MEDIA_TYPE)
        }
        if (!captureEnabled || mediaType.isNullOrBlank()) {
            return PreparedChooser(cleanIntent, null)
        }
        val hasCameraPerm = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCameraPerm) {
            return PreparedChooser(cleanIntent, null)
        }

        val captureIntent: Intent?
        val outputUri: Uri?
        if (mediaType == "video") {
            captureIntent = Intent(MediaStore.ACTION_VIDEO_CAPTURE)
            outputUri = null
        } else {
            val dir = File(context.cacheDir, "camera_captures").apply { mkdirs() }
            val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
            outputUri = runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            }.getOrNull()
            captureIntent = if (outputUri != null) {
                Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                    putExtra(MediaStore.EXTRA_OUTPUT, outputUri)
                    addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                null
            }
        }
        if (captureIntent == null || captureIntent.resolveActivity(context.packageManager) == null) {
            return PreparedChooser(cleanIntent, null)
        }
        val chooser = Intent.createChooser(cleanIntent, null).apply {
            putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(captureIntent))
        }
        return PreparedChooser(chooser, outputUri)
    }

    fun cleanupStaleCaptures(context: Context, maxAgeMs: Long = 10 * 60 * 1000L) {
        val dir = File(context.cacheDir, "camera_captures")
        if (!dir.isDirectory) return
        val cutoff = if (maxAgeMs <= 0L) Long.MAX_VALUE else System.currentTimeMillis() - maxAgeMs
        dir.listFiles()?.forEach { file ->
            if (file.isFile && (maxAgeMs <= 0L || file.lastModified() <= cutoff)) {
                runCatching { file.delete() }
            }
        }
    }

    fun parseResultWithCaptureFallback(
        resultCode: Int,
        data: Intent?,
        pendingCaptureUri: Uri?
    ): Array<Uri>? {
        if (resultCode != Activity.RESULT_OK) return null
        val clip = data?.clipData
        if (clip != null && clip.itemCount > 0) {
            val list = buildList {
                for (i in 0 until clip.itemCount) {
                    clip.getItemAt(i)?.uri?.let { add(it) }
                }
            }
            if (list.isNotEmpty()) return list.toTypedArray()
        }
        val parsed = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
        if (parsed != null && parsed.isNotEmpty()) return parsed
        return pendingCaptureUri?.let { arrayOf(it) }
    }

    fun handleClientCertRequest(
        activity: Activity?,
        request: ClientCertRequest,
        ioScope: CoroutineScope
    ) {
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            request.ignore()
            return
        }
        runCatching {
            KeyChain.choosePrivateKeyAlias(
                activity,
                { alias ->
                    if (alias.isNullOrBlank()) {
                        request.ignore()
                        return@choosePrivateKeyAlias
                    }
                    ioScope.launch(Dispatchers.IO) {
                        val key = runCatching { KeyChain.getPrivateKey(activity, alias) }.getOrNull()
                        val chain = runCatching { KeyChain.getCertificateChain(activity, alias) }.getOrNull()
                        if (key != null && chain != null) {
                            request.proceed(key, chain)
                        } else {
                            request.ignore()
                        }
                    }
                },
                request.keyTypes,
                request.principals,
                request.host,
                request.port,
                null
            )
        }.onFailure {
            request.ignore()
        }
    }
}
