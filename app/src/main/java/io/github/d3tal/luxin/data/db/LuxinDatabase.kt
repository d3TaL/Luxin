package io.github.d3tal.luxin.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ProgressEntity::class,
        HiddenMarkerEntity::class,
        FilterPresetEntity::class,
        FilterPresetItemEntity::class,
        FilterPresetKeyEntity::class,
        ActiveBroadFilterEntity::class,
        LocalizedNameEntity::class,
        WishAccountEntity::class,
        WishRecordEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class LuxinDatabase : RoomDatabase() {
    abstract fun progressDao(): ProgressDao
    abstract fun hiddenMarkerDao(): HiddenMarkerDao
    abstract fun filterPresetDao(): FilterPresetDao
    abstract fun activeBroadFilterDao(): ActiveBroadFilterDao
    abstract fun localizedNameDao(): LocalizedNameDao
    abstract fun wishDao(): WishDao

    companion object {
        private const val DB_NAME = "luxin_user_data.db"

        @Volatile
        private var instance: LuxinDatabase? = null

        fun getInstance(context: Context): LuxinDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    LuxinDatabase::class.java,
                    DB_NAME
                ).addMigrations(*LuxinMigrations.ALL).build().also { instance = it }
            }
        }
    }
}
