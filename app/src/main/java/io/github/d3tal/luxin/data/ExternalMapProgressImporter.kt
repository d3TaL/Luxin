package io.github.d3tal.luxin.data

import io.github.d3tal.luxin.data.db.MarkerSources
import io.github.d3tal.luxin.data.db.ProgressEntity
import io.github.d3tal.luxin.data.db.ProgressOrigins
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Spatial query abstraction over Kongying markers so coordinate-based importers
 * run fast against [KongyingMarkerStore] on-device and remain pure-JVM testable.
 */
interface SpatialMarkerLookup {
    val totalMarkers: Int

    fun markersInRect(
        space: String,
        minX: Double,
        minY: Double,
        maxX: Double,
        maxY: Double
    ): List<LocalMarkerRecord>
}

object KongyingStoreSpatialLookup : SpatialMarkerLookup {
    override val totalMarkers: Int
        get() = KongyingMarkerStore.size

    override fun markersInRect(
        space: String,
        minX: Double,
        minY: Double,
        maxX: Double,
        maxY: Double
    ): List<LocalMarkerRecord> = KongyingMarkerStore.markersInRect(space, minX, minY, maxX, maxY)
}

/**
 * Simple in-memory implementation of [SpatialMarkerLookup] for unit tests or ad-hoc datasets.
 */
class InMemorySpatialLookup(
    private val markers: List<LocalMarkerRecord>
) : SpatialMarkerLookup {
    override val totalMarkers: Int
        get() = markers.size

    override fun markersInRect(
        space: String,
        minX: Double,
        minY: Double,
        maxX: Double,
        maxY: Double
    ): List<LocalMarkerRecord> {
        val norm = space.lowercase(Locale.ROOT)
        val x0 = minOf(minX, maxX)
        val x1 = maxOf(minX, maxX)
        val y0 = minOf(minY, maxY)
        val y1 = maxOf(minY, maxY)
        return markers.filter { m ->
            m.space.lowercase(Locale.ROOT) == norm &&
                m.x in x0..x1 &&
                m.y in y0..y1
        }
    }
}

/**
 * Detailed matching statistics for coordinate-based external interactive map imports.
 */
data class ExternalMapImportStats(
    val sourceTotal: Int,
    val matchedExact: Int,
    val matchedFallback: Int,
    val unmatchedNoTransform: Int,
    val unmatchedNoCategory: Int,
    val unmatchedNoNeighbor: Int,
    val invalidEntries: Int,
    val unsupportedMapIds: Set<Int> = emptySet()
) {
    val totalMatched: Int
        get() = matchedExact + matchedFallback

    val totalUnmatched: Int
        get() = unmatchedNoTransform + unmatchedNoCategory + unmatchedNoNeighbor + invalidEntries
}

/**
 * Extension point for importing progress from third-party interactive maps
 * (AppSample, and in the future HoYoLAB, MapGenie, genshin-map, etc.)
 * by transforming their coordinates and matching them to Kongying marker IDs.
 */
interface ExternalMapProgressImporter {
    val format: DetectedImportFormat
    /** Stable provider id; imported progress gets `origin = import_<providerId>`. */
    val providerId: String
    val origin: String
        get() = ProgressOrigins.forProvider(providerId)
    fun canImport(root: JsonElement): Boolean
    fun parseAndMatch(
        root: JsonElement,
        lookup: SpatialMarkerLookup,
        nowMs: Long = System.currentTimeMillis()
    ): ParsedImportPayload
}

/**
 * Registry of external interactive-map progress importers.
 */
object ExternalMapImporters {
    val all: List<ExternalMapProgressImporter> = listOf(
        AppsampleProgressImporter
    )

    fun findImporter(root: JsonElement): ExternalMapProgressImporter? =
        all.firstOrNull { it.canImport(root) }
}

/**
 * Coordinate + category progress importer for AppSample (`genshin-impact-map.appsample.com`).
 *
 * Accepts either:
 * - A top-level JSON array of collected pins: `{id, map_id, label_id, label_name, lng, lat}`
 *   (or `{id, mid, type: "o694", lng, lat}`)
 * - A wrapped JSON object containing that array under `markers`, `data`, `collected`, or `list`.
 *
 * Coordinate transforms (empirically verified against live Kongying data):
 * - `map_id = 2` -> `twt702` (Teyvat base + Inazuma `area_3` + Easybreeze `area_11_west` zones)
 * - `map_id = 40` -> `moon2` (Nod-Krai / Silvermoon, calibrated med 2.41 units)
 * - `map_id = 37` -> `kzsd2` (Temple of Space, calibrated med 5.31 units)
 */
object AppsampleProgressImporter : ExternalMapProgressImporter {

    override val format: DetectedImportFormat = DetectedImportFormat.APPSAMPLE_COLLECTED
    override val providerId: String = "appsample"

    const val EXACT_MATCH_MAX_DIST: Double = 95.0
    const val FALLBACK_MATCH_MAX_DIST: Double = 45.0

    private const val ZONE_PAD: Double = 350.0
    private const val AS_SX: Double = 8.58624949353e-5
    private const val AS_SY: Double = -8.58625216451e-5

    private data class Affine2D(
        val ax: Double,
        val bx: Double,
        val cy: Double,
        val dy: Double
    ) {
        fun forward(x: Double, y: Double): Pair<Double, Double> =
            (ax * x + bx) to (cy * y + dy)

        fun inverse(px: Double, py: Double): Pair<Double, Double>? {
            if (abs(ax) < 1e-12 || abs(cy) < 1e-12) return null
            return ((px - bx) / ax) to ((py - dy) / cy)
        }
    }

    private data class ProviderZone(
        val id: String,
        val minX: Double,
        val maxX: Double,
        val minY: Double,
        val maxY: Double,
        val affine: Affine2D
    )

    data class KongyingPoint(
        val space: String,
        val x: Double,
        val y: Double
    )

    private enum class CategoryGroup {
        OCULUS,
        SHRINE,
        LANDMARK,
        QUEST,
        COLLECTIBLE,
        CHEST,
        PUZZLE
    }

    private data class CategoryRule(
        val targetIconIds: Set<Long>,
        val group: CategoryGroup,
        val priority: Int
    )

    private data class AppsampleEntry(
        val mapId: Int,
        val labelId: Int?,
        val labelName: String,
        val lng: Double,
        val lat: Double
    )

    private data class PendingFallback(
        val entry: AppsampleEntry,
        val target: KongyingPoint,
        val group: CategoryGroup?
    )

    private val teyvatBaseInverse = Affine2D(AS_SX, 0.522689857989, AS_SY, 0.199458672905)
    private val teyvatZones = listOf(
        ProviderZone(
            id = "area_3",
            minX = AS_SX * -169.0 + 0.3334857058,
            maxX = AS_SX * 3840.0 + 0.3334857058,
            minY = AS_SY * 9019.2 + 0.1994622811,
            maxY = AS_SY * 4087.0 + 0.1994622811,
            affine = Affine2D(AS_SX, 0.3334857058, AS_SY, 0.1994622811)
        ),
        ProviderZone(
            id = "area_11_west",
            minX = AS_SX * -15949.9 + 0.6943898695,
            maxX = AS_SX * -14339.4 + 0.6943898695,
            minY = AS_SY * 2662.2 + 0.1994580854,
            maxY = AS_SY * 695.5 + 0.1994580854,
            affine = Affine2D(AS_SX, 0.6943898695, AS_SY, 0.1994580854)
        )
    )
    private val kongyingTeyvatForward = Affine2D(1.335301544, 1527.748294, 1.335165651, -3931.249166)
    private val moon2Direct = Affine2D(11654.170019, 4809.5243, -11645.259619, -1573.0996)
    private val kzsd2Direct = Affine2D(6082.972135, -667.008759, -6055.066455, -3087.293036)
    private val yxgDirect = Affine2D(11579.5013, 4587.2696, -11579.5013, 1903.6967)

    // Kongying iconId sets
    private val chestIconIds = setOf(6L, 8L, 15L, 14L, 220L, 456L)
    private val chestMethodIconIds = setOf(7L, 9L, 10L, 544L, 761L, 550L)
    private val shrineIconIds = setOf(1242L, 1243L, 1254L, 324L, 633L, 827L, 1162L, 1314L, 282L)
    private val fallbackChestPuzzleIconIds =
        chestIconIds + chestMethodIconIds + setOf(13L, 26L, 815L, 1216L, 1286L)

    private val exactRulesByLabelId: Map<Int, CategoryRule> = mapOf(
        // Landmarks
        2 to CategoryRule(setOf(48L), CategoryGroup.LANDMARK, 0),
        3 to CategoryRule(setOf(49L), CategoryGroup.LANDMARK, 0),
        // Oculi & regional equivalents
        5 to CategoryRule(setOf(4L), CategoryGroup.OCULUS, 0),
        6 to CategoryRule(setOf(114L), CategoryGroup.OCULUS, 0),
        141 to CategoryRule(setOf(5L), CategoryGroup.OCULUS, 0),
        194 to CategoryRule(setOf(176L), CategoryGroup.OCULUS, 0),
        357 to CategoryRule(setOf(248L), CategoryGroup.OCULUS, 0),
        403 to CategoryRule(setOf(315L), CategoryGroup.OCULUS, 0),
        508 to CategoryRule(setOf(625L), CategoryGroup.OCULUS, 0),
        554 to CategoryRule(setOf(676L), CategoryGroup.OCULUS, 0),
        626 to CategoryRule(setOf(814L), CategoryGroup.OCULUS, 0),
        694 to CategoryRule(setOf(1167L), CategoryGroup.OCULUS, 0),
        833 to CategoryRule(setOf(153L), CategoryGroup.OCULUS, 0),
        // Shrines of Depths (including Lunar Shrine 282)
        8 to CategoryRule(shrineIconIds, CategoryGroup.SHRINE, 0),
        // Quests & collectibles
        52 to CategoryRule(setOf(30L, 144L), CategoryGroup.QUEST, 0),
        85 to CategoryRule(setOf(40L), CategoryGroup.COLLECTIBLE, 0),
        356 to CategoryRule(setOf(32L), CategoryGroup.COLLECTIBLE, 0),
        453 to CategoryRule(setOf(508L), CategoryGroup.COLLECTIBLE, 0),
        791 to CategoryRule(setOf(1286L), CategoryGroup.COLLECTIBLE, 0),
        // Chests
        17 to CategoryRule(setOf(6L), CategoryGroup.CHEST, 1),
        44 to CategoryRule(setOf(8L), CategoryGroup.CHEST, 1),
        45 to CategoryRule(setOf(15L), CategoryGroup.CHEST, 1),
        46 to CategoryRule(setOf(14L), CategoryGroup.CHEST, 1),
        269 to CategoryRule(setOf(220L), CategoryGroup.CHEST, 1),
        69 to CategoryRule(chestIconIds, CategoryGroup.CHEST, 1),
        // Puzzles, Seelies, Challenges & region mechanics
        18 to CategoryRule(setOf(13L, 26L, 556L), CategoryGroup.PUZZLE, 2),
        205 to CategoryRule(setOf(180L, 732L), CategoryGroup.PUZZLE, 2),
        64 to CategoryRule(setOf(10L), CategoryGroup.PUZZLE, 2),
        68 to CategoryRule(setOf(25L), CategoryGroup.PUZZLE, 2),
        71 to CategoryRule(setOf(550L), CategoryGroup.PUZZLE, 2),
        77 to CategoryRule(chestIconIds + setOf(544L, 456L), CategoryGroup.PUZZLE, 2),
        79 to CategoryRule(setOf(9L), CategoryGroup.PUZZLE, 2),
        597 to CategoryRule(setOf(815L, 858L, 1007L, 1050L, 1051L, 1216L), CategoryGroup.PUZZLE, 2),
        600 to CategoryRule(setOf(887L), CategoryGroup.PUZZLE, 2),
        711 to CategoryRule(setOf(1149L), CategoryGroup.PUZZLE, 2),
        716 to CategoryRule(setOf(1207L), CategoryGroup.PUZZLE, 2),
        717 to CategoryRule(setOf(1157L), CategoryGroup.PUZZLE, 2),
        718 to CategoryRule(setOf(1150L), CategoryGroup.PUZZLE, 2),
        782 to CategoryRule(setOf(308L), CategoryGroup.PUZZLE, 2),
        787 to CategoryRule(setOf(35L), CategoryGroup.PUZZLE, 2),
        796 to CategoryRule(setOf(1285L), CategoryGroup.PUZZLE, 2),
        797 to CategoryRule(setOf(175L, 1285L), CategoryGroup.PUZZLE, 2),
        798 to CategoryRule(setOf(172L, 289L) + chestIconIds, CategoryGroup.PUZZLE, 2),
        799 to CategoryRule(setOf(174L), CategoryGroup.PUZZLE, 2),
        801 to CategoryRule(setOf(212L), CategoryGroup.PUZZLE, 2),
        802 to CategoryRule(setOf(259L), CategoryGroup.PUZZLE, 2),
        804 to CategoryRule(setOf(270L), CategoryGroup.PUZZLE, 2),
        805 to CategoryRule(setOf(184L, 1287L), CategoryGroup.PUZZLE, 2),
        807 to CategoryRule(chestIconIds + setOf(456L), CategoryGroup.PUZZLE, 2),
        836 to CategoryRule(setOf(164L, 1347L, 1299L, 1300L, 1301L, 1351L, 1366L), CategoryGroup.PUZZLE, 2)
    )

    private val labelNameToIdFallback: Map<String, Int> = mapOf(
        "statue of the seven" to 2,
        "teleport waypoint" to 3,
        "anemoculus" to 5,
        "geoculus" to 6,
        "shrine of depths" to 8,
        "common chest" to 17,
        "seelie" to 18,
        "exquisite chest" to 44,
        "precious chest" to 45,
        "luxurious chest" to 46,
        "world quests" to 52,
        "time trial challenge" to 64,
        "buried chest" to 69,
        "mini puzzle" to 77,
        "enemies (first-time victory)" to 79,
        "viewpoint" to 85,
        "crimson agate" to 141,
        "electroculus" to 194,
        "electro seelie" to 205,
        "remarkable chest" to 269,
        "radiant spincrystal" to 356,
        "lumenspar" to 357,
        "dendroculus" to 403,
        "hydroculus" to 508,
        "spirit carp" to 554,
        "monetoo" to 597,
        "pyroculus" to 626,
        "lunoculus" to 694,
        "mnemonic cluster" to 791,
        "archaeolune energy" to 798,
        "cryoculus" to 833
    )

    override fun canImport(root: JsonElement): Boolean {
        val array = extractEntriesArray(root) ?: return false
        return looksLikeAppsampleArray(array)
    }

    /**
     * Transforms AppSample `(mapId, lng, lat)` into Kongying `(space, x, y)`, or `null` if the
     * map space is unsupported or coordinates are non-finite.
     */
    fun transformToKongying(mapId: Int, lng: Double, lat: Double): KongyingPoint? {
        if (!lng.isFinite() || !lat.isFinite()) return null
        return when (mapId) {
            2 -> {
                val padX = ZONE_PAD * abs(AS_SX)
                val padY = ZONE_PAD * abs(AS_SY)
                var chosen = teyvatBaseInverse
                var bestD2 = Double.POSITIVE_INFINITY
                for (zone in teyvatZones) {
                    if (lng >= zone.minX - padX && lng <= zone.maxX + padX &&
                        lat >= zone.minY - padY && lat <= zone.maxY + padY
                    ) {
                        val dx = maxOf(zone.minX - lng, 0.0, lng - zone.maxX)
                        val dy = maxOf(zone.minY - lat, 0.0, lat - zone.maxY)
                        val d2 = dx * dx + dy * dy
                        if (d2 < bestD2) {
                            bestD2 = d2
                            chosen = zone.affine
                        }
                    }
                }
                val (cx, cy) = chosen.inverse(lng, lat) ?: return null
                val (kx, ky) = kongyingTeyvatForward.forward(cx, cy)
                KongyingPoint("twt702", kx, ky)
            }
            40 -> {
                val (kx, ky) = moon2Direct.forward(lng, lat)
                KongyingPoint("moon2", kx, ky)
            }
            37 -> {
                val (kx, ky) = kzsd2Direct.forward(lng, lat)
                KongyingPoint("kzsd2", kx, ky)
            }
            7 -> {
                val (kx, ky) = yxgDirect.forward(lng, lat)
                KongyingPoint("yxg", kx, ky)
            }
            else -> null
        }
    }

    override fun parseAndMatch(
        root: JsonElement,
        lookup: SpatialMarkerLookup,
        nowMs: Long
    ): ParsedImportPayload {
        if (lookup.totalMarkers <= 0) {
            throw IllegalStateException(
                "Для импорта из AppSample сначала синхронизируйте базу Kongying — она нужна для сопоставления координат"
            )
        }
        val array = extractEntriesArray(root)
            ?: throw IllegalArgumentException("Не найден список меток AppSample")
        val skippedOuterFields = if (root is JsonObject) (root.size - 1).coerceAtLeast(0) else 0

        val parsedEntries = ArrayList<AppsampleEntry>(array.size)
        var invalidEntries = 0

        for (elem in array) {
            val obj = elem as? JsonObject
            if (obj == null) {
                invalidEntries++
                continue
            }
            val lng = obj.doubleField("lng")
            val lat = obj.doubleField("lat")
            val mapId = obj.intField("map_id") ?: obj.intField("mid") ?: 0
            val rawLabelName = obj.stringField("label_name")
                ?: obj.stringField("name")
                ?: ""
            val normName = normalizeLabelName(rawLabelName)
            val labelId = resolveLabelId(
                rawLabelId = obj.intField("label_id"),
                rawType = obj.stringField("type"),
                normalizedName = normName
            )

            if (lng == null || lat == null || !lng.isFinite() || !lat.isFinite() || mapId <= 0 || labelId == null) {
                invalidEntries++
                continue
            }
            parsedEntries.add(
                AppsampleEntry(
                    mapId = mapId,
                    labelId = labelId,
                    labelName = normName,
                    lng = lng,
                    lat = lat
                )
            )
        }

        // Order most specific categories first so oculi/shrines/named chests claim exact pins before generic puzzles.
        parsedEntries.sortBy { entry ->
            exactRulesByLabelId[entry.labelId]?.priority ?: 3
        }

        val usedKongyingIds = HashSet<Long>(parsedEntries.size)
        val matchedEntities = ArrayList<ProgressEntity>(parsedEntries.size)
        val pendingFallback = ArrayList<PendingFallback>()

        var matchedExact = 0
        var matchedFallback = 0
        var unmatchedNoTransform = 0
        var unmatchedNoCategory = 0
        var unmatchedNoNeighbor = 0
        val unsupportedMaps = LinkedHashSet<Int>()

        // Pass 1: exact category match within EXACT_MATCH_MAX_DIST
        for (entry in parsedEntries) {
            val target = transformToKongying(entry.mapId, entry.lng, entry.lat)
            if (target == null) {
                unmatchedNoTransform++
                unsupportedMaps.add(entry.mapId)
                continue
            }
            val rule = entry.labelId?.let { exactRulesByLabelId[it] }
            if (rule == null) {
                pendingFallback.add(PendingFallback(entry, target, null))
                continue
            }
            val best = findNearestCandidate(
                lookup = lookup,
                target = target,
                maxDist = EXACT_MATCH_MAX_DIST,
                usedIds = usedKongyingIds,
                targetIconIds = rule.targetIconIds
            )
            if (best != null) {
                usedKongyingIds.add(best.id)
                matchedEntities.add(ProgressEntity(MarkerSources.KONGYING, best.id, nowMs, origin))
                matchedExact++
            } else {
                pendingFallback.add(PendingFallback(entry, target, rule.group))
            }
        }

        // Pass 2: tight chest/puzzle fallback within FALLBACK_MATCH_MAX_DIST
        for (pending in pendingFallback) {
            val allowFallback = pending.group == null ||
                pending.group == CategoryGroup.CHEST ||
                pending.group == CategoryGroup.PUZZLE
            if (allowFallback) {
                val best = findNearestCandidate(
                    lookup = lookup,
                    target = pending.target,
                    maxDist = FALLBACK_MATCH_MAX_DIST,
                    usedIds = usedKongyingIds,
                    targetIconIds = fallbackChestPuzzleIconIds
                )
                if (best != null) {
                    usedKongyingIds.add(best.id)
                    matchedEntities.add(ProgressEntity(MarkerSources.KONGYING, best.id, nowMs, origin))
                    matchedFallback++
                    continue
                }
            }
            if (pending.group == null) {
                unmatchedNoCategory++
            } else {
                unmatchedNoNeighbor++
            }
        }

        val stats = ExternalMapImportStats(
            sourceTotal = array.size,
            matchedExact = matchedExact,
            matchedFallback = matchedFallback,
            unmatchedNoTransform = unmatchedNoTransform,
            unmatchedNoCategory = unmatchedNoCategory,
            unmatchedNoNeighbor = unmatchedNoNeighbor,
            invalidEntries = invalidEntries,
            unsupportedMapIds = unsupportedMaps
        )

        return ParsedImportPayload(
            format = DetectedImportFormat.APPSAMPLE_COLLECTED,
            progress = matchedEntities,
            hiddenMarkers = emptyList(),
            presets = emptyList(),
            localizedNames = emptyList(),
            unknownIdCount = stats.totalUnmatched,
            skippedFieldsCount = skippedOuterFields,
            knownIdsChecked = true,
            externalStats = stats
        )
    }

    private fun findNearestCandidate(
        lookup: SpatialMarkerLookup,
        target: KongyingPoint,
        maxDist: Double,
        usedIds: Set<Long>,
        targetIconIds: Set<Long>
    ): LocalMarkerRecord? {
        val candidates = lookup.markersInRect(
            space = target.space,
            minX = target.x - maxDist,
            minY = target.y - maxDist,
            maxX = target.x + maxDist,
            maxY = target.y + maxDist
        )
        var best: LocalMarkerRecord? = null
        var bestDist = maxDist
        for (marker in candidates) {
            if (marker.id in usedIds) continue
            if (!marker.hasAnyIconId(targetIconIds)) continue
            val d = hypot(marker.x - target.x, marker.y - target.y)
            if (d <= bestDist) {
                bestDist = d
                best = marker
            }
        }
        return best
    }

    private fun extractEntriesArray(root: JsonElement): JsonArray? = when (root) {
        is JsonArray -> root
        is JsonObject -> {
            if ("schemaVersion" in root) {
                null
            } else {
                listOf("markers", "data", "collected", "list")
                    .firstNotNullOfOrNull { key -> root[key] as? JsonArray }
            }
        }
        else -> null
    }

    private fun looksLikeAppsampleArray(array: JsonArray): Boolean {
        if (array.isEmpty()) return false
        val inspectLimit = minOf(array.size, 10)
        for (i in 0 until inspectLimit) {
            val obj = array[i] as? JsonObject ?: continue
            val hasCoords = obj.doubleField("lng") != null && obj.doubleField("lat") != null
            val hasAppsampleKeys = "label_id" in obj || "label_name" in obj ||
                "map_id" in obj || "mid" in obj || "type" in obj
            if (hasCoords && hasAppsampleKeys) return true
        }
        return false
    }

    private fun resolveLabelId(rawLabelId: Int?, rawType: String?, normalizedName: String): Int? {
        if (rawLabelId != null && rawLabelId > 0) return rawLabelId
        if (!rawType.isNullOrBlank()) {
            val trimmed = rawType.trim().lowercase(Locale.ROOT)
            val parsed = if (trimmed.startsWith("o")) trimmed.drop(1).toIntOrNull() else trimmed.toIntOrNull()
            if (parsed != null && parsed > 0) return parsed
        }
        if (normalizedName.isNotEmpty()) {
            labelNameToIdFallback[normalizedName]?.let { return it }
        }
        return null
    }

    private fun normalizeLabelName(raw: String): String =
        raw.replace('\u00A0', ' ')
            .trim()
            .replace(Regex("\\s+"), " ")
            .lowercase(Locale.ROOT)

    private fun JsonObject.doubleField(key: String): Double? {
        val prim = this[key] as? JsonPrimitive ?: return null
        return prim.doubleOrNull ?: prim.contentOrNull?.trim()?.toDoubleOrNull()
    }

    private fun JsonObject.intField(key: String): Int? {
        val prim = this[key] as? JsonPrimitive ?: return null
        return prim.intOrNull ?: prim.contentOrNull?.trim()?.toIntOrNull()
    }

    private fun JsonObject.stringField(key: String): String? {
        val prim = this[key] as? JsonPrimitive ?: return null
        return prim.contentOrNull
    }
}
