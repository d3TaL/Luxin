package io.github.d3tal.luxin.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

object MarkerSources {
    const val KONGYING = "kongying"
}

object LocalizedEntityTypes {
    const val ITEM = "item"
    const val ITEM_TYPE = "item_type"
    const val AREA = "area"
    const val MARKER = "marker"
}

object LocalizationSources {
    const val MANUAL = "manual"
    const val GAME_TEXTMAP = "game_textmap"
    const val KONGYING = "kongying"
}

/** Collected marker progress, keyed strictly by (source, Kongying markerId). */
@Entity(
    tableName = "progress",
    primaryKeys = ["source", "markerId"]
)
data class ProgressEntity(
    val source: String = MarkerSources.KONGYING,
    val markerId: Long,
    val collectedAt: Long
)

/** Permanently hidden ("not interested") markers, keyed by (source, Kongying markerId). */
@Entity(
    tableName = "hidden_markers",
    primaryKeys = ["source", "markerId"]
)
data class HiddenMarkerEntity(
    val source: String = MarkerSources.KONGYING,
    val markerId: Long,
    val hiddenAt: Long
)

/** Named filter preset toggled from the in-game overlay and edited in the app. */
@Entity(tableName = "filter_presets")
data class FilterPresetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val enabled: Boolean = false,
    val sortOrder: Int = 0,
    val createdAt: Long = 0L
)

/** Item membership of a filter preset, referencing Kongying itemId directly. */
@Entity(
    tableName = "filter_preset_items",
    primaryKeys = ["presetId", "kongyingItemId"],
    foreignKeys = [
        ForeignKey(
            entity = FilterPresetEntity::class,
            parentColumns = ["id"],
            childColumns = ["presetId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["presetId"]),
        Index(value = ["kongyingItemId"])
    ]
)
data class FilterPresetItemEntity(
    val presetId: Long,
    val kongyingItemId: Long
)

/** Localized display names decoupled from stable Kongying IDs. */
@Entity(
    tableName = "localized_names",
    primaryKeys = ["entityType", "kongyingId", "locale"]
)
data class LocalizedNameEntity(
    val entityType: String,
    val kongyingId: Long,
    val locale: String = "ru",
    val name: String,
    val source: String = LocalizationSources.MANUAL
)
