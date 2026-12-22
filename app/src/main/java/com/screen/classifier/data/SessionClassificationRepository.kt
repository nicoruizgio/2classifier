package com.screen.classifier.data

import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.data.local.ContentUnitScoreEntity
import com.screen.classifier.data.local.LabelListCodec
import com.screen.classifier.data.local.SessionClassificationDao
import com.screen.classifier.data.local.SessionClassificationRunEntity
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ContentUnitScore
import com.screen.classifier.domain.SessionClassificationRun
import com.screen.classifier.domain.SessionClassificationStatus
import com.screen.classifier.domain.SystemClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

class SessionClassificationRepository(
    private val dao: SessionClassificationDao,
    private val clock: Clock = SystemClock,
) {

    fun observeLatestRun(sessionId: Long): Flow<SessionClassificationRun?> =
        dao.observeLatestRunForSession(sessionId).map { it?.toDomain() }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeLatestScores(sessionId: Long): Flow<List<ContentUnitScore>> =
        dao.observeLatestRunForSession(sessionId).flatMapLatest { run ->
            if (run == null) {
                flowOf(emptyList())
            } else {
                dao.observeScoresForRun(run.id).map { list -> list.map { it.toDomain() } }
            }
        }

    suspend fun getRun(runId: Long): SessionClassificationRun? =
        dao.getRunById(runId)?.toDomain()

    suspend fun getLatestRun(sessionId: Long): SessionClassificationRun? =
        dao.getLatestRunForSession(sessionId)?.toDomain()

    suspend fun getScoresForRun(runId: Long): List<ContentUnitScore> =
        dao.getScoresForRun(runId).map { it.toDomain() }

    suspend fun getLatestScoresForSession(sessionId: Long): List<ContentUnitScore> {
        val latest = dao.getLatestRunForSession(sessionId) ?: return emptyList()
        return dao.getScoresForRun(latest.id).map { it.toDomain() }
    }

    suspend fun getLatestScoresForAllSessions(): List<ContentUnitScore> {
        val latestRuns = dao.getLatestRunPerSession()
        if (latestRuns.isEmpty()) return emptyList()
        return dao.getScoresForRuns(latestRuns.map { it.id }).map { it.toDomain() }
    }

    suspend fun getLatestLabelsForSessions(sessionIds: Collection<Long>): List<String> {
        if (sessionIds.isEmpty()) return emptyList()
        val idSet = sessionIds.toSet()
        val latestRuns = dao.getLatestRunPerSession()
            .filter { it.sessionId in idSet }
            .sortedByDescending { it.createdAtMillis }
        val unique = LinkedHashMap<String, String>()
        latestRuns.forEach { run ->
            LabelListCodec.decode(run.labels).forEach { label ->
                val trimmed = label.trim()
                if (trimmed.isNotEmpty()) {
                    unique.putIfAbsent(trimmed.lowercase(), trimmed)
                }
            }
        }
        return unique.values.toList()
    }

    suspend fun createQueuedRun(
        sessionId: Long,
        modelName: String,
        hypothesisTemplate: String,
        labels: List<String>,
        totalUnits: Int,
    ): Long {
        val entity = SessionClassificationRunEntity(
            sessionId = sessionId,
            modelName = modelName.trim().ifEmpty { "on-device-nli" },
            hypothesisTemplate = hypothesisTemplate.trim(),
            labels = LabelListCodec.encode(labels),
            status = SessionClassificationStatus.QUEUED.name,
            processedUnits = 0,
            totalUnits = totalUnits,
            createdAtMillis = clock.nowMillis(),
            completedAtMillis = null,
            lastError = null,
        )
        return dao.insertRun(entity)
    }

    suspend fun markRunRunning(runId: Long, totalUnits: Int) {
        dao.updateRunState(
            runId = runId,
            status = SessionClassificationStatus.RUNNING.name,
            processedUnits = 0,
            totalUnits = totalUnits,
            completedAtMillis = null,
            lastError = null,
        )
    }

    suspend fun recordUnitScores(
        runId: Long,
        sessionId: Long,
        contentUnitId: Long,
        scores: List<LabelScore>,
        processedUnitsCount: Int,
        scoredAtMillis: Long = clock.nowMillis(),
    ) {
        val entities = scores.map { score ->
            ContentUnitScoreEntity(
                runId = runId,
                sessionId = sessionId,
                contentUnitId = contentUnitId,
                label = score.label,
                probability = score.probability,
                scoredAtMillis = scoredAtMillis,
            )
        }
        if (entities.isNotEmpty()) {
            dao.upsertScores(entities)
        }
        dao.updateRunProcessedUnits(
            runId = runId,
            processedUnits = processedUnitsCount,
        )
    }

    suspend fun markRunCompleted(
        runId: Long,
        processedUnits: Int,
        totalUnits: Int,
        completedAtMillis: Long = clock.nowMillis(),
    ) {
        dao.updateRunState(
            runId = runId,
            status = SessionClassificationStatus.COMPLETED.name,
            processedUnits = processedUnits,
            totalUnits = totalUnits,
            completedAtMillis = completedAtMillis,
            lastError = null,
        )
    }

    suspend fun markRunCancelled(
        runId: Long,
        processedUnits: Int,
        totalUnits: Int,
    ) {
        dao.updateRunState(
            runId = runId,
            status = SessionClassificationStatus.CANCELLED.name,
            processedUnits = processedUnits,
            totalUnits = totalUnits,
            completedAtMillis = null,
            lastError = null,
        )
    }

    suspend fun markRunFailed(
        runId: Long,
        processedUnits: Int,
        totalUnits: Int,
        errorMessage: String,
    ) {
        dao.updateRunState(
            runId = runId,
            status = SessionClassificationStatus.FAILED.name,
            processedUnits = processedUnits,
            totalUnits = totalUnits,
            completedAtMillis = null,
            lastError = errorMessage,
        )
    }
}
