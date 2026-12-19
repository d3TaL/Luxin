package io.github.d3tal.luxin.ui

import io.github.d3tal.luxin.data.LocalMarkerRecord
import io.github.d3tal.luxin.data.RuLocalizationCatalog
import io.github.d3tal.luxin.data.db.ProgressOrigins
import io.github.d3tal.luxin.ui.map.CollectedFilter
import io.github.d3tal.luxin.ui.map.KongyingLayerCatalog
import io.github.d3tal.luxin.ui.map.KongyingMapSpace
import io.github.d3tal.luxin.ui.map.KongyingMapSpaces
import io.github.d3tal.luxin.ui.map.MapLayerMode
import io.github.d3tal.luxin.ui.map.MapMarkerFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.floor

/** Stage 6A.2: MapCompose tile/coordinate alignment, layer catalog parsing and marker filtering. */
class MapCoreTest {

    @Test
    fun `twt702 aligns negative offset to z10 tile boundary and matches Stormterror Lair at z13 and z10`() {
        val twt = KongyingMapSpaces.TEYVAT
        assertEquals(0, twt.paddedOffsetX % KongyingMapSpace.MIN_ZOOM_TILE_SPAN)
        assertEquals(0, twt.paddedOffsetY % KongyingMapSpace.MIN_ZOOM_TILE_SPAN)
        assertEquals(-18432, twt.paddedOffsetX)
        assertEquals(-10240, twt.paddedOffsetY)
        assertEquals(31394, twt.fullWidth)
        assertEquals(26624, twt.fullHeight)

        // Verified marker id=1 (Stormterror's Lair Anemoculus): (350.2, -4369.8)
        val mx = 350.2
        val my = -4369.8
        val mosaicX = twt.markerToMosaicX(mx)
        val mosaicY = twt.markerToMosaicY(my)

        // z = 13 (zoomLvl = 3): tile (15, 10), in-tile px ~(78.2, 39.2)
        val col13 = floor(mosaicX / 256.0).toInt()
        val row13 = floor(mosaicY / 256.0).toInt()
        val coord13 = twt.tileToKongying(zoomLvl = 3, col = col13, row = row13)
        assertEquals(13, coord13.z)
        assertEquals(15, coord13.x)
        assertEquals(10, coord13.y)
        assertEquals(78.2, mosaicX - col13 * 256.0, 0.2)
        assertEquals(39.2, mosaicY - row13 * 256.0, 0.2)
        assertEquals("https://assets.yuanshen.site/tiles_twt702/13/15_10.png", twt.tileUrl(coord13))

        // z = 10 (zoomLvl = 0): tile (1, 1), in-tile px ~(233.8, 68.9)
        val col10 = floor(mosaicX / 2048.0).toInt()
        val row10 = floor(mosaicY / 2048.0).toInt()
        val coord10 = twt.tileToKongying(zoomLvl = 0, col = col10, row = row10)
        assertEquals(10, coord10.z)
        assertEquals(1, coord10.x)
        assertEquals(1, coord10.y)
        assertEquals(233.8, (mosaicX - col10 * 2048.0) / 8.0, 0.2)
        assertEquals(68.9, (mosaicY - row10 * 2048.0) / 8.0, 0.2)
    }

    @Test
    fun `normalized coordinate round-trip is exact for all spaces`() {
        for (sp in KongyingMapSpaces.ALL) {
            val nx = sp.markerToNormalizedX(sp.defaultCenterX)
            val ny = sp.markerToNormalizedY(sp.defaultCenterY)
            assertEquals(sp.code, sp.defaultCenterX, sp.normalizedToMarkerX(nx), 1e-6)
            assertEquals(sp.code, sp.defaultCenterY, sp.normalizedToMarkerY(ny), 1e-6)
            assertEquals(sp.code, 0, sp.paddedOffsetX % KongyingMapSpace.MIN_ZOOM_TILE_SPAN)
            assertEquals(sp.code, 0, sp.paddedOffsetY % KongyingMapSpace.MIN_ZOOM_TILE_SPAN)
        }
    }

    @Test
    fun `layer catalog resolves extend spaces, templates, skips tile role and placeholders`() {
        val sample = """
            {
              "tiles": {
                "base": { "code": "twt702" },
                "A:ZD:ZHIDONG1": { "extend": "base" },
                "A:MD:SHENDIAN": { "code": "kzsd2" }
              },
              "plugins": {
                "A:ZD:ZHIDONG1": {
                  "overlay": true,
                  "overlayConfig": {
                    "urlTemplate": "https://tiles.yuanshen.site/d/underground/7.0/{{chunkValue}}.png",
                    "overlays": [
                      {
                        "label": "TilePatch",
                        "value": "PATCH",
                        "role": "tile",
                        "children": [
                          { "label": "P1", "value": "P1", "bounds": [[0,0],[10,10]], "url": "https://example.com/p.png" }
                        ]
                      },
                      {
                        "label": "古老废弃车站",
                        "value": "OLD_STATION",
                        "children": [
                          {
                            "label": "古老废弃车站",
                            "value": "OLD_STATION_L1",
                            "chunks": [
                              { "value": "UI_Map_1001", "bounds": [[-100, -200], [100, 200]] },
                              { "value": "PH", "url": "https://tiles.yuanshen.site/d/underground/0.0/Placeholder.png", "bounds": [[0,0],[10,10]] }
                            ]
                          }
                        ]
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        val catalog = KongyingLayerCatalog.parseWebappJson(sample)
        val twtGroups = catalog.groupsForSpace("twt702")
        assertEquals(1, twtGroups.size)
        val group = twtGroups[0]
        assertEquals("OLD_STATION", group.id)
        assertEquals(1, group.levels.size)
        val level = group.levels[0]
        assertEquals("OLD_STATION_L1", level.id)
        assertEquals(1, level.chunks.size)
        assertEquals("https://tiles.yuanshen.site/d/underground/7.0/UI_Map_1001.png", level.chunks[0].url)
        assertEquals(200.0, level.chunks[0].bounds.width, 1e-6)
        assertEquals("古老废弃车站", catalog.levelLabel("OLD_STATION_L1", RuLocalizationCatalog.EMPTY))

        assertEquals(1, catalog.groupsNear("twt702", 0.0, 0.0, radius = 500.0).size)
        assertEquals(0, catalog.groupsNear("twt702", 5000.0, 5000.0, radius = 500.0).size)
    }

    @Test
    fun `bundled webapp json groups and levels all resolve to Russian without CJK`() {
        fun asset(rel: String): File = listOf(
            File("src/main/assets/$rel"),
            File("app/src/main/assets/$rel")
        ).first { it.isFile }

        val webapp = KongyingLayerCatalog.parseWebappJson(asset("kongying_webapp.json").readText(Charsets.UTF_8))
        val ru = RuLocalizationCatalog.parse(asset("map_icons/kongying_ru_names.json").readText(Charsets.UTF_8))
        val cjk = Regex("[\\u4e00-\\u9fff]")

        var groupCount = 0
        var levelCount = 0
        for ((space, groups) in webapp.groupsBySpace) {
            for (group in groups) {
                groupCount++
                val gLabel = webapp.groupLabel(group, ru)
                assertFalse("Untranslated group $space:${group.id} -> $gLabel", cjk.containsMatchIn(gLabel))
                for (level in group.levels) {
                    levelCount++
                    val lLabel = webapp.levelLabel(group, level, ru, stripGroupPrefix = true)
                    assertFalse("Untranslated level $space:${group.id}:${level.id} -> $lLabel", cjk.containsMatchIn(lLabel))
                    assertTrue("Empty level label for $space:${group.id}:${level.id}", lLabel.isNotBlank())
                }
            }
        }
        assertTrue("Expected > 100 groups, got $groupCount", groupCount > 100)
        assertTrue("Expected > 300 levels, got $levelCount", levelCount > 300)
        assertEquals("Морозная Луна", KongyingMapSpaces.findByCode("moon2")?.displayName)
    }

    @Test
    fun `MapMarkerFilter handles all four CollectedFilter modes, presets, hidden and layers`() {
        val mUncollected = marker(1L, itemId = 10L)
        val mManual = marker(2L, itemId = 10L)
        val mImported = marker(3L, itemId = 10L)
        val mHidden = marker(4L, itemId = 10L)
        val mOtherItem = marker(5L, itemId = 20L)
        val mUnderground = marker(6L, itemId = 10L, isUnderground = true, levels = listOf("LVL_A"))
        val all = listOf(mUncollected, mManual, mImported, mHidden, mOtherItem, mUnderground)

        val collected = setOf(2L, 3L)
        val hidden = setOf(4L)
        val origins = mapOf(2L to ProgressOrigins.MANUAL, 3L to ProgressOrigins.IMPORT_APPSAMPLE)

        fun run(filter: CollectedFilter, allowed: Set<Long>? = setOf(10L), layer: MapLayerMode = MapLayerMode.All) =
            MapMarkerFilter.filter(all, 0.0, 0.0, allowed, collected, hidden, origins, filter, layer)

        assertEquals(setOf(1L, 6L), run(CollectedFilter.UNCOLLECTED).markers.mapTo(HashSet()) { it.record.id })
        assertEquals(setOf(1L, 2L, 3L, 6L), run(CollectedFilter.ALL).markers.mapTo(HashSet()) { it.record.id })
        assertEquals(setOf(2L, 3L), run(CollectedFilter.COLLECTED).markers.mapTo(HashSet()) { it.record.id })

        val importedRes = run(CollectedFilter.IMPORTED)
        assertEquals(listOf(3L), importedRes.markers.map { it.record.id })
        assertTrue(importedRes.markers[0].isImported)
        assertEquals(ProgressOrigins.IMPORT_APPSAMPLE, importedRes.markers[0].origin)

        // Null allowedItemIds includes item 20
        assertTrue(run(CollectedFilter.ALL, allowed = null).markers.any { it.record.id == 5L })

        // Surface vs specific underground level highlighting
        val surfaceRes = run(CollectedFilter.ALL, layer = MapLayerMode.Surface).markers.associateBy { it.record.id }
        assertTrue(surfaceRes[1L]!!.isOnSelectedLayer)
        assertFalse(surfaceRes[6L]!!.isOnSelectedLayer)

        val lvlRes = run(CollectedFilter.ALL, layer = MapLayerMode.Level("LVL_A")).markers.associateBy { it.record.id }
        assertFalse(lvlRes[1L]!!.isOnSelectedLayer)
        assertTrue(lvlRes[6L]!!.isOnSelectedLayer)
    }

    @Test
    fun `MapMarkerFilter caps output and prioritizes selected and active-layer uncollected markers`() {
        val farSelected = marker(99L, itemId = 10L, x = 9000.0, y = 9000.0)
        val nearSurface = marker(1L, itemId = 10L, x = 10.0, y = 10.0)
        val nearCollected = marker(2L, itemId = 10L, x = 5.0, y = 5.0)
        val res = MapMarkerFilter.filter(
            candidates = listOf(farSelected, nearSurface, nearCollected),
            centerX = 0.0,
            centerY = 0.0,
            allowedItemIds = null,
            collectedIds = setOf(2L),
            hiddenIds = emptySet(),
            markerOrigins = mapOf(2L to ProgressOrigins.MANUAL),
            collectedFilter = CollectedFilter.ALL,
            layerMode = MapLayerMode.Surface,
            selectedMarkerId = 99L,
            maxMarkers = 2
        )
        assertTrue(res.wasTruncated)
        assertEquals(3, res.totalMatching)
        assertEquals(listOf(99L, 1L), res.markers.map { it.record.id })
    }

    private fun marker(
        id: Long,
        itemId: Long,
        x: Double = 0.0,
        y: Double = 0.0,
        isUnderground: Boolean = false,
        levels: List<String> = emptyList()
    ) = LocalMarkerRecord(
        id = id,
        title = "m$id",
        x = x,
        y = y,
        itemId = itemId,
        iconId = 0L,
        areaId = 1L,
        space = "twt702",
        isUnderground = isUnderground,
        levels = levels
    )
}
