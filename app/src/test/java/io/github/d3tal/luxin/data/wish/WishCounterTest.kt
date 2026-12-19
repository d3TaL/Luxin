package io.github.d3tal.luxin.data.wish

import io.github.d3tal.luxin.data.DetectedImportFormat
import io.github.d3tal.luxin.data.ProgressImportExport
import io.github.d3tal.luxin.data.db.LuxinMigrations
import io.github.d3tal.luxin.data.db.WishAccountEntity
import io.github.d3tal.luxin.data.db.WishRecordEntity
import io.github.d3tal.luxin.data.db.WishRecordSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class WishCounterTest {

    private fun loadBundledCatalog(): WishCatalog {
        val file = listOf(
            File("src/main/assets/wish_catalog.json"),
            File("app/src/main/assets/wish_catalog.json")
        ).first { it.isFile }
        return WishCatalog.parse(file.readText(Charsets.UTF_8))
    }

    @Test
    fun `bundled wish catalog parses cleanly and resolves Russian, English, aliases and debut windows`() {
        val catalog = loadBundledCatalog()
        assertTrue("Expected > 200 catalog items", catalog.items.size > 200)

        val furina = catalog.findByName("Фурина")
        assertNotNull(furina)
        assertEquals("furina", furina!!.code)
        assertEquals("Furina", furina.en)
        assertEquals(5, furina.rarity)
        assertFalse(catalog.isStandardFiveStar("furina", "character", "2024-06-25 12:00:00"))

        // Alias resolution
        assertEquals("kaedehara_kazuha", catalog.findByName("Каэдэхара Кадзуха")?.code)
        assertEquals("Кадзуха", catalog.findByCode("kaedehara_kazuha")?.ru)
        assertEquals("Волчья погибель", catalog.findByName("Wolf's Gravestone")?.ru)

        // Standard 5* check including Dehya's 3.5 debut window
        assertTrue(catalog.isStandardFiveStar("mona", "character", "2024-06-25 12:00:00"))
        assertFalse(catalog.isStandardFiveStar("dehya", "character", "2023-03-05 12:00:00"))
        assertTrue(catalog.isStandardFiveStar("dehya", "character", "2024-05-01 12:00:00"))
        assertTrue(catalog.isStandardFiveStar("wolfs_gravestone", "weapon", "2024-05-01 12:00:00"))
    }

    @Test
    fun `WishStatsCalculator computes unified 301+400 pity, 50-50 outcomes, guarantee and 4-star pity`() {
        val catalog = loadBundledCatalog()
        val pulls = mutableListOf<WishRecordEntity>()
        var seq = 1L
        fun addPull(
            banner: String,
            rawType: String,
            key: String,
            ru: String,
            en: String,
            type: String,
            rarity: Int,
            time: String
        ) {
            pulls.add(
                WishRecordEntity(
                    uid = "701234567",
                    recordId = (1700000000000000000L + seq++).toString(),
                    bannerGroup = banner,
                    rawGachaType = rawType,
                    itemKey = key,
                    nameRu = ru,
                    nameEn = en,
                    itemType = type,
                    rarity = rarity,
                    time = time,
                    orderInBatch = 0
                )
            )
        }

        // 2x 3* then Mona (lost 50/50 at pity 3) on banner 301
        addPull("301", "301", "cool_steel", "Холодное лезвие", "Cool Steel", "weapon", 3, "2024-10-01 10:00:00")
        addPull("301", "301", "slingshot", "Рогатка", "Slingshot", "weapon", 3, "2024-10-01 10:00:01")
        addPull("301", "301", "mona", "Мона", "Mona", "character", 5, "2024-10-01 10:00:02")
        // 1x 4* (pity4 was 4 because 5* doesn't reset 4* counter)
        addPull("301", "400", "bennett", "Беннет", "Bennett", "character", 4, "2024-10-01 10:00:03")
        // Furina on banner 400 (guaranteed! at pity 2)
        addPull("301", "400", "furina", "Фурина", "Furina", "character", 5, "2024-10-01 10:00:04")
        // 2x 3* after Furina -> current pity5 = 2, pity4 = 3, nextGuaranteed = false
        addPull("301", "301", "cool_steel", "Холодное лезвие", "Cool Steel", "weapon", 3, "2024-10-01 10:00:05")
        addPull("301", "301", "cool_steel", "Холодное лезвие", "Cool Steel", "weapon", 3, "2024-10-01 10:00:06")

        val summary = WishStatsCalculator.compute("701234567", pulls, catalog)
        val ch = summary.characterEvent
        assertEquals(7, ch.totalPulls)
        assertEquals(2, ch.pity5)
        assertEquals(3, ch.pity4)
        assertEquals(2, ch.fiveStarCount)
        assertEquals(1, ch.fourStarCount)
        assertFalse(ch.nextGuaranteed)
        assertEquals(0, ch.win5050Count)
        assertEquals(1, ch.loss5050Count)
        assertEquals(0, ch.winRate5050Percent)
        assertEquals(2.5, ch.averagePity5!!, 1e-6)

        // History is newest first
        assertEquals("furina", ch.fiveStarHistory[0].record.itemKey)
        assertEquals(2, ch.fiveStarHistory[0].pity)
        assertEquals(FiveStarOutcome.GUARANTEED, ch.fiveStarHistory[0].outcome)
        assertEquals("mona", ch.fiveStarHistory[1].record.itemKey)
        assertEquals(3, ch.fiveStarHistory[1].pity)
        assertEquals(FiveStarOutcome.LOST_50_50, ch.fiveStarHistory[1].outcome)
    }

    @Test
    fun `PaimonXlsxCodec round-trips Russian wishes through Paimon moe English Excel format`() {
        val catalog = loadBundledCatalog()
        val original = listOf(
            WishRecordEntity(
                uid = "709998887",
                recordId = "1710000000000000001",
                bannerGroup = "301",
                rawGachaType = "301",
                itemKey = "cool_steel",
                nameRu = "Холодное лезвие",
                nameEn = "Cool Steel",
                itemType = "weapon",
                rarity = 3,
                time = "2025-01-15 18:30:00",
                orderInBatch = 0
            ),
            WishRecordEntity(
                uid = "709998887",
                recordId = "1710000000000000002",
                bannerGroup = "301",
                rawGachaType = "400",
                itemKey = "furina",
                nameRu = "Фурина",
                nameEn = "Furina",
                itemType = "character",
                rarity = 5,
                time = "2025-01-15 18:30:00",
                orderInBatch = 1
            ),
            WishRecordEntity(
                uid = "709998887",
                recordId = "1710000000000000003",
                bannerGroup = "302",
                rawGachaType = "302",
                itemKey = "wolfs_gravestone",
                nameRu = "Волчья погибель",
                nameEn = "Wolf's Gravestone",
                itemType = "weapon",
                rarity = 5,
                time = "2025-01-16 09:00:00",
                orderInBatch = 0
            )
        )

        val xlsxBytes = PaimonXlsxCodec.encodePaimonXlsxBytes(original, "709998887", catalog, nowMs = 1_737_000_000_000L)
        assertTrue(PaimonXlsxCodec.isXlsxZip(xlsxBytes))

        val imported = WishImportExport.parseImportBytes(xlsxBytes, catalog)
        assertEquals(DetectedWishFormat.PAIMON_XLSX, imported.format)
        assertEquals("709998887", imported.uid)
        assertEquals(3, imported.records.size)

        val charPulls = imported.records.filter { it.bannerGroup == "301" }
        assertEquals(2, charPulls.size)
        assertEquals("Холодное лезвие", charPulls[0].nameRu)
        assertEquals("Фурина", charPulls[1].nameRu)
        assertEquals("Furina", charPulls[1].nameEn)
        assertEquals("400", charPulls[1].rawGachaType) // preserved via Part="2"
        assertEquals(1, charPulls[1].orderInBatch)

        val weapPull = imported.records.first { it.bannerGroup == "302" }
        assertEquals("Волчья погибель", weapPull.nameRu)
        assertEquals("Wolf's Gravestone", weapPull.nameEn)
    }

    @Test
    fun `PaimonXlsxCodec reads sharedStrings Excel workbook`() {
        val catalog = loadBundledCatalog()
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { z ->
            fun add(name: String, xml: String) {
                z.putNextEntry(ZipEntry(name))
                z.write(xml.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
            add(
                "xl/workbook.xml",
                """<workbook><sheets><sheet name="Character Event" sheetId="1" r:id="rId1"/></sheets></workbook>"""
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>"""
            )
            add(
                "xl/sharedStrings.xml",
                """<sst><si><t>Type</t></si><si><t>Name</t></si><si><t>Time</t></si><si><t>★</t></si><si><t>Character</t></si><si><t>Neuvillette</t></si><si><t>2025-02-01 12:00:00</t></si></sst>"""
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<worksheet><sheetData>
                    <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="s"><v>2</v></c><c r="D1" t="s"><v>3</v></c></row>
                    <row r="2"><c r="A2" t="s"><v>4</v></c><c r="B2" t="s"><v>5</v></c><c r="C2" t="s"><v>6</v></c><c r="D2"><v>5</v></c></row>
                </sheetData></worksheet>"""
            )
        }

        val parsed = PaimonXlsxCodec.readPaimonXlsx(baos.toByteArray(), catalog)
        assertEquals(1, parsed.records.size)
        assertEquals("Нёвиллет", parsed.records[0].nameRu)
        assertEquals("neuvillette", parsed.records[0].itemKey)
        assertEquals(5, parsed.records[0].rarity)
    }

    @Test
    fun `WishImportExport parses Paimon moe JSON backup and round-trips UIGF v4`() {
        val catalog = loadBundledCatalog()
        val paimonJson = """
            {
              "wish-uid": "712345678",
              "wish-counter-character-event": {
                "total": 2,
                "pulls": [
                  {"type": "weapon", "code": "301", "id": "cool_steel", "time": "2024-11-01 10:00:00", "pity": 1},
                  {"type": "character", "code": "400", "id": "arlecchino", "time": "2024-11-01 10:00:00", "pity": 42}
                ]
              }
            }
        """.trimIndent()

        val parsedPaimon = WishImportExport.parseImportJson(paimonJson, catalog)
        assertEquals(DetectedWishFormat.PAIMON_JSON, parsedPaimon.format)
        assertEquals("712345678", parsedPaimon.uid)
        assertEquals(2, parsedPaimon.records.size)
        assertEquals("Арлекино", parsedPaimon.records[1].nameRu)

        val uigfJson = WishImportExport.encodeUigfV4Json("712345678", 1, parsedPaimon.records)
        val reparsed = WishImportExport.parseImportJson(uigfJson, catalog)
        assertEquals(DetectedWishFormat.UIGF_JSON, reparsed.format)
        assertEquals("712345678", reparsed.uid)
        assertEquals(2, reparsed.records.size)
        assertEquals("Арлекино", reparsed.records[1].nameRu)
        assertEquals("Arlecchino", reparsed.records[1].nameEn)
    }

    @Test
    fun `WishRecordMerger upgrades synthetic Excel pulls with real API IDs without duplicating`() {
        val synth = WishRecordEntity(
            uid = "imported",
            recordId = PaimonXlsxCodec.syntheticRecordId("301", "2025-01-15 18:30:00", 0),
            bannerGroup = "301",
            rawGachaType = "301",
            itemKey = "furina",
            nameRu = "Фурина",
            nameEn = "Furina",
            itemType = "character",
            rarity = 5,
            time = "2025-01-15 18:30:00",
            orderInBatch = 0,
            source = WishRecordSources.PAIMON_XLSX,
            hasRealId = false
        )
        val realMatch = synth.copy(
            uid = "701112223",
            recordId = "1736965800000000001",
            source = WishRecordSources.API,
            hasRealId = true
        )
        val realNew = synth.copy(
            uid = "701112223",
            recordId = "1736965800000000002",
            itemKey = "bennett",
            nameRu = "Беннет",
            nameEn = "Bennett",
            rarity = 4,
            time = "2025-01-15 18:31:00",
            source = WishRecordSources.API,
            hasRealId = true
        )

        val res = WishRecordMerger.merge(
            existing = listOf(synth),
            incoming = listOf(realMatch, realNew),
            targetUid = "701112223"
        )
        assertEquals(2, res.mergedRecords.size)
        assertEquals(1, res.upgradedCount)
        assertEquals(1, res.addedCount)
        assertEquals(listOf(synth.recordId), res.obsoleteIdsToDelete)
        assertTrue(res.mergedRecords.all { it.hasRealId && it.uid == "701112223" })

        // Re-importing the same Excel pull afterwards must be detected as a duplicate
        val second = WishRecordMerger.merge(
            existing = res.mergedRecords,
            incoming = listOf(synth),
            targetUid = "701112223"
        )
        assertEquals(2, second.mergedRecords.size)
        assertEquals(0, second.addedCount)
        assertEquals(1, second.duplicateCount)
    }

    @Test
    fun `WishUrlNormalizer preserves percent-encoded authkey and builds ru-ru page URL`() {
        val raw = "Some log https://gs.hoyoverse.com/genshin/event/e20190909gacha-v3/index.html?authkey_ver=1&sign_type=2&auth_appid=webview_gacha&region=os_euro&authkey=abc%2B123%2Fxyz%3D%3D123456&game_biz=hk4e_global#/log"
        val res = WishUrlNormalizer.parse(raw)
        assertTrue(res is WishUrlValidation.Valid)
        val ep = (res as WishUrlValidation.Valid).endpoint
        val pageUrl = ep.buildPageUrl("301", page = 1, endId = "0")
        assertTrue(pageUrl.startsWith("https://public-operation-hk4e-sg.hoyoverse.com/gacha_info/api/getGachaLog?"))
        assertTrue("Percent-encoded authkey must stay verbatim", pageUrl.contains("authkey=abc%2B123%2Fxyz%3D%3D123456"))
        assertTrue(pageUrl.contains("lang=ru-ru"))
        assertTrue(pageUrl.contains("gacha_type=301"))
    }

    @Test
    fun `Luxin backup round-trips wish accounts and records and Room migration 2 to 3 is valid`() {
        val acct = WishAccountEntity(uid = "701234567", serverTimeZoneOffset = 1, lastSyncedAt = 12345L)
        val rec = WishRecordEntity(
            uid = "701234567",
            recordId = "1710000000000000099",
            bannerGroup = "301",
            rawGachaType = "301",
            itemKey = "furina",
            nameRu = "Фурина",
            nameEn = "Furina",
            itemType = "character",
            rarity = 5,
            time = "2025-01-10 10:00:00"
        )
        val raw = ProgressImportExport.encodeLuxinBackup(
            progress = emptyList(),
            hiddenMarkers = emptyList(),
            presets = emptyList(),
            localizedNames = emptyList(),
            wishAccounts = listOf(acct),
            wishRecords = listOf(rec)
        )
        val parsed = ProgressImportExport.parseImportJson(raw)
        assertEquals(DetectedImportFormat.LUXIN_BACKUP, parsed.format)
        assertEquals(0, parsed.skippedFieldsCount)
        assertEquals(1, parsed.wishAccounts.size)
        assertEquals(1, parsed.wishRecords.size)
        assertEquals("Фурина", parsed.wishRecords[0].nameRu)

        val sql = LuxinMigrations.MIGRATION_2_3_STATEMENTS
        assertEquals(3, sql.size)
        assertTrue(sql[0].contains("`wish_accounts`"))
        assertTrue(sql[1].contains("`wish_records`"))
        assertTrue(sql[2].contains("index_wish_records_uid_bannerGroup_time_recordId"))
        assertEquals(2, LuxinMigrations.MIGRATION_2_3.startVersion)
        assertEquals(3, LuxinMigrations.MIGRATION_2_3.endVersion)
    }
}
