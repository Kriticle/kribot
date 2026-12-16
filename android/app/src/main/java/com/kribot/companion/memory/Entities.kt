package com.kribot.companion.memory

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "personality_state")
data class PersonalityStateEntity(
    @PrimaryKey val id: Int = 1,
    val happiness: Float,
    val energy: Float,
    val curiosity: Float,
    val boredom: Float,
    val updatedAtMs: Long
)

@Entity(tableName = "memories")
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val type: String,
    val text: String,
    val timestampMs: Long,
    val provenance: String,
    val sensitive: Boolean,
    val approvalStatus: String
)

@Entity(
    tableName = "learned_routines",
    indices = [Index(value = ["normalizedTrigger"], unique = true)]
)
data class LearnedRoutineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val normalizedTrigger: String,
    val rawTrigger: String,
    val planJson: String,
    val protocolVersion: Int,
    val enabled: Boolean,
    val approvalStatus: String,
    val timestampMs: Long
)

@Entity(tableName = "interaction_events")
data class InteractionEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestampMs: Long,
    val eventType: String,
    val summary: String,
    val planId: String?,
    val outcome: String
)

@Entity(tableName = "quota_usage")
data class QuotaUsageEntity(
    @PrimaryKey val dayKey: String,
    val dayCount: Int,
    val minuteWindowStartMs: Long,
    val minuteCount: Int,
    val backoffUntilMs: Long
)
