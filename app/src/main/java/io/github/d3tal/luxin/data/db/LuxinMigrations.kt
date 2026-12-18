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

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2)
}
