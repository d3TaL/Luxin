package io.github.d3tal.luxin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Collections
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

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
 *
 * Cache capacity (512) holds all 474 bundled 64×64 ARGB_8888 bitmaps (~7.6 MB RAM) with zero
 * thrashing on zoomed-out maps. Overlay `onDraw()` MUST call [getCachedBitmapForIconId] so the
 * Main thread never performs synchronous ZIP reads or PNG decoding.
 */
object MapIconRepository {
    private const val ASSET_DIR = "map_icons"
    private const val ASSET_ICONS_DIR = "$ASSET_DIR/icons"
    private const val ASSET_TYPE_NAMES = "$ASSET_DIR/type_names.json"
    private const val ASSET_KONGYING_MAP = "$ASSET_DIR/kongying_icon_map.json"
    private const val INVALIDATE_COALESCE_MS = 16L

    // 512 slots fits all 474 64x64 ARGB_8888 icons (~7.6 MB) without eviction thrashing.
    private val bitmapCache = LruCache<String, Bitmap>(512)
    private val missingKeys = Collections.synchronizedSet(HashSet<String>())
    private val inFlightKeys = Collections.synchronizedSet(HashSet<String>())
    private val pendingListeners = CopyOnWriteArraySet<() -> Unit>()
    private val notifyScheduled = AtomicBoolean(false)
    private val catalogLoading = AtomicBoolean(false)

    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mainHandler = Handler(Looper.getMainLooper())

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

    /** Preloads the JSON icon catalog on [Dispatchers.IO] so overlay draws never block on startup. */
    fun preloadCatalogAsync(context: Context, onReady: (() -> Unit)? = null) {
        if (cachedCatalog != null) {
            onReady?.invoke()
            return
        }
        if (onReady != null) pendingListeners.add(onReady)
        if (!catalogLoading.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        ioScope.launch {
            try {
                catalog(appCtx)
            } finally {
                catalogLoading.set(false)
                scheduleListenerFlush()
            }
        }
    }

    /**
     * Strictly non-blocking O(1) lookup for Canvas `onDraw()` on the Main thread.
     *
     * Returns the cached [Bitmap] immediately if present. On a cache miss, returns `null` (so
     * `onDraw` renders a lightweight placeholder for that single frame) and schedules asynchronous
     * decoding on [Dispatchers.IO], invoking [onLoaded] (coalesced per display frame) when ready.
     */
    fun getCachedBitmapForIconId(
        context: Context,
        iconId: Long,
        onLoaded: (() -> Unit)? = null
    ): Bitmap? {
        val cat = cachedCatalog
        if (cat == null) {
            preloadCatalogAsync(context, onLoaded)
            return null
        }
        val key = cat.resolveKey(iconId)
        val effectiveKey = if (key in missingKeys && key != cat.defaultKey) cat.defaultKey else key
        bitmapCache.get(effectiveKey)?.let { if (!it.isRecycled) return it }
        if (effectiveKey in missingKeys) return null

        enqueueDecode(context.applicationContext, effectiveKey, cat.defaultKey, onLoaded)
        return null
    }

    /** Synchronous lookup for non-latency-critical callers (e.g. preset editor list items). */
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

        val decoded = decodeKeyBlocking(context.applicationContext, key)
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
        inFlightKeys.clear()
        pendingListeners.clear()
        synchronized(catalogLock) {
            cachedCatalog = null
        }
    }

    private fun enqueueDecode(
        appCtx: Context,
        key: String,
        defaultKey: String,
        onLoaded: (() -> Unit)?
    ) {
        if (onLoaded != null) pendingListeners.add(onLoaded)
        if (!inFlightKeys.add(key)) return
        ioScope.launch {
            try {
                val decoded = decodeKeyBlocking(appCtx, key)
                if (decoded != null) {
                    bitmapCache.put(key, decoded)
                } else {
                    missingKeys.add(key)
                    if (key != defaultKey && bitmapCache.get(defaultKey) == null && defaultKey !in missingKeys) {
                        val fallback = decodeKeyBlocking(appCtx, defaultKey)
                        if (fallback != null) bitmapCache.put(defaultKey, fallback)
                        else missingKeys.add(defaultKey)
                    }
                }
            } finally {
                inFlightKeys.remove(key)
                scheduleListenerFlush()
            }
        }
    }

    private fun scheduleListenerFlush() {
        if (pendingListeners.isEmpty()) return
        if (!notifyScheduled.compareAndSet(false, true)) return
        mainHandler.postDelayed({
            notifyScheduled.set(false)
            val snapshot = ArrayList(pendingListeners)
            pendingListeners.clear()
            for (listener in snapshot) {
                runCatching { listener() }
            }
        }, INVALIDATE_COALESCE_MS)
    }

    private fun decodeKeyBlocking(appCtx: Context, key: String): Bitmap? = runCatching {
        val overrideFile = File(appCtx.filesDir, "$ASSET_ICONS_DIR/$key.png")
        if (overrideFile.isFile) {
            BitmapFactory.decodeFile(overrideFile.absolutePath)
        } else {
            appCtx.assets.open("$ASSET_ICONS_DIR/$key.png").use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        }
    }.getOrNull()

    private fun readTextWithOverride(context: Context, fileName: String, assetPath: String): String {
        val overrideFile = File(context.filesDir, "$ASSET_DIR/$fileName")
        if (overrideFile.isFile) {
            return overrideFile.readText(Charsets.UTF_8)
        }
        return context.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}
