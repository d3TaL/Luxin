package io.github.d3tal.luxin.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream

data class SyncSummary(
    val status: String,
    val areaCount: Int = 0,
    val itemCount: Int = 0,
    val markerChunksTotal: Int = 0,
    val markerCountSample: Int = 0,
    val undergroundMarkerCount: Int = 0,
    val error: String? = null
)

object KongyingSyncManager {

    private const val BASE_URL = "https://cloud.yuanshen.site"
    private const val BASIC_CLIENT_HEADER = "Basic Y2xpZW50OnNlY3JldA=="
    private const val MAX_CONCURRENT_CHUNK_DOWNLOADS = 4

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val _syncState = MutableStateFlow(
        SyncSummary(status = "Не синхронизировано")
    )
    val syncState: StateFlow<SyncSummary> = _syncState.asStateFlow()

    private val tokenLock = Any()
    @Volatile
    private var cachedWebappAreaSpaces: Map<String, String>? = null

    // Fallback mapping of special area codes to their distinct tile spaces.
    private val areaSpaceOverrides = mapOf(
        "A:MD:SHENDIAN" to "kzsd2",
        "A:LY:CENGYAN_UG" to "cyjy",
        "A:DQ:YUANXIAGONG" to "yxg",
        "A:DQ:SANJIE" to "yxg",
        "A:FD:ANCIENT_SEA" to "jrzh",
        "A:NT:NATA4" to "ygss",
        "A:NDKL:SY" to "moon2",
        "A:VELURIYAM:3_8" to "lxsj",
        "A:SIMULANKA:4_8" to "xmlk",
        "A:APPLE:1_6" to "qd1",
        "A:APPLE:2_8" to "qd28"
    )

    // Bundled areaId fallback so offline cache restores without areas.json still resolve non-Teyvat spaces.
    private val areaIdSpaceFallback = mapOf(
        55L to "kzsd2",
        4L to "cyjy",
        15L to "yxg",
        16L to "yxg",
        32L to "jrzh",
        48L to "ygss",
        56L to "moon2",
        26L to "lxsj",
        43L to "xmlk",
        8L to "qd1",
        10L to "qd28"
    )

    internal fun ensureAreaSpacesLoaded(context: Context): Map<String, String> {
        cachedWebappAreaSpaces?.let { return it }
        val loaded = runCatching {
            context.applicationContext.assets.open("kongying_webapp.json")
                .bufferedReader(Charsets.UTF_8)
                .use { KongyingCacheStorage.parseWebappAreaSpaces(it.readText()) }
        }.getOrDefault(emptyMap())
        val merged = areaSpaceOverrides + loaded
        cachedWebappAreaSpaces = merged
        return merged
    }

    internal fun reportRestoredFromCache(
        areaCount: Int,
        itemCount: Int,
        markerChunksTotal: Int,
        markerCount: Int,
        undergroundMarkerCount: Int
    ) {
        _syncState.value = SyncSummary(
            status = "Загружено из кэша",
            areaCount = areaCount,
            itemCount = itemCount,
            markerChunksTotal = markerChunksTotal,
            markerCountSample = markerCount,
            undergroundMarkerCount = undergroundMarkerCount,
            error = null
        )
    }

    @OptIn(ExperimentalSerializationApi::class)
    suspend fun syncMetadataAndSampleChunk(context: Context): SyncSummary = withContext(Dispatchers.IO) {
        try {
            val appCtx = context.applicationContext
            val cacheDir = File(appCtx.filesDir, "kongying_cache").apply { mkdirs() }
            val areaSpaces = ensureAreaSpacesLoaded(appCtx)

            _syncState.value = _syncState.value.copy(status = "Подключение к серверу…", error = null)
            val tokenHolder = TokenHolder(fetchGuestToken())

            _syncState.value = _syncState.value.copy(status = "Загрузка областей…")
            val areas = executeWithTokenRefresh(tokenHolder) { token -> fetchAreas(token) }
            KongyingCatalogStore.saveAreasCache(appCtx, areas)
            val areaById = areas.associateBy { it.id }

            _syncState.value = _syncState.value.copy(status = "Загрузка списка предметов…")
            val itemMd5s = executeWithTokenRefresh(tokenHolder) { token ->
                fetchMd5List(token, "/api/item_doc/list_page_bin_md5")
            }
            val allItems = mutableListOf<KongyingItem>()
            for ((idx, entry) in itemMd5s.withIndex()) {
                _syncState.value = _syncState.value.copy(
                    status = "Загрузка предметов (${idx + 1}/${itemMd5s.size})…"
                )
                val chunkBytes = fetchAndCacheGzipChunk(
                    cacheDir = cacheDir,
                    tokenHolder = tokenHolder,
                    cacheFileName = KongyingCacheStorage.itemChunkFileName(entry.md5),
                    expectedMd5 = entry.md5,
                    path = "/api/item_doc/list_page_bin/${entry.md5}"
                )
                val decodedItems = GZIPInputStream(ByteArrayInputStream(chunkBytes)).use { gz ->
                    json.decodeFromStream(ListSerializer(KongyingItem.serializer()), gz)
                }
                allItems += decodedItems
            }
            val dedupItems = allItems.associateBy { it.id }.values.toList()
            val itemById = dedupItems.associateBy { it.id }
            KongyingCatalogStore.update(areas, dedupItems)
            OverlayDataRepository.seedStarterPresetsIfEmpty(appCtx, dedupItems)

            _syncState.value = _syncState.value.copy(status = "Загрузка списка меток…")
            val markerMd5s = executeWithTokenRefresh(tokenHolder) { token ->
                fetchMd5List(token, "/api/marker_doc/list_page_bin_md5")
            }

            // Download missing marker chunks in parallel (bounded concurrency), preserving order.
            val semaphore = Semaphore(MAX_CONCURRENT_CHUNK_DOWNLOADS)
            val completed = AtomicInteger(0)
            val totalChunks = markerMd5s.size
            val chunkRecordLists = coroutineScope {
                markerMd5s.map { entry ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            val chunkBytes = fetchAndCacheGzipChunk(
                                cacheDir = cacheDir,
                                tokenHolder = tokenHolder,
                                cacheFileName = KongyingCacheStorage.markerChunkFileName(entry.md5),
                                expectedMd5 = entry.md5,
                                path = "/api/marker_doc/list_page_bin/${entry.md5}"
                            )
                            val rawMarkers = GZIPInputStream(ByteArrayInputStream(chunkBytes)).use { gz ->
                                json.decodeFromStream(ListSerializer(KongyingMarkerDto.serializer()), gz)
                            }
                            val localList = ArrayList<LocalMarkerRecord>(rawMarkers.size)
                            for (dto in rawMarkers) {
                                toLocalMarkerRecord(dto, itemById, areaById, areaSpaces)?.let { localList.add(it) }
                            }
                            val done = completed.incrementAndGet()
                            _syncState.value = _syncState.value.copy(
                                status = "Загрузка меток ($done/$totalChunks)…"
                            )
                            localList
                        }
                    }
                }.awaitAll()
            }

            val totalParsedSize = chunkRecordLists.sumOf { it.size }
            val parsedRecords = ArrayList<LocalMarkerRecord>(totalParsedSize)
            for (list in chunkRecordLists) {
                parsedRecords.addAll(list)
            }

            // Persist manifest atomically BEFORE pruning stale chunks so cold starts are always consistent.
            val activeItemMd5s = itemMd5s.map { it.md5 }
            val activeMarkerMd5s = markerMd5s.map { it.md5 }
            KongyingCacheStorage.saveManifestAtomically(
                cacheDir = cacheDir,
                manifest = KongyingCacheManifest(
                    syncedAtMs = System.currentTimeMillis(),
                    itemMd5s = activeItemMd5s,
                    markerMd5s = activeMarkerMd5s,
                    areaCount = areas.size,
                    itemCount = dedupItems.size,
                    markerCount = parsedRecords.size
                )
            )
            KongyingCacheStorage.pruneObsoleteChunks(
                cacheDir = cacheDir,
                activeItemMd5s = activeItemMd5s.toHashSet(),
                activeMarkerMd5s = activeMarkerMd5s.toHashSet()
            )

            // Store all markers in memory with per-space spatial grid.
            KongyingMarkerStore.replaceAll(parsedRecords)

            val undergroundCount = parsedRecords.count { it.isUnderground || it.levels.isNotEmpty() }
            val result = SyncSummary(
                status = "База обновлена",
                areaCount = areas.size,
                itemCount = dedupItems.size,
                markerChunksTotal = markerMd5s.size,
                markerCountSample = parsedRecords.size,
                undergroundMarkerCount = undergroundCount
            )
            _syncState.value = result
            result
        } catch (e: Throwable) {
            e.printStackTrace()
            val failed = _syncState.value.copy(
                status = "Ошибка синхронизации",
                error = e.message?.takeIf { it.isNotBlank() } ?: "Не удалось загрузить данные"
            )
            _syncState.value = failed
            failed
        }
    }

    internal fun toLocalMarkerRecord(
        dto: KongyingMarkerDto,
        itemById: Map<Long, KongyingItem>,
        areaById: Map<Long, KongyingArea>,
        areaSpaces: Map<String, String> = cachedWebappAreaSpaces ?: areaSpaceOverrides
    ): LocalMarkerRecord? {
        val firstLink = dto.itemList.firstOrNull() ?: return null
        val item = itemById[firstLink.itemId]
        val areaId = item?.areaId ?: 0L
        val areaCode = areaById[areaId]?.code ?: ""
        val space = areaSpaces[areaCode] ?: areaSpaceOverrides[areaCode] ?: areaIdSpaceFallback[areaId] ?: "twt702"
        val coords = dto.position.split(",")
        if (coords.size != 2) return null
        val x = coords[0].trim().toDoubleOrNull() ?: return null
        val y = coords[1].trim().toDoubleOrNull() ?: return null
        val ug = dto.extra?.underground
        val primaryIconId = item?.iconId?.takeIf { it > 0L } ?: firstLink.iconId
        val extraItemIds: List<Long>
        val extraIconIds: List<Long>
        if (dto.itemList.size > 1) {
            val eItems = ArrayList<Long>(dto.itemList.size - 1)
            val eIcons = ArrayList<Long>(dto.itemList.size - 1)
            for (i in 1 until dto.itemList.size) {
                val link = dto.itemList[i]
                if (link.itemId > 0L && link.itemId != firstLink.itemId && link.itemId !in eItems) {
                    eItems.add(link.itemId)
                }
                val linkIconId = itemById[link.itemId]?.iconId?.takeIf { it > 0L } ?: link.iconId
                if (linkIconId > 0L && linkIconId != primaryIconId && linkIconId !in eIcons) {
                    eIcons.add(linkIconId)
                }
            }
            extraItemIds = eItems
            extraIconIds = eIcons
        } else {
            extraItemIds = emptyList()
            extraIconIds = emptyList()
        }
        return LocalMarkerRecord(
            id = dto.id,
            title = dto.markerTitle,
            x = x,
            y = y,
            itemId = firstLink.itemId,
            iconId = primaryIconId,
            areaId = areaId,
            space = space,
            isUnderground = ug?.isUnderground == true,
            levels = ug?.regionLevels.orEmpty(),
            picture = dto.picture.trim(),
            extraItemIds = extraItemIds,
            extraIconIds = extraIconIds,
            version = dto.version,
            refreshTime = dto.refreshTime,
            isGlobalUnderground = ug?.isGlobal == true
        )
    }

    private class TokenHolder(@Volatile var value: String)

    private class UnauthorizedHttpException(message: String) : IllegalStateException(message)

    private fun <T> executeWithTokenRefresh(holder: TokenHolder, block: (String) -> T): T {
        val current = holder.value
        return try {
            block(current)
        } catch (_: UnauthorizedHttpException) {
            val refreshed = synchronized(tokenLock) {
                if (holder.value == current) {
                    holder.value = fetchGuestToken()
                }
                holder.value
            }
            block(refreshed)
        }
    }

    private fun fetchGuestToken(): String {
        val req = Request.Builder()
            .url("$BASE_URL/oauth/token?grant_type=client_credentials&refresh_token=all")
            .header("Authorization", BASIC_CLIENT_HEADER)
            .post("".toRequestBody(null))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("OAuth HTTP ${resp.code}")
            }
            val body = resp.body?.string() ?: throw IllegalStateException("Empty OAuth body")
            return json.decodeFromString(OAuthTokenResponse.serializer(), body).accessToken
        }
    }

    private fun fetchAreas(token: String): List<KongyingArea> {
        val reqBody = "{\"parentId\":-1,\"isTraverse\":true}".toRequestBody("application/json".toMediaType())
        val req = Request.Builder()
            .url("$BASE_URL/api/area/get/list")
            .header("Authorization", "Bearer $token")
            .post(reqBody)
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401) throw UnauthorizedHttpException("Areas HTTP 401")
            if (!resp.isSuccessful) {
                throw IllegalStateException("Areas HTTP ${resp.code}")
            }
            val body = resp.body?.string() ?: throw IllegalStateException("Empty areas body")
            val env = json.decodeFromString(
                ApiEnvelope.serializer(ListSerializer(KongyingArea.serializer())),
                body
            )
            return env.data.orEmpty()
        }
    }

    private fun fetchMd5List(token: String, path: String): List<Md5Entry> {
        val req = Request.Builder()
            .url("$BASE_URL$path")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401) throw UnauthorizedHttpException("MD5 HTTP 401 for $path")
            if (!resp.isSuccessful) {
                throw IllegalStateException("MD5 HTTP ${resp.code} for $path")
            }
            val body = resp.body?.string() ?: throw IllegalStateException("Empty MD5 body")
            val env = json.decodeFromString(
                ApiEnvelope.serializer(ListSerializer(Md5Entry.serializer())),
                body
            )
            return env.data.orEmpty()
        }
    }

    private fun fetchAndCacheGzipChunk(
        cacheDir: File,
        tokenHolder: TokenHolder,
        cacheFileName: String,
        expectedMd5: String,
        path: String
    ): ByteArray {
        KongyingCacheStorage.readVerifiedChunk(cacheDir, cacheFileName, expectedMd5)?.let { return it }

        val retryDelaysMs = longArrayOf(500L, 1_500L, 3_000L)
        var lastError: Exception? = null
        for (attempt in 0..retryDelaysMs.size) {
            try {
                val bytes = executeWithTokenRefresh(tokenHolder) { token ->
                    val req = Request.Builder()
                        .url("$BASE_URL$path")
                        .header("Authorization", "Bearer $token")
                        .get()
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        val code = resp.code
                        if (code == 401) throw UnauthorizedHttpException("Chunk HTTP 401 for $path")
                        if (!resp.isSuccessful) {
                            throw RetryableChunkException(code, "Chunk HTTP $code for $path")
                        }
                        val bodyBytes = resp.body?.bytes()
                            ?: throw IllegalStateException("Empty chunk body for $path")
                        if (!KongyingCacheStorage.isValidChunkBytes(bodyBytes, expectedMd5)) {
                            throw java.io.IOException("MD5/GZIP mismatch for $path")
                        }
                        bodyBytes
                    }
                }
                KongyingCacheStorage.writeBytesAtomically(cacheDir, cacheFileName, bytes)
                return bytes
            } catch (e: RetryableChunkException) {
                lastError = e
                if (!MarkerPictureLoader.isRetryableHttpCode(e.httpCode) || attempt >= retryDelaysMs.size) {
                    throw IllegalStateException(e.message)
                }
            } catch (e: java.io.IOException) {
                lastError = e
                if (attempt >= retryDelaysMs.size) throw e
            }
            if (attempt < retryDelaysMs.size) {
                Thread.sleep(retryDelaysMs[attempt])
            }
        }
        throw lastError ?: IllegalStateException("Failed to fetch chunk $path")
    }

    private class RetryableChunkException(val httpCode: Int, message: String) : Exception(message)
}
