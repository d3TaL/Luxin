package io.github.d3tal.luxin.data.wish

import android.content.Context
import io.github.d3tal.luxin.data.ImportMode
import io.github.d3tal.luxin.data.db.LuxinDatabase
import io.github.d3tal.luxin.data.db.WishAccountEntity
import io.github.d3tal.luxin.data.db.WishRecordEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream

data class WishMergeResult(
    val mergedRecords: List<WishRecordEntity>,
    val obsoleteIdsToDelete: List<String>,
    val addedCount: Int,
    val upgradedCount: Int,
    val duplicateCount: Int
)

/**
 * Pure-Kotlin deduplication & merge engine bridging real HoYoverse IDs (from game API / UIGF)
 * with synthetic IDs (from Paimon.moe Excel/JSON exports without pull IDs).
 */
object WishRecordMerger {

    fun merge(
        existing: List<WishRecordEntity>,
        incoming: List<WishRecordEntity>,
        targetUid: String
    ): WishMergeResult {
        val existingById = LinkedHashMap<String, WishRecordEntity>(existing.size * 2)
        for (rec in existing) {
            existingById[rec.recordId] = rec.copy(uid = targetUid)
        }

        // Index existing records by (bannerGroup, time, itemKey) -> mutable queue of recordIds
        fun slotKey(r: WishRecordEntity): String = "${r.bannerGroup}|${r.time}|${r.itemKey}"

        val realSlots = HashMap<String, MutableList<String>>()
        val synthSlots = HashMap<String, MutableList<String>>()
        for (rec in existingById.values) {
            val map = if (rec.hasRealId) realSlots else synthSlots
            map.getOrPut(slotKey(rec)) { ArrayList(2) }.add(rec.recordId)
        }

        val obsoleteIds = ArrayList<String>()
        var added = 0
        var upgraded = 0
        var duplicates = 0

        val normalizedIncoming = WishStatsCalculator.sortChronologically(
            incoming.map { it.copy(uid = targetUid) }
        )

        for (inc in normalizedIncoming) {
            // 1. Exact recordId match (both real or identical synthetic slot)
            val exact = existingById[inc.recordId]
            if (exact != null) {
                if (!exact.hasRealId && inc.hasRealId) {
                    existingById[inc.recordId] = inc
                    upgraded++
                } else {
                    duplicates++
                }
                continue
            }

            val sKey = slotKey(inc)
            if (inc.hasRealId) {
                // 2. Real API pull matching an existing synthetic Excel pull -> upgrade in place!
                val matchingSynth = synthSlots[sKey]?.removeFirstOrNull()
                if (matchingSynth != null) {
                    existingById.remove(matchingSynth)
                    obsoleteIds.add(matchingSynth)
                    existingById[inc.recordId] = inc
                    realSlots.getOrPut(sKey) { ArrayList(2) }.add(inc.recordId)
                    upgraded++
                } else {
                    existingById[inc.recordId] = inc
                    realSlots.getOrPut(sKey) { ArrayList(2) }.add(inc.recordId)
                    added++
                }
            } else {
                // 3. Synthetic Excel pull matching an already-saved real API pull -> skip duplicate!
                val realList = realSlots[sKey]
                if (!realList.isNullOrEmpty()) {
                    realList.removeAt(0)
                    duplicates++
                } else {
                    // Also avoid adding duplicate synthetic pulls on repeated Excel imports
                    val synthList = synthSlots[sKey]
                    if (!synthList.isNullOrEmpty()) {
                        synthList.removeAt(0)
                        duplicates++
                    } else {
                        existingById[inc.recordId] = inc
                        added++
                    }
                }
            }
        }

        return WishMergeResult(
            mergedRecords = WishStatsCalculator.sortChronologically(existingById.values.toList()),
            obsoleteIdsToDelete = obsoleteIds,
            addedCount = added,
            upgradedCount = upgraded,
            duplicateCount = duplicates
        )
    }
}

data class WishDataSnapshot(
    val accounts: List<WishAccountEntity> = emptyList(),
    val selectedUid: String = "",
    val recordsByUid: Map<String, List<WishRecordEntity>> = emptyMap(),
    val summary: AccountWishSummary = AccountWishSummary()
) {
    val activeAccount: WishAccountEntity?
        get() = accounts.firstOrNull { it.uid == selectedUid } ?: accounts.firstOrNull()
}

data class WishSyncUiState(
    val running: Boolean = false,
    val bannerProgress: List<BannerSyncProgress> = emptyList(),
    val statusMessage: String? = null,
    val newFiveStars: List<String> = emptyList(),
    val errorMessage: String? = null
)

data class WishImportSummary(
    val formatLabel: String,
    val addedCount: Int,
    val duplicateCount: Int,
    val totalCount: Int
) {
    fun toUserMessage(): String = buildString {
        append("$formatLabel: добавлено $addedCount")
        if (duplicateCount > 0) append(", уже было $duplicateCount")
    }
}

/**
 * Room-backed Wish Counter repository shared by HomeScreen, ProgressScreen (Wish tab),
 * and Luxin ZIP backup.
 */
object WishRepository {

    const val DEFAULT_IMPORTED_UID = "imported"

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val initLock = Any()

    @Volatile
    private var started = false

    @Volatile
    private var db: LuxinDatabase? = null

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var activeSyncJob: Job? = null

    private val _snapshot = MutableStateFlow(WishDataSnapshot())
    val snapshot: StateFlow<WishDataSnapshot> = _snapshot.asStateFlow()

    private val _syncState = MutableStateFlow(WishSyncUiState())
    val syncState: StateFlow<WishSyncUiState> = _syncState.asStateFlow()

    private var cachedAccounts: List<WishAccountEntity> = emptyList()
    private var cachedRecords: List<WishRecordEntity> = emptyList()
    private var userSelectedUid: String? = null

    fun ensureStarted(context: Context) {
        if (started) return
        synchronized(initLock) {
            if (started) return
            val app = context.applicationContext
            appContext = app
            val database = LuxinDatabase.getInstance(app)
            db = database
            started = true

            scope.launch {
                database.wishDao().observeAccounts().collect { accounts ->
                    cachedAccounts = accounts
                    recomputeSnapshot(app)
                }
            }
            scope.launch {
                database.wishDao().observeAllRecords().collect { records ->
                    cachedRecords = records
                    recomputeSnapshot(app)
                }
            }
        }
    }

    private fun requireDb(context: Context): LuxinDatabase {
        ensureStarted(context)
        return requireNotNull(db)
    }

    private fun recomputeSnapshot(context: Context) {
        val byUid = cachedRecords.groupBy { it.uid }
        val accounts = cachedAccounts.ifEmpty {
            byUid.keys.sorted().map { uid ->
                WishAccountEntity(
                    uid = uid,
                    serverTimeZoneOffset = WishStatsCalculator.inferTimeZoneOffsetFromUid(uid)
                )
            }
        }
        val activeUid = userSelectedUid?.takeIf { uid -> accounts.any { it.uid == uid } }
            ?: accounts.firstOrNull()?.uid.orEmpty()
        val catalog = WishCatalogStore.catalog(context)
        val summary = if (activeUid.isNotEmpty()) {
            WishStatsCalculator.compute(activeUid, byUid[activeUid].orEmpty(), catalog)
        } else {
            AccountWishSummary()
        }
        _snapshot.value = WishDataSnapshot(
            accounts = accounts,
            selectedUid = activeUid,
            recordsByUid = byUid,
            summary = summary
        )
    }

    fun selectAccount(uid: String) {
        userSelectedUid = uid
        appContext?.let { recomputeSnapshot(it) }
    }

    fun clearSyncFeedback() {
        if (!_syncState.value.running) {
            _syncState.value = WishSyncUiState()
        }
    }

    fun cancelSync() {
        activeSyncJob?.cancel()
        activeSyncJob = null
        _syncState.value = WishSyncUiState(statusMessage = "Загрузка остановлена")
    }

    /**
     * Fetches new pulls from HoYoverse API using a URL obtained from `luxin-wish-exporter`
     * or pasted manually, merging cleanly with any previously imported Paimon.moe history.
     */
    fun syncFromWishUrl(
        context: Context,
        rawUrl: String,
        preferredEndpoint: String? = null,
        fullScan: Boolean = false
    ) {
        if (_syncState.value.running) return
        val app = context.applicationContext
        val validation = WishUrlNormalizer.parse(rawUrl, preferredEndpoint)
        if (validation is WishUrlValidation.Invalid) {
            _syncState.value = WishSyncUiState(errorMessage = validation.message)
            return
        }
        val endpoint = (validation as WishUrlValidation.Valid).endpoint
        val database = requireDb(app)
        val catalog = WishCatalogStore.catalog(app)

        _syncState.value = WishSyncUiState(running = true)
        activeSyncJob = scope.launch {
            try {
                // Determine incremental stop IDs from the currently active real-UID account (if only 1 exists).
                val realAccounts = database.wishDao().getAllAccounts().filter { it.uid != DEFAULT_IMPORTED_UID }
                val latestByBanner = if (!fullScan && realAccounts.size == 1) {
                    val existing = database.wishDao().getRecordsForUid(realAccounts[0].uid)
                    latestRealIdPerBanner(existing)
                } else {
                    emptyMap()
                }

                val fetched = WishApiClient.fetchAllBanners(
                    endpoint = endpoint,
                    catalog = catalog,
                    latestRealIdByBanner = latestByBanner,
                    onProgress = { progress ->
                        _syncState.value = _syncState.value.copy(bannerProgress = progress)
                    }
                )

                val resolvedUid = fetched.uid.ifBlank {
                    realAccounts.firstOrNull()?.uid ?: DEFAULT_IMPORTED_UID
                }
                val now = System.currentTimeMillis()
                val wishDao = database.wishDao()

                // If user previously imported Paimon.moe Excel without UID ("imported"), fold it into this real UID.
                val importedBucket = if (resolvedUid != DEFAULT_IMPORTED_UID) {
                    wishDao.getRecordsForUid(DEFAULT_IMPORTED_UID)
                } else emptyList()
                val existingForUid = wishDao.getRecordsForUid(resolvedUid) + importedBucket

                val mergeResult = WishRecordMerger.merge(
                    existing = existingForUid,
                    incoming = fetched.records,
                    targetUid = resolvedUid
                )

                val account = WishAccountEntity(
                    uid = resolvedUid,
                    serverTimeZoneOffset = fetched.timeZoneOffset,
                    lastSyncedAt = now
                )
                wishDao.upsertAccount(account)
                if (importedBucket.isNotEmpty() && resolvedUid != DEFAULT_IMPORTED_UID) {
                    wishDao.deleteAccountWithRecords(DEFAULT_IMPORTED_UID)
                }
                if (mergeResult.obsoleteIdsToDelete.isNotEmpty()) {
                    wishDao.deleteRecordsByIds(resolvedUid, mergeResult.obsoleteIdsToDelete)
                }
                if (mergeResult.mergedRecords.isNotEmpty()) {
                    wishDao.upsertRecords(mergeResult.mergedRecords)
                }

                userSelectedUid = resolvedUid
                val newFive = fetched.records
                    .filter { it.rarity == 5 }
                    .map { it.nameRu }
                    .distinct()

                val msg = when {
                    mergeResult.addedCount > 0 -> "Загружено новых молитв: ${mergeResult.addedCount}"
                    fetched.records.isEmpty() && existingForUid.isEmpty() ->
                        "Новых молитв не найдено (история в игре хранится за последний год)"
                    else -> "История уже актуальна — новых молитв нет"
                }
                _syncState.value = WishSyncUiState(
                    running = false,
                    bannerProgress = _syncState.value.bannerProgress,
                    statusMessage = msg,
                    newFiveStars = newFive
                )
            } catch (e: CancellationException) {
                _syncState.value = WishSyncUiState(statusMessage = "Загрузка остановлена")
            } catch (e: Throwable) {
                _syncState.value = WishSyncUiState(
                    running = false,
                    errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "Не удалось загрузить историю молитв"
                )
            } finally {
                activeSyncJob = null
            }
        }
    }

    suspend fun importFromBytes(
        context: Context,
        bytes: ByteArray,
        mode: ImportMode
    ): WishImportSummary = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val database = requireDb(app)
        val catalog = WishCatalogStore.catalog(app)
        val existingUid = _snapshot.value.selectedUid.takeIf { it.isNotBlank() } ?: DEFAULT_IMPORTED_UID
        val parsed = WishImportExport.parseImportBytes(bytes, catalog, fallbackUid = existingUid)
        val targetUid = parsed.uid ?: existingUid
        val wishDao = database.wishDao()

        val account = WishAccountEntity(
            uid = targetUid,
            serverTimeZoneOffset = WishStatsCalculator.inferTimeZoneOffsetFromUid(targetUid),
            lastSyncedAt = System.currentTimeMillis()
        )

        val result = when (mode) {
            ImportMode.REPLACE -> {
                val normalized = WishStatsCalculator.sortChronologically(
                    parsed.records.map { it.copy(uid = targetUid) }
                )
                wishDao.replaceUidRecords(account, normalized)
                WishImportSummary(
                    formatLabel = parsed.format.label,
                    addedCount = normalized.size,
                    duplicateCount = 0,
                    totalCount = normalized.size
                )
            }
            ImportMode.MERGE -> {
                val existing = wishDao.getRecordsForUid(targetUid)
                val merged = WishRecordMerger.merge(existing, parsed.records, targetUid)
                wishDao.upsertAccount(account)
                if (merged.obsoleteIdsToDelete.isNotEmpty()) {
                    wishDao.deleteRecordsByIds(targetUid, merged.obsoleteIdsToDelete)
                }
                if (merged.mergedRecords.isNotEmpty()) {
                    wishDao.upsertRecords(merged.mergedRecords)
                }
                WishImportSummary(
                    formatLabel = parsed.format.label,
                    addedCount = merged.addedCount,
                    duplicateCount = merged.duplicateCount,
                    totalCount = merged.mergedRecords.size
                )
            }
        }

        userSelectedUid = targetUid
        result
    }

    suspend fun exportToPaimonXlsx(
        context: Context,
        uid: String,
        output: OutputStream
    ) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val database = requireDb(app)
        val catalog = WishCatalogStore.catalog(app)
        val records = database.wishDao().getRecordsForUid(uid)
        if (records.isEmpty()) error("Нет записей молитв для экспорта")
        PaimonXlsxCodec.writePaimonXlsx(records, uid, catalog, output)
    }

    suspend fun exportToUigfJson(
        context: Context,
        uid: String
    ): String = withContext(Dispatchers.IO) {
        val database = requireDb(context)
        val records = database.wishDao().getRecordsForUid(uid)
        if (records.isEmpty()) error("Нет записей молитв для экспорта")
        val tz = database.wishDao().getAllAccounts().firstOrNull { it.uid == uid }?.serverTimeZoneOffset
            ?: WishStatsCalculator.inferTimeZoneOffsetFromUid(uid)
        WishImportExport.encodeUigfV4Json(uid, tz, records)
    }

    suspend fun deleteAccount(context: Context, uid: String) = withContext(Dispatchers.IO) {
        requireDb(context).wishDao().deleteAccountWithRecords(uid)
        if (userSelectedUid == uid) userSelectedUid = null
    }

    private fun latestRealIdPerBanner(records: List<WishRecordEntity>): Map<String, String> {
        val map = HashMap<String, String>()
        for (rec in records) {
            if (!rec.hasRealId || rec.recordId.isBlank()) continue
            val current = map[rec.bannerGroup]
            if (current == null || WishStatsCalculator.compareRecordIds(rec.recordId, current) > 0) {
                map[rec.bannerGroup] = rec.recordId
            }
        }
        return map
    }
}
