package io.github.d3tal.luxin.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.hypot

class AppsampleProgressImporterTest {

    private fun marker(
        id: Long,
        space: String,
        x: Double,
        y: Double,
        iconId: Long,
        itemId: Long = id,
        extraItemIds: List<Long> = emptyList(),
        extraIconIds: List<Long> = emptyList()
    ) = LocalMarkerRecord(
        id = id,
        title = "m$id",
        x = x,
        y = y,
        itemId = itemId,
        iconId = iconId,
        areaId = 1L,
        space = space,
        isUnderground = false,
        levels = emptyList(),
        extraItemIds = extraItemIds,
        extraIconIds = extraIconIds
    )

    @Test
    fun `coordinate transforms map Teyvat base, Inazuma zone, moon2 and kzsd2 into expected spaces`() {
        // Base Teyvat (Mondstadt Anemoculus)
        val base = AppsampleProgressImporter.transformToKongying(2, 0.43, 0.45)
        assertNotNull(base)
        assertEquals("twt702", base!!.space)

        // Inazuma zone (area_3): differs from base offset by ~2940 units in X
        val inazuma = AppsampleProgressImporter.transformToKongying(2, 0.48, -0.35)
        assertNotNull(inazuma)
        assertEquals("twt702", inazuma!!.space)
        assertTrue("Inazuma x should lie in positive Kongying Inazuma range, got ${inazuma.x}", inazuma.x in 3000.0..5000.0)
        assertTrue("Inazuma y should lie in positive Kongying Inazuma range, got ${inazuma.y}", inazuma.y in 4000.0..6000.0)

        // Silvermoon (map_id=40 -> moon2): verified Lunar Shrine as_id=99966 -> Kongying (7388.9, -4486.3)
        val moon = AppsampleProgressImporter.transformToKongying(40, 0.22133, 0.25016)
        assertNotNull(moon)
        assertEquals("moon2", moon!!.space)
        assertTrue("moon2 residual should be < 5 units", hypot(moon.x - 7388.9, moon.y - (-4486.3)) < 5.0)

        // Temple of Space (map_id=37 -> kzsd2)
        val kzsd = AppsampleProgressImporter.transformToKongying(37, 0.0, 0.0)
        assertNotNull(kzsd)
        assertEquals("kzsd2", kzsd!!.space)
        assertEquals(-667.008759, kzsd.x, 1e-3)
        assertEquals(-3087.293036, kzsd.y, 1e-3)

        // Enkanomiya (map_id=7 -> yxg): verified Seelie as_id=24722 -> Kongying (-1699.0, 2851.0)
        val yxg = AppsampleProgressImporter.transformToKongying(7, -0.54292, -0.08224)
        assertNotNull(yxg)
        assertEquals("yxg", yxg!!.space)
        assertTrue("yxg residual should be < 10 units", hypot(yxg.x - (-1699.0), yxg.y - 2851.0) < 10.0)

        // Unsupported map_id returns null
        assertNull(AppsampleProgressImporter.transformToKongying(99, -0.5, 0.0))
    }

    @Test
    fun `AppSample array auto-detects and matches exact categories, multi-item chests, shrines and tight fallbacks`() {
        val teyvatPt = AppsampleProgressImporter.transformToKongying(2, 0.45, 0.42)!!
        val chestPt = AppsampleProgressImporter.transformToKongying(2, 0.46, 0.42)!!
        val puzzlePt = AppsampleProgressImporter.transformToKongying(2, 0.47, 0.42)!!
        val moonShrinePt = AppsampleProgressImporter.transformToKongying(40, 0.22133, 0.25016)!!
        val kzsdPt = AppsampleProgressImporter.transformToKongying(37, 0.1, 0.05)!!
        val yxgPt = AppsampleProgressImporter.transformToKongying(7, -0.54292, -0.08224)!!
        val farOculusPt = AppsampleProgressImporter.transformToKongying(2, 0.49, 0.42)!!

        val lookup = InMemorySpatialLookup(
            listOf(
                // Exact Anemoculus (iconId=4)
                marker(id = 1001L, space = "twt702", x = teyvatPt.x + 12.0, y = teyvatPt.y - 8.0, iconId = 4L),
                // Multi-item chest: primary iconId=9 (Defeat Enemies), secondary extraIconId=8 (Exquisite Chest)
                marker(
                    id = 1002L,
                    space = "twt702",
                    x = chestPt.x + 10.0,
                    y = chestPt.y + 5.0,
                    iconId = 9L,
                    extraIconIds = listOf(8L)
                ),
                // Nearby chest for Pass 2 tight fallback (<= 45 units) of an unknown/puzzle label
                marker(id = 1003L, space = "twt702", x = puzzlePt.x + 20.0, y = puzzlePt.y, iconId = 6L),
                // Lunar Shrine on moon2 (iconId=282 in extraIconIds alongside Luxurious Chest 14)
                marker(
                    id = 2001L,
                    space = "moon2",
                    x = moonShrinePt.x + 1.5,
                    y = moonShrinePt.y - 1.0,
                    iconId = 14L,
                    extraIconIds = listOf(282L)
                ),
                // Mnemonic Cluster on kzsd2 (iconId=1286)
                marker(id = 3001L, space = "kzsd2", x = kzsdPt.x - 4.0, y = kzsdPt.y + 3.0, iconId = 1286L),
                // Enkanomiya Seelie on yxg (iconId=13)
                marker(id = 3501L, space = "yxg", x = yxgPt.x + 5.0, y = yxgPt.y - 3.0, iconId = 13L),
                // Common Chest sitting right on top of a missing Hydroculus: MUST NOT match Hydroculus via fallback!
                marker(id = 4001L, space = "twt702", x = farOculusPt.x + 3.0, y = farOculusPt.y, iconId = 6L)
            )
        )

        val appsampleJson = """
            [
              {"id": 1, "map_id": 2, "label_id": 5, "label_name": "Anemoculus", "lng": 0.45, "lat": 0.42},
              {"id": 2, "map_id": 2, "label_id": 44, "label_name": "Exquisite\u00A0Chest", "lng": 0.46, "lat": 0.42},
              {"id": 3, "map_id": 2, "label_id": 999, "label_name": "Some New Puzzle", "lng": 0.47, "lat": 0.42},
              {"id": 4, "map_id": 40, "label_id": 8, "label_name": "Mondstadt", "lng": 0.22133, "lat": 0.25016},
              {"id": 5, "map_id": 37, "label_id": 791, "label_name": "Mnemonic Cluster", "lng": 0.1, "lat": 0.05},
              {"id": 6, "map_id": 2, "label_id": 508, "label_name": "Hydroculus", "lng": 0.49, "lat": 0.42},
              {"id": 7, "map_id": 7, "label_id": 18, "label_name": "Seelie", "lng": -0.54292, "lat": -0.08224},
              {"id": 8, "map_id": 99, "label_id": 18, "label_name": "Seelie", "lng": -0.54, "lat": -0.08},
              {"id": 9, "map_id": 0, "label_id": 0, "label_name": null, "lng": 0.0, "lat": 0.0}
            ]
        """.trimIndent()

        val parsed = ProgressImportExport.parseImportJson(
            rawJson = appsampleJson,
            nowMs = 12_345L,
            spatialLookup = lookup
        )

        assertEquals(DetectedImportFormat.APPSAMPLE_COLLECTED, parsed.format)
        assertEquals(setOf(1001L, 1002L, 1003L, 2001L, 3001L, 3501L), parsed.progress.mapTo(HashSet()) { it.markerId })
        assertTrue(parsed.progress.all { it.collectedAt == 12_345L })
        assertTrue(parsed.progress.all { it.origin == "import_appsample" })

        val stats = parsed.externalStats
        assertNotNull(stats)
        assertEquals(9, stats!!.sourceTotal)
        assertEquals(5, stats.matchedExact)
        assertEquals(1, stats.matchedFallback)
        assertEquals(1, stats.unmatchedNoTransform)
        assertEquals(setOf(99), stats.unsupportedMapIds)
        assertEquals(1, stats.unmatchedNoNeighbor)
        assertEquals(1, stats.invalidEntries)
        assertEquals(3, parsed.unknownIdCount)

        val summary = ImportReport(
            format = parsed.format,
            mode = ImportMode.MERGE,
            importedProgressCount = 6,
            alreadyPresentCount = 0,
            unknownIdCount = parsed.unknownIdCount,
            skippedFieldsCount = parsed.skippedFieldsCount,
            knownIdsChecked = true,
            externalStats = stats
        ).toSummaryText()
        assertTrue(summary.contains("Карта AppSample"))
        assertTrue(summary.contains("сопоставлено 6 из 9"))
        assertTrue(summary.contains("map_id=99"))
    }

    @Test
    fun `wrapped AppSample object with type o694 enforces 1-to-1 matching`() {
        val pt = AppsampleProgressImporter.transformToKongying(40, 0.30, 0.10)!!
        val lookup = InMemorySpatialLookup(
            listOf(
                marker(id = 777L, space = "moon2", x = pt.x + 2.0, y = pt.y + 1.0, iconId = 1167L)
            )
        )
        val wrapped = """
            {
              "source": "appsample",
              "markers": [
                {"id": 10, "mid": 40, "type": "o694", "lng": 0.30, "lat": 0.10},
                {"id": 11, "mid": 40, "type": "o694", "lng": 0.3001, "lat": 0.1001}
              ]
            }
        """.trimIndent()

        val parsed = ProgressImportExport.parseImportJson(wrapped, spatialLookup = lookup)
        assertEquals(DetectedImportFormat.APPSAMPLE_COLLECTED, parsed.format)
        assertEquals(listOf(777L), parsed.progress.map { it.markerId })
        assertEquals(1, parsed.externalStats?.matchedExact)
        assertEquals(1, parsed.externalStats?.unmatchedNoNeighbor)
    }

    @Test
    fun `AppSample import fails with actionable message when Kongying marker store is empty`() {
        val sample = """[{"id":1,"map_id":2,"label_id":5,"label_name":"Anemoculus","lng":0.45,"lat":0.42}]"""
        try {
            ProgressImportExport.parseImportJson(sample, spatialLookup = InMemorySpatialLookup(emptyList()))
            fail("Expected IllegalStateException when Kongying marker store is empty")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("синхронизируйте базу Kongying"))
        }
    }

    @Test
    fun `plain numeric marker ID array still routes to MARKER_ID_LIST instead of AppSample`() {
        val parsed = ProgressImportExport.parseImportJson("[101, 102, \"103\"]", knownMarkerIds = setOf(101L, 102L))
        assertEquals(DetectedImportFormat.MARKER_ID_LIST, parsed.format)
        assertEquals(listOf(101L, 102L), parsed.progress.map { it.markerId })
        assertEquals(1, parsed.unknownIdCount)
    }

    @Test
    fun `LocalMarkerRecord helpers match both primary and extra itemIds and iconIds`() {
        val rec = marker(
            id = 1L,
            space = "twt702",
            x = 0.0,
            y = 0.0,
            iconId = 9L,
            itemId = 50L,
            extraItemIds = listOf(122L),
            extraIconIds = listOf(8L)
        )
        assertTrue(rec.hasAnyItemId(setOf(50L)))
        assertTrue(rec.hasAnyItemId(setOf(122L)))
        assertTrue(rec.hasAnyIconId(setOf(8L)))
        assertTrue(rec.hasAnyIconId(setOf(9L)))
    }

    @Test
    fun `KongyingSyncManager resolves moon2 kzsd2 and yxg spaces even when areaById cache is empty`() {
        val dtoMoon = KongyingMarkerDto(
            id = 1L,
            position = "7388.9,-4486.3",
            itemList = listOf(MarkerItemLink(itemId = 500L, iconId = 1167L))
        )
        val dtoKzsd = KongyingMarkerDto(
            id = 2L,
            position = "-667.0,-3087.3",
            itemList = listOf(MarkerItemLink(itemId = 501L, iconId = 1286L))
        )
        val dtoYxg = KongyingMarkerDto(
            id = 3L,
            position = "-1699.0,2851.0",
            itemList = listOf(MarkerItemLink(itemId = 502L, iconId = 13L))
        )
        val items = mapOf(
            500L to KongyingItem(id = 500L, areaId = 56L, iconId = 1167L),
            501L to KongyingItem(id = 501L, areaId = 55L, iconId = 1286L),
            502L to KongyingItem(id = 502L, areaId = 15L, iconId = 13L)
        )
        assertEquals("moon2", KongyingSyncManager.toLocalMarkerRecord(dtoMoon, items, emptyMap())?.space)
        assertEquals("kzsd2", KongyingSyncManager.toLocalMarkerRecord(dtoKzsd, items, emptyMap())?.space)
        assertEquals("yxg", KongyingSyncManager.toLocalMarkerRecord(dtoYxg, items, emptyMap())?.space)
    }
}
