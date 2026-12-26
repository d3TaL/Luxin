package io.github.d3tal.luxin.data

import android.content.Context
import io.github.d3tal.luxin.data.filters.BroadFilterStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.ByteArrayInputStream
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
        BroadFilterStore.onItemsUpdated(items)
    }

    internal fun saveAreasCache(context: Context, areas: List<KongyingArea>) {
        runCatching {
            val cacheDir = File(context.applicationContext.filesDir, "kongying_cache").apply { mkdirs() }
            val text = json.encodeToString(ListSerializer(KongyingArea.serializer()), areas)
            KongyingCacheStorage.writeBytesAtomically(
                cacheDir,
                KongyingCacheStorage.AREAS_FILE_NAME,
                text.toByteArray(Charsets.UTF_8)
            )
        }
    }

    /**
     * Restores areas, items, and markers strictly from the active `manifest.json` chunks inside
     * `kongying_cache` (falling back to legacy glob only for pre-manifest caches) if memory
     * stores are currently empty.
     */
    @OptIn(ExperimentalSerializationApi::class)
    suspend fun restoreFromDiskCacheIfNeeded(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (cacheRestored && _items.value.isNotEmpty() && KongyingMarkerStore.size > 0) {
            return@withContext true
        }
        val appCtx = context.applicationContext
        val cacheDir = File(appCtx.filesDir, "kongying_cache")
        if (!cacheDir.isDirectory) return@withContext false

        val areaSpaces = KongyingSyncManager.ensureAreaSpacesLoaded(appCtx)

        val areasFile = File(cacheDir, KongyingCacheStorage.AREAS_FILE_NAME)
        val areas = if (areasFile.isFile) {
            runCatching {
                json.decodeFromString(ListSerializer(KongyingArea.serializer()), areasFile.readText(Charsets.UTF_8))
            }.getOrDefault(emptyList())
        } else emptyList()

        val itemFiles = KongyingCacheStorage.resolveItemFilesToLoad(cacheDir)
        val allItems = mutableListOf<KongyingItem>()
        for ((file, expectedMd5) in itemFiles) {
            runCatching {
                val bytes = if (!expectedMd5.isNullOrBlank()) {
                    KongyingCacheStorage.readVerifiedChunk(cacheDir, file.name, expectedMd5) ?: return@runCatching
                } else {
                    file.readBytes()
                }
                GZIPInputStream(ByteArrayInputStream(bytes)).use { gz ->
                    allItems += json.decodeFromStream(ListSerializer(KongyingItem.serializer()), gz)
                }
            }
        }
        if (allItems.isEmpty()) return@withContext false
        val dedupItems = allItems.associateBy { it.id }.values.toList()
        update(areas, dedupItems)

        val markerFiles = KongyingCacheStorage.resolveMarkerFilesToLoad(cacheDir)
        if (KongyingMarkerStore.size == 0) {
            val areaById = areas.associateBy { it.id }
            val itemById = dedupItems.associateBy { it.id }
            val parsedRecords = mutableListOf<LocalMarkerRecord>()
            for ((file, expectedMd5) in markerFiles) {
                runCatching {
                    val bytes = if (!expectedMd5.isNullOrBlank()) {
                        KongyingCacheStorage.readVerifiedChunk(cacheDir, file.name, expectedMd5) ?: return@runCatching
                    } else {
                        file.readBytes()
                    }
                    GZIPInputStream(ByteArrayInputStream(bytes)).use { gz ->
                        val rawMarkers = json.decodeFromStream(ListSerializer(KongyingMarkerDto.serializer()), gz)
                        for (dto in rawMarkers) {
                            KongyingSyncManager.toLocalMarkerRecord(dto, itemById, areaById, areaSpaces)?.let {
                                parsedRecords += it
                            }
                        }
                    }
                }
            }
            if (parsedRecords.isNotEmpty()) {
                KongyingMarkerStore.replaceAll(parsedRecords)
                val undergroundCount = parsedRecords.count { it.isUnderground || it.levels.isNotEmpty() }
                KongyingSyncManager.reportRestoredFromCache(
                    areaCount = areas.size,
                    itemCount = dedupItems.size,
                    markerChunksTotal = markerFiles.size,
                    markerCount = parsedRecords.size,
                    undergroundMarkerCount = undergroundCount
                )
            }
        }
        true
    }
}
