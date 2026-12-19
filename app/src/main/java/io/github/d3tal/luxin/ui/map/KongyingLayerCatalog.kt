package io.github.d3tal.luxin.ui.map

import android.content.Context
import io.github.d3tal.luxin.data.RuLocalizationCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.util.Locale
import kotlin.math.hypot

data class LayerBounds(
    val minX: Double,
    val minY: Double,
    val maxX: Double,
    val maxY: Double
) {
    val width: Double get() = maxX - minX
    val height: Double get() = maxY - minY
    val centerX: Double get() = (minX + maxX) * 0.5
    val centerY: Double get() = (minY + maxY) * 0.5
    val isValid: Boolean get() = width > 0.0 && height > 0.0

    fun distanceTo(x: Double, y: Double): Double {
        val dx = when {
            x < minX -> minX - x
            x > maxX -> x - maxX
            else -> 0.0
        }
        val dy = when {
            y < minY -> minY - y
            y > maxY -> y - maxY
            else -> 0.0
        }
        return hypot(dx, dy)
    }

    fun intersects(otherMinX: Double, otherMinY: Double, otherMaxX: Double, otherMaxY: Double): Boolean =
        maxX >= otherMinX && minX <= otherMaxX && maxY >= otherMinY && minY <= otherMaxY
}

data class LayerOverlayChunk(
    val url: String,
    val bounds: LayerBounds
)

data class MapLayerLevel(
    val id: String,
    val label: String,
    val chunks: List<LayerOverlayChunk>,
    val bounds: LayerBounds?
)

data class MapLayerGroup(
    val areaCode: String,
    val space: String,
    val id: String,
    val label: String,
    val levels: List<MapLayerLevel>,
    val bounds: LayerBounds?
)

/**
 * Parsed Kongying underground/layered map definitions from `webapp.json`.
 * Groups belong to a single tile-set [MapLayerGroup.space] and hold one or more [MapLayerLevel]s
 * whose [MapLayerLevel.id] matches `LocalMarkerRecord.levels` (`region_levels`).
 */
class KongyingLayerCatalog(
    val groupsBySpace: Map<String, List<MapLayerGroup>>,
    val levelById: Map<String, MapLayerLevel>
) {
    fun groupsForSpace(space: String): List<MapLayerGroup> =
        groupsBySpace[space.lowercase(Locale.ROOT)].orEmpty()

    fun levelLabel(levelId: String, ruCatalog: RuLocalizationCatalog, space: String? = null): String {
        ruCatalog.lookupLayerLevel(space = space, levelId = levelId)?.let { return it }
        val raw = levelById[levelId]?.label ?: return levelId
        return ruCatalog.lookupChsToRu(raw) ?: raw
    }

    fun levelLabel(
        group: MapLayerGroup,
        level: MapLayerLevel,
        ruCatalog: RuLocalizationCatalog,
        stripGroupPrefix: Boolean = false
    ): String {
        val full = ruCatalog.lookupLayerLevel(
            space = group.space,
            levelId = level.id,
            groupId = group.id
        ) ?: ruCatalog.lookupChsToRu(level.label) ?: level.label

        if (!stripGroupPrefix) return full
        val gLabel = groupLabel(group, ruCatalog)
        val prefix = "$gLabel · "
        return if (full.startsWith(prefix) && full.length > prefix.length) {
            full.removePrefix(prefix)
        } else {
            full
        }
    }

    fun groupLabel(group: MapLayerGroup, ruCatalog: RuLocalizationCatalog): String =
        ruCatalog.lookupLayerGroup(group.space, group.id)
            ?: ruCatalog.lookupChsToRu(group.label)
            ?: group.label

    /**
     * Returns layer groups in [space] within [radius] Kongying units of `(x, y)`,
     * sorted by distance (closest first).
     */
    fun groupsNear(space: String, x: Double, y: Double, radius: Double = 2500.0): List<MapLayerGroup> {
        val groups = groupsForSpace(space)
        if (groups.isEmpty()) return emptyList()
        return groups.mapNotNull { g ->
            val b = g.bounds ?: return@mapNotNull null
            val d = b.distanceTo(x, y)
            if (d <= radius) g to d else null
        }.sortedBy { it.second }.map { it.first }
    }

    companion object {
        val EMPTY = KongyingLayerCatalog(emptyMap(), emptyMap())

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        fun parseWebappJson(rawJson: String): KongyingLayerCatalog {
            val root = json.parseToJsonElement(rawJson) as? JsonObject ?: return EMPTY
            val tilesObj = root["tiles"] as? JsonObject ?: JsonObject(emptyMap())
            val pluginsObj = root["plugins"] as? JsonObject ?: return EMPTY

            // Resolve areaCode -> tile-set code (following `extend` inheritance).
            fun resolveSpaceCode(key: String, depth: Int = 0): String? {
                if (depth > 8) return null
                val entry = tilesObj[key] as? JsonObject ?: return null
                val direct = (entry["code"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                if (direct != null) return direct.lowercase(Locale.ROOT)
                val parent = (entry["extend"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                return parent?.let { resolveSpaceCode(it, depth + 1) }
            }

            val areaToSpace = HashMap<String, String>(tilesObj.size)
            for (areaCode in tilesObj.keys) {
                resolveSpaceCode(areaCode)?.let { areaToSpace[areaCode] = it }
            }

            val groupsBySpace = HashMap<String, MutableList<MapLayerGroup>>()
            val levelById = HashMap<String, MapLayerLevel>()

            for ((areaCode, pluginElem) in pluginsObj) {
                val plugin = pluginElem as? JsonObject ?: continue
                if ((plugin["overlay"] as? JsonPrimitive)?.booleanOrNull != true) continue
                val overlayConfig = plugin["overlayConfig"] as? JsonObject ?: continue
                val configTemplate = overlayConfig.str("urlTemplate")
                val overlays = overlayConfig["overlays"] as? JsonArray ?: continue
                val space = areaToSpace[areaCode] ?: KongyingMapSpaces.TEYVAT.code

                for (groupElem in overlays) {
                    val gObj = groupElem as? JsonObject ?: continue
                    // Skip alternative base-map patches (`role: "tile"`).
                    if (gObj.str("role") == "tile") continue
                    val gValue = gObj.str("value") ?: continue
                    val gLabel = gObj.str("label") ?: gValue
                    val gUrl = gObj.str("url")
                    val gTemplate = gObj.str("urlTemplate") ?: configTemplate
                    val gBounds = parseBounds(gObj["bounds"])
                    val children = gObj["children"] as? JsonArray ?: continue

                    val levels = ArrayList<MapLayerLevel>(children.size)
                    for (itemElem in children) {
                        val iObj = itemElem as? JsonObject ?: continue
                        val iValue = iObj.str("value") ?: continue
                        val iLabel = iObj.str("label") ?: iValue
                        val iUrl = iObj.str("url") ?: gUrl
                        val iTemplate = iObj.str("urlTemplate") ?: gTemplate
                        val iBounds = parseBounds(iObj["bounds"]) ?: gBounds
                        val chunksArr = iObj["chunks"] as? JsonArray

                        val chunks = ArrayList<LayerOverlayChunk>()
                        if (chunksArr != null && chunksArr.isNotEmpty()) {
                            for (chunkElem in chunksArr) {
                                val cObj = chunkElem as? JsonObject ?: continue
                                val cValue = cObj.str("value").orEmpty()
                                val cLabel = cObj.str("label").orEmpty()
                                val cBounds = parseBounds(cObj["bounds"]) ?: iBounds ?: continue
                                if (!cBounds.isValid) continue
                                val rawUrl = cObj.str("url") ?: iUrl ?: resolveTemplate(
                                    template = iTemplate,
                                    groupLabel = gLabel,
                                    groupValue = gValue,
                                    itemLabel = iLabel,
                                    itemValue = iValue,
                                    chunkLabel = cLabel,
                                    chunkValue = cValue
                                ) ?: continue
                                if (isPlaceholderUrl(rawUrl)) continue
                                chunks.add(LayerOverlayChunk(url = rawUrl, bounds = cBounds))
                            }
                        } else if (iBounds != null && iBounds.isValid) {
                            val rawUrl = iUrl ?: resolveTemplate(
                                template = iTemplate,
                                groupLabel = gLabel,
                                groupValue = gValue,
                                itemLabel = iLabel,
                                itemValue = iValue,
                                chunkLabel = "",
                                chunkValue = ""
                            )
                            if (rawUrl != null && !isPlaceholderUrl(rawUrl)) {
                                chunks.add(LayerOverlayChunk(url = rawUrl, bounds = iBounds))
                            }
                        }

                        if (chunks.isEmpty()) continue
                        val merged = unionBounds(chunks.map { it.bounds })
                        val level = MapLayerLevel(
                            id = iValue,
                            label = iLabel,
                            chunks = chunks,
                            bounds = merged
                        )
                        levels.add(level)
                        levelById.putIfAbsent(iValue, level)
                    }

                    if (levels.isEmpty()) continue
                    val groupBounds = unionBounds(levels.mapNotNull { it.bounds })
                    val group = MapLayerGroup(
                        areaCode = areaCode,
                        space = space,
                        id = gValue,
                        label = gLabel,
                        levels = levels,
                        bounds = groupBounds
                    )
                    groupsBySpace.getOrPut(space) { ArrayList() }.add(group)
                }
            }

            return KongyingLayerCatalog(
                groupsBySpace = groupsBySpace,
                levelById = levelById
            )
        }

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

        private fun parseBounds(elem: Any?): LayerBounds? {
            val arr = elem as? JsonArray ?: return null
            if (arr.size != 2) return null
            val p0 = arr[0] as? JsonArray ?: return null
            val p1 = arr[1] as? JsonArray ?: return null
            if (p0.size < 2 || p1.size < 2) return null
            val x0 = (p0[0] as? JsonPrimitive)?.doubleOrNull ?: return null
            val y0 = (p0[1] as? JsonPrimitive)?.doubleOrNull ?: return null
            val x1 = (p1[0] as? JsonPrimitive)?.doubleOrNull ?: return null
            val y1 = (p1[1] as? JsonPrimitive)?.doubleOrNull ?: return null
            return LayerBounds(
                minX = minOf(x0, x1),
                minY = minOf(y0, y1),
                maxX = maxOf(x0, x1),
                maxY = maxOf(y0, y1)
            )
        }

        private fun unionBounds(list: List<LayerBounds>): LayerBounds? {
            if (list.isEmpty()) return null
            var minX = Double.POSITIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            for (b in list) {
                if (b.minX < minX) minX = b.minX
                if (b.minY < minY) minY = b.minY
                if (b.maxX > maxX) maxX = b.maxX
                if (b.maxY > maxY) maxY = b.maxY
            }
            return LayerBounds(minX, minY, maxX, maxY)
        }

        private fun isPlaceholderUrl(url: String): Boolean =
            url.contains("Placeholder.png", ignoreCase = true)

        private fun resolveTemplate(
            template: String?,
            groupLabel: String,
            groupValue: String,
            itemLabel: String,
            itemValue: String,
            chunkLabel: String,
            chunkValue: String
        ): String? {
            if (template.isNullOrBlank()) return null
            val resolved = template
                .replace("{{groupLabel}}", groupLabel)
                .replace("{{groupValue}}", groupValue)
                .replace("{{itemLabel}}", itemLabel)
                .replace("{{itemValue}}", itemValue)
                .replace("{{chunkLabel}}", chunkLabel)
                .replace("{{chunkValue}}", chunkValue)
            return if (resolved.contains("{{")) null else resolved
        }
    }
}

object KongyingLayerCatalogStore {
    private const val ASSET_NAME = "kongying_webapp.json"

    @Volatile
    private var cached: KongyingLayerCatalog? = null

    suspend fun load(context: Context): KongyingLayerCatalog {
        cached?.let { return it }
        return withContext(Dispatchers.IO) {
            cached?.let { return@withContext it }
            val parsed = runCatching {
                val raw = context.applicationContext.assets.open(ASSET_NAME)
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
                KongyingLayerCatalog.parseWebappJson(raw)
            }.getOrDefault(KongyingLayerCatalog.EMPTY)
            cached = parsed
            parsed
        }
    }
}
