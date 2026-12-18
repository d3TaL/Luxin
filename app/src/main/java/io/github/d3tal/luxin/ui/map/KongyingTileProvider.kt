package io.github.d3tal.luxin.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import ovh.plrapps.mapcompose.core.TileStreamProvider
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * Disk-cached OkHttp-backed tile provider for MapCompose and loader for underground layer images.
 *
 * Per MapCompose contract, [TileStreamProvider.getTileStream] NEVER throws — missing tiles (404)
 * and transient network errors simply return `null`. Sparse 404 tiles are remembered in-memory for
 * the session so panning across empty map edges doesn't spam the CDN.
 */
object KongyingTileClient {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    // Session cache of confirmed 404 tile keys (Kongying tile grids are sparse).
    private val missingTiles: MutableSet<String> = Collections.synchronizedSet(HashSet())

    // Small in-memory LRU cache for decoded underground overlay bitmaps (keyed by URL, value in KB).
    private val overlayCache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    fun providerFor(context: Context, space: KongyingMapSpace): TileStreamProvider {
        val cacheRoot = File(context.applicationContext.cacheDir, "map_tiles/${space.code}")
        return TileStreamProvider { row, col, zoomLvl ->
            if (row < 0 || col < 0) return@TileStreamProvider null
            val coord = space.tileToKongying(zoomLvl = zoomLvl, col = col, row = row)
            val key = "${space.code}/${coord.z}/${coord.x}_${coord.y}"
            if (key in missingTiles) return@TileStreamProvider null

            val localFile = File(cacheRoot, "${coord.z}/${coord.x}_${coord.y}.tile")
            if (localFile.isFile && localFile.length() > 0L) {
                return@TileStreamProvider runCatching { FileInputStream(localFile) as InputStream }.getOrNull()
            }

            val url = space.tileUrl(coord)
            val bytes = fetchBytes(url, onNotFound = { missingTiles.add(key) }) ?: return@TileStreamProvider null
            if (bytes.isEmpty()) return@TileStreamProvider null

            runCatching {
                localFile.parentFile?.mkdirs()
                val tmp = File(localFile.parentFile, "${localFile.name}.tmp")
                tmp.writeBytes(bytes)
                tmp.renameTo(localFile)
            }
            ByteArrayInputStream(bytes)
        }
    }

    suspend fun loadOverlayBitmap(context: Context, url: String): Bitmap? {
        overlayCache.get(url)?.let { return it }
        return withContext(Dispatchers.IO) {
            overlayCache.get(url)?.let { return@withContext it }
            val cacheDir = File(context.applicationContext.cacheDir, "map_overlays")
            val file = File(cacheDir, "${sha256(url)}.img")
            val bytes = if (file.isFile && file.length() > 0L) {
                runCatching { file.readBytes() }.getOrNull()
            } else {
                val downloaded = fetchBytes(url) ?: return@withContext null
                if (downloaded.isNotEmpty()) {
                    runCatching {
                        cacheDir.mkdirs()
                        val tmp = File(cacheDir, "${file.name}.tmp")
                        tmp.writeBytes(downloaded)
                        tmp.renameTo(file)
                    }
                }
                downloaded
            }
            if (bytes == null || bytes.isEmpty()) return@withContext null
            val bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
            if (bmp != null) {
                overlayCache.put(url, bmp)
            }
            bmp
        }
    }

    private fun fetchBytes(url: String, onNotFound: (() -> Unit)? = null): ByteArray? = runCatching {
        val req = Request.Builder().url(url).get().build()
        httpClient.newCall(req).execute().use { resp ->
            when {
                resp.isSuccessful -> resp.body?.bytes()
                resp.code == 404 || resp.code == 403 -> {
                    onNotFound?.invoke()
                    null
                }
                else -> null
            }
        }
    }.getOrNull()

    private fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) append("%02x".format(b))
        }
    }
}
