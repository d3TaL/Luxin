package io.github.d3tal.luxin.data

import io.github.d3tal.luxin.data.db.FilterPresetEntity
import io.github.d3tal.luxin.data.db.HiddenMarkerEntity
import io.github.d3tal.luxin.data.db.LocalizationSources
import io.github.d3tal.luxin.data.db.LocalizedNameEntity
import io.github.d3tal.luxin.data.db.MarkerSources
import io.github.d3tal.luxin.data.db.ProgressEntity
import io.github.d3tal.luxin.data.db.ProgressOrigins
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

enum class ImportMode {
    MERGE,
    REPLACE
}

enum class DetectedImportFormat(val label: String) {
    LUXIN_BACKUP("Бэкап Luxin"),
    KONGYING_ARCHIVE("Архив Kongying"),
    MARKER_ID_LIST("Список ID меток"),
    APPSAMPLE_COLLECTED("Карта AppSample")
}

@Serializable
data class BackupProgressItem(
    val source: String = MarkerSources.KONGYING,
    val markerId: Long,
    val collectedAt: Long = 0L,
    /** Added in schema v2; absent in v1 backups → `manual`. */
    val origin: String = ProgressOrigins.MANUAL
)

@Serializable
data class BackupHiddenItem(
    val source: String = MarkerSources.KONGYING,
    val markerId: Long,
    val hiddenAt: Long = 0L
)

@Serializable
data class BackupPreset(
    val name: String,
    val enabled: Boolean = false,
    val sortOrder: Int = 0,
    val itemIds: List<Long> = emptyList()
)

@Serializable
data class BackupLocalizedName(
    val entityType: String,
    val kongyingId: Long,
    val locale: String = "ru",
    val name: String,
    val source: String = LocalizationSources.MANUAL
)

@Serializable
data class LuxinBackupPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAt: Long = 0L,
    val progress: List<BackupProgressItem> = emptyList(),
    val hiddenMarkers: List<BackupHiddenItem> = emptyList(),
    val presets: List<BackupPreset> = emptyList(),
    val localizedNames: List<BackupLocalizedName> = emptyList()
) {
    companion object {
        /** v2 (Stage 6A.1): progress items carry `origin`. v1 files are still accepted. */
        const val CURRENT_SCHEMA_VERSION = 2
    }
}

data class ParsedImportPayload(
    val format: DetectedImportFormat,
    val progress: List<ProgressEntity>,
    val hiddenMarkers: List<HiddenMarkerEntity>,
    val presets: List<BackupPreset>,
    val localizedNames: List<LocalizedNameEntity>,
    val unknownIdCount: Int,
    val skippedFieldsCount: Int,
    val knownIdsChecked: Boolean,
    val externalStats: ExternalMapImportStats? = null
)

data class ImportReport(
    val format: DetectedImportFormat,
    val mode: ImportMode,
    val importedProgressCount: Int,
    val alreadyPresentCount: Int,
    val unknownIdCount: Int,
    val skippedFieldsCount: Int,
    val importedHiddenCount: Int = 0,
    val importedPresetsCount: Int = 0,
    val importedNamesCount: Int = 0,
    val knownIdsChecked: Boolean = false,
    val externalStats: ExternalMapImportStats? = null
) {
    fun toSummaryText(): String = buildString {
        append("${format.label} (${if (mode == ImportMode.MERGE) "слияние" else "замена"}): ")
        val ext = externalStats
        if (ext != null) {
            append("сопоставлено ${ext.totalMatched} из ${ext.sourceTotal}")
            if (ext.matchedFallback > 0) {
                append(" (точно ${ext.matchedExact}, по близости ${ext.matchedFallback})")
            }
            append(", добавлено $importedProgressCount")
            if (alreadyPresentCount > 0) append(", уже было $alreadyPresentCount")
            if (ext.totalUnmatched > 0) {
                val reasons = buildList {
                    if (ext.unmatchedNoTransform > 0) {
                        val maps = if (ext.unsupportedMapIds.isNotEmpty()) {
                            " map_id=${ext.unsupportedMapIds.joinToString("/")}"
                        } else ""
                        add("неподдерж. карта ${ext.unmatchedNoTransform}$maps")
                    }
                    if (ext.unmatchedNoNeighbor > 0) add("нет соседа ${ext.unmatchedNoNeighbor}")
                    if (ext.unmatchedNoCategory > 0) add("нет категории ${ext.unmatchedNoCategory}")
                    if (ext.invalidEntries > 0) add("битых ${ext.invalidEntries}")
                }
                append(", не сопоставлено ${ext.totalUnmatched}")
                if (reasons.isNotEmpty()) append(" (${reasons.joinToString(", ")})")
            }
            return@buildString
        }
        append("импортировано $importedProgressCount")
        if (alreadyPresentCount > 0) append(", уже было $alreadyPresentCount")
        append(", неизвестных ID $unknownIdCount")
        append(", пропущено полей $skippedFieldsCount")
        if (importedHiddenCount > 0) append(", скрытых $importedHiddenCount")
        if (importedPresetsCount > 0) append(", пресетов $importedPresetsCount")
        if (importedNamesCount > 0) append(", названий $importedNamesCount")
        if (!knownIdsChecked) append(" (база меток не загружена — проверка ID пропущена)")
    }
}

/**
 * Pure Kotlin serializer/importer supporting:
 * 1. Luxin's own JSON backup (progress, hidden markers, presets by Kongying itemId, manual localizations).
 * 2. Partial import of Kongying Tavern archive exports (`Data_KYJG`, `Time_KYJG`, wrapped `archive`/`body`,
 *    or generic marker ID arrays) — imports matching marker IDs into progress and reports unknown IDs / skipped fields.
 */
object ProgressImportExport {

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val luxinKnownTopKeys = setOf(
        "schemaVersion", "exportedAt", "progress", "hiddenMarkers", "presets", "localizedNames"
    )

    private val kongyingRecognizedKeys = setOf("Data_KYJG", "Time_KYJG", "markerIds", "marked", "markers", "collected")

    fun encodeLuxinBackup(
        progress: List<ProgressEntity>,
        hiddenMarkers: List<HiddenMarkerEntity>,
        presets: List<Pair<FilterPresetEntity, List<Long>>>,
        localizedNames: List<LocalizedNameEntity>,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val payload = LuxinBackupPayload(
            schemaVersion = LuxinBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAt = nowMs,
            progress = progress.map {
                BackupProgressItem(it.source, it.markerId, it.collectedAt, ProgressOrigins.normalize(it.origin))
            },
            hiddenMarkers = hiddenMarkers.map { BackupHiddenItem(it.source, it.markerId, it.hiddenAt) },
            presets = presets.map { (preset, itemIds) ->
                BackupPreset(
                    name = preset.name,
                    enabled = preset.enabled,
                    sortOrder = preset.sortOrder,
                    itemIds = itemIds.distinct().sorted()
                )
            },
            localizedNames = localizedNames.map {
                BackupLocalizedName(it.entityType, it.kongyingId, it.locale, it.name, it.source)
            }
        )
        return prettyJson.encodeToString(payload)
    }

    /**
     * Parses a Luxin backup JSON, a Kongying archive JSON, or an external interactive-map
     * progress export (e.g. AppSample) into normalized Room entities keyed by Kongying ID.
     *
     * @param rawJson input JSON string
     * @param knownMarkerIds currently known Kongying marker IDs (empty = skip unknown-ID filtering)
     * @param nowMs fallback timestamp for imported entries without explicit time
     * @param spatialLookup optional spatial index for coordinate-based external map importers
     */
    fun parseImportJson(
        rawJson: String,
        knownMarkerIds: Set<Long> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
        spatialLookup: SpatialMarkerLookup? = null
    ): ParsedImportPayload {
        val root = lenientJson.parseToJsonElement(rawJson.trim())
        val checkKnown = knownMarkerIds.isNotEmpty()

        // Case 0: External interactive map export (e.g. AppSample collected JSON)
        val externalImporter = ExternalMapImporters.findImporter(root)
        if (externalImporter != null) {
            return externalImporter.parseAndMatch(
                root = root,
                lookup = spatialLookup ?: KongyingStoreSpatialLookup,
                nowMs = nowMs
            )
        }

        // Case 1: Plain JSON array of marker IDs: [1, 2, "3"]
        if (root is JsonArray) {
            return parseIdArray(
                array = root,
                timestamps = emptyMap(),
                format = DetectedImportFormat.MARKER_ID_LIST,
                knownMarkerIds = knownMarkerIds,
                skippedFieldsCount = 0,
                nowMs = nowMs
            )
        }

        val obj = root as? JsonObject
            ?: throw IllegalArgumentException("Ожидался JSON-объект или массив ID меток")

        // Case 2: Luxin backup schema
        if ("schemaVersion" in obj && ("progress" in obj || "presets" in obj || "hiddenMarkers" in obj)) {
            return parseLuxinBackup(obj, knownMarkerIds, nowMs)
        }

        // Case 3: Kongying archive (possibly wrapped in {"archive": "..."} or {"body": {...}} or {"data": {...}})
        var skippedOuter = 0
        val unwrapped = unwrapKongyingContainer(obj) { skippedOuter += it }
        return parseKongyingArchiveObject(unwrapped, knownMarkerIds, skippedOuter, nowMs, checkKnown)
    }

    private fun parseLuxinBackup(
        obj: JsonObject,
        knownMarkerIds: Set<Long>,
        nowMs: Long
    ): ParsedImportPayload {
        val skippedFields = obj.keys.count { it !in luxinKnownTopKeys }
        val payload = lenientJson.decodeFromJsonElement(LuxinBackupPayload.serializer(), obj)
        val checkKnown = knownMarkerIds.isNotEmpty()
        var unknownIds = 0

        val validProgress = ArrayList<ProgressEntity>(payload.progress.size)
        val seenProgress = HashSet<Pair<String, Long>>()
        for (item in payload.progress) {
            if (item.markerId <= 0L) {
                unknownIds++
                continue
            }
            if (checkKnown && item.source == MarkerSources.KONGYING && item.markerId !in knownMarkerIds) {
                unknownIds++
                continue
            }
            val key = item.source to item.markerId
            if (seenProgress.add(key)) {
                validProgress.add(
                    ProgressEntity(
                        source = item.source.ifBlank { MarkerSources.KONGYING },
                        markerId = item.markerId,
                        collectedAt = if (item.collectedAt > 0L) item.collectedAt else nowMs,
                        origin = ProgressOrigins.normalize(item.origin)
                    )
                )
            }
        }

        val validHidden = ArrayList<HiddenMarkerEntity>(payload.hiddenMarkers.size)
        val seenHidden = HashSet<Pair<String, Long>>()
        for (item in payload.hiddenMarkers) {
            if (item.markerId <= 0L) {
                unknownIds++
                continue
            }
            if (checkKnown && item.source == MarkerSources.KONGYING && item.markerId !in knownMarkerIds) {
                unknownIds++
                continue
            }
            val key = item.source to item.markerId
            if (seenHidden.add(key)) {
                validHidden.add(
                    HiddenMarkerEntity(
                        source = item.source.ifBlank { MarkerSources.KONGYING },
                        markerId = item.markerId,
                        hiddenAt = if (item.hiddenAt > 0L) item.hiddenAt else nowMs
                    )
                )
            }
        }

        val validPresets = payload.presets
            .filter { it.name.isNotBlank() }
            .map { preset -> preset.copy(itemIds = preset.itemIds.filter { it > 0L }.distinct()) }

        val validNames = payload.localizedNames
            .filter { it.entityType.isNotBlank() && it.kongyingId > 0L && it.name.isNotBlank() }
            .map {
                LocalizedNameEntity(
                    entityType = it.entityType,
                    kongyingId = it.kongyingId,
                    locale = it.locale.ifBlank { "ru" },
                    name = it.name.trim(),
                    source = it.source.ifBlank { LocalizationSources.MANUAL }
                )
            }

        return ParsedImportPayload(
            format = DetectedImportFormat.LUXIN_BACKUP,
            progress = validProgress,
            hiddenMarkers = validHidden,
            presets = validPresets,
            localizedNames = validNames,
            unknownIdCount = unknownIds,
            skippedFieldsCount = skippedFields,
            knownIdsChecked = checkKnown
        )
    }

    private fun unwrapKongyingContainer(obj: JsonObject, onSkipped: (Int) -> Unit): JsonObject {
        // Kongying cloud slot envelope: { "archive": "{\"Data_KYJG\":[...]}", ... }
        val archiveElem = obj["archive"]
        if (archiveElem is JsonPrimitive && archiveElem.isString) {
            val innerText = archiveElem.contentOrNull?.trim().orEmpty()
            if (innerText.startsWith("{")) {
                val parsed = runCatching { lenientJson.parseToJsonElement(innerText) as? JsonObject }.getOrNull()
                if (parsed != null) {
                    onSkipped(obj.keys.count { it != "archive" })
                    return parsed
                }
            }
        }
        for (wrapperKey in listOf("body", "data")) {
            val child = obj[wrapperKey]
            if (child is JsonObject && child.keys.any { it in kongyingRecognizedKeys }) {
                onSkipped(obj.keys.count { it != wrapperKey })
                return child
            }
        }
        return obj
    }

    private fun parseKongyingArchiveObject(
        obj: JsonObject,
        knownMarkerIds: Set<Long>,
        skippedOuter: Int,
        nowMs: Long,
        checkKnown: Boolean
    ): ParsedImportPayload {
        val timestamps = parseTimeMap(obj["Time_KYJG"] as? JsonObject)

        // Locate the marker ID array under known Kongying keys
        val idKey = listOf("Data_KYJG", "markerIds", "marked", "markers", "collected")
            .firstOrNull { key -> obj[key] is JsonArray }
            ?: throw IllegalArgumentException(
                "Не найдены данные отметок (ожидались Data_KYJG, markerIds, marked или progress)"
            )

        val usedKeys = buildSet {
            add(idKey)
            if ("Time_KYJG" in obj) add("Time_KYJG")
        }
        val skippedFields = skippedOuter + obj.keys.count { it !in usedKeys }

        val array = obj[idKey]!!.jsonArray
        return parseIdArray(
            array = array,
            timestamps = timestamps,
            format = DetectedImportFormat.KONGYING_ARCHIVE,
            knownMarkerIds = knownMarkerIds,
            skippedFieldsCount = skippedFields,
            nowMs = nowMs
        )
    }

    private fun parseIdArray(
        array: JsonArray,
        timestamps: Map<Long, Long>,
        format: DetectedImportFormat,
        knownMarkerIds: Set<Long>,
        skippedFieldsCount: Int,
        nowMs: Long
    ): ParsedImportPayload {
        val checkKnown = knownMarkerIds.isNotEmpty()
        var unknownIds = 0
        val progress = ArrayList<ProgressEntity>(array.size)
        val seen = HashSet<Long>()

        for (elem in array) {
            val id = extractMarkerId(elem)
            if (id == null || id <= 0L) {
                unknownIds++
                continue
            }
            if (checkKnown && id !in knownMarkerIds) {
                unknownIds++
                continue
            }
            if (seen.add(id)) {
                progress.add(
                    ProgressEntity(
                        source = MarkerSources.KONGYING,
                        markerId = id,
                        collectedAt = timestamps[id] ?: nowMs,
                        origin = ProgressOrigins.IMPORT_KONGYING
                    )
                )
            }
        }

        return ParsedImportPayload(
            format = format,
            progress = progress,
            hiddenMarkers = emptyList(),
            presets = emptyList(),
            localizedNames = emptyList(),
            unknownIdCount = unknownIds,
            skippedFieldsCount = skippedFieldsCount,
            knownIdsChecked = checkKnown
        )
    }

    private fun extractMarkerId(elem: JsonElement): Long? = when (elem) {
        is JsonPrimitive -> elem.longOrNull ?: elem.contentOrNull?.trim()?.toLongOrNull()
        is JsonObject -> {
            val candidate = elem["markerId"] ?: elem["id"]
            (candidate as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.trim()?.toLongOrNull() }
        }
        else -> null
    }

    private fun parseTimeMap(obj: JsonObject?): Map<Long, Long> {
        if (obj == null) return emptyMap()
        val result = HashMap<Long, Long>(obj.size)
        val fmtSlash = SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val fmtDash = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        for ((k, v) in obj) {
            val id = k.trim().toLongOrNull() ?: continue
            val prim = v as? JsonPrimitive ?: continue
            val epochMs = prim.longOrNull ?: prim.contentOrNull?.trim()?.let { raw ->
                raw.toLongOrNull()
                    ?: runCatching { fmtSlash.parse(raw)?.time }.getOrNull()
                    ?: runCatching { fmtDash.parse(raw)?.time }.getOrNull()
            }
            if (epochMs != null && epochMs > 0L) {
                result[id] = epochMs
            }
        }
        return result
    }
}
