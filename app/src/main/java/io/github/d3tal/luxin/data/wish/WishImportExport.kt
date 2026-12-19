package io.github.d3tal.luxin.data.wish

import io.github.d3tal.luxin.data.db.WishRecordEntity
import io.github.d3tal.luxin.data.db.WishRecordSources
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.util.Locale

enum class DetectedWishFormat(val label: String) {
    PAIMON_XLSX("Paimon.moe Excel"),
    PAIMON_JSON("Бэкап Paimon.moe"),
    UIGF_JSON("UIGF JSON")
}

data class ParsedWishImport(
    val format: DetectedWishFormat,
    val uid: String?,
    val records: List<WishRecordEntity>
)

@Serializable
private data class UigfV4Export(
    val info: UigfV4Info,
    val hk4e: List<UigfV4Account>
)

@Serializable
private data class UigfV4Info(
    @SerialName("export_timestamp") val exportTimestamp: Long,
    @SerialName("export_app") val exportApp: String = "Luxin",
    @SerialName("export_app_version") val exportAppVersion: String = "1.0",
    val version: String = "v4.0"
)

@Serializable
private data class UigfV4Account(
    val uid: String,
    val timezone: Int,
    val lang: String = "ru-ru",
    val list: List<UigfV4Item>
)

@Serializable
private data class UigfV4Item(
    @SerialName("uigf_gacha_type") val uigfGachaType: String,
    @SerialName("gacha_type") val gachaType: String,
    @SerialName("item_id") val itemId: String = "",
    val count: String = "1",
    val time: String,
    val name: String,
    @SerialName("item_type") val itemType: String,
    @SerialName("rank_type") val rankType: String,
    val id: String
)

/**
 * Pure-Kotlin auto-detecting Wish History importer & exporter supporting:
 * 1. Paimon.moe Excel (`.xlsx`) — read & write
 * 2. Paimon.moe JSON backup (`paimon-moe-local-data.json`) — read
 * 3. UIGF JSON (v2 / v3 / v4) — read & write (v4.0)
 */
object WishImportExport {

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun parseImportBytes(
        bytes: ByteArray,
        catalog: WishCatalog,
        fallbackUid: String = WishRepository.DEFAULT_IMPORTED_UID
    ): ParsedWishImport {
        if (bytes.isEmpty()) {
            throw IllegalArgumentException("Выбран пустой файл")
        }
        if (PaimonXlsxCodec.isXlsxZip(bytes)) {
            val parsed = PaimonXlsxCodec.readPaimonXlsx(bytes, catalog, fallbackUid)
            if (parsed.records.isEmpty()) {
                throw IllegalArgumentException("В таблице Excel не найдено записей молитв")
            }
            return ParsedWishImport(
                format = DetectedWishFormat.PAIMON_XLSX,
                uid = parsed.uid,
                records = parsed.records
            )
        }
        val text = bytes.toString(Charsets.UTF_8).trimStart('\uFEFF').trim()
        return parseImportJson(text, catalog, fallbackUid)
    }

    fun parseImportJson(
        rawJson: String,
        catalog: WishCatalog,
        fallbackUid: String = WishRepository.DEFAULT_IMPORTED_UID
    ): ParsedWishImport {
        val root = runCatching { lenientJson.parseToJsonElement(rawJson.trim()) }.getOrNull()
            ?: throw IllegalArgumentException("Файл не является корректным JSON или Excel (.xlsx)")
        val obj = root as? JsonObject
            ?: throw IllegalArgumentException("Неподдерживаемый формат файла истории молитв")

        // Case 1: UIGF v4 (`hk4e` array)
        val hk4e = obj["hk4e"] as? JsonArray
        if (hk4e != null) {
            return parseUigfV4(hk4e, catalog, fallbackUid)
        }

        // Case 2: UIGF v2 / v3 (`list` array + `info`)
        val list = obj["list"] as? JsonArray
        if (list != null) {
            return parseUigfLegacy(obj, list, catalog, fallbackUid)
        }

        // Case 3: Paimon.moe JSON backup (`wish-counter-*` keys, possibly prefixed with `acc2-`)
        if (obj.keys.any { it.contains("wish-counter-") }) {
            return parsePaimonJson(obj, catalog, fallbackUid)
        }

        throw IllegalArgumentException("В файле не найдена история молитв (поддерживаются Paimon.moe .xlsx/.json и UIGF .json)")
    }

    /** Encodes wish records to standard UIGF v4.0 JSON. */
    fun encodeUigfV4Json(
        uid: String,
        timeZoneOffset: Int,
        records: List<WishRecordEntity>,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val sorted = WishStatsCalculator.sortChronologically(records)
        var syntheticCounter = 1_000_000_000_000_000_000L
        val items = sorted.map { rec ->
            val exportId = if (rec.hasRealId && rec.recordId.all { it.isDigit() }) {
                rec.recordId
            } else {
                (syntheticCounter++).toString()
            }
            UigfV4Item(
                uigfGachaType = rec.bannerGroup,
                gachaType = rec.rawGachaType.ifBlank { rec.bannerGroup },
                time = rec.time,
                name = rec.nameRu.ifBlank { rec.nameEn },
                itemType = if (rec.itemType == "character") "Персонаж" else "Оружие",
                rankType = rec.rarity.toString(),
                id = exportId
            )
        }
        val payload = UigfV4Export(
            info = UigfV4Info(exportTimestamp = nowMs / 1000L),
            hk4e = listOf(
                UigfV4Account(
                    uid = uid,
                    timezone = timeZoneOffset,
                    list = items
                )
            )
        )
        return prettyJson.encodeToString(payload)
    }

    private fun parseUigfV4(
        hk4e: JsonArray,
        catalog: WishCatalog,
        fallbackUid: String
    ): ParsedWishImport {
        var primaryUid: String? = null
        val records = ArrayList<WishRecordEntity>()
        for (acctElem in hk4e) {
            val acct = acctElem as? JsonObject ?: continue
            val uid = acct.str("uid")?.takeIf { it.isNotBlank() } ?: fallbackUid
            if (primaryUid == null && uid != fallbackUid) primaryUid = uid
            val list = acct["list"] as? JsonArray ?: continue
            records.addAll(parseUigfList(list, uid, catalog))
        }
        if (records.isEmpty()) {
            throw IllegalArgumentException("В файле UIGF нет записей молитв Genshin Impact")
        }
        return ParsedWishImport(DetectedWishFormat.UIGF_JSON, primaryUid, records)
    }

    private fun parseUigfLegacy(
        root: JsonObject,
        list: JsonArray,
        catalog: WishCatalog,
        fallbackUid: String
    ): ParsedWishImport {
        val info = root["info"] as? JsonObject
        val uid = info?.str("uid")?.takeIf { it.isNotBlank() } ?: fallbackUid
        val records = parseUigfList(list, uid, catalog)
        if (records.isEmpty()) {
            throw IllegalArgumentException("В файле UIGF нет записей молитв")
        }
        return ParsedWishImport(
            format = DetectedWishFormat.UIGF_JSON,
            uid = uid.takeIf { it != fallbackUid },
            records = records
        )
    }

    private fun parseUigfList(
        list: JsonArray,
        defaultUid: String,
        catalog: WishCatalog
    ): List<WishRecordEntity> {
        val out = ArrayList<WishRecordEntity>(list.size)
        val timeCounters = HashMap<String, Int>()
        for (elem in list) {
            val item = elem as? JsonObject ?: continue
            val rawUigfType = item.str("uigf_gacha_type")
            val rawGachaType = item.str("gacha_type") ?: rawUigfType ?: continue
            val banner = WishBannerGroup.fromRawGachaType(rawUigfType ?: rawGachaType) ?: continue
            val time = item.str("time")?.trim().orEmpty()
            val rawName = item.str("name")?.trim().orEmpty()
            if (time.isEmpty() || rawName.isEmpty()) continue

            val batchKey = "${banner.code}|$time"
            val batchIdx = timeCounters[batchKey] ?: 0
            timeCounters[batchKey] = batchIdx + 1

            val resolved = catalog.findByName(rawName)
            val rarity = item.str("rank_type")?.toIntOrNull()?.coerceIn(3, 5) ?: resolved?.rarity ?: 3
            val itemType = resolved?.type ?: WishCatalog.normalizeItemType(item.str("item_type"))
            val nameRu = resolved?.ru ?: rawName
            val nameEn = resolved?.en ?: rawName
            val itemKey = resolved?.code ?: WishCatalog.slugify(nameEn)
            val rawId = item.str("id")?.trim().orEmpty()
            val hasRealId = rawId.length >= 10 && rawId.all { it.isDigit() }
            val recordId = if (hasRealId) rawId else PaimonXlsxCodec.syntheticRecordId(banner.code, time, batchIdx)

            out.add(
                WishRecordEntity(
                    uid = item.str("uid")?.takeIf { it.isNotBlank() } ?: defaultUid,
                    recordId = recordId,
                    bannerGroup = banner.code,
                    rawGachaType = rawGachaType,
                    itemKey = itemKey,
                    nameRu = nameRu,
                    nameEn = nameEn,
                    itemType = itemType,
                    rarity = rarity,
                    time = time,
                    orderInBatch = batchIdx,
                    source = WishRecordSources.UIGF,
                    hasRealId = hasRealId
                )
            )
        }
        return out
    }

    private fun parsePaimonJson(
        root: JsonObject,
        catalog: WishCatalog,
        fallbackUid: String
    ): ParsedWishImport {
        val detectedUid = root.str("wish-uid")?.trim()?.takeIf { it.length in 8..12 && it.all { c -> c.isDigit() } }
        val uid = detectedUid ?: fallbackUid
        val records = ArrayList<WishRecordEntity>()

        for (banner in WishBannerGroup.entries) {
            val container = root[banner.paimonJsonKey] as? JsonObject ?: continue
            val pulls = container["pulls"] as? JsonArray ?: continue
            val timeCounters = HashMap<String, Int>()

            for (elem in pulls) {
                val p = elem as? JsonObject ?: continue
                val code = p.str("id")?.trim().orEmpty()
                val time = p.str("time")?.trim().orEmpty()
                if (code.isEmpty() || time.isEmpty()) continue

                val batchKey = "${banner.code}|$time"
                val batchIdx = timeCounters[batchKey] ?: 0
                timeCounters[batchKey] = batchIdx + 1

                val resolved = catalog.findByCode(code) ?: catalog.findByName(code)
                val rawCode = p.str("code")?.trim()
                val rawGacha = if (!rawCode.isNullOrBlank() && rawCode.all { it.isDigit() }) rawCode else banner.code
                val rawType = p.str("type")
                val itemType = resolved?.type ?: WishCatalog.normalizeItemType(rawType)
                val rarity = resolved?.rarity ?: (p["rarity"] as? JsonPrimitive)?.intOrNull?.coerceIn(3, 5) ?: 3
                val fallbackDisplay = code.split('_', '-')
                    .filter { it.isNotEmpty() }
                    .joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(Locale.US) } }
                val nameEn = resolved?.en ?: fallbackDisplay
                val nameRu = resolved?.ru ?: fallbackDisplay
                val itemKey = resolved?.code ?: code.lowercase(Locale.ROOT)

                val pullId = p.str("pullId")?.trim()?.takeIf { it.length >= 10 && it.all { c -> c.isDigit() } }
                val hasRealId = pullId != null
                val recordId = pullId ?: PaimonXlsxCodec.syntheticRecordId(banner.code, time, batchIdx)

                records.add(
                    WishRecordEntity(
                        uid = uid,
                        recordId = recordId,
                        bannerGroup = banner.code,
                        rawGachaType = rawGacha,
                        itemKey = itemKey,
                        nameRu = nameRu,
                        nameEn = nameEn,
                        itemType = itemType,
                        rarity = rarity,
                        time = time,
                        orderInBatch = batchIdx,
                        source = WishRecordSources.PAIMON_JSON,
                        hasRealId = hasRealId
                    )
                )
            }
        }

        if (records.isEmpty()) {
            throw IllegalArgumentException("В файле бэкапа Paimon.moe нет истории молитв")
        }
        return ParsedWishImport(DetectedWishFormat.PAIMON_JSON, detectedUid, records)
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
