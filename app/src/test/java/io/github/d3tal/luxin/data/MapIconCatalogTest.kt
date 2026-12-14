package io.github.d3tal.luxin.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MapIconCatalogTest {

    private fun assetsDir(): File {
        val candidates = listOf(
            File("src/main/assets/map_icons"),
            File("app/src/main/assets/map_icons")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate map_icons assets dir from ${File(".").absolutePath}")
    }

    @Test
    fun `bundled type_names and kongying_icon_map parse cleanly and all referenced PNGs exist`() {
        val dir = assetsDir()
        val typeNamesFile = File(dir, "type_names.json")
        val mapFile = File(dir, "kongying_icon_map.json")
        val iconsDir = File(dir, "icons")

        assertTrue("type_names.json missing", typeNamesFile.isFile)
        assertTrue("kongying_icon_map.json missing", mapFile.isFile)
        assertTrue("icons directory missing", iconsDir.isDirectory)

        val catalog = MapIconCatalog.parse(
            typeNamesFile.readText(Charsets.UTF_8),
            mapFile.readText(Charsets.UTF_8)
        )

        assertTrue("Expected > 400 dictionary entries", catalog.typeNames.size > 400)
        assertTrue("Expected > 1000 mapped Kongying iconIds", catalog.iconIdToKey.size > 1000)

        // Verify every referenced icon key actually exists as a bundled PNG file.
        val referencedKeys = buildSet {
            addAll(catalog.iconIdToKey.values)
            addAll(catalog.typeFallback.values)
            add(catalog.defaultKey)
        }
        val missing = referencedKeys.filterNot { key -> File(iconsDir, "$key.png").isFile }
        assertTrue("Missing PNG assets for mapped keys: $missing", missing.isEmpty())
    }

    @Test
    fun `core Kongying icons resolve to expected map pins`() {
        val dir = assetsDir()
        val catalog = MapIconCatalog.parse(
            File(dir, "type_names.json").readText(Charsets.UTF_8),
            File(dir, "kongying_icon_map.json").readText(Charsets.UTF_8)
        )

        assertEquals("o5", catalog.resolveKey(4L))   // Anemoculus
        assertEquals("o17", catalog.resolveKey(6L))  // Common Chest
        assertEquals("o44", catalog.resolveKey(8L))  // Exquisite Chest
        assertEquals("o45", catalog.resolveKey(15L)) // Precious Chest
        assertEquals("o3", catalog.resolveKey(49L))  // Teleport Waypoint
        assertEquals("o16", catalog.resolveKey(60L)) // Crystal Chunk
        assertEquals("o160", catalog.resolveKey(94L)) // Sweet Flower
        assertEquals("o161", catalog.resolveKey(96L)) // Mint
        assertEquals("o403", catalog.resolveKey(315L)) // Dendroculus
        assertEquals("o508", catalog.resolveKey(625L)) // Hydroculus
        assertEquals("o626", catalog.resolveKey(814L)) // Pyroculus
        assertEquals("o694", catalog.resolveKey(1167L)) // Lunoculus
        assertEquals("o833", catalog.resolveKey(153L)) // Cryoculus

        assertEquals("Anemoculus", catalog.nameForIconId(4L))
        assertEquals("Common Chest", catalog.nameForIconId(6L))
        assertEquals("Cryoculus", catalog.nameForIconId(153L))
        assertEquals("Lunoculus", catalog.nameForIconId(1167L))
        assertNotNull(catalog.nameForKey(catalog.defaultKey))
    }

    @Test
    fun `unknown iconId falls back to typeFallback and then defaultKey`() {
        val catalog = MapIconCatalog(
            typeNames = mapOf("o17" to "Common Chest", "o77" to "Mini Puzzle"),
            iconIdToKey = mapOf(6L to "o17"),
            typeFallback = mapOf(9L to "o17"),
            defaultKey = "o77"
        )

        assertEquals("o17", catalog.resolveKey(6L))
        assertEquals("o17", catalog.resolveKey(999999L, fallbackTypeId = 9L))
        assertEquals("o77", catalog.resolveKey(999999L, fallbackTypeId = 123L))
        assertEquals("o77", catalog.resolveKey(999999L))
    }
}
