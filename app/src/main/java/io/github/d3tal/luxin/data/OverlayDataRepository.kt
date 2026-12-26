package io.github.d3tal.luxin.data

import android.content.Context
import io.github.d3tal.luxin.data.db.FilterPresetEntity
import io.github.d3tal.luxin.data.db.HiddenMarkerEntity
import io.github.d3tal.luxin.data.db.LocalizationSources
import io.github.d3tal.luxin.data.db.LocalizedNameEntity
import io.github.d3tal.luxin.data.db.LuxinDatabase
import io.github.d3tal.luxin.data.db.MarkerSources
import io.github.d3tal.luxin.data.db.ProgressEntity
import io.github.d3tal.luxin.data.db.ProgressOrigins
import io.github.d3tal.luxin.data.filters.BroadFilterCatalog
import io.github.d3tal.luxin.data.filters.BroadFilterIndex
import io.github.d3tal.luxin.data.filters.BroadFilterStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/** Immutable UI model for a filter preset stored in Room. */
data class FilterPresetSummary(
    val id: Long,
    val name: String,
    val enabled: Boolean,
    val sortOrder: Int,
    val itemIds: Set<Long>,
    val filterKeys: Set<String> = emptySet()
)

/** Combined snapshot of user filters & progress consumed by the overlay and app. */
data class OverlayDataSnapshot(
    val collectedMarkerIds: Set<Long> = emptySet(),
    val hiddenMarkerIds: Set<Long> = emptySet(),
    val presets: List<FilterPresetSummary> = emptyList(),
    val activeBroadFilterKeys: Set<String> = emptySet(),
    val broadFilterIndex: BroadFilterIndex = BroadFilterIndex.EMPTY,
    val manualLocalizedNames: Map<Pair<String, Long>, String> = emptyMap(),
    /** Per-marker progress origin (`manual`, `import_kongying`, `import_appsample`, …). */
    val markerOrigins: Map<Long, String> = emptyMap(),
    /** Progress row counts per `origin` (`manual`, `import_kongying`, `import_appsample`, …). */
    val progressOriginCounts: Map<String, Int> = emptyMap(),
    val version: Long = 1L
) {
    /** Number of collected marks that came from imports (any `import_*` origin). */
    val importedProgressCount: Int
        get() = progressOriginCounts.entries.sumOf { (origin, count) ->
            if (ProgressOrigins.isImport(origin)) count else 0
        }

    val activePresets: List<FilterPresetSummary>
        get() = presets.filter { it.enabled }

    /** Total count of active filter selections (enabled broad categories + enabled presets). */
    val activeFilterCount: Int
        get() = activeBroadFilterKeys.size + activePresets.size

    /** Monotonic key combining Room data version with the "show collected dimmed" toggle. */
    fun filterVersionKey(showCollectedDimmed: Boolean): Long =
        (version shl 1) or if (showCollectedDimmed) 1L else 0L

    /** Resolves all effective Kongying itemIds for a preset (explicit itemIds ∪ broad filterKeys). */
    fun resolvedItemIdsForPreset(preset: FilterPresetSummary): Set<Long> {
        if (preset.filterKeys.isEmpty()) return preset.itemIds
        val union = HashSet<Long>(preset.itemIds.size + 16)
        union.addAll(preset.itemIds)
        union.addAll(broadFilterIndex.resolveItemIds(preset.filterKeys))
        return union
    }

    /**
     * Union of Kongying itemIds across all enabled broad filters and enabled presets,
     * or `null` when neither broad filters nor presets are enabled (meaning show all markers).
     */
    val activeAllowedItemIds: Set<Long>?
        get() {
            val activeP = activePresets
            if (activeBroadFilterKeys.isEmpty() && activeP.isEmpty()) return null
            val union = HashSet<Long>()
            if (activeBroadFilterKeys.isNotEmpty()) {
                union.addAll(broadFilterIndex.resolveItemIds(activeBroadFilterKeys))
            }
            for (preset in activeP) {
                union.addAll(preset.itemIds)
                if (preset.filterKeys.isNotEmpty()) {
                    union.addAll(broadFilterIndex.resolveItemIds(preset.filterKeys))
                }
            }
            return union
        }
}

/** Built-in starter preset templates backed by broad marker filters. */
enum class StarterPresetKind(
    val displayName: String,
    val broadFilterKeys: List<String>
) {
    PUZZLES("Загадки и испытания", listOf("puzzles_all", "time_trial")),
    SEELIE("Феи", listOf("seelie_all")),
    OCULI("Окулусы", listOf("oculi_all")),
    CHESTS("Сундуки", listOf("chests_all")),
    TELEPORTS("Телепорты и Статуи", listOf("waypoints_all"));

    fun matchItemIds(items: List<KongyingItem>, index: BroadFilterIndex = BroadFilterStore.index.value): List<Long> {
        if (index.isReady) {
            val resolved = index.resolveItemIds(broadFilterKeys)
            if (resolved.isNotEmpty()) return resolved.toList()
        }
        return when (this) {
            PUZZLES -> items.filter { 11L in it.typeIdList && it.name != "直接开启" && it.name != "击败魔物" }.map { it.id }
            SEELIE -> items.filter { it.iconId in SEELIE_ICON_IDS || "仙灵" in it.name || "雷灵" in it.name || "幻写灵" in it.name }.map { it.id }
            OCULI -> items.filter { it.iconId in OCULUS_ICON_IDS || ("神瞳" in it.name && it.name != "获取神瞳出现") }.map { it.id }
            CHESTS -> items.filter {
                it.iconId in CHEST_ICON_IDS ||
                    (10L in it.typeIdList && it.name != "宝箱相关") ||
                    ("宝箱" in it.name && it.name != "宝箱相关")
            }.map { it.id }
            TELEPORTS -> items.filter {
                it.iconId in TELEPORT_ICON_IDS || "传送锚点" in it.name || "七天神像" in it.name
            }.map { it.id }
        }
    }

    companion object {
        private val OCULUS_ICON_IDS = setOf(4L, 114L, 176L, 315L, 625L, 814L, 153L, 1167L)
        private val CHEST_ICON_IDS = setOf(6L, 8L, 15L, 14L, 220L)
        private val TELEPORT_ICON_IDS = setOf(48L, 49L, 50L, 51L)
        private val SEELIE_ICON_IDS = setOf(13L, 26L, 180L, 556L, 564L, 732L, 815L, 858L, 1356L)
    }
}

/**
 * Room-backed repository shared by [io.github.d3tal.luxin.overlay.OverlayService] and
 * [io.github.d3tal.luxin.MainActivity].
 */
object OverlayDataRepository {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val initLock = Any()
    private val versionCounter = AtomicLong(1L)

    @Volatile
    private var started = false

    @Volatile
    private var db: LuxinDatabase? = null

    private val _snapshot = MutableStateFlow(OverlayDataSnapshot())
    val snapshot: StateFlow<OverlayDataSnapshot> = _snapshot.asStateFlow()

    fun ensureStarted(context: Context) {
        if (started) return
        synchronized(initLock) {
            if (started) return
            val appCtx = context.applicationContext
            val database = LuxinDatabase.getInstance(appCtx)
            db = database
            started = true

            // Ensure broad filter catalog is loaded and bound to current items.
            BroadFilterStore.ensureCatalog(BroadFilterCatalog.load(appCtx), KongyingCatalogStore.items.value)

            scope.launch {
                BroadFilterStore.index.collect { idx ->
                    _snapshot.value = _snapshot.value.copy(
                        broadFilterIndex = idx,
                        version = versionCounter.incrementAndGet()
                    )
                }
            }
            scope.launch {
                database.progressDao().observeMarkerOrigins(MarkerSources.KONGYING).collect { rows ->
                    val origins = HashMap<Long, String>(rows.size)
                    val counts = HashMap<String, Int>(4)
                    for (row in rows) {
                        origins[row.markerId] = row.origin
                        counts[row.origin] = (counts[row.origin] ?: 0) + 1
                    }
                    _snapshot.value = _snapshot.value.copy(
                        collectedMarkerIds = origins.keys,
                        markerOrigins = origins,
                        progressOriginCounts = counts,
                        version = versionCounter.incrementAndGet()
                    )
                }
            }
            scope.launch {
                database.hiddenMarkerDao().observeMarkerIds(MarkerSources.KONGYING).collect { ids ->
                    _snapshot.value = _snapshot.value.copy(
                        hiddenMarkerIds = ids.toHashSet(),
                        version = versionCounter.incrementAndGet()
                    )
                }
            }
            scope.launch {
                database.activeBroadFilterDao().observeKeys().collect { keys ->
                    _snapshot.value = _snapshot.value.copy(
                        activeBroadFilterKeys = keys.toLinkedSet(),
                        version = versionCounter.incrementAndGet()
                    )
                }
            }
            scope.launch {
                database.filterPresetDao().observeAllWithItems().collect { rows ->
                    val mapped = rows.map { row ->
                        FilterPresetSummary(
                            id = row.preset.id,
                            name = row.preset.name,
                            enabled = row.preset.enabled,
                            sortOrder = row.preset.sortOrder,
                            itemIds = row.items.mapTo(HashSet(row.items.size)) { it.kongyingItemId },
                            filterKeys = row.filterKeys.mapTo(LinkedHashSet(row.filterKeys.size)) { it.filterKey }
                        )
                    }
                    _snapshot.value = _snapshot.value.copy(
                        presets = mapped,
                        version = versionCounter.incrementAndGet()
                    )
                }
            }
            scope.launch {
                database.localizedNameDao().observeAll().collect { rows ->
                    val map = HashMap<Pair<String, Long>, String>(rows.size)
                    for (row in rows) {
                        if (row.source == LocalizationSources.MANUAL || (row.entityType to row.kongyingId) !in map) {
                            map[row.entityType to row.kongyingId] = row.name
                        }
                    }
                    _snapshot.value = _snapshot.value.copy(manualLocalizedNames = map)
                }
            }
        }
    }

    private fun List<String>.toLinkedSet(): Set<String> {
        val out = LinkedHashSet<String>(size)
        for (s in this) if (s.isNotBlank()) out.add(s)
        return out
    }

    private fun requireDb(context: Context): LuxinDatabase {
        ensureStarted(context)
        return requireNotNull(db)
    }

    suspend fun setMarkerCollected(context: Context, markerId: Long, collected: Boolean) = withContext(Dispatchers.IO) {
        val dao = requireDb(context).progressDao()
        if (collected) {
            dao.upsertAll(
                listOf(ProgressEntity(MarkerSources.KONGYING, markerId, System.currentTimeMillis(), ProgressOrigins.MANUAL))
            )
        } else {
            dao.delete(MarkerSources.KONGYING, markerId)
        }
    }

    suspend fun setMarkerHidden(context: Context, markerId: Long, hidden: Boolean) = withContext(Dispatchers.IO) {
        val dao = requireDb(context).hiddenMarkerDao()
        if (hidden) {
            dao.upsertAll(listOf(HiddenMarkerEntity(MarkerSources.KONGYING, markerId, System.currentTimeMillis())))
        } else {
            dao.delete(MarkerSources.KONGYING, markerId)
        }
    }

    suspend fun clearAllHiddenMarkers(context: Context) = withContext(Dispatchers.IO) {
        requireDb(context).hiddenMarkerDao().replaceAll(MarkerSources.KONGYING, emptyList())
    }

    suspend fun toggleBroadFilter(context: Context, filterKey: String) = withContext(Dispatchers.IO) {
        val dao = requireDb(context).activeBroadFilterDao()
        val current = dao.getKeys().toLinkedSet()
        val idx = BroadFilterStore.index.value
        val next = if (idx.catalog.filters.isNotEmpty()) {
            idx.toggleFilterKey(current, filterKey)
        } else {
            if (filterKey in current) current - filterKey else current + filterKey
        }
        dao.replaceAll(next)
    }

    suspend fun clearAllBroadFilters(context: Context) = withContext(Dispatchers.IO) {
        requireDb(context).activeBroadFilterDao().clearAll()
    }

    suspend fun clearAllActiveFilters(context: Context) = withContext(Dispatchers.IO) {
        val database = requireDb(context)
        database.activeBroadFilterDao().clearAll()
        database.filterPresetDao().disableAllPresets()
    }

    suspend fun togglePresetEnabled(context: Context, presetId: Long) = withContext(Dispatchers.IO) {
        val current = _snapshot.value.presets.firstOrNull { it.id == presetId } ?: return@withContext
        requireDb(context).filterPresetDao().setPresetEnabled(presetId, !current.enabled)
    }

    suspend fun disableAllPresets(context: Context) = withContext(Dispatchers.IO) {
        requireDb(context).filterPresetDao().disableAllPresets()
    }

    suspend fun createPreset(
        context: Context,
        name: String,
        itemIds: Collection<Long>,
        filterKeys: Collection<String> = emptyList()
    ): Long = withContext(Dispatchers.IO) {
        val dao = requireDb(context).filterPresetDao()
        val trimmed = name.trim().ifBlank { "Новый пресет" }
        val order = dao.countPresets()
        val id = dao.insertPreset(
            FilterPresetEntity(
                name = trimmed,
                enabled = false,
                sortOrder = order,
                createdAt = System.currentTimeMillis()
            )
        )
        if (itemIds.isNotEmpty()) {
            dao.replacePresetItems(id, itemIds)
        }
        if (filterKeys.isNotEmpty()) {
            dao.replacePresetKeys(id, filterKeys)
        }
        id
    }

    suspend fun updatePreset(
        context: Context,
        presetId: Long,
        name: String,
        itemIds: Collection<Long>,
        filterKeys: Collection<String> = emptyList()
    ) = withContext(Dispatchers.IO) {
        val dao = requireDb(context).filterPresetDao()
        val existing = _snapshot.value.presets.firstOrNull { it.id == presetId } ?: return@withContext
        dao.updatePreset(
            FilterPresetEntity(
                id = presetId,
                name = name.trim().ifBlank { existing.name },
                enabled = existing.enabled,
                sortOrder = existing.sortOrder,
                createdAt = System.currentTimeMillis()
            )
        )
        dao.replacePresetItems(presetId, itemIds)
        dao.replacePresetKeys(presetId, filterKeys)
    }

    suspend fun deletePreset(context: Context, presetId: Long) = withContext(Dispatchers.IO) {
        requireDb(context).filterPresetDao().deletePreset(presetId)
    }

    suspend fun setManualLocalizedName(
        context: Context,
        entityType: String,
        kongyingId: Long,
        name: String,
        locale: String = "ru"
    ) = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        val dao = requireDb(context).localizedNameDao()
        if (trimmed.isEmpty()) {
            dao.delete(entityType, kongyingId, locale)
        } else {
            dao.upsert(
                LocalizedNameEntity(
                    entityType = entityType,
                    kongyingId = kongyingId,
                    locale = locale,
                    name = trimmed,
                    source = LocalizationSources.MANUAL
                )
            )
        }
    }

    /**
     * Seeds helpful starter presets (Puzzles, Seelie, Oculi, Chests, Teleports) backed by dynamic
     * broad filter keys once the Kongying catalog has been synced and no user presets exist yet.
     */
    suspend fun seedStarterPresetsIfEmpty(context: Context, items: List<KongyingItem>) = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext
        val dao = requireDb(context).filterPresetDao()
        if (dao.countPresets() > 0) return@withContext

        var order = 0
        for (kind in StarterPresetKind.entries) {
            val matched = kind.matchItemIds(items)
            if (matched.isNotEmpty()) {
                val id = dao.insertPreset(
                    FilterPresetEntity(
                        name = kind.displayName,
                        enabled = false,
                        sortOrder = order++,
                        createdAt = System.currentTimeMillis()
                    )
                )
                dao.replacePresetKeys(id, kind.broadFilterKeys)
            }
        }
    }

    /** Creates a single starter preset backed by broad filter keys; returns true if any items matched. */
    suspend fun createStarterPreset(
        context: Context,
        kind: StarterPresetKind,
        items: List<KongyingItem>
    ): Boolean = withContext(Dispatchers.IO) {
        val matched = kind.matchItemIds(items)
        if (matched.isEmpty()) return@withContext false
        createPreset(
            context = context,
            name = kind.displayName,
            itemIds = emptyList(),
            filterKeys = kind.broadFilterKeys
        )
        true
    }

    suspend fun exportLuxinBackupJson(context: Context): String = withContext(Dispatchers.IO) {
        val database = requireDb(context)
        val progress = database.progressDao().getAll(MarkerSources.KONGYING)
        val hidden = database.hiddenMarkerDao().getAll(MarkerSources.KONGYING)
        val presetRows = database.filterPresetDao().getAllWithItems()
        val presets = presetRows.map { row ->
            row.preset to row.items.map { it.kongyingItemId }
        }
        val presetKeys = presetRows.associate { row ->
            row.preset.id to row.filterKeys.map { it.filterKey }
        }
        val activeBroad = database.activeBroadFilterDao().getKeys()
        val manualNames = database.localizedNameDao().getBySource(LocalizationSources.MANUAL)
        val wishAccounts = database.wishDao().getAllAccounts()
        val wishRecords = database.wishDao().getAllRecords()
        ProgressImportExport.encodeLuxinBackup(
            progress = progress,
            hiddenMarkers = hidden,
            presets = presets,
            localizedNames = manualNames,
            wishAccounts = wishAccounts,
            wishRecords = wishRecords,
            presetFilterKeysByPresetId = presetKeys,
            activeBroadFilters = activeBroad
        )
    }

    suspend fun importProgressJson(
        context: Context,
        rawJson: String,
        mode: ImportMode,
        knownMarkerIds: Set<Long> = emptySet()
    ): ImportReport = withContext(Dispatchers.IO) {
        val database = requireDb(context)
        if (KongyingMarkerStore.size == 0) {
            KongyingCatalogStore.restoreFromDiskCacheIfNeeded(context)
        }
        val effectiveKnownIds = if (knownMarkerIds.isNotEmpty()) {
            knownMarkerIds
        } else {
            KongyingMarkerStore.allMarkers.value.mapTo(HashSet()) { it.id }
        }
        val parsed = ProgressImportExport.parseImportJson(
            rawJson = rawJson,
            knownMarkerIds = effectiveKnownIds,
            spatialLookup = KongyingStoreSpatialLookup
        )

        val existingIds = database.progressDao().getAll(MarkerSources.KONGYING).mapTo(HashSet()) { it.markerId }
        val alreadyPresent = if (mode == ImportMode.MERGE) {
            parsed.progress.count { it.markerId in existingIds }
        } else 0
        val newProgressCount = parsed.progress.size - alreadyPresent

        when (mode) {
            ImportMode.MERGE -> {
                if (parsed.progress.isNotEmpty()) {
                    database.progressDao().upsertAll(parsed.progress)
                }
                if (parsed.hiddenMarkers.isNotEmpty()) {
                    database.hiddenMarkerDao().upsertAll(parsed.hiddenMarkers)
                }
                if (parsed.presets.isNotEmpty()) {
                    val presetDao = database.filterPresetDao()
                    val existingNames = presetDao.getAllWithItems().associate { it.preset.name to it.preset.id }
                    var nextOrder = presetDao.countPresets()
                    for (bp in parsed.presets) {
                        val targetId = existingNames[bp.name] ?: presetDao.insertPreset(
                            FilterPresetEntity(
                                name = bp.name,
                                enabled = bp.enabled,
                                sortOrder = nextOrder++,
                                createdAt = System.currentTimeMillis()
                            )
                        )
                        presetDao.replacePresetItems(targetId, bp.itemIds)
                        presetDao.replacePresetKeys(targetId, bp.filterKeys)
                    }
                }
                if (parsed.activeBroadFilters.isNotEmpty()) {
                    val existing = database.activeBroadFilterDao().getKeys()
                    database.activeBroadFilterDao().replaceAll(existing + parsed.activeBroadFilters)
                }
                if (parsed.localizedNames.isNotEmpty()) {
                    database.localizedNameDao().upsertAll(parsed.localizedNames)
                }
                if (parsed.wishAccounts.isNotEmpty()) {
                    database.wishDao().upsertAccounts(parsed.wishAccounts)
                }
                if (parsed.wishRecords.isNotEmpty()) {
                    database.wishDao().upsertRecords(parsed.wishRecords)
                }
            }
            ImportMode.REPLACE -> {
                database.progressDao().replaceAll(MarkerSources.KONGYING, parsed.progress)
                if (parsed.format == DetectedImportFormat.LUXIN_BACKUP) {
                    database.hiddenMarkerDao().replaceAll(MarkerSources.KONGYING, parsed.hiddenMarkers)
                    val presetDao = database.filterPresetDao()
                    presetDao.clearAllPresets()
                    parsed.presets.forEachIndexed { idx, bp ->
                        val id = presetDao.insertPreset(
                            FilterPresetEntity(
                                name = bp.name,
                                enabled = bp.enabled,
                                sortOrder = idx,
                                createdAt = System.currentTimeMillis()
                            )
                        )
                        presetDao.replacePresetItems(id, bp.itemIds)
                        presetDao.replacePresetKeys(id, bp.filterKeys)
                    }
                    database.activeBroadFilterDao().replaceAll(parsed.activeBroadFilters)
                    database.localizedNameDao().clearBySource(LocalizationSources.MANUAL)
                    if (parsed.localizedNames.isNotEmpty()) {
                        database.localizedNameDao().upsertAll(parsed.localizedNames)
                    }
                    if (parsed.wishAccounts.isNotEmpty() || parsed.wishRecords.isNotEmpty()) {
                        database.wishDao().replaceAll(parsed.wishAccounts, parsed.wishRecords)
                    }
                }
            }
        }

        ImportReport(
            format = parsed.format,
            mode = mode,
            importedProgressCount = if (mode == ImportMode.MERGE) newProgressCount else parsed.progress.size,
            alreadyPresentCount = alreadyPresent,
            unknownIdCount = parsed.unknownIdCount,
            skippedFieldsCount = parsed.skippedFieldsCount,
            importedHiddenCount = parsed.hiddenMarkers.size,
            importedPresetsCount = parsed.presets.size,
            importedNamesCount = parsed.localizedNames.size,
            importedWishesCount = parsed.wishRecords.size,
            knownIdsChecked = parsed.knownIdsChecked,
            externalStats = parsed.externalStats
        )
    }
}
