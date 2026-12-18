package io.github.d3tal.luxin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

enum class PictureDownloadOutcome {
    ALREADY_CACHED,
    DOWNLOADED,
    RATE_LIMITED,
    FAILED
}

data class PictureDownloadResult(
    val outcome: PictureDownloadOutcome,
    val bytesWritten: Long = 0L,
    val retryable: Boolean = false
)

data class PictureCacheStats(
    val fileCount: Int = 0,
    val totalBytes: Long = 0L
)

/**
 * Async image loader and offline sharded WebP cache for Kongying marker screenshots
 * (`LocalMarkerRecord.picture`).
 *
 * Storage layout: `filesDir/marker_pictures/<ab>/<sha256>.webp`
 * - Sharded into 256 subdirectories so thousands of cached screenshots stay fast on Android FS.
 * - Re-encoded on save to <= 640px WebP (~15–30 KB per screenshot) so regional packs stay compact.
 * - Survives OS cache eviction (stored under `filesDir`, with transparent read fallback to legacy `cacheDir`).
 */
object MarkerPictureLoader {

    private const val MAX_DIM_PX = 640
    private const val WEBP_QUALITY = 75
    private const val MAX_RAW_DOWNLOAD_BYTES = 10 * 1024 * 1024
    private const val OFFLINE_DIR_NAME = "marker_pictures"

    private val memoryCache = LruCache<String, Bitmap>(48)

    private val httpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 6
        })
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    fun isValidUrl(url: String): Boolean {
        val t = url.trim()
        return t.startsWith("http://") || t.startsWith("https://")
    }

    /** Deterministic sharded relative path `<2-hex>/<sha256>.webp` for a normalized URL. */
    fun shardedRelativePath(url: String): String {
        val hash = sha256Hex(url.trim())
        return "${hash.substring(0, 2)}/$hash.webp"
    }

    fun offlineRootDir(context: Context): File =
        File(context.applicationContext.filesDir, OFFLINE_DIR_NAME)

    fun offlineFileForUrl(context: Context, url: String): File =
        File(offlineRootDir(context), shardedRelativePath(url))

    fun isCachedOnDisk(context: Context, url: String): Boolean {
        if (!isValidUrl(url)) return false
        val f = offlineFileForUrl(context, url)
        return f.isFile && f.length() > 0L
    }

    fun getCached(url: String): Bitmap? =
        url.trim().takeIf { it.isNotEmpty() }?.let { memoryCache.get(it) }?.takeIf { !it.isRecycled }

    suspend fun load(context: Context, url: String): Bitmap? = withContext(Dispatchers.IO) {
        val trimmed = url.trim()
        if (!isValidUrl(trimmed)) return@withContext null
        getCached(trimmed)?.let { return@withContext it }

        val offlineFile = offlineFileForUrl(context, trimmed)
        if (offlineFile.isFile && offlineFile.length() > 0L) {
            val decoded = runCatching {
                BitmapFactory.decodeFile(
                    offlineFile.absolutePath,
                    BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
                )
            }.getOrNull()
            if (decoded != null) {
                memoryCache.put(trimmed, decoded)
                return@withContext decoded
            }
        }

        // Legacy cacheDir fallback from earlier builds
        val legacyFile = File(File(context.applicationContext.cacheDir, OFFLINE_DIR_NAME), sha256Hex(trimmed) + ".img")
        if (legacyFile.isFile && legacyFile.length() > 0L) {
            val legacyBytes = runCatching { legacyFile.readBytes() }.getOrNull()
            if (legacyBytes != null && legacyBytes.isNotEmpty()) {
                val decoded = decodeDownsampled(legacyBytes, MAX_DIM_PX)
                if (decoded != null) {
                    runCatching { writeWebpAtomically(decoded, offlineFile) }
                    memoryCache.put(trimmed, decoded)
                    return@withContext decoded
                }
            }
        }

        val rawBytes = fetchUrlBytes(trimmed).first ?: return@withContext null
        val decoded = decodeDownsampled(rawBytes, MAX_DIM_PX) ?: return@withContext null
        runCatching { writeWebpAtomically(decoded, offlineFile) }
        memoryCache.put(trimmed, decoded)
        decoded
    }

    /**
     * Downloads a single screenshot (if not already present in the sharded offline store),
     * downscales it to [MAX_DIM_PX], and saves it atomically as compressed WebP.
     */
    suspend fun downloadAndCache(context: Context, url: String): PictureDownloadResult = withContext(Dispatchers.IO) {
        val trimmed = url.trim()
        if (!isValidUrl(trimmed)) return@withContext PictureDownloadResult(PictureDownloadOutcome.FAILED)
        val target = offlineFileForUrl(context, trimmed)
        if (target.isFile && target.length() > 0L) {
            return@withContext PictureDownloadResult(PictureDownloadOutcome.ALREADY_CACHED)
        }

        val (rawBytes, httpCode) = fetchUrlBytes(trimmed)
        if (httpCode == 429 || httpCode == 503) {
            return@withContext PictureDownloadResult(PictureDownloadOutcome.RATE_LIMITED, retryable = true)
        }
        if (rawBytes == null || rawBytes.isEmpty()) {
            return@withContext PictureDownloadResult(
                PictureDownloadOutcome.FAILED,
                retryable = isRetryableHttpCode(httpCode)
            )
        }

        val decoded = decodeDownsampled(rawBytes, MAX_DIM_PX)
            ?: return@withContext PictureDownloadResult(PictureDownloadOutcome.FAILED, retryable = true)
        try {
            val written = writeWebpAtomically(decoded, target)
            if (written > 0L) {
                PictureDownloadResult(PictureDownloadOutcome.DOWNLOADED, written)
            } else {
                PictureDownloadResult(PictureDownloadOutcome.FAILED, retryable = true)
            }
        } catch (_: Exception) {
            PictureDownloadResult(PictureDownloadOutcome.FAILED, retryable = true)
        } finally {
            decoded.recycle()
        }
    }

    internal fun isRetryableHttpCode(httpCode: Int): Boolean =
        httpCode == -1 || httpCode == 408 || httpCode == 429 || httpCode in 500..599

    suspend fun computeCacheStats(context: Context): PictureCacheStats = withContext(Dispatchers.IO) {
        val root = offlineRootDir(context)
        if (!root.isDirectory) return@withContext PictureCacheStats()
        var count = 0
        var bytes = 0L
        root.walkTopDown().forEach { f ->
            if (f.isFile && f.name.endsWith(".webp")) {
                count++
                bytes += f.length()
            }
        }
        PictureCacheStats(fileCount = count, totalBytes = bytes)
    }

    suspend fun clearOfflineCache(context: Context) = withContext(Dispatchers.IO) {
        memoryCache.evictAll()
        runCatching { offlineRootDir(context).deleteRecursively() }
        runCatching { File(context.applicationContext.cacheDir, OFFLINE_DIR_NAME).deleteRecursively() }
    }

    private fun fetchUrlBytes(url: String): Pair<ByteArray?, Int> {
        return try {
            val req = Request.Builder().url(url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                val code = resp.code
                if (!resp.isSuccessful) return null to code
                val bytes = resp.body?.bytes()
                if (bytes != null && bytes.size <= MAX_RAW_DOWNLOAD_BYTES) bytes to code else null to code
            }
        } catch (_: Exception) {
            null to -1
        }
    }

    private fun decodeDownsampled(bytes: ByteArray, maxDimPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while ((w / sample) > maxDimPx * 2 || (h / sample) > maxDimPx * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val curW = decoded.width
        val curH = decoded.height
        val longest = maxOf(curW, curH)
        if (longest <= maxDimPx) return decoded

        val scale = maxDimPx.toFloat() / longest.toFloat()
        val newW = (curW * scale).roundToInt().coerceAtLeast(1)
        val newH = (curH * scale).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(decoded, newW, newH, true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    private fun writeWebpAtomically(bitmap: Bitmap, target: File): Long {
        target.parentFile?.mkdirs()
        val baos = ByteArrayOutputStream(32 * 1024)
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        val ok = bitmap.compress(format, WEBP_QUALITY, baos)
        if (!ok) return 0L
        val outBytes = baos.toByteArray()
        if (outBytes.isEmpty()) return 0L

        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(outBytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(outBytes)
            tmp.delete()
        }
        return outBytes.size.toLong()
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }
}
