package io.github.d3tal.luxin.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.security.MessageDigest

/**
 * Active on-disk manifest for `filesDir/kongying_cache`.
 *
 * Guarantees cold-start restoration reads ONLY the chunks from the latest completed sync
 * (preventing stale `.bin` chunks from resurrecting deleted or edited markers).
 */
@Serializable
data class KongyingCacheManifest(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val syncedAtMs: Long = 0L,
    val itemMd5s: List<String> = emptyList(),
    val markerMd5s: List<String> = emptyList(),
    val areaCount: Int = 0,
    val itemCount: Int = 0,
    val markerCount: Int = 0
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/**
 * Pure-JVM helper for verified Kongying chunk caching, manifest persistence, stale-chunk pruning,
 * and `kongying_webapp.json` areaCode → space resolution.
 */
object KongyingCacheStorage {

    const val MANIFEST_FILE_NAME = "manifest.json"
    const val AREAS_FILE_NAME = "areas.json"
    private const val ITEM_PREFIX = "items_"
    private const val MARKER_PREFIX = "markers_"
    private const val CHUNK_SUFFIX = ".bin"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun itemChunkFileName(md5: String): String = "$ITEM_PREFIX$md5$CHUNK_SUFFIX"
    fun markerChunkFileName(md5: String): String = "$MARKER_PREFIX$md5$CHUNK_SUFFIX"

    fun md5Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(bytes)
        val hex = CharArray(digest.size * 2)
        val digits = "0123456789abcdef"
        for (i in digest.indices) {
            val b = digest[i].toInt() and 0xFF
            hex[i * 2] = digits[b ushr 4]
            hex[i * 2 + 1] = digits[b and 0x0F]
        }
        return String(hex)
    }

    fun isGzipHeader(bytes: ByteArray): Boolean =
        bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()

    fun isValidChunkBytes(bytes: ByteArray, expectedMd5: String): Boolean {
        if (bytes.isEmpty() || !isGzipHeader(bytes)) return false
        val expected = expectedMd5.trim().lowercase()
        if (expected.isEmpty()) return true
        return md5Hex(bytes) == expected
    }

    /**
     * Reads a cached chunk and verifies its GZIP header + MD5 digest.
     * Deletes corrupt files so they are cleanly re-downloaded on the next fetch.
     */
    fun readVerifiedChunk(cacheDir: File, fileName: String, expectedMd5: String): ByteArray? {
        val file = File(cacheDir, fileName)
        if (!file.isFile || file.length() <= 0L) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (!isValidChunkBytes(bytes, expectedMd5)) {
            runCatching { file.delete() }
            return null
        }
        return bytes
    }

    fun writeBytesAtomically(cacheDir: File, fileName: String, bytes: ByteArray) {
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val target = File(cacheDir, fileName)
        val tmp = File(cacheDir, "$fileName.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    fun saveManifestAtomically(cacheDir: File, manifest: KongyingCacheManifest) {
        val text = json.encodeToString(manifest)
        writeBytesAtomically(cacheDir, MANIFEST_FILE_NAME, text.toByteArray(Charsets.UTF_8))
    }

    fun loadManifest(cacheDir: File): KongyingCacheManifest? {
        val file = File(cacheDir, MANIFEST_FILE_NAME)
        if (!file.isFile) return null
        return runCatching {
            json.decodeFromString(KongyingCacheManifest.serializer(), file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    /**
     * Removes stale `items_*.bin`, `markers_*.bin`, and leftover `*.tmp` files not present
     * in the active manifest. Returns the number of removed files.
     */
    fun pruneObsoleteChunks(
        cacheDir: File,
        activeItemMd5s: Set<String>,
        activeMarkerMd5s: Set<String>
    ): Int {
        if (!cacheDir.isDirectory) return 0
        val keepNames = HashSet<String>(activeItemMd5s.size + activeMarkerMd5s.size + 4)
        keepNames.add(MANIFEST_FILE_NAME)
        keepNames.add(AREAS_FILE_NAME)
        for (md5 in activeItemMd5s) keepNames.add(itemChunkFileName(md5))
        for (md5 in activeMarkerMd5s) keepNames.add(markerChunkFileName(md5))

        var deleted = 0
        val files = cacheDir.listFiles() ?: return 0
        for (file in files) {
            if (!file.isFile) continue
            val name = file.name
            val isManagedChunk = (name.startsWith(ITEM_PREFIX) || name.startsWith(MARKER_PREFIX)) &&
                name.endsWith(CHUNK_SUFFIX)
            val isTemp = name.endsWith(".tmp")
            if ((isManagedChunk && name !in keepNames) || isTemp) {
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    deleted++
                }
            }
        }
        return deleted
    }

    /**
     * Resolves item chunk files to restore on cold start.
     * Strictly uses `manifest.json` when present; falls back to legacy glob only for caches
     * downloaded before `manifest.json` existed.
     */
    fun resolveItemFilesToLoad(cacheDir: File): List<Pair<File, String?>> {
        val manifest = loadManifest(cacheDir)
        if (manifest != null && manifest.itemMd5s.isNotEmpty()) {
            return manifest.itemMd5s.mapNotNull { md5 ->
                val f = File(cacheDir, itemChunkFileName(md5))
                if (f.isFile) f to md5 else null
            }
        }
        return cacheDir.listFiles { f ->
            f.isFile && f.name.startsWith(ITEM_PREFIX) && f.name.endsWith(CHUNK_SUFFIX)
        }?.sortedBy { it.name }?.map { f ->
            val md5 = f.name.removePrefix(ITEM_PREFIX).removeSuffix(CHUNK_SUFFIX)
            f to md5
        }.orEmpty()
    }

    /**
     * Resolves marker chunk files to restore on cold start.
     * Strictly uses `manifest.json` when present; falls back to legacy glob only if absent.
     */
    fun resolveMarkerFilesToLoad(cacheDir: File): List<Pair<File, String?>> {
        val manifest = loadManifest(cacheDir)
        if (manifest != null && manifest.markerMd5s.isNotEmpty()) {
            return manifest.markerMd5s.mapNotNull { md5 ->
                val f = File(cacheDir, markerChunkFileName(md5))
                if (f.isFile) f to md5 else null
            }
        }
        return cacheDir.listFiles { f ->
            f.isFile && f.name.startsWith(MARKER_PREFIX) && f.name.endsWith(CHUNK_SUFFIX)
        }?.sortedBy { it.name }?.map { f ->
            val md5 = f.name.removePrefix(MARKER_PREFIX).removeSuffix(CHUNK_SUFFIX)
            f to md5
        }.orEmpty()
    }

    /**
     * Parses `tiles` from `kongying_webapp.json`, resolving 1-level `extend` inheritance
     * so every `A:*` areaCode maps directly to its tile space code (`twt702`, `kzsd2`, `moon2`, ...).
     */
    fun parseWebappAreaSpaces(webappJson: String): Map<String, String> {
        val root = runCatching { json.parseToJsonElement(webappJson) as? JsonObject }.getOrNull()
            ?: return emptyMap()
        val tiles = root["tiles"] as? JsonObject ?: return emptyMap()
        val rawCode = HashMap<String, String>(tiles.size)
        val rawExtend = HashMap<String, String>(tiles.size)
        for ((key, value) in tiles) {
            val obj = value as? JsonObject ?: continue
            (obj["code"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let {
                rawCode[key] = it
            }
            (obj["extend"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let {
                rawExtend[key] = it
            }
        }
        val resolved = HashMap<String, String>(tiles.size)
        for (key in tiles.keys) {
            if (!key.startsWith("A:")) continue
            var cur: String? = key
            var depth = 0
            var foundCode: String? = null
            while (cur != null && depth < 5) {
                val direct = rawCode[cur]
                if (direct != null) {
                    foundCode = direct
                    break
                }
                cur = rawExtend[cur]
                depth++
            }
            if (foundCode != null) {
                resolved[key] = foundCode
            }
        }
        return resolved
    }
}
