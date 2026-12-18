package io.github.d3tal.luxin.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

object MarkerSources {
    const val KONGYING = "kongying"
}

/**
 * Where a progress mark came from (`progress.origin`, Room v2, Stage 6A.1).
 * `manual` — marked by the user in the overlay/app; `import_<providerId>` — added by an importer.
 */
object ProgressOrigins {
    const val MANUAL = "manual"
    const val IMPORT_PREFIX = "import_"
    const val IMPORT_KONGYING = "import_kongying"
    const val IMPORT_APPSAMPLE = "import_appsample"

    fun forProvider(providerId: String): String {
        val clean = providerId.trim().lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_')
        return if (clean.isEmpty()) MANUAL else IMPORT_PREFIX + clean
    }

    fun isImport(origin: String): Boolean = origin.startsWith(IMPORT_PREFIX)

    /** Sanitises an origin read from a backup file; unknown or blank values fall back to `manual`. */
    fun normalize(raw: String?): String {
        val value = raw?.trim()?.lowercase().orEmpty()
        if (value == MANUAL) return MANUAL
        if (value.startsWith(IMPORT_PREFIX) && value.length > IMPORT_PREFIX.length) {
            return forProvider(value.removePrefix(IMPORT_PREFIX))
        }
        return MANUAL
    }

    /** Human-readable source label for UI ("Из импорта: AppSample"). */
    fun label(origin: String): String = when (origin) {
        MANUAL -> "Вручную"
        IMPORT_KONGYING -> "Kongying"
        IMPORT_APPSAMPLE -> "AppSample"
        else -> origin.removePrefix(IMPORT_PREFIX).replaceFirstChar { it.uppercase() }
    }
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
    val collectedAt: Long,
    val origin: String = ProgressOrigins.MANUAL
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
