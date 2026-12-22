package com.screen.classifier.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionClassificationDao {

    @Insert
    suspend fun insertRun(run: SessionClassificationRunEntity): Long

    @Query("SELECT * FROM session_classification_runs WHERE id = :runId LIMIT 1")
    suspend fun getRunById(runId: Long): SessionClassificationRunEntity?

    @Query(
        """
        SELECT * FROM session_classification_runs
        WHERE session_id = :sessionId
        ORDER BY created_at_millis DESC, id DESC
        LIMIT 1
        """,
    )
    fun observeLatestRunForSession(sessionId: Long): Flow<SessionClassificationRunEntity?>

    @Query(
        """
        SELECT * FROM session_classification_runs
        WHERE session_id = :sessionId
        ORDER BY created_at_millis DESC, id DESC
        LIMIT 1
        """,
    )
    suspend fun getLatestRunForSession(sessionId: Long): SessionClassificationRunEntity?

    @Query(
        """
        SELECT r.* FROM session_classification_runs r
        INNER JOIN (
            SELECT session_id, MAX(id) AS max_id
            FROM session_classification_runs
            GROUP BY session_id
        ) latest ON r.id = latest.max_id
        """,
    )
    suspend fun getLatestRunPerSession(): List<SessionClassificationRunEntity>

    @Query(
        """
        UPDATE session_classification_runs
        SET status = :status,
            processed_units = :processedUnits,
            total_units = :totalUnits,
            completed_at_millis = :completedAtMillis,
            last_error = :lastError
        WHERE id = :runId
        """,
    )
    suspend fun updateRunState(
        runId: Long,
        status: String,
        processedUnits: Int,
        totalUnits: Int,
        completedAtMillis: Long?,
        lastError: String?,
    )

    @Query(
        """
        UPDATE session_classification_runs
        SET processed_units = :processedUnits
        WHERE id = :runId
        """,
    )
    suspend fun updateRunProcessedUnits(
        runId: Long,
        processedUnits: Int,
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertScores(scores: List<ContentUnitScoreEntity>)

    @Query(
        """
        SELECT * FROM content_unit_scores
        WHERE run_id = :runId
        ORDER BY content_unit_id ASC, label ASC
        """,
    )
    fun observeScoresForRun(runId: Long): Flow<List<ContentUnitScoreEntity>>

    @Query(
        """
        SELECT * FROM content_unit_scores
        WHERE run_id = :runId
        ORDER BY content_unit_id ASC, label ASC
        """,
    )
    suspend fun getScoresForRun(runId: Long): List<ContentUnitScoreEntity>

    @Query(
        """
        SELECT * FROM content_unit_scores
        WHERE run_id IN (:runIds)
        ORDER BY session_id ASC, content_unit_id ASC, label ASC
        """,
    )
    suspend fun getScoresForRuns(runIds: List<Long>): List<ContentUnitScoreEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLlmPrediction(prediction: ContentUnitLlmPredictionEntity)

    @Query(
        """
        SELECT * FROM content_unit_llm_predictions
        WHERE run_id = :runId
        ORDER BY content_unit_id ASC
        """,
    )
    fun observeLlmPredictionsForRun(runId: Long): Flow<List<ContentUnitLlmPredictionEntity>>

    @Query(
        """
        SELECT * FROM content_unit_llm_predictions
        WHERE run_id = :runId
        ORDER BY content_unit_id ASC
        """,
    )
    suspend fun getLlmPredictionsForRun(runId: Long): List<ContentUnitLlmPredictionEntity>

    @Query(
        """
        SELECT * FROM content_unit_llm_predictions
        WHERE run_id IN (:runIds)
        ORDER BY session_id ASC, content_unit_id ASC
        """,
    )
    suspend fun getLlmPredictionsForRuns(runIds: List<Long>): List<ContentUnitLlmPredictionEntity>
}
