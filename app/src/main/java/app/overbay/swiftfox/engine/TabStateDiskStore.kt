package app.overbay.swiftfox.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Parcel
import android.webkit.WebView
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Pure file-system helper for persisting gzipped WebView state bytes and WebP tab thumbnails.
 * Kept Android-free so JVM unit tests can exercise round-trips, corruption recovery, size caps,
 * orphan pruning, and private-tab isolation directly.
 */
internal class TabStateFiles(
    private val stateDir: File,
    private val thumbnailDir: File
) {
    private val ioLock = Any()
    private val knownStateKeys: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val pendingDeletesBeforeWarm = HashSet<String>()
    private var clearedBeforeWarm: Boolean = false

    @Volatile
    private var indexWarmed: Boolean = false

    fun warmIndex() {
        val keys = runCatching {
            stateDir.listFiles()
                ?.asSequence()
                ?.filter { it.isFile && it.name.endsWith(STATE_EXT) }
                ?.map { it.name.removeSuffix(STATE_EXT) }
                ?.toList()
                .orEmpty()
        }.getOrDefault(emptyList())
        synchronized(knownStateKeys) {
            if (!clearedBeforeWarm) {
                for (key in keys) {
                    if (key !in pendingDeletesBeforeWarm) {
                        knownStateKeys.add(key)
                    }
                }
            }
            pendingDeletesBeforeWarm.clear()
            clearedBeforeWarm = false
            indexWarmed = true
        }
    }

    fun hasState(tabId: String): Boolean {
        val key = sanitizeKey(tabId)
        if (indexWarmed) {
            return knownStateKeys.contains(key)
        }
        return stateFileForKey(key).isFile
    }

    fun writeStateBytes(tabId: String, rawBytes: ByteArray, isPrivate: Boolean): Boolean {
        if (isPrivate || rawBytes.isEmpty() || rawBytes.size > MAX_UNCOMPRESSED_STATE_BYTES) {
            return false
        }
        val key = sanitizeKey(tabId)
        val target = stateFileForKey(key)
        val ok = writeAtomicBytes(target) { out ->
            val gz = GZIPOutputStream(out)
            gz.write(rawBytes)
            gz.finish()
            gz.flush()
            out.flush()
        }
        if (ok) {
            synchronized(knownStateKeys) {
                knownStateKeys.add(key)
                pendingDeletesBeforeWarm.remove(key)
            }
        }
        return ok
    }

    fun readStateBytes(tabId: String, isPrivate: Boolean): ByteArray? {
        if (isPrivate) return null
        val key = sanitizeKey(tabId)
        if (indexWarmed && !knownStateKeys.contains(key)) {
            return null
        }
        val file = stateFileForKey(key)
        if (!file.isFile || file.length() <= 0L) {
            knownStateKeys.remove(key)
            return null
        }
        return runCatching {
            file.inputStream().buffered().use { input ->
                GZIPInputStream(input).use { gz ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val read = gz.read(buf)
                        if (read == -1) break
                        total += read
                        if (total > MAX_UNCOMPRESSED_STATE_BYTES) {
                            error("Tab state exceeds max allowed size")
                        }
                        out.write(buf, 0, read)
                    }
                    out.toByteArray()
                }
            }
        }.getOrElse {
            runCatching { file.delete() }
            knownStateKeys.remove(key)
            null
        }
    }

    fun writeThumbnailBytes(tabId: String, bytes: ByteArray, isPrivate: Boolean): Boolean {
        if (isPrivate || bytes.isEmpty()) return false
        val key = sanitizeKey(tabId)
        return writeAtomicBytes(thumbnailFileForKey(key)) { out ->
            out.write(bytes)
        }
    }

    fun thumbnailFile(tabId: String, isPrivate: Boolean): File? {
        if (isPrivate) return null
        val file = thumbnailFileForKey(sanitizeKey(tabId))
        return if (file.isFile && file.length() > 0L) file else null
    }

    fun deleteState(tabId: String) {
        val key = sanitizeKey(tabId)
        synchronized(knownStateKeys) {
            knownStateKeys.remove(key)
            if (!indexWarmed) pendingDeletesBeforeWarm.add(key)
        }
        runCatching {
            val file = stateFileForKey(key)
            if (file.exists()) file.delete()
        }
    }

    fun deleteThumbnail(tabId: String) {
        val key = sanitizeKey(tabId)
        runCatching {
            val file = thumbnailFileForKey(key)
            if (file.exists()) file.delete()
        }
    }

    fun deleteAllForTab(tabId: String) {
        deleteState(tabId)
        deleteThumbnail(tabId)
    }

    fun clearAllStates() {
        synchronized(knownStateKeys) {
            knownStateKeys.clear()
            pendingDeletesBeforeWarm.clear()
            if (!indexWarmed) clearedBeforeWarm = true
        }
        runCatching {
            stateDir.listFiles()?.forEach { it.delete() }
        }
    }

    fun clearAllThumbnails() {
        runCatching {
            thumbnailDir.listFiles()?.forEach { it.delete() }
        }
    }

    fun pruneOrphans(liveNormalTabIds: Set<String>) = synchronized(ioLock) {
        val liveKeys = liveNormalTabIds.mapTo(HashSet(liveNormalTabIds.size * 2)) { sanitizeKey(it) }
        runCatching {
            stateDir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                val name = file.name
                if (name.endsWith(".tmp")) {
                    file.delete()
                    return@forEach
                }
                if (name.endsWith(STATE_EXT)) {
                    val key = name.removeSuffix(STATE_EXT)
                    if (key !in liveKeys) {
                        file.delete()
                        synchronized(knownStateKeys) {
                            knownStateKeys.remove(key)
                            if (!indexWarmed) pendingDeletesBeforeWarm.add(key)
                        }
                    }
                }
            }
        }
        runCatching {
            thumbnailDir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                val name = file.name
                if (name.endsWith(".tmp")) {
                    file.delete()
                    return@forEach
                }
                if (name.endsWith(THUMB_EXT)) {
                    val key = name.removeSuffix(THUMB_EXT)
                    if (key !in liveKeys) {
                        file.delete()
                    }
                }
            }
        }
    }

    private fun stateFileForKey(key: String): File = File(stateDir, "$key$STATE_EXT")

    private fun thumbnailFileForKey(key: String): File = File(thumbnailDir, "$key$THUMB_EXT")

    private fun writeAtomicBytes(target: File, writer: (FileOutputStream) -> Unit): Boolean =
        synchronized(ioLock) {
            runCatching {
                val parent = target.parentFile ?: return@runCatching false
                if (!parent.exists()) parent.mkdirs()
                val tmp = File.createTempFile("${target.name}.", ".tmp", parent)
                try {
                    FileOutputStream(tmp).use { out ->
                        writer(out)
                        out.fd.sync()
                    }
                    if (target.exists() && !tmp.renameTo(target)) {
                        target.delete()
                        tmp.renameTo(target)
                    } else if (!target.exists()) {
                        tmp.renameTo(target)
                    } else {
                        true
                    }
                } finally {
                    if (tmp.exists()) tmp.delete()
                }
            }.getOrDefault(false)
        }

    companion object {
        const val MAX_UNCOMPRESSED_STATE_BYTES = 2 * 1024 * 1024
        private const val STATE_EXT = ".bin"
        private const val THUMB_EXT = ".webp"
        private val SAFE_KEY_REGEX = Regex("^[a-zA-Z0-9_-]{1,80}$")

        fun sanitizeKey(tabId: String): String {
            if (SAFE_KEY_REGEX.matches(tabId)) return tabId
            val digest = MessageDigest.getInstance("SHA-256").digest(tabId.toByteArray(Charsets.UTF_8))
            return digest.take(16).joinToString("") { "%02x".format(it) }
        }
    }
}

/**
 * Disk-backed store for normal-browsing `WebView.saveState` bundles and compressed WebP
 * tab thumbnails. Private tabs are strictly excluded from all disk reads and writes.
 */
class TabStateDiskStore(context: Context) {
    private val appContext = context.applicationContext ?: context
    private val files = TabStateFiles(
        stateDir = File(appContext.noBackupFilesDir, "tab_states"),
        thumbnailDir = File(appContext.cacheDir, "tab_thumbnails")
    )

    fun warmIndex() {
        files.warmIndex()
    }

    fun hasState(tabId: String): Boolean = files.hasState(tabId)

    fun marshallBundle(bundle: Bundle): ByteArray? {
        val chromiumState = bundle.getByteArray(WEBVIEW_CHROMIUM_STATE_KEY)
        if (chromiumState != null && bundle.size() <= 1) {
            return encodeSfwv1(chromiumState)
        }
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(bundle)
            val bytes = parcel.marshall()
            if (bytes.isEmpty() || bytes.size > TabStateFiles.MAX_UNCOMPRESSED_STATE_BYTES) {
                null
            } else {
                bytes
            }
        } catch (_: Throwable) {
            null
        } finally {
            parcel.recycle()
        }
    }

    fun unmarshallBundle(bytes: ByteArray): Bundle? {
        if (bytes.isEmpty() || bytes.size > TabStateFiles.MAX_UNCOMPRESSED_STATE_BYTES) {
            return null
        }
        if (hasSfwv1Header(bytes)) {
            val stateBytes = decodeSfwv1OrNull(bytes) ?: return null
            return Bundle(1).apply {
                putByteArray(WEBVIEW_CHROMIUM_STATE_KEY, stateBytes)
            }
        }
        val parcel = Parcel.obtain()
        return try {
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            parcel.readBundle(WebView::class.java.classLoader)
        } catch (_: Throwable) {
            null
        } finally {
            parcel.recycle()
        }
    }

    companion object {
        private const val WEBVIEW_CHROMIUM_STATE_KEY = "WEBVIEW_CHROMIUM_STATE"
        private val SFWV1_MAGIC = byteArrayOf(
            'S'.code.toByte(),
            'F'.code.toByte(),
            'W'.code.toByte(),
            'V'.code.toByte(),
            '1'.code.toByte()
        )

        fun hasSfwv1Header(bytes: ByteArray): Boolean {
            if (bytes.size < SFWV1_MAGIC.size) return false
            for (i in SFWV1_MAGIC.indices) {
                if (bytes[i] != SFWV1_MAGIC[i]) return false
            }
            return true
        }

        fun encodeSfwv1(rawState: ByteArray): ByteArray? {
            if (rawState.isEmpty() || rawState.size + SFWV1_MAGIC.size > TabStateFiles.MAX_UNCOMPRESSED_STATE_BYTES) {
                return null
            }
            return ByteArray(SFWV1_MAGIC.size + rawState.size).apply {
                System.arraycopy(SFWV1_MAGIC, 0, this, 0, SFWV1_MAGIC.size)
                System.arraycopy(rawState, 0, this, SFWV1_MAGIC.size, rawState.size)
            }
        }

        fun decodeSfwv1OrNull(bytes: ByteArray): ByteArray? {
            if (bytes.size <= SFWV1_MAGIC.size || bytes.size > TabStateFiles.MAX_UNCOMPRESSED_STATE_BYTES) {
                return null
            }
            if (!hasSfwv1Header(bytes)) return null
            return bytes.copyOfRange(SFWV1_MAGIC.size, bytes.size)
        }
    }

    fun saveMarshalledState(tabId: String, rawBytes: ByteArray, isPrivate: Boolean): Boolean =
        files.writeStateBytes(tabId, rawBytes, isPrivate)

    fun loadStateBlocking(tabId: String, isPrivate: Boolean): Bundle? {
        if (isPrivate) return null
        val bytes = files.readStateBytes(tabId, isPrivate = false) ?: return null
        val bundle = unmarshallBundle(bytes)
        if (bundle == null) {
            files.deleteState(tabId)
        }
        return bundle
    }

    fun saveThumbnail(tabId: String, bitmap: Bitmap, isPrivate: Boolean): Boolean {
        if (isPrivate || bitmap.isRecycled) return false
        val encoded = runCatching {
            val out = ByteArrayOutputStream(16 * 1024)
            if (!bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 78, out)) return@runCatching null
            out.toByteArray()
        }.getOrNull() ?: return false
        return files.writeThumbnailBytes(tabId, encoded, isPrivate = false)
    }

    fun loadThumbnail(tabId: String, isPrivate: Boolean): Bitmap? {
        val file = files.thumbnailFile(tabId, isPrivate) ?: return null
        return runCatching {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull()
    }

    fun deleteState(tabId: String) = files.deleteState(tabId)

    fun deleteAllForTab(tabId: String) = files.deleteAllForTab(tabId)

    fun clearAllStates() = files.clearAllStates()

    fun clearAllThumbnails() = files.clearAllThumbnails()

    fun pruneOrphans(liveNormalTabIds: Set<String>) = files.pruneOrphans(liveNormalTabIds)
}
