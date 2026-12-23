package com.screen.classifier.data

import com.screen.classifier.data.local.LabelListCodec
import com.screen.classifier.data.local.SessionClassificationDao
import com.screen.classifier.domain.ContentUnitLlmPrediction
import com.screen.classifier.domain.ContentUnitScore
import com.screen.classifier.domain.SessionClassificationRun
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

class SessionClassificationRepository(
    private val dao: SessionClassificationDao,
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

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeLatestLlmPredictions(sessionId: Long): Flow<List<ContentUnitLlmPrediction>> =
        dao.observeLatestRunForSession(sessionId).flatMapLatest { run ->
            if (run == null) {
                flowOf(emptyList())
            } else {
                dao.observeLlmPredictionsForRun(run.id).map { list -> list.map { it.toDomain() } }
            }
        }

    suspend fun getRun(runId: Long): SessionClassificationRun? =
        dao.getRunById(runId)?.toDomain()

    suspend fun getLatestRun(sessionId: Long): SessionClassificationRun? =
        dao.getLatestRunForSession(sessionId)?.toDomain()

    suspend fun getScoresForRun(runId: Long): List<ContentUnitScore> =
        dao.getScoresForRun(runId).map { it.toDomain() }

    suspend fun getLlmPredictionsForRun(runId: Long): List<ContentUnitLlmPrediction> =
        dao.getLlmPredictionsForRun(runId).map { it.toDomain() }

    suspend fun getLatestScoresForSession(sessionId: Long): List<ContentUnitScore> {
        val latest = dao.getLatestRunForSession(sessionId) ?: return emptyList()
        return dao.getScoresForRun(latest.id).map { it.toDomain() }
    }

    suspend fun getLatestLlmPredictionsForSession(sessionId: Long): List<ContentUnitLlmPrediction> {
        val latest = dao.getLatestRunForSession(sessionId) ?: return emptyList()
        return dao.getLlmPredictionsForRun(latest.id).map { it.toDomain() }
    }

    suspend fun getLatestScoresForAllSessions(): List<ContentUnitScore> {
        val latestRuns = dao.getLatestRunPerSession()
        if (latestRuns.isEmpty()) return emptyList()
        return dao.getScoresForRuns(latestRuns.map { it.id }).map { it.toDomain() }
    }

    suspend fun getLatestLlmPredictionsForAllSessions(): List<ContentUnitLlmPrediction> {
        val latestRuns = dao.getLatestRunPerSession()
        if (latestRuns.isEmpty()) return emptyList()
        return dao.getLlmPredictionsForRuns(latestRuns.map { it.id }).map { it.toDomain() }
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
}
