package io.github.d3tal.luxin.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Pure-Kotlin helper that wraps a Luxin backup JSON inside a single-entry ZIP archive
 * (`luxin-backup.json`) and transparently reads either a ZIP backup or a plain UTF-8 JSON file
 * (legacy Luxin backup, Kongying archive, AppSample export).
 */
object BackupZipCodec {
    const val ENTRY_NAME = "luxin-backup.json"
    const val MAX_JSON_BYTES = 64 * 1024 * 1024

    fun isZipBytes(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() && // 'P'
            bytes[1] == 0x4B.toByte() && // 'K'
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()

    fun encodeZip(json: String): ByteArray {
        val out = ByteArrayOutputStream()
        writeZip(json, out)
        return out.toByteArray()
    }

    fun writeZip(json: String, output: OutputStream) {
        val payload = json.toByteArray(Charsets.UTF_8)
        ZipOutputStream(output).use { zip ->
            val entry = ZipEntry(ENTRY_NAME)
            zip.putNextEntry(entry)
            zip.write(payload)
            zip.closeEntry()
        }
    }

    /**
     * Reads [bytes] as a UTF-8 JSON string. If [bytes] starts with the ZIP local file header
     * signature, extracts `luxin-backup.json` (or the first `.json` entry found).
     */
    fun decodeImportBytes(bytes: ByteArray): String {
        if (!isZipBytes(bytes)) {
            return bytes.toString(Charsets.UTF_8)
        }
        var fallback: ByteArray? = null
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory) {
                    val lower = entry.name.lowercase()
                    val base = lower.substringAfterLast('/')
                    if (base == ENTRY_NAME) {
                        return readBounded(zip, MAX_JSON_BYTES).toString(Charsets.UTF_8)
                    }
                    if (fallback == null && lower.endsWith(".json")) {
                        fallback = readBounded(zip, MAX_JSON_BYTES)
                    }
                }
                zip.closeEntry()
            }
        }
        return (fallback ?: throw IllegalArgumentException("В ZIP-архиве не найден JSON-файл бэкапа"))
            .toString(Charsets.UTF_8)
    }

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw IllegalArgumentException("Файл бэкапа превышает допустимый размер (${maxBytes / (1024 * 1024)} МБ)")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
