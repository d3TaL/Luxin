package io.github.d3tal.luxin.data

import io.github.d3tal.luxin.data.db.FilterPresetEntity
import io.github.d3tal.luxin.data.db.LuxinMigrations
import io.github.d3tal.luxin.data.filters.BroadFilterCatalog
import io.github.d3tal.luxin.ui.progress.CountPair
import io.github.d3tal.luxin.ui.progress.ProgressStatsCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

class BroadFilterAndCacheTest {

    private fun loadBundledBroadCatalog(): BroadFilterCatalog {
        val file = locateAsset("map_icons/broad_filter_catalog.json")
        return BroadFilterCatalog.parse(file.readText(Charsets.UTF_8))
    }

    private fun locateAsset(relativePath: String): File {
        val candidates = listOf(
            File("src/main/assets/$relativePath"),
            File("app/src/main/assets/$relativePath")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate asset $relativePath from ${File(".").absolutePath}")
    }

    @Test
    fun `bundled broad_filter_catalog has valid groups, children, all 7 fairy types, all 8 oculi, and existing icon PNGs`() {
        val catalog = loadBundledBroadCatalog()
        assertTrue(catalog.groups.size >= 10)
        assertTrue(catalog.filters.size >= 50)

        val iconsDir = locateAsset("map_icons/icons/o77.png").parentFile!!
        val availableIcons = iconsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".png") }
            ?.mapTo(HashSet()) { it.name.removeSuffix(".png") }
            .orEmpty()

        for (def in catalog.filters) {
            assertTrue("Unknown group '${def.group}' on ${def.key}", def.group in catalog.groupsByKey)
            assertTrue("Blank RU title on ${def.key}", def.titleRu.isNotBlank())
            assertTrue("Missing icon PNG '${def.iconKey}.png' for ${def.key}", def.iconKey in availableIcons)
            for (child in def.children) {
                assertTrue("Unknown child '$child' on ${def.key}", child in catalog.filtersByKey)
            }
        }

        // Verify separated fairy types under seelie_all
        val seelieAll = catalog.filtersByKey["seelie_all"]
        assertNotNull(seelieAll)
        assertEquals(
            setOf("seelie", "seelie_court", "electro_seelie", "warming_seelie", "monetoo", "frost_sprite", "hydro_eidolon"),
            seelieAll!!.children.toSet()
        )

        // Verify all 8 oculi including Lunoculus & Cryoculus under oculi_all
        val oculiAll = catalog.filtersByKey["oculi_all"]
        assertNotNull(oculiAll)
        assertTrue("lunoculus" in oculiAll!!.children)
        assertTrue("cryoculus" in oculiAll.children)
        assertEquals(8, oculiAll.children.size)
    }

    @Test
    fun `BroadFilterCatalog binds puzzles automatically including future regional mechanics while excluding non-puzzles`() {
        val catalog = loadBundledBroadCatalog()
        val items = listOf(
            // Puzzles (must match puzzles_all)
            KongyingItem(id = 1L, name = "点亮火炬", areaId = 6L, iconId = 550L, typeIdList = listOf(11L)),
            KongyingItem(id = 2L, name = "「臻冰造物」", areaId = 58L, iconId = 164L, typeIdList = listOf(11L)),
            KongyingItem(id = 3L, name = "月矩力", areaId = 51L, iconId = 1149L, typeIdList = listOf(11L)),
            KongyingItem(id = 4L, name = "未来新版本谜题机关", areaId = 99L, iconId = 9999L, typeIdList = listOf(11L)),
            // Non-puzzles inside typeId=11 (must NOT leak into puzzles_all)
            KongyingItem(id = 10L, name = "直接开启", areaId = 6L, iconId = 7L, typeIdList = listOf(11L)),
            KongyingItem(id = 11L, name = "击败魔物", areaId = 6L, iconId = 9L, typeIdList = listOf(11L)),
            KongyingItem(id = 12L, name = "限时挑战", areaId = 6L, iconId = 10L, typeIdList = listOf(11L)),
            KongyingItem(id = 13L, name = "挖掘出现", areaId = 6L, iconId = 24L, typeIdList = listOf(11L)),
            KongyingItem(id = 14L, name = "仙灵", areaId = 6L, iconId = 13L, typeIdList = listOf(11L)),
            KongyingItem(id = 15L, name = "雷灵", areaId = 12L, iconId = 180L, typeIdList = listOf(11L)),
            KongyingItem(id = 16L, name = "霜精", areaId = 58L, iconId = 1356L, typeIdList = listOf(11L)),
            KongyingItem(id = 17L, name = "不计数", areaId = 6L, iconId = 809L, typeIdList = listOf(11L)),
            KongyingItem(id = 18L, name = "蒙德地灵龛", areaId = 6L, iconId = 1243L, typeIdList = listOf(2L, 11L)),
            KongyingItem(id = 19L, name = "月灵龛", areaId = 56L, iconId = 282L, typeIdList = listOf(2L, 11L)),
            KongyingItem(id = 23L, name = "对话事件", areaId = 58L, iconId = 1148L, typeIdList = listOf(11L)),
            // Chests & chest helper tag
            KongyingItem(id = 20L, name = "普通的宝箱", areaId = 6L, iconId = 6L, typeIdList = listOf(10L)),
            KongyingItem(id = 21L, name = "华丽的宝箱", areaId = 6L, iconId = 14L, typeIdList = listOf(10L)),
            KongyingItem(id = 22L, name = "宝箱相关", areaId = 6L, iconId = 456L, typeIdList = listOf(10L)),
            // Oculi
            KongyingItem(id = 30L, name = "散失的月神瞳", areaId = 51L, iconId = 1167L, typeIdList = listOf(2L)),
            KongyingItem(id = 31L, name = "散失的冰神瞳", areaId = 58L, iconId = 153L, typeIdList = listOf(2L))
        )

        val index = catalog.bindToItems(items)

        assertEquals(setOf(1L, 2L, 3L, 4L), index.itemIdsFor("puzzles_all"))
        assertEquals(setOf(11L), index.itemIdsFor("combat_chest"))
        assertEquals(setOf(12L), index.itemIdsFor("time_trial"))
        assertEquals(setOf(13L), index.itemIdsFor("buried"))
        assertEquals(setOf(14L), index.itemIdsFor("seelie"))
        assertEquals(setOf(15L), index.itemIdsFor("electro_seelie"))
        assertEquals(setOf(16L), index.itemIdsFor("frost_sprite"))
        assertEquals(setOf(14L, 15L, 16L), index.itemIdsFor("seelie_all"))
        assertEquals(setOf(18L, 19L), index.itemIdsFor("shrine_of_depths"))
        assertEquals(setOf(23L), index.itemIdsFor("dialogue_event"))
        assertEquals("quests", catalog.filtersByKey["dialogue_event"]?.group)
        assertEquals(setOf(20L, 21L), index.itemIdsFor("chests_all"))
        assertFalse("宝箱相关 must not be included in chests_all", 22L in index.itemIdsFor("chests_all"))
        assertEquals(setOf(30L, 31L), index.itemIdsFor("oculi_all"))
    }

    @Test
    fun `BroadFilterIndex toggleFilterKey handles parent expansion and child collapse cleanly`() {
        val catalog = loadBundledBroadCatalog()
        val index = catalog.bindToItems(emptyList())

        // Turn on parent
        val s1 = index.toggleFilterKey(emptySet(), "seelie_all")
        assertEquals(setOf("seelie_all"), s1)
        assertTrue(index.isFilterEffectiveEnabled("seelie", s1))
        assertTrue(index.isFilterEffectiveEnabled("frost_sprite", s1))

        // Uncheck one child -> expands parent into remaining 6 children
        val s2 = index.toggleFilterKey(s1, "electro_seelie")
        assertFalse("seelie_all" in s2)
        assertFalse("electro_seelie" in s2)
        assertEquals(6, s2.size)
        assertTrue("monetoo" in s2)
        assertTrue("frost_sprite" in s2)

        // Re-check the last missing child -> collapses back into parent
        val s3 = index.toggleFilterKey(s2, "electro_seelie")
        assertEquals(setOf("seelie_all"), s3)

        // Toggle parent off -> empty
        val s4 = index.toggleFilterKey(s3, "seelie_all")
        assertTrue(s4.isEmpty())
    }

    @Test
    fun `OverlayDataSnapshot combines activeBroadFilterKeys and preset filterKeys and ProgressStats counts once`() {
        val catalog = loadBundledBroadCatalog()
        val items = listOf(
            KongyingItem(id = 1L, name = "普通的宝箱", areaId = 6L, iconId = 6L, typeIdList = listOf(10L)),
            KongyingItem(id = 2L, name = "点亮火炬", areaId = 6L, iconId = 550L, typeIdList = listOf(11L)),
            KongyingItem(id = 3L, name = "元素方碑", areaId = 6L, iconId = 549L, typeIdList = listOf(11L))
        )
        val index = catalog.bindToItems(items)

        val emptySnap = OverlayDataSnapshot(broadFilterIndex = index)
        assertNull(emptySnap.activeAllowedItemIds)

        val broadSnap = OverlayDataSnapshot(
            activeBroadFilterKeys = setOf("puzzles_all"),
            broadFilterIndex = index
        )
        assertEquals(setOf(2L, 3L), broadSnap.activeAllowedItemIds)

        val preset = FilterPresetSummary(
            id = 10L,
            name = "Сундуки + Загадки",
            enabled = true,
            sortOrder = 0,
            itemIds = emptySet(),
            filterKeys = setOf("chests_all", "puzzles_all")
        )
        val presetSnap = OverlayDataSnapshot(presets = listOf(preset), broadFilterIndex = index)
        assertEquals(setOf(1L, 2L, 3L), presetSnap.activeAllowedItemIds)

        // Multi-item marker having BOTH 2L and 3L (both puzzles_all) + 1L (chests_all) must count ONCE per filter!
        val markers = listOf(
            LocalMarkerRecord(
                id = 100L, title = "m1", x = 0.0, y = 0.0,
                itemId = 1L, iconId = 6L, areaId = 6L, space = "twt702",
                isUnderground = false, levels = emptyList(),
                extraItemIds = listOf(2L, 3L)
            )
        )
        val summary = ProgressStatsCalculator.compute(
            markers = markers,
            areas = listOf(KongyingArea(id = 6L, name = "蒙德", parentId = -1L)),
            items = items,
            presets = listOf(preset),
            collectedIds = setOf(100L),
            hiddenIds = emptySet(),
            originCounts = emptyMap(),
            manualOverrides = emptyMap(),
            ruCatalog = RuLocalizationCatalog.EMPTY,
            iconCatalog = MapIconCatalog.EMPTY,
            broadFilterIndex = index
        )

        assertEquals(CountPair(1, 1), summary.broadFilterCounts["puzzles_all"])
        assertEquals(CountPair(1, 1), summary.broadFilterCounts["chests_all"])
        assertEquals(CountPair(1, 1), summary.presetCounts[10L])
    }

    @Test
    fun `LocalizedNameResolver resolves secondary puzzle mechanic and ignores Kongying service tags`() {
        val itemsById = mapOf(
            1L to KongyingItem(id = 1L, name = "精致的宝箱", areaId = 6L, iconId = 8L),
            2L to KongyingItem(id = 2L, name = "点亮火炬", areaId = 6L, iconId = 550L),
            3L to KongyingItem(id = 3L, name = "宝箱相关", areaId = 6L, iconId = 456L),
            4L to KongyingItem(id = 4L, name = "不计数", areaId = 6L, iconId = 809L)
        )
        val ruCatalog = RuLocalizationCatalog(
            chsToRu = mapOf(
                "精致的宝箱" to "Богатый сундук",
                "点亮火炬" to "Зажечь факелы",
                "宝箱相关" to "Связано с сундуком"
            ),
            areasById = emptyMap(),
            itemTypesById = emptyMap()
        )
        val rec = LocalMarkerRecord(
            id = 55L, title = "精致的宝箱", x = 0.0, y = 0.0,
            itemId = 1L, iconId = 8L, areaId = 6L, space = "twt702",
            isUnderground = false, levels = emptyList(),
            extraItemIds = listOf(3L, 2L, 4L)
        )
        val secondary = LocalizedNameResolver.resolveMarkerSecondaryLabels(
            record = rec,
            itemLookup = { itemsById[it] },
            manualOverrides = emptyMap(),
            ruCatalog = ruCatalog
        )
        assertEquals(listOf("Зажечь факелы"), secondary)
    }

    @Test
    fun `KongyingCacheStorage verifies MD5, prunes stale chunks, and loads strictly from manifest`() {
        val tmpDir = Files.createTempDirectory("luxin_cache_test").toFile()
        try {
            val activeBytes = gzip("[]".toByteArray(Charsets.UTF_8))
            val activeMd5 = KongyingCacheStorage.md5Hex(activeBytes)
            val staleBytes = gzip("[1]".toByteArray(Charsets.UTF_8))
            val staleMd5 = KongyingCacheStorage.md5Hex(staleBytes)

            KongyingCacheStorage.writeBytesAtomically(tmpDir, KongyingCacheStorage.markerChunkFileName(activeMd5), activeBytes)
            KongyingCacheStorage.writeBytesAtomically(tmpDir, KongyingCacheStorage.markerChunkFileName(staleMd5), staleBytes)
            File(tmpDir, "markers_leftover.bin.tmp").writeText("partial")

            // Valid chunk passes verification
            assertNotNull(
                KongyingCacheStorage.readVerifiedChunk(tmpDir, KongyingCacheStorage.markerChunkFileName(activeMd5), activeMd5)
            )

            // Corrupt chunk is rejected and deleted
            File(tmpDir, "markers_deadbeef.bin").writeText("not-gzip")
            assertNull(KongyingCacheStorage.readVerifiedChunk(tmpDir, "markers_deadbeef.bin", "deadbeef"))
            assertFalse(File(tmpDir, "markers_deadbeef.bin").exists())

            // Save manifest pointing ONLY to activeMd5
            KongyingCacheStorage.saveManifestAtomically(
                tmpDir,
                KongyingCacheManifest(
                    syncedAtMs = 12345L,
                    itemMd5s = emptyList(),
                    markerMd5s = listOf(activeMd5),
                    areaCount = 1,
                    itemCount = 1,
                    markerCount = 0
                )
            )

            // Before pruning, resolveMarkerFilesToLoad must ALREADY ignore staleMd5
            val resolved = KongyingCacheStorage.resolveMarkerFilesToLoad(tmpDir)
            assertEquals(1, resolved.size)
            assertEquals(activeMd5, resolved[0].second)

            // Pruning removes stale chunk + tmp file and keeps active chunk + manifest
            val deleted = KongyingCacheStorage.pruneObsoleteChunks(tmpDir, emptySet(), setOf(activeMd5))
            assertEquals(2, deleted)
            assertTrue(File(tmpDir, KongyingCacheStorage.markerChunkFileName(activeMd5)).isFile)
            assertTrue(File(tmpDir, KongyingCacheStorage.MANIFEST_FILE_NAME).isFile)
            assertFalse(File(tmpDir, KongyingCacheStorage.markerChunkFileName(staleMd5)).exists())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `KongyingCacheStorage parses area spaces from bundled kongying_webapp json`() {
        val webappFile = locateAsset("kongying_webapp.json")
        val spaces = KongyingCacheStorage.parseWebappAreaSpaces(webappFile.readText(Charsets.UTF_8))
        assertEquals("twt702", spaces["A:MD:MENGDE"])
        assertEquals("kzsd2", spaces["A:MD:SHENDIAN"])
        assertEquals("cyjy", spaces["A:LY:CENGYAN_UG"])
        assertEquals("yxg", spaces["A:DQ:YUANXIAGONG"])
        assertEquals("moon2", spaces["A:NDKL:SY"])
        assertEquals("twt702", spaces["A:ZD:ZHIDONG1"])
    }

    @Test
    fun `Luxin backup round-trips preset filterKeys and activeBroadFilters and migration 3 to 4 SQL is valid`() {
        val raw = ProgressImportExport.encodeLuxinBackup(
            progress = emptyList(),
            hiddenMarkers = emptyList(),
            presets = listOf(FilterPresetEntity(id = 7L, name = "Загадки", enabled = true, sortOrder = 0) to listOf(10L)),
            localizedNames = emptyList(),
            nowMs = 5000L,
            presetFilterKeysByPresetId = mapOf(7L to listOf("puzzles_all", "seelie")),
            activeBroadFilters = listOf("puzzles_all", "electro_seelie")
        )
        val parsed = ProgressImportExport.parseImportJson(raw)
        assertEquals(DetectedImportFormat.LUXIN_BACKUP, parsed.format)
        assertEquals(0, parsed.skippedFieldsCount)
        assertEquals(listOf("electro_seelie", "puzzles_all"), parsed.activeBroadFilters)
        assertEquals(1, parsed.presets.size)
        assertEquals(listOf("puzzles_all", "seelie"), parsed.presets[0].filterKeys)
        assertEquals(listOf(10L), parsed.presets[0].itemIds)

        assertEquals(3, LuxinMigrations.MIGRATION_3_4.startVersion)
        assertEquals(4, LuxinMigrations.MIGRATION_3_4.endVersion)
        assertEquals(4, LuxinMigrations.MIGRATION_3_4_STATEMENTS.size)
        assertTrue(LuxinMigrations.MIGRATION_3_4_STATEMENTS[0].contains("filter_preset_keys"))
        assertTrue(LuxinMigrations.MIGRATION_3_4_STATEMENTS[3].contains("active_broad_filters"))
    }

    private fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }
}
