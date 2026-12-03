package io.github.d3tal.luxin.data

import org.junit.Test
import org.junit.Assert.*

class KongyingMarkerStoreTest {

    private fun marker(
        id: Long,
        space: String = "twt702",
        x: Double = 100.0,
        y: Double = 200.0
    ): LocalMarkerRecord =
        LocalMarkerRecord(
            id = id,
            title = "marker $id",
            x = x,
            y = y,
            itemId = id,
            iconId = 1L,
            areaId = 1L,
            space = space,
            isUnderground = false,
            levels = emptyList()
        )

    @Test
    fun `replaceAll rebuilds space index`() {
        KongyingMarkerStore.replaceAll(listOf(
            marker(1, "twt702"),
            marker(2, "twt702"),
            marker(3, "kzsd2"),
        ))

        assertEquals(3, KongyingMarkerStore.size)
        assertEquals(2, KongyingMarkerStore.markersForSpace("twt702").size)
        assertEquals(1, KongyingMarkerStore.markersForSpace("kzsd2").size)
        assertEquals(0, KongyingMarkerStore.markersForSpace("nonexistent").size)
    }

    @Test
    fun `upsert updates existing record`() {
        KongyingMarkerStore.replaceAll(listOf(marker(1, "twt702", 100.0, 200.0)))

        KongyingMarkerStore.upsert(marker(1, "twt702", 999.0, 888.0))

        val updated = KongyingMarkerStore.markerById(1)
        requireNotNull(updated)
        assertEquals(999.0, updated.x, 0.001)
        assertEquals(888.0, updated.y, 0.001)
        assertEquals(1, KongyingMarkerStore.markersForSpace("twt702").size)
    }

    @Test
    fun `upsert moves marker between spaces`() {
        KongyingMarkerStore.replaceAll(listOf(marker(1, "twt702")))

        KongyingMarkerStore.upsert(marker(1, "kzsd2"))

        assertEquals(0, KongyingMarkerStore.markersForSpace("twt702").size)
        assertEquals(1, KongyingMarkerStore.markersForSpace("kzsd2").size)
        assertEquals(1, KongyingMarkerStore.size)
    }

    @Test
    fun `remove deletes from space index`() {
        KongyingMarkerStore.replaceAll(listOf(
            marker(1, "twt702"),
            marker(2, "twt702"),
            marker(3, "kzsd2"),
        ))

        KongyingMarkerStore.remove(2)

        assertEquals(2, KongyingMarkerStore.size)
        assertEquals(1, KongyingMarkerStore.markersForSpace("twt702").size)
        assertEquals(1, KongyingMarkerStore.markersForSpace("kzsd2").size)
        assertFalse(KongyingMarkerStore.markersForSpace("twt702").any { it.id == 2L })
    }

    @Test
    fun `remove cleans up empty space indexes`() {
        KongyingMarkerStore.replaceAll(listOf(marker(1, "twt702")))

        KongyingMarkerStore.remove(1)

        assertEquals(0, KongyingMarkerStore.size)
        assertEquals(0, KongyingMarkerStore.markersForSpace("twt702").size)
    }

    @Test
    fun `allMarkers returns copy`() {
        KongyingMarkerStore.replaceAll(listOf(marker(1, "twt702"), marker(2, "kzsd2")))

        assertEquals(2, KongyingMarkerStore.allMarkers.value.size)
    }

    @Test
    fun `markersInRect queries 1024x1024 spatial grid across negative and positive cells`() {
        KongyingMarkerStore.replaceAll(listOf(
            marker(1, "twt702", -2050.0, -1030.0), // cell (-3, -2)
            marker(2, "twt702", -1024.0, -1.0),    // cell (-1, -1)
            marker(3, "twt702", 0.0, 0.0),         // cell (0, 0)
            marker(4, "twt702", 1024.0, 1024.0),   // cell (1, 1)
            marker(5, "twt702", 4500.0, -3200.0),  // cell (4, -4)
            marker(6, "kzsd2", 0.0, 0.0),          // other space at same coordinates
        ))

        val mid = KongyingMarkerStore.markersInRect("TWT702", -1024.0, -10.0, 1024.0, 1024.0)
        assertEquals(setOf(2L, 3L, 4L), mid.map { it.id }.toSet())

        val neg = KongyingMarkerStore.markersInRect("twt702", -2100.0, -1100.0, -2000.0, -1000.0)
        assertEquals(listOf(1L), neg.map { it.id })

        val disjoint = KongyingMarkerStore.markersInRect("twt702", 9000.0, 9000.0, 9500.0, 9500.0)
        assertTrue(disjoint.isEmpty())
    }

    @Test
    fun `markersInRect reflects upsert coordinate moves and removals`() {
        KongyingMarkerStore.replaceAll(listOf(marker(1, "twt702", 100.0, 200.0)))
        assertEquals(listOf(1L), KongyingMarkerStore.markersInRect("twt702", 0.0, 0.0, 500.0, 500.0).map { it.id })

        KongyingMarkerStore.upsert(marker(1, "twt702", 3500.0, -2500.0))
        assertTrue(KongyingMarkerStore.markersInRect("twt702", 0.0, 0.0, 500.0, 500.0).isEmpty())
        assertEquals(listOf(1L), KongyingMarkerStore.markersInRect("twt702", 3000.0, -3000.0, 4000.0, -2000.0).map { it.id })

        KongyingMarkerStore.remove(1)
        assertTrue(KongyingMarkerStore.markersInRect("twt702", 3000.0, -3000.0, 4000.0, -2000.0).isEmpty())
    }

    @Test
    fun `markersInRect ignores non-finite records and invalid bounds`() {
        KongyingMarkerStore.replaceAll(listOf(
            marker(1, "twt702", Double.NaN, 10.0),
            marker(2, "twt702", Double.MAX_VALUE, 10.0),
            marker(3, "twt702", 50.0, 50.0),
        ))

        assertEquals(listOf(3L), KongyingMarkerStore.markersInRect("twt702", 0.0, 0.0, 100.0, 100.0).map { it.id })
        assertTrue(KongyingMarkerStore.markersInRect("twt702", Double.NaN, 0.0, 100.0, 100.0).isEmpty())
    }
}
