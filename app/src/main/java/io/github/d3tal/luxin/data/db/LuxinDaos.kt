package io.github.d3tal.luxin.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** Row of `SELECT origin, COUNT(*)` over progress. */
data class OriginCount(
    val origin: String,
    val count: Int
)

/** Row of `SELECT markerId, origin` over progress. */
data class MarkerOriginRow(
    val markerId: Long,
    val origin: String
)

data class PresetWithItems(
    @Embedded val preset: FilterPresetEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "presetId"
    )
    val items: List<FilterPresetItemEntity>,
    @Relation(
        parentColumn = "id",
        entityColumn = "presetId"
    )
    val filterKeys: List<FilterPresetKeyEntity> = emptyList()
)

@Dao
interface ProgressDao {
    @Query("SELECT markerId FROM progress WHERE source = :source")
    fun observeMarkerIds(source: String = MarkerSources.KONGYING): Flow<List<Long>>

    @Query("SELECT * FROM progress WHERE source = :source ORDER BY markerId ASC")
    suspend fun getAll(source: String = MarkerSources.KONGYING): List<ProgressEntity>

    @Query("SELECT markerId, origin FROM progress WHERE source = :source")
    fun observeMarkerOrigins(source: String = MarkerSources.KONGYING): Flow<List<MarkerOriginRow>>

    @Query("SELECT origin, COUNT(*) AS count FROM progress WHERE source = :source GROUP BY origin")
    fun observeOriginCounts(source: String = MarkerSources.KONGYING): Flow<List<OriginCount>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<ProgressEntity>)

    @Query("DELETE FROM progress WHERE source = :source AND markerId = :markerId")
    suspend fun delete(source: String, markerId: Long)

    @Query("DELETE FROM progress WHERE source = :source")
    suspend fun clearSource(source: String = MarkerSources.KONGYING)

    @Transaction
    suspend fun replaceAll(source: String, items: List<ProgressEntity>) {
        clearSource(source)
        if (items.isNotEmpty()) upsertAll(items)
    }
}

@Dao
interface HiddenMarkerDao {
    @Query("SELECT markerId FROM hidden_markers WHERE source = :source")
    fun observeMarkerIds(source: String = MarkerSources.KONGYING): Flow<List<Long>>

    @Query("SELECT * FROM hidden_markers WHERE source = :source ORDER BY markerId ASC")
    suspend fun getAll(source: String = MarkerSources.KONGYING): List<HiddenMarkerEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<HiddenMarkerEntity>)

    @Query("DELETE FROM hidden_markers WHERE source = :source AND markerId = :markerId")
    suspend fun delete(source: String, markerId: Long)

    @Query("DELETE FROM hidden_markers WHERE source = :source")
    suspend fun clearSource(source: String = MarkerSources.KONGYING)

    @Transaction
    suspend fun replaceAll(source: String, items: List<HiddenMarkerEntity>) {
        clearSource(source)
        if (items.isNotEmpty()) upsertAll(items)
    }
}

@Dao
interface FilterPresetDao {
    @Transaction
    @Query("SELECT * FROM filter_presets ORDER BY sortOrder ASC, id ASC")
    fun observeAllWithItems(): Flow<List<PresetWithItems>>

    @Transaction
    @Query("SELECT * FROM filter_presets ORDER BY sortOrder ASC, id ASC")
    suspend fun getAllWithItems(): List<PresetWithItems>

    @Query("SELECT COUNT(*) FROM filter_presets")
    suspend fun countPresets(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPreset(preset: FilterPresetEntity): Long

    @Update
    suspend fun updatePreset(preset: FilterPresetEntity)

    @Query("UPDATE filter_presets SET enabled = :enabled WHERE id = :presetId")
    suspend fun setPresetEnabled(presetId: Long, enabled: Boolean)

    @Query("UPDATE filter_presets SET enabled = 0")
    suspend fun disableAllPresets()

    @Query("DELETE FROM filter_presets WHERE id = :presetId")
    suspend fun deletePreset(presetId: Long)

    @Query("DELETE FROM filter_presets")
    suspend fun clearAllPresets()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPresetItems(items: List<FilterPresetItemEntity>)

    @Query("DELETE FROM filter_preset_items WHERE presetId = :presetId")
    suspend fun deletePresetItems(presetId: Long)

    @Transaction
    suspend fun replacePresetItems(presetId: Long, itemIds: Collection<Long>) {
        deletePresetItems(presetId)
        if (itemIds.isNotEmpty()) {
            insertPresetItems(itemIds.distinct().map { FilterPresetItemEntity(presetId, it) })
        }
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPresetKeys(keys: List<FilterPresetKeyEntity>)

    @Query("DELETE FROM filter_preset_keys WHERE presetId = :presetId")
    suspend fun deletePresetKeys(presetId: Long)

    @Transaction
    suspend fun replacePresetKeys(presetId: Long, filterKeys: Collection<String>) {
        deletePresetKeys(presetId)
        if (filterKeys.isNotEmpty()) {
            insertPresetKeys(
                filterKeys.map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .map { FilterPresetKeyEntity(presetId, it) }
            )
        }
    }
}

@Dao
interface ActiveBroadFilterDao {
    @Query("SELECT filterKey FROM active_broad_filters ORDER BY filterKey ASC")
    fun observeKeys(): Flow<List<String>>

    @Query("SELECT filterKey FROM active_broad_filters ORDER BY filterKey ASC")
    suspend fun getKeys(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ActiveBroadFilterEntity>)

    @Query("DELETE FROM active_broad_filters")
    suspend fun clearAll()

    @Transaction
    suspend fun replaceAll(keys: Collection<String>, nowMs: Long = System.currentTimeMillis()) {
        clearAll()
        val clean = keys.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (clean.isNotEmpty()) {
            upsertAll(clean.map { ActiveBroadFilterEntity(it, nowMs) })
        }
    }
}

@Dao
interface LocalizedNameDao {
    @Query("SELECT * FROM localized_names")
    fun observeAll(): Flow<List<LocalizedNameEntity>>

    @Query("SELECT * FROM localized_names")
    suspend fun getAll(): List<LocalizedNameEntity>

    @Query("SELECT * FROM localized_names WHERE source = :source")
    suspend fun getBySource(source: String): List<LocalizedNameEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: LocalizedNameEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<LocalizedNameEntity>)

    @Query("DELETE FROM localized_names WHERE entityType = :entityType AND kongyingId = :kongyingId AND locale = :locale")
    suspend fun delete(entityType: String, kongyingId: Long, locale: String)

    @Query("DELETE FROM localized_names WHERE source = :source")
    suspend fun clearBySource(source: String)
}

@Dao
interface WishDao {
    @Query("SELECT * FROM wish_accounts ORDER BY lastSyncedAt DESC, uid ASC")
    fun observeAccounts(): Flow<List<WishAccountEntity>>

    @Query("SELECT * FROM wish_accounts ORDER BY lastSyncedAt DESC, uid ASC")
    suspend fun getAllAccounts(): List<WishAccountEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAccount(account: WishAccountEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAccounts(accounts: List<WishAccountEntity>)

    @Query("DELETE FROM wish_accounts WHERE uid = :uid")
    suspend fun deleteAccount(uid: String)

    @Query("DELETE FROM wish_accounts")
    suspend fun clearAllAccounts()

    @Query("SELECT * FROM wish_records ORDER BY time ASC, orderInBatch ASC, recordId ASC")
    fun observeAllRecords(): Flow<List<WishRecordEntity>>

    @Query("SELECT * FROM wish_records ORDER BY time ASC, orderInBatch ASC, recordId ASC")
    suspend fun getAllRecords(): List<WishRecordEntity>

    @Query("SELECT * FROM wish_records WHERE uid = :uid ORDER BY time ASC, orderInBatch ASC, recordId ASC")
    suspend fun getRecordsForUid(uid: String): List<WishRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecords(records: List<WishRecordEntity>)

    @Query("DELETE FROM wish_records WHERE uid = :uid AND recordId IN (:recordIds)")
    suspend fun deleteRecordsByIds(uid: String, recordIds: List<String>)

    @Query("DELETE FROM wish_records WHERE uid = :uid")
    suspend fun clearRecordsForUid(uid: String)

    @Query("DELETE FROM wish_records")
    suspend fun clearAllRecords()

    @Transaction
    suspend fun replaceUidRecords(account: WishAccountEntity, records: List<WishRecordEntity>) {
        upsertAccount(account)
        clearRecordsForUid(account.uid)
        if (records.isNotEmpty()) upsertRecords(records)
    }

    @Transaction
    suspend fun replaceAll(accounts: List<WishAccountEntity>, records: List<WishRecordEntity>) {
        clearAllRecords()
        clearAllAccounts()
        if (accounts.isNotEmpty()) upsertAccounts(accounts)
        if (records.isNotEmpty()) upsertRecords(records)
    }

    @Transaction
    suspend fun deleteAccountWithRecords(uid: String) {
        clearRecordsForUid(uid)
        deleteAccount(uid)
    }
}
