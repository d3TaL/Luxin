package io.github.d3tal.luxin.data

import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkerPicturePlannerTest {

    private fun marker(
        id: Long,
        areaId: Long,
        itemId: Long,
        picture: String,
        extraItemIds: List<Long> = emptyList()
    ) = LocalMarkerRecord(
        id = id,
        title = "m$id",
        x = 0.0,
        y = 0.0,
        itemId = itemId,
        iconId = 1L,
        areaId = areaId,
        space = "twt702",
        isUnderground = false,
        levels = emptyList(),
        picture = picture,
        extraItemIds = extraItemIds
    )

    private val areas = listOf(
        KongyingArea(id = 5L, name = "蒙德", code = "C:MD", parentId = -1L, isFinal = false),
        KongyingArea(id = 6L, name = "蒙德城", code = "A:MD:MENGDE", parentId = 5L, isFinal = true),
        KongyingArea(id = 7L, name = "龙脊雪山", code = "A:MD:XUESHAN", parentId = 5L, isFinal = true),
        KongyingArea(id = 1L, name = "璃月", code = "C:LY", parentId = -1L, isFinal = false),
        KongyingArea(id = 2L, name = "璃月港", code = "A:LY:LIYUE", parentId = 1L, isFinal = true)
    )

    private val ruCatalog = RuLocalizationCatalog(
        chsToRu = emptyMap(),
        areasById = mapOf(5L to "Мондштадт", 1L to "Ли Юэ"),
        itemTypesById = emptyMap()
    )

    @Test
    fun `buildRegionOptions groups child areas under parent region and deduplicates URLs`() {
        val markers = listOf(
            marker(1L, areaId = 6L, itemId = 10L, picture = "https://oss.yuanshen.site/a.png"),
            marker(2L, areaId = 7L, itemId = 10L, picture = "https://oss.yuanshen.site/b.png"),
            // Duplicate URL in same region should count once
            marker(3L, areaId = 7L, itemId = 11L, picture = "https://oss.yuanshen.site/b.png"),
            // Blank / invalid URL ignored
            marker(4L, areaId = 6L, itemId = 10L, picture = ""),
            marker(5L, areaId = 6L, itemId = 10L, picture = "not-a-url"),
            // Collected marker skipped when skipCollected=true
            marker(6L, areaId = 6L, itemId = 10L, picture = "https://oss.yuanshen.site/collected.png"),
            // Liyue marker
            marker(7L, areaId = 2L, itemId = 20L, picture = "https://oss.yuanshen.site/liyue.png")
        )

        val regions = MarkerPicturePlanner.buildRegionOptions(
            areas = areas,
            markers = markers,
            manualOverrides = emptyMap(),
            ruCatalog = ruCatalog,
            collectedIds = setOf(6L),
            skipCollected = true
        )

        assertEquals(2, regions.size)
        assertEquals("Мондштадт", regions[0].displayName)
        assertEquals(2, regions[0].pictureCount)
        assertTrue(setOf(5L, 6L, 7L).all { it in regions[0].childAreaIds })

        assertEquals("Ли Юэ", regions[1].displayName)
        assertEquals(1, regions[1].pictureCount)
    }

    @Test
    fun `planDownload in ACTIVE_PRESETS mode supports multi-item markers and reports cached vs remaining`() {
        val markers = listOf(
            marker(1L, areaId = 6L, itemId = 10L, picture = "https://yuanshen.site/1.jpg"),
            // Multi-item chest whose chest itemId is in extraItemIds
            marker(2L, areaId = 6L, itemId = 99L, extraItemIds = listOf(10L), picture = "https://yuanshen.site/2.jpg"),
            // Hidden marker excluded
            marker(3L, areaId = 6L, itemId = 10L, picture = "https://yuanshen.site/3.jpg"),
            // Unrelated item excluded
            marker(4L, areaId = 6L, itemId = 55L, picture = "https://yuanshen.site/4.jpg")
        )

        val plan = MarkerPicturePlanner.planDownload(
            markers = markers,
            mode = PictureSyncScopeMode.ACTIVE_PRESETS,
            selectedAreaIds = emptySet(),
            allowedItemIds = setOf(10L),
            collectedIds = emptySet(),
            hiddenIds = setOf(3L),
            skipCollected = true,
            isCached = { url -> url.endsWith("1.jpg") }
        )

        assertEquals(2, plan.matchingMarkers)
        assertEquals(2, plan.totalUniqueUrls)
        assertEquals(1, plan.alreadyCachedCount)
        assertEquals(1, plan.toDownloadCount)
        assertEquals(PictureSyncPlan.ESTIMATED_BYTES_PER_WEBP, plan.estimatedBytes)
    }

    @Test
    fun `planDownload in REGIONS mode supports optional preset intersection and skipCollected toggle`() {
        val markers = listOf(
            marker(1L, areaId = 6L, itemId = 10L, picture = "https://yuanshen.site/md_oculus.jpg"),
            marker(2L, areaId = 7L, itemId = 20L, picture = "https://yuanshen.site/md_chest.jpg"),
            marker(3L, areaId = 2L, itemId = 10L, picture = "https://yuanshen.site/ly_oculus.jpg")
        )

        val regionOnly = MarkerPicturePlanner.planDownload(
            markers = markers,
            mode = PictureSyncScopeMode.REGIONS,
            selectedAreaIds = setOf(5L, 6L, 7L),
            allowedItemIds = null,
            collectedIds = setOf(2L),
            hiddenIds = emptySet(),
            skipCollected = false,
            isCached = { false }
        )
        assertEquals(2, regionOnly.totalUniqueUrls)

        val regionAndPreset = MarkerPicturePlanner.planDownload(
            markers = markers,
            mode = PictureSyncScopeMode.REGIONS,
            selectedAreaIds = setOf(5L, 6L, 7L),
            allowedItemIds = setOf(10L),
            collectedIds = emptySet(),
            hiddenIds = emptySet(),
            skipCollected = true,
            isCached = { false }
        )
        assertEquals(listOf("https://yuanshen.site/md_oculus.jpg"), regionAndPreset.urls)
    }

    @Test
    fun `shardedRelativePath is deterministic two-hex bucket and validates URLs`() {
        val p1 = MarkerPictureLoader.shardedRelativePath("https://yuanshen.site/comment_png/1.jpg")
        val p2 = MarkerPictureLoader.shardedRelativePath("  https://yuanshen.site/comment_png/1.jpg  ")
        assertEquals(p1, p2)
        assertTrue(p1.matches(Regex("^[0-9a-f]{2}/[0-9a-f]{64}\\.webp$")))
        assertTrue(MarkerPictureLoader.isValidUrl("https://oss.yuanshen.site/a.png"))
        assertFalse(MarkerPictureLoader.isValidUrl(""))
        assertFalse(MarkerPictureLoader.isValidUrl("file:///etc/passwd"))
    }

    @Test
    fun `isRetryableHttpCode distinguishes transient from permanent errors`() {
        assertTrue(MarkerPictureLoader.isRetryableHttpCode(-1))
        assertTrue(MarkerPictureLoader.isRetryableHttpCode(408))
        assertTrue(MarkerPictureLoader.isRetryableHttpCode(429))
        assertTrue(MarkerPictureLoader.isRetryableHttpCode(500))
        assertTrue(MarkerPictureLoader.isRetryableHttpCode(503))
        assertFalse(MarkerPictureLoader.isRetryableHttpCode(400))
        assertFalse(MarkerPictureLoader.isRetryableHttpCode(403))
        assertFalse(MarkerPictureLoader.isRetryableHttpCode(404))
        assertFalse(MarkerPictureLoader.isRetryableHttpCode(200))
    }

    @Test
    fun `runSyncWithAutoRetry recovers transient failures and skips non-retryable ones`() = runBlocking {
        val attempts = ConcurrentHashMap<String, AtomicInteger>()
        val delays = mutableListOf<Long>()
        val states = mutableListOf<PictureSyncState>()
        val urls = listOf("ok", "flaky1", "flaky2", "perm404", "cached")

        MarkerPictureSyncManager.runSyncWithAutoRetry(
            scopeLabel = "test",
            urls = urls,
            downloader = { url ->
                val n = attempts.computeIfAbsent(url) { AtomicInteger(0) }.incrementAndGet()
                when (url) {
                    "ok" -> PictureDownloadResult(PictureDownloadOutcome.DOWNLOADED, 100L)
                    "cached" -> PictureDownloadResult(PictureDownloadOutcome.ALREADY_CACHED)
                    "perm404" -> PictureDownloadResult(PictureDownloadOutcome.FAILED, retryable = false)
                    "flaky1" -> if (n < 2) PictureDownloadResult(PictureDownloadOutcome.FAILED, retryable = true)
                    else PictureDownloadResult(PictureDownloadOutcome.DOWNLOADED, 200L)
                    "flaky2" -> if (n < 3) PictureDownloadResult(PictureDownloadOutcome.RATE_LIMITED, retryable = true)
                    else PictureDownloadResult(PictureDownloadOutcome.DOWNLOADED, 300L)
                    else -> PictureDownloadResult(PictureDownloadOutcome.FAILED, retryable = false)
                }
            },
            onState = { states.add(it) },
            delayFn = { ms -> delays.add(ms) },
            pacingMs = 0L,
            rateLimitBackoffMs = 0L,
            retryDelaysMs = longArrayOf(1000L, 2000L, 3000L),
            maxRetryPasses = 3,
            maxConsecutiveRateLimits = 8
        )

        assertEquals(1, attempts["ok"]!!.get())
        assertEquals(1, attempts["cached"]!!.get())
        assertEquals(1, attempts["perm404"]!!.get())
        assertEquals(2, attempts["flaky1"]!!.get())
        assertEquals(3, attempts["flaky2"]!!.get())
        assertEquals(listOf(1000L, 2000L), delays)

        val finalState = states.last()
        assertFalse(finalState.running)
        assertEquals(5, finalState.total)
        assertEquals(5, finalState.processed)
        assertEquals(3, finalState.downloaded)
        assertEquals(1, finalState.skippedCached)
        assertEquals(1, finalState.failed)
        assertEquals(2, finalState.recoveredByRetry)
        assertEquals(600L, finalState.bytesAdded)
    }

    @Test
    fun `runSyncWithAutoRetry stops cleanly on sustained rate limiting`() = runBlocking {
        val states = mutableListOf<PictureSyncState>()
        val urls = (1..10).map { "u$it" }
        MarkerPictureSyncManager.runSyncWithAutoRetry(
            scopeLabel = "rl",
            urls = urls,
            downloader = { PictureDownloadResult(PictureDownloadOutcome.RATE_LIMITED, retryable = true) },
            onState = { states.add(it) },
            delayFn = {},
            pacingMs = 0L,
            rateLimitBackoffMs = 0L,
            retryDelaysMs = longArrayOf(1000L),
            maxRetryPasses = 2,
            maxConsecutiveRateLimits = 2
        )
        val finalState = states.last()
        assertFalse(finalState.running)
        assertTrue(finalState.errorText != null)
        assertTrue(finalState.statusText!!.contains("лимит сервера"))
    }
}
