package io.github.d3tal.luxin.data

import io.github.d3tal.luxin.data.db.LocalizedEntityTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalizedNameResolverTest {

    private fun assetsFile(name: String): File {
        val candidates = listOf(
            File("src/main/assets/map_icons/$name"),
            File("app/src/main/assets/map_icons/$name")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate asset $name from ${File(".").absolutePath}")
    }

    @Test
    fun `bundled RU localization dictionary parses and translates core items and areas`() {
        val ruCatalog = RuLocalizationCatalog.parse(assetsFile("kongying_ru_names.json").readText(Charsets.UTF_8))
        assertTrue("Expected > 700 RU translations", ruCatalog.chsToRu.size > 700)
        assertEquals("Анемокул", ruCatalog.lookupChsToRu("散失的风神瞳"))
        assertEquals("Обычный сундук", ruCatalog.lookupChsToRu("普通的宝箱"))
        assertEquals("Мондштадт", ruCatalog.areasById[5L])
        assertEquals("Сундуки", ruCatalog.itemTypesById[9L])
    }

    @Test
    fun `resolveItemName respects manual override over RU dictionary over English over Kongying CHS`() {
        val ruCatalog = RuLocalizationCatalog(
            chsToRu = mapOf("散失的风神瞳" to "Анемокул"),
            areasById = emptyMap(),
            itemTypesById = emptyMap()
        )
        val iconCatalog = MapIconCatalog(
            typeNames = mapOf("o5" to "Anemoculus", "o17" to "Common Chest"),
            iconIdToKey = mapOf(4L to "o5", 99L to "o17"),
            typeFallback = emptyMap(),
            defaultKey = "o77"
        )

        val oculus = KongyingItem(id = 6L, name = "散失的风神瞳", areaId = 6L, iconId = 4L)
        val manual = mapOf((LocalizedEntityTypes.ITEM to 6L) to "Мой Анемокул")

        // 1. Manual override wins
        assertEquals("Мой Анемокул", LocalizedNameResolver.resolveItemName(oculus, manual, ruCatalog, iconCatalog))
        // 2. Bundled RU wins when no manual override
        assertEquals("Анемокул", LocalizedNameResolver.resolveItemName(oculus, emptyMap(), ruCatalog, iconCatalog))
        // 3. English type_names fallback when CHS not in RU dictionary
        val unknownRu = KongyingItem(id = 50L, name = "未知箱子", areaId = 6L, iconId = 99L)
        assertEquals("Common Chest", LocalizedNameResolver.resolveItemName(unknownRu, emptyMap(), ruCatalog, iconCatalog))
        // 4. Raw Kongying CHS fallback when unmapped everywhere
        val rawOnly = KongyingItem(id = 51L, name = "神秘点位", areaId = 6L, iconId = 77777L)
        assertEquals("神秘点位", LocalizedNameResolver.resolveItemName(rawOnly, emptyMap(), ruCatalog, iconCatalog))
    }
}
