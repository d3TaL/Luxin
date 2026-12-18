package io.github.d3tal.luxin.ui

import io.github.d3tal.luxin.data.BackupZipCodec
import io.github.d3tal.luxin.data.FilterPresetSummary
import io.github.d3tal.luxin.data.KongyingArea
import io.github.d3tal.luxin.data.KongyingItem
import io.github.d3tal.luxin.data.LocalMarkerRecord
import io.github.d3tal.luxin.data.MapIconCatalog
import io.github.d3tal.luxin.data.RuLocalizationCatalog
import io.github.d3tal.luxin.data.StarterPresetKind
import io.github.d3tal.luxin.data.db.ProgressOrigins
import io.github.d3tal.luxin.ui.progress.CountPair
import io.github.d3tal.luxin.ui.progress.ProgressStatsCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ProgressStatsAndBackupTest {

    @Test
    fun `BackupZipCodec round-trips UTF-8 JSON inside ZIP and detects plain JSON`() {
        val json = """{"schemaVersion":2,"note":"Анемокул"}"""
        val zipped = BackupZipCodec.encodeZip(json)
        assertTrue(BackupZipCodec.isZipBytes(zipped))
        assertEquals(json, BackupZipCodec.decodeImportBytes(zipped))

        val plain = json.toByteArray(Charsets.UTF_8)
        assertFalse(BackupZipCodec.isZipBytes(plain))
        assertEquals(json, BackupZipCodec.decodeImportBytes(plain))
    }

    @Test
    fun `BackupZipCodec prefers luxin-backup json over other json entries in archive`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("other.json"))
            z.write("""{"other":1}""".toByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry("nested/${BackupZipCodec.ENTRY_NAME}"))
            z.write("""{"primary":2}""".toByteArray())
            z.closeEntry()
        }
        assertEquals("""{"primary":2}""", BackupZipCodec.decodeImportBytes(out.toByteArray()))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `BackupZipCodec rejects ZIP without any json entry`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("readme.txt"))
            z.write("hello".toByteArray())
            z.closeEntry()
        }
        BackupZipCodec.decodeImportBytes(out.toByteArray())
    }

    @Test
    fun `ProgressStatsCalculator aggregates totals, presets without double-counting, and top-level regions`() {
        val areas = listOf(
            KongyingArea(id = 1L, name = "Mondstadt", parentId = -1L),
            KongyingArea(id = 10L, name = "Starfell Valley", parentId = 1L),
            KongyingArea(id = 2L, name = "Liyue", parentId = -1L)
        )
        val items = listOf(
            KongyingItem(id = 100L, name = "风神瞳", areaId = 10L, iconId = 4L),
            KongyingItem(id = 101L, name = "普通宝箱", areaId = 10L, iconId = 6L),
            KongyingItem(id = 200L, name = "岩神瞳", areaId = 2L, iconId = 114L)
        )
        val markers = listOf(
            // Collected Anemoculus in child area of Mondstadt
            marker(id = 1L, itemId = 100L, areaId = 10L),
            // Multi-item marker containing BOTH Anemoculus and Common Chest — preset must count it once!
            marker(id = 2L, itemId = 100L, extraItemIds = listOf(101L, 100L), areaId = 10L),
            // Hidden marker — must be excluded from all totals
            marker(id = 3L, itemId = 101L, areaId = 10L),
            // Uncollected Geoculus in Liyue
            marker(id = 4L, itemId = 200L, areaId = 2L)
        )
        val presets = listOf(
            FilterPresetSummary(id = 1L, name = "Окулусы", enabled = true, sortOrder = 0, itemIds = setOf(100L, 200L)),
            FilterPresetSummary(id = 2L, name = "Всё в Монде", enabled = false, sortOrder = 1, itemIds = setOf(100L, 101L))
        )

        val summary = ProgressStatsCalculator.compute(
            markers = markers,
            areas = areas,
            items = items,
            presets = presets,
            collectedIds = setOf(1L, 3L),
            hiddenIds = setOf(3L),
            originCounts = mapOf(
                ProgressOrigins.MANUAL to 1,
                ProgressOrigins.IMPORT_APPSAMPLE to 1
            ),
            manualOverrides = emptyMap(),
            ruCatalog = RuLocalizationCatalog.EMPTY,
            iconCatalog = MapIconCatalog.EMPTY
        )

        assertTrue(summary.isReady)
        assertEquals(3, summary.totalMarkers)
        assertEquals(1, summary.totalCollected)
        assertEquals(1, summary.importedCount)
        assertEquals(listOf(ProgressOrigins.IMPORT_APPSAMPLE to 1), summary.importOriginBreakdown)

        // Oculi preset: markers 1 (collected), 2 (not), 4 (not) => 1/3
        assertEquals(CountPair(1, 3), summary.presetCounts[1L])
        // Mond preset: markers 1 (collected), 2 (multi-item, counted ONCE!) => 1/2
        assertEquals(CountPair(1, 2), summary.presetCounts[2L])

        // Item counts
        assertEquals(CountPair(1, 2), summary.itemCounts[100L])
        assertEquals(CountPair(0, 1), summary.itemCounts[101L])
        assertEquals(CountPair(0, 1), summary.itemCounts[200L])

        // Regions rolled up to top-level parent, sorted by total desc
        assertEquals(2, summary.regions.size)
        assertEquals(1L, summary.regions[0].regionId)
        assertEquals(1, summary.regions[0].collected)
        assertEquals(2, summary.regions[0].total)
        assertEquals(2L, summary.regions[1].regionId)
        assertEquals(0, summary.regions[1].collected)
        assertEquals(1, summary.regions[1].total)
    }

    @Test
    fun `StarterPresetKind matches oculi, chests and teleports by iconId or Chinese name`() {
        val items = listOf(
            KongyingItem(id = 1L, name = "风神瞳", iconId = 4L),
            KongyingItem(id = 2L, name = "普通宝箱", iconId = 999L),
            KongyingItem(id = 3L, name = "传送锚点", iconId = 999L),
            KongyingItem(id = 4L, name = "七天神像", iconId = 2L),
            KongyingItem(id = 5L, name = "苹果", iconId = 500L)
        )
        assertEquals(listOf(1L), StarterPresetKind.OCULI.matchItemIds(items))
        assertEquals(listOf(2L), StarterPresetKind.CHESTS.matchItemIds(items))
        assertEquals(listOf(3L, 4L), StarterPresetKind.TELEPORTS.matchItemIds(items))
    }

    private fun marker(
        id: Long,
        itemId: Long,
        areaId: Long,
        extraItemIds: List<Long> = emptyList()
    ) = LocalMarkerRecord(
        id = id,
        title = "m$id",
        x = 0.0,
        y = 0.0,
        itemId = itemId,
        iconId = 0L,
        areaId = areaId,
        space = "twt702",
        isUnderground = false,
        levels = emptyList(),
        extraItemIds = extraItemIds
    )
}
