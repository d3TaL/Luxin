package io.github.d3tal.luxin.data.wish

import io.github.d3tal.luxin.data.db.WishRecordEntity

/**
 * Genshin Impact wish banner groups with official hard/soft pity thresholds.
 * Note: Character Event banners 301 and 400 share pity and are unified under [CHARACTER_EVENT].
 */
enum class WishBannerGroup(
    val code: String,
    val shortTitle: String,
    val fullTitle: String,
    val paimonSheetName: String,
    val paimonJsonKey: String,
    val hardPity5: Int,
    val softPity5: Int,
    val hardPity4: Int = 10
) {
    CHARACTER_EVENT(
        code = "301",
        shortTitle = "Персонажи",
        fullTitle = "Молитва события персонажа",
        paimonSheetName = "Character Event",
        paimonJsonKey = "wish-counter-character-event",
        hardPity5 = 90,
        softPity5 = 74
    ),
    WEAPON_EVENT(
        code = "302",
        shortTitle = "Оружие",
        fullTitle = "Молитва события оружия",
        paimonSheetName = "Weapon Event",
        paimonJsonKey = "wish-counter-weapon-event",
        hardPity5 = 80,
        softPity5 = 63
    ),
    STANDARD(
        code = "200",
        shortTitle = "Стандарт",
        fullTitle = "Стандартная молитва",
        paimonSheetName = "Standard",
        paimonJsonKey = "wish-counter-standard",
        hardPity5 = 90,
        softPity5 = 74
    ),
    CHRONICLED(
        code = "500",
        shortTitle = "Хроники",
        fullTitle = "Молитва хроник",
        paimonSheetName = "Chronicled",
        paimonJsonKey = "wish-counter-chronicled",
        hardPity5 = 90,
        softPity5 = 74
    ),
    BEGINNERS(
        code = "100",
        shortTitle = "Новичок",
        fullTitle = "Молитва новичка",
        paimonSheetName = "Beginners' Wish",
        paimonJsonKey = "wish-counter-beginners",
        hardPity5 = 90,
        softPity5 = 74
    );

    companion object {
        val PRIMARY_TABS: List<WishBannerGroup> = listOf(CHARACTER_EVENT, WEAPON_EVENT, STANDARD, CHRONICLED)

        fun fromRawGachaType(raw: String?): WishBannerGroup? = when (raw?.trim()) {
            "301", "400" -> CHARACTER_EVENT
            "302" -> WEAPON_EVENT
            "200" -> STANDARD
            "500" -> CHRONICLED
            "100" -> BEGINNERS
            else -> null
        }

        fun fromPaimonSheetName(sheetName: String): WishBannerGroup? {
            val s = sheetName.trim().lowercase()
            return when {
                s == "301" || s == "400" || s.contains("character") -> CHARACTER_EVENT
                s == "302" || s.contains("weapon") -> WEAPON_EVENT
                s == "200" || s.contains("standard") || s.contains("permanent") -> STANDARD
                s == "500" || s.contains("chronicled") -> CHRONICLED
                s == "100" || s.contains("beginner") || s.contains("novice") -> BEGINNERS
                else -> null
            }
        }
    }
}

enum class FiveStarOutcome(val badgeLabel: String?) {
    WON_50_50("50/50 ✓"),
    LOST_50_50("Проигрыш"),
    GUARANTEED("Гарант"),
    CAPTURING_RADIANCE("✦ Сияние"),
    FEATURED("Событие"),
    OFF_BANNER("Стандарт"),
    STANDARD_DROP(null)
}

data class WishPullWithPity(
    val record: WishRecordEntity,
    val pullNumber: Int,
    val pity: Int,
    val outcome: FiveStarOutcome? = null
)

data class BannerWishStats(
    val banner: WishBannerGroup,
    val totalPulls: Int = 0,
    val pity5: Int = 0,
    val pity4: Int = 0,
    val fiveStarCount: Int = 0,
    val fourStarCount: Int = 0,
    val averagePity5: Double? = null,
    val nextGuaranteed: Boolean = false,
    val consecutiveLosses5050: Int = 0,
    val win5050Count: Int = 0,
    val loss5050Count: Int = 0,
    /** Newest first for direct UI rendering. */
    val fiveStarHistory: List<WishPullWithPity> = emptyList(),
    /** Newest first full pull history with per-pull pity computed. */
    val allPulls: List<WishPullWithPity> = emptyList()
) {
    val primogemsSpent: Long get() = totalPulls.toLong() * 160L
    val isSoftPity: Boolean get() = pity5 >= banner.softPity5
    val winRate5050Percent: Int?
        get() {
            val total = win5050Count + loss5050Count
            return if (total > 0) ((win5050Count * 100.0) / total).toInt() else null
        }
}

data class AccountWishSummary(
    val uid: String = "",
    val totalPulls: Int = 0,
    val totalFiveStars: Int = 0,
    val byBanner: Map<WishBannerGroup, BannerWishStats> = emptyMap()
) {
    val hasData: Boolean get() = totalPulls > 0
    val characterEvent: BannerWishStats
        get() = byBanner[WishBannerGroup.CHARACTER_EVENT] ?: BannerWishStats(WishBannerGroup.CHARACTER_EVENT)
    val weaponEvent: BannerWishStats
        get() = byBanner[WishBannerGroup.WEAPON_EVENT] ?: BannerWishStats(WishBannerGroup.WEAPON_EVENT)
    val standard: BannerWishStats
        get() = byBanner[WishBannerGroup.STANDARD] ?: BannerWishStats(WishBannerGroup.STANDARD)
    val chronicled: BannerWishStats
        get() = byBanner[WishBannerGroup.CHRONICLED] ?: BannerWishStats(WishBannerGroup.CHRONICLED)
    val beginners: BannerWishStats
        get() = byBanner[WishBannerGroup.BEGINNERS] ?: BannerWishStats(WishBannerGroup.BEGINNERS)
}

/**
 * Pure Kotlin Wish Counter statistics engine: computes exact 5★/4★ pity, soft-pity status,
 * 50/50 win rate, guaranteed state, and post-5.0 Capturing Radiance indicator.
 */
object WishStatsCalculator {

    private const val CAPTURING_RADIANCE_START_TIME = "2024-08-28 00:00:00"

    fun compute(
        uid: String,
        records: List<WishRecordEntity>,
        catalog: WishCatalog
    ): AccountWishSummary {
        if (records.isEmpty()) {
            return AccountWishSummary(uid = uid)
        }

        val grouped = records.groupBy { WishBannerGroup.fromRawGachaType(it.bannerGroup) ?: WishBannerGroup.STANDARD }
        val statsMap = LinkedHashMap<WishBannerGroup, BannerWishStats>()
        var totalPulls = 0
        var totalFive = 0

        for (banner in WishBannerGroup.entries) {
            val list = grouped[banner].orEmpty()
            val stats = computeForBanner(banner, list, catalog)
            statsMap[banner] = stats
            totalPulls += stats.totalPulls
            totalFive += stats.fiveStarCount
        }

        return AccountWishSummary(
            uid = uid,
            totalPulls = totalPulls,
            totalFiveStars = totalFive,
            byBanner = statsMap
        )
    }

    fun computeForBanner(
        banner: WishBannerGroup,
        rawRecords: List<WishRecordEntity>,
        catalog: WishCatalog
    ): BannerWishStats {
        if (rawRecords.isEmpty()) return BannerWishStats(banner)

        val sorted = sortChronologically(rawRecords)
        var pity5 = 0
        var pity4 = 0
        var fiveSum = 0
        var fiveCount = 0
        var fourCount = 0
        var nextGuaranteed = false
        var consecutiveLosses = 0
        var wins5050 = 0
        var losses5050 = 0

        val fiveHistory = ArrayList<WishPullWithPity>()
        val allPulls = ArrayList<WishPullWithPity>(sorted.size)

        for ((idx, rec) in sorted.withIndex()) {
            pity5++
            pity4++
            val pullNum = idx + 1

            when (rec.rarity) {
                5 -> {
                    val dropPity = pity5
                    fiveSum += dropPity
                    fiveCount++
                    pity5 = 0

                    val isStandard = catalog.isStandardFiveStar(rec.itemKey, rec.itemType, rec.time)
                    val outcome = when (banner) {
                        WishBannerGroup.CHARACTER_EVENT -> {
                            if (nextGuaranteed) {
                                nextGuaranteed = false
                                FiveStarOutcome.GUARANTEED
                            } else if (isStandard) {
                                nextGuaranteed = true
                                losses5050++
                                if (rec.time >= CAPTURING_RADIANCE_START_TIME) {
                                    consecutiveLosses++
                                }
                                FiveStarOutcome.LOST_50_50
                            } else {
                                nextGuaranteed = false
                                wins5050++
                                val wasRadiance = rec.time >= CAPTURING_RADIANCE_START_TIME && consecutiveLosses >= 3
                                consecutiveLosses = 0
                                if (wasRadiance) FiveStarOutcome.CAPTURING_RADIANCE else FiveStarOutcome.WON_50_50
                            }
                        }
                        WishBannerGroup.WEAPON_EVENT -> {
                            if (nextGuaranteed) {
                                nextGuaranteed = false
                                FiveStarOutcome.GUARANTEED
                            } else if (isStandard) {
                                nextGuaranteed = true
                                FiveStarOutcome.OFF_BANNER
                            } else {
                                nextGuaranteed = false
                                FiveStarOutcome.FEATURED
                            }
                        }
                        else -> FiveStarOutcome.STANDARD_DROP
                    }

                    val entry = WishPullWithPity(
                        record = rec,
                        pullNumber = pullNum,
                        pity = dropPity,
                        outcome = outcome
                    )
                    fiveHistory.add(entry)
                    allPulls.add(entry)
                }
                4 -> {
                    val dropPity4 = pity4
                    fourCount++
                    pity4 = 0
                    allPulls.add(WishPullWithPity(record = rec, pullNumber = pullNum, pity = dropPity4))
                }
                else -> {
                    allPulls.add(WishPullWithPity(record = rec, pullNumber = pullNum, pity = 1))
                }
            }
        }

        return BannerWishStats(
            banner = banner,
            totalPulls = sorted.size,
            pity5 = pity5,
            pity4 = pity4.coerceAtMost(banner.hardPity4),
            fiveStarCount = fiveCount,
            fourStarCount = fourCount,
            averagePity5 = if (fiveCount > 0) fiveSum.toDouble() / fiveCount else null,
            nextGuaranteed = nextGuaranteed,
            consecutiveLosses5050 = consecutiveLosses,
            win5050Count = wins5050,
            loss5050Count = losses5050,
            fiveStarHistory = fiveHistory.asReversed(),
            allPulls = allPulls.asReversed()
        )
    }

    /**
     * Chronological pull ordering:
     * 1. Server timestamp ascending (`yyyy-MM-dd HH:mm:ss`)
     * 2. Explicit batch slot ascending (`orderInBatch` 0..9)
     * 3. Real numeric ID ascending (when both IDs are numeric, compare length then lexicographically)
     */
    fun sortChronologically(records: List<WishRecordEntity>): List<WishRecordEntity> =
        records.sortedWith(CHRONOLOGICAL_COMPARATOR)

    val CHRONOLOGICAL_COMPARATOR: Comparator<WishRecordEntity> = Comparator { a, b ->
        val tCmp = a.time.compareTo(b.time)
        if (tCmp != 0) return@Comparator tCmp
        val bCmp = a.orderInBatch.compareTo(b.orderInBatch)
        if (bCmp != 0) return@Comparator bCmp
        compareRecordIds(a.recordId, b.recordId)
    }

    fun compareRecordIds(a: String, b: String): Int {
        val aNum = a.isNotEmpty() && a.all { it.isDigit() }
        val bNum = b.isNotEmpty() && b.all { it.isDigit() }
        if (aNum && bNum && a.length != b.length) {
            return a.length.compareTo(b.length)
        }
        return a.compareTo(b)
    }

    fun inferTimeZoneOffsetFromUid(uid: String): Int = when (uid.firstOrNull()) {
        '6' -> -5 // America
        '7' -> 1  // Europe
        else -> 8 // Asia / TW-HK-MO / CN
    }
}
