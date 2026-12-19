package io.github.d3tal.luxin.data.wish

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

data class NormalizedWishEndpoint(
    val apiEndpoint: String,
    /** Raw percent-encoded query parameters preserved verbatim (especially `authkey`). */
    val rawParams: Map<String, String>,
    val region: String?,
    val gameBiz: String?
) {
    /**
     * Builds a HoYoverse `getGachaLog` request URL for [gachaType], [page], [size], [endId],
     * forcing `lang=ru-ru` while preserving the exact raw percent-encoded `authkey`.
     */
    fun buildPageUrl(
        gachaType: String,
        page: Int,
        size: Int = 20,
        endId: String = "0",
        lang: String = "ru-ru"
    ): String {
        val params = LinkedHashMap<String, String>()
        for (key in FORWARDED_KEYS) {
            rawParams[key]?.takeIf { it.isNotBlank() }?.let { params[key] = it }
        }
        params["lang"] = lang
        params["gacha_type"] = gachaType
        params["page"] = page.toString()
        params["size"] = size.toString()
        params["end_id"] = endId
        val query = params.entries.joinToString("&") { (k, v) -> "$k=$v" }
        return "$apiEndpoint?$query"
    }

    companion object {
        private val FORWARDED_KEYS = listOf(
            "authkey_ver",
            "sign_type",
            "auth_appid",
            "init_type",
            "gacha_id",
            "timestamp",
            "device_type",
            "plat_type",
            "region",
            "authkey",
            "game_biz"
        )
    }
}

sealed interface WishUrlValidation {
    data class Valid(val endpoint: NormalizedWishEndpoint) : WishUrlValidation
    data class Invalid(val message: String) : WishUrlValidation
}

/**
 * Pure Kotlin parser & normalizer for Genshin Impact Wish History URLs (both from the
 * `luxin-wish-exporter` add-on module and from manual clipboard paste).
 */
object WishUrlNormalizer {

    private const val GLOBAL_ENDPOINT = "https://public-operation-hk4e-sg.hoyoverse.com/gacha_info/api/getGachaLog"
    private const val CN_ENDPOINT = "https://public-operation-hk4e.mihoyo.com/gacha_info/api/getGachaLog"

    private val URL_REGEX = Regex("""https://[^\s"'<>()\[\]{}]+""", RegexOption.IGNORE_CASE)
    private val ALLOWED_HOSTS = listOf("hoyoverse.com", "mihoyo.com", "yuanshen.com")
    private val TRAILING_GARBAGE = charArrayOf('.', ',', ';', ':', '!', '?', '\'', '"', ')', ']', '}', '\\')

    fun parse(rawInput: String, preferredEndpoint: String? = null): WishUrlValidation {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return WishUrlValidation.Invalid("Вставьте ссылку истории молитв.")
        }
        val candidates = URL_REGEX.findAll(trimmed)
            .map { trimCandidate(it.value) }
            .toList()
        if (candidates.isEmpty()) {
            return WishUrlValidation.Invalid("В тексте не найдена ссылка https://.")
        }

        var lastError: WishUrlValidation.Invalid? = null
        var latestValid: WishUrlValidation.Valid? = null
        for (candidate in candidates) {
            when (val res = parseSingle(candidate, preferredEndpoint)) {
                is WishUrlValidation.Valid -> latestValid = res
                is WishUrlValidation.Invalid -> lastError = res
            }
        }
        return latestValid ?: lastError ?: WishUrlValidation.Invalid("Не удалось распознать ссылку истории молитв.")
    }

    private fun parseSingle(rawUrl: String, preferredEndpoint: String?): WishUrlValidation {
        val cleanUrl = rawUrl.substringBefore('#')
        val uri = runCatching { URI(cleanUrl) }.getOrNull()
            ?: return WishUrlValidation.Invalid("Некорректный формат ссылки.")
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() }
            ?: return WishUrlValidation.Invalid("В ссылке отсутствует адрес сервера.")
        if (ALLOWED_HOSTS.none { host == it || host.endsWith(".$it") }) {
            return WishUrlValidation.Invalid("Ссылка не относится к Genshin Impact.")
        }

        val rawQuery = uri.rawQuery.orEmpty()
        if (rawQuery.isBlank()) {
            return WishUrlValidation.Invalid("В ссылке отсутствуют параметры доступа.")
        }
        val rawParams = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            rawParams[pair.substring(0, eq).lowercase()] = pair.substring(eq + 1)
        }

        val authKey = rawParams["authkey"].orEmpty()
        if (authKey.length < 16) {
            return WishUrlValidation.Invalid("В ссылке отсутствует ключ доступа. Откройте историю молитв в игре и скопируйте ссылку заново.")
        }

        val gameBiz = decodeParam(rawParams["game_biz"])
        if (gameBiz != null && !gameBiz.startsWith("hk4e", ignoreCase = true)) {
            return WishUrlValidation.Invalid("Эта ссылка относится к другой игре, а не к Genshin Impact.")
        }

        val region = decodeParam(rawParams["region"])
        val isCn = (gameBiz?.contains("cn", ignoreCase = true) == true) ||
            (gameBiz?.contains("bilibili", ignoreCase = true) == true) ||
            (region?.startsWith("cn_", ignoreCase = true) == true) ||
            host.contains("mihoyo.com") || host.contains("yuanshen.com")

        val endpoint = preferredEndpoint?.trim()?.takeIf {
            it.startsWith("https://") && it.contains("/gacha_info/api/getGachaLog")
        } ?: if (isCn) CN_ENDPOINT else GLOBAL_ENDPOINT

        return WishUrlValidation.Valid(
            NormalizedWishEndpoint(
                apiEndpoint = endpoint,
                rawParams = rawParams,
                region = region,
                gameBiz = gameBiz
            )
        )
    }

    private fun trimCandidate(s: String): String {
        var r = s.trim()
        while (r.isNotEmpty() && r.last() in TRAILING_GARBAGE) {
            r = r.dropLast(1)
        }
        return r
    }

    private fun decodeParam(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8.name()) }
            .getOrDefault(raw)
            .takeIf { it.isNotBlank() }
    }
}
