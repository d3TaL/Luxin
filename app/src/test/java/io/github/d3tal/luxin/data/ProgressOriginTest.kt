package io.github.d3tal.luxin.data

import io.github.d3tal.luxin.data.db.HiddenMarkerEntity
import io.github.d3tal.luxin.data.db.LuxinMigrations
import io.github.d3tal.luxin.data.db.MarkerSources
import io.github.d3tal.luxin.data.db.ProgressEntity
import io.github.d3tal.luxin.data.db.ProgressOrigins
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stage 6A.1: `progress.origin` — Room migration, importer tagging and backup round-trip. */
class ProgressOriginTest {

    @Test
    fun `origin helpers normalise provider ids and backup values`() {
        assertEquals("import_appsample", ProgressOrigins.forProvider("AppSample"))
        assertEquals("import_map_genie", ProgressOrigins.forProvider(" Map-Genie "))
        assertEquals(ProgressOrigins.MANUAL, ProgressOrigins.forProvider("  "))

        assertEquals(ProgressOrigins.MANUAL, ProgressOrigins.normalize(null))
        assertEquals(ProgressOrigins.MANUAL, ProgressOrigins.normalize(""))
        assertEquals(ProgressOrigins.MANUAL, ProgressOrigins.normalize("garbage"))
        assertEquals(ProgressOrigins.MANUAL, ProgressOrigins.normalize("import_"))
        assertEquals(ProgressOrigins.IMPORT_KONGYING, ProgressOrigins.normalize("IMPORT_KONGYING"))
        assertEquals("import_hoyolab", ProgressOrigins.normalize("import_hoyolab"))

        assertTrue(ProgressOrigins.isImport(ProgressOrigins.IMPORT_APPSAMPLE))
        assertFalse(ProgressOrigins.isImport(ProgressOrigins.MANUAL))
        assertEquals("AppSample", ProgressOrigins.label(ProgressOrigins.IMPORT_APPSAMPLE))
        assertEquals("Hoyolab", ProgressOrigins.label("import_hoyolab"))
    }

    @Test
    fun `Luxin backup round-trips origin per progress item`() {
        val raw = ProgressImportExport.encodeLuxinBackup(
            progress = listOf(
                ProgressEntity(MarkerSources.KONGYING, 1L, 1_000L, ProgressOrigins.MANUAL),
                ProgressEntity(MarkerSources.KONGYING, 2L, 2_000L, ProgressOrigins.IMPORT_KONGYING),
                ProgressEntity(MarkerSources.KONGYING, 3L, 3_000L, ProgressOrigins.IMPORT_APPSAMPLE)
            ),
            hiddenMarkers = listOf(HiddenMarkerEntity(MarkerSources.KONGYING, 9L, 9_000L)),
            presets = emptyList(),
            localizedNames = emptyList(),
            nowMs = 10_000L
        )
        assertTrue(raw.contains("\"schemaVersion\": 2"))
        assertTrue(raw.contains("\"origin\": \"import_appsample\""))

        val parsed = ProgressImportExport.parseImportJson(raw)
        assertEquals(DetectedImportFormat.LUXIN_BACKUP, parsed.format)
        assertEquals(
            mapOf(
                1L to ProgressOrigins.MANUAL,
                2L to ProgressOrigins.IMPORT_KONGYING,
                3L to ProgressOrigins.IMPORT_APPSAMPLE
            ),
            parsed.progress.associate { it.markerId to it.origin }
        )
    }

    @Test
    fun `schema v1 backup without origin restores as manual and bad origins are sanitised`() {
        val v1 = """
            {
              "schemaVersion": 1,
              "exportedAt": 1,
              "progress": [
                {"source": "kongying", "markerId": 11, "collectedAt": 5},
                {"source": "kongying", "markerId": 12, "collectedAt": 6, "origin": "???"}
              ]
            }
        """.trimIndent()
        val parsed = ProgressImportExport.parseImportJson(v1)
        assertEquals(2, parsed.progress.size)
        assertTrue(parsed.progress.all { it.origin == ProgressOrigins.MANUAL })
    }

    @Test
    fun `Kongying archive and plain id list imports are tagged import_kongying`() {
        val archive = ProgressImportExport.parseImportJson("""{"Data_KYJG": [1, 2]}""")
        assertTrue(archive.progress.all { it.origin == ProgressOrigins.IMPORT_KONGYING })

        val idList = ProgressImportExport.parseImportJson("[5, 6]")
        assertEquals(DetectedImportFormat.MARKER_ID_LIST, idList.format)
        assertTrue(idList.progress.all { it.origin == ProgressOrigins.IMPORT_KONGYING })
    }

    @Test
    fun `external importers expose origin derived from provider id`() {
        assertEquals("appsample", AppsampleProgressImporter.providerId)
        assertEquals(ProgressOrigins.IMPORT_APPSAMPLE, AppsampleProgressImporter.origin)
    }

    @Test
    fun `new progress entities default to manual origin`() {
        assertEquals(ProgressOrigins.MANUAL, ProgressEntity(markerId = 1L, collectedAt = 1L).origin)
    }

    @Test
    fun `migration 1 to 2 rebuilds progress with NOT NULL origin and backfills manual`() {
        val sql = LuxinMigrations.MIGRATION_1_2_STATEMENTS
        assertEquals(4, sql.size)
        assertTrue(sql[0].contains("`origin` TEXT NOT NULL"))
        assertTrue(sql[0].contains("PRIMARY KEY(`source`, `markerId`)"))
        assertFalse("schema must match Room's entity (no SQL default)", sql[0].contains("DEFAULT"))
        assertTrue(sql[1].contains("'manual'"))
        assertTrue(sql[2].startsWith("DROP TABLE `progress`"))
        assertTrue(sql[3].contains("RENAME TO `progress`"))
        assertEquals(1, LuxinMigrations.MIGRATION_1_2.startVersion)
        assertEquals(2, LuxinMigrations.MIGRATION_1_2.endVersion)
    }

    @Test
    fun `snapshot counts imported progress across import origins`() {
        val snapshot = OverlayDataSnapshot(
            progressOriginCounts = mapOf(
                ProgressOrigins.MANUAL to 10,
                ProgressOrigins.IMPORT_KONGYING to 4,
                ProgressOrigins.IMPORT_APPSAMPLE to 3
            )
        )
        assertEquals(7, snapshot.importedProgressCount)
    }
}
