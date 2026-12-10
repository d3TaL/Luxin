package io.github.d3tal.luxin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Collections

@Serializable
data class KongyingIconMapPayload(
    val iconIdToKey: Map<String, String> = emptyMap(),
    val typeFallback: Map<String, String> = emptyMap(),
    val defaultKey: String = "o77"
)

/**
 * Pure Kotlin dictionary mapping Kongying [LocalMarkerRecord.iconId] to bundled map icon keys
 * (`o2`, `o5`, `o17`, ...) and their names from `type_names.json`.
 */
class MapIconCatalog(
    val typeNames: Map<String, String>,
    val iconIdToKey: Map<Long, String>,
    val typeFallback: Map<Long, String>,
    val defaultKey: String
) {
    /**
     * Resolves a Kongying [iconId] to a map icon key (`o...`).
     * Falls back to [fallbackTypeId] (Kongying item type) and finally [defaultKey].
     */
    fun resolveKey(iconId: Long, fallbackTypeId: Long? = null): String {
        iconIdToKey[iconId]?.let { return it }
        if (fallbackTypeId != null) {
            typeFallback[fallbackTypeId]?.let { return it }
        }
        return defaultKey
    }

    /** Returns the English/dictionary label for an icon key (e.g. `"o5"` -> `"Anemoculus"`). */
    fun nameForKey(key: String): String? = typeNames[key]

    /** Returns the dictionary label for a Kongying [iconId], if mapped. */
    fun nameForIconId(iconId: Long): String? = iconIdToKey[iconId]?.let { typeNames[it] }

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        val EMPTY = MapIconCatalog(
            typeNames = emptyMap(),
            iconIdToKey = emptyMap(),
            typeFallback = emptyMap(),
            defaultKey = "o77"
        )

        fun parse(typeNamesJson: String, kongyingMapJson: String): MapIconCatalog {
            val names = json.decodeFromString(
                MapSerializer(String.serializer(), String.serializer()),
                typeNamesJson
            )
            val payload = json.decodeFromString(KongyingIconMapPayload.serializer(), kongyingMapJson)
            val idMap = HashMap<Long, String>(payload.iconIdToKey.size)
            for ((k, v) in payload.iconIdToKey) {
                val id = k.toLongOrNull() ?: continue
                if (v.isNotBlank()) idMap[id] = v
            }
            val typeMap = HashMap<Long, String>(payload.typeFallback.size)
            for ((k, v) in payload.typeFallback) {
                val id = k.toLongOrNull() ?: continue
                if (v.isNotBlank()) typeMap[id] = v
            }
            return MapIconCatalog(
                typeNames = names,
                iconIdToKey = idMap,
                typeFallback = typeMap,
                defaultKey = payload.defaultKey.ifBlank { "o77" }
            )
        }
    }
}

/**
 * Loads and caches 64×64 teardrop marker PNGs from `assets/map_icons/icons/`
 * (with optional user override in `filesDir/map_icons/icons/`).
 */
object MapIconRepository {
    private const val ASSET_DIR = "map_icons"
    private const val ASSET_ICONS_DIR = "$ASSET_DIR/icons"
    private const val ASSET_TYPE_NAMES = "$ASSET_DIR/type_names.json"
    private const val ASSET_KONGYING_MAP = "$ASSET_DIR/kongying_icon_map.json"

    // 256 × ~16 KB ≈ 4 MB max RAM for 64×64 ARGB_8888 bitmaps.
    private val bitmapCache = LruCache<String, Bitmap>(256)
    private val missingKeys = Collections.synchronizedSet(HashSet<String>())

    @Volatile
    private var cachedCatalog: MapIconCatalog? = null
    private val catalogLock = Any()

    fun catalog(context: Context): MapIconCatalog {
        cachedCatalog?.let { return it }
        return synchronized(catalogLock) {
            cachedCatalog?.let { return@synchronized it }
            val appCtx = context.applicationContext
            val loaded = runCatching {
                val typeNamesJson = readTextWithOverride(appCtx, "type_names.json", ASSET_TYPE_NAMES)
                val mapJson = readTextWithOverride(appCtx, "kongying_icon_map.json", ASSET_KONGYING_MAP)
                MapIconCatalog.parse(typeNamesJson, mapJson)
            }.getOrDefault(MapIconCatalog.EMPTY)
            cachedCatalog = loaded
            loaded
        }
    }

    fun getBitmapForIconId(context: Context, iconId: Long): Bitmap? {
        val cat = catalog(context)
        val key = cat.resolveKey(iconId)
        return getBitmapForKey(context, key)
            ?: if (key != cat.defaultKey) getBitmapForKey(context, cat.defaultKey) else null
    }

    fun getBitmapForKey(context: Context, key: String): Bitmap? {
        if (key.isBlank()) return null
        bitmapCache.get(key)?.let { if (!it.isRecycled) return it }
        if (key in missingKeys) return null

        val appCtx = context.applicationContext
        val decoded = runCatching {
            val overrideFile = File(appCtx.filesDir, "$ASSET_ICONS_DIR/$key.png")
            if (overrideFile.isFile) {
                BitmapFactory.decodeFile(overrideFile.absolutePath)
            } else {
                appCtx.assets.open("$ASSET_ICONS_DIR/$key.png").use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }
        }.getOrNull()

        if (decoded != null) {
            bitmapCache.put(key, decoded)
            return decoded
        }
        missingKeys.add(key)
        return null
    }

    fun clearCache() {
        bitmapCache.evictAll()
        missingKeys.clear()
        synchronized(catalogLock) {
            cachedCatalog = null
        }
    }

    private fun readTextWithOverride(context: Context, fileName: String, assetPath: String): String {
        val overrideFile = File(context.filesDir, "$ASSET_DIR/$fileName")
        if (overrideFile.isFile) {
            return overrideFile.readText(Charsets.UTF_8)
        }
        return context.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}
