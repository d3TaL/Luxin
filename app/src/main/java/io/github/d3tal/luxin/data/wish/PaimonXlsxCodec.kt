package io.github.d3tal.luxin.data.wish

import io.github.d3tal.luxin.data.db.WishRecordEntity
import io.github.d3tal.luxin.data.db.WishRecordSources
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToLong

data class ParsedXlsxWishes(
    val uid: String?,
    val records: List<WishRecordEntity>
)

/**
 * Pure-Kotlin Office Open XML (`.xlsx`) reader & writer tailored for Paimon.moe Wish History
 * Excel exports and UIGF Excel files — zero external POI dependencies, runs on both Android & JVM tests.
 */
object PaimonXlsxCodec {

    private const val MAX_XLSX_ENTRY_BYTES = 32 * 1024 * 1024
    private const val NS_SPREADSHEET = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private const val NS_REL_DOC = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val NS_REL_PKG = "http://schemas.openxmlformats.org/package/2006/relationships"
    private const val NS_CONTENT_TYPES = "http://schemas.openxmlformats.org/package/2006/content-types"

    fun isXlsxZip(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        if (bytes[0] != 0x50.toByte() || bytes[1] != 0x4B.toByte()) return false
        return runCatching {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (entry.name.equals("xl/workbook.xml", ignoreCase = true)) return true
                    entry = zis.nextEntry
                }
                false
            }
        }.getOrDefault(false)
    }

    /**
     * Reads a Paimon.moe `.xlsx` (or UIGF `.xlsx`) workbook into normalized [WishRecordEntity] items.
     */
    fun readPaimonXlsx(
        bytes: ByteArray,
        catalog: WishCatalog,
        fallbackUid: String = WishRepository.DEFAULT_IMPORTED_UID
    ): ParsedXlsxWishes {
        val entries = unzipEntries(bytes)
        val workbookBytes = entries["xl/workbook.xml"]
            ?: throw IllegalArgumentException("В файле .xlsx отсутствует xl/workbook.xml")

        val sharedStrings = entries["xl/sharedStrings.xml"]?.let { parseSharedStrings(it) } ?: emptyList()
        val rels = entries["xl/_rels/workbook.xml.rels"]?.let { parseRelationships(it) } ?: emptyMap()
        val sheets = parseWorkbookSheets(workbookBytes, rels)

        var detectedUid: String? = null
        val allRecords = ArrayList<WishRecordEntity>()

        for ((sheetName, targetPath) in sheets) {
            val sheetBytes = entries[targetPath] ?: entries[targetPath.removePrefix("/")] ?: continue
            val rows = parseWorksheetRows(sheetBytes, sharedStrings)
            if (rows.isEmpty()) continue

            if (sheetName.equals("Information", ignoreCase = true) ||
                sheetName.equals("Info", ignoreCase = true)
            ) {
                detectedUid = detectedUid ?: extractUidFromInfoSheet(rows)
                continue
            }

            val sheetBanner = WishBannerGroup.fromPaimonSheetName(sheetName)
            val isGenericGachaSheet = sheetName.equals("gachaLog", ignoreCase = true) ||
                sheetName.equals("gacha_log", ignoreCase = true) ||
                sheetName.equals("raw", ignoreCase = true)
            if (sheetBanner == null && !isGenericGachaSheet) continue

            val header = rows[0].map { it.trim().lowercase(Locale.ROOT) }
            val colType = header.indexOfFirst { it == "type" || it == "item_type" || it == "тип" }
            val colName = header.indexOfFirst { it == "name" || it == "название" || it == "item" }
            val colTime = header.indexOfFirst { it == "time" || it == "время" || it == "date" }
            val colRarity = header.indexOfFirst {
                it == "★" || it == "rarity" || it == "rank_type" || it == "stars" || it == "редкость"
            }
            val colId = header.indexOfFirst { it == "id" || it == "record_id" }
            val colUid = header.indexOfFirst { it == "uid" }
            val colGachaType = header.indexOfFirst { it == "gacha_type" || it == "uigf_gacha_type" }
            val colPart = header.indexOfFirst { it == "part" }

            if (colName < 0 || colTime < 0) continue

            val timeCounters = HashMap<String, Int>()
            for (rIdx in 1 until rows.size) {
                val row = rows[rIdx]
                val rawName = row.getOrNull(colName)?.trim().orEmpty()
                val rawTime = normalizeExcelTime(row.getOrNull(colTime)?.trim().orEmpty())
                if (rawName.isEmpty() || rawTime.isEmpty()) continue

                val rowUid = if (colUid >= 0) row.getOrNull(colUid)?.trim()?.takeIf { it.isNotEmpty() } else null
                if (detectedUid == null && rowUid != null && rowUid.all { it.isDigit() }) {
                    detectedUid = rowUid
                }

                val rawGacha = if (colGachaType >= 0) row.getOrNull(colGachaType)?.trim() else null
                val banner = sheetBanner ?: WishBannerGroup.fromRawGachaType(rawGacha) ?: continue
                val partVal = if (colPart >= 0) row.getOrNull(colPart)?.trim() else null
                val effectiveRawType = when {
                    !rawGacha.isNullOrBlank() -> rawGacha
                    banner == WishBannerGroup.CHARACTER_EVENT && partVal == "2" -> "400"
                    else -> banner.code
                }

                val batchKey = "${banner.code}|$rawTime"
                val batchIdx = timeCounters[batchKey] ?: 0
                timeCounters[batchKey] = batchIdx + 1

                val resolved = catalog.findByName(rawName)
                val rawTypeStr = if (colType >= 0) row.getOrNull(colType) else null
                val rawRarity = if (colRarity >= 0) parseRarity(row.getOrNull(colRarity)) else null

                val rarity = rawRarity ?: resolved?.rarity ?: 3
                val itemType = resolved?.type ?: WishCatalog.normalizeItemType(rawTypeStr)
                val nameEn = resolved?.en ?: rawName
                val nameRu = resolved?.ru ?: rawName
                val itemKey = resolved?.code ?: WishCatalog.slugify(nameEn)

                val rawId = if (colId >= 0) row.getOrNull(colId)?.trim()?.takeIf { it.isNotEmpty() } else null
                val hasRealId = rawId != null && rawId.length >= 10 && rawId.all { it.isDigit() }
                val recordId = if (hasRealId) {
                    rawId!!
                } else {
                    syntheticRecordId(banner.code, rawTime, batchIdx)
                }

                allRecords.add(
                    WishRecordEntity(
                        uid = rowUid ?: detectedUid ?: fallbackUid,
                        recordId = recordId,
                        bannerGroup = banner.code,
                        rawGachaType = effectiveRawType,
                        itemKey = itemKey,
                        nameRu = nameRu,
                        nameEn = nameEn,
                        itemType = itemType,
                        rarity = rarity,
                        time = rawTime,
                        orderInBatch = batchIdx,
                        source = WishRecordSources.PAIMON_XLSX,
                        hasRealId = hasRealId
                    )
                )
            }
        }

        val finalUid = detectedUid
        val normalizedRecords = if (finalUid != null) {
            allRecords.map { if (it.uid == fallbackUid) it.copy(uid = finalUid) else it }
        } else {
            allRecords
        }

        return ParsedXlsxWishes(uid = finalUid, records = normalizedRecords)
    }

    /**
     * Writes a Paimon.moe-compatible `.xlsx` workbook (directly importable via
     * `paimon.moe → Wish Counter → Import → Excel`).
     */
    fun writePaimonXlsx(
        records: List<WishRecordEntity>,
        uid: String,
        catalog: WishCatalog,
        output: OutputStream,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val byBanner = records.groupBy { WishBannerGroup.fromRawGachaType(it.bannerGroup) ?: WishBannerGroup.STANDARD }
        val bannerOrder = listOf(
            WishBannerGroup.CHARACTER_EVENT,
            WishBannerGroup.WEAPON_EVENT,
            WishBannerGroup.STANDARD,
            WishBannerGroup.BEGINNERS,
            WishBannerGroup.CHRONICLED
        )

        val sheetSpecs = ArrayList<Pair<String, String>>(bannerOrder.size + 1)
        for (banner in bannerOrder) {
            val xml = buildBannerSheetXml(banner, byBanner[banner].orEmpty(), catalog)
            sheetSpecs.add(banner.paimonSheetName to xml)
        }
        sheetSpecs.add("Information" to buildInfoSheetXml(uid, nowMs))

        ZipOutputStream(output).use { zos ->
            writeZipEntry(zos, "[Content_Types].xml", buildContentTypesXml(sheetSpecs.size))
            writeZipEntry(zos, "_rels/.rels", buildRootRelsXml())
            writeZipEntry(zos, "xl/workbook.xml", buildWorkbookXml(sheetSpecs.map { it.first }))
            writeZipEntry(zos, "xl/_rels/workbook.xml.rels", buildWorkbookRelsXml(sheetSpecs.size))
            writeZipEntry(zos, "xl/styles.xml", buildStylesXml())
            sheetSpecs.forEachIndexed { idx, (_, xml) ->
                writeZipEntry(zos, "xl/worksheets/sheet${idx + 1}.xml", xml)
            }
        }
    }

    fun encodePaimonXlsxBytes(
        records: List<WishRecordEntity>,
        uid: String,
        catalog: WishCatalog,
        nowMs: Long = System.currentTimeMillis()
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        writePaimonXlsx(records, uid, catalog, baos, nowMs)
        return baos.toByteArray()
    }

    fun syntheticRecordId(bannerCode: String, time: String, orderInBatch: Int): String {
        val digits = time.filter { it.isDigit() }.ifEmpty { "0" }
        return "imp_${bannerCode}_${digits}_${orderInBatch.toString().padStart(2, '0')}"
    }

    // ---- XLSX Writer XML builders ----

    private fun buildBannerSheetXml(
        banner: WishBannerGroup,
        rawRecords: List<WishRecordEntity>,
        catalog: WishCatalog
    ): String {
        val sorted = WishStatsCalculator.sortChronologically(rawRecords)
        val sb = StringBuilder(sorted.size * 220 + 512)
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append("""<worksheet xmlns="$NS_SPREADSHEET"><sheetData>""")

        // Header row matching Paimon.moe Excel export
        val headers = listOf("Type", "Name", "Time", "★", "Pity", "#Roll", "Group", "Banner", "Part")
        sb.append("""<row r="1">""")
        headers.forEachIndexed { cIdx, text ->
            appendInlineStrCell(sb, colRef(cIdx, 1), text)
        }
        sb.append("</row>")

        var pity5 = 0
        var pity4 = 0
        var groupIdx = 0
        var lastTime = ""

        for ((idx, rec) in sorted.withIndex()) {
            val rowNum = idx + 2
            pity5++
            pity4++
            val cellPity = when (rec.rarity) {
                5 -> {
                    val p = pity5
                    pity5 = 0
                    p
                }
                4 -> {
                    val p = pity4
                    pity4 = 0
                    p
                }
                else -> 1
            }
            if (rec.time != lastTime) {
                groupIdx++
                lastTime = rec.time
            }

            val resolved = catalog.resolve(code = rec.itemKey, nameEn = rec.nameEn, nameRu = rec.nameRu)
            val enName = resolved?.en ?: rec.nameEn.ifBlank { rec.nameRu }
            val typeLabel = if ((resolved?.type ?: rec.itemType) == "character") "Character" else "Weapon"
            val part = if (banner == WishBannerGroup.CHARACTER_EVENT && rec.rawGachaType == "400") "2" else "1"

            sb.append("""<row r="$rowNum">""")
            appendInlineStrCell(sb, colRef(0, rowNum), typeLabel)
            appendInlineStrCell(sb, colRef(1, rowNum), enName)
            appendInlineStrCell(sb, colRef(2, rowNum), rec.time)
            appendNumberCell(sb, colRef(3, rowNum), rec.rarity)
            appendNumberCell(sb, colRef(4, rowNum), cellPity)
            appendNumberCell(sb, colRef(5, rowNum), idx + 1)
            appendNumberCell(sb, colRef(6, rowNum), groupIdx)
            appendInlineStrCell(sb, colRef(7, rowNum), banner.paimonSheetName)
            appendInlineStrCell(sb, colRef(8, rowNum), part)
            sb.append("</row>")
        }

        sb.append("</sheetData></worksheet>")
        return sb.toString()
    }

    private fun buildInfoSheetXml(uid: String, nowMs: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val dateStr = fmt.format(Date(nowMs))
        val rows = listOf(
            listOf("Paimon.moe Wish History Export"),
            listOf("Version", "3"),
            listOf("Export Date", dateStr),
            listOf("Exported By", "Luxin"),
            listOf("UID", uid)
        )
        val sb = StringBuilder(512)
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append("""<worksheet xmlns="$NS_SPREADSHEET"><sheetData>""")
        rows.forEachIndexed { rIdx, cells ->
            val rNum = rIdx + 1
            sb.append("""<row r="$rNum">""")
            cells.forEachIndexed { cIdx, value ->
                appendInlineStrCell(sb, colRef(cIdx, rNum), value)
            }
            sb.append("</row>")
        }
        sb.append("</sheetData></worksheet>")
        return sb.toString()
    }

    private fun buildContentTypesXml(sheetCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Types xmlns="$NS_CONTENT_TYPES">""")
        append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
        append("""<Default Extension="xml" ContentType="application/xml"/>""")
        append("""<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""")
        append("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""")
        for (i in 1..sheetCount) {
            append("""<Override PartName="/xl/worksheets/sheet$i.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
        }
        append("</Types>")
    }

    private fun buildRootRelsXml(): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Relationships xmlns="$NS_REL_PKG">""" +
            """<Relationship Id="rId1" Type="$NS_REL_DOC/officeDocument" Target="xl/workbook.xml"/>""" +
            """</Relationships>"""

    private fun buildWorkbookXml(sheetNames: List<String>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<workbook xmlns="$NS_SPREADSHEET" xmlns:r="$NS_REL_DOC"><sheets>""")
        sheetNames.forEachIndexed { idx, name ->
            val n = idx + 1
            append("""<sheet name="${xmlEscape(name)}" sheetId="$n" r:id="rId$n"/>""")
        }
        append("</sheets></workbook>")
    }

    private fun buildWorkbookRelsXml(sheetCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Relationships xmlns="$NS_REL_PKG">""")
        for (i in 1..sheetCount) {
            append("""<Relationship Id="rId$i" Type="$NS_REL_DOC/worksheet" Target="worksheets/sheet$i.xml"/>""")
        }
        append("""<Relationship Id="rId${sheetCount + 1}" Type="$NS_REL_DOC/styles" Target="styles.xml"/>""")
        append("</Relationships>")
    }

    private fun buildStylesXml(): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<styleSheet xmlns="$NS_SPREADSHEET">""" +
            """<fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts>""" +
            """<fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills>""" +
            """<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>""" +
            """<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>""" +
            """<cellXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/></cellXfs>""" +
            """</styleSheet>"""

    private fun appendInlineStrCell(sb: StringBuilder, ref: String, value: String) {
        sb.append("""<c r="$ref" t="inlineStr"><is><t>${xmlEscape(value)}</t></is></c>""")
    }

    private fun appendNumberCell(sb: StringBuilder, ref: String, value: Int) {
        sb.append("""<c r="$ref" t="n"><v>$value</v></c>""")
    }

    private fun colRef(colIdx: Int, rowNum: Int): String {
        var n = colIdx + 1
        val letters = StringBuilder()
        while (n > 0) {
            val rem = (n - 1) % 26
            letters.append(('A'.code + rem).toChar())
            n = (n - 1) / 26
        }
        return letters.reverse().toString() + rowNum
    }

    private fun xmlEscape(s: String): String = buildString(s.length) {
        for (ch in s) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    private fun writeZipEntry(zos: ZipOutputStream, name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    // ---- XLSX Reader helpers ----

    private fun unzipEntries(bytes: ByteArray): Map<String, ByteArray> {
        val result = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val buf = ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = zis.read(chunk)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_XLSX_ENTRY_BYTES) {
                            throw IllegalArgumentException("Файл .xlsx слишком большой для чтения")
                        }
                        buf.write(chunk, 0, n)
                    }
                    val normalized = entry.name.replace('\\', '/').removePrefix("/")
                    result[normalized] = buf.toByteArray()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return result
    }

    private fun parseXml(bytes: ByteArray): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes)).documentElement
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val root = parseXml(bytes)
        val siNodes = root.getElementsByTagName("si")
        val list = ArrayList<String>(siNodes.length)
        for (i in 0 until siNodes.length) {
            val si = siNodes.item(i) as? Element ?: continue
            val tNodes = si.getElementsByTagName("t")
            val sb = StringBuilder()
            for (j in 0 until tNodes.length) {
                sb.append(tNodes.item(j).textContent.orEmpty())
            }
            list.add(sb.toString())
        }
        return list
    }

    private fun parseRelationships(bytes: ByteArray): Map<String, String> {
        val root = parseXml(bytes)
        val nodes = root.getElementsByTagName("Relationship")
        val map = HashMap<String, String>(nodes.length)
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            val id = el.getAttribute("Id")
            val target = el.getAttribute("Target")
            if (id.isNotBlank() && target.isNotBlank()) {
                val resolved = if (target.startsWith("/")) {
                    target.removePrefix("/")
                } else if (target.startsWith("xl/")) {
                    target
                } else {
                    "xl/$target"
                }
                map[id] = resolved
            }
        }
        return map
    }

    private fun parseWorkbookSheets(bytes: ByteArray, rels: Map<String, String>): List<Pair<String, String>> {
        val root = parseXml(bytes)
        val nodes = root.getElementsByTagName("sheet")
        val out = ArrayList<Pair<String, String>>(nodes.length)
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            val name = el.getAttribute("name")
            val rId = el.getAttribute("r:id").ifBlank { el.getAttribute("id") }
            val path = rels[rId] ?: "xl/worksheets/sheet${i + 1}.xml"
            if (name.isNotBlank()) out.add(name to path)
        }
        return out
    }

    private fun parseWorksheetRows(bytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
        val root = parseXml(bytes)
        val rowNodes = root.getElementsByTagName("row")
        val rows = ArrayList<List<String>>(rowNodes.length)

        for (i in 0 until rowNodes.length) {
            val rowEl = rowNodes.item(i) as? Element ?: continue
            val cellNodes = rowEl.getElementsByTagName("c")
            if (cellNodes.length == 0) continue

            val values = ArrayList<String>()
            for (j in 0 until cellNodes.length) {
                val cell = cellNodes.item(j) as? Element ?: continue
                val ref = cell.getAttribute("r")
                val colIndex = parseColIndex(ref).takeIf { it >= 0 } ?: values.size
                while (values.size <= colIndex) values.add("")
                values[colIndex] = readCellText(cell, sharedStrings)
            }
            if (values.any { it.isNotBlank() }) {
                rows.add(values)
            }
        }
        return rows
    }

    private fun readCellText(cell: Element, sharedStrings: List<String>): String {
        val type = cell.getAttribute("t")
        return when (type) {
            "s" -> {
                val idx = cell.getElementsByTagName("v").item(0)?.textContent?.trim()?.toIntOrNull()
                if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else ""
            }
            "inlineStr" -> {
                val tNodes = cell.getElementsByTagName("t")
                val sb = StringBuilder()
                for (k in 0 until tNodes.length) sb.append(tNodes.item(k).textContent.orEmpty())
                sb.toString()
            }
            else -> cell.getElementsByTagName("v").item(0)?.textContent?.trim().orEmpty()
        }
    }

    private fun parseColIndex(cellRef: String): Int {
        if (cellRef.isBlank()) return -1
        var col = 0
        var seenLetter = false
        for (ch in cellRef) {
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch.code - 'A'.code + 1)
                seenLetter = true
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch.code - 'a'.code + 1)
                seenLetter = true
            } else {
                break
            }
        }
        return if (seenLetter) col - 1 else -1
    }

    private fun extractUidFromInfoSheet(rows: List<List<String>>): String? {
        for (row in rows) {
            for (i in row.indices) {
                val cell = row[i].trim()
                if (cell.equals("UID", ignoreCase = true) && i + 1 < row.size) {
                    val candidate = row[i + 1].trim().substringBefore('.')
                    if (candidate.length in 8..12 && candidate.all { it.isDigit() }) {
                        return candidate
                    }
                }
            }
        }
        return null
    }

    private fun parseRarity(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val num = raw.trim().toDoubleOrNull()?.toInt()
        if (num != null && num in 3..5) return num
        val stars = raw.count { it == '★' || it == '⭐' || it == '*' }
        return if (stars in 3..5) stars else null
    }

    private fun normalizeExcelTime(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        // Standard "YYYY-MM-DD HH:MM:SS" or "YYYY/MM/DD HH:MM:SS" or ISO with 'T'
        val normalizedSep = trimmed.replace('/', '-').replace('T', ' ').substringBefore('Z')
        if (normalizedSep.length >= 19 && normalizedSep[4] == '-' && normalizedSep[7] == '-') {
            return normalizedSep.substring(0, 19)
        }
        // Excel serial date number (days since 1899-12-30 UTC)
        val serial = trimmed.toDoubleOrNull()
        if (serial != null && serial > 30000.0 && serial < 90000.0) {
            val epochMs = ((serial - 25569.0) * 86_400_000.0).roundToLong()
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            return fmt.format(Date(epochMs))
        }
        return normalizedSep
    }
}
