package io.github.d3tal.luxin.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * In-memory catalog of Kongying areas and items, populated on sync and lazily restored from
 * the local `kongying_cache` directory so presets and filters work offline after app restart.
 */
object KongyingCatalogStore {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val _areas = MutableStateFlow<List<KongyingArea>>(emptyList())
    val areas: StateFlow<List<KongyingArea>> = _areas.asStateFlow()

    private val _items = MutableStateFlow<List<KongyingItem>>(emptyList())
    val items: StateFlow<List<KongyingItem>> = _items.asStateFlow()

    @Volatile
    private var areaByIdMap: Map<Long, KongyingArea> = emptyMap()

    @Volatile
    private var itemByIdMap: Map<Long, KongyingItem> = emptyMap()

    @Volatile
    private var cacheRestored = false

    fun areaById(id: Long): KongyingArea? = areaByIdMap[id]
    fun itemById(id: Long): KongyingItem? = itemByIdMap[id]

    fun update(areas: List<KongyingArea>, items: List<KongyingItem>) {
        areaByIdMap = areas.associateBy { it.id }
        itemByIdMap = items.associateBy { it.id }
        _areas.value = areas
        _items.value = items
        cacheRestored = true
    }

    internal fun saveAreasCache(context: Context, areas: List<KongyingArea>) {
        runCatching {
            val cacheDir = File(context.applicationContext.filesDir, "kongying_cache").apply { mkdirs() }
            val text = json.encodeToString(ListSerializer(KongyingArea.serializer()), areas)
            File(cacheDir, "areas.json").writeText(text, Charsets.UTF_8)
        }
    }

    /**
     * Restores areas, items, and markers from the already-downloaded `kongying_cache` files
     * if memory stores are currently empty.
     */
    suspend fun restoreFromDiskCacheIfNeeded(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (cacheRestored && _items.value.isNotEmpty() && KongyingMarkerStore.size > 0) {
            return@withContext true
        }
        val cacheDir = File(context.applicationContext.filesDir, "kongying_cache")
        if (!cacheDir.isDirectory) return@withContext false

        val areasFile = File(cacheDir, "areas.json")
        val areas = if (areasFile.isFile) {
            runCatching {
                json.decodeFromString(ListSerializer(KongyingArea.serializer()), areasFile.readText(Charsets.UTF_8))
            }.getOrDefault(emptyList())
        } else emptyList()

        val itemFiles = cacheDir.listFiles { f -> f.isFile && f.name.startsWith("items_") && f.name.endsWith(".bin") }
            ?.sortedBy { it.name }.orEmpty()
        val allItems = mutableListOf<KongyingItem>()
        for (file in itemFiles) {
            runCatching {
                val decoded = GZIPInputStream(file.inputStream()).bufferedReader(Charsets.UTF_8).use { it.readText() }
                allItems += json.decodeFromString(ListSerializer(KongyingItem.serializer()), decoded)
            }
        }
        if (allItems.isEmpty()) return@withContext false
        val dedupItems = allItems.associateBy { it.id }.values.toList()
        update(areas, dedupItems)

        if (KongyingMarkerStore.size == 0) {
            val areaById = areas.associateBy { it.id }
            val itemById = dedupItems.associateBy { it.id }
            val markerFiles = cacheDir.listFiles { f -> f.isFile && f.name.startsWith("markers_") && f.name.endsWith(".bin") }
                ?.sortedBy { it.name }.orEmpty()
            val parsedRecords = mutableListOf<LocalMarkerRecord>()
            for (file in markerFiles) {
                runCatching {
                    val decoded = GZIPInputStream(file.inputStream()).bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val rawMarkers = json.decodeFromString(ListSerializer(KongyingMarkerDto.serializer()), decoded)
                    for (dto in rawMarkers) {
                        KongyingSyncManager.toLocalMarkerRecord(dto, itemById, areaById)?.let { parsedRecords += it }
                    }
                }
            }
            if (parsedRecords.isNotEmpty()) {
                KongyingMarkerStore.replaceAll(parsedRecords)
            }
        }
        true
    }
}
