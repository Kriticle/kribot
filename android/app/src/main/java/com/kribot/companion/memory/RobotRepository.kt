package com.kribot.companion.memory

import com.kribot.companion.behavior.PlanValidator
import com.kribot.companion.behavior.TriggerNormalizer
import com.kribot.companion.brain.QuotaStorage
import com.kribot.companion.brain.StoredQuotaState
import com.kribot.companion.domain.ApprovalStatus
import com.kribot.companion.domain.InteractionEventRecord
import com.kribot.companion.domain.LearnedRoutineCandidate
import com.kribot.companion.domain.LearnedRoutineRecord
import com.kribot.companion.domain.MemoryCandidate
import com.kribot.companion.domain.MemoryRecord
import com.kribot.companion.domain.MemoryType
import com.kribot.companion.domain.MoodState
import com.kribot.companion.domain.PendingApproval
import com.kribot.companion.domain.ProtocolConstants
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

interface RobotRepository : QuotaStorage {
    suspend fun loadMoodState(): MoodState
    suspend fun saveMoodState(mood: MoodState, updatedAtMs: Long)

    fun observeApprovedMemories(): Flow<List<MemoryRecord>>
    fun observeApprovedRoutines(): Flow<List<LearnedRoutineRecord>>
    fun observePendingApprovals(): Flow<List<PendingApproval>>
    fun observeRecentEvents(limit: Int = 25): Flow<List<InteractionEventRecord>>

    suspend fun getApprovedRoutines(): List<LearnedRoutineRecord>
    suspend fun getRecentEvents(limit: Int = 5): List<InteractionEventRecord>
    suspend fun retrieveRelevantApprovedMemories(query: String, limit: Int = 5): List<MemoryRecord>

    suspend fun addPendingMemory(candidate: MemoryCandidate, provenance: String, timestampMs: Long): Long
    suspend fun approveMemory(id: Long)
    suspend fun rejectMemory(id: Long)
    suspend fun deleteMemory(id: Long)
    suspend fun clearMemories()

    suspend fun addPendingRoutine(candidate: LearnedRoutineCandidate, timestampMs: Long): Long
    suspend fun approveRoutine(id: Long)
    suspend fun rejectRoutine(id: Long)
    suspend fun setRoutineEnabled(id: Long, enabled: Boolean)
    suspend fun deleteRoutine(id: Long)

    suspend fun recordEvent(
        timestampMs: Long,
        eventType: String,
        summary: String,
        planId: String?,
        outcome: String
    )

    suspend fun resetAllLearningAndMood(nowMs: Long)
}

internal fun scoreMemoriesForQuery(
    memories: List<MemoryRecord>,
    query: String,
    limit: Int
): List<MemoryRecord> {
    val queryTokens = TriggerNormalizer.normalize(query)
        .split(' ')
        .filter { it.length >= 2 }
        .toSet()

    if (queryTokens.isEmpty()) {
        return memories.sortedByDescending { it.timestampMs }.take(limit)
    }

    return memories
        .map { memory ->
            val memTokens = TriggerNormalizer.normalize(memory.text).split(' ').toSet()
            val overlap = queryTokens.count { it in memTokens }
            memory to overlap
        }
        .sortedWith(
            compareByDescending<Pair<MemoryRecord, Int>> { it.second }
                .thenByDescending { it.first.timestampMs }
        )
        .take(limit)
        .map { it.first }
}

class RoomRobotRepository(
    private val db: KribotDatabase
) : RobotRepository {

    private val personalityDao = db.personalityDao()
    private val memoryDao = db.memoryDao()
    private val routineDao = db.learnedRoutineDao()
    private val eventDao = db.interactionEventDao()
    private val quotaDao = db.quotaUsageDao()

    override suspend fun loadMoodState(): MoodState {
        val entity = personalityDao.get() ?: return MoodState()
        return MoodState(
            happiness = entity.happiness,
            energy = entity.energy,
            curiosity = entity.curiosity,
            boredom = entity.boredom
        )
    }

    override suspend fun saveMoodState(mood: MoodState, updatedAtMs: Long) {
        personalityDao.upsert(
            PersonalityStateEntity(
                id = 1,
                happiness = mood.happiness,
                energy = mood.energy,
                curiosity = mood.curiosity,
                boredom = mood.boredom,
                updatedAtMs = updatedAtMs
            )
        )
    }

    override fun observeApprovedMemories(): Flow<List<MemoryRecord>> =
        memoryDao.observeByStatus(ApprovalStatus.APPROVED.name).map { list -> list.map { it.toRecord() } }

    override fun observeApprovedRoutines(): Flow<List<LearnedRoutineRecord>> =
        routineDao.observeByStatus(ApprovalStatus.APPROVED.name).map { list -> list.map { it.toRecord() } }

    override fun observePendingApprovals(): Flow<List<PendingApproval>> = combine(
        memoryDao.observeByStatus(ApprovalStatus.PENDING.name),
        routineDao.observeByStatus(ApprovalStatus.PENDING.name)
    ) { memories, routines ->
        val items = buildList {
            memories.forEach { m ->
                val rec = m.toRecord()
                add(PendingApproval.MemoryApproval(rec.id, rec.timestampMs, rec))
            }
            routines.forEach { r ->
                val rec = r.toRecord()
                add(PendingApproval.RoutineApproval(rec.id, rec.timestampMs, rec))
            }
        }
        items.sortedByDescending { it.timestampMs }
    }

    override fun observeRecentEvents(limit: Int): Flow<List<InteractionEventRecord>> =
        eventDao.observeRecent(limit).map { list -> list.map { it.toRecord() } }

    override suspend fun getApprovedRoutines(): List<LearnedRoutineRecord> =
        routineDao.getApproved().map { it.toRecord() }

    override suspend fun getRecentEvents(limit: Int): List<InteractionEventRecord> =
        eventDao.getRecent(limit).map { it.toRecord() }

    override suspend fun retrieveRelevantApprovedMemories(query: String, limit: Int): List<MemoryRecord> {
        val approved = memoryDao.getApproved(100).map { it.toRecord() }
        return scoreMemoriesForQuery(approved, query, limit)
    }

    override suspend fun addPendingMemory(
        candidate: MemoryCandidate,
        provenance: String,
        timestampMs: Long
    ): Long {
        val id = memoryDao.insert(
            MemoryEntity(
                type = candidate.type.name,
                text = candidate.text,
                timestampMs = timestampMs,
                provenance = provenance,
                sensitive = candidate.sensitive,
                approvalStatus = ApprovalStatus.PENDING.name
            )
        )
        memoryDao.trimToLatest(100)
        return id
    }

    override suspend fun approveMemory(id: Long) {
        memoryDao.updateStatus(id, ApprovalStatus.APPROVED.name)
    }

    override suspend fun rejectMemory(id: Long) {
        memoryDao.updateStatus(id, ApprovalStatus.REJECTED.name)
    }

    override suspend fun deleteMemory(id: Long) {
        memoryDao.deleteById(id)
    }

    override suspend fun clearMemories() {
        memoryDao.deleteAll()
    }

    override suspend fun addPendingRoutine(
        candidate: LearnedRoutineCandidate,
        timestampMs: Long
    ): Long {
        return routineDao.insertOrReplace(
            LearnedRoutineEntity(
                normalizedTrigger = candidate.normalizedTrigger,
                rawTrigger = candidate.rawTrigger,
                planJson = PlanValidator.serializeSteps(candidate.steps),
                protocolVersion = ProtocolConstants.PROTOCOL_VERSION,
                enabled = false,
                approvalStatus = ApprovalStatus.PENDING.name,
                timestampMs = timestampMs
            )
        )
    }

    override suspend fun approveRoutine(id: Long) {
        routineDao.updateApproval(id, ApprovalStatus.APPROVED.name, enabled = true)
    }

    override suspend fun rejectRoutine(id: Long) {
        routineDao.updateApproval(id, ApprovalStatus.REJECTED.name, enabled = false)
    }

    override suspend fun setRoutineEnabled(id: Long, enabled: Boolean) {
        routineDao.setEnabled(id, enabled)
    }

    override suspend fun deleteRoutine(id: Long) {
        routineDao.deleteById(id)
    }

    override suspend fun recordEvent(
        timestampMs: Long,
        eventType: String,
        summary: String,
        planId: String?,
        outcome: String
    ) {
        eventDao.insert(
            InteractionEventEntity(
                timestampMs = timestampMs,
                eventType = eventType,
                summary = summary.take(200),
                planId = planId,
                outcome = outcome.take(120)
            )
        )
        eventDao.trimToLatest(200)
    }

    override suspend fun resetAllLearningAndMood(nowMs: Long) {
        memoryDao.deleteAll()
        routineDao.deleteAll()
        eventDao.deleteAll()
        saveMoodState(MoodState(), nowMs)
    }

    override suspend fun loadQuota(dayKey: String): StoredQuotaState? {
        val e = quotaDao.get(dayKey) ?: return null
        return StoredQuotaState(
            dayKey = e.dayKey,
            dayCount = e.dayCount,
            minuteWindowStartMs = e.minuteWindowStartMs,
            minuteCount = e.minuteCount,
            backoffUntilMs = e.backoffUntilMs
        )
    }

    override suspend fun saveQuota(state: StoredQuotaState) {
        quotaDao.upsert(
            QuotaUsageEntity(
                dayKey = state.dayKey,
                dayCount = state.dayCount,
                minuteWindowStartMs = state.minuteWindowStartMs,
                minuteCount = state.minuteCount,
                backoffUntilMs = state.backoffUntilMs
            )
        )
    }

    private fun MemoryEntity.toRecord() = MemoryRecord(
        id = id,
        type = MemoryType.fromWireName(type) ?: MemoryType.FACT,
        text = text,
        timestampMs = timestampMs,
        provenance = provenance,
        sensitive = sensitive,
        approvalStatus = ApprovalStatus.entries.firstOrNull { it.name == approvalStatus } ?: ApprovalStatus.PENDING
    )

    private fun LearnedRoutineEntity.toRecord() = LearnedRoutineRecord(
        id = id,
        normalizedTrigger = normalizedTrigger,
        rawTrigger = rawTrigger,
        planJson = planJson,
        protocolVersion = protocolVersion,
        enabled = enabled,
        approvalStatus = ApprovalStatus.entries.firstOrNull { it.name == approvalStatus } ?: ApprovalStatus.PENDING,
        timestampMs = timestampMs
    )

    private fun InteractionEventEntity.toRecord() = InteractionEventRecord(
        id = id,
        timestampMs = timestampMs,
        eventType = eventType,
        summary = summary,
        planId = planId,
        outcome = outcome
    )
}

class InMemoryRobotRepository : RobotRepository {
    private var nextId = 1L
    private var mood = MoodState()
    private val memoriesFlow = MutableStateFlow<List<MemoryRecord>>(emptyList())
    private val routinesFlow = MutableStateFlow<List<LearnedRoutineRecord>>(emptyList())
    private val eventsFlow = MutableStateFlow<List<InteractionEventRecord>>(emptyList())
    private var quotaState: StoredQuotaState? = null

    override suspend fun loadMoodState(): MoodState = mood

    override suspend fun saveMoodState(mood: MoodState, updatedAtMs: Long) {
        this.mood = mood
    }

    override fun observeApprovedMemories(): Flow<List<MemoryRecord>> =
        memoriesFlow.map { list -> list.filter { it.approvalStatus == ApprovalStatus.APPROVED } }

    override fun observeApprovedRoutines(): Flow<List<LearnedRoutineRecord>> =
        routinesFlow.map { list -> list.filter { it.approvalStatus == ApprovalStatus.APPROVED } }

    override fun observePendingApprovals(): Flow<List<PendingApproval>> = combine(
        memoriesFlow,
        routinesFlow
    ) { mems, rots ->
        val out = mutableListOf<PendingApproval>()
        mems.filter { it.approvalStatus == ApprovalStatus.PENDING }.forEach {
            out.add(PendingApproval.MemoryApproval(it.id, it.timestampMs, it))
        }
        rots.filter { it.approvalStatus == ApprovalStatus.PENDING }.forEach {
            out.add(PendingApproval.RoutineApproval(it.id, it.timestampMs, it))
        }
        out.sortedByDescending { it.timestampMs }
    }

    override fun observeRecentEvents(limit: Int): Flow<List<InteractionEventRecord>> =
        eventsFlow.map { it.take(limit) }

    override suspend fun getApprovedRoutines(): List<LearnedRoutineRecord> =
        routinesFlow.value.filter { it.approvalStatus == ApprovalStatus.APPROVED }

    override suspend fun getRecentEvents(limit: Int): List<InteractionEventRecord> =
        eventsFlow.value.take(limit)

    override suspend fun retrieveRelevantApprovedMemories(query: String, limit: Int): List<MemoryRecord> {
        val approved = memoriesFlow.value.filter { it.approvalStatus == ApprovalStatus.APPROVED }
        return scoreMemoriesForQuery(approved, query, limit)
    }

    override suspend fun addPendingMemory(candidate: MemoryCandidate, provenance: String, timestampMs: Long): Long {
        val id = nextId++
        val record = MemoryRecord(
            id = id,
            type = candidate.type,
            text = candidate.text,
            timestampMs = timestampMs,
            provenance = provenance,
            sensitive = candidate.sensitive,
            approvalStatus = ApprovalStatus.PENDING
        )
        memoriesFlow.update { (listOf(record) + it).take(100) }
        return id
    }

    override suspend fun approveMemory(id: Long) {
        memoriesFlow.update { list ->
            list.map { if (it.id == id) it.copy(approvalStatus = ApprovalStatus.APPROVED) else it }
        }
    }

    override suspend fun rejectMemory(id: Long) {
        memoriesFlow.update { list ->
            list.map { if (it.id == id) it.copy(approvalStatus = ApprovalStatus.REJECTED) else it }
        }
    }

    override suspend fun deleteMemory(id: Long) {
        memoriesFlow.update { list -> list.filterNot { it.id == id } }
    }

    override suspend fun clearMemories() {
        memoriesFlow.value = emptyList()
    }

    override suspend fun addPendingRoutine(candidate: LearnedRoutineCandidate, timestampMs: Long): Long {
        val id = nextId++
        val record = LearnedRoutineRecord(
            id = id,
            normalizedTrigger = candidate.normalizedTrigger,
            rawTrigger = candidate.rawTrigger,
            planJson = PlanValidator.serializeSteps(candidate.steps),
            protocolVersion = ProtocolConstants.PROTOCOL_VERSION,
            enabled = false,
            approvalStatus = ApprovalStatus.PENDING,
            timestampMs = timestampMs
        )
        routinesFlow.update { list ->
            listOf(record) + list.filterNot { it.normalizedTrigger == candidate.normalizedTrigger }
        }
        return id
    }

    override suspend fun approveRoutine(id: Long) {
        routinesFlow.update { list ->
            list.map {
                if (it.id == id) it.copy(approvalStatus = ApprovalStatus.APPROVED, enabled = true) else it
            }
        }
    }

    override suspend fun rejectRoutine(id: Long) {
        routinesFlow.update { list ->
            list.map {
                if (it.id == id) it.copy(approvalStatus = ApprovalStatus.REJECTED, enabled = false) else it
            }
        }
    }

    override suspend fun setRoutineEnabled(id: Long, enabled: Boolean) {
        routinesFlow.update { list ->
            list.map { if (it.id == id) it.copy(enabled = enabled) else it }
        }
    }

    override suspend fun deleteRoutine(id: Long) {
        routinesFlow.update { list -> list.filterNot { it.id == id } }
    }

    override suspend fun recordEvent(
        timestampMs: Long,
        eventType: String,
        summary: String,
        planId: String?,
        outcome: String
    ) {
        val id = nextId++
        val record = InteractionEventRecord(id, timestampMs, eventType, summary, planId, outcome)
        eventsFlow.update { (listOf(record) + it).take(200) }
    }

    override suspend fun resetAllLearningAndMood(nowMs: Long) {
        memoriesFlow.value = emptyList()
        routinesFlow.value = emptyList()
        eventsFlow.value = emptyList()
        mood = MoodState()
    }

    override suspend fun loadQuota(dayKey: String): StoredQuotaState? =
        quotaState?.takeIf { it.dayKey == dayKey }

    override suspend fun saveQuota(state: StoredQuotaState) {
        quotaState = state
    }
}
