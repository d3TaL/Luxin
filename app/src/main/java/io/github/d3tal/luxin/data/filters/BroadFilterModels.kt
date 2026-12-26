package io.github.d3tal.luxin.data.filters

import kotlinx.serialization.Serializable

/**
 * Declarative matching rule binding a broad marker filter to Kongying items.
 *
 * Semantics:
 * - Every non-empty constraint (`includeTypeIds`, `excludeTypeIds`, `excludeExactZh`, `excludeContainsZh`)
 *   must pass.
 * - If any positive selector (`explicitItemIds`, `iconIds`, `exactZh`, `containsZh`) is non-empty,
 *   at least ONE of them must match the item.
 * - If all positive selectors are empty, `includeTypeIds` alone selects all matching items
 *   (e.g. "all puzzles in typeId=11 except explicit exclusions" or "all local specialties in typeId=3").
 */
@Serializable
data class BroadFilterRule(
    val includeTypeIds: List<Long> = emptyList(),
    val excludeTypeIds: List<Long> = emptyList(),
    val explicitItemIds: List<Long> = emptyList(),
    val iconIds: List<Long> = emptyList(),
    val exactZh: List<String> = emptyList(),
    val containsZh: List<String> = emptyList(),
    val excludeExactZh: List<String> = emptyList(),
    val excludeContainsZh: List<String> = emptyList()
)

@Serializable
data class BroadFilterGroup(
    val key: String,
    val titleRu: String,
    val titleEn: String = "",
    val sort: Int = 0
)

@Serializable
data class BroadFilterDefinition(
    val key: String,
    val group: String,
    val titleRu: String,
    val titleEn: String = "",
    val iconKey: String = "o77",
    val isBroad: Boolean = false,
    val featured: Boolean = false,
    val typeCodes: List<String> = emptyList(),
    val children: List<String> = emptyList(),
    val rules: List<BroadFilterRule> = emptyList()
)

@Serializable
data class BroadFilterCatalogPayload(
    val schemaVersion: Int = 1,
    val description: String = "",
    val groups: List<BroadFilterGroup> = emptyList(),
    val filters: List<BroadFilterDefinition> = emptyList()
)
