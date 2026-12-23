package com.screen.classifier.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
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

    /** Queues a run, first cancelling the Session's other runs in progress. */
    @Transaction
    suspend fun insertRunReplacingRunsInProgress(run: SessionClassificationRunEntity): Long {
        cancelRunsInProgress(run.sessionId)
        return insertRun(run)
    }

    @Query(
        """
        UPDATE session_classification_runs
        SET status = 'CANCELLED', completed_at_millis = NULL, last_error = NULL
        WHERE session_id = :sessionId AND status IN ('QUEUED', 'RUNNING')
        """,
    )
    suspend fun cancelRunsInProgress(sessionId: Long)

    @Query(
        """
        UPDATE session_classification_runs
        SET status = 'QUEUED'
        WHERE id = :runId AND status = 'RUNNING'
        """,
    )
    suspend fun requeueRun(runId: Long)

    @Query(
        """
        UPDATE session_classification_runs
        SET status = 'RUNNING',
            model_name = :modelName,
            processed_units = :processedUnits,
            total_units = :totalUnits
        WHERE id = :runId AND status IN ('QUEUED', 'RUNNING')
        """,
    )
    suspend fun startRun(runId: Long, modelName: String, processedUnits: Int, totalUnits: Int): Int

    @Query(
        """
        UPDATE session_classification_runs
        SET status = 'COMPLETED', processed_units = total_units, completed_at_millis = :completedAtMillis
        WHERE id = :runId AND status IN ('QUEUED', 'RUNNING')
        """,
    )
    suspend fun completeRun(runId: Long, completedAtMillis: Long): Int

    @Query(
        """
        UPDATE session_classification_runs
        SET status = 'FAILED', last_error = :lastError
        WHERE id = :runId AND status IN ('QUEUED', 'RUNNING')
        """,
    )
    suspend fun failRun(runId: Long, lastError: String): Int

    @Query(
        """
        SELECT content_unit_id FROM content_unit_scores WHERE run_id = :runId
        UNION
        SELECT content_unit_id FROM content_unit_llm_predictions WHERE run_id = :runId
        """,
    )
    suspend fun getClassifiedContentUnitIds(runId: Long): List<Long>

    @Query(
        """
        SELECT MIN(scored_at_millis) FROM (
            SELECT scored_at_millis FROM content_unit_scores WHERE run_id = :runId
            UNION ALL
            SELECT scored_at_millis FROM content_unit_llm_predictions WHERE run_id = :runId
        )
        """,
    )
    suspend fun getFirstResultMillis(runId: Long): Long?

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
