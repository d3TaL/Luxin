package io.github.d3tal.luxin.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Room migrations for `luxin_user_data.db`.
 *
 * v1 → v2 (Stage 6A.1): `progress.origin TEXT NOT NULL`. The table is rebuilt instead of
 * `ALTER TABLE ... DEFAULT` so the resulting schema matches what Room generates for
 * [ProgressEntity] exactly (no SQL default), and all pre-existing rows become `manual`.
 */
object LuxinMigrations {

    /** Statements are exposed for unit tests; executed in order inside Room's migration transaction. */
    val MIGRATION_1_2_STATEMENTS: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS `progress_new` (" +
            "`source` TEXT NOT NULL, " +
            "`markerId` INTEGER NOT NULL, " +
            "`collectedAt` INTEGER NOT NULL, " +
            "`origin` TEXT NOT NULL, " +
            "PRIMARY KEY(`source`, `markerId`))",
        "INSERT INTO `progress_new` (`source`, `markerId`, `collectedAt`, `origin`) " +
            "SELECT `source`, `markerId`, `collectedAt`, '${ProgressOrigins.MANUAL}' FROM `progress`",
        "DROP TABLE `progress`",
        "ALTER TABLE `progress_new` RENAME TO `progress`"
    )

    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (sql in MIGRATION_1_2_STATEMENTS) db.execSQL(sql)
        }
    }

    /** v2 → v3: add `wish_accounts` and `wish_records` tables for the Wish Counter. */
    val MIGRATION_2_3_STATEMENTS: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS `wish_accounts` (" +
            "`uid` TEXT NOT NULL, " +
            "`label` TEXT NOT NULL, " +
            "`serverTimeZoneOffset` INTEGER NOT NULL, " +
            "`lastSyncedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`uid`))",
        "CREATE TABLE IF NOT EXISTS `wish_records` (" +
            "`uid` TEXT NOT NULL, " +
            "`recordId` TEXT NOT NULL, " +
            "`bannerGroup` TEXT NOT NULL, " +
            "`rawGachaType` TEXT NOT NULL, " +
            "`itemKey` TEXT NOT NULL, " +
            "`nameRu` TEXT NOT NULL, " +
            "`nameEn` TEXT NOT NULL, " +
            "`itemType` TEXT NOT NULL, " +
            "`rarity` INTEGER NOT NULL, " +
            "`time` TEXT NOT NULL, " +
            "`orderInBatch` INTEGER NOT NULL, " +
            "`source` TEXT NOT NULL, " +
            "`hasRealId` INTEGER NOT NULL, " +
            "PRIMARY KEY(`uid`, `recordId`))",
        "CREATE INDEX IF NOT EXISTS `index_wish_records_uid_bannerGroup_time_recordId` " +
            "ON `wish_records` (`uid`, `bannerGroup`, `time`, `recordId`)"
    )

    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (sql in MIGRATION_2_3_STATEMENTS) db.execSQL(sql)
        }
    }

    /** v3 → v4: add `filter_preset_keys` and `active_broad_filters` for broad marker filters. */
    val MIGRATION_3_4_STATEMENTS: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS `filter_preset_keys` (" +
            "`presetId` INTEGER NOT NULL, " +
            "`filterKey` TEXT NOT NULL, " +
            "PRIMARY KEY(`presetId`, `filterKey`), " +
            "FOREIGN KEY(`presetId`) REFERENCES `filter_presets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_filter_preset_keys_presetId` ON `filter_preset_keys` (`presetId`)",
        "CREATE INDEX IF NOT EXISTS `index_filter_preset_keys_filterKey` ON `filter_preset_keys` (`filterKey`)",
        "CREATE TABLE IF NOT EXISTS `active_broad_filters` (" +
            "`filterKey` TEXT NOT NULL, " +
            "`updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`filterKey`))"
    )

    val MIGRATION_3_4: Migration = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (sql in MIGRATION_3_4_STATEMENTS) db.execSQL(sql)
        }
    }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
}
