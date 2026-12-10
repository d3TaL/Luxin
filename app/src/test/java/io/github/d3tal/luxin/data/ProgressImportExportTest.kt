package io.github.d3tal.luxin.data

import io.github.d3tal.luxin.data.db.FilterPresetEntity
import io.github.d3tal.luxin.data.db.HiddenMarkerEntity
import io.github.d3tal.luxin.data.db.LocalizationSources
import io.github.d3tal.luxin.data.db.LocalizedEntityTypes
import io.github.d3tal.luxin.data.db.LocalizedNameEntity
import io.github.d3tal.luxin.data.db.MarkerSources
import io.github.d3tal.luxin.data.db.ProgressEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressImportExportTest {

    @Test
    fun `Luxin backup JSON round-trips progress, hidden markers, presets and manual names`() {
        val raw = ProgressImportExport.encodeLuxinBackup(
            progress = listOf(ProgressEntity(MarkerSources.KONGYING, 101L, 1_700_000_000_000L)),
            hiddenMarkers = listOf(HiddenMarkerEntity(MarkerSources.KONGYING, 202L, 1_700_000_001_000L)),
            presets = listOf(
                FilterPresetEntity(id = 1L, name = "Окулусы", enabled = true, sortOrder = 0) to listOf(6L, 7L)
            ),
            localizedNames = listOf(
                LocalizedNameEntity(
                    entityType = LocalizedEntityTypes.ITEM,
                    kongyingId = 6L,
                    locale = "ru",
                    name = "Анемокул (свой)",
                    source = LocalizationSources.MANUAL
                )
            ),
            nowMs = 1_700_000_002_000L
        )

        val parsed = ProgressImportExport.parseImportJson(raw, knownMarkerIds = setOf(101L, 202L))
        assertEquals(DetectedImportFormat.LUXIN_BACKUP, parsed.format)
        assertEquals(1, parsed.progress.size)
        assertEquals(101L, parsed.progress[0].markerId)
        assertEquals(1_700_000_000_000L, parsed.progress[0].collectedAt)
        assertEquals(1, parsed.hiddenMarkers.size)
        assertEquals(202L, parsed.hiddenMarkers[0].markerId)
        assertEquals(1, parsed.presets.size)
        assertEquals("Окулусы", parsed.presets[0].name)
        assertEquals(listOf(6L, 7L), parsed.presets[0].itemIds)
        assertEquals(1, parsed.localizedNames.size)
        assertEquals("Анемокул (свой)", parsed.localizedNames[0].name)
        assertEquals(0, parsed.unknownIdCount)
        assertEquals(0, parsed.skippedFieldsCount)
    }

    @Test
    fun `Kongying archive partial import parses Data_KYJG and Time_KYJG and reports unknown IDs and skipped fields`() {
        val kongyingJson = """
            {
              "Data_KYJG": [1, "2", 999999, -5, 1],
              "Time_KYJG": {
                "1": "2026/12/01 10:20:30"
              },
              "Preference": {
                "map.state.showZoneTag": true
              },
              "updated_at": 1700000000000
            }
        """.trimIndent()

        val parsed = ProgressImportExport.parseImportJson(
            rawJson = kongyingJson,
            knownMarkerIds = setOf(1L, 2L, 3L),
            nowMs = 5_000L
        )

        assertEquals(DetectedImportFormat.KONGYING_ARCHIVE, parsed.format)
        assertEquals(listOf(1L, 2L), parsed.progress.map { it.markerId })
        assertTrue("Timestamp from Time_KYJG should override fallback nowMs", parsed.progress[0].collectedAt > 1_700_000_000_000L)
        assertEquals(5_000L, parsed.progress[1].collectedAt)
        // 999999 (not in knownMarkerIds) + -5 (non-positive) = 2 unknown IDs; duplicate 1 deduplicated
        assertEquals(2, parsed.unknownIdCount)
        // Preference + updated_at = 2 skipped fields
        assertEquals(2, parsed.skippedFieldsCount)
        assertTrue(parsed.knownIdsChecked)
    }

    @Test
    fun `wrapped Kongying archive string is unwrapped and imported`() {
        val wrapped = """
            {
              "slotIndex": 1,
              "time": "2026-12-01",
              "archive": "{\"Data_KYJG\":[10,20],\"Preference\":{}}"
            }
        """.trimIndent()

        val parsed = ProgressImportExport.parseImportJson(wrapped, knownMarkerIds = emptySet())
        assertEquals(DetectedImportFormat.KONGYING_ARCHIVE, parsed.format)
        assertEquals(listOf(10L, 20L), parsed.progress.map { it.markerId })
        assertFalse(parsed.knownIdsChecked)
        // slotIndex + time (outer) + Preference (inner) = 3 skipped fields
        assertEquals(3, parsed.skippedFieldsCount)
    }

    @Test
    fun `OverlayDataSnapshot computes activeAllowedItemIds union or null when none enabled`() {
        val p1 = FilterPresetSummary(1L, "Окулусы", enabled = false, sortOrder = 0, itemIds = setOf(6L, 7L))
        val p2 = FilterPresetSummary(2L, "Сундуки", enabled = false, sortOrder = 1, itemIds = setOf(10L))

        assertNull(OverlayDataSnapshot(presets = listOf(p1, p2)).activeAllowedItemIds)

        val bothActive = OverlayDataSnapshot(
            presets = listOf(p1.copy(enabled = true), p2.copy(enabled = true))
        )
        assertEquals(setOf(6L, 7L, 10L), bothActive.activeAllowedItemIds)
    }
}
