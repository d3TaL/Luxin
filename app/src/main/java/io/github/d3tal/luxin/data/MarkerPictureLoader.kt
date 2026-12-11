package io.github.d3tal.luxin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Lightweight async image loader for Kongying marker screenshots (`LocalMarkerRecord.picture`).
 * Uses memory LruCache + disk cache in `cacheDir/marker_pictures` + downsampling to ~640px wide
 * so overlay cards stay fast and memory-safe.
 */
object MarkerPictureLoader {

    private const val MAX_DIM_PX = 640
    private const val MAX_CACHE_BYTES = 16L * 1024L * 1024L

    private val memoryCache = LruCache<String, Bitmap>(24)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun getCached(url: String): Bitmap? =
        url.takeIf { it.isNotBlank() }?.let { memoryCache.get(it) }?.takeIf { !it.isRecycled }

    suspend fun load(context: Context, url: String): Bitmap? = withContext(Dispatchers.IO) {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || (!trimmed.startsWith("http://") && !trimmed.startsWith("https://"))) {
            return@withContext null
        }
        getCached(trimmed)?.let { return@withContext it }

        val cacheDir = File(context.applicationContext.cacheDir, "marker_pictures").apply { mkdirs() }
        val file = File(cacheDir, sha256Hex(trimmed) + ".img")

        val bytes = if (file.isFile && file.length() > 0L) {
            runCatching { file.readBytes() }.getOrNull()
        } else {
            val downloaded = runCatching {
                val req = Request.Builder().url(trimmed).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) null else resp.body?.bytes()
                }
            }.getOrNull()
            if (downloaded != null && downloaded.isNotEmpty() && downloaded.size <= 8 * 1024 * 1024) {
                runCatching {
                    file.writeBytes(downloaded)
                    pruneDiskCacheIfNeeded(cacheDir)
                }
            }
            downloaded
        } ?: return@withContext null

        val decoded = decodeDownsampled(bytes, MAX_DIM_PX) ?: return@withContext null
        memoryCache.put(trimmed, decoded)
        decoded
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
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun pruneDiskCacheIfNeeded(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_CACHE_BYTES) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_CACHE_BYTES * 3 / 4) break
            val len = f.length()
            if (f.delete()) total -= len
        }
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
