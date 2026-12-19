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
    val itemIds: Set<Long>
)

/** Combined snapshot of user filters & progress consumed by the overlay and app. */
data class OverlayDataSnapshot(
    val collectedMarkerIds: Set<Long> = emptySet(),
    val hiddenMarkerIds: Set<Long> = emptySet(),
    val presets: List<FilterPresetSummary> = emptyList(),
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

    /** Monotonic key combining Room data version with the "show collected dimmed" toggle. */
    fun filterVersionKey(showCollectedDimmed: Boolean): Long =
        (version shl 1) or if (showCollectedDimmed) 1L else 0L

    /**
     * Union of Kongying itemIds across all enabled presets, or null when no preset is enabled
     * (meaning show all markers).
     */
    val activeAllowedItemIds: Set<Long>?
        get() {
            val active = activePresets
            if (active.isEmpty()) return null
            val union = HashSet<Long>()
            for (preset in active) {
                union.addAll(preset.itemIds)
            }
            return union
        }
}

/** Built-in starter preset templates built directly from Kongying catalog items. */
enum class StarterPresetKind(val displayName: String) {
    OCULI("Окулусы"),
    CHESTS("Сундуки"),
    TELEPORTS("Телепорты и Статуи");

    fun matchItemIds(items: List<KongyingItem>): List<Long> = when (this) {
        OCULI -> items.filter { it.iconId in OCULUS_ICON_IDS || "神瞳" in it.name }.map { it.id }
        CHESTS -> items.filter { it.iconId in CHEST_ICON_IDS || "宝箱" in it.name }.map { it.id }
        TELEPORTS -> items.filter {
            it.iconId in TELEPORT_ICON_IDS || "传送锚点" in it.name || "七天神像" in it.name
        }.map { it.id }
    }

    companion object {
        private val OCULUS_ICON_IDS = setOf(4L, 114L, 194L, 315L, 625L, 814L, 153L, 1167L)
        private val CHEST_ICON_IDS = setOf(6L, 8L, 15L, 16L, 269L, 456L)
        private val TELEPORT_ICON_IDS = setOf(49L, 1L, 2L, 3L)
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
            val database = LuxinDatabase.getInstance(context.applicationContext)
            db = database
            started = true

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
                database.filterPresetDao().observeAllWithItems().collect { rows ->
                    val mapped = rows.map { row ->
                        FilterPresetSummary(
                            id = row.preset.id,
                            name = row.preset.name,
                            enabled = row.preset.enabled,
                            sortOrder = row.preset.sortOrder,
                            itemIds = row.items.mapTo(HashSet(row.items.size)) { it.kongyingItemId }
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

    suspend fun togglePresetEnabled(context: Context, presetId: Long) = withContext(Dispatchers.IO) {
        val current = _snapshot.value.presets.firstOrNull { it.id == presetId } ?: return@withContext
        requireDb(context).filterPresetDao().setPresetEnabled(presetId, !current.enabled)
    }

    suspend fun disableAllPresets(context: Context) = withContext(Dispatchers.IO) {
        requireDb(context).filterPresetDao().disableAllPresets()
    }

    suspend fun createPreset(context: Context, name: String, itemIds: Collection<Long>): Long = withContext(Dispatchers.IO) {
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
        id
    }

    suspend fun updatePreset(context: Context, presetId: Long, name: String, itemIds: Collection<Long>) =
        withContext(Dispatchers.IO) {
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
     * Seeds helpful starter presets (Oculi, Chests, Teleports) using real Kongying itemIds once
     * the Kongying catalog has been synced and no user presets exist yet.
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
                dao.replacePresetItems(id, matched)
            }
        }
    }

    /** Creates a single starter preset from the current catalog; returns true if any items matched. */
    suspend fun createStarterPreset(
        context: Context,
        kind: StarterPresetKind,
        items: List<KongyingItem>
    ): Boolean = withContext(Dispatchers.IO) {
        val matched = kind.matchItemIds(items)
        if (matched.isEmpty()) return@withContext false
        createPreset(context, kind.displayName, matched)
        true
    }

    suspend fun exportLuxinBackupJson(context: Context): String = withContext(Dispatchers.IO) {
        val database = requireDb(context)
        val progress = database.progressDao().getAll(MarkerSources.KONGYING)
        val hidden = database.hiddenMarkerDao().getAll(MarkerSources.KONGYING)
        val presets = database.filterPresetDao().getAllWithItems().map { row ->
            row.preset to row.items.map { it.kongyingItemId }
        }
        val manualNames = database.localizedNameDao().getBySource(LocalizationSources.MANUAL)
        val wishAccounts = database.wishDao().getAllAccounts()
        val wishRecords = database.wishDao().getAllRecords()
        ProgressImportExport.encodeLuxinBackup(
            progress = progress,
            hiddenMarkers = hidden,
            presets = presets,
            localizedNames = manualNames,
            wishAccounts = wishAccounts,
            wishRecords = wishRecords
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
                    }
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
                    }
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
