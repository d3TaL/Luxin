package io.github.d3tal.luxin.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class PictureSyncScopeMode {
    ACTIVE_PRESETS,
    REGIONS
}

data class PictureRegionOption(
    val regionId: Long,
    val displayName: String,
    val childAreaIds: Set<Long>,
    val pictureCount: Int
)

data class PictureSyncPlan(
    val matchingMarkers: Int,
    val urls: List<String>,
    val alreadyCachedCount: Int
) {
    val totalUniqueUrls: Int
        get() = urls.size

    val toDownloadCount: Int
        get() = (urls.size - alreadyCachedCount).coerceAtLeast(0)

    /** Approximate storage needed for remaining WebP-compressed 640px screenshots (~24 KB each). */
    val estimatedBytes: Long
        get() = toDownloadCount.toLong() * ESTIMATED_BYTES_PER_WEBP

    companion object {
        const val ESTIMATED_BYTES_PER_WEBP: Long = 24L * 1024L
    }
}

data class PictureSyncState(
    val running: Boolean = false,
    val scopeLabel: String = "",
    val total: Int = 0,
    val processed: Int = 0,
    val downloaded: Int = 0,
    val skippedCached: Int = 0,
    val failed: Int = 0,
    val bytesAdded: Long = 0L,
    val retryPass: Int = 0,
    val recoveredByRetry: Int = 0,
    val statusText: String? = null,
    val errorText: String? = null
) {
    val progressFraction: Float
        get() = if (total <= 0) 0f else (processed.toFloat() / total.toFloat()).coerceIn(0f, 1f)
}

/**
 * Pure-Kotlin region grouping & URL planning for selective offline screenshot sync.
 */
object MarkerPicturePlanner {

    /**
     * Resolves a Kongying [areaId] to its top-level parent region ID (e.g. Dragonspine -> Mondstadt).
     * Falls back to [areaId] itself if no parent exists in [areaById].
     */
    fun resolveTopRegionId(areaId: Long, areaById: Map<Long, KongyingArea>): Long {
        var cur = areaById[areaId] ?: return areaId
        val visited = HashSet<Long>(4)
        while (cur.parentId > 0L && cur.parentId != cur.id && visited.add(cur.id)) {
            cur = areaById[cur.parentId] ?: break
        }
        return cur.id
    }

    /**
     * Builds the list of selectable top-level regions (sorted by display name) along with the
     * number of distinct picture URLs available in each region under the current filters.
     */
    fun buildRegionOptions(
        areas: List<KongyingArea>,
        markers: List<LocalMarkerRecord>,
        manualOverrides: Map<Pair<String, Long>, String>,
        ruCatalog: RuLocalizationCatalog,
        collectedIds: Set<Long> = emptySet(),
        hiddenIds: Set<Long> = emptySet(),
        skipCollected: Boolean = true,
        allowedItemIds: Set<Long>? = null
    ): List<PictureRegionOption> {
        val areaById = areas.associateBy { it.id }
        val regionToAreas = HashMap<Long, MutableSet<Long>>()
        for (area in areas) {
            val topId = resolveTopRegionId(area.id, areaById)
            regionToAreas.getOrPut(topId) { HashSet() }.add(area.id)
        }

        val regionUrls = HashMap<Long, MutableSet<String>>()
        for (marker in markers) {
            val url = marker.picture.trim()
            if (!MarkerPictureLoader.isValidUrl(url)) continue
            if (marker.id in hiddenIds) continue
            if (skipCollected && marker.id in collectedIds) continue
            if (allowedItemIds != null && !marker.hasAnyItemId(allowedItemIds)) continue

            val topId = resolveTopRegionId(marker.areaId, areaById)
            regionToAreas.getOrPut(topId) { HashSet() }.add(marker.areaId)
            regionUrls.getOrPut(topId) { HashSet() }.add(url)
        }

        val options = ArrayList<PictureRegionOption>(regionUrls.size)
        for ((regionId, urls) in regionUrls) {
            if (urls.isEmpty()) continue
            val area = areaById[regionId]
            val name = if (area != null) {
                LocalizedNameResolver.resolveAreaName(area, manualOverrides, ruCatalog)
            } else {
                "Область #$regionId"
            }
            options.add(
                PictureRegionOption(
                    regionId = regionId,
                    displayName = name,
                    childAreaIds = regionToAreas[regionId].orEmpty(),
                    pictureCount = urls.size
                )
            )
        }
        return options.sortedByDescending { it.pictureCount }
    }

    /**
     * Collects deduplicated screenshot URLs matching the chosen [mode] and filters.
     */
    fun planDownload(
        markers: List<LocalMarkerRecord>,
        mode: PictureSyncScopeMode,
        selectedAreaIds: Set<Long>,
        allowedItemIds: Set<Long>?,
        collectedIds: Set<Long>,
        hiddenIds: Set<Long>,
        skipCollected: Boolean,
        isCached: (String) -> Boolean
    ): PictureSyncPlan {
        if (mode == PictureSyncScopeMode.ACTIVE_PRESETS && allowedItemIds.isNullOrEmpty()) {
            return PictureSyncPlan(matchingMarkers = 0, urls = emptyList(), alreadyCachedCount = 0)
        }
        if (mode == PictureSyncScopeMode.REGIONS && selectedAreaIds.isEmpty()) {
            return PictureSyncPlan(matchingMarkers = 0, urls = emptyList(), alreadyCachedCount = 0)
        }

        val uniqueUrls = LinkedHashSet<String>()
        var matchingMarkers = 0

        for (marker in markers) {
            val url = marker.picture.trim()
            if (!MarkerPictureLoader.isValidUrl(url)) continue
            if (marker.id in hiddenIds) continue
            if (skipCollected && marker.id in collectedIds) continue

            if (mode == PictureSyncScopeMode.REGIONS && marker.areaId !in selectedAreaIds) continue
            if (allowedItemIds != null && !marker.hasAnyItemId(allowedItemIds)) continue

            matchingMarkers++
            uniqueUrls.add(url)
        }

        val urlList = uniqueUrls.toList()
        var cachedCount = 0
        for (url in urlList) {
            if (isCached(url)) cachedCount++
        }

        return PictureSyncPlan(
            matchingMarkers = matchingMarkers,
            urls = urlList,
            alreadyCachedCount = cachedCount
        )
    }
}

/**
 * Polite, resumable, on-device downloader for Kongying marker hint screenshots.
 *
 * Uses bounded concurrency (4 workers), small inter-request pacing, and automatic stop-on-rate-limit
 * so Kongying's CDN is never flooded. Already-cached WebP files are skipped automatically so
 * cancelling and resuming picks up right where it left off.
 */
object MarkerPictureSyncManager {

    private const val MAX_CONCURRENCY = 6
    private const val REQUEST_PACING_MS = 20L
    private const val RATE_LIMIT_BACKOFF_MS = 2_500L
    private const val MAX_CONSECUTIVE_RATE_LIMITS = 8
    const val MAX_RETRY_PASSES = 3
    private val RETRY_PASS_DELAYS_MS = longArrayOf(2_000L, 5_000L, 10_000L)
    private val PASS_CONCURRENCY = intArrayOf(6, 4, 2, 2)

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val _state = MutableStateFlow(PictureSyncState())
    val state: StateFlow<PictureSyncState> = _state.asStateFlow()

    private val _cacheStats = MutableStateFlow(PictureCacheStats())
    val cacheStats: StateFlow<PictureCacheStats> = _cacheStats.asStateFlow()

    @Volatile
    private var activeJob: Job? = null

    fun refreshCacheStats(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            _cacheStats.value = MarkerPictureLoader.computeCacheStats(appCtx)
        }
    }

    fun startSync(context: Context, scopeLabel: String, urls: List<String>) {
        if (activeJob?.isActive == true) return
        if (urls.isEmpty()) {
            _state.value = PictureSyncState(
                running = false,
                scopeLabel = scopeLabel,
                statusText = "Нет скриншотов для загрузки"
            )
            return
        }

        val appCtx = context.applicationContext
        val total = urls.size
        _state.value = PictureSyncState(
            running = true,
            scopeLabel = scopeLabel,
            total = total,
            statusText = "Подготовка загрузки ($scopeLabel)..."
        )
        MarkerPictureSyncService.start(appCtx)

        activeJob = scope.launch {
            try {
                runSyncWithAutoRetry(
                    scopeLabel = scopeLabel,
                    urls = urls,
                    downloader = { url -> MarkerPictureLoader.downloadAndCache(appCtx, url) },
                    onState = { next -> _state.value = next }
                )
            } finally {
                _cacheStats.value = MarkerPictureLoader.computeCacheStats(appCtx)
            }
        }
    }

    /**
     * Runs the initial download pass followed by up to [MAX_RETRY_PASSES] automatic retry passes
     * for transient failures (network/timeout/5xx/individual 429-503) with exponential backoff
     * and reduced concurrency. Extracted with injectable [downloader] and [delayFn] for unit tests.
     */
    internal suspend fun runSyncWithAutoRetry(
        scopeLabel: String,
        urls: List<String>,
        downloader: suspend (String) -> PictureDownloadResult,
        onState: (PictureSyncState) -> Unit,
        delayFn: suspend (Long) -> Unit = { delay(it) },
        pacingMs: Long = REQUEST_PACING_MS,
        rateLimitBackoffMs: Long = RATE_LIMIT_BACKOFF_MS,
        retryDelaysMs: LongArray = RETRY_PASS_DELAYS_MS,
        maxRetryPasses: Int = MAX_RETRY_PASSES,
        maxConsecutiveRateLimits: Int = MAX_CONSECUTIVE_RATE_LIMITS
    ) {
        val total = urls.size
        val processed = AtomicInteger(0)
        val downloaded = AtomicInteger(0)
        val skipped = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val recovered = AtomicInteger(0)
        val bytesAdded = AtomicLong(0L)
        val stoppedByRateLimit = AtomicBoolean(false)

        try {
            var currentBatch = urls
            for (attempt in 0..maxRetryPasses) {
                if (currentBatch.isEmpty() || stoppedByRateLimit.get()) break

                if (attempt > 0) {
                    val waitMs = if (retryDelaysMs.isNotEmpty()) {
                        retryDelaysMs[(attempt - 1).coerceAtMost(retryDelaysMs.lastIndex)]
                    } else 0L
                    val waitSec = ((waitMs + 999L) / 1000L).coerceAtLeast(1L)
                    onState(
                        PictureSyncState(
                            running = true,
                            scopeLabel = scopeLabel,
                            total = total,
                            processed = processed.get(),
                            downloaded = downloaded.get(),
                            skippedCached = skipped.get(),
                            failed = failed.get(),
                            bytesAdded = bytesAdded.get(),
                            retryPass = attempt,
                            recoveredByRetry = recovered.get(),
                            statusText = if (waitMs > 0L) {
                                "Автоповтор $attempt/$maxRetryPasses: ${currentBatch.size} шт. (пауза $waitSec с)…"
                            } else {
                                "Автоповтор $attempt/$maxRetryPasses: ${currentBatch.size} шт.…"
                            }
                        )
                    )
                    if (waitMs > 0L) delayFn(waitMs)
                }

                val consecutiveRateLimits = AtomicInteger(0)
                val nextRetry = ConcurrentLinkedQueue<String>()
                val passTotal = currentBatch.size
                val passProcessed = AtomicInteger(0)
                val concurrency = PASS_CONCURRENCY[attempt.coerceAtMost(PASS_CONCURRENCY.lastIndex)]
                val semaphore = Semaphore(concurrency)

                coroutineScope {
                    for (url in currentBatch) {
                        if (!isActive || stoppedByRateLimit.get()) break
                        semaphore.acquire()
                        if (!isActive || stoppedByRateLimit.get()) {
                            semaphore.release()
                            break
                        }
                        launch {
                            try {
                                val res = downloader(url)
                                when (res.outcome) {
                                    PictureDownloadOutcome.ALREADY_CACHED -> {
                                        skipped.incrementAndGet()
                                        if (attempt > 0) {
                                            failed.decrementAndGet()
                                            recovered.incrementAndGet()
                                        }
                                        consecutiveRateLimits.set(0)
                                    }
                                    PictureDownloadOutcome.DOWNLOADED -> {
                                        downloaded.incrementAndGet()
                                        bytesAdded.addAndGet(res.bytesWritten)
                                        if (attempt > 0) {
                                            failed.decrementAndGet()
                                            recovered.incrementAndGet()
                                        }
                                        consecutiveRateLimits.set(0)
                                        if (pacingMs > 0L) delayFn(pacingMs)
                                    }
                                    PictureDownloadOutcome.RATE_LIMITED -> {
                                        if (attempt == 0) failed.incrementAndGet()
                                        nextRetry.add(url)
                                        if (consecutiveRateLimits.incrementAndGet() >= maxConsecutiveRateLimits) {
                                            stoppedByRateLimit.set(true)
                                        } else if (rateLimitBackoffMs > 0L) {
                                            delayFn(rateLimitBackoffMs)
                                        }
                                    }
                                    PictureDownloadOutcome.FAILED -> {
                                        if (attempt == 0) failed.incrementAndGet()
                                        if (res.retryable) nextRetry.add(url)
                                        if (pacingMs > 0L) delayFn(pacingMs)
                                    }
                                }
                                if (attempt == 0) {
                                    val done = processed.incrementAndGet()
                                    if (done == total || done % 4 == 0) {
                                        onState(
                                            PictureSyncState(
                                                running = true,
                                                scopeLabel = scopeLabel,
                                                total = total,
                                                processed = done,
                                                downloaded = downloaded.get(),
                                                skippedCached = skipped.get(),
                                                failed = failed.get().coerceAtLeast(0),
                                                bytesAdded = bytesAdded.get(),
                                                retryPass = 0,
                                                recoveredByRetry = recovered.get(),
                                                statusText = "Загрузка ($scopeLabel): $done / $total"
                                            )
                                        )
                                    }
                                } else {
                                    val pDone = passProcessed.incrementAndGet()
                                    if (pDone == passTotal || pDone % 2 == 0) {
                                        onState(
                                            PictureSyncState(
                                                running = true,
                                                scopeLabel = scopeLabel,
                                                total = total,
                                                processed = processed.get(),
                                                downloaded = downloaded.get(),
                                                skippedCached = skipped.get(),
                                                failed = failed.get().coerceAtLeast(0),
                                                bytesAdded = bytesAdded.get(),
                                                retryPass = attempt,
                                                recoveredByRetry = recovered.get(),
                                                statusText = "Автоповтор $attempt/$maxRetryPasses: $pDone / $passTotal"
                                            )
                                        )
                                    }
                                }
                            } finally {
                                semaphore.release()
                            }
                        }
                    }
                }

                currentBatch = nextRetry.toList()
            }

            val finalDone = processed.get()
            val finalDownloaded = downloaded.get()
            val finalSkipped = skipped.get()
            val finalFailed = failed.get().coerceAtLeast(0)
            val finalRecovered = recovered.get()
            val finalBytes = bytesAdded.get()

            onState(
                PictureSyncState(
                    running = false,
                    scopeLabel = scopeLabel,
                    total = total,
                    processed = finalDone,
                    downloaded = finalDownloaded,
                    skippedCached = finalSkipped,
                    failed = finalFailed,
                    bytesAdded = finalBytes,
                    retryPass = 0,
                    recoveredByRetry = finalRecovered,
                    statusText = if (stoppedByRateLimit.get()) {
                        "Пауза (лимит сервера): скачано $finalDownloaded, уже было $finalSkipped"
                    } else {
                        buildString {
                            append("Готово ($scopeLabel): скачано $finalDownloaded (${formatBytes(finalBytes)}), ")
                            append("уже было $finalSkipped")
                            if (finalRecovered > 0) append(" (докачано повтором: $finalRecovered)")
                            if (finalFailed > 0) append(", ошибок $finalFailed")
                        }
                    },
                    errorText = if (stoppedByRateLimit.get()) {
                        "Сервер временно ограничил частоту запросов (HTTP 429/503). Уже скачанные подсказки сохранены — повторите позже."
                    } else null
                )
            )
        } catch (e: CancellationException) {
            val finalDownloaded = downloaded.get()
            val finalSkipped = skipped.get()
            onState(
                PictureSyncState(
                    running = false,
                    scopeLabel = scopeLabel,
                    total = total,
                    processed = processed.get(),
                    downloaded = finalDownloaded,
                    skippedCached = finalSkipped,
                    failed = failed.get().coerceAtLeast(0),
                    bytesAdded = bytesAdded.get(),
                    recoveredByRetry = recovered.get(),
                    statusText = "Остановлено: сохранено $finalDownloaded новых (уже было $finalSkipped)"
                )
            )
            throw e
        }
    }

    fun cancelSync() {
        activeJob?.cancel()
    }

    fun clearCache(context: Context) {
        if (activeJob?.isActive == true) return
        val appCtx = context.applicationContext
        scope.launch {
            MarkerPictureLoader.clearOfflineCache(appCtx)
            _cacheStats.value = PictureCacheStats()
            _state.value = PictureSyncState(statusText = "Кэш подсказок очищен")
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 Б"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.0f КБ", kb)
        val mb = kb / 1024.0
        return String.format(Locale.US, "%.1f МБ", mb)
    }
}
