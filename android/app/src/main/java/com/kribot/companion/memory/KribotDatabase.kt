package com.kribot.companion.memory

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface PersonalityDao {
    @Query("SELECT * FROM personality_state WHERE id = 1")
    suspend fun get(): PersonalityStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PersonalityStateEntity)
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories WHERE approvalStatus = :status ORDER BY timestampMs DESC")
    fun observeByStatus(status: String): Flow<List<MemoryEntity>>

    @Query("SELECT * FROM memories WHERE approvalStatus = 'APPROVED' ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getApproved(limit: Int): List<MemoryEntity>

    @Insert
    suspend fun insert(entity: MemoryEntity): Long

    @Query("UPDATE memories SET approvalStatus = :status WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String)

    @Query("DELETE FROM memories WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM memories")
    suspend fun deleteAll()

    @Query("DELETE FROM memories WHERE id NOT IN (SELECT id FROM memories ORDER BY timestampMs DESC LIMIT :maxKeep)")
    suspend fun trimToLatest(maxKeep: Int)
}

@Dao
interface LearnedRoutineDao {
    @Query("SELECT * FROM learned_routines WHERE approvalStatus = :status ORDER BY timestampMs DESC")
    fun observeByStatus(status: String): Flow<List<LearnedRoutineEntity>>

    @Query("SELECT * FROM learned_routines WHERE approvalStatus = 'APPROVED' ORDER BY timestampMs DESC")
    suspend fun getApproved(): List<LearnedRoutineEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrReplace(entity: LearnedRoutineEntity): Long

    @Query("UPDATE learned_routines SET approvalStatus = :status, enabled = :enabled WHERE id = :id")
    suspend fun updateApproval(id: Long, status: String, enabled: Boolean)

    @Query("UPDATE learned_routines SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM learned_routines WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM learned_routines")
    suspend fun deleteAll()
}

@Dao
interface InteractionEventDao {
    @Query("SELECT * FROM interaction_events ORDER BY timestampMs DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<InteractionEventEntity>>

    @Query("SELECT * FROM interaction_events ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<InteractionEventEntity>

    @Insert
    suspend fun insert(entity: InteractionEventEntity): Long

    @Query("DELETE FROM interaction_events WHERE id NOT IN (SELECT id FROM interaction_events ORDER BY timestampMs DESC LIMIT :maxKeep)")
    suspend fun trimToLatest(maxKeep: Int)

    @Query("DELETE FROM interaction_events")
    suspend fun deleteAll()
}

@Dao
interface QuotaUsageDao {
    @Query("SELECT * FROM quota_usage WHERE dayKey = :dayKey")
    suspend fun get(dayKey: String): QuotaUsageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: QuotaUsageEntity)
}

@Database(
    entities = [
        PersonalityStateEntity::class,
        MemoryEntity::class,
        LearnedRoutineEntity::class,
        InteractionEventEntity::class,
        QuotaUsageEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class KribotDatabase : RoomDatabase() {
    abstract fun personalityDao(): PersonalityDao
    abstract fun memoryDao(): MemoryDao
    abstract fun learnedRoutineDao(): LearnedRoutineDao
    abstract fun interactionEventDao(): InteractionEventDao
    abstract fun quotaUsageDao(): QuotaUsageDao
}
