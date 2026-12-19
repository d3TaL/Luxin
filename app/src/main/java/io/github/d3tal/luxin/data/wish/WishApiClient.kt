package io.github.d3tal.luxin.data.wish

import io.github.d3tal.luxin.data.db.WishRecordEntity
import io.github.d3tal.luxin.data.db.WishRecordSources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

@Serializable
private data class GachaApiEnvelope(
    val retcode: Int = 0,
    val message: String = "",
    val data: GachaApiPage? = null
)

@Serializable
private data class GachaApiPage(
    val page: String = "1",
    val size: String = "20",
    val list: List<GachaApiItem> = emptyList(),
    @SerialName("region") val region: String = "",
    @SerialName("region_time_zone") val regionTimeZone: Int? = null
)

@Serializable
private data class GachaApiItem(
    val uid: String = "",
    @SerialName("gacha_type") val gachaType: String = "",
    @SerialName("item_id") val itemId: String = "",
    val count: String = "1",
    val time: String = "",
    val name: String = "",
    val lang: String = "",
    @SerialName("item_type") val itemType: String = "",
    @SerialName("rank_type") val rankType: String = "3",
    val id: String = ""
)

enum class BannerSyncStatus {
    PENDING,
    SYNCING,
    DONE
}

data class BannerSyncProgress(
    val banner: WishBannerGroup,
    val status: BannerSyncStatus = BannerSyncStatus.PENDING,
    val fetchedCount: Int = 0
)

data class WishFetchResult(
    val uid: String,
    val timeZoneOffset: Int,
    val records: List<WishRecordEntity>
)

class WishApiException(message: String) : Exception(message)

/**
 * Fetches Genshin Impact Wish History from HoYoverse's `getGachaLog` endpoint with
 * rate-limit backoff and incremental stopping when already-saved pull IDs are reached.
 */
object WishApiClient {

    private const val PAGE_SIZE = 20
    private const val PAGE_DELAY_MS = 420L
    private const val RATE_LIMIT_RETRIES = 4

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /**
     * Downloads pulls across all banner types (`301` [incl. `400`], `302`, `200`, `500`, `100`).
     *
     * @param latestRealIdByBanner optional map of `bannerGroup.code -> newest real HoYoverse recordId`
     *   for incremental stop; pass emptyMap() for a full history scan.
     */
    suspend fun fetchAllBanners(
        endpoint: NormalizedWishEndpoint,
        catalog: WishCatalog,
        latestRealIdByBanner: Map<String, String> = emptyMap(),
        onProgress: (List<BannerSyncProgress>) -> Unit = {}
    ): WishFetchResult = withContext(Dispatchers.IO) {
        val banners = listOf(
            WishBannerGroup.CHARACTER_EVENT,
            WishBannerGroup.WEAPON_EVENT,
            WishBannerGroup.STANDARD,
            WishBannerGroup.CHRONICLED,
            WishBannerGroup.BEGINNERS
        )
        val progressList = banners.map { BannerSyncProgress(it) }.toMutableList()
        onProgress(progressList.toList())

        var detectedUid = ""
        var detectedTz: Int? = null
        val allRecords = ArrayList<WishRecordEntity>()

        for ((bIdx, banner) in banners.withIndex()) {
            progressList[bIdx] = progressList[bIdx].copy(status = BannerSyncStatus.SYNCING)
            onProgress(progressList.toList())

            val stopAtId = latestRealIdByBanner[banner.code]
            val bannerRawItems = ArrayList<GachaApiItem>()
            var endId = "0"
            var page = 1

            while (true) {
                val pageUrl = endpoint.buildPageUrl(
                    gachaType = banner.code,
                    page = page,
                    size = PAGE_SIZE,
                    endId = endId,
                    lang = "ru-ru"
                )
                val data = fetchPageWithRetry(pageUrl)
                if (detectedTz == null && data.regionTimeZone != null) {
                    detectedTz = data.regionTimeZone
                }
                val list = data.list
                if (list.isEmpty()) break

                var hitStop = false
                for (item in list) {
                    if (detectedUid.isEmpty() && item.uid.isNotBlank()) {
                        detectedUid = item.uid.trim()
                    }
                    if (stopAtId != null && item.id.isNotBlank() &&
                        WishStatsCalculator.compareRecordIds(item.id, stopAtId) <= 0
                    ) {
                        hitStop = true
                        break
                    }
                    bannerRawItems.add(item)
                }

                progressList[bIdx] = progressList[bIdx].copy(fetchedCount = bannerRawItems.size)
                onProgress(progressList.toList())

                if (hitStop || list.size < PAGE_SIZE) break
                val nextEndId = list.last().id
                if (nextEndId.isBlank() || nextEndId == endId) break
                endId = nextEndId
                page++
                delay(PAGE_DELAY_MS)
            }

            if (bannerRawItems.isNotEmpty()) {
                val effectiveUid = detectedUid.ifBlank { bannerRawItems.first().uid.trim() }
                allRecords.addAll(convertBannerItems(effectiveUid, banner, bannerRawItems, catalog))
            }

            progressList[bIdx] = progressList[bIdx].copy(status = BannerSyncStatus.DONE)
            onProgress(progressList.toList())

            if (bIdx < banners.lastIndex) {
                delay(PAGE_DELAY_MS)
            }
        }

        val finalUid = detectedUid
        val tzOffset = detectedTz ?: WishStatsCalculator.inferTimeZoneOffsetFromUid(finalUid)
        WishFetchResult(
            uid = finalUid,
            timeZoneOffset = tzOffset,
            records = allRecords
        )
    }

    private suspend fun fetchPageWithRetry(url: String): GachaApiPage {
        var attempt = 0
        while (true) {
            val req = Request.Builder().url(url).get().build()
            val body = try {
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw WishApiException("Сервер вернул ошибку (${resp.code}). Попробуйте позже.")
                    }
                    resp.body?.string() ?: throw WishApiException("Пустой ответ от сервера.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: WishApiException) {
                throw e
            } catch (e: Exception) {
                if (attempt < 2) {
                    attempt++
                    delay(1_000L * attempt)
                    continue
                }
                throw WishApiException("Нет связи с сервером истории молитв. Проверьте интернет.")
            }

            val env = runCatching {
                json.decodeFromString(GachaApiEnvelope.serializer(), body)
            }.getOrElse {
                throw WishApiException("Не удалось разобрать ответ сервера.")
            }

            when (env.retcode) {
                0 -> return env.data ?: GachaApiPage()
                -110 -> {
                    if (attempt < RATE_LIMIT_RETRIES) {
                        attempt++
                        delay(1_200L * attempt)
                        continue
                    }
                    throw WishApiException("Слишком много запросов к серверу — попробуйте через минуту.")
                }
                -101 -> throw WishApiException("Срок действия ссылки истёк. Откройте «Молитвы → История» в игре и обновите ссылку.")
                -100 -> throw WishApiException("Некорректная ссылка истории молитв. Получите новую ссылку из игры.")
                else -> throw WishApiException(
                    env.message.takeIf { it.isNotBlank() }
                        ?: "Не удалось загрузить историю (код ${env.retcode})."
                )
            }
        }
    }

    private fun convertBannerItems(
        uid: String,
        banner: WishBannerGroup,
        rawItems: List<GachaApiItem>,
        catalog: WishCatalog
    ): List<WishRecordEntity> {
        // API returns newest-first; sort chronologically by ID ASC to assign exact 0..9 orderInBatch.
        val chronological = rawItems
            .filter { it.id.isNotBlank() && it.time.isNotBlank() }
            .distinctBy { it.id }
            .sortedWith { a, b -> WishStatsCalculator.compareRecordIds(a.id, b.id) }

        val timeCounters = HashMap<String, Int>()
        return chronological.map { item ->
            val batchIdx = timeCounters[item.time] ?: 0
            timeCounters[item.time] = batchIdx + 1

            val resolved = catalog.findByName(item.name)
            val rarity = item.rankType.toIntOrNull()?.coerceIn(3, 5) ?: resolved?.rarity ?: 3
            val itemType = resolved?.type ?: WishCatalog.normalizeItemType(item.itemType)
            val nameRu = resolved?.ru ?: item.name.trim()
            val nameEn = resolved?.en ?: item.name.trim()
            val itemKey = resolved?.code ?: WishCatalog.slugify(nameEn.ifBlank { nameRu })
            val rawType = item.gachaType.trim().ifBlank { banner.code }

            WishRecordEntity(
                uid = item.uid.trim().ifBlank { uid },
                recordId = item.id.trim(),
                bannerGroup = banner.code,
                rawGachaType = rawType,
                itemKey = itemKey,
                nameRu = nameRu,
                nameEn = nameEn,
                itemType = itemType,
                rarity = rarity,
                time = item.time.trim(),
                orderInBatch = batchIdx,
                source = WishRecordSources.API,
                hasRealId = true
            )
        }
    }
}
